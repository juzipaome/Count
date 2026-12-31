package dev.count.ledger.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.count.ledger.core.Money
import dev.count.ledger.data.Category
import dev.count.ledger.data.CategoryRank
import dev.count.ledger.data.CategoryTrendSeries
import dev.count.ledger.data.LedgerEntrySummary
import dev.count.ledger.data.MonthStatisticDetails
import dev.count.ledger.data.MonthlyTrendPoint
import dev.count.ledger.data.OTHER_SHARE_CATEGORY_ID
import dev.count.ledger.data.ShareSlice
import dev.count.ledger.data.StatisticsPeriod
import dev.count.ledger.data.StatisticsSixMonthTrend
import dev.count.ledger.data.StatisticsSummary
import dev.count.ledger.data.SubcategoryRank
import dev.count.ledger.data.periodTrendMonths
import dev.count.ledger.data.rootCategoryIdFor
import dev.count.ledger.data.subcategoryRanking
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.sqrt
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.GlassTabRow
import top.yukonga.miuix.kmp.glass.GlassTabRowDefaults
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ai
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

// Component composition follows Miuix v0.9.5-beta01 GlassTabRow/GlassBottomSheet/NumberPicker APIs and official examples.
// Copyright 2025, compose-miuix-ui contributors. SPDX-License-Identifier: Apache-2.0

internal data class CubicSegment(
    val start: Offset,
    val control1: Offset,
    val control2: Offset,
    val end: Offset,
)

/**
 * Fritsch-Carlson monotone cubic Hermite interpolation converted to cubic Bezier segments.
 * Ensures smooth transitions without overshooting or introducing extra peaks/valleys between months.
 */
internal fun computeMonotoneCubicSegments(points: List<Offset>): List<CubicSegment> {
    if (points.size < 2) return emptyList()
    val n = points.size
    val dx = FloatArray(n - 1)
    val dy = FloatArray(n - 1)
    val slopes = FloatArray(n - 1)
    for (i in 0 until n - 1) {
        dx[i] = points[i + 1].x - points[i].x
        dy[i] = points[i + 1].y - points[i].y
        slopes[i] = if (dx[i] > 1e-6f) dy[i] / dx[i] else 0f
    }
    val tangents = FloatArray(n)
    tangents[0] = slopes[0]
    tangents[n - 1] = slopes[n - 2]
    for (i in 1 until n - 1) {
        val prev = slopes[i - 1]
        val next = slopes[i]
        tangents[i] = if (prev * next <= 0f) 0f else (prev + next) / 2f
    }
    for (i in 0 until n - 1) {
        val s = slopes[i]
        if (abs(s) < 1e-6f) {
            tangents[i] = 0f
            tangents[i + 1] = 0f
        } else {
            val a = tangents[i] / s
            val b = tangents[i + 1] / s
            val hypot2 = a * a + b * b
            if (hypot2 > 9f) {
                val tau = 3f / sqrt(hypot2)
                tangents[i] = tau * a * s
                tangents[i + 1] = tau * b * s
            }
        }
    }
    return (0 until n - 1).map { i ->
        val thirdDx = dx[i] / 3f
        CubicSegment(
            start = points[i],
            control1 = Offset(points[i].x + thirdDx, points[i].y + tangents[i] * thirdDx),
            control2 = Offset(points[i + 1].x - thirdDx, points[i + 1].y - tangents[i + 1] * thirdDx),
            end = points[i + 1],
        )
    }
}

private fun buildCurvePath(points: List<Offset>, segments: List<CubicSegment>): Path = Path().apply {
    if (points.isEmpty()) return@apply
    moveTo(points.first().x, points.first().y)
    segments.forEach { seg ->
        cubicTo(seg.control1.x, seg.control1.y, seg.control2.x, seg.control2.y, seg.end.x, seg.end.y)
    }
}

private fun buildFillPath(points: List<Offset>, segments: List<CubicSegment>, baselineY: Float): Path = Path().apply {
    if (points.size < 2) return@apply
    moveTo(points.first().x, points.first().y)
    segments.forEach { seg ->
        cubicTo(seg.control1.x, seg.control1.y, seg.control2.x, seg.control2.y, seg.end.x, seg.end.y)
    }
    lineTo(points.last().x, baselineY)
    lineTo(points.first().x, baselineY)
    close()
}

private fun nicePositiveCeiling(maxMinor: Long): Long {
    if (maxMinor <= 0L) return 100L
    var unit = 100L
    while (unit <= maxMinor / 10L) unit *= 10L
    for (multiple in listOf(1L, 2L, 5L, 10L)) {
        if (unit <= Long.MAX_VALUE / multiple && unit * multiple >= maxMinor) return unit * multiple
    }
    return maxMinor
}

@Composable
internal fun MonthSwitcherBar(
    month: YearMonth,
    onMonth: (YearMonth) -> Unit,
    modifier: Modifier = Modifier,
) {
    val minMonth = remember { YearMonth.of(1900, 1) }
    val maxMonth = remember { YearMonth.of(2100, 12) }
    var open by rememberSaveable { mutableStateOf(false) }
    var pickerYear by rememberSaveable { mutableIntStateOf(month.year) }
    var pickerMonth by rememberSaveable { mutableIntStateOf(month.monthValue) }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CountGlassIconButton(
            onClick = { if (month > minMonth) onMonth(month.minusMonths(1)) },
            enabled = month > minMonth,
            size = 40.dp,
            modifier = Modifier.testTag("上一个月"),
        ) {
            Icon(
                MiuixIcons.Symbol.ChevronBackward.toImageVector(),
                contentDescription = "上一个月",
                modifier = Modifier.size(18.dp).mirrorInRtl(),
            )
        }
        Surface(
            onClick = {
                pickerYear = month.year
                pickerMonth = month.monthValue
                open = true
            },
            shape = RoundedCornerShape(50),
            color = MiuixTheme.colorScheme.surfaceContainer,
            modifier = Modifier.testTag("统计月份"),
        ) {
            Text(
                text = "${month.year}年${month.monthValue}月",
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 9.dp),
            )
        }
        CountGlassIconButton(
            onClick = { if (month < maxMonth) onMonth(month.plusMonths(1)) },
            enabled = month < maxMonth,
            size = 40.dp,
            modifier = Modifier.testTag("下一个月"),
        ) {
            Icon(
                MiuixIcons.Symbol.ChevronForward.toImageVector(),
                contentDescription = "下一个月",
                modifier = Modifier.size(18.dp).mirrorInRtl(),
            )
        }
    }

    CountGlassBottomSheet(
        show = open,
        title = "选择年月",
        onDismissRequest = { open = false },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.CardInset),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CountNumberPicker(
                    value = pickerYear,
                    onValueChange = { pickerYear = it },
                    accessibilityLabel = "年份",
                    modifier = Modifier.weight(1.3f).testTag("统计月份-年份"),
                    range = 1900..2100,
                    label = { "${it}年" },
                )
                CountNumberPicker(
                    value = pickerMonth,
                    onValueChange = { pickerMonth = it },
                    accessibilityLabel = "月份",
                    modifier = Modifier.weight(1f).testTag("统计月份-月份"),
                    range = 1..12,
                    wrapAround = true,
                    label = { "${it}月" },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
            ) {
                TextButton(
                    text = "取消",
                    onClick = { open = false },
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        onMonth(YearMonth.of(pickerYear, pickerMonth))
                        open = false
                    },
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("确认")
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
internal fun StatisticsPeriodWheels(
    pickerYear: Int,
    pickerMonth: Int,
    onYearChange: (Int) -> Unit,
    onMonthChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CountNumberPicker(
            value = pickerYear,
            onValueChange = onYearChange,
            accessibilityLabel = "年份",
            modifier = Modifier.weight(1.3f).testTag("统计月份-年份"),
            range = StatisticsPeriod.MIN_STATISTICS_YEAR..StatisticsPeriod.MAX_STATISTICS_YEAR,
            label = { "${it}年" },
        )
        CountNumberPicker(
            value = pickerMonth,
            onValueChange = onMonthChange,
            accessibilityLabel = "月份",
            modifier = Modifier.weight(1f).testTag("统计月份-月份"),
            range = 0..12,
            wrapAround = true,
            label = { if (it == 0) "全年" else "${it}月" },
        )
    }
}

