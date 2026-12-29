package dev.count.ledger.backup

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import okhttp3.HttpUrl

enum class WebDavPreset(
    val label: String,
    val defaultUrl: String,
    val urlHint: String,
    val passwordHint: String,
) {
    Nutstore(
        label = "坚果云",
        defaultUrl = "https://dav.jianguoyun.com/dav/",
        urlHint = "https://dav.jianguoyun.com/dav/",
        passwordHint = "请填写坚果云安全设置中生成的第三方应用密码，而非账号登录密码",
    ),
    Nextcloud(
        label = "Nextcloud",
        defaultUrl = "",
        urlHint = "https://你的域名/remote.php/dav/files/用户名/",
        passwordHint = "建议使用 Nextcloud 安全设置中的应用密码",
    ),
    Custom(
        label = "自定义 / 自建",
        defaultUrl = "",
        urlHint = "https://example.com/dav/ 或 http://100.x.y.z:端口/dav/",
        passwordHint = "公网仅支持 HTTPS；局域网与 Tailscale 私网支持 HTTP",
    );

    companion object {
        fun detect(serverUrl: String): WebDavPreset {
            val normalized = serverUrl.trim().lowercase(Locale.ROOT)
            return when {
                normalized.startsWith("https://dav.jianguoyun.com/") || normalized == "https://dav.jianguoyun.com" -> Nutstore
                normalized.contains("/remote.php/dav/") -> Nextcloud
                else -> Custom
            }
        }
    }
}

data class NormalizedWebDavUrl(
    val serverUrl: String,
    val scheme: String,
    val host: String,
    val port: Int,
    val isPrivateHttp: Boolean,
)

data class WebDavConfig(
    val serverUrl: String = "",
    val remoteDir: String = DEFAULT_REMOTE_DIR,
    val username: String = "",
    val hasPassword: Boolean = false,
    val autoEnabled: Boolean = false,
    val wifiOnly: Boolean = false,
    val encryptEnabled: Boolean = false,
    val hasEncryptionPassphrase: Boolean = false,
    val keepCount: Int = DEFAULT_KEEP_COUNT,
    val lastAutoSuccessAt: Long = 0L,
    val lastAutoRunAt: Long = 0L,
    val lastAutoError: String? = null,
    val lastAutoStatusNote: String? = null,
    val lastUploadedDigest: String? = null,
    val lastUploadedTargetKey: String? = null,
    val configRevision: Long = 0L,
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank()

    val isPrivateHttp: Boolean
        get() = serverUrl.startsWith("http://", ignoreCase = true)

    fun targetCollectionUrl(): String {
        if (serverUrl.isBlank()) return ""
        return WebDavUrlPolicy.buildCollectionUrl(serverUrl, remoteDir)
    }

    fun targetKey(): String = "${targetCollectionUrl()}|enc=$encryptEnabled"

    fun redactedDocumentUri(fileName: String): String {
        val parsed = runCatching { URI(targetCollectionUrl()) }.getOrNull()
        val host = parsed?.host?.takeIf { it.isNotBlank() } ?: "webdav"
        val portSuffix = if (parsed != null && parsed.port > 0) ":${parsed.port}" else ""
        val path = (parsed?.rawPath ?: "/").trimEnd('/')
        return "webdav://$host$portSuffix$path/$fileName"
    }

    companion object {
        const val DEFAULT_REMOTE_DIR = "CountBackup"
        const val DEFAULT_KEEP_COUNT = 7
        const val KEEP_UNLIMITED = 0
        val RETENTION_OPTIONS = listOf(7, 14, 30, KEEP_UNLIMITED)
    }
}

object WebDavAutoBackupPolicy {
    const val FAILURE_RETRY_COOLDOWN_MS = 10L * 60_000L
    const val SKIP_RECHECK_COOLDOWN_MS = 2L * 60_000L

    fun shouldRunOnAppOpen(
        config: WebDavConfig,
        nowEpochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (!config.autoEnabled || !config.isConfigured) {
            return false
        }
        if (config.encryptEnabled && !config.hasEncryptionPassphrase) {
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
        if (!config.lastAutoStatusNote.isNullOrBlank() && config.lastAutoRunAt > 0L) {
            val elapsedMs = nowEpochMs - config.lastAutoRunAt
            if (elapsedMs in 0L until SKIP_RECHECK_COOLDOWN_MS) {
                return false
            }
        }
        return true
    }
}

object WebDavUrlPolicy {
    private val IPV4_REGEX = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    fun validateAndNormalizeServerUrl(raw: String): NormalizedWebDavUrl {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty() && trimmed.length <= 512) { "请输入有效的 WebDAV 服务器地址" }
        require(trimmed.none { it.code < 0x20 || it.code == 0x7F }) { "服务器地址包含无效控制字符" }

        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: throw IllegalArgumentException("请输入有效的服务器地址（例如 https://dav.jianguoyun.com/dav/）")
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        require(scheme == "https" || scheme == "http") { "服务器地址必须以 https:// 或 http:// 开头" }
        require(uri.rawUserInfo == null) { "请勿在服务器地址中包含账号或密码，请使用下方账号密码框填写" }
        require(uri.query == null && uri.fragment == null) { "服务器地址不能包含查询参数或片段（? / #）" }

        val host = uri.host?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("服务器地址缺少有效的主机名或 IP")
        val port = uri.port
        require(port == -1 || port in 1..65535) { "端口号必须在 1 到 65535 之间" }

        val rawPath = uri.rawPath.orEmpty()
        require(!rawPath.contains('\\')) { "服务器路径不能包含反斜杠" }
        val segments = rawPath.split('/').filter { it.isNotEmpty() }
        require(segments.none { it == "." || it == ".." }) { "服务器路径不能包含 . 或 .." }

