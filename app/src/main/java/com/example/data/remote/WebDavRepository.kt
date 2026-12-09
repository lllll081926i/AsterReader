package com.example.data.remote

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

data class DavConnection(val id: String, val name: String, val address: String, val username: String, val allowHttp: Boolean)

class WebDavRepository internal constructor(private val context: Context,
    private val accounts: WebDavAccounts = WebDavAccounts(context), suppliedClient: WebDavClient? = null) {
    private val client by lazy { suppliedClient ?: WebDavClient() }
    private val adminMutex = Mutex()
    private val cacheMaintenanceMutex = Mutex()
    private class KeyGate {
        val mutex = Mutex()
        var users = 0
    }
    private val keyLocks = HashMap<String, KeyGate>()
    private val connectionGenerations = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private val globalCacheGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val directory get() = File(context.cacheDir, "webdav").apply { mkdirs() }
    private val entries = object : LinkedHashMap<String, DavEntry>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DavEntry>?) = size > 10000
    }
    private val _downloadProgress = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Pair<Long, Long>>>(emptyMap())
    val downloadProgress: kotlinx.coroutines.flow.StateFlow<Map<String, Pair<Long, Long>>> = _downloadProgress

    private fun connectionGen(id: String): Long =
        connectionGenerations.computeIfAbsent(id) { java.util.concurrent.atomic.AtomicLong(0L) }.get()

    private fun bumpConnectionGen(id: String) {
        connectionGenerations.computeIfAbsent(id) { java.util.concurrent.atomic.AtomicLong(0L) }.incrementAndGet()
    }

    private suspend inline fun <T> withKeyLock(key: String, block: () -> T): T {
        val gate = synchronized(keyLocks) {
            keyLocks.getOrPut(key) { KeyGate() }.also { it.users++ }
        }
        try {
            return gate.mutex.withLock { block() }
        } finally {
            synchronized(keyLocks) {
                if (--gate.users == 0) keyLocks.remove(key)
            }
        }
    }

    suspend fun connections(): List<DavConnection> = withContext(Dispatchers.IO) { accounts.read().map { it.summary() } }

    suspend fun save(id: String?, name: String, address: String, username: String, password: CharArray, allowHttp: Boolean, persist: Boolean, keepPassword: Boolean = false): DavConnection = withContext(Dispatchers.IO) {
        try {
            require(name.trim().length in 1..80 && username.length <= 512 && password.size <= 4096) { "请填写名称，账号或密码过长" }
            require(address.length <= 4096 && !username.contains(':')) { "地址过长或用户名包含不支持的冒号" }
            val old = id?.let { account(it) }
            val root = WebDavClient.root(address, allowHttp)
            require(!keepPassword || old == null || old.address == root.toString()) { "更换地址后请重新输入密码" }
            val candidate = DavAccount(old?.id ?: UUID.randomUUID().toString(), name.trim(), root.toString(), username,
                if (keepPassword && old != null) old.password else String(password), allowHttp)
            client.list(candidate, "")
            currentCoroutineContext().ensureActive()
            if (persist) {
                adminMutex.withLock {
                    accounts.save(candidate)
                    // 仅修改连接显示名称时不清空数百 MB 已下载缓存
                    val endpointChanged = old == null || old.address != candidate.address || old.username != candidate.username || old.allowHttp != candidate.allowHttp
                    if (endpointChanged) {
                        bumpConnectionGen(candidate.id)
                        directory.listFiles()?.filter { it.name.startsWith("${candidate.id}-") }?.forEach { it.delete() }
                        synchronized(entries) { entries.keys.removeAll { it.startsWith("${candidate.id}:") } }
                    }
                }
            }
            candidate.summary()
        } finally { password.fill('\u0000') }
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        adminMutex.withLock {
            bumpConnectionGen(id)
            accounts.remove(id)
            directory.listFiles()?.filter { it.name.startsWith("$id-") }?.forEach { it.delete() }
            synchronized(entries) { entries.keys.removeAll { it.startsWith("$id:") } }
        }
    }

    suspend fun list(id: String, path: String): List<DavEntry> = withContext(Dispatchers.IO) {
        val result = client.list(account(id), path).map { entry ->
            if (!entry.directory && entry.etag.isBlank() && entry.modifiedAt <= 0)
                entry.copy(revision = "refresh:${UUID.randomUUID()}") else entry
        }
        synchronized(entries) { result.forEach { entries[documentId(id, it.path)] = it } }
        result
    }

    internal suspend fun entry(documentId: String): DavEntry {
        synchronized(entries) { entries[documentId] }?.let { return it }
        val (id, path) = decodeId(documentId)
        if (path.isEmpty()) return DavEntry("", account(id).name, true, mime = DocumentsContract.Document.MIME_TYPE_DIR)
        // 优先用 PROPFIND Depth: 0 查询单文件元数据，避免冷启动拉取整个数千文件父目录；严禁吞掉取消异常。
        val single = try { client.stat(account(id), path) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        if (single != null) {
            val normalized = if (!single.directory && single.etag.isBlank() && single.modifiedAt <= 0)
                single.copy(revision = "refresh:${UUID.randomUUID()}") else single
            synchronized(entries) { entries[documentId] = normalized }
            return normalized
        }
        val parent = path.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        return list(id, parent).firstOrNull { it.path.trimEnd('/') == path.trimEnd('/') } ?: error("远程文件不存在，请刷新目录")
    }

    internal suspend fun open(documentId: String): File = withCachedFile(documentId) { it }

    /**
     * 尝试对远程 CBZ/ZIP 建立 HTTP Range 随机读取通道（零整本下载秒开流式翻页）。
     * 绑定连接世代号：连接被移除或改端点后通道立即失效，绝不继续发送旧凭据。
     */
    internal suspend fun openRangeChannel(documentId: String): java.nio.channels.SeekableByteChannel? = withContext(Dispatchers.IO) {
        val (id, _) = decodeId(documentId)
        val gen = connectionGen(id)
        val connection = account(id)
        val entry = try { entry(documentId) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { return@withContext null }
        if (entry.directory || entry.size < MIN_STREAMING_BYTES) return@withContext null
        // 已有完整本地缓存时直接走本地磁盘文件，零网络请求
        val target = cacheFile(id, entry)
        if (target.isFile && target.length() == entry.size) return@withContext null
        // 试探首 16 字节验证服务器是否支持 206 Partial Content
        val probe = try { client.downloadRange(connection, entry, 0, minOf(15L, entry.size - 1)) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { return@withContext null }
            ?: return@withContext null
        if (probe.isEmpty()) return@withContext null
        HttpRangeSeekableByteChannel(
            totalLength = entry.size,
            isStillValid = { connectionGen(id) == gen }
        ) { start, end ->
            check(connectionGen(id) == gen) { "WebDAV 连接已变更或移除" }
            client.downloadRange(connection, entry, start, end) ?: throw java.io.IOException("服务器中断了分块读取")
        }
    }

    internal suspend fun openDescriptor(documentId: String): android.os.ParcelFileDescriptor = withCachedFile(documentId) {
        android.os.ParcelFileDescriptor.open(it, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** 按文件 key 引用计数分段加锁 + 世代号一致性校验：下载不阻塞其他文件，删连接/清缓存不落脏文件。 */
    private suspend fun <T> withCachedFile(documentId: String, consume: (File) -> T): T = withContext(Dispatchers.IO) {
        val (id, path) = decodeId(documentId)
        withKeyLock("$id:$path") {
            val connGen = connectionGen(id)
            val cacheGen = globalCacheGeneration.get()
            val connection = account(id)
            val entry = try { entry(documentId) } catch (failure: java.io.IOException) {
                val cached = directory.listFiles()?.filter { it.isFile && it.name.startsWith(cachePrefix(id, path)) && !it.name.endsWith(".part") && it.length() > 0 }
                    ?.maxByOrNull { it.lastModified() }
                if (cached != null) { cached.setLastModified(System.currentTimeMillis()); return@withKeyLock consume(cached) }
                throw failure
            }
            require(!entry.directory) { "目录不能作为文件读取" }
            val target = cacheFile(id, entry)
            if (target.isFile && target.length() > 0 && (entry.size < 0 || target.length() == entry.size)) {
                target.setLastModified(System.currentTimeMillis()); return@withKeyLock consume(target)
            }
            val temp = File(directory, "${target.name}.part")
            var succeeded = false
            var keepForResume = false
            try {
                client.download(connection, entry, temp) { done, total ->
                    _downloadProgress.value = _downloadProgress.value + (documentId to (done to total))
                }
                currentCoroutineContext().ensureActive()
                adminMutex.withLock {
                    check(connectionGen(id) == connGen && globalCacheGeneration.get() == cacheGen) { "连接或缓存已重置，请重试" }
                    check(temp.isFile) { "缓存临时文件已被清理，请重试" }
                    check(!target.exists() || target.delete()) { "损坏缓存无法替换" }
                    check(temp.renameTo(target)) { "缓存写入失败，请检查可用空间" }
                    succeeded = true
                }
                cacheMaintenanceMutex.withLock { prune(target) }
                consume(target)
            } catch (failure: Throwable) {
                val resumableError = failure is java.io.IOException || failure is kotlinx.coroutines.CancellationException
                keepForResume = resumableError && entry.etag.isNotBlank() && !entry.etag.startsWith("W/") &&
                    entry.size >= MIN_STREAMING_BYTES && temp.length() in 1 until entry.size &&
                    connectionGen(id) == connGen && globalCacheGeneration.get() == cacheGen
                throw failure
            } finally {
                _downloadProgress.value = _downloadProgress.value - documentId
                if (!succeeded && !keepForResume) temp.delete()
            }
        }
    }

    suspend fun cached(id: String, entry: DavEntry): Boolean = withContext(Dispatchers.IO) { cacheFile(id, entry).isFile }

    /** 批量 O(1) 检测目录已缓存路径，单次 directory.list() 消除 N 次协程与 N 次磁盘 stat。 */
    suspend fun cachedPaths(id: String, items: List<DavEntry>): Set<String> = withContext(Dispatchers.IO) {
        val existingNames = directory.list()?.toHashSet() ?: return@withContext emptySet()
        if (existingNames.isEmpty()) return@withContext emptySet()
        val result = HashSet<String>()
        for (item in items) {
            if (!item.directory && cacheFileName(id, item) in existingNames) {
                result.add(item.path)
            }
        }
        result
    }

    suspend fun cacheSizeBytes(): Long = withContext(Dispatchers.IO) {
        directory.listFiles()?.filter(File::isFile)?.sumOf(File::length) ?: 0L
    }

    suspend fun clearCache(): Long = withContext(Dispatchers.IO) { adminMutex.withLock {
        globalCacheGeneration.incrementAndGet()
        directory.listFiles()?.sumOf { file -> val size = file.length(); if (file.delete()) size else 0L } ?: 0L
    } }

    private fun prune(keep: File) {
        val now = System.currentTimeMillis()
        val files = directory.listFiles()?.filter { it.isFile && it != keep }.orEmpty().sortedBy { it.lastModified() }
        var total = keep.length() + files.sumOf { it.length() }
        files.forEach { file ->
            val stalePart = file.name.endsWith(".part") && (now - file.lastModified() > 24L * 3_600_000L)
            if (stalePart || (!file.name.endsWith(".part") && total > CACHE_BYTES)) {
                val size = file.length()
                if (file.delete()) total -= size
            }
        }
    }

    private fun cacheFile(id: String, entry: DavEntry): File = File(directory, cacheFileName(id, entry))

    private fun cacheFileName(id: String, entry: DavEntry): String {
        val revision = "${entry.path}:${entry.revision}:${entry.size}:${entry.modifiedAt}"
        val digest = sha256Hex(revision)
        return cachePrefix(id, entry.path) + digest
    }

    private fun cachePrefix(id: String, path: String): String = "$id-${sha256Hex(path)}-"

    private fun sha256Hex(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX[v ushr 4]
            chars[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(chars)
    }

    private fun account(id: String): DavAccount = accounts.read().firstOrNull { it.id == id } ?: error("WebDAV 连接已移除，请重新添加")
    private fun DavAccount.summary() = DavConnection(id, name, address, username, allowHttp)

    companion object {
        private val HEX = "0123456789abcdef".toCharArray()
        private const val CACHE_BYTES = 768L * 1024 * 1024
        private const val MIN_STREAMING_BYTES = 2L * 1024 * 1024
        const val AUTHORITY = "com.asterreader.app.webdav.documents"
        @Volatile private var instance: WebDavRepository? = null
        fun get(context: Context): WebDavRepository = instance ?: synchronized(this) {
            instance ?: WebDavRepository(context.applicationContext).also { instance = it }
        }
        fun isRemote(uri: Uri) = uri.scheme == "content" && uri.authority == AUTHORITY
        fun documentId(id: String, path: String): String {
            require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)) { "连接 ID 无效" }
            validatePath(path)
            return "$id:${Base64.getUrlEncoder().withoutPadding().encodeToString(path.toByteArray())}"
        }
        fun decodeId(documentId: String): Pair<String, String> {
            require(documentId.length <= 16384) { "路径过长" }
            val sep = documentId.indexOf(':')
            require(sep > 0) { "连接 ID 无效" }
            val id = documentId.substring(0, sep)
            require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)) { "连接 ID 无效" }
            val path = try { String(Base64.getUrlDecoder().decode(documentId.substring(sep + 1)), Charsets.UTF_8) } catch (_: IllegalArgumentException) { error("路径编码无效") }
            validatePath(path)
            return id to path
        }
        private fun validatePath(path: String) {
            require(path.length <= 8192 && !path.startsWith('/') && !path.contains('?') && !path.contains('#')) { "路径无效" }
            path.split('/').forEach { segment ->
                val decoded = try { java.net.URI("/$segment").path.removePrefix("/") } catch (_: java.net.URISyntaxException) { error("路径编码无效") }
                require(decoded != "." && decoded != ".." && !decoded.contains('/') && !decoded.contains('\\') && !decoded.contains('\u0000')) { "路径不能越过授权目录" }
            }
        }
        fun treeUri(id: String, path: String = ""): Uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, documentId(id, path))
        fun documentUri(id: String, path: String): Uri = DocumentsContract.buildDocumentUri(AUTHORITY, documentId(id, path))
    }
}