@Composable
internal fun PeriodSwitcherBar(
    period: StatisticsPeriod,
    onPeriod: (StatisticsPeriod) -> Unit,
    modifier: Modifier = Modifier,
) {
    val canGoPrev = when (period) {
        is StatisticsPeriod.Month -> period.yearMonth > StatisticsPeriod.MIN_MONTH
        is StatisticsPeriod.Year -> period.year > StatisticsPeriod.MIN_STATISTICS_YEAR
    }
    val canGoNext = when (period) {
        is StatisticsPeriod.Month -> period.yearMonth < StatisticsPeriod.MAX_MONTH
        is StatisticsPeriod.Year -> period.year < StatisticsPeriod.MAX_STATISTICS_YEAR
    }
    val prevTag = if (period.isYear) "上一年" else "上一个月"
    val nextTag = if (period.isYear) "下一年" else "下一个月"

    var open by rememberSaveable { mutableStateOf(false) }
    var pickerYear by rememberSaveable { mutableIntStateOf(period.year) }
    var pickerMonth by rememberSaveable {
        mutableIntStateOf(
            when (period) {
                is StatisticsPeriod.Month -> period.yearMonth.monthValue
                is StatisticsPeriod.Year -> 0
            },
        )
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CountGlassIconButton(
            onClick = {
                if (canGoPrev) {
                    val target = when (period) {
                        is StatisticsPeriod.Month -> StatisticsPeriod.Month(period.yearMonth.minusMonths(1))
                        is StatisticsPeriod.Year -> StatisticsPeriod.Year(period.year - 1)
                    }
                    onPeriod(target)
                }
            },
            enabled = canGoPrev,
            size = 40.dp,
            modifier = Modifier.testTag(prevTag),
        ) {
            Icon(
                MiuixIcons.Symbol.ChevronBackward.toImageVector(),
                contentDescription = prevTag,
                modifier = Modifier.size(18.dp).mirrorInRtl(),
            )
        }
        Surface(
            onClick = {
                pickerYear = period.year
                pickerMonth = when (period) {
                    is StatisticsPeriod.Month -> period.yearMonth.monthValue
                    is StatisticsPeriod.Year -> 0
                }
                open = true
            },
            shape = RoundedCornerShape(50),
            color = MiuixTheme.colorScheme.surfaceContainer,
            modifier = Modifier.testTag("统计月份"),
        ) {
            Text(
                text = period.displayLabel,
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 9.dp),
            )
        }
        CountGlassIconButton(
            onClick = {
                if (canGoNext) {
                    val target = when (period) {
                        is StatisticsPeriod.Month -> StatisticsPeriod.Month(period.yearMonth.plusMonths(1))
                        is StatisticsPeriod.Year -> StatisticsPeriod.Year(period.year + 1)
                    }
                    onPeriod(target)
                }
            },
            enabled = canGoNext,
            size = 40.dp,
            modifier = Modifier.testTag(nextTag),
        ) {
            Icon(
                MiuixIcons.Symbol.ChevronForward.toImageVector(),
                contentDescription = nextTag,
                modifier = Modifier.size(18.dp).mirrorInRtl(),
            )
        }
    }

    CountGlassBottomSheet(
        show = open,
        title = "选择统计周期",
        onDismissRequest = { open = false },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.CardInset),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatisticsPeriodWheels(pickerYear, pickerMonth, { pickerYear = it }, { pickerMonth = it })
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
            ) {
                TextButton(
                    text = "取消",
                    onClick = { open = false },
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        val selected = if (pickerMonth == 0) {
                            StatisticsPeriod.Year(pickerYear)
                        } else {
                            StatisticsPeriod.Month(YearMonth.of(pickerYear, pickerMonth))
                        }
                        onPeriod(selected)
                        open = false
                    },
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("确认")
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
internal fun StatisticsHomeContent(
    period: StatisticsPeriod,
    summaryReport: StatisticsReport,
    trendReport: StatisticsSixMonthTrendReport,
    state: FoundationState,
    onPeriod: (StatisticsPeriod) -> Unit,
    onOpenMonthlyExpense: () -> Unit,
    onOpenExpenseTrend: () -> Unit,
    onOpenMonthlyIncome: () -> Unit,
    onOpenIncomeTrend: () -> Unit,
    onOpenSurplusTrend: () -> Unit,
) {
    val summary = summaryReport.value?.takeIf { summaryReport.period == period }
    val summaryError = summaryReport.error?.takeIf { summaryReport.period == period }
    val trend = trendReport.value?.takeIf { trendReport.period == period }
    val trendError = trendReport.error?.takeIf { trendReport.period == period }
    val expenseColor = rememberExpenseColor()
    val incomeColor = rememberIncomeColor()
    val fallbackMonths = remember(period) { periodTrendMonths(period) }

    val expenseUnsettledOnly = summary != null &&
        summary.expenseBillCount == 0L &&
        (summary.pendingCount > 0L || summary.conflictCount > 0L)
    val emptyTrendText = if (period.isYear) "全年暂无记录" else "近 6 个月暂无记录"
    val expenseTrendHasConfirmed = trend?.points?.any { it.expenseBillCount > 0L } == true
    val expenseTrendHasUnsettled = trend?.points?.any {
        it.expensePendingCount > 0L || it.expenseConflictCount > 0L
    } == true
    val incomeTrendHasRecords = trend?.points?.any { it.incomeBillCount > 0L } ?: false
    val surplusTrendHasRecords = trend?.points?.any {
        it.expenseBillCount > 0L || it.expensePendingCount > 0L || it.expenseConflictCount > 0L || it.incomeBillCount > 0L
    } ?: false

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PeriodSwitcherBar(period = period, onPeriod = onPeriod)

        // 1. 支出区块（当期已确定支出 + 待结算单列 + Top3 分类排行预览 + 逐月支出曲线）
        StatisticsDirectionOverviewCard(
            directionTitle = "支出",
            trendTitle = if (period.isYear) "全年逐月支出" else "逐月支出",
            amountMinor = summary?.confirmedPersonal,
            ranks = summary?.ranks.orEmpty(),
            trendPoints = trend?.points?.map { it.month to it.expenseMinor }
                ?: fallbackMonths.map { it to 0L },
            trendHasRecords = expenseTrendHasConfirmed,
            emptyTrendText = if (expenseTrendHasUnsettled) "暂无已确定支出" else emptyTrendText,
            pendingCount = summary?.pendingCount ?: 0L,
            pendingNetMinor = summary?.pendingNetMinor ?: 0L,
            unsettledOnly = expenseUnsettledOnly,
            conflictCount = summary?.conflictCount ?: 0L,
            summaryLoaded = summary != null,
            summaryError = summaryError,
            trendLoaded = trend != null,
            trendError = trendError,
            accentColor = expenseColor,
            state = state,
            cardTag = "统计首页-支出卡片",
            overviewTag = "统计首页-支出入口",
            trendTag = "统计首页-逐月支出入口",
            emptyPreviewText = when {
                expenseUnsettledOnly || (summary?.expenseBillCount ?: 0L) > 0L -> null
                period.isYear -> "本年暂无支出"
                else -> "本月暂无支出"
            },
            onOpenMonthlyDetail = onOpenMonthlyExpense,
            onOpenTrendDetail = onOpenExpenseTrend,
            monthlyRoute = CountRoute.StatisticsMonthly("EXPENSE", period.routeKey),
            trendRoute = CountRoute.StatisticsTrend("EXPENSE", period.routeKey),
        )

        // 2. 收入区块（与支出对称）
        StatisticsDirectionOverviewCard(
            directionTitle = "收入",
            trendTitle = if (period.isYear) "全年逐月收入" else "逐月收入",
            amountMinor = summary?.ordinaryIncome,
            ranks = summary?.incomeRanks.orEmpty(),
            trendPoints = trend?.points?.map { it.month to it.incomeMinor }
                ?: fallbackMonths.map { it to 0L },
            trendHasRecords = incomeTrendHasRecords,
            emptyTrendText = emptyTrendText,
            pendingCount = 0L,
            conflictCount = 0L,
            summaryLoaded = summary != null,
            summaryError = summaryError,
            trendLoaded = trend != null,
            trendError = trendError,
            accentColor = incomeColor,
            state = state,
            cardTag = "统计首页-收入卡片",
            overviewTag = "统计首页-收入入口",
            trendTag = "统计首页-逐月收入入口",
            emptyPreviewText = if (period.isYear) "本年暂无收入" else "本月暂无收入",
            onOpenMonthlyDetail = onOpenMonthlyIncome,
            onOpenTrendDetail = onOpenIncomeTrend,
            monthlyRoute = CountRoute.StatisticsMonthly("INCOME", period.routeKey),
            trendRoute = CountRoute.StatisticsTrend("INCOME", period.routeKey),
        )

        // 3. 收支差区块（整块点击进逐月收支详情）
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .navTransitionSource(
                    route = CountRoute.StatisticsTrend("SURPLUS", period.routeKey),
                    containerColor = MiuixTheme.colorScheme.surfaceContainer,
                    cornerRadius = CardDefaults.CornerRadius,
                    sourceKey = "stats-trend-surplus",
                )
                .testTag("统计首页-收支差卡片"),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenSurplusTrend)
                    .semantics { role = Role.Button }
                    .testTag("统计首页-收支差入口")
                    .padding(horizontal = CountUiDefaults.CardInset, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "收支差",
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if ((summary?.pendingCount ?: 0L) > 0L) {
                        StatusHintPill("待结算 · 未计入")
                    }
                    Spacer(Modifier.weight(1f))
                    SmallTrailingChevron()
                }
                when {
                    summaryError != null -> Text(
                        text = summaryError,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.error,
                    )
                    summary == null -> Text(
                        text = "读取中",
                        style = MiuixTheme.textStyles.title2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    expenseUnsettledOnly -> Text(
                        text = "待确定",
                        style = MiuixTheme.textStyles.title2,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.testTag("统计首页-收支差金额"),
                    )
                    else -> SurplusStatusHeadline(
                        surplusMinor = summary.surplusMinor,
                        state = state,
                        incomeColor = incomeColor,
                        expenseColor = expenseColor,
                    )
                }
                when {
                    trendError != null -> Text(
                        text = trendError,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.error,
                    )
                    trend != null && !surplusTrendHasRecords -> Text(
                        text = emptyTrendText,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    else -> SixMonthSurplusCurveChart(
                        points = trend?.points?.map { it.month to it.surplusMinor }
                            ?: fallbackMonths.map { it to 0L },
                        detailed = false,
                        state = state,
                        chartHeight = 68.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatisticsDirectionOverviewCard(
    directionTitle: String,
    trendTitle: String,
    amountMinor: Long?,
    ranks: List<CategoryRank>,
    trendPoints: List<Pair<YearMonth, Long>>,
    trendHasRecords: Boolean,
    emptyTrendText: String,
    pendingCount: Long,
    pendingNetMinor: Long = 0L,
    unsettledOnly: Boolean = false,
    conflictCount: Long,
    summaryLoaded: Boolean,
    summaryError: String?,
    trendLoaded: Boolean,
    trendError: String?,
    accentColor: Color,
    state: FoundationState,
    cardTag: String,
    overviewTag: String,
    trendTag: String,
    emptyPreviewText: String?,
    onOpenMonthlyDetail: () -> Unit,
    onOpenTrendDetail: () -> Unit,
    monthlyRoute: CountRoute,
    trendRoute: CountRoute,
) {
    Card(
        modifier = Modifier.fillMaxWidth().testTag(cardTag),
        insideMargin = PaddingValues(0.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navTransitionSource(
                    route = monthlyRoute,
                    containerColor = MiuixTheme.colorScheme.surfaceContainer,
                    sourceKey = "stats-monthly-$directionTitle",
                )
                .clickable(onClick = onOpenMonthlyDetail)
                .semantics { role = Role.Button }
                .testTag(overviewTag)
                .padding(horizontal = CountUiDefaults.CardInset, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = directionTitle,
                    style = MiuixTheme.textStyles.title4,
                    fontWeight = FontWeight.SemiBold,
                )
                if (conflictCount > 0L) StatusHintPill("含关联异常 $conflictCount 笔", isError = true)
                Spacer(Modifier.weight(1f))
                SmallTrailingChevron()
            }
            when {
                summaryError != null -> Text(
                    text = summaryError,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.error,
                )
                !summaryLoaded || amountMinor == null -> Text(
                    text = "读取中",
                    style = MiuixTheme.textStyles.title2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                else -> {
                    Text(
                        text = if (unsettledOnly) "待确定" else statisticAmount(amountMinor, state),
                        style = MiuixTheme.textStyles.title2,
                        fontWeight = FontWeight.SemiBold,
                        color = when {
                            unsettledOnly -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                            amountMinor == 0L -> MiuixTheme.colorScheme.onSurface
                            else -> accentColor
                        },
                        modifier = Modifier.testTag("统计首页-${directionTitle}总额"),
                    )
                    if (pendingCount > 0L) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(PendingDotColor),
                            )
                            Text(
                                text = "${pendingCount} 笔待结算 · ${statisticAmount(pendingNetMinor, state)} 未计入",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.semantics {
                                    contentDescription = "${pendingCount} 笔待结算，${statisticAmount(pendingNetMinor, state)} 未计入，已从账户付出，尚未计入支出"
                                },
                            )
                        }
                    }
                    val topThree = ranks.take(3)
                    if (topThree.isEmpty()) {
                        if (emptyPreviewText != null) Text(
                            text = emptyPreviewText,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    } else {
                        val periodTotal = amountMinor.takeIf { it > 0L } ?: 0L
                        val amountStyle = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium)
                        val textMeasurer = rememberTextMeasurer()
                        val density = LocalDensity.current
                        val nameStyle = MiuixTheme.textStyles.footnote1
                        val nameWidth = remember(topThree, nameStyle, density) {
                            val maxPx = topThree.maxOf { textMeasurer.measure(it.name, nameStyle).size.width }
                            with(density) { (maxPx.toDp() + 2.dp).coerceAtLeast(68.dp) }
                        }
                        val amountMinWidth = remember(topThree, amountStyle, density) {
                            val maxPx = topThree.maxOfOrNull { rank ->
                                textMeasurer.measure(statisticAmount(rank.amountMinor, state), amountStyle).size.width
                            } ?: 0
                            with(density) { maxPx.toDp() + 2.dp }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            topThree.forEach { rank ->
                                HomeCategoryPreviewRow(
                                    rank = rank,
                                    totalAmount = periodTotal,
                                    accentColor = accentColor,
                                    state = state,
                                    amountMinWidth = amountMinWidth,
                                    nameWidth = nameWidth,
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navTransitionSource(
                    route = trendRoute,
                    containerColor = MiuixTheme.colorScheme.surfaceContainer,
                    sourceKey = "stats-trend-$directionTitle",
                )
                .clickable(onClick = onOpenTrendDetail)
                .semantics { role = Role.Button }
                .testTag(trendTag)
                .padding(horizontal = CountUiDefaults.CardInset, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val maxTrend = trendPoints.maxOfOrNull { it.second } ?: 0L
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AdaptiveValueRow(
                    modifier = Modifier.weight(1f),
                    labelPolicy = ValueRowLabel.KeepTogether,
                    label = {
                        Text(trendTitle, style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Medium)
                    },
                    value = {
                        if (trendLoaded && trendError == null && trendHasRecords && maxTrend > 0L) {
                            Text(
                                text = "最高 ${Money.formatDisplay(maxTrend)}",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                textAlign = TextAlign.End,
                            )
                        }
                    },
                )
                SmallTrailingChevron()
            }
            when {
                trendError != null -> Text(
                    text = trendError,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.error,
                )
                trendLoaded && !trendHasRecords -> Text(
                    text = emptyTrendText,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                trendLoaded && maxTrend == 0L -> Text(
                    text = "各月净额均为 0.00",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                else -> SixMonthSingleCurveChart(
                    points = trendPoints,
                    lineColor = accentColor,
                    detailed = false,
                    state = state,
                    chartHeight = 56.dp,
                    dimmed = !trendLoaded,
                )
            }
        }
    }
}

@Composable
private fun HomeCategoryPreviewRow(
    rank: CategoryRank,
    totalAmount: Long,
    accentColor: Color,
    state: FoundationState,
    amountMinWidth: Dp,
    nameWidth: Dp,
) {
    val ratio = if (totalAmount > 0L) {
        (rank.amountMinor.toDouble() / totalAmount.toDouble()).toFloat().coerceIn(0f, 1f)
    } else {
        0f
    }
    val amountText = statisticAmount(rank.amountMinor, state)
    val bar: @Composable (Modifier) -> Unit = { modifier ->
        Box(
            modifier = modifier
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(accentColor.copy(alpha = 0.14f)),
        ) {
            if (ratio > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(ratio)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(accentColor),
                )
            }
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
            contentDescription = "${rank.name} $amountText ${rank.percentText}"
        },
    ) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (maxWidth < amountMinWidth + nameWidth + 138.dp * scale) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AdaptiveValueRow(label = {
                    Text(rank.name, style = MiuixTheme.textStyles.footnote1)
                }, value = {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        Text(amountText, style = MiuixTheme.textStyles.footnote1, fontWeight = FontWeight.Medium)
                        Text(rank.percentText, style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                })
                bar(Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = rank.name,
                    style = MiuixTheme.textStyles.footnote1,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(nameWidth),
                )
                bar(Modifier.weight(1f))
                Text(
                    text = amountText,
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(min = amountMinWidth),
                )
                Text(
                    text = rank.percentText,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(min = 42.dp),
                )
            }
        }
    }
}

@Composable
private fun SurplusStatusHeadline(
    surplusMinor: Long,
    state: FoundationState,
    incomeColor: Color,
    expenseColor: Color,
) {
    val (label, amountText, color) = when {
        surplusMinor > 0L -> Triple("结余", Money.formatDisplay(surplusMinor), incomeColor)
        surplusMinor < 0L -> {
            val absText = runCatching { Money.formatDisplay(Math.negateExact(surplusMinor)) }
                .getOrElse { Money.formatDisplay(surplusMinor).removePrefix("−") }
            Triple("超支", absText, expenseColor)
        }
        else -> Triple("收支持平", "0.00", MiuixTheme.colorScheme.onSurface)
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.Bottom,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(bottom = 2.dp),
        )
        Text(
            text = amountText,
            style = MiuixTheme.textStyles.title2,
            fontWeight = FontWeight.SemiBold,
            color = color,
            modifier = Modifier.testTag("统计首页-收支差金额"),
        )
    }
}

@Composable
internal fun SixMonthSingleCurveChart(
    points: List<Pair<YearMonth, Long>>,
    lineColor: Color,
    detailed: Boolean,
    state: FoundationState,
    chartHeight: Dp,
    dimmed: Boolean = false,
) {
    val values = points.map { it.second }
    val maxVal = values.maxOrNull()?.coerceAtLeast(0L) ?: 0L
    val ceiling = nicePositiveCeiling(maxVal)
    val gridColor = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = if (detailed) 0.28f else 0.18f)
    val zeroLineColor = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.25f)
    val effectiveLine = if (dimmed) lineColor.copy(alpha = 0.35f) else lineColor

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (detailed) {
            val yLabels = if (maxVal == 0L) listOf("", "", "0.00")
            else listOf(Money.formatDisplay(ceiling), Money.formatDisplay(ceiling / 2L), "0.00")
            Column(
                modifier = Modifier.widthIn(min = 52.dp).height(chartHeight),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                yLabels.forEach { tick ->
                    Text(
                        text = tick,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Canvas(Modifier.fillMaxWidth().height(chartHeight)) {
                val hInset = 6.dp.toPx()
                val topInset = 6.dp.toPx()
                val bottomInset = 4.dp.toPx()
                val plotWidth = (size.width - hInset * 2f).coerceAtLeast(1f)
                val plotHeight = (size.height - topInset - bottomInset).coerceAtLeast(1f)
                val baselineY = topInset + plotHeight
                if (detailed) {
                    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                    for (i in 0..1) {
                        val y = topInset + plotHeight * i / 2f
                        drawLine(gridColor, Offset(hInset, y), Offset(size.width - hInset, y), 1.dp.toPx(), pathEffect = dash)
                    }
                }
                drawLine(zeroLineColor, Offset(hInset, baselineY), Offset(size.width - hInset, baselineY), 1.dp.toPx())
                if (values.size >= 2) {
                    val offsets = values.mapIndexed { idx, v ->
                        val ratio = if (maxVal == 0L) 0f else (v.toDouble() / ceiling.toDouble()).toFloat().coerceIn(0f, 1f)
                        val x = hInset + plotWidth * idx / (values.size - 1)
                        val y = baselineY - plotHeight * ratio
                        Offset(x, y)
                    }
                    val segments = computeMonotoneCubicSegments(offsets)
                    val curvePath = buildCurvePath(offsets, segments)
                    val fillPath = buildFillPath(offsets, segments, baselineY)
                    val minCurveY = offsets.minOf { it.y }
                    if (baselineY - minCurveY > 1f) {
                        drawPath(
                            path = fillPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(effectiveLine.copy(alpha = 0.30f), effectiveLine.copy(alpha = 0.01f)),
                                startY = minCurveY,
                                endY = baselineY,
                            ),
                        )
                    }
                    drawPath(
                        path = curvePath,
                        color = effectiveLine,
                        style = Stroke(width = (if (detailed) 2.5.dp else 2.dp).toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            }
            TrendXAxisLabels(months = points.map { it.first })
        }
    }
}

@Composable
private fun TrendXAxisLabels(months: List<YearMonth>) {
    if (months.isEmpty()) return
    if (months.size <= 6) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            months.forEach { pointMonth ->
                Text(
                    text = "${pointMonth.monthValue}月",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        return
    }
    val tickIndices = remember(months.size) {
        if (months.size == 12) listOf(0, 3, 6, 9, 11)
        else listOf(0, months.lastIndex / 3, (months.lastIndex * 2) / 3, months.lastIndex).distinct()
    }
    val hInset = 6.dp
    val minGap = 4.dp
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            tickIndices.forEach { idx ->
                Text(
                    text = "${months[idx].monthValue}月",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        },
    ) { measurables, constraints ->
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(childConstraints) }
        val totalWidth = constraints.maxWidth
        val height = placeables.maxOfOrNull { it.height } ?: 0
        val hInsetPx = hInset.toPx()
        val minGapPx = minGap.roundToPx()
        val plotWidth = (totalWidth - hInsetPx * 2f).coerceAtLeast(1f)
        val maxIdx = (months.size - 1).coerceAtLeast(1)
        val xs = IntArray(placeables.size)
        placeables.forEachIndexed { i, p ->
            val maxLeft = (totalWidth - p.width).coerceAtLeast(0)
            xs[i] = when (i) {
                0 -> 0
                placeables.lastIndex -> maxLeft
                else -> {
                    val centerX = hInsetPx + plotWidth * tickIndices[i] / maxIdx.toFloat()
                    (centerX - p.width / 2f).toInt().coerceIn(0, maxLeft)
                }
            }
        }
        if (placeables.size >= 2) {
            for (i in placeables.lastIndex - 1 downTo 1) {
                val maxX = xs[i + 1] - placeables[i].width - minGapPx
                if (xs[i] > maxX) xs[i] = maxX
            }
            for (i in 1 until placeables.lastIndex) {
                val minX = xs[i - 1] + placeables[i - 1].width + minGapPx
                if (xs[i] < minX) xs[i] = minX
            }
        }
        val visible = BooleanArray(placeables.size)
        if (placeables.isNotEmpty()) {
            visible[0] = true
            val lastIdx = placeables.lastIndex
            if (lastIdx > 0 && xs[lastIdx] >= placeables[0].width + minGapPx) {
                visible[lastIdx] = true
            }
            var prevRight = placeables[0].width
            val rightLimit = if (lastIdx > 0 && visible[lastIdx]) xs[lastIdx] else totalWidth + minGapPx
            for (i in 1 until lastIdx) {
                val p = placeables[i]
                if (xs[i] >= prevRight + minGapPx && xs[i] + p.width + minGapPx <= rightLimit) {
                    visible[i] = true
                    prevRight = xs[i] + p.width
                }
            }
        }
        layout(totalWidth, height) {
            placeables.forEachIndexed { i, p ->
                if (visible[i]) p.placeRelative(xs[i], 0)
            }
        }
    }
}

@Composable
internal fun SixMonthSurplusCurveChart(
    points: List<Pair<YearMonth, Long>>,
    detailed: Boolean,
    state: FoundationState,
    chartHeight: Dp,
) {
    val incomeColor = rememberIncomeColor()
    val expenseColor = rememberExpenseColor()
    val lineColor = MiuixTheme.colorScheme.primary
    val gridColor = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.24f)
    val zeroColor = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f)
    val values = points.map { it.second }
    val rawMax = values.maxOrNull()?.coerceAtLeast(0L) ?: 0L
    val rawMin = values.minOrNull()?.coerceAtMost(0L) ?: 0L
    val minAbs = runCatching { if (rawMin == Long.MIN_VALUE) Long.MAX_VALUE else -rawMin }.getOrDefault(Long.MAX_VALUE)
    val maxAbs = maxOf(rawMax, minAbs)
    val hasPositive = rawMax > 0L
    val hasNegative = rawMin < 0L
    val ceiling = nicePositiveCeiling(maxAbs)

    val topValue = when {
        !hasPositive && !hasNegative -> 100L
        hasPositive && hasNegative -> ceiling
        hasPositive -> ceiling
        else -> 0L
    }
    val bottomValue = when {
        !hasPositive && !hasNegative -> -100L
        hasPositive && hasNegative -> -ceiling
        hasPositive -> 0L
        else -> -ceiling
    }
    val span = (topValue.toDouble() - bottomValue.toDouble()).coerceAtLeast(1.0)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (detailed) {
            val ticks = when {
                !hasPositive && !hasNegative -> listOf("", "0.00", "")
                hasPositive && hasNegative -> listOf(Money.formatDisplay(topValue), "0.00", "−${Money.formatDisplay(topValue)}")
                hasPositive -> listOf(Money.formatDisplay(topValue), Money.formatDisplay(topValue / 2L), "0.00")
                else -> listOf("0.00", "−${Money.formatDisplay(ceiling / 2L)}", "−${Money.formatDisplay(ceiling)}")
            }
            Column(
                modifier = Modifier.widthIn(min = 56.dp).height(chartHeight),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                ticks.forEach { tick ->
                    Text(
                        text = tick,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Canvas(Modifier.fillMaxWidth().height(chartHeight)) {
                val hInset = 6.dp.toPx()
                val vInset = 6.dp.toPx()
                val plotWidth = (size.width - hInset * 2f).coerceAtLeast(1f)
                val plotHeight = (size.height - vInset * 2f).coerceAtLeast(1f)
                fun valueToY(value: Long): Float {
                    val norm = ((topValue.toDouble() - value.toDouble()) / span).toFloat().coerceIn(0f, 1f)
                    return vInset + plotHeight * norm
                }
                val zeroY = valueToY(0L)
                if (detailed) {
                    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                    listOf(topValue, bottomValue).forEach { bound ->
                        if (bound != 0L) {
                            val y = valueToY(bound)
                            drawLine(gridColor, Offset(hInset, y), Offset(size.width - hInset, y), 1.dp.toPx(), pathEffect = dash)
                        }
                    }
                }
                drawLine(zeroColor, Offset(hInset, zeroY), Offset(size.width - hInset, zeroY), 1.dp.toPx())
                if (values.size >= 2) {
                    val offsets = values.mapIndexed { idx, v ->
                        Offset(hInset + plotWidth * idx / (values.size - 1), valueToY(v))
                    }
                    val segments = computeMonotoneCubicSegments(offsets)
                    val curvePath = buildCurvePath(offsets, segments)
                    val fillPath = buildFillPath(offsets, segments, zeroY)
                    val minCurveY = offsets.minOf { it.y }
                    val maxCurveY = offsets.maxOf { it.y }
                    if (zeroY - minCurveY > 1f) {
                        clipRect(left = 0f, top = 0f, right = size.width, bottom = zeroY) {
                            drawPath(
                                path = fillPath,
                                brush = Brush.verticalGradient(
                                    colors = listOf(incomeColor.copy(alpha = 0.30f), incomeColor.copy(alpha = 0.02f)),
                                    startY = minCurveY,
                                    endY = zeroY,
                                ),
                            )
                        }
                    }
                    if (maxCurveY - zeroY > 1f) {
                        clipRect(left = 0f, top = zeroY, right = size.width, bottom = size.height) {
                            drawPath(
                                path = fillPath,
                                brush = Brush.verticalGradient(
                                    colors = listOf(expenseColor.copy(alpha = 0.02f), expenseColor.copy(alpha = 0.30f)),
                                    startY = zeroY,
                                    endY = maxCurveY,
                                ),
                            )
                        }
                    }
                    drawPath(
                        path = curvePath,
                        color = lineColor,
                        style = Stroke(width = (if (detailed) 2.5.dp else 2.dp).toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            }
            TrendXAxisLabels(months = points.map { it.first })
        }
    }
}

@Composable
internal fun SixMonthDualCurveChart(
    points: List<MonthlyTrendPoint>,
    state: FoundationState,
    chartHeight: Dp = 180.dp,
) {
    val incomeColor = rememberIncomeColor()
    val expenseColor = rememberExpenseColor()
    val gridColor = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.25f)
    val maxVal = points.maxOfOrNull { maxOf(it.incomeMinor, it.expenseMinor) }?.coerceAtLeast(0L) ?: 0L
    val ceiling = nicePositiveCeiling(maxVal)
    val yLabels = if (maxVal == 0L) listOf("", "", "0.00")
    else listOf(Money.formatDisplay(ceiling), Money.formatDisplay(ceiling / 2L), "0.00")

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LegendDot("收入", incomeColor)
            LegendDot("支出", expenseColor)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.widthIn(min = 56.dp).height(chartHeight),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                yLabels.forEach { tick ->
                    Text(
                        text = tick,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Canvas(Modifier.fillMaxWidth().height(chartHeight)) {
                    val hInset = 6.dp.toPx()
                    val topInset = 6.dp.toPx()
                    val bottomInset = 4.dp.toPx()
                    val plotWidth = (size.width - hInset * 2f).coerceAtLeast(1f)
                    val plotHeight = (size.height - topInset - bottomInset).coerceAtLeast(1f)
                    val baselineY = topInset + plotHeight
                    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                    for (i in 0..1) {
                        val y = topInset + plotHeight * i / 2f
                        drawLine(gridColor, Offset(hInset, y), Offset(size.width - hInset, y), 1.dp.toPx(), pathEffect = dash)
                    }
                    drawLine(gridColor, Offset(hInset, baselineY), Offset(size.width - hInset, baselineY), 1.dp.toPx())
                    if (points.size >= 2) {
                        fun toOffsets(selector: (MonthlyTrendPoint) -> Long): List<Offset> = points.mapIndexed { idx, p ->
                            val ratio = if (maxVal == 0L) 0f else (selector(p).toDouble() / ceiling.toDouble()).toFloat().coerceIn(0f, 1f)
                            Offset(hInset + plotWidth * idx / (points.size - 1), baselineY - plotHeight * ratio)
                        }
                        val incomeOffsets = toOffsets { it.incomeMinor }
                        val expenseOffsets = toOffsets { it.expenseMinor }
                        val incomeSegments = computeMonotoneCubicSegments(incomeOffsets)
                        val expenseSegments = computeMonotoneCubicSegments(expenseOffsets)
                        drawPath(
                            path = buildCurvePath(incomeOffsets, incomeSegments),
                            color = incomeColor,
                            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                        drawPath(
                            path = buildCurvePath(expenseOffsets, expenseSegments),
                            color = expenseColor,
                            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                }
                TrendXAxisLabels(months = points.map { it.month })
            }
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(label, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
}

@Composable
internal fun AiStatsGlyph(modifier: Modifier = Modifier) {
    Icon(MiuixIcons.Symbol.Ai.toImageVector(), contentDescription = "AI 分析", modifier = modifier)
}

@Composable
internal fun StatisticsAiAction(scope: AiStatsScope, enabled: Boolean) {
    val openChat = LocalAiStats.current ?: return
    CountGlassIconButton(
        onClick = { openChat(scope) },
        enabled = enabled,
        modifier = Modifier.navTransitionSource(
            route = CountRoute.AiChat(scope),
            cornerRadius = GlassTopAppBarDefaults.ButtonSize / 2,
            containerColor = MiuixTheme.colorScheme.surfaceContainer,
            sourceKey = AI_STATS_SOURCE_KEY,
        ),
    ) {
        AiStatsGlyph(Modifier.size(28.dp))
    }
}

@Composable
internal fun StatisticsMonthlyDetailScreen(
    direction: String,
    period: StatisticsPeriod,
    report: MonthDetailsReport,
    state: FoundationState,
    onPeriod: (StatisticsPeriod) -> Unit,
    onOpenCategory: (Long?) -> Unit,
    onOpenTransaction: (Long) -> Unit,
    selectionMode: Boolean = false,
    selectedIds: Set<Long> = emptySet(),
    onToggleSelection: ((Long) -> Unit)? = null,
    onLongPressTransaction: ((Long) -> Unit)? = null,
    onEntriesChange: (List<LedgerEntrySummary>) -> Unit = {},
) {
    val isExpense = direction == "EXPENSE"
    val accentColor = if (isExpense) rememberExpenseColor() else rememberIncomeColor()
    val details = report.value?.takeIf { report.period == period && it.period == period }
    val error = report.error?.takeIf { report.period == period }
    val palette = rememberSharePalette()
    val shares = (if (isExpense) details?.expenseShares else details?.incomeShares).orEmpty()
    var selectedKey by rememberSaveable(period.routeKey, direction) { mutableStateOf<String?>(null) }
    // Use the same null-category key as the ranking route, not a position that can change.
    fun ShareSlice.key() = categoryId?.toString() ?: "unclassified"
    val selectedShare = selectedKey?.let { key -> shares.indexOfFirst { it.key() == key }.takeIf { it >= 0 } }
    // A returning screen can briefly be loading. Clear only after a successful report.
    if (details != null && error == null && selectedKey != null && selectedShare == null) {
        SideEffect { selectedKey = null }
    }
    var billLimit by rememberSaveable(period.routeKey, direction) { mutableIntStateOf(50) }

    val entries = remember(details, isExpense) {
        if (details == null) emptyList()
        else if (isExpense) details.expenseEntries
        else details.incomeEntries.map { it.summary }
    }
    val loadedEntries = remember(entries, billLimit) { entries.take(billLimit) }
    androidx.compose.runtime.LaunchedEffect(loadedEntries) {
        onEntriesChange(loadedEntries)
    }
    val incomeContributions = remember(details, isExpense) {
        if (details == null || isExpense) emptyMap()
        else details.incomeEntries
            .filter { it.fromReceipt }
            .associate { it.summary.transaction.id to (it.contributionMinor to it.categoryName) }
    }

    TransactionsPage(
        transactions = entries,
        limit = billLimit,
        state = state,
        loadMore = {
            if (billLimit < entries.size) billLimit += 50
        },
        openDetail = onOpenTransaction,
        returnedExpenses = details?.expenseProjections.orEmpty(),
        incomeContributions = incomeContributions,
        listTag = when {
            period.isYear && isExpense -> "年度支出详情列表"
            period.isYear -> "年度收入详情列表"
            isExpense -> "当月支出详情列表"
            else -> "当月收入详情列表"
        },
        emptyTitle = when {
            error != null -> "明细读取失败"
            period.isYear && isExpense -> "该年暂无支出"
            period.isYear -> "该年暂无收入"
            isExpense -> "该月暂无支出"
            else -> "该月暂无收入"
        },
        emptySummary = error ?: "当前${if (period.isYear) "年份" else "月份"}还没有可展示的${if (isExpense) "支出" else "收入"}账单。",
        selectionMode = selectionMode,
        selectedIds = selectedIds,
        onToggleSelection = onToggleSelection,
        onLongPressTransaction = onLongPressTransaction,
        expansionSource = true,
        topContent = {
            item(key = "period-switcher") {
                PeriodSwitcherBar(period = period, onPeriod = onPeriod)
            }
            item(key = "monthly-summary") {
                val totalMinor = if (isExpense) details?.expenseMinor else details?.incomeMinor
                val count = if (isExpense) details?.expenseBillCount else details?.incomeBillCount
                val unsettledOnly = isExpense && details != null &&
                    details.expenseBillCount == 0L &&
                    (details.pendingCount > 0L || details.conflictCount > 0L)
                Card(modifier = Modifier.fillMaxWidth().testTag("当月详情汇总"), insideMargin = PaddingValues(0.dp)) {
                    Column(
                        modifier = Modifier.padding(CountUiDefaults.CardPadding),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "${period.displayLabel}${if (isExpense) "支出" else "普通收入"}",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            if (isExpense && (details?.conflictCount ?: 0L) > 0L) {
                                StatusHintPill("含关联异常 ${details?.conflictCount} 笔", isError = true)
                            }
                        }
                        when {
                            error != null -> Text(error, color = MiuixTheme.colorScheme.error)
                            details == null || totalMinor == null -> Text(
                                text = "读取中",
                                style = MiuixTheme.textStyles.title1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            else -> {
                                Text(
                                    text = if (unsettledOnly) "待确定" else statisticAmount(totalMinor, state),
                                    style = MiuixTheme.textStyles.title1,
                                    fontWeight = FontWeight.SemiBold,
                                    color = when {
                                        unsettledOnly -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        totalMinor == 0L -> MiuixTheme.colorScheme.onSurface
                                        else -> accentColor
                                    },
                                    modifier = Modifier.testTag("当月详情总额"),
                                )
                                if (!unsettledOnly) {
                                    Text(
                                        text = "共 ${count ?: 0L} 笔",
                                        style = MiuixTheme.textStyles.body2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                } else if (details.pendingCount == 0L && details.conflictCount > 0L) {
                                    Text(
                                        text = "关联异常 ${details.conflictCount} 笔 · 尚未计入支出",
                                        style = MiuixTheme.textStyles.body2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                }
                                if (isExpense && details.pendingCount > 0L) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(5.dp)
                                                .clip(CircleShape)
                                                .background(PendingDotColor),
                                        )
                                        Text(
                                            text = "${details.pendingCount} 笔待结算 · ${statisticAmount(details.pendingNetMinor, state)} 未计入",
                                            style = MiuixTheme.textStyles.footnote1,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            modifier = Modifier.semantics {
                                                contentDescription = "${details.pendingCount} 笔待结算，${statisticAmount(details.pendingNetMinor, state)} 未计入，已从账户付出，尚未计入支出"
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (error == null && details != null) {
                val ranks = if (isExpense) details.expenseRanks else details.incomeRanks
                val totalMinor = if (isExpense) details.expenseMinor else details.incomeMinor
                if (shares.isNotEmpty()) {
                    item(key = "donut") {
                        Card(modifier = Modifier.fillMaxWidth().testTag("统计分类占比"), insideMargin = PaddingValues(0.dp)) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(CountUiDefaults.CardPadding),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
                            ) {
                                Text(
                                    text = if (isExpense) "分类支出构成" else "分类收入构成",
                                    style = MiuixTheme.textStyles.title4,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                val centerLabel = when (period) {
                                    is StatisticsPeriod.Month -> "${period.yearMonth.monthValue}月${if (isExpense) "支出" else "收入"}"
                                    is StatisticsPeriod.Year -> "${period.year}年${if (isExpense) "支出" else "收入"}"
                                }
                                val selectedSlice = selectedShare?.let { shares.getOrNull(it) }
                                DonutShareChart(
                                    slices = shares,
                                    palette = palette,
                                    centerTitle = selectedSlice?.name ?: centerLabel,
                                    centerAmount = statisticAmount(selectedSlice?.amountMinor ?: totalMinor, state),
                                    selectedIndex = selectedShare,
                                    onSelect = { index ->
                                        selectedKey = shares[index].key().takeUnless { it == selectedKey }
                                    },
                                )
                            }
                        }
                    }
                }
                if (ranks.isNotEmpty()) {
                    item(key = "ranking") {
                        SectionTitle(text = if (isExpense) "支出分类排行" else "收入分类排行")
                        Card(modifier = Modifier.fillMaxWidth().testTag("分类排行卡片"), insideMargin = PaddingValues(0.dp)) {
                            ranks.forEachIndexed { index, rank ->
                                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                val amountText = statisticAmount(rank.amountMinor, state)
                                BasicComponent(
                                    insideMargin = CountUiDefaults.RowPadding,
                                    title = rank.name,
                                    summary = "${rank.billCount} 笔 · ${rank.percentText}",
                                    startAction = { BadgeTile(rank.iconKey ?: "other", direction) },
                                    endActions = {
                                        Text(
                                            text = amountText,
                                            style = MiuixTheme.textStyles.body1,
                                            fontWeight = FontWeight.SemiBold,
                                            color = accentColor,
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        SmallTrailingChevron()
                                    },
                                    onClick = { onOpenCategory(rank.categoryId) },
                                    modifier = Modifier
                                        .navTransitionSource(
                                            route = CountRoute.StatisticsCategory(
                                                direction = direction,
                                                categoryKey = rank.categoryId?.toString() ?: "unclassified",
                                                period = period.routeKey,
                                            ),
                                            containerColor = MiuixTheme.colorScheme.surfaceContainer,
                                            sourceKey = "stats-cat-$direction-${rank.categoryId ?: "unclassified"}",
                                        )
                                        .testTag(if (rank.categoryId == null) "分类排行-未分类" else "分类排行-${rank.categoryId}"),
                                )
                            }
                        }
                    }
                }
                if (entries.isNotEmpty()) {
                    item(key = "bills-header") {
                        SectionTitle(text = "账单明细")
                    }
                }
            }
        },
    )
}

@Composable
internal fun rememberStatisticsSubcategory(
    direction: String,
    rootCategoryId: Long?,
    period: StatisticsPeriod,
): MutableState<Long?> = rememberSaveable(direction, rootCategoryId, if (direction == "EXPENSE") "" else period.routeKey) {
    mutableStateOf<Long?>(null)
}

@Composable
internal fun StatisticsCategoryDetailScreen(
    direction: String,
    rootCategoryId: Long?,
    period: StatisticsPeriod,
    report: MonthDetailsReport,
    trendReport: CategoryTrendReport = CategoryTrendReport(),
    state: FoundationState,
    onPeriod: (StatisticsPeriod) -> Unit,
    onOpenTransaction: (Long) -> Unit,
    selectedSubcategoryId: Long?,
    onSubcategorySelected: (Long?) -> Unit,
    selectionMode: Boolean = false,
    selectedIds: Set<Long> = emptySet(),
    onToggleSelection: ((Long) -> Unit)? = null,
    onLongPressTransaction: ((Long) -> Unit)? = null,
    onEntriesChange: (List<LedgerEntrySummary>) -> Unit = {},
) {
    val isExpense = direction == "EXPENSE"
    val accentColor = if (isExpense) rememberExpenseColor() else rememberIncomeColor()
    val details = report.value?.takeIf { report.period == period && it.period == period }
    val error = report.error?.takeIf { report.period == period }
    val categoryTrend = if (isExpense) {
        trendReport.value?.takeIf {
            trendReport.loaded &&
                trendReport.period == period &&
                trendReport.rootCategoryId == rootCategoryId &&
                it.period == period &&
                it.rootCategoryId == rootCategoryId
        }
    } else null
    val trendError = if (isExpense) {
        trendReport.error?.takeIf {
            trendReport.loaded &&
                trendReport.period == period &&
                trendReport.rootCategoryId == rootCategoryId
        }
    } else null
    var billLimit by rememberSaveable(period.routeKey, direction, rootCategoryId, selectedSubcategoryId) {
        mutableIntStateOf(50)
    }

    val categoriesById = remember(details) { details?.categories?.associateBy { it.id }.orEmpty() }
    val stateCategoriesById = remember(state.categories) { state.categories.associateBy { it.id } }
    val effectiveById = if (categoriesById.isNotEmpty()) categoriesById else stateCategoriesById
    val rootName = remember(rootCategoryId, effectiveById) {
        if (rootCategoryId == null) "未分类" else effectiveById[rootCategoryId]?.name ?: "分类详情"
    }

    val rootRank = remember(details, isExpense, rootCategoryId) {
        val ranks = if (isExpense) details?.expenseRanks else details?.incomeRanks
        ranks?.firstOrNull { it.categoryId == rootCategoryId }
    }

    val rootItemsForSub = remember(details, isExpense) {
        if (details == null) emptyList()
        else if (isExpense) {
            details.expenseEntries.mapNotNull { entry ->
                val proj = requireNotNull(details.expenseProjections[entry.transaction.id]) {
                    "支出净额缺失"
                }
                if (proj.budgetStatus != "FINAL") return@mapNotNull null
                entry.transaction.categoryId to requireNotNull(proj.finalPersonalMinor)
            }
        } else {
            details.incomeEntries.map { it.categoryId to it.contributionMinor }
        }
    }

    val subcategories = remember(details, rootCategoryId, rootItemsForSub) {
        if (details == null || rootCategoryId == null) emptyList()
        else subcategoryRanking(rootCategoryId, rootItemsForSub, details.categories)
    }

    val displaySubcategories = remember(isExpense, subcategories, selectedSubcategoryId, rootCategoryId, rootName, effectiveById) {
        val selectedId = selectedSubcategoryId
        if (!isExpense || selectedId == null || subcategories.any { it.categoryId == selectedId }) {
            subcategories
        } else {
            subcategories + SubcategoryRank(
                categoryId = selectedId,
                name = subcategoryDisplayLabel(selectedId, rootCategoryId, rootName, effectiveById),
                amountMinor = 0L,
                shareBasisPoints = 0L,
                percentText = "0.0%",
                billCount = 0L,
                isRootDirect = selectedId == rootCategoryId,
            )
        }
    }

    val showSubSummary = isExpense && selectedSubcategoryId != null

    val selectedSubRank = remember(displaySubcategories, selectedSubcategoryId) {
        selectedSubcategoryId?.let { id -> displaySubcategories.firstOrNull { it.categoryId == id } }
    }

    val activeSeries = remember(categoryTrend, selectedSubcategoryId) {
        categoryTrend?.seriesFor(selectedSubcategoryId)
    }

    val activeTrendName = remember(selectedSubcategoryId, selectedSubRank, rootCategoryId, rootName, effectiveById) {
        val selectedId = selectedSubcategoryId
        if (selectedId == null) rootName
        else selectedSubRank?.name ?: subcategoryDisplayLabel(selectedId, rootCategoryId, rootName, effectiveById)
    }

    val activePendingCount = remember(details, isExpense, rootCategoryId, selectedSubcategoryId, effectiveById) {
        if (details == null || !isExpense) 0L
        else details.expenseEntries.count { entry ->
            val catId = entry.transaction.categoryId
            val matches = if (selectedSubcategoryId != null) catId == selectedSubcategoryId
            else rootCategoryIdFor(catId, effectiveById) == rootCategoryId
            matches && details.expenseProjections[entry.transaction.id]?.budgetStatus == "PENDING"
        }.toLong()
    }

    val activePeriodConflictCount = if (period.isYear) {
        activeSeries?.totalConflictCount ?: 0L
    } else {
        activeSeries?.points?.lastOrNull()?.conflictCount ?: 0L
    }

    val filteredEntries = remember(details, isExpense, rootCategoryId, selectedSubcategoryId, effectiveById) {
        if (details == null) emptyList()
        else if (isExpense) {
            details.expenseEntries.filter { entry ->
                val catId = entry.transaction.categoryId
                if (selectedSubcategoryId != null) catId == selectedSubcategoryId
                else rootCategoryIdFor(catId, effectiveById) == rootCategoryId
            }
        } else {
            details.incomeEntries.filter { item ->
                val catId = item.categoryId
                if (selectedSubcategoryId != null) catId == selectedSubcategoryId
                else rootCategoryIdFor(catId, effectiveById) == rootCategoryId
            }.map { it.summary }
        }
    }
    val loadedEntries = remember(filteredEntries, billLimit) { filteredEntries.take(billLimit) }
    androidx.compose.runtime.LaunchedEffect(loadedEntries) {
        onEntriesChange(loadedEntries)
    }

    val incomeContributions = remember(details, isExpense) {
        if (details == null || isExpense) emptyMap()
        else details.incomeEntries
            .filter { it.fromReceipt }
            .associate { it.summary.transaction.id to (it.contributionMinor to it.categoryName) }
    }

    TransactionsPage(
        transactions = filteredEntries,
        limit = billLimit,
        state = state,
        loadMore = {
            if (billLimit < filteredEntries.size) billLimit += 50
        },
        openDetail = onOpenTransaction,
        returnedExpenses = details?.expenseProjections.orEmpty(),
        incomeContributions = incomeContributions,
        listTag = "分类详情账单列表",
        emptyTitle = if (error != null) "分类明细读取失败" else "暂无账单",
        emptySummary = error ?: "该${if (period.isYear) "年份" else "月份"}在此分类下没有可展示的账单。",
        selectionMode = selectionMode,
        selectedIds = selectedIds,
        onToggleSelection = onToggleSelection,
        onLongPressTransaction = onLongPressTransaction,
        expansionSource = true,
        topContent = {
            item(key = "period-switcher") {
                PeriodSwitcherBar(period = period, onPeriod = onPeriod)
            }
            item(key = "category-summary") {
                val summaryHeader = if (!showSubSummary) {
                    "$rootName · ${period.displayLabel}"
                } else if (selectedSubcategoryId == rootCategoryId) {
                    "$activeTrendName · ${period.displayLabel}"
                } else {
                    "$rootName / $activeTrendName · ${period.displayLabel}"
                }
                Card(modifier = Modifier.fillMaxWidth().testTag("分类详情汇总"), insideMargin = PaddingValues(0.dp)) {
                    Column(
                        modifier = Modifier.padding(CountUiDefaults.CardPadding),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = summaryHeader,
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            if (activePendingCount > 0L) StatusHintPill("待结算 · 未计入")
                            if (activePeriodConflictCount > 0L) {
                                StatusHintPill("含关联异常 $activePeriodConflictCount 笔", isError = true)
                            }
                        }
                        when {
                            error != null -> Text(error, color = MiuixTheme.colorScheme.error)
                            details == null -> Text(
                                text = "读取中",
                                style = MiuixTheme.textStyles.title1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            else -> {
                                val scopeUnit = if (period.isYear) "本年" else "本月"
                                val totalMinor = if (!showSubSummary) {
                                    rootRank?.amountMinor ?: 0L
                                } else {
                                    selectedSubRank?.amountMinor ?: 0L
                                }
                                val unsettledOnly = isExpense && (activePendingCount > 0L || activePeriodConflictCount > 0L) && if (!showSubSummary) {
                                    rootRank == null
                                } else {
                                    (selectedSubRank?.billCount ?: 0L) == 0L
                                }
                                val summaryText = when {
                                    unsettledOnly && activePendingCount > 0L && activePeriodConflictCount > 0L ->
                                        "待结算 ${activePendingCount} 笔 · 关联异常 ${activePeriodConflictCount} 笔 · 尚未计入支出"
                                    unsettledOnly && activePendingCount > 0L -> "待结算 ${activePendingCount} 笔 · 尚未计入支出"
                                    unsettledOnly -> "关联异常 ${activePeriodConflictCount} 笔 · 尚未计入支出"
                                    !showSubSummary -> {
                                        if (rootRank != null) "占$scopeUnit${if (isExpense) "支出" else "收入"} ${rootRank.percentText} · 共 ${rootRank.billCount} 笔"
                                        else "${scopeUnit}暂无金额 · ${filteredEntries.size} 笔"
                                    }
                                    else -> {
                                        val subRank = selectedSubRank
                                        if (subRank != null && subRank.amountMinor > 0L) {
                                            "占本类支出 ${subRank.percentText} · 共 ${subRank.billCount} 笔"
                                        } else {
                                            "${scopeUnit}暂无金额 · ${filteredEntries.size} 笔"
                                        }
                                    }
                                }
                                Text(
                                    text = if (unsettledOnly) "待确定" else statisticAmount(totalMinor, state),
                                    style = MiuixTheme.textStyles.title1,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (unsettledOnly) MiuixTheme.colorScheme.onSurfaceVariantSummary else accentColor,
                                    modifier = Modifier.testTag("分类详情总额"),
                                )
                                Text(
                                    text = summaryText,
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                }
            }
            if (isExpense) {
                item(key = "category-trend") {
                    CategorySixMonthTrendCard(
                        categoryName = activeTrendName,
                        period = period,
                        series = activeSeries,
                        loaded = details != null && categoryTrend != null,
                        error = trendError ?: error,
                        lineColor = accentColor,
                        state = state,
                    )
                }
            }
            if (error == null && displaySubcategories.isNotEmpty()) {
                item(key = "subcategories") {
                    SectionTitle(text = "小类构成（点击筛选账单）")
                    Card(modifier = Modifier.fillMaxWidth().testTag("小类构成卡片"), insideMargin = PaddingValues(0.dp)) {
                        displaySubcategories.forEachIndexed { index, sub ->
                            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                            val selected = selectedSubcategoryId == sub.categoryId
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = sub.name,
                                summary = "${sub.billCount} 笔 · ${sub.percentText}${if (selected) " · 已筛选" else ""}",
                                endActions = {
                                    Text(
                                        text = statisticAmount(sub.amountMinor, state),
                                        style = MiuixTheme.textStyles.body1,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) MiuixTheme.colorScheme.primary else accentColor,
                                    )
                                },
                                onClick = {
                                    onSubcategorySelected(if (selected) null else sub.categoryId)
                                },
                                modifier = Modifier.testTag("小类排行-${sub.categoryId ?: "direct"}"),
                            )
                        }
                    }
                }
            }
            if (error == null && filteredEntries.isNotEmpty()) {
                item(key = "bills-header") {
                    SectionTitle(
                        text = if (selectedSubcategoryId != null) {
                            val label = if (isExpense) activeTrendName else (effectiveById[selectedSubcategoryId]?.name ?: "小类")
                            "${label}账单"
                        } else {
                            "对应账单"
                        },
                    )
                }
            }
        },
    )
}

@Composable
private fun CategorySixMonthTrendCard(
    categoryName: String,
    period: StatisticsPeriod,
    series: CategoryTrendSeries?,
    loaded: Boolean,
    error: String?,
    lineColor: Color,
    state: FoundationState,
) {
    Card(modifier = Modifier.fillMaxWidth().testTag("分类详情趋势"), insideMargin = PaddingValues(0.dp)) {
        Column(
            modifier = Modifier.padding(CountUiDefaults.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "${categoryName}消费趋势",
                    style = MiuixTheme.textStyles.title4,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).testTag("分类趋势标题"),
                )
                if (error == null && loaded && series != null) {
                    if (series.totalPendingCount > 0L) StatusHintPill("待结算 · 未计入")
                    if (series.totalConflictCount > 0L) {
                        StatusHintPill("含关联异常 ${series.totalConflictCount} 笔", isError = true)
                    }
                }
            }
            when {
                error != null -> Text(
                    text = error,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.error,
                    modifier = Modifier.testTag("分类趋势错误"),
                )
                !loaded || series == null -> Text(
                    text = "正在读取趋势",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.testTag("分类趋势加载"),
                )
                else -> {
                    val summaryPrefix = if (period is StatisticsPeriod.Year) "${period.year}年累计" else "近6月累计"
                    Text(
                        text = "$summaryPrefix ${statisticAmount(series.totalExpenseMinor, state)} · 月均 ${statisticAmount(series.averageExpenseMinor, state)}",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.testTag("分类趋势汇总"),
                    )
                    SixMonthSingleCurveChart(
                        points = series.points.map { it.month to it.expenseMinor },
                        lineColor = lineColor,
                        detailed = true,
                        state = state,
                        chartHeight = 128.dp,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        series.points.chunked(3).forEach { rowPoints ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                rowPoints.forEach { point ->
                                    val isEndMonth = period is StatisticsPeriod.Month && point.month == period.yearMonth
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("分类趋势月份-${point.month}"),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "${point.month.monthValue}月",
                                            style = MiuixTheme.textStyles.footnote1,
                                            color = if (isEndMonth) MiuixTheme.colorScheme.onSurface
                                            else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            fontWeight = if (isEndMonth) FontWeight.Medium else FontWeight.Normal,
                                            maxLines = 1,
                                        )
                                        Text(
                                            text = statisticAmount(point.expenseMinor, state),
                                            style = MiuixTheme.textStyles.footnote1,
                                            fontWeight = if (isEndMonth) FontWeight.SemiBold else FontWeight.Medium,
                                            color = if (isEndMonth) lineColor else MiuixTheme.colorScheme.onSurface,
                                            textAlign = TextAlign.End,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier
                                                .weight(1f)
                                                .then(if (isEndMonth) Modifier.testTag("分类趋势末月金额") else Modifier),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun subcategoryDisplayLabel(
    categoryId: Long,
    rootCategoryId: Long?,
    rootName: String,
    categoriesById: Map<Long, Category>,
): String {
    if (categoryId == rootCategoryId) {
        val hasChildren = categoriesById.values.any { it.parentId == rootCategoryId }
        return if (hasChildren) "$rootName（直属）" else rootName
    }
    return categoriesById[categoryId]?.name ?: rootName
}

@Composable
internal fun StatisticsMonthlyTrendDetailScreen(
    direction: String,
    period: StatisticsPeriod,
    report: StatisticsSixMonthTrendReport,
    state: FoundationState,
    onPeriod: (StatisticsPeriod) -> Unit,
    onOpenMonthDetail: (YearMonth) -> Unit,
) {
    val isExpense = direction == "EXPENSE"
    val accentColor = if (isExpense) rememberExpenseColor() else rememberIncomeColor()
    val incomeColor = rememberIncomeColor()
    val expenseColor = rememberExpenseColor()
    val trend = report.value?.takeIf { report.period == period }
    val error = report.error?.takeIf { report.period == period }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .scrollEndHaptic()
            .overScrollVertical(onOffsetChanged = LocalCountOverscroll.current)
            .testTag(
                when {
                    period.isYear && isExpense -> "全年逐月支出详情列表"
                    period.isYear -> "全年逐月收入详情列表"
                    isExpense -> "逐月支出详情列表"
                    else -> "逐月收入详情列表"
                },
            ), state = rememberPageListState(), overscrollEffect = null,
        contentPadding = secondaryContentPadding(),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing),
    ) {
        item(key = "period-switcher") {
            PeriodSwitcherBar(period = period, onPeriod = onPeriod)
        }
        item(key = "trend-card") {
            Card(modifier = Modifier.fillMaxWidth().testTag("逐月趋势主卡"), insideMargin = PaddingValues(0.dp)) {
                Column(
                    modifier = Modifier.padding(CountUiDefaults.CardPadding),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when {
                        error != null -> Text(error, color = MiuixTheme.colorScheme.error)
                        trend == null -> Text(
                            text = "正在读取趋势",
                            style = MiuixTheme.textStyles.title2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        else -> {
                            val total = if (isExpense) trend.totalExpenseMinor else trend.totalIncomeMinor
                            val average = if (isExpense) trend.averageExpenseMinor else trend.averageIncomeMinor
                            val trendUnsettledOnly = isExpense &&
                                trend.points.all { it.expenseBillCount == 0L } &&
                                (trend.totalPendingCount > 0L || trend.totalConflictCount > 0L)
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = if (trendUnsettledOnly) "待确定" else statisticAmount(total, state),
                                    style = MiuixTheme.textStyles.title1,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (trendUnsettledOnly) MiuixTheme.colorScheme.onSurfaceVariantSummary else accentColor,
                                    modifier = Modifier.testTag("逐月趋势累计"),
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "${trend.points.size}个月平均${if (isExpense) "支出" else "收入"} ${if (trendUnsettledOnly) "待确定" else statisticAmount(average, state)}",
                                        style = MiuixTheme.textStyles.body2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.testTag("逐月趋势月均"),
                                    )
                                    if (isExpense && trend.totalPendingCount > 0L) StatusHintPill("待结算 · 未计入")
                                }
                            }
                            SixMonthSingleCurveChart(
                                points = trend.points.map { it.month to (if (isExpense) it.expenseMinor else it.incomeMinor) },
                                lineColor = accentColor,
                                detailed = true,
                                state = state,
                                chartHeight = 180.dp,
                            )
                        }
                    }
                }
            }
        }
        if (error == null && trend != null) {
            val descending = trend.points.asReversed()
            val maxAmount = descending.maxOfOrNull { if (isExpense) it.expenseMinor else it.incomeMinor }?.coerceAtLeast(1L) ?: 1L
            item(key = "monthly-list") {
                Card(modifier = Modifier.fillMaxWidth().testTag("逐月趋势列表"), insideMargin = PaddingValues(0.dp)) {
                    descending.forEachIndexed { index, point ->
                        if (index > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        val amount = if (isExpense) point.expenseMinor else point.incomeMinor
                        val billCount = if (isExpense) point.expenseBillCount else point.incomeBillCount
                        val pointUnsettledOnly = isExpense &&
                            point.expenseBillCount == 0L &&
                            (point.expensePendingCount > 0L || point.expenseConflictCount > 0L)
                        val momText = if (pointUnsettledOnly) "—" else if (isExpense) point.expenseMomText else point.incomeMomText
                        val momIncrease = if (pointUnsettledOnly) null else if (isExpense) point.expenseMomIncrease else point.incomeMomIncrease
                        val momColor = when (momIncrease) {
                            true -> incomeColor
                            false -> expenseColor
                            null -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                        }
                        val barRatio = if (pointUnsettledOnly || amount <= 0L) 0f else (amount.toDouble() / maxAmount.toDouble()).toFloat().coerceIn(0.05f, 1f)
                        BasicComponent(
                            insideMargin = CountUiDefaults.RowPadding,
                            startAction = {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(accentColor.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${point.month.monthValue}",
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accentColor,
                                    )
                                }
                            },
                            endActions = {
                                Text(
                                    text = "${billCount}笔",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                Spacer(Modifier.width(6.dp))
                                SmallTrailingChevron()
                            },
                            onClick = { onOpenMonthDetail(point.month) },
                            modifier = Modifier.testTag("趋势月份-${point.month}"),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = point.month.toString(),
                                        style = MiuixTheme.textStyles.body1,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = if (pointUnsettledOnly) "待确定" else statisticAmount(amount, state),
                                        style = MiuixTheme.textStyles.body1,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (pointUnsettledOnly) MiuixTheme.colorScheme.onSurfaceVariantSummary else MiuixTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = momText,
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = momColor,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(0.75f)
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(accentColor.copy(alpha = 0.12f)),
                                ) {
                                    if (barRatio > 0f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(barRatio)
                                                .fillMaxHeight()
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(accentColor),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun StatisticsSurplusTrendDetailScreen(
    period: StatisticsPeriod,
    report: StatisticsSixMonthTrendReport,
    state: FoundationState,
    onPeriod: (StatisticsPeriod) -> Unit,
) {
    val incomeColor = rememberIncomeColor()
    val expenseColor = rememberExpenseColor()
    val trend = report.value?.takeIf { report.period == period }
    val error = report.error?.takeIf { report.period == period }
    // Default "结余" (index 1); "收支" is index 0. Switching only affects the chart.
    var chartMode by rememberSaveable { mutableIntStateOf(1) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .scrollEndHaptic()
            .overScrollVertical(onOffsetChanged = LocalCountOverscroll.current)
            .testTag(if (period.isYear) "全年逐月收支详情列表" else "逐月收支详情列表"), state = rememberPageListState(), overscrollEffect = null,
        contentPadding = secondaryContentPadding(),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing),
    ) {
        item(key = "period-switcher") {
            PeriodSwitcherBar(period = period, onPeriod = onPeriod)
        }
        item(key = "top-summary") {
            val trendUnsettledOnly = trend != null &&
                trend.points.all { it.expenseBillCount == 0L } &&
                (trend.totalPendingCount > 0L || trend.totalConflictCount > 0L)
            Row(
                modifier = Modifier.fillMaxWidth().testTag("逐月收支汇总"),
                horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
            ) {
                SurplusSummaryTile(
                    title = "收入",
                    totalText = trend?.let { statisticAmount(it.totalIncomeMinor, state) } ?: "—",
                    averageText = trend?.let { "月均 ${statisticAmount(it.averageIncomeMinor, state)}" } ?: "",
                    amountColor = incomeColor,
                    modifier = Modifier.weight(1f).testTag("逐月收支-收入汇总"),
                )
                SurplusSummaryTile(
                    title = "支出",
                    totalText = when {
                        trend == null -> "—"
                        trendUnsettledOnly -> "待确定"
                        else -> statisticAmount(trend.totalExpenseMinor, state)
                    },
                    averageText = when {
                        trend == null -> ""
                        trendUnsettledOnly -> "月均 待确定"
                        else -> "月均 ${statisticAmount(trend.averageExpenseMinor, state)}"
                    },
                    amountColor = if (trendUnsettledOnly) MiuixTheme.colorScheme.onSurfaceVariantSummary else expenseColor,
                    modifier = Modifier.weight(1f).testTag("逐月收支-支出汇总"),
                )
                SurplusSummaryTile(
                    title = "结余",
                    totalText = when {
                        trend == null -> "—"
                        trendUnsettledOnly -> "待确定"
                        else -> signedStatisticAmount(trend.totalSurplusMinor, state)
                    },
                    averageText = when {
                        trend == null -> ""
                        trendUnsettledOnly -> "月均 待确定"
                        else -> "月均 ${signedStatisticAmount(trend.averageSurplusMinor, state)}"
                    },
                    amountColor = if (trendUnsettledOnly) MiuixTheme.colorScheme.onSurfaceVariantSummary else MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).testTag("逐月收支-结余汇总"),
                )
            }
        }
        item(key = "chart-card") {
            Card(modifier = Modifier.fillMaxWidth().testTag("逐月收支图表卡片"), insideMargin = PaddingValues(0.dp)) {
                Column(
                    modifier = Modifier.padding(CountUiDefaults.CardPadding),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when {
                        error != null -> Text(error, color = MiuixTheme.colorScheme.error)
                        trend == null -> Text(
                            text = "正在读取趋势",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        else -> {
                            if (chartMode == 0) {
                                SixMonthDualCurveChart(
                                    points = trend.points,
                                    state = state,
                                    chartHeight = 180.dp,
                                )
                            } else {
                                SixMonthSurplusCurveChart(
                                    points = trend.points.map { it.month to it.surplusMinor },
                                    detailed = true,
                                    state = state,
                                    chartHeight = 180.dp,
                                )
                            }
                            if (trend.totalPendingCount > 0L) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    StatusHintPill("待结算 · 未计入")
                                }
                            }
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                GlassTabRow(
                                    tabs = listOf("收支", "结余"),
                                    selectedIndex = chartMode,
                                    onSelect = { chartMode = it },
                                    backdrop = null,
                                    modifier = Modifier.widthIn(max = 220.dp).fillMaxWidth().testTag("收支结余切换"),
                                    colors = GlassTabRowDefaults.primaryColors().copy(
                                        selectedContentColor = MiuixTheme.colorScheme.onPrimary,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (error == null && trend != null) {
            item(key = "surplus-table") {
                Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = CountUiDefaults.CardInset, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "月份",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.weight(1.1f),
                        )
                        Text(
                            text = "收入",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "支出",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "结余",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(1.1f),
                        )
                    }
                    Card(modifier = Modifier.fillMaxWidth().testTag("逐月收支列表"), insideMargin = PaddingValues(0.dp)) {
                        val descending = trend.points.asReversed()
                        descending.forEachIndexed { index, point ->
                            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                            val pointUnsettledOnly = point.expenseBillCount == 0L &&
                                (point.expensePendingCount > 0L || point.expenseConflictCount > 0L)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = CountUiDefaults.CardInset, vertical = 12.dp)
                                    .testTag("收支行-${point.month}"),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = point.month.toString(),
                                    style = MiuixTheme.textStyles.body2,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1.1f),
                                )
                                Text(
                                    text = statisticAmount(point.incomeMinor, state),
                                    style = MiuixTheme.textStyles.body2,
                                    color = incomeColor,
                                    textAlign = TextAlign.End,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = if (pointUnsettledOnly) "待确定" else statisticAmount(point.expenseMinor, state),
                                    style = MiuixTheme.textStyles.body2,
                                    color = if (pointUnsettledOnly) MiuixTheme.colorScheme.onSurfaceVariantSummary else expenseColor,
                                    textAlign = TextAlign.End,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = if (pointUnsettledOnly) "待确定" else signedStatisticAmount(point.surplusMinor, state),
                                    style = MiuixTheme.textStyles.body2,
                                    fontWeight = FontWeight.Medium,
                                    color = if (pointUnsettledOnly) MiuixTheme.colorScheme.onSurfaceVariantSummary else MiuixTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.End,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1.1f),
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
private fun SurplusSummaryTile(
    title: String,
    totalText: String,
    averageText: String,
    amountColor: Color,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier, insideMargin = PaddingValues(0.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Text(
                text = totalText,
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.SemiBold,
                color = amountColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (averageText.isNotEmpty()) {
                Text(
                    text = averageText,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SmallTrailingChevron() {
    Icon(
        MiuixIcons.Symbol.ChevronForward.toImageVector(),
        contentDescription = null,
        modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
}

@Composable
private fun DonutShareChart(
    slices: List<ShareSlice>,
    palette: List<Color>,
    centerTitle: String,
    centerAmount: String,
    selectedIndex: Int?,
    onSelect: (Int) -> Unit,
) {
    val currentSelect by rememberUpdatedState(onSelect)
    val selectedSlice = selectedIndex?.let { slices.getOrNull(it) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Include the outer touch margin in the canvas so it also works at the cardinal points.
        val diameter = minOf(216.dp, maxWidth)
        val density = LocalDensity.current
        val tolerance = with(density) { 8.dp.toPx() }
        val arcs = remember(slices, diameter, density, selectedIndex) {
            with(density) {
                donutArcs(slices.map { it.amountMinor }, diameter.roundToPx() / 2f - tolerance,
                    stroke = 18.dp.toPx(), gap = 2.dp.toPx(), selectedIndex = selectedIndex, emphasis = 5.dp.toPx())
            }
        }
        val columns = if (maxWidth >= 284.dp * density.fontScale.coerceAtLeast(1f) && slices.size > 1) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
            val clearRadius = arcs.minOfOrNull { it.outerRadius - it.stroke - tolerance } ?: 0f
            DonutWithSummary(centerTitle, centerAmount, selectedSlice?.percentText, clearRadius) {
                Canvas(
                    Modifier.size(diameter).testTag("占比图").pointerInput(arcs, tolerance) {
                        detectTapGestures { point ->
                            arcs.sliceAt(point.x - size.width / 2f, point.y - size.height / 2f, tolerance)?.let(currentSelect)
                        }
                    },
                ) {
                    arcs.forEach { arc ->
                        val radius = arc.outerRadius - arc.stroke / 2f
                        drawArc(
                            color = shareSliceColor(slices[arc.index], arc.index, palette),
                            startAngle = arc.start - 90f,
                            sweepAngle = arc.sweep,
                            useCenter = false,
                            topLeft = Offset(center.x - radius, center.y - radius),
                            size = Size(radius * 2f, radius * 2f),
                            style = Stroke(width = arc.stroke, cap = StrokeCap.Butt),
                        )
                    }
                }
            }
            Column {
                slices.indices.chunked(columns).forEach { indices ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                        indices.forEach { index ->
                            val slice = slices[index]
                            val active = selectedIndex == index
                            val tint = if (active) MiuixTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else Color.Transparent
                            Row(
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(12.dp)).background(tint)
                                    .semantics { selected = active }
                                    .clickable(role = Role.Button, onClickLabel = if (active) "恢复总额" else "查看分类占比") {
                                        onSelect(index)
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(Modifier.size(9.dp).clip(CircleShape).background(shareSliceColor(slice, index, palette)))
                                Text(slice.name, Modifier.weight(1f), style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                                Text(slice.percentText, style = MiuixTheme.textStyles.footnote1)
                            }
                        }
                        if (indices.size < columns) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun DonutWithSummary(
    title: String,
    amount: String,
    percent: String?,
    clearRadius: Float,
    ring: @Composable () -> Unit,
) {
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            ring()
            Column(
                modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(title, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center)
                Text(amount, style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center, modifier = Modifier.testTag("占比中心金额"))
            }
            Text(percent ?: "合计", style = MiuixTheme.textStyles.body2, textAlign = TextAlign.Center)
        },
    ) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val chart = children[0].measure(loose)
        val caption = children[2].measure(loose)
        val gap = 4.dp.roundToPx()
        val width = constraints.maxWidth
        val hole = (2 * (clearRadius - gap)).toInt().coerceAtLeast(0)
        val extraHeight = if (percent != null) gap + caption.height else 0
        val captionWidth = if (percent != null) caption.width else 0
        val minWidth = maxOf(captionWidth, children[1].minIntrinsicWidth(Int.MAX_VALUE))
        val centerWidth = donutSummaryWidth(hole, minWidth) {
            children[1].minIntrinsicHeight(it) + extraHeight
        }
        val summary = children[1].measure(loose.copy(maxWidth = centerWidth ?: width))
        val contentHeight = summary.height + extraHeight
        val contentWidth = maxOf(summary.width, captionWidth)
        val fits = kotlin.math.hypot(contentWidth.toFloat(), contentHeight.toFloat()) <= hole
        val captionFits = kotlin.math.hypot(caption.width.toFloat(), caption.height.toFloat()) <= hole
        val height = when {
            fits -> chart.height
            captionFits -> chart.height + gap + summary.height
            else -> chart.height + gap + contentHeight
        }
        layout(width, height) {
            chart.placeRelative((width - chart.width) / 2, 0)
            val top = if (fits) (chart.height - contentHeight) / 2 else chart.height + gap
            summary.placeRelative((width - summary.width) / 2, top)
            if (!fits && captionFits) {
                caption.placeRelative((width - caption.width) / 2, (chart.height - caption.height) / 2)
            } else if (percent != null) {
                caption.placeRelative((width - caption.width) / 2, top + summary.height + gap)
            }
        }
    }
}

private fun shareSliceColor(slice: ShareSlice, index: Int, palette: List<Color>): Color {
    if (slice.categoryId == OTHER_SHARE_CATEGORY_ID || palette.size <= 1) return palette.last()
    return palette[index % (palette.size - 1)]
}

private fun statisticAmount(amount: Long, @Suppress("UNUSED_PARAMETER") state: FoundationState): String =
    Money.formatDisplay(amount)

private fun signedStatisticAmount(amount: Long, @Suppress("UNUSED_PARAMETER") state: FoundationState): String =
    Money.formatDisplay(amount)
