package com.example.ui.screens
import com.asterreader.core.designsystem.AsterHeaderRow
import com.asterreader.core.designsystem.AsterHeaderTitleStyle
import com.asterreader.core.designsystem.asterHeaderAction
import com.example.ui.components.ReaderSettingsContent

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.displayCutoutPadding

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.asterreader.core.designsystem.AsterModalBottomSheet as ModalBottomSheet
import com.asterreader.core.designsystem.AsterReaderPalette.ComicPaper
import com.asterreader.core.designsystem.AsterReaderPalette.StatusIcon

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import com.asterreader.core.designsystem.LocalAsterReduceMotion
import com.example.ui.components.PublicationPageCanvas
import com.asterreader.core.designsystem.AsterSettingsChoice
import com.asterreader.core.designsystem.AsterChoice
import com.example.ui.components.readerModeChoices
import com.example.ui.components.readerFitChoices
import com.example.ui.components.ReaderZoomCommand
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import com.asterreader.core.designsystem.AsterMotion
import com.asterreader.core.designsystem.LocalAsterAnimatedVisibilityScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.BrightnessHigh
import androidx.compose.material.icons.outlined.BrightnessLow
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ViewArray
import androidx.compose.material.icons.outlined.ViewColumn
import androidx.compose.material.icons.outlined.ViewDay
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.asterreader.core.designsystem.AsterReaderPalette
import com.example.data.local.BookEntity
import com.example.data.local.ChapterEntity
import com.example.ui.AsterUiState
import com.example.ui.AsterViewModel
import com.example.ui.ReaderLayoutMode
import com.example.ui.theme.RobotoMonoFontFamily
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// Dedicated high-contrast reader chrome palette so titles & controls are 100% readable
// regardless of whether the manga page or system theme is light or dark.

@Composable
fun ReaderScreen(
    book: BookEntity,
    initialPage: Int? = null,
    uiState: AsterUiState,
    isExpandedTablet: Boolean,
    viewModel: AsterViewModel,
    onBack: () -> Unit
) {
    BackHandler(enabled = !com.example.ui.components.LocalRootHandlesBack.current, onBack = onBack)
    DisposableEffect(book.id) { onDispose { viewModel.releaseReaderResources(book.id) } }
    var attempt by remember(book.id) { mutableIntStateOf(0) }
    var indexed by remember(book.id, book.filePath, book.sizeBytes, book.sourceModifiedAt, book.contentFingerprint) {
        mutableStateOf<Result<BookEntity>?>(null)
    }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(book.id, book.totalPages, book.filePath, book.sizeBytes, book.sourceModifiedAt, book.contentFingerprint, attempt, owner) {
        if (book.totalPages == 0) owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            indexed = null
            indexed = try { Result.success(viewModel.prepareReadingIndex(book.id)) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { Result.failure(IllegalStateException("无法读取漫画，请检查文件与授权")) }
        }
    }
    val ready = if (book.totalPages > 0) book else indexed?.getOrNull()
    if (ready == null) {
        Column(Modifier.fillMaxSize().background(ComicPaper).padding(com.asterreader.core.designsystem.AsterLayout.PagePadding), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (indexed?.isFailure == true) {
                Text("无法读取漫画，请检查文件与授权", color = StatusIcon)
                TextButton(onClick = { attempt++ }, colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = StatusIcon)) { Text("重试") }
            } else {
                androidx.compose.material3.CircularProgressIndicator(color = StatusIcon)
                Text("正在打开漫画", color = StatusIcon)
            }
            TextButton(onClick = onBack, colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = StatusIcon)) { Text("返回") }
        }
        return
    }
    ReaderContent(ready, initialPage, uiState, isExpandedTablet, viewModel, onBack)
}

