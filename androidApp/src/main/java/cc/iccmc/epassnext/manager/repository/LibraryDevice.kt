package cc.iccmc.epassnext.manager.repository

import cc.iccmc.epassnext.operators.OperatorQuery
import java.io.File

interface LibraryDevice {
    suspend fun packageCommand(json: String): String = error("设备不支持系统软件管理")
    suspend fun operatorArtifact(query: OperatorQuery, path: String): String
    suspend fun operatorCommand(json: String): String = error("此连接不支持干员整包管理")
    suspend fun readPackageFile(path: String, size: Long, sink: (ByteArray) -> Unit): Unit =
        error("此连接不支持整包下载")
    suspend fun listFiles(path: String = "."): List<String>
    suspend fun listDirs(path: String = "."): List<String>
    suspend fun containsEntry(directory: String, name: String): Boolean =
        listDirs(directory).any { it.trimEnd('/') == name }
    suspend fun stat(path: String): RemotePathStat
    suspend fun uploadBytes(
        bytes: ByteArray,
        remotePath: String,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        desireStorage: String? = null,
        permission: String? = null
    )
    suspend fun downloadFileBytes(remotePath: String): ByteArray
    suspend fun uploadStagedFile(file: File, path: String, storage: String, progress: (Long, Long) -> Unit) {
        uploadBytes(file.readBytes(), path, progress, storage)
    }
    suspend fun deleteFile(remotePath: String, desireStorage: String? = null)
    suspend fun renameFile(from: String, to: String, desireStorage: String? = null)
    suspend fun mkdir(path: String, parents: Boolean = false, desireStorage: String? = null)
    suspend fun refreshAssets()
}

data class RemotePathStat(
    val owner: String,
    val perm: String,
    val size: Long,
    val type: String
)
