package com.dsh.android.engine

import android.content.Context
import android.content.pm.PackageManager
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructTimeval
import org.json.JSONObject
import java.io.Closeable
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Engine-lifetime, one frame per filesystem Unix connection. No TCP, intents or WebView API. */
internal class JiuLingCacheVault(private val context: Context, private val permitted: () -> Boolean) {
    val path = File(context.filesDir, "jiuling-cache-v1.sock")
    private var current: Listener? = null
    private val storageLock = Any()

    private class Listener(val owner: LocalSocket, val server: LocalServerSocket, val signer: String) {
        @Volatile var closed = false
        var accepted: LocalSocket? = null
    }

    /** Returns a lease only when the installed package identity and runtime are allowed. */
    @Synchronized fun start(): Closeable? {
        if (!permitted()) return null
        val signer = installedSigner()?.takeIf { it == OFFICIAL_SIGNER } ?: return null
        check(current == null)
        check(path.parentFile!!.canonicalFile == context.filesDir.canonicalFile)
        check(path.absolutePath.toByteArray(Charsets.UTF_8).size < 108)
        // Never unlink an arbitrary regular file or follow a symlink at the socket path.
        try {
            val stat = Os.lstat(path.absolutePath)
            check(OsConstants.S_ISSOCK(stat.st_mode) && stat.st_uid == Process.myUid())
            Os.remove(path.absolutePath)
        } catch (e: ErrnoException) { if (e.errno != OsConstants.ENOENT) throw e }

        val owner = LocalSocket(LocalSocket.SOCKET_STREAM)
        var bound = false
        var listener: Listener? = null
        try {
            owner.bind(LocalSocketAddress(path.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
            bound = true
            Os.chmod(path.absolutePath, 384) // 0600, under Android's private filesDir
            val started = Listener(owner, LocalServerSocket(owner.fileDescriptor), signer)
            listener = started
            current = started
            Thread({ serve(started) }, "dsh-jiuling-cache-v1").apply { isDaemon = true; start() }
            return Closeable { stop(started) }
        } catch (e: Exception) {
            listener?.let { stop(it) }
            runCatching { owner.close() }
            if (bound && listener == null) runCatching { Os.remove(path.absolutePath) }
            throw e
        }
    }

    @Synchronized fun stop() { current?.let { stop(it) } }

    @Synchronized private fun stop(listener: Listener) {
        if (current !== listener) return
        listener.closed = true
        current = null
        listener.accepted?.let { socket ->
            runCatching { Os.shutdown(socket.fileDescriptor, OsConstants.SHUT_RDWR) }
            runCatching { socket.close() }
        }
        // LocalServerSocket(FileDescriptor) borrows the descriptor; close the owner as well.
        runCatching { Os.shutdown(listener.owner.fileDescriptor, OsConstants.SHUT_RDWR) }
        runCatching { listener.server.close() }
        runCatching { listener.owner.close() }
        runCatching { Os.remove(path.absolutePath) }
    }

    private fun serve(listener: Listener) {
        var store: JiuLingCacheDatabase? = null
        var retryAt = 0L
        val allowed = { !listener.closed && permitted() }
        try {
            while (!listener.closed) {
                val socket = try { listener.server.accept() } catch (_: Exception) { break }
                socket.use {
                    synchronized(this) {
                        if (current !== listener) return
                        listener.accepted = socket
                    }
                    try {
                        if (socket.peerCredentials.uid != Process.myUid() || !allowed()) return@use
                        frame(socket, allowed) { operation, body ->
                            synchronized(storageLock) {
                                if (!allowed()) throw JiuLingCacheProtocol.Fault("cache-unavailable")
                                if (store == null && SystemClock.elapsedRealtime() >= retryAt) {
                                    store = try { JiuLingCacheDatabase(context) } catch (_: Exception) { null }
                                    if (store == null) retryAt = SystemClock.elapsedRealtime() + 5000
                                }
                                if (operation == "cap") return@synchronized capability(listener.signer, store != null)
                                val opened = store ?: throw JiuLingCacheProtocol.Fault("cache-unavailable")
                                opened.perform(operation, body, allowed)
                            }
                        }
                    } catch (_: Exception) {
                        // EOF is a safe failure for incomplete or unidentifiable frames. No request data in logs.
                    } finally {
                        synchronized(this) { if (listener.accepted === socket) listener.accepted = null }
                    }
                }
            }
        } finally {
            stop(listener)
            synchronized(storageLock) { runCatching { store?.close() } }
        }
    }

    private fun frame(socket: LocalSocket, allowed: () -> Boolean, operate: (String, JSONObject) -> JSONObject) {
        val p = JiuLingCacheProtocol
        val deadline = SystemClock.elapsedRealtime() + IO_TIMEOUT_MS
        val input = socket.inputStream
        val header = ByteArray(4)
        readFully(socket, input, header, deadline)
        val size = ByteBuffer.wrap(header).int
        if (size !in 1..p.MAX_FRAME) return
        val raw = ByteArray(size)
        val body = try {
            readFully(socket, input, raw, deadline)
            p.parse(raw)
        } finally { raw.fill(0) }
        val id = p.requestId(body)
        val reply = JSONObject().put("protocolMajor", p.VERSION).put("requestId", id)
        try {
            if (p.num(body, "protocolMajor") != p.VERSION.toLong()) throw JiuLingCacheProtocol.Fault("unsupported-protocol")
            val operation = body.opt("op") as? String ?: p.invalid()
            val extra = when (operation) {
                "cap" -> emptyArray()
                "get", "delete" -> arrayOf("namespace", "kind", "scope", "key")
                "put" -> arrayOf("namespace", "kind", "scope", "key", "expectedRevision", "schemaVersion", "fetchedAt", "expiresAt", "valueB64")
                "deleteScope" -> arrayOf("namespace", "scope")
                "clear", "usage" -> arrayOf("namespace")
                "scanPage" -> arrayOf("namespace", "kind", "scope", "cursor", "limit")
                else -> throw JiuLingCacheProtocol.Fault("unsupported-op")
            }
            p.fields(body, "op", "protocolMajor", "requestId", *extra)
            if (!allowed()) throw JiuLingCacheProtocol.Fault("cache-unavailable")
            reply.put("ok", true).put("result", operate(operation, body))
        } catch (e: Exception) {
            reply.put("ok", false).put("error", JSONObject().put("code",
                (e as? JiuLingCacheProtocol.Fault)?.code ?: "cache-unavailable"))
        }
        if (!allowed()) return
        val response = reply.toString().toByteArray(Charsets.UTF_8)
        try {
            if (response.size !in 1..p.MAX_FRAME) return
            Os.setsockoptTimeval(socket.fileDescriptor, OsConstants.SOL_SOCKET, OsConstants.SO_SNDTIMEO,
                StructTimeval.fromMillis(IO_TIMEOUT_MS))
            DataOutputStream(socket.outputStream).apply { writeInt(response.size); write(response) }
        } finally { response.fill(0) }
    }

    private fun readFully(socket: LocalSocket, input: InputStream, bytes: ByteArray, deadline: Long) {
        var at = 0
        while (at < bytes.size) {
            val time = deadline - SystemClock.elapsedRealtime()
            if (time <= 0) throw java.io.InterruptedIOException()
            socket.soTimeout = time.toInt()
            val received = input.read(bytes, at, bytes.size - at)
            if (received <= 0) throw java.io.EOFException()
            at += received
        }
    }

    private fun capability(signer: String, available: Boolean) = JSONObject()
        .put("productId", "jiuling-interconnect").put("bridgeProtocol", JiuLingCacheProtocol.VERSION)
        .put("cacheProtocol", JiuLingCacheProtocol.VERSION).put("signerSha256", signer).put("official", signer == OFFICIAL_SIGNER)
        .put("available", available).put("maxFrameBytes", JiuLingCacheProtocol.MAX_FRAME).put("maxValueBytes", JiuLingCacheProtocol.MAX_VALUE)

    @Suppress("DEPRECATION")
    private fun installedSigner(): String? {
        if (context.packageName !in OFFICIAL_PACKAGES || context.applicationInfo.uid != Process.myUid()) return null
        return try {
            val packages = context.packageManager
            val actual = if (Build.VERSION.SDK_INT >= 28) {
                packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
            } else {
                packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
            }
            // Match the current signer, not a historical certificate from a signing lineage.
            val signer = actual?.singleOrNull() ?: return null
            MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        } catch (_: Exception) { null }
    }

    private companion object {
        const val IO_TIMEOUT_MS = 1500L
        const val OFFICIAL_SIGNER = "ef6afe33330839ed6d6739fb4d4bb84d358fd7bec8c1116c97309f92d9d3f385"
        val OFFICIAL_PACKAGES = setOf("com.dsh.android", "com.dsh.webview")
    }
}
