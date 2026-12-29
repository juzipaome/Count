package dev.count.ledger.data

import dev.count.ledger.automation.AmountExtractionStatus
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.DraftFieldKeys
import dev.count.ledger.automation.HistoryBackfillReason
import dev.count.ledger.automation.MeituanRetryObservation
import dev.count.ledger.automation.WeChatAccountMatcher
import dev.count.ledger.automation.WeChatParsedDraft
import dev.count.ledger.automation.WeChatPaymentParser
import dev.count.ledger.spreadsheet.ImportOperationKeys

internal object RecognitionIdentityHelpers {
    private val commercePlatformMarkers = mapOf(
        AutomationPlatform.MEITUAN to setOf("美团", "大众点评", "美团外卖", "美团点评", "三快"),
        AutomationPlatform.TAOBAO to setOf("淘宝", "天猫", "淘天", "饿了么", "飞猪", "阿里", "菜鸟"),
        AutomationPlatform.DOUYIN to setOf("抖音", "字节跳动", "今日头条"),
        AutomationPlatform.PINDUODUO to setOf("拼多多", "多多", "寻梦"),
        AutomationPlatform.JD to setOf("京东", "JD", "京喜"),
    )
    private val parentheticalSuffixRegex = Regex("""[（(][^()（）]*[)）]""")
    private val merchantPunctuationRegex = Regex("""[\s\-—_·.,。:：/\\()（）\[\]【】'"]+""")
    private val whitespaceRegex = Regex("""\s+""")
    private val corporateNameSuffixes = listOf("有限责任公司", "股份有限公司", "有限公司")
    private data class PeerSceneFamily(
        val family: String,
        val generics: Set<String>,
        val prefixes: List<String>,
    )

    private val peerSceneFamilies = listOf(
        PeerSceneFamily(
            family = "TRANSFER",
            generics = setOf("微信转账", "微信转账收款", "转账", "转账收款", "支付宝转账"),
            prefixes = listOf("转账收款-来自", "转账收款-", "转账-转给", "转账-来自", "转账-给", "转账-", "微信转账-"),
        ),
        PeerSceneFamily(
            family = "RED_PACKET",
            generics = setOf("微信红包", "红包"),
            prefixes = listOf("微信红包-来自", "微信红包-发给", "微信红包-给", "微信红包-", "红包-来自", "红包-发给", "红包-给", "红包-"),
        ),
        PeerSceneFamily(
            family = "GROUP_AA",
            generics = setOf("微信群收款", "群收款"),
            prefixes = listOf("微信群收款-转给", "群收款-转给", "微信群收款-", "群收款-"),
        ),
        PeerSceneFamily(
            family = "QR_PAY",
            generics = setOf("扫二维码付款", "二维码收款"),
            prefixes = listOf("扫二维码付款-给", "扫二维码付款-", "二维码收款-来自", "二维码收款-"),
        ),
    )

    private fun parsePeerSceneMerchant(normalizedMerchant: String): Pair<String, String?>? {
        val unified = normalizedMerchant.replace('－', '-').trim()
        for (entry in peerSceneFamilies) {
            if (unified in entry.generics) {
                return entry.family to null
            }
            val matchedPrefix = entry.prefixes.firstOrNull { unified.startsWith(it) } ?: continue
            val peer = unified.removePrefix(matchedPrefix).trim().trimStart('-', '—', ' ', ':').trim()
            val cleanPeer = peer.takeIf { it.isNotEmpty() && it != "对方" }
            return entry.family to cleanPeer
        }
        return null
    }
    enum class HistoryMerchantMatch {
        MATCH,
        UNSPECIFIED,
        CONFLICT,
    }

    internal val strictHistoryPaymentTimeLabels = setOf(
        "支付时间",
        "付款时间",
        "交易时间",
        "成交时间",
        "完成时间",
    )
    private val historyBillOrderTimeLabels = setOf(
        "下单时间",
        "创建时间",
    )

