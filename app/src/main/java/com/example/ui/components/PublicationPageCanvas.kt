package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.onClick
import com.asterreader.core.designsystem.LocalAsterReduceMotion
import com.asterreader.core.designsystem.AsterMotion
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.example.ui.ReaderLayoutMode
import com.asterreader.core.model.ReaderViewport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

data class ReaderZoomCommand(val sequence: Int = 0, val delta: Float = 0f)

private enum class ReaderTapZone { LEFT, CENTER, RIGHT }

/** 只保留布局引用，触摸时查询实时坐标，不向组合回写滚动位置。 */
private class ReaderCoordinates {
    var layout: LayoutCoordinates? = null

    fun rootX(localX: Float): Float = layout?.takeIf { it.isAttached }
        ?.localToRoot(Offset(localX, 0f))?.x ?: localX

    fun tapZone(rootX: Float): ReaderTapZone {
        val bounds = layout?.takeIf { it.isAttached }?.boundsInRoot() ?: return ReaderTapZone.CENTER
        return when {
            rootX < bounds.left + bounds.width * 0.25f -> ReaderTapZone.LEFT
            rootX > bounds.left + bounds.width * 0.75f -> ReaderTapZone.RIGHT
            else -> ReaderTapZone.CENTER
        }
    }
}

/**
 * 漫画渲染画布：
 * 1. 条漫页内进度按「当前页 + 页内比例」上报，旋转/重建后可恢复；
 * 2. 触点中心双击缩放、双指缩放、图片边缘翻页；
 * 3. 双页对开独立排版；
 * 4. 翻页前预热相邻页，放大时叠加原始分辨率条带。
 */
