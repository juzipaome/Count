package dev.count.ledger.ui

import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.count.ledger.data.BusinessTransaction
import dev.count.ledger.data.MemoryRuleMatcher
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
    pendingExpensesNetMinor: Long? = null,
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
                startAction = { PendingRowBadge(MiuixIcons.Symbol.Tasks.toImageVector()) },
                modifier = Modifier
                    .navTransitionSource(
                        route = CountRoute.AutomationDrafts,
                        containerColor = MiuixTheme.colorScheme.surfaceContainer,
                        sourceKey = "home-pending-drafts",
                    )
                    .testTag("首页待确认草稿"),
                onClick = onDrafts,
                endActions = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${drafts} 笔",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        FormChoiceChevron()
                    }
                },
            )
        }
        if (drafts > 0 && (expenses > 0 || receipts > 0)) {
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
        }
        if (expenses > 0) BasicComponent(
            insideMargin = CountUiDefaults.RowPadding,
            title = "待回款",
            summary = pendingExpensesNetMinor?.let { "全部月份 · 待结算 ${Money.formatDisplay(it)}" },
            startAction = { PendingRowBadge(MiuixIcons.Symbol.Undo.toImageVector()) },
            modifier = Modifier.navTransitionSource(
                route = CountRoute.PendingExpenses,
                containerColor = MiuixTheme.colorScheme.surfaceContainer,
                sourceKey = "home-pending-expenses",
            ),
            onClick = onExpenses,
            endActions = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${expenses} 笔",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    FormChoiceChevron()
                }
            },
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
                startAction = { PendingRowBadge(MiuixIcons.Symbol.Tune.toImageVector()) },
                modifier = Modifier.navTransitionSource(
                    route = receiptRoute,
                    containerColor = MiuixTheme.colorScheme.surfaceContainer,
                    sourceKey = "home-pending-receipts",
                ),
                onClick = onReceipts,
                endActions = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${receipts} 笔",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        FormChoiceChevron()
                    }
                },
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
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun PendingExpensesPage(expenses: List<ReceiptExpenseOption>, state: FoundationState,
                                 onExpense: (Long) -> Unit, onReceive: (Long, String) -> Unit,
                                 loadOptions: suspend (String) -> List<ReceiptExpenseOption>,
                                 onBatch: (String, List<ReceiptPart>) -> Unit, busy: Boolean,
                                 onClose: (String, List<ReceiptExpenseOption>, () -> Unit) -> Unit) {
    var selecting by rememberSaveable { mutableStateOf<String?>(null) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    PendingBatchSheet(selecting, loadOptions, onDismiss = { selecting = null }, onBatch = onBatch, busy = busy, onClose = onClose)
    LazyColumn(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = LocalCountOverscroll.current), state = rememberPageListState(), overscrollEffect = null,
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionTitle(text = label, modifier = Modifier.weight(1f))
                    TextButton(
                        text = "多选",
                        onClick = { selecting = type },
                        enabled = !busy,
                        colors = ButtonDefaults.textButtonColors(color = Color.Transparent, textColor = MiuixTheme.colorScheme.primary),
                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        textStyle = MiuixTheme.textStyles.body2,
                        modifier = Modifier.testTag("多选-$type"),
                    )
                }
            }
            item(key = "group-$type") {
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    rows.forEachIndexed { index, row ->
                        if (index > 0) {
                            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        }
                        val tx = row.transaction
                        val aa = type == "AA_RECEIPT"
                        val received = if (aa) row.aaReceived else row.reimbursementReceived
                        val remaining = if (aa) row.aaRemaining else row.reimbursementRemaining
                        val expected = remaining?.let { runCatching { Money.add(received, it) }.getOrNull() }
                        val headlineLabel: String
                        val headlineAmount: String?
                        when {
                            expected == null -> {
                                headlineLabel = if (received == 0L) "待回款" else "已收回"
                                headlineAmount = if (received == 0L) null else Money.formatDisplay(received)
                            }
                            received > expected -> {
                                headlineLabel = "超出预计"
                                headlineAmount = Money.formatDisplay(Money.subtract(received, expected))
                            }
                            expected == 0L -> {
                                headlineLabel = "预计"
                                headlineAmount = "0.00"
                            }
                            received == expected -> {
                                headlineLabel = "已收齐"
                                headlineAmount = null
                            }
                            else -> {
                                headlineLabel = "预计还差"
                                headlineAmount = Money.formatDisplay(Money.subtract(expected, received))
                            }
                        }
                        val isDark = LocalCountDarkTheme.current
                        val readablePrimary = if (isDark) {
                            lerp(MiuixTheme.colorScheme.primary, Color.White, 0.42f)
                        } else {
                            lerp(MiuixTheme.colorScheme.primary, Color.Black, 0.22f)
                        }
                        val actionCapsuleBg = MiuixTheme.colorScheme.primary.copy(alpha = if (isDark) 0.20f else 0.12f)
                        val headlineAmountColor = when {
                            expected != null && received == expected -> readablePrimary
                            expected != null && received > expected -> MiuixTheme.colorScheme.error
                            else -> MiuixTheme.colorScheme.onSurface
                        }
                        val shares = if (aa) paidShares(tx.settlementMinor, row.aaParticipants, received, expected) else null
                        val detailLine = listOfNotNull(
                            localTime(tx).format(pendingDate),
                            "实付 ${Money.formatDisplay(tx.settlementMinor)}",
                        ).joinToString(" · ")
                        val progressLine = listOfNotNull(
                            shares,
                            if (expected == null) "未填预计金额"
                            else if (received > 0L || shares == null) "已收回 ${Money.formatDisplay(received)}"
                            else null,
                            if (aa && expected != null && expected > 0L && received >= expected) "AA 未结束" else null,
                        ).joinToString(" · ")
                        AdaptiveValueRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { onExpense(tx.id) },
                                    onLongClick = {
                                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                        selecting = type
                                    },
                                )
                                .padding(horizontal = CountUiDefaults.CardInset, vertical = 12.dp),
                            align = Alignment.Top,
                            label = {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = tx.merchant ?: row.categoryName ?: "支出",
                                        style = MiuixTheme.textStyles.headline1,
                                        color = MiuixTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = detailLine,
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                    if (progressLine.isNotEmpty()) {
                                        Text(
                                            text = progressLine,
                                            style = MiuixTheme.textStyles.footnote1,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        )
                                    }
                                }
                            },
                            value = {
                                Column(
                                    horizontalAlignment = Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.Bottom,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        if (headlineAmount != null) {
                                            Text(
                                                text = headlineLabel,
                                                style = MiuixTheme.textStyles.footnote1,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                                modifier = Modifier.padding(bottom = 1.dp),
                                            )
                                            Text(
                                                text = headlineAmount,
                                                style = MiuixTheme.textStyles.body1,
                                                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                                color = headlineAmountColor,
                                                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                            )
                                        } else {
                                            Text(
                                                text = headlineLabel,
                                                style = MiuixTheme.textStyles.body1,
                                                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                                color = headlineAmountColor,
                                                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                            )
                                        }
                                    }
                                    TextButton(
                                        text = "登记回款",
                                        enabled = !busy,
                                        onClick = { onReceive(tx.id, type) },
                                        cornerRadius = 16.dp,
                                        minHeight = 32.dp,
                                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                                        textStyle = MiuixTheme.textStyles.body2,
                                        colors = ButtonDefaults.textButtonColors(color = actionCapsuleBg, textColor = readablePrimary),
                                        modifier = Modifier.testTag("登记回款-$type-${tx.id}"),
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PendingReceiptsPage(receipts: List<BusinessTransaction>, state: FoundationState, open: (Long) -> Unit) {
    LazyColumn(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = LocalCountOverscroll.current), state = rememberPageListState(), overscrollEffect = null,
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
                              save: (Long?, Long?, () -> Unit) -> Unit) {
    val tx = detail.transaction
    val income = detail.receiptIncome
    val available = detail.incomeAvailableMinor ?: 0L
    val initialAmount = income?.amountMinor ?: available
    var category by rememberSaveable(tx.id, tx.version) { mutableStateOf(income?.categoryId?.toString() ?: "none") }
    val amountField = rememberDraftText(tx.id, tx.version) { Money.format(initialAmount) }
    val amount by amountField
    var error by remember(tx.id) { mutableStateOf<String?>(null) }
    var confirmRemove by remember(tx.id) { mutableStateOf(false) }
    var saved by remember(tx.id, tx.version) { mutableStateOf(false) }
    val categories = remember(state.categories) { filterSelectableCategories(state.categories, "INCOME") }
    Column(Modifier.fillMaxSize().imePadding().scrollEndHaptic().overScrollVertical(onOffsetChanged = LocalCountOverscroll.current)
        .verticalScroll(rememberScrollState().trackPageScroll(), overscrollEffect = null).navigationBarsPadding()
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
        FormText(amountField, "归类金额", KeyboardType.Decimal)
        error?.let { Text(it, color = MiuixTheme.colorScheme.error) }
        Button(onClick = {
            if (saved) return@Button
            try {
                val id = requireNotNull(category.toLongOrNull()) { "请选择收入分类" }
                require(id in MemoryRuleMatcher.buildSelectableCategoryIds(state.categories, "INCOME")) {
                    "该分类下有二级分类，请选择具体的二级分类"
                }
                val minor = Money.parse(amount)
                require(minor in 1..available) { "归类金额须大于零且不超过可用余额" }
                save(id, minor) { saved = true }
            } catch (failure: IllegalArgumentException) { error = failure.message ?: "请检查金额" }
        }, enabled = !busy && !saved && categories.isNotEmpty(), modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColorsPrimary()) { Text("保存") }
        if (income != null) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "撤销收入归类",
                    onClick = { if (!saved) confirmRemove = true }, enabled = !busy && !saved)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    CountGlassDialog(show = confirmRemove, title = "撤销收入归类",
        summary = "归类金额将回到这笔到账的待分配余额。", onDismissRequest = { confirmRemove = false }) {
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            CountDialogButton(text = "取消", onClick = { confirmRemove = false }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(20.dp))
            CountDialogButton(text = "确认撤销", enabled = !busy && !saved, role = GlassDialogButtonRole.Destructive,
                modifier = Modifier.weight(1f), onClick = {
                    confirmRemove = false
                    if (!saved) save(null, null) { saved = true }
                })
        }
    }
}
