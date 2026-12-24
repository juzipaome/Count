package dev.count.ledger.automation

import dev.count.ledger.data.Account

object WeChatAccountMatcher {
    private val fourDigitRegex = Regex("""(?<!\d)\d{4}(?!\d)""")
    private val combinedSplitRegex = Regex("""[+、/]|及|和""")
    private val maskSuffixRegex = Regex("""[（(]\s*(?:尾号\s*)?\*{2,}\s*[)）]""")
    private val maskLabelRegex = Regex("""(?:尾号|卡号)\s*[:：]?\s*\*{2,}""")
    private val trailingParenRegex = Regex("""[（(][^()（）]*[)）]$""")
    private val whitespaceRegex = Regex("""\s+""")

    private val exactLingqianNames = setOf("零钱", "微信零钱", "零钱余额")
    private val secondaryWalletNames = setOf("微信钱包", "微信", "微信支付")
    private val exactAlipayNames = setOf("支付宝余额", "支付宝账户余额")
    private val secondaryAlipayNames = setOf("支付宝", "支付宝钱包")
    private val pinduoduoWalletNames = setOf("多多钱包", "多多钱包余额", "拼多多钱包", "拼多多余额", "多多零钱")
    private val jdWalletNames = setOf("京东钱包", "京东钱包余额", "京东零钱", "京东小金库", "小金库")
    private val genericThirdPartyWalletNames = setOf("微信", "微信支付", "微信钱包", "支付宝", "支付宝支付")
    private val creditChannelMarkers = listOf(
        "花呗", "借呗", "白条", "美团月付", "抖音月付", "月付", "先用后付", "分付", "信用购",
    )
    private val genericCardWords = setOf("储蓄卡", "借记卡", "信用卡", "贷记卡", "银行卡", "银行")
    private val channelIndicatorTokens = listOf(
        "零钱通", "零钱", "微信", "钱包", "银行", "储蓄卡", "借记卡", "信用卡", "贷记卡",
        "银行卡", "亲属卡", "分付", "数字人民币", "云闪付", "余额",
    )

    // Longer aliases must match first so e.g. "中国工商银行" never collides with "中国银行".
    private val bankAliases: List<Pair<String, String>> = listOf(
        "中国邮政储蓄银行" to "BANK_PSBC",
        "上海浦东发展银行" to "BANK_SPDB",
        "中国工商银行" to "BANK_ICBC",
        "中国建设银行" to "BANK_CCB",
        "中国农业银行" to "BANK_ABC",
        "中国光大银行" to "BANK_CEB",
        "中国民生银行" to "BANK_CMBC",
        "中国邮政储蓄" to "BANK_PSBC",
        "邮政储蓄银行" to "BANK_PSBC",
        "浦东发展银行" to "BANK_SPDB",
        "广东发展银行" to "BANK_GDB",
        "工商银行" to "BANK_ICBC",
        "建设银行" to "BANK_CCB",
        "农业银行" to "BANK_ABC",
        "中国银行" to "BANK_BOC",
        "招商银行" to "BANK_CMB",
        "交通银行" to "BANK_BOCOM",
        "邮储银行" to "BANK_PSBC",
        "邮政银行" to "BANK_PSBC",
        "邮政储蓄" to "BANK_PSBC",
        "中国邮政" to "BANK_PSBC",
        "兴业银行" to "BANK_CIB",
        "光大银行" to "BANK_CEB",
        "平安银行" to "BANK_PAB",
        "中信银行" to "BANK_CITIC",
        "浦发银行" to "BANK_SPDB",
        "民生银行" to "BANK_CMBC",
        "广发银行" to "BANK_GDB",
        "华夏银行" to "BANK_HXB",
        "浙商银行" to "BANK_CZB",
        "渤海银行" to "BANK_CBHB",
        "恒丰银行" to "BANK_HFB",
        "北京银行" to "BANK_BOB",
        "上海银行" to "BANK_BOS",
        "江苏银行" to "BANK_JSB",
        "宁波银行" to "BANK_NBCB",
        "南京银行" to "BANK_NJCB",
        "杭州银行" to "BANK_HZB",
        "微众银行" to "BANK_WEBANK",
        "网商银行" to "BANK_MYBANK",
        "徽商银行" to "BANK_HSBANK",
        "汇丰银行" to "BANK_HSBC",
        "渣打银行" to "BANK_SC",
        "恒生银行" to "BANK_HANGSENG",
        "花旗银行" to "BANK_CITI",
        "星展银行" to "BANK_DBS",
        "工行" to "BANK_ICBC",
        "建行" to "BANK_CCB",
        "农行" to "BANK_ABC",
        "中行" to "BANK_BOC",
        "招行" to "BANK_CMB",
        "交行" to "BANK_BOCOM",
        "邮储" to "BANK_PSBC",
        "兴行" to "BANK_CIB",
        "光大" to "BANK_CEB",
        "浦发" to "BANK_SPDB",
        "广发" to "BANK_GDB",
    ).sortedByDescending { it.first.length }

