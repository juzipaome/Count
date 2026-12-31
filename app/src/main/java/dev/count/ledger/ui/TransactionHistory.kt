package dev.count.ledger.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import dev.count.ledger.data.billLocation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.sp
import dev.count.ledger.core.Money
import dev.count.ledger.data.Account
import dev.count.ledger.data.BusinessTransaction
import dev.count.ledger.data.DailyLedgerSummary
import dev.count.ledger.data.LedgerEntrySummary
import dev.count.ledger.data.TransactionDetail
import dev.count.ledger.data.ExpenseProjection
import dev.count.ledger.data.receiptTypes
import dev.count.ledger.data.summarizeDailyEntries
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassTabRow
import top.yukonga.miuix.kmp.glass.GlassTabRowDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private val shortDate = DateTimeFormatter.ofPattern("MM-dd", Locale.SIMPLIFIED_CHINESE)
private val weekdayOnly = DateTimeFormatter.ofPattern("E", Locale.SIMPLIFIED_CHINESE)
private val monthDayWeekday = DateTimeFormatter.ofPattern("MM-dd E", Locale.SIMPLIFIED_CHINESE)
private val groupDate = DateTimeFormatter.ofPattern("yyyy-MM-dd E", Locale.SIMPLIFIED_CHINESE)
private val detailTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.SIMPLIFIED_CHINESE)
private val rowTime = DateTimeFormatter.ofPattern("HH:mm", Locale.SIMPLIFIED_CHINESE)

internal fun formatDailyGroupTitle(date: LocalDate, today: LocalDate? = null): String = when {
    today != null && date == today -> "今天 ${date.format(weekdayOnly)}"
    today != null && date == today.minusDays(1) -> "昨天 ${date.format(weekdayOnly)}"
    today != null && date.year == today.year -> date.format(monthDayWeekday)
    else -> date.format(groupDate)
}

internal fun localTime(transaction: BusinessTransaction) =
    Instant.ofEpochMilli(transaction.occurredAt).atOffset(ZoneOffset.ofTotalSeconds(transaction.utcOffsetMin * 60))

internal fun typeName(type: String) = when (type) {
    "EXPENSE" -> "支出"
    "INCOME" -> "收入"
    "TRANSFER" -> "转账"
    "ADJUSTMENT" -> "余额调整"
    "REFUND" -> "退款"
    "REBATE" -> "商品返利"
    "REIMBURSEMENT" -> "报销到账"
    "AA_RECEIPT" -> "AA 回款"
    else -> "账单"
}

private fun detailAmount(value: Long, @Suppress("UNUSED_PARAMETER") state: FoundationState, sign: String = ""): String =
    "$sign${Money.formatDisplay(value)}"

private fun amountLabel(transaction: BusinessTransaction, state: FoundationState,
                        accountId: Long? = null, transferFromId: Long? = null, transferToId: Long? = null): String {
    val sign = when (transaction.type) {
        "EXPENSE" -> "−"
        "INCOME", "REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT" -> "+"
        "ADJUSTMENT" -> if (transaction.settlementMinor > 0) "+" else ""
        "TRANSFER" -> when {
            accountId != null && accountId == transferFromId -> "−"
            accountId != null && accountId == transferToId -> "+"
            else -> ""
        }
        else -> ""
    }
    return detailAmount(transaction.settlementMinor, state, sign)
}

@Composable
private fun BillMetadata(
    time: String,
    note: String?,
    account: String,
    singleLine: Boolean,
    accountType: String? = null,
    trailingText: String? = null,
) {
    val style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp)
    val color = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val lines = if (singleLine) 1 else Int.MAX_VALUE
    Row(
        Modifier.fillMaxWidth().testTag("账单附加信息"),
        horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            listOfNotNull(time, note?.takeIf(String::isNotBlank)).joinToString(" · "),
            Modifier.weight(1f),
            style = style,
            color = color,
            maxLines = lines,
            overflow = if (singleLine) TextOverflow.Ellipsis else TextOverflow.Clip,
        )
        if (!trailingText.isNullOrBlank()) {
            Text(
                text = trailingText,
                style = style,
                color = color,
                textAlign = TextAlign.End,
                maxLines = 1,
            )
        } else if (account.isNotBlank()) {
            TailPreservingAccountText(
                text = account,
                accountType = accountType,
                style = style,
                color = color,
                modifier = Modifier.widthIn(max = if (singleLine) 124.dp else 156.dp),
                textAlign = TextAlign.End,
                maxLines = lines,
            )
        }
    }
}

@Composable
private fun TransferMetadata(time: String, from: String?, to: String?) {
    val style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp)
    val color = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val source = from?.takeIf(String::isNotBlank) ?: "账户不存在"
    val target = to?.takeIf(String::isNotBlank) ?: "账户不存在"
    // Measure each label once at the available width. Keep the arrow with the destination
    // and wrap whole accounts rather than clipping a distinguishing card suffix.
    Layout(
        modifier = Modifier.fillMaxWidth().testTag("账单附加信息").semantics(mergeDescendants = true) {},
        content = {
            Text(time, style = style, color = color)
            Text(source, style = style, color = color, textAlign = TextAlign.End)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("→", style = style, color = color)
                Text(target, style = style, color = color)
            }
        },
    ) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val (clock, out, into) = children.map { it.measure(loose) }
        val gap = CountUiDefaults.ListSpacing.roundToPx()
        val arrowGap = 4.dp.roundToPx()
        val width = constraints.constrainWidth(clock.width + gap + out.width + arrowGap + into.width)
        val lines = transferLines(width, clock.width + gap, out.width, arrowGap + into.width)
        val outY = if (lines.sourceBelowTime) clock.height else 0
        val intoY = if (lines.targetBelowSource) maxOf(clock.height, outY + out.height) else outY
        val outEnd = if (lines.targetBelowSource) width else width - into.width - arrowGap
        val height = maxOf(clock.height, outY + out.height, intoY + into.height)
        layout(width, constraints.constrainHeight(height)) {
            clock.placeRelative(0, 0)
            out.placeRelative(outEnd - out.width, outY)
            into.placeRelative(width - into.width, intoY)
        }
    }
}

@Composable
internal fun transactionPrimaryAmountColor(
    type: String,
    hasIncomeContribution: Boolean = false,
): Color = when {
    hasIncomeContribution || type == "INCOME" -> rememberIncomeColor()
    type == "EXPENSE" -> rememberExpenseColor()
    else -> Color.Unspecified
}

