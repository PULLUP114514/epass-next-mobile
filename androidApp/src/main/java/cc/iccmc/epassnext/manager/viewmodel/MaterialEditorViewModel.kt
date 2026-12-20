package cc.iccmc.epassnext.manager.viewmodel

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import cc.iccmc.epassnext.manager.image.ImageCropper
import cc.iccmc.epassnext.manager.material.MaterialBuildRequest
import cc.iccmc.epassnext.manager.material.MaterialVideoExporter
import cc.iccmc.epassnext.manager.material.SegmentRequest
import cc.iccmc.epassnext.manager.model.MaterialEditorTab
import cc.iccmc.epassnext.manager.model.MaterialResolution
import cc.iccmc.epassnext.manager.model.MaterialVideoInfo
import cc.iccmc.epassnext.manager.model.OverlayConfig
import cc.iccmc.epassnext.manager.model.SegmentTarget
import cc.iccmc.epassnext.manager.model.TransitionConfig
import cc.iccmc.epassnext.manager.model.TransitionType
import cc.iccmc.epassnext.manager.model.VideoSegmentState
import cc.iccmc.epassnext.manager.ui.FileFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class MaterialEditorUiState(
    val materialName: String = "",
    val materialDescription: String = "",
    val activeTab: MaterialEditorTab = MaterialEditorTab.Trim,
    val loop: VideoSegmentState = VideoSegmentState(),
    val intro: VideoSegmentState = VideoSegmentState(),
    val introEnabled: Boolean = false,
    val transitionIn: TransitionConfig = TransitionConfig(type = TransitionType.Fade, durationMs = 300L),
    val transitionLoop: TransitionConfig = TransitionConfig(type = TransitionType.Fade, durationMs = 300L),
    val overlay: OverlayConfig = OverlayConfig.None,
    val isLoadingVideo: Boolean = false,
    val isExporting: Boolean = false,
    val exportProgress: Float = 0f,
    val exportStage: String? = null,
    val createdUuid: String? = null,
    val error: FileFailure? = null,
    val notice: String? = null,
    val currentPositionMs: Long = 0L,
    val isPlaying: Boolean = false,
) {
    val currentTarget: SegmentTarget
        get() = if (activeTab == MaterialEditorTab.Intro) SegmentTarget.Intro else SegmentTarget.Loop

    val activeSegment: VideoSegmentState
        get() = segment(currentTarget)

    fun segment(target: SegmentTarget): VideoSegmentState = when (target) {
        SegmentTarget.Loop -> loop
        SegmentTarget.Intro -> intro
    }

    val canExport: Boolean
        get() {
            if (materialName.isBlank() || isLoadingVideo || isExporting) return false
            val loopInfo = loop.videoInfo ?: return false
            if (loop.endMs <= loop.startMs) return false
            if (loop.startMs < 0 || loop.endMs > loopInfo.durationMs) return false
            if (introEnabled) {
                val introInfo = intro.videoInfo ?: return false
                if (intro.endMs <= intro.startMs) return false
                if (intro.startMs < 0 || intro.endMs > introInfo.durationMs) return false
            }
            return true
        }
}

