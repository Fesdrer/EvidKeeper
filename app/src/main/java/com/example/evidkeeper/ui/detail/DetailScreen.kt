package com.example.evidkeeper.ui.detail

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.evidkeeper.ui.components.YearMonthPickerDialog
import com.example.evidkeeper.util.FileType
import com.example.evidkeeper.util.classifyFile

// 颜色常量
private val StarYellow = Color(0xFFFFD700)
private val StarGrey = Color(0xFF9E9E9E)
private val illegalChars = setOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DetailScreen(
    viewModel: DetailViewModel,
    onBack: () -> Unit,
    onOpenExport: () -> Unit,
) {
    val item by viewModel.item.collectAsState()
    val loading by viewModel.loading.collectAsState()
    val context = LocalContext.current
    val toastMsg by viewModel.toastMessage.collectAsState()
    val isAdding by viewModel.isAdding.collectAsState()
    val pathStack by viewModel.pathStack.collectAsState()
    val dirs by viewModel.currentDirs.collectAsState()
    val files by viewModel.currentFiles.collectAsState()

    // 从导出页等其它页面返回时刷新当前目录，保证新生成的文件立即可见
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshChildren()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 系统返回：子目录内优先返回上级，根目录交给导航退出
    BackHandler(enabled = pathStack.isNotEmpty()) {
        viewModel.goUp()
    }

    // Toast 提示
    LaunchedEffect(toastMsg) {
        toastMsg?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }

    // ── 对话框状态 ──
    var showRenameItemDialog by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var renameFileTarget by remember { mutableStateOf<DocumentFile?>(null) }
    var deleteFileTarget by remember { mutableStateOf<DocumentFile?>(null) }
    var renameFolderTarget by remember { mutableStateOf<DocumentFile?>(null) }
    var deleteFolderTarget by remember { mutableStateOf<DocumentFile?>(null) }
    var moveFileTarget by remember { mutableStateOf<DocumentFile?>(null) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }
    // 操作进行中，防止重复点击
    var busy by remember { mutableStateOf(false) }

    // 长按菜单（同一时刻只打开一个）
    var folderMenuTarget by remember { mutableStateOf<DocumentFile?>(null) }
    var fileMenuTarget by remember { mutableStateOf<DocumentFile?>(null) }

    // 选择文件（支持多选，添加到当前所在目录）
    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) viewModel.addFiles(uris.toList())
    }

    Scaffold(
        topBar = {
            item?.let { itm ->
                Column(modifier = Modifier.statusBarsPadding()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 返回：有上级先回上级，否则退出详情页
                        IconButton(onClick = { if (!viewModel.goUp()) onBack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }

                        // 事项名称（点击改名）
                        TextButton(onClick = {
                            renameText = itm.meta.name
                            renameError = null
                            showRenameItemDialog = true
                        }) {
                            Text(
                                itm.meta.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }

                        Spacer(modifier = Modifier.weight(1f))

                        // 导出合并 PDF
                        IconButton(onClick = onOpenExport) {
                            Icon(Icons.Default.PictureAsPdf, contentDescription = "导出 PDF")
                        }

                        // 星标（点击切换）
                        IconButton(onClick = { viewModel.toggleImportant() }) {
                            Icon(
                                Icons.Default.Star,
                                contentDescription = if (itm.meta.important) "取消重要" else "设为重要",
                                tint = if (itm.meta.important) StarYellow else StarGrey,
                            )
                        }

                        // 时间（点击改年月）
                        TextButton(onClick = { showTimePicker = true }) {
                            Text(
                                "${itm.meta.year}-${"%02d".format(itm.meta.month)}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }

                    // 面包屑：仅在子目录内显示
                    if (pathStack.isNotEmpty()) {
                        Text(
                            text = (listOf(itm.meta.name) + pathStack.mapNotNull { it.name })
                                .joinToString(" › "),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .padding(bottom = 4.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                    enabled = !isAdding,
                ) {
                    if (isAdding) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("添加中…")
                    } else {
                        Icon(Icons.Default.Add, contentDescription = "添加文件")
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("添加文件")
                    }
                }

                OutlinedButton(
                    onClick = {
                        renameText = ""
                        renameError = null
                        showCreateFolderDialog = true
                    },
                ) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = null)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("新建文件夹")
                }
            }
        },
    ) { padding ->
        val itm = item
        when {
            itm == null && loading -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            itm == null -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("事项不存在", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            dirs.isEmpty() && files.isEmpty() -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (pathStack.isEmpty()) "暂无文件，点击下方 + 添加" else "此文件夹为空",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // 先文件夹
                    gridItems(dirs, key = { "d-${it.uri}" }) { dir ->
                        FolderGridItem(
                            folder = dir,
                            onClick = { viewModel.enterFolder(dir) },
                            onLongClick = {
                                folderMenuTarget = dir
                                fileMenuTarget = null
                            },
                        )

                        if (folderMenuTarget?.uri == dir.uri) {
                            DropdownMenu(
                                expanded = true,
                                onDismissRequest = { folderMenuTarget = null },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("改名") },
                                    onClick = {
                                        folderMenuTarget = null
                                        renameText = dir.name ?: ""
                                        renameError = null
                                        renameFolderTarget = dir
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                                    onClick = {
                                        folderMenuTarget = null
                                        deleteFolderTarget = dir
                                    },
                                )
                            }
                        }
                    }

                    // 再文件
                    gridItems(files, key = { "f-${it.uri}" }) { file ->
                        FileGridItem(
                            file = file,
                            onClick = { openFile(context, file) },
                            onLongClick = {
                                fileMenuTarget = file
                                folderMenuTarget = null
                            },
                        )

                        if (fileMenuTarget?.uri == file.uri) {
                            DropdownMenu(
                                expanded = true,
                                onDismissRequest = { fileMenuTarget = null },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("改名") },
                                    onClick = {
                                        fileMenuTarget = null
                                        val fullName = file.name ?: ""
                                        val dot = fullName.lastIndexOf('.')
                                        renameText = if (dot > 0) fullName.substring(0, dot) else fullName
                                        renameError = null
                                        renameFileTarget = file
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("移动到…") },
                                    onClick = {
                                        fileMenuTarget = null
                                        moveFileTarget = file
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                                    onClick = {
                                        fileMenuTarget = null
                                        deleteFileTarget = file
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // ── 改名（事项）对话框 ──
    if (showRenameItemDialog) {
        AlertDialog(
            onDismissRequest = { showRenameItemDialog = false; renameError = null },
            title = { Text("修改事项名称") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("名称") },
                    singleLine = true,
                    isError = renameError != null,
                    supportingText = renameError?.let { err -> { Text(err) } },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        val t = renameText.trim()
                        if (t.isEmpty()) { renameError = "名称不能为空"; return@TextButton }
                        if (t.any { it in illegalChars }) { renameError = "名称不能包含这些字符：\\ / : * ? \" < > |"; return@TextButton }
                        busy = true
                        viewModel.renameItem(t) { ok ->
                            busy = false
                            if (ok) { showRenameItemDialog = false; renameError = null }
                            else { renameError = "文件夹名冲突，请换一个名称" }
                        }
                    },
                ) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { showRenameItemDialog = false; renameError = null }) { Text("取消") } },
        )
    }

    // ── 时间选择对话框 ──
    if (showTimePicker && item != null) {
        YearMonthPickerDialog(
            initialYear = item!!.meta.year,
            initialMonth = item!!.meta.month,
            onConfirm = { y, m -> viewModel.changeTime(y, m); showTimePicker = false },
            onDismiss = { showTimePicker = false },
        )
    }

    // ── 文件改名对话框 ──
    renameFileTarget?.let { file ->
        val fullName = file.name ?: ""
        AlertDialog(
            onDismissRequest = { renameFileTarget = null; renameError = null },
            title = { Text("修改文件名") },
            text = {
                Column {
                    Text(
                        "扩展名将自动保留：${fullName.substringAfterLast('.', "")}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it },
                        label = { Text("主文件名") },
                        singleLine = true,
                        isError = renameError != null,
                        supportingText = renameError?.let { err -> { Text(err) } },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        val t = renameText.trim()
                        if (t.isEmpty()) { renameError = "文件名不能为空"; return@TextButton }
                        if (t.any { it in illegalChars }) { renameError = "名称不能包含这些字符：\\ / : * ? \" < > |"; return@TextButton }
                        busy = true
                        viewModel.renameFile(file, t) { ok ->
                            busy = false
                            if (ok) { renameFileTarget = null; renameError = null }
                            else { renameError = "改名失败，请检查文件名是否冲突" }
                        }
                    },
                ) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { renameFileTarget = null; renameError = null }) { Text("取消") } },
        )
    }

    // ── 文件删除对话框 ──
    deleteFileTarget?.let { file ->
        AlertDialog(
            onDismissRequest = { deleteFileTarget = null },
            title = { Text("删除文件") },
            text = { Text("确定删除文件「${file.name ?: ""}」？文件将移入回收站") },
            confirmButton = {
                TextButton(onClick = {
                    deleteFileTarget = null
                    viewModel.deleteFile(file)
                }) { Text("确定删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteFileTarget = null }) { Text("取消") } },
        )
    }

    // ── 新建文件夹对话框 ──
    if (showCreateFolderDialog) {
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false; renameError = null },
            title = { Text("新建文件夹") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("文件夹名称") },
                    singleLine = true,
                    isError = renameError != null,
                    supportingText = renameError?.let { err -> { Text(err) } },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        val t = renameText.trim()
                        if (t.isEmpty()) { renameError = "名称不能为空"; return@TextButton }
                        if (t.any { it in illegalChars }) { renameError = "名称不能包含这些字符：\\ / : * ? \" < > |"; return@TextButton }
                        if (t.equals("meta.json", ignoreCase = true)) { renameError = "名称不能使用 meta.json"; return@TextButton }
                        busy = true
                        viewModel.createFolder(t) { ok ->
                            busy = false
                            if (ok) { showCreateFolderDialog = false; renameError = null }
                            else { renameError = "创建失败，请检查名称或存储空间" }
                        }
                    },
                ) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { showCreateFolderDialog = false; renameError = null }) { Text("取消") } },
        )
    }

    // ── 文件夹改名对话框 ──
    renameFolderTarget?.let { folder ->
        AlertDialog(
            onDismissRequest = { renameFolderTarget = null; renameError = null },
            title = { Text("修改文件夹名称") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("文件夹名称") },
                    singleLine = true,
                    isError = renameError != null,
                    supportingText = renameError?.let { err -> { Text(err) } },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        val t = renameText.trim()
                        if (t.isEmpty()) { renameError = "名称不能为空"; return@TextButton }
                        if (t.any { it in illegalChars }) { renameError = "名称不能包含这些字符：\\ / : * ? \" < > |"; return@TextButton }
                        if (t.equals("meta.json", ignoreCase = true)) { renameError = "名称不能使用 meta.json"; return@TextButton }
                        busy = true
                        viewModel.renameFolder(folder, t) { ok ->
                            busy = false
                            if (ok) { renameFolderTarget = null; renameError = null }
                            else { renameError = "改名失败，请检查名称是否可用" }
                        }
                    },
                ) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { renameFolderTarget = null; renameError = null }) { Text("取消") } },
        )
    }

    // ── 删除文件夹确认 ──
    deleteFolderTarget?.let { folder ->
        AlertDialog(
            onDismissRequest = { deleteFolderTarget = null },
            title = { Text("删除文件夹") },
            text = { Text("确定删除文件夹「${folder.name ?: ""}」？文件夹内所有内容将移入回收站") },
            confirmButton = {
                TextButton(onClick = {
                    deleteFolderTarget = null
                    viewModel.deleteFolder(folder)
                }) { Text("确定删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteFolderTarget = null }) { Text("取消") } },
        )
    }

    // ── 移动文件对话框 ──
    moveFileTarget?.let { file ->
        item?.let { itm ->
            MoveFileDialog(
                viewModel = viewModel,
                file = file,
                root = itm.folder,
                rootName = itm.meta.name,
                onDismiss = { moveFileTarget = null },
            )
        }
    }
}

// ═══════════════════════════════════════════════════════════
// 文件夹网格项
// ═══════════════════════════════════════════════════════════

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderGridItem(
    folder: DocumentFile,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                shape = RoundedCornerShape(8.dp),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    Icon(
                        Icons.Default.Folder,
                        contentDescription = "文件夹",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = folder.name ?: "未命名文件夹",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 12.sp,
        )
    }
}

// ═══════════════════════════════════════════════════════════
// 文件网格项
// ═══════════════════════════════════════════════════════════

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileGridItem(
    file: DocumentFile,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val fileName = file.name ?: "未知"
    val fileType = classifyFile(fileName)
    val context = LocalContext.current

    // 只在 uri 或文件名变化时才重建 ImageRequest。
    // 原来每次重组都 new 一个请求，滚动/任意状态变化都会让 Coil 重新排队解码。
    val imageRequest = remember(file.uri, fileName) {
        ImageRequest.Builder(context)
            .data(file.uri)
            .crossfade(120)
            .size(TRUMBNAIL_PX)   // 缩略图固定解码尺寸，别把原图整张解码进内存
            .build()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 缩略图 / 图标
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            when (fileType) {
                FileType.IMAGE -> {
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = fileName,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                FileType.PDF -> {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = Color(0xFFD32F2F).copy(alpha = 0.1f),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Default.PictureAsPdf,
                                    contentDescription = null,
                                    tint = Color(0xFFD32F2F),
                                    modifier = Modifier.size(32.dp),
                                )
                                Text("PDF", fontSize = 10.sp, color = Color(0xFFD32F2F))
                            }
                        }
                    }
                }
                FileType.TXT -> {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = Color(0xFF1976D2).copy(alpha = 0.1f),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Default.Description,
                                    contentDescription = null,
                                    tint = Color(0xFF1976D2),
                                    modifier = Modifier.size(32.dp),
                                )
                                Text("TXT", fontSize = 10.sp, color = Color(0xFF1976D2))
                            }
                        }
                    }
                }
                FileType.OTHER -> {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Icon(
                                Icons.Default.InsertDriveFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(32.dp),
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // 文件名（单行省略）
        Text(
            text = fileName,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 12.sp,
        )
    }
}

