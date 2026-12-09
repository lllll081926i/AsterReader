package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.LibraryRepository
import com.example.data.remote.DavConnection
import com.example.data.remote.DavEntry
import com.example.data.remote.WebDavRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WebDavUiState(
    val connections: List<DavConnection> = emptyList(),
    val connection: DavConnection? = null,
    val path: String = "",
    val entries: List<DavEntry> = emptyList(),
    val cachedPaths: Set<String> = emptySet(),
    val busy: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    val progress: String? = null,
    val progressFraction: Float? = null,
    val editing: Boolean = false,
    val editConnection: DavConnection? = null
)

class WebDavViewModel(application: Application) : AndroidViewModel(application) {
    private val remote = WebDavRepository.get(application)
    private val library = LibraryRepository(application)
    private val _state = MutableStateFlow(WebDavUiState())
    val state = _state.asStateFlow()
    private var job: Job? = null

    private var activeImportDocId: String? = null

    init {
        refreshConnections()
        viewModelScope.launch {
            remote.downloadProgress.collect { progressMap ->
                val targetId = activeImportDocId ?: return@collect
                val progress = progressMap[targetId]
                if (progress == null) {
                    _state.update { it.copy(progressFraction = null, progress = if (it.progress?.startsWith("下载") == true || it.progress?.startsWith("已下载") == true) null else it.progress) }
                } else {
                    val (done, total) = progress
                    val fraction = if (total > 0L) (done.toFloat() / total).coerceIn(0f, 1f) else null
                    val label = if (total > 0L) {
                        "下载中 ${LibraryRepository.formatSize(done)} / ${LibraryRepository.formatSize(total)} (${((fraction ?: 0f) * 100).toInt()}%)"
                    } else {
                        "已下载 ${LibraryRepository.formatSize(done)}"
                    }
                    _state.update { it.copy(progress = label, progressFraction = fraction) }
                }
            }
        }
    }

    private fun operation(block: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null, message = null, progress = null, progressFraction = null) }
        job = viewModelScope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { _state.update { it.copy(error = safeMessage(failure)) } }
            finally { _state.update { it.copy(busy = false, progressFraction = null) } }
        }
    }

    fun refreshConnections() = operation { _state.update { it.copy(connections = remote.connections()) } }
    fun edit(connection: DavConnection? = null) {
        if (_state.value.busy) return
        _state.update { it.copy(editing = true, editConnection = connection, error = null, message = null) }
    }

    fun save(name: String, address: String, username: String, password: CharArray, allowHttp: Boolean, persist: Boolean, keepPassword: Boolean = false) {
        if (_state.value.busy) { password.fill('\u0000'); return }
        val old = _state.value.editConnection
        val id = old?.id
        operation {
            try {
                val saved = remote.save(id, name, address, username, password, allowHttp, persist, keepPassword)
                val endpointChanged = old == null || old.address != saved.address || old.username != saved.username || old.allowHttp != saved.allowHttp
                if (persist && id != null && endpointChanged) library.invalidateRemoteReadCopies(id)
                if (persist) _state.update { it.copy(connections = remote.connections(), connection = null, editing = false, editConnection = null,
                    path = "", entries = emptyList(), cachedPaths = emptySet(), message = "连接已保存") }
                else _state.update { it.copy(message = "连接成功") }
            } finally { password.fill('\u0000') }
        }
    }

    fun browse(connection: DavConnection, path: String = "") {
        if (_state.value.busy) return
        _state.update { it.copy(connection = connection, path = path, entries = emptyList(), cachedPaths = emptySet()) }
        operation {
            val items = remote.list(connection.id, path)
            val cached = remote.cachedPaths(connection.id, items)
            _state.update { it.copy(connection = connection, path = path, entries = items, cachedPaths = cached) }
        }
    }

    fun retry() { val state = _state.value; state.connection?.let { browse(it, state.path) } ?: refreshConnections() }

    fun importFile(entry: DavEntry, onOpen: (String) -> Unit = {}) {
        val connection = _state.value.connection ?: return
        val docId = WebDavRepository.documentId(connection.id, entry.path)
        operation {
            activeImportDocId = docId
            try {
                val book = library.importDocument(WebDavRepository.documentUri(connection.id, entry.path), connection.name, persist = false)
                val cached = remote.cached(connection.id, entry)
                _state.update { it.copy(message = if (book.isVaultProtected || book.isVaultEncrypted) "已在隐藏作品中，验证后可查看"
                    else "已导入《${book.title}》", cachedPaths = if (cached) it.cachedPaths + entry.path else it.cachedPaths) }
                if (!book.isVaultProtected && !book.isVaultEncrypted) onOpen(book.id)
            } finally {
                if (activeImportDocId == docId) activeImportDocId = null
            }
        }
    }

    fun scan() {
        val state = _state.value
        val connection = state.connection ?: return
        operation {
            _state.update { it.copy(progress = "正在扫描") }
            val folderName = if (state.path.isEmpty()) connection.name else Uri.decode(state.path.trimEnd('/').substringAfterLast('/'))
            val report = library.scanRepository(WebDavRepository.treeUri(connection.id, state.path), folderName, LibraryRepository.DEFAULT_SCAN_RULE) { processed, discovered ->
                _state.update { it.copy(progress = "已处理 $processed / $discovered") }
            }
            val cached = remote.cachedPaths(connection.id, state.entries)
            _state.update { it.copy(message = "已导入：${report.summary()}", cachedPaths = cached) }
        }
    }

    fun remove(connection: DavConnection) = operation {
        remote.remove(connection.id)
        library.invalidateRemoteReadCopies(connection.id)
        _state.update { it.copy(connections = remote.connections(), connection = null, entries = emptyList(), path = "", message = "连接已移除，云端文件与阅读记录保留") }
    }

    fun back(): Boolean {
        val state = _state.value
        if (state.busy) { cancel(); return true }
        if (state.editing) { _state.update { it.copy(editing = false, editConnection = null, error = null, message = null) }; return true }
        val connection = state.connection ?: return false
        if (state.path.isNotEmpty()) {
            val parent = state.path.trimEnd('/').substringBeforeLast('/', "").let { if (it.isBlank()) "" else "$it/" }
            browse(connection, parent)
        } else _state.update { it.copy(connection = null, entries = emptyList(), cachedPaths = emptySet(), error = null, message = null) }
        return true
    }

    fun cancel() { job?.cancel() }

    private fun safeMessage(failure: Exception): String = when (failure) {
        is java.io.IOException -> failure.message?.takeIf { !it.contains("://") && it.length <= 180 }
            ?: "网络读取失败，请检查网络与地址"
        is java.security.GeneralSecurityException -> "凭据无法解密，原配置未改动"
        else -> failure.message?.takeIf { !it.contains("://") && it.length <= 180 } ?: "读取失败，请刷新后重试"
    }
}
