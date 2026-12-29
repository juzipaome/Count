package dev.count.ledger.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.count.ledger.automation.AutomationAlertDispatcher
import dev.count.ledger.core.Money
import dev.count.ledger.data.BatchPermanentDeleteImpact
import dev.count.ledger.data.BusinessTransaction
import dev.count.ledger.data.LedgerEntrySummary
import dev.count.ledger.data.OpeningConfirmation
import dev.count.ledger.data.RecognitionTask
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbar
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbarDefaults
import top.yukonga.miuix.kmp.glass.GlassTabRow
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Prohibit
import top.yukonga.miuix.kmp.icon.symbol.SelectAll
import top.yukonga.miuix.kmp.icon.symbol.Tags
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.icon.symbol.Undo
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val BatchToolbarHeight = 76.dp

@Stable
internal class BatchSelectionState<K : Any>(
    initialActive: Boolean = false,
    initialKeys: Set<K> = emptySet(),
) {
    var active by mutableStateOf(initialActive)
        private set

    var selectedKeys by mutableStateOf(initialKeys)
        private set

    fun enter(initialKey: K) {
        active = true
        selectedKeys = setOf(initialKey)
    }

    fun toggle(key: K) {
        if (!active) return
        selectedKeys = if (key in selectedKeys) selectedKeys - key else selectedKeys + key
    }

    fun toggleSelectAll(allKeys: Collection<K>) {
        if (!active || allKeys.isEmpty()) return
        val allSet = allKeys.toSet()
        selectedKeys = if (allSet.all { it in selectedKeys }) emptySet() else allSet
    }

    fun retainOnly(validKeys: Set<K>) {
        if (!active) return
        val filtered = selectedKeys.intersect(validKeys)
        if (filtered != selectedKeys) {
            selectedKeys = filtered
        }
    }

    fun exit() {
        active = false
        selectedKeys = emptySet()
    }
}

@Composable
internal fun rememberLongBatchSelectionState(vararg keys: Any?): BatchSelectionState<Long> {
    val saver = listSaver<BatchSelectionState<Long>, Long>(
        save = { state ->
            listOf(if (state.active) 1L else 0L) + state.selectedKeys.toList()
        },
        restore = { restored ->
            val isActive = restored.firstOrNull() == 1L
            val selected = restored.drop(1).toSet()
            BatchSelectionState(isActive, selected)
        },
    )
    return rememberSaveable(*keys, saver = saver) { BatchSelectionState() }
}

@Composable
internal fun rememberStringBatchSelectionState(vararg keys: Any?): BatchSelectionState<String> {
    val saver = listSaver<BatchSelectionState<String>, String>(
        save = { state ->
            listOf(if (state.active) "1" else "0") + state.selectedKeys.toList()
        },
        restore = { restored ->
            val isActive = restored.firstOrNull() == "1"
            val selected = restored.drop(1).toSet()
            BatchSelectionState(isActive, selected)
        },
    )
    return rememberSaveable(*keys, saver = saver) { BatchSelectionState() }
}

@Composable
internal fun <K : Any> BindBatchSelectionKeys(
    selection: BatchSelectionState<K>,
    validKeys: Set<K>,
    loaded: Boolean = true,
) {
    var settled by remember(selection) { mutableStateOf(false) }
    LaunchedEffect(selection.active, validKeys, loaded) {
        if (!selection.active) {
            settled = false
            return@LaunchedEffect
        }
        if (!loaded) return@LaunchedEffect
        if (validKeys.isNotEmpty()) {
            settled = true
            selection.retainOnly(validKeys)
        } else if (settled) {
            selection.retainOnly(emptySet())
        } else {
            delay(300)
            settled = true
            selection.retainOnly(validKeys)
        }
    }
}

internal fun batchSelectionTitle(selectedCount: Int, unit: String = "笔", emptyLabel: String = "选择账单"): String =
    if (selectedCount <= 0) emptyLabel else "已选 $selectedCount $unit"

@Composable
internal fun BatchExitIconButton(
    onExit: () -> Unit,
    enabled: Boolean = true,
) {
    CountGlassIconButton(
        onClick = onExit,
        enabled = enabled,
        modifier = Modifier.testTag("退出批量管理"),
    ) {
        Icon(
            MiuixIcons.Symbol.Close1.toImageVector(),
            contentDescription = "退出批量管理",
            modifier = Modifier.size(28.dp),
        )
    }
}

