package dev.count.ledger.spreadsheet

import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.ScopedTradeId
import dev.count.ledger.data.RecognitionRepository
import dev.count.ledger.data.TradeIdentityState
import kotlin.math.abs

object ImportOperationKeys {
    internal fun encodeOpKeySegment(raw: String): String =
        raw.replace("%", "%25").replace(":", "%3A")

    internal fun decodeOpKeySegment(encoded: String): String {
        if ('%' !in encoded) return encoded
        val sb = StringBuilder(encoded.length)
        var i = 0
        while (i < encoded.length) {
            if (encoded[i] == '%' && i + 2 < encoded.length) {
                when (encoded.substring(i, i + 3).uppercase()) {
                    "%3A" -> {
                        sb.append(':')
                        i += 3
                        continue
                    }
                    "%25" -> {
                        sb.append('%')
                        i += 3
                        continue
                    }
                }
            }
            sb.append(encoded[i])
            i++
        }
        return sb.toString()
    }

    fun platformRefundPrefix(namespace: String): String? = when (namespace.uppercase()) {
        "WECHAT" -> "import:wechat:refund:"
        "ALIPAY" -> "import:alipay:refund:"
        else -> null
    }
    fun forWeChat(tradeId: String, isRefund: Boolean): String =
        "import:wechat:${if (isRefund) "refund" else "trade"}:${tradeId.trim()}"

    fun forAlipay(tradeId: String, isRefund: Boolean): String =
        "import:alipay:${if (isRefund) "refund" else "trade"}:${tradeId.trim()}"

    fun forPlatformTrade(namespace: String, isRefund: Boolean, tradeId: String): String? {
        val normalizedId = tradeId.trim().takeIf { it.isNotEmpty() } ?: return null
        return when (namespace.uppercase()) {
            "WECHAT" -> forWeChat(normalizedId, isRefund)
            "ALIPAY" -> forAlipay(normalizedId, isRefund)
            else -> null
        }
    }

    fun forPlatformTradeWithMerchant(
        namespace: String,
        tradeId: String,
        merchantOrderNo: String? = null,
    ): String? {
        val base = forPlatformTrade(namespace, isRefund = false, tradeId = tradeId) ?: return null
        val cleanMerchant = merchantOrderNo?.trim()?.takeIf { it.isNotEmpty() } ?: return base
        return "$base:m:${encodeOpKeySegment(cleanMerchant)}"
    }

