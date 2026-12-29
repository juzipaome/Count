package dev.count.ledger.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class CheckedStatisticsAmount(
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    @ColumnInfo(name = "storage_type") val storageType: String,
) {
    fun checked(): Long {
        check(storageType == "integer") { "统计金额存储类型异常" }
        return amountMinor
    }
}

data class StatisticsIncomeRow(
    @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "category_id") val categoryId: Long?,
    @ColumnInfo(name = "income_date") val incomeDate: String,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    @ColumnInfo(name = "storage_type") val storageType: String,
    @ColumnInfo(name = "from_receipt") val fromReceipt: Boolean,
) {
    fun checked(): StatisticsIncomeRow {
        check(storageType == "integer" && amountMinor > 0L) { "收入统计金额存储类型异常" }
        return this
    }
}

data class CheckedStatisticsEntry(
    @ColumnInfo(name = "business_type") val businessType: String,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    @ColumnInfo(name = "storage_type") val storageType: String,
)

data class PeriodDetailRow(
    @androidx.room.Embedded val entry: LedgerEntrySummary,
    @androidx.room.Embedded(prefix = "ec_") val expenseComponents: ExpenseComponents?,
    @ColumnInfo(name = "receipt_income_category_id") val receiptIncomeCategoryId: Long?,
    @ColumnInfo(name = "receipt_income_amount_minor") val receiptIncomeAmountMinor: Long?,
    @ColumnInfo(name = "receipt_income_storage_type") val receiptIncomeStorageType: String?,
) {
    fun checkedEntry(): LedgerEntrySummary = entry.checked()

    fun checkedExpenseComponents(): ExpenseComponents =
        requireNotNull(expenseComponents) { "支出净额投影缺失" }

    fun checkedReceiptIncome(): StatisticsIncomeRow? {
        if (receiptIncomeAmountMinor == null && receiptIncomeStorageType == null) return null
        val amount = checkNotNull(receiptIncomeAmountMinor) { "收入统计金额存储类型异常" }
        check(receiptIncomeStorageType == "integer" && amount > 0L) { "收入统计金额存储类型异常" }
        return StatisticsIncomeRow(
            transactionId = entry.transaction.id,
            categoryId = receiptIncomeCategoryId,
            incomeDate = "",
            amountMinor = amount,
            storageType = receiptIncomeStorageType,
            fromReceipt = true,
        )
    }
}

@Dao
interface StatisticsDao {
    @Query("""SELECT * FROM v_expense_components
        WHERE exclude_from_stats = 0 AND expense_date>=:start AND expense_date<:end""")
    fun expenses(start: String, end: String): Flow<List<ExpenseComponents>>

    @Query("""SELECT * FROM v_expense_components
        WHERE exclude_from_stats = 0 AND expense_date>=:start AND expense_date<:end""")
    suspend fun expensesNow(start: String, end: String): List<ExpenseComponents>

    @Query("""SELECT settlement_minor AS amount_minor, typeof(settlement_minor) AS storage_type
        FROM v_live_transaction WHERE type='INCOME' AND exclude_from_stats = 0
        AND date(occurred_at / 1000, 'unixepoch', printf('%+d minutes', utc_offset_min))>=:start
        AND date(occurred_at / 1000, 'unixepoch', printf('%+d minutes', utc_offset_min))<:end
        UNION ALL
        SELECT i.amount_minor, typeof(i.amount_minor) FROM receipt_income i
        JOIN v_live_transaction t ON t.id=i.receipt_id
        WHERE t.type IN ('REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))>=:start
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))<:end""")
    fun incomes(start: String, end: String): Flow<List<CheckedStatisticsAmount>>

