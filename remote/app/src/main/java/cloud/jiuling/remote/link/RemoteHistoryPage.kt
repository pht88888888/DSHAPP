package cloud.jiuling.remote.link

import org.json.JSONObject

internal data class HistoryBoundary(val throughSeq: Long, val beforeSeq: Long)

internal data class RemoteHistoryPage(
    val messages: List<RemoteHistoryMessage>,
    val older: HistoryBoundary?,
    val cursor: Long,
)

internal data class RemoteHistoryMessage(val fromUser: Boolean, val text: String, val shortened: Boolean) {
    override fun toString() = "RemoteHistoryMessage(<redacted>)"
}

internal fun decodeHistoryPage(value: JSONObject, boundary: HistoryBoundary?): RemoteHistoryPage {
    val cursor = value.sequence("cursor", minimum = -1)
    if (boundary != null && cursor != boundary.throughSeq) invalidHistory()
    val records = value.optJSONArray("records") ?: invalidHistory()
    val hasMore = value.opt("hasMore") as? Boolean ?: invalidHistory()
    var first = -1L
    var previous = -1L
    val messages = buildList {
        for (index in 0 until records.length()) {
            val record = records.optJSONObject(index) ?: invalidHistory()
            if (record.opt("type") != "event") invalidHistory()
            val event = record.optJSONObject("event") ?: invalidHistory()
            val sequence = event.sequence("seq", minimum = 0)
            if ((index > 0 && sequence != previous + 1) || sequence > cursor ||
                (boundary != null && sequence >= boundary.beforeSeq)) {
                invalidHistory()
            }
            if (index == 0) first = sequence
            previous = sequence
            event.visibleMessage()?.let(::add)
        }
    }
    val expectedLast = boundary?.let { it.beforeSeq - 1 } ?: cursor
    if (previous != expectedLast || (!hasMore && first > 0)) invalidHistory()
    // The first raw event may be hidden in the UI and still marks the next page boundary.
    val older = if (hasMore) {
        if (first <= 0) invalidHistory()
        HistoryBoundary(cursor, first)
    } else null
    return RemoteHistoryPage(messages, older, cursor)
}

internal fun JSONObject.visibleMessage(): RemoteHistoryMessage? {
    val surface = opt("surfaceOp")
    if (surface != null && surface != "append") return null
    val data = optJSONObject("data") ?: return null
    val fromUser = when (opt("type")) {
        "user/message" -> true
        "assistant/message" -> false
        else -> return null
    }
    val message = if (fromUser) {
        if (data.optJSONObject("source")?.opt("kind") != "user") return null
        data
    } else {
        val assistant = data.optJSONObject("message") ?: return null
        if (assistant.opt("role") != "assistant") return null
        assistant
    }
    val content = message.optJSONArray("content") ?: return null
    val text = (0 until content.length()).asSequence()
        .mapNotNull(content::optJSONObject)
        .filter { it.opt("type") == "text" }
        .mapNotNull { it.opt("text") as? String }
        .joinToString("\n")
    if (text.isBlank()) return null
    val shortened = text.length > MAX_MESSAGE_CHARS
    var limit = minOf(text.length, MAX_MESSAGE_CHARS)
    if (shortened && Character.isHighSurrogate(text[limit - 1])) limit--
    return RemoteHistoryMessage(fromUser, text.substring(0, limit), shortened)
}

internal fun JSONObject.sequence(key: String, minimum: Long): Long {
    val sequence = when (val value = opt(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> invalidHistory()
    }
    if (sequence !in minimum..MAX_SAFE_SEQUENCE) invalidHistory()
    return sequence
}

private fun invalidHistory(): Nothing = throw CatalogFailure("invalid-response")

private const val MAX_SAFE_SEQUENCE = 9_007_199_254_740_991L
private const val MAX_MESSAGE_CHARS = 12_000
