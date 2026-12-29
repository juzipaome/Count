package dev.count.ledger.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.count.ledger.core.AaSplit
import dev.count.ledger.core.Money
import dev.count.ledger.data.ReceiptExpenseOption
import dev.count.ledger.data.ReceiptPart
import dev.count.ledger.data.suggested
import dev.count.ledger.data.suggestEnd
import kotlinx.coroutines.CancellationException
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole

// Build the clipboard text from an allowlist. Receipt progress and private notes stay local.
internal fun shareStatement(rows: List<ReceiptExpenseOption>, temporary: Map<Long, Int>): String {
    require(rows.isNotEmpty()) { "请先选择消费" }
    var total = 0L
    val lines = rows.map { row ->
        val tx = row.transaction
        val people = row.aaParticipants ?: temporary[tx.id] ?: error("请补充平摊人数")
        val share = AaSplit(tx.settlementMinor, people).shareMinor
        total = Money.add(total, share)
        val title = expensePrimaryTitle(tx.merchant, row.categoryName).replace(Regex("[\\p{Cntrl}\\p{Zl}\\p{Zp}]+"), " ")
        "${localTime(tx).toLocalDate()} $title  ${Money.formatDisplay(tx.settlementMinor)} ÷ $people = ${Money.formatDisplay(share)}"
    }
    return lines.joinToString("\n", postfix = "\n合计 ${Money.formatDisplay(total)}")
}

internal fun pendingParts(type: String, rows: List<ReceiptExpenseOption>, temporary: Map<Long, Int>) =
    rows.map { row ->
        val tx = row.transaction
        val people = temporary[tx.id]?.takeIf { it >= 2 && it <= tx.settlementMinor }
        val amount = if (type == "AA_RECEIPT" && row.aaParticipants == null && people != null) {
            val share = AaSplit(tx.settlementMinor, people).shareMinor
            minOf(share, row.aaRemaining?.coerceAtLeast(0) ?: share)
        } else row.suggested(type)
        ReceiptPart(tx.id, amount, tx.version, row.suggestEnd(type, amount))
    }

