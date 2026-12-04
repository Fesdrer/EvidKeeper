package com.example.evidkeeper.ui.detail.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.evidkeeper.util.FileType
import com.example.evidkeeper.util.classifyFile

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportPdfScreen(
    viewModel: ExportPdfViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val item by viewModel.item.collectAsState()
    val loading by viewModel.loading.collectAsState()
    val rows by viewModel.rows.collectAsState()
    val selected by viewModel.selected.collectAsState()
    val exporting by viewModel.exporting.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val result by viewModel.result.collectAsState()
    val toastMessage by viewModel.toastMessage.collectAsState()

    var showOrderSheet by remember { mutableStateOf(false) }

    // 导出过程中阻止返回，避免 ViewModel 被销毁导致任务中断
    BackHandler(enabled = exporting) { }

    LaunchedEffect(toastMessage) {
        toastMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }

    val selectedUris = remember(selected) { selected.map { it.file.uri }.toSet() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("导出 PDF") },
                navigationIcon = {
                    IconButton(onClick = { if (!exporting) onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        bottomBar = {
            if (item != null) {
                ExportBottomBar(
                    selectedCount = selected.size,
                    exporting = exporting,
                    onShowOrder = { showOrderSheet = true },
                    onExport = { viewModel.export() },
                )
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                loading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                item == null -> {
                    Text(
                        "事项不存在",
                        modifier = Modifier.align(Alignment.Center),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                rows.isEmpty() -> {
                    Text(
                        "此事项还没有可导出的文件",
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        items(rows, key = { it.node.uri.toString() }) { row ->
                            ExportTreeRowItem(
                                row = row,
                                checked = row.node.uri in selectedUris,
                                onToggle = {
                                    if (row.isDirectory) {
                                        viewModel.toggleExpand(row.node)
                                    } else if (row.supported) {
                                        viewModel.toggleFile(row.node)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    // ── 排序面板 ──
    if (showOrderSheet) {
        ModalBottomSheet(onDismissRequest = { showOrderSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
            ) {
                Text("调整导出顺序", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "合并后的 PDF 将按下列顺序排列",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(8.dp))

                if (selected.isEmpty()) {
                    Text(
                        "尚未选择文件",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                        itemsIndexed(selected) { index, sel ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${index + 1}",
                                    modifier = Modifier.width(26.dp),
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    val fileName = sel.file.name ?: ""
                                    Text(
                                        fileName,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 14.sp,
                                    )
                                    // 根目录文件的路径与文件名相同，避免重复显示
                                    if (sel.path.isNotEmpty() && sel.path != fileName) {
                                        Text(
                                            sel.path,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { viewModel.moveUp(index) },
                                    enabled = index > 0,
                                ) {
                                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = "上移")
                                }
                                IconButton(
                                    onClick = { viewModel.moveDown(index) },
                                    enabled = index < selected.lastIndex,
                                ) {
                                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "下移")
                                }
                                IconButton(onClick = { viewModel.removeSelected(index) }) {
                                    Icon(Icons.Default.Close, contentDescription = "移除")
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }

    // ── 导出进度 ──
    if (exporting) {
        val fraction = if (progress.total > 0) {
            progress.done.toFloat() / progress.total
        } else {
            0f
        }
        AlertDialog(
            onDismissRequest = { },
            title = { Text("正在导出 PDF") },
            text = {
                Column {
                    LinearProgressIndicator(
                        progress = fraction,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = if (progress.done < progress.total) {
                            "正在处理 ${progress.done + 1}/${progress.total}：${progress.currentName}"
                        } else {
                            "正在保存到事项文件夹…"
                        },
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            confirmButton = { },
        )
    }

    // ── 导出结果 ──
    result?.let { r ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissResult() },
            title = { Text(if (r.success) "导出完成" else "导出失败") },
            text = {
                Column {
                    if (r.success) {
                        Text("已保存到事项文件夹", fontSize = 13.sp)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("文件：${r.fileName ?: ""}", fontSize = 13.sp)
                        Text("共 ${r.pageCount} 页", fontSize = 13.sp)
                    } else {
                        Text(r.error ?: "未知错误", fontSize = 13.sp)
                    }
                    if (r.failures.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            "以下文件未能导出：",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            r.failures.joinToString("\n"),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                if (r.success) {
                    TextButton(onClick = {
                        r.savedUri?.let { openPdf(context, it) }
                    }) { Text("打开") }
                } else {
                    TextButton(onClick = { viewModel.dismissResult() }) { Text("关闭") }
                }
            },
            dismissButton = {
                if (r.success) {
                    TextButton(onClick = {
                        viewModel.dismissResult()
                        onBack()
                    }) { Text("完成") }
                }
            },
        )
    }
}

@Composable
private fun ExportBottomBar(
    selectedCount: Int,
    exporting: Boolean,
    onShowOrder: () -> Unit,
    onExport: () -> Unit,
) {
    Surface(tonalElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = onShowOrder,
                enabled = selectedCount > 0 && !exporting,
            ) {
                Text("已选 $selectedCount 项")
            }
            Spacer(modifier = Modifier.weight(1f))
            Button(
                onClick = onExport,
                enabled = selectedCount > 0 && !exporting,
            ) {
                Icon(
                    Icons.Default.PictureAsPdf,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("导出 PDF")
            }
        }
    }
}

@Composable
private fun ExportTreeRowItem(
    row: ExportTreeRow,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    val enabled = row.isDirectory || row.supported
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onToggle() }
            .padding(
                start = (12 + row.depth * 16).dp,
                end = 12.dp,
                top = 8.dp,
                bottom = 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (row.isDirectory) {
            Icon(
                imageVector = if (row.expanded) {
                    Icons.Default.KeyboardArrowDown
                } else {
                    Icons.Default.KeyboardArrowRight
                },
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        } else {
            Checkbox(
                checked = checked,
                onCheckedChange = { onToggle() },
                enabled = row.supported,
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        Icon(
            imageVector = when {
                row.isDirectory -> Icons.Default.Folder
                classifyFile(row.node.name ?: "") == FileType.IMAGE -> Icons.Default.Image
                classifyFile(row.node.name ?: "") == FileType.PDF -> Icons.Default.PictureAsPdf
                else -> Icons.Default.InsertDriveFile
            },
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = when {
                row.isDirectory -> MaterialTheme.colorScheme.primary
                !row.supported -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        )

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.node.name ?: "未命名",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 14.sp,
                color = if (!row.isDirectory && !row.supported) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            if (!row.isDirectory && !row.supported) {
                Text(
                    "不支持转换为 PDF",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun openPdf(context: Context, uri: Uri) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/pdf")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        )
    } catch (e: Exception) {
        Toast.makeText(context, "没有应用可以打开 PDF", Toast.LENGTH_SHORT).show()
    }
}
