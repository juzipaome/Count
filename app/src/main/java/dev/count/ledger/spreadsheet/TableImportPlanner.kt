package dev.count.ledger.spreadsheet

import androidx.room.withTransaction
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.WeChatAccountMatcher
import dev.count.ledger.backup.LedgerWriteGate
import dev.count.ledger.core.Money
import dev.count.ledger.data.Account
import dev.count.ledger.data.Category
import dev.count.ledger.data.LedgerDatabase
import dev.count.ledger.data.LedgerEntrySummary
import dev.count.ledger.data.OperationKeyState
import dev.count.ledger.data.RecognitionRepository
import dev.count.ledger.data.TradeIdentityState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

data class ImportLookupSnapshot(
    val accounts: List<Account>,
    val categories: List<Category>,
    val operationKeyStates: Map<String, OperationKeyState>,
    val tradeIdentities: List<TradeIdentityState>,
    val liveSummaries: List<LedgerEntrySummary>,
)

object TableImportPlanner {
    private const val SUSPECTED_WINDOW_MS = 5L * 60L * 1000L
    private const val REFUND_LOOKBACK_MS = 30L * 86_400_000L
    private const val MAX_REFUND_CANDIDATES = 20

    suspend fun loadSnapshot(
        database: LedgerDatabase,
        writeGate: LedgerWriteGate? = null,
    ): ImportLookupSnapshot {
        val loadBlock: suspend () -> ImportLookupSnapshot = {
            database.withTransaction {
                val foundationDao = database.foundation()
                val ledgerDao = database.ledger()
                val recognitionDao = database.recognition()
                val accounts = ledgerDao.allBalanceSources().map { it.row.checked() }
                val categories = foundationDao.allCategoriesList()
                val opKeys = ledgerDao.allOperationKeyStates().map { it.checked() }.associateBy { it.operationKey }
                val identities = (
                    recognitionDao.allTradeIdentities().map { it.checked() } +
                        extractTaskPayloadTradeIdentities(recognitionDao.allRecognitionTaskPayloads().map { it.checked() })
                    ).distinctBy {
                    Triple(it.namespace.uppercase(), it.identityKind, it.identityValue) to
                        Triple(it.transactionId, it.taskState, it.taskParsedJson)
                }
                val liveSummaries = ledgerDao.liveSummariesForImport().map { it.checked() }
                ImportLookupSnapshot(
                    accounts = accounts,
                    categories = categories,
                    operationKeyStates = opKeys,
                    tradeIdentities = identities,
                    liveSummaries = liveSummaries,
                )
            }
        }
        return if (writeGate != null) {
            writeGate.withWriteAccess(loadBlock)
        } else {
            loadBlock()
        }
    }

    suspend fun buildInitialPlan(
        database: LedgerDatabase,
        parsed: ParsedSpreadsheet,
        batchId: String = UUID.randomUUID().toString(),
    ): ImportPlan = buildInitialPlan(loadSnapshot(database), parsed, batchId)

