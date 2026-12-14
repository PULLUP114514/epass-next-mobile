package cc.iccmc.epassnext.manager.material

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.net.Uri
import kotlin.math.roundToInt

internal val arkLogoBox = 224 to 112
internal val arkClassBox = 100 to 100

internal fun fittedSize(width: Int, height: Int, box: Pair<Int, Int>, pad: Boolean): Pair<Int, Int> {
    val scale = minOf(box.first.toDouble() / width, box.second.toDouble() / height,
        if (pad) Double.POSITIVE_INFINITY else 1.0)
    return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
}

internal fun decodeMark(context: Context, uri: Uri, box: Pair<Int, Int>, pad: Boolean = true): Bitmap {
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val size = info.size
        val (width, height) = fittedSize(size.width, size.height, box, pad)
        decoder.setTargetSize(width, height)
    }
    val (w, h) = box
    if (!pad || (bitmap.width == w && bitmap.height == h)) return bitmap
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
        val left = (w - bitmap.width) / 2
        val top = (h - bitmap.height) / 2
        Canvas(it).drawBitmap(bitmap, null, android.graphics.Rect(left, top, left + bitmap.width, top + bitmap.height), null)
    }
}
