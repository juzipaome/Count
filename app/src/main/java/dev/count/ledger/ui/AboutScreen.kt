@file:OptIn(ExperimentalScrollBarApi::class)

package dev.count.ledger.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import dev.count.ledger.BuildConfig
import dev.count.ledger.R
import dev.count.ledger.data.LedgerDatabase
import dev.count.ledger.ui.effect.BgEffectBackground
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.interfaces.ExperimentalScrollBarApi
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private const val COUNT_REPO_URL = "https://github.com/juzipaome/Count"
private const val COUNT_LICENSE_URL = "https://github.com/juzipaome/Count/blob/main/LICENSE"

@Composable
internal fun AboutScreen(
    onBack: () -> Unit,
    onOpenLicenses: () -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val appName = stringResource(R.string.app_name)
    val versionName = BuildConfig.VERSION_NAME
    val listState = rememberLazyListState()
    var showPrivacySheet by remember { mutableStateOf(false) }

    var logoHeightPx by remember { mutableIntStateOf(0) }

    val scrollProgress by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) {
                1f
            } else {
                val spacer = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "logoSpacer" }
                if (spacer != null && spacer.size > 0) {
                    (listState.firstVisibleItemScrollOffset.toFloat() / spacer.size).coerceIn(0f, 1f)
                } else {
                    0f
                }
            }
        }
    }
    val showTitle by remember { derivedStateOf { scrollProgress >= 0.45f } }
    val titleAlpha by animateFloatAsState(
        targetValue = if (showTitle) 1f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "AboutTitleAlpha",
    )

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
            append(" · Room Schema ${LedgerDatabase.CURRENT_SCHEMA_VERSION}")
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

    val topBarScrollBehavior = MiuixScrollBehavior()
    val topBarBackdrop = rememberCountBackdrop()
    val shaderSupported = remember {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && isRuntimeShaderSupported()
    }
    val contentUnderTopBar by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val collapsed by remember { derivedStateOf { contentUnderTopBar && scrollProgress == 1f } }
    val blurActive by remember(shaderSupported) { derivedStateOf { shaderSupported && contentUnderTopBar && scrollProgress == 1f } }

    Scaffold(
        modifier = Modifier.nestedScroll(topBarScrollBehavior.nestedScrollConnection),
        containerColor = MiuixTheme.colorScheme.surface,
        topBar = {
            GlassTopAppBar(
                title = "关于",
                isContentScrolled = contentUnderTopBar,
                expandable = false,
                backdrop = topBarBackdrop,
                progressiveBlur = blurActive,
                scrollBehavior = topBarScrollBehavior,
                titleAlpha = { titleAlpha },
                backgroundAlpha = { if (collapsed) 1f else 0f },
                modifier = Modifier.testTag("二级页面顶栏").semantics { isTraversalGroup = true },
                navigationIcon = {
                    CountGlassIconButton(onClick = onBack) {
                        Icon(
                            MiuixIcons.Symbol.Back.toImageVector(),
                            contentDescription = "返回",
                            modifier = Modifier.size(28.dp).mirrorInRtl(),
                        )
                    }
                },
            )
        },
    ) { pagePadding ->
        val topInsetPx = with(density) { pagePadding.calculateTopPadding().roundToPx() }
        val spacerExtraPx = with(density) { 126.dp.roundToPx() }
        val bgBackdrop = if (shaderSupported) rememberLayerBackdrop() else null
        val isInDark = LocalCountDarkTheme.current
        val logoBlend = remember(isInDark) {
            if (isInDark) {
                listOf(
                    BlendColorEntry(Color(0xe6a1a1a1), BlurBlendMode.ColorDodge),
                    BlendColorEntry(Color(0x4de6e6e6), BlurBlendMode.LinearLight),
                    BlendColorEntry(Color(0xff1af500), BlurBlendMode.Lab),
                )
            } else {
                listOf(
                    BlendColorEntry(Color(0xcc4a4a4a), BlurBlendMode.ColorBurn),
                    BlendColorEntry(Color(0xff4f4f4f), BlurBlendMode.LinearLight),
                    BlendColorEntry(Color(0xff1af200), BlurBlendMode.Lab),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .recordCountBackdrop(topBarBackdrop)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .consumeWindowInsets(PaddingValues(top = pagePadding.calculateTopPadding()))
                .clipToBounds(),
        ) {
            // Adapted from Miuix v0.9.5-rc04 example/shared/src/commonMain/kotlin/AboutPage.kt.
            BgEffectBackground(
                dynamicBackground = shaderSupported,
                isOs3Effect = true,
                isFullSize = true,
                modifier = Modifier.fillMaxSize(),
                bgModifier = if (bgBackdrop != null) Modifier.layerBackdrop(bgBackdrop) else Modifier,
                alpha = { 1f - scrollProgress },
            ) {
                Layout(
                    modifier = Modifier.fillMaxSize(),
                    content = {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = CountUiDefaults.PagePadding,
                                    top = pagePadding.calculateTopPadding() + 92.dp,
                                    end = CountUiDefaults.PagePadding,
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (launcherBitmap != null) {
                                val iconShape = RoundedCornerShape(22.dp)
                                Box(
                                    modifier = Modifier
                                        .size(88.dp)
                                        .graphicsLayer {
                                            val iconProgress = ((scrollProgress - 0.35f) / 0.15f).coerceIn(0f, 1f)
                                            alpha = 1f - iconProgress
                                            scaleX = 1f - (iconProgress * 0.05f)
                                            scaleY = 1f - (iconProgress * 0.05f)
                                        }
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
                            }
                            Text(
                                text = appName,
                                color = MiuixTheme.colorScheme.onBackground,
                                fontWeight = FontWeight.Bold,
                                fontSize = 35.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .padding(top = 12.dp, bottom = 5.dp)
                                    .graphicsLayer {
                                        val titleProgress = ((scrollProgress - 0.20f) / 0.15f).coerceIn(0f, 1f)
                                        alpha = 1f - titleProgress
                                        scaleX = 1f - (titleProgress * 0.05f)
                                        scaleY = 1f - (titleProgress * 0.05f)
                                    }
                                    .then(
                                        if (bgBackdrop != null) {
                                            Modifier.textureBlur(
                                                backdrop = bgBackdrop,
                                                shape = RoundedCornerShape(16.dp),
                                                blurRadius = 100f,
                                                noiseCoefficient = BlurDefaults.NoiseCoefficient,
                                                colors = BlurDefaults.blurColors(blendColors = logoBlend),
                                                contentBlendMode = BlendMode.DstIn,
                                            )
                                        } else {
                                            Modifier
                                        },
                                    ),
                            )
                            Text(
                                text = "纯离线个人记账 · v$versionName",
                                fontSize = 14.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        val subProgress = ((scrollProgress - 0.05f) / 0.15f).coerceIn(0f, 1f)
                                        alpha = 1f - subProgress
                                        scaleX = 1f - (subProgress * 0.05f)
                                        scaleY = 1f - (subProgress * 0.05f)
                                    },
                            )
                        }

                        Box(modifier = Modifier.fillMaxSize()) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .scrollEndHaptic()
                                    .overScrollVertical(onOffsetChanged = { topBarScrollBehavior.state.overscrollOffset = it })
                                    .testTag("关于页面列表"),
                                overscrollEffect = null,
                                contentPadding = PaddingValues(top = pagePadding.calculateTopPadding()),
                            ) {
                                item(key = "logoSpacer") {
                                    Spacer(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(with(density) { (logoHeightPx - topInsetPx + spacerExtraPx).coerceAtLeast(0).toDp() }),
                                    )
                                }

                                item(key = "about_cards") {
                                    Box {
                                        Spacer(Modifier.fillParentMaxHeight())
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(bottom = pagePadding.calculateBottomPadding() + 12.dp),
                                        ) {
                                            GlassCard(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = CountUiDefaults.PagePadding),
                                            ) {
                                                BasicComponent(
                                                    insideMargin = CountUiDefaults.RowPadding,
                                                    title = "应用版本",
                                                    summary = "$versionName (${BuildConfig.VERSION_CODE})",
                                                    onClick = copyBuildSummary,
                                                )
                                                BasicComponent(
                                                    insideMargin = CountUiDefaults.RowPadding,
                                                    title = "数据库结构",
                                                    summary = "Room Schema ${LedgerDatabase.CURRENT_SCHEMA_VERSION}",
                                                    onClick = copyBuildSummary,
                                                )
                                                BasicComponent(
                                                    insideMargin = CountUiDefaults.RowPadding,
                                                    title = "构建信息",
                                                    summary = "${BuildConfig.SOURCE_REVISION} · ${BuildConfig.BUILD_TIME}",
                                                    onClick = copyBuildSummary,
                                                )
                                            }

                                            GlassCard(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = CountUiDefaults.PagePadding)
                                                    .padding(top = 12.dp),
                                            ) {
                                                ArrowPreference(
                                                    insideMargin = CountUiDefaults.RowPadding,
                                                    title = "开源仓库",
                                                    summary = "github.com/juzipaome/Count",
                                                    onClick = { openExternalUrl(COUNT_REPO_URL) },
                                                )
                                                ArrowPreference(
                                                    insideMargin = CountUiDefaults.RowPadding,
                                                    title = "开源协议",
                                                    summary = "Apache License 2.0",
                                                    onClick = { openExternalUrl(COUNT_LICENSE_URL) },
                                                )
                                                ArrowPreference(
                                                    insideMargin = CountUiDefaults.RowPadding,
                                                    title = "开源组件与致谢",
                                                    summary = "Miuix · Phosphor Icons · Lawnicons 等",
                                                    modifier = Modifier.navTransitionSource(
                                                        route = CountRoute.Licenses,
                                                        containerColor = MiuixTheme.colorScheme.surfaceContainer,
                                                        sourceKey = "licenses",
                                                    ),
                                                    onClick = onOpenLicenses,
                                                )
                                                ArrowPreference(
                                                    insideMargin = CountUiDefaults.RowPadding,
                                                    title = "隐私与离线边界",
                                                    summary = "离线优先 · 无通知监听，联网功能为可选 AI 和 WebDAV 云备份",
                                                    onClick = { showPrivacySheet = true },
                                                )
                                            }
                                            Spacer(modifier = Modifier.height(12.dp))
                                        }
                                    }
                                }
                            }
                            VerticalScrollBar(
                                adapter = rememberScrollBarAdapter(listState),
                                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                                trackPadding = pagePadding,
                                topAppBarScrollBehavior = topBarScrollBehavior,
                            )
                        }
                    },
                ) { measurables, constraints ->
                    val relaxed = constraints.copy(minWidth = 0, minHeight = 0)
                    val logoPlaceable = measurables[0].measure(relaxed)
                    if (logoHeightPx != logoPlaceable.height) {
                        logoHeightPx = logoPlaceable.height
                    }
                    val listPlaceable = measurables[1].measure(relaxed)
                    val width = constraints.constrainWidth(maxOf(logoPlaceable.width, listPlaceable.width))
                    val height = constraints.constrainHeight(maxOf(logoPlaceable.height, listPlaceable.height))
                    layout(width, height) {
                        logoPlaceable.placeRelative(0, 0)
                        listPlaceable.placeRelative(0, 0)
                    }
                }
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
                    title = "离线优先 · 禁用通知监听",
                    summary = "日常记账、识别和本地备份均在本机完成，不读取系统通知。AI 和 WebDAV 云备份默认关闭。AI 仅连接您配置的 HTTPS 服务。配置 WebDAV 后，打开云备份页会读取远端目录，手动备份或启用自动上传后会向该服务器发送备份文件。公网要求 HTTPS，局域网和 Tailscale 私网可使用 HTTP。",
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "本地存储与备份加密",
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

@Composable
internal fun LicensesScreen(
    onBack: () -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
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
        title = "开源组件与致谢",
        onBack = onBack,
    ) {
        val pagePadding = LocalCountPagePadding.current
        val contentPadding = PaddingValues(
            top = pagePadding.calculateTopPadding() + 12.dp,
            bottom = pagePadding.calculateBottomPadding() + 24.dp,
        )
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState.trackPageScroll(),
                modifier = Modifier
                    .fillMaxSize()
                    .scrollEndHaptic()
                    .overScrollVertical(onOffsetChanged = LocalCountOverscroll.current)
                    .testTag("开源组件列表"),
                overscrollEffect = null,
                contentPadding = contentPadding,
            ) {
                item(key = "licenses_card") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = CountUiDefaults.PagePadding),
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        ArrowPreference(
                            insideMargin = CountUiDefaults.RowPadding,
                            title = "Miuix ${BuildConfig.MIUIX_VERSION}",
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
            VerticalScrollBar(
                adapter = rememberScrollBarAdapter(listState),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                trackPadding = contentPadding,
            )
        }
    }
}
