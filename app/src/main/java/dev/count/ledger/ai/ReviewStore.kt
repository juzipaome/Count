package dev.count.ledger.ai

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.count.ledger.data.ReviewChange
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal fun reviewDigest(value: String): String = Base64.getUrlEncoder().encodeToString(
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))

internal fun ReviewChange.encoded() = JSONArray().put(id).put(version).put(categoryId).put(note)

internal fun JSONArray.change() = ReviewChange(getLong(0), getLong(1),
    if (isNull(2)) null else getLong(2), if (isNull(3)) null else getString(3))

internal fun JSONArray?.changes() = List(this?.length() ?: 0) { this!!.getJSONArray(it).change() }

private class ReviewDatabase(context: Context, file: File) :
    SQLiteOpenHelper(context, file.absolutePath, null, 1, DatabaseErrorHandler {
        throw IllegalStateException("历史整理进度损坏")
    }) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE task(scope TEXT PRIMARY KEY, revision TEXT NOT NULL, body BLOB NOT NULL)")
        // A task has one in-flight batch. Only its items change on completion.
        db.execSQL("CREATE TABLE item(scope TEXT, kind TEXT, token TEXT, body BLOB NOT NULL, PRIMARY KEY(scope,kind,token))")
        db.execSQL("CREATE TABLE checked(token TEXT PRIMARY KEY, stamp TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        error("不支持的历史整理进度版本")
}

