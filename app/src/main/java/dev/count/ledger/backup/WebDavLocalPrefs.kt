package dev.count.ledger.backup

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal interface WebDavSecretStore {
    fun encrypt(purpose: String, plaintext: String): Pair<String, String>
    fun decrypt(purpose: String, ciphertextB64: String, ivB64: String): String?
}

internal object AndroidWebDavSecretStore : WebDavSecretStore {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "count_webdav_secrets_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    override fun encrypt(purpose: String, plaintext: String): Pair<String, String> {
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(purpose.toByteArray(Charsets.UTF_8))
        val plainBytes = plaintext.toByteArray(Charsets.UTF_8)
        val ct = try {
            cipher.doFinal(plainBytes)
        } finally {
            plainBytes.fill(0)
        }
        val encoder = Base64.getEncoder()
        return encoder.encodeToString(ct) to encoder.encodeToString(cipher.iv)
    }

    override fun decrypt(purpose: String, ciphertextB64: String, ivB64: String): String? {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val key = keyStore.getKey(KEY_ALIAS, null) as? SecretKey ?: return null
            val decoder = Base64.getDecoder()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, decoder.decode(ivB64)))
            cipher.updateAAD(purpose.toByteArray(Charsets.UTF_8))
            val plainBytes = cipher.doFinal(decoder.decode(ciphertextB64))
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

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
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

data class WebDavOperationSnapshot(
    val config: WebDavConfig,
    val serverPassword: String?,
    val backupPassphrase: String?,
)

