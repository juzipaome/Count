package dev.count.ledger.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.count.ledger.core.Money
import dev.count.ledger.data.BudgetPlan
import dev.count.ledger.data.BudgetProgress
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class HomeBudgetStateKind {
    LOADING,
    ERROR,
    HIDDEN,
    NONE_ACTIVE,
    NEEDS_SELECTION,
    ACTIVE,
}

internal data class HomeBudgetTrackState(
    val fillFraction: Float,
    val planMarkerFraction: Float,
    val isOverBudget: Boolean,
)

internal data class HomeOverviewNotice(val text: String, val isError: Boolean = false)

internal data class HomeOverviewPresentation(
    val budgetState: HomeBudgetStateKind,
    val showBudgetSection: Boolean,
    val budgetTitle: String?,
    val budgetSubtitle: String?,
    val budgetLimitText: String? = null,
    val budgetUsedText: String?,
    val budgetRemainingLabel: String?,
    val budgetRemainingText: String?,
    val budgetIsOver: Boolean,
    val budgetTrack: HomeBudgetTrackState?,
    val budgetIsError: Boolean,
    val monthlyExpenseText: String,
    val monthlySurplusText: String,
    val overviewIsError: Boolean,
    val notices: List<HomeOverviewNotice>,
)

internal fun computeBudgetTrackState(
    confirmedMinor: Long,
    limitMinor: Long,
    startDate: LocalDate,
    endExclusive: LocalDate,
    today: LocalDate,
    hidden: Boolean,
): HomeBudgetTrackState {
    val totalDays = ChronoUnit.DAYS.between(startDate, endExclusive)
    val elapsedDays = when {
        totalDays <= 0L || today.isBefore(startDate) -> 0L
        else -> (ChronoUnit.DAYS.between(startDate, today) + 1L).coerceIn(0L, totalDays)
    }
    val planMarkerFraction = if (totalDays <= 0L) 0f
    else (elapsedDays.toDouble() / totalDays.toDouble()).toFloat().coerceIn(0f, 1f)

    if (hidden) {
        return HomeBudgetTrackState(
            fillFraction = 0f,
            planMarkerFraction = planMarkerFraction,
            isOverBudget = false,
        )
    }

    val isOverBudget = confirmedMinor > limitMinor
    val fillFraction = when {
        confirmedMinor <= 0L -> 0f
        limitMinor <= 0L -> 1f
        else -> (confirmedMinor.toDouble() / limitMinor.toDouble()).toFloat().coerceIn(0f, 1f)
    }
    return HomeBudgetTrackState(
        fillFraction = fillFraction,
        planMarkerFraction = planMarkerFraction,
        isOverBudget = isOverBudget,
    )
}

