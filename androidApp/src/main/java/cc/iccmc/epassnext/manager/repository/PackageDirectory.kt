package cc.iccmc.epassnext.manager.repository

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID

internal fun safeName(name: String): Boolean =
    name.isNotBlank() && name !in setOf(".", "..") && name.none { it == '/' || it == '\\' || it == '\u0000' }

internal fun safeRelativePath(path: String) = path.split('/').all(::safeName)

private val packageWrites = Mutex()

internal suspend fun LibraryDevice.installDirectory(
    base: String, storage: String, name: String, replacing: Boolean, populate: suspend (String) -> Unit,
) = packageWrites.withLock {
    require(safeName(name)) { "应用或素材目录名无效" }
    val id = UUID.randomUUID()
    val prefix = if (storage == "sd") "sd/" else ""
    val staging = "${prefix}.epass-import-$id"
    val backup = "${prefix}.epass-previous-$id"
    val destination = "$base/$name"
    mkdir(base, true, storage)
    val alreadyPresent = containsEntry(base, name)
    check(replacing || !alreadyPresent) { "目标目录已存在，请刷新设备列表后重试" }
    try {
        mkdir(staging, false, storage)
        populate(staging)
        currentCoroutineContext().ensureActive()
        // 开始换目录后须完成发布或复原，页面退出不能把旧目录留在备份名下。
        withContext(NonCancellable) {
            try {
                if (alreadyPresent) renameFile(destination, backup, storage)
                renameFile(staging, destination, storage)
            } catch (error: Exception) {
                // 改名成功后的回执也可能丢失，先确认目标缺失才恢复。
                if (alreadyPresent) {
                    val restored = runCatching {
                        if (!containsEntry(base, name)) renameFile(backup, destination, storage)
                    }
                    if (restored.isFailure) {
                        throw IllegalStateException("发布结果待核实。原目录如已移走，保留在 /$backup", error)
                    }
                }
                throw error
            }
            if (alreadyPresent) runCatching { deleteFile(backup, storage) }
        }
    } catch (error: Exception) {
        withContext(NonCancellable) { runCatching { deleteFile(staging, storage) } }
        throw error
    }
}
