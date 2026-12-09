package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.asterreader.core.designsystem.AsterLayout
import com.asterreader.core.designsystem.AsterChoice
import com.asterreader.core.designsystem.AsterSettingsChoice
import com.example.data.remote.WebDavService
import com.example.data.remote.DavConnection
import com.example.ui.WebDavViewModel
import com.example.ui.components.AsterSettingsGroup
import com.example.ui.components.AsterSettingsRow
import com.example.ui.components.AsterSubScreenHeader
import com.example.ui.components.AsterSwitchRow

@Composable
fun WebDavScreen(onBack: () -> Unit, onOpenBook: (String) -> Unit = {}, viewModel: WebDavViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    DisposableEffect(viewModel) { onDispose { viewModel.cancel() } }
    val back = { if (!viewModel.back()) onBack() }
    BackHandler(enabled = state.editing || state.connection != null || !com.example.ui.components.LocalRootHandlesBack.current, onBack = back)
    var removing by remember { mutableStateOf<DavConnection?>(null) }
    var filterText by remember(state.connection?.id, state.path) { mutableStateOf("") }
    var onlyCached by remember(state.connection?.id, state.path) { mutableStateOf(false) }
    val filteredEntries = remember(state.entries, state.cachedPaths, filterText, onlyCached) {
        val q = filterText.trim()
        state.entries.filter { entry ->
            (q.isEmpty() || entry.name.contains(q, ignoreCase = true)) &&
                (!onlyCached || entry.directory || entry.path in state.cachedPaths)
        }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).statusBarsPadding().testTag("webdav_screen")) {
        AsterSubScreenHeader(if (state.editing) if (state.editConnection == null) "添加连接" else "编辑连接" else state.connection?.name ?: "WebDAV", back)
        if (state.busy) {
            val fraction = state.progressFraction
            if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (state.busy || state.error != null || state.message != null) Row(
            Modifier.widthIn(max = AsterLayout.SettingsContentMaxWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
                .padding(horizontal = AsterLayout.PagePadding), verticalAlignment = Alignment.CenterVertically) {
            Text(state.error ?: if (state.busy) state.progress ?: "正在读取" else state.message.orEmpty(), Modifier.weight(1f),
                color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodySmall)
            if (state.busy) IconButton(onClick = viewModel::cancel) { Icon(Icons.Outlined.Close, "取消读取") }
            else if (state.error != null && !state.editing) IconButton(onClick = viewModel::retry) { Icon(Icons.Outlined.Refresh, "重试") }
        }
        LazyColumn(Modifier.weight(1f).widthIn(max = AsterLayout.SettingsContentMaxWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
            .navigationBarsPadding().imePadding(), contentPadding = PaddingValues(horizontal = AsterLayout.PagePadding, vertical = AsterLayout.BottomSpacing),
            verticalArrangement = Arrangement.spacedBy(AsterLayout.GroupSpacing)) {
            if (state.editing) item(key = "connection-editor") {
                key(state.editConnection?.id) {
                    WebDavConnectionEditor(state.editConnection, state.busy, viewModel)
                }
            } else if (state.connection == null) {
                item(key = "add") { AsterSettingsGroup { AsterSettingsRow("添加连接", leadingIcon = Icons.Outlined.Add, onClick = { viewModel.edit() }) } }
                if (state.connections.isEmpty() && !state.busy) item(key = "empty") { Text("还没有连接", style = MaterialTheme.typography.bodyMedium) }
                items(state.connections, key = { "connection:${it.id}" }, contentType = { "connection" }) { connection ->
                    val hostLabel = runCatching { android.net.Uri.parse(connection.address).host.orEmpty() }.getOrDefault("")
                    AsterSettingsGroup {
                        AsterSettingsRow(
                            title = connection.name,
                            leadingIcon = Icons.Outlined.Cloud,
                            trailingText = listOfNotNull(hostLabel.takeIf(String::isNotBlank), if (connection.allowHttp) "HTTP" else null).joinToString(" · "),
                            onClick = { viewModel.browse(connection) }
                        )
                        WebDavActions {
                            OutlinedButton(onClick = { viewModel.edit(connection) }, enabled = !state.busy, modifier = it) { Icon(Icons.Outlined.Edit, null, Modifier.size(ButtonDefaults.IconSize)); Spacer(Modifier.width(ButtonDefaults.IconSpacing)); Text("编辑") }
                            OutlinedButton(onClick = { removing = connection }, enabled = !state.busy, modifier = it) { Icon(Icons.Outlined.LinkOff, null, Modifier.size(ButtonDefaults.IconSize)); Spacer(Modifier.width(ButtonDefaults.IconSpacing)); Text("移除") }
                        }
                    }
                }
            } else {
                val activeConnection = state.connection
                item(key = "path") {
                    Column(verticalArrangement = Arrangement.spacedBy(AsterLayout.ControlSpacing)) {
                        val segments = remember(state.path) {
                            state.path.trim('/').split('/').filter(String::isNotEmpty)
                        }
                        val breadcrumbScroll = rememberScrollState()
                        LaunchedEffect(state.path) {
                            breadcrumbScroll.animateScrollTo(breadcrumbScroll.maxValue)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(breadcrumbScroll),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            TextButton(
                                onClick = { if (!state.busy && state.path.isNotEmpty() && activeConnection != null) viewModel.browse(activeConnection, "") },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                            ) { Text("根目录", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                            segments.forEachIndexed { idx, seg ->
                                Text("/", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                                val targetPath = segments.take(idx + 1).joinToString("/") + "/"
                                TextButton(
                                    onClick = { if (!state.busy && targetPath != state.path && activeConnection != null) viewModel.browse(activeConnection, targetPath) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = android.net.Uri.decode(seg),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 160.dp)
                                    )
                                }
                            }
                        }
                        if (state.entries.size > 6) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = filterText,
                                    onValueChange = { filterText = it },
                                    placeholder = { Text("筛选当前目录") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                FilterChip(
                                    selected = onlyCached,
                                    onClick = { onlyCached = !onlyCached },
                                    label = { Text("已下载") }
                                )
                            }
                        }
                        WebDavActions {
                            OutlinedButton(onClick = viewModel::retry, enabled = !state.busy, modifier = it) { Icon(Icons.Outlined.Refresh, null, Modifier.size(ButtonDefaults.IconSize)); Spacer(Modifier.width(ButtonDefaults.IconSpacing)); Text("刷新") }
                            Button(onClick = viewModel::scan, enabled = !state.busy, modifier = it) { Icon(Icons.Outlined.FolderOpen, null, Modifier.size(ButtonDefaults.IconSize)); Spacer(Modifier.width(ButtonDefaults.IconSpacing)); Text("导入此目录") }
                        }
                    }
                }
                if (filteredEntries.isEmpty() && !state.busy && state.error == null) item(key = "empty-folder") {
                    Text(if (state.entries.isEmpty()) "目录为空" else "没有匹配的条目", style = MaterialTheme.typography.bodyMedium)
                }
                items(filteredEntries, key = { "entry:${it.path}" }, contentType = { if (it.directory) "dir" else "file" }) { entry ->
                    val statusTag = when {
                        entry.directory -> "打开"
                        entry.path in state.cachedPaths -> {
                            if (entry.size > 0) "${com.example.data.local.LibraryRepository.formatSize(entry.size)} · 已下载" else "已下载"
                        }
                        entry.size > 0 -> "${com.example.data.local.LibraryRepository.formatSize(entry.size)} · 读取"
                        else -> "读取"
                    }
                    AsterSettingsGroup {
                        AsterSettingsRow(entry.name, leadingIcon = if (entry.directory) Icons.Outlined.Folder else Icons.Outlined.Description,
                            trailingText = statusTag,
                            onClick = {
                                val conn = activeConnection ?: return@AsterSettingsRow
                                if (!state.busy) {
                                    if (entry.directory) viewModel.browse(conn, entry.path) else viewModel.importFile(entry, onOpenBook)
                                }
                            })
                    }
                }
            }
        }
    }
    removing?.let { connection -> AlertDialog(onDismissRequest = { removing = null }, title = { Text("移除连接") },
        text = { Text("将删除此连接与已下载的文件。云端文件与阅读记录保留。") },
        confirmButton = { TextButton(onClick = { removing = null; viewModel.remove(connection) }) { Icon(Icons.Outlined.LinkOff, null, Modifier.size(ButtonDefaults.IconSize)); Spacer(Modifier.width(ButtonDefaults.IconSpacing)); Text("移除") } },
        dismissButton = { TextButton(onClick = { removing = null }) { Icon(Icons.Outlined.Close, null, Modifier.size(ButtonDefaults.IconSize)); Spacer(Modifier.width(ButtonDefaults.IconSpacing)); Text("取消") } }) }
}

@Composable
private fun WebDavActions(content: @Composable (Modifier) -> Unit) {
    if (LocalDensity.current.fontScale >= 1.5f) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(AsterLayout.GroupSpacing)) { content(Modifier.fillMaxWidth()) }
    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AsterLayout.GroupSpacing)) { content(Modifier.weight(1f)) }
}

