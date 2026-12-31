package dev.count.ledger.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import dev.count.ledger.core.Money
import dev.count.ledger.data.CalendarDaySortOrder
import dev.count.ledger.data.CalendarDisplayMode
import dev.count.ledger.data.CalendarMonthSnapshot
import dev.count.ledger.data.ChineseLunarCalendar
import dev.count.ledger.data.DailyLedgerSummary
import dev.count.ledger.data.ExpenseProjection
import dev.count.ledger.data.TransactionSearchFilter
import dev.count.ledger.data.sortCalendarDayEntries
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassTabRow
import top.yukonga.miuix.kmp.glass.GlassTabRowDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Date
import top.yukonga.miuix.kmp.icon.symbol.Sort
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.text.rememberTextMeasurer

private val calendarEntryDateFormatter = DateTimeFormatter.ofPattern("MM-dd E", Locale.SIMPLIFIED_CHINESE)
private val weekdayLabels = listOf("日", "一", "二", "三", "四", "五", "六")
internal fun calendarWeekCount(month: YearMonth): Int {
    val firstDayOfMonth = month.atDay(1)
    // Sunday = 0, Monday = 1 ... Saturday = 6
    val leadingBlanks = firstDayOfMonth.dayOfWeek.value % 7
    val totalCells = leadingBlanks + month.lengthOfMonth()
    return (totalCells + 6) / 7
}

// Use the narrowest equal-weight cell so pixel rounding cannot clip the last digit.
internal fun calendarTotalsFit(widthPx: Int, columns: Int, widestPx: Int, gapPx: Int): Boolean =
    widestPx <= widthPx / columns - gapPx

internal fun interpolateCalendarPageHeightPx(
    currentPage: Int,
    currentPageOffsetFraction: Float,
    totalPages: Int,
    heightForPage: (Int) -> Int,
): Int {
    if (totalPages <= 0) return 0
    val maxPage = totalPages - 1
    val exactPage = (currentPage + currentPageOffsetFraction).coerceIn(0f, maxPage.toFloat())
    val leftPage = floor(exactPage).toInt().coerceIn(0, maxPage)
    val rightPage = ceil(exactPage).toInt().coerceIn(0, maxPage)
    val fraction = (exactPage - leftPage).coerceIn(0f, 1f)
    val leftHeight = heightForPage(leftPage)
    val rightHeight = heightForPage(rightPage)
    return (leftHeight + (rightHeight - leftHeight) * fraction).roundToInt()
}

@Composable
internal fun HomeCalendarEntryCard(
    today: LocalDate,
    todaySummary: DailyLedgerSummary?,
    onClick: () -> Unit,
) {
    val incomeColor = rememberIncomeColor()
    val expenseColor = rememberExpenseColor()
    val muted = MiuixTheme.colorScheme.onSurfaceVariantSummary

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .navTransitionSource(
                route = CountRoute.Calendar,
                containerColor = MiuixTheme.colorScheme.surfaceContainer,
                cornerRadius = CardDefaults.CornerRadius,
                sourceKey = "home-calendar-card",
            )
            .testTag("首页日历卡片"),
        insideMargin = PaddingValues(0.dp),
        showIndication = true,
        onClick = onClick,
    ) {
        BasicComponent(
            insideMargin = CountUiDefaults.RowPadding,
            startAction = {
                Surface(
                    color = MiuixTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Box(
                        modifier = Modifier.size(CountUiDefaults.AccountBadgeSize),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Symbol.Date.toImageVector(),
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(CountUiDefaults.AccountGlyphSize),
                        )
                    }
                }
            },
            endActions = { FormChoiceChevron() },
        ) {
            AdaptiveValueRow(
                labelPolicy = ValueRowLabel.KeepTogether,
                label = {
                    Column {
                        Text(
                            text = "账单日历",
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = today.format(calendarEntryDateFormatter),
                            style = MiuixTheme.textStyles.footnote1,
                            color = muted,
                        )
                    }
                },
                value = {
                    if (todaySummary != null && (todaySummary.hasIncome || todaySummary.hasExpense)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            if (todaySummary.hasIncome) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("收", style = MiuixTheme.textStyles.footnote1, color = muted)
                                    Text(
                                        text = todaySummary.incomeMinor?.let(Money::formatDisplay) ?: "溢出",
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = FontWeight.SemiBold,
                                        color = incomeColor,
                                    )
                                }
                            }
                            if (todaySummary.hasExpense) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("支", style = MiuixTheme.textStyles.footnote1, color = muted)
                                    Text(
                                        text = todaySummary.expenseMinor?.let(Money::formatDisplay) ?: "溢出",
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = FontWeight.SemiBold,
                                        color = expenseColor,
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = when {
                                todaySummary?.hasConflictExpense == true -> "含异常"
                                todaySummary?.hasPendingExpense == true -> "待结算 ${todaySummary.pendingCount} 笔"
                                else -> "今日无收支"
                            },
                            style = MiuixTheme.textStyles.footnote1,
                            color = muted,
                        )
                    }
                },
            )
        }
    }
}