    fun isStrictHistoryPaymentTimeLabel(label: String?): Boolean =
        label?.trim() in strictHistoryPaymentTimeLabels

    fun isHistoryOrderTimeLabel(label: String?): Boolean =
        label?.trim() in historyBillOrderTimeLabels

    fun isHistoryBackfillTimeLabel(label: String?): Boolean =
        isStrictHistoryPaymentTimeLabel(label) || isHistoryOrderTimeLabel(label)

    // All weak paths (including short callbacks and original-order aliases) must honour
    // the original observation, not the user's subsequently edited fields.
    fun sameObservedPartyAndType(payload: AutomationDraftPayload, next: WeChatParsedDraft): Boolean =
        (payload.observedTransactionType?.ifBlank { null } ?: payload.transactionType) == next.transactionType &&
            areExactSecondMerchantsCompatible(payload.observedMerchant, next.merchant)

    // A paid share summary and a numbered WeChat bill carry complementary evidence.
    fun groupCollectionPair(
        first: AutomationDraftPayload, firstCapture: Long,
        second: AutomationDraftPayload, secondCapture: Long,
    ): Boolean {
        val firstIsCard = first.syntheticDedupKey != null && first.tradeId.isNullOrBlank()
        val card = if (firstIsCard) first else second
        val bill = if (firstIsCard) second else first
        val amount = card.observedAmountMinor ?: return false
        val peer = card.observedMerchant?.removePrefix("群收款-") ?: return false
        if (peer.isBlank() || peer == "对方" || peer.contains('*') || peer.contains('|') ||
            (bill.syntheticDedupKey != null && bill.syntheticDedupKey != card.syntheticDedupKey) ||
            (bill.observedMerchant != "群收款-转给$peer" &&
                (bill.syntheticDedupKey == null || bill.observedMerchant != card.observedMerchant)) ||
            card.timeEvidenced || card.observedOccurredAt != null || !card.tradeId.isNullOrBlank() ||
            card.platformTradeIds.isNotEmpty() || card.merchantOrderNos.isNotEmpty() ||
            card.scopedPlatformTradeIds.isNotEmpty() || card.scopedMerchantOrderNos.isNotEmpty()
        ) return false
        val key = card.syntheticDedupKey?.split('|', limit = 4) ?: return false
        if (key.size != 4 || key[0] != "GROUP_AA:$peer" || (key[1].toLongOrNull() ?: 0L) < amount ||
            key[2].toLongOrNull() != amount || amount <= 0L
        ) return false
        val paidAt = bill.observedOccurredAt ?: return false
        return bill.timeEvidenced && bill.hasExactObservedTimeSeconds && bill.observedTimeLabel == "支付时间" &&
            paidAt <= minOf(firstCapture, secondCapture) && bill.platformTradeIds.singleOrNull() == bill.tradeId &&
            !bill.tradeId.isNullOrBlank() && !bill.paymentChannelHint.isNullOrBlank() &&
            !WeChatAccountMatcher.channelsConflict(card.paymentChannelHint, null, bill.paymentChannelHint, null, AutomationPlatform.WECHAT) &&
            listOf(card, bill).all {
                it.sceneTag == "群收款" && it.transactionType == WeChatPaymentParser.TX_TYPE_EXPENSE &&
                    it.observedAmountMinor == amount && it.amountMinor == amount && it.amountStatus == AmountExtractionStatus.EXACT
            }
    }