    fun forPlatformRefundWithOccurrence(
        namespace: String,
        tradeId: String,
        occurredAt: Long,
        amountMinor: Long,
        occurrenceIndex: Int = 0,
        merchantOrderNo: String? = null,
    ): String? {
        val normalizedTrade = tradeId.trim().takeIf { it.isNotEmpty() } ?: return null
        val base = forPlatformTrade(namespace, isRefund = true, tradeId = normalizedTrade) ?: return null
        val cleanMerchant = merchantOrderNo?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            cleanMerchant != null ->
                "$base:p:$occurredAt:$amountMinor:${occurrenceIndex.coerceAtLeast(0)}:m:${encodeOpKeySegment(cleanMerchant)}"
            occurrenceIndex <= 0 ->
                "$base:p:$occurredAt:$amountMinor"
            else ->
                "$base:p:$occurredAt:$amountMinor:$occurrenceIndex"
        }
    }

    fun forPlatformRefundMerchantOnly(
        namespace: String,
        merchantOrderNo: String,
        occurredAt: Long,
        amountMinor: Long,
        occurrenceIndex: Int = 0,
    ): String? {
        val prefix = platformRefundPrefix(namespace) ?: return null
        val cleanMerchant = merchantOrderNo.trim().takeIf { it.isNotEmpty() } ?: return null
        return "$prefix:p:$occurredAt:$amountMinor:${occurrenceIndex.coerceAtLeast(0)}:m:${encodeOpKeySegment(cleanMerchant)}"
    }

    fun forBatchRow(formatTag: String, batchId: String, rowIndex: Int): String =
        "import:$formatTag:$batchId:$rowIndex"

    fun displaySourceLabel(operationKey: String?): String = when {
        operationKey == null -> "表格导入"
        operationKey.startsWith("import:wechat:") -> "表格导入（微信支付）"
        operationKey.startsWith("import:alipay:") -> "表格导入（支付宝）"
        else -> "表格导入"
    }

    fun extractPlatformTrade(operationKey: String): Pair<String, String>? =
        parsePlatformTradeKey(operationKey)?.let { it.namespace to it.tradeId }

    fun parsePlatformTradeKey(operationKey: String): ParsedPlatformTradeKey? {
        val (ns, rawSuffix) = when {
            operationKey.startsWith("import:wechat:trade:") ->
                "WECHAT" to operationKey.removePrefix("import:wechat:trade:")
            operationKey.startsWith("import:alipay:trade:") ->
                "ALIPAY" to operationKey.removePrefix("import:alipay:trade:")
            else -> return null
        }
        val mIdx = rawSuffix.lastIndexOf(":m:")
        if (mIdx < 0) {
            val tradeId = rawSuffix.trim().takeIf { it.isNotEmpty() } ?: return null
            return ParsedPlatformTradeKey(ns, tradeId, merchantOrderNo = null)
        }
        val tradeId = rawSuffix.substring(0, mIdx).trim().takeIf { it.isNotEmpty() } ?: return null
        val encodedMerchant = rawSuffix.substring(mIdx + 3)
        val merchantOrderNo = decodeOpKeySegment(encodedMerchant).trim().takeIf { it.isNotEmpty() }
        return ParsedPlatformTradeKey(ns, tradeId, merchantOrderNo = merchantOrderNo)
    }

    fun extractPlatformRefundTrade(operationKey: String): Pair<String, String>? =
        parsePlatformRefundKey(operationKey)?.let { pk ->
            pk.tradeId?.let { pk.namespace to it }
        }

    fun parsePlatformRefundKey(operationKey: String): ParsedPlatformRefundKey? {
        val (ns, rawSuffix) = when {
            operationKey.startsWith("import:wechat:refund:") ->
                "WECHAT" to operationKey.removePrefix("import:wechat:refund:")
            operationKey.startsWith("import:alipay:refund:") ->
                "ALIPAY" to operationKey.removePrefix("import:alipay:refund:")
            else -> return null
        }
        val sepIdx = rawSuffix.indexOf(":p:")
        if (sepIdx < 0) {
            val tradeId = rawSuffix.trim().takeIf { it.isNotEmpty() } ?: return null
            return ParsedPlatformRefundKey(ns, tradeId, originalOccurredAt = null, originalAmountMinor = null)
        }
        val tradeId = if (sepIdx == 0) {
            null
        } else {
            rawSuffix.substring(0, sepIdx).trim().takeIf { it.isNotEmpty() } ?: return null
        }
        val tail = rawSuffix.substring(sepIdx + 3)
        val parts = tail.split(':')
        val occurredAt = parts.getOrNull(0)?.toLongOrNull()
        val amountMinor = parts.getOrNull(1)?.toLongOrNull()
        val merchantOrderNo = if (parts.size >= 5 && parts[3] == "m") {
            decodeOpKeySegment(parts.subList(4, parts.size).joinToString(":"))
                .trim()
                .takeIf { it.isNotEmpty() }
        } else {
            null
        }
        if (tradeId == null && merchantOrderNo == null) {
            return null
        }
        return ParsedPlatformRefundKey(
            namespace = ns,
            tradeId = tradeId,
            originalOccurredAt = occurredAt,
            originalAmountMinor = amountMinor,
            merchantOrderNo = merchantOrderNo,
        )
    }

    fun alipayRefundOriginFromTradeId(tradeId: String?): String? {
        val normalized = tradeId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!normalized.contains('_')) return null
        return normalized.substringBeforeLast('_').trim().takeIf { it.isNotEmpty() && it != normalized }
    }

    internal fun alipayOriginsConflict(
        a: AlipayOriginEvidence,
        b: AlipayOriginEvidence,
    ): Boolean {
        if (a.isEmpty || b.isEmpty) return false
        val sharesEvidence = a.derivedOrigins.any { it in b.derivedOrigins } ||
            a.derivedOrigins.any { d ->
                b.rawTradeIds.any { raw -> d == raw || alipayRefundOriginFromTradeId(raw) == d }
            } ||
            b.derivedOrigins.any { d ->
                a.rawTradeIds.any { raw -> d == raw || alipayRefundOriginFromTradeId(raw) == d }
            } ||
            a.rawTradeIds.any { ra ->
                val raStripped = alipayRefundOriginFromTradeId(ra)
                b.rawTradeIds.any { rb ->
                    val rbStripped = alipayRefundOriginFromTradeId(rb)
                    ra == rb || (rbStripped != null && ra == rbStripped) || (raStripped != null && rb == raStripped)
                }
            }
        return !sharesEvidence
    }

    internal fun extractNamespaceTypedTradeIds(
        payload: AutomationDraftPayload?,
        extractedText: String?,
        targetNamespace: String,
        taskSourcePackage: String? = null,
    ): Pair<Set<String>, Set<String>> {
        val upperNs = targetNamespace.trim().uppercase()
        if (upperNs.isEmpty()) return emptySet<String>() to emptySet()
        val taskOwnNs = taskSourcePackage?.let { AutomationPlatform.fromPackage(it)?.id?.uppercase() }
        val distinctNamespaces = if (payload == null) {
            emptySet()
        } else {
            buildSet {
                payload.linkedIdentities.forEach { l ->
                    val n = l.namespace.trim().uppercase()
                    if (n.isNotEmpty() && l.identityKind != RecognitionRepository.IDENTITY_CAPTURE_EVENT) add(n)
                }
                payload.scopedPlatformTradeIds.forEach { s ->
                    val n = s.namespace.trim().uppercase()
                    if (n.isNotEmpty()) add(n)
                }
                payload.scopedMerchantOrderNos.forEach { s ->
                    val n = s.namespace.trim().uppercase()
                    if (n.isNotEmpty()) add(n)
                }
                if (taskOwnNs != null) add(taskOwnNs)
            }
        }
        val isCrossPlatformTask = distinctNamespaces.size > 1
        val canUseFlatOrEvidence = (taskOwnNs == null || taskOwnNs == upperNs) && !isCrossPlatformTask

        // Older merged tasks can have either platform's text. Only use values recorded solely for the host.
        val anchoredHostIds = if (isCrossPlatformTask && taskOwnNs == upperNs && payload != null) {
            val ownIds = LinkedHashSet<String>()
            val otherIds = HashSet<String>()
            for (linked in payload.linkedIdentities) {
                if (linked.identityKind == RecognitionRepository.IDENTITY_TRADE_ID ||
                    linked.identityKind == RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO ||
                    linked.identityKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID ||
                    linked.identityKind == RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS
                ) {
                    val ids = if (linked.namespace.equals(upperNs, ignoreCase = true)) ownIds else otherIds
                    ids.add(linked.identityValue.trim())
                }
            }
            for (scoped in payload.scopedPlatformTradeIds + payload.scopedMerchantOrderNos) {
                if (!scoped.namespace.equals(upperNs, ignoreCase = true)) otherIds.add(scoped.value.trim())
            }
            ownIds - otherIds
        } else {
            emptySet()
        }
        val evidenceSources = listOf(payload?.evidenceLines.orEmpty(), extractedText.orEmpty().lines())
        fun labeledIds(labels: List<String>): Set<String> {
            if (!canUseFlatOrEvidence && anchoredHostIds.isEmpty()) return emptySet()
            return buildSet {
                for (lines in evidenceSources) {
                    val ids = dev.count.ledger.automation.WeChatPaymentParser.extractAllTradeIds(lines, labels)
                    addAll(ids.filter { canUseFlatOrEvidence || it in anchoredHostIds })
                }
            }
        }

        val platformLabels = dev.count.ledger.automation.WeChatPaymentParser.strictPlatformTradeIdLabels +
            dev.count.ledger.automation.WeChatPaymentParser.strictRefundPrimaryIdLabels
        val platformIds = LinkedHashSet<String>()
        var hasScopedPlatForNs = false
        payload?.scopedPlatformTradeIds?.forEach { s ->
            if (s.namespace.equals(upperNs, ignoreCase = true)) {
                hasScopedPlatForNs = true
                s.value.trim().takeIf { it.isNotEmpty() }?.let(platformIds::add)
            }
        }
        if (canUseFlatOrEvidence && !hasScopedPlatForNs) {
            payload?.platformTradeIds?.forEach { v ->
                v.trim().takeIf { it.isNotEmpty() }?.let(platformIds::add)
            }
        }
        platformIds.addAll(labeledIds(platformLabels))

        val merchantIds = LinkedHashSet<String>()
        var hasScopedMerchForNs = false
        payload?.scopedMerchantOrderNos?.forEach { s ->
            if (s.namespace.equals(upperNs, ignoreCase = true)) {
                hasScopedMerchForNs = true
                s.value.trim().takeIf { it.isNotEmpty() }?.let(merchantIds::add)
            }
        }
        if (canUseFlatOrEvidence && !hasScopedMerchForNs) {
            payload?.merchantOrderNos?.forEach { v ->
                v.trim().takeIf { it.isNotEmpty() }?.let(merchantIds::add)
            }
        }
        merchantIds.addAll(labeledIds(dev.count.ledger.automation.WeChatPaymentParser.refundFallbackAliasLabels))
        return platformIds to merchantIds
    }

    internal fun isWalletNamespace(namespace: String): Boolean =
        AutomationPlatform.fromId(namespace)?.isWallet == true

    internal fun hostTradeId(payload: AutomationDraftPayload, namespace: String): String? {
        val raw = payload.tradeId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val recordedNamespaces = buildSet {
            for (linked in payload.linkedIdentities) {
                if (linked.identityValue.trim() == raw &&
                    (linked.identityKind == RecognitionRepository.IDENTITY_TRADE_ID ||
                        linked.identityKind == RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO)
                ) {
                    add(linked.namespace.trim().uppercase())
                }
            }
            for (scoped in payload.scopedPlatformTradeIds + payload.scopedMerchantOrderNos) {
                if (scoped.value.trim() == raw) add(scoped.namespace.trim().uppercase())
            }
        }
        // Before scoping, a wallet or commerce callback could fill an empty host tradeId.
        return raw.takeIf { recordedNamespaces.isEmpty() || namespace.uppercase() in recordedNamespaces }
    }

    internal fun isNonRefundTradeIdMerchantOnly(
        payload: AutomationDraftPayload,
        namespace: String,
        tradeId: String,
        taskSourcePackage: String? = null,
        extractedText: String? = null,
    ): Boolean {
        if (!isWalletNamespace(namespace)) return false
        val clean = tradeId.trim().takeIf { it.isNotEmpty() } ?: return false
        val (platformIds, merchantIds) = extractNamespaceTypedTradeIds(
            payload = payload,
            extractedText = extractedText,
            targetNamespace = namespace,
            taskSourcePackage = taskSourcePackage,
        )
        return clean in merchantIds && clean !in platformIds
    }

    internal fun isPayloadTradeIdFallbackMerchantOnly(
        payload: AutomationDraftPayload,
        namespace: String? = null,
        extractedText: String? = null,
    ): Boolean {
        val effectiveType = payload.observedTransactionType?.ifBlank { null } ?: payload.transactionType
        if (!AutomationDraftPayload.isReceiptType(effectiveType)) return false
        if (payload.tradeIdIsPrimaryRefundId) return false
        val rawTrade = payload.tradeId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (rawTrade in payload.platformTradeIds ||
            payload.scopedPlatformTradeIds.any {
                (namespace == null || it.namespace.equals(namespace, ignoreCase = true)) &&
                    it.value.trim() == rawTrade
            }
        ) {
            return false
        }
        val evidenceSources = listOf(payload.evidenceLines, extractedText.orEmpty().lines())
        val hasPlatformEvidence = evidenceSources.any { lines ->
            rawTrade in dev.count.ledger.automation.WeChatPaymentParser.extractAllTradeIds(
                lines = lines,
                labels = dev.count.ledger.automation.WeChatPaymentParser.refundAliasIdentityLabels,
            )
        }
        if (hasPlatformEvidence) {
            return false
        }
        if (payload.tradeIdIsFallbackMerchantAlias) return true
        val nsScopedLinked = if (namespace != null) {
            payload.linkedIdentities.filter { it.namespace.equals(namespace, ignoreCase = true) }
        } else {
            payload.linkedIdentities
        }
        val inFallbackAlias = nsScopedLinked.any {
            it.identityKind == RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS &&
                it.identityValue.trim() == rawTrade
        }
        val derivedOfRaw = if (namespace == null || namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true)) {
            alipayRefundOriginFromTradeId(rawTrade)
        } else {
            null
        }
        if (inFallbackAlias && nsScopedLinked.none {
                (it.identityKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID ||
                    it.identityKind == RecognitionRepository.IDENTITY_TRADE_ID) &&
                    it.identityValue.trim() != rawTrade &&
                    it.identityValue.trim() != derivedOfRaw
            }
        ) {
            return true
        }
        return evidenceSources.any { lines ->
            rawTrade in dev.count.ledger.automation.WeChatPaymentParser.extractAllTradeIds(
                lines = lines,
                labels = dev.count.ledger.automation.WeChatPaymentParser.refundFallbackAliasLabels,
            )
        }
    }

    internal fun extractPayloadAlipayOriginEvidence(
        payload: AutomationDraftPayload,
        excludedAlias: String? = null,
        extractedText: String? = null,
    ): AlipayOriginEvidence {
        val primaryTradeId = if (payload.tradeIdIsPrimaryRefundId) {
            payload.tradeId?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val derived = LinkedHashSet<String>()
        primaryTradeId?.let(::alipayRefundOriginFromTradeId)?.let(derived::add)

        val rawCandidates = LinkedHashSet<String>()
        val rawTrade = payload.tradeId?.trim()?.takeIf { it.isNotEmpty() }
        val rawTradeIsFallbackOnlyMerchant = isPayloadTradeIdFallbackMerchantOnly(
            payload = payload,
            namespace = AutomationPlatform.ALIPAY.id,
            extractedText = extractedText,
        )
        val derivedOfFallbackRaw = if (rawTradeIsFallbackOnlyMerchant) {
            alipayRefundOriginFromTradeId(rawTrade)
        } else {
            null
        }
        if (rawTrade != null &&
            !payload.tradeIdIsPrimaryRefundId &&
            rawTrade != excludedAlias &&
            !rawTradeIsFallbackOnlyMerchant
        ) {
            rawCandidates.add(rawTrade)
        }
        for (linked in payload.linkedIdentities) {
            if (!linked.namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true)) continue
            if (linked.identityKind != RecognitionRepository.IDENTITY_REFUND_TRADE_ID &&
                linked.identityKind != RecognitionRepository.IDENTITY_TRADE_ID
            ) {
                continue
            }
            val v = linked.identityValue.trim()
            if (v.isEmpty() ||
                v == excludedAlias ||
                (rawTradeIsFallbackOnlyMerchant && (v == rawTrade || v == derivedOfFallbackRaw))
            ) {
                continue
            }
            if (v == primaryTradeId) {
                alipayRefundOriginFromTradeId(v)?.let(derived::add)
            } else {
                rawCandidates.add(v)
            }
        }
        val autoDerivedFromRaw = rawCandidates.mapNotNull(::alipayRefundOriginFromTradeId).toSet()
        val rawTradeIds = rawCandidates.filterNot { it in derived || it in autoDerivedFromRaw }.toSet()
        return AlipayOriginEvidence(derivedOrigins = derived, rawTradeIds = rawTradeIds)
    }

    internal fun buildParsedAlipayOriginEvidence(
        primaryTradeId: String?,
        rawPrimary: String?,
        tradeIdIsPrimaryRefundId: Boolean,
        tradeIdIsFallbackMerchantAlias: Boolean,
        parsedSecondaryTradeIds: List<String>,
        excludedAlias: String? = null,
    ): AlipayOriginEvidence {
        val derived = setOfNotNull(primaryTradeId?.let(::alipayRefundOriginFromTradeId))
        val rawCandidates = LinkedHashSet<String>()
        val cleanRawPrimary = rawPrimary?.trim()?.takeIf { it.isNotEmpty() }
        if (!tradeIdIsPrimaryRefundId &&
            !tradeIdIsFallbackMerchantAlias &&
            cleanRawPrimary != null &&
            cleanRawPrimary != excludedAlias
        ) {
            rawCandidates.add(cleanRawPrimary)
        }
        for (sec in parsedSecondaryTradeIds) {
            val clean = sec.trim()
            if (clean.isNotEmpty() && clean != excludedAlias && clean != primaryTradeId) {
                rawCandidates.add(clean)
            }
        }
        val autoDerivedFromRaw = rawCandidates.mapNotNull(::alipayRefundOriginFromTradeId).toSet()
        val rawTradeIds = rawCandidates.filterNot { it in derived || it in autoDerivedFromRaw }.toSet()
        return AlipayOriginEvidence(derivedOrigins = derived, rawTradeIds = rawTradeIds)
    }
}

