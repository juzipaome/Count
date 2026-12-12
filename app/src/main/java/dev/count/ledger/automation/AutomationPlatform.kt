package dev.count.ledger.automation

enum class AutomationPlatform(
    val id: String,
    val displayName: String,
    val shortName: String,
    val primaryPackage: String,
    val packages: Set<String>,
    val settingsKey: String,
    val isWallet: Boolean,
) {
    WECHAT(
        id = "WECHAT",
        displayName = "微信支付",
        shortName = "微信",
        primaryPackage = "com.tencent.mm",
        packages = setOf("com.tencent.mm"),
        settingsKey = "auto_record_wechat_enabled",
        isWallet = true,
    ),
    ALIPAY(
        id = "ALIPAY",
        displayName = "支付宝",
        shortName = "支付宝",
        primaryPackage = "com.eg.android.AlipayGphone",
        packages = setOf("com.eg.android.AlipayGphone"),
        settingsKey = "auto_record_alipay_enabled",
        isWallet = true,
    ),
    MEITUAN(
        id = "MEITUAN",
        displayName = "美团",
        shortName = "美团",
        primaryPackage = "com.sankuai.meituan",
        packages = setOf("com.sankuai.meituan", "com.sankuai.meituan.takeoutnew"),
        settingsKey = "auto_record_meituan_enabled",
        isWallet = false,
    ),
    TAOBAO(
        id = "TAOBAO",
        displayName = "淘宝",
        shortName = "淘宝",
        primaryPackage = "com.taobao.taobao",
        packages = setOf("com.taobao.taobao"),
        settingsKey = "auto_record_taobao_enabled",
        isWallet = false,
    ),
    DOUYIN(
        id = "DOUYIN",
        displayName = "抖音",
        shortName = "抖音",
        primaryPackage = "com.ss.android.ugc.aweme",
        packages = setOf("com.ss.android.ugc.aweme"),
        settingsKey = "auto_record_douyin_enabled",
        isWallet = false,
    ),
    PINDUODUO(
        id = "PINDUODUO",
        displayName = "拼多多",
        shortName = "拼多多",
        primaryPackage = "com.xunmeng.pinduoduo",
        packages = setOf("com.xunmeng.pinduoduo"),
        settingsKey = "auto_record_pinduoduo_enabled",
        isWallet = false,
    ),
    JD(
        id = "JD",
        displayName = "京东",
        shortName = "京东",
        primaryPackage = "com.jingdong.app.mall",
        packages = setOf("com.jingdong.app.mall"),
        settingsKey = "auto_record_jd_enabled",
        isWallet = false,
    );

    fun defaultOperationKeyPrefix(): String = "auto-${id.lowercase()}-"

    companion object {
        val allPackages: Set<String> = entries.flatMapTo(LinkedHashSet()) { it.packages }

        fun fromPackage(packageName: String?): AutomationPlatform? {
            val pkg = packageName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { pkg in it.packages }
        }

        fun fromId(id: String?): AutomationPlatform? {
            val normalized = id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.id.equals(normalized, ignoreCase = true) }
        }

        fun fromOperationKey(operationKey: String?): AutomationPlatform? {
            val key = operationKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { key.startsWith(it.defaultOperationKeyPrefix()) }
        }
    }
}
