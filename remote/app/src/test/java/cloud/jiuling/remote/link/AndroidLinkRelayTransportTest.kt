package cloud.jiuling.remote.link

import org.junit.Assert.assertThrows
import org.junit.Test

class AndroidLinkRelayTransportTest {
    @Test
    fun rejectsMalformedRouteBeforeOpeningANetworkConnection() {
        assertThrows(LinkRelayException::class.java) {
            AndroidLinkRelayTransport().connect("not-a-route")
        }
    }

    @Test
    fun refusesCleartextOrModifiedRelayEndpointsOutsideLoopback() {
        val route = "0123456789abcdefghijklmnopqrstuv"
        val invalidUrls = listOf(
            "ws://relay.example/v1/relay",
            "wss://link.jiuling.cloud/other",
            "wss://user@link.jiuling.cloud/v1/relay",
            "wss://link.jiuling.cloud/v1/relay?debug=1",
            "wss://link.jiuling.cloud/v1/relay#fragment",
        )
        invalidUrls.forEach { url ->
            assertThrows(url, LinkRelayException::class.java) {
                AndroidLinkRelayTransport(url).connect(route)
            }
        }
    }

    @Test
    fun permitsLoopbackCleartextForIsolatedDeviceTests() {
        val route = "0123456789abcdefghijklmnopqrstuv"
        assertThrows(java.io.IOException::class.java) {
            AndroidLinkRelayTransport("ws://127.0.0.1:65534/v1/relay").connect(route)
        }
    }
}