    // Unambiguous bank stems when paired with a card suffix or 4-digit card tail
    // (e.g. "邮政卡7673", "工商储蓄卡1234", "招商7673").
    private val bankCardStemAliases: Map<String, String> = mapOf(
        "工商" to "BANK_ICBC",
        "中国工商" to "BANK_ICBC",
        "建设" to "BANK_CCB",
        "中国建设" to "BANK_CCB",
        "农业" to "BANK_ABC",
        "中国农业" to "BANK_ABC",
        "招商" to "BANK_CMB",
        "交通" to "BANK_BOCOM",
        "邮政" to "BANK_PSBC",
        "中国邮政" to "BANK_PSBC",
        "兴业" to "BANK_CIB",
        "平安" to "BANK_PAB",
        "中信" to "BANK_CITIC",
        "民生" to "BANK_CMBC",
        "中国民生" to "BANK_CMBC",
        "华夏" to "BANK_HXB",
        "浙商" to "BANK_CZB",
        "渤海" to "BANK_CBHB",
        "恒丰" to "BANK_HFB",
        "微众" to "BANK_WEBANK",
        "网商" to "BANK_MYBANK",
        "徽商" to "BANK_HSBANK",
        "汇丰" to "BANK_HSBC",
        "渣打" to "BANK_SC",
        "恒生" to "BANK_HANGSENG",
        "花旗" to "BANK_CITI",
        "星展" to "BANK_DBS",
    )

    internal fun compatibleTransferCandidate(hint: String, tail: String?, account: Account, platform: AutomationPlatform): Boolean {
        if (isCreditCardText(account.name) || creditChannelMarkers.any(account.name::contains) || "亲属卡" in account.name) {
            return false
        }
        if (isCombinedPaymentHint(hint) || creditChannelMarkers.any(hint::contains) ||
            !passesTail4Guard(tail, account.name) ||
            !passesPolarityGuard(isCreditCardText(hint), isDebitCardText(hint), account.name) ||
            // A custom account label is not a second payment channel. Only compare known channel signatures.
            (parseChannelSignature(account.name, null, platform).sourceKind != ChannelSourceKind.OTHER &&
                channelsConflict(hint, tail, account.name, null, platform))) return false
        val bank = extractBankIdentity(hint)
        val candidateBank = extractBankIdentity(account.name)
        if (bank != null || tail != null || hint.contains("银行卡")) {
            if (account.accountType !in setOf("BANK", "OTHER") || bank != null && candidateBank != null && bank != candidateBank)
                return false
            val abbreviation = Regex("""(?i)(?<![a-z])(ICBC|CCB|ABC|BOC|CMB|BOCOM|PSBC|SPDB|CITIC|CIB|CEB|CMBC)(?![a-z])""")
                .find(account.name)?.value?.uppercase()
            return bank != null && (candidateBank == bank || (abbreviation != null && bank == "BANK_$abbreviation")) ||
                (tail != null && tail in extract4DigitGroups(account.name) && abbreviation == null)
        }
        if (account.accountType !in setOf("WALLET", "PLATFORM", "OTHER")) return false
        val name = account.name
        return when {
            "小荷包" in hint -> "荷包" in name || "攒钱" in name
            "零钱通" in hint -> "零钱通" in name
            "零钱" in hint -> "零钱通" !in name && ("微信" in name || "零钱" in name || "WeChat" in name)
            "余额宝" in hint -> "余额宝" in name
            "支付宝" in hint || hint == "余额" -> "余额宝" !in name && "荷包" !in name &&
                ("支付宝" in name || "Alipay" in name)
            else -> false
        }
    }

