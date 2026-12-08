package dev.count.ledger.spreadsheet

import androidx.room.withTransaction
import dev.count.ledger.backup.LedgerWriteGate
import dev.count.ledger.core.Money
import dev.count.ledger.data.Account
import dev.count.ledger.data.AccountEntry
import dev.count.ledger.data.BusinessTransaction
import dev.count.ledger.data.Category
import dev.count.ledger.data.ConsumptionAllocation
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.LedgerDatabase
import dev.count.ledger.data.OpeningConfirmation
import dev.count.ledger.data.RecognitionRepository
import dev.count.ledger.data.Tag
import dev.count.ledger.data.TradeIdentityState
import dev.count.ledger.data.TransactionTag
import dev.count.ledger.data.normalizeExclusionFlags
import java.time.ZoneId
import kotlin.math.abs

object TableImportCommitter {
    private val validTransactionTypes = setOf(
        "EXPENSE", "INCOME", "TRANSFER", "ADJUSTMENT",
        "REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT",
    )

    suspend fun commit(
        database: LedgerDatabase,
        writeGate: LedgerWriteGate?,
        plan: ImportPlan,
        openingConfirmations: Map<Long, OpeningConfirmation> = emptyMap(),
    ): ImportCommitResult {
        val work: suspend () -> ImportCommitResult = {
            commitInTransaction(database, plan, openingConfirmations)
        }
        return if (writeGate != null) {
            writeGate.withWriteAccess(work)
        } else {
            work()
        }
    }

