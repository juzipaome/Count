package dev.count.ledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import dev.count.ledger.LedgerApplication
import dev.count.ledger.data.Category
import dev.count.ledger.data.FoundationRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole

@Composable
internal fun CategoryAuditRoute(app: LedgerApplication, repo: FoundationRepository, message: (String) -> Unit,
    edit: (Category?, String) -> Unit, review: (Long) -> Unit) {
    val ledger = remember(repo) { app.currentLedgerInstanceId }
    val scope = rememberCoroutineScope()
    var plan by remember { mutableStateOf<FoundationRepository.MergePlan?>(null) }
    var undo by remember { mutableStateOf<(suspend () -> Unit)?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun perform(work: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                app.writeGate.withWriteAccess {
                    check(app.ai.owns(ledger, repo))
                    work()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message(e.message?.takeIf { it.firstOrNull()?.code in 0x4e00..0x9fff }
                ?: "分类或账单已变化，操作未完成") }
            finally { busy = false }
        }
    }
    Column {
        Box(Modifier.weight(1f)) {
            CategoryAuditPage(repo, edit, review) { source, target ->
                perform { plan = repo.previewMerge(source, target) }
            }
        }
        undo?.let { reverse ->
            TextButton(
                "撤销上次合并",
                { perform { reverse(); undo = null; message("已撤销合并") } },
                Modifier.fillMaxWidth().navigationBarsPadding()
                    .padding(horizontal = CountUiDefaults.PagePadding, vertical = CountUiDefaults.ListSpacing),
                enabled = !busy,
            )
        }
    }
    val p = plan
    CountGlassDialog(show = p != null, title = "确认合并分类", onDismissRequest = { plan = null },
        summary = p?.let { "将「" + it.source.name + "」并入「" + it.target.name + "」并归档原分类。迁移 " +
            it.bills.size + " 笔账单、" + it.rules.size + " 条规则。预算覆盖不变。" +
            (if (it.preference != null) "账户偏好将迁至目标分类。" else "没有需迁移的账户偏好。") +
            (if (it.source.id in it.pinned) "常用分类同步更新。" else "") + "仅在当前页面可撤销最近一次合并。" }) {
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { plan = null }, Modifier.weight(1f))
            CountDialogButton("确认合并", {
                plan = null
                if (p != null) perform { undo = repo.mergeCategories(p); message("已合并分类") }
            }, Modifier.weight(1f), enabled = !busy, role = GlassDialogButtonRole.Primary)
        }
    }
}
