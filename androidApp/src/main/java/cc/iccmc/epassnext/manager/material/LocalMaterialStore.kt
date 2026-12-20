package cc.iccmc.epassnext.manager.material

import android.content.Context
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.repository.safeName
import cc.iccmc.epassnext.manager.repository.safeRelativePath
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class LocalMaterialStore(context: Context) {
    private val root = File(context.filesDir, "materials")
    private val imports = File(context.filesDir, "operator-imports")

    private fun recoverDownloads() = synchronized(initialized) {
        if (imports in initialized) return@synchronized
        for (path in imports.listFiles().orEmpty()) {
            when {
                path.name.startsWith("previous-") -> {
                    val uuid = path.name.removePrefix("previous-")
                    if (!safeName(uuid)) continue
                    val destination = File(root, uuid)
                    if (destination.exists()) path.deleteRecursively() else move(path, destination)
                }
                path.name.startsWith("incoming-") -> path.deleteRecursively()
            }
        }
        initialized.add(imports)
    }

    internal suspend fun receive(uuid: String, fill: suspend (File) -> Unit) = importsLock.withLock {
        require(safeName(uuid))
        check(root.isDirectory || root.mkdirs())
        check(imports.isDirectory || imports.mkdirs())
        recoverDownloads()
        val destination = File(root, uuid)
        val previous = File(imports, "previous-$uuid")
        if (previous.exists()) {
            if (!destination.exists()) move(previous, destination)
            else check(previous.deleteRecursively()) { "清理上次下载的暂存失败" }
        }
        val stage = Files.createTempDirectory(imports.toPath(), "incoming-").toFile()
        try {
            fill(stage)
            if (destination.exists()) move(destination, previous)
            try { move(stage, destination) } catch (e: Exception) {
                if (previous.exists()) move(previous, destination)
                throw e
            }
            previous.deleteRecursively()
        } finally { stage.deleteRecursively() }
    }

    private fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        val importsLock = Mutex()
        val initialized = mutableSetOf<File>()
    }

    fun listMaterials(): List<MaterialInfo> {
        recoverDownloads()
        if (!root.exists()) return emptyList()
        return root.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir ->
                try {
                    EpConfig.parseWithFiles(dir)
                } catch (_: Exception) {
                    null
                }
            }
            ?: emptyList()
    }

    private fun asset(info: MaterialInfo, path: String): File? {
        if (!safeName(info.uuid) || !safeRelativePath(path)) return null
        val dir = materialDir(info.uuid)
        val file = File(dir, path)
        return try {
            file.takeIf { it.isFile && it.length() > 0 && it.canonicalFile.startsWith(dir.canonicalFile) }
        } catch (_: IOException) { null }
    }

    fun getIconFile(info: MaterialInfo): File? =
        info.iconRelativePath?.let { asset(info, it) } ?: asset(info, "icon.png") ?: asset(info, "icon.jpg")

    fun getLoopFile(info: MaterialInfo): File? = asset(info, info.loopRelativePath ?: "loop.mp4")

    fun materialDir(uuid: String): File = File(root, uuid)

    fun delete(uuid: String) {
        require(safeName(uuid)) { "素材标识无效：$uuid" }
        check(materialDir(uuid).deleteRecursively()) { "部分文件未能删除，请检查目录权限" }
    }
}