    // The caller resolved a live owner by namespace, identity kind and ID.
    // Only a verified platform primary (not a merchant alias) outranks display names.
    fun primaryObservationMatches(
        payload: AutomationDraftPayload,
        next: WeChatParsedDraft,
        trustedPrimary: Boolean,
    ): Boolean {
        if ((payload.observedTransactionType?.ifBlank { null } ?: payload.transactionType) != next.transactionType) return false
        if (!trustedPrimary) return sameObservedPartyAndType(payload, next)
        val incoming = next.tradeId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (next.transactionType == WeChatPaymentParser.TX_TYPE_REFUND) {
            return payload.tradeIdIsPrimaryRefundId && next.tradeIdIsPrimaryRefundId &&
                payload.tradeId?.trim() == incoming
        }
        // Older snapshots can have a blank or merchant tradeId despite a typed platform ID.
        // Scoped IDs can also contain legacy aliases, so use only the original typed fields.
        val previous = payload.tradeId?.trim()?.takeIf { it in payload.platformTradeIds }
            ?: payload.platformTradeIds.singleOrNull()
        return if (previous != null && incoming in next.platformTradeIds) previous == incoming
        else sameObservedPartyAndType(payload, next)
    }

    // Only the original masked evidence survives older drafts. A creation/order time
    // and a payment time may look identical; that doesn't make them interchangeable.
    private enum class HistoryTime { PAYMENT, ORDER, MIXED, UNKNOWN }

    private fun priorTime(payload: AutomationDraftPayload): HistoryTime {
        val lines = payload.evidenceLines
        fun hasLabel(labels: Set<String>) = lines.any { line ->
            labels.any { label ->
                line == label || line.startsWith("$label：") || line.startsWith("$label:") || line.startsWith("$label ")
            }
        }
        // A blank/malformed payment field may coexist with a valid order time.
        val payment = hasLabel(strictHistoryPaymentTimeLabels)
        val order = hasLabel(historyBillOrderTimeLabels)
        if (payment && order) return HistoryTime.MIXED
        payload.observedTimeLabel?.trim()?.takeIf { it.isNotEmpty() }?.let { explicitLabel ->
            return when {
                isStrictHistoryPaymentTimeLabel(explicitLabel) -> HistoryTime.PAYMENT
                isHistoryOrderTimeLabel(explicitLabel) -> HistoryTime.ORDER
                else -> HistoryTime.UNKNOWN
            }
        }
        if (lines.size >= WeChatPaymentParser.EVIDENCE_LINE_LIMIT) return HistoryTime.UNKNOWN
        return when {
            payment -> HistoryTime.PAYMENT
            order -> HistoryTime.ORDER
            else -> HistoryTime.UNKNOWN
        }
    }

    private fun WeChatParsedDraft.hasIdentity(): Boolean =
        !tradeId.isNullOrBlank() || platformTradeIds.isNotEmpty() || merchantOrderNos.isNotEmpty() ||
            secondaryTradeIds.isNotEmpty() || fallbackAliasTradeIds.isNotEmpty()

    private fun detailsConflict(
        payload: AutomationDraftPayload,
        next: WeChatParsedDraft,
        platform: AutomationPlatform,
    ): Boolean {
        if (WeChatAccountMatcher.channelsConflict(payload.paymentChannelHint, null,
                next.paymentChannelHint, next.ephemeralCardTail4, platform)
        ) return true
        if (next.pageType != WeChatPaymentParser.PAGE_HISTORY_DETAIL) return false
        if (payload.timeEvidenced && next.timeEvidenced && isHistoryBackfillTimeLabel(next.matchedTimeLabel)) {
            when (priorTime(payload)) {
                HistoryTime.PAYMENT -> if (isHistoryOrderTimeLabel(next.matchedTimeLabel)) return true
                HistoryTime.ORDER -> if (isStrictHistoryPaymentTimeLabel(next.matchedTimeLabel)) return true
                // Even an ID-less frame could plant an exact-second key for a later ID.
                HistoryTime.MIXED -> if (payload.evidenceLines != next.evidenceLines || next.hasIdentity()) return true
                HistoryTime.UNKNOWN -> Unit
            }
        }
        if (DraftFieldKeys.NOTE !in payload.editedFields && !payload.noteAutoGenerated && !payload.noteSuggestedByMemory &&
            !next.noteAutoGenerated && !payload.note.isNullOrBlank() && !next.note.isNullOrBlank() &&
            payload.note.trim() != next.note.trim()
        ) return true
        if (DraftFieldKeys.ITEMS !in payload.editedFields && payload.items.isNotEmpty() && next.itemNames.isNotEmpty()) {
            val prevSet = payload.items.map { it.name.trim() }.filter { it.isNotEmpty() }.toSet()
            val nextSet = next.itemNames.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            // Scrolling a bill detail often reveals additional items; subset/superset is compatible, only disjoint items conflict.
            if (prevSet.isNotEmpty() && nextSet.isNotEmpty() && !prevSet.containsAll(nextSet) && !nextSet.containsAll(prevSet)) {
                return true
            }
        }
        return false
    }

