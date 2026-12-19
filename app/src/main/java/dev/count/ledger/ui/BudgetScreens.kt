package dev.count.ledger.ui

import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.count.ledger.core.Money
import dev.count.ledger.data.*
import java.time.LocalDate
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.Pin
import top.yukonga.miuix.kmp.symbol.toImageVector

private val BudgetPendingDotColor = Color(0xFFE9A139)

private fun formatBudgetPeriodLabel(
    scopeText: String,
    cycle: String,
    startDate: LocalDate,
    endDate: LocalDate,
    today: LocalDate,
): String {
    if (cycle == "MONTH") {
        return if (startDate.year == today.year) {
            "$scopeText · ${startDate.monthValue}月"
        } else {
            "$scopeText · ${startDate.year}年${startDate.monthValue}月"
        }
    }
    val startText = if (startDate.year == today.year && endDate.year == today.year) {
        startDate.toString().removePrefix("${startDate.year}-")
    } else {
        startDate.toString()
    }
    val endText = if (startDate.year == endDate.year) {
        endDate.toString().removePrefix("${endDate.year}-")
    } else {
        endDate.toString()
    }
    return "$scopeText · $startText 至 $endText"
}

@Composable
private fun BudgetPinnedBadge(homeVisible: Boolean, isDark: Boolean) {
    val bgColor = if (homeVisible) {
        MiuixTheme.colorScheme.primary.copy(alpha = if (isDark) 0.22f else 0.12f)
    } else {
        MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.12f)
    }
    val fgColor = when {
        !homeVisible -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        isDark -> lerp(MiuixTheme.colorScheme.primary, Color.White, 0.42f)
        else -> MiuixTheme.colorScheme.primary
    }
    val badgeText = if (homeVisible) "首页" else "首页已隐藏"
    val a11yText = if (homeVisible) "已固定到首页" else "已固定到首页（首页显示已关闭）"
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .padding(horizontal = 7.dp, vertical = 3.dp)
            .semantics(mergeDescendants = true) { contentDescription = a11yText },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = MiuixIcons.Symbol.Pin.toImageVector(),
            contentDescription = null,
            modifier = Modifier.size(11.dp),
            tint = fgColor,
        )
        Text(
            text = badgeText,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.SemiBold,
            color = fgColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun BudgetCompactProgressTrack(fillFraction: Float, isOverBudget: Boolean) {
    val trackColor = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.16f)
    val fillColor = if (isOverBudget) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.primary
    val clamped = fillFraction.coerceIn(0f, 1f)
    val pct = (clamped * 100f).toInt().coerceIn(0, 100)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(5.dp)
            .semantics {
                contentDescription = if (isOverBudget) "预算进度已超支" else "预算已用 ${pct}%"
            },
    ) {
        val radius = size.height / 2f
        val corner = CornerRadius(radius, radius)
        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = size,
            cornerRadius = corner,
        )
        if (clamped > 0f) {
            drawRoundRect(
                color = fillColor,
                topLeft = Offset.Zero,
                size = Size(size.width * clamped, size.height),
                cornerRadius = corner,
            )
        }
    }
}

