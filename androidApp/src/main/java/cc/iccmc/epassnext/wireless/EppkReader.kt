package cc.iccmc.epassnext.wireless

import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

internal data class Eppk(
    val id: String, val pkg: String, val version: String, val compatibility: PackageCompatibility,
    val name: String, val description: String, val uuid: String? = null,
    val sd: Boolean = false, val icon: ByteArray? = null,
) {
    val displayVersion get() = if (uuid == null) version else version.substringBefore("-r")
}

private const val CORRUPT = "软件包不完整或已损坏，请重新获取。"
private const val INVALID = "软件包格式无效，请选择 ePass 的 .eppk 文件。"
private const val CONFIG = "应用配置无效，请检查 appconfig.json。"
private const val MAX_METADATA = 2 shl 20
private const val MAX_ENTRIES = 16384
private const val MAX_CONTENT = 256 shl 20
private class BadPackage(message: String) : IllegalArgumentException(message)

private fun expect(valid: Boolean, reason: String) {
    if (!valid) throw BadPackage(reason)
}

// apk-tools 3 的 adb.h / apk_adb.h 中，值的高四位表示类型，低 28 位是数值或块内偏移。
private class Adb(private val bytes: ByteArray) {
    private val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val Int.offset get() = this and 0x0fffffff

    inner class Obj(value: Int) {
        private val start = value.offset
        val size: Int
        init {
            require(value ushr 28 in 13..14 && start >= 8 && start % 4 == 0)
            val count = buf.getInt(start)
            require(count in 1..(bytes.size - start) / 4 && count <= MAX_ENTRIES + 1)
            size = count - 1
        }

        operator fun get(i: Int) = if (i in 1..size) buf.getInt(start + 4 * i) else 0
        fun obj(i: Int) = Obj(get(i))
        fun array(i: Int) = if (get(i) == 0) null else Obj(get(i))
        fun number(i: Int): Int {
            val v = get(i)
            return when (v ushr 28) {
                0 -> 0.also { require(v == 0) }
                1 -> v.offset
                2 -> buf.getInt(v.offset).also { require(it >= 0) }
                3 -> buf.getLong(v.offset).also { require(it in 0..Int.MAX_VALUE.toLong()) }.toInt()
                else -> error(INVALID)
            }
        }

        private fun blob(i: Int, limit: Int): IntRange {
            val v = get(i)
            val pos = v.offset
            require(pos >= 8)
            val length = when (v ushr 28) {
                8 -> buf.get(pos).toInt() and 255
                9 -> buf.getShort(pos).toInt() and 65535
                10 -> buf.getInt(pos)
                else -> error(INVALID)
            }
            val from = pos + (1 shl ((v ushr 28) - 8))
            require(length in 0..minOf(limit, bytes.size - from))
            return from until from + length
        }

        fun text(i: Int, limit: Int = 256): String {
            if (get(i) == 0) return ""
            val range = blob(i, limit)
            return bytes.decodeToString(range.first, range.last + 1, throwOnInvalidSequence = true)
                .also { require('\u0000' !in it) }
        }

        fun fileHash() = bytes.sliceArray(blob(5, 32)).also { require(it.size == 32) }

        fun verifyPackageId() {
            // mkpkg 对 ID 仍为空的元数据计算 SHA-256，再把前 20 字节写回 ID。
            val id = blob(3, 20)
            val expected = bytes.sliceArray(id)
            require(expected.size == 20)
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(bytes, 0, id.first)
            digest.update(ByteArray(20))
            digest.update(bytes, id.last + 1, bytes.size - id.last - 1)
            require(expected.contentEquals(digest.digest().copyOf(20))) { CORRUPT }
        }
    }

    fun root(): Obj {
        require(buf.get(0).toInt() == 0)
        return Obj(buf.getInt(4))
    }
}

private fun DataInputStream.word() = Integer.reverseBytes(readInt())
private fun DataInputStream.bytes(n: Int) = ByteArray(n).also { readFully(it) }
private fun DataInputStream.padding(size: Int) {
    repeat((-size) and 7) { require(readByte().toInt() == 0) }
}

