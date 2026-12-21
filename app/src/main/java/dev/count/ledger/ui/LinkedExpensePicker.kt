package dev.count.ledger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.count.ledger.core.Money
import dev.count.ledger.data.ReceiptExpenseOption
import dev.count.ledger.data.ReceiptImpact
import dev.count.ledger.data.ReceiptLink
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val shortDayFormatter = DateTimeFormatter.ofPattern("MM-dd", Locale.SIMPLIFIED_CHINESE)
private val shortDateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.SIMPLIFIED_CHINESE)
private val fullDayFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.SIMPLIFIED_CHINESE)

internal fun expensePrimaryTitle(
    merchant: String?,
    categoryName: String?,
    fallback: String = "支出",
): String = merchant?.trim()?.takeIf { it.isNotEmpty() }
    ?: categoryName?.trim()?.takeIf { it.isNotEmpty() }
    ?: fallback

internal fun formatShortLedgerTime(
    occurredAt: Long,
    utcOffsetMin: Int,
    timePrecision: String,
): String {
    val local = Instant.ofEpochMilli(occurredAt).atOffset(ZoneOffset.ofTotalSeconds(utcOffsetMin * 60))
    return local.format(if (timePrecision == "DAY") shortDayFormatter else shortDateTimeFormatter)
}

internal fun receiptExpenseStatusBadge(
    option: ReceiptExpenseOption,
    receiptType: String,
): String? = if (receiptType in setOf("REIMBURSEMENT", "AA_RECEIPT")) {
    when (option.settlementStatus(receiptType)) {
        "OPEN" -> if (receiptType == "REIMBURSEMENT") "待报销" else "待AA"
        "CLOSED" -> "已结束"
        else -> null
    }
} else null

internal fun expenseOptionSecondaryLine(
    option: ReceiptExpenseOption,
    receiptType: String,
): String {
    val tx = option.transaction
    val hasMerchant = !tx.merchant.isNullOrBlank()
    val timeText = formatShortLedgerTime(tx.occurredAt, tx.utcOffsetMin, tx.timePrecision)
    val categoryPart = if (hasMerchant) option.categoryName?.trim()?.takeIf { it.isNotEmpty() } else null
    val statusPart = receiptExpenseStatusBadge(option, receiptType)
    val notePart = tx.note?.trim()?.takeIf { it.isNotEmpty() && it != tx.merchant?.trim() }
    return listOfNotNull(timeText, categoryPart, statusPart, notePart).joinToString(" · ")
}

internal fun formatReadableReceiptExpenseOption(
    option: ReceiptExpenseOption,
    receiptType: String,
    hidden: Boolean,
): String {
    val tx = option.transaction
    val title = expensePrimaryTitle(tx.merchant, option.categoryName)
    val timeText = formatShortLedgerTime(tx.occurredAt, tx.utcOffsetMin, tx.timePrecision)
    val amountText = if (hidden) "****" else Money.formatDisplay(tx.settlementMinor)
    val statusPart = receiptExpenseStatusBadge(option, receiptType)
    return listOfNotNull(title, timeText, amountText, statusPart).joinToString(" · ")
}

internal fun matchesExpenseOptionQuery(
    option: ReceiptExpenseOption,
    rawQuery: String,
    receiptType: String,
    hidden: Boolean,
): Boolean {
    if (rawQuery.isBlank()) return true
    val tokens = rawQuery.trim()
        .split(Regex("\\s+"))
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return true
    val tx = option.transaction
    val local = Instant.ofEpochMilli(tx.occurredAt).atOffset(ZoneOffset.ofTotalSeconds(tx.utcOffsetMin * 60))
    val fields = buildList {
        tx.merchant?.takeIf { it.isNotBlank() }?.let(::add)
        option.categoryName?.takeIf { it.isNotBlank() }?.let(::add)
        tx.note?.takeIf { it.isNotBlank() }?.let(::add)
        add(local.format(shortDateTimeFormatter))
        add(local.format(fullDayFormatter))
        receiptExpenseStatusBadge(option, receiptType)?.let(::add)
        if (!hidden) {
            add(Money.format(tx.settlementMinor))
            add(Money.formatDisplay(tx.settlementMinor))
        }
    }.map { it.lowercase() }
    return tokens.all { token -> fields.any { it.contains(token) } }
}

