package dev.count.ledger.automation

enum class ActivityAccessDecision {
    ALLOW_DIRECT,
    ARM_CHECKOUT_ONLY,
    ALLOW_IF_CHECKOUT_ARMED,
    BLOCK,
}

object AutomationWindowPolicy {
    const val CHECKOUT_SESSION_TTL_MS = 90_000L

    private val wechatWhitelistUi = setOf(
        "com.tencent.mm.framework.app.UIPageFragmentActivity",
        "com.tencent.mm.ui.UIPageFragmentActivity",
    )
    private val wechatWhitelistPrefixes = listOf(
        "com.tencent.kinda.",
        "com.tencent.mm.plugin.webview.",
        "com.tencent.mm.plugin.remittance.",
        "com.tencent.mm.plugin.lite.",
        "com.tencent.mm.plugin.aa.",
        "com.tencent.mm.plugin.wallet",
        "com.tencent.mm.plugin.order.",
        "com.tencent.mm.plugin.luckymoney.",
        "com.tencent.mm.plugin.collect.",
        "com.tencent.mm.plugin.offline.",
        "com.tencent.mm.plugin.appbrand.ui.AppBrandPluginUI",
        "com.tencent.mm.plugin.appbrand.ui.AppBrandPluginProxyUI",
    )

    private val alipayDirectExact = setOf(
        "com.alipay.android.phone.businesscommon.ucdp.nfc.activity.NResPageActivity",
    )
    private val alipayBlockedExact = setOf(
        "com.eg.android.AlipayGphone.AlipayLogin",
        "com.alipay.mobile.quinox.LauncherActivity",
    )
    private val alipayDirectOverrideHints = listOf(
        "MspContainer", "PayResult", "PaySuccess", "BillDetail", "TradeDetail", "NResPage",
    )
    private val alipayBlockedHints = listOf(
        "Social", "Chat", "Contact", "Timeline", "Video", "Live", "Scan", "Capture",
        "Search", "Setting", "AntForest", "TinyApp", "LiteProcess", "MiniApp",
    )
    private val alipayDirectPrefixes = listOf(
        "com.alipay.android.msp.",
        "com.alipay.android.app.flybird.",
        "com.alipay.mobile.onsitepay",
        "com.alipay.mobile.phonecashier.",
        "com.alipay.android.app.pay.",
        "com.alipay.android.phone.mobilepay.",
        "com.alipay.mobile.bill",
        "com.alipay.android.phone.wallet.bill",
        "com.alipay.mobile.transferapp.",
        "com.alipay.mobile.payee.",
        "com.alipay.android.phone.discovery.envelope.",
        "com.alipay.mobile.redenvelope.",
    )
    private val alipayDirectSimpleHints = listOf(
        "PayResult", "PaySuccess", "Cashier", "MspContainer", "BillDetail",
        "TradeDetail", "TransferResult", "TransferDetail", "NResPage",
    )
    private val alipayMainContainers = setOf(
        "com.alipay.mobile.nebulacore.ui.H5Activity",
        "com.alipay.mobile.nebulax.integration.mpaas.activity.NebulaActivity",
        "com.alipay.mobile.nebulax.xriver.activity.XRiverActivity",
        "com.alipay.mobile.nebulax.xriver.activity.XRiverTransActivity",
    )

