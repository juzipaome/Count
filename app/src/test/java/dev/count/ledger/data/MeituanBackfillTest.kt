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
        val stamp = MeituanRetryObservation.Stamp(first.observedAt)
        val at = requireNotNull(stamp.forIngestion(dispatch))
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
        val stamp = MeituanRetryObservation.Stamp(first.observedAt)
        val dispatched = frame.copy(capturedAtEpochMs = paid + 1200)
        assertEquals(first.observedAt, stamp.forIngestion(dispatched))
        assertTrue(stamp.forIngestion(dispatched.copy(detailMerchantHint = "另一家")) == null)
        assertTrue(stamp.forIngestion(dispatched.copy(checkoutAmountHintMinor = 1234)) == null)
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

    @Test fun replayUsesOnlyMatchingObservedHistoryWithoutClaimingAnOrderIdentity() {
        fun parse(vararg labels: String): WeChatParsedDraft {
            val lines = listOf("账单详情", "样例餐厅", "-12.34", "商户名称：样例餐厅", *labels, "支付方式：美团月付")
            return (MultiPlatformPaymentParser.parse(WeChatCaptureSnapshot(
                packageName = pkg, capturedAtEpochMs = 1800000000000L, lines = lines,
            )) as WeChatParseOutcome.Accepted).draft
        }
        for (label in listOf("创建时间", "下单时间", "支付时间")) {
            for (time in listOf("12:20", "12:20:05")) {
                val raw = "$label：2026-11-08 $time"
                val draft = parse(raw)
                assertEquals(label, draft.matchedTimeLabel)
                val saved = requireNotNull(AutomationDraftPayload.fromJsonOrNull(
                    AutomationDraftPayload.fromParsed("fixture", draft, 480).toJson(),
                ))
                fun same(next: WeChatParsedDraft, prior: AutomationDraftPayload = saved) =
                    RecognitionIdentityHelpers.sameHistoryEvidence(prior, next, emptyList(), AutomationPlatform.MEITUAN, posted = true)
                assertTrue(same(parse(raw)))
                assertFalse(same(draft.copy(timeHasSeconds = !draft.timeHasSeconds)))
                assertFalse(same(draft.copy(occurredAtEpochMs = draft.occurredAtEpochMs + 1000)))
                assertFalse(same(draft.copy(merchant = "不同商户")))
                assertFalse(same(draft.copy(amountMinor = 1235)))
                assertFalse(same(draft.copy(pageType = WeChatPaymentParser.PAGE_PAYMENT_SUCCESS)))
                // C4: User edits to display fields (AMOUNT/ACCOUNT/MERCHANT/NOTE) do NOT break observed-fact matching
                assertTrue(same(draft, saved.copy(editedFields = setOf(DraftFieldKeys.AMOUNT, DraftFieldKeys.ACCOUNT, DraftFieldKeys.MERCHANT))))
                // C4: Unique posted ID-less record allows silent binding when the same history detail reveals a tradeId
                assertTrue(same(draft.copy(tradeId = "new-order")))
                // Conflicting existing tradeId still strictly rejected
                assertFalse(same(draft.copy(tradeId = "new-order"), saved.copy(tradeId = "other-order")))
            }
        }
        assertEquals("支付时间", parse("下单时间：2026-11-08 12:20:05", "支付时间：2026-11-08 12:21:09").matchedTimeLabel)
    }

    private fun detail(platform: AutomationPlatform, vararg lines: String): WeChatParsedDraft {
        val outcome = MultiPlatformPaymentParser.parse(WeChatCaptureSnapshot(
            packageName = platform.primaryPackage, capturedAtEpochMs = 1800000000000L, lines = lines.toList(),
        ))
        check(outcome is WeChatParseOutcome.Accepted) { outcome.toString() }
        return outcome.draft
    }

    @Test fun replayRefundNumberIsNotItsOriginalOrder() {
        fun refund(time: String, id: String?) = detail(AutomationPlatform.PINDUODUO,
            "账单详情", "样例餐厅", "+12.34", "退款成功", "退款金额：12.34", "商户名称：样例餐厅",
            "退款时间：2026-11-08 $time", "交易单号：202611081111111111", id?.let { "退款单号：$it" }.orEmpty(),
        )
        val a = refund("12:20", "202611082222222222")
        val b = refund("12:20", "202611083333333333")
        assertTrue(a.tradeIdIsPrimaryRefundId && b.tradeIdIsPrimaryRefundId)
        assertTrue("202611081111111111" in a.secondaryTradeIds && a.secondaryTradeIds == b.secondaryTradeIds)
        val before = AutomationDraftPayload.fromParsed("fixture", a, 480)
        assertTrue(RecognitionIdentityHelpers.primaryObservationMatches(before, a.copy(merchant = "退款-样例餐厅"), true))
        assertFalse(RecognitionIdentityHelpers.primaryObservationMatches(before, b, true))
        assertTrue(RecognitionIdentityHelpers.allowsWeakObservation(before, a, AutomationPlatform.PINDUODUO))
        assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(before, b, AutomationPlatform.PINDUODUO))
        assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(before, refund("12:20", null), AutomationPlatform.PINDUODUO))
        assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(before, refund("12:20:00", null), AutomationPlatform.PINDUODUO))
        val precise = refund("12:20:00", null)
        val originalOnly = AutomationDraftPayload.fromParsed("fixture", precise, 480)
        assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(originalOnly, precise.copy(merchant = "其他店铺"), AutomationPlatform.PINDUODUO))
        assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(originalOnly, precise.copy(merchant = null), AutomationPlatform.PINDUODUO))
        assertTrue(RecognitionIdentityHelpers.allowsWeakObservation(originalOnly, precise, AutomationPlatform.PINDUODUO))
    }

    @Test fun replayIncomeDoesNotSwallowAnotherPayerOrMinuteOnlyReceipt() {
        fun receipt(payer: String, id: String) = detail(AutomationPlatform.WECHAT,
            "账单详情", "样例群收款", "+12.34", "当前状态", "收款成功", "付款方：$payer",
            "收款时间：2026-11-08 12:20", "交易单号：$id",
        )
        val a = receipt("样例甲", "202611081111111111")
        val b = receipt("样例乙", "202611082222222222")
        assertEquals(WeChatPaymentParser.TX_TYPE_INCOME, a.transactionType)
        assertEquals("样例甲", a.merchant)
        assertEquals("样例乙", b.merchant)
        assertTrue(a.tradeId != null && b.tradeId != null && a.tradeId != b.tradeId)
        val before = AutomationDraftPayload.fromParsed("fixture", a, 480)
        assertFalse(RecognitionIdentityHelpers.sameObservedPartyAndType(before, b))
        assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(before, a.copy(tradeId = null, platformTradeIds = emptyList()), AutomationPlatform.WECHAT))
        assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(before, a.copy(transactionType = "EXPENSE"), AutomationPlatform.WECHAT))
    }

    @Test fun replayNaturalIdRevealPreservesEditsAndDoesNotCreateIdByItself() {
        val first = detail(AutomationPlatform.MEITUAN, "账单详情", "样例餐厅", "-12.34",
            "商户名称：样例餐厅", "下单时间：2026-11-08 12:20", "支付方式：美团月付")
        val draft = AutomationDraftPayload.fromParsed("fixture", first, 480).copy(
            editedFields = setOf(DraftFieldKeys.MERCHANT), merchant = "用户保留的称呼",
        )
        val next = first.copy(tradeId = "202611081111111111", platformTradeIds = listOf("202611081111111111"))
        assertTrue(RecognitionIdentityHelpers.sameHistoryEvidence(draft, next, emptyList(), AutomationPlatform.MEITUAN, posted = false))
        // C4: Already-posted ID-less task can also silently bind a newly revealed tradeId on exact same history evidence
        assertTrue(RecognitionIdentityHelpers.sameHistoryEvidence(draft, next, emptyList(), AutomationPlatform.MEITUAN, posted = true))
        assertEquals(null, draft.mergeDuplicateObservation(first).tradeId)
        assertFalse(RecognitionIdentityHelpers.sameHistoryEvidence(
            draft, next.copy(evidenceLines = listOf("不同页面")), emptyList(), AutomationPlatform.MEITUAN, posted = false))
        val merged = draft.mergeDuplicateObservation(next)
        assertEquals(next.tradeId, merged.tradeId)
        assertEquals("用户保留的称呼", merged.merchant)
        assertFalse(RecognitionIdentityHelpers.sameHistoryEvidence(merged, next.copy(tradeId = "other"), emptyList(),
            AutomationPlatform.MEITUAN, posted = false))
    }

    @Test fun replayCommonHistoryAcrossSupportedPackages() {
        for (platform in AutomationPlatform.entries) {
            val bill = detail(platform, "账单详情", "样例店铺", "-12.34", "支付成功",
                "支付时间：2026-11-08 12:20", "商户名称：样例店铺", "付款方式：零钱")
            val p = AutomationDraftPayload.fromParsed("fixture", bill, 480)
            assertTrue(platform.name, RecognitionIdentityHelpers.sameHistoryEvidence(p, bill, emptyList(), platform, posted = true))
            val weak = bill.copy(merchant = null)
            assertTrue(RecognitionIdentityHelpers.sameHistoryMinute(p, weak))
            assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(p, weak, platform))
        }
    }

    @Test fun replayScreenShapedWeChatAndPddDetails() {
        fun income(name: String, second: String, id: String) = detail(AutomationPlatform.WECHAT,
            "账单详情", "群收款-来自$name", "+28.67", "当前状态", "已存入零钱", "收款详情", "查看",
            "收款时间", "2026-11-08 12:20:$second", "交易单号", id,
        )
        val a = income("样例甲", "05", "1".repeat(40))
        val b = income("样例乙", "18", "2".repeat(40))
        assertEquals("1".repeat(40), a.tradeId)
        assertEquals("2".repeat(40), b.tradeId)
        assertEquals("群收款-来自样例甲", a.merchant)
        assertEquals("群收款-来自样例乙", b.merchant)
        assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(AutomationDraftPayload.fromParsed("fixture", a, 480), b, AutomationPlatform.WECHAT))

        val refund = detail(AutomationPlatform.PINDUODUO, "账单详情", "账单详情", "退款-样例店铺", "+12.34",
            "已退款", "扣款账单", "退款商品", "样例商品", "订单详情", "退款时间", "2026-11-08 12:20:05",
            "退款至", "零钱", "退款单号", "59" + "2".repeat(27), "交易单号", "19" + "3".repeat(27))
        assertTrue(refund.tradeIdIsPrimaryRefundId)
        assertEquals("59" + "2".repeat(27), refund.tradeId)
        assertTrue("19" + "3".repeat(27) in refund.secondaryTradeIds)
    }

    @Test fun replayUncertainIdAndDetailChangesCannotAuthorizeMerge() {
        val first = "59" + "2".repeat(15)
        val last = "2".repeat(12)
        val labels = WeChatPaymentParser.strictRefundPrimaryIdLabels
        assertEquals(first + last, WeChatPaymentParser.extractTradeId(listOf("退款单号", first + last), labels))
        assertEquals(null, WeChatPaymentParser.extractTradeId(listOf("退款单号", first, last), labels))
        assertEquals(null, WeChatPaymentParser.extractTradeId(listOf("退款单号：$first", last), labels))
        val split = detail(AutomationPlatform.PINDUODUO, "账单详情", "账单详情", "退款-样例店铺", "+12.34",
            "已退款", "扣款账单", "退款商品", "样例商品", "订单详情", "退款时间", "2026-11-08 12:20:05",
            "退款至", "零钱", "退款单号", first, last, "交易单号", "19" + "3".repeat(27))
        assertFalse(split.tradeIdIsPrimaryRefundId)
        assertFalse(split.tradeId == first || first in split.secondaryTradeIds)
        val unsupported = MultiPlatformPaymentParser.parse(WeChatCaptureSnapshot(
            capturedAtEpochMs = 1800000000000L, lines = listOf("你发起的群收款", "每份金额", "28.67", "已支付"),
        ))
        assertEquals(WeChatParseOutcome.Ignored("self_initiated_group_collection"), unsupported)
        val platform = AutomationPlatform.MEITUAN
        fun order(goods: String, channel: String) = detail(platform, "账单详情", "样例餐厅", "-12.34",
            "商户名称：样例餐厅", "下单时间：2026-11-08 12:20", "支付方式：$channel", "商品说明：$goods")
        val saved = AutomationDraftPayload.fromParsed("fixture", order("甲餐", "美团月付"), 480)
        for (next in listOf(order("乙餐", "美团月付"), order("甲餐", "美团余额"))) {
            assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(saved, next, platform))
            assertFalse(RecognitionIdentityHelpers.sameHistoryEvidence(saved, next, emptyList(), platform, posted = true))
        }
    }

    @Test fun primaryIdentityBeatsMerchantSpellingButNotTypeOrDifferentIds() {
        val bill = detail(AutomationPlatform.WECHAT, "账单详情", "样例店铺", "-12.34", "支付成功",
            "支付时间：2026-11-08 12:20", "商户名称：样例店铺", "交易单号：" + "1".repeat(40))
        val old = AutomationDraftPayload.fromParsed("fixture", bill, 480).copy(observedTransactionType = null)
        val renamed = bill.copy(merchant = "另一主体全称")
        assertTrue(RecognitionIdentityHelpers.primaryObservationMatches(old, renamed, true))
        assertFalse(RecognitionIdentityHelpers.primaryObservationMatches(old, renamed, false))
        assertFalse(RecognitionIdentityHelpers.primaryObservationMatches(old, renamed.copy(tradeId = "2".repeat(40), platformTradeIds = listOf("2".repeat(40))), true))
        assertFalse(RecognitionIdentityHelpers.primaryObservationMatches(old, renamed.copy(transactionType = "REFUND"), true))
    }

    @Test fun nonWalletMerchantFallbackMustNotOverrideParty() {
        fun bill(label: String, merchant: String) = detail(AutomationPlatform.MEITUAN, "账单详情",
            merchant, "-12.34", "商户名称：$merchant", "支付时间：2026-11-08 12:20", "$label：202611081111111111")
        for (label in listOf("商户单号", "订单号", "外部单号", "交易单号")) {
            val a = bill(label, "样例甲店")
            val b = bill(label, "样例乙店")
            assertEquals("202611081111111111", a.tradeId)
            val p = AutomationDraftPayload.fromParsed("fixture", a, 480)
            assertEquals(label, label == "交易单号", RecognitionIdentityHelpers.primaryObservationMatches(p, b, true))
            assertFalse(RecognitionIdentityHelpers.primaryObservationMatches(p, bill("商户单号", "样例乙店"), true))
            assertFalse(RecognitionIdentityHelpers.primaryObservationMatches(p.copy(platformTradeIds = emptyList()), b, true))
        }
    }

    @Test fun explicitPlatformNumberOutranksMerchantFallbackAndSurvivesLegacyPayload() {
        val merchant = "202611081111111111"
        val primary = "202611082222222222"
        for (platform in listOf(AutomationPlatform.WECHAT, AutomationPlatform.MEITUAN)) {
            fun parseId(label: String, id: String, name: String, alias: String = "商户单号：$merchant") =
                detail(platform, "账单详情", name, "-12.34", "支付成功", "商户名称：$name",
                    "支付时间：2026-11-08 12:20", alias, "$label：$id")
            for (label in listOf("交易号", "流水号")) {
                val a = parseId(label, primary, "样例甲店")
                val b = parseId(label, primary, "样例乙店", "")
                assertEquals(primary, a.tradeId)
                assertEquals(primary, b.tradeId)
                val saved = AutomationDraftPayload.fromParsed("fixture", a, 480)
                for (legacy in listOf(primary, merchant, null)) {
                    val old = saved.copy(tradeId = legacy)
                    assertTrue(RecognitionIdentityHelpers.primaryObservationMatches(old, b, true))
                    assertFalse(RecognitionIdentityHelpers.primaryObservationMatches(
                        old, parseId(label, "202611083333333333", "样例甲店"), true))
                }
            }
        }
    }

    @Test fun ordinaryAliasAllowsMixedPrecisionWithinOneMinuteOnly() {
        val platform = AutomationPlatform.MEITUAN
        fun bill(time: String, name: String) = detail(platform, "账单详情", name, "-12.34",
            "商户名称：$name", "支付时间：2026-11-08 $time", "支付方式：美团月付")
        val minute = bill("12:20", "样例餐厅")
        val second = bill("12:20:58", "样例餐厅(东店)")
        fun accepts(a: WeChatParsedDraft, b: WeChatParsedDraft, alias: Boolean = true) =
            RecognitionIdentityHelpers.allowsWeakObservation(
                AutomationDraftPayload.fromParsed("fixture", a, 480), b, platform, matchingAlias = alias)
        assertTrue(accepts(minute, second))
        assertTrue(accepts(second, minute))
        assertTrue(accepts(minute, second.copy(merchant = "样例餐厅有限公司")))
        assertFalse(accepts(minute, second, false))
        assertFalse(accepts(minute, bill("12:21:00", "样例餐厅")))
        assertFalse(accepts(minute, second.copy(amountMinor = 999L)))
        assertFalse(accepts(minute, second.copy(merchant = null)))
        assertFalse(accepts(minute.copy(merchant = "样例餐厅(西店)"), second))
        assertFalse(accepts(minute, second.copy(matchedTimeLabel = "下单时间")))
    }

    @Test fun replayPayerTitleNeedsAnExactWeChatIncomeIdentity() {
        val platform = AutomationPlatform.WECHAT
        val id = "1".repeat(40)
        for (title in listOf("群收款-来自样例甲", "转账收款-样例甲")) {
            fun receipt(payer: String) = detail(platform, "账单详情", title, "+12.34", "当前状态",
                "收款成功", payer, "收款时间：2026-11-08 12:20", "交易单号：$id")
            val p = AutomationDraftPayload.fromParsed("fixture", receipt(""), 480)
            val next = receipt("付款方：样例甲")
            assertEquals(title, p.observedMerchant)
            assertEquals("样例甲", next.merchant)
            assertTrue(RecognitionIdentityHelpers.primaryObservationMatches(p, next, true))
            assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(p, next, platform))
            assertTrue(RecognitionIdentityHelpers.primaryObservationMatches(p, receipt("付款方：样例乙"), true))
            assertFalse(RecognitionIdentityHelpers.primaryObservationMatches(p, next.copy(tradeId = null), true))
            assertFalse(RecognitionIdentityHelpers.primaryObservationMatches(p, next, false))
        }
    }

    @Test fun replayOrderAndPaymentTimeAreDistinctEvenAtSameDisplayedSecond() {
        val platform = AutomationPlatform.MEITUAN
        for (time in listOf("12:20", "12:20:05")) {
            fun order(label: String) = detail(platform, "账单详情", "样例餐厅", "-12.34", "商户名称：样例餐厅",
                "$label：2026-11-08 $time", "支付方式：美团月付")
            val mixed = detail(platform, "账单详情", "样例餐厅", "-12.34", "商户名称：样例餐厅",
                "支付时间：待更新", "下单时间：2026-11-08 $time", "支付方式：美团月付")
            assertEquals("下单时间", mixed.matchedTimeLabel)
            val pending = AutomationDraftPayload.fromParsed("fixture", mixed, 480)
            val paidOnly = order("支付时间")
            val identifiedPayment = paidOnly.copy(tradeId = "9".repeat(24))
            assertTrue(RecognitionIdentityHelpers.sameHistoryEvidence(pending, mixed, emptyList(), platform, posted = false))
            // A no-ID intermediate payment must not give the order draft a payment key.
            for (frame in listOf(paidOnly, identifiedPayment)) {
                assertFalse(RecognitionIdentityHelpers.sameHistoryEvidence(pending, frame, emptyList(), platform, posted = false))
                assertFalse(RecognitionIdentityHelpers.sameHistoryEvidence(pending, frame, emptyList(), platform, posted = true))
                assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(pending, frame, platform))
            }
            assertFalse(RecognitionIdentityHelpers.sameHistoryEvidence(
                pending, mixed.copy(tradeId = "123456789"), emptyList(), platform, posted = false))
            for (label in listOf("下单时间", "创建时间")) {
                val p = AutomationDraftPayload.fromParsed("fixture", order(label), 480)
                val paid = order("支付时间")
                assertEquals(p.observedOccurredAt, paid.occurredAtEpochMs)
                assertFalse(RecognitionIdentityHelpers.allowsWeakObservation(p, paid, platform))
                assertFalse(RecognitionIdentityHelpers.sameHistoryEvidence(p, paid, emptyList(), platform, posted = true))
                assertFalse(RecognitionIdentityHelpers.sameHistoryEvidence(p, paid, emptyList(), platform, posted = false))
                assertFalse(RecognitionIdentityHelpers.sameHistoryEvidence(
                    p, paid.copy(tradeId = "123456789"), emptyList(), platform, posted = false))
            }
        }
    }

    @Test fun replayTruncatedHistoryCannotPlantASecondKeyOrClaimAnId() {
        val platform = AutomationPlatform.MEITUAN
        val time = "2026-11-08 12:20:05"
        for ((visible, hidden, later) in listOf(
            Triple("支付时间：待更新", "下单时间：$time", "支付时间：$time"),
            Triple("下单时间：$time", "支付时间：$time", "下单时间：$time"),
        )) {
            val first = detail(platform, "账单详情", "样例餐厅", "-12.34", "商户名称：样例餐厅",
                visible, "支付方式：美团月付", "交易服务", "查看记录", "其他信息", hidden)
            assertEquals(hidden.substringBefore("："), first.matchedTimeLabel)
            assertFalse(hidden in first.evidenceLines)
            val pending = requireNotNull(AutomationDraftPayload.fromJsonOrNull(
                AutomationDraftPayload.fromParsed("fixture", first, 480).toJson()))
            val laterFrame = detail(platform, "账单详情", "样例餐厅", "-12.34", "商户名称：样例餐厅", later, "支付方式：美团月付")
            for (frame in listOf(laterFrame, laterFrame.copy(tradeId = "9".repeat(24)))) {
                assertFalse(RecognitionIdentityHelpers.sameHistoryEvidence(pending, frame, emptyList(), platform, posted = false))
                assertFalse(RecognitionIdentityHelpers.sameHistoryEvidence(
                    pending.copy(evidenceLines = emptyList()), frame, emptyList(), platform, posted = false))
            }
        }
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
