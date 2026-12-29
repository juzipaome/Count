package dev.count.ledger.backup

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CancellationException

enum class SwapRecoveryOutcome {
    NONE,
    FINALIZED_COMMITTED,
    ROLLED_BACK,
}

internal data class CommitMarkerInfo(
    val ledgerInstanceId: String?,
)

internal sealed interface CommitMarkerReadResult {
    data object Absent : CommitMarkerReadResult
    data class Valid(val info: CommitMarkerInfo) : CommitMarkerReadResult
    data object InvalidContent : CommitMarkerReadResult
    data class ReadError(val cause: Exception) : CommitMarkerReadResult
}

private sealed interface PathPresence {
    data object Absent : PathPresence
    data class Present(val attrs: BasicFileAttributes) : PathPresence
    data class Error(val cause: Exception) : PathPresence
}

object DatabaseSwapper {
    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    internal val COMMIT_MARKER_CONTENT = "COUNT-RESTORE-COMMITTED-V1\n".toByteArray(Charsets.US_ASCII)
    private const val COMMIT_MARKER_V2_PREFIX = "COUNT-RESTORE-COMMITTED-V2\n"
    private val EMERGENCY_MARKER_CONTENT = "COUNT-EMERGENCY-RECOVERY-V1\n".toByteArray(Charsets.US_ASCII)
    private const val MAX_COMMIT_MARKER_BYTES = 512L

    @Volatile
    internal var directoryFsyncHook: ((File) -> Unit)? = null

    @Volatile
    internal var commitMarkerDeleteGuardHook: ((File) -> Boolean)? = null

    @Volatile
    internal var backupOldDeleteGuardHook: ((File) -> Boolean)? = null

    @Volatile
    internal var targetProbeErrorHook: ((File) -> IOException?)? = null

    @Volatile
    internal var commitMarkerReadHook: ((File) -> ByteArray?)? = null

    internal val NO_DELETE_ERROR_HANDLER = DatabaseErrorHandler {
        throw SQLiteDatabaseCorruptException("数据库文件损坏，已保留原文件")
    }

    fun stagedNewFile(targetFile: File): File = File(targetFile.parentFile, "${targetFile.name}.restore-new")

    fun backupOldFile(targetFile: File): File = File(targetFile.parentFile, "${targetFile.name}.restore-old")

    fun backupOldStageFile(targetFile: File): File =
        File(targetFile.parentFile, "${targetFile.name}.restore-old.stage")

    fun commitMarkerFile(targetFile: File): File = File(targetFile.parentFile, "${targetFile.name}.restore-committed")

    fun commitMarkerStageFile(targetFile: File): File =
        File(targetFile.parentFile, "${targetFile.name}.restore-committed.stage")

    fun emergencyRecoveryMarkerFile(targetFile: File): File =
        File(targetFile.parentFile, "${targetFile.name}.emergency-recovery")

    fun emergencyRecoveryMarkerStageFile(targetFile: File): File =
        File(targetFile.parentFile, "${targetFile.name}.emergency-recovery.stage")

    internal fun syncDirectory(dir: File) {
        fsyncDirectory(dir)
    }

    private fun probePathPresence(file: File): PathPresence {
        targetProbeErrorHook?.invoke(file)?.let { err ->
            return PathPresence.Error(err)
        }
        return try {
            val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            PathPresence.Present(attrs)
        } catch (_: NoSuchFileException) {
            PathPresence.Absent
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            PathPresence.Error(error)
        }
    }

    private fun isConfirmedAbsent(file: File): Boolean = probePathPresence(file) is PathPresence.Absent