        val privateHost = isPrivateOrTailscaleHost(host)
        if (scheme == "http" && !privateHost) {
            throw IllegalArgumentException("公网地址仅支持 HTTPS；仅局域网或 Tailscale 私网地址允许使用 HTTP")
        }

        val normalizedPath = if (segments.isEmpty()) "/" else "/${segments.joinToString("/")}/"
        val hostPart = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val portPart = if (port == -1 || (scheme == "https" && port == 443) || (scheme == "http" && port == 80)) {
            ""
        } else {
            ":$port"
        }
        val normalizedUrl = "$scheme://$hostPart$portPart$normalizedPath"
        return NormalizedWebDavUrl(
            serverUrl = normalizedUrl,
            scheme = scheme,
            host = host,
            port = if (port != -1) port else if (scheme == "https") 443 else 80,
            isPrivateHttp = scheme == "http",
        )
    }

    fun normalizeRemoteDir(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        require(trimmed.length <= 160) { "远端目录路径过长" }
        require(trimmed.none { it.code < 0x20 || it.code == 0x7F }) { "远端目录包含无效字符" }
        require(!trimmed.contains('\\') && !trimmed.contains('?') && !trimmed.contains('#')) {
            "远端目录不能包含 \\、? 或 #"
        }
        val segments = trimmed.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        require(segments.none { it == "." || it == ".." }) { "远端目录不能包含 . 或 .." }
        return segments.joinToString("/")
    }

    fun buildCollectionUrl(normalizedServerUrl: String, normalizedRemoteDir: String): String {
        val base = normalizedServerUrl.trimEnd('/')
        if (normalizedRemoteDir.isBlank()) return "$base/"
        val encoded = normalizedRemoteDir.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { encodePathSegment(it) }
        return "$base/$encoded/"
    }

    fun buildFileUrl(collectionUrl: String, fileName: String): String {
        require(isSafeFileName(fileName)) { "无效的远端文件名" }
        return "${collectionUrl.trimEnd('/')}/${encodePathSegment(fileName)}"
    }

    fun isSafeFileName(name: String): Boolean =
        name.isNotBlank() &&
            name.length <= 200 &&
            name != "." &&
            name != ".." &&
            !name.contains('/') &&
            !name.contains('\\') &&
            !name.contains("..") &&
            name.none { it.code < 0x20 || it.code == 0x7F }

    fun encodePathSegment(segment: String): String =
        URLEncoder.encode(segment, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
            .replace("%7E", "~")

    fun isSafeSameOriginRedirect(from: HttpUrl, to: HttpUrl): Boolean =
        from.scheme.equals(to.scheme, ignoreCase = true) &&
            from.host.equals(to.host, ignoreCase = true) &&
            from.port == to.port

    fun isPrivateOrTailscaleHost(rawHost: String): Boolean {
        val host = rawHost.trim().removePrefix("[").removeSuffix("]").trimEnd('.').lowercase(Locale.ROOT)
        if (host.isEmpty()) return false
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".ts.net")) {
            return true
        }
        val ipv4Match = IPV4_REGEX.matchEntire(host)
        if (ipv4Match != null) {
            val octets = (1..4).map { ipv4Match.groupValues[it].toInt() }
            if (octets.any { it !in 0..255 }) return false
            return isPrivateOrTailscaleIpv4Bytes(
                octets[0],
                octets[1],
                octets[2],
                octets[3],
            )
        }
        if (host.contains(':')) {
            val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
            return isPrivateOrTailscaleAddress(addr)
        }
        return false
    }

    fun isPrivateOrTailscaleAddress(address: InetAddress): Boolean {
        val bytes = address.address
        return when (address) {
            is Inet4Address -> isPrivateOrTailscaleIpv4Bytes(
                bytes[0].toInt() and 0xFF,
                bytes[1].toInt() and 0xFF,
                bytes[2].toInt() and 0xFF,
                bytes[3].toInt() and 0xFF,
            )
            is Inet6Address -> {
                if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) {
                    return true
                }
                val first = bytes[0].toInt() and 0xFF
                // fc00::/7 Unique Local Address (includes Tailscale fd7a:115c:a1e0::/48)
                if ((first and 0xFE) == 0xFC) return true
                // IPv4-mapped IPv6 ::ffff:a.b.c.d
                val isV4Mapped = (0..9).all { bytes[it].toInt() == 0 } &&
                    (bytes[10].toInt() and 0xFF) == 0xFF &&
                    (bytes[11].toInt() and 0xFF) == 0xFF
                if (isV4Mapped) {
                    isPrivateOrTailscaleIpv4Bytes(
                        bytes[12].toInt() and 0xFF,
                        bytes[13].toInt() and 0xFF,
                        bytes[14].toInt() and 0xFF,
                        bytes[15].toInt() and 0xFF,
                    )
                } else {
                    false
                }
            }
            else -> false
        }
    }

    private fun isPrivateOrTailscaleIpv4Bytes(b0: Int, b1: Int, @Suppress("UNUSED_PARAMETER") b2: Int, @Suppress("UNUSED_PARAMETER") b3: Int): Boolean =
        b0 == 10 || // 10.0.0.0/8
            b0 == 127 || // 127.0.0.0/8 loopback
            (b0 == 172 && b1 in 16..31) || // 172.16.0.0/12
            (b0 == 192 && b1 == 168) || // 192.168.0.0/16
            (b0 == 100 && b1 in 64..127) || // 100.64.0.0/10 Tailscale CGNAT
            (b0 == 169 && b1 == 254) // 169.254.0.0/16 link-local
}
