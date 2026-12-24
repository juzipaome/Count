package dev.count.ledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.count.ledger.ai.AiService
import dev.count.ledger.ai.AiFailure
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.ReviewChange
import dev.count.ledger.data.MemoryRuleMatcher
import dev.count.ledger.data.localDateOf
import dev.count.ledger.core.Money
import dev.count.ledger.LedgerApplication
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private data class ChatTurn(val question: String, val answer: String, val evidence: String, val ids: List<Long>, val versions: List<Long>)
private data class Conversation(val name: String, val turns: List<ChatTurn> = emptyList())

private fun encodeChats(chats: List<Conversation>) = JSONArray().apply {
    chats.forEach { chat ->
        val turns = JSONArray()
        chat.turns.forEach { turns.put(JSONArray().put(it.question).put(it.answer).put(it.evidence).put(JSONArray(it.ids)).put(JSONArray(it.versions))) }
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
                row.optJSONArray(4)?.let { values -> List(values.length()) { values.getLong(it) } }.orEmpty())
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
    val period = dev.count.ledger.data.StatisticsPeriod.parse(value.trim()).toAiStatsScope()
    return base.copy(start = period.start, end = period.end)
}

internal suspend fun generateMonthlyReport(ai: dev.count.ledger.ai.AiService, repo: FoundationRepository,
    month: YearMonth = YearMonth.now().minusMonths(1)) {
    val ledger = ai.ledgerId()
    if (!ai.owns(ledger, repo) || !ai.needsReport(ledger, month.toString())) return
    val config = repo.aiConfig()
    val range = dev.count.ledger.data.StatisticsPeriod.Month(month).toAiStatsScope()
    val data = loadAiStats(repo, range, false)
    val payload = JSONObject().put("question", "生成月报，概括收支结构、预算和待结算，给出具体建议。")
        .put("statistics", data.payload)
    val answer = ai.request(config, ledger, payload, stream = {}, monthly = month.toString()) {
        ai.owns(ledger, repo) && ai.monthlyEnabled(ledger)
    }
    ai.localWrite(ledger, "month.$month", JSONObject().put("text", answer).put("summary", data.summary).toString())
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
    open: (Long) -> Unit, review: (Long) -> Unit) {
    var period by rememberSaveable(original) { mutableStateOf("") }
    var active by rememberSaveable(original, stateSaver = aiStatsScopeSaver) { mutableStateOf(original) }
    var invalid by remember { mutableStateOf(false) }
    key(active) {
        ChatForPeriod(ai, repo, active, open, review) { busy ->
            TextField(value = period, onValueChange = { period = it.take(7); invalid = false },
                label = "临时范围，如 2026-12 或 2026", enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
            TextButton(if (period.isBlank()) "恢复入口范围" else "切换范围", {
                val next = if (period.isBlank()) original else runCatching { analysisScope(original, period) }.getOrNull()
                if (next == null) invalid = true else { active = next; invalid = false }
            }, Modifier.fillMaxWidth(), enabled = !busy)
            if (invalid) Text("请输入有效年份或年月")
        }
    }
}

@Composable
private fun ChatForPeriod(ai: AiService, repo: FoundationRepository, range: AiStatsScope,
    open: (Long) -> Unit, review: (Long) -> Unit, periodPicker: @Composable (Boolean) -> Unit) {
    val app = LocalContext.current.applicationContext as LedgerApplication
    val ledger = remember(ai) { ai.ledgerId() }
    val key = "chat." + listOf(range.start, range.end, range.direction, range.categoryId, range.categoryExact).joinToString(".")
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<AiStatsData?>(null) }
    var chats by remember { mutableStateOf(emptyList<Conversation>()) }
    var question by rememberSaveable(key) { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var details by rememberSaveable(key) { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val partialFlow = remember { MutableStateFlow("") }
    val partial by partialFlow.collectAsStateWithLifecycle()
    var error by remember { mutableStateOf("") }
    var monthly by remember { mutableStateOf<JSONObject?>(null) }
    var host by remember { mutableStateOf("") }
    var manage by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<ChatEdit?>(null) }
    var reverse by remember { mutableStateOf<ReviewChange?>(null) }
    var undoing by remember { mutableStateOf(false) }
    var clear by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    var scrollToAnswer by remember { mutableStateOf(false) }
    val busy = job != null
    val current = chats.firstOrNull() ?: Conversation("新对话")
    val serviceReady = ai.owns(ledger, repo) && ai.enabled(ledger)
    if (!serviceReady) { Text("请在设置中启用 AI 助手", Modifier.padding(secondaryContentPadding())); return }
    LaunchedEffect(Unit) {
        try {
            host = repo.aiConfig().baseUrl
            chats = ai.localRead(ledger, key)?.let(::decodeChats).orEmpty()
            data = loadAiStats(repo, range, false)
            val month = YearMonth.from(LocalDate.parse(range.start))
            if (range == dev.count.ledger.data.StatisticsPeriod.Month(month).toAiStatsScope())
                monthly = ai.localRead(ledger, "month.$month")?.let(::JSONObject)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "无法加载该范围的账单或本地对话" }
    }
    fun run(work: suspend () -> Unit) {
        if (job != null) return
        error = ""
        job = scope.launch(start = CoroutineStart.LAZY) {
            try { work() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = (e as? AiFailure)?.message ?: "操作失败，请检查服务或账单状态" }
            finally { partialFlow.value = ""; job = null }
        }
        job?.start()
    }
    suspend fun save(next: List<Conversation>) {
        check(ai.owns(ledger, repo))
        ai.localWrite(ledger, key, if (next.isEmpty()) null else encodeChats(next))
        chats = next
    }
    fun ask() {
        val prompt = question.trim()
        if (prompt.isBlank()) return
        run {
            val last = current.turns.lastOrNull()
            val edit = previewChatEdit(repo, prompt, last?.ids.orEmpty(), last?.versions.orEmpty())
            if (edit != null) { preview = edit; return@run }
            val config = repo.aiConfig()
            check(config.baseUrl == host && ai.owns(ledger, repo))
            val snapshot = loadAiStats(repo, range, details)
            val previous = JSONArray()
            current.turns.takeLast(3).filter { details || it.ids.isEmpty() }.forEach {
                previous.put(JSONArray().put(it.question).put(it.answer.take(1000)))
            }
            val payload = JSONObject().put("question", prompt).put("statistics", snapshot.payload).put("previous", previous)
            partialFlow.value = "正在分析…"
            val answer = ai.request(config, ledger, payload, stream = { partialFlow.value = it }) { ai.owns(ledger, repo) }
            val turn = ChatTurn(prompt, answer, snapshot.summary, snapshot.ids, snapshot.versions)
            val updated = Conversation(if (current.turns.isEmpty() && current.name == "新对话") prompt.take(22) else current.name,
                current.turns + turn)
            save(listOf(updated) + chats.drop(1))
            question = ""
            data = snapshot
            scrollToAnswer = true
        }
    }
    LaunchedEffect(scrollToAnswer) {
        if (scrollToAnswer) {
            list.scrollToItem(current.turns.size + (if (manage) 1 else 0) + (if (monthly != null) 1 else 0))
            scrollToAnswer = false
        }
    }
    val date = LocalDate.parse(range.start)
    val report = if (date.dayOfYear == 1 && range.end == date.withMonth(12).withDayOfMonth(31).toString()) "年报"
        else if (date.dayOfMonth == 1 && range.end == YearMonth.from(date).atEndOfMonth().toString()) "月报" else "趋势报告"
    val rowPadding = CountUiDefaults.RowPadding
    LazyColumn(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical().imePadding(), state = list, contentPadding = secondaryContentPadding(),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
        item {
            Card {
                BasicComponent(title = "本地统计", summary = data?.summary ?: "读取中", insideMargin = rowPadding)
                BasicComponent(title = "范围与对话管理", summary = current.name, insideMargin = rowPadding, onClick = { manage = !manage; name = current.name })
            }
        }
        monthly?.let { reportData ->
            item {
                Card {
                    BasicComponent(title = "自动月报" + if (reportData.optString("summary") == data?.summary) "" else " · 汇总已变化",
                        summary = reportData.getString("text"), insideMargin = rowPadding)
                    BasicComponent(title = "删除月报", enabled = !busy, insideMargin = rowPadding, onClick = { clear = "删除月报" })
                }
            }
        }
        if (manage) item {
            Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                periodPicker(busy)
                if (chats.isNotEmpty()) {
                    Card {
                        GlassDropdownPreference(title = "本范围对话", items = chats.map { it.name }, selectedIndex = 0,
                            onSelectedIndexChange = { i -> run { save(listOf(chats[i]) + chats.filterIndexed { j, _ -> j != i }); name = chats.first().name } },
                            enabled = !busy, insideMargin = rowPadding, backdrop = LocalCountBackdrop.current)
                    }
                    TextField(value = name, onValueChange = { name = it.take(40) }, label = "对话名称",
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                        TextButton("重命名", { run { save(listOf(current.copy(name = name.trim())) + chats.drop(1)) } },
                            Modifier.weight(1f), enabled = !busy && name.isNotBlank())
                        TextButton("新对话", { run { save(listOf(Conversation("新对话")) + chats); name = "新对话" } },
                            Modifier.weight(1f), enabled = !busy && current.turns.isNotEmpty())
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                        TextButton("删除当前", { clear = "删除当前" }, Modifier.weight(1f), enabled = !busy)
                        TextButton("清空本范围", { clear = "清空本范围" }, Modifier.weight(1f), enabled = !busy)
                    }
                }
            }
        }
        current.turns.forEach { turn ->
            item {
                Card {
                    BasicComponent(title = turn.question, summary = turn.answer, insideMargin = rowPadding)
                    if (data != null && turn.evidence != data?.summary) BasicComponent(title = "汇总已有变化，建议重新分析", insideMargin = rowPadding)
                    turn.ids.forEachIndexed { i, id ->
                        BasicComponent(title = "明细 " + (i + 1), insideMargin = rowPadding, onClick = { open(id) },
                            endActions = { TextButton("核对分类和备注", { review(id) }) })
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                if (reverse != null) TextButton("撤销刚才的修改", { undoing = true }, Modifier.fillMaxWidth(), enabled = !busy)
                if (current.turns.lastOrNull()?.ids?.isNotEmpty() == true)
                    Text("可输入「第1笔分类改为餐饮」或「第1笔备注改为午餐」，本机预览后再确认。")
                if (partial.isNotBlank()) Text(partial)
                if (error.isNotBlank()) Text(error)
                Card {
                    BasicComponent(title = "生成" + report, summary = "填入问题，点击发送后才调用",
                        enabled = !busy, insideMargin = rowPadding, onClick = { question = "请生成本范围的" + report + "，分析收支结构、待结算、预算和可执行的建议。" })
                    SwitchPreference(title = "附带相关明细", summary = "最多 20 笔最近交易的日期、金额、分类、商户和商品",
                        checked = details, enabled = !busy, insideMargin = rowPadding, onCheckedChange = { details = it })
                }
                TextField(value = question, onValueChange = { question = it.take(1200) }, label = "想了解这段时间的哪笔开销？",
                    enabled = !busy, modifier = Modifier.fillMaxWidth())
                Text("发送问题、范围汇总和最近三轮对话至 " + host + "，服务商可能收费。回答仅供参考。")
                if (busy) TextButton("停止", { job?.cancel() }, Modifier.fillMaxWidth())
                else TextButton("发送", { ask() }, Modifier.fillMaxWidth(), enabled = data != null && question.isNotBlank(),
                    colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
    CountGlassDialog(show = preview != null || undoing, title = if (undoing) "撤销刚才的修改" else "核对这笔修改",
        summary = if (undoing) "仅在这笔账单未发生其他变化时恢复。" else preview?.description,
        onDismissRequest = { preview = null; undoing = false }) {
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { preview = null; undoing = false }, Modifier.weight(1f))
            CountDialogButton("确认", {
                val edit = preview
                val change = if (undoing) reverse else edit?.change
                preview = null
                undoing = false
                if (change != null) run {
                    val previous = app.writeGate.withWriteAccess {
                        check(ai.owns(ledger, repo))
                        if (edit?.categoryName != null) check(repo.categories.first().any {
                            it.id == change.categoryId && it.name == edit.categoryName })
                        repo.ledger.applyReview(listOf(change)).single()
                    }
                    reverse = if (edit == null) null else previous
                    if (edit != null) question = ""
                    data = loadAiStats(repo, range, false)
                    error = if (edit == null) "已撤销" else "已修改，当前页面可撤销"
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
                    } else { save(next); name = next.firstOrNull()?.name ?: "新对话" }
                }
            }, Modifier.weight(1f), role = GlassDialogButtonRole.Destructive)
        }
    }
}
