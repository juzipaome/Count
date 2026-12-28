package dev.count.ledger.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.count.ledger.core.Money
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val heading = Regex("""^(#{1,6})\s+(.+)$""")
private val bullet = Regex("""^(\s*)[-*+]\s+""")
private val inline = Regex("""\*\*([^*\n]+)\*\*|__([^_\n]+)__|`([^`\n]+)`|~~([^~\n]+)~~|\*([^*\n]+)\*""")

internal fun answerText(text: String, codeBackground: Color) = buildAnnotatedString {
    if (text.length > 32_768) {
        append(text)
        return@buildAnnotatedString
    }
    text.lines().forEachIndexed { index, line ->
        if (index > 0) append('\n')
        val title = heading.matchEntire(line)
        val quote = line.startsWith("> ")
        val content = when {
            title != null -> title.groupValues[2]
            quote -> "│  " + line.drop(2)
            line.trim() in setOf("---", "***", "___") -> "────────"
            else -> bullet.replaceFirst(line, "$1•  ")
        }
        val style = when {
            title != null -> SpanStyle(fontWeight = FontWeight.SemiBold,
                fontSize = if (title.groupValues[1].length < 3) 19.sp else 17.sp)
            quote -> SpanStyle(fontStyle = FontStyle.Italic)
            else -> SpanStyle()
        }
        withStyle(style) {
            var start = 0
            for (match in inline.findAll(content)) {
                append(content.substring(start, match.range.first))
                val token = match.value
                val mark = when {
                    token.startsWith('`') -> SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground)
                    token.startsWith("~~") -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                    token.startsWith("**") || token.startsWith("__") -> SpanStyle(fontWeight = FontWeight.Bold)
                    else -> SpanStyle(fontStyle = FontStyle.Italic)
                }
                withStyle(mark) { append(match.groupValues.drop(1).first { it.isNotEmpty() }) }
                start = match.range.last + 1
            }
            append(content.substring(start))
        }
    }
}

@Composable
internal fun AiAnswerContent(answer: String, stats: AiStatsData?) {
    val blocks = remember(answer) { answerBlocks(answer) }
    val colors = MiuixTheme.colorScheme
    SelectionContainer {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (block in blocks) when (block) {
                is AnswerBlock.Paragraph -> Text(
                    remember(block, colors.secondaryContainer) { answerText(block.text, colors.secondaryContainer) },
                    style = MiuixTheme.textStyles.body1, lineHeight = 26.sp,
                )
                is AnswerBlock.Table -> AnswerTable(block.rows)
                is AnswerBlock.Code -> Surface(Modifier.fillMaxWidth(), color = colors.surfaceContainer,
                    shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (block.language.isNotEmpty()) Text(block.language, style = MiuixTheme.textStyles.footnote1,
                            color = colors.onSurfaceVariantSummary)
                        Text(block.text, modifier = Modifier.horizontalScroll(rememberScrollState()),
                            fontFamily = FontFamily.Monospace, style = MiuixTheme.textStyles.body2)
                    }
                }
                is AnswerBlock.Chart -> AnswerChart(block)
                is AnswerBlock.LocalChart -> {
                    val chart = remember(block, stats) { stats?.localChart(block.source) }
                    if (chart != null) AnswerChart(chart)
                    else Text("当前没有匹配的本机统计，无法展示这张图表。", style = MiuixTheme.textStyles.body2,
                        color = colors.onSurfaceVariantSummary)
                }
            }
        }
    }
}

@Composable
private fun AnswerTable(rows: List<List<String>>) {
    val colors = MiuixTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), color = colors.surfaceContainer, shape = RoundedCornerShape(14.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cellWidth = maxOf(100.dp, maxWidth / rows.first().size)
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                rows.forEachIndexed { i, cells ->
                    Row(Modifier.background(if (i == 0) colors.primary.copy(alpha = 0.1f) else Color.Transparent)) {
                        for (cell in cells) Text(
                            remember(cell, colors.secondaryContainer) { answerText(cell, colors.secondaryContainer) },
                            Modifier.width(cellWidth).padding(horizontal = 10.dp, vertical = 8.dp),
                            style = MiuixTheme.textStyles.body2,
                            fontWeight = if (i == 0) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AnswerChart(chart: AnswerBlock.Chart) {
    val colors = MiuixTheme.colorScheme
    val palette = rememberSharePalette()
    val pie = chart.type == "pie"
    val line = chart.type == "line"
    val values = chart.values
    fun label(i: Int) = Money.formatDisplay(values[i]).let {
        if (chart.local) "¥$it" else it.removeSuffix(".00") + chart.unit
    }
    Surface(Modifier.fillMaxWidth(), color = colors.surfaceContainer, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(CountUiDefaults.CardPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(chart.title.ifBlank { when { pie -> "占比"; line -> "趋势"; else -> "对比" } },
                style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.SemiBold)
            Text(if (chart.local) "本机统计" else "AI 提供 · 未经核对",
                style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary)
            if (pie) {
                Canvas(Modifier.align(Alignment.CenterHorizontally).size(136.dp)) {
                    val radius = size.minDimension / 2f
                    val arcs = donutArcs(values, radius, 15.dp.toPx(), 2.dp.toPx(), null, 0f)
                    for (arc in arcs) {
                        val r = radius - arc.stroke / 2
                        drawArc(palette[arc.index % palette.size], arc.start - 90f, arc.sweep, false,
                            Offset(center.x - r, center.y - r), Size(2 * r, 2 * r), style = Stroke(arc.stroke))
                    }
                }
            }
            val low = minOf(0.0, values.min().toDouble())
            val high = maxOf(0.0, values.max().toDouble())
            val span = (high - low).coerceAtLeast(1.0)
            fun fraction(value: Long) = ((value.toDouble() - low) / span).toFloat()
            if (line) {
                Canvas(Modifier.fillMaxWidth().height(116.dp).padding(5.dp)) {
                    fun y(value: Long) = size.height * (1f - fraction(value))
                    drawLine(colors.dividerLine, Offset(0f, y(0)), Offset(size.width, y(0)), 1.dp.toPx())
                    val points = values.mapIndexed { i, v ->
                        Offset(if (values.size == 1) center.x else size.width * i / values.lastIndex, y(v))
                    }
                    points.zipWithNext { a, b -> drawLine(colors.primary, a, b, 2.dp.toPx(), StrokeCap.Round) }
                    points.forEach { drawCircle(colors.primary, 3.dp.toPx(), it) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(chart.labels.first(), Modifier.weight(1f), style = MiuixTheme.textStyles.footnote1)
                    if (values.size > 1) Text(chart.labels.last(), Modifier.weight(1f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.End, style = MiuixTheme.textStyles.footnote1)
                }
            }
            // The labels and exact values remain readable without color, gestures or a canvas.
            for (i in values.indices) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (pie) Box(Modifier.size(9.dp).background(palette[i % palette.size], CircleShape))
                    Text(chart.labels[i], Modifier.weight(1f), style = MiuixTheme.textStyles.body2)
                    Text(label(i), style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.Medium)
                }
                if (!pie && !line) {
                    Canvas(Modifier.fillMaxWidth().height(7.dp)) {
                        drawLine(colors.dividerLine, Offset(0f, center.y), Offset(size.width, center.y), size.height, StrokeCap.Round)
                        if (values[i] != 0L) drawLine(colors.primary,
                            Offset(size.width * fraction(0), center.y), Offset(size.width * fraction(values[i]), center.y),
                            size.height, StrokeCap.Round)
                    }
                }
            }
        }
    }
}
