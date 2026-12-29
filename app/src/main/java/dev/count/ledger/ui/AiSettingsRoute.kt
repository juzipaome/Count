package dev.count.ledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.count.ledger.LedgerApplication
import dev.count.ledger.ai.AiFailure
import dev.count.ledger.ai.AiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.TextButton

@Composable
internal fun AiSettingsRoute(showMessage: (String) -> Unit, onAudit: () -> Unit, onReview: () -> Unit) {
    val app = LocalContext.current.applicationContext as LedgerApplication
    val service = app.ai
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<AiState?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(service, reloadTick) {
        loadFailed = false
        try {
            state = service.state()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadFailed = true
            showMessage("无法读取 AI 设置")
        }
    }
    val current = state
    if (current == null) {
        if (loadFailed) {
            Column(
                modifier = Modifier.fillMaxSize().padding(secondaryContentPadding()),
                verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
            ) {
                Card {
                    BasicComponent(
                        title = "无法读取 AI 设置",
                        summary = "请稍后重试",
                        insideMargin = CountUiDefaults.RowPadding,
                    )
                }
                TextButton(
                    text = "重新加载",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { reloadTick++ },
                )
            }
        }
        return
    }
    fun runAction(success: String, work: suspend () -> Unit) {
        running?.cancel()
        running = scope.launch {
            try {
                work()
                state = service.state()
                showMessage(success)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showMessage(if (error is AiFailure) error.message.orEmpty() else "操作失败，请检查网络、地址和模型配置")
                try {
                    state = service.state()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                }
            } finally {
                if (running == coroutineContext[Job]) running = null
            }
        }
    }
    AiSettingsPage(
        current.config, current.enabled, current.hasKey, current.usage, running != null,
        onSave = { config, key, enabled ->
            runAction("已保存") { service.save(config, key, enabled) }
        },
        onClear = { runAction("已清除密钥并关闭 AI") { service.save(current.config, "", false, clear = true) } },
        monthly = current.monthly,
        onMonthly = { value -> runAction("已保存") { service.setMonthly(value) } },
        needsNoteScopeConsent = current.needsNoteScopeConsent,
        onReview = onReview, onAudit = onAudit,
        onTest = { runAction("连接成功") { service.test() } },
    )
}
