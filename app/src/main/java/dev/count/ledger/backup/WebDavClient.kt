package dev.count.ledger.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.w3c.dom.Element
import org.w3c.dom.Node

data class WebDavTarget(
    val serverUrl: String,
    val remoteDir: String,
    val username: String,
    val password: String?,
) {
    val normalizedServer: NormalizedWebDavUrl = WebDavUrlPolicy.validateAndNormalizeServerUrl(serverUrl)
    val normalizedRemoteDir: String = WebDavUrlPolicy.normalizeRemoteDir(remoteDir)
    val collectionUrl: String = WebDavUrlPolicy.buildCollectionUrl(normalizedServer.serverUrl, normalizedRemoteDir)
}

data class WebDavRemoteFile(
    val fileName: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
) {
    val isAutoBackup: Boolean
        get() = fileName.startsWith("count-auto-") && fileName.endsWith(".zip", ignoreCase = true)

    val isManualBackup: Boolean
        get() = fileName.startsWith("count-manual-") && fileName.endsWith(".zip", ignoreCase = true)
}

data class WebDavTestResult(
    val directoryCreated: Boolean,
    val remoteBackupCount: Int,
)

class WebDavException(
    val httpCode: Int?,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

interface WebDavClient {
    suspend fun testConnection(target: WebDavTarget, createMissingDir: Boolean = true): WebDavTestResult
    suspend fun listBackups(target: WebDavTarget): List<WebDavRemoteFile>
    suspend fun uploadFile(target: WebDavTarget, fileName: String, sourceFile: File)
    suspend fun downloadFile(target: WebDavTarget, fileName: String, destFile: File, maxBytes: Long): Long
    suspend fun deleteFile(target: WebDavTarget, fileName: String)
}

internal class OkHttpWebDavClient(
    private val baseClient: OkHttpClient = defaultOkHttpClient(),
) : WebDavClient {

    override suspend fun testConnection(target: WebDavTarget, createMissingDir: Boolean): WebDavTestResult {
        val created = ensureDirectoryExists(target, createIfMissing = createMissingDir)
        val backups = listBackups(target)
        return WebDavTestResult(directoryCreated = created, remoteBackupCount = backups.size)
    }

    override suspend fun listBackups(target: WebDavTarget): List<WebDavRemoteFile> {
        val collectionUrl = target.collectionUrl.toHttpUrl()
        val bodyFactory = { PROPFIND_LIST_XML.toRequestBody(XML_MEDIA_TYPE) }
        executeWithAuthAndRedirects(
            target = target,
            initialUrl = collectionUrl,
            method = "PROPFIND",
            headers = mapOf("Depth" to "1"),
            bodyFactory = bodyFactory,
        ).use { response ->
            val code = response.code
            if (code == 404) return emptyList()
            if (code != 207 && code !in 200..299) {
                throw mapHttpFailure(code, target.normalizedServer.host, "读取远端目录失败")
            }
            val xml = readBoundedUtf8(response, MAX_PROPFIND_XML_BYTES)
            return WebDavXmlParser.parsePropfindFiles(xml, collectionUrl.encodedPath)
        }
    }

    override suspend fun uploadFile(target: WebDavTarget, fileName: String, sourceFile: File) {
        ensureDirectoryExists(target, createIfMissing = true)
        val fileUrl = WebDavUrlPolicy.buildFileUrl(target.collectionUrl, fileName).toHttpUrl()
        var uploaded = false
        try {
            executeWithAuthAndRedirects(
                target = target,
                initialUrl = fileUrl,
                method = "PUT",
                headers = emptyMap(),
                bodyFactory = { sourceFile.asRequestBody(ZIP_MEDIA_TYPE) },
            ).use { response ->
                val code = response.code
                if (code !in 200..299) {
                    throw mapHttpFailure(code, target.normalizedServer.host, "上传备份失败")
                }
                uploaded = true
            }
        } catch (error: Exception) {
            if (!uploaded && shouldCleanupRemoteAfterUploadError(error)) {
                runCatching { deleteFile(target, fileName) }
            }
            throw error
        }
    }

    override suspend fun downloadFile(target: WebDavTarget, fileName: String, destFile: File, maxBytes: Long): Long {
        val fileUrl = WebDavUrlPolicy.buildFileUrl(target.collectionUrl, fileName).toHttpUrl()
        executeWithAuthAndRedirects(
            target = target,
            initialUrl = fileUrl,
            method = "GET",
            headers = emptyMap(),
            bodyFactory = { null },
        ).use { response ->
            val code = response.code
            if (code !in 200..299) {
                throw mapHttpFailure(code, target.normalizedServer.host, "下载远端备份失败")
            }
            val contentLength = response.body?.contentLength() ?: -1L
            if (contentLength > maxBytes) {
                throw WebDavException(code, "远端备份文件体积超出安全上限，已取消下载")
            }
            val input = response.body?.byteStream()
                ?: throw WebDavException(code, "远端未返回文件内容")
            destFile.parentFile?.mkdirs()
            var total = 0L
            destFile.outputStream().use { out ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        throw WebDavException(code, "远端备份文件体积超出安全上限，已中止下载")
                    }
                    out.write(buffer, 0, read)
                }
                out.flush()
            }
            return total
        }
    }

    override suspend fun deleteFile(target: WebDavTarget, fileName: String) {
        val fileUrl = WebDavUrlPolicy.buildFileUrl(target.collectionUrl, fileName).toHttpUrl()
        executeWithAuthAndRedirects(
            target = target,
            initialUrl = fileUrl,
            method = "DELETE",
            headers = emptyMap(),
            bodyFactory = { null },
        ).use { response ->
            val code = response.code
            if (code == 404) return
            if (code !in 200..299) {
                throw mapHttpFailure(code, target.normalizedServer.host, "删除远端备份失败")
            }
        }
    }

    private suspend fun ensureDirectoryExists(target: WebDavTarget, createIfMissing: Boolean): Boolean {
        val collectionUrl = target.collectionUrl.toHttpUrl()
        executeWithAuthAndRedirects(
            target = target,
            initialUrl = collectionUrl,
            method = "PROPFIND",
            headers = mapOf("Depth" to "0"),
            bodyFactory = { PROPFIND_EXISTS_XML.toRequestBody(XML_MEDIA_TYPE) },
        ).use { response ->
            when (response.code) {
                200, 207 -> return false
                404 -> {
                    if (!createIfMissing) {
                        throw WebDavException(404, "远端目录不存在")
                    }
                }
                else -> throw mapHttpFailure(response.code, target.normalizedServer.host, "连接 WebDAV 失败")
            }
        }

        // Target directory does not exist; create subdirectories step-by-step via MKCOL.
        if (target.normalizedRemoteDir.isEmpty()) {
            throw WebDavException(404, "WebDAV 根目录不存在，请检查服务器地址路径")
        }
        val segments = target.normalizedRemoteDir.split('/').filter { it.isNotEmpty() }
        var current = target.normalizedServer.serverUrl.trimEnd('/')
        var createdAny = false
        for (segment in segments) {
            current = "$current/${WebDavUrlPolicy.encodePathSegment(segment)}"
            val dirUrl = "$current/".toHttpUrl()
            executeWithAuthAndRedirects(
                target = target,
                initialUrl = dirUrl,
                method = "MKCOL",
                headers = emptyMap(),
                bodyFactory = { ByteArray(0).toRequestBody(null) },
            ).use { mkcolResp ->
                when (mkcolResp.code) {
                    200, 201, 204 -> createdAny = true
                    405 -> Unit // Already exists on most WebDAV servers
                    else -> throw mapHttpFailure(mkcolResp.code, target.normalizedServer.host, "创建远端目录失败")
                }
            }
        }
        return createdAny
    }

    private suspend fun executeWithAuthAndRedirects(
        target: WebDavTarget,
        initialUrl: HttpUrl,
        method: String,
        headers: Map<String, String>,
        bodyFactory: () -> RequestBody?,
    ): Response {
        val client = clientForTarget(target)
        var currentUrl = initialUrl
        var authHeader: String? = buildBasicAuthHeader(target.username, target.password)
        var triedDigestForCurrentUrl = false
        var redirectHops = 0

        while (true) {
            val request = buildRequest(currentUrl, method, headers, bodyFactory(), authHeader)
            val response = try {
                client.executeCancellable(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: WebDavException) {
                throw error
            } catch (error: Exception) {
                throw mapTransportFailure(error)
            }

            if (response.code == 401 &&
                !triedDigestForCurrentUrl &&
                (target.username.isNotEmpty() || !target.password.isNullOrEmpty())
            ) {
                val digestChallenge = response.headers("WWW-Authenticate")
                    .firstOrNull { it.trim().startsWith("Digest ", ignoreCase = true) }
                if (digestChallenge != null) {
                    val digestHeader = WebDavDigestAuth.buildAuthorizationHeader(
                        challengeHeader = digestChallenge,
                        method = method,
                        uriPath = currentUrl.encodedPath,
                        username = target.username,
                        password = target.password.orEmpty(),
                    )
                    if (digestHeader != null) {
                        response.close()
                        triedDigestForCurrentUrl = true
                        authHeader = digestHeader
                        continue
                    }
                }
            }

            if (response.code in REDIRECT_CODES) {
                val location = response.header("Location")
                response.close()
                if (location.isNullOrBlank()) {
                    throw WebDavException(response.code, "服务器返回了无效的重定向")
                }
                val nextUrl = currentUrl.resolve(location)
                    ?: throw WebDavException(response.code, "服务器返回了无法解析的重定向地址")
                if (!WebDavUrlPolicy.isSafeSameOriginRedirect(currentUrl, nextUrl)) {
                    throw WebDavException(response.code, "为保护账号凭据，已阻止跨源或降级重定向")
                }
                if (redirectHops >= MAX_REDIRECT_HOPS) {
                    throw WebDavException(response.code, "服务器重定向次数过多")
                }
                redirectHops++
                currentUrl = nextUrl
                // Recompute auth for the new URI path (essential for Digest auth uri= binding).
                authHeader = buildBasicAuthHeader(target.username, target.password)
                triedDigestForCurrentUrl = false
                continue
            }

            return response
        }
    }

    private suspend fun OkHttpClient.executeCancellable(request: Request): Response =
        suspendCancellableCoroutine { cont ->
            val call = newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (!cont.isCancelled) {
                            cont.resumeWithException(e)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (cont.isCancelled) {
                            response.close()
                        } else {
                            cont.resume(response) { _, value, _ -> value.close() }
                        }
                    }
                },
            )
        }

    private suspend fun readBoundedUtf8(response: Response, maxBytes: Long): String {
        val contentLength = response.body?.contentLength() ?: -1L
        if (contentLength > maxBytes) {
            throw WebDavException(response.code, "远端目录响应体积超出安全上限")
        }
        val input = response.body?.byteStream() ?: return ""
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw WebDavException(response.code, "远端目录响应体积超出安全上限")
            }
            out.write(buffer, 0, read)
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun buildRequest(
        url: HttpUrl,
        method: String,
        headers: Map<String, String>,
        body: RequestBody?,
        authHeader: String?,
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .method(method, body)
            .header("User-Agent", "CountLedger-WebDAV/1.0")
        if (authHeader != null) {
            builder.header("Authorization", authHeader)
        }
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.build()
    }

    private fun clientForTarget(target: WebDavTarget): OkHttpClient {
        if (!target.normalizedServer.isPrivateHttp) return baseClient
        return baseClient.newBuilder()
            .dns(PrivateOnlyDns(baseClient.dns))
            .build()
    }

    private fun buildBasicAuthHeader(username: String, password: String?): String? {
        if (username.isEmpty() && password.isNullOrEmpty()) return null
        return Credentials.basic(username, password.orEmpty(), StandardCharsets.UTF_8)
    }

    private class PrivateOnlyDns(private val delegate: Dns) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val resolved = delegate.lookup(hostname)
            if (resolved.isEmpty() || resolved.any { !WebDavUrlPolicy.isPrivateOrTailscaleAddress(it) }) {
                throw WebDavException(null, "HTTP 仅允许连接局域网或 Tailscale 私网地址，公网地址请使用 HTTPS")
            }
            return resolved
        }
    }

    companion object {
        private const val MAX_REDIRECT_HOPS = 3
        internal const val MAX_PROPFIND_XML_BYTES = 4L * 1024 * 1024
        private val REDIRECT_CODES = setOf(301, 302, 307, 308)
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
        private val ZIP_MEDIA_TYPE = "application/zip".toMediaType()

        private const val PROPFIND_EXISTS_XML =
            """<?xml version="1.0" encoding="utf-8"?><D:propfind xmlns:D="DAV:"><D:prop><D:resourcetype/></D:prop></D:propfind>"""

        private const val PROPFIND_LIST_XML =
            """<?xml version="1.0" encoding="utf-8"?><D:propfind xmlns:D="DAV:"><D:prop><D:getcontentlength/><D:getlastmodified/><D:resourcetype/><D:displayname/></D:prop></D:propfind>"""

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .build()

        internal fun shouldCleanupRemoteAfterUploadError(error: Throwable): Boolean = when (error) {
            is WebDavException -> when {
                error.httpCode != null -> error.httpCode in 500..599
                error.cause is UnknownHostException ||
                    error.cause is ConnectException ||
                    error.cause is SSLException -> false
                else -> true
            }
            is UnknownHostException, is ConnectException, is SSLException -> false
            else -> true
        }

        internal fun mapHttpFailure(code: Int, host: String, actionPrefix: String): WebDavException {
            val isNutstore = host.equals("dav.jianguoyun.com", ignoreCase = true)
            val detail = when (code) {
                401 -> if (isNutstore) {
                    "鉴权失败（401），坚果云请使用安全设置中的第三方应用密码"
                } else {
                    "鉴权失败（401），请检查用户名和密码"
                }
                403 -> if (isNutstore) {
                    "访问被拒绝（403），可能无目录权限或触发坚果云频率限制"
                } else {
                    "访问被拒绝（403），请检查账号目录权限"
                }
                404 -> "远端路径不存在（404），请检查服务器地址和目录"
                405 -> "服务器不支持该 WebDAV 方法（405），请检查服务端或反代配置"
                409 -> "远端路径冲突（409），上级目录可能尚未创建"
                413 -> "备份文件超过服务器上传大小限制（413）"
                423 -> "远端文件正被锁定（423），请稍后重试"
                429, 503 -> if (isNutstore) {
                    "服务限流或暂不可用（$code），请稍后再试"
                } else {
                    "服务器繁忙或暂不可用（$code），请稍后再试"
                }
                507 -> "远端存储空间不足（507）"
                in 500..599 -> "服务器内部错误（HTTP $code），请稍后再试"
                else -> "$actionPrefix（HTTP $code）"
            }
            return WebDavException(code, detail)
        }

        internal fun mapTransportFailure(error: Exception): WebDavException {
            val detail = when (error) {
                is UnknownHostException -> "无法解析服务器域名，请检查网络或服务器地址"
                is SocketTimeoutException -> "连接或传输超时，请检查网络与服务器状态"
                is ConnectException -> "无法连接到服务器，请检查端口、服务或 Tailscale 连接"
                is SSLException -> "HTTPS 证书校验失败或 TLS 握手失败"
                else -> "网络请求失败：${error.message ?: error.javaClass.simpleName}"
            }
            return WebDavException(null, detail, error)
        }
    }
}

