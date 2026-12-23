package cc.iccmc.epassnext.manager.material

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

object MaterialZipShare {
    private const val SHARE_CACHE_DIR = "share"

    internal fun exportShare(directory: File, name: String, export: (File) -> Unit): File {
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
        val share = java.nio.file.Files.createTempDirectory(directory.toPath(), "zip-").toFile()
        return try {
            File(share, name).also(export)
        } catch (e: Exception) {
            share.deleteRecursively()
            throw e
        }
    }

    fun createShareIntent(context: Context, uuid: String, zipBaseName: String, onEntry: (String) -> Unit = {}): Intent {
        val safeName = zipBaseName
            .trim()
            .ifBlank { uuid }
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val zipFileName = if (safeName.endsWith(".zip", ignoreCase = true)) safeName else "$safeName.zip"

        val zipFile = exportShare(File(context.cacheDir, SHARE_CACHE_DIR), zipFileName) {
            ZipExport.exportToFile(context, uuid, it, onEntry)
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            zipFile
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