class MaterialEditorViewModel(
    private val application: Application
) : ViewModel() {
    private val exporter = MaterialVideoExporter(application)
    private var exportJob: Job? = null
    private var positionJob: Job? = null
    private val thumbnailJobs = mutableMapOf<SegmentTarget, Job>()
    private var currentPlayerUri: Uri? = null

    private val _uiState = MutableStateFlow(MaterialEditorUiState())
    val uiState: StateFlow<MaterialEditorUiState> = _uiState.asStateFlow()

    private val _loopThumbnails = MutableStateFlow<List<Bitmap>>(emptyList())
    val loopThumbnails: StateFlow<List<Bitmap>> = _loopThumbnails.asStateFlow()

    private val _introThumbnails = MutableStateFlow<List<Bitmap>>(emptyList())
    val introThumbnails: StateFlow<List<Bitmap>> = _introThumbnails.asStateFlow()

    val player: ExoPlayer = ExoPlayer.Builder(application).build().apply {
        repeatMode = Player.REPEAT_MODE_OFF
        playWhenReady = false
        volume = 0f
        addListener(object : Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                _uiState.update { state ->
                    val source = state.activeSegment.videoInfo?.displayName ?: currentPlayerUri?.toString().orEmpty()
                    state.copy(error = materialFailure("预览视频", source, error))
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _uiState.update { it.copy(isPlaying = isPlaying) }
                if (isPlaying) startPositionPolling()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    val seg = _uiState.value.activeSegment
                    seekTo(seg.startMs)
                }
            }
        })
    }

    fun onVideoPicked(target: SegmentTarget, uri: Uri) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingVideo = true,
                    error = null,
                    notice = null,
                    createdUuid = null,
                    exportProgress = 0f,
                )
            }
            try {
                persistReadPermission(uri)
                val videoInfo = withContext(Dispatchers.IO) { readVideoInfo(uri) }
                clearThumbnails(target)
                _uiState.update { state ->
                    val updatedSegment = VideoSegmentState(
                        videoInfo = videoInfo,
                        startMs = 0L,
                        endMs = videoInfo.durationMs,
                        cropScale = 1f,
                        cropX = 0.5f,
                        cropY = 0.5f,
                    )
                    val next = when (target) {
                        SegmentTarget.Loop -> state.copy(
                            loop = updatedSegment,
                            materialName = state.materialName.ifBlank {
                                videoInfo.displayName.substringBeforeLast('.')
                            },
                        )
                        SegmentTarget.Intro -> state.copy(
                            intro = updatedSegment,
                            introEnabled = true,
                        )
                    }
                    next.copy(
                        isLoadingVideo = false,
                        currentPositionMs = 0L,
                    )
                }
                loadThumbnails(target, uri, videoInfo)
                syncPlayerSource()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to read video $uri", e)
                val failure = materialFailure("读取视频", application.materialDocumentName(uri), e)
                _uiState.update {
                    it.copy(
                        isLoadingVideo = false,
                        error = failure,
                    )
                }
            }
        }
    }

    fun setIntroEnabled(enabled: Boolean) {
        _uiState.update { it.copy(introEnabled = enabled, error = null) }
        syncPlayerSource()
    }

    fun updateMaterialName(value: String) {
        _uiState.update { it.copy(materialName = value, error = null) }
    }

    fun updateMaterialDescription(value: String) {
        _uiState.update { it.copy(materialDescription = value, error = null) }
    }

    /**
     * 把用户选的图裁剪到素材尺寸，写入缓存临时 PNG，返回其 Uri。
     * 供过渡图 / 叠加图选择后调用；失败返回 null 并置错误。
     */
    suspend fun cropMaterialImage(
        sourceUri: Uri,
        resolution: MaterialResolution,
        scale: Float,
        xFraction: Float,
        yFraction: Float,
    ): Uri? = withContext(Dispatchers.IO) {
        try {
            val loaded = ImageCropper.load(application, sourceUri)
            val bytes = try {
                ImageCropper.cropToPng(loaded, resolution, scale, xFraction, yFraction)
            } finally {
                loaded.bitmap.recycle()
            }
            val dir = File(application.cacheDir, "material_crop").apply { mkdirs() }
            val file = File.createTempFile("crop_", ".png", dir)
            file.writeBytes(bytes)
            Uri.fromFile(file)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to crop material image", e)
            val failure = materialFailure("裁剪图片", application.materialDocumentName(sourceUri), e)
            _uiState.update { it.copy(error = failure) }
            null
        }
    }

    fun updateStartMs(target: SegmentTarget, value: Long) {
        _uiState.update { state ->
            val segment = state.segment(target)
            val duration = segment.videoInfo?.durationMs ?: return@update state
            val maxStart = (segment.endMs - MIN_DURATION_MS).coerceAtLeast(0L)
            val clamped = value.coerceIn(0L, maxStart.coerceAtMost(duration))
            state.replaceSegment(target, segment.copy(startMs = clamped)).copy(error = null)
        }
        ensurePlayerWithinBounds()
    }

    fun updateEndMs(target: SegmentTarget, value: Long) {
        _uiState.update { state ->
            val segment = state.segment(target)
            val duration = segment.videoInfo?.durationMs ?: return@update state
            val minEnd = (segment.startMs + MIN_DURATION_MS).coerceAtMost(duration)
            val clamped = value.coerceIn(minEnd, duration.coerceAtLeast(minEnd))
            state.replaceSegment(target, segment.copy(endMs = clamped)).copy(error = null)
        }
        ensurePlayerWithinBounds()
    }

    fun updateCropScale(target: SegmentTarget, value: Float) {
        _uiState.update { state ->
            val segment = state.segment(target)
            state.replaceSegment(
                target,
                segment.copy(cropScale = value.coerceIn(0.25f, 1f)),
            ).copy(error = null)
        }
    }

    fun updateCropPosition(target: SegmentTarget, xFraction: Float, yFraction: Float) {
        _uiState.update { state ->
            val segment = state.segment(target)
            state.replaceSegment(
                target,
                segment.copy(
                    cropX = xFraction.coerceIn(0f, 1f),
                    cropY = yFraction.coerceIn(0f, 1f),
                ),
            ).copy(error = null)
        }
    }

    fun selectTab(tab: MaterialEditorTab) {
        _uiState.update { it.copy(activeTab = tab) }
        syncPlayerSource()
    }

    fun updateTransitionIn(config: TransitionConfig) {
        _uiState.update { it.copy(transitionIn = config, error = null) }
    }

    fun updateTransitionLoop(config: TransitionConfig) {
        _uiState.update { it.copy(transitionLoop = config, error = null) }
    }

    fun updateOverlay(config: OverlayConfig) {
        _uiState.update { it.copy(overlay = config, error = null) }
    }

    fun togglePlayback() {
        if (player.isPlaying) {
            player.pause()
            return
        }
        val seg = _uiState.value.activeSegment
        if (seg.videoInfo == null) return
        val pos = player.currentPosition
        if (pos < seg.startMs || pos >= seg.endMs - 50L) {
            player.seekTo(seg.startMs)
        }
        player.play()
    }

    fun seekTo(positionMs: Long) {
        val seg = _uiState.value.activeSegment
        if (seg.videoInfo == null) return
        val upper = (seg.endMs.takeIf { it > 0L } ?: positionMs).coerceAtLeast(seg.startMs)
        val clamped = positionMs.coerceIn(seg.startMs, upper)
        player.seekTo(clamped)
        _uiState.update { it.copy(currentPositionMs = clamped) }
    }

    fun createMaterial() {
        val state = _uiState.value
        fun invalid(path: String, reason: String) {
            _uiState.update { it.copy(error = FileFailure("生成素材", path, reason)) }
        }
        if (!state.canExport) {
            invalid(state.materialName, "请检查素材信息、loop / intro 视频设置")
            return
        }
        val loopInfo = state.loop.videoInfo ?: return
        val loopCrop = state.loop.cropRect ?: run {
            invalid(loopInfo.displayName, "loop 裁切范围无效")
            return
        }
        val introRequest: SegmentRequest? = if (state.introEnabled) {
            val info = state.intro.videoInfo ?: run {
                invalid("intro.mp4", "已启用入场动画，请选择入场视频")
                return
            }
            val crop = state.intro.cropRect ?: run {
                invalid(info.displayName, "intro 裁切范围无效")
                return
            }
            SegmentRequest(
                sourceUri = info.uri,
                cropRect = crop,
                startMs = state.intro.startMs,
                endMs = state.intro.endMs,
            )
        } else null

        player.pause()

        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExporting = true,
                    exportProgress = 0f,
                    exportStage = "准备导出",
                    createdUuid = null,
                    error = null,
                    notice = null,
                )
            }
            try {
                val request = MaterialBuildRequest(
                    materialName = state.materialName,
                    description = state.materialDescription,
                    loop = SegmentRequest(
                        sourceUri = loopInfo.uri,
                        cropRect = loopCrop,
                        startMs = state.loop.startMs,
                        endMs = state.loop.endMs,
                    ),
                    intro = introRequest,
                    introDurationMs = if (state.introEnabled) state.intro.endMs - state.intro.startMs else null,
                    transitionIn = state.transitionIn,
                    transitionLoop = if (state.introEnabled) state.transitionLoop else null,
                    overlay = state.overlay,
                )
                val uuid = exporter.createMaterial(request) { stage, fraction ->
                    _uiState.update {
                        it.copy(exportStage = stage, exportProgress = fraction.coerceIn(0f, 1f))
                    }
                }
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        exportProgress = 1f,
                        exportStage = null,
                        createdUuid = uuid,
                    )
                }
            } catch (e: CancellationException) {
                Log.i(TAG, "Material creation cancelled")
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        exportProgress = 0f,
                        exportStage = null,
                        notice = "已取消生成",
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create material", e)
                val paths = listOfNotNull(state.materialName, loopInfo.displayName,
                    state.intro.videoInfo?.displayName?.takeIf { state.introEnabled }).joinToString("\n")
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        exportStage = null,
                        error = materialFailure("生成素材 · ${it.exportStage.orEmpty()}", paths, e),
                    )
                }
            } finally {
                exportJob = null
            }
        }
    }

    fun cancelExport() {
        exportJob?.cancel()
    }

    fun clearError() {
        _uiState.update { it.copy(error = null, notice = null) }
    }

    fun consumeCreatedUuid() {
        _uiState.update { it.copy(createdUuid = null) }
    }

    private fun MaterialEditorUiState.replaceSegment(
        target: SegmentTarget,
        segment: VideoSegmentState,
    ): MaterialEditorUiState = when (target) {
        SegmentTarget.Loop -> copy(loop = segment)
        SegmentTarget.Intro -> copy(intro = segment)
    }

    private fun ensurePlayerWithinBounds() {
        val seg = _uiState.value.activeSegment
        if (seg.videoInfo == null) return
        val pos = player.currentPosition
        if (pos < seg.startMs || pos > seg.endMs) {
            player.seekTo(seg.startMs)
            _uiState.update { it.copy(currentPositionMs = seg.startMs) }
        }
    }

    private fun syncPlayerSource() {
        val state = _uiState.value
        val target = state.currentTarget
        val seg = state.segment(target)
        // intro 段在未启用时不应播放它的视频，回落到 loop
        val effectiveSegment = if (target == SegmentTarget.Intro && !state.introEnabled) {
            state.loop
        } else {
            seg
        }
        val targetUri = effectiveSegment.videoInfo?.uri
        if (targetUri == currentPlayerUri) return
        currentPlayerUri = targetUri
        if (targetUri != null) {
            player.setMediaItem(MediaItem.fromUri(targetUri))
            player.prepare()
            player.seekTo(effectiveSegment.startMs)
            player.pause()
            _uiState.update { it.copy(currentPositionMs = effectiveSegment.startMs) }
        } else {
            player.stop()
            player.clearMediaItems()
            _uiState.update { it.copy(currentPositionMs = 0L, isPlaying = false) }
        }
    }

    private fun startPositionPolling() {
        positionJob?.cancel()
        positionJob = viewModelScope.launch {
            while (player.isPlaying) {
                val pos = player.currentPosition
                val seg = _uiState.value.activeSegment
                when {
                    seg.endMs > 0L && pos >= seg.endMs -> {
                        player.seekTo(seg.startMs)
                        _uiState.update { it.copy(currentPositionMs = seg.startMs) }
                    }
                    pos < seg.startMs -> {
                        player.seekTo(seg.startMs)
                        _uiState.update { it.copy(currentPositionMs = seg.startMs) }
                    }
                    else -> {
                        _uiState.update { it.copy(currentPositionMs = pos) }
                    }
                }
                delay(POSITION_POLL_MS)
            }
            _uiState.update { it.copy(currentPositionMs = player.currentPosition) }
        }
    }

    private fun thumbnailsFlow(target: SegmentTarget): MutableStateFlow<List<Bitmap>> =
        when (target) {
            SegmentTarget.Loop -> _loopThumbnails
            SegmentTarget.Intro -> _introThumbnails
        }

    private fun clearThumbnails(target: SegmentTarget) {
        thumbnailJobs.remove(target)?.cancel()
        val flow = thumbnailsFlow(target)
        flow.value.forEach { if (!it.isRecycled) it.recycle() }
        flow.value = emptyList()
    }

    private fun loadThumbnails(target: SegmentTarget, uri: Uri, info: MaterialVideoInfo) {
        val flow = thumbnailsFlow(target)
        thumbnailJobs[target]?.cancel()
        thumbnailJobs[target] = viewModelScope.launch(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(application, uri)
                val rotation = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toFloatOrNull()
                    ?: 0f
                val collected = ArrayList<Bitmap>(THUMBNAIL_COUNT)
                for (i in 0 until THUMBNAIL_COUNT) {
                    ensureActive()
                    val rawFrame = extractFrame(retriever, info.durationMs, i)
                    val frame = rawFrame?.let { rotateIfNeeded(it, rotation) }
                    if (frame != null) {
                        collected += frame
                        val snapshot = collected.toList()
                        withContext(Dispatchers.Main + NonCancellable) {
                            flow.value = snapshot
                        }
                    }
                }
            } catch (_: CancellationException) {
                // ignore
            } catch (e: Exception) {
                Log.w(TAG, "Failed to extract thumbnails", e)
            } finally {
                retriever.release()
            }
        }
    }

    private fun extractFrame(
        retriever: MediaMetadataRetriever,
        durationMs: Long,
        index: Int
    ): Bitmap? {
        val frameTimeUs = if (THUMBNAIL_COUNT <= 1) {
            0L
        } else {
            durationMs * 1000L * index / (THUMBNAIL_COUNT - 1)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                frameTimeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                THUMBNAIL_LONG_SIDE_PX,
                THUMBNAIL_LONG_SIDE_PX
            )
        } else {
            val raw = retriever.getFrameAtTime(
                frameTimeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: return null
            val longer = maxOf(raw.width, raw.height).coerceAtLeast(1)
            val scale = THUMBNAIL_LONG_SIDE_PX.toFloat() / longer
            val targetW = (raw.width * scale).toInt().coerceAtLeast(1)
            val targetH = (raw.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(raw, targetW, targetH, true)
            if (scaled !== raw) raw.recycle()
            scaled
        }
    }

    private fun rotateIfNeeded(bitmap: Bitmap, rotation: Float): Bitmap {
        if (rotation == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(rotation) }
        val rotated = Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true
        )
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    private fun persistReadPermission(uri: Uri) {
        try {
            application.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
            // Some providers grant only transient access; immediate export can still use it.
        }
    }

    private fun readVideoInfo(uri: Uri): MaterialVideoInfo {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(application, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?: throw IllegalArgumentException("无法读取视频时长")
            if (durationMs < MIN_DURATION_MS) {
                throw IllegalArgumentException("视频时长至少需要 0.5 秒")
            }
            val rawWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()
                ?: throw IllegalArgumentException("无法读取视频宽度")
            val rawHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()
                ?: throw IllegalArgumentException("无法读取视频高度")
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()
                ?: 0
            val (width, height) = if (rotation % 180 == 0) {
                rawWidth to rawHeight
            } else {
                rawHeight to rawWidth
            }

            return MaterialVideoInfo(
                uri = uri,
                displayName = displayName(uri),
                durationMs = durationMs,
                width = width,
                height = height,
            )
        } finally {
            retriever.release()
        }
    }

    private fun displayName(uri: Uri): String {
        application.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) {
                cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return "新建素材"
    }

    override fun onCleared() {
        positionJob?.cancel()
        thumbnailJobs.values.forEach { it.cancel() }
        exportJob?.cancel()
        _loopThumbnails.value.forEach { if (!it.isRecycled) it.recycle() }
        _introThumbnails.value.forEach { if (!it.isRecycled) it.recycle() }
        player.release()
        super.onCleared()
    }

    class Factory(private val application: Application) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(MaterialEditorViewModel::class.java)) {
                return MaterialEditorViewModel(application) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }

    companion object {
        private const val TAG = "MaterialEditorViewModel"
        private const val MIN_DURATION_MS = 500L
        private const val POSITION_POLL_MS = 33L
        private const val THUMBNAIL_COUNT = 10
        private const val THUMBNAIL_LONG_SIDE_PX = 160
    }
}
