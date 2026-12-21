package dev.count.ledger.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.IconButtonDefaults
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.basic.SearchBarDefaults
import top.yukonga.miuix.kmp.basic.SearchClearButton
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassIconDropdownMenu
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val LocalCountBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

internal val LocalCountPagePadding = staticCompositionLocalOf { PaddingValues(0.dp) }

internal val LocalCountSnackbarHost = staticCompositionLocalOf<SnackbarHostState?> { null }

internal data class QuickAddAccountHost(
    val createdAccount: String?,
    val requestAdd: (slot: String) -> Unit,
    val clearCreated: () -> Unit,
)

internal val LocalQuickAddAccount = staticCompositionLocalOf<QuickAddAccountHost?> { null }

// rc04 Symbol vectors use autoMirror = false. Keep the direction of the former Glass arrows.
@Composable
internal fun Modifier.mirrorInRtl(): Modifier =
    if (LocalLayoutDirection.current == LayoutDirection.Rtl) scale(scaleX = -1f, scaleY = 1f) else this

@Composable
internal fun countTopPadding(): Dp = LocalCountPagePadding.current.calculateTopPadding()

@Composable
internal fun secondaryContentPadding(extraBottom: Dp = 0.dp): PaddingValues {
    val edge = CountUiDefaults.PagePadding
    return PaddingValues(
        start = edge,
        top = countTopPadding() + edge,
        end = edge,
        bottom = countBottomPadding() + edge + extraBottom,
    )
}

@Composable
internal fun countBottomPadding(): Dp = LocalCountPagePadding.current.calculateBottomPadding()

@Composable
internal fun rememberCountBackdrop(): LayerBackdrop? =
    if (isRuntimeShaderSupported()) rememberLayerBackdrop() else null

internal fun Modifier.recordCountBackdrop(backdrop: LayerBackdrop?): Modifier =
    if (backdrop == null) this else layerBackdrop(backdrop)

@Composable
internal fun CountGlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    backdrop: Backdrop? = null,
    size: Dp = GlassTopAppBarDefaults.ButtonSize,
    content: @Composable () -> Unit,
) {
    GlassIconButton(
        onClick = { if (enabled) onClick() },
        modifier = if (enabled) modifier else modifier.alpha(0.4f).semantics { disabled() },
        backdrop = backdrop,
        size = size,
        content = content,
    )
}

@Composable
internal fun CountGlassBottomSheet(
    show: Boolean,
    title: String,
    onDismissRequest: () -> Unit,
    onDismissFinished: (() -> Unit)? = null,
    startAction: @Composable (() -> Unit)? = null,
    endAction: @Composable (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    GlassBottomSheet(
        show = show,
        title = title,
        backdrop = LocalCountBackdrop.current,
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
        startAction = startAction,
        endAction = endAction,
    ) {
        Box(Modifier.navigationBarsPadding()) { content() }
    }
}

@Composable
internal fun CountGlassDialog(
    show: Boolean,
    title: String,
    summary: String? = null,
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    GlassDialog(
        show = show,
        title = title,
        summary = summary,
        backdrop = LocalCountBackdrop.current,
        onDismissRequest = onDismissRequest,
        content = content,
    )
}

@Composable
internal fun CountDialogButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: GlassDialogButtonRole = GlassDialogButtonRole.Normal,
) {
    GlassDialogButton(onClick = onClick, modifier = modifier, enabled = enabled, role = role) {
        Text(text, style = MiuixTheme.textStyles.button)
    }
}

