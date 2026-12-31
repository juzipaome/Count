package dev.count.ledger.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.count.ledger.core.Money
import dev.count.ledger.data.Category
import dev.count.ledger.data.ChannelTagResolver
import dev.count.ledger.data.SettlementCase
import dev.count.ledger.data.Tag
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.FabPosition
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

internal val transactionTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
    .withResolverStyle(ResolverStyle.STRICT)

internal val recordingTypes = listOf("EXPENSE" to "支出", "INCOME" to "收入", "TRANSFER" to "转账", "RECEIPT" to "返还")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecordingForm(
    saveLabel: String,
    enabled: Boolean,
    error: String?,
    save: () -> Unit,
    amount: TextFieldState?,
    amountLabel: String,
    amountWarning: String? = null,
    header: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    var actionHeight by remember { mutableIntStateOf(0) }
    val actionHeightDp = with(LocalDensity.current) { actionHeight.toDp() }
    val imeVisible = WindowInsets.isImeVisible
    // Reserve room for the two category rows, account and date above the fixed amount panel.
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val formHeight = with(density) {
        window.height.toDp() - WindowInsets.navigationBars.getBottom(this).toDp()
    } - countTopPadding()
    val useKeypad = amount != null && with(density) {
        val scale = fontScale.coerceAtLeast(1f)
        window.width.toDp() >= 350.dp * scale && formHeight >= 690.dp + 180.dp * (scale - 1f) && scale <= 1.3f
    }
    val compact = useKeypad && formHeight < 750.dp
    val showKeypad = useKeypad && !imeVisible
    var showOperators by rememberSaveable(amount) { mutableStateOf(false) }
    val amountText = amount?.text?.toString()
    val calculation = remember(amountText) { amountText?.let(::previewCalculation) }
    val actionLabel = if (calculation == null) saveLabel else "="
    // Keep save available so the form can explain missing fields.
    val actionEnabled = enabled && (calculation == null || calculation.result != null)
    val focusManager = LocalFocusManager.current
    val onAction: () -> Unit = {
        if (calculation == null) {
            save()
        } else if (calculation.result != null && amount != null && amount.text.toString() == amountText) {
            amount.setTextAndPlaceCursorAtEnd(calculation.result)
            focusManager.clearFocus()
        }
    }
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        containerColor = MiuixTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
        snackbarHost = { LocalCountSnackbarHost.current?.let { SnackbarHost(state = it) } },
        floatingActionButtonPosition = FabPosition.Center,
        floatingActionButton = {
            Column(
                Modifier.onSizeChanged { actionHeight = it.height }
                    .padding(horizontal = CountUiDefaults.PagePadding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
            ) {
                error?.let { Text(it, color = MiuixTheme.colorScheme.error) }
                if (showKeypad) {
                    RecordingAmountField(amount, amountLabel, enabled, calculation, showOperators, warning = amountWarning) {
                        showOperators = !showOperators
                    }
                    RecordingKeypad(amount, enabled, actionLabel, actionEnabled, onAction, compact, showOperators)
                } else {
                    Button(
                        onClick = onAction,
                        enabled = actionEnabled,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier.fillMaxWidth().testTag(actionLabel),
                    ) { Text(if (calculation == null) saveLabel else calculation.hint) }
                }
            }
        },
    ) { padding ->
        val scroll = rememberScrollState()
        // rc04 Scaffold places its FAB 12.dp above the bottom inset, outside innerPadding.
        val actionInset = padding.calculateBottomPadding() + CountUiDefaults.PagePadding +
            actionHeightDp + CountUiDefaults.ListSpacing
        Column(
            Modifier.fillMaxSize()
                .padding(bottom = actionInset)
                .clipToBounds()
                .scrollEndHaptic()
                .overScrollVertical(onOffsetChanged = LocalCountOverscroll.current, isEnabled = { scroll.maxValue > 0 })
                .verticalScroll(scroll.trackPageScroll(), enabled = scroll.maxValue > 0, overscrollEffect = null)
                .testTag("记账表单滚动")
                .padding(
                    start = CountUiDefaults.PagePadding,
                    end = CountUiDefaults.PagePadding,
                    top = countTopPadding() + if (compact) CountUiDefaults.ListSpacing else CountUiDefaults.SectionSpacing,
                ),
            verticalArrangement = Arrangement.spacedBy(if (compact) CountUiDefaults.ListSpacing else CountUiDefaults.FormSpacing),
        ) {
            header()
            if (amount != null && !useKeypad) {
                RecordingAmountField(amount, amountLabel, enabled, calculation, warning = amountWarning)
            }
            content()
        }
    }
}

