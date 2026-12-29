package dev.count.ledger.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import dev.count.ledger.core.BalanceEntry
import dev.count.ledger.core.ExactBalance
import kotlinx.coroutines.flow.Flow

data class AccountBalanceSource(
    @Embedded val row: AccountRow,
    @Relation(parentColumn = "id", entityColumn = "account_id", entity = LiveAccountEntry::class)
    val entries: List<LiveAccountEntry>,
) {
    fun balance(asOf: Long, excludedEntryId: Long? = null, openingAt: Long? = null, openingMinor: Long? = null,
                beforeKey: Pair<Long, Long>? = null): Long? {
        val account = row.checked()
        check(account.nature == "ASSET") { "UNSUPPORTED_ACCOUNT_NATURE" }
        require((openingAt == null) == (openingMinor == null)) { "期初日期与余额须同时指定" }
        val start = openingAt ?: account.openingAt
        val eligible = entries.filter { entry ->
            entry.entryId != excludedEntryId && entry.occurredAt >= start && entry.occurredAt <= asOf &&
                (beforeKey == null || entry.occurredAt < asOf || entry.transactionId < beforeKey.first ||
                    (entry.transactionId == beforeKey.first && entry.entryId < beforeKey.second))
        }
        val checked = eligible.map {
            check(it.deltaStorageType == "integer") { "流水金额存储类型异常" }
            BalanceEntry(it.entryId, it.transactionId, it.occurredAt, it.deltaMinor)
        }
        return ExactBalance.current(openingMinor ?: account.openingMinor, start, asOf, checked)
    }
}

data class CheckedTransaction(
    @Embedded val value: BusinessTransaction,
    @ColumnInfo(name = "settlement_type") val settlementType: String,
    @ColumnInfo(name = "discount_type") val discountType: String,
    @ColumnInfo(name = "fee_type") val feeType: String,
) {
    fun checked(): BusinessTransaction {
        check(settlementType == "integer" &&
            discountType == "integer" && feeType == "integer") { "账单金额存储类型异常" }
        return value
    }
}

data class LedgerEntrySummary(
    @Embedded val transaction: BusinessTransaction,
    @ColumnInfo(name = "settlement_type") val settlementType: String,
    @ColumnInfo(name = "discount_type") val discountType: String,
    @ColumnInfo(name = "fee_type") val feeType: String,
    @ColumnInfo(name = "category_name") val categoryName: String?,
    @ColumnInfo(name = "category_icon_key") val categoryIconKey: String?,
    @ColumnInfo(name = "category_color_argb") val categoryColorArgb: Int?,
    @ColumnInfo(name = "account_name") val accountName: String?,
    @ColumnInfo(name = "single_account_id") val singleAccountId: Long?,
    @ColumnInfo(name = "target_account_name") val targetAccountName: String?,
    @ColumnInfo(name = "transfer_from_account_id") val transferFromAccountId: Long?,
    @ColumnInfo(name = "transfer_to_account_id") val transferToAccountId: Long?,
) {
    fun checked(): LedgerEntrySummary {
        check(settlementType == "integer" &&
            discountType == "integer" && feeType == "integer") { "账单金额存储类型异常" }
        return this
    }
}

data class AccountHistoryRow(
    @Embedded val summary: LedgerEntrySummary,
    @ColumnInfo(name = "entry_id") val entryId: Long,
    @ColumnInfo(name = "delta_minor") val deltaMinor: Long,
    @ColumnInfo(name = "delta_storage_type") val deltaStorageType: String,
    @ColumnInfo(name = "account_opening_at") val openingAt: Long,
    @ColumnInfo(name = "account_opening_minor") val openingMinor: Long,
    @ColumnInfo(name = "account_opening_type") val openingType: String,
    @ColumnInfo(name = "account_nature") val accountNature: String,
) {
    fun checked(): AccountHistoryRow {
        summary.checked()
        check(deltaStorageType == "integer" && openingType == "integer") { "账户流水金额存储类型异常" }
        check(accountNature == "ASSET") {
            "账户性质异常"
        }
        return this
    }
}

data class CheckedEntry(
    @Embedded val value: AccountEntry,
    @ColumnInfo(name = "delta_type") val deltaType: String,
) {
    fun checked(): AccountEntry {
        check(deltaType == "integer") { "流水金额存储类型异常" }
        return value
    }
}

data class TransferSummary(val transactionId: Long, val fromId: Long, val toId: Long, val fromName: String, val toName: String)

data class AllocationRow(
    val receiptId: Long,
    val expenseId: Long,
    val amountMinor: Long,
    val amountType: String,
    val linkState: String,
    val receiptType: String,
    val receiptMinor: Long,
    val receiptMinorType: String,
    val receiptDeleted: Boolean,
    val expenseType: String,
    val expenseDeleted: Boolean,
    val hasSettlementCase: Boolean,
) {
    fun checked(): AllocationRow {
        check(amountType == "integer" && receiptMinorType == "integer") { "到账分配金额存储类型异常" }
        return this
    }
}

data class ReceiptImpact(
    val receiptId: Long,
    val receiptType: String,
    val receiptDeleted: Boolean,
    val otherExpenseCount: Long,
    val receiptOccurredAt: Long = 0L,
    val receiptUtcOffsetMin: Int = 0,
    val receiptTimePrecision: String = "MINUTE",
    val receiptSettlementMinor: Long = 0L,
    val receiptSettlementType: String = "integer",
) {
    fun checked() = also { check(receiptSettlementType == "integer") { "到账金额存储类型异常" } }
}

data class ReceiptLink(
    val receiptId: Long,
    val expenseId: Long,
    val amountMinor: Long,
    val amountType: String,
    val linkState: String,
    val receiptType: String,
    val receiptDeleted: Boolean,
    val expenseDeleted: Boolean,
    val expenseVersion: Long,
    val expenseName: String?,
    val receiptName: String?,
    val receiptOccurredAt: Long,
    val receiptUtcOffsetMin: Int,
    val receiptTimePrecision: String,
    val expenseCategoryName: String? = null,
    val expenseOccurredAt: Long = 0L,
    val expenseUtcOffsetMin: Int = 0,
    val expenseTimePrecision: String = "MINUTE",
    val expenseSettlementMinor: Long = 0L,
    val expenseSettlementType: String = "integer",
    val expenseNote: String? = null,
    val receiptSettlementMinor: Long = 0L,
    val receiptSettlementType: String = "integer",
) {
    fun checked() = also {
        check(amountType == "integer" && expenseSettlementType == "integer" && receiptSettlementType == "integer") {
            "到账分配金额存储类型异常"
        }
    }
}

