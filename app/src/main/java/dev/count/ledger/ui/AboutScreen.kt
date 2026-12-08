package dev.count.ledger.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import dev.count.ledger.BuildConfig
import dev.count.ledger.R
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val COUNT_REPO_URL = "https://github.com/juzipaome/Count"
private const val COUNT_LICENSE_URL = "https://github.com/juzipaome/Count/blob/main/LICENSE"

@Composable
internal fun AboutScreen(
    onBack: () -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val appName = stringResource(R.string.app_name)
    val versionName = BuildConfig.VERSION_NAME
    val listState = rememberLazyListState()
    var showLicensesSheet by remember { mutableStateOf(false) }
    var showPrivacySheet by remember { mutableStateOf(false) }

    val fadeStartPx = with(density) { 56.dp.toPx() }
    val fadeRangePx = with(density) { 48.dp.toPx() }
    val titleAlpha by remember(fadeStartPx, fadeRangePx) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) {
                1f
            } else {
                ((listState.firstVisibleItemScrollOffset - fadeStartPx) / fadeRangePx).coerceIn(0f, 1f)
            }
        }
    }

    val launcherBitmap = remember(context) {
        runCatching {
            ContextCompat.getDrawable(context, R.mipmap.ic_launcher)
                ?.toBitmap(256, 256)
                ?.asImageBitmap()
        }.getOrNull()
    }

    val copyBuildSummary = {
        val summary = buildString {
            append(appName)
            append(" ").append(versionName)
            append(" (").append(BuildConfig.VERSION_CODE).append(")")
            append(" · Room Schema 10")
            append(" · ").append(BuildConfig.SOURCE_REVISION)
            append(" · ").append(BuildConfig.BUILD_TIME)
        }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Count 版本信息", summary))
        onShowMessage("已复制版本与构建信息")
    }

    val openExternalUrl: (String) -> Unit = { url ->
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure {
            onShowMessage("未找到可打开链接的浏览器")
        }
    }

    SecondaryPage(
        title = "关于",
        onBack = onBack,
        titleAlpha = { titleAlpha },
    ) {
        val pagePadding = LocalCountPagePadding.current
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("关于页面列表"),
            contentPadding = PaddingValues(
                top = pagePadding.calculateTopPadding() + 8.dp,
                bottom = pagePadding.calculateBottomPadding() + 24.dp,
            ),
        ) {
            item(key = "hero") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CountUiDefaults.PagePadding, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (launcherBitmap != null) {
                        val iconShape = RoundedCornerShape(22.dp)
                        Box(
                            modifier = Modifier
                                .size(88.dp)
                                .clip(iconShape)
                                .border(
                                    width = 0.75.dp,
                                    color = MiuixTheme.colorScheme.outline.copy(alpha = 0.14f),
                                    shape = iconShape,
                                ),
                        ) {
                            Image(
                                bitmap = launcherBitmap,
                                contentDescription = appName,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        // Scale adaptive icon canvas slightly so the 66dp safe-zone foreground fills cleanly.
                                        scaleX = 1.32f
                                        scaleY = 1.32f
                                    },
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                    Text(
                        text = appName,
                        style = MiuixTheme.textStyles.title2,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "纯离线个人记账 · v$versionName",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            item(key = "version_header") {
                SmallTitle("版本与构建")
            }
            item(key = "version_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CountUiDefaults.PagePadding),
                    insideMargin = PaddingValues(0.dp),
                ) {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "应用版本",
                        summary = "$versionName (${BuildConfig.VERSION_CODE})",
                        onClick = copyBuildSummary,
                    )
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "数据库结构",
                        summary = "Room Schema 10",
                        onClick = copyBuildSummary,
                    )
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "构建信息",
                        summary = "${BuildConfig.SOURCE_REVISION} · ${BuildConfig.BUILD_TIME}",
                        onClick = copyBuildSummary,
                    )
                }
            }

            item(key = "project_header") {
                SmallTitle("项目与开源")
            }
            item(key = "project_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CountUiDefaults.PagePadding),
                    insideMargin = PaddingValues(0.dp),
                ) {
                    ArrowPreference(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "开源仓库",
                        summary = "github.com/juzipaome/Count",
                        onClick = { openExternalUrl(COUNT_REPO_URL) },
                    )
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    ArrowPreference(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "开源协议",
                        summary = "Apache License 2.0",
                        onClick = { openExternalUrl(COUNT_LICENSE_URL) },
                    )
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    ArrowPreference(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "开源组件与致谢",
                        summary = "Miuix · Phosphor Icons · Lawnicons 等",
                        onClick = { showLicensesSheet = true },
                    )
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    ArrowPreference(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "隐私与离线边界",
                        summary = "零联网 · 无 INTERNET 与通知监听权限",
                        onClick = { showPrivacySheet = true },
                    )
                }
            }
        }
    }

    CountGlassBottomSheet(
        show = showLicensesSheet,
        title = "开源组件与致谢",
        onDismissRequest = { showLicensesSheet = false },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CountUiDefaults.PagePadding)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "Miuix 0.9.5-rc04",
                    summary = "HyperOS 风格 Compose UI 与 Glass 组件库 · Apache-2.0",
                    onClick = { openExternalUrl("https://github.com/compose-miuix-ui/miuix") },
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "Phosphor Icons",
                    summary = "内置分类与通用线框矢量图标 · MIT",
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "Lawnicons / Simple Icons / bank-logos",
                    summary = "内置品牌与银行单色矢量图标 · Apache-2.0 / CC0-1.0 / MIT",
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "AndroidX Room / Jetpack Compose / Kotlinx",
                    summary = "本地数据库、UI 框架与序列化基础库 · Apache-2.0",
                )
            }
        }
    }

    CountGlassBottomSheet(
        show = showPrivacySheet,
        title = "隐私与离线边界",
        onDismissRequest = { showPrivacySheet = false },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CountUiDefaults.PagePadding)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "严禁申请网络与通知监听权限",
                    summary = "安装包不包含 INTERNET 与 NotificationListenerService 权限，无法向任何服务器发送账本或行为数据。",
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "全量数据留存本机",
                    summary = "账单、账户、预算、记忆规则与自动化草稿均保存在本地 Room 数据库，支持 AES-256-GCM 本地加密备份。",
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "受限无障碍本地识别",
                    summary = "仅在您主动开启对应平台后，于支付结果或单笔账单页本地解析生成草稿，不采集聊天、首页或浏览记录。",
                )
            }
        }
    }
}
