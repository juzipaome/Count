package dev.count.ledger

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.count.ledger.automation.AutomationAlertActionReceiver
import dev.count.ledger.automation.AutomationAlertDispatcher
import dev.count.ledger.automation.AutomationOverlayController
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.ui.FoundationViewModel
import dev.count.ledger.ui.LedgerApp
import dev.count.ledger.ui.LedgerStartupStatusScreen
import dev.count.ledger.ui.StartupEmergencyRecoveryScreen
import dev.count.ledger.ui.ThemeColorMode
import dev.count.ledger.ui.ThemePreference
import dev.count.ledger.ui.ThemePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PendingDraftNavigation(
    val taskId: String,
    val ledgerInstanceId: String,
)

data class PendingTransactionNavigation(
    val transactionId: Long,
    val ledgerInstanceId: String,
)

internal data class ParsedLaunchIntent(
    val ledgerInstanceId: String,
    val cancelTaskId: String?,
    val draftTaskId: String?,
    val transactionId: Long?,
)

internal fun parseAndClearLaunchIntent(intent: Intent?): ParsedLaunchIntent? {
    if (intent == null) return null
    val expectedLedgerId = intent.getStringExtra(AutomationAlertActionReceiver.EXTRA_LEDGER_INSTANCE_ID)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    val cancelTaskId = intent.getStringExtra(AutomationOverlayController.EXTRA_CANCEL_ISLAND_TASK_ID)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    val draftTaskId = intent.getStringExtra(AutomationOverlayController.EXTRA_OPEN_DRAFT_TASK_ID)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    val txId = intent.getLongExtra(AutomationOverlayController.EXTRA_OPEN_TRANSACTION_ID, -1L)
        .takeIf { it > 0L }

    intent.removeExtra(AutomationOverlayController.EXTRA_CANCEL_ISLAND_TASK_ID)
    intent.removeExtra(AutomationOverlayController.EXTRA_OPEN_DRAFT_TASK_ID)
    intent.removeExtra(AutomationOverlayController.EXTRA_OPEN_TRANSACTION_ID)
    intent.removeExtra(AutomationAlertActionReceiver.EXTRA_LEDGER_INSTANCE_ID)

    if (expectedLedgerId == null) return null
    return ParsedLaunchIntent(
        ledgerInstanceId = expectedLedgerId,
        cancelTaskId = cancelTaskId,
        draftTaskId = draftTaskId,
        transactionId = txId,
    )
}

internal class LedgerSessionHolderViewModel : ViewModel() {
    private var activeKey: String? = null
    private var activeOwner: ViewModelStoreOwner? = null

    fun ownerFor(sessionKey: String): ViewModelStoreOwner {
        val current = activeOwner
        if (current != null && activeKey == sessionKey) return current
        current?.viewModelStore?.clear()
        val nextStore = ViewModelStore()
        val nextOwner = object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = nextStore
        }
        activeKey = sessionKey
        activeOwner = nextOwner
        return nextOwner
    }

    fun clearIfDifferent(sessionKey: String) {
        if (activeKey != sessionKey) {
            clear()
        }
    }

    fun clear() {
        activeOwner?.viewModelStore?.clear()
        activeOwner = null
        activeKey = null
    }

    override fun onCleared() {
        clear()
        super.onCleared()
    }
}

