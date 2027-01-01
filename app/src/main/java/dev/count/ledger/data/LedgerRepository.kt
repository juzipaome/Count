package dev.count.ledger.data

import androidx.room.withTransaction
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.LinkedRecognitionIdentity
import dev.count.ledger.automation.ScopedTradeId
import dev.count.ledger.core.AaSplit
import dev.count.ledger.core.BalanceEntry
import dev.count.ledger.core.ExactBalance
import dev.count.ledger.core.Money
import dev.count.ledger.spreadsheet.ImportOperationKeys
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

data class ExpenseItem(val name: String, val categoryId: Long? = null)
data class SettlementFlags(
    val reimbursement: Boolean = false,
    val aa: Boolean = false,
    val reimbursementExpected: Long? = null,
    val aaExpected: Long? = null,
    val aaParticipants: Int? = null,
) {
    init {
        require(reimbursementExpected == null || (reimbursement && reimbursementExpected >= 0)) { "预计报销金额无效" }
        require(aaParticipants == null || (aaParticipants >= 2 && aaExpected != null && aaExpected > 0)) { "AA 平摊信息无效" }
        require(aaExpected == null || (aa && aaExpected >= 0)) { "预计 AA 金额无效" }
    }

    internal fun expectedMinor(kind: String) = if (kind == "REIMBURSEMENT") reimbursementExpected else aaExpected

    fun kinds(): List<String> = buildList {
        if (reimbursement) add("REIMBURSEMENT")
        if (aa) add("AA")
    }
}
data class OpeningConfirmation(val expectedVersion: Long, val openingAt: Long, val openingMinor: Long)

data class TransferDraft(
    val operationKey: String,
    val fromAccountId: Long,
    val toAccountId: Long,
    val amount: Long,
    val occurredAt: Long,
    val utcOffsetMin: Int,
    val note: String? = null,
    val timePrecision: String = "MINUTE",
    val tagNames: List<String>? = null,
)
data class ExpenseDraft(
    val operationKey: String,
    val accountId: Long,
    val amount: Long,
    val occurredAt: Long,
    val utcOffsetMin: Int,
    val categoryId: Long? = null,
    val merchant: String? = null,
    val note: String? = null,
    val items: List<ExpenseItem> = emptyList(),
    val timePrecision: String = "EXACT",
    val excludeFromStats: Boolean = false,
    val excludeFromBudget: Boolean = false,
    val location: BillLocation? = null,
    val tagNames: List<String>? = null,
    val discountMinor: Long = 0L,
)

internal fun normalizeExclusionFlags(
    type: String,
    excludeFromStats: Boolean,
    excludeFromBudget: Boolean,
): Pair<Boolean, Boolean> = when (type) {
    "EXPENSE" -> excludeFromStats to excludeFromBudget
    "INCOME" -> excludeFromStats to false
    else -> false to false
}
data class AdjustmentDraft(
    val operationKey: String,
    val accountId: Long,
    val delta: Long,
    val occurredAt: Long,
    val utcOffsetMin: Int,
    val note: String? = null,
    val timePrecision: String = "MINUTE",
    val targetBalance: Long? = null,
)
data class AdjustmentEditDraft(
    val accountId: Long,
    val targetBalance: Long,
    val occurredAt: Long,
    val utcOffsetMin: Int,
    val note: String? = null,
    val timePrecision: String = "MINUTE",
)
data class ReceiptDraft(
    val operationKey: String,
    val type: String,
    val accountId: Long,
    val amount: Long,
    val occurredAt: Long,
    val utcOffsetMin: Int,
    val expenseId: Long? = null,
    val allocatedMinor: Long? = null,
    val note: String? = null,
    val timePrecision: String = "MINUTE",
    val keepAllocations: Boolean = false,
    val endSettlement: Boolean = false,
    val tagNames: List<String>? = null,
    val parts: List<ReceiptPart> = emptyList(),
)

data class ReceiptExpenseOption(
    val transaction: BusinessTransaction,
    val categoryName: String? = null,
    val reimbursementStatus: String? = null,
    val aaStatus: String? = null,
    val availableMinor: Long = transaction.settlementMinor,
    val aaParticipants: Int? = null,
    val aaRemaining: Long? = null,
    val reimbursementRemaining: Long? = null,
    val aaReceived: Long = 0,
    val reimbursementReceived: Long = 0,
    val aaVersion: Long? = null,
    val reimbursementVersion: Long? = null,
) {
    fun settlementStatus(receiptType: String): String? = when (receiptType) {
        "REIMBURSEMENT" -> reimbursementStatus
        "AA_RECEIPT" -> aaStatus
        else -> null
    }

    fun isSelectableFor(receiptType: String): Boolean = when (receiptType) {
        "REIMBURSEMENT" -> reimbursementStatus == "OPEN"
        "AA_RECEIPT" -> aaStatus == "OPEN"
        "REFUND", "REBATE" -> true
        else -> false
    }
}

data class ExpenseProjection(
    val grossMinor: Long, val refundRebateMinor: Long, val temporaryNetMinor: Long,
    val finalPersonalMinor: Long?, val status: String, val expenseDate: String,
    val budgetStatus: String,
    val returnedMinor: Long = Math.subtractExact(grossMinor, temporaryNetMinor),
)

internal fun ExpenseComponents.project(): ExpenseProjection {
    check(grossStorageType == "integer" && refundStorageType == "integer" &&
        reimbursementStorageType == "integer" && aaStorageType == "integer") {
        "消费金额存储类型异常"
    }
    val returned = Math.addExact(Math.addExact(refundRebateMinor, reimbursementMinor), aaMinor)
    val net = Math.subtractExact(grossMinor, returned)
    val status = when {
        net < 0 -> "OVER_RECOVERED"
        restoreConflictCount > 0 -> "RESTORE_CONFLICT"
        openCount > 0 -> "PENDING"
        else -> "FINAL"
    }
    return ExpenseProjection(grossMinor, refundRebateMinor, net, net.takeIf { status == "FINAL" }, status,
        expenseDate, if (status == "OVER_RECOVERED" || status == "RESTORE_CONFLICT") "CONFLICT" else status,
        returnedMinor = returned)
}

data class SettlementCaseProjection(val value: SettlementCase, val allocatedMinor: Long,
                                    val remainingMinor: Long?)

data class BatchPermanentDeleteImpact(
    val receiptImpacts: List<ReceiptImpact>,
    val blockedReceiptLabels: List<String>,
)

data class AccountBalances(val accounts: List<Account>, val amounts: Map<Long, Long?>?, val error: String? = null,
                           val accountsWithEntries: Set<Long> = emptySet())
data class TransactionDetail(val transaction: BusinessTransaction, val entries: List<AccountEntry>,
    val items: List<TransactionItem>, val expense: ExpenseProjection? = null, val links: List<ReceiptLink> = emptyList(),
    val allocatedMinor: Long = 0, val unallocatedMinor: Long? = null,
    val settlementCases: List<SettlementCaseProjection> = emptyList(),
    val linkedExpenseProjections: Map<Long, ExpenseProjection> = emptyMap(),
    val receiptIncome: ReceiptIncome? = null,
    val incomeAvailableMinor: Long? = null,
    val tags: List<Tag> = emptyList())
data class AccountHistoryEntry(val summary: LedgerEntrySummary, val balanceAfter: Long?)
data class AccountHistoryResult(
    val entries: List<AccountHistoryEntry> = emptyList(),
    val error: String? = null,
    val loaded: Boolean = false,
)

private val deletableManualTypes = setOf("EXPENSE", "INCOME", "TRANSFER", "ADJUSTMENT",
    "REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT")
internal val editableSources = setOf("MANUAL", "AUTOMATION", "IMPORT")
private val candidateStates = setOf("SUSPENDED", "CONFLICT")
internal val receiptTypes = setOf("REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT")

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal data class ReviewChange(val id: Long, val version: Long, val categoryId: Long?, val note: String?)

class LedgerRepository(private val database: LedgerDatabase) {
    private val dao = database.ledger()
    private val foundation = database.foundation()
    private val memoryRules = MemoryRuleRepository(database)
    val transactions = dao.observeTransactions().map { values -> values.map { it.checked() } }
    val pendingExpenses = dao.observePendingExpenses().map { rows -> rows.map { it.checked() } }
    @OptIn(ExperimentalCoroutinesApi::class)
    val unallocatedReceipts = database.invalidationTracker.createFlow(
        "business_transaction",
        "receipt_income",
        "consumption_allocation",
    ).mapLatest {
        database.withTransaction {
            val receipts = dao.liveReceiptsNow()
            val incomes = dao.liveReceiptIncomesNow()
            val allocations = dao.effectiveAllocationAmountsNow()
            val incomeByReceipt = incomes.map { it.checked() }.associateBy({ it.receiptId }, { it.amountMinor })
            val allocatedByReceipt = mutableMapOf<Long, Long>()
            allocations.forEach { row ->
                val (receiptId, amount) = row.checked()
                allocatedByReceipt[receiptId] = Math.addExact(allocatedByReceipt[receiptId] ?: 0L, amount)
            }
            receipts.map { it.checked() }.filter { receipt ->
                val used = Math.addExact(incomeByReceipt[receipt.id] ?: 0L, allocatedByReceipt[receipt.id] ?: 0L)
                val remaining = Math.subtractExact(receipt.settlementMinor, used)
                check(remaining >= 0L) { "到账有效分配超出实收" }
                remaining > 0L
            }
        }
    }
    val returnedExpenses = dao.observeReturnedExpenses().map { rows -> rows.associate { it.expenseId to it.project() } }
    val liveReceiptIncomes = dao.observeLiveReceiptIncomes().map { rows ->
        rows.map { it.checked() }.associateBy { it.receiptId }
    }
    internal suspend fun reviewBills(ids: List<Long>): Map<Long, BusinessTransaction> =
        ids.distinct().chunked(500).flatMap { dao.reviewTransactions(it) }.associate { it.value.id to it.checked() }

    internal suspend fun searchTerms(ids: List<Long>): Pair<Map<Long, List<String>>, Map<Long, List<String>>> {
        val chunks = ids.distinct().chunked(500)
        return chunks.flatMap { dao.queryProducts(it) }.groupBy({ it.transactionId }, { it.productName }) to
            chunks.flatMap { dao.queryTags(it) }.groupBy({ it.transactionId }, { it.tagName })
    }

    internal suspend fun reviewSingle(id: Long, catalog: List<Category>): TransactionSearchableRecord? =
        database.withTransaction {
            val row = dao.liveTransaction(id) ?: return@withTransaction null
            val tx = row.checked()
            val category = catalog.find { it.id == tx.categoryId }
            TransactionSearchableRecord(LedgerEntrySummary(tx, row.settlementType, row.discountType, row.feeType,
                category?.name, category?.iconKey, null, null, null, null, null, null),
                itemNames = dao.items(id).map { it.productName })
        }

    val allSearchableRecords = combine(
        dao.observeAllEntrySummaries(),
        foundation.categories(),
        dao.observeLiveTransactionItemNames(),
        dao.observeLiveTransactionTags(),
    ) { summaries, categories, itemRows, tagRows ->
        val categoryById = categories.associateBy { it.id }
        val itemsByTx = itemRows.groupBy({ it.transactionId }, { it.productName })
        val tagsByTx = tagRows.groupBy { it.transactionId }
        summaries.map { raw ->
            val checked = raw.checked()
            val tx = checked.transaction
            val parentId = tx.categoryId?.let { categoryById[it]?.parentId }
            val parentName = parentId?.let { categoryById[it]?.name }
            val txTags = tagsByTx[tx.id].orEmpty()
            TransactionSearchableRecord(
                summary = checked,
                parentCategoryId = parentId,
                parentCategoryName = parentName,
                itemNames = itemsByTx[tx.id].orEmpty(),
                tagIds = txTags.mapTo(mutableSetOf()) { it.tagId },
                tagNames = txTags.map { it.tagName },
            )
        }
    }
    fun recentTransactions(limit: Int) = dao.observeRecentTransactions(limit).map { values -> values.map { it.checked() } }
    fun history(accountId: Long?, limit: Int) = dao.observeHistory(accountId, limit).map { values -> values.map { it.checked() } }
    fun entrySummaries(accountId: Long?, limit: Int) =
        dao.observeEntrySummaries(accountId, limit).map { values -> values.map { it.checked() } }
    fun accountHistory(accountId: Long) = dao.observeAccountHistory(accountId).map { values ->
        try {
            val rows = values.map { it.checked() }
            if (rows.isEmpty()) AccountHistoryResult(loaded = true) else {
                val openingAt = rows.first().openingAt
                val openingMinor = rows.first().openingMinor
                val balances = ExactBalance.timeline(openingMinor, openingAt, Long.MAX_VALUE, rows.map {
                    BalanceEntry(it.entryId, it.summary.transaction.id, it.summary.transaction.occurredAt, it.deltaMinor)
                }).associate { it.entry.id to it.balance }
                AccountHistoryResult(rows.asReversed().map { AccountHistoryEntry(it.summary, balances[it.entryId]) }, loaded = true)
            }
        } catch (_: ArithmeticException) {
            AccountHistoryResult(error = "逐笔余额计算超出整数范围", loaded = true)
        } catch (error: IllegalStateException) {
            AccountHistoryResult(error = error.message ?: "账户流水读取失败", loaded = true)
        }
    }
    val trash = dao.observeTrash().map { values -> values.map { it.checked() } }
    val transferSummaries = dao.observeTransferSummaries().map { values -> values.associateBy { it.transactionId } }
    @OptIn(ExperimentalCoroutinesApi::class)
    val accountBalances = dao.observeBalanceSources().flatMapLatest { sources ->
        flow {
            while (true) {
                val now = System.currentTimeMillis()
                val balances = try {
                    val accounts = sources.map { it.row.checked() }
                    AccountBalances(accounts, sources.associate { it.row.account.id to it.balance(now) },
                        accountsWithEntries = sources.filter { it.row.hasEntries }.mapTo(mutableSetOf()) { it.row.account.id })
                } catch (error: ArithmeticException) {
                    AccountBalances(emptyList(), null, "余额计算超出整数范围")
                } catch (error: IllegalStateException) {
                    AccountBalances(emptyList(), null, error.message)
                }
                emit(balances)

                val nextFutureOccurredAt = (
                    sources.asSequence().map { it.row.account.openingAt } +
                        sources.asSequence().flatMap { it.entries.asSequence() }.map { it.occurredAt }
                    )
                    .filter { it > now }
                    .minOrNull() ?: awaitCancellation()
                delay((nextFutureOccurredAt - System.currentTimeMillis()).coerceAtLeast(50L))
            }
        }
    }

