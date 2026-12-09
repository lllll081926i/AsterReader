package com.example.data.local

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.roundToInt

/** 归档或目录页的打开方式；安全来源由 Repository 完成授权。 */
internal sealed interface PageSource {
    /** [owned] 为 true 时会话关闭时删除该文件；复用的本地副本必须传 false。 */
    class Document(val file: File, val format: String, val owned: Boolean = true, val release: () -> Unit = {}) : PageSource
    class Directory(
        val pageCount: Int,
        val concurrent: Boolean = true,
        val release: () -> Unit = {},
        val openPage: (Int) -> InputStream?
    ) : PageSource
    class SecurePdf(val descriptor: ParcelFileDescriptor, val release: () -> Unit) : PageSource
    class SecureArchive(val archive: ComicArchive) : PageSource
    class Archive(val archive: ComicArchive) : PageSource
}

/**
 * 普通文档会话。
 *
 * 线程模型：
 * - [sourceMutex] 只负责来源的打开 / 切换 / 关闭，解码过程不持锁；
 * - 每个来源自带 [OpenSource.gate]，ZIP 与目录可并发取页（预取不会阻塞当前页），
 *   7z / RAR / PDF 的真实随机读不支持并发，退化为串行；
 * - [close] 会等待在途解码结束，避免关闭归档时另一个线程还在读。
 */
internal class DocumentRenderSession(context: Context, cacheBudgetBytes: Int = budget(context)) {
    data class Index(val pageCount: Int, val pageNames: List<String>)

    suspend fun index(key: String, prepare: suspend () -> PageSource): Index {
        val open = ensureSource(key, prepare)
        return try { Index(open.pageCount, open.archive?.pageNames.orEmpty()) }
        finally { inFlight.update { it - 1 } }
    }
    private val sourceMutex = Mutex()
    private data class PageKey(val source: String, val page: Int, val pixels: Int, val top: Int = -1, val bottom: Int = -1) {
        fun sameArea(other: PageKey) = source == other.source && page == other.page && top == other.top && bottom == other.bottom
    }
    private val keyIndex = HashMap<Pair<String, Int>, MutableList<PageKey>>()
    private val pages = object : LruCache<PageKey, Bitmap>(cacheBudgetBytes) {
        override fun sizeOf(key: PageKey, value: Bitmap) = value.allocationByteCount
        override fun entryRemoved(evicted: Boolean, key: PageKey, oldValue: Bitmap, newValue: Bitmap?) {
            if (newValue == null) {
                synchronized(this) {
                    val bucketKey = key.source to key.page
                    keyIndex[bucketKey]?.let { list ->
                        list.remove(key)
                        if (list.isEmpty()) keyIndex.remove(bucketKey)
                    }
                }
            }
        }
    }

