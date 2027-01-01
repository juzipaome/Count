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
import dev.count.ledger.data.RecognitionRepository
import dev.count.ledger.data.RecurringRule
import dev.count.ledger.data.SettlementFlags
import dev.count.ledger.spreadsheet.TableImportCommitter
import dev.count.ledger.spreadsheet.TableImportParsers
import dev.count.ledger.spreadsheet.TableImportPlanner
import java.io.File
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

    @Test fun importedRefundNeedsItsOwnNumberForAutomaticSuppression(): Unit = runBlocking {
        val wallet = repo.saveAccount(null, "微信零钱", "WALLET", "500.00", "2026-05-01", null, 0)
        repo.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        val csv = File(app.cacheDir, "$name.csv")
        val plan = try {
            csv.writeText("交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注\n" +
                "2026-05-10 10:00:00,商户消费-退款,优衣库,外套,收入,¥30.00,零钱,已存入零钱,420000WXTX001,M_REF_A_001,/")
            TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(csv))
        } finally {
            csv.delete()
        }
        assertEquals(1, TableImportCommitter.commit(database, null, plan).importedCount)
        val tx = repo.ledger.transactions.first().single()
        fun capture(refund: String) = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage, capturedAtEpochMs = at,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf("账单详情", "优衣库", "+30.00", "当前状态", "已退款", "退回至：零钱",
                "退款时间：2026-05-10 10:00:00", "退款单号：$refund", "交易单号：420000WXTX001", "商户单号：M_REF_A_001"),
        )
        val exact = capture("420000WXTX001")
        assertEquals(IngestResult.Ignored("already_imported_trade_id"), repo.recognition.ingestSnapshot(exact))
        val review = repo.recognition.ingestSnapshot(capture("420000WXREF002")) as IngestResult.CreatedDraft
        assertTrue(review.isSuspectedDuplicate)
        assertEquals(53000L, repo.ledger.balance(wallet, Long.MAX_VALUE))
        repo.ledger.softDelete(tx.id, tx.version)
        assertEquals(IngestResult.Ignored("already_imported_trade_id_in_trash"), repo.recognition.ingestSnapshot(exact))
        assertEquals(50000L, repo.ledger.balance(wallet, Long.MAX_VALUE))
    }

    @Test fun restoredRefundKeepsOnlyItsDedicatedNumberUnique(): Unit = runBlocking {
        val wallet = repo.saveAccount(null, "微信零钱", "WALLET", "500.00", "2026-05-01", null, 0)
        repo.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        val capture = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = at,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf("账单详情", "优衣库", "+30.00", "当前状态", "已退款", "退回至：零钱",
                "退款时间：2026-05-10 10:00:00", "退款单号：420000WXREF001", "交易单号：420000WXTX001", "商户单号：M_REF_A_001"),
        )
        val draft = repo.recognition.ingestSnapshot(capture) as IngestResult.CreatedDraft
        val dao = database.recognition()
        val task = requireNotNull(dao.taskById(draft.taskId))
        val payload = requireNotNull(AutomationDraftPayload.fromJsonOrNull(task.parsedJson))
        val id = repo.recognition.confirmDraft(task.id, task.version, payload.copy(accountId = wallet))
        suspend fun verify() {
            val kind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID
            assertEquals(id, dao.findIdentity("WECHAT", kind, "420000WXREF001")?.transactionId)
            assertNull(dao.findIdentity("WECHAT", kind, "420000WXTX001"))
            val aliases = dao.aliasesForTask(task.id)
            assertTrue(aliases.any { it.aliasKind == RecognitionRepository.ALIAS_REFUND_ORIGIN_TRADE_ID && it.aliasValue == "420000WXTX001" })
            assertTrue(aliases.any { it.aliasKind == RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS && it.aliasValue == "M_REF_A_001" })
        }
        verify()
        repo.ledger.softDelete(id, requireNotNull(repo.ledger.detail(id)).transaction.version)
        assertTrue(dao.aliasesForTask(task.id).isEmpty())
        repo.ledger.restore(id, requireNotNull(database.ledger().originalTransaction(id)).checked().version)
        verify()
    }

    @Test fun categoryHierarchyProtectsNewWritesAndPreservesHistoricalUndo(): Unit = runBlocking {
        val cash = repo.saveAccount(null, "现金", "CASH", "100.00", "2026-05-01", null, 0)
        val parent = repo.saveCategory(null, "餐饮", "EXPENSE", null, null, 0)
        val draft = ExpenseDraft("old", cash, 500, at, 480, categoryId = parent)
        val id = repo.ledger.saveExpense(draft)
        val pair = repo.findOrCreateSubcategory("早餐", "EXPENSE", parentId = parent)
        assertEquals(pair, repo.findOrCreateSubcategory("早餐", "EXPENSE", newParentName = "餐饮"))
        assertTrue(runCatching { repo.ledger.saveExpense(draft.copy(operationKey = "new")) }
            .exceptionOrNull() is IllegalArgumentException)
        suspend fun bill() = requireNotNull(repo.ledger.detail(id)).transaction
        repo.ledger.editManual(id, bill().version, draft.copy(note = "保留旧分类"))
        val reverse = repo.ledger.applyReview(listOf(dev.count.ledger.data.ReviewChange(
            id, bill().version, pair.second, bill().note)))
        assertTrue(runCatching { repo.ledger.updateCategoryBatch(listOf(id to bill().version), "EXPENSE", parent) }
            .exceptionOrNull() is IllegalArgumentException)
        repo.ledger.applyReview(reverse, reverting = true)
        assertEquals(parent, bill().categoryId)
        val catalog = database.foundation().allCategoriesList()
        val tree = dev.count.ledger.ui.buildCategoryTree(catalog)
        assertFalse(dev.count.ledger.ui.searchCategoryTree(tree, "餐饮").any { it.first.id == parent })
        assertTrue(dev.count.ledger.ui.searchCategoryTree(tree, "餐饮", true).any { it.first.id == parent })
        repo.setCategoryArchived(catalog.single { it.id == pair.second }, true)
        repo.ledger.saveExpense(draft.copy(operationKey = "after-archive"))
    }

    @Test fun aiCategorySuggestionsRequireOneParentAndRoundTrip(): Unit = runBlocking {
        val payload = AutomationDraftPayload(operationKey = "test", occurredAt = at, utcOffsetMin = 480,
            merchant = "橘子早餐店", amountMinor = 500,
            amountStatus = dev.count.ledger.automation.AmountExtractionStatus.EXACT)
        val (root, child) = repo.findOrCreateSubcategory("早餐", "EXPENSE", newParentName = "餐饮")
        val catalog = database.foundation().allCategoriesList().filter { it.id == root || it.id == child }
        val request = requireNotNull(AiDraft.prepare(AiConfig(), AutomationPlatform.ALIPAY, payload, catalog, emptyList()))
        fun parse(json: String) = request.applyTo(payload, json)
        assertEquals(child, parse("""{"newCategory":{"parent":1,"name":"早餐"}}""")?.categoryId)
        assertNull(parse("""{"newCategory":{"parent":1,"parentName":"餐饮","name":"晚餐"}}"""))
        assertNull(parse("""{"category":1,"newCategory":{"parent":1,"name":"晚餐"}}"""))
        val suggestion = requireNotNull(parse("""{"newCategory":{"parentName":"出行","name":"地铁"}}"""))
        val restored = AutomationDraftPayload.fromJsonOrNull(suggestion.toJson())
        assertEquals("出行", restored?.suggestedNewCategory?.parentName)
        assertEquals("地铁", restored?.suggestedNewCategory?.name)
        assertFalse(database.foundation().allCategoriesList().any { it.name == "地铁" })
        val before = database.foundation().allCategoriesList()
        assertTrue(runCatching { repo.findOrCreateSubcategory("冲突", "EXPENSE", newParentName = "冲突") }.isFailure)
        assertEquals(before, database.foundation().allCategoriesList())
    }

    @Test fun webDavPlaintextAutoRequiresExplicitConsent() {
        val raw = app.getSharedPreferences(name, android.content.Context.MODE_PRIVATE)
        fun reopen() = dev.count.ledger.backup.WebDavLocalPrefs(app, name)
        val prefs = reopen()
        prefs.saveConnection("https://example.invalid", "A", "test", null)
        raw.edit().putBoolean("auto_enabled", true).commit()
        assertFalse(reopen().currentConfig().autoEnabled)
        assertTrue(runCatching { prefs.setAutoEnabled(true) }.exceptionOrNull() is IllegalArgumentException)
        assertFalse(prefs.snapshotForOperation().config.autoEnabled)
        prefs.enableEncryption("test-password")
        assertFalse(prefs.currentConfig().autoEnabled)
        prefs.setAutoEnabled(true)
        assertTrue(reopen().currentConfig().autoEnabled)
        prefs.disableEncryption()
        assertFalse(reopen().currentConfig().autoEnabled)
        prefs.setAutoEnabled(true, confirmPlaintext = true)
        assertTrue(reopen().currentConfig().autoEnabled)
        prefs.enableEncryption("test-password")
        prefs.disableEncryption(keepPlaintextAuto = true)
        assertTrue(reopen().currentConfig().autoEnabled)
        prefs.saveConnection("https://example.invalid", "B", "test", null)
        assertFalse(reopen().currentConfig().autoEnabled)
    }

    @Test fun webDavRejectsStaleListBeforeAnyRemoteOperation(): Unit = runBlocking {
        val prefs = dev.count.ledger.backup.WebDavLocalPrefs(app, name)
        val type = dev.count.ledger.backup.WebDavClient::class.java
        val client = java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            error("Unexpected transport call: ${method.name}")
        } as dev.count.ledger.backup.WebDavClient
        val manager = dev.count.ledger.backup.WebDavBackupManager(
            app, prefs, app.backupManager, dev.count.ledger.backup.LedgerWriteGate(), client,
        )
        val revision = prefs.saveConnection("https://example.invalid", "A", "test", null).configRevision
        prefs.saveConnection("https://example.invalid", "B", "test", null)
        val file = "count-auto-20261230-120000-12345678.zip"
        listOf(
            runCatching { manager.listRemoteBackups(revision) }.exceptionOrNull(),
            runCatching { manager.downloadAndInspectRemoteBackup(file, revision) }.exceptionOrNull(),
            runCatching { manager.deleteRemoteBackup(file, revision) }.exceptionOrNull(),
        ).forEach { assertEquals("WebDAV 配置已变更，请刷新远端列表", it?.message) }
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

    @Test fun meituanBiometricPopupDoesNotBlockWalletBackfill(): Unit = runBlocking {
        repo.setPlatformAutoRecordEnabled(AutomationPlatform.MEITUAN, true)
        repo.setWeChatHistoryDetailEnabled(true)
        val pkg = AutomationPlatform.MEITUAN.primaryPackage
        val cashier = WeChatCaptureSnapshot(pkg, at + 7000L, "com.meituan.android.hybridcashier.HybridCashierActivity",
            listOf("支付成功", "¥21.20", "支付方式", "中国工商银行储蓄卡(****)", "完成"))
        val first = repo.recognition.ingestSnapshot(cashier) as IngestResult.CreatedDraft
        val popup = cashier.copy(capturedAtEpochMs = at + 8000L, checkoutAmountHintMinor = 2120L,
            lines = cashier.lines + "指纹支付已开启")
        val repeated = repo.recognition.ingestSnapshot(popup) as IngestResult.MergedDuplicate
        assertEquals(first.taskId, repeated.taskId)
        suspend fun current() = requireNotNull(AutomationDraftPayload.fromJsonOrNull(
            requireNotNull(database.recognition().taskById(first.taskId)).parsedJson))
        assertNull(current().merchant)
        assertNull(current().observedMerchant)
        val ordered = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .format(Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()))
        val detail = WeChatCaptureSnapshot(pkg, at + 31000L, "com.sankuai.eh.framework.EHContainerActivity",
            listOf("返回", "账单详情", "全部账单", "示例汤店（东门店）", "-21.20", "支付成功", "bbf-icon", "1",
                "笔返利待领取", "支付方式", "中国工商银行储蓄卡(1234)", "下单时间", ordered, "下单平台", "美团App",
                "消费场景", "外卖", "优惠推荐", "提升实名等级，保障财产安全", "交易单号", "12345678901234567890123456789012",
                "复制", "更多", "订单详情", "查看原订单", "早餐套餐", "1件", "餐具", "1件", "剩余1件商品", "常见问题",
                "更多", "在哪里可以找到全部账单？", "对该账单发起投诉"))
        for (page in listOf(detail, detail.copy(capturedAtEpochMs = at + 58000L))) {
            val result = repo.recognition.ingestSnapshot(page)
            assertTrue(result.toString(), result is IngestResult.MergedDuplicate)
            assertEquals(first.taskId, (result as IngestResult.MergedDuplicate).taskId)
        }
        assertEquals(1, repo.recognition.pendingTasks.first().size)
        assertEquals("示例汤店（东门店）", current().merchant)
        assertEquals(current().merchant, current().observedMerchant)
        assertTrue(current().note.orEmpty().contains("示例汤店"))
        assertEquals(2120L, current().amountMinor)
    }

    private fun alipayPage(vararg lines: String) = WeChatCaptureSnapshot(
        packageName = AutomationPlatform.ALIPAY.primaryPackage, capturedAtEpochMs = at,
        lines = listOf("账单详情", "全部账单", "示例餐馆") + lines,
    )

    @Test fun refundAiSeesOnlyApprovedOptionsAndCanOnlySuggestObservedAmounts() {
        val parsed = (MultiPlatformPaymentParser.parse(alipayPage(
            "4.49", "退款成功", "关联记录", "查看原账单", "红包", "+0.01", "创建时间", "2026-05-10 10:00:00",
            "退款方式", "支付宝小荷包", "剩余可用额度", "¥999.00", "退款说明", "退款金额：¥888.00",
            "商品说明", "退款-在 示例餐馆 消费扫码付款",
        )) as WeChatParseOutcome.Accepted).draft
        assertEquals(449L, parsed.amountMinor)
        val draft = AutomationDraftPayload.fromParsed("refund", parsed, 480)
        assertEquals(draft.amountOptions, AutomationDraftPayload.fromJsonOrNull(draft.toJson())?.amountOptions)
        fun prepare(p: AutomationDraftPayload, allowed: Boolean, config: AiConfig = AiConfig()) =
            AiDraft.prepare(config, AutomationPlatform.ALIPAY, p, emptyList(), emptyList(), allowAmounts = allowed)
        assertNull(prepare(draft, false))
        assertNull(prepare(draft, true, AiConfig(amounts = false)))
        val request = requireNotNull(prepare(draft, true))
        assertEquals("退款成功", request.body.getString("status"))
        assertFalse(request.body.has("type"))
        assertEquals(2, request.body.getJSONObject("amounts").length())
        assertFalse(request.body.toString().contains("999.00"))
        assertFalse(request.body.toString().contains("888.00"))
        val cash = request.body.getJSONObject("amounts").getJSONObject("1")
        val benefit = request.body.getJSONObject("amounts").getJSONObject("2")
        assertEquals("4.49", cash.getString("value"))
        assertTrue(cash.isNull("label"))
        assertEquals("退款成功", cash.getString("after"))
        assertTrue(cash.getInt("line") < benefit.getInt("line"))
        assertEquals("+0.01", benefit.getString("value"))
        assertEquals("红包", benefit.getString("label"))
        val localRefund = draft.copy(amountMinor = 1L, observedAmountMinor = 1L)
        val refundRequest = requireNotNull(prepare(localRefund, true))
        assertEquals(request.body.toString(), refundRequest.body.toString())
        val fixed = requireNotNull(refundRequest.applyTo(localRefund, """{"kind":3,"amount":1}"""))
        assertEquals(449L, fixed.amountMinor)
        assertEquals(1L, fixed.observedAmountMinor)
        val wrong = localRefund.copy(transactionType = "INCOME")
        val independent = requireNotNull(prepare(wrong, true))
        assertEquals(request.body.toString(), independent.body.toString())
        val corrected = requireNotNull(independent.applyTo(wrong, """{"kind":3,"amount":1}"""))
        assertEquals(449L, corrected.amountMinor)
        assertEquals(1L, corrected.observedAmountMinor)
        assertEquals("INCOME", corrected.transactionType)
        assertTrue(corrected.aiAmountReview.orEmpty().contains("本地 ¥0.01"))
        assertTrue(corrected.aiAmountReview.orEmpty().contains("退款"))
        assertFalse(request.body.toString().contains("支付宝小荷包"))
        assertFalse(request.body.toString().contains("2026-05-10"))
        assertNull(request.applyTo(draft, """{"kind":3,"amount":1}"""))
        for (invalid in listOf("449", "0", "-1", "1.0", "1e0", "false", "{}", "3", "2147483648")) {
            assertNull(request.applyTo(draft, """{"kind":1,"amount":$invalid}"""))
        }
        assertNull(request.applyTo(draft, """{"amount":1,"amount":2}"""))
        val ambiguous = draft.copy(amountMinor = null, observedAmountMinor = null, amountStatus = dev.count.ledger.automation.AmountExtractionStatus.AMBIGUOUS)
        val advice = requireNotNull(prepare(ambiguous, true)?.applyTo(ambiguous, """{"amount":1,"kind":3}"""))
        assertEquals(449L, advice.amountMinor)
        assertNull(requireNotNull(AutomationDraftPayload.fromJsonOrNull(advice.toJson())).observedAmountMinor)
        assertTrue(advice.aiAmountReview.orEmpty().contains("4.49"))
        assertNull(prepare(draft.copy(editedFields = setOf("amount")), true))
    }

    @Test fun rejectedMerchantIsNotLearnedWhenTheUserConfirmsWithoutAReplacement(): Unit = runBlocking {
        repo.setPlatformAutoRecordEnabled(AutomationPlatform.MEITUAN, true)
        repo.setAutomationMemoryEnabled(true)
        val account = repo.saveAccount(null, "余额", "WALLET", "100.00", "2026-05-01", null, 0)
        val category = repo.saveCategory(null, "餐饮", "EXPENSE", null, null, 0)
        val notice = "本次付款受到安全保护"
        val page = WeChatCaptureSnapshot(AutomationPlatform.MEITUAN.primaryPackage, at,
            "com.meituan.android.hybridcashier.HybridCashierActivity", listOf("支付成功", notice, "¥21.20"))
        val first = repo.recognition.ingestSnapshot(page) as IngestResult.CreatedDraft
        val config = AiConfig()
        val prepared = requireNotNull(repo.recognition.prepareAiDraft(first.taskId, config))
        requireNotNull(repo.recognition.applyAiDraft(first.taskId, config, prepared,
            """{"merchantValid":false,"category":1}""") { true })
        suspend fun task() = requireNotNull(database.recognition().taskById(first.taskId))
        val reviewed = requireNotNull(AutomationDraftPayload.fromJsonOrNull(task().parsedJson))
        assertNull(reviewed.categoryId)
        assertNull(reviewed.observedMerchantForLearning)
        repo.recognition.confirmDraft(first.taskId, task().version, reviewed.copy(accountId = account, categoryId = category))
        val saved = requireNotNull(AutomationDraftPayload.fromJsonOrNull(task().parsedJson))
        assertEquals(notice, saved.observedMerchant)
        assertNull(saved.observedMerchantForLearning)
        assertTrue(database.memoryRules().allClassificationRules().none { it.matchPattern == notice })
    }

    @Test fun merchantVerdictOnlyRejectsTheUneditedCandidateAndPreservesLocalIdentity(): Unit = runBlocking {
        repo.setPlatformAutoRecordEnabled(AutomationPlatform.MEITUAN, true)
        val account = repo.saveAccount(null, "余额", "WALLET", "100.00", "2026-05-01", null, 0)
        val category = repo.saveCategory(null, "餐饮", "EXPENSE", null, null, 0)
        val notice = "本次付款受到安全保护"
        val page = WeChatCaptureSnapshot(AutomationPlatform.MEITUAN.primaryPackage, at,
            "com.meituan.android.hybridcashier.HybridCashierActivity", listOf("支付成功", notice, "¥21.20"))
        val first = repo.recognition.ingestSnapshot(page) as IngestResult.CreatedDraft
        val config = AiConfig()
        val prepared = requireNotNull(repo.recognition.prepareAiDraft(first.taskId, config))
        val request = prepared.second
        assertEquals(notice, request.body.getString("merchant"))
        suspend fun task() = requireNotNull(database.recognition().taskById(first.taskId))
        suspend fun payload() = requireNotNull(AutomationDraftPayload.fromJsonOrNull(task().parsedJson))
        val local = payload()
        assertEquals(notice, local.merchant)
        val reject = """{"merchantValid":false}"""
        for (invalid in listOf("""{"merchantValid":true}""", """{"merchantValid":null}""",
            """{"merchantValid":"false"}""", """{"merchantValid":0}""", """{"merchantValid":false,"merchantValid":true}""",
            """{"merchant":"编造的店铺"}""")) assertNull(request.applyTo(local, invalid))
        assertNull(request.applyTo(local.copy(merchant = "新商户"), reject))
        assertNull(request.applyTo(local.copy(editedFields = setOf("merchant")), reject))
        assertEquals("我的备注", request.applyTo(local.copy(note = "我的备注", noteAutoGenerated = false), reject)?.note)
        val result = requireNotNull(repo.recognition.applyAiDraft(first.taskId, config, prepared, reject) { true })
        assertFalse(result.canQuickConfirmWith(account, category))
        assertTrue(result.focusContent().contains(notice))
        assertNull(payload().merchant)
        assertNull(payload().note)
        assertEquals(notice, payload().observedMerchant)
        assertEquals(notice, payload().aiRejectedMerchant)
        assertEquals(2120L, payload().amountMinor)
        val repeated = (MultiPlatformPaymentParser.parse(page) as WeChatParseOutcome.Accepted).draft
        val merged = payload().mergeDuplicateObservation(repeated)
        assertNull(merged.merchant)
        assertNull(merged.note)
        val enriched = merged.mergeDuplicateObservation(repeated.copy(merchant = "示例面馆", itemNames = listOf("牛肉面")))
        assertEquals("示例面馆", enriched.merchant)
        assertNull(enriched.aiRejectedMerchant)
        assertEquals("示例面馆 · 牛肉面", enriched.note)
        repo.recognition.updateDraftEdits(first.taskId, task().version, local)
        assertNull(payload().merchant)
        assertNull(payload().note)
        val changed = payload().copy(merchant = "手填店名", editedFields = setOf("merchant"))
        repo.recognition.updateDraftEdits(first.taskId, task().version, changed)
        assertNull(repo.recognition.applyAiDraft(first.taskId, config, prepared, reject) { true })
        assertEquals("手填店名", payload().merchant)
    }

    @Test fun amountDisagreementBlocksQuickConfirmationWithoutChangingLocalEvidence(): Unit = runBlocking {
        val account = repo.saveAccount(null, "余额宝", "WALLET", "100.00", "2026-05-01", null, 0)
        val category = repo.saveCategory(null, "聚餐", "EXPENSE", null, null, 0)
        repo.setPlatformAutoRecordEnabled(AutomationPlatform.ALIPAY, true)
        val created = repo.recognition.ingestSnapshot(alipayPage("-38.00", "交易成功", "订单金额", "¥40.00",
            "优惠券", "-¥2.00", "支付时间", "2026-05-10 10:00:00", "付款方式", "余额宝")) as IngestResult.CreatedDraft
        val config = AiConfig()
        val prepared = requireNotNull(repo.recognition.prepareAiDraft(created.taskId, config, allowAmounts = true))
        val request = prepared.second
        assertTrue(request.body.has("amounts") && request.body.has("newCategory"))
        val oldScope = requireNotNull(repo.recognition.prepareAiDraft(created.taskId, config))
        assertFalse(oldScope.second.body.has("amounts"))
        assertFalse(request.sameCandidates(oldScope.second))
        val current = requireNotNull(database.recognition().taskById(created.taskId))
        val local = requireNotNull(AutomationDraftPayload.fromJsonOrNull(current.parsedJson))
        val changed = local.copy(amountOptions = local.amountOptions.reversed())
        val different = requireNotNull(AiDraft.prepare(config, AutomationPlatform.ALIPAY, changed,
            database.foundation().allCategoriesList(), database.foundation().activeAccounts(), allowAmounts = true))
        assertFalse(request.sameCandidates(different))
        val mixed = listOf(dev.count.ledger.data.Category(id = 12, direction = "INCOME", name = "奖金"),
            dev.count.ledger.data.Category(id = 13, direction = "EXPENSE", name = "餐饮"))
        fun mixedRequest(p: AutomationDraftPayload) = requireNotNull(
            AiDraft.prepare(config, AutomationPlatform.ALIPAY, p, mixed, emptyList(), allowAmounts = true))
        val both = mixedRequest(local)
        assertEquals(both.body.toString(), mixedRequest(local.copy(transactionType = "INCOME", amountMinor = 200L)).body.toString())
        assertNull(both.applyTo(local, """{"category":1}"""))
        assertEquals(13L, both.applyTo(local, """{"category":2}""")?.categoryId)
        val withItems = local.copy(items = listOf(ExpenseItem("鲜榨橙汁"), ExpenseItem("牛肉面")), note = null)
        val saved = withItems.copy(amountOptions = emptyList(), note = "原备注", noteAutoGenerated = true)
        val late = mixedRequest(withItems)
        val reply = """{"amount":2,"category":2,"note":"鲜榨橙汁"}"""
        assertNull(late.applyTo(saved, reply))
        val noted = requireNotNull(late.applyTo(saved, reply, savedNoteOnly = true))
        assertTrue(noted.note.orEmpty().endsWith("鲜榨橙汁"))
        assertEquals(saved.copy(note = noted.note), noted)
        assertNull(late.applyTo(saved, """{"note":"无关商品"}""", savedNoteOnly = true))
        assertNull(request.applyTo(local, """{"amount":2,"kind":999}"""))
        assertNull(request.applyTo(local, """{"amount":2,"discount":2}"""))
        val combined = requireNotNull(request.applyTo(local, """{"amount":2,"merchantValid":false}"""))
        assertEquals(4000L, combined.amountMinor)
        assertNull(combined.merchant)
        assertTrue(combined.aiReviewNotice.orEmpty().contains("示例餐馆"))
        assertTrue(combined.aiReviewNotice.orEmpty().contains("38.00"))
        val answer = """{"amount":2,"kind":2,"discount":1}"""
        assertNull(repo.recognition.applyAiDraft(created.taskId, config, prepared, answer) { true })
        val alert = requireNotNull(repo.recognition.applyAiDraft(created.taskId, config, prepared, answer, allowAmounts = true) { true })
        assertFalse(alert.canQuickConfirmWith(account, category))
        assertFalse(alert.isSuspectedDuplicate)
        assertTrue(alert.focusContent().contains("40.00"))
        assertTrue(alert.focusContent().contains("收入"))
        assertTrue(alert.focusContent().contains("优惠"))
        val result = repo.recognition.quickConfirmDraft(created.taskId, account, category, hasCategoryOverride = true)
        assertTrue(result is dev.count.ledger.data.QuickConfirmResult.NeedsReview)
        val task = requireNotNull(database.recognition().taskById(created.taskId))
        assertEquals("NEEDS_REVIEW", task.state)
        val payload = requireNotNull(AutomationDraftPayload.fromJsonOrNull(task.parsedJson))
        assertEquals("EXPENSE", payload.transactionType)
        assertEquals(4000L, payload.amountMinor)
        assertEquals(3800L, payload.observedAmountMinor)
        assertTrue(payload.aiAmountReview.orEmpty().contains("本地 ¥38.00"))
        assertEquals(alert.aiReviewNotice, payload.aiAmountReview)
        // The editor may have opened before the AI response arrived.
        val stale = repo.recognition.updateDraftEdits(task.id, task.version, local)
        assertEquals(4000L, AutomationDraftPayload.fromJsonOrNull(stale.parsedJson)?.amountMinor)
        assertEquals(task.id, database.recognition().findLiveTasksByAmountOrOriginal("ALIPAY", "EXPENSE", 3800L).single().id)
        val edited = repo.recognition.updateDraftEdits(task.id, stale.version,
            local.copy(amountOptions = emptyList(), amountMinor = 3900L, editedFields = setOf("amount")))
        val reopened = requireNotNull(AutomationDraftPayload.fromJsonOrNull(edited.parsedJson))
        assertEquals(alert.aiReviewNotice, reopened.aiAmountReview)
        assertEquals(local.amountOptions, reopened.amountOptions)
        assertEquals(3900L, reopened.amountMinor)
        assertEquals(3800L, reopened.observedAmountMinor)
        assertNull(repo.recognition.applyAiDraft(created.taskId, config, prepared, answer, allowAmounts = true) { true })
    }

    @Test fun existingNoteConsentDoesNotAuthorizeAmounts(): Unit = runBlocking {
        var sent = 0
        val service = AiService(app, name, { repo }, { name }) { _, _, _ ->
            sent++
            """{"choices":[{"message":{"content":"{}"},"finish_reason":"stop"}]}"""
        }
        val config = AiConfig(baseUrl = "https://ai.example.invalid/v1", model = "test-model")
        service.save(config, "fixture-key-never-issued", true)
        val body = JSONObject().put("amounts", JSONObject().put("1", "账单金额 ¥4.49"))
        app.getSharedPreferences(name, 0).edit().putInt("draft_scope_v", 2).commit()
        assertTrue(service.noteEvidenceConsented(name))
        assertFalse(service.amountEvidenceConsented(name))
        assertTrue(service.state().needsNoteScopeConsent)
        assertTrue(runCatching { service.request(config, name, body) }.exceptionOrNull() is AiFailure)
        assertEquals(0, sent)
        app.getSharedPreferences(name, 0).edit().putInt("draft_scope_v", 3).commit()
        assertFalse(service.amountEvidenceConsented(name))
        assertTrue(service.state().needsNoteScopeConsent)
        service.save(config, "", true)
        assertTrue(service.amountEvidenceConsented(name))
        service.request(config, name, body)
        assertEquals(1, sent)
        service.save(config.copy(amounts = false), "", true)
        assertFalse(repo.aiConfig().amounts)
        assertFalse(service.amountEvidenceConsented(name))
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