@Composable
internal fun CountInfoIcon(
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    contentDescription: String = "${title}说明",
    topBar: Boolean = false,
) {
    var show by remember { mutableStateOf(false) }
    val glyph: @Composable () -> Unit = {
        Icon(
            imageVector = MiuixIcons.Symbol.Info.toImageVector(),
            contentDescription = contentDescription,
            tint = if (topBar) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurfaceVariantActions,
            modifier = Modifier.size(if (topBar) CountUiDefaults.GlassActionGlyphSize else 18.dp),
        )
    }
    if (topBar) CountGlassIconButton(onClick = { show = true }, modifier = modifier, content = glyph)
    else IconButton(onClick = { show = true }, modifier = modifier.size(28.dp), content = glyph)
    CountGlassDialog(
        show = show,
        title = title,
        summary = text,
        onDismissRequest = { show = false },
    ) {
        CountDialogButton(
            text = "知道了",
            role = GlassDialogButtonRole.Primary,
            onClick = { show = false },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun CountTopBarActions(content: @Composable RowScope.() -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.TopBarActionSpacing), content = content)
}

@Composable
internal fun CountGlassMenu(
    entry: DropdownEntry,
    enabled: Boolean = true,
    inline: Boolean = false,
    content: @Composable () -> Unit,
) {
    // Adapted from Miuix v0.9.5-beta01 MainPage.kt. Apache-2.0, compose-miuix-ui contributors.
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) show = false }
    val anchor = rememberGlassPopupAnchor()
    val backdrop = LocalCountBackdrop.current
    val modifier = Modifier.glassPopupAnchor(
        anchor = anchor,
        cornerRadius = if (inline) IconButtonDefaults.CornerRadius else GlassTopAppBarDefaults.ButtonSize / 2,
        floating = !inline,
    )
    val anchorIcon: @Composable () -> Unit = {
        Box(Modifier.glassPopupAnchorContent(anchor)) { content() }
    }
    if (inline) {
        IconButton(onClick = { show = !show }, enabled = enabled, modifier = modifier, content = anchorIcon)
    } else {
        CountGlassIconButton(onClick = { show = !show }, enabled = enabled, modifier = modifier, content = anchorIcon)
    }
    TopLayer {
        GlassIconDropdownMenu(
            show = show && enabled,
            onDismissRequest = { show = false },
            anchor = anchor,
            anchorContent = content,
            entries = listOf(entry),
            backdrop = backdrop,
        )
    }
}

/**
 * Shared Miuix v0.9.5-beta01 standard SearchBar + InputField used across all search surfaces.
 */
@Composable
internal fun CountSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
    label: String = "搜索",
    onSearch: (String) -> Unit = {},
    onCancel: (() -> Unit)? = null,
    cancelTag: String? = null,
    clearTag: String? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    SearchBar(
        inputField = {
            InputField(
                query = query,
                onQueryChange = onQueryChange,
                onSearch = { q ->
                    onSearch(q)
                    focusManager.clearFocus()
                    keyboard?.hide()
                },
                expanded = expanded,
                onExpandedChange = onExpandedChange,
                modifier = Modifier.fillMaxWidth().then(inputModifier),
                label = label,
                leadingIcon = {
                    Icon(
                        MiuixIcons.Symbol.Search.toImageVector(),
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier
                            .padding(
                                start = SearchBarDefaults.LeadingIconStartPadding,
                                end = SearchBarDefaults.LeadingIconEndPadding,
                            )
                            .size(18.dp),
                    )
                },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        SearchClearButton(
                            onClick = { onQueryChange("") },
                            contentDescription = "清空搜索",
                            modifier = Modifier
                                .padding(
                                    start = SearchBarDefaults.TrailingIconStartPadding,
                                    end = SearchBarDefaults.TrailingIconEndPadding,
                                )
                                .then(if (clearTag != null) Modifier.testTag(clearTag) else Modifier),
                        )
                    }
                } else null,
            )
        },
        onExpandedChange = onExpandedChange,
        modifier = modifier.fillMaxWidth(),
        insideMargin = DpSize(0.dp, 0.dp),
        expanded = expanded,
        outsideEndAction = {
            Text(
                text = "取消",
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(start = 12.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        if (onCancel != null) {
                            onCancel()
                        } else {
                            if (query.isNotEmpty()) onQueryChange("")
                            onExpandedChange(false)
                        }
                    }
                    .padding(horizontal = 4.dp, vertical = 6.dp)
                    .then(if (cancelTag != null) Modifier.testTag(cancelTag) else Modifier),
            )
        },
        content = content,
    )
}
