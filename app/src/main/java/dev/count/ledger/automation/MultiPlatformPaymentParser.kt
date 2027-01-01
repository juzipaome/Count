package dev.count.ledger.automation

/**
 * Clean-room local payment and order parser for Alipay, Meituan, Taobao, Douyin, and Pinduoduo
 * accessibility snapshots, delegating WeChat Pay snapshots to [WeChatPaymentParser].
 *
 * Text normalization, split-currency healing, and card-tail masking reuse helpers from
 * [WeChatPaymentParser] (which carries MIT notices from moji-android and SmartLedger).
 */
object MultiPlatformPaymentParser {
    private val failedOrCancelledMarkers = listOf(
        "支付失败", "付款失败", "交易失败", "扣款失败", "交易关闭", "订单已关闭",
        "已取消", "订单已取消", "超时未支付", "支付超时",
        "退款失败", "退款关闭", "退款已关闭", "拒绝退款",
        "订单已过期", "支付已过期", "交易已过期", "付款已过期", "二维码已过期",
    )
    private val strictPendingOrCheckoutMarkers = listOf(
        "请输入支付密码", "输入支付密码", "使用支付密码", "确认付款", "确认支付",
        "立即付款", "立即支付", "去付款", "去支付", "等待付款", "等待买家付款",
        "待付款", "待支付", "待对方收款", "待确认收款",
        "提交订单", "确认订单", "剩余支付时间", "交易剩余时间", "确认交易",
    )
    private val upsellPendingMarkers = listOf(
        "指纹验证", "面容验证", "刷脸支付", "免密签约", "开通免密",
    )
    private val pendingOrCheckoutMarkers = strictPendingOrCheckoutMarkers + upsellPendingMarkers
    private val settledRefundMarkers = listOf(
        "退款成功", "已退款", "退款完成", "已全额退款", "已部分退款",
        "退款已到账",
        "已退回余额", "已退回余额宝", "已退回银行卡", "已退回零钱",
    )
    private val pendingRefundMarkers = listOf(
        "退款中", "退款处理中", "退款申请中", "退款受理中", "退款审核中",
        "售后处理中", "退款发起通知", "预计24小时内到账",
    )
    private val refundMarkers = settledRefundMarkers + pendingRefundMarkers + listOf(
        "退款金额", "退回金额", "实退金额", "退货退款", "退款详情", "售后详情",
        "退款单号", "退款时间", "退款至", "退回至", "扣款账单", "退款商品",
        "-退款", "退款-",
    )
    private val refundInflowSpecificMarkers = listOf(
        "退款至", "退回至", "退款单号", "退款交易号", "退款流水号",
        "退款时间", "退款进度", "退款商品", "扣款账单",
        "退款金额", "退回金额", "实退金额", "售后详情", "退货退款",
        "退款-", "-退款",
    )
    private val refundActualPaidLabels = listOf("实退金额", "实际退款", "退款金额", "退回金额")
    private val refundBenefitRow = Regex("""^(?:[\p{IsHan}]{0,8})?(?:红包|优惠券|代金券|消费券)(?:已?(?:返还|退回|退还))?[：: ]*(?:\+?\s*¥?\s*[\d,.]+元?)?$""")
    private val refundTradeIdLabels = listOf(
        "退款单号", "退款交易号", "退款流水号",
        "支付宝交易号", "交易单号", "支付单号", "支付流水号", "支付机构流水号",
        "商户单号", "商户订单号", "商家订单号", "订单编号", "订单号", "交易号", "流水号",
    )
    private val refundNoteLabels = listOf("退款商品", "退款原因", "退款说明", "商品说明", "备注")
    private val internalAccountMoveMarkers = listOf(
        "提现成功", "余额提现", "零钱提现", "提现至", "转出到银行卡",
        "余额充值", "零钱充值", "充值成功",
        "转入余额宝", "余额宝转出", "余额宝收益", "余利宝转入", "余利宝转出",
        "零钱通转入", "零钱通转出",
        "花呗还款", "借呗还款", "信用还款", "信用卡还款", "亲情卡额度", "亲情卡设置",
        "提现到银行卡", "钱包提现", "钱包充值",
    )
    private val strictNonPaymentListOrCardMarkers = listOf(
        "账单筛选", "收支分析", "收支统计", "收支明细", "月度账单", "账单统计", "搜索账单",
        "订单列表", "加入购物车", "选规格",
        "微信支付凭证", "支付助手", "消息中心", "支付消息", "动账通知",
        "发弹幕", "说点什么...", "蚂蚁森林", "蚂蚁庄园", "芭芭农场",
    )
    private val contextualNonPaymentMarkers = listOf(
        "全部账单", "全部订单", "我的订单", "交易记录", "购物车", "我的钱包", "美团借钱", "金融服务",
    )

    private val recommendationSectionMarkers = listOf(
        "猜你喜欢", "为你推荐", "为您推荐", "更多推荐", "大家都在买", "你可能还喜欢",
        "下单抽抽乐", "恭喜你，抽中",
        "好物推荐", "爆款推荐", "继续逛逛", "看看其他", "逛逛更多",
        "精选推荐", "热卖推荐", "附近好店", "推荐商品", "买了又买",
        "领神券", "领红包", "下单返现", "再逛逛", "更多好物", "继续看直播",
        "优惠推荐", "常见问题",
        "今日下单奖励", "下单奖励", "支付奖励", "限时奖励", "限时获得超低价",
    )
    private val exactRecommendationSectionMarkers = setOf(
        "支付奖", "美食特惠", "每日特惠", "超值特惠",
    )
    private val promoRedPacketBannerRegex = Regex("""^领\d+(?:\.\d+)?元?(?:福利|外卖|神券)?红包$""")
    private val estimatedArrivalRegex = Regex("""预计\s*[\d:：\-~至\s]{1,16}\s*送达""")
    private val meituanIntermediateDetailButtons = setOf("订单详情", "查看订单详情", "查看订单")
    private val meituanIntermediateProgressMarkers = listOf(
        "优先接单", "等待商家接单", "商家已接单", "商家正在备餐", "餐品制作中", "备餐中",
        "等待商家拣货", "商家拣货中", "正在拣货", "拣货完成",
        "等待骑手接单", "骑手已接单", "骑手正在赶往", "骑手已取餐",
        "等待配送", "正在配送", "配送中", "预计送达",
    )

    private val alipayHistoryDetailMarkers = listOf(
        "账单详情", "账单分类", "支付宝交易号", "商户订单号", "商家订单号",
        "创建时间", "收款方全称", "账单服务", "对此订单有疑问",
        "申请电子回单", "申请电子凭证", "往来记录", "商品说明",
    )
    private val alipayIncomeSettledAnchors = listOf(
        "支付宝交易号", "交易号", "创建时间", "收款方式",
    )
    internal val alipayExpenseCompletionMarkers = listOf(
        "支付成功", "付款成功", "交易成功", "已完成", "已支付", "已付款", "对方已收款", "转账成功",
        "交易完成", "支付完成", "扣款成功",
    )
    private val alipayIncomeCompletionMarkers = listOf(
        "交易成功", "已收款", "收款成功", "对方已转账", "已存入余额", "已转入", "已完成",
    )
    private val alipayImmediateCompletionMarkers = listOf(
        "支付成功", "付款成功", "交易成功", "转账成功", "付款完成", "支付完成", "扣款成功",
    )
    private val alipayOwnCardTransferTitles = setOf("本人银行卡互转", "转账到本人银行卡", "转账到本人银行卡成功")
    private val alipayTransferCompletionStatuses = setOf("转账成功", "交易成功", "已到账", "已完成", "转账到本人银行卡成功")
    private val alipayDebitCardEvidence = Regex(
        """[\p{IsHan}A-Za-z]{2,20}(?:银行(?:储蓄卡|借记卡|银行卡)?|储蓄卡|借记卡)\s*[(（]\s*(?:(?:\*{2,}|尾号)\s*)?\d{4}\s*[)）]""",
    )

    private val meituanPaidStatusMarkers = listOf(
        "已完成", "等待商家接单", "商家已接单", "商家正在备餐", "餐品制作中", "备餐中", "骑手已接单", "骑手已取餐", "正在配送", "配送中", "已送达",
        "待使用", "已使用", "已支付", "支付成功", "付款成功", "已取餐", "待自取",
        "等待商家拣货", "商家拣货中", "正在拣货", "拣货完成", "等待骑手接单",
        "骑手正在赶往", "等待配送", "预计送达",
    )
    private val taobaoPaidStatusMarkers = listOf(
        "买家已付款", "等待卖家发货", "卖家已发货", "交易成功", "已签收",
        "待收货", "已支付", "支付成功", "付款成功", "确认收货",
    )
    private val douyinPaidStatusMarkers = listOf(
        "已支付", "待发货", "已发货", "运输中", "已签收", "交易成功",
        "已完成", "支付成功", "付款成功", "团购券待使用", "待使用", "已使用",
    )
    private val pinduoduoPaidStatusMarkers = listOf(
        "拼单成功", "待发货", "待分享", "已发货", "运输中", "已签收", "交易成功",
        "已完成", "已支付", "已付款", "支付成功", "付款成功",
    )
    private val jdPaidStatusMarkers = listOf(
        "已支付", "待发货", "正在出库", "已发货", "运输中", "已签收", "交易成功",
        "已完成", "支付成功", "付款成功", "等待收货",
    )

    private val inProgressLiveOrderMarkers = listOf(
        "等待商家拣货", "商家拣货中", "正在拣货", "拣货完成", "等待商家接单", "商家已接单",
        "商家正在备餐", "餐品制作中", "备餐中", "等待骑手接单", "骑手已接单", "骑手正在赶往", "骑手已取餐",
        "等待配送", "正在配送", "配送中", "预计送达",
        "买家已付款", "等待卖家发货", "待发货", "已支付",
        "正在出库", "等待出库", "等待收货",
    )
    private val settledOldOrderMarkers = listOf(
        "已完成", "已送达", "已使用", "已签收", "确认收货", "交易成功",
    )

    private val meituanImmediateAnchors = listOf(
        "支付成功", "付款成功", "下单成功", "美团支付成功", "买单成功", "交易成功",
    )
    private val taobaoImmediateAnchors = listOf(
        "支付成功", "付款成功", "买家已付款", "宝贝已付款", "交易成功",
    )
    private val douyinImmediateAnchors = listOf(
        "支付成功", "付款成功", "交易成功", "购买成功", "下单成功", "支付完成",
    )
    private val pinduoduoImmediateAnchors = listOf(
        "支付成功", "付款成功", "拼单成功", "下单成功", "交易成功", "购买成功", "支付完成",
    )
    private val jdImmediateAnchors = listOf(
        "支付成功", "付款成功", "交易成功", "下单成功", "支付完成",
    )

    private val orderTotalLabels = listOf(
        "实付合计", "合计实付", "实付总额", "实际支付", "实际付款",
        "实付款", "实付金额", "支付金额", "付款金额", "共付", "合计", "总计", "共计",
    )
    internal val commerceActualPaidLabels = orderTotalLabels + listOf("实付", "京东支付")
    private val walletBillActualPaidLabels = commerceActualPaidLabels + "交易金额"
    private val alipayActualPaidLabels = listOf(
        "实付款", "实付金额", "实际付款", "实际支付", "付款金额", "支付金额", "转账金额", "实付",
    )
    private val alipayIncomeAmountLabels = listOf("收款金额", "到账金额", "转账金额", "交易金额")

    private val promoAmountNoiseKeywords = listOf(
        "支付红包", "领红包", "送红包", "消费券", "立减金", "优惠券",
        "抵扣", "返现", "免单", "最高", "有机会", "抽奖",
        "开通", "送您", "现金余额", "补贴金", "京豆", "奖励",
    )
    internal val consumerRedPacketDiscountKeywords = listOf(
        "消费红包", "通用红包", "实体店红包", "线下红包", "门店红包", "到店红包",
        "扫码红包", "碰一下红包", "天天红包", "超级红包", "平台红包", "店铺红包",
        "商家红包", "淘宝红包", "天猫红包", "专项红包", "限时红包", "立减红包",
        "余额宝红包", "花呗红包", "银行卡红包", "外卖红包", "神券红包",
        "美团红包", "抖音红包", "拼多多红包", "京东红包", "支付宝红包",
    )
    private val commerceExtraDiscountKeywords = listOf(
        "支付优惠", "配送费", "打包费", "运费", "餐盒费", "月售", "起送",
        "神券", "券后", "已省", "共省", "立省", "可省", "预计返",
        "随机立减", "蚂蚁积分", "积分抵扣", "店铺优惠", "平台优惠", "津贴", "满减",
    ) + promoAmountNoiseKeywords
    private val alipayExtraDiscountKeywords = listOf(
        "随机立减", "蚂蚁积分", "积分抵扣", "消费金", "红包抵扣",
    ) + promoAmountNoiseKeywords

