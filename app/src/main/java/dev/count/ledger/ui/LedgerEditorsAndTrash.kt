package dev.count.ledger.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.count.ledger.core.Money
import dev.count.ledger.data.Account
import dev.count.ledger.data.Category
import dev.count.ledger.data.LedgerEntrySummary
import dev.count.ledger.data.OpeningConfirmation
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassTabRow
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.Pin
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.icon.symbol.Ok

internal val accountTypes = linkedMapOf(
    "CASH" to "现金",
    "BANK" to "储蓄卡",
    "WALLET" to "电子钱包",
    "PLATFORM" to "平台账户",
    "OTHER" to "其他资产",
)

@Composable
internal fun TrashPage(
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
    val dates = remember { mutableMapOf<Long, TextFieldState>() }
    val amounts = remember { mutableMapOf<Long, TextFieldState>() }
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
            dates.clear()
            amounts.clear()
            formError = null
        }
    }
    LazyColumn(
        Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = LocalCountOverscroll.current).testTag("回收站列表"), state = rememberPageListState(), overscrollEffect = null,
        contentPadding = secondaryContentPadding(extraBottom = if (selectionMode) BatchToolbarHeight else 0.dp),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
    ) {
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
                        modifier = Modifier.dialogTrigger(),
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
                                CountGlassMenu(
                                    menuId = txId,
                                    enabled = !busy,
                                    entry = DropdownEntry(
                                        items = listOf(
                                            DropdownItem(text = "恢复账单", onClick = { triggerRestore(entry) }),
                                            DropdownItem(text = "永久删除", onClick = {
                                                scope.launch {
                                                    receiptImpact = emptyList()
                                                    impactLoaded = false
                                                    impactError = false
                                                    try {
                                                        receiptImpact = model.receiptImpact(entry.transaction.id)
                                                        impactLoaded = true
                                                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                                        throw cancelled
                                                    } catch (_: Exception) {
                                                        impactError = true
                                                    }
                                                    selectedDelete = entry
                                                }
                                            }),
                                        ),
                                    ),
                                ) {
                                    Icon(
                                        MiuixIcons.Symbol.More.toImageVector(),
                                        contentDescription = "回收站账单操作",
                                        modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize),
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }
    }
    RetainedDialog(selected) { entry, finished ->
        val accountIds = listOfNotNull(entry.transferFromAccountId, entry.transferToAccountId)
            .ifEmpty { listOfNotNull(entry.singleAccountId) }
        val affected = accountIds.distinct().mapNotNull { id -> state.accounts.firstOrNull { it.id == id } }
        val needingOpening = affected.filter { entry.transaction.occurredAt < it.openingAt }
        CountGlassDialog(
            show = selected != null,
            onDismissFinished = finished,
            title = "恢复账单",
            summary = if (needingOpening.isEmpty()) {
                "恢复后账单将回到原交易日期，并重新计入账户余额。关联分配会按来源全部候选重新核验；冲突候选不会重复抵扣。"
            } else {
                "交易早于账户当前期初。请确认更早的新期初日期及该日开始前的余额；关联分配将重新核验。"
            },
            onDismissRequest = { selected = null },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                needingOpening.forEach { account ->
                    Text(account.name)
                    FormText(dates.getOrPut(account.id) { TextFieldState() }, "${account.name}新期初日期")
                    FormText(
                        amounts.getOrPut(account.id) { TextFieldState() },
                        "${account.name}新期初余额",
                        KeyboardType.Decimal,
                    )
                }
                formError?.let { Text(it, color = MiuixTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.SpaceBetween) {
                    CountDialogButton(text = "取消", onClick = { selected = null }, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(20.dp))
                    CountDialogButton(
                        text = "确认恢复",
                        enabled = selected != null && !busy,
                        role = GlassDialogButtonRole.Primary,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (selected != entry) return@CountDialogButton
                            try {
                                check(
                                    affected.size == accountIds.distinct().size &&
                                        affected.size == if (entry.transaction.type == "TRANSFER") 2 else 1,
                                ) { "账单账户不存在" }
                                val openings = needingOpening.associate { account ->
                                    val date = LocalDate.parse(requireNotNull(dates[account.id]?.text?.toString()?.takeIf { it.isNotEmpty() }) { "请填写新期初日期" })
                                        .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                                    require(date < account.openingAt && date <= entry.transaction.occurredAt) { "新期初须早于原期初且不晚于交易" }
                                    account.id to OpeningConfirmation(
                                        account.version,
                                        date,
                                        Money.parse(requireNotNull(amounts[account.id]?.text?.toString()?.takeIf { it.isNotEmpty() }) { "请填写新期初余额" }),
                                    )
                                }
                                model.restore(entry.transaction.id, entry.transaction.version, openings) { selected = null }
                            } catch (error: Exception) {
                                formError = error.message ?: "请检查期初信息"
                            }
                        },
                    )
                }
            }
        }
    }
    RetainedDialog(selectedDelete) { entry, finished ->
        val receiptSummary = receiptImpact.joinToString("；") { receipt ->
            receipt.receiptDisplayLabel(hidden = false)
        }
        CountGlassDialog(
            show = selectedDelete != null,
            returnToMenuId = entry.transaction.id,
            onDismissFinished = finished,
            title = "永久删除账单",
            summary = "删除后不可恢复，仅清除本单及关联候选，不影响已保留的真实到账与当前余额。" +
                if (impactError) " 关联信息读取失败，请关闭后重试。"
                else if (!impactLoaded) " 正在核对关联到账…"
                else if (receiptSummary.isNotEmpty()) " 关联到账：$receiptSummary。" else "",
            onDismissRequest = { selectedDelete = null },
        ) {
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                CountDialogButton(text = "取消", onClick = { selectedDelete = null }, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(20.dp))
                CountDialogButton(
                    text = "确认永久删除",
                    enabled = selectedDelete != null && !busy && impactLoaded,
                    role = GlassDialogButtonRole.Destructive,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (selectedDelete != entry) return@CountDialogButton
                        model.permanentlyDelete(entry.transaction.id, entry.transaction.version) { selectedDelete = null }
                    },
                )
            }
        }
    }
}

