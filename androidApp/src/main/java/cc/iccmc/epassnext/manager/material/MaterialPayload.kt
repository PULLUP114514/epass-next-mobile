package cc.iccmc.epassnext.manager.material

import cc.iccmc.epassnext.manager.repository.safeRelativePath
import cc.iccmc.epassnext.manager.repository.safeName
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

internal data class MaterialPayloadFile(val file: File, val path: String, val bytes: Long, val modified: FileTime, val key: Any?)

internal data class MaterialPayload(val uuid: String, val files: List<MaterialPayloadFile>) {
    val bytes = files.fold(0L) { n, f -> Math.addExact(n, f.bytes) }
    val directories = files.flatMap { entry ->
        val components = entry.path.split('/')
        (1 until components.size).map { components.take(it).joinToString("/") }
    }.distinct().sortedBy { it.count { c -> c == '/' } }

    fun allocation(block: Long): Long {
        require(block > 0)
        val metadataReserve = Math.multiplyExact(block, 1L + directories.size + files.size)
        return files.fold(metadataReserve) { n, f ->
            val blocks = if (f.bytes == 0L) 0 else 1 + (f.bytes - 1) / block
            Math.addExact(n, Math.multiplyExact(block, blocks))
        }
    }

    private val sourceDir = files.single { it.path == "epconfig.json" }.file.parentFile

    fun requireCurrent() {
        check(snapshotEntries(sourceDir) == files) { "本地素材的文件或目录已更改，请重新预检" }
    }

    fun requireCurrent(entry: MaterialPayloadFile) {
        check(inspectEntry(sourceDir, entry.file) == entry) { "本地素材 ${entry.path} 已更改，请重新预检" }
    }
}

internal fun estimatedSpace(payloads: List<MaterialPayload>, block: Long): Long =
    payloads.fold(block) { sum, item -> Math.addExact(sum, item.allocation(block)) }

internal fun LocalMaterialStore.payload(uuid: String): MaterialPayload = materialPayload(materialDir(uuid), uuid)

internal fun materialPayload(directory: File, uuid: String): MaterialPayload {
    require(safeName(uuid)) { "素材标识无效：$uuid" }
    val entries = snapshotEntries(directory)
    val config = entries.singleOrNull { it.path == "epconfig.json" } ?: error("素材缺少 epconfig.json")
    require(EpConfig.parse(config.file.readText()).uuid == uuid) { "本地素材标识与目录不符" }
    return MaterialPayload(uuid, entries)
}

internal fun snapshotEntries(directory: File): List<MaterialPayloadFile> {
    require(directory.isDirectory && !Files.isSymbolicLink(directory.toPath())) { "本地素材目录已移动或不可用" }
    val root = directory.canonicalFile
    return root.walkTopDown().onEnter {
        check(!Files.isSymbolicLink(it.toPath())) { "本地素材包含目录链接" }
        true
    }.onFail { _, e -> throw e }.filterNot { it.isDirectory }.map { inspectEntry(root, it) }.sortedBy { it.path }.toList()
}

private fun inspectEntry(root: File, file: File): MaterialPayloadFile {
    val path = file.relativeTo(root).invariantSeparatorsPath
    require(safeRelativePath(path) && file.canonicalFile == file) { "素材路径无效或已改变：$path" }
    val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    require(attrs.isRegularFile) { "本地素材包含非普通文件：$path" }
    return MaterialPayloadFile(file, path, attrs.size(), attrs.lastModifiedTime(), attrs.fileKey())
}