data class TransactionItemNameRow(
    @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "product_name") val productName: String,
)

data class TransactionTagRow(
    @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "tag_id") val tagId: Long,
    @ColumnInfo(name = "tag_name") val tagName: String,
)

data class OperationKeyState(
    val id: Long,
    @ColumnInfo(name = "operation_key") val operationKey: String,
    @ColumnInfo(name = "is_deleted") val isDeleted: Boolean,
    @ColumnInfo(name = "settlement_minor") val settlementMinor: Long? = null,
    @ColumnInfo(name = "occurred_at") val occurredAt: Long? = null,
    @ColumnInfo(name = "settlement_type") val settlementType: String = "integer",
) {
    fun checked(): OperationKeyState {
        check(settlementType == "integer") { "账单金额存储类型异常" }
        return this
    }
}

data class ExportAllocationRow(
    @ColumnInfo(name = "receipt_id") val receiptId: Long,
    @ColumnInfo(name = "expense_id") val expenseId: Long,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    @ColumnInfo(name = "amount_type") val amountType: String,
    @ColumnInfo(name = "link_state") val linkState: String,
    @ColumnInfo(name = "receipt_type") val receiptType: String,
    @ColumnInfo(name = "receipt_occurred_at") val receiptOccurredAt: Long,
    @ColumnInfo(name = "receipt_utc_offset_min") val receiptUtcOffsetMin: Int,
    @ColumnInfo(name = "receipt_time_precision") val receiptTimePrecision: String,
    @ColumnInfo(name = "receipt_merchant") val receiptMerchant: String?,
    @ColumnInfo(name = "receipt_note") val receiptNote: String?,
    @ColumnInfo(name = "receipt_settlement_minor") val receiptSettlementMinor: Long,
    @ColumnInfo(name = "receipt_settlement_type") val receiptSettlementType: String,
    @ColumnInfo(name = "receipt_deleted") val receiptDeleted: Boolean,
    @ColumnInfo(name = "expense_occurred_at") val expenseOccurredAt: Long,
    @ColumnInfo(name = "expense_utc_offset_min") val expenseUtcOffsetMin: Int,
    @ColumnInfo(name = "expense_time_precision") val expenseTimePrecision: String,
    @ColumnInfo(name = "expense_merchant") val expenseMerchant: String?,
    @ColumnInfo(name = "expense_category_name") val expenseCategoryName: String?,
    @ColumnInfo(name = "expense_note") val expenseNote: String?,
    @ColumnInfo(name = "expense_settlement_minor") val expenseSettlementMinor: Long,
    @ColumnInfo(name = "expense_settlement_type") val expenseSettlementType: String,
    @ColumnInfo(name = "expense_deleted") val expenseDeleted: Boolean,
) {
    fun checked() = also {
        check(amountType == "integer" && receiptSettlementType == "integer" && expenseSettlementType == "integer") {
            "返还关联金额存储类型异常"
        }
    }
}

data class CheckedSettlementCase(
    @Embedded val value: SettlementCase,
    @ColumnInfo(name = "expected_type") val expectedType: String,
) {
    fun checked(): SettlementCase {
        check(expectedType in listOf("integer", "null")) { "预计回款存储类型异常" }
        return value
    }
}

data class CheckedReceiptIncome(
    @Embedded val value: ReceiptIncome,
    @ColumnInfo(name = "amount_type") val amountType: String,
) {
    fun checked(): ReceiptIncome {
        check(amountType == "integer" && value.amountMinor > 0) { "收入归类金额存储异常" }
        return value
    }
}

data class CheckedReceiptAllocationAmount(
    @ColumnInfo(name = "receipt_id") val receiptId: Long,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    @ColumnInfo(name = "amount_type") val amountType: String,
) {
    fun checked(): Pair<Long, Long> {
        check(amountType == "integer" && amountMinor > 0) { "到账分配金额存储类型异常" }
        return receiptId to amountMinor
    }
}

data class ReceiptExpenseRow(
    @Embedded val transaction: CheckedTransaction,
    @ColumnInfo(name = "category_name") val categoryName: String?,
    @ColumnInfo(name = "reimbursement_status") val reimbursementStatus: String?,
    @ColumnInfo(name = "aa_status") val aaStatus: String?,
) {
    fun checked(): ReceiptExpenseOption = ReceiptExpenseOption(
        transaction = transaction.checked(),
        categoryName = categoryName,
        reimbursementStatus = reimbursementStatus,
        aaStatus = aaStatus,
    )
}

data class PendingExpenseRow(
    @Embedded val row: ReceiptExpenseRow,
    val participants: Int?,
    val aaExpected: Long?,
    val reimbursementExpected: Long?,
    val aaReceived: Long,
    val reimbursementReceived: Long,
    val amountsValid: Boolean,
) {
    fun checked(): ReceiptExpenseOption {
        check(amountsValid) { "结算金额存储异常" }
        return row.checked().copy(
            aaParticipants = participants,
            aaReceived = aaReceived,
            reimbursementReceived = reimbursementReceived,
            aaRemaining = aaExpected?.let { Math.subtractExact(it, aaReceived) },
            reimbursementRemaining = reimbursementExpected?.let { Math.subtractExact(it, reimbursementReceived) },
        )
    }
}

data class CheckedItem(
    @Embedded val value: TransactionItem,
    @ColumnInfo(name = "settlement_type") val settlementType: String,
) {
    fun checked(): TransactionItem {
        check(settlementType in listOf("integer", "null")) { "商品金额存储类型异常" }
        return value
    }
}

@Dao
interface LedgerDao {
    @Query("""UPDATE business_transaction SET category_id=:categoryId, note=:note,
        updated_at=:updatedAt, version=:next WHERE id=:id AND version=:version AND is_deleted=0
        AND type IN ('EXPENSE','INCOME')""")
    suspend fun updateReviewedFields(id: Long, version: Long, next: Long, categoryId: Long?, note: String?, updatedAt: Long): Int

    @Query("""UPDATE business_transaction SET location_name = :name, location_address = :address,
        latitude = :latitude, longitude = :longitude WHERE id = :id AND is_deleted = 0""")
    suspend fun updateBillLocation(id: Long, name: String?, address: String?, latitude: Double?, longitude: Double?): Int

