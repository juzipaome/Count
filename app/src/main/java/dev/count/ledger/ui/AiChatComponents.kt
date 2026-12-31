package dev.count.ledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.count.ledger.data.StatisticsPeriod
import java.net.URI
import java.time.LocalDate
import java.time.YearMonth
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ai
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Pause
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Send
import top.yukonga.miuix.kmp.icon.symbol.Wallet
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun AiStatsScope.fullPeriod(): StatisticsPeriod? {
    val first = LocalDate.parse(start)
    val month = YearMonth.from(first)
    return when {
        first.dayOfYear == 1 && end == first.withDayOfYear(first.lengthOfYear()).toString() -> StatisticsPeriod.Year(first.year)
        first.dayOfMonth == 1 && end == month.atEndOfMonth().toString() -> StatisticsPeriod.Month(month)
        else -> null
    }
}

@Composable
internal fun ChatRangeButton(range: AiStatsScope, temporary: Boolean, data: AiStatsData?, enabled: Boolean, onClick: () -> Unit) {
    val direction = when (range.direction) {
        "EXPENSE" -> "支出"
        "INCOME" -> "收入"
        else -> "全部收支"
    }
    val label = buildString {
        if (temporary) append("临时 · ")
        append(range.fullPeriod()?.displayLabel ?: "${range.start} 至 ${range.end}").append(" · ").append(direction)
        if (range.categoryId != null) {
            append(" · ").append(data?.payload?.optString("category") ?: "所选分类")
            if (range.categoryExact) append("（仅本级）")
        }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.PagePadding), contentAlignment = Alignment.Center) {
        Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(50),
            color = MiuixTheme.colorScheme.surfaceContainer) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(label, style = MiuixTheme.textStyles.body2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                Icon(MiuixIcons.Symbol.ChevronForward.toImageVector(), "选择分析范围", Modifier.size(16.dp).rotate(90f))
            }
        }
    }
}

@Composable
internal fun ChatRangeSheet(show: Boolean, range: AiStatsScope, original: AiStatsScope, summary: String?,
    onDismiss: () -> Unit, onSelect: (AiStatsScope) -> Unit) {
    CountGlassBottomSheet(show, "分析范围", onDismissRequest = onDismiss) {
        val date = LocalDate.parse(range.start)
        var year by rememberSaveable(show, range) { mutableIntStateOf(date.year) }
        var month by rememberSaveable(show, range) { mutableIntStateOf(if (range.fullPeriod() is StatisticsPeriod.Year) 0 else date.monthValue) }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(CountUiDefaults.CardPadding),
            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            Text(summary ?: "正在读取本地统计…", style = MiuixTheme.textStyles.body2)
            StatisticsPeriodWheels(year, month, { year = it }, { month = it })
            Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                if (range == original) TextButton("取消", onDismiss, Modifier.weight(1f))
                else TextButton("恢复原范围", { onSelect(original) }, Modifier.weight(1f))
                TextButton("切换周期", {
                    onSelect(analysisScope(range, if (month == 0) year.toString() else YearMonth.of(year, month).toString()))
                }, Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

@Composable
internal fun ChatStarters(incomeOnly: Boolean, signals: List<String>, report: String, enabled: Boolean,
    fill: (String) -> Unit, fillReport: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.CardInset, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(MiuixIcons.Symbol.Ai.toImageVector(), null, Modifier.size(44.dp), tint = MiuixTheme.colorScheme.primary)
        Text("想了解哪笔账？", style = MiuixTheme.textStyles.title2, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(bottom = 12.dp))
        val analysis = if (incomeOnly) "我的收入主要来自哪里？" else "哪些开销最值得留意？"
        ChatSuggestion(MiuixIcons.Symbol.DigitalStatistics.toImageVector(), analysis, enabled) { fill(analysis) }
        val lookup = if (incomeOnly) "收入明细" else "预算还有多少？"
        ChatSuggestion(MiuixIcons.Symbol.Wallet.toImageVector(), lookup, enabled) { fill(lookup) }
        signals.forEach { label ->
            ChatSuggestion(MiuixIcons.Symbol.Search.toImageVector(), "查看${label}候选", enabled) { fill(label) }
        }
        ChatSuggestion(MiuixIcons.Symbol.Document.toImageVector(), "生成$report", enabled, fillReport)
    }
}

@Composable
private fun ChatSuggestion(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, color = MiuixTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(22.dp)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Icon(icon, null, Modifier.size(18.dp), tint = MiuixTheme.colorScheme.primary)
            Text(label, style = MiuixTheme.textStyles.body1)
        }
    }
}

