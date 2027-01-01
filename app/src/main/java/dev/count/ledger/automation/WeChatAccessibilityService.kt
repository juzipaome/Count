/*
 * Bounded Accessibility tree traversal and window debounce patterns incorporate ideas from:
 * - helh1723-lang/moji-android (MIT License, Copyright (c) 2026 helh1723-lang)
 */
package dev.count.ledger.automation

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.count.ledger.LedgerApplication
import dev.count.ledger.core.Money
import dev.count.ledger.data.IngestResult
import dev.count.ledger.data.RecognitionRepository
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import dev.count.ledger.core.BillLocationSource
import dev.count.ledger.core.hasForegroundLocation
import dev.count.ledger.core.hasLocationPermission
import dev.count.ledger.data.isNearBillTime
import kotlinx.coroutines.withContext

class WeChatAccessibilityService : AccessibilityService() {
    private data class CapturedPayload(
        val snapshot: WeChatCaptureSnapshot,
        val treeStats: String,
        val baseActivityClass: String?,
        val dbGeneration: Long,
        val ledgerInstanceId: String?,
        val retryStamp: MeituanRetryObservation.Stamp? = null,
    )

    private data class PendingCheckoutHint(
        val amountMinor: Long,
        val expiresAtMs: Long,
        val recordedAtMs: Long = 0L,
        val fromPaymentSuccess: Boolean = false,
    )

    private data class TreeCaptureResult(
        val lines: List<String>,
        val windowCount: Int,
        val visitedNodes: Int,
        val maxDepth: Int,
        val truncated: Boolean,
        val webViewCount: Int,
        val maxWebViewChildren: Int,
        val visibleWebViewCount: Int = 0,
        val abortedAsExcluded: Boolean = false,
        val abortedMarker: String? = null,
        val segments: List<List<String>> = listOf(lines),
        val singleActiveWindowId: Int? = null,
    ) {
        fun formatStats(): String =
            "窗口:$windowCount 节点:$visitedNodes(深$maxDepth${if (truncated) ",截断" else ""}) WebView:$webViewCount(可见$visibleWebViewCount,子$maxWebViewChildren)"
    }

    private sealed interface PassCaptureOutcome {
        data class Ready(val capture: TreeCaptureResult) : PassCaptureOutcome
        data class Skipped(val reason: String, val treeStats: String) : PassCaptureOutcome
        data object NotAllowed : PassCaptureOutcome
    }

    private class TreeWalkState {
        val lines = ArrayList<String>(48)
        val segmentStarts = ArrayList<Int>(4)
        var visitedNodes = 0
        var collectedChars = 0
        var maxDepth = 0
        var truncated = false
        var webViewCount = 0
        var maxWebViewChildren = 0
        var visibleWebViewCount = 0
        var abortedAsExcluded = false
        var abortedMarker: String? = null
        val hiddenWebViewLines = ArrayList<String>(24)
        var hiddenWebViewNodes = 0
        var hiddenWebViewAbortedMarker: String? = null
    }

