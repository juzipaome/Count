package dev.count.ledger.backup

import android.app.NotificationManager
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import dev.count.ledger.LedgerApplication
import dev.count.ledger.automation.AutomationOverlayController
import dev.count.ledger.automation.AutomationPlatform
import dev.count.ledger.automation.parseStrictJsonObject
import dev.count.ledger.data.BackupMetadata
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.LedgerDatabase
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONObject

class BackupManager(
    private val context: Context,
    private val localPrefs: BackupLocalPrefs = BackupLocalPrefs(context),
    private val writeGate: LedgerWriteGate = (context.applicationContext as? LedgerApplication)?.writeGate ?: LedgerWriteGate(),
    private val preRestoreDir: File = File((context.applicationContext ?: context).filesDir, "backups/pre-restore"),
    private val databaseProvider: () -> LedgerDatabase = {
        (context.applicationContext as LedgerApplication).database
    },
    private val liveDbFileProvider: () -> File = {
        (context.applicationContext ?: context).getDatabasePath(LedgerApplication.DB_NAME)
    },
    private val onReplaceDatabase: (File, BackupMetadata?, Boolean) -> Unit = { validatedDb, preRestoreRecord, forceClearLive ->
        (context.applicationContext as LedgerApplication)
            .replaceDatabaseFromValidatedFile(validatedDb, preRestoreRecord, forceClearLive)
    },
    private val appVersionName: String = readAppVersionName(context),
) {
    private val appContext = context.applicationContext ?: context
    private val exportMutex = Mutex()
    private val autoOpenStateLock = Any()
    private var autoOpenOwnerSeq = 0L
    private var autoOpenOwnerToken: Long? = null
    private var autoOpenPending = false

    @Volatile
    private var safStorage: SafBackupStorage = ContentResolverSafBackupStorage(appContext)

    @Volatile
    private var onAfterLocalExportBeforePublish: (() -> Unit)? = null

    @Volatile
    internal var inspectionTempDirOverride: File? = null

    private fun inspectionTempDir(): File = inspectionTempDirOverride ?: appContext.cacheDir

    @Volatile
    private var onBeforeAutoOpenExitCheck: (() -> Unit)? = null

    @Volatile
    private var onAfterAutoOpenReleaseBeforeFinally: (() -> Unit)? = null

    @Volatile
    private var onAfterExportBeforeAudit: (() -> Unit)? = null

    @Volatile
    private var onBeforeInspectReturn: (() -> Unit)? = null

    internal fun configureTestHooks(
        safStorage: SafBackupStorage = this.safStorage,
        onAfterLocalExportBeforePublish: (() -> Unit)? = this.onAfterLocalExportBeforePublish,
        onBeforeAutoOpenExitCheck: (() -> Unit)? = this.onBeforeAutoOpenExitCheck,
        onAfterAutoOpenReleaseBeforeFinally: (() -> Unit)? = this.onAfterAutoOpenReleaseBeforeFinally,
        onAfterExportBeforeAudit: (() -> Unit)? = this.onAfterExportBeforeAudit,
        onBeforeInspectReturn: (() -> Unit)? = this.onBeforeInspectReturn,
    ) {
        this.safStorage = safStorage
        this.onAfterLocalExportBeforePublish = onAfterLocalExportBeforePublish
        this.onBeforeAutoOpenExitCheck = onBeforeAutoOpenExitCheck
        this.onAfterAutoOpenReleaseBeforeFinally = onAfterAutoOpenReleaseBeforeFinally
        this.onAfterExportBeforeAudit = onAfterExportBeforeAudit
        this.onBeforeInspectReturn = onBeforeInspectReturn
    }

    private val _localPreRestoreSnapshots = MutableStateFlow<List<LocalPreRestoreSnapshot>>(emptyList())
    val localPreRestoreSnapshots: StateFlow<List<LocalPreRestoreSnapshot>> = _localPreRestoreSnapshots.asStateFlow()

    fun refreshLocalPreRestoreSnapshots() {
        if (!preRestoreDir.exists()) {
            _localPreRestoreSnapshots.value = emptyList()
            return
        }
        val items = preRestoreDir
            .listFiles { f -> f.isFile && f.name.startsWith("count-pre-restore-") && f.name.endsWith(".zip") }
            ?.mapNotNull { file ->
                val manifest = try {
                    BackupArchive.readManifestOnly(file)
                } catch (_: Exception) {
                    null
                } ?: return@mapNotNull null
                LocalPreRestoreSnapshot(
                    file = file,
                    uri = Uri.fromFile(file),
                    manifest = manifest,
                    sizeBytes = file.length(),
                )
            }
            ?.sortedByDescending { it.manifest.createdAt }
            .orEmpty()
        _localPreRestoreSnapshots.value = items
    }

    suspend fun createManualBackupToUri(
        targetUri: Uri,
        password: String? = null,
    ): BackupMetadata = withContext(Dispatchers.IO) {
        check(writeGate.tryEnterWrite()) { "正在恢复账本，请稍后再试" }
        try {
            exportMutex.lock()
            try {
                val backupId = UUID.randomUUID().toString()
                val startedAt = System.currentTimeMillis()
                var db: LedgerDatabase? = null
                var dbInserted = false
                var auditSucceeded = false
                val tempZip = File(appContext.cacheDir, "count-manual-$backupId.zip")
                try {
                    val activeDb = databaseProvider().also { db = it }
                    activeDb.backup().insertSync(
                        BackupMetadata(
                            id = backupId,
                            kind = KIND_MANUAL,
                            status = STATUS_STARTED,
                            formatVersion = BackupManifest.CURRENT_FORMAT_VERSION,
                            schemaVersion = LedgerDatabase.CURRENT_SCHEMA_VERSION,
                            documentUri = null,
                            startedAt = startedAt,
                        ),
                    )
                    dbInserted = true
                    val exported = exportToFileInternal(
                        targetFile = tempZip,
                        backupId = backupId,
                        kind = KIND_MANUAL,
                        password = password?.takeIf { it.isNotEmpty() },
                        startedAt = startedAt,
                    )
                    onAfterExportBeforeAudit?.invoke()
                    currentCoroutineContext().ensureActive()
                    appContext.contentResolver.openOutputStream(targetUri, "wt")?.use { out ->
                        tempZip.inputStream().use { input -> input.copyTo(out) }
                        out.flush()
                    } ?: throw IOException("无法写入目标备份文件")
                    val finishedAt = System.currentTimeMillis()
                    activeDb.backup().updateFinishedSync(
                        id = backupId,
                        status = STATUS_SUCCEEDED,
                        documentUri = targetUri.toString(),
                        sha256 = exported.sha256,
                        sizeBytes = exported.sizeBytes,
                        finishedAt = finishedAt,
                        errorCode = null,
                    )
                    auditSucceeded = true
                    exported.copy(
                        documentUri = targetUri.toString(),
                        finishedAt = finishedAt,
                    )
                } catch (cancelled: CancellationException) {
                    if (dbInserted && !auditSucceeded) {
                        try {
                            (db ?: databaseProvider()).backup().updateFinishedSync(
                                id = backupId,
                                status = STATUS_FAILED,
                                documentUri = null,
                                sha256 = null,
                                sizeBytes = null,
                                finishedAt = System.currentTimeMillis(),
                                errorCode = "CANCELLED",
                            )
                        } catch (_: Exception) {
                        }
                    }
                    throw cancelled
                } catch (error: Exception) {
                    val code = shortErrorCode(error)
                    try {
                        val activeDb = db ?: databaseProvider()
                        if (dbInserted) {
                            activeDb.backup().updateFinishedSync(
                                id = backupId,
                                status = STATUS_FAILED,
                                documentUri = null,
                                sha256 = null,
                                sizeBytes = null,
                                finishedAt = System.currentTimeMillis(),
                                errorCode = code,
                            )
                        } else {
                            activeDb.backup().insertSync(
                                BackupMetadata(
                                    id = backupId,
                                    kind = KIND_MANUAL,
                                    status = STATUS_FAILED,
                                    formatVersion = BackupManifest.CURRENT_FORMAT_VERSION,
                                    schemaVersion = LedgerDatabase.CURRENT_SCHEMA_VERSION,
                                    documentUri = null,
                                    startedAt = startedAt,
                                    finishedAt = System.currentTimeMillis(),
                                    errorCode = code,
                                ),
                            )
                        }
                    } catch (_: Exception) {
                    }
                    throw error
                } finally {
                    tempZip.delete()
                }
            } finally {
                exportMutex.unlock()
            }
        } finally {
            writeGate.exitWrite()
        }
    }

    suspend fun createBackupToFile(
        targetFile: File,
        kind: String = KIND_MANUAL,
        password: String? = null,
    ): BackupMetadata = withContext(Dispatchers.IO) {
        check(writeGate.tryEnterWrite()) { "正在恢复账本，请稍后再试" }
        try {
            exportMutex.lock()
            try {
                val backupId = UUID.randomUUID().toString()
                val startedAt = System.currentTimeMillis()
                val uriStr = Uri.fromFile(targetFile).toString()
                var db: LedgerDatabase? = null
                var dbInserted = false
                var auditSucceeded = false
                try {
                    val activeDb = databaseProvider().also { db = it }
                    activeDb.backup().insertSync(
                        BackupMetadata(
                            id = backupId,
                            kind = kind,
                            status = STATUS_STARTED,
                            formatVersion = BackupManifest.CURRENT_FORMAT_VERSION,
                            schemaVersion = LedgerDatabase.CURRENT_SCHEMA_VERSION,
                            documentUri = null,
                            startedAt = startedAt,
                        ),
                    )
                    dbInserted = true
                    val exported = exportToFileInternal(
                        targetFile = targetFile,
                        backupId = backupId,
                        kind = kind,
                        password = password?.takeIf { it.isNotEmpty() },
                        startedAt = startedAt,
                    )
                    onAfterExportBeforeAudit?.invoke()
                    currentCoroutineContext().ensureActive()
                    val finishedAt = System.currentTimeMillis()
                    activeDb.backup().updateFinishedSync(
                        id = backupId,
                        status = STATUS_SUCCEEDED,
                        documentUri = uriStr,
                        sha256 = exported.sha256,
                        sizeBytes = exported.sizeBytes,
                        finishedAt = finishedAt,
                        errorCode = null,
                    )
                    auditSucceeded = true
                    exported.copy(
                        documentUri = uriStr,
                        finishedAt = finishedAt,
                    )
                } catch (cancelled: CancellationException) {
                    if (dbInserted && !auditSucceeded) {
                        try {
                            (db ?: databaseProvider()).backup().updateFinishedSync(
                                id = backupId,
                                status = STATUS_FAILED,
                                documentUri = null,
                                sha256 = null,
                                sizeBytes = null,
                                finishedAt = System.currentTimeMillis(),
                                errorCode = "CANCELLED",
                            )
                        } catch (_: Exception) {
                        }
                    }
                    throw cancelled
                } catch (error: Exception) {
                    val code = shortErrorCode(error)
                    try {
                        val activeDb = db ?: databaseProvider()
                        if (dbInserted) {
                            activeDb.backup().updateFinishedSync(
                                id = backupId,
                                status = STATUS_FAILED,
                                documentUri = null,
                                sha256 = null,
                                sizeBytes = null,
                                finishedAt = System.currentTimeMillis(),
                                errorCode = code,
                            )
                        } else {
                            activeDb.backup().insertSync(
                                BackupMetadata(
                                    id = backupId,
                                    kind = kind,
                                    status = STATUS_FAILED,
                                    formatVersion = BackupManifest.CURRENT_FORMAT_VERSION,
                                    schemaVersion = LedgerDatabase.CURRENT_SCHEMA_VERSION,
                                    documentUri = null,
                                    startedAt = startedAt,
                                    finishedAt = System.currentTimeMillis(),
                                    errorCode = code,
                                ),
                            )
                        }
                    } catch (_: Exception) {
                    }
                    throw error
                }
            } finally {
                exportMutex.unlock()
            }
        } finally {
            writeGate.exitWrite()
        }
    }

    private class StaleAutoBackupConfigException : Exception("自动备份配置已更新，已中止旧任务")

    suspend fun maybeRunAutoBackupOnAppOpen(
        nowEpochMs: Long? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): BackupMetadata? = withContext(Dispatchers.IO) {
        val myToken = synchronized(autoOpenStateLock) {
            autoOpenPending = true
            if (autoOpenOwnerToken != null) {
                return@withContext null
            }
            val token = ++autoOpenOwnerSeq
            autoOpenOwnerToken = token
            token
        }
        var lastResult: BackupMetadata? = null
        var passCount = 0
        try {
            while (true) {
                if (passCount > 0) {
                    onBeforeAutoOpenExitCheck?.invoke()
                }
                val shouldRunNext = synchronized(autoOpenStateLock) {
                    if (!autoOpenPending) {
                        if (autoOpenOwnerToken == myToken) {
                            autoOpenOwnerToken = null
                        }
                        false
                    } else {
                        autoOpenPending = false
                        true
                    }
                }
                if (!shouldRunNext) {
                    onAfterAutoOpenReleaseBeforeFinally?.invoke()
                    return@withContext lastResult
                }
                passCount++
                if (writeGate.isRestoreBlocking) {
                    return@withContext lastResult
                }
                val checkNow = nowEpochMs ?: System.currentTimeMillis()
                if (!AutoBackupPolicy.shouldRunOnAppOpen(localPrefs.currentConfig(), checkNow, zoneId)) {
                    continue
                }
                if (!writeGate.tryEnterWrite()) {
                    return@withContext lastResult
                }
                try {
                    exportMutex.lock()
                    try {
                        if (writeGate.isRestoreBlocking) {
                            return@withContext lastResult
                        }
                        for (attempt in 0 until 2) {
                            val effectiveNow = if (attempt == 0 && nowEpochMs != null) {
                                nowEpochMs
                            } else {
                                System.currentTimeMillis()
                            }
                            if (!AutoBackupPolicy.shouldRunOnAppOpen(localPrefs.currentConfig(), effectiveNow, zoneId)) {
                                break
                            }
                            try {
                                lastResult = runAutoBackupLocked()
                                break
                            } catch (_: StaleAutoBackupConfigException) {
                                continue
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                break
                            }
                        }
                    } finally {
                        exportMutex.unlock()
                    }
                } finally {
                    writeGate.exitWrite()
                }
            }
        } finally {
            synchronized(autoOpenStateLock) {
                if (autoOpenOwnerToken == myToken) {
                    autoOpenOwnerToken = null
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        lastResult
    }

    suspend fun runAutoBackupNow(): BackupMetadata = withContext(Dispatchers.IO) {
        check(writeGate.tryEnterWrite()) { "正在恢复账本，请稍后再试" }
        try {
            exportMutex.lock()
            try {
                for (attempt in 0 until 2) {
                    try {
                        return@withContext runAutoBackupLocked()
                    } catch (stale: StaleAutoBackupConfigException) {
                        if (attempt == 1) throw stale
                    }
                }
                throw StaleAutoBackupConfigException()
            } finally {
                exportMutex.unlock()
            }
        } finally {
            writeGate.exitWrite()
        }
    }

    suspend fun confirmDeletePendingCleanup(uriStr: String): Boolean = withContext(Dispatchers.IO) {
        check(writeGate.tryEnterWrite()) { "正在恢复账本，请稍后再试" }
        try {
            exportMutex.lock()
            try {
                val entry = localPrefs.pendingCleanupEntries().firstOrNull { it.uri == uriStr }
                val uri = Uri.parse(uriStr)
                val deleted = try {
                    safStorage.deleteDocument(uri) || !safDocumentStillExists(uri)
                } catch (_: FileNotFoundException) {
                    true
                }
                if (deleted) {
                    localPrefs.commitPendingCleanupResolution(
                        uri = uriStr,
                        untrackDocumentId = entry?.let(::resolveTrackedDocumentId),
                        expectedBackupId = entry?.backupId?.takeIf { it.isNotBlank() },
                    )
                }
                deleted
            } finally {
                exportMutex.unlock()
            }
        } finally {
            writeGate.exitWrite()
        }
    }

    suspend fun dismissPendingCleanup(uriStr: String) = withContext(Dispatchers.IO) {
        check(writeGate.tryEnterWrite()) { "正在恢复账本，请稍后再试" }
        try {
            exportMutex.lock()
            try {
                val entry = localPrefs.pendingCleanupEntries().firstOrNull { it.uri == uriStr }
                localPrefs.commitPendingCleanupResolution(
                    uri = uriStr,
                    untrackDocumentId = entry?.let(::resolveTrackedDocumentId),
                    expectedBackupId = entry?.backupId?.takeIf { it.isNotBlank() },
                )
            } finally {
                exportMutex.unlock()
            }
        } finally {
            writeGate.exitWrite()
        }
    }

    internal fun retryPendingSafCleanup() {
        val pending = localPrefs.pendingCleanupEntries()
        for (entry in pending) {
            val uri = Uri.parse(entry.uri)
            if (entry.requiresUserConfirmation) {
                val exists = try {
                    safDocumentStillExists(uri)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    true
                }
                if (!exists) {
                    try {
                        localPrefs.commitPendingCleanupResolution(
                            uri = entry.uri,
                            untrackDocumentId = resolveTrackedDocumentId(entry),
                            expectedBackupId = entry.backupId.takeIf { it.isNotBlank() },
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                    }
                }
                continue
            }
            when (inspectOwnershipForPendingCleanup(entry)) {
                CleanupOwnershipCheck.AlreadyMissing -> {
                    try {
                        localPrefs.commitPendingCleanupResolution(
                            uri = entry.uri,
                            untrackDocumentId = resolveTrackedDocumentId(entry),
                            expectedBackupId = entry.backupId.takeIf { it.isNotBlank() },
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                    }
                }
                CleanupOwnershipCheck.VerifiedOwned -> {
                    val deleted = try {
                        safStorage.deleteDocument(uri) || !safDocumentStillExists(uri)
                    } catch (_: FileNotFoundException) {
                        true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                    if (deleted) {
                        try {
                            localPrefs.commitPendingCleanupResolution(
                                uri = entry.uri,
                                untrackDocumentId = resolveTrackedDocumentId(entry),
                                expectedBackupId = entry.backupId.takeIf { it.isNotBlank() },
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                        }
                    }
                }
                CleanupOwnershipCheck.OwnershipMismatch -> {
                    try {
                        val docId = resolveTrackedDocumentId(entry)
                        localPrefs.markPendingCleanupOwnershipMismatch(
                            entry = entry.copy(
                                requiresUserConfirmation = true,
                                reason = "OWNERSHIP_MISMATCH",
                                trackedDocumentId = entry.trackedDocumentId ?: docId,
                            ),
                            untrackDocumentId = docId,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                    }
                }
                CleanupOwnershipCheck.TransientReadError -> {
                }
            }
        }
    }

    private fun resolveTrackedDocumentId(entry: PendingCleanupEntry): String? {
        entry.trackedDocumentId?.takeIf { it.isNotBlank() }?.let { return it }
        if (entry.reason != "ROTATION_FAILED" && entry.reason != "OWNERSHIP_MISMATCH") return null
        return try {
            safStorage.getDocumentId(Uri.parse(entry.uri))?.takeIf { it.isNotBlank() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun inspectOwnershipForPendingCleanup(entry: PendingCleanupEntry): CleanupOwnershipCheck {
        val expectedSha = entry.expectedSha256?.takeIf { it.isNotBlank() }
            ?: return CleanupOwnershipCheck.OwnershipMismatch
        if (entry.backupId.isBlank()) {
            return CleanupOwnershipCheck.OwnershipMismatch
        }
        val tempZip = File(inspectionTempDir(), "cleanup-check-${UUID.randomUUID()}.zip")
        return try {
            copyUriToFileBounded(Uri.parse(entry.uri), tempZip, BackupArchive.MAX_ARCHIVE_BYTES)
            val actualSha = BackupCrypto.sha256Hex(tempZip)
            val manifest = BackupArchive.readManifestOnly(tempZip)
            if (manifest.kind == KIND_AUTO && manifest.backupId == entry.backupId && actualSha == expectedSha) {
                CleanupOwnershipCheck.VerifiedOwned
            } else {
                CleanupOwnershipCheck.OwnershipMismatch
            }
        } catch (_: SourceDocumentMissingException) {
            CleanupOwnershipCheck.AlreadyMissing
        } catch (_: IllegalArgumentException) {
            CleanupOwnershipCheck.OwnershipMismatch
        } catch (_: ZipException) {
            CleanupOwnershipCheck.OwnershipMismatch
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            CleanupOwnershipCheck.TransientReadError
        } finally {
            tempZip.delete()
        }
    }

    internal fun safDocumentStillExists(uri: Uri): Boolean =
        try {
            safStorage.openInputStream(uri)?.use { true } ?: true
        } catch (_: FileNotFoundException) {
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true
        }

    private fun deleteSafDocumentOrRecordPendingCleanup(
        uri: Uri,
        displayName: String?,
        backupId: String,
        expectedSha256: String?,
        writeCompleted: Boolean,
        reason: String,
    ): Boolean {
        val deleted = try {
            safStorage.deleteDocument(uri) || !safDocumentStillExists(uri)
        } catch (_: FileNotFoundException) {
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (deleted) {
            try {
                localPrefs.removePendingCleanupEntry(uri.toString())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
        } else {
            val entry = PendingCleanupEntry(
                uri = uri.toString(),
                displayName = displayName,
                backupId = backupId,
                expectedSha256 = if (writeCompleted) expectedSha256 else null,
                requiresUserConfirmation = !writeCompleted || expectedSha256.isNullOrBlank(),
                reason = reason,
            )
            try {
                localPrefs.upsertPendingCleanupEntry(entry)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
        }
        return deleted
    }

    private suspend fun runAutoBackupLocked(): BackupMetadata {
        try {
            retryPendingSafCleanup()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }

        val startedAt = System.currentTimeMillis()
        val backupId = UUID.randomUUID().toString()
        val tempZip = File(appContext.cacheDir, "count-auto-$backupId.zip")
        var createdUri: Uri? = null
        var createdDisplayName: String? = null
        var exportedZipSha: String? = null
        var writeCompleted = false
        var dbInserted = false
        var publishedAndCommitted = false
        var cleanupAttempted = false
        val (config, loadedPassphrase) = localPrefs.snapshotConfigAndPassphrase()
        val expectedRevision = config.configRevision
        var db: LedgerDatabase? = null
        try {
            val activeDb = databaseProvider().also { db = it }
            val treeUriStr = config.treeUri?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("请先选择自动备份目录")
            val treeUri = Uri.parse(treeUriStr)
            if (!safStorage.hasPersistedReadWriteGrant(treeUri)) {
                throw SecurityException("自动备份目录读写权限已失效，请重新选择目录")
            }
            val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            val password = if (config.autoEncryptEnabled) {
                loadedPassphrase
                    ?: throw IllegalStateException("未找到自动备份加密口令，请重新设置")
            } else {
                null
            }

            activeDb.backup().insertSync(
                BackupMetadata(
                    id = backupId,
                    kind = KIND_AUTO,
                    status = STATUS_STARTED,
                    formatVersion = BackupManifest.CURRENT_FORMAT_VERSION,
                    schemaVersion = LedgerDatabase.CURRENT_SCHEMA_VERSION,
                    startedAt = startedAt,
                ),
            )
            dbInserted = true

            val exported = exportToFileInternal(
                targetFile = tempZip,
                backupId = backupId,
                kind = KIND_AUTO,
                password = password,
                startedAt = startedAt,
            )
            exportedZipSha = exported.sha256
            onAfterLocalExportBeforePublish?.invoke()
            currentCoroutineContext().ensureActive()

            val timestamp = FILE_TIME_FORMATTER.format(Instant.ofEpochMilli(startedAt).atZone(ZoneId.systemDefault()))
            val fileName = "count-auto-$timestamp.zip"
            createdDisplayName = fileName

            val committed = localPrefs.withConfigRevisionLock(expectedRevision, treeUriStr) {
                val uri = safStorage.createDocument(
                    parentDocUri,
                    "application/zip",
                    fileName,
                ) ?: throw IOException("无法在所选目录创建备份文件，请重新授权目录")
                createdUri = uri

                safStorage.openOutputStream(uri)?.use { out ->
                    tempZip.inputStream().use { input -> input.copyTo(out) }
                    out.flush()
                } ?: throw IOException("无法写入自动备份文件")
                writeCompleted = true

                val createdDocId = try {
                    safStorage.getDocumentId(uri)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                val finishedAt = System.currentTimeMillis()
                val updatedRows = activeDb.backup().updateFinishedSync(
                    id = backupId,
                    status = STATUS_SUCCEEDED,
                    documentUri = uri.toString(),
                    sha256 = exported.sha256,
                    sizeBytes = exported.sizeBytes,
                    finishedAt = finishedAt,
                    errorCode = null,
                )
                check(updatedRows > 0) { "自动备份审计记录更新失败" }
                commitAutoBackupSuccess(
                    treeUri = treeUriStr,
                    documentId = createdDocId,
                    backupId = backupId,
                    finishedAt = finishedAt,
                    sha256Hex = exported.sha256,
                )
                publishedAndCommitted = true
                exported.copy(
                    documentUri = uri.toString(),
                    finishedAt = finishedAt,
                )
            } ?: throw StaleAutoBackupConfigException()

            try {
                rotateAutoBackupsInSaf(treeUri, treeUriStr, parentDocId, expectedRevision)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
            return committed
        } catch (stale: StaleAutoBackupConfigException) {
            cleanupAttempted = true
            val cleanupOk = createdUri?.let { uri ->
                deleteSafDocumentOrRecordPendingCleanup(
                    uri = uri,
                    displayName = createdDisplayName,
                    backupId = backupId,
                    expectedSha256 = exportedZipSha,
                    writeCompleted = writeCompleted,
                    reason = "CONFIG_CHANGED",
                )
            } ?: true
            val errCode = if (cleanupOk) "CONFIG_CHANGED" else "CONFIG_CHANGED_CLEANUP_PENDING"
            if (!cleanupOk) {
                try {
                    localPrefs.recordAutoRunResultIfRevisionMatches(expectedRevision, System.currentTimeMillis(), errCode)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                }
            }
            try {
                val activeDb = db ?: databaseProvider()
                if (dbInserted) {
                    activeDb.backup().updateFinishedSync(
                        id = backupId,
                        status = STATUS_FAILED,
                        documentUri = null,
                        sha256 = null,
                        sizeBytes = null,
                        finishedAt = System.currentTimeMillis(),
                        errorCode = errCode,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
            throw stale
        } catch (cancelled: CancellationException) {
            if (!publishedAndCommitted) {
                cleanupAttempted = true
                createdUri?.let { uri ->
                    deleteSafDocumentOrRecordPendingCleanup(
                        uri = uri,
                        displayName = createdDisplayName,
                        backupId = backupId,
                        expectedSha256 = exportedZipSha,
                        writeCompleted = writeCompleted,
                        reason = "CANCELLED",
                    )
                }
                if (dbInserted) {
                    try {
                        (db ?: databaseProvider()).backup().updateFinishedSync(
                            id = backupId,
                            status = STATUS_FAILED,
                            documentUri = null,
                            sha256 = null,
                            sizeBytes = null,
                            finishedAt = System.currentTimeMillis(),
                            errorCode = "CANCELLED",
                        )
                    } catch (_: Exception) {
                    }
                }
            }
            throw cancelled
        } catch (error: Exception) {
            val cleanupOk = if (!publishedAndCommitted) {
                cleanupAttempted = true
                createdUri?.let { uri ->
                    deleteSafDocumentOrRecordPendingCleanup(
                        uri = uri,
                        displayName = createdDisplayName,
                        backupId = backupId,
                        expectedSha256 = exportedZipSha,
                        writeCompleted = writeCompleted,
                        reason = if (writeCompleted) "AUDIT_OR_COMMIT_FAILED" else "INCOMPLETE_WRITE",
                    )
                } ?: true
            } else {
                true
            }
            val errCode = if (!cleanupOk) "CLEANUP_PENDING" else shortErrorCode(error)
            try {
                localPrefs.recordAutoRunResultIfRevisionMatches(expectedRevision, System.currentTimeMillis(), errCode)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
            try {
                val activeDb = db ?: databaseProvider()
                if (dbInserted) {
                    activeDb.backup().updateFinishedSync(
                        id = backupId,
                        status = STATUS_FAILED,
                        documentUri = null,
                        sha256 = null,
                        sizeBytes = null,
                        finishedAt = System.currentTimeMillis(),
                        errorCode = errCode,
                    )
                } else {
                    activeDb.backup().insertSync(
                        BackupMetadata(
                            id = backupId,
                            kind = KIND_AUTO,
                            status = STATUS_FAILED,
                            formatVersion = BackupManifest.CURRENT_FORMAT_VERSION,
                            schemaVersion = LedgerDatabase.CURRENT_SCHEMA_VERSION,
                            startedAt = startedAt,
                            finishedAt = System.currentTimeMillis(),
                            errorCode = errCode,
                        ),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
            throw error
        } finally {
            if (!publishedAndCommitted && !cleanupAttempted) {
                createdUri?.let { uri ->
                    deleteSafDocumentOrRecordPendingCleanup(
                        uri = uri,
                        displayName = createdDisplayName,
                        backupId = backupId,
                        expectedSha256 = exportedZipSha,
                        writeCompleted = writeCompleted,
                        reason = if (writeCompleted) "AUDIT_OR_COMMIT_FAILED" else "INCOMPLETE_WRITE",
                    )
                }
            }
            tempZip.delete()
        }
    }

    suspend fun inspectBackupUri(uri: Uri): BackupInspection {
        (appContext as? LedgerApplication)?.restoreCleanup?.join()
        val tempZip = File(appContext.noBackupFilesDir, "inspect-${UUID.randomUUID()}.zip")
        var handedOff = false
        try {
            val inspection = withContext(Dispatchers.IO) {
                val callerContext = currentCoroutineContext()
                copyUriToFileBounded(
                    uri = uri,
                    target = tempZip,
                    maxBytes = BackupArchive.MAX_ARCHIVE_BYTES,
                    checkCancelled = { callerContext.ensureActive() },
                )
                val manifest = BackupArchive.readManifestOnly(tempZip)
                require(manifest.schemaVersion <= LedgerDatabase.CURRENT_SCHEMA_VERSION) {
                    "备份版本（Schema ${manifest.schemaVersion}）高于当前应用支持版本，请先升级应用"
                }
                callerContext.ensureActive()
                onBeforeInspectReturn?.invoke()
                BackupInspection(manifest = manifest, tempZipFile = tempZip)
            }
            handedOff = true
            return inspection
        } finally {
            if (!handedOff) {
                tempZip.delete()
            }
        }
    }

    suspend fun restoreFromUri(
        sourceUri: Uri,
        password: String? = null,
        emergencyRecovery: Boolean = false,
    ): BackupManifest = withContext(Dispatchers.IO) {
        val inspection = inspectBackupUri(sourceUri)
        try {
            restoreFromFile(inspection.tempZipFile, password, emergencyRecovery = emergencyRecovery)
        } finally {
            inspection.cleanup()
        }
    }

    suspend fun restoreFromFile(
        sourceZip: File,
        password: String? = null,
        emergencyRecovery: Boolean = false,
    ): BackupManifest = withContext(Dispatchers.IO) {
        val manifest = BackupArchive.readManifestOnly(sourceZip)
        require(manifest.schemaVersion <= LedgerDatabase.CURRENT_SCHEMA_VERSION) {
            "备份版本（Schema ${manifest.schemaVersion}）高于当前应用支持版本，请先升级应用"
        }

        // Never let startup cleanup race a new restore in this process.
        (appContext as? LedgerApplication)?.restoreCleanup?.join()
        val tempDbName = "restore-verify-${UUID.randomUUID()}.db"
        val tempDbFile = appContext.getDatabasePath(tempDbName)
        // Android can evict cache files between extraction and decryption under storage pressure.
        val extractedEntryFile = File(appContext.noBackupFilesDir, "restore-entry-${UUID.randomUUID()}.bin")
        val cleanValidatedFile = File(appContext.noBackupFilesDir, "restore-clean-${UUID.randomUUID()}.db")
        var isolatedDb: LedgerDatabase? = null
        try {
            val maxEntryBytes = if (manifest.encrypted) {
                BackupArchive.MAX_ENCRYPTED_PAYLOAD_BYTES
            } else {
                BackupArchive.MAX_PAYLOAD_BYTES
            }
            val extracted = BackupArchive.extractPayloadToFile(
                zipFile = sourceZip,
                expectedEntry = manifest.payloadEntry,
                targetFile = extractedEntryFile,
                maxBytes = maxEntryBytes,
            )

            tempDbFile.parentFile?.mkdirs()
            if (manifest.encrypted) {
                val crypto = manifest.crypto ?: throw IllegalArgumentException("加密备份缺少密钥参数")
                require(extracted.sha256Hex == manifest.ciphertextSha256) { "备份密文校验失败，文件可能已损坏" }
                val pwdChars = password?.toCharArray() ?: throw BackupInvalidPasswordException("请输入备份密码")
                val decrypted = try {
                    BackupCrypto.decryptAesGcmFile(
                        cipherFile = extractedEntryFile,
                        plainFile = tempDbFile,
                        password = pwdChars,
                        saltB64 = crypto.saltB64,
                        ivB64 = crypto.ivB64,
                        iterations = crypto.iterations,
                        chunkSize = crypto.chunkSize,
                        aad = manifest.aadBytes(),
                        maxPlainBytes = BackupArchive.MAX_PAYLOAD_BYTES,
                    )
                } finally {
                    pwdChars.fill('\u0000')
                }
                require(decrypted.plaintextSizeBytes == manifest.payloadSizeBytes) { "备份数据库体积校验不一致" }
                require(decrypted.plaintextSha256 == manifest.payloadSha256) { "备份数据库 SHA-256 校验失败" }
            } else {
                require(extracted.sizeBytes == manifest.payloadSizeBytes) { "备份数据库体积校验不一致" }
                require(extracted.sha256Hex == manifest.payloadSha256) { "备份数据库 SHA-256 校验失败" }
                extractedEntryFile.copyTo(tempDbFile, overwrite = true)
            }
            extractedEntryFile.delete()
            DatabaseSwapper.deleteSidecars(tempDbFile)

            validateSqliteMagic(tempDbFile)
            val rawUserVersion = readSqliteUserVersion(tempDbFile)
            require(rawUserVersion in 1..LedgerDatabase.CURRENT_SCHEMA_VERSION) {
                "数据库 Schema 版本不受支持：$rawUserVersion"
            }
            require(rawUserVersion == manifest.schemaVersion) {
                "备份清单版本（Schema ${manifest.schemaVersion}）与数据库版本（Schema $rawUserVersion）不一致"
            }
            verifyManifestCountsAgainstRawDb(tempDbFile, rawUserVersion, manifest.counts)

            isolatedDb = LedgerDatabase.openExistingForMigration(appContext, tempDbName)
            validateAndNormalizeIsolatedDb(isolatedDb)
            // Consent belongs to this installation and cannot be transferred by a backup.
            isolatedDb.openHelper.writableDatabase.execSQL("UPDATE recurring_rule SET auto_post=0 WHERE auto_post=1")
            if (cleanValidatedFile.exists()) cleanValidatedFile.delete()
            val escapedClean = cleanValidatedFile.absolutePath.replace("'", "''")
            isolatedDb.openHelper.writableDatabase.execSQL("VACUUM INTO '$escapedClean'")
            isolatedDb.close()
            isolatedDb = null
            DatabaseSwapper.deleteSidecars(tempDbFile)

            writeGate.withExclusiveRestore {
                exportMutex.lock()
                try {
                    try {
                        AutomationOverlayController.shared(appContext).dismiss()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                    }
                    try {
                        appContext.getSystemService(NotificationManager::class.java)?.cancelAll()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                    }

                    DatabaseSwapper.ensureDirectoriesDurable(preRestoreDir, durableRootFor(preRestoreDir))
                    val preTimestamp = FILE_TIME_FORMATTER.format(Instant.now().atZone(ZoneId.systemDefault()))
                    val preRestoreFile = File(preRestoreDir, "count-pre-restore-$preTimestamp-${UUID.randomUUID().toString().take(6)}.zip")
                    var preRestoreSucceeded = false
                    val preRestoreMeta: BackupMetadata? = try {
                        exportToFileInternal(
                            targetFile = preRestoreFile,
                            backupId = UUID.randomUUID().toString(),
                            kind = KIND_PRE_RESTORE,
                            password = null,
                            startedAt = System.currentTimeMillis(),
                        ).also { preRestoreSucceeded = true }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (!emergencyRecovery) {
                            throw IllegalStateException("恢复前预备份失败，已中止恢复并保留当前数据：${error.message}", error)
                        }
                        null
                    } finally {
                        if (!preRestoreSucceeded) {
                            preRestoreFile.delete()
                        }
                    }

                    val preRecord: BackupMetadata? = if (preRestoreMeta != null) {
                        preRestoreMeta.copy(
                            documentUri = Uri.fromFile(preRestoreFile).toString(),
                            finishedAt = System.currentTimeMillis(),
                        )
                    } else {
                        // Emergency recovery when live DB is corrupted: preserve raw DB/WAL/swap files before replacing.
                        preserveCorruptedLiveFilesToQuarantine(liveDbFileProvider(), preTimestamp)
                        null
                    }
                    onReplaceDatabase(cleanValidatedFile, preRecord, preRecord == null)
                    prunePreRestoreFiles(preRestoreDir, MAX_PRE_RESTORE_KEEP)
                    refreshLocalPreRestoreSnapshots()
                    manifest
                } finally {
                    exportMutex.unlock()
                }
            }
        } finally {
            try {
                isolatedDb?.close()
            } catch (_: Exception) {
            }
            extractedEntryFile.delete()
            appContext.deleteDatabase(tempDbName)
            DatabaseSwapper.deleteSidecars(tempDbFile)
            try {
                cleanValidatedFile.delete()
                DatabaseSwapper.deleteSidecars(cleanValidatedFile)
            } catch (_: Exception) {
            }
        }
    }

    private fun durableRootFor(dir: File): File? {
        val absPath = dir.absoluteFile.toPath().normalize()
        val filesRoot = appContext.filesDir.absoluteFile
        if (absPath.startsWith(filesRoot.toPath().normalize())) {
            return filesRoot
        }
        val cacheRoot = appContext.cacheDir.absoluteFile
        if (absPath.startsWith(cacheRoot.toPath().normalize())) {
            return cacheRoot
        }
        return null
    }

    private fun preserveCorruptedLiveFilesToQuarantine(liveDbFile: File, timestamp: String) {
        val candidates = listOf(
            liveDbFile,
            File("${liveDbFile.path}-wal"),
            File("${liveDbFile.path}-shm"),
            File("${liveDbFile.path}-journal"),
            DatabaseSwapper.backupOldFile(liveDbFile),
            DatabaseSwapper.backupOldStageFile(liveDbFile),
            DatabaseSwapper.commitMarkerFile(liveDbFile),
            DatabaseSwapper.commitMarkerStageFile(liveDbFile),
            DatabaseSwapper.stagedNewFile(liveDbFile),
        ).filter { it.isFile }
        if (candidates.isEmpty()) return
        val quarantineDir = File(
            preRestoreDir,
            "corrupted-quarantine-$timestamp-${UUID.randomUUID().toString().take(6)}",
        )
        val quarantineRoot = durableRootFor(quarantineDir)
        try {
            DatabaseSwapper.ensureDirectoriesDurable(quarantineDir, quarantineRoot)
            for (src in candidates) {
                val dst = File(quarantineDir, src.name)
                DatabaseSwapper.fsyncCopyAndPublishAtomically(src, dst, quarantineRoot)
                check(dst.exists() && dst.length() == src.length()) {
                    "异常账本原始文件 ${src.name} 备份长度不一致"
                }
            }
            DatabaseSwapper.syncDirectory(quarantineDir)
            DatabaseSwapper.syncDirectory(preRestoreDir)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw IllegalStateException("无法保全异常账本原始文件，已中止恢复并保留现场：${error.message}", error)
        }
    }

    private fun exportToFileInternal(
        targetFile: File,
        backupId: String,
        kind: String,
        password: String?,
        startedAt: Long,
    ): BackupMetadata {
        val tempDb = File(appContext.cacheDir, "vacuum-$backupId.db")
        val cipherTemp = File(appContext.cacheDir, "cipher-$backupId.enc")
        val tempZip = File(appContext.cacheDir, "stage-$backupId.zip")
        try {
            if (tempDb.exists()) tempDb.delete()
            tempDb.parentFile?.mkdirs()

            val liveDb = databaseProvider().openHelper.writableDatabase
            val escapedPath = tempDb.absolutePath.replace("'", "''")
            liveDb.execSQL("VACUUM INTO '$escapedPath'")

            val (schemaVersion, counts) = sanitizeAndCountExportedCopy(tempDb, backupId)
            val payloadSize = tempDb.length()
            require(payloadSize in 1L..BackupArchive.MAX_PAYLOAD_BYTES) { "导出数据库体积超出上限" }
            val payloadSha = BackupCrypto.sha256Hex(tempDb)

            val manifest: BackupManifest
            if (!password.isNullOrEmpty()) {
                val (saltB64, ivB64) = BackupCrypto.generateSaltAndIvB64()
                val baseManifest = BackupManifest(
                    appVersion = appVersionName,
                    schemaVersion = schemaVersion,
                    backupId = backupId,
                    kind = kind,
                    createdAt = startedAt,
                    encrypted = true,
                    payloadEntry = BackupArchive.ENCRYPTED_PAYLOAD_ENTRY,
                    payloadSha256 = payloadSha,
                    payloadSizeBytes = payloadSize,
                    ciphertextSha256 = "0".repeat(64),
                    crypto = BackupCryptoSpec(
                        iterations = BackupCrypto.DEFAULT_ITERATIONS,
                        chunkSize = BackupCrypto.DEFAULT_CHUNK_SIZE,
                        saltB64 = saltB64,
                        ivB64 = ivB64,
                    ),
                    counts = counts,
                )
                val pwdChars = password.toCharArray()
                val encrypted = try {
                    BackupCrypto.encryptAesGcmFile(
                        plainFile = tempDb,
                        cipherFile = cipherTemp,
                        password = pwdChars,
                        saltB64 = saltB64,
                        ivB64 = ivB64,
                        iterations = BackupCrypto.DEFAULT_ITERATIONS,
                        chunkSize = BackupCrypto.DEFAULT_CHUNK_SIZE,
                        aad = baseManifest.aadBytes(),
                    )
                } finally {
                    pwdChars.fill('\u0000')
                }
                manifest = baseManifest.copy(ciphertextSha256 = encrypted.ciphertextSha256)
                BackupArchive.writeZipFromFile(tempZip, manifest, cipherTemp)
            } else {
                manifest = BackupManifest(
                    appVersion = appVersionName,
                    schemaVersion = schemaVersion,
                    backupId = backupId,
                    kind = kind,
                    createdAt = startedAt,
                    encrypted = false,
                    payloadEntry = BackupArchive.PLAIN_PAYLOAD_ENTRY,
                    payloadSha256 = payloadSha,
                    payloadSizeBytes = payloadSize,
                    counts = counts,
                )
                BackupArchive.writeZipFromFile(tempZip, manifest, tempDb)
            }

            val verifiedManifest = BackupArchive.readManifestOnly(tempZip)
            check(verifiedManifest.backupId == backupId && verifiedManifest.payloadSha256 == payloadSha) {
                "生成的备份包校验不一致"
            }

            DatabaseSwapper.fsyncCopyAndPublishAtomically(tempZip, targetFile)
            val zipSha = BackupCrypto.sha256Hex(targetFile)
            val zipSize = targetFile.length()
            return BackupMetadata(
                id = backupId,
                kind = kind,
                status = STATUS_SUCCEEDED,
                formatVersion = BackupManifest.CURRENT_FORMAT_VERSION,
                schemaVersion = schemaVersion,
                sha256 = zipSha,
                sizeBytes = zipSize,
                startedAt = startedAt,
                finishedAt = System.currentTimeMillis(),
            )
        } finally {
            tempDb.delete()
            cipherTemp.delete()
            tempZip.delete()
        }
    }

    private fun validateAndSanitizeSettingsJson(rawJson: String?, errorContext: String): String? {
        if (rawJson.isNullOrBlank()) {
            throw IllegalStateException("$errorContext：settings_json 缺失或为空")
        }
        val parsed = try {
            parseStrictJsonObject(rawJson, maxDepth = 16)
        } catch (error: Exception) {
            throw IllegalStateException("$errorContext：settings_json 格式损坏：${error.message}", error)
        }
        val locationKeys = dev.count.ledger.data.BillLocationSetting.entries.map { it.key }
        val keysToRemove = parsed.keys.filter {
            it.startsWith("backup_auto_") || it.startsWith("saf_") || it in locationKeys
        }
        if (keysToRemove.isEmpty()) return null
        val obj = JSONObject(rawJson)
        keysToRemove.forEach { obj.remove(it) }
        return obj.toString()
    }

    private fun sanitizeAndCountExportedCopy(tempDb: File, currentBackupId: String): Pair<Int, BackupCounts> {
        SQLiteDatabase.openDatabase(
            tempDb.path,
            null,
            SQLiteDatabase.OPEN_READWRITE,
            DatabaseSwapper.NO_DELETE_ERROR_HANDLER,
        ).use { sqlite ->
            sqlite.rawQuery("SELECT id, settings_json FROM app_settings", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val rowId = cursor.getLong(0)
                    val sanitized = validateAndSanitizeSettingsJson(
                        cursor.getString(1),
                        "无法导出安全备份",
                    )
                    if (sanitized != null) {
                        sqlite.execSQL(
                            "UPDATE app_settings SET settings_json = ? WHERE id = ?",
                            arrayOf<Any>(sanitized, rowId),
                        )
                    }
                }
            }
            sqlite.execSQL("DELETE FROM backup_metadata WHERE id = ?", arrayOf(currentBackupId))
            sqlite.execSQL("UPDATE backup_metadata SET document_uri = NULL WHERE document_uri IS NOT NULL")

            val schemaVersion = sqlite.rawQuery("PRAGMA user_version", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else LedgerDatabase.CURRENT_SCHEMA_VERSION
            }
            fun count(sql: String): Long = sqlite.rawQuery(sql, null).use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            }
            val counts = BackupCounts(
                accounts = count("SELECT COUNT(*) FROM account"),
                categories = count("SELECT COUNT(*) FROM category"),
                liveTransactions = count("SELECT COUNT(*) FROM business_transaction WHERE is_deleted = 0"),
                deletedTransactions = count("SELECT COUNT(*) FROM business_transaction WHERE is_deleted = 1"),
                allocations = count("SELECT COUNT(*) FROM consumption_allocation"),
                budgetPlans = count("SELECT COUNT(*) FROM budget_plan"),
                tags = count("SELECT COUNT(*) FROM tag"),
                transactionTags = count("SELECT COUNT(*) FROM transaction_tag"),
                recognitionTasks = count("SELECT COUNT(*) FROM recognition_task"),
                classificationRules = count("SELECT COUNT(*) FROM classification_rule"),
                recurringOccurrences = count("SELECT COUNT(*) FROM recurring_occurrence"),
                recurringRuleRevisions = count("SELECT COUNT(*) FROM recurring_rule"),
                categoryAccountPreferences = count("SELECT COUNT(*) FROM category_account_preference"),
            )
            sqlite.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst() }
            return schemaVersion to counts
        }
    }

    private fun verifyManifestCountsAgainstRawDb(rawDbFile: File, schemaVersion: Int, expected: BackupCounts) {
        SQLiteDatabase.openDatabase(
            rawDbFile.path,
            null,
            SQLiteDatabase.OPEN_READONLY,
            DatabaseSwapper.NO_DELETE_ERROR_HANDLER,
        ).use { sqlite ->
            fun count(sql: String): Long = sqlite.rawQuery(sql, null).use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            }
            require(count("SELECT COUNT(*) FROM account") == expected.accounts) { "备份账户数量与清单不一致" }
            require(count("SELECT COUNT(*) FROM category") == expected.categories) { "备份分类数量与清单不一致" }

            if (schemaVersion >= 2) {
                require(count("SELECT COUNT(*) FROM business_transaction WHERE is_deleted = 0") == expected.liveTransactions) {
                    "备份有效账单数量与清单不一致"
                }
                require(count("SELECT COUNT(*) FROM business_transaction WHERE is_deleted = 1") == expected.deletedTransactions) {
                    "备份回收站账单数量与清单不一致"
                }
            } else {
                require(expected.liveTransactions == 0L && expected.deletedTransactions == 0L) {
                    "Schema 1 备份不应包含交易记录计数"
                }
            }

            if (schemaVersion >= 3) {
                require(count("SELECT COUNT(*) FROM consumption_allocation") == expected.allocations) {
                    "备份返还分配数量与清单不一致"
                }
            } else {
                require(expected.allocations == 0L) { "Schema $schemaVersion 备份不应包含返还分配计数" }
            }

            if (schemaVersion >= 4) {
                require(count("SELECT COUNT(*) FROM budget_plan") == expected.budgetPlans) { "备份预算数量与清单不一致" }
                require(count("SELECT COUNT(*) FROM tag") == expected.tags) { "备份标签数量与清单不一致" }
            } else {
                require(expected.budgetPlans == 0L && expected.tags == 0L) {
                    "Schema $schemaVersion 备份不应包含预算或标签计数"
                }
            }

            if (schemaVersion >= 8) {
                require(count("SELECT COUNT(*) FROM recognition_task") == expected.recognitionTasks) {
                    "备份识别任务数量与清单不一致"
                }
            } else {
                require(expected.recognitionTasks == 0L) { "Schema $schemaVersion 备份不应包含识别任务计数" }
            }

            if (schemaVersion >= 9) {
                require(count("SELECT COUNT(*) FROM transaction_tag") == expected.transactionTags) {
                    "备份账单标签数量与清单不一致"
                }
            } else {
                require(expected.transactionTags == 0L) { "Schema $schemaVersion 备份不应包含账单标签计数" }
            }

            val occurrences = if (schemaVersion >= 15) count("SELECT COUNT(*) FROM recurring_occurrence") else 0L
            require(occurrences == expected.recurringOccurrences) { "周期执行记录数与备份清单不一致" }
            val revisions = if (schemaVersion >= 14) count("SELECT COUNT(*) FROM recurring_rule") else 0L
            require(revisions == expected.recurringRuleRevisions) { "周期规则版本数与备份清单不一致" }
            if (schemaVersion >= 10) {
                require(count("SELECT COUNT(*) FROM classification_rule") == expected.classificationRules) {
                    "备份分类记忆规则数量与清单不一致"
                }
                require(count("SELECT COUNT(*) FROM category_account_preference") == expected.categoryAccountPreferences) {
                    "备份分类常用账户数量与清单不一致"
                }
            } else {
                require(expected.classificationRules == 0L && expected.categoryAccountPreferences == 0L) {
                    "Schema $schemaVersion 备份不应包含分类记忆规则计数"
                }
            }
        }
    }

    private suspend fun validateAndNormalizeIsolatedDb(db: LedgerDatabase) {
        val writable = db.openHelper.writableDatabase
        writable.query("PRAGMA integrity_check").use { cursor ->
            check(cursor.moveToFirst() && cursor.getString(0).equals("ok", ignoreCase = true)) {
                "数据库完整性校验失败"
            }
        }
        writable.query("PRAGMA foreign_key_check").use { cursor ->
            check(!cursor.moveToFirst()) { "备份数据库存在外键引用错误" }
        }

        verifyCanonicalSchemaAgainstSeedAsset(writable)

        val firstRuleDay = java.time.LocalDate.of(1900, 1, 1).toEpochDay()
        val lastRuleDay = java.time.LocalDate.of(2100, 12, 31).toEpochDay()
        val integerChecks = listOf(
            "recurring_occurrence" to """SELECT COUNT(*) FROM recurring_occurrence
                WHERE typeof(planned_day)<>'integer' OR planned_day NOT BETWEEN $firstRuleDay AND $lastRuleDay
                   OR typeof(revision)<>'integer' OR (transaction_id IS NOT NULL AND typeof(transaction_id)<>'integer')""",
            "recurring_rule" to """SELECT COUNT(*) FROM recurring_rule
                WHERE typeof(amount_minor)<>'integer' OR amount_minor <= 0
                   OR typeof(revision)<>'integer' OR typeof(scheduled_day)<>'integer'
                   OR (next_day IS NOT NULL AND (typeof(next_day)<>'integer' OR next_day<start_day
                       OR next_day<effective_day OR next_day>$lastRuleDay+366))
                   OR typeof(start_day)<>'integer' OR start_day NOT BETWEEN $firstRuleDay AND $lastRuleDay
                   OR typeof(effective_day)<>'integer' OR effective_day NOT BETWEEN $firstRuleDay AND $lastRuleDay""",
            "business_transaction" to """SELECT COUNT(*) FROM business_transaction
                WHERE typeof(settlement_minor)<>'integer'
                   OR typeof(occurred_at)<>'integer'
                   OR typeof(utc_offset_min)<>'integer' OR utc_offset_min < -840 OR utc_offset_min > 840
                   OR typeof(discount_minor)<>'integer' OR discount_minor < 0
                   OR typeof(fee_minor)<>'integer' OR fee_minor < 0
                   OR typeof(created_at)<>'integer'
                   OR typeof(updated_at)<>'integer'
                   OR typeof(is_deleted)<>'integer'
                   OR (deleted_at IS NOT NULL AND typeof(deleted_at)<>'integer')
                   OR typeof(version)<>'integer'
                   OR typeof(exclude_from_stats)<>'integer'
                   OR typeof(exclude_from_budget)<>'integer'""",
            "account_entry" to """SELECT COUNT(*) FROM account_entry
                WHERE typeof(delta_minor)<>'integer'
                   OR typeof(reconciled)<>'integer'
                   OR (reconciled_at IS NOT NULL AND typeof(reconciled_at)<>'integer')""",
            "consumption_allocation" to "SELECT COUNT(*) FROM consumption_allocation WHERE typeof(amount_minor)<>'integer'",
            "settlement_case" to """SELECT COUNT(*) FROM settlement_case
                WHERE (aa_participants IS NOT NULL AND (
                       kind <> 'AA' OR typeof(aa_participants) <> 'integer' OR aa_participants NOT BETWEEN 2 AND 2147483647
                       OR expected_receipt_minor IS NULL OR expected_receipt_minor <= 0
                       OR expected_receipt_minor <> (SELECT (t.settlement_minor / aa_participants) * (aa_participants - 1)
                           FROM business_transaction t WHERE t.id = settlement_case.expense_id)))
                   OR (expected_receipt_minor IS NOT NULL AND (typeof(expected_receipt_minor)<>'integer' OR expected_receipt_minor < 0))
                   OR typeof(version)<>'integer'
                   OR typeof(auto_closed)<>'integer'
                   OR (closed_at IS NOT NULL AND typeof(closed_at)<>'integer')""",
            "receipt_income" to "SELECT COUNT(*) FROM receipt_income WHERE typeof(amount_minor)<>'integer'",
            "budget_period" to "SELECT COUNT(*) FROM budget_period WHERE typeof(limit_minor)<>'integer'",
            "transaction_item" to """SELECT COUNT(*) FROM transaction_item
                WHERE typeof(line_no)<>'integer' OR line_no < 1 OR line_no > ${Int.MAX_VALUE}
                   OR (observed_settlement_minor IS NOT NULL AND (typeof(observed_settlement_minor)<>'integer' OR observed_settlement_minor < 0))""",
            "account" to """SELECT COUNT(*) FROM account
                WHERE typeof(opening_minor)<>'integer'
                   OR typeof(opening_at)<>'integer'
                   OR typeof(sort_order)<>'integer' OR sort_order < ${Int.MIN_VALUE} OR sort_order > ${Int.MAX_VALUE}
                   OR typeof(archived)<>'integer'
                   OR typeof(version)<>'integer'""",
            "category" to """SELECT COUNT(*) FROM category
                WHERE typeof(sort_order)<>'integer' OR sort_order < ${Int.MIN_VALUE} OR sort_order > ${Int.MAX_VALUE}
                   OR typeof(archived)<>'integer'""",
            "app_settings" to """SELECT COUNT(*) FROM app_settings
                WHERE typeof(id)<>'integer'
                   OR typeof(format_version)<>'integer' OR format_version < 1 OR format_version > ${Int.MAX_VALUE}
                   OR typeof(updated_at)<>'integer'""",
            "backup_metadata" to """SELECT COUNT(*) FROM backup_metadata
                WHERE typeof(format_version)<>'integer' OR format_version < 1 OR format_version > ${Int.MAX_VALUE}
                   OR typeof(schema_version)<>'integer' OR schema_version < 1 OR schema_version > ${Int.MAX_VALUE}
                   OR (size_bytes IS NOT NULL AND typeof(size_bytes)<>'integer')
                   OR typeof(started_at)<>'integer'
                   OR (finished_at IS NOT NULL AND typeof(finished_at)<>'integer')""",
            "recognition_task" to """SELECT COUNT(*) FROM recognition_task
                WHERE typeof(capture_at)<>'integer'
                   OR typeof(attempt_count)<>'integer' OR attempt_count < 0 OR attempt_count > ${Int.MAX_VALUE}
                   OR typeof(version)<>'integer'
                   OR typeof(created_at)<>'integer'
                   OR typeof(updated_at)<>'integer'
                   OR (saved_transaction_id IS NOT NULL AND typeof(saved_transaction_id)<>'integer')
                   OR (base_transaction_version IS NOT NULL AND typeof(base_transaction_version)<>'integer')
                   OR (next_retry_at IS NOT NULL AND typeof(next_retry_at)<>'integer')""",
            "legacy_original_amount" to """SELECT COUNT(*) FROM legacy_original_amount
                WHERE typeof(transaction_id)<>'integer'
                   OR (item_id IS NOT NULL AND typeof(item_id)<>'integer')
                   OR typeof(amount_minor)<>'integer'
                   OR typeof(fraction_digits)<>'integer' OR fraction_digits < 0 OR fraction_digits > ${Int.MAX_VALUE}""",
            "debt_case" to """SELECT COUNT(*) FROM debt_case
                WHERE typeof(id)<>'integer' OR typeof(version)<>'integer'""",
            "classification_rule" to """SELECT COUNT(*) FROM classification_rule
                WHERE typeof(pending_note_clear_count)<>'integer' OR pending_note_clear_count < 0 OR pending_note_clear_count > ${Int.MAX_VALUE}
                   OR typeof(created_at)<>'integer'
                   OR typeof(updated_at)<>'integer'""",
            "category_account_preference" to """SELECT COUNT(*) FROM category_account_preference
                WHERE typeof(category_id)<>'integer' OR typeof(account_id)<>'integer' OR typeof(updated_at)<>'integer'""",
        )
        for ((table, sql) in integerChecks) {
            writable.query(sql).use { cursor ->
                check(cursor.moveToFirst() && cursor.getLong(0) == 0L) { "备份表 $table 包含非整数金额、越界数值或无效状态字段" }
            }
        }
        writable.query(
            """SELECT COUNT(*) FROM business_transaction
               WHERE (latitude IS NOT NULL AND (typeof(latitude) NOT IN ('real','integer') OR latitude < -90.0 OR latitude > 90.0))
                  OR (longitude IS NOT NULL AND (typeof(longitude) NOT IN ('real','integer') OR longitude < -180.0 OR longitude > 180.0))""",
        ).use { cursor ->
            check(cursor.moveToFirst() && cursor.getLong(0) == 0L) { "备份表 business_transaction 包含无效经纬度或超出有效范围" }
        }

        val accountRows = db.foundation().accountRows().first()
        val accountIds = HashSet<Long>(accountRows.size)
        for (row in accountRows) {
            val acc = row.checked()
            check(acc.nature == "ASSET" && acc.accountType in FoundationRepository.accountTypes) {
                "备份包含不支持的账户类型：${acc.name}"
            }
            check(acc.creditLimitMinor == null) { "备份包含非法信用额度设置：${acc.name}" }
            accountIds.add(acc.id)
        }

        val ledgerDao = db.ledger()
        for (row in accountRows) {
            val source = requireNotNull(ledgerDao.balanceSource(row.account.id))
            source.balance(Long.MAX_VALUE)
        }

        // Load categories and validate hierarchy & directions.
        data class CategorySnapshot(val id: Long, val direction: String, val parentId: Long?)
        val categoriesById = HashMap<Long, CategorySnapshot>()
        writable.query("SELECT id, direction, parent_id FROM category").use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val direction = cursor.getString(1)
                val parentId = if (cursor.isNull(2)) null else cursor.getLong(2)
                check(direction == "EXPENSE" || direction == "INCOME") { "分类 #$id 收支方向无效" }
                categoriesById[id] = CategorySnapshot(id, direction, parentId)
            }
        }
        categoriesById.values.forEach { cat ->
            val pid = cat.parentId ?: return@forEach
            val parent = categoriesById[pid] ?: throw IllegalStateException("分类 #${cat.id} 上级分类不存在")
            check(parent.parentId == null && parent.direction == cat.direction) { "分类 #${cat.id} 层级或方向不合法" }
        }

        writable.query(
            """SELECT id, direction, source_platform, match_type, match_pattern, normalized_pattern, category_id, origin
               FROM classification_rule""",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val ruleId = cursor.getLong(0)
                val direction = cursor.getString(1)
                val sourcePlatform = if (cursor.isNull(2)) null else cursor.getString(2)
                val matchType = cursor.getString(3)
                val matchPattern = cursor.getString(4)
                val normalizedPattern = cursor.getString(5)
                val catId = cursor.getLong(6)
                val origin = cursor.getString(7)
                check(direction == "EXPENSE" || direction == "INCOME") { "记忆规则 #$ruleId 收支方向无效" }
                check(sourcePlatform == null || sourcePlatform in VALID_RULE_PLATFORMS) { "记忆规则 #$ruleId 来源平台无效" }
                check(matchType == "EXACT" || matchType == "CONTAINS") { "记忆规则 #$ruleId 匹配方式无效" }
                check(matchPattern.trim().isNotEmpty() && normalizedPattern.trim().isNotEmpty()) { "记忆规则 #$ruleId 匹配文本为空" }
                check(origin == "AUTO" || origin == "MANUAL") { "记忆规则 #$ruleId 来源标记无效" }
                val cat = categoriesById[catId] ?: throw IllegalStateException("记忆规则 #$ruleId 分类不存在")
                check(cat.direction == direction) { "记忆规则 #$ruleId 分类方向与规则不匹配" }
            }
        }
        writable.query("SELECT category_id, account_id, origin FROM category_account_preference").use { cursor ->
            while (cursor.moveToNext()) {
                val catId = cursor.getLong(0)
                val accId = cursor.getLong(1)
                val origin = cursor.getString(2)
                check(catId in categoriesById) { "分类常用账户关联分类 #$catId 不存在" }
                check(accId in accountIds) { "分类常用账户关联账户 #$accId 不存在" }
                check(origin == "AUTO" || origin == "MANUAL") { "分类常用账户 #$catId 来源标记无效" }
            }
        }

        // Per-row check across ALL business transactions (both live and trash) and entries.
        data class TxSnapshot(
            val id: Long,
            val type: String,
            val settlementMinor: Long,
            val categoryId: Long?,
            val isDeleted: Boolean,
        )
        val txMap = HashMap<Long, TxSnapshot>()
        writable.query(
            """SELECT id, type, settlement_minor, category_id, is_deleted, deleted_at,
                      exclude_from_stats, exclude_from_budget
               FROM business_transaction""",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val type = cursor.getString(1)
                val settlement = cursor.getLong(2)
                val catId = if (cursor.isNull(3)) null else cursor.getLong(3)
                val isDeleted = cursor.getInt(4) == 1
                val hasDeletedAt = !cursor.isNull(5)
                val exclStats = cursor.getInt(6) == 1
                val exclBudget = cursor.getInt(7) == 1

                check(type in ALL_TX_TYPES) { "账单 #$id 类型无效：$type" }
                if (type == "ADJUSTMENT") {
                    check(settlement != 0L) { "调账账单 #$id 金额不能为 0" }
                } else {
                    check(settlement > 0L) { "账单 #$id 实结金额必须大于 0" }
                }
                check(isDeleted == hasDeletedAt) { "账单 #$id 删除标记与删除时间不一致" }
                if (exclStats) check(type == "EXPENSE" || type == "INCOME") { "账单 #$id 不计入收支标志越权" }
                if (exclBudget) check(type == "EXPENSE") { "账单 #$id 不计入预算标志越权" }
                if (catId != null) {
                    val cat = categoriesById[catId] ?: throw IllegalStateException("账单 #$id 分类不存在")
                    val expectedDir = if (type == "INCOME") "INCOME" else "EXPENSE"
                    check(cat.direction == expectedDir) { "账单 #$id 分类方向与交易类型不匹配" }
                }
                txMap[id] = TxSnapshot(id, type, settlement, catId, isDeleted)
            }
        }

        data class EntrySnapshot(val transactionId: Long, val accountId: Long, val role: String, val deltaMinor: Long)
        val entriesByTx = HashMap<Long, MutableList<EntrySnapshot>>()
        writable.query("SELECT transaction_id, account_id, role, delta_minor FROM account_entry").use { cursor ->
            while (cursor.moveToNext()) {
                val txId = cursor.getLong(0)
                val accId = cursor.getLong(1)
                val role = cursor.getString(2)
                val delta = cursor.getLong(3)
                check(accId in accountIds) { "账单 #$txId 流水关联非法账户 #$accId" }
                entriesByTx.getOrPut(txId) { mutableListOf() }.add(EntrySnapshot(txId, accId, role, delta))
            }
        }
        for (tx in txMap.values) {
            val entries = entriesByTx[tx.id].orEmpty()
            when {
                tx.type == "TRANSFER" -> {
                    check(entries.size == 2) { "转账账单 #${tx.id} 必须恰有两条账户流水" }
                    val outEntry = entries.singleOrNull { it.role == "TRANSFER_OUT" }
                        ?: throw IllegalStateException("转账账单 #${tx.id} 缺少转出流水")
                    val inEntry = entries.singleOrNull { it.role == "TRANSFER_IN" }
                        ?: throw IllegalStateException("转账账单 #${tx.id} 缺少转入流水")
                    check(outEntry.accountId != inEntry.accountId) {
                        "转账账单 #${tx.id} 转出与转入账户不能相同"
                    }
                    check(outEntry.deltaMinor == Math.negateExact(tx.settlementMinor)) {
                        "转账账单 #${tx.id} 转出流水金额不匹配"
                    }
                    check(inEntry.deltaMinor == tx.settlementMinor) {
                        "转账账单 #${tx.id} 转入流水金额不匹配"
                    }
                }
                tx.type in OUTFLOW_SINGLE_TYPES -> {
                    check(entries.size == 1) { "账单 #${tx.id} 必须恰有一条账户流水" }
                    val entry = entries.single()
                    check(entry.role == "SINGLE" && entry.deltaMinor == Math.negateExact(tx.settlementMinor)) {
                        "账单 #${tx.id} 账户流水角色或金额不匹配"
                    }
                }
                else -> {
                    check(entries.size == 1) { "账单 #${tx.id} 必须恰有一条账户流水" }
                    val entry = entries.single()
                    check(entry.role == "SINGLE" && entry.deltaMinor == tx.settlementMinor) {
                        "账单 #${tx.id} 账户流水角色或金额不匹配"
                    }
                }
            }
        }

        // Verify settlement_case rows.
        val settlementKeys = HashSet<Pair<Long, String>>()
        writable.query("SELECT expense_id, kind, status FROM settlement_case").use { cursor ->
            while (cursor.moveToNext()) {
                val expenseId = cursor.getLong(0)
                val kind = cursor.getString(1)
                val status = cursor.getString(2)
                val tx = txMap[expenseId] ?: throw IllegalStateException("结算事项关联消费 #$expenseId 不存在")
                check(tx.type == "EXPENSE") { "结算事项仅允许绑定支出账单 #$expenseId" }
                check(kind == "REIMBURSEMENT" || kind == "AA") { "结算事项类型无效：$kind" }
                check(status == "OPEN" || status == "CLOSED") { "结算事项状态无效：$status" }
                settlementKeys.add(expenseId to kind)
            }
        }

        // Per-row consumption_allocation & exact Kotlin accumulation (no SQL SUM anywhere).
        val allocatedByReceipt = HashMap<Long, Long>()
        val returnedByExpense = HashMap<Long, Long>()
        writable.query("SELECT receipt_id, expense_id, amount_minor, link_state FROM consumption_allocation").use { cursor ->
            while (cursor.moveToNext()) {
                val receiptId = cursor.getLong(0)
                val expenseId = cursor.getLong(1)
                val amount = cursor.getLong(2)
                val linkState = cursor.getString(3)
                check(amount > 0L) { "分配金额必须大于 0" }
                check(linkState in VALID_LINK_STATES) { "分配关联状态无效：$linkState" }
                val receipt = txMap[receiptId] ?: throw IllegalStateException("分配到账 #$receiptId 不存在")
                val expense = txMap[expenseId] ?: throw IllegalStateException("分配消费 #$expenseId 不存在")
                check(receipt.type in RECEIPT_TX_TYPES && expense.type == "EXPENSE") {
                    "分配两端账单类型无效（receipt=#$receiptId, expense=#$expenseId）"
                }
                if (linkState == "ACTIVE") {
                    check(!receipt.isDeleted && !expense.isDeleted) {
                        "有效分配不得关联已删除账单（receipt=#$receiptId, expense=#$expenseId）"
                    }
                    when (receipt.type) {
                        "REIMBURSEMENT" -> check((expenseId to "REIMBURSEMENT") in settlementKeys) {
                            "有效报销分配缺乏对应报销事项（expense=#$expenseId）"
                        }
                        "AA_RECEIPT" -> check((expenseId to "AA") in settlementKeys) {
                            "有效 AA 分配缺乏对应 AA 事项（expense=#$expenseId）"
                        }
                    }
                    allocatedByReceipt[receiptId] = Math.addExact(allocatedByReceipt[receiptId] ?: 0L, amount)
                    returnedByExpense[expenseId] = Math.addExact(returnedByExpense[expenseId] ?: 0L, amount)
                }
            }
        }

        // Verify live expenses net computation stays within exact Long range (Scheme B OVER_RECOVERED negative net allowed).
        for (tx in txMap.values) {
            if (!tx.isDeleted && tx.type == "EXPENSE") {
                val returned = returnedByExpense[tx.id] ?: 0L
                Math.subtractExact(tx.settlementMinor, returned)
            }
        }

        // Per-row receipt_income verification & Kotlin exact receipt capacity guard.
        val liveIncomeByReceipt = HashMap<Long, Long>()
        writable.query("SELECT receipt_id, category_id, amount_minor FROM receipt_income").use { cursor ->
            while (cursor.moveToNext()) {
                val receiptId = cursor.getLong(0)
                val catId = cursor.getLong(1)
                val amount = cursor.getLong(2)
                check(amount > 0L) { "转收入金额必须大于 0" }
                val receipt = txMap[receiptId] ?: throw IllegalStateException("转收入关联到账 #$receiptId 不存在")
                check(receipt.type in RECEIPT_TX_TYPES) { "转收入只能绑定返还到账 #$receiptId" }
                val cat = categoriesById[catId] ?: throw IllegalStateException("转收入分类 #$catId 不存在")
                check(cat.direction == "INCOME") { "转收入必须使用收入分类 #$catId" }
                if (!receipt.isDeleted) {
                    liveIncomeByReceipt[receiptId] = Math.addExact(liveIncomeByReceipt[receiptId] ?: 0L, amount)
                }
            }
        }
        for (tx in txMap.values) {
            if (!tx.isDeleted && tx.type in RECEIPT_TX_TYPES) {
                val used = Math.addExact(allocatedByReceipt[tx.id] ?: 0L, liveIncomeByReceipt[tx.id] ?: 0L)
                check(used <= tx.settlementMinor) {
                    "返还到账 #${tx.id} 有效分配与收入归类总额超出实收金额"
                }
            }
        }

        // Verify budget_plan category direction (including rows that predated 8_9 trigger) and periods.
        writable.query("SELECT id, scope_type, category_id, tag_id, cycle FROM budget_plan").use { cursor ->
            while (cursor.moveToNext()) {
                val planId = cursor.getLong(0)
                val scopeType = cursor.getString(1)
                val categoryId = if (cursor.isNull(2)) null else cursor.getLong(2)
                val tagId = if (cursor.isNull(3)) null else cursor.getLong(3)
                val cycle = cursor.getString(4)
                check(cycle == "MONTH" || cycle == "CUSTOM") { "预算 #$planId 周期类型无效" }
                when (scopeType) {
                    "TOTAL" -> check(categoryId == null && tagId == null) { "总预算 #$planId 范围列异常" }
                    "CATEGORY" -> {
                        val cid = categoryId ?: throw IllegalStateException("分类预算 #$planId 缺少分类")
                        check(tagId == null) { "分类预算 #$planId 不应绑定标签" }
                        val cat = categoriesById[cid] ?: throw IllegalStateException("分类预算 #$planId 分类不存在")
                        check(cat.direction == "EXPENSE") { "分类预算 #$planId 仅允许绑定支出分类" }
                    }
                    "TAG" -> check(categoryId == null && tagId != null) { "标签预算 #$planId 范围列异常" }
                    else -> throw IllegalStateException("预算 #$planId 范围类型无效：$scopeType")
                }
            }
        }
        db.budget().periods().first().forEach { checkedPeriod ->
            val p = checkedPeriod.checked()
            check(p.startDate < p.endDate) { "预算期间 #${p.id} 起止日期无效" }
        }

        // Normalize mid-flight recognition tasks & strip device-bound settings on restore.
        writable.execSQL(
            """UPDATE recognition_task
               SET state = 'NEEDS_REVIEW', run_token = NULL, next_retry_at = NULL
               WHERE state IN ('CAPTURED', 'PROCESSING', 'RETRY_WAIT')""",
        )
        writable.query("SELECT id, settings_json FROM app_settings").use { cursor ->
            while (cursor.moveToNext()) {
                val rowId = cursor.getLong(0)
                val sanitized = validateAndSanitizeSettingsJson(
                    cursor.getString(1),
                    "备份表 app_settings 校验失败",
                )
                if (sanitized != null) {
                    writable.execSQL(
                        "UPDATE app_settings SET settings_json = ? WHERE id = ?",
                        arrayOf<Any>(sanitized, rowId),
                    )
                }
            }
        }
        writable.query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
            check(cursor.moveToFirst() && cursor.getInt(0) == 0) {
                "恢复隔离库 WAL 截断未完成"
            }
        }
    }

    private fun verifyCanonicalSchemaAgainstSeedAsset(targetDb: androidx.sqlite.db.SupportSQLiteDatabase) {
        verifyCanonicalSchemaAgainstSeedAsset(appContext, targetDb)
    }

    private fun rotateAutoBackupsInSaf(
        treeUri: Uri,
        treeUriStr: String,
        parentDocId: String,
        expectedRevision: Long,
    ) {
        val trackedMap = localPrefs.trackedAutoBackupsIfRevisionMatches(expectedRevision, treeUriStr) ?: return
        if (trackedMap.isEmpty()) return
        val files = safStorage.queryChildFiles(treeUri, parentDocId) ?: return

        // Verify live manifest kind & backupId before pruning any SAF file to prevent clobbering user manual replacements.
        val candidates = selectFilesToPrune(files, trackedMap.keys, MAX_AUTO_BACKUP_KEEP)
        val presentDocIds = files.mapTo(HashSet()) { it.documentId }
        val prunedMissingIds = trackedMap.keys.filter { it !in presentDocIds }
        if (prunedMissingIds.isNotEmpty()) {
            localPrefs.withConfigRevisionLock(expectedRevision, treeUriStr) {
                val currentTracked = trackedAutoBackups(treeUriStr).toMutableMap()
                currentTracked.keys.retainAll(presentDocIds)
                retainTrackedAutoBackups(treeUriStr, currentTracked)
            } ?: return
        }
        if (candidates.isEmpty()) return

        for (stale in candidates) {
            val currentMap = localPrefs.trackedAutoBackupsIfRevisionMatches(expectedRevision, treeUriStr) ?: return
            if (stale.documentId !in currentMap) continue
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, stale.documentId)
            val checkResult = inspectManifestForRotation(docUri)

            // SAF exposes no atomic compare-and-delete across Providers; verify and delete one candidate at a time immediately before commit.
            val committed = localPrefs.withConfigRevisionLock(expectedRevision, treeUriStr) {
                val retainedMap = trackedAutoBackups(treeUriStr).toMutableMap()
                val expected = retainedMap[stale.documentId] ?: return@withConfigRevisionLock
                val expectedSha = expected.sha256Hex?.takeIf { it.isNotBlank() }
                val entriesToUpsert = ArrayList<PendingCleanupEntry>(1)
                val urisToRemove = HashSet<String>(1)
                when (checkResult) {
                    is RotationManifestCheck.Verified -> {
                        val liveManifest = checkResult.manifest
                        val idMatches = liveManifest.kind == KIND_AUTO && liveManifest.backupId == expected.backupId
                        if (!idMatches) {
                            // Content at that documentId no longer matches our AUTO backup; untrack, preserve, and escalate for manual confirmation.
                            retainedMap.remove(stale.documentId)
                            entriesToUpsert += PendingCleanupEntry(
                                uri = docUri.toString(),
                                displayName = stale.displayName,
                                backupId = expected.backupId,
                                expectedSha256 = expectedSha,
                                requiresUserConfirmation = true,
                                reason = "OWNERSHIP_MISMATCH",
                                trackedDocumentId = stale.documentId,
                            )
                        } else if (expectedSha == null) {
                            // Legacy 2-part tracked entry without baseline SHA-256: never silently delete; require manual confirmation.
                            retainedMap.remove(stale.documentId)
                            entriesToUpsert += PendingCleanupEntry(
                                uri = docUri.toString(),
                                displayName = stale.displayName,
                                backupId = expected.backupId,
                                expectedSha256 = null,
                                requiresUserConfirmation = true,
                                reason = "LEGACY_UNVERIFIED",
                                trackedDocumentId = stale.documentId,
                            )
                        } else if (checkResult.sha256Hex == expectedSha) {
                            val deleted = try {
                                safStorage.deleteDocument(docUri) || !safDocumentStillExists(docUri)
                            } catch (_: FileNotFoundException) {
                                true
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                false
                            }
                            if (deleted) {
                                retainedMap.remove(stale.documentId)
                                urisToRemove.add(docUri.toString())
                            } else {
                                entriesToUpsert += PendingCleanupEntry(
                                    uri = docUri.toString(),
                                    displayName = stale.displayName,
                                    backupId = expected.backupId,
                                    expectedSha256 = expectedSha,
                                    requiresUserConfirmation = false,
                                    reason = "ROTATION_FAILED",
                                    trackedDocumentId = stale.documentId,
                                )
                            }
                        } else {
                            // Same backupId/kind but digest changed since publish: untrack, preserve file, and queue manual confirmation.
                            retainedMap.remove(stale.documentId)
                            entriesToUpsert += PendingCleanupEntry(
                                uri = docUri.toString(),
                                displayName = stale.displayName,
                                backupId = expected.backupId,
                                expectedSha256 = expectedSha,
                                requiresUserConfirmation = true,
                                reason = "OWNERSHIP_MISMATCH",
                                trackedDocumentId = stale.documentId,
                            )
                        }
                    }
                    RotationManifestCheck.AlreadyMissing -> {
                        retainedMap.remove(stale.documentId)
                    }
                    RotationManifestCheck.MismatchedOrCorrupt -> {
                        retainedMap.remove(stale.documentId)
                        entriesToUpsert += PendingCleanupEntry(
                            uri = docUri.toString(),
                            displayName = stale.displayName,
                            backupId = expected.backupId,
                            expectedSha256 = expectedSha,
                            requiresUserConfirmation = true,
                            reason = "OWNERSHIP_MISMATCH",
                            trackedDocumentId = stale.documentId,
                        )
                    }
                    RotationManifestCheck.TransientReadError -> {
                        // Keep tracked when read hit a transient I/O or permission error.
                    }
                }
                if (retainedMap != trackedAutoBackups(treeUriStr) ||
                    entriesToUpsert.isNotEmpty() ||
                    urisToRemove.isNotEmpty()
                ) {
                    commitRotationUpdates(
                        treeUri = treeUriStr,
                        keepMap = retainedMap,
                        entriesToUpsert = entriesToUpsert,
                        urisToRemove = urisToRemove,
                    )
                }
            }
            if (committed == null) return
        }
    }

    private fun inspectManifestForRotation(uri: Uri): RotationManifestCheck {
        val tempZip = File(inspectionTempDir(), "rot-check-${UUID.randomUUID()}.zip")
        return try {
            copyUriToFileBounded(uri, tempZip, BackupArchive.MAX_ARCHIVE_BYTES)
            val sha = BackupCrypto.sha256Hex(tempZip)
            RotationManifestCheck.Verified(BackupArchive.readManifestOnly(tempZip), sha)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SourceDocumentMissingException) {
            RotationManifestCheck.AlreadyMissing
        } catch (_: IllegalArgumentException) {
            RotationManifestCheck.MismatchedOrCorrupt
        } catch (_: ZipException) {
            RotationManifestCheck.MismatchedOrCorrupt
        } catch (_: Exception) {
            RotationManifestCheck.TransientReadError
        } finally {
            tempZip.delete()
        }
    }

    private fun prunePreRestoreFiles(dir: File, keepCount: Int) {
        val files = dir.listFiles { f ->
            f.isFile && f.name.startsWith("count-pre-restore-") && f.name.endsWith(".zip")
        }
            ?.sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
            ?: return
        files.drop(keepCount).forEach { file ->
            try {
                file.delete()
            } catch (_: Exception) {
            }
        }
    }

    private fun openInputStreamForUri(uri: Uri): InputStream? =
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path ?: throw IOException("无法读取所选备份文件，请重新选择")
            File(path).inputStream()
        } else {
            safStorage.openInputStream(uri)
        }

    private fun copyUriToFileBounded(
        uri: Uri,
        target: File,
        maxBytes: Long,
        checkCancelled: () -> Unit = {},
    ) {
        target.parentFile?.mkdirs()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        try {
            val sourceStream = try {
                openInputStreamForUri(uri)
            } catch (missing: FileNotFoundException) {
                throw SourceDocumentMissingException(missing)
            } ?: throw IOException("无法读取所选备份文件，请重新选择")
            sourceStream.use { input ->
                val localOut = try {
                    target.outputStream().buffered()
                } catch (localMissing: FileNotFoundException) {
                    throw IOException("无法写入本地临时备份文件：${target.path}", localMissing)
                }
                localOut.use { out ->
                    while (true) {
                        checkCancelled()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > maxBytes) {
                            throw IllegalArgumentException("备份文件体积超出上限")
                        }
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                }
            }
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
    }

    private fun validateSqliteMagic(file: File) {
        val expected = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        val header = ByteArray(expected.size)
        require(file.exists() && file.length() >= expected.size) {
            "数据文件不是有效的 SQLite 数据库"
        }
        file.inputStream().use { input ->
            var offset = 0
            while (offset < header.size) {
                val read = input.read(header, offset, header.size - offset)
                if (read <= 0) break
                offset += read
            }
        }
        require(header.contentEquals(expected)) {
            "数据文件不是有效的 SQLite 数据库"
        }
    }

    private fun readSqliteUserVersion(dbFile: File): Int {
        SQLiteDatabase.openDatabase(
            dbFile.path,
            null,
            SQLiteDatabase.OPEN_READONLY,
            DatabaseSwapper.NO_DELETE_ERROR_HANDLER,
        ).use { sqlite ->
            return sqlite.rawQuery("PRAGMA user_version", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }
        }
    }

    private fun shortErrorCode(error: Throwable): String = when (error) {
        is BackupInvalidPasswordException -> "PASS_INVALID"
        is SecurityException -> "STORAGE_PERMISSION_DENIED"
        is IOException -> "IO_ERROR"
        is IllegalArgumentException -> {
            val msg = error.message.orEmpty()
            when {
                "manifest" in msg.lowercase(Locale.ROOT) || "清单" in msg -> "MANIFEST_INVALID"
                "sha-256" in msg.lowercase(Locale.ROOT) || "校验" in msg -> "CHECKSUM_MISMATCH"
                "体积" in msg || "上限" in msg || "限制" in msg -> "SIZE_LIMIT_EXCEEDED"
                "schema" in msg.lowercase(Locale.ROOT) || "版本" in msg -> "SCHEMA_UNSUPPORTED"
                else -> "VALIDATION_FAILED"
            }
        }
        is IllegalStateException -> {
            val msg = error.message.orEmpty()
            when {
                "预备份" in msg -> "PRE_RESTORE_FAILED"
                "目录" in msg || "口令" in msg -> "CONFIG_INVALID"
                else -> "VALIDATION_FAILED"
            }
        }
        else -> "BACKUP_ERROR"
    }

    companion object {
        private const val SCRATCH_ID = "[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}"
        private const val DB_SUFFIX = """\.db(?:-wal|-shm|-journal)?"""
        private val restoreScratch = Regex(
            """inspect-$SCRATCH_ID\.zip|restore-entry-$SCRATCH_ID\.bin|(?:restore-clean|seed-ref)-$SCRATCH_ID$DB_SUFFIX"""
        )
        private val verificationScratch = Regex("restore-verify-$SCRATCH_ID$DB_SUFFIX")

        // Only remove private scratch files from a previous process, never swap or backup files.
        internal fun removeInterruptedRestoreFiles(context: Context) {
            fun remove(file: File) {
                if (file.isFile) file.delete() // Failed deletes are retried at next startup.
            }
            // Older builds kept these files in cache.
            for (root in listOf(context.noBackupFilesDir, context.cacheDir)) {
                root.listFiles().orEmpty().filter { restoreScratch.matches(it.name) }.forEach(::remove)
            }
            context.databaseList().filter(verificationScratch::matches).forEach { name ->
                remove(context.getDatabasePath(name))
            }
        }

        const val KIND_MANUAL = "MANUAL"
        const val KIND_AUTO = "AUTO"
        const val KIND_PRE_RESTORE = "PRE_RESTORE"
        const val STATUS_STARTED = "STARTED"
        const val STATUS_SUCCEEDED = "SUCCEEDED"
        const val STATUS_FAILED = "FAILED"
        const val MAX_AUTO_BACKUP_KEEP = 7
        const val MAX_PRE_RESTORE_KEEP = 5

        private val ALL_TX_TYPES = setOf(
            "EXPENSE", "INCOME", "TRANSFER", "ADJUSTMENT",
            "REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT",
            "LOAN_LEND", "LOAN_COLLECT", "LOAN_BORROW", "LOAN_REPAY",
        )
        private val OUTFLOW_SINGLE_TYPES = setOf("EXPENSE", "LOAN_LEND", "LOAN_REPAY")
        private val RECEIPT_TX_TYPES = setOf("REFUND", "REBATE", "REIMBURSEMENT", "AA_RECEIPT")
        private val VALID_LINK_STATES = setOf("ACTIVE", "SUSPENDED", "CONFLICT")
        private val VALID_RULE_PLATFORMS = AutomationPlatform.entries.mapTo(HashSet()) { it.id }

        private val AUTO_BACKUP_FILE_REGEX = Regex("""^count-auto-\d{8}-\d{6}(?:\s*\(\d+\))?\.zip$""")
        private val FILE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

        fun selectFilesToPrune(
            files: List<SafBackupFile>,
            trackedAutoDocumentIds: Set<String>,
            keepCount: Int = MAX_AUTO_BACKUP_KEEP,
        ): List<SafBackupFile> {
            if (trackedAutoDocumentIds.isEmpty()) return emptyList()
            return files
                .filter { it.documentId in trackedAutoDocumentIds && AUTO_BACKUP_FILE_REGEX.matches(it.displayName) }
                .sortedWith(compareByDescending<SafBackupFile> { it.displayName }.thenByDescending { it.lastModifiedMs })
                .drop(keepCount.coerceAtLeast(0))
        }

        fun formatErrorCode(code: String?): String = when (code) {
            null -> "成功"
            "PASS_INVALID" -> "密码错误或文件解密失败"
            "STORAGE_PERMISSION_DENIED" -> "目录写入权限已失效"
            "SIZE_LIMIT_EXCEEDED" -> "备份文件体积超出上限"
            "MANIFEST_INVALID" -> "备份清单无效或格式不兼容"
            "CHECKSUM_MISMATCH" -> "文件校验和不一致"
            "SCHEMA_UNSUPPORTED" -> "数据库版本不受支持"
            "PRE_RESTORE_FAILED" -> "恢复前快照保存失败"
            "CONFIG_INVALID" -> "自动备份配置未完成"
            "CONFIG_CHANGED" -> "备份期间配置已更新，已自动中止旧任务"
            "CANCELLED" -> "备份任务已取消"
            "CLEANUP_PENDING" -> "异常备份文件暂未清理，下次自动备份将重试清理"
            "CONFIG_CHANGED_CLEANUP_PENDING" -> "配置已变更且旧备份文件暂未清理，下次将重试清理"
            "VALIDATION_FAILED" -> "数据完整性校验未通过"
            "IO_ERROR" -> "文件读写失败"
            "BACKUP_ERROR" -> "备份任务执行失败"
            else -> code
        }

        internal fun normalizeSqlPreservingLiterals(sql: String): String =
            dev.count.ledger.backup.normalizeSqlPreservingLiterals(sql)

        private fun readAppVersionName(context: Context): String = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.10.0-schema10"
        } catch (_: Exception) {
            "0.10.0-schema10"
        }
    }
}