    private val multiPlatformTradeIdLabels = listOf(
        "支付宝交易号", "交易单号", "交易订单号", "支付单号", "支付流水号", "支付机构流水号", "外部单号", "付款单号", "转账单号", "收款单号",
        "退款单号", "退款交易号", "退款流水号",
        "商户订单号", "商家订单号", "商户单号", "总订单编号", "订单编号", "订单号", "交易号", "流水号",
    )
    private val multiPlatformTimeLabels = listOf(
        "支付时间", "付款时间", "转账时间", "交易时间", "收款时间", "创建时间", "下单时间", "成交时间", "完成时间",
    )
    private val multiPlatformMetadataPrefixes = listOf(
        "支付宝交易号", "交易单号", "交易订单号", "支付单号", "支付流水号", "支付机构流水号", "外部单号", "付款单号", "转账单号", "收款单号",
        "退款单号", "退款交易号", "退款流水号",
        "商户订单号", "商家订单号", "商户单号", "总订单编号", "订单编号", "订单号", "交易号", "流水号",
        "支付时间", "付款时间", "转账时间", "交易时间", "收款时间", "创建时间", "下单时间", "成交时间", "完成时间",
        "下单平台", "消费场景",
        "退款时间", "到账时间", "受理时间",
        "付款方式", "支付方式", "收款方式", "扣款方式", "支付渠道", "收款账户",
        "退款方式", "退款至", "退回至", "退回方式", "退款去向", "退回账户", "退款账户",
        "退款进度", "处理进度", "退款商品", "扣款账单", "关联记录",
        "账单分类", "账单详情", "支付凭据", "支付凭证", "订单详情", "当前状态", "交易状态", "订单状态", "交易金额",
        "收单机构", "清算机构", "账单管理",
        "收款方全称", "收款方", "交易对方", "付款方", "商户全称", "商户名称", "商品说明", "标签和备注",
    )

    private val alipayPrimaryMerchantLabels = listOf(
        "收款方", "收款商户", "商户名称", "收款商家", "付款商家", "商家名称", "商户", "商家",
    )
    private val alipayMerchantLabels = alipayPrimaryMerchantLabels + "收款方全称"
    private val alipayIncomeMerchantLabels = listOf(
        "付款方", "付款人", "转账方", "收款方", "商户名称",
    )
    private val commerceMerchantLabels = listOf(
        "收款商户", "商户名称", "店铺名称", "商家名称", "收款商家", "付款商家", "交易对方", "店铺", "商户", "商家", "收款方",
    )
    private val noteLabels = listOf("付款备注", "转账说明", "收款备注", "商品说明", "备注")
    private val nonMerchantValuePrecedingLabels = setOf(
        "付款方式", "支付方式", "收款方式", "扣款方式", "支付渠道", "收款账户",
        "退款方式", "退款至", "退回至", "退回方式", "退款去向", "退回账户", "退款账户",
        "收单机构", "清算机构", "当前状态", "交易状态", "订单状态", "账单分类", "账单管理",
        "支付奖励", "退款进度", "退款商品", "配送地址", "收货地址", "收货信息", "联系地址",
    )

    private data class ExtractedMerchant(
        val value: String?,
        val fromNoteFallback: Boolean = false,
    )
    private val itemOrderLabels = listOf("商品订单", "商品名称", "购买商品", "订单商品", "商品详情", "商品信息", "订单详情", "服务详情", "商品费用")
    private val itemCountSummaryNoiseRegex = Regex("""^(?:共\s*\d+\s*(?:笔订单|件商品|件|项|种|份)|[xX×*]\s*\d+|\d+\s*件|[xX×*¥￥])$""")
    private val itemBareNumberNoiseRegex = Regex("""^[+＋\-−－]?(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d{1,2})?$""")
    private val itemSpecPortionNoiseRegex = Regex(
        """^\d+(?:\.\d+)?\s*(?:个|人份|份|杯|碗|串|盒|袋|瓶|罐|克|千克|毫升|升|斤|两|片|根|块|条|只|支|包|组|套|g|kg|ml|l|L)(?:$|[,，、\s/＋+（(].*)""",
    )

    private val promoAnchorNoiseMarkers = listOf("领券", "领取", "下单返", "返现", "抽奖", "满减")

    private val addressSectionHeaders = setOf("配送地址", "收货地址", "收货信息")
    private val addressSectionEndMarkers = setOf(
        "修改", "备注信息", "发票信息", "商品费用", "订单编号", "订单号", "订单信息",
        "联系商家", "致电商家", "极速退款", "修改订单", "查看更多", "实付", "实付款", "实付合计", "合计",
    )
    private val maskedPhoneOrContactRegex = Regex("""1[3-9]\d?\s*\*{2,4}\s*\d{2,4}|\((?:先生|女士)\)|（(?:先生|女士)）""")
    private val webViewImageNoiseRegex = Regex("""^(?:[A-Za-z0-9+/]{16,}={0,2}|[0-9a-fA-F]{16,})$""")
    private val orderDetailStatusNoiseRegex = Regex(
        """.*(?:预计.{0,20}送达|拣货|商家正在备餐|骑手正在赶往|等待商家接单|等待骑手接单|骑手已接单|骑手已取餐|餐品制作中).*|^规格[:：].*|^数量[:：].*|^不支持.*退货.*|.*(?:已隐藏|隐私保护).*""",
    )
    private val membershipBadgeNoiseRegex = Regex(
        """^(?:(?:普通|黄金|白金|黑金|黑钻|超级|神)会员(?:\s*[★☆⭐×xX*\d]+)?|[★☆⭐]+\s*[×xX*]\s*\d+)$""",
    )

    private val orderDetailNoiseWords = setOf(
        "订单信息", "配送地址", "收货地址", "收货信息", "备注信息", "未添加", "添加",
        "发票信息", "未申请发票", "申请开票", "商品费用", "收藏", "极速退款",
        "修改订单", "致电商家", "修改", "联系骑手", "再来一单", "申请售后",
        "查看物流", "已隐藏号码", "号码保护中",
    )

    private val genericNonMerchantWords = setOf(
        "支付宝", "支付宝支付", "支付成功", "付款成功", "交易成功", "转账成功", "下单成功",
        "买单成功", "买家已付款", "宝贝已付款", "购买成功", "已完成", "已支付",
        "交易完成", "支付完成", "扣款成功",
        "美团", "美团外卖", "美团支付", "淘宝", "淘宝网", "天猫", "抖音", "抖音支付", "抖音商城",
        "拼多多", "多多支付", "拼多多支付", "拼多多平台商户", "拼多多商城",
        "京东", "京东商城",
        "完成", "返回", "关闭", "确定", "取消", "返回商家", "返回商户", "返回首页", "回首页", "回到首页",
        "查看订单", "查看订单详情", "继续购物", "再来一单", "返回直播间", "找人代付", "去评价", "邀请好友拼单", "去分享", "去拼单",
        "查看物流", "修改地址", "联系商家", "联系客服", "分享给好友", "邀请好友",
        "账单详情", "交易详情", "账单明细", "支付详情", "支付凭据", "支付凭证", "订单详情", "当前状态", "交易状态", "订单状态", "拼单成功",
        "退款成功", "已退款", "退款完成", "已全额退款", "已部分退款", "全额退款", "部分退款",
        "退款金额", "申请金额", "退款处理中", "退款已受理", "退款详情", "售后详情",
        "全部账单", "全部订单", "我的订单", "交易记录", "我的钱包", "多多钱包", "美团借钱", "金融服务",
        "实付", "实付款", "实付金额", "实付合计", "合计实付", "实付总额", "付款金额", "支付金额", "交易金额", "合计", "总计", "共计",
        "付款方式", "支付方式", "收款方式", "支付时间", "付款时间", "创建时间", "下单时间",
        "退款至", "退回至", "退回方式", "退款去向", "退回账户", "退款账户",
        "退款时间", "到账时间", "受理时间",
        "退款进度", "退款商品", "扣款账单", "关联记录", "查看原账单", "查看原订单",
        "退款记录", "退款账单", "查看退款", "查看退款详情", "有退款",
        "下单平台", "消费场景", "美团App", "详情", "复制", "对该账单发起投诉",
        "支付优惠", "点击查看您的近期账单", "近期账单",
        "支付宝交易号", "交易号", "交易单号", "支付单号", "支付流水号", "支付机构流水号", "外部单号", "订单号", "订单编号", "商户订单号", "商家订单号",
        "退款单号", "退款交易号", "退款流水号",
        "余额", "余额宝", "零钱", "零钱通", "花呗", "借呗", "美团月付", "抖音月付", "抖音零钱", "多多钱包余额", "多多零钱",
        "美团余额", "微信支付", "京东支付", "京东钱包", "京东小金库", "白条", "银行卡", "储蓄卡", "信用卡",
        "账单服务", "对此订单有疑问", "申请电子回单", "申请电子交易凭证", "商品说明", "商品订单", "商品名称", "购买商品", "订单商品", "商品详情", "商品信息",
        "在此商户的交易", "对账单有疑问联系客服", "点击展开", "点击收起", "交易对方", "账单分类", "往来记录",
        "收单机构", "清算机构", "账单管理", "查看购物详情", "计入收支", "开关", "AA收款", "标签", "请选择", "为您推荐", "支付奖励",
        "更多", "查看更多", "更多信息", "常见问题", "progressBar", "加载中",
        "首页", "优先接单", "查看权益", "领取", "免配送费", "商家已接单", "等待配送", "备餐中", "配送中", "正在配送",
    ) + orderDetailNoiseWords

    private val standaloneChannelTokens = listOf(
        "支付宝余额", "余额宝", "花呗", "美团月付", "美团余额", "抖音月付", "抖音零钱",
        "多多钱包余额", "多多钱包", "多多零钱", "京东钱包", "京东小金库",
        "零钱通", "零钱", "微信支付", "支付宝", "余额",
    )

    fun parse(
        snapshot: WeChatCaptureSnapshot,
        allowHistoryDetail: Boolean = true,
    ): WeChatParseOutcome {
        val platform = AutomationPlatform.fromPackage(snapshot.packageName)
            ?: return WeChatParseOutcome.Ignored("unsupported_package")
        val healed = WeChatPaymentParser.healAndMaskLines(snapshot.lines)
        val lines = if (platform.isWallet) healed else truncateRecommendationSection(healed)
        val result = parseSnapshot(snapshot, allowHistoryDetail, platform, lines, fullHealedLines = healed)
        if (result !is WeChatParseOutcome.Accepted) return result
        // Only accepted payment pages qualify. The AI sees the lines before local amount filtering.
        val options = PaymentAmount.collect(lines)
        val draft = result.draft
        // Never replace a refund ID with the original payment ID.
        val primary = if (draft.transactionType == WeChatPaymentParser.TX_TYPE_REFUND) draft.tradeId
            else draft.platformTradeIds.singleOrNull() ?: draft.tradeId
        return result.copy(draft = draft.copy(tradeId = primary, amountOptions = options))
    }