@Composable
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
internal fun TransactionRow(entry: LedgerEntrySummary, state: FoundationState,
                            modifier: Modifier = Modifier,
                            showDate: Boolean = false,
                            accountId: Long? = null, onClick: () -> Unit,
                            onLongClick: (() -> Unit)? = null,
                            selectionMode: Boolean = false,
                            selected: Boolean = false,
                            trailingAction: (@Composable () -> Unit)? = null, balanceAfter: Long? = null,
                            expense: ExpenseProjection? = null,
                            incomeContributionMinor: Long? = null,
                            incomeCategoryName: String? = null,
                            expansionSource: Boolean = false) {
    val transaction = entry.transaction
    val hasIncomeContribution = incomeContributionMinor != null
    val accountDirection = when {
        accountId != null && accountId == entry.transferFromAccountId -> "转出"
        accountId != null && accountId == entry.transferToAccountId -> "转入"
        else -> null
    }
    val time = if (showDate) localTime(transaction).format(shortDate) + " " + localTime(transaction).format(rowTime)
        else localTime(transaction).format(rowTime)
    val title = when (transaction.type) {
        "TRANSFER" -> "转账"
        "ADJUSTMENT" -> "余额调整"
        "EXPENSE", "INCOME" -> entry.categoryName ?: transaction.merchant ?: typeName(transaction.type)
        else -> typeName(transaction.type)
    }
    val transferNote = if (transaction.type == "TRANSFER") transaction.note?.takeIf(String::isNotBlank) else null
    val balanceLabel = if (accountId == null || state.hidden) null else when {
        balanceAfter == null -> "余额未知"
        else -> "余额 ${Money.formatDisplay(balanceAfter)}"
    }
    val iconKey = when (transaction.type) {
        "TRANSFER" -> "__transfer__"
        "ADJUSTMENT" -> "__adjustment__"
        "REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT" -> "__receipt__"
        else -> entry.categoryIconKey
    }
    val returned = expense?.takeIf { !hasIncomeContribution && it.budgetStatus != "CONFLICT" && it.returnedMinor > 0 }
    val isPendingExpense = expense != null && !hasIncomeContribution && expense.budgetStatus == "PENDING"
    val discount = transaction.discountMinor.takeIf { !hasIncomeContribution && transaction.type == "EXPENSE" && it > 0 }
    val priceNotes = when {
        incomeContributionMinor != null -> listOfNotNull(
            incomeCategoryName,
            "计入收入 ${Money.formatDisplay(incomeContributionMinor)}",
            "原${typeName(transaction.type)} ${Money.formatDisplay(transaction.settlementMinor)}",
        ).joinToString(" · ")
        else -> listOfNotNull(
            if (isPendingExpense) "待结算 · 未计入" else null,
            discount?.let { "优惠 ${Money.formatDisplay(it)}" },
            returned?.let { "已收回 ${Money.formatDisplay(it.returnedMinor)}" },
        ).joinToString(" · ")
    }
    val hasPriceDelta = discount != null || returned != null
    val original = if (!hasIncomeContribution && hasPriceDelta) {
        runCatching { Math.addExact(transaction.settlementMinor, discount ?: 0) }.getOrNull()
            ?.let { Money.formatDisplay(it) }
    } else null
    val amount = when {
        incomeContributionMinor != null -> detailAmount(incomeContributionMinor, state, "+")
        returned == null -> amountLabel(transaction, state, accountId, entry.transferFromAccountId, entry.transferToAccountId)
        else -> detailAmount(returned.temporaryNetMinor, state, if (returned.temporaryNetMinor > 0) "−" else "")
    }
    val amountColor = transactionPrimaryAmountColor(transaction.type, hasIncomeContribution)
    val style = MiuixTheme.textStyles.footnote1
    val muted = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val selectedBackground = if (selectionMode && selected) {
        MiuixTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
    } else {
        Color.Transparent
    }
    val rowModifier = modifier
        .then(
            if (!selectionMode && expansionSource) {
                Modifier.navTransitionSource(
                    route = CountRoute.TransactionDetail(transaction.id),
                    containerColor = MiuixTheme.colorScheme.surfaceContainer,
                    cornerRadius = CardDefaults.CornerRadius,
                    sourceKey = "bill-${transaction.id}",
                )
            } else {
                Modifier
            },
        )
        .background(selectedBackground)
        .then(
            if (onLongClick != null) {
                Modifier.combinedClickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = onClick,
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    },
                )
            } else {
                Modifier
            },
        )
        .then(
            if (selectionMode) {
                Modifier.semantics {
                    this.selected = selected
                    this.stateDescription = if (selected) "已选中" else "未选中"
                }
            } else {
                Modifier
            },
        )
        .testTag("账单-${transaction.id}")
    BasicComponent(
        insideMargin = CountUiDefaults.RowPadding,
        startAction = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AnimatedVisibility(
                    visible = selectionMode,
                    enter = CountMotion.CheckboxEnter,
                    exit = CountMotion.CheckboxExit,
                ) {
                    Checkbox(
                        state = ToggleableState(selected),
                        onClick = onClick,
                        modifier = Modifier.testTag("选中账单-${transaction.id}"),
                    )
                }
                BadgeTile(iconKey, transaction.type, entry.categoryColorArgb)
            }
        },
        endActions = trailingAction?.let { action -> { action() } },
        onClick = if (onLongClick == null) onClick else null,
        interactionSource = if (onLongClick == null) null else interactionSource,
        modifier = rowModifier,
    ) {
        AdaptiveValueRow(labelPolicy = ValueRowLabel.Ellipsize, label = {
            if (transferNote == null) {
                Text(title, style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                Row {
                    Text(title, Modifier.alignByBaseline(), style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.Medium, maxLines = 1)
                    Text(" · $transferNote", Modifier.alignByBaseline(), style = style,
                        color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }, value = {
            if (original != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing, Alignment.End)) {
                    Text(original, Modifier.alignByBaseline(), style = style.copy(textDecoration = TextDecoration.LineThrough),
                        color = muted, textAlign = TextAlign.End)
                    Text(amount, Modifier.alignByBaseline(), style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.SemiBold, color = amountColor, textAlign = TextAlign.End)
                }
            } else {
                Text(amount, style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.SemiBold,
                    color = amountColor, textAlign = TextAlign.End)
            }
        })
        Spacer(Modifier.height(2.dp))
        val singleAccountType = entry.singleAccountId?.let { aid -> state.accounts.firstOrNull { it.id == aid }?.accountType }
        val hideRepeatedAccount = accountId != null && transaction.type != "TRANSFER"
        val inlineBalance = if (hideRepeatedAccount && priceNotes.isEmpty()) balanceLabel else null
        val footerBalance = if (inlineBalance == null) balanceLabel else null
        if (transaction.type == "TRANSFER") {
            TransferMetadata(accountDirection?.let { "$time · $it" } ?: time, entry.accountName, entry.targetAccountName)
        } else {
            BillMetadata(
                time = time,
                note = transaction.note,
                account = if (hideRepeatedAccount) "" else entry.accountName.orEmpty(),
                singleLine = true,
                accountType = singleAccountType,
                trailingText = inlineBalance,
            )
        }
        if (priceNotes.isNotEmpty() || footerBalance != null) {
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                Text(priceNotes, Modifier.weight(1f), style = style, color = muted)
                footerBalance?.let { Text(it, style = style, color = muted, textAlign = TextAlign.End) }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun DailyGroupHeader(
    date: LocalDate,
    summary: DailyLedgerSummary?,
    today: LocalDate? = null,
) {
    val muted = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val incomeColor = rememberIncomeColor()
    val expenseColor = rememberExpenseColor()
    AdaptiveValueRow(
        modifier = Modifier.padding(vertical = 8.dp).testTag("日分组头-$date"),
        labelPolicy = ValueRowLabel.Ellipsize,
        label = {
            Text(
                text = formatDailyGroupTitle(date, today),
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.SemiBold,
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }, value = {
            if (summary != null && (summary.hasIncome || summary.hasExpense || summary.hasPendingExpense || summary.hasConflictExpense)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                ) {
                    if (summary.hasIncome) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("收", style = MiuixTheme.textStyles.footnote1, color = muted)
                            Text(
                                text = summary.incomeMinor?.let(Money::formatDisplay) ?: "溢出",
                                style = MiuixTheme.textStyles.footnote1,
                                fontWeight = FontWeight.Medium,
                                color = incomeColor,
                            )
                        }
                    }
                    if (summary.hasExpense) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("支", style = MiuixTheme.textStyles.footnote1, color = muted)
                            Text(
                                text = summary.expenseMinor?.let(Money::formatDisplay) ?: "溢出",
                                style = MiuixTheme.textStyles.footnote1,
                                fontWeight = FontWeight.Medium,
                                color = expenseColor,
                            )
                        }
                    } else if (summary.hasConflictExpense) {
                        Text("含异常", style = MiuixTheme.textStyles.footnote1, color = muted)
                    }
                    if (summary.hasPendingExpense) {
                        Text("另 ${summary.pendingCount} 笔待结算", style = MiuixTheme.textStyles.footnote1, color = muted)
                    }
                }
            }
        },
    )
}

