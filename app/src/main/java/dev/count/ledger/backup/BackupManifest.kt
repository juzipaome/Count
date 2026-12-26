package dev.count.ledger.backup

import dev.count.ledger.automation.appendJsonStringValue
import dev.count.ledger.automation.parseStrictJsonObject
import java.util.Base64
import kotlinx.coroutines.CancellationException

data class BackupCounts(
    val accounts: Long = 0L,
    val categories: Long = 0L,
    val liveTransactions: Long = 0L,
    val deletedTransactions: Long = 0L,
    val allocations: Long = 0L,
    val budgetPlans: Long = 0L,
    val tags: Long = 0L,
    val transactionTags: Long = 0L,
    val recognitionTasks: Long = 0L,
    val classificationRules: Long = 0L,
    val categoryAccountPreferences: Long = 0L,
    val recurringRuleRevisions: Long = 0L,
    val recurringOccurrences: Long = 0L,
)

data class BackupCryptoSpec(
    val cipher: String = BackupCrypto.CIPHER_AES_256_GCM,
    val kdf: String = BackupCrypto.KDF_PBKDF2_HMAC_SHA256,
    val iterations: Int = BackupCrypto.DEFAULT_ITERATIONS,
    val chunkSize: Int = BackupCrypto.DEFAULT_CHUNK_SIZE,
    val saltB64: String,
    val ivB64: String,
)

