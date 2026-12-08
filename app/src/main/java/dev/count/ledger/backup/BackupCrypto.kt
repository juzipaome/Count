package dev.count.ledger.backup

import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class BackupInvalidPasswordException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

data class EncryptedPayload(
    val ciphertext: ByteArray,
    val saltB64: String,
    val ivB64: String,
    val iterations: Int,
    val kdf: String = BackupCrypto.KDF_PBKDF2_HMAC_SHA256,
    val cipher: String = BackupCrypto.CIPHER_AES_256_GCM,
)

data class EncryptedFileResult(
    val ciphertextSizeBytes: Long,
    val ciphertextSha256: String,
    val saltB64: String,
    val ivB64: String,
    val iterations: Int,
    val chunkSize: Int,
    val kdf: String = BackupCrypto.KDF_PBKDF2_HMAC_SHA256,
    val cipher: String = BackupCrypto.CIPHER_AES_256_GCM,
)

data class DecryptedFileResult(
    val plaintextSizeBytes: Long,
    val plaintextSha256: String,
)

object BackupCrypto {
    const val KDF_PBKDF2_HMAC_SHA256 = "PBKDF2WithHmacSHA256"
    const val CIPHER_AES_256_GCM = "AES/GCM/NoPadding"
    const val DEFAULT_ITERATIONS = 120_000
    const val DEFAULT_CHUNK_SIZE = 1024 * 1024
    const val MIN_CHUNK_SIZE = 4096
    const val MAX_CHUNK_SIZE = 4 * 1024 * 1024
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128
    private const val TAG_BYTES = TAG_BITS / 8
    private const val HASH_BUFFER_BYTES = 64 * 1024

