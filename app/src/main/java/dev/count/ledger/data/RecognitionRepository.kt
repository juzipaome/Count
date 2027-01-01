package dev.count.ledger.data

import androidx.room.withTransaction
import dev.count.ledger.ai.AiConfig
import dev.count.ledger.ai.AiDraft
import dev.count.ledger.ai.TransferEvidence
import dev.count.ledger.core.Money
import dev.count.ledger.automation.AmountExtractionStatus
import dev.count.ledger.automation.AutomationDraftAlert
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationNoteSynthesizer
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.AutomationWindowPolicy
import dev.count.ledger.automation.DraftFieldKeys
import dev.count.ledger.automation.HistoryBackfillReason
import dev.count.ledger.automation.MeituanRetryObservation
import dev.count.ledger.automation.LinkedRecognitionIdentity
import dev.count.ledger.automation.MultiPlatformPaymentParser
import dev.count.ledger.automation.ScopedTradeId
import dev.count.ledger.automation.WeChatAccessibilityService
import dev.count.ledger.automation.WeChatAccountMatcher
import dev.count.ledger.automation.WeChatCaptureSnapshot
import dev.count.ledger.automation.WeChatParseOutcome
import dev.count.ledger.automation.WeChatParsedDraft
import dev.count.ledger.automation.WeChatPaymentParser
import dev.count.ledger.spreadsheet.AlipayOriginEvidence
import dev.count.ledger.spreadsheet.ImportOperationKeys
import dev.count.ledger.spreadsheet.NonRefundIdentityMatch
import dev.count.ledger.spreadsheet.classifyNonRefundTradeIdentity
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PaymentLocationEvent(val taskId: String, val occurredAt: Long)

sealed interface IngestResult {
    data class CreatedDraft(
        val taskId: String,
        val merchant: String? = null,
        val amountMinor: Long? = null,
        val amountStatus: AmountExtractionStatus = AmountExtractionStatus.MISSING,
        val pageType: String = WeChatPaymentParser.PAGE_PAYMENT_SUCCESS,
        val transactionType: String = WeChatPaymentParser.TX_TYPE_EXPENSE,
        val sceneTag: String? = null,
        val matchedAccountName: String? = null,
        val sourcePackage: String = WeChatPaymentParser.WECHAT_PACKAGE,
        val matchedAccountId: Long? = null,
        val matchedCategoryId: Long? = null,
        val matchedCategoryName: String? = null,
        val accountSuggestedByMemory: Boolean = false,
        val confirmedDestination: String? = null,
        val confirmedDestinationId: Long? = null,
        val backfillReason: HistoryBackfillReason? = null,
        val isSuspectedDuplicate: Boolean = false,
        val canResolveSame: Boolean = isSuspectedDuplicate,
        val advisoryNotice: String? = null,
    ) : IngestResult {
        internal var transferEvidence: TransferEvidence? = null
        fun toAlert(): AutomationDraftAlert = AutomationDraftAlert(
            taskId = taskId,
            confirmedDestination = confirmedDestination,
            confirmedDestinationId = confirmedDestinationId,
            sourcePackage = sourcePackage,
            pageType = pageType,
            transactionType = transactionType,
            sceneTag = sceneTag,
            merchant = merchant,
            amountMinor = amountMinor,
            amountStatus = amountStatus,
            matchedAccountId = matchedAccountId,
            matchedAccountName = matchedAccountName,
            matchedCategoryId = matchedCategoryId,
            matchedCategoryName = matchedCategoryName,
            accountSuggestedByMemory = accountSuggestedByMemory,
            isSuspectedDuplicate = isSuspectedDuplicate,
            canResolveSame = canResolveSame,
            advisoryNotice = advisoryNotice,
        )
    }
    data class MergedDuplicate(
        val taskId: String,
        val existingState: String = RecognitionRepository.STATE_NEEDS_REVIEW,
        val updatedAlert: AutomationDraftAlert? = null,
    ) : IngestResult {
        internal var transferEvidence: TransferEvidence? = null
    }
    data class Ignored(val reason: String) : IngestResult
}

sealed interface QuickConfirmResult {
    data class Saved(
        val taskId: String,
        val transactionId: Long,
        val alert: AutomationDraftAlert,
        val markReimbursement: Boolean = false,
        val markAa: Boolean = false,
    ) : QuickConfirmResult

    data class AlreadySaved(
        val taskId: String,
        val transactionId: Long,
        val alert: AutomationDraftAlert,
        val markReimbursement: Boolean = false,
        val markAa: Boolean = false,
    ) : QuickConfirmResult

    data class NeedsReview(
        val taskId: String,
        val reason: String,
        val alert: AutomationDraftAlert? = null,
    ) : QuickConfirmResult

    data class Ignored(
        val taskId: String,
        val reason: String,
    ) : QuickConfirmResult
}

data class QuickSelectOption(
    val id: Long,
    val label: String,
)

data class OverlayQuickOptions(
    val taskId: String,
    val selectedAccountId: Long?,
    val selectedCategoryId: Long?,
    val accounts: List<QuickSelectOption>,
    val categories: List<QuickSelectOption>,
    val showCategories: Boolean,
    val showSettlementOptions: Boolean = false,
    val markReimbursement: Boolean = false,
    val markAa: Boolean = false,
    val accountSuggestedByMemory: Boolean = false,
    val categoryPreferredAccountIds: Map<Long, Long> = emptyMap(),
)

