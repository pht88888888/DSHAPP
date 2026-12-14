package cloud.jiuling.remote.link

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RemoteHistoryPageTest {
    @Test
    fun pagesPastHiddenEventsAndAcceptsAnEmptySession() {
        val latest = decodeHistoryPage(JSONObject("""
            {"cursor":3,"hasMore":true,"records":[
                {"type":"event","event":{"seq":2,"type":"turn/start","data":{}}},
                {"type":"event","event":{"seq":3,"type":"assistant/message","surfaceOp":"append","data":{
                    "message":{"role":"assistant","content":[{"type":"text","text":"Visible"}]}
                }}}
            ]}
        """), null)
        assertEquals(HistoryBoundary(3, 2), latest.older)
        assertEquals(listOf("Visible"), latest.messages.map { it.text })
        val empty = decodeHistoryPage(JSONObject("""{"cursor":-1,"hasMore":false,"records":[]}"""), null)
        assertNull(empty.older)
        assertTrue(empty.messages.isEmpty())
    }

    @Test
    fun rejectsChangedCutOverlappingAndMissingRecords() {
        val boundary = HistoryBoundary(3, 2)
        val record = { seq: Int -> """{"type":"event","event":{"seq":$seq,"type":"turn/start","data":{}}}""" }
        val page = { cursor: Int, records: String -> JSONObject("""{"cursor":$cursor,"hasMore":false,"records":[$records]}""") }
        assertThrows(CatalogFailure::class.java) { decodeHistoryPage(page(4, "${record(0)},${record(1)}"), boundary) }
        assertThrows(CatalogFailure::class.java) { decodeHistoryPage(page(3, "${record(0)},${record(1)},${record(2)}"), boundary) }
        assertThrows(CatalogFailure::class.java) { decodeHistoryPage(page(3, record(0)), boundary) }
    }
}