internal data class AlipayOriginEvidence(
    val derivedOrigins: Set<String> = emptySet(),
    val rawTradeIds: Set<String> = emptySet(),
) {
    val isEmpty: Boolean get() = derivedOrigins.isEmpty() && rawTradeIds.isEmpty()
}

data class ParsedPlatformTradeKey(
    val namespace: String,
    val tradeId: String,
    val merchantOrderNo: String? = null,
)

data class ParsedPlatformRefundKey(
    val namespace: String,
    val tradeId: String?,
    val originalOccurredAt: Long?,
    val originalAmountMinor: Long?,
    val merchantOrderNo: String? = null,
)

internal enum class RefundIdentityMatch {
    PRIMARY_EXACT,
    ALIAS_EXACT,
    ALIAS_AMBIGUOUS,
    ALIAS_DIFFERENT,
}

internal fun classifyRefundTradeIdentity(
    identity: TradeIdentityState,
    rowAmountMinor: Long,
    rowOccurredAt: Long,
    forceAliasSemantics: Boolean = false,
    rowOfficialTradeId: String? = null,
): RefundIdentityMatch {
    if (identity.identityKind != RecognitionRepository.IDENTITY_REFUND_TRADE_ID &&
        identity.identityKind != RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS
    ) {
        return RefundIdentityMatch.PRIMARY_EXACT
    }
    val payloadJson = identity.taskParsedJson
    val payload = AutomationDraftPayload.fromJsonOrNull(payloadJson, identity.taskExtractedText)
    if (payload == null) {
        if (!forceAliasSemantics && identity.identityKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID) {
            val extractedLines = identity.taskExtractedText
                ?.lineSequence()
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toList()
                .orEmpty()
            val strictIds = dev.count.ledger.automation.WeChatPaymentParser.extractAllTradeIds(
                lines = extractedLines,
                labels = dev.count.ledger.automation.WeChatPaymentParser.strictRefundPrimaryIdLabels,
            )
            if (identity.identityValue.trim() in strictIds) {
                return RefundIdentityMatch.PRIMARY_EXACT
            }
        }
        return RefundIdentityMatch.ALIAS_AMBIGUOUS
    }
    val primaryTradeId = if (payload.tradeIdIsPrimaryRefundId) {
        payload.tradeId?.trim()?.takeIf { it.isNotEmpty() }
    } else {
        null
    }
    if (!forceAliasSemantics &&
        identity.identityKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID &&
        primaryTradeId != null &&
        primaryTradeId == identity.identityValue.trim()
    ) {
        return RefundIdentityMatch.PRIMARY_EXACT
    }
    val isAlipayNamespace = identity.namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true)
    val normalizedRowTradeId = rowOfficialTradeId?.trim()?.takeIf { it.isNotEmpty() }
    val existingOrigin = if (isAlipayNamespace) {
        primaryTradeId?.let(ImportOperationKeys::alipayRefundOriginFromTradeId)
    } else {
        null
    }
    val rowOrigin = if (isAlipayNamespace) {
        normalizedRowTradeId?.let(ImportOperationKeys::alipayRefundOriginFromTradeId)
    } else {
        null
    }
    if (isAlipayNamespace && forceAliasSemantics && normalizedRowTradeId != null) {
        if (primaryTradeId != null && existingOrigin != null && rowOrigin != null && primaryTradeId != normalizedRowTradeId) {
            return RefundIdentityMatch.ALIAS_DIFFERENT
        }
        val identityVal = identity.identityValue.trim()
        val existingEvidence = ImportOperationKeys.extractPayloadAlipayOriginEvidence(
            payload = payload,
            excludedAlias = identityVal,
            extractedText = identity.taskExtractedText,
        )
        val rowEvidence = AlipayOriginEvidence(rawTradeIds = setOf(normalizedRowTradeId))
        if (ImportOperationKeys.alipayOriginsConflict(existingEvidence, rowEvidence)) {
            return RefundIdentityMatch.ALIAS_DIFFERENT
        }
    }
    val nonAlipayPlatformMismatch = if (!isAlipayNamespace && forceAliasSemantics && normalizedRowTradeId != null) {
        val rawTradeIsFallback = ImportOperationKeys.isPayloadTradeIdFallbackMerchantOnly(
            payload, identity.namespace, identity.taskExtractedText,
        )
        val fallbackRawTrade = if (rawTradeIsFallback) payload.tradeId?.trim() else null
        val derivedFallbackPrefix = if (rawTradeIsFallback && identity.namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true)) {
            ImportOperationKeys.alipayRefundOriginFromTradeId(payload.tradeId)
        } else {
            null
        }
        val existingPlatformTradeIds = buildSet {
            primaryTradeId?.let(::add)
            val rawTrade = payload.tradeId?.trim()?.takeIf { it.isNotEmpty() }
            if (rawTrade != null && !rawTradeIsFallback) {
                add(rawTrade)
            }
            for (linked in payload.linkedIdentities) {
                if (!linked.namespace.equals(identity.namespace, ignoreCase = true)) continue
                if (linked.identityKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID ||
                    linked.identityKind == RecognitionRepository.IDENTITY_TRADE_ID
                ) {
                    val v = linked.identityValue.trim()
                    if (v.isEmpty()) continue
                    if (rawTradeIsFallback && (v == fallbackRawTrade || v == derivedFallbackPrefix)) continue
                    add(v)
                }
            }
        }
        (primaryTradeId != null || normalizedRowTradeId != identity.identityValue.trim()) &&
            existingPlatformTradeIds.isNotEmpty() &&
            normalizedRowTradeId !in existingPlatformTradeIds
    } else {
        false
    }
    val hasDifferentRefundIdFormat = (isAlipayNamespace &&
        forceAliasSemantics &&
        primaryTradeId != null &&
        normalizedRowTradeId != null &&
        rowOrigin != null &&
        existingOrigin == null &&
        primaryTradeId != normalizedRowTradeId) || nonAlipayPlatformMismatch
    val isIndeterminateLegacyDirect = !forceAliasSemantics &&
        payload.legacyRefundTradeIdIndeterminate &&
        payload.tradeId?.trim() == identity.identityValue.trim()
    val existingAmount = payload.observedAmountMinor
        ?: return RefundIdentityMatch.ALIAS_AMBIGUOUS
    if (existingAmount != rowAmountMinor) {
        return if (isIndeterminateLegacyDirect) RefundIdentityMatch.ALIAS_AMBIGUOUS else RefundIdentityMatch.ALIAS_DIFFERENT
    }
    if (!payload.hasTrustedRefundTime) {
        return RefundIdentityMatch.ALIAS_AMBIGUOUS
    }
    val existingOccurredAt = payload.observedOccurredAt
        ?: return RefundIdentityMatch.ALIAS_AMBIGUOUS
    return when {
        abs(existingOccurredAt - rowOccurredAt) <= 60_000L ->
            if (hasDifferentRefundIdFormat) RefundIdentityMatch.ALIAS_AMBIGUOUS else RefundIdentityMatch.ALIAS_EXACT
        isIndeterminateLegacyDirect -> RefundIdentityMatch.ALIAS_AMBIGUOUS
        else -> RefundIdentityMatch.ALIAS_DIFFERENT
    }
}

