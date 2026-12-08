package dev.count.ledger.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private val calendarEntryDateFormatter = DateTimeFormatter.ofPattern("MM-dd E", Locale.SIMPLIFIED_CHINESE)
private val weekdayLabels = listOf("日", "一", "二", "三", "四", "五", "六")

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
            endActions = {
                if (todaySummary != null && (todaySummary.hasIncome || todaySummary.hasExpense)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (todaySummary.hasIncome) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("收", style = MiuixTheme.textStyles.footnote1, color = muted)
                                Text(
                                    text = todaySummary.incomeMinor?.let(Money::format) ?: "溢出",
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
                                    text = todaySummary.expenseMinor?.let(Money::format) ?: "溢出",
                                    style = MiuixTheme.textStyles.body2,
                                    fontWeight = FontWeight.SemiBold,
                                    color = expenseColor,
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = if (todaySummary?.hasConflictExpense == true) "含异常" else "今日无收支",
                        style = MiuixTheme.textStyles.footnote1,
                        color = muted,
                    )
                }
                FormChoiceChevron()
            },
        ) {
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
            .overScrollVertical()
            .testTag("账单日历列表"),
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
                    val totalCalendarPages = 2400
                    fun monthToPage(ym: YearMonth): Int =
                        ((ym.year - baseYear) * 12 + (ym.monthValue - 1)).coerceIn(0, totalCalendarPages - 1)
                    fun pageToMonth(page: Int): YearMonth =
                        YearMonth.of(baseYear + page / 12, (page % 12) + 1)
                    val pagerState = rememberPagerState(
                        initialPage = monthToPage(month),
                        pageCount = { totalCalendarPages },
                    )
                    val currentMonthState by rememberUpdatedState(month)
                    LaunchedEffect(month) {
                        val targetPage = monthToPage(month)
                        if (pagerState.currentPage != targetPage && !pagerState.isScrollInProgress) {
                            pagerState.animateScrollToPage(targetPage)
                        }
                    }
                    LaunchedEffect(pagerState) {
                        snapshotFlow { pagerState.currentPage }.collect { page ->
                            val pageMonth = pageToMonth(page)
                            if (pageMonth != currentMonthState) {
                                onMonthChange(pageMonth)
                            }
                        }
                    }
                    val liveMonth = pageToMonth(pagerState.currentPage)
                    MonthSwitcherBar(month = liveMonth, onMonth = onMonthChange)
                    HorizontalPager(
                        state = pagerState,
                        beyondViewportPageCount = 1,
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth().testTag("日历月份分页"),
                    ) { page ->
                        val pageMonth = pageToMonth(page)
                        val cachedSnapshot = snapshotsByMonth[pageMonth]
                        val pageSnapshot = cachedSnapshot ?: CalendarMonthSnapshot(month = pageMonth)
                        val isPageLoaded = cachedSnapshot != null
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CalendarMonthlySummaryStrip(
                                snapshot = pageSnapshot,
                                incomeColor = incomeColor,
                                expenseColor = expenseColor,
                            )
                            HorizontalDivider()
                            CalendarMonthGrid(
                                month = pageMonth,
                                selectedDate = selectedDate,
                                today = today,
                                daySummaries = pageSnapshot.daySummaries,
                                isLoaded = isPageLoaded,
                                displayMode = displayMode,
                                incomeColor = incomeColor,
                                expenseColor = expenseColor,
                                onSelectDate = onSelectDate,
                            )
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
                    .padding(top = 4.dp)
                    .testTag("日历选中日标题"),
                horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val datePart = formatDailyGroupTitle(selectedDate, today)
                val lunarPart = selectedLunar?.let {
                    if (it.lunarDay == 1) it.monthLabel() else it.dayLabel()
                }
                Text(
                    text = listOfNotNull(datePart, lunarPart).joinToString(" "),
                    modifier = Modifier.weight(1f),
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (daySummary != null && daySummary.hasAnyCashflow) {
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
                } else if (daySummary?.hasConflictExpense == true) {
                    Text(
                        text = "含异常",
                        style = MiuixTheme.textStyles.footnote1,
                        color = muted,
                    )
                }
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
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Symbol.Sort1.toImageVector(),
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
                        summary = "点击右下角 + 可快速补记这一天的账单。",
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
private fun CalendarMonthlySummaryStrip(
    snapshot: CalendarMonthSnapshot,
    incomeColor: Color,
    expenseColor: Color,
) {
    val muted = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val surplus = snapshot.surplusMinor
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("日历月度汇总"),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MonthlyStatCell(
            label = "收入",
            value = snapshot.incomeMinor?.let(Money::format) ?: "溢出",
            valueColor = if (snapshot.hasIncome) incomeColor else muted,
            modifier = Modifier.weight(1f),
        )
        MonthlyStatCell(
            label = "支出",
            value = snapshot.expenseMinor?.let(Money::format) ?: "溢出",
            valueColor = if (snapshot.hasExpense) expenseColor else muted,
            modifier = Modifier.weight(1f),
        )
        MonthlyStatCell(
            label = "结余",
            value = surplus?.let(::formatSignedMinor) ?: "溢出",
            valueColor = when {
                surplus == null -> MiuixTheme.colorScheme.error
                surplus > 0L -> incomeColor
                surplus < 0L -> expenseColor
                else -> muted
            },
            modifier = Modifier.weight(1f),
        )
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
) {
    val firstDayOfMonth = month.atDay(1)
    // Sunday = 0, Monday = 1 ... Saturday = 6
    val leadingBlanks = firstDayOfMonth.dayOfWeek.value % 7
    val daysInMonth = month.lengthOfMonth()
    val totalCells = leadingBlanks + daysInMonth
    val weekCount = (totalCells + 6) / 7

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
    isLoaded: Boolean = true,
    displayMode: CalendarDisplayMode,
    incomeColor: Color,
    expenseColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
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

    Column(
        modifier = modifier
            .clip(shape)
            .background(containerColor)
            .then(borderModifier)
            .clickable(onClick = onClick)
            .semantics {
                role = Role.Button
                selected = isSelected
            }
            .padding(horizontal = 2.dp, vertical = 5.dp)
            .testTag("日历格子-$date"),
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
            modifier = Modifier.height(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val showIncome = summary != null && summary.hasIncome &&
                (displayMode == CalendarDisplayMode.BOTH || displayMode == CalendarDisplayMode.INCOME)
            val showExpense = summary != null && summary.hasExpense &&
                (displayMode == CalendarDisplayMode.BOTH || displayMode == CalendarDisplayMode.EXPENSE)
            val showSurplus = summary != null && summary.hasAnyCashflow &&
                displayMode == CalendarDisplayMode.SURPLUS

            when {
                showIncome || showExpense -> {
                    if (showIncome) {
                        CalendarMetricText(
                            text = summary.incomeMinor?.let(Money::format) ?: "溢出",
                            color = incomeColor,
                        )
                    }
                    if (showExpense) {
                        CalendarMetricText(
                            text = summary.expenseMinor?.let(Money::format) ?: "溢出",
                            color = expenseColor,
                        )
                    }
                }
                showSurplus -> {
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
    value > 0L -> "+${Money.format(value)}"
    else -> Money.format(value)
}
