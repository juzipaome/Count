package dev.count.ledger.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.count.ledger.automation.AmountExtractionStatus
import dev.count.ledger.automation.AutomationAlertMode
import dev.count.ledger.BuildConfig
import dev.count.ledger.automation.AutomationDebugLog
import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationIslandNotifier
import dev.count.ledger.automation.AutomationOverlayController
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.WeChatPaymentParser
import dev.count.ledger.core.Money
import dev.count.ledger.data.RecognitionTask
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.DropdownArrowEndAction
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassDropdownPopup
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.glassPopupAnchorValue
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private val draftTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
private val debugTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
private val cardSmallTitleMargin = PaddingValues(
    start = CountUiDefaults.CardInset,
    end = CountUiDefaults.CardInset,
    top = 12.dp,
    bottom = 4.dp,
)

private fun platformIconKey(platform: AutomationPlatform): String = when (platform) {
    AutomationPlatform.WECHAT -> "brand:wechat"
    AutomationPlatform.ALIPAY -> "brand:alipay"
    AutomationPlatform.MEITUAN -> "brand:meituan"
    AutomationPlatform.TAOBAO -> "brand:taobao"
    AutomationPlatform.DOUYIN -> "brand:douyin"
    AutomationPlatform.PINDUODUO -> "brand:duoduo"
    AutomationPlatform.JD -> "brand:jd"
}

private data class PlatformSwitchSpec(
    val platform: AutomationPlatform,
    val title: String,
    val summary: String,
    val rowTag: String,
    val switchTag: String,
    val contentDescription: String,
)

private val platformSwitchSpecs = listOf(
    PlatformSwitchSpec(
        platform = AutomationPlatform.WECHAT,
        title = "微信支付",
        summary = "识别支付结果与单笔账单",
        rowTag = "微信自动记账开关状态",
        switchTag = "开关-微信支付自动记账",
        contentDescription = "开启微信支付自动记账",
    ),
    PlatformSwitchSpec(
        platform = AutomationPlatform.ALIPAY,
        title = "支付宝",
        summary = "识别收银台与单笔账单",
        rowTag = "支付宝自动记账开关状态",
        switchTag = "开关-支付宝自动记账",
        contentDescription = "开启支付宝自动记账",
    ),
    PlatformSwitchSpec(
        platform = AutomationPlatform.MEITUAN,
        title = "美团",
        summary = "识别收银台与钱包账单",
        rowTag = "美团自动记账开关状态",
        switchTag = "开关-美团自动记账",
        contentDescription = "开启美团自动记账",
    ),
    PlatformSwitchSpec(
        platform = AutomationPlatform.TAOBAO,
        title = "淘宝",
        summary = "识别支付收银台与付款成功页",
        rowTag = "淘宝自动记账开关状态",
        switchTag = "开关-淘宝自动记账",
        contentDescription = "开启淘宝自动记账",
    ),
    PlatformSwitchSpec(
        platform = AutomationPlatform.DOUYIN,
        title = "抖音",
        summary = "识别抖音支付与钱包账单",
        rowTag = "抖音自动记账开关状态",
        switchTag = "开关-抖音自动记账",
        contentDescription = "开启抖音自动记账",
    ),
    PlatformSwitchSpec(
        platform = AutomationPlatform.PINDUODUO,
        title = "拼多多",
        summary = "识别支付页与多多钱包凭据",
        rowTag = "拼多多自动记账开关状态",
        switchTag = "开关-拼多多自动记账",
        contentDescription = "开启拼多多自动记账",
    ),
    PlatformSwitchSpec(
        platform = AutomationPlatform.JD,
        title = "京东",
        summary = "识别京东支付成功页与账单详情",
        rowTag = "京东自动记账开关状态",
        switchTag = "开关-京东自动记账",
        contentDescription = "开启京东自动记账",
    ),
)

internal fun formatSelectedPlatformsValue(selectedPlatforms: Set<AutomationPlatform>): String {
    val count = platformSwitchSpecs.count { it.platform in selectedPlatforms }
    return when (count) {
        0 -> "选择要识别的平台"
        platformSwitchSpecs.size -> "全部 ${platformSwitchSpecs.size} 个"
        else -> "已选 $count 个"
    }
}

