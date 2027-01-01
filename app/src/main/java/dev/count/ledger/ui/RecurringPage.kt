package dev.count.ledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.count.ledger.core.Money
import dev.count.ledger.data.RecurringRule
import dev.count.ledger.data.MemoryRuleMatcher
import dev.count.ledger.data.RecurringOccurrence
import dev.count.ledger.data.RecurringEdit
import dev.count.ledger.data.OpeningConfirmation
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.time.ZoneId
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Button
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassTabRow
import top.yukonga.miuix.kmp.preference.ArrowPreference

private val directions = mapOf("EXPENSE" to "支出", "INCOME" to "收入", "TRANSFER" to "转账")

private fun FoundationState.transferLabel(from: Long, to: Long?): String {
    fun name(id: Long?) = accounts.find { it.id == id }?.name ?: "账户不可用"
    return "${name(from)} → ${name(to)}"
}

@Composable
private fun RecurringAccounts(
    state: FoundationState, transfer: Boolean, from: Long?, to: Long?,
    selectFrom: (Long) -> Unit, selectTo: (Long) -> Unit,
) {
    val choices = state.accounts.filter { !it.archived && it.nature == "ASSET" }.map { it.id.toString() to it.name }
    ChoiceField(if (transfer) "转出账户" else "账户", from?.toString().orEmpty(), choices,
        emptySheetHint = "请先添加可用账户") { selectFrom(it.toLong()) }
    if (transfer) {
        ChoiceField("转入账户", to?.toString().orEmpty(), choices.filterNot { it.first == from?.toString() },
            emptySheetHint = "请先添加另一个可用账户") { selectTo(it.toLong()) }
    }
}

private fun dayLabel(weekly: Boolean, day: Int) =
    if (weekly) "每周${"一二三四五六日"[day - 1]}" else "每月 ${day} 日"

