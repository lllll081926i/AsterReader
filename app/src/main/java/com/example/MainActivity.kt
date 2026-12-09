package com.example

import androidx.compose.runtime.remember
import androidx.compose.foundation.background
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import com.example.ui.components.AsterNavigationLayout
import com.example.ui.components.AsterMainNavigation

import android.os.Bundle
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Button
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.CompositionLocalProvider
import com.asterreader.core.designsystem.LocalAsterReduceMotion
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.asterreader.core.designsystem.AsterMotion
import com.example.ui.AsterUiState
import com.example.ui.AsterViewModel
import com.example.ui.SnackbarTone
import com.example.ui.SubScreen
import com.example.ui.ThemeMode
import com.example.ui.components.AppleFloatingBottomDock
import com.example.ui.components.MainNavDestination
import com.example.ui.screens.AppLockScreen
import com.example.ui.screens.LibraryHomeScreen
import com.example.ui.screens.HiddenBooksScreen
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.PrivacySecuritySettingsScreen
import com.example.ui.screens.PublicationDetailScreen
import com.example.ui.screens.ReadingStatsScreen
import com.example.ui.screens.ReaderScreen
import com.example.ui.screens.SearchAndFilterScreen
import com.example.ui.screens.SeriesScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.ShelfDetailScreen
import com.example.ui.screens.ShelvesScreen
import com.example.ui.screens.SystemSecurityAuthPromptSheet
import com.example.ui.theme.AsterReaderTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: AsterViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenOffReceiver, filter)
        enableEdgeToEdge()
        window.decorView.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val state = viewModel.uiState.value
                if (!state.settingsLoaded || !state.isAppLockedNow &&
                    !viewModel.mainContentReady.value && !viewModel.libraryLoadFailed.value) return false
                window.decorView.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
        if (savedInstanceState == null) consumeOpenIntent(intent)
        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            val sensitiveScreen = uiState.showQuickAuthSheet ||
                uiState.activeSubScreen is SubScreen.HiddenBooks ||
                (uiState.activeSubScreen as? SubScreen.SecuritySection)?.section == "pin" ||
                (uiState.activeSubScreen as? SubScreen.SettingsSection)?.section?.let {
                    it.startsWith("file") || it == "webdav" || it == "encryptedExport" || it == "encryptedRestore"
                } == true
            LaunchedEffect(uiState.flagSecureEnabled, uiState.hideRecentsPreview, uiState.isAppLockedNow, uiState.fileVaultOpen, sensitiveScreen) {
                if (uiState.flagSecureEnabled || uiState.hideRecentsPreview || uiState.isAppLockedNow || uiState.fileVaultOpen || sensitiveScreen)
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!uiState.hideRecentsPreview && !uiState.fileVaultOpen && !sensitiveScreen)
            }

            val darkTheme = when (uiState.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            LaunchedEffect(window, darkTheme) {
                com.example.ui.theme.applySystemBarAppearance(window, darkTheme)
            }

            val systemReduceMotion = com.asterreader.core.designsystem.rememberSystemReduceMotion()
            val effectiveReduceMotion = uiState.reduceMotion || systemReduceMotion
            AsterReaderTheme(
                darkTheme = darkTheme,
                reduceMotion = effectiveReduceMotion
            ) {
                CompositionLocalProvider(LocalAsterReduceMotion provides effectiveReduceMotion) {
                    AsterReaderAppRoot(viewModel = viewModel, uiState = uiState)
                }
            }
        }
    }
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) viewModel.onScreenOff()
        }
    }

    override fun onStart() {
        super.onStart()
        val manager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        viewModel.onForeground(manager.isDeviceLocked)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeOpenIntent(intent)
    }

    /** 接收「用其他应用打开 / 分享」传来的漫画文件，直接导入并开始阅读。 */
    private fun consumeOpenIntent(intent: Intent?) {
        intent ?: return
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM) as? android.net.Uri
            }
            else -> null
        } ?: return
        if (uri.scheme == "content") {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        viewModel.openExternalDocument(uri)
    }

    override fun onStop() {
        viewModel.onBackground()
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(screenOffReceiver)
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) viewModel.releaseReaderResources()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        viewModel.releaseReaderResources()
    }

}

