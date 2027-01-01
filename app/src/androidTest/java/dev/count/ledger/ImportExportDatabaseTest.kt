package dev.count.ledger

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.DraftFieldKeys
import dev.count.ledger.automation.LinkedRecognitionIdentity
import dev.count.ledger.automation.ScopedTradeId
import dev.count.ledger.automation.WeChatCaptureSnapshot
import dev.count.ledger.backup.LedgerWriteGate
import dev.count.ledger.data.BillLocation
import dev.count.ledger.data.ExpenseDraft
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.IngestResult
import dev.count.ledger.data.LedgerDatabase
import dev.count.ledger.data.OpeningConfirmation
import dev.count.ledger.data.ReceiptDraft
import dev.count.ledger.data.RecognitionIdentity
import dev.count.ledger.data.RecognitionRepository
import dev.count.ledger.data.RecognitionTask
import dev.count.ledger.data.SettlementFlags
import dev.count.ledger.data.Tag
import dev.count.ledger.data.TransactionTag
import dev.count.ledger.data.TransferDraft
import dev.count.ledger.spreadsheet.AccountResolution
import dev.count.ledger.spreadsheet.CategoryResolution
import dev.count.ledger.spreadsheet.ExportDateRange
import dev.count.ledger.spreadsheet.ExportOptions
import dev.count.ledger.spreadsheet.ImportRowKind
import dev.count.ledger.spreadsheet.ImportOperationKeys
import dev.count.ledger.spreadsheet.LedgerXlsxExporter
import dev.count.ledger.spreadsheet.RefundHandlingMode
import dev.count.ledger.spreadsheet.RefundTarget
import dev.count.ledger.spreadsheet.TableImportCommitter
import dev.count.ledger.spreadsheet.TableImportParsers
import dev.count.ledger.spreadsheet.ImportPlan
import dev.count.ledger.spreadsheet.TableImportPlanner
import dev.count.ledger.spreadsheet.XlsxCell
import dev.count.ledger.spreadsheet.XlsxReader
import dev.count.ledger.spreadsheet.XlsxSheet
import dev.count.ledger.spreadsheet.XlsxWriter
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportExportDatabaseTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dbName = "p82-import-export-${UUID.randomUUID()}.db"
    private lateinit var database: LedgerDatabase
    private lateinit var foundation: FoundationRepository
    private lateinit var workDir: File
    private val zone = ZoneId.systemDefault()

    @Before
    fun setup() = runBlocking {
        workDir = File(context.cacheDir, "p82-test-${UUID.randomUUID()}").apply { mkdirs() }
        database = LedgerDatabase.open(context, dbName)
        foundation = FoundationRepository(database)
        foundation.openLedger()
    }

    @After
    fun teardown() {
        runCatching { database.close() }
        context.deleteDatabase(dbName)
        workDir.deleteRecursively()
    }

    // These fixtures exercise identity matching, rollback and refunds after category selection.
    private suspend fun expenseCategory() = foundation.categories.first().firstOrNull {
        it.direction == "EXPENSE" && it.name == "测试支出"
    }?.id ?: foundation.saveCategory(null, "测试支出", "EXPENSE", null, null, 0)

    private fun ImportPlan.withTestCategories() = copy(rows = rows.map { row ->
        val type = row.effectiveType()
        if (row.selected && !row.isRefundRow() && type in setOf("EXPENSE", "INCOME") &&
            row.categoryResolution == CategoryResolution.Uncategorized) {
            row.copy(categoryResolution = CategoryResolution.CreateNew(type, null, "测试分类"))
        } else row
    })

    private fun assertRefundReview(result: IngestResult): IngestResult.CreatedDraft {
        assertTrue("Expected review, got $result", result is IngestResult.CreatedDraft)
        val draft = result as IngestResult.CreatedDraft
        assertTrue("Expected suspicious refund, got $draft", draft.isSuspectedDuplicate)
        assertEquals("REFUND", draft.transactionType)
        return draft
    }

    private suspend fun assertAlias(taskId: String, ns: String, kind: String, value: String) {
        val dao = database.recognition()
        assertTrue(dao.aliasesForTask(taskId).any { it.namespace == ns && it.aliasKind == kind && it.aliasValue == value })
        assertEquals(null, dao.findIdentity(ns, kind, value))
    }

    @Test
    fun exportProducesAccurateThreeSheetsWithDateRangeAsOfAndTrashSwitch() = runBlocking {
        val accWalletId = foundation.saveAccount(null, "微信零钱", "WALLET", "100.00", "2026-10-01", "wallet", 0)
        val accBankId = foundation.saveAccount(null, "招商储蓄卡", "BANK", "500.00", "2026-11-01", "bank", 1)
        val accArchivedId = foundation.saveAccount(null, "停用旧卡", "BANK", "20.00", "2026-10-01", "bank", 2)
        val archivedAcc = foundation.accounts.first().first { it.id == accArchivedId }
        foundation.setAccountArchived(archivedAcc, true)

        val foodId = foundation.saveCategory(null, "餐饮美食", "EXPENSE", null, "food", 0)
        val mealId = foundation.saveCategory(null, "三餐正餐", "EXPENSE", foodId, "food", 1)

        val oct15 = LocalDate.of(2026, 10, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val nov05 = LocalDate.of(2026, 11, 5).atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
        val nov10 = LocalDate.of(2026, 11, 10).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val offsetMin = zone.rules.getOffset(java.time.Instant.ofEpochMilli(oct15)).totalSeconds / 60

        val expOctId = foundation.ledger.saveExpense(
            ExpenseDraft("e1", accWalletId, 4000L, oct15, offsetMin, mealId, "老店", "10月消费", excludeFromStats = true, excludeFromBudget = true,
                location = BillLocation("老店", "新路", 31.2, 121.4)),
            settlements = SettlementFlags(reimbursement = true),
        )
        val tagId = database.foundation().insertTag(Tag(name = "出差"))
        database.ledger().insertTransactionTag(TransactionTag(expOctId, tagId))

        // Cross-month refund in Nov linked to Oct expense
        foundation.ledger.saveReceipt(
            ReceiptDraft("r1", "REFUND", accWalletId, 1500L, nov05, offsetMin, expenseId = expOctId, allocatedMinor = 1500L, note = "部分退款"),
        )
        foundation.ledger.saveTransfer(
            TransferDraft("tr1", accBankId, accWalletId, 10000L, nov10, offsetMin, note = "充值"),
        )
        val deletedId = foundation.ledger.saveExpense(
            ExpenseDraft("e-del", accWalletId, 9900L, nov10, offsetMin, mealId, "已删商户", "废单"),
        )
        val delTx = foundation.ledger.detail(deletedId)!!.transaction
        foundation.ledger.softDelete(deletedId, delTx.version)

        // Export Oct only (exclude trash) -> Sheet 1 has 1 tx (expOct), Sheet 2 STILL includes cross-month link (expOct in range!), Sheet 3 bank is "早于期初"
        val octFile = File(workDir, "oct.xlsx")
        val octResult = octFile.outputStream().use {
            LedgerXlsxExporter.exportLedger(
                database,
                ExportOptions(ExportDateRange.Month(YearMonth.of(2026, 10)), includeTrash = false),
                it,
            )
        }
        assertEquals(1, octResult.transactionCount)
        assertEquals(1, octResult.allocationCount)
        assertEquals(3, octResult.accountCount)

        val octSheets = XlsxReader.read(octFile)
        assertEquals(3, octSheets.size)
        val s1Row1 = octSheets[0].rows[1]
        assertEquals("支出", s1Row1[1])
        assertEquals("餐饮美食", s1Row1[2])
        assertEquals("三餐正餐", s1Row1[3])
        assertEquals("40.00", s1Row1[4])
        assertEquals("15.00", s1Row1[5])
        assertEquals("25.00", s1Row1[6])
        assertEquals("出差", s1Row1[10])
        assertEquals("老店 · 新路", s1Row1[12])
        assertEquals("老店 · 新路", TableImportParsers.parseSpreadsheetFile(octFile).rows.single().locationText)
        assertTrue(s1Row1[13].contains("待报销"))
        assertTrue(s1Row1[13].contains("不计收支"))
        assertTrue(s1Row1[13].contains("不计预算"))

        val s2Row1 = octSheets[1].rows[1]
        assertEquals("退款", s2Row1[4])
        assertEquals("15.00", s2Row1[5])
        assertTrue(s2Row1[6].contains("已生效"))
        assertTrue(s2Row1[6].contains("到账在范围外"))

        val s3Rows = octSheets[2].rows
        val bankRow = s3Rows.first { it[0] == "招商储蓄卡" }
        assertEquals("早于期初", bankRow[5])
        val walletRow = s3Rows.first { it[0] == "微信零钱" }
        assertEquals("60.00", walletRow[5]) // Oct 31 balance = 100 - 40
        val archivedRow = s3Rows.first { it[0] == "停用旧卡" }
        assertEquals("已停用", archivedRow[6])

        // Full export with trash included
        val allFile = File(workDir, "all-trash.xlsx")
        val allRes = allFile.outputStream().use {
            LedgerXlsxExporter.exportLedger(database, ExportOptions(ExportDateRange.All, includeTrash = true), it)
        }
        assertEquals(4, allRes.transactionCount)
        val allSheets = XlsxReader.read(allFile)
        assertTrue(allSheets[0].rows.any { it.getOrNull(9) == "已删商户" && it.getOrNull(13)?.contains("已删除") == true })
        val allWallet = allSheets[2].rows.first { it[0] == "微信零钱" }
        assertEquals("175.00", allWallet[5]) // 100 - 40 + 15 + 100 (deleted 99 ignored)
    }

    @Test
    fun importedBillsSupportFullEditTrashRestoreAndAllocationLifecycle() = runBlocking {
        foundation.saveAccount(null, "微信零钱", "WALLET", "200.00", "2026-11-01", "wallet", 0)
        val catId = foundation.saveCategory(null, "购物", "EXPENSE", null, "shopping", 0)

        val xlsx = File(workDir, "count-import.xlsx")
        val rows = listOf(
            LedgerXlsxExporter.TEMPLATE_HEADERS.map { XlsxCell.Text(it) },
            listOf(
                XlsxCell.Text("2026-11-10 14:00"),
                XlsxCell.Text("支出"),
                XlsxCell.Text("购物"),
                XlsxCell.Blank,
                XlsxCell.NumberLiteral("50.00"),
                XlsxCell.Text("微信零钱"),
                XlsxCell.Blank,
                XlsxCell.Text("百货店"),
                XlsxCell.Text("日用，特价"),
                XlsxCell.Blank,
                XlsxCell.Text("市区"),
                XlsxCell.Text("否"),
                XlsxCell.Text("否"),
                XlsxCell.Text("导入备注"),
            ),
        )
        xlsx.outputStream().use { XlsxWriter.write(listOf(XlsxSheet("账单明细", rows)), it) }

        val parsed = TableImportParsers.parseSpreadsheetFile(xlsx)
        val plan = TableImportPlanner.buildInitialPlan(database, parsed)
        val commitRes = TableImportCommitter.commit(database, null, plan)
        assertEquals(1, commitRes.importedCount)

        val txList = foundation.ledger.transactions.first()
        assertEquals(1, txList.size)
        val imported = txList.single()
        assertEquals("IMPORT", imported.source)
        assertEquals(catId, imported.categoryId)
        assertEquals("市区", imported.locationName)

        // Edit imported bill
        foundation.ledger.editManual(
            id = imported.id,
            expectedVersion = imported.version,
            draft = ExpenseDraft(
                operationKey = imported.operationKey,
                accountId = foundation.accounts.first().single().id,
                amount = 6000L,
                occurredAt = imported.occurredAt,
                utcOffsetMin = imported.utcOffsetMin,
                categoryId = catId,
                merchant = "新百货",
                note = "已编辑",
            ),
        )
        val edited = foundation.ledger.detail(imported.id)!!.transaction
        assertEquals(6000L, edited.settlementMinor)
        assertEquals("新百货", edited.merchant)

        // Soft delete -> appears in trash -> restore
        foundation.ledger.softDelete(edited.id, edited.version)
        val trashList = foundation.ledger.trash.first()
        assertEquals(1, trashList.size)
        assertEquals(edited.id, trashList.single().transaction.id)

        foundation.ledger.restore(edited.id, trashList.single().transaction.version)
        assertEquals(0, foundation.ledger.trash.first().size)
        val restored = foundation.ledger.detail(edited.id)!!.transaction
        assertFalse(restored.isDeleted)

        // Allocation on imported expense
        foundation.ledger.saveReceipt(
            ReceiptDraft(
                operationKey = "rec-import",
                type = "REFUND",
                accountId = foundation.accounts.first().single().id,
                amount = 2000L,
                occurredAt = edited.occurredAt + 3600_000L,
                utcOffsetMin = edited.utcOffsetMin,
                expenseId = restored.id,
                allocatedMinor = 2000L,
            ),
        )
        val afterRefund = foundation.ledger.detail(restored.id)!!.expense!!
        assertEquals(4000L, afterRefund.temporaryNetMinor)
    }

    @Test
    fun wechatAndAlipayImportHandlesNewAccountsCategoriesSchemeARefundLinkingAndIncomeMode() = runBlocking {
        val existingWalletId = foundation.saveAccount(null, "微信零钱", "WALLET", "100.00", "2026-11-10", "wallet", 0)
        // Existing DB expense to be refunded via Alipay import
        val nov12 = LocalDate.of(2026, 11, 12).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val offsetMin = zone.rules.getOffset(java.time.Instant.ofEpochMilli(nov12)).totalSeconds / 60
        val dbExpenseId = foundation.ledger.saveExpense(
            ExpenseDraft("manual-coffee", existingWalletId, 3000L, nov12, offsetMin, merchant = "瑞幸咖啡"),
        )

        val csvFile = File(workDir, "alipay-full.csv")
        val csv = """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-05 09:00:00,日用百货,超市,a,纸巾,支出,20.00,微信零钱,交易成功,ALI_EARLY_1,M1,
            2026-11-11 10:00:00,餐饮美食,麦当劳,b,汉堡,支出,40.00,招行储蓄卡(1234),交易成功,ALI_EXP_2,M2,
            2026-11-11 11:00:00,退款,麦当劳,b,退款-汉堡,不计收支,40.00,招行储蓄卡(1234),退款成功,ALI_EXP_2_R1,M2,
            2026-11-13 10:00:00,退款,瑞幸咖啡,c,退款-咖啡,不计收支,30.00,微信零钱,退款成功,ALI_REF_DB,M3,
            2026-11-14 10:00:00,退款,其他商家,d,退款-转收入,不计收支,15.00,微信零钱,退款成功,ALI_REF_INC,M4,
        """.trimIndent()
        csvFile.writeBytes(csv.toByteArray(Charset.forName("GBK")))

        val parsed = TableImportParsers.parseSpreadsheetFile(csvFile, "alipay-full.csv")
        var plan = TableImportPlanner.buildInitialPlan(database, parsed)
        plan = TableImportPlanner.createAllMissingAccounts(plan)
        plan = TableImportPlanner.createAllMissingCategories(plan)
        // Row 4 (index 4): switch refund to AS_INCOME
        plan = TableImportPlanner.updateRow(plan, 4) { it.copy(refundMode = RefundHandlingMode.AS_INCOME) }
        plan = plan.copy(addPlatformSourceTag = true)

        // Scheme A required for 微信零钱 (2026-11-05 < 2026-11-10), NOT for newly created 招行储蓄卡(1234)
        val reqs = TableImportPlanner.computeOpeningRequirements(plan, foundation.accounts.first())
        assertEquals(1, reqs.size)
        assertEquals(existingWalletId, reqs[0].account.id)

        val newOpeningAt = LocalDate.of(2026, 11, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val result = TableImportCommitter.commit(
            database = database,
            writeGate = null,
            plan = plan,
            openingConfirmations = mapOf(
                existingWalletId to OpeningConfirmation(reqs[0].account.version, newOpeningAt, 50000L),
            ),
        )
        assertEquals(5, result.importedCount)
        assertEquals(1, result.createdAccountCount)
        assertEquals(2, result.createdCategoryCount)
        assertEquals(2, result.linkedRefundCount) // ALI_EXP_2_R1 -> batch, ALI_REF_DB -> existing DB expense

        // Existing DB expense now has net 0
        assertEquals(0L, foundation.ledger.detail(dbExpenseId)!!.expense!!.temporaryNetMinor)
        // ALI_REF_INC imported as INCOME -> NOT in unallocatedReceipts!
        assertEquals(0, foundation.ledger.unallocatedReceipts.first().size)
        // Platform tag "支付宝" created
        assertTrue(foundation.tags.first().any { it.name == "支付宝" })
    }

    @Test
    fun bidirectionalDedupPreventsDuplicateBetweenAutoRecognitionAndImportAndRollsBackOnError() = runBlocking {
        val walletId = foundation.saveAccount(null, "微信零钱", "WALLET", "100.00", "2026-11-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)

        // 1. Auto-record saves trade ID WX_AUTO_1
        val now = LocalDate.of(2026, 11, 15).atTime(14, 0).atZone(zone).toInstant().toEpochMilli()
        val ingest1 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = now,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "肯德基", "-32.00", "当前状态：支付成功",
                    "支付时间：2026-11-15 14:00:00", "付款方式：零钱", "交易单号：WX_AUTO_1",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val task = foundation.recognition.observeTask(ingest1.taskId).first()!!
        val payload = dev.count.ledger.automation.AutomationDraftPayload.fromJsonOrNull(task.parsedJson)!!
            .copy(categoryId = expenseCategory(), accountId = walletId)
        foundation.recognition.confirmDraft(task.id, task.version, payload)

        // 2. Import WeChat CSV containing WX_AUTO_1 and new WX_IMP_2
        val csv = File(workDir, "wechat-dedup.csv")
        csv.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-15 14:00:00,商户消费,肯德基,鸡腿堡,支出,¥32.00,零钱,支付成功,WX_AUTO_1,M1,/
            2026-11-16 10:00:00,商户消费,蜜雪冰城,奶茶,支出,¥8.00,零钱,支付成功,WX_IMP_2,M2,/
            """.trimIndent(),
        )
        val parsed = TableImportParsers.parseSpreadsheetFile(csv)
        val plan = TableImportPlanner.buildInitialPlan(database, parsed)
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, plan.rows[0].kind)
        assertTrue(plan.rows[0].selectionLocked)
        assertEquals(ImportRowKind.NORMAL, plan.rows[1].kind)
        assertTrue(plan.rows[1].selected)

        // 3. Test GENUINE late atomic rollback AFTER account, category, tag and 1st transaction inserts fail on row 2
        val rollbackCsv = File(workDir, "late-rollback.csv")
        rollbackCsv.writeText(
            """
            时间,类型,大类,小类,金额,账户,转入账户,商户,标签
            2026-11-16 10:00,支出,临时回滚大类,,12.00,全新回滚账户,,店1,回滚标签
            2026-11-16 11:00,支出,饮食,,20.00,全新回滚账户,,店2,
            """.trimIndent(),
        )
        var rollbackPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(rollbackCsv), batchId = "b-rb")
        rollbackPlan = TableImportPlanner.createAllMissingAccounts(rollbackPlan)
        rollbackPlan = TableImportPlanner.createAllMissingCategories(rollbackPlan)
        // Corrupt row 1's categoryReference to a non-existent ID so Step A/B/E insert account + category + tx0 + tag, then Step E row 1 fails!
        rollbackPlan = TableImportPlanner.updateRow(rollbackPlan, 1) {
            it.copy(categoryResolution = CategoryResolution.Existing(999_999L, "不存在分类"))
        }
        var threw = false
        try {
            TableImportCommitter.commit(database = database, writeGate = null, plan = rollbackPlan)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        assertFalse(foundation.accounts.first().any { it.name == "全新回滚账户" })
        assertFalse(foundation.categories.first().any { it.name == "临时回滚大类" })
        assertFalse(foundation.tags.first().any { it.name == "回滚标签" })
        assertEquals(1, foundation.ledger.transactions.first().size) // Only WX_AUTO_1

        // Unmapped expenses must still be rejected before the category is selected.
        val missing = runCatching { TableImportCommitter.commit(database, null, plan) }.exceptionOrNull()
        assertTrue(missing is IllegalArgumentException && missing.message.orEmpty().contains("分类"))
        // 4. Commit valid plan (imports WX_IMP_2)
        val res = TableImportCommitter.commit(database, null, plan.withTestCategories())
        assertEquals(1, res.importedCount)

        // 5. Subsequent auto-recognition on WX_IMP_2 MUST be ignored!
        val ingest2 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = now + 86_400_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "蜜雪冰城", "-8.00", "当前状态：支付成功",
                    "支付时间：2026-11-16 10:00:00", "付款方式：零钱", "交易单号：WX_IMP_2",
                ),
            ),
        )
        assertTrue(ingest2 is IngestResult.Ignored)

        // 6. Soft-delete imported WX_IMP_2 -> re-import shows DUPLICATE_TRASH AND auto-recognition still ignores it!
        val impTx = foundation.ledger.transactions.first().first { it.merchant == "蜜雪冰城" }
        foundation.ledger.softDelete(impTx.id, impTx.version)
        val planAfterDelete = TableImportPlanner.buildInitialPlan(database, parsed)
        assertEquals(ImportRowKind.DUPLICATE_TRASH, planAfterDelete.rows[1].kind)
        assertTrue(planAfterDelete.rows[1].selectionLocked)
        val ingestWhileInTrash = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = now + 86_400_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "蜜雪冰城", "-8.00", "当前状态：支付成功",
                    "支付时间：2026-11-16 10:00:00", "付款方式：零钱", "交易单号：WX_IMP_2",
                ),
            ),
        )
        assertTrue(ingestWhileInTrash is IngestResult.Ignored)

        // 7. Reverse direction: soft-delete AUTO-RECORDED WX_AUTO_1 -> import sees DUPLICATE_TRASH; permanently delete -> re-import becomes NORMAL!
        val autoTx = foundation.ledger.transactions.first().first { it.merchant == "肯德基" || it.note == "肯德基" }
        foundation.ledger.softDelete(autoTx.id, autoTx.version)
        val planAfterAutoTrash = TableImportPlanner.buildInitialPlan(database, parsed)
        assertEquals(ImportRowKind.DUPLICATE_TRASH, planAfterAutoTrash.rows[0].kind)
        assertTrue(planAfterAutoTrash.rows[0].selectionLocked)
        // Commit attempt containing trashed auto row must also be rejected even if bypassed in memory
        val forcedPlan = planAfterAutoTrash.copy(
            rows = listOf(
                planAfterAutoTrash.rows[0].copy(
                    selected = true,
                    selectionLocked = false,
                    accountResolution = AccountResolution.Existing(walletId, "微信零钱"),
                ),
            ),
        )
        var trashCommitMsg: String? = null
        try {
            TableImportCommitter.commit(database, null, forcedPlan.withTestCategories())
        } catch (e: IllegalStateException) {
            trashCommitMsg = e.message
        }
        assertTrue(trashCommitMsg?.contains("回收站") == true)

        val autoTrashVer = foundation.ledger.trash.first().first { it.transaction.id == autoTx.id }.transaction.version
        foundation.ledger.permanentlyDelete(autoTx.id, autoTrashVer)
        val planAfterPermDelete = TableImportPlanner.buildInitialPlan(database, parsed)
        assertEquals(ImportRowKind.NORMAL, planAfterPermDelete.rows[0].kind)
        assertTrue(planAfterPermDelete.rows[0].selected)
    }

    @Test
    fun linkedImportRefundAutoClosesOpenReimbursementAndMatchesAutomationTradeId() = runBlocking {
        val walletId = foundation.saveAccount(null, "微信零钱", "WALLET", "500.00", "2026-11-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        val t0 = LocalDate.of(2026, 11, 10).atTime(10, 0, 15).atZone(zone).toInstant().toEpochMilli()
        val offsetMin = zone.rules.getOffset(Instant.ofEpochMilli(t0)).totalSeconds / 60

        // 1. Existing manual expense marked OPEN reimbursement (80.00)
        val reimbExpId = foundation.ledger.saveExpense(
            ExpenseDraft("reimb-exp", walletId, 8000L, t0, offsetMin, merchant = "出差车票"),
            settlements = SettlementFlags(reimbursement = true),
        )
        // 2. Auto-recorded expense with official ID WX_ORDER_2 (50.00)
        val ingest = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = t0 + 3_600_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "优衣库", "-50.00", "当前状态：支付成功",
                    "支付时间：2026-11-10 11:00:00", "付款方式：零钱", "交易单号：WX_PAY_2", "商户单号：WX_ORDER_2",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val task = foundation.recognition.observeTask(ingest.taskId).first()!!
        val payload = dev.count.ledger.automation.AutomationDraftPayload.fromJsonOrNull(task.parsedJson)!!
            .copy(categoryId = expenseCategory(), accountId = walletId)
        val autoExpId = foundation.recognition.confirmDraft(task.id, task.version, payload)

        // 3. WeChat CSV with full refund for 出差车票 + partial refund referencing WX_ORDER_2
        val csv = File(workDir, "reimb-and-partial.csv")
        csv.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-11 10:00:00,商户消费-退款,出差车票,火车票,收入,¥80.00,零钱,已存入零钱,WX_REF_REIMB,M_OTHER,/
            2026-11-11 12:00:00,商户消费-退款,优衣库门店,T恤,收入,¥20.00,零钱,已存入零钱,WX_REF_PART,WX_ORDER_2,/
            """.trimIndent(),
        )
        val plan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(csv))
        // Row 1 (partial refund of P6 auto-recorded expense) matched by official trade ID even with different merchant string!
        assertEquals(autoExpId, (plan.rows[1].refundTarget as? dev.count.ledger.spreadsheet.RefundTarget.ExistingExpense)?.transactionId)
        assertTrue(plan.rows[1].refundCandidates.first().exactIdentityMatch)

        val commitRes = TableImportCommitter.commit(database, null, plan)
        assertEquals(2, commitRes.linkedRefundCount)

        val detailAfter = foundation.ledger.detail(reimbExpId)!!
        assertEquals("FINAL", detailAfter.expense!!.status)
        val reimbCase = detailAfter.settlementCases.single().value
        assertEquals("CLOSED", reimbCase.status)
        assertTrue(reimbCase.autoClosed)
    }

    @Test
    fun androidRuntimeRejectsDtdAndWriteGateBlocksExportDuringRestoreAndPreservesExactSeconds() = runBlocking {
        val dtdFile = File(workDir, "dtd-android.xlsx")
        ZipOutputStream(dtdFile.outputStream()).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            add("[Content_Types].xml", "<Types/>")
            add("_rels/.rels", "<Relationships/>")
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE workbook [ <!ENTITY a "b"> ]>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheets/></workbook>""",
            )
            add("xl/_rels/workbook.xml.rels", "<Relationships/>")
        }
        val dtdError = runCatching { XlsxReader.read(dtdFile) }.exceptionOrNull()
        assertTrue(dtdError is dev.count.ledger.spreadsheet.SpreadsheetFormatException)

        // Exact seconds + non-local offset export -> re-import fidelity
        val walletId = foundation.saveAccount(null, "微信零钱", "WALLET", "100.00", "2026-10-01", "wallet", 0)
        val exactAt = Instant.parse("2026-11-15T14:25:37Z").toEpochMilli()
        foundation.ledger.saveExpense(
            ExpenseDraft("sec-op", walletId, 1234L, exactAt, -300, merchant = "纽约咖啡", timePrecision = "EXACT"),
        )
        val exported = File(workDir, "exact-tz.xlsx")
        exported.outputStream().use { LedgerXlsxExporter.exportLedger(database, ExportOptions(), it) }
        val reParsed = TableImportParsers.parseSpreadsheetFile(exported)
        assertEquals(1, reParsed.rows.size)
        assertEquals(exactAt, reParsed.rows[0].occurredAt)
        assertEquals("EXACT", reParsed.rows[0].timePrecision)

        // Export blocked under exclusive restore
        val gate = LedgerWriteGate()
        val restoreEntered = CompletableDeferred<Unit>()
        val releaseRestore = CompletableDeferred<Unit>()
        val restoreJob = async {
            gate.withExclusiveRestore {
                restoreEntered.complete(Unit)
                releaseRestore.await()
            }
        }
        restoreEntered.await()
        val gateError = runCatching {
            File(workDir, "blocked.xlsx").outputStream().use {
                LedgerXlsxExporter.exportLedger(database, ExportOptions(), it, writeGate = gate)
            }
        }.exceptionOrNull()
        assertTrue(gateError is IllegalStateException)
        releaseRestore.complete(Unit)
        restoreJob.await()
    }

    @Test
    fun writeGateBlocksImportCommitDuringExclusiveRestore() = runBlocking {
        val walletId = foundation.saveAccount(null, "微信零钱", "WALLET", "100.00", "2026-11-01", "wallet", 0)
        val csv = File(workDir, "gate.csv")
        csv.writeText(
            """
            时间,类型,金额,账户,商户
            2026-11-15 10:00,支出,10.00,微信零钱,早餐
            """.trimIndent(),
        )
        val plan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(csv))
        val gate = LedgerWriteGate()
        val restoreEntered = CompletableDeferred<Unit>()
        val releaseRestore = CompletableDeferred<Unit>()
        val restoreJob = async {
            gate.withExclusiveRestore {
                restoreEntered.complete(Unit)
                releaseRestore.await()
            }
        }
        restoreEntered.await()
        var blockedMsg: String? = null
        try {
            TableImportCommitter.commit(database, gate, plan)
        } catch (e: IllegalStateException) {
            blockedMsg = e.message
        }
        assertNotNull(blockedMsg)
        releaseRestore.complete(Unit)
        restoreJob.await()
        assertEquals(0, foundation.ledger.transactions.first().size)
    }

    @Test
    fun bidirectionalWeChatRefundDedupMatchesDistinctRefundAndTradeIdsAcrossLiveAndTrash() = runBlocking {
        val walletId = foundation.saveAccount(null, "微信零钱", "WALLET", "500.00", "2026-11-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        val t0 = LocalDate.of(2026, 11, 20).atTime(10, 0, 0).atZone(zone).toInstant().toEpochMilli()

        // Order A: P6 ingests WeChat refund detail with distinct 退款单号 & 交易单号 (>= 8 chars)
        val ingestA = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = t0,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "优衣库", "+30.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-20 10:00:00",
                    "退款单号：420000WXREF001", "交易单号：420000WXTX001", "商户单号：M_REF_A_001",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val taskA = foundation.recognition.observeTask(ingestA.taskId).first()!!
        val payloadA = dev.count.ledger.automation.AutomationDraftPayload.fromJsonOrNull(taskA.parsedJson)!!
            .copy(accountId = walletId)
        val savedAutoRefundId = foundation.recognition.confirmDraft(taskA.id, taskA.version, payloadA)

        // CSV contains 交易单号 = 420000WXTX001 -> flagged DUPLICATE_EXISTING, and after soft-delete -> DUPLICATE_TRASH
        val csvA = File(workDir, "wx-refund-order-a.csv")
        csvA.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-20 10:00:00,商户消费-退款,优衣库,外套,收入,¥30.00,零钱,已存入零钱,420000WXTX001,M_REF_A_001,/
            """.trimIndent(),
        )
        val parsedA = TableImportParsers.parseSpreadsheetFile(csvA)
        val planALive = TableImportPlanner.buildInitialPlan(database, parsedA)
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, planALive.rows.single().kind)
        assertTrue(planALive.rows.single().selectionLocked)

        val autoRefundTx = foundation.ledger.detail(savedAutoRefundId)!!.transaction
        foundation.ledger.softDelete(autoRefundTx.id, autoRefundTx.version)
        val planATrash = TableImportPlanner.buildInitialPlan(database, parsedA)
        assertEquals(ImportRowKind.DUPLICATE_TRASH, planATrash.rows.single().kind)
        assertTrue(planATrash.rows.single().selectionLocked)

        // Order B: CSV commits refund with 交易单号 = 420000WXTX002 -> P6 sees 退款单号 = 420000WXREF002 + 交易单号 = 420000WXTX002 -> review
        val csvB = File(workDir, "wx-refund-order-b.csv")
        csvB.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-21 11:00:00,商户消费-退款,瑞幸咖啡,拿铁,收入,¥18.00,零钱,已存入零钱,420000WXTX002,M_REF_B_002,/
            """.trimIndent(),
        )
        val planB = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(csvB))
        val commitB = TableImportCommitter.commit(database, null, planB)
        assertEquals(1, commitB.importedCount)

        val p6DupSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = t0 + 86_400_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "瑞幸咖啡", "+18.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-21 11:00:00",
                "退款单号：420000WXREF002", "交易单号：420000WXTX002", "商户单号：M_REF_B_002",
            ),
        )
        val dupIngestLive = foundation.recognition.ingestSnapshot(p6DupSnap)
        assertRefundReview(dupIngestLive)

        // The same dedicated refund number still belongs to the pending review after soft deletion.
        val impRefundTx = foundation.ledger.transactions.first().single { it.merchant == "瑞幸咖啡" }
        foundation.ledger.softDelete(impRefundTx.id, impRefundTx.version)
        val dupIngestTrash = foundation.recognition.ingestSnapshot(p6DupSnap)
        assertEquals((dupIngestLive as IngestResult.CreatedDraft).taskId, (dupIngestTrash as IngestResult.MergedDuplicate).taskId)
    }

    @Test
    fun mixedTransferCommitsOptimisticRefundVersionRejectsStaleAndAllowsMultiRefundBatch() = runBlocking {
        val walletId = foundation.saveAccount(null, "微信零钱", "WALLET", "500.00", "2026-11-01", "wallet", 0)
        val nov12 = LocalDate.of(2026, 11, 12).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val offsetMin = zone.rules.getOffset(Instant.ofEpochMilli(nov12)).totalSeconds / 60
        val dbExp1 = foundation.ledger.saveExpense(
            ExpenseDraft("exp-ver-1", walletId, 6000L, nov12, offsetMin, merchant = "门店甲"),
        )
        val dbExp2 = foundation.ledger.saveExpense(
            ExpenseDraft("exp-ver-2", walletId, 10000L, nov12 + 3_600_000L, offsetMin, merchant = "门店乙"),
        )

        // 1. Mixed Count transfer: unresolved asset source "新储蓄卡" + credit target "花呗" remapped to 微信零钱
        val transferCsv = File(workDir, "mixed-transfer.csv")
        transferCsv.writeText(
            """
            时间,类型,大类,小类,金额,账户,转入账户,商户
            2026-11-15 10:00,转账,,,100.00,新储蓄卡,花呗,还花呗
            """.trimIndent(),
        )
        var transferPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(transferCsv))
        transferPlan = TableImportPlanner.createAllMissingAccounts(transferPlan)
        transferPlan = TableImportPlanner.updateRow(transferPlan, 0) {
            it.copy(
                selected = true,
                targetAccountResolution = AccountResolution.Existing(walletId, "微信零钱"),
            )
        }
        val transferRes = TableImportCommitter.commit(database, null, transferPlan)
        assertEquals(1, transferRes.importedCount)
        assertEquals(1, transferRes.createdAccountCount)
        val newBank = foundation.accounts.first().single { it.name == "新储蓄卡" }
        assertEquals(-10000L, foundation.ledger.balance(newBank.id))
        assertEquals(44000L, foundation.ledger.balance(walletId))

        // 2. Stale ExistingExpense version after precheck -> commit rejects & rolls back completely
        val staleCsv = File(workDir, "stale-refund.csv")
        staleCsv.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-13 09:00:00,商户消费-退款,门店甲,商品,收入,¥60.00,零钱,已存入零钱,WX_STALE_1,M_STALE,/
            """.trimIndent(),
        )
        val stalePlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(staleCsv))
        assertEquals(dbExp1, (stalePlan.rows.single().refundTarget as dev.count.ledger.spreadsheet.RefundTarget.ExistingExpense).transactionId)
        val beforeEdit = foundation.ledger.detail(dbExp1)!!.transaction
        foundation.ledger.editManual(
            id = beforeEdit.id,
            expectedVersion = beforeEdit.version,
            draft = ExpenseDraft(
                operationKey = beforeEdit.operationKey,
                accountId = walletId,
                amount = 6500L,
                occurredAt = beforeEdit.occurredAt,
                utcOffsetMin = beforeEdit.utcOffsetMin,
                merchant = "门店甲",
                note = "预检后已改",
            ),
        )
        val staleErr = runCatching { TableImportCommitter.commit(database, null, stalePlan) }.exceptionOrNull()
        assertTrue(staleErr is IllegalStateException)
        assertFalse(foundation.ledger.transactions.first().any { it.operationKey.contains("WX_STALE_1") })

        // 3. Two partial refunds in the SAME batch targeting the SAME unchanged ExistingExpense dbExp2 both succeed!
        val multiCsv = File(workDir, "multi-partial-refund.csv")
        multiCsv.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-14 09:00:00,商户消费-退款,门店乙,部分1,收入,¥40.00,零钱,已存入零钱,WX_PART_1,M_PART,/
            2026-11-14 10:00:00,商户消费-退款,门店乙,部分2,收入,¥60.00,零钱,已存入零钱,WX_PART_2,M_PART,/
            """.trimIndent(),
        )
        var multiPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(multiCsv))
        val target2 = foundation.ledger.detail(dbExp2)!!.transaction.let {
            dev.count.ledger.spreadsheet.RefundTarget.ExistingExpense(
                transactionId = it.id,
                title = "门店乙",
                occurredAt = it.occurredAt,
                utcOffsetMin = it.utcOffsetMin,
                timePrecision = it.timePrecision,
                amountMinor = it.settlementMinor,
                version = it.version,
            )
        }
        multiPlan = TableImportPlanner.updateRow(multiPlan, 0) {
            it.copy(refundMode = RefundHandlingMode.LINK_EXPENSE, refundTarget = target2)
        }
        multiPlan = TableImportPlanner.updateRow(multiPlan, 1) {
            it.copy(refundMode = RefundHandlingMode.LINK_EXPENSE, refundTarget = target2)
        }
        val multiRes = TableImportCommitter.commit(database, null, multiPlan)
        assertEquals(2, multiRes.importedCount)
        assertEquals(2, multiRes.linkedRefundCount)
        val exp2Detail = foundation.ledger.detail(dbExp2)!!.expense!!
        assertEquals(0L, exp2Detail.temporaryNetMinor)
        assertEquals(0L, exp2Detail.finalPersonalMinor)
    }

    @Test
    fun archivedAccountCollisionPendingRefundZeroInsertAndOpenAaRoundTripScope() = runBlocking {
        val walletId = foundation.saveAccount(null, "微信零钱", "WALLET", "500.00", "2026-11-01", "wallet", 0)
        val archivedId = foundation.saveAccount(null, "旧招行卡", "BANK", "0.00", "2026-11-01", "bank", 1)
        val archivedAccount = foundation.accounts.first().single { it.id == archivedId }
        foundation.setAccountArchived(archivedAccount, true)

        // 1. Attempting to commit CreateNew colliding with archived account rejects cleanly
        val archiveCollisionCsv = File(workDir, "archived-collision.csv")
        archiveCollisionCsv.writeText(
            """
            时间,类型,金额,账户,商户
            2026-11-15 12:00,支出,15.00,新临时卡,超市
            """.trimIndent(),
        )
        var collisionPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(archiveCollisionCsv))
        collisionPlan = TableImportPlanner.updateRow(collisionPlan, 0) {
            it.copy(accountResolution = AccountResolution.CreateNew("旧招行卡", "BANK", LocalDate.of(2026, 11, 1), 0L))
        }
        val collisionErr = runCatching { TableImportCommitter.commit(database, null, collisionPlan.withTestCategories()) }.exceptionOrNull()
        assertTrue(collisionErr is IllegalArgumentException)
        assertTrue(collisionErr?.message?.contains("已停用") == true)

        // 2. Pending refund ("退款处理中") is filtered to FAILED_CLOSED and unselected; committing a batch with it writes only valid rows
        val wxPendingCsv = File(workDir, "wx-pending.csv")
        wxPendingCsv.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-15 13:00:00,商户消费,常规店,日用品,支出,¥25.00,零钱,支付成功,WX_VALID_1,M_VALID,/
            2026-11-15 14:00:00,商户消费-退款,服饰店,毛衣,收入,¥199.00,零钱,退款处理中,WX_PEND_99,M_PEND,/
            """.trimIndent(),
        )
        val wxPendingPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(wxPendingCsv))
        assertEquals(ImportRowKind.NORMAL, wxPendingPlan.rows[0].kind)
        assertTrue(wxPendingPlan.rows[0].selected)
        assertEquals(ImportRowKind.FAILED_CLOSED, wxPendingPlan.rows[1].kind)
        assertFalse(wxPendingPlan.rows[1].selected)
        val wxPendingRes = TableImportCommitter.commit(database, null, wxPendingPlan.withTestCategories())
        assertEquals(1, wxPendingRes.importedCount)
        assertFalse(foundation.ledger.transactions.first().any { it.merchant == "服饰店" })

        // 3. Export open-AA expense -> verify Sheet 1 status has 待AA -> re-import into fresh DB imports bill cleanly without inventing closed settlement case
        val tAa = LocalDate.of(2026, 11, 16).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val offsetMin = zone.rules.getOffset(Instant.ofEpochMilli(tAa)).totalSeconds / 60
        foundation.ledger.saveExpense(
            ExpenseDraft("open-aa-exp", walletId, 8000L, tAa, offsetMin, merchant = "聚餐"),
            settlements = SettlementFlags(aa = true),
        )
        val exported = File(workDir, "open-aa-export.xlsx")
        exported.outputStream().use { LedgerXlsxExporter.exportLedger(database, ExportOptions(), it) }
        val sheet1 = XlsxReader.read(exported).first { it.name == "账单明细" }
        assertTrue(sheet1.rows.any { row -> row.any { it.contains("待AA") } })

        val secondDbName = "p82-reimport-${UUID.randomUUID()}.db"
        val secondDb = LedgerDatabase.open(context, secondDbName)
        try {
            val secondFoundation = FoundationRepository(secondDb)
            secondFoundation.openLedger()
            var reimportPlan = TableImportPlanner.buildInitialPlan(secondDb, TableImportParsers.parseSpreadsheetFile(exported))
            reimportPlan = TableImportPlanner.createAllMissingAccounts(reimportPlan)
            val reimportRes = TableImportCommitter.commit(secondDb, null, reimportPlan.withTestCategories())
            assertEquals(2, reimportRes.importedCount)
            val importedTx = secondFoundation.ledger.transactions.first().single { it.merchant == "聚餐" }
            assertEquals("EXPENSE", importedTx.type)
            val detail = secondFoundation.ledger.detail(importedTx.id)!!
            assertTrue(detail.settlementCases.isEmpty())
            assertEquals("FINAL", detail.expense!!.status)
            assertEquals(8000L, detail.expense.finalPersonalMinor)
        } finally {
            secondDb.close()
            context.deleteDatabase(secondDbName)
        }
    }

    @Test
    fun partialRefundsWithDistinctRefundIdsStaySeparateAndPreserveCountRoundTripStates() = runBlocking {
        val walletId = foundation.saveAccount(null, "微信零钱", "WALLET", "500.00", "2026-11-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        val tBase = LocalDate.of(2026, 11, 22).atTime(14, 0, 0).atZone(zone).toInstant().toEpochMilli()

        // Finding #2a: Two P6 partial refunds sharing original 交易单号 420000ORIGTX01 but distinct 退款单号
        // — both same-amount/same-second AND distinct-amount cases remain two separate drafts & confirmed txs
        val snapPart1 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "优衣库", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-22 14:00:00",
                "退款单号：420000PARTREF1", "交易单号：420000ORIGTX01", "商户单号：M_PART_REF",
            ),
        )
        val snapPart2SameAmountSameSec = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 5_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "优衣库", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-22 14:00:00",
                "退款单号：420000PARTREF2", "交易单号：420000ORIGTX01", "商户单号：M_PART_REF",
            ),
        )
        val draft1 = foundation.recognition.ingestSnapshot(snapPart1) as IngestResult.CreatedDraft
        val draft2 = foundation.recognition.ingestSnapshot(snapPart2SameAmountSameSec) as IngestResult.CreatedDraft
        assertTrue(draft1.taskId != draft2.taskId)

        val task1 = foundation.recognition.observeTask(draft1.taskId).first()!!
        val task2 = foundation.recognition.observeTask(draft2.taskId).first()!!
        val txId1 = foundation.recognition.confirmDraft(
            task1.id,
            task1.version,
            dev.count.ledger.automation.AutomationDraftPayload.fromJsonOrNull(task1.parsedJson)!!.copy(accountId = walletId),
        )
        val txId2 = foundation.recognition.confirmDraft(
            task2.id,
            task2.version,
            dev.count.ledger.automation.AutomationDraftPayload.fromJsonOrNull(task2.parsedJson)!!.copy(accountId = walletId),
        )
        assertTrue(txId1 != txId2)
        assertEquals(2, foundation.ledger.transactions.first().count { it.id == txId1 || it.id == txId2 })

        // Finding #2b: CSV refund with 20.00 and 交易单号 420000ORIGTX02 does NOT cause a 30.00 P6 partial refund (退款单号 420000PARTREF3, alias 420000ORIGTX02) to be ignored
        val csvOrig = File(workDir, "wx-partial-csv.csv")
        csvOrig.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-23 09:00:00,商户消费-退款,电器城,配件1,收入,¥20.00,零钱,已存入零钱,420000ORIGTX02,M_ELEC,/
            """.trimIndent(),
        )
        val csvPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(csvOrig))
        assertEquals(1, TableImportCommitter.commit(database, null, csvPlan).importedCount)

        val snapPart3DiffAmount = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 86_400_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "电器城", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-23 10:00:00",
                "退款单号：420000PARTREF3", "交易单号：420000ORIGTX02", "商户单号：M_ELEC",
            ),
        )
        val draft3 = foundation.recognition.ingestSnapshot(snapPart3DiffAmount)
        assertTrue(draft3 is IngestResult.CreatedDraft)

        // Finding #5: preserveOpening preserves original openingMinor & exact non-local-midnight openingAt
        val zeroEntryId = foundation.saveAccount(null, "外区测试卡", "BANK", "123.45", "2026-11-01", "bank", 1)
        val shiftedOpeningAt = foundation.accounts.first().single { it.id == zeroEntryId }.openingAt - 28_800_000L
        database.openHelper.writableDatabase.execSQL(
            "UPDATE account SET opening_at = ? WHERE id = ?",
            arrayOf<Any>(shiftedOpeningAt, zeroEntryId),
        )
        val beforeRename = foundation.accounts.first().single { it.id == zeroEntryId }
        foundation.saveAccount(
            original = beforeRename,
            name = "外区测试卡-重命名",
            type = beforeRename.accountType,
            openingText = "0.00",
            openingDate = "2020-01-01",
            icon = beforeRename.iconKey,
            sort = beforeRename.sortOrder,
            preserveOpening = true,
        )
        val afterRename = foundation.accounts.first().single { it.id == zeroEntryId }
        assertEquals(12345L, afterRename.openingMinor)
        assertEquals(shiftedOpeningAt, afterRename.openingAt)

        // Finding #4 & #6: Count export/import round-trip for (a) 100.00 expense + unallocated same-merchant 100.00 refund,
        // and (b) classified receipt income whose INCOME category name contains "已删除"
        val offsetMin = zone.rules.getOffset(Instant.ofEpochMilli(tBase)).totalSeconds / 60
        foundation.ledger.saveExpense(
            ExpenseDraft("rt-exp-100", walletId, 10_000L, tBase + 10_000L, offsetMin, merchant = "百货商场"),
        )
        val unallocRefundCsv = File(workDir, "unalloc-refund.csv")
        unallocRefundCsv.writeText(
            """
            时间,类型,金额,账户,商户
            2026-11-22 14:05,退款,100.00,微信零钱,百货商场
            """.trimIndent(),
        )
        var unallocPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(unallocRefundCsv))
        unallocPlan = TableImportPlanner.updateRow(unallocPlan, 0) {
            it.copy(refundMode = RefundHandlingMode.PENDING_REFUND, refundTarget = null)
        }
        assertEquals(1, TableImportCommitter.commit(database, null, unallocPlan).importedCount)

        val compCatId = foundation.saveCategory(null, "已删除订单补偿", "INCOME", null, "other", 0)
        val compReceiptId = foundation.ledger.saveReceipt(
            ReceiptDraft("comp-receipt", "REFUND", walletId, 2000L, tBase + 20_000L, offsetMin, note = "补偿到账"),
        )
        val compReceiptTx = foundation.ledger.detail(compReceiptId)!!.transaction
        foundation.ledger.setReceiptIncome(compReceiptId, compReceiptTx.version, compCatId, 2000L)

        val rtExportFile = File(workDir, "roundtrip-refund-and-category.xlsx")
        rtExportFile.outputStream().use { LedgerXlsxExporter.exportLedger(database, ExportOptions(), it) }
        val rtSheet1 = XlsxReader.read(rtExportFile).first { it.name == "账单明细" }
        assertTrue(rtSheet1.rows.any { row -> row.any { it.contains("归类收入:已删除订单补偿 20.00") } })

        val freshDbName = "p82-rt-fresh-${UUID.randomUUID()}.db"
        val freshDb = LedgerDatabase.open(context, freshDbName)
        try {
            val freshFoundation = FoundationRepository(freshDb)
            freshFoundation.openLedger()
            var freshPlan = TableImportPlanner.buildInitialPlan(freshDb, TableImportParsers.parseSpreadsheetFile(rtExportFile))
            freshPlan = TableImportPlanner.createAllMissingAccounts(freshPlan)
            val mallRefundRow = freshPlan.rows.single { it.parsed.rawKind == ImportRowKind.REFUND && it.merchant == "百货商场" }
            assertEquals(RefundHandlingMode.PENDING_REFUND, mallRefundRow.refundMode)
            assertEquals(null, mallRefundRow.refundTarget)
            val compRefundRow = freshPlan.rows.single { it.parsed.rawKind == ImportRowKind.REFUND && it.note?.contains("补偿到账") == true }
            assertEquals(ImportRowKind.REFUND, compRefundRow.kind)
            assertTrue(compRefundRow.selected)

            val freshRes = TableImportCommitter.commit(freshDb, null, freshPlan.withTestCategories())
            assertEquals(0, freshRes.linkedRefundCount)
            val importedExp = freshFoundation.ledger.transactions.first().single { it.type == "EXPENSE" && it.merchant == "百货商场" }
            val importedExpProj = freshFoundation.ledger.detail(importedExp.id)!!.expense!!
            assertEquals(0L, importedExpProj.refundRebateMinor)
            assertEquals(10_000L, importedExpProj.temporaryNetMinor)
            assertEquals(10_000L, importedExpProj.finalPersonalMinor)
            assertTrue(freshFoundation.ledger.transactions.first().any { it.type == "REFUND" && it.note?.contains("补偿到账") == true })
        } finally {
            freshDb.close()
            context.deleteDatabase(freshDbName)
        }
    }

    @Test
    fun reverseAndSameFilePartialRefundsAndDstFallBackRoundTripPreserveMoment() = runBlocking {
        val walletId = foundation.saveAccount(null, "微信零钱", "WALLET", "500.00", "2026-10-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        val tRev = LocalDate.of(2026, 11, 24).atTime(14, 0, 0).atZone(zone).toInstant().toEpochMilli()

        // 1. Reverse order (P6 -> CSV): confirm P6 30.00 refund (primary 420000REVREF1, alias 420000REVORIG1),
        // then import WeChat CSV with 30.00 (same sec) + 20.00 (later partial) both carrying 420000REVORIG1
        val revSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tRev,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "书店", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-24 14:00:00",
                "退款单号：420000REVREF1", "交易单号：420000REVORIG1", "商户单号：M_REV_1",
            ),
        )
        val revDraft = foundation.recognition.ingestSnapshot(revSnap) as IngestResult.CreatedDraft
        val revTask = foundation.recognition.observeTask(revDraft.taskId).first()!!
        foundation.recognition.confirmDraft(
            revTask.id,
            revTask.version,
            dev.count.ledger.automation.AutomationDraftPayload.fromJsonOrNull(revTask.parsedJson)!!.copy(accountId = walletId),
        )

        val revCsv = File(workDir, "wx-reverse-partial.csv")
        revCsv.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-24 14:00:00,商户消费-退款,书店,图书1,收入,¥30.00,零钱,已存入零钱,420000REVORIG1,M_REV_1,/
            2026-11-24 14:05:00,商户消费-退款,书店,图书2,收入,¥20.00,零钱,已存入零钱,420000REVORIG1,M_REV_1,/
            """.trimIndent(),
        )
        val revPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(revCsv))
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, revPlan.rows[0].kind)
        assertTrue(revPlan.rows[0].selectionLocked)
        assertEquals(ImportRowKind.REFUND, revPlan.rows[1].kind)
        assertFalse(revPlan.rows[1].selectionLocked)
        assertTrue(revPlan.rows[1].selected)
        assertEquals(1, TableImportCommitter.commit(database, null, revPlan).importedCount)
        assertEquals(2, foundation.ledger.transactions.first().count { it.type == "REFUND" })

        // 2. Same CSV holds two partial refunds sharing 420000SAMEORIG1 -> both commit, re-import locks BOTH,
        // and P6 ignores 20.00 alias match while allowing a 3rd 15.00 partial refund
        val sameCsv = File(workDir, "wx-same-file-partials.csv")
        sameCsv.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-25 14:00:00,商户消费-退款,电器店,耳机1,收入,¥30.00,零钱,已存入零钱,420000SAMEORIG1,M_SAME_1,/
            2026-11-25 14:05:00,商户消费-退款,电器店,耳机2,收入,¥20.00,零钱,已存入零钱,420000SAMEORIG1,M_SAME_1,/
            """.trimIndent(),
        )
        val parsedSame = TableImportParsers.parseSpreadsheetFile(sameCsv)
        val samePlan1 = TableImportPlanner.buildInitialPlan(database, parsedSame)
        assertEquals(ImportRowKind.REFUND, samePlan1.rows[0].kind)
        assertEquals(ImportRowKind.REFUND, samePlan1.rows[1].kind)
        assertTrue(samePlan1.rows[0].selected && samePlan1.rows[1].selected)
        assertEquals(2, TableImportCommitter.commit(database, null, samePlan1).importedCount)

        val sameReimportPlan = TableImportPlanner.buildInitialPlan(database, parsedSame)
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, sameReimportPlan.rows[0].kind)
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, sameReimportPlan.rows[1].kind)
        assertTrue(sameReimportPlan.rows[0].selectionLocked && sameReimportPlan.rows[1].selectionLocked)

        val tSameBase = LocalDate.of(2026, 11, 25).atTime(14, 5, 0).atZone(zone).toInstant().toEpochMilli()
        val p6Dup20 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tSameBase + 5_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "电器店", "+20.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-25 14:05:00",
                "退款单号：420000SAMEREF2", "交易单号：420000SAMEORIG1", "商户单号：M_SAME_1",
            ),
        )
        assertRefundReview(foundation.recognition.ingestSnapshot(p6Dup20))

        val p6New15 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tSameBase + 300_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "电器店", "+15.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-25 14:10:00",
                "退款单号：420000SAMEREF3", "交易单号：420000SAMEORIG1", "商户单号：M_SAME_1",
            ),
        )
        assertTrue(foundation.recognition.ingestSnapshot(p6New15) is IngestResult.CreatedDraft)

        // 3. DST fall-back repeated hour (2026-11-01 01:30:00-05:00 in America/New_York) preserves exact instant on export -> parse
        val prevTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
            val dstDbName = "p82-dst-${UUID.randomUUID()}.db"
            val dstDb = LedgerDatabase.open(context, dstDbName)
            try {
                val dstFoundation = FoundationRepository(dstDb)
                dstFoundation.openLedger()
                val nyWalletId = dstFoundation.saveAccount(null, "美元卡", "BANK", "100.00", "2026-10-01", "bank", 0)
                val second130MillisUtc = Instant.parse("2026-11-01T06:30:00.123Z").toEpochMilli()
                dstFoundation.ledger.saveExpense(
                    ExpenseDraft(
                        operationKey = "dst-fallback-1",
                        accountId = nyWalletId,
                        amount = 2500L,
                        occurredAt = second130MillisUtc,
                        utcOffsetMin = -300,
                        merchant = "DST夜宵",
                        timePrecision = "EXACT",
                    ),
                )
                val dstXlsx = File(workDir, "dst-fallback.xlsx")
                dstXlsx.outputStream().use { LedgerXlsxExporter.exportLedger(dstDb, ExportOptions(), it) }
                val dstSheet1 = XlsxReader.read(dstXlsx).first { it.name == "账单明细" }
                val expRow = dstSheet1.rows.first { it.getOrNull(9) == "DST夜宵" }
                assertEquals("2026-11-01 01:30:00.123-05:00", expRow[0])

                val parsedDst = TableImportParsers.parseSpreadsheetFile(dstXlsx)
                val parsedExp = parsedDst.rows.single { it.merchant == "DST夜宵" }
                assertEquals(second130MillisUtc, parsedExp.occurredAt)
                assertEquals(-300, parsedExp.utcOffsetMin)
            } finally {
                dstDb.close()
                context.deleteDatabase(dstDbName)
            }
        } finally {
            TimeZone.setDefault(prevTz)
        }
    }

    @Test
    fun originOnlyPartialRefundsUntimedAliasP6EditsAndMixedAsIncomeBatchCommitWorkCleanly() = runBlocking {
        val walletId = foundation.saveAccount(null, "微信零钱", "WALLET", "500.00", "2026-10-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        val tBase = LocalDate.of(2026, 11, 26).atTime(14, 0, 0).atZone(zone).toInstant().toEpochMilli()

        // Finding #1a: Two WeChat P6 refunds carrying ONLY 交易单号 (NO 退款单号) with 30.00 & 20.00 -> BOTH create independent drafts & txs
        val origOnlySnap1 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "原单商户", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-26 14:00:00",
                "交易单号：420000ONLYORIG1",
            ),
        )
        val origOnlySnap2 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 60_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "原单商户", "+20.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-26 14:05:00",
                "交易单号：420000ONLYORIG1",
            ),
        )
        val d1 = foundation.recognition.ingestSnapshot(origOnlySnap1) as IngestResult.CreatedDraft
        val d2 = foundation.recognition.ingestSnapshot(origOnlySnap2) as IngestResult.CreatedDraft
        assertTrue(d1.taskId != d2.taskId)

        // Finding #1b: Confirm P6 30.00 origin-only tx (420000ONLYORIG2), then import 20.00 CSV with 420000ONLYORIG2 -> unlocked & commits
        val origOnlyP6 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 120_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "原单商户B", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-26 15:00:00",
                "交易单号：420000ONLYORIG2",
            ),
        )
        val dB = foundation.recognition.ingestSnapshot(origOnlyP6) as IngestResult.CreatedDraft
        val tB = foundation.recognition.observeTask(dB.taskId).first()!!
        foundation.recognition.confirmDraft(
            tB.id,
            tB.version,
            dev.count.ledger.automation.AutomationDraftPayload.fromJsonOrNull(tB.parsedJson)!!.copy(accountId = walletId),
        )
        val csvOrigOnly2 = File(workDir, "wx-orig-only-2.csv")
        csvOrigOnly2.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-26 15:10:00,商户消费-退款,原单商户B,商品2,收入,¥20.00,零钱,已存入零钱,420000ONLYORIG2,M_ORIG_B,/
            """.trimIndent(),
        )
        val planOrigOnly2 = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(csvOrigOnly2))
        assertEquals(ImportRowKind.REFUND, planOrigOnly2.rows.single().kind)
        assertFalse(planOrigOnly2.rows.single().selectionLocked)
        assertTrue(planOrigOnly2.rows.single().selected)
        assertEquals(1, TableImportCommitter.commit(database, null, planOrigOnly2).importedCount)

        // Finding #2: CSV imports 30.00 (14:00:00, 420000NOTIMEORIG), then P6 sees another 30.00 refund with distinct 退款单号 & NO timestamp -> CreatedDraft (NOT Ignored)
        val csvNoTime = File(workDir, "wx-notime.csv")
        csvNoTime.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-27 10:00:00,商户消费-退款,无时间商户,货1,收入,¥30.00,零钱,已存入零钱,420000NOTIMEORIG,M_NT,/
            """.trimIndent(),
        )
        assertEquals(1, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(csvNoTime))).importedCount)
        val untimedP6Snap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 172_800_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "无时间商户", "+30.00", "当前状态", "已退款",
                "退回至：零钱",
                "退款单号：420000NOTIMEREF2", "交易单号：420000NOTIMEORIG", "商户单号：M_NT",
            ),
        )
        val untimedDraft = foundation.recognition.ingestSnapshot(untimedP6Snap) as IngestResult.CreatedDraft
        val untimedPayload = dev.count.ledger.automation.AutomationDraftPayload.fromJsonOrNull(
            foundation.recognition.observeTask(untimedDraft.taskId).first()!!.parsedJson,
        )!!
        assertTrue(untimedPayload.advisoryNotice?.contains("缺少退款时间") == true)

        // Finding #3a: P6 observed 30.00 -> user edits draft to 25.00 -> importing 30.00 CSV with same alias still locks DUPLICATE_EXISTING
        val editP6Snap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 259_200_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "改额商户P6", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-28 11:00:00",
                "退款单号：420000EDITP6REF1", "交易单号：420000EDITP6ORIG",
            ),
        )
        val editP6Draft = foundation.recognition.ingestSnapshot(editP6Snap) as IngestResult.CreatedDraft
        val editP6Task = foundation.recognition.observeTask(editP6Draft.taskId).first()!!
        val editP6Payload = dev.count.ledger.automation.AutomationDraftPayload.fromJsonOrNull(editP6Task.parsedJson)!!
            .copy(accountId = walletId, amountMinor = 2500L)
        foundation.recognition.confirmDraft(editP6Task.id, editP6Task.version, editP6Payload)
        val csvAfterP6Edit = File(workDir, "wx-after-p6-edit.csv")
        csvAfterP6Edit.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-28 11:00:00,商户消费-退款,改额商户P6,货,收入,¥30.00,零钱,已存入零钱,420000EDITP6ORIG,M_E1,/
            """.trimIndent(),
        )
        val planAfterP6Edit = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(csvAfterP6Edit))
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, planAfterP6Edit.rows.single().kind)
        assertTrue(planAfterP6Edit.rows.single().selectionLocked)

        // Finding #3b: CSV imports 30.00 -> user edits saved receipt to 25.00 -> re-import CSV locks & P6 exact capture ignores
        val csvEditLedger = File(workDir, "wx-csv-edit-ledger.csv")
        csvEditLedger.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-29 12:00:00,商户消费-退款,改额商户CSV,货,收入,¥30.00,零钱,已存入零钱,420000EDITCSVORIG,M_E2,/
            """.trimIndent(),
        )
        assertEquals(1, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(csvEditLedger))).importedCount)
        val savedCsvTx = foundation.ledger.transactions.first().single { it.type == "REFUND" && it.merchant == "改额商户CSV" }
        foundation.ledger.editReceipt(
            id = savedCsvTx.id,
            expectedVersion = savedCsvTx.version,
            draft = ReceiptDraft(
                operationKey = savedCsvTx.operationKey,
                type = "REFUND",
                accountId = walletId,
                amount = 2500L,
                occurredAt = savedCsvTx.occurredAt,
                utcOffsetMin = savedCsvTx.utcOffsetMin,
                note = savedCsvTx.note,
                timePrecision = savedCsvTx.timePrecision,
            ),
        )
        val reimportAfterLedgerEdit = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(csvEditLedger))
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, reimportAfterLedgerEdit.rows.single().kind)
        assertTrue(reimportAfterLedgerEdit.rows.single().selectionLocked)

        val p6AfterLedgerEdit = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 345_600_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "改额商户CSV", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 12:00:00",
                "退款单号：420000EDITCSVREF", "交易单号：420000EDITCSVORIG",
            ),
        )
        assertRefundReview(foundation.recognition.ingestSnapshot(p6AfterLedgerEdit))

        // Finding #4: Same CSV holds 2 equal-amount equal-second refunds -> user keeps Row 0 as REFUND and re-enables Row 1 (SUSPECTED_DUPLICATE) as AS_INCOME -> commits cleanly!
        val mixedOrderCsv = File(workDir, "wx-mixed-suspected-income.csv")
        mixedOrderCsv.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-30 16:00:00,商户消费-退款,双单商店,单1,收入,¥30.00,零钱,已存入零钱,420000ORDERMIX1,M_MIX,/
            2026-11-30 16:00:00,商户消费-退款,双单商店,单2,收入,¥30.00,零钱,已存入零钱,420000ORDERMIX1,M_MIX,/
            """.trimIndent(),
        )
        var mixedPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(mixedOrderCsv))
        assertEquals(ImportRowKind.REFUND, mixedPlan.rows[0].kind)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, mixedPlan.rows[1].kind)
        assertFalse(mixedPlan.rows[1].selected)
        mixedPlan = TableImportPlanner.updateRow(mixedPlan, 1) {
            it.copy(
                selected = true,
                manualSelectionOverride = true,
                refundMode = RefundHandlingMode.AS_INCOME,
                refundTarget = null,
            )
        }
        val mixedRes = TableImportCommitter.commit(database, null, mixedPlan)
        assertEquals(2, mixedRes.importedCount)
        assertEquals(1, foundation.ledger.transactions.first().count { it.merchant == "双单商店" && it.type == "REFUND" })
        assertEquals(1, foundation.ledger.transactions.first().count { it.merchant == "双单商店" && it.type == "INCOME" })
    }

    @Test
    fun round5UntimedAliasAlipayBidirectionalSuspectedRecommitAndLegacyPrimaryId() = runBlocking {
        val wxWalletId = foundation.saveAccount(null, "微信零钱", "WALLET", "500.00", "2026-10-01", "wallet", 0)
        val aliWalletId = foundation.saveAccount(null, "余额宝", "WALLET", "500.00", "2026-10-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.ALIPAY, true)
        val tBase = LocalDate.of(2026, 11, 28).atTime(14, 0, 0).atZone(zone).toInstant().toEpochMilli()

        // Finding #1: Confirmed untimed 30.00 origin-only P6 refund MUST NOT swallow a real 30.00 partial refund with 退款单号 (inside or outside SHORT_WINDOW_MS)
        val untimedOriginSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "部分退商户", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "交易单号：420000R5UNTIMED",
            ),
        )
        val uDraft1 = foundation.recognition.ingestSnapshot(untimedOriginSnap) as IngestResult.CreatedDraft
        val uTask1 = foundation.recognition.observeTask(uDraft1.taskId).first()!!
        foundation.recognition.confirmDraft(
            uTask1.id,
            uTask1.version,
            AutomationDraftPayload.fromJsonOrNull(uTask1.parsedJson, uTask1.extractedText)!!.copy(accountId = wxWalletId),
        )

        val sameAmtPartialWithPrimary = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 10_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "部分退商户", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-28 14:05:00",
                "退款单号：420000R5PART_DED2", "交易单号：420000R5UNTIMED",
            ),
        )
        val uDraft2 = foundation.recognition.ingestSnapshot(sameAmtPartialWithPrimary) as IngestResult.CreatedDraft
        assertTrue(uDraft2.taskId != uDraft1.taskId)
        val uPayload2 = AutomationDraftPayload.fromJsonOrNull(
            foundation.recognition.observeTask(uDraft2.taskId).first()!!.parsedJson,
        )!!
        assertTrue(uPayload2.advisoryNotice?.contains("缺少可比退款时间") == true)

        // Even another untimed 30.00 capture with same origin alias after confirmation is preserved (never swallowed)
        val untimedRepeatWithinWindow = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 15_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "部分退商户", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "交易单号：420000R5UNTIMED",
            ),
        )
        assertTrue(foundation.recognition.ingestSnapshot(untimedRepeatWithinWindow) is IngestResult.CreatedDraft)

        // Finding #2: Alipay origin alias A bidirectional dedup
        // 2a: P6(A) confirmed -> CSV(A_R1 same 30.00/sec) locked, CSV(A_R2 20.00) unlocked REFUND
        val aliP6A = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.ALIPAY.primaryPackage,
            capturedAtEpochMs = tBase + 120_000L,
            rootClassName = "com.alipay.mobile.bill.detail.Mock",
            lines = listOf(
                "账单详情", "淘宝旗舰店", "+30.00", "退款成功",
                "退回余额宝", "退款时间：2026-11-28 14:00:00",
                "支付宝交易号：20261128ALIORIGA",
            ),
        )
        val aliDraftA = foundation.recognition.ingestSnapshot(aliP6A) as IngestResult.CreatedDraft
        val aliTaskA = foundation.recognition.observeTask(aliDraftA.taskId).first()!!
        foundation.recognition.confirmDraft(
            aliTaskA.id,
            aliTaskA.version,
            AutomationDraftPayload.fromJsonOrNull(aliTaskA.parsedJson, aliTaskA.extractedText)!!.copy(accountId = aliWalletId),
        )

        val aliCsvA = File(workDir, "ali-p6-to-csv.csv")
        aliCsvA.writeText(
            """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-28 14:00:00,退款,淘宝旗舰店,a,退款-上衣,不计收支,30.00,余额宝,退款成功,20261128ALIORIGA_R1,M_ALI_A,
            2026-11-28 14:06:00,退款,淘宝旗舰店,a,退款-裤子,不计收支,20.00,余额宝,退款成功,20261128ALIORIGA_R2,M_ALI_A,
            """.trimIndent(),
        )
        val aliPlanA = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(aliCsvA))
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, aliPlanA.rows[0].kind)
        assertTrue(aliPlanA.rows[0].selectionLocked)
        assertEquals(ImportRowKind.REFUND, aliPlanA.rows[1].kind)
        assertFalse(aliPlanA.rows[1].selectionLocked)
        assertEquals(1, TableImportCommitter.commit(database, null, aliPlanA).importedCount)

        // 2b: CSV(B_R1 40.00 at 15:00:00) committed -> user edits saved receipt amount -> P6(B same 40.00/15:00:00) needs review, P6(B 15.00) creates draft
        val aliCsvB = File(workDir, "ali-csv-to-p6.csv")
        aliCsvB.writeText(
            """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-28 15:00:00,退款,天猫超市,b,退款-日用品,不计收支,40.00,余额宝,退款成功,20261128ALIORIGB_R1,M_ALI_B,
            """.trimIndent(),
        )
        assertEquals(1, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(aliCsvB))).importedCount)
        val aliSavedB = foundation.ledger.transactions.first().single { it.type == "REFUND" && it.merchant == "天猫超市" }
        foundation.ledger.editReceipt(
            id = aliSavedB.id,
            expectedVersion = aliSavedB.version,
            draft = ReceiptDraft(
                operationKey = aliSavedB.operationKey,
                type = "REFUND",
                accountId = aliWalletId,
                amount = 3500L,
                occurredAt = aliSavedB.occurredAt,
                utcOffsetMin = aliSavedB.utcOffsetMin,
                note = aliSavedB.note,
                timePrecision = aliSavedB.timePrecision,
            ),
        )
        val aliP6BExact = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.ALIPAY.primaryPackage,
            capturedAtEpochMs = tBase + 3_600_000L,
            rootClassName = "com.alipay.mobile.bill.detail.Mock",
            lines = listOf(
                "账单详情", "天猫超市", "+40.00", "退款成功",
                "退回余额宝", "退款时间：2026-11-28 15:00:00",
                "支付宝交易号：20261128ALIORIGB",
            ),
        )
        assertRefundReview(foundation.recognition.ingestSnapshot(aliP6BExact))

        val aliP6BPartial = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.ALIPAY.primaryPackage,
            capturedAtEpochMs = tBase + 3_900_000L,
            rootClassName = "com.alipay.mobile.bill.detail.Mock",
            lines = listOf(
                "账单详情", "天猫超市", "+15.00", "退款成功",
                "退回余额宝", "退款时间：2026-11-28 15:05:00",
                "支付宝交易号：20261128ALIORIGB",
            ),
        )
        assertTrue(foundation.recognition.ingestSnapshot(aliP6BPartial) is IngestResult.CreatedDraft)

        // Finding #3: Precheck with manually-enabled SUSPECTED_DUPLICATE row commits once, then re-committing exact same ImportPlan throws
        val dupRecommitCsv = File(workDir, "wx-suspected-recommit.csv")
        dupRecommitCsv.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-28 17:00:00,商户消费-退款,重提交店,商品A,收入,¥25.00,零钱,已存入零钱,420000RECOMMIT1,M_REC,/
            2026-11-28 17:00:00,商户消费-退款,重提交店,商品B,收入,¥25.00,零钱,已存入零钱,420000RECOMMIT1,M_REC,/
            """.trimIndent(),
        )
        var recommitPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(dupRecommitCsv))
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, recommitPlan.rows[1].kind)
        recommitPlan = TableImportPlanner.updateRow(recommitPlan, 0) {
            it.copy(selected = false, refundMode = RefundHandlingMode.SKIP, manualSelectionOverride = true)
        }
        recommitPlan = TableImportPlanner.updateRow(recommitPlan, 1) {
            it.copy(selected = true, manualSelectionOverride = true)
        }
        assertEquals(1, TableImportCommitter.commit(database, null, recommitPlan).importedCount)
        val countBeforeSecondCommit = foundation.ledger.transactions.first().count { it.merchant == "重提交店" }
        assertEquals(1, countBeforeSecondCommit)

        var threwSecondCommit = false
        try {
            TableImportCommitter.commit(database, null, recommitPlan)
        } catch (_: IllegalStateException) {
            threwSecondCommit = true
        }
        assertTrue(threwSecondCommit)
        assertEquals(1, foundation.ledger.transactions.first().count { it.merchant == "重提交店" })

        // Finding #4 (real P8.1):
        // 4a: Legacy P8.1 saved task whose 退款单号 was within the 8 persisted lines (identical evidence_lines & extracted_text) recovers primary flag across softDelete -> restore
        val legTxId = foundation.ledger.saveReceipt(
            ReceiptDraft("legacy-op-p81", "REFUND", wxWalletId, 3000L, tBase + 7_200_000L, 480, note = "老版本商户"),
        )
        val legEvidenceWithin8 = dev.count.ledger.automation.WeChatPaymentParser.buildEvidenceLines(
            listOf("账单详情", "老版本商户", "+30.00", "已退款", "退款时间：2026-11-28 16:00:00", "退款单号：420000LEG_DB_REF1"),
        )
        val legWithin8Json = """{"format_version":1,"operation_key":"legacy-op-p81","transaction_type":"REFUND","amount_minor":3000,"amount_status":"EXACT","occurred_at":${tBase + 7_200_000L},"utc_offset_min":480,"time_evidenced":true,"trade_id":"420000LEG_DB_REF1","evidence_lines":[${legEvidenceWithin8.joinToString(",") { "\"$it\"" }}]}"""
        val legacyTaskId = "legacy-task-${UUID.randomUUID()}"
        database.recognition().insertTask(
            RecognitionTask(
                id = legacyTaskId,
                sourcePackage = AutomationPlatform.WECHAT.primaryPackage,
                pageType = "HISTORY_DETAIL",
                state = RecognitionRepository.STATE_SAVED,
                captureAt = tBase + 7_200_000L,
                extractedText = legEvidenceWithin8.joinToString("\n"),
                parsedJson = legWithin8Json,
                savedTransactionId = legTxId,
                baseTransactionVersion = 1L,
                createdAt = tBase + 7_200_000L,
                updatedAt = tBase + 7_200_000L,
            ),
        )
        database.recognition().insertIdentity(
            RecognitionIdentity(
                namespace = "WECHAT",
                identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                identityValue = "420000LEG_DB_REF1",
                taskId = legacyTaskId,
                transactionId = legTxId,
            ),
        )
        // Soft-delete & restore must NOT downgrade primary flag to false
        val legVersionBeforeDelete = foundation.ledger.detail(legTxId)!!.transaction.version
        foundation.ledger.softDelete(legTxId, legVersionBeforeDelete)
        val legVersionDeleted = database.ledger().originalTransaction(legTxId)!!.checked().version
        foundation.ledger.restore(legTxId, legVersionDeleted)

        val legCsv = File(workDir, "wx-legacy-primary-check.csv")
        legCsv.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-28 18:00:00,商户消费-退款,老版本商户,书,收入,¥30.00,零钱,已存入零钱,420000LEG_DB_REF1,M_LEG,/
            """.trimIndent(),
        )
        val legPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(legCsv))
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, legPlan.rows.single().kind)
        assertTrue(legPlan.rows.single().selectionLocked)

        // 4b: Real P8.1 8-line truncated task (line 9 退款单号 absent in BOTH evidence_lines & extracted_text) -> indeterminate:
        // exact (amount, <=60s) locks DUPLICATE_EXISTING/TRASH, mismatch routes to SUSPECTED_DUPLICATE even after softDelete!
        val truncTxId = foundation.ledger.saveReceipt(
            ReceiptDraft("legacy-op-p81-trunc", "REFUND", wxWalletId, 3000L, tBase + 7_200_000L, 480, note = "截断老商户"),
        )
        val trunc8Lines = dev.count.ledger.automation.WeChatPaymentParser.buildEvidenceLines(
            listOf(
                "账单详情", "截断老商户", "+30.00", "当前状态", "已退款",
                "退款时间：2026-11-28 16:00:00", "退回至：零钱", "商品：精装书",
                "退款单号：420000LEG_TRUNC9",
            ),
        )
        val truncJson = """{"format_version":1,"operation_key":"legacy-op-p81-trunc","transaction_type":"REFUND","amount_minor":3000,"amount_status":"EXACT","occurred_at":${tBase + 7_200_000L},"utc_offset_min":480,"time_evidenced":true,"trade_id":"420000LEG_TRUNC9","evidence_lines":[${trunc8Lines.joinToString(",") { "\"$it\"" }}]}"""
        val truncTaskId = "legacy-trunc-${UUID.randomUUID()}"
        database.recognition().insertTask(
            RecognitionTask(
                id = truncTaskId,
                sourcePackage = AutomationPlatform.WECHAT.primaryPackage,
                pageType = "HISTORY_DETAIL",
                state = RecognitionRepository.STATE_SAVED,
                captureAt = tBase + 7_200_000L,
                extractedText = trunc8Lines.joinToString("\n"),
                parsedJson = truncJson,
                savedTransactionId = truncTxId,
                baseTransactionVersion = 1L,
                createdAt = tBase + 7_200_000L,
                updatedAt = tBase + 7_200_000L,
            ),
        )
        database.recognition().insertIdentity(
            RecognitionIdentity(
                namespace = "WECHAT",
                identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                identityValue = "420000LEG_TRUNC9",
                taskId = truncTaskId,
                transactionId = truncTxId,
            ),
        )
        foundation.ledger.softDelete(truncTxId, foundation.ledger.detail(truncTxId)!!.transaction.version)
        val truncCsv = File(workDir, "wx-legacy-trunc-check.csv")
        truncCsv.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-28 16:00:00,商户消费-退款,截断老商户,书1,收入,¥30.00,零钱,已存入零钱,420000LEG_TRUNC9,M_TR1,/
            2026-11-28 18:00:00,商户消费-退款,截断老商户,书2,收入,¥30.00,零钱,已存入零钱,420000LEG_TRUNC9,M_TR2,/
            """.trimIndent(),
        )
        val truncPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(truncCsv))
        assertEquals(ImportRowKind.DUPLICATE_TRASH, truncPlan.rows[0].kind)
        assertTrue(truncPlan.rows[0].selectionLocked)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, truncPlan.rows[1].kind)
        assertFalse(truncPlan.rows[1].selected)

        // Round 6 Finding #2: Confirmed origin-alias A -> merges R1+A (promotes primary in SAVED task JSON) -> later R2+A (+40s) MUST NOT merge!
        val originASnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "晋级店", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-28 14:00:00",
                "交易单号：420000PROM_A",
            ),
        )
        val draftA = foundation.recognition.ingestSnapshot(originASnap) as IngestResult.CreatedDraft
        val taskA = foundation.recognition.observeTask(draftA.taskId).first()!!
        foundation.recognition.confirmDraft(
            taskA.id,
            taskA.version,
            AutomationDraftPayload.fromJsonOrNull(taskA.parsedJson, taskA.extractedText)!!.copy(accountId = wxWalletId),
        )
        val snapR1 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 5_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "晋级店", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-28 14:00:00",
                "退款单号：420000PROM_R1", "交易单号：420000PROM_A",
            ),
        )
        val mergeR1 = foundation.recognition.ingestSnapshot(snapR1) as IngestResult.MergedDuplicate
        assertEquals(draftA.taskId, mergeR1.taskId)
        val promotedPayload = AutomationDraftPayload.fromJsonOrNull(
            database.recognition().taskById(draftA.taskId)!!.parsedJson,
        )!!
        assertEquals("420000PROM_R1", promotedPayload.tradeId)
        assertTrue(promotedPayload.tradeIdIsPrimaryRefundId)

        val snapR2 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 50_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "晋级店", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-28 14:00:40",
                "退款单号：420000PROM_R2", "交易单号：420000PROM_A",
            ),
        )
        val draftR2 = foundation.recognition.ingestSnapshot(snapR2) as IngestResult.CreatedDraft
        assertTrue(draftR2.taskId != draftA.taskId)

        // Round 6 Finding #3: Refunds showing only 支付时间 leave timeEvidenced=false and MUST NOT swallow subsequent R2 with same 支付时间
        val payTimeOnlySnap1 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 100_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "原支付时间店", "+30.00", "当前状态", "已退款",
                "退款完成", "支付时间：2026-11-28 10:00:00", "退回至：零钱",
                "交易单号：420000PAYTIME_A",
            ),
        )
        val ptDraft1 = foundation.recognition.ingestSnapshot(payTimeOnlySnap1) as IngestResult.CreatedDraft
        val ptTask1 = foundation.recognition.observeTask(ptDraft1.taskId).first()!!
        val ptPayload1 = AutomationDraftPayload.fromJsonOrNull(ptTask1.parsedJson, ptTask1.extractedText)!!
        assertFalse(ptPayload1.timeEvidenced)
        foundation.recognition.confirmDraft(ptTask1.id, ptTask1.version, ptPayload1.copy(accountId = wxWalletId))

        val payTimeOnlySnap2 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 200_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "原支付时间店", "+30.00", "当前状态", "已退款",
                "退款完成", "支付时间：2026-11-28 10:00:00", "退回至：零钱",
                "退款单号：420000PAYTIME_R2", "交易单号：420000PAYTIME_A",
            ),
        )
        val ptDraft2 = foundation.recognition.ingestSnapshot(payTimeOnlySnap2) as IngestResult.CreatedDraft
        assertTrue(ptDraft2.taskId != ptDraft1.taskId)

        // Round 6 Finding #4: Same-file Alipay A + A_R1 on clean account selects ONLY 1 row (+30.00, not +60.00),
        // forced bypass commit throws IllegalStateException, while A_R1 + A_R2 commits both!
        val aliDupAcctId = foundation.saveAccount(null, "支付宝同批测", "WALLET", "100.00", "2026-10-01", "wallet", 0)
        val sameBatchAliCsv = File(workDir, "ali-same-file-alias.csv")
        sameBatchAliCsv.writeText(
            """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-29 10:00:00,退款,同批店,a,退款1,不计收支,30.00,支付宝同批测,退款成功,20261129ALI_DUPBATCH,M_BA,
            2026-11-29 10:00:00,退款,同批店,a,退款2,不计收支,30.00,支付宝同批测,退款成功,20261129ALI_DUPBATCH_R1,M_BA,
            """.trimIndent(),
        )
        val sameBatchAliPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(sameBatchAliCsv))
        assertEquals(ImportRowKind.REFUND, sameBatchAliPlan.rows[0].kind)
        assertTrue(sameBatchAliPlan.rows[0].selected)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, sameBatchAliPlan.rows[1].kind)
        assertFalse(sameBatchAliPlan.rows[1].selected)
        assertEquals(1, TableImportCommitter.commit(database, null, sameBatchAliPlan).importedCount)
        assertEquals(13_000L, foundation.ledger.balance(aliDupAcctId, Long.MAX_VALUE))

        val forcedAliasPlan = sameBatchAliPlan.copy(
            rows = listOf(
                sameBatchAliPlan.rows[0].copy(
                    parsed = sameBatchAliPlan.rows[0].parsed.copy(officialTradeId = "20261129ALI_FORCE"),
                    kind = ImportRowKind.REFUND,
                    selected = true,
                ),
                sameBatchAliPlan.rows[1].copy(
                    parsed = sameBatchAliPlan.rows[1].parsed.copy(officialTradeId = "20261129ALI_FORCE_R1"),
                    kind = ImportRowKind.REFUND,
                    selected = true,
                ),
            ),
        )
        var threwBatchAlias = false
        try {
            TableImportCommitter.commit(database, null, forcedAliasPlan)
        } catch (_: IllegalStateException) {
            threwBatchAlias = true
        }
        assertTrue(threwBatchAlias)

        val siblingSameSecAliCsv = File(workDir, "ali-same-sec-r1-r2.csv")
        siblingSameSecAliCsv.writeText(
            """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-29 11:00:00,退款,拆单店,b,部分1,不计收支,30.00,支付宝同批测,退款成功,20261129ALI_SIB_R1,M_SIB,
            2026-11-29 11:00:00,退款,拆单店,b,部分2,不计收支,30.00,支付宝同批测,退款成功,20261129ALI_SIB_R2,M_SIB,
            """.trimIndent(),
        )
        val siblingSameSecPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(siblingSameSecAliCsv))
        assertTrue(siblingSameSecPlan.rows.all { it.kind == ImportRowKind.REFUND && it.selected })
        assertEquals(2, TableImportCommitter.commit(database, null, siblingSameSecPlan).importedCount)
    }

    @Test
    fun round7ReenabledAlipayAliasMismatchFallbackAliasesLegacyTimeAndUsdXlsx() = runBlocking {
        val aliWalletId = foundation.saveAccount(null, "支付宝R7测", "WALLET", "100.00", "2026-10-01", "wallet", 0)
        val wxWalletId = foundation.saveAccount(null, "微信R7零钱", "WALLET", "100.00", "2026-10-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.ALIPAY, true)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        val tBase = LocalDate.of(2026, 11, 29).atTime(15, 0, 0).atZone(zone).toInstant().toEpochMilli()

        // 1. Finding #1: Re-checking real SUSPECTED_DUPLICATE A_R1 alongside A (without mutating kind) blocks commit with IllegalStateException
        val batchCsv = File(workDir, "ali-r7-batch-suspected.csv")
        batchCsv.writeText(
            """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-29 12:00:00,退款,复选店,a,退款A,不计收支,30.00,支付宝R7测,退款成功,20261129ALI_R7A,M_R7A,
            2026-11-29 12:00:00,退款,复选店,a,退款R1,不计收支,30.00,支付宝R7测,退款成功,20261129ALI_R7A_R1,M_R7A,
            """.trimIndent(),
        )
        val batchPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(batchCsv))
        assertEquals(ImportRowKind.REFUND, batchPlan.rows[0].kind)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, batchPlan.rows[1].kind)
        assertFalse(batchPlan.rows[1].selected)

        val recheckedSuspectedPlan = TableImportPlanner.updateRow(batchPlan, 1) {
            it.copy(selected = true, manualSelectionOverride = true)
        }
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, recheckedSuspectedPlan.rows[1].kind)
        assertTrue(TableImportPlanner.computeValidationBlockers(recheckedSuspectedPlan, foundation.accounts.first()).isNotEmpty())
        var threwReenabledAlias = false
        try {
            TableImportCommitter.commit(database, null, recheckedSuspectedPlan)
        } catch (_: IllegalStateException) {
            threwReenabledAlias = true
        }
        assertTrue(threwReenabledAlias)
        assertEquals(10_000L, foundation.ledger.balance(aliWalletId, Long.MAX_VALUE))

        // Keeping only re-checked SUSPECTED_DUPLICATE A_R1 succeeds cleanly (+30.00)
        val keepOnlyR1Plan = TableImportPlanner.updateRow(recheckedSuspectedPlan, 0) {
            it.copy(selected = false, refundMode = RefundHandlingMode.SKIP, manualSelectionOverride = true)
        }
        assertEquals(1, TableImportCommitter.commit(database, null, keepOnlyR1Plan).importedCount)
        assertEquals(13_000L, foundation.ledger.balance(aliWalletId, Long.MAX_VALUE))

        // Reverse order (R1 first, A second) + re-checked SUSPECTED_DUPLICATE Row 1 also throws IllegalStateException
        val reverseBatchCsv = File(workDir, "ali-r7-reverse-batch.csv")
        reverseBatchCsv.writeText(
            """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-29 12:30:00,退款,反序店,a,退款R1,不计收支,30.00,支付宝R7测,退款成功,20261129ALI_R7REV_R1,M_R7REV,
            2026-11-29 12:30:00,退款,反序店,a,退款A,不计收支,30.00,支付宝R7测,退款成功,20261129ALI_R7REV,M_R7REV,
            """.trimIndent(),
        )
        val reversePlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(reverseBatchCsv))
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, reversePlan.rows[1].kind)
        val recheckedReverse = TableImportPlanner.updateRow(reversePlan, 1) {
            it.copy(selected = true, manualSelectionOverride = true)
        }
        var threwReverse = false
        try {
            TableImportCommitter.commit(database, null, recheckedReverse)
        } catch (_: IllegalStateException) {
            threwReverse = true
        }
        assertTrue(threwReverse)
        assertEquals(13_000L, foundation.ledger.balance(aliWalletId, Long.MAX_VALUE))

        // Sibling R1 + R2 still commit together (+60.00)
        val siblingCsv = File(workDir, "ali-r7-siblings.csv")
        siblingCsv.writeText(
            """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-29 13:00:00,退款,双子店,b,部分1,不计收支,30.00,支付宝R7测,退款成功,20261129ALI_R7SIB_R1,M_SIB7,
            2026-11-29 13:00:00,退款,双子店,b,部分2,不计收支,30.00,支付宝R7测,退款成功,20261129ALI_R7SIB_R2,M_SIB7,
            """.trimIndent(),
        )
        assertEquals(2, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(siblingCsv))).importedCount)
        assertEquals(19_000L, foundation.ledger.balance(aliWalletId, Long.MAX_VALUE))

        // 2. Finding #2: Alipay CSV A_R1 committed -> P6 captures dedicated non-underscore 退款单号 20261129REFUND2 + 支付宝交易号 A (+40s) -> CreatedDraft (not Ignored)
        val aliFmtCsv = File(workDir, "ali-r7-fmt-csv.csv")
        aliFmtCsv.writeText(
            """
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2026-11-29 15:00:00,退款,独立退店,c,退款-商品1,不计收支,40.00,支付宝R7测,退款成功,20261129ALI_FMT_R1,M_FMT,
            """.trimIndent(),
        )
        assertEquals(1, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(aliFmtCsv))).importedCount)

        val p6DedicatedNonUnderscore = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.ALIPAY.primaryPackage,
            capturedAtEpochMs = tBase + 45_000L,
            rootClassName = "com.alipay.mobile.bill.detail.Mock",
            lines = listOf(
                "账单详情", "独立退店", "+40.00", "退款成功",
                "退回余额宝", "退款时间：2026-11-29 15:00:40",
                "退款单号：20261129REFUND2", "支付宝交易号：20261129ALI_FMT",
            ),
        )
        val fmtDraft = foundation.recognition.ingestSnapshot(p6DedicatedNonUnderscore) as IngestResult.CreatedDraft
        val fmtPayload = AutomationDraftPayload.fromJsonOrNull(
            foundation.recognition.observeTask(fmtDraft.taskId).first()!!.parsedJson,
        )!!
        assertEquals("20261129REFUND2", fmtPayload.tradeId)
        assertTrue(fmtPayload.advisoryNotice?.contains("退款单号格式不同") == true)

        // 3. Finding #3: WeChat fallback alias 商户单号 merges & promotes when 退款单号 arrives, and works in reverse order too
        val fbSnap1 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 4_800_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "回退别名店", "+50.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 16:20:00",
                "商户单号：M_R7_FB1",
            ),
        )
        val fbDraft1 = foundation.recognition.ingestSnapshot(fbSnap1) as IngestResult.CreatedDraft
        val fbSnap2 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 4_805_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "回退别名店", "+50.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 16:20:00",
                "退款单号：420000R7_FB1", "商户单号：M_R7_FB1",
            ),
        )
        val fbMerged = foundation.recognition.ingestSnapshot(fbSnap2) as IngestResult.MergedDuplicate
        assertEquals(fbDraft1.taskId, fbMerged.taskId)
        val fbPromoted = AutomationDraftPayload.fromJsonOrNull(
            foundation.recognition.observeTask(fbDraft1.taskId).first()!!.parsedJson,
        )!!
        assertEquals("420000R7_FB1", fbPromoted.tradeId)
        assertTrue(fbPromoted.tradeIdIsPrimaryRefundId)

        val fbSnap3 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 4_830_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "回退别名店", "+50.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 16:20:30",
                "退款单号：420000R7_FB2", "商户单号：M_R7_FB1",
            ),
        )
        val fbDraft2 = foundation.recognition.ingestSnapshot(fbSnap3) as IngestResult.CreatedDraft
        assertTrue(fbDraft2.taskId != fbDraft1.taskId)

        // Reverse order: 退款单号 + 商户单号 confirmed -> later bare 商户单号 at same second merges cleanly
        val revFbSnap1 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 7_200_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "反序别名店", "+50.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 17:00:00",
                "退款单号：420000R7_REV1", "商户单号：M_R7_REV1",
            ),
        )
        val revFbDraft = foundation.recognition.ingestSnapshot(revFbSnap1) as IngestResult.CreatedDraft
        val revFbTask = foundation.recognition.observeTask(revFbDraft.taskId).first()!!
        foundation.recognition.confirmDraft(
            revFbTask.id,
            revFbTask.version,
            AutomationDraftPayload.fromJsonOrNull(revFbTask.parsedJson, revFbTask.extractedText)!!.copy(accountId = wxWalletId),
        )
        val revFbSnap2 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 7_205_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "反序别名店", "+50.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 17:00:00",
                "商户单号：M_R7_REV1",
            ),
        )
        val revFbMerged = foundation.recognition.ingestSnapshot(revFbSnap2) as IngestResult.MergedDuplicate
        assertEquals(revFbDraft.taskId, revFbMerged.taskId)
        assertEquals(RecognitionRepository.STATE_SAVED, revFbMerged.existingState)

        // 4. Finding #4: 原订单完成时间 leaves timeEvidenced=false, and legacy P8.1 time_evidenced=true from 支付时间 routes CSV to SUSPECTED_DUPLICATE
        val origDoneSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 8_000_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "原完成时间店", "+30.00", "当前状态", "已退款",
                "退款完成", "原订单完成时间：2026-11-28 10:00:00",
                "退回至：零钱", "交易单号：420000R7_ORIGDONE",
            ),
        )
        val origDoneDraft = foundation.recognition.ingestSnapshot(origDoneSnap) as IngestResult.CreatedDraft
        val origDonePayload = AutomationDraftPayload.fromJsonOrNull(
            foundation.recognition.observeTask(origDoneDraft.taskId).first()!!.parsedJson,
        )!!
        assertFalse(origDonePayload.timeEvidenced)

        val legPayTimeMs = LocalDate.of(2026, 11, 28).atTime(10, 0, 0).atZone(zone).toInstant().toEpochMilli()
        val legPtTxId = foundation.ledger.saveReceipt(
            ReceiptDraft("legacy-r7-pt-op", "REFUND", wxWalletId, 3000L, legPayTimeMs, 480, note = "老支付时间店"),
        )
        val legPtEvidence = listOf("账单详情", "老支付时间店", "+30.00", "已退款", "支付时间：2026-11-28 10:00:00", "交易单号：420000LEG_R7PT1")
        val legPtJson = """{"format_version":1,"operation_key":"legacy-r7-pt-op","transaction_type":"REFUND","amount_minor":3000,"amount_status":"EXACT","occurred_at":$legPayTimeMs,"utc_offset_min":480,"time_evidenced":true,"trade_id":"420000LEG_R7PT1","evidence_lines":[${legPtEvidence.joinToString(",") { "\"$it\"" }}]}"""
        val legPtTaskId = "legacy-r7-pt-${UUID.randomUUID()}"
        database.recognition().insertTask(
            RecognitionTask(
                id = legPtTaskId,
                sourcePackage = AutomationPlatform.WECHAT.primaryPackage,
                pageType = "HISTORY_DETAIL",
                state = RecognitionRepository.STATE_SAVED,
                captureAt = legPayTimeMs,
                extractedText = legPtEvidence.joinToString("\n"),
                parsedJson = legPtJson,
                savedTransactionId = legPtTxId,
                baseTransactionVersion = 1L,
                createdAt = legPayTimeMs,
                updatedAt = legPayTimeMs,
            ),
        )
        database.recognition().insertIdentity(
            RecognitionIdentity(
                namespace = "WECHAT",
                identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                identityValue = "420000LEG_R7PT1",
                taskId = legPtTaskId,
                transactionId = legPtTxId,
            ),
        )
        val legPtCsv = File(workDir, "wx-r7-leg-pt.csv")
        legPtCsv.writeText(
            """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2026-11-28 10:00:30,商户消费-退款,老支付时间店,商品,收入,¥30.00,微信R7零钱,已存入零钱,420000LEG_R7PT1,M_R7PT,/
            """.trimIndent(),
        )
        val legPtPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(legPtCsv))
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, legPtPlan.rows.single().kind)
        assertFalse(legPtPlan.rows.single().selected)

        // New P6 refund hitting the same 10:00:30 window is also preserved as CreatedDraft (never swallowed by legacy 支付时间)
        val p6NearLegacyPt = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = legPayTimeMs + 30_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "老支付时间店", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-28 10:00:30",
                "退款单号：420000LEG_R7_NEW2", "交易单号：420000LEG_R7PT1",
            ),
        )
        assertTrue(foundation.recognition.ingestSnapshot(p6NearLegacyPt) is IngestResult.CreatedDraft)

        // 5. Finding #5: Count XLSX numeric cell styled with explicit USD blocks import precheck as PARSE_ERROR
        val usdXlsx = File(workDir, "count-r7-usd.xlsx")
        ZipOutputStream(usdXlsx.outputStream()).use { zip ->
            fun add(entry: String, xml: String) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="账单明细" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="1">
                    <numFmt numFmtId="164" formatCode="&quot;USD &quot;#,##0.00"/>
                  </numFmts>
                  <cellXfs count="2">
                    <xf numFmtId="0"/>
                    <xf numFmtId="164" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="inlineStr"><is><t>时间</t></is></c>
                      <c r="B1" t="inlineStr"><is><t>类型</t></is></c>
                      <c r="C1" t="inlineStr"><is><t>金额</t></is></c>
                      <c r="D1" t="inlineStr"><is><t>账户</t></is></c>
                    </row>
                    <row r="2">
                      <c r="A2" t="inlineStr"><is><t>2026-11-29 18:00</t></is></c>
                      <c r="B2" t="inlineStr"><is><t>支出</t></is></c>
                      <c r="C2" s="1"><v>12.34</v></c>
                      <c r="D2" t="inlineStr"><is><t>微信R7零钱</t></is></c>
                    </row>
                  </sheetData>
                </worksheet>""",
            )
        }
        val usdPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(usdXlsx))
        assertEquals(ImportRowKind.PARSE_ERROR, usdPlan.rows.single().kind)
        assertFalse(usdPlan.rows.single().selected)
        assertTrue(usdPlan.rows.single().selectionLocked)
        assertTrue(usdPlan.rows.single().statusReason?.contains("非人民币") == true)
    }

    @Test
    fun round8SharedAliasSecondPartialMissingAmountDefaultStyleExportAndIntegerGuard() = runBlocking {
        val wxWalletId = foundation.saveAccount(null, "微信R8零钱", "WALLET", "100.00", "2026-10-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        val tBase = LocalDate.of(2026, 11, 29).atTime(16, 0, 0).atZone(zone).toInstant().toEpochMilli()

        // 1. P1 #1: Shared 商户单号 M_R8_SHARED across R1 (30.00) and R2 (20.00):
        // re-opening R2 later with ONLY 商户单号 merges into R2 (not a new draft) even when R2 initially came without M and learned M via merge!
        val sharedR1Snap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "共享商户店", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 16:00:00",
                "退款单号：420000R8_SHR1", "商户单号：M_R8_SHARED",
            ),
        )
        val sharedR1Draft = foundation.recognition.ingestSnapshot(sharedR1Snap) as IngestResult.CreatedDraft

        // R2 first captured by dedicated 退款单号 without 商户单号, then merges R2 + 商户单号 M_R8_SHARED (while R1 owns M_R8_SHARED PK!)
        val sharedR2OnlyIdSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 300_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "共享商户店", "+20.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 16:05:00",
                "退款单号：420000R8_SHR2",
            ),
        )
        val sharedR2Draft = foundation.recognition.ingestSnapshot(sharedR2OnlyIdSnap) as IngestResult.CreatedDraft
        assertTrue(sharedR2Draft.taskId != sharedR1Draft.taskId)
        val sharedR2WithAliasSnap = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 305_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "共享商户店", "+20.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 16:05:00",
                "退款单号：420000R8_SHR2", "商户单号：M_R8_SHARED",
            ),
        )
        assertEquals(sharedR2Draft.taskId, (foundation.recognition.ingestSnapshot(sharedR2WithAliasSnap) as IngestResult.MergedDuplicate).taskId)

        // A shared order number and a different refund second do not identify R2.
        val sharedR2ReopenAliasOnly = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 340_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "共享商户店", "+20.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 16:05:15",
                "商户单号：M_R8_SHARED",
            ),
        )
        val laterAlias = assertRefundReview(foundation.recognition.ingestSnapshot(sharedR2ReopenAliasOnly))
        assertTrue(sharedR2Draft.taskId != laterAlias.taskId)

        // 2. P1 #2: Missing-amount WeChat refund MUST NOT merge with priced refund sharing 商户单号 in the same 60s time window (both directions)
        val pricedR1 = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 600_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "缺金额店", "+30.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 16:10:00",
                "商户单号：M_R8_NOAMT",
            ),
        )
        val pricedDraft = foundation.recognition.ingestSnapshot(pricedR1) as IngestResult.CreatedDraft
        val missingAmountSameWindow = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 625_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "缺金额店", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 16:10:20",
                "商户单号：M_R8_NOAMT",
            ),
        )
        val missingDraft = foundation.recognition.ingestSnapshot(missingAmountSameWindow) as IngestResult.CreatedDraft
        assertTrue(missingDraft.taskId != pricedDraft.taskId)
        val missingPayload = AutomationDraftPayload.fromJsonOrNull(
            foundation.recognition.observeTask(missingDraft.taskId).first()!!.parsedJson,
        )!!
        assertTrue(missingPayload.advisoryNotice?.contains("缺少金额") == true)

        // Reverse order: missing-amount draft first -> priced refund 20s later sharing 商户单号 creates independent draft
        val missingFirst = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 900_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "反序缺金额店", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 16:15:00",
                "商户单号：M_R8_NOAMT_REV",
            ),
        )
        val missingFirstDraft = foundation.recognition.ingestSnapshot(missingFirst) as IngestResult.CreatedDraft
        val pricedSecond = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 925_000L,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = listOf(
                "账单详情", "反序缺金额店", "+20.00", "当前状态", "已退款",
                "退回至：零钱", "退款时间：2026-11-29 16:15:20",
                "商户单号：M_R8_NOAMT_REV",
            ),
        )
        val pricedSecondDraft = foundation.recognition.ingestSnapshot(pricedSecond) as IngestResult.CreatedDraft
        assertTrue(pricedSecondDraft.taskId != missingFirstDraft.taskId)
        assertTrue(pricedSecondDraft.advisoryNotice?.contains("缺少金额") == true)

        // 3. P1 #3: XLSX with cellXfs[0] formatted as USD and omitted `s` attribute fails precheck as PARSE_ERROR
        val defaultUsdXlsx = File(workDir, "count-r8-default-style0-usd.xlsx")
        ZipOutputStream(defaultUsdXlsx.outputStream()).use { zip ->
            fun add(entry: String, xml: String) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="账单明细" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="1">
                    <numFmt numFmtId="164" formatCode="&quot;USD &quot;#,##0.00"/>
                  </numFmts>
                  <cellXfs count="1">
                    <xf numFmtId="164" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="inlineStr"><is><t>时间</t></is></c>
                      <c r="B1" t="inlineStr"><is><t>类型</t></is></c>
                      <c r="C1" t="inlineStr"><is><t>金额</t></is></c>
                      <c r="D1" t="inlineStr"><is><t>账户</t></is></c>
                    </row>
                    <row r="2">
                      <c r="A2" t="inlineStr"><is><t>2026-11-29 18:00</t></is></c>
                      <c r="B2" t="inlineStr"><is><t>支出</t></is></c>
                      <c r="C2"><v>12.34</v></c>
                      <c r="D2" t="inlineStr"><is><t>微信R8零钱</t></is></c>
                    </row>
                  </sheetData>
                </worksheet>""",
            )
        }
        val defaultUsdPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(defaultUsdXlsx))
        assertEquals(ImportRowKind.PARSE_ERROR, defaultUsdPlan.rows.single().kind)
        assertFalse(defaultUsdPlan.rows.single().selected)
        assertTrue(defaultUsdPlan.rows.single().selectionLocked)
        assertTrue(defaultUsdPlan.rows.single().statusReason?.contains("非人民币") == true)

        // 4. P2 #1: Count XLSX export preserves untrusted legacy P8.1 refund time warning as 退款时间待核对 -> SUSPECTED_DUPLICATE on re-import
        val legPtMs = LocalDate.of(2026, 11, 28).atTime(10, 0, 0).atZone(zone).toInstant().toEpochMilli()
        val legTxId = foundation.ledger.saveReceipt(
            ReceiptDraft("legacy-r8-export-pt", "REFUND", wxWalletId, 3000L, legPtMs, 480, note = "老导出时间店"),
        )
        val legPtEvidence = listOf("账单详情", "老导出时间店", "+30.00", "已退款", "支付时间：2026-11-28 10:00:00", "交易单号：420000LEG_R8EXP")
        val legPtJson = """{"format_version":1,"operation_key":"legacy-r8-export-pt","transaction_type":"REFUND","amount_minor":3000,"amount_status":"EXACT","occurred_at":$legPtMs,"utc_offset_min":480,"time_evidenced":true,"trade_id":"420000LEG_R8EXP","evidence_lines":[${legPtEvidence.joinToString(",") { "\"$it\"" }}]}"""
        database.recognition().insertTask(
            RecognitionTask(
                id = "leg-r8-exp-${UUID.randomUUID()}",
                sourcePackage = AutomationPlatform.WECHAT.primaryPackage,
                pageType = "HISTORY_DETAIL",
                state = RecognitionRepository.STATE_SAVED,
                captureAt = legPtMs,
                extractedText = legPtEvidence.joinToString("\n"),
                parsedJson = legPtJson,
                savedTransactionId = legTxId,
                baseTransactionVersion = 1L,
                createdAt = legPtMs,
                updatedAt = legPtMs,
            ),
        )
        val exportedFile = File(workDir, "r8-untrusted-refund-export.xlsx")
        exportedFile.outputStream().use { LedgerXlsxExporter.exportLedger(database, ExportOptions(), it) }
        val exportedSheet1 = XlsxReader.read(exportedFile).first { it.name == "账单明细" }
        val statusColIdx = exportedSheet1.rows[0].indexOf("状态标记")
        val exportedRow = exportedSheet1.rows.drop(1).single { it.getOrNull(statusColIdx)?.contains("退款时间待核对") == true }
        assertTrue(exportedRow[statusColIdx].contains("退款时间待核对"))

        val freshReimportDbName = "p82-r8-reimport-${UUID.randomUUID()}.db"
        val freshDb = LedgerDatabase.open(context, freshReimportDbName)
        try {
            val freshFoundation = FoundationRepository(freshDb)
            freshFoundation.openLedger()
            freshFoundation.saveAccount(null, "微信R8零钱", "WALLET", "100.00", "2026-10-01", "wallet", 0)
            val reimportPlan = TableImportPlanner.buildInitialPlan(freshDb, TableImportParsers.parseSpreadsheetFile(exportedFile))
            val plannedRow = reimportPlan.rows.single()
            assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, plannedRow.kind)
            assertFalse(plannedRow.selected)
            assertFalse(plannedRow.selectionLocked)
            assertTrue(plannedRow.statusReason?.contains("缺少可信退款时间证据") == true)
        } finally {
            runCatching { freshDb.close() }
            context.deleteDatabase(freshReimportDbName)
        }

        // 5. P2 #2: Dedup queries reject corrupted REAL settlement_minor even on trashed transactions
        val corruptDbName = "p82-r8-corrupt-${UUID.randomUUID()}.db"
        val corruptDb = LedgerDatabase.open(context, corruptDbName)
        try {
            val corruptFoundation = FoundationRepository(corruptDb)
            corruptFoundation.openLedger()
            val cwId = corruptFoundation.saveAccount(null, "校验钱包", "WALLET", "100.00", "2026-10-01", "wallet", 0)
            val cTxId = corruptFoundation.ledger.saveReceipt(
                ReceiptDraft("import:wechat:refund:420000CORRUPT:p:$tBase:3000", "REFUND", cwId, 3000L, tBase, 480, note = "坏库"),
            )
            corruptFoundation.ledger.softDelete(cTxId, corruptFoundation.ledger.detail(cTxId)!!.transaction.version)
            val sqlite = corruptDb.openHelper.writableDatabase
            sqlite.execSQL("DROP TRIGGER transaction_financial_update")
            sqlite.execSQL("PRAGMA ignore_check_constraints = ON")
            try {
                sqlite.execSQL("UPDATE business_transaction SET settlement_minor = 1234.5 WHERE id = $cTxId")
            } finally {
                sqlite.execSQL("PRAGMA ignore_check_constraints = OFF")
            }
            val loadErr = runCatching { TableImportPlanner.loadSnapshot(corruptDb) }.exceptionOrNull()
            assertTrue(loadErr is IllegalStateException)
            assertTrue(loadErr?.message?.contains("存储类型异常") == true)
            val validCsv = File(workDir, "r8-dummy.csv").apply {
                writeText("时间,类型,金额,账户,备注\n2026-11-29 12:00,支出,10.00,校验钱包,测\n")
            }
            val cleanDbAccounts = listOf(corruptFoundation.accounts.first().first { it.id == cwId })
            val minimalPlan = TableImportPlanner.buildInitialPlan(
                snapshot = dev.count.ledger.spreadsheet.ImportLookupSnapshot(cleanDbAccounts, emptyList(), emptyMap(), emptyList(), emptyList()),
                parsed = TableImportParsers.parseSpreadsheetFile(validCsv),
            )
            val commitErr = runCatching { TableImportCommitter.commit(corruptDb, null, minimalPlan.withTestCategories()) }.exceptionOrNull()
            assertTrue(commitErr is IllegalStateException)
            assertTrue(commitErr?.message?.contains("存储类型异常") == true)
        } finally {
            runCatching { corruptDb.close() }
            context.deleteDatabase(corruptDbName)
        }
    }

    @Test
    fun round9MissingAmountShortWindowMerchantOrderNoEditedAmountMxnTieAndRecognitionGuards() = runBlocking {
        val wxWalletId = foundation.saveAccount(null, "微信R9零钱", "WALLET", "100.00", "2026-10-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        val tBase = LocalDate.of(2026, 11, 29).atTime(16, 0, 0).atZone(zone).toInstant().toEpochMilli()

        // 1. P1 #1: <= 20s short window with identical 8-line evidence summary while +30.00 appears only on line 9 (both directions)
        val commonFirst8 = listOf(
            "账单详情", "短窗九行店", "当前状态", "已退款",
            "退回至：零钱", "退款时间：2026-11-29 16:00:00",
            "商户单号：M_R9_9LINE", "备注：部分退款明细",
        )
        val nineLinePriced = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase,
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = commonFirst8 + listOf("+30.00"),
        )
        val d9First = foundation.recognition.ingestSnapshot(nineLinePriced) as IngestResult.CreatedDraft
        val eightLineMissing = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.WECHAT.primaryPackage,
            capturedAtEpochMs = tBase + 10_000L, // <= 20s SHORT_WINDOW_MS!
            rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
            lines = commonFirst8,
        )
        val d8Missing = foundation.recognition.ingestSnapshot(eightLineMissing) as IngestResult.CreatedDraft
        assertTrue(d8Missing.taskId != d9First.taskId)

        // Reverse order inside 20s: missing-amount 8 lines first -> 9th-line +20.00 10s later
        val commonFirst8Rev = listOf(
            "账单详情", "反序短窗九行", "当前状态", "已退款",
            "退回至：零钱", "退款时间：2026-11-29 16:02:00",
            "商户单号：M_R9_9LINE_REV", "备注：反序明细",
        )
        val d8FirstRev = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 120_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = commonFirst8Rev,
            ),
        ) as IngestResult.CreatedDraft
        val d9SecondRev = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 130_000L, // <= 20s SHORT_WINDOW_MS!
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = commonFirst8Rev + listOf("+20.00"),
            ),
        ) as IngestResult.CreatedDraft
        assertTrue(d9SecondRev.taskId != d8FirstRev.taskId)

        // 2. P1 #2: Bidirectional WeChat 商户单号 cross-channel dedup
        // 2a) P6 -> CSV: P6 sees ONLY 商户单号 M_R9_P6_CSV (30.00, 16:10:00) -> confirmed to SAVED
        val p6MerchantOnly = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 600_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "跨通道店", "+30.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:10:00",
                    "商户单号：M_R9_P6_CSV",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val p6MTask = foundation.recognition.observeTask(p6MerchantOnly.taskId).first()!!
        val p6MPayload = AutomationDraftPayload.fromJsonOrNull(p6MTask.parsedJson, p6MTask.extractedText)!!
        foundation.recognition.confirmDraft(p6MTask.id, p6MTask.version, p6MPayload.copy(accountId = wxWalletId))

        // WeChat CSV has official 交易单号 T_R9_CSV_1 and 商户单号 M_R9_P6_CSV (row 1 = 30.00 exact dup -> locked; row 2 = 20.00 partial -> unlocked)
        val wxCrossCsv = File(workDir, "wx-r9-p6-to-csv.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 16:10:15,商户消费-退款,跨通道店,原单退款,收入,¥30.00,零钱,已全额退款,420000CSV_M1,M_R9_P6_CSV,",
                    "2026-11-29 16:12:00,商户消费-退款,跨通道店,二笔部分退款,收入,¥20.00,零钱,已退款,420000CSV_M2,M_R9_P6_CSV,",
                ).joinToString("\n"),
            )
        }
        val wxCrossPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(wxCrossCsv))
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, wxCrossPlan.rows[0].kind)
        assertTrue(wxCrossPlan.rows[0].selectionLocked)
        assertFalse(wxCrossPlan.rows[0].selected)
        assertEquals(ImportRowKind.REFUND, wxCrossPlan.rows[1].kind)
        assertFalse(wxCrossPlan.rows[1].selectionLocked)
        assertTrue(wxCrossPlan.rows[1].selected)
        val forcedDupErr = runCatching {
            TableImportCommitter.commit(
                database,
                null,
                wxCrossPlan.copy(
                    rows = listOf(
                        wxCrossPlan.rows[0].copy(
                            selected = true,
                            accountResolution = AccountResolution.Existing(wxWalletId, "微信R9零钱"),
                        ),
                    ),
                ),
            )
        }.exceptionOrNull()
        assertTrue(forcedDupErr is IllegalStateException)
        assertTrue(forcedDupErr?.message?.contains("官方单号已被自动记账记录") == true)
        val committedPartial = TableImportCommitter.commit(database, null, wxCrossPlan)
        assertEquals(1, committedPartial.importedCount)

        // Multi-candidate P6 sharing 商户单号 M_R9_MULTI via REFUND_FALLBACK_ALIAS (R1 owns PK; R2 holds linkedIdentities)
        val multiR1 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 840_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "多笔商户单店", "+30.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:14:00",
                    "退款单号：503000R9_M1", "商户单号：M_R9_MULTI",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val multiR2 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 900_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "多笔商户单店", "+20.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:15:00",
                    "退款单号：503000R9_M2", "商户单号：M_R9_MULTI",
                ),
            ),
        ) as IngestResult.CreatedDraft
        assertTrue(multiR2.taskId != multiR1.taskId)
        val wxMultiCsv = File(workDir, "wx-r9-multi-p6-to-csv.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 16:15:10,商户消费-退款,多笔商户单店,二笔退款,收入,¥20.00,零钱,已退款,420000CSV_M20,M_R9_MULTI,",
                    "2026-11-29 16:16:00,商户消费-退款,多笔商户单店,三笔退款,收入,¥15.00,零钱,已退款,420000CSV_M15,M_R9_MULTI,",
                ).joinToString("\n"),
            )
        }
        val wxMultiPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(wxMultiCsv))
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, wxMultiPlan.rows[0].kind)
        assertFalse(wxMultiPlan.rows[0].selectionLocked)
        assertEquals(ImportRowKind.REFUND, wxMultiPlan.rows[1].kind)
        assertTrue(wxMultiPlan.rows[1].selected)
        assertFalse(wxMultiPlan.rows[1].selectionLocked)

        // 2b) CSV -> P6: Commit WeChat CSV (420000CSV_SRC, M_R9_CSV_SRC, 40.00, 16:20:00), then P6 sees ONLY M_R9_CSV_SRC or matching 420000CSV_SRC vs distinct 503000R9_NEW + M_R9_CSV_SRC
        val wxSrcCsv = File(workDir, "wx-r9-csv-to-p6.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 16:20:00,商户消费-退款,先导表店,整单退款,收入,¥40.00,零钱,已全额退款,420000CSV_SRC,M_R9_CSV_SRC,",
                ).joinToString("\n"),
            )
        }
        val wxSrcPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(wxSrcCsv))
        assertEquals(1, TableImportCommitter.commit(database, null, wxSrcPlan).importedCount)
        val committedSrcOpKey = database.ledger().allOperationKeyStates()
            .first { it.operationKey.contains("420000CSV_SRC") }
            .operationKey
        assertEquals("M_R9_CSV_SRC", ImportOperationKeys.parsePlatformRefundKey(committedSrcOpKey)?.merchantOrderNo)

        // P6 sees ONLY M_R9_CSV_SRC with 40.00 at 16:20:15 -> review
        val p6DupMerchant = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 1_215_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "先导表店", "+40.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:20:15",
                    "商户单号：M_R9_CSV_SRC",
                ),
            ),
        )
        val merchantReview = assertRefundReview(p6DupMerchant)
        val merchantTask = requireNotNull(database.recognition().taskById(merchantReview.taskId))
        foundation.recognition.dismissDraft(merchantTask.id, merchantTask.version)

        // P6 sees distinct 退款单号 503000R9_NEW + fallback 商户单号 M_R9_CSV_SRC (NO matching 交易单号 420000CSV_SRC) -> CreatedDraft with review advisory
        val p6DistinctRefundWithSameMerchant = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 1_220_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "先导表店", "+40.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:20:10",
                    "退款单号：503000R9_NEW", "商户单号：M_R9_CSV_SRC",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val p6DistinctPayload = AutomationDraftPayload.fromJsonOrNull(
            foundation.recognition.observeTask(p6DistinctRefundWithSameMerchant.taskId).first()!!.parsedJson,
        )!!
        assertTrue(p6DistinctPayload.advisoryNotice?.contains("单号不一致") == true)

        // Matching 交易单号 420000CSV_SRC + 商户单号 M_R9_CSV_SRC -> review
        val p6ExactAliasMatch = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 1_225_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "先导表店", "+40.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:20:10",
                    "退款单号：503000R9_MATCH", "交易单号：420000CSV_SRC", "商户单号：M_R9_CSV_SRC",
                ),
            ),
        )
        assertRefundReview(p6ExactAliasMatch)

        // P6 sees second partial refund sharing M_R9_CSV_SRC (15.00, 16:25:00) -> MUST create independent draft!
        val p6SecondPartial = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 1_500_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "先导表店", "+15.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:25:00",
                    "商户单号：M_R9_CSV_SRC",
                ),
            ),
        )
        assertTrue(p6SecondPartial is IngestResult.CreatedDraft)

        // 3. P1 #3: Weak-alias P6 missing observed amount -> user edits/confirms 30.00 -> CSV match routes to unlocked SUSPECTED_DUPLICATE
        val weakNoObsDraft = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 1_800_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "手填金额店", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:30:00",
                    "交易单号：420000EDITED_NOOBS",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val weakTask = foundation.recognition.observeTask(weakNoObsDraft.taskId).first()!!
        val weakPayload = AutomationDraftPayload.fromJsonOrNull(weakTask.parsedJson, weakTask.extractedText)!!
        assertEquals(null, weakPayload.observedAmountMinor)
        // Intentionally confirm WITHOUT manually adding DraftFieldKeys.AMOUNT to simulate minimal caller!
        foundation.recognition.confirmDraft(
            weakTask.id,
            weakTask.version,
            weakPayload.copy(amountMinor = 3000L, accountId = wxWalletId),
        )
        val savedWeakPayload = AutomationDraftPayload.fromJsonOrNull(
            foundation.recognition.observeTask(weakTask.id).first()!!.parsedJson,
        )!!
        assertEquals(null, savedWeakPayload.observedAmountMinor)
        assertTrue(DraftFieldKeys.AMOUNT in savedWeakPayload.editedFields)

        val weakEditedCsv = File(workDir, "wx-r9-edited-weak.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 16:30:20,商户消费-退款,手填金额店,部分退款,收入,¥30.00,零钱,已退款,420000EDITED_NOOBS,,",
                ).joinToString("\n"),
            )
        }
        val weakEditedPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(weakEditedCsv))
        val weakPlannedRow = weakEditedPlan.rows.single()
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, weakPlannedRow.kind)
        assertFalse(weakPlannedRow.selected)
        assertFalse(weakPlannedRow.selectionLocked)
        assertTrue(weakPlannedRow.statusReason?.contains("缺少原始识别金额") == true)
        val checkedWeakPlan = TableImportPlanner.updateRow(weakEditedPlan, 0) {
            it.copy(selected = true, manualSelectionOverride = true)
        }
        assertEquals(1, TableImportCommitter.commit(database, null, checkedWeakPlan).importedCount)

        // 4. P1 #4: Count XLSX with "MXN "0.00 fails TableImportPlanner as PARSE_ERROR (non-RMB)
        val mxnXlsx = File(workDir, "count-r9-mxn.xlsx")
        ZipOutputStream(mxnXlsx.outputStream()).use { zip ->
            fun add(entry: String, xml: String) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="账单明细" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="1">
                    <numFmt numFmtId="164" formatCode="&quot;MXN &quot;0.00"/>
                  </numFmts>
                  <cellXfs count="2">
                    <xf numFmtId="0" applyNumberFormat="1"/>
                    <xf numFmtId="164" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="inlineStr"><is><t>时间</t></is></c>
                      <c r="B1" t="inlineStr"><is><t>类型</t></is></c>
                      <c r="C1" t="inlineStr"><is><t>金额</t></is></c>
                      <c r="D1" t="inlineStr"><is><t>账户</t></is></c>
                    </row>
                    <row r="2">
                      <c r="A2" t="inlineStr"><is><t>2026-11-29 18:00</t></is></c>
                      <c r="B2" t="inlineStr"><is><t>支出</t></is></c>
                      <c r="C2" s="1"><v>12.34</v></c>
                      <c r="D2" t="inlineStr"><is><t>微信R9零钱</t></is></c>
                    </row>
                  </sheetData>
                </worksheet>""",
            )
        }
        val mxnPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(mxnXlsx))
        assertEquals(ImportRowKind.PARSE_ERROR, mxnPlan.rows.single().kind)
        assertTrue(mxnPlan.rows.single().selectionLocked)
        assertTrue(mxnPlan.rows.single().statusReason?.contains("非人民币") == true)

        // 5. P2 #1: Shared-alias candidate tie at 16:40:15 between 16:40:00 (R1) and 16:40:30 (R2) -> CreatedDraft (unambiguous tie-break), while 16:40:25 merges into R2!
        val tTie = LocalDate.of(2026, 11, 29).atTime(16, 40, 0).atZone(zone).toInstant().toEpochMilli()
        val tieR1 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tTie,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "平局店", "+20.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:40:00",
                    "退款单号：420000R9_TIE1", "商户单号：M_R9_TIE",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val tieR2 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tTie + 30_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "平局店", "+20.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:40:30",
                    "退款单号：420000R9_TIE2", "商户单号：M_R9_TIE",
                ),
            ),
        ) as IngestResult.CreatedDraft
        assertTrue(tieR2.taskId != tieR1.taskId)

        // 16:40:15 is equidistant (15s vs 15s) AND captured within 20s of R2 -> MUST NOT merge via minByOrNull or recentInWindow!
        val tieCapture = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tTie + 40_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "平局店", "+20.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:40:15",
                    "商户单号：M_R9_TIE",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val tiePayload = AutomationDraftPayload.fromJsonOrNull(
            foundation.recognition.observeTask(tieCapture.taskId).first()!!.parsedJson,
        )!!
        assertTrue(tiePayload.advisoryNotice?.contains("无法唯一归属") == true)

        // Being five seconds closer to R2 cannot identify a refund.
        val closerToR2 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tTie + 70_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "平局店", "+20.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:40:25",
                    "商户单号：M_R9_TIE",
                ),
            ),
        )
        val closerReview = assertRefundReview(closerToR2)
        assertTrue(closerReview.taskId !in setOf(tieR1.taskId, tieR2.taskId, tieCapture.taskId))

        // 6. P2 #2: Real DB test with linked RecognitionTask & RecognitionIdentity exercising EVERY dedup projection guard independently
        val guardDbName = "p82-r9-rec-guard-${UUID.randomUUID()}.db"
        val guardDb = LedgerDatabase.open(context, guardDbName)
        try {
            val gf = FoundationRepository(guardDb)
            gf.openLedger()
            val gAcc = gf.saveAccount(null, "识别守卫钱包", "WALLET", "100.00", "2026-10-01", "wallet", 0)
            val gTxId = gf.ledger.saveReceipt(
                ReceiptDraft("import:wechat:refund:420000CORRUPT_R9:p:$tBase:3000", "REFUND", gAcc, 3000L, tBase, 480, note = "坏库识别"),
            )
            gf.ledger.softDelete(gTxId, gf.ledger.detail(gTxId)!!.transaction.version)
            val gTaskId = "task-corrupt-${UUID.randomUUID()}"
            val gPayload = AutomationDraftPayload(
                operationKey = "auto-wechat-corrupt",
                transactionType = "REFUND",
                amountMinor = 3000L,
                occurredAt = tBase,
                utcOffsetMin = 480,
                timeEvidenced = true,
                tradeId = "420000CORRUPT_REC_R9",
                tradeIdIsPrimaryRefundId = true,
            )
            guardDb.recognition().insertTask(
                RecognitionTask(
                    id = gTaskId,
                    sourcePackage = AutomationPlatform.WECHAT.primaryPackage,
                    pageType = "HISTORY_DETAIL",
                    state = RecognitionRepository.STATE_DELETED,
                    captureAt = tBase,
                    extractedText = "坏库识别",
                    parsedJson = gPayload.toJson(),
                    savedTransactionId = gTxId,
                    baseTransactionVersion = 1L,
                    createdAt = tBase,
                    updatedAt = tBase,
                ),
            )
            guardDb.recognition().insertIdentity(
                RecognitionIdentity(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                    identityValue = "420000CORRUPT_REC_R9",
                    taskId = gTaskId,
                    transactionId = gTxId,
                ),
            )

            val sqlite = guardDb.openHelper.writableDatabase
            sqlite.execSQL("DROP TRIGGER transaction_financial_update")
            sqlite.execSQL("PRAGMA ignore_check_constraints = ON")
            try {
                sqlite.execSQL("UPDATE business_transaction SET settlement_minor = 1234.5 WHERE id = $gTxId")
            } finally {
                sqlite.execSQL("PRAGMA ignore_check_constraints = OFF")
            }

            val rawOps = guardDb.ledger().allOperationKeyStates()
            assertTrue(rawOps.isNotEmpty())
            val opErr = runCatching { rawOps.map { it.checked() } }.exceptionOrNull()
            assertTrue(opErr is IllegalStateException && opErr.message?.contains("存储类型异常") == true)

            val rawIds = guardDb.recognition().allTradeIdentities()
            assertTrue(rawIds.isNotEmpty())
            val idErr = runCatching { rawIds.map { it.checked() } }.exceptionOrNull()
            assertTrue(idErr is IllegalStateException && idErr.message?.contains("存储类型异常") == true)

            val rawPayloads = guardDb.recognition().allRecognitionTaskPayloads()
            assertTrue(rawPayloads.isNotEmpty())
            val payloadErr = runCatching { rawPayloads.map { it.checked() } }.exceptionOrNull()
            assertTrue(payloadErr is IllegalStateException && payloadErr.message?.contains("存储类型异常") == true)
        } finally {
            runCatching { guardDb.close() }
            context.deleteDatabase(guardDbName)
        }
    }

    @Test
    fun round10MerchantOnlyEqualIdsAlipayOriginConflictCurrencySymbolsExactKeyTieAndNullPayload() = runBlocking {
        val wxWalletId = foundation.saveAccount(null, "微信R10零钱", "WALLET", "100.00", "2026-10-01", "wallet", 0)
        val aliWalletId = foundation.saveAccount(null, "支付宝余额", "WALLET", "100.00", "2026-10-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.ALIPAY, true)
        val tBase = LocalDate.of(2026, 11, 29).atTime(16, 0, 0).atZone(zone).toInstant().toEpochMilli()

        // 1. P1 #1: Merchant-only CSV refund persists :m:, locks re-import, blocks matching P6, allows partial P6;
        // also equal tradeId == merchantOrderNo persists :m: so P6 with dedicated R + fallback M_R10_EQ needs review
        val merchantOnlyCsv = File(workDir, "wx-r10-merchant-only.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 16:00:00,商户消费-退款,无交易号店,整单退款,收入,¥30.00,零钱,已退款,,M_R10_ONLY,",
                    "2026-11-29 16:05:00,商户消费-退款,同号店,整单退款,收入,¥40.00,零钱,已退款,M_R10_EQ,M_R10_EQ,",
                ).joinToString("\n"),
            )
        }
        val mOnlyPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(merchantOnlyCsv))
        assertEquals(ImportRowKind.REFUND, mOnlyPlan.rows[0].kind)
        assertEquals(ImportRowKind.REFUND, mOnlyPlan.rows[1].kind)
        assertEquals(2, TableImportCommitter.commit(database, null, mOnlyPlan).importedCount)

        // Verify persisted :m: keys (merchant-only AND equal-id)
        val opKeys = database.ledger().allOperationKeyStates().map { it.operationKey }
        assertTrue(opKeys.any { ImportOperationKeys.parsePlatformRefundKey(it)?.let { pk -> pk.tradeId == null && pk.merchantOrderNo == "M_R10_ONLY" } == true })
        assertTrue(opKeys.any { ImportOperationKeys.parsePlatformRefundKey(it)?.let { pk -> pk.tradeId == "M_R10_EQ" && pk.merchantOrderNo == "M_R10_EQ" } == true })

        // Re-importing same merchant-only & equal-id CSV locks both rows
        val reimportPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(merchantOnlyCsv))
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, reimportPlan.rows[0].kind)
        assertTrue(reimportPlan.rows[0].selectionLocked)
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, reimportPlan.rows[1].kind)
        assertTrue(reimportPlan.rows[1].selectionLocked)

        // P6 sees ONLY M_R10_ONLY with +30.00 at 16:00:15 -> review; +20.00 partial -> CreatedDraft
        val p6MOnlyDup = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 15_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "无交易号店", "+30.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:00:15",
                    "商户单号：M_R10_ONLY",
                ),
            ),
        )
        assertRefundReview(p6MOnlyDup)

        val p6MOnlyPartial = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 120_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "无交易号店", "+20.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:02:00",
                    "商户单号：M_R10_ONLY",
                ),
            ),
        )
        assertTrue(p6MOnlyPartial is IngestResult.CreatedDraft)

        // P6 sees dedicated 退款单号 503000EQ_NEW + fallback 商户单号 M_R10_EQ (40.00, 16:05:10) -> review via preserved :m:
        val p6EqualDup = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 310_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "同号店", "+40.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:05:10",
                    "退款单号：503000EQ_NEW", "商户单号：M_R10_EQ",
                ),
            ),
        )
        assertRefundReview(p6EqualDup)

        // 2. P1 #2: Alipay distinct origin A_R1 vs B_R1 sharing 商家订单号 M_R10_ALI must NOT block each other (both directions)
        // 2a) P6 -> CSV: P6 ingests ALI_A_R1 + M_R10_ALI -> CSV has ALI_B_R1 + M_R10_ALI (30.00, +30s) -> unlocked REFUND & commits
        val aliP6AR1 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = tBase + 600_000L,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "阿里共享店", "+30.00", "退款成功",
                    "退款时间：2026-11-29 16:10:00",
                    "退回余额宝",
                    "退款单号：20261129ALI_A_R1",
                    "商家订单号：M_R10_ALI",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val aliAR1Task = foundation.recognition.observeTask(aliP6AR1.taskId).first()!!
        foundation.recognition.confirmDraft(
            aliAR1Task.id,
            aliAR1Task.version,
            AutomationDraftPayload.fromJsonOrNull(aliAR1Task.parsedJson, aliAR1Task.extractedText)!!.copy(accountId = aliWalletId),
        )
        val aliBR1Csv = File(workDir, "ali-r10-br1.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注",
                    "2026-11-29 16:10:30,退款,阿里共享店,另一原单退款,收入,30.00,支付宝余额,退款成功,20261129ALI_B_R1,M_R10_ALI,",
                ).joinToString("\n"),
            )
        }
        val aliBR1Plan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(aliBR1Csv))
        assertEquals(ImportRowKind.REFUND, aliBR1Plan.rows.single().kind)
        assertTrue(aliBR1Plan.rows.single().selected)
        assertFalse(aliBR1Plan.rows.single().selectionLocked)
        assertEquals(1, TableImportCommitter.commit(database, null, aliBR1Plan).importedCount)

        // 2b) CSV -> P6: CSV commits ALI_C_R1 + M_R10_ALI_REV -> P6 sees ALI_D_R1 + M_R10_ALI_REV (+30.00, +30s) -> CreatedDraft (NOT Ignored!)
        val aliCR1Csv = File(workDir, "ali-r10-cr1.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注",
                    "2026-11-29 16:15:00,退款,阿里反向店,原单C退款,收入,30.00,支付宝余额,退款成功,20261129ALI_C_R1,M_R10_ALI_REV,",
                ).joinToString("\n"),
            )
        }
        assertEquals(1, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(aliCR1Csv))).importedCount)
        val aliP6DR1 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = tBase + 930_000L,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "阿里反向店", "+30.00", "退款成功",
                    "退款时间：2026-11-29 16:15:30",
                    "退回余额宝",
                    "退款单号：20261129ALI_D_R1",
                    "商家订单号：M_R10_ALI_REV",
                ),
            ),
        )
        assertTrue(aliP6DR1 is IngestResult.CreatedDraft)

        // 3. P1 #3: Count XLSX with "₣ "0.00 and "Cost$ "0.00 numeric formats fail TableImportPlanner as PARSE_ERROR
        val symbolXlsx = File(workDir, "count-r10-franc-costdollar.xlsx")
        ZipOutputStream(symbolXlsx.outputStream()).use { zip ->
            fun add(entry: String, xml: String) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="账单明细" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="2">
                    <numFmt numFmtId="164" formatCode="&quot;₣ &quot;0.00"/>
                    <numFmt numFmtId="165" formatCode="&quot;Cost$ &quot;0.00"/>
                  </numFmts>
                  <cellXfs count="3">
                    <xf numFmtId="0" applyNumberFormat="1"/>
                    <xf numFmtId="164" applyNumberFormat="1"/>
                    <xf numFmtId="165" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="inlineStr"><is><t>时间</t></is></c>
                      <c r="B1" t="inlineStr"><is><t>类型</t></is></c>
                      <c r="C1" t="inlineStr"><is><t>金额</t></is></c>
                      <c r="D1" t="inlineStr"><is><t>账户</t></is></c>
                    </row>
                    <row r="2"><c r="A2" t="inlineStr"><is><t>2026-11-29 18:00</t></is></c><c r="B2" t="inlineStr"><is><t>支出</t></is></c><c r="C2" s="1"><v>12.34</v></c><c r="D2" t="inlineStr"><is><t>微信R10零钱</t></is></c></row>
                    <row r="3"><c r="A3" t="inlineStr"><is><t>2026-11-29 18:05</t></is></c><c r="B3" t="inlineStr"><is><t>支出</t></is></c><c r="C3" s="2"><v>12.34</v></c><c r="D3" t="inlineStr"><is><t>微信R10零钱</t></is></c></row>
                  </sheetData>
                </worksheet>""",
            )
        }
        val symbolPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(symbolXlsx))
        assertEquals(2, symbolPlan.rows.size)
        symbolPlan.rows.forEach { r ->
            assertEquals(ImportRowKind.PARSE_ERROR, r.kind)
            assertTrue(r.selectionLocked)
            assertTrue(r.statusReason?.contains("非人民币") == true)
        }

        // 4. P2 #1 (#4):
        // 4a) Exact second + amount tie between two distinct 退款单号 inside 20s window -> 3rd ID-less callback stays CreatedDraft
        val tEx = LocalDate.of(2026, 11, 29).atTime(16, 20, 0).atZone(zone).toInstant().toEpochMilli()
        val exR1 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tEx,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "秒键平局店", "+20.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:20:00",
                    "退款单号：503000R10_EX1",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val exR2 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tEx + 5_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "秒键平局店", "+20.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:20:00",
                    "退款单号：503000R10_EX2",
                ),
            ),
        ) as IngestResult.CreatedDraft
        assertTrue(exR2.taskId != exR1.taskId)

        val exTieIdLess = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tEx + 10_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "秒键平局店", "+20.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:20:00",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val exTiePayload = AutomationDraftPayload.fromJsonOrNull(
            foundation.recognition.observeTask(exTieIdLess.taskId).first()!!.parsedJson,
        )!!
        assertTrue(exTiePayload.advisoryNotice?.contains("无法唯一归属") == true)

        // 4b) Imported CSV tie via 商户单号 at 16:25:15 between 16:25:00 & 16:25:30 -> CreatedDraft; 16:25:25 -> review
        val wxImpTieCsv = File(workDir, "wx-r10-import-tie.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 16:25:00,商户消费-退款,导入平局店,退款一,收入,¥20.00,零钱,已退款,420000IMPTIE_1,M_R10_IMPTIE,",
                    "2026-11-29 16:25:30,商户消费-退款,导入平局店,退款二,收入,¥20.00,零钱,已退款,420000IMPTIE_2,M_R10_IMPTIE,",
                ).joinToString("\n"),
            )
        }
        assertEquals(2, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(wxImpTieCsv))).importedCount)

        val impTieDraft = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 1_515_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "导入平局店", "+20.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:25:15",
                    "商户单号：M_R10_IMPTIE",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val impTieTask = foundation.recognition.observeTask(impTieDraft.taskId).first()!!
        val impTiePayload = AutomationDraftPayload.fromJsonOrNull(impTieTask.parsedJson)!!
        assertTrue(impTiePayload.advisoryNotice?.contains("无法唯一归属") == true)
        // Dismiss the 16:25:15 tie draft so the 16:25:25 callback exercises imported-CSV lookup rather than draft merge
        foundation.recognition.dismissDraft(impTieTask.id, impTieTask.version)

        val impCloserMatch = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 1_525_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "导入平局店", "+20.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:25:25",
                    "商户单号：M_R10_IMPTIE",
                ),
            ),
        )
        assertRefundReview(impCloserMatch)

        // 5. P2 #2 (#5): Alipay special-character 商家订单号 M_ORDER:100%A bidirectional CSV -> P6 dedup
        val aliSpecCsv = File(workDir, "ali-r10-special-merchant.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注",
                    "2026-11-29 16:30:00,退款,淘宝特殊单号店,退货退款,收入,35.00,支付宝余额,退款成功,20261129ALI_SPEC_R1,M_ORDER:100%A,",
                ).joinToString("\n"),
            )
        }
        assertEquals(1, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(aliSpecCsv))).importedCount)
        val aliSpecP6Dup = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = tBase + 1_810_000L,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "淘宝特殊单号店", "+35.00", "退款成功",
                    "退款时间：2026-11-29 16:30:10",
                    "退回余额宝",
                    "商家订单号：M_ORDER:100%A",
                ),
            ),
        )
        assertRefundReview(aliSpecP6Dup)

        // 6. P2 #3 (#6): Null parsedJson task in DB routes matching CSV row to unlocked SUSPECTED_DUPLICATE (never locked)
        val tNull = LocalDate.of(2026, 11, 29).atTime(16, 35, 0).atZone(zone).toInstant().toEpochMilli()
        val nullTxId = foundation.ledger.saveReceipt(
            ReceiptDraft("auto-wechat-null-json-r10", "REFUND", wxWalletId, 3000L, tNull, 480, note = "空载荷退款"),
        )
        val nullTaskId = "task-null-json-${UUID.randomUUID()}"
        database.recognition().insertTask(
            RecognitionTask(
                id = nullTaskId,
                sourcePackage = AutomationPlatform.WECHAT.primaryPackage,
                pageType = "HISTORY_DETAIL",
                state = RecognitionRepository.STATE_SAVED,
                captureAt = tNull,
                extractedText = "账单详情\n空载荷店",
                parsedJson = null,
                savedTransactionId = nullTxId,
                baseTransactionVersion = 1L,
                createdAt = tNull,
                updatedAt = tNull,
            ),
        )
        database.recognition().insertIdentity(
            RecognitionIdentity(
                namespace = "WECHAT",
                identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                identityValue = "420000NULL_JSON_R10",
                taskId = nullTaskId,
                transactionId = nullTxId,
            ),
        )
        val nullJsonCsv = File(workDir, "wx-r10-null-json.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 16:35:00,商户消费-退款,空载荷店,退款,收入,¥30.00,零钱,已退款,420000NULL_JSON_R10,,",
                ).joinToString("\n"),
            )
        }
        val nullJsonPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(nullJsonCsv))
        val nullJsonRow = nullJsonPlan.rows.single()
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, nullJsonRow.kind)
        assertFalse(nullJsonRow.selected)
        assertFalse(nullJsonRow.selectionLocked)
        assertTrue(nullJsonRow.statusReason?.contains("缺少原始识别载荷") == true)
    }

    @Test
    fun round11AlipayDerivedOriginBidirectionalCrossAliasTieCurrencyColAndCrossBatchMerchantLink() = runBlocking {
        val wxWalletId = foundation.saveAccount(null, "零钱", "WALLET", "100.00", "2026-10-01", "wallet", 0)
        val aliWalletId = foundation.saveAccount(null, "支付宝余额", "WALLET", "100.00", "2026-10-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.ALIPAY, true)
        val tBase = LocalDate.of(2026, 11, 29).atTime(16, 0, 0).atZone(zone).toInstant().toEpochMilli()

        // 1. P1 #1 (P6 -> CSV): P6 saves 20261129ALI_A_R1 + M_R11_A -> CSV 20261129ALI + M_R11_A (+30s, 30.00) must commit cleanly!
        val aliP6AR1 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = tBase,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "阿里双层原单店", "+30.00", "退款成功",
                    "退款时间：2026-11-29 16:00:00",
                    "退回余额宝",
                    "退款单号：20261129ALI_A_R1",
                    "商家订单号：M_R11_A",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val aliP6Task = foundation.recognition.observeTask(aliP6AR1.taskId).first()!!
        foundation.recognition.confirmDraft(
            aliP6Task.id,
            aliP6Task.version,
            AutomationDraftPayload.fromJsonOrNull(aliP6Task.parsedJson, aliP6Task.extractedText)!!.copy(accountId = aliWalletId),
        )
        val aliShortOrigCsv = File(workDir, "ali-r11-short-orig.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注",
                    "2026-11-29 16:00:30,退款,阿里双层原单店,同商户短单号退款,收入,30.00,支付宝余额,退款成功,20261129ALI,M_R11_A,",
                    "2026-11-29 16:00:30,退款,阿里双层原单店,真同原单重复,收入,30.00,支付宝余额,退款成功,20261129ALI_A,M_R11_A,",
                ).joinToString("\n"),
            )
        }
        val aliShortPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(aliShortOrigCsv))
        assertEquals(ImportRowKind.REFUND, aliShortPlan.rows[0].kind)
        assertTrue(aliShortPlan.rows[0].selected)
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, aliShortPlan.rows[1].kind)
        assertTrue(aliShortPlan.rows[1].selectionLocked)
        assertEquals(1, TableImportCommitter.commit(database, null, aliShortPlan).importedCount)

        // 1b. P1 #1 (CSV -> P6): CSV commits 20261129ALI_REV + M_R11_B -> P6 20261129ALI_REV_X_R1 + M_R11_B (+30s, 30.00) must create draft;
        // 20261129ALI_REV_R1 + M_R11_B still only matches the imported original order
        val aliRevCsv = File(workDir, "ali-r11-rev.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注",
                    "2026-11-29 16:05:00,退款,阿里反向原单店,先导短单号,收入,30.00,支付宝余额,退款成功,20261129ALI_REV,M_R11_B,",
                ).joinToString("\n"),
            )
        }
        assertEquals(1, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(aliRevCsv))).importedCount)
        val aliRevDistinctP6 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = tBase + 330_000L,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "阿里反向原单店", "+30.00", "退款成功",
                    "退款时间：2026-11-29 16:05:30",
                    "退回余额宝",
                    "退款单号：20261129ALI_REV_X_R1",
                    "商家订单号：M_R11_B",
                ),
            ),
        )
        assertTrue(aliRevDistinctP6 is IngestResult.CreatedDraft)
        val aliRevTrueDupP6 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = tBase + 335_000L,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "阿里反向原单店", "+30.00", "退款成功",
                    "退款时间：2026-11-29 16:05:30",
                    "退回余额宝",
                    "退款单号：20261129ALI_REV_R1",
                    "商家订单号：M_R11_B",
                ),
            ),
        )
        assertRefundReview(aliRevTrueDupP6)

        // 2. P1 #2: Two equal-second equal-amount imported WeChat refunds + P6 callback mixing 交易单号=420000WX0001 and 商户单号=M_ORDER_002 -> CreatedDraft!
        // Consistent pair 420000WX0001 + M_ORDER_001 -> review without a dedicated refund ID
        val wxTwoRefundsCsv = File(workDir, "wx-r11-two-refunds.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 16:10:00,商户消费-退款,平局交叉店A,退款A,收入,¥30.00,零钱,已退款,420000WX0001,M_ORDER_001,",
                    "2026-11-29 16:10:00,商户消费-退款,平局交叉店B,退款B,收入,¥30.00,零钱,已退款,420000WX0002,M_ORDER_002,",
                ).joinToString("\n"),
            )
        }
        assertEquals(2, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(wxTwoRefundsCsv))).importedCount)
        val crossAliasTie = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 602_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "平局交叉店", "+30.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:10:00",
                    "交易单号：420000WX0001", "商户单号：M_ORDER_002",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val crossTieTask = foundation.recognition.observeTask(crossAliasTie.taskId).first()!!
        val crossTiePayload = AutomationDraftPayload.fromJsonOrNull(crossTieTask.parsedJson)!!
        assertTrue(crossTiePayload.advisoryNotice?.contains("无法唯一归属") == true)
        foundation.recognition.dismissDraft(crossTieTask.id, crossTieTask.version)

        val sameTxBothAliases = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 605_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "平局交叉店A", "+30.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 16:10:00",
                    "交易单号：420000WX0001", "商户单号：M_ORDER_001",
                ),
            ),
        )
        assertRefundReview(sameTxBothAliases)

        // 3. P1 #3: Count CSV and XLSX with explicit 币种 column lock USD as PARSE_ERROR (cannot commit even if mutated), allow CNY
        val curCsv = File(workDir, "count-r11-currency-col.csv").apply {
            writeText(
                listOf(
                    "时间,类型,金额,账户,币种",
                    "2026-11-29 16:15:00,支出,30.00,零钱,USD",
                    "2026-11-29 16:16:00,支出,31.00,零钱,CNY",
                ).joinToString("\n"),
            )
        }
        val curPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(curCsv))
        assertEquals(ImportRowKind.PARSE_ERROR, curPlan.rows[0].kind)
        assertFalse(curPlan.rows[0].selected)
        assertTrue(curPlan.rows[0].selectionLocked)
        val forcedErrPlan = curPlan.copy(
            rows = listOf(curPlan.rows[0].copy(selected = true, accountResolution = AccountResolution.Existing(wxWalletId, "零钱"))),
        )
        val forcedErr = runCatching { TableImportCommitter.commit(database, null, forcedErrPlan) }.exceptionOrNull()
        assertTrue(forcedErr?.message?.contains("非人民币") == true)

        val curXlsx = File(workDir, "count-r11-currency-col.xlsx").apply {
            val rows = listOf(
                listOf("时间", "类型", "金额", "账户", "币种").map { XlsxCell.Text(it) },
                listOf(XlsxCell.Text("2026-11-29 16:17:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("32.00"), XlsxCell.Text("零钱"), XlsxCell.Text("USD")),
                listOf(XlsxCell.Text("2026-11-29 16:18:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("33.00"), XlsxCell.Text("零钱"), XlsxCell.Text("CNY")),
            )
            outputStream().use { XlsxWriter.write(listOf(XlsxSheet("账单明细", rows)), it) }
        }
        val curXlsxPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(curXlsx))
        assertEquals(ImportRowKind.PARSE_ERROR, curXlsxPlan.rows[0].kind)
        assertEquals(ImportRowKind.NORMAL, curXlsxPlan.rows[1].kind)
        assertEquals(1, TableImportCommitter.commit(database, null, curXlsxPlan.withTestCategories()).importedCount)

        // 4. P2 #4: Separate-batch WeChat expense + refund linked cleanly via persisted :m: merchantOrderNo while preserving tradeId dedup
        val wxExpCsv = File(workDir, "wx-r11-batch1-expense.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 16:20:00,商户消费,星巴克R11,美式咖啡,支出,¥35.00,零钱,支付成功,420000WXEXP11,M_EXP_R11,",
                ).joinToString("\n"),
            )
        }
        assertEquals(1, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(wxExpCsv)).withTestCategories()).importedCount)
        val p6ExpDup = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 1_205_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "星巴克R11", "-35.00", "支付成功",
                    "支付时间：2026-11-29 16:20:00", "支付方式：零钱",
                    "交易单号：420000WXEXP11",
                ),
            ),
        )
        assertTrue(p6ExpDup is IngestResult.Ignored && p6ExpDup.reason == "already_imported_trade_id")

        val wxExpReimportWithoutM = File(workDir, "wx-r11-batch1-reimport.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 16:20:00,商户消费,星巴克R11,美式咖啡,支出,¥35.00,零钱,支付成功,420000WXEXP11,,",
                ).joinToString("\n"),
            )
        }
        val reimportExpPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(wxExpReimportWithoutM))
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, reimportExpPlan.rows.single().kind)
        assertTrue(reimportExpPlan.rows.single().selectionLocked)

        val wxRefundFollowCsv = File(workDir, "wx-r11-batch2-refund.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 16:30:00,商户消费-退款,星巴克R11,全额退款,收入,¥35.00,零钱,已退款,503000WXREF11,M_EXP_R11,",
                ).joinToString("\n"),
            )
        }
        val refundFollowPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(wxRefundFollowCsv))
        val refundRow = refundFollowPlan.rows.single()
        val linkedExp = refundRow.refundTarget as dev.count.ledger.spreadsheet.RefundTarget.ExistingExpense
        assertTrue(refundRow.refundCandidates.any { it.exactIdentityMatch && it.matchReason.contains("商户单号匹配（已入账）") })
        val refundCommit = TableImportCommitter.commit(database, null, refundFollowPlan)
        assertEquals(1, refundCommit.importedCount)
        assertEquals(1, refundCommit.linkedRefundCount)
        val links = database.ledger().receiptLinks(linkedExp.transactionId)
        assertEquals(1, links.size)
        assertEquals("ACTIVE", links.single().linkState)
        assertEquals(3500L, links.single().amountMinor)
    }

    @Test
    fun round12AlipayMerchantFallbackIsolationWechatPartialRefundTypedHintCurrencySuffixAndMultiSheet() = runBlocking {
        val wxWalletId = foundation.saveAccount(null, "零钱", "WALLET", "200.00", "2026-10-01", "wallet", 0)
        val aliWalletId = foundation.saveAccount(null, "支付宝余额", "WALLET", "200.00", "2026-10-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.ALIPAY, true)
        val tBase = LocalDate.of(2026, 11, 29).atTime(14, 0, 0).atZone(zone).toInstant().toEpochMilli()

        // 1. P1 #1: Alipay merchant fallback ONLY (20261129SHOP_OLD) + legacy dual-identity DB row + trash restore isolation
        val aliShopOldP6 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = tBase,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "阿里商户兜底店", "+30.00", "退款成功",
                    "退款时间：2026-11-29 14:00:00",
                    "退回余额宝",
                    "商家订单号：20261129SHOP_OLD",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val shopOldTask = foundation.recognition.observeTask(aliShopOldP6.taskId).first()!!
        foundation.recognition.confirmDraft(
            shopOldTask.id,
            shopOldTask.version,
            AutomationDraftPayload.fromJsonOrNull(shopOldTask.parsedJson, shopOldTask.extractedText)!!.copy(accountId = aliWalletId),
        )
        // P6 ingest independent refund 交易单号:20261129SHOP (same amount & time) -> MUST create independent draft!
        val aliShopDistinctP6 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = tBase + 5_000L,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "阿里平台单店", "+30.00", "退款成功",
                    "退款时间：2026-11-29 14:00:00",
                    "退回余额宝",
                    "交易单号：20261129SHOP",
                ),
            ),
        ) as IngestResult.CreatedDraft
        assertTrue(aliShopDistinctP6.taskId != aliShopOldP6.taskId)
        val shopDistinctTask = foundation.recognition.observeTask(aliShopDistinctP6.taskId).first()!!
        foundation.recognition.dismissDraft(shopDistinctTask.id, shopDistinctTask.version)

        // Legacy dual-identity DB record (both REFUND_TRADE_ID 20261129LEG_OLD / 20261129LEG and REFUND_FALLBACK_ALIAS 20261129LEG_OLD),
        // then soft-delete & restore verifies LedgerRepository rebuilds ONLY IDENTITY_REFUND_FALLBACK_ALIAS!
        val legacyTxId = foundation.ledger.saveReceipt(
            ReceiptDraft("auto-ali-legacy-dual-r12", "REFUND", aliWalletId, 3000L, tBase, 480, note = "旧版兜底测试"),
        )
        database.openHelper.writableDatabase.execSQL(
            "UPDATE business_transaction SET source = 'AUTOMATION' WHERE id = ?",
            arrayOf<Any>(legacyTxId),
        )
        val legacyTaskId = "task-ali-legacy-dual-${UUID.randomUUID()}"
        val legacyPayloadJson = AutomationDraftPayload(
            operationKey = "auto-ali-legacy-dual-r12",
            transactionType = "REFUND",
            amountMinor = 3000L,
            occurredAt = tBase,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "20261129LEG_OLD",
            observedAmountMinor = 3000L,
            observedOccurredAt = tBase,
            observedTransactionType = "REFUND",
        ).let { base ->
            base.copy(
                evidenceLines = listOf("账单详情", "旧版兜底测试", "+30.00", "退款成功", "退款时间：2026-11-29 14:00:00", "商家订单号：20261129LEG_OLD"),
                linkedIdentities = listOf(
                    dev.count.ledger.automation.LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129LEG_OLD"),
                    dev.count.ledger.automation.LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129LEG"),
                    dev.count.ledger.automation.LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "20261129LEG_OLD"),
                ),
            ).toJson()
        }
        database.recognition().insertTask(
            RecognitionTask(
                id = legacyTaskId,
                sourcePackage = AutomationPlatform.ALIPAY.primaryPackage,
                pageType = "HISTORY_DETAIL",
                state = RecognitionRepository.STATE_SAVED,
                captureAt = tBase,
                extractedText = "账单详情\n旧版兜底测试\n+30.00\n退款成功\n退款时间：2026-11-29 14:00:00\n商家订单号：20261129LEG_OLD",
                parsedJson = legacyPayloadJson,
                savedTransactionId = legacyTxId,
                baseTransactionVersion = 1L,
                createdAt = tBase,
                updatedAt = tBase,
            ),
        )
        database.recognition().insertIdentity(
            RecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129LEG_OLD", legacyTaskId, legacyTxId),
        )
        database.recognition().insertIdentity(
            RecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129LEG", legacyTaskId, legacyTxId),
        )
        database.recognition().insertIdentity(
            RecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "20261129LEG_OLD", legacyTaskId, legacyTxId),
        )
        // Soft-delete & restore legacy tx -> must delete bogus IDENTITY_REFUND_TRADE_ID & rebuild only IDENTITY_REFUND_FALLBACK_ALIAS
        val legDetail = foundation.ledger.detail(legacyTxId)!!
        foundation.ledger.softDelete(legacyTxId, legDetail.transaction.version)
        val legDeleted = database.ledger().originalTransaction(legacyTxId)!!.checked()
        foundation.ledger.restore(legacyTxId, legDeleted.version)
        assertEquals(null, database.recognition().findIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129LEG"))
        assertEquals(null, database.recognition().findIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129LEG_OLD"))
        assertAlias(legacyTaskId, "ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "20261129LEG_OLD")

        // CSV import of 20261129SHOP & 20261129LEG stays unlocked REFUND & commits cleanly
        val aliCsv = File(workDir, "ali-r12-distinct.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注",
                    "2026-11-29 14:00:00,退款,阿里平台单店,独立退款,收入,30.00,支付宝余额,退款成功,20261129SHOP,,",
                    "2026-11-29 14:00:00,退款,旧版兜底测试,独立退款2,收入,30.00,支付宝余额,退款成功,20261129LEG,,",
                ).joinToString("\n"),
            )
        }
        val aliPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(aliCsv))
        assertTrue(aliPlan.rows.all { it.kind == ImportRowKind.REFUND && it.selected && !it.selectionLocked })
        assertEquals(2, TableImportCommitter.commit(database, null, aliPlan.withTestCategories()).importedCount)

        // 2. P1 #2: CSV imports 420000PARTREF1 + M_PART_REF (30.00, 14:00:00) -> P6 ingests 420000PARTREF2 + 420000ORIGTX01 + M_PART_REF -> CreatedDraft & confirms!
        val wxPart1Csv = File(workDir, "wx-r12-part1.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 14:00:00,商户消费-退款,优衣库R12,部分退款1,收入,¥30.00,零钱,已退款,420000PARTREF1,M_PART_REF_R12,",
                ).joinToString("\n"),
            )
        }
        assertEquals(1, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(wxPart1Csv))).importedCount)
        val wxPart2P6 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 15_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "优衣库R12", "+30.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 14:00:00",
                    "退款单号：420000PARTREF2", "交易单号：420000ORIGTX01", "商户单号：M_PART_REF_R12",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val part2Task = foundation.recognition.observeTask(wxPart2P6.taskId).first()!!
        val part2Payload = AutomationDraftPayload.fromJsonOrNull(part2Task.parsedJson, part2Task.extractedText)!!
        assertTrue(part2Payload.advisoryNotice?.contains("单号不一致") == true)
        foundation.recognition.confirmDraft(part2Task.id, part2Task.version, part2Payload.copy(accountId = wxWalletId))

        // Reverse P6->CSV: distinct CSV 420000PARTREF3 + M_PART_REF_R12 plans as unlocked SUSPECTED_DUPLICATE and commits when manually checked
        val wxPart3Csv = File(workDir, "wx-r12-part3.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 14:00:00,商户消费-退款,优衣库R12,部分退款3,收入,¥30.00,零钱,已退款,420000PARTREF3,M_PART_REF_R12,",
                ).joinToString("\n"),
            )
        }
        val part3Plan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(wxPart3Csv))
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, part3Plan.rows.single().kind)
        assertFalse(part3Plan.rows.single().selectionLocked)
        val checkedPart3 = TableImportPlanner.updateRow(part3Plan, 0) { it.copy(selected = true, manualSelectionOverride = true) }
        assertEquals(1, TableImportCommitter.commit(database, null, checkedPart3).importedCount)

        // 3. P1 #3: MerchantOrderNo colliding with expense's platform tradeId NEVER auto-links across same-batch, cross-batch DB, or P6 DB
        val dbCsvExp = File(workDir, "wx-r12-db-exp.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 15:00:00,商户消费,碰撞餐饮店,午饭,支出,¥30.00,零钱,支付成功,4200000002,M880002,",
                ).joinToString("\n"),
            )
        }
        assertEquals(1, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(dbCsvExp)).withTestCategories()).importedCount)
        val p6Exp = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 3_700_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "碰撞餐饮店", "-30.00", "支付成功",
                    "支付时间：2026-11-29 15:01:00", "支付方式：零钱",
                    "交易单号：4200000003", "商户单号：M880003",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val p6ExpTask = foundation.recognition.observeTask(p6Exp.taskId).first()!!
        foundation.recognition.confirmDraft(
            p6ExpTask.id,
            p6ExpTask.version,
            AutomationDraftPayload.fromJsonOrNull(p6ExpTask.parsedJson, p6ExpTask.extractedText)!!.copy(categoryId = expenseCategory(), accountId = wxWalletId),
        )

        val collisionCsv = File(workDir, "wx-r12-collision-batch.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 15:02:00,商户消费,碰撞餐饮店,同批支出,支出,¥30.00,零钱,支付成功,4200000001,M880001,",
                    "2026-11-29 15:05:00,商户消费-退款,碰撞餐饮店,误撞同批,收入,¥30.00,零钱,已退款,503000COL_A,4200000001,",
                    "2026-11-29 15:06:00,商户消费-退款,碰撞餐饮店,误撞跨批,收入,¥30.00,零钱,已退款,503000COL_B,4200000002,",
                    "2026-11-29 15:07:00,商户消费-退款,碰撞餐饮店,误撞P6,收入,¥30.00,零钱,已退款,503000COL_C,4200000003,",
                ).joinToString("\n"),
            )
        }
        val collisionPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(collisionCsv))
        assertTrue(collisionPlan.rows.drop(1).all { it.refundTarget == null })
        val collisionCommit = TableImportCommitter.commit(database, null, collisionPlan.withTestCategories())
        assertEquals(4, collisionCommit.importedCount)
        assertEquals(0, collisionCommit.linkedRefundCount)

        // 4. P1 #4 & P2 #5 & P2 #6: Suffix currency column USD blocked + multi-sheet metadata + month-end millisecond serial
        val suffixCurCsv = File(workDir, "count-r12-suffix-cur.csv").apply {
            writeText(
                listOf(
                    "时间,类型,金额,账户,结算币种（ISO 4217）",
                    "2026-11-29 16:00:00,支出,30.00,零钱,USD",
                ).joinToString("\n"),
            )
        }
        val suffixCurPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(suffixCurCsv))
        assertEquals(ImportRowKind.PARSE_ERROR, suffixCurPlan.rows.single().kind)
        assertTrue(suffixCurPlan.rows.single().selectionLocked)
        val forcedSuffixPlan = suffixCurPlan.copy(
            rows = listOf(suffixCurPlan.rows.single().copy(selected = true, accountResolution = AccountResolution.Existing(wxWalletId, "零钱"))),
        )
        assertTrue(runCatching { TableImportCommitter.commit(database, null, forcedSuffixPlan) }.exceptionOrNull()?.message?.contains("非人民币") == true)

        val multiAndMillisXlsx = File(workDir, "count-r12-multi-millis.xlsx")
        ZipOutputStream(multiAndMillisXlsx.outputStream()).use { zip ->
            fun add(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
            add(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-officedocument.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>""",
            )
            add(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>""",
            )
            add(
                "xl/workbook.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets>
                    <sheet name="首表" sheetId="1" r:id="rId1"/>
                    <sheet name="次表" sheetId="2" r:id="rId2"/>
                  </sheets>
                </workbook>""",
            )
            add(
                "xl/_rels/workbook.xml.rels",
                """<?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
                  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""",
            )
            add(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <numFmts count="1">
                    <numFmt numFmtId="164" formatCode="yyyy-mm-dd hh:mm:ss.000"/>
                  </numFmts>
                  <cellXfs count="2">
                    <xf numFmtId="0"/>
                    <xf numFmtId="164" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>""",
            )
            add(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="inlineStr"><is><t>时间</t></is></c>
                      <c r="B1" t="inlineStr"><is><t>类型</t></is></c>
                      <c r="C1" t="inlineStr"><is><t>金额</t></is></c>
                      <c r="D1" t="inlineStr"><is><t>账户</t></is></c>
                      <c r="E1" t="inlineStr"><is><t>结算币种（ISO 4217）</t></is></c>
                    </row>
                    <row r="2">
                      <c r="A2" s="1"><v>46356.999997685185</v></c>
                      <c r="B2" t="inlineStr"><is><t>支出</t></is></c>
                      <c r="C2"><v>25.00</v></c>
                      <c r="D2" t="inlineStr"><is><t>零钱</t></is></c>
                      <c r="E2" t="inlineStr"><is><t>CNY</t></is></c>
                    </row>
                  </sheetData>
                </worksheet>""",
            )
            add(
                "xl/worksheets/sheet2.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="inlineStr"><is><t>时间</t></is></c>
                      <c r="B1" t="inlineStr"><is><t>类型</t></is></c>
                      <c r="C1" t="inlineStr"><is><t>金额</t></is></c>
                      <c r="D1" t="inlineStr"><is><t>账户</t></is></c>
                    </row>
                    <row r="2">
                      <c r="A2" t="inlineStr"><is><t>2026-11-30 12:00:00</t></is></c>
                      <c r="B2" t="inlineStr"><is><t>支出</t></is></c>
                      <c r="C2"><v>18.00</v></c>
                      <c r="D2" t="inlineStr"><is><t>零钱</t></is></c>
                    </row>
                  </sheetData>
                </worksheet>""",
            )
        }
        val multiMillisPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(multiAndMillisXlsx))
        assertEquals("首表", multiMillisPlan.sheetName)
        assertEquals(2, multiMillisPlan.totalSheetCount)
        assertEquals(listOf("次表"), multiMillisPlan.skippedRecognizedSheetNames)
        val novLastSecRow = multiMillisPlan.rows.single()
        assertEquals(ImportRowKind.NORMAL, novLastSecRow.kind)
        val dtNov = Instant.ofEpochMilli(novLastSecRow.parsed.occurredAt).atZone(zone).toLocalDateTime()
        assertEquals(2026, dtNov.year)
        assertEquals(11, dtNov.monthValue)
        assertEquals(30, dtNov.dayOfMonth)
        assertEquals(23, dtNov.hour)
        assertEquals(59, dtNov.minute)
        assertEquals(59, dtNov.second)
        assertEquals(1, TableImportCommitter.commit(database, null, multiMillisPlan.withTestCategories()).importedCount)
    }

    @Test
    fun round13LegacyPrimaryLookupPromotionWechatCrossKindTruncatedP6CurrencyAndHeaderOnlySheet() = runBlocking {
        val wxWalletId = foundation.saveAccount(null, "零钱", "WALLET", "500.00", "2026-10-01", "wallet", 0)
        val aliWalletId = foundation.saveAccount(null, "支付宝余额", "WALLET", "500.00", "2026-10-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.ALIPAY, true)
        val tBase = LocalDate.of(2026, 11, 29).atTime(14, 30, 0).atZone(zone).toInstant().toEpochMilli()

        suspend fun insertLegacyAlipayFallbackTask(
            opKey: String,
            fallbackMerchant: String,
            bogusDerivedPlatformId: String,
        ): Pair<Long, String> {
            val txId = foundation.ledger.saveReceipt(
                ReceiptDraft(opKey, "REFUND", aliWalletId, 3000L, tBase, 480, note = "旧版兜底商户退款"),
            )
            database.openHelper.writableDatabase.execSQL(
                "UPDATE business_transaction SET source = 'AUTOMATION' WHERE id = ?",
                arrayOf<Any>(txId),
            )
            val taskId = "task-$opKey-${UUID.randomUUID()}"
            val json = AutomationDraftPayload(
                operationKey = opKey,
                transactionType = "REFUND",
                amountMinor = 3000L,
                occurredAt = tBase,
                utcOffsetMin = 480,
                timeEvidenced = true,
                tradeId = fallbackMerchant,
                merchant = "旧版兜底店", observedMerchant = "旧版兜底店",
                amountStatus = dev.count.ledger.automation.AmountExtractionStatus.EXACT,
                observedTimeHasSeconds = true,
                observedAmountMinor = 3000L,
                observedOccurredAt = tBase,
                observedTransactionType = "REFUND",
            ).copy(
                evidenceLines = listOf("账单详情", "旧版兜底店", "+30.00", "退款成功", "退款时间：2026-11-29 14:30:00", "商家订单号：$fallbackMerchant"),
                linkedIdentities = listOf(
                    dev.count.ledger.automation.LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, fallbackMerchant),
                    dev.count.ledger.automation.LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, bogusDerivedPlatformId),
                    dev.count.ledger.automation.LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, fallbackMerchant),
                ),
            ).toJson()
            database.recognition().insertTask(
                RecognitionTask(
                    id = taskId,
                    sourcePackage = AutomationPlatform.ALIPAY.primaryPackage,
                    pageType = "HISTORY_DETAIL",
                    state = RecognitionRepository.STATE_SAVED,
                    captureAt = tBase,
                    extractedText = "账单详情\n旧版兜底店\n+30.00\n退款成功\n退款时间：2026-11-29 14:30:00\n商家订单号：$fallbackMerchant",
                    parsedJson = json,
                    savedTransactionId = txId,
                    baseTransactionVersion = 1L,
                    createdAt = tBase,
                    updatedAt = tBase,
                ),
            )
            database.recognition().insertIdentity(RecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, fallbackMerchant, taskId, txId))
            database.recognition().insertIdentity(RecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, bogusDerivedPlatformId, taskId, txId))
            database.recognition().insertIdentity(RecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, fallbackMerchant, taskId, txId))
            return txId to taskId
        }

        // 1a. P1 #1 (before delete/restore): legacy fallback task owning bogus REFUND_TRADE_ID 20261129LEG must NOT swallow P6 退款单号：20261129LEG
        val (_, legacyTask1Id) = insertLegacyAlipayFallbackTask("auto-r13-leg1", "20261129LEG_OLD", "20261129LEG")
        val independentLegDraft = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = tBase + 5_000L,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "独立退款台", "+30.00", "退款成功",
                    "退款时间：2026-11-29 14:30:00", "退回余额宝",
                    "退款单号：20261129LEG",
                ),
            ),
        ) as IngestResult.CreatedDraft
        assertTrue(independentLegDraft.taskId != legacyTask1Id)
        assertEquals(independentLegDraft.taskId, database.recognition().findIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129LEG")?.taskId)
        assertEquals(legacyTask1Id, database.recognition().findIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "20261129LEG_OLD")?.taskId)
        val legDraftTask = foundation.recognition.observeTask(independentLegDraft.taskId).first()!!
        foundation.recognition.dismissDraft(legDraftTask.id, legDraftTask.version)

        // 1b. P1 #1 (promotion cleanup): promoting legacy fallback task with dedicated 退款单号 clears bogus Room + payload REFUND_TRADE_ID keys
        val (_, legacyTask2Id) = insertLegacyAlipayFallbackTask("auto-r13-leg2", "20261129LEG2_OLD", "20261129LEG2")
        val promoMerge = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = tBase + 10_000L,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "旧版兜底店", "+30.00", "退款成功",
                    "退款时间：2026-11-29 14:30:00", "退回余额宝",
                    "退款单号：20261129DED999", "商家订单号：20261129LEG2_OLD",
                ),
            ),
        ) as IngestResult.MergedDuplicate
        assertEquals(legacyTask2Id, promoMerge.taskId)
        assertEquals(null, database.recognition().findIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129LEG2"))
        assertEquals(null, database.recognition().findIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129LEG2_OLD"))
        assertEquals(legacyTask2Id, database.recognition().findIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129DED999")?.taskId)
        val promotedTask = foundation.recognition.observeTask(legacyTask2Id).first()!!
        val promotedPayload = AutomationDraftPayload.fromJsonOrNull(promotedTask.parsedJson, promotedTask.extractedText)!!
        assertEquals("20261129DED999", promotedPayload.tradeId)
        assertTrue(promotedPayload.tradeIdIsPrimaryRefundId)
        assertFalse(promotedPayload.tradeIdIsFallbackMerchantAlias)
        assertTrue(
            promotedPayload.linkedIdentities.none {
                it.identityKind == RecognitionRepository.IDENTITY_REFUND_TRADE_ID &&
                    (it.identityValue == "20261129LEG2" || it.identityValue == "20261129LEG2_OLD")
            },
        )
        val leg2Csv = File(workDir, "ali-r13-leg2-distinct.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注",
                    "2026-11-29 14:30:00,退款,独立店2,不同退款,收入,30.00,支付宝余额,退款成功,20261129LEG2,,",
                ).joinToString("\n"),
            )
        }
        val leg2Plan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(leg2Csv))
        assertEquals(ImportRowKind.REFUND, leg2Plan.rows.single().kind)
        assertTrue(leg2Plan.rows.single().selected && !leg2Plan.rows.single().selectionLocked)
        assertEquals(1, TableImportCommitter.commit(database, null, leg2Plan).importedCount)

        // 2. P1 #2: WeChat CSV (4200001234567890, M2026112901) -> P6 (5030001234567890, fallback=4200001234567890) -> CreatedDraft (not Ignored)
        val wxCrossCsv = File(workDir, "wx-r13-cross-kind.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 14:30:00,商户消费-退款,微信跨字段店,商品1,收入,¥30.00,零钱,已退款,4200001234567890,M2026112901,",
                ).joinToString("\n"),
            )
        }
        assertEquals(1, TableImportCommitter.commit(database, null, TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(wxCrossCsv))).importedCount)
        val wxCrossP6 = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 15_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "微信跨字段店B", "+30.00", "当前状态", "已退款",
                    "退回至：零钱", "退款时间：2026-11-29 14:30:00",
                    "退款单号：5030001234567890", "商户单号：4200001234567890",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val wxCrossTask = foundation.recognition.observeTask(wxCrossP6.taskId).first()!!
        foundation.recognition.dismissDraft(wxCrossTask.id, wxCrossTask.version)

        // 3. P1 #3: Truncated P6 Alipay expense (>8 evidence lines before 商家订单号：20261129001234) + legacy untyped truncated DB row
        val truncExpIngest = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = tBase - 3_600_000L,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "截断测试店", "-30.00", "支付成功",
                    "付款方式：支付宝余额", "支付时间：2026-11-29 13:30:00",
                    "账单分类：餐饮美食", "收款方全称：截断测试店有限公司", "商品说明：外卖订单",
                    "商家订单号：20261129001234",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val truncExpTask = foundation.recognition.observeTask(truncExpIngest.taskId).first()!!
        val truncExpPayload = AutomationDraftPayload.fromJsonOrNull(truncExpTask.parsedJson, truncExpTask.extractedText)!!
        assertEquals(listOf("20261129001234"), truncExpPayload.merchantOrderNos)
        assertTrue(truncExpPayload.platformTradeIds.isEmpty())
        assertTrue(truncExpPayload.evidenceLines.none { it.contains("20261129001234") })
        foundation.recognition.confirmDraft(truncExpTask.id, truncExpTask.version, truncExpPayload.copy(categoryId = expenseCategory(), accountId = aliWalletId))

        // Also seed a legacy truncated Alipay P6 expense without merchantOrderNos / extractedText
        val legacyTruncTxId = foundation.ledger.saveExpense(
            ExpenseDraft("auto-r13-legacy-trunc", aliWalletId, 3000L, tBase - 3_600_000L, 480, merchant = "截断测试店", note = "旧版截断"),
        )
        database.openHelper.writableDatabase.execSQL(
            "UPDATE business_transaction SET source = 'AUTOMATION' WHERE id = ?",
            arrayOf<Any>(legacyTruncTxId),
        )
        val legacyTruncTaskId = "task-r13-trunc-${UUID.randomUUID()}"
        val legacyTruncJson = AutomationDraftPayload(
            operationKey = "auto-r13-legacy-trunc",
            transactionType = "EXPENSE",
            amountMinor = 3000L,
            occurredAt = tBase - 3_600_000L,
            utcOffsetMin = 480,
            timeEvidenced = true,
            merchant = "截断测试店",
            tradeId = "20261129001235",
            observedAmountMinor = 3000L,
            observedMerchant = "截断测试店",
            observedOccurredAt = tBase - 3_600_000L,
            observedTransactionType = "EXPENSE",
            evidenceLines = listOf("账单详情", "截断测试店", "-30.00", "支付成功"),
            linkedIdentities = listOf(dev.count.ledger.automation.LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, "20261129001235")),
        ).toJson()
        database.recognition().insertTask(
            RecognitionTask(
                id = legacyTruncTaskId,
                sourcePackage = AutomationPlatform.ALIPAY.primaryPackage,
                pageType = "HISTORY_DETAIL",
                state = RecognitionRepository.STATE_SAVED,
                captureAt = tBase - 3_600_000L,
                extractedText = "账单详情\n截断测试店\n-30.00\n支付成功",
                parsedJson = legacyTruncJson,
                savedTransactionId = legacyTruncTxId,
                baseTransactionVersion = 1L,
                createdAt = tBase - 3_600_000L,
                updatedAt = tBase - 3_600_000L,
            ),
        )
        database.recognition().insertIdentity(RecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, "20261129001235", legacyTruncTaskId, legacyTruncTxId))

        val aliUnrelatedRefundsCsv = File(workDir, "ali-r13-trunc-refunds.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注",
                    "2026-11-29 15:00:00,退款,截断测试店,无关退款A,收入,30.00,支付宝余额,退款成功,20261129001234_R1,,",
                    "2026-11-29 15:01:00,退款,截断测试店,无关退款B,收入,30.00,支付宝余额,退款成功,20261129001235_R1,,",
                ).joinToString("\n"),
            )
        }
        val truncRefundPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(aliUnrelatedRefundsCsv))
        assertTrue(truncRefundPlan.rows.all { it.refundTarget == null })
        val truncCommit = TableImportCommitter.commit(database, null, truncRefundPlan)
        assertEquals(2, truncCommit.importedCount)
        assertEquals(0, truncCommit.linkedRefundCount)

        // 4. P1 #4 & P2 #5: Full-width currency headers + header-only leading worksheet before two populated worksheets
        val fwCsv = File(workDir, "r13-fw-currency.csv").apply {
            writeText(
                listOf(
                    "时间,类型,金额,账户,结算币种／ISO 4217",
                    "2026-11-29 16:00:00,支出,30.00,零钱,USD",
                ).joinToString("\n"),
            )
        }
        val fwPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(fwCsv))
        assertEquals(ImportRowKind.PARSE_ERROR, fwPlan.rows.single().kind)
        assertTrue(fwPlan.rows.single().selectionLocked)
        val forcedFw = fwPlan.copy(rows = listOf(fwPlan.rows.single().copy(selected = true, accountResolution = AccountResolution.Existing(wxWalletId, "零钱"))))
        assertTrue(runCatching { TableImportCommitter.commit(database, null, forcedFw) }.exceptionOrNull()?.message?.contains("非人民币") == true)

        val headerOnlyXlsx = File(workDir, "r13-header-only-first.xlsx")
        val blankSheet = listOf(listOf("时间", "类型", "金额", "账户", "结算币种［ISO 4217］").map { XlsxCell.Text(it) })
        val secondSheet = listOf(
            listOf("时间", "类型", "金额", "账户", "结算币种［ISO 4217］").map { XlsxCell.Text(it) },
            listOf(XlsxCell.Text("2026-11-29 16:10:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("18.00"), XlsxCell.Text("零钱"), XlsxCell.Text("CNY")),
            listOf(XlsxCell.Text("2026-11-29 16:11:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("30.00"), XlsxCell.Text("零钱"), XlsxCell.Text("USD")),
        )
        val thirdSheet = listOf(
            listOf("时间", "类型", "金额", "账户").map { XlsxCell.Text(it) },
            listOf(XlsxCell.Text("2026-12-01 09:00:00"), XlsxCell.Text("支出"), XlsxCell.NumberLiteral("22.00"), XlsxCell.Text("零钱")),
        )
        headerOnlyXlsx.outputStream().use {
            XlsxWriter.write(
                listOf(
                    XlsxSheet("空白模板", blankSheet),
                    XlsxSheet("11月实账", secondSheet),
                    XlsxSheet("12月实账", thirdSheet),
                ),
                it,
            )
        }
        val headerOnlyPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(headerOnlyXlsx))
        assertEquals("11月实账", headerOnlyPlan.sheetName)
        assertEquals(3, headerOnlyPlan.totalSheetCount)
        assertEquals(listOf("12月实账"), headerOnlyPlan.skippedRecognizedSheetNames)
        assertEquals(ImportRowKind.NORMAL, headerOnlyPlan.rows[0].kind)
        assertEquals(ImportRowKind.PARSE_ERROR, headerOnlyPlan.rows[1].kind)
        assertTrue(headerOnlyPlan.rows[1].selectionLocked)
    }

    @Test
    fun round14CrossRoleTimeFallbackIndeterminatePrimaryEqualIdsNonRefundDedupCrossPlatformRefundAndCjkQuotes() = runBlocking {
        val wxWalletId = foundation.saveAccount(null, "零钱", "WALLET", "500.00", "2026-10-01", "wallet", 0)
        val aliWalletId = foundation.saveAccount(null, "支付宝余额", "WALLET", "500.00", "2026-10-01", "wallet", 0)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.ALIPAY, true)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.MEITUAN, true)
        val tBase = LocalDate.of(2026, 11, 29).atTime(15, 30, 0).atZone(zone).toInstant().toEpochMilli()

        // 1. P1 #1: Cross-role time/short-window fallback must NOT merge platform ID refund with merchant ID refund (or expense)
        val wxRefundPlatform = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 2_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "跨角色退款店", "+30.00", "当前状态", "已退款", "退回至：零钱",
                    "退款时间：2026-11-29 15:30:00",
                    "退款单号：4200001401",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val wxRefundMerchant = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 10_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "跨角色退款店", "+30.00", "当前状态", "已退款", "退回至：零钱",
                    "退款时间：2026-11-29 15:30:00",
                    "商户单号：4200001401",
                ),
            ),
        ) as IngestResult.CreatedDraft
        assertTrue(wxRefundPlatform.taskId != wxRefundMerchant.taskId)

        val wxExpPlatform = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 62_000L,
                rootClassName = "com.tencent.mm.plugin.mall.ui.Mock",
                lines = listOf(
                    "账单详情", "跨角色消费店", "-40.00", "支付成功",
                    "支付时间：2026-11-29 15:31:00", "零钱",
                    "交易单号：4200001402",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val wxExpMerchant = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 70_000L,
                rootClassName = "com.tencent.mm.plugin.mall.ui.Mock",
                lines = listOf(
                    "账单详情", "跨角色消费店", "-40.00", "支付成功",
                    "支付时间：2026-11-29 15:31:00", "零钱",
                    "商户单号：4200001402",
                ),
            ),
        ) as IngestResult.CreatedDraft
        assertTrue(wxExpPlatform.taskId != wxExpMerchant.taskId)
        for (idToDismiss in listOf(wxRefundPlatform.taskId, wxRefundMerchant.taskId, wxExpPlatform.taskId, wxExpMerchant.taskId)) {
            val t = foundation.recognition.observeTask(idToDismiss).first()!!
            foundation.recognition.dismissDraft(t.id, t.version)
        }

        // 2. P1 #2: Legacy indeterminate primary refund stays separate & subsequent same primary observation merges into NEW draft
        val legIndTxId = foundation.ledger.saveReceipt(
            ReceiptDraft("auto-r14-leg-ind", "REFUND", wxWalletId, 3000L, tBase, 480, note = "旧版缺标签退款"),
        )
        database.openHelper.writableDatabase.execSQL(
            "UPDATE business_transaction SET source = 'AUTOMATION' WHERE id = ?",
            arrayOf<Any>(legIndTxId),
        )
        val legIndTaskId = "task-r14-leg-ind-${UUID.randomUUID()}"
        val legIndJson = AutomationDraftPayload(
            operationKey = "auto-r14-leg-ind",
            transactionType = "REFUND",
            amountMinor = 3000L,
            occurredAt = tBase,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "LEG_IND_1",
            observedAmountMinor = 3000L,
            observedOccurredAt = tBase,
            observedTransactionType = "REFUND",
            legacyRefundTradeIdIndeterminate = true,
            evidenceLines = listOf("账单详情", "旧版缺标签店", "+30.00", "已存入零钱", "LEG_IND_1"),
            linkedIdentities = listOf(LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "LEG_IND_1")),
        ).toJson()
        database.recognition().insertTask(
            RecognitionTask(
                id = legIndTaskId,
                sourcePackage = AutomationPlatform.WECHAT.primaryPackage,
                pageType = "HISTORY_DETAIL",
                state = RecognitionRepository.STATE_SAVED,
                captureAt = tBase,
                extractedText = "账单详情\n旧版缺标签店\n+30.00\n已存入零钱\nLEG_IND_1",
                parsedJson = legIndJson,
                savedTransactionId = legIndTxId,
                baseTransactionVersion = 1L,
                createdAt = tBase,
                updatedAt = tBase,
            ),
        )
        database.recognition().insertIdentity(RecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "LEG_IND_1", legIndTaskId, legIndTxId))
        val newLegIndDraft = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 180_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "新缺标签对照店", "+30.00", "当前状态", "已退款", "退回至：零钱",
                    "退款时间：2026-11-29 15:33:00",
                    "退款单号：LEG_IND_1",
                ),
            ),
        ) as IngestResult.CreatedDraft
        assertTrue(newLegIndDraft.taskId != legIndTaskId)
        val newLegIndTask = foundation.recognition.observeTask(newLegIndDraft.taskId).first()!!
        val newLegIndPayload = AutomationDraftPayload.fromJsonOrNull(newLegIndTask.parsedJson, newLegIndTask.extractedText)!!
        assertTrue(newLegIndPayload.advisoryNotice?.contains("旧版") == true)
        val recapNewLegInd = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 190_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "新缺标签对照店", "+30.00", "当前状态", "已退款", "退回至：零钱",
                    "退款时间：2026-11-29 15:33:00",
                    "退款单号：LEG_IND_1",
                ),
            ),
        ) as IngestResult.MergedDuplicate
        assertEquals(newLegIndDraft.taskId, recapNewLegInd.taskId)
        val afterConfirmLegTask = foundation.recognition.observeTask(newLegIndDraft.taskId).first()!!
        foundation.recognition.dismissDraft(afterConfirmLegTask.id, afterConfirmLegTask.version)

        // 3. P1 #3: Equal refund ID & merchant order no retains fallback alias & handles fallback-only / CSV dedup
        val eqDraft = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 240_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "同串单号退款店", "+30.00", "当前状态", "已退款", "退回至：零钱",
                    "退款时间：2026-11-29 15:34:00",
                    "退款单号：EQ_R14_001",
                    "商户单号：EQ_R14_001",
                ),
            ),
        ) as IngestResult.CreatedDraft
        assertEquals(eqDraft.taskId, database.recognition().findIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "EQ_R14_001")?.taskId)
        assertAlias(eqDraft.taskId, "WECHAT", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "EQ_R14_001")
        val eqMerge = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 250_000L,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "同串单号退款店", "+30.00", "当前状态", "已退款", "退回至：零钱",
                    "退款时间：2026-11-29 15:34:00",
                    "商户单号：EQ_R14_001",
                ),
            ),
        ) as IngestResult.MergedDuplicate
        assertEquals(eqDraft.taskId, eqMerge.taskId)
        val eqCsv = File(workDir, "wx-r14-eq.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 15:34:00,退款,同串单号退款店,商品退款,收入,30.00,零钱,已存入零钱,EQ_R14_001,EQ_R14_001,",
                ).joinToString("\n"),
            )
        }
        val eqPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(eqCsv))
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, eqPlan.rows.single().kind)
        assertTrue(eqPlan.rows.single().selectionLocked)
        val eqTaskDone = foundation.recognition.observeTask(eqDraft.taskId).first()!!
        foundation.recognition.dismissDraft(eqTaskDone.id, eqTaskDone.version)

        // 4. P1 #4: Non-refund merchant-only P6 expense saved + restored stays MERCHANT_ORDER_NO and does NOT block CSV; untyped stays SUSPECTED_DUPLICATE
        val nrDraft = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.WECHAT.primaryPackage,
                capturedAtEpochMs = tBase + 300_000L,
                rootClassName = "com.tencent.mm.plugin.mall.ui.Mock",
                lines = listOf(
                    "账单详情", "商户单号消费店", "-25.00", "支付成功",
                    "支付时间：2026-11-29 15:35:00", "零钱",
                    "商户单号：42000014NR",
                ),
            ),
        ) as IngestResult.CreatedDraft
        val nrTask = foundation.recognition.observeTask(nrDraft.taskId).first()!!
        val nrPayload = AutomationDraftPayload.fromJsonOrNull(nrTask.parsedJson, nrTask.extractedText)!!
        val nrTxId = foundation.recognition.confirmDraft(nrTask.id, nrTask.version, nrPayload.copy(categoryId = expenseCategory(), accountId = wxWalletId))
        assertAlias(nrDraft.taskId, "WECHAT", RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO, "42000014NR")
        assertTrue(database.recognition().findIdentity("WECHAT", RecognitionRepository.IDENTITY_TRADE_ID, "42000014NR") == null)
        val nrLiveTx = database.ledger().originalTransaction(nrTxId)!!.checked()
        foundation.ledger.softDelete(nrTxId, nrLiveTx.version)
        val nrDeletedTx = database.ledger().originalTransaction(nrTxId)!!.checked()
        foundation.ledger.restore(nrTxId, nrDeletedTx.version)
        assertAlias(nrDraft.taskId, "WECHAT", RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO, "42000014NR")
        assertTrue(database.recognition().findIdentity("WECHAT", RecognitionRepository.IDENTITY_TRADE_ID, "42000014NR") == null)

        val utTxId = foundation.ledger.saveExpense(
            ExpenseDraft("auto-r14-ut", wxWalletId, 2800L, tBase + 360_000L, 480, merchant = "无标签历史店"),
        )
        database.openHelper.writableDatabase.execSQL(
            "UPDATE business_transaction SET source = 'AUTOMATION' WHERE id = ?",
            arrayOf<Any>(utTxId),
        )
        val utTaskId = "task-r14-ut-${UUID.randomUUID()}"
        val utJson = AutomationDraftPayload(
            operationKey = "auto-r14-ut",
            transactionType = "EXPENSE",
            amountMinor = 2800L,
            occurredAt = tBase + 360_000L,
            utcOffsetMin = 480,
            timeEvidenced = true,
            merchant = "无标签历史店",
            tradeId = "42000014UT",
            observedAmountMinor = 2800L,
            observedMerchant = "无标签历史店",
            observedOccurredAt = tBase + 360_000L,
            observedTransactionType = "EXPENSE",
            evidenceLines = listOf("账单详情", "无标签历史店", "-28.00", "支付成功"),
            linkedIdentities = listOf(LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_TRADE_ID, "42000014UT")),
        ).toJson()
        database.recognition().insertTask(
            RecognitionTask(
                id = utTaskId,
                sourcePackage = AutomationPlatform.WECHAT.primaryPackage,
                pageType = "HISTORY_DETAIL",
                state = RecognitionRepository.STATE_SAVED,
                captureAt = tBase + 360_000L,
                extractedText = "账单详情\n无标签历史店\n-28.00\n支付成功",
                parsedJson = utJson,
                savedTransactionId = utTxId,
                baseTransactionVersion = 1L,
                createdAt = tBase + 360_000L,
                updatedAt = tBase + 360_000L,
            ),
        )
        database.recognition().insertIdentity(RecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_TRADE_ID, "42000014UT", utTaskId, utTxId))

        val nrUtCsv = File(workDir, "wx-r14-nr-ut.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注",
                    "2026-11-29 15:35:00,商户消费,商户单号消费店,点餐,支出,25.00,零钱,支付成功,42000014NR,,",
                    "2026-11-29 15:36:00,商户消费,无标签历史店,点餐,支出,28.00,零钱,支付成功,42000014UT,,",
                ).joinToString("\n"),
            )
        }
        val nrUtPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(nrUtCsv))
        assertEquals(ImportRowKind.NORMAL, nrUtPlan.rows[0].kind)
        assertTrue(nrUtPlan.rows[0].selected)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, nrUtPlan.rows[1].kind)
        assertFalse(nrUtPlan.rows[1].selected)
        assertFalse(nrUtPlan.rows[1].selectionLocked)
        val nrUtForceChecked = nrUtPlan.copy(
            rows = listOf(nrUtPlan.rows[0], nrUtPlan.rows[1].copy(selected = true)),
        )
        val nrUtCommit = TableImportCommitter.commit(database, null, nrUtForceChecked.withTestCategories())
        assertEquals(2, nrUtCommit.importedCount)

        // 5. P1 #5: Legacy STATE_SAVED ALIPAY task merged with MEITUAN isolates scoped IDs; no-hint refund won't auto-link untyped DB expense
        val aliTime = tBase + 600_000L
        val aliLegTxId = foundation.ledger.saveExpense(
            ExpenseDraft("auto-r14-ali-cross", aliWalletId, 4800L, aliTime, 480, merchant = "美团优选"),
        )
        database.openHelper.writableDatabase.execSQL(
            "UPDATE business_transaction SET source = 'AUTOMATION' WHERE id = ?",
            arrayOf<Any>(aliLegTxId),
        )
        val aliLegTaskId = "task-r14-ali-cross-${UUID.randomUUID()}"
        val aliLegJson = AutomationDraftPayload(
            operationKey = "auto-r14-ali-cross",
            transactionType = "EXPENSE",
            amountMinor = 4800L,
            occurredAt = aliTime,
            utcOffsetMin = 480,
            timeEvidenced = true,
            merchant = "美团优选",
            tradeId = "20261129ALI900",
            observedAmountMinor = 4800L,
            observedMerchant = "美团优选",
            observedOccurredAt = aliTime,
            observedTransactionType = "EXPENSE",
            evidenceLines = listOf("账单详情", "美团优选", "-48.00", "交易订单号：20261129ALI900", "商家订单号：ALI_M_900"),
            linkedIdentities = listOf(LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, "20261129ALI900")),
        ).toJson()
        database.recognition().insertTask(
            RecognitionTask(
                id = aliLegTaskId,
                sourcePackage = AutomationPlatform.ALIPAY.primaryPackage,
                pageType = "PAYMENT_SUCCESS",
                state = RecognitionRepository.STATE_SAVED,
                captureAt = aliTime,
                extractedText = "账单详情\n美团优选\n-48.00\n交易订单号：20261129ALI900\n商家订单号：ALI_M_900",
                parsedJson = aliLegJson,
                savedTransactionId = aliLegTxId,
                baseTransactionVersion = 1L,
                createdAt = aliTime,
                updatedAt = aliTime,
            ),
        )
        database.recognition().insertIdentity(RecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, "20261129ALI900", aliLegTaskId, aliLegTxId))

        database.recognition().upsertCandidateIndex(dev.count.ledger.data.RecognitionCandidateIndex(
            aliLegTaskId, "ALIPAY", "EXPENSE", 4800L, 4800L, aliTime, true, aliTime, "美团优选",
        ))
        val mtMerge = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.MEITUAN.primaryPackage,
                capturedAtEpochMs = aliTime + 15_000L,
                rootClassName = "com.sankuai.meituan.pay.Mock",
                lines = listOf(
                    "支付成功", "美团优选", "实付 ¥48.00", "交易时间：2026-11-29 15:40:00",
                    "交易单号：MT_P_900", "订单编号：MT_M_900",
                ),
            ),
        ) as IngestResult.MergedDuplicate
        assertEquals(aliLegTaskId, mtMerge.taskId)

        val crossAliCsv = File(workDir, "ali-r14-cross-refund.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注",
                    "2026-11-29 15:45:00,退款,美团优选,部分退,收入,48.00,支付宝余额,退款成功,20261129ALI900_R1,,",
                    "2026-11-29 15:46:00,退款,无关店B,其他退,收入,12.00,支付宝余额,退款成功,20261129OTHER_R1,MT_M_900,",
                ).joinToString("\n"),
            )
        }
        val crossAliPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(crossAliCsv))
        assertEquals(aliLegTxId, (crossAliPlan.rows[0].refundTarget as RefundTarget.ExistingExpense).transactionId)
        assertTrue(crossAliPlan.rows[0].refundCandidates.first().exactIdentityMatch)
        assertTrue(crossAliPlan.rows[1].refundTarget == null)
        assertTrue(crossAliPlan.rows[1].refundCandidates.isEmpty())

        // 6. P1 #6: CJK quote currency column rejected end-to-end
        val cjkQuoteCsv = File(workDir, "r14-cjk-quote-currency.csv").apply {
            writeText(
                listOf(
                    "时间,类型,金额,账户,币种「ISO」",
                    "2026-11-29 17:00:00,支出,30.00,零钱,USD",
                ).joinToString("\n"),
            )
        }
        val cjkPlan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(cjkQuoteCsv))
        assertEquals(ImportRowKind.PARSE_ERROR, cjkPlan.rows.single().kind)
        assertTrue(cjkPlan.rows.single().selectionLocked)
        val forcedCjk = cjkPlan.copy(rows = listOf(cjkPlan.rows.single().copy(selected = true, accountResolution = AccountResolution.Existing(wxWalletId, "零钱"))))
        assertTrue(runCatching { TableImportCommitter.commit(database, null, forcedCjk) }.exceptionOrNull()?.message?.contains("非人民币") == true)
    }

    @Test
    fun legacyRefundTextKeepsMerchantAliasSeparateAndPrimaryRecaptureFindsNewDraft() = runBlocking {
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.ALIPAY, true)
        val day = LocalDate.of(2026, 11, 29)
        val offset = zone.rules.getOffset(day.atStartOfDay(zone).toInstant()).totalSeconds / 60
        val cases = listOf(
            Triple(AutomationPlatform.WECHAT, "商户单号", "交易单号"),
            Triple(AutomationPlatform.WECHAT, "交易单号", "退款单号"),
            Triple(AutomationPlatform.WECHAT, null, "退款单号"),
            Triple(AutomationPlatform.ALIPAY, "交易单号", "退款单号"),
            Triple(AutomationPlatform.ALIPAY, "退款单号", "交易单号"),
            Triple(AutomationPlatform.ALIPAY, "交易单号", "退款单号"),
            Triple(AutomationPlatform.ALIPAY, "退款单号", "交易单号"),
        )
        for ((index, case) in cases.withIndex()) {
            val (platform, oldLabel, newLabel) = case
            val minute = index * 5 + 10
            val at = day.atTime(15, minute).atZone(zone).toInstant().toEpochMilli()
            val isAlipay = platform == AutomationPlatform.ALIPAY
            val tradeId = if (isAlipay) "20261129${minute}_R1" else "WX20261129$minute"
            val oldId = "legacy-refund-$minute"
            val commonLines = buildList {
                addAll(listOf("账单详情", "历史退款店", "+30.00", "退款时间：2026-11-29 15:$minute:00"))
                addAll(if (isAlipay) listOf("退款成功", "退回余额宝") else listOf("当前状态", "已退款", "退回至：零钱"))
                if (index >= 5) add("商家订单号：$tradeId")
            }
            val oldPayload = AutomationDraftPayload(
                operationKey = oldId,
                transactionType = "REFUND",
                amountMinor = 3000L,
                occurredAt = at,
                utcOffsetMin = offset,
                timeEvidenced = true,
                tradeId = tradeId.takeIf { oldLabel != null },
                observedAmountMinor = 3000L,
                observedOccurredAt = at,
                observedTransactionType = "REFUND",
            )
            val json = org.json.JSONObject(oldPayload.toJson()).apply { remove("trade_id_is_primary_refund") }
            database.recognition().insertTask(
                RecognitionTask(
                    id = oldId,
                    sourcePackage = platform.primaryPackage,
                    pageType = "HISTORY_DETAIL",
                    state = RecognitionRepository.STATE_NEEDS_REVIEW,
                    captureAt = at,
                    extractedText = (commonLines + listOfNotNull(oldLabel?.let { "$it：$tradeId" })).joinToString("\n"),
                    parsedJson = json.toString(),
                    createdAt = at,
                    updatedAt = at,
                ),
            )
            database.recognition().insertIdentity(
                RecognitionIdentity(platform.id.uppercase(), RecognitionRepository.IDENTITY_REFUND_TRADE_ID, tradeId, oldId),
            )
            val snapshot = WeChatCaptureSnapshot(
                packageName = platform.primaryPackage,
                capturedAtEpochMs = at + 5_000L,
                rootClassName = if (isAlipay) "com.alipay.mobile.bill.detail.Mock" else "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = commonLines + "$newLabel：$tradeId",
            )
            val created = foundation.recognition.ingestSnapshot(snapshot) as IngestResult.CreatedDraft
            assertTrue(created.taskId != oldId)
            val oldTask = database.recognition().taskById(oldId)!!
            assertEquals(
                oldLabel == "退款单号",
                AutomationDraftPayload.fromJsonOrNull(oldTask.parsedJson, oldTask.extractedText)!!.tradeIdIsPrimaryRefundId,
            )
            if (newLabel == "退款单号") {
                val newTask = database.recognition().taskById(created.taskId)!!
                val newPayload = AutomationDraftPayload.fromJsonOrNull(newTask.parsedJson, newTask.extractedText)!!
                assertTrue(newPayload.tradeIdIsPrimaryRefundId)
                assertTrue(newPayload.advisoryNotice?.contains("退款别名") == true)
            }
            val recap = foundation.recognition.ingestSnapshot(
                snapshot.copy(capturedAtEpochMs = at + 10_000L),
            ) as IngestResult.MergedDuplicate
            assertEquals(created.taskId, recap.taskId)
        }
        assertEquals(14, database.recognition().allTasks().size)
        val at = day.atTime(16, 0).atZone(zone).toInstant().toEpochMilli()
        val shared = listOf(
            "账单详情", "同单退款店", "+30.00", "退款成功", "退回余额宝", "退款时间：2026-11-29 16:00:00",
            "商家订单号：ALI_REFUND_17001",
        )
        val snapshot = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.ALIPAY.primaryPackage,
            capturedAtEpochMs = at,
            rootClassName = "com.alipay.mobile.bill.detail.Mock",
            lines = shared + "退款单号：202611296001_R1",
        )
        val saved = foundation.recognition.ingestSnapshot(snapshot) as IngestResult.CreatedDraft
        val corroborated = foundation.recognition.ingestSnapshot(
            snapshot.copy(capturedAtEpochMs = at + 5_000L, lines = shared + "交易单号：202611296001_R1"),
        ) as IngestResult.MergedDuplicate
        assertEquals(saved.taskId, corroborated.taskId)
    }

    @Test
    fun groupCollectionSyntheticKeyRespectsOrderNumberRoles() = runBlocking {
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        val at = LocalDate.of(2026, 11, 29).atTime(16, 0).atZone(zone).toInstant().toEpochMilli()
        val common = listOf("李四发起的群收款", "共", "¥454.92", "，均摊为3份，每份金额", "¥151.64", "活动收款", "已支付", "2人已支付")
        val merchantSnapshot = WeChatCaptureSnapshot(
            capturedAtEpochMs = at,
            rootClassName = "com.tencent.mm.plugin.lite.ui.WxaLiteAppLiteUI",
            lines = common + "商户单号：WXGROUP15001",
        )
        val merchant = foundation.recognition.ingestSnapshot(merchantSnapshot) as IngestResult.CreatedDraft
        val platformSnapshot = merchantSnapshot.copy(
            capturedAtEpochMs = at + 75_000L,
            lines = common + "交易单号：WXGROUP15001",
        )
        val platform = foundation.recognition.ingestSnapshot(platformSnapshot) as IngestResult.CreatedDraft
        assertTrue(platform.taskId != merchant.taskId)
        for ((snapshot, taskId) in listOf(merchantSnapshot to merchant.taskId, platformSnapshot to platform.taskId)) {
            val recap = foundation.recognition.ingestSnapshot(
                snapshot.copy(capturedAtEpochMs = at + 150_000L),
            ) as IngestResult.MergedDuplicate
            assertEquals(taskId, recap.taskId)
        }
        assertEquals(2, database.recognition().allTasks().size)
    }

    @Test
    fun importedExpenseReverseLookupRequiresFullMerchantOrderNumber() = runBlocking {
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        foundation.saveAccount(null, "零钱", "WALLET", "500.00", "2026-10-01", "wallet", 0)
        val csv = File(workDir, "merchant-prefix.csv").apply {
            writeText(
                "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注\n" +
                    "2026-11-29 16:40:00,商户消费,同额店,商品,支出,25.00,零钱,支付成功,WX20261129150,M12345678A,\n",
            )
        }
        val plan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(csv))
        assertEquals(1, TableImportCommitter.commit(database, null, plan.withTestCategories()).importedCount)
        val at = LocalDate.of(2026, 11, 29).atTime(16, 40).atZone(zone).toInstant().toEpochMilli()
        val common = listOf("账单详情", "同额店", "-25.00", "支付成功", "支付时间：2026-11-29 16:40:00", "零钱")
        val capture = WeChatCaptureSnapshot(
            capturedAtEpochMs = at,
            rootClassName = "com.tencent.mm.plugin.mall.ui.Mock",
            lines = common + "商户单号：M12345678A",
        )
        assertEquals(IngestResult.Ignored("already_imported_trade_id"), foundation.recognition.ingestSnapshot(capture))
        assertTrue(
            foundation.recognition.ingestSnapshot(capture.copy(lines = common + "商户单号：M12345678")) is IngestResult.CreatedDraft,
        )
        val untimed = foundation.recognition.ingestSnapshot(
            capture.copy(
                capturedAtEpochMs = at + 86_400_000L,
                lines = capture.lines.filterNot { it.startsWith("支付时间") },
            ),
        ) as IngestResult.CreatedDraft
        val task = database.recognition().taskById(untimed.taskId)!!
        val payload = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)!!
        assertFalse(payload.timeEvidenced)
        assertTrue(payload.advisoryNotice?.contains("缺少交易时间") == true)
        foundation.recognition.dismissDraft(task.id, task.version)
        val remarks = listOf(
            listOf("备注：约定取货 2026-11-29 16:40:00"),
            listOf("付款备注", "支付时间：2026-11-29 16:40:00"),
        )
        for ((index, remarkLines) in remarks.withIndex()) {
            val remarkDated = foundation.recognition.ingestSnapshot(
                capture.copy(
                    capturedAtEpochMs = at + (index + 2) * 86_400_000L,
                    lines = capture.lines.flatMap { if (it.startsWith("支付时间")) remarkLines else listOf(it) },
                ),
            ) as IngestResult.CreatedDraft
            val remarkTask = database.recognition().taskById(remarkDated.taskId)!!
            val remarkPayload = AutomationDraftPayload.fromJsonOrNull(remarkTask.parsedJson, remarkTask.extractedText)!!
            assertTrue(remarkPayload.advisoryNotice?.contains("缺少交易时间") == true)
            foundation.recognition.dismissDraft(remarkTask.id, remarkTask.version)
        }
        val later = foundation.recognition.ingestSnapshot(
            capture.copy(
                capturedAtEpochMs = at + 120_000L,
                lines = capture.lines.map { it.replace("16:40:00", "16:42:00") },
            ),
        ) as IngestResult.CreatedDraft
        val laterTask = database.recognition().taskById(later.taskId)!!
        foundation.recognition.dismissDraft(laterTask.id, laterTask.version)
        val income = foundation.recognition.ingestSnapshot(
            capture.copy(
                capturedAtEpochMs = at,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.RemittanceDetailUI",
                lines = listOf("你已收款", "¥25.00", "已存入零钱", "转账时间：2026-11-29 16:40:00", "商户单号：M12345678A"),
            ),
        ) as IngestResult.CreatedDraft
        assertEquals("INCOME", income.transactionType)
    }

    @Test
    fun wechatCsvDoesNotLockAnotherRefundWhenItsOfficialNumberEqualsTheMerchantNumber() = runBlocking {
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.WECHAT, true)
        foundation.saveAccount(null, "零钱", "WALLET", "500.00", "2026-10-01", "wallet", 0)
        val at = LocalDate.of(2026, 11, 29).atTime(16, 50).atZone(zone).toInstant().toEpochMilli()
        val observed = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                capturedAtEpochMs = at,
                rootClassName = "com.tencent.mm.plugin.remittance.ui.Mock",
                lines = listOf(
                    "账单详情", "同额退款店", "+30.00", "当前状态", "已退款", "退回至：零钱",
                    "退款时间：2026-11-29 16:50:00", "退款单号：WXREFUND16001", "商户单号：WXREFUND16002",
                ),
            ),
        )
        assertTrue(observed is IngestResult.CreatedDraft)
        val csv = File(workDir, "refund-merchant-collision.csv").apply {
            writeText(
                "交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注\n" +
                    "2026-11-29 16:50:10,退款,同额退款店,商品退款,收入,30.00,零钱,已存入零钱,WXREFUND16002,WXREFUND16002,\n",
            )
        }
        val plan = TableImportPlanner.buildInitialPlan(database, TableImportParsers.parseSpreadsheetFile(csv))
        val row = plan.rows.single()
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, row.kind)
        assertFalse(row.selectionLocked)
        assertFalse(row.selected)
        assertEquals(1, TableImportCommitter.commit(database, null, plan.copy(rows = listOf(row.copy(selected = true)))).importedCount)
    }

    @Test
    fun pendingLegacyDraftKeepsHostEvidenceAcrossPlatformMergeAndSave() = runBlocking {
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.ALIPAY, true)
        foundation.setPlatformAutoRecordEnabled(AutomationPlatform.MEITUAN, true)
        val walletId = foundation.saveAccount(null, "支付宝余额", "WALLET", "500.00", "2026-10-01", "wallet", 0)
        val at = LocalDate.of(2026, 11, 29).atTime(17, 0).atZone(zone).toInstant().toEpochMilli()
        val hostTrade = "ALI20261129151"
        val hostMerchant = "ALI_MERCHANT_151"
        val commerceTrade = "MEITUAN20261129151"
        val commerceMerchant = "MEITUAN_MERCHANT_151"
        val taskId = "legacy-pending-alipay"
        val oldPayload = AutomationDraftPayload(
            operationKey = taskId,
            transactionType = "EXPENSE",
            amountMinor = 4800L,
            occurredAt = at,
            utcOffsetMin = 480,
            timeEvidenced = true,
            merchant = "美团优选",
            observedMerchant = "美团优选",
            observedAmountMinor = 4800L,
            observedOccurredAt = at,
            observedTransactionType = "EXPENSE",
        )
        database.recognition().insertTask(
            RecognitionTask(
                id = taskId,
                sourcePackage = AutomationPlatform.ALIPAY.primaryPackage,
                pageType = "PAYMENT_SUCCESS",
                state = RecognitionRepository.STATE_NEEDS_REVIEW,
                captureAt = at,
                extractedText = "美团优选\n交易订单号：$hostTrade\n商家订单号：$hostMerchant",
                parsedJson = oldPayload.toJson(),
                createdAt = at,
                updatedAt = at,
            ),
        )
        database.recognition().upsertCandidateIndex(dev.count.ledger.data.RecognitionCandidateIndex(
            taskId, "ALIPAY", "EXPENSE", 4800L, 4800L, at, true, at, "美团优选",
        ))
        val capture = WeChatCaptureSnapshot(
            packageName = AutomationPlatform.MEITUAN.primaryPackage,
            capturedAtEpochMs = at + 15_000L,
            rootClassName = "com.sankuai.meituan.pay.Mock",
            lines = listOf(
                "支付成功", "美团优选", "实付 ¥48.00", "交易时间：2026-11-29 17:00:00",
                "交易单号：$commerceTrade", "订单编号：$commerceMerchant",
            ),
        )
        val merged = foundation.recognition.ingestSnapshot(capture) as IngestResult.MergedDuplicate
        assertEquals(taskId, merged.taskId)
        val task = database.recognition().taskById(taskId)!!
        val payload = AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)!!
        assertEquals(null, payload.tradeId)
        assertEquals(setOf(ScopedTradeId("ALIPAY", hostTrade), ScopedTradeId("MEITUAN", commerceTrade)), payload.scopedPlatformTradeIds.toSet())
        assertEquals(setOf(ScopedTradeId("ALIPAY", hostMerchant), ScopedTradeId("MEITUAN", commerceMerchant)), payload.scopedMerchantOrderNos.toSet())
        val transactionId = foundation.recognition.confirmDraft(task.id, task.version, payload.copy(categoryId = expenseCategory(), accountId = walletId))
        val csv = File(workDir, "alipay-cross-platform.csv").apply {
            writeText(
                listOf(
                    "交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注",
                    "2026-11-29 17:00:00,购物,美团优选,买菜,支出,48.00,支付宝余额,交易成功,$hostTrade,,",
                    "2026-11-29 17:10:00,购物,另一店,买菜,支出,68.00,支付宝余额,交易成功,$commerceTrade,,",
                    "2026-11-29 17:15:00,退款,美团优选,退款,收入,48.00,支付宝余额,退款成功,${hostTrade}_R1,,",
                ).joinToString("\n"),
            )
        }
        val parsed = TableImportParsers.parseSpreadsheetFile(csv)
        val plan = TableImportPlanner.buildInitialPlan(database, parsed)
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, plan.rows[0].kind)
        assertEquals(ImportRowKind.NORMAL, plan.rows[1].kind)
        assertEquals(transactionId, (plan.rows[2].refundTarget as RefundTarget.ExistingExpense).transactionId)
        assertTrue(plan.rows[2].refundCandidates.first().exactIdentityMatch)

        val ledgerDao = database.ledger()
        foundation.ledger.softDelete(transactionId, ledgerDao.originalTransaction(transactionId)!!.checked().version)
        foundation.ledger.restore(transactionId, ledgerDao.originalTransaction(transactionId)!!.checked().version)
        assertEquals(transactionId, database.recognition().findIdentity("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, hostTrade)?.transactionId)
        val lateRecapture = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = at + 75_000L,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf("账单详情", "美团优选", "-48.00", "交易成功", "支付宝交易号：$hostTrade", "支付宝余额"),
            ),
        ) as IngestResult.MergedDuplicate
        assertEquals(taskId, lateRecapture.taskId)

        val saved = database.recognition().taskById(taskId)!!
        val savedPayload = AutomationDraftPayload.fromJsonOrNull(saved.parsedJson, saved.extractedText)!!
        val olderMixedPayload = savedPayload.copy(
            tradeId = commerceTrade,
            scopedPlatformTradeIds = emptyList(),
            scopedMerchantOrderNos = emptyList(),
        ).withLinkedIdentities(listOf(LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, hostTrade)))
        database.recognition().updateTaskParsedJson(
            saved.id, saved.version, saved.version + 1L, olderMixedPayload.toJson(), at,
        )
        val legacyPlan = TableImportPlanner.buildInitialPlan(database, parsed)
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, legacyPlan.rows[0].kind)
        assertEquals(ImportRowKind.NORMAL, legacyPlan.rows[1].kind)
        assertEquals(transactionId, (legacyPlan.rows[2].refundTarget as RefundTarget.ExistingExpense).transactionId)
        val recapture = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = at + 1_000L,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf(
                    "账单详情", "美团优选", "-48.00", "交易成功", "付款时间：2026-11-29 17:00:00",
                    "交易订单号：$hostTrade", "支付宝余额",
                ),
            ),
        ) as IngestResult.MergedDuplicate
        assertEquals(taskId, recapture.taskId)
        val txVersion = database.ledger().originalTransaction(transactionId)!!.checked().version
        foundation.ledger.softDelete(transactionId, txVersion)
        foundation.ledger.restore(transactionId, database.ledger().originalTransaction(transactionId)!!.checked().version)
        assertEquals(null, database.recognition().findIdentity("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, commerceTrade))

        val directId = "legacy-direct-alipay"
        val directTrade = "ALI20261129180"
        val directAt = at + 600_000L
        val directPayload = oldPayload.copy(
            operationKey = directId,
            occurredAt = directAt,
            observedOccurredAt = directAt,
            accountId = walletId, categoryId = expenseCategory(),
        )
        database.recognition().insertTask(
            RecognitionTask(
                id = directId,
                sourcePackage = AutomationPlatform.ALIPAY.primaryPackage,
                pageType = "PAYMENT_SUCCESS",
                state = RecognitionRepository.STATE_NEEDS_REVIEW,
                captureAt = directAt,
                extractedText = "美团优选\n交易订单号：$directTrade",
                parsedJson = directPayload.toJson(),
                createdAt = directAt,
                updatedAt = directAt,
            ),
        )
        val directTx = foundation.recognition.confirmDraft(directId, 1L, directPayload)
        assertEquals(directTx, database.recognition().findIdentity("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, directTrade)?.transactionId)

        val directSaved = database.recognition().taskById(directId)!!
        // Simulate a legacy save without a scoped array or an identity for this number.
        database.recognition().updateTaskParsedJson(directId, directSaved.version, directSaved.version + 1L, directPayload.toJson(), directAt)
        database.recognition().deleteIdentitiesForTask(directId)
        assertEquals(null, database.recognition().findIdentity("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, directTrade))
        foundation.ledger.softDelete(directTx, ledgerDao.originalTransaction(directTx)!!.checked().version)
        foundation.ledger.restore(directTx, ledgerDao.originalTransaction(directTx)!!.checked().version)
        assertEquals(directTx, database.recognition().findIdentity("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, directTrade)?.transactionId)
        val directRecapture = foundation.recognition.ingestSnapshot(
            WeChatCaptureSnapshot(
                packageName = AutomationPlatform.ALIPAY.primaryPackage,
                capturedAtEpochMs = directAt + 75_000L,
                rootClassName = "com.alipay.mobile.bill.detail.Mock",
                lines = listOf("账单详情", "美团优选", "-48.00", "交易成功", "支付宝交易号：$directTrade", "支付宝余额"),
            ),
        ) as IngestResult.MergedDuplicate
        assertEquals(directId, directRecapture.taskId)
    }

    @Test
    fun restoringLegacyWalletExpenseUsesMerchantLabelInExtractedText() = runBlocking {
        val wallet = foundation.saveAccount(null, "零钱", "WALLET", "500.00", "2026-10-01", "wallet", 0)
        val at = LocalDate.of(2026, 11, 29).atTime(17, 10).atZone(zone).toInstant().toEpochMilli()
        val taskId = "legacy-wallet-merchant"
        val order = "WXMERCHANT15002"
        val commerceOrder = "MEITUAN_ORDER_152"
        val transactionId = foundation.ledger.saveExpense(ExpenseDraft(taskId, wallet, 2000L, at, 480))
        database.openHelper.writableDatabase.execSQL(
            "UPDATE business_transaction SET source = 'AUTOMATION' WHERE id = ?",
            arrayOf<Any>(transactionId),
        )
        val payload = AutomationDraftPayload(
            operationKey = taskId,
            transactionType = "EXPENSE",
            amountMinor = 2000L,
            occurredAt = at,
            utcOffsetMin = 480,
            tradeId = order,
            observedTransactionType = "EXPENSE",
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_TRADE_ID, order),
                LinkedRecognitionIdentity("MEITUAN", RecognitionRepository.IDENTITY_TRADE_ID, commerceOrder),
            ),
        )
        database.recognition().insertTask(
            RecognitionTask(
                id = taskId,
                sourcePackage = AutomationPlatform.WECHAT.primaryPackage,
                pageType = "PAYMENT_SUCCESS",
                state = RecognitionRepository.STATE_SAVED,
                savedTransactionId = transactionId,
                baseTransactionVersion = 1L,
                captureAt = at,
                extractedText = "账单详情\n商户单号：$order\n交易单号：$commerceOrder",
                parsedJson = payload.toJson(),
                createdAt = at,
                updatedAt = at,
            ),
        )
        database.recognition().insertIdentity(
            RecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_TRADE_ID, order, taskId, transactionId),
        )
        foundation.ledger.softDelete(transactionId, database.ledger().originalTransaction(transactionId)!!.checked().version)
        foundation.ledger.restore(transactionId, database.ledger().originalTransaction(transactionId)!!.checked().version)
        assertEquals(null, database.recognition().findIdentity("WECHAT", RecognitionRepository.IDENTITY_TRADE_ID, order))
        assertAlias(taskId, "WECHAT", RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO, order)
        assertEquals(transactionId, database.recognition().taskById(taskId)?.savedTransactionId)
        assertEquals(null, database.recognition().findIdentity("WECHAT", RecognitionRepository.IDENTITY_TRADE_ID, commerceOrder))
        assertEquals(transactionId, database.recognition().findIdentity("MEITUAN", RecognitionRepository.IDENTITY_TRADE_ID, commerceOrder)?.transactionId)
    }
}
