package cc.iccmc.epassnext.manager.app

import cc.iccmc.epassnext.manager.model.AppInfo
import cc.iccmc.epassnext.manager.repository.safeRelativePath
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class AppFileBytes(val name: String, val bytes: ByteArray)

data class ExtractedApp(
    val info: AppInfo,
    val files: List<AppFileBytes>
)

object AppZip {
    private const val MAX_FILE_SIZE = 200L * 1024 * 1024 // 200 MB

    fun extract(input: InputStream): ExtractedApp {
        val files = LinkedHashMap<String, ByteArray>()
        var remaining = MAX_FILE_SIZE
        input.use { stream ->
            ZipInputStream(stream).use { zip ->
                var entry: ZipEntry? = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val name = entry.name
                        require(safeRelativePath(name) && name !in files) { "应用包文件名无效或重复" }
                        val bytes = readEntry(zip, remaining)
                        remaining -= bytes.size
                        files[name] = bytes
                    }
                    entry = zip.nextEntry
                }
            }
        }

        val config = if ("appconfig.json" in files) "appconfig.json" else files.keys.singleOrNull {
            it.count { char -> char == '/' } == 1 && it.endsWith("/appconfig.json")
        } ?: throw IllegalArgumentException("应用包需要唯一的 appconfig.json")
        val prefix = config.removeSuffix("appconfig.json")
        val info = AppConfig.parse(files.getValue(config).decodeToString())
        require(prefix + info.executable in files) { "应用包缺少清单指定的可执行文件" }
        return ExtractedApp(
            info = info,
            files = files.filterKeys { it.startsWith(prefix) }.map { AppFileBytes(it.key.removePrefix(prefix), it.value) }
        )
    }

    fun writeZip(files: List<AppFileBytes>, out: OutputStream) {
        ZipOutputStream(out).use { zip ->
            for (f in files) {
                zip.putNextEntry(ZipEntry(f.name))
                zip.write(f.bytes)
                zip.closeEntry()
            }
        }
    }

    private fun readEntry(zip: ZipInputStream, remaining: Long): ByteArray {
        val buffer = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = zip.read(buf)
            if (n <= 0) break
            total += n
            require(total <= remaining) { "应用包展开后超过 200 MiB" }
            buffer.write(buf, 0, n)
        }
        return buffer.toByteArray()
    }

}
