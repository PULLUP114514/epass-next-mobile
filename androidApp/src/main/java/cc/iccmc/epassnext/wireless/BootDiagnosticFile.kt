package cc.iccmc.epassnext.wireless

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val LOGS = "boot-diagnostics"
private const val STATE = "boot-diagnostic-state"
private const val MAGIC = 0x45424431
private const val UART = 0
private const val BMC = 1
private const val END = 2
private const val RESET_REQUEST = 3
private val active = mutableSetOf<File>()

private fun oneLine(value: String) = value.map { if (it.isISOControl()) ' ' else it }.joinToString("")
private fun stamp(time: Long, format: String) = SimpleDateFormat(format, Locale.ROOT).format(Date(time))

class BootDiagnosticFile private constructor(
    val file: File,
    private val frames: File,
    private val journalFile: FileOutputStream,
    private val journal: DataOutputStream,
    private val text: DiagnosticText,
) {
    private var finished = false
    private var marked = false
    private var lastSync = System.nanoTime()
    private var writeFailure: IOException? = null

    @Synchronized fun append(isBmc: Boolean, data: ByteArray) {
        check(!finished) { "诊断文件已结束" }
        writeFailure?.let { throw it }
        if (data.isEmpty()) return
        val source = if (isBmc) BMC else UART
        try {
            journal.writeByte(source)
            journal.writeInt(data.size)
            journal.write(data)
            journal.flush()
            if (System.nanoTime() - lastSync >= 1_000_000_000L) {
                journalFile.fd.sync()
                lastSync = System.nanoTime()
            }
            text.append(source, data, data.size)
            text.flush()
        } catch (e: IOException) {
            writeFailure = e
            throw e
        }
    }

    @Synchronized fun markResetRequested() {
        check(!finished) { "诊断文件已结束" }
        writeFailure?.let { throw it }
        if (marked) return
        val time = System.currentTimeMillis()
        try {
            journal.writeByte(RESET_REQUEST)
            journal.writeLong(time)
            journal.flush()
            journalFile.fd.sync()
            text.resetRequested(time)
            marked = true
        } catch (e: IOException) {
            writeFailure = e
            throw e
        }
    }

    @Synchronized fun finish(reason: String) {
        if (finished) return
        finished = true
        try {
            writeFailure?.let { throw it }
            val end = oneLine(reason.take(2048))
            journal.writeByte(END)
            journal.writeUTF(end)
            journal.flush()
            journalFile.fd.sync()
            text.finish(end)
            frames.delete()
        } finally {
            try { text.close() }
            finally { try { journal.close() } finally { synchronized(active) { active.remove(file) } } }
        }
    }

    companion object {
        fun create(context: Context, deviceId: String) = createIn(context.filesDir, deviceId)

        internal fun createIn(root: File, deviceId: String): BootDiagnosticFile = synchronized(active) {
            val directory = File(root, LOGS).apply { mkdirs() }
            val privateDir = File(root, STATE).apply { mkdirs() }
            val now = System.currentTimeMillis()
            val name = "epass-boot-" + stamp(now, "yyyyMMdd-HHmmss-SSS") + "-" + UUID.randomUUID()
            val file = File(directory, "$name.txt").canonicalFile
            val frames = File(privateDir, "$name.frames")
            val raw = FileOutputStream(frames)
            val journal = DataOutputStream(BufferedOutputStream(raw))
            try {
                val device = oneLine(deviceId.take(512))
                journal.writeInt(MAGIC)
                journal.writeLong(now)
                journal.writeUTF(device)
                journal.flush()
                raw.fd.sync()
                val text = DiagnosticText(file, privateDir, name, now, device)
                BootDiagnosticFile(file, frames, raw, journal, text).also { active.add(file) }
            } catch (e: Exception) {
                journal.close()
                throw e
            }
        }

        fun latest(context: Context): File? = latestIn(context.filesDir)

        internal fun latestIn(root: File): File? = synchronized(active) {
            val directory = File(root, LOGS)
            val privateDir = File(root, STATE)
            val newest = directory.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("epass-boot-") && it.extension == "txt" }
                .maxByOrNull { it.name }?.canonicalFile ?: return@synchronized null
            val frames = File(privateDir, newest.nameWithoutExtension + ".frames")
            if (newest !in active && frames.isFile) {
                // 上次可能在冲刷半行或写结束标记时退出，重新生成整个文件可避免重复尾行。
                val staging = File(privateDir, newest.name + ".recovering")
                try {
                    restore(frames, staging, newest)
                    Files.move(staging.toPath(), newest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    frames.delete()
                } catch (e: IOException) {
                    java.util.logging.Logger.getLogger("BootDiagnostic").log(java.util.logging.Level.WARNING,
                        "暂时无法恢复诊断记录，保留已写入的文本及原始分帧", e)
                } finally { staging.delete() }
            }
            newest
        }

        private fun restore(frames: File, staging: File, newest: File) {
            DataInputStream(frames.inputStream().buffered()).use { input ->
                if (input.readInt() != MAGIC) throw StreamCorruptedException("无法识别诊断记录")
                val started = input.readLong()
                val device = input.readUTF()
                DiagnosticText(staging, frames.parentFile!!, newest.nameWithoutExtension, started, device).use { text ->
                    val buffer = ByteArray(8192)
                    var reason = "上次采集中断，已恢复收到的数据"
                    try {
                        while (true) {
                            val source = input.readUnsignedByte()
                            if (source == END) { reason = input.readUTF(); break }
                            if (source == RESET_REQUEST) {
                                text.resetRequested(input.readLong())
                                continue
                            }
                            if (source != UART && source != BMC) throw StreamCorruptedException("诊断记录来源无效")
                            var remaining = input.readInt()
                            if (remaining < 0) throw StreamCorruptedException("诊断记录长度无效")
                            while (remaining > 0) {
                                val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                                if (read < 0) throw EOFException()
                                text.append(source, buffer, read)
                                remaining -= read
                            }
                        }
                    } catch (_: EOFException) { /* 掉电可能留下半包，已读字节仍可恢复。 */ }
                    text.finish(reason)
                }
            }
        }
    }
}

