package dev.count.ledger.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.count.ledger.core.Money
import dev.count.ledger.data.BusinessTransaction
import dev.count.ledger.data.ReceiptExpenseOption
import dev.count.ledger.data.ReceiptLink
import dev.count.ledger.data.ReceiptPart
import dev.count.ledger.data.TransactionDetail
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AllocationManagerPage(
    receipt: TransactionDetail,
    expenseOptions: List<ReceiptExpenseOption>,
    state: FoundationState,
    busy: Boolean,
    openExpense: (Long) -> Unit,
    onUpsert: (BusinessTransaction?, BusinessTransaction, Long) -> Unit,
    onRemove: (BusinessTransaction) -> Unit,
    onRetry: () -> Unit,
    onAbandon: (ReceiptLink) -> Unit,
    onReassign: (ReceiptLink, BusinessTransaction, Long) -> Unit,
    onBatch: (List<ReceiptPart>, List<ReceiptPart>, () -> Unit) -> Unit,
    selectableOptions: List<ReceiptExpenseOption> = expenseOptions,
) {
    val transaction = receipt.transaction
    val expenses = remember(expenseOptions) { expenseOptions.map { it.transaction } }
    val optionById = remember(expenseOptions) { expenseOptions.associateBy { it.transaction.id } }
    fun amount(value: Long) = Money.formatDisplay(value)
    fun expenseLabel(id: Long): String {
        optionById[id]?.let { option ->
            val title = expensePrimaryTitle(option.transaction.merchant, option.categoryName)
            val time = formatShortLedgerTime(
                option.transaction.occurredAt,
                option.transaction.utcOffsetMin,
                option.transaction.timePrecision,
            )
            return "$title（$time）"
        }
        receipt.links.firstOrNull { it.expenseId == id }?.let { return it.expenseInlineLabel() }
        return "原消费"
    }

    val links = receipt.links.filter { it.linkState == "ACTIVE" && !it.expenseDeleted && !it.receiptDeleted }
    val baseline = links.map { ReceiptPart(it.expenseId, it.amountMinor, it.expenseVersion) }
    var batch by rememberSaveable(transaction.id, transaction.version) { mutableStateOf<List<ReceiptPart>?>(null) }
    var aaEndChoices by rememberSaveable(transaction.id, transaction.version) {
        mutableStateOf<Map<Long, Boolean>>(emptyMap())
    }
    val candidates = receipt.links.filter { it.linkState in setOf("CONFLICT", "SUSPENDED") }
    var sheet by remember(transaction.id) { mutableStateOf(false) }
    var fromId by remember(transaction.id) { mutableStateOf<Long?>(null) }
    var selectedId by remember(transaction.id) { mutableStateOf<Long?>(null) }
    var searchQuery by rememberSaveable(transaction.id) { mutableStateOf("") }
    val inputField = remember(transaction.id) { TextFieldState() }
    var input by inputField
    var error by remember(transaction.id) { mutableStateOf<String?>(null) }
    var removeId by remember(transaction.id) { mutableStateOf<Long?>(null) }
    var move by remember(transaction.id) { mutableStateOf<Triple<BusinessTransaction, BusinessTransaction, Long>?>(null) }
    var candidateId by remember(transaction.id) { mutableStateOf<Long?>(null) }
    var abandonId by remember(transaction.id) { mutableStateOf<Long?>(null) }
    var retry by remember(transaction.id) { mutableStateOf(false) }

    fun edit(id: Long?) {
        candidateId = null
        fromId = id
        selectedId = id
        searchQuery = ""
        input = links.firstOrNull { it.expenseId == id }?.let { Money.format(it.amountMinor) }.orEmpty()
        error = null
        sheet = true
    }

    fun editCandidate(link: ReceiptLink) {
        candidateId = link.expenseId
        fromId = link.expenseId
        selectedId = link.expenseId
        searchQuery = ""
        input = Money.format(link.amountMinor)
        error = null
        sheet = true
    }

    LazyColumn(
        Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = LocalCountOverscroll.current).testTag("分配列表"), state = rememberPageListState(), overscrollEffect = null,
        contentPadding = secondaryContentPadding(),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing),
    ) {
        val pending = batch
        if (pending != null) {
            item {
                Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    ReceiptPartsEditor(transaction.type, transaction.settlementMinor,
                        expenseOptions.filterNot { option -> candidates.any { it.expenseId == option.transaction.id } },
                        pending, busy, { next ->
                            aaEndChoices = aaEndChoices.retainAaEndChoices(next)
                            batch = next
                        }, baseline, receipt.receiptIncome?.amountMinor ?: 0L,
                        managing = true,
                        onCommit = {
                            onBatch(baseline, pending) {
                                batch = null
                                aaEndChoices = emptyMap()
                            }
                        },
                        aaEndChoices = aaEndChoices,
                        onAaEndChoice = { ids, end -> aaEndChoices = aaEndChoices + ids.associateWith { end } })
                    TextButton(text = "取消编辑", enabled = !busy, onClick = {
                        batch = null
                        aaEndChoices = emptyMap()
                    },
                        modifier = Modifier.fillMaxWidth().padding(CountUiDefaults.RowPadding))
                }
            }
            return@LazyColumn
        }
        item {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                DetailRow("实收金额", amount(transaction.settlementMinor))
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                DetailRow("已分配总额", amount(receipt.allocatedMinor))
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                DetailRow("剩余可分配", receipt.unallocatedMinor?.let(::amount) ?: "余额未知")
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(title = "批量分配", insideMargin = CountUiDefaults.RowPadding,
                    enabled = !busy, endActions = { FormChoiceChevron() }, onClick = {
                        aaEndChoices = emptyMap()
                        batch = baseline
                    })
            }
        }
        if (candidates.isNotEmpty()) item {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "恢复关联候选",
                    summary = "候选尚未生效，不占用额度；整组容量不足时不会按顺序激活。",
                )
                candidates.forEach { link ->
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    val candidateTitle = "${link.expenseDisplayTitle()} · ${candidateStateLabel(link.linkState)}"
                    val candidateSummary = listOfNotNull(
                        link.expenseShortTime(),
                        "候选金额 ${amount(link.amountMinor)}",
                        if (link.expenseDeleted) "消费仍在回收站" else "暂未冲减",
                    ).joinToString(" · ")
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = candidateTitle,
                        summary = candidateSummary,
                        modifier = Modifier.testTag("分配候选-${link.expenseId}"),
                        onClick = if (link.expenseDeleted) null else ({ openExpense(link.expenseId) }),
                        endActions = {
                            CountGlassMenu(
                                enabled = !busy,
                                entry = DropdownEntry(
                                    items = listOfNotNull(
                                        DropdownItem(text = "主动重试", onClick = { retry = true }),
                                        if (link.linkState == "CONFLICT") DropdownItem(text = "重新分配", onClick = { editCandidate(link) }) else null,
                                        DropdownItem(text = "放弃候选", onClick = { abandonId = link.expenseId }),
                                    ),
                                ),
                            ) {
                                Icon(MiuixIcons.Symbol.More.toImageVector(), contentDescription = "候选操作", modifier = Modifier.size(20.dp))
                            }
                        },
                    )
                }
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                if (links.isEmpty()) BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "暂无有效分配",
                    summary = "到账仍保留在收款账户",
                )
                links.forEachIndexed { index, link ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    val summaryParts = listOfNotNull(
                        link.expenseShortTime(),
                        "分配 ${amount(link.amountMinor)}",
                    ).joinToString(" · ")
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = link.expenseDisplayTitle(),
                        summary = summaryParts,
                        modifier = Modifier.testTag("有效分配-${link.expenseId}"),
                        onClick = { openExpense(link.expenseId) },
                        endActions = {
                            CountGlassMenu(
                                enabled = !busy,
                                entry = DropdownEntry(
                                    items = listOf(
                                        DropdownItem(text = "修改或转移", onClick = { edit(link.expenseId) }),
                                        DropdownItem(text = "解除分配", onClick = { removeId = link.expenseId }),
                                    ),
                                ),
                            ) {
                                Icon(MiuixIcons.Symbol.More.toImageVector(), contentDescription = "分配操作", modifier = Modifier.size(20.dp))
                            }
                        },
                    )
                }
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "新增分配",
                    summary = "选择消费并填写本次分配金额",
                    onClick = { edit(null) },
                )
            }
        }
    }

    val sheetOptions = remember(selectableOptions, fromId, optionById) {
        if (fromId != null && selectableOptions.none { it.transaction.id == fromId }) {
            listOfNotNull(optionById[fromId]) + selectableOptions
        } else selectableOptions
    }

    CountGlassBottomSheet(
        show = sheet,
        title = if (candidateId != null) "重新分配候选" else if (fromId == null) "新增分配" else "修改或转移分配",
        onDismissRequest = { sheet = false },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "选择目标消费",
                modifier = Modifier.padding(horizontal = CountUiDefaults.CardInset),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            LinkedExpensePickerList(
                options = sheetOptions,
                receiptType = transaction.type,
                selectedId = selectedId,
                hidden = false,
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                onSelect = { selectedId = it },
                allowNone = false,
                listMaxHeight = 280.dp,
            )
            Box(Modifier.padding(horizontal = CountUiDefaults.CardInset)) {
                FormText(inputField, "分配金额", KeyboardType.Decimal)
            }
            error?.let {
                Text(
                    it,
                    modifier = Modifier.padding(horizontal = CountUiDefaults.CardInset),
                    color = MiuixTheme.colorScheme.error,
                )
            }
            Box(Modifier.padding(horizontal = CountUiDefaults.CardInset)) {
                TextButton(
                    text = if (candidateId != null) "保存重新分配" else "保存分配",
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        try {
                            val target = requireNotNull(sheetOptions.firstOrNull { it.transaction.id == selectedId }) {
                                "请选择目标消费"
                            }.transaction
                            val value = Money.parse(input)
                            require(value > 0) { "分配金额必须大于零" }
                            val from = expenses.firstOrNull { it.id == fromId }
                            val candidate = if (candidateId != null) requireNotNull(candidates.firstOrNull { it.expenseId == candidateId }) {
                                "候选已变化，请重新打开"
                            } else null
                            sheet = false
                            if (candidate != null) onReassign(candidate, target, value)
                            else if (from != null && from.id != target.id) move = Triple(from, target, value)
                            else onUpsert(from, target, value)
                        } catch (failure: Exception) {
                            error = failure.message ?: "请检查分配金额"
                        }
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    val removing = expenses.firstOrNull { it.id == removeId }
    CountGlassDialog(
        show = removing != null,
        title = "解除分配",
        summary = "只解除这笔消费的归属；真实到账及其他消费的分配保持不变，账户余额不会再次变化。",
        onDismissRequest = { removeId = null },
    ) {
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            CountDialogButton(text = "取消", onClick = { removeId = null }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(20.dp))
            CountDialogButton(
                text = "确认解除",
                enabled = !busy,
                role = GlassDialogButtonRole.Primary,
                modifier = Modifier.weight(1f),
                onClick = { removing?.let(onRemove); removeId = null },
            )
        }
    }

    CountGlassDialog(
        show = move != null,
        title = "转移分配",
        summary = move?.let {
            "将「${expenseLabel(it.first.id)}」的分配转至「${expenseLabel(it.second.id)}」，原归属会解除；真实到账流水不变。"
        }.orEmpty(),
        onDismissRequest = { move = null },
    ) {
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            CountDialogButton(text = "取消", onClick = { move = null }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(20.dp))
            CountDialogButton(
                text = "确认转移",
                enabled = !busy,
                role = GlassDialogButtonRole.Primary,
                modifier = Modifier.weight(1f),
                onClick = { move?.let { onUpsert(it.first, it.second, it.third) }; move = null },
            )
        }
    }

    val abandoning = candidates.firstOrNull { it.expenseId == abandonId }
    CountGlassDialog(
        show = abandoning != null,
        title = "放弃候选",
        summary = abandoning?.let {
            "只移除「${it.expenseInlineLabel()}」的这条候选记录；真实到账、消费和资金流水保留。之后需主动重试其他候选。"
        }.orEmpty(),
        onDismissRequest = { abandonId = null },
    ) {
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            CountDialogButton(text = "取消", onClick = { abandonId = null }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(20.dp))
            CountDialogButton(
                text = "确认放弃",
                enabled = !busy,
                role = GlassDialogButtonRole.Primary,
                modifier = Modifier.weight(1f),
                onClick = { abandoning?.let(onAbandon); abandonId = null },
            )
        }
    }

    CountGlassDialog(
        show = retry,
        title = "主动重试",
        summary = "重新核验此到账的全部候选，包括仍在回收站的消费；容量不足时不会部分激活。",
        onDismissRequest = { retry = false },
    ) {
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            CountDialogButton(text = "取消", onClick = { retry = false }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(20.dp))
            CountDialogButton(
                text = "确认重试",
                enabled = !busy,
                role = GlassDialogButtonRole.Primary,
                modifier = Modifier.weight(1f),
                onClick = { onRetry(); retry = false },
            )
        }
    }
}
