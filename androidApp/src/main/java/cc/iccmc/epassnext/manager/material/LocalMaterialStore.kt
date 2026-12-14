package cc.iccmc.epassnext.manager.material

import android.content.Context
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.repository.safeName
import java.io.File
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

    fun getIconFile(info: MaterialInfo): File? {
        val dir = File(root, info.uuid)
        if (!dir.exists()) return null

        info.iconRelativePath?.let { iconPath ->
            val iconFile = File(dir, iconPath)
            val basePath = dir.canonicalPath
            val iconFilePath = iconFile.canonicalPath
            if (iconFilePath.startsWith("$basePath${File.separator}") && iconFile.isFile) {
                return iconFile
            }
        }

        // Look for icon.png or icon.jpg as fallback
        val iconPng = File(dir, "icon.png")
        if (iconPng.exists()) return iconPng
        val iconJpg = File(dir, "icon.jpg")
        if (iconJpg.exists()) return iconJpg
        return null
    }

    fun materialDir(uuid: String): File = File(root, uuid)

    fun delete(uuid: String) {
        File(root, uuid).deleteRecursively()
    }
}
