package dev.count.ledger.automation

import dev.count.ledger.data.RecognitionRepository
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiPlatformAutomationTest {
    private val captureAt = 1_762_000_000_000L

    @Test
    fun windowPolicyGatesEachPlatformStrictlyWithoutReadingBrowsePages() {
        // WeChat unchanged
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.WECHAT, "com.tencent.kinda.framework.widget.v2.UIPageFragmentActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.WECHAT, "com.tencent.mm.ui.LauncherUI"),
        )

        // Alipay
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.alipay.android.msp.ui.views.MspContainerActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.alipay.mobile.bill.detail.ui.BillDetailActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.alipay.mobile.nebulacore.ui.H5Activity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(
                AutomationPlatform.ALIPAY,
                "com.alipay.android.phone.businesscommon.ucdp.nfc.activity.NResPageActivity",
            ),
        )
        assertTrue(
            AutomationWindowPolicy.isWalletPaymentActivity(
                AutomationPlatform.ALIPAY,
                "com.alipay.android.phone.businesscommon.ucdp.nfc.activity.NResPageActivity",
            ),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.eg.android.AlipayGphone.AlipayLogin"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.alipay.mobile.quinox.LauncherActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.alipay.mobile.nebulax.integration.mpaas.activity.NebulaActivity\$LiteProcess"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.alipay.mobile.antforest.AntForestActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.alipay.mobile.social.SocialChatActivity"),
        )

        // Meituan
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.meituan.android.cashier.MTCashierActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.meituan.pay.activity.PayResultActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ARM_CHECKOUT_ONLY,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.meituan.android.order.OrderConfirmActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.titans.MTWebActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.meituan.mrn.MRNBaseActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.meituan.MainActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.meituan.poi.PoiDetailActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.meituan.order.OrderListActivity"),
        )

        // Taobao
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.TAOBAO, "com.alipay.android.msp.ui.views.MspContainerActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.TAOBAO, "com.taobao.order.OrderDetailActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ARM_CHECKOUT_ONLY,
            AutomationWindowPolicy.evaluate(AutomationPlatform.TAOBAO, "com.taobao.android.purchase.PurchaseActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.TAOBAO, "com.taobao.browser.BrowserActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.TAOBAO, "com.taobao.tao.TBMainActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.TAOBAO, "com.taobao.android.detail.wrapper.activity.DetailActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.TAOBAO, "com.taobao.android.cart.CartActivity"),
        )

        // Douyin
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.DOUYIN, "com.bytedance.caijing.CJPayActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.DOUYIN, "com.ss.android.ugc.aweme.cjpay.result.PayResultActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.DOUYIN, "com.ss.android.ugc.aweme.commerce.OrderDetailActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.DOUYIN, "com.ss.android.ugc.aweme.cjpay.BillDetailActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ARM_CHECKOUT_ONLY,
            AutomationWindowPolicy.evaluate(AutomationPlatform.DOUYIN, "com.ss.android.ugc.aweme.commerce.OrderConfirmActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.DOUYIN, "com.bytedance.ies.bullet.ui.common.BulletContainerActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.DOUYIN, "com.ss.android.ugc.aweme.main.MainActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.DOUYIN, "com.ss.android.ugc.aweme.live.LivePlayActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.DOUYIN, "com.ss.android.ugc.aweme.detail.ui.DetailActivity"),
        )

        // Pinduoduo
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.PINDUODUO, "com.xunmeng.pinduoduo.activity.NewPageActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.PINDUODUO, "com.xunmeng.pinduoduo.wallet.BillDetailActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.PINDUODUO, "com.xunmeng.pinduoduo.cashier.CashierActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ARM_CHECKOUT_ONLY,
            AutomationWindowPolicy.evaluate(AutomationPlatform.PINDUODUO, "com.xunmeng.pinduoduo.order.OrderConfirmActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.PINDUODUO, "com.xunmeng.pinduoduo.ui.activity.MainFrameActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.PINDUODUO, "com.xunmeng.pinduoduo.goods.GoodsDetailActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.PINDUODUO, "com.xunmeng.pinduoduo.order.OrderListActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.PINDUODUO, "com.xunmeng.pinduoduo.order.OrderDetailActivity"),
        )

        assertTrue(AutomationWindowPolicy.allowsScrollTrigger(AutomationPlatform.WECHAT))
        assertTrue(AutomationWindowPolicy.allowsScrollTrigger(AutomationPlatform.ALIPAY))
        assertFalse(AutomationWindowPolicy.allowsScrollTrigger(AutomationPlatform.MEITUAN))
        assertFalse(AutomationWindowPolicy.allowsScrollTrigger(AutomationPlatform.TAOBAO))
        assertFalse(AutomationWindowPolicy.allowsScrollTrigger(AutomationPlatform.DOUYIN))
        assertFalse(AutomationWindowPolicy.allowsScrollTrigger(AutomationPlatform.PINDUODUO))

        assertFalse(AutomationWindowPolicy.looksLikeActivityClassName("com.alipay.mobile.ui.PayPopupWindow"))
        assertFalse(AutomationWindowPolicy.looksLikeActivityClassName("com.taobao.android.a.b"))
        assertTrue(AutomationWindowPolicy.looksLikeActivityClassName("com.sankuai.meituan.pay.PayResultActivity"))

        // Real-device discovered containers & granular scroll trigger assertions
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.eh.framework.EHContainerActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.waimai.platform.machpro.container.WMMPActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.waimai.reactnative.WmRNActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.waimai.business.page.homepage.TakeoutActivity"),
        )
        assertFalse(
            AutomationWindowPolicy.allowsScrollTrigger(
                AutomationPlatform.MEITUAN,
                "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
            ),
        )
        assertTrue(
            AutomationWindowPolicy.allowsScrollTrigger(
                AutomationPlatform.MEITUAN,
                "com.sankuai.eh.framework.EHContainerActivity",
            ),
        )
        assertFalse(
            AutomationWindowPolicy.allowsScrollTrigger(
                AutomationPlatform.MEITUAN,
                "com.meituan.android.pt.homepage.activity.MainActivity",
            ),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.alipay.android.app.flybird.ui.FlyBirdWindowActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity\$App01"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.alipay.mobile.nebulax.xriver.activity.XRiverTransActivity\$Main"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.ALIPAY, "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity\$LiteProcess"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.TAOBAO, "com.taobao.tao.alipay.AlipayCashDeskActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.TAOBAO, "com.taobao.themis.container.app.TMSActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.DOUYIN, "com.bytedance.cjpay.fe.HybridContainerActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.DOUYIN, "com.bytedance.hybrid.spark.page.SparkActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.DOUYIN, "com.ss.android.ugc.aweme.bullet.ui.BulletContainerActivity"),
        )
        assertTrue(
            AutomationWindowPolicy.allowsScrollTrigger(
                AutomationPlatform.DOUYIN,
                "com.ss.android.ugc.aweme.bullet.ui.BulletContainerActivity",
            ),
        )
        assertTrue(
            AutomationWindowPolicy.allowsScrollTrigger(
                AutomationPlatform.PINDUODUO,
                "com.xunmeng.pinduoduo.activity.NewPageActivity",
            ),
        )
    }

    @Test
    fun alipayLegacyTradeOrderNumberTakesPriorityOverMerchantOrder() {
        val parsed = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "美团优选", "-48.00", "交易成功", "付款时间：2026-11-29 17:00:00",
                    "商家订单号：SHOP20261129151", "交易订单号：ALI20261129151", "支付宝余额",
                ),
            ),
        ) as WeChatParseOutcome.Accepted
        assertEquals("ALI20261129151", parsed.draft.tradeId)
    }

    @Test
    fun parsesAlipayImmediateHistoryExpenseIncomeAndRejectsNoise() {
        val immediate = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.android.msp.ui.views.MspContainerActivity",
                lines = listOf(
                    "支付成功",
                    "星巴克咖啡",
                    "¥32.00",
                    "蚂蚁积分抵扣 1.00元",
                    "随机立减 2.00元",
                    "实付金额：¥29.00",
                    "付款方式：招商银行储蓄卡(7619)",
                    "完成",
                ),
            ),
        ) as WeChatParseOutcome.Accepted
        assertEquals(2900L, immediate.draft.amountMinor)
        assertEquals("星巴克咖啡", immediate.draft.merchant)
        assertEquals(WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, immediate.draft.pageType)
        assertEquals("招商银行储蓄卡(****)", immediate.draft.paymentChannelHint)
        assertEquals("7619", immediate.draft.ephemeralCardTail4)
        assertFalse(immediate.draft.evidenceLines.joinToString("\n").contains("7619"))

        val historyExpenseSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.ALIPAY.primaryPackage,
            capturedAtEpochMs = captureAt,
            rootClassName = "com.alipay.mobile.bill.detail.ui.BillDetailActivity",
            lines = listOf(
                "账单详情",
                "瑞幸咖啡",
                "-18.50",
                "当前状态",
                "交易成功",
                "付款方式",
                "余额",
                "创建时间",
                "2026-11-28 09:15:22",
                "支付宝交易号",
                "202611282200149876543210",
            ),
        )
        assertEquals(
            WeChatParseOutcome.Ignored("history_detail_disabled"),
            MultiPlatformPaymentParser.parse(historyExpenseSnap, allowHistoryDetail = false),
        )
        val historyExpense = (MultiPlatformPaymentParser.parse(historyExpenseSnap, allowHistoryDetail = true)
            as WeChatParseOutcome.Accepted).draft
        assertEquals(1850L, historyExpense.amountMinor)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, historyExpense.pageType)
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, historyExpense.transactionType)
        assertEquals("瑞幸咖啡", historyExpense.merchant)
        assertEquals("202611282200149876543210", historyExpense.tradeId)
        assertEquals("余额", historyExpense.paymentChannelHint)
        assertTrue(historyExpense.timeEvidenced)

        // Alipay single bill detail opened via XRiverActivity with a "全部账单" shortcut link
        val xRiverBillLines = historyExpenseSnap.lines + "全部账单"
        assertTrue(xRiverBillLines.none { it in AutomationWindowPolicy.earlyAbortMarkersFor(AutomationPlatform.ALIPAY) })
        assertFalse(AutomationWindowPolicy.looksLikeNonPaymentScreen(AutomationPlatform.ALIPAY, xRiverBillLines))
        val xRiverExpense = (MultiPlatformPaymentParser.parse(
            historyExpenseSnap.copy(
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = xRiverBillLines,
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(1850L, xRiverExpense.amountMinor)
        assertEquals("瑞幸咖啡", xRiverExpense.merchant)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, xRiverExpense.pageType)

        // Alipay bill list header with "全部账单" and no single-detail evidence stays rejected
        val alipayListLines = listOf("全部账单", "示例商户", "-18.50", "-22.00")
        assertTrue(AutomationWindowPolicy.looksLikeNonPaymentScreen(AutomationPlatform.ALIPAY, alipayListLines))
        assertEquals(
            WeChatParseOutcome.Ignored("non_payment_or_list"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.ALIPAY.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    lines = alipayListLines,
                ),
            ),
        )

        val historyIncome = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                lines = listOf(
                    "账单详情",
                    "张三",
                    "+100.00",
                    "当前状态：交易成功",
                    "收款方式：余额宝",
                    "创建时间：2026-11-28 10:00:00",
                    "支付宝交易号：202611282200149999888877",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(10000L, historyIncome.amountMinor)
        assertEquals(WeChatPaymentParser.TX_TYPE_INCOME, historyIncome.transactionType)
        assertEquals("余额宝", historyIncome.paymentChannelHint)

        val historyRefund = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                lines = listOf(
                    "账单详情",
                    "瑞幸咖啡",
                    "+18.50",
                    "退款成功",
                    "退款金额 ¥18.50",
                    "退回余额宝",
                    "支付宝交易号：2026112822001411112222",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.TX_TYPE_REFUND, historyRefund.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, historyRefund.pageType)
        assertEquals(1850L, historyRefund.amountMinor)
        assertEquals("余额宝", historyRefund.paymentChannelHint)
        assertEquals("瑞幸咖啡", historyRefund.merchant)
        assertEquals("退款", historyRefund.sceneTag)

        val rejectedCases = listOf(
            listOf("全部账单", "月度账单", "-20.00", "-30.00", "-15.00"),
            listOf("支付失败", "瑞幸咖啡", "¥18.50"),
            listOf("请输入支付密码", "付款方式：余额", "¥18.50"),
            listOf("退款中", "退款金额 ¥18.50"),
            listOf("转入余额宝", "¥500.00", "交易成功"),
            listOf("花呗还款", "¥1200.00", "还款成功"),
            listOf("支付助手", "付款通知", "查看详情", "查看详情", "¥18.50"),
        )
        for (lines in rejectedCases) {
            val res = MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(packageName = AutomationPlatform.ALIPAY.primaryPackage, capturedAtEpochMs = captureAt, lines = lines),
            )
            assertTrue("Expected Ignored for Alipay $lines but got $res", res is WeChatParseOutcome.Ignored)
        }
    }

    @Test
    fun parsesMeituanTaobaoDouyinAndTruncatesRecommendations() {
        // Meituan immediate with 猜你喜欢 multiple prices
        val meituan = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = "com.sankuai.meituan.takeoutnew",
                capturedAtEpochMs = captureAt,
                rootClassName = "com.sankuai.meituan.pay.activity.PayResultActivity",
                lines = listOf(
                    "支付成功",
                    "霸王茶姬(万象城店)",
                    "实付",
                    "¥34.50",
                    "已省 5.00元",
                    "配送费 ¥3.00",
                    "查看订单",
                    "猜你喜欢",
                    "烤肉拌饭",
                    "¥19.90",
                    "奶茶双杯",
                    "¥29.90",
                    "小酥肉",
                    "¥9.90",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(3450L, meituan.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, meituan.amountStatus)
        assertEquals("霸王茶姬(万象城店)", meituan.merchant)
        assertEquals(WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, meituan.pageType)

        // Historical Meituan order detail is suppressed to avoid false popups when reviewing past orders
        val meituanDetailSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.MEITUAN.primaryPackage,
            capturedAtEpochMs = captureAt,
            lines = listOf(
                "订单详情",
                "已完成",
                "喜茶(万象城店)",
                "实付 ¥28.00",
                "下单时间：2026-11-28 11:20:00",
                "订单编号：MT2026112800001",
            ),
        )
        assertEquals(
            WeChatParseOutcome.Ignored("order_detail_not_bill"),
            MultiPlatformPaymentParser.parse(meituanDetailSnap, allowHistoryDetail = false),
        )
        assertEquals(
            WeChatParseOutcome.Ignored("order_detail_not_bill"),
            MultiPlatformPaymentParser.parse(meituanDetailSnap, allowHistoryDetail = true),
        )

        // Taobao immediate with 买家已付款 + 猜你喜欢 truncation
        val taobao = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.TAOBAO.primaryPackage,
                capturedAtEpochMs = captureAt,
                lines = listOf(
                    "买家已付款",
                    "品牌官方旗舰店",
                    "实付款 ¥128.50",
                    "店铺优惠 20.00元",
                    "查看订单",
                    "猜你喜欢",
                    "推荐耳机 ¥99.00",
                    "推荐充电线 ¥19.90",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(12850L, taobao.amountMinor)
        assertEquals("品牌官方旗舰店", taobao.merchant)

        // Historical Taobao order detail is suppressed
        assertEquals(
            WeChatParseOutcome.Ignored("order_detail_not_bill"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.TAOBAO.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    lines = listOf(
                        "订单详情",
                        "卖家已发货",
                        "小米官方旗舰店",
                        "实付款 ¥299.00",
                        "付款时间：2026-11-28 12:00:00",
                        "支付宝交易号：2026112822001477776666",
                    ),
                ),
            ),
        )

        // Douyin immediate with 为你推荐 truncation + 抖音零钱
        val douyin = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.DOUYIN.primaryPackage,
                capturedAtEpochMs = captureAt,
                lines = listOf(
                    "支付成功",
                    "字节优选旗舰店",
                    "实付 ¥49.90",
                    "付款方式：抖音零钱",
                    "为你推荐",
                    "好物秒杀 ¥12.90",
                    "爆款零食 ¥24.90",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(4990L, douyin.amountMinor)
        assertEquals("字节优选旗舰店", douyin.merchant)
        assertEquals("抖音零钱", douyin.paymentChannelHint)

        // Historical Douyin order detail is suppressed
        assertEquals(
            WeChatParseOutcome.Ignored("order_detail_not_bill"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.DOUYIN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    lines = listOf(
                        "订单详情",
                        "已支付",
                        "抖音超市",
                        "实付 ¥68.00",
                        "下单时间：2026-11-28 13:10:00",
                        "订单编号：DY2026112800088",
                    ),
                ),
            ),
        )

        // No merchant falls back to null rather than generic button text
        val noMerchant = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt,
                lines = listOf("支付成功", "实付 ¥15.00", "查看订单", "返回首页"),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(1500L, noMerchant.amountMinor)
        assertNull(noMerchant.merchant)

        // Commerce rejections
        val rejectedCommerce = listOf(
            AutomationPlatform.MEITUAN to listOf("全部订单", "霸王茶姬", "-¥34.50", "-¥28.00", "-¥19.90"),
            AutomationPlatform.MEITUAN to listOf("等待付款", "剩余支付时间 14:59", "¥34.50"),
            AutomationPlatform.TAOBAO to listOf("加入购物车", "品牌官方旗舰店", "¥128.50"),
            AutomationPlatform.TAOBAO to listOf("交易关闭", "品牌官方旗舰店", "¥128.50"),
            AutomationPlatform.DOUYIN to listOf("发弹幕", "抖音商城", "¥49.90"),
            AutomationPlatform.DOUYIN to listOf("退款中", "退款金额 ¥49.90"),
        )
        for ((platform, lines) in rejectedCommerce) {
            val res = MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(packageName = platform.primaryPackage, capturedAtEpochMs = captureAt, lines = lines),
            )
            assertTrue("Expected Ignored for $platform $lines but got $res", res is WeChatParseOutcome.Ignored)
        }
    }

    @Test
    fun parsesRealMeituanCheckoutSplitDecimalsOrderDetailAndWalletBillSafely() {
        // 1. HybridCashierActivity checkout screen -> ignored as pending_or_checkout, extracts 3859L hint
        val cashierLines = listOf(
            "返回按钮",
            "订单",
            "交易剩余时间 14:58",
            "¥",
            "38.59",
            "支付方式",
            "美团支付",
            "中国工商银行储蓄卡",
            "()",
            "上次用过",
            "确认交易",
        )
        assertEquals(
            WeChatParseOutcome.Ignored("pending_or_checkout"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.meituan.android.hybridcashier.HybridCashierActivity",
                    lines = cashierLines,
                ),
            ),
        )
        assertEquals(
            3859L,
            MultiPlatformPaymentParser.extractCheckoutAmountHintMinor(AutomationPlatform.MEITUAN, cashierLines),
        )

        // 2. WMOrderDetailActivity multi-item top screen with 4-node split decimals + private address
        val orderDetailTopLines = listOf(
            "17:50预计送达",
            "等待商家拣货",
            "订单信息",
            "配送地址",
            "测试路1号院 (青年公寓)",
            "张**(先生) 138****1234",
            "修改",
            "备注信息",
            "未添加",
            "商品费用",
            "小象超市（测试店）",
            "收藏",
            "千层蛋糕400g",
            "实付",
            "¥",
            "14",
            ".",
            "68",
            "鲜鸡蛋30枚",
            "实付",
            "¥",
            "22",
            ".",
            "91",
        )
        // 2a. Without checkout hint (e.g. viewing historical order or tracking) -> ignored as order_detail_not_bill
        assertEquals(
            WeChatParseOutcome.Ignored("order_detail_not_bill"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt + 5_000L,
                    rootClassName = "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
                    lines = orderDetailTopLines,
                ),
            ),
        )
        assertEquals(
            "小象超市（测试店）",
            MultiPlatformPaymentParser.extractStoreNameFromOrderDetail(AutomationPlatform.MEITUAN, orderDetailTopLines),
        )

        // 2b. With checkout hint (live post-payment landing) -> immediate PAYMENT_SUCCESS 3859L, address stripped
        val liveOrderAccepted = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt + 5_000L,
                rootClassName = "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
                lines = orderDetailTopLines,
                checkoutAmountHintMinor = 3859L,
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(3859L, liveOrderAccepted.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, liveOrderAccepted.amountStatus)
        assertEquals("小象超市（测试店）", liveOrderAccepted.merchant)
        assertEquals(WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, liveOrderAccepted.pageType)
        val joinedEvidence = liveOrderAccepted.evidenceLines.joinToString("\n")
        assertFalse(joinedEvidence.contains("测试路1号院"))
        assertFalse(joinedEvidence.contains("138****1234"))

        // 2c. Bottom order detail without checkout hint -> ignored as order_detail_not_bill
        val orderDetailBottomLines = listOf(
            "鲜鸡蛋30枚",
            "实付",
            "¥",
            "22",
            ".",
            "91",
            "配送费 ¥3.00",
            "实付合计",
            "¥",
            "38",
            ".",
            "59",
            "订单编号：202611280001",
            "下单时间：2026-11-28 17:20:30",
            "等待商家拣货",
        )
        assertEquals(
            WeChatParseOutcome.Ignored("order_detail_not_bill"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt + 8_000L,
                    rootClassName = "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
                    lines = orderDetailBottomLines,
                    detailMerchantHint = "小象超市（测试店）",
                ),
            ),
        )

        // 3. Meituan wallet bill detail (EHContainerActivity)
        val walletBillAccepted = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt + 20_000L,
                rootClassName = "com.sankuai.eh.framework.EHContainerActivity",
                lines = listOf(
                    "账单详情",
                    "小象超市",
                    "-38.59",
                    "当前状态：交易成功",
                    "支付方式：中国工商银行储蓄卡(7619)",
                    "交易时间：2026-11-28 17:20:38",
                    "交易单号：MT20261128000099",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(3859L, walletBillAccepted.amountMinor)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, walletBillAccepted.pageType)
        assertEquals("中国工商银行储蓄卡(****)", walletBillAccepted.paymentChannelHint)
        assertEquals("7619", walletBillAccepted.ephemeralCardTail4)
        assertEquals("MT20261128000099", walletBillAccepted.tradeId)
    }

    @Test
    fun filtersMeituanRiderTrackingAndCapturesWalletBillDetailCleanly() {
        // 1. Additional Meituan container & scroll policy assertions
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.eh.framework.EHTransparentActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.meituan.android.wallet.BillDetailActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, "com.sankuai.titans.KNBWebViewActivity"),
        )
        assertTrue(
            AutomationWindowPolicy.allowsScrollTrigger(
                AutomationPlatform.MEITUAN,
                "com.sankuai.eh.framework.EHTransparentActivity",
            ),
        )

        // 2. Meituan total bill list -> hits early abort ("收支统计") AND ignored as non_payment_or_list
        val billListLines = listOf(
            "QAAAAZJREFUAwCP14LPifDLXgAAAABJRU5ErkJggg==",
            "账单",
            "当前账号",
            "180 1234 7476",
            "全部",
            "支出",
            "收支统计",
            "示例店铺A 订单详情",
            "-18.37",
            "11-28 18:20",
            "示例店铺B 订单详情",
            "-20.37",
            "11-28 18:12",
        )
        val meituanEarlyAbort = AutomationWindowPolicy.earlyAbortMarkersFor(AutomationPlatform.MEITUAN)
        assertTrue(billListLines.any { it in meituanEarlyAbort })
        assertEquals(
            WeChatParseOutcome.Ignored("non_payment_or_list"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.sankuai.eh.framework.EHContainerActivity",
                    lines = billListLines,
                ),
            ),
        )

        // 3. Meituan wallet single bill detail inside EHContainerActivity with WebView noise & footer links
        val walletDetailLines = listOf(
            "QAAAAZJREFUAwCP14LPifDLXgAAAABJRU5ErkJggg==",
            "账单详情",
            "46d86c81f3481bd9a82647dcf385ed006709",
            "示例店铺（测试店）",
            "-18.37",
            "优惠",
            "-5.00",
            "交易状态：交易完成",
            "支付方式：中国工商银行储蓄卡(7619)",
            "交易时间：2026-11-28 18:20:05",
            "交易单号：MT202611281820001",
            "美团借钱",
            "金融服务",
            "我的钱包",
        )
        assertFalse(AutomationWindowPolicy.looksLikeNonPaymentScreen(AutomationPlatform.MEITUAN, walletDetailLines))
        assertTrue(walletDetailLines.none { it in meituanEarlyAbort })
        val walletDetailAccepted = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.sankuai.eh.framework.EHContainerActivity",
                lines = walletDetailLines,
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(1837L, walletDetailAccepted.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, walletDetailAccepted.amountStatus)
        assertEquals("示例店铺（测试店）", walletDetailAccepted.merchant)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, walletDetailAccepted.pageType)
        assertEquals("MT202611281820001", walletDetailAccepted.tradeId)
        assertEquals("7619", walletDetailAccepted.ephemeralCardTail4)
        val walletEvidence = walletDetailAccepted.evidenceLines.joinToString("\n")
        assertFalse(walletEvidence.contains("QAAAAZJREFUAw"))
        assertFalse(walletEvidence.contains("46d86c81f3481bd9a82647dcf385ed006709"))
        assertFalse(walletEvidence.contains("7619"))

        // 4. Re-opening an in-progress Meituan rider delivery tracking page -> ignored as order_detail_not_bill
        val riderTrackingNoAmount = listOf(
            "骑手正在赶往",
            "预计18:45送达",
            "联系骑手",
            "订单信息",
            "商品费用",
            "示例店铺",
        )
        assertEquals(
            WeChatParseOutcome.Ignored("order_detail_not_bill"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
                    lines = riderTrackingNoAmount,
                    checkoutAmountHintMinor = null,
                ),
            ),
        )
        val riderTrackingSinglePaidNoTotal = listOf(
            "骑手正在赶往",
            "预计18:45送达",
            "联系骑手",
            "订单信息",
            "商品费用",
            "示例店铺",
            "实付 ¥18.37",
        )
        assertEquals(
            WeChatParseOutcome.Ignored("order_detail_not_bill"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
                    lines = riderTrackingSinglePaidNoTotal,
                    checkoutAmountHintMinor = null,
                ),
            ),
        )

        // 5. Completed historical WMOrderDetailActivity without checkout hint is ignored as order_detail_not_bill
        val completedOrderLines = listOf(
            "订单信息",
            "商品费用",
            "已完成",
            "待评价",
            "示例店铺",
            "合计 ¥18.37",
            "订单编号：MT999",
            "下单时间：2026-11-28 18:20:00",
        )
        assertFalse(AutomationWindowPolicy.looksLikeNonPaymentScreen(AutomationPlatform.MEITUAN, completedOrderLines))
        assertEquals(
            WeChatParseOutcome.Ignored("order_detail_not_bill"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
                    lines = completedOrderLines,
                ),
            ),
        )

        // 6. Spaced mobile phone masking
        assertEquals("138****5678", WeChatPaymentParser.normalizeLine("138 1234 5678"))
    }

    @Test
    fun parsesRealDouyinWalletBillWithExpiredPromoAndMasksCardTail() {
        val douyinWalletLines = listOf(
            "返回 按钮",
            "删除",
            "示例餐饮科技有限公司",
            "-28.00",
            "支付成功",
            "支付时间2026-11-23 16:04:12",
            "支付方式抖音支付(工行储蓄卡1234)",
            "免单奖励下单后抽免单",
            "已过期，下单后24小时内可抽",
            "恭喜你，有机会获得16元支付红包",
            "规则",
            "抖音支付积分积分2日未领取已过期",
            "商户单号1118413552333170000",
            "交易单号2001022611230706919770100000",
            "点击展开",
            "商品订单",
            "常见问题",
            "如何申请退款",
            "咨询订单退款规则",
        )
        val draft = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.DOUYIN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.ss.android.ugc.aweme.bullet.ui.BulletContainerActivity",
                lines = douyinWalletLines,
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(2800L, draft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, draft.amountStatus)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, draft.pageType)
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, draft.transactionType)
        assertEquals("示例餐饮科技有限公司", draft.merchant)
        assertEquals("2001022611230706919770100000", draft.tradeId)
        assertTrue(draft.timeEvidenced)
        assertEquals("抖音支付(工行储蓄卡****)", draft.paymentChannelHint)
        assertEquals("1234", draft.ephemeralCardTail4)
        val evidence = draft.evidenceLines.joinToString("\n")
        assertFalse(evidence.contains("1234"))
        assertFalse(evidence.contains("如何申请退款"))

        // Genuinely expired unpaid bill without settled anchor stays ignored
        assertEquals(
            WeChatParseOutcome.Ignored("failed_or_cancelled"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.DOUYIN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    lines = listOf("账单详情", "示例商户", "¥28.00", "订单已过期"),
                ),
            ),
        )
        assertEquals(
            WeChatParseOutcome.Ignored("failed_or_cancelled"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.DOUYIN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    lines = listOf("账单详情", "示例商户", "¥28.00", "已过期"),
                ),
            ),
        )
    }

    @Test
    fun parsesPostPaymentResultsWithUpsellAndPromoBannersSafely() {
        // 1. Alipay FlyBird cashier marks cross-app wallet payment activity
        assertTrue(
            AutomationWindowPolicy.isWalletPaymentActivity(
                AutomationPlatform.ALIPAY,
                "com.alipay.android.app.flybird.ui.FlyBirdWindowActivity",
            ),
        )

        // 2. Alipay immediate success screen with passwordless upsell + red-packet banner
        val alipayWithUpsell = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.android.msp.ui.views.MspContainerActivity",
                lines = listOf(
                    "支付成功",
                    "瑞幸咖啡",
                    "¥18.50",
                    "开通免密支付享立减",
                    "恭喜获得5元支付红包",
                    "完成",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(1850L, alipayWithUpsell.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, alipayWithUpsell.amountStatus)
        assertEquals("瑞幸咖啡", alipayWithUpsell.merchant)
        assertEquals(WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, alipayWithUpsell.pageType)

        // 3. Pure passwordless upsell prompt without settlement anchor remains ignored
        assertEquals(
            WeChatParseOutcome.Ignored("pending_or_checkout"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.ALIPAY.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    lines = listOf("开通免密", "瑞幸咖啡", "¥18.50"),
                ),
            ),
        )

        // 4. Douyin immediate group-buy completion ("下单成功") with upsell + promo banners
        val douyinImmediate = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.DOUYIN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.bytedance.caijing.CJPayActivity",
                lines = listOf(
                    "下单成功",
                    "示例美食店",
                    "实付 ¥29.90",
                    "开通免密下次更快",
                    "抽免单最高免88元",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(2990L, douyinImmediate.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, douyinImmediate.amountStatus)
        assertEquals("示例美食店", douyinImmediate.merchant)
        assertEquals(WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, douyinImmediate.pageType)
    }

    @Test
    fun parsesPinduoduoPaymentVoucherImmediateCompletionAndRejectsNoise() {
        // 1. PDD 支付凭据 with negative amount, card tail ****1234, and allowHistoryDetail gate
        val voucherSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.PINDUODUO.primaryPackage,
            capturedAtEpochMs = captureAt,
            rootClassName = "com.xunmeng.pinduoduo.activity.NewPageActivity",
            lines = listOf(
                "支付凭据",
                "-29.90",
                "商品说明：示例日用百货",
                "付款方式：工商银行(****1234)",
                "交易时间：2026-11-28 19:30:12",
                "交易单号：2026112800009988776655",
            ),
        )
        assertEquals(
            WeChatParseOutcome.Ignored("history_detail_disabled"),
            MultiPlatformPaymentParser.parse(voucherSnap, allowHistoryDetail = false),
        )
        val voucherDraft = (MultiPlatformPaymentParser.parse(voucherSnap, allowHistoryDetail = true)
            as WeChatParseOutcome.Accepted).draft
        assertEquals(2990L, voucherDraft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, voucherDraft.amountStatus)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, voucherDraft.pageType)
        assertEquals("支付凭据", voucherDraft.sceneTag)
        assertEquals("示例日用百货", voucherDraft.merchant)
        assertTrue(voucherDraft.merchantFromNoteFallback)
        assertEquals("工商银行(****)", voucherDraft.paymentChannelHint)
        assertEquals("1234", voucherDraft.ephemeralCardTail4)
        assertEquals("2026112800009988776655", voucherDraft.tradeId)
        assertTrue(voucherDraft.timeEvidenced)
        assertFalse(voucherDraft.evidenceLines.joinToString("\n").contains("1234"))

        // 2. PDD 支付凭证 with positive 交易金额, 交易对方, 多多钱包余额, 支付流水号 (no explicit status line)
        val voucherAltDraft = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.xunmeng.pinduoduo.activity.NewPageActivity",
                lines = listOf(
                    "支付凭证",
                    "交易金额",
                    "¥45.80",
                    "交易对方：示例零食旗舰店",
                    "付款方式：多多钱包余额",
                    "支付流水号：PDD20261128000099",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(4580L, voucherAltDraft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, voucherAltDraft.amountStatus)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, voucherAltDraft.pageType)
        assertEquals("支付凭据", voucherAltDraft.sceneTag)
        assertEquals("示例零食旗舰店", voucherAltDraft.merchant)
        assertEquals("多多钱包余额", voucherAltDraft.paymentChannelHint)
        assertEquals("PDD20261128000099", voucherAltDraft.tradeId)

        // 3. Nested 多多支付(工行****1234) card masking preserves phone number 138****5678
        assertEquals("138****5678", WeChatPaymentParser.normalizeLine("138****5678"))
        val wrappedCardDraft = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.xunmeng.pinduoduo.activity.NewPageActivity",
                lines = listOf(
                    "支付凭据",
                    "-68.00",
                    "交易对方：示例家居店",
                    "付款方式：多多支付(工行****1234)",
                    "交易时间：2026-11-28 20:00:00",
                    "交易单号：2026112800009876543210",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals("多多支付(工行****)", wrappedCardDraft.paymentChannelHint)
        assertEquals("1234", wrappedCardDraft.ephemeralCardTail4)
        assertFalse(wrappedCardDraft.evidenceLines.joinToString("\n").contains("1234"))

        // 4. PDD immediate post-payment pages (拼单成功 / 支付成功 / live OrderDetail) are ignored; only 支付凭据/支付凭证/账单详情 is parsed
        assertEquals(
            WeChatParseOutcome.Ignored("pinduoduo_voucher_only"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.xunmeng.pinduoduo.activity.NewPageActivity",
                    lines = listOf(
                        "拼单成功",
                        "示例水果店",
                        "实付 ¥19.90",
                        "邀请好友拼单",
                        "猜你喜欢",
                        "推荐芒果 ¥29.90",
                        "推荐苹果 ¥15.90",
                    ),
                ),
            ),
        )

        // 5. PDD immediate completion 拼单成功 without visible amount + checkout hint is also ignored
        assertEquals(
            WeChatParseOutcome.Ignored("pinduoduo_voucher_only"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.xunmeng.pinduoduo.activity.NewPageActivity",
                    lines = listOf(
                        "拼单成功",
                        "示例水果店",
                        "查看订单详情",
                    ),
                    checkoutAmountHintMinor = 1990L,
                ),
            ),
        )

        // 5b. PDD immediate 支付成功 and live OrderDetail landing with checkout hint are ignored
        assertEquals(
            WeChatParseOutcome.Ignored("pinduoduo_voucher_only"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.xunmeng.pinduoduo.activity.NewPageActivity",
                    lines = listOf("支付成功", "示例水果店", "实付 ¥19.90"),
                ),
            ),
        )
        assertEquals(
            WeChatParseOutcome.Ignored("order_detail_not_bill"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.xunmeng.pinduoduo.activity.NewPageActivity",
                    lines = listOf("订单详情", "待发货", "示例店铺", "实付 ¥29.90"),
                    checkoutAmountHintMinor = 2990L,
                ),
            ),
        )

        // 6. PDD rejections: product page, wallet transaction list, notice feed, order detail, refund, withdraw
        val pddAbort = AutomationWindowPolicy.earlyAbortMarkersFor(AutomationPlatform.PINDUODUO)
        val productLines = listOf("发起拼单", "单独购买", "示例商品", "¥19.90")
        assertTrue(productLines.any { it in pddAbort })
        assertTrue(
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(packageName = AutomationPlatform.PINDUODUO.primaryPackage, capturedAtEpochMs = captureAt, lines = productLines),
            ) is WeChatParseOutcome.Ignored,
        )

        val walletListLines = listOf("交易记录", "收支统计", "-19.90", "-29.90")
        assertTrue(walletListLines.any { it in pddAbort })
        assertEquals(
            WeChatParseOutcome.Ignored("non_payment_or_list"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(packageName = AutomationPlatform.PINDUODUO.primaryPackage, capturedAtEpochMs = captureAt, lines = walletListLines),
            ),
        )

        assertEquals(
            WeChatParseOutcome.Ignored("non_payment_or_list"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    lines = listOf("付款通知", "查看凭据", "查看凭据", "¥19.90"),
                ),
            ),
        )

        assertEquals(
            WeChatParseOutcome.Ignored("order_detail_not_bill"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    lines = listOf(
                        "订单详情",
                        "待发货",
                        "示例店铺",
                        "实付 ¥29.90",
                        "订单编号：261128-123456789012345",
                    ),
                ),
            ),
        )

        val refundedVoucherSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.PINDUODUO.primaryPackage,
            capturedAtEpochMs = captureAt,
            lines = listOf("支付凭据", "已退款", "-29.90"),
        )
        assertEquals(
            WeChatParseOutcome.Ignored("history_detail_disabled"),
            MultiPlatformPaymentParser.parse(refundedVoucherSnap, allowHistoryDetail = false),
        )
        val refundedVoucherExpense = (MultiPlatformPaymentParser.parse(refundedVoucherSnap, allowHistoryDetail = true)
            as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, refundedVoucherExpense.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, refundedVoucherExpense.pageType)
        assertEquals(2990L, refundedVoucherExpense.amountMinor)
        assertEquals("支付凭据", refundedVoucherExpense.sceneTag)

        assertEquals(
            WeChatParseOutcome.Ignored("refund_not_expense"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    lines = listOf("退款详情", "退款中", "退款金额 ¥29.90"),
                ),
            ),
        )

        assertEquals(
            WeChatParseOutcome.Ignored("internal_account_transfer"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    lines = listOf("支付凭据", "提现到银行卡", "-100.00"),
                ),
            ),
        )
    }

    @Test
    fun parsesSettledRefundsAndFiltersPreRefundPagesCleanly() {
        // 1. Meituan settled single refund detail (truncates 优惠推荐/常见问题, prefers 退款完成 06:13:30 over 06:13:28)
        val meituanRefundSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.MEITUAN.primaryPackage,
            capturedAtEpochMs = captureAt,
            rootClassName = "com.sankuai.eh.framework.EHContainerActivity",
            lines = listOf(
                "返回",
                "账单详情",
                "退款-示例咖啡",
                "+8.99",
                "退款成功",
                "关联记录",
                "查看原账单",
                "退款至",
                "中国工商银行储蓄卡()",
                "退款进度",
                "退款完成",
                "2026-11-29 06:13:30",
                "8.99元已退款至您的中国工商银行储蓄卡()，实际到账时间以银行通知为准",
                "kB+AeJFUCMoAAAAASUVORK5CYII=",
                "退款处理中",
                "2026-11-29 06:13:28",
                "正在处理您的退款，一般1-3个工作日内可完成",
                "退款已受理",
                "2026-11-29 06:13:28",
                "您的退款申请已被成功受理",
                "申请金额",
                "8.99",
                "受理时间",
                "2026-11-29 06:13:28",
                "优惠推荐",
                "提升实名等级，保障财产安全",
                "订单详情",
                "查看原订单",
                "常见问题",
            ),
        )
        assertEquals(
            WeChatParseOutcome.Ignored("history_detail_disabled"),
            MultiPlatformPaymentParser.parse(meituanRefundSnap, allowHistoryDetail = false),
        )
        val meituanRefund = (MultiPlatformPaymentParser.parse(meituanRefundSnap, allowHistoryDetail = true)
            as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.TX_TYPE_REFUND, meituanRefund.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, meituanRefund.pageType)
        assertEquals(899L, meituanRefund.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, meituanRefund.amountStatus)
        assertEquals("示例咖啡", meituanRefund.merchant)
        assertEquals("中国工商银行储蓄卡()", meituanRefund.paymentChannelHint)
        assertEquals("退款", meituanRefund.sceneTag)
        assertTrue(meituanRefund.timeEvidenced)
        val zone = java.time.ZoneId.systemDefault()
        val expectedMeituanTime = java.time.LocalDateTime.of(2026, 11, 29, 6, 13, 30)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
        assertEquals(expectedMeituanTime, meituanRefund.occurredAtEpochMs)

        // 2. Pinduoduo settled single refund detail (prefers 退款单号, masks ****1234, captures 退款商品 as note)
        val pddRefund = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.xunmeng.pinduoduo.activity.NewPageActivity",
                lines = listOf(
                    "返回",
                    "账单详情",
                    "全部账单",
                    "账单详情",
                    "示例宠物用品店",
                    "+62.00",
                    "当前状态",
                    "已退款",
                    "扣款账单",
                    "退款商品",
                    "示例宠物营养品",
                    "订单详情",
                    "退款时间",
                    "2026-11-28 14:00:38",
                    "退款至",
                    "工商银行储蓄卡(****1234)",
                    "退款单号",
                    "59261128142010004672791098999999",
                    "交易单号",
                    "19261126122000048607129353888888",
                    "常见问题",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.TX_TYPE_REFUND, pddRefund.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, pddRefund.pageType)
        assertEquals(6200L, pddRefund.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, pddRefund.amountStatus)
        assertEquals("示例宠物用品店", pddRefund.merchant)
        assertEquals("示例宠物营养品", pddRefund.note)
        assertEquals("工商银行储蓄卡(****)", pddRefund.paymentChannelHint)
        assertEquals("1234", pddRefund.ephemeralCardTail4)
        assertEquals("59261128142010004672791098999999", pddRefund.tradeId)
        assertEquals("退款", pddRefund.sceneTag)
        assertFalse(pddRefund.evidenceLines.joinToString("\n").contains("1234"))

        // 3. Pending refund & unsigned after-sale remain ignored, while original refunded expense bills parse as EXPENSE
        assertEquals(
            WeChatParseOutcome.Ignored("refund_not_expense"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    lines = listOf("账单详情", "示例店铺", "+62.00", "退款处理中", "预计24小时内到账"),
                ),
            ),
        )

        val meituanOriginalExpenseSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.MEITUAN.primaryPackage,
            capturedAtEpochMs = captureAt,
            rootClassName = "com.sankuai.eh.framework.EHContainerActivity",
            lines = listOf(
                "返回",
                "账单详情",
                "全部账单",
                "示例咖啡",
                "-8.99",
                "已全额退款",
                "关联记录",
                "详情",
                "支付方式",
                "中国工商银行储蓄卡()",
                "下单时间",
                "2026-11-13 10:52:38",
                "下单平台",
                "美团App",
                "消费场景",
                "美食",
                "交易单号",
                "26111311200701670000597389739999",
                "复制",
                "更多",
                "订单详情",
                "查看原订单",
                "示例咖啡-美式饮品",
                "常见问题",
                "对该账单发起投诉",
            ),
        )
        assertEquals(
            WeChatParseOutcome.Ignored("history_detail_disabled"),
            MultiPlatformPaymentParser.parse(meituanOriginalExpenseSnap, allowHistoryDetail = false),
        )
        val meituanOriginalExpense = (MultiPlatformPaymentParser.parse(meituanOriginalExpenseSnap, allowHistoryDetail = true)
            as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, meituanOriginalExpense.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, meituanOriginalExpense.pageType)
        assertEquals(899L, meituanOriginalExpense.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, meituanOriginalExpense.amountStatus)
        assertEquals("示例咖啡", meituanOriginalExpense.merchant)
        assertEquals("中国工商银行储蓄卡()", meituanOriginalExpense.paymentChannelHint)
        assertTrue(meituanOriginalExpense.timeEvidenced)
        assertEquals("26111311200701670000597389739999", meituanOriginalExpense.tradeId)

        val pddOriginalExpense = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.xunmeng.pinduoduo.activity.NewPageActivity",
                lines = listOf(
                    "返回",
                    "账单详情",
                    "全部账单",
                    "示例宠物用品店",
                    "-62.00",
                    "当前状态",
                    "已全额退款",
                    "关联记录",
                    "支付方式",
                    "工商银行储蓄卡(****1234)",
                    "支付时间",
                    "2026-11-26 12:20:00",
                    "交易单号",
                    "19261126122000048607129353888888",
                    "常见问题",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, pddOriginalExpense.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, pddOriginalExpense.pageType)
        assertEquals(6200L, pddOriginalExpense.amountMinor)
        assertEquals("示例宠物用品店", pddOriginalExpense.merchant)
        assertEquals("工商银行储蓄卡(****)", pddOriginalExpense.paymentChannelHint)
        assertEquals("1234", pddOriginalExpense.ephemeralCardTail4)
        assertEquals("19261126122000048607129353888888", pddOriginalExpense.tradeId)

        val pddUnsignedRefundedVoucher = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.xunmeng.pinduoduo.activity.NewPageActivity",
                lines = listOf(
                    "支付凭据",
                    "示例店铺",
                    "付款金额",
                    "¥29.90",
                    "当前状态",
                    "已退款",
                    "付款方式",
                    "工商银行储蓄卡(****1234)",
                    "支付时间",
                    "2026-11-26 12:00:00",
                    "交易单号",
                    "19261126122000048607129353777777",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, pddUnsignedRefundedVoucher.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, pddUnsignedRefundedVoucher.pageType)
        assertEquals(2990L, pddUnsignedRefundedVoucher.amountMinor)
        assertEquals("示例店铺", pddUnsignedRefundedVoucher.merchant)
        assertEquals("支付凭据", pddUnsignedRefundedVoucher.sceneTag)
        assertEquals("1234", pddUnsignedRefundedVoucher.ephemeralCardTail4)
        assertEquals("19261126122000048607129353777777", pddUnsignedRefundedVoucher.tradeId)

        // 4. Pre-refund non-payment pages are stopped early or filtered out cleanly
        val meituanAbort = AutomationWindowPolicy.earlyAbortMarkersFor(AutomationPlatform.MEITUAN)
        val meituanWalletHomeLines = listOf(
            "余额", "43.68", "团小钱", "美团月付·我的额度", "可取现金", "随借随还",
            "本月已支出37笔", "【退款】示例咖啡", "+8.99", "大约可借（元）", "钱包笔笔返",
        )
        assertTrue(meituanWalletHomeLines.any { it in meituanAbort })
        assertTrue(AutomationWindowPolicy.looksLikeNonPaymentScreen(AutomationPlatform.MEITUAN, meituanWalletHomeLines))
        assertEquals(
            WeChatParseOutcome.Ignored("non_payment_or_list"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.sankuai.eh.framework.EHContainerActivity",
                    lines = meituanWalletHomeLines,
                ),
            ),
        )

        val meituanMemberCenterLines = listOf(
            "白金会员", "成长值", "会员中心", "白金神券包", "每日领券", "收藏", "浏览记录",
        )
        assertTrue(meituanMemberCenterLines.any { it in meituanAbort })
        assertTrue(AutomationWindowPolicy.looksLikeNonPaymentScreen(AutomationPlatform.MEITUAN, meituanMemberCenterLines))

        val pddAbort = AutomationWindowPolicy.earlyAbortMarkersFor(AutomationPlatform.PINDUODUO)
        val pddPayFeedMixed = listOf(
            "多多支付", "多多支付凭证", "付款金额", "¥11.69", "查看详情",
            "退款发起通知", "退款金额", "¥62.00", "查看详情",
            "我的账单", "账户安全", "更多问题",
        )
        assertTrue(pddPayFeedMixed.any { it in pddAbort })
        assertTrue(AutomationWindowPolicy.looksLikeNonPaymentScreen(AutomationPlatform.PINDUODUO, pddPayFeedMixed))
        assertEquals(
            WeChatParseOutcome.Ignored("non_payment_or_list"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.xunmeng.pinduoduo.activity.NewPageActivity",
                    lines = pddPayFeedMixed,
                ),
            ),
        )

        val pddPayFeedVouchersOnly = listOf(
            "多多支付", "多多支付凭证", "付款金额", "¥11.69", "支付成功", "查看详情",
            "多多支付凭证", "付款金额", "¥29.90", "支付成功", "查看详情",
            "我的账单", "账户安全", "更多问题",
        )
        assertTrue(pddPayFeedVouchersOnly.any { it in pddAbort })
        assertTrue(AutomationWindowPolicy.looksLikeNonPaymentScreen(AutomationPlatform.PINDUODUO, pddPayFeedVouchersOnly))
        assertEquals(
            WeChatParseOutcome.Ignored("non_payment_or_list"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.PINDUODUO.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.xunmeng.pinduoduo.activity.NewPageActivity",
                    lines = pddPayFeedVouchersOnly,
                ),
            ),
        )
    }

    @Test
    fun crossPlatformLinkEvidenceRequiresSharedMerchantPlatformClueOrTradeId() {
        fun draft(
            merchant: String?,
            tradeId: String? = null,
            evidence: List<String> = emptyList(),
        ) = WeChatParsedDraft(
            amountMinor = 2580L,
            amountStatus = AmountExtractionStatus.EXACT,
            merchant = merchant,
            occurredAtEpochMs = captureAt,
            timeEvidenced = true,
            tradeId = tradeId,
            rawSummary = merchant.orEmpty(),
            evidenceLines = evidence,
        )

        fun payload(
            merchant: String?,
            tradeId: String? = null,
            evidence: List<String> = emptyList(),
        ) = AutomationDraftPayload.fromParsed(
            operationKey = "auto-test-1",
            parsed = draft(merchant, tradeId, evidence),
            utcOffsetMin = 480,
        )

        assertTrue(
            RecognitionRepository.hasCrossPlatformLinkEvidence(
                existingPlatform = AutomationPlatform.WECHAT,
                existingPayload = payload("美团", evidence = listOf("支付成功", "美团", "¥25.80")),
                existingExtractedText = "支付成功\n美团\n¥25.80",
                incomingPlatform = AutomationPlatform.MEITUAN,
                incomingParsed = draft("霸王茶姬(万象城店)", tradeId = "MT001"),
            ),
        )
        assertTrue(
            RecognitionRepository.hasCrossPlatformLinkEvidence(
                existingPlatform = AutomationPlatform.WECHAT,
                existingPayload = payload("拼多多平台商户"),
                existingExtractedText = null,
                incomingPlatform = AutomationPlatform.PINDUODUO,
                incomingParsed = draft("示例旗舰店", tradeId = "PDD001"),
            ),
        )
        assertTrue(
            RecognitionRepository.hasCrossPlatformLinkEvidence(
                existingPlatform = AutomationPlatform.ALIPAY,
                existingPayload = payload("霸王茶姬"),
                existingExtractedText = null,
                incomingPlatform = AutomationPlatform.MEITUAN,
                incomingParsed = draft("霸王茶姬(万象城店)", tradeId = "MT002"),
            ),
        )
        assertTrue(
            RecognitionRepository.hasCrossPlatformLinkEvidence(
                existingPlatform = AutomationPlatform.WECHAT,
                existingPayload = payload("其他商户", tradeId = "SAME-TRADE-9"),
                existingExtractedText = null,
                incomingPlatform = AutomationPlatform.TAOBAO,
                incomingParsed = draft("不同店名", tradeId = "SAME-TRADE-9"),
            ),
        )

        assertFalse(
            RecognitionRepository.hasCrossPlatformLinkEvidence(
                existingPlatform = AutomationPlatform.WECHAT,
                existingPayload = payload("星巴克", evidence = listOf("支付成功", "星巴克", "¥25.80")),
                existingExtractedText = "支付成功\n星巴克\n¥25.80",
                incomingPlatform = AutomationPlatform.MEITUAN,
                incomingParsed = draft("霸王茶姬(万象城店)", tradeId = "MT003"),
            ),
        )
        assertFalse(
            RecognitionRepository.hasCrossPlatformLinkEvidence(
                existingPlatform = AutomationPlatform.WECHAT,
                existingPayload = payload("瑞幸咖啡"),
                existingExtractedText = null,
                incomingPlatform = AutomationPlatform.MEITUAN,
                incomingParsed = draft(null, tradeId = "MT004"),
            ),
        )
        assertFalse(
            RecognitionRepository.hasCrossPlatformLinkEvidence(
                existingPlatform = AutomationPlatform.WECHAT,
                existingPayload = payload("微信支付"),
                existingExtractedText = null,
                incomingPlatform = AutomationPlatform.MEITUAN,
                incomingParsed = draft("麦当劳", tradeId = "MT005"),
            ),
        )
        assertFalse(
            RecognitionRepository.hasCrossPlatformLinkEvidence(
                existingPlatform = AutomationPlatform.WECHAT,
                existingPayload = payload("美团"),
                existingExtractedText = null,
                incomingPlatform = AutomationPlatform.ALIPAY,
                incomingParsed = draft("美团"),
            ),
        )
    }

    @Test
    fun ignoresMeituanBillListWithPaymentSuccessRow() {
        val outcome = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.sankuai.eh.framework.EHContainerActivity",
                lines = listOf("全部账单", "示例饮品店", "支付成功", "¥19.10"),
            ),
        )
        assertEquals(WeChatParseOutcome.Ignored("non_payment_or_list"), outcome)
    }

    @Test
    fun parsesMeituanHybridCashierImmediateSuccessWithLoanAndPromoBanners() {
        val snap1 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.MEITUAN.primaryPackage,
            capturedAtEpochMs = captureAt,
            rootClassName = "com.meituan.android.hybridcashier.HybridCashierActivity",
            lines = listOf(
                "支付成功",
                "¥19.10",
                "支付优惠",
                "-¥0.10",
                "➤",
                "支付方式",
                "中国工商银行储蓄卡()",
                "0123456789abcdef0123456789abcdef0001",
                "本单使用【借记卡】支付成功",
                "点击查看您的近期账单",
                "今日下单奖励",
                "返现立减：",
                "-¥",
                "21.88",
                "美团借钱首笔借款成功后下发",
                "领取",
                "支付奖",
                "限时奖励",
                "限时获得超低价购买特权",
                "12",
                ":",
                "55",
                ":",
                "41",
                "示例奶茶（大杯）",
                "示例饮品店",
                "¥16",
                "¥21",
                "马上抢",
                "AAAAAElFTkSuQmCC",
                "美食特惠",
                "完成",
            ),
        )
        val draft1 = (MultiPlatformPaymentParser.parse(snap1) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, draft1.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, draft1.pageType)
        assertEquals(1910L, draft1.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, draft1.amountStatus)
        assertEquals("中国工商银行储蓄卡()", draft1.paymentChannelHint)
        assertNull(draft1.merchant)
        val ev1 = draft1.evidenceLines.joinToString("\n")
        assertFalse(ev1.contains("0123456789abcdef"))
        assertFalse(ev1.contains("美团借钱"))
        assertFalse(ev1.contains("示例饮品店"))

        val snap2TickedCountdown = snap1.copy(
            capturedAtEpochMs = captureAt + 3_000L,
            lines = listOf(
                "支付成功",
                "¥19.10",
                "支付优惠",
                "-¥0.10",
                "➤",
                "支付方式",
                "中国工商银行储蓄卡()",
                "0123456789abcdef0123456789abcdef0001",
                "本单使用【借记卡】支付成功",
                "点击查看您的近期账单",
                "0123456789abcdef0123456789abcdef0001",
                "本单使用【借记卡】支付成功",
                "点击查看您的近期账单",
                "今日下单奖励",
                "返现立减：",
                "-¥",
                "21.88",
                "美团借钱首笔借款成功后下发",
                "12",
                ":",
                "55",
                ":",
                "39",
                "示例奶茶（大杯）",
                "示例饮品店",
                "¥16",
                "¥21",
                "完成",
            ),
        )
        val draft2 = (MultiPlatformPaymentParser.parse(snap2TickedCountdown) as WeChatParseOutcome.Accepted).draft
        assertEquals(1910L, draft2.amountMinor)
        assertEquals(draft1.evidenceLines, draft2.evidenceLines)

        // Even when a loan banner appears directly below without a "今日下单奖励" heading, immediate success still parses
        val footerWithoutHeading = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.meituan.android.hybridcashier.HybridCashierActivity",
                lines = listOf(
                    "支付成功",
                    "¥19.10",
                    "支付方式",
                    "中国工商银行储蓄卡()",
                    "美团借钱首笔借款成功后下发",
                ),
            ),
        ) as WeChatParseOutcome.Accepted
        assertEquals(1910L, footerWithoutHeading.draft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, footerWithoutHeading.draft.amountStatus)
        assertEquals("中国工商银行储蓄卡()", footerWithoutHeading.draft.paymentChannelHint)
        assertNull(footerWithoutHeading.draft.merchant)

        // Merchant or item names containing exact promo words (e.g. "老王美食特惠餐") are NOT prematurely truncated
        val merchantContainingPromoWord = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.sankuai.eh.framework.EHContainerActivity",
                lines = listOf(
                    "账单详情",
                    "老王美食特惠餐",
                    "-19.90",
                    "交易状态：支付成功",
                    "支付方式：中国工商银行储蓄卡()",
                    "交易单号：MT20261201120001",
                ),
            ),
        ) as WeChatParseOutcome.Accepted
        assertEquals(1990L, merchantContainingPromoWord.draft.amountMinor)
        assertEquals("老王美食特惠餐", merchantContainingPromoWord.draft.merchant)
        assertEquals("MT20261201120001", merchantContainingPromoWord.draft.tradeId)
    }

    @Test
    fun parsesAlipayNfcAndXRiverDiscountBillsWithoutMisreadingDiscountOrOrderCode() {
        // 1. Alipay XRiverActivity bill detail with "支出53.67元", duplicated "订单金额"/"碰一下立减", and POS code in 商品说明
        val xRiverBill = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "示例面馆（西区店）",
                    "支出53.67元",
                    "交易成功",
                    "订单金额",
                    "54.00",
                    "54.00",
                    "碰一下立减",
                    "-0.33",
                    "-0.33",
                    "支付时间",
                    "2026-12-02 17:49:25",
                    "2026-12-02 17:49:25",
                    "付款方式",
                    "工商银行储蓄卡()",
                    "商品说明",
                    "示例面馆(西区店)_10021000000000000000000000000001_C0000000000000000001",
                    "查看购物详情",
                    "支付奖励",
                    "立即领取8积分",
                    "收单机构",
                    "示例支付科技有限公司",
                    "清算机构",
                    "网联清算有限公司",
                    "账单管理",
                    "计入收支",
                    "开关",
                    "AA收款",
                    "账单详情",
                    "全部账单",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, xRiverBill.draft.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, xRiverBill.draft.pageType)
        assertEquals(5367L, xRiverBill.draft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, xRiverBill.draft.amountStatus)
        assertEquals("示例面馆（西区店）", xRiverBill.draft.merchant)
        assertEquals("工商银行储蓄卡()", xRiverBill.draft.paymentChannelHint)
        assertTrue(xRiverBill.draft.timeEvidenced)

        // 2. Alipay XRiverActivity income bill detail with "收入88.00元" and duplicated fee "-0.10"
        val xRiverIncome = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "示例商户",
                    "收入88.00元",
                    "交易成功",
                    "手续费",
                    "-0.10",
                    "-0.10",
                    "收款方式",
                    "余额宝",
                    "创建时间",
                    "2026-12-02 18:00:00",
                    "支付宝交易号",
                    "202612022200140000000001",
                    "账单详情",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted
        assertEquals(WeChatPaymentParser.TX_TYPE_INCOME, xRiverIncome.draft.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, xRiverIncome.draft.pageType)
        assertEquals(8800L, xRiverIncome.draft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, xRiverIncome.draft.amountStatus)
        assertEquals("示例商户", xRiverIncome.draft.merchant)
        assertEquals("余额宝", xRiverIncome.draft.paymentChannelHint)
        assertTrue(xRiverIncome.draft.timeEvidenced)

        // 3. Alipay NFC NResPageActivity immediate payment result
        val nfcImmediate = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.android.phone.businesscommon.ucdp.nfc.activity.NResPageActivity",
                lines = listOf(
                    "支付成功",
                    "示例面馆（西区店）",
                    "支出53.67元",
                    "订单金额",
                    "54.00",
                    "碰一下立减",
                    "-0.33",
                    "付款方式",
                    "工商银行储蓄卡(7619)",
                ),
            ),
        ) as WeChatParseOutcome.Accepted
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, nfcImmediate.draft.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, nfcImmediate.draft.pageType)
        assertEquals(5367L, nfcImmediate.draft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, nfcImmediate.draft.amountStatus)
        assertEquals("示例面馆（西区店）", nfcImmediate.draft.merchant)
        assertEquals("工商银行储蓄卡(****)", nfcImmediate.draft.paymentChannelHint)
        assertEquals("7619", nfcImmediate.draft.ephemeralCardTail4)
        assertFalse(nfcImmediate.draft.evidenceLines.joinToString("\n").contains("7619"))

        // 4. Multi-window RemittanceDetailUI keeps only the detail window and ignores background coupon WebView
        val remittanceWindow = listOf(
            "你已收款，资金已存入零钱¥26.00",
            "你已收款，资金已存入零钱",
            "¥26.00",
            "零钱余额",
            "转账时间",
            "2026年12月02日 17:56:03",
            "收款时间",
            "2026年12月02日 17:56:11",
            "账单详情",
        )
        val couponWindow = listOf(
            "下拉刷新",
            "提现券",
            "提现服务费折扣卡",
            "¥",
            "5",
            "满¥5.1可用",
            "满减券",
            "¥",
            "14.01",
        )
        val selectedLines = WeChatAccessibilityService.selectPaymentResultLines(
            segments = listOf(remittanceWindow, couponWindow),
        )
        assertEquals(remittanceWindow, selectedLines)
        val remittanceDraft = (WeChatPaymentParser.parse(
            WeChatCaptureSnapshot(
                capturedAtEpochMs = captureAt,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.RemittanceDetailUI",
                lines = selectedLines,
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.TX_TYPE_INCOME, remittanceDraft.transactionType)
        assertEquals(2600L, remittanceDraft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, remittanceDraft.amountStatus)
        assertEquals("微信转账收款", remittanceDraft.merchant)
        assertEquals("零钱", remittanceDraft.paymentChannelHint)
    }

    @Test
    fun extractsItemOrderNamesAndPopulatesDraftItemsForMemoryMatching() {
        val douyinOrderBill = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.DOUYIN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.ss.android.ugc.aweme.bullet.ui.BulletContainerActivity",
                lines = listOf(
                    "返回 按钮",
                    "删除",
                    "示例餐饮有限公司",
                    "-31.90",
                    "支付成功",
                    "获得600支付积分，去领取",
                    "支付时间2026-12-04 17:23:33",
                    "支付方式抖音支付(工行储蓄卡****1234)",
                    "商户单号1118628603618299999",
                    "交易单号2001022612040707093262409999",
                    "点击展开",
                    "商品订单",
                    "【爆款】示例汉堡套餐",
                    "申请电子交易凭证",
                    "联系商家",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(3190L, douyinOrderBill.amountMinor)
        assertEquals("示例餐饮有限公司", douyinOrderBill.merchant)
        assertEquals(listOf("【爆款】示例汉堡套餐"), douyinOrderBill.itemNames)

        val payload = AutomationDraftPayload.fromParsed(
            operationKey = "auto-douyin-test-1",
            parsed = douyinOrderBill,
            utcOffsetMin = 480,
            namespace = AutomationPlatform.DOUYIN.id,
        )
        assertEquals(listOf(dev.count.ledger.data.ExpenseItem(name = "【爆款】示例汉堡套餐")), payload.items)

        // When duplicate observation adds 商品订单 later, items are populated without overwriting user edits
        val withoutItem = douyinOrderBill.copy(itemNames = emptyList())
        val initialPayload = AutomationDraftPayload.fromParsed(
            operationKey = "auto-douyin-test-2",
            parsed = withoutItem,
            utcOffsetMin = 480,
            namespace = AutomationPlatform.DOUYIN.id,
        )
        val mergedPayload = initialPayload.mergeDuplicateObservation(
            parsed = douyinOrderBill,
            existingNamespace = AutomationPlatform.DOUYIN.id,
            incomingNamespace = AutomationPlatform.DOUYIN.id,
        )
        assertEquals(listOf(dev.count.ledger.data.ExpenseItem(name = "【爆款】示例汉堡套餐")), mergedPayload.items)
    }

    @Test
    fun extractsSummaryOrAggregatedDiscountsAcrossCommerceAndAlipayWithoutDoubleCounting() {
        // 1. Summary discount line wins over detail lines
        val meituanSummary = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt,
                lines = listOf(
                    "支付成功",
                    "霸王茶姬",
                    "店铺优惠 -¥5.00",
                    "平台红包 -¥3.00",
                    "共优惠 ¥8.00",
                    "实付 ¥22.00",
                    "免配送费 ¥4.00",
                    "券后 ¥22.00",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(2200L, meituanSummary.amountMinor)
        assertEquals(800L, meituanSummary.discountMinor)

        // 2. Without summary line, distinct detail discount lines sum while recommendation promos are stripped
        val taobaoDetailSum = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.TAOBAO.primaryPackage,
                capturedAtEpochMs = captureAt,
                lines = listOf(
                    "买家已付款",
                    "品牌旗舰店",
                    "实付款 ¥100.00",
                    "店铺优惠 -¥12.00",
                    "消费券 -¥8.00",
                    "猜你喜欢",
                    "领神券立减 ¥50.00",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(10000L, taobaoDetailSum.amountMinor)
        assertEquals(2000L, taobaoDetailSum.discountMinor)

        // 3. Alipay expense discount extraction
        val alipayDiscount = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                lines = listOf(
                    "支付成功",
                    "便利蜂",
                    "¥14.00",
                    "随机立减 ¥1.50",
                    "支付宝红包 ¥0.50",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(1400L, alipayDiscount.amountMinor)
        assertEquals(200L, alipayDiscount.discountMinor)
    }

    @Test
    fun ignoresAlipayMerchantSummaryScreenWithTodayReceipts() {
        val summaryLines = listOf(
            "填写信息开名片",
            "今日收款",
            "45.00",
            "元",
            "共1笔",
            "收款记录",
            "经营分析",
            "多门店管理",
        )
        assertTrue(AutomationWindowPolicy.looksLikeNonPaymentScreen(AutomationPlatform.ALIPAY, summaryLines))
        assertEquals(
            WeChatParseOutcome.Ignored("non_payment_or_list"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.ALIPAY.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                    lines = summaryLines,
                ),
                allowHistoryDetail = true,
            ),
        )
    }

    @Test
    fun parsesAlipayNfcDiscountedResultWithBackHomeButtonAndOriginalAmount() {
        val draft = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.android.phone.businesscommon.ucdp.nfc.activity.NResPageActivity",
                lines = listOf(
                    "支付成功",
                    "回首页",
                    "¥",
                    "57.70",
                    "示例品牌管理有限公司",
                    "¥59.00",
                    "碰一下立减",
                    "-¥1.30",
                    "付款方式",
                    "工商银行储蓄卡(****1234)",
                    "完成",
                ),
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(5770L, draft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, draft.amountStatus)
        assertEquals(130L, draft.discountMinor)
        assertEquals("示例品牌管理有限公司", draft.merchant)
        assertEquals("工商银行储蓄卡(****)", draft.paymentChannelHint)
        assertEquals("1234", draft.ephemeralCardTail4)
        assertEquals(WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, draft.pageType)
    }

    @Test
    fun parsesAlipayXiaohebaoAutoSaveAndWithdrawAsTransferDrafts() {
        val depositLines = listOf(
            "支付宝小荷包(示例小荷包)",
            "支出1元",
            "自动扣款成功",
            "创建时间",
            "2026-12-07 10:13:02",
            "付款方式",
            "工商银行储蓄卡(****1234)",
            "理由",
            "攒一笔",
            "对方账户",
            "支付宝小荷包(示例小荷包)",
            "服务详情",
            "支付宝小荷包-自动攒",
            "小荷包名称:示例小荷包",
            "账单分类",
            "账户存取",
            "账单详情",
        )
        val deposit = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = depositLines,
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(AutomationDraftPayload.TX_TYPE_TRANSFER, deposit.transactionType)
        assertEquals(100L, deposit.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, deposit.amountStatus)
        assertEquals("工商银行储蓄卡(****)", deposit.paymentChannelHint)
        assertEquals("1234", deposit.ephemeralCardTail4)
        assertEquals("支付宝小荷包(示例小荷包)", deposit.transferToAccountHint)
        assertEquals("小荷包", deposit.sceneTag)
        assertEquals("攒一笔", deposit.note)
        assertTrue(deposit.confirmedInternalTransfer)

        val withdrawLines = listOf(
            "支付宝小荷包(示例小荷包)",
            "+50.00",
            "交易成功",
            "收款方式",
            "支付宝余额",
            "小荷包转出",
            "小荷包名称:示例小荷包",
            "账单详情",
        )
        val withdraw = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = withdrawLines,
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(AutomationDraftPayload.TX_TYPE_TRANSFER, withdraw.transactionType)
        assertEquals(5000L, withdraw.amountMinor)
        assertEquals("支付宝小荷包(示例小荷包)", withdraw.paymentChannelHint)
        assertEquals("支付宝余额", withdraw.transferToAccountHint)
        assertTrue(withdraw.confirmedInternalTransfer)

        listOf(depositLines, withdrawLines).forEach { lines ->
            val withFee = MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.ALIPAY.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                    lines = lines + listOf("手续费", "0.10元"),
                ),
            ) as WeChatParseOutcome.Accepted
            assertFalse(withFee.draft.confirmedInternalTransfer)
        }
    }

    @Test
    fun alipayOwnCardTransferKeepsSameBankCardTailsSeparate() {
        val snapshot = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.ALIPAY.primaryPackage,
            capturedAtEpochMs = captureAt,
            rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
            lines = listOf(
                "账单详情", "转账到本人银行卡", "转账成功", "转账金额：100.00",
                "付款方式", "工商银行储蓄卡(1234)", "收款银行卡：工商银行储蓄卡(5678)",
            ),
        )
        val draft = (MultiPlatformPaymentParser.parse(snapshot) as WeChatParseOutcome.Accepted).draft
        assertEquals(AutomationDraftPayload.TX_TYPE_TRANSFER, draft.transactionType)
        assertEquals(10000L, draft.amountMinor)
        assertEquals("工商银行储蓄卡(****)", draft.paymentChannelHint)
        assertEquals("工商银行储蓄卡(****)", draft.transferToAccountHint)
        assertEquals("1234", draft.ephemeralCardTail4)
        assertEquals("5678", draft.ephemeralTransferToCardTail4)
        assertTrue(draft.confirmedInternalTransfer)

        val fee = (MultiPlatformPaymentParser.parse(snapshot.copy(lines = snapshot.lines + "手续费：0.50"))
            as WeChatParseOutcome.Accepted).draft
        assertFalse(fee.confirmedInternalTransfer)
        listOf("转账失败", "银行处理中", "申请已提交").forEach { status ->
            assertTrue(MultiPlatformPaymentParser.parse(snapshot.copy(lines = snapshot.lines + status)) is WeChatParseOutcome.Ignored)
        }
        val missingDestination = snapshot.copy(lines = snapshot.lines.dropLast(1))
        assertTrue(MultiPlatformPaymentParser.parse(missingDestination) is WeChatParseOutcome.Ignored)

        val external = snapshot.copy(lines = listOf(
            "账单详情", "转账到银行卡", "转账成功", "-100.00",
            "付款方式", "工商银行储蓄卡(1234)", "收款银行卡：工商银行储蓄卡(5678)",
        ))
        val externalDraft = (MultiPlatformPaymentParser.parse(external) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, externalDraft.transactionType)
        assertFalse(externalDraft.confirmedInternalTransfer)
    }

    @Test
    fun wechatWithdrawalReadsSignedHeaderAndAnchoredArrival() {
        val snapshot = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = captureAt,
            rootClassName = "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
            lines = listOf(
                "提现到银行卡", "-230.00", "当前状态：已到账", "到账银行卡：邮储银行(1234)", "服务费", "0元",
            ),
        )
        val draft = (WeChatPaymentParser.parse(snapshot) as WeChatParseOutcome.Accepted).draft
        assertEquals(AutomationDraftPayload.TX_TYPE_TRANSFER, draft.transactionType)
        assertEquals(23000L, draft.amountMinor)
        assertEquals("零钱", draft.paymentChannelHint)
        assertEquals("邮储银行(****)", draft.transferToAccountHint)
        assertEquals("1234", draft.ephemeralTransferToCardTail4)
        assertTrue(draft.confirmedInternalTransfer)

        val titleOnly = (WeChatPaymentParser.parse(snapshot.copy(
            lines = listOf("提现到银行卡", "-230.00", "提现成功"),
        )) as WeChatParseOutcome.Accepted).draft
        assertNull(titleOnly.transferToAccountHint)
        assertFalse(titleOnly.confirmedInternalTransfer)

        val destinationField = (WeChatPaymentParser.parse(snapshot.copy(
            lines = listOf("零钱提现", "-230.00", "提现成功", "提现到银行卡", "邮储银行(1234)"),
        )) as WeChatParseOutcome.Accepted).draft
        assertEquals("邮储银行(****)", destinationField.transferToAccountHint)
        assertEquals("1234", destinationField.ephemeralTransferToCardTail4)
        assertTrue(destinationField.confirmedInternalTransfer)

        val fee = (WeChatPaymentParser.parse(snapshot.copy(lines = snapshot.lines.dropLast(1) + "0.10元"))
            as WeChatParseOutcome.Accepted).draft
        assertFalse(fee.confirmedInternalTransfer)
        val submitted = (WeChatPaymentParser.parse(snapshot.copy(lines = snapshot.lines.map {
            if (it == "当前状态：已到账") "提现申请已提交" else it
        })) as WeChatParseOutcome.Accepted).draft
        assertFalse(submitted.confirmedInternalTransfer)
    }

    @Test
    fun parsesDouyinSettledRefundDetailWithUnsignedAmountAndMethod() {
        val settledLines = listOf(
            "退款-生活服务-示例团购套餐1份",
            "14.90",
            "退款成功",
            "关联记录查看原账单",
            "退款时间2026-12-08 01:48:08",
            "退款方式抖音支付(工行储蓄卡****1234)",
            "处理进度",
            "抖音支付退款处理中",
            "2026-12-08 01:48:08",
            "等待工行入账",
            "2026-12-08 01:48:08",
            "退款成功",
            "2026-12-08 01:48:09",
            "退款已入账至您的工行账户，实际到账时间以工行通知为准。",
            "如有疑问，请联系客服热线95588",
            "工行退款单号为 99012ABC00001234",
            "商户单号770000000000000000000000001",
            "交易单号DTR202612080148020000000000001",
        )
        val parsed = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.DOUYIN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.ss.android.ugc.aweme.bullet.ui.BulletContainerActivity",
                lines = settledLines,
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.TX_TYPE_REFUND, parsed.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, parsed.pageType)
        assertEquals(1490L, parsed.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, parsed.amountStatus)
        assertEquals("生活服务-示例团购套餐1份", parsed.merchant)
        assertEquals("抖音支付(工行储蓄卡****)", parsed.paymentChannelHint)
        assertEquals("1234", parsed.ephemeralCardTail4)
        assertEquals("DTR202612080148020000000000001", parsed.tradeId)

        val pendingLines = listOf(
            "退款-生活服务-示例团购套餐1份",
            "14.90",
            "退款处理中",
            "关联记录查看原账单",
            "退款时间2026-12-08 01:48:08",
            "退款方式抖音支付(工行储蓄卡****1234)",
            "处理进度",
            "抖音支付退款处理中",
            "2026-12-08 01:48:08",
            "等待工行入账",
            "交易单号DTR202612080148020000000000002",
        )
        val pendingOutcome = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.DOUYIN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.ss.android.ugc.aweme.bullet.ui.BulletContainerActivity",
                lines = pendingLines,
            ),
            allowHistoryDetail = true,
        )
        assertEquals(WeChatParseOutcome.Ignored("refund_not_expense"), pendingOutcome)
    }

    @Test
    fun refinesOriginalAmountWhenDiscountArrivesWithinSettleWindow() {
        val originalFrame = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.android.phone.businesscommon.ucdp.nfc.activity.NResPageActivity",
                lines = listOf(
                    "支付成功",
                    "¥",
                    "59.00",
                    "示例便利店",
                    "付款方式",
                    "招商银行储蓄卡(1234)",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(5900L, originalFrame.amountMinor)
        assertEquals(0L, originalFrame.discountMinor)

        val discountedFrame = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt + 1000L,
                rootClassName = "com.alipay.android.phone.businesscommon.ucdp.nfc.activity.NResPageActivity",
                lines = listOf(
                    "支付成功",
                    "¥",
                    "57.70",
                    "示例便利店",
                    "¥59.00",
                    "碰一下立减",
                    "-¥1.30",
                    "付款方式",
                    "招商银行储蓄卡(1234)",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(5770L, discountedFrame.amountMinor)
        assertEquals(130L, discountedFrame.discountMinor)

        val initialPayload = AutomationDraftPayload.fromParsed(
            operationKey = "auto-alipay-nres-1",
            parsed = originalFrame,
            utcOffsetMin = 480,
            namespace = AutomationPlatform.ALIPAY.id,
        )
        val refined = initialPayload.mergeDuplicateObservation(
            parsed = discountedFrame,
            existingNamespace = AutomationPlatform.ALIPAY.id,
            incomingNamespace = AutomationPlatform.ALIPAY.id,
            allowDiscountAmountRefinement = true,
        )
        assertEquals(5770L, refined.amountMinor)
        assertEquals(5770L, refined.observedAmountMinor)
        assertEquals(130L, refined.discountMinor)
        assertEquals(AmountExtractionStatus.EXACT, refined.amountStatus)
    }

    @Test
    fun parsesJdImmediatePaymentSuccessAndBillDetailAndWindowPolicy() {
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jd.lib.cashier.CashierPaySuccessActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jd.lib.bill.BillDetailActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ARM_CHECKOUT_ONLY,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jd.lib.settlement.OrderConfirmActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jingdong.app.mall.WebActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jingdong.common.web.WebActivity"),
        )
        assertTrue(
            AutomationWindowPolicy.allowsScrollTrigger(AutomationPlatform.JD, "com.jingdong.app.mall.WebActivity"),
        )
        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jingdong.app.mall.MainFrameActivity"),
        )

        val immediate = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.JD.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.jd.lib.cashier.CashierPaySuccessActivity",
                lines = listOf(
                    "支付成功",
                    "回首页",
                    "京东支付¥11.72",
                    "开通小金库，送您 ¥5.73现金余额 >",
                    "查看订单",
                    "¥500补贴金",
                    "全新活动Banner",
                    "官方补贴¥18.88",
                    "¥9.90 已售200万+",
                    "¥7.80 已补贴¥2.10",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, immediate.pageType)
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, immediate.transactionType)
        assertEquals(1172L, immediate.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, immediate.amountStatus)
        assertEquals(0L, immediate.discountMinor)

        val billDetail = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.JD.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.jd.lib.bill.BillDetailActivity",
                lines = listOf(
                    "账单详情",
                    "京东平台商户",
                    "-11.72",
                    "交易成功",
                    "支付方式",
                    "工商银行储蓄卡 (6384) >",
                    "创建时间",
                    "2026-12-09 10:35:36",
                    "总订单编号",
                    "3707408000000001",
                    "商户单号",
                    "1314222612091035360000000001",
                    "服务详情",
                    "共9笔订单",
                    "示例商品礼盒",
                    "订单编号：3707408000000002",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, billDetail.pageType)
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, billDetail.transactionType)
        assertEquals(1172L, billDetail.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, billDetail.amountStatus)
        assertEquals("京东平台商户", billDetail.merchant)
        assertEquals("工商银行储蓄卡(****)", billDetail.paymentChannelHint)
        assertEquals("6384", billDetail.ephemeralCardTail4)
        assertEquals("1314222612091035360000000001", billDetail.tradeId)
        assertEquals(listOf("示例商品礼盒"), billDetail.itemNames)
        assertTrue("3707408000000001" in billDetail.merchantOrderNos)
        assertTrue(billDetail.timeEvidenced)
    }

    @Test
    fun successfulWithdrawalKeepsWithdrawalTimeWithAnEmptyArrivalField() {
        val zone = ZoneId.systemDefault()
        val withdrawnAt = LocalDateTime.of(2026, 12, 8, 13, 0).atZone(zone).toInstant().toEpochMilli()
        val openedAt = LocalDateTime.of(2026, 12, 9, 13, 0).atZone(zone).toInstant().toEpochMilli()
        val snapshot = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = openedAt,
            rootClassName = "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
            lines = listOf(
                "零钱提现", "230.00", "提现成功", "提现时间", "2026-12-08 13:00:00",
                "提现银行", "邮储银行(1234)", "提现单号", "207261208000000000000000000001",
            ),
        )
        for (arrivalField in listOf(emptyList(), listOf("到账时间", "--"))) {
            val outcome = WeChatPaymentParser.parse(
                snapshot.copy(lines = snapshot.lines + arrivalField),
                allowHistoryDetail = true,
            ) as WeChatParseOutcome.Accepted
            assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, outcome.draft.pageType)
            assertEquals(withdrawnAt, outcome.draft.occurredAtEpochMs)
            assertEquals("提现时间", outcome.draft.matchedTimeLabel)
            assertTrue(outcome.draft.timeEvidenced)
        }
    }

    @Test
    fun withdrawalArrivalFieldStopsAtTheNextLabel() {
        val snapshot = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = captureAt,
            rootClassName = "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
            lines = listOf("零钱提现", "230.00", "银行处理中", "提现银行", "邮储银行(1234)"),
        )
        for (arrivalLabel in listOf("到账时间", "到账时间：")) {
            for (nextField in listOf(listOf("申请时间：2025-01-01 12:34:56"), listOf("申请时间", "2025-01-01 12:34:56"))) {
                val outcome = WeChatPaymentParser.parse(
                    snapshot.copy(lines = snapshot.lines + arrivalLabel + nextField),
                    allowHistoryDetail = true,
                )
                assertEquals(WeChatParseOutcome.Ignored("pending_or_checkout"), outcome)
            }
        }
    }

    @Test
    fun acceptedWithdrawalPrefersValidApplicationOrAcceptanceTime() {
        val acceptedAt = LocalDateTime.of(2025, 1, 1, 12, 35, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val snapshot = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = captureAt,
            rootClassName = "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
            lines = listOf(
                "零钱提现", "230.00", "提现已受理", "银行处理中", "提现银行", "邮储银行(1234)",
                "到账时间：2099-01-01 12:34:56", "受理时间", "2025-01-01 12:35:00",
            ),
        )
        val cases = listOf(
            Triple("申请时间：2025-01-01 12:34:56", "申请时间", acceptedAt - 4_000L),
            Triple("申请时间：2099-01-01 12:34:56", "受理时间", acceptedAt),
        )
        for ((applicationField, expectedLabel, expectedAt) in cases) {
            val outcome = WeChatPaymentParser.parse(
                snapshot.copy(lines = snapshot.lines + applicationField),
                allowHistoryDetail = true,
            ) as WeChatParseOutcome.Accepted
            assertEquals(expectedAt, outcome.draft.occurredAtEpochMs)
            assertEquals(expectedLabel, outcome.draft.matchedTimeLabel)
            assertTrue(outcome.draft.timeEvidenced)
        }
    }

    @Test
    fun parsesWeChatWithdrawalHistoryDetailAndImmediateTransfer() {
        val appliedAt = LocalDateTime.of(2026, 12, 9, 11, 3, 27).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val detail = (WeChatPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = appliedAt + 2_000L,
                rootClassName = "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
                lines = listOf(
                    "零钱提现-到邮储银行(****),230.00元",
                    "零钱提现-到邮储银行(****)",
                    "230.00",
                    "当前状态",
                    "发起提现",
                    "2026年12月9日 11:03:27",
                    "银行处理中",
                    "银行告知已到账",
                    "2026年12月9日 11:03:28",
                    "提现金额",
                    "230元",
                    "服务费",
                    "0元",
                    "申请时间",
                    "2026年12月9日 11:03:27",
                    "到账时间",
                    "2026年12月9日 11:03:28",
                    "提现银行",
                    "邮储银行(****)",
                    "提现单号",
                    "207261209000000000000000000001",
                    "本服务由财付通提供",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(AutomationDraftPayload.TX_TYPE_TRANSFER, detail.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_HISTORY_DETAIL, detail.pageType)
        assertEquals(23000L, detail.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, detail.amountStatus)
        assertEquals("零钱", detail.paymentChannelHint)
        assertEquals("邮储银行(****)", detail.transferToAccountHint)
        assertEquals("207261209000000000000000000001", detail.tradeId)
        assertEquals(appliedAt, detail.occurredAtEpochMs)
        assertTrue(detail.timeEvidenced)

        val immediate = (WeChatPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.tencent.mm.framework.app.UIPageFragmentActivity",
                lines = listOf(
                    "零钱提现",
                    "提现申请已提交",
                    "230.00",
                    "提现银行",
                    "邮储银行(1234)",
                    "完成",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(AutomationDraftPayload.TX_TYPE_TRANSFER, immediate.transactionType)
        assertEquals(WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, immediate.pageType)
        assertEquals(23000L, immediate.amountMinor)
        assertEquals("零钱", immediate.paymentChannelHint)
        assertNull(immediate.ephemeralCardTail4)
        assertEquals("邮储银行(****)", immediate.transferToAccountHint)
        assertEquals("1234", immediate.ephemeralTransferToCardTail4)

        val immediateAccepted = (WeChatPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.tencent.mm.framework.app.UIPageFragmentActivity",
                lines = listOf(
                    "零钱提现",
                    "提现已受理",
                    "230.00",
                    "提现银行",
                    "邮储银行(1234)",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(AutomationDraftPayload.TX_TYPE_TRANSFER, immediateAccepted.transactionType)

        val futureArrival = "2099-01-01 12:34:56"
        listOf("--", "预计明日到账", "24小时内到账", "¥230.00", futureArrival).forEachIndexed { idx, fakeArrival ->
            val pendingHistory = WeChatPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.WECHAT.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
                    lines = listOf(
                        "零钱提现",
                        "230.00",
                        "当前状态",
                        "银行处理中",
                        "到账时间",
                        fakeArrival,
                        "提现银行",
                        "邮储银行(1234)",
                        "提现单号",
                        "20726120900000000000000000001$idx",
                    ),
                ),
                allowHistoryDetail = true,
            )
            assertEquals("Expected pending_or_checkout for $fakeArrival", WeChatParseOutcome.Ignored("pending_or_checkout"), pendingHistory)
        }

        val capturedAtText = Instant.ofEpochMilli(captureAt).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        val arrivedAtCapture = WeChatPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
                lines = listOf("零钱提现", "230.00", "银行处理中", "到账时间：$capturedAtText", "提现银行", "邮储银行(1234)"),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted
        assertEquals(AutomationDraftPayload.TX_TYPE_TRANSFER, arrivedAtCapture.draft.transactionType)
        assertEquals(captureAt, arrivedAtCapture.draft.occurredAtEpochMs)
        assertEquals("到账时间", arrivedAtCapture.draft.matchedTimeLabel)

        val acceptedHistoryWithFutureArrival = (WeChatPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
                lines = listOf(
                    "零钱提现",
                    "230.00",
                    "当前状态",
                    "提现已受理",
                    "银行处理中",
                    "到账时间",
                    futureArrival,
                    "提现银行",
                    "邮储银行(1234)",
                    "提现单号",
                    "207261209000000000000000000099",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(AutomationDraftPayload.TX_TYPE_TRANSFER, acceptedHistoryWithFutureArrival.transactionType)
        assertEquals(23000L, acceptedHistoryWithFutureArrival.amountMinor)
        assertEquals("邮储银行(****)", acceptedHistoryWithFutureArrival.transferToAccountHint)
        assertEquals(captureAt, acceptedHistoryWithFutureArrival.occurredAtEpochMs)
        assertFalse(acceptedHistoryWithFutureArrival.timeEvidenced)

        val lqtOutWithoutTarget = (WeChatPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.tencent.mm.framework.app.UIPageFragmentActivity",
                lines = listOf(
                    "零钱通转出",
                    "转出成功",
                    "转出金额",
                    "50.00",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals("零钱通", lqtOutWithoutTarget.paymentChannelHint)
        assertNull(lqtOutWithoutTarget.transferToAccountHint)

        assertEquals(
            ActivityAccessDecision.BLOCK,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jd.lib.cashier.OrderListActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ARM_CHECKOUT_ONLY,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jd.lib.cashier.CheckoutActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jd.lib.cashier.CommonWebActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jd.lib.cashier.IndexActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jd.lib.cashier.CashierActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.alipay.android.msp.ui.views.MspContainerActivity"),
        )
        listOf(
            "com.jd.lib.bill.BillDetailSettingsActivity",
            "com.alipay.android.msp.ui.views.SettingsActivity",
            "com.alipay.android.msp.ui.views.MspContainerSettingsActivity",
        ).forEach { className ->
            assertEquals(className, ActivityAccessDecision.BLOCK, AutomationWindowPolicy.evaluate(AutomationPlatform.JD, className))
        }
        assertEquals(
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.example.CashierPaySuccessActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jd.lib.cashier.CashierPaySuccessActivity"),
        )
        assertEquals(
            ActivityAccessDecision.ALLOW_DIRECT,
            AutomationWindowPolicy.evaluate(AutomationPlatform.JD, "com.jd.lib.bill.BillDetailActivity"),
        )

        val preSubmitForm = WeChatPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.tencent.mm.framework.app.UIPageFragmentActivity",
                lines = listOf("零钱提现", "提现金额", "¥230.00", "完成"),
            ),
            allowHistoryDetail = true,
        )
        assertEquals(WeChatParseOutcome.Ignored("pending_or_checkout"), preSubmitForm)

        val failedWithdrawal = WeChatPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
                lines = listOf(
                    "零钱提现",
                    "提现失败",
                    "230.00",
                    "提现单号",
                    "207261209000000000000000000002",
                ),
            ),
            allowHistoryDetail = true,
        )
        assertEquals(WeChatParseOutcome.Ignored("failed_or_cancelled"), failedWithdrawal)

        val lqtOut = (WeChatPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.tencent.mm.framework.app.UIPageFragmentActivity",
                lines = listOf("零钱通转出", "转出成功", "500.00", "转出至", "邮储银行(1234)"),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals("零钱通", lqtOut.paymentChannelHint)
        assertNull(lqtOut.ephemeralCardTail4)
        assertEquals("邮储银行(****)", lqtOut.transferToAccountHint)
        assertEquals("1234", lqtOut.ephemeralTransferToCardTail4)

        val topUp = (WeChatPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.tencent.mm.framework.app.UIPageFragmentActivity",
                lines = listOf("零钱充值", "充值成功", "300.00", "付款方式", "工商银行储蓄卡(6384)"),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals("工商银行储蓄卡(****)", topUp.paymentChannelHint)
        assertEquals("6384", topUp.ephemeralCardTail4)
        assertEquals("零钱", topUp.transferToAccountHint)
        assertNull(topUp.ephemeralTransferToCardTail4)

        val familyCard = WeChatPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = captureAt,
                lines = listOf("赠送亲属卡", "¥100.00", "完成"),
            ),
        )
        assertEquals(WeChatParseOutcome.Ignored("internal_account_transfer"), familyCard)
    }

    @Test
    fun prioritizesAlipayStoreHeaderOverFullCorporateNameAndTracksTimeSecondsAndLabels() {
        // 1. Alipay expense HISTORY_DETAIL with both store header above -15.00 AND "收款方全称"
        val withHeader = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "账单详情",
                    "瑞幸咖啡",
                    "-15.00",
                    "交易成功",
                    "收款方全称",
                    "瑞幸咖啡(北京)有限公司",
                    "支付时间",
                    "2026-04-10 12:00:05",
                    "付款方式",
                    "余额宝",
                    "支付宝交易号",
                    "2026041022001400000001",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals("瑞幸咖啡", withHeader.merchant)
        assertEquals("支付时间", withHeader.matchedTimeLabel)
        assertTrue(withHeader.timeHasSeconds)
        assertTrue(withHeader.timeEvidenced)

        // 2. Without header store name, falls back to "收款方全称"
        val scrolledHeader = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "账单详情",
                    "-15.00",
                    "交易成功",
                    "收款方全称",
                    "瑞幸咖啡(北京)有限公司",
                    "支付时间",
                    "2026-04-10 12:00:05",
                    "付款方式",
                    "余额宝",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals("瑞幸咖啡(北京)有限公司", scrolledHeader.merchant)

        // 3. Explicit :00 seconds -> timeHasSeconds = true & EXACT; minute-only HH:mm -> false & MINUTE
        val exactZeroSeconds = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "瑞幸咖啡",
                    "-15.00",
                    "交易成功",
                    "支付时间",
                    "2026-04-10 12:00:00",
                    "账单详情",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertTrue(exactZeroSeconds.timeHasSeconds)
        assertEquals("支付时间", exactZeroSeconds.matchedTimeLabel)
        val exactPayload = AutomationDraftPayload.fromParsed("op-exact-00", exactZeroSeconds, 480, namespace = "ALIPAY")
        assertEquals("EXACT", exactPayload.timePrecision)
        assertEquals(true, exactPayload.observedTimeHasSeconds)

        val minuteOnly = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "瑞幸咖啡",
                    "-15.00",
                    "交易成功",
                    "支付时间",
                    "2026-04-10 12:00",
                    "账单详情",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertFalse(minuteOnly.timeHasSeconds)
        assertEquals("支付时间", minuteOnly.matchedTimeLabel)
        val minutePayload = AutomationDraftPayload.fromParsed("op-minute", minuteOnly, 480, namespace = "ALIPAY")
        assertEquals("MINUTE", minutePayload.timePrecision)
        assertEquals(false, minutePayload.observedTimeHasSeconds)

        // 4. Bare "支付时间" followed by "创建时间 2026-04-10 11:59:50" does NOT misattribute label across boundary
        val barePayLabelBeforeCreate = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "瑞幸咖啡",
                    "-15.00",
                    "交易成功",
                    "支付时间",
                    "创建时间 2026-04-10 11:59:50",
                    "账单详情",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals("创建时间", barePayLabelBeforeCreate.matchedTimeLabel)
        assertTrue(barePayLabelBeforeCreate.timeHasSeconds)

        // When both "支付时间" and "创建时间" have timestamps, "支付时间" wins
        val bothLabels = (MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "瑞幸咖啡",
                    "-15.00",
                    "交易成功",
                    "创建时间 2026-04-10 11:59:50",
                    "支付时间 2026-04-10 12:00:05",
                    "账单详情",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals("支付时间", bothLabels.matchedTimeLabel)
        assertTrue(bothLabels.occurredAtEpochMs > barePayLabelBeforeCreate.occurredAtEpochMs)
    }

    @Test
    fun alipayOwnCardTransferSupportsFullWidthParentheses() {
        val outcome = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "本人银行卡互转",
                    "转账金额 100.00",
                    "转账成功",
                    "付款银行卡",
                    "招商银行储蓄卡（1234）",
                    "收款银行卡",
                    "工商银行储蓄卡（5678）",
                    "转账时间 2026-04-10 12:00:05",
                    "账单详情",
                ),
            ),
            allowHistoryDetail = true,
        )
        assertTrue("Expected Accepted, got $outcome", outcome is WeChatParseOutcome.Accepted)
        val draft = (outcome as WeChatParseOutcome.Accepted).draft
        assertEquals(AutomationDraftPayload.TX_TYPE_TRANSFER, draft.transactionType)
        assertEquals("1234", draft.ephemeralCardTail4)
        assertEquals("5678", draft.ephemeralTransferToCardTail4)
    }

    @Test
    fun parsesAlipayConsumerRedPacketDiscountBillWithoutAmbiguity() {
        val outcome = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "w***a",
                    "-364.82",
                    "交易成功",
                    "网上消费红包",
                    "-0.18",
                    "支付时间",
                    "2026-12-29 09:06:27",
                    "付款方式",
                    "工商银行储蓄卡(****6384)",
                    "商品说明",
                    "小米18系列MiCare无忧延保服务，官方正品，限时可选2年",
                    "支付奖励",
                    "立即领取15积分",
                    "订单号",
                    "2026122923001107651410840577",
                    "商家订单号",
                    "T200P5127984757348003027",
                    "账单管理",
                    "账单分类",
                    "日用百货",
                    "账单详情",
                    "全部账单",
                ),
            ),
            allowHistoryDetail = true,
        )
        assertTrue("Expected Accepted, got $outcome", outcome is WeChatParseOutcome.Accepted)
        val draft = (outcome as WeChatParseOutcome.Accepted).draft
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, draft.transactionType)
        assertEquals(36482L, draft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, draft.amountStatus)
        assertEquals(18L, draft.discountMinor)
        assertEquals("小米18系列MiCare无忧延保服务，官方正品，限时可选2年", draft.note)
        assertEquals("6384", draft.ephemeralCardTail4)
    }

    @Test
    fun skipsNovelPostHeaderRedPacketDiscountWhileKeepingP2pRedPacketAmount() {
        val discountOutcome = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "示例夜宵摊",
                    "-38.00",
                    "交易成功",
                    "双十二夜宵红包",
                    "-2.50",
                    "支付时间",
                    "2026-12-29 21:00:00",
                    "付款方式",
                    "余额宝",
                    "账单详情",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted
        assertEquals(3800L, discountOutcome.draft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, discountOutcome.draft.amountStatus)
        assertEquals(250L, discountOutcome.draft.discountMinor)

        val skipIndices = WeChatPaymentParser.discountValueLineIndices(
            listOf("示例商户", "-10.00", "普通红包", "-8.88"),
        )
        assertTrue(skipIndices.isEmpty())

        val positiveSkipIndices = WeChatPaymentParser.discountValueLineIndices(
            listOf("示例商户", "-10.00", "双十二夜宵红包", "+2.50"),
        )
        assertTrue(positiveSkipIndices.isEmpty())
    }

    @Test
    fun doesNotMistakeProductDescriptionAmountForPaymentOrFilterRedPacketIncome() {
        // Inline and two-line 商品说明 containing 99元 must never be treated as payment evidence for red-packet labels.
        for (descLines in listOf(
            listOf("商品说明：99元体验卡"),
            listOf("商品说明", "99元体验卡"),
            listOf("商品说明", "99元"),
        )) {
            for (rpLabel in listOf("活动红包", "平台红包")) {
                val expenseOutcome = MultiPlatformPaymentParser.parse(
                    WeChatCaptureSnapshot(
                        packageName = AutomationPlatform.ALIPAY.primaryPackage,
                        capturedAtEpochMs = captureAt,
                        rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                        lines = descLines + listOf(
                            rpLabel,
                            "-38.00",
                            "交易成功",
                            "支付时间",
                            "2026-12-29 21:00:00",
                            "付款方式",
                            "余额宝",
                            "账单详情",
                        ),
                    ),
                    allowHistoryDetail = true,
                ) as WeChatParseOutcome.Accepted
                assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, expenseOutcome.draft.transactionType)
                assertEquals(3800L, expenseOutcome.draft.amountMinor)
                assertEquals(AmountExtractionStatus.EXACT, expenseOutcome.draft.amountStatus)
            }
        }

        // Red-packet titles with positive +100.00 income must parse as INCOME 100.00 EXACT and keep the merchant.
        for (title in listOf("平台红包", "天天红包", "美团红包", "支付宝红包")) {
            val pkg = if (title == "美团红包") {
                AutomationPlatform.MEITUAN.primaryPackage
            } else {
                AutomationPlatform.ALIPAY.primaryPackage
            }
            val incomeOutcome = MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = pkg,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                    lines = listOf(
                        title,
                        "+100.00",
                        "交易成功",
                        "收款方式",
                        "余额宝",
                        "支付时间",
                        "2026-12-29 10:00:00",
                        "账单详情",
                    ),
                ),
                allowHistoryDetail = true,
            ) as WeChatParseOutcome.Accepted
            assertEquals(title, WeChatPaymentParser.TX_TYPE_INCOME, incomeOutcome.draft.transactionType)
            assertEquals(title, 10000L, incomeOutcome.draft.amountMinor)
            assertEquals(title, AmountExtractionStatus.EXACT, incomeOutcome.draft.amountStatus)
            assertEquals(title, title, incomeOutcome.draft.merchant)
        }
    }

    @Test
    fun round2AmountSourceClassificationAndDirectionIsolation() {
        // P1-1 matrix: bare unsigned numbers under product/description/unknown labels must never suppress negative header or become EXACT.
        for ((descLabel, descAmount) in listOf(
            "商品说明" to "99.00",
            "商品描述" to "99.00",
            "商品" to "99.00",
            "未知标签" to "¥99.00",
        )) {
            val outcome = MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.ALIPAY.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                    lines = listOf(
                        descLabel,
                        descAmount,
                        "活动红包",
                        "-38.00",
                        "交易成功",
                        "支付时间",
                        "2026-12-29 21:00:00",
                        "付款方式",
                        "余额宝",
                        "账单详情",
                    ),
                ),
                allowHistoryDetail = true,
            ) as WeChatParseOutcome.Accepted
            assertEquals("$descLabel/$descAmount", WeChatPaymentParser.TX_TYPE_EXPENSE, outcome.draft.transactionType)
            assertEquals("$descLabel/$descAmount", 3800L, outcome.draft.amountMinor)
            assertEquals("$descLabel/$descAmount", AmountExtractionStatus.EXACT, outcome.draft.amountStatus)
        }

        // P1-1 fallback matrix: 商品说明/商品描述 -> 99.00/¥99.00 -> 平台红包 -¥0.18 must remain AMBIGUOUS.
        for ((descLabel, descAmount) in listOf(
            "商品说明" to "99.00",
            "商品描述" to "¥99.00",
        )) {
            val ambiguous = MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.ALIPAY.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                    lines = listOf(
                        descLabel,
                        descAmount,
                        "平台红包 -¥0.18",
                        "交易成功",
                        "支付时间",
                        "2026-12-29 21:00:00",
                        "付款方式",
                        "余额宝",
                        "账单详情",
                    ),
                ),
                allowHistoryDetail = true,
            ) as WeChatParseOutcome.Accepted
            assertEquals("$descLabel/$descAmount", WeChatPaymentParser.TX_TYPE_EXPENSE, ambiguous.draft.transactionType)
            assertNull("$descLabel/$descAmount", ambiguous.draft.amountMinor)
            assertEquals("$descLabel/$descAmount", AmountExtractionStatus.AMBIGUOUS, ambiguous.draft.amountStatus)
        }

        // P1-1 valid discount with explicit 实付 38元 + 夜宵红包抵扣 2.50元 stays EXACT 38.00.
        val validPaidAndDiscount = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "示例夜宵摊",
                    "实付",
                    "38.00",
                    "交易成功",
                    "夜宵红包抵扣",
                    "2.50",
                    "支付时间",
                    "2026-12-29 21:00:00",
                    "付款方式",
                    "余额宝",
                    "账单详情",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, validPaidAndDiscount.draft.transactionType)
        assertEquals(3800L, validPaidAndDiscount.draft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, validPaidAndDiscount.draft.amountStatus)

        // P1-2 matrix: expense bills with positive promo/discount/reward lines must stay EXPENSE 38.00 EXACT.
        val alipayExpensePromoCases = listOf(
            "two-line 优惠" to listOf("示例餐馆", "实付 ¥38.00", "优惠", "+2.50", "交易成功", "账单详情"),
            "inline 优惠" to listOf("示例餐馆", "实付 ¥38.00，优惠 +2.50", "交易成功", "账单详情"),
            "two-line 随机立减" to listOf("示例餐馆", "实付 ¥38.00", "随机立减", "+2.50", "交易成功", "账单详情"),
            "two-line 支付奖励" to listOf("示例餐馆", "¥38.00", "支付奖励", "+2.50", "交易成功", "账单详情"),
            "two-line 现金返现" to listOf("示例餐馆", "¥38.00", "现金返现", "+2.50", "交易成功", "账单详情"),
            "unlisted 活动返利" to listOf("示例餐馆", "实付 ¥38.00", "活动返利", "+2.50", "交易成功", "账单详情"),
        )
        for ((label, caseLines) in alipayExpensePromoCases) {
            val outcome = MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.ALIPAY.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                    lines = caseLines,
                ),
                allowHistoryDetail = true,
            ) as WeChatParseOutcome.Accepted
            assertEquals("alipay $label", WeChatPaymentParser.TX_TYPE_EXPENSE, outcome.draft.transactionType)
            assertEquals("alipay $label", 3800L, outcome.draft.amountMinor)
            assertEquals("alipay $label", AmountExtractionStatus.EXACT, outcome.draft.amountStatus)
        }

        // WeChat + Meituan P1-2 checks
        val wechatExpensePromoCases = listOf(
            "支付奖励" to listOf("账单详情", "示例餐馆", "¥38.00", "支付奖励", "+2.50", "支付成功"),
            "现金返现" to listOf("账单详情", "示例餐馆", "¥38.00", "现金返现", "+2.50", "支付成功"),
            "实付+活动返利" to listOf("账单详情", "示例餐馆", "实付 ¥38.00", "活动返利", "+2.50", "支付成功"),
        )
        for ((label, caseLines) in wechatExpensePromoCases) {
            val outcome = WeChatPaymentParser.parse(
                WeChatCaptureSnapshot(
                    capturedAtEpochMs = captureAt,
                    lines = caseLines,
                ),
                allowHistoryDetail = true,
            ) as WeChatParseOutcome.Accepted
            assertEquals("wechat $label", WeChatPaymentParser.TX_TYPE_EXPENSE, outcome.draft.transactionType)
            assertEquals("wechat $label", 3800L, outcome.draft.amountMinor)
            assertEquals("wechat $label", AmountExtractionStatus.EXACT, outcome.draft.amountStatus)
        }

        val meituanPromo = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt,
                lines = listOf(
                    "账单详情",
                    "示例餐馆",
                    "实付 ¥38.00",
                    "随机立减",
                    "+2.50",
                    "支付成功",
                    "交易单号：2026122999990001",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted
        assertEquals(WeChatPaymentParser.TX_TYPE_EXPENSE, meituanPromo.draft.transactionType)
        assertEquals(3800L, meituanPromo.draft.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, meituanPromo.draft.amountStatus)

        // P1-3 parser matrix: 付款备注 must never be extracted as merchant on Alipay or WeChat.
        for (remark in listOf("门禁码 1234", "微信号 zhangsan_88")) {
            val alipayNoMerchant = MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.ALIPAY.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                    lines = listOf(
                        "-38.00",
                        "交易成功",
                        "付款方式",
                        "余额宝",
                        "付款备注",
                        remark,
                        "支付时间",
                        "2026-12-29 21:00:00",
                        "账单详情",
                    ),
                ),
                allowHistoryDetail = true,
            ) as WeChatParseOutcome.Accepted
            assertNull("alipay remark=$remark", alipayNoMerchant.draft.merchant)
            assertEquals("alipay remark=$remark", remark, alipayNoMerchant.draft.note)

            val wechatNoMerchant = WeChatPaymentParser.parse(
                WeChatCaptureSnapshot(
                    capturedAtEpochMs = captureAt,
                    lines = listOf(
                        "账单详情",
                        "-38.00",
                        "当前状态",
                        "支付成功",
                        "付款方式",
                        "零钱",
                        "付款备注",
                        remark,
                        "支付时间",
                        "2026-12-29 21:00:00",
                    ),
                ),
                allowHistoryDetail = true,
            ) as WeChatParseOutcome.Accepted
            assertNull("wechat remark=$remark", wechatNoMerchant.draft.merchant)
            assertEquals("wechat remark=$remark", remark, wechatNoMerchant.draft.note)
        }

        // P1-3 parser matrix: Alipay 商品说明 fallback marks merchantFromNoteFallback = true.
        val alipayDescFallback = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
                lines = listOf(
                    "-38.00",
                    "交易成功",
                    "付款方式",
                    "余额宝",
                    "商品说明",
                    "朝阳区建国路88号3单元502室",
                    "支付时间",
                    "2026-12-29 21:00:00",
                    "账单详情",
                ),
            ),
            allowHistoryDetail = true,
        ) as WeChatParseOutcome.Accepted
        assertEquals("朝阳区建国路88号3单元502室", alipayDescFallback.draft.merchant)
        assertTrue(alipayDescFallback.draft.merchantFromNoteFallback)
    }

    @Test
    fun handlesMeituanPostPaymentIntermediateResultPageAndPreservesSession() {
        val intermediateLines = listOf(
            "首页",
            "支付成功",
            "预计 18:05-18:20 送达",
            "优先接单",
            "商家正在备餐，骑手正在赶往商家",
            "订单详情",
            "白金会员",
            "★×2",
            "查看权益",
            "美团外卖",
            "领22元福利红包",
            "外卖福利派送中",
            "领取",
            "小象超市-云岗店",
            "锐澳微醺鸡尾酒三口",
            "¥19.90",
            "浦金凯航健身·游泳馆",
            "蜜雪冰城·现磨咖啡(南宫店)",
            "免配送费",
        )
        val allowedContainers = listOf(
            "com.sankuai.waimai.platform.machpro.container.WMMPActivity",
            "com.meituan.mrn.MRNBaseActivity",
            "com.sankuai.meituan.pay.activity.PayResultActivity",
            "com.sankuai.titans.MTWebActivity",
        )
        // 1. Exact screenshot lines across allowed containers, with and without checkoutAmountHintMinor
        for (container in allowedContainers) {
            for (hint in listOf(null, 2478L)) {
                val res = MultiPlatformPaymentParser.parse(
                    WeChatCaptureSnapshot(
                        packageName = AutomationPlatform.MEITUAN.primaryPackage,
                        capturedAtEpochMs = captureAt,
                        rootClassName = container,
                        lines = intermediateLines,
                        checkoutAmountHintMinor = hint,
                    ),
                )
                assertEquals(
                    "container=$container hint=$hint",
                    WeChatParseOutcome.Ignored("meituan_intermediate_result"),
                    res,
                )
            }
        }

        // 2. Sparse intermediate page (before promo feed finishes loading)
        assertEquals(
            WeChatParseOutcome.Ignored("meituan_intermediate_result"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.sankuai.waimai.platform.machpro.container.WMMPActivity",
                    lines = listOf(
                        "支付成功",
                        "预计 18:05-18:20 送达",
                        "优先接单",
                        "商家正在备餐，骑手正在赶往商家",
                        "订单详情",
                    ),
                    checkoutAmountHintMinor = 2478L,
                ),
            ),
        )

        // 3. Intermediate page without membership/red-packet cards (ad card directly below 订单详情)
        assertEquals(
            WeChatParseOutcome.Ignored("meituan_intermediate_result"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.sankuai.waimai.platform.machpro.container.WMMPActivity",
                    lines = listOf(
                        "支付成功",
                        "预计 18:05-18:20 送达",
                        "订单详情",
                        "锐澳微醺鸡尾酒三口",
                        "¥19.90",
                    ),
                    checkoutAmountHintMinor = 2478L,
                ),
            ),
        )

        // 4. Scrolled intermediate page (订单详情 scrolled off, sticky 支付成功 + membership/red-packet + ad price)
        assertEquals(
            WeChatParseOutcome.Ignored("meituan_intermediate_result"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.sankuai.waimai.platform.machpro.container.WMMPActivity",
                    lines = listOf(
                        "支付成功",
                        "白金会员",
                        "★×2",
                        "查看权益",
                        "美团外卖",
                        "领22元福利红包",
                        "外卖福利派送中",
                        "领取",
                        "锐澳微醺鸡尾酒三口",
                        "¥19.90",
                    ),
                    checkoutAmountHintMinor = 2478L,
                ),
            ),
        )

        // 5. Scrolled intermediate page (支付成功 scrolled off, ETA + 订单详情 button only)
        val scrolledNoHeader = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.sankuai.waimai.platform.machpro.container.WMMPActivity",
                lines = listOf(
                    "预计 18:05-18:20 送达",
                    "优先接单",
                    "商家正在备餐，骑手正在赶往商家",
                    "订单详情",
                ),
                checkoutAmountHintMinor = 2478L,
            ),
        )
        assertTrue("Expected Ignored, got $scrolledNoHeader", scrolledNoHeader is WeChatParseOutcome.Ignored)

        // 6. Unloaded WMOrderDetailActivity skeleton retries via awaiting_order_detail
        assertEquals(
            WeChatParseOutcome.Ignored("awaiting_order_detail"),
            MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
                    lines = listOf("预计 18:05-18:20 送达", "商家正在备餐", "订单信息"),
                    checkoutAmountHintMinor = 2478L,
                ),
            ),
        )

        // 7. WMOrderDetailActivity after manually tapping 订单详情 with progressed delivery statuses
        for (status in listOf("等待商家接单", "骑手已接单", "骑手正在赶往商家")) {
            val detailLines = listOf(
                "预计 18:05-18:20 送达",
                status,
                "订单信息",
                "商品费用",
                "喜尚杂粮煎饼（南宫店）",
                "里脊煎饼",
                "¥19.80",
            )
            val accepted = (MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(
                    packageName = AutomationPlatform.MEITUAN.primaryPackage,
                    capturedAtEpochMs = captureAt,
                    rootClassName = "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
                    lines = detailLines,
                    checkoutAmountHintMinor = 2478L,
                ),
            ) as WeChatParseOutcome.Accepted).draft
            assertEquals("status=$status", 2478L, accepted.amountMinor)
            assertEquals("status=$status", AmountExtractionStatus.EXACT, accepted.amountStatus)
            assertEquals("status=$status", "喜尚杂粮煎饼（南宫店）", accepted.merchant)
            assertEquals("status=$status", listOf("里脊煎饼"), accepted.itemNames)
            assertEquals(
                "status=$status without hint",
                WeChatParseOutcome.Ignored("order_detail_not_bill"),
                MultiPlatformPaymentParser.parse(
                    WeChatCaptureSnapshot(
                        packageName = AutomationPlatform.MEITUAN.primaryPackage,
                        capturedAtEpochMs = captureAt,
                        rootClassName = "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
                        lines = detailLines,
                        checkoutAmountHintMinor = null,
                    ),
                ),
            )
        }

        // 8. Blocked Activity policy: keep WmRNActivity & unknown Meituan intermediate pages BLOCK
        //    while preserving post-payment session only when capturedInSession + active PAYMENT_SUCCESS hint.
        val preserveClasses = listOf(
            "com.sankuai.waimai.reactnative.WmRNActivity",
            "com.sankuai.waimai.business.order.OrderResultTransitActivity",
            "com.meituan.android.pt.common.SomeUnknownTransitActivity",
        )
        for (cls in preserveClasses) {
            assertEquals(cls, ActivityAccessDecision.BLOCK, AutomationWindowPolicy.evaluate(AutomationPlatform.MEITUAN, cls))
            assertFalse(cls, AutomationWindowPolicy.shouldResetPostPaymentSessionOnBlock(AutomationPlatform.MEITUAN, cls))
            assertTrue(
                cls,
                WeChatAccessibilityService.shouldPreservePostPaymentSessionOnBlock(
                    platform = AutomationPlatform.MEITUAN,
                    className = cls,
                    capturedInSession = true,
                    hasActivePaymentSuccessHint = true,
                ),
            )
            assertFalse(
                "$cls without capture",
                WeChatAccessibilityService.shouldPreservePostPaymentSessionOnBlock(
                    platform = AutomationPlatform.MEITUAN,
                    className = cls,
                    capturedInSession = false,
                    hasActivePaymentSuccessHint = true,
                ),
            )
            assertFalse(
                "$cls without hint",
                WeChatAccessibilityService.shouldPreservePostPaymentSessionOnBlock(
                    platform = AutomationPlatform.MEITUAN,
                    className = cls,
                    capturedInSession = true,
                    hasActivePaymentSuccessHint = false,
                ),
            )
        }
        val resetClasses = listOf(
            "com.sankuai.meituan.MainActivity",
            "com.sankuai.waimai.business.page.homepage.TakeoutActivity",
            "com.sankuai.meituan.order.OrderListActivity",
            "com.sankuai.meituan.poi.PoiDetailActivity",
            "com.sankuai.waimai.business.restaurant.poicontainer.WMRestaurantActivity",
        )
        for (cls in resetClasses) {
            assertTrue(cls, AutomationWindowPolicy.shouldResetPostPaymentSessionOnBlock(AutomationPlatform.MEITUAN, cls))
            assertFalse(
                cls,
                WeChatAccessibilityService.shouldPreservePostPaymentSessionOnBlock(
                    platform = AutomationPlatform.MEITUAN,
                    className = cls,
                    capturedInSession = true,
                    hasActivePaymentSuccessHint = true,
                ),
            )
        }
        for (platform in AutomationPlatform.entries.filter { it != AutomationPlatform.MEITUAN }) {
            assertTrue(
                platform.name,
                AutomationWindowPolicy.shouldResetPostPaymentSessionOnBlock(
                    platform,
                    "com.example.SomeUnknownTransitActivity",
                ),
            )
            assertFalse(
                platform.name,
                WeChatAccessibilityService.shouldPreservePostPaymentSessionOnBlock(
                    platform = platform,
                    className = "com.example.SomeUnknownTransitActivity",
                    capturedInSession = true,
                    hasActivePaymentSuccessHint = true,
                ),
            )
        }
    }

    @Test
    fun meituanResultFlowKeepsTransactionEvidenceAndEndsInheritanceAfterDetail() {
        fun parse(lines: List<String>, hint: Long? = 2478L) = MultiPlatformPaymentParser.parse(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = captureAt,
                rootClassName = "com.sankuai.waimai.platform.machpro.container.WMMPActivity",
                lines = lines,
                checkoutAmountHintMinor = hint,
            ),
            allowHistoryDetail = true,
        )

        assertEquals(
            WeChatParseOutcome.Ignored("refund_not_expense"),
            parse(listOf("支付成功", "实付¥18.00", "查看权益", "领22元福利红包", "外卖福利派送中", "已全额退款")),
        )
        assertEquals(
            WeChatParseOutcome.Ignored("failed_or_cancelled"),
            parse(listOf("支付成功", "实付¥18.00", "查看权益", "已取消")),
        )
        val explicitAfterAction = (parse(
            listOf("支付成功", "查看订单", "实际支付¥39.00", "微信支付"),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(3900L, explicitAfterAction.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, explicitAfterAction.amountStatus)
        val paidWithRecommendations = (parse(
            listOf(
                "支付成功", "¥24.78", "微信支付", "查看权益", "白金会员",
                "领22元福利红包", "外卖福利派送中", "锐澳微醺鸡尾酒三口", "¥19.90",
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(2478L, paidWithRecommendations.amountMinor)
        assertEquals(AmountExtractionStatus.EXACT, paidWithRecommendations.amountStatus)
        val detail = (parse(
            listOf(
                "支付成功", "订单详情", "预计 18:05-18:20 送达", "订单信息", "商品费用",
                "另一家餐厅", "牛肉面", "查看权益", "实际支付¥39.00",
            ),
        ) as WeChatParseOutcome.Accepted).draft
        assertEquals(3900L, detail.amountMinor)
        assertEquals("另一家餐厅", detail.merchant)

        val recordedAt = captureAt
        val expiresAt = recordedAt + AutomationWindowPolicy.CHECKOUT_SESSION_TTL_MS
        assertTrue(
            WeChatAccessibilityService.shouldPreservePaymentSessionOnArmedActivity(
                AutomationPlatform.MEITUAN,
                "com.sankuai.waimai.platform.machpro.container.WMMPActivity",
                true, true, recordedAt, expiresAt, recordedAt + 60_000L,
            ),
        )
        assertTrue(
            WeChatAccessibilityService.shouldPreservePaymentSessionOnArmedActivity(
                AutomationPlatform.MEITUAN,
                "com.sankuai.waimai.platform.machpro.container.WMMPActivity",
                true, true, recordedAt, expiresAt, expiresAt,
            ),
        )
        assertFalse(
            WeChatAccessibilityService.shouldPreservePaymentSessionOnArmedActivity(
                AutomationPlatform.MEITUAN,
                "com.sankuai.waimai.platform.machpro.container.WMMPActivity",
                true, true, recordedAt, expiresAt, expiresAt + 1L,
            ),
        )
        assertFalse(
            WeChatAccessibilityService.shouldPreservePaymentSessionOnArmedActivity(
                AutomationPlatform.MEITUAN,
                "com.sankuai.waimai.business.page.homepage.OrderConfirmActivity",
                true, true, recordedAt, expiresAt, recordedAt + 60_000L,
            ),
        )
        assertTrue(
            WeChatAccessibilityService.shouldPreservePaymentSessionOnArmedActivity(
                AutomationPlatform.MEITUAN,
                "com.sankuai.waimai.business.page.homepage.OrderConfirmActivity",
                true, true, recordedAt, expiresAt, recordedAt + 10_000L,
            ),
        )
        assertFalse(
            WeChatAccessibilityService.shouldPreservePaymentSessionOnArmedActivity(
                AutomationPlatform.MEITUAN,
                "com.sankuai.waimai.platform.machpro.container.WMMPActivity",
                false, true, recordedAt, expiresAt, recordedAt + 1_000L,
            ),
        )
        assertTrue(
            WeChatAccessibilityService.shouldPreservePaymentSessionOnArmedActivity(
                AutomationPlatform.WECHAT, "com.example.SomeArmedActivity",
                true, true, recordedAt, expiresAt, recordedAt + 15_000L,
            ),
        )
        assertFalse(
            WeChatAccessibilityService.shouldPreservePaymentSessionOnArmedActivity(
                AutomationPlatform.WECHAT, "com.example.SomeArmedActivity",
                true, true, recordedAt, expiresAt, recordedAt + 15_001L,
            ),
        )

        val detailSnapshot = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.MEITUAN.primaryPackage,
            capturedAtEpochMs = recordedAt,
            rootClassName = "com.sankuai.waimai.bussiness.order.detail.WMOrderDetailActivity",
            lines = listOf("订单信息", "商品费用", "另一家餐厅", "牛肉面"),
        )
        assertTrue(
            WeChatAccessibilityService.shouldCompletePostPaymentSessionOnMerge(
                AutomationPlatform.MEITUAN, true, true, detailSnapshot,
            ),
        )
        assertFalse(
            WeChatAccessibilityService.shouldCompletePostPaymentSessionOnMerge(
                AutomationPlatform.MEITUAN,
                true,
                true,
                detailSnapshot.copy(rootClassName = "WMMPActivity", lines = listOf("支付成功", "查看权益")),
            ),
        )
        assertFalse(
            WeChatAccessibilityService.shouldCompletePostPaymentSessionOnMerge(
                AutomationPlatform.WECHAT, true, true, detailSnapshot,
            ),
        )
    }
}