    private fun parseSnapshot(
        snapshot: WeChatCaptureSnapshot,
        allowHistoryDetail: Boolean,
        platform: AutomationPlatform,
        healedLines: List<String>,
        fullHealedLines: List<String> = healedLines,
    ): WeChatParseOutcome {
        if (platform == AutomationPlatform.WECHAT) {
            return WeChatPaymentParser.parseNormalized(snapshot, allowHistoryDetail, healedLines)
        }
        val rawNormalizedLines = snapshot.lines
            .map(WeChatPaymentParser::normalizeLineWithoutMasking)
            .filter { it.isNotEmpty() }
        if (healedLines.isEmpty()) {
            return WeChatParseOutcome.Ignored("empty_snapshot")
        }

        if (AutomationWindowPolicy.looksLikeNonPaymentScreen(platform, healedLines) ||
            WeChatPaymentParser.looksLikeHistoryList(healedLines)
        ) {
            return WeChatParseOutcome.Ignored("non_payment_or_list")
        }

        val joined = healedLines.joinToString("\n")
        if (strictNonPaymentListOrCardMarkers.any { joined.contains(it) }) {
            return WeChatParseOutcome.Ignored("non_payment_or_list")
        }
        val allowMeituanLoanFooter = platform == AutomationPlatform.MEITUAN &&
            healedLines.any { it in meituanImmediateAnchors }
        val hasContextualNonPaymentMarker = contextualNonPaymentMarkers.any { marker ->
            joined.contains(marker) && !(marker == "美团借钱" && allowMeituanLoanFooter)
        }
        if (hasContextualNonPaymentMarker && !hasSingleDetailEvidence(healedLines, snapshot.rootClassName)) {
            return WeChatParseOutcome.Ignored("non_payment_or_list")
        }
        val hasFailedOrCancelled = failedOrCancelledMarkers.any { joined.contains(it) } ||
            ((joined.contains("已退回") || joined.contains("已退还")) && !joined.contains("退款")) ||
            hasStandaloneExpiredWithoutSuccess(healedLines, joined)
        if (hasFailedOrCancelled) {
            return WeChatParseOutcome.Ignored("failed_or_cancelled")
        }
        if (strictPendingOrCheckoutMarkers.any { joined.contains(it) } ||
            (upsellPendingMarkers.any { joined.contains(it) } && !hasExactImmediateSuccessHeader(healedLines))
        ) {
            return WeChatParseOutcome.Ignored("pending_or_checkout")
        }
        val isRefundedOriginalExpense = refundMarkers.any { joined.contains(it) } &&
            isRefundedOriginalExpenseBill(platform, healedLines, joined)
        if (refundMarkers.any { joined.contains(it) } && !isRefundedOriginalExpense) {
            return parseRefundDetail(
                platform = platform,
                lines = healedLines,
                rawNormalizedLines = rawNormalizedLines,
                joined = joined,
                capturedAtEpochMs = snapshot.capturedAtEpochMs,
                allowHistoryDetail = allowHistoryDetail,
            )
        }
        if (internalAccountMoveMarkers.any { joined.contains(it) }) {
            return WeChatParseOutcome.Ignored("internal_account_transfer")
        }

        return when (platform) {
            AutomationPlatform.ALIPAY -> parseAlipay(
                lines = healedLines,
                rawNormalizedLines = rawNormalizedLines,
                joined = joined,
                capturedAtEpochMs = snapshot.capturedAtEpochMs,
                allowHistoryDetail = allowHistoryDetail,
                isRefundedOriginalExpense = isRefundedOriginalExpense,
            )
            AutomationPlatform.MEITUAN,
            AutomationPlatform.TAOBAO,
            AutomationPlatform.DOUYIN,
            AutomationPlatform.PINDUODUO,
            AutomationPlatform.JD,
            -> parseCommerce(
                platform = platform,
                lines = healedLines,
                fullHealedLines = fullHealedLines,
                rawNormalizedLines = rawNormalizedLines,
                joined = joined,
                snapshot = snapshot,
                allowHistoryDetail = allowHistoryDetail,
                isRefundedOriginalExpense = isRefundedOriginalExpense,
            )
            AutomationPlatform.WECHAT -> WeChatPaymentParser.parseNormalized(snapshot, allowHistoryDetail, healedLines)
        }
    }

    private fun hasExactImmediateSuccessHeader(lines: List<String>): Boolean {
        val exactHeaders = setOf(
            "支付成功", "付款成功", "交易成功", "转账成功", "拼单成功", "下单成功",
            "美团支付成功", "买单成功", "买家已付款", "宝贝已付款", "购买成功",
            "付款完成", "支付完成",
        )
        return lines.any { it in exactHeaders }
    }

    private fun hasStandaloneExpiredWithoutSuccess(lines: List<String>, joined: String): Boolean {
        val settledPaymentMarkers = listOf("支付成功", "付款成功", "交易成功", "交易完成", "支付完成", "已完成")
        if (settledPaymentMarkers.any { joined.contains(it) }) return false
        return lines.any { line ->
            line == "已过期" ||
                line.startsWith("当前状态：已过期") ||
                line.startsWith("当前状态:已过期") ||
                line.startsWith("交易状态：已过期") ||
                line.startsWith("交易状态:已过期") ||
                line.startsWith("订单状态：已过期") ||
                line.startsWith("订单状态:已过期")
        }
    }

    private fun hasSingleDetailEvidence(lines: List<String>, rootClassName: String?): Boolean {
        if (rootClassName?.contains("OrderDetail", ignoreCase = true) == true ||
            rootClassName?.contains("BillDetail", ignoreCase = true) == true ||
            rootClassName?.contains("TradeDetail", ignoreCase = true) == true
        ) {
            return true
        }
        val detailEvidenceMarkers = listOf(
            "账单详情", "交易详情", "账单明细", "支付详情", "订单详情",
            "支付凭据", "支付凭证", "支付流水号", "支付机构流水号",
            "退款单号", "退款交易号", "退款流水号", "退款至", "退回至", "退款时间",
            "交易单号", "支付单号", "商户单号", "商户订单号", "支付宝交易号", "订单编号",
        )
        return lines.any { line -> detailEvidenceMarkers.any { marker -> line.contains(marker) } }
    }

    private fun isWebViewImageNoise(text: String): Boolean {
        if (text.length < 16 || text.any { it in '\u4e00'..'\u9fff' }) return false
        if (!webViewImageNoiseRegex.matches(text)) return false
        val hasBase64Punct = text.contains('+') || text.contains('/') || text.endsWith('=')
        val isLongHex = text.length >= 24 && text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        val isMixedAlphaNum = text.any(Char::isLetter) && text.any(Char::isDigit)
        return hasBase64Punct || isLongHex || isMixedAlphaNum
    }

    fun extractCheckoutAmountHintMinor(platform: AutomationPlatform, rawLines: List<String>): Long? {
        if (platform == AutomationPlatform.WECHAT) return null
        val healedAll = WeChatPaymentParser.healAndMaskLines(rawLines)
        if (healedAll.isEmpty()) return null
        val lines = if (!platform.isWallet) truncateRecommendationSection(healedAll) else healedAll
        if (lines.isEmpty()) return null
        if (AutomationWindowPolicy.looksLikeNonPaymentScreen(platform, lines) ||
            WeChatPaymentParser.looksLikeHistoryList(lines)
        ) {
            return null
        }
        val joined = lines.joinToString("\n")
        if (refundMarkers.any { joined.contains(it) } ||
            failedOrCancelledMarkers.any { joined.contains(it) } ||
            internalAccountMoveMarkers.any { joined.contains(it) }
        ) {
            return null
        }
        val looksLikeCheckout = pendingOrCheckoutMarkers.any { joined.contains(it) } ||
            (!platform.isWallet && joined.contains("支付方式"))
        if (!looksLikeCheckout) return null

        val extraDiscount = if (platform == AutomationPlatform.ALIPAY) alipayExtraDiscountKeywords else commerceExtraDiscountKeywords
        val (amountMinor, status) = WeChatPaymentParser.extractAmount(
            lines = lines,
            allowNegativeExpense = false,
            allowPositiveIncome = false,
            customActualPaidLabels = if (platform == AutomationPlatform.ALIPAY) alipayActualPaidLabels else commerceActualPaidLabels,
            extraDiscountKeywords = extraDiscount,
            extraMetadataPrefixes = multiPlatformMetadataPrefixes,
            redPacketDiscountKeywords = consumerRedPacketDiscountKeywords,
        )
        return amountMinor?.takeIf { status == AmountExtractionStatus.EXACT && it > 0L }
    }

    fun extractStoreNameFromOrderDetail(platform: AutomationPlatform, rawLines: List<String>): String? {
        if (platform == AutomationPlatform.WECHAT) return null
        val healedAll = WeChatPaymentParser.healAndMaskLines(rawLines)
        if (healedAll.isEmpty()) return null
        val lines = if (!platform.isWallet) truncateRecommendationSection(healedAll) else healedAll
        val sanitized = stripPrivateAddressLines(lines)
        return extractOrderDetailStoreCandidate(sanitized)
    }

    private fun stripPrivateAddressLines(lines: List<String>): List<String> {
        val result = ArrayList<String>(lines.size)
        var skipBudget = 0
        for (i in lines.indices) {
            val line = lines[i]
            if (line in addressSectionHeaders) {
                skipBudget = 3
                continue
            }
            if (skipBudget > 0) {
                if (line in addressSectionEndMarkers ||
                    isMetadataLine(line) ||
                    WeChatPaymentParser.currencyAmountRegex.containsMatchIn(line) ||
                    WeChatPaymentParser.yuanAmountRegex.containsMatchIn(line)
                ) {
                    skipBudget = 0
                } else {
                    skipBudget--
                    continue
                }
            }
            if (maskedPhoneOrContactRegex.containsMatchIn(line)) continue
            val prev = lines.getOrNull(i - 1)
            val precededByTradeIdLabel = prev != null && multiPlatformTradeIdLabels.any { prev.startsWith(it) }
            if (!precededByTradeIdLabel && isWebViewImageNoise(line)) continue
            result += line
        }
        return result
    }

    private fun truncateRecommendationSection(lines: List<String>): List<String> {
        for (i in lines.indices) {
            val line = lines[i]
            val isExplicitPaidOrAnchor = commerceActualPaidLabels.any { line.startsWith(it) } ||
                line == "支付成功" || line == "付款成功" || line == "交易成功" ||
                line == "拼单成功" || line == "买家已付款" || line == "宝贝已付款" || line == "下单成功" ||
                line == "买单成功" || line == "购买成功"
            if (isExplicitPaidOrAnchor) continue
            if (line in exactRecommendationSectionMarkers ||
                recommendationSectionMarkers.any { marker -> line == marker || (line.length <= 24 && line.contains(marker)) }
            ) {
                return lines.subList(0, i)
            }
        }
        return lines
    }

    private fun isRefundedOriginalExpenseBill(
        platform: AutomationPlatform,
        lines: List<String>,
        joined: String,
    ): Boolean {
        val extraDiscount = if (platform == AutomationPlatform.ALIPAY) alipayExtraDiscountKeywords else commerceExtraDiscountKeywords
        val paidLabels = if (platform == AutomationPlatform.ALIPAY) alipayActualPaidLabels else commerceActualPaidLabels
        val discountIndices = WeChatPaymentParser.discountValueLineIndices(
            lines = lines,
            extraDiscountKeywords = extraDiscount,
            customActualPaidLabels = paidLabels,
            extraMetadataPrefixes = multiPlatformMetadataPrefixes,
        )
        val hasPositiveHeader = lines.withIndex().any { (idx, line) ->
            idx !in discountIndices &&
                !WeChatPaymentParser.isDiscountLine(line) &&
                !isMetadataLine(line) &&
                WeChatPaymentParser.positiveIncomeHeaderRegex.matches(line)
        }
        if (hasPositiveHeader) return false
        val hasNegativeHeader = lines.withIndex().any { (idx, line) ->
            idx !in discountIndices &&
                !WeChatPaymentParser.isDiscountLine(line) &&
                !isMetadataLine(line) &&
                WeChatPaymentParser.negativeHeaderAmountRegex.matches(line)
        }
        if (hasNegativeHeader) return true
        val hasOriginalBillTitle = lines.any {
            it.contains("支付凭据") || it.contains("支付凭证") ||
                it.contains("账单详情") || it.contains("交易详情") || it.contains("账单明细")
        }
        val hasOriginalPaymentAttr = joined.contains("付款方式") || joined.contains("支付方式") ||
            joined.contains("扣款方式") || joined.contains("付款金额") ||
            joined.contains("支付金额") || joined.contains("实付金额") || joined.contains("实付款")
        val hasRefundInflowSignal = refundInflowSpecificMarkers.any { joined.contains(it) }
        return hasOriginalBillTitle && hasOriginalPaymentAttr && !hasRefundInflowSignal
    }

    // Benefit returns below the refund status are separate from the cash refund.
    private fun refundPaymentLines(lines: List<String>): List<String> {
        val status = lines.indexOfFirst { line -> settledRefundMarkers.any { line.contains(it) } }
        if (status < 0) return lines
        var skipValue = false
        return lines.filterIndexed { index, line ->
            if (index <= status) return@filterIndexed true
            if (skipValue && !line.startsWith("-") && WeChatPaymentParser.amountLineNoiseRegex.matches(line)) {
                return@filterIndexed false
            }
            val benefit = refundBenefitRow.matches(line)
            skipValue = benefit && line.none(Char::isDigit)
            !benefit
        }
    }

