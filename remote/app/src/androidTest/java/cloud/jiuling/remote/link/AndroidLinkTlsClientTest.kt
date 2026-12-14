package cloud.jiuling.remote.link

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.Signature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidLinkTlsClientTest {
    @Test
    fun relayHandshakeCarriesPinnedTls13AlpnAndKeystoreIdentityToNodePeer() {
        val arguments = InstrumentationRegistry.getArguments()
        val serverPin = arguments.getString("serverPin") ?: error("Missing server pin")
        val route = arguments.getString("route") ?: error("Missing relay route")
        val relayUrl = arguments.getString("relayUrl") ?: error("Missing relay URL")
        assertTrue(serverPin.matches(Regex("[A-Za-z0-9_-]{43}")))
        assertTrue(route.matches(Regex("[A-Za-z0-9_-]{32}")))

        val alias = "jiuling-link-tls-test-identity"
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keyStore.deleteEntry(alias)
        var transport: Socket? = null
        var secure: LinkTlsChannel? = null
        try {
            val identity = AndroidLinkIdentityStore(alias).loadOrCreate()
            val baseSocket = AndroidLinkRelayTransport(relayUrl).connect(route)
            transport = baseSocket
            secure = AndroidLinkTlsClient(identity).connect(baseSocket, "localhost", serverPin)
            assertEquals("TLSv1.3", secure.protocol)
            assertEquals("dsh-link-v1", secure.applicationProtocol)
            val writer = OutputStreamWriter(secure.outputStream, StandardCharsets.UTF_8)
            val reader = BufferedReader(InputStreamReader(secure.inputStream, StandardCharsets.UTF_8))
            writer.write("phone:${identity.pin}\n")
            writer.flush()
            assertEquals("desktop:TLSv1.3:dsh-link-v1:${identity.pin}", reader.readLine())
            assertEquals(-1, secure.inputStream.read())
            assertEquals(-1, secure.inputStream.read())
        } finally {
            try { secure?.close() } catch (_: Exception) { }
            try { transport?.close() } catch (_: Exception) { }
            keyStore.deleteEntry(alias)
        }
    }

    @Test
    fun relaySocketPreservesBinaryByteStreamAfterDsh1Ready() {
        val args = InstrumentationRegistry.getArguments()
        val route = args.getString("route") ?: error("Missing relay route")
        val relayUrl = args.getString("relayUrl") ?: error("Missing relay URL")
        val socket = AndroidLinkRelayTransport(relayUrl).connect(route)
        try {
            socket.soTimeout = 5_000
            val payload = ByteArray(32 * 1024 + 3) { (it * 31).toByte() }
            socket.outputStream.write(payload)
            socket.outputStream.flush()
            val echo = ByteArray(payload.size)
            var offset = 0
            while (offset < echo.size) {
                val count = socket.inputStream.read(echo, offset, echo.size - offset)
                if (count < 0) error("Relay closed before all echo bytes arrived")
                offset += count
            }
            assertTrue(payload.contentEquals(echo))
        } finally {
            socket.close()
        }
    }

    @Test
    fun androidKeystoreP256IdentityCanSignTlsProof() {
        val alias = "jiuling-link-tls-test-signature"
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keyStore.deleteEntry(alias)
        try {
            val identity = AndroidLinkIdentityStore(alias).loadOrCreate()
            val message = "dsh-link-v1 signature check".toByteArray(StandardCharsets.UTF_8)
            val signer = Signature.getInstance("SHA256withECDSA").apply {
                initSign(identity.privateKey)
                update(message)
            }
            val proof = signer.sign()
            val verifier = Signature.getInstance("SHA256withECDSA").apply {
                initVerify(identity.certificate.publicKey)
                update(message)
            }
            assertTrue(verifier.verify(proof))
            assertNull(identity.privateKey.encoded)
        } finally {
            keyStore.deleteEntry(alias)
        }
    }
}
