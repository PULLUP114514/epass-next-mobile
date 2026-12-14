package cc.iccmc.epassnext.wireless

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.roundToInt

internal enum class BadgeTool(val title: String) {
    Pen("画笔"), Line("直线"), Fill("填充"), Picker("取色"), Eraser("橡皮")
}

internal data class BadgeViewport(val zoom: Float = 1f, val origin: Offset = Offset.Zero) {
    fun cell(point: Offset): Int {
        val local = (point - origin) * (32f / zoom)
        return floor(local.y).toInt().coerceIn(0, 31) * 32 + floor(local.x).toInt().coerceIn(0, 31)
    }

    fun transform(center: Offset, pan: Offset, factor: Float): BadgeViewport {
        val next = (zoom * factor).coerceIn(1f, 12f)
        val offset = center + pan - (center - origin) * (next / zoom)
        return BadgeViewport(next, Offset(offset.x.coerceIn(1f - next, 0f), offset.y.coerceIn(1f - next, 0f)))
    }
}

@Composable
internal fun BadgeCanvas(
    modifier: Modifier, image: ByteArray, tool: BadgeTool, color: Int, grid: Boolean,
    mirrorX: Boolean, mirrorY: Boolean,
    viewport: BadgeViewport, onViewport: (BadgeViewport) -> Unit,
    onPreview: (ByteArray?) -> Unit, onCommit: (ByteArray) -> Unit, onPick: (Int) -> Unit,
) {
    var cursor by remember { mutableStateOf<Int?>(null) }
    val bitmap = remember(image) { badgeBitmap(image).asImageBitmap() }
    val currentImage by rememberUpdatedState(image)
    val currentViewport by rememberUpdatedState(viewport)
    val commit by rememberUpdatedState(onCommit)
    Canvas(modifier.clipToBounds().semantics { contentDescription = "32 × 32 像素画布" }
        .pointerInput(tool, color, mirrorX, mirrorY) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val width = size.width.toFloat()
                val original = currentImage
                var view = currentViewport
                val first = view.cell(down.position / width)
                var last = first
                var stroke = original
                var transforming = false
                fun draw(cell: Int) {
                    cursor = cell
                    val base = if (tool == BadgeTool.Pen || tool == BadgeTool.Eraser) stroke else original
                    stroke = base.drawMirrored(mirrorX, mirrorY) { mask ->
                        val target = cell xor mask
                        when (tool) {
                            BadgeTool.Pen -> badgeLine(last xor mask, target, color)
                            BadgeTool.Eraser -> badgeLine(last xor mask, target, 0)
                            BadgeTool.Line -> badgeLine(first xor mask, target, color)
                            BadgeTool.Fill -> badgeFill(target, color)
                            BadgeTool.Picker -> original
                        }
                    }
                    last = cell
                    onPreview(stroke)
                }
                try {
                    draw(first)
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.size > 1) {
                            // 第二根手指落下后收回试画的笔迹，整个手势只移动视口。
                            if (!transforming) {
                                transforming = true
                                onPreview(null)
                                cursor = null
                            }
                            val center = event.calculateCentroid(useCurrent = false)
                            if (center != Offset.Unspecified) {
                                view = view.transform(center / width, event.calculatePan() / width, event.calculateZoom())
                                onViewport(view)
                            }
                        } else if (!transforming) {
                            val cell = view.cell(event.changes.first().position / width)
                            if (cell != last) draw(cell)
                        }
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    if (!transforming) {
                        if (tool == BadgeTool.Picker) onPick(original.badgeIndex(last)) else commit(stroke)
                    }
                } finally {
                    cursor = null
                    onPreview(null)
                }
            }
        }) {
        val side = (size.width * viewport.zoom).roundToInt()
        val x = (size.width * viewport.origin.x).roundToInt()
        val y = (size.height * viewport.origin.y).roundToInt()
        drawImage(bitmap, dstOffset = IntOffset(x, y), dstSize = IntSize(side, side), filterQuality = FilterQuality.None)
        val step = side / 32f
        if (grid) {
            for (i in 1..31) {
                val ink = if (i % 8 == 0) Color(0x9A8495A9) else Color(0x527E8A99)
                val weight = if (i % 8 == 0) 0.75.dp.toPx() else 1f
                val col = x + step * i
                val row = y + step * i
                drawLine(ink, Offset(col, 0f), Offset(col, size.height), weight)
                drawLine(ink, Offset(0f, row), Offset(size.width, row), weight)
            }
        }
        val axis = Color(0xD8FFB54A)
        if (mirrorX) drawLine(axis, Offset(x + side / 2f, 0f), Offset(x + side / 2f, size.height), 1.dp.toPx())
        if (mirrorY) drawLine(axis, Offset(0f, y + side / 2f), Offset(size.width, y + side / 2f), 1.dp.toPx())
        cursor?.let {
            val top = Offset(x + step * (it % 32), y + step * (it / 32))
            drawRect(Color.Black, top, Size(step, step), style = Stroke(2.dp.toPx()))
            drawRect(Color.White, top, Size(step, step), style = Stroke(1.dp.toPx()))
        }
    }
}
