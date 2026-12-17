package dev.count.ledger.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class TradeIdentityState(
    val namespace: String,
    @ColumnInfo(name = "identity_kind") val identityKind: String,
    @ColumnInfo(name = "identity_value") val identityValue: String,
    @ColumnInfo(name = "task_state") val taskState: String,
    @ColumnInfo(name = "transaction_id") val transactionId: Long?,
    @ColumnInfo(name = "transaction_deleted") val transactionDeleted: Boolean?,
    @ColumnInfo(name = "task_parsed_json") val taskParsedJson: String? = null,
    @ColumnInfo(name = "tx_settlement_minor") val transactionSettlementMinor: Long? = null,
    @ColumnInfo(name = "tx_occurred_at") val transactionOccurredAt: Long? = null,
    @ColumnInfo(name = "task_extracted_text") val taskExtractedText: String? = null,
    @ColumnInfo(name = "tx_settlement_type") val transactionSettlementType: String? = null,
    @ColumnInfo(name = "task_source_package") val taskSourcePackage: String? = null,
) {
    fun checked(): TradeIdentityState {
        val t = transactionSettlementType
        if (t != null) {
            check(t == "integer" || (t == "null" && transactionSettlementMinor == null)) { "账单金额存储类型异常" }
        }
        return this
    }
}

data class RecognitionTaskPayloadRow(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "source_package") val sourcePackage: String,
    @ColumnInfo(name = "task_state") val taskState: String,
    @ColumnInfo(name = "parsed_json") val parsedJson: String?,
    @ColumnInfo(name = "transaction_id") val transactionId: Long?,
    @ColumnInfo(name = "transaction_deleted") val transactionDeleted: Boolean?,
    @ColumnInfo(name = "tx_settlement_minor") val transactionSettlementMinor: Long? = null,
    @ColumnInfo(name = "tx_occurred_at") val transactionOccurredAt: Long? = null,
    @ColumnInfo(name = "task_extracted_text") val taskExtractedText: String? = null,
    @ColumnInfo(name = "tx_settlement_type") val transactionSettlementType: String? = null,
) {
    fun checked(): RecognitionTaskPayloadRow {
        val t = transactionSettlementType
        if (t != null) {
            check(t == "integer" || (t == "null" && transactionSettlementMinor == null)) { "账单金额存储类型异常" }
        }
        return this
    }
}

@Dao
interface RecognitionDao {
    @Query("SELECT * FROM recognition_task WHERE state = 'NEEDS_REVIEW' ORDER BY capture_at DESC, created_at DESC")
    fun observePendingTasks(): Flow<List<RecognitionTask>>

    @Query("SELECT * FROM recognition_task WHERE id = :id")
    fun observeTask(id: String): Flow<RecognitionTask?>

    @Query("SELECT * FROM recognition_task WHERE id = :id")
    suspend fun taskById(id: String): RecognitionTask?

    @Query("SELECT * FROM recognition_task ORDER BY capture_at DESC, created_at DESC")
    suspend fun allTasks(): List<RecognitionTask>

    @Query("SELECT * FROM recognition_task WHERE state IN ('NEEDS_REVIEW', 'SAVED') ORDER BY capture_at DESC, created_at DESC")
    suspend fun activeTasks(): List<RecognitionTask>

    @Query("SELECT * FROM recognition_task WHERE saved_transaction_id = :transactionId")
    suspend fun tasksForTransaction(transactionId: Long): List<RecognitionTask>

    @Query("""SELECT * FROM recognition_task
        WHERE source_package = :sourcePackage AND capture_at BETWEEN :fromCaptureAt AND :toCaptureAt
        ORDER BY capture_at DESC, created_at DESC""")
    suspend fun recentTasksInWindow(
        sourcePackage: String,
        fromCaptureAt: Long,
        toCaptureAt: Long,
    ): List<RecognitionTask>

