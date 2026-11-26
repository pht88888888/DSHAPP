package com.dsh.android.engine

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Engine-only IPC in filesDir. Every request uses exactly one plugin-specific alias and purpose. */
internal class RemoteIdentityVault(filesDir: File) {
    val path = File(filesDir, "jiuling-device-v1.sock")
    private var bound: LocalSocket? = null
    private var server: LocalServerSocket? = null

    @Synchronized fun start() {
        if (server != null) return
        val socket = LocalSocket()
        try {
            // Only the application UID can create or replace this entry under filesDir.
            if (path.exists()) check(path.delete())
            socket.bind(LocalSocketAddress(path.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
            val listener = LocalServerSocket(socket.fileDescriptor)
            bound = socket
            server = listener
            Thread({ accept(listener) }, "dsh-device-identity").apply { isDaemon = true }.start()
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    @Synchronized fun stop() {
        runCatching { server?.close() }
        runCatching { bound?.close() }
        if (server != null) path.delete()
        bound = null
        server = null
    }

    private fun accept(listener: LocalServerSocket) {
        while (true) {
            val peer = try { listener.accept() } catch (_: Exception) { return }
            peer.use { socket ->
                if (runCatching { socket.peerCredentials.uid }.getOrNull() == Process.myUid()) {
                    runCatching {
                        socket.soTimeout = 4_000
                        val input = DataInputStream(socket.inputStream)
                        val op = input.readUnsignedByte()
                        require(op == SEAL || op == OPEN)
                        val size = input.readInt()
                        require(size in 1..MAX_BLOB)
                        val payload = ByteArray(size)
                        try {
                            input.readFully(payload)
                            val result = operate(op, payload)
                            try {
                                DataOutputStream(socket.outputStream).apply {
                                    writeInt(result.size)
                                    write(result)
                                    flush()
                                }
                            } finally { result.fill(0) }
                        } finally { payload.fill(0) }
                    } // EOF signals failure. No inputs or provider exceptions are logged.
                }
            }
        }
    }

    private fun operate(op: Int, payload: ByteArray): ByteArray {
        val keyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (op == SEAL) {
            validateIdentity(payload)
            val key = (keyStore.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, PROVIDER
            ).run {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
            cipher.init(Cipher.ENCRYPT_MODE, key)
            require(cipher.iv.size == 12)
            cipher.updateAAD(ALIAS.toByteArray(Charsets.UTF_8))
            return cipher.iv + cipher.doFinal(payload)
        }
        require(payload.size > 28)
        val key = requireNotNull(keyStore.getKey(ALIAS, null) as? SecretKey)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, payload, 0, 12))
        cipher.updateAAD(ALIAS.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(payload, 12, payload.size - 12).also { validateIdentity(it) }
    }

    private fun validateIdentity(bytes: ByteArray) {
        require(bytes.size <= MAX_BLOB - 28)
        val value = JSONObject(bytes.toString(Charsets.UTF_8))
        require(value.length() == 3)
        require(value.getString("pin").matches(Regex("[A-Za-z0-9_-]{43}")))
        require(value.getString("cert").startsWith("-----BEGIN CERTIFICATE-----"))
        require(value.getString("key").startsWith("-----BEGIN PRIVATE KEY-----") ||
            value.getString("key").startsWith("-----BEGIN EC PRIVATE KEY-----"))
    }

    private companion object {
        const val SEAL = 1
        const val OPEN = 2
        const val MAX_BLOB = 16 * 1024
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "dsh-jiuling-link.device-identity.v1"
    }
}
