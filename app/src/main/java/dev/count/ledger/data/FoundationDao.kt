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
    @Query("SELECT EXISTS(SELECT 1 FROM category WHERE parent_id = :id AND archived = 0)")
    suspend fun hasActiveChildCategories(id: Long): Boolean
    @Query("SELECT EXISTS(SELECT 1 FROM budget_plan WHERE category_id = :id)")
    suspend fun hasBudgetPlansForCategory(id: Long): Boolean
    @Query("""SELECT EXISTS(SELECT 1 FROM business_transaction WHERE category_id = :id)
        OR EXISTS(SELECT 1 FROM transaction_item WHERE category_id = :id OR suggested_category_id = :id)
        OR EXISTS(SELECT 1 FROM receipt_income WHERE category_id = :id)""")
    suspend fun hasTransactionReferencesForCategory(id: Long): Boolean
    @Query("""SELECT * FROM recurring_rule r WHERE revision =
        (SELECT MAX(revision) FROM recurring_rule WHERE id = r.id)
        ORDER BY status, start_day, id""")
    fun recurringRules(): Flow<List<RecurringRule>>

    @Query("SELECT * FROM recurring_rule")
    suspend fun allRuleVersions(): List<RecurringRule>

    @Query("SELECT * FROM recurring_rule WHERE id = :id ORDER BY revision DESC LIMIT 1")
    suspend fun latestRule(id: String): RecurringRule?

    @Query("""SELECT id FROM recurring_rule r WHERE status='ACTIVE' AND (next_day IS NULL OR next_day<=:day)
        AND revision=(SELECT MAX(revision) FROM recurring_rule WHERE id=r.id) ORDER BY id""")
    suspend fun dueRuleIds(day: Long): List<String>

    @Query("""SELECT o.*, coalesce(t.type,r.direction) AS direction,
        coalesce(src.account_id,r.account_id) AS account_id,
        CASE WHEN t.id IS NULL THEN r.to_account_id ELSE dest.account_id END AS to_account_id,
        CASE WHEN t.id IS NULL THEN r.category_id ELSE t.category_id END AS category_id,
        o.transaction_id IS NOT NULL AND t.id IS NULL AS bill_deleted,
        coalesce(t.settlement_minor,r.amount_minor) AS amount_minor,
        CASE WHEN t.id IS NULL THEN r.note ELSE coalesce(t.note,'') END AS note
        FROM recurring_occurrence o JOIN recurring_rule r ON r.id=o.rule_id AND r.revision=o.revision
        LEFT JOIN v_live_transaction t ON t.id=o.transaction_id
        LEFT JOIN account_entry src ON src.transaction_id=t.id AND src.role IN ('TRANSFER_OUT','SINGLE')
        LEFT JOIN account_entry dest ON dest.transaction_id=t.id AND dest.role='TRANSFER_IN'
        ORDER BY o.planned_day DESC, o.rule_id""")
    fun recurringRows(): Flow<List<RecurringRow>>

    @Query("UPDATE recurring_rule SET next_day=:day WHERE id=:id AND revision=:revision")
    suspend fun advanceRule(id: String, revision: Long, day: Long): Int

    @Query("SELECT EXISTS(SELECT 1 FROM recurring_occurrence WHERE rule_id=:id AND (planned_day=:day OR period=:period))")
    suspend fun hasOccurrence(id: String, day: Long, period: String): Boolean

    @Query("SELECT * FROM recurring_rule WHERE id=:id AND revision=:revision")
    suspend fun ruleVersion(id: String, revision: Long): RecurringRule?

    @Query("SELECT * FROM recurring_occurrence WHERE rule_id=:id AND planned_day=:day")
    suspend fun occurrence(id: String, day: Long): RecurringOccurrence?

    @Query("""UPDATE recurring_occurrence SET state=:state, transaction_id=:txId, reason=NULL
        WHERE rule_id=:id AND planned_day=:day AND state IN ('DRAFT','MISSED','REVIEW')""")
    suspend fun finishOccurrence(id: String, day: Long, state: String, txId: Long?): Int

    @Query("""SELECT o.* FROM recurring_occurrence o JOIN recurring_rule r
        ON r.id=o.rule_id AND r.revision=o.revision
        LEFT JOIN v_live_transaction t ON t.id=o.transaction_id
        WHERE (o.rule_id!=:exclude OR :exclude IS NULL) AND (
            (o.state IN ('DRAFT','MISSED','REVIEW') AND o.planned_day=:day
                AND r.direction=:direction AND r.amount_minor=:amount)
            OR (o.state='POSTED' AND t.type=:direction AND t.settlement_minor=:amount
                AND ((t.occurred_at>=:start AND t.occurred_at<:end)
                    OR (t.occurred_at>=:day*86400000-t.utc_offset_min*60000
                        AND t.occurred_at<(:day+1)*86400000-t.utc_offset_min*60000))))
        ORDER BY o.rule_id, o.planned_day""")
    suspend fun matchingOccurrences(exclude: String?, direction: String, amount: Long,
                                    day: Long, start: Long, end: Long): List<RecurringOccurrence>

    @Query("SELECT * FROM recognition_task WHERE state='NEEDS_REVIEW' AND parsed_json IS NOT NULL ORDER BY id")
    suspend fun unconfirmedPayments(): List<RecognitionTask>

    @Insert suspend fun insertOccurrence(occurrence: RecurringOccurrence)

    @Insert suspend fun insertRule(rule: RecurringRule)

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
