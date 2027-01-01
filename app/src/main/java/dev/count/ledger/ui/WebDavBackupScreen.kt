package dev.count.ledger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.count.ledger.LedgerApplication
import dev.count.ledger.backup.BackupInspection
import dev.count.ledger.backup.BackupInvalidPasswordException
import dev.count.ledger.backup.WebDavConfig
import dev.count.ledger.backup.WebDavPreset
import dev.count.ledger.backup.WebDavRemoteFile
import dev.count.ledger.backup.WebDavUrlPolicy
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

// SettingsPage.kt and GlassPage.kt, Miuix v0.9.5-rc06 (Apache-2.0), provide the preference, sheet and dialog patterns.
@Composable
internal fun WebDavBackupScreen(
    onBack: () -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as LedgerApplication }
    val prefs = remember(app) { app.webDavLocalPrefs }
    val webDavManager = remember(app) { app.webDavBackupManager }
    val config by prefs.config.collectAsState()
    val scope = rememberCoroutineScope()

    var busyLabel by remember { mutableStateOf<String?>(null) }
    val working = busyLabel != null

    var showConfigSheet by rememberSaveable { mutableStateOf(false) }
    var configSheetSession by rememberSaveable { mutableIntStateOf(0) }
    var showEncryptDialog by rememberSaveable { mutableStateOf(false) }
    val encryptPassword = remember { TextFieldState() }
    val encryptPasswordConfirm = remember { TextFieldState() }
    var encryptDialogError by rememberSaveable { mutableStateOf<String?>(null) }

    var confirmAuto by remember(config.configRevision) { mutableStateOf(false) }
    var confirmDisableEncryption by remember(config.configRevision) { mutableStateOf(false) }
    var showPlaintextConfirmDialog by rememberSaveable { mutableStateOf(false) }
    var showClearConfigDialog by rememberSaveable { mutableStateOf(false) }

    val revision = config.configRevision
    var remoteFiles by remember(revision) { mutableStateOf<List<WebDavRemoteFile>>(emptyList()) }
    var remoteListLoaded by remember(revision) { mutableStateOf(false) }
    var remoteListLoading by remember(revision) { mutableStateOf(false) }
    var remoteListError by remember(revision) { mutableStateOf<String?>(null) }
    var refreshJob by remember { mutableStateOf<Job?>(null) }
    var refreshSeq by remember { mutableIntStateOf(0) }

    var pendingDeleteFile by remember(revision) { mutableStateOf<WebDavRemoteFile?>(null) }
    var pendingRestore by remember { mutableStateOf<BackupInspection?>(null) }
    val restorePassword = remember { TextFieldState() }
    var restoreDialogError by remember { mutableStateOf<String?>(null) }
    var restoreHandoffActive by remember { mutableStateOf(false) }
    val uiAttached = remember { AtomicBoolean(true) }

    DisposableEffect(Unit) {
        uiAttached.set(true)
        onDispose {
            uiAttached.set(false)
            if (!restoreHandoffActive) {
                pendingRestore?.cleanup()
            }
        }
    }

    fun dismissPendingRestore() {
        val current = pendingRestore
        pendingRestore = null
        restorePassword.clearAndForget()
        restoreDialogError = null
        if (!restoreHandoffActive) {
            current?.cleanup()
        }
    }

    fun runTask(label: String, work: suspend () -> Unit) {
        if (busyLabel != null) return
        busyLabel = label
        scope.launch {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onShowMessage(error.message ?: "操作失败，请重试")
            } finally {
                busyLabel = null
            }
        }
    }

    fun cancelRemoteRefresh() {
        refreshJob?.cancel()
        refreshJob = null
        refreshSeq++
        remoteListLoading = false
    }

    fun refreshRemoteList(showToastOnError: Boolean = false) {
        val current = prefs.currentConfig()
        if (!current.isConfigured) {
            cancelRemoteRefresh()
            remoteFiles = emptyList()
            remoteListLoaded = false
            remoteListError = null
            return
        }
        refreshJob?.cancel()
        remoteFiles = emptyList()
        pendingDeleteFile = null
        val seq = ++refreshSeq
        remoteListLoading = true
        remoteListError = null
        refreshJob = scope.launch {
            try {
                val files = webDavManager.listRemoteBackups(revision)
                if (uiAttached.get() && refreshSeq == seq && prefs.currentConfig().configRevision == revision) {
                    remoteFiles = files
                    remoteListLoaded = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val msg = error.message ?: "读取远端备份列表失败"
                if (uiAttached.get() && refreshSeq == seq && prefs.currentConfig().configRevision == revision) {
                    remoteListError = msg
                    remoteListLoaded = true
                    if (showToastOnError) {
                        onShowMessage(msg)
                    }
                }
            } finally {
                if (uiAttached.get() && refreshSeq == seq) {
                    remoteListLoading = false
                    refreshJob = null
                }
            }
        }
    }

    LaunchedEffect(revision) {
        if (config.isConfigured) {
            refreshRemoteList(showToastOnError = false)
        } else {
            cancelRemoteRefresh()
            remoteFiles = emptyList()
            remoteListLoaded = false
            remoteListError = null
        }
    }

    fun updateAuto(nextEnabled: Boolean, confirmPlaintext: Boolean = false) {
        confirmAuto = false
        runTask("正在更新 WebDAV 自动备份设置…") {
            withContext(Dispatchers.IO) {
                prefs.setAutoEnabled(nextEnabled, confirmPlaintext)
            }
            if (nextEnabled) {
                app.triggerAutoBackupOnAppOpenIfNeeded()
                onShowMessage("已开启 WebDAV 每日自动上传（账本无变动或空库时自动跳过）")
            } else {
                onShowMessage("已关闭 WebDAV 自动上传")
            }
        }
    }

    fun disableEncryption(keepPlaintextAuto: Boolean = false) {
        confirmDisableEncryption = false
        runTask("正在关闭 WebDAV 备份加密…") {
            withContext(Dispatchers.IO) { prefs.disableEncryption(keepPlaintextAuto) }
            onShowMessage(if (keepPlaintextAuto) "已关闭加密，自动上传将使用未加密 ZIP" else "WebDAV 加密和自动上传均已关闭")
        }
    }

    fun executeManualUpload() {
        runTask("正在打包并上传备份到 WebDAV…") {
            val result = webDavManager.runManualBackup()
            val encHint = if (result.encrypted) "AES-256 加密" else "未加密"
            onShowMessage("已上传至 WebDAV（$encHint，${formatBackupBytes(result.metadata.sizeBytes)}）")
            refreshRemoteList(showToastOnError = false)
        }
    }

    fun executeTestConnection() {
        runTask("正在测试 WebDAV 连接…") {
            val current = prefs.currentConfig()
            val result = webDavManager.testConnection(
                rawServerUrl = current.serverUrl,
                rawRemoteDir = current.remoteDir,
                username = current.username,
                passwordInput = null,
                useStoredPasswordIfBlank = true,
                createMissingDir = true,
            )
            val dirHint = if (result.directoryCreated) "已自动创建目录，" else ""
            onShowMessage("连接成功（${dirHint}远端共有 ${result.remoteBackupCount} 份备份）")
            refreshRemoteList(showToastOnError = false)
        }
    }

    val rowPadding = CountUiDefaults.RowPadding
    val retentionLabels = remember {
        WebDavConfig.RETENTION_OPTIONS.map { count ->
            if (count == WebDavConfig.KEEP_UNLIMITED) "不自动清理" else "保留最近 $count 份"
        }
    }
    val selectedRetentionIndex = remember(config.keepCount) {
        WebDavConfig.RETENTION_OPTIONS.indexOf(config.keepCount).coerceAtLeast(0)
    }

    SecondaryPage(
        title = "WebDAV 云备份",
        onBack = onBack,
        actions = {
            if (config.isConfigured) {
                CountGlassMenu(
                    enabled = !working,
                    entry = DropdownEntry(
                        items = listOf(
                            DropdownItem(
                                text = "测试连接",
                                onClick = { executeTestConnection() },
                            ),
                            DropdownItem(
                                text = "清除连接配置",
                                onClick = { showClearConfigDialog = true },
                            ),
                        ),
                    ),
                ) {
                    Icon(
                        MiuixIcons.Symbol.More.toImageVector(),
                        contentDescription = "更多 WebDAV 操作",
                        modifier = Modifier.size(CountUiDefaults.GlassActionGlyphSize),
                    )
                }
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .scrollEndHaptic()
                .overScrollVertical(onOffsetChanged = LocalCountOverscroll.current)
                .verticalScroll(rememberScrollState().trackPageScroll(), overscrollEffect = null)
                .padding(secondaryContentPadding()),
        ) {
            if (working) {
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(rowPadding),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(busyLabel ?: "正在处理…", style = MiuixTheme.textStyles.body2)
                    }
                }
                Spacer(Modifier.height(CountUiDefaults.SectionSpacing))
            }

            SectionTitle("服务器连接")
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                ArrowPreference(
                    title = "服务器配置",
                    summary = buildWebDavServerSummary(config),
                    enabled = !working,
                    insideMargin = rowPadding,
                    modifier = Modifier.testTag("操作-WebDAV服务器配置"),
                    onClick = {
                        configSheetSession++
                        showConfigSheet = true
                    },
                )
                if (config.isConfigured) {
                    HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                    BasicComponent(
                        insideMargin = rowPadding,
                        title = "立即备份到 WebDAV",
                        summary = if (config.encryptEnabled) {
                            "AES-256-GCM 加密 ZIP"
                        } else {
                            "未加密 ZIP，上传前确认"
                        },
                        enabled = !working,
                        modifier = Modifier.testTag("操作-立即备份到WebDAV"),
                        endActions = {
                            Icon(
                                MiuixIcons.Symbol.ChevronForward.toImageVector(),
                                contentDescription = null,
                                modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                            )
                        },
                        onClick = {
                            if (config.encryptEnabled) {
                                executeManualUpload()
                            } else {
                                showPlaintextConfirmDialog = true
                            }
                        },
                    )
                }
            }

            Spacer(Modifier.height(CountUiDefaults.SectionSpacing))
            SectionTitle("自动备份与加密")
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                SwitchPreference(
                    title = "打开应用时自动上传",
                    summary = buildWebDavAutoSummary(config),
                    checked = config.autoEnabled,
                    enabled = config.isConfigured && !working,
                    insideMargin = rowPadding,
                    modifier = Modifier
                        .testTag("开关-WebDAV自动备份")
                        .semantics { stateDescription = if (config.autoEnabled) "已开启" else "未开启" },
                    onCheckedChange = { nextEnabled ->
                        if (nextEnabled && !config.encryptEnabled) confirmAuto = true
                        else updateAuto(nextEnabled)
                    },
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                SwitchPreference(
                    title = "仅在 WLAN 下自动备份",
                    summary = "移动网络自动跳过",
                    checked = config.wifiOnly,
                    enabled = config.isConfigured && !working,
                    insideMargin = rowPadding,
                    modifier = Modifier
                        .testTag("开关-WebDAV仅WLAN")
                        .semantics { stateDescription = if (config.wifiOnly) "已开启" else "未开启" },
                    onCheckedChange = { wifiOnly ->
                        runTask("正在更新网络策略…") {
                            withContext(Dispatchers.IO) {
                                prefs.setWifiOnly(wifiOnly)
                            }
                        }
                    },
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                BasicComponent(
                    insideMargin = rowPadding,
                    title = "WebDAV 备份加密",
                    summary = when {
                        config.encryptEnabled && config.hasEncryptionPassphrase -> "AES-256-GCM · 点按改密码"
                        config.encryptEnabled -> "密码不可用，请重新设置密码"
                        else -> "未加密 ZIP（建议开启）"
                    },
                    enabled = !working,
                    endActions = {
                        Switch(
                            checked = config.encryptEnabled,
                            enabled = !working,
                            onCheckedChange = { checked ->
                                if (checked) {
                                    encryptPassword.clearAndForget()
                                    encryptPasswordConfirm.clearAndForget()
                                    encryptDialogError = null
                                    showEncryptDialog = true
                                } else {
                                    if (config.autoEnabled) confirmDisableEncryption = true
                                    else disableEncryption()
                                }
                            },
                            modifier = Modifier
                                .testTag("开关-WebDAV备份加密")
                                .semantics { stateDescription = if (config.encryptEnabled) "已开启" else "未开启" },
                        )
                    },
                    onClick = {
                        encryptPassword.clearAndForget()
                        encryptPasswordConfirm.clearAndForget()
                        encryptDialogError = null
                        showEncryptDialog = true
                    },
                )
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                GlassDropdownPreference(
                    title = "远端保留份数",
                    summary = "仅轮转自动备份",
                    items = retentionLabels,
                    selectedIndex = selectedRetentionIndex,
                    enabled = !working,
                    backdrop = LocalCountBackdrop.current,
                    insideMargin = rowPadding,
                    onSelectedIndexChange = { idx ->
                        val nextKeep = WebDavConfig.RETENTION_OPTIONS.getOrNull(idx) ?: return@GlassDropdownPreference
                        if (nextKeep != config.keepCount) {
                            runTask("正在保存保留份数…") {
                                withContext(Dispatchers.IO) {
                                    prefs.setKeepCount(nextKeep)
                                }
                            }
                        }
                    },
                )
            }

            Spacer(Modifier.height(CountUiDefaults.SectionSpacing))
            SectionTitle("远端备份列表")
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                if (!config.isConfigured) {
                    BasicComponent(
                        insideMargin = rowPadding,
                        title = "尚未配置服务器",
                        summary = "配置连接后可浏览和恢复远端备份",
                    )
                } else {
                    BasicComponent(
                        insideMargin = rowPadding,
                        title = if (remoteListLoading) "正在刷新…" else "刷新远端列表",
                        summary = when {
                            remoteListLoading -> "正在读取远端目录"
                            remoteListError != null -> "读取失败：$remoteListError"
                            remoteListLoaded && remoteFiles.isNotEmpty() -> "共 ${remoteFiles.size} 份 · 点按条目下载并恢复"
                            remoteListLoaded -> "远端暂无备份"
                            else -> "点击获取远端备份文件"
                        },
                        enabled = !working && !remoteListLoading,
                        modifier = Modifier.testTag("操作-刷新WebDAV列表"),
                        endActions = {
                            if (remoteListLoading) {
                                CircularProgressIndicator()
                            } else {
                                Icon(
                                    MiuixIcons.Symbol.ChevronForward.toImageVector(),
                                    contentDescription = null,
                                    modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                                )
                            }
                        },
                        onClick = { refreshRemoteList(showToastOnError = true) },
                    )

                    remoteFiles.forEach { remote ->
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                        BasicComponent(
                            insideMargin = rowPadding,
                            title = buildRemoteFileTitle(remote),
                            summary = "${formatBackupBytes(remote.sizeBytes)} · ${remote.fileName}",
                            enabled = !working,
                            endActions = {
                                IconButton(
                                    enabled = !working,
                                    onClick = { pendingDeleteFile = remote },
                                ) {
                                    Icon(
                                        MiuixIcons.Symbol.Delete.toImageVector(),
                                        contentDescription = "删除远端备份 ${remote.fileName}",
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            },
                            onClick = {
                                runTask("正在下载并校验远端备份…") {
                                    val inspection = webDavManager.downloadAndInspectRemoteBackup(remote.fileName, revision)
                                    if (!uiAttached.get()) {
                                        inspection.cleanup()
                                        return@runTask
                                    }
                                    val previous = pendingRestore
                                    restorePassword.clearAndForget()
                                    restoreDialogError = null
                                    pendingRestore = inspection
                                    previous?.cleanup()
                                }
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    key(configSheetSession) {
        // Keep drafts on the page, outside the transient sheet, so
        // background auto-backup updates to config do not wipe in-progress user input.
        var preset by rememberSaveable {
            mutableStateOf(
                if (config.isConfigured) WebDavPreset.detect(config.serverUrl) else WebDavPreset.Nutstore,
            )
        }
        val serverUrl = rememberDraftText { if (config.isConfigured) config.serverUrl else WebDavPreset.Nutstore.defaultUrl }
        val remoteDir = rememberDraftText { config.remoteDir }
        val username = rememberDraftText { config.username }
        CountGlassBottomSheet(
            show = showConfigSheet,
            title = "配置 WebDAV 服务器",
            onDismissRequest = { if (!working) showConfigSheet = false },
        ) {
            WebDavConnectionForm(
                initial = config,
                preset = preset, setPreset = { preset = it },
                serverUrl = serverUrl, remoteDir = remoteDir, username = username,
                busy = working,
                onTest = { url, dir, user, pwd ->
                    val normalizedPreview = runCatching {
                        WebDavUrlPolicy.validateAndNormalizeServerUrl(url).serverUrl
                    }.getOrNull()
                    webDavManager.testConnection(
                        rawServerUrl = url,
                        rawRemoteDir = dir,
                        username = user,
                        passwordInput = pwd,
                        useStoredPasswordIfBlank = config.hasPassword && normalizedPreview == config.serverUrl,
                        createMissingDir = true,
                    )
                },
                onSave = { url, dir, user, pwd, clearPwd ->
                    runTask("正在保存 WebDAV 配置…") {
                        cancelRemoteRefresh()
                        withContext(Dispatchers.IO) {
                            prefs.saveConnection(
                                rawServerUrl = url,
                                rawRemoteDir = dir,
                                username = user,
                                password = pwd,
                                clearPassword = clearPwd,
                            )
                        }
                        showConfigSheet = false
                        onShowMessage("已保存 WebDAV 服务器配置")
                    }
                },
            )
        }
    }

    CountGlassDialog(
        show = showEncryptDialog,
        title = if (config.encryptEnabled) "修改 WebDAV 备份密码" else "开启 WebDAV 备份加密",
        summary = "密码仅在本机加密保存，不随备份上传。换机从云端恢复时必须输入此密码，请务必妥善记录。",
        onDismissRequest = {
            if (!working) {
                showEncryptDialog = false
                encryptPassword.clearAndForget()
                encryptPasswordConfirm.clearAndForget()
                encryptDialogError = null
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            if (encryptDialogError != null) OnTextChanged(encryptPassword) { encryptDialogError = null }
            CountPasswordField(
                state = encryptPassword,
                label = "WebDAV 备份加密密码",
                modifier = Modifier.fillMaxWidth().testTag("输入-WebDAV加密密码"),
            )
            if (encryptDialogError != null) OnTextChanged(encryptPasswordConfirm) { encryptDialogError = null }
            CountPasswordField(
                state = encryptPasswordConfirm,
                label = "确认加密密码",
                modifier = Modifier.fillMaxWidth().testTag("输入-WebDAV确认加密密码"),
            )
            encryptDialogError?.let {
                Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
            }
            Row(Modifier.fillMaxWidth()) {
                CountDialogButton(
                    text = "取消",
                    enabled = !working,
                    onClick = {
                        showEncryptDialog = false
                        encryptPassword.clearAndForget()
                        encryptPasswordConfirm.clearAndForget()
                        encryptDialogError = null
                    },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(20.dp))
                CountDialogButton(
                    text = "保存密码",
                    enabled = !working,
                    role = GlassDialogButtonRole.Primary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (busyLabel != null) return@CountDialogButton
                        when {
                            encryptPassword.text.isBlank() -> encryptDialogError = "密码不能为空"
                            !encryptPassword.text.contentEquals(encryptPasswordConfirm.text) ->
                                encryptDialogError = "两次输入的密码不一致"
                            else -> {
                                val pwdSnapshot = encryptPassword.text.toString()
                                busyLabel = "正在保存 WebDAV 加密密码…"
                                scope.launch {
                                    val saved = try {
                                        withContext(Dispatchers.IO) {
                                            prefs.enableEncryption(pwdSnapshot)
                                        }
                                        Result.success(Unit)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (err: Exception) {
                                        Result.failure(err)
                                    } finally {
                                        busyLabel = null
                                    }
                                    if (saved.isSuccess) {
                                        showEncryptDialog = false
                                        encryptPassword.clearAndForget()
                                        encryptPasswordConfirm.clearAndForget()
                                        encryptDialogError = null
                                        onShowMessage("已开启 WebDAV 备份加密")
                                    } else {
                                        encryptDialogError = saved.exceptionOrNull()?.message ?: "保存密码失败"
                                    }
                                }
                            }
                        }
                    },
                )
            }
        }
    }

    CountGlassDialog(
        show = confirmAuto,
        title = "自动上传未加密备份？",
        summary = "开启后可能立即上传。服务器上能读取备份文件的人无需密码即可查看账本。建议先设置 WebDAV 备份密码，再开启自动上传。",
        onDismissRequest = { confirmAuto = false },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("去开启加密", {
                confirmAuto = false
                encryptPassword.clearAndForget()
                encryptPasswordConfirm.clearAndForget()
                encryptDialogError = null
                showEncryptDialog = true
            }, Modifier.fillMaxWidth(), role = GlassDialogButtonRole.Primary)
            CountDialogButton("仍然开启未加密自动上传", { updateAuto(true, confirmPlaintext = true) }, Modifier.fillMaxWidth())
            CountDialogButton("取消", { confirmAuto = false }, Modifier.fillMaxWidth())
        }
    }

    CountGlassDialog(
        show = confirmDisableEncryption,
        title = "关闭 WebDAV 备份加密？",
        summary = "自动上传已开启。若保留自动上传，之后上传的账本无需密码即可读取。",
        onDismissRequest = { confirmDisableEncryption = false },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            CountDialogButton("保持加密", { confirmDisableEncryption = false }, Modifier.fillMaxWidth(), role = GlassDialogButtonRole.Primary)
            CountDialogButton("关闭加密并停止自动上传", { disableEncryption() }, Modifier.fillMaxWidth())
            CountDialogButton("关闭加密并保留自动上传", { disableEncryption(keepPlaintextAuto = true) }, Modifier.fillMaxWidth())
        }
    }

    CountGlassDialog(
        show = showPlaintextConfirmDialog,
        title = "上传未加密备份？",
        summary = "当前未开启 WebDAV 备份加密，账本将以未加密 ZIP 上传至远端服务器。建议为云端备份开启密码加密。",
        onDismissRequest = { if (!working) showPlaintextConfirmDialog = false },
    ) {
        Row(Modifier.fillMaxWidth()) {
            CountDialogButton(
                text = "去开启加密",
                enabled = !working,
                onClick = {
                    showPlaintextConfirmDialog = false
                    encryptPassword.clearAndForget()
                    encryptPasswordConfirm.clearAndForget()
                    encryptDialogError = null
                    showEncryptDialog = true
                },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(20.dp))
            CountDialogButton(
                text = "继续上传",
                enabled = !working,
                role = GlassDialogButtonRole.Primary,
                modifier = Modifier.weight(1f),
                onClick = {
                    showPlaintextConfirmDialog = false
                    executeManualUpload()
                },
            )
        }
    }

    CountGlassDialog(
        show = showClearConfigDialog,
        title = "清除 WebDAV 配置",
        summary = "将清除本机保存的 WebDAV 服务器地址、用户名与密码，并关闭自动上传。不会删除远端服务器上的已有备份。",
        onDismissRequest = { if (!working) showClearConfigDialog = false },
    ) {
        Row(Modifier.fillMaxWidth()) {
            CountDialogButton(
                text = "取消",
                enabled = !working,
                onClick = { showClearConfigDialog = false },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(20.dp))
            CountDialogButton(
                text = "清除",
                enabled = !working,
                role = GlassDialogButtonRole.Destructive,
                modifier = Modifier.weight(1f),
                onClick = {
                    showClearConfigDialog = false
                    runTask("正在清除 WebDAV 配置…") {
                        cancelRemoteRefresh()
                        withContext(Dispatchers.IO) {
                            prefs.clearConnection()
                        }
                        remoteFiles = emptyList()
                        remoteListLoaded = false
                        remoteListError = null
                        onShowMessage("已清除 WebDAV 配置")
                    }
                },
            )
        }
    }

    val deleteTarget = pendingDeleteFile
    CountGlassDialog(
        show = deleteTarget != null,
        title = "删除远端备份",
        summary = deleteTarget?.let {
            "确定要从 WebDAV 服务器永久删除以下备份文件吗？\n\n${it.fileName}（${formatBackupBytes(it.sizeBytes)}）"
        },
        onDismissRequest = { if (!working) pendingDeleteFile = null },
    ) {
        Row(Modifier.fillMaxWidth()) {
            CountDialogButton(
                text = "取消",
                enabled = !working,
                onClick = { pendingDeleteFile = null },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(20.dp))
            CountDialogButton(
                text = "确认删除",
                enabled = !working,
                role = GlassDialogButtonRole.Destructive,
                modifier = Modifier.weight(1f),
                onClick = {
                    val file = pendingDeleteFile ?: return@CountDialogButton
                    pendingDeleteFile = null
                    runTask("正在删除远端备份…") {
                        webDavManager.deleteRemoteBackup(file.fileName, revision)
                        onShowMessage("已删除远端备份：${file.fileName}")
                        refreshRemoteList(showToastOnError = false)
                    }
                },
            )
        }
    }

    val confirmTarget = pendingRestore
    CountGlassDialog(
        show = confirmTarget != null,
        title = "从 WebDAV 备份恢复",
        summary = confirmTarget?.let { buildRestoreConfirmSummary(it.manifest) },
        onDismissRequest = {
            if (!working) {
                dismissPendingRestore()
            }
        },
    ) {
        if (confirmTarget != null) {
            Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                if (confirmTarget.manifest.encrypted) {
                    if (restoreDialogError != null) OnTextChanged(restorePassword) { restoreDialogError = null }
                    CountPasswordField(
                        state = restorePassword,
                        label = "输入备份解密密码",
                        modifier = Modifier.fillMaxWidth().testTag("输入-WebDAV恢复密码"),
                    )
                }
                restoreDialogError?.let {
                    Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
                }
                Row(Modifier.fillMaxWidth()) {
                    CountDialogButton(
                        text = "取消",
                        enabled = !working,
                        onClick = { dismissPendingRestore() },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(20.dp))
                    CountDialogButton(
                        text = "确认恢复",
                        enabled = !working,
                        role = GlassDialogButtonRole.Destructive,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (confirmTarget.manifest.encrypted && restorePassword.text.isEmpty()) {
                                restoreDialogError = "该备份已加密，请输入备份密码"
                                return@CountDialogButton
                            }
                            if (busyLabel != null) return@CountDialogButton
                            val pwdSnapshot = restorePassword.text.toString().takeIf { it.isNotEmpty() }
                            busyLabel = "正在校验并恢复账本（先生成恢复前备份）…"
                            restoreHandoffActive = true
                            scope.launch {
                                try {
                                    app.restoreFromInspection(confirmTarget, pwdSnapshot, uiAttached)
                                    pendingRestore = null
                                    restorePassword.clearAndForget()
                                    restoreDialogError = null
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (badPwd: BackupInvalidPasswordException) {
                                    restoreDialogError = badPwd.message ?: "备份密码错误，请重试"
                                } catch (error: Exception) {
                                    pendingRestore = null
                                    restorePassword.clearAndForget()
                                    restoreDialogError = null
                                    onShowMessage(error.message ?: "恢复失败，当前账本未受影响")
                                } finally {
                                    restoreHandoffActive = false
                                    busyLabel = null
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun WebDavConnectionForm(
    initial: WebDavConfig,
    preset: WebDavPreset,
    setPreset: (WebDavPreset) -> Unit,
    serverUrl: TextFieldState,
    remoteDir: TextFieldState,
    username: TextFieldState,
    busy: Boolean,
    onTest: suspend (url: String, dir: String, user: String, pwd: String?) -> dev.count.ledger.backup.WebDavTestResult,
    onSave: (url: String, dir: String, user: String, pwd: String?, clearPwd: Boolean) -> Unit,
) {
    val password = remember { TextFieldState() }
    var testing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var testNotice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val formBusy = busy || testing

    val currentUrlText = serverUrl.text.toString()
    val parsedPreview = remember(currentUrlText) {
        runCatching { WebDavUrlPolicy.validateAndNormalizeServerUrl(currentUrlText) }.getOrNull()
    }
    val isPrivateHttpPreview = parsedPreview?.isPrivateHttp == true

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
    ) {
        GlassDropdownPreference(
            title = "服务预设",
            items = WebDavPreset.entries.map { it.label },
            selectedIndex = preset.ordinal,
            enabled = !formBusy,
            backdrop = LocalCountBackdrop.current,
            insideMargin = CountUiDefaults.RowPadding,
            onSelectedIndexChange = { index ->
                val selected = WebDavPreset.entries[index]
                if (preset != selected) {
                    setPreset(selected)
                    if (selected.defaultUrl.isNotEmpty()) {
                        serverUrl.resetText(selected.defaultUrl)
                    } else if (serverUrl.text.toString() == WebDavPreset.Nutstore.defaultUrl) {
                        serverUrl.clearAndForget()
                    }
                    error = null
                    testNotice = null
                }
            },
        )
        if (error != null || testNotice != null) OnTextChanged(serverUrl) { error = null; testNotice = null }
        TextField(
            colors = countTextFieldColors(),
            state = serverUrl,
            label = "服务器地址",
            enabled = !formBusy,
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth().testTag("输入-WebDAV地址"),
        )
        Text(
            text = if (isPrivateHttpPreview) {
                "当前为局域网 / Tailscale 私网 HTTP 连接，公网域名仍强制使用 HTTPS。"
            } else {
                "示例：${preset.urlHint}"
            },
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        if (error != null || testNotice != null) OnTextChanged(remoteDir) { error = null; testNotice = null }
        TextField(
            colors = countTextFieldColors(),
            state = remoteDir,
            label = "远端目录（选填）",
            enabled = !formBusy,
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.fillMaxWidth().testTag("输入-WebDAV目录"),
        )
        if (error != null || testNotice != null) OnTextChanged(username) { error = null; testNotice = null }
        TextField(
            colors = countTextFieldColors(),
            state = username,
            label = if (isPrivateHttpPreview) "用户名（私网免密可留空）" else "用户名 / 邮箱",
            enabled = !formBusy,
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.fillMaxWidth().testTag("输入-WebDAV用户名"),
        )
        if (error != null || testNotice != null) OnTextChanged(password) { error = null; testNotice = null }
        val keepingExistingPwd = initial.hasPassword &&
            parsedPreview?.serverUrl == initial.serverUrl
        CountPasswordField(
            state = password,
            label = if (keepingExistingPwd) "密码 / 应用密码（留空保留当前）" else "密码 / 应用密码",
            enabled = !formBusy,
            modifier = Modifier.fillMaxWidth().testTag("输入-WebDAV密码"),
        )
        Text(
            text = preset.passwordHint,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        testNotice?.let {
            Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.primary)
        }
        error?.let {
            Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
        ) {
            TextButton(
                text = if (testing) "测试中…" else "测试连接",
                enabled = !formBusy,
                modifier = Modifier.weight(1f),
                onClick = {
                    focusManager.clearFocus()
                    error = null
                    testNotice = null
                    val rawUrl = serverUrl.text.toString()
                    val rawDir = remoteDir.text.toString()
                    val user = username.text.toString().trim()
                    val pwd = password.text.toString().takeIf { it.isNotEmpty() }
                    try {
                        WebDavUrlPolicy.validateAndNormalizeServerUrl(rawUrl)
                        WebDavUrlPolicy.normalizeRemoteDir(rawDir)
                    } catch (invalid: IllegalArgumentException) {
                        error = invalid.message ?: "请检查服务器地址或目录"
                        return@TextButton
                    }
                    testing = true
                    scope.launch {
                        try {
                            val result = onTest(rawUrl, rawDir, user, pwd)
                            val dirHint = if (result.directoryCreated) "已自动创建目录，" else ""
                            testNotice = "连接成功（${dirHint}远端已有 ${result.remoteBackupCount} 份备份）"
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (err: Exception) {
                            error = err.message ?: "连接失败，请检查配置"
                        } finally {
                            testing = false
                        }
                    }
                },
            )
            TextButton(
                text = "保存配置",
                enabled = !formBusy,
                colors = ButtonDefaults.textButtonColorsPrimary(),
                modifier = Modifier.weight(1f),
                onClick = {
                    focusManager.clearFocus()
                    error = null
                    val rawUrl = serverUrl.text.toString()
                    val rawDir = remoteDir.text.toString()
                    val user = username.text.toString().trim()
                    val pwd = password.text.toString().takeIf { it.isNotEmpty() }
                    try {
                        val normalized = WebDavUrlPolicy.validateAndNormalizeServerUrl(rawUrl)
                        WebDavUrlPolicy.normalizeRemoteDir(rawDir)
                        if (!normalized.isPrivateHttp) {
                            require(user.isNotEmpty()) { "公网 WebDAV 请填写用户名" }
                            require(pwd != null || keepingExistingPwd) { "公网 WebDAV 请填写密码或应用密码" }
                        }
                        val clearPwd = normalized.isPrivateHttp && user.isEmpty() && pwd == null
                        onSave(rawUrl, rawDir, user, pwd, clearPwd)
                    } catch (invalid: IllegalArgumentException) {
                        error = invalid.message ?: "请检查连接配置"
                    }
                },
            )
        }
    }
}

private fun buildWebDavServerSummary(config: WebDavConfig): String {
    if (!config.isConfigured) return "未配置"
    val preset = WebDavPreset.detect(config.serverUrl).label
    val parsedHost = runCatching { java.net.URI(config.serverUrl).host }.getOrNull().orEmpty()
    val dirSuffix = config.remoteDir.takeIf { it.isNotBlank() }?.let { "/$it" }.orEmpty()
    val targetLabel = when {
        preset != WebDavPreset.Custom.label -> config.remoteDir.ifBlank { parsedHost }
        parsedHost.isNotBlank() -> "$parsedHost$dirSuffix"
        else -> config.targetCollectionUrl()
    }
    return if (config.isPrivateHttp) {
        "$preset · 私网 HTTP · $targetLabel"
    } else if (targetLabel.isNotBlank()) {
        "$preset · $targetLabel"
    } else {
        preset
    }
}

private fun buildWebDavAutoSummary(config: WebDavConfig): String {
    if (!config.isConfigured || !config.autoEnabled) {
        return "每日首次自动上传，无变动自动跳过"
    }
    val parts = mutableListOf<String>()
    if (config.lastAutoSuccessAt > 0L) {
        parts.add("每日首次 · 上次 ${formatBackupShortTime(config.lastAutoSuccessAt)}")
    } else {
        parts.add("每日首次自动上传")
    }
    val err = config.lastAutoError
    val note = config.lastAutoStatusNote
    when {
        !err.isNullOrBlank() && config.lastAutoRunAt >= config.lastAutoSuccessAt -> parts.add("上次失败")
        !note.isNullOrBlank() && note.contains("无变动") -> parts.add("无变动已跳过")
        !note.isNullOrBlank() && note.contains("暂无账单") -> parts.add("空库已跳过")
    }
    return parts.joinToString(" · ")
}

private fun buildRemoteFileTitle(file: WebDavRemoteFile): String {
    val label = when {
        file.isAutoBackup -> "自动备份"
        file.isManualBackup -> "手动备份"
        else -> "备份文件"
    }
    return if (file.lastModifiedMs > 0L) {
        "$label · ${formatBackupMinuteTime(file.lastModifiedMs)}"
    } else {
        "$label · ${file.fileName}"
    }
}