    @Query("""SELECT * FROM recognition_task
        WHERE capture_at BETWEEN :fromCaptureAt AND :toCaptureAt
        ORDER BY capture_at DESC, created_at DESC""")
    suspend fun recentTasksAcrossPackages(
        fromCaptureAt: Long,
        toCaptureAt: Long,
    ): List<RecognitionTask>

    @Query("""SELECT * FROM recognition_task
        WHERE state = 'NEEDS_REVIEW' AND page_type = 'HISTORY_DETAIL' AND source_package IN (:packages)
          AND capture_at BETWEEN :fromCaptureAt AND :toCaptureAt""")
    suspend fun pendingHistory(packages: List<String>, fromCaptureAt: Long, toCaptureAt: Long): List<RecognitionTask>

    // Cap at two: ambiguity vetoes the fallback even if only one payload still parses.
    @Query("""SELECT rt.* FROM business_transaction bt
        JOIN recognition_task rt ON rt.saved_transaction_id = bt.id
        WHERE bt.occurred_at = :at AND bt.settlement_minor = :amount AND bt.merchant = :merchant
          AND bt.is_deleted = 0 AND bt.type = 'EXPENSE' AND bt.source = 'AUTOMATION'
          AND rt.state = 'SAVED' AND rt.page_type = 'HISTORY_DETAIL' AND rt.source_package IN (:packages)
        LIMIT 2""")
    suspend fun savedHistoryAt(packages: List<String>, at: Long, amount: Long, merchant: String): List<RecognitionTask>

    @Query("""SELECT rt.* FROM recognition_task rt
        LEFT JOIN business_transaction bt ON bt.id = rt.saved_transaction_id
        WHERE rt.source_package IN (:sourcePackages)
          AND rt.page_type = 'PAYMENT_SUCCESS'
          AND rt.capture_at BETWEEN :fromCaptureAt AND :toCaptureAt
          AND (rt.state = 'NEEDS_REVIEW' OR (rt.state = 'SAVED' AND bt.id IS NOT NULL AND bt.is_deleted = 0))
        ORDER BY rt.capture_at DESC, rt.created_at DESC""")
    suspend fun paymentSuccessTasksInCaptureWindow(
        sourcePackages: List<String>,
        fromCaptureAt: Long,
        toCaptureAt: Long,
    ): List<RecognitionTask>

    @Query("""SELECT * FROM recognition_identity
        WHERE namespace = :namespace AND identity_kind = :kind AND identity_value = :value""")
    suspend fun findIdentity(namespace: String, kind: String, value: String): RecognitionIdentity?

    @Query("SELECT * FROM recognition_identity WHERE task_id = :taskId")
    suspend fun identitiesForTask(taskId: String): List<RecognitionIdentity>

    @Query("DELETE FROM recognition_identity WHERE task_id = :taskId")
    suspend fun deleteIdentitiesForTask(taskId: String)

    @Query("""DELETE FROM recognition_identity
        WHERE task_id = :taskId AND namespace = :namespace AND identity_kind = :kind AND identity_value = :value""")
    suspend fun deleteIdentityForTask(taskId: String, namespace: String, kind: String, value: String)

    @Insert
    suspend fun insertTask(task: RecognitionTask)

