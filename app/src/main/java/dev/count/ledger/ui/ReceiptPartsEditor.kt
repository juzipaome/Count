package dev.count.ledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import dev.count.ledger.core.AaSplit
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.count.ledger.core.Money
import dev.count.ledger.data.*
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

// A direct link uses the normal optional amount. A previously split row must keep its
// version even when it is the only one left, so the repository can reject stale edits.
internal data class ReceiptSelection(
    val targetId: Long? = null,
    val parts: List<ReceiptPart> = emptyList(),
)

internal fun List<Long>.toggleExpense(id: Long?): List<Long> = when {
    id == null -> emptyList()
    id in this -> this - id
    else -> this + id
}

internal fun resolveReceiptSelection(
    selected: List<Long>,
    type: String,
    options: Map<Long, ReceiptExpenseOption>,
    current: Map<Long, ReceiptPart>,
    seed: ReceiptPart? = null,
    baseline: Map<Long, Long> = emptyMap(),
    managing: Boolean = false,
): ReceiptSelection? {
    if (selected.distinct().size != selected.size) return null
    val rows = selected.map { id ->
        val option = options[id] ?: return null
        if (!option.isSelectableFor(type) && id !in baseline) return null
        if (!managing && selected.size == 1 && id !in current) return ReceiptSelection(targetId = id)
        current[id] ?: seed?.takeIf { it.expenseId == id } ?: run {
            val prior = baseline[id] ?: 0L
            val amount = option.suggested(type, prior)
            ReceiptPart(id, amount, option.transaction.version, option.suggestEnd(type, amount, prior))
        }
    }
    return ReceiptSelection(parts = rows)
}

// A part's persisted endSettlement is the effective value, not proof the user chose it.
internal fun Map<Long, Boolean>.retainAaEndChoices(
    next: List<ReceiptPart>,
    previousTarget: Long? = null,
    previousTargetChoice: Boolean? = null,
): Map<Long, Boolean> = buildMap {
    for (part in next) {
        val id = part.expenseId
        val choice = if (id == previousTarget) previousTargetChoice else this@retainAaEndChoices[id]
        if (choice != null) put(id, choice)
    }
}

internal fun ReceiptPart.withAllocationInput(
    raw: String,
    type: String,
    option: ReceiptExpenseOption?,
    endOverride: Boolean?,
): ReceiptPart {
    val amount = runCatching { Money.parse(raw) }.getOrNull()?.takeIf { it > 0L } ?: 0L
    val end = endOverride ?: if (type == "AA_RECEIPT" && amount != amountMinor)
        option?.suggestEnd(type, amount) == true else endSettlement
    return copy(amountMinor = amount, endSettlement = end)
}