    fun buildInitialPlan(
        snapshot: ImportLookupSnapshot,
        parsed: ParsedSpreadsheet,
        batchId: String = UUID.randomUUID().toString(),
    ): ImportPlan {
        val activeAssetAccounts = snapshot.accounts.filter { !it.archived && it.nature == "ASSET" }
        val activeCategories = snapshot.categories.filter { !it.archived }
        val activeCategoryIds = activeCategories.mapTo(HashSet()) { it.id }
        val categoriesById = activeCategories.associateBy { it.id }

        val activeIdentitiesByKey = HashMap<Triple<String, String, String>, MutableList<TradeIdentityState>>()
        val activeAlipayOriginIdentities = HashMap<String, MutableList<TradeIdentityState>>()
        for (identity in snapshot.tradeIdentities) {
            if (identity.taskState == RecognitionRepository.STATE_DISMISSED) continue
            if (identity.taskState == RecognitionRepository.STATE_DELETED && identity.transactionDeleted != true) continue
            val effectiveIdentity = normalizeTradeIdentityForImport(identity) ?: continue
            val ns = effectiveIdentity.namespace.uppercase()
            val effectiveKind = effectiveIdentity.identityKind
            val key = Triple(ns, effectiveKind, effectiveIdentity.identityValue)
            activeIdentitiesByKey.getOrPut(key) { ArrayList() }.add(effectiveIdentity)
            if (ns == "ALIPAY" && effectiveKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID) {
                ImportOperationKeys.alipayRefundOriginFromTradeId(effectiveIdentity.identityValue)?.let { origin ->
                    activeAlipayOriginIdentities.getOrPut(origin) { ArrayList() }.add(effectiveIdentity)
                }
            }
        }

        val nonRefundOpsByTrade = HashMap<Pair<String, String>, OperationKeyState>()
        val refundOpsByTrade = HashMap<Pair<String, String>, MutableList<OperationKeyState>>()
        val refundOpsByMerchantOrder = HashMap<Pair<String, String>, MutableList<OperationKeyState>>()
        val alipayOriginRefundOps = HashMap<String, MutableList<OperationKeyState>>()
        for (opState in snapshot.operationKeyStates.values) {
            ImportOperationKeys.parsePlatformTradeKey(opState.operationKey)?.let { parsedTradeKey ->
                val tradeKey = parsedTradeKey.namespace.uppercase() to parsedTradeKey.tradeId
                val prev = nonRefundOpsByTrade[tradeKey]
                if (prev == null || (prev.isDeleted && !opState.isDeleted)) {
                    nonRefundOpsByTrade[tradeKey] = opState
                }
            }
            val parsedKey = ImportOperationKeys.parsePlatformRefundKey(opState.operationKey) ?: continue
            val ns = parsedKey.namespace.uppercase()
            val opTradeId = parsedKey.tradeId
            if (opTradeId != null) {
                refundOpsByTrade.getOrPut(ns to opTradeId) { ArrayList() }.add(opState)
                if (ns == "ALIPAY") {
                    ImportOperationKeys.alipayRefundOriginFromTradeId(opTradeId)?.let { origin ->
                        alipayOriginRefundOps.getOrPut(origin) { ArrayList() }.add(opState)
                    }
                }
            }
            val opMerchantOrderNo = parsedKey.merchantOrderNo
            if (opMerchantOrderNo != null) {
                refundOpsByMerchantOrder.getOrPut(ns to opMerchantOrderNo) { ArrayList() }.add(opState)
            }
        }

        val seenNonRefundTradeIds = HashSet<String>()
        val seenRefundsInFile = HashMap<String, MutableList<Pair<Long, Long>>>()
        val seenRefundsByMerchantInFile = HashMap<String, MutableList<Triple<String?, Long, Long>>>()
        val seenAlipayOriginRefundsInFile = HashMap<String, MutableList<Pair<Long, Long>>>()
        val priorDupCheckBuckets = HashMap<Pair<String, Long>, MutableList<DupCheckEntry>>()
        for (summary in snapshot.liveSummaries) {
            val tx = summary.transaction
            val accId = if (tx.type == "TRANSFER") summary.transferFromAccountId else summary.singleAccountId
            val targetAccId = if (tx.type == "TRANSFER") summary.transferToAccountId else null
            priorDupCheckBuckets.getOrPut(tx.type to tx.settlementMinor) { ArrayList() }.add(
                DupCheckEntry(
                    type = tx.type,
                    amountMinor = tx.settlementMinor,
                    occurredAt = tx.occurredAt,
                    utcOffsetMin = tx.utcOffsetMin,
                    timePrecision = tx.timePrecision,
                    accountId = accId,
                    accountRaw = summary.accountName,
                    targetAccountId = targetAccId,
                    targetAccountRaw = summary.targetAccountName,
                    merchant = tx.merchant,
                ),
            )
        }

        val draftRows = ArrayList<PlannedImportRow>(parsed.rows.size)
        for (row in parsed.rows) {
            if (row.rawKind == ImportRowKind.PARSE_ERROR || row.rawKind == ImportRowKind.FAILED_CLOSED) {
                draftRows.add(
                    PlannedImportRow(
                        parsed = row,
                        kind = row.rawKind,
                        statusReason = row.reasonText,
                        selected = false,
                        selectionLocked = true,
                        type = row.type,
                        accountResolution = AccountResolution.Unresolved,
                    ),
                )
                continue
            }

            // Strong dedup via official trade ID
            val platform = parsed.format.platform
            val isRefundRow = row.type == "REFUND"
            var ambiguousRefundReason: String? = null
            var ambiguousNonRefundReason: String? = null
            var hasSiblingOriginRefund = false
            val rowTradeId = row.officialTradeId
            val rowMerchantAlias = row.merchantOrderNo?.trim()?.takeIf { it.isNotEmpty() }
            if (platform != null && (rowTradeId != null || (isRefundRow && rowMerchantAlias != null))) {
                if (!isRefundRow) {
                    if (rowTradeId != null) {
                        val opKey = ImportOperationKeys.forPlatformTrade(platform.id, false, rowTradeId)
                        val existingOp = nonRefundOpsByTrade[platform.id.uppercase() to rowTradeId]
                            ?: opKey?.let { snapshot.operationKeyStates[it] }
                        if (existingOp != null) {
                            val kind = if (existingOp.isDeleted) ImportRowKind.DUPLICATE_TRASH else ImportRowKind.DUPLICATE_EXISTING
                            val reason = if (existingOp.isDeleted) {
                                "官方单号已在回收站中，请前往「设置 → 回收站」恢复原账单"
                            } else {
                                "账本中已存在相同官方单号"
                            }
                            draftRows.add(lockedDuplicateRow(row, kind, reason))
                            continue
                        }
                        val recIdentities = activeIdentitiesByKey[
                            Triple(platform.id.uppercase(), RecognitionRepository.IDENTITY_TRADE_ID, rowTradeId),
                        ].orEmpty()
                        val exactRecIdentities = recIdentities.filter {
                            classifyNonRefundTradeIdentity(it) == NonRefundIdentityMatch.PLATFORM_EXACT
                        }
                        val recIdentity = exactRecIdentities.firstOrNull { it.transactionDeleted != true }
                            ?: exactRecIdentities.firstOrNull()
                        if (recIdentity != null) {
                            val inTrash = recIdentity.transactionDeleted == true
                            val kind = if (inTrash) ImportRowKind.DUPLICATE_TRASH else ImportRowKind.DUPLICATE_EXISTING
                            val reason = when {
                                inTrash -> "自动记账原单已在回收站中，请前往「设置 → 回收站」恢复"
                                recIdentity.taskState == RecognitionRepository.STATE_NEEDS_REVIEW -> "自动记账待确认草稿已包含此单号"
                                else -> "自动记账已记录相同官方单号"
                            }
                            draftRows.add(lockedDuplicateRow(row, kind, reason))
                            continue
                        }
                        if (recIdentities.any { classifyNonRefundTradeIdentity(it) == NonRefundIdentityMatch.UNTYPED_AMBIGUOUS }) {
                            ambiguousNonRefundReason = "自动记账记录缺少单号类型标签，疑似与官方单号重复，请人工核对"
                        }
                        if (!seenNonRefundTradeIds.add(rowTradeId)) {
                            draftRows.add(lockedDuplicateRow(row, ImportRowKind.DUPLICATE_EXISTING, "当前文件中存在重复的官方单号"))
                            continue
                        }
                    }
                } else {
                    val alipayOrigin = if (platform == AutomationPlatform.ALIPAY && rowTradeId != null) {
                        ImportOperationKeys.alipayRefundOriginFromTradeId(rowTradeId)
                    } else {
                        null
                    }
                    val directOps = if (rowTradeId != null) {
                        refundOpsByTrade[platform.id.uppercase() to rowTradeId].orEmpty()
                    } else {
                        emptyList()
                    }
                    val originAliasOps = if (platform == AutomationPlatform.ALIPAY && rowTradeId != null) {
                        alipayOrigin?.let { refundOpsByTrade["ALIPAY" to it] }.orEmpty() +
                            alipayOriginRefundOps[rowTradeId].orEmpty()
                    } else {
                        emptyList()
                    }
                    val merchantOps = if (rowMerchantAlias != null) {
                        refundOpsByMerchantOrder[platform.id.uppercase() to rowMerchantAlias].orEmpty().filter { op ->
                            rowTradeId == null || ImportOperationKeys.parsePlatformRefundKey(op.operationKey)?.tradeId == null
                        }
                    } else {
                        emptyList()
                    }
                    val existingOps = (directOps + originAliasOps + merchantOps).distinctBy { it.id }
                    if (existingOps.isNotEmpty()) {
                        val exactOpMatches = existingOps.filter { op ->
                            val parsedKey = ImportOperationKeys.parsePlatformRefundKey(op.operationKey)
                            val evidenceAmount = parsedKey?.originalAmountMinor ?: op.settlementMinor
                            val evidenceOccurredAt = parsedKey?.originalOccurredAt ?: op.occurredAt
                            evidenceAmount == null ||
                                (evidenceAmount == row.amountMinor &&
                                    (evidenceOccurredAt == null || abs(evidenceOccurredAt - row.occurredAt) <= 60_000L))
                        }
                        if (exactOpMatches.isNotEmpty()) {
                            val hasLive = exactOpMatches.any { !it.isDeleted }
                            val kind = if (hasLive) ImportRowKind.DUPLICATE_EXISTING else ImportRowKind.DUPLICATE_TRASH
                            val reason = if (!hasLive) {
                                "官方单号已在回收站中，请前往「设置 → 回收站」恢复原账单"
                            } else {
                                "账本中已存在相同官方单号"
                            }
                            draftRows.add(lockedDuplicateRow(row, kind, reason))
                            continue
                        }
                        hasSiblingOriginRefund = true
                    }

                    val directRecIdentities = if (rowTradeId != null) {
                        activeIdentitiesByKey[
                            Triple(platform.id.uppercase(), RecognitionRepository.IDENTITY_REFUND_TRADE_ID, rowTradeId),
                        ].orEmpty()
                    } else {
                        emptyList()
                    }
                    val originAliasRecIdentities = if (platform == AutomationPlatform.ALIPAY && rowTradeId != null) {
                        alipayOrigin?.let {
                            activeIdentitiesByKey[
                                Triple("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, it),
                            ]
                        }.orEmpty() + activeAlipayOriginIdentities[rowTradeId].orEmpty()
                    } else {
                        emptyList()
                    }
                    val merchantAliasRecIdentities = if (rowMerchantAlias != null) {
                        activeIdentitiesByKey[
                            Triple(platform.id.uppercase(), RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, rowMerchantAlias),
                        ].orEmpty()
                    } else {
                        emptyList()
                    }
                    val classified = (
                        directRecIdentities.map {
                            it to classifyRefundTradeIdentity(
                                identity = it,
                                rowAmountMinor = row.amountMinor,
                                rowOccurredAt = row.occurredAt,
                                forceAliasSemantics = false,
                                rowOfficialTradeId = rowTradeId,
                            )
                        } + (originAliasRecIdentities + merchantAliasRecIdentities).distinct().map {
                            it to classifyRefundTradeIdentity(
                                identity = it,
                                rowAmountMinor = row.amountMinor,
                                rowOccurredAt = row.occurredAt,
                                forceAliasSemantics = true,
                                rowOfficialTradeId = rowTradeId,
                            )
                        }
                        ).distinctBy { it.first to it.second }
                    if (classified.isNotEmpty()) {
                        val blocking = classified
                            .filter { it.second == RefundIdentityMatch.PRIMARY_EXACT || it.second == RefundIdentityMatch.ALIAS_EXACT }
                            .map { it.first }
                        if (blocking.isNotEmpty()) {
                            val picked = blocking.firstOrNull { it.transactionDeleted != true } ?: blocking.first()
                            val inTrash = picked.transactionDeleted == true
                            val kind = if (inTrash) ImportRowKind.DUPLICATE_TRASH else ImportRowKind.DUPLICATE_EXISTING
                            val reason = when {
                                inTrash -> "自动记账原单已在回收站中，请前往「设置 → 回收站」恢复"
                                picked.taskState == RecognitionRepository.STATE_NEEDS_REVIEW -> "自动记账待确认草稿已包含此单号"
                                else -> "自动记账已记录相同官方单号"
                            }
                            draftRows.add(lockedDuplicateRow(row, kind, reason))
                            continue
                        }
                        val ambiguousMatches = classified
                            .filter { it.second == RefundIdentityMatch.ALIAS_AMBIGUOUS }
                            .map { it.first }
                        if (ambiguousMatches.isNotEmpty()) {
                            val decodedPairs = ambiguousMatches.map { identity ->
                                identity to AutomationDraftPayload.fromJsonOrNull(identity.taskParsedJson, identity.taskExtractedText)
                            }
                            val hasMissingPayload = decodedPairs.any { it.second == null }
                            val decodedAmbiguousPayloads = decodedPairs.mapNotNull { it.second }
                            val hasLegacyIndeterminate = decodedAmbiguousPayloads.any { it.legacyRefundTradeIdIndeterminate }
                            val hasLegacyUntrustedTime = decodedAmbiguousPayloads.any { it.legacyRefundTimeUntrusted }
                            val hasMissingObservedAmount = decodedAmbiguousPayloads.any { it.observedAmountMinor == null }
                            ambiguousRefundReason = when {
                                hasMissingPayload ->
                                    "自动记账记录缺少原始识别载荷，请人工核对是否重复"
                                hasLegacyIndeterminate ->
                                    "历史版本自动记账记录包含相同单号但缺少单号类型标签，请人工核对是否重复"
                                hasLegacyUntrustedTime ->
                                    "历史版本自动记账记录缺少可信退款时间，请人工核对是否重复"
                                hasMissingObservedAmount ->
                                    "自动记账记录缺少原始识别金额，请人工核对是否重复"
                                ambiguousMatches.any { it.taskState == RecognitionRepository.STATE_NEEDS_REVIEW } ->
                                    "自动记账待确认草稿存在同原单号同金额退款，请人工核对是否重复"
                                ambiguousMatches.any { it.transactionDeleted == true } ->
                                    "回收站中自动记账原单存在同原单号同金额退款，请人工核对是否重复"
                                else ->
                                    "自动记账已记录同原单号同金额退款，请人工核对是否重复"
                            }
                        } else if (classified.any { it.second == RefundIdentityMatch.ALIAS_DIFFERENT }) {
                            hasSiblingOriginRefund = true
                        }
                    }

                    val directPrevInFile = if (rowTradeId != null) seenRefundsInFile[rowTradeId].orEmpty() else emptyList()
                    val aliasPrevInFile = if (platform == AutomationPlatform.ALIPAY && rowTradeId != null) {
                        alipayOrigin?.let { seenRefundsInFile[it] }.orEmpty() +
                            seenAlipayOriginRefundsInFile[rowTradeId].orEmpty()
                    } else {
                        emptyList()
                    }
                    val merchantPrevInFile = if (rowMerchantAlias != null) {
                        seenRefundsByMerchantInFile[rowMerchantAlias].orEmpty()
                            .filter { (prevTradeId, _, _) -> rowTradeId == null || prevTradeId == null }
                            .map { (_, amt, at) -> amt to at }
                    } else {
                        emptyList()
                    }
                    val prevInFile = directPrevInFile + aliasPrevInFile + merchantPrevInFile
                    if (prevInFile.any { (amt, at) -> amt == row.amountMinor && abs(at - row.occurredAt) <= 60_000L }) {
                        if (ambiguousRefundReason == null) {
                            ambiguousRefundReason = "当前文件同单号退款与前面行金额、时间一致，疑似重复（如确为同原单多笔部分退款可手动勾选）"
                        }
                    } else if (prevInFile.isNotEmpty()) {
                        hasSiblingOriginRefund = true
                    }
                    if (rowTradeId != null) {
                        seenRefundsInFile.getOrPut(rowTradeId) { ArrayList() }.add(row.amountMinor to row.occurredAt)
                        if (platform == AutomationPlatform.ALIPAY && alipayOrigin != null) {
                            seenAlipayOriginRefundsInFile.getOrPut(alipayOrigin) { ArrayList() }.add(row.amountMinor to row.occurredAt)
                        }
                    }
                    if (rowMerchantAlias != null) {
                        seenRefundsByMerchantInFile.getOrPut(rowMerchantAlias) { ArrayList() }
                            .add(Triple(rowTradeId, row.amountMinor, row.occurredAt))
                    }
                }
            }

            val accountRes = if (TableImportParsers.isCreditChannelHint(row.accountRaw)) {
                AccountResolution.Unresolved
            } else {
                matchAccount(row.accountRaw, row.cardTail4Hint, activeAssetAccounts, platform)
            }
            val targetAccountRes = if (row.type == "TRANSFER" && !TableImportParsers.isCreditChannelHint(row.targetAccountRaw)) {
                matchAccount(row.targetAccountRaw, null, activeAssetAccounts, platform)
            } else {
                AccountResolution.Unresolved
            }
            val categoryRes = if (row.type in setOf("EXPENSE", "INCOME")) {
                matchCategory(row.majorCategoryRaw, row.minorCategoryRaw, row.type, activeCategories, activeCategoryIds, categoriesById)
            } else {
                CategoryResolution.Uncategorized
            }

            val isSuspectedDup = ambiguousRefundReason != null || ambiguousNonRefundReason != null || (
                row.officialTradeId == null &&
                    row.rawKind in setOf(ImportRowKind.NORMAL, ImportRowKind.REFUND) &&
                    matchesSuspectedDuplicate(
                        row = row,
                        resolvedAccount = accountRes,
                        resolvedTargetAccount = targetAccountRes,
                        pool = priorDupCheckBuckets[row.type to row.amountMinor].orEmpty(),
                    )
                )

            val effectiveKind = if (isSuspectedDup) ImportRowKind.SUSPECTED_DUPLICATE else row.rawKind
            val effectiveReason = when {
                ambiguousRefundReason != null -> ambiguousRefundReason
                ambiguousNonRefundReason != null -> ambiguousNonRefundReason
                isSuspectedDup -> "5 分钟内存在同类型同金额疑似重复记录，已默认取消勾选"
                hasSiblingOriginRefund -> listOfNotNull(
                    row.reasonText?.takeIf { it.isNotBlank() },
                    "同原交易单号存在其他部分退款，已分别保留",
                ).joinToString(" · ")
                else -> row.reasonText
            }
            val defaultSelected = effectiveKind == ImportRowKind.NORMAL || effectiveKind == ImportRowKind.REFUND

            if (defaultSelected) {
                priorDupCheckBuckets.getOrPut(row.type to row.amountMinor) { ArrayList() }.add(
                    DupCheckEntry(
                        type = row.type,
                        amountMinor = row.amountMinor,
                        occurredAt = row.occurredAt,
                        utcOffsetMin = row.utcOffsetMin,
                        timePrecision = row.timePrecision,
                        accountId = (accountRes as? AccountResolution.Existing)?.accountId,
                        accountRaw = row.accountRaw,
                        targetAccountId = (targetAccountRes as? AccountResolution.Existing)?.accountId,
                        targetAccountRaw = row.targetAccountRaw,
                        merchant = row.merchant,
                    ),
                )
            }

            draftRows.add(
                PlannedImportRow(
                    parsed = row,
                    kind = effectiveKind,
                    statusReason = effectiveReason,
                    selected = defaultSelected,
                    selectionLocked = false,
                    type = row.type,
                    accountResolution = accountRes,
                    targetAccountResolution = targetAccountRes,
                    categoryResolution = categoryRes,
                    refundMode = RefundHandlingMode.LINK_EXPENSE,
                ),
            )
        }

        // Second pass: indexed refund -> original expense matching across selected batch rows and live DB expenses.
        val dbKnownPlatformTradeIdsByTxId = HashMap<Long, MutableSet<Pair<String, String>>>()
        val dbKnownMerchantOrderNosByTxId = HashMap<Long, MutableSet<Pair<String, String>>>()
        val dbKnownUntypedTradeIdsByTxId = HashMap<Long, MutableSet<Pair<String, String>>>()
        for (identity in snapshot.tradeIdentities) {
            if (identity.taskState == RecognitionRepository.STATE_DISMISSED ||
                identity.taskState == RecognitionRepository.STATE_DELETED ||
                identity.transactionDeleted == true
            ) continue
            val txId = identity.transactionId ?: continue
            val ns = identity.namespace.uppercase()
            val payload = if (identity.taskParsedJson != null || identity.taskExtractedText != null) {
                AutomationDraftPayload.fromJsonOrNull(identity.taskParsedJson, identity.taskExtractedText)
            } else {
                null
            }
            val (nsPlatformIds, nsMerchantIds) = ImportOperationKeys.extractNamespaceTypedTradeIds(
                payload = payload,
                extractedText = identity.taskExtractedText,
                targetNamespace = ns,
                taskSourcePackage = identity.taskSourcePackage,
            )
            if (nsPlatformIds.isNotEmpty()) {
                val pSet = dbKnownPlatformTradeIdsByTxId.getOrPut(txId) { HashSet() }
                for (pId in nsPlatformIds) {
                    pSet.add(ns to pId)
                }
            }
            if (nsMerchantIds.isNotEmpty()) {
                val mSet = dbKnownMerchantOrderNosByTxId.getOrPut(txId) { HashSet() }
                for (m in nsMerchantIds) {
                    mSet.add(ns to m)
                }
            }
            payload?.scopedPlatformTradeIds?.forEach { scoped ->
                val sNs = scoped.namespace.trim().uppercase()
                val sVal = scoped.value.trim()
                if (sNs.isNotEmpty() && sVal.isNotEmpty()) {
                    dbKnownPlatformTradeIdsByTxId.getOrPut(txId) { HashSet() }.add(sNs to sVal)
                }
            }
            payload?.scopedMerchantOrderNos?.forEach { scoped ->
                val sNs = scoped.namespace.trim().uppercase()
                val sVal = scoped.value.trim()
                if (sNs.isNotEmpty() && sVal.isNotEmpty()) {
                    dbKnownMerchantOrderNosByTxId.getOrPut(txId) { HashSet() }.add(sNs to sVal)
                }
            }
            if (identity.identityKind == RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO) {
                identity.identityValue.trim().takeIf { it.isNotEmpty() }?.let { v ->
                    dbKnownMerchantOrderNosByTxId.getOrPut(txId) { HashSet() }.add(ns to v)
                }
                continue
            }
            if (identity.identityKind != RecognitionRepository.IDENTITY_TRADE_ID) continue
            val value = identity.identityValue.trim().takeIf { it.isNotEmpty() } ?: continue
            val inPlatform = value in nsPlatformIds
            val inMerchant = value in nsMerchantIds
            when {
                inPlatform && !inMerchant -> dbKnownPlatformTradeIdsByTxId.getOrPut(txId) { HashSet() }.add(ns to value)
                inMerchant && !inPlatform -> dbKnownMerchantOrderNosByTxId.getOrPut(txId) { HashSet() }.add(ns to value)
                inPlatform && inMerchant -> {
                    dbKnownPlatformTradeIdsByTxId.getOrPut(txId) { HashSet() }.add(ns to value)
                    dbKnownMerchantOrderNosByTxId.getOrPut(txId) { HashSet() }.add(ns to value)
                }
                else -> dbKnownUntypedTradeIdsByTxId.getOrPut(txId) { HashSet() }.add(ns to value)
            }
        }
        val dbExpenseTargets = snapshot.liveSummaries
            .filter { it.transaction.type == "EXPENSE" }
            .map { summary ->
                val tx = summary.transaction
                val title = listOfNotNull(
                    tx.merchant?.trim()?.takeIf { it.isNotEmpty() },
                    summary.categoryName?.trim()?.takeIf { it.isNotEmpty() },
                ).firstOrNull() ?: "支出"
                val parsedOpTrade = ImportOperationKeys.parsePlatformTradeKey(tx.operationKey)
                val knownPlatformTradeIds = buildSet {
                    parsedOpTrade?.let { pt ->
                        add(pt.namespace.uppercase() to pt.tradeId)
                    }
                    dbKnownPlatformTradeIdsByTxId[tx.id]?.let(::addAll)
                }
                val knownMerchantOrderNos = buildSet {
                    parsedOpTrade?.let { pt ->
                        val ns = pt.namespace.uppercase()
                        pt.merchantOrderNo?.let { m -> add(ns to m) }
                    }
                    dbKnownMerchantOrderNosByTxId[tx.id]?.let(::addAll)
                }
                DbExpenseCandidateSource(
                    target = RefundTarget.ExistingExpense(
                        transactionId = tx.id,
                        title = title,
                        occurredAt = tx.occurredAt,
                        utcOffsetMin = tx.utcOffsetMin,
                        timePrecision = tx.timePrecision,
                        amountMinor = tx.settlementMinor,
                        version = tx.version,
                    ),
                    merchant = tx.merchant,
                    operationKey = tx.operationKey,
                    knownPlatformTradeIds = knownPlatformTradeIds,
                    knownMerchantOrderNos = knownMerchantOrderNos,
                    knownUntypedTradeIds = dbKnownUntypedTradeIdsByTxId[tx.id].orEmpty(),
                )
            }

        val batchExpenseTargets = draftRows.filter {
            it.selected && it.type == "EXPENSE"
        }
        val refundIndex = buildRefundLookupIndex(
            batchExpenses = batchExpenseTargets,
            dbExpenses = dbExpenseTargets,
        )

        val allowHeuristicPromotion = parsed.format != ImportSourceFormat.COUNT_TEMPLATE
        val defaultRefundMode = if (parsed.format == ImportSourceFormat.COUNT_TEMPLATE) {
            RefundHandlingMode.PENDING_REFUND
        } else {
            RefundHandlingMode.LINK_EXPENSE
        }
        val rowsWithRefundMatches = draftRows.map { planned ->
            if (!planned.isRefundRow() || planned.selectionLocked) {
                planned
            } else {
                val matches = findRefundCandidatesIndexed(
                    refund = planned.parsed,
                    platform = parsed.format.platform,
                    index = refundIndex,
                    allowHeuristicPromotion = allowHeuristicPromotion,
                )
                val autoTarget = if (defaultRefundMode == RefundHandlingMode.LINK_EXPENSE) {
                    selectAutoRefundTarget(matches)
                } else {
                    null
                }
                planned.copy(
                    refundMode = defaultRefundMode,
                    refundTarget = autoTarget,
                    refundCandidates = matches,
                )
            }
        }

        val missingAccounts = collectMissingAccounts(rowsWithRefundMatches)
        val missingCategories = collectMissingCategories(rowsWithRefundMatches)

        return ImportPlan(
            batchId = batchId,
            fileName = parsed.fileName,
            format = parsed.format,
            rows = rowsWithRefundMatches,
            globalRefundMode = defaultRefundMode,
            addPlatformSourceTag = false,
            missingAccounts = missingAccounts,
            missingCategories = missingCategories,
            sheetName = parsed.sheetName,
            totalSheetCount = parsed.totalSheetCount,
            skippedRecognizedSheetNames = parsed.skippedRecognizedSheetNames,
        )
    }

    private fun lockedDuplicateRow(row: ParsedImportRow, kind: ImportRowKind, reason: String): PlannedImportRow =
        PlannedImportRow(
            parsed = row,
            kind = kind,
            statusReason = reason,
            selected = false,
            selectionLocked = true,
            type = row.type,
            accountResolution = AccountResolution.Unresolved,
        )

    private fun matchAccount(
        rawName: String?,
        cardTail4: String?,
        activeAssetAccounts: List<Account>,
        platform: AutomationPlatform?,
    ): AccountResolution {
        val clean = rawName?.trim()?.takeIf { it.isNotEmpty() } ?: return AccountResolution.Unresolved
        val exact = activeAssetAccounts.filter { it.name.trim().equals(clean, ignoreCase = true) }
        if (exact.size == 1) {
            return AccountResolution.Existing(exact.single().id, exact.single().name)
        }
        val matched = WeChatAccountMatcher.matchAccount(clean, cardTail4, activeAssetAccounts, platform)
        if (matched != null) {
            return AccountResolution.Existing(matched.id, matched.name)
        }
        return AccountResolution.Unresolved
    }

    private fun matchCategory(
        majorRaw: String?,
        minorRaw: String?,
        direction: String,
        activeCategories: List<Category>,
        activeIds: Set<Long>,
        categoriesById: Map<Long, Category>,
    ): CategoryResolution {
        val major = majorRaw?.trim()?.takeIf { it.isNotEmpty() } ?: return CategoryResolution.Uncategorized
        val minor = minorRaw?.trim()?.takeIf { it.isNotEmpty() }
        val sameDir = activeCategories.filter {
            it.direction == direction && (it.parentId == null || it.parentId in activeIds)
        }
        if (minor != null) {
            val parent = sameDir.firstOrNull { it.parentId == null && it.name.trim().equals(major, ignoreCase = true) }
            if (parent != null) {
                val child = sameDir.firstOrNull { it.parentId == parent.id && it.name.trim().equals(minor, ignoreCase = true) }
                if (child != null) {
                    return CategoryResolution.Existing(child.id, "${parent.name} / ${child.name}")
                }
            }
            return CategoryResolution.Uncategorized
        }
        val rootMatches = sameDir.filter { it.parentId == null && it.name.trim().equals(major, ignoreCase = true) }
        if (rootMatches.size == 1) {
            val hit = rootMatches.single()
            return CategoryResolution.Existing(hit.id, hit.name)
        }
        val childMatches = sameDir.filter { it.parentId != null && it.name.trim().equals(major, ignoreCase = true) }
        if (childMatches.size == 1) {
            val hit = childMatches.single()
            val parentName = hit.parentId?.let { categoriesById[it]?.name }
            val display = if (parentName != null) "$parentName / ${hit.name}" else hit.name
            return CategoryResolution.Existing(hit.id, display)
        }
        return CategoryResolution.Uncategorized
    }

    private data class DupCheckEntry(
        val type: String,
        val amountMinor: Long,
        val occurredAt: Long,
        val utcOffsetMin: Int,
        val timePrecision: String,
        val accountId: Long?,
        val accountRaw: String?,
        val targetAccountId: Long?,
        val targetAccountRaw: String?,
        val merchant: String?,
    )

    private fun matchesSuspectedDuplicate(
        row: ParsedImportRow,
        resolvedAccount: AccountResolution,
        resolvedTargetAccount: AccountResolution,
        pool: List<DupCheckEntry>,
    ): Boolean {
        val rowAccountId = (resolvedAccount as? AccountResolution.Existing)?.accountId
        val rowTargetId = (resolvedTargetAccount as? AccountResolution.Existing)?.accountId
        val rowMerchant = row.merchant?.trim()?.takeIf { it.isNotEmpty() }
        val rowAccRaw = row.accountRaw?.trim()?.takeIf { it.isNotEmpty() }
        val rowTargetRaw = row.targetAccountRaw?.trim()?.takeIf { it.isNotEmpty() }
        val rowLocalDate = localDate(row.occurredAt, row.utcOffsetMin)
        return pool.any { other ->
            if (other.type != row.type || other.amountMinor != row.amountMinor) return@any false
            val timeClose = if (row.timePrecision == "DAY" || other.timePrecision == "DAY") {
                rowLocalDate == localDate(other.occurredAt, other.utcOffsetMin)
            } else {
                abs(row.occurredAt - other.occurredAt) <= SUSPECTED_WINDOW_MS
            }
            if (!timeClose) return@any false
            if (row.type == "TRANSFER") {
                val targetConflict = when {
                    rowTargetId != null && other.targetAccountId != null -> rowTargetId != other.targetAccountId
                    rowTargetRaw != null && other.targetAccountRaw != null ->
                        !rowTargetRaw.equals(other.targetAccountRaw.trim(), ignoreCase = true)
                    else -> false
                }
                if (targetConflict) return@any false
            }
            val sameAccount = (rowAccountId != null && other.accountId != null && rowAccountId == other.accountId) ||
                (rowAccRaw != null && other.accountRaw != null && rowAccRaw.equals(other.accountRaw.trim(), ignoreCase = true))
            val sameMerchant = rowMerchant != null && other.merchant != null &&
                rowMerchant.equals(other.merchant.trim(), ignoreCase = true)
            sameAccount || sameMerchant
        }
    }

    private data class DbExpenseCandidateSource(
        val target: RefundTarget.ExistingExpense,
        val merchant: String?,
        val operationKey: String,
        val knownPlatformTradeIds: Set<Pair<String, String>> = emptySet(),
        val knownMerchantOrderNos: Set<Pair<String, String>> = emptySet(),
        val knownUntypedTradeIds: Set<Pair<String, String>> = emptySet(),
    )

    private data class BatchExpenseCandidateSource(
        val target: RefundTarget.BatchRow,
        val merchant: String?,
        val officialTradeId: String?,
        val merchantOrderNo: String?,
    )

    private data class RefundLookupIndex(
        val batchByOfficialTradeId: Map<String, List<BatchExpenseCandidateSource>>,
        val batchByMerchantOrderNo: Map<String, List<BatchExpenseCandidateSource>>,
        val batchByMerchantLower: Map<String, List<BatchExpenseCandidateSource>>,
        val dbByPlatformTradeId: Map<Pair<String, String>, List<DbExpenseCandidateSource>>,
        val dbByPlatformMerchantOrder: Map<Pair<String, String>, List<DbExpenseCandidateSource>>,
        val dbByRecognitionTradeId: Map<Pair<String, String>, List<DbExpenseCandidateSource>>,
        val dbByRecognitionMerchantOrder: Map<Pair<String, String>, List<DbExpenseCandidateSource>>,
        val dbByMerchantLower: Map<String, List<DbExpenseCandidateSource>>,
    )

    private fun buildRefundLookupIndex(
        batchExpenses: List<PlannedImportRow>,
        dbExpenses: List<DbExpenseCandidateSource>,
    ): RefundLookupIndex {
        val batchByOfficial = HashMap<String, MutableList<BatchExpenseCandidateSource>>()
        val batchByOrderNo = HashMap<String, MutableList<BatchExpenseCandidateSource>>()
        val batchByMerchant = HashMap<String, MutableList<BatchExpenseCandidateSource>>()
        for (exp in batchExpenses) {
            val p = exp.parsed
            val src = BatchExpenseCandidateSource(
                target = RefundTarget.BatchRow(
                    rowIndex = p.rowIndex,
                    title = p.merchant?.takeIf { it.isNotBlank() } ?: p.majorCategoryRaw ?: "本批支出",
                    occurredAt = p.occurredAt,
                    utcOffsetMin = p.utcOffsetMin,
                    timePrecision = p.timePrecision,
                    amountMinor = p.amountMinor,
                ),
                merchant = p.merchant,
                officialTradeId = p.officialTradeId,
                merchantOrderNo = p.merchantOrderNo,
            )
            p.officialTradeId?.trim()?.takeIf { it.isNotEmpty() }?.let { id ->
                batchByOfficial.getOrPut(id) { ArrayList() }.add(src)
            }
            p.merchantOrderNo?.trim()?.takeIf { it.isNotEmpty() }?.let { oid ->
                batchByOrderNo.getOrPut(oid) { ArrayList() }.add(src)
            }
            p.merchant?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)?.let { m ->
                batchByMerchant.getOrPut(m) { ArrayList() }.add(src)
            }
        }
        batchByMerchant.values.forEach { list -> list.sortBy { it.target.occurredAt } }

        val dbByPlatTrade = HashMap<Pair<String, String>, MutableList<DbExpenseCandidateSource>>()
        val dbByPlatMerchant = HashMap<Pair<String, String>, MutableList<DbExpenseCandidateSource>>()
        val dbByRecTrade = HashMap<Pair<String, String>, MutableList<DbExpenseCandidateSource>>()
        val dbByRecMerchant = HashMap<Pair<String, String>, MutableList<DbExpenseCandidateSource>>()
        val dbByMerchant = HashMap<String, MutableList<DbExpenseCandidateSource>>()
        for (dbExp in dbExpenses) {
            val pt = ImportOperationKeys.parsePlatformTradeKey(dbExp.operationKey)
            if (pt != null) {
                val ns = pt.namespace.uppercase()
                dbByPlatTrade.getOrPut(ns to pt.tradeId) { ArrayList() }.add(dbExp)
                pt.merchantOrderNo?.let { oid ->
                    dbByPlatMerchant.getOrPut(ns to oid) { ArrayList() }.add(dbExp)
                }
            }
            for (pair in dbExp.knownPlatformTradeIds) {
                if (pt == null || pair != (pt.namespace.uppercase() to pt.tradeId)) {
                    dbByRecTrade.getOrPut(pair) { ArrayList() }.add(dbExp)
                }
            }
            for (pair in dbExp.knownMerchantOrderNos) {
                if (pt == null || pt.merchantOrderNo == null || pair != (pt.namespace.uppercase() to pt.merchantOrderNo)) {
                    dbByRecMerchant.getOrPut(pair) { ArrayList() }.add(dbExp)
                }
            }
            dbExp.merchant?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)?.let { m ->
                dbByMerchant.getOrPut(m) { ArrayList() }.add(dbExp)
            }
        }
        dbByMerchant.values.forEach { list -> list.sortBy { it.target.occurredAt } }