internal enum class NonRefundIdentityMatch {
    PLATFORM_EXACT,
    MERCHANT_ONLY_IGNORE,
    UNTYPED_AMBIGUOUS,
}

internal fun classifyNonRefundTradeIdentity(identity: TradeIdentityState): NonRefundIdentityMatch {
    if (identity.identityKind == RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO) {
        return NonRefundIdentityMatch.MERCHANT_ONLY_IGNORE
    }
    if (identity.identityKind != RecognitionRepository.IDENTITY_TRADE_ID) {
        return NonRefundIdentityMatch.UNTYPED_AMBIGUOUS
    }
    val v = identity.identityValue.trim()
    if (v.isEmpty()) return NonRefundIdentityMatch.UNTYPED_AMBIGUOUS
    if (!ImportOperationKeys.isWalletNamespace(identity.namespace)) {
        return NonRefundIdentityMatch.PLATFORM_EXACT
    }
    val payload = AutomationDraftPayload.fromJsonOrNull(identity.taskParsedJson, identity.taskExtractedText)
    val (platformIds, merchantIds) = ImportOperationKeys.extractNamespaceTypedTradeIds(
        payload = payload,
        extractedText = identity.taskExtractedText,
        targetNamespace = identity.namespace,
        taskSourcePackage = identity.taskSourcePackage,
    )
    return when {
        v in platformIds -> NonRefundIdentityMatch.PLATFORM_EXACT
        v in merchantIds -> NonRefundIdentityMatch.MERCHANT_ONLY_IGNORE
        else -> NonRefundIdentityMatch.UNTYPED_AMBIGUOUS
    }
}

