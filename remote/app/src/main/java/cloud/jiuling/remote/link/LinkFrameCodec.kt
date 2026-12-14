package cloud.jiuling.remote.link

import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** Exact v1 length-prefixed UTF-8 JSON object framing; one complete frame per call. */
object LinkFrameCodec {
    const val MAX_JSON_BYTES = 1024 * 1024
    private const val HEADER_BYTES = 4
    private const val MAX_FRAME_BYTES = HEADER_BYTES + MAX_JSON_BYTES

    fun encode(jsonObject: String): ByteArray {
        if (jsonObject.length > MAX_JSON_BYTES) throw LinkFrameException()
        val payload = encodeStrictUtf8(jsonObject)
        if (payload.isEmpty() || payload.size > MAX_JSON_BYTES) throw LinkFrameException()
        requireJsonObject(jsonObject)
        val output = ByteBuffer.allocate(HEADER_BYTES + payload.size)
        output.putInt(payload.size)
        output.put(payload)
        return output.array()
    }

    fun decode(frame: ByteArray): String {
        if (frame.size < HEADER_BYTES + 1 || frame.size > MAX_FRAME_BYTES) throw LinkFrameException()
        val input = ByteBuffer.wrap(frame)
        val length = input.int.toLong() and 0xffff_ffffL
        if (length == 0L || length > MAX_JSON_BYTES || length + HEADER_BYTES != frame.size.toLong()) {
            throw LinkFrameException()
        }
        val payload = ByteArray(length.toInt())
        input.get(payload)
        val json = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(payload)).toString()
        } catch (_: Exception) {
            throw LinkFrameException()
        }
        requireJsonObject(json)
        return json
    }

    private fun encodeStrictUtf8(value: String): ByteArray = try {
        val encoded = StandardCharsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .encode(java.nio.CharBuffer.wrap(value))
        ByteArray(encoded.remaining()).also(encoded::get)
    } catch (_: Exception) {
        throw LinkFrameException()
    }

    private fun requireJsonObject(json: String) {
        if (json.firstOrNull() == '\uFEFF') throw LinkFrameException()
        try {
            JsonReader(StringReader(json)).use { reader ->
                reader.isLenient = false
                if (reader.peek() != JsonToken.BEGIN_OBJECT) throw LinkFrameException()
                reader.beginObject()
                while (reader.hasNext()) {
                    reader.nextName()
                    reader.skipValue()
                }
                reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) throw LinkFrameException()
            }
        } catch (_: LinkFrameException) {
            throw LinkFrameException()
        } catch (_: Exception) {
            throw LinkFrameException()
        }
    }
}

class LinkFrameException : IllegalArgumentException("Invalid Jiuling Link frame")