internal fun LazyListScope.groupedTransactionItems(
    groups: List<Pair<java.time.LocalDate, List<LedgerEntrySummary>>>,
    state: FoundationState,
    accountId: Long? = null,
    openDetail: (Long) -> Unit,
    balanceAfter: Map<Long, Long?> = emptyMap(),
    returnedExpenses: Map<Long, ExpenseProjection> = emptyMap(),
    incomeContributions: Map<Long, Pair<Long, String?>> = emptyMap(),
    dailySummaries: Map<LocalDate, DailyLedgerSummary> = emptyMap(),
    today: LocalDate? = null,
    selectionMode: Boolean = false,
    selectedIds: Set<Long> = emptySet(),
    onToggleSelection: ((Long) -> Unit)? = null,
    onLongPressTransaction: ((Long) -> Unit)? = null,
    expansionSource: Boolean = false,
) {
    itemsIndexed(groups, key = { _, group -> group.first.toString() }) { _, (date, entries) ->
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
            DailyGroupHeader(
                date = date,
                summary = dailySummaries[date],
                today = today,
            )
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                entries.forEachIndexed { index, entry ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                    val incomeInfo = incomeContributions[entry.transaction.id]
                    val txId = entry.transaction.id
                    TransactionRow(
                        entry = entry,
                        state = state,
                        accountId = accountId,
                        onClick = {
                            if (selectionMode) onToggleSelection?.invoke(txId)
                            else openDetail(txId)
                        },
                        onLongClick = onLongPressTransaction?.let { cb -> { cb(txId) } },
                        selectionMode = selectionMode,
                        selected = txId in selectedIds,
                        balanceAfter = balanceAfter[txId],
                        expense = returnedExpenses[txId],
                        expansionSource = expansionSource,
                        incomeContributionMinor = incomeInfo?.first,
                        incomeCategoryName = incomeInfo?.second,
                    )
                }
            }
        }
    }
}

