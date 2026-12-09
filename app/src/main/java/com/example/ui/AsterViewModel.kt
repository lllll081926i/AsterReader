package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.asterreader.core.database.ReaderStateEntity
import com.asterreader.core.model.ReaderViewport
import com.example.data.local.AnnotationEntity
import com.example.data.local.LibraryBackup
import com.example.data.local.LibraryRepository
import com.example.data.local.PinCredentials
import com.example.data.local.ReaderPreferences
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.example.data.local.BookEntity
import com.example.data.local.ShelfEntity
import com.example.ui.components.MainNavDestination
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SnackbarTone { INFO, SUCCESS, ERROR }

/** 扫描进度：每个文件都会变，不放进 AsterUiState 以免重组整棵 UI。 */
data class ScanProgress(val processed: Int = 0, val discovered: Int = 0)

/** Snackbar 事件：带唯一 id，保证相同文案连续出现时也能重新计时。 */
data class SnackbarEvent(val message: String, val tone: SnackbarTone, val id: Long = System.nanoTime())

enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色模式"),
    DARK("深色模式")
}

enum class ReaderLayoutMode(val label: String, val shortBadge: String) {
    VERTICAL_SCROLL("上下滚动", "滚动"),
    RTL_PAGER("右向左翻页", "右翻"),
    LTR_PAGER("左向右翻页", "左翻"),
    DUAL_PAGE("双页展开", "双页")
}

enum class LibraryLayoutMode(val label: String) {
    GRID_2("双列"),
    GRID_3("三列"),
    LIST("列表"),
    GALLERY("画廊")
}

enum class ShelvesViewMode(val label: String) {
    COLLAGE_GRID("双列"),
    COMPACT_GRID("三列"),
    HORIZONTAL_LIST("列表"),
    BOOKSHELF_ROW("展架")
}

enum class SortOption(val label: String) {
    RECENT_READ("最近阅读"),
    RECENT_ADDED("最近添加"),
    TITLE_AZ("标题 A-Z"),
    FILE_SIZE("文件大小"),
    PROGRESS("阅读进度")
}

sealed interface SubScreen {
    data class Search(val openFilterSheetInitially: Boolean = false, val initialScope: String = "全部") : SubScreen
    data class PublicationDetail(val bookId: String, val section: String? = null) : SubScreen
    data class Reader(val bookId: String, val initialPage: Int? = null) : SubScreen
    data class ShelfDetail(
        val shelfId: String,
        val title: String,
        val subtitle: String,
        val quickType: String? = null // "ALL", "FAV", "HISTORY", "BOOKMARK"
    ) : SubScreen
    data object PrivacySecuritySettings : SubScreen
    data object SeriesList : SubScreen
    data object HiddenBooks : SubScreen
    data object Settings : SubScreen
    data class SettingsSection(val section: String) : SubScreen
    data class SecuritySection(val section: String) : SubScreen
    data object ReadingStats : SubScreen
    data object Onboarding : SubScreen
}