@Composable
internal fun RecurringPage(
    state: FoundationState, model: FoundationViewModel, busy: Boolean,
    back: () -> Unit, review: (RecurringOccurrence) -> Unit, edit: (RecurringRule?) -> Unit,
) {
    val rules by model.recurringRules.collectAsStateWithLifecycle(null)
    val rows by model.recurringRows.collectAsStateWithLifecycle(emptyList())
    var selected by remember { mutableStateOf(emptySet<RecurringOccurrence>()) }
    var prompt by remember { mutableStateOf<RecurringPrompt?>(null) }
    fun confirmBatch(skip: Boolean) {
        val batch = selected.toList()
        val verb = if (skip) "跳过" else "补记"
        val message = if (skip) "这些期次不会再生成，其他期次不受影响。" else
            "按各期原计划日期和金额入账。遇到疑似重复或异常时整批不入账。"
        prompt = RecurringPrompt(message, {
            model.resolveRecurring(batch, skip) { selected = emptySet() }
        }, "$verb${batch.size} 期？", "确认$verb")
    }
    var stopping by remember { mutableStateOf<RecurringRule?>(null) }
    LaunchedEffect(rows) { selected = selected.intersect(rows.map { it.occurrence }.toSet()) }
    val today by produceState(LocalDate.now()) {
        while (true) {
            value = LocalDate.now()
            delay(60_000)
        }
    }
    SecondaryPage("周期记账", back, floatingActionButton = {
        if (selected.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.PagePadding),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(enabled = !busy, onClick = { confirmBatch(true) }, modifier = Modifier.weight(1f).dialogTrigger()) {
                    Text("跳过 ${selected.size} 期")
                }
                Button(enabled = !busy, onClick = { confirmBatch(false) }, modifier = Modifier.weight(1f).dialogTrigger()) {
                    Text("补记 ${selected.size} 期")
                }
            }
        }
    }) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = CountUiDefaults.PagePadding),
            contentPadding = PaddingValues(top = countTopPadding() + 12.dp, bottom = countBottomPadding() + if (selected.isEmpty()) 24.dp else 100.dp),
            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing),
        ) {
            item {
                Text("到期默认生成草稿。自动入账只更新账本，不会实际扣款或转账。漏期和异常留待核对。")
                TextButton(text = "添加周期规则", enabled = !busy, onClick = { edit(null) },
                    modifier = Modifier.fillMaxWidth())
            }
            items(rules.orEmpty(), key = { it.id }) { rule ->
                val account = state.accounts.find { it.id == rule.accountId && !it.archived }
                val leafIds = MemoryRuleMatcher.buildSelectableCategoryIds(state.categories, rule.direction)
                val category = filterSelectableCategories(state.categories, rule.direction).find { it.id == rule.categoryId }
                val categorySummary = when {
                    category == null -> "分类不可用"
                    category.id !in leafIds -> "${category.name}（需改选二级分类）"
                    else -> category.name
                }
                val direction = directions.getValue(rule.direction)
                val next = rule.nextDay?.let(LocalDate::ofEpochDay) ?: rule.nextDate(today)
                val status = when {
                    next != null && next <= today -> "待检查 $next"
                    next != null -> "下次 $next"
                    rule.status == "PAUSED" -> "已暂停"
                    else -> "已停用"
                }
                val summary = listOfNotNull(
                    "${dayLabel(rule.weekly, rule.scheduledDay)} · $status",
                    if (rule.direction == "TRANSFER") state.transferLabel(rule.accountId, rule.toAccountId)
                    else "${account?.name ?: "账户不可用"} · $categorySummary",
                    if (rule.autoPost) "自动入账" else "到期生成草稿",
                    rule.note.ifBlank { null },
                ).joinToString("\n")
                Card(Modifier.fillMaxWidth()) {
                    ArrowPreference(title = "$direction ¥${Money.formatDisplay(rule.amountMinor)}",
                        summary = summary, insideMargin = CountUiDefaults.RowPadding,
                        enabled = !busy && rule.status != "STOPPED", onClick = { edit(rule) })
                    if (rule.status != "STOPPED") {
                        Row(Modifier.padding(horizontal = CountUiDefaults.CardInset),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TextButton(text = if (next == null) "恢复" else "暂停", enabled = !busy,
                                modifier = Modifier.weight(1f), onClick = {
                                    model.saveRecurringRule(rule.copy(status = if (next == null) "ACTIVE" else "PAUSED"))
                                })
                            TextButton(text = "停用", enabled = !busy, modifier = Modifier.weight(1f).dialogTrigger(),
                                onClick = { stopping = rule })
                        }
                    }
                }
            }
            if (rows.isNotEmpty()) item { SectionTitle("执行记录") }
            items(rows, key = { "period-${it.occurrence.ruleId}-${it.occurrence.plannedDay}" }) { row ->
                val occurrence = row.occurrence
                val status = when (occurrence.state) {
                    "POSTED" -> if (row.billDeleted) "账单已删除" else "已入账"
                    "DRAFT" -> "草稿"
                    "MISSED" -> "漏期待核对"
                    "SKIPPED" -> "已跳过"
                    else -> "待核对"
                }
                val direction = typeName(row.direction)
                val pending = occurrence.state in setOf("DRAFT", "REVIEW", "MISSED")
                val date = LocalDate.ofEpochDay(occurrence.plannedDay)
                Card(Modifier.fillMaxWidth()) {
                    BasicComponent(
                        title = "$date · $status",
                        onClick = if (!busy && pending) ({ review(occurrence) }) else null,
                        endActions = {
                            if (occurrence.state == "MISSED") {
                                Checkbox(state = ToggleableState(occurrence in selected), enabled = !busy,
                                    modifier = Modifier.semantics { contentDescription = "选择 $date $direction ${Money.formatDisplay(row.amountMinor)}" },
                                    onClick = {
                                        if (!busy) selected = if (occurrence in selected) selected - occurrence else selected + occurrence
                                    })
                            } else if (pending) Text("核对")
                        },
                        summary = if (row.billDeleted) "本期不会重复入账" else listOfNotNull("$direction ¥${Money.formatDisplay(row.amountMinor)}",
                            if (row.direction == "TRANSFER") state.transferLabel(row.accountId, row.toAccountId) else null,
                            row.note.ifBlank { null }, occurrence.reason).joinToString(" · "),
                        insideMargin = CountUiDefaults.RowPadding,
                    )
                }
            }
        }
    }
    RecurringPromptDialog(prompt, busy) { prompt = null }
    RetainedDialog(stopping) { rule, finished ->
        CountGlassDialog(stopping != null, "停用周期规则？", "停用后不能恢复，历史记录会保留。", { stopping = null }, finished) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CountDialogButton("取消", { stopping = null }, Modifier.weight(1f))
                CountDialogButton("停用", {
                    if (stopping != rule) return@CountDialogButton
                    model.saveRecurringRule(rule.copy(status = "STOPPED")) { stopping = null }
                }, Modifier.weight(1f), enabled = stopping != null && !busy, role = GlassDialogButtonRole.Primary)
            }
        }
    }
}

