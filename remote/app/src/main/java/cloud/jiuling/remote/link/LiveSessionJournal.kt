package cloud.jiuling.remote.link

import org.json.JSONObject

/** A channel owns one journal. A new channel starts from its own authorized snapshot. */
internal class LiveSessionJournal(private val sessionId: String) {
    var messages: List<RemoteHistoryMessage>? = null
        private set
    private var cursor = -1L

    fun apply(frame: JSONObject): Boolean = when (frame.opt("type")) {
        "snapshot" -> {
            if (messages != null || frame.optJSONObject("header")?.opt("id") != sessionId) invalid()
            val cursorValue = frame.opt("cursor")
            val snapshotCursor = when (cursorValue) {
                is Int -> cursorValue.toLong()
                is Long -> cursorValue
                else -> invalid()
            }
            if (snapshotCursor !in -1..9_007_199_254_740_991L) invalid()
            if (frame.opt("hasMore") !is Boolean) invalid()
            val records = frame.optJSONArray("records") ?: invalid()
            if (records.length() > MAX_SNAPSHOT_RECORDS) invalid()
            var previous = -1L
            val visible = ArrayList<RemoteHistoryMessage>()
            for (index in 0 until records.length()) {
                val record = records.optJSONObject(index) ?: invalid()
                if (record.opt("type") != "event") invalid()
                val event = record.optJSONObject("event") ?: invalid()
                val sequence = event.sequence("seq", minimum = 0)
                if ((index > 0 && sequence != previous + 1) || sequence > snapshotCursor) invalid()
                previous = sequence
                event.visibleMessage()?.let(visible::add)
            }
            if (previous != snapshotCursor) invalid()
            cursor = snapshotCursor
            messages = visible.takeLast(MAX_VISIBLE_MESSAGES)
            true
        }
        "event" -> {
            val current = messages ?: invalid()
            val event = frame.optJSONObject("event") ?: invalid()
            val sequence = event.sequence("seq", minimum = 0)
            if (sequence > cursor + 1) throw CatalogFailure("sequence-gap")
            if (sequence <= cursor) false else {
                cursor = sequence
                val message = event.visibleMessage()
                if (message == null) false else {
                    messages = (current + message).takeLast(MAX_VISIBLE_MESSAGES)
                    true
                }
            }
        }
        "assistant-stream", "question.changed" -> false
        "error" -> throw CatalogFailure(when (frame.opt("code")) {
            "forbidden" -> "forbidden"
            "offline", "disconnected" -> "offline"
            else -> "remote-error"
        })
        else -> invalid()
    }

    private fun invalid(): Nothing = throw CatalogFailure("invalid-response")

    private companion object {
        const val MAX_VISIBLE_MESSAGES = 24
        const val MAX_SNAPSHOT_RECORDS = 4096
    }
}
