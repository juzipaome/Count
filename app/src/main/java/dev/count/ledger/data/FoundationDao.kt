package dev.count.ledger.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Embedded
import androidx.room.ColumnInfo
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class AccountRow(
    @Embedded val account: Account,
    @ColumnInfo(name = "opening_type") val openingType: String,
    @ColumnInfo(name = "has_entries") val hasEntries: Boolean,
) {
    fun checked(): Account {
        check(openingType == "integer") { "账户金额存储类型异常，无法读取" }
        return account
    }
}

@Dao
interface FoundationDao {
    @Query("SELECT account.*, typeof(opening_minor) AS opening_type, EXISTS(SELECT 1 FROM account_entry WHERE account_id=account.id) AS has_entries FROM account ORDER BY archived, sort_order, id")
    fun accountRows(): Flow<List<AccountRow>>
    fun accounts(): Flow<List<Account>> = accountRows().map { rows -> rows.map { it.checked() } }
    @Query("SELECT account.*, typeof(opening_minor) AS opening_type, EXISTS(SELECT 1 FROM account_entry WHERE account_id=account.id) AS has_entries FROM account WHERE archived = 0 ORDER BY sort_order, id")
    suspend fun activeAccountRows(): List<AccountRow>
    suspend fun activeAccounts(): List<Account> = activeAccountRows().map { it.checked() }
    @Query("SELECT * FROM category ORDER BY direction, sort_order, id") fun categories(): Flow<List<Category>>
    @Query("SELECT * FROM category ORDER BY direction, sort_order, id") suspend fun allCategoriesList(): List<Category>
    @Query("SELECT * FROM tag ORDER BY name COLLATE NOCASE, id") fun tags(): Flow<List<Tag>>
    @Query("SELECT * FROM tag ORDER BY name COLLATE NOCASE, id") suspend fun allTagsList(): List<Tag>
    @Query("SELECT * FROM tag WHERE name = :name LIMIT 1") suspend fun findTagByName(name: String): Tag?
    @Insert suspend fun insertTag(value: Tag): Long
    @Query("""SELECT t.category_id FROM v_live_transaction t JOIN category c ON c.id = t.category_id
        WHERE t.type = :direction AND c.direction = :direction
        GROUP BY t.category_id ORDER BY COUNT(*) DESC, c.sort_order, c.id""")
    fun frequentCategoryIds(direction: String): Flow<List<Long>>
    @Query("SELECT settings_json FROM app_settings WHERE id=1") fun settings(): Flow<String?>
    @Query("SELECT settings_json FROM app_settings WHERE id=1") suspend fun currentSettings(): String?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveSettings(value: AppSettings)
    @Query("SELECT account.*, typeof(opening_minor) AS opening_type, EXISTS(SELECT 1 FROM account_entry WHERE account_id=account.id) AS has_entries FROM account WHERE id = :id")
    suspend fun accountRow(id: Long): AccountRow?
    suspend fun account(id: Long): Account? = accountRow(id)?.checked()
    @Query("SELECT * FROM category WHERE id = :id") suspend fun category(id: Long): Category?
    @Query("SELECT EXISTS(SELECT 1 FROM category WHERE parent_id = :id)")
    suspend fun hasChildCategories(id: Long): Boolean
    @Query("SELECT EXISTS(SELECT 1 FROM budget_plan WHERE category_id = :id)")
    suspend fun hasBudgetPlansForCategory(id: Long): Boolean
    @Query("""SELECT EXISTS(SELECT 1 FROM business_transaction WHERE category_id = :id)
        OR EXISTS(SELECT 1 FROM transaction_item WHERE category_id = :id OR suggested_category_id = :id)
        OR EXISTS(SELECT 1 FROM receipt_income WHERE category_id = :id)""")
    suspend fun hasTransactionReferencesForCategory(id: Long): Boolean
    @Insert suspend fun insertAccount(value: Account): Long
    @Query("""SELECT EXISTS(SELECT 1 FROM transaction_item WHERE category_id = :id OR suggested_category_id = :id)
        OR EXISTS(SELECT 1 FROM receipt_income WHERE category_id = :id)""")
    suspend fun hasItemOrReceiptCategory(id: Long): Boolean

    @Insert suspend fun insertCategory(value: Category): Long
    @Query("""UPDATE account SET name=:name, account_type=:type,
        opening_minor=:opening, opening_at=:at, icon_key=:icon, sort_order=:sort, version=:next
        WHERE id=:id AND version=:expected""")
    suspend fun updateAccount(id: Long, expected: Long, next: Long, name: String, type: String,
                              opening: Long, at: Long, icon: String?, sort: Int): Int
    @Query("UPDATE account SET archived=:archived, version=:next WHERE id=:id AND version=:expected")
    suspend fun archiveAccount(id: Long, expected: Long, next: Long, archived: Boolean): Int
    @Query("""UPDATE category SET name=:name, direction=:direction, parent_id=:parent,
        icon_key=:icon, sort_order=:sort WHERE id=:id""")
    suspend fun updateCategory(id: Long, name: String, direction: String, parent: Long?, icon: String?, sort: Int): Int
    @Query("UPDATE category SET archived=:archived WHERE id=:id")
    suspend fun archiveCategory(id: Long, archived: Boolean): Int
}