@Composable
internal fun RecurringEditor(
    route: CountRoute.RecurringEdit, state: FoundationState, model: FoundationViewModel,
    busy: Boolean, back: () -> Unit,
) {
    val rules by model.recurringRules.collectAsStateWithLifecycle(null)
    val original = rules?.find { it.id == route.id && it.revision == route.revision }
    SecondaryPage(if (route.id == null) "添加周期规则" else "编辑周期规则", back) {
        if (route.id != null && original == null) {
            if (rules != null) Text("规则已变更，请返回后重新打开", Modifier.padding(top = countTopPadding()))
            return@SecondaryPage
        }
        val id = rememberSaveable { original?.id ?: UUID.randomUUID().toString() }
        var direction by rememberSaveable { mutableStateOf(original?.direction ?: "EXPENSE") }
        val amount = rememberSaveable(saver = TextFieldState.Saver) {
            TextFieldState(original?.let { Money.format(it.amountMinor) }.orEmpty())
        }
        val transfer = direction == "TRANSFER"
        var account by rememberSaveable { mutableStateOf(original?.accountId) }
        var toAccount by rememberSaveable { mutableStateOf(original?.toAccountId) }
        var category by rememberSaveable { mutableStateOf(original?.categoryId) }
        val noteField = rememberDraftText() { original?.note.orEmpty() }
        val note by noteField
        var start by rememberSaveable {
            mutableStateOf((original?.let { LocalDate.ofEpochDay(it.startDay) } ?: LocalDate.now()).toString())
        }
        var weekly by rememberSaveable { mutableStateOf(original?.weekly ?: false) }
        val date = LocalDate.parse(start)
        var selectedDay by rememberSaveable { mutableStateOf(original?.scheduledDay) }
        val day = selectedDay ?: if (weekly) date.dayOfWeek.value else date.dayOfMonth
        var autoPost by rememberSaveable { mutableStateOf(original?.autoPost ?: false) }
        var error by rememberSaveable { mutableStateOf<String?>(null) }
        var saved by remember(route.id, route.revision) { mutableStateOf(false) }
        RecordingForm("保存", !busy && !saved, error, save = {
            if (saved) return@RecordingForm
            try {
                val minor = Money.parse(amount.text.toString())
                require(minor > 0) { "金额必须大于零" }
                val accountId = requireNotNull(account) { "请选择账户" }
                val destination = if (transfer) requireNotNull(toAccount) { "请选择转入账户" } else null
                val categoryId = if (transfer) null else requireNotNull(category) { "请选择分类" }
                val rule = RecurringRule(id, route.revision, original?.effectiveDay ?: date.toEpochDay(),
                    date.toEpochDay(), weekly, day, direction, minor, accountId, categoryId, note.trim(),
                    original?.status ?: "ACTIVE", autoPost = autoPost, toAccountId = destination)
                error = null
                model.saveRecurringRule(rule) {
                    saved = true
                    back()
                }
            } catch (failure: IllegalArgumentException) {
                error = failure.message
            }
        }, amount = amount, amountLabel = "固定金额", header = {
            GlassTabRow(tabs = directions.values.toList(), selectedIndex = directions.keys.indexOf(direction),
                onSelect = {
                    val next = directions.keys.elementAt(it)
                    if (direction != next) {
                        category = null
                        toAccount = null
                        autoPost = false
                    }
                    direction = next
                }, backdrop = null, modifier = Modifier.fillMaxWidth())
        }) {
            RecurringAccounts(state, transfer, account, toAccount, {
                account = it
                if (it == toAccount) toAccount = null
            }, { toAccount = it })
            if (!transfer) CategoryPickerField("分类", category, filterSelectableCategories(state.categories, direction),
                allCategories = state.categories) { category = it }
            DateTimePickerField(start, "起始日", includeTime = false) { start = it }
            GlassTabRow(tabs = listOf("每月", "每周"), selectedIndex = if (weekly) 1 else 0,
                onSelect = {
                    if (weekly != (it == 1)) selectedDay = null
                    weekly = it == 1
                }, backdrop = null, modifier = Modifier.fillMaxWidth())
            ChoiceField("重复日期", day.toString(), (1..(if (weekly) 7 else 31)).map {
                it.toString() to dayLabel(weekly, it)
            }) { selectedDay = it.toInt() }
            if (!weekly && day > 28) Text("当月没有这一天时取月末，下个月仍按 $day 日计算。")
            FormText(noteField, "备注（可选）")
            Card(Modifier.fillMaxWidth()) {
                SwitchPreference(
                    title = "自动入账", checked = autoPost, enabled = !busy,
                    summary = "只对这条规则生效。今天到期的规则保存后即可入账，不会实际扣款或转账。",
                    insideMargin = CountUiDefaults.RowPadding,
                    onCheckedChange = { autoPost = it },
                )
            }
            Text("从起始日和今天中较晚的一天开始计算。恢复备份后需重新开启自动入账。")
        }
    }
}