/** 缩略图解码尺寸（px）：72dp 在 xxxhdpi(4x) 下约 288px，留一点余量 */
private const val TRUMBNAIL_PX = 320

// ═══════════════════════════════════════════════════════════
// 移动文件：目录选择对话框
// ═══════════════════════════════════════════════════════════

@Composable
private fun MoveFileDialog(
    viewModel: DetailViewModel,
    file: DocumentFile,
    root: DocumentFile,
    rootName: String,
    onDismiss: () -> Unit,
) {
    // 选择器自己的浏览栈，从事项根目录开始
    var stack by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var subDirs by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var loadingDirs by remember { mutableStateOf(true) }
    var moving by remember { mutableStateOf(false) }

    val currentDir = stack.lastOrNull() ?: root
    val breadcrumb = (listOf(rootName) + stack.mapNotNull { it.name }).joinToString(" › ")

    LaunchedEffect(currentDir) {
        loadingDirs = true
        viewModel.listFolders(currentDir) { list ->
            subDirs = list
            loadingDirs = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("移动文件") },
        text = {
            Column {
                Text(
                    file.name ?: "",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    breadcrumb,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(8.dp))

                when {
                    loadingDirs -> {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(80.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp))
                        }
                    }
                    subDirs.isEmpty() -> {
                        Text(
                            "此处没有子文件夹",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> {
                        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                            items(subDirs, key = { it.uri.toString() }) { dir ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { stack = stack + dir }
                                        .padding(vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Default.Folder,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        dir.name ?: "",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !moving,
                onClick = {
                    moving = true
                    viewModel.moveFile(file, currentDir) { ok ->
                        moving = false
                        if (ok) onDismiss()
                    }
                },
            ) { Text("移到这里") }
        },
        dismissButton = {
            Row {
                if (stack.isNotEmpty()) {
                    TextButton(onClick = { stack = stack.dropLast(1) }) { Text("上级") }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

// ═══════════════════════════════════════════════════════════
// 系统查看器打开文件
// ═══════════════════════════════════════════════════════════

private fun openFile(context: android.content.Context, file: DocumentFile) {
    val mimeType = file.type ?: context.contentResolver.getType(file.uri)
        ?: "application/octet-stream"
    try {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(file.uri, mimeType)
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        context.startActivity(intent)
    } catch (e: Exception) {
        Toast.makeText(context, "没有应用可以打开此文件", Toast.LENGTH_SHORT).show()
    }
}
