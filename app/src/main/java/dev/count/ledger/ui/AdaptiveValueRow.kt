package dev.count.ledger.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class ValueRowLabel {
    Wrap, Ellipsize, KeepTogether,
}

/** Place the value at the trailing edge, below the label only when needed, in one measure pass. */
@Composable
internal fun AdaptiveValueRow(
    modifier: Modifier = Modifier,
    align: Alignment.Vertical = Alignment.CenterVertically,
    labelPolicy: ValueRowLabel = ValueRowLabel.Wrap,
    label: @Composable () -> Unit,
    value: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            Box { label() }
            Box { value() }
        },
    ) { (start, end), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val trailing = end.measure(loose)
        val spacing = if (trailing.width == 0) 0 else CountUiDefaults.ListSpacing.roundToPx()
        val available = constraints.maxWidth - trailing.width - spacing
        val stacked = constraints.hasBoundedWidth && trailing.width > 0 && run {
            val preferred = start.maxIntrinsicWidth(Constraints.Infinity)
            val minimum = when (labelPolicy) {
                ValueRowLabel.Wrap -> minOf(preferred, maxOf(112.sp.roundToPx(), preferred / 2))
                ValueRowLabel.Ellipsize -> minOf(preferred, 112.sp.roundToPx())
                ValueRowLabel.KeepTogether -> preferred
            }
            available < minimum
        }
        val leading = start.measure(
            if (stacked || !constraints.hasBoundedWidth) loose else loose.copy(maxWidth = available),
        )
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth
            else constraints.constrainWidth(leading.width + spacing + trailing.width)
        val gap = 4.dp.roundToPx()
        val height = if (stacked) leading.height + gap + trailing.height else maxOf(leading.height, trailing.height)
        layout(width, height) {
            leading.placeRelative(0, if (stacked) 0 else align.align(leading.height, height))
            trailing.placeRelative(width - trailing.width, when {
                stacked -> leading.height + gap
                else -> align.align(trailing.height, height)
            })
        }
    }
}
