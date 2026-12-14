package dev.count.ledger.automation

// Job-local comparison only. The queue receives a timestamp and session number, never the preview.
internal data class MeituanRetryObservation(
    val observedAt: Long,
    val packageName: String,
    val windowId: Int,
    val activity: String,
    val session: Long,
    val dbGeneration: Long,
    val ledgerId: String,
    val amountMinor: Long,
    val channel: String,
    val discountMinor: Long,
) {
    fun confirms(first: MeituanRetryObservation?, identicalContent: Boolean): Boolean =
        identicalContent && first != null && first.copy(observedAt = observedAt) == this &&
            validFirstTime(first.observedAt, observedAt) != null

    data class Stamp(val observedAt: Long, val session: Long) {
        fun forIngestion(
            snapshot: WeChatCaptureSnapshot,
            currentSession: Long,
        ): Long? {
            if (session != currentSession || snapshot.checkoutAmountHintMinor != null ||
                snapshot.detailMerchantHint != null
            ) return null
            return validFirstTime(observedAt, snapshot.capturedAtEpochMs)
        }
    }

    companion object {
        const val FIRST_RETRY_MS = 350L
        private val successHeaders = setOf("支付成功", "美团支付成功", "付款成功", "买单成功", "交易成功")

        // This corrects one sub-second boundary crossing only. Never a trusted payment timestamp.
        fun validFirstTime(first: Long?, capturedAt: Long): Long? = first?.takeIf {
            it > 0L && capturedAt > it && capturedAt - it in FIRST_RETRY_MS..999L &&
                capturedAt / 1000L == it / 1000L + 1L
        }

        fun from(
            snapshot: WeChatCaptureSnapshot,
            parsed: WeChatParsedDraft,
            windowId: Int?,
            eventWindowId: Int,
            session: Long,
            dbGeneration: Long,
            ledgerId: String?,
        ): MeituanRetryObservation? {
            val activity = snapshot.rootClassName?.takeIf { it.isNotBlank() } ?: return null
            val amount = parsed.amountMinor ?: return null
            val channel = parsed.paymentChannelHint ?: return null
            if (snapshot.packageName !in AutomationPlatform.MEITUAN.packages ||
                windowId == null || windowId < 0 || windowId != eventWindowId || ledgerId.isNullOrBlank() ||
                snapshot.checkoutAmountHintMinor != null || snapshot.detailMerchantHint != null ||
                snapshot.lines.none { it.trim() in successHeaders } ||
                parsed.pageType != WeChatPaymentParser.PAGE_PAYMENT_SUCCESS ||
                parsed.transactionType != WeChatPaymentParser.TX_TYPE_EXPENSE ||
                parsed.timeEvidenced || parsed.amountStatus != AmountExtractionStatus.EXACT || amount <= 0L ||
                !parsed.merchant.isNullOrBlank() ||
                !WeChatAccountMatcher.sameKnownChannel(channel, channel, AutomationPlatform.MEITUAN)
            ) return null
            return MeituanRetryObservation(
                snapshot.capturedAtEpochMs, snapshot.packageName, windowId, activity,
                session, dbGeneration, ledgerId, amount, channel, parsed.discountMinor,
            )
        }
    }
}
