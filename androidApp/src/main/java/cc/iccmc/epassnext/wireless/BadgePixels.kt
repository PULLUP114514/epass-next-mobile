package cc.iccmc.epassnext.wireless

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.abs

internal val badgePresets = badgeArtwork.map { it.first }

internal fun presetIndex(icon: ByteArray): Int {
    val id = (icon[0].toInt() and 255) or ((icon[1].toInt() and 255) shl 8)
    return if (id in badgePresets.indices) id else 0
}

internal fun presetBadge(index: Int): ByteArray = Base64.getDecoder().decode(badgeArtwork[index].second)

internal fun packBadge(palette: IntArray, pixel: (Int, Int) -> Int): ByteArray {
    val buffer = ByteBuffer.allocate(264).order(ByteOrder.LITTLE_ENDIAN)
    repeat(4) { buffer.putShort(palette.getOrElse(it) { 0 }.toShort()) }
    for (y in 0..31) for (x in 0..31 step 4) {
        var value = 0
        repeat(4) { value = (value shl 2) or pixel(x + it, y) }
        buffer.put(value.toByte())
    }
    return buffer.array()
}

internal fun rgb565(argb: Int) =
    ((argb ushr 8) and 0xf800) or ((argb ushr 5) and 0x7e0) or ((argb ushr 3) and 31)

internal fun expandBadge(icon: ByteArray): ByteArray = when (icon.size) {
    2 -> presetBadge(presetIndex(icon))
    264 -> icon
    else -> error("徽章长度无效")
}

internal fun ByteArray.badgeColor(index: Int): Int {
    require(index in 0..3)
    val rgb = (this[2 * index].toInt() and 255) or ((this[2 * index + 1].toInt() and 255) shl 8)
    val r = (rgb shr 11) * 255 / 31
    val g = ((rgb shr 5) and 63) * 255 / 63
    val b = (rgb and 31) * 255 / 31
    return (255 shl 24) or (r shl 16) or (g shl 8) or b
}

internal fun ByteArray.withBadgeColor(index: Int, argb: Int): ByteArray {
    require(index in 0..3)
    return copyOf().also {
        val rgb = rgb565(argb)
        it[2 * index] = rgb.toByte()
        it[2 * index + 1] = (rgb ushr 8).toByte()
    }
}

// 每行从左到右，每字节的高两位对应最左一格。用色号比较，允许多个色位暂时同色。
internal fun ByteArray.badgeIndex(cell: Int): Int {
    require(cell in 0..1023)
    return (this[8 + cell / 4].toInt() ushr (6 - 2 * (cell % 4))) and 3
}

private fun ByteArray.paint(cell: Int, color: Int) {
    val offset = 8 + cell / 4
    val shift = 6 - 2 * (cell % 4)
    this[offset] = ((this[offset].toInt() and (3 shl shift).inv()) or (color shl shift)).toByte()
}

internal fun ByteArray.badgeLine(start: Int, end: Int, color: Int): ByteArray {
    require(start in 0..1023 && end in 0..1023 && color in 0..3)
    val next = copyOf()
    var x = start % 32
    var y = start / 32
    val dx = abs(end % 32 - x)
    val dy = -abs(end / 32 - y)
    val sx = if (x < end % 32) 1 else -1
    val sy = if (y < end / 32) 1 else -1
    var error = dx + dy
    while (true) {
        val cell = y * 32 + x
        next.paint(cell, color)
        if (cell == end) return next
        val twice = error * 2
        if (twice >= dy) { error += dy; x += sx }
        if (twice <= dx) { error += dx; y += sy }
    }
}

internal fun ByteArray.badgeFill(start: Int, color: Int): ByteArray {
    require(color in 0..3)
    val source = badgeIndex(start)
    if (source == color) return this
    val next = copyOf()
    val queue = IntArray(1024)
    var head = 0
    var tail = 0
    fun visit(cell: Int) {
        if (next.badgeIndex(cell) != source) return
        next.paint(cell, color)
        queue[tail++] = cell
    }
    visit(start)
    while (head < tail) {
        val cell = queue[head++]
        if (cell % 32 > 0) visit(cell - 1)
        if (cell % 32 < 31) visit(cell + 1)
        if (cell >= 32) visit(cell - 32)
        if (cell < 992) visit(cell + 32)
    }
    return next
}

internal fun ByteArray.remapBadge(source: (x: Int, y: Int) -> Int): ByteArray {
    val result = copyOf()
    repeat(1024) { cell -> result.paint(cell, badgeIndex(source(cell % 32, cell / 32))) }
    return result
}

internal fun ByteArray.drawMirrored(
    horizontal: Boolean, vertical: Boolean, paint: ByteArray.(mask: Int) -> ByteArray,
): ByteArray {
    // 单元编号为 yyyyyxxxxx，分别反转五位即可映射到另一侧。
    var result = paint(0)
    if (horizontal) result = result.paint(31)
    if (vertical) result = result.paint(31 shl 5)
    if (horizontal && vertical) result = result.paint(1023)
    return result
}

internal class BadgeHistory(val frames: List<ByteArray>, val position: Int) {
    constructor(icon: ByteArray) : this(listOf(expandBadge(icon)), 0)
    val image get() = frames[position]
    val canUndo get() = position > 0
    val canRedo get() = position < frames.lastIndex
    fun undo() = if (canUndo) BadgeHistory(frames, position - 1) else this
    fun redo() = if (canRedo) BadgeHistory(frames, position + 1) else this
    fun commit(next: ByteArray): BadgeHistory {
        require(next.size == 264)
        if (image.contentEquals(next)) return this
        val items = frames.subList(maxOf(0, position - 63), position + 1) + listOf(next)
        return BadgeHistory(items, items.lastIndex)
    }
}
