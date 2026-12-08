package dev.count.ledger.backup

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class TrackedAutoBackup(
    val backupId: String,
    val sha256Hex: String? = null,
)

data class PendingCleanupEntry(
    val uri: String,
    val displayName: String? = null,
    val backupId: String,
    val expectedSha256: String? = null,
    val requiresUserConfirmation: Boolean = false,
    val reason: String = "CLEANUP_FAILED",
    val trackedDocumentId: String? = null,
)

private sealed interface PrefSnapshotValue {
    data object Absent : PrefSnapshotValue
    data class Str(val value: String) : PrefSnapshotValue
    data class StrSet(val value: Set<String>) : PrefSnapshotValue
    data class Lng(val value: Long) : PrefSnapshotValue
    data class IntVal(val value: Int) : PrefSnapshotValue
    data class Bool(val value: Boolean) : PrefSnapshotValue
}

data class AutoBackupConfig(
    val autoEnabled: Boolean = false,
    val treeUri: String? = null,
    val treeLabel: String? = null,
    val autoEncryptEnabled: Boolean = false,
    val hasStoredPassphrase: Boolean = false,
    val lastAutoSuccessAt: Long = 0L,
    val lastAutoRunAt: Long = 0L,
    val lastAutoError: String? = null,
    val configRevision: Long = 0L,
    val pendingCleanupEntries: List<PendingCleanupEntry> = emptyList(),
    val pendingCleanupCount: Int = pendingCleanupEntries.size,
)

