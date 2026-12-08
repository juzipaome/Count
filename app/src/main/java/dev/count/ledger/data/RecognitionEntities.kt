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