internal fun presentHomeOverview(
    month: YearMonth,
    state: FoundationState,
    @Suppress("UNUSED_PARAMETER") budgetPlans: List<BudgetPlan>,
    budgetProgress: BudgetReport,
    budgetPeriods: BudgetPeriodsReport,
    homeOverview: HomeMonthlyReport,
    today: LocalDate = month.atDay(1),
): HomeOverviewPresentation {
    val formatAmount: (Long) -> String = { minor -> Money.formatDisplay(minor) }

    val budgetError = budgetProgress.error ?: budgetPeriods.error
    val activeBudgets = if (state.showHomeBudget && budgetError == null && budgetProgress.loaded) {
        budgetProgress.values
    } else emptyList()
    val pinnedMatch = state.pinnedHomeBudgetId?.let { pinnedId ->
        activeBudgets.firstOrNull { it.plan.id == pinnedId }
    }
    val selectedBudget: BudgetProgress? = when {
        !state.showHomeBudget || budgetError != null || !budgetProgress.loaded -> null
        pinnedMatch != null -> pinnedMatch
        activeBudgets.size == 1 -> activeBudgets.single()
        else -> null
    }

    val budgetState: HomeBudgetStateKind
    val budgetTitle: String?
    var budgetSubtitle: String? = null
    var budgetLimitText: String? = null
    var budgetUsedText: String? = null
    var budgetRemainingLabel: String? = null
    var budgetRemainingText: String? = null
    var budgetIsOver = false
    var budgetTrack: HomeBudgetTrackState? = null
    var budgetIsError = false

    if (!state.showHomeBudget) {
        budgetState = HomeBudgetStateKind.HIDDEN
        budgetTitle = null
    } else if (budgetError != null) {
        budgetState = HomeBudgetStateKind.ERROR
        budgetTitle = "预算读取失败"
        budgetSubtitle = budgetError
        budgetIsError = true
    } else if (!budgetProgress.loaded) {
        budgetState = HomeBudgetStateKind.LOADING
        budgetTitle = null
    } else if (selectedBudget != null) {
        val overAmount = try {
            if (selectedBudget.remaining < 0L) Math.negateExact(selectedBudget.remaining) else null
        } catch (_: ArithmeticException) {
            null
        }
        if (selectedBudget.remaining < 0L && overAmount == null) {
            budgetState = HomeBudgetStateKind.ERROR
            budgetTitle = "预算读取失败"
            budgetSubtitle = "预算金额超出整数范围"
            budgetIsError = true
        } else {
            budgetState = HomeBudgetStateKind.ACTIVE
            budgetTitle = selectedBudget.plan.name
            budgetLimitText = formatAmount(selectedBudget.period.limitMinor)
            budgetUsedText = formatAmount(selectedBudget.confirmed)
            val isOver = overAmount != null
            budgetIsOver = isOver
            budgetRemainingLabel = if (!isOver) "剩余" else "已超支"
            budgetRemainingText = if (overAmount != null) formatAmount(overAmount) else formatAmount(selectedBudget.remaining)
            budgetTrack = computeBudgetTrackState(
                confirmedMinor = selectedBudget.confirmed,
                limitMinor = selectedBudget.period.limitMinor,
                startDate = LocalDate.parse(selectedBudget.period.startDate),
                endExclusive = LocalDate.parse(selectedBudget.period.endDate),
                today = today,
                hidden = false,
            )
        }
    } else if (activeBudgets.size > 1) {
        budgetState = HomeBudgetStateKind.NEEDS_SELECTION
        budgetTitle = "选择首页预算"
        budgetSubtitle = "去预算管理选一个固定到首页"
    } else {
        budgetState = HomeBudgetStateKind.NONE_ACTIVE
        budgetTitle = null
    }

    val showBudgetSection = budgetState == HomeBudgetStateKind.ACTIVE ||
        budgetState == HomeBudgetStateKind.NEEDS_SELECTION ||
        budgetState == HomeBudgetStateKind.ERROR

    val matchedOverview = homeOverview.value?.takeIf { homeOverview.month == month }
    val matchedOverviewError = homeOverview.error?.takeIf { homeOverview.month == month }
    val overviewIsError = matchedOverviewError != null
    val unsettledOnly = matchedOverview != null &&
        matchedOverview.finalExpenseCount == 0L &&
        (matchedOverview.pendingCount > 0L || matchedOverview.conflictCount > 0L)

    val monthlyExpenseText: String
    val monthlySurplusText: String
    when {
        matchedOverviewError != null -> {
            monthlyExpenseText = "读取失败"
            monthlySurplusText = "读取失败"
        }
        matchedOverview == null -> {
            monthlyExpenseText = "读取中"
            monthlySurplusText = "读取中"
        }
        unsettledOnly -> {
            monthlyExpenseText = "待确定"
            monthlySurplusText = "待确定"
        }
        else -> {
            monthlyExpenseText = formatAmount(matchedOverview.confirmedExpenseMinor)
            monthlySurplusText = formatAmount(matchedOverview.confirmedSurplusMinor)
        }
    }

    val notices = buildList {
        if (matchedOverviewError != null) {
            add(HomeOverviewNotice(matchedOverviewError, isError = true))
        }
        val hasConflict = !budgetIsError && (
            (selectedBudget?.conflictCount ?: 0L) > 0L ||
                (matchedOverview?.conflictCount ?: 0L) > 0L
            )
        if (hasConflict) {
            add(HomeOverviewNotice("有关联异常支出"))
        }
    }

    return HomeOverviewPresentation(
        budgetState = budgetState,
        showBudgetSection = showBudgetSection,
        budgetTitle = budgetTitle,
        budgetSubtitle = budgetSubtitle,
        budgetLimitText = budgetLimitText,
        budgetUsedText = budgetUsedText,
        budgetRemainingLabel = budgetRemainingLabel,
        budgetRemainingText = budgetRemainingText,
        budgetIsOver = budgetIsOver,
        budgetTrack = budgetTrack,
        budgetIsError = budgetIsError,
        monthlyExpenseText = monthlyExpenseText,
        monthlySurplusText = monthlySurplusText,
        overviewIsError = overviewIsError,
        notices = notices,
    )
}