class RecognitionRepository(
    private val database: LedgerDatabase,
    private val ledger: LedgerRepository,
    private val foundation: FoundationRepository,
) {
    private val dao = database.recognition()
    private val ingestMutex = Mutex()

    val pendingTasks: Flow<List<RecognitionTask>> = dao.observePendingTasks()

    fun observeTask(taskId: String): Flow<RecognitionTask?> = dao.observeTask(taskId)

    suspend fun ingestWeChatSnapshot(snapshot: WeChatCaptureSnapshot): IngestResult = ingestSnapshot(snapshot)

    suspend fun ingestSnapshot(
        snapshot: WeChatCaptureSnapshot,
        onPaymentLocation: (PaymentLocationEvent) -> Unit = {},
    ): IngestResult = ingestMutex.withLock {
        val platform = AutomationPlatform.fromPackage(snapshot.packageName)
            ?: return@withLock IngestResult.Ignored("unsupported_package")
        if (!foundation.isPlatformAutoRecordEnabled(platform)) {
            return@withLock IngestResult.Ignored("auto_record_disabled")
        }
        val allowHistoryDetail = foundation.isWeChatHistoryDetailEnabled()
        val outcome = MultiPlatformPaymentParser.parse(snapshot, allowHistoryDetail = allowHistoryDetail)
        if (outcome is WeChatParseOutcome.Ignored) {
            return@withLock IngestResult.Ignored(outcome.reason)
        }
        val parsed = (outcome as WeChatParseOutcome.Accepted).draft
        val isGroupPage = platform == AutomationPlatform.WECHAT && parsed.sceneTag == "群收款" &&
            parsed.transactionType == TX_EXPENSE && parsed.pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL
        val namespace = platform.id
        val normalizedEvidence = parsed.evidenceLines.joinToString("\n")
        val now = System.currentTimeMillis()
        val isRefundParsedEarly = parsed.transactionType == TX_REFUND
        val isHistoryDetailParsed = parsed.pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL
        val isWeChatRemittanceTime = platform == AutomationPlatform.WECHAT &&
            parsed.sceneTag == "转账" &&
            parsed.matchedTimeLabel == "转账时间"
        val hasStrictPaymentTimeForDedup = if (isHistoryDetailParsed && !isRefundParsedEarly) {
            RecognitionIdentityHelpers.isStrictHistoryPaymentTimeLabel(parsed.matchedTimeLabel) || isWeChatRemittanceTime
        } else {
            !RecognitionIdentityHelpers.isHistoryOrderTimeLabel(parsed.matchedTimeLabel)
        }
        val exactTimeAmountKey = if (parsed.timeEvidenced &&
            parsed.amountMinor != null &&
            hasStrictPaymentTimeForDedup &&
            parsed.timeHasSeconds
        ) {
            "${parsed.transactionType}:${parsed.occurredAtEpochMs / 1000L}:${parsed.amountMinor}"
        } else {
            null
        }

        database.withTransaction {
            if (!foundation.isPlatformAutoRecordEnabled(platform)) {
                return@withTransaction IngestResult.Ignored("auto_record_disabled")
            }
            val activeAccounts = database.foundation().activeAccounts()
            val matchedAccount = WeChatAccountMatcher.matchAccount(
                paymentChannelHint = parsed.paymentChannelHint,
                ephemeralCardTail4 = parsed.ephemeralCardTail4,
                accounts = activeAccounts,
                platform = platform,
            )

            val isRefundParsed = parsed.transactionType == TX_REFUND
            val rawPrimary = parsed.tradeId?.trim()?.takeIf { it.isNotEmpty() }
            val parsedPlatformIds = parsed.platformTradeIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val parsedMerchantNos = parsed.merchantOrderNos.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val nonRefundPrimaryIsMerchantOnly = !isRefundParsed &&
                platform.isWallet &&
                rawPrimary != null &&
                rawPrimary in parsedMerchantNos &&
                rawPrimary !in parsedPlatformIds
            val nonRefundPrimaryIsPlatform = !isRefundParsed &&
                rawPrimary != null &&
                (rawPrimary in parsedPlatformIds || !platform.isWallet)
            val tradeIdentityKind = if (isRefundParsed) IDENTITY_REFUND_TRADE_ID else IDENTITY_TRADE_ID
            val primaryTradeId = if ((isRefundParsed && !parsed.tradeIdIsPrimaryRefundId) || nonRefundPrimaryIsMerchantOnly) {
                null
            } else {
                rawPrimary
            }
            val secondaryTradeIds = buildList {
                if (isRefundParsed && !parsed.tradeIdIsPrimaryRefundId && !parsed.tradeIdIsFallbackMerchantAlias && rawPrimary != null) {
                    add(rawPrimary)
                }
                parsed.secondaryTradeIds.map { it.trim() }.filter { it.isNotEmpty() }.forEach(::add)
                if (isRefundParsed &&
                    !parsed.tradeIdIsFallbackMerchantAlias &&
                    namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true)
                ) {
                    rawPrimary?.let(ImportOperationKeys::alipayRefundOriginFromTradeId)?.let(::add)
                    parsed.secondaryTradeIds.mapNotNull(ImportOperationKeys::alipayRefundOriginFromTradeId).forEach(::add)
                }
            }.filter { it != primaryTradeId }.distinct()
            val fallbackAliasTradeIds = if (isRefundParsed) {
                buildList {
                    if (parsed.tradeIdIsFallbackMerchantAlias && rawPrimary != null) {
                        add(rawPrimary)
                    }
                    parsed.fallbackAliasTradeIds
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .forEach(::add)
                }.distinct()
            } else {
                emptyList()
            }
            val nonRefundMerchantOrderNos = if (!isRefundParsed) parsedMerchantNos else emptyList()
            val lookupAliasTradeIds = (secondaryTradeIds + fallbackAliasTradeIds).distinct()
            val allTradeIds = listOfNotNull(primaryTradeId) + secondaryTradeIds
            val allMatchableTradeIds = (allTradeIds + fallbackAliasTradeIds).distinct()
            val refundPlatformIds = allTradeIds.toSet()
            val refundFallbackIds = fallbackAliasTradeIds.toSet()
            val expensePlatformIds = parsedPlatformIds.toSet()
            val expenseMerchantIds = parsedMerchantNos.toSet()
            val currentScopedPlatformIds = buildList {
                parsedPlatformIds.forEach { add(ScopedTradeId(namespace.uppercase(), it)) }
                if (!isRefundParsed && !platform.isWallet && rawPrimary != null && rawPrimary !in parsedPlatformIds) {
                    add(ScopedTradeId(namespace.uppercase(), rawPrimary))
                }
            }
            val currentScopedMerchantNos = parsedMerchantNos.map { ScopedTradeId(namespace.uppercase(), it) }

            val ctx = IngestContext(
                snapshot = snapshot,
                platform = platform,
                namespace = namespace,
                parsed = parsed,
                normalizedEvidence = normalizedEvidence,
                now = now,
                activeAccounts = activeAccounts,
                matchedAccount = matchedAccount,
                isRefundParsed = isRefundParsed,
                rawPrimary = rawPrimary,
                nonRefundPrimaryIsPlatform = nonRefundPrimaryIsPlatform,
                nonRefundPrimaryIsMerchantOnly = nonRefundPrimaryIsMerchantOnly,
                tradeIdentityKind = tradeIdentityKind,
                primaryTradeId = primaryTradeId,
                secondaryTradeIds = secondaryTradeIds,
                fallbackAliasTradeIds = fallbackAliasTradeIds,
                nonRefundMerchantOrderNos = nonRefundMerchantOrderNos,
                lookupAliasTradeIds = lookupAliasTradeIds,
                allTradeIds = allTradeIds,
                allMatchableTradeIds = allMatchableTradeIds,
                refundPlatformIds = refundPlatformIds,
                refundFallbackIds = refundFallbackIds,
                expensePlatformIds = expensePlatformIds,
                expenseMerchantIds = expenseMerchantIds,
                currentScopedPlatformIds = currentScopedPlatformIds,
                currentScopedMerchantNos = currentScopedMerchantNos,
                exactTimeAmountKey = exactTimeAmountKey,
            )

            fun uniquePrimaryTradeIdOf(
                payload: AutomationDraftPayload?,
                task: RecognitionTask,
            ): String? {
                if (payload == null) return null
                val payloadObservedType = payload.observedTransactionType?.ifBlank { null } ?: payload.transactionType
                val raw = payload.tradeId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                return if (AutomationDraftPayload.isReceiptType(payloadObservedType)) {
                    if (payload.tradeIdIsPrimaryRefundId) raw else null
                } else {
                    if (ImportOperationKeys.isNonRefundTradeIdMerchantOnly(
                            payload, namespace, raw, task.sourcePackage, task.extractedText,
                        )
                    ) {
                        null
                    } else {
                        raw
                    }
                }
            }

            var aliasTaskTimeMissingAdvisory: String? = null
            var historyBackfillAdvisory: String? = null
            var backfillReason: HistoryBackfillReason? = null
            var identityConflictAdvisory: String? = null
            var exactTimeAmountKeyCollided = false
            var unresolvedRefundPrimaryOwnerId: String? = null
            fun maybeMarkLegacyIndeterminateAdvisory(existingPayload: AutomationDraftPayload) {
                if (isRefundParsed &&
                    existingPayload.legacyRefundTradeIdIndeterminate &&
                    existingPayload.tradeId?.trim() in allMatchableTradeIds &&
                    aliasTaskTimeMissingAdvisory == null
                ) {
                    aliasTaskTimeMissingAdvisory = "已存在旧版自动记账同单号退款记录，因缺少单号类型标签，已保留草稿请核对是否重复"
                }
            }
            fun canMergeAliasWithTask(existingTask: RecognitionTask, uniqueAlias: Boolean = false): Boolean {
                val existingPayload = AutomationDraftPayload.fromJsonOrNull(existingTask.parsedJson, existingTask.extractedText)
                    ?: return false
                val observedType = existingPayload.observedTransactionType?.ifBlank { null } ?: existingPayload.transactionType
                if (observedType != parsed.transactionType) return false
                if (isRefundParsed && existingPayload.legacyRefundTradeIdIndeterminate) {
                    maybeMarkLegacyIndeterminateAdvisory(existingPayload)
                    return false
                }
                if (!RecognitionIdentityHelpers.allowsWeakObservation(existingPayload, parsed, platform, matchingAlias = uniqueAlias)) {
                    if (isRefundParsed && aliasTaskTimeMissingAdvisory == null) {
                        aliasTaskTimeMissingAdvisory = when {
                            parsed.amountMinor == null || existingPayload.observedAmountMinor == null ->
                                "同原单退款缺少金额，已保留草稿请核对"
                            existingPayload.observedAmountMinor != parsed.amountMinor -> null
                            !existingPayload.hasTrustedRefundTime || !parsed.timeEvidenced ->
                                "同原单同金额的退款缺少可比退款时间，已保留草稿请核对"
                            else -> "同原单可能有多笔退款，无法唯一归属，请核对"
                        }
                    }
                    return false
                }
                if (!isRefundParsed && compareNonRefundIdentityRoles(
                        existingTask, existingPayload, namespace, rawPrimary, expensePlatformIds, expenseMerchantIds,
                    ) == false
                ) return false
                val incomingPrimaryForMerge = if (isRefundParsed || nonRefundPrimaryIsPlatform) primaryTradeId else null
                val existingPrimary = uniquePrimaryTradeIdOf(existingPayload, existingTask)
                if (incomingPrimaryForMerge != null && existingPrimary != null && incomingPrimaryForMerge != existingPrimary) {
                    return false
                }
                if (isRefundParsed && namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true)) {
                    val existingEvidence = ImportOperationKeys.extractPayloadAlipayOriginEvidence(
                        existingPayload, extractedText = existingTask.extractedText,
                    )
                    val newEvidence = ImportOperationKeys.buildParsedAlipayOriginEvidence(
                        primaryTradeId = primaryTradeId,
                        rawPrimary = rawPrimary,
                        tradeIdIsPrimaryRefundId = parsed.tradeIdIsPrimaryRefundId,
                        tradeIdIsFallbackMerchantAlias = parsed.tradeIdIsFallbackMerchantAlias,
                        parsedSecondaryTradeIds = parsed.secondaryTradeIds,
                    )
                    if (ImportOperationKeys.alipayOriginsConflict(existingEvidence, newEvidence)) {
                        return false
                    }
                }
                if (existingPayload.observedAmountMinor != null && parsed.amountMinor != null &&
                    existingPayload.observedAmountMinor != parsed.amountMinor
                ) {
                    maybeMarkLegacyIndeterminateAdvisory(existingPayload)
                    return false
                }
                val existingObservedAt = existingPayload.observedOccurredAt
                if (isRefundParsed) {
                    return canMatchRefundRoles(
                        existingTask, existingPayload, namespace, parsed, refundPlatformIds, refundFallbackIds,
                    )
                }
                if (existingPayload.timeEvidenced && parsed.timeEvidenced &&
                    existingObservedAt != null &&
                    abs(existingObservedAt - parsed.occurredAtEpochMs) > 60_000L
                ) {
                    return false
                }
                return true
            }

            var aliasImportedTimeMissingAdvisory: String? = null
            if (primaryTradeId != null) {
                val rawPrimaryIdentity = dao.findIdentity(namespace, tradeIdentityKind, primaryTradeId)
                val rawPrimaryTask = rawPrimaryIdentity?.let { resolveLiveOrCleanDeletedIdentity(it) }
                val existingPrimaryTask = when {
                    isRefundParsed -> {
                        val rawPayload = rawPrimaryTask?.let {
                            AutomationDraftPayload.fromJsonOrNull(it.parsedJson, it.extractedText)
                        }
                        if (rawPrimaryTask != null &&
                            rawPayload != null &&
                            !rawPayload.legacyRefundTradeIdIndeterminate &&
                            AutomationDraftPayload.isReceiptType(rawPayload.observedTransactionType ?: rawPayload.transactionType) &&
                            uniquePrimaryTradeIdOf(rawPayload, rawPrimaryTask) == primaryTradeId
                        ) {
                            rawPrimaryTask
                        } else {
                            if (rawPrimaryTask != null) {
                                unresolvedRefundPrimaryOwnerId = rawPrimaryTask.id
                                if (isBlockedLegacyFallbackIdentityMatch(rawPrimaryTask, namespace, primaryTradeId)) {
                                    cleanupLegacyFallbackIdentitiesForTask(rawPrimaryTask, namespace)
                                }
                                aliasTaskTimeMissingAdvisory = if (rawPayload == null || rawPayload.legacyRefundTradeIdIndeterminate) {
                                    "已存在旧版自动记账同单号退款记录，因缺少单号类型标签，已保留草稿请核对是否重复"
                                } else {
                                    "已存在同号的退款别名，已保留草稿请核对是否重复"
                                }
                            }
                            dao.findLiveTasksByAliases(
                                namespace = namespace,
                                kinds = listOf(ALIAS_REFUND_ORIGIN_TRADE_ID, IDENTITY_REFUND_FALLBACK_ALIAS),
                                values = listOf(primaryTradeId),
                            ).firstOrNull { candidate ->
                                candidate.id != rawPrimaryTask?.id &&
                                    AutomationPlatform.fromPackage(candidate.sourcePackage) == platform &&
                                    run {
                                        val cp = AutomationDraftPayload.fromJsonOrNull(candidate.parsedJson, candidate.extractedText)
                                        val cpType = cp?.observedTransactionType?.ifBlank { null } ?: cp?.transactionType
                                        cp != null &&
                                            AutomationDraftPayload.isReceiptType(cpType) &&
                                            !cp.legacyRefundTradeIdIndeterminate &&
                                            uniquePrimaryTradeIdOf(cp, candidate) == primaryTradeId
                                    }
                            }
                        }
                    }
                    rawPrimaryTask == null -> null
                    tradeIdentityKind == IDENTITY_TRADE_ID -> {
                        val state = TradeIdentityState(
                            namespace = namespace,
                            identityKind = IDENTITY_TRADE_ID,
                            identityValue = primaryTradeId,
                            taskState = rawPrimaryTask.state,
                            transactionId = rawPrimaryTask.savedTransactionId,
                            transactionDeleted = null,
                            taskParsedJson = rawPrimaryTask.parsedJson,
                            taskExtractedText = rawPrimaryTask.extractedText,
                            taskSourcePackage = rawPrimaryTask.sourcePackage,
                        )
                        when (classifyNonRefundTradeIdentity(state)) {
                            NonRefundIdentityMatch.PLATFORM_EXACT -> rawPrimaryTask
                            NonRefundIdentityMatch.MERCHANT_ONLY_IGNORE -> {
                                dao.deleteIdentityForTask(rawPrimaryTask.id, namespace, IDENTITY_TRADE_ID, primaryTradeId)
                                dao.insertAliasIndex(
                                    RecognitionAliasIndex(
                                        namespace = namespace,
                                        aliasKind = IDENTITY_MERCHANT_ORDER_NO,
                                        aliasValue = primaryTradeId,
                                        taskId = rawPrimaryTask.id,
                                    ),
                                )
                                null
                            }
                            NonRefundIdentityMatch.UNTYPED_AMBIGUOUS -> {
                                if (nonRefundPrimaryIsPlatform) {
                                    if (aliasTaskTimeMissingAdvisory == null) {
                                        aliasTaskTimeMissingAdvisory = "已存在旧版自动记账同单号记录，因缺少单号类型标签，已保留草稿请核对是否重复"
                                    }
                                    dao.findLiveTasksByAliases(
                                        namespace = namespace,
                                        kinds = listOf(IDENTITY_MERCHANT_ORDER_NO),
                                        values = listOf(primaryTradeId),
                                    ).firstOrNull { candidate ->
                                        candidate.id != rawPrimaryTask.id &&
                                            AutomationPlatform.fromPackage(candidate.sourcePackage) == platform &&
                                            run {
                                                val cp = AutomationDraftPayload.fromJsonOrNull(candidate.parsedJson, candidate.extractedText)
                                                val cpType = cp?.observedTransactionType?.ifBlank { null } ?: cp?.transactionType
                                                !AutomationDraftPayload.isReceiptType(cpType) &&
                                                    ImportOperationKeys.extractNamespaceTypedTradeIds(
                                                        payload = cp,
                                                        extractedText = candidate.extractedText,
                                                        targetNamespace = namespace,
                                                        taskSourcePackage = candidate.sourcePackage,
                                                    ).first.let { primaryTradeId in it }
                                            }
                                    }
                                } else {
                                    rawPrimaryTask
                                }
                            }
                        }
                    }
                    else -> rawPrimaryTask
                }
                if (existingPrimaryTask != null && AutomationPlatform.fromPackage(existingPrimaryTask.sourcePackage) == platform &&
                    AutomationDraftPayload.fromJsonOrNull(existingPrimaryTask.parsedJson, existingPrimaryTask.extractedText)
                        ?.let { payload ->
                            RecognitionIdentityHelpers.primaryObservationMatches(
                                payload, parsed, trustedPrimary = isRefundParsed || nonRefundPrimaryIsPlatform,
                            )
                        } != true
                ) {
                    identityConflictAdvisory = "单号归属或交易类型不一致，请核对是否为另一笔交易"
                } else if (existingPrimaryTask != null) {
                    val targetTask = if (isRefundParsed) {
                        cleanupLegacyFallbackIdentitiesForTask(existingPrimaryTask, namespace)
                    } else {
                        existingPrimaryTask
                    }
                    val matchSource = if (!isRefundParsed && nonRefundPrimaryIsPlatform) {
                        SavedMatchSource.OFFICIAL_TRADE_ID
                    } else {
                        SavedMatchSource.ALIAS_OR_OTHER
                    }
                    when (
                        val mergeOutcome = mergeMatchedTaskInTransaction(
                            ctx = ctx,
                            targetTask = targetTask,
                            matchSource = matchSource,
                            exactTimeAmountKeyForSupplemental = exactTimeAmountKey.takeUnless { exactTimeAmountKeyCollided },
                        )
                    ) {
                        is SavedOrDraftMergeOutcome.Merged -> return@withTransaction mergeOutcome.result
                        is SavedOrDraftMergeOutcome.Conflict -> identityConflictAdvisory = mergeOutcome.advisory
                    }
                }
            }

            var aliasMatchTieDetected = false
            if (lookupAliasTradeIds.isNotEmpty() || (!isRefundParsed && nonRefundMerchantOrderNos.isNotEmpty())) {
                val platformAliasSet = secondaryTradeIds.toSet()
                val fallbackAliasSet = fallbackAliasTradeIds.toSet()
                val candidateTasksById = LinkedHashMap<String, RecognitionTask>()
                for (aliasTradeId in lookupAliasTradeIds) {
                    if (aliasTradeId in platformAliasSet) {
                        dao.findIdentity(namespace, tradeIdentityKind, aliasTradeId)
                            ?.let { resolveLiveOrCleanDeletedIdentity(it) }
                            ?.takeUnless { isRefundParsed && isBlockedLegacyFallbackIdentityMatch(it, namespace, aliasTradeId) }
                            ?.let { candidateTasksById[it.id] = it }
                    }
                    if (isRefundParsed && aliasTradeId in fallbackAliasSet) {
                        dao.findIdentity(namespace, IDENTITY_REFUND_FALLBACK_ALIAS, aliasTradeId)
                            ?.let { resolveLiveOrCleanDeletedIdentity(it) }
                            ?.let { candidateTasksById[it.id] = it }
                        dao.findIdentity(namespace, IDENTITY_REFUND_TRADE_ID, aliasTradeId)
                            ?.let { resolveLiveOrCleanDeletedIdentity(it) }
                            ?.takeIf { task ->
                                val p = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)
                                 p != null && ImportOperationKeys.isPayloadTradeIdFallbackMerchantOnly(
                                     p, namespace, task.extractedText,
                                 )
                            }
                            ?.let { candidateTasksById[it.id] = it }
                    }
                }
                if (!isRefundParsed && nonRefundMerchantOrderNos.isNotEmpty()) {
                    for (task in dao.findLiveTasksByAliases(
                        namespace = namespace,
                        kinds = listOf(IDENTITY_MERCHANT_ORDER_NO),
                        values = nonRefundMerchantOrderNos,
                    )) {
                        candidateTasksById[task.id] = task
                    }
                    for (merchantOrder in nonRefundMerchantOrderNos) {
                        dao.findIdentity(namespace, IDENTITY_MERCHANT_ORDER_NO, merchantOrder)
                            ?.let { resolveLiveOrCleanDeletedIdentity(it) }
                            ?.let { candidateTasksById[it.id] = it }
                        dao.findIdentity(namespace, IDENTITY_TRADE_ID, merchantOrder)
                            ?.let { resolveLiveOrCleanDeletedIdentity(it) }
                            ?.takeIf { task ->
                                val state = TradeIdentityState(
                                    namespace = namespace,
                                    identityKind = IDENTITY_TRADE_ID,
                                    identityValue = merchantOrder,
                                    taskState = task.state,
                                    transactionId = task.savedTransactionId,
                                    transactionDeleted = null,
                                    taskParsedJson = task.parsedJson,
                                    taskExtractedText = task.extractedText,
                                    taskSourcePackage = task.sourcePackage,
                                )
                                classifyNonRefundTradeIdentity(state) == NonRefundIdentityMatch.MERCHANT_ONLY_IGNORE
                            }
                            ?.let { candidateTasksById[it.id] = it }
                    }
                }
                if (isRefundParsed) {
                    val refundAliasLookupValues = (platformAliasSet + fallbackAliasSet).toList()
                    if (refundAliasLookupValues.isNotEmpty()) {
                        for (task in dao.findLiveTasksByAliases(
                            namespace = namespace,
                            kinds = listOf(ALIAS_REFUND_ORIGIN_TRADE_ID, IDENTITY_REFUND_FALLBACK_ALIAS),
                            values = refundAliasLookupValues,
                        )) {
                            val candidatePayload = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)
                                ?: continue
                            val payloadObservedType = candidatePayload.observedTransactionType?.ifBlank { null }
                                ?: candidatePayload.transactionType
                            if (!AutomationDraftPayload.isReceiptType(payloadObservedType)) continue
                            val (platformIds, fallbackIds) = extractRoleScopedRefundIds(task, candidatePayload, namespace)
                            if (platformIds.any { it in platformAliasSet } || fallbackIds.any { it in fallbackAliasSet }) {
                                candidateTasksById[task.id] = task
                            }
                        }
                    }
                }
                val matchedCandidates = candidateTasksById.values.filter {
                    canMergeAliasWithTask(it, uniqueAlias = candidateTasksById.size == 1)
                }
                val chosenTask = when {
                    matchedCandidates.isEmpty() -> null
                    matchedCandidates.size == 1 -> matchedCandidates.single()
                    parsed.timeEvidenced -> {
                        val scored = matchedCandidates.map { task ->
                            val p = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)
                            val candidateAt = p?.observedOccurredAt ?: task.captureAt
                            task to abs(candidateAt - parsed.occurredAtEpochMs)
                        }
                        val minDelta = scored.minOf { it.second }
                        val winners = scored.filter { it.second == minDelta }
                        if (winners.size == 1) {
                            winners.single().first
                        } else {
                            aliasMatchTieDetected = true
                            aliasTaskTimeMissingAdvisory = "存在多笔同原单号同金额且时间接近的退款记录，无法唯一归属，已保留草稿请人工核对"
                            null
                        }
                    }
                    else -> {
                        aliasMatchTieDetected = true
                        aliasTaskTimeMissingAdvisory = "存在多笔同原单号同金额的退款记录，无法唯一归属，已保留草稿请人工核对"
                        null
                    }
                }
                if (chosenTask != null) {
                    val targetTask = if (isRefundParsed) {
                        cleanupLegacyFallbackIdentitiesForTask(chosenTask, namespace)
                    } else {
                        chosenTask
                    }
                    when (
                        val mergeOutcome = mergeMatchedTaskInTransaction(
                            ctx = ctx,
                            targetTask = targetTask,
                            matchSource = SavedMatchSource.ALIAS_OR_OTHER,
                            exactTimeAmountKeyForSupplemental = exactTimeAmountKey.takeUnless { exactTimeAmountKeyCollided },
                        )
                    ) {
                        is SavedOrDraftMergeOutcome.Merged -> return@withTransaction mergeOutcome.result
                        is SavedOrDraftMergeOutcome.Conflict -> identityConflictAdvisory = mergeOutcome.advisory
                    }
                }
            }

            when (val importOutcome = tryMatchImportedTransactionsInTransaction(ctx, aliasMatchTieDetected, aliasImportedTimeMissingAdvisory)) {
                is ImportLookupOutcome.Ignored -> return@withTransaction importOutcome.result
                is ImportLookupOutcome.Continue -> {
                    aliasMatchTieDetected = importOutcome.aliasMatchTieDetected
                    aliasImportedTimeMissingAdvisory = importOutcome.advisory
                }
            }

            if (!aliasMatchTieDetected && parsed.syntheticDedupKey != null) {
                val syntheticCandidates = LinkedHashMap<String, RecognitionTask>()
                for (t in dao.findLiveTasksBySyntheticKey(namespace, parsed.syntheticDedupKey)) {
                    syntheticCandidates[t.id] = t
                }
                dao.findIdentity(namespace, IDENTITY_SYNTHETIC_DETAIL, parsed.syntheticDedupKey)
                    ?.let { resolveLiveOrCleanDeletedIdentity(it) }
                    ?.let { syntheticCandidates.putIfAbsent(it.id, it) }
                val existingTask = syntheticCandidates.values.firstOrNull { candidate ->
                    if (candidate.id == unresolvedRefundPrimaryOwnerId) return@firstOrNull false
                    val payload = AutomationDraftPayload.fromJsonOrNull(candidate.parsedJson, candidate.extractedText)
                        ?: return@firstOrNull false
                    if ((payload.observedTransactionType?.ifBlank { null } ?: payload.transactionType) != parsed.transactionType) {
                        return@firstOrNull false
                    }
                    // A later collection can reuse the same initiator, amount and purpose.
                    if (!parsed.timeEvidenced && parsed.sceneTag == "群收款" && candidate.state != STATE_NEEDS_REVIEW) {
                        return@firstOrNull false
                    }
                    if (!RecognitionIdentityHelpers.sameObservedPartyAndType(payload, parsed)) return@firstOrNull false
                    if (isRefundParsed) {
                        canMergeAliasWithTask(candidate)
                    } else {
                        compareNonRefundIdentityRoles(
                            candidate, payload, namespace, rawPrimary, expensePlatformIds, expenseMerchantIds,
                        ) != false
                    }
                }
                if (existingTask != null) {
                    val targetTask = if (isRefundParsed) {
                        cleanupLegacyFallbackIdentitiesForTask(existingTask, namespace)
                    } else {
                        existingTask
                    }
                    val existingNs = AutomationPlatform.fromPackage(targetTask.sourcePackage)?.id
                    val updatedAlert = if (targetTask.state == STATE_NEEDS_REVIEW) {
                        mergeObservationIntoTask(
                            existing = targetTask,
                            parsed = parsed,
                            normalizedEvidence = normalizedEvidence,
                            now = now,
                            matchedAccountId = matchedAccount?.id,
                            activeAccounts = activeAccounts,
                            existingNamespace = existingNs,
                            incomingNamespace = namespace,
                        )
                    } else {
                        null
                    }
                    ensureSupplementalIdentities(
                        namespace = namespace,
                        taskId = targetTask.id,
                        transactionId = targetTask.savedTransactionId,
                        tradeIdentityKind = tradeIdentityKind,
                        tradeIds = allTradeIds,
                        fallbackAliasTradeIds = fallbackAliasTradeIds,
                        merchantOrderNos = nonRefundMerchantOrderNos,
                        scopedPlatformIds = currentScopedPlatformIds,
                        scopedMerchantIds = currentScopedMerchantNos,
                        syntheticDedupKey = parsed.syntheticDedupKey,
                        exactTimeAmountKey = exactTimeAmountKey,
                        promotedPrimaryRefundTradeId = primaryTradeId.takeIf { isRefundParsed },
                        promotedPlatformTradeId = rawPrimary.takeIf { nonRefundPrimaryIsPlatform },
                    )
                    return@withTransaction IngestResult.MergedDuplicate(targetTask.id, targetTask.state, updatedAlert)
                }
            }

            if (!aliasMatchTieDetected && exactTimeAmountKey != null) {
                when (val exactOutcome = tryMatchExactTimeAmountInTransaction(ctx, unresolvedRefundPrimaryOwnerId)) {
                    is ExactTimeMatchOutcome.Merged -> return@withTransaction exactOutcome.result
                    is ExactTimeMatchOutcome.Continue -> {
                        exactTimeAmountKeyCollided = exactOutcome.collided
                        if (exactOutcome.tieDetected) aliasMatchTieDetected = true
                        if (aliasTaskTimeMissingAdvisory == null && exactOutcome.tieAdvisory != null) {
                            aliasTaskTimeMissingAdvisory = exactOutcome.tieAdvisory
                        }
                        if (exactOutcome.conflictAdvisory != null) {
                            identityConflictAdvisory = exactOutcome.conflictAdvisory
                        }
                    }
                }
            }

            // Indexed same-minute lookup via recognition_candidate_index (no 20s capture window limit, no full-ledger scan).
            val minuteStartMs = (parsed.occurredAtEpochMs / 60_000L) * 60_000L
            val minuteEndMs = minuteStartMs + 59_999L
            val liveMinuteCandidates = if (isHistoryDetailParsed && parsed.timeEvidenced && parsed.amountMinor != null) {
                dao.findLiveTasksByTimeAndAmount(
                    namespace = namespace,
                    txType = parsed.transactionType,
                    amountMinor = parsed.amountMinor,
                    fromTimeMs = minuteStartMs,
                    toTimeMs = minuteEndMs,
                ).mapNotNull { task ->
                    val p = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)
                        ?: return@mapNotNull null
                    task to p
                }
            } else emptyList()
            // 小荷包自动攒常只有创建时间。仅在秒、金额、荷包及两端账户全部吻合时复用原任务。
            if (platform == AutomationPlatform.ALIPAY && parsed.transactionType == TX_TRANSFER &&
                parsed.sceneTag == "小荷包" && parsed.matchedTimeLabel == "创建时间" &&
                parsed.timeHasSeconds && parsed.amountStatus == AmountExtractionStatus.EXACT &&
                !parsed.merchant.isNullOrBlank() && matchedAccount != null &&
                !parsed.transferToAccountHint.isNullOrBlank() && liveMinuteCandidates.isNotEmpty() &&
                !aliasMatchTieDetected && identityConflictAdvisory == null
            ) {
                val destination = WeChatAccountMatcher.matchAccount(
                    parsed.transferToAccountHint, parsed.ephemeralTransferToCardTail4, activeAccounts, platform,
                )?.id
                val matches = liveMinuteCandidates.filter { (task, previous) ->
                    destination != null && destination != matchedAccount.id &&
                        previous.sceneTag == parsed.sceneTag && previous.observedMerchant == parsed.merchant &&
                        previous.observedTimeLabel == parsed.matchedTimeLabel && previous.hasExactObservedTimeSeconds &&
                        previous.observedOccurredAt == parsed.occurredAtEpochMs &&
                        previous.accountId == matchedAccount.id && previous.toAccountId == destination &&
                        previous.paymentChannelHint == parsed.paymentChannelHint &&
                        compareNonRefundIdentityRoles(
                            task, previous, namespace, rawPrimary, expensePlatformIds, expenseMerchantIds,
                        ) != false
                }
                val owner = matches.singleOrNull()?.first
                if (owner != null) {
                    when (val merge = mergeMatchedTaskInTransaction(
                        ctx, owner, SavedMatchSource.HISTORY_BACKFILL, exactTimeAmountKeyForSupplemental = null,
                    )) {
                        is SavedOrDraftMergeOutcome.Merged -> return@withTransaction merge.result
                        is SavedOrDraftMergeOutcome.Conflict -> identityConflictAdvisory = merge.advisory
                    }
                } else if (matches.size > 1) {
                    historyBackfillAdvisory = "存在多笔相同时间、金额和账户的小荷包记录，请核对是否重复"
                }
            }
            val pendingMinute = liveMinuteCandidates.filter { (task, p) ->
                task.state == STATE_NEEDS_REVIEW &&
                    task.pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL &&
                    RecognitionIdentityHelpers.sameHistoryMinute(p, parsed)
            }

            // Reopening a history detail at any later time (or silently binding a newly revealed trade ID onto an
            // already-saved ID-less record) uses observed facts without tx.version or manual-account edit locks.
            if (isHistoryDetailParsed && parsed.transactionType == TX_EXPENSE &&
                !aliasMatchTieDetected && !exactTimeAmountKeyCollided && identityConflictAdvisory == null &&
                aliasTaskTimeMissingAdvisory == null && aliasImportedTimeMissingAdvisory == null &&
                parsed.timeEvidenced && RecognitionIdentityHelpers.isHistoryBackfillTimeLabel(parsed.matchedTimeLabel) &&
                parsed.amountStatus == AmountExtractionStatus.EXACT && parsed.amountMinor != null &&
                RecognitionIdentityHelpers.normalizeHistoryMatchMerchant(parsed.merchant) != null
            ) {
                val exactObservedMatches = liveMinuteCandidates.filter { (_, p) ->
                    p.observedOccurredAt == parsed.occurredAtEpochMs &&
                        p.observedTimeHasSeconds == parsed.timeHasSeconds &&
                        RecognitionIdentityHelpers.areExactSecondMerchantsCompatible(p.observedMerchant, parsed.merchant) &&
                        RecognitionIdentityHelpers.normalizeHistoryMatchMerchant(p.observedMerchant) != null
                }
                if (exactObservedMatches.size > 1) {
                    aliasMatchTieDetected = true
                    historyBackfillAdvisory = "存在多笔相同时间、金额和商家的历史账单，请核对是否重复"
                } else if (exactObservedMatches.size == 1) {
                    val (matchedTask, matchedPayload) = exactObservedMatches.single()
                    val isPosted = matchedTask.state == STATE_SAVED
                    val taskIdentityKinds = dao.identitiesForTask(matchedTask.id).map { it.identityKind } +
                        dao.aliasesForTask(matchedTask.id).map { it.aliasKind }
                    if (RecognitionIdentityHelpers.sameHistoryEvidence(
                            matchedPayload, parsed, taskIdentityKinds, platform, posted = isPosted,
                        )
                    ) {
                        when (
                            val merge = mergeMatchedTaskInTransaction(
                                ctx = ctx,
                                targetTask = matchedTask,
                                matchSource = SavedMatchSource.HISTORY_BACKFILL,
                                exactTimeAmountKeyForSupplemental = exactTimeAmountKey,
                            )
                        ) {
                            is SavedOrDraftMergeOutcome.Merged -> return@withTransaction merge.result
                            is SavedOrDraftMergeOutcome.Conflict -> identityConflictAdvisory = merge.advisory
                        }
                    }
                }
            }

            if (!aliasMatchTieDetected && identityConflictAdvisory == null) {
                when (val backfillOutcome = tryHistoryDetailBackfillInTransaction(ctx, unresolvedRefundPrimaryOwnerId, exactTimeAmountKeyCollided)) {
                    is HistoryBackfillOutcome.Merged -> return@withTransaction backfillOutcome.result
                    is HistoryBackfillOutcome.Continue -> {
                        backfillReason = backfillOutcome.reason
                        if (backfillOutcome.conflictAdvisory != null) {
                            identityConflictAdvisory = backfillOutcome.conflictAdvisory
                        }
                        if (backfillOutcome.backfillAdvisory != null) {
                            historyBackfillAdvisory = backfillOutcome.backfillAdvisory
                        }
                    }
                }
            }

            // Live checkout session enrichment: brief PAYMENT_SUCCESS -> live delivery/commerce order detail
            // (with checkoutAmountHintMinor carried from the same payment session, no 20s cutoff).
            if (!aliasMatchTieDetected &&
                identityConflictAdvisory == null &&
                parsed.pageType == PAGE_PAYMENT_SUCCESS &&
                parsed.transactionType == TX_EXPENSE &&
                parsed.amountMinor != null &&
                snapshot.checkoutAmountHintMinor != null &&
                snapshot.checkoutAmountHintMinor == parsed.amountMinor
            ) {
                val sessionCandidates = dao.findLiveTasksByAmountOrOriginal(namespace, TX_EXPENSE, parsed.amountMinor)
                    .filter { existing ->
                        if ((existing.state != STATE_NEEDS_REVIEW && existing.state != STATE_SAVED) ||
                            existing.pageType != PAGE_PAYMENT_SUCCESS
                        ) return@filter false
                        if (abs(snapshot.capturedAtEpochMs - existing.captureAt) > AutomationWindowPolicy.CHECKOUT_SESSION_TTL_MS) return@filter false
                        val ep = AutomationDraftPayload.fromJsonOrNull(existing.parsedJson, existing.extractedText) ?: return@filter false
                        if (compareNonRefundIdentityRoles(existing, ep, namespace, rawPrimary, expensePlatformIds, expenseMerchantIds) == false) {
                            return@filter false
                        }
                        if (WeChatAccountMatcher.channelsConflict(ep.paymentChannelHint, null, parsed.paymentChannelHint, parsed.ephemeralCardTail4, platform)) {
                            return@filter false
                        }
                        RecognitionIdentityHelpers.areExactSecondMerchantsCompatible(ep.observedMerchant, parsed.merchant)
                    }
                if (sessionCandidates.size == 1) {
                    when (
                        val mergeOutcome = mergeMatchedTaskInTransaction(
                            ctx = ctx,
                            targetTask = sessionCandidates.single(),
                            matchSource = SavedMatchSource.ALIAS_OR_OTHER,
                            preferMoreSpecificMerchant = true,
                            exactTimeAmountKeyForSupplemental = exactTimeAmountKey.takeUnless { exactTimeAmountKeyCollided },
                        )
                    ) {
                        is SavedOrDraftMergeOutcome.Merged -> return@withTransaction mergeOutcome.result
                        is SavedOrDraftMergeOutcome.Conflict -> identityConflictAdvisory = mergeOutcome.advisory
                    }
                }
            }

            if (!aliasMatchTieDetected && identityConflictAdvisory == null) {
                val candidatePool = if (parsed.amountMinor != null) {
                    dao.findLiveTasksByAmountOrOriginal(namespace, parsed.transactionType, parsed.amountMinor)
                } else {
                    dao.findRecentLiveCandidatesForNamespace(namespace, parsed.transactionType)
                }
                val recentMatches = candidatePool.filter { recent ->
                    recent.id != unresolvedRefundPrimaryOwnerId && !isInactiveState(recent.state) && isSameUnidentifiedCallback(
                        existing = recent,
                        existingPayload = AutomationDraftPayload.fromJsonOrNull(recent.parsedJson, recent.extractedText),
                        parsed = parsed,
                        normalizedEvidence = normalizedEvidence,
                        captureAt = snapshot.capturedAtEpochMs,
                        namespace = namespace,
                        newRefundPlatformIds = refundPlatformIds,
                        newRefundFallbackIds = refundFallbackIds,
                        newExpensePlatformIds = expensePlatformIds,
                        newExpenseMerchantIds = expenseMerchantIds,
                    )
                }
                val chosenRecent = when {
                    recentMatches.isEmpty() -> null
                    recentMatches.size == 1 -> recentMatches.single()
                    !isRefundParsed -> {
                        aliasMatchTieDetected = true
                        historyBackfillAdvisory = "存在多笔相似的识别记录，请核对是否重复"
                        null
                    }
                    parsed.timeEvidenced -> {
                        val scored = recentMatches.map { task ->
                            val p = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)
                            val candidateAt = p?.observedOccurredAt ?: task.captureAt
                            task to abs(candidateAt - parsed.occurredAtEpochMs)
                        }
                        val minDelta = scored.minOf { it.second }
                        val winners = scored.filter { it.second == minDelta }
                        if (winners.size == 1) {
                            winners.single().first
                        } else {
                            aliasMatchTieDetected = true
                            aliasTaskTimeMissingAdvisory = "存在多笔同原单号同金额且时间接近的退款记录，无法唯一归属，已保留草稿请人工核对"
                            null
                        }
                    }
                    else -> {
                        aliasMatchTieDetected = true
                        aliasTaskTimeMissingAdvisory = "存在多笔同原单号同金额的退款记录，无法唯一归属，已保留草稿请人工核对"
                        null
                    }
                }
                if (chosenRecent != null) {
                    val targetRecent = if (isRefundParsed) {
                        cleanupLegacyFallbackIdentitiesForTask(chosenRecent, namespace)
                    } else {
                        chosenRecent
                    }
                    when (
                        val mergeOutcome = mergeMatchedTaskInTransaction(
                            ctx = ctx,
                            targetTask = targetRecent,
                            matchSource = SavedMatchSource.ALIAS_OR_OTHER,
                            exactTimeAmountKeyForSupplemental = exactTimeAmountKey.takeUnless { exactTimeAmountKeyCollided },
                        )
                    ) {
                        is SavedOrDraftMergeOutcome.Merged -> return@withTransaction mergeOutcome.result
                        is SavedOrDraftMergeOutcome.Conflict -> identityConflictAdvisory = mergeOutcome.advisory
                    }
                }
            }

            // Delayed discount settlement refinement (no 5s limit, no prior non-blank merchant requirement).
            if (identityConflictAdvisory == null &&
                parsed.pageType == PAGE_PAYMENT_SUCCESS &&
                parsed.transactionType == TX_EXPENSE &&
                parsed.amountMinor != null &&
                parsed.discountMinor > 0L
            ) {
                val expectedOriginalAmount = runCatching { Math.addExact(parsed.amountMinor, parsed.discountMinor) }.getOrNull()
                if (expectedOriginalAmount != null) {
                    val samePlatformCandidates = dao.findPendingTasksByOriginalAmount(
                        namespace = namespace,
                        txType = TX_EXPENSE,
                        originalAmountMinor = expectedOriginalAmount,
                    ).filter { existing ->
                        if (existing.state != STATE_NEEDS_REVIEW || existing.pageType != PAGE_PAYMENT_SUCCESS) return@filter false
                        val existingPayload = AutomationDraftPayload.fromJsonOrNull(existing.parsedJson, existing.extractedText)
                            ?: return@filter false
                        if (compareNonRefundIdentityRoles(
                                existing, existingPayload, namespace, rawPrimary, expensePlatformIds, expenseMerchantIds,
                            ) == false
                        ) return@filter false
                        if (WeChatAccountMatcher.channelsConflict(
                                existingPayload.paymentChannelHint, null, parsed.paymentChannelHint, parsed.ephemeralCardTail4, platform,
                            )
                        ) return@filter false
                        existingPayload.observedTransactionType == TX_EXPENSE &&
                            existingPayload.discountMinor <= 0L &&
                            existingPayload.observedAmountMinor == expectedOriginalAmount &&
                            RecognitionIdentityHelpers.areExactSecondMerchantsCompatible(existingPayload.observedMerchant, parsed.merchant)
                    }
                    if (samePlatformCandidates.size == 1) {
                        val existing = samePlatformCandidates.single()
                        val updatedAlert = mergeObservationIntoTask(
                            existing = existing,
                            parsed = parsed,
                            normalizedEvidence = normalizedEvidence,
                            now = now,
                            matchedAccountId = matchedAccount?.id,
                            activeAccounts = activeAccounts,
                            preferMoreSpecificMerchant = true,
                            existingNamespace = namespace,
                            incomingNamespace = namespace,
                            allowDiscountAmountRefinement = true,
                        )
                        ensureSupplementalIdentities(
                            namespace = namespace,
                            taskId = existing.id,
                            transactionId = existing.savedTransactionId,
                            tradeIdentityKind = tradeIdentityKind,
                            tradeIds = allTradeIds,
                            fallbackAliasTradeIds = fallbackAliasTradeIds,
                            merchantOrderNos = nonRefundMerchantOrderNos,
                            scopedPlatformIds = currentScopedPlatformIds,
                            scopedMerchantIds = currentScopedMerchantNos,
                            syntheticDedupKey = parsed.syntheticDedupKey,
                            exactTimeAmountKey = exactTimeAmountKey.takeUnless { exactTimeAmountKeyCollided },
                            promotedPrimaryRefundTradeId = null,
                            promotedPlatformTradeId = rawPrimary.takeIf { nonRefundPrimaryIsPlatform },
                        )
                        return@withTransaction IngestResult.MergedDuplicate(existing.id, existing.state, updatedAlert)
                    }
                }
            }

            var hasUnlinkedCrossPlatformCandidate = false
            if (identityConflictAdvisory == null && parsed.pageType == PAGE_PAYMENT_SUCCESS && parsed.amountMinor != null) {
                val crossCandidates = dao.findLiveTasksAcrossPlatformsByAmount(parsed.transactionType, parsed.amountMinor)
                for (existing in crossCandidates) {
                    if (isInactiveState(existing.state) || existing.pageType != PAGE_PAYMENT_SUCCESS) continue
                    val existingPlatform = AutomationPlatform.fromPackage(existing.sourcePackage) ?: continue
                    if (existingPlatform == platform || existingPlatform.isWallet == platform.isWallet) continue
                    val existingPayload = AutomationDraftPayload.fromJsonOrNull(existing.parsedJson, existing.extractedText) ?: continue
                    val existingObservedTxType = existingPayload.observedTransactionType?.ifBlank { null }
                    val existingAmount = existingPayload.observedAmountMinor
                    if (existingObservedTxType == null || existingObservedTxType != parsed.transactionType || existingAmount != parsed.amountMinor) continue
                    val sameSharedTradeId = existingPayload.tradeId != null && parsed.tradeId != null && existingPayload.tradeId == parsed.tradeId
                    val withinCheckoutSession = abs(existing.captureAt - snapshot.capturedAtEpochMs) <= AutomationWindowPolicy.CHECKOUT_SESSION_TTL_MS
                    if (!sameSharedTradeId && !withinCheckoutSession) continue
                    if (!hasCrossPlatformLinkEvidence(existingPlatform, existingPayload, existing.extractedText, platform, parsed)) {
                        if (withinCheckoutSession) hasUnlinkedCrossPlatformCandidate = true
                        continue
                    }
                    val updatedAlert = if (existing.state == STATE_NEEDS_REVIEW) {
                        mergeObservationIntoTask(
                            existing = existing,
                            parsed = parsed,
                            normalizedEvidence = normalizedEvidence,
                            now = now,
                            matchedAccountId = matchedAccount?.id,
                            activeAccounts = activeAccounts,
                            preferMoreSpecificMerchant = true,
                            existingNamespace = existingPlatform.id,
                            incomingNamespace = namespace,
                        )
                    } else {
                        null
                    }
                    ensureSupplementalIdentities(
                        namespace = namespace,
                        taskId = existing.id,
                        transactionId = existing.savedTransactionId,
                        tradeIdentityKind = tradeIdentityKind,
                        tradeIds = allTradeIds,
                        fallbackAliasTradeIds = fallbackAliasTradeIds,
                        merchantOrderNos = nonRefundMerchantOrderNos,
                        scopedPlatformIds = currentScopedPlatformIds,
                        scopedMerchantIds = currentScopedMerchantNos,
                        syntheticDedupKey = parsed.syntheticDedupKey,
                        exactTimeAmountKey = exactTimeAmountKey.takeUnless { exactTimeAmountKeyCollided },
                        promotedPrimaryRefundTradeId = primaryTradeId.takeIf { isRefundParsed },
                        promotedPlatformTradeId = rawPrimary.takeIf { nonRefundPrimaryIsPlatform },
                    )
                    return@withTransaction IngestResult.MergedDuplicate(existing.id, existing.state, updatedAlert)
                }
            }

            // No transaction ID on the share page. Bind only the candidate the user was asked about.
            val groupCandidates = if (isGroupPage && parsed.amountMinor != null) {
                val incoming = AutomationDraftPayload.fromParsed("group", parsed, 0, accountId = matchedAccount?.id)
                groupCandidates(namespace, incoming, snapshot.capturedAtEpochMs)
            } else emptyList()
            val groupAdvisory = when (groupCandidates.size) {
                0 -> null
                1 -> "有同一发起人、同金额的群收款，请核对是否为同一笔"
                else -> "有多笔同一发起人、同金额的群收款，请逐笔核对"
            }
            val advisory = foundation.recurring.paymentOverlap(
                parsed.transactionType, parsed.amountMinor, parsed.occurredAtEpochMs,
            )?.reason ?: aliasTaskTimeMissingAdvisory
                ?: aliasImportedTimeMissingAdvisory
                ?: identityConflictAdvisory
                ?: groupAdvisory
                ?: historyBackfillAdvisory
                ?: (if (pendingMinute.isNotEmpty()) "待核对中有同分钟同金额的记录，已分别保留，请确认是否为新的一笔" else null)
                ?: buildSameAmountAdvisory(platform, snapshot.capturedAtEpochMs, parsed)
                ?: buildLedgerNearTimeAdvisory(parsed)
                ?: if (hasUnlinkedCrossPlatformCandidate) {
                    "45秒内检测到其他平台同金额交易，已分别保留，请核对是否重复"
                } else {
                    null
                }
            val safeExactTimeAmountKey = exactTimeAmountKey.takeUnless { exactTimeAmountKeyCollided }
            val taskId = UUID.randomUUID().toString()
            val zoneOffsetMin = ZoneId.systemDefault().rules.getOffset(Instant.ofEpochMilli(parsed.occurredAtEpochMs)).totalSeconds / 60
            val initialIdentities = buildList {
                if (primaryTradeId != null) {
                    add(LinkedRecognitionIdentity(namespace, tradeIdentityKind, primaryTradeId))
                }
                secondaryTradeIds.forEach { alias ->
                    add(LinkedRecognitionIdentity(namespace, tradeIdentityKind, alias))
                }
                fallbackAliasTradeIds.forEach { alias ->
                    add(LinkedRecognitionIdentity(namespace, IDENTITY_REFUND_FALLBACK_ALIAS, alias))
                }
                nonRefundMerchantOrderNos.forEach { alias ->
                    add(LinkedRecognitionIdentity(namespace, IDENTITY_MERCHANT_ORDER_NO, alias))
                }
                if (parsed.syntheticDedupKey != null) {
                    add(LinkedRecognitionIdentity(namespace, IDENTITY_SYNTHETIC_DETAIL, parsed.syntheticDedupKey))
                }
                if (safeExactTimeAmountKey != null) {
                    add(LinkedRecognitionIdentity(namespace, IDENTITY_EXACT_TIME_AMOUNT, safeExactTimeAmountKey))
                }
            }.distinct()
            val memorySuggestion = if (parsed.transactionType == TX_EXPENSE || parsed.transactionType == TX_INCOME) {
                foundation.memoryRules.resolveSuggestionInTransaction(
                    direction = parsed.transactionType,
                    platform = platform,
                    merchant = parsed.merchant,
                    parsedNote = parsed.note?.takeIf { !parsed.noteAutoGenerated },
                    itemNames = parsed.itemNames,
                    existingAccountId = matchedAccount?.id,
                )
            } else {
                MemorySuggestion()
            }
            val initialAccountId = matchedAccount?.id ?: memorySuggestion.fallbackAccountId
            val initialAccountSuggestedByMemory = matchedAccount == null && memorySuggestion.fallbackAccountId != null
            val initialCategoryId = memorySuggestion.categoryId
            val initialCategorySuggestedByMemory = initialCategoryId != null
            // Memory rules only match category and fallback account; never overwrite or inject note (C8).
            val initialTagNames = if (foundation.isAutoChannelTagEnabledNow()) {
                listOf(platform.shortName)
            } else {
                emptyList()
            }
            val matchedAccountName = initialAccountId?.let { id ->
                activeAccounts.firstOrNull { it.id == id }?.name
            }
            val matchedCategoryName = initialCategoryId?.let { id ->
                database.foundation().category(id)?.name
            }
            val matchedToAccount = if (parsed.transactionType == TX_TRANSFER && !parsed.transferToAccountHint.isNullOrBlank()) {
                WeChatAccountMatcher.matchAccount(
                    paymentChannelHint = parsed.transferToAccountHint,
                    ephemeralCardTail4 = parsed.ephemeralTransferToCardTail4,
                    accounts = activeAccounts,
                    platform = platform,
                )?.takeIf { it.id != initialAccountId }
            } else {
                null
            }
            val payload = AutomationDraftPayload.fromParsed(
                operationKey = "${platform.defaultOperationKeyPrefix()}$taskId",
                parsed = parsed,
                utcOffsetMin = zoneOffsetMin,
                advisoryNotice = advisory,
                accountId = initialAccountId,
                namespace = namespace,
            ).copy(
                groupCandidateId = groupCandidates.singleOrNull()?.id,
                toAccountId = matchedToAccount?.id,
                confirmedInternalTransfer = parsed.confirmedInternalTransfer &&
                    matchedAccount != null && matchedToAccount != null,
                categoryId = initialCategoryId,
                accountSuggestedByMemory = initialAccountSuggestedByMemory,
                categorySuggestedByMemory = initialCategorySuggestedByMemory,
                noteSuggestedByMemory = false,
                tagNames = initialTagNames,
                meituanRetryObservedAt = if (platform == AutomationPlatform.MEITUAN && allowHistoryDetail &&
                    parsed.pageType == WeChatPaymentParser.PAGE_PAYMENT_SUCCESS && parsed.transactionType == TX_EXPENSE &&
                    !parsed.timeEvidenced && parsed.amountStatus == AmountExtractionStatus.EXACT &&
                    snapshot.checkoutAmountHintMinor == null && snapshot.detailMerchantHint == null
                ) MeituanRetryObservation.validFirstTime(snapshot.meituanRetryObservedAt, snapshot.capturedAtEpochMs) else null,
            ).withLinkedIdentities(initialIdentities)
            val createdTask = RecognitionTask(
                id = taskId,
                sourcePackage = snapshot.packageName,
                pageType = parsed.pageType,
                state = STATE_NEEDS_REVIEW,
                captureAt = snapshot.capturedAtEpochMs,
                extractedText = normalizedEvidence.ifBlank { null },
                parsedJson = payload.toJson(),
                createdAt = now,
                updatedAt = now,
            )
            dao.insertTask(createdTask)
            syncCandidateAndAliasIndexes(createdTask, payload, namespace)
            if (primaryTradeId != null) {
                var existingPrimaryRow = dao.findIdentity(namespace, tradeIdentityKind, primaryTradeId)
                if (existingPrimaryRow != null) {
                    val owner = dao.taskById(existingPrimaryRow.taskId)
                    if (owner == null || isInactiveState(owner.state)) {
                        clearTaskIndexes(existingPrimaryRow.taskId)
                        existingPrimaryRow = null
                    }
                }
                if (existingPrimaryRow == null) {
                    dao.insertIdentity(
                        RecognitionIdentity(
                            namespace = namespace,
                            identityKind = tradeIdentityKind,
                            identityValue = primaryTradeId,
                            taskId = taskId,
                        ),
                    )
                }
            }
            ensureSupplementalIdentities(
                namespace = namespace,
                taskId = taskId,
                transactionId = null,
                tradeIdentityKind = tradeIdentityKind,
                tradeIds = secondaryTradeIds,
                fallbackAliasTradeIds = fallbackAliasTradeIds,
                merchantOrderNos = nonRefundMerchantOrderNos,
                scopedPlatformIds = currentScopedPlatformIds,
                scopedMerchantIds = currentScopedMerchantNos,
                syntheticDedupKey = parsed.syntheticDedupKey,
                exactTimeAmountKey = safeExactTimeAmountKey,
            )
            IngestResult.CreatedDraft(
                taskId = taskId,
                merchant = AutomationNoteSynthesizer.cleanSpecificMerchant(parsed.merchant) ?: payload.note ?: parsed.merchant,
                amountMinor = parsed.amountMinor,
                amountStatus = parsed.amountStatus,
                pageType = parsed.pageType,
                transactionType = parsed.transactionType,
                sceneTag = parsed.sceneTag,
                matchedAccountName = matchedAccountName,
                sourcePackage = snapshot.packageName,
                matchedAccountId = initialAccountId,
                confirmedDestinationId = payload.toAccountId,
                confirmedDestination = matchedToAccount?.name?.takeIf { payload.confirmedInternalTransfer },
                matchedCategoryId = initialCategoryId,
                matchedCategoryName = matchedCategoryName,
                accountSuggestedByMemory = initialAccountSuggestedByMemory,
                backfillReason = if (platform == AutomationPlatform.MEITUAN && isHistoryDetailParsed &&
                    parsed.transactionType == TX_EXPENSE
                ) {
                    if (identityConflictAdvisory != null || aliasMatchTieDetected) {
                        HistoryBackfillReason.IDENTITY_UNCERTAIN
                    } else {
                        backfillReason ?: HistoryBackfillReason.INSUFFICIENT_EVIDENCE
                    }
                } else null,
                isSuspectedDuplicate = !advisory.isNullOrBlank(),
                canResolveSame = payload.canResolveSame,
                advisoryNotice = advisory,
            )
        }.also { result ->
            if (parsed.transactionType == TX_TRANSFER) {
                when (result) {
                    is IngestResult.CreatedDraft -> result.transferEvidence = TransferEvidence(result.taskId, result.toAlert().taskVersion, parsed)
                    is IngestResult.MergedDuplicate -> if (result.existingState == STATE_NEEDS_REVIEW) {
                        pendingVersion(result.taskId)?.let { result.transferEvidence = TransferEvidence(result.taskId, it, parsed) }
                    }
                    is IngestResult.Ignored -> Unit
                }
            }
            val justObservedCheckout = snapshot.liveCheckoutAt?.let {
                it <= snapshot.capturedAtEpochMs && isNearBillTime(it, snapshot.capturedAtEpochMs)
            } == true
            if (parsed.pageType == WeChatPaymentParser.PAGE_PAYMENT_SUCCESS &&
                parsed.transactionType == TX_EXPENSE && (parsed.timeEvidenced || justObservedCheckout) &&
                isNearBillTime(parsed.occurredAtEpochMs, snapshot.capturedAtEpochMs)
            ) {
                val taskId = when (result) {
                    is IngestResult.CreatedDraft -> result.taskId
                    is IngestResult.MergedDuplicate -> result.taskId.takeIf { result.existingState == STATE_NEEDS_REVIEW }
                    is IngestResult.Ignored -> null
                }
                taskId?.let { onPaymentLocation(PaymentLocationEvent(it, parsed.occurredAtEpochMs)) }
            }
        }
    }

    private fun isInactiveState(state: String): Boolean =
        state == STATE_DELETED || state == STATE_DISMISSED

    private suspend fun clearTaskIndexes(taskId: String) {
        dao.deleteIdentitiesForTask(taskId)
        dao.deleteAliasesForTask(taskId)
        dao.deleteCandidateIndexForTask(taskId)
    }

    private suspend fun syncCandidateAndAliasIndexes(
        task: RecognitionTask,
        payload: AutomationDraftPayload,
        fallbackNamespace: String? = null,
    ) {
        if (isInactiveState(task.state)) {
            clearTaskIndexes(task.id)
            return
        }
        val ns = (AutomationPlatform.fromPackage(task.sourcePackage)?.id ?: fallbackNamespace ?: NAMESPACE_WECHAT)
            .trim()
            .uppercase()
        val txType = payload.observedTransactionType?.ifBlank { null } ?: payload.transactionType
        val obsAmt = payload.observedAmountMinor
        val obsDisc = payload.discountMinor.coerceAtLeast(0L)
        val obsOrig = if (obsAmt != null) {
            if (obsDisc > 0L) runCatching { Math.addExact(obsAmt, obsDisc) }.getOrNull() ?: obsAmt else obsAmt
        } else null
        dao.upsertCandidateIndex(
            RecognitionCandidateIndex(
                taskId = task.id,
                namespace = ns,
                txType = txType,
                observedAmountMinor = obsAmt,
                observedOriginalMinor = obsOrig,
                observedTimeMs = payload.observedOccurredAt,
                timeHasSeconds = payload.hasExactObservedTimeSeconds,
                captureAt = task.captureAt,
                normalizedMerchant = RecognitionIdentityHelpers.normalizeHistoryMatchMerchant(payload.observedMerchant),
                syntheticKey = payload.syntheticDedupKey?.trim()?.takeIf { it.isNotEmpty() },
            ),
        )
        if (AutomationDraftPayload.isReceiptType(txType)) {
            val (platIds, fallbackIds) = extractRoleScopedRefundIds(task, payload, ns)
            val primaryRef = payload.tradeId?.trim()?.takeIf { payload.tradeIdIsPrimaryRefundId && it.isNotEmpty() }
            for (pid in platIds) {
                val clean = pid.trim()
                if (clean.isNotEmpty() && clean != primaryRef) {
                    dao.insertAliasIndex(RecognitionAliasIndex(ns, ALIAS_REFUND_ORIGIN_TRADE_ID, clean, task.id))
                }
            }
            for (fid in fallbackIds) {
                val clean = fid.trim()
                if (clean.isNotEmpty()) {
                    dao.insertAliasIndex(RecognitionAliasIndex(ns, IDENTITY_REFUND_FALLBACK_ALIAS, clean, task.id))
                }
            }
        } else {
            val (_, merchIds) = ImportOperationKeys.extractNamespaceTypedTradeIds(
                payload = payload,
                extractedText = task.extractedText,
                targetNamespace = ns,
                taskSourcePackage = task.sourcePackage,
            )
            for (mid in merchIds) {
                val clean = mid.trim()
                if (clean.isNotEmpty()) {
                    dao.insertAliasIndex(RecognitionAliasIndex(ns, IDENTITY_MERCHANT_ORDER_NO, clean, task.id))
                }
            }
            for (scoped in payload.scopedMerchantOrderNos) {
                val cleanNs = scoped.namespace.trim().uppercase()
                val cleanVal = scoped.value.trim()
                if (cleanNs.isNotEmpty() && cleanVal.isNotEmpty()) {
                    dao.insertAliasIndex(RecognitionAliasIndex(cleanNs, IDENTITY_MERCHANT_ORDER_NO, cleanVal, task.id))
                }
            }
        }
    }

    private suspend fun resolveLiveOrCleanDeletedIdentity(identity: RecognitionIdentity): RecognitionTask? {
        val task = dao.taskById(identity.taskId)
        if (task == null || isInactiveState(task.state)) {
            clearTaskIndexes(identity.taskId)
            return null
        }
        return task
    }

    private fun isBlockedLegacyFallbackIdentityMatch(
        task: RecognitionTask,
        namespace: String,
        matchedValue: String,
    ): Boolean {
        val payload = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)
            ?: return false
        if (!ImportOperationKeys.isPayloadTradeIdFallbackMerchantOnly(payload, namespace, task.extractedText)) return false
        val rawPayloadTrade = payload.tradeId?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        val derivedOfRaw = if (namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true)) {
            ImportOperationKeys.alipayRefundOriginFromTradeId(rawPayloadTrade)
        } else {
            null
        }
        return matchedValue == rawPayloadTrade || (derivedOfRaw != null && matchedValue == derivedOfRaw)
    }

    private suspend fun cleanupLegacyFallbackIdentitiesForTask(
        task: RecognitionTask,
        namespace: String,
    ): RecognitionTask {
        val payload = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)
            ?: return task
        if (!ImportOperationKeys.isPayloadTradeIdFallbackMerchantOnly(payload, namespace, task.extractedText)) return task
        val rawFallback = payload.tradeId?.trim()?.takeIf { it.isNotEmpty() } ?: return task
        val derivedOfRaw = if (namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true)) {
            ImportOperationKeys.alipayRefundOriginFromTradeId(rawFallback)
        } else {
            null
        }
        dao.deleteIdentityForTask(task.id, namespace, IDENTITY_REFUND_TRADE_ID, rawFallback)
        if (derivedOfRaw != null && derivedOfRaw != rawFallback) {
            dao.deleteIdentityForTask(task.id, namespace, IDENTITY_REFUND_TRADE_ID, derivedOfRaw)
        }
        dao.insertAliasIndex(
            RecognitionAliasIndex(
                namespace = namespace.uppercase(),
                aliasKind = IDENTITY_REFUND_FALLBACK_ALIAS,
                aliasValue = rawFallback,
                taskId = task.id,
            ),
        )
        val upperNs = namespace.uppercase()
        val rebuiltLinked = buildList {
            for (item in payload.linkedIdentities) {
                val itemNs = item.namespace.trim().uppercase()
                val itemVal = item.identityValue.trim()
                if (itemNs == upperNs && item.identityKind == IDENTITY_REFUND_TRADE_ID) {
                    if (derivedOfRaw != null && itemVal == derivedOfRaw) continue
                    if (itemVal == rawFallback) {
                        add(LinkedRecognitionIdentity(namespace, IDENTITY_REFUND_FALLBACK_ALIAS, rawFallback))
                        continue
                    }
                }
                add(item)
            }
            add(LinkedRecognitionIdentity(namespace, IDENTITY_REFUND_FALLBACK_ALIAS, rawFallback))
        }.distinct()
        val cleanedPayload = payload.copy(
            linkedIdentities = rebuiltLinked,
            tradeIdIsFallbackMerchantAlias = true,
        )
        if (cleanedPayload != payload && (task.state == STATE_NEEDS_REVIEW || task.state == STATE_SAVED)) {
            val now = System.currentTimeMillis()
            check(
                dao.updateTaskParsedJson(
                    id = task.id,
                    expectedVersion = task.version,
                    nextVersion = Math.addExact(task.version, 1L),
                    parsedJson = cleanedPayload.toJson(),
                    updatedAt = now,
                ) == 1,
            ) { "并发清理识别任务身份失败" }
            return requireNotNull(dao.taskById(task.id))
        }
        return task
    }

    private fun extractRoleScopedRefundIds(
        task: RecognitionTask,
        payload: AutomationDraftPayload,
        namespace: String,
    ): Pair<Set<String>, Set<String>> =
        RecognitionIdentityHelpers.extractRoleScopedRefundIds(task, payload, namespace)

    private fun canMatchRefundRoles(
        task: RecognitionTask,
        payload: AutomationDraftPayload,
        namespace: String,
        parsed: WeChatParsedDraft,
        newPlatformIds: Set<String>,
        newFallbackIds: Set<String>,
    ): Boolean = RecognitionIdentityHelpers.canMatchRefundRoles(
        task, payload, namespace, parsed, newPlatformIds, newFallbackIds,
    )

    // A null result leaves the caller's time/amount or synthetic-key check in charge.
    private fun compareNonRefundIdentityRoles(
        task: RecognitionTask,
        payload: AutomationDraftPayload,
        namespace: String,
        newTradeId: String?,
        newPlatformIds: Set<String>,
        newMerchantIds: Set<String>,
    ): Boolean? = RecognitionIdentityHelpers.compareNonRefundIdentityRoles(
        task, payload, namespace, newTradeId, newPlatformIds, newMerchantIds,
    )

    private data class IngestContext(
        val snapshot: WeChatCaptureSnapshot,
        val platform: AutomationPlatform,
        val namespace: String,
        val parsed: WeChatParsedDraft,
        val normalizedEvidence: String,
        val now: Long,
        val activeAccounts: List<Account>,
        val matchedAccount: Account?,
        val isRefundParsed: Boolean,
        val rawPrimary: String?,
        val nonRefundPrimaryIsPlatform: Boolean,
        val nonRefundPrimaryIsMerchantOnly: Boolean,
        val tradeIdentityKind: String,
        val primaryTradeId: String?,
        val secondaryTradeIds: List<String>,
        val fallbackAliasTradeIds: List<String>,
        val nonRefundMerchantOrderNos: List<String>,
        val lookupAliasTradeIds: List<String>,
        val allTradeIds: List<String>,
        val allMatchableTradeIds: List<String>,
        val refundPlatformIds: Set<String>,
        val refundFallbackIds: Set<String>,
        val expensePlatformIds: Set<String>,
        val expenseMerchantIds: Set<String>,
        val currentScopedPlatformIds: List<ScopedTradeId>,
        val currentScopedMerchantNos: List<ScopedTradeId>,
        val exactTimeAmountKey: String?,
    )

    private sealed interface SavedOrDraftMergeOutcome {
        data class Merged(val result: IngestResult.MergedDuplicate) : SavedOrDraftMergeOutcome
        data class Conflict(val advisory: String) : SavedOrDraftMergeOutcome
    }

    private sealed interface ImportLookupOutcome {
        data class Ignored(val result: IngestResult.Ignored) : ImportLookupOutcome
        data class Continue(val aliasMatchTieDetected: Boolean, val advisory: String?) : ImportLookupOutcome
    }

    private sealed interface ExactTimeMatchOutcome {
        data class Merged(val result: IngestResult.MergedDuplicate) : ExactTimeMatchOutcome
        data class Continue(
            val collided: Boolean,
            val tieDetected: Boolean,
            val tieAdvisory: String?,
            val conflictAdvisory: String?,
        ) : ExactTimeMatchOutcome
    }

    private sealed interface HistoryBackfillOutcome {
        data class Merged(val result: IngestResult.MergedDuplicate) : HistoryBackfillOutcome
        data class Continue(
            val conflictAdvisory: String?,
            val backfillAdvisory: String?,
            val reason: HistoryBackfillReason? = null,
        ) : HistoryBackfillOutcome
    }

    private enum class SavedMatchSource {
        OFFICIAL_TRADE_ID,
        HISTORY_BACKFILL,
        EXACT_TIME_AMOUNT,
        ALIAS_OR_OTHER,
    }

    private enum class SavedEnrichOutcome {
        SAVED,
        CONFLICT,
    }

    private suspend fun mergeMatchedTaskInTransaction(
        ctx: IngestContext,
        targetTask: RecognitionTask,
        matchSource: SavedMatchSource,
        preferMoreSpecificMerchant: Boolean = false,
        exactTimeAmountKeyForSupplemental: String?,
        useSavedHistoryEnrichment: Boolean = true,
    ): SavedOrDraftMergeOutcome {
        val existingNs = AutomationPlatform.fromPackage(targetTask.sourcePackage)?.id
        if (useSavedHistoryEnrichment &&
            targetTask.state == STATE_SAVED &&
            !ctx.isRefundParsed &&
            ctx.parsed.pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL
        ) {
            val enrichOutcome = enrichSavedTaskFromHistory(
                targetTask = targetTask,
                existingNamespace = existingNs,
                incomingNamespace = ctx.namespace,
                parsed = ctx.parsed,
                matchSource = matchSource,
                primaryTradeId = ctx.primaryTradeId,
                rawPrimary = ctx.rawPrimary,
                nonRefundPrimaryIsPlatform = ctx.nonRefundPrimaryIsPlatform,
                allTradeIds = ctx.allTradeIds,
                nonRefundMerchantOrderNos = ctx.nonRefundMerchantOrderNos,
                currentScopedPlatformIds = ctx.currentScopedPlatformIds,
                currentScopedMerchantNos = ctx.currentScopedMerchantNos,
                exactTimeAmountKey = exactTimeAmountKeyForSupplemental,
                now = ctx.now,
            )
            return if (enrichOutcome == SavedEnrichOutcome.CONFLICT) {
                SavedOrDraftMergeOutcome.Conflict("检测到同单号冲突，已保留草稿请人工核对")
            } else {
                SavedOrDraftMergeOutcome.Merged(
                    IngestResult.MergedDuplicate(targetTask.id, targetTask.state, null),
                )
            }
        }
        val updatedAlert = if (targetTask.state == STATE_NEEDS_REVIEW) {
            mergeObservationIntoTask(
                existing = targetTask,
                parsed = ctx.parsed,
                normalizedEvidence = ctx.normalizedEvidence,
                now = ctx.now,
                matchedAccountId = ctx.matchedAccount?.id,
                activeAccounts = ctx.activeAccounts,
                preferMoreSpecificMerchant = preferMoreSpecificMerchant,
                existingNamespace = existingNs,
                incomingNamespace = ctx.namespace,
            )
        } else {
            null
        }
        ensureSupplementalIdentities(
            namespace = ctx.namespace,
            taskId = targetTask.id,
            transactionId = targetTask.savedTransactionId,
            tradeIdentityKind = ctx.tradeIdentityKind,
            tradeIds = ctx.allTradeIds,
            fallbackAliasTradeIds = ctx.fallbackAliasTradeIds,
            merchantOrderNos = ctx.nonRefundMerchantOrderNos,
            scopedPlatformIds = ctx.currentScopedPlatformIds,
            scopedMerchantIds = ctx.currentScopedMerchantNos,
            syntheticDedupKey = ctx.parsed.syntheticDedupKey,
            exactTimeAmountKey = exactTimeAmountKeyForSupplemental,
            promotedPrimaryRefundTradeId = ctx.primaryTradeId.takeIf { ctx.isRefundParsed },
            promotedPlatformTradeId = ctx.rawPrimary.takeIf { ctx.nonRefundPrimaryIsPlatform },
            observedOccurredAtUpdate = if (!ctx.isRefundParsed && ctx.parsed.timeEvidenced) ctx.parsed.occurredAtEpochMs else null,
            observedTimeHasSecondsUpdate = if (!ctx.isRefundParsed && ctx.parsed.timeEvidenced) ctx.parsed.timeHasSeconds else null,
        )
        return SavedOrDraftMergeOutcome.Merged(
            IngestResult.MergedDuplicate(targetTask.id, targetTask.state, updatedAlert),
        )
    }

    private suspend fun tryMatchImportedTransactionsInTransaction(
        ctx: IngestContext,
        existingAliasMatchTieDetected: Boolean,
        existingAliasImportedAdvisory: String?,
    ): ImportLookupOutcome {
        val namespace = ctx.namespace
        val parsed = ctx.parsed
        val snapshot = ctx.snapshot
        val isRefundParsed = ctx.isRefundParsed
        val rawPrimary = ctx.rawPrimary
        val nonRefundPrimaryIsPlatform = ctx.nonRefundPrimaryIsPlatform
        val nonRefundPrimaryIsMerchantOnly = ctx.nonRefundPrimaryIsMerchantOnly
        val primaryTradeId = ctx.primaryTradeId
        val secondaryTradeIds = ctx.secondaryTradeIds
        val fallbackAliasTradeIds = ctx.fallbackAliasTradeIds
        val lookupAliasTradeIds = ctx.lookupAliasTradeIds

        var aliasMatchTieDetected = existingAliasMatchTieDetected
        var aliasImportedTimeMissingAdvisory = existingAliasImportedAdvisory

        if (primaryTradeId != null) {
            if (isRefundParsed) {
                val primaryImportOpKey = ImportOperationKeys.forPlatformTrade(
                    namespace = namespace,
                    isRefund = true,
                    tradeId = primaryTradeId,
                )
                if (primaryImportOpKey != null) {
                    val importedMatches = database.ledger()
                        .byOperationOrPrefix(primaryImportOpKey, "$primaryImportOpKey:p:")
                        .map { it.checked() }
                    if (importedMatches.isNotEmpty()) {
                        val hasLive = importedMatches.any { !it.isDeleted }
                        val reason = if (hasLive) "already_imported_trade_id" else "already_imported_trade_id_in_trash"
                        return ImportLookupOutcome.Ignored(IngestResult.Ignored(reason))
                    }
                }
            } else if (nonRefundPrimaryIsPlatform) {
                val primaryImportOpKey = ImportOperationKeys.forPlatformTrade(
                    namespace = namespace,
                    isRefund = false,
                    tradeId = primaryTradeId,
                )
                if (primaryImportOpKey != null) {
                    val importedMatches = database.ledger()
                        .byOperationOrPrefix(primaryImportOpKey, "$primaryImportOpKey:m:")
                        .map { it.checked() }
                    if (importedMatches.isNotEmpty()) {
                        val hasLive = importedMatches.any { !it.isDeleted }
                        val reason = if (hasLive) {
                            "already_imported_trade_id"
                        } else {
                            "already_imported_trade_id_in_trash"
                        }
                        return ImportLookupOutcome.Ignored(IngestResult.Ignored(reason))
                    }
                }
            }
        } else if (nonRefundPrimaryIsMerchantOnly) {
            val merchantPrimary = requireNotNull(rawPrimary)
            val nsPrefix = when (namespace.uppercase()) {
                "WECHAT" -> "import:wechat:trade:"
                "ALIPAY" -> "import:alipay:trade:"
                else -> null
            }
            if (nsPrefix != null) {
                val encodedSuffix = ":m:${ImportOperationKeys.encodeOpKeySegment(merchantPrimary)}"
                val importedMatches = database.ledger()
                    .byOperationPrefixAndSuffix(nsPrefix, encodedSuffix)
                    .map { it.checked() }
                    .filter { tx ->
                        ImportOperationKeys.parsePlatformTradeKey(tx.operationKey)?.merchantOrderNo == merchantPrimary &&
                            parsed.amountMinor != null &&
                            tx.type == parsed.transactionType &&
                            tx.settlementMinor == parsed.amountMinor
                    }
                val verifiedTime = if (importedMatches.isNotEmpty()) {
                    WeChatPaymentParser.extractWalletTransactionTime(snapshot.lines, snapshot.capturedAtEpochMs)
                } else {
                    null
                }
                val timedMatches = if (verifiedTime != null) {
                    importedMatches.filter {
                        RecognitionIdentityHelpers.areExactSecondMerchantsCompatible(it.merchant, parsed.merchant) &&
                            abs(it.occurredAt - verifiedTime) <= 60_000L
                    }
                } else {
                    if (importedMatches.isNotEmpty()) {
                        aliasImportedTimeMissingAdvisory = "账本已有同商户单号同金额导入账单，因缺少交易时间，已保留草稿请核对是否重复"
                    }
                    emptyList()
                }
                if (timedMatches.isNotEmpty()) {
                    val hasLive = timedMatches.any { !it.isDeleted }
                    val reason = if (hasLive) {
                        "already_imported_trade_id"
                    } else {
                        "already_imported_trade_id_in_trash"
                    }
                    return ImportLookupOutcome.Ignored(IngestResult.Ignored(reason))
                }
            }
        }

        val primaryOrigin = primaryTradeId?.let(ImportOperationKeys::alipayRefundOriginFromTradeId)
        val importAliasIds = if (isRefundParsed) lookupAliasTradeIds else secondaryTradeIds
        val platformRefundPrefix = if (isRefundParsed) ImportOperationKeys.platformRefundPrefix(namespace) else null
        val isAlipayRefundLookup = isRefundParsed && namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true)
        val allStrictById = LinkedHashMap<Long, BusinessTransaction>()
        val allMismatchedById = LinkedHashMap<Long, BusinessTransaction>()
        for (aliasTradeId in importAliasIds) {
            val isAliasFallback = aliasTradeId in fallbackAliasTradeIds ||
                (aliasTradeId == rawPrimary && parsed.tradeIdIsFallbackMerchantAlias)
            val isFallbackOnly = isAliasFallback && aliasTradeId !in secondaryTradeIds
            val parsedAlipayOriginsForAlias = if (isAlipayRefundLookup) {
                ImportOperationKeys.buildParsedAlipayOriginEvidence(
                    primaryTradeId = primaryTradeId,
                    rawPrimary = rawPrimary,
                    tradeIdIsPrimaryRefundId = parsed.tradeIdIsPrimaryRefundId,
                    tradeIdIsFallbackMerchantAlias = parsed.tradeIdIsFallbackMerchantAlias,
                    parsedSecondaryTradeIds = parsed.secondaryTradeIds,
                    excludedAlias = if (isFallbackOnly) aliasTradeId else null,
                )
            } else {
                AlipayOriginEvidence()
            }
            if (aliasTradeId in secondaryTradeIds) {
                val importOpKey = ImportOperationKeys.forPlatformTrade(
                    namespace = namespace,
                    isRefund = isRefundParsed,
                    tradeId = aliasTradeId,
                )
                if (importOpKey != null) {
                    if (isAlipayRefundLookup) {
                        val allRawCandidates = database.ledger()
                            .byOperationOrPrefixes(importOpKey, "$importOpKey:p:", "${importOpKey}_")
                            .map { it.checked() }
                        for (tx in allRawCandidates) {
                            val pk = ImportOperationKeys.parsePlatformRefundKey(tx.operationKey) ?: continue
                            val pkTrade = pk.tradeId ?: continue
                            val pkOrigin = ImportOperationKeys.alipayRefundOriginFromTradeId(pkTrade)
                            val pkEvidence = AlipayOriginEvidence(rawTradeIds = setOf(pkTrade))
                            if (pkTrade == aliasTradeId) {
                                if (isFallbackOnly && ImportOperationKeys.alipayOriginsConflict(parsedAlipayOriginsForAlias, pkEvidence)) {
                                    continue
                                }
                                allStrictById[tx.id] = tx
                            } else if (!isFallbackOnly && pkOrigin == aliasTradeId) {
                                if (primaryTradeId != null && primaryOrigin != null && pkTrade != primaryTradeId) {
                                    continue
                                } else if (ImportOperationKeys.alipayOriginsConflict(parsedAlipayOriginsForAlias, pkEvidence)) {
                                    continue
                                } else if (primaryTradeId == null || pkTrade == primaryTradeId) {
                                    allStrictById[tx.id] = tx
                                } else if (primaryOrigin == null) {
                                    allMismatchedById[tx.id] = tx
                                }
                            }
                        }
                    } else if (isRefundParsed) {
                        for (tx in database.ledger().byOperationOrPrefix(importOpKey, "$importOpKey:p:")) {
                            val checked = tx.checked()
                            allStrictById[checked.id] = checked
                        }
                    } else {
                        for (tx in database.ledger().byOperationOrPrefix(importOpKey, "$importOpKey:m:")) {
                            val checked = tx.checked()
                            allStrictById[checked.id] = checked
                        }
                    }
                }
            }
            if (isRefundParsed && isAliasFallback && platformRefundPrefix != null) {
                val encodedMerchantSuffix = ":m:${ImportOperationKeys.encodeOpKeySegment(aliasTradeId)}"
                val merchantOps = database.ledger()
                    .byOperationPrefixAndSuffix(platformRefundPrefix, encodedMerchantSuffix)
                    .map { it.checked() }
                for (tx in merchantOps) {
                    val pk = ImportOperationKeys.parsePlatformRefundKey(tx.operationKey) ?: continue
                    if (pk.merchantOrderNo != aliasTradeId) continue
                    val pkTrade = pk.tradeId
                    if (isAlipayRefundLookup && pkTrade != null) {
                        val pkOrigin = ImportOperationKeys.alipayRefundOriginFromTradeId(pkTrade)
                        val pkEvidence = AlipayOriginEvidence(rawTradeIds = setOf(pkTrade))
                        if (primaryTradeId != null && primaryOrigin != null && pkOrigin != null && pkTrade != primaryTradeId) {
                            continue
                        } else if (ImportOperationKeys.alipayOriginsConflict(parsedAlipayOriginsForAlias, pkEvidence)) {
                            continue
                        } else if (primaryTradeId != null && primaryOrigin == null && pkOrigin != null && pkTrade != primaryTradeId) {
                            allMismatchedById[tx.id] = tx
                        } else {
                            allStrictById[tx.id] = tx
                        }
                    } else if (!isAlipayRefundLookup && pkTrade != null) {
                        val hasDistinctPlatformId = (primaryTradeId != null &&
                            pkTrade != primaryTradeId &&
                            pkTrade !in secondaryTradeIds &&
                            pkTrade != pk.merchantOrderNo) ||
                            (primaryTradeId == null &&
                                secondaryTradeIds.isNotEmpty() &&
                                pkTrade !in secondaryTradeIds &&
                                pkTrade != pk.merchantOrderNo)
                        if (hasDistinctPlatformId) {
                            allMismatchedById[tx.id] = tx
                        } else {
                            allStrictById[tx.id] = tx
                        }
                    } else {
                        allStrictById[tx.id] = tx
                    }
                }
            }
        }
        allStrictById.keys.forEach { allMismatchedById.remove(it) }
        val strictCandidates = allStrictById.values.toList()
        val formatMismatchCandidates = allMismatchedById.values.toList()
        if (strictCandidates.isNotEmpty() || formatMismatchCandidates.isNotEmpty()) {
            val amountMatched = strictCandidates.filter { tx ->
                val parsedKey = ImportOperationKeys.parsePlatformRefundKey(tx.operationKey)
                val evidenceAmount = parsedKey?.originalAmountMinor ?: tx.settlementMinor
                parsed.amountMinor != null && evidenceAmount == parsed.amountMinor
            }
            val mismatchAmountMatched = formatMismatchCandidates.filter { tx ->
                val parsedKey = ImportOperationKeys.parsePlatformRefundKey(tx.operationKey)
                val evidenceAmount = parsedKey?.originalAmountMinor ?: tx.settlementMinor
                parsed.amountMinor != null && evidenceAmount == parsed.amountMinor
            }
            if (amountMatched.isNotEmpty()) {
                // A refund number was checked as a primary key above. The imported
                // original order may represent more than one same-amount refund.
                if (isRefundParsed) {
                    aliasImportedTimeMissingAdvisory = when {
                        !parsed.timeEvidenced -> "同原单同金额的导入退款缺少退款时间，已保留草稿请核对"
                        amountMatched.size > 1 || mismatchAmountMatched.isNotEmpty() ->
                            "存在多笔同金额的导入退款，无法唯一归属，请核对是否为另一笔退款"
                        else -> "账本存在同原单同金额的导入退款，请核对是否为另一笔退款"
                    }
                } else if (parsed.timeEvidenced) {
                    val timeMatched = amountMatched.filter { tx ->
                        val parsedKey = ImportOperationKeys.parsePlatformRefundKey(tx.operationKey)
                        val evidenceOccurredAt = parsedKey?.originalOccurredAt ?: tx.occurredAt
                        RecognitionIdentityHelpers.areExactSecondMerchantsCompatible(tx.merchant, parsed.merchant) &&
                            abs(evidenceOccurredAt - parsed.occurredAtEpochMs) <= 60_000L
                    }
                    val singleStrictWinner = when {
                        timeMatched.size == 1 -> timeMatched.single()
                        timeMatched.size > 1 -> {
                            val scored = timeMatched.map { tx ->
                                val parsedKey = ImportOperationKeys.parsePlatformRefundKey(tx.operationKey)
                                val evidenceOccurredAt = parsedKey?.originalOccurredAt ?: tx.occurredAt
                                tx to abs(evidenceOccurredAt - parsed.occurredAtEpochMs)
                            }
                            val minDelta = scored.minOf { it.second }
                            val winners = scored.filter { it.second == minDelta }
                            if (winners.size == 1) winners.single().first else null
                        }
                        else -> null
                    }
                    if (singleStrictWinner != null) {
                        val winnerPk = ImportOperationKeys.parsePlatformRefundKey(singleStrictWinner.operationKey)
                        val hasConflictingCrossAliasMismatch = mismatchAmountMatched.any { other ->
                            if (other.id == singleStrictWinner.id) return@any false
                            val otherPk = ImportOperationKeys.parsePlatformRefundKey(other.operationKey)
                            val otherAt = otherPk?.originalOccurredAt ?: other.occurredAt
                            abs(otherAt - parsed.occurredAtEpochMs) <= 60_000L &&
                                winnerPk?.merchantOrderNo != otherPk?.merchantOrderNo
                        }
                        if (hasConflictingCrossAliasMismatch) {
                            aliasMatchTieDetected = true
                            if (aliasImportedTimeMissingAdvisory == null) {
                                aliasImportedTimeMissingAdvisory = if (isRefundParsed) {
                                    "账本存在多笔同原单号同金额且时间接近的导入退款，无法唯一归属，已保留草稿请核对是否重复"
                                } else {
                                    "账本存在多笔同金额且时间接近的导入交易，无法唯一归属，已保留草稿请核对是否重复"
                                }
                            }
                        } else {
                            val reason = if (!singleStrictWinner.isDeleted) {
                                "already_imported_trade_id"
                            } else {
                                "already_imported_trade_id_in_trash"
                            }
                            return ImportLookupOutcome.Ignored(IngestResult.Ignored(reason))
                        }
                    } else if (timeMatched.size > 1) {
                        aliasMatchTieDetected = true
                        if (aliasImportedTimeMissingAdvisory == null) {
                            aliasImportedTimeMissingAdvisory = if (isRefundParsed) {
                                "账本存在多笔同原单号同金额且时间接近的导入退款，无法唯一归属，已保留草稿请核对是否重复"
                            } else {
                                "账本存在多笔同金额且时间接近的导入交易，无法唯一归属，已保留草稿请核对是否重复"
                            }
                        }
                    }
                } else if (aliasImportedTimeMissingAdvisory == null) {
                    aliasImportedTimeMissingAdvisory = "账本已有同原单号同金额导入退款，因本次识别缺少退款时间，已保留草稿请核对是否重复"
                }
            } else if (parsed.amountMinor == null && strictCandidates.isNotEmpty() && aliasImportedTimeMissingAdvisory == null) {
                val hasNearMatch = !parsed.timeEvidenced || strictCandidates.any { tx ->
                    val parsedKey = ImportOperationKeys.parsePlatformRefundKey(tx.operationKey)
                    val evidenceOccurredAt = parsedKey?.originalOccurredAt ?: tx.occurredAt
                    abs(evidenceOccurredAt - parsed.occurredAtEpochMs) <= 60_000L
                }
                if (hasNearMatch) {
                    aliasImportedTimeMissingAdvisory = "账本已有同原单号导入退款，因本次识别缺少金额，已保留草稿请核对是否重复"
                }
            }
            if (mismatchAmountMatched.isNotEmpty() && aliasImportedTimeMissingAdvisory == null) {
                val hasNearMatch = !parsed.timeEvidenced || mismatchAmountMatched.any { tx ->
                    val parsedKey = ImportOperationKeys.parsePlatformRefundKey(tx.operationKey)
                    val evidenceOccurredAt = parsedKey?.originalOccurredAt ?: tx.occurredAt
                    abs(evidenceOccurredAt - parsed.occurredAtEpochMs) <= 60_000L
                }
                if (hasNearMatch) {
                    aliasImportedTimeMissingAdvisory = if (isAlipayRefundLookup) {
                        "账本已有同原单号同金额导入退款，因退款单号格式不同，已保留草稿请核对是否重复"
                    } else {
                        "账本已有同商户单号同金额导入退款，因单号不一致，已保留草稿请核对是否重复"
                    }
                }
            }
        }
        return ImportLookupOutcome.Continue(aliasMatchTieDetected, aliasImportedTimeMissingAdvisory)
    }

    private suspend fun tryMatchExactTimeAmountInTransaction(
        ctx: IngestContext,
        unresolvedRefundPrimaryOwnerId: String?,
    ): ExactTimeMatchOutcome {
        val exactTimeAmountKey = ctx.exactTimeAmountKey ?: return ExactTimeMatchOutcome.Continue(
            collided = false,
            tieDetected = false,
            tieAdvisory = null,
            conflictAdvisory = null,
        )
        val namespace = ctx.namespace
        val platform = ctx.platform
        val parsed = ctx.parsed
        val isRefundParsed = ctx.isRefundParsed
        val pkExactTask = dao.findIdentity(
            namespace,
            IDENTITY_EXACT_TIME_AMOUNT,
            exactTimeAmountKey,
        )?.let { resolveLiveOrCleanDeletedIdentity(it) }
        val exactCandidatesById = LinkedHashMap<String, RecognitionTask>()
        if (pkExactTask != null) {
            exactCandidatesById[pkExactTask.id] = pkExactTask
        }
        if (parsed.amountMinor != null) {
            val exactSec = parsed.occurredAtEpochMs / 1000L
            val secStart = exactSec * 1000L
            val secEnd = secStart + 999L
            for (indexedTask in dao.findLiveTasksByTimeAndAmount(
                namespace = namespace,
                txType = parsed.transactionType,
                amountMinor = parsed.amountMinor,
                fromTimeMs = secStart,
                toTimeMs = secEnd,
            )) {
                exactCandidatesById.putIfAbsent(indexedTask.id, indexedTask)
            }
        }
        val hadAnyRawExactCandidate = exactCandidatesById.isNotEmpty()
        val compatibleExactMatches = exactCandidatesById.values.filter { candidate ->
            if (candidate.id == unresolvedRefundPrimaryOwnerId) return@filter false
            val existingPayload = AutomationDraftPayload.fromJsonOrNull(candidate.parsedJson, candidate.extractedText)
                ?: return@filter false
            if (!RecognitionIdentityHelpers.allowsWeakObservation(existingPayload, parsed, platform)) return@filter false
            if (isRefundParsed) {
                if (existingPayload.legacyRefundTimeUntrusted) return@filter false
                if (namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true)) {
                    val existingEv = ImportOperationKeys.extractPayloadAlipayOriginEvidence(
                        existingPayload, extractedText = candidate.extractedText,
                    )
                    val newEv = ImportOperationKeys.buildParsedAlipayOriginEvidence(
                        primaryTradeId = ctx.primaryTradeId,
                        rawPrimary = ctx.rawPrimary,
                        tradeIdIsPrimaryRefundId = parsed.tradeIdIsPrimaryRefundId,
                        tradeIdIsFallbackMerchantAlias = parsed.tradeIdIsFallbackMerchantAlias,
                        parsedSecondaryTradeIds = parsed.secondaryTradeIds,
                    )
                    if (ImportOperationKeys.alipayOriginsConflict(existingEv, newEv)) return@filter false
                }
                canMatchRefundRoles(
                    candidate, existingPayload, namespace, parsed, ctx.refundPlatformIds, ctx.refundFallbackIds,
                )
            } else {
                if (!existingPayload.hasExactObservedTimeSeconds) return@filter false
                val roleCompat = compareNonRefundIdentityRoles(
                    candidate, existingPayload, namespace, ctx.rawPrimary, ctx.expensePlatformIds, ctx.expenseMerchantIds,
                ) != false
                if (!roleCompat) return@filter false
                RecognitionIdentityHelpers.areExactSecondMerchantsCompatible(
                    existingPayload.observedMerchant ?: existingPayload.merchant, parsed.merchant,
                )
            }
        }
        val collided = hadAnyRawExactCandidate && compatibleExactMatches.isEmpty()
        if (compatibleExactMatches.size > 1 && isRefundParsed) {
            return ExactTimeMatchOutcome.Continue(
                collided = collided,
                tieDetected = true,
                tieAdvisory = "存在多笔同金额同时刻的退款记录，无法唯一归属，已保留草稿请人工核对",
                conflictAdvisory = null,
            )
        } else if (compatibleExactMatches.size == 1 || (!isRefundParsed && compatibleExactMatches.isNotEmpty())) {
            val rawMatch = compatibleExactMatches.first()
            val existingTask = if (isRefundParsed) {
                cleanupLegacyFallbackIdentitiesForTask(rawMatch, namespace)
            } else {
                rawMatch
            }
            return when (
                val mergeOutcome = mergeMatchedTaskInTransaction(
                    ctx = ctx,
                    targetTask = existingTask,
                    matchSource = SavedMatchSource.EXACT_TIME_AMOUNT,
                    exactTimeAmountKeyForSupplemental = null,
                )
            ) {
                is SavedOrDraftMergeOutcome.Merged -> ExactTimeMatchOutcome.Merged(mergeOutcome.result)
                is SavedOrDraftMergeOutcome.Conflict -> ExactTimeMatchOutcome.Continue(
                    collided = collided,
                    tieDetected = false,
                    tieAdvisory = null,
                    conflictAdvisory = mergeOutcome.advisory,
                )
            }
        }
        return ExactTimeMatchOutcome.Continue(
            collided = collided,
            tieDetected = false,
            tieAdvisory = null,
            conflictAdvisory = null,
        )
    }

    private suspend fun tryHistoryDetailBackfillInTransaction(
        ctx: IngestContext,
        unresolvedRefundPrimaryOwnerId: String?,
        exactTimeAmountKeyCollided: Boolean,
    ): HistoryBackfillOutcome {
        val parsed = ctx.parsed
        if (parsed.pageType != WeChatPaymentParser.PAGE_HISTORY_DETAIL ||
            parsed.transactionType != TX_EXPENSE ||
            parsed.amountMinor == null ||
            !parsed.timeEvidenced ||
            !RecognitionIdentityHelpers.isHistoryBackfillTimeLabel(parsed.matchedTimeLabel)
        ) {
            return HistoryBackfillOutcome.Continue(conflictAdvisory = null, backfillAdvisory = null)
        }
        val occurredT = parsed.occurredAtEpochMs
        val isOrderOrCreationLabel = RecognitionIdentityHelpers.isHistoryOrderTimeLabel(parsed.matchedTimeLabel)
        val innerLagMs = if (isOrderOrCreationLabel) HISTORY_ORDER_TIME_BACKFILL_LAG_MS else HISTORY_BACKFILL_LAG_MS
        val outerLagMs = if (isOrderOrCreationLabel) HISTORY_ORDER_TIME_ADVISORY_LAG_MS else HISTORY_ADVISORY_LAG_MS
        val minuteOuterLagMs = if (isOrderOrCreationLabel) HISTORY_ORDER_MINUTE_ADVISORY_LAG_MS else HISTORY_MINUTE_ADVISORY_LAG_MS
        val expectedOriginalAmount = if (parsed.discountMinor > 0L) {
            runCatching { Math.addExact(parsed.amountMinor, parsed.discountMinor) }.getOrNull()
        } else {
            null
        }
        val windowFrom = occurredT - HISTORY_ADVISORY_LEAD_MS
        val advisoryLagMs = if (parsed.timeHasSeconds) outerLagMs else minuteOuterLagMs
        val windowTo = minOf(occurredT + advisoryLagMs, ctx.snapshot.capturedAtEpochMs)
        if (windowFrom > windowTo) {
            return HistoryBackfillOutcome.Continue(conflictAdvisory = null, backfillAdvisory = null)
        }
        // Keep the unfiltered window: even a rejected rival vetoes merchantless backfill.
        val windowCandidates = dao.paymentSuccessTasksInCaptureWindow(
            sourcePackages = ctx.platform.packages.toList(),
            fromCaptureAt = windowFrom,
            toCaptureAt = windowTo,
        )
        if (windowCandidates.isEmpty()) {
            return HistoryBackfillOutcome.Continue(conflictAdvisory = null, backfillAdvisory = null, reason = null)
        }

        suspend fun eligiblePayload(candidate: RecognitionTask): AutomationDraftPayload? {
            if (candidate.id == unresolvedRefundPrimaryOwnerId || candidate.captureAt > ctx.snapshot.capturedAtEpochMs) {
                return null
            }
            val payload = AutomationDraftPayload.fromJsonOrNull(candidate.parsedJson, candidate.extractedText)
                ?: return null
            if (!RecognitionIdentityHelpers.matchesHistoryBackfillAmount(payload, parsed.amountMinor, expectedOriginalAmount)) {
                return null
            }
            if (WeChatAccountMatcher.channelsConflict(
                    hintA = payload.paymentChannelHint,
                    tail4A = null,
                    hintB = parsed.paymentChannelHint,
                    tail4B = parsed.ephemeralCardTail4,
                    platform = ctx.platform,
                )
            ) return null
            val identities = dao.identitiesForTask(candidate.id)
            val aliases = dao.aliasesForTask(candidate.id)
            return payload.takeIf {
                RecognitionIdentityHelpers.isUnboundPaymentSuccessCandidate(candidate, it, identities, aliases)
            }
        }

        if (parsed.timeHasSeconds) {
            val innerMerchantMatched = ArrayList<RecognitionTask>()
            val outerMerchantMatched = ArrayList<RecognitionTask>()
            var corroboratedMeituanTarget: RecognitionTask? = null
            var merchantlessBlocker: HistoryBackfillReason? = null
            val innerMerchantless = ArrayList<RecognitionTask>()
            val outerMerchantless = ArrayList<RecognitionTask>()
            val originalPriceMatches = ArrayList<RecognitionTask>()
            val conflictingMerchantMatches = ArrayList<RecognitionTask>()
            var sameAmountOrOriginalWindowCount = 0
            for (candidate in windowCandidates) {
                val rawPayload = AutomationDraftPayload.fromJsonOrNull(candidate.parsedJson, candidate.extractedText)
                if (rawPayload != null &&
                    RecognitionIdentityHelpers.matchesHistoryBackfillAmount(rawPayload, parsed.amountMinor, expectedOriginalAmount)
                ) {
                    sameAmountOrOriginalWindowCount++
                }
                val candidatePayload = eligiblePayload(candidate) ?: continue
                val merchantMatch = RecognitionIdentityHelpers.classifyHistoryBackfillMerchant(
                    existingObserved = candidatePayload.observedMerchant,
                    incoming = parsed.merchant,
                )
                val isInnerWindow = candidate.captureAt in (occurredT - HISTORY_BACKFILL_LEAD_MS)..(occurredT + innerLagMs)
                val isEqualAmount = candidatePayload.observedAmountMinor == parsed.amountMinor
                when {
                    isEqualAmount && merchantMatch == RecognitionIdentityHelpers.HistoryMerchantMatch.MATCH && isInnerWindow ->
                        innerMerchantMatched.add(candidate)
                    isEqualAmount && merchantMatch == RecognitionIdentityHelpers.HistoryMerchantMatch.MATCH ->
                        outerMerchantMatched.add(candidate)
                    isEqualAmount && merchantMatch == RecognitionIdentityHelpers.HistoryMerchantMatch.UNSPECIFIED && isInnerWindow -> {
                        innerMerchantless.add(candidate)
                        merchantlessBlocker = RecognitionIdentityHelpers.meituanMerchantlessBlocker(
                            sourcePackage = candidate.sourcePackage,
                            historyPackage = ctx.snapshot.packageName,
                            capturedAt = candidate.captureAt,
                            payload = candidatePayload,
                            incoming = parsed,
                            windowSize = windowCandidates.size,
                            exactKeyCollided = exactTimeAmountKeyCollided,
                        )
                        if (merchantlessBlocker == null) {
                            corroboratedMeituanTarget = candidate
                        }
                    }
                    isEqualAmount && merchantMatch == RecognitionIdentityHelpers.HistoryMerchantMatch.UNSPECIFIED ->
                        outerMerchantless.add(candidate)
                    isEqualAmount ->
                        conflictingMerchantMatches.add(candidate)
                    // The only remaining eligible amount is the pre-discount price (advisory only).
                    merchantMatch != RecognitionIdentityHelpers.HistoryMerchantMatch.CONFLICT ->
                        originalPriceMatches.add(candidate)
                }
            }
            val uniqueMerchantlessBackfillTarget = if (
                corroboratedMeituanTarget == null &&
                innerMerchantless.size == 1 &&
                sameAmountOrOriginalWindowCount == 1 &&
                !exactTimeAmountKeyCollided &&
                innerMerchantMatched.isEmpty() &&
                outerMerchantMatched.isEmpty() &&
                outerMerchantless.isEmpty() &&
                originalPriceMatches.isEmpty() &&
                conflictingMerchantMatches.isEmpty() &&
                RecognitionIdentityHelpers.normalizeHistoryMatchMerchant(parsed.merchant) != null
            ) {
                val singleCandidate = innerMerchantless.single()
                val singlePayload = AutomationDraftPayload.fromJsonOrNull(singleCandidate.parsedJson, singleCandidate.extractedText)
                singleCandidate.takeIf {
                    singlePayload != null &&
                        DraftFieldKeys.MERCHANT !in singlePayload.editedFields &&
                        WeChatAccountMatcher.sameKnownChannelOrBank(
                            hintA = singlePayload.paymentChannelHint,
                            hintB = parsed.paymentChannelHint,
                            tail4B = parsed.ephemeralCardTail4,
                            platform = ctx.platform,
                        )
                }
            } else {
                null
            }
            val uniqueMatchedTarget = if (
                innerMerchantMatched.size == 1 &&
                outerMerchantMatched.isEmpty() &&
                innerMerchantless.isEmpty() &&
                outerMerchantless.isEmpty() &&
                originalPriceMatches.isEmpty() &&
                conflictingMerchantMatches.isEmpty()
            ) {
                innerMerchantMatched.single()
            } else {
                corroboratedMeituanTarget ?: uniqueMerchantlessBackfillTarget
            }
            if (uniqueMatchedTarget != null) {
                return when (
                    val mergeOutcome = mergeMatchedTaskInTransaction(
                        ctx = ctx,
                        targetTask = uniqueMatchedTarget,
                        matchSource = SavedMatchSource.HISTORY_BACKFILL,
                        preferMoreSpecificMerchant = true,
                        exactTimeAmountKeyForSupplemental = ctx.exactTimeAmountKey.takeUnless { exactTimeAmountKeyCollided },
                    )
                ) {
                    is SavedOrDraftMergeOutcome.Merged -> HistoryBackfillOutcome.Merged(mergeOutcome.result)
                    is SavedOrDraftMergeOutcome.Conflict -> HistoryBackfillOutcome.Continue(
                        conflictAdvisory = mergeOutcome.advisory,
                        backfillAdvisory = null,
                    )
                }
            }
            val totalSameMerchantEqual = innerMerchantMatched.size + outerMerchantMatched.size
            val totalCompatibleEqual = totalSameMerchantEqual + innerMerchantless.size + outerMerchantless.size
            val advisory = when {
                totalSameMerchantEqual >= 2 || (innerMerchantMatched.isNotEmpty() && originalPriceMatches.isNotEmpty()) ->
                    "支付时间附近存在多笔同商户同金额支付记录，无法唯一归属，已保留草稿请核对是否重复"
                totalCompatibleEqual >= 2 || (innerMerchantless.isNotEmpty() && originalPriceMatches.isNotEmpty()) ->
                    "支付时间附近存在多笔同金额支付记录，无法唯一归属，已保留草稿请核对是否重复"
                originalPriceMatches.isNotEmpty() ->
                    "支付时间附近检测到同商户未扣减优惠的原价支付记录，已保留草稿请核对是否重复"
                innerMerchantMatched.isNotEmpty() || outerMerchantMatched.isNotEmpty() ->
                    "支付时间附近存在同商户同金额支付记录，已保留草稿请核对是否重复"
                innerMerchantless.isNotEmpty() || outerMerchantless.isNotEmpty() ->
                    "支付时间附近存在同金额支付记录，已保留草稿请核对是否重复"
                conflictingMerchantMatches.isNotEmpty() ->
                    "支付时间附近存在同金额支付记录，因商户名称不完全一致，已保留草稿请核对是否重复"
                else -> null
            }
            val reason = when {
                totalCompatibleEqual >= 2 || (totalCompatibleEqual > 0 && originalPriceMatches.isNotEmpty()) ->
                    HistoryBackfillReason.MULTIPLE_RESULTS
                originalPriceMatches.isNotEmpty() -> HistoryBackfillReason.ORIGINAL_PRICE
                outerMerchantMatched.isNotEmpty() || outerMerchantless.isNotEmpty() -> HistoryBackfillReason.OUTSIDE_WINDOW
                conflictingMerchantMatches.isNotEmpty() -> HistoryBackfillReason.MERCHANT_DIFFERENT
                merchantlessBlocker != null -> merchantlessBlocker
                isOrderOrCreationLabel -> HistoryBackfillReason.ORDER_TIME
                else -> HistoryBackfillReason.NO_ELIGIBLE_RESULT
            }
            return HistoryBackfillOutcome.Continue(conflictAdvisory = null, backfillAdvisory = advisory, reason = reason)
        } else {
            val hasMinuteCandidate = windowCandidates.any { eligiblePayload(it) != null }
            return HistoryBackfillOutcome.Continue(
                conflictAdvisory = null,
                reason = if (!hasMinuteCandidate) {
                    null
                } else if (isOrderOrCreationLabel) {
                    HistoryBackfillReason.ORDER_TIME
                } else {
                    HistoryBackfillReason.MINUTE_ONLY
                },
                backfillAdvisory = if (hasMinuteCandidate) {
                    "支付分钟内存在同金额支付记录，因时间仅精确到分钟，已保留草稿请核对是否重复"
                } else {
                    null
                },
            )
        }
    }

    private suspend fun hasConflictingActiveTradeOwner(
        namespace: String,
        tradeId: String,
        targetTaskId: String,
    ): Boolean {
        var existing = dao.findIdentity(namespace, IDENTITY_TRADE_ID, tradeId)
        if (existing == null) return false
        val owner = dao.taskById(existing.taskId)
        if (owner == null || isInactiveState(owner.state)) {
            dao.deleteIdentitiesForTask(existing.taskId)
            return false
        }
        if (owner.id == targetTaskId) return false
        val state = TradeIdentityState(
            namespace = namespace,
            identityKind = IDENTITY_TRADE_ID,
            identityValue = tradeId,
            taskState = owner.state,
            transactionId = owner.savedTransactionId,
            transactionDeleted = null,
            taskParsedJson = owner.parsedJson,
            taskExtractedText = owner.extractedText,
            taskSourcePackage = owner.sourcePackage,
        )
        if (classifyNonRefundTradeIdentity(state) == NonRefundIdentityMatch.MERCHANT_ONLY_IGNORE) {
            dao.deleteIdentityForTask(owner.id, namespace, IDENTITY_TRADE_ID, tradeId)
            dao.insertAliasIndex(
                RecognitionAliasIndex(
                    namespace = namespace.uppercase(),
                    aliasKind = IDENTITY_MERCHANT_ORDER_NO,
                    aliasValue = tradeId,
                    taskId = owner.id,
                ),
            )
            existing = dao.findIdentity(namespace, IDENTITY_TRADE_ID, tradeId) ?: return false
            val refreshedOwner = dao.taskById(existing.taskId)
            if (refreshedOwner == null || isInactiveState(refreshedOwner.state)) {
                clearTaskIndexes(existing.taskId)
                return false
            }
            return refreshedOwner.id != targetTaskId
        }
        return true
    }

    private suspend fun enrichSavedTaskFromHistory(
        targetTask: RecognitionTask,
        existingNamespace: String?,
        incomingNamespace: String,
        parsed: WeChatParsedDraft,
        matchSource: SavedMatchSource,
        primaryTradeId: String?,
        rawPrimary: String?,
        nonRefundPrimaryIsPlatform: Boolean,
        allTradeIds: List<String>,
        nonRefundMerchantOrderNos: List<String>,
        currentScopedPlatformIds: List<ScopedTradeId>,
        currentScopedMerchantNos: List<ScopedTradeId>,
        exactTimeAmountKey: String?,
        now: Long,
    ): SavedEnrichOutcome {
        val strongChecks = LinkedHashSet<Pair<String, String>>()
        allTradeIds.forEach { strongChecks += incomingNamespace to it }
        currentScopedPlatformIds.forEach { strongChecks += it.namespace.uppercase() to it.value }
        for ((ns, tradeId) in strongChecks) {
            if (hasConflictingActiveTradeOwner(ns, tradeId, targetTask.id)) {
                return SavedEnrichOutcome.CONFLICT
            }
        }

        val latestTask = dao.taskById(targetTask.id) ?: return SavedEnrichOutcome.SAVED
        if (latestTask.state != STATE_SAVED || latestTask.savedTransactionId == null) {
            return SavedEnrichOutcome.SAVED
        }
        val savedTxId = latestTask.savedTransactionId
        val currentPayload = AutomationDraftPayload.fromJsonOrNull(latestTask.parsedJson, latestTask.extractedText)
        val samePlatform = existingNamespace.equals(incomingNamespace, ignoreCase = true)
        val ledgerDao = database.ledger()
        val savedTx = ledgerDao.liveTransaction(savedTxId)?.checked()

        val confidenceOk = when (matchSource) {
            SavedMatchSource.OFFICIAL_TRADE_ID -> nonRefundPrimaryIsPlatform && primaryTradeId != null
            SavedMatchSource.HISTORY_BACKFILL -> true
            SavedMatchSource.EXACT_TIME_AMOUNT -> {
                val incMerch = RecognitionIdentityHelpers.normalizeHistoryMatchMerchant(parsed.merchant)
                val exMerch = RecognitionIdentityHelpers.normalizeHistoryMatchMerchant(
                    savedTx?.merchant ?: currentPayload?.observedMerchant ?: currentPayload?.merchant,
                )
                incMerch != null && exMerch != null && incMerch == exMerch
            }
            SavedMatchSource.ALIAS_OR_OTHER -> false
        }

        // C4: Already-posted (SAVED) bills are NEVER silently rewritten in the background;
        // only reliable trade IDs and observation indexes are silently bound so future opens skip cleanly.

        val recordedIdentities = ArrayList<LinkedRecognitionIdentity>(
            3 + allTradeIds.size + nonRefundMerchantOrderNos.size,
        )
        suspend fun insertSavedIdentityIfFree(kind: String, value: String?) {
            val cleanVal = value?.trim()?.takeIf { it.isNotEmpty() } ?: return
            if (kind == IDENTITY_MERCHANT_ORDER_NO || kind == IDENTITY_REFUND_FALLBACK_ALIAS) {
                dao.insertAliasIndex(
                    RecognitionAliasIndex(
                        namespace = incomingNamespace.uppercase(),
                        aliasKind = kind,
                        aliasValue = cleanVal,
                        taskId = latestTask.id,
                    ),
                )
                recordedIdentities += LinkedRecognitionIdentity(incomingNamespace, kind, cleanVal)
                return
            }
            if (kind != IDENTITY_TRADE_ID && kind != IDENTITY_REFUND_TRADE_ID) {
                recordedIdentities += LinkedRecognitionIdentity(incomingNamespace, kind, cleanVal)
                return
            }
            val existing = dao.findIdentity(incomingNamespace, kind, cleanVal)
            if (existing != null) {
                val owner = dao.taskById(existing.taskId)
                if (owner == null || isInactiveState(owner.state)) {
                    clearTaskIndexes(existing.taskId)
                } else {
                    if (owner.id == latestTask.id) {
                        recordedIdentities += LinkedRecognitionIdentity(incomingNamespace, kind, cleanVal)
                    }
                    return
                }
            }
            dao.insertIdentity(
                RecognitionIdentity(
                    namespace = incomingNamespace,
                    identityKind = kind,
                    identityValue = cleanVal,
                    taskId = latestTask.id,
                    transactionId = savedTxId,
                ),
            )
            recordedIdentities += LinkedRecognitionIdentity(incomingNamespace, kind, cleanVal)
        }
        allTradeIds.forEach { insertSavedIdentityIfFree(IDENTITY_TRADE_ID, it) }
        nonRefundMerchantOrderNos.forEach { insertSavedIdentityIfFree(IDENTITY_MERCHANT_ORDER_NO, it) }
        insertSavedIdentityIfFree(IDENTITY_SYNTHETIC_DETAIL, parsed.syntheticDedupKey)
        insertSavedIdentityIfFree(IDENTITY_EXACT_TIME_AMOUNT, exactTimeAmountKey)

        if (currentPayload != null) {
            val payloadWithHostIds = if (currentScopedPlatformIds.isNotEmpty() || currentScopedMerchantNos.isNotEmpty()) {
                ledger.liftTaskTradeIds(latestTask, currentPayload)
            } else {
                currentPayload
            }
            val payloadWithScoped = payloadWithHostIds
                .withLinkedIdentities(recordedIdentities)
                .withScopedTradeIds(currentScopedPlatformIds, currentScopedMerchantNos)
            ledger.indexScopedNonRefundIdentities(latestTask.id, payloadWithScoped, savedTxId)

            val cleanPromotedPlatform = rawPrimary.takeIf { nonRefundPrimaryIsPlatform }?.trim()?.takeIf { it.isNotEmpty() }
            val observedType = payloadWithScoped.observedTransactionType?.ifBlank { null }
                ?: payloadWithScoped.transactionType
            val payloadAfterPromoted = if (cleanPromotedPlatform != null &&
                AutomationPlatform.fromPackage(latestTask.sourcePackage)?.id.equals(incomingNamespace, ignoreCase = true) &&
                !AutomationDraftPayload.isReceiptType(observedType) &&
                (payloadWithScoped.tradeId.isNullOrBlank() ||
                    ImportOperationKeys.isNonRefundTradeIdMerchantOnly(
                        payload = payloadWithScoped,
                        namespace = incomingNamespace,
                        tradeId = payloadWithScoped.tradeId,
                        taskSourcePackage = latestTask.sourcePackage,
                        extractedText = latestTask.extractedText,
                    ))
            ) {
                payloadWithScoped.copy(tradeId = cleanPromotedPlatform)
            } else {
                payloadWithScoped
            }

            val mergedPlatformIds = if (samePlatform) {
                (payloadAfterPromoted.platformTradeIds + parsed.platformTradeIds)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
            } else {
                payloadAfterPromoted.platformTradeIds
            }
            val mergedMerchantNos = if (samePlatform) {
                (payloadAfterPromoted.merchantOrderNos + parsed.merchantOrderNos)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
            } else {
                payloadAfterPromoted.merchantOrderNos
            }
            val shouldUpdateObservedTime = parsed.timeEvidenced &&
                (payloadAfterPromoted.observedOccurredAt == null ||
                    (payloadAfterPromoted.observedTimeHasSeconds == false && parsed.timeHasSeconds))
            val shouldUpdateObservedMerchant = samePlatform &&
                confidenceOk &&
                RecognitionIdentityHelpers.normalizeHistoryMatchMerchant(payloadAfterPromoted.observedMerchant) == null &&
                RecognitionIdentityHelpers.normalizeHistoryMatchMerchant(parsed.merchant) != null
            val enrichedObservedMerchant = if (shouldUpdateObservedMerchant) {
                parsed.merchant?.trim()?.takeIf { it.isNotEmpty() } ?: payloadAfterPromoted.observedMerchant
            } else {
                payloadAfterPromoted.observedMerchant
            }
            val updatedMetadataPayload = payloadAfterPromoted.copy(
                platformTradeIds = mergedPlatformIds,
                merchantOrderNos = mergedMerchantNos,
                observedMerchant = enrichedObservedMerchant,
                observedOccurredAt = if (shouldUpdateObservedTime) parsed.occurredAtEpochMs else payloadAfterPromoted.observedOccurredAt,
                observedTimeHasSeconds = if (shouldUpdateObservedTime) parsed.timeHasSeconds else payloadAfterPromoted.observedTimeHasSeconds,
                observedTimeLabel = if (shouldUpdateObservedTime) {
                    parsed.matchedTimeLabel?.trim()?.takeIf { it.isNotEmpty() } ?: payloadAfterPromoted.observedTimeLabel
                } else {
                    payloadAfterPromoted.observedTimeLabel ?: parsed.matchedTimeLabel?.trim()?.takeIf { it.isNotEmpty() }
                },
                timeEvidenced = if (shouldUpdateObservedTime) true else payloadAfterPromoted.timeEvidenced,
            )

            val metadataChanged = updatedMetadataPayload != currentPayload
            if (metadataChanged) {
                check(
                    dao.updateTaskParsedJson(
                        id = latestTask.id,
                        expectedVersion = latestTask.version,
                        nextVersion = Math.addExact(latestTask.version, 1L),
                        parsedJson = updatedMetadataPayload.toJson(),
                        updatedAt = now,
                    ) == 1,
                ) { "并发更新识别任务失败" }
            }
            syncCandidateAndAliasIndexes(latestTask, updatedMetadataPayload, incomingNamespace)
        }
        return SavedEnrichOutcome.SAVED
    }

    private suspend fun ensureSupplementalIdentities(
        namespace: String,
        taskId: String,
        transactionId: Long?,
        tradeIdentityKind: String = IDENTITY_TRADE_ID,
        tradeIds: List<String> = emptyList(),
        fallbackAliasTradeIds: List<String> = emptyList(),
        merchantOrderNos: List<String> = emptyList(),
        scopedPlatformIds: List<ScopedTradeId> = emptyList(),
        scopedMerchantIds: List<ScopedTradeId> = emptyList(),
        syntheticDedupKey: String?,
        exactTimeAmountKey: String?,
        promotedPrimaryRefundTradeId: String? = null,
        promotedPlatformTradeId: String? = null,
        observedOccurredAtUpdate: Long? = null,
        observedTimeHasSecondsUpdate: Boolean? = null,
    ) {
        val recordedIdentities = ArrayList<LinkedRecognitionIdentity>(
            3 + tradeIds.size + fallbackAliasTradeIds.size + merchantOrderNos.size,
        )
        suspend fun insertIdentityIfFree(kind: String, value: String?) {
            val cleanVal = value?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val isRefundOriginAlias = kind == IDENTITY_REFUND_TRADE_ID && cleanVal != promotedPrimaryRefundTradeId
            if (kind == IDENTITY_MERCHANT_ORDER_NO || kind == IDENTITY_REFUND_FALLBACK_ALIAS || isRefundOriginAlias) {
                val aliasKind = if (isRefundOriginAlias) ALIAS_REFUND_ORIGIN_TRADE_ID else kind
                dao.insertAliasIndex(
                    RecognitionAliasIndex(
                        namespace = namespace.uppercase(),
                        aliasKind = aliasKind,
                        aliasValue = cleanVal,
                        taskId = taskId,
                    ),
                )
                recordedIdentities += LinkedRecognitionIdentity(namespace, kind, cleanVal)
                return
            }
            if (kind != IDENTITY_TRADE_ID && kind != IDENTITY_REFUND_TRADE_ID) {
                recordedIdentities += LinkedRecognitionIdentity(namespace, kind, cleanVal)
                return
            }
            var existing = dao.findIdentity(namespace, kind, cleanVal)
            if (existing != null && kind == IDENTITY_REFUND_TRADE_ID) {
                val owner = dao.taskById(existing.taskId)
                if (owner != null && !isInactiveState(owner.state) &&
                    isBlockedLegacyFallbackIdentityMatch(owner, namespace, cleanVal)
                ) {
                    cleanupLegacyFallbackIdentitiesForTask(owner, namespace)
                    existing = dao.findIdentity(namespace, kind, cleanVal)
                }
            }
            if (existing != null && kind == IDENTITY_TRADE_ID) {
                val owner = dao.taskById(existing.taskId)
                if (owner != null && !isInactiveState(owner.state)) {
                    val state = TradeIdentityState(
                        namespace = namespace,
                        identityKind = IDENTITY_TRADE_ID,
                        identityValue = cleanVal,
                        taskState = owner.state,
                        transactionId = owner.savedTransactionId,
                        transactionDeleted = null,
                        taskParsedJson = owner.parsedJson,
                        taskExtractedText = owner.extractedText,
                        taskSourcePackage = owner.sourcePackage,
                    )
                    if (classifyNonRefundTradeIdentity(state) == NonRefundIdentityMatch.MERCHANT_ONLY_IGNORE) {
                        dao.deleteIdentityForTask(owner.id, namespace, IDENTITY_TRADE_ID, cleanVal)
                        dao.insertAliasIndex(
                            RecognitionAliasIndex(
                                namespace = namespace.uppercase(),
                                aliasKind = IDENTITY_MERCHANT_ORDER_NO,
                                aliasValue = cleanVal,
                                taskId = owner.id,
                            ),
                        )
                        existing = dao.findIdentity(namespace, kind, cleanVal)
                    }
                }
            }
            if (existing != null) {
                val owner = dao.taskById(existing.taskId)
                if (owner == null || isInactiveState(owner.state)) {
                    clearTaskIndexes(existing.taskId)
                } else {
                    if (owner.id == taskId) {
                        recordedIdentities += LinkedRecognitionIdentity(namespace, kind, cleanVal)
                    }
                    return
                }
            }
            dao.insertIdentity(
                RecognitionIdentity(
                    namespace = namespace,
                    identityKind = kind,
                    identityValue = cleanVal,
                    taskId = taskId,
                    transactionId = transactionId,
                ),
            )
            recordedIdentities += LinkedRecognitionIdentity(namespace, kind, cleanVal)
        }
        tradeIds.forEach { id -> insertIdentityIfFree(tradeIdentityKind, id) }
        fallbackAliasTradeIds.forEach { id -> insertIdentityIfFree(IDENTITY_REFUND_FALLBACK_ALIAS, id) }
        merchantOrderNos.forEach { id -> insertIdentityIfFree(IDENTITY_MERCHANT_ORDER_NO, id) }
        insertIdentityIfFree(IDENTITY_SYNTHETIC_DETAIL, syntheticDedupKey)
        insertIdentityIfFree(IDENTITY_EXACT_TIME_AMOUNT, exactTimeAmountKey)
        if (recordedIdentities.isNotEmpty() ||
            promotedPrimaryRefundTradeId != null ||
            scopedPlatformIds.isNotEmpty() ||
            scopedMerchantIds.isNotEmpty() ||
            promotedPlatformTradeId != null ||
            observedOccurredAtUpdate != null
        ) {
            val latestTask = dao.taskById(taskId)
            val currentPayload = AutomationDraftPayload.fromJsonOrNull(latestTask?.parsedJson, latestTask?.extractedText)
            if (latestTask != null && currentPayload != null &&
                (latestTask.state == STATE_NEEDS_REVIEW || latestTask.state == STATE_SAVED)
            ) {
                val payloadWithHostIds = if (scopedPlatformIds.isNotEmpty() || scopedMerchantIds.isNotEmpty()) {
                    ledger.liftTaskTradeIds(latestTask, currentPayload)
                } else {
                    currentPayload
                }
                val payloadWithScoped = payloadWithHostIds.withLinkedIdentities(recordedIdentities)
                    .withScopedTradeIds(scopedPlatformIds, scopedMerchantIds)
                ledger.indexScopedNonRefundIdentities(latestTask.id, payloadWithScoped, latestTask.savedTransactionId)
                val observedType = payloadWithScoped.observedTransactionType?.ifBlank { null }
                    ?: payloadWithScoped.transactionType
                val cleanPromotedRefund = promotedPrimaryRefundTradeId?.trim()?.takeIf { it.isNotEmpty() }
                val cleanPromotedPlatform = promotedPlatformTradeId?.trim()?.takeIf { it.isNotEmpty() }
                val payloadAfterPromoted = when {
                    cleanPromotedRefund != null &&
                        !payloadWithScoped.tradeIdIsPrimaryRefundId &&
                        AutomationDraftPayload.isReceiptType(observedType) -> {
                        payloadWithScoped.copy(
                            tradeId = cleanPromotedRefund,
                            tradeIdIsPrimaryRefundId = true,
                            legacyRefundTradeIdIndeterminate = false,
                            tradeIdIsFallbackMerchantAlias = false,
                        )
                    }
                    cleanPromotedPlatform != null &&
                        AutomationPlatform.fromPackage(latestTask.sourcePackage)?.id.equals(namespace, ignoreCase = true) &&
                        !AutomationDraftPayload.isReceiptType(observedType) &&
                        (payloadWithScoped.tradeId.isNullOrBlank() ||
                            ImportOperationKeys.isNonRefundTradeIdMerchantOnly(
                                payload = payloadWithScoped,
                                namespace = namespace,
                                tradeId = payloadWithScoped.tradeId,
                                taskSourcePackage = latestTask.sourcePackage,
                                extractedText = latestTask.extractedText,
                            )) -> {
                        payloadWithScoped.copy(tradeId = cleanPromotedPlatform)
                    }
                    else -> payloadWithScoped
                }
                val shouldUpdateObservedTime = observedOccurredAtUpdate != null &&
                    (payloadAfterPromoted.observedOccurredAt == null ||
                        (payloadAfterPromoted.observedTimeHasSeconds == false && observedTimeHasSecondsUpdate == true))
                val updatedPayload = if (shouldUpdateObservedTime) {
                    payloadAfterPromoted.copy(
                        observedOccurredAt = observedOccurredAtUpdate,
                        observedTimeHasSeconds = observedTimeHasSecondsUpdate,
                        timeEvidenced = payloadAfterPromoted.timeEvidenced ||
                            (DraftFieldKeys.OCCURRED_AT !in payloadAfterPromoted.editedFields),
                    )
                } else {
                    payloadAfterPromoted
                }
                if (updatedPayload != currentPayload) {
                    check(
                        dao.updateTaskParsedJson(
                            id = taskId,
                            expectedVersion = latestTask.version,
                            nextVersion = Math.addExact(latestTask.version, 1L),
                            parsedJson = updatedPayload.toJson(),
                            updatedAt = System.currentTimeMillis(),
                        ) == 1,
                    ) { "并发更新识别任务失败" }
                }
                syncCandidateAndAliasIndexes(latestTask, updatedPayload, namespace)
            }
        }
    }

    internal suspend fun claimPaymentLocation(event: PaymentLocationEvent): Boolean =
        updatePaymentLocation(event) { payload ->
            if (payload.paymentLocationAttempted) null else payload.copy(paymentLocationAttempted = true)
        }

    internal suspend fun storePaymentLocation(event: PaymentLocationEvent, place: BillLocation, measuredAt: Long) =
        updatePaymentLocation(event) { payload ->
            if (!payload.paymentLocationAttempted || !isNearBillTime(measuredAt, payload.occurredAt)) null
            else payload.copy(location = place.normalized(), locationMeasuredAt = measuredAt)
        }

    private suspend fun updatePaymentLocation(
        event: PaymentLocationEvent,
        transform: (AutomationDraftPayload) -> AutomationDraftPayload?,
    ): Boolean = database.withTransaction {
        if (!foundation.billLocationEnabled(BillLocationSetting.PAYMENT)) return@withTransaction false
        val task = dao.taskById(event.taskId) ?: return@withTransaction false
        if (task.state != STATE_NEEDS_REVIEW) return@withTransaction false
        val payload = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)
            ?: return@withTransaction false
        if (payload.transactionType != TX_EXPENSE || DraftFieldKeys.LOCATION in payload.editedFields ||
            DraftFieldKeys.OCCURRED_AT in payload.editedFields || !isNearBillTime(event.occurredAt, payload.occurredAt)
        ) return@withTransaction false
        val next = transform(payload) ?: return@withTransaction false
        // An enrichment must not invalidate a save or a quick confirmation already using a draft snapshot.
        dao.updateTaskDraft(task.id, task.version, task.version, next.toJson(), task.extractedText, task.updatedAt) == 1
    }

    suspend fun updateDraftEdits(
        taskId: String,
        expectedVersion: Long,
        updatedPayload: AutomationDraftPayload,
    ): RecognitionTask = database.withTransaction {
        val current = requireNotNull(dao.taskById(taskId)) { "草稿不存在" }
        check(current.state == STATE_NEEDS_REVIEW) { "草稿状态已变化，无法编辑" }
        check(current.version == expectedVersion) { "草稿已更新，请重新打开" }
        val opPrefix = AutomationPlatform.fromPackage(current.sourcePackage)?.defaultOperationKeyPrefix() ?: "auto-wechat-"
        val normalizedOp = updatedPayload.operationKey.ifBlank { "$opPrefix${current.id}" }
        val existingTaskPayload = AutomationDraftPayload.fromJsonOrNull(current.parsedJson, current.extractedText)
        val existingLinked = existingTaskPayload?.linkedIdentities.orEmpty()
        val resolvedObservedAmount = if (existingTaskPayload != null) {
            existingTaskPayload.observedAmountMinor
        } else {
            updatedPayload.observedAmountMinor
        }
        val normalizedEditedFields = if (resolvedObservedAmount == null && updatedPayload.amountMinor != null) {
            updatedPayload.editedFields + DraftFieldKeys.AMOUNT
        } else {
            updatedPayload.editedFields
        }
        val cleanTags = updatedPayload.tagNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val nextPayload = updatedPayload.copy(
            operationKey = normalizedOp,
            location = if (DraftFieldKeys.LOCATION in normalizedEditedFields) updatedPayload.location
                else existingTaskPayload?.locationForBill(updatedPayload.occurredAt),
            locationMeasuredAt = if (DraftFieldKeys.LOCATION in normalizedEditedFields) null
                else existingTaskPayload?.locationMeasuredAt,
            paymentLocationAttempted = existingTaskPayload?.paymentLocationAttempted == true,
            editedFields = normalizedEditedFields,
            accountSuggestedByMemory = if (DraftFieldKeys.ACCOUNT in normalizedEditedFields) false else updatedPayload.accountSuggestedByMemory,
            categorySuggestedByMemory = if (DraftFieldKeys.CATEGORY in normalizedEditedFields) false else updatedPayload.categorySuggestedByMemory,
            noteSuggestedByMemory = when {
                DraftFieldKeys.NOTE in normalizedEditedFields && !updatedPayload.note.isNullOrBlank() -> false
                DraftFieldKeys.NOTE in normalizedEditedFields && updatedPayload.note.isNullOrBlank() ->
                    existingTaskPayload?.noteSuggestedByMemory == true || updatedPayload.noteSuggestedByMemory
                else -> updatedPayload.noteSuggestedByMemory
            },
            tagNames = cleanTags,
            // A stale editor snapshot must not undo a prefill that arrived while the editor was open.
            amountMinor = if (existingTaskPayload?.aiAmountReview != null && DraftFieldKeys.AMOUNT !in normalizedEditedFields)
                existingTaskPayload.amountMinor else updatedPayload.amountMinor,
            amountOptions = existingTaskPayload?.amountOptions.orEmpty(),
            aiAmountReview = existingTaskPayload?.aiAmountReview,
            aiRejectedMerchant = existingTaskPayload?.aiRejectedMerchant,
            merchant = if (existingTaskPayload?.aiRejectedMerchant != null && DraftFieldKeys.MERCHANT !in normalizedEditedFields)
                existingTaskPayload.merchant else updatedPayload.merchant,
            note = if (existingTaskPayload?.aiRejectedMerchant != null && DraftFieldKeys.NOTE !in normalizedEditedFields)
                existingTaskPayload.note else updatedPayload.note,
            noteAutoGenerated = if (existingTaskPayload?.aiRejectedMerchant != null && DraftFieldKeys.NOTE !in normalizedEditedFields)
                existingTaskPayload.noteAutoGenerated else updatedPayload.noteAutoGenerated,
            timeEvidenced = existingTaskPayload?.timeEvidenced ?: updatedPayload.timeEvidenced,
            observedAmountMinor = resolvedObservedAmount,
            observedMerchant = if (existingTaskPayload != null) {
                existingTaskPayload.observedMerchant
            } else {
                updatedPayload.observedMerchant
            },
            observedOccurredAt = if (existingTaskPayload != null) {
                existingTaskPayload.observedOccurredAt
            } else {
                updatedPayload.observedOccurredAt
            },
            meituanRetryObservedAt = existingTaskPayload?.meituanRetryObservedAt,
            observedTimeHasSeconds = if (existingTaskPayload != null) {
                existingTaskPayload.observedTimeHasSeconds
            } else {
                updatedPayload.observedTimeHasSeconds
            },
            observedTransactionType = if (existingTaskPayload != null) {
                existingTaskPayload.observedTransactionType?.ifBlank { null }
            } else {
                updatedPayload.observedTransactionType?.ifBlank { null }
            },
            tradeIdIsPrimaryRefundId = existingTaskPayload?.tradeIdIsPrimaryRefundId ?: updatedPayload.tradeIdIsPrimaryRefundId,
            legacyRefundTradeIdIndeterminate = existingTaskPayload?.legacyRefundTradeIdIndeterminate ?: updatedPayload.legacyRefundTradeIdIndeterminate,
            legacyRefundTimeUntrusted = existingTaskPayload?.legacyRefundTimeUntrusted ?: updatedPayload.legacyRefundTimeUntrusted,
            tradeIdIsFallbackMerchantAlias = existingTaskPayload?.tradeIdIsFallbackMerchantAlias ?: updatedPayload.tradeIdIsFallbackMerchantAlias,
            platformTradeIds = existingTaskPayload?.platformTradeIds ?: updatedPayload.platformTradeIds,
            merchantOrderNos = existingTaskPayload?.merchantOrderNos ?: updatedPayload.merchantOrderNos,
            scopedPlatformTradeIds = existingTaskPayload?.scopedPlatformTradeIds ?: updatedPayload.scopedPlatformTradeIds,
            scopedMerchantOrderNos = existingTaskPayload?.scopedMerchantOrderNos ?: updatedPayload.scopedMerchantOrderNos,
        ).withLinkedIdentities(existingLinked).recalculateSettlement()
        val now = System.currentTimeMillis()
        check(
            dao.updateTaskDraft(
                id = taskId,
                expectedVersion = expectedVersion,
                nextVersion = Math.addExact(expectedVersion, 1L),
                parsedJson = nextPayload.toJson(),
                extractedText = current.extractedText,
                updatedAt = now,
            ) == 1,
        ) { "草稿已更新，请重新打开" }
        val refreshed = requireNotNull(dao.taskById(taskId))
        syncCandidateAndAliasIndexes(refreshed, nextPayload)
        refreshed
    }

    suspend fun dismissDraft(taskId: String, expectedVersion: Long) {
        database.withTransaction {
            dismissDraftInTransaction(taskId, expectedVersion, System.currentTimeMillis())
        }
        WeChatAccessibilityService.notifyDraftDismissed()
    }

    /**
     * Dismisses a pending draft by [taskId] if it is still in [STATE_NEEDS_REVIEW].
     * Serialized with [ingestMutex] so island/notification ignore actions never race with ingest or quick-confirm.
     */
    suspend fun dismissDraftIfPending(taskId: String): Boolean = ingestMutex.withLock {
        val dismissed = database.withTransaction {
            val current = dao.taskById(taskId) ?: return@withTransaction false
            if (current.state != STATE_NEEDS_REVIEW) return@withTransaction false
            dismissDraftInTransaction(current.id, current.version, System.currentTimeMillis())
            true
        }
        if (dismissed) {
            WeChatAccessibilityService.notifyDraftDismissed()
        }
        dismissed
    }

    suspend fun dismissDraftBatch(items: List<Pair<String, Long>>) {
        val distinct = items.distinctBy { it.first }
        require(distinct.isNotEmpty()) { "请先选择草稿" }
        database.withTransaction {
            val now = System.currentTimeMillis()
            distinct.forEach { (taskId, expectedVersion) ->
                dismissDraftInTransaction(taskId, expectedVersion, now)
            }
        }
        WeChatAccessibilityService.notifyDraftDismissed()
    }

    private suspend fun groupCandidates(
        namespace: String, payload: AutomationDraftPayload, capturedAt: Long,
    ): List<RecognitionTask> {
        val amount = payload.observedAmountMinor ?: return emptyList()
        return dao.findLiveTasksByAmountOrOriginal(namespace, TX_EXPENSE, amount).filter { task ->
            val other = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText) ?: return@filter false
            RecognitionIdentityHelpers.groupCollectionPair(other, task.captureAt, payload, capturedAt)
        }
    }

    /**
     * Dedicated suspected-duplicate resolution ("是同一笔", C7 / R10):
     * Binds newly discovered reliable trade/merchant IDs from [taskId] onto the matching live task
     * so future reopens of the same detail page skip silently, then dismisses [taskId].
     */
    suspend fun resolveSuspectedDuplicateAsSame(taskId: String): Boolean = ingestMutex.withLock {
        val resolved = database.withTransaction {
            val current = dao.taskById(taskId) ?: return@withTransaction false
            if (current.state != STATE_NEEDS_REVIEW) return@withTransaction false
            val now = System.currentTimeMillis()
            val payload = AutomationDraftPayload.fromJsonOrNull(current.parsedJson, current.extractedText)
            val currentIdentities = dao.identitiesForTask(current.id)
            val currentAliases = dao.aliasesForTask(current.id)
            val platform = AutomationPlatform.fromPackage(current.sourcePackage)
            val ns = platform?.id ?: NAMESPACE_WECHAT
            val obsType = payload?.observedTransactionType?.ifBlank { null } ?: payload?.transactionType ?: TX_EXPENSE
            val obsAmt = payload?.observedAmountMinor ?: payload?.amountMinor
            val originalAmt = if (payload != null && obsAmt != null && payload.discountMinor > 0L) {
                runCatching { Math.addExact(obsAmt, payload.discountMinor) }.getOrNull()
            } else {
                null
            }
            val candidateAmounts = listOfNotNull(obsAmt, originalAmt).distinct()
            val refTime = payload?.observedOccurredAt ?: payload?.occurredAt ?: current.captureAt

            fun candidateTimeOf(other: RecognitionTask): Long {
                val op = AutomationDraftPayload.fromJsonOrNull(other.parsedJson, other.extractedText)
                return op?.observedOccurredAt ?: other.captureAt
            }

            fun sortCandidates(list: List<RecognitionTask>): List<RecognitionTask> =
                list.sortedWith(
                    compareBy<RecognitionTask> { if (it.state == STATE_SAVED) 0 else 1 }
                        .thenBy { other -> abs(candidateTimeOf(other) - refTime) },
                )

            val group = platform == AutomationPlatform.WECHAT && payload?.sceneTag == "群收款" && obsType == TX_EXPENSE
            val target = if (group) {
                val candidateId = payload.groupCandidateId ?: return@withTransaction false
                groupCandidates(ns, payload, current.captureAt).singleOrNull()?.takeIf { it.id == candidateId }
                    ?: return@withTransaction false
            } else if (payload != null && candidateAmounts.isNotEmpty()) {
                val sameNsRaw = candidateAmounts
                    .flatMap { amt -> dao.findLiveTasksByAmountOrOriginal(ns, obsType, amt) }
                    .distinctBy { it.id }
                    .filter { other ->
                        other.id != current.id &&
                            abs(candidateTimeOf(other) - refTime) <= HISTORY_ORDER_TIME_ADVISORY_LAG_MS
                    }
                val tier1 = sameNsRaw.filter { other ->
                    val op = AutomationDraftPayload.fromJsonOrNull(other.parsedJson, other.extractedText)
                        ?: return@filter false
                    val otherType = op.observedTransactionType?.ifBlank { null } ?: op.transactionType
                    if (otherType != obsType) return@filter false
                    if (platform != null && WeChatAccountMatcher.channelsConflict(
                            op.paymentChannelHint, null, payload.paymentChannelHint, null, platform,
                        )
                    ) return@filter false
                    RecognitionIdentityHelpers.areExactSecondMerchantsCompatible(op.observedMerchant, payload.observedMerchant)
                }
                val crossPlatformRaw = candidateAmounts
                    .flatMap { amt -> dao.findLiveTasksAcrossPlatformsByAmount(obsType, amt) }
                    .distinctBy { it.id }
                    .filter { other ->
                        other.id != current.id &&
                            abs(candidateTimeOf(other) - refTime) <= SAME_AMOUNT_ADVISORY_WINDOW_MS
                    }
                sortCandidates(tier1).firstOrNull()
                    ?: sortCandidates(sameNsRaw).firstOrNull()
                    ?: sortCandidates(crossPlatformRaw).firstOrNull()
            } else {
                null
            }

            if (payload != null && target != null) {
                // CRITICAL: Dismiss current FIRST so all recognition_identity primary keys held by current
                // are released BEFORE binding them onto target!
                dismissDraftInTransaction(current.id, current.version, now)

                val isRefund = AutomationDraftPayload.isReceiptType(obsType)
                val kind = if (isRefund) IDENTITY_REFUND_TRADE_ID else IDENTITY_TRADE_ID
                val primaryId = payload.tradeId?.trim()?.takeIf {
                    it.isNotEmpty() && (if (isRefund) payload.tradeIdIsPrimaryRefundId else !payload.tradeIdIsFallbackMerchantAlias)
                } ?: currentIdentities.firstOrNull { it.identityKind == kind }?.identityValue?.trim()?.takeIf { it.isNotEmpty() }
                val platIds = buildList {
                    if (primaryId != null) add(primaryId)
                    payload.platformTradeIds.map { it.trim() }.filter { it.isNotEmpty() }.forEach(::add)
                    currentIdentities
                        .filter { it.identityKind == IDENTITY_TRADE_ID || it.identityKind == IDENTITY_REFUND_TRADE_ID }
                        .map { it.identityValue.trim() }
                        .filter { it.isNotEmpty() }
                        .forEach(::add)
                }.distinct()
                val merchNos = buildList {
                    payload.merchantOrderNos.map { it.trim() }.filter { it.isNotEmpty() }.forEach(::add)
                    currentAliases
                        .filter { it.aliasKind == IDENTITY_MERCHANT_ORDER_NO || it.aliasKind == IDENTITY_REFUND_FALLBACK_ALIAS }
                        .map { it.aliasValue.trim() }
                        .filter { it.isNotEmpty() }
                        .forEach(::add)
                }.distinct()
                val exactKey = currentIdentities.firstOrNull { it.identityKind == IDENTITY_EXACT_TIME_AMOUNT }?.identityValue
                ensureSupplementalIdentities(
                    namespace = ns,
                    taskId = target.id,
                    transactionId = target.savedTransactionId,
                    tradeIdentityKind = kind,
                    tradeIds = platIds,
                    fallbackAliasTradeIds = if (isRefund) merchNos else emptyList(),
                    merchantOrderNos = if (!isRefund) merchNos else emptyList(),
                    scopedPlatformIds = payload.scopedPlatformTradeIds,
                    scopedMerchantIds = payload.scopedMerchantOrderNos,
                    syntheticDedupKey = payload.syntheticDedupKey,
                    exactTimeAmountKey = exactKey,
                    promotedPrimaryRefundTradeId = primaryId.takeIf { isRefund },
                    promotedPlatformTradeId = primaryId.takeIf { !isRefund },
                )
                // Also transfer observed time/label/merchant onto target's observation index so
                // reopening even an ID-less frame of the same bill matches target silently.
                val latestTarget = dao.taskById(target.id)
                val targetPayload = latestTarget?.let { AutomationDraftPayload.fromJsonOrNull(it.parsedJson, it.extractedText) }
                if (latestTarget != null && targetPayload != null) {
                    val targetNs = AutomationPlatform.fromPackage(latestTarget.sourcePackage)?.id ?: ns
                    val copyTime = targetPayload.observedOccurredAt == null && payload.observedOccurredAt != null
                    val copyMerchant = RecognitionIdentityHelpers.normalizeHistoryMatchMerchant(targetPayload.observedMerchant) == null &&
                        RecognitionIdentityHelpers.normalizeHistoryMatchMerchant(payload.observedMerchant) != null
                    val updatedTargetPayload = if (group && latestTarget.state == STATE_NEEDS_REVIEW) {
                        targetPayload.mergeDuplicateObservation(
                            parsed = WeChatParsedDraft(
                                amountMinor = payload.observedAmountMinor, amountStatus = payload.amountStatus,
                                merchant = payload.observedMerchant, occurredAtEpochMs = payload.observedOccurredAt ?: current.captureAt,
                                timeEvidenced = payload.timeEvidenced, timeHasSeconds = payload.hasExactObservedTimeSeconds,
                                matchedTimeLabel = payload.observedTimeLabel, paymentChannelHint = payload.paymentChannelHint,
                                tradeId = payload.tradeId, platformTradeIds = payload.platformTradeIds,
                                merchantOrderNos = payload.merchantOrderNos, syntheticDedupKey = payload.syntheticDedupKey,
                                sceneTag = payload.sceneTag, note = payload.note, noteAutoGenerated = payload.noteAutoGenerated,
                                rawSummary = "", evidenceLines = emptyList(),
                            ),
                            matchedAccountId = payload.accountId.takeIf { !payload.paymentChannelHint.isNullOrBlank() },
                            existingNamespace = targetNs, incomingNamespace = ns,
                        )
                    } else targetPayload.copy(
                        syntheticDedupKey = if (group) targetPayload.syntheticDedupKey ?: payload.syntheticDedupKey else targetPayload.syntheticDedupKey,
                        observedOccurredAt = if (copyTime) payload.observedOccurredAt else targetPayload.observedOccurredAt,
                        observedTimeHasSeconds = if (copyTime) payload.observedTimeHasSeconds else targetPayload.observedTimeHasSeconds,
                        observedTimeLabel = if (copyTime) payload.observedTimeLabel else (targetPayload.observedTimeLabel ?: payload.observedTimeLabel),
                        timeEvidenced = if (copyTime) true else targetPayload.timeEvidenced,
                        observedMerchant = if (copyMerchant) payload.observedMerchant else targetPayload.observedMerchant,
                    )
                    if (updatedTargetPayload != targetPayload) {
                        dao.updateTaskParsedJson(
                            id = latestTarget.id,
                            expectedVersion = latestTarget.version,
                            nextVersion = Math.addExact(latestTarget.version, 1L),
                            parsedJson = updatedTargetPayload.toJson(),
                            updatedAt = now,
                        )
                    }
                    syncCandidateAndAliasIndexes(latestTarget, updatedTargetPayload, targetNs)
                }
            } else {
                // Step 2: If no recognition_task matched within the time window, check live MANUAL/IMPORT
                // business_transaction rows in the same window so tapping "是同一笔" binds the trade ID onto
                // the manual/imported bill without altering it (preventing repeated re-recognition on reopen).
                val ledgerDao = database.ledger()
                val windowFrom = refTime - HISTORY_ORDER_TIME_ADVISORY_LAG_MS
                val windowTo = refTime + HISTORY_ORDER_TIME_ADVISORY_LAG_MS
                val matchedLedgerTx = if (payload != null && candidateAmounts.isNotEmpty()) {
                    candidateAmounts
                        .flatMap { amt ->
                            ledgerDao.liveTransactionsByTypeAmountInWindow(obsType, amt, windowFrom, windowTo)
                        }
                        .map { it.checked() }
                        .distinctBy { it.id }
                        .sortedBy { abs(it.occurredAt - refTime) }
                        .firstOrNull()
                } else {
                    null
                }
                if (payload != null && matchedLedgerTx != null) {
                    check(
                        dao.markTaskSaved(
                            id = current.id,
                            expectedVersion = current.version,
                            nextVersion = Math.addExact(current.version, 1L),
                            transactionId = matchedLedgerTx.id,
                            baseTransactionVersion = matchedLedgerTx.version,
                            parsedJson = payload.copy(advisoryNotice = null).toJson(),
                            updatedAt = now,
                        ) == 1,
                    ) { "草稿已更新，请重新打开" }
                    dao.bindIdentityTransaction(current.id, matchedLedgerTx.id)
                    syncCandidateAndAliasIndexes(
                        current.copy(state = STATE_SAVED, savedTransactionId = matchedLedgerTx.id),
                        payload.copy(advisoryNotice = null),
                        ns,
                    )
                } else {
                    // Step 3: Defensive fallback when original record was deleted/edited out of window;
                    // dismiss cleanly without ever binding to an unrelated older bill.
                    dismissDraftInTransaction(current.id, current.version, now)
                }
            }
            true
        }
        if (resolved) {
            WeChatAccessibilityService.notifyDraftDismissed()
        }
        resolved
    }

    private suspend fun dismissDraftInTransaction(taskId: String, expectedVersion: Long, now: Long) {
        val current = requireNotNull(dao.taskById(taskId)) { "草稿不存在" }
        check(current.state == STATE_NEEDS_REVIEW) { "草稿已处理，无法忽略" }
        check(current.version == expectedVersion) { "草稿已更新，请重新打开" }
        check(
            dao.markTaskDismissed(
                id = taskId,
                expectedVersion = expectedVersion,
                nextVersion = Math.addExact(expectedVersion, 1L),
                updatedAt = now,
            ) == 1,
        ) { "草稿已更新，请重新打开" }
        clearTaskIndexes(taskId)
    }

    suspend fun confirmDraft(
        taskId: String,
        expectedTaskVersion: Long,
        payload: AutomationDraftPayload,
        opening: OpeningConfirmation? = null,
        openings: Map<Long, OpeningConfirmation> = emptyMap(),
        acceptedOverlap: RecurringOverlap? = null,
    ): Long = database.withTransaction {
        val current = requireNotNull(dao.taskById(taskId)) { "草稿不存在" }
        val opPrefix = AutomationPlatform.fromPackage(current.sourcePackage)?.defaultOperationKeyPrefix() ?: "auto-wechat-"
        val finalOpKey = payload.operationKey.ifBlank { "$opPrefix${current.id}" }
        val txType = payload.transactionType.takeIf { it in AutomationDraftPayload.SUPPORTED_TRANSACTION_TYPES } ?: TX_EXPENSE
        val isTransfer = txType == TX_TRANSFER
        val isReceipt = AutomationDraftPayload.isReceiptType(txType)
        val isIncome = txType == TX_INCOME
        val isExpense = txType == TX_EXPENSE
        val finalItems = if (isExpense) payload.items else emptyList()
        val finalCategoryId = if (isExpense || isIncome) payload.categoryId else null
        val finalExcludeStats = if (isExpense || isIncome) payload.excludeFromStats else false
        val finalExcludeBudget = if (isExpense) payload.excludeFromBudget else false
        val finalDiscountMinor = if (isExpense) payload.discountMinor.coerceAtLeast(0L) else 0L
        val finalMarkReim = if (isExpense) payload.markReimbursement else false
        val finalMarkAa = if (isExpense) payload.markAa else false
        val finalReimExp = if (isExpense && finalMarkReim) payload.reimbursementExpectedMinor else null
        val finalParticipants = payload.aaParticipants.takeIf { finalMarkAa }
        val finalAaExp = if (isExpense && finalMarkAa) payload.aaExpectedMinor else null
        val finalToAccountId = if (isTransfer) payload.toAccountId else null
        val finalParts = if (isReceipt) payload.receiptParts else emptyList()
        val finalReceiptExpenseId = if (isReceipt) payload.receiptExpenseId else null
        val finalReceiptAllocated = if (isReceipt) {
            payload.receiptExpenseId?.let { payload.receiptAllocatedMinor ?: payload.amountMinor }
        } else null
        val finalReceiptEndSettlement = if (isReceipt && finalReceiptExpenseId != null &&
            txType in setOf(TX_REIMBURSEMENT, TX_AA_RECEIPT)
        ) {
            payload.receiptEndSettlement
        } else {
            false
        }
        val normalizedTimePrecision = payload.timePrecision.takeIf { it in VALID_TIME_PRECISIONS } ?: "MINUTE"
        val normalizedNote = payload.note?.trim()?.takeIf { it.isNotEmpty() }
        val finalNote = if (isReceipt && DraftFieldKeys.NOTE !in payload.editedFields) {
            normalizedNote?.takeUnless { payload.noteAutoGenerated && it == payload.merchant?.trim() }
                ?: payload.merchant?.trim()?.takeIf { it.isNotEmpty() }?.let { "${receiptNotePrefix(txType)}-$it" }
        } else {
            normalizedNote
        }
        val existingTaskPayload = AutomationDraftPayload.fromJsonOrNull(current.parsedJson, current.extractedText)
        val autoTagEnabled = foundation.isAutoChannelTagEnabledNow()
        val finalTagNames = when {
            DraftFieldKeys.TAGS in payload.editedFields ->
                payload.tagNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            autoTagEnabled ->
                ChannelTagResolver.collectAutoChannelTagNames(
                    sourcePackage = current.sourcePackage,
                    payload = existingTaskPayload ?: payload,
                )
            else -> emptyList()
        }

        if (current.state == STATE_SAVED && current.savedTransactionId != null) {
            val savedPayload = AutomationDraftPayload.fromJsonOrNull(current.parsedJson, current.extractedText)
            val savedTimePrecision = savedPayload?.timePrecision?.takeIf { it in VALID_TIME_PRECISIONS } ?: "MINUTE"
            val savedMatches = if (savedPayload == null) {
                false
            } else if (isTransfer) {
                savedPayload.operationKey.ifBlank { "$opPrefix${current.id}" } == finalOpKey &&
                    savedPayload.transactionType == txType &&
                    savedPayload.amountMinor == payload.amountMinor &&
                    savedPayload.accountId == payload.accountId &&
                    savedPayload.toAccountId == finalToAccountId &&
                    savedPayload.occurredAt == payload.occurredAt &&
                    savedPayload.utcOffsetMin == payload.utcOffsetMin &&
                    savedTimePrecision == normalizedTimePrecision &&
                    savedPayload.note == finalNote &&
                    savedPayload.tagNames == finalTagNames
            } else if (isReceipt) {
                savedPayload.operationKey.ifBlank { "$opPrefix${current.id}" } == finalOpKey &&
                    savedPayload.transactionType == txType &&
                    savedPayload.amountMinor == payload.amountMinor &&
                    savedPayload.accountId == payload.accountId &&
                    savedPayload.occurredAt == payload.occurredAt &&
                    savedPayload.utcOffsetMin == payload.utcOffsetMin &&
                    savedTimePrecision == normalizedTimePrecision &&
                    savedPayload.note == finalNote &&
                    savedPayload.receiptParts == finalParts &&
                    savedPayload.receiptExpenseId == finalReceiptExpenseId &&
                    savedPayload.receiptAllocatedMinor == finalReceiptAllocated &&
                    savedPayload.receiptEndSettlement == finalReceiptEndSettlement &&
                    savedPayload.tagNames == finalTagNames
            } else {
                savedPayload.operationKey.ifBlank { "$opPrefix${current.id}" } == finalOpKey &&
                    savedPayload.transactionType == txType &&
                    savedPayload.amountMinor == payload.amountMinor &&
                    savedPayload.accountId == payload.accountId &&
                    savedPayload.occurredAt == payload.occurredAt &&
                    savedPayload.utcOffsetMin == payload.utcOffsetMin &&
                    savedTimePrecision == normalizedTimePrecision &&
                    savedPayload.categoryId == finalCategoryId &&
                    savedPayload.merchant == payload.merchant &&
                    savedPayload.note == finalNote &&
                    savedPayload.items == finalItems &&
                    savedPayload.markReimbursement == finalMarkReim &&
                    savedPayload.markAa == finalMarkAa &&
                    savedPayload.reimbursementExpectedMinor == finalReimExp &&
                    savedPayload.aaExpectedMinor == finalAaExp &&
                    savedPayload.aaParticipants == finalParticipants &&
                    savedPayload.excludeFromStats == finalExcludeStats &&
                    savedPayload.excludeFromBudget == finalExcludeBudget &&
                    savedPayload.discountMinor == finalDiscountMinor &&
                    savedPayload.tagNames == finalTagNames
            }
            if (savedMatches) {
                return@withTransaction current.savedTransactionId
            }
            throw IllegalStateException("该草稿已确认入账，请勿重复确认")
        }
        check(current.state == STATE_NEEDS_REVIEW) { "草稿状态已变化，无法确认入账" }
        check(current.version == expectedTaskVersion) { "草稿已更新，请重新打开" }

        val amountMinor = requireNotNull(payload.amountMinor) {
            when {
                isTransfer -> "请先补全转账金额"
                isReceipt -> "请先补全${receiptNotePrefix(txType)}金额"
                isIncome -> "请先补全收入金额"
                else -> "请先补全支出金额"
            }
        }
        require(amountMinor > 0L) { "金额必须大于0" }
        val overlap = foundation.recurring.paymentOverlap(txType, amountMinor, payload.occurredAt, payload.utcOffsetMin)
        if (overlap != null && overlap != acceptedOverlap) throw RecurringOverlapException(overlap)
        val accountId = requireNotNull(payload.accountId) {
            when {
                isTransfer -> "请选择转出账户"
                isReceipt -> "请选择收款账户"
                isIncome -> "请选择收入账户"
                else -> "请选择支出账户"
            }
        }
        if (!isTransfer && !isReceipt) {
            requireNotNull(payload.categoryId) { "请选择分类" }
        }

        val transactionId = when {
            isTransfer -> {
                val toAccountId = requireNotNull(finalToAccountId) { "请选择转入账户" }
                require(accountId != toAccountId) { "转出和转入账户不能相同" }
                val transferOpenings = if (openings.isNotEmpty()) {
                    openings
                } else {
                    opening?.let { mapOf(accountId to it) }.orEmpty()
                }
                val transferDraft = TransferDraft(
                    operationKey = finalOpKey,
                    fromAccountId = accountId,
                    toAccountId = toAccountId,
                    amount = amountMinor,
                    occurredAt = payload.occurredAt,
                    utcOffsetMin = payload.utcOffsetMin,
                    note = finalNote,
                    timePrecision = normalizedTimePrecision,
                    tagNames = finalTagNames,
                )
                ledger.saveTransferInTransaction(
                    draft = transferDraft,
                    openings = transferOpenings,
                    source = SOURCE_AUTOMATION,
                )
            }
            isReceipt -> {
                require(openings.keys.all { it == accountId }) { "期初确认包含无关账户" }
                val receiptDraft = ReceiptDraft(
                    operationKey = finalOpKey,
                    type = txType,
                    accountId = accountId,
                    amount = amountMinor,
                    occurredAt = payload.occurredAt,
                    utcOffsetMin = payload.utcOffsetMin,
                    parts = finalParts,
                    expenseId = finalReceiptExpenseId,
                    allocatedMinor = finalReceiptAllocated,
                    note = finalNote,
                    timePrecision = normalizedTimePrecision,
                    endSettlement = finalReceiptEndSettlement,
                    tagNames = finalTagNames,
                )
                ledger.saveReceiptInTransaction(
                    draft = receiptDraft,
                    opening = opening ?: openings[accountId],
                    source = SOURCE_AUTOMATION,
                )
            }
            else -> {
                require(openings.keys.all { it == accountId }) { "期初确认包含无关账户" }
                val ledgerMerchant = payload.merchant?.takeIf { DraftFieldKeys.MERCHANT in payload.editedFields }
                val ledgerItems = if (isExpense && DraftFieldKeys.ITEMS in payload.editedFields) finalItems else emptyList()
                val expenseDraft = ExpenseDraft(
                    operationKey = finalOpKey,
                    accountId = accountId,
                    amount = amountMinor,
                    occurredAt = payload.occurredAt,
                    utcOffsetMin = payload.utcOffsetMin,
                    categoryId = finalCategoryId,
                    merchant = ledgerMerchant,
                    note = finalNote,
                    items = ledgerItems,
                    timePrecision = normalizedTimePrecision,
                    excludeFromStats = finalExcludeStats,
                    excludeFromBudget = finalExcludeBudget,
                    location = payload.locationForBill(),
                    tagNames = finalTagNames,
                    discountMinor = finalDiscountMinor,
                )
                val settlements = if (isIncome) {
                    SettlementFlags()
                } else {
                    SettlementFlags(
                        reimbursement = finalMarkReim,
                        aa = finalMarkAa,
                        reimbursementExpected = finalReimExp,
                        aaExpected = finalAaExp,
                        aaParticipants = finalParticipants,
                    )
                }

                val newTxId = ledger.saveManualTransactionInTransaction(
                    draft = expenseDraft,
                    type = txType,
                    opening = opening ?: openings[accountId],
                    settlements = settlements,
                    source = SOURCE_AUTOMATION,
                )
                foundation.memoryRules.learnFromAutomationTransactionInTransaction(
                    direction = txType,
                    merchant = payload.merchant,
                    fallbackObservedMerchant = (existingTaskPayload ?: payload).observedMerchantForLearning,
                    categoryId = finalCategoryId,
                    note = finalNote,
                    noteWasEdited = DraftFieldKeys.NOTE in payload.editedFields,
                    noteWasAutoGenerated = payload.noteAutoGenerated,
                    noteWasSuggestedByRule = existingTaskPayload?.noteSuggestedByMemory == true || payload.noteSuggestedByMemory,
                    previousNoteBeforeEdit = existingTaskPayload?.note,
                )
                newTxId
            }
        }
        val savedTx = requireNotNull(database.ledger().liveTransaction(transactionId)?.checked())
        val existingLinked = existingTaskPayload?.linkedIdentities.orEmpty()
        val resolvedObservedAmount = if (existingTaskPayload != null) {
            existingTaskPayload.observedAmountMinor
        } else {
            payload.observedAmountMinor
        }
        val normalizedEditedFields = if (resolvedObservedAmount == null) {
            payload.editedFields + DraftFieldKeys.AMOUNT
        } else {
            payload.editedFields
        }
        val confirmedPayload = payload.copy(
            operationKey = finalOpKey,
            transactionType = txType,
            aiAmountReview = null,
            aiRejectedMerchant = existingTaskPayload?.aiRejectedMerchant,
            amountOptions = emptyList(),
            location = savedTx.billLocation().normalized(),
            paymentLocationAttempted = existingTaskPayload?.paymentLocationAttempted == true,
            amountMinor = amountMinor,
            amountStatus = AmountExtractionStatus.EXACT,
            editedFields = normalizedEditedFields,
            categoryId = finalCategoryId,
            note = finalNote,
            items = finalItems,
            markReimbursement = finalMarkReim,
            markAa = finalMarkAa,
            reimbursementExpectedMinor = finalReimExp,
            aaExpectedMinor = finalAaExp,
            aaParticipants = finalParticipants,
            reimbursementPercent = payload.reimbursementPercent.takeIf { finalMarkReim },
            excludeFromStats = finalExcludeStats,
            excludeFromBudget = finalExcludeBudget,
            receiptParts = finalParts,
            explicitAaEndExpenseIds = emptySet(),
            receiptExpenseId = finalReceiptExpenseId,
            receiptAllocatedMinor = finalReceiptAllocated,
            toAccountId = finalToAccountId,
            receiptEndSettlement = finalReceiptEndSettlement,
            timeEvidenced = existingTaskPayload?.timeEvidenced ?: payload.timeEvidenced,
            observedAmountMinor = resolvedObservedAmount,
            observedMerchant = if (existingTaskPayload != null) {
                existingTaskPayload.observedMerchant
            } else {
                payload.observedMerchant
            },
            observedOccurredAt = if (existingTaskPayload != null) {
                existingTaskPayload.observedOccurredAt
            } else {
                payload.observedOccurredAt
            },
            meituanRetryObservedAt = existingTaskPayload?.meituanRetryObservedAt,
            observedTimeHasSeconds = if (existingTaskPayload != null) {
                existingTaskPayload.observedTimeHasSeconds
            } else {
                payload.observedTimeHasSeconds
            },
            timePrecision = normalizedTimePrecision,
            observedTransactionType = if (existingTaskPayload != null) {
                existingTaskPayload.observedTransactionType?.ifBlank { null }
            } else {
                payload.observedTransactionType?.ifBlank { null }
            },
            tradeIdIsPrimaryRefundId = existingTaskPayload?.tradeIdIsPrimaryRefundId ?: payload.tradeIdIsPrimaryRefundId,
            legacyRefundTradeIdIndeterminate = existingTaskPayload?.legacyRefundTradeIdIndeterminate ?: payload.legacyRefundTradeIdIndeterminate,
            legacyRefundTimeUntrusted = existingTaskPayload?.legacyRefundTimeUntrusted ?: payload.legacyRefundTimeUntrusted,
            tradeIdIsFallbackMerchantAlias = existingTaskPayload?.tradeIdIsFallbackMerchantAlias ?: payload.tradeIdIsFallbackMerchantAlias,
            platformTradeIds = existingTaskPayload?.platformTradeIds ?: payload.platformTradeIds,
            merchantOrderNos = existingTaskPayload?.merchantOrderNos ?: payload.merchantOrderNos,
            scopedPlatformTradeIds = existingTaskPayload?.scopedPlatformTradeIds ?: payload.scopedPlatformTradeIds,
            scopedMerchantOrderNos = existingTaskPayload?.scopedMerchantOrderNos ?: payload.scopedMerchantOrderNos,
            noteAutoGenerated = (payload.noteAutoGenerated || (isReceipt && normalizedNote == null && finalNote != null)) && finalNote != null,
            accountSuggestedByMemory = payload.accountSuggestedByMemory,
            categorySuggestedByMemory = payload.categorySuggestedByMemory,
            noteSuggestedByMemory = payload.noteSuggestedByMemory,
            tagNames = finalTagNames,
        ).withLinkedIdentities(existingLinked).let { ledger.liftTaskTradeIds(current, it) }
        val now = System.currentTimeMillis()
        check(
            dao.markTaskSaved(
                id = taskId,
                expectedVersion = expectedTaskVersion,
                nextVersion = Math.addExact(expectedTaskVersion, 1L),
                transactionId = transactionId,
                baseTransactionVersion = savedTx.version,
                parsedJson = confirmedPayload.toJson(),
                updatedAt = now,
            ) == 1,
        ) { "草稿已更新，请重新确认" }
        ledger.indexScopedNonRefundIdentities(taskId, confirmedPayload, transactionId)
        dao.bindIdentityTransaction(taskId, transactionId)
        dao.taskById(taskId)?.let { syncCandidateAndAliasIndexes(it, confirmedPayload) }
        transactionId
    }

    suspend fun loadOverlayQuickOptions(taskId: String): OverlayQuickOptions? {
        val task = dao.taskById(taskId) ?: return null
        if (task.state != STATE_NEEDS_REVIEW) return null
        val payload = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText) ?: return null
        val foundationDao = database.foundation()
        val activeAccounts = foundationDao.activeAccounts()
        val accountOptions = activeAccounts.map { QuickSelectOption(it.id, it.name) }
        val selectedAccountId = payload.accountId?.takeIf { id -> activeAccounts.any { it.id == id } }

        val txType = payload.transactionType.takeIf { it in AutomationDraftPayload.SUPPORTED_TRANSACTION_TYPES } ?: TX_EXPENSE
        val showCategories = txType == TX_EXPENSE || txType == TX_INCOME
        val showSettlementOptions = txType == TX_EXPENSE
        if (!showCategories) {
            return OverlayQuickOptions(
                taskId = taskId,
                selectedAccountId = selectedAccountId,
                selectedCategoryId = null,
                accounts = accountOptions,
                categories = emptyList(),
                showCategories = false,
                showSettlementOptions = false,
                markReimbursement = false,
                markAa = false,
            )
        }

        val allCategoriesForType = foundationDao.categories().first()
            .filter { it.direction == txType && !it.archived }
        val roots = allCategoriesForType.filter { it.parentId == null }
        val rootNamesById = roots.associate { it.id to it.name }
        val selectableIds = MemoryRuleMatcher.buildSelectableCategoryIds(allCategoriesForType, txType)
        val validCategories = allCategoriesForType.filter { it.id in selectableIds }
        val validById = validCategories.associateBy { it.id }

        val pinnedIds = if (txType == TX_INCOME) {
            foundation.pinnedIncomeCategories.first()
        } else {
            foundation.pinnedExpenseCategories.first()
        }
        val frequentIds = foundationDao.frequentCategoryIds(txType).first()
        val orderedCategories = (
            listOfNotNull(payload.categoryId).asSequence() +
                pinnedIds.asSequence() +
                frequentIds.asSequence() +
                validCategories.asSequence().map { it.id }
            )
            .distinct()
            .mapNotNull(validById::get)
            .map { category ->
                val parentPrefix = category.parentId?.let { parentId ->
                    rootNamesById[parentId]?.let { "$it / " }
                }.orEmpty()
                QuickSelectOption(category.id, parentPrefix + category.name)
            }
            .toList()
        val selectedCategoryId = payload.categoryId?.takeIf { id -> validById.containsKey(id) }
        val categoryPreferredAccountIds = if (foundation.isAutomationMemoryEnabledNow()) {
            foundation.memoryRules.activeCategoryAccountPreferenceMapInTransaction()
        } else {
            emptyMap()
        }

        return OverlayQuickOptions(
            taskId = taskId,
            selectedAccountId = selectedAccountId,
            selectedCategoryId = selectedCategoryId,
            accounts = accountOptions,
            categories = orderedCategories,
            showCategories = true,
            showSettlementOptions = showSettlementOptions,
            markReimbursement = if (showSettlementOptions) payload.markReimbursement else false,
            markAa = if (showSettlementOptions) payload.markAa else false,
            accountSuggestedByMemory = payload.accountSuggestedByMemory,
            categoryPreferredAccountIds = categoryPreferredAccountIds,
        )
    }

    private suspend fun isCategorySelectableForType(categoryId: Long, txType: String): Boolean {
        val foundationDao = database.foundation()
        val category = foundationDao.category(categoryId) ?: return false
        if (category.archived || category.direction != txType) return false
        val parentId = category.parentId ?: return !foundationDao.hasActiveChildCategories(category.id)
        val parent = foundationDao.category(parentId) ?: return false
        return !parent.archived && parent.direction == txType
    }

    suspend fun saveOverlayQuickSelection(
        taskId: String,
        accountId: Long?,
        categoryId: Long?,
        applyAccount: Boolean,
        applyCategory: Boolean,
        markReimbursement: Boolean = false,
        markAa: Boolean = false,
        applyReimbursement: Boolean = false,
        applyAa: Boolean = false,
        markAccountEdited: Boolean = applyAccount,
    ) {
        if (!applyAccount && !applyCategory && !applyReimbursement && !applyAa) return
        database.withTransaction {
            val current = dao.taskById(taskId) ?: return@withTransaction
            if (current.state != STATE_NEEDS_REVIEW) return@withTransaction
            val payload = AutomationDraftPayload.fromJsonOrNull(current.parsedJson, current.extractedText) ?: return@withTransaction
            val foundationDao = database.foundation()
            val txType = payload.transactionType.takeIf { it in AutomationDraftPayload.SUPPORTED_TRANSACTION_TYPES } ?: TX_EXPENSE
            val supportsCategory = txType == TX_EXPENSE || txType == TX_INCOME
            val supportsSettlement = txType == TX_EXPENSE
            val nextAccountId = if (applyAccount) {
                accountId?.takeIf { id -> foundationDao.account(id)?.let { !it.archived } == true }
            } else {
                payload.accountId
            }
            val nextToAccountId = if (txType == TX_TRANSFER && nextAccountId != null && nextAccountId == payload.toAccountId) {
                null
            } else {
                payload.toAccountId
            }
            val nextCategoryId = when {
                !supportsCategory -> null
                applyCategory -> categoryId?.takeIf { id -> isCategorySelectableForType(id, txType) }
                else -> payload.categoryId
            }
            val nextMarkReim = when {
                !supportsSettlement -> false
                applyReimbursement -> markReimbursement
                else -> payload.markReimbursement
            }
            val nextMarkAa = when {
                !supportsSettlement -> false
                applyAa -> markAa
                else -> payload.markAa
            }
            val nextReimExp = if (nextMarkReim) payload.reimbursementExpectedMinor else null
            val nextAaExp = if (nextMarkAa) payload.aaExpectedMinor else null
            val nextEdited = buildSet {
                addAll(payload.editedFields)
                if (applyAccount && markAccountEdited) add(DraftFieldKeys.ACCOUNT)
                if (applyCategory && supportsCategory) add(DraftFieldKeys.CATEGORY)
                if (applyReimbursement && supportsSettlement) add(DraftFieldKeys.REIMBURSEMENT)
                if (applyAa && supportsSettlement) add(DraftFieldKeys.AA)
            }
            val nextAccountSuggestedByMemory = when {
                applyAccount && markAccountEdited -> false
                applyAccount -> true
                else -> payload.accountSuggestedByMemory
            }
            val nextCategorySuggestedByMemory = when {
                applyCategory && supportsCategory -> false
                else -> payload.categorySuggestedByMemory
            }
            if (nextAccountId == payload.accountId &&
                nextToAccountId == payload.toAccountId &&
                nextCategoryId == payload.categoryId &&
                nextMarkReim == payload.markReimbursement &&
                nextMarkAa == payload.markAa &&
                nextReimExp == payload.reimbursementExpectedMinor &&
                nextAaExp == payload.aaExpectedMinor &&
                nextEdited == payload.editedFields &&
                nextAccountSuggestedByMemory == payload.accountSuggestedByMemory &&
                nextCategorySuggestedByMemory == payload.categorySuggestedByMemory
            ) {
                return@withTransaction
            }
            val nextPayload = payload.copy(
                accountId = nextAccountId,
                toAccountId = nextToAccountId,
                categoryId = nextCategoryId,
                markReimbursement = nextMarkReim,
                markAa = nextMarkAa,
                reimbursementExpectedMinor = nextReimExp,
                aaExpectedMinor = nextAaExp,
                aaParticipants = payload.aaParticipants.takeIf { nextMarkAa },
                reimbursementPercent = payload.reimbursementPercent.takeIf { nextMarkReim },
                editedFields = nextEdited,
                accountSuggestedByMemory = nextAccountSuggestedByMemory,
                categorySuggestedByMemory = nextCategorySuggestedByMemory,
            )
            dao.updateTaskDraft(
                id = taskId,
                expectedVersion = current.version,
                nextVersion = Math.addExact(current.version, 1L),
                parsedJson = nextPayload.toJson(),
                extractedText = current.extractedText,
                updatedAt = System.currentTimeMillis(),
            )
        }
    }

    suspend fun quickConfirmDraft(
        taskId: String,
        overrideAccountId: Long? = null,
        overrideCategoryId: Long? = null,
        hasCategoryOverride: Boolean = false,
        overrideMarkReimbursement: Boolean? = null,
        overrideMarkAa: Boolean? = null,
        overrideAccountEdited: Boolean = true,
        expectedFields: String? = null,
    ): QuickConfirmResult = ingestMutex.withLock {
        val task = dao.taskById(taskId)
            ?: return@withLock QuickConfirmResult.Ignored(taskId, "草稿不存在")
        if (isInactiveState(task.state)) {
            return@withLock QuickConfirmResult.Ignored(taskId, "草稿已删除或已忽略")
        }
        val payload = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)
            ?: return@withLock QuickConfirmResult.NeedsReview(taskId, "草稿数据解析失败，请核对后入账")
        if (task.state == STATE_SAVED && task.savedTransactionId != null) {
            val savedAccount = payload.accountId?.let { database.foundation().account(it) }
            val savedCategory = payload.categoryId?.let { database.foundation().category(it) }
            val savedAlert = buildAlert(task, payload, savedAccount?.name, savedCategory?.name)
            return@withLock QuickConfirmResult.AlreadySaved(
                taskId = taskId,
                transactionId = task.savedTransactionId,
                alert = savedAlert,
                markReimbursement = payload.transactionType == TX_EXPENSE && payload.markReimbursement,
                markAa = payload.transactionType == TX_EXPENSE && payload.markAa,
            )
        }
        if (task.state != STATE_NEEDS_REVIEW) {
            return@withLock QuickConfirmResult.Ignored(taskId, "草稿状态已变化")
        }

        val txType = payload.transactionType.takeIf { it in AutomationDraftPayload.SUPPORTED_TRANSACTION_TYPES } ?: TX_EXPENSE
        val supportsCategory = txType == TX_EXPENSE || txType == TX_INCOME
        val supportsSettlement = txType == TX_EXPENSE
        // Compare the displayed draft before applying the user's overlay selections.
        if (expectedFields != null) {
            val current = buildAlert(
                task, payload,
                payload.accountId?.let { database.foundation().account(it)?.name },
                payload.categoryId?.let { database.foundation().category(it)?.name },
            )
            if (expectedFields != current.confirmationFields()) {
                return@withLock QuickConfirmResult.NeedsReview(taskId, "草稿已更新，请核对后入账", current)
            }
        }
        val effectiveAccountId = overrideAccountId ?: payload.accountId
        val account = effectiveAccountId?.let { database.foundation().account(it) }
        val effectiveCategoryId = when {
            !supportsCategory -> null
            hasCategoryOverride -> overrideCategoryId?.takeIf { id -> isCategorySelectableForType(id, txType) }
            else -> payload.categoryId
        }
        val effectiveMarkReim = if (supportsSettlement) {
            overrideMarkReimbursement ?: payload.markReimbursement
        } else {
            false
        }
        val effectiveMarkAa = if (supportsSettlement) {
            overrideMarkAa ?: payload.markAa
        } else {
            false
        }
        val effectiveEditedFields = buildSet {
            addAll(payload.editedFields)
            if (overrideAccountId != null && overrideAccountEdited) add(DraftFieldKeys.ACCOUNT)
            if (supportsCategory && hasCategoryOverride) add(DraftFieldKeys.CATEGORY)
            if (supportsSettlement && overrideMarkReimbursement != null) add(DraftFieldKeys.REIMBURSEMENT)
            if (supportsSettlement && overrideMarkAa != null) add(DraftFieldKeys.AA)
        }
        val effectiveAccountSuggestedByMemory = when {
            overrideAccountId != null && overrideAccountEdited -> false
            overrideAccountId != null -> true
            else -> payload.accountSuggestedByMemory
        }
        val effectiveCategorySuggestedByMemory = if (supportsCategory && hasCategoryOverride) {
            false
        } else {
            payload.categorySuggestedByMemory
        }
        val effectiveReimExp = if (effectiveMarkReim) payload.reimbursementExpectedMinor else null
        val effectiveAaExp = if (effectiveMarkAa) payload.aaExpectedMinor else null
        val effectivePayload = payload.copy(
            accountId = effectiveAccountId,
            categoryId = effectiveCategoryId,
            markReimbursement = effectiveMarkReim,
            markAa = effectiveMarkAa,
            reimbursementExpectedMinor = effectiveReimExp,
            aaExpectedMinor = effectiveAaExp,
            aaParticipants = payload.aaParticipants.takeIf { effectiveMarkAa },
            reimbursementPercent = payload.reimbursementPercent.takeIf { effectiveMarkReim },
            editedFields = effectiveEditedFields,
            accountSuggestedByMemory = effectiveAccountSuggestedByMemory,
            categorySuggestedByMemory = effectiveCategorySuggestedByMemory,
        )
        val effectiveCategoryName = effectiveCategoryId?.let { database.foundation().category(it)?.name }
        val alert = buildAlert(task, effectivePayload, account?.name, effectiveCategoryName)
        val reviewAlert = if (account == null || account.archived) {
            alert.copy(matchedAccountId = null, matchedAccountName = null)
        } else {
            alert
        }

        suspend fun persistSelectionsBeforeReview() {
            val applyCategory = supportsCategory && hasCategoryOverride
            val applyReim = supportsSettlement && overrideMarkReimbursement != null
            val applyAa = supportsSettlement && overrideMarkAa != null
            if (overrideAccountId != null || applyCategory || applyReim || applyAa) {
                try {
                    saveOverlayQuickSelection(
                        taskId = taskId,
                        accountId = effectiveAccountId,
                        categoryId = effectiveCategoryId,
                        applyAccount = overrideAccountId != null,
                        applyCategory = applyCategory,
                        markReimbursement = effectiveMarkReim,
                        markAa = effectiveMarkAa,
                        applyReimbursement = applyReim,
                        applyAa = applyAa,
                        markAccountEdited = overrideAccountEdited,
                    )
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                }
            }
        }

        if (!alert.canQuickConfirm || account == null || account.archived) {
            persistSelectionsBeforeReview()
            val reason = payload.aiReviewNotice ?: if (supportsCategory && effectiveCategoryId == null) {
                "请选择分类"
            } else {
                "草稿信息未完整或账户不可用，请核对后入账"
            }
            return@withLock QuickConfirmResult.NeedsReview(taskId, reason, reviewAlert)
        }
        return@withLock try {
            val transactionId = confirmDraft(
                taskId = task.id,
                expectedTaskVersion = task.version,
                payload = effectivePayload,
                opening = null,
            )
            QuickConfirmResult.Saved(
                taskId = taskId,
                transactionId = transactionId,
                alert = alert,
                markReimbursement = effectiveMarkReim,
                markAa = effectiveMarkAa,
            )
        } catch (error: IllegalArgumentException) {
            persistSelectionsBeforeReview()
            QuickConfirmResult.NeedsReview(taskId, error.message ?: "请核对草稿信息后入账", alert)
        } catch (error: IllegalStateException) {
            val latest = dao.taskById(taskId)
            if (latest?.state == STATE_SAVED && latest.savedTransactionId != null) {
                val latestPayload = AutomationDraftPayload.fromJsonOrNull(latest.parsedJson, latest.extractedText) ?: effectivePayload
                val latestAccountName = latestPayload.accountId?.let { id ->
                    database.foundation().account(id)?.name
                } ?: account.name
                val latestCategoryName = latestPayload.categoryId?.let { id ->
                    database.foundation().category(id)?.name
                }
                QuickConfirmResult.AlreadySaved(
                    taskId = taskId,
                    transactionId = latest.savedTransactionId,
                    alert = buildAlert(latest, latestPayload, latestAccountName, latestCategoryName),
                    markReimbursement = latestPayload.transactionType == TX_EXPENSE && latestPayload.markReimbursement,
                    markAa = latestPayload.transactionType == TX_EXPENSE && latestPayload.markAa,
                )
            } else {
                persistSelectionsBeforeReview()
                QuickConfirmResult.NeedsReview(taskId, error.message ?: "草稿状态已变化，请核对后入账", alert)
            }
        } catch (error: ArithmeticException) {
            persistSelectionsBeforeReview()
            QuickConfirmResult.NeedsReview(taskId, "金额超出整数范围，请核对后入账", alert)
        }
    }

    internal suspend fun pendingVersion(taskId: String): Long? =
        dao.taskById(taskId)?.takeIf { it.state == STATE_NEEDS_REVIEW }?.version

    internal suspend fun prepareAiDraft(
        taskId: String,
        config: AiConfig,
        transfer: TransferEvidence? = null,
        allowDescription: Boolean = false,
        allowAmounts: Boolean = false,
    ): Pair<Long, AiDraft>? {
        val task = dao.taskById(taskId)?.takeIf { it.state == STATE_NEEDS_REVIEW } ?: return null
        val payload = AutomationDraftPayload.fromJsonOrNull(task.parsedJson) ?: return null
        val platform = AutomationPlatform.fromPackage(task.sourcePackage) ?: return null
        if (!foundation.isPlatformAutoRecordEnabled(platform)) return null
        val catalog = database.foundation()
        val isTransfer = payload.transactionType == TX_TRANSFER
        if (isTransfer && (transfer == null || transfer.taskId != taskId || transfer.version != task.version ||
                !config.accounts || payload.accountId != null && payload.toAccountId != null)) return null
        val accounts = if (config.accounts && (isTransfer || payload.accountId == null)) catalog.activeAccounts() else emptyList()
        if (isTransfer && listOfNotNull(payload.accountId, payload.toAccountId).any { id -> accounts.none { it.id == id } }) return null
        val draft = AiDraft.prepare(
            config = config,
            platform = platform,
            payload = payload,
            categories = if (!isTransfer && config.categories && payload.categoryId == null && payload.suggestedNewCategory == null) catalog.allCategoriesList() else emptyList(),
            accounts = accounts,
            transfer = transfer,
            allowDescription = allowDescription,
            allowAmounts = allowAmounts,
        ) ?: return null
        return task.version to draft
    }

    internal suspend fun applyAiDraft(
        taskId: String,
        config: AiConfig,
        prepared: Pair<Long, AiDraft>,
        answer: String,
        onSupplemented: () -> Unit = {},
        allowDescription: Boolean = false,
        allowAmounts: Boolean = false,
        active: () -> Boolean,
    ): AutomationDraftAlert? = ingestMutex.withLock {
        database.withTransaction {
            if (!active()) return@withTransaction null
            val (version, request) = prepared
            val task = dao.taskById(taskId) ?: return@withTransaction null
            if (task.state == STATE_SAVED && task.version == Math.addExact(version, 1L)) {
                if (supplementAiNote(task, request, answer, active)) {
                    onSupplemented()
                }
                return@withTransaction null
            }
            if (task.state != STATE_NEEDS_REVIEW) return@withTransaction null
            if (request.transfer != null) {
                if (task.version != version) return@withTransaction null
            } else if (task.version < version) {
                return@withTransaction null
            }
            val fresh = prepareAiDraft(taskId, config, request.transfer, allowDescription, allowAmounts) ?: return@withTransaction null
            if (!request.sameCandidates(fresh.second)) return@withTransaction null
            val previous = AutomationDraftPayload.fromJsonOrNull(task.parsedJson) ?: return@withTransaction null
            val next = request.applyTo(previous, answer) ?: return@withTransaction null
            val currentVersion = task.version
            val nextVersion = Math.addExact(currentVersion, 1L)
            if (!active() || dao.updateTaskDraft(taskId, currentVersion, nextVersion, next.toJson(), task.extractedText,
                    System.currentTimeMillis()) != 1) return@withTransaction null
            buildAlert(task.copy(version = nextVersion), next,
                next.accountId?.let { database.foundation().account(it)?.name },
                next.categoryId?.let { database.foundation().category(it)?.name })
        }
    }

    // A confirmation may win the race with the reply. Only its unchanged automatic note is eligible.
    private suspend fun supplementAiNote(
        task: RecognitionTask, request: AiDraft, answer: String, active: () -> Boolean,
    ): Boolean {
        val id = task.savedTransactionId ?: return false
        val previous = AutomationDraftPayload.fromJsonOrNull(task.parsedJson) ?: return false
        if (!previous.noteAutoGenerated || previous.transactionType != TX_EXPENSE ||
            previous.editedFields.any { it == DraftFieldKeys.NOTE || it == DraftFieldKeys.ITEMS || it == DraftFieldKeys.MERCHANT } ||
            !request.body.has("note") || dao.identitiesForTask(task.id).none {
                it.identityKind == IDENTITY_TRADE_ID && it.transactionId == id
            }
        ) return false
        val note = request.applyTo(previous, answer, savedNoteOnly = true)?.note?.takeIf { it != previous.note } ?: return false
        val tx = database.ledger().originalTransaction(id)?.checked() ?: return false
        if (tx.isDeleted || tx.source != "AUTOMATION" || tx.type != TX_EXPENSE || tx.note != previous.note ||
            tx.version != task.baseTransactionVersion || tx.settlementMinor != previous.amountMinor || !active()
        ) return false
        val now = System.currentTimeMillis()
        val next = Math.addExact(tx.version, 1L)
        check(database.ledger().enrichSavedAutomationTransaction(
            id, tx.version, next, tx.settlementMinor, tx.occurredAt, tx.utcOffsetMin, tx.timePrecision,
            tx.merchant, note, tx.discountMinor, now,
        ) == 1)
        check(active() && dao.updateSavedTaskEnrichment(task.id, task.version, Math.addExact(task.version, 1L),
            id, next, previous.copy(note = note).toJson(), now) == 1)
        return true
    }

    private suspend fun buildAlert(
        task: RecognitionTask,
        payload: AutomationDraftPayload,
        matchedAccountName: String?,
        matchedCategoryName: String? = null,
    ): AutomationDraftAlert {
        val suggestedNewCategoryLabel = payload.suggestedNewCategory
            ?.takeIf { payload.categoryId == null && it.direction == payload.transactionType }
            ?.let { suggested ->
                val parentName = suggested.parentId
                    ?.let { pid -> database.foundation().category(pid)?.takeUnless { it.archived }?.name }
                    ?: suggested.parentName?.trim()?.takeIf { it.isNotEmpty() }
                if (parentName != null) "$parentName / ${suggested.name}" else null
            }
        return AutomationDraftAlert(
            taskId = task.id,
            taskVersion = task.version,
            confirmedDestinationId = payload.toAccountId,
            confirmedDestination = payload.toAccountId?.takeIf {
                payload.transactionType == TX_TRANSFER && payload.confirmedInternalTransfer && it != payload.accountId &&
                    payload.editedFields.none { field -> field in setOf(DraftFieldKeys.TRANSACTION_TYPE,
                        DraftFieldKeys.ACCOUNT, DraftFieldKeys.TO_ACCOUNT, DraftFieldKeys.AMOUNT) }
            }?.let { database.foundation().account(it)?.takeUnless { acc -> acc.archived }?.name },
            sourcePackage = task.sourcePackage,
            pageType = task.pageType,
            transactionType = payload.transactionType,
            sceneTag = payload.sceneTag,
            merchant = AutomationNoteSynthesizer.cleanSpecificMerchant(payload.merchant) ?: payload.note ?: payload.merchant,
            amountMinor = payload.amountMinor,
            amountStatus = payload.amountStatus,
            matchedAccountId = payload.accountId,
            matchedAccountName = matchedAccountName,
            matchedCategoryId = payload.categoryId,
            matchedCategoryName = matchedCategoryName,
            suggestedNewCategoryLabel = suggestedNewCategoryLabel,
            accountSuggestedByMemory = payload.accountSuggestedByMemory,
            isSuspectedDuplicate = !payload.advisoryNotice.isNullOrBlank(),
            canResolveSame = payload.canResolveSame,
            advisoryNotice = payload.advisoryNotice,
            aiReviewNotice = payload.aiReviewNotice,
        )
    }

    private suspend fun mergeObservationIntoTask(
        existing: RecognitionTask,
        parsed: WeChatParsedDraft,
        normalizedEvidence: String,
        now: Long,
        matchedAccountId: Long?,
        activeAccounts: List<Account>,
        preferMoreSpecificMerchant: Boolean = false,
        existingNamespace: String? = null,
        incomingNamespace: String? = null,
        allowDiscountAmountRefinement: Boolean = false,
    ): AutomationDraftAlert? {
        val opPrefix = AutomationPlatform.fromPackage(existing.sourcePackage)?.defaultOperationKeyPrefix() ?: "auto-wechat-"
        val currentPayload = AutomationDraftPayload.fromJsonOrNull(existing.parsedJson, existing.extractedText)
            ?: AutomationDraftPayload.fromParsed(
                operationKey = "$opPrefix${existing.id}",
                parsed = parsed,
                utcOffsetMin = ZoneId.systemDefault().rules.getOffset(Instant.ofEpochMilli(parsed.occurredAtEpochMs)).totalSeconds / 60,
                accountId = matchedAccountId,
                namespace = existingNamespace ?: incomingNamespace,
            )
        val isCrossPlatform = existingNamespace != null &&
            incomingNamespace != null &&
            !existingNamespace.equals(incomingNamespace, ignoreCase = true)
        val payloadBeforeMerge = if (isCrossPlatform) ledger.liftTaskTradeIds(existing, currentPayload) else currentPayload
        val matchedToAccountId = if (parsed.transactionType == TX_TRANSFER && !parsed.transferToAccountHint.isNullOrBlank()) {
            val matchPlatform = incomingNamespace?.let(AutomationPlatform::fromId)
                ?: AutomationPlatform.fromPackage(existing.sourcePackage)
            WeChatAccountMatcher.matchAccount(
                paymentChannelHint = parsed.transferToAccountHint,
                ephemeralCardTail4 = parsed.ephemeralTransferToCardTail4,
                accounts = activeAccounts,
                platform = matchPlatform,
            )?.id
        } else {
            null
        }
        val mergedAfterObservation = payloadBeforeMerge.mergeDuplicateObservation(
            parsed = parsed,
            matchedAccountId = matchedAccountId,
            matchedToAccountId = matchedToAccountId,
            preferMoreSpecificMerchant = preferMoreSpecificMerchant,
            existingNamespace = existingNamespace,
            incomingNamespace = incomingNamespace,
            allowDiscountAmountRefinement = allowDiscountAmountRefinement,
        )
        val mergedTagNames = if (DraftFieldKeys.TAGS !in mergedAfterObservation.editedFields && foundation.isAutoChannelTagEnabledNow()) {
            ChannelTagResolver.collectAutoChannelTagNames(
                sourcePackage = existing.sourcePackage,
                payload = mergedAfterObservation,
                extraNamespaces = listOfNotNull(existingNamespace, incomingNamespace),
            )
        } else {
            mergedAfterObservation.tagNames
        }
        val effectiveTxType = mergedAfterObservation.transactionType
        val merged = if (effectiveTxType == TX_EXPENSE || effectiveTxType == TX_INCOME) {
            val beforeExplicitNote = payloadBeforeMerge.note?.takeIf {
                !payloadBeforeMerge.noteAutoGenerated && !payloadBeforeMerge.noteSuggestedByMemory
            }
            val afterExplicitNote = mergedAfterObservation.note?.takeIf {
                !mergedAfterObservation.noteAutoGenerated && !mergedAfterObservation.noteSuggestedByMemory
            }
            val newEvidence = mergedAfterObservation.items != payloadBeforeMerge.items ||
                mergedAfterObservation.merchant != payloadBeforeMerge.merchant ||
                afterExplicitNote != beforeExplicitNote
            val categoryLocked = DraftFieldKeys.CATEGORY in mergedAfterObservation.editedFields ||
                (mergedAfterObservation.categoryId != null && !mergedAfterObservation.categorySuggestedByMemory &&
                    !(newEvidence && mergedAfterObservation.aiCategory))
            val accountLocked = DraftFieldKeys.ACCOUNT in mergedAfterObservation.editedFields ||
                (mergedAfterObservation.accountId != null && !mergedAfterObservation.accountSuggestedByMemory)
            val merchantChanged = mergedAfterObservation.merchant != payloadBeforeMerge.merchant
            val matchPlatform = if (merchantChanged && incomingNamespace != null) {
                AutomationPlatform.fromId(incomingNamespace) ?: AutomationPlatform.fromPackage(existing.sourcePackage)
            } else {
                AutomationPlatform.fromPackage(existing.sourcePackage) ?: incomingNamespace?.let(AutomationPlatform::fromId)
            }
            val parsedNoteForMatch = afterExplicitNote
            val suggestion = foundation.memoryRules.resolveSuggestionInTransaction(
                direction = effectiveTxType,
                platform = matchPlatform,
                merchant = mergedAfterObservation.merchant,
                parsedNote = parsedNoteForMatch,
                itemNames = mergedAfterObservation.items.map { it.name },
                existingAccountId = if (accountLocked) mergedAfterObservation.accountId else null,
                existingCategoryId = mergedAfterObservation.categoryId.takeIf { categoryLocked },
                allowRematchCategory = !categoryLocked,
            )
            val nextCategoryId = if (categoryLocked) {
                mergedAfterObservation.categoryId
            } else {
                suggestion.categoryId
            }
            val nextCategorySuggested = !categoryLocked &&
                nextCategoryId != null &&
                (mergedAfterObservation.categorySuggestedByMemory || nextCategoryId != mergedAfterObservation.categoryId)
            val nextSuggestedNewCategory = mergedAfterObservation.suggestedNewCategory?.takeIf {
                nextCategoryId == null && !newEvidence && it.direction == effectiveTxType
            }
            val nextAccountId = if (accountLocked) {
                mergedAfterObservation.accountId
            } else {
                suggestion.fallbackAccountId
            }
            val nextAccountSuggested = !accountLocked &&
                (suggestion.fallbackAccountId != null ||
                    (mergedAfterObservation.accountSuggestedByMemory && nextAccountId == mergedAfterObservation.accountId))
            // Memory rules only match category and fallback account; never overwrite or inject note (C8).
            mergedAfterObservation.copy(
                accountId = nextAccountId,
                categoryId = nextCategoryId,
                suggestedNewCategory = nextSuggestedNewCategory,
                accountSuggestedByMemory = nextAccountSuggested,
                categorySuggestedByMemory = nextCategorySuggested,
                aiCategory = categoryLocked && mergedAfterObservation.aiCategory,
                noteSuggestedByMemory = false,
                tagNames = mergedTagNames,
            )
        } else {
            // A later page may change the bank or suffix without producing a new local ID.
            val platform = AutomationPlatform.fromPackage(existing.sourcePackage)
            fun resolveAiAccount(ai: Boolean, edited: Boolean, id: Long?, hint: String?, tail: String?): Triple<Long?, Boolean, Boolean> {
                if (!ai || edited) return Triple(id, ai, true)
                val account = activeAccounts.firstOrNull { it.id == id }
                    ?: return Triple(null, false, false)
                if (hint == null) return Triple(id, true, false)
                return if (platform != null && WeChatAccountMatcher.compatibleTransferCandidate(hint, tail, account, platform)) {
                    Triple(id, true, true)
                } else {
                    Triple(null, false, false)
                }
            }
            val (nextAccountId, nextAiAccount, sourceStillValid) = resolveAiAccount(
                mergedAfterObservation.aiAccount,
                DraftFieldKeys.ACCOUNT in mergedAfterObservation.editedFields,
                mergedAfterObservation.accountId,
                parsed.paymentChannelHint,
                parsed.ephemeralCardTail4,
            )
            val (nextToAccountId, nextAiToAccount, destStillValid) = resolveAiAccount(
                mergedAfterObservation.aiToAccount,
                DraftFieldKeys.TO_ACCOUNT in mergedAfterObservation.editedFields,
                mergedAfterObservation.toAccountId,
                parsed.transferToAccountHint,
                parsed.ephemeralTransferToCardTail4,
            )
            mergedAfterObservation.copy(
                accountId = nextAccountId,
                toAccountId = nextToAccountId,
                aiAccount = nextAiAccount,
                aiToAccount = nextAiToAccount,
                tagNames = mergedTagNames,
                confirmedInternalTransfer = mergedAfterObservation.confirmedInternalTransfer &&
                    sourceStillValid && destStillValid,
            )
        }
        val mergedEvidence = if (isCrossPlatform) {
            existing.extractedText
        } else if ((existing.extractedText?.length ?: 0) >= normalizedEvidence.length) {
            existing.extractedText
        } else {
            normalizedEvidence
        }
        if (currentPayload == merged && existing.extractedText == mergedEvidence) return null
        check(
            dao.updateTaskDraft(
                id = existing.id,
                expectedVersion = existing.version,
                nextVersion = Math.addExact(existing.version, 1L),
                parsedJson = merged.toJson(),
                extractedText = mergedEvidence,
                updatedAt = now,
            ) == 1,
        ) { "并发更新识别草稿失败" }
        syncCandidateAndAliasIndexes(existing, merged, existingNamespace ?: incomingNamespace)
        val alertChanged = currentPayload.transactionType != merged.transactionType ||
            currentPayload.amountMinor != merged.amountMinor ||
            currentPayload.amountStatus != merged.amountStatus ||
            currentPayload.accountId != merged.accountId ||
            currentPayload.toAccountId != merged.toAccountId ||
            currentPayload.confirmedInternalTransfer != merged.confirmedInternalTransfer ||
            currentPayload.categoryId != merged.categoryId ||
            currentPayload.suggestedNewCategory != merged.suggestedNewCategory ||
            currentPayload.merchant != merged.merchant ||
            currentPayload.note != merged.note ||
            currentPayload.items != merged.items ||
            currentPayload.advisoryNotice != merged.advisoryNotice ||
            currentPayload.aiRejectedMerchant != merged.aiRejectedMerchant ||
            currentPayload.amountOptions != merged.amountOptions ||
            currentPayload.sceneTag != merged.sceneTag
        if (!alertChanged) return null
        val matchedName = merged.accountId?.let { id ->
            activeAccounts.firstOrNull { it.id == id }?.name ?: database.foundation().account(id)?.name
        }
        val matchedCategoryName = merged.categoryId?.let { id ->
            database.foundation().category(id)?.name
        }
        return buildAlert(existing, merged, matchedName, matchedCategoryName).copy(taskVersion = existing.version + 1)
    }

    private fun isSameUnidentifiedCallback(
        existing: RecognitionTask,
        existingPayload: AutomationDraftPayload?,
        parsed: WeChatParsedDraft,
        normalizedEvidence: String,
        captureAt: Long,
        namespace: String,
        newRefundPlatformIds: Set<String> = emptySet(),
        newRefundFallbackIds: Set<String> = emptySet(),
        newExpensePlatformIds: Set<String> = emptySet(),
        newExpenseMerchantIds: Set<String> = emptySet(),
    ): Boolean {
        val isCrossPageSuccessHistory = (existing.pageType == PAGE_PAYMENT_SUCCESS && parsed.pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL) ||
            (existing.pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL && parsed.pageType == PAGE_PAYMENT_SUCCESS)
        if (isCrossPageSuccessHistory) {
            return false
        }
        val existingObservedTxType = existingPayload?.observedTransactionType?.ifBlank { null }
        if (existingObservedTxType == null || existingObservedTxType != parsed.transactionType) {
            return false
        }
        val platform = AutomationPlatform.fromPackage(existing.sourcePackage) ?: return false
        if (parsed.sceneTag == "群收款" && !parsed.timeEvidenced && existing.state == STATE_SAVED) return false
        if (!RecognitionIdentityHelpers.allowsWeakObservation(existingPayload, parsed, platform)) return false
        // A weak same-history replay was already checked, including channel, edits,
        // posted version and competing tasks. Do not override a veto with text equality.
        if (parsed.pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL && parsed.transactionType == TX_EXPENSE &&
            parsed.timeEvidenced && RecognitionIdentityHelpers.isHistoryBackfillTimeLabel(parsed.matchedTimeLabel)
        ) return false
        val existingObservedAt = existingPayload.observedOccurredAt
        if (AutomationDraftPayload.isReceiptType(parsed.transactionType)) {
            if (existingPayload.legacyRefundTradeIdIndeterminate) {
                return false
            }
            val existingPrimary = if (existingPayload.tradeIdIsPrimaryRefundId) {
                existingPayload.tradeId?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
            val newPrimary = if (parsed.tradeIdIsPrimaryRefundId) {
                parsed.tradeId?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
            if (existingPrimary != null && newPrimary != null) {
                return existingPrimary == newPrimary
            }
            if (namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true)) {
                val existingEv = ImportOperationKeys.extractPayloadAlipayOriginEvidence(
                    existingPayload, extractedText = existing.extractedText,
                )
                val newEv = ImportOperationKeys.buildParsedAlipayOriginEvidence(
                    primaryTradeId = newPrimary,
                    rawPrimary = parsed.tradeId?.trim()?.takeIf { it.isNotEmpty() },
                    tradeIdIsPrimaryRefundId = parsed.tradeIdIsPrimaryRefundId,
                    tradeIdIsFallbackMerchantAlias = parsed.tradeIdIsFallbackMerchantAlias,
                    parsedSecondaryTradeIds = parsed.secondaryTradeIds,
                )
                if (ImportOperationKeys.alipayOriginsConflict(existingEv, newEv)) {
                    return false
                }
            }
            if (!canMatchRefundRoles(
                    existing, existingPayload, namespace, parsed, newRefundPlatformIds, newRefundFallbackIds,
                )
            ) return false
            return abs(existing.captureAt - captureAt) <= SHORT_WINDOW_MS
        }
        compareNonRefundIdentityRoles(
            existing, existingPayload, namespace, parsed.tradeId?.trim()?.takeIf { it.isNotEmpty() },
            newExpensePlatformIds, newExpenseMerchantIds,
        )?.let { return it }
        if (existingObservedAt != null && parsed.timeEvidenced && existingObservedAt != parsed.occurredAtEpochMs) {
            return false
        }
        if (existingObservedAt == null && parsed.timeEvidenced) {
            val recordedExactSeconds = existingPayload.linkedIdentities
                .asSequence()
                .filter { it.identityKind == IDENTITY_EXACT_TIME_AMOUNT }
                .mapNotNull { it.identityValue.split(':').getOrNull(1)?.toLongOrNull() }
                .toList()
            if (recordedExactSeconds.isNotEmpty() && (parsed.occurredAtEpochMs / 1000L) !in recordedExactSeconds) {
                return false
            }
        }
        if (abs(existing.captureAt - captureAt) > SHORT_WINDOW_MS) {
            return false
        }
        val exactTextMatch = !existing.extractedText.isNullOrBlank() && existing.extractedText == normalizedEvidence
        if (exactTextMatch) {
            return true
        }
        val existingAmount = existingPayload.observedAmountMinor
        val existingMerchant = existingPayload.observedMerchant?.trim()
        val newMerchant = parsed.merchant?.trim()
        val positiveAmountMatch = existingAmount != null && parsed.amountMinor != null && existingAmount == parsed.amountMinor
        val positiveMerchantMatch = !existingMerchant.isNullOrEmpty() && !newMerchant.isNullOrEmpty() && existingMerchant == newMerchant
        return positiveAmountMatch && positiveMerchantMatch
    }

    private suspend fun buildSameAmountAdvisory(
        platform: AutomationPlatform,
        captureAt: Long,
        parsed: WeChatParsedDraft,
    ): String? {
        if (parsed.pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL && parsed.timeEvidenced) return null
        if (parsed.tradeId != null || parsed.syntheticDedupKey != null || parsed.amountMinor == null) return null
        val recent = dao.recentTasksAcrossPackages(
            fromCaptureAt = captureAt - SAME_AMOUNT_ADVISORY_WINDOW_MS,
            toCaptureAt = captureAt,
        ).filter { AutomationPlatform.fromPackage(it.sourcePackage) == platform }
        val matched = recent.any { task ->
            if (isInactiveState(task.state)) return@any false
            val p = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText) ?: return@any false
            val existingObservedTxType = p.observedTransactionType?.ifBlank { null }
            val existingObservedAmount = p.observedAmountMinor
            existingObservedTxType == parsed.transactionType &&
                existingObservedAmount == parsed.amountMinor &&
                abs(task.captureAt - captureAt) > SHORT_WINDOW_MS
        }
        return if (matched) {
            "10分钟内存在同金额识别记录，已分别保留，请核对是否为两笔交易"
        } else {
            null
        }
    }

    private suspend fun buildLedgerNearTimeAdvisory(parsed: WeChatParsedDraft): String? {
        if (parsed.pageType != WeChatPaymentParser.PAGE_HISTORY_DETAIL ||
            !parsed.timeEvidenced ||
            parsed.amountMinor == null
        ) {
            return null
        }
        val t = parsed.occurredAtEpochMs
        val candidates = database.ledger().liveTransactionsByTypeAmountInWindow(
            type = parsed.transactionType,
            settlementMinor = parsed.amountMinor,
            fromOccurredAt = t - LEDGER_NEAR_TIME_ADVISORY_WINDOW_MS,
            toOccurredAt = t + LEDGER_NEAR_TIME_ADVISORY_WINDOW_MS,
        ).map { it.checked() }
        if (candidates.isEmpty()) return null
        val matched = candidates.firstOrNull { tx ->
            val txParty = tx.merchant?.takeIf { it.isNotBlank() } ?: tx.note?.substringBefore(" · ")?.trim()
            RecognitionIdentityHelpers.classifyHistoryBackfillMerchant(txParty, parsed.merchant) !=
                RecognitionIdentityHelpers.HistoryMerchantMatch.CONFLICT
        } ?: return null
        val merchantLabel = (matched.merchant?.takeIf { it.isNotBlank() } ?: matched.note?.takeIf { it.isNotBlank() }) ?: "同类账单"
        return "账本1分钟内已有同金额记录（$merchantLabel · ¥${Money.format(matched.settlementMinor)}），已保留草稿请核对是否重复"
    }

    companion object {
        const val NAMESPACE_WECHAT = "WECHAT"
        const val PACKAGE_WECHAT = WeChatPaymentParser.WECHAT_PACKAGE
        const val PAGE_PAYMENT_SUCCESS = "PAYMENT_SUCCESS"
        const val TX_EXPENSE = WeChatPaymentParser.TX_TYPE_EXPENSE
        const val TX_INCOME = WeChatPaymentParser.TX_TYPE_INCOME
        const val TX_REFUND = WeChatPaymentParser.TX_TYPE_REFUND
        const val TX_TRANSFER = AutomationDraftPayload.TX_TYPE_TRANSFER
        const val TX_REBATE = AutomationDraftPayload.TX_TYPE_REBATE
        const val TX_REIMBURSEMENT = AutomationDraftPayload.TX_TYPE_REIMBURSEMENT
        const val TX_AA_RECEIPT = AutomationDraftPayload.TX_TYPE_AA_RECEIPT

        private fun receiptNotePrefix(txType: String): String = when (txType) {
            TX_REBATE -> "返利"
            TX_REIMBURSEMENT -> "报销"
            TX_AA_RECEIPT -> "AA"
            else -> "退款"
        }
        const val STATE_NEEDS_REVIEW = "NEEDS_REVIEW"
        const val STATE_SAVED = "SAVED"
        const val STATE_DISMISSED = "DISMISSED"
        const val STATE_DELETED = "DELETED"
        const val SOURCE_AUTOMATION = "AUTOMATION"
        const val IDENTITY_TRADE_ID = "TRADE_ID"
        const val IDENTITY_MERCHANT_ORDER_NO = "MERCHANT_ORDER_NO"
        const val IDENTITY_REFUND_TRADE_ID = "REFUND_TRADE_ID"
        const val IDENTITY_REFUND_FALLBACK_ALIAS = "REFUND_FALLBACK_ALIAS"
        const val ALIAS_REFUND_ORIGIN_TRADE_ID = "REFUND_ORIGIN_TRADE_ID"
        const val IDENTITY_CAPTURE_EVENT = "CAPTURE_EVENT"
        const val IDENTITY_EXACT_TIME_AMOUNT = "EXACT_TIME_AMOUNT"
        const val IDENTITY_SYNTHETIC_DETAIL = "SYNTHETIC_DETAIL"
        const val SHORT_WINDOW_MS = 20_000L
        const val CROSS_PLATFORM_DEDUP_WINDOW_MS = 45_000L
        const val DISCOUNT_SETTLE_REFINE_WINDOW_MS = 5_000L
        const val SAME_AMOUNT_ADVISORY_WINDOW_MS = 600_000L
        const val HISTORY_BACKFILL_LEAD_MS = 3_000L
        const val HISTORY_BACKFILL_LAG_MS = 15_000L
        const val HISTORY_ORDER_TIME_BACKFILL_LAG_MS = 300_000L
        const val HISTORY_ADVISORY_LEAD_MS = 5_000L
        const val HISTORY_ADVISORY_LAG_MS = 60_000L
        const val HISTORY_ORDER_TIME_ADVISORY_LAG_MS = 900_000L
        const val HISTORY_MINUTE_ADVISORY_LAG_MS = 75_000L
        const val HISTORY_ORDER_MINUTE_ADVISORY_LAG_MS = 915_000L
        const val LEDGER_NEAR_TIME_ADVISORY_WINDOW_MS = 60_000L
        private val VALID_TIME_PRECISIONS = setOf("EXACT", "MINUTE", "DAY")

        internal fun hasCrossPlatformLinkEvidence(
            existingPlatform: AutomationPlatform,
            existingPayload: AutomationDraftPayload,
            existingExtractedText: String?,
            incomingPlatform: AutomationPlatform,
            incomingParsed: WeChatParsedDraft,
        ): Boolean = RecognitionIdentityHelpers.hasCrossPlatformLinkEvidence(
            existingPlatform, existingPayload, existingExtractedText, incomingPlatform, incomingParsed,
        )
    }
}
