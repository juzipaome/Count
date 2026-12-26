package dev.count.ledger.data

import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryRuleDao {
    @Query("SELECT * FROM classification_rule ORDER BY updated_at DESC, id DESC")
    fun observeClassificationRules(): Flow<List<ClassificationRule>>

    @Query("SELECT * FROM classification_rule ORDER BY updated_at DESC, id DESC")
    suspend fun allClassificationRules(): List<ClassificationRule>

    @Query("SELECT * FROM classification_rule WHERE direction = :direction AND origin = 'MANUAL'")
    suspend fun manualClassificationRules(direction: String): List<ClassificationRule>

    @Query("SELECT COALESCE(MAX(id), 0) FROM business_transaction")
    suspend fun lastTransactionId(): Long

    @Query(
        """SELECT t.id, t.occurred_at, t.utc_offset_min, t.category_id, t.merchant, t.note, t.source, e.account_id,
                  r.source_package, r.parsed_json
           FROM (
               SELECT id, category_id, merchant, note, source, occurred_at, utc_offset_min
               FROM business_transaction
               WHERE is_deleted = 0 AND type = :direction AND id > :forgottenThrough
               ORDER BY occurred_at DESC, id DESC
               LIMIT 120
           ) AS t
           LEFT JOIN account_entry e ON e.transaction_id = t.id AND e.role = 'SINGLE'
           LEFT JOIN recognition_task r ON r.id = (
               SELECT task.id FROM recognition_task task
               WHERE task.saved_transaction_id = t.id AND task.state = 'SAVED'
               ORDER BY task.base_transaction_version IS NULL, task.created_at, task.id LIMIT 1
           )
           ORDER BY t.occurred_at DESC, t.id DESC""",
    )
    suspend fun recentHistory(direction: String, forgottenThrough: Long): List<MemoryHistoryRow>

    @Query("""SELECT id, merchant FROM business_transaction
        WHERE is_deleted=0 AND type=:direction AND id>:cutoff AND merchant IS NOT NULL
        ORDER BY occurred_at DESC, id DESC""")
    suspend fun merchantIndex(direction: String, cutoff: Long): List<MerchantIndexRow>

    @Query("""SELECT DISTINCT merchant FROM business_transaction
        WHERE is_deleted=0 AND type=:direction AND id>:cutoff AND merchant IS NOT NULL""")
    suspend fun distinctMerchants(direction: String, cutoff: Long): List<String>

    @Query("""SELECT id, merchant FROM business_transaction
        WHERE is_deleted=0 AND type=:direction AND id>:cutoff AND merchant IN (:names)
        ORDER BY occurred_at DESC, id DESC LIMIT 12""")
    suspend fun focusedHistory(direction: String, cutoff: Long, names: List<String>): List<MerchantIndexRow>

    @Query("""SELECT t.id, t.occurred_at, t.utc_offset_min, t.category_id, t.merchant, t.note, t.source,
        e.account_id, r.source_package, r.parsed_json
        FROM business_transaction t
        LEFT JOIN account_entry e ON e.transaction_id=t.id AND e.role='SINGLE'
        LEFT JOIN recognition_task r ON r.id=(
            SELECT task.id FROM recognition_task task WHERE task.saved_transaction_id=t.id AND task.state='SAVED'
            ORDER BY task.base_transaction_version IS NULL, task.created_at, task.id LIMIT 1)
        WHERE t.is_deleted=0 AND t.type=:direction AND t.id IN (:ids)""")
    suspend fun historyForMerchants(direction: String, ids: List<Long>): List<MemoryHistoryRow>

    @Query(
        """SELECT transaction_id, product_name FROM transaction_item
           WHERE transaction_id IN (:ids) AND line_no <= 12""",
    )
    suspend fun recentHistoryProducts(ids: List<Long>): List<MemoryHistoryProduct>

    @Query("SELECT * FROM classification_rule WHERE id = :id LIMIT 1")
    suspend fun classificationRule(id: Long): ClassificationRule?

    @Query(
        """SELECT * FROM classification_rule
        WHERE direction = :direction
          AND ((:sourcePlatform IS NULL AND source_platform IS NULL) OR source_platform = :sourcePlatform)
          AND match_type = :matchType
          AND normalized_pattern = :normalizedPattern
        ORDER BY CASE WHEN origin = 'MANUAL' THEN 0 ELSE 1 END, updated_at DESC, id DESC
        LIMIT 1""",
    )
    suspend fun findClassificationRuleByKey(
        direction: String,
        sourcePlatform: String?,
        matchType: String,
        normalizedPattern: String,
    ): ClassificationRule?

    @Insert
    suspend fun insertClassificationRule(rule: ClassificationRule): Long

    @Update
    suspend fun updateClassificationRule(rule: ClassificationRule): Int

    @Query("DELETE FROM classification_rule WHERE id = :id")
    suspend fun deleteClassificationRule(id: Long): Int

    @Query("DELETE FROM classification_rule WHERE origin = :origin")
    suspend fun deleteClassificationRulesByOrigin(origin: String): Int

    @Query("DELETE FROM classification_rule")
    suspend fun deleteAllClassificationRules(): Int

    @Query("DELETE FROM classification_rule WHERE category_id = :categoryId")
    suspend fun deleteClassificationRulesForCategory(categoryId: Long): Int

    @Query("SELECT * FROM category_account_preference ORDER BY updated_at DESC, category_id ASC")
    fun observeCategoryAccountPreferences(): Flow<List<CategoryAccountPreference>>

    @Query("SELECT * FROM category_account_preference ORDER BY updated_at DESC, category_id ASC")
    suspend fun allCategoryAccountPreferences(): List<CategoryAccountPreference>

    @Query("SELECT * FROM category_account_preference WHERE category_id = :categoryId LIMIT 1")
    suspend fun findCategoryAccountPreference(categoryId: Long): CategoryAccountPreference?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCategoryAccountPreference(preference: CategoryAccountPreference)

    @Query("DELETE FROM category_account_preference WHERE category_id = :categoryId")
    suspend fun deleteCategoryAccountPreference(categoryId: Long): Int

    @Query("DELETE FROM category_account_preference WHERE origin = :origin")
    suspend fun deleteCategoryAccountPreferencesByOrigin(origin: String): Int

    @Query("DELETE FROM category_account_preference")
    suspend fun deleteAllCategoryAccountPreferences(): Int
}

data class MerchantIndexRow(val id: Long, val merchant: String)

data class MemoryHistoryRow(
    val id: Long,
    @ColumnInfo(name = "occurred_at") val occurredAt: Long,
    @ColumnInfo(name = "utc_offset_min") val utcOffsetMin: Int,
    @ColumnInfo(name = "category_id") val categoryId: Long?,
    val merchant: String?,
    val note: String?,
    val source: String,
    @ColumnInfo(name = "account_id") val accountId: Long?,
    @ColumnInfo(name = "source_package") val sourcePackage: String?,
    @ColumnInfo(name = "parsed_json") val parsedJson: String?,
)

data class MemoryHistoryProduct(
    @ColumnInfo(name = "transaction_id") val transactionId: Long,
    @ColumnInfo(name = "product_name") val productName: String,
)