    private val serviceExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        AutomationDebugLog.serviceEvent(applicationContext, "后台异常（${throwable.javaClass.simpleName}）")
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + serviceExceptionHandler)
    private val enabledPlatforms = AtomicReference<Set<AutomationPlatform>>(emptySet())
    private val snapshotChannel = Channel<CapturedPayload>(
        capacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private var debounceJob: Job? = null
    private val retrySession = AtomicLong()

    private val lastActivityByPackage = ConcurrentHashMap<String, String>()
    private val lastEventClassByPackage = ConcurrentHashMap<String, String>()
    private val lastAllowedWindowByPackage = ConcurrentHashMap<String, AllowedWindowRecord>()
    private val lastBlockedWindowIdByPackage = ConcurrentHashMap<String, Int>()
    private val checkoutSessionArmedUntil = ConcurrentHashMap<AutomationPlatform, Long>()
    private val recentLocationCheckoutAt = ConcurrentHashMap<AutomationPlatform, Long>()
    private val capturedInCurrentSession = ConcurrentHashMap<AutomationPlatform, Boolean>()
    private val pendingCheckoutHints = ConcurrentHashMap<AutomationPlatform, PendingCheckoutHint>()
    private val lastDetailMerchantByActivity = ConcurrentHashMap<String, String>()

    @Volatile
    private var currentPackageName: String? = null

    @Volatile
    private var lastWalletPaymentActivityAtMs: Long = 0L

    @Volatile
    private var lastDispatchedFingerprint: String? = null

    @Volatile
    private var lastDispatchedAtMs: Long = 0L

    private val lastStateEventTexts = ArrayList<String>(MAX_EVENT_TEXTS)
    private val activityClassCache = HashMap<String, Boolean>()

    @Volatile
    private var lastSkippedWindowKey: String? = null

    @Volatile
    private var debounceBurstStartedAtMs: Long = 0L

    @Volatile
    private var pendingTrailingContentChange: Boolean = false

    @Volatile
    private var nresSettleStartedAtMs: Long = 0L

    @Volatile
    private var historyDetailEnabled: Boolean = true

    private fun updateServicePackageNames(enabled: Set<AutomationPlatform>) {
        runCatching {
            val info = serviceInfo ?: return
            info.packageNames = if (enabled.isEmpty()) {
                arrayOf(NOOP_PACKAGE)
            } else {
                enabled.flatMap { it.packages }.toTypedArray()
            }
            serviceInfo = info
        }
    }

    /**
     * Returns true when [className] names a real Activity (a page transition).
     * Dialogs, Kinda half-screen sheets and popup windows resolve to false so they keep
     * the current host Activity instead of overwriting it.
     */
    private fun isActivityTransition(packageName: String, className: String): Boolean {
        if (className.startsWith("android.") || className.startsWith("androidx.")) return false
        val cacheKey = "$packageName/$className"
        synchronized(activityClassCache) { activityClassCache[cacheKey] }?.let { return it }
        val canSeePackage = runCatching {
            packageManager.getPackageInfo(packageName, 0)
        }.isSuccess
        val resolved = if (canSeePackage) {
            runCatching {
                packageManager.getActivityInfo(ComponentName(packageName, className), 0)
            }.isSuccess
        } else {
            looksLikeActivityClassName(className)
        }
        synchronized(activityClassCache) {
            if (activityClassCache.size > 512) activityClassCache.clear()
            activityClassCache[cacheKey] = resolved
        }
        return resolved
    }

    private fun recordSkippedWindowClass(
        packageName: String,
        className: String,
        outcomeSummary: String,
        treeStats: String = "",
    ) {
        val key = "$packageName|$className|$outcomeSummary"
        if (key == lastSkippedWindowKey) return
        lastSkippedWindowKey = key
        if (!AutomationDebugLog.isCaptureActive(applicationContext)) return
        // Class name only; no node text is read for gated/non-payment pages.
        AutomationDebugLog.record(
            rootClassName = className,
            rawLines = emptyList(),
            outcomeSummary = outcomeSummary,
            treeStats = treeStats,
            packageName = packageName,
        )
    }

    private fun activeCheckoutHint(platform: AutomationPlatform, nowMs: Long): Long? {
        val hint = pendingCheckoutHints[platform] ?: return null
        return if (nowMs <= hint.expiresAtMs) {
            hint.amountMinor
        } else {
            pendingCheckoutHints.remove(platform, hint)
            null
        }
    }

    private fun isCheckoutArmed(platform: AutomationPlatform, nowMs: Long): Boolean {
        val ownArmed = checkoutSessionArmedUntil[platform]?.let { nowMs <= it } == true
        val walletArmed = !platform.isWallet &&
            lastWalletPaymentActivityAtMs > 0L &&
            (nowMs - lastWalletPaymentActivityAtMs) in 0L..AutomationWindowPolicy.CHECKOUT_SESSION_TTL_MS
        return ownArmed || walletArmed
    }

    private fun clearPostPaymentSession(platform: AutomationPlatform) {
        capturedInCurrentSession.remove(platform)
        checkoutSessionArmedUntil.remove(platform)
        pendingCheckoutHints.remove(platform)
    }

    private fun snapshotSamePackageWindows(pkg: String): List<WindowSnapshotInfo> {
        val allWindows = runCatching { windows }.getOrDefault(emptyList())
        if (allWindows.isEmpty()) return emptyList()
        val result = ArrayList<WindowSnapshotInfo>(2)
        try {
            for (window in allWindows) {
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val root = runCatching { window.root }.getOrNull() ?: continue
                val samePkg = try {
                    root.packageName?.toString() == pkg
                } finally {
                    @Suppress("DEPRECATION")
                    runCatching { root.recycle() }
                }
                if (samePkg) {
                    result += WindowSnapshotInfo(
                        windowId = window.id,
                        isActive = window.isActive,
                        isFocused = window.isFocused,
                    )
                }
            }
        } finally {
            for (window in allWindows) {
                @Suppress("DEPRECATION")
                runCatching { window.recycle() }
            }
        }
        return result
    }

    private fun activeRootWindowIdForPackage(pkg: String): Int? {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        return try {
            if (root.packageName?.toString() == pkg) {
                root.windowId.takeIf { it >= 0 }
            } else {
                null
            }
        } finally {
            @Suppress("DEPRECATION")
            runCatching { root.recycle() }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        _serviceConnected.value = true
        AutomationDebugLog.serviceEvent(applicationContext, "已连接")
        val app = applicationContext as? LedgerApplication ?: return

        serviceScope.launch {
            combine(
                app.databaseGeneration,
                app.ledgerInstanceId,
                app.activeRepository,
            ) { gen, ledgerId, activeRepo ->
                Triple(gen, ledgerId, activeRepo)
            }.collectLatest { (_, _, activeRepo) ->
                debounceJob?.cancel()
                debounceJob = null
                debounceBurstStartedAtMs = 0L
                pendingCheckoutHints.clear()
                capturedInCurrentSession.clear()
                checkoutSessionArmedUntil.clear()
                recentLocationCheckoutAt.clear()
                lastDetailMerchantByActivity.clear()

                if (activeRepo == null) {
                    if (!app.isRestoreInProgress) {
                        withContext(Dispatchers.IO) {
                            app.openRepositoryResult()
                        }
                    }
                    return@collectLatest
                }
                val repository = activeRepo
                val initial = try {
                    repository.enabledAutomationPlatformsNow()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptySet()
                }
                enabledPlatforms.set(initial)
                updateServicePackageNames(initial)
                historyDetailEnabled = try {
                    repository.isWeChatHistoryDetailEnabled()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    true
                }
                coroutineScope {
                    launch {
                        repository.weChatHistoryDetailEnabled
                            .catch { /* Database switched or closed; collectLatest will rebind on activeRepository update */ }
                            .collect { historyDetailEnabled = it }
                    }
                    repository.enabledAutomationPlatforms
                        .catch { /* Database switched or closed; collectLatest will rebind on activeRepository update */ }
                        .collect { enabled ->
                            enabledPlatforms.set(enabled)
                            updateServicePackageNames(enabled)
                            val currentPlatform = currentPackageName?.let(AutomationPlatform::fromPackage)
                            if (enabled.isEmpty() || (currentPlatform != null && currentPlatform !in enabled)) {
                                debounceJob?.cancel()
                            }
                        }
                }
            }
        }
        serviceScope.launch(Dispatchers.IO) {
            for (payload in snapshotChannel) {
                if (!app.writeGate.tryEnterWrite()) {
                    continue
                }
                try {
                    val repository = app.openRepositoryResult().getOrNull() ?: continue
                    if (payload.dbGeneration != app.databaseGeneration.value ||
                        (payload.ledgerInstanceId != null && payload.ledgerInstanceId != app.currentLedgerInstanceId)
                    ) {
                        continue
                    }
                    val baseSnapshot = payload.snapshot
                    val platform = AutomationPlatform.fromPackage(baseSnapshot.packageName)
                    val activityKey = payload.baseActivityClass?.let { "${baseSnapshot.packageName}/$it" }
                    val checkoutHint = platform?.let { activeCheckoutHint(it, baseSnapshot.capturedAtEpochMs) }
                    val merchantHint = activityKey?.let { lastDetailMerchantByActivity[it] }
                    val resolved = baseSnapshot.copy(
                        checkoutAmountHintMinor = checkoutHint,
                        detailMerchantHint = merchantHint,
                        liveCheckoutAt = platform?.let { recentLocationCheckoutAt[it] },
                    )
                    val snapshot = if (payload.retryStamp == null || !historyDetailEnabled) resolved else resolved.copy(
                        meituanRetryObservedAt = payload.retryStamp.forIngestion(resolved),
                    )
                    runCatching {
                        val result = repository.recognition.ingestSnapshot(snapshot) { event ->
                            serviceScope.launch(Dispatchers.IO) {
                                fun currentLedger() = payload.dbGeneration == app.databaseGeneration.value &&
                                    (payload.ledgerInstanceId == null || payload.ledgerInstanceId == app.currentLedgerInstanceId)
                                fun canLocate() = applicationContext.hasForegroundLocation() &&
                                    applicationContext.hasLocationPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                                if (!currentLedger() || !canLocate() ||
                                    !isNearBillTime(System.currentTimeMillis(), event.occurredAt) ||
                                    !app.writeGate.tryEnterWrite()
                                ) return@launch
                                val claimed = try {
                                    currentLedger() && repository.recognition.claimPaymentLocation(event)
                                } finally {
                                    app.writeGate.exitWrite()
                                }
                                if (claimed && currentLedger() && !app.writeGate.isRestoreBlocking) {
                                    BillLocationSource(applicationContext).locate(event.occurredAt, background = true) { fix ->
                                        if (currentLedger() && canLocate() && app.writeGate.tryEnterWrite()) {
                                            try {
                                                if (currentLedger()) {
                                                    repository.recognition.storePaymentLocation(event, fix.place, fix.measuredAt)
                                                }
                                            } finally {
                                                app.writeGate.exitWrite()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (platform != null && result is IngestResult.Ignored) {
                            when (result.reason) {
                                "pending_or_checkout" -> {
                                    MultiPlatformPaymentParser.extractCheckoutAmountHintMinor(platform, snapshot.lines)?.let { minor ->
                                        pendingCheckoutHints[platform] = PendingCheckoutHint(
                                            amountMinor = minor,
                                            expiresAtMs = snapshot.capturedAtEpochMs + AutomationWindowPolicy.CHECKOUT_SESSION_TTL_MS,
                                        )
                                    }
                                }
                                "awaiting_order_total" -> {
                                    if (activityKey != null) {
                                        MultiPlatformPaymentParser.extractStoreNameFromOrderDetail(platform, snapshot.lines)?.let { store ->
                                            lastDetailMerchantByActivity[activityKey] = store
                                        }
                                    }
                                }
                            }
                        }
                        val backfillReason = (result as? IngestResult.CreatedDraft)?.backfillReason
                        if (AutomationDebugLog.isCaptureActive(applicationContext)) {
                            val summary = when (result) {
                                is IngestResult.CreatedDraft -> {
                                    val sign = if (
                                        result.transactionType == WeChatPaymentParser.TX_TYPE_INCOME ||
                                        result.transactionType == WeChatPaymentParser.TX_TYPE_REFUND
                                    ) "+" else "-"
                                    val amountPart = result.amountMinor?.let { "${sign}¥${Money.format(it)}" }
                                        ?: result.amountStatus.name
                                    val dupPart = if (result.isSuspectedDuplicate) " · 疑似重复" else ""
                                    val reasonPart = backfillReason?.let { " · ${it.summaryFor(platform)}" }.orEmpty()
                                    "已生成草稿 [${result.transactionType}/${result.sceneTag ?: result.pageType}] · ${result.merchant ?: "商户未知"} · $amountPart · 账户:${result.matchedAccountName ?: "待选"}$dupPart$reasonPart"
                                }
                                is IngestResult.MergedDuplicate -> when (result.existingState) {
                                    RecognitionRepository.STATE_SAVED -> "已跳过·该笔已入账 (task=${result.taskId.take(8)})"
                                    RecognitionRepository.STATE_DISMISSED -> "已跳过·草稿已忽略 (task=${result.taskId.take(8)})"
                                    else -> "已去重合并·待确认草稿 (task=${result.taskId.take(8)})"
                                }
                                is IngestResult.Ignored ->
                                    "已忽略: ${result.reason}"
                            }
                            AutomationDebugLog.record(
                                rootClassName = snapshot.rootClassName,
                                rawLines = snapshot.lines,
                                outcomeSummary = summary,
                                treeStats = payload.treeStats,
                                packageName = snapshot.packageName,
                            )
                        }
                        if (payload.dbGeneration != app.databaseGeneration.value ||
                            (payload.ledgerInstanceId != null && payload.ledgerInstanceId != app.currentLedgerInstanceId) ||
                            app.writeGate.isRestoreBlocking
                        ) {
                            return@runCatching
                        }
                        when (result) {
                            is IngestResult.CreatedDraft -> {
                                platform?.let { p ->
                                    if (result.pageType == WeChatPaymentParser.PAGE_PAYMENT_SUCCESS) {
                                        recentLocationCheckoutAt.remove(p)
                                        val nowMs = System.currentTimeMillis()
                                        if (result.amountMinor != null && result.amountStatus == AmountExtractionStatus.EXACT) {
                                            pendingCheckoutHints[p] = PendingCheckoutHint(
                                                amountMinor = result.amountMinor,
                                                expiresAtMs = nowMs + AutomationWindowPolicy.CHECKOUT_SESSION_TTL_MS,
                                                recordedAtMs = nowMs,
                                                fromPaymentSuccess = true,
                                            )
                                        }
                                        checkoutSessionArmedUntil[p] = nowMs + AutomationWindowPolicy.CHECKOUT_SESSION_TTL_MS
                                        capturedInCurrentSession[p] = true
                                    } else {
                                        pendingCheckoutHints.remove(p)
                                        checkoutSessionArmedUntil[p] = System.currentTimeMillis() +
                                            AutomationWindowPolicy.CHECKOUT_SESSION_TTL_MS
                                        capturedInCurrentSession.remove(p)
                                    }
                                }
                                AutomationAlertDispatcher.showOrUpdateDraft(
                                    context = applicationContext,
                                    repository = repository,
                                    alert = result.toAlert(),
                                    isUpdate = false,
                                    dbGeneration = payload.dbGeneration,
                                    ledgerInstanceId = payload.ledgerInstanceId,
                                )
                                app.ai.assist(repository, result.taskId, payload.dbGeneration, payload.ledgerInstanceId, result.transferEvidence)
                            }
                            is IngestResult.MergedDuplicate -> {
                                platform?.let { p ->
                                    val currentMs = System.currentTimeMillis()
                                    if (shouldCompletePostPaymentSessionOnMerge(
                                            platform = p,
                                            capturedInSession = capturedInCurrentSession[p] == true,
                                            hasPaymentSuccessHint = pendingCheckoutHints[p]?.fromPaymentSuccess == true,
                                            snapshot = payload.snapshot,
                                        )
                                    ) {
                                        clearPostPaymentSession(p)
                                    } else {
                                        if (isCheckoutArmed(p, currentMs)) {
                                            checkoutSessionArmedUntil[p] = currentMs +
                                                AutomationWindowPolicy.CHECKOUT_SESSION_TTL_MS
                                        }
                                    }
                                }
                                result.updatedAlert?.let { updated ->
                                    AutomationAlertDispatcher.showOrUpdateDraft(
                                        context = applicationContext,
                                        repository = repository,
                                        alert = updated,
                                        isUpdate = true,
                                        dbGeneration = payload.dbGeneration,
                                        ledgerInstanceId = payload.ledgerInstanceId,
                                    )
                                }
                                if (result.updatedAlert != null || result.transferEvidence != null) {
                                    app.ai.assist(repository, result.taskId, payload.dbGeneration, payload.ledgerInstanceId, result.transferEvidence)
                                }
                            }
                            is IngestResult.Ignored -> Unit
                        }
                    }.onFailure { err ->
                        if (AutomationDebugLog.isCaptureActive(applicationContext)) {
                            AutomationDebugLog.record(
                                rootClassName = snapshot.rootClassName,
                                rawLines = snapshot.lines,
                                outcomeSummary = "处理异常: ${err.message ?: err::class.java.simpleName}",
                                treeStats = payload.treeStats,
                                packageName = snapshot.packageName,
                            )
                        }
                    }
                } finally {
                    app.writeGate.exitWrite()
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val appAtEvent = applicationContext as? LedgerApplication
        if (appAtEvent?.isRestoreInProgress == true) return
        val pkg = event?.packageName?.toString() ?: return
        val platform = AutomationPlatform.fromPackage(pkg) ?: return
        if (platform !in enabledPlatforms.get()) return
        val eventDbGen = appAtEvent?.databaseGeneration?.value ?: 0L
        val eventLedgerId = appAtEvent?.ledgerInstanceId?.value?.takeIf { it.isNotEmpty() }

        val eventType = event.eventType
        val isAllowedEvent = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            (eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED &&
                AutomationWindowPolicy.allowsScrollTrigger(platform, lastActivityByPackage[pkg])) ||
            (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED &&
                AutomationWindowPolicy.evaluate(platform, lastActivityByPackage[pkg]) == ActivityAccessDecision.ALLOW_DIRECT)
        if (!isAllowedEvent) return

        val now = System.currentTimeMillis()
        val triggerWindowId = event.windowId
        if (pkg != currentPackageName || eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            triggerWindowId != lastAllowedWindowByPackage[pkg]?.windowId
        ) retrySession.incrementAndGet()
        if (pkg != currentPackageName) {
            currentPackageName = pkg
            debounceBurstStartedAtMs = 0L
            debounceJob?.cancel()
            synchronized(lastStateEventTexts) { lastStateEventTexts.clear() }
        }

        val eventClass = event.className?.toString()?.trim()?.ifEmpty { null }
        if (eventClass != null && eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastEventClassByPackage[pkg] = eventClass
            // Payment-result popups and dialogs also emit WINDOW_STATE_CHANGED with a non-Activity
            // class. Only real Activities may replace the tracked host page.
            if (isActivityTransition(pkg, eventClass)) {
                val incomingDecision = AutomationWindowPolicy.evaluate(platform, eventClass)
                val trackedAllowedWindow = lastAllowedWindowByPackage[pkg]?.let { record ->
                    if ((now - record.recordedAtMs) in 0L..ALLOWED_WINDOW_RECOVERY_TTL_MS) record
                    else {
                        lastAllowedWindowByPackage.remove(pkg, record)
                        null
                    }
                }
                if (incomingDecision != ActivityAccessDecision.ALLOW_DIRECT &&
                    trackedAllowedWindow != null &&
                    shouldIgnoreStaleWindowStateChange(
                        incomingDecision = incomingDecision,
                        eventWindowId = event.windowId,
                        samePackageWindows = snapshotSamePackageWindows(pkg),
                        activeRootWindowId = activeRootWindowIdForPackage(pkg),
                        lastAllowedWindow = trackedAllowedWindow,
                    )
                ) {
                    return
                }
                debounceBurstStartedAtMs = 0L
                val prevActivity = lastActivityByPackage.put(pkg, eventClass)
                if (prevActivity != null && prevActivity != eventClass) {
                    lastDetailMerchantByActivity.remove("$pkg/$prevActivity")
                }
                synchronized(lastStateEventTexts) { lastStateEventTexts.clear() }
                when (incomingDecision) {
                    ActivityAccessDecision.ALLOW_DIRECT -> {
                        lastSkippedWindowKey = null
                        val allowedWindowId = event.windowId.takeIf { it >= 0 } ?: activeRootWindowIdForPackage(pkg) ?: -1
                        if (allowedWindowId >= 0) {
                            lastAllowedWindowByPackage[pkg] = AllowedWindowRecord(
                                windowId = allowedWindowId,
                                activityClass = eventClass,
                                recordedAtMs = now,
                            )
                            lastBlockedWindowIdByPackage.remove(pkg, allowedWindowId)
                        }
                        if (AutomationWindowPolicy.isWalletPaymentActivity(platform, eventClass)) {
                            lastWalletPaymentActivityAtMs = now
                        }
                        checkoutSessionArmedUntil[platform] = now + AutomationWindowPolicy.CHECKOUT_SESSION_TTL_MS
                    }
                    ActivityAccessDecision.ARM_CHECKOUT_ONLY -> {
                        recentLocationCheckoutAt[platform] = now
                        debounceJob?.cancel()
                        checkoutSessionArmedUntil[platform] = now + AutomationWindowPolicy.CHECKOUT_SESSION_TTL_MS
                        val existingHint = pendingCheckoutHints[platform]
                        val isPostPaymentTransit = shouldPreservePaymentSessionOnArmedActivity(
                            platform = platform,
                            className = eventClass,
                            capturedInSession = capturedInCurrentSession[platform] == true,
                            hasPaymentSuccessHint = existingHint?.fromPaymentSuccess == true,
                            recordedAtMs = existingHint?.recordedAtMs ?: 0L,
                            expiresAtMs = existingHint?.expiresAtMs ?: 0L,
                            nowMs = now,
                        )
                        if (!isPostPaymentTransit) {
                            clearPostPaymentSession(platform)
                        }
                        recordSkippedWindowClass(pkg, eventClass, "已就绪·等待支付结果页")
                        return
                    }
                    ActivityAccessDecision.BLOCK -> {
                        debounceJob?.cancel()
                        val blockedWindowId = event.windowId
                        if (blockedWindowId >= 0) {
                            lastBlockedWindowIdByPackage[pkg] = blockedWindowId
                            if (lastAllowedWindowByPackage[pkg]?.windowId == blockedWindowId) {
                                lastAllowedWindowByPackage.remove(pkg)
                            }
                        }
                        val existingHint = pendingCheckoutHints[platform]
                        val keepPostPaymentSession = shouldPreservePostPaymentSessionOnBlock(
                            platform = platform,
                            className = eventClass,
                            capturedInSession = capturedInCurrentSession[platform] == true,
                            hasActivePaymentSuccessHint = existingHint != null &&
                                existingHint.fromPaymentSuccess &&
                                now <= existingHint.expiresAtMs,
                        )
                        if (!keepPostPaymentSession) {
                            clearPostPaymentSession(platform)
                        }
                        recordSkippedWindowClass(
                            pkg,
                            eventClass,
                            if (keepPostPaymentSession) "未采集·支付后中间页（保留会话）" else "未采集·非支付页面",
                        )
                        return
                    }
                    ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED -> {
                        if (isCheckoutArmed(platform, now)) {
                            lastSkippedWindowKey = null
                        }
                    }
                }
            }
            val trackedAfterState = lastActivityByPackage[pkg]
            val decisionAfterState = AutomationWindowPolicy.evaluate(platform, trackedAfterState)
            val canReadStateTexts = decisionAfterState == ActivityAccessDecision.ALLOW_DIRECT ||
                (decisionAfterState == ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED && isCheckoutArmed(platform, now))
            if (canReadStateTexts && !event.isPassword) {
                val texts = event.text.asSequence().mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                    .take(MAX_EVENT_TEXTS).toList()
                if (texts.isNotEmpty()) {
                    synchronized(lastStateEventTexts) {
                        lastStateEventTexts.clear()
                        lastStateEventTexts += texts
                    }
                }
            }
        }

        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val currentTracked = lastActivityByPackage[pkg]
            val currentDecision = AutomationWindowPolicy.evaluate(platform, currentTracked)
            val allowedRecord = lastAllowedWindowByPackage[pkg]
            if (currentDecision == ActivityAccessDecision.BLOCK &&
                allowedRecord != null &&
                event.windowId >= 0 &&
                event.windowId == allowedRecord.windowId &&
                (now - allowedRecord.recordedAtMs) in 0L..ALLOWED_WINDOW_RECOVERY_TTL_MS &&
                lastBlockedWindowIdByPackage[pkg] != allowedRecord.windowId
            ) {
                val recovered = shouldRecoverAllowedWindowActivity(
                    trackedDecision = currentDecision,
                    eventWindowId = event.windowId,
                    activeRootWindowId = activeRootWindowIdForPackage(pkg),
                    lastAllowedWindow = allowedRecord,
                    lastBlockedWindowId = lastBlockedWindowIdByPackage[pkg],
                    nowMs = now,
                )
                if (recovered != null) {
                    lastActivityByPackage[pkg] = recovered
                    lastSkippedWindowKey = null
                }
            }
        }

        val trackedActivity = lastActivityByPackage[pkg]
        when (AutomationWindowPolicy.evaluate(platform, trackedActivity)) {
            ActivityAccessDecision.ALLOW_DIRECT -> Unit
            ActivityAccessDecision.ARM_CHECKOUT_ONLY,
            ActivityAccessDecision.BLOCK,
            -> {
                debounceJob?.cancel()
                return
            }
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED -> {
                if (!isCheckoutArmed(platform, now)) {
                    debounceJob?.cancel()
                    recordSkippedWindowClass(pkg, trackedActivity ?: eventClass ?: "", "未采集·非支付流程容器页")
                    return
                }
            }
        }

        val isStateNav = eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val isNavTrigger = isStateNav || eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
        val initialDelayMs = if (isStateNav) NAV_FAST_PROBE_DELAY_MS else CONTENT_DEBOUNCE_MS
        val burstStart = debounceBurstStartedAtMs
        if (!isNavTrigger &&
            debounceJob?.isActive == true &&
            burstStart > 0L &&
            (now - burstStart) >= MAX_DEBOUNCE_WAIT_MS
        ) {
            pendingTrailingContentChange = true
            return
        }
        pendingTrailingContentChange = false
        if (burstStart == 0L || isNavTrigger) {
            debounceBurstStartedAtMs = now
        }
        if (isStateNav) {
            nresSettleStartedAtMs = 0L
        }

        val session = retrySession.incrementAndGet()
        val allowedWindow = lastAllowedWindowByPackage[pkg]
        debounceJob?.cancel()
        debounceJob = serviceScope.launch {
            val capturedDbGen = eventDbGen
            val capturedLedgerId = eventLedgerId?.takeIf { it.isNotBlank() }
            fun isStaleSession(app: LedgerApplication?): Boolean =
                app != null && (
                    app.databaseGeneration.value != capturedDbGen ||
                        app.isRestoreInProgress ||
                        (capturedLedgerId != null && app.currentLedgerInstanceId != capturedLedgerId)
                    )
            val appBeforeDelay = applicationContext as? LedgerApplication
            if (isStaleSession(appBeforeDelay)) {
                return@launch
            }
            delay(initialDelayMs)
            val appAfterDelay = applicationContext as? LedgerApplication
            if (isStaleSession(appAfterDelay)) {
                return@launch
            }

            var lastPassFingerprint: String? = null
            var dispatchedAny = false
            var lastSkipped: PassCaptureOutcome.Skipped? = null
            var lastEmptyStats: String? = null
            var lastPassDisplayClass: String? = null
            var deferredIncomplete: Triple<TreeCaptureResult, String?, String>? = null
            var lastIgnoredCapture: Triple<TreeCaptureResult, String?, String>? = null

            var passNumber = 0
            var firstObservation: MeituanRetryObservation? = null
            suspend fun runPass(canRetryFurther: Boolean, forceRetryOnListOrEmpty: Boolean): Boolean {
                passNumber++
                val app = applicationContext as? LedgerApplication
                if (isStaleSession(app)) {
                    return false
                }
                val clsBeforeCapture = currentDisplayClass(pkg) ?: lastActivityByPackage[pkg]
                return when (val outcome = capturePassIfAllowed(pkg, platform)) {
                    PassCaptureOutcome.NotAllowed -> false
                    is PassCaptureOutcome.Skipped -> {
                        lastPassDisplayClass = clsBeforeCapture
                        lastSkipped = outcome
                        canRetryFurther && forceRetryOnListOrEmpty
                    }
                    is PassCaptureOutcome.Ready -> {
                        val cap = outcome.capture
                        val cls = currentDisplayClass(pkg) ?: clsBeforeCapture
                        lastPassDisplayClass = cls
                        lastSkipped = null
                        if (cap.lines.isEmpty()) {
                            lastEmptyStats = cap.formatStats()
                            return canRetryFurther && (forceRetryOnListOrEmpty || shouldRetrySparseCapture(cap, cls))
                        }

                        val fp = cap.lines.joinToString("\n")
                        if (fp == lastPassFingerprint) {
                            return canRetryFurther && shouldRetrySparseCapture(cap, cls)
                        }

                        val baseActivity = lastActivityByPackage[pkg]
                        val nowMs = System.currentTimeMillis()
                        val previewSnap = WeChatCaptureSnapshot(
                            packageName = pkg,
                            capturedAtEpochMs = nowMs,
                            rootClassName = cls,
                            lines = cap.lines,
                            contentFingerprint = fp,
                            checkoutAmountHintMinor = activeCheckoutHint(platform, nowMs),
                            detailMerchantHint = baseActivity?.let { lastDetailMerchantByActivity["$pkg/$it"] },
                        )
                        when (val preview = MultiPlatformPaymentParser.parse(previewSnap, allowHistoryDetail = historyDetailEnabled)) {
                            is WeChatParseOutcome.Accepted -> {
                                val isNResPage = cls?.contains("NResPage", ignoreCase = true) == true
                                if (!isNResPage) {
                                    nresSettleStartedAtMs = 0L
                                } else if (nresSettleStartedAtMs == 0L || (nowMs - nresSettleStartedAtMs) > 5_000L) {
                                    nresSettleStartedAtMs = nowMs
                                }
                                val hasDiscountLoaded = preview.draft.discountMinor > 0L
                                val awaitingNResChannel = isNResPage &&
                                    preview.draft.paymentChannelHint.isNullOrBlank()
                                val awaitingNResDiscountSettle = isNResPage &&
                                    !hasDiscountLoaded &&
                                    nresSettleStartedAtMs > 0L &&
                                    (nowMs - nresSettleStartedAtMs) < NRES_SETTLE_WAIT_MS
                                val awaitingHistoryDetailTradeId =
                                    preview.draft.pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL &&
                                        preview.draft.tradeId.isNullOrBlank() &&
                                        (passNumber == 1 || cap.lines.any {
                                            it == "加载中" || it.equals("progressBar", ignoreCase = true)
                                        })
                                val isComplete = preview.draft.amountStatus == AmountExtractionStatus.EXACT &&
                                    !preview.draft.merchant.isNullOrBlank() &&
                                    !awaitingNResChannel &&
                                    !awaitingNResDiscountSettle &&
                                    !awaitingHistoryDetailTradeId
                                // Only the initial pass and its immediate, identical retry may cross a second.
                                val observation = if (platform == AutomationPlatform.MEITUAN && passNumber <= 2 &&
                                    !isNResPage && historyDetailEnabled && currentCoroutineContext().isActive &&
                                    session == retrySession.get() && currentPackageName == pkg && !isStaleSession(app) &&
                                    allowedWindow != null && allowedWindow === lastAllowedWindowByPackage[pkg] &&
                                    allowedWindow.windowId == triggerWindowId && allowedWindow.activityClass == baseActivity &&
                                    cls == clsBeforeCapture && cls == baseActivity && !cap.truncated
                                ) MeituanRetryObservation.from(
                                    previewSnap, preview.draft, cap.singleActiveWindowId, triggerWindowId,
                                    session, capturedDbGen, capturedLedgerId,
                                ) else null
                                if (isComplete || !canRetryFurther || (!awaitingNResDiscountSettle && deferredIncomplete?.third == fp)) {
                                    val retryStamp = firstObservation?.takeIf { first ->
                                        passNumber == 2 && observation?.confirms(
                                            first, deferredIncomplete?.third == fp && deferredIncomplete?.first?.lines == cap.lines,
                                        ) == true
                                    }?.let { MeituanRetryObservation.Stamp(it.observedAt) }
                                    lastPassFingerprint = fp
                                    dispatchedAny = true
                                    deferredIncomplete = null
                                    lastIgnoredCapture = null
                                    debounceBurstStartedAtMs = 0L
                                    nresSettleStartedAtMs = 0L
                                    dispatchCapture(pkg, cap, cls, fp, capturedDbGen, capturedLedgerId, retryStamp)
                                    false
                                } else {
                                    // Do not stage deferredIncomplete while waiting for NResPage discount settlement,
                                    // so a content-change cancellation won't prematurely flush the original-price frame.
                                    if (!awaitingNResDiscountSettle) {
                                        if (passNumber == 1) firstObservation = observation
                                        deferredIncomplete = Triple(cap, cls, fp)
                                    }
                                    true
                                }
                            }
                            is WeChatParseOutcome.Ignored -> {
                                when {
                                    preview.reason == "pending_or_checkout" -> {
                                        MultiPlatformPaymentParser.extractCheckoutAmountHintMinor(platform, cap.lines)?.let { minor ->
                                            pendingCheckoutHints[platform] = PendingCheckoutHint(
                                                amountMinor = minor,
                                                expiresAtMs = nowMs + AutomationWindowPolicy.CHECKOUT_SESSION_TTL_MS,
                                            )
                                        }
                                        lastPassFingerprint = fp
                                        dispatchedAny = true
                                        deferredIncomplete = null
                                        lastIgnoredCapture = null
                                        debounceBurstStartedAtMs = 0L
                                        dispatchCapture(pkg, cap, cls, fp, capturedDbGen, capturedLedgerId)
                                        false
                                    }
                                    preview.reason == "awaiting_bill_amount" ||
                                        preview.reason == "awaiting_order_detail" ||
                                        preview.reason == "missing_completion_anchor" ||
                                        (forceRetryOnListOrEmpty && preview.reason == "non_payment_or_list") -> {
                                        lastIgnoredCapture = Triple(cap, cls, fp)
                                        if (canRetryFurther) {
                                            true
                                        } else {
                                            lastPassFingerprint = fp
                                            dispatchedAny = true
                                            deferredIncomplete = null
                                            lastIgnoredCapture = null
                                            debounceBurstStartedAtMs = 0L
                                            dispatchCapture(pkg, cap, cls, fp, capturedDbGen, capturedLedgerId)
                                            false
                                        }
                                    }
                                    else -> {
                                        if (preview.reason == "awaiting_order_total" && baseActivity != null) {
                                            MultiPlatformPaymentParser.extractStoreNameFromOrderDetail(platform, cap.lines)?.let { store ->
                                                lastDetailMerchantByActivity["$pkg/$baseActivity"] = store
                                            }
                                        }
                                        lastPassFingerprint = fp
                                        dispatchedAny = true
                                        deferredIncomplete = null
                                        lastIgnoredCapture = null
                                        debounceBurstStartedAtMs = 0L
                                        dispatchCapture(pkg, cap, cls, fp, capturedDbGen, capturedLedgerId)
                                        false
                                    }
                                }
                            }
                        }
                    }
                }
            }

            var completedNormally = false
            try {
                val trackedForRetry = lastActivityByPackage[pkg].orEmpty()
                val allowExtraWebPass = trackedForRetry.contains("AppBrandPlugin", ignoreCase = true) ||
                    trackedForRetry.contains("WebView", ignoreCase = true) ||
                    trackedForRetry.contains("WebActivity", ignoreCase = true) ||
                    trackedForRetry.contains("EHContainer", ignoreCase = true) ||
                    trackedForRetry.contains("BulletContainer", ignoreCase = true) ||
                    trackedForRetry.contains("NewPageActivity", ignoreCase = true) ||
                    trackedForRetry.contains("NResPage", ignoreCase = true) ||
                    trackedForRetry.contains("XRiver", ignoreCase = true)
                if (runPass(canRetryFurther = true, forceRetryOnListOrEmpty = isNavTrigger)) {
                    delay(RETRY_DELAY_1_MS)
                    if (runPass(canRetryFurther = true, forceRetryOnListOrEmpty = false)) {
                        delay(RETRY_DELAY_2_MS)
                        if (runPass(canRetryFurther = true, forceRetryOnListOrEmpty = false)) {
                            delay(RETRY_DELAY_3_MS)
                            if (runPass(canRetryFurther = allowExtraWebPass, forceRetryOnListOrEmpty = false) && allowExtraWebPass) {
                                delay(RETRY_DELAY_4_MS)
                                runPass(canRetryFurther = false, forceRetryOnListOrEmpty = false)
                            }
                        }
                    }
                }
                if (pendingTrailingContentChange && currentPackageName == pkg) {
                    pendingTrailingContentChange = false
                    delay(NAV_FAST_PROBE_DELAY_MS)
                    runPass(canRetryFurther = false, forceRetryOnListOrEmpty = false)
                }
                completedNormally = true
                debounceBurstStartedAtMs = 0L
            } finally {
                val app = applicationContext as? LedgerApplication
                val sameGen = !isStaleSession(app)
                if (!dispatchedAny && sameGen) {
                    val incomplete = deferredIncomplete
                    val ignored = lastIgnoredCapture
                    val displayClass = lastPassDisplayClass ?: ""
                    val skipped = lastSkipped
                    val emptyStats = lastEmptyStats
                    when {
                        incomplete != null && skipped == null ->
                            dispatchCapture(pkg, incomplete.first, incomplete.second, incomplete.third, capturedDbGen, capturedLedgerId)
                        completedNormally && ignored != null && skipped == null ->
                            dispatchCapture(pkg, ignored.first, ignored.second, ignored.third, capturedDbGen, capturedLedgerId)
                        completedNormally && displayClass.isNotEmpty() && skipped != null -> recordSkippedWindowClass(
                            packageName = pkg,
                            className = displayClass,
                            outcomeSummary = skipped.reason,
                            treeStats = skipped.treeStats,
                        )
                        completedNormally && displayClass.isNotEmpty() && emptyStats != null -> recordSkippedWindowClass(
                            packageName = pkg,
                            className = displayClass,
                            outcomeSummary = "未采集·页面无可读节点",
                            treeStats = emptyStats,
                        )
                    }
                }
            }
        }
    }

    private fun isTrackedPageAllowedNow(pkg: String, platform: AutomationPlatform): Boolean {
        if (platform !in enabledPlatforms.get()) return false
        val tracked = lastActivityByPackage[pkg]
        return when (AutomationWindowPolicy.evaluate(platform, tracked)) {
            ActivityAccessDecision.ALLOW_DIRECT -> true
            ActivityAccessDecision.ALLOW_IF_CHECKOUT_ARMED -> isCheckoutArmed(platform, System.currentTimeMillis())
            ActivityAccessDecision.ARM_CHECKOUT_ONLY,
            ActivityAccessDecision.BLOCK,
            -> false
        }
    }

    private fun capturePassIfAllowed(pkg: String, platform: AutomationPlatform): PassCaptureOutcome {
        if (!isTrackedPageAllowedNow(pkg, platform)) return PassCaptureOutcome.NotAllowed
        val earlyAbortMarkers = AutomationWindowPolicy.earlyAbortMarkersFor(platform)
        val raw = captureFreshAppTree(pkg, earlyAbortMarkers)
        if (!isTrackedPageAllowedNow(pkg, platform)) return PassCaptureOutcome.NotAllowed
        if (raw.abortedAsExcluded) {
            return PassCaptureOutcome.Skipped(
                reason = "未采集·早停(${raw.abortedMarker ?: "排除页"})",
                treeStats = raw.formatStats(),
            )
        }
        val eventTexts = synchronized(lastStateEventTexts) { lastStateEventTexts.toList() }
        val selected = selectPaymentResultLines(raw.segments, eventTexts)
        val capture = raw.copy(
            lines = selected,
            singleActiveWindowId = raw.singleActiveWindowId?.takeIf { raw.segments.singleOrNull() == selected },
        )
        if (AutomationWindowPolicy.looksLikeNonPaymentScreen(platform, capture.lines)) {
            return PassCaptureOutcome.Skipped(
                reason = "未采集·非支付页过滤",
                treeStats = capture.formatStats(),
            )
        }
        return PassCaptureOutcome.Ready(capture)
    }

    private fun currentDisplayClass(pkg: String): String? {
        val activity = lastActivityByPackage[pkg]
        val event = lastEventClassByPackage[pkg]
        return if (activity != null && event != null && activity != event) {
            "$activity [$event]"
        } else {
            activity ?: event
        }
    }

    private fun dispatchCapture(
        packageName: String,
        capture: TreeCaptureResult,
        displayClass: String?,
        fingerprint: String,
        capturedDbGen: Long,
        capturedLedgerId: String?,
        retryStamp: MeituanRetryObservation.Stamp? = null,
    ) {
        val app = applicationContext as? LedgerApplication
        if (app != null && (app.databaseGeneration.value != capturedDbGen || app.isRestoreInProgress)) {
            return
        }
        val now = System.currentTimeMillis()
        val dedupKey = "${dispatchGeneration.get()}|$packageName|${displayClass ?: ""}\n$fingerprint"
        synchronized(this) {
            if (dedupKey == lastDispatchedFingerprint && (now - lastDispatchedAtMs) < DEDUP_LOG_WINDOW_MS) {
                return
            }
            lastDispatchedFingerprint = dedupKey
            lastDispatchedAtMs = now
        }
        lastSkippedWindowKey = null
        val snapshot = WeChatCaptureSnapshot(
            packageName = packageName,
            capturedAtEpochMs = now,
            rootClassName = displayClass,
            lines = capture.lines,
            contentFingerprint = fingerprint,
        )
        snapshotChannel.trySend(
            CapturedPayload(
                snapshot = snapshot,
                treeStats = capture.formatStats(),
                baseActivityClass = lastActivityByPackage[packageName],
                dbGeneration = capturedDbGen,
                ledgerInstanceId = capturedLedgerId,
                retryStamp = retryStamp,
            ),
        )
    }

    private fun shouldRetrySparseCapture(
        capture: TreeCaptureResult,
        displayClass: String?,
    ): Boolean {
        val lines = capture.lines
        if (lines.size <= 4) return true
        if (lines.any { it.equals("progressBar", ignoreCase = true) }) return true
        if (capture.webViewCount > 0 && capture.maxWebViewChildren == 0) return true
        if ((displayClass?.contains("WebView", ignoreCase = true) == true ||
                displayClass?.contains("WebActivity", ignoreCase = true) == true ||
                displayClass?.contains("EHContainer", ignoreCase = true) == true ||
                displayClass?.contains("BulletContainer", ignoreCase = true) == true ||
                displayClass?.contains("NewPageActivity", ignoreCase = true) == true ||
                displayClass?.contains("AppBrandPlugin", ignoreCase = true) == true) &&
            lines.size < 8
        ) {
            return true
        }
        return false
    }

    private fun captureFreshAppTree(
        targetPackage: String,
        earlyAbortMarkers: Set<String>,
    ): TreeCaptureResult {
        val state = TreeWalkState()
        val seenWindowIds = HashSet<Int>(4)
        var windowCount = 0
        var activeWindowId: Int? = null

        val allWindows = runCatching { windows }.getOrDefault(emptyList())
        val appWindows = allWindows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { (if (it.isActive) 2 else 0) + (if (it.isFocused) 1 else 0) }
        try {
            for (window in appWindows) {
                if (state.abortedAsExcluded || state.visitedNodes >= MAX_NODES || state.collectedChars >= MAX_TOTAL_CHARS) break
                val root = runCatching { window.root }.getOrNull() ?: continue
                try {
                    if (root.packageName?.toString() == targetPackage) {
                        val refreshed = runCatching { root.refresh() }.getOrDefault(false)
                        if (root.packageName?.toString() != targetPackage) continue
                        seenWindowIds += window.id
                        windowCount++
                        state.segmentStarts += state.lines.size
                        if (targetPackage in AutomationPlatform.MEITUAN.packages && refreshed && window.isActive &&
                            root.windowId == window.id
                        ) activeWindowId = window.id
                        traverseNode(root, 0, state, earlyAbortMarkers)
                    }
                } finally {
                    @Suppress("DEPRECATION")
                    runCatching { root.recycle() }
                }
            }
        } finally {
            for (window in allWindows) {
                @Suppress("DEPRECATION")
                runCatching { window.recycle() }
            }
        }

        val activeRoot = if (state.abortedAsExcluded) null else runCatching { rootInActiveWindow }.getOrNull()
        if (activeRoot != null) {
            try {
                if (activeRoot.packageName?.toString() == targetPackage &&
                    activeRoot.windowId !in seenWindowIds &&
                    !state.abortedAsExcluded &&
                    state.visitedNodes < MAX_NODES &&
                    state.collectedChars < MAX_TOTAL_CHARS
                ) {
                    runCatching { activeRoot.refresh() }
                    if (activeRoot.packageName?.toString() == targetPackage) {
                        windowCount++
                        state.segmentStarts += state.lines.size
                        traverseNode(activeRoot, 0, state, earlyAbortMarkers)
                    }
                }
            } finally {
                @Suppress("DEPRECATION")
                runCatching { activeRoot.recycle() }
            }
        }

        if (state.visibleWebViewCount == 0 && state.lines.isEmpty() && !state.abortedAsExcluded) {
            if (state.hiddenWebViewAbortedMarker != null) {
                state.abortedAsExcluded = true
                state.abortedMarker = state.hiddenWebViewAbortedMarker
            } else if (state.hiddenWebViewLines.isNotEmpty()) {
                if (state.segmentStarts.lastOrNull() != state.lines.size) {
                    state.segmentStarts += state.lines.size
                }
                state.lines.addAll(state.hiddenWebViewLines)
            }
        }

        val segments = state.segmentStarts.mapIndexed { index, start ->
            val end = state.segmentStarts.getOrNull(index + 1) ?: state.lines.size
            state.lines.subList(start, end).toList()
        }.filter { it.isNotEmpty() }

        return TreeCaptureResult(
            lines = state.lines,
            windowCount = windowCount,
            visitedNodes = state.visitedNodes,
            maxDepth = state.maxDepth,
            truncated = state.truncated,
            webViewCount = state.webViewCount,
            maxWebViewChildren = state.maxWebViewChildren,
            visibleWebViewCount = state.visibleWebViewCount,
            abortedAsExcluded = state.abortedAsExcluded,
            abortedMarker = state.abortedMarker,
            segments = segments,
            singleActiveWindowId = activeWindowId?.takeIf {
                windowCount == 1 && (state.visibleWebViewCount > 0 || state.hiddenWebViewLines.isEmpty())
            },
        )
    }

    override fun onInterrupt() {
        AutomationDebugLog.serviceEvent(applicationContext, "收到中断请求")
        debounceBurstStartedAtMs = 0L
        debounceJob?.cancel()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        AutomationDebugLog.serviceEvent(applicationContext, "已解绑")
        _serviceConnected.value = false
        debounceBurstStartedAtMs = 0L
        debounceJob?.cancel()
        AutomationOverlayController.shared(applicationContext).dismiss()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AutomationDebugLog.serviceEvent(applicationContext, "已销毁")
        _serviceConnected.value = false
        debounceBurstStartedAtMs = 0L
        debounceJob?.cancel()
        AutomationOverlayController.shared(applicationContext).dismiss()
        snapshotChannel.close()
        serviceScope.cancel()
        super.onDestroy()
    }

    internal data class WindowSnapshotInfo(
        val windowId: Int,
        val isActive: Boolean,
        val isFocused: Boolean,
    )

    internal data class AllowedWindowRecord(
        val windowId: Int,
        val activityClass: String,
        val recordedAtMs: Long,
    )

    companion object {
        private const val NOOP_PACKAGE = "dev.count.ledger.noop"
        private const val NAV_FAST_PROBE_DELAY_MS = 120L
        private const val CONTENT_DEBOUNCE_MS = 180L
        private const val MAX_DEBOUNCE_WAIT_MS = 450L
        private const val RETRY_DELAY_1_MS = MeituanRetryObservation.FIRST_RETRY_MS
        private const val RETRY_DELAY_2_MS = 700L
        private const val RETRY_DELAY_3_MS = 1000L
        private const val RETRY_DELAY_4_MS = 1200L
        private const val NRES_SETTLE_WAIT_MS = 1000L
        private const val ALLOWED_WINDOW_RECOVERY_TTL_MS = 15_000L
        private const val DEDUP_LOG_WINDOW_MS = 2500L
        private const val MAX_NODES = 1200
        private const val MAX_HIDDEN_WEBVIEW_NODES = 250
        private const val MAX_DEPTH = 48
        private const val MAX_TOTAL_CHARS = 8192
        private const val MAX_EVENT_TEXTS = 24
        private val dispatchGeneration = AtomicLong(0L)

        fun notifyDraftDismissed() {
            dispatchGeneration.incrementAndGet()
        }

        private val IMMEDIATE_RESULT_ANCHORS = setOf(
            "支付成功",
            "付款成功",
            "交易成功",
            "拼单成功",
            "下单成功",
            "买单成功",
            "买家已付款",
            "宝贝已付款",
            "购买成功",
        )
        private val SETTLED_DETAIL_WINDOW_ANCHORS = setOf(
            "你已收款",
            "你已收钱",
            "对方已收款",
            "对方已收钱",
            "已存入零钱",
            "已存入你的零钱",
            "发起的群收款",
            "账单详情",
            "交易详情",
            "支付宝交易号",
            "交易单号",
            "付款单号",
            "转账单号",
            "收款单号",
            "退款成功",
            "已全额退款",
            "已部分退款",
        )
        private val BILL_LIST_EXACT_MARKERS = setOf(
            "零钱明细",
            "筛选交易",
            "查找交易",
            "收支统计",
            "收支明细",
            "账单统计",
        )

        private val _serviceConnected = MutableStateFlow(false)
        val serviceConnected = _serviceConnected.asStateFlow()

        internal fun isWhitelistedWeChatActivity(className: String?): Boolean =
            AutomationWindowPolicy.evaluate(AutomationPlatform.WECHAT, className) == ActivityAccessDecision.ALLOW_DIRECT

        internal fun shouldPreservePostPaymentSessionOnBlock(
            platform: AutomationPlatform,
            className: String?,
            capturedInSession: Boolean,
            hasActivePaymentSuccessHint: Boolean,
        ): Boolean =
            !AutomationWindowPolicy.shouldResetPostPaymentSessionOnBlock(platform, className) &&
                capturedInSession &&
                hasActivePaymentSuccessHint

        internal fun shouldPreservePaymentSessionOnArmedActivity(
            platform: AutomationPlatform,
            className: String?,
            capturedInSession: Boolean,
            hasPaymentSuccessHint: Boolean,
            recordedAtMs: Long,
            expiresAtMs: Long,
            nowMs: Long,
        ): Boolean {
            if (!capturedInSession || !hasPaymentSuccessHint) return false
            return if (platform == AutomationPlatform.MEITUAN &&
                !AutomationWindowPolicy.isCheckoutEntryActivity(platform, className)
            ) {
                nowMs in recordedAtMs..expiresAtMs
            } else {
                nowMs - recordedAtMs in 0L..15_000L
            }
        }

        internal fun isLiveOrderDetailSnapshot(snapshot: WeChatCaptureSnapshot): Boolean =
            snapshot.rootClassName?.contains("OrderDetail", ignoreCase = true) == true ||
                ("订单信息" in snapshot.lines && "商品费用" in snapshot.lines)

        internal fun shouldCompletePostPaymentSessionOnMerge(
            platform: AutomationPlatform,
            capturedInSession: Boolean,
            hasPaymentSuccessHint: Boolean,
            snapshot: WeChatCaptureSnapshot,
        ): Boolean =
            platform == AutomationPlatform.MEITUAN &&
                capturedInSession &&
                hasPaymentSuccessHint &&
                isLiveOrderDetailSnapshot(snapshot)

        internal fun looksLikeActivityClassName(className: String): Boolean =
            AutomationWindowPolicy.looksLikeActivityClassName(className)

        internal fun shouldIgnoreStaleWindowStateChange(
            incomingDecision: ActivityAccessDecision,
            eventWindowId: Int,
            samePackageWindows: List<WindowSnapshotInfo>,
            activeRootWindowId: Int?,
            lastAllowedWindow: AllowedWindowRecord?,
        ): Boolean {
            if (incomingDecision == ActivityAccessDecision.ALLOW_DIRECT) return false
            val activeSamePkg = samePackageWindows.filter { it.isActive || it.isFocused }
            if (eventWindowId >= 0) {
                val eventWin = samePackageWindows.firstOrNull { it.windowId == eventWindowId }
                if (eventWin != null && !eventWin.isActive && !eventWin.isFocused && activeSamePkg.isNotEmpty()) {
                    return true
                }
                if (eventWin == null &&
                    lastAllowedWindow != null &&
                    activeSamePkg.any { it.windowId == lastAllowedWindow.windowId }
                ) {
                    return true
                }
                if (activeRootWindowId != null &&
                    activeRootWindowId != eventWindowId &&
                    lastAllowedWindow != null &&
                    activeRootWindowId == lastAllowedWindow.windowId
                ) {
                    return true
                }
                return false
            }
            return lastAllowedWindow != null &&
                (activeRootWindowId == lastAllowedWindow.windowId ||
                    activeSamePkg.any { it.windowId == lastAllowedWindow.windowId })
        }

        internal fun shouldRecoverAllowedWindowActivity(
            trackedDecision: ActivityAccessDecision,
            eventWindowId: Int,
            activeRootWindowId: Int?,
            lastAllowedWindow: AllowedWindowRecord?,
            lastBlockedWindowId: Int?,
            nowMs: Long,
        ): String? {
            if (trackedDecision != ActivityAccessDecision.BLOCK) return null
            if (lastAllowedWindow == null || eventWindowId < 0) return null
            if (eventWindowId != lastAllowedWindow.windowId) return null
            if ((nowMs - lastAllowedWindow.recordedAtMs) !in 0L..ALLOWED_WINDOW_RECOVERY_TTL_MS) return null
            if (lastBlockedWindowId == lastAllowedWindow.windowId) return null
            if (activeRootWindowId != null && activeRootWindowId != lastAllowedWindow.windowId) return null
            return lastAllowedWindow.activityClass
        }

        /**
         * Picks the lines to parse from a multi-window capture. When one window carries an
         * immediate payment-result anchor (e.g. a Kinda result sheet above the checkout or
         * merchant page), only that window is parsed, so leftover checkout text in the window
         * below cannot veto the result. State-change event texts are merged in front when the
         * tree is still too sparse to contain the anchor.
         */
        internal fun selectPaymentResultLines(
            segments: List<List<String>>,
            eventTexts: List<String> = emptyList(),
        ): List<String> {
            fun hasAnchor(lines: List<String>) = lines.any { line ->
                IMMEDIATE_RESULT_ANCHORS.any { anchor -> line.contains(anchor) }
            }
            fun hasSettledDetailAnchor(lines: List<String>) = lines.any { line ->
                SETTLED_DETAIL_WINDOW_ANCHORS.any { anchor -> line.contains(anchor) }
            }
            val all = segments.flatten()
            val anchored = segments.filter(::hasAnchor)
            val base = when {
                anchored.isNotEmpty() && anchored.size < segments.size -> anchored.flatten()
                anchored.isEmpty() && segments.size > 1 -> {
                    val detailAnchored = segments.filter(::hasSettledDetailAnchor)
                    if (detailAnchored.isNotEmpty() && detailAnchored.size < segments.size) {
                        detailAnchored.flatten()
                    } else {
                        all
                    }
                }
                else -> all
            }
            if (eventTexts.isEmpty() || !hasAnchor(eventTexts) || hasAnchor(base)) return base
            val seen = base.toHashSet()
            return eventTexts.filter { seen.add(it) } + base
        }

        internal fun looksLikeWeChatChatOrHomeScreen(lines: List<String>): Boolean {
            if (lines.isEmpty()) return false
            val hasChatInput = lines.any {
                it == "切换到按住说话" || it == "切换到键盘" || it == "表情" || it == "听写"
            }
            if ("聊天信息" in lines && hasChatInput) return true
            if ("微信" in lines && "通讯录" in lines && "发现" in lines && "我" in lines) return true
            if ("文件传输助手" in lines && "浮窗" in lines) return true
            return false
        }

        internal fun looksLikeWeChatBillListScreen(lines: List<String>): Boolean {
            if (lines.isEmpty()) return false
            if (lines.any { it in BILL_LIST_EXACT_MARKERS }) return true
            if (lines.count { it.contains("点按两次并按住可长按") } >= 2) return true
            if ("全部账单" in lines && !WeChatPaymentParser.hasSingleDetailAnchor(lines)) return true
            return false
        }

        internal fun extractVisibleLines(root: AccessibilityNodeInfo): List<String> {
            val state = TreeWalkState()
            traverseNode(root, 0, state, BILL_LIST_EXACT_MARKERS)
            return state.lines
        }

        private fun isWebViewClassName(cls: String): Boolean =
            cls.contains("WebView", ignoreCase = true) || cls.contains("XWeb", ignoreCase = true)

        private inline fun collectNodeLines(
            node: AccessibilityNodeInfo,
            lines: MutableList<String>,
            markers: Set<String>,
            onAdded: (Int) -> Unit,
        ): String? {
            val text = node.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) {
                if (text in markers) return text
                lines += text
                onAdded(text.length)
            }
            val desc = node.contentDescription?.toString()?.trim()
            if (!desc.isNullOrEmpty() && desc != text && desc != lines.lastOrNull()) {
                if (desc in markers) return desc
                lines += desc
                onAdded(desc.length)
            }
            val title = node.paneTitle?.toString()?.trim()
            if (!title.isNullOrEmpty() && title != text && title != desc && title != lines.lastOrNull()) {
                if (title in markers) return title
                lines += title
                onAdded(title.length)
            }
            return null
        }

        private fun traverseNode(
            node: AccessibilityNodeInfo,
            depth: Int,
            state: TreeWalkState,
            earlyAbortMarkers: Set<String> = BILL_LIST_EXACT_MARKERS,
        ) {
            if (state.abortedAsExcluded) return
            if (depth > MAX_DEPTH || state.visitedNodes >= MAX_NODES || state.collectedChars >= MAX_TOTAL_CHARS) {
                state.truncated = true
                return
            }
            if (depth > state.maxDepth) {
                state.maxDepth = depth
            }
            state.visitedNodes++
            if (node.isPassword) return

            val cls = node.className?.toString() ?: ""
            if (isWebViewClassName(cls)) {
                state.webViewCount++
                val children = node.childCount
                if (children > state.maxWebViewChildren) {
                    state.maxWebViewChildren = children
                }
                val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
                if (!visible) {
                    traverseHiddenWebViewNode(node, depth, state, earlyAbortMarkers)
                    return
                }
                state.visibleWebViewCount++
            }

            collectNodeLines(node, state.lines, earlyAbortMarkers) { state.collectedChars += it }?.let {
                state.abortedAsExcluded = true
                state.abortedMarker = it
                return
            }

            val childCount = node.childCount
            for (i in 0 until childCount) {
                if (state.abortedAsExcluded) break
                if (state.visitedNodes >= MAX_NODES || state.collectedChars >= MAX_TOTAL_CHARS) {
                    state.truncated = true
                    break
                }
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                try {
                    traverseNode(child, depth + 1, state, earlyAbortMarkers)
                } finally {
                    @Suppress("DEPRECATION")
                    runCatching { child.recycle() }
                }
            }
        }

        private fun traverseHiddenWebViewNode(
            node: AccessibilityNodeInfo,
            depth: Int,
            state: TreeWalkState,
            earlyAbortMarkers: Set<String>,
        ) {
            if (state.hiddenWebViewAbortedMarker != null ||
                depth > MAX_DEPTH ||
                state.hiddenWebViewNodes >= MAX_HIDDEN_WEBVIEW_NODES
            ) {
                return
            }
            state.hiddenWebViewNodes++
            if (node.isPassword) return
            collectNodeLines(node, state.hiddenWebViewLines, earlyAbortMarkers) {}?.let {
                state.hiddenWebViewAbortedMarker = it
                return
            }

            val childCount = node.childCount
            for (i in 0 until childCount) {
                if (state.hiddenWebViewAbortedMarker != null ||
                    state.hiddenWebViewNodes >= MAX_HIDDEN_WEBVIEW_NODES
                ) {
                    break
                }
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                try {
                    traverseHiddenWebViewNode(child, depth + 1, state, earlyAbortMarkers)
                } finally {
                    @Suppress("DEPRECATION")
                    runCatching { child.recycle() }
                }
            }
        }
    }
}
