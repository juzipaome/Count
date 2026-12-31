package dev.count.ledger.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.count.ledger.core.Money
import dev.count.ledger.data.Account
import dev.count.ledger.data.Category
import dev.count.ledger.data.SearchDatePreset
import dev.count.ledger.data.Tag
import dev.count.ledger.data.TransactionSearchFilter
import dev.count.ledger.data.TransactionSearchSummary
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Close
import top.yukonga.miuix.kmp.icon.symbol.Filter
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription

private val regularFilterTypes = listOf(
    "EXPENSE" to "支出",
    "INCOME" to "收入",
    "TRANSFER" to "转账",
    "ADJUSTMENT" to "余额调整",
)

private val receiptFilterTypes = listOf(
    "REFUND" to "退款",
    "REBATE" to "商品返利",
    "REIMBURSEMENT" to "报销到账",
    "AA_RECEIPT" to "AA 回款",
)

private enum class FilterSheetPage { Main, StartDate, EndDate }

@Composable
internal fun TransactionSearchActionButton(
    active: Boolean,
    onClick: () -> Unit,
) {
    val description = if (active) "收起搜索" else "搜索账单"
    CountGlassIconButton(
        onClick = onClick,
        modifier = Modifier.testTag("全部账单搜索按钮").semantics { contentDescription = description },
    ) {
        Icon(
            MiuixIcons.Symbol.Search.toImageVector(),
            contentDescription = null,
            tint = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize),
        )
    }
}

@Composable
internal fun TransactionFilterActionButton(
    activeCount: Int,
    onClick: () -> Unit,
) {
    val description = if (activeCount > 0) "筛选账单（已选${activeCount}项）" else "筛选账单"
    Box(contentAlignment = Alignment.TopEnd) {
        CountGlassIconButton(
            onClick = onClick,
            modifier = Modifier.testTag("账单筛选按钮").semantics { contentDescription = description },
        ) {
            Icon(
                MiuixIcons.Symbol.Filter.toImageVector(),
                contentDescription = null,
                tint = if (activeCount > 0) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize),
            )
        }
        if (activeCount > 0) {
            Box(
                modifier = Modifier
                    .padding(top = 4.dp, end = 4.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(MiuixTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = activeCount.toString(),
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onPrimary,
                )
            }
        }
    }
}

