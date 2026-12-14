package cc.iccmc.epassnext.manager.viewmodel

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import cc.iccmc.epassnext.manager.dispimg.RemoteDispImgStore
import cc.iccmc.epassnext.manager.image.ImageCropper
import cc.iccmc.epassnext.manager.model.DispImgInfo
import cc.iccmc.epassnext.manager.model.MaterialResolution
import cc.iccmc.epassnext.manager.model.TransferProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DispImgViewModel(
    private val application: Application,
) : ViewModel() {
    private var store: RemoteDispImgStore? = null
    private var currentPeer: JSONObject? = null
    private var refreshGeneration = 0

    private val _images = MutableStateFlow<List<DispImgInfo>>(emptyList())
    val images: StateFlow<List<DispImgInfo>> = _images

    private val _cardMeta = MutableStateFlow<Map<String, RemoteDispImgStore.CardMeta>>(emptyMap())
    val cardMeta: StateFlow<Map<String, RemoteDispImgStore.CardMeta>> = _cardMeta

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _isRemoteAvailable = MutableStateFlow(false)
    val isRemoteAvailable: StateFlow<Boolean> = _isRemoteAvailable

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _activeTransfer = MutableStateFlow<TransferProgress?>(null)
    val activeTransfer: StateFlow<TransferProgress?> = _activeTransfer

    private val _previewFile = MutableStateFlow<File?>(null)
    val previewFile: StateFlow<File?> = _previewFile

    fun setDevice(peer: JSONObject?) {
        if (peer === currentPeer) return
        currentPeer = peer
        refreshGeneration++
        _error.value = null
        _activeTransfer.value = null
        _previewFile.value = null
        _isRemoteAvailable.value = peer != null
        if (peer == null) {
            store = null
            _images.value = emptyList()
            _cardMeta.value = emptyMap()
            _isLoading.value = false
            return
        }
        _images.value = emptyList()
        _cardMeta.value = emptyMap()
        store = RemoteDispImgStore(application, peer, application.cacheDir)
        refresh()
    }

    fun refresh() {
        val s = store ?: run {
            _images.value = emptyList()
            _cardMeta.value = emptyMap()
            return
        }
        val gen = ++refreshGeneration
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                val list = withContext(Dispatchers.IO) { s.list() }
                if (s !== store || gen != refreshGeneration) return@launch
                val validNames = list.map { it.name }.toSet()
                _cardMeta.update { prev -> prev.filterKeys { it in validNames } }
                _images.value = list.map { item ->
                    val existing = _cardMeta.value[item.name]
                    if (existing != null) item.copy(sizeBytes = existing.sizeBytes) else item
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (s !== store || gen != refreshGeneration) return@launch
                Log.e(TAG, "Failed to list dispimg", e)
                _error.value = "加载扩列图列表失败: ${e.message}"
            } finally {
                if (s === store && gen == refreshGeneration) _isLoading.value = false
            }
        }
    }

    suspend fun loadCardMeta(name: String): RemoteDispImgStore.CardMeta? {
        _cardMeta.value[name]?.let { return it }
        val s = store ?: return null
        val gen = refreshGeneration
        return try {
            val meta = withContext(Dispatchers.IO) { s.loadCardMeta(name) }
            if (s === store && gen == refreshGeneration) {
                _cardMeta.update { it + (name to meta) }
                _images.update { list ->
                    list.map { if (it.name == name) it.copy(sizeBytes = meta.sizeBytes) else it }
                }
            }
            meta
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load thumbnail/stat for $name", e)
            null
        }
    }

    /**
     * @param uriContext 必须能访问 [uri] 的 ContentResolver（通常为收到相册/Photo Picker 结果的 Activity，
     * 不能用 Application：系统对 `content://media/picker/...` 的读权限只授予该 Activity）。
     */
    fun addCropped(
        uriContext: Context,
        uri: Uri,
        resolution: MaterialResolution,
        scale: Float,
        xFraction: Float,
        yFraction: Float,
        rotationDegrees: Int = 0,
        fitFullImage: Boolean = false,
    ) {
        val s = store ?: run {
            _error.value = "请先连接蓝牙设备后再上传"
            return
        }
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                val (jpegBytes, thumbBytes) = withContext(Dispatchers.IO) {
                    val base = ImageCropper.load(uriContext, uri)
                    val oriented = if (rotationDegrees == 0) base else {
                        try {
                            ImageCropper.rotate(base, rotationDegrees)
                        } finally {
                            base.bitmap.recycle()
                        }
                    }
                    try {
                        val cropped = ImageCropper.cropBitmap(
                            loaded = oriented,
                            resolution = resolution,
                            scale = scale,
                            xFraction = xFraction,
                            yFraction = yFraction,
                            fitFullImage = fitFullImage,
                        )
                        try {
                            val full = ByteArrayOutputStream().use { out ->
                                check(cropped.compress(Bitmap.CompressFormat.JPEG, 90, out)) { "图片编码失败" }
                                out.toByteArray()
                            }
                            val thumbH = RemoteDispImgStore.MAX_THUMB_SIDE
                            val thumbW = (resolution.width * thumbH + resolution.height / 2) / resolution.height
                            val thumbBmp = Bitmap.createScaledBitmap(cropped, thumbW.coerceAtLeast(1), thumbH, true)
                            val thumb = try {
                                ByteArrayOutputStream().use { out ->
                                    check(thumbBmp.compress(Bitmap.CompressFormat.JPEG, 80, out)) { "缩略图编码失败" }
                                    out.toByteArray()
                                }
                            } finally {
                                if (thumbBmp !== cropped) thumbBmp.recycle()
                            }
                            full to thumb
                        } finally {
                            cropped.recycle()
                        }
                    } finally {
                        oriented.bitmap.recycle()
                    }
                }
                val name = nextDefaultFileName()
                _activeTransfer.value = TransferProgress(name, 0L, jpegBytes.size.toLong(), true)
                val meta = withContext(Dispatchers.IO) {
                    s.upload(name, jpegBytes, thumbBytes) { current, total ->
                        _activeTransfer.value = TransferProgress(name, current, total, true)
                    }
                }
                _activeTransfer.value = null
                if (s === store) {
                    _cardMeta.update { it + (name to meta) }
                }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to upload dispimg from $uri", e)
                _error.value = "上传失败: ${e.message}"
                _activeTransfer.value = null
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun openPreview(name: String) {
        val s = store ?: run {
            _error.value = "请先连接蓝牙设备"
            return
        }
        if (_isLoading.value || _activeTransfer.value != null) return
        val knownDigest = _cardMeta.value[name]?.digest
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                val file = withContext(Dispatchers.IO) {
                    s.fetchFullFile(name, knownDigest) { current, total ->
                        _activeTransfer.value = TransferProgress(name, current, total, false)
                    }
                }
                _activeTransfer.value = null
                if (s === store) _previewFile.value = file
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to preview dispimg $name", e)
                _error.value = "读取原图失败: ${e.message}"
                _activeTransfer.value = null
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun closePreview() {
        _previewFile.value = null
    }

    fun delete(name: String) {
        val s = store ?: run {
            _error.value = "请先连接蓝牙设备"
            return
        }
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                withContext(Dispatchers.IO) { s.delete(name) }
                if (s === store) {
                    _cardMeta.update { it - name }
                    _images.update { list -> list.filterNot { it.name == name } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete dispimg $name", e)
                _error.value = "删除失败: ${e.message}"
            } finally {
                if (s === store) _isLoading.value = false
            }
        }
    }

    fun clearError() {
        _error.value = null
    }

    private fun nextDefaultFileName(): String {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val suffix = System.currentTimeMillis() % 1_000_000L
        return "IMG_${ts}_$suffix.jpg"
    }

    class Factory(
        private val application: Application,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return DispImgViewModel(application) as T
        }
    }

    private companion object {
        const val TAG = "DispImgViewModel"
    }
}