    fun allowsWeakObservation(
        payload: AutomationDraftPayload,
        next: WeChatParsedDraft,
        platform: AutomationPlatform,
        matchingAlias: Boolean = false,
    ): Boolean {
        if (!sameObservedPartyAndType(payload, next)) return false
        val refund = next.transactionType == WeChatPaymentParser.TX_TYPE_REFUND
        if (refund) {
            if (payload.legacyRefundTradeIdIndeterminate) return false
            if (payload.tradeIdIsPrimaryRefundId && next.tradeIdIsPrimaryRefundId &&
                !payload.tradeId.isNullOrBlank() && !next.tradeId.isNullOrBlank()
            ) return payload.tradeId.trim() == next.tradeId.trim()
            if (!payload.hasTrustedRefundTime) return false
        }
        if (detailsConflict(payload, next, platform)) return false
        val oldParty = normalizeHistoryMatchMerchant(payload.observedMerchant)
        val party = normalizeHistoryMatchMerchant(next.merchant)
        val peer = party?.let(::parsePeerSceneMerchant)
        val sameTransferPeer = platform == AutomationPlatform.WECHAT && peer?.first == "TRANSFER" &&
            peer.second != null && oldParty?.let(::parsePeerSceneMerchant) == peer
        val sensitive = next.transactionType != WeChatPaymentParser.TX_TYPE_EXPENSE ||
            peer != null || oldParty?.let(::parsePeerSceneMerchant) != null || next.sceneTag == "群收款"
        if (!sensitive) {
            if (payload.timeEvidenced && next.timeEvidenced && (!next.timeHasSeconds || payload.observedTimeHasSeconds != true)) {
                // Alias evidence is required; a short callback alone cannot relax precision.
                if (matchingAlias && payload.observedTimeHasSeconds != null) {
                    return party != null && oldParty != null &&
                        payload.observedOccurredAt?.div(60_000L) == next.occurredAtEpochMs / 60_000L &&
                        payload.amountStatus == AmountExtractionStatus.EXACT && next.amountStatus == AmountExtractionStatus.EXACT &&
                        payload.observedAmountMinor != null && payload.observedAmountMinor == next.amountMinor
                }
                return party != null && party == oldParty && payload.observedOccurredAt == next.occurredAtEpochMs &&
                    payload.observedTimeHasSeconds == next.timeHasSeconds &&
                    payload.observedAmountMinor != null && payload.observedAmountMinor == next.amountMinor
            }
            return true
        }
        // A refund's original payment number is not the refund number. Never interpret
        // a minute-only timestamp as a real :00 second, even for identical summaries.
        return payload.timeEvidenced && next.timeEvidenced && payload.observedTimeHasSeconds == true &&
            next.timeHasSeconds && payload.observedOccurredAt == next.occurredAtEpochMs &&
            payload.amountStatus == AmountExtractionStatus.EXACT && next.amountStatus == AmountExtractionStatus.EXACT &&
            next.amountMinor != null && next.amountMinor == payload.observedAmountMinor &&
            party != null && (party == oldParty || sameTransferPeer) && (peer == null || peer.second != null)
    }