@Composable
internal fun TransactionsPage(transactions: List<LedgerEntrySummary>, limit: Int = Int.MAX_VALUE, account: Account? = null,
                              state: FoundationState,
                              scrollPosition: Pair<Int, Int> = 0 to 0, saveScroll: (Int, Int) -> Unit = { _, _ -> },
                              loadMore: () -> Unit = {}, openDetail: (Long) -> Unit,
                              balanceAfter: Map<Long, Long?> = emptyMap(), historyError: String? = null,
                              returnedExpenses: Map<Long, ExpenseProjection> = emptyMap(),
                              incomeContributions: Map<Long, Pair<Long, String?>> = emptyMap(),
                              dailySummaries: Map<LocalDate, DailyLedgerSummary>? = null,
                              today: LocalDate? = null,
                              listTag: String? = null,
                              emptyTitle: String = "暂无账单",
                              emptySummary: String = "当前还没有可展示的账单。",
                              scrollToTopTrigger: Int = 0,
                              selectionMode: Boolean = false,
                              selectedIds: Set<Long> = emptySet(),
                              onToggleSelection: ((Long) -> Unit)? = null,
                              onLongPressTransaction: ((Long) -> Unit)? = null,
                              expansionSource: Boolean = false,
                              topContent: (LazyListScope.() -> Unit)? = null) {
    val listState = rememberLazyListState(scrollPosition.first, scrollPosition.second)
    var lastScrollTrigger by remember { mutableIntStateOf(scrollToTopTrigger) }
    LaunchedEffect(scrollToTopTrigger) {
        if (scrollToTopTrigger != lastScrollTrigger) {
            lastScrollTrigger = scrollToTopTrigger
            listState.scrollToItem(0)
        }
    }
    DisposableEffect(listState) {
        onDispose { saveScroll(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) }
    }
    val visible = transactions.take(limit)
    val groups = visible.groupBy { localTime(it.transaction).toLocalDate() }.toList()
    val resolvedDailySummaries = remember(transactions, returnedExpenses, incomeContributions, dailySummaries) {
        dailySummaries ?: summarizeDailyEntries(transactions, returnedExpenses, incomeContributions)
    }
    LaunchedEffect(listState, groups.size, transactions.size, limit) {
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull() ?: return@snapshotFlow false
            val nearLastItem = lastVisible.index >= layoutInfo.totalItemsCount - 1
            val remainingPx = lastVisible.offset + lastVisible.size - layoutInfo.viewportEndOffset
            nearLastItem && remainingPx <= 200
        }.collect { shouldLoadMore ->
            if (shouldLoadMore && transactions.size > limit && groups.isNotEmpty()) loadMore()
        }
    }
    LazyColumn(state = listState.trackPageScroll(), modifier = Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = LocalCountOverscroll.current)
        .testTag(listTag ?: if (account == null) "全部账单列表" else "账户账单列表"), overscrollEffect = null,
        contentPadding = secondaryContentPadding(extraBottom = if (selectionMode) BatchToolbarHeight else 0.dp),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
        topContent?.invoke(this)
        if (account != null) item(key = "balance") {
            val balance = state.balances?.get(account.id)
            val label = when {
                state.hidden -> "****"
                balance == null -> state.balanceError ?: "余额未知"
                else -> "${Money.formatDisplay(balance)}"
            }
            Card(modifier = Modifier.fillMaxWidth().testTag("账户当前余额"), insideMargin = PaddingValues(0.dp)) {
                Column(Modifier.fillMaxWidth().padding(CountUiDefaults.CardPadding),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("当前余额", style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        if (account.archived) Text("已停用", style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    Text(label, style = MiuixTheme.textStyles.title1, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (visible.isEmpty()) item(key = "empty") {
            Card(insideMargin = PaddingValues(0.dp)) {
                BasicComponent(insideMargin = CountUiDefaults.RowPadding,
                    title = if (historyError == null) emptyTitle else "逐笔余额不可用",
                    summary = historyError ?: emptySummary)
            }
        }
        groupedTransactionItems(
            groups = groups,
            state = state,
            accountId = account?.id,
            openDetail = openDetail,
            balanceAfter = balanceAfter,
            returnedExpenses = returnedExpenses,
            incomeContributions = incomeContributions,
            dailySummaries = resolvedDailySummaries,
            today = today,
            selectionMode = selectionMode,
            selectedIds = selectedIds,
            onToggleSelection = onToggleSelection,
            onLongPressTransaction = onLongPressTransaction,
            expansionSource = expansionSource,
        )
    }
}

@Composable
internal fun TransactionDetailPage(detail: TransactionDetail?, loaded: Boolean, error: String?, state: FoundationState,
                                   settlementPanel: SettlementPanel?, onSettlementPanelChange: (SettlementPanel?) -> Unit,
                                   openLinked: (Long) -> Unit = {},
                                   onManageAllocation: () -> Unit = {},
                                   onManageLinkedAllocation: (Long) -> Unit = {},
                                   onOpenCase: (String, Long?) -> Unit = { _, _ -> },
                                   onUpdateCase: (String, Long, Long?) -> Unit = { _, _, _ -> },
                                   onSetCaseClosed: (String, Long, Boolean) -> Unit = { _, _, _ -> },
                                   onRemoveCase: (String, Long) -> Unit = { _, _ -> },
                                   onClassifyIncome: () -> Unit = {},
                                   onNewRefundReceipt: () -> Unit = {},
                                   onNewSettlementReceipt: () -> Unit = {},
                                   onShowMessage: (String) -> Unit = {},
                                   busy: Boolean = false) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val incomeColor = rememberIncomeColor()
    val expenseColor = rememberExpenseColor()
    fun copyFieldValue(value: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("CountBillField", value))
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        onShowMessage("已复制")
    }
    LazyColumn(modifier = Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = LocalCountOverscroll.current).testTag("账单详情列表"), state = rememberPageListState(), overscrollEffect = null, contentPadding = secondaryContentPadding(),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing)) {
        if (!loaded && detail == null) item {
            Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        else if (detail == null) item {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = error ?: "账单不存在或已删除")
            }
        } else {
            val transaction = detail.transaction
            val expense = detail.expense
            val category = transaction.categoryId?.let { cid -> state.categories.firstOrNull { it.id == cid } }
            val links = detail.links.filter { !it.receiptDeleted && it.linkState == "ACTIVE" }
            item(key = "headline") {
                val conflict = expense?.budgetStatus == "CONFLICT"
                val net = expense?.temporaryNetMinor
                val headlineIconKey = when (transaction.type) {
                    "TRANSFER" -> "__transfer__"
                    "ADJUSTMENT" -> "__adjustment__"
                    "REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT" -> "__receipt__"
                    else -> category?.iconKey
                }
                val headlineAmountColor = when {
                    conflict -> MiuixTheme.colorScheme.error
                    transaction.type == "EXPENSE" -> expenseColor
                    transaction.type == "INCOME" -> incomeColor
                    else -> MiuixTheme.colorScheme.onSurface
                }
                val headlineLabel = if ((transaction.type == "EXPENSE" || transaction.type == "INCOME") && category != null) {
                    "${typeName(transaction.type)} · ${category.name}"
                } else typeName(transaction.type)
                var breakdownExpanded by rememberSaveable(transaction.id) { mutableStateOf(false) }
                val hasDiscount = transaction.type == "EXPENSE" && transaction.discountMinor > 0L
                val hasFlowEvents = transaction.type == "EXPENSE" && links.isNotEmpty()
                Column(Modifier.fillMaxWidth().padding(vertical = CountUiDefaults.CardInset),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BadgeTile(headlineIconKey, transaction.type)
                        Text(
                            headlineLabel,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Text(
                        text = when {
                            conflict -> "关联待处理"
                            net != null -> detailAmount(net, state, if (net > 0) "−" else "")
                            else -> amountLabel(transaction, state)
                        },
                        style = MiuixTheme.textStyles.title1,
                        fontWeight = FontWeight.SemiBold,
                        color = headlineAmountColor,
                    )
                    if (expense != null) {
                        val isPending = expense.status == "PENDING"
                        val hasReturn = expense.returnedMinor > 0
                        if (conflict || isPending || hasReturn || hasDiscount || hasFlowEvents) {
                            if (!conflict && (isPending || hasReturn)) {
                                Text(
                                    if (isPending) "待结算 · 未计入" else "最终承担",
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    style = MiuixTheme.textStyles.body2,
                                )
                            }
                            val summaryLine = buildList {
                                if (conflict || isPending || hasReturn || hasFlowEvents) add("实付 ${detailAmount(expense.grossMinor, state)}")
                                if (hasReturn) add("已收回 ${detailAmount(expense.returnedMinor, state)}")
                                if (hasDiscount && !conflict && !isPending && !hasReturn && !hasFlowEvents) {
                                    add("已优惠 ${Money.formatDisplay(transaction.discountMinor)} · 查看明细")
                                }
                            }.joinToString(" · ")
                            val canExpand = hasDiscount || hasFlowEvents
                            if (summaryLine.isNotEmpty()) {
                                val angle by animateFloatAsState(
                                    targetValue = if (breakdownExpanded) -90f else 90f,
                                    animationSpec = CountMotion.StateChange,
                                    label = "金额明细箭头",
                                )
                                Row(
                                    modifier = (if (canExpand) {
                                        Modifier.clip(RoundedCornerShape(8.dp))
                                            .clickable { breakdownExpanded = !breakdownExpanded }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                            .testTag("资金流水开关")
                                    } else Modifier),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        summaryLine,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        style = MiuixTheme.textStyles.footnote1,
                                        textAlign = TextAlign.Center,
                                    )
                                    if (canExpand) {
                                        FormChoiceChevron(Modifier.rotate(angle))
                                    }
                                }
                            }
                            if (canExpand) {
                                AnimatedVisibility(
                                    visible = breakdownExpanded,
                                    enter = CountMotion.GroupEnter,
                                    exit = CountMotion.GroupExit,
                                ) {
                                    val events = if (hasFlowEvents) {
                                        (links.map { link ->
                                            transaction.copy(
                                                id = link.receiptId,
                                                type = link.receiptType,
                                                occurredAt = link.receiptOccurredAt,
                                                utcOffsetMin = link.receiptUtcOffsetMin,
                                                timePrecision = link.receiptTimePrecision,
                                                settlementMinor = link.amountMinor,
                                            )
                                        } + transaction).sortedWith(compareBy({ it.occurredAt }, { it.id }))
                                    } else {
                                        emptyList()
                                    }
                                    Card(
                                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                        insideMargin = PaddingValues(0.dp),
                                    ) {
                                        var wroteRow = false
                                        if (hasDiscount) {
                                            val originalPrice = runCatching {
                                                Math.addExact(transaction.settlementMinor, transaction.discountMinor)
                                            }.getOrNull()
                                            if (originalPrice != null) {
                                                BillDetailRow(label = "原价", value = Money.formatDisplay(originalPrice))
                                                wroteRow = true
                                            }
                                            if (wroteRow) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                            BillDetailRow(
                                                label = "优惠",
                                                value = Money.formatDisplay(transaction.discountMinor),
                                                modifier = Modifier.testTag("账单优惠金额"),
                                            )
                                            wroteRow = true
                                            if (!hasFlowEvents) {
                                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                                BillDetailRow(
                                                    label = "实付",
                                                    value = Money.formatDisplay(transaction.settlementMinor),
                                                )
                                            }
                                        }
                                        events.forEach { event ->
                                            if (wroteRow) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                                            val original = event.id == transaction.id
                                            BasicComponent(
                                                insideMargin = CountUiDefaults.RowPadding,
                                                modifier = Modifier.testTag(if (original) "原始支付" else "返还记录-${event.id}"),
                                                startAction = {
                                                    BadgeTile(if (original) category?.iconKey else "__receipt__", event.type)
                                                },
                                                endActions = {
                                                    Text(
                                                        amountLabel(event, state),
                                                        style = MiuixTheme.textStyles.body2,
                                                        fontWeight = FontWeight.Medium,
                                                        textAlign = TextAlign.End,
                                                    )
                                                    if (!original) FormChoiceChevron()
                                                },
                                                onClick = if (original) null else ({ openLinked(event.id) }),
                                            ) {
                                                Text(
                                                    if (original) "原始支付" else typeName(event.type),
                                                    style = MiuixTheme.textStyles.body1,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                                Text(
                                                    localTime(event).format(if (event.timePrecision == "DAY") groupDate else detailTime),
                                                    style = MiuixTheme.textStyles.footnote1,
                                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                )
                                            }
                                            wroteRow = true
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item(key = "bill") {
                SectionTitle(text = "基本信息")
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    fun accountName(id: Long?) = state.accounts.firstOrNull { it.id == id }?.name ?: "账户不存在"
                    val timeLabel = localTime(transaction).format(if (transaction.timePrecision == "DAY") groupDate else detailTime)
                    if (transaction.type == "TRANSFER") {
                        val from = detail.entries.singleOrNull { it.role == "TRANSFER_OUT" }
                        val to = detail.entries.singleOrNull { it.role == "TRANSFER_IN" }
                        TransferDetailRow("转出账户", accountName(from?.accountId))
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        TransferDetailRow("转入账户", accountName(to?.accountId))
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        TransferDetailRow("时间", timeLabel)
                    } else {
                        BillDetailRow("时间", timeLabel)
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        BillDetailRow("账户", accountName(detail.entries.firstOrNull()?.accountId))
                    }
                    if (transaction.type != "TRANSFER" && transaction.type != "EXPENSE" && transaction.type != "INCOME") {
                        // Category already shown in headline for EXPENSE/INCOME; keep fallback untouched.
                    }
                    transaction.merchant?.let { merchantText ->
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        BillDetailRow(
                            label = "商户/说明",
                            value = merchantText,
                            onLongClick = { copyFieldValue(merchantText) },
                        )
                    }
                    transaction.billLocation().label()?.let { placeText ->
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        BillDetailRow(
                            label = "地点",
                            value = placeText,
                            onLongClick = { copyFieldValue(placeText) },
                        )
                    }
                    transaction.note?.takeIf { it.isNotBlank() }?.let { noteText ->
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        BillDetailRow(
                            label = "备注",
                            value = noteText,
                            onLongClick = { copyFieldValue(noteText) },
                        )
                    }
                    if (detail.tags.isNotEmpty()) {
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        BillDetailRow(
                            label = "标签",
                            value = detail.tags.joinToString(" · ") { it.name },
                            modifier = Modifier.testTag("账单标签展示"),
                        )
                    }
                }
            }
            if (detail.items.isNotEmpty()) item(key = "products") {
                SectionTitle(text = "商品")
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    detail.items.forEachIndexed { index, item ->
                        if (index > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        BillDetailRow(
                            label = "商品${item.lineNo}",
                            value = item.productName +
                                (item.categoryId?.let { id -> state.categories.firstOrNull { it.id == id }?.name }?.let { " · $it" } ?: ""),
                        )
                    }
                }
            }
            val sourceDisplay = when (transaction.source) {
                "AUTOMATION" -> dev.count.ledger.automation.AutomationPlatform
                    .fromOperationKey(transaction.operationKey)
                    ?.displayName
                    ?.let { "自动识别（$it）" } ?: "自动识别"
                "IMPORT" -> dev.count.ledger.spreadsheet.ImportOperationKeys.displaySourceLabel(transaction.operationKey)
                else -> null
            }
            val exclusionMarks = listOfNotNull(
                "不计入收支".takeIf { transaction.excludeFromStats },
                "不计入预算".takeIf { transaction.excludeFromBudget },
            )
            if (sourceDisplay != null || exclusionMarks.isNotEmpty()) item(key = "other-meta") {
                SectionTitle(text = "其他")
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    var hasOtherRow = false
                    if (sourceDisplay != null) {
                        BillDetailRow(
                            label = "来源",
                            value = sourceDisplay,
                            modifier = Modifier.testTag("账单来源标记"),
                        )
                        hasOtherRow = true
                    }
                    if (exclusionMarks.isNotEmpty()) {
                        if (hasOtherRow) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        BillDetailRow(
                            label = "计入标记",
                            value = exclusionMarks.joinToString(" · "),
                            modifier = Modifier.testTag("账单排除标记"),
                        )
                    }
                }
            }
            if (transaction.type == "EXPENSE" && detail.expense?.budgetStatus == "CONFLICT") item(key = "expense-conflict") {
                val projection = requireNotNull(detail.expense)
                val overRecovered = projection.status == "OVER_RECOVERED"
                AssociationIssueCard(
                    title = if (overRecovered) "关联超额" else "恢复关联冲突",
                    shortSummary = if (overRecovered) "已分配到账超过原消费金额" else "恢复候选未能生效，暂不计入冲减",
                    detailExplanation = if (overRecovered) "已分配到账超过原消费金额；正式预算为关联冲突，最终个人承担暂不确定。真实到账和分配保持不变。"
                        else "恢复候选未能生效，暂不计入冲减；正式预算为关联冲突，最终个人承担暂不确定。",
                    sources = detail.links.filter { !it.receiptDeleted }
                        .distinctBy { it.receiptId }
                        .map { it.receiptId to it.receiptDisplayLabel(hidden = false) },
                    onManage = onManageLinkedAllocation,
                    openSource = openLinked,
                )
            }
            if (transaction.type == "EXPENSE") item(key = "refund-and-settlement") {
                SectionTitle(text = "退款与结算")
                Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing)) {
                    if (detail.settlementCases.isNotEmpty()) {
                        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                            detail.settlementCases.forEachIndexed { index, case ->
                                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                val value = case.value
                                val name = if (value.kind == "AA") "AA" else "报销"
                                val isOpen = value.status == "OPEN"
                                val caseTitle = if (isOpen) "待$name" else "$name · 已结束"
                                val shares = paidShares(
                                    detail.transaction.settlementMinor,
                                    value.aaParticipants,
                                    case.allocatedMinor,
                                    value.expectedReceiptMinor,
                                )
                                val expectedRemaining = case.remainingMinor?.takeIf { it > 0 }
                                val caseSummary = listOfNotNull(
                                    shares ?: if (case.allocatedMinor > 0) "已收回\u00A0${detailAmount(case.allocatedMinor, state)}" else null,
                                    when {
                                        expectedRemaining != null -> "预计还差\u00A0${detailAmount(expectedRemaining, state)}"
                                        value.expectedReceiptMinor == null && isOpen -> "预计未填"
                                        value.expectedReceiptMinor != null && value.expectedReceiptMinor > 0L && case.allocatedMinor >= value.expectedReceiptMinor -> "已收齐"
                                        else -> null
                                    },
                                ).joinToString(" · ").ifEmpty { if (isOpen) "点击管理事项" else null }
                                BasicComponent(
                                    insideMargin = CountUiDefaults.RowPadding,
                                    title = caseTitle,
                                    summary = caseSummary,
                                    enabled = !busy,
                                    endActions = { FormChoiceChevron() },
                                    onClick = { onSettlementPanelChange(SettlementPanel.Manage) },
                                )
                            }
                        }
                    }
                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                        var hasAction = false
                        val hasOpenCase = detail.settlementCases.any { it.value.status == "OPEN" }
                        val addIcon: @Composable () -> Unit = {
                            Icon(
                                MiuixIcons.Symbol.Add.toImageVector(),
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 10.dp).size(18.dp),
                            )
                        }
                        BasicComponent(
                            insideMargin = CountUiDefaults.RowPadding,
                            title = "新增退款 / 商品返利",
                            enabled = !busy,
                            startAction = addIcon,
                            endActions = { FormChoiceChevron() },
                            onClick = onNewRefundReceipt,
                        )
                        hasAction = true
                        if (hasOpenCase) {
                            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = "新增报销 / AA 到账",
                                enabled = !busy,
                                startAction = addIcon,
                                endActions = { FormChoiceChevron() },
                                onClick = onNewSettlementReceipt,
                            )
                        }
                        if (detail.settlementCases.size < 2) {
                            if (hasAction) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = "开启结算事项",
                                enabled = !busy,
                                startAction = addIcon,
                                endActions = { FormChoiceChevron() },
                                onClick = { onSettlementPanelChange(SettlementPanel.Open) },
                            )
                        }
                    }
                }
            }
            if (transaction.type in receiptTypes) item(key = "receipt-allocation") {
                fun amount(value: Long) = detailAmount(value, state)
                val allocatedTotal = detail.links.filter { !it.expenseDeleted && it.linkState == "ACTIVE" }
                    .sumOf { it.amountMinor }
                val unallocatedTotal = detail.unallocatedMinor ?: 0L
                SectionTitle(text = "分配到消费")
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    BillDetailRow(
                        label = "分配摘要",
                        value = "实收 ${amount(transaction.settlementMinor)} · 已分配 ${amount(allocatedTotal)} · 未分配 ${amount(unallocatedTotal)}",
                    )
                    detail.links.filter { !it.expenseDeleted }.forEach { link ->
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        val linkSummary = listOfNotNull(
                            link.expenseShortTime(),
                            if (link.linkState == "ACTIVE") "分配 ${amount(link.amountMinor)}"
                            else "关联${candidateStateLabel(link.linkState)}，暂未冲减",
                        ).joinToString(" · ")
                        BasicComponent(
                            insideMargin = CountUiDefaults.RowPadding,
                            title = link.expenseDisplayTitle(),
                            summary = linkSummary,
                            endActions = { FormChoiceChevron() },
                            onClick = { openLinked(link.expenseId) },
                        )
                    }
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "管理分配",
                        endActions = { FormChoiceChevron() }, onClick = onManageAllocation)
                    if ((detail.unallocatedMinor ?: 0) > 0 || detail.receiptIncome != null) {
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        val income = detail.receiptIncome
                        val name = state.categories.firstOrNull { it.id == income?.categoryId }?.name
                        BasicComponent(insideMargin = CountUiDefaults.RowPadding,
                            title = if (income == null) "归类为普通收入" else "管理收入归类",
                            summary = income?.let { listOfNotNull(name, amount(it.amountMinor)).joinToString(" · ") },
                            endActions = { FormChoiceChevron() }, onClick = onClassifyIncome)
                    }
                }
            }
            if (transaction.type in receiptTypes &&
                (detail.links.any { it.linkState == "CONFLICT" && !it.expenseDeleted } ||
                    detail.linkedExpenseProjections.values.any { it.budgetStatus == "CONFLICT" })) item(key = "receipt-conflict") {
                val overRecovered = detail.linkedExpenseProjections.values.any { it.status == "OVER_RECOVERED" }
                val receiptLabel = listOfNotNull(
                    typeName(transaction.type),
                    formatShortLedgerTime(transaction.occurredAt, transaction.utcOffsetMin, transaction.timePrecision),
                    detailAmount(transaction.settlementMinor, state),
                ).joinToString(" · ")
                AssociationIssueCard(
                    title = if (overRecovered) "关联超额" else "恢复关联冲突",
                    shortSummary = if (overRecovered) "关联消费已分配到账超过原金额" else "部分恢复候选未生效，不计入当前分配",
                    detailExplanation = if (overRecovered) "关联消费已分配到账超过其原金额；本笔真实到账保留，关联消费的正式预算为关联冲突。"
                        else "部分恢复候选未生效，不计入当前分配；关联消费的正式预算为关联冲突。",
                    sources = listOf(transaction.id to receiptLabel), onManage = { onManageAllocation() },
                )
            }
        }
    }
    if (detail?.transaction?.type == "EXPENSE") {
        SettlementCaseSheets(detail, state, busy, settlementPanel, onSettlementPanelChange,
            onOpenCase, onUpdateCase, onSetCaseClosed, onRemoveCase)
    }
}

