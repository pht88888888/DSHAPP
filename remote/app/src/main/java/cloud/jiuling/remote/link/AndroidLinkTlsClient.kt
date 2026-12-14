package cloud.jiuling.remote.link

import android.os.Build
import androidx.annotation.RequiresApi
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.KeyStore
import java.security.Principal
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLException
import javax.net.ssl.SSLParameters
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/** TLS 1.3 client over an arbitrary byte-stream transport (including WebSocket relay streams). */
class AndroidLinkTlsClient(private val identity: LinkLocalIdentity) {
    fun connect(transport: Socket, peerHost: String, expectedPeerPin: String): LinkTlsChannel {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw LinkTlsException("tls13-unavailable")
        if (!PIN_PATTERN.matches(expectedPeerPin) || peerHost.isBlank()) throw LinkTlsException("invalid-input")
        var channel: LinkTlsChannel? = null
        try {
            val context = SSLContext.getInstance("TLS").apply {
                init(
                    arrayOf(keyManagerFor(identity)),
                    arrayOf(PinnedPeerTrustManager(expectedPeerPin)),
                    SecureRandom(),
                )
            }
            val engine = context.createSSLEngine(peerHost, transport.port).apply {
                useClientMode = true
                enabledProtocols = arrayOf(TLS_VERSION)
                sslParameters = sslParameters.apply { applicationProtocols = arrayOf(ALPN) }
            }
            channel = LinkTlsChannel(engine, transport).also { it.handshake(HANDSHAKE_TIMEOUT_MS) }
            val session = engine.session
            if (session.protocol != TLS_VERSION || engine.applicationProtocol != ALPN) {
                throw LinkTlsException("protocol-negotiation")
            }
            val localCertificate = session.localCertificates?.firstOrNull() as? X509Certificate
                ?: throw LinkTlsException("client-certificate-missing")
            if (!samePin(identity.pin, spkiPin(localCertificate))) throw LinkTlsException("client-identity-mismatch")
            val peerCertificate = session.peerCertificates.firstOrNull() as? X509Certificate
                ?: throw LinkTlsException("peer-certificate-missing")
            peerCertificate.checkValidity()
            if (!samePin(expectedPeerPin, spkiPin(peerCertificate))) throw LinkTlsException("peer-pin-mismatch")
            transport.soTimeout = 0
            return channel
        } catch (error: LinkTlsException) {
            try { channel?.close() } catch (_: Exception) { }
            try { transport.close() } catch (_: Exception) { }
            throw error
        } catch (error: Exception) {
            try { channel?.close() } catch (_: Exception) { }
            try { transport.close() } catch (_: Exception) { }
            throw LinkTlsException(exceptionTypeChain(error))
        }
    }

