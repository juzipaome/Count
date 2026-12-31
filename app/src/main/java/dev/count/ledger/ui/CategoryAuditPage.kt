package dev.count.ledger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.count.ledger.data.BusinessTransaction
import dev.count.ledger.data.Category
import dev.count.ledger.data.CategoryAuditImpact
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.categoryAudit
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

// Grouped Card, SmallTitle and ArrowPreference follow Miuix v0.9.5-rc06 SettingsPage.kt (Apache-2.0).
@Composable
internal fun CategoryAuditPage(
    repo: FoundationRepository,
    onEdit: (Category?, String) -> Unit,
    onReview: (Long) -> Unit,
    onMerge: (Category, Category) -> Unit,
) {
    var retry by remember(repo) { mutableIntStateOf(0) }
    val report by remember(repo, retry) {
        repo.categoryAudit().map { Result.success(it) }.catch { emit(Result.failure(it)) }
    }.collectAsStateWithLifecycle(initialValue = null)
    val result = report
    val audit = result?.getOrNull()
    val rowPadding = CountUiDefaults.RowPadding

    LazyColumn(
        modifier = Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = LocalCountOverscroll.current), state = rememberPageListState(), overscrollEffect = null,
        contentPadding = secondaryContentPadding(),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
    ) {
        if (audit == null) {
            item("status") {
                Card {
                    if (result == null) {
                        BasicComponent(title = "正在检查分类", insideMargin = rowPadding)
                    } else {
                        ArrowPreference(title = "分类检查失败，点击重试", insideMargin = rowPadding, onClick = { retry++ })
                    }
                }
            }
            return@LazyColumn
        }
        if (audit.overlaps.isEmpty() && audit.broad.isEmpty() && audit.missing.isEmpty()) {
            item("empty") {
                Card { BasicComponent(title = "没有发现需核对的分类", insideMargin = rowPadding) }
            }
        }
        if (audit.overlaps.isNotEmpty()) {
            item("overlap-title") { SectionTitle("重叠分类") }
            items(audit.overlaps, key = { "overlap-${it.source.category.id}-${it.target.category.id}" }) { overlap ->
                val (source, target, sameName, sharedMerchants) = overlap
                Card {
                    BasicComponent(
                        title = "${typeName(source.category.direction)} · ${if (sameName) "名称相同" else "商户有重叠"}",
                        summary = sharedMerchants.firstOrNull()?.let { "${sharedMerchants.size} 个相同商户 · 如 $it" }
                            ?: "两类位于同一分组",
                        insideMargin = rowPadding,
                    )
                    ArrowPreference(source.path, summary = source.summary(), insideMargin = rowPadding, onClick = { onEdit(source.category, source.category.direction) })
                    ArrowPreference(target.path, summary = target.summary(), insideMargin = rowPadding, onClick = { onEdit(target.category, target.category.direction) })
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    ArrowPreference(
                        title = "预览合并至 ${target.path}",
                        summary = if (source.budgets != target.budgets) "两类的预算覆盖不同" else null,
                        insideMargin = rowPadding,
                        onClick = { onMerge(source.category, target.category) },
                    )
                }
            }
        }
        if (audit.broad.isNotEmpty()) {
            item("broad-title") { SectionTitle("可细分的大类与「其他」") }
            items(audit.broad, key = { "broad-${it.category.id}" }) { impact ->
                Card {
                    ArrowPreference(
                        title = "${typeName(impact.category.direction)} · ${impact.path}",
                        summary = impact.summary() + if (impact.segments.isEmpty()) "" else
                            "\n可核对是否需要细分：" + impact.segments.joinToString("、"),
                        insideMargin = rowPadding,
                        onClick = { onEdit(impact.category, impact.category.direction) },
                    )
                    CategoryAuditExamples(impact.bills, onReview)
                }
            }
        }
        if (audit.missing.isNotEmpty()) {
            item("missing-title") { SectionTitle("缺少分类") }
            items(audit.missing, key = { "missing-${it.direction}" }) { missing ->
                Card {
                    BasicComponent(
                        title = "${typeName(missing.direction)} · ${missing.bills.size} 笔未分类",
                        summary = buildList {
                            if (!missing.hasActiveCategory) add("没有启用的${typeName(missing.direction)}分类")
                            if (missing.repeatedMerchants > 0) add("${missing.repeatedMerchants} 个商户多次出现")
                        }.joinToString(" · ").takeIf(String::isNotEmpty),
                        insideMargin = rowPadding,
                    )
                    CategoryAuditExamples(missing.bills, onReview)
                    ArrowPreference(title = "新增分类", insideMargin = rowPadding, onClick = { onEdit(null, missing.direction) })
                }
            }
        }
    }
}

@Composable
private fun CategoryAuditExamples(bills: List<BusinessTransaction>, onReview: (Long) -> Unit) {
    // shortcut: show a few recent examples, add a full filtered list once the review route accepts a scope.
    bills.take(3).forEach { bill ->
        val title = bill.merchant?.trim()?.takeIf(String::isNotEmpty)
            ?: bill.note?.trim()?.takeIf(String::isNotEmpty)
            ?: "${typeName(bill.type)}账单"
        ArrowPreference(
            title = title,
            summary = "核对账单 · ${localTime(bill).toLocalDate()}",
            insideMargin = CountUiDefaults.RowPadding,
            onClick = { onReview(bill.id) },
        )
    }
}

private fun CategoryAuditImpact.summary(): String =
    "直接归类账单 ${bills.size} 笔 · 覆盖预算 ${budgets.size} 项\n分类规则 $rules 条 · 账户或常用偏好 $preferences 项"
