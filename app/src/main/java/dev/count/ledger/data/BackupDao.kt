package dev.count.ledger.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface BackupDao {
    @Insert
    suspend fun insert(metadata: BackupMetadata)

    @Insert
    fun insertSync(metadata: BackupMetadata)

    @Query("""UPDATE backup_metadata
        SET status = :status, document_uri = :documentUri, sha256 = :sha256,
            size_bytes = :sizeBytes, finished_at = :finishedAt, error_code = :errorCode
        WHERE id = :id""")
    suspend fun updateFinished(
        id: String,
        status: String,
        documentUri: String?,
        sha256: String?,
        sizeBytes: Long?,
        finishedAt: Long?,
        errorCode: String?,
    ): Int

    @Query("""UPDATE backup_metadata
        SET status = :status, document_uri = :documentUri, sha256 = :sha256,
            size_bytes = :sizeBytes, finished_at = :finishedAt, error_code = :errorCode
        WHERE id = :id""")
    fun updateFinishedSync(
        id: String,
        status: String,
        documentUri: String?,
        sha256: String?,
        sizeBytes: Long?,
        finishedAt: Long?,
        errorCode: String?,
    ): Int

    @Query("SELECT * FROM backup_metadata ORDER BY started_at DESC LIMIT :limit")
    fun observeRecent(limit: Int = 20): Flow<List<BackupMetadata>>

    @Query("SELECT * FROM backup_metadata ORDER BY started_at DESC LIMIT :limit")
    suspend fun recent(limit: Int = 20): List<BackupMetadata>

    @Query("SELECT * FROM backup_metadata WHERE kind = :kind AND status = 'SUCCEEDED' ORDER BY finished_at DESC")
    suspend fun succeededByKind(kind: String): List<BackupMetadata>

    @Query("DELETE FROM backup_metadata WHERE id = :id")
    suspend fun delete(id: String)
}
