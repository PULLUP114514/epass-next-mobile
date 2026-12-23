package cc.iccmc.epassnext.manager.material

import android.content.Context
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.repository.DeviceNameIndex
import cc.iccmc.epassnext.manager.repository.safeName
import cc.iccmc.epassnext.manager.repository.safeRelativePath
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class LocalMaterialStore internal constructor(
    filesDir: File,
    private val move: (File, File) -> Unit = ::atomicMove,
) {
    constructor(context: Context) : this(context.filesDir)

    private val root = File(filesDir, "materials")
    private val imports = File(filesDir, "operator-imports")

    private fun canRestore(directory: File, uuid: String): Boolean = try {
        // A safe, readable local backup can predate the current upload rules.
        materialPayload(directory, uuid)
        true
    } catch (_: Exception) { false }

    private fun complete(directory: File, uuid: String): Boolean = try {
        materialPayload(directory, uuid).requireUploadable(operatorRequestId())
        true
    } catch (_: Exception) { false }

    // 每次刷新和写入都重试上次未完成的回滚。仅凭目录存在或配置可解析不能丢弃备份。
    private fun recoverDownloads(onlyUuid: String? = null) {
        for (path in imports.listFiles().orEmpty()) {
            when {
                path.name.startsWith("previous-") -> {
                    val uuid = path.name.removePrefix("previous-")
                    if (!safeName(uuid) || (onlyUuid != null && uuid != onlyUuid)) continue
                    val destination = materialDir(uuid)
                    if (destination.exists() && complete(destination, uuid)) {
                        path.deleteRecursively()
                    } else if (canRestore(path, uuid)) {
                        check(root.isDirectory || root.mkdirs())
                        // 占位目录可能含有其它数据。先移开，若恢复再失败，previous 仍能重试。
                        if (destination.exists()) move(destination, File(imports, "conflict-${UUID.randomUUID()}"))
                        move(path, destination)
                    }
                }
                path.name.startsWith("build-") && path !in generating -> path.deleteRecursively()
                path.name.startsWith("incoming-") && receiving == null -> path.deleteRecursively()
            }
        }
    }

    private fun targetForWrite(uuid: String): File {
        require(safeName(uuid)) { "素材标识无效：$uuid" }
        val target = materialDir(uuid)
        check(receiving != target) { "正在接收该素材，请稍后重试" }
        recoverDownloads(onlyUuid = uuid)
        check(!File(imports, "previous-$uuid").exists()) { "上次接收的素材备份尚未恢复：$uuid" }
        return target
    }

    internal suspend fun receive(uuid: String, fill: suspend (File) -> Unit) = importsLock.withLock {
        val destination: File
        val stage: File
        synchronized(directoryLock) {
            destination = targetForWrite(uuid)
            check(root.isDirectory || root.mkdirs())
            check(imports.isDirectory || imports.mkdirs())
            stage = Files.createTempDirectory(imports.toPath(), "incoming-").toFile()
            receiving = destination
        }
        try {
            fill(stage)
            materialPayload(stage, uuid).requireUploadable(operatorRequestId())
            synchronized(directoryLock) {
                val previous = File(imports, "previous-$uuid")
                if (destination.exists()) move(destination, previous)
                try {
                    move(stage, destination)
                } catch (e: Exception) {
                    if (previous.exists()) {
                        try { move(previous, destination) }
                        catch (rollback: Exception) { e.addSuppressed(rollback) }
                    }
                    throw e
                }
                previous.deleteRecursively()
            }
        } finally {
            synchronized(directoryLock) {
                receiving = null
                stage.deleteRecursively()
            }
        }
    }

    internal suspend fun generate(uuid: String, build: suspend (File) -> Unit) = withContext(Dispatchers.IO) {
        val stage = synchronized(directoryLock) {
            check(imports.isDirectory || imports.mkdirs())
            Files.createTempDirectory(imports.toPath(), "build-").toFile().also { generating.add(it) }
        }
        try {
            build(stage)
            currentCoroutineContext().ensureActive()
            importPackage(uuid, stage)
        } finally {
            synchronized(directoryLock) {
                generating.remove(stage)
                stage.deleteRecursively()
            }
        }
    }

    internal fun importPackage(uuid: String, directory: File) = synchronized(directoryLock) {
        val target = targetForWrite(uuid)
        require(!target.exists()) { "素材 $uuid 已存在" }
        val names = DeviceNameIndex()
        root.list().orEmpty().forEach { names.add(it) }
        names.conflict(uuid)?.let { throw IllegalArgumentException("素材目录「$uuid」与「$it」冲突") }
        root.mkdirs()
        check(directory.renameTo(target)) { "无法保存导入的素材" }
    }

    private companion object {
        // 接收任务串行。只在操作本机目录时加锁，下载期间仍可刷新和操作其它素材。
        val generating = mutableSetOf<File>()
        val importsLock = Mutex()
        val directoryLock = Any()
        var receiving: File? = null

        fun atomicMove(from: File, to: File) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
    }

    fun listMaterials(): List<MaterialInfo> = synchronized(directoryLock) {
        recoverDownloads()
        root.listFiles()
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

    fun delete(uuid: String) = synchronized(directoryLock) {
        check(targetForWrite(uuid).deleteRecursively()) { "部分文件未能删除，请检查目录权限" }
    }
}