    suspend fun balance(accountId: Long, asOf: Long = System.currentTimeMillis()): Long? = database.withTransaction {
        requireNotNull(dao.balanceSource(accountId)) { "账户不存在" }.balance(asOf)
    }

    suspend fun adjustmentBeforeBalance(accountId: Long, occurredAt: Long, transactionId: Long? = null, excludedEntryId: Long? = null,
                                        opening: OpeningConfirmation? = null): Long? = database.withTransaction {
        require((transactionId == null) == (excludedEntryId == null)) { "调整账单和流水须同时指定" }
        val source = requireNotNull(dao.balanceSource(accountId)) { "账户不存在" }
        val account = source.row.checked()
        if (opening != null) {
            require(occurredAt < account.openingAt && opening.expectedVersion == account.version &&
                opening.openingAt < account.openingAt && opening.openingAt <= occurredAt) { "新期初无效" }
        }
        source.balance(occurredAt, excludedEntryId, opening?.openingAt, opening?.openingMinor,
            transactionId?.let { it to requireNotNull(excludedEntryId) })
    }

    suspend fun detail(id: Long): TransactionDetail? = database.withTransaction {
        val transaction = dao.liveTransaction(id)?.checked() ?: return@withTransaction null
        val components = if (transaction.type == "EXPENSE") dao.expenseComponents(id) else null
        val links = dao.receiptLinks(id).map { it.checked() }
        val income = dao.receiptIncome(id)?.checked()
        val allocated = if (transaction.type in receiptTypes) links.filter {
            it.linkState == "ACTIVE" && !it.expenseDeleted
        }.fold(0L) { sum, link -> Math.addExact(sum, link.amountMinor) } else 0L
        val cases = if (transaction.type == "EXPENSE") dao.settlementCases(id).map { row ->
            val value = row.checked()
            val type = if (value.kind == "AA") "AA_RECEIPT" else "REIMBURSEMENT"
            val assigned = links.filter { it.receiptType == type && it.linkState == "ACTIVE" && !it.receiptDeleted }
                .fold(0L) { sum, link -> Math.addExact(sum, link.amountMinor) }
            SettlementCaseProjection(value, assigned, value.expectedReceiptMinor?.let { Math.subtractExact(it, assigned) })
        } else emptyList()
        val linkedExpenses = if (transaction.type in receiptTypes) links.filter { !it.expenseDeleted }
            .mapNotNull { link -> dao.expenseComponents(link.expenseId)?.project()?.let { link.expenseId to it } }.toMap()
        else emptyMap()
        TransactionDetail(transaction, dao.entries(id), dao.items(id), components?.project(), links, allocated,
            if (transaction.type in receiptTypes) Math.subtractExact(receiptCapacity(transaction), allocated) else null,
            cases, linkedExpenses, income,
            if (transaction.type in receiptTypes) Math.subtractExact(transaction.settlementMinor, allocated) else null,
            dao.tagsForTransaction(id))
    }

    suspend fun openSettlementCase(expenseId: Long, expectedExpenseVersion: Long, kind: String,
                                   expectedMinor: Long?): Unit = database.withTransaction {
        val expense = requireNotNull(dao.liveTransaction(expenseId)?.checked()) { "原消费不存在或已删除" }
        require(expense.type == "EXPENSE" && expense.source in editableSources && expense.version == expectedExpenseVersion) {
            "原消费已变化，请重新打开"
        }
        require(kind in setOf("REIMBURSEMENT", "AA") && (expectedMinor == null || expectedMinor >= 0)) { "结算事项无效" }
        require(dao.settlementCases(expenseId).none { it.checked().kind == kind }) { "该事项已存在" }
        dao.insertSettlementCase(SettlementCase(expenseId, kind, expectedReceiptMinor = expectedMinor))
        validateExpenseComponents(listOf(expenseId))
    }

    suspend fun updateSettlementExpected(expenseId: Long, kind: String, expectedVersion: Long,
                                         expectedMinor: Long?): Unit = database.withTransaction {
        require(expectedMinor == null || expectedMinor >= 0) { "预计回款无效" }
        requireNotNull(dao.liveTransaction(expenseId)?.checked()).also {
            require(it.source in editableSources && it.type == "EXPENSE") { "原消费无效" }
        }
        val next = Math.addExact(expectedVersion, 1)
        check(dao.updateSettlementExpected(expenseId, kind, expectedVersion, next, expectedMinor) == 1) {
            "事项已变化，请重新打开"
        }
        requireNotNull(dao.expenseComponents(expenseId)).project()
    }

    suspend fun setSettlementClosed(expenseId: Long, kind: String, expectedVersion: Long,
                                    closed: Boolean): Unit = database.withTransaction {
        requireNotNull(dao.liveTransaction(expenseId)?.checked()).also {
            require(it.source in editableSources && it.type == "EXPENSE") { "原消费无效" }
        }
        val next = Math.addExact(expectedVersion, 1)
        val current = requireNotNull(dao.settlementCases(expenseId).firstOrNull { it.value.kind == kind }?.checked()) { "事项不存在" }
        check(current.status == if (closed && !current.autoClosed) "OPEN" else "CLOSED") { "事项已变化，请重新打开" }
        if (!closed && kind == "REIMBURSEMENT") {
            val net = requireNotNull(dao.expenseComponents(expenseId)).project().temporaryNetMinor
            require(net > 0L) { "原消费已全额冲减，无需重新打开报销事项" }
        }
        check(dao.updateSettlementStatus(expenseId, kind, current.status,
            if (closed) "CLOSED" else "OPEN", if (closed) System.currentTimeMillis() else null,
            expectedVersion, next, false) == 1) { "事项已变化，请重新打开" }
        validateExpenseComponents(listOf(expenseId))
    }

    suspend fun closePending(type: String, selected: List<ReceiptExpenseOption>): Unit = database.withTransaction {
        require(type == "AA_RECEIPT" || type == "REIMBURSEMENT") { "无效的结算类型" }
        require(selected.isNotEmpty() && selected.distinctBy { it.transaction.id }.size == selected.size) { "请选择不同的消费" }
        val aa = type == "AA_RECEIPT"
        val kind = if (aa) "AA" else "REIMBURSEMENT"
        for (option in selected) {
            val id = option.transaction.id
            val version = if (aa) option.aaVersion else option.reimbursementVersion
            val current = requireNotNull(dao.expenseComponents(id)) { "原消费不存在" }
            current.project()
            check(option.isSelectableFor(type) && version != null &&
                dao.liveTransaction(id)?.checked()?.version == option.transaction.version &&
                current.aaMinor == option.aaReceived && current.reimbursementMinor == option.reimbursementReceived &&
                dao.settlementCases(id).any { it.value.kind == kind && it.value.status == "OPEN" }) {
                "回款进度已变化，请重新选择"
            }
            setSettlementClosed(id, kind, version, true)
        }
    }

    suspend fun removeSettlementCase(expenseId: Long, kind: String, expectedVersion: Long) = database.withTransaction {
        val expense = requireNotNull(dao.liveTransaction(expenseId)?.checked()) { "原消费不存在" }
        require(expense.type == "EXPENSE" && expense.source in editableSources) { "原消费无效" }
        val type = if (kind == "AA") "AA_RECEIPT" else "REIMBURSEMENT"
        check(dao.receiptLinks(expenseId).none { it.receiptType == type }) { "请先处理此事项的到账分配和恢复候选" }
        check(dao.removeSettlementCase(expenseId, kind, expectedVersion) == 1) { "事项已变化，请重新打开" }
        validateExpenseComponents(listOf(expenseId))
    }

    private suspend fun ensureSettlementOpen(expenseId: Long, type: String, editingAllocation: Boolean = false) {
        if (type !in setOf("REIMBURSEMENT", "AA_RECEIPT")) return
        val kind = if (type == "REIMBURSEMENT") "REIMBURSEMENT" else "AA"
        val label = if (kind == "REIMBURSEMENT") "待报销" else "待 AA"
        val existing = dao.settlementCases(expenseId).map { it.checked() }.firstOrNull { it.kind == kind }
        require(existing != null) { "请先将该消费标记为$label" }
        require(existing.status == "OPEN" || editingAllocation) { "事项已结束，请先重新打开或暂不分配" }
    }

    private suspend fun endReceiptSettlement(draft: ReceiptDraft) {
        if (!draft.endSettlement) return
        val id = requireNotNull(draft.expenseId) { "结束事项须关联原消费" }
        require(draft.type == "REIMBURSEMENT" || draft.type == "AA_RECEIPT") { "该返还类型没有结算事项" }
        val kind = if (draft.type == "REIMBURSEMENT") "REIMBURSEMENT" else "AA"
        val case = requireNotNull(dao.settlementCases(id).firstOrNull { it.value.kind == kind }?.checked())
        require(case.status == "OPEN" || case.autoClosed) { "事项已结束" }
        check(dao.updateSettlementStatus(id, kind, case.status, "CLOSED", System.currentTimeMillis(),
            case.version, Math.addExact(case.version, 1), false) == 1) { "事项已变化，请重新打开" }
    }

    suspend fun eligibleExpenses(receiptType: String? = null): List<BusinessTransaction> =
        if (receiptType in setOf("REIMBURSEMENT", "AA_RECEIPT")) {
            receiptExpenseOptions(receiptType).map { it.transaction }
        } else {
            dao.eligibleExpenses().map { it.checked() }
        }

    suspend fun receiptExpenseOptions(receiptType: String? = null): List<ReceiptExpenseOption> =
        database.withTransaction {
            val options = dao.receiptExpenseOptions().map { it.checked() }
                .filter { receiptType == null || it.isSelectableFor(receiptType) }
            if (options.isEmpty()) return@withTransaction emptyList()
            val componentsByExpenseId = dao.allExpenseComponents().associateBy { it.expenseId }
            val cases = dao.exportSettlementCases().map { it.checked() }.associateBy { it.expenseId to it.kind }
            options.map { option ->
                val id = option.transaction.id
                val components = requireNotNull(componentsByExpenseId[id]) { "消费净额数据缺失" }
                val aa = cases[id to "AA"]
                option.copy(
                    availableMinor = components.project().temporaryNetMinor.coerceAtLeast(0),
                    aaParticipants = aa?.aaParticipants,
                    aaReceived = components.aaMinor,
                    reimbursementReceived = components.reimbursementMinor,
                    aaVersion = aa?.version,
                    reimbursementVersion = cases[id to "REIMBURSEMENT"]?.version,
                    aaRemaining = aa?.expectedReceiptMinor?.let { Money.subtract(it, components.aaMinor) },
                    reimbursementRemaining = cases[id to "REIMBURSEMENT"]?.expectedReceiptMinor?.let {
                        Money.subtract(it, components.reimbursementMinor)
                    },
                )
            }
        }

    private suspend fun receiptCapacity(receipt: BusinessTransaction): Long =
        Math.subtractExact(receipt.settlementMinor, dao.receiptIncome(receipt.id)?.checked()?.amountMinor ?: 0)

    suspend fun setReceiptIncome(id: Long, version: Long, categoryId: Long?, amountMinor: Long?) = database.withTransaction {
        val receipt = requireNotNull(dao.liveTransaction(id)?.checked()) { "到账不存在" }
        check(receipt.type in receiptTypes && receipt.source in editableSources && receipt.version == version) { "账单已变化，请重新打开" }
        require((categoryId == null) == (amountMinor == null)) { "请选择收入分类并填写金额" }
        if (categoryId != null && amountMinor != null) {
            validateCategory(categoryId, "INCOME")
            require(amountMinor > 0 && amountMinor <= Math.subtractExact(receipt.settlementMinor, activeAllocationTotal(receipt))) {
                "归类金额超过可用到账余额"
            }
        }
        dao.removeReceiptIncome(id)
        if (categoryId != null && amountMinor != null) dao.insertReceiptIncome(ReceiptIncome(id, categoryId, amountMinor))
        check(dao.bumpVersion(id, version, Math.addExact(version, 1), System.currentTimeMillis()) == 1) { "账单已变化" }
    }

    private suspend fun activeAllocationTotal(receipt: BusinessTransaction, exceptExpenseId: Long? = null): Long =
        dao.allocationsForReceipt(receipt.id).map { it.checked() }
            .filter { it.linkState == "ACTIVE" && !it.receiptDeleted && !it.expenseDeleted && it.expenseId != exceptExpenseId }
            .fold(0L) { total, row ->
                check(row.receiptType == receipt.type && row.expenseType == "EXPENSE" &&
                    (receipt.type !in setOf("REIMBURSEMENT", "AA_RECEIPT") || row.hasSettlementCase)) {
                    "有效分配端点异常"
                }
                Math.addExact(total, row.amountMinor)
            }

