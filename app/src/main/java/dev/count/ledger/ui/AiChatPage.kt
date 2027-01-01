package dev.count.ledger.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.count.ledger.LedgerApplication
import dev.count.ledger.ai.AiFailure
import dev.count.ledger.ai.AiService
import dev.count.ledger.core.Money
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.MemoryRuleMatcher
import dev.count.ledger.data.ReviewChange
import dev.count.ledger.data.StatisticsPeriod
import dev.count.ledger.data.localDateOf
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.preference.CheckboxLocation
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

internal fun reportCacheKey(config: dev.count.ledger.ai.AiConfig, details: Boolean): String =
    dev.count.ledger.ai.reviewDigest(JSONArray().put(1) // Report template version
        .put(config.baseUrl).put(config.analysisModel.ifBlank { config.model }).put(details).toString())

private data class ChatTurn(val question: String, val answer: String, val evidence: String, val ids: List<Long>, val versions: List<Long>, val fingerprint: String, val reportKey: String)
private data class Conversation(val name: String, val turns: List<ChatTurn> = emptyList())

private fun encodeChats(chats: List<Conversation>) = JSONArray().apply {
    chats.forEach { chat ->
        val turns = JSONArray()
        chat.turns.forEach { turns.put(JSONArray().put(it.question).put(it.answer).put(it.evidence).put(JSONArray(it.ids)).put(JSONArray(it.versions)).put(it.fingerprint).put(it.reportKey)) }
        put(JSONObject().put("name", chat.name).put("turns", turns))
    }
}.toString()

private fun decodeChats(raw: String): List<Conversation> {
    val data = JSONArray(raw)
    return List(data.length()) { i ->
        val chat = data.getJSONObject(i)
        val turns = chat.getJSONArray("turns")
        Conversation(chat.getString("name"), List(turns.length()) { j ->
            val row = turns.getJSONArray(j)
            val ids = row.getJSONArray(3)
            ChatTurn(row.getString(0), row.getString(1), row.getString(2), List(ids.length()) { ids.getLong(it) },
                row.optJSONArray(4)?.let { values -> List(values.length()) { values.getLong(it) } }.orEmpty(), row.optString(5, ""), row.optString(6, ""))
        })
    }
}

internal data class ChatEdit(val description: String, val change: ReviewChange, val categoryName: String?)

internal suspend fun previewChatEdit(repo: FoundationRepository, prompt: String,
    ids: List<Long>, versions: List<Long>): ChatEdit? {
    val match = Regex("""(?:请)?(?:把|将)?(?:明细|第) *([0-9]{1,3}) *笔?的? *(分类|备注) *(?:改成|改为|设为|换成) *(.+)""")
        .matchEntire(prompt) ?: return null
    val index = match.groupValues[1].toInt() - 1
    val value = match.groupValues[3].trim()
    if (value.length !in 1..120) throw AiFailure("请填写 1–120 个字")
    val id = ids.getOrNull(index) ?: throw AiFailure("请使用上一轮回答中的明细序号")
    val tx = repo.ledger.detail(id)?.transaction
    if (tx == null || tx.version != versions.getOrNull(index)) throw AiFailure("明细已变化，请重新查询")
    if (tx.type !in setOf("EXPENSE", "INCOME")) throw AiFailure("关联到账请在账单详情中核对")
    val catalog = repo.categories.first()
    val category = if (match.groupValues[2] == "分类") {
        val valid = MemoryRuleMatcher.buildSelectableCategoryIds(catalog, tx.type)
        catalog.singleOrNull { it.id in valid && it.name == value }
            ?: throw AiFailure("未找到唯一可用的同方向分类，请进入账单详情选择")
    } else null
    val old = if (category == null) tx.note else catalog.find { it.id == tx.categoryId }?.name
    if (old == value) throw AiFailure("该字段已经是指定内容")
    val description = listOfNotNull(localDateOf(tx).toString(), tx.merchant, "¥" + Money.format(tx.settlementMinor)).joinToString(" · ") +
        "\n" + match.groupValues[2] + "：" + (old ?: "未填写") + " → " + value
    return ChatEdit(description, ReviewChange(tx.id, tx.version, category?.id ?: tx.categoryId,
        if (category == null) value else tx.note), category?.name)
}

