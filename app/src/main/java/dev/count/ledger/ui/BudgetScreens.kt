package dev.count.ledger.ui

import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
                        val scopeText = if (plan.scopeType == "TOTAL") "总额"
                        else plan.categoryId?.let { cid ->
                            categoriesById[cid]?.let { cat ->
                                val parent = cat.parentId?.let { pid -> categoriesById[pid]?.name }
                                if (parent != null) "$parent / ${cat.name}" else cat.name
                            }
                        } ?: "分类"
                        val status = when {
                            archived -> "已归档"
                            periods.error != null -> "期间读取失败"
                            active != null -> {
                                val startDate = LocalDate.parse(active.startDate)
                                val endDate = LocalDate.parse(active.endDate).minusDays(1)
                                val endText = if (startDate.year == endDate.year) {
                                    endDate.toString().removePrefix("${endDate.year}-")
                                } else {
                                    endDate.toString()
                                }
                                val line1 = "$scopeText · 本期 $startDate 至 $endText"
                                val line2 = when {
                                    progress.error != null -> progress.error
                                    planProgress != null -> {
                                        val overAmount = if (planProgress.remaining < 0L) {
                                            runCatching { Math.negateExact(planProgress.remaining) }.getOrNull()
                                        } else null
                                        val remainingText = when {
                                            planProgress.remaining < 0L && overAmount == null -> "预算金额超出整数范围"
                                            overAmount != null -> "已超支 ${formatAmount(overAmount)}"
                                            else -> "剩余 ${formatAmount(planProgress.remaining)}"
                                        }
                                        "额度 ${formatAmount(active.limitMinor)} · 已用 ${formatAmount(planProgress.confirmed)} · $remainingText"
                                    }
                                    else -> "额度 ${formatAmount(active.limitMinor)}"
                                }
                                val line3 = if (progress.error == null && planProgress != null) {
                                    buildList {
                                        if (planProgress.pendingCount > 0L) {
                                            add("待结算 ${planProgress.pendingCount} 笔 · 临时净额 ${formatAmount(planProgress.pending)}")
                                        }
                                        if (planProgress.conflictCount > 0L) {
                                            add("关联异常 ${planProgress.conflictCount} 笔")
                                        }
                                        if (plan.scopeType == "CATEGORY" && planProgress.unclassifiedConfirmed > 0L) {
                                            add("未分类已确认 ${formatAmount(planProgress.unclassifiedConfirmed)}")
                                        }
                                    }.joinToString(" · ").takeIf { it.isNotEmpty() }
                                } else null
                                listOfNotNull(line1, line2, line3).joinToString("\n")
                            }
                            all.any { it.startDate > date } -> "未开始"
                            else -> "已结束"
                        }
                        BasicComponent(
                            insideMargin = CountUiDefaults.RowPadding,
                            onClick = if (archived || periods.error != null) null else { { onEdit(plan) } },
                            modifier = Modifier.testTag("预算-${plan.id}"),
                            bottomAction = {
                                val lines = status.split('\n')
                                Text(lines.first(), fontSize = MiuixTheme.textStyles.body2.fontSize,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                if (lines.size > 1) {
                                    Row(Modifier.fillMaxWidth()) {
                                        lines[1].split(" · ").forEach { item ->
                                            Text(item, modifier = Modifier.weight(1f),
                                                fontSize = MiuixTheme.textStyles.body2.fontSize,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                        }
                                    }
                                }
                                if (lines.size > 2) {
                                    Text(lines.drop(2).joinToString("\n"), fontSize = MiuixTheme.textStyles.body2.fontSize,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                }
                                if (isPinned) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
                                    ) {
                                        Icon(MiuixIcons.Symbol.Pin.toImageVector(), contentDescription = null,
                                            modifier = Modifier.size(CountUiDefaults.TrailingIconSize),
                                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                        Text(
                                            if (state.showHomeBudget) "已固定到首页" else "已固定到首页（首页显示已关闭）",
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            style = MiuixTheme.textStyles.footnote1,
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
                            Text(plan.name, fontSize = MiuixTheme.textStyles.headline1.fontSize,
                                fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurface)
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