    private fun keyManagerFor(identity: LinkLocalIdentity): X509ExtendedKeyManager {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, null)
        }
        val delegate = factory.keyManagers.filterIsInstance<X509ExtendedKeyManager>().firstOrNull()
            ?: throw LinkTlsException("client-keymanager-unavailable")
        return PinnedIdentityKeyManager(delegate, identity.pin)
    }

    private class PinnedIdentityKeyManager(
        private val delegate: X509ExtendedKeyManager,
        private val identityPin: String,
    ) : X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
            delegate.getClientAliases(keyType, issuers)?.filter(::matchesAlias)?.toTypedArray()

        override fun chooseClientAlias(
            keyType: Array<out String>?,
            issuers: Array<out Principal>?,
            socket: Socket?,
        ): String? = delegate.chooseClientAlias(keyType, issuers, socket).takeIf(::matchesAlias)

        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
            if (matchesAlias(alias)) delegate.getCertificateChain(alias) else null
        override fun getPrivateKey(alias: String?) = if (matchesAlias(alias)) delegate.getPrivateKey(alias) else null

        override fun chooseEngineClientAlias(
            keyType: Array<out String>?,
            issuers: Array<out Principal>?,
            engine: SSLEngine?,
        ): String? = delegate.chooseEngineClientAlias(keyType, issuers, engine).takeIf(::matchesAlias)

        override fun chooseEngineServerAlias(
            keyType: String?,
            issuers: Array<out Principal>?,
            engine: SSLEngine?,
        ): String? = null

        private fun matchesAlias(alias: String?): Boolean {
            val certificate = alias?.let(delegate::getCertificateChain)?.firstOrNull() as? X509Certificate
                ?: return false
            return samePin(identityPin, spkiPin(certificate))
        }
    }

    private class PinnedPeerTrustManager(private val expectedPin: String) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException()
            leaf.checkValidity()
            if (!samePin(expectedPin, spkiPin(leaf))) throw CertificateException()
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException()
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        private const val TLS_VERSION = "TLSv1.3"
        private const val ALPN = "dsh-link-v1"
        private const val HANDSHAKE_TIMEOUT_MS = 15_000
        private val PIN_PATTERN = Regex("[A-Za-z0-9_-]{43}")

        private fun exceptionTypeChain(error: Throwable): String {
            val names = ArrayList<String>(4)
            var current: Throwable? = error
            while (current != null && names.size < 4) {
                names += current.javaClass.simpleName.ifEmpty { "Throwable" }
                current = current.cause
            }
            return names.joinToString("+")
        }

        private fun spkiPin(certificate: X509Certificate): String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded))

        private fun samePin(expected: String, actual: String): Boolean = MessageDigest.isEqual(
            expected.toByteArray(Charsets.US_ASCII),
            actual.toByteArray(Charsets.US_ASCII),
        )
    }
}

