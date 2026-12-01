package com.dsh.android.engine

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import java.io.StringReader
import java.nio.ByteBuffer
import java.util.Base64

internal object JiuLingCacheProtocol {
    const val VERSION = 1
    const val MAX_FRAME = 1024 * 1024
    const val MAX_VALUE = 256 * 1024
    const val MAX_SAFE = 9_007_199_254_740_991L
    private val identifier = Regex("[A-Za-z0-9_.:@-]+")
    private val integer = Regex("0|[1-9][0-9]{0,15}")

    class Fault(val code: String) : Exception()

    fun invalid(): Nothing = throw Fault("invalid-request")

    // Android's JSONObject parser is lenient. Keep the IPC boundary strict, shallow and
    // bounded before passing typed selectors to SQL. Never log parser input or errors.
    fun parse(bytes: ByteArray): JSONObject {
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        return JsonReader(StringReader(text)).use { reader ->
            readObject(reader, 0).also { if (reader.peek() != JsonToken.END_DOCUMENT) invalid() }
        }
    }

    private fun readObject(reader: JsonReader, depth: Int): JSONObject {
        if (depth > 1) invalid()
        val result = JSONObject()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            if (name.length !in 1..32 || result.length() >= 16 || result.has(name)) invalid()
            result.put(name, when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> readObject(reader, depth + 1)
                JsonToken.STRING -> reader.nextString()
                JsonToken.NUMBER -> {
                    val value = reader.nextString()
                    if (!integer.matches(value)) invalid()
                    value.toLongOrNull()?.takeIf { it <= MAX_SAFE } ?: invalid()
                }
                JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
                else -> invalid()
            })
        }
        reader.endObject()
        return result
    }

    fun requestId(body: JSONObject): String = id(body, "requestId", 96)

    fun fields(body: JSONObject, vararg keys: String) {
        val names = body.keys()
        while (names.hasNext()) if (names.next() !in keys) invalid()
    }

    private fun id(body: JSONObject, name: String, max: Int): String {
        val value = body.opt(name) as? String ?: invalid()
        if (value.length !in 1..max || !identifier.matches(value)) invalid()
        return value
    }

    private fun optionalId(body: JSONObject, name: String): String? =
        if (body.has(name)) id(body, name, 180) else null

    fun num(body: JSONObject, name: String, min: Long = 0, max: Long = MAX_SAFE): Long =
        (body.opt(name) as? Number)?.toLong()?.takeIf { it in min..max } ?: invalid()

    data class Scope(val peerId: String, val authScope: String?, val workspaceId: String?, val sessionId: String?) {
        fun json(): JSONObject = JSONObject().put("peerId", peerId)
            .put("authScope", authScope).put("workspaceId", workspaceId).put("sessionId", sessionId)
    }

    data class Selector(val namespace: String, val kind: String, val scope: Scope, val key: String) {
        fun descriptor(): JSONObject = JSONObject().put("kind", kind).put("scope", scope.json()).put("key", key)
    }

    fun namespace(body: JSONObject): String = id(body, "namespace", 128)
    fun kind(body: JSONObject): String = id(body, "kind", 80)

    fun scope(body: JSONObject, exact: Boolean): Scope {
        val value = body.optJSONObject("scope") ?: invalid()
        fields(value, "peerId", "authScope", "workspaceId", "sessionId")
        val auth = optionalId(value, "authScope")
        if (exact && auth == null) invalid()
        return Scope(id(value, "peerId", 180), auth, optionalId(value, "workspaceId"), optionalId(value, "sessionId"))
    }

    fun selector(body: JSONObject): Selector = Selector(namespace(body), kind(body), scope(body, true), id(body, "key", 180))

    data class Put(val expected: Long?, val schema: Long, val fetched: Long, val expires: Long, val value: ByteArray)

    fun put(body: JSONObject): Put {
        val expected = if (body.opt("expectedRevision") === JSONObject.NULL) null else num(body, "expectedRevision", 1)
        val schema = num(body, "schemaVersion", 1, Int.MAX_VALUE.toLong())
        val fetched = num(body, "fetchedAt")
        val expires = num(body, "expiresAt", fetched)
        val encoded = body.opt("valueB64") as? String ?: invalid()
        if (encoded.length > 4 * ((MAX_VALUE + 2) / 3)) throw Fault("too-large")
        val value = try { Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) { invalid() }
        return try {
            if (value.size > MAX_VALUE) throw Fault("too-large")
            if (Base64.getEncoder().encodeToString(value) != encoded) invalid()
            Put(expected, schema, fetched, expires, value)
        } catch (e: Exception) {
            value.fill(0)
            throw e
        }
    }
}