internal object WebDavXmlParser {
    fun parsePropfindFiles(xml: String, collectionEncodedPath: String): List<WebDavRemoteFile> {
        val trimmed = xml.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.contains("<!DOCTYPE", ignoreCase = true) || trimmed.contains("<!ENTITY", ignoreCase = true)) {
            throw WebDavException(null, "远端返回了不安全的 XML 响应")
        }

        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val doc = try {
            factory.newDocumentBuilder().parse(ByteArrayInputStream(trimmed.toByteArray(Charsets.UTF_8)))
        } catch (error: Exception) {
            throw WebDavException(null, "无法解析远端目录列表 XML", error)
        }

        val normalizedCollectionPath = normalizeComparePath(collectionEncodedPath)
        val responses = mutableListOf<Element>()
        collectElementsByLocalName(doc.documentElement, "response", responses)

        val result = LinkedHashMap<String, WebDavRemoteFile>()
        for (responseEl in responses) {
            val hrefRaw = firstDescendantText(responseEl, "href")?.trim().orEmpty()
            if (hrefRaw.isEmpty()) continue
            val isCollection = hasCollectionResourceType(responseEl) || hrefRaw.endsWith("/")
            if (isCollection) continue

            val hrefPath = extractPathFromHref(hrefRaw)
            if (normalizeComparePath(hrefPath) == normalizedCollectionPath) continue

            val rawLeaf = hrefPath.trimEnd('/').substringAfterLast('/')
            val decodedLeaf = decodeLeafName(rawLeaf)
            val displayName = firstDescendantText(responseEl, "displayname")?.trim()
            val candidateName = when {
                decodedLeaf.isNotBlank() && WebDavUrlPolicy.isSafeFileName(decodedLeaf) -> decodedLeaf
                !displayName.isNullOrBlank() && WebDavUrlPolicy.isSafeFileName(displayName) -> displayName
                else -> continue
            }
            if (!candidateName.endsWith(".zip", ignoreCase = true)) continue

            val sizeBytes = firstDescendantText(responseEl, "getcontentlength")?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val lastModifiedMs = parseWebDavDate(firstDescendantText(responseEl, "getlastmodified")?.trim())
            result[candidateName] = WebDavRemoteFile(
                fileName = candidateName,
                sizeBytes = sizeBytes,
                lastModifiedMs = lastModifiedMs,
            )
        }

