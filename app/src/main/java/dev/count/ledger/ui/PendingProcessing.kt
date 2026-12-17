package dev.count.ledger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.count.ledger.data.BusinessTransaction
import dev.count.ledger.data.ReceiptExpenseOption
import dev.count.ledger.data.ReceiptPart
import androidx.compose.ui.Alignment
import top.yukonga.miuix.kmp.basic.TextButton
import dev.count.ledger.data.TransactionDetail
import dev.count.ledger.core.Money
import java.time.format.DateTimeFormatter
import androidx.compose.ui.graphics.vector.ImageVector
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Tasks
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.icon.symbol.Undo
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val pendingDate = DateTimeFormatter.ofPattern("MM-dd HH:mm")

@Composable
internal fun PendingCard(
    expenses: Int,
    receipts: Int,
    drafts: Int = 0,
    singleReceiptId: Long? = null,
    onExpenses: () -> Unit,
    onReceipts: () -> Unit,
    onDrafts: () -> Unit = {},
) {
    if (expenses == 0 && receipts == 0 && drafts == 0) return
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
        SmallTitle(
            text = "待处理",
            insideMargin = PaddingValues(
                start = CountUiDefaults.CardInset,
                end = CountUiDefaults.CardInset,
                top = 12.dp,
                bottom = 4.dp,
            ),
        )
        if (drafts > 0) {
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "待确认草稿",
                summary = "${drafts} 笔",
                startAction = { PendingRowBadge(MiuixIcons.Symbol.Tasks.toImageVector()) },
                modifier = Modifier
                    .navTransitionSource(
                        route = CountRoute.AutomationDrafts,
                        containerColor = MiuixTheme.colorScheme.surfaceContainer,
                        sourceKey = "home-pending-drafts",
                    )
                    .testTag("首页待确认草稿"),
                onClick = onDrafts,
                endActions = { FormChoiceChevron() },
            )
        }
        if (drafts > 0 && (expenses > 0 || receipts > 0)) {
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
        }
        if (expenses > 0) BasicComponent(
            insideMargin = CountUiDefaults.RowPadding,
            title = "待回款",
            summary = "${expenses} 笔",
            startAction = { PendingRowBadge(MiuixIcons.Symbol.Undo.toImageVector()) },
            modifier = Modifier.navTransitionSource(
                route = CountRoute.PendingExpenses,
                containerColor = MiuixTheme.colorScheme.surfaceContainer,
                sourceKey = "home-pending-expenses",
            ),
            onClick = onExpenses,
            endActions = { FormChoiceChevron() },
        )
        if (expenses > 0 && receipts > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
        if (receipts > 0) {
            val receiptRoute = if (receipts == 1 && singleReceiptId != null) {
                CountRoute.TransactionDetail(singleReceiptId)
            } else {
                CountRoute.PendingReceipts
            }
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "待分配",
                summary = "${receipts} 笔",
                startAction = { PendingRowBadge(MiuixIcons.Symbol.Tune.toImageVector()) },
                modifier = Modifier.navTransitionSource(
                    route = receiptRoute,
                    containerColor = MiuixTheme.colorScheme.surfaceContainer,
                    sourceKey = "home-pending-receipts",
                ),
                onClick = onReceipts,
                endActions = { FormChoiceChevron() },
            )
        }
    }
}

@Composable
private fun PendingRowBadge(icon: ImageVector) {
    Surface(
        color = MiuixTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(12.dp),
    ) {
        Box(
            modifier = Modifier.size(CountUiDefaults.AccountBadgeSize),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.size(CountUiDefaults.AccountGlyphSize),
            )
        }
    }
}

@Composable
internal fun PendingExpensesPage(expenses: List<ReceiptExpenseOption>, state: FoundationState,
                                 onExpense: (Long) -> Unit, onReceive: (Long, String) -> Unit,
                                 loadOptions: suspend (String) -> List<ReceiptExpenseOption>,
                                 onBatch: (String, List<ReceiptPart>) -> Unit, busy: Boolean,
                                 onClose: (String, List<ReceiptExpenseOption>, () -> Unit) -> Unit) {
    var selecting by rememberSaveable { mutableStateOf<String?>(null) }
    PendingBatchSheet(selecting, loadOptions, onDismiss = { selecting = null }, onBatch = onBatch, busy = busy, onClose = onClose)
    LazyColumn(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(),
        contentPadding = secondaryContentPadding(), verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
        if (expenses.isEmpty()) item {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "暂无待回款")
            }
        }
        for ((type, label) in listOf("REIMBURSEMENT" to "待报销", "AA_RECEIPT" to "待 AA")) {
            val rows = expenses.filter { it.settlementStatus(type) == "OPEN" }
            if (rows.isEmpty()) continue
            item(key = type) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    SmallTitle(text = label, modifier = Modifier.weight(1f))
                    TextButton(text = if (type == "AA_RECEIPT") "多选算账 / 回款" else "多选报销",
                        onClick = { selecting = type })
                }
            }
            items(rows, key = { "$type-${it.transaction.id}" }) { row ->
                val tx = row.transaction
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    BasicComponent(insideMargin = CountUiDefaults.RowPadding,
                        title = tx.merchant ?: row.categoryName ?: "支出",
                        summary = listOf(localTime(tx).format(pendingDate), billAmount(tx, state)).joinToString(" · ") +
                            "\n" + row.progress(type).orEmpty(),
                        onClick = { onExpense(tx.id) }, endActions = { FormChoiceChevron() })
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "登记回款",
                        modifier = Modifier.testTag("登记回款-$type-${tx.id}"),
                        onClick = { onReceive(tx.id, type) }, endActions = { FormChoiceChevron() })
                }
            }
        }
    }
}