@Composable
internal fun HomeOverviewCard(
    month: YearMonth,
    state: FoundationState,
    budgetPlans: List<BudgetPlan>,
    budgetProgress: BudgetReport,
    budgetPeriods: BudgetPeriodsReport,
    homeOverview: HomeMonthlyReport,
    today: LocalDate = month.atDay(1),
    onManageBudget: () -> Unit = {},
) {
    val presentation = presentHomeOverview(month, state, budgetPlans, budgetProgress, budgetPeriods, homeOverview, today)
    if (presentation.showBudgetSection) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .navTransitionSource(
                    route = CountRoute.Budgets,
                    containerColor = MiuixTheme.colorScheme.surfaceContainer,
                    cornerRadius = CardDefaults.CornerRadius,
                    sourceKey = "home-overview-card",
                )
                .semantics { role = Role.Button }
                .testTag("首页概览卡片"),
            insideMargin = CountUiDefaults.CardPadding,
            showIndication = true,
            onClick = onManageBudget,
        ) {
            HomeOverviewCardContent(presentation)
        }
    } else {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("首页概览卡片"),
            insideMargin = CountUiDefaults.CardPadding,
        ) {
            HomeOverviewCardContent(presentation)
        }
    }
}

@Composable
private fun HomeOverviewCardContent(presentation: HomeOverviewPresentation) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (presentation.showBudgetSection) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                presentation.budgetTitle?.let { title ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
                    ) {
                        Text(
                            text = title,
                            style = MiuixTheme.textStyles.title4,
                            fontWeight = FontWeight.SemiBold,
                            color = if (presentation.budgetIsError) MiuixTheme.colorScheme.error else Color.Unspecified,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).testTag("首页概览-预算标题"),
                        )
                        if (presentation.budgetLimitText != null) {
                            Text(
                                text = "额度 ${presentation.budgetLimitText}",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                                modifier = Modifier.testTag("首页概览-预算额度"),
                            )
                            FormChoiceChevron()
                        }
                    }
                }
                presentation.budgetSubtitle?.let { subtitle ->
                    Text(
                        text = subtitle,
                        style = MiuixTheme.textStyles.body2,
                        color = if (presentation.budgetIsError) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.testTag("首页概览-预算说明"),
                    )
                }
                if (presentation.budgetState == HomeBudgetStateKind.ACTIVE &&
                    presentation.budgetUsedText != null &&
                    presentation.budgetRemainingLabel != null &&
                    presentation.budgetRemainingText != null &&
                    presentation.budgetTrack != null
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = presentation.budgetRemainingLabel,
                                style = MiuixTheme.textStyles.body2,
                                color = if (presentation.budgetIsOver) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.testTag("首页概览-预算状态标签"),
                            )
                            Text(
                                text = presentation.budgetRemainingText,
                                style = MiuixTheme.textStyles.title1,
                                fontWeight = FontWeight.SemiBold,
                                color = if (presentation.budgetIsOver) MiuixTheme.colorScheme.error else Color.Unspecified,
                                modifier = Modifier.testTag("首页概览-预算剩余"),
                            )
                        }
                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "已用",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                textAlign = TextAlign.End,
                            )
                            Text(
                                text = presentation.budgetUsedText,
                                style = MiuixTheme.textStyles.headline1,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.End,
                                modifier = Modifier.testTag("首页概览-预算已用"),
                            )
                        }
                    }
                    BudgetProgressTrack(track = presentation.budgetTrack)
                }
                if (presentation.notices.isNotEmpty()) {
                    HomeOverviewNotices(presentation.notices)
                }
            }
            HorizontalDivider()
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing / 2),
            ) {
                Text(
                    text = "本月支出",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Start,
                )
                Text(
                    text = presentation.monthlyExpenseText,
                    style = MiuixTheme.textStyles.headline1,
                    color = if (presentation.overviewIsError) MiuixTheme.colorScheme.error else Color.Unspecified,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.testTag("首页概览-本月支出"),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing / 2),
            ) {
                Text(
                    text = "本月结余",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.End,
                )
                Text(
                    text = presentation.monthlySurplusText,
                    style = MiuixTheme.textStyles.headline1,
                    color = if (presentation.overviewIsError) MiuixTheme.colorScheme.error else Color.Unspecified,
                    textAlign = TextAlign.End,
                    modifier = Modifier.testTag("首页概览-本月结余"),
                )
            }
        }
        if (!presentation.showBudgetSection && presentation.notices.isNotEmpty()) {
            HomeOverviewNotices(presentation.notices)
        }
    }
}

