package dev.count.ledger.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.count.ledger.LedgerApplication
import dev.count.ledger.backup.BackupInspection
import dev.count.ledger.backup.BackupInvalidPasswordException
import dev.count.ledger.backup.BackupManager
import dev.count.ledger.backup.BackupManifest
import dev.count.ledger.data.BackupMetadata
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
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private data class PendingRestoreState(
    val inspection: BackupInspection,
    val isPreRestoreSnapshot: Boolean,
)

private val backupUiDateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
private val backupFileDateFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

@Composable
internal fun BackupSettingsScreen(
    recentBackups: List<BackupMetadata>,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as LedgerApplication }
    val backupManager = remember(app) { app.backupManager }
    val localPrefs = remember(app) { app.localBackupPrefs }
    val config by localPrefs.config.collectAsState()
    val localSnapshots by backupManager.localPreRestoreSnapshots.collectAsState()
    val scope = rememberCoroutineScope()

    var busyLabel by remember { mutableStateOf<String?>(null) }
    val working = busyLabel != null

    var showManualDialog by rememberSaveable { mutableStateOf(false) }
    var manualPassword by remember { mutableStateOf("") }
    var manualPasswordConfirm by remember { mutableStateOf("") }
    var manualDialogError by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingManualPassword by remember { mutableStateOf<String?>(null) }
    var pendingManualExpectsEncryption by rememberSaveable { mutableStateOf(false) }
    var pendingManualUriAwaitingPassword by rememberSaveable { mutableStateOf<String?>(null) }

    var showAutoEncryptDialog by rememberSaveable { mutableStateOf(false) }
    var autoPassword by remember { mutableStateOf("") }
    var autoPasswordConfirm by remember { mutableStateOf("") }
    var autoDialogError by rememberSaveable { mutableStateOf<String?>(null) }

    var pendingRestore by remember { mutableStateOf<PendingRestoreState?>(null) }
    var restorePassword by remember { mutableStateOf("") }
    var restoreDialogError by remember { mutableStateOf<String?>(null) }
    var restoreHandoffActive by remember { mutableStateOf(false) }
    var showPendingCleanupDialog by rememberSaveable { mutableStateOf(false) }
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
        restorePassword = ""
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
            restorePassword = ""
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
            manualPassword = ""
            manualPasswordConfirm = ""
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
            .overScrollVertical()
            .verticalScroll(rememberScrollState())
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

        SmallTitle("手动备份与恢复")
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "立即备份（ZIP）",
                summary = "通过系统文件选择器导出包含完整账本、标签、预算与回收站的 ZIP 归档（可选密码加密）",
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
                    manualPassword = ""
                    manualPasswordConfirm = ""
                    manualDialogError = null
                    pendingManualUriAwaitingPassword = null
                    pendingManualExpectsEncryption = false
                    showManualDialog = true
                },
            )
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "从备份恢复",
                summary = "锁定并核对备份清单、账务流水与约束；支持 Schema 1–${dev.count.ledger.data.LedgerDatabase.CURRENT_SCHEMA_VERSION} 升级迁移，覆盖前自动生成恢复前快照",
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
                    openBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                },
            )
        }

        Spacer(Modifier.height(CountUiDefaults.SectionSpacing))
        SmallTitle("自动备份")
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "备份目录",
                summary = config.treeLabel?.let { "已选目录：$it" } ?: "未选择（需授权读写持久化目录以保存自动备份）",
                enabled = !working,
                modifier = Modifier.testTag("设置-自动备份目录"),
                endActions = {
                    Icon(
                        MiuixIcons.Symbol.ChevronForward.toImageVector(),
                        contentDescription = null,
                        modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                    )
                },
                onClick = { openTreeLauncher.launch(null) },
            )
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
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
            HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
            BasicComponent(
                insideMargin = CountUiDefaults.RowPadding,
                title = "自动备份加密",
                summary = if (config.autoEncryptEnabled && config.hasStoredPassphrase) {
                    "已开启（AES-256-GCM 加密，密码由系统密钥库托管；点按可修改密码）"
                } else {
                    "未开启（自动备份将以标准未加密 ZIP 保存）"
                },
                enabled = !working,
                endActions = {
                    Switch(
                        checked = config.autoEncryptEnabled,
                        enabled = !working,
                        onCheckedChange = { checked ->
                            if (checked) {
                                autoPassword = ""
                                autoPasswordConfirm = ""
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
                    autoPassword = ""
                    autoPasswordConfirm = ""
                    autoDialogError = null
                    showAutoEncryptDialog = true
                },
            )
            if (config.treeUri != null) {
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "立即执行一次自动备份",
                    summary = "按当前自动备份配置立即写入所选目录并轮转保留最近 7 份自动备份",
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
                HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "待处理异常备份文件（${config.pendingCleanupEntries.size}）",
                    summary = "部分残缺文件、归属变化或目录拒删文件需要你确认删除或忽略",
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
        SmallTitle("本机恢复前快照")
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            if (localSnapshots.isEmpty()) {
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "暂无恢复前快照",
                    summary = "每次执行恢复前，系统会在应用私有目录独立保存一份当时账本快照，不受恢复切换影响",
                )
            } else {
                localSnapshots.forEachIndexed { index, snapshot ->
                    if (index > 0) {
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    }
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "恢复前快照 · ${formatBackupTime(snapshot.manifest.createdAt)}",
                        summary = "Schema ${snapshot.manifest.schemaVersion} · ${formatBackupBytes(snapshot.sizeBytes)} · 账单 ${snapshot.manifest.counts.liveTransactions} 笔\n点按可回退至此恢复前状态",
                        enabled = !working,
                        endActions = {
                            Icon(
                                MiuixIcons.Symbol.ChevronForward.toImageVector(),
                                contentDescription = null,
                                modifier = Modifier.size(CountUiDefaults.TrailingIconSize).mirrorInRtl(),
                            )
                        },
                        onClick = { inspectAndPromptRestore(snapshot.uri, isPreRestoreSnapshot = true) },
                    )
                }
            }
        }

        Spacer(Modifier.height(CountUiDefaults.SectionSpacing))
        SmallTitle("近期备份记录")
        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            if (recentBackups.isEmpty()) {
                BasicComponent(
                    insideMargin = CountUiDefaults.RowPadding,
                    title = "暂无备份记录",
                    summary = "完成手动备份、自动备份或恢复前快照后，会在此记录状态与体积",
                )
            } else {
                recentBackups.forEachIndexed { index, record ->
                    if (index > 0) {
                        HorizontalDivider(Modifier.padding(horizontal = CountUiDefaults.CardInset))
                    }
                    BasicComponent(
                        insideMargin = CountUiDefaults.RowPadding,
                        title = "${backupKindLabel(record.kind)} · ${backupStatusLabel(record.status)}",
                        summary = buildBackupRecordSummary(record),
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    val completingPendingEncryptedUri = pendingManualUriAwaitingPassword
    CountGlassDialog(
        show = showManualDialog,
        title = if (completingPendingEncryptedUri != null) "输入加密密码" else "立即备份（ZIP）",
        summary = if (completingPendingEncryptedUri != null) {
            "你此前选择了密码加密备份；请输入密码以写入所选文件，或取消本次导出。"
        } else {
            "可选输入备份密码对数据库 payload 及清单摘要进行 AES-256-GCM 加密认证；留空则生成未加密标准 ZIP。"
        },
        onDismissRequest = {
            if (!working) {
                showManualDialog = false
                manualPassword = ""
                manualPasswordConfirm = ""
                manualDialogError = null
                if (completingPendingEncryptedUri != null) {
                    pendingManualUriAwaitingPassword = null
                    pendingManualExpectsEncryption = false
                }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            TextField(
                value = manualPassword,
                onValueChange = {
                    manualPassword = it
                    manualDialogError = null
                },
                label = if (completingPendingEncryptedUri != null) "加密密码（必填）" else "备份密码（可留空，不加密）",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().testTag("输入-手动备份密码"),
            )
            if (manualPassword.isNotEmpty() || completingPendingEncryptedUri != null) {
                TextField(
                    value = manualPasswordConfirm,
                    onValueChange = {
                        manualPasswordConfirm = it
                        manualDialogError = null
                    },
                    label = "确认备份密码",
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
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
                        manualPassword = ""
                        manualPasswordConfirm = ""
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
                        manualPassword.isEmpty() -> "导出未加密"
                        else -> "加密并选择位置"
                    },
                    enabled = !working,
                    role = GlassDialogButtonRole.Primary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (busyLabel != null) return@CountDialogButton
                        if (completingPendingEncryptedUri != null && manualPassword.isEmpty()) {
                            manualDialogError = "请输入加密密码，或点取消中止导出"
                            return@CountDialogButton
                        }
                        if (manualPassword.isNotEmpty() && manualPassword != manualPasswordConfirm) {
                            manualDialogError = "两次输入的密码不一致"
                            return@CountDialogButton
                        }
                        val pwd = manualPassword.takeIf { it.isNotEmpty() }
                        val savedUri = completingPendingEncryptedUri
                        showManualDialog = false
                        manualPassword = ""
                        manualPasswordConfirm = ""
                        manualDialogError = null
                        if (savedUri != null) {
                            pendingManualUriAwaitingPassword = null
                            pendingManualExpectsEncryption = false
                            runTask("正在导出加密账本备份…") {
                                val created = backupManager.createManualBackupToUri(Uri.parse(savedUri), pwd)
                                onShowMessage("备份已保存（AES-256 加密，${formatBackupBytes(created.sizeBytes)}）")
                            }
                        } else {
                            pendingManualExpectsEncryption = pwd != null
                            pendingManualPassword = pwd
                            val stamp = backupFileDateFormatter.format(
                                Instant.now().atZone(ZoneId.systemDefault()),
                            )
                            createBackupLauncher.launch("count-backup-$stamp.zip")
                        }
                    },
                )
            }
        }
    }

    CountGlassDialog(
        show = showAutoEncryptDialog,
        title = if (config.autoEncryptEnabled) "修改自动备份密码" else "开启自动备份加密",
        summary = "自动备份密码将使用 Android KeyStore AES-256 密钥加密保存在本机，不会写入备份文件内部。",
        onDismissRequest = {
            if (!working) {
                showAutoEncryptDialog = false
                autoPassword = ""
                autoPasswordConfirm = ""
                autoDialogError = null
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CountUiDefaults.FormSpacing)) {
            TextField(
                value = autoPassword,
                onValueChange = {
                    autoPassword = it
                    autoDialogError = null
                },
                label = "自动备份密码",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().testTag("输入-自动备份密码"),
            )
            TextField(
                value = autoPasswordConfirm,
                onValueChange = {
                    autoPasswordConfirm = it
                    autoDialogError = null
                },
                label = "确认自动备份密码",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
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
                        autoPassword = ""
                        autoPasswordConfirm = ""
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
                            autoPassword.isBlank() -> autoDialogError = "密码不能为空"
                            autoPassword != autoPasswordConfirm -> autoDialogError = "两次输入的密码不一致"
                            else -> {
                                val pwdSnapshot = autoPassword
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
                                        autoPassword = ""
                                        autoPasswordConfirm = ""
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
                    TextField(
                        value = restorePassword,
                        onValueChange = {
                            restorePassword = it
                            restoreDialogError = null
                        },
                        label = "输入备份解密密码",
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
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
                            if (confirmTarget.inspection.manifest.encrypted && restorePassword.isEmpty()) {
                                restoreDialogError = "该备份已加密，请输入备份密码"
                                return@CountDialogButton
                            }
                            if (busyLabel != null) return@CountDialogButton
                            val pwdSnapshot = restorePassword.takeIf { it.isNotEmpty() }
                            busyLabel = "正在校验并恢复账本（先生成恢复前备份）…"
                            restoreHandoffActive = true
                            scope.launch {
                                try {
                                    app.restoreFromInspection(confirmTarget.inspection, pwdSnapshot, uiAttached)
                                    pendingRestore = null
                                    restorePassword = ""
                                    restoreDialogError = null
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (badPwd: BackupInvalidPasswordException) {
                                    restoreDialogError = badPwd.message ?: "备份密码错误，请重试"
                                } catch (error: Exception) {
                                    pendingRestore = null
                                    restorePassword = ""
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
    var restorePassword by remember { mutableStateOf("") }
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
        restorePassword = ""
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
                restorePassword = ""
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
                openRecoveryBackupLauncher.launch(
                    arrayOf("application/zip", "application/octet-stream", "*/*"),
                )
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
                            TextField(
                                value = restorePassword,
                                onValueChange = {
                                    restorePassword = it
                                    restoreDialogError = null
                                },
                                label = "输入备份解密密码",
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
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
                                    if (confirmTarget.manifest.encrypted && restorePassword.isEmpty()) {
                                        restoreDialogError = "该备份已加密，请输入备份密码"
                                        return@CountDialogButton
                                    }
                                    val pwdSnapshot = restorePassword.takeIf { it.isNotEmpty() }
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
                                            restorePassword = ""
                                            restoreDialogError = null
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (badPwd: BackupInvalidPasswordException) {
                                            restoreDialogError = badPwd.message ?: "备份密码错误，请重试"
                                        } catch (error: Exception) {
                                            pendingInspection = null
                                            restorePassword = ""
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
    if (!hasTree) return "需先选择备份目录；打开应用时自动检查，每日首次打开备份 1 份，保留最近 7 份"
    val base = if (enabled) {
        "已开启（每日首次打开应用自动备份，保留最近 ${BackupManager.MAX_AUTO_BACKUP_KEEP} 份）"
    } else {
        "已关闭"
    }
    return buildString {
        append(base)
        if (lastSuccessAt > 0L) {
            append("\n上次成功：").append(formatBackupTime(lastSuccessAt))
        }
        if (!lastErrorCode.isNullOrBlank() && lastRunAt > 0L) {
            append("\n上次异常（").append(formatBackupTime(lastRunAt)).append("）：")
                .append(BackupManager.formatErrorCode(lastErrorCode))
        }
        if (pendingCleanupCount > 0) {
            append("\n待处理异常文件：").append(pendingCleanupCount).append(" 份（可自动核验重试或点击下方确认处理）")
        }
    }
}

private fun pendingCleanupReasonLabel(reason: String): String = when (reason) {
    "OWNERSHIP_MISMATCH" -> "原位置文件内容或备份标识已变化（可能被外部替换），需确认后才会处理"
    "INCOMPLETE_WRITE" -> "上次未完成写入的残缺文件，需确认后删除"
    "AUDIT_OR_COMMIT_FAILED" -> "备份已写盘但本地状态保存失败，目录此前拒绝自动删除"
    "CONFIG_CHANGED" -> "备份期间目录或加密配置变化，目录此前拒绝自动删除"
    "ROTATION_FAILED" -> "旧自动备份轮转时目录拒绝删除"
    "LEGACY_UNVERIFIED" -> "历史遗留待清理记录（无指纹信息），请确认后处理"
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
        if (manifest.schemaVersion >= 10) {
            append(" · 记忆规则 ").append(c.classificationRules + c.categoryAccountPreferences)
        }
        if (emergencyRecovery) {
            append("\n\n注意：当前原账本暂时无法正常打开。确认后系统会先把原异常账本文件原样保全到应用私有隔离目录，再从该备份恢复。")
        } else {
            append("\n\n注意：恢复将用该备份替换当前全部本地账本数据。系统会在替换前先于应用私有目录自动保存一份“恢复前快照”，若需回退可在本页下方快照列表恢复。")
        }
    }
}

private fun buildBackupRecordSummary(record: BackupMetadata): String {
    val timeStr = formatBackupTime(record.finishedAt ?: record.startedAt)
    return if (record.status == BackupManager.STATUS_SUCCEEDED) {
        "$timeStr · Schema ${record.schemaVersion} · ${formatBackupBytes(record.sizeBytes)}"
    } else {
        "$timeStr · ${BackupManager.formatErrorCode(record.errorCode)}"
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

internal fun formatBackupBytes(bytes: Long?): String {
    val value = bytes ?: return "-"
    return when {
        value < 1024L -> "$value B"
        value < 1024L * 1024L -> String.format(Locale.CHINA, "%.1f KB", value / 1024.0)
        else -> String.format(Locale.CHINA, "%.2f MB", value / (1024.0 * 1024.0))
    }
}