@Composable
internal fun PendingReceiptsPage(receipts: List<BusinessTransaction>, state: FoundationState, open: (Long) -> Unit) {
    LazyColumn(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(),
        contentPadding = secondaryContentPadding(), verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
        if (receipts.isEmpty()) item {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "暂无待分配")
            }
        }
        items(receipts, key = { it.id }) { receipt ->
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = typeName(receipt.type),
                    summary = listOf(localTime(receipt).format(pendingDate), receipt.note, billAmount(receipt, state))
                        .filterNotNull().joinToString(" · "),
                    onClick = { open(receipt.id) }, endActions = { FormChoiceChevron() })
            }
        }
    }
}

private fun billAmount(tx: BusinessTransaction, @Suppress("UNUSED_PARAMETER") state: FoundationState): String {
    return Money.formatDisplay(tx.settlementMinor)
}

@Composable
internal fun ReceiptIncomePage(detail: TransactionDetail, state: FoundationState, busy: Boolean,
                              save: (Long?, Long?) -> Unit) {
    val tx = detail.transaction
    val income = detail.receiptIncome
    val available = detail.incomeAvailableMinor ?: 0L
    val initialAmount = income?.amountMinor ?: available
    var category by rememberSaveable(tx.id, tx.version) { mutableStateOf(income?.categoryId?.toString() ?: "none") }
    var amount by rememberSaveable(tx.id, tx.version) {
        mutableStateOf(Money.format(initialAmount))
    }
    var error by remember(tx.id) { mutableStateOf<String?>(null) }
    var confirmRemove by remember(tx.id) { mutableStateOf(false) }
    val categories = remember(state.categories) { filterSelectableCategories(state.categories, "INCOME") }
    Column(Modifier.fillMaxSize().imePadding().scrollEndHaptic().overScrollVertical()
        .verticalScroll(rememberScrollState()).navigationBarsPadding()
        .padding(start = CountUiDefaults.PagePadding, end = CountUiDefaults.PagePadding, top = countTopPadding() + 16.dp),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
        Text("可归类 ${Money.formatDisplay(available)}",
            style = MiuixTheme.textStyles.body2)
        CategoryPickerField(
            label = "收入分类",
            selectedId = category.toLongOrNull(),
            categories = categories,
            allCategories = state.categories,
            allowUncategorized = false,
            compact = true,
        ) { category = it?.toString() ?: "none" }
        FormText(amount, { amount = it }, "归类金额", KeyboardType.Decimal)
        error?.let { Text(it, color = MiuixTheme.colorScheme.error) }
        Button(onClick = {
            try {
                val id = requireNotNull(category.toLongOrNull()) { "请选择收入分类" }
                val minor = Money.parse(amount)
                require(minor in 1..available) { "归类金额须大于零且不超过可用余额" }
                save(id, minor)
            } catch (failure: IllegalArgumentException) { error = failure.message ?: "请检查金额" }
        }, enabled = !busy && categories.isNotEmpty(), modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColorsPrimary()) { Text("保存") }
        if (income != null) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "撤销收入归类",
                    onClick = { confirmRemove = true }, enabled = !busy)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    CountGlassDialog(show = confirmRemove, title = "撤销收入归类",
        summary = "归类金额将回到这笔到账的待分配余额。", onDismissRequest = { confirmRemove = false }) {
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            CountDialogButton(text = "取消", onClick = { confirmRemove = false }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(20.dp))
            CountDialogButton(text = "确认撤销", enabled = !busy, role = GlassDialogButtonRole.Destructive,
                modifier = Modifier.weight(1f), onClick = { confirmRemove = false; save(null, null) })
        }
    }
}
