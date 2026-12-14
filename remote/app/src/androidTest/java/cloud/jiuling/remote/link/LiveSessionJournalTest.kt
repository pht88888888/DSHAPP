package cloud.jiuling.remote.link

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSessionJournalTest {
    @Test
    fun snapshotAndEventsOnlyExposeCommittedUserAndAssistantTextInOrder() {
        val journal = LiveSessionJournal("session-a")
        assertTrue(journal.apply(snapshot(4)))
        assertEquals(listOf("Existing question", "Existing reply"), journal.messages?.map { it.text })
        assertTrue(journal.apply(event(5, "user/message", "New question")))
        assertFalse(journal.apply(event(5, "user/message", "New question")))
        assertFalse(journal.apply(event(6, "user/message", "Hidden", "runtime-context")))
        assertFalse(journal.apply(event(7, "assistant/message", "Internal", reasoning = true)))
        assertTrue(journal.apply(event(8, "assistant/message", "New answer")))
        assertEquals(
            listOf("Existing question", "Existing reply", "New question", "New answer"),
            journal.messages?.map { it.text },
        )
    }

    @Test
    fun sequenceGapSignalsRecoveryAndSnapshotCanReplaceTheJournal() {
        val journal = LiveSessionJournal("session-a")
        journal.apply(snapshot(4))
        val gap = runCatching { journal.apply(event(7, "assistant/message", "late")) }.exceptionOrNull()
        assertEquals("sequence-gap", (gap as? CatalogFailure)?.code)
        val reopened = LiveSessionJournal("session-a")
        reopened.apply(snapshot(7))
        assertEquals(listOf("Existing question", "Recovered question"), reopened.messages?.map { it.text })
    }

    @Test
    fun filtersDesktopCapabilityAndProjectionPushesButValidatesSubscriptionFrames() {
        val journal = LiveSessionJournal("session-a")
        fun apply(push: JSONObject): Boolean = journal.applyPush(push, "workspace-a", "session-a", "subscription-a")
        val capabilities = JSONObject().put("type", "local.capabilities").put("version", 1).put("machineAccess", false)
        val cacheCapabilities = JSONObject().put("type", "local.cache-capabilities").put("version", 1)
            .put("cacheScope", "v1-${"0".repeat(64)}").put("machineAccess", false)
        val matchingPush = JSONObject().put("type", "session.frame").put("workspaceId", "workspace-a")
            .put("sessionId", "session-a").put("subscriptionId", "subscription-a")

        assertFalse(apply(capabilities))
        assertFalse(apply(cacheCapabilities))
        for (field in listOf("workspaceId", "sessionId", "subscriptionId")) {
            assertFalse(apply(JSONObject(matchingPush.toString()).put(field, "other")))
        }
        assertTrue(apply(matchingPush.put("frame", snapshot(4))))
        val projection = JSONObject().put("type", "session.composerProjection").put("workspaceId", "workspace-a")
            .put("sessionId", "session-a").put("subscriptionId", "subscription-a").put("seq", 5)
            .put("changes", org.json.JSONArray().put(JSONObject().put("key", "goal").put("val", JSONObject.NULL)))
        assertFalse(apply(projection))
        assertFalse(apply(matchingPush.put("frame", JSONObject().put("type", "question.changed"))))
        assertTrue(apply(matchingPush.put("frame", event(5, "user/message", "New question"))))
        assertEquals(listOf("Existing question", "Existing reply", "New question"), journal.messages?.map { it.text })

        val badProjection = JSONObject(projection.toString()).put("changes", org.json.JSONArray()
            .put(JSONObject().put("key", "privateKey").put("val", "secret")))
        assertEquals("invalid-response", failure { apply(badProjection) })
        assertEquals("invalid-response", failure {
            apply(matchingPush.put("frame", JSONObject().put("type", "question.changed").put("unexpected", true)))
        })
        assertEquals("invalid-response", failure { apply(matchingPush.put("frame", JSONObject().put("type", "error"))) })
        assertEquals("offline", failure {
            apply(matchingPush.put("frame", JSONObject().put("type", "error").put("code", "offline")))
        })
        assertEquals("remote-error", failure {
            apply(matchingPush.put("frame", JSONObject().put("type", "error").put("code", "internal")))
        })
        matchingPush.remove("frame")
        assertEquals("invalid-response", failure { apply(matchingPush) })
    }

    private fun failure(block: () -> Unit): String =
        (runCatching(block).exceptionOrNull() as? CatalogFailure)?.code ?: error("Expected CatalogFailure")

    private fun snapshot(cursor: Int): JSONObject {
        val start = if (cursor == 4) listOf(
            eventRecord(3, "user/message", "Existing question"),
            eventRecord(4, "assistant/message", "Existing reply"),
        ) else listOf(
            eventRecord(5, "user/message", "Existing question"),
            eventRecord(6, "user/message", "Recovered question"),
            eventRecord(7, "session/control", "Hidden"),
        )
        return JSONObject().put("type", "snapshot")
            .put("header", JSONObject().put("id", "session-a"))
            .put("cursor", cursor).put("hasMore", false)
            .put("records", org.json.JSONArray(start))
    }

    private fun event(seq: Int, type: String, text: String, source: String = "user", reasoning: Boolean = false): JSONObject {
        val data = when (type) {
            "assistant/message" -> JSONObject().put("message", JSONObject().put("role", "assistant")
                .put("content", org.json.JSONArray().put(JSONObject().put("type", if (reasoning) "reasoning" else "text").put("text", text))))
            else -> JSONObject().put("source", JSONObject().put("kind", source))
                .put("content", org.json.JSONArray().put(JSONObject().put("type", "text").put("text", text)))
        }
        return JSONObject().put("type", "event").put("event", JSONObject()
            .put("seq", seq).put("type", type).put("surfaceOp", "append").put("data", data))
    }

    private fun eventRecord(seq: Int, type: String, text: String): JSONObject = event(seq, type, text)
}
