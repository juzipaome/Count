package dev.count.ledger.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.count.ledger.data.Category
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

internal data class CategoryBranch(
    val root: Category,
    val children: List<Category>,
)

internal fun filterSelectableCategories(categories: List<Category>, direction: String): List<Category> {
    val active = categories.filter { it.direction == direction && !it.archived }
    val activeRoots = active.filter { it.parentId == null }.mapTo(HashSet()) { it.id }
    return active.filter { it.parentId == null || it.parentId in activeRoots }
}

internal fun buildCategoryTree(categories: List<Category>): List<CategoryBranch> {
    val comparator = compareBy<Category>({ it.sortOrder }, { it.id })
    val roots = categories.filter { it.parentId == null }.sortedWith(comparator)
    val rootIds = roots.mapTo(HashSet()) { it.id }
    val byParent = categories.filter { it.parentId != null }.groupBy { it.parentId!! }
    val branches = roots.map { root ->
        CategoryBranch(root = root, children = byParent[root.id].orEmpty().sortedWith(comparator))
    }
    val orphans = categories.filter { it.parentId != null && it.parentId !in rootIds }.sortedWith(comparator)
    return branches + orphans.map { CategoryBranch(root = it, children = emptyList()) }
}

internal fun resolveInitialRootId(tree: List<CategoryBranch>, selectedId: Long?): Long? {
    if (tree.isEmpty()) return null
    if (selectedId != null) {
        tree.firstOrNull { branch ->
            branch.root.id == selectedId || branch.children.any { it.id == selectedId }
        }?.let { return it.root.id }
    }
    return tree.firstOrNull { it.children.isNotEmpty() }?.root?.id ?: tree.firstOrNull()?.root?.id
}

internal fun searchCategoryTree(
    tree: List<CategoryBranch>,
    query: String,
    allowParentWithChildren: Boolean = false,
): List<Pair<Category, String>> {
    val q = query.trim()
    val out = ArrayList<Pair<Category, String>>()
    tree.forEach { branch ->
        if ((allowParentWithChildren || branch.children.isEmpty()) &&
            (q.isEmpty() || branch.root.name.contains(q, ignoreCase = true))
        ) {
            out.add(branch.root to branch.root.name)
        }
        branch.children.forEach { child ->
            val full = "${branch.root.name} / ${child.name}"
            if (q.isEmpty() || child.name.contains(q, ignoreCase = true) || full.contains(q, ignoreCase = true)) {
                out.add(child to full)
            }
        }
    }
    return out
}

internal fun formatCategoryDisplay(
    categories: List<Category>,
    selectedId: Long?,
    uncategorizedLabel: String = "未分类",
    allCategories: List<Category> = categories,
): String {
    if (selectedId == null) return uncategorizedLabel
    val selected = categories.firstOrNull { it.id == selectedId }
    if (selected != null) {
        val parent = selected.parentId?.let { pid ->
            categories.firstOrNull { it.id == pid } ?: allCategories.firstOrNull { it.id == pid }
        }
        return if (parent != null) "${parent.name} / ${selected.name}" else selected.name
    }
    val historical = allCategories.firstOrNull { it.id == selectedId } ?: return uncategorizedLabel
    val parent = historical.parentId?.let { pid -> allCategories.firstOrNull { it.id == pid } }
    val label = if (parent != null) "${parent.name} / ${historical.name}" else historical.name
    return "$label（已停用）"
}