    private fun parseRefundDetail(
        platform: AutomationPlatform,
        lines: List<String>,
        rawNormalizedLines: List<String>,
        joined: String,
        capturedAtEpochMs: Long,
        allowHistoryDetail: Boolean,
    ): WeChatParseOutcome {
        val sanitizedLines = if (platform == AutomationPlatform.ALIPAY) refundPaymentLines(lines)
            else if (platform.isWallet) lines else stripPrivateAddressLines(lines)
        val sanitizedJoined = sanitizedLines.joinToString("\n")
        val extraDiscount = if (platform == AutomationPlatform.ALIPAY) alipayExtraDiscountKeywords else commerceExtraDiscountKeywords
        val discountIndices = WeChatPaymentParser.discountValueLineIndices(
            lines = sanitizedLines,
            extraDiscountKeywords = extraDiscount,
            customActualPaidLabels = refundActualPaidLabels,
            extraMetadataPrefixes = multiPlatformMetadataPrefixes,
        )
        val hasPositiveHeader = sanitizedLines.withIndex().any { (idx, line) ->
            idx !in discountIndices &&
                !WeChatPaymentParser.isDiscountLine(line) &&
                !isMetadataLine(line) &&
                WeChatPaymentParser.positiveIncomeHeaderRegex.matches(line)
        }
        val hasNegativeHeader = sanitizedLines.withIndex().any { (idx, line) ->
            idx !in discountIndices &&
                !WeChatPaymentParser.isDiscountLine(line) &&
                !isMetadataLine(line) &&
                WeChatPaymentParser.negativeHeaderAmountRegex.matches(line)
        }
        if (hasNegativeHeader) {
            return WeChatParseOutcome.Ignored("refund_not_expense")
        }
        val hasSettledRefund = settledRefundMarkers.any { sanitizedJoined.contains(it) } ||
            (sanitizedJoined.contains("退款") && (sanitizedJoined.contains("已退回") || sanitizedJoined.contains("已退还")))
        val hasBillTitle = sanitizedLines.any {
            it.contains("账单详情") || it.contains("交易详情") || it.contains("账单明细") ||
                it.contains("支付详情") || it.contains("支付凭据") || it.contains("支付凭证") ||
                it.contains("退款详情")
        }
        val hasRefundMeta = sanitizedJoined.contains("退款单号") || sanitizedJoined.contains("退款时间") ||
            sanitizedJoined.contains("退款方式") ||
            sanitizedJoined.contains("退款至") || sanitizedJoined.contains("退回至") ||
            sanitizedJoined.contains("交易单号") || sanitizedJoined.contains("支付宝交易号") ||
            sanitizedJoined.contains("退回余额")
        val hasRefundDetailStructure = hasBillTitle ||
            (hasRefundMeta && (
                hasPositiveHeader ||
                    sanitizedJoined.contains("退款金额") ||
                    sanitizedJoined.contains("退款方式") ||
                    sanitizedJoined.contains("关联记录")
                ))
        if (!hasSettledRefund || !hasRefundDetailStructure) {
            return WeChatParseOutcome.Ignored("refund_not_expense")
        }
        if (!allowHistoryDetail) {
            return WeChatParseOutcome.Ignored("history_detail_disabled")
        }

        val (amountMinor, amountStatus) = WeChatPaymentParser.extractAmount(
            lines = sanitizedLines,
            allowNegativeExpense = false,
            allowPositiveIncome = true,
            customActualPaidLabels = refundActualPaidLabels,
            extraDiscountKeywords = if (platform == AutomationPlatform.ALIPAY) alipayExtraDiscountKeywords else commerceExtraDiscountKeywords,
            extraMetadataPrefixes = multiPlatformMetadataPrefixes,
        )
        if (amountStatus == AmountExtractionStatus.MISSING) {
            return WeChatParseOutcome.Ignored("awaiting_bill_amount")
        }
        val rawMerchant = extractMerchant(
            lines = sanitizedLines,
            labels = if (platform == AutomationPlatform.ALIPAY) alipayMerchantLabels else commerceMerchantLabels + alipayMerchantLabels,
            isHistoryDetail = true,
            txType = WeChatPaymentParser.TX_TYPE_REFUND,
            completionPool = settledRefundMarkers,
            extraDiscountKeywords = extraDiscount,
        )
        val merchant = rawMerchant.value?.let(WeChatPaymentParser::stripRefundMerchantPrefix)
        val strictRefundId = WeChatPaymentParser.extractTradeId(
            sanitizedLines,
            labels = WeChatPaymentParser.strictRefundPrimaryIdLabels,
        )
        val platformAliasRefundId = if (strictRefundId == null) {
            WeChatPaymentParser.extractTradeId(
                sanitizedLines,
                labels = WeChatPaymentParser.refundAliasIdentityLabels,
            )
        } else {
            null
        }
        val tradeId = strictRefundId
            ?: platformAliasRefundId
            ?: WeChatPaymentParser.extractTradeId(sanitizedLines, labels = refundTradeIdLabels)
        val tradeIdIsPrimaryRefundId = strictRefundId != null
        val tradeIdIsFallbackMerchantAlias = strictRefundId == null && platformAliasRefundId == null && tradeId != null
        val secondaryTradeIds = WeChatPaymentParser.extractAllTradeIds(
            lines = sanitizedLines,
            labels = WeChatPaymentParser.refundAliasIdentityLabels,
        ).filter { it != tradeId }
        val fallbackAliasTradeIds = WeChatPaymentParser.extractAllTradeIds(
            lines = sanitizedLines,
            labels = WeChatPaymentParser.refundFallbackAliasLabels,
        )
        val platformTradeIds = WeChatPaymentParser.extractAllTradeIds(
            lines = sanitizedLines,
            labels = WeChatPaymentParser.strictPlatformTradeIdLabels,
        )
        val merchantOrderNos = WeChatPaymentParser.extractAllTradeIds(
            lines = sanitizedLines,
            labels = WeChatPaymentParser.refundFallbackAliasLabels,
        )
        val occurredTime = WeChatPaymentParser.extractOccurredAtDetailed(
            lines = sanitizedLines,
            capturedAtEpochMs = capturedAtEpochMs,
            labels = WeChatPaymentParser.strictRefundTimeLabels,
            requireMatchedLabel = true,
        )
        val paymentHint = extractPlatformPaymentMethodHint(sanitizedLines)
        val cardTail4 = WeChatPaymentParser.extractEphemeralCardTail4(rawNormalizedLines, paymentHint)
        val extractedNote = extractNote(sanitizedLines, labels = refundNoteLabels)
        val fallbackNote = if (extractedNote == null) merchant?.let { "退款-$it" } else null
        val note = extractedNote ?: fallbackNote
        val noteAutoGenerated = fallbackNote != null
        val evidence = WeChatPaymentParser.buildEvidenceLines(sanitizedLines)
        val summary = WeChatPaymentParser.buildRawSummary(
            merchant = merchant,
            amountMinor = amountMinor,
            amountStatus = amountStatus,
            evidence = evidence,
            pageType = WeChatPaymentParser.PAGE_HISTORY_DETAIL,
            transactionType = WeChatPaymentParser.TX_TYPE_REFUND,
            platformLabel = platform.shortName,
        )
        return WeChatParseOutcome.Accepted(
            WeChatParsedDraft(
                amountMinor = amountMinor,
                amountStatus = amountStatus,
                merchant = merchant,
                occurredAtEpochMs = occurredTime.epochMs,
                timeEvidenced = occurredTime.evidenced,
                tradeId = tradeId,
                rawSummary = summary,
                evidenceLines = evidence,
                paymentChannelHint = paymentHint,
                ephemeralCardTail4 = cardTail4,
                pageType = WeChatPaymentParser.PAGE_HISTORY_DETAIL,
                transactionType = WeChatPaymentParser.TX_TYPE_REFUND,
                note = note,
                sceneTag = "退款",
                noteAutoGenerated = noteAutoGenerated,
                secondaryTradeIds = secondaryTradeIds,
                tradeIdIsPrimaryRefundId = tradeIdIsPrimaryRefundId,
                fallbackAliasTradeIds = fallbackAliasTradeIds,
                tradeIdIsFallbackMerchantAlias = tradeIdIsFallbackMerchantAlias,
                platformTradeIds = platformTradeIds,
                merchantOrderNos = merchantOrderNos,
                timeHasSeconds = occurredTime.hasSeconds,
                matchedTimeLabel = occurredTime.matchedLabel,
            ),
        )
    }

    private fun parseAlipay(
        lines: List<String>,
        rawNormalizedLines: List<String>,
        joined: String,
        capturedAtEpochMs: Long,
        allowHistoryDetail: Boolean,
        isRefundedOriginalExpense: Boolean = false,
    ): WeChatParseOutcome {
        val isHistoryDetail = alipayHistoryDetailMarkers.any { joined.contains(it) }
        if (lines.any { it in alipayOwnCardTransferTitles }) {
            if (isHistoryDetail && !allowHistoryDetail) {
                return WeChatParseOutcome.Ignored("history_detail_disabled")
            }
            return parseAlipayOwnCardTransfer(lines, rawNormalizedLines, capturedAtEpochMs, isHistoryDetail)
        }
        val alipayAnalysis = WeChatPaymentParser.analyzeDiscountAndPaymentLines(
            lines = lines,
            extraDiscountKeywords = alipayExtraDiscountKeywords,
            customActualPaidLabels = alipayActualPaidLabels,
            extraMetadataPrefixes = multiPlatformMetadataPrefixes,
            redPacketDiscountKeywords = consumerRedPacketDiscountKeywords,
        )
        val discountIndices = alipayAnalysis.skipIndices
        val hasPositiveHeader = lines.withIndex().any { (idx, line) ->
            idx !in discountIndices &&
                !WeChatPaymentParser.isDiscountLine(line) &&
                !isMetadataLine(line) &&
                (WeChatPaymentParser.positiveIncomeHeaderRegex.matches(line) ||
                    WeChatPaymentParser.incomeSummaryHeaderRegex.matches(line))
        }
        val hasNegativeHeader = lines.withIndex().any { (idx, line) ->
            idx !in discountIndices &&
                !WeChatPaymentParser.isDiscountLine(line) &&
                !isMetadataLine(line) &&
                (WeChatPaymentParser.negativeHeaderAmountRegex.matches(line) ||
                    WeChatPaymentParser.expenseSummaryHeaderRegex.matches(line))
        }
        val hasExplicitExpensePaid = WeChatPaymentParser.hasExplicitExpensePaidEvidence(
            lines = lines,
            extraDiscountKeywords = alipayExtraDiscountKeywords,
            extraMetadataPrefixes = multiPlatformMetadataPrefixes,
        )
        val hasExpenseChannelOnly = WeChatPaymentParser.hasExpensePaymentChannelWithoutIncomeMarkers(lines) &&
            alipayAnalysis.currencyHeaderIndices.isNotEmpty()

        if (isHistoryDetail) {
            if (!allowHistoryDetail) {
                return WeChatParseOutcome.Ignored("history_detail_disabled")
            }
            if (isXiaohebaoTransfer(lines, joined)) {
                val isWithdraw = (hasPositiveHeader && !hasNegativeHeader) ||
                    ((joined.contains("小荷包转出") || joined.contains("从支付宝小荷包转出")) && !joined.contains("付款方式"))
                val (amountMinor, amountStatus) = WeChatPaymentParser.extractAmount(
                    lines = lines,
                    allowNegativeExpense = !isWithdraw,
                    allowPositiveIncome = isWithdraw,
                    customActualPaidLabels = alipayActualPaidLabels,
                    extraDiscountKeywords = alipayExtraDiscountKeywords,
                    extraMetadataPrefixes = multiPlatformMetadataPrefixes,
                    redPacketDiscountKeywords = if (isWithdraw) emptyList() else consumerRedPacketDiscountKeywords,
                )
                val xiaohebaoHint = extractXiaohebaoHint(lines) ?: "支付宝小荷包"
                val channelHint = extractPlatformPaymentMethodHint(lines)
                val note = extractNote(lines, labels = listOf("理由") + noteLabels)
                return buildAcceptedDraft(
                    platform = AutomationPlatform.ALIPAY,
                    lines = lines,
                    rawNormalizedLines = rawNormalizedLines,
                    capturedAtEpochMs = capturedAtEpochMs,
                    pageType = WeChatPaymentParser.PAGE_HISTORY_DETAIL,
                    txType = AutomationDraftPayload.TX_TYPE_TRANSFER,
                    amountMinor = amountMinor,
                    amountStatus = amountStatus,
                    merchant = xiaohebaoHint,
                    sceneTag = "小荷包",
                    noteOverride = note,
                    paymentChannelHintOverride = if (isWithdraw) xiaohebaoHint else channelHint,
                    transferToAccountHint = if (isWithdraw) channelHint else xiaohebaoHint,
                    confirmedInternalTransfer = hasPositiveHeader != hasNegativeHeader && isWithdraw == hasPositiveHeader &&
                        channelHint != null && !channelHint.contains("小荷包") &&
                        lines.any { line ->
                            val label = if (isWithdraw) "收款方式" else "付款方式"
                            line == label || line.startsWith("$label:") || line.startsWith("$label：")
                        } &&
                        WeChatPaymentParser.hasTransferStatus(
                            lines, alipayTransferCompletionStatuses + setOf("自动扣款成功", "转入成功", "转出成功"),
                        ) && !hasAlipayUnsettledTransferStatus(joined),
                )
            }
            val isIncome = hasPositiveHeader && !hasNegativeHeader && !hasExplicitExpensePaid && !hasExpenseChannelOnly
            if (isIncome) {
                val hasIncomeCompletion = alipayIncomeCompletionMarkers.any { joined.contains(it) } ||
                    (hasPositiveHeader && alipayIncomeSettledAnchors.any { joined.contains(it) })
                if (!hasIncomeCompletion) {
                    return WeChatParseOutcome.Ignored("missing_completion_anchor")
                }
                val (amountMinor, amountStatus) = WeChatPaymentParser.extractAmount(
                    lines = lines,
                    allowNegativeExpense = false,
                    allowPositiveIncome = true,
                    customActualPaidLabels = alipayIncomeAmountLabels,
                    extraDiscountKeywords = emptyList(),
                    extraMetadataPrefixes = multiPlatformMetadataPrefixes,
                    redPacketDiscountKeywords = emptyList(),
                )
                val merchant = extractMerchant(
                    lines = lines,
                    labels = alipayIncomeMerchantLabels,
                    isHistoryDetail = true,
                    txType = WeChatPaymentParser.TX_TYPE_INCOME,
                    completionPool = alipayIncomeCompletionMarkers,
                    extraDiscountKeywords = emptyList(),
                    redPacketDiscountKeywords = emptyList(),
                )
                return buildAcceptedDraft(
                    platform = AutomationPlatform.ALIPAY,
                    lines = lines,
                    rawNormalizedLines = rawNormalizedLines,
                    capturedAtEpochMs = capturedAtEpochMs,
                    pageType = WeChatPaymentParser.PAGE_HISTORY_DETAIL,
                    txType = WeChatPaymentParser.TX_TYPE_INCOME,
                    amountMinor = amountMinor,
                    amountStatus = amountStatus,
                    merchant = merchant.value,
                    merchantFromNoteFallback = merchant.fromNoteFallback,
                    sceneTag = if (joined.contains("转账")) "转账" else null,
                )
            }

            val hasExpenseCompletion = alipayExpenseCompletionMarkers.any { joined.contains(it) } ||
                hasNegativeHeader ||
                isRefundedOriginalExpense
            if (!hasExpenseCompletion) {
                return WeChatParseOutcome.Ignored("missing_completion_anchor")
            }
            val (amountMinor, amountStatus) = WeChatPaymentParser.extractAmount(
                lines = lines,
                allowNegativeExpense = true,
                allowPositiveIncome = hasPositiveHeader && hasNegativeHeader,
                customActualPaidLabels = alipayActualPaidLabels,
                extraDiscountKeywords = alipayExtraDiscountKeywords,
                extraMetadataPrefixes = multiPlatformMetadataPrefixes,
                redPacketDiscountKeywords = consumerRedPacketDiscountKeywords,
            )
            val merchant = extractMerchant(
                lines = lines,
                labels = alipayPrimaryMerchantLabels,
                isHistoryDetail = true,
                txType = WeChatPaymentParser.TX_TYPE_EXPENSE,
                completionPool = alipayExpenseCompletionMarkers,
                fallbackLabels = listOf("收款方全称", "商品说明"),
                extraDiscountKeywords = alipayExtraDiscountKeywords,
                redPacketDiscountKeywords = consumerRedPacketDiscountKeywords,
            )
            return buildAcceptedDraft(
                platform = AutomationPlatform.ALIPAY,
                lines = lines,
                rawNormalizedLines = rawNormalizedLines,
                capturedAtEpochMs = capturedAtEpochMs,
                pageType = WeChatPaymentParser.PAGE_HISTORY_DETAIL,
                txType = WeChatPaymentParser.TX_TYPE_EXPENSE,
                discountIndices = discountIndices,
                amountMinor = amountMinor,
                amountStatus = amountStatus,
                merchant = merchant.value,
                merchantFromNoteFallback = merchant.fromNoteFallback,
                sceneTag = if (joined.contains("转账")) "转账" else null,
            )
        }

        if (!hasValidCompletionAnchor(lines, alipayImmediateCompletionMarkers)) {
            return WeChatParseOutcome.Ignored("missing_completion_anchor")
        }
        val (amountMinor, amountStatus) = WeChatPaymentParser.extractAmount(
            lines = lines,
            allowNegativeExpense = false,
            allowPositiveIncome = false,
            customActualPaidLabels = alipayActualPaidLabels,
            extraDiscountKeywords = alipayExtraDiscountKeywords,
            extraMetadataPrefixes = multiPlatformMetadataPrefixes,
            redPacketDiscountKeywords = consumerRedPacketDiscountKeywords,
        )
        val merchant = extractMerchant(
            lines = lines,
            labels = alipayMerchantLabels,
            isHistoryDetail = false,
            txType = WeChatPaymentParser.TX_TYPE_EXPENSE,
            completionPool = alipayImmediateCompletionMarkers,
            extraDiscountKeywords = alipayExtraDiscountKeywords,
            redPacketDiscountKeywords = consumerRedPacketDiscountKeywords,
        )
        return buildAcceptedDraft(
            platform = AutomationPlatform.ALIPAY,
            lines = lines,
            rawNormalizedLines = rawNormalizedLines,
            capturedAtEpochMs = capturedAtEpochMs,
            pageType = WeChatPaymentParser.PAGE_PAYMENT_SUCCESS,
            txType = WeChatPaymentParser.TX_TYPE_EXPENSE,
            discountIndices = discountIndices,
            amountMinor = amountMinor,
            amountStatus = amountStatus,
            merchant = merchant.value,
            merchantFromNoteFallback = merchant.fromNoteFallback,
            sceneTag = if (joined.contains("转账")) "转账" else null,
        )
    }

