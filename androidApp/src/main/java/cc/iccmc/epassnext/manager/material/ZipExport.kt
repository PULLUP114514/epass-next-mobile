package cc.iccmc.epassnext.manager.material

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ZipExport {
    fun export(context: Context, uuid: String, targetUri: Uri, onEntry: (String) -> Unit = {}) {
        val output = context.contentResolver.openOutputStream(targetUri)
            ?: throw IllegalArgumentException("无法打开输出 URI")
        zipMaterial(context, uuid, output, onEntry)
    }

    fun exportToFile(context: Context, uuid: String, outputFile: File, onEntry: (String) -> Unit = {}) {
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { rawOut ->
            zipMaterial(context, uuid, rawOut, onEntry)
        }
    }

    private fun zipMaterial(context: Context, uuid: String, rawOut: java.io.OutputStream, onEntry: (String) -> Unit) {
        ZipOutputStream(rawOut).use { zip ->
            val payload = LocalMaterialStore(context).payload(uuid)
            for (entry in payload.files) {
                onEntry(entry.path)
                payload.requireCurrent(entry)
                zip.putNextEntry(ZipEntry(entry.path))
                entry.file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            onEntry("")
        }
    }
}