    @Query("""WITH places AS (
        SELECT id, occurred_at, NULLIF(TRIM(location_name), '') AS name,
            NULLIF(TRIM(location_address), '') AS address,
            CASE WHEN latitude IS NOT NULL AND longitude IS NOT NULL THEN latitude END AS latitude,
            CASE WHEN latitude IS NOT NULL AND longitude IS NOT NULL THEN longitude END AS longitude
        FROM business_transaction WHERE is_deleted = 0 AND type IN ('EXPENSE', 'INCOME')
    ), ranked AS (
        SELECT *, ROW_NUMBER() OVER (PARTITION BY name, address,
            CASE WHEN name IS NULL AND address IS NULL THEN latitude END,
            CASE WHEN name IS NULL AND address IS NULL THEN longitude END
            ORDER BY occurred_at DESC, id DESC) AS place_rank
        FROM places WHERE name IS NOT NULL OR address IS NOT NULL OR latitude IS NOT NULL
    ) SELECT name, address, latitude, longitude FROM ranked WHERE place_rank = 1
        ORDER BY occurred_at DESC, id DESC LIMIT 10""")
    suspend fun recentBillLocations(): List<BillLocation>

    @Transaction
    @Query("SELECT account.*, typeof(opening_minor) AS opening_type, EXISTS(SELECT 1 FROM account_entry WHERE account_id=account.id) AS has_entries FROM account ORDER BY archived, sort_order, id")
    fun observeBalanceSources(): Flow<List<AccountBalanceSource>>

    @Transaction
    @Query("SELECT account.*, typeof(opening_minor) AS opening_type, EXISTS(SELECT 1 FROM account_entry WHERE account_id=account.id) AS has_entries FROM account ORDER BY archived, sort_order, id")
    suspend fun allBalanceSources(): List<AccountBalanceSource>

    @Transaction
    @Query("SELECT account.*, typeof(opening_minor) AS opening_type, EXISTS(SELECT 1 FROM account_entry WHERE account_id=account.id) AS has_entries FROM account WHERE id=:id")
    suspend fun balanceSource(id: Long): AccountBalanceSource?

    @Query("SELECT EXISTS(SELECT 1 FROM account_entry WHERE account_id=:id)")
    suspend fun hasEntries(id: Long): Boolean

    @Query("""SELECT *, typeof(settlement_minor) AS settlement_type,
        typeof(discount_minor) AS discount_type, typeof(fee_minor) AS fee_type
        FROM business_transaction WHERE operation_key=:key""")
    suspend fun byOperation(key: String): CheckedTransaction?

    @Query("""SELECT *, typeof(settlement_minor) AS settlement_type,
        typeof(discount_minor) AS discount_type, typeof(fee_minor) AS fee_type
        FROM business_transaction
        WHERE operation_key=:exactKey OR substr(operation_key, 1, length(:prefix))=:prefix""")
    suspend fun byOperationOrPrefix(exactKey: String, prefix: String): List<CheckedTransaction>

    @Query("""SELECT *, typeof(settlement_minor) AS settlement_type,
        typeof(discount_minor) AS discount_type, typeof(fee_minor) AS fee_type
        FROM business_transaction
        WHERE operation_key=:exactKey
           OR substr(operation_key, 1, length(:prefix1))=:prefix1
           OR substr(operation_key, 1, length(:prefix2))=:prefix2""")
    suspend fun byOperationOrPrefixes(exactKey: String, prefix1: String, prefix2: String): List<CheckedTransaction>

    @Query("""SELECT *, typeof(settlement_minor) AS settlement_type,
        typeof(discount_minor) AS discount_type, typeof(fee_minor) AS fee_type
        FROM business_transaction
        WHERE substr(operation_key, 1, length(:prefix))=:prefix
          AND instr(operation_key, :merchantSuffix) > 0""")
    suspend fun byOperationPrefixAndSuffix(prefix: String, merchantSuffix: String): List<CheckedTransaction>

    @Query("""SELECT *, typeof(settlement_minor) AS settlement_type,
        typeof(discount_minor) AS discount_type, typeof(fee_minor) AS fee_type
        FROM v_live_transaction WHERE type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        ORDER BY occurred_at DESC, id DESC""")
    fun observeTransactions(): Flow<List<CheckedTransaction>>

    @Query("""SELECT *, typeof(settlement_minor) AS settlement_type,
        typeof(discount_minor) AS discount_type, typeof(fee_minor) AS fee_type
        FROM v_live_transaction WHERE type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        ORDER BY occurred_at DESC, id DESC LIMIT :limit""")
    fun observeRecentTransactions(limit: Int): Flow<List<CheckedTransaction>>

    @Query("""SELECT t.*, typeof(t.settlement_minor) AS settlement_type,
        typeof(t.discount_minor) AS discount_type, typeof(t.fee_minor) AS fee_type
        FROM v_live_transaction t WHERE t.type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
          AND (:accountId IS NULL OR EXISTS (
            SELECT 1 FROM v_live_account_entry e WHERE e.transaction_id=t.id AND e.account_id=:accountId))
        ORDER BY t.occurred_at DESC, t.id DESC LIMIT :limit""")
    fun observeHistory(accountId: Long?, limit: Int): Flow<List<CheckedTransaction>>

    @Query("""SELECT t.*, typeof(t.settlement_minor) AS settlement_type,
        typeof(t.discount_minor) AS discount_type, typeof(t.fee_minor) AS fee_type,
        c.name AS category_name, c.icon_key AS category_icon_key, NULL AS category_color_argb,
        COALESCE(single_account.name, from_account.name) AS account_name, single_entry.account_id AS single_account_id,
        to_account.name AS target_account_name,
        transfer_out.account_id AS transfer_from_account_id, transfer_in.account_id AS transfer_to_account_id
        FROM v_live_transaction t
        LEFT JOIN category c ON c.id=t.category_id
        LEFT JOIN account_entry single_entry ON single_entry.transaction_id=t.id AND single_entry.role='SINGLE'
        LEFT JOIN account single_account ON single_account.id=single_entry.account_id
        LEFT JOIN account_entry transfer_out ON transfer_out.transaction_id=t.id AND transfer_out.role='TRANSFER_OUT'
        LEFT JOIN account from_account ON from_account.id=transfer_out.account_id
        LEFT JOIN account_entry transfer_in ON transfer_in.transaction_id=t.id AND transfer_in.role='TRANSFER_IN'
        LEFT JOIN account to_account ON to_account.id=transfer_in.account_id
        WHERE t.type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
          AND (:accountId IS NULL OR EXISTS (
            SELECT 1 FROM v_live_account_entry e WHERE e.transaction_id=t.id AND e.account_id=:accountId))
        ORDER BY t.occurred_at DESC, t.id DESC LIMIT :limit""")
    fun observeEntrySummaries(accountId: Long?, limit: Int): Flow<List<LedgerEntrySummary>>

