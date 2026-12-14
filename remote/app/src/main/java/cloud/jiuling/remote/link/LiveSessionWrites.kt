package cloud.jiuling.remote.link

import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal enum class SessionWrite { SEND, CANCEL }

/** One outstanding mutation on the channel that owns the live session subscription. */
internal class LiveSessionWrites(
    private val channel: PairedLinkChannel,
    private val workspaceId: String,
    private val sessionId: String,
    private val onResult: (SessionWrite, Boolean) -> Unit,
) {
    private val writer = ScheduledThreadPoolExecutor(2).apply { removeOnCancelPolicy = true }
    private var closed = false
    private var pending: Request? = null
    private var timeout: ScheduledFuture<*>? = null

    @Synchronized
    fun submit(action: SessionWrite, text: String? = null): Boolean {
        if (closed || pending != null || (action == SessionWrite.SEND && text.isNullOrBlank())) return false
        val request = Request(UUID.randomUUID().toString(), action)
        val params = JSONObject().put("workspaceId", workspaceId).put("sessionId", sessionId)
            .put("requestId", UUID.randomUUID().toString())
        if (action == SessionWrite.SEND) params.put("text", text)
        val method = if (action == SessionWrite.SEND) "session.send" else "session.cancel"
        val frame = JSONObject().put("v", 1).put("kind", "call").put("id", request.id)
            .put("action", method).put("params", params).toString()
        pending = request
        timeout = writer.schedule({ expire(request) }, 60, TimeUnit.SECONDS)
        writer.execute {
            try {
                channel.sendFrame(frame)
            } catch (_: Exception) {
                expire(request)
            }
        }
        return true
    }

    private fun expire(request: Request) {
        synchronized(this) {
            if (pending !== request || closed) return
            closed = true
        }
        channel.abort()
    }

    @Synchronized
    fun receive(frame: JSONObject) {
        val request = pending ?: throw CatalogFailure("invalid-response")
        if (closed || frame.opt("id") != request.id) throw CatalogFailure("invalid-response")
        val accepted = when (frame.opt("ok")) {
            true -> {
                if (frame.optJSONObject("value")?.opt("accepted") != true) throw CatalogFailure("unconfirmed")
                true
            }
            false -> {
                val code = frame.optJSONObject("error")?.opt("code") as? String ?: throw CatalogFailure("unconfirmed")
                if (code in setOf("outcome_unknown", "unconfirmed", "forbidden", "host_error")) {
                    throw CatalogFailure("unconfirmed")
                }
                false
            }
            else -> throw CatalogFailure("unconfirmed")
        }
        timeout?.cancel(false)
        timeout = null
        pending = null
        onResult(request.action, accepted)
    }

    /** Report an unresolved write and prevent this instance from accepting queued or future sends. */
    @Synchronized
    fun finish(): Boolean {
        closed = true
        writer.shutdownNow()
        val unresolved = pending != null
        pending = null
        return unresolved
    }

    private data class Request(val id: String, val action: SessionWrite)
}
