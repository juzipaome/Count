package dev.count.ledger.ui

internal data class AccountPreset(val id: String, val name: String, val iconKey: String)

// UI templates populate existing editable fields; they are not financial account types.
internal val accountPresets = mapOf(
    "BANK" to listOf(
        AccountPreset("icbc", "中国工商银行储蓄卡", "brand:icbc"),
        AccountPreset("ccb", "中国建设银行储蓄卡", "brand:ccb"),
        AccountPreset("abc", "中国农业银行储蓄卡", "brand:abc"),
        AccountPreset("boc", "中国银行储蓄卡", "brand:boc"),
        AccountPreset("cmb", "招商银行储蓄卡", "brand:cmb"),
        AccountPreset("bocom", "交通银行储蓄卡", "brand:bocom"),
        AccountPreset("psbc", "中国邮政储蓄银行储蓄卡", "brand:psbc"),
        AccountPreset("cib", "兴业银行储蓄卡", "brand:cib"),
        AccountPreset("ceb", "中国光大银行储蓄卡", "brand:ceb"),
        AccountPreset("pab", "平安银行储蓄卡", "brand:pab"),
        AccountPreset("spdb", "浦发银行储蓄卡", "brand:spdb"),
        AccountPreset("citic", "中信银行储蓄卡", "brand:citic"),
        AccountPreset("cmbc", "民生银行储蓄卡", "brand:cmbc"),
        AccountPreset("gdb", "广发银行储蓄卡", "brand:gdb"),
        AccountPreset("hxb", "华夏银行储蓄卡", "brand:hxb"),
        AccountPreset("czb", "浙商银行储蓄卡", "brand:czb"),
        AccountPreset("cbhb", "渤海银行储蓄卡", "brand:cbhb"),
        AccountPreset("hfb", "恒丰银行储蓄卡", "brand:hfb"),
        AccountPreset("bob", "北京银行储蓄卡", "brand:bob"),
        AccountPreset("bos", "上海银行储蓄卡", "brand:bos"),
        AccountPreset("jsb", "江苏银行储蓄卡", "brand:jsb"),
        AccountPreset("nbcb", "宁波银行储蓄卡", "brand:nbcb"),
        AccountPreset("njcb", "南京银行储蓄卡", "brand:njcb"),
        AccountPreset("hzb", "杭州银行储蓄卡", "brand:hzb"),
        AccountPreset("bocd", "成都银行储蓄卡", "brand:bocd"),
        AccountPreset("gzcb", "广州银行储蓄卡", "brand:gzcb"),
        AccountPreset("cscb", "长沙银行储蓄卡", "brand:cscb"),
        AccountPreset("hsbank", "徽商银行储蓄卡", "brand:hsbank"),
        AccountPreset("bjrcb", "北京农商银行储蓄卡", "brand:bjrcb"),
        AccountPreset("srcb", "上海农商银行储蓄卡", "brand:srcb"),
        AccountPreset("cqrcb", "重庆农商银行储蓄卡", "brand:cqrcb"),
        AccountPreset("hsbc", "汇丰银行储蓄卡", "brand:hsbc"),
        AccountPreset("sc", "渣打银行储蓄卡", "brand:sc"),
        AccountPreset("hangseng", "恒生银行储蓄卡", "brand:hangseng"),
        AccountPreset("citibank", "花旗银行储蓄卡", "brand:citibank"),
        AccountPreset("dbs", "星展银行储蓄卡", "brand:dbs"),
    ),
    "WALLET" to listOf(
        AccountPreset("alipay", "支付宝", "brand:alipay"),
        AccountPreset("wechat", "微信钱包", "brand:wechat"),
        AccountPreset("yuebao", "余额宝", "brand:yuebao"),
        AccountPreset("lingqiantong", "零钱通", "brand:lingqiantong"),
        AccountPreset("xiaohebao", "支付宝小荷包", "brand:xiaohebao"),
        AccountPreset("qq", "QQ钱包", "brand:qq"),
        AccountPreset("unionpay", "云闪付", "brand:unionpay"),
        AccountPreset("ecny", "数字人民币", "brand:ecny"),
        AccountPreset("bestpay", "翼支付", "brand:bestpay"),
        AccountPreset("duoduo", "多多钱包", "brand:duoduo"),
        AccountPreset("yulibao", "余利宝", "brand:yulibao"),
        AccountPreset("xiaomi", "小米钱包", "brand:xiaomi"),
        AccountPreset("huawei", "华为钱包", "brand:huawei"),
        AccountPreset("applepay", "Apple Pay", "brand:applepay"),
        AccountPreset("baidu", "度小满", "brand:baidu"),
        AccountPreset("weibo", "微博钱包", "brand:weibo"),
        AccountPreset("paypal", "PayPal", "brand:paypal"),
    ),
    "PLATFORM" to listOf(
        AccountPreset("taobao", "淘宝", "brand:taobao"),
        AccountPreset("pinduoduo", "拼多多", "brand:duoduo"),
        AccountPreset("jd", "京东", "brand:jd"),
        AccountPreset("meituan", "美团", "brand:meituan"),
        AccountPreset("douyin", "抖音", "brand:douyin"),
        AccountPreset("xiaohongshu", "小红书", "brand:xiaohongshu"),
        AccountPreset("kuaishou", "快手", "brand:kuaishou"),
        AccountPreset("bilibili", "哔哩哔哩", "brand:bilibili"),
        AccountPreset("eleme", "饿了么", "brand:eleme"),
        AccountPreset("dianping", "大众点评", "brand:dianping"),
        AccountPreset("xianyu", "闲鱼", "brand:xianyu"),
        AccountPreset("didi", "滴滴出行", "brand:didi"),
        AccountPreset("ctrip", "携程", "brand:ctrip"),
        AccountPreset("apple", "Apple 账户", "brand:apple"),
        AccountPreset("steam", "Steam", "brand:steam"),
        AccountPreset("playstation", "PlayStation", "brand:playstation"),
        AccountPreset("netease", "网易云音乐", "brand:netease"),
        AccountPreset("campus", "校园卡", "brand:campus"),
        AccountPreset("transit", "公交地铁卡", "brand:transit"),
        AccountPreset("etc", "ETC", "brand:etc"),
    ),
)

