package com.dsh.android.engine

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Private, disposable store. Plain selectors and values are never bound to SQLite. */
internal class JiuLingCacheDatabase(context: Context) : Closeable {
    private val directory = File(context.noBackupFilesDir, "jiuling-cache-v1")
    private val helper: Db
    private val db: SQLiteDatabase
    private val crypto = Crypto()

    init {
        check(directory.mkdir() || directory.isDirectory)
        check(directory.canonicalFile == File(context.noBackupFilesDir.canonicalFile, directory.name))
        Os.chmod(directory.absolutePath, 448) // 0700
        val file = File(directory, "cache.sqlite3")
        for (suffix in listOf("", "-journal", "-wal", "-shm")) {
            try {
                val stat = Os.lstat(file.path + suffix)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L)
            } catch (e: ErrnoException) { if (e.errno != OsConstants.ENOENT) throw e }
        }
        helper = Db(context, file.absolutePath)
        try {
            db = helper.writableDatabase
            check(db.setMaximumSize(DISK_LIMIT) <= DISK_LIMIT)
            verifyKeys()
        } catch (e: Exception) {
            helper.close()
            throw e
        }
    }

    override fun close() = helper.close()

    private fun verifyKeys() {
        // Detect Keystore loss instead of silently creating an unreachable old namespace.
        val expected = crypto.index("database-key-check").toByteArray(Charsets.UTF_8)
        val aad = "jiuling-cache/v1/key-check".toByteArray(Charsets.UTF_8)
        val marker = db.rawQuery("SELECT key_check FROM state WHERE singleton=1", null).use {
            check(it.moveToFirst())
            if (it.isNull(0)) null else it.getBlob(0)
        }
        try {
            if (marker == null) {
                check(db.rawQuery("SELECT count(*) FROM entries", null).use { it.moveToFirst(); it.getLong(0) } == 0L)
                db.execSQL("UPDATE state SET key_check=? WHERE singleton=1", arrayOf(crypto.seal(expected, aad)))
            } else {
                val opened = crypto.open(marker, aad)
                try { check(MessageDigest.isEqual(opened, expected)) } finally { opened.fill(0) }
            }
        } finally { expected.fill(0) }
    }

    fun perform(op: String, body: JSONObject, allowed: () -> Boolean): JSONObject {
        val p = JiuLingCacheProtocol
        val ns = p.namespace(body)
        // Reads and exact deletes use the same scoped HMAC row ID as writes.
        // Only writes and scope operations need the six secondary index tags.
        val nsTag by lazy(LazyThreadSafetyMode.NONE) { crypto.index("namespace", ns) }
        val now = System.currentTimeMillis()
        return transaction(allowed) {
            db.delete("entries", "retain_until<=?", arrayOf(now.toString()))
            when (op) {
                "get", "put", "delete" -> {
                    val selector = p.selector(body)
                    when (op) {
                        "get" -> get(rowId(selector), now)
                        "put" -> {
                            val spec = p.put(body)
                            try { put(selector, tags(selector, nsTag), spec, now) } finally { spec.value.fill(0) }
                        }
                        else -> deleted(db.delete("entries", "id=?", arrayOf(rowId(selector))))
                    }
                }
                "deleteScope" -> predicate(ns, nsTag, p.scope(body, false)).let {
                    deleted(db.delete("entries", it.sql, it.args.toTypedArray()))
                }
                "clear" -> deleted(db.delete("entries", "ns=?", arrayOf(nsTag)))
                "usage" -> stats(Predicate("ns=?", listOf(nsTag))).let {
                    JSONObject().put("entries", it.entries).put("bytes", it.bytes)
                        .put("maxEntries", NS_ROWS).put("maxBytes", NS_BYTES)
                }
                "scanPage" -> scan(ns, nsTag, body, now)
                else -> throw JiuLingCacheProtocol.Fault("unsupported-op")
            }
        }
    }

    private inline fun <T> transaction(allowed: () -> Boolean, block: () -> T): T {
        if (!allowed()) throw JiuLingCacheProtocol.Fault("cache-unavailable")
        db.beginTransaction()
        try {
            val result = block()
            if (!allowed()) throw JiuLingCacheProtocol.Fault("cache-unavailable")
            db.setTransactionSuccessful()
            return result
        } finally { db.endTransaction() }
    }

    private data class Tags(val id: String, val ns: String, val peer: String, val auth: String, val workspace: String?, val session: String?, val kind: String)
    private fun rowId(s: JiuLingCacheProtocol.Selector): String {
        val (peer, auth, ws, session) = s.scope
        return crypto.index("row", s.namespace, s.kind, peer, auth, ws, session, s.key)
    }
    private fun tags(s: JiuLingCacheProtocol.Selector, ns: String): Tags {
        val (peer, auth, ws, session) = s.scope
        return Tags(rowId(s), ns,
            crypto.index("peer", s.namespace, peer), crypto.index("auth", s.namespace, peer, auth),
            ws?.let { crypto.index("workspace", s.namespace, peer, it) },
            session?.let { crypto.index("session", s.namespace, peer, it) },
            crypto.index("kind", s.namespace, s.kind))
    }

    private data class Predicate(val sql: String, val args: List<String>) {
        fun and(sql: String, value: String): Predicate = Predicate("${this.sql} AND $sql", args + value)
    }

    private fun predicate(ns: String, nsTag: String, scope: JiuLingCacheProtocol.Scope): Predicate {
        val peer = scope.peerId
        var where = Predicate("ns=? AND peer=?", listOf(nsTag, crypto.index("peer", ns, peer)))
        scope.authScope?.let { where = where.and("auth=?", crypto.index("auth", ns, peer, it)) }
        scope.workspaceId?.let { where = where.and("workspace=?", crypto.index("workspace", ns, peer, it)) }
        scope.sessionId?.let { where = where.and("session=?", crypto.index("session", ns, peer, it)) }
        return where
    }

    private data class Header(val id: String, val revision: Long, val schema: Long, val fetched: Long,
        val expires: Long, val retain: Long, val bytes: Long) {
        fun metadata(now: Long) = JSONObject().put("schemaVersion", schema).put("fetchedAt", fetched)
            .put("expiresAt", expires).put("stale", now >= expires)
        fun aad(domain: String): ByteArray =
            "jiuling-cache/v1/$domain/$id/$revision/$schema/$fetched/$expires/$retain/$bytes".toByteArray(Charsets.UTF_8)
    }

    private fun Cursor.header() = Header(getString(0), getLong(1), getLong(2), getLong(3), getLong(4), getLong(5), getLong(6))

    private fun get(id: String, now: Long): JSONObject {
        val stored = db.rawQuery("SELECT $HEADER, value_blob FROM entries WHERE id=?", arrayOf(id)).use {
            if (!it.moveToFirst()) null else it.header() to it.getBlob(7)
        }
        if (stored == null) return JSONObject().put("hit", false)
        val (header, ciphertext) = stored
        val value = crypto.open(ciphertext, header.aad("value"))
        try {
            check(value.size.toLong() == header.bytes)
            db.execSQL("UPDATE entries SET accessed=? WHERE id=?", arrayOf(nextSequence(), id))
            return JSONObject().put("hit", true).put("revision", header.revision)
                .put("valueB64", Base64.getEncoder().encodeToString(value)).put("metadata", header.metadata(now))
        } finally { value.fill(0) }
    }

    private fun put(s: JiuLingCacheProtocol.Selector, tags: Tags, spec: JiuLingCacheProtocol.Put, now: Long): JSONObject {
        val retain = spec.fetched + RETENTION
        val base = JiuLingCacheProtocol
        if (spec.fetched > now + CLOCK_SKEW || retain <= now || spec.expires > retain) base.invalid()
        val previous = db.rawQuery("SELECT revision FROM entries WHERE id=?", arrayOf(tags.id)).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }
        if (previous != spec.expected) throw JiuLingCacheProtocol.Fault("revision-conflict")
        val revision = nextSequence()
        val h = Header(tags.id, revision, spec.schema, spec.fetched, spec.expires, retain, spec.value.size.toLong())
        val descriptor = s.descriptor().toString().toByteArray(Charsets.UTF_8)
        val descriptorBlob = try { crypto.seal(descriptor, h.aad("selector")) } finally { descriptor.fill(0) }
        val valueBlob = crypto.seal(spec.value, h.aad("value"))
        db.replaceOrThrow("entries", null, ContentValues().apply {
            put("id", tags.id); put("ns", tags.ns); put("peer", tags.peer); put("auth", tags.auth)
            put("workspace", tags.workspace); put("session", tags.session); put("kind", tags.kind)
            put("revision", revision); put("schema_v", h.schema); put("fetched", h.fetched)
            put("expires", h.expires); put("retain_until", h.retain); put("value_bytes", h.bytes)
            put("charged_bytes", descriptorBlob.size.toLong() + valueBlob.size + ROW_OVERHEAD)
            put("accessed", revision); put("selector_blob", descriptorBlob); put("value_blob", valueBlob)
        })
        enforce(Predicate("ns=? AND peer=?", listOf(tags.ns, tags.peer)), PEER_ROWS, PEER_BYTES, tags.id)
        enforce(Predicate("ns=?", listOf(tags.ns)), NS_ROWS, NS_BYTES, tags.id)
        enforce(Predicate("1", emptyList()), TOTAL_ROWS, TOTAL_BYTES, tags.id)
        return JSONObject().put("revision", revision)
    }

    private fun nextSequence(): Long {
        val sequence = db.rawQuery("SELECT seq FROM state WHERE singleton=1", null).use {
            check(it.moveToFirst())
            it.getLong(0)
        }
        check(sequence in 0 until JiuLingCacheProtocol.MAX_SAFE)
        db.execSQL("UPDATE state SET seq=? WHERE singleton=1", arrayOf(sequence + 1))
        return sequence + 1
    }

    private data class Stats(val entries: Int, val bytes: Long)
    private fun stats(where: Predicate) = db.rawQuery(
        "SELECT count(*), coalesce(sum(charged_bytes),0) FROM entries WHERE ${where.sql}", where.args.toTypedArray()
    ).use { it.moveToFirst(); Stats(it.getInt(0), it.getLong(1)) }

    private fun enforce(where: Predicate, maxRows: Int, maxBytes: Long, keep: String) {
        val stats = stats(where)
        var rows = stats.entries
        var bytes = stats.bytes
        if (rows <= maxRows && bytes <= maxBytes) return
        val candidates = where.and("id<>?", keep)
        val victims = db.rawQuery("SELECT id,charged_bytes FROM entries WHERE ${candidates.sql} ORDER BY accessed ASC, id ASC",
            candidates.args.toTypedArray()).use { result ->
            buildList {
                while ((rows > maxRows || bytes > maxBytes) && result.moveToNext()) {
                    add(result.getString(0)); rows--; bytes -= result.getLong(1)
                }
            }
        }
        if (rows > maxRows || bytes > maxBytes) throw JiuLingCacheProtocol.Fault("quota-exceeded")
        for (id in victims) db.delete("entries", "id=?", arrayOf(id))
    }

    private fun scan(ns: String, nsTag: String, body: JSONObject, now: Long): JSONObject {
        val p = JiuLingCacheProtocol
        val limit = if (body.has("limit")) p.num(body, "limit", 1, 128).toInt() else 32
        // Use revision keyset paging, independent of read touches and stable across deletions.
        val before = if (body.has("cursor")) p.num(body, "cursor", 1) else Long.MAX_VALUE
        var where = if (body.has("scope")) predicate(ns, nsTag, p.scope(body, false)) else Predicate("ns=?", listOf(nsTag))
        if (body.has("kind")) where = where.and("kind=?", crypto.index("kind", ns, p.kind(body)))
        where = where.and("revision<?", before.toString())
        val items = JSONArray()
        var last: Long? = null
        var next: Long? = null
        db.rawQuery("SELECT $HEADER, selector_blob FROM entries WHERE ${where.sql} ORDER BY revision DESC LIMIT ${limit + 1}",
            where.args.toTypedArray()).use {
            while (it.moveToNext()) {
                if (items.length() == limit) { next = last; break }
                val header = it.header()
                val descriptor = crypto.open(it.getBlob(7), header.aad("selector"))
                try {
                    items.put(JiuLingCacheProtocol.parse(descriptor).put("revision", header.revision)
                        .put("metadata", header.metadata(now)))
                } finally { descriptor.fill(0) }
                last = header.revision
            }
        }
        return JSONObject().put("items", items).put("nextCursor", next ?: JSONObject.NULL)
    }

    private fun deleted(count: Int) = JSONObject().put("deleted", count)

    private class Db(context: Context, path: String) : SQLiteOpenHelper(context, path, null, 1) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.rawQuery("PRAGMA secure_delete=ON", null).use { check(it.moveToFirst() && it.getInt(0) == 1) }
        }
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE state(singleton INTEGER PRIMARY KEY CHECK(singleton=1), seq INTEGER NOT NULL, key_check BLOB)")
            db.execSQL("INSERT INTO state(singleton,seq) VALUES(1,0)")
            db.execSQL("""CREATE TABLE entries(id TEXT PRIMARY KEY NOT NULL, ns TEXT NOT NULL, peer TEXT NOT NULL,
                auth TEXT NOT NULL, workspace TEXT, session TEXT, kind TEXT NOT NULL, revision INTEGER NOT NULL,
                schema_v INTEGER NOT NULL, fetched INTEGER NOT NULL, expires INTEGER NOT NULL, retain_until INTEGER NOT NULL,
                value_bytes INTEGER NOT NULL, charged_bytes INTEGER NOT NULL, accessed INTEGER NOT NULL,
                selector_blob BLOB NOT NULL, value_blob BLOB NOT NULL)""")
            db.execSQL("CREATE INDEX entries_scope ON entries(ns,peer,auth)")
            db.execSQL("CREATE INDEX entries_scan ON entries(ns,revision DESC)")
            db.execSQL("CREATE INDEX entries_lru ON entries(accessed)")
            db.execSQL("CREATE INDEX entries_ttl ON entries(retain_until)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unsupported schema")
    }

    private class Crypto {
        private val provider = "AndroidKeyStore"
        private val keys = KeyStore.getInstance(provider).apply { load(null) }
        private val aes = key("aes", KeyProperties.KEY_ALGORITHM_AES, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT) {
            setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        }
        private val hmac = key("hmac", KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KeyProperties.PURPOSE_SIGN) {
            setDigests(KeyProperties.DIGEST_SHA256)
        }

        private fun key(suffix: String, algorithm: String, purpose: Int, configure: KeyGenParameterSpec.Builder.() -> Unit): SecretKey {
            val alias = "dsh-jiuling-link.cache-v1.$suffix"
            return (keys.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(algorithm, provider).run {
                init(KeyGenParameterSpec.Builder(alias, purpose).setKeySize(256).apply(configure).build())
                generateKey()
            }
        }

        fun index(vararg fields: String?): String {
            val mac = Mac.getInstance("HmacSHA256").apply { init(hmac) }
            for (field in fields) {
                val value = field?.toByteArray(Charsets.UTF_8)
                mac.update(ByteBuffer.allocate(4).putInt(value?.size ?: -1).array())
                if (value != null) mac.update(value)
            }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal())
        }

        fun seal(value: ByteArray, aad: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, aes)
            check(iv.size == 12)
            updateAAD(aad)
            iv + doFinal(value)
        }

        fun open(blob: ByteArray, aad: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
            check(blob.size >= 28)
            init(Cipher.DECRYPT_MODE, aes, GCMParameterSpec(128, blob, 0, 12))
            updateAAD(aad)
            doFinal(blob, 12, blob.size - 12)
        }
    }

    private companion object {
        const val HEADER = "id,revision,schema_v,fetched,expires,retain_until,value_bytes"
        const val HOUR = 3_600_000L
        const val CLOCK_SKEW = 5 * 60_000L
        const val RETENTION = 365 * 24 * HOUR
        const val MIB = 1024L * 1024
        const val ROW_OVERHEAD = 1024L
        const val PEER_ROWS = 2048
        const val NS_ROWS = 4096
        const val TOTAL_ROWS = 8192
        const val PEER_BYTES = 32 * MIB
        const val NS_BYTES = 64 * MIB
        const val TOTAL_BYTES = 128 * MIB
        const val DISK_LIMIT = 224 * MIB
    }
}