@Composable
internal fun AutomationSettingsPage(
    accessibility: AutomationAccessibility,
    state: FoundationState,
    busy: Boolean,
    pendingDraftCount: Int,
    memoryRuleCount: Int = 0,
    categoryAccountPrefCount: Int = 0,
    onToggleMaster: (Boolean) -> Unit = {},
    onTogglePlatform: (AutomationPlatform, Boolean) -> Unit,
    onToggleHistoryDetail: (Boolean) -> Unit,
    onSelectAlertMode: (AutomationAlertMode) -> Unit = {},
    onToggleAutoChannelTag: (Boolean) -> Unit = {},
    onOpenMemoryRules: () -> Unit = {},
    onOpenDrafts: () -> Unit,
    onSimulateHistoryDetail: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val isDebuggable = remember(context) { BuildConfig.DEBUG && AutomationDebugLog.isDebuggableBuild(context) }
    var overlayEnabled by remember { mutableStateOf(AutomationOverlayController.canDrawOverlays(context)) }
    var notificationEnabled by remember { mutableStateOf(AutomationIslandNotifier.canPostNotifications(context)) }
    var requestedNotificationPermission by rememberSaveable { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationEnabled = granted && AutomationIslandNotifier.canPostNotifications(context)
    }
    val debugRecords by AutomationDebugLog.records.collectAsStateWithLifecycle()
    val captureOptIn by AutomationDebugLog.captureOptIn.collectAsStateWithLifecycle()
    val showDiagnosticsCard = isDebuggable || captureOptIn
    var copyFeedback by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayEnabled = AutomationOverlayController.canDrawOverlays(context)
                notificationEnabled = AutomationIslandNotifier.canPostNotifications(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val masterEnabled = state.automationMasterEnabled
    val selectedPlatforms = state.selectedAutomationPlatforms
    val enabledPlatforms = state.enabledAutomationPlatforms
    var showPlatformMenu by remember { mutableStateOf(false) }
    val selectedPlatformValue = remember(selectedPlatforms) {
        formatSelectedPlatformsValue(selectedPlatforms)
    }
    LaunchedEffect(masterEnabled) {
        if (!masterEnabled) showPlatformMenu = false
    }
    fun openAccessibilitySettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
    fun togglePlatformWithAccessibility(platform: AutomationPlatform, enable: Boolean) {
        onTogglePlatform(platform, enable)
        if (enable && !accessibility.connected) {
            openAccessibilitySettings()
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .scrollEndHaptic()
            .overScrollVertical(onOffsetChanged = LocalCountOverscroll.current)
            .verticalScroll(rememberScrollState().trackPageScroll(), overscrollEffect = null)
            .padding(secondaryContentPadding()),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing),
    ) {
        if (enabledPlatforms.isNotEmpty() && !accessibility.connected) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = accessibility.title,
                    summary = accessibility.summary,
                    modifier = Modifier.testTag("系统无障碍状态"),
                    startAction = {
                        Icon(
                            imageVector = MiuixIcons.Symbol.Info.toImageVector(),
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.error,
                            modifier = Modifier.padding(end = 12.dp).size(20.dp),
                        )
                    },
                    onClick = ::openAccessibilitySettings,
                    endActions = { FormChoiceChevron() },
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "开启自动记账",
                summary = "关闭后保留已选平台和草稿",
                modifier = Modifier.testTag("自动记账总开关状态"),
                enabled = !busy,
                onClick = {
                    val next = !masterEnabled
                    onToggleMaster(next)
                    if (next && selectedPlatforms.isNotEmpty() && !accessibility.connected) {
                        openAccessibilitySettings()
                    }
                },
                endActions = {
                    Switch(
                        checked = masterEnabled,
                        enabled = !busy,
                        onCheckedChange = { next ->
                            onToggleMaster(next)
                            if (next && selectedPlatforms.isNotEmpty() && !accessibility.connected) {
                                openAccessibilitySettings()
                            }
                        },
                        modifier = Modifier
                            .testTag("开关-开启自动记账")
                            .semantics {
                                contentDescription = "开启自动记账"
                                stateDescription = if (masterEnabled) "已开启" else "已关闭"
                            },
                    )
                },
            )
        }

        AnimatedVisibility(visible = masterEnabled) {
            Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.SectionSpacing)) {
                // Mirrors Miuix 0.9.5-rc04 GlassDropdownPreference endActions + GlassDropdownPopup for multi-select.
                val platformAnchor = rememberGlassPopupAnchor()
                var platformAnchorBounds by remember { mutableStateOf<Rect?>(null) }
                val backdrop = LocalCountBackdrop.current
                val actionColor = if (!busy) {
                    MiuixTheme.colorScheme.onSurfaceVariantActions
                } else {
                    MiuixTheme.colorScheme.disabledOnSecondaryVariant
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(0.dp),
                ) {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "平台自动识别",
                        modifier = Modifier.testTag("平台自动识别入口"),
                        enabled = !busy,
                        role = Role.DropdownList,
                        holdDownState = showPlatformMenu,
                        onClick = {
                            if (!showPlatformMenu && platformAnchorBounds == null) return@BasicComponent
                            val next = !showPlatformMenu
                            showPlatformMenu = next
                            if (next) {
                                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                            }
                        },
                        endActions = {
                            Row(
                                modifier = Modifier
                                    .glassPopupAnchorValue(platformAnchor)
                                    .onGloballyPositioned { coords ->
                                        if (!showPlatformMenu && coords.isAttached) {
                                            platformAnchorBounds = coords.boundsInWindow()
                                        }
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = selectedPlatformValue,
                                    modifier = Modifier
                                        .padding(end = 8.dp)
                                        .weight(1f, fill = false),
                                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                                    color = if (selectedPlatforms.isEmpty() && !busy) MiuixTheme.colorScheme.primary else actionColor,
                                    textAlign = TextAlign.End,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                DropdownArrowEndAction(actionColor = actionColor)
                            }
                        },
                    )
                }
                TopLayer {
                    GlassDropdownPopup(
                        show = showPlatformMenu && masterEnabled && platformAnchorBounds != null,
                        onDismissRequest = { showPlatformMenu = false },
                        anchorBounds = platformAnchorBounds ?: Rect.Zero,
                        backdrop = backdrop,
                        anchor = platformAnchor,
                    ) {
                        platformSwitchSpecs.forEach { spec ->
                            val checked = spec.platform in selectedPlatforms
                            GlassPopupItem(
                                text = spec.title,
                                selected = checked,
                                enabled = !busy,
                                onClick = {
                                    if (!busy) {
                                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                        togglePlatformWithAccessibility(spec.platform, !checked)
                                    }
                                },
                            )
                        }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    SmallTitle(text = "识别与入账行为", insideMargin = cardSmallTitleMargin)
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "允许从历史账单详情补录",
                        summary = "点开单笔账单详情时生成补录草稿",
                        modifier = Modifier.testTag("历史账单详情开关状态"),
                        enabled = !busy,
                        onClick = { onToggleHistoryDetail(!state.weChatHistoryDetailEnabled) },
                        endActions = {
                            Switch(
                                checked = state.weChatHistoryDetailEnabled,
                                enabled = !busy,
                                onCheckedChange = onToggleHistoryDetail,
                                modifier = Modifier
                                    .testTag("开关-历史账单详情补录")
                                    .semantics {
                                        contentDescription = "允许从历史账单详情补录"
                                        stateDescription = if (state.weChatHistoryDetailEnabled) "已开启" else "已关闭"
                                    },
                            )
                        },
                    )
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "自动绑定交易渠道标签",
                        summary = "入账时自动添加微信、支付宝等渠道标签",
                        modifier = Modifier.testTag("自动渠道标签开关状态"),
                        enabled = !busy,
                        onClick = { onToggleAutoChannelTag(!state.autoChannelTagEnabled) },
                        endActions = {
                            Switch(
                                checked = state.autoChannelTagEnabled,
                                enabled = !busy,
                                onCheckedChange = onToggleAutoChannelTag,
                                modifier = Modifier
                                    .testTag("开关-自动绑定渠道标签")
                                    .semantics {
                                        contentDescription = "自动绑定交易渠道标签"
                                        stateDescription = if (state.autoChannelTagEnabled) "已开启" else "已关闭"
                                    },
                            )
                        },
                    )
                }

                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    SmallTitle(text = "提醒与权限", insideMargin = cardSmallTitleMargin)
                    val alertModes = AutomationAlertMode.entries
                    GlassDropdownPreference(
                        backdrop = LocalCountBackdrop.current,
                        title = "识别提醒方式",
                        items = alertModes.map { it.label },
                        selectedIndex = alertModes.indexOf(state.automationAlertMode).coerceAtLeast(0),
                        onSelectedIndexChange = { index ->
                            onSelectAlertMode(alertModes[index])
                        },
                        insideMargin = CountUiDefaults.RowPadding,
                        modifier = Modifier.testTag("自动记账提醒方式"),
                    )
                    when (state.automationAlertMode) {
                        AutomationAlertMode.HYPER_ISLAND -> {
                            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = "系统通知权限",
                                summary = if (notificationEnabled) "已开启，点击调整通知渠道" else "未开启，点击前往开启通知权限",
                                modifier = Modifier.testTag("通知权限状态"),
                                onClick = {
                                    val needsRuntimePermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                                        PackageManager.PERMISSION_GRANTED
                                    if (needsRuntimePermission && !requestedNotificationPermission) {
                                        requestedNotificationPermission = true
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        AutomationIslandNotifier.ensureChannel(context)
                                        val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                            putExtra(Settings.EXTRA_CHANNEL_ID, AutomationIslandNotifier.CHANNEL_ID)
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        val appNotifIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        runCatching { context.startActivity(channelIntent) }
                                            .onFailure { runCatching { context.startActivity(appNotifIntent) } }
                                    }
                                },
                                endActions = { FormChoiceChevron() },
                            )
                        }
                        AutomationAlertMode.OVERLAY -> {
                            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                            BasicComponent(
                                insideMargin = CountUiDefaults.RowPadding,
                                title = "悬浮弹窗权限",
                                summary = if (overlayEnabled) "已开启，识别后底部弹窗" else "未开启，点击前往开启悬浮窗权限",
                                modifier = Modifier.testTag("悬浮窗权限状态"),
                                onClick = {
                                    val pkgIntent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        "package:${context.packageName}".toUri(),
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    val fallbackIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    runCatching { context.startActivity(pkgIntent) }
                                        .onFailure { runCatching { context.startActivity(fallbackIntent) } }
                                },
                                endActions = { FormChoiceChevron() },
                            )
                        }
                        AutomationAlertMode.NONE -> Unit
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            SmallTitle(text = "草稿与记忆", insideMargin = cardSmallTitleMargin)
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "待确认草稿",
                summary = if (pendingDraftCount == 0) "暂无待确认草稿" else "$pendingDraftCount 笔待核对",
                modifier = Modifier.testTag("设置-待确认草稿"),
                onClick = onOpenDrafts,
                endActions = { FormChoiceChevron() },
            )
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "记账习惯",
                summary = "${if (state.automationMemoryEnabled) "已开启" else "已暂停"} · $memoryRuleCount 条规则 · $categoryAccountPrefCount 条常用",
                modifier = Modifier.testTag("设置-分类与账户记忆"),
                onClick = onOpenMemoryRules,
                endActions = { FormChoiceChevron() },
            )
        }

        if (!isDebuggable) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("自动记账诊断开关卡片"),
                insideMargin = PaddingValues(0.dp),
            ) {
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "本地识别诊断（临时）",
                    summary = if (captureOptIn) {
                        "已开启：仅在内存保留最近 15 条脱敏事件，关闭或重启后自动清空，不写盘、不联网"
                    } else {
                        "默认关闭；遇到某页面漏识别时可临时开启抓日志用于排查反馈"
                    },
                    modifier = Modifier.testTag("自动记账诊断开关状态"),
                    onClick = {
                        AutomationDebugLog.setCaptureEnabled(!captureOptIn)
                        copyFeedback = null
                    },
                    endActions = {
                        Switch(
                            checked = captureOptIn,
                            onCheckedChange = { next ->
                                AutomationDebugLog.setCaptureEnabled(next)
                                copyFeedback = null
                            },
                            modifier = Modifier
                                .testTag("开关-临时诊断日志")
                                .semantics {
                                    contentDescription = "本地识别诊断"
                                    stateDescription = if (captureOptIn) "已开启" else "已关闭"
                                },
                        )
                    },
                )
            }
        }

        if (showDiagnosticsCard) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("自动记账调试卡片"),
                insideMargin = PaddingValues(0.dp),
            ) {
                SmallTitle(
                    text = if (isDebuggable) "调试诊断（仅 Debug 版可见）" else "识别诊断日志（临时）",
                    insideMargin = cardSmallTitleMargin,
                )
                AccessibilityDiagnostics(accessibility)
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "复制最近诊断日志",
                    summary = copyFeedback ?: "包含最近 ${debugRecords.size} 条自动识别事件与脱敏节点内容（仅内存保留，发送前请确认无隐私）",
                    modifier = Modifier.testTag("复制诊断日志"),
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("AutoRecordDebugLog", AutomationDebugLog.formatForClipboard(includeTextLines = true)),
                        )
                        copyFeedback = "已复制脱敏诊断日志到剪贴板（${debugRecords.size} 条记录）"
                    },
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "仅复制页面类名与结构",
                    summary = "仅复制包名、页面类名、节点行数与识别结果分类，不含交易摘要和页面文字",
                    modifier = Modifier.testTag("复制结构诊断日志"),
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("AutoRecordStructureLog", AutomationDebugLog.formatForClipboard(includeTextLines = false)),
                        )
                        copyFeedback = "已复制页面类名与结构到剪贴板（${debugRecords.size} 条记录）"
                    },
                )
                if (isDebuggable) {
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "模拟一条历史账单详情",
                        summary = "无需花钱，生成并检验一条已开启平台的单笔详情补录草稿",
                        modifier = Modifier.testTag("模拟历史账单补录"),
                        enabled = !busy,
                        onClick = onSimulateHistoryDetail,
                    )
                }
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "清空诊断日志",
                    modifier = Modifier.testTag("清空诊断日志"),
                    onClick = {
                        AutomationDebugLog.clear()
                        copyFeedback = "已清空内存诊断日志"
                    },
                )
                val zone = ZoneId.systemDefault()
                debugRecords.take(5).forEach { entry ->
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    if (entry.backfillReason != null) {
                        BasicComponent(
                            insideMargin = CountUiDefaults.RowPadding,
                            title = entry.backfillReason.summary,
                        )
                        return@forEach
                    }
                    val timeStr = Instant.ofEpochMilli(entry.timestampMs).atZone(zone).toLocalTime().format(debugTimeFormatter)
                    val platformTag = AutomationPlatform.fromPackage(entry.packageName)?.shortName?.let { "[$it] " } ?: ""
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "[$timeStr] $platformTag${entry.outcomeSummary}",
                        summary = buildString {
                            entry.rootClassName?.let { append("界面：$it · ") }
                            append("${entry.lineCount} 行")
                            entry.treeStats?.let { append(" · $it") }
                            if (entry.previewLines.isNotEmpty()) {
                                append("\n")
                                append(entry.previewLines.take(5).joinToString(" | "))
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun AutomationDraftsPage(
    drafts: List<RecognitionTask>,
    state: FoundationState,
    busy: Boolean,
    onOpenDraft: (String) -> Unit,
    onDismissDraft: (RecognitionTask) -> Unit,
    onResolveSameDraft: ((RecognitionTask) -> Unit)? = null,
    selectionMode: Boolean = false,
    selectedIds: Set<String> = emptySet(),
    onToggleSelection: ((String) -> Unit)? = null,
    onLongPressDraft: ((String) -> Unit)? = null,
) {
    var pendingDismiss by remember { mutableStateOf<RecognitionTask?>(null) }
    var openedSwipeId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(selectionMode) {
        if (selectionMode) openedSwipeId = null
    }
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val swipeScope = rememberCoroutineScope()
    val revealWidthDp = 84.dp
    val revealWidthPx = with(density) { revealWidthDp.toPx() }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .scrollEndHaptic()
            .overScrollVertical(onOffsetChanged = LocalCountOverscroll.current)
            .testTag("自动记账草稿列表"), state = rememberPageListState(), overscrollEffect = null,
        contentPadding = secondaryContentPadding(extraBottom = if (selectionMode) BatchToolbarHeight else 0.dp),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
    ) {
        if (drafts.isEmpty()) {
            item(key = "empty") {
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "暂无待确认草稿",
                        summary = "识别到交易后，草稿会出现在这里。确认后才会入账。",
                    )
                }
            }
        } else {
            item(key = "drafts-card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(0.dp),
                ) {
                    drafts.forEachIndexed { index, task ->
                        androidx.compose.runtime.key(task.id) {
                            if (index > 0) {
                                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                            }
                            val payload = remember(task.parsedJson, task.extractedText) {
                                AutomationDraftPayload.fromJsonOrNull(task.parsedJson, task.extractedText)
                            }
                            val platform = AutomationPlatform.fromPackage(task.sourcePackage) ?: AutomationPlatform.WECHAT
                            val platformShort = platform.shortName
                            val txType = payload?.transactionType ?: WeChatPaymentParser.TX_TYPE_EXPENSE
                            val zone = ZoneId.systemDefault()
                            val timeText = Instant.ofEpochMilli(payload?.occurredAt ?: task.captureAt)
                                .atZone(zone)
                                .toLocalDateTime()
                                .format(draftTimeFormatter)
                            val amountColor = if (payload?.amountMinor == null) {
                                MiuixTheme.colorScheme.error
                            } else {
                                transactionPrimaryAmountColor(txType)
                            }
                            val amountLabel = when {
                                payload?.amountMinor != null -> {
                                    val sign = when {
                                        txType == WeChatPaymentParser.TX_TYPE_INCOME ||
                                            AutomationDraftPayload.isReceiptType(txType) -> "+"
                                        txType == AutomationDraftPayload.TX_TYPE_TRANSFER -> ""
                                        else -> "−"
                                    }
                                    "$sign${Money.formatDisplay(payload.amountMinor)}"
                                }
                                payload?.amountStatus == AmountExtractionStatus.AMBIGUOUS -> "金额待核对"
                                else -> "金额待补全"
                            }
                            val isReceiptTx = AutomationDraftPayload.isReceiptType(txType)
                            val txTypeLabel = typeName(txType)
                            val hasAdvisory = !payload?.advisoryNotice.isNullOrBlank()
                            val shortSource = when {
                                payload?.sceneTag != null && payload.sceneTag.contains("补录") -> "${platformShort}补录"
                                task.pageType == WeChatPaymentParser.PAGE_HISTORY_DETAIL -> "${platformShort}补录"
                                else -> platformShort
                            }
                            val matchedAccount = payload?.accountId?.let { id ->
                                state.accounts.firstOrNull { it.id == id }
                            }
                            val matchedAccountName = matchedAccount?.name
                            val matchedAccountType = matchedAccount?.accountType
                            val extraFlags = buildList<Pair<String, Boolean>> {
                                if (txType == WeChatPaymentParser.TX_TYPE_INCOME && shortSource.contains("收入").not()) {
                                    add("收入" to false)
                                }
                                if (txType == AutomationDraftPayload.TX_TYPE_TRANSFER) {
                                    add("转账" to false)
                                }
                                if (isReceiptTx) {
                                    add(txTypeLabel to false)
                                }
                                if (txType == WeChatPaymentParser.TX_TYPE_EXPENSE) {
                                    if (payload?.markReimbursement == true) add("待报销" to false)
                                    if (payload?.markAa == true) add("待 AA" to false)
                                }
                                val aiReviewTitle = payload?.aiReviewTitle
                                if (aiReviewTitle != null) {
                                    add(aiReviewTitle to true)
                                } else if (payload?.amountMinor == null) {
                                    add((if (payload?.amountStatus == AmountExtractionStatus.AMBIGUOUS) "多金额歧义" else "需补金额") to true)
                                }
                                if (payload?.categoryId == null) {
                                    val suggested = payload?.suggestedNewCategory?.takeIf { it.direction == txType }
                                    if (suggested != null) {
                                        val parentName = suggested.parentId?.let { pid ->
                                            state.categories.firstOrNull { it.id == pid && !it.archived }?.name
                                        } ?: suggested.parentName?.trim()?.takeIf { it.isNotEmpty() }
                                        if (parentName != null) {
                                            add("AI 建议新建「$parentName / ${suggested.name}」" to false)
                                        }
                                    }
                                }
                                val channelHint = payload?.paymentChannelHint?.trim()?.takeIf { it.isNotEmpty() }
                                val redundantChannel = channelHint != null && matchedAccountName != null && (
                                    matchedAccountName.contains(channelHint, ignoreCase = true) ||
                                        channelHint.contains(matchedAccountName, ignoreCase = true)
                                    )
                                if (channelHint != null && !redundantChannel) {
                                    add(channelHint to false)
                                }
                            }
                            val categoryIconKey = payload?.categoryId?.let { cid ->
                                state.categories.firstOrNull { it.id == cid }?.iconKey
                            }
                            val iconKey = when {
                                txType == AutomationDraftPayload.TX_TYPE_TRANSFER -> "__transfer__"
                                isReceiptTx -> "__receipt__"
                                categoryIconKey != null -> categoryIconKey
                                else -> platformIconKey(platform)
                            }
                            val showResolveSame = payload?.canResolveSame == true && onResolveSameDraft != null
                            val rowRevealWidthPx = if (showResolveSame) revealWidthPx * 2f else revealWidthPx
                            val cleanTitle = payload?.note?.takeIf { it.isNotBlank() }
                                ?: dev.count.ledger.automation.AutomationNoteSynthesizer.cleanSpecificMerchant(payload?.merchant)
                                ?: payload?.merchant
                            val titleText = cleanTitle ?: when {
                                txType == WeChatPaymentParser.TX_TYPE_INCOME -> "${platformShort}收入（待补全来源）"
                                txType == AutomationDraftPayload.TX_TYPE_TRANSFER -> "${platformShort}转账（待核对）"
                                isReceiptTx -> "${platformShort}${txTypeLabel}（待补全商户）"
                                else -> "${platformShort}支付消费（待补全备注）"
                            }
                            val errorColor = MiuixTheme.colorScheme.error
                            val summaryColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            val accountDisplay = if (txType == AutomationDraftPayload.TX_TYPE_TRANSFER) {
                                val fromMissing = payload?.accountId == null
                                val toMissing = payload?.toAccountId == null
                                val fromName = matchedAccountName ?: if (fromMissing) "待选转出" else "已选转出"
                                val toName = payload?.toAccountId?.let { id ->
                                    state.accounts.firstOrNull { it.id == id }?.name ?: "已选转入"
                                } ?: "待选转入"
                                Triple("$fromName → $toName", fromMissing || toMissing, null as String?)
                            } else {
                                val missingAccount = payload?.accountId == null
                                Triple(
                                    if (missingAccount) "待选账户" else matchedAccountName ?: "已选账户",
                                    missingAccount,
                                    if (missingAccount) null else matchedAccountType,
                                )
                            }
                            val extraFlagsAnnotated = if (extraFlags.isNotEmpty()) {
                                buildAnnotatedString {
                                    extraFlags.forEachIndexed { partIndex, (partText, isAlert) ->
                                        if (partIndex > 0) append(" · ")
                                        if (isAlert) {
                                            withStyle(SpanStyle(color = errorColor)) { append(partText) }
                                        } else {
                                            append(partText)
                                        }
                                    }
                                }
                            } else null
                            val isSelected = task.id in selectedIds
                            val isSwipeOpen = openedSwipeId == task.id
                            val offsetX = remember(task.id) { Animatable(0f) }
                            LaunchedEffect(isSwipeOpen, rowRevealWidthPx) {
                                val targetX = if (isSwipeOpen) -rowRevealWidthPx else 0f
                                if (offsetX.value != targetX) {
                                    offsetX.animateTo(
                                        targetX,
                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                    )
                                }
                            }
                            val interactionSource = remember(task.id) { MutableInteractionSource() }
                            val onRowClick: () -> Unit = {
                                if (openedSwipeId != null) {
                                    openedSwipeId = null
                                } else if (selectionMode) {
                                    onToggleSelection?.invoke(task.id)
                                } else {
                                    onOpenDraft(task.id)
                                }
                            }
                            val rowBackground = if (selectionMode && isSelected) {
                                MiuixTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                            } else {
                                MiuixTheme.colorScheme.surfaceContainer
                            }
                            val rowModifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (!selectionMode) {
                                        Modifier.navTransitionSource(
                                            route = CountRoute.AutomationDraft(task.id),
                                            containerColor = MiuixTheme.colorScheme.surfaceContainer,
                                            cornerRadius = CardDefaults.CornerRadius,
                                            sourceKey = "draft-${task.id}",
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                                .background(rowBackground)
                                .draggable(
                                    state = rememberDraggableState { delta ->
                                        if (delta < 0f && openedSwipeId != null && openedSwipeId != task.id) {
                                            openedSwipeId = null
                                        }
                                        val next = (offsetX.value + delta).coerceIn(-rowRevealWidthPx, 0f)
                                        swipeScope.launch { offsetX.snapTo(next) }
                                    },
                                    orientation = Orientation.Horizontal,
                                    enabled = !selectionMode && !busy,
                                    onDragStopped = { velocity ->
                                        val shouldOpen = velocity < -300f ||
                                            (velocity <= 300f && offsetX.value <= -rowRevealWidthPx * 0.4f)
                                        openedSwipeId = if (shouldOpen) task.id else null
                                        val targetX = if (shouldOpen) -rowRevealWidthPx else 0f
                                        swipeScope.launch {
                                            offsetX.animateTo(
                                                targetX,
                                                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                            )
                                        }
                                    },
                                )
                                .then(
                                    if (onLongPressDraft != null) {
                                        Modifier.combinedClickable(
                                            interactionSource = interactionSource,
                                            indication = LocalIndication.current,
                                            onClick = onRowClick,
                                            onLongClick = {
                                                openedSwipeId = null
                                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                onLongPressDraft(task.id)
                                            },
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .then(
                                    if (selectionMode) {
                                        Modifier.semantics {
                                            selected = isSelected
                                            stateDescription = if (isSelected) "已选中" else "未选中"
                                        }
                                    } else if (!busy) {
                                        Modifier.semantics {
                                            customActions = buildList {
                                                if (showResolveSame) {
                                                    add(
                                                        CustomAccessibilityAction("是同一笔（绑定单号并跳过）") {
                                                            openedSwipeId = null
                                                            onResolveSameDraft.invoke(task)
                                                            true
                                                        },
                                                    )
                                                }
                                                add(
                                                    CustomAccessibilityAction("忽略草稿") {
                                                        openedSwipeId = null
                                                        pendingDismiss = task
                                                        true
                                                    },
                                                )
                                            }
                                        }
                                    } else {
                                        Modifier
                                    },
                                )
                                .testTag("草稿条目-${task.id}")
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clipToBounds(),
                            ) {
                                if (!selectionMode && offsetX.value < -1f) {
                                    Row(
                                        modifier = Modifier.matchParentSize(),
                                        horizontalArrangement = Arrangement.End,
                                    ) {
                                        if (showResolveSame) {
                                            Box(
                                                modifier = Modifier
                                                    .width(revealWidthDp)
                                                    .fillMaxHeight()
                                                    .background(MiuixTheme.colorScheme.primary)
                                                    .clickable(enabled = !busy) {
                                                        openedSwipeId = null
                                                        onResolveSameDraft.invoke(task)
                                                    }
                                                    .semantics { role = Role.Button }
                                                    .testTag("是同一笔-${task.id}"),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = "是同一笔",
                                                    style = MiuixTheme.textStyles.body2,
                                                    fontWeight = FontWeight.Medium,
                                                    color = MiuixTheme.colorScheme.onPrimary,
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .width(revealWidthDp)
                                                .fillMaxHeight()
                                                .background(MiuixTheme.colorScheme.error)
                                                .clickable(enabled = !busy) {
                                                    openedSwipeId = null
                                                    pendingDismiss = task
                                                }
                                                .semantics { role = Role.Button }
                                                .testTag("忽略草稿-${task.id}"),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = "忽略",
                                                style = MiuixTheme.textStyles.body2,
                                                fontWeight = FontWeight.Medium,
                                                color = MiuixTheme.colorScheme.onError,
                                            )
                                        }
                                    }
                                }
                                BasicComponent(
                                    insideMargin = CountUiDefaults.RowPadding,
                                    modifier = rowModifier,
                                    startAction = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            AnimatedVisibility(
                                                visible = selectionMode,
                                                enter = CountMotion.CheckboxEnter,
                                                exit = CountMotion.CheckboxExit,
                                            ) {
                                                Checkbox(
                                                    state = ToggleableState(isSelected),
                                                    onClick = onRowClick,
                                                    modifier = Modifier.testTag("选中草稿-${task.id}"),
                                                )
                                            }
                                            BadgeTile(iconKey, txType)
                                        }
                                    },
                                    onClick = if (onLongPressDraft == null) onRowClick else null,
                                    interactionSource = if (onLongPressDraft == null) null else interactionSource,
                                    endActions = if (selectionMode) null else ({ FormChoiceChevron() }),
                                ) {
                                    AdaptiveValueRow(
                                        labelPolicy = ValueRowLabel.Ellipsize,
                                        label = {
                                            Text(
                                                text = titleText,
                                                style = MiuixTheme.textStyles.headline1,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        value = {
                                            Text(
                                                text = amountLabel,
                                                style = MiuixTheme.textStyles.main,
                                                color = amountColor,
                                                textAlign = TextAlign.End,
                                            )
                                        },
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.ListSpacing),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "$timeText · $shortSource",
                                            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                                            color = summaryColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TailPreservingAccountText(
                                            text = accountDisplay.first,
                                            accountType = accountDisplay.third,
                                            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.sp),
                                            color = if (accountDisplay.second) errorColor else summaryColor,
                                            modifier = Modifier.widthIn(max = 108.dp),
                                            textAlign = TextAlign.End,
                                            maxLines = 1,
                                        )
                                    }
                                    if (hasAdvisory) {
                                        StatusHintPill("疑似重复 · 待核对")
                                    }
                                    if (extraFlagsAnnotated != null) {
                                        Text(
                                            text = extraFlagsAnnotated,
                                            style = MiuixTheme.textStyles.footnote1,
                                            color = summaryColor,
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

    val target = pendingDismiss
    CountGlassDialog(
        show = target != null,
        title = "忽略自动记账草稿",
        summary = "忽略后不会入账。再次打开这笔交易的详情时，仍可重新识别。",
        onDismissRequest = { pendingDismiss = null },
    ) {
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            CountDialogButton(
                text = "取消",
                onClick = { pendingDismiss = null },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(20.dp))
            CountDialogButton(
                text = "确认忽略",
                onClick = {
                    val toDismiss = pendingDismiss
                    pendingDismiss = null
                    if (toDismiss != null) onDismissDraft(toDismiss)
                },
                enabled = !busy,
                role = GlassDialogButtonRole.Destructive,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
