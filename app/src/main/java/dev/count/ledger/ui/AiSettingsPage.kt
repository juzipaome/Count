package dev.count.ledger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import dev.count.ledger.ai.AiConfig
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private enum class AiService(val label: String, val baseUrl: String, val model: String) {
    DeepSeek("DeepSeek", "https://api.deepseek.com", "deepseek-flash"),
    MiMo("小米 MiMo", "https://api.xiaomimimo.com/v1", "mimo-v2.6-flash"),
    Custom("自定义", "", "");

    companion object {
        fun forAddress(baseUrl: String): AiService =
            entries.firstOrNull { it.baseUrl == baseUrl } ?: Custom
    }
}

private enum class AiSettingsSheet(val title: String) {
    Service("模型服务"),
    Requests("智能记账与调用"),
}

private class PendingAiSettings(val config: AiConfig, val apiKey: String)

// SettingsPage.kt and GlassPage.kt, Miuix v0.9.5-rc06 (Apache-2.0), provide the preference and dialog patterns.
@Composable
internal fun AiSettingsPage(
    initial: AiConfig,
    enabled: Boolean,
    hasKey: Boolean,
    usage: String,
    busy: Boolean,
    onSave: (AiConfig, String, Boolean) -> Unit,
    onClear: () -> Unit,
    onTest: () -> Unit,
    onReview: () -> Unit,
    onAudit: () -> Unit,
    monthly: Boolean,
    onMonthly: (Boolean) -> Unit,
    needsNoteScopeConsent: Boolean = false,
) {
    var sheet by rememberSaveable { mutableStateOf<AiSettingsSheet?>(null) }
    var showSheet by rememberSaveable { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PendingAiSettings?>(null) }
    var showPrivacy by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val rowPadding = CountUiDefaults.RowPadding

    fun openSheet(value: AiSettingsSheet) {
        sheet = value
        showSheet = true
    }

    Column(
        Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = LocalCountOverscroll.current)
            .verticalScroll(rememberScrollState().trackPageScroll(), overscrollEffect = null).padding(secondaryContentPadding()),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing),
    ) {
        Card {
            SwitchPreference(
                title = "启用 AI",
                summary = if (hasKey) null else "请先配置模型服务和 API 密钥",
                checked = enabled,
                enabled = enabled || !busy,
                insideMargin = rowPadding,
                onCheckedChange = { turnOn ->
                    when {
                        !turnOn -> onSave(initial, "", false)
                        !hasKey -> openSheet(AiSettingsSheet.Service)
                        else -> pending = PendingAiSettings(initial, "")
                    }
                },
            )
            if (enabled && needsNoteScopeConsent) {
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                BasicComponent(
                    title = "确认智能记账数据范围",
                    summary = "确认后，AI 可按设置使用脱敏备注和带有行序的候选金额。金额有分歧时预填 AI 选择，须你核对",
                    enabled = !busy,
                    insideMargin = rowPadding,
                    onClick = { pending = PendingAiSettings(initial, "") },
                )
            }
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
            ArrowPreference(
                title = "模型服务",
                summary = AiService.forAddress(initial.baseUrl).label,
                enabled = !busy,
                insideMargin = rowPadding,
                onClick = { openSheet(AiSettingsSheet.Service) },
            )
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
            BasicComponent(
                title = "测试连接",
                summary = "启用后可发送一段测试文本",
                enabled = enabled && hasKey && !busy,
                insideMargin = rowPadding,
                onClick = onTest,
            )
        }
        Card {
            ArrowPreference(
                title = AiSettingsSheet.Requests.title,
                enabled = !busy,
                insideMargin = rowPadding,
                onClick = { openSheet(AiSettingsSheet.Requests) },
            )
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
            ArrowPreference(
                title = "整理历史账单", summary = "全账本 · 修改前逐笔预览",
                enabled = enabled && !busy, insideMargin = rowPadding, onClick = onReview,
            )
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
            ArrowPreference(title = "分类体系优化", summary = "本机检查重叠、缺项和使用情况",
                enabled = !busy, insideMargin = rowPadding, onClick = onAudit)
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
            SwitchPreference(title = "自动生成上月报告", checked = monthly, enabled = enabled && !busy,
                summary = "打开应用后发送上月收支、分类和预算汇总，每月最多请求一次，可能收费。可在上月统计对话中查看。",
                insideMargin = rowPadding, onCheckedChange = onMonthly)
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
            BasicComponent(title = "用量统计", summary = usage, insideMargin = rowPadding)
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
            ArrowPreference(
                title = "数据与隐私",
                insideMargin = rowPadding,
                onClick = { showPrivacy = true },
            )
            if (hasKey) {
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                BasicComponent(
                    title = "清除 API 密钥",
                    enabled = !busy,
                    insideMargin = rowPadding,
                    onClick = { confirmClear = true },
                )
            }
        }
    }

    sheet?.let { activeSheet ->
        AiSettingsForm(
            activeSheet, initial, enabled, hasKey, busy || !showSheet || pending != null,
            show = showSheet,
            dismiss = { showSheet = false },
            dismissed = { if (!showSheet) sheet = null },
        ) { config, apiKey ->
            if (!showSheet || pending != null) return@AiSettingsForm
            if (enabled) {
                pending = PendingAiSettings(config, apiKey)
            } else {
                showSheet = false
                onSave(config, apiKey, false)
            }
        }
    }

    val pendingSettings = pending
    val address = pendingSettings?.config?.baseUrl.orEmpty()
    CountGlassDialog(
        show = pendingSettings != null,
        title = if (enabled) "确认 AI 设置" else "启用 AI 服务",
        summary = "请求将直接发送至 $address。AI 会核对请求中的商户名，明显属于页面提示时将商户留空，供你核对。需要分类时会自动发送商户、商品、经脱敏的有效备注（如商品说明）、平台和可选的二级分类（无二级分类时含一级分类），无合适分类时可建议新建二级分类（或同时新建一级和二级分类，需你确认后创建）。账户不明确时可能发送付款方式、转出或转入渠道、银行尾四位及候选账户名称。" +
            (if (pendingSettings?.config?.amounts == true) "金额核对已开启，复杂账单会发送候选金额、页面行序、原有标签和相邻状态。需要分类时会提供收支两类候选。金额不一致时优先预填 AI 选择，并显示本地金额，须核对后入账。" else "") +
            "服务商可能按用量收费。",
        onDismissRequest = { pending = null },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { pending = null }, Modifier.weight(1f))
            CountDialogButton(
                text = if (enabled) "保存设置" else "确认启用",
                onClick = {
                    pending?.let { settings ->
                        pending = null
                        showSheet = false
                        onSave(settings.config, settings.apiKey, true)
                    }
                },
                modifier = Modifier.weight(1f),
                enabled = !busy,
                role = GlassDialogButtonRole.Primary,
            )
        }
    }
    CountGlassDialog(
        show = showPrivacy,
        title = "数据与隐私",
        summary = "Count 直接连接你配置的服务。统计对话发送问题、当前范围汇总和最近对话，勾选明细后还会发送部分交易信息。请避免在问题和自定义名称中填写敏感信息。不会发送账户余额、截图或诊断记录。API 密钥仅用于指定服务鉴权。备份不含密钥与用量，恢复后需重新配置并启用。",
        onDismissRequest = { showPrivacy = false },
    ) {
        CountDialogButton("知道了", { showPrivacy = false }, Modifier.fillMaxWidth(), role = GlassDialogButtonRole.Primary)
    }
    CountGlassDialog(
        show = confirmClear,
        title = "清除 API 密钥",
        summary = "清除后将关闭 AI。重新启用需要填写密钥。",
        onDismissRequest = { confirmClear = false },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("取消", { confirmClear = false }, Modifier.weight(1f))
            CountDialogButton(
                text = "清除",
                onClick = {
                    if (confirmClear) {
                        confirmClear = false
                        onClear()
                    }
                },
                modifier = Modifier.weight(1f),
                enabled = !busy,
                role = GlassDialogButtonRole.Primary,
            )
        }
    }
}