private fun appendPayloadTradeIdentities(
    sourcePackage: String,
    parsedJson: String?,
    taskExtractedText: String?,
    taskState: String,
    transactionId: Long?,
    transactionDeleted: Boolean?,
    transactionSettlementMinor: Long?,
    transactionOccurredAt: Long?,
    out: MutableList<TradeIdentityState>,
) {
    val payload = AutomationDraftPayload.fromJsonOrNull(parsedJson, taskExtractedText) ?: return
    val fallbackNamespace = AutomationPlatform.fromPackage(sourcePackage)?.id
        ?: RecognitionRepository.NAMESPACE_WECHAT
    val observedType = payload.observedTransactionType?.ifBlank { null } ?: payload.transactionType
    val isReceipt = AutomationDraftPayload.isReceiptType(observedType)
    val rawTradeId = ImportOperationKeys.hostTradeId(payload, fallbackNamespace)
    val emitted = HashSet<Triple<String, String, String>>()
    fun emit(namespace: String, kind: String, value: String) {
        if (!emitted.add(Triple(namespace, kind, value))) return
        out.add(
            TradeIdentityState(
                namespace = namespace,
                identityKind = kind,
                identityValue = value,
                taskState = taskState,
                transactionId = transactionId,
                transactionDeleted = transactionDeleted,
                taskParsedJson = parsedJson,
                transactionSettlementMinor = transactionSettlementMinor,
                transactionOccurredAt = transactionOccurredAt,
                taskExtractedText = taskExtractedText,
                taskSourcePackage = sourcePackage,
            ),
        )
    }
    for (linked in payload.linkedIdentities) {
        if (linked.identityKind == RecognitionRepository.IDENTITY_TRADE_ID ||
            linked.identityKind == RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO ||
            linked.identityKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID ||
            linked.identityKind == RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS
        ) {
            val ns = linked.namespace.trim().uppercase()
            val value = linked.identityValue.trim()
            if (ns.isNotEmpty() && value.isNotEmpty()) {
                val linkedFallbackOnly = isReceipt &&
                    ImportOperationKeys.isPayloadTradeIdFallbackMerchantOnly(payload, ns, taskExtractedText)
                val derivedOfRaw = if (linkedFallbackOnly && ns == "ALIPAY" && rawTradeId != null) {
                    ImportOperationKeys.alipayRefundOriginFromTradeId(rawTradeId)
                } else {
                    null
                }
                if (linked.identityKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID &&
                    linkedFallbackOnly &&
                    derivedOfRaw != null &&
                    value == derivedOfRaw
                ) {
                    continue
                }
                val effectiveKind = when {
                    linked.identityKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID &&
                        linkedFallbackOnly &&
                        rawTradeId != null &&
                        value == rawTradeId -> RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS
                    linked.identityKind == RecognitionRepository.IDENTITY_TRADE_ID &&
                        !isReceipt &&
                        ImportOperationKeys.isNonRefundTradeIdMerchantOnly(payload, ns, value, sourcePackage, taskExtractedText) ->
                        RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO
                    else -> linked.identityKind
                }
                emit(ns, effectiveKind, value)
            }
        }
    }
    if (!isReceipt) {
        for ((ns, value) in payload.scopedPlatformTradeIds) emit(ns, RecognitionRepository.IDENTITY_TRADE_ID, value)
        for ((ns, value) in payload.scopedMerchantOrderNos) emit(ns, RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO, value)
    }
    if (rawTradeId != null) {
        val ns = fallbackNamespace.uppercase()
        val kind = when {
            isReceipt && ImportOperationKeys.isPayloadTradeIdFallbackMerchantOnly(payload, ns, taskExtractedText) ->
                RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS
            isReceipt -> RecognitionRepository.IDENTITY_REFUND_TRADE_ID
            ImportOperationKeys.isNonRefundTradeIdMerchantOnly(payload, ns, rawTradeId, sourcePackage, taskExtractedText) ->
                RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO
            else -> RecognitionRepository.IDENTITY_TRADE_ID
        }
        emit(ns, kind, rawTradeId)
    }
}

