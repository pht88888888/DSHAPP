package cloud.jiuling.remote.link

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore

@RunWith(AndroidJUnit4::class)
class AndroidLinkPairingClientTest {
    @Test
    fun completesV1InvitationApprovalAckReadyAndPreservesAuthenticatedChannel() {
        val args = InstrumentationRegistry.getArguments()
        val invitationCode = args.getString("invitation") ?: error("Missing one-use test invitation")
        val relayUrl = args.getString("relayUrl") ?: error("Missing relay URL")
        val expectedPin = LinkInvitationParser.parse(invitationCode).desktopPin
        val initialRoute = LinkInvitationParser.parse(invitationCode).route
        val alias = "jiuling-link-pairing-test-identity"
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        keyStore.deleteEntry(alias)
        var channel: PairedLinkChannel? = null
        try {
            val identity = AndroidLinkIdentityStore(alias).loadOrCreate()
            channel = AndroidLinkPairingClient(relayUrl, "Huawei test phone").pair(identity, invitationCode)
            assertEquals(expectedPin, channel.desktopPin)
            assertNotEquals(initialRoute, channel.route)
            assertTrue(channel.route.matches(Regex("[A-Za-z0-9_-]{32}")))
            assertEquals("Desktop protocol test", channel.computerName)
            assertTrue(channel.livenessNegotiated)

            channel.sendFrame(JSONObject().put("t", "pair-test-echo").put("value", "from-phone").toString())
            val response = JSONObject(channel.receiveFrame())
            assertEquals("pair-test-echo", response.getString("t"))
            assertEquals("from-desktop", response.getString("value"))
            channel.sendFrame(JSONObject().put("t", "pair-test-ack").put("value", "received").toString())
        } finally {
            try { channel?.close() } catch (_: Exception) { }
            keyStore.deleteEntry(alias)
        }
    }
}