    @Query("""SELECT t.id AS transaction_id, t.category_id AS category_id,
        date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min)) AS income_date,
        t.settlement_minor AS amount_minor, typeof(t.settlement_minor) AS storage_type,
        0 AS from_receipt
        FROM v_live_transaction t WHERE t.type='INCOME' AND t.exclude_from_stats = 0
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))>=:start
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))<:end
        UNION ALL
        SELECT t.id AS transaction_id, i.category_id AS category_id,
        date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min)) AS income_date,
        i.amount_minor AS amount_minor, typeof(i.amount_minor) AS storage_type,
        1 AS from_receipt
        FROM receipt_income i
        JOIN v_live_transaction t ON t.id=i.receipt_id
        WHERE t.type IN ('REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))>=:start
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))<:end""")
    fun incomeRows(start: String, end: String): Flow<List<StatisticsIncomeRow>>

    @Query("""SELECT t.id AS transaction_id, t.category_id AS category_id,
        date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min)) AS income_date,
        t.settlement_minor AS amount_minor, typeof(t.settlement_minor) AS storage_type,
        0 AS from_receipt
        FROM v_live_transaction t WHERE t.type='INCOME' AND t.exclude_from_stats = 0
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))>=:start
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))<:end
        UNION ALL
        SELECT t.id AS transaction_id, i.category_id AS category_id,
        date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min)) AS income_date,
        i.amount_minor AS amount_minor, typeof(i.amount_minor) AS storage_type,
        1 AS from_receipt
        FROM receipt_income i
        JOIN v_live_transaction t ON t.id=i.receipt_id
        WHERE t.type IN ('REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))>=:start
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))<:end""")
    suspend fun incomeRowsNow(start: String, end: String): List<StatisticsIncomeRow>

    @Query("""SELECT e.business_type, e.delta_minor AS amount_minor, e.delta_storage_type AS storage_type
        FROM v_live_account_entry e JOIN v_live_transaction t ON t.id=e.transaction_id
        WHERE date(e.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))>=:start
        AND date(e.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))<:end""")
    fun externalEntries(start: String, end: String): Flow<List<CheckedStatisticsEntry>>

    @Query("""SELECT e.business_type, e.delta_minor AS amount_minor, e.delta_storage_type AS storage_type
        FROM v_live_account_entry e JOIN v_live_transaction t ON t.id=e.transaction_id
        WHERE date(e.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))>=:start
        AND date(e.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))<:end""")
    suspend fun externalEntriesNow(start: String, end: String): List<CheckedStatisticsEntry>

    @Query("""SELECT t.*, typeof(t.settlement_minor) AS settlement_type,
        typeof(t.discount_minor) AS discount_type, typeof(t.fee_minor) AS fee_type,
        c.name AS category_name, c.icon_key AS category_icon_key, NULL AS category_color_argb,
        COALESCE(single_account.name, from_account.name) AS account_name, single_entry.account_id AS single_account_id,
        to_account.name AS target_account_name,
        transfer_out.account_id AS transfer_from_account_id, transfer_in.account_id AS transfer_to_account_id,
        ec.expense_id AS ec_expense_id, ec.category_id AS ec_category_id, ec.expense_date AS ec_expense_date,
        ec.gross_minor AS ec_gross_minor, ec.refund_rebate_minor AS ec_refund_rebate_minor,
        ec.reimbursement_minor AS ec_reimbursement_minor, ec.aa_minor AS ec_aa_minor,
        ec.open_count AS ec_open_count, ec.restore_conflict_count AS ec_restore_conflict_count,
        ec.gross_storage_type AS ec_gross_storage_type, ec.refund_storage_type AS ec_refund_storage_type,
        ec.reimbursement_storage_type AS ec_reimbursement_storage_type, ec.aa_storage_type AS ec_aa_storage_type,
        ec.exclude_from_stats AS ec_exclude_from_stats, ec.exclude_from_budget AS ec_exclude_from_budget,
        ri.category_id AS receipt_income_category_id, ri.amount_minor AS receipt_income_amount_minor,
        CASE WHEN ri.receipt_id IS NULL THEN NULL ELSE typeof(ri.amount_minor) END AS receipt_income_storage_type
        FROM v_live_transaction t
        LEFT JOIN category c ON c.id=t.category_id
        LEFT JOIN account_entry single_entry ON single_entry.transaction_id=t.id AND single_entry.role='SINGLE'
        LEFT JOIN account single_account ON single_account.id=single_entry.account_id
        LEFT JOIN account_entry transfer_out ON transfer_out.transaction_id=t.id AND transfer_out.role='TRANSFER_OUT'
        LEFT JOIN account from_account ON from_account.id=transfer_out.account_id
        LEFT JOIN account_entry transfer_in ON transfer_in.transaction_id=t.id AND transfer_in.role='TRANSFER_IN'
        LEFT JOIN account to_account ON to_account.id=transfer_in.account_id
        LEFT JOIN v_expense_components ec ON ec.expense_id=t.id
        LEFT JOIN receipt_income ri ON ri.receipt_id=t.id
        WHERE t.type IN ('EXPENSE','INCOME','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        AND t.exclude_from_stats = 0
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))>=:start
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))<:end
        ORDER BY t.occurred_at DESC, t.id DESC""")
    fun periodDetailRows(start: String, end: String): Flow<List<PeriodDetailRow>>

