package dev.count.ledger.spreadsheet

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TableImportParsersTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesCountStandardAndExportedFormats() {
        val file = tempFolder.newFile("count-export.xlsx")
        val rows = listOf(
            LedgerXlsxExporter.SHEET1_EXPORT_HEADERS.map { XlsxCell.Text(it) },
            listOf(
                XlsxCell.Text("2026-11-20 12:30"),
                XlsxCell.Text("支出"),
                XlsxCell.Text("餐饮美食"),
                XlsxCell.Text("三餐正餐"),
                XlsxCell.NumberLiteral("35.50"),
                XlsxCell.NumberLiteral("0.00"),
                XlsxCell.NumberLiteral("35.50"),
                XlsxCell.Text("微信零钱"),
                XlsxCell.Blank,
                XlsxCell.Text("麦当劳"),
                XlsxCell.Text("工作餐，快餐"),
                XlsxCell.NumberLiteral("5.00"),
                XlsxCell.Text("人民广场"),
                XlsxCell.Text("不计收支 · 不计预算"),
                XlsxCell.Text("加蛋"),
            ),
            listOf(
                XlsxCell.Text("2026-11-21"),
                XlsxCell.Text("转账"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.NumberLiteral("1000.00"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Text("招商银行"),
                XlsxCell.Text("支付宝余额"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Text("已删除"),
                XlsxCell.Blank,
            ),
        )
        file.outputStream().use { XlsxWriter.write(listOf(XlsxSheet("账单明细", rows)), it) }

        val parsed = TableImportParsers.parseSpreadsheetFile(file)
        assertEquals(ImportSourceFormat.COUNT_TEMPLATE, parsed.format)
        assertEquals(2, parsed.rows.size)

        val first = parsed.rows[0]
        assertEquals(ImportRowKind.NORMAL, first.rawKind)
        assertEquals("EXPENSE", first.type)
        assertEquals(3550L, first.amountMinor)
        assertEquals(500L, first.discountMinor)
        assertEquals("餐饮美食", first.majorCategoryRaw)
        assertEquals("三餐正餐", first.minorCategoryRaw)
        assertEquals(listOf("工作餐", "快餐"), first.tags)
        assertEquals("人民广场", first.locationText)
        assertTrue(first.excludeFromStats)
        assertTrue(first.excludeFromBudget)

        val second = parsed.rows[1]
        assertEquals(ImportRowKind.FAILED_CLOSED, second.rawKind)
        assertEquals("TRANSFER", second.type)
        assertEquals(100000L, second.amountMinor)
    }

    @Test
    fun parsesWeChatXlsxIncludingRefundExpenseCreditNeutralAndFailed() {
        val file = tempFolder.newFile("wechat-bill.xlsx")
        val sheetRows = listOf(
            listOf(XlsxCell.Text("微信支付账单明细")),
            listOf(
                XlsxCell.Text("交易时间"), XlsxCell.Text("交易类型"), XlsxCell.Text("交易对方"),
                XlsxCell.Text("商品"), XlsxCell.Text("收/支"), XlsxCell.Text("金额(元)"),
                XlsxCell.Text("支付方式"), XlsxCell.Text("当前状态"), XlsxCell.Text("交易单号"),
                XlsxCell.Text("商户单号"), XlsxCell.Text("备注"),
            ),
            // Original expense that was later refunded -> MUST stay real EXPENSE!
            listOf(
                XlsxCell.Text("2026-11-18 10:00:00"), XlsxCell.Text("商户消费"), XlsxCell.Text("盒马鲜生"),
                XlsxCell.Text("水果"), XlsxCell.Text("支出"), XlsxCell.Text("¥88.00"),
                XlsxCell.Text("零钱"), XlsxCell.Text("已全额退款"), XlsxCell.Text("4200001001"),
                XlsxCell.Text("M1001"), XlsxCell.Text("/"),
            ),
            // Separate refund inflow row -> REFUND with originalTradeIdHint
            listOf(
                XlsxCell.Text("2026-11-18 12:00:00"), XlsxCell.Text("商户消费-退款"), XlsxCell.Text("盒马鲜生"),
                XlsxCell.Text("水果"), XlsxCell.Text("收入"), XlsxCell.Text("¥88.00"),
                XlsxCell.Text("零钱"), XlsxCell.Text("已存入零钱"), XlsxCell.Text("4300001001"),
                XlsxCell.Text("4200001001"), XlsxCell.Text("/"),
            ),
            // Credit channel row
            listOf(
                XlsxCell.Text("2026-11-19 09:00:00"), XlsxCell.Text("扫二维码付款"), XlsxCell.Text("便利店"),
                XlsxCell.Text("早餐"), XlsxCell.Text("支出"), XlsxCell.Text("¥12.50"),
                XlsxCell.Text("招商银行信用卡(8888)"), XlsxCell.Text("支付成功"), XlsxCell.Text("4200001002"),
                XlsxCell.Text("M1002"), XlsxCell.Text("/"),
            ),
            // Neutral row
            listOf(
                XlsxCell.Text("2026-11-19 10:00:00"), XlsxCell.Text("零钱通转入"), XlsxCell.Text("零钱通"),
                XlsxCell.Text("/"), XlsxCell.Text("/"), XlsxCell.Text("¥500.00"),
                XlsxCell.Text("零钱"), XlsxCell.Text("转入成功"), XlsxCell.Text("4200001003"),
                XlsxCell.Text("/"), XlsxCell.Text("/"),
            ),
            // Failed/closed row
            listOf(
                XlsxCell.Text("2026-11-19 11:00:00"), XlsxCell.Text("商户消费"), XlsxCell.Text("某商店"),
                XlsxCell.Text("衣服"), XlsxCell.Text("支出"), XlsxCell.Text("¥200.00"),
                XlsxCell.Text("零钱"), XlsxCell.Text("交易关闭"), XlsxCell.Text("4200001004"),
                XlsxCell.Text("M1004"), XlsxCell.Text("/"),
            ),
        )
        file.outputStream().use { XlsxWriter.write(listOf(XlsxSheet("微信支付账单", sheetRows)), it) }

        val parsed = TableImportParsers.parseSpreadsheetFile(file)
        assertEquals(ImportSourceFormat.WECHAT_PAY, parsed.format)
        assertEquals(5, parsed.rows.size)

        assertEquals(ImportRowKind.NORMAL, parsed.rows[0].rawKind)
        assertEquals("EXPENSE", parsed.rows[0].type)
        assertEquals(8800L, parsed.rows[0].amountMinor)

        assertEquals(ImportRowKind.REFUND, parsed.rows[1].rawKind)
        assertEquals("REFUND", parsed.rows[1].type)
        assertEquals("4300001001", parsed.rows[1].officialTradeId)
        assertEquals("4200001001", parsed.rows[1].originalTradeIdHint)

        assertEquals(ImportRowKind.CREDIT_CHANNEL, parsed.rows[2].rawKind)
        assertTrue(parsed.rows[2].isCreditChannel)

        assertEquals(ImportRowKind.NEUTRAL, parsed.rows[3].rawKind)
        assertEquals("TRANSFER", parsed.rows[3].type)

        assertEquals(ImportRowKind.FAILED_CLOSED, parsed.rows[4].rawKind)
    }

    @Test
    fun parsesAlipayGbkCsvCorrectlyHandlingYuebaoAssetVsHuabeiCredit() {
        val file = tempFolder.newFile("alipay.csv")
        val csv = """
            ------------------------------------------------------------------------------------
            支付宝交易记录明细查询
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-20 08:30:00,餐饮美食,瑞幸咖啡,luckin@example.com,生椰拿铁,支出,19.90,余额宝,交易成功,202611200001	,M01	,
            2026-11-20 09:00:00,退款,瑞幸咖啡,luckin@example.com,退款-生椰拿铁,不计收支,19.90,余额宝,退款成功,202611200001_refund1	,M01	,
            2026-11-20 12:00:00,日用百货,超市,shop@example.com,生活用品,支出,50.00,花呗,交易成功,202611200002	,M02	,
            2026-11-20 15:00:00,投资理财,余额宝收益,yuebao,收益发放,收入,1.23,余额宝,交易成功,202611200003	,M03	,
            2026-11-20 16:00:00,交通出行,滴滴,didi,打车,支出,25.00,支付宝余额,交易关闭,202611200004	,M04	,
        """.trimIndent()
        file.writeBytes(csv.toByteArray(Charset.forName("GBK")))

        val parsed = TableImportParsers.parseSpreadsheetFile(file)
        assertEquals(ImportSourceFormat.ALIPAY, parsed.format)
        assertEquals(5, parsed.rows.size)

        // 余额宝 is an ASSET account, NOT credit!
        assertEquals(ImportRowKind.NORMAL, parsed.rows[0].rawKind)
        assertFalse(parsed.rows[0].isCreditChannel)
        assertEquals("餐饮美食", parsed.rows[0].majorCategoryRaw)
        assertEquals("202611200001", parsed.rows[0].officialTradeId)

        // Alipay refund row extracts originalTradeIdHint before '_'
        assertEquals(ImportRowKind.REFUND, parsed.rows[1].rawKind)
        assertEquals("202611200001_refund1", parsed.rows[1].officialTradeId)
        assertEquals("202611200001", parsed.rows[1].originalTradeIdHint)

        // 花呗 is credit channel
        assertEquals(ImportRowKind.CREDIT_CHANNEL, parsed.rows[2].rawKind)
        assertTrue(parsed.rows[2].isCreditChannel)

        assertEquals(ImportRowKind.NORMAL, parsed.rows[3].rawKind)
        assertEquals("INCOME", parsed.rows[3].type)
        assertEquals(123L, parsed.rows[3].amountMinor)

        assertEquals(ImportRowKind.FAILED_CLOSED, parsed.rows[4].rawKind)
        assertNull(parsed.rows[4].majorCategoryRaw)
    }

    @Test
    fun creditChannelRefundStaysCreditChannelAndUnselectedByDefault() {
        val file = tempFolder.newFile("credit-refund.csv")
        val csv = """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-20 10:00:00,退款,某店铺,shop,退款-商品,不计收支,30.00,花呗,退款成功,202611200099_ref,M99,
        """.trimIndent()
        file.writeBytes(csv.toByteArray(StandardCharsets.UTF_8))

        val parsed = TableImportParsers.parseSpreadsheetFile(file)
        assertEquals(1, parsed.rows.size)
        val row = parsed.rows[0]
        assertEquals(ImportRowKind.CREDIT_CHANNEL, row.rawKind)
        assertEquals("REFUND", row.type)
        assertTrue(row.isCreditChannel)

        val snapshot = ImportLookupSnapshot(emptyList(), emptyList(), emptyMap(), emptyList(), emptyList())
        var plan = TableImportPlanner.buildInitialPlan(snapshot, parsed, batchId = "b-cr")
        assertFalse(plan.rows[0].selected)
        assertTrue(plan.rows[0].isRefundRow())
        assertTrue(plan.missingAccounts.isEmpty())

        // Global refund mode switching must not auto-select credit-channel refund without asset account.
        plan = TableImportPlanner.applyGlobalRefundMode(plan, RefundHandlingMode.AS_INCOME)
        assertFalse(plan.rows[0].selected)
    }

    @Test
    fun parsesSingleDigitDatesClassicAlipayFallbackUnderscoreNonRefundAndCountCreditChannel() {
        // 1. Classic Alipay with blank 付款时间 falling back to 交易创建时间, single-digit dates, multi-underscore refund, and underscore non-refund income
        val alipayFile = tempFolder.newFile("alipay-classic.csv")
        val alipayCsv = """
            付款时间,交易创建时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            ,2026/1/5 8:05:09,餐饮美食,早点铺,包子,支出,8.50,余额宝,交易成功,20260105_01_sub,M1,
            2026/1/5 9:10:00,2026/1/5 9:09:00,退款,早点铺,退款-包子,不计收支,8.50,余额宝,退款成功,20260105_01_sub_R1,M1,
            ,2026.1.6 10:00,红包,好友,新年红包,收入,6.66,支付宝余额,交易成功,20260106_HB_99,M2,
        """.trimIndent()
        alipayFile.writeBytes(alipayCsv.toByteArray(Charset.forName("GBK")))

        val parsedAlipay = TableImportParsers.parseSpreadsheetFile(alipayFile)
        assertEquals(ImportSourceFormat.ALIPAY, parsedAlipay.format)
        assertEquals(3, parsedAlipay.rows.size)
        assertEquals(ImportRowKind.NORMAL, parsedAlipay.rows[0].rawKind)
        assertEquals(850L, parsedAlipay.rows[0].amountMinor)
        assertEquals(ImportRowKind.REFUND, parsedAlipay.rows[1].rawKind)
        assertEquals("20260105_01_sub", parsedAlipay.rows[1].originalTradeIdHint)
        // Underscore trade ID without refund keywords MUST remain normal INCOME
        assertEquals(ImportRowKind.NORMAL, parsedAlipay.rows[2].rawKind)
        assertEquals("INCOME", parsedAlipay.rows[2].type)

        // 2. Count CSV with credit-channel account/target, full-label flags, blank rows keeping physical row number, and explicit offset
        val countFile = tempFolder.newFile("count-edges.csv")
        val countCsv = """
            时间,类型,大类,小类,金额,账户,转入账户,商户,标签,优惠额,消费地点,不计入收支,不计入预算,状态标记,备注

            2026/1/9 12:30:45+08:00,支出,餐饮,,20.00,花呗,,咖啡店,,,,,否,,信用消费
            2026-1-10,转账,,,100.00,微信零钱,招商银行信用卡,,,,,,"不计入收支 · 不计入预算",还卡
            2026-1-11 08:00,支出,饮食,,15.00,微信零钱,,,,,,,,"不计入收支 · 不计入预算",全称开关
        """.trimIndent()
        countFile.writeBytes(countCsv.toByteArray(StandardCharsets.UTF_8))

        val parsedCount = TableImportParsers.parseSpreadsheetFile(countFile)
        assertEquals(3, parsedCount.rows.size)
        assertEquals(ImportRowKind.CREDIT_CHANNEL, parsedCount.rows[0].rawKind)
        assertTrue(parsedCount.rows[0].isCreditChannel)
        assertEquals(480, parsedCount.rows[0].utcOffsetMin)
        assertEquals("EXACT", parsedCount.rows[0].timePrecision)
        assertEquals(3, parsedCount.rows[0].sourceRowNumber) // physical line 3 after empty line 2!

        assertEquals(ImportRowKind.CREDIT_CHANNEL, parsedCount.rows[1].rawKind)
        assertTrue(parsedCount.rows[1].isCreditChannel)

        assertEquals(ImportRowKind.NORMAL, parsedCount.rows[2].rawKind)
        assertTrue(parsedCount.rows[2].excludeFromStats)
        assertTrue(parsedCount.rows[2].excludeFromBudget)
    }

    @Test
    fun writesStandardTemplateWithHeaderOnlyDataSheet() {
        val file = tempFolder.newFile("template.xlsx")
        file.outputStream().use { LedgerXlsxExporter.writeStandardTemplate(it) }
        val sheets = XlsxReader.read(file)
        assertEquals(2, sheets.size)
        assertEquals("账单明细", sheets[0].name)
        assertEquals(1, sheets[0].rows.size)
        assertEquals(LedgerXlsxExporter.TEMPLATE_HEADERS, sheets[0].rows[0])
        assertEquals("填写说明", sheets[1].name)
    }

    @Test
    fun pendingAndFailedRefundsStayClosedOriginalRefundedExpenseStaysNormalAndMalformedMoneyOrOffsetErrors() {
        // 1. WeChat pending/failed refunds -> FAILED_CLOSED, while refunded original expense -> NORMAL EXPENSE
        val wxFile = tempFolder.newFile("wx-pending-refund.csv")
        val wxCsv = """
            微信支付账单明细
            ----------------------微信支付账单明细列表--------------------
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-18 10:00:00,商户消费,某旗舰店,外套,支出,¥200.00,零钱,已全额退款,WX_ORIG_1,M1,/
            2026-11-18 11:00:00,商户消费-退款,某旗舰店,外套,收入,¥200.00,零钱,退款处理中,WX_REF_PEND,M1,/
            2026-11-18 12:00:00,商户消费-退款,某旗舰店,外套,不计收支,¥50.00,零钱,退款审核中,WX_REF_REV,M1,/
            2026-11-18 13:00:00,商户消费-退款,某旗舰店,外套,收入,¥50.00,零钱,退款失败,WX_REF_FAIL,M1,/
        """.trimIndent()
        wxFile.writeBytes(wxCsv.toByteArray(StandardCharsets.UTF_8))

        val parsedWx = TableImportParsers.parseSpreadsheetFile(wxFile)
        assertEquals(4, parsedWx.rows.size)
        assertEquals(ImportRowKind.NORMAL, parsedWx.rows[0].rawKind)
        assertEquals("EXPENSE", parsedWx.rows[0].type)
        assertEquals(ImportRowKind.FAILED_CLOSED, parsedWx.rows[1].rawKind)
        assertEquals(ImportRowKind.FAILED_CLOSED, parsedWx.rows[2].rawKind)
        assertEquals(ImportRowKind.FAILED_CLOSED, parsedWx.rows[3].rawKind)

        // 2. Alipay pending/failed refunds -> FAILED_CLOSED, while refunded original expense -> NORMAL EXPENSE
        val aliFile = tempFolder.newFile("ali-pending-refund.csv")
        val aliCsv = """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-19 09:00:00,购物,百货,a,鞋子,支出,300.00,余额宝,已全额退款,ALI_ORIG_1,M2,
            2026-11-19 10:00:00,退款,百货,a,退款-鞋子,不计收支,300.00,余额宝,退款处理中,ALI_ORIG_1_R1,M2,
            2026-11-19 11:00:00,退款,百货,a,退款-部分,不计收支,100.00,余额宝,退款中,ALI_ORIG_1_R2,M2,
            2026-11-19 12:00:00,退款,百货,a,退款失败单,不计收支,100.00,余额宝,退款失败,ALI_ORIG_1_R3,M2,
        """.trimIndent()
        aliFile.writeBytes(aliCsv.toByteArray(Charset.forName("GBK")))

        val parsedAli = TableImportParsers.parseSpreadsheetFile(aliFile)
        assertEquals(4, parsedAli.rows.size)
        assertEquals(ImportRowKind.NORMAL, parsedAli.rows[0].rawKind)
        assertEquals("EXPENSE", parsedAli.rows[0].type)
        assertEquals(ImportRowKind.FAILED_CLOSED, parsedAli.rows[1].rawKind)
        assertEquals(ImportRowKind.FAILED_CLOSED, parsedAli.rows[2].rawKind)
        assertEquals(ImportRowKind.FAILED_CLOSED, parsedAli.rows[3].rawKind)

        // 3. Strict money validation & invalid timezone offset -> PARSE_ERROR, valid "¥ 1,234.50" accepted
        val countFile = tempFolder.newFile("count-strict-money-tz.csv")
        val countCsv = """
            时间,类型,金额,账户,商户
            2026-11-20 12:00,支出,"¥ 1,234.50",微信零钱,合法千分位
            2026-11-20 12:05,支出,"12,34",微信零钱,非法逗号
            2026-11-20 12:10,支出,"1元2",微信零钱,非法中间字符
            2026-11-20 12:15+15:00,支出,10.00,微信零钱,非法时区偏移
        """.trimIndent()
        countFile.writeBytes(countCsv.toByteArray(StandardCharsets.UTF_8))

        val parsedCount = TableImportParsers.parseSpreadsheetFile(countFile)
        assertEquals(4, parsedCount.rows.size)
        assertEquals(ImportRowKind.NORMAL, parsedCount.rows[0].rawKind)
        assertEquals(123_450L, parsedCount.rows[0].amountMinor)
        assertEquals(ImportRowKind.PARSE_ERROR, parsedCount.rows[1].rawKind)
        assertEquals(ImportRowKind.PARSE_ERROR, parsedCount.rows[2].rawKind)
        assertEquals(ImportRowKind.PARSE_ERROR, parsedCount.rows[3].rawKind)
    }

    @Test
    fun pendingOrClosedRefundWithExpenseDirectionAndTokenizedCountStatus() {
        // 1. WeChat: "商户消费-退款" + "支出" + "退款处理中" -> FAILED_CLOSED, while original "商户消费" + "支出" + "退款处理中" stays NORMAL EXPENSE
        val wxFile = tempFolder.newFile("wx-refund-direction-pending.csv")
        val wxCsv = """
            微信支付账单明细
            ----------------------微信支付账单明细列表--------------------
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-18 10:00:00,商户消费,某旗舰店,外套,支出,¥200.00,零钱,退款处理中,WX_ORIG_PEND_1,M1,/
            2026-11-18 11:00:00,商户消费-退款,某旗舰店,外套,支出,¥200.00,零钱,退款处理中,WX_REF_EXP_PEND_1,M1,/
        """.trimIndent()
        wxFile.writeBytes(wxCsv.toByteArray(StandardCharsets.UTF_8))

        val parsedWx = TableImportParsers.parseSpreadsheetFile(wxFile)
        assertEquals(2, parsedWx.rows.size)
        assertEquals(ImportRowKind.NORMAL, parsedWx.rows[0].rawKind)
        assertEquals("EXPENSE", parsedWx.rows[0].type)
        assertEquals(ImportRowKind.FAILED_CLOSED, parsedWx.rows[1].rawKind)

        // 2. Alipay: neutral "退款关闭" -> FAILED_CLOSED, while original "购物" + "支出" + "退款处理中" stays NORMAL EXPENSE
        val aliFile = tempFolder.newFile("ali-refund-closed.csv")
        val aliCsv = """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-19 09:00:00,购物,百货,a,鞋子,支出,300.00,余额宝,退款处理中,ALI_ORIG_PEND_1,M2,
            2026-11-19 10:00:00,退款,百货,a,退款-关闭,不计收支,100.00,余额宝,退款关闭,ALI_REF_CLOSED_1,M2,
        """.trimIndent()
        aliFile.writeBytes(aliCsv.toByteArray(Charset.forName("GBK")))

        val parsedAli = TableImportParsers.parseSpreadsheetFile(aliFile)
        assertEquals(2, parsedAli.rows.size)
        assertEquals(ImportRowKind.NORMAL, parsedAli.rows[0].rawKind)
        assertEquals("EXPENSE", parsedAli.rows[0].type)
        assertEquals(ImportRowKind.FAILED_CLOSED, parsedAli.rows[1].rawKind)

        // 3. Count Sheet 1 tokenized status parsing ignores keyword substrings inside "归类收入:<分类名> <金额>"
        val countExportFile = tempFolder.newFile("count-status-tokens.xlsx")
        val sheetRows = listOf(
            LedgerXlsxExporter.SHEET1_EXPORT_HEADERS.map { XlsxCell.Text(it) },
            listOf(
                XlsxCell.Text("2026-11-20 12:00"),
                XlsxCell.Text("退款"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.NumberLiteral("20.00"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Text("微信零钱"),
                XlsxCell.Blank,
                XlsxCell.Text("门店A"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Text("归类收入:已删除订单补偿 20.00"),
                XlsxCell.Blank,
            ),
            listOf(
                XlsxCell.Text("2026-11-20 13:00"),
                XlsxCell.Text("退款"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.NumberLiteral("10.00"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Text("微信零钱"),
                XlsxCell.Blank,
                XlsxCell.Text("门店B"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Text("归类收入:不计收支补贴 10.00"),
                XlsxCell.Blank,
            ),
            listOf(
                XlsxCell.Text("2026-11-20 14:00"),
                XlsxCell.Text("退款"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.NumberLiteral("20.00"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Text("微信零钱"),
                XlsxCell.Blank,
                XlsxCell.Text("门店C"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Text("归类收入:已删除订单补偿 20.00 · 已删除"),
                XlsxCell.Blank,
            ),
        )
        countExportFile.outputStream().use { XlsxWriter.write(listOf(XlsxSheet("账单明细", sheetRows)), it) }
        val parsedExport = TableImportParsers.parseSpreadsheetFile(countExportFile)
        assertEquals(3, parsedExport.rows.size)
        assertEquals(ImportRowKind.REFUND, parsedExport.rows[0].rawKind)
        assertFalse(parsedExport.rows[0].excludeFromStats)
        assertEquals(ImportRowKind.REFUND, parsedExport.rows[1].rawKind)
        assertFalse(parsedExport.rows[1].excludeFromStats)
        assertFalse(parsedExport.rows[1].excludeFromBudget)
        assertEquals(ImportRowKind.FAILED_CLOSED, parsedExport.rows[2].rawKind)
    }

    @Test
    fun blocksExplicitNonRmbCurrencyStyledXlsxNumericCellsAcrossAllFormats() {
        fun buildStyledXlsx(name: String, numFmtCode: String, headers: List<String>, rowsXml: String): java.io.File {
            val file = tempFolder.newFile(name)
            ZipOutputStream(file.outputStream()).use { zip ->
                fun add(entry: String, xml: String) {
                    zip.putNextEntry(ZipEntry(entry))
                    zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                    zip.closeEntry()
                }
                add(
                    "[Content_Types].xml",
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                      <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                      <Default Extension="xml" ContentType="application/xml"/>
                    </Types>""",
                )
                add(
                    "_rels/.rels",
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                    </Relationships>""",
                )
                add(
                    "xl/workbook.xml",
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <sheets><sheet name="Data" sheetId="1" r:id="rId1"/></sheets>
                    </workbook>""",
                )
                add(
                    "xl/_rels/workbook.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                      <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                    </Relationships>""",
                )
                add(
                    "xl/styles.xml",
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <numFmts count="2">
                        <numFmt numFmtId="164" formatCode="$numFmtCode"/>
                        <numFmt numFmtId="165" formatCode="[${'$'}¥-804]#,##0.00"/>
                      </numFmts>
                      <cellXfs count="3">
                        <xf numFmtId="0"/>
                        <xf numFmtId="164" applyNumberFormat="1"/>
                        <xf numFmtId="165" applyNumberFormat="1"/>
                      </cellXfs>
                    </styleSheet>""",
                )
                val headerCells = headers.mapIndexed { idx, h ->
                    val col = ('A'.code + idx).toChar()
                    """<c r="${col}1" t="inlineStr"><is><t>$h</t></is></c>"""
                }.joinToString("")
                add(
                    "xl/worksheets/sheet1.xml",
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <sheetData>
                        <row r="1">$headerCells</row>
                        $rowsXml
                      </sheetData>
                    </worksheet>""",
                )
            }
            return file
        }

        // Count XLSX: Row 2 USD amount, Row 3 $ discount, Row 4 RMB style ([$¥-804]) passes
        val countFile = buildStyledXlsx(
            name = "count-usd.xlsx",
            numFmtCode = "&quot;USD &quot;#,##0.00",
            headers = listOf("时间", "类型", "金额", "优惠额", "账户"),
            rowsXml = """
                <row r="2">
                  <c r="A2" t="inlineStr"><is><t>2026-11-20 12:00</t></is></c>
                  <c r="B2" t="inlineStr"><is><t>支出</t></is></c>
                  <c r="C2" s="1"><v>12.34</v></c>
                  <c r="D2"><v>0.00</v></c>
                  <c r="E2" t="inlineStr"><is><t>微信零钱</t></is></c>
                </row>
                <row r="3">
                  <c r="A3" t="inlineStr"><is><t>2026-11-20 12:05</t></is></c>
                  <c r="B3" t="inlineStr"><is><t>支出</t></is></c>
                  <c r="C3" s="2"><v>25.00</v></c>
                  <c r="D3" s="1"><v>1.50</v></c>
                  <c r="E3" t="inlineStr"><is><t>微信零钱</t></is></c>
                </row>
                <row r="4">
                  <c r="A4" t="inlineStr"><is><t>2026-11-20 12:10</t></is></c>
                  <c r="B4" t="inlineStr"><is><t>支出</t></is></c>
                  <c r="C4" s="2"><v>18.80</v></c>
                  <c r="D4" s="2"><v>1.20</v></c>
                  <c r="E4" t="inlineStr"><is><t>微信零钱</t></is></c>
                </row>
            """.trimIndent(),
        )
        val countParsed = TableImportParsers.parseSpreadsheetFile(countFile)
        assertEquals(ImportRowKind.PARSE_ERROR, countParsed.rows[0].rawKind)
        assertTrue(countParsed.rows[0].reasonText?.contains("非人民币") == true)
        assertEquals(ImportRowKind.PARSE_ERROR, countParsed.rows[1].rawKind)
        assertTrue(countParsed.rows[1].reasonText?.contains("非人民币") == true)
        assertEquals(ImportRowKind.NORMAL, countParsed.rows[2].rawKind)
        assertEquals(1880L, countParsed.rows[2].amountMinor)
        assertEquals(120L, countParsed.rows[2].discountMinor)

        // WeChat XLSX with EUR style on 金额(元)
        val wxEurFile = buildStyledXlsx(
            name = "wx-eur.xlsx",
            numFmtCode = "[${'$'}€-2]#,##0.00",
            headers = listOf("交易时间", "交易类型", "交易对方", "商品", "收/支", "金额(元)", "支付方式", "当前状态", "交易单号", "商户单号", "备注"),
            rowsXml = """
                <row r="2">
                  <c r="A2" t="inlineStr"><is><t>2026-11-20 13:00:00</t></is></c>
                  <c r="B2" t="inlineStr"><is><t>商户消费</t></is></c>
                  <c r="C2" t="inlineStr"><is><t>欧洲商店</t></is></c>
                  <c r="D2" t="inlineStr"><is><t>商品</t></is></c>
                  <c r="E2" t="inlineStr"><is><t>支出</t></is></c>
                  <c r="F2" s="1"><v>20.00</v></c>
                  <c r="G2" t="inlineStr"><is><t>零钱</t></is></c>
                  <c r="H2" t="inlineStr"><is><t>支付成功</t></is></c>
                  <c r="I2" t="inlineStr"><is><t>420000EUR1</t></is></c>
                  <c r="J2" t="inlineStr"><is><t>M1</t></is></c>
                  <c r="K2" t="inlineStr"><is><t>/</t></is></c>
                </row>
            """.trimIndent(),
        )
        val wxEurParsed = TableImportParsers.parseSpreadsheetFile(wxEurFile)
        assertEquals(ImportRowKind.PARSE_ERROR, wxEurParsed.rows.single().rawKind)
        assertTrue(wxEurParsed.rows.single().reasonText?.contains("非人民币") == true)

        // Alipay XLSX with JPY style ([$¥-411]) on 金额
        val aliJpyFile = buildStyledXlsx(
            name = "ali-jpy.xlsx",
            numFmtCode = "[${'$'}¥-411]#,##0.00",
            headers = listOf("交易时间", "交易分类", "交易对方", "商品说明", "收/支", "金额", "收/付款方式", "交易状态", "交易订单号", "商家订单号", "备注"),
            rowsXml = """
                <row r="2">
                  <c r="A2" t="inlineStr"><is><t>2026-11-20 14:00:00</t></is></c>
                  <c r="B2" t="inlineStr"><is><t>购物</t></is></c>
                  <c r="C2" t="inlineStr"><is><t>日本药妆</t></is></c>
                  <c r="D2" t="inlineStr"><is><t>商品</t></is></c>
                  <c r="E2" t="inlineStr"><is><t>支出</t></is></c>
                  <c r="F2" s="1"><v>30.00</v></c>
                  <c r="G2" t="inlineStr"><is><t>余额宝</t></is></c>
                  <c r="H2" t="inlineStr"><is><t>交易成功</t></is></c>
                  <c r="I2" t="inlineStr"><is><t>20261120JPY1</t></is></c>
                  <c r="J2" t="inlineStr"><is><t>M2</t></is></c>
                  <c r="K2" t="inlineStr"><is><t></t></is></c>
                </row>
            """.trimIndent(),
        )
        val aliJpyParsed = TableImportParsers.parseSpreadsheetFile(aliJpyFile)
        assertEquals(ImportRowKind.PARSE_ERROR, aliJpyParsed.rows.single().rawKind)
        assertTrue(aliJpyParsed.rows.single().reasonText?.contains("非人民币") == true)

        // Default cellXfs[0] USD style with omitted cell `s` attribute still blocked as PARSE_ERROR
        val defaultUsdFile = tempFolder.newFile("count-default-style0-usd.xlsx")
        ZipOutputStream(defaultUsdFile.outputStream()).use { zip ->
            fun add(entry: String, xml: String) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="账单明细" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="1">
                    <numFmt numFmtId="164" formatCode="&quot;USD &quot;#,##0.00"/>
                  </numFmts>
                  <cellXfs count="1">
                    <xf numFmtId="164" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="inlineStr"><is><t>时间</t></is></c>
                      <c r="B1" t="inlineStr"><is><t>类型</t></is></c>
                      <c r="C1" t="inlineStr"><is><t>金额</t></is></c>
                      <c r="D1" t="inlineStr"><is><t>账户</t></is></c>
                    </row>
                    <row r="2">
                      <c r="A2" t="inlineStr"><is><t>2026-11-20 12:00</t></is></c>
                      <c r="B2" t="inlineStr"><is><t>支出</t></is></c>
                      <c r="C2"><v>12.34</v></c>
                      <c r="D2" t="inlineStr"><is><t>微信零钱</t></is></c>
                    </row>
                  </sheetData>
                </worksheet>""",
            )
        }
        val defaultUsdParsed = TableImportParsers.parseSpreadsheetFile(defaultUsdFile)
        assertEquals(ImportRowKind.PARSE_ERROR, defaultUsdParsed.rows.single().rawKind)
        assertTrue(defaultUsdParsed.rows.single().reasonText?.contains("非人民币") == true)

        // Count export status mark 退款时间待核对 maps to SUSPECTED_DUPLICATE for human review
        val untrustedRefundFile = tempFolder.newFile("count-untrusted-refund-time.xlsx")
        val untrustedRows = listOf(
            LedgerXlsxExporter.SHEET1_EXPORT_HEADERS.map { XlsxCell.Text(it) },
            listOf(
                XlsxCell.Text("2026-11-28 10:00"),
                XlsxCell.Text("退款"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.NumberLiteral("30.00"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Text("微信零钱"),
                XlsxCell.Blank,
                XlsxCell.Text("老支付时间店"),
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Blank,
                XlsxCell.Text("退款时间待核对"),
                XlsxCell.Blank,
            ),
        )
        untrustedRefundFile.outputStream().use { XlsxWriter.write(listOf(XlsxSheet("账单明细", untrustedRows)), it) }
        val untrustedParsed = TableImportParsers.parseSpreadsheetFile(untrustedRefundFile)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, untrustedParsed.rows.single().rawKind)
        assertTrue(untrustedParsed.rows.single().reasonText?.contains("缺少可信退款时间证据") == true)
    }

    @Test
    fun rejectsNonRmbExplicitCurrencyColumnAcrossCsvAndXlsxAndAllFormats() {
        val countCsv = tempFolder.newFile("count-currency-col.csv")
        countCsv.writeText(
            listOf(
                "时间,类型,金额,账户,币种",
                "2026-11-29 16:00:00,支出,30.00,零钱,USD",
                "2026-11-29 16:01:00,支出,30.00,零钱,usd",
                "2026-11-29 16:02:00,支出,30.00,零钱,EUR",
                "2026-11-29 16:03:00,支出,30.00,零钱,try",
                "2026-11-29 16:04:00,支出,30.00,零钱,美元",
                "2026-11-29 16:05:00,支出,30.00,零钱,CNY",
                "2026-11-29 16:06:00,支出,30.00,零钱,RMB",
                "2026-11-29 16:07:00,支出,30.00,零钱,人民币",
                "2026-11-29 16:08:00,支出,30.00,零钱,人民币(CNY)",
                "2026-11-29 16:09:00,支出,30.00,零钱,",
                "2026-11-29 16:10:00,支出,30.00,零钱,/",
            ).joinToString("\n"),
            StandardCharsets.UTF_8,
        )
        val countCsvParsed = TableImportParsers.parseSpreadsheetFile(countCsv)
        assertEquals(11, countCsvParsed.rows.size)
        for (i in 0..4) {
            assertEquals("row $i must fail currency column check", ImportRowKind.PARSE_ERROR, countCsvParsed.rows[i].rawKind)
            assertTrue("row $i reason=${countCsvParsed.rows[i].reasonText}", countCsvParsed.rows[i].reasonText?.contains("非人民币") == true)
        }
        for (i in 5..10) {
            assertEquals("row $i must pass as RMB", ImportRowKind.NORMAL, countCsvParsed.rows[i].rawKind)
            assertEquals(3000L, countCsvParsed.rows[i].amountMinor)
        }

        val countXlsx = tempFolder.newFile("count-currency-col.xlsx")
        val xlsxRows = listOf(
            listOf("时间", "类型", "金额", "账户", "Currency Code").map { XlsxCell.Text(it) },
            listOf(XlsxCell.Text("2026-11-29 16:15:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("30.00"), XlsxCell.Text("零钱"), XlsxCell.Text("HKD")),
            listOf(XlsxCell.Text("2026-11-29 16:16:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("30.00"), XlsxCell.Text("零钱"), XlsxCell.Text("CNY")),
        )
        countXlsx.outputStream().use { XlsxWriter.write(listOf(XlsxSheet("账单明细", xlsxRows)), it) }
        val countXlsxParsed = TableImportParsers.parseSpreadsheetFile(countXlsx)
        assertEquals(ImportRowKind.PARSE_ERROR, countXlsxParsed.rows[0].rawKind)
        assertTrue(countXlsxParsed.rows[0].reasonText?.contains("非人民币") == true)
        assertEquals(ImportRowKind.NORMAL, countXlsxParsed.rows[1].rawKind)

        val wxCsv = tempFolder.newFile("wx-currency-col.csv")
        wxCsv.writeText(
            listOf(
                "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,币种,备注",
                "2026-11-29 16:20:00,商户消费,星巴克,咖啡,支出,¥30.00,零钱,支付成功,420000WXUSD,M_USD,USD,",
                "2026-11-29 16:21:00,商户消费,星巴克,咖啡,支出,¥30.00,零钱,支付成功,420000WXCNY,M_CNY,CNY,",
            ).joinToString("\n"),
            StandardCharsets.UTF_8,
        )
        val wxParsed = TableImportParsers.parseSpreadsheetFile(wxCsv)
        assertEquals(ImportRowKind.PARSE_ERROR, wxParsed.rows[0].rawKind)
        assertEquals(ImportRowKind.NORMAL, wxParsed.rows[1].rawKind)

        val aliCsv = tempFolder.newFile("ali-currency-col.csv")
        aliCsv.writeText(
            listOf(
                "交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,结算币种,备注",
                "2026-11-29 16:25:00,退款,海外商户,Refund,收入,30.00,支付宝余额,退款成功,20261129ALI_USD,M_A_USD,USD,",
                "2026-11-29 16:26:00,退款,国内商户,退款,收入,30.00,支付宝余额,退款成功,20261129ALI_CNY,M_A_CNY,人民币,",
            ).joinToString("\n"),
            StandardCharsets.UTF_8,
        )
        val aliParsed = TableImportParsers.parseSpreadsheetFile(aliCsv)
        assertEquals(ImportRowKind.PARSE_ERROR, aliParsed.rows[0].rawKind)
        assertEquals(ImportRowKind.REFUND, aliParsed.rows[1].rawKind)
    }

    @Test
    fun handlesCurrencyColumnSuffixesMultiSheetNoticeMetadataAndTypedRefundOriginHint() {
        val suffixedCsv = tempFolder.newFile("count-currency-suffixes.csv")
        suffixedCsv.writeText(
            listOf(
                "时间,类型,金额,账户,结算币种（ISO 4177 / ISO 4217）",
                "2026-11-29 16:00:00,支出,30.00,零钱,USD",
                "2026-11-29 16:01:00,支出,30.00,零钱,CNY",
            ).joinToString("\n"),
            StandardCharsets.UTF_8,
        )
        val suffixedCsvParsed = TableImportParsers.parseSpreadsheetFile(suffixedCsv)
        assertEquals(ImportRowKind.PARSE_ERROR, suffixedCsvParsed.rows[0].rawKind)
        assertTrue(suffixedCsvParsed.rows[0].reasonText?.contains("非人民币") == true)
        assertEquals(ImportRowKind.NORMAL, suffixedCsvParsed.rows[1].rawKind)

        val suffixedXlsx = tempFolder.newFile("count-currency-suffixes.xlsx")
        val xlsxRows = listOf(
            listOf("时间", "类型", "金额", "账户", "交易币种[ISO]").map { XlsxCell.Text(it) },
            listOf(XlsxCell.Text("2026-11-29 16:05:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("30.00"), XlsxCell.Text("零钱"), XlsxCell.Text("EUR")),
            listOf(XlsxCell.Text("2026-11-29 16:06:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("30.00"), XlsxCell.Text("零钱"), XlsxCell.Text("人民币")),
        )
        suffixedXlsx.outputStream().use { XlsxWriter.write(listOf(XlsxSheet("账单明细", xlsxRows)), it) }
        val suffixedXlsxParsed = TableImportParsers.parseSpreadsheetFile(suffixedXlsx)
        assertEquals(ImportRowKind.PARSE_ERROR, suffixedXlsxParsed.rows[0].rawKind)
        assertEquals(ImportRowKind.NORMAL, suffixedXlsxParsed.rows[1].rawKind)

        // Multi-sheet XLSX with 2 valid Count bill sheets + 1 info sheet reports skipped recognized sheet
        val multiXlsx = tempFolder.newFile("multi-sheet-bills.xlsx")
        val s1Rows = listOf(
            listOf("时间", "类型", "金额", "账户", "Currency Code (ISO-4217)").map { XlsxCell.Text(it) },
            listOf(XlsxCell.Text("2026-11-29 17:00:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("12.00"), XlsxCell.Text("零钱"), XlsxCell.Text("CNY")),
        )
        val s2Rows = listOf(
            listOf("时间", "类型", "金额", "账户").map { XlsxCell.Text(it) },
            listOf(XlsxCell.Text("2026-11-29 17:05:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("24.00"), XlsxCell.Text("零钱")),
        )
        val infoRows = listOf(listOf(XlsxCell.Text("填写说明"), XlsxCell.Text("仅示例")))
        multiXlsx.outputStream().use {
            XlsxWriter.write(
                listOf(
                    XlsxSheet("首张账单", s1Rows),
                    XlsxSheet("第二张账单", s2Rows),
                    XlsxSheet("填写说明", infoRows),
                ),
                it,
            )
        }
        val multiParsed = TableImportParsers.parseSpreadsheetFile(multiXlsx)
        assertEquals("首张账单", multiParsed.sheetName)
        assertEquals(3, multiParsed.totalSheetCount)
        assertEquals(listOf("第二张账单"), multiParsed.skippedRecognizedSheetNames)
        assertEquals(1, multiParsed.rows.size)

        // Count export / template with 1 bill sheet + summary/instruction sheets has empty skippedRecognizedSheetNames
        val templateXlsx = tempFolder.newFile("count-template-multi.xlsx")
        val detailRows = listOf(
            listOf("时间", "类型", "金额", "账户").map { XlsxCell.Text(it) },
            listOf(XlsxCell.Text("2026-11-29 17:10:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("15.00"), XlsxCell.Text("零钱")),
        )
        val summaryRows = listOf(listOf(XlsxCell.Text("账户"), XlsxCell.Text("余额")))
        templateXlsx.outputStream().use {
            XlsxWriter.write(listOf(XlsxSheet("账单明细", detailRows), XlsxSheet("账户汇总", summaryRows)), it)
        }
        val templateParsed = TableImportParsers.parseSpreadsheetFile(templateXlsx)
        assertEquals(2, templateParsed.totalSheetCount)
        assertTrue(templateParsed.skippedRecognizedSheetNames.isEmpty())

        // Typed refund origin hint: WeChat -> MERCHANT_ORDER_NO; Alipay derived vs merchant fallback
        val wxRefundCsv = tempFolder.newFile("wx-hint-kind.csv")
        wxRefundCsv.writeText(
            listOf(
                "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                "2026-11-29 18:00:00,商户消费-退款,测试商户,商品,收入,¥10.00,零钱,已退款,503000WXH,M_WXH,",
            ).joinToString("\n"),
            StandardCharsets.UTF_8,
        )
        val wxHintRow = TableImportParsers.parseSpreadsheetFile(wxRefundCsv).rows.single()
        assertEquals("M_WXH", wxHintRow.originalTradeIdHint)
        assertEquals(OriginalTradeHintKind.MERCHANT_ORDER_NO, wxHintRow.originalTradeIdHintKind)

        val aliRefundCsv = tempFolder.newFile("ali-hint-kind.csv")
        aliRefundCsv.writeText(
            listOf(
                "交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注",
                "2026-11-29 18:01:00,退款,测试商户,退款,收入,10.00,支付宝余额,退款成功,20261129ALI_ORIG_R1,M_ALIH1,",
                "2026-11-29 18:02:00,退款,测试商户,退款,收入,10.00,支付宝余额,退款成功,20261129ALINOUNDERSCORE,M_ALIH2,",
            ).joinToString("\n"),
            StandardCharsets.UTF_8,
        )
        val aliHintRows = TableImportParsers.parseSpreadsheetFile(aliRefundCsv).rows
        assertEquals("20261129ALI_ORIG", aliHintRows[0].originalTradeIdHint)
        assertEquals(OriginalTradeHintKind.PLATFORM_TRADE_ID, aliHintRows[0].originalTradeIdHintKind)
        assertEquals("M_ALIH2", aliHintRows[1].originalTradeIdHint)
        assertEquals(OriginalTradeHintKind.MERCHANT_ORDER_NO, aliHintRows[1].originalTradeIdHintKind)
    }

    @Test
    fun round13HandlesFullWidthCurrencySuffixesAndHeaderOnlyLeadingSheet() {
        val fullWidthCsv = tempFolder.newFile("fullwidth-currency-suffixes.csv")
        fullWidthCsv.writeText(
            listOf(
                "时间,类型,金额,账户,结算币种／ISO 4217",
                "2026-11-29 18:00:00,支出,30.00,零钱,USD",
                "2026-11-29 18:01:00,支出,30.00,零钱,人民币／CNY",
            ).joinToString("\n"),
            StandardCharsets.UTF_8,
        )
        val fwCsvParsed = TableImportParsers.parseSpreadsheetFile(fullWidthCsv)
        assertEquals(ImportRowKind.PARSE_ERROR, fwCsvParsed.rows[0].rawKind)
        assertTrue(fwCsvParsed.rows[0].reasonText?.contains("非人民币") == true)
        assertEquals(ImportRowKind.NORMAL, fwCsvParsed.rows[1].rawKind)

        val fullWidthBracketXlsx = tempFolder.newFile("fullwidth-brackets-currency.xlsx")
        val wxBracketRows = listOf(
            listOf("交易时间", "交易类型", "交易对方", "商品", "收/支", "金额(元)", "支付方式", "当前状态", "交易单号", "商户单号", "结算币种［ISO 4217］").map { XlsxCell.Text(it) },
            listOf("2026-11-29 18:05:00", "商户消费", "测试店", "商品", "支出", "30.00", "零钱", "支付成功", "4200FW1", "MFW1", "USD").map { XlsxCell.Text(it) },
            listOf("2026-11-29 18:06:00", "商户消费", "测试店", "商品", "支出", "30.00", "零钱", "支付成功", "4200FW2", "MFW2", "CNY").map { XlsxCell.Text(it) },
        )
        fullWidthBracketXlsx.outputStream().use { XlsxWriter.write(listOf(XlsxSheet("微信账单", wxBracketRows)), it) }
        val wxBracketParsed = TableImportParsers.parseSpreadsheetFile(fullWidthBracketXlsx)
        assertEquals(ImportRowKind.PARSE_ERROR, wxBracketParsed.rows[0].rawKind)
        assertEquals(ImportRowKind.NORMAL, wxBracketParsed.rows[1].rawKind)

        // Header-only first recognized Count sheet + two populated recognized sheets -> picks first populated & reports third as skipped
        val headerOnlyFirstXlsx = tempFolder.newFile("header-only-first.xlsx")
        val blankTemplateHeaderOnly = listOf(
            listOf("时间", "类型", "金额", "账户").map { XlsxCell.Text(it) },
            listOf("", "", "", "").map { XlsxCell.Text(it) },
        )
        val novPopulated = listOf(
            listOf("时间", "类型", "金额", "账户").map { XlsxCell.Text(it) },
            listOf(XlsxCell.Text("2026-11-29 19:00:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("19.00"), XlsxCell.Text("零钱")),
        )
        val decPopulated = listOf(
            listOf("时间", "类型", "金额", "账户").map { XlsxCell.Text(it) },
            listOf(XlsxCell.Text("2026-12-01 09:00:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("29.00"), XlsxCell.Text("零钱")),
        )
        headerOnlyFirstXlsx.outputStream().use {
            XlsxWriter.write(
                listOf(
                    XlsxSheet("空白模板", blankTemplateHeaderOnly),
                    XlsxSheet("11月账单", novPopulated),
                    XlsxSheet("12月账单", decPopulated),
                ),
                it,
            )
        }
        val pickedSecond = TableImportParsers.parseSpreadsheetFile(headerOnlyFirstXlsx)
        assertEquals("11月账单", pickedSecond.sheetName)
        assertEquals(3, pickedSecond.totalSheetCount)
        assertEquals(listOf("12月账单"), pickedSecond.skippedRecognizedSheetNames)
        assertEquals(1900L, pickedSecond.rows.single().amountMinor)

        // Header-only first + single populated second -> selects second with empty skippedRecognizedSheetNames
        val headerOnlyPlusOneXlsx = tempFolder.newFile("header-only-plus-one.xlsx")
        headerOnlyPlusOneXlsx.outputStream().use {
            XlsxWriter.write(listOf(XlsxSheet("空白模板", blankTemplateHeaderOnly), XlsxSheet("11月账单", novPopulated)), it)
        }
        val singlePop = TableImportParsers.parseSpreadsheetFile(headerOnlyPlusOneXlsx)
        assertEquals("11月账单", singlePop.sheetName)
        assertEquals(2, singlePop.totalSheetCount)
        assertTrue(singlePop.skippedRecognizedSheetNames.isEmpty())

        // All recognized sheets header-only -> still throws empty data error
        val allBlankXlsx = tempFolder.newFile("all-blank.xlsx")
        allBlankXlsx.outputStream().use { XlsxWriter.write(listOf(XlsxSheet("空白模板", blankTemplateHeaderOnly)), it) }
        val emptyErr = runCatching { TableImportParsers.parseSpreadsheetFile(allBlankXlsx) }.exceptionOrNull()
        assertTrue(emptyErr is SpreadsheetFormatException)
        assertTrue(emptyErr?.message?.contains("未找到任何账单数据行") == true)
    }

    @Test
    fun round14CjkQuotedCurrencyHeadersPreserveUnderscoreAndSkipRemarkOnlyColumns() {
        val cjkHeaders = listOf(
            "币种「ISO」",
            "币种『ISO』",
            "币种《ISO》",
            "Currency_Code「ISO 4217」",
            "币种\u3000ISO",
            "Currency Code ISO 4217",
            "结算币种（ISO 4217）",
            "结算币种_ISO 4217",
        )
        for ((idx, header) in cjkHeaders.withIndex()) {
            val csv = tempFolder.newFile("r14-cjk-currency-$idx.csv")
            csv.writeText(
                listOf(
                    "时间,类型,金额,账户,$header",
                    "2026-11-29 12:00:00,支出,30.00,零钱,USD",
                ).joinToString("\n"),
                StandardCharsets.UTF_8,
            )
            val parsed = TableImportParsers.parseSpreadsheetFile(csv)
            assertEquals("Failed for header=$header", ImportRowKind.PARSE_ERROR, parsed.rows.single().rawKind)
            assertTrue("Failed for header=$header", parsed.rows.single().reasonText?.contains("非人民币") == true)
        }

        // Preserve '_' and space-suffix rate guard so unrelated columns like currency_rate / currency rate are not treated as currency code
        for ((idx, nonCurrencyCol) in listOf(
            "currency_rate", "currency rate", "原币种（兑换汇率）", "原币种／兑换汇率", "Currency (Exchange Rate)",
            "原币种（兑换汇率／参考）",
        ).withIndex()) {
            val rateCsv = tempFolder.newFile("r14-currency-rate-$idx.csv")
            rateCsv.writeText(
                listOf(
                    "时间,类型,金额,账户,$nonCurrencyCol",
                    "2026-11-29 12:05:00,支出,30.00,零钱,1.0000",
                ).joinToString("\n"),
                StandardCharsets.UTF_8,
            )
            val rateParsed = TableImportParsers.parseSpreadsheetFile(rateCsv)
            assertEquals("Failed for col=$nonCurrencyCol", ImportRowKind.NORMAL, rateParsed.rows.single().rawKind)
            assertEquals(3000L, rateParsed.rows.single().amountMinor)
        }

        // Sheet 1 has Count header in A1:D1 + Z1="填写说明" and Z2="请在下一张表填写" (recognized bill columns blank) -> selects Sheet 2
        val remarkOnlySheet = listOf(
            listOf("时间", "类型", "金额", "账户", "填写说明").map { XlsxCell.Text(it) },
            listOf(XlsxCell.Blank, XlsxCell.Blank, XlsxCell.Blank, XlsxCell.Blank, XlsxCell.Text("请在下一张表填写")),
        )
        val realSheet = listOf(
            listOf("时间", "类型", "金额", "账户").map { XlsxCell.Text(it) },
            listOf(XlsxCell.Text("2026-11-29 13:00:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("42.00"), XlsxCell.Text("零钱")),
        )
        val remarkXlsx = tempFolder.newFile("r14-remark-only-first.xlsx")
        remarkXlsx.outputStream().use {
            XlsxWriter.write(
                listOf(
                    XlsxSheet("填写说明页", remarkOnlySheet),
                    XlsxSheet("实账", realSheet),
                ),
                it,
            )
        }
        val picked = TableImportParsers.parseSpreadsheetFile(remarkXlsx)
        assertEquals("实账", picked.sheetName)
        assertTrue(picked.skippedRecognizedSheetNames.isEmpty())
        assertEquals(4200L, picked.rows.single().amountMinor)

        // Malformed row with data in a recognized bill column ("时间") must still surface as PARSE_ERROR
        val malformedCsv = tempFolder.newFile("r14-malformed-recognized-col.csv")
        malformedCsv.writeText(
            listOf(
                "时间,类型,金额,账户",
                "2026-11-29 13:10:00,支出,15.00,零钱",
                "不是日期,,,",
            ).joinToString("\n"),
            StandardCharsets.UTF_8,
        )
        val malformedParsed = TableImportParsers.parseSpreadsheetFile(malformedCsv)
        assertEquals(2, malformedParsed.rows.size)
        assertEquals(ImportRowKind.NORMAL, malformedParsed.rows[0].rawKind)
        assertEquals(ImportRowKind.PARSE_ERROR, malformedParsed.rows[1].rawKind)
    }

    @Test
    fun rateColumnsAndFooterMarkersDoNotHideBillRows() {
        val csv = tempFolder.newFile("bill-footer.csv").apply {
            writeText(
                "填写说明,时间,类型,金额,账户,Currency\tRate,Currency\u2003Rate,Currency Code\tRate,原币种\u2003兑换汇率\n" +
                    "特别提示,,,,,,,,\n" +
                    "特别提示,,,12.50,,,,,\n" +
                    ",2026-11-29 12:00:00,支出,30.00,零钱,1.00,1.00,1.00,1.25\n",
                StandardCharsets.UTF_8,
            )
        }
        val rows = TableImportParsers.parseSpreadsheetFile(csv).rows
        assertEquals(listOf(ImportRowKind.PARSE_ERROR, ImportRowKind.NORMAL), rows.map { it.rawKind })
        assertEquals(3, rows.first().sourceRowNumber)
        assertEquals(3000L, rows.last().amountMinor)

        val xlsx = tempFolder.newFile("bill-footer.xlsx")
        val header = listOf("填写说明", "时间", "类型", "金额", "账户").map { XlsxCell.Text(it) }
        xlsx.outputStream().use {
            XlsxWriter.write(
                listOf(
                    XlsxSheet("异常账单", listOf(header, listOf(
                        XlsxCell.Text("特别提示"), XlsxCell.Blank, XlsxCell.Blank, XlsxCell.NumberLiteral("12.50"),
                    ))),
                    XlsxSheet("有效账单", listOf(header, listOf(
                        XlsxCell.Blank, XlsxCell.Text("2026-11-29 12:00:00"), XlsxCell.Text("支出"),
                        XlsxCell.NumberLiteral("30.00"), XlsxCell.Text("零钱"),
                    ))),
                ),
                it,
            )
        }
        val workbook = TableImportParsers.parseSpreadsheetFile(xlsx)
        assertEquals("异常账单", workbook.sheetName)
        assertEquals(ImportRowKind.PARSE_ERROR, workbook.rows.single().rawKind)

        val platform = tempFolder.newFile("wechat-footer.csv").apply {
            writeText(
                "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注\n" +
                    "2026-11-29 12:00:00,商户消费,店家,商品,支出,30.00,零钱,支付成功,WX2026112901,,\n" +
                    "特别提示：以上供参考,,,,,,,,,,\n",
            )
        }
        assertEquals(ImportRowKind.NORMAL, TableImportParsers.parseSpreadsheetFile(platform).rows.single().rawKind)
    }
}