@SuppressLint("ApplySharedPref")
class WebDavLocalPrefs internal constructor(
    private val prefs: SharedPreferences,
    private val secretStore: WebDavSecretStore = AndroidWebDavSecretStore,
) {
    constructor(
        context: Context,
        prefsName: String = PREFS_NAME,
    ) : this(
        prefs = (context.applicationContext ?: context).getSharedPreferences(prefsName, Context.MODE_PRIVATE),
        secretStore = AndroidWebDavSecretStore,
    )

    private val lock = Any()
    private val _config: MutableStateFlow<WebDavConfig>
    val config: StateFlow<WebDavConfig>

    init {
        synchronized(lock) {
            _config = MutableStateFlow(readConfigLocked())
            config = _config.asStateFlow()
        }
    }

    fun currentConfig(): WebDavConfig = _config.value

    fun snapshotForOperation(): WebDavOperationSnapshot = synchronized(lock) {
        val cfg = readConfigLocked().also { _config.value = it }
        val serverPwd = if (cfg.serverUrl.isNotBlank()) {
            readSecretLocked(serverPasswordPurpose(cfg.serverUrl), KEY_SERVER_PWD_CT, KEY_SERVER_PWD_IV)
        } else {
            null
        }
        val backupPwd = if (cfg.encryptEnabled) {
            readSecretLocked(PURPOSE_BACKUP_PASSPHRASE, KEY_BACKUP_PWD_CT, KEY_BACKUP_PWD_IV)
        } else {
            null
        }
        WebDavOperationSnapshot(
            config = cfg,
            serverPassword = serverPwd,
            backupPassphrase = backupPwd,
        )
    }

    fun saveConnection(
        rawServerUrl: String,
        rawRemoteDir: String,
        username: String,
        password: String?,
        clearPassword: Boolean = false,
    ): WebDavConfig = synchronized(lock) {
        val normalized = WebDavUrlPolicy.validateAndNormalizeServerUrl(rawServerUrl)
        val normalizedDir = WebDavUrlPolicy.normalizeRemoteDir(rawRemoteDir)
        val cleanUser = username.trim()
        require(cleanUser.length <= 200) { "用户名过长" }
        if (!normalized.isPrivateHttp && cleanUser.isEmpty()) {
            throw IllegalArgumentException("公网 WebDAV 请填写用户名")
        }

        val oldServer = prefs.getString(KEY_SERVER_URL, "").orEmpty()
        val oldDir = prefs.getString(KEY_REMOTE_DIR, WebDavConfig.DEFAULT_REMOTE_DIR).orEmpty()
        val serverChanged = oldServer != normalized.serverUrl
        val targetChanged = serverChanged || oldDir != normalizedDir
        val nextRev = prefs.getLong(KEY_CONFIG_REVISION, 0L) + 1L

        val shouldClearPassword = clearPassword || (serverChanged && password.isNullOrEmpty())
        val encryptedPwd = when {
            shouldClearPassword -> null
            !password.isNullOrEmpty() -> secretStore.encrypt(serverPasswordPurpose(normalized.serverUrl), password)
            else -> null
        }

        val editor = prefs.edit()
            .putLong(KEY_CONFIG_REVISION, nextRev)
            .putString(KEY_SERVER_URL, normalized.serverUrl)
            .putString(KEY_REMOTE_DIR, normalizedDir)
            .putString(KEY_USERNAME, cleanUser)
            .remove(KEY_LAST_AUTO_ERROR)
            .remove(KEY_LAST_AUTO_STATUS_NOTE)

        if (shouldClearPassword) {
            editor.remove(KEY_SERVER_PWD_CT).remove(KEY_SERVER_PWD_IV)
        } else if (encryptedPwd != null) {
            editor.putString(KEY_SERVER_PWD_CT, encryptedPwd.first)
                .putString(KEY_SERVER_PWD_IV, encryptedPwd.second)
        }

        if (targetChanged || cleanUser != prefs.getString(KEY_USERNAME, "")) {
            editor.remove(KEY_PLAIN_AUTO)
        }
        if (targetChanged) {
            editor.remove(KEY_LAST_AUTO_SUCCESS_AT)
                .remove(KEY_LAST_AUTO_RUN_AT)
                .remove(KEY_LAST_UPLOADED_DIGEST)
                .remove(KEY_LAST_UPLOADED_TARGET_KEY)
        }

        if (!editor.commit()) throw IOException("无法保存 WebDAV 连接配置")
        readConfigLocked().also { _config.value = it }
    }

    fun clearConnection() = synchronized(lock) {
        val nextRev = prefs.getLong(KEY_CONFIG_REVISION, 0L) + 1L
        val committed = prefs.edit()
            .putLong(KEY_CONFIG_REVISION, nextRev)
            .remove(KEY_SERVER_URL)
            .putString(KEY_REMOTE_DIR, WebDavConfig.DEFAULT_REMOTE_DIR)
            .remove(KEY_USERNAME)
            .remove(KEY_SERVER_PWD_CT)
            .remove(KEY_SERVER_PWD_IV)
            .putBoolean(KEY_AUTO_ENABLED, false)
            .remove(KEY_PLAIN_AUTO)
            .remove(KEY_LAST_AUTO_SUCCESS_AT)
            .remove(KEY_LAST_AUTO_RUN_AT)
            .remove(KEY_LAST_AUTO_ERROR)
            .remove(KEY_LAST_AUTO_STATUS_NOTE)
            .remove(KEY_LAST_UPLOADED_DIGEST)
            .remove(KEY_LAST_UPLOADED_TARGET_KEY)
            .commit()
        if (!committed) throw IOException("无法清除 WebDAV 配置")
        _config.value = readConfigLocked()
    }

    fun setAutoEnabled(enabled: Boolean, confirmPlaintext: Boolean = false) = synchronized(lock) {
        val current = readConfigLocked()
        if (enabled) {
            require(current.encryptEnabled || confirmPlaintext) { "请先确认未加密自动上传" }
            require(current.isConfigured) { "请先配置并保存 WebDAV 服务器" }
        }
        val nextRev = prefs.getLong(KEY_CONFIG_REVISION, 0L) + 1L
        val editor = prefs.edit()
            .putLong(KEY_CONFIG_REVISION, nextRev)
            .putBoolean(KEY_AUTO_ENABLED, enabled && current.encryptEnabled)
            .putBoolean(KEY_PLAIN_AUTO, enabled && !current.encryptEnabled)
            .remove(KEY_LAST_AUTO_ERROR)
            .remove(KEY_LAST_AUTO_STATUS_NOTE)
        if (!enabled) {
            editor.remove(KEY_LAST_AUTO_RUN_AT)
        }
        if (!editor.commit()) throw IOException("无法保存 WebDAV 自动备份开关")
        _config.value = readConfigLocked()
    }

    fun setWifiOnly(wifiOnly: Boolean) = synchronized(lock) {
        val nextRev = prefs.getLong(KEY_CONFIG_REVISION, 0L) + 1L
        val committed = prefs.edit()
            .putLong(KEY_CONFIG_REVISION, nextRev)
            .putBoolean(KEY_WIFI_ONLY, wifiOnly)
            .commit()
        if (!committed) throw IOException("无法保存仅 WLAN 备份设置")
        _config.value = readConfigLocked()
    }

    fun setKeepCount(keepCount: Int) = synchronized(lock) {
        require(keepCount in WebDavConfig.RETENTION_OPTIONS) { "无效的保留份数设置" }
        val nextRev = prefs.getLong(KEY_CONFIG_REVISION, 0L) + 1L
        val committed = prefs.edit()
            .putLong(KEY_CONFIG_REVISION, nextRev)
            .putInt(KEY_KEEP_COUNT, keepCount)
            .commit()
        if (!committed) throw IOException("无法保存远端保留份数设置")
        _config.value = readConfigLocked()
    }

    fun enableEncryption(passphrase: String) = synchronized(lock) {
        require(passphrase.isNotEmpty()) { "加密密码不能为空" }
        val (ct, iv) = secretStore.encrypt(PURPOSE_BACKUP_PASSPHRASE, passphrase)
        val nextRev = prefs.getLong(KEY_CONFIG_REVISION, 0L) + 1L
        val committed = prefs.edit()
            .putLong(KEY_CONFIG_REVISION, nextRev)
            .putBoolean(KEY_AUTO_ENABLED, readConfigLocked().autoEnabled)
            .remove(KEY_PLAIN_AUTO)
            .putBoolean(KEY_ENCRYPT_ENABLED, true)
            .putString(KEY_BACKUP_PWD_CT, ct)
            .putString(KEY_BACKUP_PWD_IV, iv)
            .remove(KEY_LAST_AUTO_ERROR)
            .commit()
        if (!committed) throw IOException("无法保存 WebDAV 加密口令")
        _config.value = readConfigLocked()
    }

    fun disableEncryption(keepPlaintextAuto: Boolean = false) = synchronized(lock) {
        val nextRev = prefs.getLong(KEY_CONFIG_REVISION, 0L) + 1L
        val committed = prefs.edit()
            .putLong(KEY_CONFIG_REVISION, nextRev)
            .putBoolean(KEY_PLAIN_AUTO, keepPlaintextAuto && readConfigLocked().autoEnabled)
            .remove(KEY_AUTO_ENABLED)
            .putBoolean(KEY_ENCRYPT_ENABLED, false)
            .remove(KEY_BACKUP_PWD_CT)
            .remove(KEY_BACKUP_PWD_IV)
            .commit()
        if (!committed) throw IOException("无法关闭 WebDAV 备份加密")
        _config.value = readConfigLocked()
    }

    fun recordAutoSuccess(
        expectedRevision: Long,
        finishedAt: Long,
        digest: String?,
        targetKey: String,
    ) = synchronized(lock) {
        if (prefs.getLong(KEY_CONFIG_REVISION, 0L) != expectedRevision) return@synchronized
        val editor = prefs.edit()
            .putLong(KEY_LAST_AUTO_SUCCESS_AT, finishedAt)
            .putLong(KEY_LAST_AUTO_RUN_AT, finishedAt)
            .remove(KEY_LAST_AUTO_ERROR)
            .remove(KEY_LAST_AUTO_STATUS_NOTE)
            .putString(KEY_LAST_UPLOADED_TARGET_KEY, targetKey)
        if (!digest.isNullOrBlank()) {
            editor.putString(KEY_LAST_UPLOADED_DIGEST, digest)
        }
        editor.commit()
        _config.value = readConfigLocked()
    }

    fun recordManualUploadDigest(
        expectedRevision: Long,
        digest: String?,
        targetKey: String,
    ) = synchronized(lock) {
        if (prefs.getLong(KEY_CONFIG_REVISION, 0L) != expectedRevision) return@synchronized
        if (digest.isNullOrBlank()) return@synchronized
        prefs.edit()
            .putString(KEY_LAST_UPLOADED_DIGEST, digest)
            .putString(KEY_LAST_UPLOADED_TARGET_KEY, targetKey)
            .commit()
        _config.value = readConfigLocked()
    }

    fun recordAutoSkipped(
        expectedRevision: Long,
        checkedAt: Long,
        statusNote: String,
    ) = synchronized(lock) {
        if (prefs.getLong(KEY_CONFIG_REVISION, 0L) != expectedRevision) return@synchronized
        prefs.edit()
            .putLong(KEY_LAST_AUTO_RUN_AT, checkedAt)
            .remove(KEY_LAST_AUTO_ERROR)
            .putString(KEY_LAST_AUTO_STATUS_NOTE, statusNote)
            .commit()
        _config.value = readConfigLocked()
    }

    fun recordAutoFailure(
        expectedRevision: Long,
        runAt: Long,
        errorMessage: String,
    ) = synchronized(lock) {
        if (prefs.getLong(KEY_CONFIG_REVISION, 0L) != expectedRevision) return@synchronized
        prefs.edit()
            .putLong(KEY_LAST_AUTO_RUN_AT, runAt)
            .putString(KEY_LAST_AUTO_ERROR, errorMessage.take(180))
            .remove(KEY_LAST_AUTO_STATUS_NOTE)
            .commit()
        _config.value = readConfigLocked()
    }

    private fun readSecretLocked(purpose: String, ctKey: String, ivKey: String): String? {
        val ct = prefs.getString(ctKey, null)?.takeIf { it.isNotBlank() } ?: return null
        val iv = prefs.getString(ivKey, null)?.takeIf { it.isNotBlank() } ?: return null
        return secretStore.decrypt(purpose, ct, iv)
    }

    private fun readConfigLocked(): WebDavConfig {
        val rawKeep = prefs.getInt(KEY_KEEP_COUNT, WebDavConfig.DEFAULT_KEEP_COUNT)
        val keepCount = if (rawKeep in WebDavConfig.RETENTION_OPTIONS) rawKeep else WebDavConfig.DEFAULT_KEEP_COUNT
        val hasServerPwd = !prefs.getString(KEY_SERVER_PWD_CT, null).isNullOrBlank() &&
            !prefs.getString(KEY_SERVER_PWD_IV, null).isNullOrBlank()
        val hasBackupPwd = !prefs.getString(KEY_BACKUP_PWD_CT, null).isNullOrBlank() &&
            !prefs.getString(KEY_BACKUP_PWD_IV, null).isNullOrBlank()
        // Never downgrade encryptEnabled to false when ciphertext is missing; fail closed instead.
        val encryptEnabled = prefs.getBoolean(KEY_ENCRYPT_ENABLED, false)
        return WebDavConfig(
            serverUrl = prefs.getString(KEY_SERVER_URL, "").orEmpty(),
            remoteDir = prefs.getString(KEY_REMOTE_DIR, WebDavConfig.DEFAULT_REMOTE_DIR)
                ?: WebDavConfig.DEFAULT_REMOTE_DIR,
            username = prefs.getString(KEY_USERNAME, "").orEmpty(),
            hasPassword = hasServerPwd,
            // Legacy auto_enabled never established consent for plaintext uploads.
            autoEnabled = prefs.getBoolean(if (encryptEnabled) KEY_AUTO_ENABLED else KEY_PLAIN_AUTO, false),
            wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, false),
            encryptEnabled = encryptEnabled,
            hasEncryptionPassphrase = hasBackupPwd,
            keepCount = keepCount,
            lastAutoSuccessAt = prefs.getLong(KEY_LAST_AUTO_SUCCESS_AT, 0L),
            lastAutoRunAt = prefs.getLong(KEY_LAST_AUTO_RUN_AT, 0L),
            lastAutoError = prefs.getString(KEY_LAST_AUTO_ERROR, null)?.takeIf { it.isNotBlank() },
            lastAutoStatusNote = prefs.getString(KEY_LAST_AUTO_STATUS_NOTE, null)?.takeIf { it.isNotBlank() },
            lastUploadedDigest = prefs.getString(KEY_LAST_UPLOADED_DIGEST, null)?.takeIf { it.isNotBlank() },
            lastUploadedTargetKey = prefs.getString(KEY_LAST_UPLOADED_TARGET_KEY, null)?.takeIf { it.isNotBlank() },
            configRevision = prefs.getLong(KEY_CONFIG_REVISION, 0L),
        )
    }

    companion object {
        const val PREFS_NAME = "count_webdav_backup_prefs"
        private const val PURPOSE_SERVER_PWD = "webdav_server_password"
        private const val PURPOSE_BACKUP_PASSPHRASE = "webdav_backup_passphrase"

        internal fun serverPasswordPurpose(normalizedServerUrl: String): String =
            "$PURPOSE_SERVER_PWD|$normalizedServerUrl"

        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_REMOTE_DIR = "remote_dir"
        private const val KEY_USERNAME = "username"
        private const val KEY_SERVER_PWD_CT = "server_pwd_ct"
        private const val KEY_SERVER_PWD_IV = "server_pwd_iv"
        private const val KEY_PLAIN_AUTO = "confirmed_plaintext_auto"
        private const val KEY_AUTO_ENABLED = "auto_enabled"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_ENCRYPT_ENABLED = "encrypt_enabled"
        private const val KEY_BACKUP_PWD_CT = "backup_pwd_ct"
        private const val KEY_BACKUP_PWD_IV = "backup_pwd_iv"
        private const val KEY_KEEP_COUNT = "keep_count"
        private const val KEY_LAST_AUTO_SUCCESS_AT = "last_auto_success_at"
        private const val KEY_LAST_AUTO_RUN_AT = "last_auto_run_at"
        private const val KEY_LAST_AUTO_ERROR = "last_auto_error"
        private const val KEY_LAST_AUTO_STATUS_NOTE = "last_auto_status_note"
        private const val KEY_LAST_UPLOADED_DIGEST = "last_uploaded_digest"
        private const val KEY_LAST_UPLOADED_TARGET_KEY = "last_uploaded_target_key"
        private const val KEY_CONFIG_REVISION = "config_revision"
    }
}
