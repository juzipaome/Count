package dev.count.ledger.automation

import android.content.Context
import dev.count.ledger.LedgerApplication
import dev.count.ledger.data.FoundationRepository

object AutomationAlertDispatcher {
    suspend fun showOrUpdateDraft(
        context: Context,
        repository: FoundationRepository,
        alert: AutomationDraftAlert,
        isUpdate: Boolean = false,
        dbGeneration: Long = -1L,
        ledgerInstanceId: String? = null,
    ) {
        val appContext = context.applicationContext ?: context
        when (repository.automationAlertModeNow()) {
            AutomationAlertMode.HYPER_ISLAND -> {
                AutomationIslandNotifier.showDraft(
                    context = appContext,
                    alert = alert,
                    isUpdate = isUpdate,
                    dbGeneration = dbGeneration,
                    ledgerInstanceId = ledgerInstanceId,
                )
            }
            AutomationAlertMode.OVERLAY -> {
                AutomationOverlayController.shared(appContext).showDraftPopup(
                    alert = alert,
                    isUpdate = isUpdate,
                    dbGeneration = dbGeneration,
                    ledgerInstanceId = ledgerInstanceId,
                )
            }
            AutomationAlertMode.NONE -> Unit
        }
    }

    fun dismissForTask(
        context: Context,
        taskId: String,
        ledgerInstanceId: String? = null,
    ) {
        if (taskId.isBlank()) return
        val appContext = context.applicationContext ?: context
        val effectiveLedgerId = ledgerInstanceId?.trim()?.takeIf { it.isNotEmpty() }
            ?: (appContext as? LedgerApplication)?.currentLedgerInstanceId?.takeIf { it.isNotBlank() }
            ?: return
        AutomationIslandNotifier.cancelForTask(appContext, taskId, effectiveLedgerId)
        AutomationOverlayController.shared(appContext).dismissIfTask(taskId, effectiveLedgerId)
    }
}
