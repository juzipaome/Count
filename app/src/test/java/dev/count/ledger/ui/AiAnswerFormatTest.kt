package dev.count.ledger.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class AiAnswerFormatTest {
    private fun fenced(body: String, lang: String = "chart") = answerBlocks("```$lang\n$body\n```").single()

    @Test fun markdownStylesKeepMoneyAndListText() {
        val styled = answerText("## 十二月\n- 餐饮 **¥1,280.00**\n1. `本机`", Color.Gray)
        assertEquals("十二月\n•  餐饮 ¥1,280.00\n1. 本机", styled.text)
        assertTrue(styled.spanStyles.isNotEmpty())
        assertEquals("**数据", answerText("**数据", Color.Gray).text)
    }

    @Test fun markdownTablesPreserveCellsAndSurroundingText() {
        val parts = answerBlocks("概览\n\n|项目|金额|\n|---|---:|\n|A\\|B|0.01|\n\n尾注")
        assertEquals(AnswerBlock.Paragraph("概览"), parts.first())
        assertEquals(listOf("A|B", "0.01"), (parts[1] as AnswerBlock.Table).rows.last())
        assertEquals(AnswerBlock.Paragraph("尾注"), parts.last())
        assertTrue(answerBlocks("A|B\n---|---\n1|2|3").single() is AnswerBlock.Code)
    }

    @Test fun localDataReferencesAreWhitelistedAndRequireACompleteFence() {
        assertEquals(AnswerBlock.LocalChart("expense-trend"), fenced("expense-trend"))
        assertTrue(fenced("all-transactions") is AnswerBlock.Code)
        assertTrue(answerBlocks("```chart\nexpense-trend").single() is AnswerBlock.Code)
        assertTrue(fenced("expense-trend","javascript") is AnswerBlock.Code)
    }

    @Test fun decimalValuesAreExactAndNeverRegardedAsLedgerData() {
        val chart = fenced("""{"type":"bar","labels":["甲","乙"],"values":[-0.01,12.31],"unit":"元"}""") as AnswerBlock.Chart
        assertEquals(listOf(-1L, 1231L), chart.values)
        assertFalse(chart.local)
        val chartJs = fenced("""{"type":"line","data":{"labels":["1","2"],"datasets":[{"data":[1,2]}]}}""","json")
        assertEquals("line", (chartJs as AnswerBlock.Chart).type)
        val pie = fenced("""{"series":[{"type":"pie","data":[{"name":"餐饮","value":0.11}]}]}""","echarts")
        assertEquals(listOf(11L), (pie as AnswerBlock.Chart).values)
    }

    @Test fun mermaidSupportsSingleSeriesOnly() {
        val pie = fenced("pie title 消费\n\"餐饮\" : 12.34\n\"交通\" : 30", "mermaid") as AnswerBlock.Chart
        assertEquals(listOf(1234L,3000L), pie.values)
        val xy = "xychart-beta\n x-axis [\"春\", \"夏\"]\n bar [9, 8]"
        assertEquals(listOf("春", "夏"), (fenced(xy, "mermaid") as AnswerBlock.Chart).labels)
        assertTrue(fenced(xy + "\nline [3, 4]", "mermaid") is AnswerBlock.Code)
    }

    @Test fun unsupportedAndInvalidInputsStayAsReadableCode() {
        for (raw in listOf(
            """{"type":"pie","labels":["甲"],"values":[-1]}""",
            """{"type":"pie","labels":["甲"],"values":[0]}""",
            """{"type":"pie","labels":["甲","乙"],"values":[92233720368547758.07,1]}""",
            """{"type":"line","labels":["甲"],"values":[3.123]}""",
            """{"type":"bar","labels":["甲"],"values":[1,2]}""",
            """{"series":[{},{}],"type":"bar"}""",
            """{"type":"bar","labels":["甲"],"values":[{}]}""",
            """{"data":""",
            "{".repeat(5000),
            "<script>fetch('https://example.com')</script>",
        )) assertEquals(AnswerBlock.Code("chart", raw), fenced(raw))
    }
}