@Composable
internal fun CalendarScreen(
    month: YearMonth,
    selectedDate: LocalDate,
    today: LocalDate,
    snapshot: CalendarMonthSnapshot,
    snapshotsByMonth: Map<YearMonth, CalendarMonthSnapshot?> = mapOf(month to snapshot),
    displayMode: CalendarDisplayMode,
    sortOrder: CalendarDaySortOrder,
    filter: TransactionSearchFilter,
    state: FoundationState,
    returnedExpenses: Map<Long, ExpenseProjection>,
    incomeContributions: Map<Long, Pair<Long, String?>>,
    onMonthChange: (YearMonth) -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onDisplayModeChange: (CalendarDisplayMode) -> Unit,
    onSortOrderChange: (CalendarDaySortOrder) -> Unit,
    onOpenTransaction: (Long) -> Unit,
    onResetFilter: () -> Unit,
) {
    val incomeColor = rememberIncomeColor()
    val expenseColor = rememberExpenseColor()
    val muted = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val daySummary = snapshot.daySummaries[selectedDate]
    val rawDayEntries = snapshot.entriesByDate[selectedDate].orEmpty()
    val sortedDayEntries = remember(rawDayEntries, sortOrder, returnedExpenses, incomeContributions) {
        sortCalendarDayEntries(rawDayEntries, sortOrder, returnedExpenses, incomeContributions)
    }
    val selectedLunar = remember(selectedDate) { ChineseLunarCalendar.resolve(selectedDate) }
    val hasActiveFilter = filter.copy(datePreset = dev.count.ledger.data.SearchDatePreset.ALL).isActive(amountsHidden = false)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .scrollEndHaptic()
            .overScrollVertical(onOffsetChanged = LocalCountOverscroll.current)
            .testTag("账单日历列表"), state = rememberPageListState(), overscrollEffect = null,
        contentPadding = secondaryContentPadding(extraBottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing),
    ) {
        item(key = "calendar-card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("日历月表卡片"),
                insideMargin = PaddingValues(0.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CountUiDefaults.CardInset, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val baseYear = 1900
                    val totalCalendarPages = (2100 - baseYear + 1) * 12
                    fun monthToPage(ym: YearMonth): Int =
                        ((ym.year - baseYear) * 12 + (ym.monthValue - 1)).coerceIn(0, totalCalendarPages - 1)
                    fun pageToMonth(page: Int): YearMonth =
                        YearMonth.of(baseYear + page / 12, (page % 12) + 1)
                    val pagerState = rememberPagerState(
                        initialPage = monthToPage(month),
                        pageCount = { totalCalendarPages },
                    )
                    val isPagerDragged by pagerState.interactionSource.collectIsDraggedAsState()
                    val currentMonthState by rememberUpdatedState(month)
                    var lastSyncedPage by remember { mutableIntStateOf(monthToPage(month)) }
                    var activeNavId by remember { mutableIntStateOf(0) }
                    var isAnimatingProgrammatically by remember { mutableStateOf(false) }
                    LaunchedEffect(month) {
                        val targetPage = monthToPage(month)
                        val fromPagerSync = targetPage == lastSyncedPage && pagerState.currentPage == targetPage
                        if (!isPagerDragged && !fromPagerSync &&
                            (pagerState.currentPage != targetPage || pagerState.currentPageOffsetFraction != 0f)
                        ) {
                            lastSyncedPage = targetPage
                            val navId = ++activeNavId
                            isAnimatingProgrammatically = true
                            try {
                                pagerState.animateScrollToPage(
                                    page = targetPage,
                                    animationSpec = PagerNavigationSpringSpec,
                                )
                            } finally {
                                if (activeNavId == navId) {
                                    isAnimatingProgrammatically = false
                                }
                            }
                        }
                    }
                    LaunchedEffect(pagerState) {
                        snapshotFlow {
                            pagerState.currentPage to isAnimatingProgrammatically
                        }.collect { (page, programmatic) ->
                            if (programmatic) return@collect
                            val pageMonth = pageToMonth(page)
                            if (pageMonth != currentMonthState) {
                                lastSyncedPage = page
                                onMonthChange(pageMonth)
                            }
                        }
                    }
                    MonthSwitcherBar(month = month, onMonth = onMonthChange)
                    SubcomposeLayout(modifier = Modifier.fillMaxWidth()) { constraints ->
                        val probeConstraints = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
                        // Measure the summary and grid together, including the optional pending row.
                        // A settled page is both endpoints, so measure each unique page just once.
                        val heights = mutableMapOf<Int, Int>()
                        val targetHeight = interpolateCalendarPageHeightPx(
                            pagerState.currentPage, pagerState.currentPageOffsetFraction, totalCalendarPages,
                        ) { page ->
                            heights.getOrPut(page) {
                                val ym = pageToMonth(page)
                                val data = snapshotsByMonth[ym]
                                subcompose("probe-$page") {
                                    CalendarMonthPageContent(
                                        month = ym, selectedDate = selectedDate, today = today,
                                        snapshot = data ?: CalendarMonthSnapshot(month = ym),
                                        isLoaded = data != null, displayMode = displayMode,
                                        incomeColor = incomeColor, expenseColor = expenseColor,
                                        onSelectDate = {}, forProbe = true,
                                    )
                                }.first().measure(probeConstraints).height
                            }
                        }.coerceIn(constraints.minHeight, constraints.maxHeight)

                        val pagerPlaceables = subcompose("pager") {
                            HorizontalPager(
                                state = pagerState,
                                beyondViewportPageCount = 1,
                                verticalAlignment = Alignment.Top,
                                flingBehavior = PagerDefaults.flingBehavior(
                                    state = pagerState,
                                    snapAnimationSpec = PagerNavigationSpringSpec,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clipToBounds()
                                    .testTag("日历月份分页"),
                            ) { page ->
                                val pageMonth = pageToMonth(page)
                                val cachedSnapshot = snapshotsByMonth[pageMonth]
                                val pageSnapshot = cachedSnapshot ?: CalendarMonthSnapshot(month = pageMonth)
                                val isPageLoaded = cachedSnapshot != null
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .wrapContentHeight(align = Alignment.Top, unbounded = true),
                                ) {
                                    CalendarMonthPageContent(
                                        month = pageMonth,
                                        selectedDate = selectedDate,
                                        today = today,
                                        snapshot = pageSnapshot,
                                        isLoaded = isPageLoaded,
                                        displayMode = displayMode,
                                        incomeColor = incomeColor,
                                        expenseColor = expenseColor,
                                        onSelectDate = onSelectDate,
                                    )
                                }
                            }
                        }.map { it.measure(constraints.copy(minHeight = targetHeight, maxHeight = targetHeight)) }

                        val width = pagerPlaceables.maxOfOrNull { it.width } ?: constraints.minWidth
                        val height = pagerPlaceables.maxOfOrNull { it.height } ?: targetHeight
                        layout(width, height) {
                            pagerPlaceables.forEach { it.placeRelative(0, 0) }
                        }
                    }
                }
            }
        }

        item(key = "mode-tabs") {
            GlassTabRow(
                tabs = CalendarDisplayMode.entries.map { it.label },
                selectedIndex = displayMode.ordinal,
                onSelect = { index ->
                    onDisplayModeChange(CalendarDisplayMode.entries[index])
                },
                backdrop = null,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("日历视图模式切换"),
                colors = GlassTabRowDefaults.primaryColors().copy(
                    selectedContentColor = MiuixTheme.colorScheme.onPrimary,
                ),
            )
        }

        if (hasActiveFilter) {
            item(key = "calendar-filter-hint") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(0.dp),
                ) {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "已启用账单筛选",
                        summary = "月度总览与日历格子仅统计符合筛选条件的账单",
                        endActions = {
                            Text(
                                text = "重置",
                                style = MiuixTheme.textStyles.body2,
                                fontWeight = FontWeight.Medium,
                                color = MiuixTheme.colorScheme.primary,
                            )
                        },
                        onClick = onResetFilter,
                        modifier = Modifier.testTag("日历重置筛选"),
                    )
                }
            }
        }

        item(key = "selected-day-header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = CountUiDefaults.CardInset, end = 4.dp, top = 4.dp)
                    .testTag("日历选中日标题"),
                horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val datePart = formatDailyGroupTitle(selectedDate, today)
                val lunarPart = selectedLunar?.let {
                    if (it.lunarDay == 1) it.monthLabel() else it.dayLabel()
                }
                AdaptiveValueRow(
                    modifier = Modifier.weight(1f),
                    labelPolicy = ValueRowLabel.KeepTogether,
                    label = {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = listOfNotNull(datePart, lunarPart).joinToString(" "),
                                style = MiuixTheme.textStyles.body2,
                                fontWeight = FontWeight.SemiBold,
                                color = muted,
                            )
                            if (daySummary?.hasPendingExpense == true) StatusHintPill("待结算")
                        }
                    },
                    value = {
                        val dayUnsettled = daySummary != null && !daySummary.hasExpense &&
                            (daySummary.hasPendingExpense || daySummary.hasConflictExpense)
                        if (daySummary != null && daySummary.hasAnyCashflow && !dayUnsettled) {
                            val surplus = daySummary.surplusMinor
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("结余", style = MiuixTheme.textStyles.footnote1, color = muted)
                                Text(
                                    text = surplus?.let(::formatSignedMinor) ?: "溢出",
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.Medium,
                                    color = when {
                                        surplus == null -> MiuixTheme.colorScheme.error
                                        surplus > 0L -> incomeColor
                                        surplus < 0L -> expenseColor
                                        else -> muted
                                    },
                                )
                            }
                        } else if (dayUnsettled && daySummary.hasIncome) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("结余", style = MiuixTheme.textStyles.footnote1, color = muted)
                                Text(
                                    text = "待确定",
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.Medium,
                                    color = muted,
                                )
                            }
                        } else if (daySummary?.hasConflictExpense == true) {
                            Text(
                                text = "含异常",
                                style = MiuixTheme.textStyles.footnote1,
                                color = muted,
                            )
                        }
                    },
                )
                Box(Modifier.testTag("日历排序菜单")) {
                    CountGlassMenu(
                        entry = DropdownEntry(
                            items = CalendarDaySortOrder.entries.map { order ->
                                DropdownItem(
                                    text = if (order == sortOrder) "✓ ${order.label}" else order.label,
                                    onClick = { onSortOrderChange(order) },
                                )
                            },
                        ),
                        inline = true,
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Symbol.Sort.toImageVector(),
                            contentDescription = "排序方式",
                            modifier = Modifier.size(20.dp),
                            tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        )
                    }
                }
            }
        }

        item(key = "selected-day-list") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("日历当日账单卡片"),
                insideMargin = PaddingValues(0.dp),
            ) {
                if (sortedDayEntries.isEmpty()) {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "当天暂无账单",
                        modifier = Modifier.padding(end = 72.dp),
                    )
                } else {
                    sortedDayEntries.forEachIndexed { index, entry ->
                        if (index > 0) {
                            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                        }
                        val txId = entry.transaction.id
                        val incomeInfo = incomeContributions[txId]
                        TransactionRow(
                            entry = entry,
                            state = state,
                            onClick = { onOpenTransaction(txId) },
                            expense = returnedExpenses[txId],
                            incomeContributionMinor = incomeInfo?.first,
                            incomeCategoryName = incomeInfo?.second,
                            expansionSource = true,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarMonthPageContent(
    month: YearMonth,
    selectedDate: LocalDate,
    today: LocalDate,
    snapshot: CalendarMonthSnapshot,
    isLoaded: Boolean,
    displayMode: CalendarDisplayMode,
    incomeColor: Color,
    expenseColor: Color,
    onSelectDate: (LocalDate) -> Unit,
    forProbe: Boolean = false,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (forProbe) Modifier.clearAndSetSemantics {} else Modifier),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CalendarMonthlySummaryStrip(
            snapshot = snapshot,
            incomeColor = incomeColor,
            expenseColor = expenseColor,
            forProbe = forProbe,
        )
        HorizontalDivider()
        CalendarMonthGrid(
            month = month,
            selectedDate = selectedDate,
            today = today,
            daySummaries = snapshot.daySummaries,
            isLoaded = isLoaded,
            displayMode = displayMode,
            incomeColor = incomeColor,
            expenseColor = expenseColor,
            onSelectDate = onSelectDate,
            forProbe = forProbe,
        )
    }
}

@Composable
private fun CalendarMonthlySummaryStrip(
    snapshot: CalendarMonthSnapshot,
    incomeColor: Color,
    expenseColor: Color,
    forProbe: Boolean = false,
) {
    val muted = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val surplus = snapshot.surplusMinor
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val unsettled = !snapshot.hasExpense && (snapshot.pendingCount > 0 || snapshot.hasConflictExpense)
        val totals = listOf(
            Triple("收入", snapshot.incomeMinor?.let(Money::formatDisplay) ?: "溢出", if (snapshot.hasIncome) incomeColor else muted),
            Triple("支出", if (unsettled) "待确定" else snapshot.expenseMinor?.let(Money::formatDisplay) ?: "溢出",
                if (snapshot.hasExpense) expenseColor else muted),
            Triple("结余", if (unsettled) "待确定" else surplus?.let(::formatSignedMinor) ?: "溢出", when {
                unsettled -> muted
                surplus == null -> MiuixTheme.colorScheme.error
                surplus > 0L -> incomeColor
                surplus < 0L -> expenseColor
                else -> muted
            }),
        )
        BoxWithConstraints(Modifier.fillMaxWidth().then(if (forProbe) Modifier else Modifier.testTag("日历月度汇总"))) {
            val measurer = rememberTextMeasurer()
            val labelStyle = MiuixTheme.textStyles.footnote1
            val valueStyle = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold)
            val widest = totals.maxOf { (label, value) ->
                measurer.measure("$label ", labelStyle).size.width + measurer.measure(value, valueStyle).size.width
            }
            val gapPx = with(LocalDensity.current) { CountUiDefaults.ListSpacing.roundToPx() }
            if (calendarTotalsFit(constraints.maxWidth, totals.size, widest, gapPx)) {
                Row(Modifier.fillMaxWidth()) {
                    totals.forEach { (label, value, color) ->
                        MonthlyStatCell(label, value, color, Modifier.weight(1f))
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    totals.forEach { (label, value, color) ->
                        AdaptiveValueRow(label = { Text(label, style = labelStyle, color = muted) },
                            value = { Text(value, style = valueStyle, color = color, textAlign = TextAlign.End) })
                    }
                }
            }
        }
        if (snapshot.pendingCount > 0) {
            val netText = snapshot.pendingNetMinor?.let(Money::formatDisplay) ?: "溢出"
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(PendingDotColor),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "${snapshot.pendingCount} 笔待结算 · $netText 未计入",
                    style = MiuixTheme.textStyles.footnote1,
                    color = muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics {
                        contentDescription = "${snapshot.pendingCount} 笔待结算，$netText 未计入，已从账户付出，尚未计入支出"
                    },
                )
            }
        }
    }
}

