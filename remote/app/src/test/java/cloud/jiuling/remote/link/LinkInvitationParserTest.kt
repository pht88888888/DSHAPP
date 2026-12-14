package cloud.jiuling.remote.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.fail

class LinkInvitationParserTest {
    private val now = 1_700_000_000_000L
    private val route = "A".repeat(32)
    private val pin = "B".repeat(43)
    private val secret = "C".repeat(43)
    private fun code(expires: Long = now + 300_000) = "dsh-link:1:$route.$pin.$secret.$expires"

    @Test
    fun parsesProtocolV1FieldsWithoutExposingSecretsInToString() {
        val invitation = LinkInvitationParser.parse(code(), now)
        assertEquals(route, invitation.route)
        assertEquals(pin, invitation.desktopPin)
        assertEquals(now + 300_000, invitation.expiresAtEpochMillis)
        assertEquals(secret, invitation.secretForProtocol())
        assertFalse(invitation.toString().contains(secret))
        assertFalse(invitation.toString().contains(pin))
    }

    @Test
    fun rejectsMalformedPrefixFieldCountsAndLengths() {
        val malformed = listOf(
            "DSH-LINK:1:$route.$pin.$secret.${now + 300_000}",
            "dsh-link:2:$route.$pin.$secret.${now + 300_000}",
            "dsh-link:1:$route.$pin.$secret.${now + 300_000}.extra",
            "dsh-link:1:${"A".repeat(31)}.$pin.$secret.${now + 300_000}",
            "dsh-link:1:$route.${"B".repeat(42)}.$secret.${now + 300_000}",
            "dsh-link:1:$route.$pin.${"C".repeat(42)}.${now + 300_000}",
            "dsh-link:1:$route.$pin.$secret.not-a-time",
            "x".repeat(201),
        )
        malformed.forEach { raw ->
            try {
                LinkInvitationParser.parse(raw, now)
                fail("Malformed invitation must be rejected")
            } catch (error: InvitationParseException) {
                assertEquals(InvitationParseFailure.INVALID_FORMAT, error.failure)
            }
        }
    }

    @Test
    fun expiryMustBeFutureAndWithinTheProtocolWindow() {
        assertFailure(InvitationParseFailure.EXPIRED) { LinkInvitationParser.parse(code(now), now) }
        assertFailure(InvitationParseFailure.EXPIRY_TOO_FAR) { LinkInvitationParser.parse(code(now + 600_001), now) }
        assertEquals(now + 600_000, LinkInvitationParser.parse(code(now + 600_000), now).expiresAtEpochMillis)
    }

    @Test
    fun exceptionsDoNotEchoInvitationMaterial() {
        val error = try {
            LinkInvitationParser.parse("dsh-link:1:$route.$pin.$secret.not-a-time", now)
            fail("Expected parser error")
            return
        } catch (failure: InvitationParseException) {
            failure
        }
        assertTrue(error.message.orEmpty().contains("invitation"))
        assertFalse(error.message.orEmpty().contains(secret))
    }

    private fun assertFailure(expected: InvitationParseFailure, block: () -> Unit) {
        try {
            block()
            fail("Expected $expected")
        } catch (error: InvitationParseException) {
            assertEquals(expected, error.failure)
        }
    }
}