@SuppressLint("ApplySharedPref")
class BackupLocalPrefs internal constructor(
    context: Context,
    private val prefs: SharedPreferences,
) {
    constructor(
        context: Context,
        prefsName: String = PREFS_NAME,
    ) : this(
        context = context,
        prefs = (context.applicationContext ?: context).getSharedPreferences(prefsName, Context.MODE_PRIVATE),
    )

    private val appContext = context.applicationContext ?: context
    private val configLock = Any()
    private val _config: MutableStateFlow<AutoBackupConfig>
    val config: StateFlow<AutoBackupConfig>

    inner class ConfigLockSession internal constructor() {
        fun currentConfig(): AutoBackupConfig = readConfigLocked()

        fun trackedAutoBackups(treeUri: String): Map<String, TrackedAutoBackup> =
            trackedAutoBackupsLocked(treeUri)

        fun retainTrackedAutoBackups(treeUri: String, keepMap: Map<String, TrackedAutoBackup>) {
            retainTrackedAutoBackupsLocked(treeUri, keepMap)
        }

        fun commitAutoBackupSuccess(
            treeUri: String,
            documentId: String?,
            backupId: String,
            finishedAt: Long,
            sha256Hex: String? = null,
        ) {
            commitAutoBackupSuccessLocked(treeUri, documentId, backupId, finishedAt, sha256Hex)
        }

        fun upsertPendingCleanupEntry(entry: PendingCleanupEntry) {
            upsertPendingCleanupEntryLocked(entry)
        }

        fun removePendingCleanupEntry(uri: String) {
            removePendingCleanupEntryLocked(uri)
        }

        fun commitRotationUpdates(
            treeUri: String,
            keepMap: Map<String, TrackedAutoBackup>,
            entriesToUpsert: List<PendingCleanupEntry>,
            urisToRemove: Set<String>,
        ) {
            commitRotationUpdatesLocked(treeUri, keepMap, entriesToUpsert, urisToRemove)
        }
    }

    init {
        synchronized(configLock) {
            migrateLegacySuccessTimestampOnceLocked()
            migrateLegacyPendingCleanupUrisOnceLocked()
            _config = MutableStateFlow(readConfigLocked())
            config = _config.asStateFlow()
        }
    }

    fun currentConfig(): AutoBackupConfig = _config.value

    fun currentRevision(): Long = _config.value.configRevision

    fun snapshotConfigAndPassphrase(): Pair<AutoBackupConfig, String?> = synchronized(configLock) {
        val cfg = readConfigLocked().also { _config.value = it }
        val passphrase = if (cfg.autoEncryptEnabled) {
            AutoBackupKeystore.loadPassphrase(appContext, prefs)
        } else {
            null
        }
        cfg to passphrase
    }

    fun <R> withConfigRevisionLock(
        expectedRevision: Long,
        expectedTreeUri: String? = null,
        block: ConfigLockSession.() -> R,
    ): R? = synchronized(configLock) {
        if (prefs.getLong(KEY_CONFIG_REVISION, 0L) != expectedRevision) {
            return@synchronized null
        }
        if (expectedTreeUri != null) {
            val activeTree = prefs.getString(KEY_TREE_URI, null)?.takeIf { it.isNotBlank() }
            if (activeTree != expectedTreeUri) {
                return@synchronized null
            }
        }
        ConfigLockSession().block()
    }

    fun setTreeUri(uri: String?, label: String?) {
        synchronized(configLock) {
            val oldTree = prefs.getString(KEY_TREE_URI, null)?.takeIf { it.isNotBlank() }
            val normalizedNew = uri?.takeIf { it.isNotBlank() }
            val nextRevision = prefs.getLong(KEY_CONFIG_REVISION, 0L) + 1L
            val hadError = !prefs.getString(KEY_LAST_AUTO_ERROR, null).isNullOrBlank()
            commitAtomicallyOrRestoreLocked(
                errorMessage = "无法保存自动备份目录配置",
                keys = listOf(
                    KEY_CONFIG_REVISION,
                    KEY_TREE_URI,
                    KEY_TREE_LABEL,
                    KEY_AUTO_ENABLED,
                    KEY_TRACKED_AUTO_TREE_URI,
                    KEY_TRACKED_AUTO_BACKUPS,
                    KEY_LAST_AUTO_SUCCESS_AT,
                    KEY_LAST_AUTO_RUN_AT,
                    KEY_LAST_AUTO_ERROR,
                ),
            ) {
                putLong(KEY_CONFIG_REVISION, nextRevision)
                if (normalizedNew == null) {
                    remove(KEY_TREE_URI)
                    remove(KEY_TREE_LABEL)
                    putBoolean(KEY_AUTO_ENABLED, false)
                    remove(KEY_TRACKED_AUTO_TREE_URI)
                    remove(KEY_TRACKED_AUTO_BACKUPS)
                    remove(KEY_LAST_AUTO_SUCCESS_AT)
                    remove(KEY_LAST_AUTO_RUN_AT)
                    remove(KEY_LAST_AUTO_ERROR)
                } else {
                    putString(KEY_TREE_URI, normalizedNew)
                    putString(KEY_TREE_LABEL, label ?: normalizedNew)
                    if (oldTree != normalizedNew) {
                        putString(KEY_TRACKED_AUTO_TREE_URI, normalizedNew)
                        remove(KEY_TRACKED_AUTO_BACKUPS)
                        remove(KEY_LAST_AUTO_SUCCESS_AT)
                        remove(KEY_LAST_AUTO_RUN_AT)
                        remove(KEY_LAST_AUTO_ERROR)
                    } else {
                        remove(KEY_LAST_AUTO_ERROR)
                        if (hadError) remove(KEY_LAST_AUTO_RUN_AT)
                    }
                }
            }
        }
    }

    fun recordTrackedAutoBackup(
        treeUri: String,
        documentId: String,
        backupId: String,
        sha256Hex: String? = null,
    ) {
        synchronized(configLock) {
            if (treeUri.isBlank() || documentId.isBlank() || backupId.isBlank()) return
            val existing = trackedAutoBackupsLocked(treeUri).toMutableMap()
            existing[documentId] = TrackedAutoBackup(
                backupId = backupId,
                sha256Hex = sha256Hex?.takeIf { it.isNotBlank() },
            )
            retainTrackedAutoBackupsLocked(treeUri, existing)
        }
    }

    fun trackedAutoBackups(treeUri: String): Map<String, TrackedAutoBackup> = synchronized(configLock) {
        trackedAutoBackupsLocked(treeUri)
    }

    fun trackedAutoBackupsIfRevisionMatches(expectedRevision: Long, treeUri: String): Map<String, TrackedAutoBackup>? =
        synchronized(configLock) {
            if (prefs.getLong(KEY_CONFIG_REVISION, 0L) != expectedRevision) return@synchronized null
            val activeTree = prefs.getString(KEY_TREE_URI, null)?.takeIf { it.isNotBlank() }
            if (activeTree != treeUri) return@synchronized null
            trackedAutoBackupsLocked(treeUri)
        }

    fun retainTrackedAutoBackups(treeUri: String, keepMap: Map<String, TrackedAutoBackup>) {
        synchronized(configLock) {
            retainTrackedAutoBackupsLocked(treeUri, keepMap)
        }
    }

    fun retainTrackedAutoBackupsIfRevisionMatches(
        expectedRevision: Long,
        treeUri: String,
        keepMap: Map<String, TrackedAutoBackup>,
    ): Boolean = synchronized(configLock) {
        if (prefs.getLong(KEY_CONFIG_REVISION, 0L) != expectedRevision) return@synchronized false
        val activeTree = prefs.getString(KEY_TREE_URI, null)?.takeIf { it.isNotBlank() }
        if (activeTree != treeUri) return@synchronized false
        retainTrackedAutoBackupsLocked(treeUri, keepMap)
        true
    }

    fun removeTrackedAutoBackupByDocumentId(documentId: String, expectedBackupId: String? = null) {
        if (documentId.isBlank()) return
        synchronized(configLock) {
            val storedTree = prefs.getString(KEY_TRACKED_AUTO_TREE_URI, null)?.takeIf { it.isNotBlank() }
                ?: return@synchronized
            val existing = trackedAutoBackupsLocked(storedTree)
            val tracked = existing[documentId] ?: return@synchronized
            if (!expectedBackupId.isNullOrBlank() && tracked.backupId != expectedBackupId) return@synchronized
            val updated = existing.toMutableMap().apply { remove(documentId) }
            retainTrackedAutoBackupsLocked(storedTree, updated)
        }
    }

    fun commitPendingCleanupResolution(
        uri: String,
        untrackDocumentId: String? = null,
        expectedBackupId: String? = null,
    ) {
        synchronized(configLock) {
            val existingPending = pendingCleanupEntriesLocked()
            val updatedPending = if (uri.isBlank()) existingPending else existingPending.filterNot { it.uri == uri }
            val pendingChanged = updatedPending.size != existingPending.size

            val docId = untrackDocumentId?.takeIf { it.isNotBlank() }
            val storedTree = prefs.getString(KEY_TRACKED_AUTO_TREE_URI, null)?.takeIf { it.isNotBlank() }
            val updatedTracked = if (docId != null && storedTree != null) {
                val existingTracked = trackedAutoBackupsLocked(storedTree)
                val tracked = existingTracked[docId]
                if (tracked != null && (expectedBackupId.isNullOrBlank() || tracked.backupId == expectedBackupId)) {
                    existingTracked.toMutableMap().apply { remove(docId) }
                } else {
                    null
                }
            } else {
                null
            }

            if (!pendingChanged && updatedTracked == null) return@synchronized
            commitAtomicallyOrRestoreLocked(
                errorMessage = "无法保存待清理记录与追踪状态",
                keys = listOf(KEY_PENDING_CLEANUP_ENTRIES, KEY_TRACKED_AUTO_TREE_URI, KEY_TRACKED_AUTO_BACKUPS),
                refreshAfter = pendingChanged,
            ) {
                if (pendingChanged) {
                    if (updatedPending.isEmpty()) {
                        remove(KEY_PENDING_CLEANUP_ENTRIES)
                    } else {
                        putString(KEY_PENDING_CLEANUP_ENTRIES, serializePendingCleanupEntriesJson(updatedPending))
                    }
                }
                if (updatedTracked != null && storedTree != null) {
                    putString(KEY_TRACKED_AUTO_TREE_URI, storedTree)
                    putStringSet(KEY_TRACKED_AUTO_BACKUPS, serializeTrackedAutoBackups(updatedTracked))
                }
            }
        }
    }

    fun markPendingCleanupOwnershipMismatch(
        entry: PendingCleanupEntry,
        untrackDocumentId: String? = null,
    ) {
        if (entry.uri.isBlank()) return
        synchronized(configLock) {
            val existingPending = pendingCleanupEntriesLocked()
            val updatedPending = existingPending.filterNot { it.uri == entry.uri } + entry

            val docId = untrackDocumentId?.takeIf { it.isNotBlank() } ?: entry.trackedDocumentId?.takeIf { it.isNotBlank() }
            val storedTree = prefs.getString(KEY_TRACKED_AUTO_TREE_URI, null)?.takeIf { it.isNotBlank() }
            val updatedTracked = if (docId != null && storedTree != null) {
                val existingTracked = trackedAutoBackupsLocked(storedTree)
                val tracked = existingTracked[docId]
                val expectedId = entry.backupId.takeIf { it.isNotBlank() }
                if (tracked != null && (expectedId == null || tracked.backupId == expectedId)) {
                    existingTracked.toMutableMap().apply { remove(docId) }
                } else {
                    null
                }
            } else {
                null
            }

            commitAtomicallyOrRestoreLocked(
                errorMessage = "无法保存异常备份归属变更状态",
                keys = listOf(KEY_PENDING_CLEANUP_ENTRIES, KEY_TRACKED_AUTO_TREE_URI, KEY_TRACKED_AUTO_BACKUPS),
            ) {
                putString(KEY_PENDING_CLEANUP_ENTRIES, serializePendingCleanupEntriesJson(updatedPending))
                if (updatedTracked != null && storedTree != null) {
                    putString(KEY_TRACKED_AUTO_TREE_URI, storedTree)
                    putStringSet(KEY_TRACKED_AUTO_BACKUPS, serializeTrackedAutoBackups(updatedTracked))
                }
            }
        }
    }

    fun pendingCleanupEntries(): List<PendingCleanupEntry> = synchronized(configLock) {
        pendingCleanupEntriesLocked()
    }

    fun upsertPendingCleanupEntry(entry: PendingCleanupEntry) {
        synchronized(configLock) {
            upsertPendingCleanupEntryLocked(entry)
        }
    }

    fun removePendingCleanupEntry(uri: String) {
        synchronized(configLock) {
            removePendingCleanupEntryLocked(uri)
        }
    }

    fun setAutoEnabled(enabled: Boolean) {
        synchronized(configLock) {
            val hasTree = !prefs.getString(KEY_TREE_URI, null).isNullOrBlank()
            val nextRevision = prefs.getLong(KEY_CONFIG_REVISION, 0L) + 1L
            commitAtomicallyOrRestoreLocked(
                errorMessage = "无法保存自动备份开关配置",
                keys = listOf(KEY_CONFIG_REVISION, KEY_AUTO_ENABLED),
            ) {
                putLong(KEY_CONFIG_REVISION, nextRevision)
                putBoolean(KEY_AUTO_ENABLED, enabled && hasTree)
            }
        }
    }

    fun enableAutoEncryption(passphrase: String) {
        synchronized(configLock) {
            val nextRevision = prefs.getLong(KEY_CONFIG_REVISION, 0L) + 1L
            val hadError = !prefs.getString(KEY_LAST_AUTO_ERROR, null).isNullOrBlank()
            commitAtomicallyOrRestoreLocked(
                errorMessage = "无法保存自动备份加密配置",
                keys = listOf(
                    AutoBackupKeystore.PREF_CT,
                    AutoBackupKeystore.PREF_IV,
                    KEY_CONFIG_REVISION,
                    KEY_AUTO_ENCRYPT,
                    KEY_LAST_AUTO_ERROR,
                    KEY_LAST_AUTO_RUN_AT,
                ),
            ) {
                AutoBackupKeystore.putEncryptedPassphrase(this, passphrase)
                putLong(KEY_CONFIG_REVISION, nextRevision)
                putBoolean(KEY_AUTO_ENCRYPT, true)
                remove(KEY_LAST_AUTO_ERROR)
                if (hadError) remove(KEY_LAST_AUTO_RUN_AT)
            }
        }
    }

    fun disableAutoEncryption() {
        synchronized(configLock) {
            val nextRevision = prefs.getLong(KEY_CONFIG_REVISION, 0L) + 1L
            val hadError = !prefs.getString(KEY_LAST_AUTO_ERROR, null).isNullOrBlank()
            commitAtomicallyOrRestoreLocked(
                errorMessage = "无法关闭自动备份加密配置",
                keys = listOf(
                    AutoBackupKeystore.PREF_CT,
                    AutoBackupKeystore.PREF_IV,
                    KEY_CONFIG_REVISION,
                    KEY_AUTO_ENCRYPT,
                    KEY_LAST_AUTO_ERROR,
                    KEY_LAST_AUTO_RUN_AT,
                ),
            ) {
                AutoBackupKeystore.removePassphrase(this)
                putLong(KEY_CONFIG_REVISION, nextRevision)
                putBoolean(KEY_AUTO_ENCRYPT, false)
                remove(KEY_LAST_AUTO_ERROR)
                if (hadError) remove(KEY_LAST_AUTO_RUN_AT)
            }
        }
    }

    fun loadAutoPassphrase(): String? = synchronized(configLock) {
        AutoBackupKeystore.loadPassphrase(appContext, prefs)
    }

    fun recordAutoRunResult(atEpochMs: Long, errorMessage: String?) {
        synchronized(configLock) {
            recordAutoRunResultLocked(atEpochMs, errorMessage)
        }
    }

    fun commitAutoBackupSuccessIfRevisionMatches(
        expectedRevision: Long,
        treeUri: String,
        documentId: String?,
        backupId: String,
        finishedAt: Long,
        sha256Hex: String? = null,
    ): Boolean = synchronized(configLock) {
        if (prefs.getLong(KEY_CONFIG_REVISION, 0L) != expectedRevision) {
            return@synchronized false
        }
        val activeTree = prefs.getString(KEY_TREE_URI, null)?.takeIf { it.isNotBlank() }
        if (activeTree != treeUri) {
            return@synchronized false
        }
        commitAutoBackupSuccessLocked(treeUri, documentId, backupId, finishedAt, sha256Hex)
        true
    }

    fun recordAutoRunResultIfRevisionMatches(
        expectedRevision: Long,
        atEpochMs: Long,
        errorMessage: String?,
    ): Boolean = synchronized(configLock) {
        if (prefs.getLong(KEY_CONFIG_REVISION, 0L) != expectedRevision) {
            return@synchronized false
        }
        recordAutoRunResultLocked(atEpochMs, errorMessage)
        true
    }

    private fun snapshotKeysLocked(keys: Collection<String>): Map<String, PrefSnapshotValue> {
        val all = prefs.all
        val snapshot = LinkedHashMap<String, PrefSnapshotValue>(keys.size)
        for (key in keys) {
            val value = when (val raw = all[key]) {
                null -> PrefSnapshotValue.Absent
                is String -> PrefSnapshotValue.Str(raw)
                is Set<*> -> PrefSnapshotValue.StrSet(raw.mapNotNullTo(HashSet()) { it as? String })
                is Long -> PrefSnapshotValue.Lng(raw)
                is Int -> PrefSnapshotValue.IntVal(raw)
                is Boolean -> PrefSnapshotValue.Bool(raw)
                else -> PrefSnapshotValue.Absent
            }
            snapshot[key] = value
        }
        return snapshot
    }

    private fun restorePrefSnapshotLocked(snapshot: Map<String, PrefSnapshotValue>) {
        prefs.edit().apply {
            for ((key, prev) in snapshot) {
                when (prev) {
                    PrefSnapshotValue.Absent -> remove(key)
                    is PrefSnapshotValue.Str -> putString(key, prev.value)
                    is PrefSnapshotValue.StrSet -> putStringSet(key, HashSet(prev.value))
                    is PrefSnapshotValue.Lng -> putLong(key, prev.value)
                    is PrefSnapshotValue.IntVal -> putInt(key, prev.value)
                    is PrefSnapshotValue.Bool -> putBoolean(key, prev.value)
                }
            }
        }.commit()
    }

    private fun commitAtomicallyOrRestoreLocked(
        errorMessage: String,
        keys: Collection<String>,
        refreshAfter: Boolean = true,
        mutate: SharedPreferences.Editor.() -> Unit,
    ) {
        val snapshot = snapshotKeysLocked(keys)
        val ok = prefs.edit().apply(mutate).commit()
        if (!ok) {
            // Revert in-memory SharedPreferencesImpl mMap synchronously when commit() fails so subsequent commits stay clean.
            restorePrefSnapshotLocked(snapshot)
            refreshLocked()
            throw IOException(errorMessage)
        }
        if (refreshAfter) {
            refreshLocked()
        }
    }

    private fun serializeTrackedAutoBackups(keepMap: Map<String, TrackedAutoBackup>): HashSet<String> =
        keepMap.entries.mapTo(HashSet(keepMap.size)) { (docId, tracked) ->
            val sha = tracked.sha256Hex?.takeIf { it.isNotBlank() }
            if (sha != null) {
                "$docId\t${tracked.backupId}\t$sha"
            } else {
                "$docId\t${tracked.backupId}"
            }
        }

    private fun commitAutoBackupSuccessLocked(
        treeUri: String,
        documentId: String?,
        backupId: String,
        finishedAt: Long,
        sha256Hex: String?,
    ) {
        val updatedTracked = if (!documentId.isNullOrBlank() && treeUri.isNotBlank() && backupId.isNotBlank()) {
            trackedAutoBackupsLocked(treeUri).toMutableMap().apply {
                put(
                    documentId,
                    TrackedAutoBackup(
                        backupId = backupId,
                        sha256Hex = sha256Hex?.takeIf { it.isNotBlank() },
                    ),
                )
            }
        } else {
            null
        }
        commitAtomicallyOrRestoreLocked(
            errorMessage = "无法持久化自动备份成功状态与追踪映射",
            keys = listOf(
                KEY_TRACKED_AUTO_TREE_URI,
                KEY_TRACKED_AUTO_BACKUPS,
                KEY_LAST_AUTO_RUN_AT,
                KEY_LAST_AUTO_SUCCESS_AT,
                KEY_LAST_AUTO_ERROR,
            ),
        ) {
            if (updatedTracked != null) {
                putString(KEY_TRACKED_AUTO_TREE_URI, treeUri)
                putStringSet(KEY_TRACKED_AUTO_BACKUPS, serializeTrackedAutoBackups(updatedTracked))
            }
            putLong(KEY_LAST_AUTO_RUN_AT, finishedAt)
            putLong(KEY_LAST_AUTO_SUCCESS_AT, finishedAt)
            remove(KEY_LAST_AUTO_ERROR)
        }
    }

    private fun trackedAutoBackupsLocked(treeUri: String): Map<String, TrackedAutoBackup> {
        if (treeUri.isBlank()) return emptyMap()
        val storedTree = prefs.getString(KEY_TRACKED_AUTO_TREE_URI, null)
        if (storedTree != treeUri) return emptyMap()
        val raw = prefs.getStringSet(KEY_TRACKED_AUTO_BACKUPS, emptySet()).orEmpty()
        val result = LinkedHashMap<String, TrackedAutoBackup>(raw.size)
        for (entry in raw) {
            val parts = entry.split('\t')
            if (parts.size >= 2) {
                val docId = parts[0]
                val backupId = parts[1]
                val sha = parts.getOrNull(2)?.takeIf { it.isNotBlank() }
                if (docId.isNotEmpty() && backupId.isNotEmpty()) {
                    result[docId] = TrackedAutoBackup(backupId = backupId, sha256Hex = sha)
                }
            }
        }
        return result
    }

    private fun pendingCleanupEntriesLocked(): List<PendingCleanupEntry> {
        val rawJson = prefs.getString(KEY_PENDING_CLEANUP_ENTRIES, null)?.takeIf { it.isNotBlank() }
            ?: return emptyList()
        return parsePendingCleanupEntriesJson(rawJson)
    }

    private fun writePendingCleanupEntriesLocked(entries: List<PendingCleanupEntry>) {
        commitAtomicallyOrRestoreLocked(
            errorMessage = "无法保存待清理自动备份记录",
            keys = listOf(KEY_PENDING_CLEANUP_ENTRIES),
        ) {
            if (entries.isEmpty()) {
                remove(KEY_PENDING_CLEANUP_ENTRIES)
            } else {
                putString(KEY_PENDING_CLEANUP_ENTRIES, serializePendingCleanupEntriesJson(entries))
            }
        }
    }

    private fun upsertPendingCleanupEntryLocked(entry: PendingCleanupEntry) {
        if (entry.uri.isBlank()) return
        val existing = pendingCleanupEntriesLocked()
        val updated = existing.filterNot { it.uri == entry.uri } + entry
        writePendingCleanupEntriesLocked(updated)
    }

    private fun removePendingCleanupEntryLocked(uri: String) {
        if (uri.isBlank()) return
        val existing = pendingCleanupEntriesLocked()
        if (existing.none { it.uri == uri }) return
        val updated = existing.filterNot { it.uri == uri }
        writePendingCleanupEntriesLocked(updated)
    }

    private fun retainTrackedAutoBackupsLocked(treeUri: String, keepMap: Map<String, TrackedAutoBackup>) {
        if (treeUri.isBlank()) return
        commitAtomicallyOrRestoreLocked(
            errorMessage = "无法保存自动备份追踪映射",
            keys = listOf(KEY_TRACKED_AUTO_TREE_URI, KEY_TRACKED_AUTO_BACKUPS),
            refreshAfter = false,
        ) {
            putString(KEY_TRACKED_AUTO_TREE_URI, treeUri)
            putStringSet(KEY_TRACKED_AUTO_BACKUPS, serializeTrackedAutoBackups(keepMap))
        }
    }

    private fun commitRotationUpdatesLocked(
        treeUri: String,
        keepMap: Map<String, TrackedAutoBackup>,
        entriesToUpsert: List<PendingCleanupEntry>,
        urisToRemove: Set<String>,
    ) {
        if (treeUri.isBlank()) return
        val existingPending = pendingCleanupEntriesLocked()
        val distinctUpserts = LinkedHashMap<String, PendingCleanupEntry>(entriesToUpsert.size)
        for (entry in entriesToUpsert) {
            if (entry.uri.isNotBlank()) {
                distinctUpserts[entry.uri] = entry
            }
        }
        val updatedPending = existingPending.filterNot {
            it.uri in urisToRemove || it.uri in distinctUpserts
        } + distinctUpserts.values
        commitAtomicallyOrRestoreLocked(
            errorMessage = "无法保存自动备份轮转与待清理状态",
            keys = listOf(KEY_TRACKED_AUTO_TREE_URI, KEY_TRACKED_AUTO_BACKUPS, KEY_PENDING_CLEANUP_ENTRIES),
        ) {
            putString(KEY_TRACKED_AUTO_TREE_URI, treeUri)
            putStringSet(KEY_TRACKED_AUTO_BACKUPS, serializeTrackedAutoBackups(keepMap))
            if (updatedPending.isEmpty()) {
                remove(KEY_PENDING_CLEANUP_ENTRIES)
            } else {
                putString(KEY_PENDING_CLEANUP_ENTRIES, serializePendingCleanupEntriesJson(updatedPending))
            }
        }
    }

    private fun recordAutoRunResultLocked(atEpochMs: Long, errorMessage: String?) {
        commitAtomicallyOrRestoreLocked(
            errorMessage = "无法保存自动备份运行状态",
            keys = listOf(KEY_LAST_AUTO_RUN_AT, KEY_LAST_AUTO_ERROR, KEY_LAST_AUTO_SUCCESS_AT),
        ) {
            putLong(KEY_LAST_AUTO_RUN_AT, atEpochMs)
            if (errorMessage.isNullOrBlank()) {
                remove(KEY_LAST_AUTO_ERROR)
                putLong(KEY_LAST_AUTO_SUCCESS_AT, atEpochMs)
            } else {
                putString(KEY_LAST_AUTO_ERROR, errorMessage)
            }
        }
    }

    private fun migrateLegacySuccessTimestampOnceLocked() {
        if (prefs.getBoolean(KEY_SUCCESS_MIGRATED, false)) return
        val snapshot = snapshotKeysLocked(listOf(KEY_SUCCESS_MIGRATED, KEY_LAST_AUTO_SUCCESS_AT))
        val storedSuccess = prefs.getLong(KEY_LAST_AUTO_SUCCESS_AT, 0L)
        val lastRunAt = prefs.getLong(KEY_LAST_AUTO_RUN_AT, 0L)
        val lastError = prefs.getString(KEY_LAST_AUTO_ERROR, null)?.takeIf { it.isNotBlank() }
        val ok = prefs.edit().apply {
            putBoolean(KEY_SUCCESS_MIGRATED, true)
            if (storedSuccess <= 0L && lastRunAt > 0L && lastError == null) {
                putLong(KEY_LAST_AUTO_SUCCESS_AT, lastRunAt)
            }
        }.commit()
        if (!ok) {
            restorePrefSnapshotLocked(snapshot)
        }
    }

    private fun migrateLegacyPendingCleanupUrisOnceLocked() {
        if (!prefs.contains(KEY_PENDING_CLEANUP_URIS)) return
        val snapshot = snapshotKeysLocked(listOf(KEY_PENDING_CLEANUP_URIS, KEY_PENDING_CLEANUP_ENTRIES))
        val legacyUris = prefs.getStringSet(KEY_PENDING_CLEANUP_URIS, emptySet()).orEmpty()
            .filter { it.isNotBlank() }
        val merged = pendingCleanupEntriesLocked().associateByTo(LinkedHashMap()) { it.uri }
        for (uri in legacyUris) {
            if (uri !in merged) {
                merged[uri] = PendingCleanupEntry(
                    uri = uri,
                    backupId = "",
                    expectedSha256 = null,
                    requiresUserConfirmation = true,
                    reason = "LEGACY_UNVERIFIED",
                )
            }
        }
        val ok = prefs.edit().apply {
            remove(KEY_PENDING_CLEANUP_URIS)
            if (merged.isEmpty()) {
                remove(KEY_PENDING_CLEANUP_ENTRIES)
            } else {
                putString(KEY_PENDING_CLEANUP_ENTRIES, serializePendingCleanupEntriesJson(merged.values.toList()))
            }
        }.commit()
        if (!ok) {
            restorePrefSnapshotLocked(snapshot)
        }
    }

    private fun refreshLocked() {
        _config.value = readConfigLocked()
    }

    private fun readConfigLocked(): AutoBackupConfig {
        val lastRunAt = prefs.getLong(KEY_LAST_AUTO_RUN_AT, 0L)
        val lastError = prefs.getString(KEY_LAST_AUTO_ERROR, null)?.takeIf { it.isNotBlank() }
        val lastSuccessAt = prefs.getLong(KEY_LAST_AUTO_SUCCESS_AT, 0L)
        val revision = prefs.getLong(KEY_CONFIG_REVISION, 0L)
        val pendingEntries = pendingCleanupEntriesLocked()
        return AutoBackupConfig(
            autoEnabled = prefs.getBoolean(KEY_AUTO_ENABLED, false),
            treeUri = prefs.getString(KEY_TREE_URI, null)?.takeIf { it.isNotBlank() },
            treeLabel = prefs.getString(KEY_TREE_LABEL, null)?.takeIf { it.isNotBlank() },
            autoEncryptEnabled = prefs.getBoolean(KEY_AUTO_ENCRYPT, false),
            hasStoredPassphrase = AutoBackupKeystore.hasPassphrase(prefs),
            lastAutoSuccessAt = lastSuccessAt,
            lastAutoRunAt = lastRunAt,
            lastAutoError = lastError,
            configRevision = revision,
            pendingCleanupEntries = pendingEntries,
            pendingCleanupCount = pendingEntries.size,
        )
    }

    companion object {
        private const val PREFS_NAME = "count_backup_local"
        private const val KEY_AUTO_ENABLED = "auto_enabled"
        private const val KEY_TREE_URI = "tree_uri"
        private const val KEY_TREE_LABEL = "tree_label"
        private const val KEY_AUTO_ENCRYPT = "auto_encrypt"
        private const val KEY_LAST_AUTO_SUCCESS_AT = "last_auto_success_at"
        private const val KEY_LAST_AUTO_RUN_AT = "last_auto_run_at"
        private const val KEY_LAST_AUTO_ERROR = "last_auto_error"
        private const val KEY_TRACKED_AUTO_TREE_URI = "tracked_auto_tree_uri"
        private const val KEY_TRACKED_AUTO_BACKUPS = "tracked_auto_backups"
        private const val KEY_CONFIG_REVISION = "auto_config_revision"
        private const val KEY_SUCCESS_MIGRATED = "auto_success_at_migrated_v1"
        private const val KEY_PENDING_CLEANUP_URIS = "pending_cleanup_uris"
        private const val KEY_PENDING_CLEANUP_ENTRIES = "pending_cleanup_entries_v2"

        internal fun serializePendingCleanupEntriesJson(entries: List<PendingCleanupEntry>): String {
            val array = JSONArray()
            for (entry in entries) {
                array.put(
                    JSONObject().apply {
                        put("uri", entry.uri)
                        if (entry.displayName != null) put("displayName", entry.displayName)
                        put("backupId", entry.backupId)
                        if (entry.expectedSha256 != null) put("expectedSha256", entry.expectedSha256)
                        put("requiresUserConfirmation", entry.requiresUserConfirmation)
                        put("reason", entry.reason)
                        if (!entry.trackedDocumentId.isNullOrBlank()) {
                            put("tracked_document_id", entry.trackedDocumentId)
                        }
                    },
                )
            }
            return array.toString()
        }

        internal fun parsePendingCleanupEntriesJson(rawJson: String): List<PendingCleanupEntry> {
            return try {
                val array = JSONArray(rawJson)
                buildList(array.length()) {
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        val uri = obj.optString("uri", "").trim()
                        if (uri.isEmpty()) continue
                        val displayName = obj.optString("displayName", "").takeIf { it.isNotBlank() }
                        val backupId = obj.optString("backupId", "").trim()
                        val sha = obj.optString("expectedSha256", "").takeIf { it.isNotBlank() }
                        val requiresUserConfirmation = obj.optBoolean("requiresUserConfirmation", sha.isNullOrBlank())
                        val reason = obj.optString("reason", "CLEANUP_FAILED").ifBlank { "CLEANUP_FAILED" }
                        val trackedDocumentId = obj.optString("tracked_document_id", "")
                            .ifBlank { obj.optString("trackedDocumentId", "") }
                            .takeIf { it.isNotBlank() }
                        add(
                            PendingCleanupEntry(
                                uri = uri,
                                displayName = displayName,
                                backupId = backupId,
                                expectedSha256 = sha,
                                requiresUserConfirmation = requiresUserConfirmation,
                                reason = reason,
                                trackedDocumentId = trackedDocumentId,
                            ),
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: JSONException) {
                emptyList()
            }
        }
    }
}