    fun matchAccount(
        paymentChannelHint: String?,
        ephemeralCardTail4: String?,
        accounts: List<Account>,
        platform: AutomationPlatform? = null,
    ): Account? {
        val hintRaw = paymentChannelHint?.trim()?.trimEnd('>', '›', '»', '＞', ' ')?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val activeAccounts = accounts.filter { !it.archived && it.nature == "ASSET" }
        if (activeAccounts.isEmpty()) return null

        if (isCombinedPaymentHint(hintRaw)) return null
        if (creditChannelMarkers.any { hintRaw.contains(it) }) return null

        val hintHasCredit = isCreditCardText(hintRaw)
        val hintHasDebit = isDebitCardText(hintRaw)
        val validCandidates = activeAccounts.filter { account ->
            passesPolarityGuard(hintHasCredit, hintHasDebit, account.name) &&
                passesTail4Guard(ephemeralCardTail4, account.name)
        }
        if (validCandidates.isEmpty()) return null

        val hintCore = stripMaskAndTrailingParen(hintRaw)
        val hintNorm = normalizeChannelName(hintCore)

        // 0. 余额宝 must be checked before 支付宝余额 and must never fall back to 支付宝.
        if (hintRaw.contains("余额宝") || hintCore.contains("余额宝")) {
            val yebMatches = validCandidates.filter { normalizeChannelName(it.name).contains("余额宝") }
            if (yebMatches.size <= 1) return yebMatches.singleOrNull()
            val exactYeb = yebMatches.filter {
                normalizeChannelName(it.name) in setOf("余额宝", "支付宝余额宝")
            }
            return exactYeb.singleOrNull()
        }

        // 0b. 支付宝余额 / 支付宝账户余额 (or Alipay-context 余额 / 账户余额 / 支付宝).
        if (hintNorm in exactAlipayNames ||
            (platform == AutomationPlatform.ALIPAY && hintNorm in setOf("余额", "账户余额", "支付宝"))
        ) {
            val eligible = validCandidates.filter { account ->
                val n = normalizeChannelName(account.name)
                !n.contains("余额宝") &&
                    !n.contains("花呗") &&
                    !n.contains("借呗") &&
                    !n.contains("信用卡") &&
                    !n.contains("贷记卡")
            }
            val tier1a = eligible.filter { normalizeChannelName(it.name) in exactAlipayNames }
            if (tier1a.isNotEmpty()) return tier1a.singleOrNull()

            val tier1b = eligible.filter { normalizeChannelName(it.name) in secondaryAlipayNames }
            if (tier1b.isNotEmpty()) return tier1b.singleOrNull()

            val tier2 = eligible.filter { normalizeChannelName(it.name).contains("支付宝") }
            return tier2.singleOrNull()
        }

        // 1. 零钱通 must be checked before 零钱 and must never fall back to 微信钱包 / 零钱.
        if (hintRaw.contains("零钱通") || hintCore.contains("零钱通")) {
            val lqtMatches = validCandidates.filter { normalizeChannelName(it.name).contains("零钱通") }
            if (lqtMatches.size <= 1) return lqtMatches.singleOrNull()
            val exactLqt = lqtMatches.filter {
                normalizeChannelName(it.name) in setOf("零钱通", "微信零钱通")
            }
            return exactLqt.singleOrNull()
        }

        // 2. 零钱 / 微信零钱 / 微信钱包 / 零钱余额 (never matches 零钱通 / 信用卡 / 亲属卡 / 分付).
        if (hintNorm in exactLingqianNames || hintNorm == "微信钱包") {
            val eligible = validCandidates.filter { account ->
                val n = normalizeChannelName(account.name)
                !n.contains("零钱通") &&
                    !n.contains("信用卡") &&
                    !n.contains("贷记卡") &&
                    !n.contains("亲属卡") &&
                    !n.contains("分付")
            }
            val tier1a = eligible.filter { normalizeChannelName(it.name) in exactLingqianNames }
            if (tier1a.isNotEmpty()) return tier1a.singleOrNull()

            val tier1b = eligible.filter { normalizeChannelName(it.name) in secondaryWalletNames }
            if (tier1b.isNotEmpty()) return tier1b.singleOrNull()

            val tier2 = eligible.filter {
                val n = normalizeChannelName(it.name)
                n.contains("微信") || n.contains("零钱")
            }
            return tier2.singleOrNull()
        }

        // 2b. 多多钱包 / 多多钱包余额 / 多多零钱 (excludes credit / 先用后付).
        if (hintNorm in pinduoduoWalletNames ||
            (platform == AutomationPlatform.PINDUODUO && hintNorm in setOf("钱包余额", "账户余额", "余额"))
        ) {
            val eligible = validCandidates.filter { account ->
                val n = normalizeChannelName(account.name)
                !n.contains("先用后付") && !n.contains("月付") && !n.contains("信用卡") && !n.contains("贷记卡")
            }
            val exact = eligible.filter { normalizeChannelName(it.name) in pinduoduoWalletNames }
            if (exact.isNotEmpty()) return exact.singleOrNull()
            return eligible.filter {
                val n = normalizeChannelName(it.name)
                n.contains("多多钱包") || n.contains("拼多多")
            }.singleOrNull()
        }

        // 2b-2. 京东钱包 / 京东小金库 (excludes 白条 / 信用卡).
        if (hintNorm in jdWalletNames ||
            (platform == AutomationPlatform.JD && hintNorm in setOf("钱包余额", "账户余额", "余额"))
        ) {
            val eligible = validCandidates.filter { account ->
                val n = normalizeChannelName(account.name)
                !n.contains("白条") && !n.contains("信用卡") && !n.contains("贷记卡")
            }
            val exact = eligible.filter { normalizeChannelName(it.name) in jdWalletNames }
            if (exact.isNotEmpty()) return exact.singleOrNull()
            return eligible.filter {
                val n = normalizeChannelName(it.name)
                n.contains("京东钱包") || n.contains("京东小金库") || n.contains("小金库")
            }.singleOrNull()
        }

        // 2c. 支付宝小荷包 / 小荷包账户匹配.
        if (hintCore.contains("小荷包") || hintNorm.contains("小荷包")) {
            val eligible = validCandidates.filter { account ->
                val n = normalizeChannelName(account.name)
                !n.contains("花呗") && !n.contains("借呗") && !n.contains("信用卡") && !n.contains("贷记卡")
            }
            val fullHintNorm = normalizeChannelName(hintRaw)
            val innerName = extractInnerParenText(hintRaw)?.let(::normalizeChannelName)
            val tier1 = eligible.filter {
                val n = normalizeChannelName(it.name)
                n == fullHintNorm || (innerName != null && n == innerName)
            }
            if (tier1.isNotEmpty()) return tier1.singleOrNull()
            val tier2 = eligible.filter {
                val n = normalizeChannelName(it.name)
                n == hintNorm || n == hintCore || n == "支付宝小荷包" || n == "小荷包"
            }
            if (tier2.isNotEmpty()) return tier2.singleOrNull()
            return eligible.filter { normalizeChannelName(it.name).contains("小荷包") }.singleOrNull()
        }

        // 3. Bank card matching (canonical aliases + generic regional bank stem).
        val innerParenHint = extractInnerParenText(hintRaw)
        val hintBankId = extractBankIdentity(hintCore) ?: innerParenHint?.let(::extractBankIdentity)
        val isBankCardHint = hintBankId != null ||
            hintHasDebit ||
            hintHasCredit ||
            hintRaw.contains("银行卡") ||
            hintCore.contains("银行") ||
            innerParenHint?.contains("银行") == true
        if (isBankCardHint) {
            // 3a. When the payment page provides a real 4-digit tail, prioritize an exact tail-4 match
            // so custom/renamed accounts (e.g. "工资卡7673") match reliably even when another card of
            // the same bank has no tail-4, while strictly blocking cross-bank or wallet collisions.
            if (ephemeralCardTail4 != null) {
                val tailCandidates = validCandidates.filter { account ->
                    extract4DigitGroups(account.name).contains(ephemeralCardTail4) &&
                        (hintBankId == null || extractBankIdentity(account.name).let { it == null || it == hintBankId })
                }
                if (tailCandidates.isNotEmpty()) {
                    var narrowed = tailCandidates
                    if (hintBankId != null) {
                        val sameBank = narrowed.filter { extractBankIdentity(it.name) == hintBankId }
                        if (sameBank.size == 1) return sameBank.single()
                        narrowed = if (sameBank.isNotEmpty()) {
                            sameBank
                        } else {
                            narrowed.filter { it.accountType == "BANK" || it.accountType == "OTHER" }
                        }
                    } else {
                        narrowed = narrowed.filter {
                            extractBankIdentity(it.name) != null ||
                                it.accountType == "BANK" ||
                                it.accountType == "OTHER"
                        }
                    }
                    if (narrowed.size == 1) return narrowed.single()
                    if (narrowed.isNotEmpty()) {
                        val byType = narrowed.filter { it.accountType == "BANK" }
                        if (byType.size == 1) return byType.single()
                        if (byType.isNotEmpty()) narrowed = byType

                        if (hintHasDebit) {
                            val byDebit = narrowed.filter { isDebitCardText(it.name) }
                            if (byDebit.size == 1) return byDebit.single()
                        } else if (hintHasCredit) {
                            val byCredit = narrowed.filter { isCreditCardText(it.name) }
                            if (byCredit.size == 1) return byCredit.single()
                        }
                        return narrowed.singleOrNull()
                    }
                }
            }

            // 3b. Bank-identity match when no tail-4 is present or no account carries that tail-4.
            if (hintBankId != null) {
                var bankMatches = validCandidates.filter { extractBankIdentity(it.name) == hintBankId }
                if (bankMatches.size <= 1) return bankMatches.singleOrNull()

                val byType = bankMatches.filter { it.accountType == "BANK" }
                if (byType.size == 1) return byType.single()
                if (byType.isNotEmpty()) bankMatches = byType

                if (hintHasDebit) {
                    val byDebit = bankMatches.filter { isDebitCardText(it.name) }
                    if (byDebit.size == 1) return byDebit.single()
                } else if (hintHasCredit) {
                    val byCredit = bankMatches.filter { isCreditCardText(it.name) }
                    if (byCredit.size == 1) return byCredit.single()
                }
                return bankMatches.singleOrNull()
            }

            return null
        }

        // On e-commerce platforms, generic "微信支付"/"支付宝" labels hide underlying card vs wallet vs credit.
        if (platform != null && !platform.isWallet && hintNorm in genericThirdPartyWalletNames) {
            return null
        }

        // 4. Exact normalized name fallback (e.g. 数字人民币 / 云闪付 / 亲属卡 / 抖音零钱 / 美团余额).
        if (hintNorm.length < 2 || hintNorm in genericCardWords) return null
        return validCandidates.filter {
            normalizeChannelName(stripMaskAndTrailingParen(it.name)) == hintNorm
        }.singleOrNull()
    }