// GlassBottomSheetDemo.kt (Miuix 0.9.5-rc04), copyright 2026 compose-miuix-ui contributors, Apache-2.0.
// Reuse the receipt picker. Keep the actions outside the scrolling area when the IME opens.
@Composable
internal fun PendingBatchSheet(
    requestedType: String?,
    loadOptions: suspend (String) -> List<ReceiptExpenseOption>,
    onDismiss: () -> Unit,
    onBatch: (String, List<ReceiptPart>) -> Unit,
    busy: Boolean,
    onClose: (String, List<ReceiptExpenseOption>, () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    // Keep the current content during the native sheet dismissal animation.
    var heldType by remember { mutableStateOf<String?>(null) }
    var activeType by rememberSaveable { mutableStateOf<String?>(null) }
    val type = requestedType ?: heldType
    var options by remember(type) { mutableStateOf<List<ReceiptExpenseOption>?>(null) }
    var failure by remember(type) { mutableStateOf<String?>(null) }
    var confirmEnd by rememberSaveable(type) { mutableStateOf(false) }
    var ids by rememberSaveable(type) { mutableStateOf(emptyList<Long>()) }
    var query by rememberSaveable(type) { mutableStateOf("") }
    var preview by rememberSaveable(type) { mutableStateOf(false) }
    val counts = rememberSaveable(type, saver = CountFieldsSaver) { mutableMapOf<Long, TextFieldState>() }
    var feedback by remember(type) { mutableStateOf<String?>(null) }
    LaunchedEffect(requestedType) {
        if (requestedType == null) {
            activeType = null
            return@LaunchedEffect
        }
        heldType = requestedType
        options = null
        failure = null
        if (activeType != requestedType) {
            confirmEnd = false
            ids = emptyList()
            query = ""
            preview = false
            counts.clear()
            feedback = null
            activeType = requestedType
        }
        try {
            options = loadOptions(requestedType)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure = error.message ?: "读取待回款失败"
        }
    }
    val byId = remember(options) { options.orEmpty().associateBy { it.transaction.id } }
    val selected = ids.mapNotNull(byId::get)
    val ready = selected.isNotEmpty() && selected.size == ids.size
    val aa = type == "AA_RECEIPT"
    val temporary = selected.mapNotNull { row ->
        val id = row.transaction.id
        val field = counts.getOrPut(id) { TextFieldState() }
        field.text.toString().toIntOrNull()?.let { id to it }
    }.toMap()
    CountGlassBottomSheet(show = requestedType != null, onDismissRequest = onDismiss,
        onDismissFinished = { if (requestedType == null) heldType = null },
        title = when {
            preview -> "一人份明细"
            aa -> "选择待 AA 消费"
            else -> "选择待报销消费"
        }) {
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            val inset = Modifier.padding(horizontal = CountUiDefaults.CardInset)
            when {
                failure != null -> Text(failure.orEmpty(), modifier = inset, color = MiuixTheme.colorScheme.error)
                options == null -> CircularProgressIndicator(modifier = Modifier.align(androidx.compose.ui.Alignment.CenterHorizontally))
                selected.size != ids.size -> Text("所选消费已变化，请关闭后重新选择", modifier = inset)
                preview -> {
                    val result = remember(selected, temporary) { runCatching { shareStatement(selected, temporary) } }
                    val statement = result.getOrNull()
                    Column(inset.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                        val unknown = selected.filter { it.aaParticipants == null }
                        if (unknown.isNotEmpty()) Text("人数包含自己，仅用于本次算账和回款")
                        unknown.forEach { row ->
                            val tx = row.transaction
                            val field = counts.getValue(tx.id)
                            if (feedback != null) OnTextChanged(field) { feedback = null }
                            FormText(field, "${expensePrimaryTitle(tx.merchant, row.categoryName)} · ${Money.formatDisplay(tx.settlementMinor)} 的人数", KeyboardType.Number)
                        }
                        if (statement != null) Text(statement, style = MiuixTheme.textStyles.main)
                        else Text(if (result.exceptionOrNull() is ArithmeticException) "合计金额超出范围"
                            else result.exceptionOrNull()?.message ?: "请检查人数", color = MiuixTheme.colorScheme.error)
                        feedback?.let { Text(it, color = MiuixTheme.colorScheme.primary) }
                    }
                    Row(inset, horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                        TextButton(text = "返回选择", modifier = Modifier.weight(1f), onClick = {
                            focus.clearFocus()
                            preview = false
                            feedback = null
                        })
                        TextButton(text = "复制明细", modifier = Modifier.weight(1f), enabled = statement != null,
                            colors = ButtonDefaults.textButtonColorsPrimary(), onClick = {
                                feedback = try {
                                    val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
                                    clipboard.setPrimaryClip(ClipData.newPlainText("AA 一人份", statement))
                                    "已复制"
                                } catch (_: Exception) { "复制失败，请重试" }
                            })
                    }
                }
                else -> {
                    Box(Modifier.weight(1f, fill = false)) {
                        LinkedExpensePickerList(options.orEmpty(), type.orEmpty(), null, false, query,
                            onQueryChange = { query = it }, selectedIds = ids.toSet(), onSelect = { id ->
                                if (id != null) ids = if (id in ids) ids - id else ids + id
                            }, listMaxHeight = 360.dp)
                    }
                    if (ready) TextButton(text = "仅结束所选事项", modifier = inset.fillMaxWidth(),
                        enabled = !busy, onClick = { focus.clearFocus(); confirmEnd = true })
                    Row(inset, horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                        if (aa) TextButton(text = "算一人份", modifier = Modifier.weight(1f), enabled = ready,
                            onClick = { focus.clearFocus(); preview = true })
                        else TextButton(text = "取消", modifier = Modifier.weight(1f), onClick = onDismiss)
                        TextButton(text = "登记回款（${ids.size}）", modifier = Modifier.weight(1f), enabled = ready,
                            colors = ButtonDefaults.textButtonColorsPrimary(), onClick = {
                                val kind = requestedType ?: return@TextButton
                                val parts = pendingParts(kind, selected, temporary)
                                onDismiss()
                                onBatch(kind, parts)
                            })
                    }
                }
            }
        }
    }
    if (ready && type != null) {
        val label = if (aa) "AA" else "报销"
        val incomplete = selected.count {
            val remaining = if (aa) it.aaRemaining else it.reimbursementRemaining
            remaining == null || remaining > 0
        }
        val warning = if (incomplete > 0) "其中 $incomplete 笔未收齐或未填预计金额。" else ""
        CountGlassDialog(show = confirmEnd, title = "结束 ${selected.size} 笔 $label？",
            summary = "${warning}本次不新增到账。所有事项结束后，按实际回款计算个人支出。",
            onDismissRequest = { confirmEnd = false }) {
            Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                CountDialogButton(text = "取消", onClick = { confirmEnd = false }, modifier = Modifier.weight(1f))
                CountDialogButton(text = "确认结束", enabled = !busy, role = if (incomplete > 0) GlassDialogButtonRole.Destructive else GlassDialogButtonRole.Primary,
                    modifier = Modifier.weight(1f), onClick = {
                        confirmEnd = false
                        onClose(type, selected, onDismiss)
                    })
            }
        }
    }
}

private val CountFieldsSaver = androidx.compose.runtime.saveable.Saver<MutableMap<Long, TextFieldState>, HashMap<Long, String>>(
    save = { fields -> fields.mapValuesTo(HashMap()) { it.value.text.toString() } },
    restore = { saved -> saved.mapValuesTo(mutableMapOf()) { TextFieldState(it.value) } },
)
