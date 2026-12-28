package dev.count.ledger.ui

import dev.count.ledger.core.Money
import kotlinx.serialization.json.*

internal sealed interface AnswerBlock {
    data class Paragraph(val text: String) : AnswerBlock
    data class Table(val rows: List<List<String>>) : AnswerBlock
    data class Code(val language: String, val text: String) : AnswerBlock
    data class LocalChart(val source: String) : AnswerBlock
    data class Chart(
        val type: String, val title: String, val labels: List<String>,
        val values: List<Long>, val unit: String, val local: Boolean = false,
    ) : AnswerBlock
}

private val separator = Regex(":?-+:?")
private val localSources = setOf("expense-categories", "income-categories", "expense-trend", "income-trend")

private val pipe = Regex("""(?<!\\)\|""")
private fun String.cells() = trim().removePrefix("|").removeSuffix("|")
    .split(pipe).map { it.trim().replace("\\|", "|") }

// A deliberately small, non-executable Markdown subset. Never interpret model output as HTML.
internal fun answerBlocks(raw: String): List<AnswerBlock> {
    val fallback = listOf(AnswerBlock.Paragraph(raw))
    if (raw.length > 32_768) return fallback
    val lines = raw.lines()
    if (lines.size > 500) return fallback
    val blocks = mutableListOf<AnswerBlock>()
    val paragraph = mutableListOf<String>()
    fun flush() {
        if (paragraph.isNotEmpty()) blocks.add(AnswerBlock.Paragraph(paragraph.joinToString("\n")))
        paragraph.clear()
    }
    var i = 0
    while (i < lines.size) {
        if (blocks.size >= 100) return fallback
        val line = lines[i++]
        val trimmed = line.trim()
        val fence = when {
            trimmed.startsWith("```") -> "```"
            trimmed.startsWith("~~~") -> "~~~"
            else -> null
        }
        if (fence != null) {
            flush()
            val language = trimmed.drop(3).trim().lowercase()
            val start = i
            while (i < lines.size && lines[i].trim() != fence) i++
            val body = lines.subList(start, i).joinToString("\n")
            val closed = i < lines.size
            if (closed) i++
            // During streaming an unfinished fence must never be mistaken for a complete dataset.
            val chart = if (closed) parseChart(language, body.trim()) else null
            blocks.add(chart ?: AnswerBlock.Code(language, body))
        } else if (trimmed.isEmpty()) {
            flush()
        } else if ('|' in line && i < lines.size && '|' in lines[i] && lines[i].cells().all(separator::matches)) {
            flush()
            val start = i - 1
            val headers = line.cells()
            val widthsMatch = lines[i++].cells().size == headers.size
            val rows = mutableListOf(headers)
            while (i < lines.size && '|' in lines[i] && !lines[i].trimStart().startsWith("```")) {
                rows.add(lines[i++].cells())
            }
            blocks.add(if (widthsMatch && headers.size in 2..10 && rows.size <= 40 && rows.all { it.size == headers.size })
                AnswerBlock.Table(rows) else AnswerBlock.Code("", lines.subList(start, i).joinToString("\n")))
        } else {
            paragraph.add(line)
        }
    }
    flush()
    // Cap the number of rich views a single model response can create.
    if (blocks.count { it is AnswerBlock.Table || it is AnswerBlock.Chart || it is AnswerBlock.LocalChart } > 8) {
        return listOf(AnswerBlock.Code("", raw))
    }
    return blocks.ifEmpty { fallback }
}

private fun parseChart(language: String, body: String): AnswerBlock? {
    if (language == "chart" && body in localSources) return AnswerBlock.LocalChart(body)
    if (body.length !in 1..8192) return null
    return try {
        when (language) {
            "mermaid" -> mermaidChart(body)
            "chart", "json", "echarts", "chartjs" -> jsonChart(body)
            else -> null
        }
    } catch (_: IllegalArgumentException) { null }
      catch (_: ArithmeticException) { null }
}

private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull

