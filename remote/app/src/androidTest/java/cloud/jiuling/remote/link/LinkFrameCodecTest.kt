package cloud.jiuling.remote.link

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.Assert.fail

class LinkFrameCodecTest {
    @Test
    fun writesUnsignedBigEndianPayloadLengthAndRoundTripsUtf8Object() {
        val json = "{\"v\":1,\"text\":\"雪🙂\",\"nested\":[true,null]}"
        val frame = LinkFrameCodec.encode(json)
        val size = json.toByteArray(Charsets.UTF_8).size
        assertEquals((size ushr 24).toByte(), frame[0])
        assertEquals((size ushr 16).toByte(), frame[1])
        assertEquals((size ushr 8).toByte(), frame[2])
        assertEquals(size.toByte(), frame[3])
        assertEquals(json, LinkFrameCodec.decode(frame))
    }

    @Test
    fun allowsTheExactOneMiBJsonBoundary() {
        val json = "{\"x\":\"${"a".repeat(LinkFrameCodec.MAX_JSON_BYTES - 8)}\"}"
        val frame = LinkFrameCodec.encode(json)
        assertEquals(LinkFrameCodec.MAX_JSON_BYTES + 4, frame.size)
        assertEquals(json, LinkFrameCodec.decode(frame))
    }

    @Test
    fun rejectsOversizedAndInconsistentFrameLengths() {
        val tooLarge = "{\"x\":\"${"a".repeat(LinkFrameCodec.MAX_JSON_BYTES - 7)}\"}"
        expectInvalid { LinkFrameCodec.encode(tooLarge) }
        expectInvalid { LinkFrameCodec.decode(byteArrayOf(0, 0, 0, 0)) }
        expectInvalid { LinkFrameCodec.decode(byteArrayOf(0, 0, 0, 2, 123)) }
        expectInvalid { LinkFrameCodec.decode(byteArrayOf(0, 0, 0, 1, 123, 125)) }
        expectInvalid { LinkFrameCodec.decode(byteArrayOf(0, 16, 0, 1)) }
        expectInvalid { LinkFrameCodec.decode(byteArrayOf(0x80.toByte(), 0, 0, 0)) }
        expectInvalid { LinkFrameCodec.decode(byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte())) }
    }

    @Test
    fun requiresStrictUtf8AndACompleteTopLevelJsonObject() {
        expectInvalid { LinkFrameCodec.decode(frame(byteArrayOf(0xc3.toByte(), 0x28))) }
        listOf(
            "[]", "null", "1", "{} trailing", "{} {}", "{} /* comment */", "{'x':1}", "{x:1}",
            String(charArrayOf(0xfeff.toChar())) + "{}", "{\"x\":}", "{\"x\":1,}",
        ).forEach { invalid -> expectInvalid { LinkFrameCodec.encode(invalid) } }
    }

    @Test
    fun frameErrorsDoNotEchoPayload() {
        val payload = "{\"secret\":\"sensitive\"} trailing"
        val error = try {
            LinkFrameCodec.encode(payload)
            fail("Expected frame error")
            return
        } catch (failure: LinkFrameException) {
            failure
        }
        assertFalse(error.message.orEmpty().contains("sensitive"))
    }

    private fun frame(payload: ByteArray): ByteArray = ByteBuffer.allocate(payload.size + 4)
        .putInt(payload.size).put(payload).array()

    private fun expectInvalid(block: () -> Unit) {
        try {
            block()
            fail("Expected invalid frame")
        } catch (_: LinkFrameException) {
            // Expected: parser returns a generic error without reflected payload data.
        }
    }
}
