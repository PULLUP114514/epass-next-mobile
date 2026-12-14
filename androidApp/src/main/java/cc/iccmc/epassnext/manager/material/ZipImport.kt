package cc.iccmc.epassnext.manager.material

import android.content.Context
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.repository.safeRelativePath
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

object ZipImport {
    private const val MAX_FILE_SIZE = 200L * 1024 * 1024 // 200 MB

    fun import(context: Context, input: InputStream, expectedUuid: String? = null): MaterialInfo {
        val tmpDir = File(context.filesDir, "tmp/import_${UUID.randomUUID()}")
        tmpDir.mkdirs()

        try {
            input.use { stream ->
                ZipInputStream(stream).use { zip ->
                    var entry: ZipEntry? = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name.trimEnd('/')
                        require(safeRelativePath(name)) { "无效的素材包路径" }
                        if (entry.isDirectory) {
                            val directory = File(tmpDir, name)
                            check(directory.isDirectory || directory.mkdirs()) { "无法创建素材目录" }
                        } else {
                            val outFile = File(tmpDir, name)
                            outFile.parentFile?.mkdirs()
                            require(outFile.createNewFile()) { "素材包包含重复文件：$name" }
                            outFile.outputStream().use { out ->
                                val buf = ByteArray(8192)
                                var total = 0L
                                while (true) {
                                    val n = zip.read(buf)
                                    if (n <= 0) break
                                    total += n
                                    if (total > MAX_FILE_SIZE) {
                                        throw SecurityException("File too large: $name")
                                    }
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                        entry = zip.nextEntry
                    }
                }
            }

            val packageDir = if (File(tmpDir, "epconfig.json").isFile) tmpDir else {
                tmpDir.listFiles().orEmpty().singleOrNull { it.isDirectory && File(it, "epconfig.json").isFile }
                    ?: throw IllegalArgumentException("zip 中未找到唯一的素材 epconfig.json")
            }
            val configFile = File(packageDir, "epconfig.json")
            val info = EpConfig.parse(configFile.readText())

            require(expectedUuid == null || info.uuid == expectedUuid) { "素材包与清单标识不符" }
            val targetDir = File(context.filesDir, "materials/${info.uuid}")
            if (targetDir.exists()) {
                tmpDir.deleteRecursively()
                throw IllegalArgumentException("素材 ${info.uuid} 已存在")
            }
            targetDir.parentFile?.mkdirs()
            if (!packageDir.renameTo(targetDir)) {
                throw IllegalStateException("无法保存导入的素材")
            }

            return info
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