    private fun parseCommerce(
        platform: AutomationPlatform,
        lines: List<String>,
        fullHealedLines: List<String>,
        rawNormalizedLines: List<String>,
        joined: String,
        snapshot: WeChatCaptureSnapshot,
        allowHistoryDetail: Boolean,
        isRefundedOriginalExpense: Boolean = false,
    ): WeChatParseOutcome {
        val sanitizedLines = stripPrivateAddressLines(lines)
        val sanitizedJoined = sanitizedLines.joinToString("\n")

        // Sub-branch 1: Wallet-style bill detail (e.g. Meituan EHContainerActivity / Douyin wallet bill detail / PDD 支付凭据)
        val hasWalletBillTitle = lines.any {
            it == "账单详情" || it.contains("账单详情") ||
                it.contains("交易详情") || it.contains("账单明细") || it.contains("支付详情") ||
                it.contains("支付凭据") || it.contains("支付凭证")
        }
        val commerceAnalysis = WeChatPaymentParser.analyzeDiscountAndPaymentLines(
            lines = sanitizedLines,
            extraDiscountKeywords = commerceExtraDiscountKeywords,
            customActualPaidLabels = commerceActualPaidLabels,
            extraMetadataPrefixes = multiPlatformMetadataPrefixes,
            redPacketDiscountKeywords = consumerRedPacketDiscountKeywords,
        )
        val commerceDiscountIndices = commerceAnalysis.skipIndices
        val hasPositiveHeader = sanitizedLines.withIndex().any { (idx, line) ->
            idx !in commerceDiscountIndices &&
                !WeChatPaymentParser.isDiscountLine(line) &&
                !isMetadataLine(line) &&
                WeChatPaymentParser.positiveIncomeHeaderRegex.matches(line)
        }
        val hasNegativeHeader = sanitizedLines.withIndex().any { (idx, line) ->
            idx !in commerceDiscountIndices &&
                !WeChatPaymentParser.isDiscountLine(line) &&
                !isMetadataLine(line) &&
                WeChatPaymentParser.negativeHeaderAmountRegex.matches(line)
        }
        val hasExplicitExpensePaid = WeChatPaymentParser.hasExplicitExpensePaidEvidence(
            lines = sanitizedLines,
            extraDiscountKeywords = commerceExtraDiscountKeywords,
            extraMetadataPrefixes = multiPlatformMetadataPrefixes,
        )
        val hasExpenseChannelOnly = WeChatPaymentParser.hasExpensePaymentChannelWithoutIncomeMarkers(sanitizedLines) &&
            commerceAnalysis.currencyHeaderIndices.isNotEmpty()
        val hasWalletBillMetadata = joined.contains("交易单号") || joined.contains("支付单号") ||
            joined.contains("支付流水号") || joined.contains("支付机构流水号") || joined.contains("流水号") ||
            joined.contains("商户单号") || joined.contains("商户订单号")
        val hasWalletBillAttrs = joined.contains("交易时间") || joined.contains("支付时间") ||
            joined.contains("付款时间") || joined.contains("创建时间") ||
            joined.contains("付款方式") || joined.contains("支付方式") ||
            joined.contains("当前状态") || joined.contains("交易状态") ||
            joined.contains("交易金额")
        val isPaymentVoucher = lines.any { it.contains("支付凭据") || it.contains("支付凭证") }
        val isVoucherSettled = isPaymentVoucher && (hasWalletBillMetadata || hasWalletBillAttrs)
        val hasWalletExclusiveSignals = hasPositiveHeader || hasNegativeHeader ||
            joined.contains("交易单号") || joined.contains("支付流水号") ||
            joined.contains("支付机构流水号") || joined.contains("商户单号") ||
            joined.contains("商户订单号") || joined.contains("当前状态") || joined.contains("交易状态")
        val hasTopOrderDetailTitle = lines.take(3).any(::isOrderDetailTitleLine) && !hasWalletExclusiveSignals
        val hasWalletBillStructure = (hasWalletBillTitle && (hasWalletBillMetadata || hasWalletBillAttrs || hasPositiveHeader || hasNegativeHeader)) ||
            (hasWalletBillMetadata && hasWalletBillAttrs && (hasPositiveHeader || hasNegativeHeader) && !hasTopOrderDetailTitle)
        if (hasWalletBillStructure) {
            if (!allowHistoryDetail) {
                return WeChatParseOutcome.Ignored("history_detail_disabled")
            }
            val isIncome = hasPositiveHeader && !hasNegativeHeader && !hasExplicitExpensePaid && !hasExpenseChannelOnly
            if (isIncome) {
                val hasIncomeCompletion = alipayIncomeCompletionMarkers.any { joined.contains(it) } || hasPositiveHeader
                if (!hasIncomeCompletion) return WeChatParseOutcome.Ignored("missing_completion_anchor")
                val (amountMinor, amountStatus) = WeChatPaymentParser.extractAmount(
                    lines = sanitizedLines,
                    allowNegativeExpense = false,
                    allowPositiveIncome = true,
                    customActualPaidLabels = alipayIncomeAmountLabels,
                    extraDiscountKeywords = emptyList(),
                    extraMetadataPrefixes = multiPlatformMetadataPrefixes,
                    redPacketDiscountKeywords = emptyList(),
                )
                if (amountStatus == AmountExtractionStatus.MISSING) {
                    return WeChatParseOutcome.Ignored("awaiting_bill_amount")
                }
                val merchant = extractMerchant(
                    lines = sanitizedLines,
                    labels = alipayIncomeMerchantLabels + commerceMerchantLabels,
                    isHistoryDetail = true,
                    txType = WeChatPaymentParser.TX_TYPE_INCOME,
                    completionPool = alipayIncomeCompletionMarkers,
                    extraDiscountKeywords = emptyList(),
                    redPacketDiscountKeywords = emptyList(),
                )
                return buildAcceptedDraft(
                    platform = platform,
                    lines = sanitizedLines,
                    rawNormalizedLines = rawNormalizedLines,
                    capturedAtEpochMs = snapshot.capturedAtEpochMs,
                    pageType = WeChatPaymentParser.PAGE_HISTORY_DETAIL,
                    txType = WeChatPaymentParser.TX_TYPE_INCOME,
                    amountMinor = amountMinor,
                    amountStatus = amountStatus,
                    merchant = merchant.value,
                    merchantFromNoteFallback = merchant.fromNoteFallback,
                    sceneTag = if (joined.contains("转账")) "转账" else null,
                )
            }
            val hasExpenseCompletion = alipayExpenseCompletionMarkers.any { joined.contains(it) } ||
                hasNegativeHeader ||
                isVoucherSettled ||
                isRefundedOriginalExpense
            if (!hasExpenseCompletion) return WeChatParseOutcome.Ignored("missing_completion_anchor")
            val (amountMinor, amountStatus) = WeChatPaymentParser.extractAmount(
                lines = sanitizedLines,
                allowNegativeExpense = true,
                allowPositiveIncome = false,
                customActualPaidLabels = walletBillActualPaidLabels,
                extraDiscountKeywords = commerceExtraDiscountKeywords,
                extraMetadataPrefixes = multiPlatformMetadataPrefixes,
                redPacketDiscountKeywords = consumerRedPacketDiscountKeywords,
            )
            if (amountStatus == AmountExtractionStatus.MISSING) {
                return WeChatParseOutcome.Ignored("awaiting_bill_amount")
            }
            val merchant = extractMerchant(
                lines = sanitizedLines,
                labels = commerceMerchantLabels + alipayPrimaryMerchantLabels,
                isHistoryDetail = true,
                txType = WeChatPaymentParser.TX_TYPE_EXPENSE,
                completionPool = alipayExpenseCompletionMarkers,
                fallbackLabels = listOf("收款方全称", "商品说明"),
                extraDiscountKeywords = commerceExtraDiscountKeywords,
                redPacketDiscountKeywords = consumerRedPacketDiscountKeywords,
            )
            return buildAcceptedDraft(
                platform = platform,
                lines = sanitizedLines,
                rawNormalizedLines = rawNormalizedLines,
                capturedAtEpochMs = snapshot.capturedAtEpochMs,
                pageType = WeChatPaymentParser.PAGE_HISTORY_DETAIL,
                txType = WeChatPaymentParser.TX_TYPE_EXPENSE,
                discountIndices = commerceDiscountIndices,
                amountMinor = amountMinor,
                amountStatus = amountStatus,
                merchant = merchant.value,
                merchantFromNoteFallback = merchant.fromNoteFallback,
                sceneTag = when {
                    joined.contains("转账") -> "转账"
                    isPaymentVoucher -> "支付凭据"
                    else -> null
                },
            )
        }

        // Meituan may add a result screen between the cashier and the live delivery detail.
        if (platform == AutomationPlatform.MEITUAN &&
            isMeituanPostPaymentIntermediatePage(lines, fullHealedLines, snapshot.rootClassName)
        ) {
            return WeChatParseOutcome.Ignored("meituan_intermediate_result")
        }

        // Sub-branch 2: Order detail (WMOrderDetailActivity / OrderDetailActivity)
        val hasOrderDetailTitle = lines.take(3).any(::isOrderDetailTitleLine)
        val hasOrderDetailStructure = hasOrderDetailTitle ||
            snapshot.rootClassName?.contains("OrderDetail", ignoreCase = true) == true ||
            ("订单信息" in lines && "商品费用" in lines)
        val paidStatuses = when (platform) {
            AutomationPlatform.MEITUAN -> meituanPaidStatusMarkers
            AutomationPlatform.TAOBAO -> taobaoPaidStatusMarkers
            AutomationPlatform.DOUYIN -> douyinPaidStatusMarkers
            AutomationPlatform.PINDUODUO -> pinduoduoPaidStatusMarkers
            AutomationPlatform.JD -> jdPaidStatusMarkers
            else -> emptyList()
        }
        val immediateAnchors = when (platform) {
            AutomationPlatform.MEITUAN -> meituanImmediateAnchors
            AutomationPlatform.TAOBAO -> taobaoImmediateAnchors
            AutomationPlatform.DOUYIN -> douyinImmediateAnchors
            AutomationPlatform.PINDUODUO -> pinduoduoImmediateAnchors
            AutomationPlatform.JD -> jdImmediateAnchors
            else -> emptyList()
        }

        if (hasOrderDetailStructure) {
            if (platform == AutomationPlatform.PINDUODUO) {
                return WeChatParseOutcome.Ignored("order_detail_not_bill")
            }
            val hasEstimatedArrival = platform == AutomationPlatform.MEITUAN &&
                estimatedArrivalRegex.containsMatchIn(sanitizedJoined)
            if (!paidStatuses.any { sanitizedJoined.contains(it) } && !hasEstimatedArrival) {
                return WeChatParseOutcome.Ignored("missing_completion_anchor")
            }
            val hasExplicitOrderTotal = sanitizedLines.any { line -> orderTotalLabels.any { line.startsWith(it) } }
            val (evidencedAt, timeEvidenced) = WeChatPaymentParser.extractOccurredAt(
                lines = sanitizedLines,
                capturedAtEpochMs = snapshot.capturedAtEpochMs,
                labels = multiPlatformTimeLabels,
            )
            val isHistoricalTimestamp = timeEvidenced && (snapshot.capturedAtEpochMs - evidencedAt) > 5 * 60_000L
            val isLiveOrderLanding = snapshot.checkoutAmountHintMinor != null &&
                (inProgressLiveOrderMarkers.any { sanitizedJoined.contains(it) } || hasEstimatedArrival) &&
                settledOldOrderMarkers.none { sanitizedJoined.contains(it) } &&
                !isHistoricalTimestamp

            if (!isLiveOrderLanding) {
                return WeChatParseOutcome.Ignored("order_detail_not_bill")
            }

            val bareActualPaidCount = sanitizedLines.count(::isBareActualPaidLine)
            if (bareActualPaidCount >= 2 && !hasExplicitOrderTotal) {
                val merchant = extractOrderDetailMerchant(
                    lines = sanitizedLines,
                    paidStatuses = paidStatuses,
                    detailMerchantHint = snapshot.detailMerchantHint,
                )
                if (merchant == null && extractItemNames(sanitizedLines, null, WeChatPaymentParser.TX_TYPE_EXPENSE).isEmpty()) {
                    return WeChatParseOutcome.Ignored("awaiting_order_detail")
                }
                return buildAcceptedDraft(
                    platform = platform,
                    lines = sanitizedLines,
                    rawNormalizedLines = rawNormalizedLines,
                    capturedAtEpochMs = snapshot.capturedAtEpochMs,
                    pageType = WeChatPaymentParser.PAGE_PAYMENT_SUCCESS,
                    txType = WeChatPaymentParser.TX_TYPE_EXPENSE,
                    amountMinor = snapshot.checkoutAmountHintMinor,
                    amountStatus = AmountExtractionStatus.EXACT,
                    merchant = merchant,
                    sceneTag = null,
                )
            }

            val finalMinor: Long?
            val finalStatus: AmountExtractionStatus
            if (hasExplicitOrderTotal) {
                val (extractedMinor, extractedStatus) = WeChatPaymentParser.extractAmount(
                    lines = sanitizedLines,
                    allowNegativeExpense = true,
                    allowPositiveIncome = false,
                    customActualPaidLabels = orderTotalLabels,
                    extraDiscountKeywords = commerceExtraDiscountKeywords,
                    extraMetadataPrefixes = multiPlatformMetadataPrefixes,
                    redPacketDiscountKeywords = consumerRedPacketDiscountKeywords,
                )
                if (extractedStatus == AmountExtractionStatus.EXACT && extractedMinor != null) {
                    finalMinor = extractedMinor
                    finalStatus = AmountExtractionStatus.EXACT
                } else {
                    finalMinor = snapshot.checkoutAmountHintMinor
                    finalStatus = AmountExtractionStatus.EXACT
                }
            } else {
                finalMinor = snapshot.checkoutAmountHintMinor
                finalStatus = AmountExtractionStatus.EXACT
            }
            val merchant = extractOrderDetailMerchant(
                lines = sanitizedLines,
                paidStatuses = paidStatuses,
                detailMerchantHint = snapshot.detailMerchantHint,
            )
            if (!hasExplicitOrderTotal &&
                merchant == null &&
                extractItemNames(sanitizedLines, null, WeChatPaymentParser.TX_TYPE_EXPENSE).isEmpty()
            ) {
                return WeChatParseOutcome.Ignored("awaiting_order_detail")
            }
            return buildAcceptedDraft(
                platform = platform,
                lines = sanitizedLines,
                rawNormalizedLines = rawNormalizedLines,
                capturedAtEpochMs = snapshot.capturedAtEpochMs,
                pageType = WeChatPaymentParser.PAGE_PAYMENT_SUCCESS,
                txType = WeChatPaymentParser.TX_TYPE_EXPENSE,
                amountMinor = finalMinor,
                amountStatus = finalStatus,
                merchant = merchant,
                sceneTag = null,
            )
        }

        // Sub-branch 3: Immediate payment result (PAYMENT_SUCCESS / WMMPActivity)
        if (platform == AutomationPlatform.PINDUODUO) {
            return WeChatParseOutcome.Ignored("pinduoduo_voucher_only")
        }
        val immediateCandidates = when (platform) {
            AutomationPlatform.JD -> {
                val orderBtnIdx = sanitizedLines.indexOfFirst { it == "查看订单" || it == "查看我的订单" }
                if (orderBtnIdx > 0) sanitizedLines.take(orderBtnIdx) else sanitizedLines
            }
            AutomationPlatform.MEITUAN -> {
                val orderBtnIdx = sanitizedLines.indexOfFirst { it in meituanIntermediateDetailButtons }
                if (orderBtnIdx > 0 &&
                    !hasMeituanImmediatePaymentEvidence(sanitizedLines.subList(orderBtnIdx + 1, sanitizedLines.size))
                ) sanitizedLines.take(orderBtnIdx) else sanitizedLines
            }
            else -> sanitizedLines
        }
        val immediateLines = if (platform == AutomationPlatform.MEITUAN &&
            !hasExplicitMeituanPaymentEvidence(immediateCandidates)
        ) truncateMeituanImmediateRecommendations(immediateCandidates) else immediateCandidates
        if (!hasValidCompletionAnchor(immediateLines, immediateAnchors)) {
            return WeChatParseOutcome.Ignored("missing_completion_anchor")
        }
        val (extractedMinor, extractedStatus) = WeChatPaymentParser.extractAmount(
            lines = immediateLines,
            allowNegativeExpense = false,
            allowPositiveIncome = false,
            customActualPaidLabels = commerceActualPaidLabels,
            extraDiscountKeywords = commerceExtraDiscountKeywords,
            extraMetadataPrefixes = multiPlatformMetadataPrefixes,
            redPacketDiscountKeywords = consumerRedPacketDiscountKeywords,
        )
        val merchant = extractMerchant(
            lines = immediateLines,
            labels = commerceMerchantLabels,
            isHistoryDetail = false,
            txType = WeChatPaymentParser.TX_TYPE_EXPENSE,
            completionPool = immediateAnchors,
            extraDiscountKeywords = commerceExtraDiscountKeywords,
        )
        if (platform == AutomationPlatform.MEITUAN &&
            extractedStatus == AmountExtractionStatus.MISSING &&
            merchant.value == null &&
            extractPlatformPaymentMethodHint(immediateLines) == null
        ) {
            return WeChatParseOutcome.Ignored("awaiting_bill_amount")
        }
        val finalMinor = if (extractedStatus == AmountExtractionStatus.MISSING && snapshot.checkoutAmountHintMinor != null) {
            snapshot.checkoutAmountHintMinor
        } else {
            extractedMinor
        }
        val finalStatus = if (extractedStatus == AmountExtractionStatus.MISSING && snapshot.checkoutAmountHintMinor != null) {
            AmountExtractionStatus.EXACT
        } else {
            extractedStatus
        }
        return buildAcceptedDraft(
            platform = platform,
            lines = immediateLines,
            rawNormalizedLines = rawNormalizedLines,
            capturedAtEpochMs = snapshot.capturedAtEpochMs,
            pageType = WeChatPaymentParser.PAGE_PAYMENT_SUCCESS,
            txType = WeChatPaymentParser.TX_TYPE_EXPENSE,
            discountIndices = commerceDiscountIndices,
            amountMinor = finalMinor,
            amountStatus = finalStatus,
            merchant = merchant.value,
            merchantFromNoteFallback = merchant.fromNoteFallback,
            sceneTag = null,
        )
    }

