package dev.count.ledger.backup

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.count.ledger.data.BackupMetadata
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

sealed interface WebDavAutoBackupOutcome {
    data class Uploaded(val metadata: BackupMetadata, val fileName: String, val prunedCount: Int) : WebDavAutoBackupOutcome
    data object SkippedDisabled : WebDavAutoBackupOutcome
    data object SkippedCooldownOrDone : WebDavAutoBackupOutcome
    data object SkippedNotOnWifi : WebDavAutoBackupOutcome
    data object SkippedEmptyLedger : WebDavAutoBackupOutcome
    data object SkippedUnchanged : WebDavAutoBackupOutcome
    data class Failed(val message: String) : WebDavAutoBackupOutcome
}

data class WebDavManualBackupResult(
    val metadata: BackupMetadata,
    val fileName: String,
    val encrypted: Boolean,
)

class WebDavBackupManager internal constructor(
    private val prefs: WebDavLocalPrefs,
    private val writeGate: LedgerWriteGate,
    private val client: WebDavClient = OkHttpWebDavClient(),
    private val wifiChecker: () -> Boolean,
    private val readContentState: suspend () -> BackupManager.LedgerContentState,
    private val exportToExternalTarget: suspend (
        kind: String,
        password: String?,
        targetDocumentUri: (backupId: String) -> String,
        onPublish: suspend (tempZip: File, backupId: String, exported: BackupMetadata) -> String,
    ) -> BackupMetadata,
    private val inspectFromExternalDownload: suspend (downloadTo: suspend (File) -> Unit) -> BackupInspection,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
) {
    internal constructor(
        appContext: Context,
        prefs: WebDavLocalPrefs,
        backupManager: BackupManager,
        writeGate: LedgerWriteGate,
        client: WebDavClient = OkHttpWebDavClient(),
        wifiChecker: () -> Boolean = { checkWifiConnected(appContext) },
        clock: () -> Long = { System.currentTimeMillis() },
        zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    ) : this(
        prefs = prefs,
        writeGate = writeGate,
        client = client,
        wifiChecker = wifiChecker,
        readContentState = { backupManager.readLedgerContentState() },
        exportToExternalTarget = { kind, password, targetDocumentUri, onPublish ->
            backupManager.exportToExternalTarget(
                kind = kind,
                password = password,
                targetDocumentUri = targetDocumentUri,
                onPublish = onPublish,
            )
        },
        inspectFromExternalDownload = { downloadTo ->
            backupManager.inspectFromExternalDownload(downloadTo)
        },
        clock = clock,
        zoneIdProvider = zoneIdProvider,
    )

    private val autoRunMutex = Mutex()

    suspend fun testConnection(
        rawServerUrl: String,
        rawRemoteDir: String,
        username: String,
        passwordInput: String?,
        useStoredPasswordIfBlank: Boolean,
        createMissingDir: Boolean = true,
    ): WebDavTestResult = withContext(Dispatchers.IO) {
        val resolvedPassword = when {
            !passwordInput.isNullOrEmpty() -> passwordInput
            useStoredPasswordIfBlank -> prefs.snapshotForOperation().serverPassword
            else -> null
        }
        val target = WebDavTarget(
            serverUrl = rawServerUrl,
            remoteDir = rawRemoteDir,
            username = username.trim(),
            password = resolvedPassword,
        )
        client.testConnection(target, createMissingDir = createMissingDir)
    }

    suspend fun listRemoteBackups(expectedRevision: Long): List<WebDavRemoteFile> = withContext(Dispatchers.IO) {
        val snapshot = prefs.snapshotForOperation()
        check(snapshot.config.configRevision == expectedRevision) { "WebDAV 配置已变更，请刷新远端列表" }
        val target = requireTarget(snapshot)
        client.listBackups(target)
    }

    suspend fun runManualBackup(): WebDavManualBackupResult = withContext(Dispatchers.IO) {
        val snapshot = prefs.snapshotForOperation()
        val cfg = snapshot.config
        val target = requireTarget(snapshot)
        val passphrase = resolveEncryptionPassphrase(cfg, snapshot.backupPassphrase)
        val contentState = readContentState()
        val timestamp = clock()

        var uploadedFileName = ""
        val metadata = exportToExternalTarget(
            BackupManager.KIND_MANUAL,
            passphrase,
            { backupId ->
                val name = formatWebDavFileName("count-manual", timestamp, backupId, zoneIdProvider())
                cfg.redactedDocumentUri(name)
            },
            { tempZip, backupId, _ ->
                val fileName = formatWebDavFileName("count-manual", timestamp, backupId, zoneIdProvider())
                uploadedFileName = fileName
                client.uploadFile(target, fileName, tempZip)
                cfg.redactedDocumentUri(fileName)
            },
        )

        prefs.recordManualUploadDigest(
            expectedRevision = cfg.configRevision,
            digest = contentState.digestHex,
            targetKey = cfg.targetKey(),
        )
        WebDavManualBackupResult(
            metadata = metadata,
            fileName = uploadedFileName,
            encrypted = !passphrase.isNullOrEmpty(),
        )
    }

    suspend fun maybeRunAutoBackupOnAppOpen(): WebDavAutoBackupOutcome {
        if (writeGate.isRestoreBlocking) return WebDavAutoBackupOutcome.SkippedDisabled
        if (!autoRunMutex.tryLock()) return WebDavAutoBackupOutcome.SkippedCooldownOrDone
        return try {
            runAutoBackupOnAppOpenInternal()
        } finally {
            autoRunMutex.unlock()
        }
    }

    private suspend fun runAutoBackupOnAppOpenInternal(): WebDavAutoBackupOutcome =
        withContext(Dispatchers.IO) {
            val now = clock()
            val snapshot = prefs.snapshotForOperation()
            val cfg = snapshot.config
            if (!cfg.isConfigured || !cfg.autoEnabled) return@withContext WebDavAutoBackupOutcome.SkippedDisabled
            if (cfg.encryptEnabled && !cfg.hasEncryptionPassphrase) {
                val msg = "WebDAV 备份加密密码不可用，请重新设置密码后再试"
                prefs.recordAutoFailure(cfg.configRevision, now, msg)
                return@withContext WebDavAutoBackupOutcome.Failed(msg)
            }
            if (!WebDavAutoBackupPolicy.shouldRunOnAppOpen(cfg, now, zoneIdProvider())) {
                return@withContext WebDavAutoBackupOutcome.SkippedCooldownOrDone
            }
            if (cfg.wifiOnly && !wifiChecker()) {
                return@withContext WebDavAutoBackupOutcome.SkippedNotOnWifi
            }

            val passphrase = try {
                resolveEncryptionPassphrase(cfg, snapshot.backupPassphrase)
            } catch (error: Exception) {
                val msg = error.message ?: "加密口令不可用"
                prefs.recordAutoFailure(cfg.configRevision, now, msg)
                return@withContext WebDavAutoBackupOutcome.Failed(msg)
            }

            val contentState = try {
                readContentState()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val msg = error.message ?: "无法读取当前账本状态"
                prefs.recordAutoFailure(cfg.configRevision, now, msg)
                return@withContext WebDavAutoBackupOutcome.Failed(msg)
            }

            if (contentState.totalTransactions == 0L) {
                prefs.recordAutoSkipped(
                    expectedRevision = cfg.configRevision,
                    checkedAt = now,
                    statusNote = "本地暂无账单，已跳过自动上传；如需恢复旧账本请从远端列表选择",
                )
                return@withContext WebDavAutoBackupOutcome.SkippedEmptyLedger
            }

            if (cfg.lastUploadedDigest == contentState.digestHex &&
                cfg.lastUploadedTargetKey == cfg.targetKey()
            ) {
                prefs.recordAutoSkipped(
                    expectedRevision = cfg.configRevision,
                    checkedAt = now,
                    statusNote = "账本较上次云端备份无变动，已跳过重复上传",
                )
                return@withContext WebDavAutoBackupOutcome.SkippedUnchanged
            }

            val target = requireTarget(snapshot)
            var uploadedFileName = ""
            try {
                val metadata = exportToExternalTarget(
                    BackupManager.KIND_AUTO,
                    passphrase,
                    { backupId ->
                        val name = formatWebDavFileName("count-auto", now, backupId, zoneIdProvider())
                        cfg.redactedDocumentUri(name)
                    },
                    { tempZip, backupId, _ ->
                        val fileName = formatWebDavFileName("count-auto", now, backupId, zoneIdProvider())
                        uploadedFileName = fileName
                        client.uploadFile(target, fileName, tempZip)
                        cfg.redactedDocumentUri(fileName)
                    },
                )

                val finishedAt = metadata.finishedAt ?: clock()
                prefs.recordAutoSuccess(
                    expectedRevision = cfg.configRevision,
                    finishedAt = finishedAt,
                    digest = contentState.digestHex,
                    targetKey = cfg.targetKey(),
                )

                val prunedCount = pruneOldAutoBackupsBestEffort(
                    target = target,
                    keepCount = cfg.keepCount,
                    newlyUploadedFileName = uploadedFileName,
                )
                WebDavAutoBackupOutcome.Uploaded(
                    metadata = metadata,
                    fileName = uploadedFileName,
                    prunedCount = prunedCount,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val msg = error.message ?: "WebDAV 自动备份失败"
                prefs.recordAutoFailure(cfg.configRevision, clock(), msg)
                WebDavAutoBackupOutcome.Failed(msg)
            }
        }

    suspend fun downloadAndInspectRemoteBackup(fileName: String, expectedRevision: Long): BackupInspection = withContext(Dispatchers.IO) {
        val snapshot = prefs.snapshotForOperation()
        check(snapshot.config.configRevision == expectedRevision) { "WebDAV 配置已变更，请刷新远端列表" }
        val target = requireTarget(snapshot)
        inspectFromExternalDownload { stagedFile ->
            client.downloadFile(
                target = target,
                fileName = fileName,
                destFile = stagedFile,
                maxBytes = BackupArchive.MAX_ARCHIVE_BYTES,
            )
        }
    }

    suspend fun deleteRemoteBackup(fileName: String, expectedRevision: Long) = withContext(Dispatchers.IO) {
        val snapshot = prefs.snapshotForOperation()
        check(snapshot.config.configRevision == expectedRevision) { "WebDAV 配置已变更，请刷新远端列表" }
        val target = requireTarget(snapshot)
        client.deleteFile(target, fileName)
    }

    private suspend fun pruneOldAutoBackupsBestEffort(
        target: WebDavTarget,
        keepCount: Int,
        newlyUploadedFileName: String,
    ): Int {
        if (keepCount <= 0) return 0
        val files = try {
            client.listBackups(target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return 0
        }
        val toDelete = selectRemoteAutoBackupsToPrune(
            files = files,
            keepCount = keepCount,
            protectedFileName = newlyUploadedFileName,
        )
        var deleted = 0
        for (candidate in toDelete) {
            try {
                client.deleteFile(target, candidate.fileName)
                deleted++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
        }
        return deleted
    }

    private fun requireTarget(snapshot: WebDavOperationSnapshot): WebDavTarget {
        val cfg = snapshot.config
        require(cfg.isConfigured) { "请先配置 WebDAV 服务器" }
        return WebDavTarget(
            serverUrl = cfg.serverUrl,
            remoteDir = cfg.remoteDir,
            username = cfg.username,
            password = snapshot.serverPassword,
        )
    }

    private fun resolveEncryptionPassphrase(cfg: WebDavConfig, storedPassphrase: String?): String? {
        if (!cfg.encryptEnabled) return null
        return storedPassphrase?.takeIf { it.isNotEmpty() }
            ?: throw IllegalStateException("WebDAV 备份加密密码不可用，请重新设置密码后再试")
    }

    companion object {
        private val FILE_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

        internal fun formatWebDavFileName(
            prefix: String,
            epochMs: Long,
            backupId: String,
            zoneId: ZoneId = ZoneId.systemDefault(),
        ): String {
            val stamp = Instant.ofEpochMilli(epochMs).atZone(zoneId).format(FILE_DATE_FORMATTER)
            val shortId = backupId.replace("-", "").take(8).lowercase(Locale.ROOT)
            return "$prefix-$stamp-$shortId.zip"
        }

        internal fun selectRemoteAutoBackupsToPrune(
            files: List<WebDavRemoteFile>,
            keepCount: Int,
            protectedFileName: String? = null,
        ): List<WebDavRemoteFile> {
            if (keepCount <= 0) return emptyList()
            val autoFiles = files.filter { it.isAutoBackup }
                .sortedWith(
                    compareByDescending<WebDavRemoteFile> { it.fileName == protectedFileName }
                        .thenByDescending { it.lastModifiedMs }
                        .thenByDescending { it.fileName },
                )
            if (autoFiles.size <= keepCount) return emptyList()
            return autoFiles.drop(keepCount).filter { it.fileName != protectedFileName }
        }

        private fun checkWifiConnected(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
    }
}