@Composable
internal fun ChatExchange(question: String, answer: String, stats: AiStatsData?, stale: Boolean = false,
    ids: List<Long> = emptyList(), open: (Long) -> Unit = {}, review: (Long) -> Unit = {}) {
    val colors = MiuixTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.fillMaxWidth().padding(start = 44.dp), contentAlignment = Alignment.CenterEnd) {
            Surface(shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp), color = colors.primary.copy(alpha = 0.14f)) {
                SelectionContainer {
                    Text(question, modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                        style = MiuixTheme.textStyles.body1, lineHeight = 24.sp)
                }
            }
        }
        Column(Modifier.padding(horizontal = CountUiDefaults.CardInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Count AI", style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.SemiBold, color = colors.primary)
            AiAnswerContent(answer, stats)
            if (stale) StatusHintPill("账单已变化，建议重新分析")
        }
        if (ids.isNotEmpty()) {
            var expanded by rememberSaveable(ids) { mutableStateOf(false) }
            Card {
                BasicComponent(title = "相关明细 · ${ids.size} 笔", insideMargin = CountUiDefaults.RowPadding,
                    onClick = { expanded = !expanded }, endActions = {
                        Icon(MiuixIcons.Symbol.ChevronForward.toImageVector(),
                            if (expanded) "收起" else "展开", Modifier.size(18.dp).rotate(if (expanded) -90f else 90f))
                    })
                if (expanded) ids.forEachIndexed { index, id ->
                    BasicComponent(title = "明细 ${index + 1}", insideMargin = CountUiDefaults.RowPadding,
                        onClick = { open(id) }, endActions = { TextButton("核对分类和备注", { review(id) }) })
                }
            }
        }
    }
}

// Miuix rc06 TextFieldSection.kt (Apache-2.0, compose-miuix-ui contributors).
@Composable
internal fun ChatComposer(question: TextFieldState, host: String, details: Boolean, busy: Boolean,
    answering: Boolean, ready: Boolean, onDetails: (Boolean) -> Unit, send: () -> Unit, stop: () -> Unit) {
    var confirmDetails by remember { mutableStateOf(false) }
    val colors = MiuixTheme.colorScheme
    val canSend = ready && question.text.isNotBlank()
    val provider = remember(host) { runCatching { URI(host).authority }.getOrNull().orEmpty() }
    Column(Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.PagePadding).padding(bottom = 6.dp)) {
        TextField(
            state = if (answering) rememberTextFieldState() else question,
            label = if (answering) "正在分析…" else "问问你的账单",
            enabled = !busy, useLabelAsPlaceholder = true,
            modifier = Modifier.fillMaxWidth(),
            inputTransformation = keepTextPrefix(1200),
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
            colors = TextFieldDefaults.textFieldColors(backgroundColor = colors.surfaceContainer, labelColor = countTextFieldColors().labelColor),
            cornerRadius = 28.dp, insideMargin = DpSize(18.dp, 16.dp),
            trailingIcon = {
                IconButton(onClick = if (busy) stop else send, enabled = busy || canSend,
                    modifier = Modifier.padding(6.dp), cornerRadius = 24.dp,
                    backgroundColor = if (busy || canSend) colors.primary else colors.secondaryContainer) {
                    Icon(if (busy) MiuixIcons.Symbol.Pause.toImageVector() else MiuixIcons.Symbol.Send.toImageVector(),
                        if (busy) "停止" else "发送", Modifier.size(22.dp),
                        tint = if (busy || canSend) colors.onPrimary else colors.onSurfaceVariantSummary)
                }
            },
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(onClick = { if (details) onDetails(false) else confirmDetails = true },
                enabled = !busy, shape = RoundedCornerShape(50),
                color = if (details) colors.primaryContainer else colors.surface) {
                Text(if (details) "已附带明细" else "＋ 附带明细", style = MiuixTheme.textStyles.body2,
                    color = if (details) colors.onPrimaryContainer else colors.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp))
            }
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                Text(if (provider.isEmpty()) "" else "$provider · 可能收费", style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            CountInfoIcon("发送与隐私", "本机查账不会联网。其他分析会将问题、当前范围汇总和最近三轮对话发至 $host，服务商可能收费。回答仅供参考。\n\n开启「附带明细」后还会发送最近最多 20 笔交易的日期、方向、金额、结算状态、分类、商户及商品，以及重复消费的商户。")
        }
    }
    CountGlassDialog(show = confirmDetails, title = "附带相关明细？",
        summary = "本范围内后续 AI 分析会向 $host 发送最近最多 20 笔交易的日期、方向、金额、结算状态、分类、商户及商品，以及重复消费的商户。再次点击可关闭。",
        onDismissRequest = { confirmDetails = false }) {
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { confirmDetails = false }, Modifier.weight(1f))
            CountDialogButton("附带明细", { confirmDetails = false; onDetails(true) }, Modifier.weight(1f),
                role = GlassDialogButtonRole.Primary)
        }
    }
}
