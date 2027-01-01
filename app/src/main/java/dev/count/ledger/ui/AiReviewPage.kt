package dev.count.ledger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.CheckboxLocation
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private data class ReviewRequest(
    val categories: Boolean,
    val notes: Boolean,
    val all: Boolean,
    val recheck: Boolean,
    val count: Int,
    val host: String,
)

// Miuix v0.9.5-rc06 SettingsPage.kt and CheckboxSection.kt (Apache-2.0) show the preference interactions.
@Composable
internal fun AiReviewPage(model: AiReviewModel, onTask: (String) -> Unit = {},
    onBill: (Long) -> Unit = {}, showMessage: (String) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    var categories by rememberSaveable { mutableStateOf(true) }
    var notes by rememberSaveable { mutableStateOf(true) }
    var all by rememberSaveable { mutableStateOf(false) }
    var recheck by rememberSaveable { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(model, state.loading) {
        if (!state.loading && (state.canResume || state.suggestions.isNotEmpty())) {
            val options = model.restoredOptions
            categories = options[0]
            notes = options[1]
            all = options[2]
            recheck = options[3]
        }
    }
    val selection by model.selection.collectAsStateWithLifecycle()
    var request by remember(model) { mutableStateOf<ReviewRequest?>(null) }
    var clearDialog by remember(model) { mutableStateOf(false) }
    var resetCorruptedDialog by remember(model) { mutableStateOf(false) }
    var undoDialog by remember(model) { mutableStateOf(false) }
    var pendingApply by remember(model) { mutableStateOf(emptySet<Long>()) }
    val estimated = if (all) state.total else state.eligible
    var cluesOpen by rememberSaveable { mutableStateOf(false) }
    val canConfigure = model.taskKey == null && !state.needsReview && !state.loading && !state.running && !state.canResume && !state.busy
    val canStart = canConfigure && estimated > 0 && (categories || notes)
    val canApply = !state.needsReview && !state.savePending && !state.loading && !state.running && !state.busy
    val rowPadding = CountUiDefaults.RowPadding
    // Group once on pause or completion instead of regrouping every prior suggestion after each batch.
    val suggestions = if (state.running) emptyList() else state.suggestions
    val rows = remember(suggestions) {
        suggestions.groupBy { it.newCategory to it.newNote }.values.flatMap { group ->
            group.mapIndexed { index, suggestion -> suggestion to if (index == 0) group.size else 0 }
        }
    }
    val selected = remember(suggestions, selection) {
        suggestions.filter { selection[it.id] ?: !it.changesExistingNote() }.mapTo(mutableSetOf()) { it.id }
    }
    val allSelected = suggestions.isNotEmpty() && selected.size == suggestions.size

    LazyColumn(
        modifier = Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = LocalCountOverscroll.current), state = rememberPageListState(), overscrollEffect = null,
        contentPadding = secondaryContentPadding(),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
    ) {
        if (state.shortcuts.isNotEmpty()) {
            item("other-title") { SectionTitle("其他整理任务") }
            items(state.shortcuts, key = { "resume-" + it.key }) { shortcut ->
                Card {
                    top.yukonga.miuix.kmp.preference.ArrowPreference(title = shortcut.title,
                        summary = shortcut.summary, insideMargin = rowPadding, enabled = !state.running && !state.busy,
                        onClick = { onTask(shortcut.key) })
                }
            }
        }
        state.scopeTitle?.let { title -> item("scope-title") { SectionTitle(title) } }
        if (state.clues.isNotEmpty()) {
            item("clues") {
                Card {
                    BasicComponent(title = "本机核对线索 · ${state.clues.size} 笔",
                        summary = if (cluesOpen) "收起线索" else "展开逐笔查看，不自动合并或更改资金关联",
                        insideMargin = rowPadding, onClick = { cluesOpen = !cluesOpen })
                }
            }
            if (cluesOpen) items(state.clues, key = { "clue-" + it.id }) { clue ->
                Card { BasicComponent(title = clue.title, summary = clue.reason, insideMargin = rowPadding,
                    enabled = !state.running && !state.busy, onClick = { onBill(clue.id) }) }
            }
        }
        item("scope") {
            Card {
                GlassDropdownPreference(
                    title = "检查范围",
                    summary = if (state.loading) "正在统计账单" else "当前范围 ${state.total} 笔 · 预计最多 $estimated 笔",
                    items = listOf("仅异常", "全量"),
                    selectedIndex = if (all) 1 else 0,
                    onSelectedIndexChange = { all = it == 1 },
                    enabled = canConfigure,
                    insideMargin = rowPadding,
                    backdrop = LocalCountBackdrop.current,
                )
                if (!all) {
                    Text(
                        text = "检查缺分类、缺备注、一级大类、其他类和同商户同商品的分类偏差",
                        modifier = Modifier.padding(horizontal = CountUiDefaults.CardInset),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                SwitchPreference(
                    title = "检查分类",
                    checked = categories,
                    onCheckedChange = { categories = it },
                    enabled = canConfigure,
                    insideMargin = rowPadding,
                )
                SwitchPreference(
                    title = "检查备注",
                    checked = notes,
                    onCheckedChange = { notes = it },
                    enabled = canConfigure,
                    insideMargin = rowPadding,
                )
                SwitchPreference(
                    title = "复查已检查账单",
                    checked = recheck,
                    onCheckedChange = { recheck = it },
                    enabled = canConfigure,
                    insideMargin = rowPadding,
                )
            }
        }
        item("run") {
            Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                val target = state.target
                if (target > 0) {
                    // The indicator can still read progress during removal after cancellation.
                    val fraction = (state.processed.toFloat() / target).coerceIn(0f, 1f)
                    Card(insideMargin = CountUiDefaults.CardPadding) {
                        Text(
                            text = "已检查 ${state.processed} / ${state.target} 笔",
                            modifier = Modifier.padding(bottom = CountUiDefaults.ListSpacing),
                            style = MiuixTheme.textStyles.body2,
                        )
                        LinearProgressIndicator(progress = { fraction })
                    }
                }
                if (state.skipped > 0) Text("已排除 ${state.skipped} 笔已变更、删除或不再符合原范围的账单")
                state.error?.let {
                    Text(
                        text = it,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = CountUiDefaults.CardInset),
                    )
                }
                when {
                    state.loadFailed -> TextButton(
                        text = "重置损坏的本机整理进度",
                        onClick = { resetCorruptedDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !state.busy && !state.loading,
                    )
                    state.needsReview -> TextButton("核对后清除进度", { clearDialog = true },
                        Modifier.fillMaxWidth(), enabled = !state.busy)
                    state.running -> TextButton("暂停", model::pause, Modifier.fillMaxWidth())
                    state.savePending -> {
                        TextButton("重试本机保存", model::resume, Modifier.fillMaxWidth(), enabled = !state.busy)
                        TextButton("放弃本次整理", { clearDialog = true }, Modifier.fillMaxWidth(), enabled = !state.busy)
                    }
                    state.canResume -> {
                        Text("仅继续上次确认的剩余账单 · " + model.host)
                        TextButton("继续检查", model::resume, Modifier.fillMaxWidth(), enabled = !state.busy)
                        TextButton("取消任务并清除建议", model::cancelReview, Modifier.fillMaxWidth(), enabled = !state.busy)
                    }
                    model.taskKey != null -> Text(if (state.suggestions.isEmpty()) "本次没有剩余账单" else "已完成检查，请核对建议")
                    else -> TextButton(
                        text = "开始检查",
                        enabled = canStart,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = {
                            val host = model.host
                            if (host.isBlank()) {
                                showMessage("请先在 AI 设置中启用模型服务")
                            } else {
                                request = ReviewRequest(categories, notes, all, recheck, estimated, host)
                            }
                        },
                    )
                }
            }
        }
        if (suggestions.isNotEmpty() || state.canUndo) {
            item("actions") {
                Column {
                    SectionTitle("修改建议")
                    Card {
                        if (suggestions.isNotEmpty()) {
                            CheckboxPreference(
                                title = "全选",
                                summary = "已选 ${selected.size} / ${suggestions.size} 笔",
                                checked = allSelected,
                                enabled = canApply,
                                insideMargin = rowPadding,
                                checkboxLocation = CheckboxLocation.End,
                                onCheckedChange = { checked -> model.setAllSelection(suggestions.map { it.id }, checked) },
                            )
                            BasicComponent(
                                title = "应用所选建议",
                                enabled = canApply && selected.isNotEmpty(),
                                insideMargin = rowPadding,
                                onClick = { pendingApply = selected },
                            )
                        }
                        if (state.canUndo) {
                            BasicComponent(
                                title = "撤销上次应用",
                                enabled = canApply,
                                insideMargin = rowPadding,
                                onClick = { undoDialog = true },
                            )
                        }
                    }
                }
            }
        } else if (state.target > 0 && state.processed >= state.target) {
            item("empty") {
                Card {
                    BasicComponent(title = "没有待应用的建议", insideMargin = rowPadding)
                }
            }
        }
        items(rows, key = { it.first.id }) { (suggestion, groupSize) ->
            Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing)) {
                if (groupSize > 1) SectionTitle("相同建议 · $groupSize 笔")
                Card {
                    CheckboxPreference(
                        title = suggestion.title,
                        summary = suggestion.describeChanges(),
                        checked = suggestion.id in selected,
                        enabled = canApply,
                        insideMargin = rowPadding,
                        checkboxLocation = CheckboxLocation.End,
                        onCheckedChange = { checked -> model.setSelection(suggestion.id, checked) },
                    )
                }
            }
        }
    }

    CountGlassDialog(show = clearDialog, title = "清除本次整理进度？",
        summary = "将清除剩余任务、未应用建议和中断记录。已保存的账单不会改变。",
        onDismissRequest = { clearDialog = false }) {
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { clearDialog = false }, Modifier.weight(1f))
            CountDialogButton("确认清除", { clearDialog = false; model.cancelReview() }, Modifier.weight(1f), enabled = !state.busy)
        }
    }
    CountGlassDialog(show = resetCorruptedDialog, title = "重置本机整理进度？",
        summary = "将清除本机无法解密或已损坏的历史整理缓存（不会修改任何账单），重置后可重新开始检查。",
        onDismissRequest = { resetCorruptedDialog = false }) {
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { resetCorruptedDialog = false }, Modifier.weight(1f))
            CountDialogButton(
                text = "确认重置",
                onClick = { resetCorruptedDialog = false; model.resetCorruptedProgress() },
                modifier = Modifier.weight(1f),
                enabled = !state.busy,
                role = GlassDialogButtonRole.Destructive,
            )
        }
    }
    CountGlassDialog(show = undoDialog, title = "撤销上次应用", summary = "恢复上次修改前的分类和备注。若账单已变更，整批取消撤销。",
        onDismissRequest = { undoDialog = false }) {
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { undoDialog = false }, Modifier.weight(1f))
            CountDialogButton("确认撤销", { undoDialog = false; model.undo() }, Modifier.weight(1f), enabled = canApply)
        }
    }
    val review = request
    CountGlassDialog(
        show = review != null,
        title = "确认发送账单信息",
        summary = review?.let {
            val batchLimit = minOf(it.count.toLong(), (it.count.toLong() + 9) / 10 + 1)
            val scope = if (it.all) "全量" else "仅异常"
            val replace = if (suggestions.isEmpty()) "" else "开始后将替换 ${suggestions.size} 笔未应用建议。"
            replace + "接收方为 ${it.host}。检查范围为$scope，预计最多 ${it.count} 笔，收支分开，每批最多 10 笔，预计不超过 $batchLimit 批。将发送必要的商户、商品、备注和分类信息，服务商可能收费。"
        },
        onDismissRequest = { request = null },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { request = null }, Modifier.weight(1f))
            CountDialogButton(
                text = "确认发送",
                onClick = {
                    val current = request
                    request = null
                    if (current != null && canStart) {
                        val latest = model.state.value
                        val latestCount = if (current.all) latest.total else latest.eligible
                        if (current.host != model.host) {
                            showMessage("模型服务已变更，请重新确认发送")
                        } else if (latestCount > current.count) {
                            showMessage("检查范围内的账单已增加，请重新确认发送")
                        } else {
                            model.start(current.categories, current.notes, current.all, current.recheck)
                        }
                    }
                },
                modifier = Modifier.weight(1f),
                enabled = canStart,
                role = GlassDialogButtonRole.Primary,
            )
        }
    }
    val noteChanges = suggestions.count { it.id in pendingApply && it.changesExistingNote() }
    CountGlassDialog(
        show = pendingApply.isNotEmpty(),
        title = "应用 ${pendingApply.size} 笔建议",
        summary = if (noteChanges > 0) "将更新所选账单的分类或备注，其中 $noteChanges 笔已有备注将被修改。" else "将更新所选账单的分类或备注。",
        onDismissRequest = { pendingApply = emptySet() },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { pendingApply = emptySet() }, Modifier.weight(1f))
            CountDialogButton(
                text = "确认应用",
                onClick = {
                    val ids = pendingApply
                    pendingApply = emptySet()
                    if (canApply && ids.isNotEmpty()) model.apply(ids)
                },
                modifier = Modifier.weight(1f),
                enabled = canApply,
                role = GlassDialogButtonRole.Primary,
            )
        }
    }
}

private fun ReviewSuggestion.changesExistingNote(): Boolean =
    !oldNote.isNullOrBlank() && newNote != null && newNote != oldNote

private fun ReviewSuggestion.describeChanges(): String = buildString {
    append(date)
    newCategory?.let { append("\n分类：${oldCategory ?: "未分类"} → $it") }
    newNote?.let { append("\n备注：${oldNote?.takeUnless(String::isBlank) ?: "无备注"} → $it") }
    if (reason.isNotBlank()) append("\n$reason")
}
