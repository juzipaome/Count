package dev.count.ledger.ui

import top.yukonga.miuix.kmp.icon.symbol.Info
import dev.count.ledger.BuildConfig

import android.content.Intent
import androidx.core.content.edit
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import top.yukonga.miuix.kmp.nav.gesture.navSwipeDismiss
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.BankCardFill
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.HomeFill
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.Pin
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.Show
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.glass.*
import android.os.Build
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import dev.count.ledger.R
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource
import dev.count.ledger.LedgerApplication
import dev.count.ledger.PendingDraftNavigation
import dev.count.ledger.PendingTransactionNavigation
import dev.count.ledger.automation.AutomationAlertDispatcher
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.backup.LocalPreRestoreSnapshot
import dev.count.ledger.core.Money
import dev.count.ledger.data.Account
import dev.count.ledger.data.CalendarDaySortOrder
import dev.count.ledger.data.CalendarDisplayMode
import dev.count.ledger.data.CalendarMonthSnapshot
import dev.count.ledger.data.Category
import dev.count.ledger.data.BudgetPlan
import dev.count.ledger.data.IngestResult
import dev.count.ledger.data.LedgerEntrySummary
import dev.count.ledger.data.OpeningConfirmation
import dev.count.ledger.data.ReceiptExpenseOption
import dev.count.ledger.data.SearchDatePreset
import dev.count.ledger.data.SearchHistoryPrefs
import dev.count.ledger.data.StatisticsPeriod
import dev.count.ledger.data.receiptTypes
import top.yukonga.miuix.kmp.utils.PagerGestureNestedScrollConnection
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.pagerGestureOverride
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import androidx.compose.foundation.pager.PagerDefaults
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

private val rootPages = listOf("home", "accounts", "statistics")

@Composable
fun LedgerApp(
    model: FoundationViewModel,
    generation: Long = 0L,
    currentLedgerInstanceId: String = "",
    pendingDraftNav: StateFlow<PendingDraftNavigation?> = remember { MutableStateFlow(null) },
    onConsumePendingDraftNav: () -> Unit = {},
    pendingTransactionNav: StateFlow<PendingTransactionNavigation?> = remember { MutableStateFlow(null) },
    onConsumePendingTransactionNav: () -> Unit = {},
    restoreNotice: StateFlow<dev.count.ledger.RestoreNotice?> = remember { MutableStateFlow(null) },
    onConsumeRestoreNotice: () -> Unit = {},
    onAppForeground: () -> Unit = {},
) {
    val ready by model.ready.collectAsStateWithLifecycle()
    if (ready) {
        LedgerContent(
            model = model,
            generation = generation,
            currentLedgerInstanceId = currentLedgerInstanceId,
            pendingDraftNav = pendingDraftNav,
            onConsumePendingDraftNav = onConsumePendingDraftNav,
            pendingTransactionNav = pendingTransactionNav,
            onConsumePendingTransactionNav = onConsumePendingTransactionNav,
            restoreNotice = restoreNotice,
            onConsumeRestoreNotice = onConsumeRestoreNotice,
            onAppForeground = onAppForeground,
        )
    }
    else {
        val error by model.error.collectAsStateWithLifecycle()
        val busy by model.busy.collectAsStateWithLifecycle()
        val app = LocalContext.current.applicationContext as? LedgerApplication
        if (error != null && app != null) {
            StartupEmergencyRecoveryScreen(
                app = app,
                errorMessage = error.orEmpty(),
                externalBusy = busy,
                refreshKey = generation to error,
                onRetry = { model.initialize() },
            )
        } else {
            LedgerStartupStatusScreen(
                error = error,
                busy = busy,
                onRetry = { model.initialize() },
            )
        }
    }
}