@Composable
internal fun AccountEditor(
    original: Account?,
    state: FoundationState,
    model: FoundationViewModel,
    busy: Boolean,
    onShowMessage: (String) -> Unit,
    onShowUndo: (String, () -> Unit) -> Unit,
    onBack: () -> Unit,
    onSavedId: ((Long) -> Unit)? = null,
) {
    val initialSplit = remember(original?.id) {
        original?.let { BankCardTailNameHelper.split(it.name, it.accountType) }
    }
    val nameField = rememberDraftText(original?.id) { initialSplit?.first ?: "" }
    var name by nameField
    val cardTail4Field = rememberDraftText(original?.id) { initialSplit?.second ?: "" }
    val cardTail4 by cardTail4Field
    var type by rememberSaveable(original?.id) { mutableStateOf(original?.accountType ?: "CASH") }
    val amountField = rememberDraftText(original?.id) { original?.let { Money.format(it.openingMinor) } ?: "0.00" }
    val amount by amountField
    var date by rememberSaveable(original?.id) {
        mutableStateOf(
            original?.let { Instant.ofEpochMilli(it.openingAt).atZone(ZoneId.systemDefault()).toLocalDate().toString() }
                ?: LocalDate.now().toString(),
        )
    }
    var icon by rememberSaveable(original?.id) { mutableStateOf(original?.iconKey ?: "cash") }
    val sortField = rememberDraftText(original?.id) { (original?.sortOrder ?: 0).toString() }
    val sort by sortField
    var localError by remember { mutableStateOf<String?>(null) }
    var lastPresetName by rememberSaveable(original?.id) { mutableStateOf<String?>(null) }
    var saved by remember(original?.id) { mutableStateOf(false) }
    val openingLocked = original != null && original.id in state.accountsWithEntries
    val openingHidden = original != null && !openingLocked && state.hidden
    RecordingForm(
        saveLabel = "保存", enabled = !busy && !saved, error = localError,
        amount = null, amountLabel = "", header = {},
        save = {
            val order = sort.toIntOrNull()
            val tailError = BankCardTailNameHelper.validateTail4(type, cardTail4)
            if (tailError != null) localError = tailError
            else if (order == null) localError = "排序请填写整数"
            else if (!saved) {
                localError = null
                val finalName = BankCardTailNameHelper.combine(name, cardTail4, type)
                val saveAmount = if (openingHidden) Money.format(original.openingMinor) else amount
                val saveDate = if (openingHidden) {
                    Instant.ofEpochMilli(original.openingAt).atZone(ZoneId.systemDefault()).toLocalDate().toString()
                } else date
                model.saveAccount(
                    original = original,
                    name = finalName,
                    type = type,
                    amount = saveAmount,
                    date = saveDate,
                    icon = icon,
                    sort = order,
                    preserveOpening = openingLocked || openingHidden,
                    onSavedId = onSavedId,
                    done = {
                        saved = true
                        onBack()
                    },
                )
            }
        },
    ) {
        FormText(nameField, "账户名称")
        AccountTypeField(type) { selectedType, preset ->
            type = selectedType
            if (selectedType != "BANK") localError = null
            if (preset != null) {
                if (name.isBlank() || name == lastPresetName) name = preset.name
                lastPresetName = preset.name
                icon = preset.iconKey
            }
        }
        AnimatedVisibility(
            visible = type == "BANK",
            enter = CountMotion.GroupEnter,
            exit = CountMotion.GroupExit,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                if (localError != null) OnTextChanged(cardTail4Field) {
                    if (cardTail4.isEmpty() || cardTail4.length == 4) localError = null
                }
                FormText(
                    state = cardTail4Field,
                    inputTransformation = CardTailInput,
                    label = "卡尾号（选填）",
                    keyboard = KeyboardType.Number,
                )
                val tailSummary = if (cardTail4.length == 4 && name.isNotBlank()) {
                    "用于自动识别区分多张银行卡，将显示为「${BankCardTailNameHelper.combine(name, cardTail4, type)}」"
                } else {
                    "填写 4 位数字，用于自动识别区分多张银行卡，改名时自动保留"
                }
                Text(
                    tailSummary,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        if (openingLocked || openingHidden) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "期初金额",
                    endActions = {
                        Text(
                            if (state.hidden) "****" else amount,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        )
                    },
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "期初日期",
                    endActions = {
                        Text(
                            date,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        )
                    },
                )
            }
            Text(
                if (openingLocked) "已有账单不可改期初，请用余额调整。"
                else "隐藏余额时不可改期初。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        } else {
            FormText(amountField, "期初金额", KeyboardType.Decimal)
            DateTimePickerField(date, "期初日期", includeTime = false, onValueChange = { date = it })
            Text("不含该日及之后交易", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        IconPickerField("图标", icon, defaultGroup = "银行与支付") { icon = it }
        if (localError != null) OnTextChanged(sortField) {
            if (sort.toIntOrNull() != null) localError = null
        }
        FormText(sortField, "排序", KeyboardType.Number)
        if (original != null) Button(
            onClick = {
                if (saved) return@Button
                if (original.archived) {
                    model.archive(original) {
                        saved = true
                        onBack()
                        onShowMessage("已启用账户「${original.name}」")
                    }
                } else {
                    model.archive(original) {
                        saved = true
                        onBack()
                        onShowUndo("已停用账户「${original.name}」") {
                            model.archive(original.copy(version = Math.addExact(original.version, 1L), archived = true)) {}
                        }
                    }
                }
            },
            enabled = !busy && !saved,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (original.archived) "启用账户" else "停用账户")
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
internal fun CategoryEditor(
    original: Category?,
    initialDirection: String,
    state: FoundationState,
    model: FoundationViewModel,
    busy: Boolean,
    onShowMessage: (String) -> Unit,
    onShowUndo: (String, () -> Unit) -> Unit,
    onBack: () -> Unit,
) {
    val nameField = rememberDraftText(original?.id) { original?.name ?: "" }
    val name by nameField
    var direction by rememberSaveable(original?.id) { mutableStateOf(original?.direction ?: initialDirection) }
    var parent by rememberSaveable(original?.id) { mutableStateOf(original?.parentId?.toString() ?: "none") }
    var icon by rememberSaveable(original?.id) { mutableStateOf(original?.iconKey ?: "other") }
    val sortField = rememberDraftText(original?.id) { (original?.sortOrder ?: 0).toString() }
    val sort by sortField
    var localError by remember { mutableStateOf<String?>(null) }
    val hasChildren = original != null && state.categories.any { it.parentId == original.id }
    // The outgoing editor remains composed during the back transition.
    var saved by remember(original?.id) { mutableStateOf(false) }
    var directionLockReason by remember(original?.id, hasChildren) {
        mutableStateOf<String?>(if (hasChildren) "已有二级分类，不能修改收支方向" else null)
    }
    LaunchedEffect(original?.id, hasChildren) {
        directionLockReason = if (original == null) null else try {
            model.categoryDirectionLockReason(original.id)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            localError = error.message ?: "分类状态检查失败"
            directionLockReason
        }
    }
    val parents = listOf("none" to "无，作为一级分类") +
        state.categories.filter { it.parentId == null && it.direction == direction && !it.archived && it.id != original?.id }
            .map { it.id.toString() to it.name }
    RecordingForm(
        saveLabel = "保存", enabled = !busy && !saved, error = localError,
        amount = null, amountLabel = "", header = {},
        save = {
            val order = sort.toIntOrNull()
            if (order == null) localError = "排序请填写整数"
            else if (!saved) model.saveCategory(original, name, direction, parent.toLongOrNull(), icon, order) {
                saved = true
                onBack()
            }
        },
    ) {
        FormText(nameField, "分类名称")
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
            GlassTabRow(
                tabs = listOf("支出", "收入"),
                selectedIndex = if (direction == "EXPENSE") 0 else 1,
                onSelect = {
                    val next = if (it == 0) "EXPENSE" else "INCOME"
                    if (direction != next) {
                        direction = next
                        parent = "none"
                    }
                },
                backdrop = null,
                modifier = Modifier.fillMaxWidth().testTag("分类编辑方向"),
            )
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
        if (localError != null) OnTextChanged(sortField) {
            if (sort.toIntOrNull() != null) localError = null
        }
        FormText(sortField, "排序", KeyboardType.Number)
        if (original != null) Button(
            onClick = {
                if (saved) return@Button
                if (original.archived) {
                    model.archive(original) {
                        saved = true
                        onBack()
                        onShowMessage("已启用分类「${original.name}」")
                    }
                } else {
                    model.archive(original) {
                        saved = true
                        onBack()
                        onShowUndo("已停用分类「${original.name}」") {
                            model.archive(original.copy(archived = true)) {}
                        }
                    }
                }
            },
            enabled = !busy && !saved,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (original.archived) "启用分类" else "停用分类")
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
internal fun EmptyMessage(title: String, message: String, topPadding: Dp = 0.dp) {
    Card(modifier = Modifier.fillMaxWidth().padding(top = topPadding), insideMargin = PaddingValues(0.dp)) {
        BasicComponent(insideMargin = CountUiDefaults.RowPadding, title = title, summary = message)
    }
}

internal fun badgeIcon(key: String?): androidx.compose.ui.graphics.vector.ImageVector = BadgeIcons.resolve(key)

@Composable
internal fun BadgeTile(key: String?, type: String? = null, colorArgb: Int? = null) {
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
            Icon(
                badgeIcon(key),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(CountUiDefaults.AccountGlyphSize),
            )
        }
    }
}

@Composable
internal fun CategoryRow(
    value: Category,
    parent: String?,
    pinned: Boolean,
    pinEnabled: Boolean,
    onClick: () -> Unit,
    onTogglePinned: () -> Unit,
) {
    Card(insideMargin = PaddingValues(0.dp)) {
        BasicComponent(
            insideMargin = CountUiDefaults.RowPadding,
            title = value.name,
            startAction = { BadgeTile(value.iconKey) },
            summary = listOfNotNull(
                parent ?: "一级分类",
                "已停用".takeIf { value.archived },
                "已固定".takeIf { pinned },
            ).joinToString("　"),
            onClick = onClick,
            endActions = {
                CountGlassIconButton(
                    onClick = onTogglePinned,
                    enabled = pinEnabled,
                    size = 40.dp,
                    modifier = Modifier.testTag("固定分类-${value.id}"),
                ) {
                    Icon(
                        MiuixIcons.Symbol.Pin.toImageVector(),
                        contentDescription = if (pinned) "取消固定" else "固定常用分类",
                        tint = if (pinned) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            },
        )
    }
}

@Composable
internal fun FormText(
    state: TextFieldState,
    label: String,
    keyboard: KeyboardType = KeyboardType.Text,
    inputTransformation: InputTransformation? = null,
) {
    TextField(
        colors = countTextFieldColors(),
        state = state,
        inputTransformation = inputTransformation,
        label = label,
        lineLimits = TextFieldLineLimits.SingleLine,
        modifier = Modifier.fillMaxWidth().testTag(label),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        textStyle = MiuixTheme.textStyles.main,
    )
}

@Composable
private fun AccountTypeField(value: String, selected: (String, AccountPreset?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var holdDown by rememberSaveable { mutableStateOf(false) }
    var presetType by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val finish: (String, AccountPreset?) -> Unit = { type, preset -> selected(type, preset); open = false }
    val dismiss = { open = false }
    Card(insideMargin = PaddingValues(0.dp)) {
        BasicComponent(
            insideMargin = CountUiDefaults.RowPadding,
            title = "账户类型",
            summary = accountTypes.getValue(value),
            holdDownState = holdDown,
            endActions = {
                Icon(
                    MiuixIcons.Symbol.ChevronForward.toImageVector(),
                    contentDescription = null,
                    modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            },
            onClick = {
                focusManager.clearFocus()
                keyboard?.hide()
                presetType = null
                search = ""
                holdDown = true
                open = true
            },
        )
    }
    val presetDistance = with(LocalDensity.current) { CountMotion.PageDistance.roundToPx() } *
        if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val presetTitle = presetType?.let { "${accountTypes.getValue(it)}预设" } ?: "账户类型"
    CountGlassBottomSheet(
        show = open,
        title = presetTitle,
        startAction = {
            if (presetType != null) CountGlassIconButton(onClick = { presetType = null; search = "" }) {
                Icon(
                    MiuixIcons.Symbol.Back.toImageVector(),
                    contentDescription = "返回账户类型",
                    modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize).mirrorInRtl(),
                )
            }
        },
        onDismissRequest = dismiss,
        onDismissFinished = { holdDown = false },
    ) {
        AnimatedContent(
            targetState = presetType,
            label = "账户预设层级",
            transitionSpec = {
                val distance = if (targetState == null) -presetDistance else presetDistance
                CountMotion.enter(distance) togetherWith CountMotion.exit(-distance)
            },
        ) { currentType ->
            if (currentType == null) {
                ChoiceContent(
                    accountTypes.toList(),
                    "",
                    {},
                    { type ->
                        if (accountPresets[type].isNullOrEmpty()) finish(type, null)
                        else {
                            presetType = type
                            search = ""
                        }
                    },
                    dismiss,
                    searchable = false,
                )
            } else {
                val presets = accountPresets[currentType].orEmpty()
                Column {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "自定义${accountTypes.getValue(currentType)}",
                        modifier = Modifier.testTag("自定义账户-$currentType"),
                        onClick = { finish(currentType, null) },
                    )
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

@Composable
internal fun ChoiceField(
    label: String,
    value: String,
    choices: List<Pair<String, String>>,
    modifier: Modifier = Modifier,
    inCard: Boolean = true,
    compact: Boolean = false,
    trigger: (@Composable (() -> Unit) -> Unit)? = null,
    preference: Boolean = false,
    singleLineValue: Boolean = false,
    highlightEmpty: Boolean = false,
    emptyLabel: String = "请选择",
    emptyActionLabel: String? = null,
    onEmptyAction: (() -> Unit)? = null,
    emptySheetHint: String? = null,
    accountsById: Map<Long, Account> = emptyMap(),
    selected: (String) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var holdDown by rememberSaveable(label) { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val choose: (String) -> Unit = { selected(it); open = false }
    val dismiss = { open = false }
    val directEmptyAdd = choices.isEmpty() && onEmptyAction != null && emptySheetHint == null
    val openPicker: () -> Unit = {
        focusManager.clearFocus()
        keyboard?.hide()
        if (directEmptyAdd) {
            onEmptyAction.invoke()
        } else {
            search = ""
            holdDown = true
            open = true
        }
    }
    val matchedChoice = choices.firstOrNull { it.first == value }
    val displayValue = when {
        matchedChoice != null -> matchedChoice.second
        choices.isEmpty() && emptyActionLabel != null -> emptyActionLabel
        else -> emptyLabel
    }
    val matchedAccount = matchedChoice?.first?.toLongOrNull()?.let(accountsById::get)
    val showEmptyAlert = highlightEmpty && matchedChoice == null && !(choices.isEmpty() && emptyActionLabel != null)
    val valueColorOverride = if (choices.isEmpty() && emptyActionLabel != null) MiuixTheme.colorScheme.primary else null
    val resolvedValueColor = valueColorOverride
        ?: if (showEmptyAlert) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary
    val row: @Composable () -> Unit = {
        if (compact) CompactFormChoice(
            label = label,
            value = displayValue,
            holdDown = holdDown,
            valueError = showEmptyAlert,
            valueColorOverride = valueColorOverride,
            accountType = matchedAccount?.accountType,
            onClick = openPicker,
        )
        else if (singleLineValue) BasicComponent(
            insideMargin = CountUiDefaults.RowPadding,
            holdDownState = holdDown,
            endActions = if (directEmptyAdd) null else ({ FormChoiceChevron() }),
            onClick = openPicker,
        ) {
            Text(label, style = MiuixTheme.textStyles.headline1)
            TailPreservingAccountText(
                text = displayValue,
                accountType = matchedAccount?.accountType,
                style = MiuixTheme.textStyles.body2,
                color = resolvedValueColor,
                maxLines = 1,
            )
        }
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
            startAction = matchedAccount?.let { account -> { BadgeTile(account.iconKey) } },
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
        ChoiceContent(
            choices = choices,
            search = search,
            searchChanged = { search = it },
            selected = choose,
            currentValue = value,
            dismiss = dismiss,
            searchable = choices.size > 10,
            leadingPreview = if (accountsById.isEmpty()) null else ({ key ->
                key.toLongOrNull()?.let(accountsById::get)?.let { BadgeTile(it.iconKey) }
            }),
            emptyHint = emptySheetHint,
            emptyActionLabel = emptyActionLabel,
            onEmptyAction = onEmptyAction?.let { action ->
                {
                    dismiss()
                    action()
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceContent(
    choices: List<Pair<String, String>>,
    search: String,
    searchChanged: (String) -> Unit,
    selected: (String) -> Unit,
    dismiss: () -> Unit,
    searchable: Boolean,
    currentValue: String? = null,
    leadingPreview: (@Composable (String) -> Unit)? = null,
    emptyHint: String? = null,
    emptyActionLabel: String? = null,
    onEmptyAction: (() -> Unit)? = null,
) {
    var searchExpanded by remember { mutableStateOf(false) }
    val filtered = choices.filter { it.second.contains(search, true) || it.first.contains(search, true) }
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
        if (choices.isEmpty() && emptyHint != null) {
            Text(
                text = emptyHint,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = CountUiDefaults.CardInset, vertical = 4.dp),
            )
            if (emptyActionLabel != null && onEmptyAction != null) {
                Button(
                    onClick = onEmptyAction,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.fillMaxWidth().testTag("快捷添加选项"),
                ) { Text(emptyActionLabel) }
            }
        } else if (filtered.isEmpty() && search.isNotBlank()) {
            Text(
                text = "未找到匹配项，清空搜索可查看全部。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = CountUiDefaults.CardInset, vertical = 8.dp),
            )
        } else {
            val initial = filtered.indexOfFirst { it.first == currentValue }.coerceAtLeast(0)
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = initial)
            LazyColumn(Modifier.heightIn(max = 360.dp).scrollEndHaptic().overScrollVertical().testTag("选项列表"), overscrollEffect = null,
                state = listState) {
                items(filtered, key = { it.first }) { item ->
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = item.second,
                        titleColor = BasicComponentDefaults.titleColor(
                            if (item.first == currentValue) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                        ),
                        endActions = if (item.first == currentValue) ({
                            Icon(MiuixIcons.Symbol.Ok.toImageVector(), contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        }) else null,
                        startAction = if (leadingPreview != null) ({ leadingPreview(item.first) }) else null,
                        onClick = { selected(item.first) },
                        modifier = Modifier.testTag("选项-${item.first}").semantics { this.selected = item.first == currentValue },
                    )
                }
            }
        }
        TextButton(text = "取消", onClick = dismiss, modifier = Modifier.fillMaxWidth())
    }
}
