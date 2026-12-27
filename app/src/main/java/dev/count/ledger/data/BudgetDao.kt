package dev.count.ledger.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface BudgetDao {
    @Query("SELECT * FROM budget_plan ORDER BY archived, id") fun plans(): Flow<List<BudgetPlan>>
    @Query("SELECT budget_period.*, typeof(limit_minor) AS limit_type FROM budget_period ORDER BY start_date DESC, id DESC")
    fun periods(): Flow<List<CheckedBudgetPeriod>>
    @Query("SELECT * FROM v_expense_components WHERE exclude_from_budget = 0 AND expense_date >= :start AND expense_date < :end")
    fun expenses(start: String, end: String): Flow<List<ExpenseComponents>>
    @Query("SELECT * FROM budget_plan ORDER BY id") suspend fun allPlans(): List<BudgetPlan>
    @Query("SELECT budget_period.*, typeof(limit_minor) AS limit_type FROM budget_period WHERE plan_id=:id ORDER BY start_date DESC")
    suspend fun planPeriods(id: Long): List<CheckedBudgetPeriod>
    @Query("SELECT COUNT(*) FROM budget_period WHERE plan_id=:id AND start_date < :end AND end_date > :start AND id != :except")
    suspend fun overlaps(id: Long, start: String, end: String, except: Long): Int
    @Insert suspend fun insert(plan: BudgetPlan): Long
    @Insert suspend fun insert(period: BudgetPeriod): Long
    @Update suspend fun update(plan: BudgetPlan)
    @Update suspend fun update(period: BudgetPeriod)
}

data class CheckedBudgetPeriod(
    @androidx.room.Embedded val period: BudgetPeriod,
    @androidx.room.ColumnInfo(name = "limit_type") val limitType: String,
) {
    fun checked(): BudgetPeriod {
        check(limitType == "integer") { "预算额度存储类型异常" }
        return period
    }
}
