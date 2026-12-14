package cloud.jiuling.remote.link

import org.json.JSONObject
import java.io.Closeable
import java.io.EOFException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/** Establishes a Jiuling Link v1 channel with a new invitation or a saved peer. */
class AndroidLinkPairingClient(
    private val relayUrl: String = AndroidLinkRelayTransport.OFFICIAL_RELAY_URL,
    private val deviceName: String = DEFAULT_DEVICE_NAME,
) {
    fun pair(identity: LinkLocalIdentity, invitationCode: String): PairedLinkChannel {
        val invitation = LinkInvitationParser.parse(invitationCode)
        val remaining = invitation.expiresAtEpochMillis - System.currentTimeMillis()
        if (remaining <= 0) throw PairingFailure("expired")
        return connect(identity, invitation.desktopPin, invitation.route, DEFAULT_COMPUTER_NAME,
            invitation.secretForProtocol(), linkDeadlineAfter(remaining))
    }

    internal fun resume(identity: LinkLocalIdentity, peer: LinkPeerGrant): PairedLinkChannel {
        if (identity.pin != peer.phonePin) throw LinkIdentityException()
        return connect(identity, peer.pin, peer.route, peer.name, null, null)
    }

    private fun connect(
        identity: LinkLocalIdentity,
        desktopPin: String,
        route: String,
        savedName: String,
        invitationSecret: String?,
        invitationDeadline: Long?,
    ): PairedLinkChannel {
        if (!isValidLinkDeviceName(deviceName)) throw PairingFailure("invalid-name")
        var transport: Socket? = null
        var secure: LinkTlsChannel? = null
        try {
            transport = AndroidLinkRelayTransport(relayUrl).connect(route)
            secure = AndroidLinkTlsClient(identity).connect(transport, PEER_HOST, desktopPin)
            val authorizationDeadline = invitationDeadline ?: linkDeadlineAfter(READY_TIMEOUT_MS)
            checkLinkDeadline(authorizationDeadline)
            val auth = JSONObject()
                .put("t", if (invitationSecret == null) "resume" else "pair")
                .put("name", deviceName)
                .put("liveness", LIVENESS_VERSION)
            if (invitationSecret != null) auth.put("secret", invitationSecret)
            writeFrame(secure, auth.toString())

            val approval = JSONObject(readFrame(secure, authorizationDeadline))
            val approvedRoute = approval.opt("route") as? String
            val nonce = approval.opt("nonce") as? String
            if (approval.opt("t") != "approved" || approvedRoute == null || nonce == null ||
                !ROUTE_PATTERN.matches(approvedRoute) || !ROUTE_PATTERN.matches(nonce) ||
                ((approvedRoute == route) != (invitationSecret == null))) {
                throw PairingFailure("invalid-approval")
            }
            val computerName = if (approval.has("deviceName")) {
                (approval.opt("deviceName") as? String)?.takeIf(::isValidLinkDeviceName)
                    ?: throw PairingFailure("invalid-approval")
            } else savedName
            val liveness = approval.opt("liveness") == LIVENESS_VERSION
            val readyDeadline = minOf(invitationDeadline ?: Long.MAX_VALUE, linkDeadlineAfter(READY_TIMEOUT_MS))
            val ack = JSONObject().put("t", "ack").put("nonce", nonce)
            if (liveness) ack.put("liveness", LIVENESS_VERSION)
            checkLinkDeadline(readyDeadline)
            writeFrame(secure, ack.toString())
            if (JSONObject(readFrame(secure, readyDeadline)).opt("t") != "ready") {
                throw PairingFailure("invalid-ready")
            }
            transport.soTimeout = 0
            return PairedLinkChannel(desktopPin, approvedRoute, computerName, liveness, secure)
        } catch (error: Exception) {
            runCatching { secure?.close() }
            runCatching { transport?.close() }
            if (invitationDeadline != null && invitationDeadline - System.nanoTime() <= 0) throw PairingFailure("expired")
            if (error is PairingFailure || error is LinkTlsException) throw error
            throw PairingFailure("connection-failed")
        }
    }

    private companion object {
        const val PEER_HOST = "localhost"
        const val LIVENESS_VERSION = 1
        const val READY_TIMEOUT_MS = 15_000L
        const val DEFAULT_DEVICE_NAME = "Android phone"
        const val DEFAULT_COMPUTER_NAME = "Desktop"
        val ROUTE_PATTERN = Regex("[A-Za-z0-9_-]{32}")
    }
}

/** The authenticated transport after approval. Callers own it and must close it. */
class PairedLinkChannel internal constructor(
    val desktopPin: String,
    val route: String,
    val computerName: String,
    val livenessNegotiated: Boolean,
    private val tls: LinkTlsChannel,
) : Closeable {
    fun sendFrame(jsonObject: String) = writeFrame(tls, jsonObject)

    fun receiveFrame(): String = readFrame(tls, null)

    internal fun receiveFrame(deadlineNanos: Long): String = readFrame(tls, deadlineNanos)

    internal fun abort() = tls.abort()

    override fun close() = tls.close()
}

internal fun linkDeadlineAfter(millis: Long): Long = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)

private fun checkLinkDeadline(deadlineNanos: Long?) {
    if (deadlineNanos != null && deadlineNanos - System.nanoTime() <= 0) {
        throw SocketTimeoutException("Jiuling Link response timed out")
    }
}

private fun writeFrame(channel: LinkTlsChannel, jsonObject: String) {
    channel.outputStream.write(LinkFrameCodec.encode(jsonObject))
    channel.outputStream.flush()
}

private fun readFrame(channel: LinkTlsChannel, deadlineNanos: Long?): String {
    val input = channel.inputStream
    fun readFully(buffer: ByteArray, start: Int) {
        var offset = start
        while (offset < buffer.size) {
            checkLinkDeadline(deadlineNanos)
            val count = input.read(buffer, offset, buffer.size - offset)
            if (count < 0) throw EOFException("Jiuling Link peer disconnected")
            offset += count
        }
    }

    channel.setReadDeadline(deadlineNanos)
    try {
        val header = ByteArray(4)
        readFully(header, 0)
        val length = java.nio.ByteBuffer.wrap(header).int
        if (length !in 1..LinkFrameCodec.MAX_JSON_BYTES) throw LinkFrameException()
        val frame = ByteArray(header.size + length)
        header.copyInto(frame)
        readFully(frame, header.size)
        checkLinkDeadline(deadlineNanos)
        return LinkFrameCodec.decode(frame)
    } finally {
        channel.setReadDeadline(null)
    }
}

class PairingFailure internal constructor(
    internal val failureCode: String,
) : IllegalStateException("Could not authenticate this device with the desktop DSH")
