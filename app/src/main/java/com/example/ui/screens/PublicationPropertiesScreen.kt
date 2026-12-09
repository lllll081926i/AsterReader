package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FindInPage
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.asterreader.core.designsystem.AsterLayout
import com.asterreader.core.designsystem.AsterPreferenceDivider
import com.asterreader.core.designsystem.AsterPreferenceGroup
import com.asterreader.core.designsystem.AsterPreferenceHeader
import com.asterreader.core.designsystem.AsterPreferenceItem
import com.asterreader.core.designsystem.AsterPreferenceLayout
import com.example.data.local.BookEntity
import com.example.ui.AsterViewModel

/** 公开作品草稿支持状态恢复，受保护作品草稿仅留在内存。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PublicationPropertiesScreen(book: BookEntity, section: String, model: AsterViewModel, onBack: () -> Unit) {
    val draftSaver = remember(book.id, book.isVaultProtected, book.isVaultEncrypted) {
        Saver<String, String>(
            save = { if (book.isVaultProtected || book.isVaultEncrypted) null else it },
            restore = { it }
        )
    }
    var title by rememberSaveable(book.id, stateSaver = draftSaver) { mutableStateOf(book.title) }
    var author by rememberSaveable(book.id, stateSaver = draftSaver) { mutableStateOf(book.author) }
    var series by rememberSaveable(book.id, stateSaver = draftSaver) { mutableStateOf(book.series) }
    var tags by rememberSaveable(book.id, stateSaver = draftSaver) { mutableStateOf(book.tagsCsv) }
    var synopsis by rememberSaveable(book.id, stateSaver = draftSaver) { mutableStateOf(book.synopsis) }
    var order by rememberSaveable(book.id, stateSaver = draftSaver) { mutableStateOf(book.seriesOrder.toString()) }
    var cover by rememberSaveable(book.id, stateSaver = draftSaver) { mutableStateOf(book.coverPage.coerceAtLeast(1).toString()) }
    var saving by remember { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf(false) }

    val allBooks by model.allBooks.collectAsStateWithLifecycle()
    val existingTags = remember(allBooks, section) {
        if (section != "metadata") emptyList()
        else allBooks.flatMap { it.tagsCsv.split(',', '，') }.map(String::trim).filter(String::isNotEmpty).distinct().sorted()
    }
    val existingSeries = remember(allBooks, section) {
        if (section !in setOf("metadata", "series")) emptyList()
        else allBooks.map { it.series.trim() }.filter(String::isNotEmpty).distinct().sorted()
    }

    // 选择封面页时，如果扫描入库书籍尚未建立总页数索引，自动先建索引；退出页面释放渲染会话
    var resolvedPages by remember(book.id, book.totalPages) { mutableIntStateOf(book.totalPages) }
    var indexingPages by remember(book.id, section) { mutableStateOf(false) }
    DisposableEffect(book.id, section) {
        onDispose { if (section == "cover") model.releaseReaderResources(book.id) }
    }
    LaunchedEffect(book.id, section, book.totalPages) {
        if (section == "cover" && resolvedPages <= 0) {
            indexingPages = true
            resolvedPages = runCatching { model.prepareReadingIndex(book.id).totalPages }.getOrDefault(0)
            indexingPages = false
        }
    }

    val modified = when (section) {
        "metadata" -> title != book.title || author != book.author || series != book.series || tags != book.tagsCsv || synopsis != book.synopsis
        "series" -> series != book.series || order != book.seriesOrder.toString()
        "cover" -> cover != book.coverPage.coerceAtLeast(1).toString()
        else -> false
    }
    val requestBack: () -> Unit = { if (modified && !saving) confirmExit = true else onBack() }
    BackHandler(enabled = modified || !com.example.ui.components.LocalRootHandlesBack.current, onBack = requestBack)
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).statusBarsPadding()) {
        AsterPreferenceHeader(when (section) {
            "metadata" -> "编辑作品信息"; "file" -> "文件属性"; "cover" -> "选择封面页"; else -> "系列与卷序"
        }, requestBack)
        Column(Modifier.weight(1f).widthIn(max = AsterPreferenceLayout.ContentMaxWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
            .verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding()
            .padding(horizontal = AsterLayout.PagePadding).padding(top = 8.dp, bottom = AsterLayout.PagePadding),
            verticalArrangement = Arrangement.spacedBy(AsterLayout.GroupSpacing)) {
            when (section) {
                "metadata" -> {
                    OutlinedTextField(title, { title = it }, label = { Text("标题") }, singleLine = true, enabled = !saving, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(author, { author = it }, label = { Text("作者") }, singleLine = true, enabled = !saving, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(series, { series = it }, label = { Text("系列") }, singleLine = true, enabled = !saving, modifier = Modifier.fillMaxWidth())
                    if (existingSeries.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(existingSeries.take(12), key = { it }) { item ->
                                FilterChip(
                                    selected = series.trim() == item,
                                    enabled = !saving,
                                    onClick = { series = item },
                                    label = { Text(item) }
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = tags,
                        onValueChange = { tags = it },
                        label = { Text("标签（多个用逗号分隔）") },
                        singleLine = true,
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (existingTags.isNotEmpty()) {
                        val currentSet = tags.split(',', '，').map(String::trim).filter(String::isNotEmpty).toSet()
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            existingTags.take(20).forEach { tag ->
                                val selected = tag in currentSet
                                FilterChip(
                                    selected = selected,
                                    enabled = !saving,
                                    onClick = {
                                        val next = if (selected) currentSet - tag else currentSet + tag
                                        tags = next.joinToString(", ")
                                    },
                                    label = { Text("#$tag") }
                                )
                            }
                        }
                    }
                    OutlinedTextField(synopsis, { synopsis = it }, label = { Text("简介") }, enabled = !saving, modifier = Modifier.fillMaxWidth(), minLines = 3)
                    Button(
                        enabled = !saving && title.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            saving = true
                            model.updateBookMetadata(book.id, title, author, series, synopsis, tags, onFinished = { ok ->
                                saving = false
                                if (ok) onBack()
                            })
                        }
                    ) { Text(if (saving) "正在保存…" else "保存") }
                }
                "series" -> {
                    OutlinedTextField(series, { series = it }, label = { Text("系列名称") }, singleLine = true, enabled = !saving, modifier = Modifier.fillMaxWidth())
                    if (existingSeries.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            existingSeries.take(16).forEach { item ->
                                FilterChip(
                                    selected = series.trim() == item,
                                    enabled = !saving,
                                    onClick = { series = item },
                                    label = { Text(item) }
                                )
                            }
                        }
                    }
                    OutlinedTextField(order, { order = it.filter(Char::isDigit).take(6) }, label = { Text("卷序") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, enabled = !saving, modifier = Modifier.fillMaxWidth())
                    Button(
                        enabled = !saving && order.toIntOrNull() != null,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            saving = true
                            model.moveSeriesOrder(book.id, series.trim(), order.toInt(), onFinished = { ok ->
                                saving = false
                                if (ok) onBack()
                            })
                        }
                    ) { Text(if (saving) "正在保存…" else "保存") }
                }
                "cover" -> {
                    val total = resolvedPages
                    val parsed = cover.toIntOrNull()
                    val valid = total > 0 && parsed != null && parsed in 1..total
                    var previewRetry by remember(book.id) { mutableIntStateOf(0) }
                    if (indexingPages) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("正在读取作品页数…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (total > 0) {
                        val previewPage = (parsed ?: book.coverPage).coerceIn(1, total)
                        val previewResult by produceState<Result<Bitmap>?>(null, book.id, previewPage, previewRetry) {
                            value = null
                            value = try {
                                Result.success(model.renderPage(book.id, previewPage, 600_000))
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                Result.failure(failure)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(260.dp)
                                .clip(MaterialTheme.shapes.large)
                                .background(MaterialTheme.colorScheme.surfaceContainerLow),
                            contentAlignment = Alignment.Center
                        ) {
                            when {
                                previewResult?.isSuccess == true -> {
                                    Image(
                                        bitmap = previewResult!!.getOrThrow().asImageBitmap(),
                                        contentDescription = "第 $previewPage 页预览",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize().padding(8.dp)
                                    )
                                }
                                previewResult?.isFailure == true -> {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("无法预览第 $previewPage 页", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        TextButton(onClick = { previewRetry++ }) { Text("重试") }
                                    }
                                }
                                else -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                            }
                        }
                        val quickPages = remember(total, previewPage) {
                            val base = (1..minOf(total, 12)).toMutableList()
                            if (previewPage !in base) base.add(previewPage)
                            base.sorted()
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(quickPages, key = { it }) { pageNum ->
                                Surface(
                                    onClick = { if (!saving) cover = pageNum.toString() },
                                    enabled = !saving,
                                    shape = MaterialTheme.shapes.medium,
                                    color = if (previewPage == pageNum) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    border = if (previewPage == pageNum) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null
                                ) {
                                    Text(
                                        text = "第 $pageNum 页",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (previewPage == pageNum) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = cover,
                        onValueChange = { cover = it.filter(Char::isDigit).take(6) },
                        label = { Text(if (total > 0) "封面页（1–$total）" else "正在获取页数") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        enabled = !saving && total > 0,
                        isError = total > 0 && !valid,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        enabled = !saving && valid,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            saving = true
                            model.setCoverPage(book.id, parsed!!, onFinished = { ok ->
                                saving = false
                                if (ok) onBack()
                            })
                        }
                    ) { Text(if (saving) "正在生成封面…" else "设为封面") }
                }
                "file" -> {
                    AsterPreferenceGroup("基本信息") {
                        PropertyRow("名称", book.title)
                        AsterPreferenceDivider()
                        PropertyRow("格式", book.format)
                        AsterPreferenceDivider()
                        PropertyRow("大小", book.fileSizeText.ifBlank { "未知" })
                        AsterPreferenceDivider()
                        PropertyRow("页数", if (book.totalPages > 0) "${book.totalPages} 页" else "首次打开时读取")
                        AsterPreferenceDivider()
                        PropertyRow("状态", when (book.sourceStatus) {
                            "AVAILABLE" -> "可用"; "MISSING" -> "已失效"; "ERROR" -> "读取失败"; else -> book.sourceStatus
                        })
                    }
                    AsterPreferenceGroup("存储来源") {
                        if (book.isVaultEncrypted) {
                            PropertyRow("存储", "文件保险库（AES-256-GCM 分块密文）")
                            AsterPreferenceDivider()
                            PropertyRow("校验", "读取时自动验证")
                        } else {
                            PropertyRow("目录", book.repositoryName.ifBlank { "手动导入" })
                            AsterPreferenceDivider()
                            PropertyRow("地址", book.filePath)
                        }
                    }
                    if (!book.isVaultEncrypted) {
                        AsterPreferenceGroup("维护") {
                            AsterPreferenceItem("复制来源地址", leadingIcon = Icons.Outlined.ContentCopy, onClick = {
                                clipboard.setText(AnnotatedString(book.filePath))
                                model.showSnackbar("已复制地址")
                            })
                            AsterPreferenceDivider()
                            AsterPreferenceItem("重新定位来源", leadingIcon = Icons.Outlined.FindInPage, onClick = {
                                model.beginRelocate(book.id)
                            })
                            AsterPreferenceDivider()
                            AsterPreferenceItem("重建封面", leadingIcon = Icons.Outlined.Refresh, onClick = {
                                model.setCoverPage(book.id, book.coverPage.coerceAtLeast(1))
                            })
                        }
                    }
                }
            }
        }
    }
    if (confirmExit) AlertDialog(onDismissRequest = { confirmExit = false },
        title = { Text("放弃未保存的修改？") },
        confirmButton = { TextButton(onClick = { confirmExit = false; onBack() }) { Text("放弃修改") } },
        dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("继续编辑") } })
}

@Composable
private fun PropertyRow(label: String, value: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = AsterLayout.PagePadding, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        androidx.compose.foundation.text.selection.SelectionContainer {
            Text(value.ifBlank { "未设置" }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}
