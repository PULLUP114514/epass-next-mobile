package cc.iccmc.epassnext.manager.viewmodel

import android.app.Application
import org.json.JSONObject
import cc.iccmc.epassnext.manager.material.OperatorLibrary
import cc.iccmc.epassnext.wireless.NextWireless
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import cc.iccmc.epassnext.manager.material.CatalogItem
import cc.iccmc.epassnext.manager.material.OnlineCatalog
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import cc.iccmc.epassnext.manager.material.LocalMaterialStore
import cc.iccmc.epassnext.manager.material.MaterialBatch
import cc.iccmc.epassnext.manager.material.MaterialZipShare
import cc.iccmc.epassnext.manager.material.RemoteMaterialStore
import cc.iccmc.epassnext.manager.material.ZipExport
import cc.iccmc.epassnext.manager.material.ZipImport
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.model.RemoteLoadProgress
import cc.iccmc.epassnext.manager.model.RemoteMaterialInfo
import cc.iccmc.epassnext.manager.model.TransferProgress
import cc.iccmc.epassnext.manager.repository.WirelessLibraryDevice
import cc.iccmc.epassnext.manager.ui.FileFailure
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal suspend fun Application.materialDocumentName(uri: Uri): String = withContext(Dispatchers.IO) {
    try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { null } ?: uri.toString()
}

internal fun materialFailure(operation: String, path: String, error: Exception): FileFailure {
    if (error is CancellationException) throw error
    return FileFailure(operation, path, error.localizedMessage ?: error.javaClass.simpleName)
}