data class BackupManifest(
    val format: String = FORMAT_V1,
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val appVersion: String,
    val schemaVersion: Int,
    val backupId: String,
    val kind: String,
    val createdAt: Long,
    val encrypted: Boolean,
    val payloadEntry: String,
    val payloadSha256: String,
    val payloadSizeBytes: Long,
    val ciphertextSha256: String? = null,
    val crypto: BackupCryptoSpec? = null,
    val counts: BackupCounts = BackupCounts(),
) {
    /**
     * Canonical authenticated metadata bound into AES-GCM AAD so confirmation dialog
     * summaries, appVersion, chunk framing and manifest identity cannot be tampered with.
     */
    fun aadBytes(): ByteArray {
        val c = counts
        return buildString(256) {
            append("count-aad-v1")
            append("|format=").append(format)
            append("|fv=").append(formatVersion)
            append("|app=").append(appVersion)
            append("|sv=").append(schemaVersion)
            append("|id=").append(backupId)
            append("|kind=").append(kind)
            append("|at=").append(createdAt)
            append("|entry=").append(payloadEntry)
            append("|psha=").append(payloadSha256)
            append("|psize=").append(payloadSizeBytes)
            append("|chunk=").append(crypto?.chunkSize ?: 0)
            append("|acc=").append(c.accounts)
            append("|cat=").append(c.categories)
            append("|live=").append(c.liveTransactions)
            append("|del=").append(c.deletedTransactions)
            append("|alloc=").append(c.allocations)
            append("|bp=").append(c.budgetPlans)
            append("|tag=").append(c.tags)
            append("|tt=").append(c.transactionTags)
            append("|rt=").append(c.recognitionTasks)
            if (schemaVersion >= 10) {
                append("|cr=").append(c.classificationRules)
                append("|cap=").append(c.categoryAccountPreferences)
            }
            if (schemaVersion >= 14) append("|rr=").append(c.recurringRuleRevisions)
            if (schemaVersion >= 15) append("|ro=").append(c.recurringOccurrences)
        }.toByteArray(Charsets.UTF_8)
    }

    fun toJson(): String {
        val sb = StringBuilder(512)
        var first = true
        fun comma() {
            if (!first) sb.append(',')
            first = false
        }
        fun propStr(key: String, value: String) {
            comma()
            appendJsonStringValue(sb, key)
            sb.append(':')
            appendJsonStringValue(sb, value)
        }
        fun propInt(key: String, value: Int) {
            comma()
            appendJsonStringValue(sb, key)
            sb.append(':').append(value)
        }
        fun propLong(key: String, value: Long) {
            comma()
            appendJsonStringValue(sb, key)
            sb.append(':').append(value)
        }
        fun propBool(key: String, value: Boolean) {
            comma()
            appendJsonStringValue(sb, key)
            sb.append(':').append(value)
        }

        sb.append('{')
        propStr("format", format)
        propInt("format_version", formatVersion)
        propStr("app_version", appVersion)
        propInt("schema_version", schemaVersion)
        propStr("backup_id", backupId)
        propStr("kind", kind)
        propLong("created_at", createdAt)
        propBool("encrypted", encrypted)
        propStr("payload_entry", payloadEntry)
        propStr("payload_sha256", payloadSha256)
        propLong("payload_size_bytes", payloadSizeBytes)
        if (!ciphertextSha256.isNullOrBlank()) {
            propStr("ciphertext_sha256", ciphertextSha256)
        }
        if (crypto != null) {
            comma()
            appendJsonStringValue(sb, "crypto")
            sb.append(":{")
            appendJsonStringValue(sb, "cipher")
            sb.append(':')
            appendJsonStringValue(sb, crypto.cipher)
            sb.append(',')
            appendJsonStringValue(sb, "kdf")
            sb.append(':')
            appendJsonStringValue(sb, crypto.kdf)
            sb.append(',')
            appendJsonStringValue(sb, "iterations")
            sb.append(':').append(crypto.iterations)
            sb.append(',')
            appendJsonStringValue(sb, "chunk_size")
            sb.append(':').append(crypto.chunkSize)
            sb.append(',')
            appendJsonStringValue(sb, "salt")
            sb.append(':')
            appendJsonStringValue(sb, crypto.saltB64)
            sb.append(',')
            appendJsonStringValue(sb, "iv")
            sb.append(':')
            appendJsonStringValue(sb, crypto.ivB64)
            sb.append('}')
        }
        comma()
        appendJsonStringValue(sb, "counts")
        sb.append(":{")
        appendJsonStringValue(sb, "accounts"); sb.append(':').append(counts.accounts)
        sb.append(','); appendJsonStringValue(sb, "categories"); sb.append(':').append(counts.categories)
        sb.append(','); appendJsonStringValue(sb, "live_transactions"); sb.append(':').append(counts.liveTransactions)
        sb.append(','); appendJsonStringValue(sb, "deleted_transactions"); sb.append(':').append(counts.deletedTransactions)
        sb.append(','); appendJsonStringValue(sb, "allocations"); sb.append(':').append(counts.allocations)
        sb.append(','); appendJsonStringValue(sb, "budget_plans"); sb.append(':').append(counts.budgetPlans)
        sb.append(','); appendJsonStringValue(sb, "tags"); sb.append(':').append(counts.tags)
        sb.append(','); appendJsonStringValue(sb, "transaction_tags"); sb.append(':').append(counts.transactionTags)
        sb.append(','); appendJsonStringValue(sb, "recognition_tasks"); sb.append(':').append(counts.recognitionTasks)
        if (schemaVersion >= 10) {
            sb.append(','); appendJsonStringValue(sb, "classification_rules"); sb.append(':').append(counts.classificationRules)
            sb.append(','); appendJsonStringValue(sb, "category_account_preferences"); sb.append(':').append(counts.categoryAccountPreferences)
        }
        if (schemaVersion >= 14) {
            sb.append(','); appendJsonStringValue(sb, "recurring_rule_revisions"); sb.append(':').append(counts.recurringRuleRevisions)
        }
        if (schemaVersion >= 15) {
            sb.append(','); appendJsonStringValue(sb, "recurring_occurrences"); sb.append(':').append(counts.recurringOccurrences)
        }
        sb.append('}')
        sb.append('}')
        return sb.toString()
    }

    companion object {
        const val FORMAT_V1 = "count-backup-v1"
        const val CURRENT_FORMAT_VERSION = 1
        private val VALID_KINDS = setOf("MANUAL", "AUTO", "PRE_RESTORE")
        private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")

        @Volatile
        internal var jsonObjectParserHook: ((String) -> Map<String, Any?>)? = null

        private fun isSafeSimpleEntry(entry: String): Boolean =
            entry.isNotBlank() &&
                !entry.contains("..") &&
                !entry.contains('/') &&
                !entry.contains('\\')

        private fun reqStrictLong(obj: Map<String, Any?>, key: String): Long = when (val raw = obj[key]) {
            is Long -> raw
            is Int -> raw.toLong()
            else -> throw IllegalArgumentException("Invalid integer field: $key")
        }

        private fun reqStrictInt(obj: Map<String, Any?>, key: String): Int {
            val value = reqStrictLong(obj, key)
            require(value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { "Integer overflow for $key" }
            return value.toInt()
        }

        @Suppress("UNCHECKED_CAST")
        fun fromJsonOrNull(json: String?): BackupManifest? {
            if (json.isNullOrBlank()) return null
            return try {
                val parser = jsonObjectParserHook ?: { raw -> parseStrictJsonObject(raw) }
                val root = parser(json)
                fun reqStr(key: String): String =
                    (root[key] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                        ?: throw IllegalArgumentException("Missing $key")

                val format = reqStr("format")
                val formatVersion = reqStrictInt(root, "format_version")
                if (format != FORMAT_V1 || formatVersion != CURRENT_FORMAT_VERSION) return null

                val appVersion = reqStr("app_version")
                val schemaVersion = reqStrictInt(root, "schema_version")
                val kind = reqStr("kind")
                val createdAt = reqStrictLong(root, "created_at")
                val encrypted = (root["encrypted"] as? Boolean) ?: return null
                val payloadEntry = reqStr("payload_entry")
                val payloadSha256 = reqStr("payload_sha256").lowercase()
                val payloadSizeBytes = reqStrictLong(root, "payload_size_bytes")

                if (schemaVersion < 1 || kind !in VALID_KINDS || createdAt <= 0L) return null
                if (!isSafeSimpleEntry(payloadEntry)) return null
                if (!SHA256_REGEX.matches(payloadSha256)) return null
                if (payloadSizeBytes !in 1L..BackupArchive.MAX_PAYLOAD_BYTES) return null

                val expectedEntry = if (encrypted) {
                    BackupArchive.ENCRYPTED_PAYLOAD_ENTRY
                } else {
                    BackupArchive.PLAIN_PAYLOAD_ENTRY
                }
                if (payloadEntry != expectedEntry) return null

                val hasCipherShaField = root.containsKey("ciphertext_sha256") && root["ciphertext_sha256"] != null
                val hasCryptoField = root.containsKey("crypto") && root["crypto"] != null
                if (!encrypted) {
                    if (hasCryptoField || hasCipherShaField) return null
                }
                val ciphertextSha256 = (root["ciphertext_sha256"] as? String)?.trim()?.lowercase()?.ifEmpty { null }
                val cryptoObj = root["crypto"] as? Map<String, Any?>
                val crypto = if (cryptoObj != null) {
                    val cipher = (cryptoObj["cipher"] as? String)?.trim().orEmpty()
                    val kdf = (cryptoObj["kdf"] as? String)?.trim().orEmpty()
                    val iterations = reqStrictInt(cryptoObj, "iterations")
                    val chunkSize = reqStrictInt(cryptoObj, "chunk_size")
                    val saltB64 = (cryptoObj["salt"] as? String)?.trim().orEmpty()
                    val ivB64 = (cryptoObj["iv"] as? String)?.trim().orEmpty()
                    if (cipher != BackupCrypto.CIPHER_AES_256_GCM ||
                        kdf != BackupCrypto.KDF_PBKDF2_HMAC_SHA256 ||
                        iterations !in 10_000..2_000_000 ||
                        chunkSize !in BackupCrypto.MIN_CHUNK_SIZE..BackupCrypto.MAX_CHUNK_SIZE ||
                        saltB64.isEmpty() ||
                        ivB64.isEmpty()
                    ) {
                        return null
                    }
                    val saltBytes = Base64.getDecoder().decode(saltB64)
                    val ivBytes = Base64.getDecoder().decode(ivB64)
                    if (saltBytes.size < 8 || ivBytes.size != 12) return null
                    BackupCryptoSpec(cipher, kdf, iterations, chunkSize, saltB64, ivB64)
                } else {
                    null
                }
                if (encrypted) {
                    if (crypto == null || ciphertextSha256 == null || !SHA256_REGEX.matches(ciphertextSha256)) {
                        return null
                    }
                } else {
                    if (crypto != null || ciphertextSha256 != null) return null
                }

                val countsObj = root["counts"] as? Map<String, Any?> ?: return null
                fun countField(key: String): Long {
                    if (!countsObj.containsKey(key)) return 0L
                    val v = reqStrictLong(countsObj, key)
                    require(v >= 0L) { "Negative count for $key" }
                    return v
                }
                val counts = BackupCounts(
                    accounts = countField("accounts"),
                    categories = countField("categories"),
                    liveTransactions = countField("live_transactions"),
                    deletedTransactions = countField("deleted_transactions"),
                    allocations = countField("allocations"),
                    budgetPlans = countField("budget_plans"),
                    tags = countField("tags"),
                    transactionTags = countField("transaction_tags"),
                    recognitionTasks = countField("recognition_tasks"),
                    classificationRules = countField("classification_rules"),
                    recurringOccurrences = countField("recurring_occurrences"),
                    recurringRuleRevisions = countField("recurring_rule_revisions"),
                    categoryAccountPreferences = countField("category_account_preferences"),
                )

                BackupManifest(
                    format = format,
                    formatVersion = formatVersion,
                    appVersion = appVersion,
                    schemaVersion = schemaVersion,
                    backupId = reqStr("backup_id"),
                    kind = kind,
                    createdAt = createdAt,
                    encrypted = encrypted,
                    payloadEntry = payloadEntry,
                    payloadSha256 = payloadSha256,
                    payloadSizeBytes = payloadSizeBytes,
                    ciphertextSha256 = ciphertextSha256,
                    crypto = crypto,
                    counts = counts,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
}