    @Insert
    suspend fun insertIdentity(identity: RecognitionIdentity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCandidateIndex(entry: RecognitionCandidateIndex)

    @Query("DELETE FROM recognition_candidate_index WHERE task_id = :taskId")
    suspend fun deleteCandidateIndexForTask(taskId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAliasIndex(entry: RecognitionAliasIndex)

    @Query("DELETE FROM recognition_alias_index WHERE task_id = :taskId")
    suspend fun deleteAliasesForTask(taskId: String)

    @Query("SELECT * FROM recognition_alias_index WHERE task_id = :taskId")
    suspend fun aliasesForTask(taskId: String): List<RecognitionAliasIndex>

    @Query("DELETE FROM recognition_task WHERE id = :taskId")
    suspend fun deleteTaskById(taskId: String)

    @Query("""SELECT DISTINCT rt.* FROM recognition_alias_index rai
        JOIN recognition_task rt ON rt.id = rai.task_id
        LEFT JOIN business_transaction bt ON bt.id = rt.saved_transaction_id
        WHERE rai.namespace = :namespace
          AND rai.alias_kind IN (:kinds)
          AND rai.alias_value IN (:values)
          AND (rt.state = 'NEEDS_REVIEW' OR (rt.state = 'SAVED' AND bt.id IS NOT NULL AND bt.is_deleted = 0))
        ORDER BY rt.capture_at DESC, rt.created_at DESC""")
    suspend fun findLiveTasksByAliases(
        namespace: String,
        kinds: List<String>,
        values: List<String>,
    ): List<RecognitionTask>

    @Query("""SELECT rt.* FROM recognition_candidate_index rci
        JOIN recognition_task rt ON rt.id = rci.task_id
        LEFT JOIN business_transaction bt ON bt.id = rt.saved_transaction_id
        WHERE rci.namespace = :namespace
          AND rci.synthetic_key = :syntheticKey
          AND (rt.state = 'NEEDS_REVIEW' OR (rt.state = 'SAVED' AND bt.id IS NOT NULL AND bt.is_deleted = 0))
        ORDER BY rt.capture_at DESC, rt.created_at DESC""")
    suspend fun findLiveTasksBySyntheticKey(
        namespace: String,
        syntheticKey: String,
    ): List<RecognitionTask>

    @Query("""SELECT rt.* FROM recognition_candidate_index rci
        JOIN recognition_task rt ON rt.id = rci.task_id
        LEFT JOIN business_transaction bt ON bt.id = rt.saved_transaction_id
        WHERE rci.namespace = :namespace
          AND rci.tx_type = :txType
          AND rci.observed_amount_minor = :amountMinor
          AND rci.observed_time_ms BETWEEN :fromTimeMs AND :toTimeMs
          AND (rt.state = 'NEEDS_REVIEW' OR (rt.state = 'SAVED' AND bt.id IS NOT NULL AND bt.is_deleted = 0))
        ORDER BY rt.capture_at DESC, rt.created_at DESC""")
    suspend fun findLiveTasksByTimeAndAmount(
        namespace: String,
        txType: String,
        amountMinor: Long,
        fromTimeMs: Long,
        toTimeMs: Long,
    ): List<RecognitionTask>

    @Query("""SELECT rt.* FROM recognition_candidate_index rci
        JOIN recognition_task rt ON rt.id = rci.task_id
        LEFT JOIN business_transaction bt ON bt.id = rt.saved_transaction_id
        WHERE rci.namespace = :namespace
          AND rci.tx_type = :txType
          AND (rci.observed_amount_minor = :amountMinor OR rci.observed_original_minor = :amountMinor)
          AND (rt.state = 'NEEDS_REVIEW' OR (rt.state = 'SAVED' AND bt.id IS NOT NULL AND bt.is_deleted = 0))
        ORDER BY rt.capture_at DESC, rt.created_at DESC""")
    suspend fun findLiveTasksByAmountOrOriginal(
        namespace: String,
        txType: String,
        amountMinor: Long,
    ): List<RecognitionTask>

    @Query("""SELECT rt.* FROM recognition_candidate_index rci
        JOIN recognition_task rt ON rt.id = rci.task_id
        LEFT JOIN business_transaction bt ON bt.id = rt.saved_transaction_id
        WHERE rci.namespace = :namespace
          AND rci.tx_type = :txType
          AND rci.observed_original_minor = :originalAmountMinor
          AND rt.state = 'NEEDS_REVIEW'
        ORDER BY rt.capture_at DESC, rt.created_at DESC""")
    suspend fun findPendingTasksByOriginalAmount(
        namespace: String,
        txType: String,
        originalAmountMinor: Long,
    ): List<RecognitionTask>

    @Query("""SELECT rt.* FROM recognition_candidate_index rci
        JOIN recognition_task rt ON rt.id = rci.task_id
        LEFT JOIN business_transaction bt ON bt.id = rt.saved_transaction_id
        WHERE rci.tx_type = :txType
          AND rci.observed_amount_minor = :amountMinor
          AND (rt.state = 'NEEDS_REVIEW' OR (rt.state = 'SAVED' AND bt.id IS NOT NULL AND bt.is_deleted = 0))
        ORDER BY rt.capture_at DESC, rt.created_at DESC""")
    suspend fun findLiveTasksAcrossPlatformsByAmount(
        txType: String,
        amountMinor: Long,
    ): List<RecognitionTask>

    @Query("""SELECT rt.* FROM recognition_candidate_index rci
        JOIN recognition_task rt ON rt.id = rci.task_id
        LEFT JOIN business_transaction bt ON bt.id = rt.saved_transaction_id
        WHERE rci.namespace = :namespace
          AND rci.tx_type = :txType
          AND (rt.state = 'NEEDS_REVIEW' OR (rt.state = 'SAVED' AND bt.id IS NOT NULL AND bt.is_deleted = 0))
        ORDER BY rci.capture_at DESC
        LIMIT :limit""")
    suspend fun findRecentLiveCandidatesForNamespace(
        namespace: String,
        txType: String,
        limit: Int = 32,
    ): List<RecognitionTask>

    @Query("""UPDATE recognition_task
        SET parsed_json = :parsedJson, extracted_text = :extractedText,
            updated_at = :updatedAt, version = :nextVersion
        WHERE id = :id AND version = :expectedVersion AND state = 'NEEDS_REVIEW'""")
    suspend fun updateTaskDraft(
        id: String,
        expectedVersion: Long,
        nextVersion: Long,
        parsedJson: String,
        extractedText: String?,
        updatedAt: Long,
    ): Int

    @Query("""UPDATE recognition_task
        SET parsed_json = :parsedJson, updated_at = :updatedAt, version = :nextVersion
        WHERE id = :id AND version = :expectedVersion AND state IN ('NEEDS_REVIEW', 'SAVED')""")
    suspend fun updateTaskParsedJson(
        id: String,
        expectedVersion: Long,
        nextVersion: Long,
        parsedJson: String,
        updatedAt: Long,
    ): Int

    @Query("""UPDATE recognition_task
        SET base_transaction_version = :nextBaseTransactionVersion,
            parsed_json = :parsedJson,
            updated_at = :updatedAt,
            version = :nextVersion
        WHERE id = :id
          AND version = :expectedVersion
          AND state = 'SAVED'
          AND saved_transaction_id = :expectedTransactionId""")
    suspend fun updateSavedTaskEnrichment(
        id: String,
        expectedVersion: Long,
        nextVersion: Long,
        expectedTransactionId: Long,
        nextBaseTransactionVersion: Long,
        parsedJson: String,
        updatedAt: Long,
    ): Int

    @Query("""UPDATE recognition_task
        SET state = 'SAVED', saved_transaction_id = :transactionId,
            base_transaction_version = :baseTransactionVersion,
            parsed_json = :parsedJson, run_token = NULL,
            updated_at = :updatedAt, version = :nextVersion
        WHERE id = :id AND version = :expectedVersion AND state = 'NEEDS_REVIEW'""")
    suspend fun markTaskSaved(
        id: String,
        expectedVersion: Long,
        nextVersion: Long,
        transactionId: Long,
        baseTransactionVersion: Long,
        parsedJson: String,
        updatedAt: Long,
    ): Int

    @Query("""UPDATE recognition_task
        SET state = 'DISMISSED', run_token = NULL, updated_at = :updatedAt, version = :nextVersion
        WHERE id = :id AND version = :expectedVersion AND state = 'NEEDS_REVIEW'""")
    suspend fun markTaskDismissed(
        id: String,
        expectedVersion: Long,
        nextVersion: Long,
        updatedAt: Long,
    ): Int

    @Query("""UPDATE recognition_task
        SET state = :toState, run_token = NULL, updated_at = :now, version = :nextVersion
        WHERE id = :id AND version = :expectedVersion AND state = :fromState""")
    suspend fun updateTaskLifecycleState(
        id: String,
        expectedVersion: Long,
        nextVersion: Long,
        fromState: String,
        toState: String,
        now: Long,
    ): Int

    @Query("""UPDATE recognition_task
        SET state = :toState, parsed_json = :parsedJson, run_token = NULL,
            updated_at = :now, version = :nextVersion
        WHERE id = :id AND version = :expectedVersion AND state = :fromState""")
    suspend fun updateTaskLifecycleStateWithPayload(
        id: String,
        expectedVersion: Long,
        nextVersion: Long,
        fromState: String,
        toState: String,
        parsedJson: String,
        now: Long,
    ): Int

    @Query("UPDATE recognition_identity SET transaction_id = :transactionId WHERE task_id = :taskId")
    suspend fun bindIdentityTransaction(taskId: String, transactionId: Long)

    @Query("""SELECT ri.namespace, ri.identity_kind, ri.identity_value,
        rt.state AS task_state,
        COALESCE(ri.transaction_id, rt.saved_transaction_id) AS transaction_id,
        bt.is_deleted AS transaction_deleted,
        rt.parsed_json AS task_parsed_json,
        bt.settlement_minor AS tx_settlement_minor,
        typeof(bt.settlement_minor) AS tx_settlement_type,
        bt.occurred_at AS tx_occurred_at,
        rt.extracted_text AS task_extracted_text,
        rt.source_package AS task_source_package
        FROM recognition_identity ri
        JOIN recognition_task rt ON rt.id = ri.task_id
        LEFT JOIN business_transaction bt ON bt.id = COALESCE(ri.transaction_id, rt.saved_transaction_id)
        WHERE ri.identity_kind IN ('TRADE_ID', 'MERCHANT_ORDER_NO', 'REFUND_TRADE_ID', 'REFUND_FALLBACK_ALIAS')
        UNION ALL
        SELECT rai.namespace, rai.alias_kind AS identity_kind, rai.alias_value AS identity_value,
        rt.state AS task_state,
        rt.saved_transaction_id AS transaction_id,
        bt.is_deleted AS transaction_deleted,
        rt.parsed_json AS task_parsed_json,
        bt.settlement_minor AS tx_settlement_minor,
        typeof(bt.settlement_minor) AS tx_settlement_type,
        bt.occurred_at AS tx_occurred_at,
        rt.extracted_text AS task_extracted_text,
        rt.source_package AS task_source_package
        FROM recognition_alias_index rai
        JOIN recognition_task rt ON rt.id = rai.task_id
        LEFT JOIN business_transaction bt ON bt.id = rt.saved_transaction_id
        WHERE rai.alias_kind IN ('MERCHANT_ORDER_NO', 'REFUND_FALLBACK_ALIAS')""")
    suspend fun allTradeIdentities(): List<TradeIdentityState>

    @Query("""SELECT rt.id AS task_id, rt.source_package, rt.state AS task_state, rt.parsed_json,
        rt.saved_transaction_id AS transaction_id,
        bt.is_deleted AS transaction_deleted,
        bt.settlement_minor AS tx_settlement_minor,
        typeof(bt.settlement_minor) AS tx_settlement_type,
        bt.occurred_at AS tx_occurred_at,
        rt.extracted_text AS task_extracted_text
        FROM recognition_task rt
        LEFT JOIN business_transaction bt ON bt.id = rt.saved_transaction_id
        WHERE rt.state IN ('NEEDS_REVIEW', 'SAVED') OR (rt.state = 'DELETED' AND bt.is_deleted = 1)""")
    suspend fun allRecognitionTaskPayloads(): List<RecognitionTaskPayloadRow>
}
