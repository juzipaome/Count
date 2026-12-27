package dev.count.ledger

import android.view.accessibility.AccessibilityNodeInfo
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import dev.count.ledger.ai.AiConfig
import dev.count.ledger.ai.AiFailure
import dev.count.ledger.ai.AiService
import dev.count.ledger.ai.readAiStream
import dev.count.ledger.automation.WeChatAccessibilityService
import dev.count.ledger.backup.BackupManager
import dev.count.ledger.data.AdjustmentDraft
import dev.count.ledger.data.BudgetPeriod
import dev.count.ledger.data.BudgetPlan
import dev.count.ledger.data.ExpenseDraft
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.LedgerDatabase
import dev.count.ledger.data.OpeningConfirmation
import dev.count.ledger.data.ReceiptDraft
import dev.count.ledger.data.ReceiptPart
import dev.count.ledger.data.RecurringRule
import dev.count.ledger.data.SettlementFlags
import java.security.KeyStore
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class AuditRegressionTest {
    private val app = ApplicationProvider.getApplicationContext<LedgerApplication>()
    private val name = "audit-" + UUID.randomUUID()
    private val at = Instant.parse("2026-05-10T02:00:00Z").toEpochMilli()
    private lateinit var database: LedgerDatabase
    private lateinit var repo: FoundationRepository

    @Before fun open() = runBlocking {
        database = LedgerDatabase.open(app, name)
        repo = FoundationRepository(database)
        repo.openLedger()
    }

    @After fun close() {
        database.close()
        app.deleteDatabase(name)
        app.deleteSharedPreferences(name)
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("${name}_v1")
    }

    @Test fun restoringSecondExpenseClosesBothReimbursements(): Unit = runBlocking {
        val cash = repo.saveAccount(null, "现金", "CASH", "100.00", "2026-05-01", null, 0)
        val income = repo.saveCategory(null, "补贴", "INCOME", null, null, 0)
        val ledger = repo.ledger
        val (a, b) = listOf("a", "b").map {
            ledger.saveExpense(ExpenseDraft(it, cash, 5000, at, 480),
                settlements = SettlementFlags(reimbursement = true, aa = true))
        }
        val receipt = ledger.saveReceipt(ReceiptDraft("r", "REIMBURSEMENT", cash, 10000, at, 480,
            parts = listOf(ReceiptPart(a, 5000, 1), ReceiptPart(b, 5000, 1))))
        suspend fun version(id: Long) = database.ledger().originalTransaction(id)!!.checked().version
        suspend fun states() = database.ledger().allocationsForReceipt(receipt).map { it.linkState }
        ledger.softDeleteBatch(listOf(a to version(a), b to version(b)))
        ledger.setReceiptIncome(receipt, version(receipt), income, 5000)
        ledger.restore(a, version(a))
        assertEquals(listOf("CONFLICT", "SUSPENDED"), states())
        ledger.setReceiptIncome(receipt, version(receipt), null, null)
        ledger.restore(b, version(b))
        assertEquals(listOf("ACTIVE", "ACTIVE"), states())
        for (id in listOf(a, b)) {
            val cases = ledger.detail(id)!!.settlementCases.associate { it.value.kind to it.value }
            assertEquals("CLOSED", cases.getValue("REIMBURSEMENT").status)
            assertTrue(cases.getValue("REIMBURSEMENT").autoClosed)
            assertEquals("OPEN", cases.getValue("AA").status)
        }
        assertEquals(10000L, ledger.balance(cash, Long.MAX_VALUE))
    }

    @Test fun adjustmentUsesSelectedInstantAndRejectsStalePreview(): Unit = runBlocking {
        val cash = repo.saveAccount(null, "现金", "CASH", "100.00", "2026-05-01", null, 0)
        val ledger = repo.ledger
        ledger.saveExpense(ExpenseDraft("later", cash, 2000, at + 7200000, 480))
        assertEquals(10000L, ledger.adjustmentBeforeBalance(cash, at))
        val draft = AdjustmentDraft("adjust", cash, 1000, at, 480, targetBalance = 11000)
        val id = ledger.saveAdjustment(draft)
        assertEquals(id, ledger.saveAdjustment(draft))
        assertEquals(11000L, ledger.balance(cash, at))
        assertEquals(9000L, ledger.balance(cash, Long.MAX_VALUE))
        val next = draft.copy(operationKey = "next", targetBalance = 12000)
        ledger.saveExpense(ExpenseDraft("same-time", cash, 500, at, 480))
        assertTrue(runCatching { ledger.saveAdjustment(next) }.exceptionOrNull() is IllegalStateException)
        assertEquals(10500L, ledger.adjustmentBeforeBalance(cash, at))
        ledger.saveAdjustment(next.copy(delta = 1500))
        assertEquals(12000L, ledger.balance(cash, at))
    }

    @Test fun adjustmentMovesOpeningOnlyWithConfirmedBalance(): Unit = runBlocking {
        val cash = repo.saveAccount(null, "现金", "CASH", "100.00", "2026-05-15", null, 0)
        val ledger = repo.ledger
        val account = requireNotNull(database.foundation().account(cash))
        val opening = OpeningConfirmation(account.version, at, 7000)
        val draft = AdjustmentDraft("earlier", cash, 1000, at, 480, targetBalance = 8000)
        assertEquals(7000L, ledger.adjustmentBeforeBalance(cash, at, opening = opening))
        assertTrue(runCatching { ledger.saveAdjustment(draft, opening.copy(openingMinor = 9000)) }.isFailure)
        assertEquals(account.openingAt, database.foundation().account(cash)!!.openingAt)
        val id = ledger.saveAdjustment(draft, opening)
        assertEquals(id, ledger.saveAdjustment(draft, opening))
        assertEquals(8000L, ledger.balance(cash, at))
    }

    @Test fun recurringChecksOriginalLocalDayAndValidatesBackupLinks(): Unit = runBlocking {
        val cash = repo.saveAccount(null, "现金", "CASH", "100.00", "2026-05-01", null, 0)
        val category = repo.saveCategory(null, "测试分类", "EXPENSE", null, null, 0)
        val day = LocalDate.of(2026, 5, 10)
        val epoch = day.toEpochDay()
        val rule = RecurringRule("rule", 1, epoch, epoch, false, 10, "EXPENSE", 500, cash, category,
            "", "ACTIVE", autoPost = true, accountVersion = database.foundation().account(cash)!!.version,
            categoryName = "测试分类", nextDay = epoch)
        val dao = database.foundation()
        dao.insertRule(rule)
        val bill = repo.ledger.saveExpense(ExpenseDraft("manual", cash, 500,
            Instant.parse("2026-05-09T16:30:00Z").toEpochMilli(), 480, categoryId = category))
        repo.recurring.checkDue(ZoneOffset.UTC, day)
        val row = requireNotNull(dao.occurrence(rule.id, epoch))
        assertEquals("REVIEW", row.state)
        assertTrue(row.reason.orEmpty().contains("已入账账单"))
        val foreignTime = Instant.parse("2026-05-09T16:30:00Z").toEpochMilli()
        assertNotNull(repo.recurring.paymentOverlap("EXPENSE", 500, foreignTime, 480))
        val manager = BackupManager(app)
        manager.validateRecurringLinks(database)
        dao.advanceRule(rule.id, 1, epoch + 1)
        assertTrue(runCatching { manager.validateRecurringLinks(database) }.exceptionOrNull() is IllegalStateException)
        dao.advanceRule(rule.id, 1, day.plusMonths(1).toEpochDay())
        val posted = repo.ledger.saveExpense(ExpenseDraft("recurring:rule:M2026-05", cash, 500, at, 480))
        assertEquals(1, dao.finishOccurrence(rule.id, epoch, "POSTED", posted))
        manager.validateRecurringLinks(database)
        suspend fun relink(id: Long) = database.withTransaction {
            database.openHelper.writableDatabase.execSQL("UPDATE recurring_occurrence SET transaction_id=?", arrayOf(id))
        }
        for (wrongId in listOf(bill, posted + 1)) {
            relink(wrongId)
            assertTrue(runCatching { manager.validateRecurringLinks(database) }.exceptionOrNull() is IllegalStateException)
        }
        relink(posted)
        repo.ledger.softDelete(posted, 1)
        manager.validateRecurringLinks(database)
        repo.ledger.permanentlyDelete(posted, 2)
        manager.validateRecurringLinks(database)
    }

    @Test fun tagBudgetCountsOnlyTaggedExpenses(): Unit = runBlocking {
        val cash = repo.saveAccount(null, "现金", "CASH", "100.00", "2026-05-01", null, 0)
        repo.ledger.saveExpense(ExpenseDraft("tagged", cash, 300, at, 480, tagNames = listOf("差旅")))
        repo.ledger.saveExpense(ExpenseDraft("untagged", cash, 700, at, 480))
        val tag = requireNotNull(database.foundation().findTagByName("差旅"))
        database.withTransaction {
            val dao = database.budget()
            val plan = dao.insert(BudgetPlan(name = "差旅", scopeType = "TAG", tagId = tag.id, cycle = "CUSTOM"))
            dao.insert(BudgetPeriod(planId = plan, startDate = "2026-05-01", endDate = "2026-06-01", limitMinor = 500))
        }
        val progress = repo.budget.progressForMonth(YearMonth.of(2026, 5)).first().single()
        assertEquals(300L, progress.confirmed)
        assertEquals(200L, progress.remaining)
        val start = LocalDate.of(2026, 5, 1)
        repo.budget.save(progress.plan, "差旅调整", "TAG", null, "CUSTOM", start, start.plusMonths(1), "6.00")
        val changed = repo.budget.progressForMonth(YearMonth.from(start)).first().single()
        assertEquals("差旅调整", changed.plan.name)
        assertTrue(runCatching {
            repo.budget.save(null, "新预算", "TAG", null, "CUSTOM", start, start.plusMonths(1), "6.00")
        }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(tag.id, changed.plan.tagId)
        assertEquals(300L, changed.remaining)
    }

    @Test fun disablingMonthlyDuringValidationStopsDispatch(): Unit = runBlocking {
        var requests = 0
        val service = AiService(app, name, { repo }, { name }) { _, _, _ ->
            requests++
            """{"choices":[{"message":{"content":"OK"},"finish_reason":"stop"}]}"""
        }
        val config = AiConfig(baseUrl = "https://ai.example.invalid/v1", model = "test-model")
        service.save(config, "fixture-key-never-issued", true)
        service.setMonthly(true)
        var validated = false
        val result = runCatching {
            service.request(config, name, JSONObject(), stream = {}, monthly = "2026-05") {
                service.setMonthly(false)
                validated = true
                true
            }
        }
        assertTrue(validated)
        assertEquals(0, requests)
        assertTrue(result.exceptionOrNull() is AiFailure)
        service.setMonthly(true)
        assertTrue(service.needsReport(name, "2026-05"))
    }

    @Test fun emptyStreamHeartbeatsDoNotFinishAnAnswer() {
        val chunk = """data: {"choices":[{"delta":{"content":"测试"},"finish_reason":""}]}"""
        val input = "event: ping\ndata:  \r\n$chunk\n"
        val output = readAiStream((input + "data: [DONE]\n").reader(), { true }) {}
        assertTrue(output.contains("测试"))
        assertTrue(runCatching { readAiStream(input.reader(), { true }) {} }.exceptionOrNull() is AiFailure)
        var updates = 0
        val cancelled = runCatching {
            readAiStream((input + input + "data: [DONE]\n").reader(), { updates == 0 }) { updates++ }
        }
        assertTrue(cancelled.exceptionOrNull() is AiFailure)
        assertEquals(1, updates)
        val split = ":" + "x".repeat(4091) + "\n" + chunk + "\ndata: [DONE]"
        assertEquals(output, readAiStream(split.reader(), { true }) {})
        val filtered = chunk.replace("\"finish_reason\":\"\"", "\"finish_reason\":\"content_filter\"")
        assertTrue(runCatching { readAiStream((filtered + "\ndata: [DONE]\n").reader(), { true }) {} }.exceptionOrNull() is AiFailure)
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun passwordFieldsAreExcludedFromRecognition() {
        val node = AccessibilityNodeInfo().apply {
            text = "测试文本"
            contentDescription = text
            paneTitle = "标题"
        }
        assertEquals(listOf("测试文本", "标题"), WeChatAccessibilityService.extractVisibleLines(node))
        node.isPassword = true
        assertTrue(WeChatAccessibilityService.extractVisibleLines(node).isEmpty())
    }
}
