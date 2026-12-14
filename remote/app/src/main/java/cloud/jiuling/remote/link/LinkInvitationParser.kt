package cloud.jiuling.remote.link

private const val INVITATION_PREFIX = "dsh-link:1:"
private const val MAX_INVITATION_LENGTH = 200
private const val MAX_FUTURE_MILLIS = 600_000L

/** One-use, time-bounded transport input. Do not log this value or persist it. */
class LinkInvitation internal constructor(
    val route: String,
    val desktopPin: String,
    private val secret: String,
    val expiresAtEpochMillis: Long,
) {
    internal fun secretForProtocol(): String = secret

    override fun toString(): String = "LinkInvitation(route=<redacted>, desktopPin=<redacted>, secret=<redacted>, expiresAtEpochMillis=$expiresAtEpochMillis)"
}

enum class InvitationParseFailure { INVALID_FORMAT, EXPIRED, EXPIRY_TOO_FAR }

class InvitationParseException(val failure: InvitationParseFailure) : IllegalArgumentException("Invalid or expired Jiuling Link invitation")

/** Mirrors protocol/identity.mjs decodeInvitation; cryptographic pin verification remains in TLS. */
object LinkInvitationParser {
    private val routePattern = Regex("^[A-Za-z0-9_-]{32}$")
    private val pinPattern = Regex("^[A-Za-z0-9_-]{43}$")
    private val expiryPattern = Regex("^[0-9]{13}$")

    fun parse(code: String, nowEpochMillis: Long = System.currentTimeMillis()): LinkInvitation {
        if (nowEpochMillis < 0 || code.length > MAX_INVITATION_LENGTH || !code.startsWith(INVITATION_PREFIX)) {
            throw InvitationParseException(InvitationParseFailure.INVALID_FORMAT)
        }
        val fields = code.substring(INVITATION_PREFIX.length).split('.')
        if (fields.size != 4) throw InvitationParseException(InvitationParseFailure.INVALID_FORMAT)
        val (route, pin, secret, expiryText) = fields
        if (!routePattern.matches(route) || !pinPattern.matches(pin) || !pinPattern.matches(secret) ||
            !expiryPattern.matches(expiryText)) {
            throw InvitationParseException(InvitationParseFailure.INVALID_FORMAT)
        }
        val expiresAt = expiryText.toLongOrNull()
            ?: throw InvitationParseException(InvitationParseFailure.INVALID_FORMAT)
        if (expiresAt <= nowEpochMillis) throw InvitationParseException(InvitationParseFailure.EXPIRED)
        if (expiresAt - nowEpochMillis > MAX_FUTURE_MILLIS) {
            throw InvitationParseException(InvitationParseFailure.EXPIRY_TOO_FAR)
        }
        return LinkInvitation(route, pin, secret, expiresAt)
    }
}
