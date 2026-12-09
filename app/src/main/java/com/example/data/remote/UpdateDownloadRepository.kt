package com.example.data.remote

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class UpdateDownloadState(
    val asset: UpdateAsset? = null,
    val downloading: Boolean = false,
    val progress: Float? = null,
    val ready: Boolean = false,
    val message: String? = null,
    val downloadId: Long? = null
)

/** 系统负责后台下载，应用只保存下载任务标识和安装包元数据。 */
class UpdateDownloadRepository(private val context: Context) {
    private val preferences = context.getSharedPreferences("app_update_download", Context.MODE_PRIVATE)
    private val manager = context.getSystemService(DownloadManager::class.java)
    private val mutex = Mutex()
    @Volatile private var verifiedFile: Triple<String, Long, Long>? = null
    @Volatile private var verifiedPackage = false

    suspend fun start(asset: UpdateAsset): UpdateDownloadState = withContext(Dispatchers.IO) {
        require(asset.size > 0 && asset.url.startsWith("https://github.com/lllll081926i/AsterReader/releases/download/")) {
            "无效的更新包下载地址"
        }
        mutex.withLock {
            val existing = refreshLocked()
            val sameAsset = existing.asset?.version == asset.version &&
                existing.asset.url == asset.url && existing.asset.size == asset.size
            if (sameAsset && (existing.downloading || existing.ready)) return@withContext existing
            cancelLocked()
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, "updates").mkdirs() }
            val filename = "updates/${UUID.randomUUID()}.apk"
            val request = DownloadManager.Request(Uri.parse(asset.url))
                .setTitle("Aster Reader ${asset.version}")
                .setDescription("正在下载安装包")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, filename)
            val id = manager.enqueue(request)
            val record = JSONObject().put("id", id).put("file", filename)
                .put("version", asset.version).put("name", asset.name).put("url", asset.url).put("size", asset.size)
            if (!preferences.edit().putString("record", record.toString()).commit()) {
                runCatching { manager.remove(id) }
                error("无法保存下载任务")
            }
            UpdateDownloadState(asset = asset, downloading = true, message = "正在下载", downloadId = id)
        }
    }

    suspend fun refresh(): UpdateDownloadState = withContext(Dispatchers.IO) {
        mutex.withLock { refreshLocked() }
    }

    private fun refreshLocked(): UpdateDownloadState {
        val record = record() ?: return UpdateDownloadState()
        val installedDownload = preferences.getLong("verified_version_code", 0)
        if (installedDownload > 0 && installedDownload <= installedVersionCode()) {
            cancelLocked()
            return UpdateDownloadState()
        }
        val asset = asset(record)
        val taskId = record.getLong("id")
        return manager.query(DownloadManager.Query().setFilterById(taskId))?.use { cursor ->
            if (!cursor.moveToFirst()) return@use UpdateDownloadState(asset = asset, message = "下载任务已失效，请重新下载")
            fun number(column: String) = cursor.getLong(cursor.getColumnIndexOrThrow(column))
            val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val reasonIdx = cursor.getColumnIndex(DownloadManager.COLUMN_REASON)
            val reason = if (reasonIdx >= 0) cursor.getInt(reasonIdx) else 0
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val file = downloadFile(record)
                    val stamp = Triple(file.absolutePath, file.length(), file.lastModified())
                    if (verifiedFile != stamp) {
                        verifiedPackage = validPackage(file, asset.size)
                        verifiedFile = stamp
                    }
                    if (!verifiedPackage) return@use UpdateDownloadState(asset = asset, message = "安装包校验失败，请重新下载")
                    UpdateDownloadState(asset = asset, ready = true, message = "下载完成，可以安装", downloadId = taskId)
                }
                DownloadManager.STATUS_FAILED -> UpdateDownloadState(asset = asset, message = failureMessage(reason))
                else -> {
                    val total = number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    val done = number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    UpdateDownloadState(asset = asset, downloading = true,
                        progress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null,
                        message = if (status == DownloadManager.STATUS_PAUSED)
                            pauseMessage(reason) else "正在下载",
                        downloadId = taskId)
                }
            }
        } ?: UpdateDownloadState(asset = asset, message = "无法读取下载任务，请重试")
    }

    suspend fun cancel() = withContext(Dispatchers.IO) {
        mutex.withLock { cancelLocked() }
    }

    private fun cancelLocked() {
        record()?.let {
            runCatching { manager.remove(it.getLong("id")) }
            runCatching { downloadFile(it).delete() }
        }
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { root ->
            File(root, "updates").listFiles()?.filter { it.isFile && it.name.endsWith(".apk") }?.forEach { it.delete() }
        }
        preferences.edit().remove("record").remove("verified_version_code").commit()
        verifiedFile = null
        verifiedPackage = false
    }

    private fun failureMessage(reason: Int): String = when (reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "下载失败：存储空间不足"
        DownloadManager.ERROR_HTTP_DATA_ERROR, DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> "下载失败：网络传输异常，请重试"
        DownloadManager.ERROR_CANNOT_RESUME -> "下载失败：无法继续下载，请重试"
        else -> "下载失败，请重试"
    }

    private fun pauseMessage(reason: Int): String = when (reason) {
        DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "下载已暂停，等待网络连接"
        DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "下载已暂停，等待 Wi-Fi 网络"
        else -> "下载已暂停，等待网络恢复"
    }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    suspend fun installationIntent(): Intent = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(refreshLocked().ready)
            if (!canInstall()) {
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            } else {
                val uri = requireNotNull(manager.getUriForDownloadedFile(requireNotNull(record()).getLong("id")))
                require(uri.scheme == "content")
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun record(): JSONObject? {
        val raw = preferences.getString("record", null) ?: return null
        return runCatching {
            JSONObject(raw).also {
                it.getLong("id"); it.getString("file"); it.getString("version")
                it.getString("name"); it.getString("url"); it.getLong("size")
            }
        }.getOrElse {
            preferences.edit().remove("record").remove("verified_version_code").commit()
            null
        }
    }
    private fun asset(record: JSONObject) = UpdateAsset(record.getString("version"), record.getString("name"),
        record.getString("url"), record.getLong("size"))
    private fun downloadFile(record: JSONObject): File {
        val root = requireNotNull(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS))
        val file = File(root, record.getString("file")).canonicalFile
        require(file.parentFile == File(root, "updates").canonicalFile)
        return file
    }

    @Suppress("DEPRECATION")
    private fun installedVersionCode() = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    @Suppress("DEPRECATION")
    private fun validPackage(file: File, expectedSize: Long): Boolean {
        if (!file.isFile || file.length() != expectedSize) return false
        val pm = context.packageManager
        val apk = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES) ?: return false
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (apk.packageName != context.packageName || apk.longVersionCode <= installed.longVersionCode) return false
        val candidate = apk.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val trusted = installed.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val valid = candidate.isNotEmpty() && candidate == trusted
        if (valid) preferences.edit().putLong("verified_version_code", apk.longVersionCode).apply()
        return valid
    }
}