internal fun ReceiptLink.expenseDisplayTitle(): String =
    expensePrimaryTitle(expenseName, expenseCategoryName, fallback = "原消费")

internal fun ReceiptLink.expenseShortTime(): String? =
    if (expenseOccurredAt > 0L) formatShortLedgerTime(expenseOccurredAt, expenseUtcOffsetMin, expenseTimePrecision) else null

internal fun ReceiptLink.expenseInlineLabel(): String {
    val title = expenseDisplayTitle()
    val time = expenseShortTime()
    return if (time != null) "$title（$time）" else title
}

internal fun ReceiptLink.receiptDisplayLabel(hidden: Boolean): String {
    val time = formatShortLedgerTime(receiptOccurredAt, receiptUtcOffsetMin, receiptTimePrecision)
    val amount = if (receiptSettlementMinor > 0L) {
        if (hidden) "****" else Money.formatDisplay(receiptSettlementMinor)
    } else null
    return listOfNotNull(typeName(receiptType), time, amount).joinToString(" · ")
}

internal fun ReceiptImpact.receiptDisplayLabel(hidden: Boolean): String {
    val kind = when (receiptType) {
        "REFUND" -> "退款"
        "REBATE" -> "商品返利"
        "REIMBURSEMENT" -> "报销"
        "AA_RECEIPT" -> "AA 回款"
        else -> "到账"
    }
    val details = buildList {
        if (receiptOccurredAt > 0L) {
            add(formatShortLedgerTime(receiptOccurredAt, receiptUtcOffsetMin, receiptTimePrecision))
        }
        if (receiptSettlementMinor > 0L) {
            add(if (hidden) "****" else Money.formatDisplay(receiptSettlementMinor))
        }
    }
    val base = if (details.isNotEmpty()) "$kind（${details.joinToString(" · ")}）" else kind
    return base + if (otherExpenseCount > 0) "（还关联其他 ${otherExpenseCount} 笔消费）" else ""
}

internal fun candidateStateLabel(linkState: String): String = when (linkState) {
    "CONFLICT" -> "冲突待处理"
    "SUSPENDED" -> "暂未生效"
    else -> linkState
}