    private val meituanDirectExact = setOf(
        "com.sankuai.eh.framework.EHContainerActivity",
    )
    private val meituanDirectPrefixes = listOf(
        "com.meituan.android.pay.",
        "com.meituan.android.cashier.",
        "com.meituan.android.hybridcashier.",
        "com.meituan.android.paybase.",
        "com.meituan.android.paycommon.",
        "com.sankuai.meituan.pay.",
        "com.sankuai.meituan.cashier.",
        "com.sankuai.meituan.payment.",
        "com.dianping.cashier.",
        "com.alipay.android.msp.",
    )
    private val meituanDirectSimpleHints = listOf(
        "Cashier", "PayResult", "PaySuccess", "PayStatus", "PayComplete",
        "OrderPay", "TradeDetail", "BillDetail", "WalletDetail", "PayDetail",
    )
    private val meituanArmSimpleHints = listOf(
        "OrderConfirm", "ConfirmOrder", "SubmitOrder", "CreateOrder", "Checkout", "Settle",
    )
    private val meituanSessionResetBlockedHints = listOf(
        "MainActivity", "HomeActivity", "TakeoutActivity", "Welcome", "Splash", "Search", "Live",
        "Video", "Feed", "PoiList", "PoiDetail", "GoodsDetail", "Cart",
        "Chat", "IMActivity", "Message", "Map", "OrderList", "Restaurant",
    )
    private val meituanBlockedHints = meituanSessionResetBlockedHints + "WmRNActivity"
    private val meituanArmedExactSimple = setOf(
        "MRNBaseActivity", "MRNActivity", "WMMPActivity",
    )
    private val meituanArmedContainerHints = listOf(
        "MTWebActivity", "Titans", "MSCActivity", "WebView", "Hybrid", "WMMPActivity", "KNB", "OrderDetail",
    )

    private val taobaoDirectPrefixes = listOf(
        "com.alipay.android.msp.",
        "com.alipay.sdk.app.",
        "com.taobao.tao.alipay.",
        "com.taobao.android.alipay.",
    )
    private val taobaoDirectSimpleHints = listOf(
        "MspContainer", "AlipayResult", "PayResult", "PaySuccess", "Cashier", "CashDesk",
        "PayDesk", "TradeDetail",
    )
    private val taobaoArmSimpleHints = listOf(
        "PurchaseActivity", "OrderConfirm", "ConfirmOrder", "BuyActivity", "Checkout",
    )
    private val taobaoBlockedExact = setOf(
        "com.taobao.tao.TBMainActivity",
        "com.taobao.tao.welcome.Welcome",
    )
    private val taobaoBlockedSimpleHints = listOf(
        "TBMain", "Search", "Cart", "Live", "Video", "Message", "Chat",
        "Shop", "Favorite", "Footprint", "OrderList",
    )
    private val taobaoArmedContainerHints = listOf(
        "BrowserActivity", "Weex", "WVUCWebView", "Trade", "Order", "Hybrid", "Themis", "ContainerActivity", "TMSActivity",
    )

    private val douyinDirectExact = setOf(
        "com.ss.android.ugc.aweme.bullet.ui.BulletContainerActivity",
    )
    private val douyinDirectPrefixes = listOf(
        "com.bytedance.caijing.",
        "com.bytedance.cjpay.",
        "com.ss.android.ugc.aweme.cjpay.",
        "com.android.bytedance.cjpay.",
        "com.volcengine.cjpay.",
        "com.alipay.android.msp.",
    )
    private val douyinDirectHints = listOf(
        "CJPay", "Caijing", "Cashier", "PayDesk", "PayResult", "PaySuccess",
        "TradeDetail", "BillDetail", "WalletDetail",
    )
    private val douyinArmSimpleHints = listOf(
        "OrderConfirm", "ConfirmOrder", "OrderSubmit", "SubmitOrder", "BuyNow", "Checkout", "Settle",
    )
    private val douyinBlockedExact = setOf(
        "com.ss.android.ugc.aweme.main.MainActivity",
        "com.ss.android.ugc.aweme.splash.SplashActivity",
    )
    private val douyinBlockedSimpleHints = listOf(
        "LivePlay", "LiveBroadcast", "Comment", "Search", "Profile", "Chat",
        "ImChat", "Camera", "Record", "Publish", "Feed", "OrderList", "SplashActivity",
    )
    private val douyinArmedContainerHints = listOf(
        "BulletContainer", "AnnieX", "HybridActivity", "HybridContainerActivity",
        "CrossPlatformActivity", "LynxActivity", "SparkActivity", "Lynx", "WebView", "Commerce", "Ecommerce",
    )