    @Query("""SELECT t.*, typeof(t.settlement_minor) AS settlement_type,
        typeof(t.discount_minor) AS discount_type, typeof(t.fee_minor) AS fee_type,
        c.name AS category_name, c.icon_key AS category_icon_key, NULL AS category_color_argb,
        COALESCE(single_account.name, from_account.name) AS account_name, single_entry.account_id AS single_account_id,
        to_account.name AS target_account_name,
        transfer_out.account_id AS transfer_from_account_id, transfer_in.account_id AS transfer_to_account_id,
        ec.expense_id AS ec_expense_id, ec.category_id AS ec_category_id, ec.expense_date AS ec_expense_date,
        ec.gross_minor AS ec_gross_minor, ec.refund_rebate_minor AS ec_refund_rebate_minor,
        ec.reimbursement_minor AS ec_reimbursement_minor, ec.aa_minor AS ec_aa_minor,
        ec.open_count AS ec_open_count, ec.restore_conflict_count AS ec_restore_conflict_count,
        ec.gross_storage_type AS ec_gross_storage_type, ec.refund_storage_type AS ec_refund_storage_type,
        ec.reimbursement_storage_type AS ec_reimbursement_storage_type, ec.aa_storage_type AS ec_aa_storage_type,
        ec.exclude_from_stats AS ec_exclude_from_stats, ec.exclude_from_budget AS ec_exclude_from_budget,
        ri.category_id AS receipt_income_category_id, ri.amount_minor AS receipt_income_amount_minor,
        CASE WHEN ri.receipt_id IS NULL THEN NULL ELSE typeof(ri.amount_minor) END AS receipt_income_storage_type
        FROM v_live_transaction t
        LEFT JOIN category c ON c.id=t.category_id
        LEFT JOIN account_entry single_entry ON single_entry.transaction_id=t.id AND single_entry.role='SINGLE'
        LEFT JOIN account single_account ON single_account.id=single_entry.account_id
        LEFT JOIN account_entry transfer_out ON transfer_out.transaction_id=t.id AND transfer_out.role='TRANSFER_OUT'
        LEFT JOIN account from_account ON from_account.id=transfer_out.account_id
        LEFT JOIN account_entry transfer_in ON transfer_in.transaction_id=t.id AND transfer_in.role='TRANSFER_IN'
        LEFT JOIN account to_account ON to_account.id=transfer_in.account_id
        LEFT JOIN v_expense_components ec ON ec.expense_id=t.id
        LEFT JOIN receipt_income ri ON ri.receipt_id=t.id
        WHERE t.type IN ('EXPENSE','INCOME','REFUND','REBATE','REIMBURSEMENT','AA_RECEIPT')
        AND t.exclude_from_stats = 0
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))>=:start
        AND date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min))<:end
        ORDER BY t.occurred_at DESC, t.id DESC""")
    suspend fun periodDetailRowsNow(start: String, end: String): List<PeriodDetailRow>
}
