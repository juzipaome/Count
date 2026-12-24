package dev.count.ledger.ui

import android.util.JsonReader
import android.util.JsonToken
import dev.count.ledger.LedgerApplication
import dev.count.ledger.ai.AiConfig
import dev.count.ledger.ai.AiFailure
import dev.count.ledger.ai.safeLabel
import dev.count.ledger.data.*
import java.time.LocalDate
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal data class ReviewSuggestion(
    val id: Long, val title: String, val date: String,
    val oldCategory: String?, val newCategory: String?, val oldNote: String?, val newNote: String?,
    val reason: String, val change: ReviewChange,
)

internal data class ReviewState(
    val loading: Boolean = true, val total: Int = 0, val eligible: Int = 0,
    val processed: Int = 0, val target: Int = 0, val running: Boolean = false, val canResume: Boolean = false,
    val suggestions: List<ReviewSuggestion> = emptyList(), val error: String? = null,
    val canUndo: Boolean = false, val busy: Boolean = false,
)

internal class AiReviewModel(
    private val app: LedgerApplication,
    private val repo: FoundationRepository,
    private val scope: CoroutineScope,
    val filter: TransactionSearchFilter,
    val single: Long?,
    private val service: dev.count.ledger.ai.AiService = app.ai,
    private val onChange: () -> Unit,
) {
    private val ledger = service.ledgerId()
    private val progress = MutableStateFlow(ReviewState())
    val state = progress.asStateFlow()
    private val _selection = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    val selection = _selection.asStateFlow()
    private var configRevision = service.currentRevision
    private lateinit var config: AiConfig
    val host get() = if (::config.isInitialized) config.baseUrl else ""
    private var records = emptyList<TransactionSearchableRecord>()
    private var catalog = emptyList<Category>()
    private var batches = emptyList<List<TransactionSearchableRecord>>()
    private var position = 0
    private var job: Job? = null
    private var undo = emptyList<ReviewChange>()
    private var checkCategories = true
    private var checkNotes = true
    private val checked = app.getSharedPreferences("ai_review_checked_" + ledger, 0)
    private var contextKey = ""
    private fun fingerprint(value: String) = java.util.Base64.getUrlEncoder().encodeToString(
        java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))
    private val scopeId = fingerprint("$single|$filter")
    private val checkpoints = kotlinx.coroutines.sync.Mutex()
    private var allSelected = false
    private var rechecking = false
    val restoredOptions get() = listOf(checkCategories, checkNotes, allSelected, rechecking)
    private var unusual = emptySet<Long>()
    private fun current() = service.owns(ledger, repo)
    private fun key(tx: BusinessTransaction) = tx.id.toString()
    private fun stamp(tx: BusinessTransaction) = "$contextKey." + tx.version

    init {
        scope.launch {
            try {
                check(current())
                configRevision = service.currentRevision
                config = repo.aiConfig()
                catalog = repo.categories.first()
                records = withContext(Dispatchers.Default) {
                    val source = repo.ledger.allSearchableRecords.first()
                    val ids = if (single != null) setOf(single) else {
                        val result = filterAndSummarizeTransactions(source, filter, catalog, repo.ledger.returnedExpenses.first(),
                            repo.ledger.liveReceiptIncomes.first(), LocalDate.now(), false)
                        check(result.error == null)
                        result.entries.mapTo(hashSetOf()) { it.transaction.id }
                    }
                    source.distinctBy { it.summary.transaction.id }.filter { row ->
                        val tx = row.summary.transaction
                        tx.id in ids && tx.type in setOf("EXPENSE", "INCOME") &&
                            tx.source in setOf("MANUAL", "AUTOMATION", "IMPORT") && labels(row).isNotEmpty()
                    }
                }
                unusual = withContext(Dispatchers.Default) { unusualCategories(records, catalog) }
                val saved = service.localRead(ledger, "review.$scopeId")?.let(::JSONObject)
                undo = saved?.optJSONArray("undo").changes()
                val initial = ReviewState(loading = false, total = records.size,
                    eligible = records.count(::missing), canUndo = undo.isNotEmpty())
                progress.value = if (saved != null && saved.has("pending")) restore(saved, initial) else initial
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                progress.value = ReviewState(loading = false, error = "读取账单失败")
            }
        }
    }

    private fun missing(row: TransactionSearchableRecord) =
        row.summary.transaction.run { categoryId == null || note.isNullOrBlank() || id in unusual }

    private fun labels(row: TransactionSearchableRecord) =
        (listOf(row.summary.transaction.merchant, row.summary.transaction.note) + row.itemNames.take(8))
            .mapNotNull(::safeLabel).distinct()

    private fun encode(changes: List<ReviewChange>) = JSONArray().apply {
        changes.forEach { put(JSONArray().put(it.id).put(it.version).put(it.categoryId).put(it.note)) }
    }

    private fun JSONArray?.changes() = List(this?.length() ?: 0) { i ->
        val row = this!!.getJSONArray(i)
        ReviewChange(row.getLong(0), row.getLong(1), if (row.isNull(2)) null else row.getLong(2),
            if (row.isNull(3)) null else row.getString(3))
    }

    private suspend fun checkpoint() = checkpoints.withLock {
        val snapshot = state.value
        val pending = batches.drop(position)
        val prior = undo
        val remaining = withContext(Dispatchers.Default) { pending.flatten() }
        val json = JSONObject().put("undo", encode(prior))
        if (remaining.isNotEmpty() || snapshot.suggestions.isNotEmpty()) {
            json.put("pending", encode(remaining.map {
                val tx = it.summary.transaction
                ReviewChange(tx.id, tx.version, null, null)
            })).put("changes", encode(snapshot.suggestions.map { it.change }))
                .put("processed", snapshot.processed).put("categories", checkCategories)
                .put("notes", checkNotes).put("context", contextKey).put("all", allSelected).put("recheck", rechecking)
        }
        try {
            service.localWrite(ledger, "review.$scopeId", json.toString())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw AiFailure("无法保存本机检查进度，请检查剩余存储空间")
        }
    }

    private fun restore(json: JSONObject, initial: ReviewState): ReviewState {
        allSelected = json.optBoolean("all")
        rechecking = json.optBoolean("recheck")
        checkCategories = json.getBoolean("categories")
        checkNotes = json.getBoolean("notes")
        contextKey = fingerprint("$config|$catalog|$checkCategories|$checkNotes")
        if (contextKey != json.getString("context")) return initial
        val byId = records.associateBy { it.summary.transaction.id }
        fun currentRow(c: ReviewChange) = byId[c.id]?.takeIf { it.summary.transaction.version == c.version }
        val changes = json.getJSONArray("changes").changes().filter { currentRow(it) != null }
        val unique = changes.distinct().groupBy { it.id }
        // Keep identical suggestions once. Never choose between conflicting edits on the user's behalf.
        val suggestions = unique.values.mapNotNull { candidates ->
            val c = candidates.singleOrNull() ?: return@mapNotNull null
            val row = byId.getValue(c.id)
            val tx = row.summary.transaction
            ReviewSuggestion(tx.id, tx.merchant ?: labels(row).first(), localDateOf(tx).toString(),
                row.summary.categoryName, catalog.find { it.id == c.categoryId && it.id != tx.categoryId }?.name,
                tx.note, c.note?.takeIf { it != tx.note }, labels(row).take(3).joinToString(" · "), c)
        }
        val remaining = json.getJSONArray("pending").changes().mapNotNull(::currentRow)
            .distinctBy { it.summary.transaction.id }.filterNot { it.summary.transaction.id in unique }
        batches = remaining.groupBy { it.summary.transaction.type }.values.flatMap { it.chunked(10) }
        val count = (json.getInt("processed") - (changes.size - unique.size)).coerceIn(unique.size, records.size - remaining.size)
        return initial.copy(suggestions = suggestions, processed = count, target = count + remaining.size,
            canResume = remaining.isNotEmpty(),
            error = if (suggestions.size < unique.size) "已跳过同一账单的冲突建议，可重新检查" else null)
    }

    fun setSelection(id: Long, checked: Boolean) {
        _selection.update { it + (id to checked) }
    }

    fun setAllSelection(ids: Collection<Long>, checked: Boolean) {
        _selection.value = ids.associateWith { checked }
    }

    fun cancelReview() {
        if (state.value.busy || state.value.running) return
        batches = emptyList()
        position = 0
        _selection.value = emptyMap()
        progress.update { it.copy(canResume = false, processed = 0, target = 0, suggestions = emptyList(), error = null, busy = true) }
        scope.launch {
            try { checkpoint() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { progress.update { it.copy(error = "清除进度失败") } }
            finally { progress.update { it.copy(busy = false) } }
        }
    }

    fun start(categories: Boolean, notes: Boolean, all: Boolean, recheck: Boolean) {
        if (!::config.isInitialized || !current() || state.value.busy || state.value.running || (!categories && !notes)) return
        allSelected = all
        rechecking = recheck
        checkCategories = categories
        checkNotes = notes
        _selection.value = emptyMap()
        contextKey = fingerprint("$config|$catalog|$categories|$notes")
        val selected = records.filter { row ->
            val tx = row.summary.transaction
            (all || missing(row)) && (recheck || checked.getString(key(tx), null) != stamp(tx))
        }
        batches = selected.groupBy { it.summary.transaction.type }.values.flatMap { it.chunked(10) }
        position = 0
        progress.update { it.copy(target = selected.size, processed = 0, suggestions = emptyList(),
            error = if (selected.isEmpty()) "没有需要检查的账单" else null) }
        resume()
    }

    fun reusable() = current() && service.enabled(ledger) && service.currentRevision == configRevision &&
        state.value.error == null &&
        (state.value.canResume || state.value.canUndo || state.value.suggestions.isNotEmpty())

    fun pause() {
        val active = job
        job = null
        active?.cancel()
        progress.update { it.copy(running = false, canResume = position < batches.size) }
    }

    fun resume() {
        if (state.value.running || state.value.busy || position >= batches.size) return
        progress.update { it.copy(running = true, canResume = false, error = null) }
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                checkpoint()
                while (position < batches.size) {
                    if (job !== self) return@launch
                    val batch = batches[position]
                    val changes = examine(batch)
                    ensureActive()
                    if (job !== self) return@launch
                    check(current() && service.enabled(ledger))
                    val prefs = checked.edit()
                    batch.forEach { row ->
                        val tx = row.summary.transaction
                        if (changes.none { it.id == tx.id }) prefs.putString(key(tx), stamp(tx))
                    }
                    prefs.apply()
                    position++
                    progress.update { it.copy(processed = it.processed + batch.size, suggestions = (it.suggestions + changes).distinctBy { suggestion -> suggestion.id }) }
                    checkpoint()
                }
                if (job === self) {
                    job = null
                    progress.update { it.copy(running = false) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (job === self) {
                    job = null
                    progress.update { it.copy(running = false, canResume = position < batches.size,
                        error = (error as? AiFailure)?.message ?: "本地检查失败，请重新打开页面核对账单和分类") }
                }
            }
        }
        job = launched
        launched.start()
    }

    private suspend fun examine(batch: List<TransactionSearchableRecord>): List<ReviewSuggestion> {
        val direction = batch.first().summary.transaction.type
        val valid = MemoryRuleMatcher.buildSelectableCategoryIds(catalog, direction)
        val choices = catalog.filter { it.id in valid && safeLabel(it.name) != null }.take(120)
        val body = JSONObject().put("type", direction).put("notes", checkNotes)
        if (checkCategories) {
            val names = JSONObject()
            choices.forEachIndexed { i, c ->
                val parent = safeLabel(catalog.firstOrNull { it.id == c.parentId }?.name)
                names.put((i + 1).toString(), if (parent == null) c.name else "$parent / " + c.name)
            }
            body.put("categories", names)
        }
        val bills = JSONObject()
        batch.forEachIndexed { i, row ->
            bills.put((i + 1).toString(), JSONObject().put("evidence", JSONArray(labels(row)))
                .put("category", safeLabel(row.summary.categoryName)).put("note", safeLabel(row.summary.transaction.note)))
        }
        body.put("bills", bills)
        val response = service.request(config, ledger, body, review = true) {
            current() && repo.categories.first() == catalog && batch.all { row ->
                repo.ledger.detail(row.summary.transaction.id)?.transaction?.version == row.summary.transaction.version
            }
        }
        val results = reviewEntries(response, batch.size, choices.size)
        return batch.mapIndexedNotNull { i, row ->
            val entry = results[i + 1] ?: return@mapIndexedNotNull null
            val tx = row.summary.transaction
            val category = entry.category?.let { choices[it - 1] }
                ?.takeIf { checkCategories && it.id != tx.categoryId }
            val sources = labels(row)
            val note = safeLabel(entry.note)?.takeIf { proposed ->
                checkNotes && proposed != tx.note && proposed.split('、', '·').all { part ->
                    part.trim().length >= 2 && sources.any { it.contains(part.trim()) }
                }
            }
            if (category == null && note == null) return@mapIndexedNotNull null
            ReviewSuggestion(tx.id, tx.merchant ?: sources.first(), localDateOf(tx).toString(),
                row.summary.categoryName, category?.name, tx.note, note, sources.take(3).joinToString(" · "),
                ReviewChange(tx.id, tx.version, category?.id ?: tx.categoryId, note ?: tx.note))
        }
    }

    fun apply(ids: Set<Long>) = write(state.value.suggestions.filter { it.id in ids }.map { it.change }, false)
    fun undo() = write(undo, true)

    private fun write(changes: List<ReviewChange>, reverting: Boolean) {
        if (changes.isEmpty() || state.value.busy || state.value.running) return
        progress.update { it.copy(busy = true, error = null) }
        scope.launch {
            try {
                val reverse = app.writeGate.withWriteAccess {
                    check(current() && (reverting || repo.categories.first() == catalog))
                    repo.ledger.applyReview(changes)
                }
                undo = if (reverting) emptyList() else reverse
                val updated = changes.associateBy { it.id }
                val names = catalog.associateBy { it.id }
                val editor = checked.edit()
                records = records.map { row ->
                    val tx = row.summary.transaction
                    val change = updated[tx.id] ?: return@map row
                    val next = tx.copy(categoryId = change.categoryId, note = change.note, version = Math.addExact(tx.version, 1L))
                    if (reverting) editor.remove(key(tx)) else editor.putString(key(next), stamp(next))
                    row.copy(summary = row.summary.copy(transaction = next, categoryName = names[next.categoryId]?.name))
                }
                editor.apply()
                unusual = unusualCategories(records, catalog)
                _selection.update { current -> current.filterKeys { it !in updated } }
                progress.update { it.copy(canUndo = undo.isNotEmpty(), eligible = records.count(::missing),
                    suggestions = it.suggestions.filterNot { suggestion -> suggestion.id in updated }) }
                onChange()
                val saved = try {
                    checkpoint()
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                progress.update { it.copy(busy = false, error = if (saved) null else "修改已保存，本机撤销进度保存失败") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                progress.update { it.copy(busy = false, error = "账单或分类已变化，未写入，请重新检查") }
            }
        }
    }
}

private data class ReviewEntry(val category: Int?, val note: String?)

private fun reviewEntries(response: String, count: Int, categories: Int): Map<Int, ReviewEntry> {
    val text = response.trim()
    val json = if (text.startsWith("```") && text.endsWith("```") && text.length >= 6) {
        text.drop(3).dropLast(3).trim().let { if (it.startsWith("json", true)) it.drop(4) else it }
    } else text
    try {
        return JsonReader(json.reader()).use { reader ->
            val entries = mutableMapOf<Int, ReviewEntry>()
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                val index = key.toInt()
                require(index in 1..count && key == index.toString() && index !in entries)
                reader.beginObject()
                val fields = mutableSetOf<String>()
                var category: Int? = null
                var note: String? = null
                while (reader.hasNext()) {
                    val field = reader.nextName()
                    require((field == "category" || field == "note") && fields.add(field))
                    if (reader.peek() == JsonToken.NULL) reader.nextNull()
                    else if (field == "category") {
                        val value = reader.nextString()
                        category = value.toInt()
                        require(category in 1..categories && value == category.toString())
                    } else {
                        require(reader.peek() == JsonToken.STRING)
                        note = reader.nextString()
                    }
                }
                reader.endObject()
                entries[index] = ReviewEntry(category, note)
            }
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT)
            entries
        }
    } catch (_: Exception) {
        throw AiFailure("模型回答不符合账单格式，本批未标记为已检查。重试可能重复计费")
    }
}

internal fun unusualCategories(rows: List<TransactionSearchableRecord>, catalog: List<Category>): Set<Long> {
    val generic = catalog.filter { it.archived || it.name.trim() in setOf("其他", "其它", "杂项", "未分类") }.map { it.id }.toSet()
    val result = mutableSetOf<Long>()
    val groups = mutableMapOf<Triple<String, String, String>, MutableList<BusinessTransaction>>()
    for (row in rows) {
        val tx = row.summary.transaction
        if (tx.categoryId in generic) result += tx.id
        val merchant = tx.merchant?.trim()?.lowercase()?.takeIf { it.length >= 2 } ?: continue
        val product = (row.itemNames.firstOrNull() ?: tx.note)?.trim()?.lowercase()?.takeIf { it.length >= 2 } ?: continue
        if (tx.categoryId != null) groups.getOrPut(Triple(tx.type, merchant, product)) { mutableListOf() }.add(tx)
    }
    for (group in groups.values) {
        val top = group.groupingBy { it.categoryId }.eachCount().maxByOrNull { it.value } ?: continue
        if (top.value >= 3 && top.value * 4 >= group.size * 3)
            group.filter { it.categoryId != top.key }.forEach { result += it.id }
    }
    return result
}
