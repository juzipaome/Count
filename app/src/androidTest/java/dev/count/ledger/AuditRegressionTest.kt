package dev.count.ledger

import android.view.accessibility.AccessibilityNodeInfo
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.filters.SdkSuppress
import dev.count.ledger.ai.AiConfig
import dev.count.ledger.ai.AiDraft
import dev.count.ledger.ai.AiFailure
import dev.count.ledger.ai.AiService
import dev.count.ledger.ai.readAiStream
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.MultiPlatformPaymentParser
import dev.count.ledger.automation.WeChatAccessibilityService
import dev.count.ledger.automation.WeChatCaptureSnapshot
import dev.count.ledger.automation.WeChatParseOutcome
import dev.count.ledger.backup.BackupManager
import dev.count.ledger.data.AdjustmentDraft
import dev.count.ledger.data.BudgetPeriod
import dev.count.ledger.data.BudgetPlan
import dev.count.ledger.data.ExpenseDraft
import dev.count.ledger.data.ExpenseItem
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.IngestResult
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

    private fun groupCard(purpose: String = "活动收款") = WeChatCaptureSnapshot(
        capturedAtEpochMs = at + 121_000,
        rootClassName = "com.tencent.mm.plugin.lite.ui.WxaLiteAppLiteUI",
        lines = listOf("返回", "更多", "小甲发起的群收款", "共", "¥70.00", "，均摊为2份，每份金额",
            "¥35.00", purpose, "已支付", "2人已支付", "甲某", "已支付", "¥35.00", "乙某", "已支付", "¥35.00"),
    )

    private fun groupBill(number: String = "12345678900001", peer: String = "小甲") = WeChatCaptureSnapshot(
        capturedAtEpochMs = at + 135_000,
        rootClassName = "com.tencent.mm.plugin.webview.ui.tools.MMWebViewUI",
        lines = listOf("群收款-转给$peer,支出35.00元", "群收款-转给$peer", "-35.00", "当前状态", "支付成功",
            "收款详情", "查看", "支付时间", java.time.format.DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm:ss")
                .format(Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())), "支付方式", "零钱",
            "交易单号", number, "商户单号", "9000$number", "账单服务", "对订单有疑惑", "本服务由财付通提供"),
    )

    @Test fun groupCollectionEnrichesThePendingShareAndReplaysEitherPage(): Unit = runBlocking {
        val wallet = repo.saveAccount(null, "微信钱包", "WALLET", "100.00", "2026-05-01", null, 0)
        repo.setWeChatAutoRecordEnabled(true)
        val first = repo.recognition.ingestSnapshot(groupCard()) as IngestResult.CreatedDraft
        val check = repo.recognition.ingestSnapshot(groupBill()) as IngestResult.CreatedDraft
        assertTrue(check.isSuspectedDuplicate)
        assertTrue(check.toAlert().canResolveSame)
        assertEquals(check.taskId, (repo.recognition.ingestSnapshot(groupBill()) as IngestResult.MergedDuplicate).taskId)
        assertTrue(repo.recognition.resolveSuspectedDuplicateAsSame(check.taskId))
        for (page in listOf(groupBill(), groupCard())) {
            val merged = repo.recognition.ingestSnapshot(page) as IngestResult.MergedDuplicate
            assertEquals(first.taskId, merged.taskId)
        }
        val task = database.recognition().allTasks().single { it.state == "NEEDS_REVIEW" }
        val draft = requireNotNull(AutomationDraftPayload.fromJsonOrNull(task.parsedJson))
        assertEquals(3500L, draft.amountMinor)
        assertEquals(wallet, draft.accountId)
        assertEquals("活动收款", draft.note)
        assertEquals("12345678900001", draft.tradeId)
        assertEquals("支付时间", draft.observedTimeLabel)
        assertEquals(at, draft.occurredAt)
        assertTrue(draft.hasExactObservedTimeSeconds)
        assertEquals(first.taskId, database.recognition().findIdentity("WECHAT", "TRADE_ID", "12345678900001")?.taskId)
        val category = repo.saveCategory(null, "聚餐", "EXPENSE", null, null, 0)
        repo.recognition.confirmDraft(task.id, task.version, draft.copy(categoryId = category))
        repo = FoundationRepository(database)
        val saved = repo.recognition.ingestSnapshot(groupBill()) as IngestResult.MergedDuplicate
        assertEquals(first.taskId, saved.taskId)
        assertEquals("SAVED", saved.existingState)
        for (capture in listOf(at + 140_000L, at + 86_400_000L)) {
            val card = groupCard().copy(capturedAtEpochMs = capture)
            val review = repo.recognition.ingestSnapshot(card) as IngestResult.CreatedDraft
            assertTrue(review.toAlert().canResolveSame)
            assertEquals(review.taskId, (repo.recognition.ingestSnapshot(card) as IngestResult.MergedDuplicate).taskId)
            assertTrue(repo.recognition.resolveSuspectedDuplicateAsSame(review.taskId))
        }
        val other = repo.recognition.ingestSnapshot(groupBill("12345678900002")) as IngestResult.CreatedDraft
        assertFalse(repo.recognition.resolveSuspectedDuplicateAsSame(other.taskId))
    }

    @Test fun groupCollectionCanStartWithBillButNeverGuessesBetweenShares(): Unit = runBlocking {
        repo.setWeChatAutoRecordEnabled(true)
        val bill = repo.recognition.ingestSnapshot(groupBill()) as IngestResult.CreatedDraft
        val check = repo.recognition.ingestSnapshot(groupCard().copy(capturedAtEpochMs = at + 135_000)) as IngestResult.CreatedDraft
        assertTrue(check.isSuspectedDuplicate)
        assertTrue(repo.recognition.resolveSuspectedDuplicateAsSame(check.taskId))
        assertEquals(bill.taskId, (repo.recognition.ingestSnapshot(groupCard()) as IngestResult.MergedDuplicate).taskId)
        assertTrue(repo.recognition.ingestSnapshot(groupCard("聚餐")) is IngestResult.CreatedDraft)
        assertTrue(repo.recognition.ingestSnapshot(groupCard("出行")) is IngestResult.CreatedDraft)
        val ambiguous = repo.recognition.ingestSnapshot(groupBill("12345678900003")) as IngestResult.CreatedDraft
        assertTrue(ambiguous.isSuspectedDuplicate)
        assertFalse(ambiguous.toAlert().canResolveSame)
        assertFalse(repo.recognition.resolveSuspectedDuplicateAsSame(ambiguous.taskId))
        assertEquals(4, database.recognition().allTasks().count { it.state == "NEEDS_REVIEW" })
    }

    @Test fun groupConfirmationCannotBindAReplacementShare(): Unit = runBlocking {
        repo.setWeChatAutoRecordEnabled(true)
        val first = repo.recognition.ingestSnapshot(groupCard()) as IngestResult.CreatedDraft
        val check = repo.recognition.ingestSnapshot(groupBill()) as IngestResult.CreatedDraft
        val task = requireNotNull(database.recognition().taskById(first.taskId))
        repo.recognition.dismissDraft(task.id, task.version)
        assertTrue(repo.recognition.ingestSnapshot(groupCard("聚餐")) is IngestResult.CreatedDraft)
        assertFalse(repo.recognition.resolveSuspectedDuplicateAsSame(check.taskId))
        assertEquals(check.taskId, database.recognition().findIdentity("WECHAT", "TRADE_ID", "12345678900001")?.taskId)
    }

    @Test fun noteConsentCannotBeBypassedThroughMerchantOrItems(): Unit = runBlocking {
        val platform = AutomationPlatform.ALIPAY
        val note = "家人的生日惊喜"
        fun parse(vararg fields: String): AutomationDraftPayload {
            val result = MultiPlatformPaymentParser.parse(
                WeChatCaptureSnapshot(packageName = platform.primaryPackage, capturedAtEpochMs = at,
                    lines = listOf("账单详情") + fields + listOf("支付时间", "2026-05-10 10:00:00", "付款方式", "余额宝")),
                allowHistoryDetail = true,
            ) as WeChatParseOutcome.Accepted
            return AutomationDraftPayload.fromParsed("audit", result.draft, 480)
        }
        fun body(payload: AutomationDraftPayload, consent: Boolean = false) =
            AiDraft.prepare(AiConfig(), platform, payload, emptyList(), emptyList(), allowDescription = consent)?.body

        val inline = parse("-38.00", "交易成功", "备注：$note")
        assertNull(body(inline))
        assertEquals(note, body(inline, true)?.getString("description"))
        for (label in listOf("备注", "订单备注", "买家留言", "付款备注")) {
            val draft = parse("示例餐馆", "-38.00", "交易成功", "商品详情", "鲜榨橙汁", label, note)
            assertEquals(listOf("鲜榨橙汁"), draft.items.map { it.name })
            val request = requireNotNull(body(draft))
            assertEquals("示例餐馆", request.getString("merchant"))
            assertEquals("鲜榨橙汁", request.getJSONArray("products").getString(0))
            assertFalse(request.toString().contains(note))
        }
        for (prefix in listOf("商户：", "商品详情：", "商家名称: ")) {
            val draft = parse("-38.00", "交易成功", "付款备注", "$prefix$note")
            assertNotEquals(note, draft.merchant)
            assertFalse(body(draft).toString().contains(note))
            assertFalse(body(draft.copy(merchant = note, merchantFromNoteFallback = false)).toString().contains(note))
        }
        repo.saveAccount(null, "余额宝", "WALLET", "100.00", "2026-05-01", null, 0)
        val payment = parse("示例餐馆", "-38.00", "交易成功", "付款备注", "付款方式：$note")
        assertEquals("余额宝", payment.paymentChannelHint)
        val legacy = payment.copy(paymentChannelHint = note, note = null)
        val request = AiDraft.prepare(AiConfig(), platform, legacy, emptyList(), database.foundation().activeAccounts(),
            allowDescription = false)
        assertFalse(requireNotNull(request).body.toString().contains(note))
        val old = inline.copy(merchant = "备注：$note",
            items = listOf(ExpenseItem("鲜榨橙汁"), ExpenseItem("订单备注"), ExpenseItem(note)))
        val legacyBody = requireNotNull(body(old))
        assertFalse(legacyBody.toString().contains(note))
        assertEquals(1, legacyBody.getJSONArray("products").length())
        assertNull(body(inline.copy(items = listOf(ExpenseItem(note)))))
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
