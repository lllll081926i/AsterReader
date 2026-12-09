package com.example.ui.components

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.asterreader.core.designsystem.AsterLayout
import com.example.data.remote.UpdateDownloadState
import com.example.ui.AsterViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
fun AppUpdatePrompt(model: AsterViewModel, enabled: Boolean) {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val visible by model.showUpdate.collectAsStateWithLifecycle()
    val update by model.updateCheck.collectAsStateWithLifecycle()
    val download by model.updateDownload.collectAsStateWithLifecycle()

    // 仅在进入前台时检查一次，无下载任务时不跑后台死循环轮询；下载进行中才按 1s 刷新进度并监听系统完成广播。
    LaunchedEffect(owner, enabled) {
        if (enabled) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            model.refreshUpdateOnForeground()
        }
    }
    LaunchedEffect(owner, enabled, download.downloading) {
        if (enabled && download.downloading) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive && model.updateDownload.value.downloading) {
                delay(1_000)
                model.refreshUpdateOnForeground()
            }
        }
    }
    DisposableEffect(context, enabled, download.downloading) {
        if (!enabled || !download.downloading) {
            onDispose {}
        } else {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action == DownloadManager.ACTION_DOWNLOAD_COMPLETE) {
                        val completedId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                        val expectedId = model.updateDownload.value.downloadId
                        if (completedId > 0L && expectedId != null && completedId == expectedId) {
                            scope.launch { model.refreshUpdateOnForeground() }
                        }
                    }
                }
            }
            val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
            androidx.core.content.ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED
            )
            onDispose { runCatching { context.unregisterReceiver(receiver) } }
        }
    }

    if (enabled && visible) {
        val asset = download.asset ?: update.asset
        val sizeText = asset?.size?.takeIf { it > 0 }?.let { bytes ->
            val mb = bytes / (1024.0 * 1024.0)
            "安装包 %.1f MB".format(mb)
        }
        AlertDialog(
            onDismissRequest = model::dismissUpdate,
            title = { Text("Aster Reader ${asset?.version.orEmpty()}") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(AsterLayout.ControlSpacing)
                ) {
                    Text(
                        text = listOfNotNull("新版本已发布，可直接下载安装。", sizeText).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (update.releaseNotes.isNotBlank()) {
                        Text(
                            text = update.releaseNotes,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    UpdateDownloadStatus(download)
                }
            },
            confirmButton = { UpdateDownloadAction(download, update.asset != null,
                model::downloadUpdate, model::cancelUpdateDownload, model::installUpdate) },
            dismissButton = { TextButton(onClick = model::dismissUpdate) { Text("稍后") } }
        )
    }
}

@Composable
fun UpdateDownloadStatus(state: UpdateDownloadState) {
    state.message?.let { message ->
        Text(if (state.downloading && state.progress != null) "$message ${(state.progress!! * 100).toInt()}%" else message,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    if (state.downloading) {
        val progress = state.progress
        if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        else LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
fun UpdateDownloadAction(state: UpdateDownloadState, available: Boolean,
    onDownload: () -> Unit, onCancel: () -> Unit, onInstall: () -> Unit) {
    when {
        state.downloading -> TextButton(onClick = onCancel) { Text("取消下载") }
        state.ready -> Button(onClick = onInstall) { Text("安装更新") }
        available || state.asset != null -> Button(onClick = onDownload) {
            Text(if (state.message != null) "重新下载" else "下载更新")
        }
    }
}