@Composable
internal fun LinkedExpensePickerList(
    options: List<ReceiptExpenseOption>,
    receiptType: String,
    selectedId: Long?,
    hidden: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onSelect: (Long?) -> Unit,
    allowNone: Boolean = false,
    emptyMessage: String? = null,
    listMaxHeight: Dp = 320.dp,
    preservedFallbackTitle: String? = null,
    preservedFallbackId: Long? = null,
    loading: Boolean = false,
    selectedIds: Set<Long>? = null,
) {
    val filtered = remember(options, query, receiptType, hidden) {
        if (query.isBlank()) options
        else options.filter { matchesExpenseOptionQuery(it, query, receiptType, hidden) }
    }
    val showFallback = preservedFallbackId != null &&
        options.none { it.transaction.id == preservedFallbackId } &&
        (query.isBlank() || (preservedFallbackTitle ?: "已关联消费").contains(query.trim(), ignoreCase = true))

    var searchExpanded by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CountSearchBar(
            query = query,
            onQueryChange = { next ->
                onQueryChange(next)
                if (next.isNotEmpty() && !searchExpanded) searchExpanded = true
            },
            expanded = searchExpanded,
            onExpandedChange = { searchExpanded = it },
            modifier = Modifier.padding(horizontal = CountUiDefaults.CardInset),
            inputModifier = Modifier
                .testTag("关联消费搜索")
                .semantics { contentDescription = "搜索关联消费" },
            label = "搜索",
        )
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = listMaxHeight)
                .testTag("选项列表"),
            contentPadding = PaddingValues(bottom = 8.dp),
        ) {
            if (allowNone && query.isBlank()) {
                item(key = "none") {
                    val isSelected = selectedId == null
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "暂不分配",
                        summary = "到账先保留在收款账户，后续可再分配",
                        endActions = if (isSelected) {
                            {
                                Icon(
                                    MiuixIcons.Symbol.Ok.toImageVector(),
                                    contentDescription = null,
                                    tint = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else null,
                        onClick = { onSelect(null) },
                        modifier = Modifier.testTag("选项-none").semantics { selected = isSelected },
                    )
                    if (filtered.isNotEmpty() || showFallback) {
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    }
                }
            }
            if (showFallback) {
                val fallbackId = requireNotNull(preservedFallbackId)
                item(key = "preserved-$fallbackId") {
                    val isSelected = selectedId == fallbackId
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = preservedFallbackTitle ?: "已关联消费",
                        summary = "当前已关联的原消费",
                        endActions = if (isSelected) {
                            {
                                Icon(
                                    MiuixIcons.Symbol.Ok.toImageVector(),
                                    contentDescription = null,
                                    tint = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else null,
                        onClick = { onSelect(fallbackId) },
                        modifier = Modifier.testTag("选项-$fallbackId").semantics { selected = isSelected },
                    )
                    if (filtered.isNotEmpty()) {
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    }
                }
            }
            if (filtered.isEmpty() && !showFallback) {
                item(key = "empty") {
                    Text(
                        text = when {
                            loading -> "正在加载可关联消费…"
                            query.isNotBlank() -> "未找到匹配的消费"
                            else -> emptyMessage ?: when (receiptType) {
                                "REIMBURSEMENT" -> "当前没有可关联的待报销支出，请先在支出详情或编辑页开启待报销。"
                                "AA_RECEIPT" -> "当前没有可关联的待 AA 支出，请先在支出详情或编辑页开启待 AA。"
                                else -> "当前没有可关联的支出。"
                            }
                        },
                        modifier = Modifier.padding(horizontal = CountUiDefaults.CardInset, vertical = 12.dp),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                itemsIndexed(filtered, key = { _, option -> option.transaction.id }) { index, option ->
                    if (index > 0) {
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    }
                    LinkedExpenseOptionRow(
                        option = option,
                        receiptType = receiptType,
                        selected = selectedIds?.contains(option.transaction.id) ?: (selectedId == option.transaction.id),
                        hidden = hidden,
                        onClick = { onSelect(option.transaction.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LinkedExpenseOptionRow(
    option: ReceiptExpenseOption,
    receiptType: String,
    selected: Boolean,
    hidden: Boolean,
    onClick: () -> Unit,
) {
    val tx = option.transaction
    val title = expensePrimaryTitle(tx.merchant, option.categoryName)
    val amountText = if (hidden) "****" else Money.formatDisplay(tx.settlementMinor)
    val subtitle = expenseOptionSecondaryLine(option, receiptType)
    BasicComponent(
        insideMargin = CountUiDefaults.RowPadding,
        onClick = onClick,
        modifier = Modifier.testTag("选项-${tx.id}").semantics { this.selected = selected },
    ) {
        AdaptiveValueRow(
            label = {
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.body1,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            value = {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                    Text(
                        text = amountText,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.End,
                    )
                    if (selected) {
                        Icon(
                            MiuixIcons.Symbol.Ok.toImageVector(),
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun LinkedExpensePickerSheet(
    show: Boolean,
    title: String,
    options: List<ReceiptExpenseOption>,
    receiptType: String,
    selectedId: Long?,
    hidden: Boolean,
    onDismissRequest: () -> Unit,
    onDismissFinished: (() -> Unit)? = null,
    onSelect: (Long?) -> Unit,
    allowNone: Boolean = false,
    preservedFallbackTitle: String? = null,
    preservedFallbackId: Long? = null,
    loading: Boolean = false,
) {
    var query by rememberSaveable(show) { mutableStateOf("") }
    CountGlassBottomSheet(
        show = show,
        title = title,
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
    ) {
        LinkedExpensePickerList(
            options = options,
            receiptType = receiptType,
            selectedId = selectedId,
            hidden = hidden,
            query = query,
            onQueryChange = { query = it },
            onSelect = {
                onSelect(it)
                onDismissRequest()
            },
            allowNone = allowNone,
            listMaxHeight = 420.dp,
            preservedFallbackTitle = preservedFallbackTitle,
            preservedFallbackId = preservedFallbackId,
            loading = loading,
        )
    }
}