private enum class RootGateState { LOADING, FAILED, LOCKED, READY }

@Composable
fun AsterReaderAppRoot(
    viewModel: AsterViewModel,
    uiState: AsterUiState
) {
    val reduceMotion = LocalAsterReduceMotion.current
    val snackbar by viewModel.snackbar.collectAsStateWithLifecycle()
    val snackbarHost = remember { androidx.compose.material3.SnackbarHostState() }
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importLocalFileUri(uri)
        }
    }

    val encryptedExportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        viewModel.receiveEncryptedBackupTarget(it, true)
    }
    val encryptedRestorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        viewModel.receiveEncryptedBackupTarget(it, false)
    }
    LaunchedEffect(uiState.requestEncryptedBackupPicker) {
        try {
            when (uiState.requestEncryptedBackupPicker) {
                true -> encryptedExportPicker.launch("aster-library.asterbackup")
                false -> encryptedRestorePicker.launch(arrayOf("*/*"))
                null -> Unit
            }
        } catch (_: Exception) {
            viewModel.receiveEncryptedBackupTarget(null, uiState.requestEncryptedBackupPicker == true)
            viewModel.showSnackbar("无法打开系统文件选择器")
        }
    }

    val relocateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        viewModel.relocateBookSource(uri)
    }

    val relocateFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        viewModel.relocateBookSource(uri)
    }

    LaunchedEffect(uiState.pendingRelocateBookId, uiState.pendingRelocateIsFolder) {
        if (uiState.pendingRelocateBookId != null) {
            try {
                if (uiState.pendingRelocateIsFolder) relocateFolderLauncher.launch(null)
                else relocateLauncher.launch(arrayOf("*/*"))
            } catch (_: Exception) {
                viewModel.relocateBookSource(null)
                viewModel.showSnackbar("无法打开选择器")
            }
        }
    }

    val directoryPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        viewModel.onDirectorySelected(it)
    }
    LaunchedEffect(uiState.requestDirectoryPicker) {
        if (uiState.requestDirectoryPicker) {
            try { directoryPickerLauncher.launch(null) }
            catch (_: Exception) { viewModel.onDirectorySelected(null); viewModel.showSnackbar("无法打开目录选择器") }
        }
    }

    val triggerSystemFilePicker = {
        try {
            // 不限制 MIME：CBZ/ZIP/CBR/RAR/CB7/7Z/CBT/TAR/PDF/EPUB/单图 都可选
            filePickerLauncher.launch(arrayOf("*/*"))
        } catch (_: Exception) {
            viewModel.showSnackbar("无法打开系统文件选择器，请重试")
        }
    }

    val allBooks by viewModel.allBooks.collectAsStateWithLifecycle()
    // 详情/阅读页 O(1) 取书：避免每次重组都线性扫描整个书库。
    val booksById = remember(allBooks) { allBooks.associateBy { it.id } }
    val allShelves by viewModel.allShelves.collectAsStateWithLifecycle()
    val mainContentReady by viewModel.mainContentReady.collectAsStateWithLifecycle()
    val libraryLoadFailed by viewModel.libraryLoadFailed.collectAsStateWithLifecycle()

    val gateState = when {
        !uiState.settingsLoaded || (!uiState.isAppLockedNow && !mainContentReady && !libraryLoadFailed) -> RootGateState.LOADING
        uiState.settingsLoaded && !uiState.isAppLockedNow && libraryLoadFailed -> RootGateState.FAILED
        uiState.isAppLockedNow -> RootGateState.LOCKED
        else -> RootGateState.READY
    }

    AnimatedContent(
        targetState = gateState,
        transitionSpec = {
            if (targetState == RootGateState.READY && initialState == RootGateState.LOCKED) {
                AsterMotion.authUnlockTransition(reduceMotion)
            } else if (reduceMotion) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                fadeIn(AsterMotion.fastEffectsSpec) togetherWith fadeOut(AsterMotion.fastEffectsSpec)
            }
        },
        label = "aster_root_gate"
    ) { state ->
        if (state != RootGateState.READY) {
            val colorScheme = MaterialTheme.colorScheme
            Surface(modifier = Modifier.fillMaxSize(), color = colorScheme.surface) {
                when (state) {
                    RootGateState.FAILED -> Column(
                        Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        Text("书库读取失败", style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = viewModel::retryLibraryLoad) {
                            Icon(Icons.Default.Refresh, null)
                            Text("重试")
                        }
                    }
                    RootGateState.LOADING -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Surface(
                                shape = androidx.compose.foundation.shape.CircleShape,
                                color = colorScheme.primaryContainer.copy(alpha = 0.55f),
                                modifier = Modifier.size(76.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.MenuBook,
                                        contentDescription = null,
                                        tint = colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(34.dp)
                                    )
                                }
                            }
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.dp,
                                color = colorScheme.primary
                            )
                            Text(
                                text = "正在打开",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    RootGateState.LOCKED -> AppLockScreen(viewModel = viewModel, uiState = uiState)
                    else -> Box(modifier = Modifier.fillMaxSize())
                }
            }
        } else {
            com.example.ui.components.AppUpdatePrompt(viewModel,
                enabled = uiState.activeSubScreen !is SubScreen.Reader &&
                    uiState.activeSubScreen !is SubScreen.PublicationDetail && !uiState.isScanning)
            val needsAnnotations = uiState.activeSubScreen is SubScreen.Search ||
                uiState.activeSubScreen == null && uiState.currentTab in setOf(MainNavDestination.SEARCH, MainNavDestination.STATS, MainNavDestination.SHELVES)
            val allAnnotations = if (needsAnnotations) {
                val notes by viewModel.allAnnotations.collectAsStateWithLifecycle()
                notes
            } else emptyList()
            val allRepositories = if (uiState.activeSubScreen == SubScreen.Settings || uiState.activeSubScreen is SubScreen.SettingsSection) {
                val repositories by viewModel.allRepositories.collectAsStateWithLifecycle()
                repositories
            } else emptyList()
            val pendingRemoval by viewModel.pendingRemoval.collectAsStateWithLifecycle()
            if (pendingRemoval.isNotEmpty()) androidx.compose.material3.AlertDialog(
                onDismissRequest = viewModel::cancelBookRemoval,
                title = { Text("移除 ${pendingRemoval.size} 本") },
                text = { Text("移除索引、进度与笔记。原文件保留。") },
                confirmButton = { androidx.compose.material3.TextButton(onClick = viewModel::confirmBookRemoval) { Text("移除") } },
                dismissButton = { androidx.compose.material3.TextButton(onClick = viewModel::cancelBookRemoval) { Text("取消") } }
            )

            LaunchedEffect(snackbar?.id) {
                val event = snackbar
                if (event != null) {
                    snackbarHost.showSnackbar(event.message, withDismissAction = true,
                        duration = if (event.tone == SnackbarTone.ERROR) androidx.compose.material3.SnackbarDuration.Long
                            else androidx.compose.material3.SnackbarDuration.Short)
                    if (viewModel.snackbar.value?.id == event.id) viewModel.consumeSnackbar()
                } else {
                    snackbarHost.currentSnackbarData?.dismiss()
                }
            }

            BoxWithConstraints(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                val useNavigationRail = maxWidth >= com.asterreader.core.designsystem.AsterLayout.NavigationRailBreakpoint
                val isExpandedTablet = maxWidth >= com.asterreader.core.designsystem.AsterLayout.SupportingPaneBreakpoint
                val activeSub = uiState.activeSubScreen
                val showAppleBottomDock = activeSub == null && !uiState.isBatchSelectionMode

                val dockReveal = remember { androidx.compose.animation.core.Animatable(1f) }
                val dockAlpha = remember { androidx.compose.animation.core.Animatable(1f) }
                val dockExitReveal = remember { androidx.compose.animation.core.Animatable(0f) }
                var dockExiting by remember { mutableStateOf(false) }
                var wasDockVisible by remember { mutableStateOf(showAppleBottomDock) }
                LaunchedEffect(showAppleBottomDock, reduceMotion) {
                    if (showAppleBottomDock && !wasDockVisible) {
                        dockExiting = false
                        dockExitReveal.snapTo(0f)
                        if (reduceMotion) {
                            dockAlpha.snapTo(1f)
                            dockReveal.snapTo(1f)
                        } else {
                            kotlinx.coroutines.delay(20L)
                            launch {
                                dockAlpha.animateTo(1f, AsterMotion.dockRevealAlphaSpec)
                            }
                            dockReveal.animateTo(1f, AsterMotion.islandPopSpringSpec)
                        }
                    } else if (!showAppleBottomDock && wasDockVisible) {
                        if (reduceMotion) {
                            dockExiting = false
                            dockExitReveal.snapTo(0f)
                            dockAlpha.snapTo(0f)
                            dockReveal.snapTo(0f)
                        } else {
                            // 预先归零进场值，避免返回首页首帧先闪现 alpha=1 再被抹掉的三连闪；
                            // 仅在退场动画首尾切换一次布尔状态，不每帧重组 overlay。
                            dockAlpha.snapTo(0f)
                            dockReveal.snapTo(0f)
                            dockExitReveal.snapTo(1f)
                            dockExiting = true
                            try {
                                dockExitReveal.animateTo(
                                    targetValue = 0f,
                                    animationSpec = AsterMotion.dockYieldSpec
                                )
                            } finally {
                                dockExiting = false
                            }
                        }
                    } else if (showAppleBottomDock) {
                        dockAlpha.snapTo(1f)
                        dockReveal.snapTo(1f)
                    }
                    wasDockVisible = showAppleBottomDock
                }

                AsterNavigationLayout(reserveNavigation = showAppleBottomDock, useRail = useNavigationRail, content = {
            val finishedBooksCount = remember(allBooks) { allBooks.count { it.statusBadge == "已读完" } }
            val activeNavStack = remember(uiState.currentTab, uiState.subScreenStack) {
                        val base = if (uiState.currentTab == MainNavDestination.LIBRARY) {
                            listOf(com.example.ui.components.NavigationFrame(null, MainNavDestination.LIBRARY, 0))
                        } else {
                            listOf(
                                com.example.ui.components.NavigationFrame(null, MainNavDestination.LIBRARY, 0),
                                com.example.ui.components.NavigationFrame(null, uiState.currentTab, 0)
                            )
                        }
                        base + uiState.subScreenStack.mapIndexed { index, screen ->
                            com.example.ui.components.NavigationFrame(screen, uiState.currentTab, index + 1)
                        }
                    }
                    com.example.ui.components.AsterNavigation(
                        current = activeNavStack.last(),
                        enabled = uiState.isBatchSelectionMode || uiState.subScreenStack.isNotEmpty() ||
                            uiState.currentTab != MainNavDestination.LIBRARY,
                        onBack = { viewModel.popSubScreen() },
                        backStack = activeNavStack,
                        retainState = !uiState.isVaultUnlocked && !uiState.fileVaultOpen && activeSub != SubScreen.HiddenBooks,
                        animateBack = !uiState.isBatchSelectionMode
                    ) { (subScreen, currentTab) ->
                        if (subScreen != null) {
                            when (subScreen) {
                                is SubScreen.Search -> {
                                    SearchAndFilterScreen(
                                        uiState = uiState,
                                        books = allBooks,
                                        annotations = allAnnotations,
                                        openFilterInitially = subScreen.openFilterSheetInitially,
                                        initialScope = subScreen.initialScope,
                                        viewModel = viewModel,
                                        onBack = { viewModel.popSubScreen() }
                                    )
                                }

                                is SubScreen.PublicationDetail -> {
                                    val targetBook = booksById[subScreen.bookId]
                                        ?.takeIf { !it.isVaultEncrypted || uiState.fileVaultOpen }

                                    if (targetBook != null) {
                                        PublicationDetailScreen(
                                            book = targetBook,
                                            section = subScreen.section,
                                            uiState = uiState,
                                            isExpandedTablet = isExpandedTablet,
                                            viewModel = viewModel,
                                            onBack = { viewModel.popSubScreen() },
                                            onStartReading = { startPage ->
                                                viewModel.openBookReader(
                                                    bookId = targetBook.id,
                                                    initialPage = startPage,
                                                    preferDualPageOnTablet = isExpandedTablet
                                                )
                                            }
                                        )
                                    } else {
                                        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
                                            horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text("作品不可用，请返回书库检查来源")
                                            Button(onClick = { viewModel.popSubScreen() }) { Text("返回") }
                                        }
                                    }
                                }

                                is SubScreen.Reader -> {
                                    val targetBook = booksById[subScreen.bookId]
                                        ?.takeIf { !it.isVaultEncrypted || uiState.fileVaultOpen }

                                    if (targetBook != null) {
                                        ReaderScreen(
                                            book = targetBook,
                                            initialPage = subScreen.initialPage,
                                            uiState = uiState,
                                            isExpandedTablet = isExpandedTablet,
                                            viewModel = viewModel,
                                            onBack = { viewModel.popSubScreen() }
                                        )
                                    } else {
                                        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
                                            horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text("作品不可用，请返回书库检查来源")
                                            Button(onClick = { viewModel.popSubScreen() }) { Text("返回") }
                                        }
                                    }
                                }

                                is SubScreen.ShelfDetail -> {
                                    ShelfDetailScreen(
                                        shelfDetail = subScreen,
                                        allBooks = allBooks,
                                        uiState = uiState,
                                        isExpandedTablet = isExpandedTablet,
                                        viewModel = viewModel,
                                        onBack = { viewModel.popSubScreen() }
                                    )
                                }

                                SubScreen.Settings -> {
                                    SettingsScreen(
                                        uiState = uiState,
                                        repositories = allRepositories,
                                        booksCount = allBooks.size,
                                        viewModel = viewModel,
                                        onTriggerImportFile = triggerSystemFilePicker,
                                        onBack = { viewModel.popSubScreen() }
                                    )
                                }

                                is SubScreen.SettingsSection -> {
                                    SettingsScreen(uiState = uiState, repositories = allRepositories,
                                        booksCount = allBooks.size, viewModel = viewModel,
                                        onTriggerImportFile = triggerSystemFilePicker,
                                        onBack = { viewModel.popSubScreen() }, section = subScreen.section)
                                }

                                is SubScreen.SecuritySection -> {
                                    PrivacySecuritySettingsScreen(uiState, viewModel,
                                        onBack = { viewModel.popSubScreen() }, section = subScreen.section)
                                }

                                SubScreen.HiddenBooks -> {
                                    HiddenBooksScreen(
                                        viewModel = viewModel,
                                        onBack = { viewModel.popSubScreen() }
                                    )
                                }

                                SubScreen.ReadingStats -> {
                                    if (uiState.showReadingStats) {
                                        ReadingStatsScreen(
                                            viewModel = viewModel,
                                            finishedBooks = finishedBooksCount,
                                            totalBooks = allBooks.size,
                                            onBack = { viewModel.popSubScreen() }
                                        )
                                    } else {
                                        LaunchedEffect(Unit) { viewModel.popSubScreen() }
                                    }
                                }

                                SubScreen.SeriesList -> {
                                    SeriesScreen(
                                        allBooks = allBooks,
                                        uiState = uiState,
                                        isExpandedTablet = isExpandedTablet,
                                        viewModel = viewModel,
                                        onBack = { viewModel.popSubScreen() }
                                    )
                                }

                                SubScreen.PrivacySecuritySettings -> {
                                    PrivacySecuritySettingsScreen(
                                        uiState = uiState,
                                        viewModel = viewModel,
                                        onBack = { viewModel.popSubScreen() }
                                    )
                                }

                                SubScreen.Onboarding -> {
                                    OnboardingScreen(
                                        onImportFileClick = triggerSystemFilePicker,
                                        onCreateRepoClick = {
                                            viewModel.addRepositoryAndScan("本地漫画库", com.example.data.local.LibraryRepository.DEFAULT_SCAN_RULE)
                                        },
                                        onOpenSecuritySettings = {
                                            viewModel.popSubScreen()
                                            viewModel.pushSubScreen(SubScreen.PrivacySecuritySettings)
                                        },
                                        onFinish = { viewModel.popSubScreen() }
                                    )
                                }
                            }
                        } else {
                            // Primary Top-Level Destinations switched via compact AppleFloatingBottomDock
                            when (currentTab) {
                                MainNavDestination.LIBRARY -> {
                                    LibraryHomeScreen(
                                        uiState = uiState,
                                        books = allBooks,
                                        shelves = allShelves,
                                        isExpandedTablet = isExpandedTablet,
                                        viewModel = viewModel,
                                        onTriggerSystemFilePicker = triggerSystemFilePicker
                                    )
                                }

                                MainNavDestination.SHELVES -> {
                                    ShelvesScreen(
                                        shelves = allShelves,
                                        allBooks = allBooks,
                                        annotationsCount = allAnnotations.size,
                                        uiState = uiState,
                                        isExpandedTablet = isExpandedTablet,
                                        viewModel = viewModel
                                    )
                                }

                                MainNavDestination.STATS -> ReadingStatsScreen(viewModel,
                                    finishedBooksCount, allBooks.size)
                                MainNavDestination.SEARCH -> {
                                    SearchAndFilterScreen(
                                        uiState = uiState,
                                        books = allBooks,
                                        annotations = allAnnotations,
                                        openFilterInitially = false,
                                        viewModel = viewModel,
                                        onBack = { viewModel.selectMainTab(MainNavDestination.LIBRARY) }
                                    )
                                }
                            }
                        }
                    }

                }, navigation = {
                    // 固定占位高度，不再用 AnimatedVisibility 逐帧压缩主视口引起返回跳动；仅在图形层柔和弹回。
                    if (showAppleBottomDock) {
                        val density = androidx.compose.ui.platform.LocalDensity.current
                        val liftPx = remember(density) { with(density) { 16.dp.toPx() } }
                        Box(
                            modifier = Modifier.graphicsLayer {
                                val p = dockReveal.value
                                alpha = dockAlpha.value.coerceIn(0f, 1f)
                                if (!useNavigationRail) {
                                    translationY = (1f - p) * liftPx
                                    val s = 0.90f + 0.10f * p
                                    scaleX = s
                                    scaleY = s
                                }
                            }
                        ) {
                            AsterMainNavigation(useNavigationRail, uiState.currentTab, viewModel::selectMainTab,
                                showStatsTab = uiState.showStatsTab)
                        }
                    }

                }, overlay = {
                    Box(Modifier.fillMaxSize()) {
                        if (!showAppleBottomDock && !useNavigationRail && dockExiting) {
                            val density = androidx.compose.ui.platform.LocalDensity.current
                            val yieldPx = remember(density) { with(density) { 20.dp.toPx() } }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .graphicsLayer {
                                        val p = dockExitReveal.value.coerceIn(0f, 1f)
                                        alpha = p
                                        translationY = (1f - p) * yieldPx
                                        val s = 0.92f + 0.08f * p
                                        scaleX = s
                                        scaleY = s
                                    }
                            ) {
                                AsterMainNavigation(false, uiState.currentTab, {}, showStatsTab = uiState.showStatsTab)
                            }
                        }
                        androidx.compose.material3.SnackbarHost(
                            hostState = snackbarHost,
                            modifier = Modifier.align(Alignment.BottomCenter)
                                .then(if (showAppleBottomDock) Modifier else Modifier.navigationBarsPadding())
                                .padding(horizontal = 12.dp)
                        )
                    }
                })
            }
            // 快捷身份验证叠在主界面前景，不再卸载底层内容导致滚动位置/状态丢失或闪屏。
            if (uiState.settingsLoaded && uiState.showQuickAuthSheet) {
                SystemSecurityAuthPromptSheet(
                    viewModel = viewModel,
                    onDismiss = viewModel::dismissQuickAuthSheet
                )
            }
        }
    }
}