private class DiagnosticText(file: File, privateDir: File, sessionName: String, started: Long, device: String) : Closeable {
    private val output = FileOutputStream(file)
    private val writer = output.bufferedWriter(Charsets.UTF_8)
    private val lines = arrayOf(SourceLine("UART", File(privateDir, "$sessionName.uart.tail")),
        SourceLine("BMC", File(privateDir, "$sessionName.bmc.tail")))
    private var arrival = 0L

    init {
        writer.write("ePass Next 启动诊断\n设备 $device\n开始 ${stamp(started, "yyyy-MM-dd HH:mm:ss.SSS Z")}\n")
        writer.write("来源 [BMC] 管理控制器，[UART] APP 串口\n")
        writer.write("复位请求前收到的内容可能来自设备缓存，包括上次启动日志。\n")
        writer.flush()
    }

    fun append(source: Int, data: ByteArray, size: Int) = lines[source].accept(data, size, arrival++, writer)
    fun flush() = writer.flush()

    fun resetRequested(time: Long) {
        for (line in lines.sortedBy { it.pendingSince }) line.cutAtReset(writer)
        writer.write("[复位请求] ${stamp(time, "yyyy-MM-dd HH:mm:ss.SSS Z")} 手机准备发送 APP 复位命令\n")
        writer.flush()
    }
    fun finish(reason: String) {
        for (line in lines.sortedBy { it.pendingSince }) line.finish(writer)
        writer.write("[会话结束] $reason\n")
        writer.flush()
        output.fd.sync()
    }

    override fun close() {
        try { writer.close() } finally { lines.forEach { it.close() } }
    }
}