    fun matchAccountId(
        paymentChannelHint: String?,
        ephemeralCardTail4: String?,
        accounts: List<Account>,
        platform: AutomationPlatform? = null,
    ): Long? = matchAccount(paymentChannelHint, ephemeralCardTail4, accounts, platform)?.id

    internal fun extractBankIdentity(text: String): String? {
        val cleaned = normalizeChannelName(stripMaskAndTrailingParen(text))
        if (cleaned.isEmpty()) return null
        for ((alias, bankId) in bankAliases) {
            if (cleaned.contains(alias)) return bankId
        }
        val hadTailDigitsOrMask = extract4DigitGroups(text).isNotEmpty() || cleaned.endsWith("*")
        var stem = cleaned
            .replace(Regex("""(?:(?:尾号|卡号)\s*)?\*+$"""), "")
            .replace(Regex("""(?:尾号|卡号)?\d+$"""), "")
        val strippedCardType = stem.replace(Regex("""(?:储蓄卡|借记卡|信用卡|贷记卡)$"""), "")
        val hadCardTypeSuffix = strippedCardType != stem
        stem = strippedCardType
            .replace(Regex("""银行卡$"""), "银行")
            .replace(Regex("""(?:尾号|卡号)?\d+$"""), "")
            .trim()
        if (hadCardTypeSuffix || hadTailDigitsOrMask) {
            bankCardStemAliases[stem]?.let { return it }
        }
        if (!hadCardTypeSuffix && stem.endsWith("卡") && !stem.endsWith("银行卡")) {
            bankCardStemAliases[stem.removeSuffix("卡").trim()]?.let { return it }
        }
        stem = stem
            .replace("农村商业银行", "农商银行")
            .replace("农商行", "农商银行")
            .replace("农信社", "农村信用社")
            .trim()
        if (stem.startsWith("中国") && stem != "中国银行" && stem.length > 4) {
            stem = stem.removePrefix("中国")
        }
        val suffix = when {
            stem.endsWith("农村信用社") -> "农村信用社"
            stem.endsWith("银行") -> "银行"
            else -> return null
        }
        val prefix = stem.removeSuffix(suffix)
        if (prefix.length < 2) return null
        return "STEM:$stem"
    }