    private fun deleteFileStrict(file: File): Boolean = try {
        Files.deleteIfExists(file.toPath())
        isConfirmedAbsent(file)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private fun requireDirectoryAndSync(dir: File) {
        when (val presence = probePathPresence(dir)) {
            is PathPresence.Present -> {
                if (!presence.attrs.isDirectory) {
                    throw IOException("路径不是有效目录：${dir.path}")
                }
                fsyncDirectory(dir)
            }
            PathPresence.Absent -> throw IOException("必需目录不存在：${dir.path}")
            is PathPresence.Error -> throw IOException("无法探测目录状态：${dir.path}", presence.cause)
        }
    }

    internal fun syncParentDirectoryBeforeOpen(targetFile: File, requirePresent: Boolean = false) {
        val parentDir = targetFile.parentFile
            ?: throw IOException("无效数据库目录：${targetFile.path}")
        when (val presence = probePathPresence(parentDir)) {
            is PathPresence.Present -> {
                if (!presence.attrs.isDirectory) {
                    throw IOException("数据库父路径不是目录：${parentDir.path}")
                }
                fsyncDirectory(parentDir)
            }
            PathPresence.Absent -> {
                if (requirePresent) {
                    throw IOException("数据库父目录缺失，无法完成目录同步：${parentDir.path}")
                }
            }
            is PathPresence.Error -> {
                throw IOException("无法探测数据库目录状态，已中止打开以确保数据安全", presence.cause)
            }
        }
    }

    internal fun shouldRequireParentDirSyncAfterFailure(targetFile: File): Boolean {
        val parentDir = targetFile.parentFile ?: return true
        return probePathPresence(parentDir) !is PathPresence.Absent
    }

    internal fun isTargetPresentStrict(targetFile: File): Boolean =
        when (val presence = probePathPresence(targetFile)) {
            is PathPresence.Present -> true
            PathPresence.Absent -> false
            is PathPresence.Error -> throw IOException("无法探测数据库文件状态，已中止操作以确保数据安全", presence.cause)
        }

    internal fun ensureDirectoriesDurable(dir: File, durableRoot: File? = null) {
        val canonical = dir.absoluteFile
        val canonicalPath = canonical.toPath().normalize()
        val rootFile = durableRoot?.absoluteFile
        val rootPath = rootFile?.toPath()?.normalize()
        if (rootFile != null && rootPath != null && canonicalPath.startsWith(rootPath)) {
            when (val rootPresence = probePathPresence(rootFile)) {
                is PathPresence.Present -> if (!rootPresence.attrs.isDirectory) {
                    throw IOException("根目录已存在非目录文件：${rootFile.path}")
                }
                PathPresence.Absent -> ensureDirectoriesDurable(rootFile, null)
                is PathPresence.Error -> {
                    throw IOException("无法访问根目录路径：${rootFile.path}", rootPresence.cause)
                }
            }
            val segments = ArrayList<File>()
            var walk: File? = canonical
            while (walk != null && walk.toPath().normalize() != rootPath) {
                segments.add(walk)
                walk = walk.parentFile
            }
            for (idx in segments.indices.reversed()) {
                val seg = segments[idx]
                when (val presence = probePathPresence(seg)) {
                    PathPresence.Absent -> {
                        if (!seg.mkdir()) {
                            when (val recheck = probePathPresence(seg)) {
                                is PathPresence.Present -> if (!recheck.attrs.isDirectory) {
                                    throw IOException("无法创建目录，已存在同名文件：${seg.path}")
                                }
                                PathPresence.Absent -> throw IOException("无法创建目录：${seg.path}")
                                is PathPresence.Error -> throw IOException("无法验证新建目录：${seg.path}", recheck.cause)
                            }
                        }
                    }
                    is PathPresence.Present -> if (!presence.attrs.isDirectory) {
                        throw IOException("路径已存在非目录文件：${seg.path}")
                    }
                    is PathPresence.Error -> throw IOException("无法访问目录路径：${seg.path}", presence.cause)
                }
                seg.parentFile?.let { parent -> fsyncDirectory(parent) }
            }
            fsyncDirectory(canonical)
            return
        }

        var cursor: File? = canonical
        val toCreate = ArrayList<File>()
        while (cursor != null) {
            when (val presence = probePathPresence(cursor)) {
                is PathPresence.Present -> {
                    if (!presence.attrs.isDirectory) {
                        throw IOException("路径已存在非目录文件：${cursor.path}")
                    }
                    break
                }
                PathPresence.Absent -> {
                    toCreate.add(cursor)
                    cursor = cursor.parentFile
                }
                is PathPresence.Error -> {
                    throw IOException("无法访问目录路径：${cursor.path}", presence.cause)
                }
            }
        }
        if (cursor == null && toCreate.isNotEmpty()) {
            throw IOException("无效目标目录：${canonical.path}")
        }
        for (idx in toCreate.indices.reversed()) {
            val sub = toCreate[idx]
            if (!sub.mkdir()) {
                when (val recheck = probePathPresence(sub)) {
                    is PathPresence.Present -> if (!recheck.attrs.isDirectory) {
                        throw IOException("无法创建目录，已存在同名文件：${sub.path}")
                    }
                    PathPresence.Absent -> throw IOException("无法创建目录：${sub.path}")
                    is PathPresence.Error -> throw IOException("无法验证新建目录：${sub.path}", recheck.cause)
                }
            }
            sub.parentFile?.let { parent -> fsyncDirectory(parent) }
        }
        fsyncDirectory(canonical)
    }

    private fun isValidLedgerInstanceId(id: String): Boolean {
        if (id.isEmpty() || id.length > 128) return false
        return id.all { ch ->
            ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_'
        }
    }

    internal fun commitMarkerV2Bytes(ledgerInstanceId: String): ByteArray {
        require(isValidLedgerInstanceId(ledgerInstanceId)) { "无效账本实例标识" }
        return "$COMMIT_MARKER_V2_PREFIX$ledgerInstanceId\n".toByteArray(Charsets.US_ASCII)
    }

    internal fun readCommitMarker(markerFile: File): CommitMarkerReadResult {
        val hook = commitMarkerReadHook
        when (val presence = probePathPresence(markerFile)) {
            PathPresence.Absent -> return CommitMarkerReadResult.Absent
            is PathPresence.Error -> return CommitMarkerReadResult.ReadError(presence.cause)
            is PathPresence.Present -> {
                if (hook == null && (!presence.attrs.isRegularFile || presence.attrs.size() > MAX_COMMIT_MARKER_BYTES)) {
                    return CommitMarkerReadResult.InvalidContent
                }
            }
        }
        val bytes = try {
            if (hook != null) {
                hook.invoke(markerFile) ?: return CommitMarkerReadResult.Absent
            } else {
                Files.readAllBytes(markerFile.toPath())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: NoSuchFileException) {
            return CommitMarkerReadResult.Absent
        } catch (missing: FileNotFoundException) {
            return when (val reprobe = probePathPresence(markerFile)) {
                PathPresence.Absent -> CommitMarkerReadResult.Absent
                is PathPresence.Present -> CommitMarkerReadResult.ReadError(missing)
                is PathPresence.Error -> CommitMarkerReadResult.ReadError(reprobe.cause)
            }
        } catch (error: Exception) {
            return CommitMarkerReadResult.ReadError(error)
        }
        if (bytes.size.toLong() > MAX_COMMIT_MARKER_BYTES) return CommitMarkerReadResult.InvalidContent
        if (bytes.contentEquals(COMMIT_MARKER_CONTENT)) {
            return CommitMarkerReadResult.Valid(CommitMarkerInfo(ledgerInstanceId = null))
        }
        val text = bytes.toString(Charsets.US_ASCII)
        if (!text.startsWith(COMMIT_MARKER_V2_PREFIX) || !text.endsWith("\n")) {
            return CommitMarkerReadResult.InvalidContent
        }
        val id = text.substring(COMMIT_MARKER_V2_PREFIX.length, text.length - 1)
        return if (isValidLedgerInstanceId(id)) {
            CommitMarkerReadResult.Valid(CommitMarkerInfo(ledgerInstanceId = id))
        } else {
            CommitMarkerReadResult.InvalidContent
        }
    }

    internal fun parseCommitMarker(markerFile: File): CommitMarkerInfo? =
        (readCommitMarker(markerFile) as? CommitMarkerReadResult.Valid)?.info

    fun isValidCommitMarker(markerFile: File): Boolean = parseCommitMarker(markerFile) != null

    fun deleteSidecars(dbFile: File) {
        listOf("-wal", "-shm", "-journal").forEach { suffix ->
            val sidecar = File("${dbFile.path}$suffix")
            if (sidecar.exists()) sidecar.delete()
        }
    }

    fun deleteSidecarsStrict(dbFile: File) {
        listOf("-wal", "-shm", "-journal").forEach { suffix ->
            val sidecar = File("${dbFile.path}$suffix")
            when (val presence = probePathPresence(sidecar)) {
                PathPresence.Absent -> Unit
                is PathPresence.Error -> throw IOException("无法检查数据库侧车文件状态：${sidecar.name}", presence.cause)
                is PathPresence.Present -> if (!deleteFileStrict(sidecar)) {
                    throw IOException("无法清理数据库侧车文件：${sidecar.name}")
                }
            }
        }
    }

    fun recoverInterruptedSwapIfNeeded(
        targetFile: File,
        onCommitMarkerReplay: (committedInstanceId: String?) -> Unit = {},
        onBeforeRollbackCommit: () -> Unit = {},
    ): SwapRecoveryOutcome {
        val stagedNew = stagedNewFile(targetFile)
        val backupOld = backupOldFile(targetFile)
        val backupOldStage = backupOldStageFile(targetFile)
        val commitMarker = commitMarkerFile(targetFile)
        val commitMarkerStage = commitMarkerStageFile(targetFile)
        val emergencyMarker = emergencyRecoveryMarkerFile(targetFile)
        val emergencyMarkerStage = emergencyRecoveryMarkerStageFile(targetFile)
        val parentDir = targetFile.parentFile
            ?: throw IOException("无效数据库目录：${targetFile.path}")

        if (stagedNew.exists()) {
            stagedNew.delete()
        }
        if (backupOldStage.exists()) {
            backupOldStage.delete()
        }
        if (commitMarkerStage.exists()) {
            commitMarkerStage.delete()
        }
        if (emergencyMarkerStage.exists()) {
            emergencyMarkerStage.delete()
        }
        deleteSidecars(stagedNew)
        deleteSidecars(backupOldStage)

        when (val markerRead = readCommitMarker(commitMarker)) {
            is CommitMarkerReadResult.ReadError -> {
                throw IOException("无法读取恢复提交标记，已保留现场文件以确保数据安全", markerRead.cause)
            }
            is CommitMarkerReadResult.Valid -> {
                if (!isTargetPresentStrict(targetFile) || !verifySqliteQuickCheck(targetFile)) {
                    throw IllegalStateException("检测到已提交的账本恢复但目标数据库缺失或校验失败，已保留原库副本（.restore-old）以防数据丢失")
                }
                // Replay durable instance ID rotation before settling .restore-committed so crashes stay idempotent.
                onCommitMarkerReplay(markerRead.info.ledgerInstanceId)
                finalizeCommittedSwapCleanup(targetFile, parentDir, strict = false)
                return SwapRecoveryOutcome.FINALIZED_COMMITTED
            }
            CommitMarkerReadResult.InvalidContent -> {
                // Invalid/partial commit marker must never be treated as committed; require verified delete before rolling back.
                if (!deleteFileStrict(commitMarker)) {
                    throw IOException("无法清理无效恢复提交标记，已中止回退以保护现场")
                }
                requireDirectoryAndSync(parentDir)
            }
            CommitMarkerReadResult.Absent -> Unit
        }

        when (val emPresence = probePathPresence(emergencyMarker)) {
            is PathPresence.Present -> throw IllegalStateException("应急恢复尚未完成，原异常文件已保全至隔离目录，请继续从备份恢复")
            is PathPresence.Error -> throw IOException("无法检查应急恢复标记状态，已保留现场以确保数据安全", emPresence.cause)
            PathPresence.Absent -> Unit
        }

        when (val oldPresence = probePathPresence(backupOld)) {
            PathPresence.Absent -> return SwapRecoveryOutcome.NONE
            is PathPresence.Error -> throw IOException("无法检查原库回退副本状态，已保留现场以确保数据安全", oldPresence.cause)
            is PathPresence.Present -> Unit
        }
        deleteSidecarsStrict(backupOld)
        if (!verifySqliteQuickCheck(backupOld)) {
            // Preserve the unverified .restore-old artifact and abort opening to prevent data loss.
            throw IllegalStateException("检测到中断的账本恢复且原库副本校验失败，已保留现场文件（.restore-old）以防数据丢失")
        }

        // Persist rollback instance rotation BEFORE publishing .restore-old back over targetFile so retry stays idempotent.
        onBeforeRollbackCommit()

        // Crash happened before commitMarker was durably synced: always roll back to backupOld.
        deleteSidecarsStrict(targetFile)
        moveReplaceAtomically(backupOld, targetFile)
        deleteSidecarsStrict(targetFile)
        requireDirectoryAndSync(parentDir)
        return SwapRecoveryOutcome.ROLLED_BACK
    }

    private fun finalizeCommittedSwapCleanup(
        targetFile: File,
        parentDir: File,
        strict: Boolean,
    ) {
        val backupOld = backupOldFile(targetFile)
        val commitMarker = commitMarkerFile(targetFile)
        val emergencyMarker = emergencyRecoveryMarkerFile(targetFile)

        val hadBackupOld = probePathPresence(backupOld) !is PathPresence.Absent
        val oldDeleted = !hadBackupOld || deleteFileStrict(backupOld)
        deleteSidecars(backupOld)
        if (!oldDeleted) {
            if (strict) {
                throw IOException("无法清理旧备份数据库文件，已保留提交标记以确保数据安全")
            }
            return
        }
        val emergencyDeleted = probePathPresence(emergencyMarker) is PathPresence.Absent || deleteFileStrict(emergencyMarker)
        if (!emergencyDeleted) {
            if (strict) {
                throw IOException("无法清理应急恢复标记，已保留提交标记以确保数据安全")
            }
            return
        }
        // Barrier #1: always fsync parentDir unconditionally (even if .restore-old vanished before a crash/re-entry)
        // before unlinking .restore-committed.
        requireDirectoryAndSync(parentDir)

        val hadMarker = probePathPresence(commitMarker) !is PathPresence.Absent
        val markerDeleted = !hadMarker || deleteFileStrict(commitMarker)
        if (!markerDeleted) {
            if (strict) {
                throw IOException("无法清理旧恢复提交标记")
            }
            return
        }
        // Barrier #2: durably persist removal of .restore-committed.
        if (hadMarker) {
            requireDirectoryAndSync(parentDir)
        }
    }

    fun fsyncCopyAndPublishAtomically(src: File, dst: File, durableRoot: File? = null) {
        val parentDir = dst.parentFile
            ?: throw IOException("无效目标目录：${dst.path}")
        ensureDirectoriesDurable(parentDir, durableRoot)
        val tmp = File(parentDir, ".stage-${dst.name}-${System.nanoTime()}")
        try {
            fsyncCopyFile(src, tmp)
            moveReplaceAtomically(tmp, dst)
            fsyncDirectory(parentDir)
        } catch (error: Throwable) {
            try {
                tmp.delete()
            } catch (_: Exception) {
            }
            throw error
        }
    }

    fun <T> replaceDatabaseAtomically(
        targetFile: File,
        validatedDbFile: File,
        checkpointAndCloseLive: () -> Unit,
        openAndVerifyNew: () -> T,
        closeHandle: (T) -> Unit = {},
        onRollbackReopen: (rollbackSucceeded: Boolean) -> Unit,
        committedInstanceId: String? = null,
        onBeforeCommitMarkerDelete: (committedInstanceId: String?) -> Unit = {},
        onPriorCommitMarkerReplay: (committedInstanceId: String?) -> Unit = {},
        onBeforePriorRollbackCommit: () -> Unit = {},
        allowReplaceCorruptedState: Boolean = false,
    ): T {
        val parentDir = targetFile.parentFile
            ?: throw IllegalStateException("无效数据库目录：${targetFile.path}")
        when (val parentPresence = probePathPresence(parentDir)) {
            PathPresence.Absent -> ensureDirectoriesDurable(parentDir)
            is PathPresence.Present -> if (!parentPresence.attrs.isDirectory) {
                throw IOException("数据库父路径不是目录：${parentDir.path}")
            }
            is PathPresence.Error -> throw IOException(
                "无法探测数据库目录状态，已中止恢复以保护现役库",
                parentPresence.cause,
            )
        }

        val stagedNew = stagedNewFile(targetFile)
        val backupOld = backupOldFile(targetFile)
        val backupOldStage = backupOldStageFile(targetFile)
        val commitMarker = commitMarkerFile(targetFile)
        val commitMarkerStage = commitMarkerStageFile(targetFile)
        val emergencyMarker = emergencyRecoveryMarkerFile(targetFile)
        val emergencyMarkerStage = emergencyRecoveryMarkerStageFile(targetFile)

        var hadOriginalTarget = false
        var step0Started = false
        var ownsSwapArtifacts = false
        var targetReplaced = false
        var commitMarkerPublished = false
        var commitMarkerDurable = false
        var openedHandle: T? = null
        try {
            checkpointAndCloseLive()
            step0Started = true
            if (allowReplaceCorruptedState) {
                if (emergencyMarkerStage.exists() && !deleteFileStrict(emergencyMarkerStage)) {
                    throw IOException("无法清理旧应急恢复暂存标记")
                }
                FileOutputStream(emergencyMarkerStage, false).use { out ->
                    out.write(EMERGENCY_MARKER_CONTENT)
                    out.flush()
                    out.channel.force(true)
                }
                moveReplaceAtomically(emergencyMarkerStage, emergencyMarker)
                fsyncDirectory(parentDir)

                if (probePathPresence(backupOldStage) !is PathPresence.Absent && !deleteFileStrict(backupOldStage)) {
                    throw IOException("无法清理旧恢复暂存副本")
                }
                deleteSidecars(backupOldStage)
                val hadBackupOld = probePathPresence(backupOld) !is PathPresence.Absent
                if (hadBackupOld && !deleteFileStrict(backupOld)) {
                    throw IOException("无法清理旧备份数据库文件")
                }
                deleteSidecars(backupOld)
                if (hadBackupOld) {
                    fsyncDirectory(parentDir)
                }
                if (probePathPresence(commitMarker) !is PathPresence.Absent && !deleteFileStrict(commitMarker)) {
                    throw IOException("无法清理旧恢复提交标记")
                }
            } else {
                recoverInterruptedSwapIfNeeded(
                    targetFile = targetFile,
                    onCommitMarkerReplay = onPriorCommitMarkerReplay,
                    onBeforeRollbackCommit = onBeforePriorRollbackCommit,
                )
            }

            if (probePathPresence(backupOld) !is PathPresence.Absent) {
                throw IOException("无法清理旧备份数据库文件，已保留提交标记以确保数据安全")
            }
            if (probePathPresence(backupOldStage) !is PathPresence.Absent && !deleteFileStrict(backupOldStage)) {
                throw IOException("无法清理旧恢复暂存副本")
            }
            deleteSidecars(backupOld)
            deleteSidecars(backupOldStage)
            if (probePathPresence(commitMarker) !is PathPresence.Absent && !deleteFileStrict(commitMarker)) {
                throw IOException("无法清理旧恢复提交标记")
            }
            if (probePathPresence(commitMarkerStage) !is PathPresence.Absent && !deleteFileStrict(commitMarkerStage)) {
                throw IOException("无法清理旧恢复暂存提交标记")
            }
            if (probePathPresence(stagedNew) !is PathPresence.Absent && !deleteFileStrict(stagedNew)) {
                throw IOException("无法清理旧暂存数据库文件")
            }
            deleteSidecars(stagedNew)
            fsyncDirectory(parentDir)

            hadOriginalTarget = if (allowReplaceCorruptedState) {
                false
            } else {
                when (val targetPresence = probePathPresence(targetFile)) {
                    is PathPresence.Present -> true
                    PathPresence.Absent -> false
                    is PathPresence.Error -> throw IOException(
                        "无法探测现役数据库状态，已中止恢复以防丢失原库",
                        targetPresence.cause,
                    )
                }
            }
            ownsSwapArtifacts = true

            fsyncCopyFile(validatedDbFile, stagedNew)
            if (hadOriginalTarget) {
                fsyncCopyFile(targetFile, backupOldStage)
                moveReplaceAtomically(backupOldStage, backupOld)
            }
            fsyncDirectory(parentDir)
            deleteSidecarsStrict(targetFile)

            moveReplaceAtomically(stagedNew, targetFile)
            targetReplaced = true
            deleteSidecarsStrict(targetFile)
            fsyncDirectory(parentDir)

            val opened = openAndVerifyNew()
            openedHandle = opened

            val markerBytes = committedInstanceId?.let(::commitMarkerV2Bytes) ?: COMMIT_MARKER_CONTENT
            FileOutputStream(commitMarkerStage, false).use { out ->
                out.write(markerBytes)
                out.flush()
                out.channel.force(true)
            }
            moveReplaceAtomically(commitMarkerStage, commitMarker)
            commitMarkerPublished = true
            fsyncDirectory(parentDir)
            commitMarkerDurable = true

            // Commit ledger instance identity BEFORE Barrier #1 / unlinking commitMarker so crash recovery is shared.
            onBeforeCommitMarkerDelete(committedInstanceId)

            try {
                finalizeCommittedSwapCleanup(targetFile, parentDir, strict = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Best-effort cleanup; if backupOld could not be deleted or Barrier #1 failed, commitMarker was preserved.
            }
            return opened
        } catch (error: Throwable) {
            openedHandle?.let { handle ->
                try {
                    closeHandle(handle)
                } catch (_: Exception) {
                }
            }
            var rollbackSucceeded = false
            if (ownsSwapArtifacts && !commitMarkerDurable) {
                try {
                    commitMarkerStage.delete()
                    emergencyMarkerStage.delete()
                } catch (_: Exception) {
                }
                val markerState = readCommitMarker(commitMarker)
                val needsMarkerSync = commitMarkerPublished ||
                    markerState is CommitMarkerReadResult.Valid ||
                    markerState is CommitMarkerReadResult.InvalidContent
                val markerCleared = when (markerState) {
                    is CommitMarkerReadResult.ReadError -> false
                    is CommitMarkerReadResult.Valid, CommitMarkerReadResult.InvalidContent -> try {
                        val allowed = commitMarkerDeleteGuardHook?.invoke(commitMarker) ?: true
                        allowed && deleteFileStrict(commitMarker)
                    } catch (_: Exception) {
                        false
                    }
                    CommitMarkerReadResult.Absent -> true
                }
                if (!markerCleared) {
                    rollbackSucceeded = false
                } else if (targetReplaced) {
                    rollbackSucceeded = try {
                        if (needsMarkerSync) {
                            fsyncDirectory(parentDir)
                        }
                        deleteSidecarsStrict(targetFile)
                        if (allowReplaceCorruptedState) {
                            if (probePathPresence(targetFile) !is PathPresence.Absent && !deleteFileStrict(targetFile)) {
                                throw IOException("无法清理未提交的新库文件")
                            }
                            deleteSidecarsStrict(targetFile)
                            fsyncDirectory(parentDir)
                            false
                        } else if (hadOriginalTarget) {
                            if (probePathPresence(backupOld) !is PathPresence.Present) {
                                throw IOException("原数据库副本缺失，无法自动回退")
                            }
                            moveReplaceAtomically(backupOld, targetFile)
                            deleteSidecarsStrict(targetFile)
                            fsyncDirectory(parentDir)
                            isConfirmedAbsent(backupOld) &&
                                readCommitMarker(commitMarker) is CommitMarkerReadResult.Absent &&
                                probePathPresence(targetFile) is PathPresence.Present
                        } else {
                            if (probePathPresence(targetFile) !is PathPresence.Absent && !deleteFileStrict(targetFile)) {
                                throw IOException("无法清理未提交的新库文件")
                            }
                            deleteSidecarsStrict(targetFile)
                            fsyncDirectory(parentDir)
                            isConfirmedAbsent(targetFile) &&
                                readCommitMarker(commitMarker) is CommitMarkerReadResult.Absent
                        }
                    } catch (rollbackErr: Throwable) {
                        error.addSuppressed(rollbackErr)
                        false
                    }
                } else {
                    rollbackSucceeded = if (allowReplaceCorruptedState) {
                        false
                    } else {
                        try {
                            val hadBackupOld = probePathPresence(backupOld) !is PathPresence.Absent
                            if (hadBackupOld) {
                                val allowed = backupOldDeleteGuardHook?.invoke(backupOld) ?: true
                                if (!allowed || !deleteFileStrict(backupOld)) {
                                    throw IOException("无法清理回退原库副本，已保留恢复锁定以防数据覆盖")
                                }
                            }
                            deleteSidecars(backupOld)
                            try {
                                backupOldStage.delete()
                                deleteSidecars(backupOldStage)
                                stagedNew.delete()
                                deleteSidecars(stagedNew)
                            } catch (_: Exception) {
                            }
                            if (needsMarkerSync || hadBackupOld) {
                                fsyncDirectory(parentDir)
                            }
                            isConfirmedAbsent(backupOld) &&
                                readCommitMarker(commitMarker) is CommitMarkerReadResult.Absent &&
                                isConfirmedAbsent(emergencyMarker)
                        } catch (rollbackErr: Throwable) {
                            error.addSuppressed(rollbackErr)
                            false
                        }
                    }
                }
                if (targetReplaced) {
                    try {
                        backupOldStage.delete()
                        deleteSidecars(backupOldStage)
                        stagedNew.delete()
                        deleteSidecars(stagedNew)
                    } catch (_: Exception) {
                    }
                    try {
                        fsyncDirectory(parentDir)
                    } catch (_: Exception) {
                    }
                }
                try {
                    onRollbackReopen(rollbackSucceeded)
                } catch (_: Exception) {
                }
            } else if (!commitMarkerDurable) {
                rollbackSucceeded = !step0Started &&
                    !allowReplaceCorruptedState &&
                    isConfirmedAbsent(backupOld) &&
                    readCommitMarker(commitMarker) is CommitMarkerReadResult.Absent &&
                    isConfirmedAbsent(emergencyMarker)
                try {
                    onRollbackReopen(rollbackSucceeded)
                } catch (_: Exception) {
                }
            }
            throw error
        }
    }

    fun hasValidSqliteHeader(dbFile: File): Boolean {
        if (!dbFile.isFile || dbFile.length() < SQLITE_MAGIC.size) return false
        return try {
            val header = ByteArray(SQLITE_MAGIC.size)
            dbFile.inputStream().use { input ->
                var offset = 0
                while (offset < header.size) {
                    val read = input.read(header, offset, header.size - offset)
                    if (read <= 0) return false
                    offset += read
                }
            }
            header.contentEquals(SQLITE_MAGIC)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    fun verifySqliteQuickCheck(dbFile: File): Boolean =
        verifySqlitePragmaOk(dbFile, "PRAGMA quick_check")

    fun verifySqliteIntegrityCheck(dbFile: File): Boolean =
        verifySqlitePragmaOk(dbFile, "PRAGMA integrity_check")

    private fun verifySqlitePragmaOk(dbFile: File, pragmaSql: String): Boolean {
        if (!hasValidSqliteHeader(dbFile)) return false
        val walFile = File("${dbFile.path}-wal")
        val openFlags = if (walFile.exists() && walFile.length() > 0L && dbFile.canWrite()) {
            SQLiteDatabase.OPEN_READWRITE
        } else {
            SQLiteDatabase.OPEN_READONLY
        }
        return try {
            SQLiteDatabase.openDatabase(
                dbFile.path,
                null,
                openFlags,
                NO_DELETE_ERROR_HANDLER,
            ).use { sqlite ->
                sqlite.rawQuery(pragmaSql, null).use { cursor ->
                    cursor.moveToFirst() && cursor.getString(0).equals("ok", ignoreCase = true)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private fun fsyncCopyFile(src: File, dst: File) {
        val expectedLength = src.length()
        val buffer = ByteArray(64 * 1024)
        var copied = 0L
        try {
            src.inputStream().use { input ->
                FileOutputStream(dst, false).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        copied += read
                    }
                    output.flush()
                    output.channel.force(true)
                }
            }
            if (copied != expectedLength || dst.length() != expectedLength) {
                throw IOException("复制数据库文件长度不一致（$copied / $expectedLength）")
            }
        } catch (error: Throwable) {
            try {
                dst.delete()
            } catch (_: Exception) {
            }
            throw error
        }
    }

    private fun moveReplaceAtomically(src: File, dst: File) {
        // Strict same-directory POSIX atomic rename; never fall back to non-atomic move that could unlink dst first.
        Files.move(src.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun fsyncDirectory(dir: File) {
        val hook = directoryFsyncHook
        if (hook != null) {
            hook(dir)
            return
        }
        FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { channel ->
            channel.force(true)
        }
    }
}