    suspend fun upsertAllocation(receiptId: Long, receiptVersion: Long, expenseId: Long,
                                 expenseVersion: Long, amountMinor: Long, fromExpenseId: Long? = null,
                                 fromExpenseVersion: Long? = null): Unit = database.withTransaction {
        val receipt = requireNotNull(dao.liveTransaction(receiptId)?.checked()) { "到账不存在或已删除" }
        val expense = requireNotNull(dao.liveTransaction(expenseId)?.checked()) { "消费不存在或已删除" }
        val from = fromExpenseId?.takeIf { it != expenseId }?.let { requireNotNull(dao.liveTransaction(it)?.checked()) { "原分配消费已删除" } }
        check(receipt.version == receiptVersion && expense.version == expenseVersion) { "账单已变化，请重新打开" }
        check(from == null || from.version == fromExpenseVersion && from.type == "EXPENSE") { "原分配消费已变化" }
        require(receipt.source in editableSources && receipt.type in receiptTypes &&
            expense.source in editableSources && expense.type == "EXPENSE" &&
            amountMinor > 0) { "分配端点或金额无效" }
        val entry = dao.entries(receiptId).single()
        check(entry.role == "SINGLE" && entry.deltaMinor == receipt.settlementMinor && entry.deltaMinor > 0) { "到账流水异常" }
        val rows = dao.allocationsForReceipt(receiptId).map { it.checked() }
        val existing = rows.firstOrNull { it.expenseId == expenseId }
        check(existing == null || existing.linkState == "ACTIVE" && !existing.expenseDeleted) { "关联候选需单独处理" }
        if (from != null) {
            check(existing == null && rows.any { it.expenseId == from.id && it.linkState == "ACTIVE" }) { "原分配已变化或目标已有分配" }
        }
        ensureSettlementOpen(expenseId, receipt.type, editingAllocation = existing != null)
        validateReimbursementAllocation(expenseId, receipt.type, amountMinor, existing?.amountMinor ?: 0)
        val total = Math.addExact(activeAllocationTotal(receipt, from?.id ?: expenseId), amountMinor)
        check(total <= receiptCapacity(receipt)) { "分配总额超过可用到账余额" }
        if (from != null) check(dao.removeAllocation(receiptId, from.id) == 1) { "原分配已变化" }
        if (existing == null) dao.insertAllocation(ConsumptionAllocation(receiptId, expenseId, amountMinor))
        else check(dao.updateAllocationAmount(receiptId, expenseId, amountMinor) == 1) { "分配已变化" }
        val now = System.currentTimeMillis()
        check(dao.bumpVersion(receiptId, receiptVersion, Math.addExact(receiptVersion, 1), now) == 1 &&
            dao.bumpVersion(expenseId, expenseVersion, Math.addExact(expenseVersion, 1), now) == 1 &&
            (from == null || dao.bumpVersion(from.id, from.version, Math.addExact(from.version, 1), now) == 1)) { "账单已变化，请重新打开" }
        validateExpenseComponents(listOfNotNull(expenseId, from?.id))
    }

    suspend fun removeAllocation(receiptId: Long, receiptVersion: Long, expenseId: Long,
                                 expenseVersion: Long): Unit = database.withTransaction {
        val receipt = requireNotNull(dao.liveTransaction(receiptId)?.checked()) { "到账不存在或已删除" }
        val expense = requireNotNull(dao.liveTransaction(expenseId)?.checked()) { "消费不存在或已删除" }
        check(receipt.version == receiptVersion && expense.version == expenseVersion) { "账单已变化，请重新打开" }
        require(receipt.source in editableSources && receipt.type in receiptTypes &&
            expense.source in editableSources && expense.type == "EXPENSE") { "分配端点无效" }
        check(dao.removeAllocation(receiptId, expenseId) == 1) { "有效分配不存在" }
        val now = System.currentTimeMillis()
        check(dao.bumpVersion(receiptId, receiptVersion, Math.addExact(receiptVersion, 1), now) == 1 &&
            dao.bumpVersion(expenseId, expenseVersion, Math.addExact(expenseVersion, 1), now) == 1) { "账单已变化，请重新打开" }
        validateExpenseComponents(listOf(expenseId))
        check(activeAllocationTotal(receipt) <= receiptCapacity(receipt)) { "到账有效分配超出实收" }
    }

    // Apply only deltas. Release capacity before increases, all inside the outer Room transaction.
    suspend fun replaceAllocations(receiptId: Long, version: Long, baseline: List<ReceiptPart>,
                                   parts: List<ReceiptPart>): Unit = database.withTransaction {
        val receipt = requireNotNull(dao.liveTransaction(receiptId)?.checked()) { "到账不存在" }
        check(receipt.version == version && receipt.type in receiptTypes && receipt.source in editableSources) {
            "到账已变化，请重新打开"
        }
        val active = dao.receiptLinks(receiptId).map { it.checked() }
            .filter { it.linkState == "ACTIVE" && !it.expenseDeleted && !it.receiptDeleted }
            .map { ReceiptPart(it.expenseId, it.amountMinor, it.expenseVersion) }
        check(active.sortedBy { it.expenseId } == baseline.sortedBy { it.expenseId }) { "原分配已变化，请重新打开" }
        parts.checkedTotal(receiptCapacity(receipt))
        require(receipt.type == "AA_RECEIPT" || parts.none { it.endSettlement }) { "仅支持同时结束 AA" }
        val old = active.associateBy { it.expenseId }
        val next = parts.associateBy { it.expenseId }
        var revision = version
        for (row in active) {
            if (row.expenseId !in next) {
                removeAllocation(receiptId, revision, row.expenseId, row.expenseVersion)
                revision = Math.addExact(revision, 1L)
            }
        }
        val changed = parts.filter { old[it.expenseId] != it.copy(endSettlement = false) }
        for (row in changed.sortedBy { it.amountMinor > (old[it.expenseId]?.amountMinor ?: 0L) }) {
            upsertAllocation(receiptId, revision, row.expenseId, row.expenseVersion, row.amountMinor)
            revision = Math.addExact(revision, 1L)
        }
        for (part in parts.filter { it.endSettlement }) {
            val case = requireNotNull(dao.settlementCases(part.expenseId).singleOrNull { it.value.kind == "AA" }?.checked())
            setSettlementClosed(part.expenseId, "AA", case.version, true)
        }
    }

    suspend fun retryCandidates(receiptId: Long, receiptVersion: Long) = database.withTransaction {
        val receipt = requireNotNull(dao.liveTransaction(receiptId)?.checked()) { "到账不存在或已删除" }
        check(receipt.version == receiptVersion) { "到账已变化，请重新打开" }
        require(receipt.source in editableSources && receipt.type in receiptTypes) { "到账类型无效" }
        check(dao.entries(receiptId).single().let { it.role == "SINGLE" && it.deltaMinor == receipt.settlementMinor && it.deltaMinor > 0 }) { "到账流水异常" }
        check(dao.allocationsForReceipt(receiptId).map { it.checked() }.any { it.linkState in candidateStates }) { "没有待处理候选" }
        val affectedExpenses = reconcileCandidates(receiptId)
        check(dao.bumpVersion(receiptId, receiptVersion, Math.addExact(receiptVersion, 1), System.currentTimeMillis()) == 1) { "到账已变化" }
        validateExpenseComponents(affectedExpenses)
    }

    suspend fun abandonCandidate(receiptId: Long, receiptVersion: Long, expenseId: Long,
                                 expenseVersion: Long) = database.withTransaction {
        val receipt = requireNotNull(dao.liveTransaction(receiptId)?.checked()) { "到账不存在或已删除" }
        val expense = requireNotNull(dao.originalTransaction(expenseId)?.checked()) { "消费不存在" }
        check(receipt.version == receiptVersion && expense.version == expenseVersion) { "账单已变化，请重新打开" }
        require(receipt.source in editableSources && receipt.type in receiptTypes &&
            expense.source in editableSources && expense.type == "EXPENSE") { "分配端点无效" }
        check(dao.abandonCandidate(receiptId, expenseId) == 1) { "候选已变化" }
        val now = System.currentTimeMillis()
        check(dao.bumpVersion(receiptId, receiptVersion, Math.addExact(receiptVersion, 1), now) == 1 &&
            dao.bumpOriginalVersion(expenseId, expenseVersion, Math.addExact(expenseVersion, 1), now) == 1) { "账单已变化" }
        validateExpenseComponents(listOf(expenseId))
    }

    suspend fun reassignCandidate(receiptId: Long, receiptVersion: Long, fromId: Long, fromVersion: Long,
                                  targetId: Long, targetVersion: Long, amount: Long) = database.withTransaction {
        val receipt = requireNotNull(dao.liveTransaction(receiptId)?.checked()) { "到账不存在或已删除" }
        val from = requireNotNull(dao.originalTransaction(fromId)?.checked()) { "候选消费不存在" }
        val target = requireNotNull(dao.liveTransaction(targetId)?.checked()) { "目标消费不存在或已删除" }
        check(receipt.version == receiptVersion && from.version == fromVersion && target.version == targetVersion) { "账单已变化，请重新打开" }
        require(receipt.source in editableSources && receipt.type in receiptTypes &&
            from.source in editableSources && from.type == "EXPENSE" && target.source in editableSources && target.type == "EXPENSE" &&
            amount > 0) { "目标消费或金额无效" }
        check(dao.entries(receiptId).single().let { it.role == "SINGLE" && it.deltaMinor == receipt.settlementMinor && it.deltaMinor > 0 }) { "到账流水异常" }
        val rows = dao.allocationsForReceipt(receiptId).map { it.checked() }
        check(rows.any { it.expenseId == fromId && it.linkState == "CONFLICT" }) { "原冲突候选已变化" }
        ensureSettlementOpen(targetId, receipt.type)
        validateReimbursementAllocation(targetId, receipt.type, amount)
        if (fromId == targetId) check(dao.updateCandidateAmount(receiptId, fromId, amount) == 1) { "候选已变化" }
        else {
            check(rows.none { it.expenseId == targetId }) { "目标已有分配或候选" }
            check(dao.abandonCandidate(receiptId, fromId) == 1) { "候选已变化" }
            dao.insertAllocation(ConsumptionAllocation(receiptId, targetId, amount, "CONFLICT"))
        }
        val affectedExpenses = reconcileCandidates(receiptId)
        val now = System.currentTimeMillis()
        check(dao.bumpVersion(receiptId, receiptVersion, Math.addExact(receiptVersion, 1), now) == 1 &&
            dao.bumpOriginalVersion(fromId, fromVersion, Math.addExact(fromVersion, 1), now) == 1 &&
            (fromId == targetId || dao.bumpVersion(targetId, targetVersion, Math.addExact(targetVersion, 1), now) == 1)) { "账单已变化" }
        validateExpenseComponents(affectedExpenses + fromId)
    }

    suspend fun receiptImpact(expenseId: Long): List<ReceiptImpact> = database.withTransaction {
        dao.receiptImpact(expenseId).map { it.checked() }
    }

    suspend fun softDelete(id: Long, expectedVersion: Long) = database.withTransaction {
        softDeleteInTransaction(id, expectedVersion, System.currentTimeMillis())
    }

    suspend fun softDeleteBatch(items: List<Pair<Long, Long>>) = database.withTransaction {
        val distinct = items.distinctBy { it.first }
        require(distinct.isNotEmpty()) { "请先选择账单" }
        val now = System.currentTimeMillis()
        distinct.forEach { (id, expectedVersion) ->
            softDeleteInTransaction(id, expectedVersion, now)
        }
    }

