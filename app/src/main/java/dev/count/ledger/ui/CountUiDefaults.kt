package dev.count.ledger.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.dp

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