internal object BankCardTailNameHelper {
    private val parenTailRegex = Regex("""^(.+?)\s*[（(]\s*(?:(?:尾号|卡号)\s*[:：]?\s*)?(\d{4})\s*[)）]$""")
    private val labeledTailRegex = Regex("""^(.+?)\s*(?:尾号|卡号)\s*[:：]?\s*(\d{4})$""")
    private val separatedTailRegex = Regex("""^(.+?)(?:\s+|[-_·•/])(\d{4})$""")
    private val attachedTailRegex = Regex("""^(.+?[^\d\s])(\d{4})$""")

    fun sanitizeTail4Input(raw: String): String {
        val sb = StringBuilder(4)
        for (ch in raw) {
            val ascii = when (ch) {
                in '0'..'9' -> ch
                in '０'..'９' -> ('0'.code + (ch.code - '０'.code)).toChar()
                else -> continue
            }
            sb.append(ascii)
            if (sb.length == 4) break
        }
        return sb.toString()
    }

    fun validateTail4(accountType: String, tail4: String): String? {
        if (accountType != "BANK" || tail4.isEmpty()) return null
        val clean = sanitizeTail4Input(tail4)
        return if (clean.length == 4 && clean == tail4) null else "银行卡尾号请填写 4 位数字，或留空"
    }

    fun split(rawName: String, accountType: String): Pair<String, String> {
        val trimmed = rawName.trim()
        if (accountType != "BANK" || trimmed.isEmpty()) return trimmed to ""
        val normalized = normalizeDigits(trimmed)
        for (regex in listOf(parenTailRegex, labeledTailRegex, separatedTailRegex, attachedTailRegex)) {
            val match = regex.matchEntire(normalized) ?: continue
            val baseLen = match.groupValues[1].trimEnd().length
            val tail = match.groupValues[2]
            if (baseLen > 0) {
                return trimmed.substring(0, baseLen).trimEnd() to tail
            }
        }
        return trimmed to ""
    }

    fun combine(baseName: String, cardTail4: String, accountType: String): String {
        val trimmedBase = baseName.trim()
        if (trimmedBase.isEmpty()) return ""
        if (accountType != "BANK") return trimmedBase
        val cleanTail = sanitizeTail4Input(cardTail4)
        if (cleanTail.length != 4) return trimmedBase
        val (existingBase, existingTail) = split(trimmedBase, "BANK")
        if (existingTail == cleanTail && existingBase.isNotEmpty()) {
            return "$existingBase($cleanTail)"
        }
        return "$trimmedBase($cleanTail)"
    }

    fun bankTailSuffix(rawName: String, accountType: String): Pair<String, String>? {
        if (accountType != "BANK") return null
        val (base, tail) = split(rawName, accountType)
        if (base.isEmpty() || tail.length != 4) return null
        return base to "($tail)"
    }

    fun ellipsizeMiddleAccountName(
        rawName: String,
        accountType: String,
        maxWidthPx: Float,
        measure: (String) -> Float,
    ): String {
        if (maxWidthPx <= 0f || measure(rawName) <= maxWidthPx) return rawName
        val (base, tail) = bankTailSuffix(rawName, accountType) ?: return rawName
        val suffix = "…$tail"
        if (measure(suffix) >= maxWidthPx) return tail
        var low = 0
        var high = base.length
        while (low < high) {
            val mid = (low + high + 1) / 2
            val candidate = base.substring(0, mid).trimEnd() + suffix
            if (measure(candidate) <= maxWidthPx) low = mid else high = mid - 1
        }
        return if (low == 0) tail else base.substring(0, low).trimEnd() + suffix
    }

    private fun normalizeDigits(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            sb.append(if (ch in '０'..'９') ('0'.code + (ch.code - '０'.code)).toChar() else ch)
        }
        return sb.toString()
    }
}
