package cc.iccmc.epassnext.manager.material

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import cc.iccmc.epassnext.manager.model.MaterialCropRect
import cc.iccmc.epassnext.manager.model.MaterialResolution
import cc.iccmc.epassnext.manager.model.OverlayConfig
import cc.iccmc.epassnext.manager.model.OverlayType
import cc.iccmc.epassnext.manager.model.TransitionConfig
import cc.iccmc.epassnext.manager.model.TransitionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class SegmentRequest(
    val sourceUri: Uri,
    val cropRect: MaterialCropRect,
    val startMs: Long,
    val endMs: Long,
)

data class MaterialBuildRequest(
    val materialName: String,
    val description: String,
    val loop: SegmentRequest,
    val intro: SegmentRequest?,
    val introDurationMs: Long?,
    val transitionIn: TransitionConfig,
    val transitionLoop: TransitionConfig?,
    val overlay: OverlayConfig,
)

class MaterialVideoExporter(context: Context) {
    private val appContext = context.applicationContext
    private val root = File(appContext.filesDir, "materials")

    suspend fun createMaterial(
        request: MaterialBuildRequest,
        onProgress: (stage: String, fraction: Float) -> Unit,
    ): String {
        validateRequest(request)
        val uuid = UUID.randomUUID().toString()
        val materialDir = withContext(Dispatchers.IO) {
            File(root, uuid).also { dir ->
                if (!dir.mkdirs()) {
                    throw IllegalStateException("无法创建素材目录")
                }
            }
        }

        try {
            val transcoder = MaterialTranscoder(appContext)
            onProgress(STAGE_LOOP, 0f)
            val loopFile = File(materialDir, LOOP_FILE)
            transcoder.export(request.loop, loopFile) { p ->
                onProgress(STAGE_LOOP, (p * 0.6f).coerceIn(0f, 0.6f))
            }
            withContext(Dispatchers.IO) { validateOutputVideo(loopFile) }

            val introFile = if (request.intro != null) {
                onProgress(STAGE_INTRO, 0.6f)
                File(materialDir, INTRO_FILE).also { file ->
                    transcoder.export(request.intro, file) { p ->
                        onProgress(STAGE_INTRO, (0.6f + p * 0.25f).coerceIn(0f, 0.85f))
                    }
                    withContext(Dispatchers.IO) { validateOutputVideo(file) }
                }
            } else null

            onProgress(STAGE_ASSETS, 0.85f)
            val copiedAssets = withContext(Dispatchers.IO) {
                copyAssets(materialDir, request)
            }
            onProgress(STAGE_ASSETS, 0.92f)

            onProgress(STAGE_ICON, 0.92f)
            val iconFileName = withContext(Dispatchers.IO) {
                extractIconFromLoop(loopFile, materialDir)
            }
            onProgress(STAGE_ICON, 0.95f)

            onProgress(STAGE_CONFIG, 0.95f)
            withContext(Dispatchers.IO) {
                writeFullConfig(
                    materialDir = materialDir,
                    uuid = uuid,
                    request = request,
                    introExportedFileName = introFile?.name,
                    copiedAssets = copiedAssets,
                    iconFileName = iconFileName,
                )
            }
            onProgress(STAGE_DONE, 1f)
            return uuid
        } catch (e: Exception) {
            withContext(NonCancellable + Dispatchers.IO) {
                materialDir.deleteRecursively()
            }
            throw e
        }
    }