@Composable
private fun AiSettingsForm(
    sheet: AiSettingsSheet,
    initial: AiConfig,
    enabled: Boolean,
    hasKey: Boolean,
    busy: Boolean,
    show: Boolean,
    dismiss: () -> Unit,
    dismissed: () -> Unit,
    onSave: (AiConfig, String) -> Unit,
) {
    var draft by rememberSaveable(initial, stateSaver = Saver<AiConfig, String>(
        save = { it.asJson().toString() },
        restore = { AiConfig.read(org.json.JSONObject(it)) },
    )) { mutableStateOf(initial) }
    var service by rememberSaveable(initial) { mutableStateOf(AiService.forAddress(initial.baseUrl)) }
    val baseUrl = rememberDraftText(initial) { initial.baseUrl }
    val model = rememberDraftText(initial) { initial.model }
    val analysisModel = rememberDraftText(initial) { initial.analysisModel }
    val limit = rememberDraftText(initial) { initial.dailyLimit.toString() }
    CountGlassBottomSheet(
        show = show, title = sheet.title, onDismissRequest = dismiss, onDismissFinished = dismissed,
    ) {
        val apiKey = remember { TextFieldState() }
        var error by remember { mutableStateOf<String?>(null) }
        val focusManager = LocalFocusManager.current
        val rowPadding = CountUiDefaults.RowPadding

        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
        ) {
            if (sheet == AiSettingsSheet.Service) {
                GlassDropdownPreference(
                    title = "服务商",
                    items = AiService.entries.map { it.label },
                    selectedIndex = service.ordinal,
                    enabled = !busy,
                    backdrop = LocalCountBackdrop.current,
                    insideMargin = rowPadding,
                    onSelectedIndexChange = { index ->
                        val selected = AiService.entries[index]
                        if (service != selected) {
                            service = selected
                            baseUrl.resetText(selected.baseUrl)
                            model.resetText(selected.model)
                            analysisModel.clearAndForget()
                            apiKey.clearAndForget()
                            error = null
                        }
                    },
                )
                if (error != null) OnTextChanged(baseUrl) { error = null }
                TextField(
                    colors = countTextFieldColors(),
                    state = baseUrl,
                    label = "HTTPS 服务地址",
                    enabled = !busy,
                    readOnly = service != AiService.Custom,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) OnTextChanged(apiKey) { error = null }
                CountPasswordField(
                    state = apiKey,
                    label = if (hasKey && baseUrl.text.contentEquals(initial.baseUrl)) "API 密钥（留空保留）" else "API 密钥",
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) OnTextChanged(model) { error = null }
                TextField(
                    colors = countTextFieldColors(),
                    state = model,
                    label = "默认模型",
                    enabled = !busy,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) OnTextChanged(analysisModel) { error = null }
                TextField(
                    colors = countTextFieldColors(),
                    state = analysisModel,
                    label = "账单分析模型（选填）",
                    enabled = !busy,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Card {
                    SwitchPreference(
                        title = "分类建议", summary = "优先归入二级分类；无合适分类时可建议新建二级（或一级+二级）分类，需你确认后创建", checked = draft.categories, enabled = !busy, insideMargin = rowPadding,
                        onCheckedChange = { draft = draft.copy(categories = it) },
                    )
                    SwitchPreference(
                        title = "账户辅助", summary = "补全收支账户和本人转账的转出、转入账户", checked = draft.accounts, enabled = !busy, insideMargin = rowPadding,
                        onCheckedChange = { draft = draft.copy(accounts = it) },
                    )
                    SwitchPreference(
                        title = "金额核对", summary = "AI 独立判断收支、实付、优惠和退款，有分歧时优先预填 AI 金额，需核对后入账",
                        checked = draft.amounts, enabled = !busy, insideMargin = rowPadding,
                        onCheckedChange = { draft = draft.copy(amounts = it) },
                    )
                    SwitchPreference(
                        title = "备注整理", checked = draft.notes, enabled = !busy, insideMargin = rowPadding,
                        onCheckedChange = { draft = draft.copy(notes = it) },
                    )
                }
                Card {
                    SwitchPreference(
                        title = "仅 WLAN", checked = draft.wifiOnly, enabled = !busy, insideMargin = rowPadding,
                        onCheckedChange = { draft = draft.copy(wifiOnly = it) },
                    )
                    SwitchPreference(
                        title = "省用量模式", checked = draft.economy, enabled = !busy, insideMargin = rowPadding,
                        onCheckedChange = { draft = draft.copy(economy = it) },
                    )
                }
                if (error != null) OnTextChanged(limit) { error = null }
                TextField(
                    colors = countTextFieldColors(),
                    state = limit,
                    label = "每日自动请求上限（1–1000）",
                    enabled = !busy,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            error?.let { Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error) }
            TextButton(
                text = "保存设置",
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    focusManager.clearFocus()
                    val key = apiKey.text.toString().trim()
                    try {
                        val config = draft.copy(
                            baseUrl = baseUrl.text.toString(),
                            model = model.text.toString().trim(),
                            analysisModel = analysisModel.text.toString().trim(),
                            dailyLimit = limit.text.toString().toIntOrNull() ?: 0,
                        ).checked()
                        require(!enabled || key.isNotEmpty() || (hasKey && config.baseUrl == initial.baseUrl)) {
                            "继续启用 AI 需要为此服务填写 API 密钥"
                        }
                        onSave(config, key)
                    } catch (invalid: IllegalArgumentException) {
                        error = invalid.message ?: "请检查 AI 设置"
                    }
                },
            )
        }
    }
}