internal fun analysisScope(base: AiStatsScope, value: String): AiStatsScope {
    val period = StatisticsPeriod.parse(value.trim()).toAiStatsScope()
    return base.copy(start = period.start, end = period.end)
}

internal suspend fun generateMonthlyReport(ai: dev.count.ledger.ai.AiService, repo: FoundationRepository,
    month: YearMonth = YearMonth.now().minusMonths(1)) {
    val ledger = ai.ledgerId()
    if (!ai.owns(ledger, repo) || !ai.needsReport(ledger, month.toString())) return
    val config = repo.aiConfig()
    val range = StatisticsPeriod.Month(month).toAiStatsScope()
    val data = loadAiStats(repo, range, false)
    val payload = JSONObject().put("question", "生成月报，概括收支结构、预算和待结算，给出具体建议。")
        .put("statistics", data.payload)
    val answer = ai.request(config, ledger, payload, stream = {}, monthly = month.toString()) {
        ai.owns(ledger, repo) && ai.monthlyEnabled(ledger)
    }
    ai.localWrite(ledger, "month.$month", JSONObject().put("text", answer).put("summary", data.summary).put("fingerprint", data.fingerprint).toString())
}

private val aiStatsScopeSaver = listSaver<AiStatsScope, Any>(
    save = { scope ->
        listOf(
            scope.start,
            scope.end,
            scope.direction ?: "",
            scope.categoryId ?: Long.MIN_VALUE,
            scope.categoryExact,
        )
    },
    restore = { values ->
        val rawDirection = values[2] as String
        val rawCategoryId = values[3] as Long
        AiStatsScope(
            start = values[0] as String,
            end = values[1] as String,
            direction = rawDirection.ifEmpty { null },
            categoryId = rawCategoryId.takeUnless { it == Long.MIN_VALUE },
            categoryExact = values[4] as Boolean,
        )
    },
)

@Composable
internal fun AiChatPage(ai: AiService, repo: FoundationRepository, original: AiStatsScope,
    onBack: () -> Unit, open: (Long) -> Unit, review: (Long) -> Unit) {
    var active by rememberSaveable(original, stateSaver = aiStatsScopeSaver) { mutableStateOf(original) }
    key(active) {
        ChatForPeriod(ai, repo, active, original, onBack, open, review) { active = it }
    }
}