    private fun isCombinedPaymentHint(hint: String): Boolean {
        if (hint.contains("组合")) return true
        val parts = hint.split(combinedSplitRegex).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return false
        return parts.count(::looksLikePaymentChannelToken) >= 2
    }

    private fun looksLikePaymentChannelToken(part: String): Boolean =
        channelIndicatorTokens.any { part.contains(it) } ||
            creditChannelMarkers.any { part.contains(it) } ||
            part.contains("支付宝") ||
            part.contains("多多") ||
            extractBankIdentity(part) != null

    private fun isCreditCardText(text: String): Boolean =
        text.contains("信用卡") || text.contains("贷记卡")

    private fun isDebitCardText(text: String): Boolean =
        text.contains("储蓄卡") || text.contains("借记卡")

    private fun passesPolarityGuard(hintHasCredit: Boolean, hintHasDebit: Boolean, accountName: String): Boolean {
        val accountIsCredit = isCreditCardText(accountName)
        if (hintHasCredit && !accountIsCredit) return false
        if (hintHasDebit && accountIsCredit) return false
        return true
    }

    private fun passesTail4Guard(ephemeralCardTail4: String?, accountName: String): Boolean {
        if (ephemeralCardTail4 == null) return true
        val groups = extract4DigitGroups(accountName)
        return groups.isEmpty() || ephemeralCardTail4 in groups
    }

