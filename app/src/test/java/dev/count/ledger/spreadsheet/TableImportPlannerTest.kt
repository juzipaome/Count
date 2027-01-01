package dev.count.ledger.spreadsheet

import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.DraftFieldKeys
import dev.count.ledger.automation.LinkedRecognitionIdentity
import dev.count.ledger.automation.ScopedTradeId
import dev.count.ledger.data.Account
import dev.count.ledger.data.BusinessTransaction
import dev.count.ledger.data.Category
import dev.count.ledger.data.LedgerEntrySummary
import dev.count.ledger.data.OperationKeyState
import dev.count.ledger.data.RecognitionRepository
import dev.count.ledger.data.RecognitionTaskPayloadRow
import dev.count.ledger.data.TradeIdentityState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TableImportPlannerTest {
    private val zone = ZoneId.systemDefault()
    private val opening20261101 = LocalDate.of(2026, 11, 1).atStartOfDay(zone).toInstant().toEpochMilli()
    private val txTime20261115 = LocalDate.of(2026, 11, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private val txTime20261020 = LocalDate.of(2026, 10, 20).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()

    private val wechatAccount = Account(id = 1L, name = "微信零钱", accountType = "WALLET", openingMinor = 10000L, openingAt = opening20261101, version = 1L)
    private val foodParent = Category(id = 10L, parentId = null, direction = "EXPENSE", name = "餐饮美食")
    private val mealChild = Category(id = 11L, parentId = 10L, direction = "EXPENSE", name = "三餐正餐")

    @Test
    fun detectsStrongDuplicatesAcrossDbTrashAndRecognitionIdentity() {
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = listOf(foodParent, mealChild),
            operationKeyStates = mapOf(
                ImportOperationKeys.forWeChat("T_LIVE", false) to OperationKeyState(100L, ImportOperationKeys.forWeChat("T_LIVE", false), false),
                ImportOperationKeys.forWeChat("T_TRASH", false) to OperationKeyState(101L, ImportOperationKeys.forWeChat("T_TRASH", false), true),
            ),
            tradeIdentities = listOf(
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_TRADE_ID,
                    identityValue = "T_AUTO",
                    taskState = "SAVED",
                    transactionId = 200L,
                    transactionDeleted = false,
                    taskParsedJson = AutomationDraftPayload(
                        operationKey = "auto-wx-t-auto",
                        transactionType = "EXPENSE",
                        amountMinor = 3000L,
                        occurredAt = txTime20261115,
                        utcOffsetMin = 480,
                        timeEvidenced = true,
                        tradeId = "T_AUTO",
                        platformTradeIds = listOf("T_AUTO"),
                    ).toJson(),
                    taskExtractedText = "交易单号：T_AUTO",
                ),
            ),
            liveSummaries = emptyList(),
        )

        val parsed = ParsedSpreadsheet(
            format = ImportSourceFormat.WECHAT_PAY,
            fileName = "wechat.csv",
            sheetName = "CSV",
            rows = listOf(
                ParsedImportRow(0, 2, ImportRowKind.NORMAL, "EXPENSE", txTime20261115, 480, "EXACT", 1000L, accountRaw = "零钱", officialTradeId = "T_LIVE"),
                ParsedImportRow(1, 3, ImportRowKind.NORMAL, "EXPENSE", txTime20261115, 480, "EXACT", 2000L, accountRaw = "零钱", officialTradeId = "T_TRASH"),
                ParsedImportRow(2, 4, ImportRowKind.NORMAL, "EXPENSE", txTime20261115, 480, "EXACT", 3000L, accountRaw = "零钱", officialTradeId = "T_AUTO"),
                ParsedImportRow(3, 5, ImportRowKind.NORMAL, "EXPENSE", txTime20261115, 480, "EXACT", 4000L, accountRaw = "零钱", officialTradeId = "T_NEW"),
                ParsedImportRow(4, 6, ImportRowKind.NORMAL, "EXPENSE", txTime20261115, 480, "EXACT", 4000L, accountRaw = "零钱", officialTradeId = "T_NEW"),
            ),
        )

        val plan = TableImportPlanner.buildInitialPlan(snapshot, parsed, batchId = "b1")
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, plan.rows[0].kind)
        assertTrue(plan.rows[0].selectionLocked)
        assertFalse(plan.rows[0].selected)

        assertEquals(ImportRowKind.DUPLICATE_TRASH, plan.rows[1].kind)
        assertTrue(plan.rows[1].selectionLocked)
        assertFalse(plan.rows[1].selected)

        assertEquals(ImportRowKind.DUPLICATE_EXISTING, plan.rows[2].kind)
        assertTrue(plan.rows[2].selectionLocked)

        assertEquals(ImportRowKind.NORMAL, plan.rows[3].kind)
        assertTrue(plan.rows[3].selected)
        assertEquals(AccountResolution.Existing(1L, "微信零钱"), plan.rows[3].accountResolution)

        assertEquals(ImportRowKind.DUPLICATE_EXISTING, plan.rows[4].kind)
        assertTrue(plan.rows[4].selectionLocked)
    }

    @Test
    fun detectsSuspectedDuplicateWithoutTradeIdWithinFiveMinutes() {
        val existingTx = BusinessTransaction(
            id = 55L,
            operationKey = "manual-1",
            type = "EXPENSE",
            settlementMinor = 2500L,
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timePrecision = "MINUTE",
            categoryId = 11L,
            merchant = "星巴克",
            source = "MANUAL",
            createdAt = txTime20261115,
            updatedAt = txTime20261115,
        )
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = listOf(foodParent, mealChild),
            operationKeyStates = emptyMap(),
            tradeIdentities = emptyList(),
            liveSummaries = listOf(
                LedgerEntrySummary(
                    transaction = existingTx,
                    settlementType = "integer",
                    discountType = "integer",
                    feeType = "integer",
                    categoryName = "三餐正餐",
                    categoryIconKey = null,
                    categoryColorArgb = null,
                    accountName = "微信零钱",
                    singleAccountId = 1L,
                    targetAccountName = null,
                    transferFromAccountId = null,
                    transferToAccountId = null,
                ),
            ),
        )
        val parsed = ParsedSpreadsheet(
            format = ImportSourceFormat.COUNT_TEMPLATE,
            fileName = "count.xlsx",
            sheetName = "账单明细",
            rows = listOf(
                ParsedImportRow(0, 2, ImportRowKind.NORMAL, "EXPENSE", txTime20261115 + 120_000L, 480, "MINUTE", 2500L, accountRaw = "微信零钱", merchant = "星巴克"),
                ParsedImportRow(1, 3, ImportRowKind.NORMAL, "EXPENSE", txTime20261115 + 600_000L, 480, "MINUTE", 2500L, accountRaw = "微信零钱", merchant = "星巴克"),
            ),
        )

        val plan = TableImportPlanner.buildInitialPlan(snapshot, parsed, batchId = "b2")
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, plan.rows[0].kind)
        assertFalse(plan.rows[0].selected)
        assertFalse(plan.rows[0].selectionLocked)

        assertEquals(ImportRowKind.NORMAL, plan.rows[1].kind)
        assertTrue(plan.rows[1].selected)
    }

    @Test
    fun matchesRefundsAndSwitchesModesCorrectly() {
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = emptyMap(),
            tradeIdentities = emptyList(),
            liveSummaries = emptyList(),
        )
        val parsed = ParsedSpreadsheet(
            format = ImportSourceFormat.WECHAT_PAY,
            fileName = "wechat.csv",
            sheetName = "CSV",
            rows = listOf(
                ParsedImportRow(0, 2, ImportRowKind.NORMAL, "EXPENSE", txTime20261115, 480, "EXACT", 8800L, accountRaw = "零钱", merchant = "盒马", officialTradeId = "WX1"),
                ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 3_600_000L, 480, "EXACT", 8800L, accountRaw = "零钱", merchant = "盒马", officialTradeId = "WX1_R", originalTradeIdHint = "WX1"),
            ),
        )

        val plan = TableImportPlanner.buildInitialPlan(snapshot, parsed, batchId = "b3")
        val refundRow = plan.rows[1]
        assertTrue(refundRow.selected)
        assertEquals(RefundHandlingMode.LINK_EXPENSE, refundRow.refundMode)
        assertTrue(refundRow.refundTarget is RefundTarget.BatchRow)
        assertEquals(0, (refundRow.refundTarget as RefundTarget.BatchRow).rowIndex)
        assertEquals("REFUND", refundRow.effectiveType())

        val asIncomePlan = TableImportPlanner.applyGlobalRefundMode(plan, RefundHandlingMode.AS_INCOME)
        assertTrue(asIncomePlan.rows[1].selected)
        assertEquals("INCOME", asIncomePlan.rows[1].effectiveType())

        val skipPlan = TableImportPlanner.applyGlobalRefundMode(plan, RefundHandlingMode.SKIP)
        assertFalse(skipPlan.rows[1].selected)
    }

    @Test
    fun computesOpeningRequirementsOnlyForExistingAccountsWithEarlierRows() {
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = emptyMap(),
            tradeIdentities = emptyList(),
            liveSummaries = emptyList(),
        )
        val parsed = ParsedSpreadsheet(
            format = ImportSourceFormat.COUNT_TEMPLATE,
            fileName = "count.xlsx",
            sheetName = "账单明细",
            rows = listOf(
                ParsedImportRow(0, 2, ImportRowKind.NORMAL, "EXPENSE", txTime20261020, 480, "MINUTE", 1500L, accountRaw = "微信零钱"),
                ParsedImportRow(1, 3, ImportRowKind.NORMAL, "EXPENSE", txTime20261020, 480, "MINUTE", 2500L, accountRaw = "未知新卡"),
            ),
        )
        var plan = TableImportPlanner.buildInitialPlan(snapshot, parsed, batchId = "b4")
        plan = TableImportPlanner.createAllMissingAccounts(plan)
        val reqs = TableImportPlanner.computeOpeningRequirements(plan, snapshot.accounts)
        assertEquals(1, reqs.size)
        assertEquals(1L, reqs[0].account.id)
        assertEquals(txTime20261020, reqs[0].earliestOccurredAt)
        assertNotNull(plan.missingAccounts["未知新卡"]?.resolution as? AccountResolution.CreateNew)
        assertNull(reqs.firstOrNull { it.account.name == "未知新卡" })
    }

    @Test
    fun refundPrefersExactTradeIdOverCloserHeuristicAndPreservesDeselectionsOnModeSwitch() {
        val dbTradeExpense = BusinessTransaction(
            id = 500L,
            operationKey = "auto-rec-op-500",
            type = "EXPENSE",
            settlementMinor = 5000L,
            occurredAt = txTime20261115 - 3_600_000L,
            utcOffsetMin = 480,
            timePrecision = "EXACT",
            merchant = "盒马门店A",
            source = "AUTOMATION",
            createdAt = txTime20261115,
            updatedAt = txTime20261115,
        )
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = emptyMap(),
            tradeIdentities = listOf(
                TradeIdentityState(
                    namespace = "ALIPAY",
                    identityKind = RecognitionRepository.IDENTITY_TRADE_ID,
                    identityValue = "ALI_ORIG_500",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 500L,
                    transactionDeleted = false,
                    taskExtractedText = "支付宝交易号：ALI_ORIG_500",
                ),
            ),
            liveSummaries = listOf(
                LedgerEntrySummary(
                    transaction = dbTradeExpense,
                    settlementType = "integer",
                    discountType = "integer",
                    feeType = "integer",
                    categoryName = null,
                    categoryIconKey = null,
                    categoryColorArgb = null,
                    accountName = "微信零钱",
                    singleAccountId = 1L,
                    targetAccountName = null,
                    transferFromAccountId = null,
                    transferToAccountId = null,
                ),
            ),
        )
        val parsed = ParsedSpreadsheet(
            format = ImportSourceFormat.ALIPAY,
            fileName = "alipay.csv",
            sheetName = "CSV",
            rows = listOf(
                // Closer timestamp same-merchant expense with DIFFERENT trade ID -> heuristic only
                ParsedImportRow(0, 2, ImportRowKind.NORMAL, "EXPENSE", txTime20261115 - 600_000L, 480, "EXACT", 5000L, accountRaw = "微信零钱", merchant = "盒马", officialTradeId = "ALI_OTHER"),
                // Unchecked credit expense with same merchant -> MUST NOT be auto-linked to refund!
                ParsedImportRow(1, 3, ImportRowKind.CREDIT_CHANNEL, "EXPENSE", txTime20261115 - 300_000L, 480, "EXACT", 3000L, accountRaw = "花呗", merchant = "星巴克", officialTradeId = "ALI_CR_1", isCreditChannel = true),
                // Refund whose originalTradeIdHint points to DB P6 expense 500L ("盒马门店A"), while batch row 0 matches merchant "盒马" heuristically and is closer
                ParsedImportRow(2, 4, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 5000L, accountRaw = "微信零钱", merchant = "盒马", officialTradeId = "ALI_ORIG_500_R1", originalTradeIdHint = "ALI_ORIG_500"),
                // Refund suspected duplicate vs nothing? Make it explicitly suspected dup by putting 2 identical rows without IDs, OR mark a credit refund
                ParsedImportRow(3, 5, ImportRowKind.CREDIT_CHANNEL, "REFUND", txTime20261115 + 1000L, 480, "EXACT", 3000L, accountRaw = "花呗", merchant = "星巴克", officialTradeId = "ALI_CR_1_R1", originalTradeIdHint = "ALI_CR_1", isCreditChannel = true),
            ),
        )

        var plan = TableImportPlanner.buildInitialPlan(snapshot, parsed, batchId = "b5")
        // Row 2 MUST pick DB 500L via official P6 identity (exactIdentityMatch = true), NOT closer heuristic row 0!
        val refundTarget = plan.rows[2].refundTarget
        assertTrue(refundTarget is RefundTarget.ExistingExpense)
        assertEquals(500L, (refundTarget as RefundTarget.ExistingExpense).transactionId)
        assertTrue(plan.rows[2].refundCandidates.first().exactIdentityMatch)

        // Row 3 refund MUST NOT auto-link unchecked credit expense row 1!
        assertNull(plan.rows[3].refundTarget)
        assertFalse(plan.rows[3].selected)

        // Even if user maps Row 3 to an existing asset account, global mode change must preserve unchecked selection unless user checks it
        plan = TableImportPlanner.updateRow(plan, 3) { it.copy(accountResolution = AccountResolution.Existing(1L, "微信零钱")) }
        plan = TableImportPlanner.applyGlobalRefundMode(plan, RefundHandlingMode.AS_INCOME)
        assertFalse(plan.rows[3].selected)
        plan = TableImportPlanner.applyGlobalRefundMode(plan, RefundHandlingMode.LINK_EXPENSE)
        assertEquals(500L, (plan.rows[2].refundTarget as RefundTarget.ExistingExpense).transactionId)
        assertFalse(plan.rows[3].selected)
    }

    @Test
    fun weakDedupChecksBothTransferEndpointsBlocksInvalidEditedSignAndUsesDeviceTimezoneForNewAccounts() {
        val bankB = Account(id = 2L, name = "招行卡", accountType = "BANK", openingMinor = 10000L, openingAt = opening20261101, version = 1L)
        val bankC = Account(id = 3L, name = "工行卡", accountType = "BANK", openingMinor = 10000L, openingAt = opening20261101, version = 1L)
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount, bankB, bankC),
            categories = emptyList(),
            operationKeyStates = emptyMap(),
            tradeIdentities = emptyList(),
            liveSummaries = emptyList(),
        )

        // 1. Two transfers within 5 min from same source with same amount to DIFFERENT destinations -> NOT suspected duplicates!
        val parsed = ParsedSpreadsheet(
            format = ImportSourceFormat.COUNT_TEMPLATE,
            fileName = "transfer.xlsx",
            sheetName = "账单明细",
            rows = listOf(
                ParsedImportRow(0, 2, ImportRowKind.NORMAL, "TRANSFER", txTime20261115, 480, "MINUTE", 5000L, accountRaw = "微信零钱", targetAccountRaw = "招行卡"),
                ParsedImportRow(1, 3, ImportRowKind.NORMAL, "TRANSFER", txTime20261115 + 60_000L, 480, "MINUTE", 5000L, accountRaw = "微信零钱", targetAccountRaw = "工行卡"),
                // Cross-offset row (utcOffsetMin = -300 -> 2026-11-15 23:00-05:00) on unknown new account -> openingDate must use device zone
                ParsedImportRow(2, 4, ImportRowKind.NORMAL, "EXPENSE", Instant.parse("2026-11-16T04:00:00Z").toEpochMilli(), -300, "MINUTE", 1000L, accountRaw = "跨境新卡"),
                // Negative adjustment later flipped by user to EXPENSE -> must be caught by validation blockers
                ParsedImportRow(3, 5, ImportRowKind.NORMAL, "ADJUSTMENT", txTime20261115, 480, "MINUTE", -2000L, accountRaw = "微信零钱"),
            ),
        )

        var plan = TableImportPlanner.buildInitialPlan(snapshot, parsed, batchId = "b6")
        assertEquals(ImportRowKind.NORMAL, plan.rows[0].kind)
        assertEquals(ImportRowKind.NORMAL, plan.rows[1].kind)
        assertTrue(plan.rows[1].selected)

        // Flip negative adjustment to EXPENSE -> blocker triggered!
        plan = TableImportPlanner.updateRow(plan, 3) { it.copy(type = "EXPENSE") }
        val blockers = TableImportPlanner.computeValidationBlockers(plan)
        assertTrue(blockers.any { it.contains("金额符号不匹配") })

        // New account earliestDate uses device ZoneId so CreateNew.openingDate validation always passes even across timezones
        val expectedLocalDate = Instant.parse("2026-11-16T04:00:00Z").atZone(ZoneId.systemDefault()).toLocalDate()
        assertEquals(expectedLocalDate, plan.missingAccounts["跨境新卡"]?.earliestDate)
    }

    @Test
    fun conflictingOfficialIdBlocksAutoLinkWhileUnidentifiedManualExpenseStillAutoLinks() {
        val dbTradeExpense = BusinessTransaction(
            id = 601L,
            operationKey = "auto-rec-op-601",
            type = "EXPENSE",
            settlementMinor = 5000L,
            occurredAt = txTime20261115 - 3_600_000L,
            utcOffsetMin = 480,
            timePrecision = "EXACT",
            merchant = "盒马",
            source = "AUTOMATION",
            createdAt = txTime20261115,
            updatedAt = txTime20261115,
        )
        val dbManualExpense = BusinessTransaction(
            id = 602L,
            operationKey = "manual-op-602",
            type = "EXPENSE",
            settlementMinor = 4200L,
            occurredAt = txTime20261115 - 1_800_000L,
            utcOffsetMin = 480,
            timePrecision = "EXACT",
            merchant = "肯德基",
            source = "MANUAL",
            createdAt = txTime20261115,
            updatedAt = txTime20261115,
        )
        fun summaryOf(tx: BusinessTransaction) = LedgerEntrySummary(
            transaction = tx,
            settlementType = "integer",
            discountType = "integer",
            feeType = "integer",
            categoryName = null,
            categoryIconKey = null,
            categoryColorArgb = null,
            accountName = "微信零钱",
            singleAccountId = 1L,
            targetAccountName = null,
            transferFromAccountId = null,
            transferToAccountId = null,
        )
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = emptyMap(),
            tradeIdentities = listOf(
                TradeIdentityState(
                    namespace = "ALIPAY",
                    identityKind = RecognitionRepository.IDENTITY_TRADE_ID,
                    identityValue = "ALI_B_DB",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 601L,
                    transactionDeleted = false,
                ),
            ),
            liveSummaries = listOf(summaryOf(dbTradeExpense), summaryOf(dbManualExpense)),
        )
        val parsed = ParsedSpreadsheet(
            format = ImportSourceFormat.ALIPAY,
            fileName = "conflict.csv",
            sheetName = "CSV",
            rows = listOf(
                // Same merchant "瑞幸" as batch refund below, but DIFFERENT officialTradeId ALI_B_BATCH
                ParsedImportRow(0, 2, ImportRowKind.NORMAL, "EXPENSE", txTime20261115 - 600_000L, 480, "EXACT", 3500L, accountRaw = "微信零钱", merchant = "瑞幸", officialTradeId = "ALI_B_BATCH"),
                // Refund hints ALI_A_BATCH; batch expense is ALI_B_BATCH -> must NOT auto-link
                ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3500L, accountRaw = "微信零钱", merchant = "瑞幸", officialTradeId = "ALI_A_BATCH_R1", originalTradeIdHint = "ALI_A_BATCH"),
                // Refund hints ALI_A_DB; DB expense 601L has ALI_B_DB -> must NOT auto-link
                ParsedImportRow(2, 4, ImportRowKind.REFUND, "REFUND", txTime20261115 + 60_000L, 480, "EXACT", 5000L, accountRaw = "微信零钱", merchant = "盒马", officialTradeId = "ALI_A_DB_R1", originalTradeIdHint = "ALI_A_DB"),
                // Refund hints ALI_C; only DB 602L ("MANUAL", empty knownTradeIds) matches merchant & exact amount -> allowed to auto-link
                ParsedImportRow(3, 5, ImportRowKind.REFUND, "REFUND", txTime20261115 + 120_000L, 480, "EXACT", 4200L, accountRaw = "微信零钱", merchant = "肯德基", officialTradeId = "ALI_C_R1", originalTradeIdHint = "ALI_C"),
            ),
        )

        val plan = TableImportPlanner.buildInitialPlan(snapshot, parsed, batchId = "b7")
        assertNull(plan.rows[1].refundTarget)
        assertTrue(plan.rows[1].refundCandidates.isNotEmpty())
        assertTrue(plan.rows[1].refundCandidates.none { it.highConfidence })
        assertTrue(plan.rows[1].refundCandidates.any { it.matchReason.contains("单号不同") })

        assertNull(plan.rows[2].refundTarget)
        assertTrue(plan.rows[2].refundCandidates.isNotEmpty())
        assertTrue(plan.rows[2].refundCandidates.none { it.highConfidence })
        assertTrue(plan.rows[2].refundCandidates.any { it.matchReason.contains("单号不同") })

        val manualTarget = plan.rows[3].refundTarget as? RefundTarget.ExistingExpense
        assertNotNull(manualTarget)
        assertEquals(602L, manualTarget!!.transactionId)
    }

    @Test
    fun accountMappingPropagatesManualCreateNewChecksBlockersPreservesManualOverridesAndHandlesMixedTransfer() {
        val archivedAccount = Account(
            id = 9L,
            name = "停用老卡",
            accountType = "BANK",
            openingMinor = 0L,
            openingAt = opening20261101,
            archived = true,
            version = 1L,
        )
        val shoppingCat = Category(
            id = 100L,
            name = "购物",
            direction = "EXPENSE",
            parentId = null,
            iconKey = null,
            sortOrder = 0,
            archived = false,
        )
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount, archivedAccount),
            categories = listOf(shoppingCat),
            operationKeyStates = emptyMap(),
            tradeIdentities = emptyList(),
            liveSummaries = emptyList(),
        )
        val parsed = ParsedSpreadsheet(
            format = ImportSourceFormat.COUNT_TEMPLATE,
            fileName = "mixed-and-blockers.xlsx",
            sheetName = "账单明细",
            rows = listOf(
                // 0: unresolved asset "新卡A"
                ParsedImportRow(0, 2, ImportRowKind.NORMAL, "EXPENSE", txTime20261115, 480, "MINUTE", 2500L, accountRaw = "新卡A", majorCategoryRaw = "购物", merchant = "商店"),
                // 1: transfer from unresolved asset "新卡A" to credit channel "花呗"
                ParsedImportRow(1, 3, ImportRowKind.CREDIT_CHANNEL, "TRANSFER", txTime20261115 + 60_000L, 480, "MINUTE", 5000L, accountRaw = "新卡A", targetAccountRaw = "花呗"),
                // 2: refund for row 0
                ParsedImportRow(2, 4, ImportRowKind.REFUND, "REFUND", txTime20261115 + 120_000L, 480, "MINUTE", 2500L, accountRaw = "微信零钱", merchant = "商店"),
                // 3: refund auto-linked to row 0 then manually cleared / deselected
                ParsedImportRow(3, 5, ImportRowKind.REFUND, "REFUND", txTime20261115 + 180_000L, 480, "MINUTE", 2500L, accountRaw = "微信零钱", merchant = "商店"),
            ),
        )

        var plan = TableImportPlanner.buildInitialPlan(snapshot, parsed, batchId = "b8")
        // Verify manual deselection and manual "暂不关联" are preserved across applyGlobalRefundMode
        plan = TableImportPlanner.updateRow(plan, 2) {
            it.copy(refundTarget = null, manualRefundTargetOverride = true)
        }
        plan = TableImportPlanner.updateRow(plan, 3) {
            it.copy(selected = false, manualSelectionOverride = true)
        }
        plan = TableImportPlanner.applyGlobalRefundMode(plan, RefundHandlingMode.PENDING_REFUND)
        plan = TableImportPlanner.applyGlobalRefundMode(plan, RefundHandlingMode.LINK_EXPENSE)
        assertNull(plan.rows[2].refundTarget)
        assertTrue(plan.rows[2].manualRefundTargetOverride)
        assertFalse(plan.rows[3].selected)
        assertTrue(plan.rows[3].manualSelectionOverride)

        // Remap row 1 (mixed transfer: missing asset source "新卡A" + credit target "花呗")
        val initialNew = AccountResolution.CreateNew("新卡A", "BANK", LocalDate.of(2026, 11, 1), 0L)
        plan = TableImportPlanner.setMissingAccountMapping(plan, "新卡A", initialNew)
        // Manually reassign row 3 to same CreateNew, then remap "新卡A" -> "新卡A2"
        plan = TableImportPlanner.updateRow(plan, 3) { it.copy(accountResolution = initialNew) }
        val renamedNew = AccountResolution.CreateNew("新卡A2", "BANK", LocalDate.of(2026, 11, 1), 0L)
        plan = TableImportPlanner.setMissingAccountMapping(plan, "新卡A", renamedNew)
        assertEquals(renamedNew, plan.rows[0].accountResolution)
        assertEquals(renamedNew, plan.rows[1].accountResolution)
        assertEquals(renamedNew, plan.rows[3].accountResolution)

        // Select row 1 after remapping its credit target so row 1 participates in blocker & clean checks
        val selectedMixedPlan = TableImportPlanner.updateRow(plan, 1) {
            it.copy(
                selected = true,
                targetAccountResolution = AccountResolution.Existing(wechatAccount.id, wechatAccount.name),
            )
        }
        assertTrue(TableImportPlanner.computeValidationBlockers(selectedMixedPlan, snapshot.accounts).isEmpty())
        val missingCatPlan = TableImportPlanner.updateRow(selectedMixedPlan, 0) {
            it.copy(categoryResolution = CategoryResolution.Uncategorized)
        }
        assertTrue(
            TableImportPlanner.computeValidationBlockers(missingCatPlan, snapshot.accounts)
                .any { it.contains("尚未指定或映射分类") },
        )

        // Check active & archived name collision and conflicting CreateNew blockers
        val activeCollision = TableImportPlanner.updateRow(selectedMixedPlan, 0) {
            it.copy(accountResolution = AccountResolution.CreateNew("微信零钱", "WALLET", LocalDate.of(2026, 11, 1), 0L))
        }
        assertTrue(
            TableImportPlanner.computeValidationBlockers(activeCollision, snapshot.accounts)
                .any { it.contains("与已有账户重名") },
        )

        val archivedCollision = TableImportPlanner.updateRow(selectedMixedPlan, 0) {
            it.copy(accountResolution = AccountResolution.CreateNew("停用老卡", "BANK", LocalDate.of(2026, 11, 1), 0L))
        }
        assertTrue(
            TableImportPlanner.computeValidationBlockers(archivedCollision, snapshot.accounts)
                .any { it.contains("已停用") },
        )

        // Row 0 uses WALLET/100L for "新卡A2" while selected Row 1 uses BANK/0L for "新卡A2" -> conflicting CreateNew!
        val conflictingCreateNew = TableImportPlanner.updateRow(selectedMixedPlan, 0) {
            it.copy(accountResolution = AccountResolution.CreateNew("新卡A2", "WALLET", LocalDate.of(2026, 11, 1), 100L))
        }
        assertTrue(
            TableImportPlanner.computeValidationBlockers(conflictingCreateNew, snapshot.accounts)
                .any { it.contains("冲突配置") },
        )
    }

    @Test
    fun rejectsAutoLinkWhenOtherPlatformTradeIdConflicts() {
        val dbExpenseId = 300L
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = emptyMap(),
            tradeIdentities = listOf(
                TradeIdentityState(
                    namespace = "ALIPAY",
                    identityKind = RecognitionRepository.IDENTITY_TRADE_ID,
                    identityValue = "ALI_EXP_B",
                    taskState = "SAVED",
                    transactionId = dbExpenseId,
                    transactionDeleted = false,
                ),
            ),
            liveSummaries = listOf(
                LedgerEntrySummary(
                    transaction = BusinessTransaction(
                        id = dbExpenseId,
                        operationKey = "exp-ali-$dbExpenseId",
                        type = "EXPENSE",
                        settlementMinor = 2800L,
                        occurredAt = txTime20261115 - 60_000L,
                        utcOffsetMin = 480,
                        timePrecision = "MINUTE",
                        merchant = "咖啡店",
                        note = "支付宝付款",
                        source = "MANUAL",
                        createdAt = txTime20261115 - 60_000L,
                        updatedAt = txTime20261115 - 60_000L,
                        version = 1L,
                    ),
                    settlementType = "integer",
                    discountType = "integer",
                    feeType = "integer",
                    categoryName = null,
                    categoryIconKey = null,
                    categoryColorArgb = null,
                    accountName = "微信零钱",
                    singleAccountId = 1L,
                    targetAccountName = null,
                    transferFromAccountId = null,
                    transferToAccountId = null,
                ),
            ),
        )
        val parsed = ParsedSpreadsheet(
            format = ImportSourceFormat.WECHAT_PAY,
            fileName = "wx-refund-conflict.csv",
            sheetName = "CSV",
            rows = listOf(
                ParsedImportRow(
                    rowIndex = 0,
                    sourceRowNumber = 2,
                    rawKind = ImportRowKind.REFUND,
                    type = "REFUND",
                    occurredAt = txTime20261115,
                    utcOffsetMin = 480,
                    timePrecision = "EXACT",
                    amountMinor = 2800L,
                    accountRaw = "零钱",
                    merchant = "咖啡店",
                    officialTradeId = "WX_REF_1",
                    originalTradeIdHint = "WX_EXP_A",
                ),
            ),
        )

        val plan = TableImportPlanner.buildInitialPlan(snapshot, parsed, batchId = "conflict")
        val row = plan.rows.single()
        assertEquals(RefundHandlingMode.LINK_EXPENSE, row.refundMode)
        assertNull(row.refundTarget)
        assertEquals(1, row.refundCandidates.size)
        assertFalse(row.refundCandidates.single().highConfidence)
        assertTrue(row.refundCandidates.single().matchReason.contains("来源平台不同"))
    }

    @Test
    fun countTemplateRefundsNeverGuessHeuristicTargetAndWeChatManualClearIsPreserved() {
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = emptyMap(),
            tradeIdentities = emptyList(),
            liveSummaries = listOf(
                LedgerEntrySummary(
                    transaction = BusinessTransaction(
                        id = 400L,
                        operationKey = "exp-manual-400",
                        type = "EXPENSE",
                        settlementMinor = 10_000L,
                        occurredAt = txTime20261115 - 120_000L,
                        utcOffsetMin = 480,
                        timePrecision = "MINUTE",
                        merchant = "百货",
                        note = "手工支出",
                        source = "MANUAL",
                        createdAt = txTime20261115 - 120_000L,
                        updatedAt = txTime20261115 - 120_000L,
                        version = 1L,
                    ),
                    settlementType = "integer",
                    discountType = "integer",
                    feeType = "integer",
                    categoryName = null,
                    categoryIconKey = null,
                    categoryColorArgb = null,
                    accountName = "微信零钱",
                    singleAccountId = 1L,
                    targetAccountName = null,
                    transferFromAccountId = null,
                    transferToAccountId = null,
                ),
            ),
        )

        // 1. COUNT_TEMPLATE never auto-links unreferenced same-merchant/same-amount expenses
        val countParsed = ParsedSpreadsheet(
            format = ImportSourceFormat.COUNT_TEMPLATE,
            fileName = "count-roundtrip.xlsx",
            sheetName = "账单明细",
            rows = listOf(
                ParsedImportRow(0, 2, ImportRowKind.NORMAL, "EXPENSE", txTime20261115, 480, "MINUTE", 10_000L, accountRaw = "微信零钱", merchant = "百货"),
                ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 60_000L, 480, "MINUTE", 10_000L, accountRaw = "微信零钱", merchant = "百货"),
            ),
        )
        var countPlan = TableImportPlanner.buildInitialPlan(snapshot, countParsed, batchId = "count-rt")
        assertEquals(RefundHandlingMode.PENDING_REFUND, countPlan.globalRefundMode)
        assertEquals(RefundHandlingMode.PENDING_REFUND, countPlan.rows[1].refundMode)
        assertNull(countPlan.rows[1].refundTarget)
        assertTrue(countPlan.rows[1].refundCandidates.none { it.highConfidence })
        countPlan = TableImportPlanner.applyGlobalRefundMode(countPlan, RefundHandlingMode.LINK_EXPENSE)
        assertNull(countPlan.rows[1].refundTarget)

        // 2. WECHAT_PAY auto-links un-ID'd DB expense initially, and manual clear stays null across global mode switches
        val wxParsed = ParsedSpreadsheet(
            format = ImportSourceFormat.WECHAT_PAY,
            fileName = "wx-manual-clear.csv",
            sheetName = "CSV",
            rows = listOf(
                ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 10_000L, accountRaw = "零钱", merchant = "百货", officialTradeId = "WX_R_CLEAR"),
            ),
        )
        var wxPlan = TableImportPlanner.buildInitialPlan(snapshot, wxParsed, batchId = "wx-clear")
        assertEquals(RefundHandlingMode.LINK_EXPENSE, wxPlan.rows.single().refundMode)
        assertNotNull(wxPlan.rows.single().refundTarget)
        wxPlan = TableImportPlanner.updateRow(wxPlan, 0) {
            it.copy(refundTarget = null, manualRefundTargetOverride = true)
        }
        wxPlan = TableImportPlanner.applyGlobalRefundMode(wxPlan, RefundHandlingMode.PENDING_REFUND)
        wxPlan = TableImportPlanner.applyGlobalRefundMode(wxPlan, RefundHandlingMode.LINK_EXPENSE)
        assertNull(wxPlan.rows.single().refundTarget)
        assertTrue(wxPlan.rows.single().manualRefundTargetOverride)
    }

    @Test
    fun refundOriginAliasAllowsDifferentPartialRefundsWhileLockingOrFlaggingExactAndAmbiguousDuplicates() {
        val exactDraftJson = AutomationDraftPayload(
            operationKey = "auto:wechat:part1",
            transactionType = "REFUND",
            amountMinor = 3000L,
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timePrecision = "EXACT",
            timeEvidenced = true,
            tradeId = "WX_PART_1",
            tradeIdIsPrimaryRefundId = true,
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "WX_PART_1"),
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "WX_ORIG_1"),
            ),
        ).toJson()
        val unTimedDraftJson = AutomationDraftPayload(
            operationKey = "auto:wechat:part-untimed",
            transactionType = "REFUND",
            amountMinor = 3000L,
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timePrecision = "EXACT",
            timeEvidenced = false,
            tradeId = "WX_PART_UNTIMED",
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "WX_PART_UNTIMED"),
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "WX_ORIG_UNTIMED"),
            ),
        ).toJson()

        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = emptyMap(),
            tradeIdentities = listOf(
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                    identityValue = "WX_ORIG_1",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 801L,
                    transactionDeleted = false,
                    taskParsedJson = exactDraftJson,
                    transactionSettlementMinor = 3000L,
                    transactionOccurredAt = txTime20261115,
                ),
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                    identityValue = "WX_ORIG_UNTIMED",
                    taskState = RecognitionRepository.STATE_NEEDS_REVIEW,
                    transactionId = null,
                    transactionDeleted = null,
                    taskParsedJson = unTimedDraftJson,
                ),
            ),
            liveSummaries = emptyList(),
        )

        val parsed = ParsedSpreadsheet(
            format = ImportSourceFormat.WECHAT_PAY,
            fileName = "wx-partial-refunds.csv",
            sheetName = "CSV",
            rows = listOf(
                // 0: Same amount & same second as P6 confirmed alias -> locked DUPLICATE_EXISTING
                ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "零钱", merchant = "店A", officialTradeId = "WX_ORIG_1"),
                // 1: Different partial refund 20.00 sharing WX_ORIG_1 -> unlocked REFUND (selected)
                ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 300_000L, 480, "EXACT", 2000L, accountRaw = "零钱", merchant = "店A", officialTradeId = "WX_ORIG_1"),
                // 2: Matches un-timed P6 NEEDS_REVIEW alias -> unlocked SUSPECTED_DUPLICATE
                ParsedImportRow(2, 4, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "零钱", merchant = "店B", officialTradeId = "WX_ORIG_UNTIMED"),
                // 3-5: Same file three rows sharing WX_ORIG_2: 30.00 (selected) -> 20.00 (selected) -> duplicate 30.00 (unlocked SUSPECTED_DUPLICATE)
                ParsedImportRow(3, 5, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "零钱", merchant = "店C", officialTradeId = "WX_ORIG_2"),
                ParsedImportRow(4, 6, ImportRowKind.REFUND, "REFUND", txTime20261115 + 300_000L, 480, "EXACT", 2000L, accountRaw = "零钱", merchant = "店C", officialTradeId = "WX_ORIG_2"),
                ParsedImportRow(5, 7, ImportRowKind.REFUND, "REFUND", txTime20261115 + 1_000L, 480, "EXACT", 3000L, accountRaw = "零钱", merchant = "店C", officialTradeId = "WX_ORIG_2"),
            ),
        )

        val plan = TableImportPlanner.buildInitialPlan(snapshot, parsed, batchId = "partial-origins")
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, plan.rows[0].kind)
        assertTrue(plan.rows[0].selectionLocked)
        assertFalse(plan.rows[0].selected)

        assertEquals(ImportRowKind.REFUND, plan.rows[1].kind)
        assertFalse(plan.rows[1].selectionLocked)
        assertTrue(plan.rows[1].selected)
        assertTrue(plan.rows[1].statusReason?.contains("部分退款") == true)

        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, plan.rows[2].kind)
        assertFalse(plan.rows[2].selectionLocked)
        assertFalse(plan.rows[2].selected)

        assertEquals(ImportRowKind.REFUND, plan.rows[3].kind)
        assertTrue(plan.rows[3].selected)

        assertEquals(ImportRowKind.REFUND, plan.rows[4].kind)
        assertFalse(plan.rows[4].selectionLocked)
        assertTrue(plan.rows[4].selected)

        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, plan.rows[5].kind)
        assertFalse(plan.rows[5].selectionLocked)
        assertFalse(plan.rows[5].selected)
    }

    @Test
    fun originAliasOnlyRefundUsesOriginalEvidenceAcrossEditsAndAllowsSiblings() {
        val originOnlyJson = AutomationDraftPayload(
            operationKey = "auto:wechat:orig-only",
            transactionType = "REFUND",
            amountMinor = 2500L, // user edited 30.00 -> 25.00
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timePrecision = "EXACT",
            timeEvidenced = true,
            tradeId = "WX_ORIG_ONLY",
            observedAmountMinor = 3000L,
            observedOccurredAt = txTime20261115,
            tradeIdIsPrimaryRefundId = false,
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "WX_ORIG_ONLY"),
            ),
        ).toJson()
        val editedCsvKey = ImportOperationKeys.forPlatformRefundWithOccurrence(
            namespace = "WECHAT",
            tradeId = "WX_CSV_EDIT",
            occurredAt = txTime20261115,
            amountMinor = 3000L,
        )!!
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = mapOf(
                editedCsvKey to OperationKeyState(
                    id = 900L,
                    operationKey = editedCsvKey,
                    isDeleted = false,
                    settlementMinor = 2500L, // user edited 30.00 -> 25.00 in ledger
                    occurredAt = txTime20261115,
                ),
            ),
            tradeIdentities = listOf(
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                    identityValue = "WX_ORIG_ONLY",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 805L,
                    transactionDeleted = false,
                    taskParsedJson = originOnlyJson,
                    transactionSettlementMinor = 2500L,
                    transactionOccurredAt = txTime20261115,
                ),
            ),
            liveSummaries = emptyList(),
        )

        val parsed = ParsedSpreadsheet(
            format = ImportSourceFormat.WECHAT_PAY,
            fileName = "wx-edited-origin-alias.csv",
            sheetName = "CSV",
            rows = listOf(
                // 0: 30.00 matches immutable P6 observedAmountMinor (3000) -> locked DUPLICATE_EXISTING despite edit to 2500
                ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "零钱", merchant = "店A", officialTradeId = "WX_ORIG_ONLY"),
                // 1: 20.00 partial sibling sharing WX_ORIG_ONLY -> unlocked REFUND (selected)
                ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 300_000L, 480, "EXACT", 2000L, accountRaw = "零钱", merchant = "店A", officialTradeId = "WX_ORIG_ONLY"),
                // 2: 30.00 matches immutable :p:t:3000 CSV key despite DB settlementMinor edited to 2500 -> locked DUPLICATE_EXISTING
                ParsedImportRow(2, 4, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "零钱", merchant = "店B", officialTradeId = "WX_CSV_EDIT"),
                // 3: 20.00 partial sibling sharing WX_CSV_EDIT -> unlocked REFUND (selected)
                ParsedImportRow(3, 5, ImportRowKind.REFUND, "REFUND", txTime20261115 + 300_000L, 480, "EXACT", 2000L, accountRaw = "零钱", merchant = "店B", officialTradeId = "WX_CSV_EDIT"),
            ),
        )

        val plan = TableImportPlanner.buildInitialPlan(snapshot, parsed, batchId = "edit-evidence")
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, plan.rows[0].kind)
        assertTrue(plan.rows[0].selectionLocked)
        assertEquals(ImportRowKind.REFUND, plan.rows[1].kind)
        assertFalse(plan.rows[1].selectionLocked)
        assertTrue(plan.rows[1].selected)

        assertEquals(ImportRowKind.DUPLICATE_EXISTING, plan.rows[2].kind)
        assertTrue(plan.rows[2].selectionLocked)
        assertEquals(ImportRowKind.REFUND, plan.rows[3].kind)
        assertFalse(plan.rows[3].selectionLocked)
        assertTrue(plan.rows[3].selected)
    }

    @Test
    fun routesTruncatedLegacyP81ToReviewDeduplicatesSameFileAlipayAliasesAndPreservesSingleSaveSkip() {
        // Finding #1 (Round 6): real P8.1 8-line truncated task lacks both line-9 labels in parsedJson & extractedText
        val p81TruncatedJson = """{"format_version":1,"operation_key":"auto-wx-leg-p81-8line","transaction_type":"REFUND","amount_minor":3000,"amount_status":"EXACT","occurred_at":$txTime20261115,"utc_offset_min":480,"time_evidenced":true,"trade_id":"420000LEGREF9","evidence_lines":["账单详情","书店","+30.00","当前状态","已退款","退款时间：2026-11-15 12:00:00","退回至：零钱","商品：精装书"]}"""
        val p81TruncatedExtracted = listOf(
            "账单详情", "书店", "+30.00", "当前状态", "已退款",
            "退款时间：2026-11-15 12:00:00", "退回至：零钱", "商品：精装书",
        ).joinToString("\n")
        val p81TruncatedSnapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = emptyMap(),
            tradeIdentities = listOf(
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                    identityValue = "420000LEGREF9",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 910L,
                    transactionDeleted = false,
                    taskParsedJson = p81TruncatedJson,
                    taskExtractedText = p81TruncatedExtracted,
                ),
            ),
            liveSummaries = emptyList(),
        )
        val wxTruncatedParsed = ParsedSpreadsheet(
            format = ImportSourceFormat.WECHAT_PAY,
            fileName = "wx-leg-trunc.csv",
            sheetName = "CSV",
            rows = listOf(
                // Exact amount & second -> locks DUPLICATE_EXISTING
                ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "零钱", officialTradeId = "420000LEGREF9"),
                // Timestamp +2 hours on indeterminate legacy record -> SUSPECTED_DUPLICATE (human review), NOT silent REFUND!
                ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 7_200_000L, 480, "EXACT", 3000L, accountRaw = "零钱", officialTradeId = "420000LEGREF9"),
            ),
        )
        val wxTruncatedPlan = TableImportPlanner.buildInitialPlan(p81TruncatedSnapshot, wxTruncatedParsed, batchId = "leg-trunc")
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, wxTruncatedPlan.rows[0].kind)
        assertTrue(wxTruncatedPlan.rows[0].selectionLocked)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, wxTruncatedPlan.rows[1].kind)
        assertFalse(wxTruncatedPlan.rows[1].selected)
        assertTrue(wxTruncatedPlan.rows[1].statusReason?.contains("缺少单号类型标签") == true)

        val alipayOriginTimedJson = AutomationDraftPayload(
            operationKey = "auto-ali-orig-a",
            transactionType = "REFUND",
            observedTransactionType = "REFUND",
            amountMinor = 3000L,
            observedAmountMinor = 3000L,
            occurredAt = txTime20261115,
            observedOccurredAt = txTime20261115,
            utcOffsetMin = 480,
            timePrecision = "EXACT",
            timeEvidenced = true,
            tradeId = "20261115ALI_ORIG_A",
            tradeIdIsPrimaryRefundId = false,
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261115ALI_ORIG_A"),
            ),
        ).toJson()
        val aliSnapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = emptyMap(),
            tradeIdentities = listOf(
                TradeIdentityState(
                    namespace = "ALIPAY",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                    identityValue = "20261115ALI_ORIG_A",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 911L,
                    transactionDeleted = false,
                    taskParsedJson = alipayOriginTimedJson,
                ),
            ),
            liveSummaries = emptyList(),
        )
        val aliParsed = ParsedSpreadsheet(
            format = ImportSourceFormat.ALIPAY,
            fileName = "ali-origin-alias.csv",
            sheetName = "CSV",
            rows = listOf(
                // 0: Matches P6 A via A_R1 origin alias (same 30.00 & same second) -> locked DUPLICATE_EXISTING
                ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "20261115ALI_ORIG_A_R1"),
                // 1: Partial refund A_R2 (20.00, +5m) -> unlocked REFUND
                ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 300_000L, 480, "EXACT", 2000L, accountRaw = "微信零钱", officialTradeId = "20261115ALI_ORIG_A_R2"),
                // 2: Normal refund (will be manually unchecked)
                ParsedImportRow(2, 4, ImportRowKind.REFUND, "REFUND", txTime20261115 + 600_000L, 480, "EXACT", 1500L, accountRaw = "微信零钱", officialTradeId = "20261115ALI_OTHER_1"),
                // 3: Credit refund (user manually checks it)
                ParsedImportRow(3, 5, ImportRowKind.CREDIT_CHANNEL, "REFUND", txTime20261115 + 900_000L, 480, "EXACT", 1800L, accountRaw = "花呗", isCreditChannel = true, officialTradeId = "20261115ALI_OTHER_2"),
                // 4: Credit refund (remains unchecked)
                ParsedImportRow(4, 6, ImportRowKind.CREDIT_CHANNEL, "REFUND", txTime20261115 + 1_200_000L, 480, "EXACT", 1200L, accountRaw = "信用卡", isCreditChannel = true, officialTradeId = "20261115ALI_OTHER_3"),
                // 5-6: Same-file Alipay A followed by A_R1 (same 30.00 & same time) -> Row 6 SUSPECTED_DUPLICATE
                ParsedImportRow(5, 7, ImportRowKind.REFUND, "REFUND", txTime20261115 + 1_500_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "ALI_BATCH_A"),
                ParsedImportRow(6, 8, ImportRowKind.REFUND, "REFUND", txTime20261115 + 1_500_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "ALI_BATCH_A_R1"),
                // 7-8: Reverse order same-file Alipay B_R1 followed by B (same 30.00 & same time) -> Row 8 SUSPECTED_DUPLICATE
                ParsedImportRow(7, 9, ImportRowKind.REFUND, "REFUND", txTime20261115 + 1_800_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "ALI_BATCH_B_R1"),
                ParsedImportRow(8, 10, ImportRowKind.REFUND, "REFUND", txTime20261115 + 1_800_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "ALI_BATCH_B"),
                // 9-10: Two sibling partial refunds C_R1 and C_R2 (both 30.00 & same time) -> BOTH stay REFUND selected
                ParsedImportRow(9, 11, ImportRowKind.REFUND, "REFUND", txTime20261115 + 2_100_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "ALI_BATCH_C_R1"),
                ParsedImportRow(10, 12, ImportRowKind.REFUND, "REFUND", txTime20261115 + 2_100_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "ALI_BATCH_C_R2"),
            ),
        )
        var skipRoundTripPlan = TableImportPlanner.buildInitialPlan(aliSnapshot, aliParsed, batchId = "ali-skip-rt")
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, skipRoundTripPlan.rows[0].kind)
        assertTrue(skipRoundTripPlan.rows[0].selectionLocked)
        assertEquals(ImportRowKind.REFUND, skipRoundTripPlan.rows[1].kind)
        assertFalse(skipRoundTripPlan.rows[1].selectionLocked)
        assertTrue(skipRoundTripPlan.rows[1].selected)

        // Same-file Alipay A + A_R1 assertions
        assertEquals(ImportRowKind.REFUND, skipRoundTripPlan.rows[5].kind)
        assertTrue(skipRoundTripPlan.rows[5].selected)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, skipRoundTripPlan.rows[6].kind)
        assertFalse(skipRoundTripPlan.rows[6].selected)
        assertEquals(ImportRowKind.REFUND, skipRoundTripPlan.rows[7].kind)
        assertTrue(skipRoundTripPlan.rows[7].selected)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, skipRoundTripPlan.rows[8].kind)
        assertFalse(skipRoundTripPlan.rows[8].selected)
        assertEquals(ImportRowKind.REFUND, skipRoundTripPlan.rows[9].kind)
        assertTrue(skipRoundTripPlan.rows[9].selected)
        assertEquals(ImportRowKind.REFUND, skipRoundTripPlan.rows[10].kind)
        assertTrue(skipRoundTripPlan.rows[10].selected)

        // Row 2: manually uncheck; Row 3: manually check CREDIT_CHANNEL refund
        skipRoundTripPlan = TableImportPlanner.updateRow(skipRoundTripPlan, 2) {
            it.copy(selected = false, refundMode = RefundHandlingMode.SKIP, manualSelectionOverride = true)
        }
        skipRoundTripPlan = TableImportPlanner.updateRow(skipRoundTripPlan, 3) {
            it.copy(selected = true, manualSelectionOverride = true)
        }

        // Global SKIP clears selected without losing manual selections
        skipRoundTripPlan = TableImportPlanner.applyGlobalRefundMode(skipRoundTripPlan, RefundHandlingMode.SKIP)
        skipRoundTripPlan = TableImportPlanner.applyGlobalRefundMode(skipRoundTripPlan, RefundHandlingMode.SKIP)
        assertFalse(skipRoundTripPlan.rows[1].selected)
        assertFalse(skipRoundTripPlan.rows[2].selected)
        assertFalse(skipRoundTripPlan.rows[3].selected)
        assertFalse(skipRoundTripPlan.rows[4].selected)

        // Switching back to PENDING_REFUND restores Row 1 (true), Row 2 (false), Row 3 (true), Row 4 (false)
        val restoredPlan = TableImportPlanner.applyGlobalRefundMode(skipRoundTripPlan, RefundHandlingMode.PENDING_REFUND)
        assertTrue(restoredPlan.rows[1].selected)
        assertFalse(restoredPlan.rows[2].selected)
        assertTrue(restoredPlan.rows[3].selected)
        assertTrue(restoredPlan.rows[3].manualSelectionOverride)
        assertFalse(restoredPlan.rows[4].selected)

        // Finding #5 (Round 6): single-save explicit SKIP (selected stays false -> false) during global SKIP must NOT restore to selected=true
        var singleSaveSkipPlan = TableImportPlanner.applyGlobalRefundMode(restoredPlan, RefundHandlingMode.SKIP)
        // Normal refund Row 1 explicitly saved as SKIP in ONE edit while selected is false -> false (manualSelectionOverride flips false -> true)
        singleSaveSkipPlan = TableImportPlanner.updateRow(singleSaveSkipPlan, 1) {
            it.copy(selected = false, refundMode = RefundHandlingMode.SKIP, manualSelectionOverride = true)
        }
        // Previously manually-checked CREDIT_CHANNEL Row 3 explicitly saved as SKIP in ONE edit as RowEditSheet does (clearing selectedBeforeSkip)
        singleSaveSkipPlan = TableImportPlanner.updateRow(singleSaveSkipPlan, 3) {
            it.copy(selected = false, refundMode = RefundHandlingMode.SKIP, manualSelectionOverride = true, selectedBeforeSkip = null)
        }
        val afterSingleSaveRestore = TableImportPlanner.applyGlobalRefundMode(singleSaveSkipPlan, RefundHandlingMode.PENDING_REFUND)
        assertFalse(afterSingleSaveRestore.rows[1].selected)
        assertFalse(afterSingleSaveRestore.rows[3].selected)
    }

    @Test
    fun routesLegacyUntrustedPaymentTimeAndAlipayFormatMismatchToReviewAndBlocksReenabledAlipayBatchAlias() {
        // 1. Legacy P8.1 saved task with time_evidenced=true derived from 支付时间 routes +30s CSV match to SUSPECTED_DUPLICATE
        val legacyPayTimeJson = """{"format_version":1,"operation_key":"auto-wx-leg-pt","transaction_type":"REFUND","amount_minor":3000,"amount_status":"EXACT","occurred_at":$txTime20261115,"utc_offset_min":480,"time_evidenced":true,"trade_id":"420000LEG_PAYT_A","evidence_lines":["账单详情","书店","+30.00","退款完成","支付时间：2026-11-15 12:00:00","交易单号：420000LEG_PAYT_A"]}"""
        // 2. P6 Alipay with dedicated non-underscore 退款单号 20261129REFUND2 + 支付宝交易号 ALI_ORIG_Z
        val aliFormatMismatchJson = AutomationDraftPayload(
            operationKey = "auto-ali-ref2",
            transactionType = "REFUND",
            observedTransactionType = "REFUND",
            amountMinor = 4000L,
            observedAmountMinor = 4000L,
            occurredAt = txTime20261115,
            observedOccurredAt = txTime20261115,
            utcOffsetMin = 480,
            timePrecision = "EXACT",
            timeEvidenced = true,
            tradeId = "20261129REFUND2",
            tradeIdIsPrimaryRefundId = true,
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129REFUND2"),
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "ALI_ORIG_Z"),
            ),
        ).toJson()

        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = emptyMap(),
            tradeIdentities = listOf(
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                    identityValue = "420000LEG_PAYT_A",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 990L,
                    transactionDeleted = false,
                    taskParsedJson = legacyPayTimeJson,
                ),
                TradeIdentityState(
                    namespace = "ALIPAY",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                    identityValue = "20261129REFUND2",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 991L,
                    transactionDeleted = false,
                    taskParsedJson = aliFormatMismatchJson,
                ),
                TradeIdentityState(
                    namespace = "ALIPAY",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                    identityValue = "ALI_ORIG_Z",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 991L,
                    transactionDeleted = false,
                    taskParsedJson = aliFormatMismatchJson,
                ),
            ),
            liveSummaries = emptyList(),
        )

        val wxPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.WECHAT_PAY,
                fileName = "wx-leg-payt.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115 + 30_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "420000LEG_PAYT_A"),
                ),
            ),
        )
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, wxPlan.rows.single().kind)
        assertFalse(wxPlan.rows.single().selected)
        assertTrue(wxPlan.rows.single().statusReason?.contains("缺少可信退款时间") == true)

        val aliPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.ALIPAY,
                fileName = "ali-mismatch-and-batch.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115 + 40_000L, 480, "EXACT", 4000L, accountRaw = "微信零钱", officialTradeId = "ALI_ORIG_Z_R1"),
                    ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 600_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "ALI_B_SAME"),
                    ParsedImportRow(2, 4, ImportRowKind.REFUND, "REFUND", txTime20261115 + 600_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "ALI_B_SAME_R1"),
                    ParsedImportRow(3, 5, ImportRowKind.REFUND, "REFUND", txTime20261115 + 900_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "ALI_C_R1"),
                    ParsedImportRow(4, 6, ImportRowKind.REFUND, "REFUND", txTime20261115 + 900_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "ALI_C_R2"),
                ),
            ),
        )
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, aliPlan.rows[0].kind)
        assertFalse(aliPlan.rows[0].selected)
        assertEquals(ImportRowKind.REFUND, aliPlan.rows[1].kind)
        assertTrue(aliPlan.rows[1].selected)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, aliPlan.rows[2].kind)
        assertFalse(aliPlan.rows[2].selected)
        assertTrue(TableImportPlanner.computeValidationBlockers(aliPlan, snapshot.accounts).isEmpty())

        // Re-enabling SUSPECTED_DUPLICATE Row 2 alongside Row 1 triggers blocker
        val recheckedBoth = TableImportPlanner.updateRow(aliPlan, 2) {
            it.copy(selected = true, manualSelectionOverride = true)
        }
        val blockers = TableImportPlanner.computeValidationBlockers(recheckedBoth, snapshot.accounts)
        assertTrue(blockers.any { it.contains("原交易单号与退款单号") })

        // Unchecking Row 1 while keeping SUSPECTED_DUPLICATE Row 2 clears blocker cleanly
        val onlyR1 = TableImportPlanner.updateRow(recheckedBoth, 1) {
            it.copy(selected = false, refundMode = RefundHandlingMode.SKIP, manualSelectionOverride = true)
        }
        assertTrue(TableImportPlanner.computeValidationBlockers(onlyR1, snapshot.accounts).isEmpty())
    }

    @Test
    fun enforcesIntegerTypeGuardsAndPlansUntrustedCountRefundTimeAsSuspectedDuplicate() {
        assertTrue(runCatching { OperationKeyState(1L, "op", false, 100L, 0L, "real").checked() }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { TradeIdentityState("WECHAT", "REFUND_TRADE_ID", "id", "DELETED", 1L, true, null, 100L, 0L, null, "real").checked() }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { RecognitionTaskPayloadRow("t", "com.tencent.mm", "SAVED", null, 1L, false, 100L, 0L, null, "real").checked() }.exceptionOrNull() is IllegalStateException)
        // Left-joined unsaved NEEDS_REVIEW row with SQL null type passes cleanly
        RecognitionTaskPayloadRow("t-null", "com.tencent.mm", "NEEDS_REVIEW", null, null, null, null, null, null, "null").checked()

        val countUntrustedPlan = TableImportPlanner.buildInitialPlan(
            snapshot = ImportLookupSnapshot(
                accounts = listOf(wechatAccount),
                categories = emptyList(),
                operationKeyStates = emptyMap(),
                tradeIdentities = emptyList(),
                liveSummaries = emptyList(),
            ),
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.COUNT_TEMPLATE,
                fileName = "count-export.xlsx",
                sheetName = "账单明细",
                rows = listOf(
                    ParsedImportRow(
                        rowIndex = 0,
                        sourceRowNumber = 2,
                        rawKind = ImportRowKind.SUSPECTED_DUPLICATE,
                        type = "REFUND",
                        occurredAt = txTime20261115,
                        utcOffsetMin = 480,
                        timePrecision = "MINUTE",
                        amountMinor = 3000L,
                        accountRaw = "微信零钱",
                        merchant = "老支付时间店",
                        rawStatusText = "退款时间待核对",
                        reasonText = "历史记录缺少可信退款时间证据，已默认取消勾选，请核对时间后再勾选导入",
                    ),
                ),
            ),
        )
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, countUntrustedPlan.rows.single().kind)
        assertFalse(countUntrustedPlan.rows.single().selected)
        assertFalse(countUntrustedPlan.rows.single().selectionLocked)
        assertTrue(countUntrustedPlan.rows.single().statusReason?.contains("缺少可信退款时间证据") == true)
    }

    @Test
    fun editedAmountOnMissingObservedAliasDoesNotLockDuplicateAndWeChatMerchantAliasLinksAcrossChannels() {
        // 1. P1 #3: weak alias saved with observedAmountMinor = null and manually filled amountMinor = 3000L must route matching CSV row to SUSPECTED_DUPLICATE (unlocked)
        val weakMissingObsJson = AutomationDraftPayload(
            operationKey = "auto-wechat-weak-no-obs",
            transactionType = "REFUND",
            amountMinor = 3000L,
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "T_WEAK_NO_OBS",
            editedFields = setOf(DraftFieldKeys.AMOUNT),
            observedAmountMinor = null,
            observedOccurredAt = txTime20261115,
            observedTransactionType = "REFUND",
            tradeIdIsPrimaryRefundId = false,
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "T_WEAK_NO_OBS"),
            ),
        ).toJson()
        // 2. P1 #2: dedicated WeChat refund R1 (30.00) with REFUND_FALLBACK_ALIAS M_WX_CROSS and underscore IDs
        val wxPrimaryWithFallbackJson = AutomationDraftPayload(
            operationKey = "auto-wechat-primary-fallback",
            transactionType = "REFUND",
            amountMinor = 3000L,
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "420000R9_PRI",
            observedAmountMinor = 3000L,
            observedOccurredAt = txTime20261115,
            observedTransactionType = "REFUND",
            tradeIdIsPrimaryRefundId = true,
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "420000R9_PRI"),
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "M_WX_CROSS"),
            ),
        ).toJson()
        // Dedicated primary REFUND_TRADE_ID without observed amount still locks strictly
        val dedicatedMissingObsJson = AutomationDraftPayload(
            operationKey = "auto-wechat-pri-no-obs",
            transactionType = "REFUND",
            amountMinor = 4000L,
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "420000R9_DED_NOAMT",
            editedFields = setOf(DraftFieldKeys.AMOUNT),
            observedAmountMinor = null,
            observedOccurredAt = txTime20261115,
            observedTransactionType = "REFUND",
            tradeIdIsPrimaryRefundId = true,
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "420000R9_DED_NOAMT"),
            ),
        ).toJson()

        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = emptyMap(),
            tradeIdentities = listOf(
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                    identityValue = "T_WEAK_NO_OBS",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 901L,
                    transactionDeleted = false,
                    taskParsedJson = weakMissingObsJson,
                    transactionSettlementMinor = 3000L,
                    transactionOccurredAt = txTime20261115,
                ),
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                    identityValue = "420000R9_PRI",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 902L,
                    transactionDeleted = false,
                    taskParsedJson = wxPrimaryWithFallbackJson,
                    transactionSettlementMinor = 3000L,
                    transactionOccurredAt = txTime20261115,
                ),
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS,
                    identityValue = "M_WX_CROSS",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 902L,
                    transactionDeleted = false,
                    taskParsedJson = wxPrimaryWithFallbackJson,
                    transactionSettlementMinor = 3000L,
                    transactionOccurredAt = txTime20261115,
                ),
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_REFUND_TRADE_ID,
                    identityValue = "420000R9_DED_NOAMT",
                    taskState = RecognitionRepository.STATE_SAVED,
                    transactionId = 903L,
                    transactionDeleted = false,
                    taskParsedJson = dedicatedMissingObsJson,
                    transactionSettlementMinor = 4000L,
                    transactionOccurredAt = txTime20261115,
                ),
            ),
            liveSummaries = emptyList(),
        )

        val plan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.WECHAT_PAY,
                fileName = "wx-r9-planner.csv",
                sheetName = "CSV",
                rows = listOf(
                    // Row 0: matches weakMissingObs -> unlocked SUSPECTED_DUPLICATE (NEVER locked DUPLICATE_EXISTING)
                    ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115 + 30_000L, 480, "EXACT", 3000L, accountRaw = "零钱", officialTradeId = "T_WEAK_NO_OBS"),
                    // Row 1: WeChat CSV with DIFFERENT trade ID 420000CSV_99 + matching merchantOrderNo M_WX_CROSS -> unlocked SUSPECTED_DUPLICATE (preserves independent partial refund path)
                    ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 20_000L, 480, "EXACT", 3000L, accountRaw = "零钱", officialTradeId = "420000CSV_99", merchantOrderNo = "M_WX_CROSS"),
                    // Row 2: WeChat CSV second partial refund 20.00 sharing M_WX_CROSS -> unlocked REFUND (must NOT block!)
                    ParsedImportRow(2, 4, ImportRowKind.REFUND, "REFUND", txTime20261115 + 120_000L, 480, "EXACT", 2000L, accountRaw = "零钱", officialTradeId = "420000CSV_100", merchantOrderNo = "M_WX_CROSS"),
                    // Row 3: dedicated primary refund ID with observedAmountMinor = null still locks strictly
                    ParsedImportRow(3, 5, ImportRowKind.REFUND, "REFUND", txTime20261115 + 10_000L, 480, "EXACT", 4000L, accountRaw = "零钱", officialTradeId = "420000R9_DED_NOAMT"),
                    // Row 4: merchant-only CSV (officialTradeId = null) matching M_WX_CROSS & same 30.00 / same time -> locked DUPLICATE_EXISTING
                    ParsedImportRow(4, 6, ImportRowKind.REFUND, "REFUND", txTime20261115 + 20_000L, 480, "EXACT", 3000L, accountRaw = "零钱", officialTradeId = null, merchantOrderNo = "M_WX_CROSS"),
                ),
            ),
        )

        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, plan.rows[0].kind)
        assertFalse(plan.rows[0].selected)
        assertFalse(plan.rows[0].selectionLocked)
        assertTrue(plan.rows[0].statusReason?.contains("缺少原始识别金额") == true)

        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, plan.rows[1].kind)
        assertFalse(plan.rows[1].selected)
        assertFalse(plan.rows[1].selectionLocked)

        assertEquals(ImportRowKind.REFUND, plan.rows[2].kind)
        assertTrue(plan.rows[2].selected)
        assertFalse(plan.rows[2].selectionLocked)

        assertEquals(ImportRowKind.DUPLICATE_EXISTING, plan.rows[3].kind)
        assertTrue(plan.rows[3].selectionLocked)

        assertEquals(ImportRowKind.DUPLICATE_EXISTING, plan.rows[4].kind)
        assertFalse(plan.rows[4].selected)
        assertTrue(plan.rows[4].selectionLocked)
    }

    @Test
    fun round10AlipayDistinctOriginWithSharedMerchantNullPayloadAndMerchantOnlyOpDedup() {
        val aliP6AR1Json = AutomationDraftPayload(
            operationKey = "auto-ali-ar1",
            transactionType = "REFUND",
            amountMinor = 3000L,
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "ALI_A_R1",
            observedAmountMinor = 3000L,
            observedOccurredAt = txTime20261115,
            observedTransactionType = "REFUND",
            tradeIdIsPrimaryRefundId = true,
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "ALI_A_R1"),
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "M_SHARED_ORIG"),
            ),
        ).toJson()
        val aliP6AOnlyJson = AutomationDraftPayload(
            operationKey = "auto-ali-aonly",
            transactionType = "REFUND",
            amountMinor = 3000L,
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "ALI_C",
            observedAmountMinor = 3000L,
            observedOccurredAt = txTime20261115,
            observedTransactionType = "REFUND",
            tradeIdIsPrimaryRefundId = false,
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "ALI_C"),
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "M_SHARED_ORIG_2"),
            ),
        ).toJson()
        val aliP6PrefixedAR1Json = AutomationDraftPayload(
            operationKey = "auto-ali-prefixed-r1",
            transactionType = "REFUND",
            amountMinor = 3000L,
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "20261129ALI_A_R1",
            observedAmountMinor = 3000L,
            observedOccurredAt = txTime20261115,
            observedTransactionType = "REFUND",
            tradeIdIsPrimaryRefundId = true,
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129ALI_A_R1"),
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "M_SHARED_ORIG_3"),
            ),
        ).toJson()
        val merchantOnlyOp = ImportOperationKeys.forPlatformRefundMerchantOnly(
            namespace = "WECHAT",
            merchantOrderNo = "M_CSV_ONLY_10",
            occurredAt = txTime20261115,
            amountMinor = 2500L,
            occurrenceIndex = 0,
        )!!
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = emptyList(),
            operationKeyStates = mapOf(
                merchantOnlyOp to OperationKeyState(
                    id = 881L,
                    operationKey = merchantOnlyOp,
                    isDeleted = false,
                    settlementMinor = 2500L,
                    occurredAt = txTime20261115,
                    settlementType = "integer",
                ),
            ),
            tradeIdentities = listOf(
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "ALI_A_R1", RecognitionRepository.STATE_SAVED, 701L, false, aliP6AR1Json, 3000L, txTime20261115),
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "M_SHARED_ORIG", RecognitionRepository.STATE_SAVED, 701L, false, aliP6AR1Json, 3000L, txTime20261115),
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "ALI_C", RecognitionRepository.STATE_SAVED, 702L, false, aliP6AOnlyJson, 3000L, txTime20261115),
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "M_SHARED_ORIG_2", RecognitionRepository.STATE_SAVED, 702L, false, aliP6AOnlyJson, 3000L, txTime20261115),
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129ALI_A_R1", RecognitionRepository.STATE_SAVED, 706L, true, aliP6PrefixedAR1Json, 3000L, txTime20261115),
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "M_SHARED_ORIG_3", RecognitionRepository.STATE_SAVED, 706L, false, aliP6PrefixedAR1Json, 3000L, txTime20261115),
                // Null payload without strict 退款单号 evidence -> ALIAS_AMBIGUOUS (never silently PRIMARY_EXACT or ALIAS_EXACT)
                TradeIdentityState("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "420000NULL_DIR", RecognitionRepository.STATE_SAVED, 703L, false, null, 3000L, txTime20261115, "账单详情\n缺载荷"),
                TradeIdentityState("WECHAT", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "M_NULL_ALIAS", RecognitionRepository.STATE_SAVED, 704L, false, null, 3000L, txTime20261115, "账单详情\n缺载荷"),
                // Null payload WITH strict 退款单号 evidence still locks strictly
                TradeIdentityState("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "503000NULL_STRICT", RecognitionRepository.STATE_SAVED, 705L, false, null, 3000L, txTime20261115, "退款单号：503000NULL_STRICT"),
            ),
            liveSummaries = emptyList(),
        )

        val aliPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.ALIPAY,
                fileName = "ali-r10-origins.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115 + 30_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "ALI_B_R1", merchantOrderNo = "M_SHARED_ORIG"),
                    ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 30_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "ALI_D_R1", merchantOrderNo = "M_SHARED_ORIG_2"),
                    ParsedImportRow(2, 4, ImportRowKind.REFUND, "REFUND", txTime20261115 + 30_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "20261129ALI_B", merchantOrderNo = "M_SHARED_ORIG_3"),
                ),
            ),
        )
        assertEquals(ImportRowKind.REFUND, aliPlan.rows[0].kind)
        assertTrue(aliPlan.rows[0].selected)
        assertEquals(ImportRowKind.REFUND, aliPlan.rows[1].kind)
        assertTrue(aliPlan.rows[1].selected)
        assertEquals(ImportRowKind.REFUND, aliPlan.rows[2].kind)
        assertTrue(aliPlan.rows[2].selected)

        val wxPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.WECHAT_PAY,
                fileName = "wx-r10-null-and-monly.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115 + 10_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "420000NULL_DIR"),
                    ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 10_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "420000OTHER", merchantOrderNo = "M_NULL_ALIAS"),
                    ParsedImportRow(2, 4, ImportRowKind.REFUND, "REFUND", txTime20261115 + 10_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "503000NULL_STRICT"),
                    ParsedImportRow(3, 5, ImportRowKind.REFUND, "REFUND", txTime20261115 + 10_000L, 480, "EXACT", 2500L, accountRaw = "微信零钱", officialTradeId = null, merchantOrderNo = "M_CSV_ONLY_10"),
                    ParsedImportRow(4, 6, ImportRowKind.REFUND, "REFUND", txTime20261115 + 10_000L, 480, "EXACT", 1800L, accountRaw = "微信零钱", officialTradeId = null, merchantOrderNo = "M_INFILE_ONLY"),
                    ParsedImportRow(5, 7, ImportRowKind.REFUND, "REFUND", txTime20261115 + 25_000L, 480, "EXACT", 1800L, accountRaw = "微信零钱", officialTradeId = null, merchantOrderNo = "M_INFILE_ONLY"),
                ),
            ),
        )
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, wxPlan.rows[0].kind)
        assertFalse(wxPlan.rows[0].selectionLocked)
        assertTrue(wxPlan.rows[0].statusReason?.contains("缺少原始识别载荷") == true)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, wxPlan.rows[1].kind)
        assertFalse(wxPlan.rows[1].selectionLocked)
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, wxPlan.rows[2].kind)
        assertTrue(wxPlan.rows[2].selectionLocked)
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, wxPlan.rows[3].kind)
        assertTrue(wxPlan.rows[3].selectionLocked)
        assertEquals(ImportRowKind.REFUND, wxPlan.rows[4].kind)
        assertTrue(wxPlan.rows[4].selected)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, wxPlan.rows[5].kind)
        assertFalse(wxPlan.rows[5].selected)
        assertFalse(wxPlan.rows[5].selectionLocked)
    }

    @Test
    fun round11AlipayDerivedOriginConflictCurrencyColBlockerAndCrossBatchMerchantRefundLink() {
        val aliP6DerivedJson = AutomationDraftPayload(
            operationKey = "auto-ali-r11-derived",
            transactionType = "REFUND",
            amountMinor = 3000L,
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "20261129ALI_A_R1",
            observedAmountMinor = 3000L,
            observedOccurredAt = txTime20261115,
            observedTransactionType = "REFUND",
            tradeIdIsPrimaryRefundId = true,
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129ALI_A_R1"),
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129ALI_A"),
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "M_R11"),
            ),
        ).toJson()

        val dbExpOpKey = ImportOperationKeys.forPlatformTradeWithMerchant("WECHAT", "420000WX0001", "M_ORDER_001")!!
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = listOf(foodParent),
            operationKeyStates = mapOf(
                dbExpOpKey to OperationKeyState(
                    id = 901L,
                    operationKey = dbExpOpKey,
                    isDeleted = false,
                    settlementMinor = 3000L,
                    occurredAt = txTime20261115 - 3_600_000L,
                    settlementType = "integer",
                ),
            ),
            tradeIdentities = listOf(
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129ALI_A_R1", RecognitionRepository.STATE_SAVED, 801L, false, aliP6DerivedJson, 3000L, txTime20261115),
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129ALI_A", RecognitionRepository.STATE_SAVED, 801L, false, aliP6DerivedJson, 3000L, txTime20261115),
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "M_R11", RecognitionRepository.STATE_SAVED, 801L, false, aliP6DerivedJson, 3000L, txTime20261115),
            ),
            liveSummaries = listOf(
                LedgerEntrySummary(
                    transaction = BusinessTransaction(
                        id = 901L,
                        operationKey = dbExpOpKey,
                        type = "EXPENSE",
                        settlementMinor = 3000L,
                        occurredAt = txTime20261115 - 3_600_000L,
                        utcOffsetMin = 480,
                        timePrecision = "EXACT",
                        categoryId = foodParent.id,
                        merchant = "星巴克",
                        source = "IMPORT",
                        createdAt = txTime20261115,
                        updatedAt = txTime20261115,
                    ),
                    settlementType = "integer",
                    discountType = "integer",
                    feeType = "integer",
                    categoryName = foodParent.name,
                    categoryIconKey = null,
                    categoryColorArgb = null,
                    accountName = wechatAccount.name,
                    singleAccountId = wechatAccount.id,
                    targetAccountName = null,
                    transferFromAccountId = null,
                    transferToAccountId = null,
                ),
            ),
        )

        // P1 #1 forward: 20261129ALI (no underscore) vs saved 20261129ALI_A_R1 (derived 20261129ALI_A) -> stays unlocked REFUND & selected;
        // whereas 20261129ALI_A (true origin) locks as DUPLICATE_EXISTING
        val aliPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.ALIPAY,
                fileName = "ali-r11-origin-dedup.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115 + 30_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "20261129ALI", merchantOrderNo = "M_R11"),
                    ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 30_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "20261129ALI_A", merchantOrderNo = "M_R11"),
                ),
            ),
        )
        assertEquals(ImportRowKind.REFUND, aliPlan.rows[0].kind)
        assertTrue(aliPlan.rows[0].selected)
        assertFalse(aliPlan.rows[0].selectionLocked)
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, aliPlan.rows[1].kind)
        assertTrue(aliPlan.rows[1].selectionLocked)

        // P2 #4: separate-batch WeChat refund with M_ORDER_001 auto-links to DB tx 901L via 商户单号匹配（已入账）;
        // Alipay refund with same M_ORDER_001 does NOT cross-platform auto-link; re-import of 420000WX0001 locks as DUPLICATE_EXISTING
        val wxFollowUpPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.WECHAT_PAY,
                fileName = "wx-r11-followup.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "星巴克", officialTradeId = "503000WXREF1", merchantOrderNo = "M_ORDER_001", originalTradeIdHint = "M_ORDER_001"),
                    ParsedImportRow(1, 3, ImportRowKind.NORMAL, "EXPENSE", txTime20261115 - 3_600_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "星巴克", officialTradeId = "420000WX0001"),
                ),
            ),
        )
        val wxRefundRow = wxFollowUpPlan.rows[0]
        assertEquals(RefundTarget.ExistingExpense::class.java, wxRefundRow.refundTarget?.javaClass)
        assertEquals(901L, (wxRefundRow.refundTarget as RefundTarget.ExistingExpense).transactionId)
        assertTrue(wxRefundRow.refundCandidates.any { it.exactIdentityMatch && it.matchReason.contains("商户单号匹配（已入账）") })
        assertTrue(wxRefundRow.refundCandidates.none { it.matchReason.contains("单号不同") })
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, wxFollowUpPlan.rows[1].kind)
        assertTrue(wxFollowUpPlan.rows[1].selectionLocked)

        val aliCrossPlatPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.ALIPAY,
                fileName = "ali-r11-crossplat.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "星巴克", officialTradeId = "20261129ALI_OTHER_R1", merchantOrderNo = "M_ORDER_001", originalTradeIdHint = "20261129ALI_OTHER"),
                ),
            ),
        )
        assertNull(aliCrossPlatPlan.rows.single().refundTarget)
        assertTrue(aliCrossPlatPlan.rows.single().refundCandidates.any { it.matchReason.contains("来源平台不同") })

        // P1 #3: PARSE_ERROR row is locked, and computeValidationBlockers rejects mutated selected PARSE_ERROR row
        val errPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.COUNT_TEMPLATE,
                fileName = "count-r11-usd.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.PARSE_ERROR, "EXPENSE", txTime20261115, 480, "EXACT", 0L, accountRaw = "微信零钱", reasonText = "第 2 行：币种列包含非人民币币种「USD」"),
                ),
            ),
        )
        assertFalse(errPlan.rows.single().selected)
        assertTrue(errPlan.rows.single().selectionLocked)
        val mutatedErrPlan = errPlan.copy(rows = listOf(errPlan.rows.single().copy(selected = true)))
        val blockers = TableImportPlanner.computeValidationBlockers(mutatedErrPlan, snapshot.accounts)
        assertTrue(blockers.any { it.contains("非人民币") })
    }

    @Test
    fun round12AlipayMerchantFallbackIsolationTypedHintCollisionAndMultiSheetPlan() {
        val legacyDualPayloadJson = AutomationDraftPayload(
            operationKey = "auto-ali-legacy-fallback",
            transactionType = "REFUND",
            amountMinor = 3000L,
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "20261129SHOP_OLD",
            observedAmountMinor = 3000L,
            observedOccurredAt = txTime20261115,
            observedTransactionType = "REFUND",
            tradeIdIsPrimaryRefundId = false,
            tradeIdIsFallbackMerchantAlias = false,
            evidenceLines = listOf("账单详情", "+30.00", "退款成功", "商家订单号：20261129SHOP_OLD"),
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129SHOP_OLD"),
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129SHOP"),
                LinkedRecognitionIdentity("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "20261129SHOP_OLD"),
            ),
        ).toJson()
        val p6ExpPayloadJson = AutomationDraftPayload(
            operationKey = "auto-wx-p6-exp",
            transactionType = "EXPENSE",
            amountMinor = 3000L,
            occurredAt = txTime20261115 - 3_600_000L,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "4200000003",
            observedAmountMinor = 3000L,
            observedOccurredAt = txTime20261115 - 3_600_000L,
            observedTransactionType = "EXPENSE",
            evidenceLines = listOf("账单详情", "碰撞测试店", "-30.00", "交易单号：4200000003", "商户单号：M880003"),
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_TRADE_ID, "4200000003"),
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_TRADE_ID, "M880003"),
            ),
        ).toJson()

        fun expSummary(id: Long, opKey: String) = LedgerEntrySummary(
            transaction = BusinessTransaction(
                id = id,
                operationKey = opKey,
                type = "EXPENSE",
                settlementMinor = 3000L,
                occurredAt = txTime20261115 - 3_600_000L,
                utcOffsetMin = 480,
                timePrecision = "EXACT",
                categoryId = foodParent.id,
                merchant = "碰撞测试店",
                source = if (opKey.startsWith("import:")) "IMPORT" else "AUTOMATION",
                createdAt = txTime20261115,
                updatedAt = txTime20261115,
            ),
            settlementType = "integer",
            discountType = "integer",
            feeType = "integer",
            categoryName = foodParent.name,
            categoryIconKey = null,
            categoryColorArgb = null,
            accountName = wechatAccount.name,
            singleAccountId = wechatAccount.id,
            targetAccountName = null,
            transferFromAccountId = null,
            transferToAccountId = null,
        )

        val dbCsvOp = ImportOperationKeys.forPlatformTradeWithMerchant("WECHAT", "4200000002", "M880002")!!
        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = listOf(foodParent),
            operationKeyStates = mapOf(
                dbCsvOp to OperationKeyState(952L, dbCsvOp, isDeleted = false, settlementMinor = 3000L, occurredAt = txTime20261115 - 3_600_000L, settlementType = "integer"),
            ),
            tradeIdentities = listOf(
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129SHOP_OLD", RecognitionRepository.STATE_SAVED, 811L, false, legacyDualPayloadJson, 3000L, txTime20261115),
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "20261129SHOP", RecognitionRepository.STATE_SAVED, 811L, false, legacyDualPayloadJson, 3000L, txTime20261115),
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "20261129SHOP_OLD", RecognitionRepository.STATE_SAVED, 811L, false, legacyDualPayloadJson, 3000L, txTime20261115),
                TradeIdentityState("WECHAT", RecognitionRepository.IDENTITY_TRADE_ID, "4200000003", RecognitionRepository.STATE_SAVED, 953L, false, p6ExpPayloadJson, 3000L, txTime20261115 - 3_600_000L),
                TradeIdentityState("WECHAT", RecognitionRepository.IDENTITY_TRADE_ID, "M880003", RecognitionRepository.STATE_SAVED, 953L, false, p6ExpPayloadJson, 3000L, txTime20261115 - 3_600_000L),
            ),
            liveSummaries = listOf(
                expSummary(952L, dbCsvOp),
                expSummary(953L, "auto-wx-p6-exp"),
            ),
        )

        // (a) Legacy dual-identity Alipay fallback merchant 20261129SHOP_OLD must not block 20261129SHOP, while merchant 20261129SHOP_OLD still locks
        val aliPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.ALIPAY,
                fileName = "ali-r12.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115 + 5_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "20261129SHOP"),
                    ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 5_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = null, merchantOrderNo = "20261129SHOP_OLD"),
                ),
            ),
        )
        assertEquals(ImportRowKind.REFUND, aliPlan.rows[0].kind)
        assertTrue(aliPlan.rows[0].selected)
        assertFalse(aliPlan.rows[0].selectionLocked)
        assertEquals(ImportRowKind.DUPLICATE_EXISTING, aliPlan.rows[1].kind)
        assertTrue(aliPlan.rows[1].selectionLocked)

        // (b) Typed refund origin hint prevents merchantOrderNo matching platform tradeId (same-batch, cross-batch CSV, and P6 DB),
        // while genuine merchantOrderNo matches M880002 & M880003 still auto-link
        val wxCollisionPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.WECHAT_PAY,
                fileName = "wx-r12-collision.xlsx",
                sheetName = "第一张",
                totalSheetCount = 2,
                skippedRecognizedSheetNames = listOf("第二张"),
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.NORMAL, "EXPENSE", txTime20261115 - 1_800_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "碰撞测试店", officialTradeId = "4200000001", merchantOrderNo = "M880001"),
                    ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "碰撞测试店", officialTradeId = "503000COL1", merchantOrderNo = "4200000001", originalTradeIdHint = "4200000001", originalTradeIdHintKind = OriginalTradeHintKind.MERCHANT_ORDER_NO),
                    ParsedImportRow(2, 4, ImportRowKind.REFUND, "REFUND", txTime20261115 + 1_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "碰撞测试店", officialTradeId = "503000COL2", merchantOrderNo = "4200000002", originalTradeIdHint = "4200000002", originalTradeIdHintKind = OriginalTradeHintKind.MERCHANT_ORDER_NO),
                    ParsedImportRow(3, 5, ImportRowKind.REFUND, "REFUND", txTime20261115 + 2_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "碰撞测试店", officialTradeId = "503000COL3", merchantOrderNo = "4200000003", originalTradeIdHint = "4200000003", originalTradeIdHintKind = OriginalTradeHintKind.MERCHANT_ORDER_NO),
                    ParsedImportRow(4, 6, ImportRowKind.REFUND, "REFUND", txTime20261115 + 3_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "碰撞测试店", officialTradeId = "503000OK2", merchantOrderNo = "M880002", originalTradeIdHint = "M880002", originalTradeIdHintKind = OriginalTradeHintKind.MERCHANT_ORDER_NO),
                    ParsedImportRow(5, 7, ImportRowKind.REFUND, "REFUND", txTime20261115 + 4_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "碰撞测试店", officialTradeId = "503000OK3", merchantOrderNo = "M880003", originalTradeIdHint = "M880003", originalTradeIdHintKind = OriginalTradeHintKind.MERCHANT_ORDER_NO),
                ),
            ),
        )
        assertNull(wxCollisionPlan.rows[1].refundTarget)
        assertNull(wxCollisionPlan.rows[2].refundTarget)
        assertNull(wxCollisionPlan.rows[3].refundTarget)
        assertEquals(952L, (wxCollisionPlan.rows[4].refundTarget as RefundTarget.ExistingExpense).transactionId)
        assertEquals(953L, (wxCollisionPlan.rows[5].refundTarget as RefundTarget.ExistingExpense).transactionId)
        // (c) Multi-sheet metadata propagates cleanly to ImportPlan
        assertEquals("第一张", wxCollisionPlan.sheetName)
        assertEquals(2, wxCollisionPlan.totalSheetCount)
        assertEquals(listOf("第二张"), wxCollisionPlan.skippedRecognizedSheetNames)
    }

    @Test
    fun round13UntypedLegacyTradeIdIsolationPersistedP6IdsAndWechatCrossKindReverseCollision() {
        fun p6Summary(id: Long, opKey: String) = LedgerEntrySummary(
            transaction = BusinessTransaction(
                id = id,
                operationKey = opKey,
                type = "EXPENSE",
                settlementMinor = 3000L,
                occurredAt = txTime20261115 - 3_600_000L,
                utcOffsetMin = 480,
                timePrecision = "EXACT",
                categoryId = foodParent.id,
                merchant = "截断测试商户",
                source = "AUTOMATION",
                createdAt = txTime20261115,
                updatedAt = txTime20261115,
            ),
            settlementType = "integer",
            discountType = "integer",
            feeType = "integer",
            categoryName = foodParent.name,
            categoryIconKey = null,
            categoryColorArgb = null,
            accountName = wechatAccount.name,
            singleAccountId = wechatAccount.id,
            targetAccountName = null,
            transferFromAccountId = null,
            transferToAccountId = null,
        )

        val persistedMerchantExpJson = AutomationDraftPayload(
            operationKey = "auto-ali-persisted-merchant",
            transactionType = "EXPENSE",
            amountMinor = 3000L,
            occurredAt = txTime20261115 - 3_600_000L,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "20261129008888",
            observedAmountMinor = 3000L,
            observedOccurredAt = txTime20261115 - 3_600_000L,
            observedTransactionType = "EXPENSE",
            evidenceLines = listOf("账单详情", "截断测试商户", "-30.00"),
            merchantOrderNos = listOf("20261129008888"),
        ).toJson()

        val persistedPlatformExpJson = AutomationDraftPayload(
            operationKey = "auto-ali-persisted-platform",
            transactionType = "EXPENSE",
            amountMinor = 3000L,
            occurredAt = txTime20261115 - 3_600_000L,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "20261129009999",
            observedAmountMinor = 3000L,
            observedOccurredAt = txTime20261115 - 3_600_000L,
            observedTransactionType = "EXPENSE",
            evidenceLines = listOf("账单详情", "截断测试商户", "-30.00"),
            platformTradeIds = listOf("20261129009999"),
        ).toJson()

        val wxRefundPayloadJson = AutomationDraftPayload(
            operationKey = "auto-wx-r13-rev",
            transactionType = "REFUND",
            amountMinor = 3000L,
            occurredAt = txTime20261115,
            utcOffsetMin = 480,
            timeEvidenced = true,
            tradeId = "4200001234567890",
            observedAmountMinor = 3000L,
            observedOccurredAt = txTime20261115,
            observedTransactionType = "REFUND",
            tradeIdIsPrimaryRefundId = true,
            evidenceLines = listOf("账单详情", "+30.00", "退款单号：4200001234567890", "商户单号：M2026112901"),
            linkedIdentities = listOf(
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "4200001234567890"),
                LinkedRecognitionIdentity("WECHAT", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "M2026112901"),
            ),
        ).toJson()

        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = listOf(foodParent),
            operationKeyStates = emptyMap(),
            tradeIdentities = listOf(
                // 961: Untyped legacy P6 ID (neither parsedJson nor extractedText survives) -> must NOT exact-match or heuristically auto-link
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, "20261129001234", RecognitionRepository.STATE_SAVED, 961L, false, null, 3000L, txTime20261115 - 3_600_000L, null),
                // 962: Truncated P6 payload WITHOUT platformTradeIds/merchantOrderNos -> untyped, must NOT auto-link
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, "20261129001235", RecognitionRepository.STATE_SAVED, 962L, false, "{\"operation_key\":\"auto-962\",\"transaction_type\":\"EXPENSE\",\"trade_id\":\"20261129001235\",\"evidence_lines\":[\"账单详情\"]}", 3000L, txTime20261115 - 3_600_000L, null),
                // 963: P6 payload with persisted merchantOrderNos despite truncated evidenceLines -> never matches PLATFORM_TRADE_ID
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, "20261129008888", RecognitionRepository.STATE_SAVED, 963L, false, persistedMerchantExpJson, 3000L, txTime20261115 - 3_600_000L, null),
                // 964: P6 payload with persisted platformTradeIds despite truncated evidenceLines -> exact matches PLATFORM_TRADE_ID
                TradeIdentityState("ALIPAY", RecognitionRepository.IDENTITY_TRADE_ID, "20261129009999", RecognitionRepository.STATE_SAVED, 964L, false, persistedPlatformExpJson, 3000L, txTime20261115 - 3_600_000L, null),
                // 965: WeChat P6 refund whose REFUND_TRADE_ID collides with CSV's merchantOrderNo
                TradeIdentityState("WECHAT", RecognitionRepository.IDENTITY_REFUND_TRADE_ID, "4200001234567890", RecognitionRepository.STATE_SAVED, 965L, false, wxRefundPayloadJson, 3000L, txTime20261115, null),
                TradeIdentityState("WECHAT", RecognitionRepository.IDENTITY_REFUND_FALLBACK_ALIAS, "M2026112901", RecognitionRepository.STATE_SAVED, 965L, false, wxRefundPayloadJson, 3000L, txTime20261115, null),
            ),
            liveSummaries = listOf(
                p6Summary(961L, "auto-legacy-untyped"),
                p6Summary(962L, "auto-truncated-legacy"),
                p6Summary(963L, "auto-ali-persisted-merchant"),
                p6Summary(964L, "auto-ali-persisted-platform"),
            ),
        )

        val aliPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.ALIPAY,
                fileName = "ali-r13.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "截断测试商户", officialTradeId = "20261129001234_R1", originalTradeIdHint = "20261129001234", originalTradeIdHintKind = OriginalTradeHintKind.PLATFORM_TRADE_ID),
                    ParsedImportRow(1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 1_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "截断测试商户", officialTradeId = "20261129001235_R1", originalTradeIdHint = "20261129001235", originalTradeIdHintKind = OriginalTradeHintKind.PLATFORM_TRADE_ID),
                    ParsedImportRow(2, 4, ImportRowKind.REFUND, "REFUND", txTime20261115 + 2_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "截断测试商户", officialTradeId = "20261129008888_R1", originalTradeIdHint = "20261129008888", originalTradeIdHintKind = OriginalTradeHintKind.PLATFORM_TRADE_ID),
                    ParsedImportRow(3, 5, ImportRowKind.REFUND, "REFUND", txTime20261115 + 3_000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "截断测试商户", officialTradeId = "20261129009999_R1", originalTradeIdHint = "20261129009999", originalTradeIdHintKind = OriginalTradeHintKind.PLATFORM_TRADE_ID),
                ),
            ),
        )
        assertNull(aliPlan.rows[0].refundTarget)
        assertTrue(aliPlan.rows[0].refundCandidates.none { it.exactIdentityMatch })
        assertNull(aliPlan.rows[1].refundTarget)
        assertTrue(aliPlan.rows[1].refundCandidates.none { it.exactIdentityMatch })
        assertNull(aliPlan.rows[2].refundTarget)
        assertTrue(aliPlan.rows[2].refundCandidates.none { it.exactIdentityMatch })
        assertEquals(964L, (aliPlan.rows[3].refundTarget as RefundTarget.ExistingExpense).transactionId)
        assertTrue(aliPlan.rows[3].refundCandidates.first().exactIdentityMatch)

        val wxRevPlan1 = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.WECHAT_PAY,
                fileName = "wx-r13-rev-1.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = "5030001234567890", merchantOrderNo = "4200001234567890"),
                ),
            ),
        )
        assertEquals(ImportRowKind.REFUND, wxRevPlan1.rows.single().kind)
        assertTrue(wxRevPlan1.rows.single().selected)
        assertFalse(wxRevPlan1.rows.single().selectionLocked)

        val wxRevPlan2 = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.WECHAT_PAY,
                fileName = "wx-r13-rev-2.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 3000L, accountRaw = "微信零钱", officialTradeId = null, merchantOrderNo = "4200001234567890"),
                ),
            ),
        )
        assertEquals(ImportRowKind.REFUND, wxRevPlan2.rows.single().kind)
        assertTrue(wxRevPlan2.rows.single().selected)
        assertFalse(wxRevPlan2.rows.single().selectionLocked)
    }

    @Test
    fun round14NonRefundMerchantOnlyUntypedDedupUntypedLinkAndCrossPlatformScopedIds() {
        val crossExpTx = BusinessTransaction(
            id = 900L,
            operationKey = "auto-ali-900",
            type = "EXPENSE",
            occurredAt = txTime20261115 - 600_000L,
            utcOffsetMin = 480,
            timePrecision = "EXACT",
            settlementMinor = 4800L,
            merchant = "美团美食",
            source = "AUTOMATION",
            createdAt = txTime20261115,
            updatedAt = txTime20261115,
        )
        val untypedExpTx = BusinessTransaction(
            id = 901L,
            operationKey = "auto-wx-901",
            type = "EXPENSE",
            occurredAt = txTime20261115 - 600_000L,
            utcOffsetMin = 480,
            timePrecision = "EXACT",
            settlementMinor = 3000L,
            merchant = "星巴克",
            source = "AUTOMATION",
            createdAt = txTime20261115,
            updatedAt = txTime20261115,
        )
        val crossPayloadJson = AutomationDraftPayload(
            operationKey = "auto-ali-900",
            transactionType = "EXPENSE",
            amountMinor = 4800L,
            occurredAt = txTime20261115 - 600_000L,
            utcOffsetMin = 480,
            timeEvidenced = true,
            merchant = "美团美食",
            tradeId = "ALI_P_900",
            observedAmountMinor = 4800L,
            observedMerchant = "美团美食",
            observedTransactionType = "EXPENSE",
            observedOccurredAt = txTime20261115 - 600_000L,
            platformTradeIds = listOf("ALI_P_900", "MT_P_900"),
            merchantOrderNos = listOf("MT_M_900"),
            scopedPlatformTradeIds = listOf(
                ScopedTradeId("ALIPAY", "ALI_P_900"),
                ScopedTradeId("MEITUAN", "MT_P_900"),
            ),
            scopedMerchantOrderNos = listOf(
                ScopedTradeId("MEITUAN", "MT_M_900"),
            ),
        ).toJson()

        val snapshot = ImportLookupSnapshot(
            accounts = listOf(wechatAccount),
            categories = listOf(foodParent, mealChild),
            operationKeyStates = emptyMap(),
            tradeIdentities = listOf(
                // Merchant-only legacy IDENTITY_TRADE_ID -> should NOT block CSV platform trade ID
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_TRADE_ID,
                    identityValue = "M_ONLY_1",
                    taskState = "SAVED",
                    transactionId = 850L,
                    transactionDeleted = false,
                    taskExtractedText = "商家实收\n商户单号：M_ONLY_1",
                ),
                // Proper MERCHANT_ORDER_NO -> should NOT block CSV platform trade ID
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_MERCHANT_ORDER_NO,
                    identityValue = "M_ONLY_2",
                    taskState = "SAVED",
                    transactionId = 851L,
                    transactionDeleted = false,
                ),
                // Untyped legacy expense -> CSV officialTradeId becomes unlocked SUSPECTED_DUPLICATE and blocks heuristic no-hint link
                TradeIdentityState(
                    namespace = "WECHAT",
                    identityKind = RecognitionRepository.IDENTITY_TRADE_ID,
                    identityValue = "UT_1",
                    taskState = "SAVED",
                    transactionId = 901L,
                    transactionDeleted = false,
                    taskExtractedText = "星巴克\n-30.00\n支付成功",
                ),
                // Cross-platform merged expense (ALIPAY + MEITUAN)
                TradeIdentityState(
                    namespace = "ALIPAY",
                    identityKind = RecognitionRepository.IDENTITY_TRADE_ID,
                    identityValue = "ALI_P_900",
                    taskState = "SAVED",
                    transactionId = 900L,
                    transactionDeleted = false,
                    taskParsedJson = crossPayloadJson,
                    taskSourcePackage = AutomationPlatform.ALIPAY.primaryPackage,
                ),
            ),
            liveSummaries = listOf(
                LedgerEntrySummary(
                    transaction = crossExpTx,
                    settlementType = "integer",
                    discountType = "integer",
                    feeType = "integer",
                    categoryName = foodParent.name,
                    categoryIconKey = null,
                    categoryColorArgb = null,
                    accountName = wechatAccount.name,
                    singleAccountId = wechatAccount.id,
                    targetAccountName = null,
                    transferFromAccountId = null,
                    transferToAccountId = null,
                ),
                LedgerEntrySummary(
                    transaction = untypedExpTx,
                    settlementType = "integer",
                    discountType = "integer",
                    feeType = "integer",
                    categoryName = foodParent.name,
                    categoryIconKey = null,
                    categoryColorArgb = null,
                    accountName = wechatAccount.name,
                    singleAccountId = wechatAccount.id,
                    targetAccountName = null,
                    transferFromAccountId = null,
                    transferToAccountId = null,
                ),
            ),
        )

        val nonRefundPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.WECHAT_PAY,
                fileName = "wx-r14.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(0, 2, ImportRowKind.NORMAL, "EXPENSE", txTime20261115, 480, "EXACT", 1800L, accountRaw = "微信零钱", merchant = "小店A", officialTradeId = "M_ONLY_1"),
                    ParsedImportRow(1, 3, ImportRowKind.NORMAL, "EXPENSE", txTime20261115 + 1000L, 480, "EXACT", 1900L, accountRaw = "微信零钱", merchant = "小店B", officialTradeId = "M_ONLY_2"),
                    ParsedImportRow(2, 4, ImportRowKind.NORMAL, "EXPENSE", txTime20261115 + 2000L, 480, "EXACT", 2100L, accountRaw = "微信零钱", merchant = "小店C", officialTradeId = "UT_1"),
                    // No-hint refund same merchant & amount as untyped 901L -> must NOT heuristically auto-link
                    ParsedImportRow(3, 5, ImportRowKind.REFUND, "REFUND", txTime20261115 + 3000L, 480, "EXACT", 3000L, accountRaw = "微信零钱", merchant = "星巴克", officialTradeId = "5030_NO_HINT"),
                ),
            ),
        )
        assertEquals(ImportRowKind.NORMAL, nonRefundPlan.rows[0].kind)
        assertTrue(nonRefundPlan.rows[0].selected)
        assertFalse(nonRefundPlan.rows[0].selectionLocked)
        assertEquals(ImportRowKind.NORMAL, nonRefundPlan.rows[1].kind)
        assertTrue(nonRefundPlan.rows[1].selected)
        assertFalse(nonRefundPlan.rows[1].selectionLocked)
        assertEquals(ImportRowKind.SUSPECTED_DUPLICATE, nonRefundPlan.rows[2].kind)
        assertFalse(nonRefundPlan.rows[2].selected)
        assertFalse(nonRefundPlan.rows[2].selectionLocked)
        assertNull(nonRefundPlan.rows[3].refundTarget)
        assertEquals(1, nonRefundPlan.rows[3].refundCandidates.size)
        assertFalse(nonRefundPlan.rows[3].refundCandidates.single().highConfidence)

        val aliPlan = TableImportPlanner.buildInitialPlan(
            snapshot = snapshot,
            parsed = ParsedSpreadsheet(
                format = ImportSourceFormat.ALIPAY,
                fileName = "ali-r14.csv",
                sheetName = "CSV",
                rows = listOf(
                    ParsedImportRow(
                        0, 2, ImportRowKind.REFUND, "REFUND", txTime20261115, 480, "EXACT", 4800L,
                        accountRaw = "微信零钱", merchant = "美团美食",
                        officialTradeId = "ALI_P_900_R1",
                        originalTradeIdHint = "ALI_P_900",
                        originalTradeIdHintKind = OriginalTradeHintKind.PLATFORM_TRADE_ID,
                    ),
                    ParsedImportRow(
                        1, 3, ImportRowKind.REFUND, "REFUND", txTime20261115 + 1000L, 480, "EXACT", 1200L,
                        accountRaw = "微信零钱", merchant = "独立商户",
                        officialTradeId = "ALI_OTHER_R1",
                        originalTradeIdHint = "MT_M_900",
                        originalTradeIdHintKind = OriginalTradeHintKind.MERCHANT_ORDER_NO,
                    ),
                ),
            ),
        )
        assertEquals(900L, (aliPlan.rows[0].refundTarget as RefundTarget.ExistingExpense).transactionId)
        assertTrue(aliPlan.rows[0].refundCandidates.first().exactIdentityMatch)
        assertNull(aliPlan.rows[1].refundTarget)
        assertTrue(aliPlan.rows[1].refundCandidates.isEmpty())
    }
}
