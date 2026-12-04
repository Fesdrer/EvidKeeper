package com.example.evidkeeper.ui.detail.export

import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.evidkeeper.data.export.PdfMergeExporter
import com.example.evidkeeper.data.model.Item
import com.example.evidkeeper.data.storage.StorageManager
import com.example.evidkeeper.util.FileType
import com.example.evidkeeper.util.classifyFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 树形列表中的一行：文件夹或文件 */
data class ExportTreeRow(
    val node: DocumentFile,
    val depth: Int,
    val path: String,
    val isDirectory: Boolean,
    val expanded: Boolean = false,
    val supported: Boolean = true,
)

/** 已选文件及其在事项内的相对路径 */
data class SelectedFile(val file: DocumentFile, val path: String)

data class ExportProgress(val done: Int, val total: Int, val currentName: String)

data class ExportResult(
    val success: Boolean,
    val fileName: String? = null,
    val pageCount: Int = 0,
    val failures: List<String> = emptyList(),
    val savedUri: Uri? = null,
    val error: String? = null,
)

/**
 * 导出 PDF 页面的状态：事项内树形浏览、按勾选顺序维护待合并文件、执行合并导出。
 */
class ExportPdfViewModel(
    private val storageManager: StorageManager,
    private val exporter: PdfMergeExporter,
    private val cacheDir: File,
    private val itemId: Int,
) : ViewModel() {

    private val _item = MutableStateFlow<Item?>(null)
    val item: StateFlow<Item?> = _item.asStateFlow()

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _rows = MutableStateFlow<List<ExportTreeRow>>(emptyList())
    val rows: StateFlow<List<ExportTreeRow>> = _rows.asStateFlow()

    private val _selected = MutableStateFlow<List<SelectedFile>>(emptyList())
    val selected: StateFlow<List<SelectedFile>> = _selected.asStateFlow()

    private val _exporting = MutableStateFlow(false)
    val exporting: StateFlow<Boolean> = _exporting.asStateFlow()

    private val _progress = MutableStateFlow(ExportProgress(0, 0, ""))
    val progress: StateFlow<ExportProgress> = _progress.asStateFlow()

    private val _result = MutableStateFlow<ExportResult?>(null)
    val result: StateFlow<ExportResult?> = _result.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    /** 按目录 URI 缓存的子项；按需加载，不做全量递归 */
    private val childrenCache = mutableMapOf<String, List<DocumentFile>>()
    private val expandedDirs = mutableSetOf<String>()
    private val pathByUri = mutableMapOf<String, String>()
    private var rootFolder: DocumentFile? = null

    init { load() }

    private fun load() {
        viewModelScope.launch {
            try {
                var found = storageManager.listItems(false).find { it.meta.id == itemId }
                if (found == null) {
                    found = storageManager.listItems(true).find { it.meta.id == itemId }
                }
                _item.value = found

                if (found != null) {
                    rootFolder = found.folder
                    val rootKey = found.folder.uri.toString()
                    childrenCache[rootKey] = storageManager.listChildren(found.folder)
                        .filterNot { !it.isDirectory && it.name == META_FILE_NAME }
                    rebuildRows()
                }
            } catch (e: Exception) {
                _toastMessage.value = "读取事项失败：${e.message ?: "存储目录不可用"}"
            } finally {
                _loading.value = false
            }
        }
    }

    fun toggleExpand(dir: DocumentFile) {
        val key = dir.uri.toString()
        if (key in expandedDirs) {
            expandedDirs.remove(key)
            rebuildRows()
            return
        }
        expandedDirs.add(key)
        if (childrenCache.containsKey(key)) {
            rebuildRows()
            return
        }
        viewModelScope.launch {
            try {
                childrenCache[key] = storageManager.listChildren(dir)
            } catch (e: Exception) {
                _toastMessage.value = "读取文件夹失败：${e.message ?: "未知错误"}"
                expandedDirs.remove(key)
            }
            rebuildRows()
        }
    }

    fun toggleFile(file: DocumentFile) {
        val current = _selected.value
        if (current.any { it.file.uri == file.uri }) {
            _selected.value = current.filterNot { it.file.uri == file.uri }
        } else {
            val path = pathByUri[file.uri.toString()] ?: (file.name ?: "")
            _selected.value = current + SelectedFile(file, path)
        }
    }

    fun moveUp(index: Int) {
        val list = _selected.value.toMutableList()
        if (index <= 0 || index >= list.size) return
        list.add(index - 1, list.removeAt(index))
        _selected.value = list
    }

    fun moveDown(index: Int) {
        val list = _selected.value.toMutableList()
        if (index < 0 || index >= list.lastIndex) return
        list.add(index + 1, list.removeAt(index))
        _selected.value = list
    }

    fun removeSelected(index: Int) {
        val list = _selected.value.toMutableList()
        if (index !in list.indices) return
        list.removeAt(index)
        _selected.value = list
    }

    fun export() {
        val item = _item.value ?: return
        val files = _selected.value
        if (files.isEmpty() || _exporting.value) return

        _exporting.value = true
        _progress.value = ExportProgress(0, files.size, "")

        viewModelScope.launch {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val desiredName = "${item.meta.name}-合并-$stamp.pdf"
            val temp = File(cacheDir, "evidkeeper-export-${System.currentTimeMillis()}.pdf")

            try {
                val inputs = files.map {
                    PdfMergeExporter.Input(
                        uri = it.file.uri,
                        name = it.file.name ?: "未命名文件",
                    )
                }
                val outcome = exporter.merge(inputs, temp) { done, total, name ->
                    _progress.value = ExportProgress(done, total, name)
                }

                val saved = storageManager.saveLocalFileToFolder(
                    parent = item.folder,
                    localFile = temp,
                    desiredName = desiredName,
                    mimeType = "application/pdf",
                )
                _result.value = if (saved == null) {
                    ExportResult(
                        success = false,
                        failures = outcome.failures,
                        error = "写入事项文件夹失败",
                    )
                } else {
                    ExportResult(
                        success = true,
                        fileName = saved.name ?: desiredName,
                        pageCount = outcome.pageCount,
                        failures = outcome.failures,
                        savedUri = saved.uri,
                    )
                }
            } catch (e: Exception) {
                _result.value = ExportResult(
                    success = false,
                    error = e.message ?: "导出失败",
                )
            } finally {
                temp.delete()
                _exporting.value = false
            }
        }
    }

    fun dismissResult() { _result.value = null }

    fun clearToast() { _toastMessage.value = null }

    private fun rebuildRows() {
        val root = rootFolder
        if (root == null) {
            _rows.value = emptyList()
            return
        }
        pathByUri.clear()
        _rows.value = buildRows(root, 0, "")
    }

    private fun buildRows(
        dir: DocumentFile,
        depth: Int,
        parentPath: String,
    ): List<ExportTreeRow> {
        val children = childrenCache[dir.uri.toString()] ?: return emptyList()
        val result = mutableListOf<ExportTreeRow>()

        for (child in children) {
            val name = child.name ?: continue
            val path = if (parentPath.isEmpty()) name else "$parentPath/$name"

            if (child.isDirectory) {
                val key = child.uri.toString()
                val expanded = key in expandedDirs
                result += ExportTreeRow(
                    node = child,
                    depth = depth,
                    path = path,
                    isDirectory = true,
                    expanded = expanded,
                )
                if (expanded) result += buildRows(child, depth + 1, path)
            } else {
                pathByUri[child.uri.toString()] = path
                val type = classifyFile(name, child.type)
                result += ExportTreeRow(
                    node = child,
                    depth = depth,
                    path = path,
                    isDirectory = false,
                    supported = type == FileType.IMAGE || type == FileType.PDF,
                )
            }
        }
        return result
    }

    companion object {
        private const val META_FILE_NAME = "meta.json"
    }
}
