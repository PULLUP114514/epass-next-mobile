package cc.iccmc.epassnext.wireless

import cc.iccmc.epassnext.manager.repository.safeRelativePath
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal suspend fun exchangeBleFile(
    request: ByteArray, mtu: Int,
    fragment: suspend (ByteArray) -> Unit, select: suspend (ByteArray) -> Unit, read: suspend () -> ByteArray,
): ByteArray {
    require(request.size in 33..1948 && mtu >= 23)
    fun view(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val frame = view(request)
    val id = frame.getInt(8)
    val op = frame.getShort(6).toInt()
    require(frame.getInt(0) == 0x31534645 && frame.getShort(4).toInt() == 1 && id != 0 &&
        op in setOf(1, 2, 3, 4, 5, 6, 7, 9, 10, 11, 12, 13, 14, 19, 20, 21, 22)) { "蓝牙通道不支持此操作" }
    if (op in 20..22) {
        val length = frame.getInt(28)
        val extra = request.size - 32 - length
        require(length in 1..request.size - 32 && frame.getInt(12) == 0 && frame.getLong(16) == 0L &&
            frame.getInt(24) == extra && (if (op == 20) extra > 0 else extra == 0)) { "蓝牙上传请求无效" }
        val name = request.decodeToString(32, 32 + length, throwOnInvalidSequence = true)
        require(name.startsWith('/') && safeRelativePath(name.drop(1)) &&
            name.substringAfterLast('/').matches(Regex("[.]epass-upload-[0-9a-f]{1,16}"))) { "上传暂存路径无效" }
        if (op == 20) {
            val dest = request.decodeToString(32 + length, throwOnInvalidSequence = true)
            require(dest.startsWith('/') && safeRelativePath(dest.drop(1)) &&
                dest.substringBeforeLast('/') == name.substringBeforeLast('/')) { "上传目标路径无效" }
        }
    }
    if (op == 5) {
        require(frame.getInt(12) == 0 && frame.getLong(16) == 0L && frame.getInt(24) == 0 &&
            frame.getInt(28) == request.size - 32) { "蓝牙新建文件夹请求无效" }
        val path = request.decodeToString(32, throwOnInvalidSequence = true)
        require(path.startsWith('/') && safeRelativePath(path.drop(1)) && path.none { it.isISOControl() }) {
            "新建文件夹路径无效"
        }
    }
    if (op == 3) {
        val pathLength = frame.getInt(28)
        require(pathLength in 1..request.size - 33 && frame.getInt(24) == request.size - 32 - pathLength &&
            frame.getLong(16) in 0L..(65536L - frame.getInt(24))) { "蓝牙写入范围无效" }
    }
    var pos = 0
    while (pos < request.size) {
        val n = minOf(request.size - pos, minOf(244, mtu - 3) - 8)
        val packet = view(ByteArray(n + 8))
        packet.putInt(id).putShort(request.size.toShort()).putShort(pos.toShort()).put(request, pos, n)
        fragment(packet.array())
        pos += n
    }
    suspend fun page(offset: Int): ByteBuffer {
        val raw = read()
        check(raw.size >= 9) { "蓝牙文件回复过短" }
        val p = view(raw)
        check(p.getInt(0) == id && p.getShort(6).toInt() == offset) { "蓝牙文件回复与请求不匹配" }
        return p
    }
    var pending = page(0)
    withTimeout(15000) {
        while (pending.get(8).toInt() == 0) {
            delay(30)
            pending = page(0)
        }
    }
    check(pending.get(8).toInt() == 1) { "设备上的 Linux 文件服务未就绪或正在执行其它传输" }
    val size = pending.getShort(4).toInt()
    check(size in 32..1948)
    val result = ByteArray(size)
    pos = 0
    while (true) {
        val n = pending.capacity() - 9
        check(pending.get(8).toInt() == 1 && pending.getShort(4).toInt() == size && n in 1..(size - pos))
        pending.array().copyInto(result, pos, 9)
        pos += n
        if (pos == size) break
        select(view(ByteArray(6)).putInt(id).putShort(pos.toShort()).array())
        pending = page(pos)
    }
    check(result.copyOfRange(0, 12).contentEquals(request.copyOfRange(0, 12))) { "EFS1 会话标识不匹配" }
    return result
}
