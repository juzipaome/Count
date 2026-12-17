package dev.count.ledger.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "recognition_task",
    foreignKeys = [
        ForeignKey(
            entity = BusinessTransaction::class,
            parentColumns = ["id"],
            childColumns = ["saved_transaction_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["state", "next_retry_at"], name = "ix_task_queue"),
        Index(value = ["saved_transaction_id"], name = "ix_task_saved"),
    ],
)
data class RecognitionTask(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "source_package") val sourcePackage: String,
    @ColumnInfo(name = "page_type") val pageType: String,
    val state: String,
    @ColumnInfo(name = "capture_at") val captureAt: Long,
    @ColumnInfo(name = "extracted_text") val extractedText: String? = null,
    @ColumnInfo(name = "parsed_json") val parsedJson: String? = null,
    @ColumnInfo(name = "saved_transaction_id") val savedTransactionId: Long? = null,
    @ColumnInfo(name = "base_transaction_version") val baseTransactionVersion: Long? = null,
    @ColumnInfo(name = "attempt_count", defaultValue = "0") val attemptCount: Int = 0,
    @ColumnInfo(name = "next_retry_at") val nextRetryAt: Long? = null,
    @ColumnInfo(name = "run_token") val runToken: String? = null,
    @ColumnInfo(name = "last_error_code") val lastErrorCode: String? = null,
    @ColumnInfo(defaultValue = "1") val version: Long = 1,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Entity(
    tableName = "recognition_identity",
    primaryKeys = ["namespace", "identity_kind", "identity_value"],
    foreignKeys = [
        ForeignKey(
            entity = RecognitionTask::class,
            parentColumns = ["id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = BusinessTransaction::class,
            parentColumns = ["id"],
            childColumns = ["transaction_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["task_id"], name = "ix_identity_task"),
        Index(value = ["transaction_id"], name = "ix_identity_transaction"),
    ],
)
data class RecognitionIdentity(
    val namespace: String,
    @ColumnInfo(name = "identity_kind") val identityKind: String,
    @ColumnInfo(name = "identity_value") val identityValue: String,
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "transaction_id") val transactionId: Long? = null,
)

@Entity(
    tableName = "recognition_candidate_index",
    foreignKeys = [
        ForeignKey(
            entity = RecognitionTask::class,
            parentColumns = ["id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(
            value = ["namespace", "tx_type", "observed_amount_minor", "observed_time_ms"],
            name = "ix_rec_cand_time_amount",
        ),
        Index(
            value = ["namespace", "tx_type", "observed_original_minor", "capture_at"],
            name = "ix_rec_cand_orig_amount",
        ),
        Index(
            value = ["namespace", "tx_type", "normalized_merchant", "observed_amount_minor"],
            name = "ix_rec_cand_merchant_amount",
        ),
        Index(
            value = ["tx_type", "observed_amount_minor", "capture_at"],
            name = "ix_rec_cand_capture",
        ),
        Index(
            value = ["namespace", "tx_type", "capture_at"],
            name = "ix_rec_cand_ns_capture",
        ),
        Index(
            value = ["namespace", "synthetic_key"],
            name = "ix_rec_cand_synthetic",
        ),
    ],
)
data class RecognitionCandidateIndex(
    @PrimaryKey
    @ColumnInfo(name = "task_id") val taskId: String,
    val namespace: String,
    @ColumnInfo(name = "tx_type") val txType: String,
    @ColumnInfo(name = "observed_amount_minor") val observedAmountMinor: Long? = null,
    @ColumnInfo(name = "observed_original_minor") val observedOriginalMinor: Long? = null,
    @ColumnInfo(name = "observed_time_ms") val observedTimeMs: Long? = null,
    @ColumnInfo(name = "time_has_seconds", defaultValue = "0") val timeHasSeconds: Boolean = false,
    @ColumnInfo(name = "capture_at") val captureAt: Long,
    @ColumnInfo(name = "normalized_merchant") val normalizedMerchant: String? = null,
    @ColumnInfo(name = "synthetic_key") val syntheticKey: String? = null,
)

@Entity(
    tableName = "recognition_alias_index",
    primaryKeys = ["namespace", "alias_kind", "alias_value", "task_id"],
    foreignKeys = [
        ForeignKey(
            entity = RecognitionTask::class,
            parentColumns = ["id"],
            childColumns = ["task_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["namespace", "alias_kind", "alias_value"], name = "ix_rec_alias_lookup"),
        Index(value = ["task_id"], name = "ix_rec_alias_task"),
    ],
)
data class RecognitionAliasIndex(
    val namespace: String,
    @ColumnInfo(name = "alias_kind") val aliasKind: String,
    @ColumnInfo(name = "alias_value") val aliasValue: String,
    @ColumnInfo(name = "task_id") val taskId: String,
)