    private fun evictAllPages() = synchronized(pages) {
        pages.evictAll()
        keyIndex.clear()
    }
    @Volatile private var source: OpenSource? = null
    private val dimensions = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Bitmap, Pair<Int, Int>>())
    fun nativeSize(bitmap: Bitmap): Pair<Int, Int>? = dimensions[bitmap]
    private val inFlight = MutableStateFlow(0)
    private class PageGate {
        val mutex = Mutex()
        var users = 0
    }
    private val pageGates = mutableMapOf<Pair<String, Int>, PageGate>()
    private val decodeSlots = Semaphore(2)
    private val foregroundRequests = MutableStateFlow(0)
    @Volatile private var foregroundPage: Pair<String, Int>? = null

    fun cachedPageSize(key: String, page: Int): Pair<Int, Int>? =
        source?.takeIf { it.key == key }?.imageSizes?.get(page)

    /** 仅读取已解码内存，不打开来源；供页面首帧复用预加载结果。 */
    fun cachedPage(key: String, page: Int, maxPixels: Int): Bitmap? {
        val open = source?.takeIf { it.key == key } ?: return null
        return cachedPage(PageKey(open.fingerprint, page, maxPixels))?.also { foregroundPage = key to page }
    }

    suspend fun render(
        key: String,
        page: Int,
        maxPixels: Int,
        prepare: suspend () -> PageSource
    ): Bitmap {
        foregroundPage = key to page
        foregroundRequests.update { it + 1 }
        try {
        val open = ensureSource(key, prepare)
        try {
        val cacheKey = PageKey(open.fingerprint, page, maxPixels)
        return cachedDecode(open, cacheKey) { renderBitmap(open, page, maxPixels) }!!
        } finally { inFlight.update { it - 1 } }
        } finally { foregroundRequests.update { it - 1 } }
    }

    /**
     * 预热相邻页：只填缓存，不返回位图，失败静默。
     * 与 [render] 共用缓存，因此翻页时直接命中。
     */
    suspend fun prefetch(
        key: String,
        pagesToLoad: List<Int>,
        maxPixels: Int,
        prepare: suspend () -> PageSource
    ) = prefetch(key, ReaderPrefetchPlan(pagesToLoad), maxPixels, prepare)

    suspend fun prefetch(
        key: String,
        plan: ReaderPrefetchPlan,
        maxPixels: Int,
        prepare: suspend () -> PageSource
    ) {
        var prefetchedBytes = 0L
        val attempted = HashSet<Int>()
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = plan.nextPage(attempted) ?: break
            attempted.add(page)
            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    // 等待时不持有来源租约，换书不会与可见页互相等待。
                    foregroundRequests.first { it == 0 }
                    val open = ensureSource(key, prepare)
                    try {
                        if (foregroundRequests.value > 0) continue
                        if (page > open.pageCount) break
                        val cacheKey = PageKey(open.fingerprint, page, maxPixels)
                        val knownSize = open.imageSizes[page]
                        if (cachedPage(cacheKey) == null && knownSize != null && open.renderer == null) {
                            val sample = sampleFor(knownSize.first, knownSize.second, maxPixels)
                            val bpp = if (isOpaqueMime(open.imageMimes[page])) 2L else 4L
                            val estimatedBytes = ((knownSize.first.toLong() + sample - 1) / sample) *
                                ((knownSize.second.toLong() + sample - 1) / sample) * bpp
                            if (estimatedBytes > pages.maxSize()) break
                            if (!backgroundFits(open, cacheKey, estimatedBytes, plan.visiblePage())) return
                        }
                        try {
                            val bitmap = cachedDecode(open, cacheKey, background = true,
                                backgroundAnchor = plan::visiblePage) { renderBitmap(open, page, maxPixels) }
                            if (bitmap == null) continue
                            prefetchedBytes += bitmap.allocationByteCount
                            // 不为远处预加载淘汰当前页；缓存不能容纳时结束本轮。
                            if (cachedPage(cacheKey) == null) return
                        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { /* 可见页负责显示读取错误。 */ }
                        break
                    } finally { inFlight.update { it - 1 } }
                }
            } finally { plan.finishPage(page) }
            if (prefetchedBytes >= pages.maxSize() * 3L / 4) break
        }
    }

    /**
     * 只解码可见纵向条带，供放大状态使用：长条漫放大后按视口取原始分辨率，
     * 而不是把整张长图缩成一个小位图再拉伸。
     *
     * @param topFraction 条带顶端在整页中的比例
     * @param bottomFraction 条带底端比例
     * @return 条带位图；来源无法区域解码时返回 null，调用方退回整页位图。
     */
    suspend fun renderRegion(
        key: String,
        page: Int,
        topFraction: Float,
        bottomFraction: Float,
        maxPixels: Int,
        prepare: suspend () -> PageSource
    ): Bitmap? {
        foregroundRequests.update { it + 1 }
        try {
        val open = ensureSource(key, prepare)
        try {
        val top = topFraction.coerceIn(0f, 0.999f)
        val bottom = bottomFraction.coerceIn(top + 0.001f, 1f)
        // 量化到 1/40 档：轻微滚动不应产生新 key，否则缓存永不命中、
        // 还会不断把整页位图挤出 LRU（放大反而更卡）。
        val topKey = (top * 40).roundToInt()
        val bottomKey = (bottom * 40).roundToInt()
        val cacheKey = PageKey(open.fingerprint, page, maxPixels, topKey, bottomKey)
        return try {
            cachedDecode(open, cacheKey) { renderRegionBitmap(open, page, top, bottom, maxPixels) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: OutOfMemoryError) { evictAllPages(); null }
        catch (_: Exception) { null }
        } finally { inFlight.update { it - 1 } }
        } finally { foregroundRequests.update { it - 1 } }
    }

    private suspend fun ensureSource(key: String, prepare: suspend () -> PageSource): OpenSource {
        currentCoroutineContext().ensureActive()
        sourceMutex.withLock {
            source?.let { if (it.key == key) { inFlight.update { count -> count + 1 }; return it } }
            inFlight.first { it == 0 }
            closeLocked()
            val opened = openSource(key, prepare())
            source = opened
            inFlight.update { it + 1 }
            return opened
        }
    }

    private suspend fun openSource(key: String, prepared: PageSource): OpenSource {
        var temporaryFile: File? = null
        try {
            return when (prepared) {
                is PageSource.Archive -> OpenSource(key, "archive:$key", prepared.archive.pageCount,
                    prepared.archive, null, null, null, concurrent = prepared.archive.concurrentReads)
                is PageSource.SecureArchive -> OpenSource(key, "secure:$key", prepared.archive.pageCount,
                    prepared.archive, null, null, null, concurrent = false)
                is PageSource.SecurePdf -> {
                    val renderer = try { PdfRenderer(prepared.descriptor) }
                    catch (failure: Throwable) { prepared.descriptor.close(); prepared.release(); throw failure }
                    OpenSource(key, "secure:$key", renderer.pageCount, null, renderer, null, null,
                        concurrent = false, secureRelease = prepared.release)
                }
                is PageSource.Document -> {
                    if (prepared.owned) temporaryFile = prepared.file
                    val fingerprint = fingerprintOf(prepared.file)
                    when {
                        prepared.format == "PDF" -> {
                            val descriptor = ParcelFileDescriptor.open(
                                prepared.file, ParcelFileDescriptor.MODE_READ_ONLY
                            )
                            val renderer = try {
                                PdfRenderer(descriptor)
                            } catch (failure: Throwable) {
                                descriptor.close()
                                throw failure
                            }
                            OpenSource(
                                key, fingerprint, renderer.pageCount, null, renderer, null,
                                temporaryFile, concurrent = false, secureRelease = prepared.release
                            )
                        }
                        prepared.format == "IMAGE_DIR" -> throw IOException("目录作品必须通过目录来源打开")
                        else -> {
                            val archive = ComicArchives.open(prepared.file, prepared.format)
                            OpenSource(
                                key, fingerprint, archive.pageCount, archive, null, null,
                                temporaryFile, concurrent = archive.concurrentReads, secureRelease = prepared.release
                            )
                        }
                    }
                }
                is PageSource.Directory -> OpenSource(
                    key,
                    "dir:${key.hashCode().toUInt().toString(16)}:${prepared.pageCount}",
                    prepared.pageCount, null, null, prepared, null, concurrent = prepared.concurrent,
                    secureRelease = prepared.release
                )
            }
        } catch (failure: Throwable) {
            // 打开失败时 source 还没赋值，closeLocked() 不会回收，必须在这里删掉自己持有的副本
            closeLocked()
            temporaryFile?.delete()
            if (prepared is PageSource.Document) prepared.release()
            throw failure
        }
    }

    private fun cachedPage(key: PageKey): Bitmap? = synchronized(pages) {
        pages.get(key)?.let { return@synchronized it }
        val bucket = keyIndex[key.source to key.page] ?: return@synchronized null
        val compatible = bucket.filter { it.sameArea(key) && it.pixels >= key.pixels }
            .minByOrNull { it.pixels } ?: return@synchronized null
        pages.get(compatible)
    }

    private fun backgroundFits(open: OpenSource, key: PageKey, bytes: Long, visiblePage: Int? = null): Boolean = synchronized(pages) {
        if (bytes > pages.maxSize()) return@synchronized false
        val available = pages.maxSize().toLong() - pages.size()
        if (available >= bytes) return@synchronized true
        val anchor = visiblePage ?: foregroundPage?.takeIf { it.first == open.key }?.second ?: return@synchronized true
        available + pages.snapshot().filterKeys {
            kotlin.math.abs(it.page.toLong() - anchor) > kotlin.math.abs(key.page.toLong() - anchor)
        }.values.sumOf { it.allocationByteCount.toLong() } >= bytes
    }

    private suspend fun cachedDecode(open: OpenSource, key: PageKey, background: Boolean = false,
        backgroundAnchor: (() -> Int?)? = null, block: suspend () -> Bitmap?): Bitmap? {
        cachedPage(key)?.let { return it }
        // 同一页的不同清晰度共用门锁，高清完成后预览直接复用，不再排队重复解码。
        val gateKey = key.source to key.page
        val gate = synchronized(pageGates) {
            pageGates.getOrPut(gateKey) { PageGate() }.also { it.users++ }
        }
        try {
        return gate.mutex.withLock {
            cachedPage(key) ?: decode(open, background) {
                block()?.also { bitmap ->
                    currentCoroutineContext().ensureActive()
                    if (bitmap.allocationByteCount <= pages.maxSize()) {
                        synchronized(pages) {
                            val anchor = backgroundAnchor?.invoke() ?: foregroundPage?.takeIf { it.first == open.key }?.second
                            if (background && anchor != null) {
                                val snapshot = pages.snapshot()
                                val required = bitmap.allocationByteCount - (pages.maxSize() - pages.size())
                                val candidates = snapshot.keys.filter {
                                    kotlin.math.abs(it.page.toLong() - anchor) > kotlin.math.abs(key.page.toLong() - anchor)
                                }.sortedByDescending { kotlin.math.abs(it.page.toLong() - anchor) }
                                if (candidates.sumOf { snapshot.getValue(it).allocationByteCount.toLong() } < required) return@also
                                var freed = 0L
                                for (candidate in candidates) {
                                    if (freed >= required) break
                                    freed += pages.remove(candidate)?.allocationByteCount ?: 0
                                }
                            }
                            val bucketKey = key.source to key.page
                            keyIndex[bucketKey]?.filter { it.sameArea(key) && it.pixels < key.pixels }?.toList()?.forEach(pages::remove)
                            bitmap.prepareToDraw()
                            pages.put(key, bitmap)
                            keyIndex.getOrPut(bucketKey) { ArrayList(2) }.let { list ->
                                if (key !in list) list.add(key)
                            }
                        }
                    } else if (!background) bitmap.prepareToDraw()
                }
            }
        }
        } finally {
            synchronized(pageGates) {
                if (--gate.users == 0) pageGates.remove(gateKey)
            }
        }
    }

    private suspend fun decode(open: OpenSource, background: Boolean, block: suspend () -> Bitmap?): Bitmap? {
        suspend fun admitted(): Bitmap? = withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            if (background && foregroundRequests.value > 0) null else block()
        }
        return if (open.concurrent) decodeSlots.withPermit { admitted() }
            else open.gate.withLock { admitted() }
    }

    private suspend fun renderBitmap(open: OpenSource, page: Int, maxPixels: Int): Bitmap = try {
        if (open.renderer != null) renderPdf(open, page, maxPixels) else renderImage(open, page, maxPixels)
    } catch (_: OutOfMemoryError) {
        evictAllPages()
        try {
            if (open.renderer != null) renderPdf(open, page, maxPixels / 4)
            else renderImage(open, page, maxPixels / 4)
        } catch (_: OutOfMemoryError) {
            throw IOException("可用内存不足，请关闭其他应用后重试")
        }
    }

    private fun renderPdf(open: OpenSource, number: Int, maxPixels: Int): Bitmap =
        open.renderer!!.openPage(number - 1).use { page ->
            open.imageSizes[number] = page.width to page.height
            val nativePixels = page.width.toLong() * page.height
            val maxDim = maxOf(page.width, page.height).coerceAtLeast(1)
            val dimCap = MAX_TEXTURE_DIM.toFloat() / maxDim
            val scale = kotlin.math.sqrt(maxPixels.toDouble() / nativePixels).toFloat()
                .coerceAtMost(minOf(3f, dimCap))
            val width = (page.width * scale).toInt().coerceIn(1, MAX_TEXTURE_DIM.toInt())
            val height = (page.height * scale).toInt().coerceIn(1, MAX_TEXTURE_DIM.toInt())
            // Android PdfRenderer.Page.render() 硬性要求 ARGB_8888；渲染完成后转 RGB_565 立即回收 ARGB，兼顾兼容与减半常驻内存。
            val argb = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            argb.eraseColor(android.graphics.Color.WHITE)
            try {
                page.render(argb, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            } catch (failure: Throwable) {
                argb.recycle(); throw failure
            }
            val compact = try { argb.copy(Bitmap.Config.RGB_565, false) } catch (_: Throwable) { null }
            val result = if (compact != null) { argb.recycle(); compact } else argb
            result.also { dimensions[it] = page.width to page.height }
        }

    private suspend fun renderImage(open: OpenSource, number: Int, maxPixels: Int): Bitmap {
        val cancellation = currentCoroutineContext()
        fun stream() = java.io.BufferedInputStream(CancellablePageInputStream(openStream(open, number), cancellation), 64 * 1024)
        var input = stream()
        try {
            var mime: String? = open.imageMimes[number]
            val original = open.imageSizes[number] ?: run {
                // 常规图片只打开一次条目；超长文件头超出缓冲时才重新打开像素流。
                input.mark(64 * 1024)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(input, null, bounds)
                cancellation.ensureActive()
                require(bounds.outWidth > 0 && bounds.outHeight > 0) { "图像已损坏" }
                mime = bounds.outMimeType
                if (mime != null) open.imageMimes[number] = mime!!
                try { input.reset() } catch (_: IOException) { input.close(); input = stream() }
                (bounds.outWidth to bounds.outHeight).also { open.imageSizes[number] = it }
            }
            val useRgb565 = isOpaqueMime(mime)
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleFor(original.first, original.second, maxPixels)
                if (useRgb565) inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bitmap = BitmapFactory.decodeStream(input, null, options)
            cancellation.ensureActive()
            return (bitmap ?: error("图像无法解码")).also { dimensions[it] = original }
        } finally { input.close() }
    }

    private suspend fun renderRegionBitmap(
        open: OpenSource,
        number: Int,
        top: Float,
        bottom: Float,
        maxPixels: Int
    ): Bitmap? {
        if (open.renderer != null) {
            return open.renderer.openPage(number - 1).use { page ->
                val pageWidth = page.width
                val pageHeight = page.height
                val bandTop = (pageHeight * top).toInt().coerceIn(0, (pageHeight - 1).coerceAtLeast(0))
                val bandBottom = (pageHeight * bottom).toInt().coerceIn(bandTop + 1, pageHeight.coerceAtLeast(1))
                val bandHeight = bandBottom - bandTop
                val pixels = pageWidth.toLong() * bandHeight
                val maxDim = maxOf(pageWidth, bandHeight).coerceAtLeast(1)
                val dimCap = MAX_TEXTURE_DIM.toFloat() / maxDim
                val scale = kotlin.math.sqrt(maxPixels.toDouble() / pixels).toFloat()
                    .coerceAtMost(minOf(3f, dimCap))
                val width = (pageWidth * scale).toInt().coerceIn(1, MAX_TEXTURE_DIM.toInt())
                val height = (bandHeight * scale).toInt().coerceIn(1, MAX_TEXTURE_DIM.toInt())
                val argb = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                argb.eraseColor(android.graphics.Color.WHITE)
                val matrix = Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(0f, -bandTop * scale)
                }
                try {
                    page.render(argb, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                } catch (failure: Throwable) {
                    argb.recycle(); throw failure
                }
                val compact = try { argb.copy(Bitmap.Config.RGB_565, false) } catch (_: Throwable) { null }
                if (compact != null) { argb.recycle(); compact } else argb
            }
        }

        val cancellation = currentCoroutineContext()
        val streamFactory = { CancellablePageInputStream(openStream(open, number), cancellation) }
        val decoder = synchronized(open.regionGate) {
            if (open.regionPage == number) open.regionDecoder else null
        } ?: run {
            @Suppress("DEPRECATION")
            val created = streamFactory().use { BitmapRegionDecoder.newInstance(it, false) } ?: return null
            try {
                cancellation.ensureActive()
            } catch (failure: Throwable) {
                created.recycle()
                throw failure
            }
            synchronized(open.regionGate) {
                if (source !== open) {
                    created.recycle()
                    return null
                }
                if (open.regionPage == number && open.regionDecoder != null) {
                    created.recycle()
                    open.regionDecoder!!
                } else {
                    open.regionDecoder?.recycle()
                    open.regionDecoder = created
                    open.regionPage = number
                    created
                }
            }
        }
        return synchronized(open.regionGate) {
            if (open.regionDecoder !== decoder || decoder.isRecycled) return@synchronized null
            val width = decoder.width
            val height = decoder.height
            if (width <= 0 || height <= 0) return@synchronized null
            val rectTop = (height * top).toInt().coerceIn(0, height - 1)
            val rectBottom = (height * bottom).toInt().coerceIn(rectTop + 1, height)
            val rect = Rect(0, rectTop, width, rectBottom)
            val sample = sampleFor(rect.width(), rect.height(), maxPixels)
            val regionOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                if (isOpaqueMime(open.imageMimes[number])) inPreferredConfig = Bitmap.Config.RGB_565
            }
            decoder.decodeRegion(rect, regionOpts)
        }
    }

    /**
     * 严格按像素预算选采样率，绝不允许为了「保住最小宽度」而突破预算：
     * 极长条漫（如 1000×100000）曾因宽度下限被钳制而解码出 25M 像素。
     * 同时约束单边采样尺寸不超过常见 GPU 纹理上限，避免极宽/极长图在硬件加速下绘制失败。
     * 整页位图只是占位，放大后的清晰度由 renderRegion 的高清条带补齐。
     */
    private fun sampleFor(width: Int, height: Int, maxPixels: Int): Int {
        var sample = 1
        val budget = maxPixels.coerceAtLeast(1).toLong()
        while (sample < (1 shl 30)) {
            val sampledWidth = ((width.toLong() + sample - 1) / sample).coerceAtLeast(1)
            val sampledHeight = ((height.toLong() + sample - 1) / sample).coerceAtLeast(1)
            val pixels = sampledWidth * sampledHeight
            if (pixels <= budget && sampledWidth <= MAX_TEXTURE_DIM && sampledHeight <= MAX_TEXTURE_DIM) break
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    private fun openStream(open: OpenSource, page: Int): InputStream {
        open.archive?.let { return it.openPage(page) }
        open.directory?.let { source -> return source.openPage(page) ?: throw IOException("页面来源已失效") }
        throw IOException("该作品没有可读取的图片页")
    }

    fun trimMemory() {
        evictAllPages()
        source?.let { open ->
            synchronized(open.regionGate) {
                open.regionDecoder?.recycle()
                open.regionDecoder = null
                open.regionPage = -1
            }
        }
    }

    /** 关闭会话：拒绝新解码，等在途解码结束，再释放归档与临时文件；之后仍可重新打开。 */
    suspend fun close(expectedKey: String? = null) = withContext(Dispatchers.IO) {
        sourceMutex.withLock {
            if (expectedKey != null && source?.key != expectedKey) return@withLock
            withContext(kotlinx.coroutines.NonCancellable) {
                inFlight.first { it == 0 }
                closeLocked()
            }
        }
    }

    /** 按前缀关闭（例如保险库锁定后 sessionToken 已递增，仍能精准释放旧会话句柄）。 */
    suspend fun closeIfKeyStartsWith(prefix: String) = withContext(Dispatchers.IO) {
        sourceMutex.withLock {
            val currentKey = source?.key ?: return@withLock
            if (!currentKey.startsWith(prefix)) return@withLock
            withContext(kotlinx.coroutines.NonCancellable) {
                inFlight.first { it == 0 }
                closeLocked()
            }
        }
    }

    internal fun cachedBytes() = pages.size()
    internal fun maxCacheBytes() = pages.maxSize()

    private fun closeLocked() {
        val open = source ?: return
        source = null
        evictAllPages()
        synchronized(open.regionGate) {
            open.regionDecoder?.recycle()
            open.regionDecoder = null
            open.regionPage = -1
        }
        try {
            open.renderer?.close()
        } finally {
            try {
                open.archive?.close()
            } finally {
                try { open.temporaryFile?.delete() } finally { open.secureRelease?.invoke() }
            }
        }
    }

    private fun fingerprintOf(file: File): String = java.io.RandomAccessFile(file, "r").use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        val head = input.read(buffer)
        if (head > 0) digest.update(buffer, 0, head)
        if (input.length() > buffer.size) {
            input.seek((input.length() - buffer.size).coerceAtLeast(0))
            val tail = input.read(buffer)
            if (tail > 0) digest.update(buffer, 0, tail)
        }
        digest.update(input.length().toString().toByteArray())
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private class OpenSource(
        val key: String,
        val fingerprint: String,
        val pageCount: Int,
        val archive: ComicArchive?,
        val renderer: PdfRenderer?,
        val directory: PageSource.Directory?,
        val temporaryFile: File?,
        val concurrent: Boolean,
        val secureRelease: (() -> Unit)? = null
    ) {
        val gate = Mutex()
        val imageSizes = java.util.concurrent.ConcurrentHashMap<Int, Pair<Int, Int>>()
        val imageMimes = java.util.concurrent.ConcurrentHashMap<Int, String>()
        val regionGate = Any()
        var regionPage = -1
        var regionDecoder: BitmapRegionDecoder? = null
    }

    private fun isOpaqueMime(mime: String?): Boolean =
        mime.equals("image/jpeg", true) || mime.equals("image/jpg", true) || mime.equals("image/bmp", true)

    companion object {
        private const val MAX_TEXTURE_DIM = 4096L

        // 配合 RGB_565（不透明漫画/PDF 体积减半），64 MB 预算等价于原先 128 MB 缓存页数，
        // 实测运行时位图内存峰值可降低 50% 左右同时仍提升命中率。
        private fun budget(context: Context): Int = minOf(
            64L * 1024 * 1024,
            Runtime.getRuntime().maxMemory() / 8,
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
                .memoryClass.toLong() * 1024 * 1024 / 8
        ).coerceAtLeast(4L * 1024 * 1024).toInt()
    }
}