@androidx.compose.runtime.Immutable
data class AsterUiState(
    val currentTab: MainNavDestination = MainNavDestination.LIBRARY,
    val subScreenStack: List<SubScreen> = emptyList(),
    val tabletInspectedBookId: String = "",

    // Theme & Appearance (Monet Dynamic Color 为全局默认)
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val reduceMotion: Boolean = false,
    val libraryLayoutMode: LibraryLayoutMode = LibraryLayoutMode.GRID_2,
    val shelvesViewMode: ShelvesViewMode = ShelvesViewMode.COLLAGE_GRID,
    val showRecentReading: Boolean = true,
    val showReadingStats: Boolean = true,
    val showStatsTab: Boolean = true,

    // Security & Auth
    val isAppLockEnabled: Boolean = false,
    val isAppLockedNow: Boolean = true,
    val pinHash: String = "",
    val biometricUnlockEnabled: Boolean = true,
    val pinLockedUntilMs: Long = 0L,
    val requestPinSetup: Boolean = false,
    val pendingAppLockActivation: Boolean = false,
    val settingsLoaded: Boolean = false,
    val isVaultUnlocked: Boolean = false,
    val showQuickAuthSheet: Boolean = false,
    val autoLockPolicyLabel: String = "立即锁定",
    val lockOnScreenOff: Boolean = true,
    val flagSecureEnabled: Boolean = true,
    val hideRecentsPreview: Boolean = true,

    // Library Filter & Search
    val libraryQuickStatusFilter: String = "全部",
    val searchQuery: String = "",
    val recentSearches: List<String> = emptyList(),
    val sortOption: SortOption = SortOption.RECENT_READ,
    val searchStatusFilter: String = "全部",
    val searchFormatFilters: Set<String> = emptySet(),
    val searchTagFilters: Set<String> = emptySet(),
    val searchStorageFilters: Set<String> = emptySet(),

    // Batch Selection
    val isBatchSelectionMode: Boolean = false,
    val selectedBookIds: Set<String> = emptySet(),

    // 漫画阅读设置
    val readerLayoutMode: ReaderLayoutMode = ReaderLayoutMode.VERTICAL_SCROLL,
    val smartSpreadStitch: Boolean = true,
    val volumeKeyPageTurn: Boolean = true,
    val fitModeLabel: String = "适合屏幕",
    val preloadBefore: Int = 3,
    val preloadAfter: Int = 6,
    val readerBrightness: Float = 0.95f,
    val readerShowStatusBar: Boolean = false,
    val readerPageGapDp: Int = 0,
    val readerBgMode: Int = 0,
    val readerKeepScreenOn: Boolean = false,

    // 扫描与来源
    val isScanning: Boolean = false,
    val requestDirectoryPicker: Boolean = false,
    val requestEncryptedBackupPicker: Boolean? = null,
    val encryptedBackupBusy: Boolean = false,
    val encryptedBackupError: String? = null,
    val encryptedBackupHasTarget: Boolean = false,
    val fileVaultConfigured: Boolean = false,
    val fileVaultOpen: Boolean = false,
    val fileVaultBusy: Boolean = false,
    val fileVaultError: String? = null,
    val pendingRepositoryName: String = "本地目录",
    val pendingRelocateBookId: String? = null,
    val pendingRelocateIsFolder: Boolean = false
) {
    val activeSubScreen: SubScreen?
        get() = subScreenStack.lastOrNull()

    val hasCustomPin: Boolean
        get() = pinHash.isNotBlank()

    val activeFilterCount: Int
        get() {
            var count = 0
            if (searchStatusFilter != "全部") count++
            if (searchFormatFilters.isNotEmpty()) count++
            if (searchTagFilters.isNotEmpty()) count++
            if (searchStorageFilters.isNotEmpty()) count++
            return count
        }
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class AsterViewModel(application: Application) : AndroidViewModel(application) {
    // AndroidViewModel.application 是 private，这里保留主构造参数供备份导出/导入使用
    private val appContext: Application = application
    private val repository by lazy { LibraryRepository(application) }
    private val aboutRepository = com.example.data.local.AboutRepository(application)
    private val _openSource = MutableStateFlow(com.example.data.local.OpenSourceState())
    val openSource: StateFlow<com.example.data.local.OpenSourceState> = _openSource.asStateFlow()
    private val updateRepository by lazy { com.example.data.remote.GitHubUpdateRepository() }
    private val _updateCheck = MutableStateFlow(com.example.data.remote.UpdateCheckState())
    val updateCheck = _updateCheck.asStateFlow()
    private val updateDownloads by lazy { com.example.data.remote.UpdateDownloadRepository(appContext) }
    private val _updateDownload = MutableStateFlow(com.example.data.remote.UpdateDownloadState())
    val updateDownload = _updateDownload.asStateFlow()
    private val _showUpdate = MutableStateFlow(false)
    val showUpdate = _showUpdate.asStateFlow()
    private var updateOperation: kotlinx.coroutines.Job? = null
    private var nextAutomaticUpdateCheck = 0L
    private var awaitingInstallPermission = false

    fun dismissUpdate() { _showUpdate.value = false }

    suspend fun refreshUpdateOnForeground() {
        if (updateOperation?.isActive != true) {
            try {
                val operation = updateOperation
                val state = updateDownloads.refresh()
                if (updateOperation === operation && updateOperation?.isActive != true) {
                    if (state.ready && !_updateDownload.value.ready) _showUpdate.value = true
                    _updateDownload.value = state
                }
            }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { _updateDownload.value = _updateDownload.value.copy(message = "无法读取下载任务，请重试") }
        }
        if (awaitingInstallPermission && updateDownloads.canInstall()) {
            awaitingInstallPermission = false
            installUpdate()
        }
        if (System.currentTimeMillis() >= nextAutomaticUpdateCheck) {
            val nextCheck = withContext(Dispatchers.IO) {
                val prefs = appContext.getSharedPreferences("app_update_check", 0)
                val now = System.currentTimeMillis()
                val last = prefs.getLong("last_attempt", 0)
                if (last == 0L || now < last || now - last >= 24 * 60 * 60 * 1000L) {
                    0L
                } else last + 24 * 60 * 60 * 1000L
            }
            nextAutomaticUpdateCheck = if (nextCheck == 0L) System.currentTimeMillis() + 24 * 60 * 60 * 1000L else nextCheck
            if (nextCheck == 0L) checkForUpdate()
        }
    }

    fun downloadUpdate() {
        if (updateOperation?.isActive == true) return
        val asset = _updateCheck.value.asset ?: _updateDownload.value.asset ?: return
        updateOperation = viewModelScope.launch {
            try { _updateDownload.value = updateDownloads.start(asset) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { _updateDownload.value = com.example.data.remote.UpdateDownloadState(
                asset = asset, message = "无法开始下载，请重试") }
        }
    }

    fun cancelUpdateDownload() {
        if (updateOperation?.isActive == true) return
        updateOperation = viewModelScope.launch {
            try {
                updateDownloads.cancel()
                _updateDownload.value = com.example.data.remote.UpdateDownloadState()
                if (_updateCheck.value.asset == null) _showUpdate.value = false
            }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { showSnackbar("无法取消下载，请重试") }
        }
    }

    fun installUpdate() {
        if (updateOperation?.isActive == true) return
        updateOperation = viewModelScope.launch {
            try {
                val intent = updateDownloads.installationIntent()
                awaitingInstallPermission = intent.action == android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
                appContext.startActivity(intent)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { awaitingInstallPermission = false; showSnackbar("无法打开安装界面，请重新下载后重试") }
        }
    }

    fun checkForUpdate() {
        if (_updateCheck.value.loading) return
        nextAutomaticUpdateCheck = System.currentTimeMillis() + 24 * 60 * 60 * 1000L
        _updateCheck.value = com.example.data.remote.UpdateCheckState(loading = true)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    appContext.getSharedPreferences("app_update_check", 0).edit()
                        .putLong("last_attempt", System.currentTimeMillis()).apply()
                }
                _updateCheck.value = updateRepository.check(com.example.BuildConfig.VERSION_NAME)
                if (_updateCheck.value.asset != null && !_updateDownload.value.downloading && !_updateDownload.value.ready) {
                    _showUpdate.value = true
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                _updateCheck.value = com.example.data.remote.UpdateCheckState(
                    message = "无法检查更新，请检查网络后重试", openReleases = true)
            }
        }
    }

    fun loadOpenSourceNotices() {
        if (_openSource.value.loading || _openSource.value.entries.isNotEmpty()) return
        _openSource.value = com.example.data.local.OpenSourceState(loading = true)
        viewModelScope.launch {
            try {
                _openSource.value = com.example.data.local.OpenSourceState(entries = aboutRepository.notices())
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { _openSource.value = com.example.data.local.OpenSourceState(error = "许可信息加载失败") }
        }
    }
    private val preferences = ReaderPreferences(application)
    private val pinAttempts by lazy { application.getSharedPreferences("pin_attempts", 0) }
    private val annotationMutex = Mutex()
    private val progressMutex = Mutex()

    /** 待落盘的阅读状态：页码与视口分开收集，统一节流写入。 */
    private val pendingProgress = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, String?>>()
    private val pendingViewports = java.util.concurrent.ConcurrentHashMap<String, ReaderViewport>()
    private var persistJob: kotlinx.coroutines.Job? = null
    private val cleanupScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private var scanJob: kotlinx.coroutines.Job? = null
    private var readerPreparationJob: kotlinx.coroutines.Job? = null
    private var preparingReaderBook: String? = null
    private var preparingReaderPage: Int? = null
    private var readerCleanupJob: kotlinx.coroutines.Job? = null
    private val prefetchQueue = com.example.data.local.ReaderPrefetchQueue(viewModelScope) { id, plan ->
        readerCleanupJob?.join()
        repository.prefetchPages(id, plan)
    }
    private val coverRevision = MutableStateFlow(0L)
    private val navigationRevision = java.util.concurrent.atomic.AtomicLong()
    private var backgroundAt: Long? = null
    private var backgroundLock: kotlinx.coroutines.Job? = null
    private val operationErrors = CoroutineExceptionHandler { _, _ ->
        showSnackbar("操作失败，请检查来源与可用空间")
    }

    private val _uiState = MutableStateFlow(AsterUiState())
    val uiState: StateFlow<AsterUiState> = _uiState.asStateFlow()
    private val _pendingRemoval = MutableStateFlow<List<String>>(emptyList())
    val pendingRemoval = _pendingRemoval.asStateFlow()

    private val _scanProgress = MutableStateFlow(ScanProgress())
    val scanProgress: StateFlow<ScanProgress> = _scanProgress.asStateFlow()

    private val _snackbar = MutableStateFlow<SnackbarEvent?>(null)
    val snackbar: StateFlow<SnackbarEvent?> = _snackbar.asStateFlow()

    private var pendingPostAuthAction: (() -> Unit)? = null
    private var systemAuthenticationInProgress = false
    private var authenticationGeneration = 0L
    private var pendingAuthenticationDeadline = 0L
    private var pinSetupJob: kotlinx.coroutines.Job? = null
    private var authenticationExpiry: kotlinx.coroutines.Job? = null
    private var pinFailures = 0
    private val pinVerificationMutex = Mutex()
    private var pendingExternalUri: Uri? = null
    private var encryptedBackupTarget: Uri? = null
    private var encryptedBackupJob: kotlinx.coroutines.Job? = null
    private var fileVaultJob: kotlinx.coroutines.Job? = null
    private var pendingFileVaultBook: String? = null
    private var fileVaultPickerDeadline = 0L
    private var fileVaultPickerExpiry: kotlinx.coroutines.Job? = null

    private val booksLoaded = MutableStateFlow(false)
    private val shelvesLoaded = MutableStateFlow(false)
    private val libraryRetry = MutableStateFlow(0L)
    private val _libraryLoadFailed = MutableStateFlow(false)
    val libraryLoadFailed = _libraryLoadFailed.asStateFlow()
    fun retryLibraryLoad() { _libraryLoadFailed.value = false; libraryRetry.value++ }
    val mainContentReady = combine(booksLoaded, shelvesLoaded) { books, shelves -> books && shelves }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val allBooks: StateFlow<List<BookEntity>> = uiState
        .distinctUntilChangedBy { Triple(it.settingsLoaded, it.isAppLockedNow, it.isVaultUnlocked) }
        .flatMapLatest { state ->
            when {
                !state.settingsLoaded || state.isAppLockedNow -> flowOf(emptyList())
                state.isVaultUnlocked -> repository.observeAllBooks()
                else -> repository.observePublicBooks()
            }
        }.retryWhen { cause, _ ->
            if (cause is CancellationException) throw cause
            booksLoaded.value = false
            val revision = libraryRetry.value
            _libraryLoadFailed.value = true
            libraryRetry.first { it > revision }
            true
        }.onEach { booksLoaded.value = uiState.value.settingsLoaded && !uiState.value.isAppLockedNow }
        .conflate().onCompletion { booksLoaded.value = false }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(1000, 0), emptyList())

    val allShelves: StateFlow<List<ShelfEntity>> = uiState
        .distinctUntilChangedBy { Triple(it.settingsLoaded, it.isAppLockedNow, it.isVaultUnlocked) }
        .flatMapLatest { state ->
            if (!state.settingsLoaded || state.isAppLockedNow) flowOf(emptyList())
            else repository.observeAllShelves().map { shelves ->
                shelves.map { shelf -> if (shelf.isProtected && !state.isVaultUnlocked)
                    shelf.copy(name = "已隐藏书架", subtitle = "验证身份后可见", coverUrlsCsv = "", itemCountDisplay = 0)
                else shelf }
            }
        }.retryWhen { cause, _ ->
            if (cause is CancellationException) throw cause
            shelvesLoaded.value = false
            val revision = libraryRetry.value
            _libraryLoadFailed.value = true
            libraryRetry.first { it > revision }
            true
        }.onEach { shelvesLoaded.value = uiState.value.settingsLoaded && !uiState.value.isAppLockedNow }
        .onCompletion { shelvesLoaded.value = false }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(1000, 0), emptyList())

    val allAnnotations: StateFlow<List<AnnotationEntity>> = uiState
        .distinctUntilChangedBy { it.isAppLockedNow to it.isVaultUnlocked }
        .flatMapLatest { state ->
            if (state.isAppLockedNow) flowOf(emptyList())
            else repository.observeVisibleAnnotations(state.isVaultUnlocked)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(1000, 0), emptyList())

    val allRepositories: StateFlow<List<com.example.data.local.RepositoryEntity>> = uiState
        .distinctUntilChangedBy { it.isAppLockedNow }
        .flatMapLatest { state -> if (state.isAppLockedNow) flowOf(emptyList()) else repository.observeAllRepositories() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(1000, 0), emptyList())

    /** 已隐藏数量：只暴露计数，不暴露内容，未验证也可显示入口。 */
    val hiddenCount: StateFlow<Int> = uiState
        .distinctUntilChangedBy { it.isAppLockedNow }
        .flatMapLatest { state -> if (state.isAppLockedNow) flowOf(0) else repository.observeHiddenCount() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(1000, 0), 0)

    /** 已隐藏作品：仅包含 L1 隐藏书（排除文件保险库密文壳），未解锁时为空。 */
    val hiddenBooks: StateFlow<List<BookEntity>> = uiState
        .distinctUntilChangedBy { it.isAppLockedNow to it.isVaultUnlocked }
        .flatMapLatest { state ->
            if (state.isAppLockedNow || !state.isVaultUnlocked) flowOf(emptyList())
            else repository.observeAllBooks().map { books -> books.filter { it.isVaultProtected && !it.isVaultEncrypted } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(1000, 0), emptyList())

    init {
        viewModelScope.launch {
            val backgroundAllowed = uiState.map { state ->
                state.settingsLoaded && !state.isAppLockedNow && !state.isScanning &&
                    state.activeSubScreen !is SubScreen.Reader && state.activeSubScreen !is SubScreen.PublicationDetail
            }.distinctUntilChanged()
            combine(allBooks, coverRevision, backgroundAllowed) { books, revision, allowed ->
                if (!allowed) null else revision to books.mapNotNull { book ->
                    if (book.isVaultProtected || book.isVaultEncrypted || book.sourceStatus != "AVAILABLE") null
                    else if (book.coverUrl.isNotBlank() && java.io.File(book.coverUrl.removePrefix("file://")).isFile) null
                    else "${book.id}:${book.coverPage}:${book.sourceModifiedAt}"
                }.sorted()
            }.filterNotNull().distinctUntilChanged().flowOn(Dispatchers.Default).conflate().collect {
                suspend fun awaitBackgroundSlot() {
                    uiState.first { state -> state.settingsLoaded && !state.isAppLockedNow && !state.isScanning &&
                        state.activeSubScreen !is SubScreen.Reader && state.activeSubScreen !is SubScreen.PublicationDetail }
                }
                try {
                    awaitBackgroundSlot()
                    repository.refreshMissingCovers { awaitBackgroundSlot() }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* 不阻断书库，来源恢复或重新扫描后重试。 */ }
            }
        }
        viewModelScope.launch(operationErrors) {
            try {
                pinFailures = withContext(Dispatchers.IO) { pinAttempts.getInt("failures", 0) }
                val loaded = preferences.load().copy(
                settingsLoaded = false,
                pinLockedUntilMs = withContext(Dispatchers.IO) { pinAttempts.getLong("lockedUntil", 0L) },
                fileVaultConfigured = withContext(Dispatchers.IO) { repository.fileVault.configured }
                )
                _uiState.update { state ->
                    if (navigationRevision.get() == 0L) loaded else loaded.copy(
                        currentTab = state.currentTab, subScreenStack = state.subScreenStack,
                        searchQuery = state.searchQuery
                    )
                }
                restoreNavSession()
                _uiState.update { it.copy(settingsLoaded = true) }
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                _uiState.update { it.copy(settingsLoaded = true, isAppLockEnabled = true,
                    isAppLockedNow = true) }
                showSnackbar("无法读取设置，请先验证身份", SnackbarTone.ERROR)
                return@launch
            }
            uiState.filter { it.settingsLoaded }.distinctUntilChangedBy { state ->
                listOf(state.isAppLockEnabled, state.themeMode, state.reduceMotion, state.libraryLayoutMode,
                    state.shelvesViewMode, state.showRecentReading, state.showReadingStats, state.showStatsTab, state.readerLayoutMode,
                    state.autoLockPolicyLabel, state.lockOnScreenOff, state.flagSecureEnabled,
                    state.hideRecentsPreview, state.volumeKeyPageTurn, state.smartSpreadStitch,
                    state.fitModeLabel, state.preloadBefore, state.preloadAfter, state.readerBrightness,
                    state.readerShowStatusBar, state.readerPageGapDp, state.readerBgMode, state.readerKeepScreenOn,
                    state.pinHash, state.biometricUnlockEnabled, state.recentSearches)
            }.debounce(200).collect {
                try { preferences.save(it) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { showSnackbar("设置保存失败") }
            }
        }
    }

    /**
     * 进程重建后回到离开时的位置：恢复主 tab、整个子页面栈与搜索词（30 分钟内有效）。
     * 应用锁开启时不恢复（先验证身份，避免绕过锁直接看到阅读内容）。
     */
    private suspend fun restoreNavSession() {
        if (navigationRevision.get() != 0L) return
        if (_uiState.value.isAppLockEnabled) return
        val session = runCatching { preferences.loadSession() }.getOrNull() ?: return
        if (System.currentTimeMillis() - session.savedAt > NAV_SESSION_WINDOW_MS) return
        val tab = MainNavDestination.entries.firstOrNull { it.name == session.tab } ?: return

        // 兼容旧版只保存「阅读中的书」的会话
        val restored = decodeNavStack(session.stackEncoding).ifEmpty {
            session.legacyBookId?.let { listOf(SubScreen.Reader(it)) }.orEmpty()
        }
        // 丢掉指向已删除作品的子页面，避免恢复出一排「作品不可用」
        val valid = restored.filterNot { screen ->
            if (screen is SubScreen.SettingsSection && screen.section in setOf("reading", "diagnostics")) return@filterNot true
            val bookId = when (screen) {
                is SubScreen.PublicationDetail -> screen.bookId
                is SubScreen.Reader -> screen.bookId
                else -> null
            }
            bookId != null && runCatching { repository.getBookById(bookId) }.getOrNull() == null
        }
        _uiState.update { state ->
            if (navigationRevision.get() != 0L) state else state.copy(
                currentTab = if (valid.any { screen -> screen is SubScreen.Reader } ||
                    tab == MainNavDestination.STATS && !state.showStatsTab) MainNavDestination.LIBRARY else tab,
                subScreenStack = valid,
                searchQuery = session.searchQuery
            )
        }
    }

    // 书库搜索输入走节流，避免高频打字每次触发 IO 与偏好写入。
    private var navSessionJob: kotlinx.coroutines.Job? = null

    /** 记录导航快照，供进程重建后恢复。 */
    private fun recordNavSession(delayMs: Long = 0L) {
        navigationRevision.incrementAndGet()
        navSessionJob?.cancel()
        navSessionJob = viewModelScope.launch {
            if (delayMs > 0L) kotlinx.coroutines.delay(delayMs)
            val state = _uiState.value
            runCatching {
                preferences.saveSession(
                    tab = state.currentTab.name,
                    stackEncoding = if (state.fileVaultOpen) "" else encodeNavStack(state.subScreenStack),
                    searchQuery = if (state.fileVaultOpen) "" else state.searchQuery
                )
            }
        }
    }

    /** 子页面栈用 URL-safe Base64 编码参数，避免分隔符与书名/标签冲突。 */
    private fun encodeNavStack(stack: List<SubScreen>): String = stack.joinToString("\n") { screen ->
        when (screen) {
            is SubScreen.Search -> "SEARCH|${if (screen.openFilterSheetInitially) 1 else 0}|${navEnc(screen.initialScope)}"
            is SubScreen.PublicationDetail -> "DETAIL|${navEnc(screen.bookId)}|${navEnc(screen.section.orEmpty())}"
            is SubScreen.Reader -> "READER|${navEnc(screen.bookId)}|-1"
            is SubScreen.SettingsSection -> "SETTINGS_SECTION|${navEnc(screen.section)}"
            is SubScreen.SecuritySection -> "SECURITY_SECTION|${navEnc(screen.section)}"
            is SubScreen.ShelfDetail -> listOf(
                "SHELF", navEnc(screen.shelfId), navEnc(screen.title),
                navEnc(screen.subtitle), navEnc(screen.quickType.orEmpty())
            ).joinToString("|")
            SubScreen.PrivacySecuritySettings -> "PRIVACY"
            SubScreen.SeriesList -> "SERIES"
            SubScreen.HiddenBooks -> "HIDDEN"
            SubScreen.Settings -> "SETTINGS"
            SubScreen.ReadingStats -> "STATS"
            SubScreen.Onboarding -> "ONBOARDING"
        }
    }

    private fun decodeNavStack(raw: String): List<SubScreen> =
        raw.split('\n').filter { it.isNotBlank() }.mapNotNull { line ->
            runCatching {
                val parts = line.split('|')
                when (parts[0]) {
                    "SEARCH" -> SubScreen.Search(parts.getOrNull(1) == "1", navDec(parts.getOrElse(2) { "" }))
                    "DETAIL" -> SubScreen.PublicationDetail(navDec(parts[1]), parts.getOrNull(2)?.let(::navDec)?.ifBlank { null })
                    "READER" -> SubScreen.Reader(
                        navDec(parts[1]), parts.getOrNull(2)?.toIntOrNull()?.takeIf { it > 0 }
                    )
                    "SHELF" -> SubScreen.ShelfDetail(
                        navDec(parts[1]), navDec(parts[2]), navDec(parts[3]),
                        parts.getOrNull(4)?.takeIf { it.isNotBlank() }?.let(::navDec)
                    )
                    "PRIVACY" -> SubScreen.PrivacySecuritySettings
                    "SERIES" -> SubScreen.SeriesList
                    "HIDDEN" -> SubScreen.HiddenBooks
                    "SETTINGS" -> SubScreen.Settings
                    "SETTINGS_SECTION" -> SubScreen.SettingsSection(navDec(parts[1]))
                    "SECURITY_SECTION" -> SubScreen.SecuritySection(navDec(parts[1]))
                    "STATS" -> SubScreen.ReadingStats
                    "ONBOARDING" -> SubScreen.Onboarding
                    else -> null
                }
            }.getOrNull()
        }

    private fun navEnc(value: String): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun navDec(value: String): String =
        String(java.util.Base64.getUrlDecoder().decode(value), Charsets.UTF_8)

    suspend fun renderPage(id: String, page: Int, maxPixels: Int = LibraryRepository.DEFAULT_PAGE_PIXELS): android.graphics.Bitmap {
        readerCleanupJob?.join()
        return repository.renderPage(id, page, maxPixels)
    }

    fun cachedPage(book: BookEntity, page: Int, maxPixels: Int): android.graphics.Bitmap? {
        val state = _uiState.value
        if (state.isAppLockedNow || (book.isVaultProtected && !state.isVaultUnlocked)) return null
        return repository.cachedPage(book, page, maxPixels)
    }

    fun cachedPageSize(book: BookEntity, page: Int): Pair<Int, Int>? {
        val state = _uiState.value
        if (state.isAppLockedNow || (book.isVaultProtected && !state.isVaultUnlocked)) return null
        return repository.cachedPageSize(book, page)
    }

    suspend fun prepareReadingIndex(bookId: String): BookEntity {
        readerCleanupJob?.join()
        return repository.ensureReadingIndex(bookId)
    }

    suspend fun renderPageRegion(
        id: String,
        page: Int,
        topFraction: Float,
        bottomFraction: Float,
        maxPixels: Int = LibraryRepository.ZOOMED_PAGE_PIXELS
    ) = repository.renderPageRegion(id, page, topFraction, bottomFraction, maxPixels)

    /** 预取相邻页；失败静默，不影响阅读。 */
    fun setPreloadBefore(pages: Int) { _uiState.update { it.copy(preloadBefore = pages.coerceIn(0, 16)) } }
    fun setPreloadAfter(pages: Int) { _uiState.update { it.copy(preloadAfter = pages.coerceIn(0, 16)) } }

    fun prefetchPages(id: String, pages: List<Int>, visiblePage: Int) = prefetchQueue.update(id, pages, visiblePage)

    fun prepareReaderFromDetail(bookId: String, page: Int) {
        val state = _uiState.value
        if (!state.settingsLoaded || state.isAppLockedNow) return
        if (preparingReaderBook == bookId && preparingReaderPage == page && readerPreparationJob?.isActive == true) return
        readerPreparationJob?.cancel()
        preparingReaderBook = bookId
        preparingReaderPage = page
        val cleanup = readerCleanupJob
        readerPreparationJob = viewModelScope.launch {
            try {
                cleanup?.join()
                val current = _uiState.value
                if (!current.isAppLockedNow) repository.prepareReading(bookId, page, current.isVaultUnlocked)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* 预读失败不阻断详情，阅读页仍可正常重试。 */ }
        }
    }

    fun leaveReaderPreparation(bookId: String) {
        if (preparingReaderBook != bookId) return
        val reader = _uiState.value.activeSubScreen as? SubScreen.Reader
        // 详情切到同一本阅读时交接已有任务和缓存，不能在旧页面销毁时取消它。
        if (reader?.bookId == bookId && !_uiState.value.isAppLockedNow) return
        val preparation = readerPreparationJob
        preparation?.cancel()
        val cleanup = readerCleanupJob
        preparingReaderBook = null
        preparingReaderPage = null
        readerCleanupJob = cleanupScope.launch {
            cleanup?.join()
            preparation?.join()
            runCatching { repository.closeReadSession(bookId) }
        }
    }

    fun observeChapters(bookId: String) = uiState
        .distinctUntilChangedBy { Triple(it.settingsLoaded, it.isAppLockedNow, it.isVaultUnlocked) }
        .flatMapLatest { state ->
            if (!state.settingsLoaded || state.isAppLockedNow) flowOf(emptyList())
            else repository.observeAccessibleBookById(bookId, state.isVaultUnlocked).flatMapLatest { book ->
                if (book == null) flowOf(emptyList()) else repository.observeChaptersForBook(bookId)
            }
        }

    fun observeBookAnnotations(bookId: String) = uiState
        .distinctUntilChangedBy { Triple(it.settingsLoaded, it.isAppLockedNow, it.isVaultUnlocked) }
        .flatMapLatest { state ->
            if (!state.settingsLoaded || state.isAppLockedNow) flowOf(emptyList())
            else repository.observeAccessibleBookById(bookId, state.isVaultUnlocked).flatMapLatest { book ->
                if (book == null) flowOf(emptyList()) else repository.observeAnnotationsForBook(bookId)
            }
        }

    fun observeReaderState(bookId: String) = repository.observeReaderState(bookId)

    suspend fun loadReaderState(bookId: String): ReaderStateEntity? = repository.readerState(bookId)

    // ========================================================================
    // Navigation & Backstack
    // ========================================================================
    fun selectMainTab(tab: MainNavDestination) {
        if (tab == MainNavDestination.STATS && !_uiState.value.showStatsTab) return
        _uiState.update {
            it.copy(
                currentTab = tab,
                subScreenStack = emptyList(),
                isBatchSelectionMode = false,
                selectedBookIds = emptySet()
            )
        }
        recordNavSession()
    }

    fun pushSubScreen(screen: SubScreen) {
        _uiState.update { state ->
            if (state.subScreenStack.lastOrNull() == screen) state
            else state.copy(subScreenStack = state.subScreenStack + screen)
        }
        recordNavSession()
    }

    fun popSubScreen(): Boolean {
        val current = _uiState.value
        if (current.isBatchSelectionMode) {
            exitBatchSelection()
            return true
        }
        if (current.subScreenStack.isNotEmpty()) {
            _uiState.update { it.copy(subScreenStack = it.subScreenStack.dropLast(1)) }
            recordNavSession()
            return true
        }
        if (current.currentTab != MainNavDestination.LIBRARY) {
            _uiState.update { it.copy(currentTab = MainNavDestination.LIBRARY) }
            recordNavSession()
            return true
        }
        return false
    }

    fun inspectBookOnTablet(bookId: String) {
        val book = allBooks.value.find { it.id == bookId }
        if (book != null && book.isVaultProtected && !_uiState.value.isVaultUnlocked) {
            requestVaultUnlock { _uiState.update { it.copy(tabletInspectedBookId = bookId) } }
        } else {
            _uiState.update { it.copy(tabletInspectedBookId = bookId) }
        }
    }

    fun openBookDetail(bookId: String) {
        val book = allBooks.value.find { it.id == bookId }
        if (book?.isVaultEncrypted == true && !_uiState.value.fileVaultOpen) {
            pendingFileVaultBook = bookId
            pushSubScreen(SubScreen.SettingsSection("fileVault")); return
        }
        if (book != null && book.isVaultProtected && !_uiState.value.isVaultUnlocked) {
            requestVaultUnlock {
                _uiState.update { it.copy(tabletInspectedBookId = bookId) }
                pushSubScreen(SubScreen.PublicationDetail(bookId))
            }
        } else {
            _uiState.update { it.copy(tabletInspectedBookId = bookId) }
            pushSubScreen(SubScreen.PublicationDetail(bookId))
        }
    }

    fun openBookReader(bookId: String, initialPage: Int? = null, preferDualPageOnTablet: Boolean = false) {
        val book = allBooks.value.find { it.id == bookId }
        if (book?.isVaultEncrypted == true && !_uiState.value.fileVaultOpen) {
            pendingFileVaultBook = bookId
            pushSubScreen(SubScreen.SettingsSection("fileVault")); return
        }
        val launchReader = {
            if (preparingReaderBook == bookId && initialPage != null && initialPage != preparingReaderPage) {
                readerPreparationJob?.cancel()
            }
            pushSubScreen(SubScreen.Reader(bookId, initialPage))
        }
        if (book != null && book.isVaultProtected && !_uiState.value.isVaultUnlocked) {
            requestVaultUnlock(launchReader)
        } else {
            launchReader()
        }
    }

    /**
     * L1 隐藏：只改变可见性，文件保持原样。隐藏后立即关闭该作品相关的详情/阅读页，
     * 避免「隐藏了但还停在书里」。
     */
    fun setBookHidden(bookId: String, hidden: Boolean) {
        if (hidden && !_uiState.value.hasCustomPin) {
            _uiState.update { it.copy(requestPinSetup = true) }
            pushSubScreen(SubScreen.PrivacySecuritySettings)
            showSnackbar("请先设置 PIN，再隐藏作品")
            return
        }
        if (!hidden && !_uiState.value.isVaultUnlocked) {
            requestVaultUnlock { setBookHidden(bookId, false) }
            return
        }
        viewModelScope.launch(operationErrors) {
            runCatching { repository.setBookHidden(bookId, hidden) }
                .onFailure { showSnackbar(it.message ?: "操作失败"); return@launch }
            if (hidden) {
                _uiState.update { state ->
                    state.copy(
                        subScreenStack = state.subScreenStack.filterNot { screen ->
                            (screen is SubScreen.PublicationDetail && screen.bookId == bookId) ||
                                (screen is SubScreen.Reader && screen.bookId == bookId)
                        }
                    )
                }
            }
            recordNavSession()
            showSnackbar(if (hidden) "已隐藏" else "已取消隐藏")
        }
    }

    fun openHiddenBooks() {
        if (!_uiState.value.hasCustomPin && !canUseBiometrics()) {
            _uiState.update { it.copy(requestPinSetup = true) }
            pushSubScreen(SubScreen.PrivacySecuritySettings)
            showSnackbar("请先设置 PIN 再查看隐藏作品")
            return
        }
        requestVaultUnlock { pushSubScreen(SubScreen.HiddenBooks) }
    }

    private fun canUseBiometrics(): Boolean =
        _uiState.value.biometricUnlockEnabled &&
            com.example.data.local.SystemBiometrics.availability(appContext) == com.example.data.local.SystemBiometrics.Availability.READY

    fun openSearch(openFilterInitially: Boolean = false, initialQuery: String? = null, initialScope: String = "全部") {
        _uiState.update { state ->
            state.copy(
                searchQuery = initialQuery ?: state.searchQuery,
                subScreenStack = state.subScreenStack + SubScreen.Search(openFilterInitially, initialScope)
            )
        }
        recordNavSession()
    }

    // ========================================================================
    // Security & System Authentication
    // ========================================================================
    fun lockAppImmediately() {
        authenticationGeneration++
        pinSetupJob?.cancel()
        authenticationExpiry?.cancel()
        encryptedBackupJob?.cancel()
        fileVaultJob?.cancel()
        pendingFileVaultBook = null
        repository.lockFileVault()
        fileVaultPickerDeadline = 0L
        fileVaultPickerExpiry?.cancel()
        encryptedBackupTarget = null
        _pendingRemoval.value = emptyList()
        val hiddenIds = allBooks.value.filter { it.isVaultProtected || it.isVaultEncrypted }.map { it.id }.toSet()
        hiddenIds.forEach { pendingProgress.remove(it); pendingViewports.remove(it) }
        releaseReaderResources()
        systemAuthenticationInProgress = false
        pendingPostAuthAction = null
        _uiState.update { state -> state.copy(isAppLockedNow = state.isAppLockEnabled, isVaultUnlocked = false,
            showQuickAuthSheet = false, encryptedBackupHasTarget = false, encryptedBackupError = null,
            fileVaultOpen = false, fileVaultError = null,
            subScreenStack = if (state.isAppLockEnabled) emptyList() else state.subScreenStack.filterNot { screen ->
                screen is SubScreen.HiddenBooks || screen is SubScreen.Reader && screen.bookId in hiddenIds ||
                    screen is SubScreen.PublicationDetail && screen.bookId in hiddenIds
            },
            tabletInspectedBookId = if (state.isAppLockEnabled || state.tabletInspectedBookId in hiddenIds) "" else state.tabletInspectedBookId,
            selectedBookIds = emptySet(), isBatchSelectionMode = false,
            searchQuery = if (state.isVaultUnlocked) "" else state.searchQuery) }
        _snackbar.value = null
    }

    fun verifyPin(input: String): Boolean {
        val hash = _uiState.value.pinHash
        return hash.isNotBlank() && PinCredentials.verify(input, hash)
    }

    fun setCustomPin(pin: String) {
        if (_uiState.value.hasCustomPin) {
            requestFreshAuthentication { applyCustomPin(pin) }
            return
        }
        applyCustomPin(pin)
    }

    private fun applyCustomPin(pin: String) {
        val sanitized = pin.trim()
        if (sanitized.isEmpty()) {
            showSnackbar("安全凭据不可清空；请输入新的 PIN 码", SnackbarTone.ERROR)
            return
        }
        if (sanitized.isNotEmpty() && (sanitized.length !in 4..8 || !sanitized.all(Char::isDigit))) {
            showSnackbar("PIN 码需为 4–8 位数字", SnackbarTone.ERROR)
            return
        }
        val activate = _uiState.value.pendingAppLockActivation && sanitized.isNotEmpty()
        pinSetupJob?.cancel()
        pinSetupJob = viewModelScope.launch(operationErrors) {
            val hash = withContext(Dispatchers.Default) { PinCredentials.hash(sanitized) }
            val next = _uiState.value.copy(pinHash = hash, requestPinSetup = false,
                pendingAppLockActivation = false,
                isAppLockEnabled = if (activate) true else _uiState.value.isAppLockEnabled)
            preferences.save(next)
            _uiState.update {
                it.copy(
                    pinHash = hash,
                    requestPinSetup = false,
                    pendingAppLockActivation = false,
                    isAppLockEnabled = if (activate) true else it.isAppLockEnabled
                )
            }
            pinFailures = 0
            _uiState.update { it.copy(pinLockedUntilMs = 0L) }
            withContext(Dispatchers.IO) { pinAttempts.edit().clear().commit() }
            if (_uiState.value.activeSubScreen == SubScreen.SecuritySection("pin")) popSubScreen()
            if (activate) {
                showSnackbar("应用 PIN 已设置，应用锁已开启", SnackbarTone.SUCCESS)
            } else {
                showSnackbar(
                    "应用 PIN 已更新",
                    SnackbarTone.SUCCESS
                )
            }
        }
    }

    fun setBiometricUnlockEnabled(enabled: Boolean) {
        if (!enabled && _uiState.value.biometricUnlockEnabled) requestFreshAuthentication {
            _uiState.update { it.copy(biometricUnlockEnabled = false) }
        } else _uiState.update { it.copy(biometricUnlockEnabled = enabled) }
    }

    fun consumePinSetupRequest() {
        _uiState.update { it.copy(requestPinSetup = false) }
    }

    /** 用户放弃设置 PIN 时撤销待开启状态。 */
    fun cancelPendingAppLockActivation() {
        pinSetupJob?.cancel()
        _uiState.update { it.copy(pendingAppLockActivation = false) }
    }

    /** 开始一次解锁尝试：PIN 与系统生物识别都走这个入口，杜绝「凭空解锁」。 */
    fun beginUnlockAttempt() { systemAuthenticationInProgress = true }

    fun cancelUnlockAttempt() { systemAuthenticationInProgress = false; authenticationGeneration++ }

    fun pinLockRemainingSeconds(): Long =
        ((_uiState.value.pinLockedUntilMs - System.currentTimeMillis() + 999L) / 1000L).coerceAtLeast(0L)

    /** PIN 解锁：连续 5 次失败后冷却 30 秒，失败计数和截止时间跨进程保存。 */
    suspend fun unlockWithPin(pin: String): Boolean = pinVerificationMutex.withLock { unlockWithPinSerial(pin) }

    private suspend fun unlockWithPinSerial(pin: String): Boolean {
        if (!systemAuthenticationInProgress) return false
        if (pinLockRemainingSeconds() > 0) return false
        val hash = _uiState.value.pinHash
        val generation = authenticationGeneration
        val matches = withContext(Dispatchers.Default) { hash.isNotBlank() && PinCredentials.verify(pin, hash) }
        if (!systemAuthenticationInProgress || generation != authenticationGeneration || hash != _uiState.value.pinHash) return false
        if (!matches) {
            pinFailures++
            if (pinFailures >= MAX_PIN_ATTEMPTS) {
                pinFailures = 0
                val tier = withContext(Dispatchers.IO) { pinAttempts.getInt("tier", 0) }.coerceIn(0, 7)
                val delay = minOf(3_600_000L, PIN_LOCKOUT_MS shl tier)
                withContext(Dispatchers.IO) { pinAttempts.edit().putInt("tier", tier + 1).commit() }
                _uiState.update { it.copy(pinLockedUntilMs = System.currentTimeMillis() + delay) }
                showSnackbar("尝试次数过多，请 ${delay / 1000} 秒后重试", SnackbarTone.ERROR)
            }
            withContext(Dispatchers.IO) { pinAttempts.edit().putInt("failures", pinFailures)
                .putLong("lockedUntil", _uiState.value.pinLockedUntilMs).commit() }
            return false
        }
        pinFailures = 0
        if (PinCredentials.needsUpgrade(hash)) {
            val upgraded = withContext(Dispatchers.Default) { PinCredentials.hash(pin) }
            if (!systemAuthenticationInProgress || generation != authenticationGeneration) return false
            preferences.save(_uiState.value.copy(pinHash = upgraded))
            if (!systemAuthenticationInProgress || generation != authenticationGeneration) return false
            _uiState.update { it.copy(pinHash = upgraded) }
        }
        _uiState.update { it.copy(pinLockedUntilMs = 0L) }
        withContext(Dispatchers.IO) { pinAttempts.edit().clear().commit() }
        if (!systemAuthenticationInProgress || generation != authenticationGeneration) return false
        return performUnlock()
    }

    fun unlockAppAndVault() {
        if (!systemAuthenticationInProgress) return
        performUnlock()
    }

    /** 验证通过后的统一状态跃迁，避免 PIN / 生物识别 / 系统凭据三条路径各自改状态。 */
    private fun performUnlock(): Boolean {
        authenticationExpiry?.cancel()
        systemAuthenticationInProgress = false
        backgroundAt = null
        val action = pendingPostAuthAction
        pendingPostAuthAction = null
        _uiState.update {
            it.copy(
                isAppLockedNow = false, isVaultUnlocked = true, showQuickAuthSheet = false
            )
        }
        _snackbar.value = null
        if (SystemClock.elapsedRealtime() <= pendingAuthenticationDeadline) action?.invoke()
        pendingExternalUri?.let { uri ->
            pendingExternalUri = null
            importExternalDocument(uri)
        }
        return true
    }

    fun requestVaultUnlock(onUnlocked: (() -> Unit)? = null) {
        if (_uiState.value.isVaultUnlocked && !_uiState.value.isAppLockedNow) { onUnlocked?.invoke(); return }
        pendingPostAuthAction = onUnlocked
        pendingAuthenticationDeadline = SystemClock.elapsedRealtime() + 120_000L
        _uiState.update { it.copy(showQuickAuthSheet = true) }
    }

    fun dismissQuickAuthSheet() {
        authenticationExpiry?.cancel()
        authenticationGeneration++
        systemAuthenticationInProgress = false
        pendingPostAuthAction = null
        _uiState.update { it.copy(showQuickAuthSheet = false) }
        onForeground(false)
    }

    fun onSystemAuthenticationStarted() { systemAuthenticationInProgress = true }

    fun onSystemAuthenticationFailed() {
        authenticationGeneration++
        pendingPostAuthAction = null
        systemAuthenticationInProgress = false
        _uiState.update { it.copy(showQuickAuthSheet = false) }
        onForeground(false)
    }

    fun lockVaultSession() { lockAppImmediately() }

    fun openFileVault(password: CharArray, create: Boolean) {
        fileVaultOperation(password) {
            try { repository.initializeOrUnlockFileVault(password, create) }
            catch (failure: Throwable) { repository.lockFileVault(); throw failure }
            _uiState.update { it.copy(fileVaultConfigured = true, fileVaultOpen = true, isVaultUnlocked = true) }
            val pending = pendingFileVaultBook
            if (pending != null && _uiState.value.activeSubScreen == SubScreen.SettingsSection("fileVault")) {
                pendingFileVaultBook = null
                popSubScreen(); openBookDetail(pending)
            }
        }
    }

    fun generateFileVaultPassword(consume: (String) -> Unit) {
        val generated = com.asterreader.core.vault.VaultPassword.generate()
        try { consume(generated.concatToString()) } finally { generated.fill('\u0000') }
    }

    fun beginEncryptBook(bookId: String) {
        if (_uiState.value.fileVaultBusy) return
        pendingFileVaultBook = bookId
        pushSubScreen(SubScreen.SettingsSection("fileEncrypt"))
    }

    fun encryptPendingBook() {
        val id = pendingFileVaultBook ?: return
        fileVaultOperation {
            repository.encryptBookFile(id)
            _uiState.update { it.copy(recentSearches = emptyList(), searchQuery = "") }
            preferences.save(_uiState.value)
            pendingFileVaultBook = null
            popSubScreen()
            showSnackbar("已加密，原文件仍保留", SnackbarTone.SUCCESS)
        }
    }

    fun exportFileVaultBook(bookId: String, uri: Uri, password: CharArray) {
        fileVaultOperation(password) {
            repository.exportEncryptedBook(bookId, uri, password)
            showSnackbar("已加密导出", SnackbarTone.SUCCESS)
        }
    }

    fun restoreFileVaultBook(uri: Uri, password: CharArray) {
        fileVaultOperation(password) {
            repository.restoreEncryptedBook(uri, password)
            showSnackbar("已恢复到保险库", SnackbarTone.SUCCESS)
        }
    }

    fun changeFileVaultPassword(current: CharArray, password: CharArray) {
        if (_uiState.value.fileVaultBusy || _uiState.value.isAppLockedNow) { current.fill('\u0000'); password.fill('\u0000'); return }
        fileVaultOperation(password) {
            try { repository.changeFileVaultPassword(current, password) } finally { current.fill('\u0000') }
            showSnackbar("口令已修改；已导出的文件仍用原口令", SnackbarTone.SUCCESS)
        }
    }

    fun verifyFileVault() = fileVaultOperation {
        repository.verifyFileVault()
        showSnackbar("全部文件校验通过", SnackbarTone.SUCCESS)
    }

    fun closeFileVault() { repository.lockFileVault(); _uiState.update { it.copy(fileVaultOpen = false) }; lockAppImmediately() }
    fun cancelFileVaultOperation() { fileVaultJob?.cancel() }
    fun beginFileVaultPicker() {
        fileVaultPickerDeadline = SystemClock.elapsedRealtime() + 120_000L
        fileVaultPickerExpiry?.cancel()
        fileVaultPickerExpiry = viewModelScope.launch { kotlinx.coroutines.delay(120_000L); lockAppImmediately() }
    }
    fun endFileVaultPicker(): Boolean {
        val valid = SystemClock.elapsedRealtime() <= fileVaultPickerDeadline && _uiState.value.fileVaultOpen
        fileVaultPickerDeadline = 0L; fileVaultPickerExpiry?.cancel(); backgroundLock?.cancel(); backgroundAt = null
        return valid
    }

    private fun fileVaultOperation(password: CharArray? = null, action: suspend () -> Unit) {
        if (_uiState.value.fileVaultBusy || _uiState.value.isAppLockedNow) { password?.fill('\u0000'); return }
        val generation = authenticationGeneration
        _uiState.update { it.copy(fileVaultBusy = true, fileVaultError = null) }
        fileVaultJob = viewModelScope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (generation == authenticationGeneration) _uiState.update { it.copy(fileVaultError =
                    if (failure is com.example.data.local.vault.VaultCooldownException) "尝试过多，请 ${failure.seconds} 秒后重试"
                    else "操作失败：请检查口令、文件与可用空间。连续失败会延长等待。") }
            } finally {
                password?.fill('\u0000')
                val configured = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { repository.fileVault.configured }
                _uiState.update { it.copy(fileVaultBusy = false, fileVaultConfigured = configured) }
            }
        }
    }

    fun setAppLockEnabled(enabled: Boolean) {
        if (!enabled && _uiState.value.isAppLockEnabled) {
            requestFreshAuthentication { applyAppLockEnabled(false) }
            return
        }
        applyAppLockEnabled(enabled)
    }

    private fun requestFreshAuthentication(action: () -> Unit) {
        if (!_uiState.value.hasCustomPin && !_uiState.value.isAppLockEnabled) { action(); return }
        pendingPostAuthAction = action
        pendingAuthenticationDeadline = SystemClock.elapsedRealtime() + 120_000L
        _uiState.update { it.copy(showQuickAuthSheet = true) }
        authenticationExpiry?.cancel()
        authenticationExpiry = viewModelScope.launch {
            kotlinx.coroutines.delay(120_000L)
            pendingPostAuthAction = null
            systemAuthenticationInProgress = false
            authenticationGeneration++
            _uiState.update { it.copy(showQuickAuthSheet = false) }
            showSnackbar("验证已过期，请重新操作")
        }
    }

    private fun applyAppLockEnabled(enabled: Boolean) {
        viewModelScope.launch(operationErrors) {
            if (enabled && !_uiState.value.hasCustomPin) {
                // 绝不允许「应用锁开着却还在用默认 1234」：先设 PIN，设置成功后再真正开启
                _uiState.update {
                    it.copy(requestPinSetup = true, pendingAppLockActivation = true)
                }
                showSnackbar("先设置应用 PIN，应用锁随后开启", SnackbarTone.INFO)
                return@launch
            }
            _uiState.update {
                it.copy(
                    isAppLockEnabled = enabled,
                    isAppLockedNow = if (enabled) it.isAppLockedNow else false,
                    pendingAppLockActivation = false
                )
            }
            preferences.save(_uiState.value)
            showSnackbar(if (enabled) "应用锁已开启" else "应用锁已关闭", SnackbarTone.SUCCESS)
        }
    }

    fun onBackground() {
        endReadingSession()
        if (scanJob?.isActive == true) cancelScanning(false)
        releaseReaderResources()
        backgroundAt = SystemClock.elapsedRealtime()
        backgroundLock?.cancel()
        if (SystemClock.elapsedRealtime() < fileVaultPickerDeadline) return
        if (systemAuthenticationInProgress) return
        val timeout = lockTimeout()
        if (timeout == 0L) lockAppImmediately()
        else if (timeout != Long.MAX_VALUE) backgroundLock = viewModelScope.launch {
            kotlinx.coroutines.delay(timeout)
            lockAppImmediately()
        }
    }

    private fun lockTimeout(): Long = when (_uiState.value.autoLockPolicyLabel) {
        "30 秒后" -> 30_000L
        "1 分钟后" -> 60_000L
        "5 分钟后" -> 300_000L
        "仅息屏锁定" -> Long.MAX_VALUE
        else -> 0L
    }

    fun onForeground(deviceLocked: Boolean) {
        if (SystemClock.elapsedRealtime() < fileVaultPickerDeadline && !deviceLocked) return
        if (systemAuthenticationInProgress) return
        backgroundLock?.cancel()
        val state = _uiState.value
        val timeout = lockTimeout()
        val expired = backgroundAt?.let { SystemClock.elapsedRealtime() - it >= timeout } ?: false
        backgroundAt = null
        if (((state.lockOnScreenOff || state.fileVaultOpen) && deviceLocked) || expired) lockAppImmediately()
        if (!_uiState.value.isAppLockedNow && _uiState.value.subScreenStack.lastOrNull() is SubScreen.Reader) beginReadingSession()
    }

    fun onScreenOff() { if (_uiState.value.lockOnScreenOff || _uiState.value.fileVaultOpen) lockAppImmediately() }

    fun setAutoLockPolicyLabel(label: String) {
        val labels = listOf("立即锁定", "30 秒后", "1 分钟后", "5 分钟后", "仅息屏锁定")
        if (label !in labels) return
        if (labels.indexOf(label) > labels.indexOf(_uiState.value.autoLockPolicyLabel) &&
            (_uiState.value.hasCustomPin || _uiState.value.isAppLockEnabled)) {
            requestFreshAuthentication { _uiState.update { it.copy(autoLockPolicyLabel = label) } }
        } else _uiState.update { it.copy(autoLockPolicyLabel = label) }
    }

    fun setLockOnScreenOff(enabled: Boolean) {
        if (!enabled && _uiState.value.lockOnScreenOff) requestFreshAuthentication {
            _uiState.update { it.copy(lockOnScreenOff = false) }
        } else _uiState.update { it.copy(lockOnScreenOff = enabled) }
    }

    fun setFlagSecureEnabled(enabled: Boolean) {
        if (!enabled && _uiState.value.flagSecureEnabled) requestFreshAuthentication {
            _uiState.update { it.copy(flagSecureEnabled = false) }
        } else _uiState.update { it.copy(flagSecureEnabled = enabled) }
    }

    fun setHideRecentsPreview(enabled: Boolean) {
        if (!enabled && _uiState.value.hideRecentsPreview) requestFreshAuthentication {
            _uiState.update { it.copy(hideRecentsPreview = false) }
        } else _uiState.update { it.copy(hideRecentsPreview = enabled) }
    }

    // ========================================================================
    // Book & Library Operations
    // ========================================================================
    fun setShowRecentReading(enabled: Boolean) {
        _uiState.update { it.copy(showRecentReading = enabled) }
    }

    fun setShowStatsTab(enabled: Boolean) {
        _uiState.update { it.copy(showStatsTab = enabled,
            currentTab = if (!enabled && it.currentTab == MainNavDestination.STATS) MainNavDestination.LIBRARY else it.currentTab) }
        recordNavSession()
    }

    /** 关闭统计时同时清空计时，避免关闭前的会话继续累加。 */
    fun setShowReadingStats(enabled: Boolean) {
        if (!enabled) endReadingSession()
        _uiState.update { it.copy(showReadingStats = enabled) }
    }

    fun removeSearchHistoryItem(item: String) {
        _uiState.update { state -> state.copy(recentSearches = state.recentSearches.filter { it != item }) }
    }

    fun setLibraryQuickStatusFilter(filter: String) {
        _uiState.update { it.copy(libraryQuickStatusFilter = filter) }
    }

    fun setLibraryLayoutMode(mode: LibraryLayoutMode) {
        _uiState.update { it.copy(libraryLayoutMode = mode) }
    }

    fun cycleLibraryLayoutMode() {
        _uiState.update { state ->
            val modes = LibraryLayoutMode.entries
            state.copy(libraryLayoutMode = modes[(modes.indexOf(state.libraryLayoutMode) + 1) % modes.size])
        }
    }

    fun setShelvesViewMode(mode: ShelvesViewMode) {
        _uiState.update { it.copy(shelvesViewMode = mode) }
    }

    fun cycleShelvesViewMode() {
        _uiState.update { state ->
            val modes = ShelvesViewMode.entries
            state.copy(shelvesViewMode = modes[(modes.indexOf(state.shelvesViewMode) + 1) % modes.size])
        }
    }

    fun toggleFavorite(bookId: String) {
        viewModelScope.launch(operationErrors) {
            val book = repository.getBookById(bookId) ?: return@launch
            repository.toggleFavorite(bookId)
            showSnackbar(if (!book.isFavorite) "已加入收藏《${book.title}》" else "已取消收藏《${book.title}》")
        }
    }

    // ------------------------------------------------------------------
    // 阅读状态：节流写库，旋转/重建后可恢复
    // ------------------------------------------------------------------

    fun updateReadingProgress(bookId: String, newPage: Int, chapterTitle: String? = null) {
        pendingProgress[bookId] = newPage to chapterTitle
        schedulePersist()
    }

    fun markReadingCompleted(bookId: String) {
        viewModelScope.launch(operationErrors) {
            progressMutex.withLock { repository.markReadingCompleted(bookId) }
        }
    }

    // ========================================================================
    // 阅读时长统计
    // ========================================================================

    private val statsStore = com.example.data.local.ReadingStatsStore(application)
    private val _readingStats = kotlinx.coroutines.flow.MutableStateFlow(
        com.example.data.local.ReadingStatsStore.Summary()
    )
    val readingStats: kotlinx.coroutines.flow.StateFlow<com.example.data.local.ReadingStatsStore.Summary> =
        _readingStats
    private var readingStartedAt = 0L
    private var readingHeartbeatJob: kotlinx.coroutines.Job? = null

    fun refreshReadingStats() {
        viewModelScope.launch {
            _readingStats.value = runCatching { statsStore.read() }
                .getOrElse { com.example.data.local.ReadingStatsStore.Summary() }
        }
    }

    fun beginReadingSession(bookId: String? = null) {
        if (!_uiState.value.showReadingStats) return
        if (readingHeartbeatJob?.isActive == true) return
        if (readingStartedAt == 0L) readingStartedAt = android.os.SystemClock.elapsedRealtime()
        // 每整分钟落一次盘：进程被系统杀死时最多丢最后一分钟，而不是整段阅读时长
        readingHeartbeatJob?.cancel()
        readingHeartbeatJob = viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(60_000)
                runCatching { statsStore.record(1.0) }
            }
        }
    }

    fun endReadingSession(bookId: String? = null) {
        val currentReader = (_uiState.value.activeSubScreen as? SubScreen.Reader)?.bookId
        if (bookId != null && currentReader != null && currentReader != bookId) return
        readingHeartbeatJob?.cancel()
        readingHeartbeatJob = null
        val started = readingStartedAt
        readingStartedAt = 0L
        if (started == 0L) return
        // 心跳已按整分钟入账，这里只补最后不足一分钟的零头
        val remainder = ((android.os.SystemClock.elapsedRealtime() - started) % 60_000) / 60_000.0
        if (remainder < 0.01) return
        viewModelScope.launch {
            runCatching { statsStore.record(remainder) }
            refreshReadingStats()
        }
    }

    fun updateViewport(bookId: String, page: Int, offsetFraction: Float, scale: Float, panX: Float, panY: Float) {
        pendingViewports[bookId] = ReaderViewport(page, offsetFraction, scale, panX, panY)
        pendingProgress[bookId] = page to null
        schedulePersist()
    }

    fun nativePageSize(bitmap: android.graphics.Bitmap): Pair<Int, Int>? = repository.nativePageSize(bitmap)

    private fun schedulePersist() {
        if (persistJob?.isActive == true) return
        persistJob = viewModelScope.launch(operationErrors) {
            var failures = 0
            while (pendingProgress.isNotEmpty() || pendingViewports.isNotEmpty()) {
                kotlinx.coroutines.delay(if (failures == 0) 900L else (1000L shl failures.coerceAtMost(5)).coerceAtMost(30_000L))
                try {
                    flushReadingState()
                    failures = 0
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    if (failures == 0) showSnackbar("阅读进度暂未保存，正在重试", SnackbarTone.ERROR)
                    failures++
                }
            }
        }
    }

    private suspend fun flushReadingState() = progressMutex.withLock {
        val ids = (pendingProgress.keys + pendingViewports.keys).toSet()
        for (id in ids) {
            val requested = pendingProgress[id]
            val viewport = pendingViewports[id]
            val page = requested?.first ?: viewport?.page ?: continue
            repository.saveReadingPosition(id, page, requested?.second, viewport?.takeIf { it.page == page })
            if (requested != null) pendingProgress.remove(id, requested)
            if (viewport != null) pendingViewports.remove(id, viewport)
        }
    }

    fun saveReaderOptionsFor(bookId: String, mode: ReaderLayoutMode?, fit: String?, cover: Boolean?, rtl: Boolean?) {
        viewModelScope.launch(operationErrors) {
            repository.saveReaderOptions(bookId, mode?.name, fit, cover, rtl)
        }
    }

    fun releaseReaderResources(bookId: String? = null) {
        val currentReader = (_uiState.value.activeSubScreen as? SubScreen.Reader)?.bookId
        val isCurrentSession = bookId == null || currentReader == null || currentReader == bookId
        if (!isCurrentSession) {
            cleanupScope.launch { runCatching { repository.closeReadSession(bookId) } }
            return
        }
        val preparation = readerPreparationJob
        preparation?.cancel()
        val cleanup = readerCleanupJob
        preparingReaderBook = null
        preparingReaderPage = null
        prefetchQueue.cancel()
        repository.trimPageMemory()
        readerCleanupJob = cleanupScope.launch {
            cleanup?.join()
            preparation?.join()
            try { flushReadingState() }
            catch (_: Exception) { showSnackbar("阅读进度保存失败，请检查可用空间") }
            finally { runCatching { repository.closeReadSession(bookId) } }
        }
    }

    override fun onCleared() {
        repository.lockFileVault()
        cleanupScope.launch {
            try { flushReadingState() }
            catch (_: Exception) { /* 关闭时保留已有进度，不把失败写成成功。 */ }
            finally {
                try { runCatching { repository.closeReadSession() } }
                finally { cleanupScope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
            }
        }
        super.onCleared()
    }

    fun updateBookMetadata(
        bookId: String,
        newTitle: String,
        newAuthor: String,
        newSeries: String,
        newSynopsis: String,
        newTagsCsv: String,
        onSaved: () -> Unit = {},
        onFinished: (Boolean) -> Unit = { if (it) onSaved() }
    ) {
        viewModelScope.launch(operationErrors) {
            var ok = false
            try {
                repository.updateMetadata(bookId, newTitle.trim(), newAuthor.trim(), newSeries.trim(),
                    newSynopsis.trim(), newTagsCsv.split(',', '，').map(String::trim).filter(String::isNotBlank).distinct().joinToString(","))
                showSnackbar("已保存")
                ok = true
            } finally {
                onFinished(ok)
            }
        }
    }

    fun setCoverPage(bookId: String, page: Int, onSaved: () -> Unit = {}, onFinished: (Boolean) -> Unit = { if (it) onSaved() }) {
        viewModelScope.launch(operationErrors) {
            var ok = false
            try {
                if (repository.setCoverPage(bookId, page)) {
                    showSnackbar("封面已更新为第 $page 页")
                    ok = true
                } else {
                    showSnackbar("无法从第 $page 页生成封面")
                }
            } finally {
                onFinished(ok)
            }
        }
    }

    fun moveSeriesOrder(bookId: String, series: String, order: Int, onSaved: () -> Unit = {}, onFinished: (Boolean) -> Unit = { if (it) onSaved() }) {
        viewModelScope.launch(operationErrors) {
            var ok = false
            try {
                repository.updateSeries(bookId, series.trim(), order)
                showSnackbar("已更新系列")
                ok = true
            } finally {
                onFinished(ok)
            }
        }
    }

    fun openNextVolume(current: BookEntity) {
        viewModelScope.launch(operationErrors) {
            val next = repository.seriesBooks(current.series)
                .filter { it.id != current.id && it.seriesOrder > current.seriesOrder && it.sourceStatus == "AVAILABLE" &&
                    (!it.isVaultProtected || _uiState.value.isVaultUnlocked) && (!it.isVaultEncrypted || _uiState.value.fileVaultOpen) }
                .minByOrNull { it.seriesOrder }
            if (next == null) {
                showSnackbar(if (current.series.isBlank()) "本书没有系列" else "已是最后一卷")
                return@launch
            }
            _uiState.update { state ->
                state.copy(subScreenStack = state.subScreenStack.dropLast(1) + SubScreen.Reader(next.id, null))
            }
        }
    }

    // ========================================================================
    // Batch Selection
    // ========================================================================
    fun toggleBookBatchSelection(bookId: String) {
        _uiState.update { state ->
            val nextSet = if (bookId in state.selectedBookIds) state.selectedBookIds - bookId
            else state.selectedBookIds + bookId
            state.copy(isBatchSelectionMode = nextSet.isNotEmpty(), selectedBookIds = nextSet)
        }
    }

    fun enterBatchSelection(initialBookId: String? = null) {
        _uiState.update {
            it.copy(isBatchSelectionMode = true,
                selectedBookIds = if (initialBookId != null) setOf(initialBookId) else emptySet())
        }
    }

    fun selectAllVisibleBooks(bookIds: List<String>) {
        _uiState.update { it.copy(isBatchSelectionMode = true, selectedBookIds = bookIds.toSet()) }
    }

    fun exitBatchSelection() {
        _uiState.update { it.copy(isBatchSelectionMode = false, selectedBookIds = emptySet()) }
    }

    fun batchAddSelectedToShelf(shelfId: String, shelfName: String) {
        val ids = _uiState.value.selectedBookIds.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch(operationErrors) {
            repository.addBooksToShelf(ids, shelfId)
            exitBatchSelection()
            showSnackbar("已将 ${ids.size} 本加入书架「$shelfName」")
        }
    }

    fun batchRemoveSelectedFromLibrary() {
        val ids = _uiState.value.selectedBookIds.toList()
        if (ids.isEmpty()) return
        _pendingRemoval.value = ids
    }

    fun cancelBookRemoval() { _pendingRemoval.value = emptyList() }

    fun confirmBookRemoval() {
        val ids = _pendingRemoval.value
        if (ids.isEmpty()) return
        viewModelScope.launch(operationErrors) {
            repository.removeBooks(ids)
            _pendingRemoval.value = emptyList()
            exitBatchSelection()
            showSnackbar("已移除 ${ids.size} 本（原文件保留）")
        }
    }

    // ========================================================================
    // Search & Filters
    // ========================================================================
    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        recordNavSession(delayMs = 300L)
    }

    fun commitSearchHistory(query: String) {
        if (_uiState.value.fileVaultOpen) return
        val trimmed = query.trim()
        if (trimmed.isBlank()) return
        _uiState.update { state ->
            val updated = (listOf(trimmed) + state.recentSearches.filter { it != trimmed }).take(8)
            state.copy(recentSearches = updated)
        }
    }

    fun clearSearchHistory() {
        _uiState.update { it.copy(recentSearches = emptyList()) }
    }

    fun setSortOption(option: SortOption) {
        _uiState.update { it.copy(sortOption = option) }
    }

    fun setSearchStatusFilter(status: String) {
        _uiState.update { it.copy(searchStatusFilter = status) }
    }

    fun toggleSearchFormatFilter(format: String) {
        _uiState.update { state ->
            val next = if (format in state.searchFormatFilters) state.searchFormatFilters - format
            else state.searchFormatFilters + format
            state.copy(searchFormatFilters = next)
        }
    }

    fun toggleSearchTagFilter(tag: String) {
        _uiState.update { state ->
            val next = if (tag in state.searchTagFilters) state.searchTagFilters - tag
            else state.searchTagFilters + tag
            state.copy(searchTagFilters = next)
        }
    }

    fun toggleSearchStorageFilter(storage: String) {
        _uiState.update { state ->
            val next = if (storage in state.searchStorageFilters) state.searchStorageFilters - storage
            else state.searchStorageFilters + storage
            state.copy(searchStorageFilters = next)
        }
    }

    fun resetAllSearchFilters() {
        _uiState.update {
            it.copy(
                sortOption = SortOption.RECENT_READ,
                searchStatusFilter = "全部",
                searchFormatFilters = emptySet(),
                searchTagFilters = emptySet(),
                searchStorageFilters = emptySet()
            )
        }
    }

    // ========================================================================
    // Shelves
    // ========================================================================
    fun createCustomShelf(name: String, subtitle: String, isProtected: Boolean, onSaved: () -> Unit = {}) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return
        if (isProtected && !_uiState.value.hasCustomPin && !canUseBiometrics()) {
            _uiState.update { it.copy(requestPinSetup = true) }
            pushSubScreen(SubScreen.PrivacySecuritySettings)
            showSnackbar("请先设置 PIN 再创建隐藏书架")
            return
        }
        viewModelScope.launch(operationErrors) {
            repository.insertShelf(
                ShelfEntity(
                    id = "shelf_${java.util.UUID.randomUUID()}",
                    name = cleanName,
                    subtitle = subtitle.trim().ifBlank { "0 本 · 刚刚创建" },
                    itemCountDisplay = 0,
                    updatedLabel = "刚刚创建",
                    coverUrlsCsv = "",
                    isProtected = isProtected,
                    sortOrder = allShelves.value.size
                )
            )
            showSnackbar("已新建书架「$cleanName」")
            onSaved()
        }
    }

    fun deleteCustomShelf(shelfId: String) {
        val target = allShelves.value.firstOrNull { it.id == shelfId }
        if (target?.isProtected == true && !_uiState.value.isVaultUnlocked) {
            requestVaultUnlock { deleteCustomShelf(shelfId) }
            return
        }
        viewModelScope.launch(operationErrors) {
            repository.deleteShelfById(shelfId)
            showSnackbar("已删除书架，作品保留")
        }
    }

    fun renameShelf(id: String, name: String, onSaved: () -> Unit = {}) {
        if (name.isBlank()) return
        val target = allShelves.value.firstOrNull { it.id == id }
        if (target?.isProtected == true && !_uiState.value.isVaultUnlocked) {
            requestVaultUnlock { renameShelf(id, name, onSaved) }
            return
        }
        viewModelScope.launch(operationErrors) { repository.renameShelf(id, name.trim()); onSaved() }
    }

    fun renameTag(old: String, new: String) {
        val cleaned = new.trim().replace(",", "").replace("，", "")
        if (cleaned.isBlank() || cleaned == old.trim()) return
        viewModelScope.launch(operationErrors) {
            repository.renameTag(old, cleaned)
            showSnackbar("已更新标签")
        }
    }

    fun addBooksToShelf(bookIds: List<String>, shelfId: String) {
        if (bookIds.isEmpty()) return
        viewModelScope.launch(operationErrors) {
            repository.addBooksToShelf(bookIds, shelfId)
            showSnackbar("已加入书架")
        }
    }

    fun requestRemoveBooks(bookIds: List<String>) {
        if (bookIds.isEmpty()) return
        _pendingRemoval.value = bookIds
    }

    fun removeBooksFromShelf(bookIds: List<String>, shelfId: String) {
        if (bookIds.isEmpty()) return
        viewModelScope.launch(operationErrors) {
            repository.removeBooksFromShelf(bookIds, shelfId)
            showSnackbar("已移出书架")
        }
    }

    fun rescanRepository(repo: com.example.data.local.RepositoryEntity) {
        if (_uiState.value.isScanning) {
            showSnackbar("已有扫描任务进行中")
            return
        }
        val uri = runCatching { Uri.parse(repo.pathUri) }.getOrNull() ?: return
        startScan {
            val report = repository.scanRepository(uri, repo.name, repo.scanRule) { processed, discovered ->
                reportScanProgress(processed, discovered)
            }
            scanSummary(report)
        }
    }

    private val _storageUsage = MutableStateFlow(LibraryRepository.StorageUsage())
    val storageUsage: StateFlow<LibraryRepository.StorageUsage> = _storageUsage.asStateFlow()

    fun refreshStorageUsage() {
        viewModelScope.launch(operationErrors) {
            _storageUsage.value = repository.computeStorageUsage()
        }
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun clearCacheCategory(category: String) {
        viewModelScope.launch(operationErrors) {
            val freed = repository.clearCacheCategory(category)
            if (category == "covers" || category == "all") {
                coil.Coil.imageLoader(getApplication()).memoryCache?.clear()
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    coil.Coil.imageLoader(getApplication()).diskCache?.clear()
                }
                coverRevision.update { it + 1 }
            }
            _storageUsage.value = repository.computeStorageUsage()
            showSnackbar("已清理 ${LibraryRepository.formatSize(freed)}")
        }
    }

    suspend fun nextVolumeFor(book: BookEntity): BookEntity? {
        if (book.series.isBlank()) return null
        val state = _uiState.value
        return repository.seriesBooks(book.series)
            .filter {
                it.id != book.id && it.seriesOrder > book.seriesOrder && it.sourceStatus == "AVAILABLE" &&
                    (!it.isVaultProtected || state.isVaultUnlocked) && (!it.isVaultEncrypted || state.fileVaultOpen)
            }
            .minByOrNull { it.seriesOrder }
    }

    fun deleteTag(tag: String) {
        viewModelScope.launch(operationErrors) {
            repository.deleteTag(tag)
            showSnackbar("已移除标签")
        }
    }

    fun deleteRepository(repoId: String) {
        viewModelScope.launch(operationErrors) {
            repository.deleteRepository(repoId)
            showSnackbar("已移除目录")
        }
    }

    /** 按 sortOrder 交换相邻书架，真正改变展示顺序。 */
    fun moveShelf(shelf: ShelfEntity, offset: Int) {
        viewModelScope.launch(operationErrors) {
            repository.moveShelf(shelf.id, offset)
        }
    }

    // ========================================================================
    // Annotations
    // ========================================================================
    private fun formatNoteTime(): String =
        java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"))

    fun addAnnotation(
        bookId: String,
        chapterTitle: String,
        pageNumber: Int,
        quoteText: String,
        noteText: String,
        colorName: String,
        type: String,
        onSaved: () -> Unit = {}
    ) {
        viewModelScope.launch(operationErrors) {
            repository.insertAnnotation(
                AnnotationEntity(
                    bookId = bookId,
                    chapterTitle = chapterTitle,
                    pageNumber = pageNumber,
                    quoteText = quoteText,
                    noteText = noteText,
                    colorName = colorName,
                    type = type,
                    createdAtText = formatNoteTime()
                )
            )
            val label = when (type) {
                "BOOKMARK" -> "书签"
                "HIGHLIGHT" -> "高亮标注"
                else -> "阅读笔记"
            }
            showSnackbar("已保存$label (第 $pageNumber 页)")
            onSaved()
        }
    }

    fun updateAnnotation(annotation: AnnotationEntity, onSaved: () -> Unit = {}) {
        viewModelScope.launch(operationErrors) {
            repository.updateAnnotation(annotation.copy(createdAtText = formatNoteTime()))
            showSnackbar("已更新笔记")
            onSaved()
        }
    }

    fun deleteAnnotation(id: Int) {
        viewModelScope.launch(operationErrors) {
            repository.deleteAnnotationById(id)
            showSnackbar("已移除该条标记")
        }
    }

    // ========================================================================
    // Import & Repositories
    // ========================================================================
    /**
     * 由系统「打开方式 / 分享」进入：导入（已存在则复用）并直接进入阅读。
     * 应用锁未通过时先不跳转，避免绕过验证。
     */
    /** 外部「打开方式 / 分享」进来的文件：锁屏期间只排队，不写数据库也不生成封面。 */
    fun openExternalDocument(uri: Uri) {
        viewModelScope.launch(operationErrors) {
            // 等设置加载完成再判断，避免 onCreate 时 settingsLoaded=false 误判
            uiState.filter { it.settingsLoaded }.first()
            if (_uiState.value.isAppLockedNow) {
                pendingExternalUri = uri
                return@launch
            }
            importExternalDocument(uri)
        }
    }

    private fun importExternalDocument(uri: Uri) {
        viewModelScope.launch(operationErrors) {
            val book = runCatching { repository.importDocument(uri) }.getOrElse { failure ->
                showSnackbar(failure.message ?: "无法打开该文件", SnackbarTone.ERROR)
                return@launch
            }
            if ((book.isVaultProtected || book.isVaultEncrypted) && !_uiState.value.isVaultUnlocked) {
                showSnackbar("此文件已在隐藏作品中，验证后可查看")
                requestVaultUnlock { openBookReader(book.id) }
                return@launch
            }
            _uiState.update {
                it.copy(
                    currentTab = MainNavDestination.LIBRARY,
                    subScreenStack = listOf(SubScreen.Reader(book.id))
                )
            }
            recordNavSession()
        }
    }

    /** 导出书库清单到用户选择的 JSON 文件；不含漫画文件、PIN 或隐藏内容凭据。 */
    fun exportLibrary(uri: Uri) {
        viewModelScope.launch(operationErrors) {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    appContext.contentResolver.openOutputStream(uri)?.use { stream ->
                        repository.exportLibraryTo(stream)
                    } ?: error("无法写入文件")
                }
            }
            outcome.onSuccess { showSnackbar("已导出", SnackbarTone.SUCCESS) }
                .onFailure { showSnackbar(it.message ?: "导出失败，请检查可用空间", SnackbarTone.ERROR) }
        }
    }

    fun chooseEncryptedBackupTarget(export: Boolean) {
        _uiState.update { it.copy(requestEncryptedBackupPicker = export) }
    }

    fun receiveEncryptedBackupTarget(uri: Uri?, export: Boolean) {
        _uiState.update { it.copy(requestEncryptedBackupPicker = null) }
        if (uri == null) return
        encryptedBackupTarget = uri
        _uiState.update { it.copy(encryptedBackupHasTarget = true, encryptedBackupError = null) }
        pushSubScreen(SubScreen.SettingsSection(if (export) "encryptedExport" else "encryptedRestore"))
    }

    fun clearEncryptedBackupTarget() {
        if (_uiState.value.encryptedBackupBusy) return
        encryptedBackupTarget = null
        _uiState.update { it.copy(encryptedBackupHasTarget = false, encryptedBackupError = null) }
    }

    fun processEncryptedBackup(password: CharArray, export: Boolean) {
        val target = encryptedBackupTarget
        if (target == null || _uiState.value.encryptedBackupBusy || _uiState.value.isAppLockedNow) {
            password.fill('\u0000'); return
        }
        _uiState.update { it.copy(encryptedBackupBusy = true, encryptedBackupError = null) }
        encryptedBackupJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (export) {
                        val bytes = repository.encryptedLibraryBytes(password)
                        try {
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            appContext.contentResolver.openOutputStream(target, "wt")?.use { it.write(bytes) }
                                ?: error("无法写入文件")
                        } finally { bytes.fill(0) }
                    } else {
                        appContext.contentResolver.openInputStream(target)?.use { repository.restoreEncryptedLibrary(it, password) }
                            ?: error("无法读取文件")
                    }
                }
                encryptedBackupTarget = null
                _uiState.update { it.copy(encryptedBackupHasTarget = false) }
                popSubScreen()
                showSnackbar(if (export) "已加密导出" else "已恢复，来源需重新授权", SnackbarTone.SUCCESS)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                _uiState.update { it.copy(encryptedBackupError = if (export) "导出失败，请检查存储空间"
                    else "恢复失败：口令不正确或文件已损坏") }
            } finally {
                password.fill('\u0000')
                _uiState.update { it.copy(encryptedBackupBusy = false) }
            }
        }
    }

    /** 导入书库清单：恢复进度、标签、书架、批注；来源 URI 失效的作品标记 MISSING。 */
    fun importLibrary(uri: Uri) {
        viewModelScope.launch(operationErrors) {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    appContext.contentResolver.openInputStream(uri)?.use { stream ->
                        repository.importLibraryFrom(stream)
                    } ?: error("无法读取文件")
                }
            }
            outcome.onSuccess { result ->
                showSnackbar(
                    "已恢复 ${result.restored + result.updated} 本、${result.annotations} 条笔记，来源需重新选择",
                    SnackbarTone.SUCCESS
                )
            }.onFailure { showSnackbar(it.message ?: "导入失败，文件格式不正确", SnackbarTone.ERROR) }
        }
    }

    fun importLocalFileUri(uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch(operationErrors) {
            try {
                val book = repository.importDocument(uri)
                if ((book.isVaultProtected || book.isVaultEncrypted) && !_uiState.value.isVaultUnlocked)
                    showSnackbar("已在隐藏作品中，验证后可查看")
                else showSnackbar("已导入《${book.title}》")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showSnackbar(failure.message ?: "导入失败，请检查文件格式与授权")
            }
        }
    }

    fun addRepositoryAndScan(repoName: String, scanRule: String) {
        _uiState.update { it.copy(pendingRepositoryName = repoName, requestDirectoryPicker = true) }
    }

    private fun startScan(operation: suspend () -> String) {
        if (_uiState.value.isScanning) { showSnackbar("正在扫描，可先停止"); return }
        _uiState.update { it.copy(isScanning = true) }
        _scanProgress.value = ScanProgress()
        scanJob = viewModelScope.launch(operationErrors) {
            try {
                showSnackbar(operation())
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { showSnackbar(failure.message ?: "扫描失败，请重新选择目录") }
            finally { _uiState.update { it.copy(isScanning = false) } }
        }
    }

    private fun reportScanProgress(processed: Int, discovered: Int) {
        _scanProgress.value = ScanProgress(processed, discovered)
    }

    fun cancelScanning(notify: Boolean = true) {
        scanJob?.cancel()
        _uiState.update { it.copy(isScanning = false) }
        if (notify) showSnackbar("已停止扫描，已导入的保留")
    }

    fun onDirectorySelected(uri: Uri?) {
        val state = _uiState.value
        _uiState.update { it.copy(requestDirectoryPicker = false) }
        if (uri == null) return
        startScan {
            val report = repository.scanRepository(
                uri, state.pendingRepositoryName, "每个文件作为作品"
            ) { processed, discovered -> reportScanProgress(processed, discovered) }
            scanSummary(report)
        }
    }

    fun rescanRepositories() {
        if (_uiState.value.isScanning) { cancelScanning(); return }
        startScan {
            val repos = repository.observeAllRepositories().first()
            if (repos.isEmpty()) {
                return@startScan "还没有目录，先选择一个"
            }
            var imported = 0
            var updated = 0
            var failed = 0
            var missing = 0
            var unchanged = 0
            var hidden = 0
            var ignored = 0
            val reasons = linkedSetOf<String>()
            repos.forEach { repo ->
                try {
                    val report = repository.scanRepository(
                        Uri.parse(repo.pathUri), repo.name, repo.scanRule
                    ) { processed, discovered -> reportScanProgress(processed, discovered) }
                    imported += report.imported
                    updated += report.updated
                    failed += report.failed
                    missing += report.missing
                    unchanged += report.unchanged
                    hidden += report.hidden
                    ignored += report.ignored
                    reasons.addAll(report.failureReasons)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed++
                    reasons.add("目录不可读取")
                }
            }
            com.example.data.local.ScanReport(imported, updated, failed, missing, unchanged, hidden, ignored, reasons.toList()).summary()
        }
    }

    private fun scanSummary(report: com.example.data.local.ScanReport): String = report.summary()

    /** 失联作品重新定位：目录作品走目录选择器，其余走文件选择器。 */
    fun beginRelocate(bookId: String) {
        val book = allBooks.value.firstOrNull { it.id == bookId }
        _uiState.update {
            it.copy(
                pendingRelocateBookId = bookId,
                pendingRelocateIsFolder = book?.format == "IMAGE_DIR"
            )
        }
    }

    fun relocateBookSource(uri: Uri?) {
        val bookId = _uiState.value.pendingRelocateBookId
        _uiState.update { it.copy(pendingRelocateBookId = null, pendingRelocateIsFolder = false) }
        if (uri == null || bookId == null) return
        viewModelScope.launch(operationErrors) {
            if (repository.relocateBookSource(bookId, uri)) showSnackbar("已关联，阅读进度保留")
            else showSnackbar("关联失败，请确认选择的是同一部作品")
        }
    }

    // ========================================================================
    // 阅读设置与主题
    // ========================================================================

    fun setReaderLayoutMode(mode: ReaderLayoutMode) {
        _uiState.update { it.copy(readerLayoutMode = mode) }
    }

    fun setSmartSpreadStitch(enabled: Boolean) {
        _uiState.update { it.copy(smartSpreadStitch = enabled) }
    }

    fun setVolumeKeyPageTurn(enabled: Boolean) {
        _uiState.update { it.copy(volumeKeyPageTurn = enabled) }
    }

    fun setFitModeLabel(label: String) {
        _uiState.update { it.copy(fitModeLabel = label) }
    }

    fun setReaderBrightness(value: Float) {
        _uiState.update { it.copy(readerBrightness = value.coerceIn(0.2f, 1f)) }
    }

    fun setReaderShowStatusBar(enabled: Boolean) {
        _uiState.update { it.copy(readerShowStatusBar = enabled) }
    }

    fun setReaderPageGapDp(gapDp: Int) {
        _uiState.update { it.copy(readerPageGapDp = gapDp.coerceIn(0, 24)) }
    }

    fun setReaderBgMode(mode: Int) {
        _uiState.update { it.copy(readerBgMode = mode.coerceIn(0, 2)) }
    }

    fun setReaderKeepScreenOn(enabled: Boolean) {
        _uiState.update { it.copy(readerKeepScreenOn = enabled) }
    }

    fun setThemeMode(mode: ThemeMode) {
        _uiState.update { it.copy(themeMode = mode) }
    }

    fun setReduceMotion(enabled: Boolean) {
        _uiState.update { it.copy(reduceMotion = enabled) }
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun clearRegenerableCache() {        viewModelScope.launch(operationErrors) {
            repository.trimPageMemory()
            coil.Coil.imageLoader(getApplication()).memoryCache?.clear()
            val covers = repository.clearRegenerableDiskCache()
            coverRevision.update { it + 1 }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                coil.Coil.imageLoader(getApplication()).diskCache?.clear()
            }
            _storageUsage.value = repository.computeStorageUsage()
            val mb = String.format(java.util.Locale.ROOT, "%.1f", covers / 1048576.0)
            showSnackbar("已清理 $mb MB，封面会自动重建")
        }
    }

    /** 强制按当前封面页重建全部封面：用于修复历史版本没生成成功的封面。 */
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun rebuildLibraryCovers() {
        viewModelScope.launch(operationErrors) {
            coil.Coil.imageLoader(getApplication()).memoryCache?.clear()
            val count = repository.refreshAllBookCovers()
            showSnackbar(
                if (count > 0) "已重建 $count 本封面" else "没有可重建的封面，请检查来源是否仍可访问",
                if (count > 0) SnackbarTone.SUCCESS else SnackbarTone.INFO
            )
        }
    }

    fun toggleBookmark(bookId: String, page: Int, chapter: String) {
        viewModelScope.launch(operationErrors) {
            annotationMutex.withLock {
                val marks = repository.observeAnnotationsForBook(bookId).first()
                if (marks.any { it.type == "BOOKMARK" && it.pageNumber == page }) repository.removeBookmark(bookId, page)
                else repository.insertAnnotation(AnnotationEntity(bookId = bookId, chapterTitle = chapter,
                    pageNumber = page, quoteText = "", noteText = "", colorName = "GREEN", type = "BOOKMARK",
                    createdAtText = formatNoteTime()))
            }
        }
    }

    fun showSnackbar(msg: String, tone: SnackbarTone = toneFor(msg)) {
        _snackbar.value = SnackbarEvent(msg, tone)
    }

    private fun toneFor(message: String): SnackbarTone = when {
        message.contains("失败") || message.contains("无法") || message.contains("不能") ||
            message.contains("错误") || message.contains("过多") || message.contains("超出") ||
            message.contains("不正确") || message.contains("没有") -> SnackbarTone.ERROR
        message.contains("已") || message.contains("完成") -> SnackbarTone.SUCCESS
        else -> SnackbarTone.INFO
    }

    fun consumeSnackbar() {
        _snackbar.value = null
    }

    companion object {
        private const val MAX_PIN_ATTEMPTS = 5
        private const val PIN_LOCKOUT_MS = 30_000L

        /** 进程重建后恢复上次会话的有效期。 */
        private const val NAV_SESSION_WINDOW_MS = 30L * 60 * 1000
    }
}
