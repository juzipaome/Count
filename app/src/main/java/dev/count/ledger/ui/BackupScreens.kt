package dev.count.ledger.ui

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.count.ledger.LedgerApplication
import dev.count.ledger.backup.BackupInspection
import dev.count.ledger.backup.BackupInvalidPasswordException
import dev.count.ledger.backup.BackupManager
import dev.count.ledger.backup.BackupManifest
import dev.count.ledger.backup.LocalPreRestoreSnapshot
import dev.count.ledger.data.BackupMetadata
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private data class PendingRestoreState(
    val inspection: BackupInspection,
    val isPreRestoreSnapshot: Boolean,
)

private val backupUiDateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
private val backupMinuteDateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.CHINA)
private val backupShortDateFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA)
private val backupFileDateFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

@Composable
internal fun BackupSettingsScreen(
    recentBackups: List<BackupMetadata>,
    onOpenWebDav: () -> Unit = {},
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as LedgerApplication }
    val backupManager = remember(app) { app.backupManager }
    val localPrefs = remember(app) { app.localBackupPrefs }
    val webDavPrefs = remember(app) { app.webDavLocalPrefs }
    val config by localPrefs.config.collectAsState()
    val webDavConfig by webDavPrefs.config.collectAsState()
    val localSnapshots by backupManager.localPreRestoreSnapshots.collectAsState()
    val scope = rememberCoroutineScope()

    var busyLabel by remember { mutableStateOf<String?>(null) }
    val working = busyLabel != null

    var showManualDialog by rememberSaveable { mutableStateOf(false) }
    val manualPassword = remember { TextFieldState() }
    val manualPasswordConfirm = remember { TextFieldState() }
    var manualDialogError by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingManualPassword by remember { mutableStateOf<String?>(null) }
    var pendingManualExpectsEncryption by rememberSaveable { mutableStateOf(false) }
    var pendingManualUriAwaitingPassword by rememberSaveable { mutableStateOf<String?>(null) }

    var showAutoEncryptDialog by rememberSaveable { mutableStateOf(false) }
    val autoPassword = remember { TextFieldState() }
    val autoPasswordConfirm = remember { TextFieldState() }
    var autoDialogError by rememberSaveable { mutableStateOf<String?>(null) }

    var pendingRestore by remember { mutableStateOf<PendingRestoreState?>(null) }
    val restorePassword = remember { TextFieldState() }
    var restoreDialogError by remember { mutableStateOf<String?>(null) }
    var restoreHandoffActive by remember { mutableStateOf(false) }
    var showPendingCleanupDialog by rememberSaveable { mutableStateOf(false) }
    var showSnapshotsSheet by rememberSaveable { mutableStateOf(false) }
    var showRecordsSheet by rememberSaveable { mutableStateOf(false) }
    var pendingDeleteSnapshot by remember { mutableStateOf<LocalPreRestoreSnapshot?>(null) }
    val uiAttached = remember { AtomicBoolean(true) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            backupManager.refreshLocalPreRestoreSnapshots()
        }
    }

    DisposableEffect(Unit) {
        uiAttached.set(true)
        onDispose {
            uiAttached.set(false)
            if (!restoreHandoffActive) {
                pendingRestore?.inspection?.cleanup()
            }
        }
    }

    fun dismissPendingRestore() {
        val current = pendingRestore
        pendingRestore = null
        restorePassword.clearAndForget()
        restoreDialogError = null
        if (!restoreHandoffActive) {
            current?.inspection?.cleanup()
        }
    }

    fun runTask(label: String, onFinally: () -> Unit = {}, work: suspend () -> Unit) {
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
                onFinally()
            }
        }
    }

    fun inspectAndPromptRestore(uri: Uri, isPreRestoreSnapshot: Boolean = false) {
        runTask("正在校验备份文件清单…") {
            val inspection = backupManager.inspectBackupUri(uri)
            if (!uiAttached.get()) {
                inspection.cleanup()
                return@runTask
            }
            val previous = pendingRestore
            restorePassword.clearAndForget()
            restoreDialogError = null
            pendingRestore = PendingRestoreState(
                inspection = inspection,
                isPreRestoreSnapshot = isPreRestoreSnapshot,
            )
            previous?.inspection?.cleanup()
        }
    }

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val pwd = pendingManualPassword
        val expectsEncryption = pendingManualExpectsEncryption
        pendingManualPassword = null
        if (uri == null) {
            pendingManualExpectsEncryption = false
            pendingManualUriAwaitingPassword = null
            return@rememberLauncherForActivityResult
        }
        if (expectsEncryption && pwd.isNullOrEmpty()) {
            pendingManualUriAwaitingPassword = uri.toString()
            manualPassword.clearAndForget()
            manualPasswordConfirm.clearAndForget()
            manualDialogError = "页面已重建，请重新输入加密密码以完成加密备份（取消将中止写入）"
            showManualDialog = true
            return@rememberLauncherForActivityResult
        }
        pendingManualExpectsEncryption = false
        pendingManualUriAwaitingPassword = null
        runTask("正在导出账本备份…") {
            val created = backupManager.createManualBackupToUri(uri, pwd)
            val encryptedHint = if (pwd.isNullOrEmpty()) "未加密" else "AES-256 加密"
            onShowMessage("备份已保存（$encryptedHint，${formatBackupBytes(created.sizeBytes)}）")
        }
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            inspectAndPromptRestore(uri, isPreRestoreSnapshot = false)
        }
    }

    val openTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            runTask("正在更新自动备份目录…") {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                val granted = runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, flags)
                    context.contentResolver.persistedUriPermissions.any {
                        it.uri == uri && it.isReadPermission && it.isWritePermission
                    }
                }.getOrDefault(false)
                if (!granted) {
                    onShowMessage("未能获取所选目录的持久读写权限，请重新选择或授予完整目录权限")
                    return@runTask
                }
                val label = extractSafTreeLabel(uri)
                val autoOn = withContext(Dispatchers.IO) {
                    localPrefs.setTreeUri(uri.toString(), label)
                    localPrefs.currentConfig().autoEnabled
                }
                if (autoOn) {
                    app.triggerAutoBackupOnAppOpenIfNeeded()
                }
                onShowMessage("已选择自动备份目录：$label")
            }
        }
    }

    val toggleAutoBackup = {
        val current = localPrefs.currentConfig()
        if (current.treeUri.isNullOrBlank()) {
            onShowMessage("请先选择自动备份目录")
        } else {
            val nextEnabled = !current.autoEnabled
            runTask("正在更新自动备份设置…") {
                withContext(Dispatchers.IO) {
                    localPrefs.setAutoEnabled(nextEnabled)
                }
                if (nextEnabled) {
                    app.triggerAutoBackupOnAppOpenIfNeeded()
                    onShowMessage("已开启打开应用时自动备份（每日最多 1 份，保留最近 ${BackupManager.MAX_AUTO_BACKUP_KEEP} 份）")
                } else {
                    onShowMessage("已关闭自动备份")
                }
            }
        }
    }

    val disableAutoEncrypt = {
        runTask("正在关闭自动备份加密…") {
            withContext(Dispatchers.IO) {
                localPrefs.disableAutoEncryption()
            }
            onShowMessage("已关闭自动备份加密，之后生成未加密 ZIP")
        }
    }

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
                    modifier = Modifier.fillMaxWidth().padding(CountUiDefaults.RowPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator()
                    Text(busyLabel ?: "正在处理…", style = MiuixTheme.textStyles.body2)
                }
            }
            Spacer(Modifier.height(CountUiDefaults.SectionSpacing))
        }

        SectionTitle("手动备份与恢复")
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "导出备份",
                summary = "完整账本 ZIP，可设密码",
                enabled = !working,
                modifier = Modifier.testTag("操作-立即备份"),
                endActions = {
                    Icon(
                        MiuixIcons.Symbol.ChevronForward.toImageVector(),
                        contentDescription = null,
                        modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                    )
                },
                onClick = {
                    manualPassword.clearAndForget()
                    manualPasswordConfirm.clearAndForget()
                    manualDialogError = null
                    pendingManualUriAwaitingPassword = null
                    pendingManualExpectsEncryption = false
                    showManualDialog = true
                },
            )
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "从备份恢复",
                summary = "导入备份文件，恢复前自动留存快照",
                enabled = !working,
                modifier = Modifier.testTag("操作-从备份恢复"),
                endActions = {
                    Icon(
                        MiuixIcons.Symbol.ChevronForward.toImageVector(),
                        contentDescription = null,
                        modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                    )
                },
                onClick = {
                    runCatching {
                        openBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    }.onFailure {
                        onShowMessage("未找到系统文件管理器，请检查系统「文件」应用是否已启用")
                    }
                },
            )
        }

        Spacer(Modifier.height(CountUiDefaults.SectionSpacing))
        SectionTitle("本地自动备份")
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "备份目录",
                summary = config.treeLabel?.takeIf { it.isNotBlank() } ?: "选择保存文件夹",
                enabled = !working,
                modifier = Modifier.testTag("设置-自动备份目录"),
                endActions = {
                    Icon(
                        MiuixIcons.Symbol.ChevronForward.toImageVector(),
                        contentDescription = null,
                        modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                    )
                },
                onClick = {
                    runCatching {
                        openTreeLauncher.launch(null)
                    }.onFailure {
                        onShowMessage("未找到系统文件管理器，请检查系统「文件」应用是否已启用")
                    }
                },
            )
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "打开应用时自动备份",
                summary = buildAutoBackupSummary(
                    enabled = config.autoEnabled,
                    hasTree = config.treeUri != null,
                    lastSuccessAt = config.lastAutoSuccessAt,
                    lastRunAt = config.lastAutoRunAt,
                    lastErrorCode = config.lastAutoError,
                    pendingCleanupCount = config.pendingCleanupCount,
                ),
                enabled = !working,
                endActions = {
                    Switch(
                        checked = config.autoEnabled,
                        enabled = config.treeUri != null && !working,
                        onCheckedChange = { toggleAutoBackup() },
                        modifier = Modifier
                            .testTag("开关-自动备份")
                            .semantics { stateDescription = if (config.autoEnabled) "已开启" else "未开启" },
                    )
                },
                onClick = toggleAutoBackup,
            )
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "自动备份加密",
                summary = if (config.autoEncryptEnabled && config.hasStoredPassphrase) {
                    "AES-256-GCM · 点按改密码"
                } else {
                    "未加密 ZIP"
                },
                enabled = !working,
                endActions = {
                    Switch(
                        checked = config.autoEncryptEnabled,
                        enabled = !working,
                        onCheckedChange = { checked ->
                            if (checked) {
                                autoPassword.clearAndForget()
                                autoPasswordConfirm.clearAndForget()
                                autoDialogError = null
                                showAutoEncryptDialog = true
                            } else {
                                disableAutoEncrypt()
                            }
                        },
                        modifier = Modifier
                            .testTag("开关-自动备份加密")
                            .semantics { stateDescription = if (config.autoEncryptEnabled) "已开启" else "未开启" },
                    )
                },
                onClick = {
                    autoPassword.clearAndForget()
                    autoPasswordConfirm.clearAndForget()
                    autoDialogError = null
                    showAutoEncryptDialog = true
                },
            )
            if (config.treeUri != null) {
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "立即备份到目录",
                    summary = "保存到上方目录，保留最近 ${BackupManager.MAX_AUTO_BACKUP_KEEP} 份",
                    enabled = !working,
                    modifier = Modifier.testTag("操作-立即自动备份"),
                    endActions = {
                        Icon(
                            MiuixIcons.Symbol.ChevronForward.toImageVector(),
                            contentDescription = null,
                            modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                        )
                    },
                    onClick = {
                        runTask("正在执行自动备份…") {
                            val result = backupManager.runAutoBackupNow()
                            onShowMessage("自动备份完成（${formatBackupBytes(result.sizeBytes)}），已轮转保留最近 ${BackupManager.MAX_AUTO_BACKUP_KEEP} 份")
                        }
                    },
                )
            }
            if (config.pendingCleanupEntries.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "待处理异常备份文件（${config.pendingCleanupEntries.size}）",
                    summary = "需确认删除或忽略的残留文件",
                    enabled = !working,
                    modifier = Modifier.testTag("操作-待清理备份文件"),
                    endActions = {
                        Icon(
                            MiuixIcons.Symbol.ChevronForward.toImageVector(),
                            contentDescription = null,
                            modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                        )
                    },
                    onClick = { showPendingCleanupDialog = true },
                )
            }
        }

        Spacer(Modifier.height(CountUiDefaults.SectionSpacing))
        SectionTitle("云端备份")
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "WebDAV 云备份",
                summary = buildWebDavEntrySummary(webDavConfig),
                enabled = !working,
                modifier = Modifier.testTag("入口-WebDAV云备份"),
                endActions = {
                    Icon(
                        MiuixIcons.Symbol.ChevronForward.toImageVector(),
                        contentDescription = null,
                        modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                    )
                },
                onClick = onOpenWebDav,
            )
        }

        Spacer(Modifier.height(CountUiDefaults.SectionSpacing))
        SectionTitle("快照与记录")
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "恢复前快照",
                summary = buildSnapshotsEntrySummary(localSnapshots),
                enabled = !working,
                modifier = Modifier.testTag("入口-恢复前快照"),
                endActions = {
                    Icon(
                        MiuixIcons.Symbol.ChevronForward.toImageVector(),
                        contentDescription = null,
                        modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                    )
                },
                onClick = { showSnapshotsSheet = true },
            )
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "近期备份记录",
                summary = buildRecordsEntrySummary(recentBackups),
                enabled = !working,
                modifier = Modifier.testTag("入口-近期备份记录"),
                endActions = {
                    Icon(
                        MiuixIcons.Symbol.ChevronForward.toImageVector(),
                        contentDescription = null,
                        modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                    )
                },
                onClick = { showRecordsSheet = true },
            )
        }
        Spacer(Modifier.height(24.dp))
    }

    CountGlassBottomSheet(
        show = showSnapshotsSheet,
        title = "恢复前快照",
        onDismissRequest = { if (!working) showSnapshotsSheet = false },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing),
        ) {
            if (localSnapshots.isEmpty()) {
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "暂无恢复前快照",
                        summary = "恢复前会自动留存一份快照，方便回退",
                    )
                }
            } else {
                Text(
                    text = "点按快照可回退至恢复前状态",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = CountUiDefaults.CardInset),
                )
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                    localSnapshots.forEachIndexed { index, snapshot ->
                        if (index > 0) {
                            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                        }
                        BasicComponent(
                            insideMargin = CountUiDefaults.RowPadding,
                            title = formatBackupMinuteTime(snapshot.manifest.createdAt),
                            summary = "${formatBackupCount(snapshot.manifest.counts.liveTransactions)} 笔账单 · ${formatBackupBytes(snapshot.sizeBytes)}",
                            enabled = !working,
                            endActions = {
                                IconButton(
                                    enabled = !working,
                                    onClick = { pendingDeleteSnapshot = snapshot },
                                ) {
                                    Icon(
                                        MiuixIcons.Symbol.Delete.toImageVector(),
                                        contentDescription = "删除恢复前快照 ${formatBackupMinuteTime(snapshot.manifest.createdAt)}",
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            },
                            onClick = {
                                showSnapshotsSheet = false
                                inspectAndPromptRestore(snapshot.uri, isPreRestoreSnapshot = true)
                            },
                        )
                    }
                }
            }
        }
    }

    CountGlassBottomSheet(
        show = showRecordsSheet,
        title = "近期备份记录",
        onDismissRequest = { showRecordsSheet = false },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                if (recentBackups.isEmpty()) {
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "暂无备份记录",
                        summary = "备份完成后可在这里查看结果和文件大小",
                    )
                } else {
                    recentBackups.forEachIndexed { index, record ->
                        if (index > 0) {
                            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.DividerIndent))
                        }
                        BasicComponent(
                            insideMargin = CountUiDefaults.RowPadding,
                            title = "${backupRecordKindLabel(record)} · ${backupStatusLabel(record.status)}",
                            summary = buildBackupRecordSummary(record),
                        )
                    }
                }
            }
        }
    }

    val deleteSnapshotTarget = pendingDeleteSnapshot
    CountGlassDialog(
        show = deleteSnapshotTarget != null,
        title = "删除恢复前快照",
        summary = deleteSnapshotTarget?.let {
            "确定要删除这条本机恢复前快照吗？删除后无法再回退至该状态。\n\n${formatBackupMinuteTime(it.manifest.createdAt)} · ${formatBackupCount(it.manifest.counts.liveTransactions)} 笔账单 · ${formatBackupBytes(it.sizeBytes)}"
        },
        onDismissRequest = { if (!working) pendingDeleteSnapshot = null },
    ) {
        Row(Modifier.fillMaxWidth()) {
            CountDialogButton(
                text = "取消",
                enabled = !working,
                onClick = { pendingDeleteSnapshot = null },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(20.dp))
            CountDialogButton(
                text = "确认删除",
                enabled = !working,
                role = GlassDialogButtonRole.Destructive,
                modifier = Modifier.weight(1f),
                onClick = {
                    val target = pendingDeleteSnapshot ?: return@CountDialogButton
                    pendingDeleteSnapshot = null
                    runTask("正在删除恢复前快照…") {
                        backupManager.deletePreRestoreSnapshot(target.file)
                        onShowMessage("已删除恢复前快照")
                    }
                },
            )
        }
    }

    val completingPendingEncryptedUri = pendingManualUriAwaitingPassword
    CountGlassDialog(
        show = showManualDialog,
        title = if (completingPendingEncryptedUri != null) "输入加密密码" else "导出备份",
        summary = if (completingPendingEncryptedUri != null) {
            "你此前选择了密码加密备份；请输入密码以写入所选文件，或取消本次导出。"
        } else {
            "可选输入备份密码对数据库 payload 及清单摘要进行 AES-256-GCM 加密认证；留空则生成未加密标准 ZIP。"
        },
        onDismissRequest = {
            if (!working) {
                showManualDialog = false
                manualPassword.clearAndForget()
                manualPasswordConfirm.clearAndForget()
                manualDialogError = null
                if (completingPendingEncryptedUri != null) {
                    pendingManualUriAwaitingPassword = null
                    pendingManualExpectsEncryption = false
                }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            if (manualDialogError != null) OnTextChanged(manualPassword) { manualDialogError = null }
            CountPasswordField(
                state = manualPassword,
                label = if (completingPendingEncryptedUri != null) "加密密码（必填）" else "备份密码（可留空，不加密）",
                modifier = Modifier.fillMaxWidth().testTag("输入-手动备份密码"),
            )
            if (manualPassword.text.isNotEmpty() || completingPendingEncryptedUri != null) {
                if (manualDialogError != null) OnTextChanged(manualPasswordConfirm) { manualDialogError = null }
                CountPasswordField(
                    state = manualPasswordConfirm,
                    label = "确认备份密码",
                    modifier = Modifier.fillMaxWidth().testTag("输入-手动备份确认密码"),
                )
            }
            manualDialogError?.let {
                Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
            }
            Row(Modifier.fillMaxWidth()) {
                CountDialogButton(
                    text = "取消",
                    enabled = !working,
                    onClick = {
                        showManualDialog = false
                        manualPassword.clearAndForget()
                        manualPasswordConfirm.clearAndForget()
                        manualDialogError = null
                        pendingManualUriAwaitingPassword = null
                        pendingManualExpectsEncryption = false
                    },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(20.dp))
                CountDialogButton(
                    text = when {
                        completingPendingEncryptedUri != null -> "开始加密导出"
                        manualPassword.text.isEmpty() -> "导出未加密"
                        else -> "加密并选择位置"
                    },
                    enabled = !working,
                    role = GlassDialogButtonRole.Primary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (busyLabel != null) return@CountDialogButton
                        if (completingPendingEncryptedUri != null && manualPassword.text.isEmpty()) {
                            manualDialogError = "请输入加密密码，或点取消中止导出"
                            return@CountDialogButton
                        }
                        if (manualPassword.text.isNotEmpty() && !manualPassword.text.contentEquals(manualPasswordConfirm.text)) {
                            manualDialogError = "两次输入的密码不一致"
                            return@CountDialogButton
                        }
                        val pwd = manualPassword.text.toString().takeIf { it.isNotEmpty() }
                        val savedUri = completingPendingEncryptedUri
                        showManualDialog = false
                        manualPassword.clearAndForget()
                        manualPasswordConfirm.clearAndForget()
                        manualDialogError = null
                        if (savedUri != null) {
                            pendingManualUriAwaitingPassword = null
                            pendingManualExpectsEncryption = false
                            runTask("正在导出加密账本备份…") {
                                val created = backupManager.createManualBackupToUri(savedUri.toUri(), pwd)
                                onShowMessage("备份已保存（AES-256 加密，${formatBackupBytes(created.sizeBytes)}）")
                            }
                        } else {
                            pendingManualExpectsEncryption = pwd != null
                            pendingManualPassword = pwd
                            val stamp = backupFileDateFormatter.format(
                                Instant.now().atZone(ZoneId.systemDefault()),
                            )
                            runCatching {
                                createBackupLauncher.launch("count-backup-$stamp.zip")
                            }.onFailure {
                                pendingManualExpectsEncryption = false
                                pendingManualPassword = null
                                onShowMessage("未找到系统文件管理器，请检查系统「文件」应用是否已启用")
                            }
                        }
                    },
                )
            }
        }
    }

    CountGlassDialog(
        show = showAutoEncryptDialog,
        title = if (config.autoEncryptEnabled) "修改自动备份密码" else "开启自动备份加密",
        summary = "密码仅在本机加密保存。换机恢复时需要输入密码，请妥善保管。",
        onDismissRequest = {
            if (!working) {
                showAutoEncryptDialog = false
                autoPassword.clearAndForget()
                autoPasswordConfirm.clearAndForget()
                autoDialogError = null
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            if (autoDialogError != null) OnTextChanged(autoPassword) { autoDialogError = null }
            CountPasswordField(
                state = autoPassword,
                label = "自动备份密码",
                modifier = Modifier.fillMaxWidth().testTag("输入-自动备份密码"),
            )
            if (autoDialogError != null) OnTextChanged(autoPasswordConfirm) { autoDialogError = null }
            CountPasswordField(
                state = autoPasswordConfirm,
                label = "确认自动备份密码",
                modifier = Modifier.fillMaxWidth().testTag("输入-自动备份确认密码"),
            )
            autoDialogError?.let {
                Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
            }
            Row(Modifier.fillMaxWidth()) {
                CountDialogButton(
                    text = "取消",
                    enabled = !working,
                    onClick = {
                        showAutoEncryptDialog = false
                        autoPassword.clearAndForget()
                        autoPasswordConfirm.clearAndForget()
                        autoDialogError = null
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
                            autoPassword.text.isBlank() -> autoDialogError = "密码不能为空"
                            !autoPassword.text.contentEquals(autoPasswordConfirm.text) -> autoDialogError = "两次输入的密码不一致"
                            else -> {
                                val pwdSnapshot = autoPassword.text.toString()
                                busyLabel = "正在保存自动备份密码…"
                                scope.launch {
                                    val saved = try {
                                        val autoOn = withContext(Dispatchers.IO) {
                                            localPrefs.enableAutoEncryption(pwdSnapshot)
                                            localPrefs.currentConfig().autoEnabled
                                        }
                                        Result.success(autoOn)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (err: Exception) {
                                        Result.failure(err)
                                    } finally {
                                        busyLabel = null
                                    }
                                    if (saved.isSuccess) {
                                        showAutoEncryptDialog = false
                                        autoPassword.clearAndForget()
                                        autoPasswordConfirm.clearAndForget()
                                        autoDialogError = null
                                        if (saved.getOrDefault(false)) {
                                            app.triggerAutoBackupOnAppOpenIfNeeded()
                                        }
                                        onShowMessage("已保存自动备份加密密码")
                                    } else {
                                        autoDialogError = saved.exceptionOrNull()?.message ?: "保存密码失败"
                                    }
                                }
                            }
                        }
                    },
                )
            }
        }
    }

    val confirmTarget = pendingRestore
    CountGlassDialog(
        show = confirmTarget != null,
        title = if (confirmTarget?.isPreRestoreSnapshot == true) "回退恢复前快照" else "确认恢复备份",
        summary = confirmTarget?.let { target ->
            buildRestoreConfirmSummary(target.inspection.manifest)
        },
        onDismissRequest = {
            if (!working) {
                dismissPendingRestore()
            }
        },
    ) {
        if (confirmTarget != null) {
            Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
                if (confirmTarget.inspection.manifest.encrypted) {
                    if (restoreDialogError != null) OnTextChanged(restorePassword) { restoreDialogError = null }
                    CountPasswordField(
                        state = restorePassword,
                        label = "输入备份解密密码",
                        modifier = Modifier.fillMaxWidth().testTag("输入-恢复密码"),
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
                            if (confirmTarget.inspection.manifest.encrypted && restorePassword.text.isEmpty()) {
                                restoreDialogError = "该备份已加密，请输入备份密码"
                                return@CountDialogButton
                            }
                            if (busyLabel != null) return@CountDialogButton
                            val pwdSnapshot = restorePassword.text.toString().takeIf { it.isNotEmpty() }
                            busyLabel = "正在校验并恢复账本（先生成恢复前备份）…"
                            restoreHandoffActive = true
                            scope.launch {
                                try {
                                    app.restoreFromInspection(confirmTarget.inspection, pwdSnapshot, uiAttached)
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

    val pendingEntries = config.pendingCleanupEntries
    LaunchedEffect(pendingEntries.isEmpty()) {
        if (pendingEntries.isEmpty()) {
            showPendingCleanupDialog = false
        }
    }
    CountGlassDialog(
        show = showPendingCleanupDialog && pendingEntries.isNotEmpty(),
        title = "待处理异常备份文件",
        summary = "系统不会盲删无法确认归属的文件。请核对后选择删除或保留忽略：",
        onDismissRequest = {
            if (!working) {
                showPendingCleanupDialog = false
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                pendingEntries.forEach { entry ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            entry.displayName ?: entry.uri,
                            style = MiuixTheme.textStyles.body1,
                        )
                        Text(
                            pendingCleanupReasonLabel(entry.reason),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CountDialogButton(
                                text = "保留并忽略",
                                enabled = !working,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    runTask("正在更新待处理记录…") {
                                        backupManager.dismissPendingCleanup(entry.uri)
                                        onShowMessage("已忽略并保留原文件")
                                    }
                                },
                            )
                            CountDialogButton(
                                text = "删除文件",
                                enabled = !working,
                                role = GlassDialogButtonRole.Destructive,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    runTask("正在删除异常备份文件…") {
                                        val deleted = backupManager.confirmDeletePendingCleanup(entry.uri)
                                        if (deleted) {
                                            onShowMessage("已删除异常备份文件")
                                        } else {
                                            onShowMessage("目录提供方拒绝删除，请检查目录权限或手动处理")
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
            CountDialogButton(
                text = "关闭",
                enabled = !working,
                onClick = { showPendingCleanupDialog = false },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun StartupEmergencyRecoveryScreen(
    app: LedgerApplication,
    errorMessage: String,
    onRetry: () -> Unit,
    externalBusy: Boolean = false,
    refreshKey: Any = Unit,
) {
    val localSnapshots by app.backupManager.localPreRestoreSnapshots.collectAsStateWithLifecycle()
    val recoveryScope = rememberCoroutineScope()
    var recoveryBusy by remember { mutableStateOf(false) }
    var recoveryStatus by remember { mutableStateOf<String?>(null) }
    var pendingInspection by remember { mutableStateOf<BackupInspection?>(null) }
    val restorePassword = remember { TextFieldState() }
    var restoreDialogError by remember { mutableStateOf<String?>(null) }
    var restoreHandoffActive by remember { mutableStateOf(false) }
    val uiAttached = remember { AtomicBoolean(true) }
    val effectiveBusy = externalBusy || recoveryBusy

    LaunchedEffect(refreshKey) {
        withContext(Dispatchers.IO) {
            app.backupManager.refreshLocalPreRestoreSnapshots()
        }
    }

    DisposableEffect(Unit) {
        uiAttached.set(true)
        onDispose {
            uiAttached.set(false)
            if (!restoreHandoffActive) {
                pendingInspection?.cleanup()
            }
        }
    }

    fun dismissPendingInspection() {
        val current = pendingInspection
        pendingInspection = null
        restorePassword.clearAndForget()
        restoreDialogError = null
        if (!restoreHandoffActive) {
            current?.cleanup()
        }
    }

    fun inspectRecoveryUri(uri: Uri) {
        if (effectiveBusy) return
        recoveryBusy = true
        recoveryStatus = null
        recoveryScope.launch {
            try {
                val inspection = app.backupManager.inspectBackupUri(uri)
                if (!uiAttached.get()) {
                    inspection.cleanup()
                    return@launch
                }
                val previous = pendingInspection
                restorePassword.clearAndForget()
                restoreDialogError = null
                pendingInspection = inspection
                previous?.cleanup()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                recoveryStatus = error.message ?: "无法读取所选备份文件"
            } finally {
                recoveryBusy = false
            }
        }
    }

    val openRecoveryBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            inspectRecoveryUri(uri)
        }
    }

    LedgerStartupStatusScreen(
        error = errorMessage,
        busy = effectiveBusy,
        statusMessage = recoveryStatus,
        onRetry = {
            if (!effectiveBusy) {
                recoveryStatus = null
                onRetry()
            }
        },
        onOpenBackupFile = {
            if (!effectiveBusy) {
                runCatching {
                    openRecoveryBackupLauncher.launch(
                        arrayOf("application/zip", "application/octet-stream", "*/*"),
                    )
                }.onFailure {
                    recoveryStatus = "未找到系统文件管理器，请检查系统「文件」应用是否已启用"
                }
            }
        },
        localSnapshots = localSnapshots,
        onSelectSnapshot = { snapshot -> inspectRecoveryUri(snapshot.uri) },
        dialogOverlay = {
            val confirmTarget = pendingInspection
            CountGlassDialog(
                show = confirmTarget != null,
                title = "保全异常现场并恢复备份",
                summary = confirmTarget?.let {
                    buildRestoreConfirmSummary(it.manifest, emergencyRecovery = true)
                },
                onDismissRequest = {
                    if (!effectiveBusy) {
                        dismissPendingInspection()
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
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        restoreDialogError?.let { msg ->
                            Text(
                                msg,
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.error,
                            )
                        }
                        Row(Modifier.fillMaxWidth()) {
                            CountDialogButton(
                                text = "取消",
                                enabled = !effectiveBusy,
                                onClick = { dismissPendingInspection() },
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(20.dp))
                            CountDialogButton(
                                text = "确认恢复",
                                enabled = !effectiveBusy,
                                role = GlassDialogButtonRole.Destructive,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    if (effectiveBusy) return@CountDialogButton
                                    if (confirmTarget.manifest.encrypted && restorePassword.text.isEmpty()) {
                                        restoreDialogError = "该备份已加密，请输入备份密码"
                                        return@CountDialogButton
                                    }
                                    val pwdSnapshot = restorePassword.text.toString().takeIf { it.isNotEmpty() }
                                    recoveryBusy = true
                                    recoveryStatus = null
                                    restoreHandoffActive = true
                                    recoveryScope.launch {
                                        try {
                                            app.restoreFromInspection(
                                                inspection = confirmTarget,
                                                password = pwdSnapshot,
                                                keepForRetryIfUiAttached = uiAttached,
                                                emergencyRecovery = true,
                                            )
                                            pendingInspection = null
                                            restorePassword.clearAndForget()
                                            restoreDialogError = null
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (badPwd: BackupInvalidPasswordException) {
                                            restoreDialogError = badPwd.message ?: "备份密码错误，请重试"
                                        } catch (error: Exception) {
                                            pendingInspection = null
                                            restorePassword.clearAndForget()
                                            restoreDialogError = null
                                            recoveryStatus = error.message ?: "恢复失败，已保留原始异常文件"
                                        } finally {
                                            restoreHandoffActive = false
                                            recoveryBusy = false
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        },
    )
}

private fun extractSafTreeLabel(uri: Uri): String {
    val raw = uri.lastPathSegment ?: return uri.toString()
    val colonIdx = raw.indexOf(':')
    val afterColon = if (colonIdx >= 0 && colonIdx + 1 < raw.length) raw.substring(colonIdx + 1) else raw
    return afterColon.ifBlank { raw }
}

private fun buildAutoBackupSummary(
    enabled: Boolean,
    hasTree: Boolean,
    lastSuccessAt: Long,
    lastRunAt: Long,
    lastErrorCode: String?,
    pendingCleanupCount: Int = 0,
): String {
    if (!hasTree || !enabled) {
        return "每日首次自动备份，保留 ${BackupManager.MAX_AUTO_BACKUP_KEEP} 份"
    }
    val parts = mutableListOf<String>()
    if (lastSuccessAt > 0L) {
        parts.add("每日首次 · 上次 ${formatBackupShortTime(lastSuccessAt)}")
    } else {
        parts.add("每日首次打开自动备份")
    }
    if (!lastErrorCode.isNullOrBlank() && lastRunAt > 0L && lastRunAt >= lastSuccessAt) {
        parts.add("上次失败")
    }
    if (pendingCleanupCount > 0) {
        parts.add("$pendingCleanupCount 份待处理")
    }
    return parts.joinToString(" · ")
}

private fun buildSnapshotsEntrySummary(snapshots: List<LocalPreRestoreSnapshot>): String {
    if (snapshots.isEmpty()) return "恢复前会自动留存，方便回退"
    val latest = snapshots.first().manifest.createdAt
    return "${snapshots.size} 份 · 最新 ${formatBackupShortTime(latest)}"
}

private fun buildRecordsEntrySummary(records: List<BackupMetadata>): String {
    val latest = records.firstOrNull() ?: return "暂无备份记录"
    val time = formatBackupShortTime(latest.finishedAt ?: latest.startedAt)
    return "最近 $time · ${backupStatusLabel(latest.status)}"
}

private fun pendingCleanupReasonLabel(reason: String): String = when (reason) {
    "OWNERSHIP_MISMATCH" -> "原位置文件内容或备份标识已变化（可能被外部替换），需确认后才会处理"
    "INCOMPLETE_WRITE" -> "上次未完成写入的残缺文件，需确认后删除"
    "AUDIT_OR_COMMIT_FAILED" -> "备份已写盘但本地状态保存失败，目录此前拒绝自动删除"
    "CONFIG_CHANGED" -> "备份期间目录或加密配置变化，目录此前拒绝自动删除"
    "ROTATION_FAILED" -> "旧自动备份轮转时目录拒绝删除"
    "CANCELLED" -> "备份任务被中断后残留的目录文件"
    else -> "自动备份清理残留，请确认是否删除"
}

internal fun buildRestoreConfirmSummary(
    manifest: BackupManifest,
    emergencyRecovery: Boolean = false,
): String {
    val c = manifest.counts
    val deletedHint = if (c.deletedTransactions > 0) "（含回收站 ${c.deletedTransactions} 笔）" else ""
    return buildString {
        append("类型：").append(backupKindLabel(manifest.kind))
        if (manifest.encrypted) append(" · 已加密") else append(" · 未加密")
        append("\n时间：").append(formatBackupTime(manifest.createdAt))
        append("\n版本：Schema ").append(manifest.schemaVersion).append("（").append(manifest.appVersion).append("）")
        append("\n数据：账户 ").append(c.accounts)
            .append(" · 分类 ").append(c.categories)
            .append(" · 账单 ").append(c.liveTransactions).append(deletedHint)
            .append(" · 预算 ").append(c.budgetPlans)
            .append(" · 标签 ").append(c.transactionTags)
        append(" · 记忆规则 ").append(c.classificationRules + c.categoryAccountPreferences)
        if (emergencyRecovery) {
            append("\n\n注意：当前原账本暂时无法正常打开。确认后系统会先把原异常账本文件原样保全到应用私有隔离目录，再从该备份恢复。")
        } else {
            append("\n\n注意：恢复将用该备份替换当前全部本地账本数据。系统会在替换前先于应用私有目录自动保存一份“恢复前快照”，若需回退可在本页下方快照列表恢复。")
        }
    }
}

private fun buildBackupRecordSummary(record: BackupMetadata): String {
    val timeStr = formatBackupMinuteTime(record.finishedAt ?: record.startedAt)
    return if (record.status == BackupManager.STATUS_SUCCEEDED) {
        "$timeStr · ${formatBackupBytes(record.sizeBytes)}"
    } else {
        "$timeStr · ${BackupManager.formatErrorCode(record.errorCode)}"
    }
}

private fun backupRecordKindLabel(record: BackupMetadata): String {
    val isWebDav = record.documentUri?.startsWith("webdav://", ignoreCase = true) == true
    return if (isWebDav) {
        when (record.kind) {
            BackupManager.KIND_MANUAL -> "WebDAV 手动备份"
            BackupManager.KIND_AUTO -> "WebDAV 自动备份"
            else -> "WebDAV ${backupKindLabel(record.kind)}"
        }
    } else {
        backupKindLabel(record.kind)
    }
}

private fun buildWebDavEntrySummary(config: dev.count.ledger.backup.WebDavConfig): String {
    if (!config.isConfigured) return "未配置"
    val preset = dev.count.ledger.backup.WebDavPreset.detect(config.serverUrl).label
    return when {
        !config.autoEnabled -> "$preset · 未开启自动上传"
        config.lastAutoSuccessAt > 0L -> "$preset · 上次 ${formatBackupShortTime(config.lastAutoSuccessAt)}"
        else -> "$preset · 自动上传已开启"
    }
}

private fun backupKindLabel(kind: String): String = when (kind) {
    BackupManager.KIND_MANUAL -> "手动备份"
    BackupManager.KIND_AUTO -> "自动备份"
    BackupManager.KIND_PRE_RESTORE -> "恢复前备份"
    else -> kind
}

private fun backupStatusLabel(status: String): String = when (status) {
    BackupManager.STATUS_SUCCEEDED -> "成功"
    BackupManager.STATUS_FAILED -> "失败"
    BackupManager.STATUS_STARTED -> "进行中"
    else -> status
}

internal fun formatBackupTime(epochMs: Long): String = runCatching {
    backupUiDateFormatter.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
}.getOrDefault(epochMs.toString())

internal fun formatBackupMinuteTime(epochMs: Long): String = runCatching {
    backupMinuteDateFormatter.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
}.getOrDefault(epochMs.toString())

internal fun formatBackupShortTime(epochMs: Long): String = runCatching {
    backupShortDateFormatter.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
}.getOrDefault(epochMs.toString())

internal fun formatBackupCount(count: Long): String =
    NumberFormat.getIntegerInstance(Locale.CHINA).format(count)

internal fun formatBackupBytes(bytes: Long?): String {
    val value = bytes ?: return "-"
    return when {
        value < 1024L -> "$value B"
        value < 1024L * 1024L -> String.format(Locale.CHINA, "%.1f KB", value / 1024.0)
        else -> String.format(Locale.CHINA, "%.2f MB", value / (1024.0 * 1024.0))
    }
}