@Composable
fun PublicationPageCanvas(
    publicationId: String,
    page: Int,
    totalPages: Int,
    mode: ReaderLayoutMode,
    expanded: Boolean,
    coverSingle: Boolean = true,
    rightToLeft: Boolean = mode == ReaderLayoutMode.RTL_PAGER,
    fitMode: String = "适合屏幕",
    pageGapDp: Int = 0,
    preloadBefore: Int = 3,
    preloadAfter: Int = 6,
    initialScale: Float = 1f,
    initialPanX: Float = 0f,
    initialPanY: Float = 0f,
    initialOffsetFraction: Float = 0f,
    zoomCommand: ReaderZoomCommand = ReaderZoomCommand(),
    loadPage: suspend (Int, Int) -> Bitmap,
    cachedPage: (Int, Int) -> Bitmap? = { _, _ -> null },
    cachedPageSize: (Int) -> Pair<Int, Int>? = { null },
    seekSequence: Int = 0,
    nativeSize: (Bitmap) -> Pair<Int, Int>? = { null },
    loadRegion: suspend (Int, Float, Float, Int) -> Bitmap? = { _, _, _, _ -> null },
    onPrefetch: (List<Int>) -> Unit = {},
    onPageChanged: (Int) -> Unit,
    onViewportChanged: (page: Int, offsetFraction: Float, scale: Float, panX: Float, panY: Float) -> Unit,
    onNextPage: () -> Unit = {},
    onPrevPage: () -> Unit = {},
    onReachedEnd: (Boolean) -> Unit = {},
    onToggleChrome: () -> Unit
) {
    val reduceMotion = LocalAsterReduceMotion.current
    var zoomScale by remember(publicationId, page) { mutableFloatStateOf(initialScale.coerceIn(1f, 4f)) }
    var panX by remember(publicationId, page) { mutableFloatStateOf(initialPanX) }
    var panY by remember(publicationId, page) { mutableFloatStateOf(initialPanY) }
    // 按 (publicationId, mode) 隔离缩放页集合，避免切模式或回收 item 后残留 true 锁死滚动
    val zoomedPages = remember(publicationId, mode) { mutableStateMapOf<Int, Boolean>() }
    val canvasCoordinates = remember { ReaderCoordinates() }
    val currentZoomScale by rememberUpdatedState(zoomScale)
    val currentPanX by rememberUpdatedState(panX)
    val currentPanY by rememberUpdatedState(panY)
    val reportPage by rememberUpdatedState(onPageChanged)
    val reportViewport by rememberUpdatedState(onViewportChanged)
    val reportEnd by rememberUpdatedState(onReachedEnd)

    val pageRatios = remember(publicationId) { mutableStateMapOf<Int, Float>() }
    var previousPage by remember(publicationId) { mutableIntStateOf(page) }
    // 按移动方向优先预热，避免快速反向滚动时仍先解码远处页面。
    val prefetchOwner = LocalLifecycleOwner.current
    LaunchedEffect(publicationId, page, totalPages, mode, preloadBefore, preloadAfter, prefetchOwner) {
        prefetchOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val direction = if (page >= previousPage) 1 else -1
            previousPage = page
            val neighbors = readerPrefetchPages(page, totalPages, direction, preloadBefore, preloadAfter)
            onPrefetch(neighbors)
            awaitCancellation()
        }
    }

    Box(Modifier.fillMaxSize().testTag("publication_canvas")
        .onPlaced { canvasCoordinates.layout = it }
        .readerCenterTap(onToggleChrome)) {
    if (mode == ReaderLayoutMode.VERTICAL_SCROLL) {
        val list = rememberLazyListState(initialFirstVisibleItemIndex = (page - 1).coerceIn(0, totalPages - 1))
        var lastReported by remember(publicationId) { mutableIntStateOf(page) }
        LaunchedEffect(list, totalPages) {
            snapshotFlow {
                list.layoutInfo.totalItemsCount == totalPages &&
                    list.layoutInfo.visibleItemsInfo.lastOrNull()?.index == totalPages - 1 && !list.canScrollForward
            }.distinctUntilChanged().collect { reportEnd(it) }
        }
        var restored by remember(publicationId) { mutableStateOf(false) }

        // 恢复页内滚动比例：首帧布局完成后按比例跳转
        LaunchedEffect(publicationId, list, initialOffsetFraction) {
            if (restored || initialOffsetFraction <= 0f) return@LaunchedEffect
            val restorePage = page
            val (_, offset, info) = snapshotFlow {
                Triple(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset,
                    list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == restorePage - 1 && pageRatios[restorePage] != null })
            }.first { (index, offset, info) -> index != restorePage - 1 || offset != 0 || info != null }
            if (info != null && offset == 0 && list.firstVisibleItemIndex == restorePage - 1) {
                list.scrollToItem(restorePage - 1, (info.size * initialOffsetFraction).toInt())
                restored = true
            }
        }

        var programmaticScroll by remember(publicationId) { mutableStateOf(false) }
        var consumedSeek by remember(publicationId) { mutableIntStateOf(seekSequence) }
        LaunchedEffect(page, seekSequence) {
            if (page != lastReported || consumedSeek != seekSequence) {
                consumedSeek = seekSequence
                zoomedPages.clear()
                programmaticScroll = true
                try {
                    val target = (page - 1).coerceIn(0, totalPages - 1)
                    list.scrollToItem(target)
                    // 首次布局可能仍用加载占位高度，解码后的真实尺寸不能使跳页退回前页。
                    val settled = kotlinx.coroutines.withTimeoutOrNull(2_000) {
                        snapshotFlow {
                            Triple(list.isScrollInProgress, list.firstVisibleItemIndex, pageRatios[target + 1])
                        }.first { (scrolling, index, ratio) -> scrolling || index != target || ratio != null }
                    }
                    if (settled != null && !settled.first && settled.second == target && settled.third != null) {
                        androidx.compose.runtime.withFrameNanos { }
                        if (!list.isScrollInProgress && list.firstVisibleItemIndex == target) list.scrollToItem(target)
                    }
                } finally {
                    lastReported = page
                    programmaticScroll = false
                }
            }
        }
        LaunchedEffect(list, totalPages) {
            snapshotFlow {
                if (programmaticScroll) return@snapshotFlow null
                val visibleItems = list.layoutInfo.visibleItemsInfo
                val atLastPage = list.layoutInfo.totalItemsCount == totalPages &&
                    visibleItems.lastOrNull()?.index == totalPages - 1 && !list.canScrollForward
                val visible = if (atLastPage) visibleItems.lastOrNull() else visibleItems.firstOrNull()
                val size = visible?.size ?: 0
                val offset = if (atLastPage) 0 else list.firstVisibleItemScrollOffset
                ReaderViewport(
                    page = (visible?.index ?: list.firstVisibleItemIndex) + 1,
                    offsetFraction = if (size > 0) (offset.toFloat() / size).coerceIn(0f, 0.999f) else 0f,
                    scale = currentZoomScale, panX = currentPanX, panY = currentPanY
                )
            }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { position ->
                    if (lastReported != position.page) {
                        lastReported = position.page
                        reportPage(position.page)
                    }
                    reportViewport(position.page, position.offsetFraction, position.scale, position.panX, position.panY)
                }
        }
        LazyColumn(
            state = list,
            userScrollEnabled = zoomScale <= 1.01f && zoomedPages.isEmpty(),
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(pageGapDp.coerceIn(0, 24).dp)
        ) {
            items(totalPages, key = { it }, contentType = { "comic_page" }) { index ->
                androidx.compose.runtime.DisposableEffect(publicationId, mode, index) {
                    onDispose { zoomedPages.remove(index + 1) }
                }
                DocumentPage(
                    publicationId = publicationId,
                    page = index + 1,
                    load = loadPage,
                    cachedPage = cachedPage,
                    nativeSize = nativeSize,
                    tapZone = canvasCoordinates::tapZone,
                    loadRegion = loadRegion,
                    onToggleChrome = onToggleChrome,
                    onNext = onNextPage,
                    onPrev = onPrevPage,
                    modifier = Modifier.fillMaxWidth(),
                    knownRatio = pageRatios[index + 1] ?: cachedPageSize(index + 1)?.let {
                        it.first.toFloat() / it.second
                    } ?: 0f,
                    onRatio = { pageRatios[index + 1] = it },
                    resetToken = if (index + 1 == page) page else 0,
                    zoomCommand = zoomCommand,
                    active = index + 1 == page,
                    fitMode = fitMode,
                    vertical = true,
                    startScale = if (index == page - 1) initialScale else 1f,
                    startPanX = if (index == page - 1) initialPanX else 0f,
                    startPanY = if (index == page - 1) initialPanY else 0f,
                    onZoomChanged = { scale, x, y ->
                        if (scale > 1.01f) zoomedPages[index + 1] = true else zoomedPages.remove(index + 1)
                        if (index + 1 == page) { zoomScale = scale; panX = x; panY = y }
                    }
                )
            }
        }
    } else {
        val spreads = remember(totalPages, mode, expanded, coverSingle) {
            ComicSpreads(totalPages, mode == ReaderLayoutMode.DUAL_PAGE, coverSingle)
        }
        val pager = androidx.compose.runtime.key(spreads) {
            rememberPagerState(initialPage = spreads.indexOf(page), pageCount = { spreads.count })
        }
        val scope = rememberCoroutineScope()
        var lastReported by remember(publicationId, spreads) { mutableIntStateOf(page) }
        var consumedSeek by remember(publicationId, spreads) { mutableIntStateOf(seekSequence) }
        LaunchedEffect(page, seekSequence, spreads) {
            if (page != lastReported || consumedSeek != seekSequence) {
                consumedSeek = seekSequence
                zoomedPages.clear()
                val targetIndex = spreads.indexOf(page)
                val delta = kotlin.math.abs(targetIndex - pager.currentPage)
                if (delta == 1 && !reduceMotion) {
                    pager.animateScrollToPage(targetIndex, animationSpec = AsterMotion.fastSpatialSpec)
                } else {
                    pager.scrollToPage(targetIndex)
                }
            }
        }
        LaunchedEffect(pager, spreads) {
            var reportedPage: Int? = null
            snapshotFlow {
                ReaderViewport(spreads.firstPage(pager.settledPage), scale = currentZoomScale,
                    panX = currentPanX, panY = currentPanY)
            }.distinctUntilChanged().collect { position ->
                lastReported = position.page
                if (reportedPage != position.page) {
                    reportedPage = position.page
                    reportPage(position.page)
                    reportEnd(spreads.indexOf(position.page) == spreads.count - 1)
                }
                reportViewport(position.page, 0f, position.scale, position.panX, position.panY)
            }
        }
        HorizontalPager(
            state = pager,
            userScrollEnabled = zoomScale <= 1.01f && zoomedPages.isEmpty(),
            reverseLayout = rightToLeft,
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize()
        ) { index ->
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                for (number in spreads.pages(index).let { if (rightToLeft) it.reversed() else it }) {
                    if (number <= totalPages) {
                        androidx.compose.runtime.DisposableEffect(publicationId, mode, number) {
                            onDispose { zoomedPages.remove(number) }
                        }
                        DocumentPage(
                            publicationId = publicationId,
                            page = number,
                            load = loadPage,
                            cachedPage = cachedPage,
                            nativeSize = nativeSize,
                            tapZone = canvasCoordinates::tapZone,
                            rightToLeft = rightToLeft,
                            loadRegion = loadRegion,
                            onToggleChrome = onToggleChrome,
                            onNext = {
                                scope.launch {
                                    if (pager.currentPage < pager.pageCount - 1) {
                                        if (reduceMotion) pager.scrollToPage(pager.currentPage + 1)
                                        else pager.animateScrollToPage(pager.currentPage + 1, animationSpec = AsterMotion.defaultSpatialSpec)
                                    } else {
                                        onNextPage()
                                    }
                                }
                            },
                            onPrev = {
                                scope.launch {
                                    if (pager.currentPage > 0) {
                                        if (reduceMotion) pager.scrollToPage(pager.currentPage - 1)
                                        else pager.animateScrollToPage(pager.currentPage - 1, animationSpec = AsterMotion.defaultSpatialSpec)
                                    } else {
                                        onPrevPage()
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize(),
                            resetToken = if (number == page) page else 0,
                            zoomCommand = zoomCommand,
                            active = number == page,
                            fitMode = fitMode,
                            vertical = false,
                            startScale = if (number == page) initialScale else 1f,
                            startPanX = if (number == page) initialPanX else 0f,
                            startPanY = if (number == page) initialPanY else 0f,
                            onZoomChanged = { scale, x, y ->
                                if (scale > 1.01f) zoomedPages[number] = true else zoomedPages.remove(number)
                                if (number == page) { zoomScale = scale; panX = x; panY = y }
                            }
                        )
                    }
                }
            }
        }
    }
    }
}

