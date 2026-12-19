package dev.count.ledger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.awaitCancellation
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Calculator
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

// Miuix v0.9.5-rc04 example/component/{TextFieldSection,ButtonSection}.kt
// and docs/zh_CN/components/basic/textfield.md (trailing IconButton).
// Copyright 2025, compose-miuix-ui contributors. SPDX-License-Identifier: Apache-2.0
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun RecordingAmountField(
    state: TextFieldState,
    label: String,
    enabled: Boolean,
    calculation: RecordingCalculation?,
    showOperators: Boolean = false,
    warning: String? = null,
    onToggleOperators: (() -> Unit)? = null,
) {
    val field = @Composable {
        TextField(
            state = state,
            label = when {
                calculation != null -> "$label  ${calculation.hint}"
                !warning.isNullOrBlank() -> "$label · $warning"
                else -> label
            },
            colors = TextFieldDefaults.textFieldColors(
                labelColor = when {
                    calculation?.result != null -> MiuixTheme.colorScheme.primary
                    calculation != null && state.text.last() !in amountOperators -> MiuixTheme.colorScheme.error
                    !warning.isNullOrBlank() -> MiuixTheme.colorScheme.error
                    else -> MiuixTheme.colorScheme.onSecondaryContainer
                },
            ),
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag(label),
            textStyle = MiuixTheme.textStyles.title1,
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            trailingIcon = if (onToggleOperators == null) null else {
                {
                    IconButton(
                        onClick = onToggleOperators,
                        enabled = enabled,
                        modifier = Modifier.padding(end = CountUiDefaults.PagePadding).testTag("金额计算器"),
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Symbol.Calculator.toImageVector(),
                            tint = if (showOperators) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSecondaryContainer,
                            contentDescription = if (showOperators) "收起运算键" else "展开运算键",
                            modifier = Modifier.size(CountUiDefaults.MenuGlyphSize),
                        )
                    }
                }
            },
        )
    }
    if (onToggleOperators != null) {
        // Keep native selection, paste and accessibility editing without opening a second keyboard.
        InterceptPlatformTextInput(interceptor = { _, _ -> awaitCancellation() }) { field() }
    } else {
        field()
    }
}

@Composable
internal fun RecordingKeypad(
    state: TextFieldState,
    enabled: Boolean,
    actionLabel: String,
    actionEnabled: Boolean,
    onAction: () -> Unit,
    compact: Boolean,
    showOperators: Boolean,
) {
    val gap = if (compact) 4.dp else CountUiDefaults.ListSpacing
    val keyHeight = 48.dp
    val spacing = Arrangement.spacedBy(gap)
    val margin = PaddingValues(horizontal = 4.dp)
    Row(Modifier.fillMaxWidth().testTag("记账数字键盘"), horizontalArrangement = spacing) {
        Column(Modifier.weight(if (showOperators) 4f else 3f), verticalArrangement = spacing) {
            val rows = if (showOperators) listOf("123÷", "456×", "789−", "0.+") else listOf("123", "456", "789", "0.")
            for (row in rows) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = spacing) {
                    for (key in row) {
                        val operatorName = when (key) {
                            '+' -> "加"
                            '−' -> "减"
                            '×' -> "乘"
                            '÷' -> "除"
                            else -> null
                        }
                        TextButton(
                            text = key.toString(),
                            onClick = { state.enterKey(key) },
                            enabled = enabled && (operatorName == null || state.text.isNotEmpty()),
                            colors = if (operatorName == null) ButtonDefaults.textButtonColors()
                                else ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.primary),
                            textStyle = MiuixTheme.textStyles.title2,
                            insideMargin = margin,
                            modifier = Modifier.weight(if (key == '0') 2f else 1f)
                                .height(keyHeight).testTag("金额键-$key")
                                .semantics { if (operatorName != null) contentDescription = operatorName },
                        )
                    }
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = spacing) {
            TextButton(
                text = "退格",
                onClick = {
                    state.edit {
                        val start = if (selection.collapsed) (selection.start - 1).coerceAtLeast(0) else selection.min
                        replace(start, selection.max, "")
                        selection = TextRange(start)
                    }
                },
                enabled = enabled && state.text.isNotEmpty(),
                insideMargin = margin,
                modifier = Modifier.fillMaxWidth().height(keyHeight).testTag("金额退格"),
            )
            TextButton(
                text = "清空",
                onClick = { state.edit { replace(0, length, "") } },
                enabled = enabled && state.text.isNotEmpty(),
                insideMargin = margin,
                modifier = Modifier.fillMaxWidth().height(keyHeight).testTag("金额清空"),
            )
            TextButton(
                text = if (actionLabel == "确认入账") "入账" else actionLabel,
                textStyle = if (actionLabel == "=") MiuixTheme.textStyles.title2 else null,
                onClick = onAction,
                enabled = actionEnabled,
                colors = ButtonDefaults.textButtonColorsPrimary(),
                insideMargin = margin,
                modifier = Modifier.fillMaxWidth().height(keyHeight * 2 + gap).testTag(actionLabel)
                    .semantics { contentDescription = if (actionLabel == "=") "计算结果" else actionLabel },
            )
        }
    }
}

private fun TextFieldState.enterKey(key: Char) {
    edit {
        val text = asCharSequence().toString()
        var start = selection.min
        var end = selection.max
        var insert = key.toString()
        if (key in amountOperators) {
            if (start == 0) return@edit
            if (text[start - 1] in amountOperators) start--
            if (end < length && text[end] in amountOperators) end++
        } else {
            val left = text.substring(0, start).takeLastWhile { it !in amountOperators }
            val right = text.substring(end).takeWhile { it !in amountOperators }
            if (key == '.' && left.isEmpty()) insert = "0."
            if (key != '.' && left == "0" && (right.isEmpty() || right.startsWith('.'))) start--
            val number = left + insert + right
            if (number.count { it == '.' } > 1 || number.substringAfter('.', "").length > 2) return@edit
        }
        if (length - (end - start) + insert.length > maxExpressionLength) return@edit
        replace(start, end, insert)
        selection = TextRange(start + insert.length)
    }
}