internal data class RecurringPrompt(
    val message: String,
    val confirm: () -> Unit,
    val title: String = "可能重复记账",
    val label: String = "另记一笔",
    val skipsPeriod: Boolean = false,
)

@Composable
internal fun RecurringPromptDialog(prompt: RecurringPrompt?, busy: Boolean, close: () -> Unit) {
    RetainedDialog(prompt) { displayed, finished ->
        CountGlassDialog(prompt != null, displayed.title, displayed.message, close, finished) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CountDialogButton("取消", close, Modifier.weight(1f))
                CountDialogButton(displayed.label, { if (prompt != null) { close(); prompt.confirm() } }, Modifier.weight(1f),
                    enabled = prompt != null && !busy, role = GlassDialogButtonRole.Primary)
            }
        }
    }
}

@Composable
internal fun RecurringReviewPage(
    route: CountRoute.RecurringReview, state: FoundationState, model: FoundationViewModel,
    busy: Boolean, back: () -> Unit,
) {
    val rows by model.recurringRows.collectAsStateWithLifecycle(null)
    val row = rows?.find { it.occurrence.ruleId == route.id && it.occurrence.plannedDay == route.day }
    SecondaryPage("核对本期", back) {
        if (row == null || row.occurrence.state !in setOf("DRAFT", "REVIEW", "MISSED")) {
            if (rows != null) Text("期次已变更，请返回列表", Modifier.padding(top = countTopPadding()))
            return@SecondaryPage
        }
        val date = LocalDate.ofEpochDay(route.day)
        val direction = directions.getValue(row.direction)
        val amount = rememberSaveable(saver = TextFieldState.Saver) { TextFieldState(Money.format(row.amountMinor)) }
        var accountId by rememberSaveable { mutableLongStateOf(row.accountId) }
        val transfer = row.direction == "TRANSFER"
        var toAccountId by rememberSaveable { mutableStateOf(row.toAccountId) }
        val toOpeningAmountField = rememberDraftText(toAccountId)
        var toOpeningAmount by toOpeningAmountField
        var categoryId by rememberSaveable { mutableStateOf<Long?>(row.categoryId) }
        val noteField = rememberDraftText() { row.note }
        val note by noteField
        val openingAmountField = rememberDraftText(accountId)
        var openingAmount by openingAmountField
        var prompt by remember { mutableStateOf<RecurringPrompt?>(null) }
        var error by rememberSaveable { mutableStateOf<String?>(null) }
        var saved by remember(route.id, route.day) { mutableStateOf(false) }
        val finishSaved: () -> Unit = {
            saved = true
            back()
        }
        val account = state.accounts.find { it.id == accountId && !it.archived && it.nature == "ASSET" }
        val at = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val to = state.accounts.find { it.id == toAccountId && !it.archived && it.nature == "ASSET" }
        val beforeFrom = account != null && at < account.openingAt
        val beforeTo = to != null && at < to.openingAt
        val beforeOpening = beforeFrom || beforeTo
        val selected = listOf(row.occurrence)
        RecordingForm("确认入账", !busy && !saved && !(beforeOpening && state.hidden), error, save = {
            if (saved) return@RecordingForm
            try {
                val target = requireNotNull(account) { "请选择可用账户" }
                val minor = Money.parse(amount.text.toString())
                require(minor > 0) { "金额必须大于零" }
                val opening = if (beforeFrom) OpeningConfirmation(target.version, at, Money.parse(openingAmount)) else null
                val destination = if (transfer) requireNotNull(to) { "请选择可用转入账户" } else null
                val toOpening = if (beforeTo) OpeningConfirmation(requireNotNull(to).version, at, Money.parse(toOpeningAmount)) else null
                val category = if (transfer) null else {
                    val chosen = requireNotNull(categoryId) { "请选择分类" }
                    require(chosen in MemoryRuleMatcher.buildSelectableCategoryIds(state.categories, row.direction)) {
                        "该分类下有二级分类，请选择具体的二级分类"
                    }
                    chosen
                }
                val edit = RecurringEdit(target.id, category, minor, note, opening, destination?.id, toOpening)
                val save = {
                    if (!saved) model.resolveRecurring(selected, false, edit,
                        warn = { reason, retry -> prompt = RecurringPrompt(reason, retry) }, done = finishSaved)
                }
                error = null
                if (!beforeOpening) save() else {
                    val balances = listOfNotNull(
                        opening?.let { "${target.name} ${Money.formatDisplay(it.openingMinor)}" },
                        toOpening?.let { "${to?.name} ${Money.formatDisplay(it.openingMinor)}" },
                    ).joinToString("、")
                    prompt = RecurringPrompt(
                        "$date 开始前的余额将设为 $balances，与本期账单一起保存。",
                        save, "确认前移期初", "确认并保存")
                }
            } catch (failure: IllegalArgumentException) {
                error = failure.message
            }
        }, amount = amount, amountLabel = "本期金额", header = {
            Text("$date · $direction · 修改仅对本期生效")
            row.occurrence.reason?.let { Text(it) }
        }) {
            RecurringAccounts(state, transfer, account?.id, to?.id, {
                accountId = it
                if (it == toAccountId) toAccountId = null
            }, { toAccountId = it })
            if (!transfer) CategoryPickerField("分类", categoryId, filterSelectableCategories(state.categories, row.direction),
                allCategories = state.categories) { categoryId = it }
            FormText(noteField, "备注（可选）")
            if (beforeOpening && state.hidden) Text("请先显示账户金额，再确认前移期初")
            else {
                if (beforeFrom) FormText(openingAmountField, "${account.name} $date 开始前的余额", KeyboardType.Decimal)
                if (beforeTo) FormText(toOpeningAmountField, "${to.name} $date 开始前的余额", KeyboardType.Decimal)
            }
            TextButton(text = "跳过本期", enabled = !busy && !saved, modifier = Modifier.fillMaxWidth().dialogTrigger(), onClick = {
                if (saved) return@TextButton
                prompt = RecurringPrompt("跳过后本期不会再生成，其他期次不受影响。", {
                    if (!saved) model.resolveRecurring(selected, true, done = finishSaved)
                }, "跳过本期？", "确认跳过", skipsPeriod = true)
            })
        }
        if (beforeOpening && state.hidden && prompt?.skipsPeriod != true) {
            LaunchedEffect(Unit) { prompt = null; openingAmount = ""; toOpeningAmount = "" }
        } else RecurringPromptDialog(prompt, busy || saved) { prompt = null }
    }
}
