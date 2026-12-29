package dev.count.ledger.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.NumberPicker

// rc06 NumberPicker exposes its value but no accessibility adjustment actions.
@Composable
internal fun CountNumberPicker(
    value: Int,
    onValueChange: (Int) -> Unit,
    accessibilityLabel: String,
    modifier: Modifier = Modifier,
    range: IntRange,
    wrapAround: Boolean = false,
    label: (Int) -> String = { it.toString() },
) {
    if (range.isEmpty()) return
    val current = value.coerceIn(range)
    fun change(next: Int): Boolean {
        val clamped = next.coerceIn(range)
        if (clamped == current) return false
        onValueChange(clamped)
        return true
    }
    NumberPicker(
        value = current,
        onValueChange = { onValueChange(it.coerceIn(range)) },
        range = range,
        wrapAround = wrapAround,
        label = label,
        modifier = modifier.clearAndSetSemantics {
            contentDescription = "$accessibilityLabel，${label(current)}"
            progressBarRangeInfo = ProgressBarRangeInfo(
                current.toFloat(), range.first.toFloat()..range.last.toFloat(),
                (range.last - range.first - 1).coerceAtLeast(0),
            )
            setProgress { target ->
                target.isFinite() && change(target.coerceIn(range.first.toFloat(), range.last.toFloat()).roundToInt())
            }
            customActions = listOf(
                CustomAccessibilityAction("减少$accessibilityLabel") {
                    change(if (current > range.first) current - 1 else if (wrapAround) range.last else current)
                },
                CustomAccessibilityAction("增加$accessibilityLabel") {
                    change(if (current < range.last) current + 1 else if (wrapAround) range.first else current)
                },
            )
        },
    )
}