    private val secureRandom = SecureRandom()

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(HASH_BUFFER_BYTES)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun encryptAesGcm(
        plaintext: ByteArray,
        password: CharArray,
        iterations: Int = DEFAULT_ITERATIONS,
        aad: ByteArray? = null,
    ): EncryptedPayload {
        require(password.isNotEmpty()) { "加密口令不能为空" }
        require(iterations in 10_000..2_000_000) { "KDF 迭代次数无效" }
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val keyBytes = deriveKey(password, salt, iterations)
        return try {
            val cipher = Cipher.getInstance(CIPHER_AES_256_GCM)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(TAG_BITS, iv))
            if (aad != null && aad.isNotEmpty()) {
                cipher.updateAAD(aad)
            }
            val ciphertext = cipher.doFinal(plaintext)
            EncryptedPayload(
                ciphertext = ciphertext,
                saltB64 = Base64.getEncoder().encodeToString(salt),
                ivB64 = Base64.getEncoder().encodeToString(iv),
                iterations = iterations,
            )
        } finally {
            keyBytes.fill(0)
        }
    }

    fun decryptAesGcm(
        ciphertext: ByteArray,
        password: CharArray,
        saltB64: String,
        ivB64: String,
        iterations: Int = DEFAULT_ITERATIONS,
        aad: ByteArray? = null,
    ): ByteArray {
        if (password.isEmpty()) throw BackupInvalidPasswordException("请输入备份密码")
        require(iterations in 10_000..2_000_000) { "备份密钥参数无效" }
        val salt = decodeBase64Field(saltB64, "备份盐值格式无效")
        val iv = decodeBase64Field(ivB64, "备份初始化向量无效")
        require(salt.size >= 8 && iv.size == IV_BYTES) { "备份加密参数长度异常" }
        val keyBytes = deriveKey(password, salt, iterations)
        return try {
            val cipher = Cipher.getInstance(CIPHER_AES_256_GCM)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(TAG_BITS, iv))
            if (aad != null && aad.isNotEmpty()) {
                cipher.updateAAD(aad)
            }
            cipher.doFinal(ciphertext)
        } catch (error: AEADBadTagException) {
            throw BackupInvalidPasswordException("备份密码错误或备份已损坏", error)
        } finally {
            keyBytes.fill(0)
        }
    }

    fun generateSaltAndIvB64(): Pair<String, String> {
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val encoder = Base64.getEncoder()
        return encoder.encodeToString(salt) to encoder.encodeToString(iv)
    }

    /**
     * Encrypts [plainFile] into bounded independently authenticated AES-256-GCM chunks
     * so Conscrypt never accumulates the whole payload in its internal heap buffer.
     */
    fun encryptAesGcmFile(
        plainFile: File,
        cipherFile: File,
        password: CharArray,
        saltB64: String,
        ivB64: String,
        iterations: Int = DEFAULT_ITERATIONS,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        aad: ByteArray? = null,
    ): EncryptedFileResult {
        require(password.isNotEmpty()) { "加密口令不能为空" }
        require(iterations in 10_000..2_000_000) { "KDF 迭代次数无效" }
        require(chunkSize in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) { "分块大小超出有效范围" }
        val totalPlainSize = plainFile.length()
        require(plainFile.exists() && totalPlainSize in 1L..BackupArchive.MAX_PAYLOAD_BYTES) { "备份明文体积无效" }

        val salt = decodeBase64Field(saltB64, "备份盐值格式无效")
        val baseIv = decodeBase64Field(ivB64, "备份初始化向量无效")
        require(salt.size >= 8 && baseIv.size == IV_BYTES) { "备份加密参数长度异常" }
        cipherFile.parentFile?.mkdirs()

        val keyBytes = deriveKey(password, salt, iterations)
        val keySpec = SecretKeySpec(keyBytes, "AES")
        val digest = MessageDigest.getInstance("SHA-256")
        val plainChunk = ByteArray(chunkSize)
        var totalRead = 0L
        var cipherSize = 0L
        var chunkIndex = 0

        return try {
            val cipher = Cipher.getInstance(CIPHER_AES_256_GCM)
            plainFile.inputStream().use { input ->
                cipherFile.outputStream().buffered().use { out ->
                    while (totalRead < totalPlainSize) {
                        val toRead = minOf(chunkSize.toLong(), totalPlainSize - totalRead).toInt()
                        val read = readFullyExact(input, plainChunk, toRead)
                        totalRead += read
                        val isFinal = totalRead == totalPlainSize
                        val chunkIv = deriveChunkIv(baseIv, chunkIndex, isFinal)
                        val chunkAad = chunkAadBytes(aad, chunkIndex, isFinal)
                        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, chunkIv))
                        cipher.updateAAD(chunkAad)
                        val encryptedChunk = cipher.doFinal(plainChunk, 0, read)
                        try {
                            digest.update(encryptedChunk)
                            out.write(encryptedChunk)
                            cipherSize += encryptedChunk.size
                        } finally {
                            encryptedChunk.fill(0)
                        }
                        chunkIndex += 1
                    }
                    out.flush()
                }
            }
            EncryptedFileResult(
                ciphertextSizeBytes = cipherSize,
                ciphertextSha256 = digest.digest().joinToString("") { "%02x".format(it) },
                saltB64 = saltB64,
                ivB64 = ivB64,
                iterations = iterations,
                chunkSize = chunkSize,
            )
        } catch (error: Throwable) {
            cipherFile.delete()
            throw error
        } finally {
            plainChunk.fill(0)
            keyBytes.fill(0)
            baseIv.fill(0)
            salt.fill(0)
        }
    }

    fun decryptAesGcmFile(
        cipherFile: File,
        plainFile: File,
        password: CharArray,
        saltB64: String,
        ivB64: String,
        iterations: Int = DEFAULT_ITERATIONS,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        aad: ByteArray? = null,
        maxPlainBytes: Long = BackupArchive.MAX_PAYLOAD_BYTES,
    ): DecryptedFileResult {
        if (password.isEmpty()) throw BackupInvalidPasswordException("请输入备份密码")
        require(iterations in 10_000..2_000_000) { "备份密钥参数无效" }
        require(chunkSize in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) { "分块大小超出有效范围" }
        val totalCipherSize = cipherFile.length()
        require(cipherFile.exists() && totalCipherSize >= TAG_BYTES.toLong()) { "密文数据长度异常" }
        require(totalCipherSize <= BackupArchive.MAX_ENCRYPTED_PAYLOAD_BYTES) { "加密备份体积超出上限" }

        val salt = decodeBase64Field(saltB64, "备份盐值格式无效")
        val baseIv = decodeBase64Field(ivB64, "备份初始化向量无效")
        require(salt.size >= 8 && baseIv.size == IV_BYTES) { "备份加密参数长度异常" }
        plainFile.parentFile?.mkdirs()

        val cipherChunkMax = chunkSize + TAG_BYTES
        val cipherBuf = ByteArray(cipherChunkMax)
        val keyBytes = deriveKey(password, salt, iterations)
        val keySpec = SecretKeySpec(keyBytes, "AES")
        val digest = MessageDigest.getInstance("SHA-256")
        var totalConsumed = 0L
        var plainSize = 0L
        var chunkIndex = 0

        return try {
            val cipher = Cipher.getInstance(CIPHER_AES_256_GCM)
            cipherFile.inputStream().use { input ->
                plainFile.outputStream().buffered().use { out ->
                    while (totalConsumed < totalCipherSize) {
                        val remaining = totalCipherSize - totalConsumed
                        val isFinal = remaining <= cipherChunkMax.toLong()
                        val toRead = if (isFinal) remaining.toInt() else cipherChunkMax
                        if (toRead < TAG_BYTES) {
                            throw IllegalArgumentException("加密分块长度损坏")
                        }
                        val read = readFullyExact(input, cipherBuf, toRead)
                        totalConsumed += read
                        val chunkIv = deriveChunkIv(baseIv, chunkIndex, isFinal)
                        val chunkAad = chunkAadBytes(aad, chunkIndex, isFinal)
                        cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, chunkIv))
                        cipher.updateAAD(chunkAad)
                        val decryptedChunk = cipher.doFinal(cipherBuf, 0, read)
                        try {
                            plainSize += decryptedChunk.size
                            if (plainSize > maxPlainBytes) {
                                throw IllegalArgumentException("解密后数据库体积超出上限")
                            }
                            digest.update(decryptedChunk)
                            out.write(decryptedChunk)
                        } finally {
                            decryptedChunk.fill(0)
                        }
                        chunkIndex += 1
                    }
                    out.flush()
                }
            }
            DecryptedFileResult(
                plaintextSizeBytes = plainSize,
                plaintextSha256 = digest.digest().joinToString("") { "%02x".format(it) },
            )
        } catch (error: AEADBadTagException) {
            plainFile.delete()
            throw BackupInvalidPasswordException("备份密码错误或备份已损坏", error)
        } catch (error: Throwable) {
            plainFile.delete()
            throw error
        } finally {
            cipherBuf.fill(0)
            keyBytes.fill(0)
            baseIv.fill(0)
            salt.fill(0)
        }
    }

    private fun deriveChunkIv(baseIv: ByteArray, chunkIndex: Int, isFinal: Boolean): ByteArray {
        val iv = baseIv.copyOf()
        iv[7] = (iv[7].toInt() xor ((chunkIndex ushr 24) and 0xFF)).toByte()
        iv[8] = (iv[8].toInt() xor ((chunkIndex ushr 16) and 0xFF)).toByte()
        iv[9] = (iv[9].toInt() xor ((chunkIndex ushr 8) and 0xFF)).toByte()
        iv[10] = (iv[10].toInt() xor (chunkIndex and 0xFF)).toByte()
        if (isFinal) {
            iv[11] = (iv[11].toInt() xor 0x01).toByte()
        }
        return iv
    }

    private fun chunkAadBytes(baseAad: ByteArray?, chunkIndex: Int, isFinal: Boolean): ByteArray {
        val suffix = "|chunk=$chunkIndex|final=${if (isFinal) 1 else 0}".toByteArray(Charsets.UTF_8)
        if (baseAad == null || baseAad.isEmpty()) return suffix
        return ByteArray(baseAad.size + suffix.size).apply {
            System.arraycopy(baseAad, 0, this, 0, baseAad.size)
            System.arraycopy(suffix, 0, this, baseAad.size, suffix.size)
        }
    }

    private fun readFullyExact(input: java.io.InputStream, dest: ByteArray, length: Int): Int {
        var offset = 0
        while (offset < length) {
            val read = input.read(dest, offset, length - offset)
            if (read <= 0) {
                throw IllegalStateException("文件提前结束，预期 $length 字节，实读 $offset 字节")
            }
            offset += read
        }
        return offset
    }

    private fun decodeBase64Field(encoded: String, errorMessage: String): ByteArray =
        try {
            Base64.getDecoder().decode(encoded)
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException(errorMessage, error)
        }

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(KDF_PBKDF2_HMAC_SHA256).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