@Composable
private fun ChatForPeriod(ai: AiService, repo: FoundationRepository, range: AiStatsScope,
    original: AiStatsScope, onBack: () -> Unit, open: (Long) -> Unit, review: (Long) -> Unit,
    onRange: (AiStatsScope) -> Unit) {
    val app = LocalContext.current.applicationContext as LedgerApplication
    val ledger = remember(ai) { ai.ledgerId() }
    val key = "chat." + listOf(range.start, range.end, range.direction, range.categoryId, range.categoryExact).joinToString(".")
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<AiStatsData?>(null) }
    var chats by remember { mutableStateOf(emptyList<Conversation>()) }
    val question = rememberDraftText(key)
    val name = remember { TextFieldState() }
    var details by rememberSaveable(key) { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val partialFlow = remember { MutableStateFlow("") }
    var pendingPrompt by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    var monthly by remember { mutableStateOf<JSONObject?>(null) }
    var host by remember { mutableStateOf("") }
    var history by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var examples by remember { mutableStateOf(false) }
    var showRange by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<ChatEdit?>(null) }
    var local by remember { mutableStateOf<LocalAnswer?>(null) }
    var batch by remember { mutableStateOf(emptyList<LocalMatch>()) }
    var reverse by remember { mutableStateOf(emptyList<ReviewChange>()) }
    var undoing by remember { mutableStateOf(false) }
    var clear by remember { mutableStateOf("") }
    var corruptLocalChats by remember(key) { mutableStateOf(false) }
    val list = rememberLazyListState()
    var scrollToAnswer by remember { mutableStateOf(false) }
    val busy = job != null
    val current = chats.firstOrNull() ?: Conversation("新对话")
    val serviceReady = ai.owns(ledger, repo) && ai.enabled(ledger)
    if (!serviceReady) {
        SecondaryPage("账单分析", onBack) {
            Text("请在设置中启用 AI 助手", Modifier.padding(secondaryContentPadding()))
        }
        return
    }
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    LaunchedEffect(refresh) {
        try {
            host = repo.aiConfig().baseUrl
            if (data == null) {
                try {
                    chats = ai.localRead(ledger, key)?.let(::decodeChats).orEmpty()
                    corruptLocalChats = false
                    scrollToAnswer = chats.firstOrNull()?.turns?.isNotEmpty() == true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    chats = emptyList()
                    corruptLocalChats = true
                    error = "本机历史对话已损坏或密钥已变更，可在右上角菜单中清空后继续使用"
                }
            }
            data = loadAiStats(repo, range, false)
            val month = YearMonth.from(LocalDate.parse(range.start))
            if (range == StatisticsPeriod.Month(month).toAiStatsScope()) {
                monthly = try {
                    ai.localRead(ledger, "month.$month")?.let(::JSONObject)?.takeIf { it.has("text") }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "无法加载该范围的账单统计" }
    }
    fun run(work: suspend () -> Unit) {
        if (job != null) return
        error = ""
        job = scope.launch(start = CoroutineStart.LAZY) {
            try { work() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = (e as? AiFailure)?.message ?: "操作失败，请检查服务或账单状态" }
            finally { pendingPrompt = null; partialFlow.value = ""; job = null }
        }
        job?.start()
    }
    suspend fun save(next: List<Conversation>) {
        check(ai.owns(ledger, repo))
        ai.localWrite(ledger, key, if (next.isEmpty()) null else encodeChats(next))
        chats = next
        corruptLocalChats = false
    }
    fun ask() {
        val prompt = question.text.toString().trim()
        if (prompt.isBlank()) return
        run {
            val last = current.turns.lastOrNull()
            val edit = previewChatEdit(repo, prompt, last?.ids.orEmpty(), last?.versions.orEmpty())
            if (edit != null) { preview = edit; return@run }
            localLedgerAnswer(repo, range, prompt)?.let {
                check(ai.owns(ledger, repo))
                local = it
                return@run
            }
            val config = repo.aiConfig()
            check(config.baseUrl == host && ai.owns(ledger, repo))
            val snapshot = loadAiStats(repo, range, details)
            val reportKey = if (prompt.startsWith("请生成本范围的")) reportCacheKey(config, details) else ""
            if (reportKey.isNotEmpty()) {
                val cached = chats.firstOrNull { chat ->
                    chat.turns.lastOrNull()?.let { turn ->
                        turn.question == prompt && turn.fingerprint == snapshot.fingerprint &&
                            turn.reportKey == reportKey
                    } == true
                }
                if (cached != null) {
                    if (cached !== current) save(listOf(cached) + chats.filterNot { it === cached })
                    data = snapshot
                    question.clearAndForget()
                    error = "已复用本机报告，未发送请求"
                    scrollToAnswer = true
                    return@run
                }
            }
            val previous = JSONArray()
            current.turns.takeLast(3).filter { details || it.ids.isEmpty() }.forEach {
                previous.put(JSONArray().put(it.question).put(it.answer.take(1000)))
            }
            val payload = JSONObject().put("question", prompt).put("statistics", snapshot.payload).put("previous", previous)
            data = snapshot
            pendingPrompt = prompt
            val answer = ai.request(config, ledger, payload, stream = { partialFlow.value = it }) { ai.owns(ledger, repo) }
            val turn = ChatTurn(prompt, answer, snapshot.summary, snapshot.ids, snapshot.versions, snapshot.fingerprint, reportKey)
            val updated = Conversation(if (current.turns.isEmpty() && current.name == "新对话") prompt.take(22) else current.name,
                current.turns + turn)
            save(listOf(updated) + chats.drop(1))
            question.clearAndForget()
        }
    }
    val date = LocalDate.parse(range.start)
    val report = when (range.fullPeriod()) {
        is StatisticsPeriod.Year -> "年报"
        is StatisticsPeriod.Month -> "月报"
        null -> "趋势报告"
    }
    val focus = LocalFocusManager.current
    fun fillReport() {
        question.setTextAndPlaceCursorAtEnd("请生成本范围的$report，分析收支结构、待结算、预算和可执行的建议。")
    }
    fun switchChat(next: List<Conversation>) {
        run {
            save(next)
            question.clearAndForget()
            details = false
            scrollToAnswer = true
        }
    }
    val answer = local
    fun closeLocal() { local = null; error = ""; question.clearAndForget() }
    PageBackHandler(CountRoute.AiChat(original), answer != null) { if (!busy) closeLocal() }
    val answering = pendingPrompt != null
    val ready = data != null && !busy
    // Keep the last line above the keyboard, without moving a reader browsing earlier turns.
    LaunchedEffect(list) {
        var previousHeight = 0
        var atEnd = false
        snapshotFlow { list.layoutInfo.viewportSize.height to list.canScrollForward }.collect { (height, canScroll) ->
            if (height in 1 until previousHeight && atEnd && !list.isScrollInProgress && canScroll) {
                list.scrollBy((previousHeight - height).toFloat())
            }
            previousHeight = height
            atEnd = !list.canScrollForward
        }
    }
    LaunchedEffect(scrollToAnswer, answering) {
        if (scrollToAnswer || answering) {
            // The optional monthly report and starters share the single leading item.
            list.scrollToItem(current.turns.size + if (answering) 1 else 0)
            scrollToAnswer = false
        }
    }
    SecondaryPage(
        title = when {
            answer?.editing == true -> "本机修改预览"
            answer != null -> "本机查询结果"
            else -> "账单分析"
        },
        onBack = { if (answer == null) onBack() else if (!busy) closeLocal() },
        actions = {
            if (answer == null) {
                if (current.turns.isNotEmpty()) {
                    CountGlassIconButton(enabled = ready, onClick = { switchChat(listOf(Conversation("新对话")) + chats) }) {
                        Icon(MiuixIcons.Symbol.Add.toImageVector(), "新对话", Modifier.size(CountUiDefaults.GlassActionGlyphSize))
                    }
                }
                CountGlassMenu(enabled = !busy, entry = DropdownEntry(items = buildList {
                    if (chats.isNotEmpty()) {
                        add(DropdownItem(text = "历史对话", onClick = { focus.clearFocus(); history = true }))
                        add(DropdownItem(text = "重命名", onClick = { focus.clearFocus(); name.resetText(current.name); rename = true }))
                    }
                    add(DropdownItem(text = "生成$report", onClick = ::fillReport))
                    data?.signals?.forEach { label ->
                        add(DropdownItem(text = "核对${label}候选", onClick = {
                            focus.clearFocus()
                            run { local = localLedgerAnswer(repo, range, label) }
                        }))
                    }
                    add(DropdownItem(text = "查账示例", onClick = { focus.clearFocus(); examples = true }))
                    if (chats.isNotEmpty()) {
                        add(DropdownItem(text = "删除当前对话", onClick = { clear = "删除当前" }))
                        add(DropdownItem(text = "清空本范围对话", onClick = { clear = "清空本范围" }))
                    } else if (corruptLocalChats) {
                        add(DropdownItem(text = "清空本范围损坏对话", onClick = { clear = "清空本范围" }))
                    }
                })) {
                    Icon(MiuixIcons.Symbol.More.toImageVector(), "对话选项", Modifier.size(CountUiDefaults.GlassActionGlyphSize))
                }
            }
        },
        topBarBottomContent = {
            if (answer == null) ChatRangeButton(range, range != original, data, !busy) {
                focus.clearFocus()
                showRange = true
            }
        },
    ) {
        if (answer != null) {
            LocalLedgerResults(answer, busy, error, open, close = ::closeLocal, confirm = { batch = it })
        } else Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().scrollEndHaptic().overScrollVertical(onOffsetChanged = LocalCountOverscroll.current), overscrollEffect = null,
                state = list.trackPageScroll(),
                contentPadding = PaddingValues(start = CountUiDefaults.PagePadding, end = CountUiDefaults.PagePadding,
                    top = countTopPadding() + CountUiDefaults.SectionSpacing, bottom = CountUiDefaults.SectionSpacing),
                verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing),
            ) {
                item(key = "intro") {
                    Column {
                        monthly?.let { reportData ->
                            var expanded by rememberSaveable { mutableStateOf(false) }
                            val stale = data != null && reportData.optString("fingerprint") != data?.fingerprint
                            Card {
                                BasicComponent(title = "自动月报", summary = if (stale) "数据已变化，建议重新分析" else null,
                                    insideMargin = CountUiDefaults.RowPadding, onClick = { expanded = !expanded },
                                    endActions = { Text(if (expanded) "收起" else "查看", color = MiuixTheme.colorScheme.primary) })
                                if (expanded) {
                                    Box(Modifier.padding(CountUiDefaults.CardPadding)) {
                                        AiAnswerContent(reportData.getString("text"), data.takeUnless { stale })
                                    }
                                    TextButton("删除月报", { clear = "删除月报" }, enabled = !busy, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                        if (current.turns.isEmpty() && !answering) {
                            ChatStarters(range.direction == "INCOME", data?.signals.orEmpty(), report, ready,
                                fill = { question.setTextAndPlaceCursorAtEnd(it) }, fillReport = ::fillReport)
                        }
                    }
                }
                itemsIndexed(current.turns, key = { index, _ -> index }) { index, turn ->
                    val stale = data != null && turn.fingerprint != data?.fingerprint
                    ChatExchange(turn.question, turn.answer, data.takeUnless { stale }, stale,
                        turn.ids, open, review)
                    if (index == current.turns.lastIndex && turn.ids.isNotEmpty() && !answering) {
                        Text("可输入「第1笔分类改为餐饮」或「第1笔备注改为午餐」，本机预览后再确认。",
                            modifier = Modifier.padding(CountUiDefaults.RowPadding), style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
                pendingPrompt?.let { prompt ->
                    item(key = current.turns.size) {
                        val partial by partialFlow.collectAsStateWithLifecycle()
                        ChatExchange(prompt, partial.ifBlank { "正在分析…" }, data)
                    }
                }
            }
            if (error.isNotBlank()) Text(error, modifier = Modifier.padding(horizontal = 28.dp, vertical = 6.dp),
                style = MiuixTheme.textStyles.body2)
            if (reverse.isNotEmpty()) TextButton("撤销刚才的修改", { undoing = true }, Modifier.fillMaxWidth(), enabled = !busy)
            ChatComposer(question, host, details, busy, answering, ready, onDetails = { details = it },
                send = { focus.clearFocus(); ask() }, stop = { job?.cancel() })
        }
    }
    ChatRangeSheet(showRange, range, original, data?.summary, onDismiss = { showRange = false }) {
        showRange = false
        onRange(it)
    }
    CountGlassBottomSheet(history, "本范围的对话", onDismissRequest = { history = false }) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            itemsIndexed(chats) { i, chat ->
                BasicComponent(title = chat.name, summary = if (i == 0) "当前对话 · ${chat.turns.size} 轮" else "${chat.turns.size} 轮",
                    insideMargin = CountUiDefaults.RowPadding, onClick = {
                        history = false
                        if (i != 0) switchChat(listOf(chat) + chats.filterIndexed { j, _ -> j != i })
                    })
            }
        }
    }
    CountGlassDialog(show = rename, title = "重命名对话", onDismissRequest = { rename = false }) {
        TextField(state = name, colors = countTextFieldColors(), inputTransformation = keepTextPrefix(40), label = "对话名称",
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.fillMaxWidth().padding(bottom = CountUiDefaults.FormSpacing))
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { rename = false }, Modifier.weight(1f))
            CountDialogButton("保存", {
                rename = false
                run { save(listOf(current.copy(name = name.text.toString().trim())) + chats.drop(1)) }
            }, Modifier.weight(1f), enabled = !busy && name.text.isNotBlank(), role = GlassDialogButtonRole.Primary)
        }
    }
    CountGlassDialog(show = examples, title = "本机查账示例", onDismissRequest = { examples = false },
        summary = "「今年美团外卖花了多少钱」\n「上月商品豆浆」\n「本月预算」\n「把今年商户星巴克的备注改为咖啡」\n\n修改分类和备注会先预览，确认后才保存。") {
        CountDialogButton("知道了", { examples = false }, Modifier.fillMaxWidth(), role = GlassDialogButtonRole.Primary)
    }
    fun dismissEdit() { preview = null; batch = emptyList(); undoing = false }
    CountGlassDialog(show = preview != null || undoing || batch.isNotEmpty(),
        title = when {
            undoing -> "撤销刚才的修改"
            batch.isNotEmpty() -> "确认修改 ${batch.size} 笔账单？"
            else -> "核对这笔修改"
        },
        summary = preview?.description ?: "任一账单发生变化，整组操作将取消。仅可在当前页面撤销最近一次修改。",
        onDismissRequest = { dismissEdit() }) {
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { dismissEdit() }, Modifier.weight(1f))
            CountDialogButton("确认", {
                val undo = undoing
                val edit = preview
                val changes = when {
                    undo -> reverse
                    edit != null -> listOf(edit.change)
                    else -> batch.mapNotNull { it.change }
                }
                val expected = buildMap {
                    if (edit?.categoryName != null) put(requireNotNull(edit.change.categoryId), edit.categoryName)
                    for (row in batch) if (row.expectedCategory != null)
                        put(requireNotNull(row.change?.categoryId), row.expectedCategory)
                }
                dismissEdit()
                if (changes.isNotEmpty()) run {
                    val previous = app.writeGate.withWriteAccess {
                        check(ai.owns(ledger, repo) && ai.enabled(ledger))
                        try { repo.ledger.applyReview(changes, expected, reverting = undo) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { throw AiFailure("未写入，账单或分类可能已变化，请重新查询核对") }
                    }
                    reverse = if (undo) emptyList() else previous
                    local = null
                    if (!undo) question.clearAndForget()
                    data = loadAiStats(repo, range, false)
                    error = if (undo) "已撤销" else "已修改 ${changes.size} 笔，当前页面可撤销"
                    scrollToAnswer = true
                }
            }, Modifier.weight(1f), enabled = !busy, role = GlassDialogButtonRole.Primary)
        }
    }
    CountGlassDialog(show = clear.isNotEmpty(), title = if (clear == "删除月报") "删除月报？" else clear + "对话？", summary = "删除本机保存的内容后无法恢复。账单不会改变。",
        onDismissRequest = { clear = "" }) {
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { clear = "" }, Modifier.weight(1f))
            CountDialogButton("删除", {
                val deleteReport = clear == "删除月报"
                val next = if (clear == "删除当前") chats.drop(1) else emptyList()
                clear = ""
                run {
                    if (deleteReport) {
                        ai.localWrite(ledger, "month." + YearMonth.from(date), null)
                        monthly = null
                    } else {
                        save(next)
                        question.clearAndForget()
                        details = false
                        scrollToAnswer = true
                    }
                }
            }, Modifier.weight(1f), role = GlassDialogButtonRole.Destructive)
        }
    }
}