/** A TLS-protected stream backed by SSLEngine rather than a descriptor-bound SSLSocket. */
class LinkTlsChannel internal constructor(
    private val engine: SSLEngine,
    private val transport: Socket,
) : Closeable {
    val protocol: String get() = engine.session.protocol
    @get:RequiresApi(Build.VERSION_CODES.Q)
    val applicationProtocol: String get() = engine.applicationProtocol
    private val wrapLock = Any()
    private val unwrapLock = Any()
    private var networkInput = ByteBuffer.allocate(engine.session.packetBufferSize * 2).apply { limit(0) }
    private var applicationInput = ByteBuffer.allocate(engine.session.applicationBufferSize).apply { limit(0) }
    private val networkOutput = transport.getOutputStream()
    private val networkStream = transport.getInputStream()
    private var inputEnded = false
    private var inputFailure: Exception? = null
    private var outputFailure: IOException? = null
    private var handshakeDeadlineNanos: Long? = null
    @Volatile private var readDeadlineNanos: Long? = null

    internal fun setReadDeadline(deadlineNanos: Long?) {
        readDeadlineNanos = deadlineNanos
    }

    val inputStream: InputStream = object : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            val count = read(one, 0, 1)
            return if (count < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (offset < 0 || length < 0 || length > bytes.size - offset) throw IndexOutOfBoundsException()
            if (length == 0) return 0
            synchronized(unwrapLock) {
                inputFailure?.let { throw it }
                while (!applicationInput.hasRemaining()) {
                    if (!unwrapApplicationData()) return -1
                }
                val count = minOf(length, applicationInput.remaining())
                applicationInput.get(bytes, offset, count)
                return count
            }
        }

        override fun close() = this@LinkTlsChannel.close()
    }

    val outputStream: OutputStream = object : OutputStream() {
        override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (offset < 0 || length < 0 || length > bytes.size - offset) throw IndexOutOfBoundsException()
            if (length == 0) return
            synchronized(wrapLock) {
                outputFailure?.let { throw it }
                try {
                    val source = ByteBuffer.wrap(bytes, offset, length)
                    while (source.hasRemaining()) wrapApplicationData(source)
                } catch (error: Exception) {
                    val terminal = error as? IOException ?: IOException("TLS output failed", error)
                    outputFailure = terminal
                    try { transport.close() } catch (_: Exception) { }
                    throw terminal
                }
            }
        }

        override fun flush() {
            synchronized(wrapLock) {
                outputFailure?.let { throw it }
                try { networkOutput.flush() } catch (error: IOException) {
                    outputFailure = error
                    try { transport.close() } catch (_: Exception) { }
                    throw error
                }
            }
        }
        override fun close() = this@LinkTlsChannel.close()
    }

    fun handshake(timeoutMillis: Int) {
        require(timeoutMillis > 0)
        handshakeDeadlineNanos = System.nanoTime() + timeoutMillis * 1_000_000L
        try {
            transport.soTimeout = timeoutMillis
            engine.beginHandshake()
            while (true) {
                when (engine.handshakeStatus) {
                    SSLEngineResult.HandshakeStatus.NEED_TASK -> runDelegatedTasks()
                    SSLEngineResult.HandshakeStatus.NEED_WRAP -> wrapHandshakeBytes()
                    SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> unwrapHandshakeBytes()
                    SSLEngineResult.HandshakeStatus.FINISHED,
                    SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING -> return
                }
            }
        } finally {
            handshakeDeadlineNanos = null
        }
    }

    internal fun abort() = transport.close()

    override fun close() {
        try {
            synchronized(wrapLock) {
                engine.closeOutbound()
                while (!engine.isOutboundDone) wrapHandshakeBytes()
                networkOutput.flush()
            }
        } catch (_: Exception) { }
        transport.close()
    }

    private fun wrapHandshakeBytes() {
        var output = ByteBuffer.allocate(engine.session.packetBufferSize)
        while (true) {
            output.clear()
            val result = engine.wrap(EMPTY_BUFFER.duplicate(), output)
            if (result.status == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                output = ByteBuffer.allocate(output.capacity() * 2)
                continue
            }
            if (result.status == SSLEngineResult.Status.CLOSED && !engine.isOutboundDone) {
                throw SSLException("TLS engine closed during handshake")
            }
            writeNetwork(output)
            if (result.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_TASK) runDelegatedTasks()
            if (result.bytesConsumed() == 0 && result.bytesProduced() == 0 &&
                result.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_WRAP) {
                throw SSLException("TLS handshake wrap made no progress")
            }
            return
        }
    }

    private fun unwrapHandshakeBytes() {
        if (engine.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_UNWRAP && !networkInput.hasRemaining()) {
            readNetwork()
        }
        var application = ByteBuffer.allocate(engine.session.applicationBufferSize)
        while (true) {
            application.clear()
            val result = engine.unwrap(networkInput, application)
            if (result.status == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                application = ByteBuffer.allocate(application.capacity() * 2)
                continue
            }
            if (application.position() > 0) appendApplicationData(application)
            when (result.status) {
                SSLEngineResult.Status.BUFFER_UNDERFLOW -> readNetwork()
                SSLEngineResult.Status.CLOSED -> throw SSLException("TLS peer closed during handshake")
                SSLEngineResult.Status.OK -> Unit
                SSLEngineResult.Status.BUFFER_OVERFLOW -> error("handled above")
            }
            if (result.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_TASK) runDelegatedTasks()
            if (result.bytesConsumed() == 0 && result.bytesProduced() == 0 &&
                result.status == SSLEngineResult.Status.OK) {
                throw SSLException("TLS handshake made no progress")
            }
            return
        }
    }

    private fun unwrapApplicationData(): Boolean {
        if (inputEnded) return false
        applicationInput.clear()
        try {
            while (true) {
                if (!networkInput.hasRemaining()) readNetwork()
                val result = engine.unwrap(networkInput, applicationInput)
                when (result.status) {
                    SSLEngineResult.Status.BUFFER_UNDERFLOW -> readNetwork()
                    SSLEngineResult.Status.BUFFER_OVERFLOW -> {
                        val larger = ByteBuffer.allocate(applicationInput.capacity() * 2)
                        applicationInput.flip()
                        larger.put(applicationInput)
                        applicationInput = larger
                    }
                    SSLEngineResult.Status.CLOSED -> {
                        inputEnded = true
                        if (applicationInput.position() == 0) {
                            applicationInput.limit(0)
                            return false
                        }
                    }
                    SSLEngineResult.Status.OK -> Unit
                }
                if (result.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_TASK) runDelegatedTasks()
                if (applicationInput.position() > 0) {
                    applicationInput.flip()
                    return true
                }
                if (result.status == SSLEngineResult.Status.CLOSED) {
                    applicationInput.limit(0)
                    return false
                }
                if (result.bytesConsumed() == 0 && result.bytesProduced() == 0 &&
                    result.status == SSLEngineResult.Status.OK) {
                    throw SSLException("TLS record made no progress")
                }
            }
        } catch (error: Exception) {
            applicationInput.limit(0)
            inputFailure = error
            inputEnded = true
            throw error
        }
    }

    private fun wrapApplicationData(source: ByteBuffer) {
        var output = ByteBuffer.allocate(engine.session.packetBufferSize)
        while (true) {
            output.clear()
            val result = engine.wrap(source, output)
            if (result.status == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                output = ByteBuffer.allocate(output.capacity() * 2)
                continue
            }
            if (result.status == SSLEngineResult.Status.CLOSED) {
                writeNetwork(output)
                throw SSLException("TLS channel is closed")
            }
            if (result.status == SSLEngineResult.Status.BUFFER_UNDERFLOW) throw SSLException("TLS wrap underflow")
            writeNetwork(output)
            if (result.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_TASK) runDelegatedTasks()
            if (result.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_WRAP && !source.hasRemaining()) {
                wrapHandshakeBytes()
            }
            if (result.bytesConsumed() > 0 || !source.hasRemaining()) return
            if (result.bytesProduced() == 0) throw SSLException("TLS wrap made no progress")
        }
    }

    private fun readNetwork() {
        val deadlines = listOfNotNull(handshakeDeadlineNanos, readDeadlineNanos)
        if (deadlines.isNotEmpty()) {
            val remainingNanos = deadlines.minOrNull()!! - System.nanoTime()
            if (remainingNanos <= 0L) throw SocketTimeoutException("TLS read deadline exceeded")
            val remainingMillis = ((remainingNanos + 999_999L) / 1_000_000L).coerceAtMost(Int.MAX_VALUE.toLong())
            transport.soTimeout = maxOf(1, remainingMillis.toInt())
        }
        networkInput.compact()
        if (!networkInput.hasRemaining()) {
            val larger = ByteBuffer.allocate(networkInput.capacity() * 2)
            networkInput.flip()
            larger.put(networkInput)
            networkInput = larger
        }
        val count = networkStream.read(networkInput.array(), networkInput.position(), networkInput.remaining())
        if (count < 0) throw EOFException("TLS relay stream ended")
        if (count == 0) throw IOException("TLS relay stream returned no bytes")
        networkInput.position(networkInput.position() + count)
        networkInput.flip()
    }

    private fun writeNetwork(buffer: ByteBuffer) {
        buffer.flip()
        if (buffer.hasRemaining()) {
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            networkOutput.write(bytes)
            networkOutput.flush()
        }
    }

    private fun appendApplicationData(buffer: ByteBuffer) {
        buffer.flip()
        val combined = ByteBuffer.allocate(applicationInput.remaining() + buffer.remaining())
        combined.put(applicationInput)
        combined.put(buffer)
        combined.flip()
        applicationInput = combined
    }

    private fun runDelegatedTasks() {
        while (true) (engine.delegatedTask ?: break).run()
    }

    companion object {
        private val EMPTY_BUFFER = ByteBuffer.allocate(0)
    }
}

class LinkTlsException internal constructor(
    internal val failureCode: String,
) : IllegalStateException("Could not establish the secure Jiuling Link channel")