    @Query("""SELECT t.*, typeof(t.settlement_minor) AS settlement_type,
        typeof(t.discount_minor) AS discount_type, typeof(t.fee_minor) AS fee_type,
        c.name AS category_name, c.icon_key AS category_icon_key, NULL AS category_color_argb,
        COALESCE(single_account.name, from_account.name) AS account_name, single_entry.account_id AS single_account_id,
        to_account.name AS target_account_name,
        transfer_out.account_id AS transfer_from_account_id, transfer_in.account_id AS transfer_to_account_id
        FROM v_live_transaction t
        LEFT JOIN category c ON c.id=t.category_id
        LEFT JOIN account_entry single_entry ON single_entry.transaction_id=t.id AND single_entry.role='SINGLE'
        LEFT JOIN account single_account ON single_account.id=single_entry.account_id
        LEFT JOIN account_entry transfer_out ON transfer_out.transaction_id=t.id AND transfer_out.role='TRANSFER_OUT'
        LEFT JOIN account from_account ON from_account.id=transfer_out.account_id
        LEFT JOIN account_entry transfer_in ON transfer_in.transaction_id=t.id AND transfer_in.role='TRANSFER_IN'
        LEFT JOIN account to_account ON to_account.id=transfer_in.account_id
        WHERE t.type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        ORDER BY t.occurred_at DESC, t.id DESC""")
    fun observeAllEntrySummaries(): Flow<List<LedgerEntrySummary>>

    @Query("""SELECT i.transaction_id, i.product_name
        FROM transaction_item i
        JOIN v_live_transaction t ON t.id = i.transaction_id
        ORDER BY i.transaction_id, i.line_no""")
    fun observeLiveTransactionItemNames(): Flow<List<TransactionItemNameRow>>

    @Query("""SELECT tt.transaction_id, tg.id AS tag_id, tg.name AS tag_name
        FROM transaction_tag tt
        JOIN tag tg ON tg.id = tt.tag_id
        JOIN v_live_transaction t ON t.id = tt.transaction_id
        ORDER BY tt.transaction_id, tg.id""")
    fun observeLiveTransactionTags(): Flow<List<TransactionTagRow>>

    @Query("""SELECT transaction_id, product_name FROM transaction_item
        WHERE transaction_id IN (:ids) ORDER BY transaction_id, line_no""")
    suspend fun queryProducts(ids: List<Long>): List<TransactionItemNameRow>

    @Query("""SELECT tt.transaction_id, tg.id AS tag_id, tg.name AS tag_name
        FROM transaction_tag tt JOIN tag tg ON tg.id = tt.tag_id WHERE tt.transaction_id IN (:ids)""")
    suspend fun queryTags(ids: List<Long>): List<TransactionTagRow>

    @Query("""SELECT t.*, typeof(t.settlement_minor) AS settlement_type,
        typeof(t.discount_minor) AS discount_type, typeof(t.fee_minor) AS fee_type,
        c.name AS category_name, c.icon_key AS category_icon_key, NULL AS category_color_argb,
        COALESCE(single_account.name, from_account.name) AS account_name, single_entry.account_id AS single_account_id,
        to_account.name AS target_account_name,
        transfer_out.account_id AS transfer_from_account_id, transfer_in.account_id AS transfer_to_account_id,
        e.entry_id, e.delta_minor, e.delta_storage_type,
        a.opening_at AS account_opening_at, a.opening_minor AS account_opening_minor,
        typeof(a.opening_minor) AS account_opening_type,
        a.nature AS account_nature
        FROM v_live_account_entry e
        JOIN v_live_transaction t ON t.id=e.transaction_id
        JOIN account a ON a.id=e.account_id
        LEFT JOIN category c ON c.id=t.category_id
        LEFT JOIN account_entry single_entry ON single_entry.transaction_id=t.id AND single_entry.role='SINGLE'
        LEFT JOIN account single_account ON single_account.id=single_entry.account_id
        LEFT JOIN account_entry transfer_out ON transfer_out.transaction_id=t.id AND transfer_out.role='TRANSFER_OUT'
        LEFT JOIN account from_account ON from_account.id=transfer_out.account_id
        LEFT JOIN account_entry transfer_in ON transfer_in.transaction_id=t.id AND transfer_in.role='TRANSFER_IN'
        LEFT JOIN account to_account ON to_account.id=transfer_in.account_id
        WHERE e.account_id=:accountId AND t.type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        ORDER BY t.occurred_at ASC, t.id ASC, e.entry_id ASC""")
    fun observeAccountHistory(accountId: Long): Flow<List<AccountHistoryRow>>

    @Query("""SELECT t.*, typeof(t.settlement_minor) AS settlement_type,
        typeof(t.discount_minor) AS discount_type, typeof(t.fee_minor) AS fee_type,
        c.name AS category_name, c.icon_key AS category_icon_key, NULL AS category_color_argb,
        COALESCE(single_account.name, from_account.name) AS account_name, single_entry.account_id AS single_account_id,
        to_account.name AS target_account_name,
        transfer_out.account_id AS transfer_from_account_id, transfer_in.account_id AS transfer_to_account_id
        FROM business_transaction t
        LEFT JOIN category c ON c.id=t.category_id
        LEFT JOIN account_entry single_entry ON single_entry.transaction_id=t.id AND single_entry.role='SINGLE'
        LEFT JOIN account single_account ON single_account.id=single_entry.account_id
        LEFT JOIN account_entry transfer_out ON transfer_out.transaction_id=t.id AND transfer_out.role='TRANSFER_OUT'
        LEFT JOIN account from_account ON from_account.id=transfer_out.account_id
        LEFT JOIN account_entry transfer_in ON transfer_in.transaction_id=t.id AND transfer_in.role='TRANSFER_IN'
        LEFT JOIN account to_account ON to_account.id=transfer_in.account_id
        WHERE t.is_deleted=1 AND t.source IN ('MANUAL','AUTOMATION','IMPORT') AND t.type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        ORDER BY t.deleted_at DESC, t.id DESC""")
    fun observeTrash(): Flow<List<LedgerEntrySummary>>

