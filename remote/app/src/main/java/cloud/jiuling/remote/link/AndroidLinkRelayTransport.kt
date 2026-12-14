package cloud.jiuling.remote.link

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Opens the phone side of the official relay and exposes its binary WebSocket stream as a Socket. */
class AndroidLinkRelayTransport internal constructor(
    private val relayUrl: String = OFFICIAL_RELAY_URL,
    private val client: OkHttpClient = DEFAULT_CLIENT,
) {
    fun connect(route: String): Socket {
        if (!ROUTE_PATTERN.matches(route)) throw LinkRelayException("invalid-route")
        val target = validateRelayUrl(relayUrl)
        return RelayByteStreamSocket(target, route, client).also { socket ->
            try {
                socket.open()
            } catch (error: Exception) {
                socket.close()
                throw error
            }
        }
    }

    private fun validateRelayUrl(value: String): URI {
        val uri = try { URI(value) } catch (_: Exception) { throw LinkRelayException("invalid-relay-url") }
        val host = uri.host?.lowercase() ?: throw LinkRelayException("invalid-relay-url")
        val loopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
        if ((uri.scheme != "wss" && !(uri.scheme == "ws" && loopback)) || uri.rawUserInfo != null ||
            uri.path != "/v1/relay" || uri.rawQuery != null || uri.rawFragment != null ||
            uri.port !in -1..65535 || uri.port == 0) {
            throw LinkRelayException("invalid-relay-url")
        }
        return uri
    }

    companion object {
        const val OFFICIAL_RELAY_URL = "wss://link.jiuling.cloud/v1/relay"
        private val ROUTE_PATTERN = Regex("[A-Za-z0-9_-]{32}")
        private val DEFAULT_CLIENT = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }
}

