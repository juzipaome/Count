package dev.count.ledger.ui

import dev.count.ledger.BuildConfig

import android.content.Intent
import androidx.activity.compose.BackHandler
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
import top.yukonga.miuix.kmp.icon.symbol.BankCards
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Info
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
private val accountTypes = linkedMapOf("CASH" to "现金", "BANK" to "储蓄卡", "WALLET" to "电子钱包", "PLATFORM" to "平台账户", "OTHER" to "其他资产")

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
                    SmallTitle("本机恢复前快照")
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
        val statisticsMonth by model.statisticsMonth.collectAsStateWithLifecycle()
        val statisticsReport by model.statisticsReport.collectAsStateWithLifecycle()
        val statisticsSixMonthTrend by model.statisticsSixMonthTrend.collectAsStateWithLifecycle()
        val homeScrollState = rememberScrollState()
        val statisticsScrollState = rememberScrollState()
        var accessibilitySystemEnabled by remember {
            mutableStateOf(dev.count.ledger.automation.WeChatAccessibilityService.isServiceEnabledInSystem(appContext))
        }
        val accessibilityServiceConnected by dev.count.ledger.automation.WeChatAccessibilityService.serviceConnected.collectAsStateWithLifecycle()
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner, appContext) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) {
                    model.refreshBudget()
                    onAppForeground()
                }
                if (event == Lifecycle.Event.ON_RESUME) {
                    accessibilitySystemEnabled =
                        dev.count.ledger.automation.WeChatAccessibilityService.isServiceEnabledInSystem(appContext)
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
        fun popBack() {
            if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
        }
        val currentRoute = backStack.lastOrNull() ?: CountRoute.Home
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
        val swipeBackDirection = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
            NavSwipeDirection.RightToLeft
        } else {
            NavSwipeDirection.LeftToRight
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
        val finishRecording: () -> Unit = {
            popBack()
            showMessage("已保存")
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
        CompositionLocalProvider(LocalCountSnackbarHost provides snackbar) {
            Scaffold(
                containerColor = MiuixTheme.colorScheme.surface,
                modifier = Modifier.semantics { testTagsAsResourceId = true },
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = {
                    val snackbarBottomPadding = when {
                        state.loading -> 0.dp
                        currentRoute is CountRoute.Home -> 80.dp
                        currentRoute is CountRoute.ExpenseNew ||
                            currentRoute is CountRoute.AdjustmentNew ||
                            currentRoute is CountRoute.AutomationDraft ||
                            currentRoute is CountRoute.TransactionReceiptNew ||
                            currentRoute is CountRoute.TransactionSettlementNew ||
                            currentRoute is CountRoute.TransactionEdit -> 84.dp
                        else -> 0.dp
                    }
                    SnackbarHost(
                        state = snackbar,
                        modifier = Modifier.imePadding().padding(bottom = snackbarBottomPadding),
                    )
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
                modifier = Modifier.fillMaxSize().recordCountBackdrop(sceneBackdrop).background(backgroundColor).clipToBounds(),
            ) {

                entry<CountRoute.Home> {
                    // Glass navigation and backdrop follow the v0.9.5-beta01 AppContent / GlassNavigationBarDemo.
                    // Copyright 2025–2026 compose-miuix-ui contributors, Apache-2.0.
                    val navigationBackdrop = rememberCountBackdrop()
                    val navigationItems = remember {
                        listOf(
                            GlassNavigationItem(MiuixIcons.Symbol.HomeScreen.toImageVector(), "首页"),
                            GlassNavigationItem(MiuixIcons.Symbol.BankCards.toImageVector(), "账户"),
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
                                        } else null,
                                    )
                                }
                            }
                        },
                    ) { rootPadding ->
                        val navigationPadding = PaddingValues(bottom = rootPadding.calculateBottomPadding())
                        val fling = PagerDefaults.flingBehavior(rootPager, snapAnimationSpec = PagerNavigationSpringSpec)
                        HorizontalPager(state = rootPager, key = { rootPages[it] },
                            modifier = Modifier.fillMaxSize().recordCountBackdrop(navigationBackdrop).background(backgroundColor)
                                .consumeWindowInsets(navigationPadding).clipToBounds().testTag("主页面分页")
                                .then(if (homeSelection.active) Modifier else Modifier.pagerGestureOverride(rootPager, fling)),
                            userScrollEnabled = false,
                            pageNestedScrollConnection = PagerGestureNestedScrollConnection,
                            flingBehavior = fling,
                            verticalAlignment = Alignment.Top,
                        ) { page ->
                            val scrollBehavior = MiuixScrollBehavior()
                            val pageBackdrop = rememberCountBackdrop()
                            val isHomeBatch = page == 0 && homeSelection.active
                            Scaffold(
                                containerColor = MiuixTheme.colorScheme.surface,
                                topBar = {
                                    GlassTopAppBar(
                                        title = if (isHomeBatch) {
                                            batchSelectionTitle(homeSelection.selectedKeys.size)
                                        } else {
                                            listOf("个人记账", "账户", "统计")[page]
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
                                            Column(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical()
                                                .nestedScroll(scrollBehavior.nestedScrollConnection)
                                                .verticalScroll(homeScrollState).padding(contentPadding),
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
                                                if (state.enabledAutomationPlatforms.isNotEmpty() && !accessibilityServiceConnected) {
                                                    Card(
                                                        modifier = Modifier.fillMaxWidth().testTag("首页无障碍提醒"),
                                                        insideMargin = PaddingValues(0.dp),
                                                    ) {
                                                        BasicComponent(
                                                            insideMargin = CountUiDefaults.RowPadding,
                                                            title = if (accessibilitySystemEnabled) "无障碍服务未连接" else "自动记账需开启无障碍",
                                                            summary = "点击前往系统设置开启，否则无法自动识别",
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
                                                PendingCard(
                                                    expenses = pendingExpenses.size,
                                                    receipts = pendingReceipts.size,
                                                    drafts = pendingAutomationDrafts.size,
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
                                                Card(modifier = Modifier.fillMaxWidth().testTag("首页账单卡片"), insideMargin = PaddingValues(0.dp)) {
                                                    BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "最近账单")
                                                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                                    if (recentTransactions.isEmpty()) BasicComponent(insideMargin = CountUiDefaults.RowPadding,
                                                        title = "暂无账单", summary = "当前还没有可展示的账单。")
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
                                                    if (recentTransactions.isNotEmpty() && !homeSelection.active) {
                                                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                                        BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "查看全部",
                                                            endActions = { Icon(MiuixIcons.Symbol.ChevronForward.toImageVector(), contentDescription = null,
                                                                modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                                                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary) },
                                                            onClick = {
                                                                model.resetSearchFilter()
                                                                navigateTo(CountRoute.History(focusSearch = false))
                                                            })
                                                    }
                                                }
                                            }
                                        }
                                        1 -> {
                                            var collapsed by rememberSaveable { mutableStateOf(emptyList<String>()) }
                                            LazyColumn(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical()
                                                .nestedScroll(scrollBehavior.nestedScrollConnection), contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                                                item {
                                                    val totals = state.totals
                                                    Card(modifier = Modifier.testTag("资产汇总卡片"), insideMargin = PaddingValues(0.dp)) {
                                                        Column(Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.CardInset, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                                Text("资产合计", Modifier.weight(1f), style = MiuixTheme.textStyles.headline1)
                                                                CountGlassIconButton(onClick = { model.toggleHidden(!state.hidden) }, enabled = !busy,
                                                                    modifier = Modifier.testTag("金额可见性")) {
                                                                    Icon(if (state.hidden) MiuixIcons.Symbol.Hide.toImageVector() else MiuixIcons.Symbol.Show.toImageVector(),
                                                                        contentDescription = if (state.hidden) "显示金额" else "隐藏金额",
                                                                        modifier = Modifier.size(CountUiDefaults.AccountGlyphSize))
                                                                }
                                                            }
                                                            Text(
                                                                text = when {
                                                                    state.hidden -> "****"
                                                                    totals == null -> state.balanceError ?: "资产合计无法计算，或期初前余额未知"
                                                                    else -> Money.format(totals)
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
                                                                title = accountTypes.getValue(type),
                                                                endActions = {
                                                                    if (!state.hidden) {
                                                                        val totals = state.groupTotals?.get(type)?.let(Money::format) ?: "合计无法计算"
                                                                        Text(totals, modifier = Modifier.weight(1f, fill = false), textAlign = TextAlign.End,
                                                                            style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                                                        Spacer(Modifier.width(8.dp))
                                                                    }
                                                                    Icon(MiuixIcons.Symbol.ChevronForward.toImageVector(), modifier = Modifier.size(CountUiDefaults.TrailingIconSize).rotate(arrowAngle).mirrorInRtl(),
                                                                        contentDescription = if (type in collapsed) "展开分组" else "收起分组",
                                                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                                                },
                                                                onClick = { collapsed = if (type in collapsed) collapsed - type else collapsed + type },
                                                                modifier = Modifier.testTag("账户分组-$type"),
                                                            )
                                                            AnimatedVisibility(visible = type !in collapsed,
                                                                enter = CountMotion.GroupEnter, exit = CountMotion.GroupExit) {
                                                                Column {
                                                                    accounts.forEach { account ->
                                                                        key(account.id) {
                                                                            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                                                            BasicComponent(insideMargin = CountUiDefaults.RowPadding,
                                                                                title = account.name,
                                                                                startAction = { BadgeTile(account.iconKey) },
                                                                                summary = if (account.archived) "已停用" else null,
                                                                                endActions = {
                                                                                    if (!state.hidden) {
                                                                                        Text(state.balances?.get(account.id)?.let { Money.format(it) } ?: "余额未知", fontWeight = FontWeight.SemiBold)
                                                                                    }
                                                                                },
                                                                                onClick = { navigateTo(CountRoute.AccountEntries(account.id)) },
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
                                        2 -> {
                                            Column(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical()
                                                .nestedScroll(scrollBehavior.nestedScrollConnection)
                                                .verticalScroll(statisticsScrollState).padding(contentPadding)
                                                .testTag("统计首页滚动")) {
                                                StatisticsHomeContent(
                                                    month = statisticsMonth,
                                                    summaryReport = statisticsReport,
                                                    trendReport = statisticsSixMonthTrend,
                                                    state = state,
                                                    onMonth = model::selectStatisticsMonth,
                                                    onOpenMonthlyExpense = { navigateTo(CountRoute.StatisticsMonthly("EXPENSE", statisticsMonth.toString())) },
                                                    onOpenExpenseTrend = { navigateTo(CountRoute.StatisticsTrend("EXPENSE", statisticsMonth.toString())) },
                                                    onOpenMonthlyIncome = { navigateTo(CountRoute.StatisticsMonthly("INCOME", statisticsMonth.toString())) },
                                                    onOpenIncomeTrend = { navigateTo(CountRoute.StatisticsTrend("INCOME", statisticsMonth.toString())) },
                                                    onOpenSurplusTrend = { navigateTo(CountRoute.StatisticsTrend("SURPLUS", statisticsMonth.toString())) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                entry<CountRoute.StatisticsMonthly>(swipeDismiss = swipeBackDirection) { route ->
                    val direction = if (route.direction == "INCOME") "INCOME" else "EXPENSE"
                    val initialMonth = route.month ?: statisticsMonth.toString()
                    var detailMonthText by rememberSaveable(direction, initialMonth) { mutableStateOf(initialMonth) }
                    val detailMonth = YearMonth.parse(detailMonthText)
                    val report by remember(detailMonth) { model.monthDetailsFor(detailMonth) }
                        .collectAsStateWithLifecycle(MonthDetailsReport())
                    val batchSelection = rememberLongBatchSelectionState(route)
                    var visibleEntries by remember(route) { mutableStateOf<List<LedgerEntrySummary>>(emptyList()) }
                    val visibleEntriesLoaded = report.month == detailMonth && (report.value != null || report.error != null)
                    val visibleEntryKeys = remember(visibleEntries) {
                        visibleEntries.mapTo(HashSet()) { it.transaction.id }
                    }
                    BindBatchSelectionKeys(batchSelection, visibleEntryKeys, loaded = visibleEntriesLoaded)
                    BackHandler(enabled = batchSelection.active) { batchSelection.exit() }
                    SecondaryPage(
                        title = if (batchSelection.active) {
                            batchSelectionTitle(batchSelection.selectedKeys.size)
                        } else if (direction == "EXPENSE") {
                            "当月支出"
                        } else {
                            "当月收入"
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
                            month = detailMonth,
                            report = report,
                            state = state,
                            onMonth = { detailMonthText = it.toString() },
                            onOpenCategory = { categoryId ->
                                val key = categoryId?.toString() ?: "unclassified"
                                navigateTo(CountRoute.StatisticsCategory(direction, key, detailMonth.toString()))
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
                entry<CountRoute.StatisticsCategory>(swipeDismiss = swipeBackDirection) { route ->
                    val direction = if (route.direction == "INCOME") "INCOME" else "EXPENSE"
                    val categoryKey = route.categoryKey
                    val rootCategoryId = categoryKey.takeIf { it != "unclassified" }?.toLongOrNull()
                    val initialMonth = route.month ?: statisticsMonth.toString()
                    var detailMonthText by rememberSaveable(direction, categoryKey, initialMonth) { mutableStateOf(initialMonth) }
                    val detailMonth = YearMonth.parse(detailMonthText)
                    val (report, trendReport) = if (direction == "EXPENSE") {
                        val expenseDetailReport by remember(detailMonth, rootCategoryId) {
                            model.expenseCategoryDetailFor(detailMonth, rootCategoryId)
                        }.collectAsStateWithLifecycle(ExpenseCategoryDetailReport())
                        MonthDetailsReport(
                            month = expenseDetailReport.month,
                            value = expenseDetailReport.details,
                            error = expenseDetailReport.error,
                        ) to CategoryTrendReport(
                            endMonth = expenseDetailReport.month,
                            rootCategoryId = expenseDetailReport.rootCategoryId,
                            loaded = expenseDetailReport.loaded,
                            value = expenseDetailReport.trend,
                            error = expenseDetailReport.error,
                        )
                    } else {
                        val incomeDetailReport by remember(detailMonth) {
                            model.monthDetailsFor(detailMonth)
                        }.collectAsStateWithLifecycle(MonthDetailsReport())
                        incomeDetailReport to CategoryTrendReport(
                            endMonth = detailMonth,
                            rootCategoryId = rootCategoryId,
                            loaded = true,
                        )
                    }
                    val batchSelection = rememberLongBatchSelectionState(route)
                    var visibleEntries by remember(route) { mutableStateOf<List<LedgerEntrySummary>>(emptyList()) }
                    val visibleEntriesLoaded = report.month == detailMonth && (report.value != null || report.error != null)
                    val visibleEntryKeys = remember(visibleEntries) {
                        visibleEntries.mapTo(HashSet()) { it.transaction.id }
                    }
                    BindBatchSelectionKeys(batchSelection, visibleEntryKeys, loaded = visibleEntriesLoaded)
                    BackHandler(enabled = batchSelection.active) { batchSelection.exit() }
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
                            month = detailMonth,
                            report = report,
                            trendReport = trendReport,
                            state = state,
                            onMonth = { detailMonthText = it.toString() },
                            onOpenTransaction = { txId -> navigateTo(CountRoute.TransactionDetail(txId)) },
                            selectionMode = batchSelection.active,
                            selectedIds = batchSelection.selectedKeys,
                            onToggleSelection = { batchSelection.toggle(it) },
                            onLongPressTransaction = { if (!busy) batchSelection.enter(it) },
                            onEntriesChange = { visibleEntries = it },
                        )
                    }
                }
                entry<CountRoute.StatisticsTrend>(swipeDismiss = swipeBackDirection) { route ->
                    val kind = route.kind
                    val initialMonth = route.month ?: statisticsMonth.toString()
                    var detailMonthText by rememberSaveable(kind, initialMonth) { mutableStateOf(initialMonth) }
                    val detailMonth = YearMonth.parse(detailMonthText)
                    val report by remember(detailMonth) { model.sixMonthTrendFor(detailMonth) }
                        .collectAsStateWithLifecycle(StatisticsSixMonthTrendReport())
                    val title = when (kind) {
                        "INCOME" -> "逐月收入"
                        "SURPLUS" -> "逐月收支"
                        else -> "逐月支出"
                    }
                    SecondaryPage(title = title, onBack = { popBack() }) {
                        if (kind == "SURPLUS") {
                            StatisticsSurplusTrendDetailScreen(
                                endMonth = detailMonth,
                                report = report,
                                state = state,
                                onMonth = { detailMonthText = it.toString() },
                            )
                        } else {
                            StatisticsMonthlyTrendDetailScreen(
                                direction = if (kind == "INCOME") "INCOME" else "EXPENSE",
                                endMonth = detailMonth,
                                report = report,
                                state = state,
                                onMonth = { detailMonthText = it.toString() },
                                onOpenMonthDetail = { targetMonth ->
                                    val dir = if (kind == "INCOME") "INCOME" else "EXPENSE"
                                    navigateTo(CountRoute.StatisticsMonthly(dir, targetMonth.toString()))
                                },
                            )
                        }
                    }
                }
                entry<CountRoute.Budgets>(transition = NavTransitions.Expansion, swipeDismiss = swipeBackDirection) {
                    SecondaryPage("预算管理", onBack = { popBack() }, actions = {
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
                    SecondaryPage(if (original == null) "新增预算" else "编辑预算", onBack = { popBack() }) {
                        if (original?.archived != true) BudgetEditor(original, budgetPeriods, budgetToday, state, busy, model) { popBack() }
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
                                    onClick = { navigateTo(CountRoute.Budgets) })
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                ArrowPreference(insideMargin = CountUiDefaults.RowPadding, title = "记忆规则",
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
                                        state.selectedAutomationPlatforms.isEmpty() -> "已开启 · 尚未选择平台"
                                        else -> "已开启 · ${state.selectedAutomationPlatforms.size} 个平台"
                                    },
                                    modifier = Modifier.testTag("设置-自动记账"),
                                    onClick = { navigateTo(CountRoute.AutomationSettings) },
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
                                BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "版本", summary = versionName)
                            }
                        }
                    }
                }

                entry<CountRoute.Trash>(swipeDismiss = swipeBackDirection) {
                    val trash by model.trash.collectAsStateWithLifecycle()
                    val trashSelection = rememberLongBatchSelectionState()
                    val trashKeys = remember(trash) { trash.mapTo(HashSet()) { it.transaction.id } }
                    BindBatchSelectionKeys(trashSelection, trashKeys)
                    BackHandler(enabled = trashSelection.active) { trashSelection.exit() }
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
                entry<CountRoute.AutomationSettings>(swipeDismiss = swipeBackDirection) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    val classificationRules by model.classificationRules.collectAsStateWithLifecycle()
                    val categoryAccountPrefs by model.categoryAccountPreferenceList.collectAsStateWithLifecycle()
                    SecondaryPage(title = "自动记账", onBack = { popBack() }) {
                        AutomationSettingsPage(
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
                entry<CountRoute.AutomationDrafts>(swipeDismiss = swipeBackDirection) {
                    val context = LocalContext.current
                    val app = remember(context) { context.applicationContext as? LedgerApplication }
                    val activeLedgerId = currentLedgerInstanceId.takeIf { it.isNotBlank() } ?: app?.currentLedgerInstanceId
                    val draftSelection = rememberStringBatchSelectionState()
                    val draftKeys = remember(pendingAutomationDrafts) { pendingAutomationDrafts.mapTo(HashSet()) { it.id } }
                    BindBatchSelectionKeys(draftSelection, draftKeys)
                    BackHandler(enabled = draftSelection.active) { draftSelection.exit() }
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
                            selectionMode = draftSelection.active,
                            selectedIds = draftSelection.selectedKeys,
                            onToggleSelection = { draftSelection.toggle(it) },
                            onLongPressDraft = { if (!busy) draftSelection.enter(it) },
                        )
                    }
                }
                entry<CountRoute.AutomationDraft>(swipeDismiss = swipeBackDirection) { route ->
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
                    var latestPayload by remember(taskId) { mutableStateOf<AutomationDraftPayload?>(null) }
                    var finishedAction by remember(taskId) { mutableStateOf(false) }
                    var confirmDismiss by remember(taskId) { mutableStateOf(false) }
                    val stashAndBack: () -> Unit = {
                        if (!finishedAction) {
                            finishedAction = true
                            val currentTask = task
                            val editedPayload = latestPayload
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
                                    popBack()
                                } else {
                                    finishedAction = false
                                }
                            }
                        }
                    }
                    BackHandler(enabled = !confirmDismiss) { stashAndBack() }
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
                                    popBack()
                                    scope.launch { snackbar.showSnackbar("已确认入账") }
                                },
                                automationDraft = currentTask,
                                onDraftChanged = { latestPayload = it },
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
                                        finishedAction = true
                                        model.dismissAutomationDraft(currentTask.id, currentTask.version) {
                                            AutomationAlertDispatcher.dismissForTask(
                                                context.applicationContext,
                                                currentTask.id,
                                                activeLedgerId,
                                            )
                                            popBack()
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
                    SecondaryPage(title = if (route.id == null) "添加账户" else "编辑账户", onBack = { popBack() }) {
                        val id = route.id
                        val original = state.accounts.firstOrNull { it.id == id }
                        if (id != null && original == null) EmptyMessage("账户不存在", "请返回账户列表后重试。", topPadding = countTopPadding())
                        else AccountEditor(original, state, model, busy, showMessage, showUndo, onBack = { popBack() })
                    }
                }
                entry<CountRoute.AccountEntries>(swipeDismiss = swipeBackDirection) { route ->
                    val id = route.id
                    val account = state.accounts.firstOrNull { it.id == id }
                    val historyState = if (account != null) {
                        remember(account.id) { model.accountHistory(account.id) }.collectAsStateWithLifecycle()
                    } else null
                    val history = historyState?.value
                    val entries = remember(history) { history?.entries.orEmpty().map { it.summary } }
                    val batchSelection = rememberLongBatchSelectionState(account?.id)
                    val accountEntryKeys = remember(entries) { entries.mapTo(HashSet()) { it.transaction.id } }
                    BindBatchSelectionKeys(batchSelection, accountEntryKeys, loaded = history?.loaded == true)
                    BackHandler(enabled = batchSelection.active) { batchSelection.exit() }
                    SecondaryPage(
                        title = if (batchSelection.active) {
                            batchSelectionTitle(batchSelection.selectedKeys.size)
                        } else {
                            account?.name ?: "账户明细"
                        },
                        onBack = { popBack() },
                        navigationIcon = if (batchSelection.active) {
                            { BatchExitIconButton(onExit = { batchSelection.exit() }, enabled = !busy) }
                        } else null,
                        actions = {
                            if (batchSelection.active) {
                                val allSelected = entries.isNotEmpty() &&
                                    entries.all { it.transaction.id in batchSelection.selectedKeys }
                                BatchSelectAllIconButton(
                                    allSelected = allSelected,
                                    enabled = !busy && entries.isNotEmpty(),
                                    onToggleSelectAll = {
                                        batchSelection.toggleSelectAll(entries.map { it.transaction.id })
                                    },
                                )
                            } else if (account != null) {
                                CountGlassIconButton(onClick = { navigateTo(CountRoute.AccountEdit(account.id)) }, enabled = !busy) {
                                    Icon(MiuixIcons.Symbol.Edit.toImageVector(), contentDescription = "编辑账户", modifier = Modifier.size(28.dp))
                                }
                            }
                        },
                        floatingToolbar = {
                            val selectedTxs = remember(entries, batchSelection.selectedKeys, batchSelection.active) {
                                if (!batchSelection.active) emptyList()
                                else entries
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
                            val limit by remember(account.id) { model.historyLimit(account.id) }.collectAsStateWithLifecycle()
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
                    SecondaryPage(title = "记一笔", recordingSnackbar = true, onBack = { popBack() }, actions = {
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
                            done = finishRecording,
                            initialDate = initialDate,
                        )
                    }
                }
                entry<CountRoute.AdjustmentNew>(swipeDismiss = swipeBackDirection) {
                    SecondaryPage(title = "余额调整", recordingSnackbar = true, onBack = { popBack() }) {
                        ExpenseEditor(state, model, busy, "ADJUSTMENT", {}, done = {
                            while (backStack.size > 1 && backStack.last() !is CountRoute.ExpenseNew) {
                                backStack.removeAt(backStack.lastIndex)
                            }
                            finishRecording()
                        })
                    }
                }
                entry<CountRoute.Calendar>(swipeDismiss = swipeBackDirection) {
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
                                modifier = Modifier.testTag("日历记账"),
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
                entry<CountRoute.History>(swipeDismiss = swipeBackDirection) { route ->
                    val requestFocus = route.focusSearch
                    var searchBarVisible by rememberSaveable(route) { mutableStateOf(requestFocus) }
                    var searchExpanded by rememberSaveable(route) { mutableStateOf(requestFocus) }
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
                    val focusManager = LocalFocusManager.current
                    val keyboard = LocalSoftwareKeyboardController.current
                    val batchSelection = rememberLongBatchSelectionState(route)
                    val historyEntryKeys = remember(displayedEntries) { displayedEntries.mapTo(HashSet()) { it.transaction.id } }
                    BindBatchSelectionKeys(batchSelection, historyEntryKeys)
                    BackHandler(enabled = batchSelection.active) { batchSelection.exit() }
                    SecondaryPage(
                        title = if (batchSelection.active) {
                            batchSelectionTitle(batchSelection.selectedKeys.size)
                        } else {
                            "全部账单"
                        },
                        onBack = { popBack() },
                        navigationIcon = if (batchSelection.active) {
                            { BatchExitIconButton(onExit = { batchSelection.exit() }, enabled = !busy) }
                        } else null,
                        actions = {
                            if (batchSelection.active) {
                                val allSelected = displayedEntries.isNotEmpty() &&
                                    displayedEntries.all { it.transaction.id in batchSelection.selectedKeys }
                                BatchSelectAllIconButton(
                                    allSelected = allSelected,
                                    enabled = !busy && displayedEntries.isNotEmpty(),
                                    onToggleSelectAll = {
                                        batchSelection.toggleSelectAll(displayedEntries.map { it.transaction.id })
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
                            val selectedTxs = remember(displayedEntries, batchSelection.selectedKeys, batchSelection.active) {
                                if (!batchSelection.active) emptyList()
                                else displayedEntries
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
                entry<CountRoute.PendingExpenses>(swipeDismiss = swipeBackDirection) {
                    SecondaryPage(title = "待回款", onBack = { popBack() }) {
                        PendingExpensesPage(pendingExpenses, state, onExpense = { navigateTo(CountRoute.TransactionDetail(it)) },
                            onReceive = { id, type -> navigateTo(CountRoute.TransactionSettlementNew(id, type)) })
                    }
                }
                entry<CountRoute.PendingReceipts>(swipeDismiss = swipeBackDirection) {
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
                        if (detail == null || detail?.transaction?.id != id) {
                            loaded = false
                        }
                        detailError = null
                        try { detail = id?.let { model.transactionDetail(it) } }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (error: Exception) { detailError = error.message ?: "账单读取失败" }
                        loaded = true
                    }
                    SecondaryPage(title = "账单详情", onBack = { popBack() }, actions = {
                        if (detail?.transaction?.type in listOf("EXPENSE", "INCOME", "TRANSFER", "ADJUSTMENT", "REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT")) {
                            CountGlassIconButton(onClick = { navigateTo(CountRoute.TransactionEdit(id)) }, enabled = !busy) {
                                Icon(MiuixIcons.Symbol.Edit.toImageVector(), contentDescription = "编辑账单", modifier = Modifier.size(28.dp))
                            }
                            CountGlassMenu(entry = DropdownEntry(items = listOf(
                                DropdownItem(text = "删除账单", onClick = {
                                    detail?.transaction?.let { transaction ->
                                        model.softDelete(transaction.id, transaction.version) {
                                            popBack()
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
                            onUpdateCase = { kind, version, amount -> id?.let { model.updateSettlementExpected(it, kind, version, amount) } },
                            onSetCaseClosed = { kind, version, closed -> id?.let { model.setSettlementClosed(it, kind, version, closed) } },
                            onRemoveCase = { kind, version -> id?.let { model.removeSettlementCase(it, kind, version) } },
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
                        try { detail = id?.let { model.transactionDetail(it) } }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (error: Exception) { readError = error.message }
                        loaded = true
                    }
                    SecondaryPage(title = "归类为普通收入", onBack = { popBack() }) {
                        val current = detail
                        if (!loaded) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        else if (current == null || current.transaction.type !in receiptTypes)
                            EmptyMessage("到账不可用", readError ?: "请返回到账详情后重试。", topPadding = countTopPadding())
                        else ReceiptIncomePage(current, state, busy) { category, amount ->
                            model.setReceiptIncome(current.transaction.id, current.transaction.version, category, amount) { popBack() }
                        }
                    }
                }
                entry<CountRoute.TransactionAllocations>(swipeDismiss = swipeBackDirection) { route ->
                    val id = route.id
                    val detailRevision by model.detailRevision.collectAsStateWithLifecycle()
                    var receipt by remember(id) { mutableStateOf<dev.count.ledger.data.TransactionDetail?>(null) }
                    var expenseOptions by remember(id) { mutableStateOf<List<ReceiptExpenseOption>>(emptyList()) }
                    var selectableOptions by remember(id) { mutableStateOf<List<ReceiptExpenseOption>>(emptyList()) }
                    var loaded by remember(id) { mutableStateOf(false) }
                    LaunchedEffect(id, detailRevision) {
                        loaded = false
                        receipt = id?.let { model.transactionDetail(it) }
                        val currentReceipt = receipt
                        val allOptions = currentReceipt?.let { model.receiptExpenseOptions() }.orEmpty()
                        expenseOptions = allOptions
                        selectableOptions = currentReceipt?.let {
                            filterReceiptExpenseOptions(allOptions, it.transaction.type)
                        }.orEmpty()
                        loaded = true
                    }
                    SecondaryPage(title = "管理分配", onBack = { popBack() }) {
                        val current = receipt
                        if (!loaded) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        else if (current == null || current.transaction.type !in listOf("REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT"))
                            EmptyMessage("到账不可用", "请返回到账详情后重试。", topPadding = countTopPadding())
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
                            selectableOptions = selectableOptions)
                    }
                }
                entry<CountRoute.TransactionReceiptNew>(swipeDismiss = swipeBackDirection) { route ->
                    val expenseId = route.id
                    var expense by remember(expenseId) { mutableStateOf<dev.count.ledger.data.TransactionDetail?>(null) }
                    var loaded by remember(expenseId) { mutableStateOf(false) }
                    LaunchedEffect(expenseId) {
                        expense = expenseId?.let { model.transactionDetail(it) }
                        loaded = true
                    }
                    SecondaryPage(title = "退款 / 商品返利", recordingSnackbar = true, onBack = { popBack() }) {
                        if (!loaded) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        else if (expense?.transaction?.type != "EXPENSE") EmptyMessage("原消费不可用", "请返回消费详情后重试。", topPadding = countTopPadding())
                        else ReceiptEditor(state, model, busy, expense, null, done = { popBack() })
                    }
                }
                entry<CountRoute.TransactionSettlementNew>(swipeDismiss = swipeBackDirection) { route ->
                    val expenseId = route.id
                    var expense by remember(expenseId) { mutableStateOf<dev.count.ledger.data.TransactionDetail?>(null) }
                    var loaded by remember(expenseId) { mutableStateOf(false) }
                    LaunchedEffect(expenseId) {
                        expense = expenseId?.let { model.transactionDetail(it) }
                        loaded = true
                    }
                    SecondaryPage(title = "报销 / AA 到账", recordingSnackbar = true, onBack = { popBack() }) {
                        val currentExpense = expense
                        if (!loaded) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        else if (currentExpense?.transaction?.type != "EXPENSE") EmptyMessage("原消费不可用", "请返回消费详情后重试。", topPadding = countTopPadding())
                        else if (currentExpense.settlementCases.none { it.value.status == "OPEN" })
                            EmptyMessage("尚无进行中的结算事项", "请先返回消费详情开启待报销或待 AA 事项。", topPadding = countTopPadding())
                        else ReceiptEditor(state, model, busy, currentExpense, null, done = { popBack() },
                            settlementOnly = true, initialReceiptType = route.type)
                    }
                }
                entry<CountRoute.TransactionEdit>(swipeDismiss = swipeBackDirection) { route ->
                    val id = route.id
                    var editing by remember(id) { mutableStateOf<dev.count.ledger.data.TransactionDetail?>(null) }
                    var adjustmentTarget by remember(id) { mutableStateOf<Long?>(null) }
                    var editError by remember(id) { mutableStateOf<String?>(null) }
                    var loaded by remember(id) { mutableStateOf(false) }
                    var editType by rememberSaveable(id) { mutableStateOf<String?>(null) }
                    LaunchedEffect(id) {
                        try {
                            editing = id?.let { model.transactionDetail(it) }
                            editing?.takeIf { it.transaction.type == "ADJUSTMENT" }?.let { detail ->
                                val entry = detail.entries.single()
                                adjustmentTarget = Math.addExact(requireNotNull(model.adjustmentBeforeBalance(
                                    entry.accountId, detail.transaction.occurredAt, detail.transaction.id, entry.id)), entry.deltaMinor)
                            }
                        } catch (error: Exception) { editError = error.message ?: "账单读取失败" }
                        loaded = true
                    }
                    SecondaryPage(recordingSnackbar = true, title = if (editing?.transaction?.type == "ADJUSTMENT") "编辑余额调整" else "编辑账单",
                        onBack = { popBack() }) {
                        val current = editing
                        if (!loaded) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        else if (current == null || editError != null ||
                            current.transaction.type !in listOf("EXPENSE", "INCOME", "TRANSFER", "ADJUSTMENT", "REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT") ||
                            (current.transaction.type == "ADJUSTMENT" && adjustmentTarget == null))
                            EmptyMessage("账单不可编辑", editError ?: "请返回详情页后重试。", topPadding = countTopPadding())
                        else ExpenseEditor(state, model, busy,
                            editType ?: current.transaction.type.let { if (it in receiptTypes) "RECEIPT" else it },
                            { editType = it }, done = finishRecording, editing = current,
                            initialAdjustmentTarget = adjustmentTarget, onManageConversion = { popBack() },
                            onManageAllocations = { txId -> navigateTo(CountRoute.TransactionAllocations(txId)) })
                    }
                }
                entry<CountRoute.Backup>(swipeDismiss = swipeBackDirection) {
                    SecondaryPage(title = "备份与恢复", onBack = { popBack() }) {
                        BackupSettingsScreen(
                            recentBackups = recentBackups,
                            onShowMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                        )
                    }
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
                                LazyColumn(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(top = 12.dp, bottom = 12.dp + countBottomPadding())) {
                                    if (roots.isEmpty()) item { EmptyMessage("还没有分类", "添加常用分类，也可以直接使用一级分类。") }
                                    roots.forEach { parent ->
                                        val pinnedIds = if (pageDirection == "EXPENSE") state.pinnedExpenseCategoryIds else state.pinnedIncomeCategoryIds
                                        val parentPinned = parent.id in pinnedIds
                                        item(key = "root-${parent.id}") { CategoryRow(parent, null, parentPinned,
                                            pinEnabled = !busy && (!parent.archived || parentPinned),
                                            { navigateTo(CountRoute.CategoryEdit(parent.id, pageDirection)) }, { model.toggleCategoryPinned(pageDirection, parent.id) }) }
                                        items(state.categories.filter { it.parentId == parent.id }, key = { it.id }) { child ->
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
                    SecondaryPage(title = if (route.id == null) "添加分类" else "编辑分类", onBack = { popBack() }) {
                        val id = route.id
                        val original = state.categories.firstOrNull { it.id == id }
                        if (id != null && original == null) EmptyMessage("分类不存在", "请返回分类列表后重试。", topPadding = countTopPadding())
                        else CategoryEditor(original, route.direction, state, model, busy, showMessage, showUndo) { popBack() }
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
                          topBarBottomContent: @Composable () -> Unit = {},
                          floatingActionButton: @Composable () -> Unit = {},
                          floatingToolbar: @Composable () -> Unit = {},
                          content: @Composable () -> Unit) {
    val backdrop = rememberCountBackdrop()
    val backgroundColor = MiuixTheme.colorScheme.surface
    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = backgroundColor,
        topBar = {
            GlassTopAppBar(title = title,
                expandable = false,
                backdrop = backdrop,
                progressiveBlur = true,
                scrollBehavior = scrollBehavior,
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
            CompositionLocalProvider(LocalCountPagePadding provides padding) { content() }
        }
    }
}

@Composable
private fun TrashPage(
    trash: List<LedgerEntrySummary>,
    state: FoundationState,
    model: FoundationViewModel,
    busy: Boolean,
    selectionMode: Boolean = false,
    selectedIds: Set<Long> = emptySet(),
    onToggleSelection: ((Long) -> Unit)? = null,
    onLongPressTransaction: ((Long) -> Unit)? = null,
    onShowMessage: (String) -> Unit = {},
) {
    var selected by remember { mutableStateOf<LedgerEntrySummary?>(null) }
    var selectedDelete by remember { mutableStateOf<LedgerEntrySummary?>(null) }
    var dates by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    var amounts by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    var formError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var receiptImpact by remember { mutableStateOf<List<dev.count.ledger.data.ReceiptImpact>>(emptyList()) }
    var impactLoaded by remember { mutableStateOf(false) }
    var impactError by remember { mutableStateOf(false) }
    fun triggerRestore(entry: LedgerEntrySummary) {
        val accountIds = listOfNotNull(entry.transferFromAccountId, entry.transferToAccountId)
            .ifEmpty { listOfNotNull(entry.singleAccountId) }
        val affected = accountIds.distinct().mapNotNull { id -> state.accounts.firstOrNull { it.id == id } }
        val needingOpening = affected.filter { entry.transaction.occurredAt < it.openingAt }
        if (needingOpening.isEmpty()) {
            model.restore(entry.transaction.id, entry.transaction.version, emptyMap()) {
                onShowMessage("已恢复账单")
            }
        } else {
            selected = entry
            dates = emptyMap()
            amounts = emptyMap()
            formError = null
        }
    }
    LazyColumn(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical().testTag("回收站列表"),
        contentPadding = secondaryContentPadding(extraBottom = if (selectionMode) BatchToolbarHeight else 0.dp),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
        if (trash.isEmpty()) item {
            Card(insideMargin = PaddingValues(0.dp)) {
                BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "回收站为空")
            }
        }
        items(trash.chunked(30), key = { it.first().transaction.id }) { group ->
            Card(insideMargin = PaddingValues(0.dp)) {
                group.forEachIndexed { index, entry ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                    val txId = entry.transaction.id
                    TransactionRow(
                        entry = entry,
                        state = state,
                        showDate = true,
                        onClick = {
                            if (selectionMode) {
                                onToggleSelection?.invoke(txId)
                            } else {
                                triggerRestore(entry)
                            }
                        },
                        onLongClick = onLongPressTransaction?.let { cb -> { cb(txId) } },
                        selectionMode = selectionMode,
                        selected = txId in selectedIds,
                        trailingAction = if (selectionMode) null else {
                            {
                                CountGlassMenu(enabled = !busy, entry = DropdownEntry(items = listOf(
                                    DropdownItem(text = "恢复账单", onClick = { triggerRestore(entry) }),
                                    DropdownItem(text = "永久删除", onClick = {
                                        scope.launch {
                                            receiptImpact = emptyList()
                                            impactLoaded = false
                                            impactError = false
                                            try {
                                                receiptImpact = model.receiptImpact(entry.transaction.id)
                                                impactLoaded = true
                                            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                            catch (_: Exception) { impactError = true }
                                            selectedDelete = entry
                                        }
                                    }),
                                ))) {
                                    Icon(MiuixIcons.Symbol.More.toImageVector(), contentDescription = "回收站账单操作", modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize))
                                }
                            }
                        },
                    )
                }
            }
        }
    }
    selected?.let { entry ->
        val accountIds = listOfNotNull(entry.transferFromAccountId, entry.transferToAccountId)
            .ifEmpty { listOfNotNull(entry.singleAccountId) }
        val affected = accountIds.distinct().mapNotNull { id -> state.accounts.firstOrNull { it.id == id } }
        val needingOpening = affected.filter { entry.transaction.occurredAt < it.openingAt }
        CountGlassDialog(show = true, title = "恢复账单",
            summary = if (needingOpening.isEmpty()) "恢复后账单将回到原交易日期，并重新计入账户余额。关联分配会按来源全部候选重新核验；冲突候选不会重复抵扣。"
                else "交易早于账户当前期初。请确认更早的新期初日期及该日开始前的余额；关联分配将重新核验。",
            onDismissRequest = { selected = null }) {
            Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                needingOpening.forEach { account ->
                    Text(account.name)
                    FormText(dates[account.id].orEmpty(), { dates = dates + (account.id to it) }, "${account.name}新期初日期")
                    FormText(amounts[account.id].orEmpty(), { amounts = amounts + (account.id to it) },
                        "${account.name}新期初余额", KeyboardType.Decimal)
                }
                formError?.let { Text(it, color = MiuixTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.SpaceBetween) {
                    CountDialogButton(text = "取消", onClick = { selected = null }, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(20.dp))
                    CountDialogButton(text = "确认恢复", enabled = !busy, role = GlassDialogButtonRole.Primary,
                        modifier = Modifier.weight(1f), onClick = {
                            try {
                                check(affected.size == accountIds.distinct().size &&
                                    affected.size == if (entry.transaction.type == "TRANSFER") 2 else 1) { "账单账户不存在" }
                                val openings = needingOpening.associate { account ->
                                    val date = LocalDate.parse(requireNotNull(dates[account.id]) { "请填写新期初日期" })
                                        .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                                    require(date < account.openingAt && date <= entry.transaction.occurredAt) { "新期初须早于原期初且不晚于交易" }
                                    account.id to OpeningConfirmation(account.version, date,
                                        Money.parse(requireNotNull(amounts[account.id]) { "请填写新期初余额" }))
                                }
                                model.restore(entry.transaction.id, entry.transaction.version, openings) { selected = null }
                            } catch (error: Exception) { formError = error.message ?: "请检查期初信息" }
                        })
                }
            }
        }
    }
    selectedDelete?.let { entry ->
        val receiptSummary = receiptImpact.joinToString("；") { receipt ->
            receipt.receiptDisplayLabel(hidden = false)
        }
        CountGlassDialog(show = true, title = "永久删除账单",
            summary = "删除后不可恢复，仅清除本单及关联候选，不影响已保留的真实到账与当前余额。" +
                if (impactError) " 关联信息读取失败，请关闭后重试。"
                else if (!impactLoaded) " 正在核对关联到账…"
                else if (receiptSummary.isNotEmpty()) " 关联到账：$receiptSummary。" else "",
            onDismissRequest = { selectedDelete = null }) {
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                CountDialogButton(text = "取消", onClick = { selectedDelete = null }, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(20.dp))
                CountDialogButton(text = "确认永久删除", enabled = !busy && impactLoaded,
                    role = GlassDialogButtonRole.Destructive, modifier = Modifier.weight(1f), onClick = {
                        model.permanentlyDelete(entry.transaction.id, entry.transaction.version) { selectedDelete = null }
                    })
            }
        }
    }
}

@Composable
private fun AccountEditor(
    original: Account?,
    state: FoundationState,
    model: FoundationViewModel,
    busy: Boolean,
    onShowMessage: (String) -> Unit,
    onShowUndo: (String, () -> Unit) -> Unit,
    onBack: () -> Unit,
) {
    var name by rememberSaveable(original?.id) { mutableStateOf(original?.name ?: "") }
    var type by rememberSaveable(original?.id) { mutableStateOf(original?.accountType ?: "CASH") }
    var amount by rememberSaveable(original?.id) { mutableStateOf(original?.let { Money.format(it.openingMinor) } ?: "0.00") }
    var date by rememberSaveable(original?.id) { mutableStateOf(original?.let { Instant.ofEpochMilli(it.openingAt).atZone(ZoneId.systemDefault()).toLocalDate().toString() } ?: LocalDate.now().toString()) }
    var icon by rememberSaveable(original?.id) { mutableStateOf(original?.iconKey ?: "cash") }
    var sort by rememberSaveable(original?.id) { mutableStateOf((original?.sortOrder ?: 0).toString()) }
    var localError by remember { mutableStateOf<String?>(null) }
    var lastPresetName by rememberSaveable(original?.id) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().imePadding().scrollEndHaptic().overScrollVertical()
        .verticalScroll(rememberScrollState()).navigationBarsPadding()
        .padding(start = CountUiDefaults.PagePadding, end = CountUiDefaults.PagePadding, top = countTopPadding() + CountUiDefaults.SectionSpacing),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
        FormText(name, { name = it }, "账户名称")
        AccountTypeField(type) { selectedType, preset ->
            type = selectedType
            if (preset != null) {
                if (name.isBlank() || name == lastPresetName) name = preset.name
                lastPresetName = preset.name
                icon = preset.iconKey
            }
        }
        val openingLocked = original != null && original.id in state.accountsWithEntries
        val openingHidden = original != null && !openingLocked && state.hidden
        if (openingLocked || openingHidden) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "期初金额",
                    endActions = { Text(if (state.hidden) "****" else amount, style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantActions) })
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "期初日期",
                    endActions = { Text(date, style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantActions) })
            }
            Text(
                if (openingLocked) "已有账单不可改期初，请用余额调整。"
                else "隐藏余额时不可改期初。",
                style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        } else {
            FormText(amount, { amount = it }, "期初金额", KeyboardType.Decimal)
            DateTimePickerField(date, "期初日期", includeTime = false, onValueChange = { date = it })
            Text("不含该日及之后交易", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        IconPickerField("图标", icon, defaultGroup = "银行与支付") { icon = it }
        FormText(sort, { value ->
            sort = value
            localError = if (value.toIntOrNull() == null) localError else null
        }, "排序", KeyboardType.Number)
        localError?.let { Text(it, color = MiuixTheme.colorScheme.error) }
        Button(colors = ButtonDefaults.buttonColorsPrimary(), onClick = {
            val order = sort.toIntOrNull()
            if (order == null) localError = "排序请填写整数"
            else {
                localError = null
                val saveAmount = if (openingHidden) Money.format(original.openingMinor) else amount
                val saveDate = if (openingHidden) {
                    Instant.ofEpochMilli(original.openingAt).atZone(ZoneId.systemDefault()).toLocalDate().toString()
                } else date
                model.saveAccount(
                    original = original,
                    name = name,
                    type = type,
                    amount = saveAmount,
                    date = saveDate,
                    icon = icon,
                    sort = order,
                    preserveOpening = openingLocked || openingHidden,
                    done = onBack,
                )
            }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("保存") }
        if (original != null) Button(onClick = {
            if (original.archived) {
                model.archive(original) {
                    onBack()
                    onShowMessage("已启用账户「${original.name}」")
                }
            } else {
                model.archive(original) {
                    onBack()
                    onShowUndo("已停用账户「${original.name}」") {
                        model.archive(original.copy(version = Math.addExact(original.version, 1L), archived = true)) {}
                    }
                }
            }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (original.archived) "启用账户" else "停用账户")
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun CategoryEditor(
    original: Category?,
    initialDirection: String,
    state: FoundationState,
    model: FoundationViewModel,
    busy: Boolean,
    onShowMessage: (String) -> Unit,
    onShowUndo: (String, () -> Unit) -> Unit,
    onBack: () -> Unit,
) {
    var name by rememberSaveable(original?.id) { mutableStateOf(original?.name ?: "") }
    var direction by rememberSaveable(original?.id) { mutableStateOf(original?.direction ?: initialDirection) }
    var parent by rememberSaveable(original?.id) { mutableStateOf(original?.parentId?.toString() ?: "none") }
    var icon by rememberSaveable(original?.id) { mutableStateOf(original?.iconKey ?: "other") }
    var sort by rememberSaveable(original?.id) { mutableStateOf((original?.sortOrder ?: 0).toString()) }
    var localError by remember { mutableStateOf<String?>(null) }
    val hasChildren = original != null && state.categories.any { it.parentId == original.id }
    var directionLockReason by remember(original?.id, hasChildren) {
        mutableStateOf<String?>(if (hasChildren) "已有二级分类，不能修改收支方向" else null)
    }
    LaunchedEffect(original?.id, hasChildren) {
        directionLockReason = if (original == null) null else model.categoryDirectionLockReason(original.id)
    }
    val parents = listOf("none" to "无，作为一级分类") + state.categories.filter { it.parentId == null && it.direction == direction && !it.archived && it.id != original?.id }.map { it.id.toString() to it.name }
    Column(Modifier.fillMaxSize().imePadding().scrollEndHaptic().overScrollVertical()
        .verticalScroll(rememberScrollState()).navigationBarsPadding()
        .padding(start = CountUiDefaults.PagePadding, end = CountUiDefaults.PagePadding, top = countTopPadding() + CountUiDefaults.SectionSpacing),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
        FormText(name, { name = it }, "分类名称")
        val lockReason = directionLockReason
        if (lockReason != null) {
            Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "方向",
                    summary = "${if (direction == "EXPENSE") "支出" else "收入"}（$lockReason）",
                )
            }
        } else {
            ChoiceField("方向", direction, listOf("EXPENSE" to "支出", "INCOME" to "收入")) { direction = it; parent = "none" }
        }
        if (hasChildren) {
            Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "上级分类",
                    summary = "一级分类（已有二级分类，不能设为下级）",
                )
            }
        } else {
            ChoiceField("上级分类", parent, parents) { parent = it }
        }
        IconPickerField("图标", icon, defaultGroup = "推荐") { icon = it }
        FormText(sort, { sort = it; if (it.toIntOrNull() != null) localError = null }, "排序", KeyboardType.Number)
        localError?.let { Text(it, color = MiuixTheme.colorScheme.error) }
        Button(colors = ButtonDefaults.buttonColorsPrimary(), onClick = {
            val order = sort.toIntOrNull()
            if (order == null) localError = "排序请填写整数"
            else model.saveCategory(original, name, direction, parent.toLongOrNull(), icon, order, onBack)
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("保存") }
        if (original != null) Button(onClick = {
            if (original.archived) {
                model.archive(original) {
                    onBack()
                    onShowMessage("已启用分类「${original.name}」")
                }
            } else {
                model.archive(original) {
                    onBack()
                    onShowUndo("已停用分类「${original.name}」") {
                        model.archive(original.copy(archived = true)) {}
                    }
                }
            }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (original.archived) "启用分类" else "停用分类")
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable private fun EmptyMessage(title: String, message: String, topPadding: Dp = 0.dp) {
    Card(modifier = Modifier.fillMaxWidth().padding(top = topPadding), insideMargin = PaddingValues(0.dp)) {
        BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = title, summary = message)
    }
}
internal fun badgeIcon(key: String?): androidx.compose.ui.graphics.vector.ImageVector = BadgeIcons.resolve(key)

@Composable internal fun BadgeTile(key: String?, type: String? = null, colorArgb: Int? = null) {
    val isDark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    val effectiveColorArgb = colorArgb ?: BadgeIcons.brandColorArgb(key, darkTheme = isDark)
    val background = when {
        type == "ADJUSTMENT" -> MiuixTheme.colorScheme.surfaceContainerHigh
        effectiveColorArgb != null -> androidx.compose.ui.graphics.Color(effectiveColorArgb).copy(alpha = if (isDark) 0.18f else 0.13f)
        else -> MiuixTheme.colorScheme.tertiaryContainer
    }
    val tint = when {
        type == "ADJUSTMENT" -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        effectiveColorArgb != null -> androidx.compose.ui.graphics.Color(effectiveColorArgb)
        else -> MiuixTheme.colorScheme.onTertiaryContainer
    }
    Surface(color = background, shape = RoundedCornerShape(12.dp)) {
        Box(Modifier.size(CountUiDefaults.AccountBadgeSize), contentAlignment = Alignment.Center) {
            Icon(badgeIcon(key), contentDescription = null, tint = tint,
                modifier = Modifier.size(CountUiDefaults.AccountGlyphSize))
        }
    }
}
@Composable private fun CategoryRow(value: Category, parent: String?, pinned: Boolean, pinEnabled: Boolean, onClick: () -> Unit, onTogglePinned: () -> Unit) {
    Card(insideMargin = PaddingValues(0.dp)) {
        BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = value.name, startAction = { BadgeTile(value.iconKey) },
            summary = listOfNotNull(
                parent ?: "一级分类",
                "已停用".takeIf { value.archived },
                "已固定".takeIf { pinned },
            ).joinToString("　"),
            onClick = onClick, endActions = {
                CountGlassIconButton(onClick = onTogglePinned, enabled = pinEnabled, size = 40.dp, modifier = Modifier.testTag("固定分类-${value.id}")) {
                    Icon(MiuixIcons.Symbol.Pin.toImageVector(), contentDescription = if (pinned) "取消固定" else "固定常用分类",
                        tint = if (pinned) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(20.dp))
                }
            })
    }
}
@Composable internal fun FormText(value: String, change: (String) -> Unit, label: String,
                                   keyboard: KeyboardType = KeyboardType.Text, prominent: Boolean = false) {
    TextField(value, change, label = label, singleLine = true, modifier = Modifier.fillMaxWidth().testTag(label),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        textStyle = if (prominent) MiuixTheme.textStyles.title1 else MiuixTheme.textStyles.main)
}
@Composable private fun AccountTypeField(value: String, selected: (String, AccountPreset?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var holdDown by rememberSaveable { mutableStateOf(false) }
    var presetType by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val finish: (String, AccountPreset?) -> Unit = { type, preset -> selected(type, preset); open = false }
    val dismiss = { open = false }
    Card(insideMargin = PaddingValues(0.dp)) {
        BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "账户类型", summary = accountTypes.getValue(value), holdDownState = holdDown,
            endActions = { Icon(MiuixIcons.Symbol.ChevronForward.toImageVector(), contentDescription = null,
                modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(), tint = MiuixTheme.colorScheme.onSurfaceVariantSummary) },
            onClick = {
                focusManager.clearFocus()
                keyboard?.hide()
                presetType = null
                search = ""
                holdDown = true
                open = true
            })
    }
    val presetDistance = with(LocalDensity.current) { CountMotion.PageDistance.roundToPx() } *
        if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val presetTitle = presetType?.let { "${accountTypes.getValue(it)}预设" } ?: "账户类型"
    CountGlassBottomSheet(show = open, title = presetTitle,
        startAction = {
            if (presetType != null) CountGlassIconButton(onClick = { presetType = null; search = "" }) {
                Icon(MiuixIcons.Symbol.Back.toImageVector(), contentDescription = "返回账户类型",
                    modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize).mirrorInRtl())
            }
        }, onDismissRequest = dismiss, onDismissFinished = { holdDown = false }) {
        AnimatedContent(targetState = presetType, label = "账户预设层级", transitionSpec = {
            val distance = if (targetState == null) -presetDistance else presetDistance
            CountMotion.enter(distance) togetherWith CountMotion.exit(-distance)
        }) { currentType ->
            if (currentType == null) {
                ChoiceContent(accountTypes.toList(), "", {}, { type ->
                    if (accountPresets[type].isNullOrEmpty()) finish(type, null)
                    else { presetType = type; search = "" }
                }, dismiss, searchable = false)
            } else {
                val presets = accountPresets[currentType].orEmpty()
                Column {
                    BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = "自定义${accountTypes.getValue(currentType)}",
                        modifier = Modifier.testTag("自定义账户-$currentType"), onClick = { finish(currentType, null) })
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    ChoiceContent(
                        choices = presets.map { it.id to it.name },
                        search = search,
                        searchChanged = { search = it },
                        selected = { id -> finish(currentType, presets.first { it.id == id }) },
                        dismiss = dismiss,
                        searchable = true,
                        leadingPreview = { id -> presets.firstOrNull { it.id == id }?.let { BadgeTile(it.iconKey) } },
                    )
                }
            }
        }
    }
}
@Composable internal fun ChoiceField(label: String, value: String, choices: List<Pair<String, String>>,
                                      inCard: Boolean = true, modifier: Modifier = Modifier,
                                      compact: Boolean = false, trigger: (@Composable (() -> Unit) -> Unit)? = null,
                                      leadingPreview: (@Composable (String) -> Unit)? = null,
                                      preference: Boolean = false,
                                      selected: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var holdDown by rememberSaveable(label) { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val choose: (String) -> Unit = { selected(it); open = false }
    val dismiss = { open = false }
    val openPicker = {
        focusManager.clearFocus()
        keyboard?.hide()
        search = ""
        holdDown = true
        open = true
    }
    val displayValue = choices.firstOrNull { it.first == value }?.second ?: "请选择"
    val row: @Composable () -> Unit = {
        if (compact) CompactFormChoice(label, displayValue, holdDown, onClick = openPicker)
        else if (preference) ArrowPreference(
            insideMargin = CountUiDefaults.RowPadding,
            title = label,
            summary = displayValue,
            holdDownState = holdDown,
            onClick = openPicker,
        )
        else BasicComponent(
            insideMargin = CountUiDefaults.RowPadding,
            title = label,
            summary = displayValue,
            startAction = if (leadingPreview != null) ({ leadingPreview(value) }) else null,
            holdDownState = holdDown,
            endActions = { FormChoiceChevron() },
            onClick = openPicker,
        )
    }
    when {
        trigger != null -> trigger(openPicker)
        inCard -> Card(modifier = modifier, insideMargin = PaddingValues(0.dp)) { row() }
        else -> Box(modifier) { row() }
    }
    CountGlassBottomSheet(show = open, title = label, onDismissRequest = dismiss, onDismissFinished = { holdDown = false }) {
        ChoiceContent(choices, search, { search = it }, choose, dismiss, searchable = choices.size > 10, leadingPreview = leadingPreview)
    }
}
@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ChoiceContent(choices: List<Pair<String, String>>, search: String, searchChanged: (String) -> Unit,
                                      selected: (String) -> Unit, dismiss: () -> Unit, searchable: Boolean,
                                      leadingPreview: (@Composable (String) -> Unit)? = null) {
    var searchExpanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (searchable) CountSearchBar(
            query = search,
            onQueryChange = { next ->
                searchChanged(next)
                if (next.isNotEmpty() && !searchExpanded) searchExpanded = true
            },
            expanded = searchExpanded,
            onExpandedChange = { searchExpanded = it },
            inputModifier = Modifier.testTag("选项搜索"),
            label = "搜索",
        )
        LazyColumn(Modifier.heightIn(max = 360.dp).scrollEndHaptic().overScrollVertical().testTag("选项列表")) {
            items(choices.filter { it.second.contains(search, true) || it.first.contains(search, true) }, key = { it.first }) { item ->
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = item.second,
                    startAction = if (leadingPreview != null) ({ leadingPreview(item.first) }) else null,
                    onClick = { selected(item.first) },
                    modifier = Modifier.testTag("选项-${item.first}"),
                )
            }
        }
        TextButton(text = "取消", onClick = dismiss, modifier = Modifier.fillMaxWidth())
    }
}