    @Query("""SELECT t.*, typeof(t.settlement_minor) AS settlement_type,
        typeof(t.discount_minor) AS discount_type, typeof(t.fee_minor) AS fee_type,
        c.name AS category_name, c.icon_key AS category_icon_key, NULL AS category_color_argb,
        COALESCE(single_account.name, from_account.name) AS account_name, single_entry.account_id AS single_account_id,
        to_account.name AS target_account_name,
        transfer_out.account_id AS transfer_from_account_id, transfer_in.account_id AS transfer_to_account_id
        FROM v_live_transaction t
        LEFT JOIN category c ON c.id=t.category_id
        LEFT JOIN account_entry single_entry ON single_entry.transaction_id=t.id AND single_entry.role='SINGLE'
        LEFT JOIN account single_account ON single_account.id=single_entry.account_id
        LEFT JOIN account_entry transfer_out ON transfer_out.transaction_id=t.id AND transfer_out.role='TRANSFER_OUT'
        LEFT JOIN account from_account ON from_account.id=transfer_out.account_id
        LEFT JOIN account_entry transfer_in ON transfer_in.transaction_id=t.id AND transfer_in.role='TRANSFER_IN'
        LEFT JOIN account to_account ON to_account.id=transfer_in.account_id
        WHERE t.type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        ORDER BY t.occurred_at DESC, t.id DESC""")
    suspend fun liveSummariesForImport(): List<LedgerEntrySummary>

    @Query("""SELECT *, typeof(settlement_minor) AS settlement_type,
        typeof(discount_minor) AS discount_type, typeof(fee_minor) AS fee_type
        FROM business_transaction
        WHERE (:includeDeleted = 1 OR is_deleted = 0)
          AND type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        ORDER BY occurred_at DESC, id DESC""")
    suspend fun exportTransactions(includeDeleted: Boolean): List<CheckedTransaction>

    @Query("SELECT *, typeof(delta_minor) AS delta_type FROM account_entry ORDER BY transaction_id, id")
    suspend fun exportEntries(): List<CheckedEntry>

    @Query("""SELECT a.receipt_id, a.expense_id, a.amount_minor,
        typeof(a.amount_minor) AS amount_type, a.link_state,
        r.type AS receipt_type, r.occurred_at AS receipt_occurred_at, r.utc_offset_min AS receipt_utc_offset_min,
        r.time_precision AS receipt_time_precision, r.merchant AS receipt_merchant, r.note AS receipt_note,
        r.settlement_minor AS receipt_settlement_minor, typeof(r.settlement_minor) AS receipt_settlement_type,
        r.is_deleted AS receipt_deleted,
        e.occurred_at AS expense_occurred_at, e.utc_offset_min AS expense_utc_offset_min,
        e.time_precision AS expense_time_precision, e.merchant AS expense_merchant, ec.name AS expense_category_name,
        e.note AS expense_note,
        e.settlement_minor AS expense_settlement_minor, typeof(e.settlement_minor) AS expense_settlement_type,
        e.is_deleted AS expense_deleted
        FROM consumption_allocation a
        JOIN business_transaction r ON r.id = a.receipt_id
        JOIN business_transaction e ON e.id = a.expense_id
        LEFT JOIN category ec ON ec.id = e.category_id
        ORDER BY r.occurred_at DESC, r.id DESC, e.id DESC""")
    suspend fun exportAllocations(): List<ExportAllocationRow>

    @Query("SELECT *, typeof(expected_receipt_minor) AS expected_type FROM settlement_case")
    suspend fun exportSettlementCases(): List<CheckedSettlementCase>

    @Query("SELECT *, typeof(amount_minor) AS amount_type FROM receipt_income")
    suspend fun exportReceiptIncomes(): List<CheckedReceiptIncome>

    @Query("SELECT * FROM v_expense_components")
    suspend fun exportExpenseComponents(): List<ExpenseComponents>

    @Query("""SELECT tt.transaction_id, tg.id AS tag_id, tg.name AS tag_name
        FROM transaction_tag tt
        JOIN tag tg ON tg.id = tt.tag_id
        ORDER BY tt.transaction_id, tg.id""")
    suspend fun exportTransactionTags(): List<TransactionTagRow>

    @Query("SELECT id, operation_key, is_deleted, settlement_minor, typeof(settlement_minor) AS settlement_type, occurred_at FROM business_transaction")
    suspend fun allOperationKeyStates(): List<OperationKeyState>

    @Query("""SELECT *, typeof(settlement_minor) AS settlement_type,
        typeof(discount_minor) AS discount_type, typeof(fee_minor) AS fee_type
        FROM business_transaction WHERE id=:id""")
    suspend fun originalTransaction(id: Long): CheckedTransaction?

    @Query("""SELECT a.receipt_id AS receiptId, a.expense_id AS expenseId, a.amount_minor AS amountMinor,
        typeof(a.amount_minor) AS amountType, a.link_state AS linkState,
        r.type AS receiptType, r.settlement_minor AS receiptMinor, typeof(r.settlement_minor) AS receiptMinorType,
        r.is_deleted AS receiptDeleted,
        e.type AS expenseType, e.is_deleted AS expenseDeleted,
        EXISTS(SELECT 1 FROM settlement_case sc WHERE sc.expense_id=a.expense_id AND sc.kind=CASE
          WHEN r.type='REIMBURSEMENT' THEN 'REIMBURSEMENT' ELSE 'AA' END) AS hasSettlementCase
        FROM consumption_allocation a JOIN business_transaction r ON r.id=a.receipt_id
        JOIN business_transaction e ON e.id=a.expense_id
        WHERE a.receipt_id=:receiptId ORDER BY a.expense_id""")
    suspend fun allocationsForReceipt(receiptId: Long): List<AllocationRow>

    @Query("SELECT DISTINCT receipt_id FROM consumption_allocation WHERE receipt_id=:id OR expense_id=:id ORDER BY receipt_id")
    suspend fun affectedReceiptIds(id: Long): List<Long>

    @Query("SELECT DISTINCT expense_id FROM consumption_allocation WHERE receipt_id=:id OR expense_id=:id ORDER BY expense_id")
    suspend fun affectedExpenseIds(id: Long): List<Long>

    @Query("""SELECT r.id AS receiptId, r.type AS receiptType, r.is_deleted AS receiptDeleted,
        (SELECT COUNT(*) FROM consumption_allocation other
         WHERE other.receipt_id=r.id AND other.expense_id<>:expenseId) AS otherExpenseCount,
        r.occurred_at AS receiptOccurredAt, r.utc_offset_min AS receiptUtcOffsetMin,
        r.time_precision AS receiptTimePrecision,
        r.settlement_minor AS receiptSettlementMinor, typeof(r.settlement_minor) AS receiptSettlementType
        FROM consumption_allocation a JOIN business_transaction r ON r.id=a.receipt_id
        WHERE a.expense_id=:expenseId ORDER BY r.id""")
    suspend fun receiptImpact(expenseId: Long): List<ReceiptImpact>

