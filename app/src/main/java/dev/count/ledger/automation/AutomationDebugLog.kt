package dev.count.ledger.automation

import android.content.Context
import android.content.pm.ApplicationInfo
import dev.count.ledger.BuildConfig
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

// Fixed labels only. These values never become draft notes, evidence or database fields.
enum class HistoryBackfillReason(val label: String) {
    INSUFFICIENT_EVIDENCE("缺少可核实的支付信息"),
    MINUTE_ONLY("支付时间仅精确到分钟"),
    ORDER_TIME("仅有下单或创建时间"),
    NO_ELIGIBLE_RESULT("未找到符合条件的支付记录"),
    MULTIPLE_RESULTS("时间窗口内有多笔记录，无法唯一确认"),
    CHANNEL_UNVERIFIED("无法确认支付渠道一致"),
    MERCHANT_DIFFERENT("商户名称不一致"),
    IDENTITY_UNCERTAIN("交易身份存在冲突或无法唯一确认"),
    DIFFERENT_SECOND("缺少商户且未精确到同一秒"),
    EDITED("关键字段已手动修改"),
    ORIGINAL_PRICE("检测到优惠前原价，需人工核对"),
    OUTSIDE_WINDOW("超出自动回填时间范围"),
    ;

    val summary: String get() = "美团历史账单未合并：$label"

    fun summaryFor(platform: AutomationPlatform?): String =
        if (platform == null || platform == AutomationPlatform.MEITUAN) summary
        else "${platform.shortName}历史账单未合并：$label"
}

data class DebugCaptureRecord(
    val id: Long,
    val timestampMs: Long,
    val rootClassName: String?,
    val lineCount: Int,
    val previewLines: List<String>,
    val outcomeSummary: String,
    val treeStats: String? = null,
    val packageName: String? = null,
    val backfillReason: HistoryBackfillReason? = null,
)

object AutomationDebugLog {
    private const val MAX_RECORDS = 15
    private const val MAX_LINES_PER_RECORD = 60
    private val seq = AtomicLong(0L)
    private val _records = MutableStateFlow<List<DebugCaptureRecord>>(emptyList())
    val records = _records.asStateFlow()
    private val _captureOptIn = MutableStateFlow(false)
    val captureOptIn = _captureOptIn.asStateFlow()
    private val formatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val classNamePattern = Regex("""[A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z_$][A-Za-z0-9_$]*)*""")

    fun isDebuggableBuild(context: Context): Boolean =
        BuildConfig.DEBUG || (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun isCaptureActive(context: Context): Boolean =
        isDebuggableBuild(context) || _captureOptIn.value

    @Synchronized
    fun setCaptureEnabled(enabled: Boolean) {
        _captureOptIn.value = enabled
        if (!enabled) {
            _records.value = emptyList()
        }
    }

    @Synchronized
    internal fun serviceEvent(context: Context, event: String) {
        if (isCaptureActive(context)) {
            record(null, emptyList(), "无障碍服务$event")
        }
    }

    @Synchronized
    internal fun recordBackfill(reason: HistoryBackfillReason, platform: AutomationPlatform? = null) {
        if (!BuildConfig.DEBUG && !_captureOptIn.value) return
        // Do not retain even the original capture timestamp or snapshot for this event.
        appendRecord(DebugCaptureRecord(
            id = seq.incrementAndGet(),
            timestampMs = 0L,
            rootClassName = null,
            lineCount = 0,
            previewLines = emptyList(),
            outcomeSummary = reason.summaryFor(platform),
            packageName = platform?.primaryPackage,
            backfillReason = reason,
        ))
    }

    @Synchronized
    fun record(
        rootClassName: String?,
        rawLines: List<String>,
        outcomeSummary: String,
        timestampMs: Long = System.currentTimeMillis(),
        treeStats: String? = null,
        packageName: String? = null,
    ) {
        // The opt-in may have been revoked while ingestion was in flight.
        if (!BuildConfig.DEBUG && !_captureOptIn.value) return
        val maskedLines = rawLines
            .asSequence()
            .map(WeChatPaymentParser::normalizeLine)
            .filter(String::isNotEmpty)
            .take(MAX_LINES_PER_RECORD)
            .toList()
        val entry = DebugCaptureRecord(
            id = seq.incrementAndGet(),
            timestampMs = timestampMs,
            rootClassName = rootClassName?.trim()?.ifEmpty { null },
            lineCount = rawLines.size,
            previewLines = maskedLines,
            outcomeSummary = outcomeSummary,
            treeStats = treeStats?.trim()?.ifEmpty { null },
            packageName = packageName?.trim()?.ifEmpty { null },
        )
        appendRecord(entry)
    }

    private fun appendRecord(entry: DebugCaptureRecord) {
        _records.value = (listOf(entry) + _records.value).take(MAX_RECORDS)
    }

    @Synchronized
    fun clear() {
        _records.value = emptyList()
    }

    // Neither outcomeSummary nor exception/tree strings are safe by default.
    private fun structureOnly(item: DebugCaptureRecord): String = buildString {
        append(when {
            item.outcomeSummary.startsWith("已生成草稿") -> "已生成草稿"
            item.outcomeSummary.startsWith("已去重合并") -> "已去重合并"
            item.outcomeSummary.startsWith("已跳过") -> "已跳过"
            item.outcomeSummary.startsWith("已忽略") -> "已忽略"
            item.outcomeSummary.startsWith("未采集") -> "未采集"
            item.outcomeSummary.startsWith("处理异常") -> "处理异常"
            else -> "识别事件"
        })
        item.packageName?.takeIf { AutomationPlatform.fromPackage(it) != null }?.let { append("\n应用包名: $it") }
        item.rootClassName?.takeIf { it.length <= 256 && classNamePattern.matches(it) }
            ?.let { append("\n页面类: $it") }
        append("\n节点行数: ${item.lineCount}")
    }

    fun formatForClipboard(includeTextLines: Boolean = true): String {
        val items = _records.value
        if (items.isEmpty()) return "暂无自动记账事件诊断记录"
        val zone = ZoneId.systemDefault()
        return items.joinToString("\n---\n") { item ->
            item.backfillReason?.let { reason ->
                val p = AutomationPlatform.fromPackage(item.packageName)
                return@joinToString reason.summaryFor(p)
            }
            if (!includeTextLines) return@joinToString structureOnly(item)
            val time = Instant.ofEpochMilli(item.timestampMs).atZone(zone).toLocalTime().format(formatter)
            val platformPrefix = AutomationPlatform.fromPackage(item.packageName)?.shortName?.let { "[$it] " } ?: ""
            buildString {
                append("[$time] $platformPrefix${item.outcomeSummary}")
                item.packageName?.let { append("\n应用包名: $it") }
                item.rootClassName?.let { append("\n页面类: $it") }
                item.treeStats?.let { append("\n树诊断: $it") }
                append("\n节点行数: ${item.lineCount}")
                if (item.previewLines.isNotEmpty()) {
                    append("\n脱敏内容:\n")
                    item.previewLines.forEachIndexed { idx, line ->
                        append("  ${idx + 1}. $line\n")
                    }
                }
            }.trimEnd()
        }
    }
}