    private val pinduoduoDirectExact = setOf(
        "com.xunmeng.pinduoduo.activity.NewPageActivity",
        "com.xunmeng.pinduoduo.activity.NewPageMaskActivity",
        "com.xunmeng.pinduoduo.activity.NewPageFoldActivity",
    )
    private val pinduoduoDirectPrefixes = listOf(
        "com.xunmeng.pinduoduo.wallet.",
        "com.xunmeng.pinduoduo.pay.",
        "com.xunmeng.pinduoduo.cashier.",
        "com.xunmeng.pinduoduo.ddpay.",
        "com.alipay.android.msp.",
    )
    private val pinduoduoDirectSimpleHints = listOf(
        "Cashier", "PayDetail", "BillDetail",
        "TradeDetail", "Wallet", "Receipt", "Voucher",
    )
    private val pinduoduoArmSimpleHints = listOf(
        "OrderConfirm", "ConfirmOrder", "Checkout", "Settle", "OrderCheckout",
    )
    private val pinduoduoBlockedExact = setOf(
        "com.xunmeng.pinduoduo.ui.activity.MainFrameActivity",
        "com.xunmeng.pinduoduo.ui.activity.HomeActivity",
    )
    private val pinduoduoBlockedSimpleHints = listOf(
        "MainFrame", "HomeActivity", "Splash", "Welcome", "Search", "Chat",
        "Live", "Video", "Cart", "GoodsDetail", "OrderList", "OrderDetail",
    )
    private val pinduoduoArmedContainerHints = listOf(
        "WebView", "Hybrid", "Lego", "Uno",
    )

    private val jdDirectExact = setOf(
        "com.jingdong.app.mall.pay.PaySuccessActivity",
        "com.jd.lib.cashier.CashierPaySuccessActivity",
        "com.jd.lib.bill.BillDetailActivity",
        "com.jingdong.app.mall.WebActivity",
    )
    private val jdDirectPrefixes = listOf(
        "com.jd.lib.bill.",
        "com.jingdong.common.web.",
        "com.jd.jrapp.",
    )
    private val jdDirectSimpleHints = listOf(
        "BillDetail", "TradeDetail", "PayDetail", "WalletDetail",
    )
    private val jdArmedContainerPrefixes = listOf(
        "com.jd.lib.cashier.",
        "com.jingdong.common.cashier.",
        "com.jingdong.app.mall.pay.",
        "com.alipay.android.msp.",
    )
    private val jdArmSimpleHints = listOf(
        "OrderConfirm", "ConfirmOrder", "Checkout", "Settle", "Settlement",
    )
    private val jdBlockedExact = setOf(
        "com.jingdong.app.mall.MainFrameActivity",
        "com.jingdong.app.mall.main.MainActivity",
        "com.jingdong.app.mall.SplashActivity",
    )
    private val jdBlockedSimpleHints = listOf(
        "MainFrame", "HomeActivity", "Splash", "Welcome", "Search", "Cart",
        "GoodsDetail", "ProductDetail", "OrderList", "Live", "Video", "Setting",
        "MessageCenter", "Chat", "ImActivity",
    )
    private val jdArmedContainerHints = listOf(
        "Cashier", "WebActivity", "CommonWebActivity", "WebView", "Hybrid", "Manto", "ContainerActivity", "OrderDetail", "IndexActivity",
    )

    private val wechatEarlyAbortMarkers = setOf(
        "零钱明细", "筛选交易", "查找交易", "收支统计", "收支明细", "账单统计",
    )
    private val alipayEarlyAbortMarkers = setOf(
        "账单筛选", "收支分析", "收支统计", "月度账单", "账单统计", "搜索账单",
        "蚂蚁森林", "蚂蚁庄园", "芭芭农场",
        "今日收款", "经营分析", "多门店管理",
    )
    private val meituanEarlyAbortMarkers = setOf(
        "收支统计", "收支明细", "月度账单", "账单筛选", "账单统计",
        "加入购物车", "选规格", "发弹幕", "说点什么...",
        "会员中心", "成长值", "白金神券包", "浏览记录",
        "团小钱", "美团月付·我的额度", "可取现金", "随借随还", "大约可借（元）", "钱包笔笔返",
    )
    private val commerceEarlyAbortMarkers = setOf(
        "全部订单", "我的订单", "购物车", "加入购物车", "选规格", "发弹幕", "说点什么...",
    )
    private val jdEarlyAbortMarkers = commerceEarlyAbortMarkers + setOf(
        "收支统计", "收支明细", "月度账单", "账单筛选", "账单统计",
    )
    private val pinduoduoEarlyAbortMarkers = setOf(
        "发起拼单", "单独购买", "一键拼单", "加入收藏", "商品评价",
        "全部订单", "我的订单", "购物车", "加入购物车", "选规格",
        "收支统计", "收支明细", "月度账单", "账单筛选", "账单统计",
        "多多果园", "多多视频", "拼小圈", "发弹幕", "说点什么...",
        "按住说话", "切换到按住说话", "想和商家说点什么",
        "退款发起通知", "退款到账通知", "账户安全", "更多问题",
    )

