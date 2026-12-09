package com.example.data.local.vault

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Base64
import android.util.LruCache
import com.asterreader.core.vault.VaultCryptography as Crypto
import com.asterreader.core.vault.VaultPassword
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** 只在 IO 线程调用耗时操作。锁定通过会话代次立即撤销在途读取。 */
internal class FileVaultStore private constructor(
    context: Context, private val device: VaultDeviceKey, private val directorySync: (File) -> Unit
) {
    private val root = File(context.noBackupFilesDir, "file-vault-v2")
    private val slot = AtomicFile(File(root, "device.slot"))
    private val guard = Any()
    private val openGuard = Any()
    private val writes = Any()
    private val indexGuard = Any()
    @Volatile private var committedIndex: Set<String>? = null
    internal var directoryEnumerations = 0
        private set
    private var master: ByteArray? = null
    private val generation = AtomicLong()
    private val readers = mutableSetOf<Crypto.Reader>()
    private val mutableRecords = MutableStateFlow<Map<String, VaultRecord>>(emptyMap())
    val records = mutableRecords.asStateFlow()
    private val coverBytesCache = object : LruCache<String, ByteArray>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size.coerceAtLeast(1)
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: ByteArray, newValue: ByteArray?) {
            if (oldValue !== newValue) oldValue.fill(0)
        }
    }
    private val closeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "vault-close").apply { isDaemon = true }
    }
    @Volatile private var onLockListener: (() -> Unit)? = null
    @Volatile private var onCoverUpdatedListener: ((String) -> Unit)? = null
    private val coverRevisions = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    fun setOnLockListener(listener: () -> Unit) { onLockListener = listener }
    fun setOnCoverUpdatedListener(listener: (String) -> Unit) { onCoverUpdatedListener = listener }
    fun coverRevision(id: String): Long = coverRevisions[id]?.get() ?: 0L
    private fun notifyCoverUpdated(id: String) {
        coverRevisions.computeIfAbsent(id) { java.util.concurrent.atomic.AtomicLong(0L) }.incrementAndGet()
        onCoverUpdatedListener?.invoke(id)
    }
    val configured get() = slot.baseFile.exists() || File(root, "device.slot.bak").exists()
    val unlocked get() = synchronized(guard) { master != null }
    fun sessionToken(): Long = generation.get()
    fun isSessionValid(token: Long): Boolean = token == generation.get() && unlocked
    fun committedIds(): Set<String> = committedIndex ?: synchronized(indexGuard) {
        committedIndex ?: refreshCommittedIds()
    }
    private fun refreshCommittedIds(): Set<String> = synchronized(indexGuard) {
        val files = if (root.exists()) root.listFiles() ?: error("无法读取保险库目录") else emptyArray()
        directoryEnumerations++
        files.filter { it.name.endsWith(".vmeta") }.map { it.name.removeSuffix(".vmeta") }.toSet()
            .also { committedIndex = it }
    }
    fun sourceTag(uri: String) = device.sourceTag(uri)
    private fun readSlot(): ByteArray = slot.openRead().use { input ->
        require(input.channel.size() == 124L) { "设备密钥槽损坏" }
        ByteArray(124).also { DataInputStream(input).readFully(it) }
    }

    fun lock() {
        generation.incrementAndGet()
        val closing = synchronized(guard) {
            master?.fill(0); master = null
            mutableRecords.value = emptyMap()
            readers.toList().also { readers.clear() }
        }
        synchronized(coverBytesCache) { coverBytesCache.evictAll() }
        onLockListener?.invoke()
        if (closing.isNotEmpty()) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                closeExecutor.execute { closing.forEach { runCatching { it.close() } } }
            } else {
                closing.forEach { runCatching { it.close() } }
            }
        }
    }

    /** 按需解密受保护封面字节；锁库后受控缓存立即清零，不在 records 单例常驻几十 MB Base64。 */
    fun readCoverBytes(id: String): ByteArray? = session { key, active ->
        synchronized(coverBytesCache) {
            coverBytesCache.get(id)?.let { return@session it.copyOf() }
        }
        val coverFile = File(root, "$id.vcover")
        val decoded: ByteArray? = if (coverFile.isFile) {
            Crypto.Reader(coverFile, key, checkActive = active).use { reader ->
                require(reader.length <= 2L * 1024 * 1024)
                reader.stream().use { it.readBytes() }
            }
        } else {
            // 兼容旧版内联在 .vmeta 中的封面
            val inline = records.value[id]?.cover.orEmpty().ifBlank {
                val metaFile = File(root, "$id.vmeta")
                if (!metaFile.isFile) "" else {
                    val bytes = Crypto.Reader(metaFile, key, checkActive = active).use { it.stream().use(InputStream::readBytes) }
                    try { VaultRecord.decode(bytes).cover } finally { bytes.fill(0) }
                }
            }
            if (inline.isBlank()) null else Base64.decode(inline, Base64.NO_WRAP)
        }
        if (decoded != null && decoded.isNotEmpty()) {
            active()
            synchronized(coverBytesCache) {
                if (unlocked) coverBytesCache.put(id, decoded.copyOf())
            }
        }
        decoded
    }

    fun open(password: CharArray, create: Boolean, checkActive: () -> Unit = {}) = synchronized(openGuard) {
        val attempt = generation.get()
        check(root.isDirectory || root.mkdirs()) { "无法创建保险库目录" }
        refreshCommittedIds()
        val candidate: ByteArray
        if (create) {
            require(!configured && committedIds().isEmpty()) { "保险库已经存在，请解锁" }
            VaultPassword.validate(password)
            candidate = Crypto.randomKey()
            try {
                val wrapped = VaultPassword.wrap(candidate, password)
                try {
                    val protected = device.encrypt(wrapped, true)
                    device.sourceTag("initialize", true)
                    checkActive(); check(attempt == generation.get()) { "操作已撤销" }
                    atomic(slot, protected)
                    val verified = device.decrypt(readSlot())
                    try {
                        val recovered = VaultPassword.unwrap(verified, password)
                        try { require(MessageDigest.isEqual(candidate, recovered)) } finally { recovered.fill(0) }
                    } finally { verified.fill(0) }
                } finally { wrapped.fill(0) }
            } catch (failure: Throwable) { candidate.fill(0); throw failure }
        } else {
            reserveAttempt()
            val wrapped = device.decrypt(readSlot())
            candidate = try { VaultPassword.unwrap(wrapped, password) } finally { wrapped.fill(0) }
        }
        try {
            checkActive(); check(attempt == generation.get()) { "操作已撤销" }
            val loaded = linkedMapOf<String, VaultRecord>()
            for (id in committedIds()) {
                checkActive()
                val bytes = Crypto.Reader(File(root, "$id.vmeta"), candidate).use { reader ->
                    require(reader.length <= VaultRecord.MAX_METADATA)
                    reader.stream().use { it.readBytes() }
                }
                val raw = try { VaultRecord.decode(bytes) } finally { bytes.fill(0) }
                require(raw.book.id == id && File(root, raw.dataName).isFile) { "保险库目录损坏" }
                Crypto.Reader(File(root, raw.dataName), candidate).use { require(it.objectId.toString() + ".avd" == raw.dataName) }
                // 旧版内联封面自动迁出至独立 .vcover 加密文件，不再常驻内存 records
                val normalized = if (raw.cover.isNotBlank() && !File(root, "$id.vcover").isFile) {
                    val coverBytes = runCatching { Base64.decode(raw.cover, Base64.NO_WRAP) }.getOrNull()
                    if (coverBytes != null && coverBytes.isNotEmpty()) {
                        try { persistCover(id, coverBytes, candidate, checkActive) } finally { coverBytes.fill(0) }
                    }
                    raw.copy(cover = "")
                } else raw.copy(cover = "")
                loaded[id] = normalized
            }
            var minNoteId = 0
            loaded.values.forEach { rec -> rec.annotations.forEach { if (it.id < minNoteId) minNoteId = it.id } }
            noteSequence.set(minNoteId - 1)
            synchronized(guard) {
                checkActive(); check(attempt == generation.get()) { "操作已撤销" }
                master?.fill(0); master = candidate.copyOf()
                mutableRecords.value = loaded
            }
            resetAttempts()
        } finally { candidate.fill(0) }
    }

    fun changePassword(current: CharArray, next: CharArray) = session { key, active ->
        reserveAttempt()
        val original = device.decrypt(readSlot())
        try {
            val verified = VaultPassword.unwrap(original, current)
            try { require(MessageDigest.isEqual(key, verified)) } finally { verified.fill(0) }
        } finally { original.fill(0) }
        val wrapped = VaultPassword.wrap(key, next)
        try {
            val protected = device.encrypt(wrapped, false)
            val recovered = device.decrypt(protected)
            try {
                val verified = VaultPassword.unwrap(recovered, next)
                try { require(MessageDigest.isEqual(key, verified)) } finally { verified.fill(0) }
            } finally { recovered.fill(0) }
            active(); atomic(slot, protected); resetAttempts()
        } finally { wrapped.fill(0) }
    }

    fun create(record: VaultRecord, length: Long, input: () -> InputStream, active: () -> Unit = {}): VaultRecord =
        synchronized(writes) { session { key, valid ->
            require(record.book.id !in committedIds()) { "保险库已有此作品" }
            val objectId = UUID.randomUUID()
            val dataName = "$objectId.avd"
            val staging = File(root, "$objectId.part")
            val finalData = File(root, dataName)
            val check = { active(); valid() }
            var renamed = false
            var metaCommitted = false
            try {
                val digest = input().use { Crypto.write(staging, key, length, it, objectId, check) }
                try { Crypto.verify(staging, key, digest, checkActive = check) } finally { digest.fill(0) }
                check()
                require(staging.renameTo(finalData)) { "无法提交加密文件" }
                renamed = true
                if (record.cover.isNotBlank()) {
                    val coverBytes = Base64.decode(record.cover, Base64.NO_WRAP)
                    try {
                        persistCover(record.book.id, coverBytes, key, check)
                        synchronized(coverBytesCache) {
                            if (unlocked) coverBytesCache.put(record.book.id, coverBytes.copyOf())
                        }
                    } finally { coverBytes.fill(0) }
                }
                val saved = record.copy(dataName = dataName, cover = "", book = record.book.copy(isVaultEncrypted = true,
                    isVaultProtected = true, filePath = "vault://${record.book.id}", coverUrl = "vault-cover://${record.book.id}",
                    altCoverUrl = "", repositoryId = "", repositoryName = "保险库", sourceStatus = "AVAILABLE", contentFingerprint = ""))
                persist(saved, key, check) { metaCommitted = true }
                publish(saved, check)
                notifyCoverUpdated(record.book.id)
                saved
            } catch (failure: Throwable) {
                if (!metaCommitted) {
                    if (!renamed) staging.delete() else finalData.delete()
                    File(root, "${record.book.id}.vcover").delete()
                    synchronized(coverBytesCache) { coverBytesCache.remove(record.book.id) }
                }
                throw failure
            }
        } }

    fun update(id: String, transform: (VaultRecord) -> VaultRecord) = synchronized(writes) {
        session { key, active ->
            val current = records.value[id] ?: error("请先解锁文件保险库")
            val next = transform(current)
            require(next.book.id == id && next.dataName == current.dataName)
            var coverChanged = false
            val normalized = if (next.cover.isNotBlank()) {
                val coverBytes = Base64.decode(next.cover, Base64.NO_WRAP)
                try {
                    persistCover(id, coverBytes, key, active)
                    synchronized(coverBytesCache) {
                        if (unlocked) coverBytesCache.put(id, coverBytes.copyOf())
                    }
                    coverChanged = true
                } finally { coverBytes.fill(0) }
                val nextRev = coverRevisions.computeIfAbsent(id) { java.util.concurrent.atomic.AtomicLong(0L) }.incrementAndGet()
                next.copy(cover = "", book = next.book.copy(coverUrl = "vault-cover://$id?v=$nextRev"))
            } else next
            if (normalized != current || coverChanged) {
                persist(normalized, key, active)
                publish(normalized, active)
                if (coverChanged) onCoverUpdatedListener?.invoke(id)
            }
        }
    }

    private fun persistCover(id: String, bytes: ByteArray, key: ByteArray, active: () -> Unit) {
        val staged = File(root, "${UUID.randomUUID()}.cover-part")
        try {
            val digest = Crypto.write(staged, key, bytes.size.toLong(), bytes.inputStream(), checkActive = active)
            try { Crypto.verify(staged, key, digest, checkActive = active) } finally { digest.fill(0) }
            active()
            java.nio.file.Files.move(staged.toPath(), File(root, "$id.vcover").toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            syncDirectory()
        } finally { staged.delete() }
    }

    private fun persist(record: VaultRecord, key: ByteArray, active: () -> Unit, onCommitted: () -> Unit = {}) {
        val bytes = record.encode()
        require(bytes.size <= VaultRecord.MAX_METADATA)
        val staged = File(root, "${UUID.randomUUID()}.meta-part")
        try {
            val digest = Crypto.write(staged, key, bytes.size.toLong(), bytes.inputStream(), checkActive = active)
            try { Crypto.verify(staged, key, digest, checkActive = active) } finally { digest.fill(0) }
            active()
            // 元数据为唯一提交标记；原子替换后旧版本仍由文件系统保证完整性。
            synchronized(indexGuard) {
                val previous = committedIds()
                java.nio.file.Files.move(staged.toPath(), File(root, "${record.book.id}.vmeta").toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                committedIndex = previous + record.book.id
                onCommitted()
            }
            syncDirectory()
        } finally { bytes.fill(0); staged.delete() }
    }

    private fun publish(record: VaultRecord, active: () -> Unit) = synchronized(guard) {
        active()
        mutableRecords.value = mutableRecords.value + (record.book.id to record)
    }

    fun openReader(id: String): Crypto.Reader = session { key, active ->
        val record = records.value[id] ?: error("请先解锁文件保险库")
        val reader = Crypto.Reader(File(root, record.dataName), key, checkActive = active)
        try {
            require(reader.objectId.toString() + ".avd" == record.dataName) { "密文引用校验失败" }
            synchronized(guard) { active(); readers.add(reader) }
            reader
        } catch (failure: Throwable) { reader.close(); throw failure }
    }

    fun release(reader: Crypto.Reader) { synchronized(guard) { readers.remove(reader) }; reader.close() }

    fun export(id: String, password: CharArray, destination: OutputStream, active: () -> Unit = {}) {
        val check = operationCheck(active)
        val rawRecord = records.value[id] ?: error("请先解锁文件保险库")
        val coverB64 = readCoverBytes(id)?.let { bytes ->
            try { Base64.encodeToString(bytes, Base64.NO_WRAP) } finally { bytes.fill(0) }
        }.orEmpty()
        val record = rawRecord.copy(cover = coverB64)
        val metadata = record.encode()
        val exportKey = Crypto.randomKey()
        val objectFile = File(root, "${UUID.randomUUID()}.export-part")
        try {
            val header = VaultPassword.wrap(exportKey, password)
            openReader(id).let { reader ->
                try {
                    val length = 4L + metadata.size + reader.length
                    val prefix = java.nio.ByteBuffer.allocate(4).putInt(metadata.size).array() + metadata
                    try {
                        SequenceInputStream(prefix.inputStream(), reader.stream()).use { stream ->
                            val digest = Crypto.write(objectFile, exportKey, length, stream, checkActive = check)
                            try { Crypto.verify(objectFile, exportKey, digest, checkActive = check) } finally { digest.fill(0) }
                        }
                    } finally { prefix.fill(0) }
                } finally { release(reader) }
            }
            check()
            destination.write(header)
            objectFile.inputStream().use { input -> copyChecked(input, destination, check) }
            check()
            destination.flush()
        } finally { metadata.fill(0); exportKey.fill(0); objectFile.delete() }
    }

    fun restore(source: InputStream, password: CharArray, active: () -> Unit = {}): VaultRecord {
        val check = operationCheck(active)
        reserveAttempt()
        val staging = File(root, "${UUID.randomUUID()}.import-part")
        try {
            FileOutputStream(staging).use { output -> copyChecked(source, output, check); output.fd.sync() }
            val header = ByteArray(VaultPassword.HEADER_SIZE)
            staging.inputStream().use { DataInputStream(it).readFully(header) }
            val exportKey = VaultPassword.unwrap(header, password)
            try {
                Crypto.verify(staging, exportKey, offset = header.size.toLong(), checkActive = check)
                Crypto.Reader(staging, exportKey, header.size.toLong(), check).use { reader ->
                    val size = java.nio.ByteBuffer.wrap(reader.read(0, 4)).int
                    require(size in 1..VaultRecord.MAX_METADATA && 4L + size <= reader.length)
                    val bytes = reader.stream(4, size.toLong()).use { it.readBytes() }
                    val imported = try { VaultRecord.decode(bytes) } finally { bytes.fill(0) }
                    val id = UUID.randomUUID().toString()
                    val record = imported.copy(book = imported.book.copy(id = id), reader = imported.reader.copy(bookId = id), originalUri = "",
                        chapters = imported.chapters.map { it.copy(id = "$id:${it.chapterNumber}", bookId = id) },
                        annotations = imported.annotations.map { it.copy(bookId = id, id = nextAnnotationId()) })
                    val length = reader.length - 4 - size
                    require(record.pageSizes.isEmpty() || record.pageSizes.sum() == length)
                    val saved = create(record, length, { reader.stream(4L + size, length) }, check)
                    resetAttempts()
                    return saved
                }
            } finally { exportKey.fill(0) }
        } finally { staging.delete() }
    }

    private val noteSequence = java.util.concurrent.atomic.AtomicInteger(-1)
    private fun operationCheck(active: () -> Unit): () -> Unit {
        val token = generation.get()
        return { active(); check(isSessionValid(token)) { "保险库会话已撤销" } }.also { it() }
    }
    fun nextAnnotationId(): Int {
        var next: Int
        do { next = noteSequence.getAndDecrement() } while (next >= 0)
        return next
    }

    private fun <T> session(block: (ByteArray, () -> Unit) -> T): T {
        val token = generation.get()
        val key = synchronized(guard) { master?.copyOf() ?: error("请先解锁文件保险库") }
        val active = { check(generation.get() == token && unlocked) { "保险库会话已撤销" } }
        return try { active(); block(key, active) } finally { key.fill(0) }
    }

    private val attempts = AtomicFile(File(root, "attempts.json"))
    @Synchronized private fun reserveAttempt() {
        val now = System.currentTimeMillis()
        val previous = if (attempts.baseFile.exists()) runCatching {
            JSONObject(attempts.openRead().use {
                require(it.channel.size() <= 4096); it.readBytes().toString(Charsets.UTF_8)
            })
        }.getOrElse { JSONObject() } else JSONObject()
        val until = previous.optLong("until", 0)
        val elapsed = SystemClock.elapsedRealtime()
        val sameBoot = previous.optInt("boot", -1) == bootCount()
        val remaining = maxOf(until - now, if (sameBoot) previous.optLong("elapsedUntil", 0) - elapsed else 0)
        if (remaining > 0) throw VaultCooldownException(((remaining + 999) / 1000).coerceAtMost(3600))
        val count = (previous.optInt("count", 0) + 1).coerceAtMost(30)
        val delay = if (count < 5) 0 else minOf(3600000L, 30000L shl (count - 5).coerceAtMost(7))
        atomic(attempts, JSONObject().put("count", count).put("until", now + delay)
            .put("elapsedUntil", elapsed + delay).put("boot", bootCount()).toString().toByteArray())
    }
    @Synchronized private fun resetAttempts() = atomic(attempts, "{}".toByteArray())
    private val appContext = context.applicationContext
    private fun bootCount() = android.provider.Settings.Global.getInt(appContext.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)

    private fun copyChecked(input: InputStream, output: OutputStream, active: () -> Unit) {
        val buffer = ByteArray(65536)
        var total = 0L
        try {
            while (true) {
                active()
                val count = input.read(buffer)
                if (count < 0) break
                require(count > 0)
                total += count
                require(total <= Crypto.MAX_LENGTH + 16 * 1024 * 1024) { "密文文件过大" }
                output.write(buffer, 0, count)
            }
        } finally { buffer.fill(0) }
    }

    private fun syncDirectory() {
        directorySync(root)
    }

    private fun atomic(file: AtomicFile, bytes: ByteArray) {
        val staging = File(root, "${UUID.randomUUID()}.atomic-part")
        try {
            FileOutputStream(staging).use { output -> output.write(bytes); output.fd.sync() }
            java.nio.file.Files.move(staging.toPath(), file.baseFile.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            syncDirectory()
        } finally { staging.delete() }
    }

    /** 计算保险库密文总大小（字节），用于存储管理页展示。 */
    fun totalStorageBytes(): Long = if (!root.isDirectory) 0L else {
        root.listFiles()?.filter(File::isFile)?.sumOf(File::length) ?: 0L
    }

    companion object {
        @Volatile private var instance: FileVaultStore? = null
        fun get(context: Context): FileVaultStore = instance ?: synchronized(this) {
            instance ?: FileVaultStore(context.applicationContext, AndroidVaultDeviceKey(), ::syncNative).also { instance = it }
        }
        fun forTest(context: Context, key: VaultDeviceKey, directorySync: (File) -> Unit = ::syncNative) = FileVaultStore(context, key, directorySync)
        private fun syncNative(root: File) {
            val fd = android.system.Os.open(root.absolutePath, android.system.OsConstants.O_RDONLY, 0)
            try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
        }
    }
}

internal class VaultCooldownException(val seconds: Long) : IllegalStateException("尝试过多，请 $seconds 秒后重试")