@Composable
internal fun BatchSelectAllIconButton(
    allSelected: Boolean,
    enabled: Boolean,
    onToggleSelectAll: () -> Unit,
) {
    CountGlassIconButton(
        onClick = onToggleSelectAll,
        enabled = enabled,
        modifier = Modifier
            .testTag("批量全选")
            .semantics {
                stateDescription = if (allSelected) "已全选" else "未全选"
            },
    ) {
        Icon(
            MiuixIcons.Symbol.SelectAll.toImageVector(),
            contentDescription = if (allSelected) "取消全选" else "全选",
            tint = if (allSelected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize),
        )
    }
}

@Composable
internal fun BatchFloatingToolbarShell(
    visible: Boolean = true,
    backdrop: Backdrop? = LocalCountBackdrop.current,
    content: @Composable () -> Unit,
) {
    // Follows Miuix v0.9.5-beta01 AppContent.kt FloatingToolbar + GlassFloatingToolbarDefaults.
    // Copyright 2025-2026 compose-miuix-ui contributors, Apache-2.0.
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        GlassFloatingToolbar(
            backdrop = backdrop,
            cornerRadius = GlassFloatingToolbarDefaults.CornerRadius,
            outSidePadding = GlassFloatingToolbarDefaults.OutSidePadding,
        ) {
            Row(
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("批量操作栏"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                content()
            }
        }
    }
}

@Composable
internal fun BatchToolbarAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    testTag: String,
    tint: Color = MiuixTheme.colorScheme.onSurface,
    muted: Boolean = false,
    mirrorInRtl: Boolean = false,
    onClick: () -> Unit,
) {
    val contentAlpha = when {
        !enabled -> 0.38f
        muted -> 0.55f
        else -> 1f
    }
    IconButton(
        onClick = onClick,
        enabled = enabled,
        cornerRadius = 24.dp,
        minWidth = 68.dp,
        minHeight = 48.dp,
        modifier = Modifier
            .alpha(contentAlpha)
            .testTag(testTag)
            .semantics {
                contentDescription = label
                if (!enabled) disabled()
            },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = if (mirrorInRtl) Modifier.size(22.dp).mirrorInRtl() else Modifier.size(22.dp),
            )
            Text(
                text = label,
                style = MiuixTheme.textStyles.footnote1,
                color = tint,
            )
        }
    }
}

internal enum class BatchCategoryEligibility {
    EMPTY,
    EXPENSE_ONLY,
    INCOME_ONLY,
    INELIGIBLE,
}

internal fun resolveBatchCategoryEligibility(transactions: List<BusinessTransaction>): BatchCategoryEligibility = when {
    transactions.isEmpty() -> BatchCategoryEligibility.EMPTY
    transactions.all { it.type == "EXPENSE" } -> BatchCategoryEligibility.EXPENSE_ONLY
    transactions.all { it.type == "INCOME" } -> BatchCategoryEligibility.INCOME_ONLY
    else -> BatchCategoryEligibility.INELIGIBLE
}