    private fun isMeituanPostPaymentIntermediatePage(
        sanitizedLines: List<String>,
        fullHealedLines: List<String>,
        rootClassName: String?,
    ): Boolean {
        if (rootClassName?.contains("OrderDetail", ignoreCase = true) == true) return false
        val hasRealOrderDetail = fullHealedLines.any { line ->
            line == "订单信息" || line == "商品费用" || line == "配送地址" || line == "收货地址" ||
                line.startsWith("订单编号") || line.startsWith("交易单号")
        }
        if (hasRealOrderDetail) return false
        val headerIdx = fullHealedLines.indexOfFirst { it in meituanImmediateAnchors }
        if (headerIdx < 0 || sanitizedLines.none { it in meituanImmediateAnchors }) return false
        val transactionEvidence = fullHealedLines.subList(headerIdx, fullHealedLines.size)
        if (hasExplicitMeituanPaymentEvidence(transactionEvidence) ||
            extractPlatformPaymentMethodHint(
                transactionEvidence.takeWhile { !isMeituanRecommendationBoundary(it) },
            ) != null
        ) return false
        val detailBtnIdx = fullHealedLines.indices.firstOrNull {
            it > headerIdx && fullHealedLines[it] in meituanIntermediateDetailButtons
        } ?: -1
        if (detailBtnIdx > 0) return true
        val joined = transactionEvidence.joinToString("\n")
        if (meituanIntermediateProgressMarkers.any { joined.contains(it) } ||
            estimatedArrivalRegex.containsMatchIn(joined)
        ) {
            return true
        }
        return fullHealedLines.any {
            it == "查看权益" || it.contains("外卖福利派送中") || promoRedPacketBannerRegex.matches(it)
        }
    }

    private fun hasMeituanImmediatePaymentEvidence(lines: List<String>): Boolean {
        if (hasExplicitMeituanPaymentEvidence(lines)) return true
        return extractPlatformPaymentMethodHint(
            lines.takeWhile { !isMeituanRecommendationBoundary(it) },
        ) != null
    }

    private fun hasExplicitMeituanPaymentEvidence(lines: List<String>): Boolean =
        WeChatPaymentParser.hasExplicitExpensePaidEvidence(
            lines = lines,
            extraDiscountKeywords = commerceExtraDiscountKeywords,
            extraMetadataPrefixes = multiPlatformMetadataPrefixes,
        )