@Composable
private fun WebDavConnectionEditor(connection: DavConnection?, busy: Boolean, viewModel: WebDavViewModel) {
    var name by remember { mutableStateOf(connection?.name.orEmpty()) }
    var address by remember { mutableStateOf(connection?.address ?: "https://") }
    var username by remember { mutableStateOf(connection?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var keepPassword by remember { mutableStateOf(connection != null) }
    var showPassword by remember { mutableStateOf(false) }
    var service by remember { mutableStateOf(WebDavService.fromAddress(connection?.address.orEmpty())) }
    var choosingService by remember { mutableStateOf(false) }
    var http by remember { mutableStateOf(connection?.allowHttp ?: false) }
    DisposableEffect(Unit) {
        onDispose { password = ""; showPassword = false }
    }
    Column(verticalArrangement = Arrangement.spacedBy(AsterLayout.GroupSpacing)) {
        AsterSettingsGroup {
            AsterSettingsRow("服务商", leadingIcon = Icons.Outlined.Cloud, trailingText = service.title,
                onClick = { if (!busy) choosingService = !choosingService })
            if (choosingService) AsterSettingsChoice(
                options = WebDavService.entries.map { AsterChoice(it.title, Icons.Outlined.Cloud) },
                selectedIndex = service.ordinal, onSelect = { index ->
                    if (!busy) {
                        val selected = WebDavService.entries[index]
                        if (selected != service) {
                            name = selected.title
                            address = selected.initialAddress
                            username = ""
                            password = ""
                            keepPassword = false
                            showPassword = false
                            http = false
                            service = selected
                        }
                        choosingService = false
                    }
                })
        }
        Text(service.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        OutlinedTextField(name, { name = it.take(80) }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text("名称") })
        OutlinedTextField(address, { address = it.take(4096); if (address != connection?.address) keepPassword = false }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), label = { Text("WebDAV 地址") })
        OutlinedTextField(username, { username = it.take(512) }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text(if (service == WebDavService.NUTSTORE) "邮箱" else "用户名") })
        if (connection != null) AsterSwitchRow("保留密码", checked = keepPassword, onCheckedChange = {
            if (!busy) {
                keepPassword = it
                if (it) { password = ""; showPassword = false }
            }
        })
        if (!keepPassword) OutlinedTextField(password, { password = it.take(4096) }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
            label = { Text(if (service == WebDavService.NUTSTORE || service == WebDavService.NEXTCLOUD) "应用密码" else "密码") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = { IconButton(onClick = { showPassword = !showPassword }) { Icon(if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (showPassword) "隐藏密码" else "显示密码") } })
        AsterSwitchRow("允许 HTTP", checked = http, onCheckedChange = { if (!busy) http = it })
        if (http) Text("HTTP 以明文传输账号和内容。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        WebDavActions {
            OutlinedButton(onClick = { viewModel.save(name, address, username, password.toCharArray(), http, false, keepPassword) },
                enabled = !busy && name.isNotBlank() && address.isNotBlank(), modifier = it) { Icon(Icons.Outlined.Wifi, null, Modifier.size(ButtonDefaults.IconSize)); Spacer(Modifier.width(ButtonDefaults.IconSpacing)); Text("测试") }
            Button(onClick = { viewModel.save(name, address, username, password.toCharArray(), http, true, keepPassword) },
                enabled = !busy && name.isNotBlank() && address.isNotBlank(), modifier = it) { Icon(Icons.Outlined.Save, null, Modifier.size(ButtonDefaults.IconSize)); Spacer(Modifier.width(ButtonDefaults.IconSpacing)); Text("保存") }
        }
    }
}
