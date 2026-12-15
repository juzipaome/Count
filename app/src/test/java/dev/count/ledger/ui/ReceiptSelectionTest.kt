package dev.count.ledger.ui

import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.data.BusinessTransaction
import dev.count.ledger.data.ReceiptExpenseOption
import dev.count.ledger.data.ReceiptPart
import dev.count.ledger.data.checkedTotal
import org.junit.Assert.*
import org.junit.Test

class ReceiptSelectionTest {
    private fun expense(id: Long) = ReceiptExpenseOption(
        transaction = BusinessTransaction(id, "test-$id", "EXPENSE", 3000, 1, 480,
            merchant = "测试$id", source = "MANUAL", createdAt = 1, updatedAt = 1, version = 9),
        availableMinor = 1600,
    )

    private val a = expense(1).copy(aaStatus = "OPEN", aaParticipants = 3, aaRemaining = 1000)
    private val b = expense(2).copy(aaStatus = "OPEN", aaParticipants = 3, aaRemaining = 2000)
    private val c = expense(3).copy(aaStatus = "CLOSED", reimbursementStatus = "OPEN", reimbursementRemaining = 2300)
    private val options = listOf(a, b, c, expense(4)).associateBy { it.transaction.id }

    @Test fun pickerOnlyMutatesTemporaryIdsUntilConfirmed() {
        val original = listOf(1L)
        val chosen = original.toggleExpense(2)
        assertEquals(listOf(1L, 2L), chosen)
        assertEquals(original, chosen.toggleExpense(2))
        assertTrue(chosen.toggleExpense(null).isEmpty())
        assertEquals(listOf(1L), original)
    }

    @Test fun noSelectionClearsAnEarlierSplitOrSingle() {
        val seed = ReceiptPart(1, 810, 9, true)
        assertEquals(ReceiptSelection(), resolveReceiptSelection(emptyList(), "AA_RECEIPT",
            options, emptyMap(), seed))
        assertEquals(ReceiptSelection(), resolveReceiptSelection(emptyList(), "AA_RECEIPT",
            options, mapOf(1L to seed)))
    }

    @Test fun selectingOneUsesDirectLinkInsteadOfPrematurelyFixingAnAmount() {
        for (type in listOf("REFUND", "REBATE", "AA_RECEIPT")) {
            assertEquals(ReceiptSelection(targetId = 1), resolveReceiptSelection(listOf(1), type, options, emptyMap()))
        }
        val old = ReceiptPart(1, 600, 9)
        assertEquals(ReceiptSelection(targetId = 3), resolveReceiptSelection(listOf(3), "REIMBURSEMENT",
            options, mapOf(1L to old)))
    }

    @Test fun extendingOneRetainsManualAmountAndEndChoiceAndSuggestsOnlyNewRows() {
        val manual = ReceiptPart(2, 825, 7, true)
        val result = resolveReceiptSelection(listOf(2, 1), "AA_RECEIPT", options, emptyMap(), manual)!!
        assertNull(result.targetId)
        assertEquals(listOf(manual, ReceiptPart(1, 1000, 9, true)), result.parts)
        assertEquals(1825L, result.parts.checkedTotal(1825))
        assertThrows(IllegalArgumentException::class.java) { result.parts.checkedTotal(1824) }
    }

    @Test fun collapseAndReopenPreservesTheRemainingAmountFlagAndVersion() {
        val manual = ReceiptPart(1, 1000, 4, false)
        val current = mapOf(1L to manual, 2L to ReceiptPart(2, 800, 9))
        val one = resolveReceiptSelection(listOf(1), "AA_RECEIPT", options, current)!!
        assertEquals(ReceiptSelection(parts = listOf(manual)), one)
        val payload = AutomationDraftPayload(operationKey = "test", transactionType = "AA_RECEIPT",
            amountMinor = 1200, accountId = 5, occurredAt = 1, utcOffsetMin = 480, receiptParts = one.parts)
        val restored = requireNotNull(AutomationDraftPayload.fromJsonOrNull(payload.toJson()))
        assertNull(restored.receiptExpenseId)
        assertNull(restored.receiptAllocatedMinor)
        assertFalse(restored.receiptEndSettlement)
        assertEquals(one.parts, restored.receiptParts)
        val again = resolveReceiptSelection(listOf(1, 2), "AA_RECEIPT", options,
            restored.receiptParts.associateBy { it.expenseId })!!
        assertEquals(listOf(manual, ReceiptPart(2, 1000, 9, false)), again.parts)
    }

