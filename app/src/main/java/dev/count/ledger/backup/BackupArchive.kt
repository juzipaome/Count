package dev.count.ledger.backup

import dev.count.ledger.data.LedgerDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class ExtractedEntryInfo(
    val sizeBytes: Long,
    val sha256Hex: String,
)

object BackupArchive {
    const val MANIFEST_ENTRY = "manifest.json"
    const val PLAIN_PAYLOAD_ENTRY = "ledger.db"
    const val ENCRYPTED_PAYLOAD_ENTRY = "ledger.db.enc"
    const val MAX_MANIFEST_BYTES = 1L * 1024 * 1024
    const val MAX_PAYLOAD_BYTES = 256L * 1024 * 1024
    const val GCM_TAG_OVERHEAD_BYTES = 16L
    const val MAX_ENCRYPTED_PAYLOAD_BYTES =
        MAX_PAYLOAD_BYTES + ((MAX_PAYLOAD_BYTES / BackupCrypto.MIN_CHUNK_SIZE) + 1L) * GCM_TAG_OVERHEAD_BYTES
    const val MAX_ARCHIVE_BYTES = MAX_ENCRYPTED_PAYLOAD_BYTES + MAX_MANIFEST_BYTES + 1024L * 1024L

    fun writeZip(target: File, manifest: BackupManifest, payloadBytes: ByteArray) {
        val maxAllowed = if (manifest.encrypted) MAX_ENCRYPTED_PAYLOAD_BYTES else MAX_PAYLOAD_BYTES
        require(payloadBytes.size.toLong() <= maxAllowed) { "备份数据体积超出限制" }
        target.parentFile?.mkdirs()
        ZipOutputStream(target.outputStream().buffered()).use { zos ->
            val manifestBytes = manifest.toJson().toByteArray(Charsets.UTF_8)
            require(manifestBytes.size.toLong() <= MAX_MANIFEST_BYTES) { "备份清单体积超出限制" }
            zos.putNextEntry(ZipEntry(MANIFEST_ENTRY).apply { time = manifest.createdAt })
            zos.write(manifestBytes)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry(manifest.payloadEntry).apply { time = manifest.createdAt })
            zos.write(payloadBytes)
            zos.closeEntry()
        }
        require(target.length() <= MAX_ARCHIVE_BYTES) { "备份归档总体积超出限制" }
    }

    fun writeZipFromFile(target: File, manifest: BackupManifest, payloadFile: File) {
        val maxAllowed = if (manifest.encrypted) MAX_ENCRYPTED_PAYLOAD_BYTES else MAX_PAYLOAD_BYTES
        require(payloadFile.exists() && payloadFile.length() <= maxAllowed) { "备份数据体积超出限制" }
        target.parentFile?.mkdirs()
        ZipOutputStream(target.outputStream().buffered()).use { zos ->
            val manifestBytes = manifest.toJson().toByteArray(Charsets.UTF_8)
            require(manifestBytes.size.toLong() <= MAX_MANIFEST_BYTES) { "备份清单体积超出限制" }
            zos.putNextEntry(ZipEntry(MANIFEST_ENTRY).apply { time = manifest.createdAt })
            zos.write(manifestBytes)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry(manifest.payloadEntry).apply { time = manifest.createdAt })
            val buffer = ByteArray(64 * 1024)
            payloadFile.inputStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    zos.write(buffer, 0, read)
                }
            }
            zos.closeEntry()
        }
        require(target.length() <= MAX_ARCHIVE_BYTES) { "备份归档总体积超出限制" }
    }

    fun readManifestOnly(zipFile: File): BackupManifest {
        require(zipFile.exists() && zipFile.length() > 0L) { "备份文件为空或不存在" }
        require(zipFile.length() <= MAX_ARCHIVE_BYTES) { "备份文件体积超出上限" }
        val manifestJson = ZipFile(zipFile).use { zip ->
            var foundManifest: ZipEntry? = null
            val seenNames = HashSet<String>()
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                validateEntryName(entry.name)
                require(seenNames.add(entry.name)) { "备份包包含重复条目：${entry.name}" }
                if (entry.name == MANIFEST_ENTRY) {
                    foundManifest = entry
                }
            }
            val manifestEntry = foundManifest
                ?: throw IllegalArgumentException("备份包缺少 manifest.json，不是有效的 Count 备份")
            readBoundedEntry(zip, manifestEntry, MAX_MANIFEST_BYTES).toString(Charsets.UTF_8)
        }
        return BackupManifest.fromJsonOrNull(manifestJson)
            ?: throw IllegalArgumentException("备份清单损坏或版本不匹配，仅支持 Schema ${LedgerDatabase.CURRENT_SCHEMA_VERSION} 的 Count 备份")
    }

    fun extractPayload(
        zipFile: File,
        expectedEntry: String,
        maxBytes: Long = MAX_ENCRYPTED_PAYLOAD_BYTES,
    ): ByteArray {
        validateEntryName(expectedEntry)
        return ZipFile(zipFile).use { zip ->
            val entry = zip.getEntry(expectedEntry)
                ?: throw IllegalArgumentException("备份包缺少数据文件 $expectedEntry")
            validateEntryName(entry.name)
            readBoundedEntry(zip, entry, maxBytes)
        }
    }

    fun extractPayloadToFile(
        zipFile: File,
        expectedEntry: String,
        targetFile: File,
        maxBytes: Long = MAX_ENCRYPTED_PAYLOAD_BYTES,
    ): ExtractedEntryInfo {
        validateEntryName(expectedEntry)
        targetFile.parentFile?.mkdirs()
        return ZipFile(zipFile).use { zip ->
            val entry = zip.getEntry(expectedEntry)
                ?: throw IllegalArgumentException("备份包缺少数据文件 $expectedEntry")
            validateEntryName(entry.name)
            val declaredSize = entry.size
            if (declaredSize > maxBytes) {
                throw IllegalArgumentException("备份条目体积超出限制：${entry.name}")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            try {
                zip.getInputStream(entry).use { input ->
                    targetFile.outputStream().buffered().use { out ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            if (total > maxBytes) {
                                throw IllegalArgumentException("备份条目体积超出限制：${entry.name}")
                            }
                            digest.update(buffer, 0, read)
                            out.write(buffer, 0, read)
                        }
                        out.flush()
                    }
                }
                val sha = digest.digest().joinToString("") { "%02x".format(it) }
                ExtractedEntryInfo(sizeBytes = total, sha256Hex = sha)
            } catch (error: Throwable) {
                targetFile.delete()
                throw error
            }
        }
    }

    private fun validateEntryName(name: String) {
        require(
            name.isNotBlank() &&
                !name.contains("..") &&
                !name.startsWith("/") &&
                !name.contains('\\'),
        ) { "备份包包含非法路径条目：$name" }
    }

    private fun readBoundedEntry(zip: ZipFile, entry: ZipEntry, maxBytes: Long): ByteArray {
        val declaredSize = entry.size
        if (declaredSize > maxBytes) {
            throw IllegalArgumentException("备份条目体积超出限制：${entry.name}")
        }
        val out = ByteArrayOutputStream(if (declaredSize > 0) declaredSize.toInt().coerceAtMost(1024 * 1024) else 4096)
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        zip.getInputStream(entry).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException("备份条目体积超出限制：${entry.name}")
                }
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }
}
