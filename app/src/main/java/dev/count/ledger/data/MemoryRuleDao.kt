package dev.count.ledger.data

import androidx.room.Dao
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