    @Test fun originalExpenseEligibilityAndSearchAreNotNarrowed() {
        fun choices(type: String) = filterReceiptExpenseOptions(options.values.toList(), type).map { it.transaction.id }
        assertEquals(listOf(1L, 2L), choices("AA_RECEIPT"))
        assertEquals(listOf(3L), choices("REIMBURSEMENT"))
        for (type in listOf("REFUND", "REBATE")) {
            assertEquals(options.keys.toList(), choices(type))
            assertTrue(matchesExpenseOptionQuery(c, "测试3 30.00", type, false))
            val all = resolveReceiptSelection(choices(type), type, options, emptyMap())!!
            assertEquals(4, all.parts.size)
            assertTrue(all.parts.all { it.amountMinor == 1600L && !it.endSettlement })
        }
    }

    @Test fun missingDuplicateOrIncompatibleIdsDoNotSilentlyDropAllocations() {
        for (selected in listOf(listOf(1L, 99L), listOf(1L, 1L), listOf(3L), listOf(1L, 4L))) {
            assertNull(resolveReceiptSelection(selected, "AA_RECEIPT", options, emptyMap()))
        }
    }

    @Test fun singleVersionedAmountRemainsEditableWithoutLosingAnExplicitEndChoice() {
        val original = ReceiptPart(1, 800, 4)
        assertEquals(ReceiptPart(1, 1000, 4, true), original.withAllocationInput("10", "AA_RECEIPT", a, null))
        assertEquals(ReceiptPart(1, 1000, 4, false), original.withAllocationInput("10", "AA_RECEIPT", a, false))
        for (raw in listOf("", " ", "0", "-5", "1.234", "非金额", "12.01")) {
            val unfinished = original.withAllocationInput(raw, "AA_RECEIPT", a, null)
            assertEquals(original.expenseVersion, unfinished.expenseVersion)
            assertThrows(IllegalArgumentException::class.java) { listOf(unfinished).checkedTotal(1200) }
        }
        val claim = ReceiptPart(3, 100, 2, true)
        assertEquals(claim.copy(amountMinor = 650), claim.withAllocationInput("6.50", "REIMBURSEMENT", c, null))
    }

    @Test fun managementRetainsVersionedRowsAndUsesPriorCapacity() {
        val closed = ReceiptPart(3, 500, 7)
        val retained = resolveReceiptSelection(listOf(3), "AA_RECEIPT", options,
            mapOf(3L to closed), baseline = mapOf(3L to 500L), managing = true)
        assertEquals(ReceiptSelection(parts = listOf(closed)), retained)
        val existing = listOf(ReceiptPart(1, 310, 5), closed)
        val roundTrip = resolveReceiptSelection(existing.map { it.expenseId }, "AA_RECEIPT", options,
            existing.associateBy { it.expenseId }, baseline = existing.associate { it.expenseId to it.amountMinor },
            managing = true)
        assertEquals(ReceiptSelection(parts = existing), roundTrip)
        val reimbursement = resolveReceiptSelection(listOf(3), "REIMBURSEMENT", options,
            emptyMap(), baseline = mapOf(3L to 500L), managing = true)!!
        assertEquals(ReceiptSelection(parts = listOf(ReceiptPart(3, 2100, 9))), reimbursement)
    }
}