private fun <T> File.readAdb(block: (DataInputStream) -> T): T = inputStream().buffered().use { raw ->
    raw.mark(8)
    val compressed = when (DataInputStream(raw).readInt()) {
        0x4144422e -> { raw.reset(); false } // ADB.
        0x41444264 -> true // ADBd
        0x41444263 -> { // ADBc
            val algorithm = raw.read()
            expect(algorithm in 0..1 && raw.read() >= 0, "此软件包使用了不支持的压缩格式。")
            algorithm == 1
        }
        else -> throw BadPackage(INVALID)
    }
    val inflater = if (compressed) Inflater(true) else null
    try {
        val stream = if (inflater == null) raw else InflaterInputStream(raw, inflater, 32768)
        val data = DataInputStream(stream)
        val result = block(data)
        require(data.read() == -1 && (inflater == null || inflater.finished() && inflater.remaining == 0)
            && raw.read() == -1) { CORRUPT }
        result
    } finally { inflater?.end() }
}

private val part = Regex("[A-Za-z0-9_.+@ -]+")
private val reserved = Regex("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:[.].*)?")
private fun validPart(value: String) = part.matches(value) && !value.endsWith(' ') && !value.endsWith('.') &&
    !reserved.matches(value)

private data class Entry(val path: String, val dirIndex: Int, val index: Int, val size: Int,
                         val executable: Boolean, val hash: ByteArray)

private fun entries(paths: Adb.Obj, pkg: String): Pair<String, List<Entry>> {
    val files = mutableListOf<Entry>()
    val seen = mutableSetOf<String>()
    var base = ""
    var total = 0L
    for (i in 1..paths.size) {
        val dir = paths.obj(i)
        val path = dir.text(1)
        val children = dir.array(3)
        require(seen.add(path.lowercase()))
        if ('/' !in path) {
            require(path in setOf("", "app", "components") && children == null)
            continue
        }
        val parts = path.split('/')
        val id = parts[1]
        if (base.isEmpty()) {
            require(parts[0] in setOf("app", "components") && parts.size == 2)
            require(id.matches(Regex("[a-z][a-z0-9_-]{0,33}")) && id != "platform" && pkg == "epass-" + id.replace('_','-'))
            base = path
        }
        require((path == base || path.startsWith("$base/")) && path.length <= base.length + 193 &&
            parts.drop(2).all(::validPart) && path.substringBeforeLast('/').lowercase() in seen)
        if (children == null) continue
        require(children.size <= MAX_ENTRIES - files.size)
        for (j in 1..children.size) {
            val file = children.obj(j)
            val name = file.text(1)
            val full = "$path/$name"
            require(file[6] == 0 && validPart(name) && full.length <= base.length + 193 && seen.add(full.lowercase()))
            val size = file.number(3)
            total += size
            expect(total <= MAX_CONTENT, "软件包展开后过大。")
            files.add(Entry(full.substring(base.length + 1), i, j, size,
                file.obj(2).number(1) and 0x49 != 0, file.fileHash()))
        }
    }
    require(files.isNotEmpty() && seen.all { '/' in it || it.isEmpty() || it == base.substringBefore('/') })
    return base to files
}

private fun parseConfig(raw: ByteArray, header: Eppk, files: List<Entry>): Pair<Eppk, String> {
    val cfg = try {
        val input = org.json.JSONTokener(raw.decodeToString(throwOnInvalidSequence = true))
        (input.nextValue() as JSONObject).also { require(input.nextClean() == '\u0000') }
    } catch (_: StackOverflowError) { error(CONFIG) }
    fun text(key: String) = if (cfg.has(key)) (cfg.get(key) as String).also { require('\u0000' !in it) } else ""
    require(cfg.get("version") == 2)
    val version = cfg.get("app_ver")
    require((version is Int || version is Long || version is String) &&
        version.toString().length <= 31 && header.version.substringBefore("-r") == version.toString())
    val type = text("type")
    require(type in setOf("fg", "fg_ext", "bg"))
    val uuid = text("uuid").lowercase()
    require(UUID.fromString(uuid).toString() == uuid)
    header.compatibility.checkConfig(cfg)
    if (cfg.has("extensions")) {
        val values = cfg.getJSONArray("extensions")
        for (i in 0 until values.length()) require((values.get(i) as String).isNotEmpty())
    }
    val exe = cfg.optJSONObject("executable")?.get("file") ?: text("executable")
    require(exe is String && '/' !in exe && files.any { it.path == exe && it.executable && it.size > 0 })
    val icon = text("icon")
    require(icon.isEmpty() || files.any { it.path == icon })
    return header.copy(name = text("name").ifEmpty { header.id },
        description = text("description").ifEmpty { "(无描述)" }, uuid = uuid, sd = type != "bg") to icon
}

