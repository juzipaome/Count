package dev.count.ledger

import dev.count.ledger.automation.AmountExtractionStatus
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.MultiPlatformPaymentParser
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

    @Test fun alipayRefundExcludesReturnedBenefitsFromCashAndMerchant() {
        fun refund(header: String, vararg rows: String) = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage, capturedAtEpochMs = 1798500000000L,
                lines = listOf("账单详情", "全部账单", "示例餐馆", header, "退款成功", "关联记录", "查看原账单") +
                    rows + listOf("创建时间", "2026-12-29 17:29:28", "退款方式", "支付宝小荷包", "商品说明", "退款-在 示例餐馆 消费扫码付款"),
            ), allowHistoryDetail = true,
        )
        for (header in listOf("4.49", "+4.49", "¥4.49")) {
            for (rows in listOf(listOf("红包", "+0.01"), listOf("红包 +¥0.01"), listOf("红包已退回", "+0.01"),
                listOf("红包", "+0.01", "优惠券", "+1.00"), listOf("平台红包", "+4.49"))) {
                val draft = (refund(header, *rows.toTypedArray()) as WeChatParseOutcome.Accepted).draft
                assertEquals("REFUND", draft.transactionType)
                assertEquals(449L, draft.amountMinor)
                assertEquals(AmountExtractionStatus.EXACT, draft.amountStatus)
                assertEquals("示例餐馆", draft.merchant)
                assertFalse(draft.timeEvidenced)
            }
        }
        assertTrue(refund("", "红包", "+0.01") is WeChatParseOutcome.Ignored)
    }

    private fun alipay(vararg fields: String) = (MultiPlatformPaymentParser.parse(
        WeChatCaptureSnapshot(
            packageName = AutomationPlatform.ALIPAY.primaryPackage,
            capturedAtEpochMs = 1798500000000L,
            lines = listOf("账单详情", "示例餐馆") + fields + listOf("支付时间", "2026-12-29 21:00:00", "付款方式", "余额宝"),
        ),
        allowHistoryDetail = true,
    ) as WeChatParseOutcome.Accepted).draft

    @Test fun noteValuesCannotSupplyTradeIdsOrPaymentChannels() {
        val draft = alipay("-38.00", "交易成功", "付款备注", "交易单号：12345678900001")
        assertNull(draft.tradeId)
        assertTrue(draft.platformTradeIds.isEmpty())
        val payment = alipay("-38.00", "交易成功", "付款备注", "付款方式：私人文字")
        assertEquals("余额宝", payment.paymentChannelHint)
    }

    @Test fun redPacketDiscountCannotBecomeThePayment() {
        assertNull(alipay("已付款", "平台红包", "0.18").amountMinor)
        for (label in listOf("支付宝红包", "平台红包", "网上消费红包", "双十二夜宵红包")) {
            for (header in listOf("¥38.00", "-38.00", "实付 ¥38.00")) {
                val draft = alipay(header, "交易成功", label, "-0.18")
                assertEquals("$header / $label", 3800L, draft.amountMinor)
                assertEquals(AmountExtractionStatus.EXACT, draft.amountStatus)
                assertEquals(18L, draft.discountMinor)
            }
            val beforeStatus = alipay("¥38.00", label, "-0.18", "交易成功")
            assertEquals(3800L, beforeStatus.amountMinor)
            assertEquals(18L, beforeStatus.discountMinor)
            for (value in listOf("-0.18", "¥0.18", "0.18")) {
                assertNull(alipay("交易成功", label, value).amountMinor)
            }
            assertNull(alipay("订单金额", "¥99.00", "交易成功", label, "-0.18").amountMinor)
            assertNull(alipay("商品描述", "99.00", "交易成功", label, "-0.18").amountMinor)
            assertNull(alipay("付款备注", "¥99.00", "交易成功", label, "-0.18").amountMinor)
        }
        assertNull(alipay("交易成功", "支付宝红包 -¥0.18").amountMinor)
        assertEquals(3800L, alipay("¥38.00", "交易成功", "支付宝红包 -¥0.18").amountMinor)
        assertEquals(3800L, alipay("¥38.00", "交易成功", "活动红包 -¥0.18").amountMinor)
    }

    @Test fun redPacketTitleDoesNotTurnThePaidHeaderIntoADiscount() {
        for (title in listOf("活动红包", "平台红包", "普通红包")) {
            val draft = alipay("商品描述", "99.00", title, "-38.00", "交易成功")
            assertEquals(3800L, draft.amountMinor)
            assertEquals(0L, draft.discountMinor)
        }
        val equalAmounts = alipay("-3.00", "交易成功", "平台红包", "-3.00")
        assertEquals(300L, equalAmounts.amountMinor)
        assertEquals(300L, equalAmounts.discountMinor)
        val repeated = alipay("未知标签", "¥99.00", "平台红包", "-38.00", "-38.00", "交易成功")
        assertEquals(3800L, repeated.amountMinor)
        assertEquals(0L, repeated.discountMinor)
        val income = alipay("支付宝红包", "+100.00", "交易成功")
        assertEquals("INCOME", income.transactionType)
        assertEquals(10000L, income.amountMinor)
    }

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