/** 单页绘制。加载新分辨率时保留旧图，避免每次缩放都闪一次转圈。 */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun DocumentPage(
    publicationId: String,
    page: Int,
    load: suspend (Int, Int) -> Bitmap,
    cachedPage: (Int, Int) -> Bitmap?,
    nativeSize: (Bitmap) -> Pair<Int, Int>?,
    tapZone: (Float) -> ReaderTapZone,
    rightToLeft: Boolean = false,
    loadRegion: suspend (Int, Float, Float, Int) -> Bitmap?,
    onToggleChrome: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    modifier: Modifier,
    knownRatio: Float = 0f,
    onRatio: (Float) -> Unit = {},
    resetToken: Int,
    zoomCommand: ReaderZoomCommand,
    active: Boolean,
    fitMode: String,
    vertical: Boolean,
    startScale: Float,
    startPanX: Float,
    startPanY: Float,
    onZoomChanged: (Float, Float, Float) -> Unit
) {
    val reduceMotion = LocalAsterReduceMotion.current
    val zoomScope = rememberCoroutineScope()
    val scaleAnim = remember(publicationId, page, resetToken) { androidx.compose.animation.core.Animatable(startScale.coerceIn(1f, 4f)) }
    val txAnim = remember(publicationId, page, resetToken) { androidx.compose.animation.core.Animatable(0f) }
    val tyAnim = remember(publicationId, page, resetToken) { androidx.compose.animation.core.Animatable(0f) }
    val scale = scaleAnim.value
    val translation = Offset(txAnim.value, tyAnim.value)
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val coordinates = remember { ReaderCoordinates() }
    val currentTapZone by rememberUpdatedState(tapZone)
    val currentRightToLeft by rememberUpdatedState(rightToLeft)
    val nextPage by rememberUpdatedState(onNext)
    val previousPage by rememberUpdatedState(onPrev)
    val view = LocalView.current
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val gestureEdges by rememberUpdatedState(WindowInsets.systemGestures.getLeft(density, direction) to WindowInsets.systemGestures.getRight(density, direction))
    var consumedZoom by remember(publicationId, page) { mutableIntStateOf(zoomCommand.sequence) }
    LaunchedEffect(zoomCommand.sequence, active) {
        if (consumedZoom != zoomCommand.sequence) {
            consumedZoom = zoomCommand.sequence
            if (active) {
                val targetScale = if (zoomCommand.delta == 0f) 1f else (scaleAnim.value + zoomCommand.delta).coerceIn(1f, 4f)
                val limitX = viewport.width * (targetScale - 1f) / 2f
                val limitY = viewport.height * (targetScale - 1f) / 2f
                val targetTx = if (targetScale <= 1.01f) 0f else txAnim.value.coerceIn(-limitX, limitX)
                val targetTy = if (targetScale <= 1.01f) 0f else tyAnim.value.coerceIn(-limitY, limitY)
                if (reduceMotion) {
                    scaleAnim.snapTo(targetScale); txAnim.snapTo(targetTx); tyAnim.snapTo(targetTy)
                } else {
                    launch { scaleAnim.animateTo(targetScale, AsterMotion.fastSpatialSpec) }
                    launch { txAnim.animateTo(targetTx, AsterMotion.fastSpatialSpec) }
                    launch { tyAnim.animateTo(targetTy, AsterMotion.fastSpatialSpec) }
                }
            }
        }
    }
    val reportZoom by rememberUpdatedState(onZoomChanged)
    LaunchedEffect(publicationId, page, resetToken) {
        snapshotFlow {
            val s = scaleAnim.value
            val limitX = viewport.width * (s - 1f) / 2f
            val limitY = viewport.height * (s - 1f) / 2f
            Triple(s, if (limitX > 0f) txAnim.value / limitX else 0f,
                if (limitY > 0f) tyAnim.value / limitY else 0f)
        }.distinctUntilChanged().collect { (zoom, x, y) -> reportZoom(zoom, x, y) }
    }

    // 保持 2.5M 原生清晰度（配合底层 RGB_565 内存已砍半），仅在跨过离散缩放档位时才重新计算
    val maxPixels by remember(page) {
        androidx.compose.runtime.derivedStateOf {
            when {
                scaleAnim.value >= 2.5f -> 4_500_000
                scaleAnim.value >= 1.5f -> 3_500_000
                else -> 2_500_000
            }
        }
    }

    // 触点中心缩放 + 平移：缩放前后让触点下的像素保持不动；手势中实时 snapTo 零延迟跟手。
    val transformModifier = Modifier.pointerInput(publicationId, page, resetToken) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val physicalX = coordinates.rootX(down.position.x)
            if (physicalX < gestureEdges.first || physicalX > view.width - gestureEdges.second) return@awaitEachGesture
            do {
                val event = awaitPointerEvent()
                val pressedCount = event.changes.count { it.pressed }
                val zoomChange = event.calculateZoom()
                val panChange = event.calculatePan()
                val curScale = scaleAnim.value
                val shouldHandle = pressedCount > 1 || curScale > 1.01f
                if (shouldHandle && (zoomChange != 1f || panChange != Offset.Zero)) {
                    if (viewport.width == 0 || viewport.height == 0) break
                    val newScale = (curScale * zoomChange).coerceIn(1f, 4f)
                    val factor = newScale / curScale
                    val centroid = event.calculateCentroid(useCurrent = true)
                    val center = Offset(viewport.width / 2f, viewport.height / 2f)
                    val c = centroid - center
                    val curTrans = Offset(txAnim.value, tyAnim.value)
                    var next = c - (c - curTrans) * factor + panChange
                    val limitX = viewport.width * (newScale - 1) / 2
                    val limitY = viewport.height * (newScale - 1) / 2
                    next = Offset(next.x.coerceIn(-limitX, limitX), next.y.coerceIn(-limitY, limitY))
                    val finalTrans = if (newScale <= 1.01f) Offset.Zero else next
                    if (newScale != curScale || finalTrans != curTrans) {
                        zoomScope.launch {
                            scaleAnim.snapTo(newScale)
                            txAnim.snapTo(finalTrans.x)
                            tyAnim.snapTo(finalTrans.y)
                        }
                    }
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            } while (event.changes.any { it.pressed })
        }
    }

    // 恢复缩放状态时同步还原平移比例
    LaunchedEffect(viewport, startScale) {
        if (viewport.width > 0 && scaleAnim.value > 1.01f && txAnim.value == 0f && tyAnim.value == 0f) {
            val limitX = viewport.width * (scaleAnim.value - 1) / 2
            val limitY = viewport.height * (scaleAnim.value - 1) / 2
            txAnim.snapTo(startPanX * limitX)
            tyAnim.snapTo(startPanY * limitY)
        }
    }

    var attempt by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    val currentCachedPage by rememberUpdatedState(cachedPage)
    val currentLoad by rememberUpdatedState(load)
    val initialBitmap = remember(publicationId, page, maxPixels, owner) { currentCachedPage(page, maxPixels) }
    val result by produceState<Result<Bitmap>?>(initialBitmap?.let { Result.success(it) }, publicationId, page, attempt, maxPixels, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                value = try {
                    Result.success(currentCachedPage(page, maxPixels) ?: currentLoad(page, maxPixels))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    value?.takeIf { it.isSuccess } ?: Result.failure(IllegalStateException("无法读取页面"))
                }
                awaitCancellation()
            } finally {
                value = null
            }
        }
    }

    // 换页时保留上一张位图作占位：预取命中缓存后几乎立刻替换，不再闪全屏转圈。
    // 只有超过 220ms 还没加载出来，才在角落补一个轻量指示器。
    var shown by remember(publicationId, page) { mutableStateOf<Bitmap?>(null) }
    val ready = result?.getOrNull()
    val displayed = ready ?: shown
    var slowLoad by remember(publicationId, page) { mutableStateOf(false) }
    LaunchedEffect(publicationId, page, displayed, ready) {
        slowLoad = false
        if (ready != null) return@LaunchedEffect
        delay(220)
        slowLoad = true
    }
    LaunchedEffect(ready) { if (ready != null) shown = ready }

    val fadeState = if (vertical) null else animateFloatAsState(
        targetValue = if (displayed != null) 1f else 0f,
        animationSpec = AsterMotion.effectsSpec(reduceMotion),
        label = "page-fade"
    )

    // 条漫模式：item 高度按图片真实比例撑开（而不是被最小高度截断成一条），
    // 这样长图才会连续滚动，短图也不会被拉伸变形。
    val pageRatio = remember(displayed, knownRatio) {
        val b = displayed
        val original = b?.let(nativeSize)
        if (original != null) original.first.toFloat() / original.second
        else if (b != null && b.width > 0 && b.height > 0) b.width.toFloat() / b.height else knownRatio
    }
    LaunchedEffect(pageRatio) { if (pageRatio > 0f) onRatio(pageRatio) }

    Box(
        modifier = modifier
            .then(if (!vertical) Modifier else if (pageRatio > 0f) Modifier.aspectRatio(pageRatio) else Modifier.heightIn(min = 320.dp))
            .clipToBounds()
            .onSizeChanged { viewport = it }
            .onPlaced { coordinates.layout = it }
            .then(transformModifier)
            .pointerInput(publicationId, page, resetToken) {
                detectTapGestures(
                    onDoubleTap = { tapOffset ->
                        if (currentTapZone(coordinates.rootX(tapOffset.x)) == ReaderTapZone.CENTER) {
                            // 中央连续点击逐次切换工具栏，不进入双击缩放判定。
                        } else if (scaleAnim.value > 1.01f) {
                            zoomScope.launch {
                                if (reduceMotion) {
                                    scaleAnim.snapTo(1f); txAnim.snapTo(0f); tyAnim.snapTo(0f)
                                } else {
                                    launch { scaleAnim.animateTo(1f, AsterMotion.fastSpatialSpec) }
                                    launch { txAnim.animateTo(0f, AsterMotion.fastSpatialSpec) }
                                    launch { tyAnim.animateTo(0f, AsterMotion.fastSpatialSpec) }
                                }
                            }
                        } else {
                            val targetScale = 2.2f
                            val centerX = viewport.width / 2f
                            val centerY = viewport.height / 2f
                            val offsetX = (centerX - tapOffset.x) * (targetScale - 1)
                            val offsetY = (centerY - tapOffset.y) * (targetScale - 1)
                            val limitX = viewport.width * (targetScale - 1) / 2
                            val limitY = viewport.height * (targetScale - 1) / 2
                            val targetX = offsetX.coerceIn(-limitX, limitX)
                            val targetY = offsetY.coerceIn(-limitY, limitY)
                            zoomScope.launch {
                                if (reduceMotion) {
                                    scaleAnim.snapTo(targetScale); txAnim.snapTo(targetX); tyAnim.snapTo(targetY)
                                } else {
                                    launch { scaleAnim.animateTo(targetScale, AsterMotion.fastSpatialSpec) }
                                    launch { txAnim.animateTo(targetX, AsterMotion.fastSpatialSpec) }
                                    launch { tyAnim.animateTo(targetY, AsterMotion.fastSpatialSpec) }
                                }
                            }
                        }
                    },
                    onTap = { tapOffset ->
                        val x = coordinates.rootX(tapOffset.x)
                        val zone = currentTapZone(x)
                        if (zone != ReaderTapZone.CENTER && scaleAnim.value <= 1.01f && !vertical) {
                            val left = zone == ReaderTapZone.LEFT
                            if (left == currentRightToLeft) nextPage() else previousPage()
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        when {
            result?.isFailure == true -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("第 $page 页无法读取，请检查文件", color = com.asterreader.core.designsystem.AsterReaderPalette.ComicInk)
                TextButton(onClick = { attempt++ }) {
                    Text("重试", color = com.asterreader.core.designsystem.AsterReaderPalette.ComicInk)
                }
            }
            displayed != null -> {
                val bitmap = displayed!!
                val pageImage = remember(bitmap) { bitmap.asImageBitmap() }
                val box = viewport
                val fitted = remember(box, bitmap.width, bitmap.height, vertical, fitMode) {
                    val original = nativeSize(bitmap)
                    fitRect(box, original?.first ?: bitmap.width, original?.second ?: bitmap.height, vertical, fitMode == "原始比例")
                }
                val layer = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = fadeState?.value ?: 1f
                        scaleX = scaleAnim.value
                        scaleY = scaleAnim.value
                        translationX = txAnim.value
                        translationY = tyAnim.value
                    }

                // 放大时请求可见条带的原始分辨率，与整页位图共用同一套 fitted 矩形，绝不双重偏移
                val detail = rememberRegion(
                    loadRegion = loadRegion,
                    page = page,
                    scale = scale,
                    translation = translation,
                    box = box,
                    fitted = fitted,
                    enabled = box.width > 0
                )

                val detailImage = remember(detail?.bitmap) { detail?.bitmap?.asImageBitmap() }

                Canvas(
                    modifier = layer.semantics {
                        contentDescription = "第 $page 页"
                        onClick("显示或隐藏阅读工具") { onToggleChrome(); true }
                        customActions = listOf(
                            CustomAccessibilityAction("上一页") { onPrev(); true },
                            CustomAccessibilityAction("下一页") { onNext(); true },
                            CustomAccessibilityAction("放大") {
                                zoomScope.launch { scaleAnim.snapTo((scaleAnim.value + 0.5f).coerceAtMost(4f)) }; true
                            },
                            CustomAccessibilityAction("缩小") {
                                zoomScope.launch {
                                    scaleAnim.snapTo((scaleAnim.value - 0.5f).coerceAtLeast(1f))
                                    txAnim.snapTo(0f); tyAnim.snapTo(0f)
                                }; true
                            }
                        )
                    }
                ) {
                    val bitmapQuality = if (scaleAnim.value > 1.05f) androidx.compose.ui.graphics.FilterQuality.Medium
                        else androidx.compose.ui.graphics.FilterQuality.Low
                    drawImage(
                        image = pageImage,
                        dstOffset = IntOffset(fitted.left.roundToInt(), fitted.top.roundToInt()),
                        dstSize = IntSize(fitted.width.roundToInt(), fitted.height.roundToInt()),
                        filterQuality = bitmapQuality
                    )
                    detail?.let { band ->
                        drawImage(
                            image = detailImage!!,
                            dstOffset = IntOffset(fitted.left.roundToInt(), (fitted.top + fitted.height * band.top).roundToInt()),
                            dstSize = IntSize(
                                fitted.width.roundToInt(),
                                (fitted.height * (band.bottom - band.top)).roundToInt().coerceAtLeast(1)
                            ),
                            filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium
                        )
                    }
                }
            }
            else -> CircularProgressIndicator()
        }
        if (displayed != null && slowLoad && ready == null) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                    .size(22.dp),
                strokeWidth = 2.dp
            )
        }
    }
}

