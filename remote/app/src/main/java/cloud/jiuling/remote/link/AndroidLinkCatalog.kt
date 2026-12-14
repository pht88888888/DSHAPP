package cloud.jiuling.remote.link

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

internal data class RemoteWorkspace(val id: String, val title: String)
internal data class RemoteSession(val id: String, val title: String, val running: Boolean)

/** Sequential RPC and session events on a freshly authenticated channel. */
internal class AndroidLinkCatalog(private val channel: PairedLinkChannel, private val forgetPeer: () -> Unit) {
    fun listWorkspaces(): List<RemoteWorkspace> = list("workspace.list", JSONObject()) { item ->
        RemoteWorkspace(item.identifier("id"), item.title())
    }

    fun listSessions(workspace: RemoteWorkspace): List<RemoteSession> =
        list("session.list", JSONObject().put("workspaceId", workspace.id)) { item ->
            RemoteSession(item.identifier("sessionId"), item.title(), item.opt("running") as? Boolean ?: invalid())
        }

    fun history(workspace: RemoteWorkspace, session: RemoteSession, boundary: HistoryBoundary?): RemoteHistoryPage {
        val params = JSONObject()
            .put("workspaceId", workspace.id)
            .put("sessionId", session.id)
            .put("maxMessages", 12)
        if (boundary != null) {
            params.put("throughSeq", boundary.throughSeq)
            params.put("beforeSeq", boundary.beforeSeq)
        }
        return decodeHistoryPage(call("session.history", params), boundary)
    }

    fun follow(
        workspace: RemoteWorkspace,
        session: RemoteSession,
        onWriteResult: (SessionWrite, Boolean) -> Unit,
        onMessages: (LiveSessionWrites, List<RemoteHistoryMessage>) -> Unit,
    ): Nothing {
        val subscription = UUID.randomUUID().toString()
        val params = JSONObject().put("workspaceId", workspace.id).put("sessionId", session.id)
            .put("subscriptionId", subscription)
        val journal = LiveSessionJournal(session.id)
        val openingDeadline = linkDeadlineAfter(60_000)
        fun apply(event: JSONObject): Boolean =
            journal.applyPush(event, workspace.id, session.id, subscription)
        val result = call("session.subscribe", params, openingDeadline) { apply(it) }
        if (result.opt("subscriptionId") != subscription) invalid()
        val writes = LiveSessionWrites(channel, workspace.id, session.id, onWriteResult)
        try {
            journal.messages?.let { onMessages(writes, it) }
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val deadline = if (journal.messages == null) openingDeadline
                    else if (channel.livenessNegotiated) linkDeadlineAfter(15_000) else null
                val frame = receive(deadline)
                when (frame.opt("kind")) {
                    "link.ping" -> respondToPing(frame)
                    "push" -> if (apply(frame.optJSONObject("event") ?: invalid())) {
                        journal.messages?.let { onMessages(writes, it) }
                    }
                    "result" -> writes.receive(frame)
                    else -> invalid()
                }
            }
        } catch (error: Exception) {
            val unresolved = writes.finish()
            if (unresolved && (error !is CatalogFailure || error.code != "revoked")) {
                throw CatalogFailure("unconfirmed")
            }
            throw error
        } finally {
            writes.finish()
        }
    }

    private fun <T> list(action: String, params: JSONObject, item: (JSONObject) -> T): List<T> {
        val value = call(action, params)
        val items = value.opt("items") as? JSONArray ?: invalid()
        return List(items.length()) { index -> item(items.optJSONObject(index) ?: invalid()) }
    }

    private fun call(
        action: String,
        params: JSONObject,
        deadline: Long = linkDeadlineAfter(60_000),
        onPush: (JSONObject) -> Unit = {},
    ): JSONObject {
        val id = UUID.randomUUID().toString()
        send("call").put("id", id).put("action", action).put("params", params).transmit()
        while (true) {
            val frame = receive(deadline)
            when (frame.opt("kind")) {
                "link.ping" -> respondToPing(frame)
                "push" -> onPush(frame.optJSONObject("event") ?: invalid())
                "result" -> {
                    if (frame.opt("id") != id) invalid()
                    return when (frame.opt("ok")) {
                        true -> frame.optJSONObject("value") ?: invalid()
                        false -> throw CatalogFailure(if (frame.optJSONObject("error")?.opt("code") == "forbidden") {
                            "forbidden"
                        } else "remote-error")
                        else -> invalid()
                    }
                }
                else -> invalid()
            }
        }
    }

    private fun receive(deadline: Long?): JSONObject {
        val frame = JSONObject(if (deadline == null) channel.receiveFrame() else channel.receiveFrame(deadline))
        if (frame.opt("v") != 1) invalid()
        if (frame.opt("kind") == "revoke") {
            if (frame.length() != 2) invalid()
            forgetPeer()
            runCatching { send("revoke-ack").transmit() }
            throw CatalogFailure("revoked")
        }
        return frame
    }

    private fun respondToPing(frame: JSONObject) {
        if (!channel.livenessNegotiated) return
        val id = frame.opt("id") as? String ?: invalid()
        if (frame.length() != 3 || !CHALLENGE.matches(id)) invalid()
        send("link.pong").put("id", id).transmit()
    }

    private fun send(kind: String) = JSONObject().put("v", 1).put("kind", kind)
    private fun JSONObject.transmit() = channel.sendFrame(toString())
    private fun JSONObject.identifier(key: String) = (opt(key) as? String)?.takeIf(ID::matches) ?: invalid()
    private fun JSONObject.title() = opt("title") as? String ?: invalid()
    private fun invalid(): Nothing = throw CatalogFailure("invalid-response")

    private companion object {
        val ID = Regex("[a-zA-Z0-9_:.@-]{1,180}")
        val CHALLENGE = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    }
}