        return RefundLookupIndex(
            batchByOfficialTradeId = batchByOfficial,
            batchByMerchantOrderNo = batchByOrderNo,
            batchByMerchantLower = batchByMerchant,
            dbByPlatformTradeId = dbByPlatTrade,
            dbByPlatformMerchantOrder = dbByPlatMerchant,
            dbByRecognitionTradeId = dbByRecTrade,
            dbByRecognitionMerchantOrder = dbByRecMerchant,
            dbByMerchantLower = dbByMerchant,
        )
    }

    private fun <T> sliceByOccurredAtRange(
        sortedItems: List<T>,
        minTime: Long,
        maxTime: Long,
        timeOf: (T) -> Long,
    ): List<T> {
        if (sortedItems.isEmpty() || minTime > maxTime) return emptyList()
        var low = 0
        var high = sortedItems.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (timeOf(sortedItems[mid]) < minTime) low = mid + 1 else high = mid
        }
        if (low >= sortedItems.size) return emptyList()
        val res = ArrayList<T>()
        for (i in low until sortedItems.size) {
            val item = sortedItems[i]
            val t = timeOf(item)
            if (t > maxTime) break
            res.add(item)
        }
        return res
    }

    private fun findRefundCandidatesIndexed(
        refund: ParsedImportRow,
        platform: AutomationPlatform?,
        index: RefundLookupIndex,
        allowHeuristicPromotion: Boolean = true,
    ): List<RefundCandidate> {
        val exactIdMatches = ArrayList<RefundCandidate>()
        val tradeHint = refund.originalTradeIdHint?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveHintKind = if (tradeHint != null) {
            refund.originalTradeIdHintKind ?: if (
                tradeHint == refund.merchantOrderNo &&
                tradeHint != ImportOperationKeys.alipayRefundOriginFromTradeId(refund.officialTradeId)
            ) {
                OriginalTradeHintKind.MERCHANT_ORDER_NO
            } else {
                OriginalTradeHintKind.PLATFORM_TRADE_ID
            }
        } else {
            null
        }
        if (tradeHint != null && effectiveHintKind != null) {
            when (effectiveHintKind) {
                OriginalTradeHintKind.PLATFORM_TRADE_ID -> {
                    index.batchByOfficialTradeId[tradeHint].orEmpty().forEach { src ->
                        exactIdMatches.add(
                            RefundCandidate(src.target, "官方单号匹配", highConfidence = true, exactIdentityMatch = true),
                        )
                    }
                    platform?.let { plat ->
                        val platKey = plat.id.uppercase() to tradeHint
                        index.dbByPlatformTradeId[platKey].orEmpty().forEach { dbSrc ->
                            exactIdMatches.add(
                                RefundCandidate(dbSrc.target, "官方单号匹配（已入账）", highConfidence = true, exactIdentityMatch = true),
                            )
                        }
                        index.dbByRecognitionTradeId[platKey].orEmpty().forEach { dbSrc ->
                            exactIdMatches.add(
                                RefundCandidate(dbSrc.target, "官方单号匹配（自动记账）", highConfidence = true, exactIdentityMatch = true),
                            )
                        }
                    }
                }
                OriginalTradeHintKind.MERCHANT_ORDER_NO -> {
                    index.batchByMerchantOrderNo[tradeHint].orEmpty().forEach { src ->
                        exactIdMatches.add(
                            RefundCandidate(src.target, "商户单号匹配", highConfidence = true, exactIdentityMatch = true),
                        )
                    }
                    platform?.let { plat ->
                        val platKey = plat.id.uppercase() to tradeHint
                        index.dbByPlatformMerchantOrder[platKey].orEmpty().forEach { dbSrc ->
                            exactIdMatches.add(
                                RefundCandidate(dbSrc.target, "商户单号匹配（已入账）", highConfidence = true, exactIdentityMatch = true),
                            )
                        }
                        index.dbByRecognitionMerchantOrder[platKey].orEmpty().forEach { dbSrc ->
                            exactIdMatches.add(
                                RefundCandidate(dbSrc.target, "商户单号匹配（自动记账）", highConfidence = true, exactIdentityMatch = true),
                            )
                        }
                    }
                }
            }
        }

        val refundMerchantLower = refund.merchant?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)
        val exactSameMerchant = ArrayList<RefundCandidate>()
        val conflictingIdCandidates = ArrayList<RefundCandidate>()
        val partialSameMerchant = ArrayList<RefundCandidate>()

        if (refundMerchantLower != null) {
            val minAt = if (refund.occurredAt >= Long.MIN_VALUE + REFUND_LOOKBACK_MS) refund.occurredAt - REFUND_LOOKBACK_MS else Long.MIN_VALUE
            val batchWindow = sliceByOccurredAtRange(
                index.batchByMerchantLower[refundMerchantLower].orEmpty(),
                minAt,
                refund.occurredAt,
            ) { it.target.occurredAt }
            for (src in batchWindow) {
                val amt = src.target.amountMinor
                val batchPlatformId = src.officialTradeId?.trim()?.takeIf { it.isNotEmpty() }
                val batchMerchantId = src.merchantOrderNo?.trim()?.takeIf { it.isNotEmpty() }
                val hasConflictingId = if (tradeHint == null || effectiveHintKind == null) {
                    false
                } else {
                    when (effectiveHintKind) {
                        OriginalTradeHintKind.PLATFORM_TRADE_ID ->
                            (batchPlatformId != null && batchPlatformId != tradeHint) ||
                                (batchMerchantId == tradeHint && batchPlatformId != tradeHint)
                        OriginalTradeHintKind.MERCHANT_ORDER_NO ->
                            (batchMerchantId != null && batchMerchantId != tradeHint) ||
                                (batchPlatformId == tradeHint && batchMerchantId != tradeHint)
                    }
                }
                if (amt == refund.amountMinor) {
                    if (hasConflictingId) {
                        conflictingIdCandidates.add(
                            RefundCandidate(src.target, "本批同商户同金额（单号不同，需人工确认）", highConfidence = false),
                        )
                    } else {
                        exactSameMerchant.add(RefundCandidate(src.target, "本批同商户全额匹配", highConfidence = false))
                    }
                } else if (amt > refund.amountMinor) {
                    val reason = if (hasConflictingId) "本批同商户消费（单号不同）" else "本批同商户消费"
                    partialSameMerchant.add(RefundCandidate(src.target, reason, highConfidence = false))
                }
            }

            val dbWindow = sliceByOccurredAtRange(
                index.dbByMerchantLower[refundMerchantLower].orEmpty(),
                minAt,
                refund.occurredAt,
            ) { it.target.occurredAt }
            for (dbSrc in dbWindow) {
                val amt = dbSrc.target.amountMinor
                val samePlatformPlatformIds: List<String>
                val samePlatformMerchantIds: List<String>
                val samePlatformUntypedIds: List<String>
                val hasOtherPlatformIdentity: Boolean
                if (platform != null) {
                    val platNs = platform.id.uppercase()
                    samePlatformPlatformIds = dbSrc.knownPlatformTradeIds.filter { it.first == platNs }.map { it.second }
                    samePlatformMerchantIds = dbSrc.knownMerchantOrderNos.filter { it.first == platNs }.map { it.second }
                    samePlatformUntypedIds = dbSrc.knownUntypedTradeIds.filter { it.first == platNs }.map { it.second }
                    hasOtherPlatformIdentity = dbSrc.knownPlatformTradeIds.any { it.first != platNs } ||
                        dbSrc.knownMerchantOrderNos.any { it.first != platNs } ||
                        dbSrc.knownUntypedTradeIds.any { it.first != platNs }
                } else {
                    samePlatformPlatformIds = dbSrc.knownPlatformTradeIds.map { it.second }
                    samePlatformMerchantIds = dbSrc.knownMerchantOrderNos.map { it.second }
                    samePlatformUntypedIds = dbSrc.knownUntypedTradeIds.map { it.second }
                    hasOtherPlatformIdentity = false
                }
                val hasOnlyUntypedSamePlatformId = samePlatformUntypedIds.isNotEmpty() &&
                    samePlatformPlatformIds.isEmpty() &&
                    samePlatformMerchantIds.isEmpty()
                val hasConflictingSamePlatformId = if (tradeHint == null || effectiveHintKind == null) {
                    hasOnlyUntypedSamePlatformId
                } else {
                    when (effectiveHintKind) {
                        OriginalTradeHintKind.PLATFORM_TRADE_ID ->
                            (samePlatformPlatformIds.isNotEmpty() && tradeHint !in samePlatformPlatformIds) ||
                                (tradeHint in samePlatformMerchantIds && tradeHint !in samePlatformPlatformIds) ||
                                (samePlatformUntypedIds.isNotEmpty() && tradeHint !in samePlatformPlatformIds)
                        OriginalTradeHintKind.MERCHANT_ORDER_NO ->
                            (samePlatformMerchantIds.isNotEmpty() && tradeHint !in samePlatformMerchantIds) ||
                                (tradeHint in samePlatformPlatformIds && tradeHint !in samePlatformMerchantIds) ||
                                (samePlatformUntypedIds.isNotEmpty() && tradeHint !in samePlatformMerchantIds)
                    }
                }
                val hasConflictingPlatform = samePlatformPlatformIds.isEmpty() &&
                    samePlatformMerchantIds.isEmpty() &&
                    samePlatformUntypedIds.isEmpty() &&
                    hasOtherPlatformIdentity
                val hasConflictingId = hasConflictingSamePlatformId || hasConflictingPlatform
                if (amt == refund.amountMinor) {
                    if (hasConflictingId) {
                        val reason = when {
                            hasConflictingPlatform -> "账本同商户同金额（来源平台不同，需人工确认）"
                            hasOnlyUntypedSamePlatformId && tradeHint == null -> "账本同商户同金额（自动记账单号类型未知，需人工确认）"
                            else -> "账本同商户同金额（单号不同，需人工确认）"
                        }
                        conflictingIdCandidates.add(
                            RefundCandidate(dbSrc.target, reason, highConfidence = false),
                        )
                    } else {
                        exactSameMerchant.add(RefundCandidate(dbSrc.target, "账本同商户全额匹配", highConfidence = false))
                    }
                } else if (amt > refund.amountMinor) {
                    val reason = when {
                        hasConflictingPlatform -> "账本同商户消费（来源平台不同）"
                        hasOnlyUntypedSamePlatformId && tradeHint == null -> "账本同商户消费（自动记账单号类型未知）"
                        hasConflictingSamePlatformId -> "账本同商户消费（单号不同）"
                        else -> "账本同商户消费"
                    }
                    partialSameMerchant.add(RefundCandidate(dbSrc.target, reason, highConfidence = false))
                }
            }
        }

        val promotedExactMerchant = if (
            allowHeuristicPromotion &&
            exactIdMatches.isEmpty() &&
            conflictingIdCandidates.isEmpty() &&
            exactSameMerchant.size == 1
        ) {
            listOf(exactSameMerchant.single().copy(highConfidence = true))
        } else {
            exactSameMerchant
        }

        val ordered = (exactIdMatches + promotedExactMerchant + conflictingIdCandidates + partialSameMerchant).sortedWith(
            compareByDescending<RefundCandidate> { it.exactIdentityMatch }
                .thenByDescending { it.highConfidence }
                .thenBy { abs(refund.occurredAt - it.target.occurredAt) },
        )
        return ordered.distinctBy {
            when (val target = it.target) {
                is RefundTarget.BatchRow -> "B:${target.rowIndex}"
                is RefundTarget.ExistingExpense -> "D:${target.transactionId}"
            }
        }.take(MAX_REFUND_CANDIDATES)
    }

    internal fun selectAutoRefundTarget(candidates: List<RefundCandidate>): RefundTarget? {
        val exactMatches = candidates.filter { it.exactIdentityMatch }
        if (exactMatches.isNotEmpty()) {
            return if (exactMatches.size == 1) exactMatches.single().target else null
        }
        val highConfidenceMatches = candidates.filter { it.highConfidence }
        return if (highConfidenceMatches.size == 1) highConfidenceMatches.single().target else null
    }

    private fun collectMissingAccounts(rows: List<PlannedImportRow>): Map<String, MissingAccountEntry> {
        val groupedDates = LinkedHashMap<String, LocalDate>()
        val deviceZone = ZoneId.systemDefault()
        fun record(raw: String?, row: PlannedImportRow) {
            if (TableImportParsers.isCreditChannelHint(raw)) return
            val name = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val rowDate = Instant.ofEpochMilli(row.parsed.occurredAt).atZone(deviceZone).toLocalDate()
            val prev = groupedDates[name]
            if (prev == null || rowDate.isBefore(prev)) {
                groupedDates[name] = rowDate
            }
        }
        for (row in rows) {
            if (row.kind in setOf(ImportRowKind.PARSE_ERROR, ImportRowKind.FAILED_CLOSED, ImportRowKind.DUPLICATE_EXISTING, ImportRowKind.DUPLICATE_TRASH)) {
                continue
            }
            if (row.accountResolution == AccountResolution.Unresolved) {
                record(row.parsed.accountRaw, row)
            }
            if (row.type == "TRANSFER" && row.targetAccountResolution == AccountResolution.Unresolved) {
                record(row.parsed.targetAccountRaw, row)
            }
        }
        return groupedDates.mapValues { (name, earliestDate) ->
            MissingAccountEntry(
                rawName = name,
                inferredType = inferAssetAccountType(name),
                earliestDate = earliestDate,
                resolution = AccountResolution.Unresolved,
            )
        }
    }

    private fun collectMissingCategories(rows: List<PlannedImportRow>): Map<MissingCategoryKey, MissingCategoryEntry> {
        val map = LinkedHashMap<MissingCategoryKey, MissingCategoryEntry>()
        for (row in rows) {
            if (row.kind in setOf(ImportRowKind.PARSE_ERROR, ImportRowKind.FAILED_CLOSED, ImportRowKind.DUPLICATE_EXISTING, ImportRowKind.DUPLICATE_TRASH)) {
                continue
            }
            val dir = row.type
            if (dir !in setOf("EXPENSE", "INCOME")) continue
            if (row.categoryResolution != CategoryResolution.Uncategorized) continue
            val major = row.parsed.majorCategoryRaw?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val minor = row.parsed.minorCategoryRaw?.trim().orEmpty()
            val key = MissingCategoryKey(dir, major, minor)
            if (!map.containsKey(key)) {
                map[key] = MissingCategoryEntry(key = key, resolution = CategoryResolution.Uncategorized)
            }
        }
        return map
    }

    internal fun inferAssetAccountType(rawName: String): String {
        val text = rawName.trim()
        return when {
            text.contains("现金") -> "CASH"
            text.contains("银行") || text.contains("储蓄卡") || text.contains("借记卡") -> "BANK"
            text.contains("零钱") || text.contains("微信") || text.contains("支付宝") || text.contains("余额宝") || text.contains("钱包") -> "WALLET"
            text.contains("美团") || text.contains("抖音") || text.contains("拼多多") || text.contains("淘宝") || text.contains("京东") -> "PLATFORM"
            else -> "OTHER"
        }
    }

    fun applyGlobalRefundMode(plan: ImportPlan, mode: RefundHandlingMode): ImportPlan {
        val updatedRows = plan.rows.map { row ->
            if (!row.isRefundRow() || row.selectionLocked) row
            else {
                val preserveManualSelection =
                    row.kind == ImportRowKind.CREDIT_CHANNEL ||
                        row.kind == ImportRowKind.SUSPECTED_DUPLICATE ||
                        row.manualSelectionOverride
                when (mode) {
                    RefundHandlingMode.SKIP -> row.copy(
                        refundMode = mode,
                        selected = false,
                        selectedBeforeSkip = row.selectedBeforeSkip ?: row.selected,
                    )
                    RefundHandlingMode.LINK_EXPENSE -> {
                        val defaultTarget = if (row.manualRefundTargetOverride) {
                            row.refundTarget
                        } else {
                            row.refundTarget ?: selectAutoRefundTarget(row.refundCandidates)
                        }
                        val baseSelected = row.selectedBeforeSkip ?: row.selected
                        val nextSelected = if (preserveManualSelection) baseSelected else true
                        row.copy(
                            refundMode = mode,
                            refundTarget = defaultTarget,
                            selected = nextSelected,
                            selectedBeforeSkip = null,
                        )
                    }
                    RefundHandlingMode.AS_INCOME, RefundHandlingMode.PENDING_REFUND -> {
                        val baseSelected = row.selectedBeforeSkip ?: row.selected
                        val nextSelected = if (preserveManualSelection) baseSelected else true
                        row.copy(
                            refundMode = mode,
                            selected = nextSelected,
                            selectedBeforeSkip = null,
                        )
                    }
                }
            }
        }
        return plan.copy(globalRefundMode = mode, rows = updatedRows)
    }

    fun updateRow(
        plan: ImportPlan,
        rowIndex: Int,
        transform: (PlannedImportRow) -> PlannedImportRow,
    ): ImportPlan {
        val updated = plan.rows.map { row ->
            if (row.parsed.rowIndex == rowIndex && !row.selectionLocked) {
                val transformed = transform(row)
                val selectionChanged = transformed.selected != row.selected ||
                    (transformed.manualSelectionOverride && !row.manualSelectionOverride) ||
                    (transformed.isRefundRow() && transformed.refundMode != row.refundMode)
                if (selectionChanged) {
                    transformed.copy(selectedBeforeSkip = null)
                } else {
                    transformed
                }
            } else {
                row
            }
        }
        return plan.copy(rows = updated)
    }

    fun setMissingAccountMapping(
        plan: ImportPlan,
        rawName: String,
        resolution: AccountResolution,
    ): ImportPlan {
        val entry = plan.missingAccounts[rawName] ?: return plan
        val previousRes = entry.resolution
        val nextMap = plan.missingAccounts.toMutableMap().apply {
            this[rawName] = entry.copy(resolution = resolution)
        }
        val nextRows = plan.rows.map { row ->
            var changed = row
            val primaryMatchesRaw = row.parsed.accountRaw?.trim() == rawName &&
                (row.accountResolution == AccountResolution.Unresolved || row.accountResolution == previousRes)
            val primaryFollowsCreateNew = previousRes is AccountResolution.CreateNew &&
                row.accountResolution == previousRes
            if (!TableImportParsers.isCreditChannelHint(row.parsed.accountRaw) &&
                (primaryMatchesRaw || primaryFollowsCreateNew)
            ) {
                changed = changed.copy(accountResolution = resolution)
            }
            val isTransferRow = row.type == "TRANSFER" || row.effectiveType() == "TRANSFER"
            val targetMatchesRaw = row.parsed.targetAccountRaw?.trim() == rawName &&
                (row.targetAccountResolution == AccountResolution.Unresolved || row.targetAccountResolution == previousRes)
            val targetFollowsCreateNew = previousRes is AccountResolution.CreateNew &&
                row.targetAccountResolution == previousRes
            if (isTransferRow &&
                !TableImportParsers.isCreditChannelHint(row.parsed.targetAccountRaw) &&
                (targetMatchesRaw || targetFollowsCreateNew)
            ) {
                changed = changed.copy(targetAccountResolution = resolution)
            }
            changed
        }
        return plan.copy(rows = nextRows, missingAccounts = nextMap)
    }

    fun createAllMissingAccounts(plan: ImportPlan): ImportPlan {
        var current = plan
        for ((rawName, entry) in plan.missingAccounts) {
            if (entry.resolution == AccountResolution.Unresolved) {
                current = setMissingAccountMapping(
                    current,
                    rawName,
                    AccountResolution.CreateNew(
                        name = rawName,
                        accountType = entry.inferredType,
                        openingDate = entry.earliestDate,
                        openingMinor = 0L,
                    ),
                )
            }
        }
        return current
    }

    fun setMissingCategoryMapping(
        plan: ImportPlan,
        key: MissingCategoryKey,
        resolution: CategoryResolution,
    ): ImportPlan {
        val entry = plan.missingCategories[key] ?: return plan
        val previousRes = entry.resolution
        val nextMap = plan.missingCategories.toMutableMap().apply {
            this[key] = entry.copy(resolution = resolution)
        }
        val nextRows = plan.rows.map { row ->
            val rowMajor = row.parsed.majorCategoryRaw?.trim().orEmpty()
            val rowMinor = row.parsed.minorCategoryRaw?.trim().orEmpty()
            if (row.type == key.direction &&
                rowMajor == key.majorName &&
                rowMinor == key.minorName &&
                (row.categoryResolution == CategoryResolution.Uncategorized || row.categoryResolution == previousRes)
            ) {
                row.copy(categoryResolution = resolution)
            } else {
                row
            }
        }
        return plan.copy(rows = nextRows, missingCategories = nextMap)
    }

    fun createAllMissingCategories(plan: ImportPlan): ImportPlan {
        var current = plan
        for ((key, entry) in plan.missingCategories) {
            if (entry.resolution == CategoryResolution.Uncategorized) {
                val res = if (key.minorName.isBlank()) {
                    CategoryResolution.CreateNew(direction = key.direction, parentName = null, name = key.majorName)
                } else {
                    CategoryResolution.CreateNew(direction = key.direction, parentName = key.majorName, name = key.minorName)
                }
                current = setMissingCategoryMapping(current, key, res)
            }
        }
        return current
    }

    fun computeOpeningRequirements(
        plan: ImportPlan,
        accounts: List<Account>,
    ): List<ImportOpeningRequirement> {
        val accountsById = accounts.associateBy { it.id }
        val earliestByExistingId = HashMap<Long, Long>()
        fun record(res: AccountResolution, occurredAt: Long) {
            if (res is AccountResolution.Existing) {
                val prev = earliestByExistingId[res.accountId]
                if (prev == null || occurredAt < prev) {
                    earliestByExistingId[res.accountId] = occurredAt
                }
            }
        }
        for (row in plan.rows) {
            if (!row.selected) continue
            record(row.accountResolution, row.parsed.occurredAt)
            if (row.effectiveType() == "TRANSFER") {
                record(row.targetAccountResolution, row.parsed.occurredAt)
            }
        }
        return earliestByExistingId.entries.mapNotNull { (accountId, earliestAt) ->
            val acc = accountsById[accountId] ?: return@mapNotNull null
            if (earliestAt < acc.openingAt) {
                val earliestLocal = Instant.ofEpochMilli(earliestAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                val oldOpeningLocal = Instant.ofEpochMilli(acc.openingAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                val oldOpeningMidnight = oldOpeningLocal.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                val maxDate = if (acc.openingAt > oldOpeningMidnight) {
                    minOf(earliestLocal, oldOpeningLocal)
                } else {
                    minOf(earliestLocal, oldOpeningLocal.minusDays(1))
                }
                ImportOpeningRequirement(
                    account = acc,
                    earliestOccurredAt = earliestAt,
                    minAllowedDate = LocalDate.of(1900, 1, 1),
                    maxAllowedDate = maxDate,
                )
            } else {
                null
            }
        }.sortedBy { it.account.id }
    }

    fun computeValidationBlockers(
        plan: ImportPlan,
        existingAccounts: List<Account> = emptyList(),
    ): List<String> {
        val blockers = ArrayList<String>()
        val selected = plan.rows.filter { it.selected }
        if (selected.isEmpty()) {
            blockers.add("请至少勾选 1 笔要导入的账单")
            return blockers
        }
        val selectedByIndex = selected.associateBy { it.parsed.rowIndex }
        var missingAccountCount = 0
        var missingCategoryCount = 0
        var missingTargetAccountCount = 0
        var sameTransferAccountCount = 0
        var creditUnresolvedCount = 0
        var unlinkedMissingBatchTarget = 0
        var invalidNewAccountOpening = 0
        var invalidAmountCount = 0
        var parseErrorCount = 0
        val newAccountsByNameKey = LinkedHashMap<String, MutableList<AccountResolution.CreateNew>>()

        for (row in selected) {
            val line = row.parsed.sourceRowNumber
            if (row.kind == ImportRowKind.PARSE_ERROR || row.parsed.rawKind == ImportRowKind.PARSE_ERROR) {
                parseErrorCount++
            }
            val eff = row.effectiveType()
            if (eff == "ADJUSTMENT") {
                if (row.parsed.amountMinor == 0L) invalidAmountCount++
            } else if (row.parsed.amountMinor <= 0L) {
                invalidAmountCount++
            }

            if (TableImportParsers.isCreditChannelHint(row.parsed.accountRaw) && row.accountResolution !is AccountResolution.Existing) {
                creditUnresolvedCount++
            } else if (row.accountResolution == AccountResolution.Unresolved) {
                missingAccountCount++
            } else if (row.accountResolution is AccountResolution.CreateNew) {
                newAccountsByNameKey.getOrPut(row.accountResolution.name.trim().lowercase(Locale.ROOT)) { ArrayList() }
                    .add(row.accountResolution)
                val openAt = row.accountResolution.openingDate
                    .atStartOfDay(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
                if (openAt > row.parsed.occurredAt) invalidNewAccountOpening++
            }

            if (eff in setOf("EXPENSE", "INCOME") && !row.isRefundRow() && row.categoryResolution == CategoryResolution.Uncategorized) {
                missingCategoryCount++
            }
            if (eff == "TRANSFER") {
                val targetRes = row.targetAccountResolution
                if (TableImportParsers.isCreditChannelHint(row.parsed.targetAccountRaw) && targetRes !is AccountResolution.Existing) {
                    creditUnresolvedCount++
                } else if (targetRes == AccountResolution.Unresolved) {
                    missingTargetAccountCount++
                } else {
                    if (targetRes is AccountResolution.CreateNew) {
                        newAccountsByNameKey.getOrPut(targetRes.name.trim().lowercase(Locale.ROOT)) { ArrayList() }
                            .add(targetRes)
                        val openAt = targetRes.openingDate
                            .atStartOfDay(ZoneId.systemDefault())
                            .toInstant()
                            .toEpochMilli()
                        if (openAt > row.parsed.occurredAt) invalidNewAccountOpening++
                    }
                    if (isSameAccountResolution(row.accountResolution, targetRes)) {
                        sameTransferAccountCount++
                    }
                }
            }

            if (row.isRefundRow() && row.refundMode == RefundHandlingMode.LINK_EXPENSE) {
                val target = row.refundTarget
                if (target is RefundTarget.BatchRow) {
                    val targetRow = selectedByIndex[target.rowIndex]
                    if (targetRow == null || targetRow.effectiveType() != "EXPENSE") {
                        unlinkedMissingBatchTarget++
                        blockers.add("第 $line 行退款关联了当前未勾选或非支出类型的第 ${target.rowIndex + 1} 笔账单")
                    }
                }
            }
        }

        for ((_, configs) in newAccountsByNameKey) {
            val cleanName = configs.first().name.trim()
            if (cleanName.isEmpty()) {
                blockers.add("新建账户名称不能为空")
                continue
            }
            val normalizedConfigs = configs.map {
                Triple(it.accountType, it.openingDate, it.openingMinor)
            }.distinct()
            if (normalizedConfigs.size > 1) {
                blockers.add("新建账户「$cleanName」存在冲突配置，请统一账户类型、期初日期与余额")
            }
            val existingMatch = existingAccounts.firstOrNull {
                it.name.trim().equals(cleanName, ignoreCase = true)
            }
            if (existingMatch != null) {
                if (existingMatch.archived) {
                    blockers.add("新建账户「$cleanName」与已停用账户重名，请修改新账户名称或先恢复原停用账户")
                } else {
                    blockers.add("新建账户「$cleanName」与已有账户重名，请在映射中选择映射到已有账户或修改名称")
                }
            }
        }

        if (parseErrorCount > 0) {
            blockers.add("有 $parseErrorCount 笔解析失败或非人民币账单，不可导入")
        }
        if (invalidAmountCount > 0) {
            blockers.add("有 $invalidAmountCount 笔账单的类型与金额符号不匹配（仅余额调整支持负数）")
        }
        if (creditUnresolvedCount > 0) {
            blockers.add("有 $creditUnresolvedCount 笔信用渠道交易已勾选但尚未改选已有资产账户")
        }
        if (missingAccountCount > 0) {
            blockers.add("有 $missingAccountCount 笔已勾选账单尚未指定或映射账户")
        }
        if (missingCategoryCount > 0) {
            blockers.add("有 $missingCategoryCount 笔已勾选收支尚未指定或映射分类")
        }
        if (missingTargetAccountCount > 0) {
            blockers.add("有 $missingTargetAccountCount 笔转账尚未指定转入账户")
        }
        if (sameTransferAccountCount > 0) {
            blockers.add("有 $sameTransferAccountCount 笔转账的转出与转入账户相同")
        }
        if (invalidNewAccountOpening > 0) {
            blockers.add("新建账户的期初日期晚于对应账单时间，请将期初日期调早")
        }
        if (unlinkedMissingBatchTarget > 0 && blockers.none { it.contains("未勾选") }) {
            blockers.add("部分退款关联了未勾选的原消费")
        }
        computeAlipayCrossAliasBatchBlocker(plan)?.let(blockers::add)
        return blockers
    }

    internal fun computeAlipayCrossAliasBatchBlocker(plan: ImportPlan): String? {
        if (plan.format.platform != AutomationPlatform.ALIPAY) return null
        val seenByTrade = HashMap<String, MutableList<Pair<Long, Long>>>()
        val seenByOrigin = HashMap<String, MutableList<Pair<Long, Long>>>()
        for (row in plan.rows) {
            if (!row.selected || !row.isRefundRow()) continue
            val tradeId = row.parsed.officialTradeId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val alipayOrigin = ImportOperationKeys.alipayRefundOriginFromTradeId(tradeId)
            val crossMatches = alipayOrigin?.let { seenByTrade[it] }.orEmpty() + seenByOrigin[tradeId].orEmpty()
            if (crossMatches.any { (amt, at) ->
                    amt == row.parsed.amountMinor && abs(at - row.parsed.occurredAt) <= 60_000L
                }
            ) {
                return "同批重复勾选了同一笔支付宝退款的原交易单号与退款单号行，请仅保留其中一行"
            }
            seenByTrade.getOrPut(tradeId) { ArrayList() }.add(row.parsed.amountMinor to row.parsed.occurredAt)
            if (alipayOrigin != null) {
                seenByOrigin.getOrPut(alipayOrigin) { ArrayList() }.add(row.parsed.amountMinor to row.parsed.occurredAt)
            }
        }
        return null
    }

    private fun isSameAccountResolution(a: AccountResolution, b: AccountResolution): Boolean = when {
        a is AccountResolution.Existing && b is AccountResolution.Existing -> a.accountId == b.accountId
        a is AccountResolution.CreateNew && b is AccountResolution.CreateNew ->
            a.name.trim().equals(b.name.trim(), ignoreCase = true)
        else -> false
    }

    fun computeSummary(plan: ImportPlan): ImportPlanSummary {
        var selectedCount = 0
        var expenseCount = 0
        var incomeCount = 0
        var transferCount = 0
        var refundCount = 0
        var otherCount = 0
        var skippedCount = 0
        var attentionCount = 0
        var duplicateCount = 0
        var linkedRefundCount = 0
        var expenseSum: Long? = 0L
        var incomeSum: Long? = 0L
        var transferSum: Long? = 0L
        var refundSum: Long? = 0L

        fun safeAdd(acc: Long?, delta: Long): Long? =
            acc?.let { try { Money.add(it, delta) } catch (_: ArithmeticException) { null } }

        for (row in plan.rows) {
            when (row.kind) {
                ImportRowKind.DUPLICATE_EXISTING, ImportRowKind.DUPLICATE_TRASH -> duplicateCount++
                ImportRowKind.CREDIT_CHANNEL, ImportRowKind.NEUTRAL, ImportRowKind.SUSPECTED_DUPLICATE, ImportRowKind.PARSE_ERROR ->
                    attentionCount++
                ImportRowKind.REFUND -> if (row.refundMode == RefundHandlingMode.LINK_EXPENSE && row.refundTarget == null) attentionCount++
                else -> Unit
            }
            if (!row.selected) {
                skippedCount++
                continue
            }
            selectedCount++
            val t = row.effectiveType()
            when (t) {
                "EXPENSE" -> {
                    expenseCount++
                    expenseSum = safeAdd(expenseSum, row.parsed.amountMinor)
                }
                "INCOME" -> {
                    incomeCount++
                    incomeSum = safeAdd(incomeSum, row.parsed.amountMinor)
                }
                "TRANSFER" -> {
                    transferCount++
                    transferSum = safeAdd(transferSum, row.parsed.amountMinor)
                }
                "REFUND" -> {
                    refundCount++
                    refundSum = safeAdd(refundSum, row.parsed.amountMinor)
                    if (row.refundMode == RefundHandlingMode.LINK_EXPENSE && row.refundTarget != null) {
                        linkedRefundCount++
                    }
                }
                else -> otherCount++
            }
        }

        return ImportPlanSummary(
            totalRows = plan.rows.size,
            selectedCount = selectedCount,
            expenseCount = expenseCount,
            incomeCount = incomeCount,
            transferCount = transferCount,
            refundCount = refundCount,
            otherCount = otherCount,
            skippedCount = skippedCount,
            attentionCount = attentionCount,
            duplicateCount = duplicateCount,
            expenseTotalMinor = expenseSum,
            incomeTotalMinor = incomeSum,
            transferTotalMinor = transferSum,
            refundTotalMinor = refundSum,
            linkedRefundCount = linkedRefundCount,
        )
    }

    private fun localDate(epochMs: Long, utcOffsetMin: Int): LocalDate =
        Instant.ofEpochMilli(epochMs).atOffset(ZoneOffset.ofTotalSeconds(utcOffsetMin * 60)).toLocalDate()
}
