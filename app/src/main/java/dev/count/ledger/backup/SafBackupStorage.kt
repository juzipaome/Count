package dev.count.ledger.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal interface SafBackupStorage {
    fun hasPersistedReadWriteGrant(treeUri: Uri): Boolean
    fun getDocumentId(uri: Uri): String?
    fun createDocument(parentDocumentUri: Uri, mimeType: String, displayName: String): Uri?
    fun openOutputStream(uri: Uri): OutputStream?
    fun openInputStream(uri: Uri): InputStream?
    fun deleteDocument(uri: Uri): Boolean
    fun queryChildFiles(treeUri: Uri, parentDocId: String): List<SafBackupFile>?
}

internal class ContentResolverSafBackupStorage(
    private val appContext: Context,
) : SafBackupStorage {
    override fun hasPersistedReadWriteGrant(treeUri: Uri): Boolean =
        appContext.contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == treeUri && perm.isReadPermission && perm.isWritePermission
        }

    override fun getDocumentId(uri: Uri): String? = DocumentsContract.getDocumentId(uri)

    override fun createDocument(parentDocumentUri: Uri, mimeType: String, displayName: String): Uri? =
        DocumentsContract.createDocument(appContext.contentResolver, parentDocumentUri, mimeType, displayName)

    override fun openOutputStream(uri: Uri): OutputStream? =
        appContext.contentResolver.openOutputStream(uri, "wt")

    override fun openInputStream(uri: Uri): InputStream? =
        appContext.contentResolver.openInputStream(uri)

    override fun deleteDocument(uri: Uri): Boolean =
        DocumentsContract.deleteDocument(appContext.contentResolver, uri)

    override fun queryChildFiles(treeUri: Uri, parentDocId: String): List<SafBackupFile>? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val cursor = appContext.contentResolver.query(childrenUri, projection, null, null, null) ?: return null
        return cursor.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val mime = c.getString(3)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val modified = if (c.isNull(2)) 0L else c.getLong(2)
                    add(SafBackupFile(docId, name, modified))
                }
            }
        }
    }
}

internal sealed interface RotationManifestCheck {
    data class Verified(val manifest: BackupManifest, val sha256Hex: String) : RotationManifestCheck
    data object AlreadyMissing : RotationManifestCheck
    data object MismatchedOrCorrupt : RotationManifestCheck
    data object TransientReadError : RotationManifestCheck
}

internal sealed interface CleanupOwnershipCheck {
    data object AlreadyMissing : CleanupOwnershipCheck
    data object VerifiedOwned : CleanupOwnershipCheck
    data object OwnershipMismatch : CleanupOwnershipCheck
    data object TransientReadError : CleanupOwnershipCheck
}

internal class SourceDocumentMissingException(cause: Throwable) : IOException("远程 SAF 文档不存在", cause)

data class SafBackupFile(
    val documentId: String,
    val displayName: String,
    val lastModifiedMs: Long,
)

data class BackupInspection(
    val manifest: BackupManifest,
    val tempZipFile: File,
) {
    fun cleanup() {
        try {
            tempZipFile.delete()
        } catch (_: Exception) {
        }
    }
}

data class LocalPreRestoreSnapshot(
    val file: File,
    val uri: Uri,
    val manifest: BackupManifest,
    val sizeBytes: Long,
)
