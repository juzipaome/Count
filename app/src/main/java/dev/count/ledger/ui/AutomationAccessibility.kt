package dev.count.ledger.ui

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.count.ledger.automation.WeChatAccessibilityService
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent

internal enum class AutomationAccessibility(val title: String, val summary: String) {
    OFF("自动记账需开启无障碍", "点击前往系统设置，开启本应用的无障碍服务"),
    DISCONNECTED("无障碍已开启，但服务未连接", "暂时无法自动识别。若持续未连接，点击前往系统设置，关闭本应用的无障碍服务后再开启"),
    UNKNOWN("无法读取无障碍设置", "服务未连接，点击前往系统设置检查本应用的无障碍开关"),
    CONNECTED("无障碍服务已连接", "");

    val connected get() = this == CONNECTED

    companion object {
        fun resolve(enabled: Boolean?, connected: Boolean) = when {
            connected -> CONNECTED
            enabled == true -> DISCONNECTED
            enabled == false -> OFF
            else -> UNKNOWN
        }
    }
}

// ACCESSIBILITY_ENABLED reflects global runtime state and can drop to zero after a disconnect.
private fun readEnabled(context: Context): Boolean? = runCatching {
    val component = ComponentName(context, WeChatAccessibilityService::class.java)
    Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        .orEmpty().splitToSequence(':').any { ComponentName.unflattenFromString(it.trim()) == component }
}.getOrNull()

@Composable
internal fun rememberAutomationAccessibility(): AutomationAccessibility {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val connected by WeChatAccessibilityService.serviceConnected.collectAsStateWithLifecycle()
    var enabled by remember(context) { mutableStateOf(readEnabled(context)) }
    DisposableEffect(context, lifecycle) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = readEnabled(context)
            }
        }
        val registered = runCatching {
            resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer,
            )
        }.isSuccess
        val refresh = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) enabled = readEnabled(context)
        }
        lifecycle.addObserver(refresh)
        onDispose {
            lifecycle.removeObserver(refresh)
            if (registered) resolver.unregisterContentObserver(observer)
        }
    }
    return AutomationAccessibility.resolve(enabled, connected)
}

@Composable
internal fun AccessibilityDiagnostics(accessibility: AutomationAccessibility) {
    val context = LocalContext.current.applicationContext
    val lastExit by produceState("正在查询", context) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.getSystemService(ActivityManager::class.java)
                    ?.getHistoricalProcessExitReasons(context.packageName, 0, 16)
                    ?.firstOrNull { it.processName == context.packageName }
                    ?.let(::describeExit) ?: "系统暂无记录"
            }.getOrDefault("无法读取系统记录")
        }
    }
    BasicComponent(
        insideMargin = CountUiDefaults.RowPadding,
        title = accessibility.title,
        summary = "上次主进程退出  $lastExit\n退出记录仅供参考，可能与无障碍无关",
    )
}

private fun describeExit(info: ApplicationExitInfo): String {
    val reason = when (info.reason) {
        ApplicationExitInfo.REASON_CRASH -> "应用崩溃"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生代码崩溃"
        ApplicationExitInfo.REASON_ANR -> "应用无响应"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "系统内存不足"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "停止应用（含测试结束）"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "应用更新"
        ApplicationExitInfo.REASON_SIGNALED -> "系统信号终止"
        else -> "系统原因码 ${info.reason}"
    }
    val time = Instant.ofEpochMilli(info.timestamp).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
    return "$time · $reason"
}