    @Query("""SELECT a.receipt_id AS receiptId, a.expense_id AS expenseId, a.amount_minor AS amountMinor,
        typeof(a.amount_minor) AS amountType, a.link_state AS linkState, r.type AS receiptType,
        r.is_deleted AS receiptDeleted, e.is_deleted AS expenseDeleted,
        e.version AS expenseVersion, e.merchant AS expenseName, r.merchant AS receiptName,
        r.occurred_at AS receiptOccurredAt, r.utc_offset_min AS receiptUtcOffsetMin, r.time_precision AS receiptTimePrecision,
        ec.name AS expenseCategoryName,
        e.occurred_at AS expenseOccurredAt, e.utc_offset_min AS expenseUtcOffsetMin, e.time_precision AS expenseTimePrecision,
        e.settlement_minor AS expenseSettlementMinor, typeof(e.settlement_minor) AS expenseSettlementType,
        e.note AS expenseNote,
        r.settlement_minor AS receiptSettlementMinor, typeof(r.settlement_minor) AS receiptSettlementType
        FROM consumption_allocation a JOIN business_transaction r ON r.id=a.receipt_id
        JOIN business_transaction e ON e.id=a.expense_id
        LEFT JOIN category ec ON ec.id=e.category_id
        WHERE a.expense_id=:id OR a.receipt_id=:id ORDER BY r.occurred_at DESC,r.id DESC""")
    suspend fun receiptLinks(id: Long): List<ReceiptLink>

    @Query("SELECT *, typeof(expected_receipt_minor) AS expected_type FROM settlement_case WHERE expense_id=:expenseId ORDER BY kind")
    suspend fun settlementCases(expenseId: Long): List<CheckedSettlementCase>
    @Insert suspend fun insertSettlementCase(value: SettlementCase)
    @Query("""UPDATE settlement_case SET expected_receipt_minor=:expected, aa_participants=:participants, version=:nextVersion
        WHERE expense_id=:expenseId AND kind=:kind AND version=:version""")
    suspend fun updateSettlementExpected(expenseId: Long, kind: String, version: Long, nextVersion: Long, expected: Long?, participants: Int? = null): Int
    @Query("""UPDATE settlement_case SET status=:status, closed_at=:closedAt, version=:nextVersion, auto_closed=:automatic
        WHERE expense_id=:expenseId AND kind=:kind AND status=:currentStatus AND version=:version""")
    suspend fun updateSettlementStatus(expenseId: Long, kind: String, currentStatus: String, status: String,
                                       closedAt: Long?, version: Long, nextVersion: Long, automatic: Boolean): Int

    @Query("DELETE FROM settlement_case WHERE expense_id=:id AND kind=:kind AND version=:version")
    suspend fun removeSettlementCase(id: Long, kind: String, version: Long): Int

    @Query("SELECT *, typeof(amount_minor) AS amount_type FROM receipt_income WHERE receipt_id=:id")
    suspend fun receiptIncome(id: Long): CheckedReceiptIncome?
    @Insert suspend fun insertReceiptIncome(value: ReceiptIncome)
    @Query("DELETE FROM receipt_income WHERE receipt_id=:id")
    suspend fun removeReceiptIncome(id: Long)

    @Insert suspend fun insertAllocation(value: ConsumptionAllocation)
    @Query("DELETE FROM consumption_allocation WHERE receipt_id=:receiptId")
    suspend fun removeReceiptAllocations(receiptId: Long)
    @Query("""UPDATE consumption_allocation SET amount_minor=:amount
        WHERE receipt_id=:receiptId AND expense_id=:expenseId AND link_state='ACTIVE'""")
    suspend fun updateAllocationAmount(receiptId: Long, expenseId: Long, amount: Long): Int
    @Query("""DELETE FROM consumption_allocation WHERE receipt_id=:receiptId AND expense_id=:expenseId
        AND link_state='ACTIVE'""")
    suspend fun removeAllocation(receiptId: Long, expenseId: Long): Int
    @Query("""DELETE FROM consumption_allocation WHERE receipt_id=:receiptId AND expense_id=:expenseId
        AND link_state IN ('SUSPENDED','CONFLICT')""")
    suspend fun abandonCandidate(receiptId: Long, expenseId: Long): Int
    @Query("""UPDATE consumption_allocation SET amount_minor=:amount WHERE receipt_id=:receiptId
        AND expense_id=:expenseId AND link_state IN ('SUSPENDED','CONFLICT')""")
    suspend fun updateCandidateAmount(receiptId: Long, expenseId: Long, amount: Long): Int
    @Query("""UPDATE business_transaction SET version=:nextVersion,updated_at=:now
        WHERE id=:id AND version=:version AND is_deleted=0 AND source IN ('MANUAL','AUTOMATION','IMPORT')""")
    suspend fun bumpVersion(id: Long, version: Long, nextVersion: Long, now: Long): Int
    @Query("""UPDATE business_transaction SET version=:nextVersion,updated_at=:now
        WHERE id=:id AND version=:version AND source IN ('MANUAL','AUTOMATION','IMPORT')""")
    suspend fun bumpOriginalVersion(id: Long, version: Long, nextVersion: Long, now: Long): Int
    @Query("""SELECT *,typeof(settlement_minor) AS settlement_type,
        typeof(discount_minor) AS discount_type,typeof(fee_minor) AS fee_type
        FROM v_live_transaction WHERE type='EXPENSE' AND source IN ('MANUAL','AUTOMATION','IMPORT')
        ORDER BY occurred_at DESC,id DESC""")
    suspend fun eligibleExpenses(): List<CheckedTransaction>

    @Query("""SELECT t.*, typeof(t.settlement_minor) AS settlement_type,
        typeof(t.discount_minor) AS discount_type, typeof(t.fee_minor) AS fee_type,
        c.name AS category_name,
        (SELECT sc.status FROM settlement_case sc WHERE sc.expense_id=t.id AND sc.kind='REIMBURSEMENT') AS reimbursement_status,
        (SELECT sc.status FROM settlement_case sc WHERE sc.expense_id=t.id AND sc.kind='AA') AS aa_status
        FROM v_live_transaction t
        LEFT JOIN category c ON c.id=t.category_id
        WHERE t.type='EXPENSE' AND t.source IN ('MANUAL','AUTOMATION','IMPORT')
        ORDER BY t.occurred_at DESC, t.id DESC""")
    suspend fun receiptExpenseOptions(): List<ReceiptExpenseRow>