internal fun LiveSessionJournal.applyPush(
    event: JSONObject,
    workspaceId: String,
    sessionId: String,
    subscriptionId: String,
): Boolean {
    return when (event.opt("type")) {
        "session.composerProjection" -> {
            if (event.opt("workspaceId") != workspaceId || event.opt("sessionId") != sessionId ||
                event.opt("subscriptionId") != subscriptionId) return false
            if (event.length() != 6) throw CatalogFailure("invalid-response")
            event.sequence("seq", minimum = 0)
            val changes = event.optJSONArray("changes") ?: throw CatalogFailure("invalid-response")
            if (changes.length() !in 1..COMPOSER_KEYS.size) throw CatalogFailure("invalid-response")
            val seen = mutableSetOf<String>()
            for (index in 0 until changes.length()) {
                val change = changes.optJSONObject(index) ?: throw CatalogFailure("invalid-response")
                val key = change.opt("key") as? String ?: throw CatalogFailure("invalid-response")
                if (change.length() != 2 || !change.has("val") || key !in COMPOSER_KEYS || !seen.add(key)) {
                    throw CatalogFailure("invalid-response")
                }
            }
            false
        }
        "session.frame" -> {
            if (event.opt("workspaceId") != workspaceId || event.opt("sessionId") != sessionId ||
                event.opt("subscriptionId") != subscriptionId) return false
            val frame = event.optJSONObject("frame") ?: throw CatalogFailure("invalid-response")
            when (frame.opt("type")) {
                "question.changed" -> {
                    if (frame.length() != 1) throw CatalogFailure("invalid-response")
                    false
                }
                "error" -> {
                    val code = frame.opt("code") as? String ?: throw CatalogFailure("invalid-response")
                    if (frame.length() != 2 || !ERROR_CODE.matches(code)) throw CatalogFailure("invalid-response")
                    this.apply(frame)
                }
                else -> this.apply(frame)
            }
        }
        else -> false
    }
}

private val ERROR_CODE = Regex("[A-Za-z0-9_/-]{1,80}")
private val COMPOSER_KEYS = setOf(
    "modelSelection", "contextPressure", "contextBreakdown", "tokenUsage", "sessionStats", "permissions", "agentTeam", "goal",
)

internal class CatalogFailure(val code: String) : IOException("Could not read the desktop catalog")
