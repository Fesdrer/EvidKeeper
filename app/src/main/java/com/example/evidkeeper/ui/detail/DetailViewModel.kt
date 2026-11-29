package com.example.evidkeeper.ui.detail

import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.evidkeeper.data.model.Item
import com.example.evidkeeper.data.storage.StorageManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 详情页状态：事项元数据 + 应用内目录浏览栈。
 * pathStack 为空表示位于事项根目录；子项按需读取，不做全量递归缓存。
 */
class DetailViewModel(
    private val storageManager: StorageManager,
    private val itemId: Int,
) : ViewModel() {

    private val _item = MutableStateFlow<Item?>(null)
    val item: StateFlow<Item?> = _item.asStateFlow()

    /** 首次加载中（区分"事项不存在"和"还没读完"） */
    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    // 操作结果提示
    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    // 批量添加文件进行中
    private val _isAdding = MutableStateFlow(false)
    val isAdding: StateFlow<Boolean> = _isAdding.asStateFlow()

    /** 当前浏览路径（不含事项根目录），用于面包屑与返回上级 */
    private val _pathStack = MutableStateFlow<List<DocumentFile>>(emptyList())
    val pathStack: StateFlow<List<DocumentFile>> = _pathStack.asStateFlow()

    /** 当前目录下的子文件夹 */
    private val _currentDirs = MutableStateFlow<List<DocumentFile>>(emptyList())
    val currentDirs: StateFlow<List<DocumentFile>> = _currentDirs.asStateFlow()

    /** 当前目录下的文件 */
    private val _currentFiles = MutableStateFlow<List<DocumentFile>>(emptyList())
    val currentFiles: StateFlow<List<DocumentFile>> = _currentFiles.asStateFlow()

    init { load() }

    /** 当前所在目录：路径栈顶；空栈即事项根目录 */
    private fun currentDir(): DocumentFile? =
        _pathStack.value.lastOrNull() ?: _item.value?.folder

    /**
     * 刷新当前事项。
     * 走 StorageManager 的共享缓存，进详情页不再全量重扫所有事项的 meta。
     */
    fun load(forceRescan: Boolean = false) {
        viewModelScope.launch {
            try {
                val found = storageManager.listItems(forceRescan).find { it.meta.id == itemId }
                _item.value = found
                if (found == null) {
                    _pathStack.value = emptyList()
                    _currentDirs.value = emptyList()
                    _currentFiles.value = emptyList()
                } else {
                    refreshChildrenInternal()
                }
            } catch (e: Exception) {
                // SAF 权限被撤销 / provider 异常会抛，不能让它把 loading 永久卡在 true
                _toastMessage.value = "读取失败：${e.message ?: "存储目录不可用"}"
            } finally {
                _loading.value = false
            }
        }
    }

    /** 重新读取当前目录内容（不重扫整棵存储树） */
    fun refreshChildren() {
        if (_item.value == null) return
        viewModelScope.launch { refreshChildrenInternal() }
    }

    private suspend fun refreshChildrenInternal() {
        val dir = currentDir()
        if (dir == null) {
            _currentDirs.value = emptyList()
            _currentFiles.value = emptyList()
            return
        }
        try {
            val children = storageManager.listChildren(dir)
            // 事项根目录下的 meta.json 是内部元数据，不应作为文件显示
            val atItemRoot = _pathStack.value.isEmpty()
            _currentDirs.value = children.filter { it.isDirectory }
            _currentFiles.value = children.filter { child ->
                !child.isDirectory && !(atItemRoot && child.name == META_FILE_NAME)
            }
        } catch (e: Exception) {
            _toastMessage.value = "读取文件夹失败：${e.message ?: "未知错误"}"
            _currentDirs.value = emptyList()
            _currentFiles.value = emptyList()
        }
    }

    /** 进入子文件夹 */
    fun enterFolder(dir: DocumentFile) {
        _pathStack.value = _pathStack.value + dir
        refreshChildren()
    }

    /**
     * 返回上一级目录。
     * @return false 表示已在事项根目录，调用方应退出详情页
     */
    fun goUp(): Boolean {
        val stack = _pathStack.value
        if (stack.isEmpty()) return false
        _pathStack.value = stack.dropLast(1)
        refreshChildren()
        return true
    }

    fun clearToast() { _toastMessage.value = null }

    // ── 星标切换 ──
    fun toggleImportant() {
        val it = _item.value ?: return
        viewModelScope.launch {
            storageManager.toggleImportant(it)
            load()
        }
    }

    // ── 改名（事项） ──
    fun renameItem(newName: String, onResult: (Boolean) -> Unit) {
        val it = _item.value ?: return onResult(false)
        viewModelScope.launch {
            val ok = storageManager.renameItem(it, newName)
            if (ok) load()
            onResult(ok)
        }
    }

    // ── 改时间 ──
    fun changeTime(year: Int, month: Int) {
        val it = _item.value ?: return
        viewModelScope.launch {
            storageManager.changeTime(it, year, month)
            load()
        }
    }

    // ── 添加文件（添加到当前所在目录，支持多选批量） ──
    fun addFiles(uris: List<Uri>) {
        val parent = currentDir()
        if (parent == null) {
            _toastMessage.value = "事项不存在"
            return
        }
        if (uris.isEmpty() || _isAdding.value) return

        _isAdding.value = true
        viewModelScope.launch {
            var success = 0
            var failed = 0
            var needCleanup = false
            // 逐文件复制。StorageManager 内部已切 Dispatchers.IO，不会再阻塞主线程。
            uris.forEach { uri ->
                val r = storageManager.addFileToFolder(parent, uri)
                if (r.success) {
                    success++
                    if (r.needPromptDeleteSource) needCleanup = true
                } else {
                    failed++
                }
            }
            load(forceRescan = true) // 只刷新一次，避免 N 次全目录扫描
            _isAdding.value = false
            _toastMessage.value = when {
                failed == 0 && !needCleanup -> "已添加 $success 个文件"
                failed == 0 -> "已添加 $success 个文件，但部分原文件无法删除，请手动清理"
                success == 0 -> "添加失败：$failed 个文件未能复制"
                else -> "已添加 $success 个，$failed 个失败"
            }
        }
    }

    // ── 删除文件（移入回收站） ──
    fun deleteFile(file: DocumentFile, onResult: (Boolean) -> Unit = {}) {
        val parent = currentDir() ?: return onResult(false)
        viewModelScope.launch {
            val ok = storageManager.deleteFile(parent, file)
            if (ok) load()
            onResult(ok)
        }
    }

    // ── 文件改名 ──
    fun renameFile(file: DocumentFile, newMainName: String, onResult: (Boolean) -> Unit) {
        val parent = currentDir() ?: return onResult(false)
        viewModelScope.launch {
            val ok = storageManager.renameFile(parent, file, newMainName)
            if (ok) refreshChildren()
            onResult(ok)
        }
    }

    // ── 移动文件到事项内的其他目录 ──
    fun moveFile(file: DocumentFile, targetDir: DocumentFile, onResult: (Boolean) -> Unit = {}) {
        val parent = currentDir() ?: return onResult(false)
        viewModelScope.launch {
            val ok = storageManager.moveFile(file, parent, targetDir)
            if (ok) {
                refreshChildren()
            } else {
                _toastMessage.value = "移动失败：文件已在目标文件夹中或操作被拒绝"
            }
            onResult(ok)
        }
    }

    // ── 新建文件夹 ──
    fun createFolder(name: String, onResult: (Boolean) -> Unit) {
        val parent = currentDir() ?: return onResult(false)
        viewModelScope.launch {
            val created = storageManager.createFolder(parent, name)
            if (created != null) {
                refreshChildren()
                _toastMessage.value = "已新建文件夹「${created.name}」"
            } else {
                _toastMessage.value = "新建文件夹失败：名称不可用或存储不可写"
            }
            onResult(created != null)
        }
    }

    // ── 文件夹改名 ──
    fun renameFolder(folder: DocumentFile, newName: String, onResult: (Boolean) -> Unit) {
        val parent = currentDir() ?: return onResult(false)
        viewModelScope.launch {
            val ok = storageManager.renameFolder(parent, folder, newName)
            if (ok) refreshChildren() else _toastMessage.value = "文件夹改名失败"
            onResult(ok)
        }
    }

    // ── 删除文件夹（整个目录移入回收站） ──
    fun deleteFolder(folder: DocumentFile) {
        val parent = currentDir() ?: return
        viewModelScope.launch {
            val ok = storageManager.deleteFolder(parent, folder)
            if (ok) {
                _toastMessage.value = "文件夹已移入回收站"
                load()
            } else {
                _toastMessage.value = "删除失败：文件夹无法移动或复制"
            }
        }
    }

    /** 供"移动到"对话框读取某个目录下的子文件夹 */
    fun listFolders(dir: DocumentFile, onResult: (List<DocumentFile>) -> Unit) {
        viewModelScope.launch {
            val list = try {
                storageManager.listChildren(dir).filter { it.isDirectory }
            } catch (e: Exception) {
                emptyList()
            }
            onResult(list)
        }
    }

    companion object {
        private const val META_FILE_NAME = "meta.json"
    }
}
