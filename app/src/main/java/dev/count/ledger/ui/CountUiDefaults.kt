package dev.count.ledger.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** App density choices passed through Miuix's existing component parameters. */
internal object CountUiDefaults {
    val PagePadding = 12.dp
    val TopBarActionSpacing = 8.dp
    val MenuGlyphSize = 24.dp
    val CardInset = 16.dp
    val DividerIndent = CardInset
    val CardPadding = PaddingValues(CardInset)
    val SectionSpacing = 16.dp
    val RowPadding = PaddingValues(horizontal = CardInset, vertical = 8.dp)
    val ListSpacing = 8.dp
    val FormSpacing = 12.dp
    val TrailingIconSize = 16.dp
    val AccountBadgeSize = 36.dp
    val AccountGlyphSize = 20.dp
    val GlassActionGlyphSize = 28.dp
}

// Inset pages already supply 12dp of the 28dp used by Miuix SmallTitle.
@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    SmallTitle(text, modifier = modifier, insideMargin = CountUiDefaults.RowPadding)
}

internal val PendingDotColor = Color(0xFFE9A139)

@Composable
internal fun StatusHintPill(text: String, isError: Boolean = false) {
    val isDark = LocalCountDarkTheme.current
    val container = when {
        isError -> MiuixTheme.colorScheme.error.copy(alpha = 0.14f)
        isDark -> Color(0xFF4A351D)
        else -> Color(0xFFFFF2DB)
    }
    val content = when {
        isError -> MiuixTheme.colorScheme.error
        isDark -> Color(0xFFFFC271)
        else -> Color(0xFF965709)
    }
    Surface(color = container, shape = RoundedCornerShape(6.dp)) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            color = content,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