private fun jsonChart(body: String): AnswerBlock.Chart? {
    // Bound nesting before the JSON decoder, including for malformed input.
    if (!body.startsWith('{') || body.count { it == '[' || it == '{' } > 64) return null
    val root = Json.parseToJsonElement(body).jsonObject
    val series = root["series"]?.jsonArray?.let { it.singleOrNull()?.jsonObject ?: return null }
    val data = root["data"] as? JsonObject ?: root
    val dataset = data["datasets"]?.jsonArray?.let { it.singleOrNull()?.jsonObject ?: return null }
    val type = series?.text("type") ?: root.text("type") ?: return null
    val title = when (val name = root["title"]) {
        is JsonObject -> name.text("text")
        else -> name?.jsonPrimitive?.contentOrNull
    } ?: series?.text("name") ?: dataset?.text("label") ?: ""
    val values = (series?.get("data") ?: dataset?.get("data") ?: data["values"] ?: data["data"]) as? JsonArray ?: return null
    val unit = root.text("unit").orEmpty()
    if (type in setOf("pie", "doughnut") && values.all { it is JsonObject }) {
        return modelChart("pie", title, values.map { it.jsonObject.text("name") ?: return null },
            values.map { it.jsonObject.text("value") ?: return null }, unit)
    }
    val labels = (data["labels"] ?: root["xAxis"]?.jsonObject?.get("data"))?.jsonArray ?: return null
    return modelChart(type, title, labels.map { it.jsonPrimitive.content }, values.map { it.jsonPrimitive.content }, unit)
}

private val pieLine = Regex("""^"([^"]+)"\s*:\s*([0-9.]+)$""")
private val xyLine = Regex("""^(x-axis|bar|line)\s*\[([^\]]+)]$""")

private fun mermaidChart(body: String): AnswerBlock.Chart? {
    val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val pie = lines.first().substringBefore(' ') == "pie"
    if (!pie && lines.first() !in setOf("xychart-beta", "xychart")) return null
    var title = lines.first().substringAfter("title ", "")
    val labels = mutableListOf<String>()
    val values = mutableListOf<String>()
    var type = if (pie) "pie" else ""
    for (line in lines.drop(1)) {
        when {
            line.startsWith("title ") -> title = line.removePrefix("title ")
            pie -> {
                val match = pieLine.matchEntire(line) ?: return null
                labels.add(match.groupValues[1])
                values.add(match.groupValues[2])
            }
            line.startsWith("y-axis ") -> continue
            else -> {
                val match = xyLine.matchEntire(line) ?: return null
                val key = match.groupValues[1]
                val items = match.groupValues[2].split(',').map { it.trim().removeSurrounding("\"") }
                if (key == "x-axis") labels.addAll(items) else {
                    if (type.isNotEmpty()) return null
                    type = key
                    values.addAll(items)
                }
            }
        }
    }
    return modelChart(type, title.removeSurrounding("\""), labels, values, "")
}

private fun modelChart(type: String, title: String, labels: List<String>, numbers: List<String>, unit: String): AnswerBlock.Chart? {
    if (type !in setOf("bar", "line", "pie", "doughnut") || labels.size != numbers.size ||
        labels.size !in 1..24 || labels.any { it.isBlank() || it.length > 48 } ||
        title.length > 100 || unit.length > 8 || numbers.any { it.length > 24 }) return null
    val values = numbers.map(Money::parse)
    val kind = if (type == "doughnut") "pie" else type
    if (kind == "pie" && (values.any { it < 0 } || values.fold(0L, Money::add) == 0L)) return null
    return AnswerBlock.Chart(kind, title, labels, values, unit)
}

internal fun AiStatsData.localChart(source: String): AnswerBlock.Chart? {
    if (source !in localSources) return null
    val direction = source.substringBefore('-')
    val trend = source.endsWith("-trend")
    val section = payload.optJSONObject(direction) ?: return null
    val rows = (if (trend) payload.optJSONArray("monthly") else section.optJSONArray("categories")) ?: return null
    if (rows.length() !in 1..24) return null
    val key = if (!trend) "amountMinor" else if (direction == "expense") "confirmedMinor" else "incomeMinor"
    val labels = List(rows.length()) { rows.getJSONObject(it).getString(if (trend) "month" else "name") }
    val values = List(rows.length()) { rows.getJSONObject(it).getLong(key) }
    val name = if (direction == "expense") "已确定支出" else "收入"
    // Category ranks are limited to eight. Never present a partial selection as the whole.
    val total = section.getLong(if (direction == "expense") "confirmedMinor" else "amountMinor")
    val whole = !trend && total > 0 && values.all { it >= 0 } &&
        try { values.fold(0L, Money::add) == total } catch (_: ArithmeticException) { false }
    val kind = if (trend) "line" else if (whole) "pie" else "bar"
    val title = name + when { trend -> "月度趋势"; whole -> "分类占比"; else -> "分类排行" }
    return AnswerBlock.Chart(kind, title, labels, values, "元", local = true)
}
