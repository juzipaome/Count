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

data class DebugCaptureRecord(
    val id: Long,
    val timestampMs: Long,
    val rootClassName: String?,
    val lineCount: Int,
    val previewLines: List<String>,
    val outcomeSummary: String,
    val treeStats: String? = null,
    val packageName: String? = null,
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
    fun record(
        rootClassName: String?,
        rawLines: List<String>,
        outcomeSummary: String,
        timestampMs: Long = System.currentTimeMillis(),
        treeStats: String? = null,
        packageName: String? = null,
    ) {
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
        _records.value = (listOf(entry) + _records.value).take(MAX_RECORDS)
    }

    @Synchronized
    fun clear() {
        _records.value = emptyList()
    }

    fun formatForClipboard(includeTextLines: Boolean = true): String {
        val items = _records.value
        if (items.isEmpty()) return "暂无自动记账事件诊断记录"
        val zone = ZoneId.systemDefault()
        return items.joinToString("\n---\n") { item ->
            val time = Instant.ofEpochMilli(item.timestampMs).atZone(zone).toLocalTime().format(formatter)
            val platformPrefix = AutomationPlatform.fromPackage(item.packageName)?.shortName?.let { "[$it] " } ?: ""
            buildString {
                append("[$time] $platformPrefix${item.outcomeSummary}")
                item.packageName?.let { append("\n应用包名: $it") }
                item.rootClassName?.let { append("\n页面类: $it") }
                item.treeStats?.let { append("\n树诊断: $it") }
                append("\n节点行数: ${item.lineCount}")
                if (includeTextLines && item.previewLines.isNotEmpty()) {
                    append("\n脱敏内容:\n")
                    item.previewLines.forEachIndexed { idx, line ->
                        append("  ${idx + 1}. $line\n")
                    }
                }
            }.trimEnd()
        }
    }
}