@Composable
internal fun RecordingChoicePair(
    first: @Composable (modifier: Modifier, compact: Boolean) -> Unit,
    second: @Composable (modifier: Modifier, compact: Boolean) -> Unit,
) {
    val width = LocalWindowInfo.current.containerSize.width
    if (with(LocalDensity.current) { width.toDp() >= 350.dp * fontScale.coerceAtLeast(1f) }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
            first(Modifier.weight(1f), false)
            second(Modifier.weight(1f), false)
        }
    } else {
        Card(insideMargin = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
            first(Modifier, true)
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
            second(Modifier, true)
        }
    }
}

@Composable
internal fun CategoryShortcuts(
    shortcuts: List<Category>,
    categories: List<Category>,
    selectedId: Long?,
    originalCategory: Category?,
    select: (Long?) -> Unit,
) {
    val selectedShortcut = shortcuts.any { it.id == selectedId }
    val selectedLabel = selectedId?.let { id ->
        formatCategoryDisplay(categories, id, "").ifEmpty { originalCategory?.name }
    }
    Column(Modifier.testTag("常用分类"), verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
        (shortcuts + listOf(null)).chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                row.forEach { category ->
                    val modifier = Modifier.weight(1f)
                    if (category != null) {
                        androidx.compose.runtime.key(category.id) {
                            CategoryShortcutButton(category, category.id == selectedId, modifier) { select(category.id) }
                        }
                    } else {
                        CategoryPickerField(
                            label = "全部分类",
                            selectedId = selectedId,
                            categories = categories,
                            allCategories = categories,
                            allowUncategorized = false,
                            trigger = { open ->
                                CategoryShortcutButton(null, selectedId != null && !selectedShortcut, modifier, open)
                            },
                        ) { select(it) }
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (selectedId != null && !selectedShortcut && selectedLabel != null) {
            Text(selectedLabel, style = MiuixTheme.textStyles.body2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("已选分类"))
        }
    }
}

@Composable
private fun CategoryShortcutButton(category: Category?, checked: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    IconButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 64.dp)
            .testTag(category?.let { "常用分类-${it.id}" } ?: "全部分类")
            .semantics {
                selected = checked
                stateDescription = if (checked) "已选中" else "未选中"
            },
        backgroundColor = if (checked) colors.primaryContainer else Color.Transparent,
        cornerRadius = ButtonDefaults.CornerRadius,
    ) {
        Column(
            Modifier.padding(horizontal = 2.dp, vertical = CountUiDefaults.ListSpacing),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
        ) {
            val tint = if (checked) colors.onPrimaryContainer else colors.onSurface
            Icon(
                if (category == null) MiuixIcons.Symbol.GridView.toImageVector() else badgeIcon(category.iconKey),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(CountUiDefaults.AccountGlyphSize),
            )
            Text(
                category?.name ?: "全部分类",
                color = tint,
                style = MiuixTheme.textStyles.body2,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LightweightTagSelector(
    selectedTags: List<String>,
    existingTags: List<Tag>,
    enabled: Boolean,
    onToggle: (String) -> Unit,
) {
    val candidateTags = remember(existingTags, selectedTags) {
        buildList {
            existingTags.filter { !it.archived }.forEach { add(it.name) }
            selectedTags.forEach { add(it) }
            ChannelTagResolver.standardChannelTagNames.forEach { add(it) }
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(CountUiDefaults.RowPadding)
            .testTag("账单标签选择"),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            candidateTags.forEach { tagName ->
                val selected = tagName in selectedTags
                SelectableFilterChip(
                    label = tagName,
                    selected = selected,
                    enabled = enabled,
                    onClick = { onToggle(tagName) },
                    modifier = Modifier.testTag("表单标签-$tagName"),
                )
            }
        }
    }
}

@Composable
internal fun MoreRecordingInfo(
    note: TextFieldState,
    expanded: Boolean,
    onChange: (Boolean) -> Unit,
    summary: String? = null,
    useSheet: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val focus = LocalFocusManager.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) { FormText(note, "备注（可选）") }
        Button(
            onClick = {
                focus.clearFocus()
                onChange(!expanded)
            },
            modifier = Modifier.widthIn(max = 156.dp).testTag("更多信息").semantics {
                stateDescription = if (expanded) "已展开" else "已折叠"
            },
        ) {
            if (useSheet && summary != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("更多信息")
                    Text(summary, style = MiuixTheme.textStyles.footnote1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text(if (expanded && !useSheet) "收起" else "更多信息")
                if (!useSheet) {
                    val angle by animateFloatAsState(if (expanded) -90f else 90f, CountMotion.StateChange, label = "更多信息箭头")
                    FormChoiceChevron(Modifier.rotate(angle))
                }
            }
        }
    }
    if (useSheet) {
        // GlassBottomSheetDemo.kt (Miuix v0.9.5-rc04), copyright 2026 compose-miuix-ui contributors, Apache-2.0.
        // The parent owns all field values, so dismissing the sheet keeps the draft.
        val dismiss = { onChange(false) }
        CountGlassBottomSheet(
            show = expanded,
            title = "更多信息",
            onDismissRequest = dismiss,
            endAction = {
                CountGlassIconButton(onClick = dismiss) {
                    Icon(MiuixIcons.Symbol.Ok.toImageVector(), contentDescription = "完成设置")
                }
            },
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("更多信息面板")
                    .padding(horizontal = CountUiDefaults.PagePadding)
                    .padding(bottom = CountUiDefaults.SectionSpacing),
                verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
                content = content,
            )
        }
    } else {
        if (!expanded && summary != null) {
            Text(summary, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        AnimatedVisibility(expanded, enter = CountMotion.GroupEnter, exit = CountMotion.GroupExit) {
            Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing), content = content)
        }
    }
}

@Composable
internal fun LedgerSwitchRow(
    label: String,
    summary: String,
    checked: Boolean,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    BasicComponent(
        title = label,
        summary = summary,
        insideMargin = CountUiDefaults.RowPadding,
        modifier = Modifier.testTag("${label}状态"),
        enabled = !busy,
        onClick = { onToggle(!checked) },
        endActions = {
            Switch(
                checked = checked,
                enabled = !busy,
                onCheckedChange = onToggle,
                modifier = Modifier.testTag(label).semantics {
                    contentDescription = label
                    stateDescription = if (checked) "已开启" else "已关闭"
                },
            )
        },
    )
}

// Miuix v0.9.5-rc04 example/component/SwitchSection.kt and SwitchPreference.
// Copyright 2025, compose-miuix-ui contributors. SPDX-License-Identifier: Apache-2.0
@Composable
internal fun SettlementOptions(
    reimbursementCase: SettlementCase?,
    reimbursement: Boolean,
    onReimbursementChange: (Boolean) -> Unit,
    aaCase: SettlementCase?,
    aa: Boolean,
    onAaChange: (Boolean) -> Unit,
    busy: Boolean,
    calculations: @Composable () -> Unit,
) {
    val requester = remember { BringIntoViewRequester() }
    var previous by remember { mutableStateOf(reimbursement to aa) }
    LaunchedEffect(reimbursement, aa) {
        val expanded = (reimbursement && !previous.first) || (aa && !previous.second)
        previous = reimbursement to aa
        if (expanded) {
            withFrameNanos { }
            requester.bringIntoView()
        }
    }
    Card(Modifier.fillMaxWidth().bringIntoViewRequester(requester).testTag("支出结算事项"), insideMargin = PaddingValues(0.dp)) {
        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = 2) {
            val option = if (reimbursementCase != null || aaCase != null) Modifier.fillMaxWidth()
                else Modifier.widthIn(min = 152.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)).weight(1f)
            SettlementOption("待报销", "待报销", reimbursementCase, reimbursement, busy, option, onReimbursementChange)
            SettlementOption("待 AA", "待AA", aaCase, aa, busy, option, onAaChange)
        }
        calculations()
    }
}

