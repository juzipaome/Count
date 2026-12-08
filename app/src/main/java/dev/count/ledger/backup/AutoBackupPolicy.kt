package dev.count.ledger.backup

import java.time.Instant
import java.time.ZoneId

object AutoBackupPolicy {
    const val LEGACY_AUTO_BACKUP_JOB_ID = 0x430801
    const val FAILURE_RETRY_COOLDOWN_MS = 10L * 60_000L

    fun shouldRunOnAppOpen(
        config: AutoBackupConfig,
        nowEpochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (!config.autoEnabled || config.treeUri.isNullOrBlank()) {
            return false
        }
        if (config.lastAutoSuccessAt > 0L) {
            val lastSuccessDate = Instant.ofEpochMilli(config.lastAutoSuccessAt).atZone(zoneId).toLocalDate()
            val today = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId).toLocalDate()
            if (lastSuccessDate == today) {
                return false
            }
        }
        if (!config.lastAutoError.isNullOrBlank() && config.lastAutoRunAt > 0L) {
            val elapsedMs = nowEpochMs - config.lastAutoRunAt
            if (elapsedMs in 0L until FAILURE_RETRY_COOLDOWN_MS) {
                return false
            }
        }
        return true
    }
}