    private fun validateRequest(request: MaterialBuildRequest) {
        require(request.materialName.isNotBlank()) { "素材名称不能为空" }
        require(request.loop.endMs > request.loop.startMs) { "loop 时间范围无效" }
        require(request.loop.cropRect.width > 0f && request.loop.cropRect.height > 0f) { "loop 裁切范围无效" }
        request.intro?.let { intro ->
            require(intro.endMs > intro.startMs) { "intro 时间范围无效" }
            require(intro.cropRect.width > 0f && intro.cropRect.height > 0f) { "intro 裁切范围无效" }
            require((request.introDurationMs ?: 0L) > 0L) { "intro 时长无效" }
        }
        if (request.transitionIn.type != TransitionType.None) {
            require(request.transitionIn.durationMs > 0L) { "transition_in 时长必须大于 0" }
        }
        request.transitionLoop?.let { tl ->
            if (tl.type != TransitionType.None) {
                require(tl.durationMs > 0L) { "transition_loop 时长必须大于 0" }
            }
        }
        when (val ov = request.overlay) {
            is OverlayConfig.None -> Unit
            is OverlayConfig.Profile -> {
                require(ov.appearTimeMs in 1..Int.MAX_VALUE / 1000L) { "通行证出现时间超出范围" }
            }
            is OverlayConfig.Image -> {
                require(ov.appearTimeMs > 0L) { "overlay.appear_time 必须大于 0" }
                require(ov.durationMs > 0L) { "overlay.duration 必须大于 0" }
            }
            is OverlayConfig.Arknights -> {
                require(ov.appearTimeMs > 0L) { "overlay.appear_time 必须大于 0" }
            }
        }
    }

    private fun copyAssets(
        materialDir: File,
        request: MaterialBuildRequest,
    ): CopiedAssets {
        // 内置图标按 360×640 画布设计，用户选择的图片已经裁成 720×1280。
        val factor = 2

        val tx = request.transitionIn
        val transitionInImg = if (tx.type != TransitionType.None && tx.imageUri != null) {
            copyImage(tx.imageUri, materialDir, ASSET_TRANSITION_IN)
        } else null

        val transitionLoopImg = request.transitionLoop?.let { tl ->
            if (tl.type != TransitionType.None && tl.imageUri != null) {
                copyImage(tl.imageUri, materialDir, ASSET_TRANSITION_LOOP)
            } else null
        }

        val overlay = when (val ov = request.overlay) {
            is OverlayConfig.None -> emptyMap()
            is OverlayConfig.Image -> mapOf(
                "image" to ov.imageUri?.let { copyImage(it, materialDir, ASSET_OVERLAY_IMAGE) },
            )
            is OverlayConfig.Arknights -> mapOf(
                "logo" to copyMark(ov.customLogo, ov.logoPreset.assetPath, materialDir, ASSET_OVERLAY_LOGO, factor),
                "operator_class_icon" to copyMark(ov.customClassIcon, ov.operatorClassPreset.assetPath, materialDir, ASSET_OVERLAY_OP_ICON, factor),
            )
            is OverlayConfig.Profile -> ov.imageKeys.associateWith { key ->
                val name = "overlay_$key.png"
                val uri = ov.images.getValue(key)
                if (key == "image") {
                    checkNotNull(copyImage(uri, materialDir, name)) { "无法读取通行证整图" }
                } else {
                    val bitmap = decodeMark(appContext, uri, ov.type.markSize(key))
                    checkNotNull(writeScaledPng(bitmap, materialDir, name, 1)) { "无法写入通行证徽标" }
                }
            }
        }
        return CopiedAssets(transitionInImg, transitionLoopImg, overlay.mapNotNull { (key, value) ->
            value?.let { key to it }
        }.toMap())
    }

