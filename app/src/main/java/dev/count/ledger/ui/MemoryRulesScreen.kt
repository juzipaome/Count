package dev.count.ledger.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.data.CategoryAccountPreference
import dev.count.ledger.data.ClassificationRule
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassTabRow
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PagerGestureNestedScrollConnection
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.pagerGestureOverride
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private enum class ClearMemoryMode { AUTO_ONLY, ALL }

@Composable
internal fun MemoryRulesRoute(
    state: FoundationState,
    model: FoundationViewModel,
    busy: Boolean,
    onBack: () -> Unit,
    onShowMessage: (String) -> Unit,
    onShowUndo: (String, () -> Unit) -> Unit,
) {
    val rules by model.classificationRules.collectAsStateWithLifecycle()
    val prefs by model.categoryAccountPreferenceList.collectAsStateWithLifecycle()
    val pagerState = rememberPagerState { 2 }
    val pagerNav = rememberMainPagerState(pagerState)
    val fling = PagerDefaults.flingBehavior(pagerState, snapAnimationSpec = PagerNavigationSpringSpec)

    var showRuleSheet by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<ClassificationRule?>(null) }
    var ruleDirection by remember { mutableStateOf("EXPENSE") }
    var ruleMatchType by remember { mutableStateOf(ClassificationRule.MATCH_CONTAINS) }
    var rulePattern by remember { mutableStateOf("") }
    var rulePlatformKey by remember { mutableStateOf("ALL") }
    var ruleCategoryId by remember { mutableStateOf<Long?>(null) }
    var ruleRecommendedNote by remember { mutableStateOf("") }
    var ruleSheetError by remember { mutableStateOf<String?>(null) }

    var showPrefSheet by remember { mutableStateOf(false) }
    var editingPref by remember { mutableStateOf<CategoryAccountPreference?>(null) }
    var prefDirection by remember { mutableStateOf("EXPENSE") }
    var prefCategoryId by remember { mutableStateOf<Long?>(null) }
    var prefAccountId by remember { mutableStateOf("") }
    var prefSheetError by remember { mutableStateOf<String?>(null) }

    var pendingClearMode by remember { mutableStateOf<ClearMemoryMode?>(null) }

    var ruleSearch by rememberSaveable { mutableStateOf("") }
    var ruleSearchExpanded by remember { mutableStateOf(false) }
    var prefSearch by rememberSaveable { mutableStateOf("") }
    var prefSearchExpanded by remember { mutableStateOf(false) }

    val selectableExpenseCategories = remember(state.categories) {
        filterSelectableCategories(state.categories, "EXPENSE")
    }
    val selectableIncomeCategories = remember(state.categories) {
        filterSelectableCategories(state.categories, "INCOME")
    }
    val categoriesById = remember(state.categories) {
        state.categories.associateBy { it.id }
    }
    val accountsById = remember(state.accounts) {
        state.accounts.associateBy { it.id }
    }

    fun selectableCategoriesFor(direction: String): List<dev.count.ledger.data.Category> =
        if (direction == "INCOME") selectableIncomeCategories else selectableExpenseCategories

    fun openNewRuleSheet() {
        editingRule = null
        ruleDirection = "EXPENSE"
        ruleMatchType = ClassificationRule.MATCH_CONTAINS
        rulePattern = ""
        rulePlatformKey = "ALL"
        ruleCategoryId = null
        ruleRecommendedNote = ""
        ruleSheetError = null
        showRuleSheet = true
    }

    fun openEditRuleSheet(rule: ClassificationRule) {
        editingRule = rule
        ruleDirection = rule.direction
        ruleMatchType = rule.matchType
        rulePattern = rule.matchPattern
        rulePlatformKey = rule.sourcePlatform ?: "ALL"
        ruleCategoryId = rule.categoryId
        ruleRecommendedNote = rule.recommendedNote.orEmpty()
        ruleSheetError = null
        showRuleSheet = true
    }

    val deleteRuleWithUndo: (ClassificationRule) -> Unit = { rule ->
        model.deleteClassificationRule(rule.id) {
            onShowUndo("已删除记忆规则「${rule.matchPattern}」") {
                model.restoreClassificationRule(rule)
            }
        }
    }

    val deletePrefWithUndo: (CategoryAccountPreference) -> Unit = { pref ->
        val catName = formatCategoryDisplay(
            categories = selectableCategoriesFor(categoriesById[pref.categoryId]?.direction ?: "EXPENSE"),
            selectedId = pref.categoryId,
            uncategorizedLabel = "该分类",
            allCategories = state.categories,
        )
        model.deleteCategoryAccountPreference(pref.categoryId) {
            onShowUndo("已删除常用账户记忆「$catName」") {
                model.restoreCategoryAccountPreference(pref)
            }
        }
    }

    fun openNewPrefSheet() {
        editingPref = null
        prefDirection = "EXPENSE"
        prefCategoryId = null
        prefAccountId = state.accounts.firstOrNull { !it.archived && it.nature == "ASSET" }?.id?.toString().orEmpty()
        prefSheetError = null
        showPrefSheet = true
    }

    fun openEditPrefSheet(pref: CategoryAccountPreference) {
        val catDirection = categoriesById[pref.categoryId]?.direction ?: "EXPENSE"
        editingPref = pref
        prefDirection = catDirection
        prefCategoryId = pref.categoryId
        prefAccountId = pref.accountId.toString()
        prefSheetError = null
        showPrefSheet = true
    }

    SecondaryPage(
        title = "分类与账户记忆",
        onBack = onBack,
        actions = {
            CountGlassIconButton(
                onClick = {
                    if (pagerNav.selectedPage == 0) openNewRuleSheet() else openNewPrefSheet()
                },
                enabled = !busy,
                modifier = Modifier.testTag("新增记忆规则"),
            ) {
                Icon(MiuixIcons.Symbol.Add.toImageVector(), contentDescription = "新增规则", modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize))
            }
            CountGlassMenu(
                enabled = !busy,
                entry = DropdownEntry(
                    items = listOf(
                        DropdownItem(
                            text = "清空自动学习规则（保留手动规则）",
                            onClick = { pendingClearMode = ClearMemoryMode.AUTO_ONLY },
                        ),
                        DropdownItem(
                            text = "清空全部规则",
                            onClick = { pendingClearMode = ClearMemoryMode.ALL },
                        ),
                    ),
                ),
            ) {
                Icon(MiuixIcons.Symbol.More.toImageVector(), contentDescription = "记忆规则操作", modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize))
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = CountUiDefaults.PagePadding,
                    end = CountUiDefaults.PagePadding,
                    top = countTopPadding() + CountUiDefaults.SectionSpacing,
                ),
            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing),
        ) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "启用分类与账户记忆",
                    summary = "记住常用分类和账户。关闭后停止学习和预填，保留已有规则",
                    modifier = Modifier.testTag("分类与账户记忆开关状态"),
                    enabled = !busy,
                    onClick = { model.setAutomationMemoryEnabled(!state.automationMemoryEnabled) },
                    endActions = {
                        Switch(
                            checked = state.automationMemoryEnabled,
                            enabled = !busy,
                            onCheckedChange = { model.setAutomationMemoryEnabled(it) },
                            modifier = Modifier
                                .testTag("开关-分类与账户记忆")
                                .semantics {
                                    contentDescription = "启用分类与账户记忆"
                                    stateDescription = if (state.automationMemoryEnabled) "已开启" else "已关闭"
                                },
                        )
                    },
                )
                AnimatedVisibility(visible = state.automationMemoryEnabled) {
                    Column {
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                        BasicComponent(
                            insideMargin = CountUiDefaults.RowPadding,
                            title = "智能分类匹配",
                            summary = "没有个人规则匹配时，根据商户和商品关键词推荐分类",
                            modifier = Modifier.testTag("内置关键词兜底开关状态"),
                            enabled = !busy,
                            onClick = { model.setBuiltinCategoryLexiconEnabled(!state.builtinCategoryLexiconEnabled) },
                            endActions = {
                                Switch(
                                    checked = state.builtinCategoryLexiconEnabled,
                                    enabled = !busy,
                                    onCheckedChange = { model.setBuiltinCategoryLexiconEnabled(it) },
                                    modifier = Modifier
                                        .testTag("开关-内置关键词兜底")
                                        .semantics {
                                            contentDescription = "智能分类匹配"
                                            stateDescription = if (state.builtinCategoryLexiconEnabled) "已开启" else "已关闭"
                                        },
                                )
                            },
                        )
                    }
                }
            }

            GlassTabRow(
                tabs = listOf("商户与关键词", "小类常用账户"),
                selectedIndex = pagerNav.selectedPage,
                onSelect = pagerNav::animateToPage,
                backdrop = null,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("记忆规则分页栏"),
            )

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .weight(1f)
                    .testTag("记忆规则分页")
                    .pagerGestureOverride(pagerState, fling),
                userScrollEnabled = false,
                pageNestedScrollConnection = PagerGestureNestedScrollConnection,
                flingBehavior = fling,
                verticalAlignment = Alignment.Top,
            ) { page ->
                if (page == 0) {
                    val query = ruleSearch.trim()
                    val filteredRules = remember(rules, query, state.categories, selectableExpenseCategories, selectableIncomeCategories) {
                        if (query.isEmpty()) {
                            rules
                        } else {
                            rules.filter { rule ->
                                val selectable = selectableCategoriesFor(rule.direction)
                                val categoryName = formatCategoryDisplay(selectable, rule.categoryId, "", state.categories)
                                val platformLabel = rule.sourcePlatform?.let { AutomationPlatform.fromId(it)?.shortName } ?: "全部平台"
                                val dirLabel = if (rule.direction == "INCOME") "收入" else "支出"
                                rule.matchPattern.contains(query, ignoreCase = true) ||
                                    categoryName.contains(query, ignoreCase = true) ||
                                    rule.recommendedNote.orEmpty().contains(query, ignoreCase = true) ||
                                    platformLabel.contains(query, ignoreCase = true) ||
                                    dirLabel.contains(query, ignoreCase = true)
                            }
                        }
                    }
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
                    ) {
                        CountSearchBar(
                            query = ruleSearch,
                            onQueryChange = { next ->
                                ruleSearch = next
                                if (next.isNotEmpty() && !ruleSearchExpanded) ruleSearchExpanded = true
                            },
                            expanded = ruleSearchExpanded,
                            onExpandedChange = { ruleSearchExpanded = it },
                            inputModifier = Modifier.testTag("商户记忆规则搜索"),
                            label = "搜索商户、关键词、分类或备注",
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .scrollEndHaptic()
                                .overScrollVertical()
                                .testTag("商户记忆规则列表"),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp + countBottomPadding()),
                            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
                        ) {
                            if (filteredRules.isEmpty()) {
                                item(key = "empty-rules") {
                                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                                        BasicComponent(
                                            insideMargin = CountUiDefaults.RowPadding,
                                            title = if (query.isEmpty()) "暂无商户或关键词规则" else "未找到匹配的记忆规则",
                                            summary = if (query.isEmpty()) {
                                                "确认入账后自动学习，也可点右上角「＋」添加规则。"
                                            } else {
                                                "可更换关键词或清空搜索条件查看全部规则。"
                                            },
                                        )
                                    }
                                }
                            } else {
                                item(key = "rules-card") {
                                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                                        filteredRules.forEachIndexed { index, rule ->
                                            if (index > 0) {
                                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                            }
                                            val selectable = selectableCategoriesFor(rule.direction)
                                            val category = categoriesById[rule.categoryId]
                                            val categoryLabel = formatCategoryDisplay(
                                                categories = selectable,
                                                selectedId = rule.categoryId,
                                                uncategorizedLabel = "分类不存在",
                                                allCategories = state.categories,
                                            )
                                            val dirLabel = if (rule.direction == "INCOME") "收入" else "支出"
                                            val matchLabel = if (rule.matchType == ClassificationRule.MATCH_EXACT) "精确商户" else "关键词"
                                            val platformLabel = rule.sourcePlatform?.let {
                                                AutomationPlatform.fromId(it)?.shortName ?: it
                                            } ?: "全部平台"
                                            val originLabel = if (rule.origin == ClassificationRule.ORIGIN_MANUAL) "手动" else "自动学习"
                                            val summaryText = listOfNotNull(
                                                "$dirLabel · $matchLabel · $platformLabel",
                                                "分类：$categoryLabel",
                                                rule.recommendedNote?.takeIf { it.isNotBlank() }?.let { "备注：$it" },
                                                originLabel,
                                            ).joinToString(" · ")
                                            BasicComponent(
                                                insideMargin = CountUiDefaults.RowPadding,
                                                title = rule.matchPattern,
                                                summary = summaryText,
                                                startAction = { BadgeTile(category?.iconKey) },
                                                endActions = {
                                                    CountGlassIconButton(
                                                        onClick = { deleteRuleWithUndo(rule) },
                                                        enabled = !busy,
                                                        size = 36.dp,
                                                        modifier = Modifier.testTag("删除分类规则-${rule.id}"),
                                                    ) {
                                                        Icon(
                                                            MiuixIcons.Symbol.Close1.toImageVector(),
                                                            contentDescription = "删除规则",
                                                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                    }
                                                },
                                                onClick = { openEditRuleSheet(rule) },
                                                modifier = Modifier.testTag("分类记忆规则-${rule.id}"),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val query = prefSearch.trim()
                    val filteredPrefs = remember(prefs, query, state.categories, state.accounts, selectableExpenseCategories, selectableIncomeCategories) {
                        if (query.isEmpty()) {
                            prefs
                        } else {
                            prefs.filter { pref ->
                                val cat = categoriesById[pref.categoryId]
                                val dir = cat?.direction ?: "EXPENSE"
                                val catName = formatCategoryDisplay(selectableCategoriesFor(dir), pref.categoryId, "分类不存在", state.categories)
                                val accountName = accountsById[pref.accountId]?.name ?: "账户不存在"
                                val dirLabel = if (dir == "INCOME") "收入" else "支出"
                                catName.contains(query, ignoreCase = true) ||
                                    accountName.contains(query, ignoreCase = true) ||
                                    dirLabel.contains(query, ignoreCase = true)
                            }
                        }
                    }
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
                    ) {
                        CountSearchBar(
                            query = prefSearch,
                            onQueryChange = { next ->
                                prefSearch = next
                                if (next.isNotEmpty() && !prefSearchExpanded) prefSearchExpanded = true
                            },
                            expanded = prefSearchExpanded,
                            onExpandedChange = { prefSearchExpanded = it },
                            inputModifier = Modifier.testTag("常用账户记忆搜索"),
                            label = "搜索分类或账户名称",
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .scrollEndHaptic()
                                .overScrollVertical()
                                .testTag("常用账户记忆列表"),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp + countBottomPadding()),
                            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
                        ) {
                            if (filteredPrefs.isEmpty()) {
                                item(key = "empty-prefs") {
                                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                                        BasicComponent(
                                            insideMargin = CountUiDefaults.RowPadding,
                                            title = if (query.isEmpty()) "暂无常用账户记忆" else "未找到匹配的常用账户",
                                            summary = if (query.isEmpty()) {
                                                "每次记账或确认自动草稿后，会记录该分类常用的资产账户；也可点击右上角「+」手动指定。"
                                            } else {
                                                "可更换关键词或清空搜索条件查看全部记录。"
                                            },
                                        )
                                    }
                                }
                            } else {
                                item(key = "prefs-card") {
                                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                                        filteredPrefs.forEachIndexed { index, pref ->
                                            if (index > 0) {
                                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                                            }
                                            val category = categoriesById[pref.categoryId]
                                            val dir = category?.direction ?: "EXPENSE"
                                            val categoryLabel = if (category == null) {
                                                "分类不存在"
                                            } else {
                                                formatCategoryDisplay(
                                                    categories = selectableCategoriesFor(dir),
                                                    selectedId = pref.categoryId,
                                                    uncategorizedLabel = "分类不存在",
                                                    allCategories = state.categories,
                                                )
                                            }
                                            val account = accountsById[pref.accountId]
                                            val accountLabel = when {
                                                account == null -> "账户不存在"
                                                account.archived || account.nature != "ASSET" -> "${account.name}（已停用）"
                                                else -> account.name
                                            }
                                            val dirLabel = if (dir == "INCOME") "收入" else "支出"
                                            val originLabel = if (pref.origin == ClassificationRule.ORIGIN_MANUAL) "手动" else "自动学习"
                                            BasicComponent(
                                                insideMargin = CountUiDefaults.RowPadding,
                                                title = categoryLabel,
                                                summary = "$dirLabel · 常用账户：$accountLabel · $originLabel",
                                                startAction = { BadgeTile(category?.iconKey) },
                                                endActions = {
                                                    CountGlassIconButton(
                                                        onClick = { deletePrefWithUndo(pref) },
                                                        enabled = !busy,
                                                        size = 36.dp,
                                                        modifier = Modifier.testTag("删除常用账户-${pref.categoryId}"),
                                                    ) {
                                                        Icon(
                                                            MiuixIcons.Symbol.Close1.toImageVector(),
                                                            contentDescription = "删除常用账户",
                                                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                            modifier = Modifier.size(18.dp),
                                                        )
                                                    }
                                                },
                                                onClick = { openEditPrefSheet(pref) },
                                                modifier = Modifier.testTag("常用账户记忆-${pref.categoryId}"),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    CountGlassBottomSheet(
        show = showRuleSheet,
        title = if (editingRule == null) "新增商户/关键词规则" else "编辑商户/关键词规则",
        onDismissRequest = { showRuleSheet = false },
    ) {
        val selectableCategories = selectableCategoriesFor(ruleDirection)
        val platformChoices = remember {
            listOf("ALL" to "全部平台") + AutomationPlatform.entries.map { it.id to it.shortName }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = CountUiDefaults.CardInset, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
        ) {
            ChoiceField(
                label = "收支方向",
                value = ruleDirection,
                choices = listOf("EXPENSE" to "支出", "INCOME" to "收入"),
            ) { nextDir ->
                if (nextDir != ruleDirection) {
                    ruleDirection = nextDir
                    if (selectableCategoriesFor(nextDir).none { it.id == ruleCategoryId }) {
                        ruleCategoryId = null
                    }
                }
                ruleSheetError = null
            }
            ChoiceField(
                label = "匹配方式",
                value = ruleMatchType,
                choices = listOf(
                    ClassificationRule.MATCH_CONTAINS to "包含关键词",
                    ClassificationRule.MATCH_EXACT to "精确商户",
                ),
            ) { nextMatch ->
                ruleMatchType = nextMatch
                ruleSheetError = null
            }
            FormText(
                value = rulePattern,
                change = { rulePattern = it; ruleSheetError = null },
                label = if (ruleMatchType == ClassificationRule.MATCH_EXACT) "商户名称" else "关键词",
                keyboard = KeyboardType.Text,
            )
            ChoiceField(
                label = "适用平台",
                value = rulePlatformKey,
                choices = platformChoices,
            ) { nextPlatform ->
                rulePlatformKey = nextPlatform
                ruleSheetError = null
            }
            CategoryPickerField(
                label = "目标分类",
                selectedId = ruleCategoryId,
                categories = selectableCategories,
                allCategories = state.categories,
                allowUncategorized = false,
            ) { chosenId ->
                ruleCategoryId = chosenId
                ruleSheetError = null
            }
            FormText(
                value = ruleRecommendedNote,
                change = { ruleRecommendedNote = it },
                label = "推荐备注（可选）",
                keyboard = KeyboardType.Text,
            )
            ruleSheetError?.let { err ->
                Text(err, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
            }
            Button(
                colors = ButtonDefaults.buttonColorsPrimary(),
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("保存分类规则"),
                onClick = {
                    val cleanPattern = rulePattern.trim()
                    val selectedCategory = ruleCategoryId
                    when {
                        cleanPattern.isEmpty() -> ruleSheetError = "请输入商户名称或关键词"
                        selectedCategory == null -> ruleSheetError = "请选择目标分类"
                        else -> {
                            ruleSheetError = null
                            model.saveManualClassificationRule(
                                editingId = editingRule?.id,
                                direction = ruleDirection,
                                sourcePlatform = rulePlatformKey.takeIf { it != "ALL" },
                                matchType = ruleMatchType,
                                matchPattern = cleanPattern,
                                categoryId = selectedCategory,
                                recommendedNote = ruleRecommendedNote.trim().ifEmpty { null },
                                onError = { ruleSheetError = it },
                                done = {
                                    showRuleSheet = false
                                    onShowMessage("已保存记忆规则")
                                },
                            )
                        }
                    }
                },
            ) {
                Text("保存")
            }
            editingRule?.let { currentRule ->
                TextButton(
                    text = "删除规则",
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().testTag("弹窗内删除分类规则"),
                    onClick = {
                        showRuleSheet = false
                        deleteRuleWithUndo(currentRule)
                    },
                )
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    CountGlassBottomSheet(
        show = showPrefSheet,
        title = if (editingPref == null) "新增常用账户记忆" else "编辑常用账户记忆",
        onDismissRequest = { showPrefSheet = false },
    ) {
        val selectableCategories = selectableCategoriesFor(prefDirection)
        val currentPrefId = prefAccountId.toLongOrNull()
        val accountChoices = state.accounts
            .filter { (!it.archived && it.nature == "ASSET") || it.id == currentPrefId }
            .map { account ->
                val label = if (account.archived || account.nature != "ASSET") "${account.name}（已停用）" else account.name
                account.id.toString() to label
            }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = CountUiDefaults.CardInset, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
        ) {
            if (editingPref == null) {
                ChoiceField(
                    label = "收支方向",
                    value = prefDirection,
                    choices = listOf("EXPENSE" to "支出", "INCOME" to "收入"),
                ) { nextDir ->
                    if (nextDir != prefDirection) {
                        prefDirection = nextDir
                        if (selectableCategoriesFor(nextDir).none { it.id == prefCategoryId }) {
                            prefCategoryId = null
                        }
                    }
                    prefSheetError = null
                }
                CategoryPickerField(
                    label = "目标分类",
                    selectedId = prefCategoryId,
                    categories = selectableCategories,
                    allCategories = state.categories,
                    allowUncategorized = false,
                ) { chosenId ->
                    prefCategoryId = chosenId
                    prefSheetError = null
                }
            } else {
                val categoryDisplay = formatCategoryDisplay(
                    categories = selectableCategories,
                    selectedId = prefCategoryId,
                    uncategorizedLabel = "分类不存在",
                    allCategories = state.categories,
                )
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "目标分类",
                        summary = categoryDisplay,
                    )
                }
            }
            ChoiceField(
                label = "常用账户",
                value = prefAccountId,
                choices = accountChoices,
                accountsById = accountsById,
            ) { selectedAccId ->
                prefAccountId = selectedAccId
                prefSheetError = null
            }
            prefSheetError?.let { err ->
                Text(err, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
            }
            Button(
                colors = ButtonDefaults.buttonColorsPrimary(),
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("保存常用账户"),
                onClick = {
                    val chosenCat = prefCategoryId
                    val chosenAcc = prefAccountId.toLongOrNull()
                    when {
                        chosenCat == null -> prefSheetError = "请选择目标分类"
                        chosenAcc == null -> prefSheetError = "请选择常用资产账户"
                        else -> {
                            prefSheetError = null
                            model.saveManualCategoryAccountPreference(
                                categoryId = chosenCat,
                                accountId = chosenAcc,
                                onError = { prefSheetError = it },
                                done = {
                                    showPrefSheet = false
                                    onShowMessage("已保存常用账户记忆")
                                },
                            )
                        }
                    }
                },
            ) {
                Text("保存")
            }
            editingPref?.let { currentPref ->
                TextButton(
                    text = "删除常用账户",
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().testTag("弹窗内删除常用账户"),
                    onClick = {
                        showPrefSheet = false
                        deletePrefWithUndo(currentPref)
                    },
                )
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    pendingClearMode?.let { clearMode ->
        val includeManual = clearMode == ClearMemoryMode.ALL
        CountGlassDialog(
            show = true,
            title = if (includeManual) "清空全部记忆规则" else "清空自动学习规则",
            summary = if (includeManual) {
                "将清除所有手动与自动学习的商户规则及常用账户记忆，不影响已保存的正式账单。"
            } else {
                "将清除自动学习的商户规则与常用账户记忆，手动新增或编辑锁定的规则会保留，不影响已保存的正式账单。"
            },
            onDismissRequest = { pendingClearMode = null },
        ) {
            Row(horizontalArrangement = Arrangement.SpaceBetween) {
                CountDialogButton(
                    text = "取消",
                    onClick = { pendingClearMode = null },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(20.dp))
                CountDialogButton(
                    text = if (includeManual) "清空全部" else "清空自动学习",
                    enabled = !busy,
                    role = GlassDialogButtonRole.Destructive,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        pendingClearMode = null
                        model.clearMemoryRules(includeManual = includeManual) {
                            onShowMessage(if (includeManual) "已清空全部记忆规则" else "已清空自动学习规则")
                        }
                    },
                )
            }
        }
    }
}
