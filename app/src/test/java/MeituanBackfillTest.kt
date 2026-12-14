package dev.count.ledger.data

import dev.count.ledger.automation.AmountExtractionStatus
import dev.count.ledger.automation.AutomationDebugLog
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.DraftFieldKeys
import dev.count.ledger.automation.HistoryBackfillReason
import dev.count.ledger.automation.MeituanRetryObservation
import dev.count.ledger.automation.MultiPlatformPaymentParser
import dev.count.ledger.automation.WeChatCaptureSnapshot
import dev.count.ledger.automation.WeChatParseOutcome
import dev.count.ledger.automation.WeChatParsedDraft
import dev.count.ledger.automation.WeChatPaymentParser
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeituanBackfillTest {
    private val pkg = AutomationPlatform.MEITUAN.primaryPackage
    private val paid = 1_800_000_005_000L
    private val success = AutomationDraftPayload(
        operationKey = "test", amountMinor = 1234L, amountStatus = AmountExtractionStatus.EXACT,
        occurredAt = paid + 850, utcOffsetMin = 480, paymentChannelHint = "美团月付",
    )
    private val detail = WeChatParsedDraft(
        amountMinor = 1234L, amountStatus = AmountExtractionStatus.EXACT,
        merchant = "样例餐厅", occurredAtEpochMs = paid, timeEvidenced = true, tradeId = null,
        rawSummary = "", evidenceLines = emptyList(), paymentChannelHint = "月付",
        pageType = WeChatPaymentParser.PAGE_HISTORY_DETAIL, timeHasSeconds = true,
        matchedTimeLabel = "支付时间",
    )

    private fun matches(
        payload: AutomationDraftPayload = success,
        incoming: WeChatParsedDraft = detail,
        count: Int = 1,
        collision: Boolean = false,
        source: String = pkg,
        capturedAt: Long = paid + 850,
    ) = RecognitionIdentityHelpers.meituanMerchantlessBlocker(
        source, pkg, capturedAt, payload, incoming, count, collision,
    ) == null

    private val frame = WeChatCaptureSnapshot(
        packageName = pkg, capturedAtEpochMs = paid + 850, rootClassName = "com.meituan.PayResultActivity",
        lines = listOf("支付成功", "¥12.34", "支付方式：美团月付"),
    )
    private val immediate = detail.copy(
        pageType = WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, merchant = null, timeEvidenced = false,
        timeHasSeconds = false, matchedTimeLabel = null, occurredAtEpochMs = frame.capturedAtEpochMs,
        paymentChannelHint = "美团月付",
    )

    private fun observation(
        snapshot: WeChatCaptureSnapshot = frame,
        draft: WeChatParsedDraft = immediate,
        window: Int? = 12,
    ) = MeituanRetryObservation.from(snapshot, draft, window, 12, 1L, 3L, "ledger")

    @Test fun retryAcrossSecondUsesFirstObservationOnlyForMerchantlessMatching() {
        val first = requireNotNull(observation())
        val dispatch = frame.copy(capturedAtEpochMs = paid + 1200)
        val retry = requireNotNull(observation(dispatch))
        assertTrue(retry.confirms(first, identicalContent = true))
        val stamp = MeituanRetryObservation.Stamp(first.observedAt, first.session)
        val at = requireNotNull(stamp.forIngestion(dispatch, first.session))
        val original = success.copy(occurredAt = dispatch.capturedAtEpochMs)
        val tagged = original.copy(meituanRetryObservedAt = at)
        val restored = requireNotNull(AutomationDraftPayload.fromJsonOrNull(tagged.toJson()))
        assertEquals(paid + 850, restored.meituanRetryObservedAt)
        assertEquals(paid + 1200, restored.occurredAt)
        assertFalse(restored.timeEvidenced)
        assertTrue(restored.observedOccurredAt == null)
        assertTrue(matches(restored, capturedAt = paid + 1200))
        assertFalse(matches(restored, incoming = detail.copy(timeHasSeconds = false), capturedAt = paid + 1200))
        assertTrue(matches(restored, incoming = detail.copy(occurredAtEpochMs = paid + 1000), capturedAt = paid + 1200))
        assertFalse(matches(restored, incoming = detail.copy(occurredAtEpochMs = paid + 2000), capturedAt = paid + 1200))
        assertFalse(matches(restored, incoming = detail.copy(occurredAtEpochMs = paid - 1000), capturedAt = paid + 1200))
        assertFalse(matches(restored, incoming = detail.copy(amountMinor = 1235L), capturedAt = paid + 1200))
        assertFalse(matches(restored, incoming = detail.copy(paymentChannelHint = "美团余额"), capturedAt = paid + 1200))
        assertFalse(matches(restored, count = 2, capturedAt = paid + 1200))
        assertFalse(matches(restored, collision = true, capturedAt = paid + 1200))
        val legacy = requireNotNull(AutomationDraftPayload.fromJsonOrNull(original.toJson()))
        assertFalse(original.toJson().contains("meituan_retry_observed_at"))
        assertFalse(matches(legacy, capturedAt = paid + 1200))
        assertTrue(matches(legacy, capturedAt = paid + 850))
        assertTrue(restored.mergeDuplicateObservation(detail).meituanRetryObservedAt == null)
    }

    @Test fun refinedAmountRecalculatesSettlementAndRetiresRetryEvidence() {
        val first = success.copy(meituanRetryObservedAt = paid + 850, occurredAt = paid + 1200)
        val refined = detail.copy(amountMinor = 1200L, discountMinor = 34L)
        val aa = first.copy(markAa = true, aaParticipants = 3, aaExpectedMinor = 822L)
            .mergeDuplicateObservation(refined, allowDiscountAmountRefinement = true)
        assertEquals(1200L, aa.amountMinor)
        assertEquals(800L, aa.aaExpectedMinor)
        assertTrue(aa.meituanRetryObservedAt == null)
        val reimbursement = first.copy(markReimbursement = true, reimbursementPercent = 50,
            reimbursementExpectedMinor = 617L)
            .mergeDuplicateObservation(refined, allowDiscountAmountRefinement = true)
        assertEquals(600L, reimbursement.reimbursementExpectedMinor)
        assertTrue(reimbursement.meituanRetryObservedAt == null)
    }

    @Test fun retryDoesNotCarryAcrossChangesOrUntrustedEvidence() {
        val first = requireNotNull(observation())
        val retry = first.copy(observedAt = paid + 1200)
        assertFalse(retry.confirms(first, identicalContent = false))
        assertFalse(retry.confirms(null, identicalContent = true))
        for (other in listOf(
            retry.copy(amountMinor = 1235), retry.copy(channel = "美团余额"), retry.copy(discountMinor = 1L),
            retry.copy(windowId = 13), retry.copy(activity = "NewActivity"), retry.copy(session = 2),
            retry.copy(ledgerId = "new"), retry.copy(dbGeneration = 4), retry.copy(packageName = "com.tencent.mm"),
            retry.copy(observedAt = paid + 100), retry.copy(observedAt = paid + 1850),
        )) assertFalse(other.confirms(first, identicalContent = true))
        assertTrue(observation(window = null) == null)
        assertTrue(observation(window = 13) == null)
        assertTrue(observation(frame.copy(lines = listOf("下单成功"))) == null)
        assertTrue(observation(frame.copy(packageName = "com.tencent.mm")) == null)
        assertTrue(observation(frame.copy(checkoutAmountHintMinor = 1234)) == null)
        assertTrue(observation(draft = immediate.copy(amountMinor = null)) == null)
        assertTrue(observation(draft = immediate.copy(amountStatus = AmountExtractionStatus.AMBIGUOUS)) == null)
        assertTrue(observation(draft = immediate.copy(timeEvidenced = true)) == null)
        assertTrue(observation(draft = immediate.copy(paymentChannelHint = null)) == null)
        val stamp = MeituanRetryObservation.Stamp(first.observedAt, first.session)
        val dispatched = frame.copy(capturedAtEpochMs = paid + 1200)
        assertTrue(stamp.forIngestion(dispatched, 2L) == null)
        assertTrue(stamp.forIngestion(dispatched.copy(detailMerchantHint = "另一家"), 1L) == null)
        assertTrue(stamp.forIngestion(dispatched.copy(checkoutAmountHintMinor = 1234), 1L) == null)
        for (invalid in listOf(-1L, paid - 1, paid + 999, paid + 2000)) {
            assertFalse(matches(success.copy(meituanRetryObservedAt = invalid), capturedAt = paid + 1200))
        }
    }

    @Test fun fallbackReportsOnlyEvidenceItActuallyChecked() {
        fun reason(payload: AutomationDraftPayload = success, count: Int = 1, capturedAt: Long = paid) =
            RecognitionIdentityHelpers.meituanMerchantlessBlocker(pkg, pkg, capturedAt, payload, detail, count, false)
        assertEquals(HistoryBackfillReason.CHANNEL_UNVERIFIED, reason(success.copy(paymentChannelHint = null)))
        assertEquals(HistoryBackfillReason.MULTIPLE_RESULTS, reason(count = 2))
        assertEquals(HistoryBackfillReason.DIFFERENT_SECOND, reason(capturedAt = paid + 1000))
        assertEquals(HistoryBackfillReason.EDITED, reason(success.copy(editedFields = setOf(DraftFieldKeys.MERCHANT))))
    }

    @Test fun temporaryDiagnosticsKeepOnlyCategoriesAndStructureCopyDropsDynamicText() {
        AutomationDebugLog.setCaptureEnabled(false)
        try {
            assertTrue(AutomationDebugLog.records.value.isEmpty())
            AutomationDebugLog.setCaptureEnabled(true)
            repeat(17) { AutomationDebugLog.recordBackfill(HistoryBackfillReason.MINUTE_ONLY) }
            val records = AutomationDebugLog.records.value
            assertEquals(15, records.size)
            assertTrue(records.all { it.timestampMs == 0L && it.previewLines.isEmpty() && it.rootClassName == null })
            for (includeText in listOf(false, true)) {
                val lines = AutomationDebugLog.formatForClipboard(includeText).split("\n---\n")
                assertTrue(lines.all { it == HistoryBackfillReason.MINUTE_ONLY.summary })
            }
            AutomationDebugLog.record(
                rootClassName = "BillActivity", rawLines = listOf("测试商品"),
                outcomeSummary = "已生成草稿 · 测试商户 · ¥12.34 · 账户:测试卡",
                treeStats = "不应复制", packageName = pkg,
            )
            for (name in listOf("dev.example.BillActivity", "Bill 12.34", "Bill¥", "Bill\nSecret", "X".repeat(257))) {
                AutomationDebugLog.record(name, emptyList(), "已忽略")
            }
            val structure = AutomationDebugLog.formatForClipboard(false)
            assertEquals(
                listOf("页面类: dev.example.BillActivity", "页面类: BillActivity"),
                structure.lines().filter { it.startsWith("页面类:") },
            )
            assertFalse(structure.contains("Secret"))
            assertFalse(structure.contains("测试") || structure.contains("12.34") || structure.contains("不应复制"))
        } finally {
            AutomationDebugLog.setCaptureEnabled(false)
        }
        assertFalse(AutomationDebugLog.captureOptIn.value)
        assertTrue(AutomationDebugLog.records.value.isEmpty())
    }

    @Test fun amountPrefilterUsesOnlyObservedEvidenceAndUndiscountedOriginal() {
        fun eligible(payload: AutomationDraftPayload, original: Long? = 1500L) =
            RecognitionIdentityHelpers.matchesHistoryBackfillAmount(payload, 1234L, original)

        assertTrue(eligible(success.copy(amountMinor = 999L, discountMinor = 266L)))
        assertFalse(eligible(success.copy(observedAmountMinor = null)))
        assertFalse(eligible(success.copy(observedAmountMinor = 1235L)))
        val originalPrice = success.copy(observedAmountMinor = 1500L)
        assertTrue(eligible(originalPrice))
        assertFalse(eligible(originalPrice, original = null))
        assertFalse(eligible(originalPrice.copy(discountMinor = 266L)))
        assertFalse(matches(originalPrice))
    }

    @Test fun parsedMeituanSuccessAndDetailSurvivePayloadRoundTrip() {
        val at = LocalDateTime.of(2026, 11, 8, 12, 20, 5)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        fun parse(time: Long, vararg lines: String): WeChatParsedDraft {
            val snapshot = WeChatCaptureSnapshot(packageName = pkg, capturedAtEpochMs = time, lines = lines.toList())
            return (MultiPlatformPaymentParser.parse(snapshot) as WeChatParseOutcome.Accepted).draft
        }
        val result = parse(at + 850, "支付成功", "¥12.34", "支付方式：美团月付")
        val bill = parse(
            at + 600_000, "账单详情", "样例餐厅", "-12.34", "商户名称：样例餐厅",
            "支付时间：2026-11-08 12:20:05", "支付方式：美团月付",
        )
        assertEquals(WeChatPaymentParser.PAGE_PAYMENT_SUCCESS, result.pageType)
        assertFalse(result.timeEvidenced)
        assertEquals(1234L, result.amountMinor)
        val json = AutomationDraftPayload.fromParsed("fixture", result, 480).toJson()
        val payload = requireNotNull(AutomationDraftPayload.fromJsonOrNull(json))
        assertTrue(matches(payload, bill, capturedAt = at + 850))
        assertEquals("样例餐厅", payload.mergeDuplicateObservation(bill, preferMoreSpecificMerchant = true).merchant)
    }

    @Test fun maskedBankIsNotAnAccountIdentity() {
        val card = "招商银行储蓄卡"
        assertFalse(matches(success.copy(paymentChannelHint = card), detail.copy(paymentChannelHint = card)))
        assertFalse(matches(
            success.copy(paymentChannelHint = "招商银行储蓄卡(1234)"),
            detail.copy(paymentChannelHint = "招商银行储蓄卡(5678)"),
        ))
    }

    @Test fun sameSecondWithRecognizedChannelCanSupplementMissingMerchant() {
        assertTrue(matches())
        assertEquals("样例餐厅", success.mergeDuplicateObservation(detail, preferMoreSpecificMerchant = true).merchant)
        val edited = success.copy(note = "手写备注", editedFields = setOf(DraftFieldKeys.NOTE))
        assertTrue(matches(edited))
        assertEquals("手写备注", edited.mergeDuplicateObservation(detail, preferMoreSpecificMerchant = true).note)
    }

    @Test fun noGuessFromTimeAndAmountAlone() {
        assertFalse(matches(success.copy(paymentChannelHint = null)))
        assertFalse(matches(incoming = detail.copy(paymentChannelHint = null)))
        assertFalse(matches(incoming = detail.copy(paymentChannelHint = "美团余额")))
        for (hint in listOf("微信支付", "未知渠道", "银行卡")) {
            assertFalse(matches(success.copy(paymentChannelHint = hint), detail.copy(paymentChannelHint = hint)))
        }
        assertFalse(matches(incoming = detail.copy(merchant = null)))
        assertFalse(matches(success.copy(observedMerchant = "另一家餐厅")))
        assertFalse(matches(incoming = detail.copy(amountMinor = 1235L)))
        assertFalse(matches(success.copy(editedFields = setOf(DraftFieldKeys.MERCHANT))))
    }

    @Test fun noGuessWhenAmbiguousOrTimeUntrusted() {
        assertFalse(matches(count = 2))
        assertFalse(matches(collision = true))
        assertFalse(matches(source = "com.sankuai.meituan.takeoutnew"))
        assertFalse(matches(capturedAt = paid + 1_000))
        assertFalse(matches(incoming = detail.copy(timeHasSeconds = false)))
        assertFalse(matches(incoming = detail.copy(matchedTimeLabel = "创建时间")))
        assertFalse(matches(incoming = detail.copy(matchedTimeLabel = "下单时间")))
        assertFalse(matches(incoming = detail.copy(pageType = WeChatPaymentParser.PAGE_PAYMENT_SUCCESS)))
    }
}