// Each ledger has its own non-backup file. Keys are wrapped by AiService's Android Keystore key.
// The revision is an optimistic fence across page instances, including after process recreation.
internal class ReviewStore(
    private val app: Context,
    private val service: AiService,
    private val ledger: String,
    private val scopeDigest: String,
    private val taskKey: String? = null,
) {
    private val file = File(app.noBackupFilesDir, "ai-review/" + reviewDigest(ledger) + "/tasks.db")
    private lateinit var key: SecretKeySpec
    private lateinit var index: Mac
    private lateinit var scope: String
    private var revision: String? = null

    companion object {
        private val lock = Mutex()

        suspend fun retire(app: Context, service: AiService, previous: String) = withContext(Dispatchers.IO) {
            lock.withLock {
                if (previous.isBlank() || service.ledgerId().isBlank() || previous == service.ledgerId()) return@withLock
                val file = File(app.noBackupFilesDir, "ai-review/" + reviewDigest(previous) + "/tasks.db")
                if (!file.exists() || SQLiteDatabase.deleteDatabase(file)) {
                    service.retireReviewKeys(previous)
                    app.deleteSharedPreferences("ai_review_checked_$previous")
                    file.parentFile?.delete()
                }
            }
        }

        suspend fun resetCurrentLedger(app: Context, service: AiService, ledger: String) = withContext(Dispatchers.IO) {
            lock.withLock {
                if (ledger.isBlank() || ledger != service.ledgerId()) return@withLock
                val file = File(app.noBackupFilesDir, "ai-review/" + reviewDigest(ledger) + "/tasks.db")
                if (file.exists()) {
                    check(SQLiteDatabase.deleteDatabase(file))
                }
                file.parentFile?.delete()
                service.clearCurrentReviewKeys(ledger)
                app.deleteSharedPreferences("ai_review_checked_$ledger")
            }
        }

        private fun purgeAllDatabasesLocked(app: Context) {
            val root = File(app.noBackupFilesDir, "ai-review")
            root.listFiles()?.forEach { dir ->
                val dbFile = File(dir, "tasks.db")
                if (dbFile.exists()) {
                    SQLiteDatabase.deleteDatabase(dbFile)
                }
                dir.deleteRecursively()
            }
        }
    }

    private suspend fun loadKeys() {
        if (service.consumeReviewResetPending()) {
            purgeAllDatabasesLocked(app)
            revision = null
        } else if (::key.isInitialized) {
            return
        }
        val encoded = service.localRead(ledger, "review-keys-v1")
        val bytes = if (encoded != null) Base64.getDecoder().decode(encoded) else {
            check(!file.exists())
            ByteArray(64).also {
                SecureRandom().nextBytes(it)
                service.localWrite(ledger, "review-keys-v1", Base64.getEncoder().encodeToString(it))
                if (service.consumeReviewResetPending()) {
                    purgeAllDatabasesLocked(app)
                    revision = null
                }
            }
        }
        try {
            index = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(bytes, 32, 32, algorithm)) }
            scope = taskKey ?: token("scope:$scopeDigest")
            key = SecretKeySpec(bytes, 0, 32, "AES")
        } finally {
            bytes.fill(0)
        }
    }

    fun resetSessionState() {
        revision = null
    }

    private fun token(value: String) = Base64.getUrlEncoder().encodeToString(index.doFinal(value.toByteArray()))

    private fun crypt(label: String, input: ByteArray, encrypt: Boolean, owner: String = scope): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (encrypt) cipher.init(Cipher.ENCRYPT_MODE, key)
        else cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, input, 0, 12))
        cipher.updateAAD("review-v1|$ledger|$owner|$label".toByteArray())
        return if (encrypt) cipher.iv + cipher.doFinal(input) else cipher.doFinal(input, 12, input.size - 12)
    }

    private inner class Task(val db: SQLiteDatabase, val meta: JSONObject) {
        fun remove(kind: String, id: Long? = null) {
            if (id == null) db.delete("item", "scope=? AND kind=?", arrayOf(scope, kind))
            else db.delete("item", "scope=? AND kind=? AND token=?", arrayOf(scope, kind, token("id:$id")))
        }

        fun put(kind: String, row: ReviewChange, selected: Boolean? = null) {
            val id = token("id:" + row.id)
            val body = row.encoded().put(selected).toString().toByteArray()
            db.execSQL("INSERT OR REPLACE INTO item VALUES(?,?,?,?)",
                arrayOf(scope, kind, id, crypt("$kind|$id", body, true)))
        }

        fun mark(row: ReviewChange, context: String?) {
            val id = token("id:" + row.id)
            if (context == null) db.delete("checked", "token=?", arrayOf(id))
            else db.execSQL("INSERT OR REPLACE INTO checked VALUES(?,?)",
                arrayOf(id, token("stamp:$id:$context:" + row.version)))
        }

        fun snapshot(): JSONObject {
            val result = JSONObject(meta.toString())
            val selection = JSONObject()
            db.rawQuery("SELECT kind,token,body FROM item WHERE scope=? ORDER BY rowid", arrayOf(scope)).use { rows ->
                while (rows.moveToNext()) {
                    val kind = rows.getString(0)
                    val id = rows.getString(1)
                    val row = JSONArray(crypt("$kind|$id", rows.getBlob(2), false).toString(Charsets.UTF_8))
                    val list = result.optJSONArray(kind) ?: JSONArray().also { result.put(kind, it) }
                    list.put(row)
                    if (kind == "changes" && !row.isNull(4)) selection.put(row.getLong(0).toString(), row.getBoolean(4))
                }
            }
            return result.put("selection", selection)
        }
    }

    private suspend fun <T> access(read: Boolean = false, loading: Boolean = false, block: Task.() -> T): T = withContext(Dispatchers.IO) {
        try {
            lock.withLock {
                check(ledger == service.ledgerId())
                loadKeys()
                check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
                ReviewDatabase(app, file).use { helper ->
                    val db = helper.writableDatabase
                    db.beginTransaction()
                    var next: String? = null
                    val result = try {
                        val meta = db.rawQuery("SELECT revision,body FROM task WHERE scope=?", arrayOf(scope)).use {
                            if (it.moveToFirst()) {
                                next = it.getString(0)
                                JSONObject(crypt("task|$next", it.getBlob(1), false).toString(Charsets.UTF_8))
                            } else JSONObject()
                        }
                        if (!loading && revision != next) throw AiFailure("任务已变化，请重新打开历史整理")
                        val value = Task(db, meta).block()
                        if (!read) {
                            next = UUID.randomUUID().toString()
                            db.execSQL("INSERT OR REPLACE INTO task VALUES(?,?,?)", arrayOf(scope, next,
                                crypt("task|$next", meta.toString().toByteArray(), true)))
                        }
                        check(ledger == service.ledgerId())
                        db.setTransactionSuccessful()
                        value
                    } finally {
                        db.endTransaction()
                    }
                    if (loading || !read) revision = next
                    result
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: AiFailure) {
            throw failure
        } catch (_: Exception) {
            throw AiFailure(if (read) "无法读取本机整理进度，请检查存储空间或密钥" else "本机整理进度保存失败，请检查存储空间")
        }
    }

    suspend fun read(): JSONObject? = access(read = true, loading = true) { if (meta.length() == 0) null else snapshot() }

    // Only decrypt headers for navigation. Do not load any other task's pending rows.
    suspend fun otherTasks(): List<Pair<String, JSONObject>> = access(read = true) {
        val result = mutableListOf<Pair<String, JSONObject>>()
        db.rawQuery("""SELECT t.scope,t.revision,t.body,
            (SELECT count(*) FROM item WHERE scope=t.scope AND kind='pending'),
            (SELECT count(*) FROM item WHERE scope=t.scope AND kind='changes')
            FROM task t WHERE t.scope<>? AND EXISTS(SELECT 1 FROM item WHERE scope=t.scope)
            ORDER BY t.rowid DESC""", arrayOf(scope)).use { rows ->
            while (rows.moveToNext()) {
                val owner = rows.getString(0)
                val revision = rows.getString(1)
                val body = rows.getBlob(2)
                // A damaged sibling must not hide healthy scopes. Keep the original ciphertext untouched.
                val header = runCatching {
                    JSONObject(crypt("task|$revision", body, false, owner).toString(Charsets.UTF_8))
                }.getOrNull()
                if (header == null) result += owner to JSONObject()
                else if (header.has("filter")) result += owner to header.put("waiting", rows.getInt(3)).put("proposals", rows.getInt(4))
            }
        }
        result
    }

    suspend fun discardChanged(ids: Set<Long>) = access {
        ids.forEach {
            remove("pending", it)
            remove("changes", it)
        }
        meta.put("skipped", meta.optInt("skipped") + ids.size)
        Unit
    }

    suspend fun unchecked(rows: List<ReviewChange>, context: String): Set<Long> = access(read = true) {
        val marks = mutableMapOf<String, String>()
        db.rawQuery("SELECT token,stamp FROM checked", null).use {
            while (it.moveToNext()) marks[it.getString(0)] = it.getString(1)
        }
        rows.mapNotNullTo(hashSetOf()) { row ->
            val id = token("id:" + row.id)
            row.id.takeUnless { marks[id] == token("stamp:$id:$context:" + row.version) }
        }
    }

    suspend fun replace(options: JSONObject, pending: List<ReviewChange>, suggestions: List<ReviewChange>,
                        undo: List<ReviewChange>, selection: Map<Long, Boolean>) = access {
        db.delete("item", "scope=?", arrayOf(scope))
        meta.keys().asSequence().toList().forEach { meta.remove(it) }
        options.keys().forEach { meta.put(it, options.get(it)) }
        pending.forEach { put("pending", it) }
        suggestions.forEach { put("changes", it, selection[it.id]) }
        undo.forEach { put("undo", it) }
    }

    suspend fun sending(rows: List<ReviewChange>) = access {
        check(rows.isNotEmpty() && rows.size <= 10)
        for (row in rows) {
            val id = token("id:" + row.id)
            db.rawQuery("SELECT body FROM item WHERE scope=? AND kind='pending' AND token=?",
                arrayOf(scope, id)).use {
                check(it.moveToFirst())
                val saved = crypt("pending|$id", it.getBlob(0), false)
                check(JSONArray(saved.toString(Charsets.UTF_8)).change() == row)
            }
        }
        meta.remove("failed")
        meta.put("attempt", UUID.randomUUID().toString())
        meta.put("sending", JSONArray(rows.map { it.id }))
        Unit
    }

    suspend fun failed() = access {
        meta.remove("sending")
        meta.put("failed", true)
        Unit
    }

    suspend fun complete(rows: List<ReviewChange>, suggestions: List<ReviewChange>, context: String) = access {
        check(meta.getJSONArray("sending").toString() == JSONArray(rows.map { it.id }).toString())
        rows.forEach { row ->
            remove("pending", row.id)
            val suggestion = suggestions.singleOrNull { it.id == row.id }
            if (suggestion != null) put("changes", suggestion) else mark(row, context)
        }
        meta.put("processed", meta.getInt("processed") + rows.size)
        meta.remove("sending")
        Unit
    }

    suspend fun select(rows: List<ReviewChange>, selected: Boolean) = access {
        rows.forEach { put("changes", it, selected) }
    }

    suspend fun intent(rows: List<ReviewChange>, before: List<ReviewChange>, reverting: Boolean) = access {
        meta.put("reverting", reverting)
        rows.forEach { put("intent", it) }
        before.forEach { put("before", it) }
    }

    suspend fun finish(reverse: List<ReviewChange>?, reverting: Boolean, context: String) = access {
        if (reverse != null) {
            remove("undo")
            for (row in reverse) {
                remove("changes", row.id)
                if (!reverting) put("undo", row)
                mark(row, context.takeUnless { reverting })
            }
        }
        remove("intent")
        remove("before")
        meta.remove("reverting")
        Unit
    }
}
