package dev.count.ledger.automation

import dev.count.ledger.core.Money

enum class AlertAmountRole {
    EXPENSE,
    INCOME,
    REFUND,
    NEEDS_REVIEW,
}

data class AutomationDraftAlert(
    val taskId: String,
    val sourcePackage: String,
    val pageType: String,
    val transactionType: String,
    val sceneTag: String? = null,
    val merchant: String? = null,
    val amountMinor: Long? = null,
    val amountStatus: AmountExtractionStatus = AmountExtractionStatus.MISSING,
    val matchedAccountId: Long? = null,
    val matchedAccountName: String? = null,
    val matchedCategoryId: Long? = null,
    val matchedCategoryName: String? = null,
    val suggestedNewCategoryLabel: String? = null,
    val accountSuggestedByMemory: Boolean = false,
    val isSuspectedDuplicate: Boolean = false,
    val canResolveSame: Boolean = isSuspectedDuplicate,
    val advisoryNotice: String? = null,
    val confirmedDestination: String? = null,
    val confirmedDestinationId: Long? = null,
    val taskVersion: Long = 1L,
    val aiReviewNotice: String? = null,
) {
    private val platform: AutomationPlatform
        get() = AutomationPlatform.fromPackage(sourcePackage) ?: AutomationPlatform.WECHAT

    internal fun confirmationFields(): String = listOf(
        transactionType, amountMinor, matchedAccountId, matchedCategoryId, confirmedDestinationId,
    ).joinToString("|")

    val canQuickConfirm: Boolean
        get() = !isSuspectedDuplicate &&
            canQuickConfirmWith(matchedAccountId, matchedCategoryId) &&
            !matchedAccountName.isNullOrBlank()

    fun canQuickConfirmWith(accountId: Long?, categoryId: Long?): Boolean =
        !isSuspectedDuplicate && aiReviewNotice == null &&
            amountMinor != null &&
            amountMinor > 0L &&
            amountStatus == AmountExtractionStatus.EXACT &&
            accountId != null && when (transactionType) {
                AutomationDraftPayload.TX_TYPE_TRANSFER ->
                    accountId == matchedAccountId && confirmedDestinationId != null &&
                        confirmedDestinationId != accountId && !confirmedDestination.isNullOrBlank()
                WeChatPaymentParser.TX_TYPE_EXPENSE, WeChatPaymentParser.TX_TYPE_INCOME ->
                    !merchant.isNullOrBlank() && categoryId != null
                else -> false
            }

    fun canQuickConfirmWithAccount(accountId: Long?): Boolean =
        canQuickConfirmWith(accountId, matchedCategoryId)

    fun badgeTitle(): String {
        val currentPlatform = platform
        val platformShort = currentPlatform.shortName
        val receiptLabel = receiptShortLabel(transactionType)
        return when {
            transactionType == AutomationDraftPayload.TX_TYPE_TRANSFER -> "${platformShort}转账识别草稿"
            receiptLabel != null -> "${platformShort}${receiptLabel}识别草稿"
            currentPlatform == AutomationPlatform.WECHAT &&
                transactionType == WeChatPaymentParser.TX_TYPE_INCOME &&
                sceneTag == "红包" -> "微信红包收入草稿"
            currentPlatform == AutomationPlatform.WECHAT &&
                transactionType == WeChatPaymentParser.TX_TYPE_INCOME &&
                sceneTag == "转账" -> "微信转账收入草稿"
            currentPlatform == AutomationPlatform.WECHAT && sceneTag == "群收款" -> "微信群收款草稿"
            currentPlatform == AutomationPlatform.WECHAT && sceneTag == "转账" -> "微信转账草稿"
            currentPlatform == AutomationPlatform.WECHAT && sceneTag == "红包" -> "微信红包草稿"
            transactionType == WeChatPaymentParser.TX_TYPE_INCOME && sceneTag == "转账" -> "${platformShort}转账收入草稿"
            transactionType == WeChatPaymentParser.TX_TYPE_INCOME -> "${platformShort}收入识别草稿"
            pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL && sceneTag == "支付凭据" -> "${platformShort}支付凭据补录草稿"
            pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL && !currentPlatform.isWallet -> "${platformShort}账单补录草稿"
            pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL -> "${platformShort}历史账单补录草稿"
            else -> "${platformShort}支付识别草稿"
        }
    }

    fun signedAmountText(): String = when {
        amountMinor != null && amountMinor > 0L -> {
            val sign = when {
                transactionType == WeChatPaymentParser.TX_TYPE_INCOME ||
                    AutomationDraftPayload.isReceiptType(transactionType) -> "+"
                transactionType == AutomationDraftPayload.TX_TYPE_TRANSFER -> ""
                else -> "−"
            }
            "$sign${Money.formatDisplay(amountMinor)}"
        }
        amountStatus == AmountExtractionStatus.AMBIGUOUS -> "金额待核对"
        else -> "金额待补全"
    }

    fun bigIslandLeftText(): String {
        val trimmedMerchant = merchant?.trim()?.takeIf { it.isNotEmpty() }
        val receiptLabel = receiptShortLabel(transactionType)
        val raw = trimmedMerchant ?: when {
            transactionType == WeChatPaymentParser.TX_TYPE_INCOME -> "${platform.shortName}收入"
            transactionType == AutomationDraftPayload.TX_TYPE_TRANSFER -> "${platform.shortName}转账"
            receiptLabel != null -> "${platform.shortName}$receiptLabel"
            else -> sceneTag?.let { "${platform.shortName}$it" } ?: "${platform.shortName}支出"
        }
        return truncateVisualText(raw, maxVisualUnits = 14)
    }

    fun bigIslandRightText(): String = when {
        isSuspectedDuplicate -> "疑似重复"
        aiReviewNotice != null -> "待核对"
        amountMinor != null && amountMinor > 0L -> signedAmountText()
        amountStatus == AmountExtractionStatus.AMBIGUOUS -> "待核对"
        else -> "待补全"
    }

    fun focusTitle(): String {
        val trimmedMerchant = merchant?.trim()?.takeIf { it.isNotEmpty() }
        val amountText = signedAmountText()
        if (isSuspectedDuplicate) {
            return if (trimmedMerchant != null) {
                "疑似重复 · ${truncateVisualText(trimmedMerchant, maxVisualUnits = 12)} $amountText"
            } else {
                "疑似重复 · 待核对 · $amountText"
            }
        }
        return if (trimmedMerchant != null) {
            "${truncateVisualText(trimmedMerchant, maxVisualUnits = 16)} · $amountText"
        } else {
            "${badgeTitle()} · $amountText"
        }
    }

    fun focusContent(): String {
        aiReviewNotice?.let { return it }
        if (isSuspectedDuplicate) {
            return advisoryNotice?.trim()?.takeIf { it.isNotEmpty() }
                ?: "${platform.shortName} · 疑似与已有记录重复，请核对是否为同一笔"
        }
        val accountName = matchedAccountName?.trim()?.takeIf { it.isNotEmpty() }
        val categoryName = matchedCategoryName?.trim()?.takeIf { it.isNotEmpty() }
            ?.takeIf {
                transactionType == WeChatPaymentParser.TX_TYPE_EXPENSE ||
                    transactionType == WeChatPaymentParser.TX_TYPE_INCOME
            }
        val categoryHint = categoryName ?: suggestedNewCategoryLabel?.trim()?.takeIf {
            it.isNotEmpty() && (transactionType == WeChatPaymentParser.TX_TYPE_EXPENSE ||
                transactionType == WeChatPaymentParser.TX_TYPE_INCOME)
        }?.let { "建议新建「$it」" }
        val receiptLabel = receiptShortLabel(transactionType)
        return when {
            canQuickConfirm && confirmedDestination != null -> "$accountName → $confirmedDestination"
            canQuickConfirm && accountName != null ->
                listOfNotNull(platform.shortName, accountName, categoryName).joinToString(" · ")
            accountName != null ->
                when {
                    transactionType == AutomationDraftPayload.TX_TYPE_TRANSFER ->
                        "${platform.shortName}转账 · $accountName"
                    receiptLabel != null ->
                        "${platform.shortName}$receiptLabel · $accountName"
                    else ->
                        listOfNotNull(platform.shortName, accountName, categoryHint, "待核对").joinToString(" · ")
                }
            else ->
                listOfNotNull(badgeTitle(), categoryHint, "确认前不入账").joinToString(" · ")
        }
    }

    fun savedFocusTitle(): String = "已入账 · ${signedAmountText()}"

    fun savedFocusContent(): String {
        val targetName = merchant?.trim()?.takeIf { it.isNotEmpty() } ?: badgeTitle()
        val accountOrPlatform = matchedAccountName?.trim()?.takeIf { it.isNotEmpty() } ?: platform.shortName
        return "$targetName · $accountOrPlatform"
    }

    fun amountSemanticRole(): AlertAmountRole = when {
        isSuspectedDuplicate || aiReviewNotice != null || amountMinor == null || amountMinor <= 0L -> AlertAmountRole.NEEDS_REVIEW
        transactionType == WeChatPaymentParser.TX_TYPE_INCOME -> AlertAmountRole.INCOME
        transactionType == WeChatPaymentParser.TX_TYPE_EXPENSE -> AlertAmountRole.EXPENSE
        else -> AlertAmountRole.REFUND
    }

    fun islandHighlightColorHex(): String = when (amountSemanticRole()) {
        AlertAmountRole.EXPENSE -> "#47C48E"
        AlertAmountRole.INCOME -> "#F27D6D"
        AlertAmountRole.REFUND -> "#6CA4FF"
        AlertAmountRole.NEEDS_REVIEW -> "#F5A642"
    }

    fun liveUpdateShortCriticalText(): String {
        val minor = amountMinor
        if (minor != null && minor > 0L) {
            val full = signedAmountText()
            if (full.length <= 7) return full
            val sign = when {
                transactionType == WeChatPaymentParser.TX_TYPE_INCOME ||
                    AutomationDraftPayload.isReceiptType(transactionType) -> "+"
                transactionType == AutomationDraftPayload.TX_TYPE_TRANSFER -> ""
                else -> "−"
            }
            return "$sign${minor / 100L}".take(7)
        }
        return bigIslandRightText()
    }

    fun liveUpdateSubText(): String =
        if (isSuspectedDuplicate) "${platform.shortName} · 疑似重复" else "${platform.shortName} · 自动记账"

    fun overlayPrimaryTitle(): String =
        merchant?.trim()?.takeIf { it.isNotEmpty() } ?: badgeTitle()

    fun overlaySubtitle(): String {
        val accountName = matchedAccountName?.trim()?.takeIf { it.isNotEmpty() }
        val receiptLabel = receiptShortLabel(transactionType)
        val platformLabel = when {
            transactionType == AutomationDraftPayload.TX_TYPE_TRANSFER -> "${platform.shortName}转账"
            receiptLabel != null -> "${platform.shortName}$receiptLabel"
            else -> platform.shortName
        }
        val hasNewCategorySuggestion = matchedCategoryName.isNullOrBlank() &&
            !suggestedNewCategoryLabel.isNullOrBlank() &&
            (transactionType == WeChatPaymentParser.TX_TYPE_EXPENSE ||
                transactionType == WeChatPaymentParser.TX_TYPE_INCOME)
        return when {
            isSuspectedDuplicate -> "$platformLabel · 疑似重复 · 请核对"
            aiReviewNotice != null -> "$platformLabel · AI 待核对"
            canQuickConfirm && confirmedDestination != null -> "$accountName → $confirmedDestination"
            canQuickConfirm && accountName != null -> "$platformLabel · $accountName"
            accountName != null && hasNewCategorySuggestion -> "$platformLabel · $accountName · 建议新建分类"
            accountName != null -> "$platformLabel · $accountName · 需核对"
            hasNewCategorySuggestion -> "$platformLabel · 建议新建分类 · 需核对"
            transactionType == AutomationDraftPayload.TX_TYPE_TRANSFER || receiptLabel != null ->
                "$platformLabel · 未匹配账户 · 需核对"
            else -> "$platformLabel · 未匹配账户 · 确认前不入账"
        }
    }

    fun overlaySavedSubtitle(): String {
        val target = merchant?.trim()?.takeIf { it.isNotEmpty() } ?: badgeTitle()
        val acct = matchedAccountName?.trim()?.takeIf { it.isNotEmpty() }
        return if (acct != null) {
            "$target · $acct · 点击查看详情"
        } else {
            "$target · 点击查看详情"
        }
    }

    fun overlayHeaderHint(): String = when {
        aiReviewNotice != null -> aiReviewNotice
        isSuspectedDuplicate ->
            advisoryNotice?.trim()?.takeIf { it.isNotEmpty() }
                ?: "${platform.shortName} · 疑似重复 · 请确认是否为同一笔"
        canQuickConfirm && confirmedDestination != null -> focusContent()
        transactionType == AutomationDraftPayload.TX_TYPE_TRANSFER ->
            "${platform.shortName}转账 · 点此核对转入账户"
        AutomationDraftPayload.isReceiptType(transactionType) ->
            "${platform.shortName}${receiptShortLabel(transactionType)} · 点此核对关联消费"
        amountMinor == null || amountMinor <= 0L || amountStatus != AmountExtractionStatus.EXACT ->
            "${platform.shortName} · 点此补全金额与详情"
        else ->
            "${platform.shortName} · 点此编辑备注与详情"
    }

    private fun receiptShortLabel(type: String): String? = when (type) {
        WeChatPaymentParser.TX_TYPE_REFUND -> "退款"
        AutomationDraftPayload.TX_TYPE_REBATE -> "商品返利"
        AutomationDraftPayload.TX_TYPE_REIMBURSEMENT -> "报销到账"
        AutomationDraftPayload.TX_TYPE_AA_RECEIPT -> "AA 回款"
        else -> null
    }

    companion object {
        private fun truncateVisualText(text: String, maxVisualUnits: Int): String {
            var units = 0
            for (i in text.indices) {
                val step = if (text[i].code > 255) 2 else 1
                if (units + step > maxVisualUnits) {
                    val targetUnits = (maxVisualUnits - 2).coerceAtLeast(1)
                    var cutUnits = 0
                    var end = 0
                    for (j in text.indices) {
                        val s = if (text[j].code > 255) 2 else 1
                        if (cutUnits + s > targetUnits) break
                        cutUnits += s
                        end = j + 1
                    }
                    return text.substring(0, end.coerceAtLeast(1)) + "…"
                }
                units += step
            }
            return text
        }
    }
}