    private suspend fun commitInTransaction(
        database: LedgerDatabase,
        plan: ImportPlan,
        openingConfirmations: Map<Long, OpeningConfirmation>,
    ): ImportCommitResult = database.withTransaction {
        val ledgerDao = database.ledger()
        val foundationDao = database.foundation()
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()

        val selectedRows = plan.rows.filter { it.selected }
        val existingAccountsList = ledgerDao.allBalanceSources().map { it.row.checked() }
        val blockers = TableImportPlanner.computeValidationBlockers(plan, existingAccountsList)
        if (blockers.isNotEmpty()) {
            val alipayAliasBlocker = TableImportPlanner.computeAlipayCrossAliasBatchBlocker(plan)
            if (alipayAliasBlocker != null && blockers.singleOrNull() == alipayAliasBlocker) {
                throw IllegalStateException(alipayAliasBlocker)
            }
            require(false) { blockers.first() }
        }
        val existingAccounts = existingAccountsList.associateBy { it.id }
        val existingCategories = foundationDao.allCategoriesList().toMutableList()
        val existingTags = foundationDao.allTagsList().associateBy { it.name.trim() }.toMutableMap()
        val preExistingRefundOpsByTrade = HashMap<Pair<String, String>, MutableList<dev.count.ledger.data.OperationKeyState>>()
        val preExistingRefundOpsByMerchantOrder = HashMap<Pair<String, String>, MutableList<dev.count.ledger.data.OperationKeyState>>()
        val preExistingAlipayOriginRefundOps = HashMap<String, MutableList<dev.count.ledger.data.OperationKeyState>>()
        for (opState in ledgerDao.allOperationKeyStates().map { it.checked() }) {
            val parsedKey = ImportOperationKeys.parsePlatformRefundKey(opState.operationKey) ?: continue
            val ns = parsedKey.namespace.uppercase()
            val opTradeId = parsedKey.tradeId
            if (opTradeId != null) {
                preExistingRefundOpsByTrade
                    .getOrPut(ns to opTradeId) { ArrayList() }
                    .add(opState)
                if (ns == "ALIPAY") {
                    ImportOperationKeys.alipayRefundOriginFromTradeId(opTradeId)?.let { origin ->
                        preExistingAlipayOriginRefundOps.getOrPut(origin) { ArrayList() }.add(opState)
                    }
                }
            }
            val opMerchantOrderNo = parsedKey.merchantOrderNo
            if (opMerchantOrderNo != null) {
                preExistingRefundOpsByMerchantOrder
                    .getOrPut(ns to opMerchantOrderNo) { ArrayList() }
                    .add(opState)
            }
        }
        val batchNonSuspectedRefundsByTrade = HashMap<Pair<String, String>, MutableList<Pair<Long, Long>>>()
        val batchNonSuspectedRefundsByMerchant = HashMap<Pair<String, String>, MutableList<Triple<String?, Long, Long>>>()
        val batchNonSuspectedAlipayOriginRefunds = HashMap<String, MutableList<Pair<Long, Long>>>()
        val batchAllAlipayRefundsByTrade = HashMap<String, MutableList<Pair<Long, Long>>>()
        val batchAllAlipayOriginRefunds = HashMap<String, MutableList<Pair<Long, Long>>>()
        val recognitionDao = database.recognition()
        val allIdentities = (
            recognitionDao.allTradeIdentities().map { it.checked() } +
                extractTaskPayloadTradeIdentities(recognitionDao.allRecognitionTaskPayloads().map { it.checked() })
            ).distinctBy {
            Triple(it.namespace.uppercase(), it.identityKind, it.identityValue) to
                Triple(it.transactionId, it.taskState, it.taskParsedJson)
        }
        val activeIdentitiesByKey = HashMap<Triple<String, String, String>, MutableList<TradeIdentityState>>()
        val activeAlipayOriginIdentities = HashMap<String, MutableList<TradeIdentityState>>()
        for (identity in allIdentities) {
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
        val trashedIdentityKeys = activeIdentitiesByKey.entries
            .filter { (_, list) -> list.any { it.transactionDeleted == true } }
            .mapTo(HashSet()) { it.key }
        val usedOpKeys = HashSet<String>()

        // Track created accounts & categories inside this transaction
        val createdAccountIdByKey = LinkedHashMap<String, Long>()
        var createdAccountCount = 0
        var createdCategoryCount = 0

        // Step A: Create new ASSET accounts (checking earliest occurredAt <= openingAt)
        val earliestForNewAccount = HashMap<String, Long>()
        val createNewAccountConfigs = LinkedHashMap<String, AccountResolution.CreateNew>()
        fun collectCreateAccount(res: AccountResolution, occurredAt: Long) {
            if (res is AccountResolution.CreateNew) {
                val key = res.name.trim().lowercase()
                val existingCfg = createNewAccountConfigs[key]
                if (existingCfg != null) {
                    require(
                        existingCfg.accountType == res.accountType &&
                            existingCfg.openingDate == res.openingDate &&
                            existingCfg.openingMinor == res.openingMinor,
                    ) { "新建账户「${res.name}」配置冲突" }
                } else {
                    createNewAccountConfigs[key] = res
                }
                val prev = earliestForNewAccount[key]
                if (prev == null || occurredAt < prev) {
                    earliestForNewAccount[key] = occurredAt
                }
            }
        }
        for (row in selectedRows) {
            collectCreateAccount(row.accountResolution, row.parsed.occurredAt)
            if (row.effectiveType() == "TRANSFER") {
                collectCreateAccount(row.targetAccountResolution, row.parsed.occurredAt)
            }
        }
        for ((key, cfg) in createNewAccountConfigs) {
            val cleanName = cfg.name.trim()
            require(cleanName.isNotEmpty()) { "新建账户名称不能为空" }
            require(!TableImportParsers.isCreditChannelHint(cleanName)) {
                "账户「$cleanName」含信用渠道关键词，第一版仅限在映射中选择已有资产账户"
            }
            require(cfg.accountType in FoundationRepository.accountTypes) { "第一版只支持资产账户" }
            val openingAt = cfg.openingDate.atStartOfDay(zone).toInstant().toEpochMilli()
            val earliestTxAt = earliestForNewAccount[key] ?: openingAt
            require(openingAt <= earliestTxAt) { "新建账户「$cleanName」期初日期不能晚于最早交易时间" }
            val existingMatch = existingAccounts.values.firstOrNull { it.name.trim().equals(cleanName, ignoreCase = true) }
            if (existingMatch != null) {
                if (existingMatch.archived) {
                    throw IllegalArgumentException("账户「$cleanName」与已停用账户重名，请修改新账户名称或先恢复原停用账户")
                } else {
                    throw IllegalArgumentException("账户「$cleanName」已存在，请在映射中选择映射到已有账户")
                }
            }
            val newId = foundationDao.insertAccount(
                Account(
                    name = cleanName,
                    accountType = cfg.accountType,
                    nature = "ASSET",
                    openingMinor = cfg.openingMinor,
                    openingAt = openingAt,
                    iconKey = defaultAccountIcon(cfg.accountType),
                    sortOrder = 0,
                ),
            )
            createdAccountIdByKey[key] = newId
            createdAccountCount++
        }

        suspend fun resolveAccountId(res: AccountResolution): Long = when (res) {
            AccountResolution.Unresolved -> error("存在未指定账户的已勾选账单")
            is AccountResolution.Existing -> {
                val acc = requireNotNull(existingAccounts[res.accountId]) { "账户「${res.accountName}」不存在" }
                require(acc.nature == "ASSET" && !acc.archived) { "账户「${acc.name}」已停用或非资产账户" }
                acc.id
            }
            is AccountResolution.CreateNew -> {
                val key = res.name.trim().lowercase()
                requireNotNull(createdAccountIdByKey[key]) { "新建账户「${res.name}」创建失败" }
            }
        }

        // Step B: Create new categories (max 2 levels, matching direction)
        suspend fun resolveCategoryId(res: CategoryResolution, expectedDirection: String): Long? {
            if (expectedDirection !in setOf("EXPENSE", "INCOME")) return null
            return when (res) {
                CategoryResolution.Uncategorized -> null
                is CategoryResolution.Existing -> {
                    val cat = requireNotNull(existingCategories.firstOrNull { it.id == res.categoryId }) {
                        "分类「${res.displayName}」不存在"
                    }
                    require(cat.direction == expectedDirection && !cat.archived) {
                        "分类「${cat.name}」已停用或方向不匹配"
                    }
                    cat.parentId?.let { parentId ->
                        val parent = requireNotNull(existingCategories.firstOrNull { it.id == parentId }) { "上级分类不存在" }
                        require(parent.parentId == null && parent.direction == expectedDirection && !parent.archived) {
                            "上级分类不可用"
                        }
                    }
                    cat.id
                }
                is CategoryResolution.CreateNew -> {
                    val cleanName = res.name.trim()
                    require(cleanName.isNotEmpty()) { "新建分类名称不能为空" }
                    require(res.direction == expectedDirection) { "新建分类方向与账单类型不匹配" }
                    val cleanParent = res.parentName?.trim()?.takeIf { it.isNotEmpty() }
                    if (cleanParent == null) {
                        val existing = existingCategories.firstOrNull {
                            it.direction == expectedDirection && it.parentId == null && !it.archived &&
                                it.name.trim().equals(cleanName, ignoreCase = true)
                        }
                        if (existing != null) return existing.id
                        val newCat = Category(
                            parentId = null,
                            direction = expectedDirection,
                            name = cleanName,
                            iconKey = defaultCategoryIcon(expectedDirection),
                        )
                        val newId = foundationDao.insertCategory(newCat)
                        existingCategories.add(newCat.copy(id = newId))
                        createdCategoryCount++
                        newId
                    } else {
                        val parent = existingCategories.firstOrNull {
                            it.direction == expectedDirection && it.parentId == null && !it.archived &&
                                it.name.trim().equals(cleanParent, ignoreCase = true)
                        } ?: run {
                            val p = Category(
                                parentId = null,
                                direction = expectedDirection,
                                name = cleanParent,
                                iconKey = defaultCategoryIcon(expectedDirection),
                            )
                            val pId = foundationDao.insertCategory(p)
                            val saved = p.copy(id = pId)
                            existingCategories.add(saved)
                            createdCategoryCount++
                            saved
                        }
                        val existingChild = existingCategories.firstOrNull {
                            it.direction == expectedDirection && it.parentId == parent.id && !it.archived &&
                                it.name.trim().equals(cleanName, ignoreCase = true)
                        }
                        if (existingChild != null) return existingChild.id
                        val child = Category(
                            parentId = parent.id,
                            direction = expectedDirection,
                            name = cleanName,
                            iconKey = defaultCategoryIcon(expectedDirection),
                        )
                        val cId = foundationDao.insertCategory(child)
                        existingCategories.add(child.copy(id = cId))
                        createdCategoryCount++
                        cId
                    }
                }
            }
        }

        // Step C: Scheme A opening moves for affected existing accounts
        val earliestForExisting = HashMap<Long, Long>()
        fun collectExistingOpening(res: AccountResolution, occurredAt: Long) {
            if (res is AccountResolution.Existing) {
                val prev = earliestForExisting[res.accountId]
                if (prev == null || occurredAt < prev) {
                    earliestForExisting[res.accountId] = occurredAt
                }
            }
        }
        for (row in selectedRows) {
            collectExistingOpening(row.accountResolution, row.parsed.occurredAt)
            if (row.effectiveType() == "TRANSFER") {
                collectExistingOpening(row.targetAccountResolution, row.parsed.occurredAt)
            }
        }
        val accountsRequiringMove = earliestForExisting.filter { (accId, earliest) ->
            val acc = requireNotNull(existingAccounts[accId]) { "账户不存在" }
            earliest < acc.openingAt
        }
        require(openingConfirmations.keys.all { it in accountsRequiringMove.keys }) { "期初确认包含无关账户" }
        for ((accId, earliest) in accountsRequiringMove) {
            val acc = requireNotNull(existingAccounts[accId]) { "账户不存在" }
            val conf = requireNotNull(openingConfirmations[accId]) { "账户「${acc.name}」存在早于期初的账单，请先确认前移期初" }
            require(conf.openingAt < acc.openingAt && conf.openingAt <= earliest) {
                "账户「${acc.name}」的新期初日期必须早于原期初且不晚于最早导入交易"
            }
            check(
                ledgerDao.moveOpening(
                    acc.id,
                    conf.expectedVersion,
                    Math.addExact(conf.expectedVersion, 1L),
                    conf.openingMinor,
                    conf.openingAt,
                ) == 1,
            ) { "账户「${acc.name}」已更新，请重新确认期初" }
        }

        // Step D: Ensure all tags exist
        val platformTag = if (plan.addPlatformSourceTag) plan.format.platform?.shortName else null
        suspend fun ensureTagId(rawName: String): Long? {
            val clean = rawName.trim().takeIf { it.isNotEmpty() } ?: return null
            existingTags[clean]?.let { return it.id }
            foundationDao.findTagByName(clean)?.let { found ->
                existingTags[clean] = found
                return found.id
            }
            val newId = foundationDao.insertTag(Tag(name = clean))
            existingTags[clean] = Tag(id = newId, name = clean)
            return newId
        }

        // Step E & F: Insert non-refunds first, then REFUND rows (supporting both BatchRow and ExistingExpense linking)
        val touchedAccountIds = LinkedHashSet<Long>()
        val batchRowToTxId = HashMap<Int, Long>()
        val affectedExpenseIdsForValidation = LinkedHashSet<Long>()
        var importedCount = 0
        var linkedRefundCount = 0

        suspend fun insertSingleRow(row: PlannedImportRow): Long {
            val type = row.effectiveType()
            require(type in validTransactionTypes) { "不支持的账单类型：$type" }
            if (TableImportParsers.isCreditChannelHint(row.parsed.accountRaw)) {
                require(row.accountResolution is AccountResolution.Existing) { "信用渠道交易必须改选已有资产账户" }
            }
            val accountId = resolveAccountId(row.accountResolution)
            touchedAccountIds.add(accountId)

            val targetAccountId = if (type == "TRANSFER") {
                if (TableImportParsers.isCreditChannelHint(row.parsed.targetAccountRaw)) {
                    require(row.targetAccountResolution is AccountResolution.Existing) { "信用渠道转入方必须改选已有资产账户" }
                }
                val toId = resolveAccountId(row.targetAccountResolution)
                require(toId != accountId) { "转账的转出与转入账户不能相同" }
                touchedAccountIds.add(toId)
                toId
            } else null

            val categoryId = resolveCategoryId(row.categoryResolution, type)
            val isRefundTrade = row.isRefundRow()
            val rowTradeId = row.parsed.officialTradeId
            val rowMerchantAlias = row.parsed.merchantOrderNo?.trim()?.takeIf { it.isNotEmpty() }
            val opKey = if (plan.format.platform != null && (rowTradeId != null || (isRefundTrade && rowMerchantAlias != null))) {
                val idKind = if (isRefundTrade) {
                    RecognitionRepository.IDENTITY_REFUND_TRADE_ID
                } else {
                    RecognitionRepository.IDENTITY_TRADE_ID
                }
                val platformNs = plan.format.platform.id.uppercase()
                if (isRefundTrade) {
                    val alipayOrigin = if (platformNs == "ALIPAY" && rowTradeId != null) {
                        ImportOperationKeys.alipayRefundOriginFromTradeId(rowTradeId)
                    } else {
                        null
                    }
                    val directIdentities = if (rowTradeId != null) {
                        activeIdentitiesByKey[Triple(platformNs, idKind, rowTradeId)].orEmpty()
                    } else {
                        emptyList()
                    }
                    val originIdentities = if (platformNs == "ALIPAY" && rowTradeId != null) {
                        alipayOrigin?.let {
                            activeIdentitiesByKey[Triple("ALIPAY", idKind, it)]
                        }.orEmpty() + activeAlipayOriginIdentities[rowTradeId].orEmpty()
                    } else {
                        emptyList()
                    }
                    val merchantAliasIdentities = if (rowMerchantAlias != null) {
                        activeIdentitiesByKey[
                            Triple(platformNs, RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, rowMerchantAlias),
                        ].orEmpty()
                    } else {
                        emptyList()
                    }
                    val blockingIdentities = (
                        directIdentities.filter { identity ->
                            val match = classifyRefundTradeIdentity(
                                identity = identity,
                                rowAmountMinor = row.parsed.amountMinor,
                                rowOccurredAt = row.parsed.occurredAt,
                                forceAliasSemantics = false,
                                rowOfficialTradeId = rowTradeId,
                            )
                            match == RefundIdentityMatch.PRIMARY_EXACT || match == RefundIdentityMatch.ALIAS_EXACT
                        } + (originIdentities + merchantAliasIdentities).distinct().filter { identity ->
                            val match = classifyRefundTradeIdentity(
                                identity = identity,
                                rowAmountMinor = row.parsed.amountMinor,
                                rowOccurredAt = row.parsed.occurredAt,
                                forceAliasSemantics = true,
                                rowOfficialTradeId = rowTradeId,
                            )
                            match == RefundIdentityMatch.PRIMARY_EXACT || match == RefundIdentityMatch.ALIAS_EXACT
                        }
                        ).distinct()
                    if (blockingIdentities.isNotEmpty()) {
                        val inTrash = blockingIdentities.all { it.transactionDeleted == true }
                        val msg = if (inTrash) {
                            "自动记账原单已在回收站中，请前往「设置 → 回收站」恢复（第 ${row.parsed.sourceRowNumber} 行）"
                        } else {
                            "官方单号已被自动记账记录（第 ${row.parsed.sourceRowNumber} 行）"
                        }
                        throw IllegalStateException(msg)
                    }
                    val directPreExisting = if (rowTradeId != null) {
                        preExistingRefundOpsByTrade[platformNs to rowTradeId].orEmpty()
                    } else {
                        emptyList()
                    }
                    val originPreExisting = if (platformNs == "ALIPAY" && rowTradeId != null) {
                        alipayOrigin?.let { preExistingRefundOpsByTrade["ALIPAY" to it] }.orEmpty() +
                            preExistingAlipayOriginRefundOps[rowTradeId].orEmpty()
                    } else {
                        emptyList()
                    }
                    val merchantPreExisting = if (rowMerchantAlias != null) {
                        preExistingRefundOpsByMerchantOrder[platformNs to rowMerchantAlias].orEmpty().filter { op ->
                            rowTradeId == null || ImportOperationKeys.parsePlatformRefundKey(op.operationKey)?.tradeId == null
                        }
                    } else {
                        emptyList()
                    }
                    val preExisting = (directPreExisting + originPreExisting + merchantPreExisting).distinctBy { it.id }
                    val matchesPreExisting = preExisting.any { op ->
                        val parsedKey = ImportOperationKeys.parsePlatformRefundKey(op.operationKey)
                        val evidenceAmount = parsedKey?.originalAmountMinor ?: op.settlementMinor
                        val evidenceOccurredAt = parsedKey?.originalOccurredAt ?: op.occurredAt
                        evidenceAmount == row.parsed.amountMinor &&
                            (evidenceOccurredAt == null || abs(evidenceOccurredAt - row.parsed.occurredAt) <= 60_000L)
                    }
                    val matchesBatchSibling = if (row.kind != ImportRowKind.SUSPECTED_DUPLICATE) {
                        val directBatch = if (rowTradeId != null) {
                            batchNonSuspectedRefundsByTrade[platformNs to rowTradeId].orEmpty()
                        } else {
                            emptyList()
                        }
                        val aliasBatch = if (platformNs == "ALIPAY" && rowTradeId != null) {
                            alipayOrigin?.let { batchNonSuspectedRefundsByTrade["ALIPAY" to it] }.orEmpty() +
                                batchNonSuspectedAlipayOriginRefunds[rowTradeId].orEmpty()
                        } else {
                            emptyList()
                        }
                        val merchantBatch = if (rowMerchantAlias != null) {
                            batchNonSuspectedRefundsByMerchant[platformNs to rowMerchantAlias].orEmpty()
                                .filter { (prevTradeId, _, _) -> rowTradeId == null || prevTradeId == null }
                                .map { (_, amt, at) -> amt to at }
                        } else {
                            emptyList()
                        }
                        (directBatch + aliasBatch + merchantBatch).any { (amt, at) ->
                            amt == row.parsed.amountMinor && abs(at - row.parsed.occurredAt) <= 60_000L
                        }
                    } else {
                        false
                    }
                    val matchesAlipayBatchCrossAlias = if (platformNs == "ALIPAY" && rowTradeId != null) {
                        val crossBatch = alipayOrigin?.let { batchAllAlipayRefundsByTrade[it] }.orEmpty() +
                            batchAllAlipayOriginRefunds[rowTradeId].orEmpty()
                        crossBatch.any { (amt, at) ->
                            amt == row.parsed.amountMinor && abs(at - row.parsed.occurredAt) <= 60_000L
                        }
                    } else {
                        false
                    }
                    if (matchesAlipayBatchCrossAlias) {
                        throw IllegalStateException("同批存在原交易单号与退款单号重复的支付宝退款（第 ${row.parsed.sourceRowNumber} 行）")
                    }
                    if (matchesPreExisting || matchesBatchSibling) {
                        throw IllegalStateException("操作标识重复或官方单号已存在（第 ${row.parsed.sourceRowNumber} 行）")
                    }
                    var chosen: String? = null
                    for (idx in 0..10_000) {
                        val candidate = requireNotNull(
                            if (rowTradeId != null) {
                                ImportOperationKeys.forPlatformRefundWithOccurrence(
                                    namespace = plan.format.platform.id,
                                    tradeId = rowTradeId,
                                    occurredAt = row.parsed.occurredAt,
                                    amountMinor = row.parsed.amountMinor,
                                    occurrenceIndex = idx,
                                    merchantOrderNo = row.parsed.merchantOrderNo,
                                )
                            } else {
                                ImportOperationKeys.forPlatformRefundMerchantOnly(
                                    namespace = plan.format.platform.id,
                                    merchantOrderNo = requireNotNull(rowMerchantAlias),
                                    occurredAt = row.parsed.occurredAt,
                                    amountMinor = row.parsed.amountMinor,
                                    occurrenceIndex = idx,
                                )
                            },
                        )
                        if (candidate !in usedOpKeys && ledgerDao.byOperation(candidate) == null) {
                            chosen = candidate
                            break
                        }
                    }
                    requireNotNull(chosen) { "同一原单号关联退款笔数超出限制（第 ${row.parsed.sourceRowNumber} 行）" }
                    usedOpKeys.add(chosen)
                    if (platformNs == "ALIPAY" && rowTradeId != null) {
                        batchAllAlipayRefundsByTrade
                            .getOrPut(rowTradeId) { ArrayList() }
                            .add(row.parsed.amountMinor to row.parsed.occurredAt)
                        if (alipayOrigin != null) {
                            batchAllAlipayOriginRefunds
                                .getOrPut(alipayOrigin) { ArrayList() }
                                .add(row.parsed.amountMinor to row.parsed.occurredAt)
                        }
                    }
                    if (row.kind != ImportRowKind.SUSPECTED_DUPLICATE) {
                        if (rowTradeId != null) {
                            batchNonSuspectedRefundsByTrade
                                .getOrPut(platformNs to rowTradeId) { ArrayList() }
                                .add(row.parsed.amountMinor to row.parsed.occurredAt)
                            if (platformNs == "ALIPAY" && alipayOrigin != null) {
                                batchNonSuspectedAlipayOriginRefunds
                                    .getOrPut(alipayOrigin) { ArrayList() }
                                    .add(row.parsed.amountMinor to row.parsed.occurredAt)
                            }
                        }
                        if (rowMerchantAlias != null) {
                            batchNonSuspectedRefundsByMerchant
                                .getOrPut(platformNs to rowMerchantAlias) { ArrayList() }
                                .add(Triple(rowTradeId, row.parsed.amountMinor, row.parsed.occurredAt))
                        }
                    }
                    chosen
                } else {
                    val nonNullTradeId = requireNotNull(rowTradeId)
                    val matchingRecIdentities = activeIdentitiesByKey[
                        Triple(platformNs, RecognitionRepository.IDENTITY_TRADE_ID, nonNullTradeId),
                    ].orEmpty().filter { classifyNonRefundTradeIdentity(it) == NonRefundIdentityMatch.PLATFORM_EXACT }
                    if (matchingRecIdentities.isNotEmpty()) {
                        val allInTrash = matchingRecIdentities.all { it.transactionDeleted == true }
                        val msg = if (allInTrash) {
                            "自动记账原单已在回收站中，请前往「设置 → 回收站」恢复（第 ${row.parsed.sourceRowNumber} 行）"
                        } else {
                            "官方单号已被自动记账记录（第 ${row.parsed.sourceRowNumber} 行）"
                        }
                        throw IllegalStateException(msg)
                    }
                    val baseTradeKey = requireNotNull(
                        ImportOperationKeys.forPlatformTrade(
                            namespace = plan.format.platform.id,
                            isRefund = false,
                            tradeId = nonNullTradeId,
                        ),
                    )
                    check(baseTradeKey !in usedOpKeys && ledgerDao.byOperationOrPrefix(baseTradeKey, "$baseTradeKey:m:").isEmpty()) {
                        "操作标识重复或官方单号已存在（第 ${row.parsed.sourceRowNumber} 行）"
                    }
                    usedOpKeys.add(baseTradeKey)
                    requireNotNull(
                        ImportOperationKeys.forPlatformTradeWithMerchant(
                            namespace = plan.format.platform.id,
                            tradeId = nonNullTradeId,
                            merchantOrderNo = row.parsed.merchantOrderNo,
                        ),
                    )
                }
            } else {
                ImportOperationKeys.forBatchRow(plan.format.formatTag, plan.batchId, row.parsed.rowIndex)
            }
            check(ledgerDao.byOperation(opKey) == null) {
                "操作标识重复或官方单号已存在（第 ${row.parsed.sourceRowNumber} 行）"
            }

            val settlementMinor = if (type == "ADJUSTMENT") {
                require(row.parsed.amountMinor != 0L) { "余额调整金额不能为 0" }
                row.parsed.amountMinor
            } else {
                require(row.parsed.amountMinor > 0L) { "账单金额必须大于 0" }
                row.parsed.amountMinor
            }

            val (excludeStats, excludeBudget) = normalizeExclusionFlags(
                type = type,
                excludeFromStats = row.parsed.excludeFromStats,
                excludeFromBudget = row.parsed.excludeFromBudget,
            )

            val txId = ledgerDao.insertTransaction(
                BusinessTransaction(
                    operationKey = opKey,
                    type = type,
                    settlementMinor = settlementMinor,
                    occurredAt = row.parsed.occurredAt,
                    utcOffsetMin = row.parsed.utcOffsetMin,
                    timePrecision = row.parsed.timePrecision,
                    categoryId = categoryId,
                    merchant = row.merchant?.trim()?.takeIf { it.isNotEmpty() },
                    note = row.note?.trim()?.takeIf { it.isNotEmpty() },
                    discountMinor = row.parsed.discountMinor,
                    locationName = row.parsed.locationText?.trim()?.takeIf { it.isNotEmpty() },
                    source = "IMPORT",
                    createdAt = now,
                    updatedAt = now,
                    excludeFromStats = excludeStats,
                    excludeFromBudget = excludeBudget,
                ),
            )

            if (type == "TRANSFER") {
                val outDelta = Money.negate(settlementMinor)
                ledgerDao.insertEntry(AccountEntry(transactionId = txId, accountId = accountId, role = "TRANSFER_OUT", deltaMinor = outDelta))
                ledgerDao.insertEntry(AccountEntry(transactionId = txId, accountId = targetAccountId!!, role = "TRANSFER_IN", deltaMinor = settlementMinor))
            } else {
                val delta = when (type) {
                    "EXPENSE" -> Money.negate(settlementMinor)
                    "ADJUSTMENT" -> settlementMinor
                    else -> settlementMinor
                }
                ledgerDao.insertEntry(AccountEntry(transactionId = txId, accountId = accountId, role = "SINGLE", deltaMinor = delta))
            }

            val rowTags = LinkedHashSet<String>().apply {
                addAll(row.tags)
                platformTag?.let(::add)
            }
            for (tagName in rowTags) {
                val tagId = ensureTagId(tagName) ?: continue
                ledgerDao.insertTransactionTag(TransactionTag(transactionId = txId, tagId = tagId))
            }

            batchRowToTxId[row.parsed.rowIndex] = txId
            importedCount++
            return txId
        }

        val nonRefundRows = selectedRows.filter { it.effectiveType() != "REFUND" }
        val refundRows = selectedRows.filter { it.effectiveType() == "REFUND" }

        for (row in nonRefundRows) {
            insertSingleRow(row)
        }

        val expectedExpenseVersions = HashMap<Long, Long>()
        for (row in refundRows) {
            val refundTxId = insertSingleRow(row)
            if (row.refundMode == RefundHandlingMode.LINK_EXPENSE && row.refundTarget != null) {
                val target = row.refundTarget
                val targetExpenseId = when (target) {
                    is RefundTarget.ExistingExpense -> target.transactionId
                    is RefundTarget.BatchRow -> requireNotNull(batchRowToTxId[target.rowIndex]) {
                        "第 ${row.parsed.sourceRowNumber} 行退款关联的消费未包含在本次导入中"
                    }
                }
                val expense = requireNotNull(ledgerDao.liveTransaction(targetExpenseId)?.checked()) {
                    "退款关联的原消费不存在或已删除"
                }
                if (target is RefundTarget.ExistingExpense) {
                    val expectedVersion = expectedExpenseVersions[targetExpenseId] ?: target.version
                    check(expense.version == expectedVersion) {
                        "退款关联的原消费「${target.title}」在预检后已被修改，请重新预检后再导入"
                    }
                }
                require(expense.type == "EXPENSE" && expense.source in setOf("MANUAL", "AUTOMATION", "IMPORT")) {
                    "退款只能关联有效支出账单"
                }
                ledgerDao.insertAllocation(
                    ConsumptionAllocation(
                        receiptId = refundTxId,
                        expenseId = targetExpenseId,
                        amountMinor = row.parsed.amountMinor,
                        linkState = "ACTIVE",
                    ),
                )
                val nextExpenseVersion = Math.addExact(expense.version, 1L)
                check(
                    ledgerDao.bumpVersion(
                        id = targetExpenseId,
                        version = expense.version,
                        nextVersion = nextExpenseVersion,
                        now = now,
                    ) == 1,
                ) { "关联消费已变化，请重试" }
                expectedExpenseVersions[targetExpenseId] = nextExpenseVersion
                affectedExpenseIdsForValidation.add(targetExpenseId)
                linkedRefundCount++
            }
        }

        // Step G: Verify Exact balance across full timeline for every touched account & validate affected expense components
        for (accountId in touchedAccountIds) {
            requireNotNull(ledgerDao.balanceSource(accountId)).balance(Long.MAX_VALUE)
        }
        for (expenseId in affectedExpenseIdsForValidation) {
            val comp = requireNotNull(ledgerDao.expenseComponents(expenseId)) { "消费统计投影缺失" }
            check(
                listOf(
                    comp.grossStorageType,
                    comp.refundStorageType,
                    comp.reimbursementStorageType,
                    comp.aaStorageType,
                ).all { it == "integer" },
            ) { "消费金额存储类型异常" }
            val returned = Math.addExact(
                Math.addExact(comp.refundRebateMinor, comp.reimbursementMinor),
                comp.aaMinor,
            )
            val net = Math.subtractExact(comp.grossMinor, returned)
            val reimbursement = ledgerDao.settlementCases(expenseId)
                .firstOrNull { it.value.kind == "REIMBURSEMENT" }
                ?.checked()
            if (reimbursement != null) {
                val covered = net <= 0L
                if ((covered && reimbursement.status == "OPEN") || (!covered && reimbursement.autoClosed)) {
                    check(
                        ledgerDao.updateSettlementStatus(
                            expenseId = expenseId,
                            kind = reimbursement.kind,
                            currentStatus = reimbursement.status,
                            status = if (covered) "CLOSED" else "OPEN",
                            closedAt = if (covered) now else null,
                            version = reimbursement.version,
                            nextVersion = Math.addExact(reimbursement.version, 1L),
                            automatic = covered,
                        ) == 1,
                    ) { "报销事项状态已变化，请重试" }
                }
            }
        }

        ImportCommitResult(
            importedCount = importedCount,
            createdAccountCount = createdAccountCount,
            createdCategoryCount = createdCategoryCount,
            linkedRefundCount = linkedRefundCount,
        )
    }

    private fun defaultAccountIcon(accountType: String): String = when (accountType) {
        "CASH" -> "cash"
        "BANK" -> "bank"
        "WALLET", "PLATFORM" -> "wallet"
        else -> "other"
    }

    private fun defaultCategoryIcon(direction: String): String =
        if (direction == "INCOME") "salary" else "other"
}