private class SourceLine(private val name: String, private val temporary: File) : Closeable {
    private val memory = ByteArrayOutputStream()
    private var disk: OutputStream? = null
    private var afterCR = false
    private var wrappedAtReset = false
    var pendingSince = Long.MAX_VALUE
        private set

    fun accept(bytes: ByteArray, size: Int, arrival: Long, writer: Writer) {
        var pos = 0
        while (pos < size) {
            if (wrappedAtReset) {
                wrappedAtReset = false
                if (bytes[pos] == 13.toByte() || bytes[pos] == 10.toByte()) {
                    afterCR = bytes[pos++] == 13.toByte()
                    continue
                }
            }
            if (afterCR) {
                afterCR = false
                if (bytes[pos] == 10.toByte()) { pos++; continue }
            }
            val start = pos
            while (pos < size && bytes[pos] != 13.toByte() && bytes[pos] != 10.toByte()) pos++
            if (pos > start) {
                if (pendingSince == Long.MAX_VALUE) pendingSince = arrival
                if (disk == null && pos - start > 8192 - memory.size()) {
                    disk = temporary.outputStream().buffered().also { memory.writeTo(it); memory.reset() }
                }
                (disk ?: memory).write(bytes, start, pos - start)
            }
            if (pos < size) {
                afterCR = bytes[pos++] == 13.toByte()
                emit(writer)
            }
        }
    }

    fun finish(writer: Writer) { if (pendingSince != Long.MAX_VALUE) emit(writer) }

    fun cutAtReset(writer: Writer) {
        if (pendingSince == Long.MAX_VALUE) return
        disk?.flush()
        val saved = if (disk == null) memory.toByteArray() else null
        val size = saved?.size?.toLong() ?: temporary.length()
        val suffix = ByteArray(minOf(3L, size).toInt())
        if (saved != null) saved.copyInto(suffix, startIndex = saved.size - suffix.size)
        else RandomAccessFile(temporary, "r").use { it.seek(size - suffix.size); it.readFully(suffix) }

        // 标记可能落在一个 UTF-8 字符中间，留住尚未收齐的字节供后一包解码。
        val lead = suffix.indexOfLast { it.toInt() and 0xc0 != 0x80 }
        val width = if (lead == -1) 0 else when (suffix[lead].toInt() and 255) {
            in 0xc2..0xdf -> 2
            in 0xe0..0xef -> 3
            in 0xf0..0xf4 -> 4
            else -> 0
        }
        val carry = if (lead >= 0 && suffix.size - lead < width) suffix.copyOfRange(lead, suffix.size) else byteArrayOf()
        if (carry.isEmpty()) {
            emit(writer)
            wrappedAtReset = true
            return
        }

        if (saved != null) {
            memory.reset()
            memory.write(saved, 0, saved.size - carry.size)
        } else {
            disk?.close()
            RandomAccessFile(temporary, "rw").use { it.setLength(size - carry.size) }
        }
        val arrival = pendingSince
        if (size > carry.size) emit(writer)
        memory.write(carry)
        pendingSince = arrival
    }

    private fun emit(writer: Writer) {
        writer.write("[$name] ")
        if (disk == null) writer.write(memory.toString("UTF-8"))
        else {
            disk?.close()
            temporary.reader(Charsets.UTF_8).use { it.copyTo(writer) }
        }
        writer.write("\n")
        if (disk != null) close()
        memory.reset()
        pendingSince = Long.MAX_VALUE
    }

    override fun close() {
        disk?.close()
        disk = null
        temporary.delete()
    }
}

fun shareBootDiagnostic(context: Context, file: File) {
    val safe = checkedDiagnosticFile(context.filesDir, file)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", safe)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(safe.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "分享启动诊断").apply {
        if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    })
}

internal fun checkedDiagnosticFile(root: File, file: File): File = file.canonicalFile.also {
    require(it.isFile && it.parentFile == File(root, LOGS).canonicalFile &&
        it.name.startsWith("epass-boot-") && it.extension == "txt") { "无法分享该诊断文件" }
}