@Composable
private fun SettlementOption(
    label: String,
    tag: String,
    case: SettlementCase?,
    checked: Boolean,
    busy: Boolean,
    modifier: Modifier,
    onToggle: (Boolean) -> Unit,
) {
    val closed = case?.status == "CLOSED"
    SwitchPreference(
        title = label,
        summary = when {
            closed -> "事项已结束，请在账单详情中重新打开"
            case != null -> "进行中，可在账单详情中修改预计回款"
            else -> null
        },
        insideMargin = CountUiDefaults.RowPadding,
        checked = checked,
        enabled = !busy && case == null,
        onCheckedChange = onToggle,
        modifier = modifier.testTag(tag).semantics {
            if (busy || case != null) disabled()
            stateDescription = if (closed) "已结束" else if (checked) "已开启" else "已关闭"
        },
    )
}

@Composable
internal fun FormChoiceChevron(modifier: Modifier = Modifier) {
    Icon(
        MiuixIcons.Symbol.ChevronForward.toImageVector(),
        contentDescription = null,
        modifier = modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
}

@Composable
internal fun TailPreservingAccountText(
    text: String,
    accountType: String?,
    style: androidx.compose.ui.text.TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Start,
    maxLines: Int = 1,
) {
    val split = if (maxLines == 1 && accountType != null) {
        BankCardTailNameHelper.bankTailSuffix(text, accountType)
    } else {
        null
    }
    if (split == null) {
        Text(
            text = text,
            style = style,
            color = color,
            modifier = modifier,
            maxLines = maxLines,
            overflow = if (maxLines == 1) TextOverflow.Ellipsis else TextOverflow.Clip,
            textAlign = textAlign,
        )
    } else {
        val (base, tail) = split
        Row(
            modifier = modifier.semantics(mergeDescendants = true) {
                contentDescription = text
            },
            horizontalArrangement = if (textAlign == TextAlign.End) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = base,
                style = style,
                color = color,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                text = tail,
                style = style,
                color = color,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
internal fun CompactFormChoice(
    label: String,
    value: String,
    holdDown: Boolean,
    modifier: Modifier = Modifier,
    singleLineValue: Boolean = true,
    valueError: Boolean = false,
    valueColorOverride: Color? = null,
    accountType: String? = null,
    onClick: () -> Unit,
) {
    val valueColor = valueColorOverride
        ?: if (valueError) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary
    BasicComponent(
        insideMargin = CountUiDefaults.RowPadding,
        holdDownState = holdDown,
        modifier = modifier,
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MiuixTheme.textStyles.main, modifier = Modifier.weight(2f))
            TailPreservingAccountText(
                text = value,
                accountType = if (singleLineValue) accountType else null,
                style = MiuixTheme.textStyles.body2,
                color = valueColor,
                modifier = Modifier.weight(3f),
                maxLines = if (singleLineValue) 1 else Int.MAX_VALUE,
                textAlign = TextAlign.End,
            )
            FormChoiceChevron()
        }
    }
}

@Composable
internal fun DateTimePickerField(
    value: String,
    label: String,
    includeTime: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    shortDate: Boolean = false,
    onValueChange: (String) -> Unit,
) {
    var open by rememberSaveable(label) { mutableStateOf(false) }
    var holdDown by rememberSaveable(label) { mutableStateOf(false) }
    val parsedDate = remember(value, includeTime) {
        runCatching { if (includeTime) LocalDateTime.parse(value, transactionTimeFormatter).toLocalDate() else LocalDate.parse(value) }
            .getOrDefault(LocalDate.now())
    }
    val parsedTime = remember(value, includeTime) {
        runCatching { LocalDateTime.parse(value, transactionTimeFormatter) }.getOrDefault(LocalDateTime.now())
    }
    val safeInitialYear = parsedDate.year.coerceIn(1900, 2100)
    val safeInitialMonth = parsedDate.monthValue.coerceIn(1, 12)
    val safeInitialDay = parsedDate.dayOfMonth.coerceIn(1, YearMonth.of(safeInitialYear, safeInitialMonth).lengthOfMonth())
    var year by rememberSaveable(label) { mutableIntStateOf(safeInitialYear) }
    var month by rememberSaveable(label) { mutableIntStateOf(safeInitialMonth) }
    var day by rememberSaveable(label) { mutableIntStateOf(safeInitialDay) }
    var hour by rememberSaveable(label) { mutableIntStateOf(parsedTime.hour.coerceIn(0, 23)) }
    var minute by rememberSaveable(label) { mutableIntStateOf(parsedTime.minute.coerceIn(0, 59)) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val openPicker = {
        focusManager.clearFocus()
        keyboard?.hide()
        val y = parsedDate.year.coerceIn(1900, 2100)
        val m = parsedDate.monthValue.coerceIn(1, 12)
        year = y
        month = m
        day = parsedDate.dayOfMonth.coerceIn(1, YearMonth.of(y, m).lengthOfMonth())
        hour = parsedTime.hour.coerceIn(0, 23)
        minute = parsedTime.minute.coerceIn(0, 59)
        holdDown = true
        open = true
    }
    if (compact) {
        CompactFormChoice(label, value, holdDown, modifier.testTag(label), singleLineValue = false, onClick = openPicker)
    } else Card(modifier = modifier, insideMargin = PaddingValues(0.dp)) {
        BasicComponent(
            insideMargin = CountUiDefaults.RowPadding,
            title = label,
            summary = if (shortDate && parsedDate.year == LocalDate.now().year) value.substringAfter('-') else value,
            holdDownState = holdDown,
            endActions = { FormChoiceChevron() },
            onClick = openPicker,
            modifier = Modifier.testTag(label),
        )
    }
    CountGlassBottomSheet(
        show = open,
        title = label,
        onDismissRequest = { open = false },
        onDismissFinished = { holdDown = false },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.CardInset),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("日期", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                CountNumberPicker(
                    year,
                    {
                        val safeY = it.coerceIn(1900, 2100)
                        val safeM = month.coerceIn(1, 12)
                        year = safeY
                        day = day.coerceIn(1, YearMonth.of(safeY, safeM).lengthOfMonth())
                    },
                    accessibilityLabel = "年份",
                    modifier = Modifier.weight(1.4f).testTag("$label-年份"),
                    range = 1900..2100,
                    label = { it.toString() },
                )
                CountNumberPicker(
                    month,
                    {
                        val safeY = year.coerceIn(1900, 2100)
                        val safeM = it.coerceIn(1, 12)
                        month = safeM
                        day = day.coerceIn(1, YearMonth.of(safeY, safeM).lengthOfMonth())
                    },
                    accessibilityLabel = "月份",
                    modifier = Modifier.weight(1f).testTag("$label-月份"),
                    range = 1..12,
                    wrapAround = true,
                    label = { String.format(Locale.ROOT, "%02d", it) },
                )
                CountNumberPicker(
                    day,
                    { day = it.coerceIn(1, YearMonth.of(year.coerceIn(1900, 2100), month.coerceIn(1, 12)).lengthOfMonth()) },
                    accessibilityLabel = "日期",
                    modifier = Modifier.weight(1f).testTag("$label-日期"),
                    range = 1..YearMonth.of(year.coerceIn(1900, 2100), month.coerceIn(1, 12)).lengthOfMonth(),
                    wrapAround = true,
                    label = { String.format(Locale.ROOT, "%02d", it) },
                )
            }
            if (includeTime) {
                Text("时间", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    CountNumberPicker(
                        hour,
                        { hour = it },
                        accessibilityLabel = "小时",
                        modifier = Modifier.weight(1f).testTag("$label-小时"),
                        range = 0..23,
                        wrapAround = true,
                        label = { String.format(Locale.ROOT, "%02d", it) },
                    )
                    Text(":", style = MiuixTheme.textStyles.body1)
                    CountNumberPicker(
                        minute,
                        { minute = it },
                        accessibilityLabel = "分钟",
                        modifier = Modifier.weight(1f).testTag("$label-分钟"),
                        range = 0..59,
                        wrapAround = true,
                        label = { String.format(Locale.ROOT, "%02d", it) },
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                TextButton(text = "取消", onClick = { open = false }, modifier = Modifier.weight(1f))
                Button(
                    onClick = {
                        val safeYear = year.coerceIn(1900, 2100)
                        val safeMonth = month.coerceIn(1, 12)
                        val safeDay = day.coerceIn(1, YearMonth.of(safeYear, safeMonth).lengthOfMonth())
                        val safeHour = hour.coerceIn(0, 23)
                        val safeMinute = minute.coerceIn(0, 59)
                        val date = LocalDate.of(safeYear, safeMonth, safeDay)
                        onValueChange(
                            if (includeTime) LocalDateTime.of(date, java.time.LocalTime.of(safeHour, safeMinute)).format(transactionTimeFormatter)
                            else date.format(DateTimeFormatter.ISO_LOCAL_DATE),
                        )
                        open = false
                    },
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) { Text("确认") }
            }
        }
    }
}

internal fun parseOptionalDiscountMinor(raw: String): Long {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return 0L
    val parsed = Money.parse(trimmed)
    require(parsed >= 0L) { "优惠金额不能为负" }
    return parsed
}
