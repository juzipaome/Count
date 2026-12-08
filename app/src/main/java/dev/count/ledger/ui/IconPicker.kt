package dev.count.ledger.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
internal fun IconPickerField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    defaultGroup: String = "推荐",
    onSelected: (String) -> Unit,
) {
    var open by rememberSaveable(label) { mutableStateOf(false) }
    var holdDown by rememberSaveable(label) { mutableStateOf(false) }
    var search by rememberSaveable(label) { mutableStateOf("") }
    var searchExpanded by remember { mutableStateOf(false) }
    var activeGroup by rememberSaveable(label) { mutableStateOf(defaultGroup) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    val dismiss = { open = false }
    val choose: (String) -> Unit = { key ->
        onSelected(key)
        open = false
    }
    val openPicker = {
        focusManager.clearFocus()
        keyboard?.hide()
        search = ""
        searchExpanded = false
        activeGroup = defaultGroup
        holdDown = true
        open = true
    }

    Card(modifier = modifier, insideMargin = PaddingValues(0.dp)) {
        BasicComponent(
            insideMargin = CountUiDefaults.RowPadding,
            title = label,
            summary = BadgeIcons.labelFor(value),
            startAction = { BadgeTile(value) },
            holdDownState = holdDown,
            endActions = { FormChoiceChevron() },
            onClick = openPicker,
            modifier = Modifier.testTag(label),
        )
    }

    CountGlassBottomSheet(
        show = open,
        title = "选择$label",
        onDismissRequest = dismiss,
        onDismissFinished = { holdDown = false },
    ) {
        val displayed = remember(search, activeGroup) {
            BadgeIcons.filterIcons(search, activeGroup)
        }
        val displayedKeys = remember(displayed) { displayed.mapTo(HashSet()) { it.key } }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CountSearchBar(
                query = search,
                onQueryChange = { next ->
                    search = next
                    if (next.isNotEmpty() && !searchExpanded) searchExpanded = true
                },
                expanded = searchExpanded,
                onExpandedChange = { searchExpanded = it },
                inputModifier = Modifier.testTag("选项搜索"),
                label = "搜索全部图标（中/英文）",
            )
            if (search.isBlank()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = CountUiDefaults.CardInset),
                ) {
                    items(BadgeIcons.groups, key = { it }) { grp ->
                        SelectableFilterChip(
                            label = grp,
                            selected = grp == activeGroup,
                            onClick = { activeGroup = grp },
                            modifier = Modifier.testTag("图标分组-$grp"),
                        )
                    }
                }
            }
            if (displayed.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 340.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "没有匹配的图标",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 68.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 340.dp)
                        .padding(horizontal = CountUiDefaults.ListSpacing)
                        .scrollEndHaptic()
                        .overScrollVertical()
                        .testTag("选项列表"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(displayed, key = { it.key }) { spec ->
                        val isSelected = BadgeIcons.isIconSelected(spec.key, value, displayedKeys)
                        val shape = RoundedCornerShape(12.dp)
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .clip(shape)
                                .then(
                                    if (isSelected) {
                                        Modifier
                                            .background(MiuixTheme.colorScheme.tertiaryContainer, shape)
                                            .border(1.dp, MiuixTheme.colorScheme.onTertiaryContainer, shape)
                                    } else {
                                        Modifier
                                    }
                                )
                                .clickable { choose(spec.key) }
                                .semantics {
                                    selected = isSelected
                                    stateDescription = if (isSelected) "已选中" else "未选中"
                                }
                                .padding(horizontal = 4.dp, vertical = 6.dp)
                                .testTag("选项-${spec.key}"),
                        ) {
                            BadgeTile(spec.key)
                            Text(
                                text = spec.label,
                                style = MiuixTheme.textStyles.footnote2,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) MiuixTheme.colorScheme.onTertiaryContainer else MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
            TextButton(text = "取消", onClick = dismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}
