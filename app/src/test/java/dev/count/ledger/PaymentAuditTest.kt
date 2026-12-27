package dev.count.ledger

import dev.count.ledger.automation.AmountExtractionStatus
import dev.count.ledger.automation.WeChatCaptureSnapshot
import dev.count.ledger.automation.WeChatParseOutcome
import dev.count.ledger.automation.WeChatPaymentParser
import dev.count.ledger.data.formatMom
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class PaymentAuditTest {
    private val parser = WeChatPaymentParser

    @Test fun neverTruncateAmountsAtSeparators() {
        fun extract(vararg lines: String) = parser.extractAmount(
            parser.healAndMaskLines(lines.toList()), allowNegativeExpense = true, allowPositiveIncome = false)
        assertEquals(123456L, extract("−1,234.56").first)
        assertEquals(123456L, extract("实付 1,234.56元").first)
        assertEquals(249900L, extract("¥", "2,499", ".", "00").first)
        assertEquals(123456789L, extract("¥1,234,567.89").first)
        assertEquals(AmountExtractionStatus.MISSING, extract("¥12.345").second)
        assertEquals(AmountExtractionStatus.MISSING, extract("¥1,23.45").second)
        assertEquals(AmountExtractionStatus.MISSING, extract("¥", "1,234", ".", "567").second)
        assertEquals(AmountExtractionStatus.MISSING, extract("¥1,234", ".", "567").second)
        assertEquals(AmountExtractionStatus.MISSING, extract("¥1,234.", "567").second)
    }

    @Test fun discountsCannotSupplyPaidAmounts() {
        val labels = listOf("合计", "共计", "京东支付", "实付款")
        val discounts = listOf("合计优惠 ¥12.00", "京东支付立减5元", "共计省", "¥15.00")
        assertEquals(8850L, parser.extractAmount(listOf("实付 ¥88.50（已优惠）", "¥100.00"), false, false).first)
        assertNull(parser.extractAmount(discounts, false, false, labels).first)
        assertEquals(8850L, parser.extractAmount(discounts + "实付款 ¥88.50", false, false, labels).first)
    }

    @Test fun refundTypeAloneDoesNotConfirmSettlement() {
        for (status in listOf("退款处理中", "退款失败")) {
            val lines = listOf("退款详情", "测试商店", status, "退款类型：全额退款", "退款金额 ¥18.50",
                "退款时间：2026-11-28 09:30:00", "退款单号：420000TEST1")
            val snapshot = WeChatCaptureSnapshot(capturedAtEpochMs = 1800000000000L, lines = lines)
            assertTrue(parser.parse(snapshot, allowHistoryDetail = true) is WeChatParseOutcome.Ignored)
        }
    }

    @Test fun shortDateAtNewYearKeepsPreviousYear() {
        val zone = ZoneId.systemDefault()
        val capture = LocalDateTime.of(2027, 1, 1, 0, 10).atZone(zone).toInstant().toEpochMilli()
        val invalid = parser.extractOccurredAtDetailed(listOf("支付时间 2025-02-29 10:00"), capture)
        assertFalse(invalid.evidenced)
        val result = parser.extractOccurredAtDetailed(listOf("支付时间 12-31 23:55"), capture)
        assertEquals(LocalDateTime.of(2026, 12, 31, 23, 55), Instant.ofEpochMilli(result.epochMs).atZone(zone).toLocalDateTime())
    }

    @Test fun extremePercentKeepsPrecision() {
        assertEquals("↑ 922337203685477580600.00%", formatMom(Long.MAX_VALUE, 1L).first)
        assertEquals("↓ 66.67%", formatMom(1L, 3L).first)
    }
}
