package dev.count.ledger.ui

import android.util.JsonReader
import android.util.JsonToken
import dev.count.ledger.LedgerApplication
import dev.count.ledger.ai.AiConfig
import dev.count.ledger.ai.AiFailure
import dev.count.ledger.ai.safeLabel
import dev.count.ledger.ai.ReviewStore
import dev.count.ledger.ai.changes
import dev.count.ledger.ai.reviewDigest
import dev.count.ledger.data.*
import java.time.LocalDate
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

internal data class ReviewSuggestion(
    val id: Long, val title: String, val date: String,
    val oldCategory: String?, val newCategory: String?, val oldNote: String?, val newNote: String?,
    val reason: String, val change: ReviewChange,
)

internal data class ReviewState(
    val shortcuts: List<ReviewShortcut> = emptyList(), val scopeTitle: String? = null,
    val skipped: Int = 0, val clues: List<ReviewClue> = emptyList(),
    val loading: Boolean = true, val total: Int = 0, val eligible: Int = 0,
    val processed: Int = 0, val target: Int = 0, val running: Boolean = false, val canResume: Boolean = false,
    val suggestions: List<ReviewSuggestion> = emptyList(), val error: String? = null,
    val canUndo: Boolean = false, val busy: Boolean = false,
    val savePending: Boolean = false, val needsReview: Boolean = false,
    val loadFailed: Boolean = false,
)

