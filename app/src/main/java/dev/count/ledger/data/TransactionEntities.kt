package dev.count.ledger.data

import androidx.room.ColumnInfo
import androidx.room.DatabaseView
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

// Snapshot populated only by the migration. Item IDs describe the original observation.
@Entity(tableName = "legacy_original_amount", foreignKeys = [
    ForeignKey(entity = BusinessTransaction::class, parentColumns = ["id"], childColumns = ["transaction_id"], onDelete = ForeignKey.CASCADE),
], indices = [Index(value = ["transaction_id"], name = "ix_legacy_original_transaction")])
data class LegacyOriginalAmount(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "item_id") val itemId: Long?,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    val code: String,
    @ColumnInfo(name = "fraction_digits") val fractionDigits: Int,
)

@Entity(tableName = "debt_case")
data class DebtCase(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val direction: String,
    val counterparty: String? = null,
    val note: String? = null,
    @ColumnInfo(defaultValue = "'OPEN'") val status: String = "OPEN",
    @ColumnInfo(defaultValue = "1") val version: Long = 1,
)

@Entity(
    tableName = "business_transaction",
    foreignKeys = [
        ForeignKey(entity = Category::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = DebtCase::class, parentColumns = ["id"], childColumns = ["debt_case_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = BusinessTransaction::class, parentColumns = ["id"], childColumns = ["fee_parent_id"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [
        Index(value = ["operation_key"], unique = true, name = "ux_tx_operation"),
        Index(value = ["is_deleted", "occurred_at", "id"], name = "ix_tx_time"),
        Index(value = ["is_deleted", "type", "occurred_at", "id"], name = "ix_tx_type_time"),
        Index(value = ["category_id"], name = "ix_tx_category"),
        Index(value = ["is_deleted", "deleted_at", "id"], name = "ix_tx_trash"),
        Index(value = ["debt_case_id"], name = "ix_tx_debt"),
        Index(value = ["fee_parent_id"], name = "ix_tx_fee_parent"),
    ],
)
data class BusinessTransaction(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "operation_key") val operationKey: String,
    val type: String,
    @ColumnInfo(name = "settlement_minor") val settlementMinor: Long,
    @ColumnInfo(name = "occurred_at") val occurredAt: Long,
    @ColumnInfo(name = "utc_offset_min") val utcOffsetMin: Int,
    @ColumnInfo(name = "time_precision", defaultValue = "'EXACT'") val timePrecision: String = "EXACT",
    @ColumnInfo(name = "category_id") val categoryId: Long? = null,
    val merchant: String? = null,
    val note: String? = null,
    @ColumnInfo(name = "discount_minor", defaultValue = "0") val discountMinor: Long = 0,
    @ColumnInfo(name = "fee_minor", defaultValue = "0") val feeMinor: Long = 0,
    @ColumnInfo(name = "fee_parent_id") val feeParentId: Long? = null,
    @ColumnInfo(name = "debt_case_id") val debtCaseId: Long? = null,
    val source: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "is_deleted", defaultValue = "0") val isDeleted: Boolean = false,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long? = null,
    @ColumnInfo(defaultValue = "1") val version: Long = 1,
    @ColumnInfo(name = "exclude_from_stats", defaultValue = "0") val excludeFromStats: Boolean = false,
    @ColumnInfo(name = "exclude_from_budget", defaultValue = "0") val excludeFromBudget: Boolean = false,
    @ColumnInfo(name = "location_name") val locationName: String? = null,
    @ColumnInfo(name = "location_address") val locationAddress: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
)

