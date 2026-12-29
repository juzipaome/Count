package dev.count.ledger

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.count.ledger.backup.CommitMarkerReadResult
import dev.count.ledger.backup.DatabaseSwapper
import dev.count.ledger.backup.SwapRecoveryOutcome
import dev.count.ledger.data.BackupMetadata
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.LedgerDatabase
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class LedgerDatabaseHost(
    context: Context,
    val dbName: String = LedgerApplication.DB_NAME,
    hostPrefsName: String = HOST_PREFS_NAME,
    private val hostPrefsOverride: SharedPreferences? = null,
) {
    private val appContext = context.applicationContext ?: context
    private val dbLock = Any()
    private val instanceIdLock = Any()
    private val hostPrefs: SharedPreferences by lazy {
        hostPrefsOverride ?: appContext.getSharedPreferences(hostPrefsName, Context.MODE_PRIVATE)
    }
    private val instanceKey = "$KEY_LEDGER_INSTANCE_PREFIX$dbName"

    @Volatile
    private var _database: LedgerDatabase? = null

    @Volatile
    private var _repository: FoundationRepository? = null

    @Volatile
    var swapRecoveryError: Throwable? = null
        private set

    @Volatile
    private var pendingParentDirSync = false

    @Volatile
    private var ledgerInstanceIdPersisted = false

    private val _databaseGeneration = MutableStateFlow(0L)
    val databaseGeneration: StateFlow<Long> = _databaseGeneration.asStateFlow()

    private val _ledgerInstanceId = MutableStateFlow("")
    val ledgerInstanceId: StateFlow<String> = _ledgerInstanceId.asStateFlow()
    private val _activeRepository = MutableStateFlow<FoundationRepository?>(null)
    val activeRepository: StateFlow<FoundationRepository?> = _activeRepository.asStateFlow()
    val currentLedgerInstanceId: String
        get() = _ledgerInstanceId.value.takeIf { it.isNotEmpty() } ?: synchronized(instanceIdLock) {
            ensureLedgerInstanceIdLoadedLocked()
        }

    val restoreNotice = MutableStateFlow<RestoreNotice?>(null)

    @SuppressLint("ApplySharedPref")
    private fun ensureLedgerInstanceIdLoadedLocked(): String = synchronized(instanceIdLock) {
        val inMemory = _ledgerInstanceId.value.takeIf { it.isNotEmpty() }
        if (inMemory != null) return inMemory
        val existing = hostPrefs.getString(instanceKey, null)?.trim()?.takeIf { it.isNotEmpty() }
        if (existing != null) {
            ledgerInstanceIdPersisted = true
            _ledgerInstanceId.value = existing
            existing
        } else {
            val created = UUID.randomUUID().toString()
            val persisted = hostPrefs.edit().putString(instanceKey, created).commit()
            if (!persisted) {
                hostPrefs.edit(commit = true) { remove(instanceKey) }
            }
            ledgerInstanceIdPersisted = persisted
            _ledgerInstanceId.value = created
            created
        }
    }

    @SuppressLint("ApplySharedPref")
    private fun persistLedgerInstanceIdLocked(nextId: String): String = synchronized(instanceIdLock) {
        val previous = hostPrefs.getString(instanceKey, null)
        val persisted = hostPrefs.edit().putString(instanceKey, nextId).commit()
        if (!persisted) {
            hostPrefs.edit(commit = true) {
                if (previous == null) remove(instanceKey) else putString(instanceKey, previous)
            }
            throw IOException("无法持久化账本实例标识，已保留恢复状态以待重试")
        }
        ledgerInstanceIdPersisted = true
        _ledgerInstanceId.value = nextId
        nextId
    }

    private fun rotateLedgerInstanceIdLocked(preferredId: String? = null): String = synchronized(instanceIdLock) {
        val target = preferredId?.trim()?.takeIf { it.isNotEmpty() } ?: UUID.randomUUID().toString()
        if (ledgerInstanceIdPersisted &&
            _ledgerInstanceId.value == target &&
            hostPrefs.getString(instanceKey, null)?.trim() == target
        ) {
            return target
        }
        persistLedgerInstanceIdLocked(target)
    }

    fun recoverOnStartup() {
        synchronized(dbLock) {
            swapRecoveryError = try {
                val targetFile = appContext.getDatabasePath(dbName)
                val outcome = try {
                    val result = DatabaseSwapper.recoverInterruptedSwapIfNeeded(
                        targetFile = targetFile,
                        onCommitMarkerReplay = { committedId ->
                            rotateLedgerInstanceIdLocked(committedId)
                        },
                        onBeforeRollbackCommit = {
                            rotateLedgerInstanceIdLocked()
                        },
                    )
                    DatabaseSwapper.syncParentDirectoryBeforeOpen(
                        targetFile = targetFile,
                        requirePresent = pendingParentDirSync,
                    )
                    pendingParentDirSync = false
                    result
                } catch (error: Exception) {
                    if (DatabaseSwapper.shouldRequireParentDirSyncAfterFailure(targetFile)) {
                        pendingParentDirSync = true
                    }
                    throw error
                }
                if (outcome != SwapRecoveryOutcome.ROLLED_BACK && !ledgerInstanceIdPersisted) {
                    persistLedgerInstanceIdLocked(ensureLedgerInstanceIdLoadedLocked())
                }
                null
            } catch (error: Exception) {
                error
            }
        }
    }

    fun openRepositoryResult(forceRetry: Boolean = false): Result<FoundationRepository> = synchronized(dbLock) {
        if (forceRetry) {
            swapRecoveryError = null
        }
        try {
            Result.success(repository)
        } catch (error: Exception) {
            if (swapRecoveryError == null) {
                swapRecoveryError = error
            }
            Result.failure(error)
        }
    }

    val database: LedgerDatabase
        get() = _database ?: synchronized(dbLock) {
            _database ?: run {
                swapRecoveryError?.let { err ->
                    throw IllegalStateException(err.message ?: "恢复状态校验失败，请处理后再打开账本", err)
                }
                val targetFile = appContext.getDatabasePath(dbName)
                try {
                    val outcome = try {
                        val result = DatabaseSwapper.recoverInterruptedSwapIfNeeded(
                            targetFile = targetFile,
                            onCommitMarkerReplay = { committedId ->
                                rotateLedgerInstanceIdLocked(committedId)
                            },
                            onBeforeRollbackCommit = {
                                rotateLedgerInstanceIdLocked()
                            },
                        )
                        DatabaseSwapper.syncParentDirectoryBeforeOpen(
                            targetFile = targetFile,
                            requirePresent = pendingParentDirSync,
                        )
                        pendingParentDirSync = false
                        result
                    } catch (error: Exception) {
                        if (DatabaseSwapper.shouldRequireParentDirSyncAfterFailure(targetFile)) {
                            pendingParentDirSync = true
                        }
                        throw error
                    }
                    if (outcome != SwapRecoveryOutcome.ROLLED_BACK && !ledgerInstanceIdPersisted) {
                        persistLedgerInstanceIdLocked(ensureLedgerInstanceIdLoadedLocked())
                    }
                    if (DatabaseSwapper.isTargetPresentStrict(targetFile)) {
                        check(DatabaseSwapper.verifySqliteQuickCheck(targetFile)) {
                            "数据库完整性校验失败，已停止打开以保留原文件"
                        }
                    }
                    val opened = LedgerDatabase.open(appContext, dbName)
                    _database = opened
                    swapRecoveryError = null
                    opened
                } catch (error: Exception) {
                    swapRecoveryError = error
                    throw error
                }
            }
        }

    val repository: FoundationRepository
        get() = _repository ?: synchronized(dbLock) {
            _repository ?: FoundationRepository(database).also { repo ->
                _repository = repo
                _activeRepository.value = repo
            }
        }

    fun closeForTests() {
        synchronized(dbLock) {
            try {
                _database?.close()
            } catch (_: Exception) {
            }
            _database = null
            _repository = null
            _activeRepository.value = null
        }
    }

    fun replaceDatabaseFromValidatedFile(
        validatedDbFile: File,
        preRestoreRecord: BackupMetadata? = null,
        forceClearUnrecoverableLive: Boolean = false,
    ) {
        synchronized(dbLock) {
            val targetFile = appContext.getDatabasePath(dbName)
            val targetExistedBeforeSwap = if (forceClearUnrecoverableLive) {
                false
            } else {
                DatabaseSwapper.isTargetPresentStrict(targetFile)
            }
            val hadOpenLiveDatabase = _database != null
            var closedLiveDatabase = false
            var generationBumped = false
            val nextInstanceId = UUID.randomUUID().toString()
            val swapped = try {
                DatabaseSwapper.replaceDatabaseAtomically(
                    targetFile = targetFile,
                    validatedDbFile = validatedDbFile,
                    checkpointAndCloseLive = {
                        val current = _database
                        if (current != null) {
                            _activeRepository.value = null
                            if (!forceClearUnrecoverableLive) {
                                try {
                                    var checkpointed = false
                                    for (attempt in 0 until 20) {
                                        val busy = current.openHelper.writableDatabase
                                            .query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
                                                if (cursor.moveToFirst()) cursor.getInt(0) else 1
                                            }
                                        if (busy == 0) {
                                            checkpointed = true
                                            break
                                        }
                                        if (attempt < 19) {
                                            try {
                                                Thread.sleep(50L)
                                            } catch (_: InterruptedException) {
                                                Thread.currentThread().interrupt()
                                                break
                                            }
                                        }
                                    }
                                    if (!checkpointed) {
                                        throw IllegalStateException("现役数据库事务未完全落盘，已中止恢复")
                                    }
                                } catch (error: Throwable) {
                                    _activeRepository.value = _repository
                                    throw error
                                }
                            }
                            _database = null
                            _repository = null
                            _activeRepository.value = null
                            closedLiveDatabase = true
                            current.close()
                        } else if (!forceClearUnrecoverableLive && DatabaseSwapper.isTargetPresentStrict(targetFile)) {
                            val wal = File("${targetFile.path}-wal")
                            if (wal.exists() && wal.length() > 0L) {
                                val probe = LedgerDatabase.open(appContext, dbName)
                                try {
                                    var checkpointed = false
                                    for (attempt in 0 until 20) {
                                        val busy = probe.openHelper.writableDatabase
                                            .query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
                                                if (cursor.moveToFirst()) cursor.getInt(0) else 1
                                            }
                                        if (busy == 0) {
                                            checkpointed = true
                                            break
                                        }
                                        if (attempt < 19) {
                                            try {
                                                Thread.sleep(50L)
                                            } catch (_: InterruptedException) {
                                                Thread.currentThread().interrupt()
                                                break
                                            }
                                        }
                                    }
                                    check(checkpointed) {
                                        "现役数据库 WAL 截断未完成，已中止恢复"
                                    }
                                } finally {
                                    probe.close()
                                }
                            }
                        }
                    },
                    openAndVerifyNew = {
                        var freshDb: LedgerDatabase? = null
                        try {
                            check(DatabaseSwapper.verifySqliteIntegrityCheck(targetFile)) {
                                "恢复后的新库完整性校验失败"
                            }
                            freshDb = LedgerDatabase.open(appContext, dbName)
                            freshDb.openHelper.writableDatabase.query("PRAGMA integrity_check").use { cursor ->
                                check(cursor.moveToFirst() && cursor.getString(0).equals("ok", ignoreCase = true)) {
                                    "恢复后的新库完整性校验失败"
                                }
                            }
                            if (preRestoreRecord != null) {
                                freshDb.backup().insertSync(preRestoreRecord)
                                freshDb.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
                                    check(cursor.moveToFirst() && cursor.getInt(0) == 0) {
                                        "恢复前审计记录 WAL 落盘未完成"
                                    }
                                }
                            }
                            freshDb
                        } catch (error: Throwable) {
                            try {
                                freshDb?.close()
                            } catch (_: Exception) {
                            }
                            throw error
                        }
                    },
                    closeHandle = { handle -> handle.close() },
                    committedInstanceId = nextInstanceId,
                    onBeforeCommitMarkerDelete = { committedId ->
                        rotateLedgerInstanceIdLocked(committedId ?: nextInstanceId)
                    },
                    onPriorCommitMarkerReplay = { committedId ->
                        rotateLedgerInstanceIdLocked(committedId)
                    },
                    onBeforePriorRollbackCommit = {
                        rotateLedgerInstanceIdLocked()
                    },
                    allowReplaceCorruptedState = forceClearUnrecoverableLive,
                    onRollbackReopen = { rollbackSucceeded ->
                        if (_database == null) {
                            val nextGen = _databaseGeneration.value + 1L
                            if (forceClearUnrecoverableLive) {
                                _database = null
                                _repository = null
                                _activeRepository.value = null
                                swapRecoveryError = IllegalStateException(
                                    "应急恢复失败，原异常文件已保全至隔离目录，请重新选择有效备份",
                                )
                                try {
                                    rotateLedgerInstanceIdLocked()
                                } catch (_: Exception) {
                                    ledgerInstanceIdPersisted = false
                                    _ledgerInstanceId.value = UUID.randomUUID().toString()
                                }
                                if (hadOpenLiveDatabase) {
                                    restoreNotice.value = RestoreNotice(
                                        nextGen,
                                        "应急恢复失败，原异常文件已保全至隔离目录，请重新选择有效备份",
                                    )
                                    _databaseGeneration.value = nextGen
                                    generationBumped = true
                                }
                            } else if (rollbackSucceeded) {
                                var reopened: LedgerDatabase? = null
                                val reopenError = try {
                                    DatabaseSwapper.syncParentDirectoryBeforeOpen(
                                        targetFile = targetFile,
                                        requirePresent = pendingParentDirSync || targetExistedBeforeSwap,
                                    )
                                    pendingParentDirSync = false
                                    val targetPresent = DatabaseSwapper.isTargetPresentStrict(targetFile)
                                    if (targetExistedBeforeSwap) {
                                        check(targetPresent) {
                                            "回退后原数据库文件缺失，已停止打开以防重植空库"
                                        }
                                    }
                                    if (targetPresent) {
                                        check(DatabaseSwapper.verifySqliteQuickCheck(targetFile)) {
                                            "回退后的原库完整性校验失败"
                                        }
                                    }
                                    val candidate = LedgerDatabase.open(appContext, dbName)
                                    reopened = candidate
                                    candidate.openHelper.writableDatabase.query("PRAGMA quick_check").use { cursor ->
                                        check(cursor.moveToFirst() && cursor.getString(0).equals("ok", ignoreCase = true)) {
                                            "回退后的原库打开后校验失败"
                                        }
                                    }
                                    when (val remainingMarker = DatabaseSwapper.readCommitMarker(
                                        DatabaseSwapper.commitMarkerFile(targetFile),
                                    )) {
                                        is CommitMarkerReadResult.ReadError -> {
                                            throw IOException("无法读取恢复提交标记", remainingMarker.cause)
                                        }
                                        is CommitMarkerReadResult.Valid -> {
                                            rotateLedgerInstanceIdLocked(remainingMarker.info.ledgerInstanceId)
                                        }
                                        CommitMarkerReadResult.Absent, CommitMarkerReadResult.InvalidContent -> {
                                            rotateLedgerInstanceIdLocked()
                                        }
                                    }
                                    _database = candidate
                                    val repo = FoundationRepository(candidate)
                                    _repository = repo
                                    _activeRepository.value = repo
                                    swapRecoveryError = null
                                    null
                                } catch (err: Exception) {
                                    try {
                                        reopened?.close()
                                    } catch (_: Exception) {
                                    }
                                    if (DatabaseSwapper.shouldRequireParentDirSyncAfterFailure(targetFile)) {
                                        pendingParentDirSync = true
                                    }
                                    _database = null
                                    _repository = null
                                    _activeRepository.value = null
                                    swapRecoveryError = err
                                    err
                                }
                                restoreNotice.value = if (reopenError == null) {
                                    RestoreNotice(nextGen, "恢复失败，已安全回退到原账本")
                                } else {
                                    RestoreNotice(
                                        nextGen,
                                        "恢复失败且重开原账本失败，请重启应用或使用本机恢复前快照",
                                    )
                                }
                                _databaseGeneration.value = nextGen
                                generationBumped = true
                            } else {
                                _database = null
                                _repository = null
                                _activeRepository.value = null
                                if (DatabaseSwapper.shouldRequireParentDirSyncAfterFailure(targetFile)) {
                                    pendingParentDirSync = true
                                }
                                swapRecoveryError = IllegalStateException("恢复失败且原库回滚异常，请重启应用或使用本机恢复前快照")
                                when (val residualMarker = DatabaseSwapper.readCommitMarker(
                                    DatabaseSwapper.commitMarkerFile(targetFile),
                                )) {
                                    is CommitMarkerReadResult.Valid -> {
                                        val committedId = residualMarker.info.ledgerInstanceId
                                        if (committedId != null) {
                                            try {
                                                rotateLedgerInstanceIdLocked(committedId)
                                            } catch (_: Exception) {
                                                ledgerInstanceIdPersisted = false
                                                _ledgerInstanceId.value = committedId
                                            }
                                        }
                                    }
                                    is CommitMarkerReadResult.ReadError -> {
                                        ledgerInstanceIdPersisted = false
                                    }
                                    CommitMarkerReadResult.Absent, CommitMarkerReadResult.InvalidContent -> {
                                        try {
                                            rotateLedgerInstanceIdLocked()
                                        } catch (_: Exception) {
                                            ledgerInstanceIdPersisted = false
                                            _ledgerInstanceId.value = UUID.randomUUID().toString()
                                        }
                                    }
                                }
                                restoreNotice.value = RestoreNotice(
                                    nextGen,
                                    "恢复失败且原库回滚异常，请重启应用或使用本机恢复前快照",
                                )
                                _databaseGeneration.value = nextGen
                                generationBumped = true
                            }
                        }
                    },
                )
            } catch (error: Throwable) {
                val commitMarker = DatabaseSwapper.commitMarkerFile(targetFile)
                when (val markerRead = DatabaseSwapper.readCommitMarker(commitMarker)) {
                    is CommitMarkerReadResult.Valid -> if (markerRead.info.ledgerInstanceId == nextInstanceId) {
                        _database = null
                        _repository = null
                        _activeRepository.value = null
                        swapRecoveryError = error as? Exception ?: IllegalStateException(
                            error.message ?: "恢复已提交但状态持久化失败，请重试",
                            error,
                        )
                        ledgerInstanceIdPersisted = false
                        _ledgerInstanceId.value = nextInstanceId
                        if (!generationBumped) {
                            _databaseGeneration.value = _databaseGeneration.value + 1L
                            generationBumped = true
                        }
                    }
                    is CommitMarkerReadResult.ReadError -> {
                        _database = null
                        _repository = null
                        _activeRepository.value = null
                        swapRecoveryError = IOException("无法读取恢复提交标记，已锁定账本状态", markerRead.cause)
                        ledgerInstanceIdPersisted = false
                        if (!generationBumped) {
                            _databaseGeneration.value = _databaseGeneration.value + 1L
                            generationBumped = true
                        }
                    }
                    CommitMarkerReadResult.Absent, CommitMarkerReadResult.InvalidContent -> Unit
                }
                if (_database == null && DatabaseSwapper.shouldRequireParentDirSyncAfterFailure(targetFile)) {
                    pendingParentDirSync = true
                }
                if (closedLiveDatabase && _database == null && !generationBumped) {
                    _databaseGeneration.value = _databaseGeneration.value + 1L
                    generationBumped = true
                }
                throw error
            }
            _database = swapped
            val repo = FoundationRepository(swapped)
            _repository = repo
            _activeRepository.value = repo
            swapRecoveryError = null
            pendingParentDirSync = false
            if (!ledgerInstanceIdPersisted || _ledgerInstanceId.value != nextInstanceId) {
                rotateLedgerInstanceIdLocked(nextInstanceId)
            }
            val nextGen = _databaseGeneration.value + 1L
            restoreNotice.value = RestoreNotice(
                nextGen,
                if (forceClearUnrecoverableLive) {
                    "已保全原异常文件并从备份恢复账本"
                } else {
                    "已从备份恢复账本，已自动保存恢复前备份"
                },
            )
            _databaseGeneration.value = nextGen
        }
    }

    companion object {
        const val HOST_PREFS_NAME = "count_ledger_host_state"
        private const val KEY_LEDGER_INSTANCE_PREFIX = "ledger_instance_"
    }
}