@Composable
internal fun BudgetManagement(
    plans: List<BudgetPlan>,
    periods: BudgetPeriodsReport,
    progress: BudgetReport,
    today: LocalDate,
    state: FoundationState,
    busy: Boolean,
    onEdit: (BudgetPlan) -> Unit,
    onArchive: (BudgetPlan, Boolean) -> Unit,
    onTogglePin: (BudgetPlan) -> Unit,
) {
    val formatAmount: (Long) -> String = { minor -> Money.formatDisplay(minor) }
    val categoriesById = remember(state.categories) { state.categories.associateBy { it.id } }
    val isDark = LocalCountDarkTheme.current
    val primaryColor = MiuixTheme.colorScheme.primary
    val pinnedRowBg = primaryColor.copy(alpha = if (isDark) 0.09f else 0.045f)
    val effectivePinnedId = state.pinnedHomeBudgetId?.takeIf { id ->
        progress.error == null && progress.values.any { it.plan.id == id }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(secondaryContentPadding()),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing)) {
        periods.error?.let { Text(it, color = MiuixTheme.colorScheme.error) }
        progress.error?.let { Text(it, color = MiuixTheme.colorScheme.error) }
        if (plans.isEmpty()) Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "还没有预算")
        }
        listOf(false, true).forEach { archived ->
            val group = plans.filter { it.archived == archived }
            if (group.isNotEmpty()) {
                Text(if (archived) "已归档" else "进行中", style = MiuixTheme.textStyles.title4)
                Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    group.forEachIndexed { index, plan ->
                        if (index > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        val date = today.toString()
                        val active = periods.values.firstOrNull { it.planId == plan.id && it.startDate <= date && date < it.endDate }
                        val all = periods.values.filter { it.planId == plan.id }
                        val planProgress = progress.values.firstOrNull { it.plan.id == plan.id }
                        val isActive = !archived && periods.error == null && active != null
                        val isPinned = isActive && effectivePinnedId == plan.id
                        val showPinnedHighlight = isPinned && state.showHomeBudget
                        val scopeText = if (plan.scopeType == "TOTAL") "总额"
                        else plan.categoryId?.let { cid ->
                            categoriesById[cid]?.let { cat ->
                                val parent = cat.parentId?.let { pid -> categoriesById[pid]?.name }
                                if (parent != null) "$parent / ${cat.name}" else cat.name
                            }
                        } ?: "分类"
                        val summaryLine1 = when {
                            archived -> "已归档"
                            periods.error != null -> "期间读取失败"
                            active != null -> formatBudgetPeriodLabel(
                                scopeText = scopeText,
                                cycle = plan.cycle,
                                startDate = LocalDate.parse(active.startDate),
                                endDate = LocalDate.parse(active.endDate).minusDays(1),
                                today = today,
                            )
                            all.any { it.startDate > date } -> "未开始"
                            else -> "已结束"
                        }
                        val isOverBudget = planProgress != null && planProgress.remaining < 0L
                        val rowModifier = Modifier
                            .then(
                                if (showPinnedHighlight) {
                                    Modifier
                                        .background(pinnedRowBg)
                                        .clipToBounds()
                                        .drawWithContent {
                                            drawContent()
                                            val barWidth = 3.dp.toPx()
                                            val barInset = 12.dp.toPx()
                                            val barHeight = (size.height - barInset * 2f).coerceAtLeast(0f)
                                            if (barHeight > 0f) {
                                                drawRoundRect(
                                                    color = primaryColor,
                                                    topLeft = Offset(-barWidth, barInset),
                                                    size = Size(barWidth * 2f, barHeight),
                                                    cornerRadius = CornerRadius(barWidth, barWidth),
                                                )
                                            }
                                        }
                                } else {
                                    Modifier
                                },
                            )
                            .testTag("预算-${plan.id}")
                        BasicComponent(
                            insideMargin = CountUiDefaults.RowPadding,
                            onClick = if (archived || periods.error != null) null else { { onEdit(plan) } },
                            modifier = rowModifier,
                            bottomAction = {
                                Text(
                                    summaryLine1,
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                if (!archived && periods.error == null && active != null) {
                                    when {
                                        progress.error != null -> Text(
                                            progress.error,
                                            style = MiuixTheme.textStyles.body2,
                                            color = MiuixTheme.colorScheme.error,
                                        )
                                        planProgress != null -> {
                                            val overAmount = if (planProgress.remaining < 0L) {
                                                runCatching { Math.negateExact(planProgress.remaining) }.getOrNull()
                                            } else null
                                            val (heroLabel, heroValue) = when {
                                                planProgress.remaining < 0L && overAmount == null -> "异常" to "溢出"
                                                overAmount != null -> "已超支" to formatAmount(overAmount)
                                                else -> "剩余" to formatAmount(planProgress.remaining)
                                            }
                                            val fillFraction = if (active.limitMinor <= 0L) {
                                                0f
                                            } else {
                                                (planProgress.confirmed.toDouble() / active.limitMinor.toDouble())
                                                    .toFloat()
                                                    .coerceIn(0f, 1f)
                                            }
                                            FlowRow(
                                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                    verticalAlignment = Alignment.Bottom,
                                                ) {
                                                    Text(
                                                        text = heroLabel,
                                                        style = MiuixTheme.textStyles.footnote1,
                                                        color = if (isOverBudget) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                        modifier = Modifier.alignByBaseline(),
                                                    )
                                                    Text(
                                                        text = heroValue,
                                                        style = MiuixTheme.textStyles.title3,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = if (isOverBudget) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurface,
                                                        modifier = Modifier.alignByBaseline(),
                                                    )
                                                }
                                                Text(
                                                    text = "已用 ${formatAmount(planProgress.confirmed)} / ${formatAmount(active.limitMinor)}",
                                                    style = MiuixTheme.textStyles.footnote1,
                                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                    modifier = Modifier.align(Alignment.CenterVertically),
                                                )
                                            }
                                            Box(Modifier.padding(top = 6.dp)) {
                                                BudgetCompactProgressTrack(
                                                    fillFraction = fillFraction,
                                                    isOverBudget = isOverBudget,
                                                )
                                            }
                                            val hasPending = planProgress.pendingCount > 0L
                                            val hasConflict = planProgress.conflictCount > 0L
                                            val hasUnclassified = plan.scopeType == "CATEGORY" && planProgress.unclassifiedConfirmed > 0L
                                            if (hasPending || hasConflict || hasUnclassified) {
                                                FlowRow(
                                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                                ) {
                                                    if (hasPending) {
                                                        Row(
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                        ) {
                                                            Box(
                                                                Modifier
                                                                    .size(6.dp)
                                                                    .clip(CircleShape)
                                                                    .background(BudgetPendingDotColor),
                                                            )
                                                            Text(
                                                                text = "待结算 ${planProgress.pendingCount} 笔 · ${formatAmount(planProgress.pending)}",
                                                                style = MiuixTheme.textStyles.footnote1,
                                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                            )
                                                        }
                                                    }
                                                    if (hasConflict) {
                                                        Text(
                                                            text = "关联异常 ${planProgress.conflictCount} 笔",
                                                            style = MiuixTheme.textStyles.footnote1,
                                                            color = MiuixTheme.colorScheme.error,
                                                        )
                                                    }
                                                    if (hasUnclassified) {
                                                        Text(
                                                            text = "未分类已确认 ${formatAmount(planProgress.unclassifiedConfirmed)}",
                                                            style = MiuixTheme.textStyles.footnote1,
                                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        else -> Text(
                                            text = "额度 ${formatAmount(active.limitMinor)}",
                                            style = MiuixTheme.textStyles.body2,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            modifier = Modifier.padding(top = 4.dp),
                                        )
                                    }
                                }
                            },
                            endActions = {
                                CountGlassMenu(
                                    inline = true,
                                    enabled = !busy && periods.error == null,
                                    entry = DropdownEntry(
                                        items = buildList {
                                            if (isActive) {
                                                add(
                                                    DropdownItem(
                                                        text = if (isPinned) "取消固定到首页" else "固定到首页",
                                                        onClick = { onTogglePin(plan) },
                                                    ),
                                                )
                                            }
                                            add(
                                                DropdownItem(
                                                    text = if (archived) "恢复预算" else "归档预算",
                                                    onClick = { onArchive(plan, !plan.archived) },
                                                ),
                                            )
                                        },
                                    ),
                                ) {
                                    Icon(
                                        painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
                                        contentDescription = "预算操作",
                                        modifier = Modifier.size(CountUiDefaults.MenuGlyphSize),
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                                    )
                                }
                            },
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    plan.name,
                                    fontSize = MiuixTheme.textStyles.headline1.fontSize,
                                    fontWeight = FontWeight.Medium,
                                    color = MiuixTheme.colorScheme.onSurface,
                                )
                                if (isPinned) {
                                    BudgetPinnedBadge(homeVisible = state.showHomeBudget, isDark = isDark)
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
internal fun BudgetEditor(original: BudgetPlan?, periods: BudgetPeriodsReport, today: LocalDate, state: FoundationState,
    busy: Boolean, model: FoundationViewModel, onBack: () -> Unit) {
    val current = periods.values.firstOrNull { it.planId == original?.id && it.startDate <= today.toString() && today.toString() < it.endDate }
        ?: periods.values.firstOrNull { it.planId == original?.id }
    var name by rememberSaveable(original?.id) { mutableStateOf(original?.name ?: "") }
    var scope by rememberSaveable(original?.id) { mutableStateOf(original?.scopeType ?: "TOTAL") }
    var category by rememberSaveable(original?.id) { mutableStateOf(original?.categoryId?.toString() ?: "") }
    var cycle by rememberSaveable(original?.id) { mutableStateOf(original?.cycle ?: "MONTH") }
    var start by rememberSaveable(original?.id) { mutableStateOf(current?.startDate ?: today.withDayOfMonth(1).toString()) }
    var end by rememberSaveable(original?.id) { mutableStateOf(current?.let { LocalDate.parse(it.endDate).minusDays(1).toString() } ?: today.withDayOfMonth(today.lengthOfMonth()).toString()) }
    var amount by rememberSaveable(original?.id, current?.id) { mutableStateOf(current?.let { Money.format(it.limitMinor) } ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    val selectableCategories = remember(state.categories) { filterSelectableCategories(state.categories, "EXPENSE") }
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
        .navigationBarsPadding().padding(start = CountUiDefaults.PagePadding, end = CountUiDefaults.PagePadding, top = countTopPadding() + 16.dp),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
        periods.error?.let { Text(it, color = MiuixTheme.colorScheme.error) }
        FormText(name, { name = it }, "预算名称")
        if (original == null) {
            ChoiceField("预算范围", scope, listOf("TOTAL" to "总额", "CATEGORY" to "分类"), modifier = Modifier.testTag("预算范围")) { scope = it; category = "" }
            if (scope == "CATEGORY") {
                CategoryPickerField(
                    label = "预算分类",
                    selectedId = category.toLongOrNull(),
                    categories = selectableCategories,
                    allCategories = state.categories,
                    allowUncategorized = false,
                ) { category = it?.toString().orEmpty() }
            }
            ChoiceField("预算周期", cycle, listOf("MONTH" to "每月", "CUSTOM" to "自定义"), modifier = Modifier.testTag("预算周期")) { cycle = it }
        } else Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "范围 / 周期",
                summary = "${if (scope == "TOTAL") "总额" else formatCategoryDisplay(state.categories, category.toLongOrNull(), "")} · ${if (cycle == "MONTH") "每月" else "自定义"}")
        }
        FormText(amount, { amount = it }, "预算额度", KeyboardType.Decimal)
        if (cycle == "MONTH") {
            val (from, until) = monthRange(today)
            Text("本期 $from 至 ${until.minusDays(1)}", modifier = Modifier.testTag("预算本期"))
        }
        if (cycle == "CUSTOM") {
            DateTimePickerField(start, "预算开始日期", includeTime = false, modifier = Modifier.testTag("预算开始日期")) { start = it }
            DateTimePickerField(end, "预算结束日期", includeTime = false, modifier = Modifier.testTag("预算结束日期")) { end = it }
        }
        error?.let { Text(it, color = MiuixTheme.colorScheme.error) }
        Button(colors = ButtonDefaults.buttonColorsPrimary(), enabled = !busy && periods.error == null && amount.isNotBlank(), modifier = Modifier.fillMaxWidth().testTag("保存预算"),
            onClick = {
                try {
                    val from = if (cycle == "MONTH") today.withDayOfMonth(1) else LocalDate.parse(start)
                    val until = if (cycle == "MONTH") from.plusMonths(1) else LocalDate.parse(end).plusDays(1)
                    error = null
                    model.saveBudget(original, name, scope, category.toLongOrNull(), cycle, from, until, amount,
                        onError = { error = it }, done = onBack)
                } catch (failure: Exception) { error = failure.message ?: "日期无效" }
            }) { Text("保存") }
        Spacer(Modifier.height(24.dp))
    }
}