    fun sameHistoryMinute(payload: AutomationDraftPayload, next: WeChatParsedDraft): Boolean =
        payload.timeEvidenced && next.timeEvidenced && next.amountMinor != null &&
            payload.observedTransactionType == next.transactionType &&
            payload.observedAmountMinor == next.amountMinor &&
            payload.observedOccurredAt?.div(60_000L) == next.occurredAtEpochMs / 60_000L &&
            areExactSecondMerchantsCompatible(payload.observedMerchant, next.merchant)

    // Order times only corroborate another history detail, not a payment-success observation.
    // Compares original observed facts (observed*) so manual account/category/note/merchant edits
    // never block deduplication, and allows unique ID-less posted bills to silently bind newly revealed IDs.
    fun sameHistoryEvidence(
        payload: AutomationDraftPayload,
        incoming: WeChatParsedDraft,
        identityKinds: List<String>,
        platform: AutomationPlatform,
        posted: Boolean,
    ): Boolean {
        val merchant = incoming.merchant?.trim() ?: return false
        if (normalizeHistoryMatchMerchant(merchant) == null || parsePeerSceneMerchant(merchant) != null ||
            incoming.sceneTag == "群收款" ||
            incoming.pageType != WeChatPaymentParser.PAGE_HISTORY_DETAIL ||
            incoming.transactionType != WeChatPaymentParser.TX_TYPE_EXPENSE ||
            !incoming.timeEvidenced || !isHistoryBackfillTimeLabel(incoming.matchedTimeLabel) ||
            incoming.amountStatus != AmountExtractionStatus.EXACT || incoming.amountMinor == null ||
            incoming.syntheticDedupKey != null ||
            payload.observedTransactionType != incoming.transactionType ||
            !payload.timeEvidenced || payload.observedTimeHasSeconds != incoming.timeHasSeconds ||
            payload.observedOccurredAt != incoming.occurredAtEpochMs ||
            payload.amountStatus != AmountExtractionStatus.EXACT || payload.observedAmountMinor != incoming.amountMinor ||
            !areExactSecondMerchantsCompatible(payload.observedMerchant, merchant) ||
            normalizeHistoryMatchMerchant(payload.observedMerchant) == null ||
            payload.syntheticDedupKey != null ||
            detailsConflict(payload, incoming, platform)
        ) return false

        // Strong matching ran first. Two identified sides that failed it may be different orders.
        // When retained lines may be truncated, the actual selected label can be
        // outside the stored prefix. Never plant a payment key via an ID-less frame.
        if (priorTime(payload) in setOf(HistoryTime.UNKNOWN, HistoryTime.MIXED)) {
            return !incoming.hasIdentity() && payload.evidenceLines.isNotEmpty() &&
                payload.evidenceLines == incoming.evidenceLines &&
                (posted || !incoming.timeHasSeconds || isHistoryOrderTimeLabel(incoming.matchedTimeLabel))
        }
        if (!incoming.hasIdentity()) return true
        if (!incoming.timeHasSeconds) {
            // Minute-only order/payment time acquiring a new ID requires retained evidence lines to align
            // unless already posted with identical observed facts.
            if (!posted && (payload.evidenceLines.isEmpty() ||
                    incoming.evidenceLines.filter { it in payload.evidenceLines } != payload.evidenceLines)
            ) return false
        }
        val weakKinds = setOf(RecognitionRepository.IDENTITY_CAPTURE_EVENT, RecognitionRepository.IDENTITY_EXACT_TIME_AMOUNT)
        return payload.tradeId.isNullOrBlank() && payload.platformTradeIds.isEmpty() &&
            payload.merchantOrderNos.isEmpty() && payload.scopedPlatformTradeIds.isEmpty() &&
            payload.scopedMerchantOrderNos.isEmpty() && payload.linkedIdentities.all { it.identityKind in weakKinds } &&
            identityKinds.all { it in weakKinds }
    }