    @Query("""SELECT t.*, typeof(t.settlement_minor) AS settlement_type,
        typeof(t.discount_minor) AS discount_type, typeof(t.fee_minor) AS fee_type,
        c.name AS category_name,
        r.status AS reimbursement_status, a.status AS aa_status,
        a.aa_participants AS participants, a.expected_receipt_minor AS aaExpected,
        r.expected_receipt_minor AS reimbursementExpected,
        v.aa_minor AS aaReceived, v.reimbursement_minor AS reimbursementReceived,
        (typeof(a.expected_receipt_minor) IN ('integer','null') AND typeof(r.expected_receipt_minor) IN ('integer','null')
            AND v.aa_storage_type='integer' AND v.reimbursement_storage_type='integer') AS amountsValid
        FROM v_live_transaction t LEFT JOIN category c ON c.id=t.category_id
        JOIN v_expense_components v ON v.expense_id=t.id
        LEFT JOIN settlement_case a ON a.expense_id=t.id AND a.kind='AA'
        LEFT JOIN settlement_case r ON r.expense_id=t.id AND r.kind='REIMBURSEMENT'
        WHERE t.type='EXPENSE' AND (a.status='OPEN' OR r.status='OPEN')
        ORDER BY t.occurred_at DESC,t.id DESC""")
    fun observePendingExpenses(): Flow<List<PendingExpenseRow>>

    @Query("""SELECT t.*, typeof(t.settlement_minor) AS settlement_type,
        typeof(t.discount_minor) AS discount_type, typeof(t.fee_minor) AS fee_type
        FROM v_live_transaction t WHERE t.type IN ('REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        ORDER BY t.occurred_at DESC,t.id DESC""")
    suspend fun liveReceiptsNow(): List<CheckedTransaction>

    @Query("""SELECT i.*, typeof(i.amount_minor) AS amount_type
        FROM receipt_income i JOIN v_live_transaction t ON t.id=i.receipt_id""")
    fun observeLiveReceiptIncomes(): Flow<List<CheckedReceiptIncome>>

    @Query("""SELECT i.*, typeof(i.amount_minor) AS amount_type
        FROM receipt_income i JOIN v_live_transaction t ON t.id=i.receipt_id""")
    suspend fun liveReceiptIncomesNow(): List<CheckedReceiptIncome>

    @Query("""SELECT a.receipt_id, a.amount_minor, typeof(a.amount_minor) AS amount_type
        FROM v_effective_allocation a""")
    suspend fun effectiveAllocationAmountsNow(): List<CheckedReceiptAllocationAmount>

    @Query("""SELECT * FROM v_expense_components
        WHERE refund_rebate_minor>0 OR reimbursement_minor>0 OR aa_minor>0
           OR open_count>0 OR restore_conflict_count>0""")
    fun observeReturnedExpenses(): Flow<List<ExpenseComponents>>

    @Query("UPDATE consumption_allocation SET link_state='SUSPENDED' WHERE receipt_id=:id OR expense_id=:id")
    suspend fun suspendAllocations(id: Long)

    @Query("""UPDATE consumption_allocation SET link_state=:state WHERE receipt_id=:receiptId AND expense_id=:expenseId
        AND link_state IN ('SUSPENDED','CONFLICT')""")
    suspend fun setCandidateState(receiptId: Long, expenseId: Long, state: String): Int

    @Query("SELECT * FROM v_expense_components WHERE expense_id=:id")
    suspend fun expenseComponents(id: Long): ExpenseComponents?

    @Query("SELECT * FROM v_expense_components")
    suspend fun allExpenseComponents(): List<ExpenseComponents>

    @Query("""UPDATE business_transaction SET category_id=:categoryId, updated_at=:updatedAt, version=:nextVersion
        WHERE id=:id AND version=:expectedVersion AND is_deleted=0 AND source IN ('MANUAL','AUTOMATION','IMPORT')
          AND type IN ('EXPENSE','INCOME')""")
    suspend fun updateCategory(
        id: Long,
        expectedVersion: Long,
        nextVersion: Long,
        categoryId: Long?,
        updatedAt: Long,
    ): Int

    @Query("""UPDATE business_transaction SET exclude_from_stats=:excludeFromStats,
        exclude_from_budget=:excludeFromBudget, updated_at=:updatedAt, version=:nextVersion
        WHERE id=:id AND version=:expectedVersion AND is_deleted=0 AND source IN ('MANUAL','AUTOMATION','IMPORT')
          AND type IN ('EXPENSE','INCOME')""")
    suspend fun updateExclusionFlags(
        id: Long,
        expectedVersion: Long,
        nextVersion: Long,
        excludeFromStats: Boolean,
        excludeFromBudget: Boolean,
        updatedAt: Long,
    ): Int

    @Query("""UPDATE business_transaction SET is_deleted=1, deleted_at=:now, updated_at=:now, version=:nextVersion
        WHERE id=:id AND version=:expectedVersion AND is_deleted=0 AND source IN ('MANUAL','AUTOMATION','IMPORT')
          AND type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')""")
    suspend fun softDelete(id: Long, expectedVersion: Long, nextVersion: Long, now: Long): Int

    @Query("""UPDATE business_transaction SET is_deleted=0, deleted_at=NULL, updated_at=:now, version=:nextVersion
        WHERE id=:id AND version=:expectedVersion AND is_deleted=1 AND source IN ('MANUAL','AUTOMATION','IMPORT')
          AND type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')""")
    suspend fun restore(id: Long, expectedVersion: Long, nextVersion: Long, now: Long): Int

    @Query("SELECT EXISTS(SELECT 1 FROM business_transaction WHERE fee_parent_id=:id)")
    suspend fun hasFeeDependents(id: Long): Boolean

    @Query("""DELETE FROM business_transaction WHERE id=:id AND version=:expectedVersion AND is_deleted=1
        AND source IN ('MANUAL','AUTOMATION','IMPORT') AND type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')""")
    suspend fun permanentlyDelete(id: Long, expectedVersion: Long): Int

    @Query("""SELECT *, typeof(settlement_minor) AS settlement_type,
        typeof(discount_minor) AS discount_type, typeof(fee_minor) AS fee_type
        FROM v_live_transaction WHERE id=:id AND type IN ('EXPENSE','INCOME','TRANSFER','ADJUSTMENT','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')""")
    suspend fun liveTransaction(id: Long): CheckedTransaction?

    @Query("""SELECT *, typeof(settlement_minor) AS settlement_type,
        typeof(discount_minor) AS discount_type, typeof(fee_minor) AS fee_type
        FROM v_live_transaction WHERE id IN (:ids) AND type IN ('EXPENSE','INCOME')""")
    suspend fun reviewTransactions(ids: List<Long>): List<CheckedTransaction>