        return result.values.sortedWith(
            compareByDescending<WebDavRemoteFile> { it.lastModifiedMs }
                .thenByDescending { it.fileName },
        )
    }

    private fun hasCollectionResourceType(responseEl: Element): Boolean {
        val resourceTypes = mutableListOf<Element>()
        collectElementsByLocalName(responseEl, "resourcetype", resourceTypes)
        for (rt in resourceTypes) {
            val collections = mutableListOf<Element>()
            collectElementsByLocalName(rt, "collection", collections)
            if (collections.isNotEmpty()) return true
        }
        return false
    }

    private fun collectElementsByLocalName(node: Node?, targetLocalName: String, out: MutableList<Element>) {
        if (node == null) return
        if (node is Element) {
            val local = (node.localName ?: node.nodeName.substringAfter(':')).lowercase(Locale.ROOT)
            if (local == targetLocalName) {
                out.add(node)
            }
        }
        val children = node.childNodes
        for (i in 0 until children.length) {
            collectElementsByLocalName(children.item(i), targetLocalName, out)
        }
    }

    private fun firstDescendantText(parent: Element, targetLocalName: String): String? {
        val found = mutableListOf<Element>()
        collectElementsByLocalName(parent, targetLocalName, found)
        return found.firstOrNull()?.textContent
    }

    private fun extractPathFromHref(href: String): String {
        val parsed = runCatching { URI(href) }.getOrNull()
        val rawPath = parsed?.rawPath?.takeIf { it.isNotEmpty() } ?: href.substringBefore('?').substringBefore('#')
        return rawPath
    }

    private fun normalizeComparePath(path: String): String {
        val decoded = decodeLeafName(path)
        return decoded.trim('/').lowercase(Locale.ROOT)
    }

    private fun decodeLeafName(raw: String): String =
        runCatching { URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8.name()) }
            .getOrDefault(raw)

    internal fun parseWebDavDate(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching { ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
            .recoverCatching { Instant.parse(raw).toEpochMilli() }
            .recoverCatching { ZonedDateTime.parse(raw, DateTimeFormatter.ISO_DATE_TIME).toInstant().toEpochMilli() }
            .getOrDefault(0L)
    }
}

