package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.LruCache
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.DataSource
import coil.disk.DiskCache
import coil.fetch.DrawableResult
import coil.fetch.Fetcher
import coil.request.Options
import com.example.data.local.vault.FileVaultStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class AsterApplication : Application(), ImageLoaderFactory {
    // 保险库封面受控内存缓存：滑屏无需反复 Base64/Bitmap 解码，锁库/低内存瞬间清空。
    private val vaultCoverBitmapCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    override fun onCreate() {
        super.onCreate()
        val vault = FileVaultStore.get(this)
        vault.setOnLockListener {
            synchronized(vaultCoverBitmapCache) { vaultCoverBitmapCache.evictAll() }
        }
        vault.setOnCoverUpdatedListener { id ->
            synchronized(vaultCoverBitmapCache) {
                vaultCoverBitmapCache.snapshot().keys.filter { it.contains(":$id:") }.forEach {
                    vaultCoverBitmapCache.remove(it)
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            synchronized(vaultCoverBitmapCache) { vaultCoverBitmapCache.evictAll() }
        }
    }

    override fun newImageLoader() = ImageLoader.Builder(this)
        .allowRgb565(true)
        .memoryCache {
            coil.memory.MemoryCache.Builder(this)
                .maxSizePercent(0.12)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(cacheDir, "image_cache"))
                .maxSizeBytes(64L * 1024 * 1024)
                .build()
        }
        .respectCacheHeaders(false)
        .components {
            add(object : Fetcher.Factory<Uri> {
                override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
                    if (data.scheme != "vault-cover") return null
                    return Fetcher {
                        withContext(Dispatchers.IO) {
                            val store = FileVaultStore.get(this@AsterApplication)
                            val token = store.sessionToken()
                            val id = data.host ?: error("封面不可用")
                            val targetWidth = (options.size.width as? coil.size.Dimension.Pixels)?.px?.coerceIn(64, 720) ?: 540
                            val targetHeight = (options.size.height as? coil.size.Dimension.Pixels)?.px?.coerceIn(64, 1080) ?: 810
                            val rev = store.coverRevision(id)
                            val cacheKey = "$token:$id:$rev:${targetWidth}x$targetHeight"
                            synchronized(vaultCoverBitmapCache) {
                                vaultCoverBitmapCache.get(cacheKey)?.takeIf { !it.isRecycled && store.isSessionValid(token) }
                            }?.let { cached ->
                                return@withContext DrawableResult(BitmapDrawable(resources, cached), false, DataSource.MEMORY)
                            }
                            val bytes = store.readCoverBytes(id) ?: error("封面不可用")
                            try {
                                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                                require(bounds.outWidth > 0 && bounds.outHeight > 0) { "封面不可用" }
                                var sample = 1
                                while (bounds.outWidth / (sample * 2) >= targetWidth &&
                                    bounds.outHeight / (sample * 2) >= targetHeight) sample *= 2
                                while (bounds.outWidth / sample > 720 || bounds.outHeight / sample > 1080) sample *= 2
                                val decodeOpts = BitmapFactory.Options().apply {
                                    inSampleSize = sample
                                    inPreferredConfig = Bitmap.Config.RGB_565
                                }
                                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: error("封面不可用")
                                synchronized(vaultCoverBitmapCache) {
                                    if (!store.isSessionValid(token)) {
                                        bitmap.recycle()
                                        error("保险库已锁定")
                                    }
                                    vaultCoverBitmapCache.put(cacheKey, bitmap)
                                }
                                DrawableResult(BitmapDrawable(resources, bitmap), false, DataSource.MEMORY)
                            } finally { bytes.fill(0) }
                        }
                    }
                }
            })
        }.build()
}