    private fun isMeituanRecommendationBoundary(line: String): Boolean =
        line in exactRecommendationSectionMarkers ||
            line == "查看权益" || line.contains("外卖福利派送中") ||
            promoRedPacketBannerRegex.matches(line) ||
            recommendationSectionMarkers.any { marker -> line == marker || (line.length <= 24 && line.contains(marker)) }

    private fun truncateMeituanImmediateRecommendations(lines: List<String>): List<String> {
        val boundary = lines.indexOfFirst(::isMeituanRecommendationBoundary)
        return if (boundary > 0) lines.subList(0, boundary) else lines
    }

    private fun isOrderDetailTitleLine(line: String): Boolean =
        line == "订单详情" ||
            (line.contains("订单详情") &&
                !line.contains("查看订单详情") &&
                !line.contains("进入订单详情") &&
                !line.contains("前往订单详情") &&
                !line.contains("去订单详情"))

    private fun isBareActualPaidLine(line: String): Boolean =
        line == "实付" || line.startsWith("实付:") || line.startsWith("实付：") || line.startsWith("实付 ")

    private fun extractOrderDetailStoreCandidate(sanitizedLines: List<String>): String? {
        for (label in commerceMerchantLabels) {
            for (i in sanitizedLines.indices) {
                if (WeChatPaymentParser.isNoteValue(sanitizedLines, i)) continue
                val line = sanitizedLines[i]
                val matched = line == label || line.startsWith("$label:") ||
                    line.startsWith("$label：") || line.startsWith("$label ")
                if (matched) {
                    val inline = line.removePrefix(label).trimStart(':', '：', ' ')
                    sanitizeMerchant(inline)?.let { return it }
                    val next = sanitizedLines.getOrNull(i + 1)
                    if (next != null) sanitizeMerchant(next)?.let { return it }
                }
            }
        }
        val feeIdx = sanitizedLines.indexOf("商品费用")
        if (feeIdx >= 0) {
            for (i in (feeIdx + 1) until minOf(feeIdx + 4, sanitizedLines.size)) {
                val candidate = sanitizedLines[i]
                if (!isPrecededByNonMerchantLabel(sanitizedLines, i) && !isNonMerchantLine(candidate)) {
                    sanitizeMerchant(candidate)?.let { return it }
                }
            }
        }
        val favIdx = sanitizedLines.indexOf("收藏")
        if (favIdx > 0) {
            val prev = sanitizedLines[favIdx - 1]
            if (!isPrecededByNonMerchantLabel(sanitizedLines, favIdx - 1) && !isNonMerchantLine(prev)) {
                sanitizeMerchant(prev)?.let { return it }
            }
        }
        return null
    }

    private fun extractOrderDetailMerchant(
        lines: List<String>,
        paidStatuses: List<String>,
        detailMerchantHint: String?,
    ): String? {
        extractOrderDetailStoreCandidate(lines)?.let { return it }
        detailMerchantHint?.let { sanitizeMerchant(it) }?.let { return it }
        return extractMerchant(
            lines = lines,
            labels = emptyList(),
            isHistoryDetail = true,
            txType = WeChatPaymentParser.TX_TYPE_EXPENSE,
            completionPool = paidStatuses,
            fallbackLabels = emptyList(),
            extraDiscountKeywords = commerceExtraDiscountKeywords,
        ).value
    }

    private fun parseAlipayOwnCardTransfer(
        lines: List<String>,
        rawNormalizedLines: List<String>,
        capturedAtEpochMs: Long,
        isHistoryDetail: Boolean,
    ): WeChatParseOutcome {
        val joined = lines.joinToString("\n")
        if (hasAlipayUnsettledTransferStatus(joined) ||
            !WeChatPaymentParser.hasTransferStatus(lines, alipayTransferCompletionStatuses)
        ) {
            return WeChatParseOutcome.Ignored("pending_or_checkout")
        }
        fun extractCard(labels: Set<String>): String? =
            rawNormalizedLines.mapIndexedNotNull { index, line ->
                val label = labels.firstOrNull { line == it || line.startsWith("$it:") || line.startsWith("$it：") }
                    ?: return@mapIndexedNotNull null
                line.removePrefix(label).trimStart(':', '：', ' ')
                    .ifEmpty { rawNormalizedLines.getOrNull(index + 1).orEmpty() }
            }.distinct().singleOrNull()?.takeIf(alipayDebitCardEvidence::matches)

        val source = extractCard(setOf("付款方式", "付款银行卡", "转出银行卡"))
        val destination = extractCard(setOf("收款银行卡", "到账银行卡", "转入银行卡"))
        if (source == null || destination == null) {
            return WeChatParseOutcome.Ignored("missing_transfer_accounts")
        }
        val sourceHint = WeChatPaymentParser.maskSensitiveCards(source)
        val destinationHint = WeChatPaymentParser.maskSensitiveCards(destination)
        val sourceTail = WeChatPaymentParser.extractEphemeralCardTail4ForHint(listOf(source), sourceHint)
        val destinationTail = WeChatPaymentParser.extractEphemeralCardTail4ForHint(listOf(destination), destinationHint)
        if (sourceTail == null || destinationTail == null ||
            (sourceHint == destinationHint && sourceTail == destinationTail)
        ) {
            return WeChatParseOutcome.Ignored("missing_transfer_accounts")
        }
        val (amount, status) = WeChatPaymentParser.extractAmount(
            lines = lines,
            allowNegativeExpense = true,
            allowPositiveIncome = false,
            customActualPaidLabels = listOf("转账金额"),
        )
        if (status != AmountExtractionStatus.EXACT || amount == null || amount <= 0) {
            return WeChatParseOutcome.Ignored("awaiting_bill_amount")
        }
        val result = buildAcceptedDraft(
            platform = AutomationPlatform.ALIPAY,
            lines = lines,
            rawNormalizedLines = rawNormalizedLines,
            capturedAtEpochMs = capturedAtEpochMs,
            pageType = if (isHistoryDetail) WeChatPaymentParser.PAGE_HISTORY_DETAIL else WeChatPaymentParser.PAGE_PAYMENT_SUCCESS,
            txType = AutomationDraftPayload.TX_TYPE_TRANSFER,
            amountMinor = amount,
            amountStatus = status,
            merchant = "本人银行卡互转",
            sceneTag = "转账",
            paymentChannelHintOverride = sourceHint,
            transferToAccountHint = destinationHint,
            confirmedInternalTransfer = true,
        )
        return result.copy(draft = result.draft.copy(
            ephemeralCardTail4 = sourceTail,
            ephemeralTransferToCardTail4 = destinationTail,
        ))
    }

    private fun hasAlipayUnsettledTransferStatus(joined: String): Boolean =
        listOf("失败", "已取消", "已撤销", "已退回", "处理中", "转账中", "待到账", "未到账", "预计到账", "申请已提交", "已受理")
            .any(joined::contains)

    private fun buildAcceptedDraft(
        platform: AutomationPlatform,
        lines: List<String>,
        rawNormalizedLines: List<String>,
        capturedAtEpochMs: Long,
        pageType: String,
        txType: String,
        amountMinor: Long?,
        amountStatus: AmountExtractionStatus,
        merchant: String?,
        sceneTag: String?,
        noteOverride: String? = null,
        paymentChannelHintOverride: String? = null,
        transferToAccountHint: String? = null,
        discountIndices: Set<Int>? = null,
        confirmedInternalTransfer: Boolean = false,
        merchantFromNoteFallback: Boolean = false,
    ): WeChatParseOutcome.Accepted {
        val tradeId = WeChatPaymentParser.extractTradeId(lines, labels = multiPlatformTradeIdLabels)
        val platformTradeIds = WeChatPaymentParser.extractAllTradeIds(
            lines = lines,
            labels = WeChatPaymentParser.strictPlatformTradeIdLabels,
        )
        val merchantOrderNos = WeChatPaymentParser.extractAllTradeIds(
            lines = lines,
            labels = WeChatPaymentParser.refundFallbackAliasLabels,
        )
        val occurredTime = WeChatPaymentParser.extractOccurredAtDetailed(
            lines = lines,
            capturedAtEpochMs = capturedAtEpochMs,
            labels = multiPlatformTimeLabels,
        )
        val rawPaymentHint = extractPlatformPaymentMethodHint(lines)
        val paymentHint = paymentChannelHintOverride ?: rawPaymentHint
        val isTransfer = txType == AutomationDraftPayload.TX_TYPE_TRANSFER
        val cardTail4 = if (isTransfer) {
            WeChatPaymentParser.extractEphemeralCardTail4ForHint(rawNormalizedLines, paymentHint)
        } else {
            WeChatPaymentParser.extractEphemeralCardTail4(rawNormalizedLines, rawPaymentHint)
        }
        val toCardTail4 = if (isTransfer) {
            WeChatPaymentParser.extractEphemeralCardTail4ForHint(rawNormalizedLines, transferToAccountHint)
        } else {
            null
        }
        val note = noteOverride ?: extractNote(lines)
        val itemNames = extractItemNames(lines = lines, merchant = merchant, txType = txType)
        val discountMinor = if (discountIndices != null && txType == WeChatPaymentParser.TX_TYPE_EXPENSE) {
            WeChatPaymentParser.extractDiscountMinor(lines, discountIndices = discountIndices)
        } else {
            0L
        }
        val evidence = WeChatPaymentParser.buildEvidenceLines(lines)
        val summary = WeChatPaymentParser.buildRawSummary(
            merchant = merchant,
            amountMinor = amountMinor,
            amountStatus = amountStatus,
            evidence = evidence,
            pageType = pageType,
            transactionType = txType,
            platformLabel = platform.shortName,
        )
        return WeChatParseOutcome.Accepted(
            WeChatParsedDraft(
                amountMinor = amountMinor,
                amountStatus = amountStatus,
                merchant = merchant,
                occurredAtEpochMs = occurredTime.epochMs,
                timeEvidenced = occurredTime.evidenced,
                tradeId = tradeId,
                rawSummary = summary,
                evidenceLines = evidence,
                paymentChannelHint = paymentHint,
                ephemeralCardTail4 = cardTail4,
                pageType = pageType,
                transactionType = txType,
                note = note,
                sceneTag = sceneTag,
                platformTradeIds = platformTradeIds,
                merchantOrderNos = merchantOrderNos,
                itemNames = itemNames,
                discountMinor = discountMinor,
                transferToAccountHint = transferToAccountHint,
                ephemeralTransferToCardTail4 = toCardTail4,
                timeHasSeconds = occurredTime.hasSeconds,
                matchedTimeLabel = occurredTime.matchedLabel,
                confirmedInternalTransfer = confirmedInternalTransfer && amountStatus == AmountExtractionStatus.EXACT &&
                    amountMinor != null && amountMinor > 0 && !WeChatPaymentParser.hasUnresolvedTransferFee(lines),
                merchantFromNoteFallback = merchantFromNoteFallback,
            ),
        )
    }

    private fun isXiaohebaoTransfer(lines: List<String>, joined: String): Boolean {
        val hasDirectMarker = joined.contains("支付宝小荷包-自动攒") ||
            joined.contains("小荷包名称:") ||
            joined.contains("小荷包名称：") ||
            joined.contains("转入小荷包") ||
            joined.contains("小荷包转入") ||
            joined.contains("小荷包转出") ||
            joined.contains("从支付宝小荷包转出")
        if (hasDirectMarker) return true
        return "账户存取" in lines && joined.contains("小荷包")
    }

    private fun extractXiaohebaoHint(lines: List<String>): String? {
        for (line in lines) {
            if (line.startsWith("小荷包名称:") || line.startsWith("小荷包名称：")) {
                val name = line.substringAfter(':').substringAfter('：').trim()
                if (name.isNotEmpty()) return "支付宝小荷包($name)"
            }
        }
        return lines.firstOrNull { it.contains("支付宝小荷包") && !it.startsWith("支付宝小荷包-") }?.trim()
    }

    private fun hasValidCompletionAnchor(lines: List<String>, anchors: List<String>): Boolean {
        for (line in lines) {
            val matched = anchors.firstOrNull { line.contains(it) } ?: continue
            val isCleanPrefixOrExact = line == matched || line.startsWith("$matched，") || line.startsWith("$matched：") ||
                line.startsWith("$matched ")
            val hasPromoNoise = promoAnchorNoiseMarkers.any { line.contains(it) }
            if (isCleanPrefixOrExact || !hasPromoNoise) {
                return true
            }
        }
        return false
    }

    private fun extractPlatformPaymentMethodHint(source: List<String>): String? {
        WeChatPaymentParser.extractPaymentMethodHint(source)?.let { return it }
        val lines = source.filterIndexed { i, line ->
            !WeChatPaymentParser.isNoteValue(source, i) && !WeChatPaymentParser.isNoteField(line)
        }
        if (lines.any { it.contains("已存入余额宝") || it.contains("已退回余额宝") || it.contains("退回余额宝") }) return "余额宝"
        if (lines.any { it.contains("已存入余额") || it.contains("已存入你的余额") || it.contains("已退回余额") || it.contains("退回余额") }) return "支付宝余额"
        return lines.firstOrNull { line -> line in standaloneChannelTokens }
    }

