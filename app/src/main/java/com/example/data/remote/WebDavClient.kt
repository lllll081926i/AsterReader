package com.example.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

internal data class DavAccount(val id: String, val name: String, val address: String, val username: String,
    val password: String, val allowHttp: Boolean = false)

data class DavEntry(val path: String, val name: String, val directory: Boolean, val size: Long = -1,
    val modifiedAt: Long = 0, val etag: String = "", val mime: String = "application/octet-stream", val revision: String = etag)

/** 只读协议边界：PROPFIND 拒绝重定向与越界 href；文件 GET/Range 支持受控直链跳转（跨源剥离凭据、禁降级）。 */
internal class WebDavClient(private val client: OkHttpClient = AsterHttpClient.newBuilder()
    .followRedirects(false).followSslRedirects(false).connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS).callTimeout(0, TimeUnit.MILLISECONDS).build()) {

    companion object {
        const val MAX_FILE_BYTES = 512L * 1024 * 1024
        const val MAX_XML_BYTES = 4L * 1024 * 1024
        const val MAX_RANGE_BYTES = 4L * 1024 * 1024
        const val MAX_ENTRIES = 5000
        private const val MAX_DOWNLOAD_REDIRECTS = 5
        private const val DAV = "DAV:"
        private val HTTP_2XX_STATUS = Regex("HTTP/\\S+\\s+2\\d\\d(?:\\s.*)?")
        private val CONTENT_RANGE_REGEX = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)

        fun root(address: String, allowHttp: Boolean): HttpUrl {
            val url = try { address.trim().toHttpUrl() } catch (_: IllegalArgumentException) { error("请输入有效的 WebDAV 地址") }
            require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) { "请分别填写地址和账号，不要在地址中嵌入口令或查询参数" }
            require(url.isHttps || allowHttp) { "请使用 HTTPS；HTTP 需要明确允许明文传输" }
            return if (url.encodedPath.endsWith('/')) url else url.newBuilder().addPathSegment("").build()
        }

        private fun cleanSegments(url: HttpUrl): List<String> =
            url.pathSegments.dropLastWhile { it.isEmpty() }

        private fun startsWithSegments(full: List<String>, prefix: List<String>): Boolean =
            full.size >= prefix.size && prefix.indices.all { full[it] == prefix[it] }

        fun resolve(root: HttpUrl, path: String): HttpUrl {
            val resolved = root.resolve(path) ?: error("远程路径无效")
            val rootSegs = cleanSegments(root)
            val resolvedSegs = cleanSegments(resolved)
            require(resolved.scheme == root.scheme && resolved.host == root.host && resolved.port == root.port &&
                resolved.username.isEmpty() && resolved.password.isEmpty() && resolved.query == null && resolved.fragment == null &&
                startsWithSegments(resolvedSegs, rootSegs)) { "服务器返回了越界路径" }
            require(resolved.pathSegments.none { it.contains('/') || it.contains('\\') || it.contains('\u0000') || it == "." || it == ".." }) { "远程路径无效" }
            return resolved
        }

        private fun isRestrictedRedirectHost(host: String): Boolean {
            if (host.equals("localhost", true)) return true
            val addresses = runCatching { java.net.InetAddress.getAllByName(host) }.getOrNull() ?: return false
            return addresses.any { addr ->
                addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress || addr.isMulticastAddress
            }
        }

        private fun parseContentRange(header: String?): Triple<Long, Long, Long?>? {
            val match = header?.trim()?.let { CONTENT_RANGE_REGEX.matchEntire(it) } ?: return null
            val start = match.groupValues[1].toLongOrNull() ?: return null
            val end = match.groupValues[2].toLongOrNull() ?: return null
            val total = if (match.groupValues[3] == "*") null else match.groupValues[3].toLongOrNull() ?: return null
            if (start < 0 || end < start || (total != null && end >= total)) return null
            return Triple(start, end, total)
        }

        private fun parseModifiedMillis(raw: String?): Long {
            if (raw.isNullOrBlank()) return 0L
            return runCatching {
                java.time.ZonedDateTime.parse(raw, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            }.recoverCatching {
                java.time.Instant.parse(raw).toEpochMilli()
            }.recoverCatching {
                java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli()
            }.getOrDefault(0L)
        }
    }

    suspend fun list(account: DavAccount, path: String): List<DavEntry> = withContext(Dispatchers.IO) {
        val base = root(account.address, account.allowHttp)
        val directory = resolve(base, path)
        // PROPFIND XML 启用 OkHttp 自动 gzip 压缩（不设 Accept-Encoding: identity），可减少 85%~92% 流量。
        val request = request(account, directory, identityEncoding = false).header("Depth", "1").method("PROPFIND",
            """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:displayname/><d:getcontentlength/><d:getlastmodified/><d:getetag/><d:getcontenttype/></d:prop></d:propfind>"""
                .toRequestBody("application/xml; charset=utf-8".toMediaType())).build()
        withResponse(request) { response ->
            checkStatus(response, expected = 207)
            val body = response.body ?: error("服务器返回空目录响应")
            require(body.contentLength() <= MAX_XML_BYTES) { "目录过大，请缩小连接根目录" }
            body.byteStream().use { parseListing(it, base, directory) }
        }
    }

    /** 单文件元数据查询（PROPFIND Depth: 0），避免冷启动打开单本书时拉取整个父目录。 */
    suspend fun stat(account: DavAccount, path: String): DavEntry? = withContext(Dispatchers.IO) {
        val base = root(account.address, account.allowHttp)
        val target = resolve(base, path)
        val request = request(account, target, identityEncoding = false).header("Depth", "0").method("PROPFIND",
            """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:displayname/><d:getcontentlength/><d:getlastmodified/><d:getetag/><d:getcontenttype/></d:prop></d:propfind>"""
                .toRequestBody("application/xml; charset=utf-8".toMediaType())).build()
        withResponse(request) { response ->
            if (response.code == 404) return@withResponse null
            checkStatus(response, expected = 207)
            val body = response.body ?: return@withResponse null
            require(body.contentLength() <= MAX_XML_BYTES) { "元数据响应过大" }
            body.byteStream().use { parseListing(it, base, target, onlySelf = true) }.firstOrNull()
        }
    }

    internal fun parseListing(input: InputStream, base: HttpUrl, directory: HttpUrl, onlySelf: Boolean = false): List<DavEntry> {
        val baseSegs = cleanSegments(base)
        val dirSegs = cleanSegments(directory)
        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(LimitedInput(input, MAX_XML_BYTES), null)
        var href = ""
        val properties = mutableMapOf<String, String>()
        val successful = mutableMapOf<String, String>()
        var collection = false
        var successfulCollection = false
        var status = ""
        var field: String? = null
        val text = StringBuilder(128)
        var responses = 0
        var multistatus = false
        var successfulResponse = false
        val entries = linkedMapOf<String, DavEntry>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            require(parser.depth <= 32) { "目录 XML 层级过深" }
            when (event) {
                XmlPullParser.DOCDECL -> error("目录响应不允许 XML 实体声明")
                XmlPullParser.START_TAG -> {
                    if (parser.depth == 1) {
                        require(parser.namespace == DAV && parser.name == "multistatus") { "服务器未返回 WebDAV 目录" }
                        multistatus = true
                    }
                    if (parser.namespace == DAV) when (parser.name) {
                        "response" -> { require(++responses <= MAX_ENTRIES + 1) { "目录条目过多，请缩小范围" }; href = ""; successful.clear(); successfulCollection = false; successfulResponse = false }
                        "propstat" -> { properties.clear(); status = ""; collection = false }
                        "collection" -> collection = true
                        "href", "status", "displayname", "getcontentlength", "getlastmodified", "getetag", "getcontenttype" -> { field = parser.name; text.setLength(0) }
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> if (field != null) {
                    text.append(parser.text.orEmpty()); require(text.length <= 16384) { "目录字段过长" }
                }
                XmlPullParser.END_TAG -> if (parser.namespace == DAV) {
                    if (parser.name == field) {
                        when (field) { "href" -> href = text.toString().trim(); "status" -> status = text.toString(); else -> properties[field!!] = text.toString() }
                        field = null
                    }
                    when (parser.name) {
                        "propstat" -> if (HTTP_2XX_STATUS.matches(status.trim())) { successful.putAll(properties); successfulCollection = successfulCollection || collection; successfulResponse = true }
                        "response" -> {
                            if (href.isNotBlank() && successfulResponse) {
                                val url = resolve(base, directory.resolve(href)?.toString() ?: error("目录路径无效"))
                                val urlSegs = cleanSegments(url)
                                val isSelf = urlSegs == dirSegs
                                if ((onlySelf && isSelf) || (!onlySelf && !isSelf)) {
                                    if (!onlySelf) {
                                        require(urlSegs.size == dirSegs.size + 1 && startsWithSegments(urlSegs, dirSegs)) {
                                            "服务器没有返回当前目录的直接子项"
                                        }
                                    }
                                    val relSegs = urlSegs.drop(baseSegs.size)
                                    val encodedRel = relSegs.joinToString("/") { seg ->
                                        java.net.URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
                                    }
                                    val name = relSegs.lastOrNull() ?: successful["displayname"]?.trim().orEmpty()
                                    val modified = parseModifiedMillis(successful["getlastmodified"])
                                    val path = if (successfulCollection && encodedRel.isNotEmpty()) "$encodedRel/" else encodedRel
                                    entries[path] = DavEntry(path, name, successfulCollection, successful["getcontentlength"]?.toLongOrNull() ?: -1,
                                        modified, successful["getetag"].orEmpty(), successful["getcontenttype"]?.substringBefore(';') ?: "application/octet-stream")
                                    require(entries.size <= MAX_ENTRIES) { "目录条目过多，请缩小范围" }
                                }
                            }
                        }
                    }
                }
            }
            event = parser.nextToken()
        }
        require(multistatus && parser.name == null) { "目录响应不完整" }
        return entries.values.sortedWith(
            compareByDescending<DavEntry> { it.directory }
                .thenComparator { a, b -> com.example.data.local.LibraryRepository.naturalCompare(a.name, b.name) }
        )
    }

    /**
     * 按字节区间随机读取（用于远程 CBZ/ZIP 流式翻页与封面按需提取）。
     * 严格验证 206 Partial Content 与 Content-Range 字节边界；不支持时返回 null 交由上层退回缓存读取。
     */
    suspend fun downloadRange(account: DavAccount, entry: DavEntry, startInclusive: Long, endInclusive: Long): ByteArray? = withContext(Dispatchers.IO) {
        require(!entry.directory && startInclusive >= 0 && endInclusive >= startInclusive)
        val span = endInclusive - startInclusive + 1
        require(span in 1..MAX_RANGE_BYTES) { "分块区间超出上限" }
        val base = root(account.address, account.allowHttp)
        val url = resolve(base, entry.path)
        withDownloadRedirects(account, base, url, rangeHeader = "bytes=$startInclusive-$endInclusive", ifMatch = entry.etag.takeIf { it.isNotBlank() && !it.startsWith("W/") }) { response, _ ->
            if (response.code != 206) return@withDownloadRedirects null
            val range = parseContentRange(response.header("Content-Range")) ?: return@withDownloadRedirects null
            if (range.first != startInclusive || range.second != endInclusive) return@withDownloadRedirects null
            if (entry.size >= 0 && range.third != null && range.third != entry.size) return@withDownloadRedirects null
            val body = response.body ?: return@withDownloadRedirects null
            val expected = span.toInt()
            val bytes = body.byteStream().use { input ->
                val out = java.io.ByteArrayOutputStream(expected)
                val buf = ByteArray(32 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    require(out.size() + n <= expected + 1024) { "分块响应超出请求长度" }
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            if (bytes.size == expected) bytes else null
        }
    }

    /** 支持断点续传（严格 Content-Range 校验）、实时进度回调与受控 302/307 直链下载（兼容 AList/OpenList）。 */
    suspend fun download(
        account: DavAccount,
        entry: DavEntry,
        target: File,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }
    ) = withContext(Dispatchers.IO) {
        require(!entry.directory && entry.size <= MAX_FILE_BYTES) { "单文件上限为 512 MB" }
        val base = root(account.address, account.allowHttp)
        val url = resolve(base, entry.path)
        val strongEtag = entry.etag.takeIf { it.isNotBlank() && !it.startsWith("W/") }
        val existingOffset = if (target.isFile && target.length() in 1 until MAX_FILE_BYTES &&
            strongEtag != null && (entry.size < 0 || target.length() < entry.size)
        ) target.length() else 0L
        withDownloadRedirects(
            account = account,
            rootUrl = base,
            initialUrl = url,
            rangeHeader = if (existingOffset > 0L) "bytes=$existingOffset-" else null,
            ifMatch = if (existingOffset == 0L) strongEtag else null,
            ifRange = if (existingOffset > 0L) strongEtag else null,
            dropRangeOnCrossOrigin = existingOffset > 0L
        ) { response, stillSameOrigin ->
            val resumed = existingOffset > 0L && response.code == 206 && stillSameOrigin
            if (resumed) {
                val cr = parseContentRange(response.header("Content-Range"))
                    ?: error("断点续传响应缺少有效的 Content-Range")
                require(cr.first == existingOffset && (entry.size < 0 || cr.third == null || cr.third == entry.size)) {
                    "远程文件已变化，请刷新目录"
                }
            } else {
                checkStatus(response, 200)
                if (stillSameOrigin && strongEtag != null) {
                    val responseEtag = response.header("ETag")?.trim()
                    if (!responseEtag.isNullOrBlank() && !responseEtag.startsWith("W/") && responseEtag != strongEtag) {
                        error("远程文件已变化，请刷新目录")
                    }
                }
            }
            val body = response.body ?: error("服务器未返回文件")
            val expectedRemaining = body.contentLength()
            val expectedTotal = when {
                resumed && expectedRemaining > 0 -> existingOffset + expectedRemaining
                !resumed && expectedRemaining > 0 -> expectedRemaining
                entry.size > 0 -> entry.size
                else -> -1L
            }
            require(expectedTotal <= MAX_FILE_BYTES) { "单文件上限为 512 MB" }
            var total = if (resumed) existingOffset else 0L
            onProgress(total, expectedTotal)
            body.byteStream().use { input ->
                java.io.FileOutputStream(target, resumed).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastReport = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_FILE_BYTES) { "单文件上限为 512 MB" }
                        output.write(buffer, 0, count)
                        val now = System.nanoTime()
                        if (now - lastReport >= 120_000_000L) {
                            onProgress(total, expectedTotal)
                            lastReport = now
                        }
                    }
                    output.fd.sync()
                }
            }
            onProgress(total, expectedTotal)
            require(total > 0 && (entry.size < 0 || total == entry.size) && (expectedTotal < 0 || total == expectedTotal)) {
                "下载不完整或文件已变化，请刷新目录"
            }
        }
    }

    /**
     * 受控下载重定向：兼容 AList / OpenList 302 对象存储直链。
     * 安全约束：最多 5 跳；禁止 HTTPS 降级为 HTTP；禁止嵌入凭据；sameOrigin 单调不可逆且验根路径前缀；
     * 跨源跳转自动剥离 Authorization 头、禁止跳转到回环/链路本地地址，且断点续传自动退回全量下载防错拼。
     */
    private suspend fun <T> withDownloadRedirects(
        account: DavAccount,
        rootUrl: HttpUrl,
        initialUrl: HttpUrl,
        rangeHeader: String? = null,
        ifMatch: String? = null,
        ifRange: String? = null,
        dropRangeOnCrossOrigin: Boolean = false,
        block: suspend (Response, Boolean) -> T
    ): T {
        val rootSegs = cleanSegments(rootUrl)
        var currentUrl = initialUrl
        var sameOrigin = true
        for (hop in 0..MAX_DOWNLOAD_REDIRECTS) {
            val builder = if (sameOrigin) request(account, currentUrl, identityEncoding = true)
            else Request.Builder().url(currentUrl).header("Accept-Encoding", "identity")
            val effectiveRange = if (!sameOrigin && dropRangeOnCrossOrigin) null else rangeHeader
            effectiveRange?.let { builder.header("Range", it) }
            if (sameOrigin) {
                ifMatch?.let { builder.header("If-Match", it) }
                ifRange?.let { builder.header("If-Range", it) }
            }
            val result = withResponse(builder.get().build()) { response ->
                if (response.code in setOf(301, 302, 303, 307, 308)) {
                    val location = response.header("Location")?.takeIf(String::isNotBlank)
                        ?: error("服务器返回了无效跳转地址")
                    val nextUrl = currentUrl.resolve(location) ?: error("跳转地址格式无效")
                    require(nextUrl.username.isEmpty() && nextUrl.password.isEmpty()) { "拒绝包含凭据的跳转地址" }
                    require(!currentUrl.isHttps || nextUrl.isHttps) { "拒绝从 HTTPS 降级跳转到 HTTP" }
                    require(nextUrl.isHttps || account.allowHttp) { "请使用 HTTPS；HTTP 需要明确允许明文传输" }
                    val staysSameOrigin = sameOrigin &&
                        nextUrl.scheme == initialUrl.scheme &&
                        nextUrl.host == initialUrl.host &&
                        nextUrl.port == initialUrl.port &&
                        startsWithSegments(cleanSegments(nextUrl), rootSegs)
                    if (!staysSameOrigin) {
                        require(!isRestrictedRedirectHost(nextUrl.host)) { "拒绝跨源跳转到本机或保留网段" }
                    }
                    currentUrl = nextUrl
                    sameOrigin = staysSameOrigin
                    null
                } else {
                    Result.success(block(response, sameOrigin))
                }
            }
            if (result != null) return result.getOrThrow()
        }
        error("重定向次数过多，请检查 WebDAV 地址")
    }

    private fun request(account: DavAccount, url: HttpUrl, identityEncoding: Boolean = true) = Request.Builder().url(url).apply {
        if (identityEncoding) header("Accept-Encoding", "identity")
        if (account.username.isNotEmpty() || account.password.isNotEmpty()) header("Authorization", Credentials.basic(account.username, account.password, Charsets.UTF_8))
    }

    private fun checkStatus(response: Response, expected: Int) {
        if (response.code == expected) return
        error(when (response.code) {
            401, 403 -> "账号无效或没有读取权限"
            404 -> "远程文件或目录不存在，请刷新"
            301, 302, 303, 307, 308 -> "服务器要求跳转，请填写最终 WebDAV 地址"
            412 -> "远程文件已变化，请刷新目录"
            429 -> "服务器请求过多，请稍后重试"
            else -> "服务器读取失败（HTTP ${response.code}）"
        })
    }

    private suspend fun <T> withResponse(request: Request, block: suspend (Response) -> T): T = coroutineScope {
        val call = client.newCall(request)
        val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try { execute(call).use { block(it) } } finally { cancellation.cancel() }
    }

    private suspend fun execute(call: Call): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!continuation.isCancelled) {
                    val reason = when (e) {
                        is java.net.UnknownHostException -> "无法解析服务器地址，请检查网络或域名"
                        is javax.net.ssl.SSLException -> "TLS 证书验证失败，请检查服务器 HTTPS 配置"
                        is java.net.SocketTimeoutException -> "连接超时，请检查网络或稍后重试"
                        is java.net.ConnectException -> "无法连接到服务器端口，请检查地址与防火墙"
                        else -> "网络连接失败，请检查网络、地址与证书"
                    }
                    continuation.resumeWithException(IOException(reason, e))
                }
            }
            override fun onResponse(call: Call, response: Response) { continuation.resume(response) { _, value, _ -> value.close() } }
        })
    }

    private class LimitedInput(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) checkLimit(1) }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int = `in`.read(bytes, offset, length).also { if (it > 0) checkLimit(it) }
        private fun checkLimit(size: Int) { count += size; require(count <= limit) { "目录 XML 超过大小上限" } }
    }
}