class MainActivity : ComponentActivity() {
    private val pendingDraftNav = MutableStateFlow<PendingDraftNavigation?>(null)
    private val pendingTransactionNav = MutableStateFlow<PendingTransactionNavigation?>(null)
    private val themePrefs by lazy { ThemePrefs.shared(this) }
    private var lastEdgeToEdgeKey = Int.MIN_VALUE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        updateEdgeToEdge(themePrefs.preference.value)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                themePrefs.preference.collect { preference ->
                    updateEdgeToEdge(preference)
                }
            }
        }
        consumeLaunchIntent(intent)
        setContent {
            val app = application as LedgerApplication
            val sessionHolder: LedgerSessionHolderViewModel = viewModel()
            val generation by app.databaseGeneration.collectAsStateWithLifecycle()
            val currentLedgerInstanceId by app.ledgerInstanceId.collectAsStateWithLifecycle()
            val isRestoring by app.writeGate.isRestoreBlockingFlow.collectAsStateWithLifecycle()
            var openRetryAttempt by remember(generation) { mutableIntStateOf(0) }
            var repoResult by remember(generation) {
                val activeRepo = if (app.databaseGeneration.value == generation) app.activeRepository.value else null
                mutableStateOf<Result<FoundationRepository>?>(activeRepo?.let { Result.success(it) })
            }
            var monthlyReportJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

            LaunchedEffect(isRestoring) {
                if (isRestoring) {
                    monthlyReportJob?.cancel()
                    monthlyReportJob = null
                }
            }

            LaunchedEffect(generation, openRetryAttempt) {
                if (openRetryAttempt == 0 && repoResult != null) return@LaunchedEffect
                repoResult = withContext(Dispatchers.IO) {
                    app.openRepositoryResult(forceRetry = openRetryAttempt > 0)
                }
            }

            val currentResult = repoResult
            if (currentResult == null) {
                LaunchedEffect(generation, openRetryAttempt) {
                    sessionHolder.clearIfDifferent("ledger-$generation-$openRetryAttempt")
                }
                LedgerStartupStatusScreen(error = null, busy = true, onRetry = {})
            } else {
                val repo = currentResult.getOrNull()
                if (repo == null) {
                    LaunchedEffect(Unit) { sessionHolder.clear() }
                    val err = currentResult.exceptionOrNull()
                    StartupEmergencyRecoveryScreen(
                        app = app,
                        errorMessage = err?.message ?: "暂时无法打开账本",
                        refreshKey = generation to openRetryAttempt,
                        onRetry = {
                            repoResult = null
                            openRetryAttempt++
                        },
                    )
                } else {
                    key(generation, openRetryAttempt) {
                        val sessionKey = "ledger-$generation-$openRetryAttempt"
                        val sessionOwner = remember(sessionKey) { sessionHolder.ownerFor(sessionKey) }
                        val model: FoundationViewModel = viewModel(
                            viewModelStoreOwner = sessionOwner,
                            key = sessionKey,
                            factory = FoundationViewModel.factory(repo, app.writeGate),
                        )
                        LaunchedEffect(model, currentLedgerInstanceId) {
                            if (currentLedgerInstanceId.isBlank()) return@LaunchedEffect
                            model.recurringRules.map { rules -> rules.any { it.status == "ACTIVE" } }
                                .distinctUntilChanged().collect { active ->
                                    RecurringWorker.schedule(app, currentLedgerInstanceId, active)
                                }
                        }
                        LedgerApp(
                            model = model,
                            generation = generation,
                            currentLedgerInstanceId = currentLedgerInstanceId,
                            pendingDraftNav = pendingDraftNav,
                            onConsumePendingDraftNav = { pendingDraftNav.value = null },
                            pendingTransactionNav = pendingTransactionNav,
                            onConsumePendingTransactionNav = { pendingTransactionNav.value = null },
                            restoreNotice = app.restoreNotice,
                            onConsumeRestoreNotice = { app.restoreNotice.value = null },
                            onAppForeground = {
                                model.checkRecurring()
                                app.triggerAutoBackupOnAppOpenIfNeeded()
                                if (!app.isRestoreInProgress &&
                                    app.databaseGeneration.value == generation &&
                                    app.ai.monthlyEnabled(app.currentLedgerInstanceId)
                                ) {
                                    monthlyReportJob?.cancel()
                                    monthlyReportJob = app.appScope.launch {
                                        if (app.isRestoreInProgress || app.databaseGeneration.value != generation) return@launch
                                        try {
                                            dev.count.ledger.ui.generateMonthlyReport(app.ai, repo)
                                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateEdgeToEdge(themePrefs.preference.value)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) updateEdgeToEdge(themePrefs.preference.value)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateEdgeToEdge(themePrefs.preference.value)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeLaunchIntent(intent)
    }

    // Adapted from Miuix v0.9.5-rc04 example MainActivity.kt. Apache-2.0, compose-miuix-ui contributors.
    private fun updateEdgeToEdge(preference: ThemePreference) {
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val isDark = preference.isDark(systemDark)
        val key = (preference.colorMode.ordinal shl 1) or if (systemDark) 1 else 0
        if (lastEdgeToEdgeKey != key) {
            lastEdgeToEdgeKey = key
            window.setBackgroundDrawable((if (isDark) Color.BLACK else 0xFFF7F7F7.toInt()).toDrawable())
            enableEdgeToEdge(
                statusBarStyle = systemBarStyle(preference.colorMode),
                navigationBarStyle = systemBarStyle(preference.colorMode),
            )
            window.isNavigationBarContrastEnforced = false
        }
        enforceSystemBarsAppearance(isDark)
        window.decorView.post {
            enforceSystemBarsAppearance(isDark)
        }
    }

    private fun systemBarStyle(colorMode: ThemeColorMode): SystemBarStyle = when (colorMode) {
        ThemeColorMode.LIGHT -> SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        ThemeColorMode.DARK -> SystemBarStyle.dark(Color.TRANSPARENT)
        ThemeColorMode.SYSTEM -> SystemBarStyle.auto(
            lightScrim = Color.TRANSPARENT,
            darkScrim = Color.TRANSPARENT,
            detectDarkMode = { resources ->
                (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            },
        )
    }

    private fun enforceSystemBarsAppearance(isDark: Boolean) {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
    }

    private fun consumeLaunchIntent(intent: Intent?) {
        val parsed = parseAndClearLaunchIntent(intent) ?: return
        parsed.cancelTaskId?.let { cancelId ->
            AutomationAlertDispatcher.dismissForTask(applicationContext, cancelId, parsed.ledgerInstanceId)
        }
        parsed.draftTaskId?.let { draftId ->
            AutomationAlertDispatcher.dismissForTask(applicationContext, draftId, parsed.ledgerInstanceId)
            pendingDraftNav.value = PendingDraftNavigation(draftId, parsed.ledgerInstanceId)
        }
        parsed.transactionId?.let { txId ->
            pendingTransactionNav.value = PendingTransactionNavigation(txId, parsed.ledgerInstanceId)
        }
    }
}