@Composable
fun LedgerStartupStatusScreen(
    error: String?,
    busy: Boolean,
    onRetry: () -> Unit,
    statusMessage: String? = null,
    onOpenBackupFile: (() -> Unit)? = null,
    localSnapshots: List<LocalPreRestoreSnapshot> = emptyList(),
    onSelectSnapshot: ((LocalPreRestoreSnapshot) -> Unit)? = null,
    dialogOverlay: @Composable () -> Unit = {},
) {
    CountTheme {
        Column(
            Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface).safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(CountUiDefaults.PagePadding),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (error == null) {
                CircularProgressIndicator()
                statusMessage?.takeIf { it.isNotBlank() }?.let { msg ->
                    Spacer(Modifier.height(12.dp))
                    Text(
                        msg,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                Text("暂时无法打开账本", style = MiuixTheme.textStyles.title4)
                Spacer(Modifier.height(8.dp))
                Text(
                    error,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                )
                statusMessage?.takeIf { it.isNotBlank() }?.let { msg ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        msg,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
                if (busy) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            "正在处理备份恢复…",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextButton(
                        text = "重试",
                        onClick = onRetry,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    )
                    if (onOpenBackupFile != null) {
                        TextButton(
                            text = "从备份恢复",
                            onClick = onOpenBackupFile,
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (localSnapshots.isNotEmpty() && onSelectSnapshot != null) {
                    Spacer(Modifier.height(CountUiDefaults.SectionSpacing))
                    SectionTitle("本机恢复前快照", modifier = Modifier.fillMaxWidth())
                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                        localSnapshots.forEachIndexed { index, snapshot ->
                            if (index > 0) {
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                            }
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = "恢复前快照 · ${formatBackupTime(snapshot.manifest.createdAt)}",
                                summary = listOfNotNull(
                                    if (BuildConfig.DEBUG) "Schema ${snapshot.manifest.schemaVersion}" else null,
                                    formatBackupBytes(snapshot.sizeBytes),
                                    "账单 ${snapshot.manifest.counts.liveTransactions} 笔",
                                ).joinToString(" · "),
                                enabled = !busy,
                                endActions = {
                                    Icon(
                                        MiuixIcons.Symbol.ChevronForward.toImageVector(),
                                        contentDescription = null,
                                        modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                                    )
                                },
                                onClick = { onSelectSnapshot(snapshot) },
                            )
                        }
                    }
                }
            }
        }
        dialogOverlay()
    }
}

@Composable
private fun LedgerContent(
    model: FoundationViewModel,
    generation: Long,
    currentLedgerInstanceId: String,
    pendingDraftNav: StateFlow<PendingDraftNavigation?>,
    onConsumePendingDraftNav: () -> Unit,
    pendingTransactionNav: StateFlow<PendingTransactionNavigation?>,
    onConsumePendingTransactionNav: () -> Unit,
    restoreNotice: StateFlow<dev.count.ledger.RestoreNotice?>,
    onConsumeRestoreNotice: () -> Unit,
    onAppForeground: () -> Unit,
) {
    CountTheme {
        val state by model.state.collectAsStateWithLifecycle()
        val error by model.error.collectAsStateWithLifecycle()
        val busy by model.busy.collectAsStateWithLifecycle()
        val recentTransactions by model.recentTransactions.collectAsStateWithLifecycle()
        val recentBackups by model.recentBackups.collectAsStateWithLifecycle()
        val requestedRestoreNotice by restoreNotice.collectAsStateWithLifecycle()
        val pendingExpenses by model.pendingExpenses.collectAsStateWithLifecycle(emptyList())
        val pendingReceipts by model.unallocatedReceipts.collectAsStateWithLifecycle(emptyList())
        val pendingAutomationDrafts by model.pendingAutomationDrafts.collectAsStateWithLifecycle()
        val returnedExpenses by model.returnedExpenses.collectAsStateWithLifecycle(emptyMap())
        val incomeContributions by model.incomeContributions.collectAsStateWithLifecycle()
        val appContext = LocalContext.current.applicationContext
        val searchHistoryPrefs = remember(appContext) { SearchHistoryPrefs(appContext) }
        val searchHistory by searchHistoryPrefs.history.collectAsStateWithLifecycle()
        val budgetPlans by model.budgetPlans.collectAsStateWithLifecycle()
        val budgetPeriods by model.budgetPeriods.collectAsStateWithLifecycle()
        val budgetProgress by model.budgetProgress.collectAsStateWithLifecycle()
        val budgetToday by model.budgetToday.collectAsStateWithLifecycle()
        val allLedgerDailySummaries by model.allLedgerDailySummaries.collectAsStateWithLifecycle()
        val homeMonth by model.homeMonth.collectAsStateWithLifecycle()
        val homeOverview by model.homeOverview.collectAsStateWithLifecycle()
        val statisticsPeriod by model.statisticsPeriod.collectAsStateWithLifecycle()
        val statisticsReport by model.statisticsReport.collectAsStateWithLifecycle()
        val statisticsSixMonthTrend by model.statisticsSixMonthTrend.collectAsStateWithLifecycle()
        val homeScrollState = rememberScrollState()
        val accountsListState = rememberLazyListState()
        val statisticsScrollState = rememberScrollState()
        val rootScrollBehaviors = listOf(
            MiuixScrollBehavior(),
            MiuixScrollBehavior(),
            MiuixScrollBehavior(),
        )
        val accessibility = rememberAutomationAccessibility()
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner, appContext) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) {
                    model.refreshBudget()
                    onAppForeground()
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        LaunchedEffect(Unit) {
            while (true) {
                val now = java.time.ZonedDateTime.now()
                val next = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
                delay(java.time.Duration.between(now, next).toMillis().coerceAtLeast(1000))
                model.refreshBudget()
            }
        }
        val backStack = rememberNavBackStack<CountRoute>(CountRoute.Home)
        fun navigateTo(route: CountRoute) {
            if (route in backStack) {
                while (backStack.size > 1 && backStack.last() != route) {
                    backStack.removeAt(backStack.lastIndex)
                }
            } else {
                backStack.add(route)
            }
        }
        fun popBack(expected: CountRoute? = null) {
            if (backStack.size <= 1) return
            if (expected != null && backStack.lastOrNull() != expected) return
            backStack.removeAt(backStack.lastIndex)
        }
        val currentRoute = backStack.lastOrNull() ?: CountRoute.Home
        val aiAvailable = remember(currentRoute, currentLedgerInstanceId) {
            (appContext as? LedgerApplication)?.let { it.ai.enabled(it.currentLedgerInstanceId) } == true
        }
        val navHostReady = !state.loading && backStack.isNotEmpty()
        val requestedDraftNav by pendingDraftNav.collectAsStateWithLifecycle()
        LaunchedEffect(requestedDraftNav, currentLedgerInstanceId, navHostReady) {
            val req = requestedDraftNav
            if (req != null && navHostReady && currentLedgerInstanceId.isNotBlank()) {
                onConsumePendingDraftNav()
                if (req.ledgerInstanceId == currentLedgerInstanceId) {
                    navigateTo(CountRoute.AutomationDraft(req.taskId))
                }
            }
        }
        val requestedTransactionNav by pendingTransactionNav.collectAsStateWithLifecycle()
        LaunchedEffect(requestedTransactionNav, currentLedgerInstanceId, navHostReady) {
            val req = requestedTransactionNav
            if (req != null && navHostReady && currentLedgerInstanceId.isNotBlank()) {
                onConsumePendingTransactionNav()
                if (req.transactionId > 0L && req.ledgerInstanceId == currentLedgerInstanceId) {
                    navigateTo(CountRoute.TransactionDetail(req.transactionId))
                }
            }
        }
        val localBackRoutes = remember { mutableStateMapOf<CountRoute, () -> Unit>() }
        val localBack = localBackRoutes[currentRoute]
        val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
            NavSwipeDirection.RightToLeft
        } else {
            NavSwipeDirection.LeftToRight
        }
        val swipeBackDirection = if (localBack == null) direction else NavSwipeDirection.None
        // A local back can leave the route on screen. Keep its drag off NavDisplay's depth driver.
        val localSwipe = if (localBack == null) Modifier else {
            var depth by remember(currentRoute) { mutableStateOf(Animatable(1f)) }
            Modifier.navSwipeDismiss(
                enabled = true, direction = direction, animatedTop = depth, topIndex = 1,
                onCommit = {
                    depth = Animatable(1f)
                    if (backStack.lastOrNull() == currentRoute) localBack()
                },
                onCancel = {},
            )
        }
        val rootPager = rememberPagerState { rootPages.size }
        val mainPager = rememberMainPagerState(rootPager)
        BackHandler(enabled = currentRoute is CountRoute.Home && backStack.size == 1 && mainPager.selectedPage != 0) {
            mainPager.animateToPage(0)
        }
        val snackbar = remember { SnackbarHostState() }
        var snackbarRoute by remember { mutableStateOf<NavKey?>(null) }
        val scope = rememberCoroutineScope()
        val showMessage: (String) -> Unit = { msg ->
            snackbarRoute = backStack.lastOrNull() ?: CountRoute.Home
            scope.launch {
                snackbar.newestSnackbarData()?.dismiss()
                snackbar.showSnackbar(msg)
            }
        }
        val showUndo: (String, () -> Unit) -> Unit = { msg, onUndo ->
            snackbarRoute = backStack.lastOrNull() ?: CountRoute.Home
            scope.launch {
                snackbar.newestSnackbarData()?.dismiss()
                val result = snackbar.showSnackbar(
                    message = msg,
                    actionLabel = "撤销",
                    duration = SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    onUndo()
                }
            }
        }
        LaunchedEffect(currentRoute) {
            if (snackbarRoute != null && snackbarRoute != currentRoute) {
                snackbar.newestSnackbarData()?.dismiss()
                snackbarRoute = null
            }
        }
        LaunchedEffect(error, state.loading) {
            if (!state.loading) error?.let {
                snackbarRoute = backStack.lastOrNull() ?: CountRoute.Home
                snackbar.showSnackbar(it)
                model.clearError()
            }
        }
        LaunchedEffect(requestedRestoreNotice, state.loading, generation) {
            val notice = requestedRestoreNotice
            if (!state.loading && notice != null && notice.targetGeneration == generation) {
                onConsumeRestoreNotice()
                snackbarRoute = backStack.lastOrNull() ?: CountRoute.Home
                snackbar.showSnackbar(notice.message)
            }
        }
        val sceneBackdrop = LocalCountBackdrop.current
        val backgroundColor = MiuixTheme.colorScheme.surface
        var pendingQuickAccountSlot by rememberSaveable { mutableStateOf<String?>(null) }
        var createdQuickAccount by rememberSaveable { mutableStateOf<String?>(null) }
        LaunchedEffect(currentRoute) {
            if (currentRoute !is CountRoute.AccountEdit) {
                pendingQuickAccountSlot = null
            }
        }
        val quickAddAccountHost = remember(createdQuickAccount) {
            QuickAddAccountHost(
                createdAccount = createdQuickAccount,
                requestAdd = { slot ->
                    pendingQuickAccountSlot = slot
                    navigateTo(CountRoute.AccountEdit(null))
                },
                clearCreated = { createdQuickAccount = null },
            )
        }
        val dialogFocus = remember(currentRoute) { CountDialogFocus() }
        CompositionLocalProvider(
            LocalCountDialogFocus provides dialogFocus,
            LocalBackRoutes provides localBackRoutes,
            LocalAiStats provides if (aiAvailable) ({ value: AiStatsScope -> navigateTo(CountRoute.AiChat(value)) }) else null,
            LocalCountSnackbarHost provides snackbar,
            LocalQuickAddAccount provides quickAddAccountHost,
        ) {
            Scaffold(
                containerColor = MiuixTheme.colorScheme.surface,
                modifier = Modifier.semantics { testTagsAsResourceId = true },
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = {
                    // The recording Scaffold places messages above its measured action area.
                    val recording = currentRoute is CountRoute.ExpenseNew ||
                        currentRoute is CountRoute.AdjustmentNew ||
                        currentRoute is CountRoute.AutomationDraft ||
                        currentRoute is CountRoute.TransactionReceiptNew ||
                        currentRoute is CountRoute.BatchSettlement ||
                        currentRoute is CountRoute.TransactionSettlementNew ||
                        currentRoute is CountRoute.TransactionEdit ||
                        currentRoute is CountRoute.BudgetEdit ||
                        currentRoute is CountRoute.AccountEdit ||
                        currentRoute is CountRoute.CategoryEdit ||
                        currentRoute is CountRoute.RecurringEdit ||
                        currentRoute is CountRoute.RecurringReview
                    if (!recording || state.loading) {
                        val bottom = if (!state.loading && currentRoute is CountRoute.Home) 80.dp else 0.dp
                        // Outer Scaffold safeDrawing insets already include IME.
                        SnackbarHost(state = snackbar, modifier = Modifier.padding(bottom = bottom))
                    }
                },
            ) {
            if (state.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else NavDisplay(
                backStack = backStack,
                onBack = { popBack() },
                transition = NavTransitions.MiuixDefault,
                effects = NavDisplayEffects(
                    cornerClipRadius = rememberNavSystemCornerRadius(),
                    backdropColor = MiuixTheme.colorScheme.surface,
                ),
                modifier = with(dialogFocus) { localSwipe.dialogBackground() }.fillMaxSize().recordCountBackdrop(sceneBackdrop).background(backgroundColor).clipToBounds(),
            ) {

                entry<CountRoute.Home> {
                    // Glass navigation and backdrop follow the v0.9.5-beta01 AppContent / GlassNavigationBarDemo.
                    // Copyright 2025–2026 compose-miuix-ui contributors, Apache-2.0.
                    val navigationBackdrop = rememberCountBackdrop()
                    val navigationItems = remember {
                        listOf(
                            GlassNavigationItem(MiuixIcons.Symbol.HomeFill.toImageVector(), "首页"),
                            GlassNavigationItem(MiuixIcons.Symbol.BankCardFill.toImageVector(), "账户"),
                            GlassNavigationItem(MiuixIcons.Symbol.DigitalStatistics.toImageVector(), "统计"),
                        )
                    }
                    val homeSelection = rememberLongBatchSelectionState()
                    LaunchedEffect(mainPager.selectedPage) {
                        if (mainPager.selectedPage != 0 && homeSelection.active) {
                            homeSelection.exit()
                        }
                    }
                    val homeValidKeys = remember(recentTransactions) {
                        recentTransactions.mapTo(HashSet()) { it.transaction.id }
                    }
                    BindBatchSelectionKeys(homeSelection, homeValidKeys)
                    BackHandler(enabled = currentRoute is CountRoute.Home && mainPager.selectedPage == 0 && homeSelection.active) {
                        homeSelection.exit()
                    }
                    Scaffold(
                        containerColor = backgroundColor,
                        bottomBar = {
                            AnimatedContent(
                                targetState = mainPager.selectedPage == 0 && homeSelection.active,
                                transitionSpec = { fadeIn() togetherWith fadeOut() },
                                label = "HomeBottomBarMode",
                            ) { batchMode ->
                                if (batchMode) {
                                    val selectedHomeTransactions = remember(recentTransactions, homeSelection.selectedKeys) {
                                        recentTransactions
                                            .filter { it.transaction.id in homeSelection.selectedKeys }
                                            .map { it.transaction }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .navigationBarsPadding(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        TransactionBatchHost(
                                            visible = true,
                                            selectedTransactions = selectedHomeTransactions,
                                            state = state,
                                            model = model,
                                            busy = busy,
                                            onExitSelection = { homeSelection.exit() },
                                            onShowMessage = showMessage,
                                            onShowUndo = showUndo,
                                            backdrop = navigationBackdrop,
                                        )
                                    }
                                } else {
                                    GlassNavigationBar(
                                        items = navigationItems,
                                        selectedIndex = mainPager.selectedPage,
                                        onSelect = mainPager::animateToPage,
                                        backdrop = navigationBackdrop,
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.PagePadding),
                                        trailingAction = if (mainPager.selectedPage == 0) {
                                            {
                                                CountGlassIconButton(
                                                    onClick = {
                                                        if (mainPager.selectedPage == 0) navigateTo(CountRoute.ExpenseNew())
                                                    },
                                                    enabled = !busy,
                                                    backdrop = navigationBackdrop,
                                                    modifier = Modifier
                                                        .navTransitionSource(
                                                            route = CountRoute.ExpenseNew(),
                                                            containerColor = MiuixTheme.colorScheme.surfaceContainer,
                                                            shape = CircleShape,
                                                            sourceKey = "home-fab",
                                                        )
                                                        .testTag("首页记账"),
                                                    size = GlassNavigationBarDefaults.Height,
                                                ) {
                                                    Icon(MiuixIcons.Symbol.Add.toImageVector(), contentDescription = "记账",
                                                        modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize))
                                                }
                                            }
                                        } else if (mainPager.selectedPage == 2 && aiAvailable) {
                                            {
                                                val route = CountRoute.AiChat(statisticsPeriod.toAiStatsScope())
                                                CountGlassIconButton(onClick = { navigateTo(route) }, enabled = !busy,
                                                    backdrop = navigationBackdrop, size = GlassNavigationBarDefaults.Height,
                                                    modifier = Modifier.navTransitionSource(route = route,
                                                        containerColor = MiuixTheme.colorScheme.surfaceContainer,
                                                        shape = CircleShape, sourceKey = AI_STATS_SOURCE_KEY).testTag("统计AI")) {
                                                    AiStatsGlyph(Modifier.size(CountUiDefaults.GlassActionGlyphSize))
                                                }
                                            }
                                        } else null,
                                    )
                                }
                            }
                        },
                    ) { rootPadding ->
                        val navigationPadding = PaddingValues(bottom = rootPadding.calculateBottomPadding())
                        val fling = PagerDefaults.flingBehavior(rootPager, snapAnimationSpec = PagerNavigationSpringSpec)
                        HorizontalPager(state = rootPager, key = { rootPages[it] },
                            beyondViewportPageCount = 1,
                            modifier = Modifier.fillMaxSize().recordCountBackdrop(navigationBackdrop).background(backgroundColor)
                                .consumeWindowInsets(navigationPadding).clipToBounds().testTag("主页面分页")
                                .then(if (homeSelection.active) Modifier else Modifier.pagerGestureOverride(rootPager, fling)),
                            userScrollEnabled = false,
                            pageNestedScrollConnection = PagerGestureNestedScrollConnection,
                            flingBehavior = fling,
                            verticalAlignment = Alignment.Top,
                        ) { page ->
                            val scrollBehavior = rootScrollBehaviors[page]
                            val onOverscroll: (Float) -> Unit = remember(scrollBehavior.state) {
                                { scrollBehavior.state.overscrollOffset = it }
                            }
                            val pageBackdrop = rememberCountBackdrop()
                            val isHomeBatch = page == 0 && homeSelection.active
                            Scaffold(
                                containerColor = MiuixTheme.colorScheme.surface,
                                topBar = {
                                    GlassTopAppBar(
                                        isContentScrolled = when (page) {
                                            0 -> homeScrollState.canScrollBackward
                                            1 -> accountsListState.canScrollBackward
                                            else -> statisticsScrollState.canScrollBackward
                                        },
                                        title = if (isHomeBatch) {
                                            batchSelectionTitle(homeSelection.selectedKeys.size)
                                        } else {
                                            listOf(stringResource(R.string.home_title), "账户", "统计")[page]
                                        },
                                        modifier = Modifier.testTag("页面顶栏-" + rootPages[page]).semantics { isTraversalGroup = true },
                                        backdrop = pageBackdrop,
                                        progressiveBlur = true,
                                        scrollBehavior = scrollBehavior,
                                        navigationIcon = if (isHomeBatch) {
                                            { BatchExitIconButton(onExit = { homeSelection.exit() }, enabled = !busy) }
                                        } else {
                                            {}
                                        },
                                        actions = {
                                            if (isHomeBatch) {
                                                val allSelected = recentTransactions.isNotEmpty() &&
                                                    recentTransactions.all { it.transaction.id in homeSelection.selectedKeys }
                                                BatchSelectAllIconButton(
                                                    allSelected = allSelected,
                                                    enabled = !busy && recentTransactions.isNotEmpty(),
                                                    onToggleSelectAll = {
                                                        homeSelection.toggleSelectAll(recentTransactions.map { it.transaction.id })
                                                    },
                                                )
                                            } else if (page == 0) {
                                                CountTopBarActions {
                                                    CountGlassIconButton(
                                                        onClick = {
                                                            model.resetSearchFilter()
                                                            navigateTo(CountRoute.History(focusSearch = true))
                                                        },
                                                        enabled = !busy,
                                                        modifier = Modifier.testTag("首页搜索"),
                                                    ) {
                                                        Icon(MiuixIcons.Symbol.Search.toImageVector(), contentDescription = "搜索账单", modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize))
                                                    }
                                                    CountGlassIconButton(
                                                        onClick = {
                                                            navigateTo(CountRoute.Settings)
                                                        },
                                                        enabled = !busy,
                                                    ) {
                                                        Icon(MiuixIcons.Symbol.Settings.toImageVector(), contentDescription = "设置", modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize))
                                                    }
                                                }
                                            }
                                            if (page == 1) CountGlassIconButton(onClick = { navigateTo(CountRoute.AccountEdit()) }, enabled = !busy) {
                                                Icon(MiuixIcons.Symbol.Add.toImageVector(), contentDescription = "添加账户", modifier = Modifier.size(28.dp))
                                            }
                                            if (page == 2) {
                                                // Reserve both tabs' non-scaling glass padding plus one glyph each.
                                                val tabWidth = GlassTabRowDefaults.TabPaddingHorizontal * 2 +
                                                    with(LocalDensity.current) { 18.sp.toDp() }
                                                GlassTabRow(
                                                    tabs = listOf("月", "年"),
                                                    selectedIndex = if (statisticsPeriod.isYear) 1 else 0,
                                                    onSelect = { index ->
                                                        model.setStatisticsGranularity(
                                                            if (index == 1) StatisticsGranularity.YEAR else StatisticsGranularity.MONTH,
                                                        )
                                                    },
                                                    backdrop = pageBackdrop,
                                                    height = 38.dp,
                                                    tabGap = 4.dp,
                                                    modifier = Modifier
                                                        .width(tabWidth * 2 + 4.dp)
                                                        .testTag("统计维度切换"),
                                                    colors = GlassTabRowDefaults.primaryColors().copy(
                                                        selectedContentColor = MiuixTheme.colorScheme.onPrimary,
                                                    ),
                                                )
                                            }
                                        },
                                    )
                                },
                            ) { pagePadding ->
                                val direction = LocalLayoutDirection.current
                                val edge = CountUiDefaults.PagePadding
                                // Move safe-area clearance into the scroll content so both glass bars can sample the page.
                                val contentPadding = PaddingValues(
                                    start = pagePadding.calculateStartPadding(direction) + edge,
                                    top = pagePadding.calculateTopPadding() + edge,
                                    end = pagePadding.calculateEndPadding(direction) + edge,
                                    bottom = maxOf(pagePadding.calculateBottomPadding(), navigationPadding.calculateBottomPadding()) +
                                        edge + if (isHomeBatch) BatchToolbarHeight else 0.dp,
                                )
                                Box(Modifier.fillMaxSize().recordCountBackdrop(pageBackdrop).background(backgroundColor)
                                    .consumeWindowInsets(pagePadding).clipToBounds()) {
                                    when (page) {
                                        0 -> {
                                            Column(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = onOverscroll)
                                                .nestedScroll(scrollBehavior.nestedScrollConnection)
                                                .verticalScroll(homeScrollState, overscrollEffect = null).padding(contentPadding),
                                                verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing)) {
                                                HomeOverviewCard(
                                                    month = homeMonth,
                                                    state = state,
                                                    budgetPlans = budgetPlans,
                                                    budgetProgress = budgetProgress,
                                                    budgetPeriods = budgetPeriods,
                                                    homeOverview = homeOverview,
                                                    today = budgetToday,
                                                    onManageBudget = { navigateTo(CountRoute.Budgets) },
                                                )
                                                if (state.enabledAutomationPlatforms.isNotEmpty() && !accessibility.connected) {
                                                    Card(
                                                        modifier = Modifier.fillMaxWidth().testTag("首页无障碍提醒"),
                                                        insideMargin = PaddingValues(0.dp),
                                                    ) {
                                                        BasicComponent(
                                                            insideMargin = CountUiDefaults.RowPadding,
                                                            title = accessibility.title,
                                                            summary = accessibility.summary,
                                                            startAction = {
                                                                Icon(
                                                                    imageVector = MiuixIcons.Symbol.Info.toImageVector(),
                                                                    contentDescription = null,
                                                                    tint = MiuixTheme.colorScheme.error,
                                                                    modifier = Modifier.padding(end = 12.dp).size(20.dp),
                                                                )
                                                            },
                                                            endActions = { FormChoiceChevron() },
                                                            onClick = {
                                                                runCatching {
                                                                    appContext.startActivity(
                                                                        Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                                                    )
                                                                }
                                                            },
                                                        )
                                                    }
                                                }
                                                val pendingExpensesNetMinor = remember(pendingExpenses, returnedExpenses) {
                                                    val nonConflict = pendingExpenses.filter { item ->
                                                        returnedExpenses[item.transaction.id]?.budgetStatus != "CONFLICT"
                                                    }
                                                    if (nonConflict.isEmpty()) null
                                                    else runCatching {
                                                        nonConflict.fold(0L) { acc, item ->
                                                            val net = returnedExpenses[item.transaction.id]?.temporaryNetMinor
                                                                ?: item.transaction.settlementMinor
                                                            Math.addExact(acc, net)
                                                        }
                                                    }.getOrNull()
                                                }
                                                PendingCard(
                                                    expenses = pendingExpenses.size,
                                                    receipts = pendingReceipts.size,
                                                    drafts = pendingAutomationDrafts.size,
                                                    pendingExpensesNetMinor = pendingExpensesNetMinor,
                                                    singleReceiptId = pendingReceipts.singleOrNull()?.id,
                                                    onExpenses = { navigateTo(CountRoute.PendingExpenses) },
                                                    onReceipts = {
                                                        val only = pendingReceipts.singleOrNull()
                                                        navigateTo(if (only == null) CountRoute.PendingReceipts else CountRoute.TransactionDetail(only.id))
                                                    },
                                                    onDrafts = { navigateTo(CountRoute.AutomationDrafts) },
                                                )
                                                HomeCalendarEntryCard(
                                                    today = budgetToday,
                                                    todaySummary = allLedgerDailySummaries[budgetToday],
                                                    onClick = {
                                                        if (!busy && !homeSelection.active) {
                                                            model.resetCalendarFilter()
                                                            navigateTo(CountRoute.Calendar)
                                                        }
                                                    },
                                                )
                                                val showAllBillsEntry = recentTransactions.isNotEmpty() && !homeSelection.active
                                                val historyRoute = CountRoute.History(focusSearch = false)
                                                val historySource = if (showAllBillsEntry) {
                                                    Modifier.navTransitionSource(
                                                        route = historyRoute,
                                                        cornerRadius = CardDefaults.CornerRadius,
                                                        containerColor = MiuixTheme.colorScheme.surfaceContainer,
                                                        sourceKey = "home-recent-bills",
                                                    )
                                                } else Modifier
                                                Card(
                                                    modifier = Modifier.fillMaxWidth().then(historySource).testTag("首页账单卡片"),
                                                    insideMargin = PaddingValues(0.dp),
                                                ) {
                                                    BasicComponent(
                                                        insideMargin = CountUiDefaults.RowPadding,
                                                        title = "最近账单",
                                                        endActions = {
                                                            if (showAllBillsEntry) {
                                                                Row(
                                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                                    verticalAlignment = Alignment.CenterVertically,
                                                                ) {
                                                                    Text(
                                                                        text = "查看全部",
                                                                        style = MiuixTheme.textStyles.body2,
                                                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                                    )
                                                                    Icon(
                                                                        MiuixIcons.Symbol.ChevronForward.toImageVector(),
                                                                        contentDescription = null,
                                                                        modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                                                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                                    )
                                                                }
                                                            }
                                                        },
                                                        onClick = if (showAllBillsEntry) {
                                                            {
                                                                model.resetSearchFilter()
                                                                navigateTo(historyRoute)
                                                            }
                                                        } else null,
                                                    )
                                                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                                    if (recentTransactions.isEmpty()) {
                                                        val hasAssetAccount = state.accounts.any { !it.archived && it.nature == "ASSET" }
                                                        BasicComponent(
                                                            insideMargin = CountUiDefaults.RowPadding,
                                                            title = "暂无账单",
                                                            summary = if (hasAssetAccount) {
                                                                "点右下角 ＋ 开始记录第一笔。"
                                                            } else {
                                                                "点右下角 ＋ 记一笔，可在表单内直接添加账户。"
                                                            },
                                                        )
                                                    }
                                                    recentTransactions.forEachIndexed { index, transaction ->
                                                        if (index > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                                                        val txId = transaction.transaction.id
                                                        TransactionRow(
                                                            transaction,
                                                            state,
                                                            showDate = true,
                                                            onClick = {
                                                                if (homeSelection.active) homeSelection.toggle(txId)
                                                                else navigateTo(CountRoute.TransactionDetail(txId))
                                                            },
                                                            onLongClick = { if (!busy) homeSelection.enter(txId) },
                                                            selectionMode = homeSelection.active,
                                                            selected = txId in homeSelection.selectedKeys,
                                                            expense = returnedExpenses[txId],
                                                            expansionSource = true,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        1 -> {
                                            val accountGroupPrefs = remember(appContext) {
                                                appContext.getSharedPreferences("count_ui_prefs", android.content.Context.MODE_PRIVATE)
                                            }
                                            var collapsed by remember(accountGroupPrefs) {
                                                mutableStateOf(
                                                    accountGroupPrefs.getStringSet("collapsed_account_groups", emptySet())
                                                        ?.toSet()
                                                        ?: emptySet(),
                                                )
                                            }
                                            LazyColumn(state = accountsListState, modifier = Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = onOverscroll)
                                                .nestedScroll(scrollBehavior.nestedScrollConnection), overscrollEffect = null, contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                                                item {
                                                    val totals = state.totals
                                                    Card(modifier = Modifier.testTag("资产汇总卡片"), insideMargin = PaddingValues(0.dp)) {
                                                        Column(Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.CardInset, vertical = CountUiDefaults.CardInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                                Text("资产合计", Modifier.weight(1f), style = MiuixTheme.textStyles.headline1)
                                                                IconButton(onClick = { model.toggleHidden(!state.hidden) }, enabled = !busy,
                                                                    modifier = Modifier.testTag("金额可见性")) {
                                                                    Icon(if (state.hidden) MiuixIcons.Symbol.Hide.toImageVector() else MiuixIcons.Symbol.Show.toImageVector(),
                                                                        contentDescription = if (state.hidden) "显示金额" else "隐藏金额",
                                                                        tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                                                                        modifier = Modifier.size(CountUiDefaults.AccountGlyphSize))
                                                                }
                                                            }
                                                            Text(
                                                                text = when {
                                                                    state.hidden -> "****"
                                                                    totals == null -> state.balanceError ?: "资产合计无法计算，或期初前余额未知"
                                                                    else -> Money.formatDisplay(totals)
                                                                },
                                                                style = MiuixTheme.textStyles.title2,
                                                                fontWeight = FontWeight.SemiBold,
                                                                color = if (!state.hidden && totals == null) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurface,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                        }
                                                    }
                                                }
                                                if (state.accounts.isEmpty()) item { EmptyMessage("还没有账户", "先添加一个常用账户，填写期初金额。") }
                                                state.accounts.groupBy { it.accountType }.forEach { (type, accounts) ->
                                                    item(key = "group-$type") {
                                                        val arrowAngle by animateFloatAsState(
                                                            if (type in collapsed) 90f else -90f,
                                                            animationSpec = CountMotion.StateChange, label = "账户分组箭头",
                                                        )
                                                        Card(modifier = Modifier.animateItem(
                                                            fadeInSpec = CountMotion.ListFadeIn,
                                                            placementSpec = CountMotion.ListPlacement,
                                                            fadeOutSpec = CountMotion.ListFadeOut,
                                                        ), insideMargin = PaddingValues(0.dp)) {
                                                            BasicComponent(insideMargin = CountUiDefaults.RowPadding,
                                                                endActions = {
                                                                    Icon(MiuixIcons.Symbol.ChevronForward.toImageVector(), modifier = Modifier.size(CountUiDefaults.TrailingIconSize).rotate(arrowAngle).mirrorInRtl(),
                                                                        contentDescription = if (type in collapsed) "展开分组" else "收起分组",
                                                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                                                },
                                                                onClick = {
                                                                    val next = if (type in collapsed) collapsed - type else collapsed + type
                                                                    collapsed = next
                                                                    accountGroupPrefs.edit { putStringSet("collapsed_account_groups", next) }
                                                                },
                                                                modifier = Modifier.testTag("账户分组-$type"),
                                                            ) {
                                                                AdaptiveValueRow(label = {
                                                                    Text(accountTypes.getValue(type), style = MiuixTheme.textStyles.headline1)
                                                                }, value = {
                                                                    if (!state.hidden) {
                                                                        Text(state.groupTotals?.get(type)?.let(Money::formatDisplay) ?: "合计无法计算",
                                                                            style = MiuixTheme.textStyles.body2, textAlign = TextAlign.End,
                                                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                                                    }
                                                                })
                                                            }
                                                            AnimatedVisibility(visible = type !in collapsed,
                                                                enter = CountMotion.GroupEnter, exit = CountMotion.GroupExit) {
                                                                Column {
                                                                    accounts.forEach { account ->
                                                                        key(account.id) {
                                                                            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                                                            BasicComponent(insideMargin = CountUiDefaults.RowPadding,
                                                                                modifier = Modifier.navTransitionSource(
                                                                                    route = CountRoute.AccountEntries(account.id),
                                                                                    containerColor = MiuixTheme.colorScheme.surfaceContainer,
                                                                                    sourceKey = "account-${account.id}",
                                                                                ),
                                                                                startAction = { BadgeTile(account.iconKey) },
                                                                                onClick = { navigateTo(CountRoute.AccountEntries(account.id)) },
                                                                            ) {
                                                                                AccountNameAndBalance(
                                                                                    name = account.name,
                                                                                    archived = account.archived,
                                                                                    balance = if (state.hidden) null else state.balances?.get(account.id)
                                                                                        ?.let(Money::formatDisplay) ?: "余额未知",
                                                                                )
                                                                            }
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        2 -> {
                                            Column(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = onOverscroll)
                                                .nestedScroll(scrollBehavior.nestedScrollConnection)
                                                .verticalScroll(statisticsScrollState, overscrollEffect = null).padding(contentPadding)
                                                .testTag("统计首页滚动")) {
                                                StatisticsHomeContent(
                                                    period = statisticsPeriod,
                                                    summaryReport = statisticsReport,
                                                    trendReport = statisticsSixMonthTrend,
                                                    state = state,
                                                    onPeriod = model::selectStatisticsPeriod,
                                                    onOpenMonthlyExpense = { navigateTo(CountRoute.StatisticsMonthly("EXPENSE", statisticsPeriod.routeKey)) },
                                                    onOpenExpenseTrend = { navigateTo(CountRoute.StatisticsTrend("EXPENSE", statisticsPeriod.routeKey)) },
                                                    onOpenMonthlyIncome = { navigateTo(CountRoute.StatisticsMonthly("INCOME", statisticsPeriod.routeKey)) },
                                                    onOpenIncomeTrend = { navigateTo(CountRoute.StatisticsTrend("INCOME", statisticsPeriod.routeKey)) },
                                                    onOpenSurplusTrend = { navigateTo(CountRoute.StatisticsTrend("SURPLUS", statisticsPeriod.routeKey)) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                entry<CountRoute.StatisticsMonthly>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) { route ->
                    val direction = if (route.direction == "INCOME") "INCOME" else "EXPENSE"
                    val initialPeriodKey = StatisticsPeriod.parseOrNull(route.period)?.routeKey ?: statisticsPeriod.routeKey
                    var detailPeriodKey by rememberSaveable(direction, initialPeriodKey) { mutableStateOf(initialPeriodKey) }
                    val detailPeriod = StatisticsPeriod.parseOrNull(detailPeriodKey) ?: statisticsPeriod
                    val report by remember(detailPeriod) { model.periodDetailsFor(detailPeriod) }
                        .collectAsStateWithLifecycle(MonthDetailsReport())
                    val batchSelection = rememberLongBatchSelectionState(route)
                    var visibleEntries by remember(route) { mutableStateOf<List<LedgerEntrySummary>>(emptyList()) }
                    val visibleEntriesLoaded = report.period == detailPeriod && (report.value != null || report.error != null)
                    val visibleEntryKeys = remember(visibleEntries) {
                        visibleEntries.mapTo(HashSet()) { it.transaction.id }
                    }
                    BindBatchSelectionKeys(batchSelection, visibleEntryKeys, loaded = visibleEntriesLoaded)
                    PageBackHandler(route, batchSelection.active) { batchSelection.exit() }
                    SecondaryPage(
                        title = when {
                            batchSelection.active -> batchSelectionTitle(batchSelection.selectedKeys.size)
                            detailPeriod.isYear && direction == "EXPENSE" -> "年度支出"
                            detailPeriod.isYear -> "年度收入"
                            direction == "EXPENSE" -> "当月支出"
                            else -> "当月收入"
                        },
                        onBack = { popBack() },
                        navigationIcon = if (batchSelection.active) {
                            { BatchExitIconButton(onExit = { batchSelection.exit() }, enabled = !busy) }
                        } else null,
                        actions = {
                            if (batchSelection.active) {
                                val allSelected = visibleEntries.isNotEmpty() &&
                                    visibleEntries.all { it.transaction.id in batchSelection.selectedKeys }
                                BatchSelectAllIconButton(
                                    allSelected = allSelected,
                                    enabled = !busy && visibleEntries.isNotEmpty(),
                                    onToggleSelectAll = {
                                        batchSelection.toggleSelectAll(visibleEntries.map { it.transaction.id })
                                    },
                                )
                            } else {
                                StatisticsAiAction(detailPeriod.toAiStatsScope(direction), enabled = !busy)
                            }
                        },
                        floatingToolbar = {
                            val selectedTxs = remember(visibleEntries, batchSelection.selectedKeys, batchSelection.active) {
                                if (!batchSelection.active) emptyList()
                                else visibleEntries
                                    .filter { it.transaction.id in batchSelection.selectedKeys }
                                    .map { it.transaction }
                            }
                            TransactionBatchHost(
                                visible = batchSelection.active,
                                selectedTransactions = selectedTxs,
                                state = state,
                                model = model,
                                busy = busy,
                                onExitSelection = { batchSelection.exit() },
                                onShowMessage = showMessage,
                                onShowUndo = showUndo,
                            )
                        },
                    ) {
                        StatisticsMonthlyDetailScreen(
                            direction = direction,
                            period = detailPeriod,
                            report = report,
                            state = state,
                            onPeriod = { detailPeriodKey = it.routeKey },
                            onOpenCategory = { categoryId ->
                                val key = categoryId?.toString() ?: "unclassified"
                                navigateTo(CountRoute.StatisticsCategory(direction, key, detailPeriod.routeKey))
                            },
                            onOpenTransaction = { txId -> navigateTo(CountRoute.TransactionDetail(txId)) },
                            selectionMode = batchSelection.active,
                            selectedIds = batchSelection.selectedKeys,
                            onToggleSelection = { batchSelection.toggle(it) },
                            onLongPressTransaction = { if (!busy) batchSelection.enter(it) },
                            onEntriesChange = { visibleEntries = it },
                        )
                    }
                }
                entry<CountRoute.StatisticsCategory>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) { route ->
                    val direction = if (route.direction == "INCOME") "INCOME" else "EXPENSE"
                    val categoryKey = route.categoryKey
                    val rootCategoryId = categoryKey.takeIf { it != "unclassified" }?.toLongOrNull()
                    val initialPeriodKey = StatisticsPeriod.parseOrNull(route.period)?.routeKey ?: statisticsPeriod.routeKey
                    var detailPeriodKey by rememberSaveable(direction, categoryKey, initialPeriodKey) { mutableStateOf(initialPeriodKey) }
                    val detailPeriod = StatisticsPeriod.parseOrNull(detailPeriodKey) ?: statisticsPeriod
                    val (report, trendReport) = if (direction == "EXPENSE") {
                        val expenseDetailReport by remember(detailPeriod, rootCategoryId) {
                            model.expenseCategoryDetailFor(detailPeriod, rootCategoryId)
                        }.collectAsStateWithLifecycle(ExpenseCategoryDetailReport())
                        MonthDetailsReport(
                            month = expenseDetailReport.month,
                            value = expenseDetailReport.details,
                            error = expenseDetailReport.error,
                            period = expenseDetailReport.period,
                        ) to CategoryTrendReport(
                            endMonth = expenseDetailReport.month,
                            rootCategoryId = expenseDetailReport.rootCategoryId,
                            loaded = expenseDetailReport.loaded,
                            value = expenseDetailReport.trend,
                            error = expenseDetailReport.error,
                            period = expenseDetailReport.period,
                        )
                    } else {
                        val incomeDetailReport by remember(detailPeriod) {
                            model.periodDetailsFor(detailPeriod)
                        }.collectAsStateWithLifecycle(MonthDetailsReport())
                        incomeDetailReport to CategoryTrendReport(
                            endMonth = when (detailPeriod) {
                                is StatisticsPeriod.Month -> detailPeriod.yearMonth
                                is StatisticsPeriod.Year -> YearMonth.of(detailPeriod.year, 12)
                            },
                            rootCategoryId = rootCategoryId,
                            loaded = true,
                            period = detailPeriod,
                        )
                    }
                    var selectedSubcategoryId by rememberStatisticsSubcategory(direction, rootCategoryId, detailPeriod)
                    val batchSelection = rememberLongBatchSelectionState(route)
                    var visibleEntries by remember(route) { mutableStateOf<List<LedgerEntrySummary>>(emptyList()) }
                    val visibleEntriesLoaded = report.period == detailPeriod && (report.value != null || report.error != null)
                    val visibleEntryKeys = remember(visibleEntries) {
                        visibleEntries.mapTo(HashSet()) { it.transaction.id }
                    }
                    BindBatchSelectionKeys(batchSelection, visibleEntryKeys, loaded = visibleEntriesLoaded)
                    PageBackHandler(route, batchSelection.active) { batchSelection.exit() }
                    SecondaryPage(
                        title = if (batchSelection.active) {
                            batchSelectionTitle(batchSelection.selectedKeys.size)
                        } else if (direction == "EXPENSE") {
                            "分类支出"
                        } else {
                            "分类收入"
                        },
                        onBack = { popBack() },
                        navigationIcon = if (batchSelection.active) {
                            { BatchExitIconButton(onExit = { batchSelection.exit() }, enabled = !busy) }
                        } else null,
                        actions = {
                            if (batchSelection.active) {
                                val allSelected = visibleEntries.isNotEmpty() &&
                                    visibleEntries.all { it.transaction.id in batchSelection.selectedKeys }
                                BatchSelectAllIconButton(
                                    allSelected = allSelected,
                                    enabled = !busy && visibleEntries.isNotEmpty(),
                                    onToggleSelectAll = {
                                        batchSelection.toggleSelectAll(visibleEntries.map { it.transaction.id })
                                    },
                                )
                            } else {
                                StatisticsAiAction(
                                    scope = detailPeriod.toAiStatsScope(
                                        direction = direction,
                                        categoryId = selectedSubcategoryId ?: rootCategoryId ?: AI_STATS_UNCLASSIFIED_CATEGORY_ID,
                                        categoryExact = selectedSubcategoryId != null,
                                    ),
                                    enabled = !busy,
                                )
                            }
                        },
                        floatingToolbar = {
                            val selectedTxs = remember(visibleEntries, batchSelection.selectedKeys, batchSelection.active) {
                                if (!batchSelection.active) emptyList()
                                else visibleEntries
                                    .filter { it.transaction.id in batchSelection.selectedKeys }
                                    .map { it.transaction }
                            }
                            TransactionBatchHost(
                                visible = batchSelection.active,
                                selectedTransactions = selectedTxs,
                                state = state,
                                model = model,
                                busy = busy,
                                onExitSelection = { batchSelection.exit() },
                                onShowMessage = showMessage,
                                onShowUndo = showUndo,
                            )
                        },
                    ) {
                        StatisticsCategoryDetailScreen(
                            direction = direction,
                            rootCategoryId = rootCategoryId,
                            period = detailPeriod,
                            report = report,
                            trendReport = trendReport,
                            state = state,
                            onPeriod = { detailPeriodKey = it.routeKey },
                            onOpenTransaction = { txId -> navigateTo(CountRoute.TransactionDetail(txId)) },
                            selectedSubcategoryId = selectedSubcategoryId,
                            onSubcategorySelected = { selectedSubcategoryId = it },
                            selectionMode = batchSelection.active,
                            selectedIds = batchSelection.selectedKeys,
                            onToggleSelection = { batchSelection.toggle(it) },
                            onLongPressTransaction = { if (!busy) batchSelection.enter(it) },
                            onEntriesChange = { visibleEntries = it },
                        )
                    }
                }
                entry<CountRoute.StatisticsTrend>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) { route ->
                    val kind = route.kind
                    val initialPeriodKey = StatisticsPeriod.parseOrNull(route.period)?.routeKey ?: statisticsPeriod.routeKey
                    var detailPeriodKey by rememberSaveable(kind, initialPeriodKey) { mutableStateOf(initialPeriodKey) }
                    val detailPeriod = StatisticsPeriod.parseOrNull(detailPeriodKey) ?: statisticsPeriod
                    val report by remember(detailPeriod) { model.periodTrendFor(detailPeriod) }
                        .collectAsStateWithLifecycle(StatisticsSixMonthTrendReport())
                    val title = when (kind) {
                        "INCOME" -> if (detailPeriod.isYear) "全年逐月收入" else "逐月收入"
                        "SURPLUS" -> if (detailPeriod.isYear) "全年逐月收支" else "逐月收支"
                        else -> if (detailPeriod.isYear) "全年逐月支出" else "逐月支出"
                    }
                    val direction = when (kind) {
                        "SURPLUS" -> null
                        "INCOME" -> "INCOME"
                        else -> "EXPENSE"
                    }
                    SecondaryPage(
                        title = title,
                        onBack = { popBack() },
                        actions = {
                            StatisticsAiAction(
                                detailPeriod.toAiStatsScope(direction = direction, trend = true),
                                enabled = !busy,
                            )
                        },
                    ) {
                        if (direction == null) {
                            StatisticsSurplusTrendDetailScreen(
                                period = detailPeriod,
                                report = report,
                                state = state,
                                onPeriod = { detailPeriodKey = it.routeKey },
                            )
                        } else {
                            StatisticsMonthlyTrendDetailScreen(
                                direction = direction,
                                period = detailPeriod,
                                report = report,
                                state = state,
                                onPeriod = { detailPeriodKey = it.routeKey },
                                onOpenMonthDetail = { targetMonth ->
                                    navigateTo(CountRoute.StatisticsMonthly(direction, targetMonth.toString()))
                                },
                            )
                        }
                    }
                }
                entry<CountRoute.Budgets>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) {
                    SecondaryPage("预算管理", onBack = { popBack() }, actions = {
                        CountInfoIcon("预算进度", topBar = true, text = "首页进度条的填色表示已用预算，竖线表示截至今天已过去的预算周期比例。待结算支出暂不占用预算。")
                        CountGlassIconButton(onClick = { navigateTo(CountRoute.BudgetEdit()) }, enabled = !busy && budgetPeriods.error == null) {
                            Icon(MiuixIcons.Symbol.Add.toImageVector(), contentDescription = "新增预算", modifier = Modifier.size(28.dp))
                        }
                    }) {
                        BudgetManagement(
                            plans = budgetPlans,
                            periods = budgetPeriods,
                            progress = budgetProgress,
                            today = budgetToday,
                            state = state,
                            busy = busy,
                            onEdit = { navigateTo(CountRoute.BudgetEdit(it.id)) },
                            onArchive = { plan, archived ->
                                val wasPinned = state.pinnedHomeBudgetId == plan.id
                                model.archiveBudget(plan, archived) {
                                    if (archived) {
                                        showUndo("已归档预算「${plan.name}」") {
                                            model.restoreArchivedBudget(plan.copy(archived = true), restoreHomePin = wasPinned)
                                        }
                                    } else {
                                        showMessage("已恢复预算「${plan.name}」")
                                    }
                                }
                            },
                            onTogglePin = { model.togglePinnedHomeBudget(it.id) },
                        )
                    }
                }
                entry<CountRoute.BudgetEdit>(swipeDismiss = swipeBackDirection) { route ->
                    val original = route.id?.let { id -> budgetPlans.firstOrNull { it.id == id } }
                    SecondaryPage(if (route.id == null) "新增预算" else "编辑预算", onBack = { popBack(route) }) {
                        when {
                            route.id != null && original == null ->
                                EmptyMessage("预算不存在", "请返回预算管理后重试。", topPadding = countTopPadding())
                            original?.archived == true ->
                                EmptyMessage("预算已归档", "请先在预算管理中恢复后再编辑。", topPadding = countTopPadding())
                            else ->
                                BudgetEditor(original, budgetPeriods, budgetToday, state, busy, model) { popBack(route) }
                        }
                    }
                }
                entry<CountRoute.Settings>(swipeDismiss = swipeBackDirection) {
                    val billLocationSettings by model.billLocationSettings.collectAsStateWithLifecycle(emptySet())
                    val context = LocalContext.current
                    val themePrefs = remember(context) { ThemePrefs.shared(context) }
                    val themePreference by themePrefs.preference.collectAsStateWithLifecycle()
                    val colorModes = remember { ThemeColorMode.entries }
                    val colorModeLabels = remember { colorModes.map { it.label } }
                    val supportsMonet = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    val versionName = remember(context) {
                        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
                    }
                    SecondaryPage(title = "设置", onBack = { popBack() }) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(
                            top = countTopPadding() + CountUiDefaults.PagePadding,
                            bottom = countBottomPadding() + CountUiDefaults.PagePadding,
                        )) {
                            SmallTitle("通用")
                            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.PagePadding), insideMargin = PaddingValues(0.dp)) {
                                val homeCounts = dev.count.ledger.data.FoundationRepository.homeBillCounts
                                GlassDropdownPreference(
                                    backdrop = LocalCountBackdrop.current,
                                    title = "首页显示条数",
                                    items = homeCounts.map { "$it 笔" },
                                    selectedIndex = homeCounts.indexOf(state.homeBillCount).coerceAtLeast(0),
                                    onSelectedIndexChange = { index ->
                                        model.setHomeBillCount(homeCounts[index])
                                    },
                                    insideMargin = CountUiDefaults.RowPadding,
                                    modifier = Modifier.testTag("设置-首页显示条数"),
                                )
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                SwitchPreference(
                                    title = "首页显示预算",
                                    summary = "有生效预算时在首页概览展示进度",
                                    checked = state.showHomeBudget,
                                    enabled = !busy,
                                    insideMargin = CountUiDefaults.RowPadding,
                                    modifier = Modifier.testTag("设置-首页显示预算"),
                                    onCheckedChange = { enabled ->
                                        model.setShowHomeBudget(enabled)
                                    },
                                )
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                BillLocationSettings(model, billLocationSettings, busy)
                            }
                            SmallTitle("外观")
                            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.PagePadding), insideMargin = PaddingValues(0.dp)) {
                                GlassDropdownPreference(
                                    backdrop = LocalCountBackdrop.current,
                                    title = "颜色模式",
                                    items = colorModeLabels,
                                    selectedIndex = colorModes.indexOf(themePreference.colorMode).coerceAtLeast(0),
                                    onSelectedIndexChange = { index ->
                                        themePrefs.setColorMode(colorModes[index])
                                    },
                                    insideMargin = CountUiDefaults.RowPadding,
                                    modifier = Modifier.testTag("设置-颜色模式"),
                                )
                                if (supportsMonet) {
                                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                    SwitchPreference(
                                        title = "Monet 动态取色",
                                        checked = themePreference.monetEnabled,
                                        insideMargin = CountUiDefaults.RowPadding,
                                        modifier = Modifier.testTag("设置-Monet动态取色"),
                                        onCheckedChange = { enabled ->
                                            themePrefs.setMonetEnabled(enabled)
                                        },
                                    )
                                }
                            }
                            SmallTitle("账本")
                            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.PagePadding), insideMargin = PaddingValues(0.dp)) {
                                ArrowPreference(insideMargin = CountUiDefaults.RowPadding, title = "分类管理", summary = "整理收入与支出分类", onClick = { navigateTo(CountRoute.Categories) })
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                ArrowPreference(insideMargin = CountUiDefaults.RowPadding, title = "预算管理",
                                    summary = "设置月度或分类支出预算",
                                    onClick = { navigateTo(CountRoute.Budgets) })
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                ArrowPreference(insideMargin = CountUiDefaults.RowPadding, title = "周期记账",
                                    summary = "管理每周或每月的固定收支和转账",
                                    onClick = { navigateTo(CountRoute.Recurring) })
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                ArrowPreference(insideMargin = CountUiDefaults.RowPadding, title = "记账习惯",
                                    summary = "自动匹配常用分类与账户",
                                    onClick = { navigateTo(CountRoute.AutomationMemory) })
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                ArrowPreference(insideMargin = CountUiDefaults.RowPadding, title = "回收站", summary = "查看和恢复已删除账单",
                                    onClick = { navigateTo(CountRoute.Trash) })
                            }
                            SmallTitle("自动记账与数据")
                            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.PagePadding), insideMargin = PaddingValues(0.dp)) {
                                ArrowPreference(
                                    insideMargin = CountUiDefaults.RowPadding,
                                    title = "自动记账",
                                    summary = when {
                                        !state.automationMasterEnabled -> "未开启"
                                        state.selectedAutomationPlatforms.isEmpty() -> "还需选择平台"
                                        !accessibility.connected -> accessibility.title
                                        else -> "已开启 · ${state.selectedAutomationPlatforms.size} 个平台"
                                    },
                                    modifier = Modifier.testTag("设置-自动记账"),
                                    onClick = { navigateTo(CountRoute.AutomationSettings) },
                                )
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                ArrowPreference(
                                    insideMargin = CountUiDefaults.RowPadding,
                                    title = "AI 助手",
                                    summary = "模型服务、智能记账与用量",
                                    modifier = Modifier.testTag("设置-AI助手"),
                                    onClick = { navigateTo(CountRoute.AiSettings) },
                                )
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                ArrowPreference(
                                    insideMargin = CountUiDefaults.RowPadding,
                                    title = "备份与恢复",
                                    summary = "本地加密备份与自动备份",
                                    modifier = Modifier.testTag("设置-备份与恢复"),
                                    onClick = { navigateTo(CountRoute.Backup) },
                                )
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                ArrowPreference(
                                    insideMargin = CountUiDefaults.RowPadding,
                                    title = "导入与导出",
                                    summary = "XLSX 导出与微信/支付宝导入",
                                    modifier = Modifier.testTag("设置-导入与导出"),
                                    onClick = { navigateTo(CountRoute.ImportExport) },
                                )
                            }
                            SmallTitle("关于")
                            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.PagePadding), insideMargin = PaddingValues(0.dp)) {
                                ArrowPreference(
                                    insideMargin = CountUiDefaults.RowPadding,
                                    title = "关于",
                                    summary = versionName,
                                    modifier = Modifier.testTag("设置-关于"),
                                    onClick = { navigateTo(CountRoute.About) },
                                )
                            }
                        }
                    }
                }

                entry<CountRoute.About>(swipeDismiss = swipeBackDirection) {
                    AboutScreen(
                        onBack = { popBack() },
                        onOpenLicenses = { navigateTo(CountRoute.Licenses) },
                        onShowMessage = showMessage,
                    )
                }

                entry<CountRoute.Licenses>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) {
                    LicensesScreen(
                        onBack = { popBack() },
                        onShowMessage = showMessage,
                    )
                }

                entry<CountRoute.Trash>(swipeDismiss = swipeBackDirection) {
                    val trash by model.trash.collectAsStateWithLifecycle()
                    val trashSelection = rememberLongBatchSelectionState()
                    val trashKeys = remember(trash) { trash.mapTo(HashSet()) { it.transaction.id } }
                    BindBatchSelectionKeys(trashSelection, trashKeys)
                    PageBackHandler(CountRoute.Trash, trashSelection.active) { trashSelection.exit() }
                    SecondaryPage(
                        title = if (trashSelection.active) {
                            batchSelectionTitle(trashSelection.selectedKeys.size)
                        } else {
                            "回收站"
                        },
                        onBack = { popBack() },
                        navigationIcon = if (trashSelection.active) {
                            { BatchExitIconButton(onExit = { trashSelection.exit() }, enabled = !busy) }
                        } else null,
                        actions = {
                            if (trashSelection.active) {
                                val allSelected = trash.isNotEmpty() &&
                                    trash.all { it.transaction.id in trashSelection.selectedKeys }
                                BatchSelectAllIconButton(
                                    allSelected = allSelected,
                                    enabled = !busy && trash.isNotEmpty(),
                                    onToggleSelectAll = {
                                        trashSelection.toggleSelectAll(trash.map { it.transaction.id })
                                    },
                                )
                            }
                        },
                        floatingToolbar = {
                            val selectedEntries = remember(trash, trashSelection.selectedKeys, trashSelection.active) {
                                if (!trashSelection.active) emptyList()
                                else trash.filter { it.transaction.id in trashSelection.selectedKeys }
                            }
                            TrashBatchHost(
                                visible = trashSelection.active,
                                selectedEntries = selectedEntries,
                                state = state,
                                model = model,
                                busy = busy,
                                onExitSelection = { trashSelection.exit() },
                                onShowMessage = showMessage,
                            )
                        },
                    ) {
                        TrashPage(
                            trash = trash,
                            state = state,
                            model = model,
                            busy = busy,
                            selectionMode = trashSelection.active,
                            selectedIds = trashSelection.selectedKeys,
                            onToggleSelection = { trashSelection.toggle(it) },
                            onLongPressTransaction = { if (!busy) trashSelection.enter(it) },
                            onShowMessage = showMessage,
                        )
                    }
                }
                entry<CountRoute.AiChat>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) { route ->
                    AiChatPage((appContext as LedgerApplication).ai, model.repository, route.scope,
                        onBack = { popBack(route) },
                        open = { navigateTo(CountRoute.TransactionDetail(it)) },
                        review = { navigateTo(CountRoute.AiReview(transactionId = it)) })
                }
                entry<CountRoute.CategoryAudit>(swipeDismiss = swipeBackDirection) {
                    SecondaryPage(title = "分类体系优化", onBack = { popBack() }) {
                        CategoryAuditRoute(appContext as LedgerApplication, model.repository, showMessage,
                            { item, direction -> navigateTo(CountRoute.CategoryEdit(item?.id, direction)) },
                            { navigateTo(if (aiAvailable) CountRoute.AiReview(transactionId = it) else CountRoute.TransactionDetail(it)) })
                    }
                }
                entry<CountRoute.AiReview>(swipeDismiss = swipeBackDirection) { route ->
                    val review = remember(route, model) { model.reviewModel(appContext as LedgerApplication, route) }
                    DisposableEffect(review) { onDispose { review.pause() } }
                    SecondaryPage(title = "整理历史账单", onBack = { popBack() }) {
                        AiReviewPage(review, onTask = { navigateTo(CountRoute.AiReview(taskKey = it)) },
                            onBill = { navigateTo(CountRoute.TransactionDetail(it)) }, showMessage = showMessage)
                    }
                }
                entry<CountRoute.AiSettings>(swipeDismiss = swipeBackDirection) {
                    SecondaryPage(title = "AI 助手", onBack = { popBack() }) {
                        AiSettingsRoute(showMessage, { navigateTo(CountRoute.CategoryAudit) }) { navigateTo(CountRoute.AiReview()) }
                    }
                }
                entry<CountRoute.AutomationSettings>(swipeDismiss = swipeBackDirection) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    val classificationRules by model.classificationRules.collectAsStateWithLifecycle()
                    val categoryAccountPrefs by model.categoryAccountPreferenceList.collectAsStateWithLifecycle()
                    SecondaryPage(title = "自动记账", onBack = { popBack() }) {
                        AutomationSettingsPage(
                            accessibility = accessibility,
                            state = state,
                            busy = busy,
                            pendingDraftCount = pendingAutomationDrafts.size,
                            memoryRuleCount = classificationRules.size,
                            categoryAccountPrefCount = categoryAccountPrefs.size,
                            onToggleMaster = { model.setAutomationMasterEnabled(it) },
                            onTogglePlatform = { platform, enabled ->
                                model.setPlatformAutoRecordEnabled(platform, enabled)
                            },
                            onToggleHistoryDetail = { model.setWeChatHistoryDetailEnabled(it) },
                            onSelectAlertMode = { model.setAutomationAlertMode(it) },
                            onToggleAutoChannelTag = { model.setAutoChannelTagEnabled(it) },
                            onOpenMemoryRules = { navigateTo(CountRoute.AutomationMemory) },
                            onOpenDrafts = { navigateTo(CountRoute.AutomationDrafts) },
                            onSimulateHistoryDetail = {
                                model.debugSimulateHistoryDetail { result ->
                                    val appContext = context.applicationContext
                                    val repository = (appContext as? LedgerApplication)?.repository ?: return@debugSimulateHistoryDetail
                                    when (result) {
                                        is IngestResult.CreatedDraft -> scope.launch {
                                            AutomationAlertDispatcher.showOrUpdateDraft(
                                                context = appContext,
                                                repository = repository,
                                                alert = result.toAlert(),
                                                isUpdate = false,
                                            )
                                        }
                                        is IngestResult.MergedDuplicate -> result.updatedAlert?.let { updated ->
                                            scope.launch {
                                                AutomationAlertDispatcher.showOrUpdateDraft(
                                                    context = appContext,
                                                    repository = repository,
                                                    alert = updated,
                                                    isUpdate = true,
                                                )
                                            }
                                        }
                                        is IngestResult.Ignored -> Unit
                                    }
                                }
                            },
                        )
                    }
                }
                entry<CountRoute.Recurring>(swipeDismiss = swipeBackDirection) {
                    RecurringPage(state, model, busy, { popBack() }, { occurrence ->
                        navigateTo(CountRoute.RecurringReview(occurrence.ruleId, occurrence.plannedDay))
                    }) {
                        navigateTo(CountRoute.RecurringEdit(it?.id, it?.revision ?: 0))
                    }
                }
                entry<CountRoute.RecurringReview>(swipeDismiss = swipeBackDirection) { route ->
                    RecurringReviewPage(route, state, model, busy) { popBack(route) }
                }
                entry<CountRoute.RecurringEdit>(swipeDismiss = swipeBackDirection) { route ->
                    RecurringEditor(route, state, model, busy) { popBack(route) }
                }
                entry<CountRoute.AutomationMemory>(swipeDismiss = swipeBackDirection) {
                    MemoryRulesRoute(
                        state = state,
                        model = model,
                        busy = busy,
                        onBack = { popBack() },
                        onShowMessage = showMessage,
                        onShowUndo = showUndo,
                    )
                }
                entry<CountRoute.AutomationDrafts>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) {
                    val context = LocalContext.current
                    val app = remember(context) { context.applicationContext as? LedgerApplication }
                    val activeLedgerId = currentLedgerInstanceId.takeIf { it.isNotBlank() } ?: app?.currentLedgerInstanceId
                    val draftSelection = rememberStringBatchSelectionState()
                    val draftKeys = remember(pendingAutomationDrafts) { pendingAutomationDrafts.mapTo(HashSet()) { it.id } }
                    BindBatchSelectionKeys(draftSelection, draftKeys)
                    PageBackHandler(CountRoute.AutomationDrafts, draftSelection.active) { draftSelection.exit() }
                    SecondaryPage(
                        title = if (draftSelection.active) {
                            batchSelectionTitle(draftSelection.selectedKeys.size, emptyLabel = "选择草稿")
                        } else {
                            "待确认草稿"
                        },
                        onBack = { popBack() },
                        navigationIcon = if (draftSelection.active) {
                            { BatchExitIconButton(onExit = { draftSelection.exit() }, enabled = !busy) }
                        } else null,
                        actions = {
                            if (draftSelection.active) {
                                val allSelected = pendingAutomationDrafts.isNotEmpty() &&
                                    pendingAutomationDrafts.all { it.id in draftSelection.selectedKeys }
                                BatchSelectAllIconButton(
                                    allSelected = allSelected,
                                    enabled = !busy && pendingAutomationDrafts.isNotEmpty(),
                                    onToggleSelectAll = {
                                        draftSelection.toggleSelectAll(pendingAutomationDrafts.map { it.id })
                                    },
                                )
                            }
                        },
                        floatingToolbar = {
                            val selectedDrafts = remember(pendingAutomationDrafts, draftSelection.selectedKeys, draftSelection.active) {
                                if (!draftSelection.active) emptyList()
                                else pendingAutomationDrafts.filter { it.id in draftSelection.selectedKeys }
                            }
                            DraftBatchHost(
                                visible = draftSelection.active,
                                selectedDrafts = selectedDrafts,
                                model = model,
                                busy = busy,
                                activeLedgerId = activeLedgerId,
                                onExitSelection = { draftSelection.exit() },
                                onShowMessage = showMessage,
                            )
                        },
                    ) {
                        AutomationDraftsPage(
                            drafts = pendingAutomationDrafts,
                            state = state,
                            busy = busy,
                            onOpenDraft = { taskId -> navigateTo(CountRoute.AutomationDraft(taskId)) },
                            onDismissDraft = { task ->
                                model.dismissAutomationDraft(task.id, task.version) {
                                    AutomationAlertDispatcher.dismissForTask(
                                        context.applicationContext,
                                        task.id,
                                        activeLedgerId,
                                    )
                                }
                            },
                            onResolveSameDraft = { task ->
                                model.resolveSuspectedDuplicateDraft(task.id) {
                                    AutomationAlertDispatcher.dismissForTask(
                                        context.applicationContext,
                                        task.id,
                                        activeLedgerId,
                                    )
                                    showMessage("已绑定单号并归并为同一笔")
                                }
                            },
                            selectionMode = draftSelection.active,
                            selectedIds = draftSelection.selectedKeys,
                            onToggleSelection = { draftSelection.toggle(it) },
                            onLongPressDraft = { if (!busy) draftSelection.enter(it) },
                        )
                    }
                }
                entry<CountRoute.AutomationDraft>(transition = NavTransitions.Expansion, swipeDismiss = NavSwipeDirection.None) { route ->
                    val context = LocalContext.current
                    val app = remember(context) { context.applicationContext as? LedgerApplication }
                    val activeLedgerId = currentLedgerInstanceId.takeIf { it.isNotBlank() } ?: app?.currentLedgerInstanceId
                    val taskId = route.taskId
                    var task by remember(taskId) { mutableStateOf<dev.count.ledger.data.RecognitionTask?>(null) }
                    var taskLoaded by remember(taskId) { mutableStateOf(false) }
                    LaunchedEffect(taskId) {
                        AutomationAlertDispatcher.dismissForTask(
                            context.applicationContext,
                            taskId,
                            activeLedgerId,
                        )
                        model.observeAutomationDraft(taskId).collect {
                            task = it
                            taskLoaded = true
                        }
                    }
                    val draftReader = remember(taskId) { mutableStateOf<(() -> AutomationDraftPayload)?>(null) }
                    var finishedAction by remember(taskId) { mutableStateOf(false) }
                    var confirmDismiss by remember(taskId) { mutableStateOf(false) }
                    val stashAndBack: () -> Unit = {
                        if (!finishedAction) {
                            finishedAction = true
                            val currentTask = task
                            val editedPayload = draftReader.value?.invoke()
                            scope.launch {
                                val canLeave = if (currentTask != null && currentTask.state == "NEEDS_REVIEW" && editedPayload != null) {
                                    val baseline = AutomationDraftPayload.fromJsonOrNull(currentTask.parsedJson, currentTask.extractedText)
                                    if (editedPayload != baseline) {
                                        model.saveAutomationDraftEdits(currentTask.id, currentTask.version, editedPayload)
                                    } else {
                                        true
                                    }
                                } else {
                                    true
                                }
                                if (canLeave) {
                                    popBack(route)
                                } else {
                                    finishedAction = false
                                }
                            }
                        }
                    }
                    PageBackHandler(route, !confirmDismiss, stashAndBack)
                    SecondaryPage(
                        title = "核对草稿",
                        recordingSnackbar = true,
                        onBack = stashAndBack,
                        actions = {
                            if (task?.state == "NEEDS_REVIEW") {
                                CountGlassMenu(
                                    enabled = !busy,
                                    entry = DropdownEntry(
                                        items = listOf(
                                            DropdownItem(text = "忽略草稿", onClick = { confirmDismiss = true }),
                                        ),
                                    ),
                                ) {
                                    Icon(MiuixIcons.Symbol.More.toImageVector(), contentDescription = "草稿操作", modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize))
                                }
                            }
                        },
                    ) {
                        val currentTask = task
                        if (!taskLoaded) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        } else if (currentTask == null || currentTask.state != "NEEDS_REVIEW") {
                            EmptyMessage(
                                title = if (currentTask == null) "草稿不存在" else "草稿已处理",
                                message = "请返回待确认草稿列表查看。",
                                topPadding = countTopPadding(),
                            )
                        } else {
                            val initialType = remember(currentTask.id) {
                                val parsedType = AutomationDraftPayload.fromJsonOrNull(currentTask.parsedJson, currentTask.extractedText)?.transactionType
                                when {
                                    parsedType == dev.count.ledger.automation.WeChatPaymentParser.TX_TYPE_INCOME -> "INCOME"
                                    parsedType == AutomationDraftPayload.TX_TYPE_TRANSFER -> "TRANSFER"
                                    AutomationDraftPayload.isReceiptType(parsedType) -> "RECEIPT"
                                    else -> dev.count.ledger.automation.WeChatPaymentParser.TX_TYPE_EXPENSE
                                }
                            }
                            var draftType by rememberSaveable(taskId) { mutableStateOf<String?>(null) }
                            val effectiveType = draftType ?: initialType
                            ExpenseEditor(
                                state = state,
                                model = model,
                                busy = busy,
                                type = effectiveType,
                                onTypeChange = { next ->
                                    if (next in setOf("EXPENSE", "INCOME", "TRANSFER", "RECEIPT")) draftType = next
                                },
                                done = {
                                    finishedAction = true
                                    AutomationAlertDispatcher.dismissForTask(
                                        context.applicationContext,
                                        taskId,
                                        activeLedgerId,
                                    )
                                    popBack(route)
                                    scope.launch { snackbar.showSnackbar("已确认入账") }
                                },
                                automationDraft = currentTask,
                                registerDraftReader = { draftReader.value = it },
                                onResolveSameDraft = {
                                    model.resolveSuspectedDuplicateDraft(currentTask.id) {
                                        finishedAction = true
                                        AutomationAlertDispatcher.dismissForTask(
                                            context.applicationContext,
                                            currentTask.id,
                                            activeLedgerId,
                                        )
                                        popBack(route)
                                        showMessage("已绑定单号并归并为同一笔")
                                    }
                                },
                            )
                        }
                    }
                    CountGlassDialog(
                        show = confirmDismiss,
                        title = "忽略自动记账草稿",
                        summary = "忽略后该草稿不会记入正式账本；若后续再次打开该笔交易或账单详情，仍会重新识别。",
                        onDismissRequest = { confirmDismiss = false },
                    ) {
                        Row(horizontalArrangement = Arrangement.SpaceBetween) {
                            CountDialogButton(
                                text = "取消",
                                onClick = { confirmDismiss = false },
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(20.dp))
                            CountDialogButton(
                                text = "确认忽略",
                                onClick = {
                                    confirmDismiss = false
                                    task?.let { currentTask ->
                                        model.dismissAutomationDraft(currentTask.id, currentTask.version) {
                                            finishedAction = true
                                            AutomationAlertDispatcher.dismissForTask(
                                                context.applicationContext,
                                                currentTask.id,
                                                activeLedgerId,
                                            )
                                            popBack(route)
                                        }
                                    }
                                },
                                enabled = !busy,
                                role = GlassDialogButtonRole.Destructive,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }


                entry<CountRoute.AccountEdit>(swipeDismiss = swipeBackDirection) { route ->
                    val leaveAccountEdit = {
                        pendingQuickAccountSlot = null
                        popBack(route)
                    }
                    SecondaryPage(title = if (route.id == null) "添加账户" else "编辑账户", onBack = leaveAccountEdit) {
                        val id = route.id
                        val original = state.accounts.firstOrNull { it.id == id }
                        if (id != null && original == null) EmptyMessage("账户不存在", "请返回账户列表后重试。", topPadding = countTopPadding())
                        else AccountEditor(
                            original = original,
                            state = state,
                            model = model,
                            busy = busy,
                            onShowMessage = showMessage,
                            onShowUndo = showUndo,
                            onBack = leaveAccountEdit,
                            onSavedId = { newId ->
                                pendingQuickAccountSlot?.let { slot ->
                                    createdQuickAccount = "$slot:$newId"
                                }
                            },
                        )
                    }
                }
                entry<CountRoute.AccountEntries>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) { route ->
                    val id = route.id
                    val account = state.accounts.firstOrNull { it.id == id }
                    val historyState = if (account != null) {
                        remember(account.id) { model.accountHistory(account.id) }.collectAsStateWithLifecycle()
                    } else null
                    val limitState = if (account != null) {
                        remember(account.id) { model.historyLimit(account.id) }.collectAsStateWithLifecycle()
                    } else null
                    val history = historyState?.value
                    val limit = limitState?.value ?: 50
                    val entries = remember(history) { history?.entries.orEmpty().map { it.summary } }
                    val visibleEntries = remember(entries, limit) { entries.take(limit) }
                    val batchSelection = rememberLongBatchSelectionState(account?.id)
                    val accountEntryKeys = remember(visibleEntries) { visibleEntries.mapTo(HashSet()) { it.transaction.id } }
                    BindBatchSelectionKeys(batchSelection, accountEntryKeys, loaded = history?.loaded == true)
                    PageBackHandler(route, batchSelection.active) { batchSelection.exit() }
                    val accountTitle = if (account == null) {
                        "账户明细"
                    } else {
                        val windowWidth = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
                        val density = androidx.compose.ui.platform.LocalDensity.current
                        val textMeasurer = androidx.compose.ui.text.rememberTextMeasurer()
                        val titleStyle = MiuixTheme.textStyles.title3
                        val maxTitleWidthPx = with(density) {
                            (windowWidth.toDp() - 148.dp).coerceAtLeast(100.dp).toPx()
                        }
                        remember(account.name, account.accountType, maxTitleWidthPx, titleStyle) {
                            BankCardTailNameHelper.ellipsizeMiddleAccountName(
                                rawName = account.name,
                                accountType = account.accountType,
                                maxWidthPx = maxTitleWidthPx,
                            ) { candidate ->
                                textMeasurer.measure(candidate, titleStyle).size.width.toFloat()
                            }
                        }
                    }
                    SecondaryPage(
                        title = if (batchSelection.active) {
                            batchSelectionTitle(batchSelection.selectedKeys.size)
                        } else {
                            accountTitle
                        },
                        onBack = { popBack(route) },
                        navigationIcon = if (batchSelection.active) {
                            { BatchExitIconButton(onExit = { batchSelection.exit() }, enabled = !busy) }
                        } else null,
                        actions = {
                            if (batchSelection.active) {
                                val allSelected = visibleEntries.isNotEmpty() &&
                                    visibleEntries.all { it.transaction.id in batchSelection.selectedKeys }
                                BatchSelectAllIconButton(
                                    allSelected = allSelected,
                                    enabled = !busy && visibleEntries.isNotEmpty(),
                                    onToggleSelectAll = {
                                        batchSelection.toggleSelectAll(visibleEntries.map { it.transaction.id })
                                    },
                                )
                            } else if (account != null) {
                                CountGlassIconButton(onClick = { navigateTo(CountRoute.AccountEdit(account.id)) }, enabled = !busy) {
                                    Icon(MiuixIcons.Symbol.Edit.toImageVector(), contentDescription = "编辑账户", modifier = Modifier.size(28.dp))
                                }
                            }
                        },
                        floatingToolbar = {
                            val selectedTxs = remember(visibleEntries, batchSelection.selectedKeys, batchSelection.active) {
                                if (!batchSelection.active) emptyList()
                                else visibleEntries
                                    .filter { it.transaction.id in batchSelection.selectedKeys }
                                    .map { it.transaction }
                            }
                            TransactionBatchHost(
                                visible = batchSelection.active,
                                selectedTransactions = selectedTxs,
                                state = state,
                                model = model,
                                busy = busy,
                                onExitSelection = { batchSelection.exit() },
                                onShowMessage = showMessage,
                                onShowUndo = showUndo,
                            )
                        },
                    ) {
                        if (account == null || history == null) EmptyMessage("账户不存在", "请返回账户列表后重试。", topPadding = countTopPadding())
                        else {
                            TransactionsPage(
                                transactions = entries,
                                limit = limit,
                                account = account,
                                state = state,
                                scrollPosition = model.historyScroll(account.id),
                                saveScroll = { index, offset -> model.saveHistoryScroll(account.id, index, offset) },
                                loadMore = { model.loadMoreHistory(account.id) },
                                openDetail = { navigateTo(CountRoute.TransactionDetail(it)) },
                                balanceAfter = history.entries.associate { it.summary.transaction.id to it.balanceAfter },
                                returnedExpenses = returnedExpenses,
                                incomeContributions = incomeContributions,
                                today = budgetToday,
                                historyError = history.error,
                                selectionMode = batchSelection.active,
                                selectedIds = batchSelection.selectedKeys,
                                onToggleSelection = { batchSelection.toggle(it) },
                                onLongPressTransaction = { if (!busy) batchSelection.enter(it) },
                                expansionSource = true,
                            )
                        }
                    }
                }
                entry<CountRoute.ExpenseNew>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) { route ->
                    var transactionType by rememberSaveable { mutableStateOf("EXPENSE") }
                    val initialDate = route.date?.let { raw ->
                        runCatching { LocalDate.parse(raw) }.getOrNull()
                    }
                    SecondaryPage(title = "记一笔", recordingSnackbar = true, onBack = { popBack(route) }, actions = {
                        CountGlassMenu(enabled = !busy, entry = DropdownEntry(items = listOf(
                            DropdownItem(text = "余额调整", onClick = { navigateTo(CountRoute.AdjustmentNew) })
                        ))) {
                            Icon(MiuixIcons.Symbol.More.toImageVector(), contentDescription = "记账操作", modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize))
                        }
                    }) {
                        ExpenseEditor(
                            state = state,
                            model = model,
                            busy = busy,
                            type = transactionType,
                            onTypeChange = { transactionType = it },
                            done = { popBack(route); showMessage("已保存") },
                            initialDate = initialDate,
                        )
                    }
                }
                entry<CountRoute.AdjustmentNew>(swipeDismiss = swipeBackDirection) { route ->
                    SecondaryPage(title = "余额调整", recordingSnackbar = true, onBack = { popBack(route) }) {
                        ExpenseEditor(state, model, busy, "ADJUSTMENT", {}, done = {
                            if (backStack.lastOrNull() == route) {
                                while (backStack.size > 1 && backStack.last() !is CountRoute.ExpenseNew) {
                                    backStack.removeAt(backStack.lastIndex)
                                }
                                if (backStack.lastOrNull() is CountRoute.ExpenseNew) {
                                    popBack()
                                }
                                showMessage("已保存")
                            }
                        })
                    }
                }
                entry<CountRoute.Calendar>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) {
                    var monthRaw by rememberSaveable(CountRoute.Calendar) {
                        mutableStateOf(YearMonth.from(budgetToday).toString())
                    }
                    var selectedDateRaw by rememberSaveable(CountRoute.Calendar) {
                        mutableStateOf(budgetToday.toString())
                    }
                    var displayModeName by rememberSaveable(CountRoute.Calendar) {
                        mutableStateOf(CalendarDisplayMode.BOTH.name)
                    }
                    var sortOrderName by rememberSaveable(CountRoute.Calendar) {
                        mutableStateOf(CalendarDaySortOrder.TIME_DESC.name)
                    }
                    var showCalendarFilter by rememberSaveable(CountRoute.Calendar) { mutableStateOf(false) }

                    val month = remember(monthRaw) { YearMonth.parse(monthRaw) }
                    val selectedDate = remember(selectedDateRaw) { LocalDate.parse(selectedDateRaw) }
                    val displayMode = remember(displayModeName) { CalendarDisplayMode.valueOf(displayModeName) }
                    val sortOrder = remember(sortOrderName) { CalendarDaySortOrder.valueOf(sortOrderName) }
                    val calendarFilter by model.calendarFilter.collectAsStateWithLifecycle()
                    val effectiveFilter = remember(calendarFilter) {
                        calendarFilter.copy(datePreset = SearchDatePreset.ALL, customStartDate = null, customEndDate = null)
                    }
                    val activeFilterCount = effectiveFilter.activeFilterCount(amountsHidden = false)
                    val snapshotCache = remember(effectiveFilter) { mutableStateMapOf<YearMonth, CalendarMonthSnapshot>() }
                    val prevMonth = remember(month) { month.minusMonths(1) }
                    val nextMonth = remember(month) { month.plusMonths(1) }
                    val prevSnapshot by remember(prevMonth, effectiveFilter) {
                        model.calendarMonthFor(prevMonth, effectiveFilter)
                    }.collectAsStateWithLifecycle(initialValue = snapshotCache[prevMonth])
                    val currentSnapshot by remember(month, effectiveFilter) {
                        model.calendarMonthFor(month, effectiveFilter)
                    }.collectAsStateWithLifecycle(initialValue = snapshotCache[month])
                    val nextSnapshot by remember(nextMonth, effectiveFilter) {
                        model.calendarMonthFor(nextMonth, effectiveFilter)
                    }.collectAsStateWithLifecycle(initialValue = snapshotCache[nextMonth])
                    SideEffect {
                        prevSnapshot?.let { if (snapshotCache[it.month] != it) snapshotCache[it.month] = it }
                        currentSnapshot?.let { if (snapshotCache[it.month] != it) snapshotCache[it.month] = it }
                        nextSnapshot?.let { if (snapshotCache[it.month] != it) snapshotCache[it.month] = it }
                    }
                    val snapshot = currentSnapshot ?: snapshotCache[month] ?: CalendarMonthSnapshot(month = month)
                    val snapshotsByMonth = buildMap {
                        putAll(snapshotCache)
                        prevSnapshot?.let { put(it.month, it) }
                        currentSnapshot?.let { put(it.month, it) }
                        nextSnapshot?.let { put(it.month, it) }
                    }

                    SecondaryPage(
                        title = "账单日历",
                        onBack = { popBack() },
                        actions = {
                            TransactionFilterActionButton(
                                activeCount = activeFilterCount,
                                onClick = { showCalendarFilter = true },
                            )
                        },
                        floatingActionButton = {
                            GlassFloatingActionButton(
                                onClick = {
                                    if (!busy) {
                                        navigateTo(CountRoute.ExpenseNew(date = selectedDate.toString()))
                                    }
                                },
                                backdrop = LocalCountBackdrop.current,
                                modifier = Modifier
                                    .navTransitionSource(
                                        route = CountRoute.ExpenseNew(date = selectedDate.toString()),
                                        containerColor = MiuixTheme.colorScheme.primary,
                                        shape = CircleShape,
                                        sourceKey = "calendar-fab",
                                    )
                                    .testTag("日历记账"),
                            ) {
                                Icon(
                                    imageVector = MiuixIcons.Symbol.Add.toImageVector(),
                                    contentDescription = "记一笔",
                                    modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize),
                                    tint = MiuixTheme.colorScheme.onPrimary,
                                )
                            }
                        },
                    ) {
                        CalendarScreen(
                            month = month,
                            selectedDate = selectedDate,
                            today = budgetToday,
                            snapshot = snapshot,
                            snapshotsByMonth = snapshotsByMonth,
                            displayMode = displayMode,
                            sortOrder = sortOrder,
                            filter = calendarFilter,
                            state = state,
                            returnedExpenses = returnedExpenses,
                            incomeContributions = incomeContributions,
                            onMonthChange = { nextMonth ->
                                monthRaw = nextMonth.toString()
                                val nextSelected = if (nextMonth == YearMonth.from(budgetToday)) {
                                    budgetToday
                                } else {
                                    nextMonth.atDay(1)
                                }
                                selectedDateRaw = nextSelected.toString()
                            },
                            onSelectDate = { date -> selectedDateRaw = date.toString() },
                            onDisplayModeChange = { mode -> displayModeName = mode.name },
                            onSortOrderChange = { order -> sortOrderName = order.name },
                            onOpenTransaction = { txId -> navigateTo(CountRoute.TransactionDetail(txId)) },
                            onResetFilter = { model.resetCalendarFilter() },
                        )
                        TransactionFilterSheet(
                            show = showCalendarFilter,
                            initialFilter = calendarFilter,
                            state = state,
                            today = budgetToday,
                            onDismissRequest = { showCalendarFilter = false },
                            onApply = { next -> model.updateCalendarFilter { next } },
                            showDateRange = false,
                        )
                    }
                }
                entry<CountRoute.History>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) { route ->
                    val requestFocus = route.focusSearch
                    var searchBarVisible by rememberSaveable(route) { mutableStateOf(requestFocus) }
                    var pendingSearchFocus by rememberSaveable(route) { mutableStateOf(requestFocus) }
                    val isTopRoute = backStack.lastOrNull() == route
                    // Keep searchExpanded transient so depth-culled History does not re-request focus behind Detail.
                    var searchExpanded by remember(route) { mutableStateOf(isTopRoute && pendingSearchFocus) }
                    LaunchedEffect(route, isTopRoute, pendingSearchFocus) {
                        if (isTopRoute && pendingSearchFocus) {
                            pendingSearchFocus = false
                            searchExpanded = true
                        }
                    }
                    var showFilterSheet by rememberSaveable(route) { mutableStateOf(false) }
                    var filterScrollTrigger by rememberSaveable(route) { mutableIntStateOf(0) }
                    val history by remember { model.history(null) }.collectAsStateWithLifecycle()
                    val limit by remember { model.historyLimit(null) }.collectAsStateWithLifecycle()
                    val searchFilter by model.searchFilter.collectAsStateWithLifecycle()
                    val searchLimit by model.searchLimit.collectAsStateWithLifecycle()
                    val searchResult by model.searchResult.collectAsStateWithLifecycle()
                    val isSearchActive = searchFilter.isActive(amountsHidden = false)
                    val activeFilterCount = searchFilter.activeFilterCount(amountsHidden = false)
                    val displayedEntries = if (isSearchActive) searchResult.entries else history
                    val displayedLimit = if (isSearchActive) searchLimit else limit
                    val visibleEntries = remember(displayedEntries, displayedLimit) { displayedEntries.take(displayedLimit) }
                    val focusManager = LocalFocusManager.current
                    val keyboard = LocalSoftwareKeyboardController.current
                    val batchSelection = rememberLongBatchSelectionState(route)
                    val historyEntryKeys = remember(visibleEntries) { visibleEntries.mapTo(HashSet()) { it.transaction.id } }
                    BindBatchSelectionKeys(batchSelection, historyEntryKeys)
                    PageBackHandler(route, batchSelection.active) { batchSelection.exit() }
                    SecondaryPage(
                        title = if (batchSelection.active) {
                            batchSelectionTitle(batchSelection.selectedKeys.size)
                        } else {
                            "全部账单"
                        },
                        onBack = { popBack(route) },
                        navigationIcon = if (batchSelection.active) {
                            { BatchExitIconButton(onExit = { batchSelection.exit() }, enabled = !busy) }
                        } else null,
                        actions = {
                            if (batchSelection.active) {
                                val allSelected = visibleEntries.isNotEmpty() &&
                                    visibleEntries.all { it.transaction.id in batchSelection.selectedKeys }
                                BatchSelectAllIconButton(
                                    allSelected = allSelected,
                                    enabled = !busy && visibleEntries.isNotEmpty(),
                                    onToggleSelectAll = {
                                        batchSelection.toggleSelectAll(visibleEntries.map { it.transaction.id })
                                    },
                                )
                            } else {
                                TransactionSearchActionButton(
                                    active = searchBarVisible || searchFilter.query.isNotBlank(),
                                    onClick = {
                                        if (searchBarVisible) {
                                            focusManager.clearFocus()
                                            keyboard?.hide()
                                            searchExpanded = false
                                            searchBarVisible = false
                                            if (searchFilter.query.isNotEmpty()) {
                                                model.updateSearchFilter { it.copy(query = "") }
                                                filterScrollTrigger++
                                            }
                                        } else {
                                            searchBarVisible = true
                                            searchExpanded = true
                                        }
                                    },
                                )
                                TransactionFilterActionButton(
                                    activeCount = activeFilterCount,
                                    onClick = { showFilterSheet = true },
                                )
                                if (aiAvailable) {
                                    CountGlassMenu(entry = DropdownEntry(items = listOf(
                                        DropdownItem(text = "整理当前账单", onClick = {
                                            navigateTo(CountRoute.AiReview(filtered = true))
                                        }),
                                    )), enabled = !busy) {
                                        Icon(MiuixIcons.Symbol.More.toImageVector(), contentDescription = "更多账单操作",
                                            modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize))
                                    }
                                }
                            }
                        },
                        topBarBottomContent = {
                            if (!batchSelection.active) {
                                TransactionTopBarSearchContent(
                                    query = searchFilter.query,
                                    searchHistory = searchHistory,
                                    searchBarVisible = searchBarVisible,
                                    searchExpanded = searchExpanded,
                                    onSearchExpandedChange = { expanded ->
                                        searchExpanded = expanded
                                        if (!expanded) {
                                            searchBarVisible = false
                                            if (searchFilter.query.isNotEmpty()) {
                                                model.updateSearchFilter { it.copy(query = "") }
                                                filterScrollTrigger++
                                            }
                                        }
                                    },
                                    onCancelSearch = {
                                        searchExpanded = false
                                        searchBarVisible = false
                                        if (searchFilter.query.isNotEmpty()) {
                                            model.updateSearchFilter { it.copy(query = "") }
                                            filterScrollTrigger++
                                        }
                                    },
                                    onQueryChange = { q ->
                                        model.updateSearchFilter { it.copy(query = q) }
                                        filterScrollTrigger++
                                    },
                                    onSubmitQuery = { q -> searchHistoryPrefs.record(q) },
                                    onSelectHistory = { term ->
                                        searchHistoryPrefs.record(term)
                                        model.updateSearchFilter { it.copy(query = term) }
                                        filterScrollTrigger++
                                    },
                                    onRemoveHistory = { term -> searchHistoryPrefs.remove(term) },
                                    onClearHistory = { searchHistoryPrefs.clear() },
                                )
                            }
                        },
                        floatingToolbar = {
                            val selectedTxs = remember(visibleEntries, batchSelection.selectedKeys, batchSelection.active) {
                                if (!batchSelection.active) emptyList()
                                else visibleEntries
                                    .filter { it.transaction.id in batchSelection.selectedKeys }
                                    .map { it.transaction }
                            }
                            TransactionBatchHost(
                                visible = batchSelection.active,
                                selectedTransactions = selectedTxs,
                                state = state,
                                model = model,
                                busy = busy,
                                onExitSelection = { batchSelection.exit() },
                                onShowMessage = showMessage,
                                onShowUndo = showUndo,
                            )
                        },
                    ) {
                        val showFilterStatus = isSearchActive || activeFilterCount > 0
                        TransactionsPage(
                            transactions = displayedEntries,
                            limit = displayedLimit,
                            account = null,
                            state = state,
                            scrollPosition = model.historyScroll(null),
                            saveScroll = { index, offset -> model.saveHistoryScroll(null, index, offset) },
                            loadMore = {
                                if (isSearchActive) model.loadMoreSearchResults(searchResult.entries.size)
                                else model.loadMoreHistory(null)
                            },
                            openDetail = { txId ->
                                focusManager.clearFocus()
                                keyboard?.hide()
                                if (searchFilter.query.isNotBlank()) {
                                    searchHistoryPrefs.record(searchFilter.query)
                                }
                                navigateTo(CountRoute.TransactionDetail(txId))
                            },
                            historyError = if (isSearchActive) searchResult.error else null,
                            returnedExpenses = returnedExpenses,
                            incomeContributions = incomeContributions,
                            dailySummaries = if (isSearchActive) null else allLedgerDailySummaries,
                            today = budgetToday,
                            emptyTitle = if (isSearchActive) "未找到匹配账单" else "暂无账单",
                            expansionSource = true,
                            emptySummary = if (isSearchActive) "可尝试更换关键词或放宽筛选条件。" else "当前还没有可展示的账单。",
                            scrollToTopTrigger = filterScrollTrigger,
                            selectionMode = batchSelection.active,
                            selectedIds = batchSelection.selectedKeys,
                            onToggleSelection = { batchSelection.toggle(it) },
                            onLongPressTransaction = { txId ->
                                if (!busy) {
                                    focusManager.clearFocus()
                                    keyboard?.hide()
                                    batchSelection.enter(txId)
                                }
                            },
                            topContent = if (showFilterStatus) {
                                {
                                    item(key = "search-header") {
                                        TransactionFilterStatusHeader(
                                            filter = searchFilter,
                                            summary = searchResult.summary,
                                            state = state,
                                            onUpdateFilter = { transform ->
                                                model.updateSearchFilter(transform)
                                                filterScrollTrigger++
                                            },
                                            onResetAll = {
                                                model.resetSearchFilter()
                                                filterScrollTrigger++
                                                searchExpanded = false
                                                searchBarVisible = false
                                            },
                                        )
                                    }
                                }
                            } else null,
                        )
                        TransactionFilterSheet(
                            show = showFilterSheet,
                            initialFilter = searchFilter,
                            state = state,
                            today = budgetToday,
                            onDismissRequest = { showFilterSheet = false },
                            onApply = { next ->
                                model.updateSearchFilter { next }
                                filterScrollTrigger++
                            },
                        )
                    }
                }
                entry<CountRoute.PendingExpenses>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) {
                    SecondaryPage(title = "待回款", onBack = { popBack() }, actions = {
                        CountInfoIcon("待回款", topBar = true, text = "首页的待结算金额是全部月份尚未结算的实付金额减去已收回金额，包含自己承担的部分。预计还能收回多少，请看各笔的「预计还差」。")
                    }) {
                        PendingExpensesPage(pendingExpenses, state, onExpense = { navigateTo(CountRoute.TransactionDetail(it)) },
                            onReceive = { id, type -> navigateTo(CountRoute.TransactionSettlementNew(id, type)) },
                            loadOptions = { model.receiptExpenseOptions(it) },
                            onBatch = { type, parts -> navigateTo(CountRoute.BatchSettlement(type, parts)) },
                            busy = busy, onClose = { type, selected, done ->
                                val currentMonth = YearMonth.from(budgetToday)
                                val finalizedMonths = selected.mapNotNull { option ->
                                    val otherOpen = if (type == "AA_RECEIPT") {
                                        option.reimbursementStatus == "OPEN"
                                    } else {
                                        option.aaStatus == "OPEN"
                                    }
                                    val isConflict = returnedExpenses[option.transaction.id]?.budgetStatus == "CONFLICT"
                                    if (!otherOpen && !isConflict) {
                                        YearMonth.from(localTime(option.transaction).toLocalDate())
                                    } else {
                                        null
                                    }
                                }
                                model.closePending(type, selected) {
                                    done()
                                    formatRetroactiveCloseMessage(finalizedMonths, currentMonth)?.let(showMessage)
                                }
                            })
                    }
                }
                entry<CountRoute.BatchSettlement>(swipeDismiss = swipeBackDirection) { route ->
                    SecondaryPage(title = if (route.type == "AA_RECEIPT") "登记 AA 回款" else "登记报销到账",
                        recordingSnackbar = true, onBack = { popBack(route) }) {
                        ReceiptFormSection(state, model, busy, null, null, done = { popBack(route) },
                            initialReceiptType = route.type, initialParts = route.parts)
                    }
                }
                entry<CountRoute.PendingReceipts>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) {
                    SecondaryPage(title = "待分配", onBack = { popBack() }) {
                        PendingReceiptsPage(pendingReceipts, state) { navigateTo(CountRoute.TransactionDetail(it)) }
                    }
                }
                entry<CountRoute.TransactionDetail>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) { route ->
                    val id = route.id
                    val detailRevision by model.detailRevision.collectAsStateWithLifecycle()
                    var detail by remember(id) { mutableStateOf<dev.count.ledger.data.TransactionDetail?>(null) }
                    var loaded by remember(id) { mutableStateOf(false) }
                    var detailError by remember(id) { mutableStateOf<String?>(null) }
                    var settlementPanel by rememberSaveable(id) { mutableStateOf<SettlementPanel?>(null) }
                    LaunchedEffect(id, detailRevision) {
                        if (detail?.transaction?.id != id) {
                            loaded = false
                        }
                        detailError = null
                        try { detail = model.transactionDetail(id) }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (error: Exception) { detailError = error.message ?: "账单读取失败" }
                        loaded = true
                    }
                    SecondaryPage(title = "账单详情", onBack = { popBack(route) }, actions = {
                        if (detail?.transaction?.type in listOf("EXPENSE", "INCOME", "TRANSFER", "ADJUSTMENT", "REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT")) {
                            CountGlassIconButton(onClick = { navigateTo(CountRoute.TransactionEdit(id)) }, enabled = !busy) {
                                Icon(MiuixIcons.Symbol.Edit.toImageVector(), contentDescription = "编辑账单", modifier = Modifier.size(28.dp))
                            }
                            CountGlassMenu(entry = DropdownEntry(items = listOfNotNull(
                                if (aiAvailable && detail?.transaction?.type in setOf("EXPENSE", "INCOME"))
                                    DropdownItem(text = "AI 检查这笔账单", onClick = {
                                        navigateTo(CountRoute.AiReview(transactionId = id))
                                    }) else null,
                                DropdownItem(text = "删除账单", onClick = {
                                    detail?.transaction?.let { transaction ->
                                        model.softDelete(transaction.id, transaction.version) {
                                            popBack(route)
                                            showUndo("已移入回收站") {
                                                model.restore(transaction.id, Math.addExact(transaction.version, 1L), emptyMap())
                                            }
                                        }
                                    }
                                }),
                            )), enabled = !busy) {
                                Icon(MiuixIcons.Symbol.More.toImageVector(), contentDescription = "账单操作", modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize))
                            }
                        }
                    }) {
                        TransactionDetailPage(detail, loaded, detailError, state,
                            settlementPanel = settlementPanel, onSettlementPanelChange = { settlementPanel = it },
                            openLinked = { targetId -> navigateTo(CountRoute.TransactionDetail(targetId)) },
                            onManageAllocation = { navigateTo(CountRoute.TransactionAllocations(id)) },
                            onManageLinkedAllocation = { navigateTo(CountRoute.TransactionAllocations(it)) },
                            onOpenCase = { kind, amount -> detail?.transaction?.let { model.openSettlementCase(it.id, it.version, kind, amount) } },
                            onUpdateCase = { kind, version, amount -> model.updateSettlementExpected(id, kind, version, amount) },
                            onSetCaseClosed = { kind, version, closed ->
                                val expenseMonth = detail?.transaction?.let { YearMonth.from(localTime(it).toLocalDate()) }
                                val currentMonth = YearMonth.from(budgetToday)
                                val closesFinalCase = closed &&
                                    detail?.expense?.budgetStatus != "CONFLICT" &&
                                    detail?.settlementCases?.none { it.value.kind != kind && it.value.status == "OPEN" } == true
                                model.setSettlementClosed(id, kind, version, closed) {
                                    if (closesFinalCase && expenseMonth != null) {
                                        formatRetroactiveCloseMessage(listOf(expenseMonth), currentMonth)?.let(showMessage)
                                    }
                                }
                            },
                            onRemoveCase = { kind, version -> model.removeSettlementCase(id, kind, version) },
                            onClassifyIncome = { navigateTo(CountRoute.TransactionIncomeClassification(id)) },
                            onNewRefundReceipt = { navigateTo(CountRoute.TransactionReceiptNew(id)) },
                            onNewSettlementReceipt = { navigateTo(CountRoute.TransactionSettlementNew(id)) },
                            onShowMessage = showMessage,
                            busy = busy)
                    }
                }
                entry<CountRoute.TransactionIncomeClassification>(swipeDismiss = swipeBackDirection) { route ->
                    val id = route.id
                    var detail by remember(id) { mutableStateOf<dev.count.ledger.data.TransactionDetail?>(null) }
                    var loaded by remember(id) { mutableStateOf(false) }
                    var readError by remember(id) { mutableStateOf<String?>(null) }
                    LaunchedEffect(id) {
                        try { detail = model.transactionDetail(id) }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (error: Exception) { readError = error.message }
                        loaded = true
                    }
                    SecondaryPage(title = "归类为普通收入", onBack = { popBack(route) }) {
                        val current = detail
                        if (!loaded) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        else if (current == null || current.transaction.type !in receiptTypes)
                            EmptyMessage("到账不可用", readError ?: "请返回到账详情后重试。", topPadding = countTopPadding())
                        else ReceiptIncomePage(current, state, busy) { category, amount, markSaved ->
                            model.setReceiptIncome(current.transaction.id, current.transaction.version, category, amount) {
                                markSaved()
                                popBack(route)
                            }
                        }
                    }
                }
                entry<CountRoute.TransactionAllocations>(swipeDismiss = swipeBackDirection) { route ->
                    val id = route.id
                    val detailRevision by model.detailRevision.collectAsStateWithLifecycle()
                    var receipt by remember(id) { mutableStateOf<dev.count.ledger.data.TransactionDetail?>(null) }
                    var expenseOptions by remember(id) { mutableStateOf<List<ReceiptExpenseOption>>(emptyList()) }
                    var selectableOptions by remember(id) { mutableStateOf<List<ReceiptExpenseOption>>(emptyList()) }
                    var readError by remember(id) { mutableStateOf<String?>(null) }
                    var loaded by remember(id) { mutableStateOf(false) }
                    LaunchedEffect(id, detailRevision) {
                        loaded = false
                        readError = null
                        try {
                            receipt = model.transactionDetail(id)
                            val currentReceipt = receipt
                            val allOptions = currentReceipt?.let { model.receiptExpenseOptions() }.orEmpty()
                            expenseOptions = allOptions
                            selectableOptions = currentReceipt?.let {
                                filterReceiptExpenseOptions(allOptions, it.transaction.type)
                            }.orEmpty()
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            receipt = null
                            readError = error.message ?: "到账读取失败"
                        }
                        loaded = true
                    }
                    SecondaryPage(title = "管理分配", onBack = { popBack(route) }) {
                        val current = receipt
                        if (!loaded) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        else if (readError != null || current == null || current.transaction.type !in listOf("REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT"))
                            EmptyMessage("到账不可用", readError ?: "请返回到账详情后重试。", topPadding = countTopPadding())
                        else AllocationManagerPage(current, expenseOptions, state, busy,
                            openExpense = { navigateTo(CountRoute.TransactionDetail(it)) },
                            onUpsert = { from, expense, amount -> model.upsertAllocation(current.transaction.id,
                                current.transaction.version, expense.id, expense.version, amount,
                                from?.id, from?.version) },
                            onRemove = { expense -> model.removeAllocation(current.transaction.id,
                                current.transaction.version, expense.id, expense.version) },
                            onRetry = { model.retryCandidates(current.transaction.id, current.transaction.version) },
                            onAbandon = { link -> model.abandonCandidate(current.transaction.id,
                                current.transaction.version, link.expenseId, link.expenseVersion) },
                            onReassign = { link, target, amount -> model.reassignCandidate(current.transaction.id,
                                current.transaction.version, link.expenseId, link.expenseVersion,
                                target.id, target.version, amount) },
                            onBatch = { baseline, parts, done ->
                                model.replaceAllocations(current.transaction.id, current.transaction.version, baseline, parts, done)
                            },
                            selectableOptions = selectableOptions)
                    }
                }
                entry<CountRoute.TransactionReceiptNew>(swipeDismiss = swipeBackDirection) { route ->
                    val expenseId = route.id
                    var expense by remember(expenseId) { mutableStateOf<dev.count.ledger.data.TransactionDetail?>(null) }
                    var readError by remember(expenseId) { mutableStateOf<String?>(null) }
                    var loaded by remember(expenseId) { mutableStateOf(false) }
                    LaunchedEffect(expenseId) {
                        readError = null
                        try {
                            expense = model.transactionDetail(expenseId)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            expense = null
                            readError = error.message ?: "原消费读取失败"
                        }
                        loaded = true
                    }
                    SecondaryPage(title = "退款 / 商品返利", recordingSnackbar = true, onBack = { popBack(route) }) {
                        if (!loaded) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        else if (readError != null || expense?.transaction?.type != "EXPENSE") EmptyMessage("原消费不可用", readError ?: "请返回消费详情后重试。", topPadding = countTopPadding())
                        else ReceiptEditor(state, model, busy, expense, null, done = { popBack(route) })
                    }
                }
                entry<CountRoute.TransactionSettlementNew>(swipeDismiss = swipeBackDirection) { route ->
                    val expenseId = route.id
                    var expense by remember(expenseId) { mutableStateOf<dev.count.ledger.data.TransactionDetail?>(null) }
                    var readError by remember(expenseId) { mutableStateOf<String?>(null) }
                    var loaded by remember(expenseId) { mutableStateOf(false) }
                    LaunchedEffect(expenseId) {
                        readError = null
                        try {
                            expense = model.transactionDetail(expenseId)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            expense = null
                            readError = error.message ?: "原消费读取失败"
                        }
                        loaded = true
                    }
                    SecondaryPage(title = "报销 / AA 到账", recordingSnackbar = true, onBack = { popBack(route) }) {
                        val currentExpense = expense
                        if (!loaded) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        else if (readError != null || currentExpense?.transaction?.type != "EXPENSE") EmptyMessage("原消费不可用", readError ?: "请返回消费详情后重试。", topPadding = countTopPadding())
                        else if (currentExpense.settlementCases.none { it.value.status == "OPEN" })
                            EmptyMessage("尚无进行中的结算事项", "请先返回消费详情开启待报销或待 AA 事项。", topPadding = countTopPadding())
                        else ReceiptEditor(state, model, busy, currentExpense, null, done = { popBack(route) },
                            settlementOnly = true, initialReceiptType = route.type)
                    }
                }
                entry<CountRoute.TransactionEdit>(swipeDismiss = swipeBackDirection) { route ->
                    val id = route.id
                    val detailRevision by model.detailRevision.collectAsStateWithLifecycle()
                    var editing by remember(id) { mutableStateOf<dev.count.ledger.data.TransactionDetail?>(null) }
                    var adjustmentTarget by remember(id) { mutableStateOf<Long?>(null) }
                    var editError by remember(id) { mutableStateOf<String?>(null) }
                    var loaded by remember(id) { mutableStateOf(false) }
                    var editType by rememberSaveable(id) { mutableStateOf<String?>(null) }
                    LaunchedEffect(id, detailRevision) {
                        editError = null
                        try {
                            editing = model.transactionDetail(id)
                            editing?.takeIf { it.transaction.type == "ADJUSTMENT" }?.let { detail ->
                                val entry = detail.entries.single()
                                adjustmentTarget = Math.addExact(requireNotNull(model.adjustmentBeforeBalance(
                                    entry.accountId, detail.transaction.occurredAt, detail.transaction.id, entry.id)), entry.deltaMinor)
                            }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) { editError = error.message ?: "账单读取失败" }
                        loaded = true
                    }
                    SecondaryPage(recordingSnackbar = true, title = if (editing?.transaction?.type == "ADJUSTMENT") "编辑余额调整" else "编辑账单",
                        onBack = { popBack(route) }) {
                        val current = editing
                        if (!loaded) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        else if (current == null || editError != null ||
                            current.transaction.type !in listOf("EXPENSE", "INCOME", "TRANSFER", "ADJUSTMENT", "REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT") ||
                            (current.transaction.type == "ADJUSTMENT" && adjustmentTarget == null))
                            EmptyMessage("账单不可编辑", editError ?: "请返回详情页后重试。", topPadding = countTopPadding())
                        else ExpenseEditor(state, model, busy,
                            editType ?: current.transaction.type.let { if (it in receiptTypes) "RECEIPT" else it },
                            { editType = it }, done = { popBack(route); showMessage("已保存") }, editing = current,
                            initialAdjustmentTarget = adjustmentTarget, onManageConversion = { popBack(route) },
                            onManageAllocations = { txId -> navigateTo(CountRoute.TransactionAllocations(txId)) })
                    }
                }
                entry<CountRoute.Backup>(swipeDismiss = swipeBackDirection) {
                    SecondaryPage(title = "备份与恢复", onBack = { popBack() }) {
                        BackupSettingsScreen(
                            recentBackups = recentBackups,
                            onOpenWebDav = { navigateTo(CountRoute.WebDavBackup) },
                            onShowMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                        )
                    }
                }
                entry<CountRoute.WebDavBackup>(swipeDismiss = swipeBackDirection) {
                    WebDavBackupScreen(
                        onBack = { popBack() },
                        onShowMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                    )
                }
                entry<CountRoute.ImportExport>(swipeDismiss = swipeBackDirection) {
                    val activeImportPlan by model.activeImportPlan.collectAsStateWithLifecycle()
                    var clearPrecheckSignal by remember { mutableIntStateOf(0) }
                    SecondaryPage(
                        title = if (activeImportPlan != null) "导入预检" else "导入与导出",
                        onBack = {
                            if (activeImportPlan != null) clearPrecheckSignal++
                            else popBack()
                        },
                    ) {
                        ImportExportScreen(
                            model = model,
                            state = state,
                            externalBusy = busy,
                            clearPrecheckSignal = clearPrecheckSignal,
                            onShowMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                        )
                    }
                }
                entry<CountRoute.Categories>(swipeDismiss = swipeBackDirection) {
                    SecondaryPage(title = "分类管理", onBack = { popBack() }) {
                        val categoryPager = rememberPagerState { 2 }
                        val categoryNavigation = rememberMainPagerState(categoryPager)
                        val fling = PagerDefaults.flingBehavior(categoryPager, snapAnimationSpec = PagerNavigationSpringSpec)
                        val direction = if (categoryNavigation.selectedPage == 0) "EXPENSE" else "INCOME"
                        Column(Modifier.fillMaxSize().padding(start = CountUiDefaults.PagePadding, end = CountUiDefaults.PagePadding, top = countTopPadding() + CountUiDefaults.SectionSpacing)) {
                            Row(Modifier.testTag("分类筛选栏").semantics { isTraversalGroup = true },
                                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                GlassTabRow(tabs = listOf("支出", "收入"), selectedIndex = categoryNavigation.selectedPage,
                                    onSelect = categoryNavigation::animateToPage, backdrop = null,
                                    modifier = Modifier.weight(1f))
                                CountGlassIconButton(onClick = { navigateTo(CountRoute.CategoryEdit(direction = direction)) }) {
                                    Icon(MiuixIcons.Symbol.Add.toImageVector(), contentDescription = "添加分类", modifier = Modifier.size(20.dp))
                                }
                            }
                            HorizontalPager(state = categoryPager,
                                modifier = Modifier.weight(1f).testTag("分类分页")
                                    .pagerGestureOverride(categoryPager, fling),
                                userScrollEnabled = false,
                                pageNestedScrollConnection = PagerGestureNestedScrollConnection,
                                flingBehavior = fling,
                                verticalAlignment = Alignment.Top,
                            ) { page ->
                                val pageDirection = if (page == 0) "EXPENSE" else "INCOME"
                                val roots = state.categories.filter { it.direction == pageDirection && it.parentId == null }
                                LazyColumn(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = LocalCountOverscroll.current), overscrollEffect = null,
                                    verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(top = 12.dp, bottom = 12.dp + countBottomPadding())) {
                                    if (roots.isEmpty()) item { EmptyMessage("还没有分类", "添加常用分类，也可以直接使用一级分类。") }
                                    roots.forEach { parent ->
                                        val pinnedIds = if (pageDirection == "EXPENSE") state.pinnedExpenseCategoryIds else state.pinnedIncomeCategoryIds
                                        val parentPinned = parent.id in pinnedIds
                                        val children = state.categories.filter { it.parentId == parent.id }
                                        val hasActiveChildren = children.any { !it.archived }
                                        item(key = "root-${parent.id}") { CategoryRow(parent, null, parentPinned,
                                            pinEnabled = !busy && ((!parent.archived && !hasActiveChildren) || parentPinned),
                                            { navigateTo(CountRoute.CategoryEdit(parent.id, pageDirection)) }, { model.toggleCategoryPinned(pageDirection, parent.id) }) }
                                        items(children, key = { it.id }) { child ->
                                            val childPinned = child.id in pinnedIds
                                            Box(Modifier.padding(start = 24.dp)) { CategoryRow(child, parent.name, childPinned,
                                                pinEnabled = !busy && ((!parent.archived && !child.archived) || childPinned),
                                                { navigateTo(CountRoute.CategoryEdit(child.id, pageDirection)) }, { model.toggleCategoryPinned(pageDirection, child.id) }) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                entry<CountRoute.CategoryEdit>(swipeDismiss = swipeBackDirection) { route ->
                    SecondaryPage(title = if (route.id == null) "添加分类" else "编辑分类", onBack = { popBack(route) }) {
                        val id = route.id
                        val original = state.categories.firstOrNull { it.id == id }
                        if (id != null && original == null) EmptyMessage("分类不存在", "请返回分类列表后重试。", topPadding = countTopPadding())
                        else CategoryEditor(original, route.direction, state, model, busy, showMessage, showUndo) { popBack(route) }
                    }
                }
            }
        }
        }
    }
}

@Composable
internal fun SecondaryPage(title: String, onBack: () -> Unit,
                          navigationIcon: (@Composable () -> Unit)? = null,
                          actions: @Composable RowScope.() -> Unit = {},
                          recordingSnackbar: Boolean = false,
                          titleAlpha: () -> Float = { 1f },
                          topBarBottomContent: @Composable () -> Unit = {},
                          floatingActionButton: @Composable () -> Unit = {},
                          floatingToolbar: @Composable () -> Unit = {},
                          content: @Composable () -> Unit) {
    val backdrop = rememberCountBackdrop()
    val backgroundColor = MiuixTheme.colorScheme.surface
    val pageScroll = remember { mutableStateOf<androidx.compose.foundation.gestures.ScrollableState?>(null) }
    val scrollBehavior = MiuixScrollBehavior()
    val onOverscroll: (Float) -> Unit = remember(scrollBehavior.state) {
        { scrollBehavior.state.overscrollOffset = it }
    }
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = backgroundColor,
        topBar = {
            GlassTopAppBar(title = title,
                isContentScrolled = pageScroll.value?.canScrollBackward ?: (scrollBehavior.state.contentOffset < -1f),
                expandable = false,
                backdrop = backdrop,
                progressiveBlur = true,
                scrollBehavior = scrollBehavior,
                titleAlpha = titleAlpha,
                modifier = Modifier.testTag("二级页面顶栏").semantics { isTraversalGroup = true },
                navigationIcon = navigationIcon ?: {
                    CountGlassIconButton(onClick = onBack) { Icon(MiuixIcons.Symbol.Back.toImageVector(), contentDescription = "返回", modifier = Modifier.size(28.dp).mirrorInRtl()) }
                },
                actions = { CountTopBarActions(actions) },
                bottomContent = topBarBottomContent,
            )
        },
        floatingActionButton = {
            CompositionLocalProvider(LocalCountBackdrop provides backdrop) {
                floatingActionButton()
            }
        },
        floatingActionButtonPosition = FabPosition.End,
        floatingToolbar = {
            CompositionLocalProvider(LocalCountBackdrop provides backdrop) {
                floatingToolbar()
            }
        },
        floatingToolbarPosition = ToolbarPosition.BottomCenter,
    ) { padding ->
        Box(Modifier.fillMaxSize().recordCountBackdrop(backdrop).background(backgroundColor)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .consumeWindowInsets(PaddingValues(top = padding.calculateTopPadding())).clipToBounds()) {
            CompositionLocalProvider(LocalCountPagePadding provides padding,
                LocalPageScrollState provides pageScroll, LocalCountOverscroll provides onOverscroll) { content() }
        }
    }
}

internal fun formatRetroactiveMonthLabel(month: YearMonth, currentMonth: YearMonth): String =
    if (month.year == currentMonth.year) "${month.monthValue} 月"
    else "${month.year} 年 ${month.monthValue} 月"

internal fun formatRetroactiveCloseMessage(
    finalizedMonths: Collection<YearMonth>,
    currentMonth: YearMonth,
): String? {
    val historical = finalizedMonths.filter { it != currentMonth }.distinct().sorted()
    if (historical.isEmpty()) return null
    return "已计入 ${historical.joinToString("、") { formatRetroactiveMonthLabel(it, currentMonth) }}支出"
}

@Composable
private fun AccountNameAndBalance(name: String, archived: Boolean, balance: String?) {
    AdaptiveValueRow(
        label = {
            Column {
                Text(name, style = MiuixTheme.textStyles.headline1, fontWeight = FontWeight.Medium)
                if (archived) Text("已停用", style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        },
        value = {
            if (balance != null) Text(balance, style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End)
        },
    )
}

// NavDisplay commits an in-page swipe directly, bypassing Android BackHandler.
private val LocalBackRoutes = staticCompositionLocalOf<MutableMap<CountRoute, () -> Unit>?> { null }

@Composable
internal fun PageBackHandler(route: CountRoute, enabled: Boolean, onBack: () -> Unit) {
    val routes = LocalBackRoutes.current
    if (enabled && routes != null) {
        val latest by rememberUpdatedState(onBack)
        DisposableEffect(routes, route) {
            val handler = { latest() }
            routes[route] = handler
            onDispose { routes.remove(route, handler) }
        }
    }
    BackHandler(enabled, onBack)
}
