package dev.count.ledger.data

import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.WeChatParsedDraft
import dev.count.ledger.automation.WeChatPaymentParser
import dev.count.ledger.spreadsheet.ImportOperationKeys

internal object RecognitionIdentityHelpers {
    private val commercePlatformMarkers = mapOf(
        AutomationPlatform.MEITUAN to setOf("美团", "大众点评", "美团外卖", "美团点评", "三快"),
        AutomationPlatform.TAOBAO to setOf("淘宝", "天猫", "淘天", "饿了么", "飞猪", "阿里", "菜鸟"),
        AutomationPlatform.DOUYIN to setOf("抖音", "字节跳动", "今日头条"),
        AutomationPlatform.PINDUODUO to setOf("拼多多", "多多", "寻梦"),
    )
    private val parentheticalSuffixRegex = Regex("""[（(][^()（）]*[)）]""")
    private val merchantPunctuationRegex = Regex("""[\s\-—_·.,。:：/\\()（）\[\]【】'"]+""")

    fun extractRoleScopedRefundIds(
        task: RecognitionTask,
        payload: AutomationDraftPayload,
        namespace: String,
    ): Pair<Set<String>, Set<String>> {
        val upperNs = namespace.trim().uppercase()
        val isAlipay = upperNs.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true)
        val rawTrade = payload.tradeId?.trim()?.takeIf { it.isNotEmpty() }
        val rawIsFallbackOnly = ImportOperationKeys.isPayloadTradeIdFallbackMerchantOnly(payload, upperNs, task.extractedText)
        val derivedOfFallback = if (rawIsFallbackOnly && isAlipay) {
            ImportOperationKeys.alipayRefundOriginFromTradeId(rawTrade)
        } else {
            null
        }
        val platformIds = LinkedHashSet<String>()
        val fallbackIds = LinkedHashSet<String>()
        if (!payload.legacyRefundTradeIdIndeterminate && !rawIsFallbackOnly && rawTrade != null) {
            platformIds.add(rawTrade)
            if (isAlipay) {
                ImportOperationKeys.alipayRefundOriginFromTradeId(rawTrade)?.let(platformIds::add)
            }
        }
        if (rawIsFallbackOnly && rawTrade != null) {
            fallbackIds.add(rawTrade)
        }
        val (typedPlat, typedMerch) = ImportOperationKeys.extractNamespaceTypedTradeIds(
            payload = payload,
            extractedText = task.extractedText,
            targetNamespace = upperNs,
            taskSourcePackage = task.sourcePackage,
        )
        for (p in typedPlat) {
            platformIds.add(p)
            if (isAlipay) {
                ImportOperationKeys.alipayRefundOriginFromTradeId(p)?.let(platformIds::add)
            }
        }
        fallbackIds.addAll(typedMerch)
        for (linked in payload.linkedIdentities) {
            if (!linked.namespace.equals(upperNs, ignoreCase = true)) continue
            val v = linked.identityValue.trim()
            if (v.isEmpty()) continue
            when (linked.identityKind) {
                RecognitionRepository.IDENTITY_REFUND_TRADE_ID, RecognitionRepository.IDENTITY_TRADE_ID -> {
                    if (!(rawIsFallbackOnly && (v == rawTrade || v == derivedOfFallback))) {
                        platformIds.add(v)
                    }
                }
                RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS -> fallbackIds.add(v)
            }
        }
        return platformIds to fallbackIds
    }

    fun canMatchRefundRoles(
        task: RecognitionTask,
        payload: AutomationDraftPayload,
        namespace: String,
        parsed: WeChatParsedDraft,
        newPlatformIds: Set<String>,
        newFallbackIds: Set<String>,
    ): Boolean {
        val observedType = payload.observedTransactionType?.ifBlank { null } ?: payload.transactionType
        if (!AutomationDraftPayload.isReceiptType(observedType) || payload.legacyRefundTradeIdIndeterminate) return false
        val existingPrimary = payload.tradeId?.trim()?.takeIf { payload.tradeIdIsPrimaryRefundId && it.isNotEmpty() }
        val newPrimary = parsed.tradeId?.trim()?.takeIf { parsed.tradeIdIsPrimaryRefundId && it.isNotEmpty() }
        if (existingPrimary != null && newPrimary != null) return existingPrimary == newPrimary

        val (platformIds, fallbackIds) = extractRoleScopedRefundIds(task, payload, namespace)
        if (platformIds.isEmpty() && fallbackIds.isEmpty()) return true
        if (newPlatformIds.isEmpty() && newFallbackIds.isEmpty()) return true
        val collidedId = newPrimary?.takeIf { it in platformIds }
            ?: existingPrimary?.takeIf {
                it in newPlatformIds && (it == parsed.tradeId?.trim() || it in parsed.secondaryTradeIds)
            }
        val derivedFromCollision = collidedId?.let(ImportOperationKeys::alipayRefundOriginFromTradeId)
            ?.takeIf { namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true) }
        // A collided ID cannot corroborate itself through an origin derived on either side.
        val uncorroboratedOrigin = derivedFromCollision?.takeUnless { origin ->
            val incomingObservedAlias = origin in parsed.secondaryTradeIds ||
                (!parsed.tradeIdIsPrimaryRefundId && parsed.tradeId?.trim() == origin)
            val aliasLabels = WeChatPaymentParser.refundAliasIdentityLabels - WeChatPaymentParser.strictRefundPrimaryIdLabels.toSet()
            incomingObservedAlias && listOf(payload.evidenceLines, task.extractedText.orEmpty().lines()).any { lines ->
                origin in WeChatPaymentParser.extractAllTradeIds(lines, aliasLabels)
            }
        }
        return platformIds.any { it != collidedId && it != uncorroboratedOrigin && it in newPlatformIds } ||
            fallbackIds.any { it != collidedId && it != derivedFromCollision && it in newFallbackIds }
    }

    // A null result leaves the caller's time/amount or synthetic-key check in charge.
    fun compareNonRefundIdentityRoles(
        task: RecognitionTask,
        payload: AutomationDraftPayload,
        namespace: String,
        newTradeId: String?,
        newPlatformIds: Set<String>,
        newMerchantIds: Set<String>,
    ): Boolean? {
        val (platformIds, merchantIds) = ImportOperationKeys.extractNamespaceTypedTradeIds(
            payload, task.extractedText, namespace, task.sourcePackage,
        )
        val existingHasTyped = platformIds.isNotEmpty() || merchantIds.isNotEmpty()
        val newHasTyped = newPlatformIds.isNotEmpty() || newMerchantIds.isNotEmpty()
        val existingUntyped = payload.tradeId?.trim()?.takeIf { it.isNotEmpty() && !existingHasTyped }
        val newUntyped = newTradeId?.takeIf { !newHasTyped }
        if (existingUntyped != null && newHasTyped || newUntyped != null && existingHasTyped) return false
        if (existingUntyped != null && newUntyped != null) return existingUntyped == newUntyped
        if (platformIds.isNotEmpty() && newPlatformIds.isNotEmpty()) return platformIds.any { it in newPlatformIds }
        if (existingHasTyped && newHasTyped && merchantIds.none { it in newMerchantIds }) return false
        return null
    }

    private fun normalizeSpecificMerchant(name: String?): String? {
        val trimmed = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (AutomationDraftPayload.isGenericPlatformMerchant(trimmed)) return null
        val strippedParen = parentheticalSuffixRegex.replace(trimmed, "").trim()
        val candidate = if (strippedParen.isNotEmpty()) strippedParen else trimmed
        if (AutomationDraftPayload.isGenericPlatformMerchant(candidate)) return null
        val normalized = merchantPunctuationRegex.replace(candidate, "").lowercase()
        return normalized.takeIf { it.isNotEmpty() }
    }

    fun hasCrossPlatformLinkEvidence(
        existingPlatform: AutomationPlatform,
        existingPayload: AutomationDraftPayload,
        existingExtractedText: String?,
        incomingPlatform: AutomationPlatform,
        incomingParsed: WeChatParsedDraft,
    ): Boolean {
        if (existingPlatform == incomingPlatform || existingPlatform.isWallet == incomingPlatform.isWallet) {
            return false
        }
        if (existingPayload.tradeId != null && incomingParsed.tradeId != null && existingPayload.tradeId == incomingParsed.tradeId) {
            return true
        }
        val commercePlatform = if (existingPlatform.isWallet) incomingPlatform else existingPlatform
        val markers = commercePlatformMarkers[commercePlatform].orEmpty()
        val walletClues = if (existingPlatform.isWallet) {
            listOfNotNull(
                existingPayload.observedMerchant,
                existingPayload.paymentChannelHint,
                existingExtractedText,
            ) + existingPayload.evidenceLines
        } else {
            listOfNotNull(
                incomingParsed.merchant,
                incomingParsed.note,
                incomingParsed.paymentChannelHint,
            ) + incomingParsed.evidenceLines
        }
        if (walletClues.any { clue -> markers.any { marker -> clue.contains(marker) } }) {
            return true
        }
        val existingMerchant = normalizeSpecificMerchant(existingPayload.observedMerchant) ?: return false
        val incomingCandidate = normalizeSpecificMerchant(incomingParsed.merchant) ?: return false
        return existingMerchant == incomingCandidate ||
            (existingMerchant.length >= 2 && incomingCandidate.length >= 2 &&
                (existingMerchant.contains(incomingCandidate) || incomingCandidate.contains(existingMerchant)))
    }
}