private fun DataInputStream.verifyContent(files: List<Entry>, header: Eppk, app: Boolean,
                                          knownIcon: String = ""): Pair<Eppk, String> {
    var result = header
    var iconPath = knownIcon
    var icon: ByteArray? = null
    val buffer = ByteArray(65536)
    val digest = MessageDigest.getInstance("SHA-256")
    var first = true
    for (entry in files) {
        if (entry.size > 0) {
            var block = word()
            if (first) {
                // 可跳过 apk 的签名块。ePass 只核对内容完整性。
                var signatures = 0
                while (block ushr 30 == 1) {
                    val size = block and 0x3fffffff
                    require(++signatures <= 16 && size in 4..2052)
                    bytes(size - 4)
                    padding(size)
                    block = word()
                }
                first = false
            }
            require(block ushr 30 == 2 && block and 0x3fffffff == entry.size + 12 &&
                word() == entry.dirIndex && word() == entry.index)
        }
        val config = app && entry.path == "appconfig.json"
        if (config) expect(entry.size in 1..(1 shl 20), CONFIG)
        val capture = if (config || entry.path == iconPath && entry.size in 1..(2 shl 20))
            ByteArray(entry.size) else null
        var pos = 0
        while (pos < entry.size) {
            val n = minOf(entry.size - pos, buffer.size)
            readFully(buffer, 0, n)
            digest.update(buffer, 0, n)
            capture?.let { buffer.copyInto(it, pos, 0, n) }
            pos += n
        }
        require(entry.hash.contentEquals(digest.digest())) { CORRUPT }
        if (entry.size > 0) padding(entry.size + 12)
        if (config) {
            val parsed = try { parseConfig(requireNotNull(capture), header, files) }
                catch (_: Exception) { throw BadPackage(CONFIG) }
            result = parsed.first
            iconPath = parsed.second.takeIf { path -> files.any { it.path == path && it.size in 1..(2 shl 20) } }.orEmpty()
        }
        if (entry.path == iconPath) icon = capture
    }
    expect(!app || result.uuid != null, CONFIG)
    return result.copy(icon = icon) to iconPath
}

private fun File.readPackage(knownIcon: String): Eppk {
    val (info, iconPath) = readAdb { stream ->
        expect(stream.bytes(8).decodeToString() == "ADB.pckg", INVALID)
        val size = stream.word()
        require(size in 12..MAX_METADATA)
        val root = Adb(stream.bytes(size - 4)).root()
        stream.padding(size)
        val header = root.obj(1)
        header.verifyPackageId()
        expect(root[3] == 0 && root[4] == 0 && (16..18).all { header[it] == 0 }, INVALID)
        val deps = requireNotNull(header.array(15))
        require(deps.size in 1..256)
        val abis = apkAbis((1..deps.size).map { i ->
            val dep = deps.obj(i)
            require(dep.text(1) == "epass-abi")
            val value = dep.text(2)
            require(value == value.toInt().toString())
            dep.number(3) to value.toInt()
        })
        val pkg = header.text(1)
        val version = header.text(2, 64)
        require(version.matches(Regex("[0-9]+(?:[.][0-9]+)*-r[0-9]+")))
        val (base, files) = entries(requireNotNull(root.array(2)), pkg)
        val id = base.substringAfter('/')
        val tags = header.array(21) ?: throw BadPackage("软件包未声明支持的平台。")
        val platforms = mutableSetOf<String>()
        for (i in 1..tags.size) {
            val tag = tags.text(i)
            expect(tag.startsWith("epass-platform-") && platforms.add(tag.removePrefix("epass-platform-")), INVALID)
        }
        val support = PackageCompatibility(platforms, header.text(5), abis)
        val item = Eppk(id, pkg, version, support, id, header.text(4, 256 shl 10))
        stream.verifyContent(files, item, base.startsWith("app/"), knownIcon)
    }
    // 图标可能排在 appconfig.json 前面，只有这时才需要重新走一遍数据流。
    return if (knownIcon.isEmpty() && iconPath.isNotEmpty() && info.icon == null)
        readPackage(iconPath) else info
}

internal fun readEppk(file: File): Eppk {
    require(file.length() in 1..(256L shl 20)) { "软件包为空或超过 256 MiB。" }
    return try { file.readPackage("") }
    catch (e: BadPackage) { throw e }
    catch (e: Exception) { throw IllegalArgumentException(CORRUPT, e) }
}