@Composable
internal fun CategoryPickerField(
    label: String,
    selectedId: Long?,
    categories: List<Category>,
    modifier: Modifier = Modifier,
    allCategories: List<Category> = categories,
    allowUncategorized: Boolean = false,
    allowParentWithChildren: Boolean = false,
    inCard: Boolean = true,
    compact: Boolean = false,
    trigger: (@Composable (() -> Unit) -> Unit)? = null,
    onSelected: (Long?) -> Unit,
) {
    var open by rememberSaveable(label) { mutableStateOf(false) }
    var holdDown by rememberSaveable(label) { mutableStateOf(false) }
    var search by rememberSaveable(label) { mutableStateOf("") }
    var searchExpanded by remember { mutableStateOf(false) }
    var activeRootId by rememberSaveable(label) { mutableStateOf<Long?>(null) }

    val tree = remember(categories) { buildCategoryTree(categories) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    val dismiss = { open = false }
    val choose: (Long?) -> Unit = { id ->
        onSelected(id)
        open = false
    }
    val openPicker = {
        focusManager.clearFocus()
        keyboard?.hide()
        search = ""
        searchExpanded = false
        activeRootId = resolveInitialRootId(tree, selectedId)
        holdDown = true
        open = true
    }

    val emptyLabel = if (allowUncategorized) "未分类" else "请选择"
    val displayValue = remember(categories, allCategories, selectedId, emptyLabel) {
        formatCategoryDisplay(categories, selectedId, emptyLabel, allCategories)
    }
    val selectedCategory = remember(categories, allCategories, selectedId) {
        selectedId?.let { id ->
            categories.firstOrNull { it.id == id } ?: allCategories.firstOrNull { it.id == id }
        }
    }

    val row: @Composable () -> Unit = {
        if (compact) {
            CompactFormChoice(
                label = label,
                value = displayValue,
                holdDown = holdDown,
                modifier = Modifier.testTag(label),
                onClick = openPicker,
            )
        } else {
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = label,
                summary = displayValue,
                startAction = selectedCategory?.let { cat -> { BadgeTile(cat.iconKey) } },
                holdDownState = holdDown,
                endActions = { FormChoiceChevron() },
                onClick = openPicker,
                modifier = Modifier.testTag(label),
            )
        }
    }

    when {
        trigger != null -> trigger(openPicker)
        inCard -> Card(modifier = modifier, insideMargin = PaddingValues(0.dp)) { row() }
        else -> Box(modifier = modifier) { row() }
    }

    CountGlassBottomSheet(
        show = open,
        title = label,
        onDismissRequest = dismiss,
        onDismissFinished = { holdDown = false },
    ) {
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
                label = "搜索分类",
            )

            if (search.isNotBlank()) {
                val matched = remember(tree, search, allowParentWithChildren) {
                    searchCategoryTree(tree, search, allowParentWithChildren)
                }
                if (matched.isEmpty()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 340.dp)
                            .testTag("选项列表"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "没有匹配的分类",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                } else {
                    LazyColumn(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 340.dp)
                            .scrollEndHaptic()
                            .overScrollVertical()
                            .testTag("选项列表"), overscrollEffect = null,
                    ) {
                        items(matched, key = { it.first.id }) { (cat, display) ->
                            val isChosen = selectedId == cat.id
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = display,
                                startAction = { BadgeTile(cat.iconKey) },
                                endActions = if (isChosen) ({
                                    Icon(
                                        MiuixIcons.Symbol.Ok.toImageVector(),
                                        contentDescription = "已选中",
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }) else null,
                                onClick = { choose(cat.id) },
                                modifier = Modifier
                                    .testTag("选项-${cat.id}")
                                    .semantics {
                                        selected = isChosen
                                        stateDescription = if (isChosen) "已选中" else "未选中"
                                    },
                            )
                        }
                    }
                }
            } else if (tree.isEmpty() && !allowUncategorized) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 340.dp)
                        .testTag("选项列表"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "暂无可选分类",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                val activeBranch = tree.firstOrNull { it.root.id == activeRootId }
                    ?: tree.firstOrNull { it.root.id == resolveInitialRootId(tree, selectedId) }
                    ?: tree.firstOrNull()

                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 200.dp, max = 340.dp),
                ) {
                    LazyColumn(
                        Modifier
                            .weight(0.36f)
                            .fillMaxHeight()
                            .padding(horizontal = 8.dp)
                            .scrollEndHaptic()
                            .overScrollVertical()
                            .testTag("一级分类列表"), overscrollEffect = null,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (allowUncategorized) {
                            item(key = "root-none") {
                                val isNone = selectedId == null
                                val shape = RoundedCornerShape(10.dp)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(shape)
                                        .clickable { choose(null) }
                                        .semantics {
                                            selected = isNone
                                            stateDescription = if (isNone) "已选中" else "未选中"
                                        }
                                        .padding(horizontal = 10.dp, vertical = 10.dp)
                                        .testTag("选项-none"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "未分类",
                                        style = MiuixTheme.textStyles.body2,
                                        fontWeight = if (isNone) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isNone) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (isNone) {
                                        Icon(
                                            MiuixIcons.Symbol.Ok.toImageVector(),
                                            contentDescription = null,
                                            tint = MiuixTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                        items(tree, key = { it.root.id }) { branch ->
                            val isBrowsed = activeBranch?.root?.id == branch.root.id
                            val containsSelection = selectedId != null && (
                                branch.root.id == selectedId || branch.children.any { it.id == selectedId }
                                )
                            val shape = RoundedCornerShape(10.dp)
                            val rowColor = when {
                                isBrowsed -> MiuixTheme.colorScheme.onPrimaryContainer
                                containsSelection -> MiuixTheme.colorScheme.primary
                                else -> MiuixTheme.colorScheme.onSurface
                            }
                            val iconTint = when {
                                isBrowsed -> MiuixTheme.colorScheme.onPrimaryContainer
                                containsSelection -> MiuixTheme.colorScheme.primary
                                else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(shape)
                                    .background(if (isBrowsed) MiuixTheme.colorScheme.primaryContainer else Color.Transparent)
                                    .clickable {
                                        if (branch.children.isEmpty()) choose(branch.root.id)
                                        else activeRootId = branch.root.id
                                    }
                                    .semantics {
                                        selected = containsSelection
                                        stateDescription = when {
                                            isBrowsed && containsSelection -> "已选中且正在浏览"
                                            isBrowsed -> "正在浏览"
                                            containsSelection -> "包含已选分类"
                                            else -> "未选中"
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 10.dp)
                                    .testTag("大类-${branch.root.id}"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = badgeIcon(branch.root.iconKey),
                                    contentDescription = null,
                                    tint = iconTint,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = branch.root.name,
                                    style = MiuixTheme.textStyles.body2,
                                    fontWeight = if (isBrowsed || containsSelection) FontWeight.SemiBold else FontWeight.Normal,
                                    color = rowColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    Box(
                        Modifier
                            .padding(vertical = 4.dp)
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(MiuixTheme.colorScheme.dividerLine),
                    )

                    LazyColumn(
                        Modifier
                            .weight(0.64f)
                            .fillMaxHeight()
                            .scrollEndHaptic()
                            .overScrollVertical()
                            .testTag("选项列表"), overscrollEffect = null,
                    ) {
                        if (activeBranch != null) {
                            val showRootOption = allowParentWithChildren || activeBranch.children.isEmpty()
                            if (showRootOption) {
                                item(key = activeBranch.root.id) {
                                    val isRootSelected = selectedId == activeBranch.root.id
                                    BasicComponent(
                                        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                        title = activeBranch.root.name,
                                        summary = if (activeBranch.children.isNotEmpty()) "包含全部二级分类" else null,
                                        startAction = { BadgeTile(activeBranch.root.iconKey) },
                                        endActions = if (isRootSelected) ({
                                            Icon(
                                                MiuixIcons.Symbol.Ok.toImageVector(),
                                                contentDescription = "已选中",
                                                tint = MiuixTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }) else null,
                                        onClick = { choose(activeBranch.root.id) },
                                        modifier = Modifier
                                            .testTag("选项-${activeBranch.root.id}")
                                            .semantics {
                                                selected = isRootSelected
                                                stateDescription = if (isRootSelected) "已选中" else "未选中"
                                            },
                                    )
                                }
                            }
                            if (activeBranch.children.isNotEmpty()) {
                                if (showRootOption) {
                                    item(key = "divider-${activeBranch.root.id}") {
                                        HorizontalDivider(Modifier.padding(horizontal = 12.dp))
                                    }
                                }
                                items(activeBranch.children, key = { it.id }) { child ->
                                    val isChildSelected = selectedId == child.id
                                    BasicComponent(
                                        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                        title = child.name,
                                        startAction = { BadgeTile(child.iconKey) },
                                        endActions = if (isChildSelected) ({
                                            Icon(
                                                MiuixIcons.Symbol.Ok.toImageVector(),
                                                contentDescription = "已选中",
                                                tint = MiuixTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }) else null,
                                        onClick = { choose(child.id) },
                                        modifier = Modifier
                                            .testTag("选项-${child.id}")
                                            .semantics {
                                                selected = isChildSelected
                                                stateDescription = if (isChildSelected) "已选中" else "未选中"
                                            },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            TextButton(text = "取消", onClick = dismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}
