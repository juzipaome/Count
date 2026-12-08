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
    ),
    "WALLET" to listOf(
        AccountPreset("alipay", "支付宝", "brand:alipay"),
        AccountPreset("wechat", "微信钱包", "brand:wechat"),
        AccountPreset("yuebao", "余额宝", "brand:yuebao"),
        AccountPreset("lingqiantong", "零钱通", "brand:lingqiantong"),
        AccountPreset("qq", "QQ钱包", "brand:qq"),
        AccountPreset("unionpay", "云闪付", "brand:unionpay"),
        AccountPreset("ecny", "数字人民币", "brand:ecny"),
        AccountPreset("bestpay", "翼支付", "brand:bestpay"),
        AccountPreset("duoduo", "多多钱包", "brand:duoduo"),
        AccountPreset("yulibao", "余利宝", "brand:yulibao"),
    ),
)