    @Query("""SELECT *, typeof(settlement_minor) AS settlement_type,
        typeof(discount_minor) AS discount_type, typeof(fee_minor) AS fee_type
        FROM v_live_transaction
        WHERE type=:type AND settlement_minor=:settlementMinor
          AND occurred_at BETWEEN :fromOccurredAt AND :toOccurredAt
        ORDER BY occurred_at DESC, id DESC""")
    suspend fun liveTransactionsByTypeAmountInWindow(
        type: String,
        settlementMinor: Long,
        fromOccurredAt: Long,
        toOccurredAt: Long,
    ): List<CheckedTransaction>

    @Query("""SELECT t.id AS transactionId, a.id AS fromId, b.id AS toId, a.name AS fromName, b.name AS toName
        FROM v_live_transaction t
        JOIN account_entry x ON x.transaction_id=t.id AND x.role='TRANSFER_OUT'
        JOIN account_entry y ON y.transaction_id=t.id AND y.role='TRANSFER_IN'
        JOIN account a ON a.id=x.account_id JOIN account b ON b.id=y.account_id
        WHERE t.type='TRANSFER'""")
    fun observeTransferSummaries(): Flow<List<TransferSummary>>

    @Insert suspend fun insertTransaction(value: BusinessTransaction): Long
    @Insert suspend fun insertEntry(value: AccountEntry): Long
    @Insert suspend fun insertItems(values: List<TransactionItem>)
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTransactionTag(value: TransactionTag)
    @Query("""SELECT tg.* FROM tag tg
        JOIN transaction_tag tt ON tt.tag_id = tg.id
        WHERE tt.transaction_id = :transactionId
        ORDER BY tg.name COLLATE NOCASE, tg.id""")
    suspend fun tagsForTransaction(transactionId: Long): List<Tag>
    @Query("DELETE FROM transaction_tag WHERE transaction_id = :transactionId")
    suspend fun removeTransactionTags(transactionId: Long)
    @Query("""UPDATE business_transaction SET type=:newType, settlement_minor=:amount,
        discount_minor=:discountMinor,
        occurred_at=:occurredAt, utc_offset_min=:utcOffsetMin, time_precision=:timePrecision,
        category_id=:categoryId, merchant=:merchant, note=:note,
        exclude_from_stats=:excludeFromStats, exclude_from_budget=:excludeFromBudget,
        updated_at=:updatedAt, version=:nextVersion
        WHERE id=:id AND version=:expectedVersion AND is_deleted=0 AND type=:type""")
    suspend fun updateManualFinancial(id: Long, expectedVersion: Long, nextVersion: Long, type: String,
        amount: Long, occurredAt: Long, utcOffsetMin: Int, timePrecision: String,
        categoryId: Long?, merchant: String?, note: String?, updatedAt: Long, newType: String = type,
        excludeFromStats: Boolean = false, excludeFromBudget: Boolean = false,
        discountMinor: Long = 0L): Int
    @Query("""UPDATE business_transaction SET occurred_at=:occurredAt, utc_offset_min=:utcOffsetMin,
        discount_minor=:discountMinor,
        time_precision=:timePrecision, category_id=:categoryId, merchant=:merchant, note=:note,
        exclude_from_stats=:excludeFromStats, exclude_from_budget=:excludeFromBudget,
        updated_at=:updatedAt, version=:nextVersion
        WHERE id=:id AND version=:expectedVersion AND is_deleted=0 AND type=:type""")
    suspend fun updateManualSameAmount(id: Long, expectedVersion: Long, nextVersion: Long, type: String,
        occurredAt: Long, utcOffsetMin: Int, timePrecision: String, categoryId: Long?, merchant: String?,
        note: String?, updatedAt: Long,
        excludeFromStats: Boolean = false, excludeFromBudget: Boolean = false,
        discountMinor: Long = 0L): Int

    @Query("""UPDATE business_transaction
        SET occurred_at=:occurredAt, utc_offset_min=:utcOffsetMin, time_precision=:timePrecision,
            merchant=:merchant, note=:note, discount_minor=:discountMinor,
            updated_at=:updatedAt, version=:nextVersion
        WHERE id=:id AND version=:expectedVersion AND is_deleted=0
          AND source='AUTOMATION' AND type='EXPENSE' AND settlement_minor=:expectedSettlementMinor""")
    suspend fun enrichSavedAutomationTransaction(
        id: Long,
        expectedVersion: Long,
        nextVersion: Long,
        expectedSettlementMinor: Long,
        occurredAt: Long,
        utcOffsetMin: Int,
        timePrecision: String,
        merchant: String?,
        note: String?,
        discountMinor: Long,
        updatedAt: Long,
    ): Int
    @Query("DELETE FROM account_entry WHERE id=:id AND transaction_id=:transactionId AND role='SINGLE'")
    suspend fun removeSingleEntry(id: Long, transactionId: Long): Int
    @Query("DELETE FROM account_entry WHERE transaction_id=:transactionId AND role IN ('TRANSFER_OUT','TRANSFER_IN')")
    suspend fun removeTransferEntries(transactionId: Long): Int
    @Query("""UPDATE account_entry SET account_id=:accountId, delta_minor=:delta,
        reconciled=0, reconciled_at=NULL WHERE id=:id AND transaction_id=:transactionId AND role='SINGLE'""")
    suspend fun rewriteSingleEntry(id: Long, transactionId: Long, accountId: Long, delta: Long): Int
    @Query("UPDATE account_entry SET reconciled=0, reconciled_at=NULL WHERE id=:id AND transaction_id=:transactionId AND role='SINGLE'")
    suspend fun resetSingleReconciliation(id: Long, transactionId: Long): Int
    @Query("DELETE FROM transaction_item WHERE transaction_id=:transactionId")
    suspend fun removeItems(transactionId: Long)
    @Query("""SELECT *,
        typeof(observed_settlement_minor) AS settlement_type FROM transaction_item WHERE transaction_id=:id ORDER BY line_no""")
    suspend fun itemRows(id: Long): List<CheckedItem>
    suspend fun items(id: Long): List<TransactionItem> = itemRows(id).map { it.checked() }
    @Query("SELECT *, typeof(delta_minor) AS delta_type FROM account_entry WHERE transaction_id=:id ORDER BY id")
    suspend fun entryRows(id: Long): List<CheckedEntry>
    suspend fun entries(id: Long): List<AccountEntry> = entryRows(id).map { it.checked() }

    @Query("""UPDATE account SET opening_minor=:amount, opening_at=:at, version=:next
        WHERE id=:id AND version=:expected""")
    suspend fun moveOpening(id: Long, expected: Long, next: Long, amount: Long, at: Long): Int
}