    fun normalizeHistoryMatchMerchant(name: String?): String? {
        val trimmed = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val unifiedParens = trimmed.replace('（', '(').replace('）', ')')
        val collapsed = whitespaceRegex.replace(unifiedParens, " ").trim()
        if (collapsed.isEmpty() || AutomationDraftPayload.isGenericPlatformMerchant(collapsed)) return null
        val strippedParen = parentheticalSuffixRegex.replace(collapsed, "").trim()
        if (strippedParen.isNotEmpty() && AutomationDraftPayload.isGenericPlatformMerchant(strippedParen)) {
            return null
        }
        return collapsed.lowercase()
    }

    private fun stripCorporateSuffix(norm: String): String {
        val suffix = corporateNameSuffixes.firstOrNull { norm.endsWith(it) } ?: return norm
        return norm.removeSuffix(suffix).trim()
    }

    private fun areBranchOrCorporateCompatible(normA: String, normB: String): Boolean {
        if (normA == normB) return true
        val (shorter, longer) = if (normA.length <= normB.length) normA to normB else normB to normA
        if (shorter.length >= 2 &&
            corporateNameSuffixes.any { longer.endsWith(it) } &&
            longer.startsWith(shorter)
        ) {
            return true
        }
        val corpA = stripCorporateSuffix(normA)
        val corpB = stripCorporateSuffix(normB)
        if (corpA.length >= 2 && corpA == corpB) return true
        val baseA = parentheticalSuffixRegex.replace(corpA, "").trim()
        val baseB = parentheticalSuffixRegex.replace(corpB, "").trim()
        val hasParenA = baseA != corpA
        val hasParenB = baseB != corpB
        // Allow one side having a branch/region parenthetical (e.g. "小象超市(测试店)" vs "小象超市"),
        // while keeping two distinct explicit branches (e.g. "瑞幸咖啡(A店)" vs "瑞幸咖啡(B店)") strictly separate.
        return (hasParenA xor hasParenB) && baseA.length >= 2 && baseA == baseB
    }

    fun areExactSecondMerchantsCompatible(a: String?, b: String?): Boolean {
        val normA = normalizeHistoryMatchMerchant(a) ?: return true
        val normB = normalizeHistoryMatchMerchant(b) ?: return true
        if (normA == normB) return true
        val peerA = parsePeerSceneMerchant(normA)
        val peerB = parsePeerSceneMerchant(normB)
        if (peerA != null && peerB != null) {
            if (peerA.first != peerB.first) return false
            return peerA.second == null || peerB.second == null || peerA.second == peerB.second
        }
        if (peerA?.first == "QR_PAY" && peerA.second != null && peerA.second == normB) return true
        if (peerB?.first == "QR_PAY" && peerB.second != null && peerB.second == normA) return true
        return areBranchOrCorporateCompatible(normA, normB)
    }

    fun classifyHistoryBackfillMerchant(existingObserved: String?, incoming: String?): HistoryMerchantMatch {
        val normExisting = normalizeHistoryMatchMerchant(existingObserved)
        val normIncoming = normalizeHistoryMatchMerchant(incoming)
        if (normExisting == null || normIncoming == null) return HistoryMerchantMatch.UNSPECIFIED
        return if (areExactSecondMerchantsCompatible(normExisting, normIncoming)) {
            HistoryMerchantMatch.MATCH
        } else {
            HistoryMerchantMatch.CONFLICT
        }
    }

    // Use the observed amount, never the edited amount. A pre-discount price
    // is retained for a duplicate warning, not as evidence for automatic merging.
    fun matchesHistoryBackfillAmount(
        payload: AutomationDraftPayload,
        paidMinor: Long,
        originalMinor: Long?,
    ): Boolean {
        val observed = payload.observedAmountMinor ?: return false
        return observed == paidMinor ||
            (originalMinor != null && observed == originalMinor && payload.discountMinor <= 0L)
    }

