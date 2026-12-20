package cc.iccmc.epassnext.wireless

import cc.iccmc.epassnext.manager.repository.DeviceNameIndex
import cc.iccmc.epassnext.manager.repository.deviceNameError
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal const val MAX_DEVICE_FILE_BYTES = 0xffff_ffffL

internal fun devicePathError(value: String): String? {
    if (value == "/") return null
    if (!value.startsWith('/')) return "请输入有效的绝对路径"
    if (value.encodeToByteArray().size > WirelessFiles.MAX_PATH_BYTES) return "设备路径过长"
    for (name in value.drop(1).split('/')) {
        if (name.isEmpty()) return "路径不能包含空名称"
        deviceNameError(name)?.let { return it }
    }
    return null
}

internal fun validDevicePath(value: String) = devicePathError(value) == null

internal fun deviceChildPath(parent: String, name: String) = parent.trimEnd('/') + "/" + name

internal fun folderNameError(parent: String, name: String): String? =
    if (name.isBlank()) "请输入文件夹名称"
    else deviceNameError(name) ?: devicePathError(deviceChildPath(parent, name))

internal fun uploadPathError(path: String): String? {
    if (path.endsWith('/')) return "请输入完整的目标文件名"
    devicePathError(path)?.let { return it }
    if (!WirelessFiles.fitsAtomicPath(path))
        return "上传路径过长，目标路径和临时路径合计不能超过 ${WirelessFiles.MAX_PATH_BYTES} 字节"
    return null
}

// Use the real listing, not the UI's partially loaded pages. On VFAT, stat also
// resolves generated short names that never appear in readdir.
private fun WirelessFiles.hasEntry(parent: String, name: String, writing: Boolean, onPage: () -> Unit): Boolean {
    val candidate = if (writing) DeviceNameIndex().apply { add(name) } else null
    var cursor = 0L
    var conflict: String? = null
    do {
        val page = listPage(parent, cursor)
        onPage()
        for (other in page.names) {
            if (other == name) return true
            if (conflict == null && candidate?.conflict(other) != null) conflict = other
        }
        cursor = page.next ?: break
    } while (true)
    check(conflict == null) { "「$name」与已有的「$conflict」大小写或短文件名冲突，请使用原名或换一个名称" }
    return false
}

/** Returns true only for an exact, replaceable regular file. */
internal fun WirelessFiles.checkDeviceTarget(path: String, folder: Boolean = false): Boolean =
    checkDeviceTarget(path, folder) {}

private fun WirelessFiles.checkDeviceTarget(path: String, folder: Boolean, onPage: () -> Unit): Boolean {
    val invalid = if (folder) devicePathError(path) else uploadPathError(path)
    require(invalid == null && path != "/") { invalid ?: "请选择目标名称" }
    var parent = "/"
    for (part in path.drop(1).split('/').dropLast(1)) {
        check(hasEntry(parent, part, writing = false, onPage)) { "找不到目录「$part」，请按列表中的完整名称填写" }
        parent = deviceChildPath(parent, part)
        check(stat(parent).directory) { "「$parent」不是目录" }
    }
    val name = path.substringAfterLast('/')
    val exact = hasEntry(parent, name, writing = true, onPage)
    val entry = try {
        stat(path)
    } catch (e: WirelessFiles.FileError) {
        if (e.errno != 2L) throw e
        check(!exact) { "目录内容已变化，请刷新后重试" }
        return false
    }
    check(exact) { "「$name」指向已有条目的别名，请使用列表中的完整名称" }
    check(!folder) { "已存在同名文件或文件夹，请换个名称" }
    check(entry.regular) { "目标是目录、链接或特殊文件，无法覆盖" }
    return true
}

internal fun WirelessFiles.createDeviceFolder(path: String) {
    checkDeviceTarget(path, folder = true)
    mkdir(path)
}

internal fun WirelessFiles.recheckUploadTarget(
    path: String, replacing: Boolean, temporary: String, clock: TimeSource = TimeSource.Monotonic,
) {
    // epnfiles expires an idle upload after 120 s. Only stat our own staged file
    // if scanning a large directory takes long enough to need a refresh.
    var touched = clock.markNow()
    val exists = checkDeviceTarget(path, folder = false) {
        if (touched.elapsedNow() >= 60.seconds) {
            check(stat(temporary).regular) { "上传临时文件已失效，请重新上传" }
            touched = clock.markNow()
        }
    }
    check(exists == replacing) { "上传期间目标已变化，请刷新后重试" }
}

internal fun WirelessFiles.uploadDeviceFile(
    path: String, size: Long, replacing: Boolean,
    source: (Long, Int) -> ByteArray, progress: (Long, Long) -> Unit,
) {
    uploadPathError(path)?.let { throw IllegalArgumentException(it) }
    require(size in 0..MAX_DEVICE_FILE_BYTES) { "单个文件不能超过 4 GiB 减 1 字节" }
    writeAtomicFrom(path, size, source, beforeRename = {
        recheckUploadTarget(path, replacing, it)
    }, progress = progress)
}