@Composable
private fun MonthlyStatCell(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$label ",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CalendarMonthGrid(
    month: YearMonth,
    selectedDate: LocalDate,
    today: LocalDate,
    daySummaries: Map<LocalDate, DailyLedgerSummary>,
    isLoaded: Boolean = true,
    displayMode: CalendarDisplayMode,
    incomeColor: Color,
    expenseColor: Color,
    onSelectDate: (LocalDate) -> Unit,
    forProbe: Boolean = false,
) {
    val firstDayOfMonth = month.atDay(1)
    // Sunday = 0, Monday = 1 ... Saturday = 6
    val leadingBlanks = firstDayOfMonth.dayOfWeek.value % 7
    val daysInMonth = month.lengthOfMonth()
    val weekCount = calendarWeekCount(month)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            weekdayLabels.forEach { label ->
                Text(
                    text = label,
                    modifier = Modifier.weight(1f),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                )
            }
        }

        for (week in 0 until weekCount) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (dayOfWeek in 0 until 7) {
                    val cellIndex = week * 7 + dayOfWeek
                    val dayNumber = cellIndex - leadingBlanks + 1
                    if (dayNumber !in 1..daysInMonth) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        val date = month.atDay(dayNumber)
                        CalendarDayCell(
                            date = date,
                            isSelected = date == selectedDate,
                            isToday = date == today,
                            summary = daySummaries[date],
                            isLoaded = isLoaded,
                            displayMode = displayMode,
                            incomeColor = incomeColor,
                            expenseColor = expenseColor,
                            onClick = { onSelectDate(date) },
                            modifier = Modifier.weight(1f),
                            forProbe = forProbe,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarDayCell(
    date: LocalDate,
    isSelected: Boolean,
    isToday: Boolean,
    summary: DailyLedgerSummary?,
    isLoaded: Boolean,
    displayMode: CalendarDisplayMode,
    incomeColor: Color,
    expenseColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    forProbe: Boolean = false,
) {
    val shape = RoundedCornerShape(10.dp)
    val primary = MiuixTheme.colorScheme.primary
    val muted = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val containerColor = when {
        isSelected -> MiuixTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        isToday -> MiuixTheme.colorScheme.primaryContainer.copy(alpha = 0.2f)
        else -> Color.Transparent
    }
    val borderModifier = if (isSelected) {
        Modifier.border(width = 1.5.dp, color = primary, shape = shape)
    } else {
        Modifier
    }
    val lunar = remember(date) { ChineseLunarCalendar.resolve(date) }

    Box(
        modifier = modifier
            .clip(shape)
            .background(containerColor)
            .then(borderModifier)
            .then(
                if (forProbe) {
                    Modifier
                } else {
                    Modifier
                        .clickable(onClick = onClick)
                        .semantics {
                            role = Role.Button
                            selected = isSelected
                            if (summary?.hasPendingExpense == true) {
                                stateDescription = "有待结算"
                            }
                        }
                        .testTag("日历格子-$date")
                },
            ),
    ) {
        if (summary?.hasPendingExpense == true) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 4.dp)
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(PendingDotColor),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
        Text(
            text = date.dayOfMonth.toString(),
            style = MiuixTheme.textStyles.body2,
            fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Medium,
            color = if (isSelected || isToday) primary else MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
        )

        Column(
            modifier = Modifier.heightIn(min = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val dayUnsettled = summary != null && !summary.hasExpense &&
                (summary.hasPendingExpense || summary.hasConflictExpense)
            val showIncome = summary != null && summary.hasIncome &&
                (displayMode == CalendarDisplayMode.BOTH || displayMode == CalendarDisplayMode.INCOME)
            val showExpense = summary != null && summary.hasExpense &&
                (displayMode == CalendarDisplayMode.BOTH || displayMode == CalendarDisplayMode.EXPENSE)
            val showSurplus = summary != null && (summary.hasAnyCashflow || dayUnsettled) &&
                displayMode == CalendarDisplayMode.SURPLUS

            when {
                showIncome || showExpense -> {
                    if (showIncome) {
                        CalendarMetricText(
                            text = summary.incomeMinor?.let(Money::formatDisplay) ?: "溢出",
                            color = incomeColor,
                        )
                    }
                    if (showExpense) {
                        CalendarMetricText(
                            text = summary.expenseMinor?.let(Money::formatDisplay) ?: "溢出",
                            color = expenseColor,
                        )
                    }
                }
                showSurplus -> {
                    if (dayUnsettled) {
                        CalendarMetricText(
                            text = "待确定",
                            color = muted,
                        )
                    } else {
                        val surplus = summary.surplusMinor
                        CalendarMetricText(
                            text = surplus?.let(::formatSignedMinor) ?: "溢出",
                            color = when {
                                surplus == null -> MiuixTheme.colorScheme.error
                                surplus > 0L -> incomeColor
                                surplus < 0L -> expenseColor
                                else -> muted
                            },
                        )
                    }
                }
                else -> if (isLoaded) {
                    val (subtitle, accented) = lunar?.gridSubtitle() ?: ("" to false)
                    Text(
                        text = subtitle,
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        color = if (accented) primary else muted,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun CalendarMetricText(
    text: String,
    color: Color,
) {
    Text(
        text = text,
        fontSize = 9.sp,
        lineHeight = 11.sp,
        letterSpacing = (-0.2).sp,
        fontWeight = FontWeight.Medium,
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
    )
}

private fun formatSignedMinor(value: Long): String = when {
    value > 0L -> "+${Money.formatDisplay(value)}"
    else -> Money.formatDisplay(value)
}