@Entity(
    tableName = "transaction_tag",
    primaryKeys = ["transaction_id", "tag_id"],
    foreignKeys = [
        ForeignKey(entity = BusinessTransaction::class, parentColumns = ["id"], childColumns = ["transaction_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = Tag::class, parentColumns = ["id"], childColumns = ["tag_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index(value = ["tag_id", "transaction_id"], name = "ix_tag_transactions")],
)
data class TransactionTag(
    @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "tag_id") val tagId: Long,
)

@Entity(
    tableName = "account_entry",
    foreignKeys = [
        ForeignKey(entity = BusinessTransaction::class, parentColumns = ["id"], childColumns = ["transaction_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = Account::class, parentColumns = ["id"], childColumns = ["account_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index(value = ["transaction_id", "role"], unique = true, name = "ux_entry_role"), Index(value = ["account_id"], name = "ix_entry_account")],
)
data class AccountEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "account_id") val accountId: Long,
    val role: String,
    @ColumnInfo(name = "delta_minor") val deltaMinor: Long,
    @ColumnInfo(defaultValue = "0") val reconciled: Boolean = false,
    @ColumnInfo(name = "reconciled_at") val reconciledAt: Long? = null,
)

@Entity(
    tableName = "transaction_item",
    foreignKeys = [
        ForeignKey(entity = BusinessTransaction::class, parentColumns = ["id"], childColumns = ["transaction_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = Category::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = Category::class, parentColumns = ["id"], childColumns = ["suggested_category_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index(value = ["transaction_id", "line_no"], unique = true, name = "ux_item_line"), Index(value = ["category_id"], name = "ix_item_category"), Index(value = ["suggested_category_id"], name = "ix_item_suggested_category")],
)
data class TransactionItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "line_no") val lineNo: Int,
    @ColumnInfo(name = "product_name") val productName: String,
    @ColumnInfo(name = "quantity_text") val quantityText: String? = null,
    @ColumnInfo(name = "observed_settlement_minor") val observedSettlementMinor: Long? = null,
    @ColumnInfo(name = "suggested_category_id") val suggestedCategoryId: Long? = null,
    @ColumnInfo(name = "category_id") val categoryId: Long? = null,
    val source: String,
    val note: String? = null,
)

@DatabaseView(viewName = "v_live_transaction", value = "SELECT * FROM business_transaction WHERE is_deleted = 0")
data class LiveTransaction(
    @androidx.room.Embedded val transaction: BusinessTransaction,
)

@DatabaseView(viewName = "v_live_account_entry", value = """SELECT e.id AS entry_id, e.transaction_id, e.account_id, e.role,
    e.delta_minor, typeof(e.delta_minor) AS delta_storage_type, e.reconciled, e.reconciled_at,
    t.occurred_at, t.type AS business_type
    FROM account_entry e JOIN v_live_transaction t ON t.id = e.transaction_id""")
data class LiveAccountEntry(
    @ColumnInfo(name = "entry_id") val entryId: Long,
    @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "account_id") val accountId: Long,
    val role: String,
    @ColumnInfo(name = "delta_minor") val deltaMinor: Long,
    @ColumnInfo(name = "delta_storage_type") val deltaStorageType: String,
    val reconciled: Boolean,
    @ColumnInfo(name = "reconciled_at") val reconciledAt: Long?,
    @ColumnInfo(name = "occurred_at") val occurredAt: Long,
    @ColumnInfo(name = "business_type") val businessType: String,
)

@Entity(tableName = "settlement_case", primaryKeys = ["expense_id", "kind"], foreignKeys = [
    ForeignKey(entity = BusinessTransaction::class, parentColumns = ["id"], childColumns = ["expense_id"], onDelete = ForeignKey.CASCADE),
])
data class SettlementCase(
    @ColumnInfo(name = "expense_id") val expenseId: Long,
    val kind: String,
    @ColumnInfo(defaultValue = "'OPEN'") val status: String = "OPEN",
    @ColumnInfo(name = "expected_receipt_minor") val expectedReceiptMinor: Long? = null,
    @ColumnInfo(name = "closed_at") val closedAt: Long? = null,
    val note: String? = null,
    @ColumnInfo(defaultValue = "1") val version: Long = 1,
    @ColumnInfo(name = "auto_closed", defaultValue = "0") val autoClosed: Boolean = false,
    @ColumnInfo(name = "aa_participants") val aaParticipants: Int? = null,
)