    private fun extract4DigitGroups(text: String): Set<String> =
        fourDigitRegex.findAll(text).map { it.value }.toSet()

    private fun extractInnerParenText(text: String): String? {
        val inner = trailingParenRegex.find(text.trim())?.value
            ?.trim('(', ')', '（', '）')
            ?.trim()
            ?: return null
        if (inner.isEmpty() || inner == "****" || inner == "尾号****" || inner.all { it == '*' }) {
            return null
        }
        return inner
    }

    private fun stripMaskAndTrailingParen(text: String): String {
        var result = maskSuffixRegex.replace(text, "")
        result = maskLabelRegex.replace(result, "")
        result = result.trim()
        while (true) {
            val stripped = trailingParenRegex.replace(result, "").trim()
            if (stripped == result) break
            result = stripped
        }
        return result
    }

    private fun normalizeChannelName(text: String): String =
        whitespaceRegex.replace(text, "").trim()

    private enum class ChannelSourceKind {
        UNKNOWN,
        YUEBAO,
        ALIPAY_BALANCE,
        LINGQIANTONG,
        WECHAT_BALANCE,
        DUODUO_WALLET,
        MEITUAN_BALANCE,
        DOUYIN_BALANCE,
        JD_WALLET,
        XIAOHEBAO,
        CREDIT_LINE,
        BANK_CARD,
        OTHER,
    }

    private enum class CardPolarity {
        UNKNOWN,
        DEBIT,
        CREDIT,
    }

    private data class ChannelSignature(
        val sourceKind: ChannelSourceKind,
        val bankId: String? = null,
        val polarity: CardPolarity = CardPolarity.UNKNOWN,
        val tail4: String? = null,
        val detailId: String? = null,
    )

    private val genericWrapperWalletNames = setOf(
        "微信", "微信支付", "支付宝", "支付宝支付", "抖音支付", "美团支付", "多多支付", "京东支付",
    )

    private fun extractCreditLineId(hint: String, platform: AutomationPlatform?): String? = when {
        hint.contains("花呗") -> "HUABEI"
        hint.contains("借呗") -> "JIEBEI"
        hint.contains("白条") -> "BAITIAO"
        hint.contains("分付") -> "FENFU"
        hint.contains("先用后付") -> "XIANYONGHOUFU"
        hint.contains("信用购") -> "XINYONGGOU"
        hint.contains("美团月付") -> "MEITUAN_YUEFU"
        hint.contains("抖音月付") -> "DOUYIN_YUEFU"
        hint.contains("月付") -> when (platform) {
            AutomationPlatform.MEITUAN -> "MEITUAN_YUEFU"
            AutomationPlatform.DOUYIN -> "DOUYIN_YUEFU"
            else -> "YUEFU"
        }
        else -> null
    }

