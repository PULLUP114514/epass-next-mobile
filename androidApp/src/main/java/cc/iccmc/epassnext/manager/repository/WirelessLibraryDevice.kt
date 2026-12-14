package cc.iccmc.epassnext.manager.repository

import cc.iccmc.epassnext.operators.OperatorQuery
import cc.iccmc.epassnext.wireless.ManagementHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

internal class WirelessLibraryDevice(private val http: ManagementHttp, private val selected: () -> Boolean) : LibraryDevice {
    private val files = http.fileService {
        check(selected()) { "管理连接已改变，此传输已停止" }
    }

    private val transferWindow get() = http.transferWindow

    override suspend fun uploadStagedFile(file: File, path: String, storage: String, progress: (Long, Long) -> Unit) =
        withContext(Dispatchers.IO) {
            check(selected()) { "管理设备已改变" }
            val (frame, count) = transferWindow
            RandomAccessFile(file, "r").use { source ->
                files.writeStagedFile(path(path, storage), source.length(), frame, count, { body, limit ->
                    check(selected()) { "管理设备已改变，传输停止" }
                    http.request("POST", "/v1/files/batch", body, limit)
                }, { offset, length ->
                    source.seek(offset)
                    ByteArray(length).also { source.readFully(it) }
                }, progress, verifyReadback = false)
            }
        }

    override suspend fun operatorArtifact(query: OperatorQuery, path: String) = withContext(Dispatchers.IO) {
        files.operatorArtifact(query, path)
    }

    override suspend fun packageCommand(json: String) = withContext(Dispatchers.IO) { files.packageCommand(json) }

    override suspend fun operatorCommand(json: String) = withContext(Dispatchers.IO) { files.operatorCommand(json) }

    override suspend fun readPackageFile(path: String, size: Long, sink: (ByteArray) -> Unit) = withContext(Dispatchers.IO) {
        val (frame, count) = transferWindow
        files.readPackageFile(path(path), size, frame, count, { body, limit ->
            check(selected()) { "管理设备已改变，下载停止" }
            http.request("POST", "/v1/files/batch", body, limit)
        }, sink)
    }

    private fun path(raw: String, storage: String? = null): String {
        val name = raw.removePrefix("/").removeSuffix("/")
        val parts = name.split('/')
        require(parts.all { it.isNotBlank() && it != "." && it != ".." && '\u0000' !in it }) { "无效的设备路径" }
        if (storage != null) require(storage == if (parts.first() == "sd") "sd" else "nand") { "设备路径与存储位置不一致" }
        return "/$name"
    }

    private suspend fun entries(raw: String, dirs: Boolean) = withContext(Dispatchers.IO) {
        val base = path(raw)
        files.list(base).filter {
            val stat = files.stat("$base/$it")
            if (dirs) stat.directory else stat.regular
        }
    }

    override suspend fun listFiles(path: String) = entries(path, false)
    override suspend fun listDirs(path: String) = entries(path, true)
    override suspend fun containsEntry(directory: String, name: String) = withContext(Dispatchers.IO) {
        val base = path(directory)
        if (name !in files.list(base)) return@withContext false
        check(files.isDirectory("$base/$name")) { "目标位置存在同名文件" }
        true
    }
    override suspend fun stat(path: String) = withContext(Dispatchers.IO) {
        val stat = files.stat(path(path))
        RemotePathStat("", (stat.mode and 0xfff).toString(8), stat.size, if (stat.directory) "directory" else "file")
    }

    override suspend fun downloadFileBytes(remotePath: String) = withContext(Dispatchers.IO) {
        files.readFile(path(remotePath), 200 * 1024 * 1024)
    }

    override suspend fun uploadBytes(bytes: ByteArray, remotePath: String, onProgress: (Long, Long) -> Unit,
                                     desireStorage: String?, permission: String?) = withContext(Dispatchers.IO) {
        require(permission == null) { "Wi-Fi 文件服务未提供文件模式设置" }
        files.writeAtomic(path(remotePath, desireStorage), bytes, onProgress)
    }

    override suspend fun mkdir(path: String, parents: Boolean, desireStorage: String?) = withContext(Dispatchers.IO) {
        val full = path(path, desireStorage)
        if (!parents) {
            files.mkdir(full)
        } else {
            var current = ""
            for (part in full.drop(1).split('/')) {
                current += "/$part"
                try {
                    files.mkdir(current)
                } catch (failed: Exception) {
                    if (!runCatching { files.isDirectory(current) }.getOrDefault(false)) throw failed
                }
            }
        }
    }

    override suspend fun renameFile(from: String, to: String, desireStorage: String?) = withContext(Dispatchers.IO) {
        files.rename(path(from, desireStorage), path(to, desireStorage))
    }

    override suspend fun deleteFile(remotePath: String, desireStorage: String?) = withContext(Dispatchers.IO) {
        val target = path(remotePath, desireStorage)
        require(target !in listOf("/sd", "/assets", "/sd/assets", "/dispimg", "/app", "/sd/app")) { "无法删除存储目录" }
        fun removeTree(node: String) {
            if (files.stat(node).directory) files.list(node).forEach { removeTree("$node/$it") }
            files.remove(node)
        }
        removeTree(target)
    }

    override suspend fun refreshAssets() = withContext(Dispatchers.IO) {
        files.refreshAssets()
    }
}
