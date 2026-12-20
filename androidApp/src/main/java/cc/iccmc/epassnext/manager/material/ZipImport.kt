package cc.iccmc.epassnext.manager.material

import android.content.Context
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.repository.DeviceNameIndex
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

object ZipImport {
    private const val MAX_FILE_SIZE = 200L * 1024 * 1024 // 200 MB

    fun import(context: Context, input: InputStream, expectedUuid: String? = null,
               onEntry: (String) -> Unit = {}): MaterialInfo =
        import(context.filesDir, input, expectedUuid, onEntry)

    internal fun import(filesDir: File, input: InputStream, expectedUuid: String? = null,
                        onEntry: (String) -> Unit = {}): MaterialInfo {
        val tmpDir = File(filesDir, "tmp/import_${UUID.randomUUID()}")
        tmpDir.mkdirs()
        val limit = materialPathLimit(operatorRequestId())
        val longPaths = mutableListOf<String>()
        val paths = MaterialPathIndex()

        try {
            input.use { stream ->
                ZipInputStream(stream).use { zip ->
                    var entry: ZipEntry? = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name.removeSuffix("/")
                        onEntry(entry.name)
                        paths.add(name, entry.isDirectory)
                        if (entry.isDirectory) {
                            val directory = File(tmpDir, name)
                            check(directory.isDirectory || directory.mkdirs()) { "无法创建素材目录" }
                        } else {
                            // 可选的 ZIP 外层目录不上传。等确定素材根目录后再核对可能超长的路径。
                            if (name.encodeToByteArray().size > limit) longPaths.add(name)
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
                                        throw SecurityException("ZIP 中单个文件不能超过 200 MiB：$name")
                                    }
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                        entry = zip.nextEntry
                    }
                }
            }

            onEntry("epconfig.json")
            val packageDir = if (File(tmpDir, "epconfig.json").isFile) tmpDir else {
                tmpDir.listFiles().orEmpty().singleOrNull { it.isDirectory && File(it, "epconfig.json").isFile }
                    ?: throw IllegalArgumentException("zip 中未找到唯一的素材 epconfig.json")
            }
            val prefix = if (packageDir == tmpDir) "" else "${packageDir.name}/"
            for (path in longPaths) {
                if (!path.startsWith(prefix)) continue
                onEntry(path)
                require(path.removePrefix(prefix).encodeToByteArray().size <= limit) {
                    "素材暂存路径过长，相对路径最多 $limit 个 UTF-8 字节：$path"
                }
            }
            onEntry(prefix + "epconfig.json")
            val configFile = File(packageDir, "epconfig.json")
            val config = configFile.readText()
            paths.checkReferences(JSONObject(config), limit, prefix) { path ->
                File(packageDir, path).takeIf { it.isFile }?.length()
            }
            val info = EpConfig.parse(config)

            require(expectedUuid == null || info.uuid == expectedUuid) { "素材包与清单标识不符" }
            requireMaterialId(info.uuid)
            onEntry("materials/${info.uuid}")
            val materials = File(filesDir, "materials")
            val targetDir = File(materials, info.uuid)
            require(!targetDir.exists()) { "素材 ${info.uuid} 已存在" }
            val names = DeviceNameIndex()
            materials.list().orEmpty().forEach { names.add(it) }
            names.conflict(info.uuid)?.let { throw IllegalArgumentException("素材目录「${info.uuid}」与「$it」冲突") }
            materials.mkdirs()
            if (!packageDir.renameTo(targetDir)) {
                throw IllegalStateException("无法保存导入的素材")
            }

            return info
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