    private fun copyImage(uri: Uri, materialDir: File, fileName: String): String? {
        return try {
            val target = File(materialDir, fileName)
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { out -> input.copyTo(out) }
            } ?: return null
            if (target.length() > 0L) fileName else null
        } catch (_: Exception) {
            null
        }
    }

    private fun copyMark(uri: Uri?, assetPath: String, materialDir: File, fileName: String, factor: Int): String? {
        if (uri != null) {
            val bitmap = if (fileName == ASSET_OVERLAY_OP_ICON) decodeMark(appContext, uri, arkClassBox)
                else decodeMark(appContext, uri, arkLogoBox, pad = false)
            return checkNotNull(writeScaledPng(bitmap, materialDir, fileName, 1)) { "无法写入通行证图标" }
        }
        return try {
            val bitmap = appContext.assets.open(assetPath).use {
                android.graphics.BitmapFactory.decodeStream(it)
            } ?: return null
            writeScaledPng(bitmap, materialDir, fileName, factor)
        } catch (_: Exception) {
            null
        }
    }

    private fun writeScaledPng(src: Bitmap, materialDir: File, fileName: String, factor: Int): String? {
        val scaled = Bitmap.createScaledBitmap(src, src.width * factor, src.height * factor, true)
        return try {
            val target = File(materialDir, fileName)
            target.outputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (target.length() > 0L) fileName else null
        } finally {
            if (scaled !== src) scaled.recycle()
            src.recycle()
        }
    }

    /**
     * 从 loop.mp4 抓取第一帧，居中裁出正方形并缩放保存为 icon.png。
     * loop.mp4 现在已是档位精确尺寸、无黑边，直接居中正方形裁剪即可。
     *
     * 返回相对文件名；失败时返回 null（不抛错以免影响整体导出）。
     */
    private fun extractIconFromLoop(loopFile: File, materialDir: File): String? {
        if (!loopFile.exists() || loopFile.length() <= 0L) return null
        val retriever = MediaMetadataRetriever()
        var frame: Bitmap? = null
        var cropped: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            retriever.setDataSource(loopFile.absolutePath)
            frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: return null

            val srcW = frame.width
            val srcH = frame.height
            if (srcW <= 0 || srcH <= 0) return null

            val side = minOf(srcW, srcH)
            val cropX = ((srcW - side) / 2).coerceAtLeast(0)
            val cropY = ((srcH - side) / 2).coerceAtLeast(0)
            cropped = Bitmap.createBitmap(frame, cropX, cropY, side, side)

            val target = side.coerceAtMost(ICON_MAX_SIZE_PX)
            scaled = if (target == side) cropped else Bitmap.createScaledBitmap(cropped, target, target, true)

            val iconFile = File(materialDir, ICON_FILE)
            iconFile.outputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (iconFile.length() > 0L) ICON_FILE else null
        } catch (_: Exception) {
            null
        } finally {
            if (scaled != null && scaled !== cropped) scaled.recycle()
            if (cropped != null && cropped !== frame) cropped.recycle()
            frame?.recycle()
            try { retriever.release() } catch (_: Exception) { }
        }
    }

    private fun writeFullConfig(
        materialDir: File,
        uuid: String,
        request: MaterialBuildRequest,
        introExportedFileName: String?,
        copiedAssets: CopiedAssets,
        iconFileName: String?,
    ) {
        val config = JSONObject().apply {
            put("version", EpConfig.MAX_VERSION)
            put("uuid", uuid)
            put("name", request.materialName.trim())
            put("description", request.description.ifBlank { "(无描述)" })
            put("screen", MaterialResolution.R720.screenName)
            if (iconFileName != null) put("icon", iconFileName)

            put("loop", JSONObject().put("file", LOOP_FILE))

            if (introExportedFileName != null && request.introDurationMs != null) {
                put(
                    "intro",
                    JSONObject().apply {
                        put("enabled", true)
                        put("file", introExportedFileName)
                        put("duration", request.introDurationMs * 1000L)
                    }
                )
            }

            put(
                "transition_in",
                transitionJson(request.transitionIn, copiedAssets.transitionIn),
            )

            if (request.transitionLoop != null) {
                put(
                    "transition_loop",
                    transitionJson(request.transitionLoop, copiedAssets.transitionLoop),
                )
            }

            put(
                "overlay",
                overlayJson(request.overlay, copiedAssets),
            )
        }
        File(materialDir, CONFIG_FILE).writeText(config.toString(2))
    }

    private fun transitionJson(config: TransitionConfig, imagePath: String?): JSONObject {
        val obj = JSONObject().put("type", config.type.token)
        if (config.type == TransitionType.None) return obj
        val options = JSONObject().apply {
            put("duration", config.durationMs * 1000L)
            if (imagePath != null) put("image", imagePath)
            put("background_color", colorToHex(config.backgroundColor))
        }
        obj.put("options", options)
        return obj
    }

    private fun overlayJson(config: OverlayConfig, assets: CopiedAssets): JSONObject {
        return when (config) {
            is OverlayConfig.None -> JSONObject().put("type", OverlayType.None.token)
            is OverlayConfig.Profile -> config.toOverlayJson(assets.overlay)
            is OverlayConfig.Image -> JSONObject().apply {
                put("type", OverlayType.Image.token)
                val options = JSONObject().apply {
                    put("appear_time", config.appearTimeMs * 1000L)
                    put("duration", config.durationMs * 1000L)
                    assets.overlay["image"]?.let { put("image", it) }
                }
                put("options", options)
            }
            is OverlayConfig.Arknights -> JSONObject().apply {
                put("type", OverlayType.Arknights.token)
                val options = JSONObject().apply {
                    put("appear_time", config.appearTimeMs * 1000L)
                    put("operator_name", config.operatorName)
                    put("operator_code", config.operatorCode)
                    put("barcode_text", config.barcodeText)
                    put("aux_text", config.auxText)
                    put("staff_text", config.staffText)
                    put("color", colorToHex(config.color))
                    assets.overlay.forEach { (key, file) -> put(key, file) }
                    if (config.topLeftRhodesText.isNotEmpty()) {
                        put("top_left_rhodes", config.topLeftRhodesText)
                    }
                    if (config.topRightBarText.isNotEmpty()) {
                        put("top_right_bar_text", config.topRightBarText)
                    }
                }
                put("options", options)
            }
        }
    }

    private fun colorToHex(argb: Long): String {
        val r = ((argb shr 16) and 0xFFL).toInt()
        val g = ((argb shr 8) and 0xFFL).toInt()
        val b = (argb and 0xFFL).toInt()
        return String.format("#%02X%02X%02X", r, g, b)
    }

    private fun validateOutputVideo(outputFile: File) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(outputFile.absolutePath)
            check(extractor.trackCount == 1) { "导出文件应仅包含一条视频轨" }
            val video = extractor.getTrackFormat(0)
            extractor.selectTrack(0)
            check(video.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_HEVC &&
                video.getInteger(MediaFormat.KEY_WIDTH) == MaterialResolution.R720.width &&
                video.getInteger(MediaFormat.KEY_HEIGHT) == MaterialResolution.R720.height &&
                video.getInteger(MediaFormat.KEY_ROTATION, 0) == 0 &&
                extractor.sampleTime == 0L && extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            ) { "导出文件必须从关键帧开始，格式为 720×1280 H.265" }
        } finally {
            extractor.release()
        }
    }

    private data class CopiedAssets(
        val transitionIn: String?,
        val transitionLoop: String?,
        val overlay: Map<String, String>,
    )

    companion object {
        private const val CONFIG_FILE = "epconfig.json"
        private const val LOOP_FILE = "loop.mp4"
        private const val INTRO_FILE = "intro.mp4"
        private const val ICON_FILE = "icon.png"
        private const val ICON_MAX_SIZE_PX = 256

        private const val ASSET_TRANSITION_IN = "transition_in.png"
        private const val ASSET_TRANSITION_LOOP = "transition_loop.png"
        private const val ASSET_OVERLAY_IMAGE = "overlay.png"
        private const val ASSET_OVERLAY_LOGO = "overlay_logo.png"
        private const val ASSET_OVERLAY_OP_ICON = "overlay_op_icon.png"

        private const val STAGE_LOOP = "正在生成循环动画"
        private const val STAGE_INTRO = "正在生成入场动画"
        private const val STAGE_ASSETS = "正在拷贝资源"
        private const val STAGE_ICON = "正在生成素材图标"
        private const val STAGE_CONFIG = "正在写出配置"
        private const val STAGE_DONE = "完成"
    }
}