private class RelayByteStreamSocket(
    private val relayUri: URI,
    private val route: String,
    private val client: OkHttpClient,
) : Socket() {
    private sealed interface Packet {
        data class Data(val bytes: ByteArray) : Packet
        data object End : Packet
    }

    private val ready = CountDownLatch(1)
    private val inbound = LinkedBlockingQueue<Packet>(INBOUND_QUEUE_CAPACITY)
    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var readyForBytes = false
    @Volatile private var remoteEnded = false
    @Volatile private var locallyClosed = false
    @Volatile private var failure: IOException? = null
    @Volatile private var readTimeoutMillis = 0
    private var currentChunk = ByteArray(0)
    private var currentOffset = 0

    fun open() {
        webSocket = client.newWebSocket(
            Request.Builder().url(relayUri.toString()).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (!webSocket.send("DSH1 phone $route")) fail(IOException("Relay handshake send failed"))
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!readyForBytes && text == READY_MESSAGE) {
                        readyForBytes = true
                        ready.countDown()
                    } else {
                        fail(IOException("Invalid relay frame"))
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (!readyForBytes || bytes.size == 0 || bytes.size > MAX_RELAY_MESSAGE_BYTES ||
                        !inbound.offer(Packet.Data(bytes.toByteArray()))) {
                        fail(IOException("Invalid relay frame"))
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    endRemote()
                    val responseCode = if (code in STANDARD_CLOSE_CODES || code in APPLICATION_CLOSE_CODES) code else NORMAL_CLOSE
                    webSocket.close(responseCode, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = endRemote()

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!locallyClosed) fail(IOException("Relay connection failed"))
                }
            },
        )
        if (!ready.await(CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
            close()
            throw SocketTimeoutException("Relay connection timed out")
        }
        failure?.let { close(); throw it }
        if (!readyForBytes || locallyClosed || remoteEnded) throw SocketException("Relay connection closed")
    }

    override fun getInputStream(): InputStream {
        if (locallyClosed) throw SocketException("Socket is closed")
        return object : InputStream() {
            override fun read(): Int {
                val one = ByteArray(1)
                val count = read(one, 0, 1)
                return if (count < 0) -1 else one[0].toInt() and 0xff
            }

            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (offset < 0 || length < 0 || length > bytes.size - offset) throw IndexOutOfBoundsException()
                if (length == 0) return 0
                ensureReadable()
                while (currentOffset >= currentChunk.size) {
                    currentChunk = ByteArray(0)
                    currentOffset = 0
                    val packet = nextPacket() ?: return -1
                    when (packet) {
                        is Packet.Data -> { currentChunk = packet.bytes; currentOffset = 0 }
                        Packet.End -> return -1
                    }
                }
                val count = minOf(length, currentChunk.size - currentOffset)
                currentChunk.copyInto(bytes, offset, currentOffset, currentOffset + count)
                currentOffset += count
                return count
            }

            override fun close() = this@RelayByteStreamSocket.close()

            private fun nextPacket(): Packet? {
                failure?.let { throw it }
                if (remoteEnded && inbound.isEmpty()) return null
                val packet = try {
                    if (readTimeoutMillis == 0) inbound.take()
                    else inbound.poll(readTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Relay read interrupted")
                } ?: throw SocketTimeoutException("Relay read timed out")
                failure?.let { throw it }
                return packet
            }
        }
    }

    override fun getOutputStream(): OutputStream {
        if (locallyClosed) throw SocketException("Socket is closed")
        return object : OutputStream() {
            override fun write(value: Int) {
                write(byteArrayOf(value.toByte()), 0, 1)
            }

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (offset < 0 || length < 0 || length > bytes.size - offset) throw IndexOutOfBoundsException()
                ensureWritable()
                var cursor = offset
                val end = offset + length
                while (cursor < end) {
                    val count = minOf(MAX_OUTBOUND_MESSAGE_BYTES, end - cursor)
                    val message = ByteString.of(*bytes.copyOfRange(cursor, cursor + count))
                    val socket = webSocket ?: throw SocketException("Relay connection is closed")
                    if (!socket.send(message)) throw IOException("Relay send queue is unavailable")
                    cursor += count
                }
            }

            override fun flush() = Unit
            override fun close() = this@RelayByteStreamSocket.close()
        }
    }

    override fun close() {
        if (locallyClosed) return
        locallyClosed = true
        ready.countDown()
        inbound.clear()
        inbound.offer(Packet.End)
        webSocket?.close(NORMAL_CLOSE, null)
    }

    override fun isConnected(): Boolean = readyForBytes
    override fun isClosed(): Boolean = locallyClosed
    override fun isInputShutdown(): Boolean = remoteEnded || locallyClosed
    override fun isOutputShutdown(): Boolean = locallyClosed || remoteEnded
    override fun getPort(): Int = if (relayUri.port == -1) if (relayUri.scheme == "wss") 443 else 80 else relayUri.port
    override fun getInetAddress(): InetAddress = InetAddress.getByName(relayUri.host)
    override fun getRemoteSocketAddress(): InetSocketAddress = InetSocketAddress(relayUri.host, port)

    override fun setSoTimeout(timeout: Int) {
        if (timeout < 0) throw IllegalArgumentException("timeout < 0")
        readTimeoutMillis = timeout
    }

    override fun getSoTimeout(): Int = readTimeoutMillis

    private fun ensureReadable() {
        failure?.let { throw it }
        if (locallyClosed) throw SocketException("Relay connection is closed")
    }

    private fun ensureWritable() {
        failure?.let { throw it }
        if (locallyClosed || remoteEnded) throw SocketException("Relay connection is closed")
    }

    private fun endRemote() {
        if (remoteEnded) return
        remoteEnded = true
        ready.countDown()
        inbound.offer(Packet.End)
    }

    private fun fail(error: IOException) {
        if (failure == null) failure = error
        remoteEnded = true
        ready.countDown()
        inbound.clear()
        inbound.offer(Packet.End)
        webSocket?.cancel()
    }

    private companion object {
        const val READY_MESSAGE = "DSH1 READY"
        const val CONNECT_TIMEOUT_MILLIS = 10_000L
        const val MAX_RELAY_MESSAGE_BYTES = 256 * 1024
        const val MAX_OUTBOUND_MESSAGE_BYTES = 32 * 1024
        const val INBOUND_QUEUE_CAPACITY = 16
        const val NORMAL_CLOSE = 1000
        val STANDARD_CLOSE_CODES = 1000..1003
        val APPLICATION_CLOSE_CODES = 3000..4999
    }
}

class LinkRelayException internal constructor(internal val failureCode: String) :
    IllegalStateException("Could not connect to the Jiuling Link relay")