@Composable
private fun AssociationIssueCard(
    title: String,
    shortSummary: String,
    detailExplanation: String,
    sources: List<Pair<Long, String>>,
    onManage: (Long) -> Unit,
    openSource: ((Long) -> Unit)? = null,
) {
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
        BasicComponent(
            insideMargin = CountUiDefaults.RowPadding,
            endActions = { CountInfoIcon(title = title, text = detailExplanation) },
        ) {
            Text(title, style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.error)
            Text(shortSummary, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        sources.forEach { (id, label) ->
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = label,
                summary = "查看或重新分配",
                modifier = Modifier.testTag("管理关联到账-$id"),
                endActions = { FormChoiceChevron() },
                onClick = { onManage(id) },
            )
            if (openSource != null) {
                Box(Modifier.size(0.dp).testTag("返还记录-$id"))
            }
        }
    }
}

internal enum class SettlementPanel { Open, Manage, Edit }

@Composable
private fun SettlementCaseSheets(detail: TransactionDetail, state: FoundationState, busy: Boolean,
    panel: SettlementPanel?, onPanelChange: (SettlementPanel?) -> Unit,
    onOpen: (String, Long?) -> Unit, onUpdate: (String, Long, Long?) -> Unit,
    onClosed: (String, Long, Boolean) -> Unit, onRemove: (String, Long) -> Unit) {
    val expense = detail.transaction
    fun amount(value: Long) = detailAmount(value, state)
    val availableKinds = listOf("REIMBURSEMENT" to "报销", "AA" to "AA").filter { (kind, _) ->
        detail.settlementCases.none { it.value.kind == kind }
    }
    var selectedKind by rememberSaveable(expense.id, panel) { mutableStateOf(availableKinds.firstOrNull()?.first.orEmpty()) }
    var editKind by rememberSaveable(expense.id) { mutableStateOf<String?>(null) }
    val expectedField = rememberDraftText(expense.id)
    var expected by expectedField
    var error by remember(expense.id, panel) { mutableStateOf<String?>(null) }
    var confirmKind by rememberSaveable(expense.id) { mutableStateOf<String?>(null) }
    val editing = detail.settlementCases.firstOrNull { it.value.kind == editKind }
    val formIsEdit = panel == SettlementPanel.Edit
    androidx.compose.runtime.LaunchedEffect(panel, availableKinds) {
        if (panel == SettlementPanel.Open && availableKinds.none { it.first == selectedKind }) {
            selectedKind = availableKinds.firstOrNull()?.first.orEmpty()
        }
    }
    androidx.compose.runtime.LaunchedEffect(formIsEdit, editing) {
        if (formIsEdit && editing == null) {
            onPanelChange(null)
        }
    }
    CountGlassBottomSheet(show = panel == SettlementPanel.Manage, title = "管理结算事项",
        onDismissRequest = { onPanelChange(null) }) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            detail.settlementCases.forEach { case ->
                val value = case.value
                val isAa = value.kind == "AA"
                val name = if (isAa) "AA" else "报销"
                val open = value.status == "OPEN"
                val title = if (open) "待$name" else "$name · 已结束"
                SectionTitle(text = title)
                paidShares(detail.transaction.settlementMinor, value.aaParticipants,
                    case.allocatedMinor, value.expectedReceiptMinor)?.let { BillDetailRow("AA 进度", it) }
                if (case.allocatedMinor > 0) {
                    BillDetailRow("已收回", amount(case.allocatedMinor))
                }
                if (open) {
                    BillDetailRow("预计总回款", value.expectedReceiptMinor?.let(::amount) ?: "预计未填")
                    case.remainingMinor?.let { BillDetailRow("预计未收", if (it < 0) "已超预期" else amount(it)) }
                }
                if (open) {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "修改预计回款",
                        enabled = !busy,
                        endActions = { FormChoiceChevron() },
                        onClick = {
                            editKind = value.kind
                            expected = value.expectedReceiptMinor?.let(Money::format).orEmpty()
                            onPanelChange(SettlementPanel.Edit)
                        },
                    )
                }
                val canReopen = !open && !value.autoClosed &&
                    (value.kind != "REIMBURSEMENT" || (detail.expense?.temporaryNetMinor ?: 0L) > 0L)
                if (open || canReopen) BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    enabled = !busy,
                    title = if (open) "手动结束${name}事项" else "重新打开${name}事项",
                    endActions = { FormChoiceChevron() },
                    onClick = {
                        confirmKind = value.kind
                        onPanelChange(null)
                    },
                )
                val receiptType = if (isAa) "AA_RECEIPT" else "REIMBURSEMENT"
                if (detail.links.none { it.receiptType == receiptType }) {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "取消${name}标记",
                        enabled = !busy,
                        endActions = { FormChoiceChevron() },
                        onClick = {
                            onRemove(value.kind, value.version)
                            onPanelChange(null)
                        },
                    )
                }
                if (case != detail.settlementCases.last()) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
            }
        }
    }
    CountGlassBottomSheet(show = panel == SettlementPanel.Open || formIsEdit,
        title = if (formIsEdit) "修改预计回款" else "开启结算事项",
        onDismissRequest = { expected = ""; onPanelChange(null) }) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = CountUiDefaults.CardInset)) {
            if (!formIsEdit && availableKinds.isNotEmpty()) {
                GlassTabRow(
                    tabs = availableKinds.map { it.second },
                    selectedIndex = availableKinds.indexOfFirst { it.first == selectedKind }.coerceAtLeast(0),
                    onSelect = { index -> selectedKind = availableKinds[index].first },
                    backdrop = null,
                    modifier = Modifier.fillMaxWidth(),
                    colors = GlassTabRowDefaults.primaryColors().copy(selectedContentColor = MiuixTheme.colorScheme.onPrimary),
                )
            }
            FormText(expectedField, "预计总回款（留空为未知）", KeyboardType.Decimal)
            error?.let { Text(it, color = MiuixTheme.colorScheme.error) }
            Button(
                colors = ButtonDefaults.buttonColorsPrimary(),
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy && (if (formIsEdit) editing != null else selectedKind.isNotEmpty()),
                onClick = {
                    try {
                        val amount = if (expected.isBlank()) null else Money.parse(expected)
                        require(amount == null || amount >= 0) { "预计金额不能为负" }
                        if (!formIsEdit) onOpen(selectedKind, amount)
                        else requireNotNull(editing).value.let { onUpdate(it.kind, it.version, amount) }
                        expected = ""
                        onPanelChange(null)
                    } catch (failure: Exception) { error = failure.message ?: "请检查预计金额" }
                },
            ) { Text("保存事项") }
            Spacer(Modifier.height(8.dp))
        }
    }
    val confirming = detail.settlementCases.firstOrNull { it.value.kind == confirmKind }
    val incomplete = confirming?.value?.status == "OPEN" && (confirming.remainingMinor?.let { it > 0L } ?: true)
    CountGlassDialog(show = confirming != null, title = if (confirming?.value?.status == "OPEN") "结束结算事项" else "重新打开事项",
        summary = if (confirming?.value?.status == "OPEN") {
            val warning = if (incomplete) "尚未收齐或未填预计金额。" else ""
            "${warning}结束后按实际回款计算个人支出，不新增到账。"
        }
            else "重新打开后该消费恢复待结算状态；已有真实到账和分配保持不变。",
        onDismissRequest = { confirmKind = null }) {
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            CountDialogButton(text = "取消", onClick = { confirmKind = null }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(20.dp))
            CountDialogButton(text = if (confirming?.value?.status == "OPEN") "确认结束" else "确认重新打开",
                enabled = !busy, role = if (incomplete) GlassDialogButtonRole.Destructive else GlassDialogButtonRole.Primary,
                modifier = Modifier.weight(1f), onClick = {
                    confirming?.let { onClosed(it.value.kind, it.value.version, it.value.status == "OPEN") }
                    confirmKind = null
                })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransferDetailRow(label: String, value: String) {
    BasicComponent(insideMargin = CountUiDefaults.RowPadding) {
        // If both fields cannot share a line, give the value the full width below the label.
        FlowRow(
            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(label, Modifier.padding(end = CountUiDefaults.ListSpacing),
                style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Text(value, style = MiuixTheme.textStyles.body2)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BillDetailRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
) {
    val rowModifier = if (onLongClick != null) {
        modifier.combinedClickable(onClick = {}, onLongClick = onLongClick)
    } else modifier
    BasicComponent(insideMargin = CountUiDefaults.RowPadding, modifier = rowModifier, endActions = {
        Text(value, Modifier.widthIn(max = 220.dp), style = MiuixTheme.textStyles.body2,
            textAlign = TextAlign.End)
    }) {
        Text(label, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
}

@Composable
internal fun DetailRow(label: String, value: String, compact: Boolean = true) {
    BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = label,
        summary = value.takeUnless { compact },
        endActions = if (compact) {{ Text(value, modifier = Modifier.widthIn(max = 180.dp),
            style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantActions,
            textAlign = TextAlign.End) }} else null)
}