// Shared by new receipts and management. Picker changes stay local until confirmation.
@Composable
internal fun ReceiptPartsEditor(
    type: String,
    received: Long?,
    options: List<ReceiptExpenseOption>,
    parts: List<ReceiptPart>,
    busy: Boolean,
    onChange: (List<ReceiptPart>) -> Unit,
    baseline: List<ReceiptPart> = emptyList(),
    income: Long = 0L,
    seed: ReceiptPart? = null,
    targetId: Long? = null,
    entrySummary: String? = null,
    loading: Boolean = false,
    onSingle: (Long) -> Unit = {},
    managing: Boolean = false,
    onCommit: (() -> Unit)? = null,
    aaEndChoices: Map<Long, Boolean> = emptyMap(),
    onAaEndChoice: (Set<Long>, Boolean) -> Unit = { _, _ -> },
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val byId = remember(options) { options.associateBy { it.transaction.id } }
    val original = remember(baseline) { baseline.associate { it.expenseId to it.amountMinor } }
    val current = parts.associateBy { it.expenseId }
    val selectable = remember(options, type, original) {
        options.filter { it.isSelectableFor(type) || it.transaction.id in original }
    }
    val selectableIds = remember(selectable) { selectable.mapTo(mutableSetOf()) { it.transaction.id } }
    var picking by rememberSaveable { mutableStateOf(false) }
    var selection by rememberSaveable { mutableStateOf(listOf<Long>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    var editVisible by rememberSaveable { mutableStateOf(false) }
    var people by rememberSaveable { mutableIntStateOf(2) }
    val inputField = rememberDraftText()
    var input by inputField
    var endChoice by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val capacity = received?.let { Money.subtract(it, income) }
    val total = runCatching { parts.fold(0L) { sum, row -> Money.add(sum, row.amountMinor) } }.getOrNull()
    val left = if (capacity != null && total != null && capacity >= 0) Money.subtract(capacity, total) else null
    val invalid = when {
        total == null -> "分配总额超出范围"
        left != null && left < 0 -> "超出 ${Money.formatDisplay(Money.negate(left))}，请调整分配"
        parts.any { it.amountMinor <= 0 } -> "请点选消费填写分配金额"
        parts.any { byId[it.expenseId] == null } -> "消费不可用，请重新选择"
        else -> null
    }
    fun title(option: ReceiptExpenseOption) = expensePrimaryTitle(option.transaction.merchant, option.categoryName)
    val showRows = managing || parts.size > 1
    // A local function reference can compare equal after the linked expense changes.
    // Read the latest confirmed selection on open, leaving edits local until confirmation.
    val confirmedIds by rememberUpdatedState(parts.map { it.expenseId }.ifEmpty { listOfNotNull(targetId) })
    val pick: () -> Unit = {
        focus.clearFocus()
        keyboard?.hide()
        selection = confirmedIds
        query = ""
        picking = true
    }
    val summary = if (showRows) listOfNotNull(
        "实收 ${received?.let(Money::formatDisplay) ?: "待填写"}",
        if (income > 0) "已归类 ${Money.formatDisplay(income)}" else null,
        "已分配 ${total?.let(Money::formatDisplay) ?: "超出范围"}",
        left?.takeIf { it >= 0 }?.let { "剩余 ${Money.formatDisplay(it)}" },
    ).joinToString(" · ") else entrySummary
    if (managing) {
        BasicComponent(title = "分配到消费（${parts.size} 笔）", summary = summary,
            insideMargin = CountUiDefaults.RowPadding)
    } else {
        BasicComponent(
            title = "关联原消费",
            summary = summary,
            modifier = Modifier.testTag("关联原消费"),
            enabled = !busy,
            insideMargin = CountUiDefaults.RowPadding,
            endActions = {
                if (showRows) Text("已选 ${parts.size} 笔", color = MiuixTheme.colorScheme.primary)
                FormChoiceChevron()
            },
            onClick = pick,
        )
    }
    fun chooseAaEnd(ids: Set<Long>, end: Boolean) {
        onAaEndChoice(ids, end)
        onChange(parts.map { if (it.expenseId in ids) it.copy(endSettlement = end) else it })
    }
    if (showRows) {
        invalid?.let { Text(it, color = MiuixTheme.colorScheme.error, modifier = Modifier.padding(CountUiDefaults.RowPadding)) }
        if (parts.size > 1 && type in setOf("AA_RECEIPT", "REIMBURSEMENT")) {
            Row(Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.CardInset),
                horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                fun fill(share: Boolean) {
                    onChange(parts.map { part ->
                        val option = byId[part.expenseId] ?: return@map part
                        val prior = original[part.expenseId] ?: 0L
                        if (share && option.aaParticipants == null) return@map part
                        val amount = if (share) option.suggested(type, prior) else option.remaining(type, prior)
                        if (amount > 0 && amount != part.amountMinor) part.copy(amountMinor = amount,
                            endSettlement = if (type == "AA_RECEIPT") {
                                aaEndChoices[part.expenseId] ?: option.suggestEnd(type, amount, prior)
                            } else part.endSettlement) else part
                    })
                }
                if (type == "AA_RECEIPT") TextButton(text = "每笔一人份", enabled = !busy,
                    modifier = Modifier.weight(1f), onClick = { fill(true) })
                TextButton(text = "全部剩余", enabled = !busy,
                    modifier = Modifier.weight(1f), onClick = { fill(false) })
            }
        }
        val openAa = if (type == "AA_RECEIPT") parts.filter { byId[it.expenseId]?.aaStatus == "OPEN" } else emptyList()
        if (openAa.isNotEmpty()) {
            val closing = openAa.count { it.endSettlement }
            val all = closing == openAa.size
            BasicComponent(title = "保存时结束 AA（$closing/${openAa.size}）",
                summary = "收齐默认勾选，可逐笔调整",
                insideMargin = CountUiDefaults.RowPadding,
                endActions = {
                    if (openAa.size > 1) TextButton(text = if (all) "全部取消" else "全部结束", enabled = !busy,
                        onClick = {
                            chooseAaEnd(openAa.map { it.expenseId }.toSet(), !all)
                        })
                })
        }
        parts.forEach { part ->
            val option = byId[part.expenseId]
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
            BasicComponent(
                title = option?.let(::title) ?: "消费不可用",
                summary = listOfNotNull(option?.let { expenseOptionSecondaryLine(it, type) },
                    option?.progress(type, part.amountMinor.takeIf { it > 0 }, original[part.expenseId] ?: 0L, compact = true),
                    if (type == "REIMBURSEMENT" && part.endSettlement) "同时结束报销" else null).joinToString("\n"),
                modifier = Modifier.testTag("分配明细-${part.expenseId}"),
                insideMargin = CountUiDefaults.RowPadding,
                enabled = !busy,
                endActions = {
                    Text(if (part.amountMinor > 0) Money.formatDisplay(part.amountMinor) else "待填写",
                        color = MiuixTheme.colorScheme.primary)
                    if (type == "AA_RECEIPT" && option?.aaStatus == "OPEN") {
                        Switch(checked = part.endSettlement, enabled = !busy,
                            modifier = Modifier.padding(start = 8.dp).testTag("结束AA-${part.expenseId}")
                                .semantics { contentDescription = "结束 AA · ${title(option)}" },
                            onCheckedChange = { checked ->
                                chooseAaEnd(setOf(part.expenseId), checked)
                            })
                    } else FormChoiceChevron()
                },
                onClick = {
                    focus.clearFocus()
                    editing = part.expenseId
                    people = 2
                    editVisible = true
                    input = part.amountMinor.takeIf { it > 0 }?.let(Money::format).orEmpty()
                    endChoice = null
                },
            )
        }
    }
    if (managing) BasicComponent(
        title = "添加或移除消费",
        enabled = !busy && (selectable.isNotEmpty() || parts.isNotEmpty()),
        insideMargin = CountUiDefaults.RowPadding,
        endActions = { FormChoiceChevron() },
        onClick = pick,
    )
    if (onCommit != null) Box(Modifier.padding(CountUiDefaults.CardPadding)) {
        TextButton(text = "保存全部分配", modifier = Modifier.fillMaxWidth(), enabled = !busy && invalid == null &&
            left != null && current != baseline.associateBy { it.expenseId },
            colors = ButtonDefaults.textButtonColorsPrimary(), onClick = onCommit)
    }

    CountGlassBottomSheet(show = picking, title = if (managing) "选择消费" else "关联原消费",
        onDismissRequest = { picking = false }) {
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            Box(Modifier.weight(1f, fill = false)) {
                LinkedExpensePickerList(options = selectable, receiptType = type, selectedId = selection.firstOrNull(),
                    selectedIds = selection.toSet(), hidden = false, query = query, onQueryChange = { query = it },
                    allowNone = !managing, loading = loading,
                    onSelect = { id -> selection = selection.toggleExpense(id) }, listMaxHeight = 300.dp)
            }
            val unavailable = !loading && selection.any { it !in selectableIds }
            if (unavailable) Row(
                Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.CardInset),
                horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("有消费已不可用，移除后可继续选择",
                    modifier = Modifier.weight(1f), color = MiuixTheme.colorScheme.error)
                TextButton(text = "移除不可用", onClick = { selection = selection.filter { it in selectableIds } })
            }
            Row(Modifier.padding(horizontal = CountUiDefaults.CardInset),
                horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                TextButton(text = "取消", modifier = Modifier.weight(1f), onClick = { picking = false })
                TextButton(text = "确定（${selection.size}）", modifier = Modifier.weight(1f),
                    enabled = !busy && !loading && !unavailable,
                    colors = ButtonDefaults.textButtonColorsPrimary(), onClick = {
                        val next = resolveReceiptSelection(selection, type, byId, current, seed, original, managing)
                            ?: return@TextButton
                        if (next.targetId != null) onSingle(next.targetId)
                        else if (targetId != null || parts != next.parts) onChange(next.parts)
                        picking = false
                    })
            }
        }
    }

    val part = current[editing]
    if (part != null) {
        val id = part.expenseId
        val option = byId[id]
        val prior = original[id] ?: 0L
        val others = parts.filterNot { it.expenseId == id }
        val rest = capacity?.let { available ->
            runCatching { others.fold(available) { value, other -> Money.subtract(value, other.amountMinor) } }.getOrNull()
        }
        fun parseInput() = runCatching { Money.parse(input) }.getOrNull()
        fun shouldEnd(parsed: Long?) = endChoice ?: aaEndChoices[id] ?: if (type == "AA_RECEIPT" && parsed != part.amountMinor)
            option?.suggestEnd(type, parsed ?: 0L, prior) == true else part.endSettlement
        val maxReimbursement = if (type == "REIMBURSEMENT" && option != null) Money.add(option.availableMinor, prior) else null
        fun validate(parsed: Long?) = when {
            parsed == null || parsed <= 0 -> "请填写正数金额"
            maxReimbursement != null && parsed > maxReimbursement -> "可报销金额不足"
            else -> null
        }
        val parsed = parseInput()
        val end = shouldEnd(parsed)
        val problem = validate(parsed)
        CountGlassBottomSheet(show = editVisible, title = option?.let(::title) ?: "消费不可用",
            onDismissRequest = { editVisible = false }, onDismissFinished = { if (!editVisible) editing = null }) {
            Column(Modifier.padding(horizontal = CountUiDefaults.CardInset),
                verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                    FormText(inputField, "本次分配", KeyboardType.Decimal)
                    if (problem != null && input.isNotBlank()) Text(problem, color = MiuixTheme.colorScheme.error)
                    if (option != null) {
                        if (type == "AA_RECEIPT" && option.aaParticipants != null) {
                            val share = option.suggested(type, prior)
                            BasicComponent(title = "一人份", summary = "${option.aaParticipants} 人平摊 · 本次可分 ${Money.formatDisplay(share)}",
                                enabled = share > 0, onClick = { input = Money.format(share) })
                        }
                        if (type == "AA_RECEIPT" && option.aaParticipants == null) {
                            NumberPicker(value = people, onValueChange = { people = it }, range = 2..100,
                                label = { "${it}人" }, modifier = Modifier.fillMaxWidth())
                            val share = runCatching { AaSplit(option.transaction.settlementMinor, people).shareMinor }.getOrNull()
                            BasicComponent(title = "按 ${people} 人平摊取一人份",
                                summary = share?.let(Money::formatDisplay) ?: "每人不足 0.01",
                                enabled = share != null, onClick = { input = Money.format(requireNotNull(share)) })
                        }
                        val all = option.remaining(type, prior)
                        if (type != "AA_RECEIPT" || option.aaRemaining != null) BasicComponent(title = "全部剩余", summary = Money.formatDisplay(all), enabled = all > 0,
                            onClick = { input = Money.format(all) })
                        BasicComponent(title = "填入到账余款", summary = rest?.let(Money::formatDisplay) ?: "请先填写实收金额",
                            enabled = rest != null && rest > 0, onClick = { input = Money.format(requireNotNull(rest)) })
                        if (option.settlementStatus(type) == "OPEN" && (!managing || type == "AA_RECEIPT")) {
                            BasicComponent(title = if (type == "AA_RECEIPT") "结束 AA" else "结束报销",
                                summary = option.progress(type, parsed?.takeIf { it > 0 }, prior),
                                endActions = { Switch(checked = end, onCheckedChange = { endChoice = it }) },
                                onClick = { endChoice = !end })
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                    TextButton(text = "移除", modifier = Modifier.weight(1f),
                        onClick = { onChange(others); editVisible = false })
                    TextButton(text = "确定", modifier = Modifier.weight(1f),
                        enabled = option != null && problem == null && !busy, colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = {
                            val amount = parseInput() ?: return@TextButton
                            if (validate(amount) != null) return@TextButton
                            if (type == "AA_RECEIPT") endChoice?.let { onAaEndChoice(setOf(id), it) }
                            val updated = part.copy(amountMinor = amount, endSettlement = shouldEnd(amount))
                            onChange(parts.map { if (it.expenseId == id) updated else it })
                            editVisible = false
                        })
                }
            }
        }
    }
}