internal fun extractTaskPayloadTradeIdentities(
    rows: List<dev.count.ledger.data.RecognitionTaskPayloadRow>,
): List<TradeIdentityState> {
    if (rows.isEmpty()) return emptyList()
    val result = ArrayList<TradeIdentityState>()
    for (row in rows) {
        val checked = row.checked()
        appendPayloadTradeIdentities(
            sourcePackage = checked.sourcePackage,
            parsedJson = checked.parsedJson,
            taskExtractedText = checked.taskExtractedText,
            taskState = checked.taskState,
            transactionId = checked.transactionId,
            transactionDeleted = checked.transactionDeleted,
            transactionSettlementMinor = checked.transactionSettlementMinor,
            transactionOccurredAt = checked.transactionOccurredAt,
            out = result,
        )
    }
    return result
}

internal fun normalizeTradeIdentityForImport(identity: TradeIdentityState): TradeIdentityState? {
    if (identity.identityKind != RecognitionRepository.IDENTITY_REFUND_TRADE_ID) {
        return identity
    }
    val decodedPayload = AutomationDraftPayload.fromJsonOrNull(identity.taskParsedJson, identity.taskExtractedText)
        ?: return identity
    val ns = identity.namespace.uppercase()
    if (!ImportOperationKeys.isPayloadTradeIdFallbackMerchantOnly(decodedPayload, ns, identity.taskExtractedText)) {
        return identity
    }
    val cleanVal = identity.identityValue.trim()
    val rawPayloadTrade = decodedPayload.tradeId?.trim()
    val derivedOfRaw = if (ns == "ALIPAY") {
        ImportOperationKeys.alipayRefundOriginFromTradeId(rawPayloadTrade)
    } else {
        null
    }
    if (derivedOfRaw != null && cleanVal == derivedOfRaw) {
        return null
    }
    return if (rawPayloadTrade != null && cleanVal == rawPayloadTrade) {
        identity.copy(identityKind = RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS)
    } else {
        identity
    }
}