private data class DetailBand(val bitmap: Bitmap, val top: Float, val bottom: Float)

/**
 * 由当前缩放/平移反推「屏幕上可见的画面纵向范围」，节流后请求原始分辨率条带。
 * 条带两侧各留 50% 余量，小幅拖动不必重新解码。
 */
@Composable
private fun rememberRegion(
    loadRegion: suspend (Int, Float, Float, Int) -> Bitmap?,
    page: Int,
    scale: Float,
    translation: Offset,
    box: IntSize,
    fitted: Rect,
    enabled: Boolean
): DetailBand? {
    if (!enabled || scale < 1.6f || box.height <= 0 || fitted.height <= 0f) return null
    val zoom = (scale * 4).roundToInt() / 4f
    val center = box.height / 2f
    val topPx = center + (0f - center - translation.y) / zoom
    val bottomPx = center + (box.height - center - translation.y) / zoom
    val rawTop = ((topPx - fitted.top) / fitted.height)
    val rawBottom = ((bottomPx - fitted.top) / fitted.height)
    val margin = (rawBottom - rawTop) * 0.5f
    val bandTop = (rawTop - margin).coerceIn(0f, 0.99f)
    val bandBottom = (rawBottom + margin).coerceIn(bandTop + 0.01f, 1f)
    if (bandBottom - bandTop > 0.92f) return null

    // 与 DocumentRenderSession 的 1/40 量化保持一致，避免同一视口反复解码
    val topKey = (bandTop * 40).roundToInt()
    val bottomKey = (bandBottom * 40).roundToInt()
    val quantizedTop = (topKey / 40f).coerceIn(0f, 0.975f)
    val quantizedBottom = (bottomKey / 40f).coerceIn(quantizedTop + 0.025f, 1f)
    val owner = LocalLifecycleOwner.current
    val state = produceState<DetailBand?>(null, page, zoom, topKey, bottomKey, box.width, box.height, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        try {
        delay(180)
        val height = ((quantizedBottom - quantizedTop) * fitted.height * zoom).roundToInt().coerceAtLeast(1)
        val pixels = (box.width * height * 1.25f).roundToInt().coerceIn(1_200_000, 4_500_000)
        value = try {
            loadRegion(page, quantizedTop, quantizedBottom, pixels)
                ?.let { DetailBand(it, quantizedTop, quantizedBottom) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        awaitCancellation()
        } finally { value = null }
        }
    }
    return state.value
}

/** 与 ContentScale.Fit 一致的绘制矩形；[natural] 为真时按 1:1 像素绘制。 */
private fun fitRect(
    box: IntSize,
    imageWidth: Int,
    imageHeight: Int,
    vertical: Boolean,
    natural: Boolean = false
): Rect {
    if (box.width <= 0 || box.height <= 0 || imageWidth <= 0 || imageHeight <= 0) return Rect.Zero
    if (natural) {
        val left = (box.width - imageWidth) / 2f
        val top = (box.height - imageHeight) / 2f
        return Rect(left, top, left + imageWidth, top + imageHeight)
    }
    if (vertical) {
        // 条漫按宽度铺满；短图高度小于最小容器高度时由 fitRect 统一居中，保证整页与高清条带坐标系 100% 重合
        val height = box.width.toFloat() * imageHeight / imageWidth
        val top = if (box.height > height) (box.height - height) / 2f else 0f
        return Rect(0f, top, box.width.toFloat(), top + height)
    }
    val scale = minOf(box.width.toFloat() / imageWidth, box.height.toFloat() / imageHeight)
    val width = imageWidth * scale
    val height = imageHeight * scale
    return Rect(
        left = (box.width - width) / 2f,
        top = (box.height - height) / 2f,
        right = (box.width + width) / 2f,
        bottom = (box.height + height) / 2f
    )
}