@Composable
private fun HomeOverviewNotices(notices: List<HomeOverviewNotice>) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag("首页概览-状态提示"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        notices.forEach { notice ->
            Text(
                text = notice.text,
                style = MiuixTheme.textStyles.footnote1,
                color = if (notice.isError) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun BudgetProgressTrack(track: HomeBudgetTrackState) {
    // Miuix 0.9.5-beta01 LinearProgressIndicator lacks a plan marker and maps progress to [height, width].
    // Reuse MiuixTheme color roles over a single [0, width] scale for actual fill and date marker alignment.
    val trackColor = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.16f)
    val fillColor = if (track.isOverBudget) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.primary
    val markerColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.78f)
    val haloColor = MiuixTheme.colorScheme.surfaceContainer
    val fillPercent = (track.fillFraction * 100f).toInt().coerceIn(0, 100)
    val planPercent = (track.planMarkerFraction * 100f).toInt().coerceIn(0, 100)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(16.dp)
            .semantics {
                contentDescription = if (track.isOverBudget) {
                    "预算进度已超支，时间进度 ${planPercent}%"
                } else {
                    "预算已用 ${fillPercent}%，竖线表示时间进度 ${planPercent}%"
                }
            }
            .testTag("首页概览-预算轨道"),
    ) {
        val trackHeight = 8.dp.toPx()
        val trackTop = (size.height - trackHeight) / 2f
        val cornerRadius = trackHeight / 2f
        val trackPath = Path().apply {
            addRoundRect(
                RoundRect(
                    left = 0f,
                    top = trackTop,
                    right = size.width,
                    bottom = trackTop + trackHeight,
                    cornerRadius = CornerRadius(cornerRadius, cornerRadius),
                ),
            )
        }
        drawPath(path = trackPath, color = trackColor)
        if (track.fillFraction > 0f) {
            val fillWidth = (size.width * track.fillFraction).coerceIn(0f, size.width)
            clipPath(trackPath) {
                drawRoundRect(
                    color = fillColor,
                    topLeft = Offset(0f, trackTop),
                    size = Size(fillWidth, trackHeight),
                    cornerRadius = CornerRadius(cornerRadius, cornerRadius),
                )
            }
        }
        val markerWidth = 2.dp.toPx()
        val haloWidth = 4.dp.toPx()
        val markerHalf = markerWidth / 2f
        val markerX = (size.width * track.planMarkerFraction)
            .coerceIn(markerHalf, (size.width - markerHalf).coerceAtLeast(markerHalf))
        val markerHeight = 14.dp.toPx()
        val markerTop = (size.height - markerHeight) / 2f
        val markerBottom = markerTop + markerHeight
        drawLine(
            color = haloColor,
            start = Offset(markerX, markerTop),
            end = Offset(markerX, markerBottom),
            strokeWidth = haloWidth,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = markerColor,
            start = Offset(markerX, markerTop),
            end = Offset(markerX, markerBottom),
            strokeWidth = markerWidth,
            cap = StrokeCap.Round,
        )
    }
}