@Composable
internal fun TransactionBatchHost(
    visible: Boolean = true,
    selectedTransactions: List<BusinessTransaction>,
    state: FoundationState,
    model: FoundationViewModel,
    busy: Boolean,
    onExitSelection: () -> Unit,
    onShowMessage: (String) -> Unit,
    onShowUndo: (String, () -> Unit) -> Unit,
    backdrop: Backdrop? = LocalCountBackdrop.current,
) {
    val count = selectedTransactions.size
    val items = remember(selectedTransactions) {
        selectedTransactions.map { it.id to it.version }
    }
    val categoryEligibility = remember(selectedTransactions) {
        resolveBatchCategoryEligibility(selectedTransactions)
    }
    val categoryDirection = when (categoryEligibility) {
        BatchCategoryEligibility.EXPENSE_ONLY -> "EXPENSE"
        BatchCategoryEligibility.INCOME_ONLY -> "INCOME"
        else -> null
    }
    val selectableCategories = remember(state.categories, categoryDirection) {
        if (categoryDirection == null) emptyList()
        else filterSelectableCategories(state.categories, categoryDirection)
    }
    val commonCategoryId = remember(selectedTransactions, categoryDirection) {
        if (categoryDirection == null) null
        else selectedTransactions.map { it.categoryId }.distinct().singleOrNull()
    }
    val statsEligibleCount = remember(selectedTransactions) {
        selectedTransactions.count { it.type in setOf("EXPENSE", "INCOME") }
    }
    val budgetEligibleCount = remember(selectedTransactions) {
        selectedTransactions.count { it.type == "EXPENSE" }
    }

    var showExclusionSheet by remember { mutableStateOf(false) }

    LaunchedEffect(count) {
        if (count == 0) {
            showExclusionSheet = false
        }
    }

    BatchFloatingToolbarShell(visible = visible, backdrop = backdrop) {
        if (categoryDirection != null) {
            CategoryPickerField(
                label = "批量修改分类",
                selectedId = commonCategoryId,
                categories = selectableCategories,
                allCategories = state.categories,
                allowUncategorized = true,
                inCard = false,
                trigger = { openPicker ->
                    BatchToolbarAction(
                        icon = MiuixIcons.Symbol.Tags.toImageVector(),
                        label = "改分类",
                        enabled = !busy,
                        testTag = "批量改分类",
                        onClick = openPicker,
                    )
                },
            ) { chosenCategoryId ->
                model.updateCategoryBatch(items, categoryDirection, chosenCategoryId) {
                    onExitSelection()
                    onShowMessage("已更新 ${items.size} 笔账单分类")
                }
            }
        } else {
            BatchToolbarAction(
                icon = MiuixIcons.Symbol.Tags.toImageVector(),
                label = "改分类",
                enabled = !busy && count > 0,
                muted = count > 0,
                testTag = "批量改分类",
                onClick = {
                    onShowMessage("仅支持全为支出或全为收入的账单批量改分类")
                },
            )
        }

        BatchToolbarAction(
            icon = MiuixIcons.Symbol.Tune.toImageVector(),
            label = "计入设置",
            enabled = !busy && count > 0,
            muted = count > 0 && statsEligibleCount == 0 && budgetEligibleCount == 0,
            testTag = "批量计入设置",
            onClick = {
                if (statsEligibleCount == 0 && budgetEligibleCount == 0) {
                    onShowMessage("所选账单均不支持设置不计入收支或预算")
                } else {
                    showExclusionSheet = true
                }
            },
        )

        BatchToolbarAction(
            icon = MiuixIcons.Symbol.Delete.toImageVector(),
            label = "删除",
            enabled = !busy && count > 0,
            tint = MiuixTheme.colorScheme.error,
            testTag = "批量删除",
            onClick = {
                val deletedItems = items
                val restoreItems = deletedItems.map { (id, version) -> id to Math.addExact(version, 1L) }
                model.softDeleteBatch(deletedItems) {
                    onExitSelection()
                    onShowUndo("已将 ${deletedItems.size} 笔账单移入回收站") {
                        model.restoreBatch(restoreItems, emptyMap()) {
                            onShowMessage("已撤销删除 ${deletedItems.size} 笔账单")
                        }
                    }
                }
            },
        )
    }

    BatchExclusionSheet(
        show = showExclusionSheet && count > 0,
        statsEligibleCount = statsEligibleCount,
        budgetEligibleCount = budgetEligibleCount,
        totalCount = count,
        busy = busy,
        onDismissRequest = { showExclusionSheet = false },
        onApply = { excludeFromStats, excludeFromBudget ->
            showExclusionSheet = false
            model.updateExclusionFlagsBatch(items, excludeFromStats, excludeFromBudget) {
                onExitSelection()
                onShowMessage("已更新计入设置")
            }
        },
    )
}