    private val allowedActivityPackagePrefixes = listOf(
        "com.tencent.",
        "com.alipay.",
        "com.eg.android.",
        "com.sankuai.",
        "com.meituan.",
        "com.dianping.",
        "com.taobao.",
        "com.alibaba.",
        "com.ss.android.",
        "com.bytedance.",
        "com.volcengine.",
        "com.xunmeng.",
        "com.jingdong.",
        "com.jd.",
    )
    private val dialogLikeClassHints = listOf(
        "Dialog", "Popup", "BottomSheet", "HalfScreen", "Toast", "Menu",
    )

    fun evaluate(platform: AutomationPlatform, className: String?): ActivityAccessDecision {
        val name = className?.trim()?.takeIf { it.isNotEmpty() } ?: return ActivityAccessDecision.BLOCK
        val simple = name.substringAfterLast('.')
        return when (platform) {
            AutomationPlatform.WECHAT -> evaluateWeChat(name)
            AutomationPlatform.ALIPAY -> evaluateAlipay(name, simple)
            AutomationPlatform.MEITUAN -> evaluateMeituan(name, simple)
            AutomationPlatform.TAOBAO -> evaluateTaobao(name, simple)
            AutomationPlatform.DOUYIN -> evaluateDouyin(name, simple)
            AutomationPlatform.PINDUODUO -> evaluatePinduoduo(name, simple)
            AutomationPlatform.JD -> evaluateJd(name, simple)
        }
    }

    private fun evaluateWeChat(name: String): ActivityAccessDecision {
        if (name in wechatWhitelistUi || wechatWhitelistPrefixes.any { name.startsWith(it) }) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        return ActivityAccessDecision.BLOCK
    }

