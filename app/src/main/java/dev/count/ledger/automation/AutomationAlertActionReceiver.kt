package dev.count.ledger.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import dev.count.ledger.LedgerApplication
import dev.count.ledger.MainActivity
import dev.count.ledger.backup.LedgerWriteGate
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.QuickConfirmResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AutomationAlertActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val appContext = context.applicationContext ?: context
        val taskId = intent?.getStringExtra(EXTRA_TASK_ID)?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val expectedLedgerId = intent.getStringExtra(EXTRA_LEDGER_INSTANCE_ID)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return
        when (intent.action) {
            ACTION_LATER -> handleIgnoreDraft(appContext, taskId, expectedLedgerId)
            ACTION_RESOLVE_SAME -> handleResolveSameDraft(appContext, taskId, expectedLedgerId)
            ACTION_QUICK_CONFIRM -> handleQuickConfirm(
                appContext, taskId, expectedLedgerId, intent.getStringExtra(EXTRA_CONFIRMATION).orEmpty(),
            )
        }
    }

    private fun handleResolveSameDraft(appContext: Context, taskId: String, expectedLedgerId: String) {
        val app = appContext as? LedgerApplication
        if (app == null || app.isRestoreInProgress) {
            AutomationIslandNotifier.cancelForTask(appContext, taskId, expectedLedgerId)
            return
        }
        val pendingResult: PendingResult? = goAsync()
        receiverScope.launch {
            try {
                executeResolveSameDraft(app, taskId, expectedLedgerId)
            } finally {
                pendingResult?.finish()
            }
        }
    }

    internal suspend fun executeResolveSameDraft(
        app: LedgerApplication,
        taskId: String,
        expectedLedgerId: String,
    ) {
        if (!app.writeGate.tryEnterWrite()) {
            AutomationIslandNotifier.cancelForTask(app, taskId, expectedLedgerId)
            return
        }
        try {
            val repoResult = app.openRepositoryResult()
            if (app.currentLedgerInstanceId != expectedLedgerId) {
                AutomationIslandNotifier.cancelForTask(app, taskId, expectedLedgerId)
                return
            }
            repoResult.getOrNull()?.recognition?.resolveSuspectedDuplicateAsSame(taskId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Still cancel the island notification if lookup fails.
        } finally {
            AutomationIslandNotifier.cancelForTask(app, taskId, expectedLedgerId)
            app.writeGate.exitWrite()
        }
    }

    private fun handleIgnoreDraft(appContext: Context, taskId: String, expectedLedgerId: String) {
        val app = appContext as? LedgerApplication
        if (app == null || app.isRestoreInProgress) {
            AutomationIslandNotifier.cancelForTask(appContext, taskId, expectedLedgerId)
            return
        }
        val pendingResult: PendingResult? = goAsync()
        receiverScope.launch {
            try {
                executeIgnoreDraft(app, taskId, expectedLedgerId)
            } finally {
                pendingResult?.finish()
            }
        }
    }

    internal suspend fun executeIgnoreDraft(
        app: LedgerApplication,
        taskId: String,
        expectedLedgerId: String,
    ) {
        executeIgnoreDraft(
            appContext = app.applicationContext ?: app,
            writeGate = app.writeGate,
            openRepositoryResult = { app.openRepositoryResult() },
            currentLedgerInstanceId = { app.currentLedgerInstanceId },
            taskId = taskId,
            expectedLedgerId = expectedLedgerId,
        )
    }

    internal suspend fun executeIgnoreDraft(
        appContext: Context,
        writeGate: LedgerWriteGate,
        openRepositoryResult: () -> Result<FoundationRepository>,
        currentLedgerInstanceId: () -> String,
        taskId: String,
        expectedLedgerId: String,
    ) {
        if (!writeGate.tryEnterWrite()) {
            AutomationIslandNotifier.cancelForTask(appContext, taskId, expectedLedgerId)
            return
        }
        try {
            val repoResult = openRepositoryResult()
            if (currentLedgerInstanceId() != expectedLedgerId) {
                AutomationIslandNotifier.cancelForTask(appContext, taskId, expectedLedgerId)
                return
            }
            repoResult.getOrNull()?.recognition?.dismissDraftIfPending(taskId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Still cancel the island notification even if draft lookup/dismissal fails.
        } finally {
            AutomationIslandNotifier.cancelForTask(appContext, taskId, expectedLedgerId)
            writeGate.exitWrite()
        }
    }

    private fun handleQuickConfirm(appContext: Context, taskId: String, expectedLedgerId: String, expectedFields: String) {
        val app = appContext as? LedgerApplication
        if (app == null) {
            AutomationIslandNotifier.showNeedsReview(
                appContext,
                taskId,
                "无法读取账本，请点击核对入账",
                ledgerInstanceId = expectedLedgerId,
            )
            if (Settings.canDrawOverlays(appContext)) {
                openDraftReview(appContext, taskId, expectedLedgerId)
            }
            return
        }
        if (app.isRestoreInProgress) {
            AutomationIslandNotifier.cancelForTask(appContext, taskId, expectedLedgerId)
            return
        }
        val pendingResult: PendingResult? = goAsync()
        receiverScope.launch {
            try {
                executeQuickConfirm(app, taskId, expectedLedgerId, expectedFields)
            } finally {
                pendingResult?.finish()
            }
        }
    }

    internal suspend fun executeQuickConfirm(
        app: LedgerApplication,
        taskId: String,
        expectedLedgerId: String,
        expectedFields: String? = null,
    ) {
        executeQuickConfirm(
            appContext = app.applicationContext ?: app,
            writeGate = app.writeGate,
            openRepositoryResult = { app.openRepositoryResult() },
            currentLedgerInstanceId = { app.currentLedgerInstanceId },
            isRestoreInProgress = { app.isRestoreInProgress },
            taskId = taskId,
            expectedLedgerId = expectedLedgerId,
            expectedFields = expectedFields,
        )
    }

    internal suspend fun executeQuickConfirm(
        appContext: Context,
        writeGate: LedgerWriteGate,
        openRepositoryResult: () -> Result<FoundationRepository>,
        currentLedgerInstanceId: () -> String,
        isRestoreInProgress: () -> Boolean,
        taskId: String,
        expectedLedgerId: String,
        expectedFields: String? = null,
    ) {
        if (!writeGate.tryEnterWrite()) {
            AutomationIslandNotifier.cancelForTask(appContext, taskId, expectedLedgerId)
            return
        }
        try {
            // Settle any committed swap marker on IO first so ledgerInstanceId reflects disk reality.
            val repoResult = openRepositoryResult()
            if (currentLedgerInstanceId() != expectedLedgerId) {
                AutomationIslandNotifier.cancelForTask(appContext, taskId, expectedLedgerId)
                return
            }
            val repo = repoResult.getOrNull()
            if (repo == null) {
                AutomationIslandNotifier.showNeedsReview(
                    appContext,
                    taskId,
                    "无法读取账本，请点击核对入账",
                    ledgerInstanceId = expectedLedgerId,
                )
                if (Settings.canDrawOverlays(appContext)) {
                    openDraftReview(appContext, taskId, expectedLedgerId)
                }
                return
            }
            when (val result = repo.recognition.quickConfirmDraft(taskId, expectedFields = expectedFields)) {
                is QuickConfirmResult.Saved -> {
                    AutomationIslandNotifier.showSavedConfirmation(
                        context = appContext,
                        taskId = taskId,
                        transactionId = result.transactionId,
                        alert = result.alert,
                        ledgerInstanceId = expectedLedgerId,
                    )
                }
                is QuickConfirmResult.AlreadySaved -> {
                    AutomationIslandNotifier.showSavedConfirmation(
                        context = appContext,
                        taskId = taskId,
                        transactionId = result.transactionId,
                        alert = result.alert,
                        ledgerInstanceId = expectedLedgerId,
                    )
                }
                is QuickConfirmResult.NeedsReview -> {
                    AutomationIslandNotifier.showNeedsReview(
                        context = appContext,
                        taskId = taskId,
                        reason = result.reason,
                        alert = result.alert,
                        ledgerInstanceId = expectedLedgerId,
                    )
                    if (Settings.canDrawOverlays(appContext)) {
                        openDraftReview(appContext, taskId, expectedLedgerId)
                    }
                }
                is QuickConfirmResult.Ignored -> {
                    AutomationIslandNotifier.cancelForTask(appContext, taskId, expectedLedgerId)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (!isRestoreInProgress() && currentLedgerInstanceId() == expectedLedgerId) {
                AutomationIslandNotifier.showNeedsReview(
                    appContext,
                    taskId,
                    "快捷入账失败，请点击核对入账",
                    ledgerInstanceId = expectedLedgerId,
                )
                if (Settings.canDrawOverlays(appContext)) {
                    openDraftReview(appContext, taskId, expectedLedgerId)
                }
            }
        } finally {
            writeGate.exitWrite()
        }
    }

    private fun openDraftReview(appContext: Context, taskId: String, ledgerInstanceId: String?) {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(AutomationOverlayController.EXTRA_OPEN_DRAFT_TASK_ID, taskId)
            if (!ledgerInstanceId.isNullOrBlank()) {
                putExtra(EXTRA_LEDGER_INSTANCE_ID, ledgerInstanceId)
            }
        }
        runCatching { appContext.startActivity(intent) }
    }

    companion object {
        const val ACTION_LATER = "dev.count.ledger.action.AUTOMATION_ALERT_LATER"
        const val ACTION_RESOLVE_SAME = "dev.count.ledger.action.AUTOMATION_ALERT_RESOLVE_SAME"
        const val ACTION_QUICK_CONFIRM = "dev.count.ledger.action.AUTOMATION_ALERT_QUICK_CONFIRM"
        const val EXTRA_CONFIRMATION = "dev.count.ledger.extra.CONFIRMATION"
        const val EXTRA_TASK_ID = "dev.count.ledger.extra.ALERT_TASK_ID"
        const val EXTRA_LEDGER_INSTANCE_ID = "dev.count.ledger.extra.ALERT_LEDGER_INSTANCE_ID"

        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