internal class AiReviewModel(
    private val app: LedgerApplication,
    private val repo: FoundationRepository,
    private val scope: CoroutineScope,
    val filter: TransactionSearchFilter,
    val single: Long?,
    private val service: dev.count.ledger.ai.AiService = app.ai,
    val taskKey: String? = null,
    private val referenceDay: LocalDate = LocalDate.now(),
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
    private var batches = mutableListOf<List<TransactionSearchableRecord>>()
    private var position = 0
    private var job: Job? = null
    private var undo = emptyList<ReviewChange>()
    private var checkCategories = true
    private var checkNotes = true
    private val legacyChecked = app.getSharedPreferences("ai_review_checked_" + ledger, 0)
    private val legacyScope = reviewDigest("$single|$filter")
    private var activeScope = ReviewScope.frozen(single, filter, referenceDay)
    private var store = ReviewStore(app, service, ledger, reviewDigest(activeScope.encode()), taskKey)
    private var contextKey = ""
    private var unsaved: List<ReviewSuggestion>? = null
    private var initializedTask = false
    private var sending = false
    private var loaded = false
    private var allSelected = false
    private var rechecking = false
    val restoredOptions get() = listOf(checkCategories, checkNotes, allSelected, rechecking)
    private var unusual = emptySet<Long>()
    private fun current() = service.owns(ledger, repo)
    private fun contextId(): String {
        val categories = JSONArray()
        catalog.forEach {
            categories.put(JSONArray().put(it.id).put(it.parentId).put(it.name).put(it.direction).put(it.archived))
        }
        return reviewDigest(JSONArray().put(2).put(config.baseUrl).put(config.model)
            .put(checkCategories).put(checkNotes).put(categories).toString())
    }

    private fun legacyContext() = reviewDigest("$config|$catalog|$checkCategories|$checkNotes")

    private fun TransactionSearchableRecord.ref() = summary.transaction.run { ReviewChange(id, version, null, null) }

    init {
        loadInitial()
    }

    private fun loadInitial() {
        scope.launch {
            try {
                if (!current()) {
                    progress.value = ReviewState(loading = false, error = "AI 服务已关闭或账本已切换")
                    return@launch
                }
                configRevision = service.currentRevision
                config = repo.aiConfig()
                catalog = repo.categories.first()
                val stored = store.read()
                if (taskKey != null) activeScope = ReviewScope.decode(stored ?: throw AiFailure("该任务已结束或账本已变化"))
                val effective = activeScope.filter
                val singleId = activeScope.single
                val legacyKey = "review.$legacyScope"
                val saved = stored ?: service.localRead(ledger, legacyKey)?.let(::JSONObject)
                val shortcuts = if (taskKey == null && single == null && !filter.isActive()) {
                    store.otherTasks().map { (key, header) ->
                        val title = runCatching { ReviewScope.decode(header).title() }.getOrNull()
                            ?: return@map ReviewShortcut(key, "无法读取此任务", "已保留原进度，其他任务不受影响")
                        val pending = header.getInt("waiting")
                        val proposals = header.getInt("proposals")
                        ReviewShortcut(key, title, when {
                            header.has("reverting") -> "上次修改待核对"
                            pending + proposals == 0 -> "可查看上次应用与撤销"
                            else -> "待检查 $pending 笔 · 待应用 $proposals 笔"
                        })
                    }
                } else emptyList()
                var clues = emptyList<ReviewClue>()
                records = withContext(Dispatchers.Default) {
                    val source = if (singleId == null) repo.ledger.allSearchableRecords.first()
                        else listOfNotNull(repo.ledger.reviewSingle(singleId, catalog))
                    val projections = if (singleId == null) repo.ledger.returnedExpenses.first() else emptyMap()
                    val selected = if (singleId != null || !effective.isActive()) source else
                        matchingTransactions(source, effective, catalog, projections,
                            repo.ledger.liveReceiptIncomes.first(), referenceDay, false)
                    val distinct = selected.distinctBy { it.summary.transaction.id }
                    if (singleId == null) clues = reviewClues(distinct, projections,
                        repo.ledger.unallocatedReceipts.first().mapTo(hashSetOf()) { it.id })
                    distinct.filter { row ->
                        val tx = row.summary.transaction
                        tx.type in setOf("EXPENSE", "INCOME") &&
                            tx.source in setOf("MANUAL", "AUTOMATION", "IMPORT") && labels(row).isNotEmpty()
                    }
                }
                val eligible = withContext(Dispatchers.Default) {
                    unusual = unusualCategories(records, catalog)
                    undo = saved?.optJSONArray("undo").changes()
                    records.count(::missing)
                }
                val initial = ReviewState(loading = false, total = records.size, shortcuts = shortcuts, clues = clues,
                    scopeTitle = activeScope.title().takeIf { taskKey != null || filter.isActive() },
                    eligible = eligible, canUndo = undo.isNotEmpty())
                val old = saved != null && stored == null
                var result = if (saved != null && (saved.has("pending") || saved.has("changes")))
                    withContext(Dispatchers.Default) { restore(saved, initial, old) } else initial
                if (!old && saved != null && !result.needsReview && !saved.has("intent")) {
                    val outdated = withContext(Dispatchers.Default) {
                        val live = records.associate { it.summary.transaction.id to it.summary.transaction.version }
                        (saved.optJSONArray("pending").changes() + saved.optJSONArray("changes").changes())
                            .filter { live[it.id] != it.version }.mapTo(hashSetOf()) { it.id }
                    }
                    if (outdated.isNotEmpty()) store.discardChanged(outdated)
                    result = result.copy(skipped = saved.optInt("skipped") + outdated.size)
                }
                if (old && !result.needsReview) {
                    persistTask(result)
                    check(store.read() != null)
                    service.localWrite(ledger, legacyKey, null)
                }
                if (saved?.has("intent") == true) {
                    val before = saved.getJSONArray("before").changes()
                    val intact = before.isNotEmpty() && before.all { prior ->
                        repo.ledger.detail(prior.id)?.transaction?.let {
                            it.version == prior.version && it.categoryId == prior.categoryId && it.note == prior.note
                        } == true
                    }
                    if (intact) store.finish(null, false, contextKey)
                    else result = result.copy(needsReview = true, canUndo = false,
                        error = "上次修改或撤销可能已保存。请先核对账单，再清除中断记录，不会自动改账。")
                }
                loaded = true
                progress.value = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                progress.value = ReviewState(
                    loading = false,
                    loadFailed = true,
                    error = (error as? AiFailure)?.message ?: "读取账单或本机整理进度失败，原进度已保留",
                )
            }
        }
    }

    fun resetCorruptedProgress() {
        if (state.value.busy || state.value.running || state.value.loading) return
        progress.update { it.copy(busy = true, error = null) }
        scope.launch {
            try {
                drainCancellingJobs()
                ReviewStore.resetCurrentLedger(app, service, ledger)
                loaded = false
                initializedTask = false
                sending = false
                unsaved = null
                batches = mutableListOf()
                position = 0
                undo = emptyList()
                _selection.value = emptyMap()
                store = ReviewStore(app, service, ledger, reviewDigest(activeScope.encode()), taskKey)
                progress.value = ReviewState(loading = true)
                loadInitial()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                progress.update {
                    it.copy(
                        busy = false,
                        loadFailed = true,
                        error = (error as? AiFailure)?.message ?: "重置本机整理进度失败",
                    )
                }
            }
        }
    }

    private fun missing(row: TransactionSearchableRecord) =
        row.summary.transaction.run { categoryId == null || note.isNullOrBlank() || id in unusual }

    private fun labels(row: TransactionSearchableRecord) =
        (listOf(row.summary.transaction.merchant, row.summary.transaction.note) + row.itemNames.take(8))
            .mapNotNull(::safeLabel).distinct()

    private suspend fun persistTask(snapshot: ReviewState) {
        val dates = activeScope.filter.resolvedDateRange(referenceDay)
        val options = JSONObject().put("processed", snapshot.processed).put("categories", checkCategories)
            .put("notes", checkNotes).put("context", contextKey).put("all", allSelected).put("recheck", rechecking)
            .put("filter", activeScope.encode()).put("from", dates.first?.toString()).put("to", dates.second?.toString())
        val pending = batches.drop(position)
        val selected = selection.value
        withContext(Dispatchers.IO) {
            store.replace(options, pending.flatten().map { it.ref() }, snapshot.suggestions.map { it.change }, undo, selected)
        }
        initializedTask = true
    }

    private fun restore(json: JSONObject, initial: ReviewState, legacy: Boolean): ReviewState {
        allSelected = json.optBoolean("all")
        rechecking = json.optBoolean("recheck")
        checkCategories = json.getBoolean("categories")
        checkNotes = json.getBoolean("notes")
        contextKey = contextId()
        val expected = if (legacy) legacyContext() else contextKey
        if (expected != json.getString("context")) return initial.copy(needsReview = true,
            error = "模型、分类或检查规则已变化，旧建议已停用。可还原原配置，或清除本次进度后重新检查。")
        val dates = activeScope.filter.resolvedDateRange(referenceDay)
        if (!legacy && (json.optString("from") != dates.first?.toString().orEmpty() ||
                json.optString("to") != dates.second?.toString().orEmpty())) {
            return initial.copy(needsReview = true, error = "原任务日期范围已变化，已暂停。请核对后重新选择日期。")
        }
        initializedTask = !legacy
        val byId = records.associateBy { it.summary.transaction.id }
        fun currentRow(c: ReviewChange) = byId[c.id]?.takeIf { it.summary.transaction.version == c.version }
        val changes = json.optJSONArray("changes").changes().filter { currentRow(it) != null }
        val unique = changes.distinct().groupBy { it.id }
        // Keep identical suggestions once. Never choose between conflicting edits on the user's behalf.
        val suggestions = unique.values.mapNotNull { candidates ->
            val c = candidates.singleOrNull() ?: return@mapNotNull null
            val row = byId.getValue(c.id)
            val tx = row.summary.transaction
            ReviewSuggestion(tx.id, tx.merchant ?: labels(row).first(), localDateOf(tx).toString(),
                row.summary.categoryName,
                catalog.find { it.id == c.categoryId && it.id != tx.categoryId }?.let { formatCategoryPath(catalog, it) },
                tx.note, c.note?.takeIf { it != tx.note }, labels(row).take(3).joinToString(" · "), c)
        }
        val remaining = json.optJSONArray("pending").changes().mapNotNull(::currentRow)
            .distinctBy { it.summary.transaction.id }.filterNot { it.summary.transaction.id in unique }
        batches = remaining.groupBy { it.summary.transaction.type }.values.flatMapTo(mutableListOf()) { it.chunked(10) }
        val count = (json.getInt("processed") - (changes.size - unique.size)).coerceIn(unique.size, records.size - remaining.size)
        val savedSelection = json.optJSONObject("selection")
        _selection.value = suggestions.mapNotNull { suggestion ->
            val id = suggestion.id
            when {
                legacy -> id to false
                savedSelection?.has(id.toString()) == true -> id to savedSelection.getBoolean(id.toString())
                else -> null
            }
        }.toMap()
        sending = json.has("sending")
        val warning = when {
            sending -> "上批请求结果未确认，继续检查可能重复计费"
            suggestions.size < unique.size -> "已跳过同一账单的冲突建议，可重新检查"
            json.optBoolean("failed") -> "上批检查未完成，继续检查可能重复计费"
            legacy -> "已恢复旧版任务，请重新勾选建议。继续检查可能重复计费"
            else -> null
        }
        return initial.copy(suggestions = suggestions, processed = count, target = count + remaining.size,
            canResume = remaining.isNotEmpty(), error = warning)
    }

    fun setSelection(id: Long, checked: Boolean) = setAllSelection(listOf(id), checked)

    fun setAllSelection(ids: Collection<Long>, checked: Boolean) {
        if (state.value.busy || state.value.running || state.value.needsReview) return
        val changes = ids.toSet()
        val rows = state.value.suggestions.filter { it.id in changes }.map { it.change }
        progress.update { it.copy(busy = true) }
        scope.launch {
            try {
                store.select(rows, checked)
                _selection.update { it + rows.associate { row -> row.id to checked } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                progress.update { it.copy(error = "勾选保存失败，已保留上次选择") }
            } finally {
                progress.update { it.copy(busy = false) }
            }
        }
    }

    fun cancelReview() {
        if (!loaded || state.value.busy || state.value.running) return
        val clearUndo = state.value.needsReview && !state.value.canUndo
        progress.update { it.copy(busy = true) }
        scope.launch {
            try {
                drainCancellingJobs()
                val dates = activeScope.filter.resolvedDateRange(referenceDay)
                val cancelled = JSONObject().put("cancelled", true).put("filter", activeScope.encode())
                    .put("from", dates.first?.toString()).put("to", dates.second?.toString())
                store.replace(cancelled, emptyList(), emptyList(),
                    if (clearUndo) emptyList() else undo, emptyMap())
                if (clearUndo) undo = emptyList()
                batches = mutableListOf()
                position = 0
                initializedTask = false
                sending = false
                unsaved = null
                _selection.value = emptyMap()
                progress.update { it.copy(canResume = false, processed = 0, target = 0, suggestions = emptyList(),
                    error = null, needsReview = false, savePending = false) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                progress.update { it.copy(error = "清除进度失败，请重新打开历史整理") }
            } finally {
                progress.update { it.copy(busy = false) }
            }
        }
    }

    fun start(categories: Boolean, notes: Boolean, all: Boolean, recheck: Boolean) {
        val state = progress.value
        if (taskKey != null || !loaded || !current() || state.busy || state.running || state.canResume || state.needsReview ||
            (!categories && !notes)) return
        allSelected = all
        rechecking = recheck
        checkCategories = categories
        checkNotes = notes
        contextKey = contextId()
        val selected = records.filter { all || missing(it) }
        batches = selected.groupBy { it.summary.transaction.type }.values.flatMapTo(mutableListOf()) { it.chunked(10) }
        position = 0
        initializedTask = false
        sending = false
        if (selected.isEmpty()) {
            progress.update { it.copy(error = "没有需要检查的账单") }
            return
        }
        resume()
    }

    fun reusable() = current() && service.enabled(ledger) && service.currentRevision == configRevision &&
        (state.value.savePending || state.value.busy || state.value.running)

    private val cancellingJobs = ArrayDeque<Job>()

    private suspend fun drainCancellingJobs() {
        while (cancellingJobs.isNotEmpty()) {
            val prior = cancellingJobs.first()
            prior.join()
            if (cancellingJobs.firstOrNull() === prior) {
                cancellingJobs.removeFirst()
            }
        }
    }

    fun pause() {
        val active = job
        job = null
        if (active != null) {
            cancellingJobs.addLast(active)
            active.cancel()
        }
        progress.update { it.copy(running = false, canResume = position < batches.size,
            error = if (sending && unsaved == null) "上批请求结果未确认，继续检查可能重复计费" else it.error) }
    }

    private suspend fun prepare() {
        if (!rechecking) {
            val priorContext = legacyContext()
            val unmarked = withContext(Dispatchers.IO) {
                val candidates = batches.flatten().map { it.ref() }.filter {
                    legacyChecked.getString(it.id.toString(), null) != "$priorContext." + it.version
                }
                store.unchecked(candidates, contextKey)
            }
            batches = batches.flatten().filter { it.summary.transaction.id in unmarked }
                .groupBy { it.summary.transaction.type }.values.flatMapTo(mutableListOf()) { it.chunked(10) }
        }
        if (batches.isEmpty()) {
            progress.update { it.copy(error = "没有需要检查的账单", canResume = false) }
            return
        }
        val fresh = state.value.copy(target = batches.sumOf { it.size }, processed = 0, skipped = 0, suggestions = emptyList())
        progress.update { it.copy(busy = true) }
        try {
            withContext(NonCancellable) {
                persistTask(fresh)
                _selection.value = emptyMap()
                progress.update { it.copy(target = fresh.target, processed = 0, skipped = 0, suggestions = emptyList()) }
            }
        } finally {
            progress.update { it.copy(busy = false) }
        }
    }

    private suspend fun saveResult(batch: List<TransactionSearchableRecord>, changes: List<ReviewSuggestion>) {
        unsaved = changes
        progress.update { it.copy(busy = true) }
        try {
            // Never leave this page's cursor behind a committed batch when pause races disk IO.
            withContext(NonCancellable) {
                store.complete(batch.map { it.ref() }, changes.map { it.change }, contextKey)
                position++
                unsaved = null
                sending = false
                progress.update { it.copy(processed = it.processed + batch.size, savePending = false,
                    canResume = !it.running && position < batches.size,
                    suggestions = it.suggestions + changes) }
            }
        } finally {
            progress.update { it.copy(busy = false, savePending = unsaved != null) }
        }
    }

    fun resume() {
        if (!loaded || state.value.running || state.value.busy || state.value.needsReview || position >= batches.size) return
        progress.update { it.copy(running = true, canResume = false, error = null) }
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                drainCancellingJobs()
                ensureActive()
                if (job !== self) return@launch
                check(current())
                if (!initializedTask) prepare()
                while (position < batches.size) {
                    ensureActive()
                    if (job !== self) return@launch
                    var batch = batches[position]
                    val retry = unsaved
                    if (retry != null) {
                        saveResult(batch, retry)
                        break // A local save retry never authorizes another network request.
                    }
                    val currentBills = repo.ledger.reviewBills(batch.map { it.summary.transaction.id })
                    val outdated = batch.map { it.summary.transaction }
                        .filter { currentBills[it.id]?.version != it.version }.mapTo(hashSetOf()) { it.id }
                    if (outdated.isNotEmpty()) {
                        progress.update { it.copy(busy = true) }
                        try {
                            withContext(NonCancellable) {
                                store.discardChanged(outdated)
                                batch = batch.filterNot { it.summary.transaction.id in outdated }
                                batches[position] = batch
                                if (batch.isEmpty()) position++
                                progress.update { it.copy(skipped = it.skipped + outdated.size, target = it.target - outdated.size,
                                    canResume = !it.running && position < batches.size,
                                    error = if (it.target == outdated.size) "账单已修改或删除，本批未发送" else it.error) }
                            }
                        } finally {
                            progress.update { it.copy(busy = false) }
                        }
                        ensureActive()
                        if (batch.isEmpty()) continue
                    }
                    sending = true
                    store.sending(batch.map { it.ref() })
                    val changes = try {
                        examine(batch)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (job === self) {
                            store.failed()
                            sending = false
                        }
                        throw error
                    }
                    ensureActive()
                    if (job !== self) return@launch
                    check(current() && service.enabled(ledger))
                    service.recordReviewCheck(batch.size, changes.size)
                    saveResult(batch, changes)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (job === self) progress.update {
                    it.copy(savePending = unsaved != null, error = if (unsaved != null)
                        "结果尚未保存。请重试本机保存，不会再次请求模型。"
                    else (error as? AiFailure)?.message ?: "本地检查失败，请重新打开页面核对账单和分类")
                }
            } finally {
                if (job === self) {
                    job = null
                    progress.update { it.copy(running = false, canResume = position < batches.size) }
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
            if (!current()) throw AiFailure("账本已切换，本批未发送")
            if (repo.categories.first() != catalog) throw AiFailure("分类已变化，请重新打开历史整理。本批未发送")
            val live = repo.ledger.reviewBills(batch.map { it.summary.transaction.id })
            for (row in batch) {
                val tx = row.summary.transaction
                if (live[tx.id]?.version != tx.version)
                    throw AiFailure("账单已修改或删除，请重新打开历史整理。本批未发送")
            }
            true
        }
        val results = reviewEntries(response, batch.size, choices.size)
        return batch.mapIndexedNotNull { i, row ->
            val entry = results[i + 1] ?: return@mapIndexedNotNull null
            val tx = row.summary.transaction
            val rawNote = entry.note?.trim()?.takeIf { it.isNotEmpty() }
            if ((!checkCategories && entry.category != null) || (!checkNotes && rawNote != null))
                throw AiFailure("模型返回了未勾选的修改项，本批未标记为已检查。重试可能重复计费")
            val category = entry.category?.let { choices[it - 1] }?.takeIf { it.id != tx.categoryId }
            val sources = labels(row)
            val note = rawNote?.takeIf { it != tx.note?.trim() }?.let { raw ->
                safeLabel(raw)?.takeIf { proposed ->
                    proposed.split('、', '·', '，', ',').all { part ->
                        part.trim().length >= 2 && sources.any { it.contains(part.trim(), ignoreCase = true) }
                    }
                } ?: throw AiFailure("模型建议的备注未通过原文校验，本批未标记为已检查。重试可能重复计费")
            }
            if (category == null && note == null) return@mapIndexedNotNull null
            ReviewSuggestion(tx.id, tx.merchant ?: sources.first(), localDateOf(tx).toString(),
                row.summary.categoryName, category?.let { formatCategoryPath(catalog, it) }, tx.note, note, sources.take(3).joinToString(" · "),
                ReviewChange(tx.id, tx.version, category?.id ?: tx.categoryId, note ?: tx.note))
        }
    }

    fun apply(ids: Set<Long>) = write(state.value.suggestions.filter { it.id in ids }.map { it.change }, false)
    fun undo() = write(undo, true)

    private fun write(changes: List<ReviewChange>, reverting: Boolean) {
        if (!loaded || changes.isEmpty() || state.value.busy || state.value.running ||
            state.value.needsReview || state.value.savePending) return
        progress.update { it.copy(busy = true, error = null) }
        scope.launch {
            var applied = false
            var staged = false
            try {
                drainCancellingJobs()
                val reverse = app.writeGate.withWriteAccess {
                    check(current() && (reverting || repo.categories.first() == catalog))
                    val live = repo.ledger.reviewBills(changes.map { it.id })
                    val before = changes.map { change ->
                        val tx = requireNotNull(live[change.id])
                        check(tx.version == change.version)
                        ReviewChange(tx.id, tx.version, tx.categoryId, tx.note)
                    }
                    store.intent(changes, before, reverting)
                    staged = true
                    repo.ledger.applyReview(changes, reverting = reverting)
                }
                applied = true
                if (!reverting) service.recordReviewApplied(reverse.size)
                undo = if (reverting) emptyList() else reverse
                val updated = changes.associateBy { it.id }
                val names = catalog.associateBy { it.id }
                records = records.map { row ->
                    val tx = row.summary.transaction
                    val change = updated[tx.id] ?: return@map row
                    val next = tx.copy(categoryId = change.categoryId, note = change.note, version = Math.addExact(tx.version, 1L))
                    row.copy(summary = row.summary.copy(transaction = next, categoryName = names[next.categoryId]?.name))
                }
                unusual = unusualCategories(records, catalog)
                _selection.update { current -> current.filterKeys { it !in updated } }
                progress.update { it.copy(canUndo = undo.isNotEmpty(), eligible = records.count(::missing),
                    suggestions = it.suggestions.filterNot { suggestion -> suggestion.id in updated }) }
                onChange()
                store.finish(reverse, reverting, contextKey)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (staged && !applied) {
                    try {
                        store.finish(null, reverting, contextKey)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        progress.update { it.copy(needsReview = true, error = "请重新打开历史整理核对上次修改") }
                        return@launch
                    }
                }
                progress.update { it.copy(needsReview = applied, canUndo = !applied && undo.isNotEmpty(),
                    error = if (applied) "修改已保存，撤销进度保存失败，请重新打开核对"
                        else (error as? AiFailure)?.message ?: "账单或分类已变化，未写入，请重新检查") }
            } finally {
                progress.update { it.copy(busy = false) }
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

private fun formatCategoryPath(catalog: List<Category>, category: Category): String {
    val parent = category.parentId?.let { pid -> catalog.firstOrNull { it.id == pid }?.name }
    return if (parent != null) "$parent / ${category.name}" else category.name
}

internal fun unusualCategories(rows: List<TransactionSearchableRecord>, catalog: List<Category>): Set<Long> {
    val generic = catalog.filter { it.archived || it.name.trim() in setOf("其他", "其它", "杂项", "未分类") }.map { it.id }.toSet()
    val nonLeafRoots = catalog.filter { !it.archived && it.parentId != null }
        .mapNotNullTo(hashSetOf()) { it.parentId }
    val result = mutableSetOf<Long>()
    val groups = mutableMapOf<Triple<String, String, String>, MutableList<BusinessTransaction>>()
    for (row in rows) {
        val tx = row.summary.transaction
        if (tx.categoryId in generic || tx.categoryId in nonLeafRoots) result += tx.id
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