@Entity(tableName = "receipt_income", foreignKeys = [
    ForeignKey(entity = BusinessTransaction::class, parentColumns = ["id"], childColumns = ["receipt_id"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = Category::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["category_id"], name = "ix_receipt_income_category")])
data class ReceiptIncome(
    @PrimaryKey @ColumnInfo(name = "receipt_id") val receiptId: Long,
    @ColumnInfo(name = "category_id") val categoryId: Long,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
)

@Entity(tableName = "consumption_allocation", primaryKeys = ["receipt_id", "expense_id"], foreignKeys = [
    ForeignKey(entity = BusinessTransaction::class, parentColumns = ["id"], childColumns = ["receipt_id"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = BusinessTransaction::class, parentColumns = ["id"], childColumns = ["expense_id"], onDelete = ForeignKey.CASCADE),
], indices = [Index(value = ["expense_id", "link_state", "receipt_id"], name = "ix_allocation_expense")])
data class ConsumptionAllocation(
    @ColumnInfo(name = "receipt_id") val receiptId: Long,
    @ColumnInfo(name = "expense_id") val expenseId: Long,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    @ColumnInfo(name = "link_state", defaultValue = "'ACTIVE'") val linkState: String = "ACTIVE",
)

@DatabaseView(viewName = "v_effective_allocation", value = """SELECT a.receipt_id, a.expense_id, a.amount_minor
    FROM consumption_allocation a JOIN v_live_transaction r ON r.id=a.receipt_id
    JOIN v_live_transaction e ON e.id=a.expense_id WHERE a.link_state='ACTIVE'""")
data class EffectiveAllocation(
    @ColumnInfo(name = "receipt_id") val receiptId: Long,
    @ColumnInfo(name = "expense_id") val expenseId: Long,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
)

@DatabaseView(viewName = "v_expense_components", value = """WITH credit AS (
    SELECT a.expense_id,
      SUM(CASE WHEN r.type IN ('REFUND','REBATE') THEN a.amount_minor ELSE 0 END) AS refund_rebate_minor,
      SUM(CASE WHEN r.type='REIMBURSEMENT' THEN a.amount_minor ELSE 0 END) AS reimbursement_minor,
      SUM(CASE WHEN r.type='AA_RECEIPT' THEN a.amount_minor ELSE 0 END) AS aa_minor
    FROM v_effective_allocation a JOIN v_live_transaction r ON r.id=a.receipt_id GROUP BY a.expense_id
), settlement AS (
    SELECT sc.expense_id, SUM(CASE WHEN sc.status='OPEN' THEN 1 ELSE 0 END) AS open_count
    FROM settlement_case sc JOIN v_live_transaction e ON e.id=sc.expense_id GROUP BY sc.expense_id
), restoration_conflict AS (
    SELECT a.expense_id, COUNT(*) AS restore_conflict_count
    FROM consumption_allocation a JOIN v_live_transaction r ON r.id=a.receipt_id
    JOIN v_live_transaction e ON e.id=a.expense_id WHERE a.link_state='CONFLICT' GROUP BY a.expense_id
)
SELECT t.id AS expense_id, t.category_id,
    date(t.occurred_at / 1000, 'unixepoch', printf('%+d minutes', t.utc_offset_min)) AS expense_date,
    t.settlement_minor AS gross_minor,
    COALESCE(c.refund_rebate_minor,0) AS refund_rebate_minor,
    COALESCE(c.reimbursement_minor,0) AS reimbursement_minor,
    COALESCE(c.aa_minor,0) AS aa_minor,
    COALESCE(s.open_count,0) AS open_count,
    COALESCE(rc.restore_conflict_count,0) AS restore_conflict_count,
    typeof(t.settlement_minor) AS gross_storage_type,
    typeof(COALESCE(c.refund_rebate_minor,0)) AS refund_storage_type,
    typeof(COALESCE(c.reimbursement_minor,0)) AS reimbursement_storage_type,
    typeof(COALESCE(c.aa_minor,0)) AS aa_storage_type,
    t.exclude_from_stats,
    t.exclude_from_budget
FROM v_live_transaction t LEFT JOIN credit c ON c.expense_id=t.id
LEFT JOIN settlement s ON s.expense_id=t.id
LEFT JOIN restoration_conflict rc ON rc.expense_id=t.id WHERE t.type='EXPENSE'""")
data class ExpenseComponents(
    @ColumnInfo(name = "expense_id") val expenseId: Long,
    @ColumnInfo(name = "category_id") val categoryId: Long?,
    @ColumnInfo(name = "expense_date") val expenseDate: String,
    @ColumnInfo(name = "gross_minor") val grossMinor: Long,
    @ColumnInfo(name = "refund_rebate_minor") val refundRebateMinor: Long,
    @ColumnInfo(name = "reimbursement_minor") val reimbursementMinor: Long,
    @ColumnInfo(name = "aa_minor") val aaMinor: Long,
    @ColumnInfo(name = "open_count") val openCount: Long,
    @ColumnInfo(name = "restore_conflict_count") val restoreConflictCount: Long,
    @ColumnInfo(name = "gross_storage_type") val grossStorageType: String,
    @ColumnInfo(name = "refund_storage_type") val refundStorageType: String,
    @ColumnInfo(name = "reimbursement_storage_type") val reimbursementStorageType: String,
    @ColumnInfo(name = "aa_storage_type") val aaStorageType: String,
    @ColumnInfo(name = "exclude_from_stats") val excludeFromStats: Boolean = false,
    @ColumnInfo(name = "exclude_from_budget") val excludeFromBudget: Boolean = false,
)
