package dev.count.ledger.automation

/** Page order and literal, allowlisted neighbours only. No local amount or transaction prediction. */
@ConsistentCopyVisibility
data class PaymentAmount private constructor(
    val line: Int,
    val value: String,
    val minor: Long,
    val label: String?,
    val before: String?,
    val after: String?,
) {
    internal fun encode() = listOf(line, value, label.orEmpty(), before.orEmpty(), after.orEmpty()).joinToString("|")

    companion object {
        internal const val MAX_OPTIONS = 8
        private val labels = setOf(
            "到账金额", "收款金额", "转账金额", "账单金额", "交易金额", "订单金额", "订单总额", "商品金额",
            "商品总额", "总价", "原价", "实退金额", "实际退款",
            "退款金额", "退回金额", "已退款", "退款", "原订单金额", "部分退款", "优惠金额", "优惠合计", "共优惠",
            "立减", "优惠", "手续费", "服务费", "运费", "商品总价", "订单原价", "原支付金额", "实际到账",
            "支付优惠", "配送费", "打包费", "餐盒费", "神券", "券后", "已省", "共省", "立省", "合计省",
            "随机立减", "蚂蚁积分", "积分抵扣", "店铺优惠", "平台优惠", "津贴", "满减", "红包抵扣",
            "总优惠", "优惠总额", "已优惠", "共减", "共计省", "折扣", "消费金", "券抵扣",
        ) + MultiPlatformPaymentParser.commerceActualPaidLabels + MultiPlatformPaymentParser.consumerRedPacketDiscountKeywords
        private val benefit = Regex("""(?:支付宝|微信|平台|消费|网上消费|商家|活动|店铺|已退回|退回)?(?:红包|优惠券|代金券|消费券)(?:已?(?:退回|返还|退还))?""")
        private val price = Regex("""[+-]?\s*¥?\s*(${WeChatPaymentParser.MONEY_VALUE})\s*元?""")
        private val row = Regex("""^([^\d¥+\-:： ]{0,16})[:： ]*([+\-¥\d].*)$""")
        private val statuses = setOf("退款成功", "已退款", "退款完成", "交易成功", "支付成功", "收款成功", "已收款", "付款成功", "已付款", "已支付",
            "买家已付款", "宝贝已付款", "交易完成", "支付完成", "扣款成功", "已部分退款", "已全额退款")
        private val context = statuses + setOf("支付凭据", "账单详情", "关联记录", "查看原账单", "当前状态", "支付方式", "付款方式", "退款方式", "收款方式", "创建时间", "支付时间", "退款时间")

        internal fun status(lines: List<String>): String? = lines.indices.firstOrNull {
            lines[it] in statuses && !WeChatPaymentParser.isNoteValue(lines, it)
        }?.let(lines::get)

        private fun isLabel(text: String) = text in labels || benefit.matches(text)

        private fun candidate(line: Int, value: String, label: String?, before: String?, after: String?): PaymentAmount? {
            if (line <= 0 || value.length > 24 || label != null && !isLabel(label)) return null
            val match = price.matchEntire(value) ?: return null
            if (label == null && (line > 6 || value.all(Char::isDigit) ||
                    before !in statuses && before != "支付凭据" && after !in statuses && after != "当前状态")) return null
            val decimal = match.groupValues[1].replace(",", "").replace("，", "")
            if (decimal.substringBefore('.').length > 9) return null
            val minor = WeChatPaymentParser.parseMinor(decimal) ?: return null
            return PaymentAmount(line, value, minor, label, before?.takeIf { it in context }, after?.takeIf { it in context })
        }

        internal fun read(text: String): PaymentAmount? {
            val fields = text.split('|', limit = 5)
            if (fields.size != 5) return null
            return candidate(fields[0].toIntOrNull() ?: return null, fields[1], fields[2].ifEmpty { null }, fields[3], fields[4])
        }

        internal fun collect(lines: List<String>): List<PaymentAmount> {
            val result = mutableListOf<PaymentAmount>()
            for ((i, line) in lines.withIndex()) {
                if (WeChatPaymentParser.isNoteValue(lines, i) || WeChatPaymentParser.isNoteField(line)) continue
                val match = row.matchEntire(line) ?: continue
                val prefix = match.groupValues[1]
                val value = match.groupValues[2].removeSuffix("（已优惠）").removeSuffix("(已优惠)").trimEnd()
                val previous = lines.getOrNull(i - 1).orEmpty().trimEnd(':', '：', ' ')
                val next = lines.getOrNull(i + 1)
                val label = when {
                    prefix.isNotEmpty() -> prefix
                    WeChatPaymentParser.isNoteValue(lines, i - 1) -> null
                    else -> previous.takeIf(::isLabel)
                }
                if (label == null && (result.isNotEmpty() || previous.contains("余额") || previous.contains("额度") ||
                        previous.contains("尾号") || previous.contains("单号") ||
                        previous !in statuses && WeChatPaymentParser.isNonAmountMetadataLine(previous))) continue
                val before = previous.takeUnless { WeChatPaymentParser.isNoteValue(lines, i - 1) }
                result += candidate(i + 1, value, label, before, next) ?: continue
                if (result.size > MAX_OPTIONS) return emptyList()
            }
            return result.takeIf { it.size > 1 }.orEmpty()
        }
    }
}