internal object WebDavDigestAuth {
    private val PARAM_REGEX = Regex("""([a-zA-Z0-9_-]+)\s*=\s*(?:"([^"]*)"|([^\s,]*))""")
    private val random = SecureRandom()

    fun buildAuthorizationHeader(
        challengeHeader: String,
        method: String,
        uriPath: String,
        username: String,
        password: String,
    ): String? {
        val trimmed = challengeHeader.trim()
        if (!trimmed.startsWith("Digest ", ignoreCase = true)) return null
        val params = LinkedHashMap<String, String>()
        for (match in PARAM_REGEX.findAll(trimmed.substring(7))) {
            val key = match.groupValues[1].lowercase(Locale.ROOT)
            val value = match.groupValues[2].ifEmpty { match.groupValues[3] }
            params[key] = value
        }
        val realm = params["realm"] ?: return null
        val nonce = params["nonce"] ?: return null
        val rawAlg = params["algorithm"]?.uppercase(Locale.ROOT) ?: "MD5"
        val hashAlg = when {
            rawAlg.startsWith("SHA-256") -> "SHA-256"
            rawAlg.startsWith("MD5") -> "MD5"
            else -> return null
        }
        val qopOptions = params["qop"]?.split(',')?.map { it.trim().lowercase(Locale.ROOT) }.orEmpty()
        val useAuthQop = "auth" in qopOptions

        val ha1Base = hashHex(hashAlg, "$username:$realm:$password")
        val cnonceBytes = ByteArray(8).also { random.nextBytes(it) }
        val cnonce = cnonceBytes.joinToString("") { "%02x".format(it) }
        val nc = "00000001"
        val ha1 = if (rawAlg.endsWith("-SESS")) {
            hashHex(hashAlg, "$ha1Base:$nonce:$cnonce")
        } else {
            ha1Base
        }
        val ha2 = hashHex(hashAlg, "$method:$uriPath")
        val response = if (useAuthQop) {
            hashHex(hashAlg, "$ha1:$nonce:$nc:$cnonce:auth:$ha2")
        } else {
            hashHex(hashAlg, "$ha1:$nonce:$ha2")
        }

        return buildString {
            append("Digest username=\"").append(escapeQuoted(username)).append('"')
            append(", realm=\"").append(escapeQuoted(realm)).append('"')
            append(", nonce=\"").append(escapeQuoted(nonce)).append('"')
            append(", uri=\"").append(escapeQuoted(uriPath)).append('"')
            append(", algorithm=").append(rawAlg)
            append(", response=\"").append(response).append('"')
            params["opaque"]?.takeIf { it.isNotEmpty() }?.let {
                append(", opaque=\"").append(escapeQuoted(it)).append('"')
            }
            if (useAuthQop) {
                append(", qop=auth, nc=").append(nc).append(", cnonce=\"").append(cnonce).append('"')
            }
        }
    }

    private fun hashHex(algorithm: String, input: String): String {
        val digest = MessageDigest.getInstance(algorithm).digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun escapeQuoted(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}