    // Called only for an unbound, channel-compatible PAYMENT_SUCCESS. Capture time
    // is not payment evidence: require corroboration and veto even filtered rivals.
    // Null is the only outcome that permits merging.
    fun meituanMerchantlessBlocker(
        sourcePackage: String,
        historyPackage: String,
        capturedAt: Long,
        payload: AutomationDraftPayload,
        incoming: WeChatParsedDraft,
        windowSize: Int,
        exactKeyCollided: Boolean,
    ): HistoryBackfillReason? {
        if (windowSize != 1) return HistoryBackfillReason.MULTIPLE_RESULTS
        if (exactKeyCollided) return HistoryBackfillReason.IDENTITY_UNCERTAIN
        if (sourcePackage != historyPackage ||
            sourcePackage !in AutomationPlatform.MEITUAN.packages ||
            incoming.pageType != WeChatPaymentParser.PAGE_HISTORY_DETAIL ||
            !incoming.timeEvidenced || !incoming.timeHasSeconds ||
            incoming.matchedTimeLabel?.trim() !in setOf("支付时间", "付款时间", "交易时间") ||
            incoming.amountStatus != AmountExtractionStatus.EXACT ||
            payload.amountStatus != AmountExtractionStatus.EXACT ||
            incoming.amountMinor == null || incoming.amountMinor != payload.observedAmountMinor ||
            normalizeHistoryMatchMerchant(payload.observedMerchant) != null ||
            normalizeHistoryMatchMerchant(incoming.merchant) == null
        ) return HistoryBackfillReason.INSUFFICIENT_EVIDENCE
        val paymentSecond = incoming.occurredAtEpochMs / 1000L
        // Preserve dispatch-second matching. The only alternative is a confirmed first observation,
        // not an arbitrary neighbouring second.
        if (capturedAt / 1000L != paymentSecond) {
            val first = MeituanRetryObservation.validFirstTime(payload.meituanRetryObservedAt, capturedAt)
            if (first == null || first / 1000L != paymentSecond) return HistoryBackfillReason.DIFFERENT_SECOND
        }
        if (payload.editedFields.any { it in backfillIdentityFields }) return HistoryBackfillReason.EDITED
        if (!WeChatAccountMatcher.sameKnownChannel(
                payload.paymentChannelHint, incoming.paymentChannelHint, AutomationPlatform.MEITUAN,
            )
        ) return HistoryBackfillReason.CHANNEL_UNVERIFIED
        return null
    }

    private val backfillIdentityFields = setOf(
        DraftFieldKeys.MERCHANT, DraftFieldKeys.OCCURRED_AT, DraftFieldKeys.AMOUNT,
        DraftFieldKeys.TRANSACTION_TYPE,
    )

    fun isUnboundPaymentSuccessCandidate(
        task: RecognitionTask,
        payload: AutomationDraftPayload,
        taskIdentities: List<RecognitionIdentity>,
        taskAliases: List<RecognitionAliasIndex> = emptyList(),
    ): Boolean {
        if (task.pageType != WeChatPaymentParser.PAGE_PAYMENT_SUCCESS) return false
        val observedType = payload.observedTransactionType?.ifBlank { null } ?: payload.transactionType
        if (observedType != WeChatPaymentParser.TX_TYPE_EXPENSE) return false
        if (payload.timeEvidenced || payload.observedOccurredAt != null) return false
        if (!payload.tradeId.isNullOrBlank() ||
            payload.platformTradeIds.isNotEmpty() ||
            payload.merchantOrderNos.isNotEmpty() ||
            payload.scopedPlatformTradeIds.isNotEmpty() ||
            payload.scopedMerchantOrderNos.isNotEmpty() ||
            !payload.syntheticDedupKey.isNullOrBlank()
        ) {
            return false
        }
        if (payload.linkedIdentities.any { it.identityKind != RecognitionRepository.IDENTITY_CAPTURE_EVENT }) {
            return false
        }
        if (taskIdentities.any { it.identityKind != RecognitionRepository.IDENTITY_CAPTURE_EVENT }) {
            return false
        }
        if (taskAliases.isNotEmpty()) {
            return false
        }
        return true
    }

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
