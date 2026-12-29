package dev.count.ledger.backup

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException

object AutoBackupKeystore {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "count_auto_backup_passphrase_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    internal const val PREF_CT = "keystore_passphrase_ct"
    internal const val PREF_IV = "keystore_passphrase_iv"

    fun hasPassphrase(prefs: SharedPreferences): Boolean =
        !prefs.getString(PREF_CT, null).isNullOrBlank() &&
            !prefs.getString(PREF_IV, null).isNullOrBlank()

    internal fun putEncryptedPassphrase(editor: SharedPreferences.Editor, passphrase: String) {
        require(passphrase.isNotEmpty()) { "自动备份密码不能为空" }
        val plainBytes = passphrase.toByteArray(Charsets.UTF_8)
        val (ct, iv) = try {
            encryptWithRecovery(plainBytes)
        } finally {
            plainBytes.fill(0)
        }
        val encoder = Base64.getEncoder()
        editor
            .putString(PREF_CT, encoder.encodeToString(ct))
            .putString(PREF_IV, encoder.encodeToString(iv))
    }

    internal fun removePassphrase(editor: SharedPreferences.Editor) {
        editor.remove(PREF_CT).remove(PREF_IV)
    }

    @SuppressLint("ApplySharedPref")
    fun savePassphrase(context: Context, prefs: SharedPreferences, passphrase: String) {
        val editor = prefs.edit()
        putEncryptedPassphrase(editor, passphrase)
        if (!editor.commit()) {
            throw IOException("无法保存自动备份加密口令")
        }
    }

    fun loadPassphrase(context: Context, prefs: SharedPreferences): String? {
        val ctB64 = prefs.getString(PREF_CT, null)?.takeIf { it.isNotBlank() } ?: return null
        val ivB64 = prefs.getString(PREF_IV, null)?.takeIf { it.isNotBlank() } ?: return null
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val secretKey = keyStore.getKey(KEY_ALIAS, null) as? SecretKey ?: return null
            val decoder = Base64.getDecoder()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, decoder.decode(ivB64)))
            val plainBytes = cipher.doFinal(decoder.decode(ctB64))
            try {
                String(plainBytes, Charsets.UTF_8)
            } finally {
                plainBytes.fill(0)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    @SuppressLint("ApplySharedPref")
    fun clearPassphrase(prefs: SharedPreferences) {
        val editor = prefs.edit()
        removePassphrase(editor)
        if (!editor.commit()) {
            throw IOException("无法清除自动备份加密口令")
        }
    }

    private fun encryptWithRecovery(plainBytes: ByteArray): Pair<ByteArray, ByteArray> {
        fun encryptOnce(forceRecreate: Boolean): Pair<ByteArray, ByteArray> {
            val secretKey = getOrCreateSecretKey(forceRecreate = forceRecreate)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            return cipher.doFinal(plainBytes) to cipher.iv
        }
        return try {
            encryptOnce(forceRecreate = false)
        } catch (_: GeneralSecurityException) {
            encryptOnce(forceRecreate = true)
        } catch (_: ProviderException) {
            encryptOnce(forceRecreate = true)
        }
    }

    private fun getOrCreateSecretKey(forceRecreate: Boolean = false): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (forceRecreate) {
            runCatching { keyStore.deleteEntry(KEY_ALIAS) }
        } else {
            val existing = try {
                keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            } catch (_: GeneralSecurityException) {
                runCatching { keyStore.deleteEntry(KEY_ALIAS) }
                null
            } catch (_: ProviderException) {
                runCatching { keyStore.deleteEntry(KEY_ALIAS) }
                null
            }
            if (existing != null) return existing
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