@Composable
private fun BatchExclusionSheet(
    show: Boolean,
    statsEligibleCount: Int,
    budgetEligibleCount: Int,
    totalCount: Int,
    busy: Boolean,
    onDismissRequest: () -> Unit,
    onApply: (excludeFromStats: Boolean?, excludeFromBudget: Boolean?) -> Unit,
) {
    // 0 = 保持不变, 1 = 计入, 2 = 不计入
    var statsChoice by remember(show) { mutableIntStateOf(0) }
    var budgetChoice by remember(show) { mutableIntStateOf(0) }

    CountGlassBottomSheet(
        show = show,
        title = "批量计入设置",
        onDismissRequest = onDismissRequest,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (statsEligibleCount > 0) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (statsEligibleCount < totalCount) {
                            "统计收支（仅应用于 $statsEligibleCount 笔收支账单）"
                        } else {
                            "统计收支"
                        },
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    GlassTabRow(
                        tabs = listOf("保持不变", "计入收支", "不计入收支"),
                        selectedIndex = statsChoice,
                        onSelect = { statsChoice = it },
                        backdrop = null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("批量统计收支选项"),
                    )
                }
            }
            if (budgetEligibleCount > 0) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (budgetEligibleCount < totalCount) {
                            "预算消耗（仅应用于 $budgetEligibleCount 笔支出账单）"
                        } else {
                            "预算消耗"
                        },
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    GlassTabRow(
                        tabs = listOf("保持不变", "计入预算", "不计入预算"),
                        selectedIndex = budgetChoice,
                        onSelect = { budgetChoice = it },
                        backdrop = null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("批量预算消耗选项"),
                    )
                }
            }
            val nextStats: Boolean? = when (statsChoice) {
                1 -> false
                2 -> true
                else -> null
            }
            val nextBudget: Boolean? = when (budgetChoice) {
                1 -> false
                2 -> true
                else -> null
            }
            Button(
                onClick = { onApply(nextStats, nextBudget) },
                enabled = !busy && (nextStats != null || nextBudget != null),
                colors = ButtonDefaults.buttonColorsPrimary(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("应用批量计入设置"),
            ) {
                Text("应用设置")
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
internal fun DraftBatchHost(
    visible: Boolean = true,
    selectedDrafts: List<RecognitionTask>,
    model: FoundationViewModel,
    busy: Boolean,
    activeLedgerId: String?,
    onExitSelection: () -> Unit,
    onShowMessage: (String) -> Unit,
    backdrop: Backdrop? = LocalCountBackdrop.current,
) {
    val context = LocalContext.current
    val count = selectedDrafts.size
    var confirmDismiss by remember { mutableStateOf(false) }

    LaunchedEffect(count) {
        if (count == 0) confirmDismiss = false
    }

    BatchFloatingToolbarShell(visible = visible, backdrop = backdrop) {
        BatchToolbarAction(
            icon = MiuixIcons.Symbol.Prohibit.toImageVector(),
            label = "忽略草稿",
            enabled = !busy && count > 0,
            tint = MiuixTheme.colorScheme.error,
            testTag = "批量忽略草稿",
            onClick = { confirmDismiss = true },
        )
    }

    CountGlassDialog(
        show = confirmDismiss && count > 0,
        title = "批量忽略 $count 笔草稿",
        summary = "忽略后所选草稿不会记入正式账本；若后续再次打开对应交易或账单详情，仍会重新识别。",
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
                enabled = !busy,
                role = GlassDialogButtonRole.Destructive,
                modifier = Modifier.weight(1f),
                onClick = {
                    val items = selectedDrafts.map { it.id to it.version }
                    confirmDismiss = false
                    model.dismissAutomationDraftBatch(items) {
                        items.forEach { (taskId, _) ->
                            AutomationAlertDispatcher.dismissForTask(
                                context.applicationContext,
                                taskId,
                                activeLedgerId,
                            )
                        }
                        onExitSelection()
                        onShowMessage("已忽略 ${items.size} 笔草稿")
                    }
                },
            )
        }
    }
}