    private fun isPrecededByNonMerchantLabel(lines: List<String>, index: Int): Boolean {
        val prev = lines.getOrNull(index - 1)?.trim()?.trimEnd(':', '：') ?: return false
        return WeChatPaymentParser.isNoteValue(lines, index) || prev in nonMerchantValuePrecedingLabels
    }

    private fun extractMerchant(
        lines: List<String>,
        labels: List<String>,
        isHistoryDetail: Boolean,
        txType: String,
        completionPool: List<String>,
        fallbackLabels: List<String> = listOf("商品说明"),
        extraDiscountKeywords: List<String> = emptyList(),
        redPacketDiscountKeywords: List<String> = emptyList(),
    ): ExtractedMerchant {
        fun extractByLabelsWithSource(candidateLabels: List<String>): ExtractedMerchant? {
            for (label in candidateLabels) {
                for (i in lines.indices) {
                    if (WeChatPaymentParser.isNoteValue(lines, i)) continue
                    val line = lines[i]
                    val matched = line == label || line.startsWith("$label:") ||
                        line.startsWith("$label：") || line.startsWith("$label ")
                    if (matched) {
                        val inline = line.removePrefix(label).trimStart(':', '：', ' ')
                        sanitizeMerchant(inline)?.let {
                            return ExtractedMerchant(it, fromNoteFallback = label in noteLabels)
                        }
                        val next = lines.getOrNull(i + 1)
                        if (next != null) {
                            sanitizeMerchant(next)?.let {
                                return ExtractedMerchant(it, fromNoteFallback = label in noteLabels)
                            }
                        }
                    }
                }
            }
            return null
        }

        extractByLabelsWithSource(labels)?.let { return it }

        if (isHistoryDetail) {
            val discountIndices = WeChatPaymentParser.discountValueLineIndices(
                lines = lines,
                extraDiscountKeywords = extraDiscountKeywords,
                customActualPaidLabels = walletBillActualPaidLabels,
                extraMetadataPrefixes = multiPlatformMetadataPrefixes,
                redPacketDiscountKeywords = redPacketDiscountKeywords,
            )
            val isIncomeOrRefund = txType == WeChatPaymentParser.TX_TYPE_INCOME || txType == WeChatPaymentParser.TX_TYPE_REFUND
            val headerIdx = lines.withIndex().firstOrNull { (idx, line) ->
                idx !in discountIndices &&
                    !WeChatPaymentParser.isDiscountLine(line) &&
                    !isMetadataLine(line) &&
                    if (isIncomeOrRefund) {
                        WeChatPaymentParser.positiveIncomeHeaderRegex.matches(line) ||
                            WeChatPaymentParser.incomeSummaryHeaderRegex.matches(line)
                    } else {
                        WeChatPaymentParser.negativeHeaderAmountRegex.matches(line) ||
                            WeChatPaymentParser.expenseSummaryHeaderRegex.matches(line)
                    }
            }?.index ?: lines.withIndex().firstOrNull { (idx, line) ->
                idx !in discountIndices &&
                    !WeChatPaymentParser.isDiscountLine(line) &&
                    !isMetadataLine(line) &&
                    WeChatPaymentParser.standaloneAmountRegex.matches(line)
            }?.index ?: -1
            if (headerIdx > 0) {
                for (idx in (headerIdx - 1) downTo 0) {
                    val line = lines[idx]
                    if (isPrecededByNonMerchantLabel(lines, idx)) continue
                    if (isNonMerchantLine(line)) continue
                    sanitizeMerchant(line)?.let { return ExtractedMerchant(it, fromNoteFallback = false) }
                }
            }
        }

        extractByLabelsWithSource(fallbackLabels)?.let { return it }

        val anchorIdx = lines.indexOfFirst { line -> completionPool.any { marker -> line.contains(marker) } }
        val orderedIndices = if (anchorIdx >= 0) {
            ((anchorIdx + 1) until lines.size) + (0 until anchorIdx)
        } else {
            lines.indices.toList()
        }
        for (idx in orderedIndices) {
            val line = lines[idx]
            if (isPrecededByNonMerchantLabel(lines, idx)) continue
            if (isNonMerchantLine(line)) continue
            sanitizeMerchant(line)?.let { return ExtractedMerchant(it, fromNoteFallback = false) }
        }
        return ExtractedMerchant(null, fromNoteFallback = false)
    }

    private fun extractNote(
        lines: List<String>,
        labels: List<String> = noteLabels,
    ): String? {
        for (label in labels) {
            for (i in lines.indices) {
                val line = lines[i]
                if (line == label || line.startsWith("$label:") || line.startsWith("$label：")) {
                    val inline = line.removePrefix(label).trimStart(':', '：', ' ')
                    if (inline.length in 1..64 && inline !in genericNonMerchantWords && !isMetadataLine(inline)) {
                        return inline
                    }
                    val next = lines.getOrNull(i + 1)?.trim()
                    if (next != null &&
                        next.length in 1..64 &&
                        next !in genericNonMerchantWords &&
                        !isMetadataLine(next)
                    ) {
                        return next
                    }
                }
            }
        }
        return null
    }

    private fun extractItemNames(
        lines: List<String>,
        merchant: String?,
        txType: String,
    ): List<String> {
        if (txType != WeChatPaymentParser.TX_TYPE_EXPENSE) return emptyList()
        val results = LinkedHashSet<String>()
        fun sanitizeItem(raw: String): String? {
            val cleaned = WeChatPaymentParser.maskSensitiveCards(raw).trim()
            if (cleaned.length !in 2..100) return null
            if (cleaned == merchant) return null
            if (cleaned in genericNonMerchantWords || isMetadataLine(cleaned) || WeChatPaymentParser.isPaymentSettingNotice(cleaned)) return null
            if (WeChatPaymentParser.amountLineNoiseRegex.matches(cleaned) ||
                WeChatPaymentParser.expenseSummaryHeaderRegex.matches(cleaned) ||
                WeChatPaymentParser.incomeSummaryHeaderRegex.matches(cleaned) ||
                WeChatPaymentParser.currencyAmountRegex.matches(cleaned) ||
                WeChatPaymentParser.yuanAmountRegex.matches(cleaned) ||
                WeChatPaymentParser.fullDateTimeSecRegex.matches(cleaned) ||
                WeChatPaymentParser.cnDateTimeRegex.matches(cleaned)
            ) {
                return null
            }
            if (WeChatPaymentParser.tradeIdValueRegex.matches(cleaned) && cleaned.any(Char::isDigit) && cleaned.length >= 12) {
                return null
            }
            if (cleaned.startsWith("申请电子") || cleaned.startsWith("在此商户") || cleaned.startsWith("对账单有疑问")) {
                return null
            }
            return cleaned
        }
        fun isItemSectionBoundary(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed in addressSectionHeaders || trimmed in addressSectionEndMarkers) return true
            if (orderTotalLabels.any { trimmed == it || trimmed.startsWith("$it:") || trimmed.startsWith("$it：") || trimmed.startsWith("$it ") }) return true
            if (isMetadataLine(trimmed)) return true
            if (trimmed in setOf(
                    "账单服务", "对此订单有疑问", "对该账单发起投诉", "对账单有疑问联系客服",
                    "申请电子回单", "申请电子凭证", "在此商户的交易", "往来记录",
                    "联系商家", "致电商家", "联系骑手", "申请售后", "再来一单", "查看物流",
                    "剩余商品", "赠品", "打包费", "用户配送费", "配送费", "餐盒费", "准时宝", "放心吃",
                ) ||
                trimmed.startsWith("已享") ||
                trimmed.startsWith("本单成长值")
            ) return true
            return false
        }
        fun isSkippableItemNoise(raw: String): Boolean {
            val cleaned = WeChatPaymentParser.maskSensitiveCards(raw).trim()
            if (cleaned.isEmpty()) return true
            if (cleaned == merchant || cleaned in setOf(
                    "收藏", "展开", "收起", "进商家粉丝群", "进店逛逛", "去评价",
                    "免配送费", "白金会员免费", "商家赠送",
                )
            ) return true
            if (itemCountSummaryNoiseRegex.matches(cleaned)) return true
            if (itemBareNumberNoiseRegex.matches(cleaned)) return true
            if (itemSpecPortionNoiseRegex.matches(cleaned)) return true
            if (orderDetailStatusNoiseRegex.matches(cleaned)) return true
            if (WeChatPaymentParser.isDiscountLine(cleaned) || commerceExtraDiscountKeywords.any { cleaned.contains(it) }) return true
            if (WeChatPaymentParser.amountLineNoiseRegex.matches(cleaned) ||
                WeChatPaymentParser.currencyAmountRegex.matches(cleaned) ||
                WeChatPaymentParser.yuanAmountRegex.matches(cleaned) ||
                isBareActualPaidLine(cleaned)
            ) return true
            return false
        }
        for (label in itemOrderLabels) {
            for (i in lines.indices) {
                if (WeChatPaymentParser.isNoteValue(lines, i)) continue
                val line = lines[i]
                // Skip "订单详情" when it is the very top page title of an order detail page rather than an item block header.
                if (label == "订单详情" && i == 0 && lines.any { it == "商品费用" || it == "订单信息" }) continue
                if (line == label || line.startsWith("$label:") || line.startsWith("$label：")) {
                    val inline = line.removePrefix(label).trimStart(':', '：', ' ')
                    val inlineItem = sanitizeItem(inline)?.takeUnless(::isSkippableItemNoise)
                    if (inlineItem != null) {
                        results.add(inlineItem)
                    } else {
                        val scanEnd = minOf(i + 35, lines.size)
                        for (j in (i + 1) until scanEnd) {
                            val candidate = lines[j].trim()
                            if (candidate.isEmpty()) continue
                            if (candidate in itemOrderLabels) break
                            if (isItemSectionBoundary(candidate)) break
                            if (isSkippableItemNoise(candidate)) continue
                            sanitizeItem(candidate)?.let { item ->
                                if (results.size < 8) results.add(item)
                            }
                        }
                    }
                }
            }
        }
        return results.toList()
    }

    private fun isMetadataLine(line: String): Boolean =
        WeChatPaymentParser.isNonAmountMetadataLine(line) ||
            multiPlatformMetadataPrefixes.any { line.startsWith(it) }

    private fun isNonMerchantLine(line: String): Boolean =
        WeChatPaymentParser.isDiscountLine(line) ||
            commerceExtraDiscountKeywords.any { line.contains(it) } ||
            isMetadataLine(line)

    private fun sanitizeMerchant(raw: String): String? {
        val text = WeChatPaymentParser.maskSensitiveCards(raw).trim()
        if (text.length !in 2..64) return null
        if (text in genericNonMerchantWords || WeChatPaymentParser.isPaymentSettingNotice(text)) return null
        if (WeChatPaymentParser.isNoteField(text) || multiPlatformMetadataPrefixes.any { text.startsWith(it) }) return null
        if (orderDetailStatusNoiseRegex.matches(text)) return null
        if (membershipBadgeNoiseRegex.matches(text)) return null
        if (maskedPhoneOrContactRegex.containsMatchIn(text)) return null
        if (isWebViewImageNoise(text)) return null
        if (WeChatPaymentParser.amountLineNoiseRegex.matches(text) ||
            WeChatPaymentParser.expenseSummaryHeaderRegex.matches(text) ||
            WeChatPaymentParser.incomeSummaryHeaderRegex.matches(text)
        ) return null
        if (WeChatPaymentParser.currencyAmountRegex.containsMatchIn(text) ||
            WeChatPaymentParser.yuanAmountRegex.containsMatchIn(text)
        ) {
            return null
        }
        if (WeChatPaymentParser.fullDateTimeSecRegex.containsMatchIn(text) ||
            WeChatPaymentParser.cnDateTimeRegex.containsMatchIn(text)
        ) {
            return null
        }
        if (text.startsWith("****") || text.contains("尾号****") ||
            text.contains("储蓄卡") || text.contains("借记卡") || text.contains("信用卡")
        ) {
            return null
        }
        if (text.startsWith("本单使用") ||
            text.startsWith("点击查看") ||
            text.contains("近期账单") ||
            text.contains("支付成功") ||
            text.contains("付款成功") ||
            text.contains("美团借钱") ||
            text.contains("借款成功")
        ) {
            return null
        }
        if (WeChatPaymentParser.tradeIdValueRegex.matches(text) && text.any(Char::isDigit) && text.length >= 12) {
            return null
        }
        if (text.all { !it.isLetterOrDigit() }) return null
        if (promoAnchorNoiseMarkers.any { text.contains(it) }) return null
        return text
    }
}
