package com.example.data.remote

import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel

/**
 * 基于 HTTP Range 的可中断随机读取通道：
 * - 按固定 128 KB 块从 WebDAV 服务器按需拉取，搭配 4 MB 内存块缓存；
 * - 网络 IO 在独立的 [channelScope] 上执行，**绝不持有通道监视器等待网络**；
 * - [close] 立即取消 [channelScope] 秒断所有在途 HTTP 请求，彻底避免切书/退页死等。
 */
internal class HttpRangeSeekableByteChannel(
    private val totalLength: Long,
    private val isStillValid: () -> Boolean = { true },
    private val fetchRange: suspend (startInclusive: Long, endInclusive: Long) -> ByteArray
) : SeekableByteChannel {
    private val posLock = Any()
    private val cacheLock = Any()
    private val channelJob = SupervisorJob()
    private val channelScope = CoroutineScope(Dispatchers.IO + channelJob)
    private var position = 0L
    @Volatile private var open = true
    private val chunkCache = object : LruCache<Long, ByteArray>(MAX_CACHED_BYTES) {
        override fun sizeOf(key: Long, value: ByteArray): Int = value.size.coerceAtLeast(1)
    }

    override fun read(dst: ByteBuffer): Int {
        if (!open || !isStillValid()) throw ClosedChannelException()
        if (!dst.hasRemaining()) return 0
        var copied = 0
        while (dst.hasRemaining()) {
            if (!open || !isStillValid()) throw ClosedChannelException()
            val curPos = synchronized(posLock) {
                if (!open) throw ClosedChannelException()
                position
            }
            if (curPos >= totalLength) break
            val chunkIndex = curPos / CHUNK_SIZE
            val chunkOffset = (curPos % CHUNK_SIZE).toInt()
            val chunk = loadChunk(chunkIndex)
            val available = chunk.size - chunkOffset
            if (available <= 0) break
            val take = minOf(dst.remaining(), available)
            dst.put(chunk, chunkOffset, take)
            synchronized(posLock) {
                if (!open) throw ClosedChannelException()
                if (position == curPos) position = curPos + take
            }
            copied += take
        }
        return if (copied == 0) -1 else copied
    }

    private fun loadChunk(chunkIndex: Long): ByteArray {
        synchronized(cacheLock) {
            chunkCache.get(chunkIndex)?.let { return it }
        }
        if (!open || !isStillValid()) throw ClosedChannelException()
        val start = chunkIndex * CHUNK_SIZE
        val end = minOf(start + CHUNK_SIZE - 1, totalLength - 1)
        val expected = (end - start + 1).toInt()
        val deferred = CompletableDeferred<ByteArray>()
        val fetchJob = channelScope.launch {
            try {
                if (!open || !isStillValid()) throw ClosedChannelException()
                val data = fetchRange(start, end)
                deferred.complete(data)
            } catch (cancelled: CancellationException) {
                deferred.cancel(cancelled)
            } catch (failure: Throwable) {
                deferred.completeExceptionally(failure)
            }
        }
        val bytes = try {
            runBlocking { deferred.await() }
        } catch (cancelled: CancellationException) {
            fetchJob.cancel()
            throw InterruptedIOException("远程读取已取消")
        } catch (interrupted: InterruptedException) {
            fetchJob.cancel()
            Thread.currentThread().interrupt()
            throw InterruptedIOException("远程读取已中断")
        } catch (failure: IOException) {
            throw failure
        } catch (failure: Exception) {
            throw IOException(failure.message ?: "远程分块读取失败", failure)
        }
        if (bytes.size != expected) {
            throw IOException("远程分块长度不匹配：$expected != ${bytes.size}")
        }
        synchronized(cacheLock) {
            if (open) chunkCache.put(chunkIndex, bytes)
        }
        return bytes
    }

    override fun position(): Long = synchronized(posLock) {
        if (!open) throw ClosedChannelException()
        position
    }

    override fun position(newPosition: Long): SeekableByteChannel {
        require(newPosition >= 0) { "无效读取位置：$newPosition" }
        synchronized(posLock) {
            if (!open) throw ClosedChannelException()
            position = newPosition
        }
        return this
    }

    override fun size(): Long {
        if (!open) throw ClosedChannelException()
        return totalLength
    }

    override fun isOpen(): Boolean = open

    override fun close() {
        open = false
        channelScope.cancel("通道已关闭")
        synchronized(cacheLock) { chunkCache.evictAll() }
    }

    override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()
    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()

    companion object {
        const val CHUNK_SIZE = 128 * 1024L
        private const val MAX_CACHED_BYTES = 4 * 1024 * 1024
    }
}