    private fun parseChannelSignature(
        hint: String?,
        explicitTail4: String?,
        platform: AutomationPlatform?,
    ): ChannelSignature {
        val hintRaw = hint?.trim()?.trimEnd('>', '›', '»', '＞', ' ')?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ChannelSignature(ChannelSourceKind.UNKNOWN)
        if (isCombinedPaymentHint(hintRaw)) return ChannelSignature(ChannelSourceKind.UNKNOWN)

        val cleanTail4 = explicitTail4?.trim()?.takeIf { it.length == 4 && it.all(Char::isDigit) }
            ?: extract4DigitGroups(hintRaw).singleOrNull()
        val hintCore = stripMaskAndTrailingParen(hintRaw)
        val hintNorm = normalizeChannelName(hintCore)
        val rawNorm = normalizeChannelName(hintRaw)

        extractCreditLineId(hintRaw, platform)?.let { creditId ->
            return ChannelSignature(ChannelSourceKind.CREDIT_LINE, detailId = creditId)
        }
        if (hintRaw.contains("余额宝") || hintCore.contains("余额宝")) {
            return ChannelSignature(ChannelSourceKind.YUEBAO)
        }
        if (hintNorm in exactAlipayNames ||
            (platform == AutomationPlatform.ALIPAY && hintNorm in setOf("余额", "账户余额"))
        ) {
            return ChannelSignature(ChannelSourceKind.ALIPAY_BALANCE)
        }
        if (hintRaw.contains("零钱通") || hintCore.contains("零钱通")) {
            return ChannelSignature(ChannelSourceKind.LINGQIANTONG)
        }
        if (hintNorm in exactLingqianNames ||
            (platform == AutomationPlatform.WECHAT && hintNorm == "微信钱包")
        ) {
            return ChannelSignature(ChannelSourceKind.WECHAT_BALANCE)
        }
        if (hintNorm in pinduoduoWalletNames ||
            (platform == AutomationPlatform.PINDUODUO && hintNorm in setOf("钱包余额", "账户余额", "余额"))
        ) {
            return ChannelSignature(ChannelSourceKind.DUODUO_WALLET)
        }
        if (hintNorm in setOf("美团余额", "美团钱包", "美团钱包余额") ||
            (platform == AutomationPlatform.MEITUAN && hintNorm in setOf("余额", "账户余额", "钱包余额"))
        ) {
            return ChannelSignature(ChannelSourceKind.MEITUAN_BALANCE)
        }
        if (hintNorm in setOf("抖音零钱", "抖音钱包", "抖音余额") ||
            (platform == AutomationPlatform.DOUYIN && hintNorm in setOf("余额", "账户余额", "钱包余额", "零钱"))
        ) {
            return ChannelSignature(ChannelSourceKind.DOUYIN_BALANCE)
        }
        if (hintNorm in jdWalletNames ||
            (platform == AutomationPlatform.JD && hintNorm in setOf("钱包余额", "账户余额", "余额"))
        ) {
            return ChannelSignature(ChannelSourceKind.JD_WALLET)
        }
        if (hintCore.contains("小荷包") || hintNorm.contains("小荷包")) {
            val inner = extractInnerParenText(hintRaw)?.let(::normalizeChannelName)
            return ChannelSignature(ChannelSourceKind.XIAOHEBAO, detailId = inner)
        }

        val hintHasCredit = isCreditCardText(hintRaw)
        val hintHasDebit = isDebitCardText(hintRaw)
        val innerParenHint = extractInnerParenText(hintRaw)
        val hintBankId = extractBankIdentity(hintCore) ?: innerParenHint?.let(::extractBankIdentity)
        val isBankCard = hintBankId != null ||
            hintHasDebit ||
            hintHasCredit ||
            hintRaw.contains("银行卡") ||
            hintCore.contains("银行") ||
            innerParenHint?.contains("银行") == true
        if (isBankCard) {
            val polarity = when {
                hintHasCredit && !hintHasDebit -> CardPolarity.CREDIT
                hintHasDebit && !hintHasCredit -> CardPolarity.DEBIT
                else -> CardPolarity.UNKNOWN
            }
            return ChannelSignature(
                sourceKind = ChannelSourceKind.BANK_CARD,
                bankId = hintBankId,
                polarity = polarity,
                tail4 = cleanTail4,
            )
        }

        if (hintNorm in genericWrapperWalletNames || rawNorm in genericWrapperWalletNames ||
            hintNorm.length < 2 || hintNorm in genericCardWords
        ) {
            return ChannelSignature(ChannelSourceKind.UNKNOWN)
        }
        return ChannelSignature(
            sourceKind = ChannelSourceKind.OTHER,
            tail4 = cleanTail4,
            detailId = hintNorm,
        )
    }

