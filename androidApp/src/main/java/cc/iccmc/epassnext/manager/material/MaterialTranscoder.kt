package cc.iccmc.epassnext.manager.material

import android.content.Context
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import cc.iccmc.epass.cast.HevcEncoder
import cc.iccmc.epassnext.manager.model.MaterialCropRect
import cc.iccmc.epassnext.manager.model.MaterialResolution
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

internal class MaterialTranscoder(private val context: Context) {
    suspend fun export(request: SegmentRequest, file: File, progress: (Float) -> Unit) =
        withContext(Dispatchers.IO) {
            withSource(request.sourceUri, request.startMs * 1000) { source, format ->
                val rotation = format.getInteger(MediaFormat.KEY_ROTATION, 0)
                val fps = format.getNumber(MediaFormat.KEY_FRAME_RATE, 30).toFloat()
                    .takeIf { it.isFinite() && it > 0 }?.roundToInt()?.coerceIn(1, 60) ?: 30
                val transfer = format.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0)
                val hdr = transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG
                if (hdr && Build.VERSION.SDK_INT >= 31) {
                    format.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                }

                // 预览已经应用旋转，解码时保留原始方向，在 YUV 采样时只旋转一次。
                format.setInteger(MediaFormat.KEY_ROTATION, 0)
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                val decoder = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
                try {
                    decoder.configure(format, null, null, 0)
                    if (hdr) {
                        check(Build.VERSION.SDK_INT >= 31 && decoder.inputFormat.getInteger(
                            MediaFormat.KEY_COLOR_TRANSFER_REQUEST, 0) == MediaFormat.COLOR_TRANSFER_SDR_VIDEO
                        ) { "本机解码器不支持 HDR 转 SDR，请选择 SDR 视频" }
                    }
                    decoder.start()
                    val standard = if (hdr) MediaFormat.COLOR_STANDARD_BT709
                        else format.getInteger(MediaFormat.KEY_COLOR_STANDARD, 0)
                    val range = if (hdr) MediaFormat.COLOR_RANGE_LIMITED
                        else format.getInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                    HevcEncoder.material(fps, standard, range).use { encoder ->
                        val output = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC,
                            MaterialResolution.R720.width, MaterialResolution.R720.height)
                        output.setByteBuffer("csd-0", ByteBuffer.wrap(encoder.parameterSets()))
                        output.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                        try {
                            val track = muxer.addTrack(output)
                            muxer.start()
                            writeSegment(request, rotation, fps, source, decoder, encoder, muxer, track, progress)
                            muxer.stop()
                        } finally {
                            muxer.release()
                        }
                    }
                } finally {
                    decoder.release()
                }
            }
        }

    private suspend fun withSource(uri: Uri, startUs: Long,
                                   block: suspend (MediaExtractor, MediaFormat) -> Unit) {
        var source = MediaExtractor()
        var cached: File? = null
        fun selectVideo(): MediaFormat {
            for (i in 0 until source.trackCount) {
                val format = source.getTrackFormat(i)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") != true) continue
                source.selectTrack(i)
                source.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                check(source.sampleTime >= 0) { "无法定位视频起点" }
                return format
            }
            error("没有可读取的视频轨")
        }
        try {
            val format = try {
                source.setDataSource(context, uri, null)
                selectVideo()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // 某些文档提供方只返回管道，MediaExtractor 需要能 seek 的文件。
                source.release()
                source = MediaExtractor()
                val file = File.createTempFile("material_src_", ".tmp", context.cacheDir)
                cached = file
                checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            coroutineContext.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
                source.setDataSource(file.absolutePath)
                selectVideo()
            }
            block(source, format)
        } finally {
            source.release()
            cached?.delete()
        }
    }

    private suspend fun writeSegment(request: SegmentRequest, rotation: Int, fps: Int,
                                     source: MediaExtractor, decoder: MediaCodec, encoder: HevcEncoder,
                                     muxer: MediaMuxer, track: Int, progress: (Float) -> Unit) {
        val startUs = request.startMs * 1000
        val endUs = request.endMs * 1000
        val total = (((endUs - startUs) * fps + 500_000) / 1_000_000).coerceAtLeast(1)
        val sample = MediaCodec.BufferInfo()
        var written = 0L
        var loaded = false
        // x265 保留上一张 I420 输入，按输出时钟补帧或跳帧，无需缓存解码器的 Image。
        suspend fun emitUntil(limit: Long) {
            while (written < limit) {
                coroutineContext.ensureActive()
                val data = encoder.nextFrame()
                val type = (data[4].toInt() ushr 1) and 63
                check(data[0] == 0.toByte() && data[1] == 0.toByte() && data[2] == 0.toByte() &&
                    data[3] == 1.toByte() && type <= 31) { "HEVC 样本缺少视频切片" }
                sample.set(0, data.size, written * 1_000_000 / fps,
                    if (type in 16..21) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(track, ByteBuffer.wrap(data), sample)
                written++
                progress(written.toFloat() / total)
            }
        }

        var inputEnded = false
        val info = MediaCodec.BufferInfo()
        var lastActivity = SystemClock.elapsedRealtime()
        while (written < total) {
            coroutineContext.ensureActive()
            if (!inputEnded) {
                val input = decoder.dequeueInputBuffer(1000)
                if (input >= 0) {
                    val bytes = source.readSampleData(checkNotNull(decoder.getInputBuffer(input)), 0)
                    if (bytes < 0) {
                        decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEnded = true
                    } else {
                        decoder.queueInputBuffer(input, 0, bytes, source.sampleTime, 0)
                        source.advance()
                    }
                    lastActivity = SystemClock.elapsedRealtime()
                }
            }
            val output = decoder.dequeueOutputBuffer(info, 5000)
            if (output < 0) {
                check(SystemClock.elapsedRealtime() - lastActivity < 15000) { "视频解码超时" }
                continue
            }
            try {
                // B 帧的输入顺序和显示顺序可能不同，按解码后的时间戳截取。
                if (info.size > 0 && info.presentationTimeUs >= startUs) {
                    if (info.presentationTimeUs >= endUs) break
                    val slot = ((info.presentationTimeUs - startUs) * fps + 500_000) / 1_000_000
                    if (loaded) emitUntil(slot.coerceAtMost(total))
                    if (written >= total) break
                    val image = checkNotNull(decoder.getOutputImage(output)) { "解码器未提供 YUV 画面" }
                    image.use {
                        encoder.load(it, request.cropRect.decodedCrop(it.cropRect, rotation), rotation)
                    }
                    loaded = true
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            } finally {
                decoder.releaseOutputBuffer(output, false)
            }
            lastActivity = SystemClock.elapsedRealtime()
        }
        check(loaded) { "选区内没有可导出的视频帧" }
        emitUntil(total)
    }
}

internal fun MaterialCropRect.decodedCrop(visible: Rect, rotation: Int): Rect {
    val rotated = rotation == 90 || rotation == 270
    val w = if (rotated) visible.height() else visible.width()
    val h = if (rotated) visible.width() else visible.height()
    require(w >= 2 && h >= 2 && sourceWidth > 0 && sourceHeight > 0)
    fun even(value: Float) = value.roundToInt() and -2
    val x = even(left * w / sourceWidth).coerceIn(0, w - 2)
    val y = even(top * h / sourceHeight).coerceIn(0, h - 2)
    val r = even(right * w / sourceWidth).coerceIn(x + 2, w)
    val b = even(bottom * h / sourceHeight).coerceIn(y + 2, h)
    return when (rotation) {
        0 -> Rect(x, y, r, b)
        90 -> Rect(y, w - r, b, w - x)
        180 -> Rect(w - r, h - b, w - x, h - y)
        270 -> Rect(h - b, x, h - y, r)
        else -> error("不支持的视频旋转角度 $rotation")
    }.apply { offset(visible.left, visible.top) }
}
