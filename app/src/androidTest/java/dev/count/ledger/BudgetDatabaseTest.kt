package dev.count.ledger

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.count.ledger.data.*
import android.database.sqlite.SQLiteException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BudgetDatabaseTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "p5-budget-${UUID.randomUUID()}.db"
    private lateinit var db: LedgerDatabase
    private lateinit var foundation: FoundationRepository
    private lateinit var budget: BudgetRepository

    @Before fun open() = runBlocking {
        db = LedgerDatabase.open(context, name)
        foundation = FoundationRepository(db)
        budget = foundation.budget
        foundation.openLedger()
    }
    @After fun close() { db.close(); context.deleteDatabase(name) }

    @Test fun monthlyPlanCreatesCurrentPeriodOnceAndCopiesLatestLimit(): Unit = runBlocking {
        val today = LocalDate.now()
        val prior = today.minusMonths(2).withDayOfMonth(1)
        budget.save(null, "每月", "TOTAL", null, "MONTH", prior, prior.plusMonths(1), "123.45")
        budget.ensureMonthlyPeriods(today)
        budget.ensureMonthlyPeriods(today)
        val plan = budget.plans.first().single()
        val rows = budget.periods.first().map { it.checked() }.filter { it.planId == plan.id }
        assertEquals(2, rows.size)
        assertEquals(12345L, rows.first { it.startDate == today.withDayOfMonth(1).toString() }.limitMinor)
        budget.archive(plan, true)
        budget.ensureMonthlyPeriods(today.plusMonths(1))
        assertEquals(2, budget.periods.first().size)
    }

    @Test fun budgetRejectsInvalidScopeAndNegativeLimitWithoutPartialPlan(): Unit = runBlocking {
        val today = LocalDate.now().withDayOfMonth(1)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { budget.save(null, "错误", "CATEGORY", null, "MONTH", today, today.plusMonths(1), "1") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { budget.save(null, "错误", "TOTAL", null, "MONTH", today, today.plusMonths(1), "-1") }
        }
        assertTrue(budget.plans.first().isEmpty())
    }

    @Test fun totalIncludesUnclassifiedWhileCategoryIncludesChildrenAndPendingStaysSeparate(): Unit = runBlocking {
        val today = LocalDate.now()
        val start = today.withDayOfMonth(1)
        val at = today.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val account = foundation.saveAccount(null, "测试", "CASH", "1000", start.toString(), null, 0)
        val parent = foundation.saveCategory(null, "父", "EXPENSE", null, null, 0)
        val child = foundation.saveCategory(null, "子", "EXPENSE", parent, null, 0)
        val included = foundation.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), account, 10000, at, 480, categoryId = child))
        foundation.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), account, 2000, at, 480))
        foundation.ledger.openSettlementCase(included, 1, "AA", null)
        budget.save(null, "总额", "TOTAL", null, "MONTH", start, start.plusMonths(1), "200")
        budget.save(null, "分类", "CATEGORY", parent, "MONTH", start, start.plusMonths(1), "100")
        val values = budget.progress.first().associateBy { it.plan.name }
        assertEquals(2000L, values.getValue("总额").confirmed)
        assertEquals(10000L, values.getValue("总额").pending)
        assertEquals(1L, values.getValue("总额").pendingCount)
        assertEquals(18000L, values.getValue("总额").remaining)
        assertEquals(0L, values.getValue("分类").confirmed)
        assertEquals(10000L, values.getValue("分类").pending)
    }

    @Test fun periodGuardsRejectInvalidDatesStorageAndOverlappingCustomEdits(): Unit = runBlocking {
        val today = LocalDate.now()
        val from = today.minusDays(1)
        val end = today.plusDays(2)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { budget.save(null, "错误", "TOTAL", null, "CUSTOM", end, from, "1") }
        }
        assertTrue(budget.plans.first().isEmpty())
        budget.save(null, "自定义", "TOTAL", null, "CUSTOM", from, end, "10")
        val plan = budget.plans.first().single()
        val period = budget.periods.first().single().checked()
        assertThrows(SQLiteException::class.java) {
            db.openHelper.writableDatabase.execSQL("UPDATE budget_period SET limit_minor=1.5 WHERE id=${period.id}")
        }
        assertThrows(SQLiteException::class.java) {
            db.openHelper.writableDatabase.execSQL("UPDATE budget_period SET end_date=start_date WHERE id=${period.id}")
        }
        db.openHelper.writableDatabase.execSQL("INSERT INTO budget_period(plan_id,start_date,end_date,limit_minor) VALUES(${plan.id},'${end.plusDays(1)}','${end.plusDays(3)}',100)")
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { budget.save(plan, "自定义", "TOTAL", null, "CUSTOM", today, end.plusDays(2), "10") }
        }
        assertEquals(2, budget.periods.first().size)
    }

    @Test fun customProgressRefreshesWhenLocalDateChangesWithoutDatabaseWrites(): Unit = runBlocking {
        val tomorrow = LocalDate.now().plusDays(1)
        budget.save(null, "明日", "TOTAL", null, "CUSTOM", tomorrow, tomorrow.plusDays(1), "10")
        assertTrue(budget.progress.first().isEmpty())
        budget.ensureMonthlyPeriods(tomorrow)
        assertEquals("明日", budget.progress.first().single().plan.name)
    }

    @Test fun restoringArchivedMonthCreatesOnlyCurrentPeriodAndAllowsEditing(): Unit = runBlocking {
        val prior = LocalDate.parse("2026-03-01")
        val current = LocalDate.parse("2026-05-17")
        budget.save(null, "每月", "TOTAL", null, "MONTH", prior, prior.plusMonths(1), "123.45")
        val plan = budget.plans.first().single()
        budget.archive(plan, true)
        budget.ensureMonthlyPeriods(current)
        assertEquals(1, budget.periods.first().size)
        budget.archive(plan, false)
        val rows = budget.periods.first().map { it.checked() }
        assertEquals(2, rows.size)
        assertEquals(12345L, rows.single { it.startDate == "2026-05-01" }.limitMinor)
        budget.save(plan, "新名称", "TOTAL", null, "MONTH", current.withDayOfMonth(1),
            current.withDayOfMonth(1).plusMonths(1), "200")
        assertEquals(20000L, budget.periods.first().map { it.checked() }.single { it.startDate == "2026-05-01" }.limitMinor)
        budget.archive(plan, true)
        budget.archive(plan, false)
        assertEquals(2, budget.periods.first().size)
    }

    @Test fun missingMonthCanBeCreatedByEditAndMissingHistoryRejectsRestore(): Unit = runBlocking {
        val prior = LocalDate.parse("2026-03-01")
        val current = LocalDate.parse("2026-05-17")
        budget.save(null, "每月", "TOTAL", null, "MONTH", prior, prior.plusMonths(1), "10")
        val plan = budget.plans.first().single()
        budget.ensureMonthlyPeriods(current)
        db.openHelper.writableDatabase.execSQL("DELETE FROM budget_period WHERE start_date='2026-05-01'")
        budget.save(plan, "每月", "TOTAL", null, "MONTH", current.withDayOfMonth(1),
            current.withDayOfMonth(1).plusMonths(1), "20")
        assertEquals(2000L, budget.periods.first().map { it.checked() }.single { it.startDate == "2026-05-01" }.limitMinor)
        db.openHelper.writableDatabase.execSQL("INSERT INTO budget_plan(name,scope_type,cycle,archived) VALUES('损坏','TOTAL','MONTH',1)")
        val broken = budget.plans.first().single { it.name == "损坏" }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { budget.archive(broken, false) } }
        assertTrue(budget.plans.first().single { it.id == broken.id }.archived)
    }

    @Test fun unclassifiedConfirmedIsSeparateFromCategoryAndTotalIncludesIt(): Unit = runBlocking {
        val day = LocalDate.now()
        val start = day.withDayOfMonth(1)
        val at = day.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val account = foundation.saveAccount(null, "测试", "CASH", "100", start.toString(), null, 0)
        val category = foundation.saveCategory(null, "餐饮", "EXPENSE", null, null, 0)
        foundation.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), account, 3000, at, 480))
        foundation.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), account, 2000, at, 480, categoryId = category))
        budget.save(null, "总额", "TOTAL", null, "MONTH", start, start.plusMonths(1), "100")
        budget.save(null, "餐饮", "CATEGORY", category, "MONTH", start, start.plusMonths(1), "100")
        val values = budget.progress.first().associateBy { it.plan.name }
        assertEquals(5000L, values.getValue("总额").confirmed)
        assertEquals(2000L, values.getValue("餐饮").confirmed)
        assertEquals(3000L, values.getValue("餐饮").unclassifiedConfirmed)
    }

    @Test fun periodRealStorageAndFinalSumOverflowFailWholeProgress(): Unit = runBlocking {
        val day = LocalDate.now()
        val start = day.withDayOfMonth(1)
        val at = day.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        budget.save(null, "总额", "TOTAL", null, "MONTH", start, start.plusMonths(1), "0")
        db.openHelper.writableDatabase.execSQL("PRAGMA ignore_check_constraints=ON")
        try { db.openHelper.writableDatabase.execSQL("UPDATE budget_period SET limit_minor=1.5") }
        finally { db.openHelper.writableDatabase.execSQL("PRAGMA ignore_check_constraints=OFF") }
        assertThrows(IllegalStateException::class.java) { runBlocking { budget.periods.first().single().checked() } }
        assertThrows(IllegalStateException::class.java) { runBlocking { budget.progress.first() } }
        db.openHelper.writableDatabase.execSQL("UPDATE budget_period SET limit_minor=0")
        val account = foundation.saveAccount(null, "测试", "CASH", "0", start.toString(), null, 0)
        repeat(2) { foundation.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), account,
            Long.MAX_VALUE / 2 + 1, at + it * 1000, 480)) }
        assertThrows(ArithmeticException::class.java) { runBlocking { budget.progress.first() } }
    }

    @Test fun pinnedHomeBudgetPersistsRejectsInactiveClearsOnArchiveAndFollowsMonthRollover(): Unit = runBlocking {
        val nov = LocalDate.parse("2026-11-10")
        val dec = LocalDate.parse("2026-12-02")
        val novStart = nov.withDayOfMonth(1)
        val food = foundation.saveCategory(null, "餐饮", "EXPENSE", null, "food", 0)
        budget.ensureMonthlyPeriods(nov)
        budget.save(null, "月度总额", "TOTAL", null, "MONTH", novStart, novStart.plusMonths(1), "300")
        budget.save(null, "餐饮预算", "CATEGORY", food, "MONTH", novStart, novStart.plusMonths(1), "100")
        val futureStart = nov.plusMonths(2)
        budget.save(null, "未来预算", "TOTAL", null, "CUSTOM", futureStart, futureStart.plusDays(3), "50")
        val plans = budget.plans.first().associateBy { it.name }
        val totalPlan = plans.getValue("月度总额")
        val foodPlan = plans.getValue("餐饮预算")
        val futurePlan = plans.getValue("未来预算")

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { foundation.setPinnedHomeBudgetId(futurePlan.id) }
        }
        foundation.togglePinnedHomeBudget(foodPlan.id)
        assertEquals(foodPlan.id, foundation.pinnedHomeBudgetId.first())

        // Single pin only: pinning another replaces previous selection.
        foundation.togglePinnedHomeBudget(totalPlan.id)
        assertEquals(totalPlan.id, foundation.pinnedHomeBudgetId.first())

        // Persists across database reopen.
        db.close()
        db = LedgerDatabase.open(context, name)
        foundation = FoundationRepository(db)
        budget = foundation.budget
        assertEquals(totalPlan.id, foundation.pinnedHomeBudgetId.first())

        // Month rollover keeps same pinned plan ID and switches to December period.
        budget.ensureMonthlyPeriods(dec)
        val decProgress = budget.progress.first().single { it.plan.id == totalPlan.id }
        assertEquals("2026-12-01", decProgress.period.startDate)
        assertEquals(30000L, decProgress.period.limitMinor)

        // Archiving another unpinned plan keeps the pinned selection intact.
        budget.archive(foodPlan, true)
        assertEquals(totalPlan.id, foundation.pinnedHomeBudgetId.first())
        budget.archive(foodPlan, false)
        assertEquals(totalPlan.id, foundation.pinnedHomeBudgetId.first())

        // Atomicity: failure while clearing app_settings in the same transaction rolls back budget archive too.
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_pin_clear BEFORE INSERT ON app_settings BEGIN SELECT RAISE(ABORT, 'pin clear abort'); END")
        try {
            assertThrows(SQLiteException::class.java) {
                runBlocking { budget.archive(totalPlan, true) }
            }
        } finally {
            sql.execSQL("DROP TRIGGER fail_pin_clear")
        }
        assertFalse(budget.plans.first().single { it.id == totalPlan.id }.archived)
        assertEquals(totalPlan.id, foundation.pinnedHomeBudgetId.first())

        // Archiving pinned plan clears pin in the same transaction, rejects re-pinning while archived,
        // and restoring does not auto-repin.
        budget.archive(totalPlan, true)
        assertNull(foundation.pinnedHomeBudgetId.first())
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { foundation.setPinnedHomeBudgetId(totalPlan.id) }
        }
        budget.archive(totalPlan, false)
        assertFalse(budget.plans.first().single { it.id == totalPlan.id }.archived)
        assertNull(foundation.pinnedHomeBudgetId.first())
    }

    @Test fun sameExpenseUpdatesBothTotalAndCategoryBudgetsWhileMonthlyExpenseCountsOnce(): Unit = runBlocking {
        val today = LocalDate.now()
        val start = today.withDayOfMonth(1)
        val at = today.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val account = foundation.saveAccount(null, "测试账户", "CASH", "500.00", start.toString(), null, 0)
        val entertainment = foundation.saveCategory(null, "娱乐", "EXPENSE", null, "other", 0)
        val movie = foundation.saveCategory(null, "电影", "EXPENSE", entertainment, "other", 1)
        foundation.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), account, 4000, at, 480, categoryId = movie, merchant = "电影票"))
        budget.save(null, "总预算", "TOTAL", null, "MONTH", start, start.plusMonths(1), "200")
        budget.save(null, "娱乐预算", "CATEGORY", entertainment, "MONTH", start, start.plusMonths(1), "100")

        val progress = budget.progress.first().associateBy { it.plan.name }
        assertEquals(4000L, progress.getValue("总预算").confirmed)
        assertEquals(16000L, progress.getValue("总预算").remaining)
        assertEquals(4000L, progress.getValue("娱乐预算").confirmed)
        assertEquals(6000L, progress.getValue("娱乐预算").remaining)

        val overview = foundation.statistics.monthlyOverview(java.time.YearMonth.from(today)).first()
        assertEquals(4000L, overview.confirmedExpenseMinor)
        assertEquals(1L, overview.finalExpenseCount)
        assertEquals(1, foundation.ledger.entrySummaries(null, 10).first().size)
    }

    @Test fun excludeFromBudgetIsolatesTotalCategoryPendingConflictAndReincludesCrossMonthNet(): Unit = runBlocking {
        val nov = LocalDate.parse("2026-11-10")
        val start = nov.withDayOfMonth(1)
        val atNov = nov.atTime(12, 0).atZone(java.time.ZoneOffset.ofHours(8)).toInstant().toEpochMilli()
        val atDec = LocalDate.parse("2026-12-03").atTime(12, 0).atZone(java.time.ZoneOffset.ofHours(8)).toInstant().toEpochMilli()
        val account = foundation.saveAccount(null, "预算测试账户", "CASH", "1000.00", "2026-10-01", null, 0)
        val food = foundation.saveCategory(null, "餐饮", "EXPENSE", null, "food", 0)
        val lunch = foundation.saveCategory(null, "午餐", "EXPENSE", food, "food", 1)

        budget.ensureMonthlyPeriods(nov)
        budget.save(null, "总预算", "TOTAL", null, "MONTH", start, start.plusMonths(1), "500")
        budget.save(null, "餐饮预算", "CATEGORY", food, "MONTH", start, start.plusMonths(1), "300")

        // 4 combinations:
        // 1) both false (counted in budget & stats): 40.00 under lunch
        foundation.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), account, 4000, atNov, 480, categoryId = lunch))
        // 2) excludeFromStats=true, excludeFromBudget=false (STILL counted in budget!): 30.00 under lunch
        foundation.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), account, 3000, atNov + 1000, 480,
            categoryId = lunch, excludeFromStats = true, excludeFromBudget = false))
        // 3) excludeFromStats=false, excludeFromBudget=true (excluded from budget): 60.00 under lunch + cross-month refund 20.00
        val exclBudgetDraft = ExpenseDraft(UUID.randomUUID().toString(), account, 6000, atNov + 2000, 480,
            categoryId = lunch, excludeFromStats = false, excludeFromBudget = true)
        val exclBudgetId = foundation.ledger.saveExpense(exclBudgetDraft)
        foundation.ledger.saveReceipt(ReceiptDraft(UUID.randomUUID().toString(), "REFUND", account, 2000, atDec, 480,
            expenseId = exclBudgetId, allocatedMinor = 2000))
        // 4) both true under lunch, pending AA: excluded from total & category budget pending
        val pendingExcl = foundation.ledger.saveExpense(
            ExpenseDraft(UUID.randomUUID().toString(), account, 8000, atNov + 3000, 480,
                categoryId = lunch, excludeFromStats = true, excludeFromBudget = true),
            settlements = SettlementFlags(aa = true),
        )
        // 5) unclassified confirmed excluded from budget: must NOT inflate category unclassifiedConfirmed
        foundation.ledger.saveExpense(ExpenseDraft(UUID.randomUUID().toString(), account, 2500, atNov + 4000, 480,
            excludeFromBudget = true))
        // 6) conflict excluded from budget: must NOT inflate conflictCount
        val conflictDraft = ExpenseDraft(UUID.randomUUID().toString(), account, 5000, atNov + 5000, 480,
            categoryId = lunch, excludeFromBudget = true)
        val conflictId = foundation.ledger.saveExpense(conflictDraft)
        foundation.ledger.saveReceipt(ReceiptDraft(UUID.randomUUID().toString(), "REFUND", account, 4500, atDec + 1000, 480,
            expenseId = conflictId, allocatedMinor = 4500))
        foundation.ledger.editManual(conflictId, 1, conflictDraft.copy(amount = 4000))

        val initial = budget.progress.first().associateBy { it.plan.name }
        assertEquals(7000L, initial.getValue("总预算").confirmed)
        assertEquals(43000L, initial.getValue("总预算").remaining)
        assertEquals(0L, initial.getValue("总预算").pendingCount)
        assertEquals(0L, initial.getValue("总预算").conflictCount)
        assertEquals(7000L, initial.getValue("餐饮预算").confirmed)
        assertEquals(0L, initial.getValue("餐饮预算").unclassifiedConfirmed)
        assertEquals(0L, initial.getValue("餐饮预算").pendingCount)
        assertEquals(0L, initial.getValue("餐饮预算").conflictCount)

        // Re-including exclBudgetId immediately reflects cross-month net (60 - 20 = 40) in November budgets, keeping account balance intact.
        val balBefore = foundation.ledger.balance(account)
        foundation.ledger.editManual(exclBudgetId, 1, exclBudgetDraft.copy(excludeFromBudget = false))
        assertEquals(balBefore, foundation.ledger.balance(account))
        val afterReinclude = budget.progress.first().associateBy { it.plan.name }
        assertEquals(11000L, afterReinclude.getValue("总预算").confirmed)
        assertEquals(11000L, afterReinclude.getValue("餐饮预算").confirmed)

        // Also re-include pendingExcl (AA still open): pendingCount and pending net update in total & category budgets.
        foundation.ledger.editManual(pendingExcl, 1, ExpenseDraft(
            db.ledger().originalTransaction(pendingExcl)!!.checked().operationKey,
            account, 8000, atNov + 3000, 480, categoryId = lunch, excludeFromStats = true, excludeFromBudget = false,
        ))
        val withPending = budget.progress.first().associateBy { it.plan.name }
        assertEquals(1L, withPending.getValue("总预算").pendingCount)
        assertEquals(8000L, withPending.getValue("总预算").pending)
        assertEquals(1L, withPending.getValue("餐饮预算").pendingCount)
        assertEquals(8000L, withPending.getValue("餐饮预算").pending)
    }

}