@Composable
private fun LocalLedgerResults(
    result: LocalAnswer, busy: Boolean, error: String, open: (Long) -> Unit,
    close: () -> Unit, confirm: (List<LocalMatch>) -> Unit,
) {
    val eligible = remember(result) { result.matches.filter { it.change != null } }
    val selected = remember(result) { mutableStateMapOf<Long, Boolean>() }
    val padding = CountUiDefaults.RowPadding
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = secondaryContentPadding(),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
        item {
            Card {
                SelectionContainer { Text(result.summary, modifier = Modifier.padding(CountUiDefaults.CardPadding),
                    style = MiuixTheme.textStyles.body1) }
                if (eligible.isNotEmpty()) {
                    CheckboxPreference(title = "全选可修改项", summary = "已选 ${selected.size} / ${eligible.size} 笔",
                        checked = selected.size == eligible.size, enabled = !busy, insideMargin = padding,
                        checkboxLocation = CheckboxLocation.End, onCheckedChange = { checked ->
                            if (checked) selected.putAll(eligible.associate { it.id to true }) else selected.clear()
                        })
                    BasicComponent(title = "确认所选修改", enabled = !busy && selected.isNotEmpty(), insideMargin = padding,
                        onClick = { confirm(eligible.filter { it.id in selected }) })
                }
                if (error.isNotBlank()) BasicComponent(title = error, insideMargin = padding)
                BasicComponent(title = "返回对话", enabled = !busy, onClick = close, insideMargin = padding)
            }
        }
        items(result.matches, key = { it.id }) { row ->
            Card {
                BasicComponent(title = row.title, summary = row.detail, enabled = !busy,
                    insideMargin = padding, onClick = { open(row.id) })
                if (row.change != null) {
                    CheckboxPreference(title = "修改这笔", checked = row.id in selected, enabled = !busy,
                        insideMargin = padding, checkboxLocation = CheckboxLocation.End, onCheckedChange = {
                            if (it) selected[row.id] = true else selected.remove(row.id)
                        })
                }
            }
        }
    }
}