// SearchBar / InputField follows Miuix v0.9.5-beta01 native SearchBar expansion & outsideEndAction motion,
// hosted inside GlassTopAppBar.bottomContent so it stays accessible regardless of list scroll offset.
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransactionTopBarSearchContent(
    query: String,
    searchHistory: List<String>,
    searchBarVisible: Boolean,
    searchExpanded: Boolean,
    onSearchExpandedChange: (Boolean) -> Unit,
    onCancelSearch: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmitQuery: (String) -> Unit,
    onSelectHistory: (String) -> Unit,
    onRemoveHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    AnimatedVisibility(
        visible = searchBarVisible,
        enter = CountMotion.GroupEnter,
        exit = CountMotion.GroupExit,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = CountUiDefaults.PagePadding,
                    end = CountUiDefaults.PagePadding,
                    top = 4.dp,
                    bottom = 8.dp,
                ),
        ) {
            CountSearchBar(
                query = query,
                onQueryChange = onQueryChange,
                expanded = searchExpanded,
                onExpandedChange = onSearchExpandedChange,
                inputModifier = Modifier
                    .testTag("账单搜索输入")
                    .semantics { contentDescription = "搜索账单" },
                label = "",
                onSearch = onSubmitQuery,
                onCancel = onCancelSearch,
                cancelTag = "取消账单搜索",
                clearTag = "清空搜索输入",
            ) {
                if (query.isBlank() && searchHistory.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp, bottom = 4.dp)
                            .testTag("最近搜索区"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "最近搜索",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            Text(
                                text = "清空",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(onClick = onClearHistory)
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                                    .testTag("清空搜索历史"),
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            searchHistory.forEach { term ->
                                SearchHistoryChip(
                                    text = term,
                                    onClick = {
                                        onSelectHistory(term)
                                        focusManager.clearFocus()
                                        keyboard?.hide()
                                    },
                                    onRemove = { onRemoveHistory(term) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TransactionFilterStatusHeader(
    filter: TransactionSearchFilter,
    summary: TransactionSearchSummary,
    state: FoundationState,
    onUpdateFilter: ((TransactionSearchFilter) -> TransactionSearchFilter) -> Unit,
    onResetAll: () -> Unit,
) {
    val activeChips = buildActiveFilterChips(filter, state)
    val isActive = filter.isActive(amountsHidden = false)
    if (activeChips.isEmpty() && !isActive) return

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
    ) {

        if (activeChips.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.fillMaxWidth().testTag("已选筛选条"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(activeChips, key = { it.key }) { chip ->
                    ActiveFilterChip(
                        label = chip.label,
                        onRemove = { onUpdateFilter(chip.clearAction) },
                        modifier = Modifier.testTag("筛选胶囊-${chip.key}"),
                    )
                }
                item(key = "reset-filters") {
                    Surface(
                        shape = CircleShape,
                        color = MiuixTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { onUpdateFilter { it.clearFiltersKeepingQuery() } }
                            .testTag("重置账单筛选"),
                    ) {
                        Text(
                            text = "重置筛选",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        if (isActive) {
            SearchSummaryCard(
                summary = summary,
                hidden = false,
                onClearAll = if (summary.count == 0) onResetAll else null,
            )
        }
    }
}

private data class ActiveFilterChipModel(
    val key: String,
    val label: String,
    val clearAction: (TransactionSearchFilter) -> TransactionSearchFilter,
)

private fun buildActiveFilterChips(
    filter: TransactionSearchFilter,
    state: FoundationState,
): List<ActiveFilterChipModel> = buildList {
    if (filter.hasDateFilter) {
        val label = when (filter.datePreset) {
            SearchDatePreset.CUSTOM -> {
                val start = filter.customStartDate?.toString() ?: "不限"
                val end = filter.customEndDate?.toString() ?: "不限"
                "$start 至 $end"
            }
            else -> filter.datePreset.label
        }
        add(ActiveFilterChipModel("date", label) {
            it.copy(datePreset = SearchDatePreset.ALL, customStartDate = null, customEndDate = null)
        })
    }
    if (filter.types.isNotEmpty()) {
        val names = filter.types.map(::typeName)
        val label = if (names.size <= 2) names.joinToString("、") else "${names.first()} 等${names.size}类"
        add(ActiveFilterChipModel("type", label) { it.copy(types = emptySet()) })
    }
    if (filter.accountIds.isNotEmpty()) {
        val names = state.accounts.filter { it.id in filter.accountIds }.map { it.name }
        val label = when {
            names.isEmpty() -> "${filter.accountIds.size}个账户"
            names.size <= 2 -> names.joinToString("、")
            else -> "${names.first()} 等${names.size}个账户"
        }
        add(ActiveFilterChipModel("account", label) { it.copy(accountIds = emptySet()) })
    }
    if (filter.categoryIds.isNotEmpty()) {
        val names = state.categories.filter { it.id in filter.categoryIds }.map { it.name }
        val label = when {
            names.isEmpty() -> "${filter.categoryIds.size}个分类"
            names.size <= 2 -> names.joinToString("、")
            else -> "${names.first()} 等${names.size}个分类"
        }
        add(ActiveFilterChipModel("category", label) { it.copy(categoryIds = emptySet()) })
    }
    if (filter.hasAmountFilter) {
        val min = filter.minAmountMinor?.let(Money::formatDisplay)
        val max = filter.maxAmountMinor?.let(Money::formatDisplay)
        val label = when {
            min != null && max != null -> "$min - $max"
            min != null -> "≥ $min"
            max != null -> "≤ $max"
            else -> ""
        }
        if (label.isNotEmpty()) {
            add(ActiveFilterChipModel("amount", label) { it.copy(minAmountMinor = null, maxAmountMinor = null) })
        }
    }
    if (filter.tagIds.isNotEmpty()) {
        val names = state.tags.filter { it.id in filter.tagIds }.map { it.name }
        val label = when {
            names.isEmpty() -> "${filter.tagIds.size}个标签"
            names.size <= 2 -> names.joinToString("、")
            else -> "${names.first()} 等${names.size}个标签"
        }
        add(ActiveFilterChipModel("tag", label) { it.copy(tagIds = emptySet()) })
    }
}

@Composable
private fun SearchHistoryChip(
    text: String,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = MiuixTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.clip(CircleShape),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                .testTag("搜索历史-$text"),
        ) {
            Text(
                text = text,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onRemove)
                    .testTag("删除搜索历史-$text"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    MiuixIcons.Symbol.Close.toImageVector(),
                    contentDescription = "删除历史 $text",
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

@Composable
private fun ActiveFilterChip(
    label: String,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MiuixTheme.colorScheme.primary.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, MiuixTheme.colorScheme.primary.copy(alpha = 0.28f)),
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onRemove),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
        ) {
            Text(
                text = label,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                MiuixIcons.Symbol.Close.toImageVector(),
                contentDescription = "移除筛选 $label",
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchSummaryCard(
    summary: TransactionSearchSummary,
    hidden: Boolean,
    onClearAll: (() -> Unit)?,
) {
    val expenseColor = rememberExpenseColor()
    val incomeColor = rememberIncomeColor()
    Card(
        modifier = Modifier.fillMaxWidth().testTag("搜索结果汇总"),
        insideMargin = PaddingValues(horizontal = CountUiDefaults.CardInset, vertical = 10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "共 ${summary.count} 笔",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    fontWeight = FontWeight.Medium,
                )
                if (summary.hasExpense || summary.hasIncome) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (summary.hasExpense) {
                            val value = when {
                                hidden -> "****"
                                summary.expenseMinor == null -> "超出范围"
                                else -> Money.formatDisplay(summary.expenseMinor)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("支出", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                Text(value, style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.SemiBold, color = expenseColor)
                            }
                        }
                        if (summary.hasIncome) {
                            val value = when {
                                hidden -> "****"
                                summary.incomeMinor == null -> "超出范围"
                                else -> Money.formatDisplay(summary.incomeMinor)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("收入", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                Text(value, style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.SemiBold, color = incomeColor)
                            }
                        }
                    }
                }
            }
            if (onClearAll != null) {
                Text(
                    text = "清除搜索与筛选",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onClearAll)
                        .padding(vertical = 2.dp)
                        .testTag("清除搜索与筛选"),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransactionFilterSheet(
    show: Boolean,
    initialFilter: TransactionSearchFilter,
    state: FoundationState,
    today: LocalDate,
    onDismissRequest: () -> Unit,
    onApply: (TransactionSearchFilter) -> Unit,
    showDateRange: Boolean = true,
) {
    var sheetPage by remember(show) { mutableStateOf(FilterSheetPage.Main) }
    var datePreset by remember(show) { mutableStateOf(initialFilter.datePreset) }
    var customStartDate by remember(show) { mutableStateOf(initialFilter.customStartDate) }
    var customEndDate by remember(show) { mutableStateOf(initialFilter.customEndDate) }
    var types by remember(show) { mutableStateOf(initialFilter.types) }
    var accountIds by remember(show) { mutableStateOf(initialFilter.accountIds) }
    var categoryIds by remember(show) { mutableStateOf(initialFilter.categoryIds) }
    var tagIds by remember(show) { mutableStateOf(initialFilter.tagIds) }
    val minAmountInput = remember(show) {
        TextFieldState(initialFilter.minAmountMinor?.let(Money::format).orEmpty())
    }
    val maxAmountInput = remember(show) {
        TextFieldState(initialFilter.maxAmountMinor?.let(Money::format).orEmpty())
    }
    var error by remember(show) { mutableStateOf<String?>(null) }

    val sheetTitle = when (sheetPage) {
        FilterSheetPage.Main -> "筛选账单"
        FilterSheetPage.StartDate -> "选择开始日期"
        FilterSheetPage.EndDate -> "选择结束日期"
    }

    CountGlassBottomSheet(
        show = show,
        title = sheetTitle,
        onDismissRequest = onDismissRequest,
        startAction = if (sheetPage != FilterSheetPage.Main) {
            {
                CountGlassIconButton(onClick = { sheetPage = FilterSheetPage.Main }) {
                    Icon(MiuixIcons.Symbol.Back.toImageVector(), contentDescription = "返回筛选", modifier = Modifier.size(24.dp).mirrorInRtl())
                }
            }
        } else null,
    ) {
        val stepPx = with(LocalDensity.current) { CountMotion.PageDistance.roundToPx() }
        val rtlSign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
        AnimatedContent(
            targetState = sheetPage,
            transitionSpec = {
                val sign = (if (targetState != FilterSheetPage.Main) 1 else -1) * rtlSign
                CountMotion.enter(sign * stepPx) togetherWith CountMotion.exit(-sign * stepPx)
            },
            label = "filter-sheet-page",
        ) { page ->
            when (page) {
                FilterSheetPage.Main -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = CountUiDefaults.CardInset),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 460.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            if (showDateRange) {
                                FilterSection(title = "时间范围") {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    SearchDatePreset.entries.forEach { preset ->
                                        SelectableFilterChip(
                                            label = preset.label,
                                            selected = datePreset == preset,
                                            onClick = {
                                                datePreset = preset
                                                if (preset == SearchDatePreset.CUSTOM && customStartDate == null && customEndDate == null) {
                                                    customStartDate = today.withDayOfMonth(1)
                                                    customEndDate = today
                                                }
                                                error = null
                                            },
                                            modifier = Modifier.testTag("筛选时间-${preset.name}"),
                                        )
                                    }
                                }
                                if (datePreset == SearchDatePreset.CUSTOM) {
                                    Spacer(Modifier.height(8.dp))
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        insideMargin = PaddingValues(0.dp),
                                    ) {
                                        BasicComponent(
                                            insideMargin = CountUiDefaults.RowPadding,
                                            title = "开始日期",
                                            endActions = {
                                                Text(
                                                    customStartDate?.toString() ?: "不限",
                                                    style = MiuixTheme.textStyles.body2,
                                                    color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                                                )
                                                FormChoiceChevron()
                                            },
                                            onClick = { sheetPage = FilterSheetPage.StartDate },
                                            modifier = Modifier.testTag("筛选开始日期"),
                                        )
                                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                        BasicComponent(
                                            insideMargin = CountUiDefaults.RowPadding,
                                            title = "结束日期",
                                            endActions = {
                                                Text(
                                                    customEndDate?.toString() ?: "不限",
                                                    style = MiuixTheme.textStyles.body2,
                                                    color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                                                )
                                                FormChoiceChevron()
                                            },
                                            onClick = { sheetPage = FilterSheetPage.EndDate },
                                            modifier = Modifier.testTag("筛选结束日期"),
                                        )
                                    }
                                }
                            }
                            }

                            FilterSection(title = "交易类型") {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        "常规",
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        regularFilterTypes.forEach { (code, label) ->
                                            SelectableFilterChip(
                                                label = label,
                                                selected = code in types,
                                                onClick = {
                                                    types = if (code in types) types - code else types + code
                                                },
                                                modifier = Modifier.testTag("筛选类型-$code"),
                                            )
                                        }
                                    }
                                    Text(
                                        "退款与返还",
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        receiptFilterTypes.forEach { (code, label) ->
                                            SelectableFilterChip(
                                                label = label,
                                                selected = code in types,
                                                onClick = {
                                                    types = if (code in types) types - code else types + code
                                                },
                                                modifier = Modifier.testTag("筛选类型-$code"),
                                            )
                                        }
                                    }
                                }
                            }

                            if (state.accounts.isNotEmpty()) {
                                FilterSection(title = "账户") {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        state.accounts.forEach { account: Account ->
                                            val label = if (account.archived) "${account.name}（已停用）" else account.name
                                            SelectableFilterChip(
                                                label = label,
                                                selected = account.id in accountIds,
                                                onClick = {
                                                    accountIds = if (account.id in accountIds) {
                                                        accountIds - account.id
                                                    } else {
                                                        accountIds + account.id
                                                    }
                                                },
                                                modifier = Modifier.testTag("筛选账户-${account.id}"),
                                            )
                                        }
                                    }
                                }
                            }

                            if (state.categories.isNotEmpty()) {
                                FilterSection(title = "分类（选大类自动含全部小类）") {
                                    CategoryFilterGroup(
                                        title = "支出分类",
                                        categories = state.categories.filter { it.direction == "EXPENSE" },
                                        selectedIds = categoryIds,
                                        onToggle = { id ->
                                            categoryIds = if (id in categoryIds) categoryIds - id else categoryIds + id
                                        },
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    CategoryFilterGroup(
                                        title = "收入分类",
                                        categories = state.categories.filter { it.direction == "INCOME" },
                                        selectedIds = categoryIds,
                                        onToggle = { id ->
                                            categoryIds = if (id in categoryIds) categoryIds - id else categoryIds + id
                                        },
                                    )
                                }
                            }

                            FilterSection(title = "金额区间（元）") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (error != null) OnTextChanged(minAmountInput) { error = null }
                                    TextField(
                                        colors = countTextFieldColors(),
                                        state = minAmountInput,
                                        label = "最小金额",
                                        useLabelAsPlaceholder = true,
                                        lineLimits = TextFieldLineLimits.SingleLine,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        modifier = Modifier.weight(1f).testTag("筛选最小金额"),
                                    )
                                    Text("—", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                    if (error != null) OnTextChanged(maxAmountInput) { error = null }
                                    TextField(
                                        colors = countTextFieldColors(),
                                        state = maxAmountInput,
                                        label = "最大金额",
                                        useLabelAsPlaceholder = true,
                                        lineLimits = TextFieldLineLimits.SingleLine,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        modifier = Modifier.weight(1f).testTag("筛选最大金额"),
                                    )
                                }
                            }

                            if (state.tags.isNotEmpty()) {
                                FilterSection(title = "标签") {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        state.tags.forEach { tag: Tag ->
                                            SelectableFilterChip(
                                                label = tag.name,
                                                selected = tag.id in tagIds,
                                                onClick = {
                                                    tagIds = if (tag.id in tagIds) tagIds - tag.id else tagIds + tag.id
                                                },
                                                modifier = Modifier.testTag("筛选标签-${tag.id}"),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        error?.let {
                            Text(
                                text = it,
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.error,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
                        ) {
                            TextButton(
                                text = "重置",
                                onClick = {
                                    datePreset = SearchDatePreset.ALL
                                    customStartDate = null
                                    customEndDate = null
                                    types = emptySet()
                                    accountIds = emptySet()
                                    categoryIds = emptySet()
                                    tagIds = emptySet()
                                    minAmountInput.clearAndForget()
                                    maxAmountInput.clearAndForget()
                                    error = null
                                },
                                modifier = Modifier.weight(1f).testTag("面板重置筛选"),
                            )
                            TextButton(
                                text = "应用筛选",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = {
                                    try {
                                        if (datePreset == SearchDatePreset.CUSTOM &&
                                            customStartDate != null && customEndDate != null &&
                                            customStartDate!!.isAfter(customEndDate)
                                        ) {
                                            error = "开始日期不能晚于结束日期"
                                            return@TextButton
                                        }
                                        val parsedMin = if (minAmountInput.text.isBlank()) null else {
                                            Money.parse(minAmountInput.text.toString()).also { require(it >= 0L) { "最小金额不能为负" } }
                                        }
                                        val parsedMax = if (maxAmountInput.text.isBlank()) null else {
                                            Money.parse(maxAmountInput.text.toString()).also { require(it >= 0L) { "最大金额不能为负" } }
                                        }
                                        if (parsedMin != null && parsedMax != null && parsedMin > parsedMax) {
                                            error = "最小金额不能大于最大金额"
                                            return@TextButton
                                        }
                                        onApply(
                                            initialFilter.copy(
                                                datePreset = datePreset,
                                                customStartDate = if (datePreset == SearchDatePreset.CUSTOM) customStartDate else null,
                                                customEndDate = if (datePreset == SearchDatePreset.CUSTOM) customEndDate else null,
                                                types = types,
                                                accountIds = accountIds,
                                                categoryIds = categoryIds,
                                                tagIds = tagIds,
                                                minAmountMinor = parsedMin,
                                                maxAmountMinor = parsedMax,
                                            ),
                                        )
                                        onDismissRequest()
                                    } catch (failure: Exception) {
                                        error = failure.message ?: "请检查输入的金额区间"
                                    }
                                },
                                modifier = Modifier.weight(1f).testTag("应用筛选"),
                            )
                        }
                    }
                }

                FilterSheetPage.StartDate, FilterSheetPage.EndDate -> {
                    val isStart = page == FilterSheetPage.StartDate
                    val initialDate = (if (isStart) customStartDate else customEndDate) ?: today
                    FilterDatePickerBody(
                        label = if (isStart) "开始日期" else "结束日期",
                        initialDate = initialDate,
                        onClear = {
                            if (isStart) customStartDate = null else customEndDate = null
                            sheetPage = FilterSheetPage.Main
                        },
                        onConfirm = { picked ->
                            if (isStart) customStartDate = picked else customEndDate = picked
                            error = null
                            sheetPage = FilterSheetPage.Main
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterDatePickerBody(
    label: String,
    initialDate: LocalDate,
    onClear: () -> Unit,
    onConfirm: (LocalDate) -> Unit,
) {
    var year by rememberSaveable(label, initialDate) { mutableIntStateOf(initialDate.year.coerceIn(1900, 2100)) }
    var month by rememberSaveable(label, initialDate) { mutableIntStateOf(initialDate.monthValue.coerceIn(1, 12)) }
    var day by rememberSaveable(label, initialDate) {
        mutableIntStateOf(initialDate.dayOfMonth.coerceIn(1, YearMonth.of(initialDate.year.coerceIn(1900, 2100), initialDate.monthValue.coerceIn(1, 12)).lengthOfMonth()))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CountUiDefaults.CardInset, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CountNumberPicker(
                value = year,
                onValueChange = {
                    year = it
                    day = day.coerceAtMost(YearMonth.of(it, month).lengthOfMonth())
                },
                accessibilityLabel = "年份",
                modifier = Modifier.weight(1.4f).testTag("$label-年份"),
                range = 1900..2100,
                label = { it.toString() },
            )
            CountNumberPicker(
                value = month,
                onValueChange = {
                    month = it
                    day = day.coerceAtMost(YearMonth.of(year, it).lengthOfMonth())
                },
                accessibilityLabel = "月份",
                modifier = Modifier.weight(1f).testTag("$label-月份"),
                range = 1..12,
                wrapAround = true,
                label = { String.format(Locale.ROOT, "%02d", it) },
            )
            CountNumberPicker(
                value = day,
                onValueChange = { day = it.coerceIn(1, YearMonth.of(year, month).lengthOfMonth()) },
                accessibilityLabel = "日期",
                modifier = Modifier.weight(1f).testTag("$label-日期"),
                range = 1..YearMonth.of(year, month).lengthOfMonth(),
                wrapAround = true,
                label = { String.format(Locale.ROOT, "%02d", it) },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
        ) {
            TextButton(text = "不限", onClick = onClear, modifier = Modifier.weight(1f))
            Button(
                onClick = {
                    val safeYear = year.coerceIn(1900, 2100)
                    val safeMonth = month.coerceIn(1, 12)
                    val safeDay = day.coerceIn(1, YearMonth.of(safeYear, safeMonth).lengthOfMonth())
                    onConfirm(LocalDate.of(safeYear, safeMonth, safeDay))
                },
                colors = ButtonDefaults.buttonColorsPrimary(),
                modifier = Modifier.weight(1f),
            ) {
                Text("确认")
            }
        }
    }
}

@Composable
private fun FilterSection(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
        )
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryFilterGroup(
    title: String,
    categories: List<Category>,
    selectedIds: Set<Long>,
    onToggle: (Long) -> Unit,
) {
    if (categories.isEmpty()) return
    val parents = categories.filter { it.parentId == null }
    val childrenByParent = categories.filter { it.parentId != null }.groupBy { it.parentId!! }
    val orphanChildren = categories.filter { c -> c.parentId != null && parents.none { it.id == c.parentId } }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            parents.forEach { parent ->
                val parentSelected = parent.id in selectedIds
                SelectableFilterChip(
                    label = if (parent.archived) "${parent.name}（已停用）" else parent.name,
                    selected = parentSelected,
                    onClick = { onToggle(parent.id) },
                    modifier = Modifier.testTag("筛选分类-${parent.id}"),
                )
                childrenByParent[parent.id].orEmpty().forEach { child ->
                    val childSelected = child.id in selectedIds
                    SelectableFilterChip(
                        label = "${parent.name}/${child.name}" + if (child.archived) "（已停用）" else "",
                        selected = childSelected,
                        inheritedSelected = !childSelected && parentSelected,
                        onClick = { onToggle(child.id) },
                        modifier = Modifier.testTag("筛选分类-${child.id}"),
                    )
                }
            }
            orphanChildren.forEach { child ->
                SelectableFilterChip(
                    label = if (child.archived) "${child.name}（已停用）" else child.name,
                    selected = child.id in selectedIds,
                    onClick = { onToggle(child.id) },
                    modifier = Modifier.testTag("筛选分类-${child.id}"),
                )
            }
        }
    }
}

@Composable
internal fun SelectableFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    inheritedSelected: Boolean = false,
    enabled: Boolean = true,
) {
    val containerColor = when {
        selected -> MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
        inheritedSelected -> MiuixTheme.colorScheme.primary.copy(alpha = 0.08f)
        else -> MiuixTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when {
        selected -> MiuixTheme.colorScheme.primary
        inheritedSelected -> MiuixTheme.colorScheme.primary.copy(alpha = 0.85f)
        else -> MiuixTheme.colorScheme.onSurface
    }
    val border = when {
        selected -> BorderStroke(1.dp, MiuixTheme.colorScheme.primary)
        inheritedSelected -> BorderStroke(1.dp, MiuixTheme.colorScheme.primary.copy(alpha = 0.35f))
        else -> null
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        border = border,
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .alpha(if (enabled) 1f else 0.5f)
            .semantics {
                this.selected = selected || inheritedSelected
                stateDescription = when {
                    inheritedSelected -> "已随大类选中"
                    selected -> "已选中"
                    else -> "未选中"
                }
            }
            .toggleable(value = selected || inheritedSelected, enabled = enabled, role = Role.Checkbox) { onClick() },
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}