    // A missing/unknown channel is not a conflict, but is not positive evidence either.
    internal fun sameKnownChannel(hintA: String?, hintB: String?, platform: AutomationPlatform): Boolean {
        val a = parseChannelSignature(hintA, null, platform)
        val b = parseChannelSignature(hintB, null, platform)
        if (a != b) return false
        return when (a.sourceKind) {
            ChannelSourceKind.UNKNOWN, ChannelSourceKind.OTHER -> false
            // Card tails are deliberately ephemeral. A masked bank name is insufficient.
            ChannelSourceKind.BANK_CARD -> false
            ChannelSourceKind.XIAOHEBAO -> a.detailId != null
            else -> true
        }
    }

    // Positive channel corroboration for unique same-amount backfill: matches either an exact wallet/credit channel
    // or the same bank + compatible debit/credit polarity with non-conflicting tail4 (e.g. "工商银行储蓄卡(****)" vs "工商银行储蓄卡(1234)").
    internal fun sameKnownChannelOrBank(
        hintA: String?,
        hintB: String?,
        tail4B: String? = null,
        platform: AutomationPlatform,
    ): Boolean {
        if (sameKnownChannel(hintA, hintB, platform)) return true
        val a = parseChannelSignature(hintA, null, platform)
        val b = parseChannelSignature(hintB, tail4B, platform)
        if (a.sourceKind != ChannelSourceKind.BANK_CARD || b.sourceKind != ChannelSourceKind.BANK_CARD) {
            return false
        }
        if (a.bankId == null || b.bankId == null || a.bankId != b.bankId) return false
        if (a.polarity != CardPolarity.UNKNOWN &&
            b.polarity != CardPolarity.UNKNOWN &&
            a.polarity != b.polarity
        ) {
            return false
        }
        if (a.tail4 != null && b.tail4 != null && a.tail4 != b.tail4) return false
        return true
    }

    internal fun channelsConflict(
        hintA: String?,
        tail4A: String?,
        hintB: String?,
        tail4B: String?,
        platform: AutomationPlatform? = null,
    ): Boolean {
        val sigA = parseChannelSignature(hintA, tail4A, platform)
        val sigB = parseChannelSignature(hintB, tail4B, platform)
        if (sigA.sourceKind == ChannelSourceKind.UNKNOWN || sigB.sourceKind == ChannelSourceKind.UNKNOWN) {
            return false
        }
        if (sigA.sourceKind != sigB.sourceKind) {
            return true
        }
        return when (sigA.sourceKind) {
            ChannelSourceKind.BANK_CARD -> {
                if (sigA.bankId != null && sigB.bankId != null && sigA.bankId != sigB.bankId) {
                    return true
                }
                if (sigA.polarity != CardPolarity.UNKNOWN &&
                    sigB.polarity != CardPolarity.UNKNOWN &&
                    sigA.polarity != sigB.polarity
                ) {
                    return true
                }
                sigA.tail4 != null && sigB.tail4 != null && sigA.tail4 != sigB.tail4
            }
            ChannelSourceKind.CREDIT_LINE -> {
                val a = sigA.detailId
                val b = sigB.detailId
                if (a == null || b == null || a == b) return false
                // Generic "YUEFU" is compatible with platform-prefixed "MEITUAN_YUEFU"/"DOUYIN_YUEFU".
                val compatibleGenericYuefu = (a == "YUEFU" && b.endsWith("_YUEFU")) ||
                    (b == "YUEFU" && a.endsWith("_YUEFU"))
                !compatibleGenericYuefu
            }
            ChannelSourceKind.XIAOHEBAO -> {
                sigA.detailId != null && sigB.detailId != null && sigA.detailId != sigB.detailId
            }
            ChannelSourceKind.OTHER -> {
                sigA.detailId != null && sigB.detailId != null && sigA.detailId != sigB.detailId
            }
            else -> false
        }
    }
}
