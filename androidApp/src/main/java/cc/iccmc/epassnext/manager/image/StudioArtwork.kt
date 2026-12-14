package cc.iccmc.epassnext.manager.image

import android.content.Context
import android.graphics.*
import android.net.Uri
import cc.iccmc.epassnext.image.BootLogo
import kotlin.math.roundToInt

internal data class StudioArtwork(
    val source: Bitmap?,
    val fill: Boolean,
) {
    fun render(width: Int = BootLogo.WIDTH): Bitmap {
        val canvasWidth = BootLogo.WIDTH.toFloat()
        val canvasHeight = BootLogo.HEIGHT.toFloat()
        val bitmap = Bitmap.createBitmap(width, width, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(width / canvasWidth, width / canvasHeight)
        canvas.drawColor(Color.BLACK)
        source?.let {
            val widthScale = canvasWidth / it.width
            val heightScale = canvasHeight / it.height
            val scale = if (fill) maxOf(widthScale, heightScale) else minOf(widthScale, heightScale, 1f)
            val w = it.width * scale
            val h = it.height * scale
            val left = (canvasWidth - w) * .5f
            val top = (canvasHeight - h) * .5f
            canvas.drawBitmap(it, null, RectF(left, top, left + w, top + h), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return bitmap
    }

    fun encodeLogo(colors: Int, capacity: Int): StudioLogo {
        val image = render()
        val pixels = IntArray(image.width * image.height)
        try { image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height) }
        finally { image.recycle() }
        return StudioLogo.encode(pixels, colors, capacity)
    }

    companion object {
        const val LOGO_PREVIEW_SIDE = 2400

        fun loadLogo(context: Context, uri: Uri, crop: Rect?, rotation: Int): Bitmap {
            val image = if (crop == null) load(context, uri, BootLogo.WIDTH) else {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    // 裁剪框使用已校正方向的预览坐标，最终从原图取样，避免局部放大时丢失细节。
                    val width = info.size.width
                    val height = info.size.height
                    val previewScale = minOf(1.0, LOGO_PREVIEW_SIDE.toDouble() / maxOf(width, height))
                    val side = minOf(crop.width(), crop.height())
                    require(side > 0) { "裁剪区域无效" }
                    val scale = minOf(1.0, BootLogo.WIDTH * previewScale / side)
                    val w = (width * scale).roundToInt().coerceAtLeast(1)
                    val h = (height * scale).roundToInt().coerceAtLeast(1)
                    val ratio = scale / previewScale
                    val size = (side * ratio).roundToInt().coerceIn(1, minOf(w, h))
                    val left = (crop.left * ratio).roundToInt().coerceIn(0, w - size)
                    val top = (crop.top * ratio).roundToInt().coerceIn(0, h - size)
                    decoder.setTargetSize(w, h)
                    decoder.crop = Rect(left, top, left + size, top + size)
                }
            }
            if (rotation == 0) return image
            val matrix = Matrix().apply { setRotate(rotation.toFloat()) }
            return Bitmap.createBitmap(image, 0, 0, image.width, image.height, matrix, true)
        }

        fun load(context: Context, uri: Uri, maxSide: Int): Bitmap {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = minOf(1.0, maxSide.toDouble() / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize(maxOf(1, (info.size.width * scale).roundToInt()),
                    maxOf(1, (info.size.height * scale).roundToInt()))
            }
        }
    }
}