    private fun evaluateAlipay(name: String, simple: String): ActivityAccessDecision {
        if (name in alipayBlockedExact) return ActivityAccessDecision.BLOCK
        val hasDirectOverride = alipayDirectOverrideHints.any { name.contains(it, ignoreCase = true) }
        if (!hasDirectOverride && alipayBlockedHints.any { name.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.BLOCK
        }
        if (name in alipayDirectExact) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if (alipayDirectPrefixes.any { name.startsWith(it) }) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if (alipayDirectSimpleHints.any { simple.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        val baseContainer = name.substringBefore('$')
        if (baseContainer in alipayMainContainers &&
            !name.contains("\$Lite", ignoreCase = true) &&
            !name.contains("MiniApp", ignoreCase = true) &&
            !name.contains("TinyApp", ignoreCase = true)
        ) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        return ActivityAccessDecision.BLOCK
    }

    private fun evaluateMeituan(name: String, simple: String): ActivityAccessDecision {
        if (name in meituanDirectExact) return ActivityAccessDecision.ALLOW_DIRECT
        val isOrderList = simple.contains("OrderList", ignoreCase = true)
        if (meituanDirectPrefixes.any { name.startsWith(it) }) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if (!isOrderList && meituanDirectSimpleHints.any { simple.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if (meituanArmSimpleHints.any { simple.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.ARM_CHECKOUT_ONLY
        }
        if (meituanBlockedHints.any { name.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.BLOCK
        }
        if (name.startsWith("com.sankuai.eh.")) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if (meituanArmedExactSimple.any { simple.equals(it, ignoreCase = true) } ||
            meituanArmedContainerHints.any { name.contains(it, ignoreCase = true) }
        ) {
            return ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED
        }
        return ActivityAccessDecision.BLOCK
    }

    private fun evaluateTaobao(name: String, simple: String): ActivityAccessDecision {
        val isOrderList = simple.contains("OrderList", ignoreCase = true)
        val isTradeDetail = simple.contains("TradeDetail", ignoreCase = true)
        if (taobaoDirectPrefixes.any { name.startsWith(it) }) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if (!isOrderList && taobaoDirectSimpleHints.any { simple.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if (name.startsWith("com.taobao.android.purchase.") ||
            taobaoArmSimpleHints.any { simple.contains(it, ignoreCase = true) }
        ) {
            return ActivityAccessDecision.ARM_CHECKOUT_ONLY
        }
        if (name in taobaoBlockedExact ||
            (!isTradeDetail && simple.contains("DetailActivity", ignoreCase = true)) ||
            taobaoBlockedSimpleHints.any { simple.contains(it, ignoreCase = true) }
        ) {
            return ActivityAccessDecision.BLOCK
        }
        if (taobaoArmedContainerHints.any { name.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED
        }
        return ActivityAccessDecision.BLOCK
    }

    private fun evaluateDouyin(name: String, simple: String): ActivityAccessDecision {
        if (name in douyinDirectExact) return ActivityAccessDecision.ALLOW_DIRECT
        val isOrderList = simple.contains("OrderList", ignoreCase = true)
        val isTradeDetail = simple.contains("TradeDetail", ignoreCase = true) ||
            simple.contains("BillDetail", ignoreCase = true) ||
            simple.contains("WalletDetail", ignoreCase = true)
        if (douyinDirectPrefixes.any { name.startsWith(it) }) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if (!isOrderList && douyinDirectHints.any { name.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if (douyinArmSimpleHints.any { simple.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.ARM_CHECKOUT_ONLY
        }
        if (name in douyinBlockedExact ||
            (!isTradeDetail && simple.contains("DetailActivity", ignoreCase = true)) ||
            douyinBlockedSimpleHints.any { simple.contains(it, ignoreCase = true) }
        ) {
            return ActivityAccessDecision.BLOCK
        }
        if (douyinArmedContainerHints.any { name.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED
        }
        return ActivityAccessDecision.BLOCK
    }

    private fun evaluatePinduoduo(name: String, simple: String): ActivityAccessDecision {
        if (name in pinduoduoBlockedExact) return ActivityAccessDecision.BLOCK
        if (name in pinduoduoDirectExact) return ActivityAccessDecision.ALLOW_DIRECT
        val isOrderList = simple.contains("OrderList", ignoreCase = true)
        if (pinduoduoDirectPrefixes.any { name.startsWith(it) }) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if (!isOrderList && pinduoduoDirectSimpleHints.any { simple.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if (pinduoduoArmSimpleHints.any { simple.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.ARM_CHECKOUT_ONLY
        }
        if (pinduoduoBlockedSimpleHints.any { simple.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.BLOCK
        }
        if (pinduoduoArmedContainerHints.any { name.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED
        }
        return ActivityAccessDecision.BLOCK
    }

    private fun evaluateJd(name: String, simple: String): ActivityAccessDecision {
        if (name in jdBlockedExact) return ActivityAccessDecision.BLOCK
        if (name in jdDirectExact) return ActivityAccessDecision.ALLOW_DIRECT
        if (jdBlockedSimpleHints.any { simple.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.BLOCK
        }
        if (jdDirectPrefixes.any { name.startsWith(it) }) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if ((name.startsWith("com.jingdong.") || name.startsWith("com.jd.")) &&
            jdDirectSimpleHints.any { simple.contains(it, ignoreCase = true) }
        ) {
            return ActivityAccessDecision.ALLOW_DIRECT
        }
        if (jdArmSimpleHints.any { simple.contains(it, ignoreCase = true) }) {
            return ActivityAccessDecision.ARM_CHECKOUT_ONLY
        }
        if (jdArmedContainerHints.any { name.contains(it, ignoreCase = true) } ||
            jdArmedContainerPrefixes.any { name.startsWith(it) }
        ) {
            return ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED
        }
        return ActivityAccessDecision.BLOCK
    }

    fun shouldResetPostPaymentSessionOnBlock(platform: AutomationPlatform, className: String?): Boolean {
        if (platform != AutomationPlatform.MEITUAN) return true
        val name = className?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        return meituanSessionResetBlockedHints.any { name.contains(it, ignoreCase = true) }
    }

    fun isCheckoutEntryActivity(platform: AutomationPlatform, className: String?): Boolean {
        if (platform != AutomationPlatform.MEITUAN) return false
        val name = className?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return meituanArmSimpleHints.any { name.contains(it, ignoreCase = true) }
    }

    fun isWalletPaymentActivity(platform: AutomationPlatform, className: String?): Boolean {
        val name = className?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return when (platform) {
            AutomationPlatform.WECHAT -> {
                name.startsWith("com.tencent.kinda.") ||
                    name.contains("wallet", ignoreCase = true) ||
                    name.contains("offline", ignoreCase = true) ||
                    name in wechatWhitelistUi
            }
            AutomationPlatform.ALIPAY -> {
                name in alipayDirectExact ||
                    name.startsWith("com.alipay.android.msp.") ||
                    name.startsWith("com.alipay.android.app.flybird.") ||
                    name.startsWith("com.alipay.mobile.onsitepay") ||
                    name.startsWith("com.alipay.mobile.phonecashier.") ||
                    name.contains("Cashier", ignoreCase = true) ||
                    name.contains("PayResult", ignoreCase = true) ||
                    name.contains("NResPage", ignoreCase = true)
            }
            else -> false
        }
    }

    fun allowsScrollTrigger(platform: AutomationPlatform): Boolean =
        platform == AutomationPlatform.WECHAT || platform == AutomationPlatform.ALIPAY

    fun allowsScrollTrigger(platform: AutomationPlatform, className: String?): Boolean {
        if (allowsScrollTrigger(platform)) return true
        val name = className?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (evaluate(platform, name) != ActivityAccessDecision.ALLOW_DIRECT) return false
        return name in douyinDirectExact ||
            name in pinduoduoDirectExact ||
            name in jdDirectExact ||
            name.startsWith("com.xunmeng.pinduoduo.wallet.") ||
            name.startsWith("com.jingdong.common.web.") ||
            name.startsWith("com.jd.lib.bill.") ||
            name.contains("BillDetail", ignoreCase = true) ||
            name.contains("TradeDetail", ignoreCase = true) ||
            name.contains("PayDetail", ignoreCase = true) ||
            name.contains("WalletDetail", ignoreCase = true) ||
            name.contains("Voucher", ignoreCase = true) ||
            name.contains("Receipt", ignoreCase = true) ||
            name.contains("EHContainerActivity", ignoreCase = true) ||
            name.startsWith("com.sankuai.eh.")
    }

    fun earlyAbortMarkersFor(platform: AutomationPlatform): Set<String> = when (platform) {
        AutomationPlatform.WECHAT -> wechatEarlyAbortMarkers
        AutomationPlatform.ALIPAY -> alipayEarlyAbortMarkers
        AutomationPlatform.MEITUAN -> meituanEarlyAbortMarkers
        AutomationPlatform.TAOBAO,
        AutomationPlatform.DOUYIN,
        -> commerceEarlyAbortMarkers
        AutomationPlatform.JD -> jdEarlyAbortMarkers
        AutomationPlatform.PINDUODUO -> pinduoduoEarlyAbortMarkers
    }

    fun looksLikeNonPaymentScreen(platform: AutomationPlatform, lines: List<String>): Boolean {
        if (lines.isEmpty()) return false
        return when (platform) {
            AutomationPlatform.WECHAT -> {
                WeChatAccessibilityService.looksLikeWeChatChatOrHomeScreen(lines) ||
                    WeChatAccessibilityService.looksLikeWeChatBillListScreen(lines)
            }
            AutomationPlatform.ALIPAY -> {
                val hasNav = "首页" in lines && "理财" in lines && "消息" in lines && "我的" in lines
                val hasListAbort = lines.any { it in alipayEarlyAbortMarkers }
                val hasMessageFeed = "支付助手" in lines && lines.count { it.contains("查看详情") } >= 2
                val hasSingleAlipayDetail = lines.any {
                    it.contains("账单详情") ||
                        it.contains("支付宝交易号") ||
                        it.contains("付款方式") ||
                        it.contains("创建时间") ||
                        it.contains("支付成功") ||
                        it.contains("付款成功") ||
                        it.contains("交易成功") ||
                        it.contains("退款成功") ||
                        it.contains("已退款") ||
                        it.contains("退款完成") ||
                        it.contains("已全额退款") ||
                        it.contains("已部分退款") ||
                        it.contains("退款单号") ||
                        it.contains("退款至") ||
                        it.contains("退回至")
                }
                val hasBillListHeaderOnly = !hasSingleAlipayDetail && "全部账单" in lines
                hasNav || hasListAbort || hasMessageFeed || hasBillListHeaderOnly
            }
            AutomationPlatform.MEITUAN,
            AutomationPlatform.TAOBAO,
            AutomationPlatform.DOUYIN,
            AutomationPlatform.PINDUODUO,
            AutomationPlatform.JD,
            -> {
                val abortMarkers = earlyAbortMarkersFor(platform)
                if (lines.any { it in abortMarkers }) return true
                val hasBottomNav = ("首页" in lines && ("购物车" in lines || "消息" in lines) && ("我的淘宝" in lines || "我的" in lines)) ||
                    ("外卖" in lines && "首页" in lines && "我的" in lines) ||
                    ("推荐" in lines && "朋友" in lines && "消息" in lines && "我" in lines) ||
                    ("首页" in lines && "多多视频" in lines && "个人中心" in lines) ||
                    ("首页" in lines && "聊天" in lines && "个人中心" in lines)
                if (hasBottomNav) return true
                if (platform == AutomationPlatform.PINDUODUO) {
                    val cardActionCount = lines.count {
                        it == "查看详情" || it == "查看凭据" || it == "查看凭证" || it.contains("查看账单详情")
                    }
                    val isDuoduoPayFeed = ("我的账单" in lines && ("账户安全" in lines || "更多问题" in lines)) ||
                        lines.count { it == "多多支付凭证" } >= 2
                    if (cardActionCount >= 2 || isDuoduoPayFeed) return true
                }
                val singleDetailMarkers = setOf(
                    "订单详情", "账单详情", "交易详情", "账单明细", "支付详情",
                    "支付凭据", "支付凭证", "拼单成功", "支付流水号", "支付机构流水号",
                    "退款成功", "已退款", "退款完成", "已全额退款", "已部分退款",
                    "退款单号", "退款至", "退回至",
                    "订单信息", "商品费用", "交易单号", "支付单号", "订单编号",
                    "付款方式", "支付方式", "支付成功", "付款成功",
                    "买家已付款", "宝贝已付款", "下单成功", "买单成功", "购买成功",
                )
                val hasSingleDetailMarker = lines.any { line ->
                    singleDetailMarkers.any { marker -> line.contains(marker) }
                }
                if (!hasSingleDetailMarker) {
                    if (platform == AutomationPlatform.PINDUODUO) {
                        val hasNoticeHeader = lines.any { it == "付款通知" || it == "支付通知" || it == "交易通知" }
                        if (hasNoticeHeader) {
                            return true
                        }
                    }
                    val orderListTabs = setOf("待付款", "待发货", "待收货", "待评价", "退款/售后")
                    val tabCount = orderListTabs.count { it in lines }
                    val contextualListMarkers = setOf(
                        "全部订单", "我的订单", "全部账单", "交易记录", "多多钱包", "我的钱包", "美团借钱", "金融服务", "购物车",
                    )
                    if ("待付款" in lines || tabCount >= 2 || lines.any { it in contextualListMarkers }) {
                        return true
                    }
                }
                false
            }
        }
    }

    fun looksLikeActivityClassName(className: String): Boolean {
        if (className.startsWith("android.") || className.startsWith("androidx.")) return false
        val simple = className.substringAfterLast('.')
        if (dialogLikeClassHints.any { simple.contains(it, ignoreCase = true) }) return false
        if (simple.length <= 2) return false
        return allowedActivityPackagePrefixes.any { className.startsWith(it) }
    }
}