    private suspend fun softDeleteInTransaction(id: Long, expectedVersion: Long, now: Long) {
        val transaction = requireNotNull(dao.originalTransaction(id)?.checked()) { "账单不存在" }
        require(transaction.source in editableSources && transaction.type in deletableManualTypes) { "账单类型不支持" }
        check(transaction.version == expectedVersion && !transaction.isDeleted) { "账单已更新，请重新打开" }
        val accounts = dao.entries(id).map { it.accountId }.toSet()
        check(accounts.size == if (transaction.type == "TRANSFER") 2 else 1) { "账单流水异常" }
        val affectedExpenses = dao.affectedExpenseIds(id)
        dao.suspendAllocations(id)
        check(dao.softDelete(id, expectedVersion, Math.addExact(expectedVersion, 1), now) == 1) { "账单已更新，请重新打开" }
        run {
            val recognitionDao = database.recognition()
            recognitionDao.tasksForTransaction(id)
                .filter { it.state == "SAVED" }
                .forEach { task ->
                    val snapshottedIdentities = (
                        recognitionDao.identitiesForTask(task.id)
                            .filter { it.identityKind != RecognitionRepository.IDENTITY_CAPTURE_EVENT }
                            .map { LinkedRecognitionIdentity(it.namespace, it.identityKind, it.identityValue) } +
                            recognitionDao.aliasesForTask(task.id)
                                .map { LinkedRecognitionIdentity(it.namespace, it.aliasKind, it.aliasValue) }
                        ).distinct()
                    val currentPayload = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)
                    val updatedCount = if (currentPayload != null && snapshottedIdentities.isNotEmpty()) {
                        recognitionDao.updateTaskLifecycleStateWithPayload(
                            id = task.id,
                            expectedVersion = task.version,
                            nextVersion = Math.addExact(task.version, 1L),
                            fromState = "SAVED",
                            toState = "DELETED",
                            parsedJson = currentPayload.withLinkedIdentities(snapshottedIdentities).toJson(),
                            now = now,
                        )
                    } else {
                        recognitionDao.updateTaskLifecycleState(
                            id = task.id,
                            expectedVersion = task.version,
                            nextVersion = Math.addExact(task.version, 1L),
                            fromState = "SAVED",
                            toState = "DELETED",
                            now = now,
                        )
                    }
                    check(updatedCount == 1) { "识别任务状态已变化，请重试" }
                    recognitionDao.deleteIdentitiesForTask(task.id)
                    recognitionDao.deleteAliasesForTask(task.id)
                    recognitionDao.deleteCandidateIndexForTask(task.id)
                }
        }
        accounts.forEach { requireNotNull(dao.balanceSource(it)).balance(Long.MAX_VALUE) }
        validateExpenseComponents(affectedExpenses)
    }

    suspend fun restore(id: Long, expectedVersion: Long,
                        openings: Map<Long, OpeningConfirmation> = emptyMap()) = database.withTransaction {
        restoreInTransaction(id, expectedVersion, System.currentTimeMillis(), openings)
    }

    suspend fun restoreBatch(
        items: List<Pair<Long, Long>>,
        openings: Map<Long, OpeningConfirmation> = emptyMap(),
    ) = database.withTransaction {
        val distinct = items.distinctBy { it.first }
        require(distinct.isNotEmpty()) { "请先选择账单" }
        val minOccurredByAccount = linkedMapOf<Long, Long>()
        distinct.forEach { (id, expectedVersion) ->
            val transaction = requireNotNull(dao.originalTransaction(id)?.checked()) { "账单不存在" }
            require(transaction.source in editableSources && transaction.type in deletableManualTypes) { "账单类型不支持" }
            check(transaction.version == expectedVersion && transaction.isDeleted) { "账单已更新，请重新打开" }
            val accounts = dao.entries(id).map { it.accountId }.toSet()
            check(accounts.size == if (transaction.type == "TRANSFER") 2 else 1) { "账单流水异常" }
            accounts.forEach { accountId ->
                val prev = minOccurredByAccount[accountId]
                if (prev == null || transaction.occurredAt < prev) {
                    minOccurredByAccount[accountId] = transaction.occurredAt
                }
            }
        }
        require(openings.keys.all { it in minOccurredByAccount.keys }) { "期初确认包含无关账户" }
        minOccurredByAccount.forEach { (accountId, minOccurredAt) ->
            moveOpeningIfRequired(
                requireNotNull(foundation.account(accountId)) { "账户不存在" },
                minOccurredAt,
                openings[accountId],
            )
        }
        val now = System.currentTimeMillis()
        distinct.forEach { (id, expectedVersion) ->
            restoreInTransaction(id, expectedVersion, now, openings = emptyMap())
        }
    }

    private suspend fun restoreInTransaction(
        id: Long,
        expectedVersion: Long,
        now: Long,
        openings: Map<Long, OpeningConfirmation>,
    ) {
        val transaction = requireNotNull(dao.originalTransaction(id)?.checked()) { "账单不存在" }
        require(transaction.source in editableSources && transaction.type in deletableManualTypes) { "账单类型不支持" }
        check(transaction.version == expectedVersion && transaction.isDeleted) { "账单已更新，请重新打开" }
        val accounts = dao.entries(id).map { it.accountId }.toSet()
        check(accounts.size == if (transaction.type == "TRANSFER") 2 else 1) { "账单流水异常" }
        require(openings.keys.all { it in accounts }) { "期初确认包含无关账户" }
        accounts.forEach { accountId ->
            moveOpeningIfRequired(requireNotNull(foundation.account(accountId)) { "账户不存在" },
                transaction.occurredAt, openings[accountId])
        }
        check(dao.restore(id, expectedVersion, Math.addExact(expectedVersion, 1), now) == 1) { "账单已更新，请重新打开" }
        run {
            val recognitionDao = database.recognition()
            recognitionDao.tasksForTransaction(id)
                .filter { it.state == "DELETED" }
                .forEach { task ->
                    check(
                        recognitionDao.updateTaskLifecycleState(
                            id = task.id,
                            expectedVersion = task.version,
                            nextVersion = Math.addExact(task.version, 1L),
                            fromState = "DELETED",
                            toState = "SAVED",
                            now = now,
                        ) == 1,
                    ) { "识别任务状态已变化，请重试" }
                    rebindIdentitiesOnRestore(recognitionDao, task, id)
                }
        }
        // Restoring one expense can also reactivate other allocations on the same receipt.
        val affectedExpenses = dao.affectedReceiptIds(id).flatMap { reconcileCandidates(it) }
        accounts.forEach { requireNotNull(dao.balanceSource(it)).balance(Long.MAX_VALUE) }
        validateExpenseComponents(affectedExpenses + id)
    }

    internal fun liftTaskTradeIds(task: RecognitionTask, payload: AutomationDraftPayload): AutomationDraftPayload {
        val namespace = AutomationPlatform.fromPackage(task.sourcePackage)?.id?.uppercase() ?: return payload
        val (platformIds, merchantIds) = ImportOperationKeys.extractNamespaceTypedTradeIds(
            payload, task.extractedText, namespace, task.sourcePackage,
        )
        return payload.withScopedTradeIds(
            platformIds.map { ScopedTradeId(namespace, it) },
            merchantIds.map { ScopedTradeId(namespace, it) },
        )
    }

    internal suspend fun indexScopedNonRefundIdentities(
        taskId: String,
        payload: AutomationDraftPayload,
        transactionId: Long?,
    ) {
        val observedType = payload.observedTransactionType?.ifBlank { null } ?: payload.transactionType
        if (AutomationDraftPayload.isReceiptType(observedType)) return
        val recognitionDao = database.recognition()
        suspend fun indexPrimary(namespace: String, value: String) {
            val cleanNs = namespace.trim().uppercase().takeIf { it.isNotEmpty() } ?: return
            val cleanVal = value.trim().takeIf { it.isNotEmpty() } ?: return
            val existing = recognitionDao.findIdentity(cleanNs, RecognitionRepository.IDENTITY_TRADE_ID, cleanVal)
            if (existing != null) {
                val owner = recognitionDao.taskById(existing.taskId)
                if (owner == null || owner.state == RecognitionRepository.STATE_DELETED || owner.state == RecognitionRepository.STATE_DISMISSED) {
                    recognitionDao.deleteIdentitiesForTask(existing.taskId)
                    recognitionDao.deleteAliasesForTask(existing.taskId)
                    recognitionDao.deleteCandidateIndexForTask(existing.taskId)
                } else {
                    return
                }
            }
            recognitionDao.insertIdentity(
                RecognitionIdentity(cleanNs, RecognitionRepository.IDENTITY_TRADE_ID, cleanVal, taskId, transactionId),
            )
        }
        for ((namespace, tradeId) in payload.scopedPlatformTradeIds) {
            indexPrimary(namespace, tradeId)
        }
        for ((namespace, orderNo) in payload.scopedMerchantOrderNos) {
            val cleanNs = namespace.trim().uppercase().takeIf { it.isNotEmpty() } ?: continue
            val cleanOrder = orderNo.trim().takeIf { it.isNotEmpty() } ?: continue
            recognitionDao.insertAliasIndex(
                RecognitionAliasIndex(
                    namespace = cleanNs,
                    aliasKind = RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO,
                    aliasValue = cleanOrder,
                    taskId = taskId,
                ),
            )
        }
    }

    private suspend fun rebindIdentitiesOnRestore(
        recognitionDao: RecognitionDao,
        task: RecognitionTask,
        transactionId: Long,
    ) {
        val payload = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText) ?: return
        val namespace = AutomationPlatform.fromPackage(task.sourcePackage)?.id
            ?: RecognitionRepository.NAMESPACE_WECHAT
        suspend fun insertIfAbsent(targetNamespace: String, kind: String, value: String?) {
            val normalizedNamespace = targetNamespace.trim().uppercase().takeIf { it.isNotEmpty() } ?: return
            val normalized = value?.trim()?.takeIf { it.isNotEmpty() } ?: return
            // Linked identities can include original payment numbers under REFUND_TRADE_ID.
            val normalizedKind = when (val key = kind.trim()) {
                RecognitionRepository.IDENTITY_REFUND_TRADE_ID ->
                    if (payload.tradeIdIsPrimaryRefundId && normalized == payload.tradeId?.trim()) key
                    else RecognitionRepository.ALIAS_REFUND_ORIGIN_TRADE_ID
                "" -> return
                else -> key
            }
            if (normalizedKind in setOf(
                    RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO,
                    RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS,
                    RecognitionRepository.ALIAS_REFUND_ORIGIN_TRADE_ID,
                )
            ) {
                recognitionDao.insertAliasIndex(
                    RecognitionAliasIndex(
                        namespace = normalizedNamespace,
                        aliasKind = normalizedKind,
                        aliasValue = normalized,
                        taskId = task.id,
                    ),
                )
                return
            }
            if (normalizedKind != RecognitionRepository.IDENTITY_TRADE_ID &&
                normalizedKind != RecognitionRepository.IDENTITY_REFUND_TRADE_ID
            ) {
                return
            }
            val existing = recognitionDao.findIdentity(normalizedNamespace, normalizedKind, normalized)
            if (existing != null) {
                val owner = recognitionDao.taskById(existing.taskId)
                if (owner == null || owner.state == RecognitionRepository.STATE_DELETED || owner.state == RecognitionRepository.STATE_DISMISSED) {
                    recognitionDao.deleteIdentitiesForTask(existing.taskId)
                    recognitionDao.deleteAliasesForTask(existing.taskId)
                    recognitionDao.deleteCandidateIndexForTask(existing.taskId)
                } else {
                    return
                }
            }
            recognitionDao.insertIdentity(
                RecognitionIdentity(
                    namespace = normalizedNamespace,
                    identityKind = normalizedKind,
                    identityValue = normalized,
                    taskId = task.id,
                    transactionId = transactionId,
                ),
            )
        }
        val normalizedTradeId = ImportOperationKeys.hostTradeId(payload, namespace)
        val observedTxType = payload.observedTransactionType?.ifBlank { null }
        val isReceipt = observedTxType != null && AutomationDraftPayload.isReceiptType(observedTxType)
        val allowNonReceiptExactTimeKey = !isReceipt && payload.hasExactObservedTimeSeconds
        val allowExactTimeKey = if (isReceipt) payload.timeEvidenced else allowNonReceiptExactTimeKey
        val isFallbackOnlyMerchantTrade = normalizedTradeId != null &&
            isReceipt &&
            ImportOperationKeys.isPayloadTradeIdFallbackMerchantOnly(payload, namespace, task.extractedText)
        val isNonRefundMerchantOnly = !isReceipt &&
            normalizedTradeId != null &&
            ImportOperationKeys.isNonRefundTradeIdMerchantOnly(
                payload, namespace, normalizedTradeId, task.sourcePackage, task.extractedText,
            )
        payload.linkedIdentities.forEach { linked ->
            if (linked.identityKind != RecognitionRepository.IDENTITY_CAPTURE_EVENT) {
                val cleanValue = linked.identityValue.trim()
                val linkedFallbackOnly = isReceipt &&
                    ImportOperationKeys.isPayloadTradeIdFallbackMerchantOnly(payload, linked.namespace, task.extractedText)
                val derivedOfLinked = if (linkedFallbackOnly &&
                    linked.namespace.equals(AutomationPlatform.ALIPAY.id, ignoreCase = true) &&
                    normalizedTradeId != null
                ) {
                    ImportOperationKeys.alipayRefundOriginFromTradeId(normalizedTradeId)
                } else {
                    null
                }
                if (linked.identityKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID &&
                    linkedFallbackOnly &&
                    derivedOfLinked != null &&
                    cleanValue == derivedOfLinked
                ) {
                    return@forEach
                }
                val restoredKind = when {
                    linked.identityKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID &&
                        normalizedTradeId != null &&
                        cleanValue == normalizedTradeId &&
                        linkedFallbackOnly ->
                        RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS
                    linked.identityKind == RecognitionRepository.IDENTITY_TRADE_ID &&
                        !isReceipt &&
                        ImportOperationKeys.isNonRefundTradeIdMerchantOnly(
                            payload, linked.namespace, cleanValue, task.sourcePackage, task.extractedText,
                        ) ->
                        RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO
                    else -> linked.identityKind
                }
                if (restoredKind == RecognitionRepository.IDENTITY_EXACT_TIME_AMOUNT &&
                    observedTxType != null &&
                    !allowExactTimeKey
                ) {
                    return@forEach
                }
                insertIfAbsent(linked.namespace, restoredKind, linked.identityValue)
            }
        }
        val hasRecordedTradeId = payload.linkedIdentities.any { linked ->
            val kindMatches = when {
                isFallbackOnlyMerchantTrade -> linked.identityKind == RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS
                isNonRefundMerchantOnly -> linked.identityKind == RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO
                else -> linked.identityKind == RecognitionRepository.IDENTITY_TRADE_ID ||
                    linked.identityKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID
            }
            kindMatches &&
                (linked.namespace == namespace || (normalizedTradeId != null && linked.identityValue == normalizedTradeId))
        }
        if (!hasRecordedTradeId && normalizedTradeId != null && observedTxType != null) {
            val tradeIdentityKind = when {
                isNonRefundMerchantOnly -> RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO
                !AutomationDraftPayload.isReceiptType(observedTxType) -> RecognitionRepository.IDENTITY_TRADE_ID
                isFallbackOnlyMerchantTrade -> RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS
                else -> RecognitionRepository.IDENTITY_REFUND_TRADE_ID
            }
            insertIfAbsent(namespace, tradeIdentityKind, normalizedTradeId)
        }
        indexScopedNonRefundIdentities(task.id, liftTaskTradeIds(task, payload), transactionId)
        val candTxType = payload.observedTransactionType?.ifBlank { null } ?: payload.transactionType
        val obsAmt = payload.observedAmountMinor
        val obsDisc = payload.discountMinor.coerceAtLeast(0L)
        val obsOrig = if (obsAmt != null) {
            if (obsDisc > 0L) runCatching { Math.addExact(obsAmt, obsDisc) }.getOrNull() ?: obsAmt else obsAmt
        } else null
        recognitionDao.upsertCandidateIndex(
            RecognitionCandidateIndex(
                taskId = task.id,
                namespace = namespace,
                txType = candTxType,
                observedAmountMinor = obsAmt,
                observedOriginalMinor = obsOrig,
                observedTimeMs = payload.observedOccurredAt,
                timeHasSeconds = payload.hasExactObservedTimeSeconds,
                captureAt = task.captureAt,
                normalizedMerchant = RecognitionIdentityHelpers.normalizeHistoryMatchMerchant(payload.observedMerchant),
                syntheticKey = payload.syntheticDedupKey?.trim()?.takeIf { it.isNotEmpty() },
            ),
        )
    }

    suspend fun batchPermanentDeleteImpact(ids: List<Long>): BatchPermanentDeleteImpact = database.withTransaction {
        val idSet = ids.toSet()
        val impacts = linkedMapOf<Long, ReceiptImpact>()
        val blocked = mutableListOf<String>()
        idSet.forEach { id ->
            val tx = dao.originalTransaction(id)?.checked() ?: return@forEach
            if (dao.hasFeeDependents(id)) {
                blocked.add("${tx.merchant ?: tx.note ?: "账单"}（仍有其他账单引用）")
            } else if (tx.type in receiptTypes) {
                val externalExpenses = dao.affectedExpenseIds(id).filter { it !in idSet }
                if (externalExpenses.isNotEmpty()) {
                    blocked.add("${tx.merchant ?: tx.note ?: "到账"}（仍关联未选中消费）")
                }
            }
            dao.receiptImpact(id).forEach { row ->
                val checked = row.checked()
                if (checked.receiptId !in idSet) {
                    impacts.putIfAbsent(checked.receiptId, checked)
                }
            }
        }
        BatchPermanentDeleteImpact(impacts.values.toList(), blocked)
    }

    suspend fun permanentlyDelete(id: Long, expectedVersion: Long) = database.withTransaction {
        permanentlyDeleteInTransaction(id, expectedVersion)
    }

    suspend fun permanentlyDeleteBatch(items: List<Pair<Long, Long>>) = database.withTransaction {
        val distinct = items.distinctBy { it.first }
        require(distinct.isNotEmpty()) { "请先选择账单" }
        val typesById = mutableMapOf<Long, String?>()
        for ((id, _) in distinct) {
            typesById[id] = dao.originalTransaction(id)?.checked()?.type
        }
        val ordered = distinct.sortedBy { (id, _) ->
            if (typesById[id] in receiptTypes) 1 else 0
        }
        for ((id, expectedVersion) in ordered) {
            permanentlyDeleteInTransaction(id, expectedVersion)
        }
    }

    private suspend fun permanentlyDeleteInTransaction(id: Long, expectedVersion: Long) {
        val transaction = requireNotNull(dao.originalTransaction(id)?.checked()) { "账单不存在" }
        require(transaction.source in editableSources && transaction.type in deletableManualTypes) { "账单类型不支持" }
        check(transaction.isDeleted && transaction.version == expectedVersion) { "账单已更新，请重新打开" }
        check(!dao.hasFeeDependents(id)) { "仍有其他账单引用此账单，不能永久删除" }
        val affectedExpenses = dao.affectedExpenseIds(id)
        val affectedReceipts = dao.affectedReceiptIds(id)
        if (transaction.type in receiptTypes) {
            check(affectedReceipts.isEmpty()) { "到账仍有关联候选，请先明确处理分配" }
        }
        run {
            val recognitionDao = database.recognition()
            recognitionDao.tasksForTransaction(id).forEach { task ->
                recognitionDao.deleteIdentitiesForTask(task.id)
                recognitionDao.deleteAliasesForTask(task.id)
                recognitionDao.deleteCandidateIndexForTask(task.id)
                recognitionDao.deleteTaskById(task.id)
            }
        }
        check(dao.permanentlyDelete(id, expectedVersion) == 1) { "账单已更新，请重新打开" }
        validateExpenseComponents(affectedExpenses - id)
    }

    internal suspend fun applyReview(
        changes: List<ReviewChange>,
        expectedCategories: Map<Long, String> = emptyMap(),
        reverting: Boolean = false,
    ): List<ReviewChange> = database.withTransaction {
        expectedCategories.forEach { (id, name) ->
            check(foundation.category(id)?.name == name) { "分类已变化，请重新预览" }
        }
        require(changes.isNotEmpty() && changes.distinctBy { it.id }.size == changes.size) { "请检查所选账单" }
        val now = System.currentTimeMillis()
        changes.map { change ->
            val tx = requireNotNull(dao.liveTransaction(change.id)?.checked()) { "账单已删除，未应用修改" }
            require(tx.source in editableSources && tx.type in setOf("EXPENSE", "INCOME")) { "仅支持普通收支" }
            check(tx.version == change.version) { "账单已变化，未应用修改" }
            if (tx.categoryId != change.categoryId) validateCategory(change.categoryId, tx.type, allowHistoricalRoot = reverting)
            val next = Math.addExact(tx.version, 1L)
            check(dao.updateReviewedFields(tx.id, tx.version, next, change.categoryId, change.note, now) == 1) {
                "账单已变化，未应用修改"
            }
            ReviewChange(tx.id, next, tx.categoryId, tx.note)
        }
    }

    suspend fun updateCategoryBatch(
        items: List<Pair<Long, Long>>,
        direction: String,
        categoryId: Long?,
    ) = database.withTransaction {
        val distinct = items.distinctBy { it.first }
        require(distinct.isNotEmpty()) { "请先选择账单" }
        require(direction in setOf("EXPENSE", "INCOME")) { "仅支持支出或收入账单批量修改分类" }
        validateCategory(categoryId, direction)
        val now = System.currentTimeMillis()
        distinct.forEach { (id, expectedVersion) ->
            val tx = requireNotNull(dao.liveTransaction(id)?.checked()) { "账单不存在或已删除" }
            require(tx.source in editableSources && tx.type == direction) { "所选账单包含不同类型，无法统一修改分类" }
            check(tx.version == expectedVersion) { "账单已更新，请重新打开" }
            check(
                dao.updateCategory(
                    id = id,
                    expectedVersion = expectedVersion,
                    nextVersion = Math.addExact(expectedVersion, 1),
                    categoryId = categoryId,
                    updatedAt = now,
                ) == 1,
            ) { "账单已更新，请重新打开" }
        }
    }

    suspend fun updateExclusionFlagsBatch(
        items: List<Pair<Long, Long>>,
        excludeFromStats: Boolean?,
        excludeFromBudget: Boolean?,
    ) = database.withTransaction {
        val distinct = items.distinctBy { it.first }
        require(distinct.isNotEmpty()) { "请先选择账单" }
        require(excludeFromStats != null || excludeFromBudget != null) { "请至少选择一项要修改的计入设置" }
        val now = System.currentTimeMillis()
        var eligibleCount = 0
        distinct.forEach { (id, expectedVersion) ->
            val tx = requireNotNull(dao.liveTransaction(id)?.checked()) { "账单不存在或已删除" }
            require(tx.source in editableSources) { "账单类型不支持" }
            check(tx.version == expectedVersion) { "账单已更新，请重新打开" }
            val statsEligible = excludeFromStats != null && tx.type in setOf("EXPENSE", "INCOME")
            val budgetEligible = excludeFromBudget != null && tx.type == "EXPENSE"
            if (!statsEligible && !budgetEligible) return@forEach
            eligibleCount++
            val (nextStats, nextBudget) = normalizeExclusionFlags(
                tx.type,
                if (statsEligible) excludeFromStats else tx.excludeFromStats,
                if (budgetEligible) excludeFromBudget else tx.excludeFromBudget,
            )
            if (nextStats != tx.excludeFromStats || nextBudget != tx.excludeFromBudget) {
                check(
                    dao.updateExclusionFlags(
                        id = id,
                        expectedVersion = expectedVersion,
                        nextVersion = Math.addExact(expectedVersion, 1),
                        excludeFromStats = nextStats,
                        excludeFromBudget = nextBudget,
                        updatedAt = now,
                    ) == 1,
                ) { "账单已更新，请重新打开" }
            }
        }
        require(eligibleCount > 0) { "所选账单均不支持修改收支或预算计入设置" }
    }

    private suspend fun reconcileCandidates(receiptId: Long): List<Long> {
        val rows = dao.allocationsForReceipt(receiptId).map { it.checked() }
        if (rows.isEmpty()) return emptyList()
        val source = requireNotNull(dao.originalTransaction(receiptId)?.checked()) { "到账不存在" }
        val validReceiptType = source.type in receiptTypes
        fun legal(row: AllocationRow) = validReceiptType && row.expenseType == "EXPENSE" &&
            row.amountMinor > 0 &&
            (source.type != "REIMBURSEMENT" && source.type != "AA_RECEIPT" || row.hasSettlementCase)
        var remaining = receiptCapacity(source)
        rows.filter { it.linkState == "ACTIVE" && !it.receiptDeleted && !it.expenseDeleted }.forEach {
            check(legal(it)) {
                "有效分配异常"
            }
            remaining = Math.subtractExact(remaining, it.amountMinor)
            check(remaining >= 0) { "到账有效分配超出实收" }
        }
        val candidates = rows.filter { it.linkState in candidateStates }
        var sufficient = true
        for (row in candidates) {
            if (!legal(row)) continue
            if (row.amountMinor > remaining) {
                sufficient = false
                break
            }
            remaining = Math.subtractExact(remaining, row.amountMinor)
        }
        candidates.forEach { row ->
            val state = if (source.isDeleted || row.expenseDeleted) "SUSPENDED"
                else if (sufficient && legal(row)) "ACTIVE" else "CONFLICT"
            check(dao.setCandidateState(receiptId, row.expenseId, state) == 1) { "分配候选已更新" }
        }
        return rows.map { it.expenseId }
    }

    private suspend fun validateExpenseComponents(ids: Collection<Long>) {
        ids.distinct().forEach { id ->
            val row = dao.expenseComponents(id) ?: return@forEach
            val net = row.project().temporaryNetMinor
            val reimbursement = dao.settlementCases(id).firstOrNull { it.value.kind == "REIMBURSEMENT" }?.checked()
                ?: return@forEach
            val covered = net <= 0
            if ((covered && reimbursement.status == "OPEN") || (!covered && reimbursement.autoClosed)) {
                check(dao.updateSettlementStatus(id, reimbursement.kind, reimbursement.status,
                    if (covered) "CLOSED" else "OPEN", if (covered) System.currentTimeMillis() else null,
                    reimbursement.version, Math.addExact(reimbursement.version, 1), covered) == 1) { "事项已变化" }
            }
        }
    }

    suspend fun saveExpense(draft: ExpenseDraft, opening: OpeningConfirmation? = null,
                            settlements: SettlementFlags = SettlementFlags()): Long =
        saveManualTransaction(draft, "EXPENSE", opening, settlements)

    suspend fun saveIncome(draft: ExpenseDraft, opening: OpeningConfirmation? = null): Long =
        saveManualTransaction(draft, "INCOME", opening)

    suspend fun saveReceipt(draft: ReceiptDraft, opening: OpeningConfirmation? = null): Long = database.withTransaction {
        saveReceiptInTransaction(draft, opening, source = "MANUAL")
    }

    internal suspend fun saveReceiptInTransaction(
        draft: ReceiptDraft,
        opening: OpeningConfirmation? = null,
        source: String = "MANUAL",
    ): Long {
        require(source in editableSources) { "不支持的账单来源" }
        require(draft.parts.isEmpty() || (draft.expenseId == null && draft.allocatedMinor == null &&
            !draft.keepAllocations && !draft.endSettlement)) { "请只选择一种分配方式" }
        draft.parts.checkedTotal(draft.amount)
        val note = draft.note?.trim()?.takeIf(String::isNotEmpty)
        val now = System.currentTimeMillis()
        val value = BusinessTransaction(operationKey = draft.operationKey, type = draft.type,
            settlementMinor = draft.amount,
            occurredAt = draft.occurredAt, utcOffsetMin = draft.utcOffsetMin, timePrecision = draft.timePrecision,
            note = note, source = source, createdAt = now, updatedAt = now)
        val previous = dao.byOperation(draft.operationKey)?.checked()
        if (previous != null) {
            val entries = dao.entries(previous.id)
            val links = dao.receiptLinks(previous.id).map { it.checked() }
            check(previous == value.copy(id = previous.id, createdAt = previous.createdAt, updatedAt = previous.updatedAt) &&
                entries.size == 1 && entries.single().accountId == draft.accountId &&
                entries.single().role == "SINGLE" && entries.single().deltaMinor == draft.amount &&
                // A soft-deleted expense suspends its link without changing the original receipt request.
                links.associate { it.expenseId to it.amountMinor } ==
                    (draft.parts.associate { it.expenseId to it.amountMinor } +
                        listOfNotNull(draft.expenseId?.let { it to draft.allocatedMinor }))) {
                "该操作已保存，内容已变更，请重新打开账单"
            }
            val ended = draft.parts.filter { it.endSettlement }.map { it.expenseId } +
                listOfNotNull(draft.expenseId.takeIf { draft.endSettlement })
            for (expenseId in ended) {
                val kind = if (draft.type == "REIMBURSEMENT") "REIMBURSEMENT" else "AA"
                check(dao.settlementCases(expenseId).any {
                    it.value.kind == kind && it.value.status == "CLOSED" && !it.value.autoClosed
                }) { "事项已变更，请重新打开账单" }
            }
            normalizeTagNames(draft.tagNames)?.let { expectedTags ->
                check(dao.tagsForTransaction(previous.id).map { it.name }.toSet() == expectedTags.toSet()) {
                    "该操作已保存，内容已变更，请重新打开账单"
                }
            }
            return previous.id
        }
        val account = validateReceiptDraft(draft, null)
        require(!account.archived) { "请选择启用的账户" }
        moveOpeningIfRequired(account, draft.occurredAt, opening)
        val id = dao.insertTransaction(value)
        dao.insertEntry(AccountEntry(transactionId = id, accountId = account.id, role = "SINGLE", deltaMinor = draft.amount))
        syncTransactionTagsInTransaction(id, draft.tagNames, replaceExisting = false)
        if (draft.expenseId != null) {
            ensureSettlementOpen(draft.expenseId, draft.type)
            validateReimbursementAllocation(draft.expenseId, draft.type, requireNotNull(draft.allocatedMinor))
            dao.insertAllocation(ConsumptionAllocation(id, draft.expenseId, requireNotNull(draft.allocatedMinor)))
        }
        endReceiptSettlement(draft)
        for (part in draft.parts) {
            val target = requireNotNull(dao.liveTransaction(part.expenseId)?.checked()) { "原消费不存在或已删除" }
            require(target.type == "EXPENSE" && target.source in editableSources) { "请选择支出账单" }
            check(target.version == part.expenseVersion) { "消费已变化，请重新选择" }
            ensureSettlementOpen(target.id, draft.type)
            validateReimbursementAllocation(target.id, draft.type, part.amountMinor)
            dao.insertAllocation(ConsumptionAllocation(id, target.id, part.amountMinor))
            if (part.endSettlement) endReceiptSettlement(draft.copy(expenseId = target.id, endSettlement = true))
        }
        requireNotNull(dao.balanceSource(account.id)).balance(Long.MAX_VALUE)
        validateExpenseComponents(listOfNotNull(draft.expenseId) + draft.parts.map { it.expenseId })
        return id
    }

    suspend fun editReceipt(id: Long, expectedVersion: Long, draft: ReceiptDraft,
                            opening: OpeningConfirmation? = null): Long = database.withTransaction {
        require(draft.parts.isEmpty()) { "请在管理分配中批量修改" }
        val previous = requireNotNull(dao.liveTransaction(id)?.checked()) { "到账不存在或已删除" }
        if (draft.type != previous.type) {
            require(draft.expenseId != id) { "不能关联自身作为原消费" }
            val account = validateReceiptDraft(draft, dao.entries(id).firstOrNull()?.accountId)
            convertTransaction(previous, expectedVersion, draft.type, draft.operationKey,
                ExpenseDraft(draft.operationKey, account.id, draft.amount, draft.occurredAt,
                    draft.utcOffsetMin, note = draft.note, timePrecision = draft.timePrecision, tagNames = draft.tagNames),
                openings = opening?.let { mapOf(account.id to it) }.orEmpty())
            draft.expenseId?.let { expenseId ->
                ensureSettlementOpen(expenseId, draft.type)
                val amount = requireNotNull(draft.allocatedMinor)
                validateReimbursementAllocation(expenseId, draft.type, amount)
                dao.insertAllocation(ConsumptionAllocation(id, expenseId, amount))
                val target = requireNotNull(dao.liveTransaction(expenseId)?.checked())
                check(dao.bumpVersion(expenseId, target.version, Math.addExact(target.version, 1), System.currentTimeMillis()) == 1) {
                    "关联消费已变化，请重新打开"
                }
            }
            endReceiptSettlement(draft)
            validateExpenseComponents(listOfNotNull(draft.expenseId))
            return@withTransaction id
        }
        require(previous.source in editableSources && previous.type in receiptTypes) { "此账单不能在本步编辑" }
        require(draft.operationKey == previous.operationKey) { "到账操作标识不可更改" }
        check(previous.version == expectedVersion) { "账单已更新，请重新打开后编辑" }
        val oldEntry = dao.entries(id).single().also { require(it.role == "SINGLE" && it.deltaMinor > 0) { "到账流水异常" } }
        val account = validateReceiptDraft(draft, oldEntry.accountId)
        val links = dao.receiptLinks(id).map { it.checked() }
        val oldLink = links.singleOrNull()
        val hasCandidates = links.any { it.linkState != "ACTIVE" || it.expenseDeleted }
        val allocationChange = if (links.size > 1 || (hasCandidates && draft.keepAllocations)) {
            require(draft.expenseId == null && draft.allocatedMinor == null) {
                if (links.size > 1) "多笔归属请在管理分配中修改" else "此到账有关联候选，请先处理后再修改归属"
            }
            false
        } else oldLink?.expenseId != draft.expenseId || oldLink?.amountMinor != draft.allocatedMinor
        if (allocationChange) {
            require(links.size <= 1 && !hasCandidates) {
                "此到账有关联候选，请先处理后再修改归属"
            }
            dao.removeReceiptAllocations(id)
        }
        val incomeMinor = dao.receiptIncome(id)?.checked()?.amountMinor ?: 0
        require(Math.addExact(activeAllocationTotal(previous), incomeMinor) <= draft.amount) {
            "实收不能低于已有分配与收入归类金额"
        }
        moveOpeningIfRequired(account, draft.occurredAt, opening)
        val financialChange = draft.amount != previous.settlementMinor
        val accountingChange = financialChange || account.id != oldEntry.accountId ||
            draft.occurredAt != previous.occurredAt || draft.utcOffsetMin != previous.utcOffsetMin ||
            draft.timePrecision != previous.timePrecision
        if (financialChange) check(dao.removeSingleEntry(oldEntry.id, id) == 1) { "原流水已变化" }
        val nextVersion = Math.addExact(expectedVersion, 1)
        val now = System.currentTimeMillis()
        val note = draft.note?.trim()?.takeIf(String::isNotEmpty)
        val changed = if (financialChange) dao.updateManualFinancial(id, expectedVersion, nextVersion, previous.type,
            draft.amount, draft.occurredAt, draft.utcOffsetMin, draft.timePrecision,
            null, null, note, now)
        else dao.updateManualSameAmount(id, expectedVersion, nextVersion, previous.type,
            draft.occurredAt, draft.utcOffsetMin, draft.timePrecision, null, null, note, now)
        check(changed == 1) { "账单已更新，请重新打开后编辑" }
        if (financialChange) dao.insertEntry(oldEntry.copy(accountId = account.id, deltaMinor = draft.amount,
            reconciled = false, reconciledAt = null))
        else if (oldEntry.accountId != account.id) check(dao.rewriteSingleEntry(oldEntry.id, id, account.id, draft.amount) == 1) { "原流水已变化" }
        else if (accountingChange) check(dao.resetSingleReconciliation(oldEntry.id, id) == 1) { "原流水已变化" }
        if (allocationChange && draft.expenseId != null) {
            ensureSettlementOpen(draft.expenseId, draft.type, editingAllocation = oldLink?.expenseId == draft.expenseId)
            validateReimbursementAllocation(draft.expenseId, draft.type, requireNotNull(draft.allocatedMinor),
                preserveUpTo = oldLink?.amountMinor?.takeIf { oldLink.expenseId == draft.expenseId } ?: 0)
            dao.insertAllocation(ConsumptionAllocation(id, draft.expenseId, requireNotNull(draft.allocatedMinor)))
        }
        endReceiptSettlement(draft)
        syncTransactionTagsInTransaction(id, draft.tagNames, replaceExisting = true)
        if (allocationChange) {
            (listOfNotNull(oldLink?.expenseId) + listOfNotNull(draft.expenseId)).distinct().forEach { expenseId ->
                val current = requireNotNull(dao.liveTransaction(expenseId)?.checked()) { "关联消费不存在或已删除" }
                check(dao.bumpVersion(expenseId, current.version, Math.addExact(current.version, 1), now) == 1) {
                    "关联消费已变化，请重新打开"
                }
            }
        }
        val updated = requireNotNull(dao.liveTransaction(id)?.checked())
        check(activeAllocationTotal(updated) <= receiptCapacity(updated)) { "分配总额超过可用到账余额" }
        setOf(oldEntry.accountId, account.id).forEach { requireNotNull(dao.balanceSource(it)).balance(Long.MAX_VALUE) }
        validateExpenseComponents(links.map { it.expenseId } + listOfNotNull(draft.expenseId))
        id
    }

    private suspend fun validateReceiptDraft(draft: ReceiptDraft, oldAccountId: Long?): Account {
        require(draft.operationKey.isNotBlank() && draft.type in receiptTypes) { "到账类型或操作标识无效" }
        require(draft.amount > 0 && draft.utcOffsetMin in -840..840 &&
            draft.timePrecision in listOf("EXACT", "MINUTE", "DAY")) { "到账金额或时间无效" }
        require((draft.expenseId == null && draft.allocatedMinor == null) ||
            (draft.expenseId != null && draft.allocatedMinor != null && draft.allocatedMinor > 0 && draft.allocatedMinor <= draft.amount)) {
            "分配金额须为正且不超过实收"
        }
        val account = requireNotNull(foundation.account(draft.accountId)) { "账户不存在" }
        require(account.nature == "ASSET") { "请选择资产收款账户" }
        require(!account.archived || account.id == oldAccountId) { "请选择启用的收款账户" }
        draft.expenseId?.let { expenseId ->
            val expense = requireNotNull(dao.liveTransaction(expenseId)?.checked()) { "原消费不存在或已删除" }
            require(expense.type == "EXPENSE") { "请选择支出账单" }
        }
        return account
    }

    private suspend fun validateReimbursementAllocation(expenseId: Long, type: String, amount: Long,
                                                        existingAmount: Long = 0, preserveUpTo: Long = existingAmount) {
        if (type != "REIMBURSEMENT" || amount <= preserveUpTo) return
        val current = requireNotNull(dao.expenseComponents(expenseId)).project().temporaryNetMinor
        require(amount <= Math.addExact(current, existingAmount)) { "分配金额超过原消费当前未冲减金额，余款可暂不分配" }
    }

    suspend fun editManual(id: Long, expectedVersion: Long, draft: ExpenseDraft,
                           opening: OpeningConfirmation? = null,
                           settlements: SettlementFlags = SettlementFlags(),
                           targetType: String? = null): Long = database.withTransaction {
        val previous = requireNotNull(dao.liveTransaction(id)?.checked()) { "账单不存在或已删除" }
        if (targetType != null && targetType != previous.type) {
            require(targetType in setOf("EXPENSE", "INCOME")) { "目标账单类型无效" }
            convertTransaction(previous, expectedVersion, targetType, draft.operationKey, draft, settlements = settlements,
                openings = opening?.let { mapOf(draft.accountId to it) }.orEmpty())
            return@withTransaction id
        }
        check(previous.version == expectedVersion) { "账单已更新，请重新打开后编辑" }
        require(previous.type in listOf("EXPENSE", "INCOME") && previous.source in editableSources) { "此账单不能在本步编辑" }
        require(previous.type == "EXPENSE" || settlements.kinds().isEmpty()) { "收入不能标记结算事项" }
        require(previous.type == "EXPENSE" || !draft.excludeFromBudget) { "收入不支持不计入预算" }
        require(draft.discountMinor >= 0L) { "优惠金额不能为负" }
        require(previous.type == "EXPENSE" || draft.discountMinor == 0L) { "收入不支持优惠金额" }
        require(draft.amount > 0L) { "金额必须大于0" }
        require(draft.utcOffsetMin in -840..840) { "交易时区无效" }
        require(draft.timePrecision in listOf("EXACT", "MINUTE", "DAY")) { "交易时间精度无效" }
        val oldEntry = dao.entries(id).single().also { require(it.role == "SINGLE") { "账单流水异常" } }
        val oldItems = dao.items(id)
        val normalizedItems = draft.items.map { it.copy(name = it.name.trim()) }
        require(previous.type == "EXPENSE" || normalizedItems.isEmpty()) { "收入不能包含商品" }
        require(normalizedItems.all { it.name.isNotEmpty() }) { "商品名称不能为空" }
        val target = requireNotNull(foundation.account(draft.accountId)) { "账户不存在" }
        require(target.nature == "ASSET") { "请选择资产账户" }
        require(!target.archived || target.id == oldEntry.accountId) { "请选择启用的账户" }
        if (draft.categoryId != previous.categoryId) validateCategory(draft.categoryId, previous.type)
        val oldItemCategories = oldItems.mapNotNull { it.categoryId }.toSet()
        normalizedItems.filter { it.categoryId != null && it.categoryId !in oldItemCategories }
            .forEach { validateCategory(it.categoryId, "EXPENSE") }

        val oldAccountId = oldEntry.accountId
        val financialChange = draft.amount != previous.settlementMinor
        val accountingChange = financialChange || oldAccountId != target.id || draft.occurredAt != previous.occurredAt ||
            draft.utcOffsetMin != previous.utcOffsetMin || draft.timePrecision != previous.timePrecision
        val delta = if (previous.type == "EXPENSE") Money.negate(draft.amount) else draft.amount
        val nextVersion = Math.addExact(expectedVersion, 1)
        val merchant = draft.merchant?.trim()?.takeIf(String::isNotEmpty)
        val note = draft.note?.trim()?.takeIf(String::isNotEmpty)
        moveOpeningIfRequired(target, draft.occurredAt, opening)
        if (financialChange) check(dao.removeSingleEntry(oldEntry.id, id) == 1) { "原流水已变化" }
        val effectiveDiscount = if (previous.type == "EXPENSE") draft.discountMinor else 0L
        val changed = if (financialChange) dao.updateManualFinancial(id, expectedVersion, nextVersion,
            previous.type, draft.amount, draft.occurredAt, draft.utcOffsetMin,
            draft.timePrecision, draft.categoryId, merchant, note, System.currentTimeMillis(),
            excludeFromStats = draft.excludeFromStats, excludeFromBudget = draft.excludeFromBudget,
            discountMinor = effectiveDiscount)
        else dao.updateManualSameAmount(id, expectedVersion, nextVersion, previous.type,
            draft.occurredAt, draft.utcOffsetMin, draft.timePrecision, draft.categoryId, merchant, note,
            System.currentTimeMillis(),
            excludeFromStats = draft.excludeFromStats, excludeFromBudget = draft.excludeFromBudget,
            discountMinor = effectiveDiscount)
        check(changed == 1) { "账单已更新，请重新打开后编辑" }
        draft.location?.let { updateBillLocation(id, it) }
        if (financialChange) dao.insertEntry(oldEntry.copy(accountId = target.id, deltaMinor = delta,
            reconciled = false, reconciledAt = null))
        else if (oldAccountId != target.id) check(dao.rewriteSingleEntry(oldEntry.id, id, target.id, delta) == 1) { "原流水已变化" }
        else if (accountingChange) check(dao.resetSingleReconciliation(oldEntry.id, id) == 1) { "原流水已变化" }
        val oldSimpleItems = oldItems.map { ExpenseItem(it.productName, it.categoryId) }
        if (oldSimpleItems != normalizedItems) {
            dao.removeItems(id)
            dao.insertItems(normalizedItems.mapIndexed { index, item ->
                TransactionItem(transactionId = id, lineNo = Math.addExact(index, 1),
                    productName = item.name, categoryId = item.categoryId, source = "MANUAL")
            })
        }
        syncTransactionTagsInTransaction(id, draft.tagNames, replaceExisting = true)
        if (previous.source == "AUTOMATION") {
            learnAutomationEditInTransaction(
                transactionId = id,
                direction = previous.type,
                merchant = merchant,
                categoryId = draft.categoryId,
                previousNote = previous.note,
                newNote = note,
            )
        }
        (setOf(oldAccountId, target.id)).forEach { accountId ->
            requireNotNull(dao.balanceSource(accountId)).balance(Long.MAX_VALUE)
        }
        if (previous.type == "EXPENSE") {
            if (draft.amount != previous.settlementMinor) {
                val aa = dao.settlementCases(id).map { it.checked() }.firstOrNull { it.aaParticipants != null }
                if (aa != null) {
                    val split = AaSplit(draft.amount, requireNotNull(aa.aaParticipants))
                    check(dao.updateSettlementExpected(id, "AA", aa.version, Math.addExact(aa.version, 1),
                        split.expectedMinor, split.participants) == 1) { "AA 事项已变化，请重新打开" }
                }
            }
            addSelectedSettlementCases(id, settlements, draft.amount)
            dao.affectedReceiptIds(id).forEach { receiptId ->
                dao.liveTransaction(receiptId)?.checked()?.let { receipt ->
                    check(activeAllocationTotal(receipt) <= receiptCapacity(receipt)) { "到账有效分配超出可用余额" }
                }
            }
            validateExpenseComponents(listOf(id))
        }
        id
    }

    suspend fun editTransfer(id: Long, expectedVersion: Long, draft: TransferDraft,
                             openings: Map<Long, OpeningConfirmation> = emptyMap()): Long = database.withTransaction {
        val previous = requireNotNull(dao.liveTransaction(id)?.checked()) { "账单不存在或已删除" }
        if (previous.type != "TRANSFER") {
            convertTransaction(previous, expectedVersion, "TRANSFER", draft.operationKey,
                ExpenseDraft(draft.operationKey, draft.fromAccountId, draft.amount, draft.occurredAt,
                    draft.utcOffsetMin, note = draft.note, timePrecision = draft.timePrecision, tagNames = draft.tagNames),
                toAccountId = draft.toAccountId, openings = openings)
            return@withTransaction id
        }
        check(previous.version == expectedVersion) { "账单已更新，请重新打开后编辑" }
        require(previous.type == "TRANSFER" && previous.source in editableSources) { "此账单不能在本步编辑" }
        require(draft.amount > 0L && draft.amount != Long.MIN_VALUE) { "转账金额必须大于0" }
        require(draft.utcOffsetMin in -840..840 && draft.timePrecision in listOf("EXACT", "MINUTE", "DAY")) { "交易时间无效" }
        require(draft.fromAccountId != draft.toAccountId) { "转出和转入账户不能相同" }
        val entries = dao.entries(id)
        require(entries.size == 2 && entries.map { it.role }.toSet() == setOf("TRANSFER_OUT", "TRANSFER_IN") && dao.items(id).isEmpty()) { "转账流水异常" }
        val oldOut = entries.single { it.role == "TRANSFER_OUT" }
        val oldIn = entries.single { it.role == "TRANSFER_IN" }
        val from = requireNotNull(foundation.account(draft.fromAccountId)) { "转出账户不存在" }
        val to = requireNotNull(foundation.account(draft.toAccountId)) { "转入账户不存在" }
        require(from.nature == "ASSET" && to.nature == "ASSET") { "转账双方须为资产账户" }
        require((!from.archived || from.id == oldOut.accountId) && (!to.archived || to.id == oldIn.accountId)) { "请选择启用的账户" }
        require(openings.keys.all { it == from.id || it == to.id }) { "期初确认包含无关账户" }
        listOf(from, to).forEach { moveOpeningIfRequired(it, draft.occurredAt, openings[it.id]) }
        val accountingChange = draft.amount != previous.settlementMinor ||
            from.id != oldOut.accountId || to.id != oldIn.accountId || draft.occurredAt != previous.occurredAt ||
            draft.utcOffsetMin != previous.utcOffsetMin || draft.timePrecision != previous.timePrecision
        if (accountingChange) check(dao.removeTransferEntries(id) == 2) { "原流水已变化" }
        val nextVersion = Math.addExact(expectedVersion, 1)
        val changed = if (draft.amount != previous.settlementMinor)
            dao.updateManualFinancial(id, expectedVersion, nextVersion, "TRANSFER", draft.amount,
                draft.occurredAt, draft.utcOffsetMin, draft.timePrecision, previous.categoryId, previous.merchant,
                draft.note?.trim()?.takeIf(String::isNotEmpty), System.currentTimeMillis())
        else dao.updateManualSameAmount(id, expectedVersion, nextVersion, "TRANSFER", draft.occurredAt,
            draft.utcOffsetMin, draft.timePrecision, previous.categoryId, previous.merchant,
            draft.note?.trim()?.takeIf(String::isNotEmpty), System.currentTimeMillis())
        check(changed == 1) { "账单已更新，请重新打开后编辑" }
        if (accountingChange) {
            dao.insertEntry(oldOut.copy(accountId = from.id, deltaMinor = Money.negate(draft.amount), reconciled = false, reconciledAt = null))
            dao.insertEntry(oldIn.copy(accountId = to.id, deltaMinor = draft.amount, reconciled = false, reconciledAt = null))
        }
        syncTransactionTagsInTransaction(id, draft.tagNames, replaceExisting = true)
        setOf(oldOut.accountId, oldIn.accountId, from.id, to.id).forEach { accountId ->
            requireNotNull(dao.balanceSource(accountId)).balance(Long.MAX_VALUE)
        }
        id
    }

    private suspend fun convertTransaction(previous: BusinessTransaction, expectedVersion: Long, type: String,
                                           operationKey: String, draft: ExpenseDraft, toAccountId: Long? = null,
                                           openings: Map<Long, OpeningConfirmation>,
                                           settlements: SettlementFlags = SettlementFlags()) {
        val id = previous.id
        require(previous.source in editableSources && previous.type in deletableManualTypes && previous.type != "ADJUSTMENT" &&
            previous.operationKey == operationKey) { "此账单不能转换类型" }
        check(previous.version == expectedVersion) { "账单已更新，请重新打开后编辑" }
        check(dao.receiptLinks(id).isEmpty() && dao.settlementCases(id).isEmpty() && dao.receiptIncome(id) == null) {
            "请返回账单详情管理分配、收入归类和结算事项，再转换类型"
        }
        check(previous.debtCaseId == null && previous.feeParentId == null && previous.feeMinor == 0L &&
            !dao.hasFeeDependents(id)) { "此账单含其他业务关联，不能转换类型" }
        require(draft.amount > 0 && draft.utcOffsetMin in -840..840 &&
            draft.timePrecision in listOf("EXACT", "MINUTE", "DAY")) { "金额或交易时间无效" }
        require(toAccountId == null || toAccountId != draft.accountId) { "转出和转入账户不能相同" }
        val oldEntries = dao.entries(id)
        val oldRoles = if (previous.type == "TRANSFER") setOf("TRANSFER_OUT", "TRANSFER_IN") else setOf("SINGLE")
        check(oldEntries.map { it.role }.toSet() == oldRoles) { "原账单流水异常" }
        val accountIds = listOfNotNull(draft.accountId, toAccountId)
        require(openings.keys.all { it in accountIds }) { "期初确认包含无关账户" }
        for (accountId in accountIds) {
            val account = requireNotNull(foundation.account(accountId)) { "账户不存在" }
            require(account.nature == "ASSET") { "请选择资产账户" }
            require(!account.archived || oldEntries.any { it.accountId == account.id }) { "请选择启用的账户" }
            moveOpeningIfRequired(account, draft.occurredAt, openings[account.id])
        }
        validateCategory(draft.categoryId, type)
        require(type == "EXPENSE" || draft.items.isEmpty() && settlements.kinds().isEmpty()) { "目标类型不支持商品或结算事项" }
        require(type in setOf("EXPENSE", "INCOME") || !draft.excludeFromStats) { "目标类型不支持不计入收支" }
        require(type == "EXPENSE" || !draft.excludeFromBudget) { "目标类型不支持不计入预算" }
        require(draft.discountMinor >= 0L) { "优惠金额不能为负" }
        val effectiveDiscount = if (type == "EXPENSE") draft.discountMinor else 0L
        val items = draft.items.mapIndexed { index, item ->
            require(item.name.isNotBlank()) { "商品名称不能为空" }
            validateCategory(item.categoryId, "EXPENSE")
            TransactionItem(transactionId = id, lineNo = Math.addExact(index, 1), productName = item.name.trim(),
                categoryId = item.categoryId, source = "MANUAL")
        }
        val removed = if (previous.type == "TRANSFER") dao.removeTransferEntries(id)
            else dao.removeSingleEntry(oldEntries.single().id, id)
        check(removed == oldEntries.size) { "原流水已变化" }
        check(dao.updateManualFinancial(id, expectedVersion, Math.addExact(expectedVersion, 1), previous.type,
            draft.amount, draft.occurredAt, draft.utcOffsetMin, draft.timePrecision, draft.categoryId,
            draft.merchant?.trim()?.takeIf(String::isNotEmpty), draft.note?.trim()?.takeIf(String::isNotEmpty),
            System.currentTimeMillis(), newType = type,
            excludeFromStats = draft.excludeFromStats, excludeFromBudget = draft.excludeFromBudget,
            discountMinor = effectiveDiscount) == 1) { "账单已更新，请重新打开后编辑" }
        if (type == "EXPENSE" || type == "INCOME") draft.location?.let { updateBillLocation(id, it) }
        val primaryRole = if (type == "TRANSFER") "TRANSFER_OUT" else "SINGLE"
        val delta = if (type in setOf("EXPENSE", "TRANSFER")) Money.negate(draft.amount) else draft.amount
        val oldPrimary = oldEntries.first { it.role != "TRANSFER_IN" }
        dao.insertEntry(oldPrimary.copy(accountId = draft.accountId, role = primaryRole, deltaMinor = delta,
            reconciled = false, reconciledAt = null))
        if (toAccountId != null) dao.insertEntry(AccountEntry(transactionId = id, accountId = toAccountId,
            role = "TRANSFER_IN", deltaMinor = draft.amount))
        dao.removeItems(id)
        dao.insertItems(items)
        syncTransactionTagsInTransaction(id, draft.tagNames, replaceExisting = true)
        addSelectedSettlementCases(id, settlements, draft.amount)
        validateExpenseComponents(listOf(id))
        (oldEntries.map { it.accountId } + accountIds).distinct().forEach {
            requireNotNull(dao.balanceSource(it)).balance(Long.MAX_VALUE)
        }
        if (type in setOf("EXPENSE", "INCOME") && previous.source == "AUTOMATION") {
            learnAutomationEditInTransaction(
                transactionId = id,
                direction = type,
                merchant = draft.merchant,
                categoryId = draft.categoryId,
                previousNote = previous.note,
                newNote = draft.note,
            )
        }
    }

    suspend fun editAdjustment(id: Long, expectedVersion: Long, draft: AdjustmentEditDraft,
                               opening: OpeningConfirmation? = null): Long = database.withTransaction {
        val previous = requireNotNull(dao.liveTransaction(id)?.checked()) { "账单不存在或已删除" }
        check(previous.version == expectedVersion) { "账单已更新，请重新打开后编辑" }
        require(previous.type == "ADJUSTMENT" && previous.source in editableSources) { "此账单不能在本步编辑" }
        require(draft.utcOffsetMin in -840..840 && draft.timePrecision in listOf("EXACT", "MINUTE", "DAY")) { "交易时间无效" }
        val oldEntry = dao.entries(id).single().also { require(it.role == "SINGLE" && dao.items(id).isEmpty()) { "调整流水异常" } }
        val target = requireNotNull(foundation.account(draft.accountId)) { "账户不存在" }
        require(target.nature == "ASSET") { "请选择资产账户" }
        require(!target.archived || target.id == oldEntry.accountId) { "请选择启用的账户" }
        moveOpeningIfRequired(target, draft.occurredAt, opening)
        val before = requireNotNull(requireNotNull(dao.balanceSource(target.id)) { "账户不存在" }
            .balance(draft.occurredAt, oldEntry.id, beforeKey = id to oldEntry.id)) { "调整前余额未知，请确认更早的期初" }
        val delta = Math.subtractExact(draft.targetBalance, before)
        require(delta != 0L) { "调整后余额与该时点余额相同，无需调整" }
        val financialChange = delta != previous.settlementMinor
        val accountingChange = financialChange || target.id != oldEntry.accountId || draft.occurredAt != previous.occurredAt ||
            draft.utcOffsetMin != previous.utcOffsetMin || draft.timePrecision != previous.timePrecision
        if (financialChange) check(dao.removeSingleEntry(oldEntry.id, id) == 1) { "原流水已变化" }
        val nextVersion = Math.addExact(expectedVersion, 1)
        val changed = if (financialChange) dao.updateManualFinancial(id, expectedVersion, nextVersion, "ADJUSTMENT",
            delta, draft.occurredAt, draft.utcOffsetMin, draft.timePrecision, previous.categoryId,
            previous.merchant, draft.note?.trim()?.takeIf(String::isNotEmpty), System.currentTimeMillis())
        else dao.updateManualSameAmount(id, expectedVersion, nextVersion, "ADJUSTMENT", draft.occurredAt,
            draft.utcOffsetMin, draft.timePrecision, previous.categoryId, previous.merchant,
            draft.note?.trim()?.takeIf(String::isNotEmpty), System.currentTimeMillis())
        check(changed == 1) { "账单已更新，请重新打开后编辑" }
        if (financialChange) dao.insertEntry(oldEntry.copy(accountId = target.id, deltaMinor = delta,
            reconciled = false, reconciledAt = null))
        else if (target.id != oldEntry.accountId)
            check(dao.rewriteSingleEntry(oldEntry.id, id, target.id, delta) == 1) { "原流水已变化" }
        else if (accountingChange) check(dao.resetSingleReconciliation(oldEntry.id, id) == 1) { "原流水已变化" }
        setOf(oldEntry.accountId, target.id).forEach { accountId ->
            requireNotNull(dao.balanceSource(accountId)).balance(Long.MAX_VALUE)
        }
        id
    }

    suspend fun saveAdjustment(draft: AdjustmentDraft, opening: OpeningConfirmation? = null): Long = database.withTransaction {
        require(draft.operationKey.isNotBlank()) { "缺少保存操作标识" }
        require(draft.delta != 0L) { "调整差额不能为0" }
        require(draft.utcOffsetMin in -840..840) { "交易时区无效" }
        require(draft.timePrecision in listOf("EXACT", "MINUTE", "DAY")) { "交易时间精度无效" }
        val account = requireNotNull(foundation.account(draft.accountId)) { "账户不存在" }
        require(account.nature == "ASSET") { "UNSUPPORTED_ACCOUNT_NATURE" }
        val now = System.currentTimeMillis()
        val value = BusinessTransaction(operationKey = draft.operationKey, type = "ADJUSTMENT",
            settlementMinor = draft.delta, occurredAt = draft.occurredAt,
            utcOffsetMin = draft.utcOffsetMin, timePrecision = draft.timePrecision,
            note = draft.note?.trim()?.takeIf { it.isNotEmpty() }, source = "MANUAL", createdAt = now, updatedAt = now)
        val previous = dao.byOperation(draft.operationKey)?.checked()
        if (previous != null) {
            val entries = dao.entries(previous.id)
            check(previous == value.copy(id = previous.id, createdAt = previous.createdAt, updatedAt = previous.updatedAt) &&
                entries.size == 1 && entries.single().accountId == account.id && entries.single().role == "SINGLE" &&
                entries.single().deltaMinor == draft.delta && dao.items(previous.id).isEmpty()) {
                "该操作已保存，内容已变更，请重新打开账单"
            }
            return@withTransaction previous.id
        }
        require(!account.archived) { "请选择启用的账户" }
        moveOpeningIfRequired(account, draft.occurredAt, opening)
        draft.targetBalance?.let { target ->
            val before = requireNotNull(dao.balanceSource(account.id)?.balance(draft.occurredAt)) { "调整前余额未知" }
            check(Math.subtractExact(target, before) == draft.delta) { "该时点余额已变化，请重新确认调整金额" }
        }
        val id = dao.insertTransaction(value)
        dao.insertEntry(AccountEntry(transactionId = id, accountId = account.id, role = "SINGLE", deltaMinor = draft.delta))
        requireNotNull(dao.balanceSource(account.id)).balance(Long.MAX_VALUE)
        id
    }

    suspend fun saveTransfer(draft: TransferDraft, openings: Map<Long, OpeningConfirmation> = emptyMap()): Long = database.withTransaction {
        saveTransferInTransaction(draft, openings, source = "MANUAL")
    }

    internal suspend fun saveTransferInTransaction(
        draft: TransferDraft,
        openings: Map<Long, OpeningConfirmation> = emptyMap(),
        source: String = "MANUAL",
    ): Long {
        require(source in editableSources) { "不支持的账单来源" }
        require(draft.operationKey.isNotBlank()) { "缺少保存操作标识" }
        require(draft.amount > 0) { "金额必须大于0" }
        require(draft.fromAccountId != draft.toAccountId) { "转出和转入账户不能相同" }
        require(draft.utcOffsetMin in -840..840) { "交易时区无效" }
        require(draft.timePrecision in listOf("EXACT", "MINUTE", "DAY")) { "交易时间精度无效" }
        val from = requireNotNull(foundation.account(draft.fromAccountId)) { "转出账户不存在" }
        val to = requireNotNull(foundation.account(draft.toAccountId)) { "转入账户不存在" }
        val accounts = listOf(from, to)
        require(accounts.all { it.nature == "ASSET" }) { "UNSUPPORTED_ACCOUNT_NATURE" }
        require(openings.keys.all { it == from.id || it == to.id }) { "期初确认包含无关账户" }
        val now = System.currentTimeMillis()
        val value = BusinessTransaction(operationKey = draft.operationKey, type = "TRANSFER",
            settlementMinor = draft.amount, occurredAt = draft.occurredAt,
            utcOffsetMin = draft.utcOffsetMin, timePrecision = draft.timePrecision,
            note = draft.note?.trim()?.takeIf { it.isNotEmpty() }, source = source, createdAt = now, updatedAt = now)
        val outDelta = Money.negate(draft.amount)
        val previous = dao.byOperation(draft.operationKey)?.checked()
        if (previous != null) {
            val entries = dao.entries(previous.id)
            check(previous == value.copy(id = previous.id, createdAt = previous.createdAt, updatedAt = previous.updatedAt) &&
                entries.size == 2 && entries.any { it.accountId == from.id && it.role == "TRANSFER_OUT" && it.deltaMinor == outDelta } &&
                entries.any { it.accountId == to.id && it.role == "TRANSFER_IN" && it.deltaMinor == draft.amount } &&
                dao.items(previous.id).isEmpty()) { "该操作已保存，内容已变更，请重新打开账单" }
            normalizeTagNames(draft.tagNames)?.let { expectedTags ->
                check(dao.tagsForTransaction(previous.id).map { it.name }.toSet() == expectedTags.toSet()) {
                    "该操作已保存，内容已变更，请重新打开账单"
                }
            }
            return previous.id
        }
        require(accounts.none { it.archived }) { "请选择启用的账户" }
        accounts.forEach { moveOpeningIfRequired(it, draft.occurredAt, openings[it.id]) }
        val id = dao.insertTransaction(value)
        dao.insertEntry(AccountEntry(transactionId = id, accountId = from.id, role = "TRANSFER_OUT", deltaMinor = outDelta))
        dao.insertEntry(AccountEntry(transactionId = id, accountId = to.id, role = "TRANSFER_IN", deltaMinor = draft.amount))
        syncTransactionTagsInTransaction(id, draft.tagNames, replaceExisting = false)
        accounts.forEach { requireNotNull(dao.balanceSource(it.id)).balance(Long.MAX_VALUE) }
        return id
    }

    suspend fun recentBillLocations() = dao.recentBillLocations()

    private suspend fun updateBillLocation(id: Long, location: BillLocation) {
        val place = location.normalized()
        check(dao.updateBillLocation(id, place?.name, place?.address, place?.latitude, place?.longitude) == 1)
    }

    private suspend fun saveManualTransaction(draft: ExpenseDraft, type: String, opening: OpeningConfirmation?,
                                              settlements: SettlementFlags = SettlementFlags()): Long = database.withTransaction {
        saveManualTransactionInTransaction(draft, type, opening, settlements, source = "MANUAL")
    }

    internal suspend fun saveManualTransactionInTransaction(
        draft: ExpenseDraft,
        type: String,
        opening: OpeningConfirmation?,
        settlements: SettlementFlags = SettlementFlags(),
        source: String = "MANUAL",
    ): Long {
        require(source in editableSources) { "不支持的账单来源" }
        require(draft.operationKey.isNotBlank()) { "缺少保存操作标识" }
        require(type in listOf("EXPENSE", "INCOME")) { "不支持的记账类型" }
        require(type == "EXPENSE" || settlements.kinds().isEmpty()) { "收入不能标记结算事项" }
        require(type == "EXPENSE" || !draft.excludeFromBudget) { "收入不支持不计入预算" }
        require(draft.discountMinor >= 0L) { "优惠金额不能为负" }
        require(type == "EXPENSE" || draft.discountMinor == 0L) { "收入不支持优惠金额" }
        require(draft.amount > 0) { "金额必须大于0" }
        require(draft.utcOffsetMin in -840..840) { "交易时区无效" }
        require(draft.timePrecision in listOf("EXACT", "MINUTE", "DAY")) { "交易时间精度无效" }
        val account = requireNotNull(foundation.account(draft.accountId)) { "账户不存在" }
        require(account.nature == "ASSET") { "UNSUPPORTED_ACCOUNT_NATURE" }
        val normalizedItems = draft.items.map { it.copy(name = it.name.trim()) }
        require(type == "EXPENSE" || normalizedItems.isEmpty()) { "收入不能包含商品" }
        require(normalizedItems.all { it.name.isNotEmpty() }) { "商品名称不能为空" }
        val merchant = draft.merchant?.trim()?.takeIf { it.isNotEmpty() }
        val note = draft.note?.trim()?.takeIf { it.isNotEmpty() }
        val now = System.currentTimeMillis()
        val place = draft.location?.normalized()
        val value = BusinessTransaction(operationKey = draft.operationKey, type = type,
            settlementMinor = draft.amount,
            discountMinor = if (type == "EXPENSE") draft.discountMinor else 0L,
            locationName = place?.name, locationAddress = place?.address,
            latitude = place?.latitude, longitude = place?.longitude,
            occurredAt = draft.occurredAt, utcOffsetMin = draft.utcOffsetMin, timePrecision = draft.timePrecision, categoryId = draft.categoryId,
            merchant = merchant, note = note, source = source, createdAt = now, updatedAt = now,
            excludeFromStats = draft.excludeFromStats, excludeFromBudget = draft.excludeFromBudget)
        val delta = if (type == "EXPENSE") Money.negate(draft.amount) else draft.amount
        val previous = dao.byOperation(draft.operationKey)?.checked()
        if (previous != null) {
            val entries = dao.entries(previous.id)
            check(previous == value.copy(id = previous.id, createdAt = previous.createdAt, updatedAt = previous.updatedAt) &&
                entries.size == 1 && entries.single().accountId == draft.accountId &&
                entries.single().role == "SINGLE" && entries.single().deltaMinor == delta &&
                dao.items(previous.id).map { ExpenseItem(it.productName, it.categoryId) } == normalizedItems &&
                settlements.kinds().all { kind ->
                    val expected = settlements.expectedMinor(kind)
                    dao.settlementCases(previous.id).any {
                        val case = it.checked()
                        case.kind == kind && (expected == null || case.expectedReceiptMinor == expected) &&
                            (kind != "AA" || case.aaParticipants == settlements.aaParticipants)
                    }
                }) {
                "该操作已保存，内容已变更，请重新打开账单"
            }
            normalizeTagNames(draft.tagNames)?.let { expectedTags ->
                check(dao.tagsForTransaction(previous.id).map { it.name }.toSet() == expectedTags.toSet()) {
                    "该操作已保存，内容已变更，请重新打开账单"
                }
            }
            return previous.id
        }
        require(!account.archived) { "请选择启用的账户" }
        validateCategory(draft.categoryId, type)
        normalizedItems.forEach { validateCategory(it.categoryId, "EXPENSE") }
        moveOpeningIfRequired(account, draft.occurredAt, opening)

        val itemSource = if (source == "AUTOMATION") "MANUAL" else source
        val id = dao.insertTransaction(value)
        dao.insertEntry(AccountEntry(transactionId = id, accountId = account.id, role = "SINGLE", deltaMinor = delta))
        dao.insertItems(normalizedItems.mapIndexed { index, item ->
            TransactionItem(transactionId = id, lineNo = Math.addExact(index, 1), productName = item.name,
                categoryId = item.categoryId, source = itemSource)
        })
        syncTransactionTagsInTransaction(id, draft.tagNames, replaceExisting = false)
        if (type == "EXPENSE") addSelectedSettlementCases(id, settlements, draft.amount)
        // Validate the complete chronological sequence, including future entries, before committing.
        requireNotNull(dao.balanceSource(account.id)).balance(Long.MAX_VALUE)
        return id
    }

    private suspend fun addSelectedSettlementCases(expenseId: Long, settlements: SettlementFlags, amount: Long) {
        settlements.aaParticipants?.let {
            require(AaSplit(amount, it).expectedMinor == settlements.aaExpected) { "平摊金额与支出不一致" }
        }
        val selected = settlements.kinds()
        if (selected.isEmpty()) return
        val existing = dao.settlementCases(expenseId).map { it.checked() }.associateBy { it.kind }
        selected.forEach { kind ->
            val expected = settlements.expectedMinor(kind)
            val participants = settlements.aaParticipants.takeIf { kind == "AA" }
            val case = existing[kind]
            when (case?.status) {
                null -> dao.insertSettlementCase(SettlementCase(expenseId, kind, expectedReceiptMinor = expected, aaParticipants = participants))
                "OPEN" -> check((expected == null || case.expectedReceiptMinor == expected) &&
                    (participants == null || case.aaParticipants == participants)) {
                    "该事项已变化，请重新打开账单"
                }
                "CLOSED" -> error("该事项已结束，请在账单详情中重新打开")
                else -> error("结算事项状态异常")
            }
        }
    }

    private suspend fun moveOpeningIfRequired(account: Account, occurredAt: Long, opening: OpeningConfirmation?) {
        if (occurredAt < account.openingAt) {
            requireNotNull(opening) { "交易早于期初，请先确认更早的期初日期及新余额" }
            require(opening.openingAt < account.openingAt && opening.openingAt <= occurredAt) { "新期初须早于原期初且不晚于交易" }
            check(dao.moveOpening(account.id, opening.expectedVersion, Math.addExact(opening.expectedVersion, 1),
                opening.openingMinor, opening.openingAt) == 1) { "账户已更新，请重新确认期初" }
        } else require(opening == null) { "本次交易不需要前移期初" }
    }

    private suspend fun validateCategory(id: Long?, direction: String, allowHistoricalRoot: Boolean = false) {
        if (id == null) return
        val category = requireNotNull(foundation.category(id)) { "分类不存在" }
        val label = if (direction == "INCOME") "收入" else "支出"
        require(category.direction == direction && !category.archived) { "请选择启用的${label}分类" }
        require(allowHistoricalRoot || category.parentId != null || !foundation.hasActiveChildCategories(id)) {
            "该分类下有二级分类，请选择具体的二级分类"
        }
        category.parentId?.let { parentId ->
            val parent = requireNotNull(foundation.category(parentId)) { "上级分类不存在" }
            require(parent.direction == direction && parent.parentId == null && !parent.archived) { "上级分类不可用" }
        }
    }

    private fun normalizeTagNames(tagNames: List<String>?): List<String>? =
        tagNames?.mapNotNull { it.trim().takeIf(String::isNotEmpty) }?.distinct()

    private suspend fun syncTransactionTagsInTransaction(
        transactionId: Long,
        tagNames: List<String>?,
        replaceExisting: Boolean,
    ) {
        val normalized = normalizeTagNames(tagNames) ?: return
        if (replaceExisting) {
            dao.removeTransactionTags(transactionId)
        }
        for (name in normalized) {
            val existing = foundation.findTagByName(name)
            val tagId = existing?.id ?: foundation.insertTag(Tag(name = name))
            dao.insertTransactionTag(TransactionTag(transactionId = transactionId, tagId = tagId))
        }
    }

    private suspend fun learnAutomationEditInTransaction(
        transactionId: Long,
        direction: String,
        merchant: String?,
        categoryId: Long?,
        previousNote: String?,
        newNote: String?,
    ) {
        val task = database.recognition().tasksForTransaction(transactionId).firstOrNull()
        val payload = task?.let { AutomationDraftPayload.fromJsonOrNull(it.parsedJson, it.extractedText) }
        val prevCleanNote = previousNote?.trim()?.takeIf { it.isNotEmpty() }
        val nextCleanNote = newNote?.trim()?.takeIf { it.isNotEmpty() }
        memoryRules.learnFromAutomationTransactionInTransaction(
            direction = direction,
            merchant = merchant,
            fallbackObservedMerchant = payload?.observedMerchantForLearning,
            categoryId = categoryId,
            note = nextCleanNote,
            noteWasEdited = nextCleanNote != prevCleanNote,
            noteWasAutoGenerated = false,
            noteWasSuggestedByRule = payload?.noteSuggestedByMemory == true,
            previousNoteBeforeEdit = prevCleanNote,
        )
    }
}