@Composable
internal fun TrashBatchHost(
    visible: Boolean = true,
    selectedEntries: List<LedgerEntrySummary>,
    state: FoundationState,
    model: FoundationViewModel,
    busy: Boolean,
    onExitSelection: () -> Unit,
    onShowMessage: (String) -> Unit,
    backdrop: Backdrop? = LocalCountBackdrop.current,
) {
    val count = selectedEntries.size
    val scope = rememberCoroutineScope()

    var showRestoreDialog by remember { mutableStateOf(false) }
    val dates = remember { mutableMapOf<Long, TextFieldState>() }
    val amounts = remember { mutableMapOf<Long, TextFieldState>() }
    var restoreError by remember { mutableStateOf<String?>(null) }

    var showPermanentDeleteDialog by remember { mutableStateOf(false) }
    var deleteImpact by remember { mutableStateOf<BatchPermanentDeleteImpact?>(null) }
    var impactLoaded by remember { mutableStateOf(false) }
    var impactError by remember { mutableStateOf(false) }
    var loadingImpact by remember { mutableStateOf(false) }
    var pendingDeleteEntries by remember { mutableStateOf<List<LedgerEntrySummary>>(emptyList()) }
    var impactJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    LaunchedEffect(visible, count) {
        if (!visible || count == 0) {
            impactJob?.cancel()
            impactJob = null
            loadingImpact = false
            pendingDeleteEntries = emptyList()
            showRestoreDialog = false
            showPermanentDeleteDialog = false
        }
    }

    val minOccurredByAccount = remember(selectedEntries) {
        linkedMapOf<Long, Long>().apply {
            selectedEntries.forEach { entry ->
                val accountIds = listOfNotNull(entry.transferFromAccountId, entry.transferToAccountId)
                    .ifEmpty { listOfNotNull(entry.singleAccountId) }
                accountIds.distinct().forEach { accountId ->
                    val prev = this[accountId]
                    if (prev == null || entry.transaction.occurredAt < prev) {
                        this[accountId] = entry.transaction.occurredAt
                    }
                }
            }
        }
    }
    val needingOpening = remember(minOccurredByAccount, state.accounts) {
        minOccurredByAccount.entries.mapNotNull { (accountId, minOccurred) ->
            val account = state.accounts.firstOrNull { it.id == accountId } ?: return@mapNotNull null
            if (minOccurred < account.openingAt) account to minOccurred else null
        }
    }

    BatchFloatingToolbarShell(visible = visible, backdrop = backdrop) {
        BatchToolbarAction(
            icon = MiuixIcons.Symbol.Undo.toImageVector(),
            label = "恢复",
            enabled = !busy && !loadingImpact && count > 0,
            tint = MiuixTheme.colorScheme.primary,
            testTag = "批量恢复",
            mirrorInRtl = true,
            onClick = {
                dates.clear()
                amounts.clear()
                restoreError = null
                showRestoreDialog = true
            },
        )
        BatchToolbarAction(
            icon = MiuixIcons.Symbol.Delete.toImageVector(),
            label = "永久删除",
            enabled = !busy && !loadingImpact && count > 0,
            tint = MiuixTheme.colorScheme.error,
            testTag = "批量永久删除",
            onClick = {
                if (loadingImpact) return@BatchToolbarAction
                val snapshot = selectedEntries.toList()
                val ids = snapshot.map { it.transaction.id }
                pendingDeleteEntries = snapshot
                loadingImpact = true
                impactJob?.cancel()
                impactJob = scope.launch {
                    deleteImpact = null
                    impactLoaded = false
                    impactError = false
                    try {
                        deleteImpact = model.batchPermanentDeleteImpact(ids)
                        impactLoaded = true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        impactError = true
                    } finally {
                        loadingImpact = false
                    }
                    if (visible && pendingDeleteEntries.isNotEmpty()) {
                        showPermanentDeleteDialog = true
                    }
                }
            },
        )
    }

    CountGlassDialog(
        show = showRestoreDialog && count > 0,
        title = "批量恢复 $count 笔账单",
        summary = if (needingOpening.isEmpty()) {
            "恢复后所选账单将回到原交易日期，并重新计入账户余额。关联分配会按来源全部候选重新核验；冲突候选不会重复抵扣。"
        } else {
            "部分账单早于对应账户当前期初。请确认更早的新期初日期及该日开始前的余额；关联分配将重新核验。"
        },
        onDismissRequest = { showRestoreDialog = false },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            if (needingOpening.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
                ) {
                    needingOpening.forEach { (account, _) ->
                        Text(account.name)
                        FormText(
                            dates.getOrPut(account.id) { TextFieldState() },
                            "${account.name}新期初日期",
                        )
                        FormText(
                            amounts.getOrPut(account.id) { TextFieldState() },
                            "${account.name}新期初余额",
                            KeyboardType.Decimal,
                        )
                    }
                }
            }
            restoreError?.let { Text(it, color = MiuixTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                CountDialogButton(
                    text = "取消",
                    onClick = { showRestoreDialog = false },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(20.dp))
                CountDialogButton(
                    text = "确认恢复",
                    enabled = !busy,
                    role = GlassDialogButtonRole.Primary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        try {
                            selectedEntries.forEach { entry ->
                                val accountIds = listOfNotNull(entry.transferFromAccountId, entry.transferToAccountId)
                                    .ifEmpty { listOfNotNull(entry.singleAccountId) }
                                val affected = accountIds.distinct().mapNotNull { id -> state.accounts.firstOrNull { it.id == id } }
                                check(
                                    affected.size == accountIds.distinct().size &&
                                        affected.size == if (entry.transaction.type == "TRANSFER") 2 else 1,
                                ) { "账单账户不存在" }
                            }
                            val openings = needingOpening.associate { (account, minOccurred) ->
                                val date = LocalDate.parse(requireNotNull(dates[account.id]?.text?.toString()?.takeIf { it.isNotEmpty() }) { "请填写新期初日期" })
                                    .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                                require(date < account.openingAt && date <= minOccurred) {
                                    "新期初须早于原期初且不晚于最早交易"
                                }
                                account.id to OpeningConfirmation(
                                    account.version,
                                    date,
                                    Money.parse(requireNotNull(amounts[account.id]?.text?.toString()?.takeIf { it.isNotEmpty() }) { "请填写新期初余额" }),
                                )
                            }
                            val items = selectedEntries.map { it.transaction.id to it.transaction.version }
                            model.restoreBatch(items, openings) {
                                showRestoreDialog = false
                                onExitSelection()
                                onShowMessage("已恢复 ${items.size} 笔账单")
                            }
                        } catch (error: Exception) {
                            restoreError = error.message ?: "请检查期初信息"
                        }
                    },
                )
            }
        }
    }

    val impact = deleteImpact
    val blockedLabels = impact?.blockedReceiptLabels.orEmpty()
    val receiptSummary = impact?.receiptImpacts.orEmpty().joinToString("；") { receipt ->
        receipt.receiptDisplayLabel(hidden = false)
    }
    val deleteSnapshot = pendingDeleteEntries
    CountGlassDialog(
        show = showPermanentDeleteDialog && deleteSnapshot.isNotEmpty(),
        title = "批量永久删除 ${deleteSnapshot.size} 笔账单",
        summary = when {
            impactError -> "关联信息读取失败，请关闭后重试。"
            !impactLoaded -> "正在核对关联到账…"
            blockedLabels.isNotEmpty() ->
                "以下到账仍关联未选中的消费，请先取消勾选或处理分配后再删除：${blockedLabels.joinToString("、")}。"
            else ->
                "删除后不可恢复。永久删除只清除所选账单及其关联候选，真实到账和共享账单保留；当前账户余额不会再次改变。" +
                    if (receiptSummary.isNotEmpty()) " 关联到账：$receiptSummary。" else ""
        },
        onDismissRequest = {
            showPermanentDeleteDialog = false
            pendingDeleteEntries = emptyList()
        },
    ) {
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            CountDialogButton(
                text = "取消",
                onClick = {
                    showPermanentDeleteDialog = false
                    pendingDeleteEntries = emptyList()
                },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(20.dp))
            CountDialogButton(
                text = "确认永久删除",
                enabled = !busy && impactLoaded && blockedLabels.isEmpty() && deleteSnapshot.isNotEmpty(),
                role = GlassDialogButtonRole.Destructive,
                modifier = Modifier.weight(1f),
                onClick = {
                    val items = deleteSnapshot.map { it.transaction.id to it.transaction.version }
                    showPermanentDeleteDialog = false
                    pendingDeleteEntries = emptyList()
                    model.permanentlyDeleteBatch(items) {
                        onExitSelection()
                        onShowMessage("已永久删除 ${items.size} 笔账单")
                    }
                },
            )
        }
    }
}