class MaterialsViewModel(
    private val application: Application
) : ViewModel() {
    private val localStore = LocalMaterialStore(application)
    internal val batch = MaterialBatch(application, localStore, viewModelScope) {
        if (peer != null) refreshRemote()
    }
    private var index: OperatorLibrary? = null
    private var peer: JSONObject? = null

    private suspend fun <T> withTransferStore(action: suspend (RemoteMaterialStore) -> T): T {
        val selected = requireNotNull(peer) { "请先连接设备" }
        check(NextWireless.identity === selected) { "蓝牙设备已改变" }
        return NextWireless.withManagementWifi(application) { http ->
            check(NextWireless.identity === selected) { "蓝牙设备已改变" }
            NextWireless.withMaterialTransfer(http) {
                val device = WirelessLibraryDevice(http) {
                    NextWireless.current === http && NextWireless.identity === selected
                }
                withContext(Dispatchers.IO) { action(RemoteMaterialStore(device, application.cacheDir)) }
            }
        }
    }

    private val _localMaterials = MutableStateFlow<List<MaterialInfo>>(emptyList())
    val localMaterials: StateFlow<List<MaterialInfo>> = _localMaterials

    private val _remoteMaterials = MutableStateFlow<List<RemoteMaterialInfo>>(emptyList())
    val remoteMaterials: StateFlow<List<RemoteMaterialInfo>> = _remoteMaterials

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _remoteLoadProgress = MutableStateFlow<RemoteLoadProgress?>(null)
    val remoteLoadProgress: StateFlow<RemoteLoadProgress?> = _remoteLoadProgress

    private var remoteLoadGeneration = 0
    private var rescanInProgress = false

    private val _isRemoteAvailable = MutableStateFlow(false)
    val isRemoteAvailable: StateFlow<Boolean> = _isRemoteAvailable

    private val _error = MutableStateFlow<FileFailure?>(null)
    val error: StateFlow<FileFailure?> = _error

    private fun localPath(uuid: String, entry: String = "") =
        "materials/$uuid" + if (entry.isEmpty()) "" else "/$entry"

    private val _activeTransfer = MutableStateFlow<TransferProgress?>(null)
    val activeTransfer: StateFlow<TransferProgress?> = _activeTransfer

    private val _shareIntent = MutableSharedFlow<Intent>(extraBufferCapacity = 1)
    val shareIntent: SharedFlow<Intent> = _shareIntent.asSharedFlow()

    init {
        refreshLocal()
    }

    fun setDevice(device: JSONObject?) {
        if (peer === device) return
        peer = device
        index = device?.let { OperatorLibrary(it, application.cacheDir) }
        _isRemoteAvailable.value = device != null
        _error.value = null
        remoteLoadGeneration++
        rescanInProgress = false
        _activeTransfer.value = null
        _isLoading.value = false
        refreshRemote()
    }

    fun refreshLocal() {
        viewModelScope.launch {
            if (_error.value?.operation == "读取本机素材") clearError()
            try {
                _localMaterials.value = withContext(Dispatchers.IO) { localStore.listMaterials() }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load local materials", e)
                _error.value = materialFailure("读取本机素材", "materials/", e)
            }
        }
    }

    fun rescanDevice() {
        if (_isLoading.value || batch.running) return
        loadRemote(rescan = true)
    }

    fun refreshRemote() = loadRemote(rescan = false)

    private fun loadRemote(rescan: Boolean) {
        // 重扫结束后会读取新索引，期间的普通刷新不能抢先返回旧目录。
        if (rescanInProgress) return
        val store = index ?: run {
            _remoteMaterials.value = emptyList()
            _remoteLoadProgress.value = null
            return
        }
        val generation = ++remoteLoadGeneration
        rescanInProgress = rescan
        viewModelScope.launch {
            _isLoading.value = true
            if (_error.value?.operation == "读取设备素材") clearError()
            var readingCatalog = false
            try {
                if (rescan) {
                    _error.value = null
                    withTransferStore { it.packages.rescan() }
                    if (generation != remoteLoadGeneration) return@launch
                }
                readingCatalog = true
                _remoteMaterials.value = emptyList()
                _remoteLoadProgress.value = RemoteLoadProgress(
                    RemoteLoadProgress.Phase.LIST, 0, 0, "扫描素材目录…"
                )
                val items = withContext(Dispatchers.IO) { store.catalog() }
                if (generation != remoteLoadGeneration) return@launch
                _remoteMaterials.value = items
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != remoteLoadGeneration) return@launch
                Log.e(TAG, "Failed to load remote materials", e)
                _error.value = if (readingCatalog) materialFailure("读取设备素材", "/run/epass-operators/catalog.json", e)
                    else materialFailure("重扫设备素材", "/assets\n/sd/assets", e)
            } finally {
                if (generation == remoteLoadGeneration) {
                    rescanInProgress = false
                    _remoteLoadProgress.value = null
                    _isLoading.value = false
                }
            }
        }
    }

    private val thumbnailReads = kotlinx.coroutines.sync.Semaphore(2)

    suspend fun loadVisibleThumbnail(item: RemoteMaterialInfo) {
        val store = index ?: return
        val generation = remoteLoadGeneration
        if (item.iconVersion == null || item.iconFile?.isFile == true) return
        try {
            val icon = withContext(Dispatchers.IO) { thumbnailReads.withPermit { store.thumbnail(item) } } ?: return
            if (generation == remoteLoadGeneration) {
                _remoteMaterials.value = _remoteMaterials.value.map {
                    if (it.listKey == item.listKey && it.iconVersion == item.iconVersion) it.copy(iconFile = icon) else it
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "缩略图暂不可用：${item.listKey}", e)
        }
    }

    fun importZip(uri: Uri) {
        viewModelScope.launch {
            _isLoading.value = true
            clearError()
            var entry = ""
            try {
                Log.i(TAG, "Importing material zip from $uri")
                withContext(Dispatchers.IO) {
                    val input = application.contentResolver.openInputStream(uri)
                        ?: throw IllegalArgumentException("无法打开 zip 文件")
                    ZipImport.import(application, input) { entry = it }
                }
                refreshLocal()
                Log.i(TAG, "Material zip imported successfully")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to import material zip from $uri", e)
                val archive = application.materialDocumentName(uri)
                _error.value = materialFailure("导入素材 ZIP", if (entry.isEmpty()) archive else "$archive\n$entry", e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    internal val catalog = MutableStateFlow<List<CatalogItem>?>(null)
    internal val catalogError = MutableStateFlow<FileFailure?>(null)
    internal val fetchingCatalog = MutableStateFlow(false)
    internal val importing = MutableStateFlow<CatalogItem?>(null)
    internal val importProgress = MutableStateFlow(0f)

    internal fun refreshCatalog() {
        if (fetchingCatalog.value) return
        fetchingCatalog.value = true
        catalogError.value = null
        viewModelScope.launch {
            try {
                catalog.value = OnlineCatalog.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                catalogError.value = materialFailure("加载在线素材库", OnlineCatalog.MANIFEST, e)
            } finally {
                fetchingCatalog.value = false
            }
        }
    }

    internal fun importOnline(item: CatalogItem) {
        if (importing.value != null || batch.running) return
        importProgress.value = 0f
        importing.value = item
        _error.value = null
        viewModelScope.launch {
            var entry = ""
            try {
                withContext(Dispatchers.IO) {
                    val file = File.createTempFile("next-", ".zip", application.cacheDir)
                    try {
                        OnlineCatalog.download(item, file) { importProgress.value = it }
                        importProgress.value = 0.95f
                        file.inputStream().use { ZipImport.import(application, it, item.uuid) { name -> entry = name } }
                        entry = ""
                        _localMaterials.value = localStore.listMaterials()
                        importProgress.value = 1f
                    } finally {
                        file.delete()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val archive = "${item.name}\n${item.download}"
                _error.value = materialFailure("导入在线素材", if (entry.isEmpty()) archive else "$archive\n$entry", e)
            } finally {
                importing.value = null
            }
        }
    }

    fun exportZip(uuid: String, targetUri: Uri) {
        viewModelScope.launch {
            _isLoading.value = true
            clearError()
            var entry = ""
            try {
                withContext(Dispatchers.IO) {
                    ZipExport.export(application, uuid, targetUri) { entry = it }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to export material $uuid", e)
                val target = application.materialDocumentName(targetUri)
                _error.value = materialFailure("导出素材 ZIP", "${localPath(uuid, entry)}\n$target", e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun shareZip(uuid: String, displayName: String) {
        viewModelScope.launch {
            _isLoading.value = true
            clearError()
            var entry = ""
            try {
                val intent = withContext(Dispatchers.IO) {
                    MaterialZipShare.createShareIntent(application, uuid, displayName) { entry = it }
                }
                _shareIntent.emit(intent)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to share material $uuid", e)
                _error.value = materialFailure("分享素材 ZIP", "$displayName\n${localPath(uuid, entry)}", e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun downloadFromDevice(material: RemoteMaterialInfo) {
        viewModelScope.launch {
            _isLoading.value = true
            clearError()
            var source = "/" + material.storage.materialDirPath(material.dirName)
            try {
                withTransferStore { store ->
                    store.download(material, localStore, onPath = { source = it }) { name, bytes, total, isUpload ->
                        _activeTransfer.value = TransferProgress(name, bytes, total, isUpload)
                    }
                }
                refreshLocal()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to download material ${material.dirName} from ${material.storage.name}", e)
                _error.value = materialFailure("下载素材到本机", source, e)
            } finally {
                _activeTransfer.value = null
                _isLoading.value = false
            }
        }
    }

    fun deleteLocal(uuid: String) {
        viewModelScope.launch {
            clearError()
            try {
                withContext(Dispatchers.IO) { localStore.delete(uuid) }
                refreshLocal()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete local material $uuid", e)
                _error.value = materialFailure("删除本机素材", localPath(uuid), e)
            }
        }
    }

    fun deleteRemote(material: RemoteMaterialInfo) {
        viewModelScope.launch {
            _isLoading.value = true
            clearError()
            try {
                withTransferStore { it.delete(material) }
                refreshRemote()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete remote material ${material.dirName} from ${material.storage.name}", e)
                _error.value = materialFailure("删除设备素材", "/" + material.storage.materialDirPath(material.dirName), e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun clearError() {
        _error.value = null
    }

    fun localIconFile(info: MaterialInfo): File? {
        return localStore.getIconFile(info)
    }

    internal fun localLoopFile(info: MaterialInfo): File? = localStore.getLoopFile(info)

    class Factory(
        private val application: Application
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MaterialsViewModel(application) as T
        }
    }

    private companion object {
        const val TAG = "MaterialsViewModel"
    }
}
