package dev.count.ledger

import android.app.Application
import android.app.job.JobScheduler
import dev.count.ledger.automation.AutomationOverlayController
import dev.count.ledger.backup.AutoBackupPolicy
import dev.count.ledger.backup.BackupInspection
import dev.count.ledger.backup.BackupInvalidPasswordException
import dev.count.ledger.backup.BackupLocalPrefs
import dev.count.ledger.backup.BackupManager
import dev.count.ledger.backup.BackupManifest
import dev.count.ledger.backup.LedgerWriteGate
import dev.count.ledger.data.BackupMetadata
import dev.count.ledger.data.FoundationRepository
import dev.count.ledger.data.LedgerDatabase
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class RestoreNotice(
    val targetGeneration: Long,
    val message: String,
)

class LedgerApplication : Application() {
    private val dbHost by lazy { LedgerDatabaseHost(this, DB_NAME) }

    val databaseGeneration: StateFlow<Long>
        get() = dbHost.databaseGeneration

    val ledgerInstanceId: StateFlow<String>
        get() = dbHost.ledgerInstanceId

    val activeRepository: StateFlow<FoundationRepository?>
        get() = dbHost.activeRepository

    val currentLedgerInstanceId: String
        get() = dbHost.currentLedgerInstanceId

    val restoreNotice: MutableStateFlow<RestoreNotice?>
        get() = dbHost.restoreNotice

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val restoreCleanup = appScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        BackupManager.removeInterruptedRestoreFiles(this@LedgerApplication)
    }
    val writeGate = LedgerWriteGate()

    val isRestoreInProgress: Boolean
        get() = writeGate.isRestoreBlocking

    val database: LedgerDatabase
        get() = dbHost.database

    val repository: FoundationRepository
        get() = dbHost.repository

    fun openRepositoryResult(forceRetry: Boolean = false): Result<FoundationRepository> =
        dbHost.openRepositoryResult(forceRetry)

    internal val ai by lazy { dev.count.ledger.ai.AiService(this) }
    val overlayController by lazy { AutomationOverlayController(this) }
    val localBackupPrefs by lazy { BackupLocalPrefs(this) }
    val backupManager by lazy {
        BackupManager(
            context = this,
            localPrefs = localBackupPrefs,
            writeGate = writeGate,
            onReplaceDatabase = { validatedDb, preRestoreRecord, forceClearLive ->
                replaceDatabaseFromValidatedFile(validatedDb, preRestoreRecord, forceClearLive)
            },
        )
    }

    override fun onCreate() {
        super.onCreate()
        restoreCleanup.start()
        runCatching {
            getSystemService(JobScheduler::class.java)?.cancel(AutoBackupPolicy.LEGACY_AUTO_BACKUP_JOB_ID)
        }
    }

    fun triggerAutoBackupOnAppOpenIfNeeded() {
        if (writeGate.isRestoreBlocking) return
        if (!AutoBackupPolicy.shouldRunOnAppOpen(localBackupPrefs.currentConfig(), System.currentTimeMillis())) {
            return
        }
        appScope.launch {
            backupManager.maybeRunAutoBackupOnAppOpen()
        }
    }

    suspend fun restoreFromBackupFile(
        sourceZip: File,
        password: String? = null,
        emergencyRecovery: Boolean = false,
    ): BackupManifest = appScope.async {
        backupManager.restoreFromFile(sourceZip, password, emergencyRecovery = emergencyRecovery)
    }.await()

    suspend fun restoreFromInspection(
        inspection: BackupInspection,
        password: String? = null,
        keepForRetryIfUiAttached: AtomicBoolean = AtomicBoolean(false),
        emergencyRecovery: Boolean = false,
    ): BackupManifest = appScope.async {
        var caughtBadPassword = false
        try {
            backupManager.restoreFromFile(
                sourceZip = inspection.tempZipFile,
                password = password,
                emergencyRecovery = emergencyRecovery,
            )
        } catch (badPwd: BackupInvalidPasswordException) {
            caughtBadPassword = true
            throw badPwd
        } finally {
            if (!caughtBadPassword || !keepForRetryIfUiAttached.get()) {
                inspection.cleanup()
            }
        }
    }.await()

    internal fun replaceDatabaseFromValidatedFile(
        validatedDbFile: File,
        preRestoreRecord: BackupMetadata? = null,
        forceClearUnrecoverableLive: Boolean = false,
    ) {
        val previous = currentLedgerInstanceId
        dbHost.replaceDatabaseFromValidatedFile(
            validatedDbFile = validatedDbFile,
            preRestoreRecord = preRestoreRecord,
            forceClearUnrecoverableLive = forceClearUnrecoverableLive,
        )
        if (previous != currentLedgerInstanceId) appScope.launch {
            // Cleanup is best effort and cannot turn a committed restore into a failed restore.
            try { dev.count.ledger.ai.ReviewStore.retire(this@LedgerApplication, ai, previous) }
            catch (_: java.io.IOException) { }
            catch (_: android.database.SQLException) { }
        }
    }

    companion object {
        const val DB_NAME = "count-ledger.db"
    }
}
