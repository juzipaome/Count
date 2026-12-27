package dev.count.ledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.count.ledger.core.AaSplit
import dev.count.ledger.core.Money
import dev.count.ledger.core.reimbursementMinor
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.GlassScrollableTabRow
import top.yukonga.miuix.kmp.glass.GlassTabRow
import top.yukonga.miuix.kmp.glass.GlassTabRowDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

// Miuix rc04 GlassPage.kt and NumberPickerSection.kt. Null means manual, including unknown.
@Composable
internal fun SettlementCalculator(
    aa: Boolean,
    total: Long?,
    mode: Int?,
    onMode: (Int?) -> Unit,
    expected: String,
    onManual: (String) -> Unit,
    busy: Boolean,
) {
    val title = if (aa) "平摊人数" else "报销比例"
    val presets = if (aa) listOf(2, 3, 4) else listOf(100, 80)
    val customLabel = when {
        mode == null -> "按金额"
        mode in presets -> "自定义"
        aa -> "${mode}人"
        else -> "$mode%"
    }
    val tabs = (if (aa) listOf("2人", "3人", "4人") else listOf("全额", "80%")) + customLabel
    val index = presets.indexOf(mode).takeIf { it >= 0 } ?: tabs.lastIndex
    var picking by rememberSaveable { mutableStateOf(false) }
    var byAmount by rememberSaveable { mutableStateOf(false) }
    var pending by rememberSaveable { mutableIntStateOf(0) }
    val inputField = rememberDraftText()
    var input by inputField
    val label = if (aa) "预计 AA 金额（可选）" else "预计报销金额（可选）"
    val focus = LocalFocusManager.current
    val select: (Int) -> Unit = { position ->
        if (!busy) {
            focus.clearFocus()
            if (position == presets.size) {
                pending = mode?.takeUnless { it in presets } ?: if (aa) 5 else 90
                byAmount = mode == null
                input = expected
                picking = true
            } else {
                onMode(presets[position])
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = CountUiDefaults.CardInset)
        .padding(bottom = CountUiDefaults.FormSpacing).testTag(title),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
        Text(if (aa) "AA 分摊" else "报销方式", style = MiuixTheme.textStyles.body2)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val colors = GlassTabRowDefaults.primaryColors().copy(selectedContentColor = MiuixTheme.colorScheme.onPrimary)
            val gap = 4.dp
            val minimum = 32.dp + 45.dp * LocalDensity.current.fontScale
            if (maxWidth >= minimum * tabs.size + gap * tabs.lastIndex) {
                GlassTabRow(tabs, index, select, backdrop = null, modifier = Modifier.fillMaxWidth(),
                    tabGap = gap, colors = colors)
            } else {
                GlassScrollableTabRow(tabs, index, select, backdrop = null, modifier = Modifier.fillMaxWidth(),
                    tabGap = gap, minTabWidth = minimum, colors = colors)
            }
        }
        if (mode == null) {
            val caption = if (aa) "预计收回" else "预计报销"
            val formattedExpected = expected.takeIf { it.isNotBlank() }?.let { raw ->
                runCatching { Money.parse(raw) }.getOrNull()?.let(Money::formatDisplay) ?: raw
            } ?: "未填"
            Text("$caption $formattedExpected", style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        } else {
            val tooSmall = aa && total != null && total < mode
            val summary = when {
                total == null -> "填写实付金额后自动计算"
                tooSmall -> "每人不足 0.01，请减少人数或按金额填写"
                aa -> {
                    val split = AaSplit(total, mode)
                    "每人 ${Money.formatDisplay(split.shareMinor)} · 自己承担 ${Money.formatDisplay(split.payerMinor)} · 预计收回 ${Money.formatDisplay(split.expectedMinor)}"
                }
                else -> {
                    val reim = reimbursementMinor(total, mode)
                    "预计报销 ${Money.formatDisplay(reim)} · 自己承担 ${Money.formatDisplay(Money.subtract(total, reim))}"
                }
            }
            Text(summary, style = MiuixTheme.textStyles.footnote1,
                color = if (tooSmall) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
    if (pending > 0) CountGlassBottomSheet(
        show = picking,
        title = if (aa) "自定义 AA" else "自定义报销",
        onDismissRequest = { picking = false },
    ) {
        Column(Modifier.padding(horizontal = CountUiDefaults.CardInset),
            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            GlassTabRow(
                tabs = listOf(if (aa) "按人数" else "按比例", "按金额"),
                selectedIndex = if (byAmount) 1 else 0,
                onSelect = { focus.clearFocus(); byAmount = it == 1 },
                backdrop = null,
                modifier = Modifier.fillMaxWidth(),
                colors = GlassTabRowDefaults.primaryColors().copy(selectedContentColor = MiuixTheme.colorScheme.onPrimary),
            )
            fun manualAmount() = runCatching { Money.parse(input) }.getOrNull()?.takeIf { it >= 0L }
            val invalid = byAmount && input.isNotBlank() && manualAmount() == null
            if (byAmount) {
                FormText(inputField, label, KeyboardType.Decimal)
                Text(if (invalid) "请填写非负金额，最多两位小数" else "留空表示暂时不知道金额",
                    style = MiuixTheme.textStyles.footnote1,
                    color = if (invalid) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary)
            } else {
                NumberPicker(value = pending, onValueChange = { pending = it },
                    range = if (aa) 2..maxOf(100, pending) else 1..100,
                    label = { if (aa) "${it}人" else "$it%" }, modifier = Modifier.fillMaxWidth())
                val hint = when {
                    total == null -> if (aa) "人数包含自己" else "按实付金额计算"
                    !aa -> "预计报销 ${Money.formatDisplay(reimbursementMinor(total, pending))}"
                    total < pending -> "每人不足 0.01，请减少人数或按金额填写"
                    else -> "含自己 · 每人 ${Money.formatDisplay(AaSplit(total, pending).shareMinor)}"
                }
                Text(hint, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                TextButton(text = "取消", onClick = { picking = false }, modifier = Modifier.weight(1f))
                Button(onClick = {
                    if (byAmount) {
                        val value = if (input.isBlank()) "" else manualAmount()?.let(Money::format) ?: return@Button
                        onManual(value)
                    }
                    onMode(if (byAmount) null else pending)
                    picking = false
                }, enabled = !busy && !invalid && (byAmount || !aa || total == null || total >= pending),
                    colors = ButtonDefaults.buttonColorsPrimary(), modifier = Modifier.weight(1f)) {
                    Text("确定", color = MiuixTheme.colorScheme.onPrimary)
                }
            }
        }
    }
}

