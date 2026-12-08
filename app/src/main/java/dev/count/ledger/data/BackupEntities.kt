package dev.count.ledger.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "backup_metadata",
    indices = [Index(value = ["kind", "status", "finished_at"], name = "ix_backup_retention")],
)
data class BackupMetadata(
    @PrimaryKey val id: String,
    val kind: String,
    val status: String,
    @ColumnInfo(name = "format_version") val formatVersion: Int,
    @ColumnInfo(name = "schema_version") val schemaVersion: Int,
    @ColumnInfo(name = "document_uri") val documentUri: String? = null,
    val sha256: String? = null,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long? = null,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "finished_at") val finishedAt: Long? = null,
    @ColumnInfo(name = "error_code") val errorCode: String? = null,
)