@Composable
private fun ReaderContent(
    book: BookEntity,
    initialPage: Int?,
    uiState: AsterUiState,
    isExpandedTablet: Boolean,
    viewModel: AsterViewModel,
    onBack: () -> Unit
) {
    // 安全来源由 Repository 授权并提供随机读取，阅读 UI 不直接接触密钥。

    val context = LocalContext.current
    // 阅读时长：进入开始计时，离开时结算一次
    DisposableEffect(book.id) {
        viewModel.beginReadingSession(book.id)
        onDispose { viewModel.endReadingSession(book.id) }
    }
    // 沉浸式全屏处理：进入阅读器默认隐藏系统顶部状态栏与上下工具条；
    // 点击画布中央同步唤出/隐藏工具栏与顶部状态栏；退出阅读器在退场第 0 帧提前恢复状态栏避免目标页下跳。
    var showChrome by remember(book.id) { mutableStateOf(false) }
    val showMiniStatusPill = uiState.readerShowStatusBar
    val isExitingReader = LocalAsterAnimatedVisibilityScope.current?.transition?.targetState == EnterExitState.PostExit
    // 冻结顶部安全区（状态栏与挖孔并集，不受当前显隐波动），消除顶栏滑入滑出二段跳动与挖孔双倍留白
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    val frozenTopInset = WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.displayCutout)
        .asPaddingValues().calculateTopPadding()
    DisposableEffect(Unit) {
        val activity = context as? android.app.Activity
        val window = activity?.window
        val insetsController = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        insetsController?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController?.hide(androidx.core.view.WindowInsetsCompat.Type.statusBars())
        insetsController?.show(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
        onDispose {
            insetsController?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    LaunchedEffect(showChrome, isExitingReader) {
        val activity = context as? android.app.Activity
        val window = activity?.window ?: return@LaunchedEffect
        val insetsController = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        if (showChrome || isExitingReader) {
            insetsController.show(androidx.core.view.WindowInsetsCompat.Type.statusBars())
        } else {
            insetsController.hide(androidx.core.view.WindowInsetsCompat.Type.statusBars())
        }
    }
    LaunchedEffect(uiState.readerKeepScreenOn) {
        val activity = context as? android.app.Activity
        val window = activity?.window ?: return@LaunchedEffect
        if (uiState.readerKeepScreenOn) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    val annotations by remember(book.id) {
        viewModel.observeBookAnnotations(book.id)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val totalPages = book.totalPages.coerceAtLeast(1)
    val storedChapters by remember(book.id) {
        viewModel.observeChapters(book.id)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    // 有真实章节（按目录分组）时用真实章节；否则退化为页码目录
    val chapters: List<ChapterEntity> = remember(storedChapters, totalPages, book.id) {
        if (storedChapters.isNotEmpty()) storedChapters
        else object : AbstractList<ChapterEntity>() {
            override val size = totalPages
            override fun get(index: Int): ChapterEntity {
                if (index !in indices) throw IndexOutOfBoundsException()
                return ChapterEntity("${book.id}_p$index", book.id, index + 1, "第 ${index + 1} 页",
                    index + 1, index + 1, false, false)
            }
        }
    }

    var restored by remember(book.id) {
        mutableStateOf<com.asterreader.core.database.ReaderStateEntity?>(null)
    }
    var stateLoaded by remember(book.id) { mutableStateOf(false) }
    var modeOverride by remember(book.id) { mutableStateOf<ReaderLayoutMode?>(null) }
    var fitOverride by remember(book.id) { mutableStateOf<String?>(null) }
    var coverOverride by remember(book.id) { mutableStateOf<Boolean?>(null) }
    var rtlOverride by remember(book.id) { mutableStateOf<Boolean?>(null) }
    val readerMode = modeOverride ?: uiState.readerLayoutMode
    val readerFit = fitOverride ?: uiState.fitModeLabel
    val readerCover = coverOverride ?: uiState.smartSpreadStitch
    var currentPage by remember(book.id, initialPage) {
        mutableIntStateOf((initialPage ?: book.currentPage).coerceIn(1, totalPages))
    }
    LaunchedEffect(currentPage, stateLoaded) {
        if (stateLoaded && currentPage != restored?.page) restored = null
    }
    LaunchedEffect(book.id) {
        val pageBeforeRestore = currentPage
        restored = viewModel.loadReaderState(book.id)
        val saved = restored
        modeOverride = saved?.layoutMode?.let { name -> ReaderLayoutMode.entries.find { it.name == name } }
        fitOverride = saved?.fitMode
        coverOverride = saved?.coverSingle
        rtlOverride = saved?.rightToLeft
        if (saved != null && initialPage == null && currentPage == pageBeforeRestore) {
            currentPage = saved.page.coerceIn(1, totalPages)
        }
        stateLoaded = true
    }
    var currentChapterIndex by remember(book.id, chapters) { mutableIntStateOf(0) }

    var isAtEnd by remember(book.id) { mutableStateOf(false) }
    var nextVolume by remember(book.id, book.series) { mutableStateOf<BookEntity?>(null) }
    LaunchedEffect(book.id, book.series) {
        nextVolume = if (book.series.isNotBlank()) viewModel.nextVolumeFor(book) else null
    }
    var showModeSheet by remember { mutableStateOf(false) }
    var showTocSheet by remember { mutableStateOf(false) }
    var tocSheetTab by remember { mutableIntStateOf(0) }
    var showNoteDialog by remember { mutableStateOf(false) }
    var editingNote by remember { mutableStateOf<com.example.data.local.AnnotationEntity?>(null) }
    var noteDraftText by remember { mutableStateOf("") }
    var noteDraftColor by remember { mutableStateOf("GREEN") }
    var savingNote by remember { mutableStateOf(false) }
    var tabletSideDrawerOpen by remember(isExpandedTablet) { mutableStateOf(false) }
    var tabletSideTab by remember { mutableIntStateOf(0) }
    val paperColor = AsterReaderPalette.paperColor(uiState.readerBgMode)

    val readerBrightness = uiState.readerBrightness

    val bookmarkedPages = remember(annotations) {
        annotations.filter { it.type == "BOOKMARK" }.mapTo(HashSet()) { it.pageNumber }
    }

    var sliderPreview by remember(book.id) { mutableStateOf<Float?>(null) }
    var seekSequence by remember(book.id) { mutableIntStateOf(0) }
    var zoomCommand by remember(book.id) { mutableStateOf(ReaderZoomCommand()) }
    val activeChapterTitle = remember(chapters, currentPage) {
        if (storedChapters.isEmpty()) "第 $currentPage 页"
        else chapters.firstOrNull { currentPage in it.startPage..it.endPage }?.title ?: "第 $currentPage 页"
    }
    LaunchedEffect(currentPage, chapters, stateLoaded) {
        currentChapterIndex = if (storedChapters.isEmpty()) currentPage - 1
        else chapters.indexOfFirst { currentPage in it.startPage..it.endPage }.coerceAtLeast(0)
        if (stateLoaded) viewModel.updateReadingProgress(book.id, currentPage, activeChapterTitle)
    }
    LaunchedEffect(stateLoaded, modeOverride, fitOverride, coverOverride, rtlOverride) {
        if (stateLoaded) viewModel.saveReaderOptionsFor(book.id, modeOverride, fitOverride, coverOverride, rtlOverride)
    }

    val focusRequester = remember { FocusRequester() }
    // 关闭弹窗或工具栏后自动恢复根画布焦点，确保音量键翻页持续有效
    LaunchedEffect(book.id, showChrome, showModeSheet, showTocSheet, showNoteDialog) {
        if (!showModeSheet && !showTocSheet && !showNoteDialog) {
            runCatching { focusRequester.requestFocus() }
        }
    }
    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(paperColor)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { event ->
                val key = event.nativeKeyEvent
                if (uiState.volumeKeyPageTurn && key.keyCode in setOf(android.view.KeyEvent.KEYCODE_VOLUME_UP, android.view.KeyEvent.KEYCODE_VOLUME_DOWN)) {
                    if (key.action == android.view.KeyEvent.ACTION_UP) {
                        val delta = if (key.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) 1 else -1
                        if (readerMode == ReaderLayoutMode.DUAL_PAGE) {
                            val spreads = com.example.ui.components.ComicSpreads(totalPages, true, readerCover)
                            val nextSpread = (spreads.indexOf(currentPage) + delta).coerceIn(0, spreads.count - 1)
                            currentPage = spreads.firstPage(nextSpread)
                        } else {
                            currentPage = (currentPage + delta).coerceIn(1, totalPages)
                        }
                        seekSequence++
                    }
                    true
                } else false
            }
            .testTag("reader_screen_root")
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {

                val loadPageCallback: suspend (Int, Int) -> android.graphics.Bitmap = remember(book.id, viewModel) {
                    { targetPage, maxPixels -> viewModel.renderPage(book.id, targetPage, maxPixels) }
                }
                val cachedPageCallback: (Int, Int) -> android.graphics.Bitmap? = remember(book, viewModel) {
                    { targetPage, maxPixels -> viewModel.cachedPage(book, targetPage, maxPixels) }
                }
                val cachedPageSizeCallback: (Int) -> Pair<Int, Int>? = remember(book, viewModel) {
                    { targetPage -> viewModel.cachedPageSize(book, targetPage) }
                }
                val loadRegionCallback: suspend (Int, Float, Float, Int) -> android.graphics.Bitmap? = remember(book.id, viewModel) {
                    { targetPage, top, bottom, pixels -> viewModel.renderPageRegion(book.id, targetPage, top, bottom, pixels) }
                }
                if (!stateLoaded) {
                    Box(Modifier.fillMaxSize().background(paperColor))
                } else PublicationPageCanvas(
                    publicationId = book.id,
                    page = currentPage,
                    seekSequence = seekSequence,
                    totalPages = totalPages,
                    mode = readerMode,
                    expanded = isExpandedTablet,
                    coverSingle = readerCover,
                    rightToLeft = rtlOverride ?: (readerMode == ReaderLayoutMode.RTL_PAGER),
                    fitMode = readerFit,
                    pageGapDp = uiState.readerPageGapDp,
                    preloadBefore = uiState.preloadBefore,
                    preloadAfter = uiState.preloadAfter,
                    initialScale = if (restored?.page == currentPage && initialPage == null) restored?.scale ?: 1f else 1f,
                    initialPanX = if (restored?.page == currentPage && initialPage == null) restored?.panX ?: 0f else 0f,
                    initialPanY = if (restored?.page == currentPage && initialPage == null) restored?.panY ?: 0f else 0f,
                    initialOffsetFraction = if (restored?.page == currentPage && initialPage == null) restored?.offsetFraction ?: 0f else 0f,
                    nativeSize = viewModel::nativePageSize,
                    zoomCommand = zoomCommand,
                    loadPage = loadPageCallback,
                    cachedPage = cachedPageCallback,
                    cachedPageSize = cachedPageSizeCallback,
                    loadRegion = loadRegionCallback,
                    onPrefetch = { pages -> viewModel.prefetchPages(book.id, pages, currentPage) },
                    onPageChanged = { currentPage = it },
                    onReachedEnd = { end ->
                        if (end && !isAtEnd) viewModel.markReadingCompleted(book.id)
                        isAtEnd = end
                    },
                    onViewportChanged = { p, fraction, scale, panX, panY ->
                        viewModel.updateViewport(book.id, p, fraction, scale, panX, panY)
                    },
                    onNextPage = {
                        if (currentPage < totalPages) {
                            currentPage++
                        }
                    },
                    onPrevPage = {
                        if (currentPage > 1) {
                            currentPage--
                        }
                    },
                    onToggleChrome = { showChrome = !showChrome }
                )


            // Brightness Dimming Overlay
            val dimAlpha = ((1f - readerBrightness) * 0.65f).coerceIn(0f, 0.65f)
            if (dimAlpha > 0.02f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = dimAlpha))
                )
            }

            // High-Contrast Transient Top Bar Chrome (全屏模式不叠加系统栏边距，紧凑高度)
            val reduceMotion = LocalAsterReduceMotion.current
            androidx.compose.animation.AnimatedVisibility(
                visible = showChrome,
                enter = if (reduceMotion) androidx.compose.animation.EnterTransition.None else slideInVertically(
                    animationSpec = AsterMotion.intOffsetSpatialSpec,
                    initialOffsetY = { -it }
                ) + fadeIn(AsterMotion.fastEffectsSpec),
                exit = if (reduceMotion) androidx.compose.animation.ExitTransition.None else slideOutVertically(
                    animationSpec = AsterMotion.intOffsetSpatialSpec,
                    targetOffsetY = { -it }
                ) + fadeOut(AsterMotion.fastEffectsSpec),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shadowElevation = 6.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    AsterHeaderRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = frozenTopInset)
                            .heightIn(min = com.asterreader.core.designsystem.AsterLayout.HeaderHeight)
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier.asterHeaderAction().testTag("reader_back_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "返回",
                                    modifier = Modifier.size(com.asterreader.core.designsystem.AsterLayout.HeaderIconSize),
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Column(modifier = Modifier.padding(start = 2.dp, end = 8.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = book.title,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (book.isVaultProtected) {
                                        Icon(
                                            imageVector = Icons.Outlined.Lock,
                                            contentDescription = "已锁定",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = activeChapterTitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {


                            val isBookmarked = currentPage in bookmarkedPages
                            IconButton(
                                onClick = {
                                    viewModel.toggleBookmark(book.id, currentPage, activeChapterTitle)
                                },
                                modifier = Modifier.asterHeaderAction().testTag("reader_bookmark_btn")
                            ) {
                                Icon(
                                    imageVector = if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                    contentDescription = "书签",
                                    modifier = Modifier.size(com.asterreader.core.designsystem.AsterLayout.HeaderIconSize),
                                    tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                            }

                            if (isExpandedTablet) {
                                IconButton(
                                    onClick = { tabletSideDrawerOpen = !tabletSideDrawerOpen },
                                    modifier = Modifier.asterHeaderAction().testTag("reader_tablet_drawer_toggle")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Tune,
                                        contentDescription = "阅读设置",
                                        modifier = Modifier.size(com.asterreader.core.designsystem.AsterLayout.HeaderIconSize),
                                        tint = if (tabletSideDrawerOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Unified Bottom Floating Island (Merged Progress Scrub Bar + Bottom Option Buttons)
            androidx.compose.animation.AnimatedVisibility(
                visible = showChrome,
                enter = if (LocalAsterReduceMotion.current) androidx.compose.animation.EnterTransition.None else slideInVertically(
                    animationSpec = AsterMotion.intOffsetSpatialSpec,
                    initialOffsetY = { it / 2 }
                ) + fadeIn(AsterMotion.fastEffectsSpec),
                exit = if (LocalAsterReduceMotion.current) androidx.compose.animation.ExitTransition.None else slideOutVertically(
                    animationSpec = AsterMotion.intOffsetSpatialSpec,
                    targetOffsetY = { it / 2 }
                ) + fadeOut(AsterMotion.fastEffectsSpec),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shadowElevation = 12.dp,
                    border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .widthIn(max = 500.dp)
                        .testTag("reader_unified_bottom_bar")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        // Top Half: Progress Scrub Bar + Chapter Step
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = {
                                    if (storedChapters.isNotEmpty() && currentChapterIndex > 0) {
                                        currentChapterIndex--
                                        currentPage = chapters[currentChapterIndex].startPage
                                    } else {
                                        currentPage = (currentPage - 10).coerceAtLeast(1)
                                    }
                                    seekSequence++
                                },
                                modifier = Modifier.weight(1f),
                                enabled = currentPage > 1,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SkipPrevious,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (storedChapters.isNotEmpty() && currentChapterIndex > 0) "上一话" else "前 10 页",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 3
                                )                            }

        val displayPage = sliderPreview?.roundToInt()?.coerceIn(1, totalPages) ?: currentPage
        val displayPercent = ((displayPage.toFloat() / totalPages) * 100).roundToInt()
        Text(
            text = "$displayPage / $totalPages · $displayPercent%",
            style = MaterialTheme.typography.labelMedium,
            fontFamily = RobotoMonoFontFamily,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1.4f),
            textAlign = TextAlign.Center
        )

                            TextButton(
                                onClick = {
                                    if (storedChapters.isNotEmpty() && currentChapterIndex < chapters.lastIndex) {
                                        currentChapterIndex++
                                        currentPage = chapters[currentChapterIndex].startPage
                                    } else {
                                        currentPage = (currentPage + 10).coerceAtMost(totalPages)
                                    }
                                    seekSequence++
                                },
                                modifier = Modifier.weight(1f),
                                enabled = currentPage < totalPages,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = if (storedChapters.isNotEmpty() && currentChapterIndex < chapters.lastIndex) "下一话" else "后 10 页",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 3
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.Default.SkipNext,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        val isRtlSlider = (rtlOverride ?: (readerMode == ReaderLayoutMode.RTL_PAGER)) &&
                            readerMode != ReaderLayoutMode.VERTICAL_SCROLL
                        androidx.compose.runtime.CompositionLocalProvider(
                            androidx.compose.ui.platform.LocalLayoutDirection provides
                                if (isRtlSlider) androidx.compose.ui.unit.LayoutDirection.Rtl
                                else androidx.compose.ui.unit.LayoutDirection.Ltr
                        ) {
                            Slider(
                                value = sliderPreview ?: currentPage.toFloat(),
                                onValueChange = { sliderPreview = it },
                                onValueChangeFinished = {
                                    sliderPreview?.let {
                                        currentPage = it.roundToInt().coerceIn(1, totalPages)
                                        seekSequence++
                                    }
                                    sliderPreview = null
                                },
                                valueRange = 1f..totalPages.toFloat(),
                                colors = SliderDefaults.colors(
                                    thumbColor = MaterialTheme.colorScheme.primary,
                                    activeTrackColor = MaterialTheme.colorScheme.primary,
                                    inactiveTrackColor = MaterialTheme.colorScheme.secondaryContainer
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(24.dp)
                                    .testTag("reader_progress_slider")
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // 漫画控制区：等宽 48dp 触控区，窄屏与大字体下绝不溢出裁切
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            ReaderIslandButton(
                                icon = Icons.AutoMirrored.Filled.FormatListBulleted,
                                label = "目录",
                                modifier = Modifier.weight(1f),
                                onClick = { tocSheetTab = 0; showTocSheet = true }
                            )

                            ReaderIslandButton(
                                icon = Icons.Outlined.Tune,
                                label = "设置",
                                isActive = showModeSheet,
                                modifier = Modifier.weight(1f),
                                onClick = { showModeSheet = true }
                            )

                            ReaderIslandButton(
                                icon = Icons.Outlined.AutoStories,
                                label = "笔记",
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    editingNote = null
                                    noteDraftText = ""
                                    noteDraftColor = "GREEN"
                                    showNoteDialog = true
                                }
                            )

                            val isBookmarked = currentPage in bookmarkedPages
                            ReaderIslandButton(
                                icon = if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                label = "书签",
                                isActive = isBookmarked,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    viewModel.toggleBookmark(book.id, currentPage, activeChapterTitle)
                                }
                            )
                        }
                    }
                }
            }

            // 末页自然浮现「继续阅读下一卷」卡片（进出场对称滑移）
            androidx.compose.animation.AnimatedVisibility(
                visible = isAtEnd && nextVolume != null && !showChrome,
                enter = if (LocalAsterReduceMotion.current) androidx.compose.animation.EnterTransition.None else slideInVertically(
                    animationSpec = AsterMotion.intOffsetSpatialSpec,
                    initialOffsetY = { it / 2 }
                ) + fadeIn(AsterMotion.fastEffectsSpec),
                exit = if (LocalAsterReduceMotion.current) androidx.compose.animation.ExitTransition.None else slideOutVertically(
                    animationSpec = AsterMotion.intOffsetSpatialSpec,
                    targetOffsetY = { it / 2 }
                ) + fadeOut(AsterMotion.fastEffectsSpec),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                nextVolume?.let { next ->
                    Surface(
                        onClick = { viewModel.openNextVolume(book) },
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        shadowElevation = 8.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f, fill = false)) {
                                Text("已读完本卷", style = MaterialTheme.typography.labelSmall)
                                Text(
                                    text = "下一卷：${next.title}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(Icons.Default.SkipNext, contentDescription = "下一卷")
                        }
                    }
                }
            }

            // 默认隐藏；仅在用户开启「常驻状态条」且底部工具岛收起时显示，彻底消除与底栏重叠
            androidx.compose.animation.AnimatedVisibility(
                visible = showMiniStatusPill && !showChrome,
                enter = if (LocalAsterReduceMotion.current) androidx.compose.animation.EnterTransition.None else fadeIn(AsterMotion.fastEffectsSpec),
                exit = if (LocalAsterReduceMotion.current) androidx.compose.animation.ExitTransition.None else fadeOut(AsterMotion.fastEffectsSpec),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .displayCutoutPadding().navigationBarsPadding().padding(end = 2.dp, bottom = 2.dp)
            ) {
                Surface(
                    shape = androidx.compose.foundation.shape.CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = AsterReaderPalette.StatusOpacity),
                    modifier = Modifier.testTag("reader_mini_status_pill")
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = AsterReaderPalette.StatusHorizontalPadding,
                            vertical = AsterReaderPalette.StatusVerticalPadding),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isAtEnd) "已读完" else
                                "$currentPage / $totalPages · ${((currentPage.toFloat() / totalPages) * 100).toInt().coerceAtMost(99)}%",
                            fontFamily = RobotoMonoFontFamily,
                            fontSize = AsterReaderPalette.StatusFontSize,
                            lineHeight = AsterReaderPalette.StatusFontSize,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.wrapContentHeight(Alignment.CenterVertically)
                        )
                    }
                }
            }
        }

        // Tablet Collapsible Right-Hand Supporting Drawer（用 expandHorizontally 平滑让出画布，避免首帧突缩）
        AnimatedVisibility(
            visible = isExpandedTablet && tabletSideDrawerOpen,
            enter = if (LocalAsterReduceMotion.current) androidx.compose.animation.EnterTransition.None else expandHorizontally(
                animationSpec = AsterMotion.intSizeSpatialSpec,
                expandFrom = Alignment.End
            ) + fadeIn(AsterMotion.fastEffectsSpec),
            exit = if (LocalAsterReduceMotion.current) androidx.compose.animation.ExitTransition.None else shrinkHorizontally(
                animationSpec = AsterMotion.intSizeSpatialSpec,
                shrinkTowards = Alignment.End
            ) + fadeOut(AsterMotion.fastEffectsSpec)
        ) {
            TabletReaderSidePanel(
                chapters = chapters,
                annotations = annotations,
                currentChapterIndex = currentChapterIndex,
                topInset = frozenTopInset,
                uiState = uiState,
                currentMode = readerMode, currentFit = readerFit, currentCover = readerCover,
                selectedTab = tabletSideTab,
                viewModel = viewModel,
                onSelectTab = { tabletSideTab = it },
                onClose = { tabletSideDrawerOpen = false },
                onSelectLayoutMode = { modeOverride = it; if (it != ReaderLayoutMode.DUAL_PAGE) rtlOverride = null },
                onSelectFit = { fitOverride = it },
                rightToLeft = rtlOverride ?: (readerMode == ReaderLayoutMode.RTL_PAGER),
                onRightToLeft = { rtlOverride = it },
                onReset = { modeOverride = null; fitOverride = null; coverOverride = null; rtlOverride = null },
                showStatus = showMiniStatusPill,
                onShowStatus = viewModel::setReaderShowStatusBar,
                onToggleCoverOffset = { coverOverride = it },
                onSelectChapter = { idx, chapter ->
                    currentChapterIndex = idx
                    currentPage = chapter.startPage
                    seekSequence++
                },
                onJumpToPage = { p ->
                    currentPage = p.coerceIn(1, totalPages)
                    seekSequence++
                },
                onWriteNote = { existing ->
                    editingNote = existing
                    noteDraftText = existing?.noteText.orEmpty()
                    noteDraftColor = existing?.colorName ?: "GREEN"
                    showNoteDialog = true
                }
            )
        }
    }

    // 底部抽屉式阅读设置；系统返回/下滑只关闭设置，保留当前阅读位置。
    if (showModeSheet) {
        ModalBottomSheet(
            onDismissRequest = { showModeSheet = false },
            sheetState = com.asterreader.core.designsystem.rememberAsterSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            com.asterreader.core.designsystem.AsterSettingsScale {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .testTag("reader_settings_page")
                ) {
                    com.asterreader.core.designsystem.AsterPreferenceHeader("阅读设置", { showModeSheet = false }, "返回阅读")
                    Column(
                        Modifier
                            .weight(1f, fill = false)
                            .align(Alignment.CenterHorizontally)
                            .widthIn(max = com.asterreader.core.designsystem.AsterPreferenceLayout.ContentMaxWidth)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = com.asterreader.core.designsystem.AsterLayout.PagePadding)
                            .padding(top = com.asterreader.core.designsystem.AsterLayout.ControlSpacing)
                    ) {
                        ReaderSettingsContent(
                            uiState, viewModel, readerMode, readerFit, readerCover,
                            rtlOverride ?: (readerMode == ReaderLayoutMode.RTL_PAGER),
                            onMode = { modeOverride = it; if (it != ReaderLayoutMode.DUAL_PAGE) rtlOverride = null },
                            onFit = { fitOverride = it }, onCover = { coverOverride = it },
                            onRightToLeft = { rtlOverride = it },
                            onReset = { modeOverride = null; fitOverride = null; coverOverride = null; rtlOverride = null },
                            showStatus = showMiniStatusPill, onShowStatus = viewModel::setReaderShowStatusBar
                        )
                        if (isAtEnd && book.series.isNotBlank()) {
                            TextButton(onClick = { showModeSheet = false; viewModel.openNextVolume(book) }) { Text("下一卷") }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                    }
                }
            }
        }
    }

    // TOC & Bookmarks/Notes Bottom Sheet
    if (showTocSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTocSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (tocSheetTab == 0) "目录" else "书签与笔记 (${annotations.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (tocSheetTab == 1) {
                        TextButton(onClick = {
                            editingNote = null
                            noteDraftText = ""
                            noteDraftColor = "GREEN"
                            showNoteDialog = true
                        }) { Text("写笔记") }
                    }
                }
                AsterSettingsChoice(
                    options = listOf(
                        AsterChoice("目录", Icons.AutoMirrored.Filled.FormatListBulleted),
                        AsterChoice("书签与笔记", Icons.Default.Bookmark)
                    ),
                    selectedIndex = tocSheetTab,
                    onSelect = { tocSheetTab = it }
                )
                if (tocSheetTab == 0) {
                    val tocListState = androidx.compose.foundation.lazy.rememberLazyListState(
                        initialFirstVisibleItemIndex = (currentChapterIndex - 2).coerceIn(0, (chapters.size - 1).coerceAtLeast(0))
                    )
                    LazyColumn(
                        state = tocListState,
                        modifier = Modifier.weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(chapters, key = { _, ch -> ch.id }, contentType = { _, _ -> "toc_item" }) { index, ch ->
                            val isCurrent = index == currentChapterIndex
                            Surface(
                                onClick = {
                                    currentChapterIndex = index
                                    currentPage = ch.startPage
                                    seekSequence++
                                    showTocSheet = false
                                },
                                shape = MaterialTheme.shapes.medium,
                                color = if (isCurrent) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = ch.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isCurrent) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "第 ${ch.startPage} 页",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontFamily = RobotoMonoFontFamily,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                } else {
                    if (annotations.isEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("还没有书签或笔记", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = {
                                editingNote = null
                                noteDraftText = ""
                                noteDraftColor = "GREEN"
                                showNoteDialog = true
                            }) { Text("为第 $currentPage 页写一条笔记") }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f, fill = false),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(annotations, key = { _, item -> item.id }, contentType = { _, _ -> "note_item" }) { _, item ->
                                val tint = when (item.colorName) {
                                    "YELLOW" -> com.asterreader.core.designsystem.AnnotationYellow
                                    "BLUE" -> com.asterreader.core.designsystem.AnnotationBlue
                                    "PINK" -> com.asterreader.core.designsystem.AnnotationPink
                                    else -> com.asterreader.core.designsystem.AnnotationGreen
                                }
                                Surface(
                                    onClick = {
                                        currentPage = item.pageNumber.coerceIn(1, totalPages)
                                        seekSequence++
                                        showTocSheet = false
                                    },
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Box(Modifier.padding(top = 5.dp).size(10.dp).clip(CircleShape).background(tint))
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text(
                                                    text = "第 ${item.pageNumber} 页 · ${if (item.type == "BOOKMARK") "书签" else "笔记"}",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                if (item.createdAtText.isNotBlank()) {
                                                    Text(item.createdAtText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                            }
                                            if (item.noteText.isNotBlank()) {
                                                Text(item.noteText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                                            } else if (item.quoteText.isNotBlank()) {
                                                Text(item.quoteText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                        IconButton(onClick = {
                                            editingNote = item
                                            noteDraftText = item.noteText
                                            noteDraftColor = item.colorName
                                            showNoteDialog = true
                                        }) {
                                            Icon(Icons.Outlined.Edit, contentDescription = "编辑", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
    }

    if (showNoteDialog) {
        val target = editingNote
        val targetPage = target?.pageNumber ?: currentPage
        val dismissNote: () -> Unit = {
            if (!savingNote) {
                showNoteDialog = false
                editingNote = null
                noteDraftText = ""
            }
        }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = dismissNote,
            title = { Text(if (target == null) "第 $targetPage 页笔记" else "编辑第 $targetPage 页笔记") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("标记色", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        listOf(
                            "GREEN" to com.asterreader.core.designsystem.AnnotationGreen,
                            "YELLOW" to com.asterreader.core.designsystem.AnnotationYellow,
                            "BLUE" to com.asterreader.core.designsystem.AnnotationBlue,
                            "PINK" to com.asterreader.core.designsystem.AnnotationPink
                        ).forEach { (name, color) ->
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(color)
                                    .border(
                                        width = if (noteDraftColor == name) 2.5.dp else 1.dp,
                                        color = if (noteDraftColor == name) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                        shape = CircleShape
                                    )
                                    .clickable(enabled = !savingNote) { noteDraftColor = name }
                            )
                        }
                    }
                    androidx.compose.material3.OutlinedTextField(
                        value = noteDraftText,
                        onValueChange = { noteDraftText = it.take(2000) },
                        label = { Text("写下此刻的想法") },
                        enabled = !savingNote,
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !savingNote && (noteDraftText.isNotBlank() || target != null),
                    onClick = {
                        savingNote = true
                        val trimmed = noteDraftText.trim()
                        if (target != null) {
                            viewModel.updateAnnotation(
                                target.copy(
                                    noteText = trimmed,
                                    colorName = noteDraftColor,
                                    type = if (trimmed.isBlank()) "BOOKMARK" else "NOTE"
                                ),
                                onSaved = {
                                    savingNote = false
                                    showNoteDialog = false
                                    editingNote = null
                                    noteDraftText = ""
                                }
                            )
                        } else {
                            viewModel.addAnnotation(
                                bookId = book.id,
                                chapterTitle = activeChapterTitle,
                                pageNumber = currentPage,
                                quoteText = "",
                                noteText = trimmed,
                                colorName = noteDraftColor,
                                type = "NOTE",
                                onSaved = {
                                    savingNote = false
                                    showNoteDialog = false
                                    editingNote = null
                                    noteDraftText = ""
                                }
                            )
                        }
                    }
                ) { Text(if (savingNote) "保存中…" else "保存") }
            },
            dismissButton = {
                Row {
                    if (target != null) {
                        TextButton(enabled = !savingNote, onClick = {
                            viewModel.deleteAnnotation(target.id)
                            dismissNote()
                        }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                    }
                    TextButton(enabled = !savingNote, onClick = dismissNote) { Text("取消") }
                }
            }
        )
    }

}

@Composable
private fun ReaderIslandButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    isActive: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        color = if (isActive) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        modifier = modifier.heightIn(min = com.asterreader.core.designsystem.AsterLayout.TouchTarget)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * 平板右侧边栏：同步提供「设置 / 目录 / 笔记」三栏完整阅读工作流。
 */
@Composable
private fun TabletReaderSidePanel(
    chapters: List<ChapterEntity>,
    annotations: List<com.example.data.local.AnnotationEntity>,
    currentChapterIndex: Int,
    topInset: androidx.compose.ui.unit.Dp,
    uiState: AsterUiState,
    currentMode: ReaderLayoutMode,
    currentFit: String,
    currentCover: Boolean,
    selectedTab: Int,
    viewModel: AsterViewModel,
    onSelectTab: (Int) -> Unit,
    onClose: () -> Unit,
    onSelectLayoutMode: (ReaderLayoutMode) -> Unit,
    onSelectFit: (String) -> Unit,
    rightToLeft: Boolean,
    onRightToLeft: (Boolean) -> Unit,
    onReset: () -> Unit,
    showStatus: Boolean,
    onShowStatus: (Boolean) -> Unit,
    onToggleCoverOffset: (Boolean) -> Unit,
    onSelectChapter: (Int, ChapterEntity) -> Unit,
    onJumpToPage: (Int) -> Unit,
    onWriteNote: (com.example.data.local.AnnotationEntity?) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 4.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier
            .width(320.dp)
            .fillMaxHeight()
            .testTag("tablet_reader_side_panel")
    ) {
        Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
            AsterHeaderRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = topInset)
                    .heightIn(min = com.asterreader.core.designsystem.AsterLayout.HeaderHeight)
                    .padding(horizontal = com.asterreader.core.designsystem.AsterLayout.PagePadding),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoStories,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = when (selectedTab) { 1 -> "目录"; 2 -> "书签与笔记"; else -> "阅读设置" },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                IconButton(onClick = onClose, modifier = Modifier.asterHeaderAction()) {
                    Icon(Icons.Default.Close, contentDescription = "收起", modifier = Modifier.size(18.dp))
                }
            }

            AsterSettingsChoice(
                listOf(
                    AsterChoice("设置", Icons.Outlined.Tune),
                    AsterChoice("目录", Icons.AutoMirrored.Filled.FormatListBulleted),
                    AsterChoice("笔记", Icons.Default.Bookmark)
                ),
                selectedTab.coerceIn(0, 2),
                onSelectTab,
                Modifier.padding(horizontal = 16.dp),
                compact = true
            )

            Spacer(modifier = Modifier.height(12.dp))

            when (selectedTab) {
                0 -> Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ReaderSettingsContent(uiState, viewModel, currentMode, currentFit, currentCover, rightToLeft,
                        onSelectLayoutMode, onSelectFit, onToggleCoverOffset, onRightToLeft, onReset,
                        showStatus, onShowStatus)
                }
                1 -> {
                    val sideTocState = androidx.compose.foundation.lazy.rememberLazyListState(
                        initialFirstVisibleItemIndex = (currentChapterIndex - 2).coerceIn(0, (chapters.size - 1).coerceAtLeast(0))
                    )
                    LazyColumn(
                        state = sideTocState,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        itemsIndexed(chapters, key = { _, ch -> ch.id }, contentType = { _, _ -> "side_toc" }) { idx, ch ->
                            val active = idx == currentChapterIndex
                            Surface(
                                onClick = { onSelectChapter(idx, ch) },
                                shape = MaterialTheme.shapes.medium,
                                color = if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = ch.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                        color = if (active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "第 ${ch.startPage} 页",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = RobotoMonoFontFamily,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
                else -> Column(
                    modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(onClick = { onWriteNote(null) }) { Text("为当前页写笔记") }
                    if (annotations.isEmpty()) {
                        Text("还没有书签或笔记", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(annotations, key = { _, item -> item.id }, contentType = { _, _ -> "side_note" }) { _, item ->
                                Surface(
                                    onClick = { onJumpToPage(item.pageNumber) },
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text("第 ${item.pageNumber} 页", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                            if (item.noteText.isNotBlank()) {
                                                Text(item.noteText, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                        IconButton(onClick = { onWriteNote(item) }) {
                                            Icon(Icons.Outlined.Edit, contentDescription = "编辑", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
