package cc.iccmc.epassnext.manager.material

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

object MaterialZipShare {
    private const val SHARE_CACHE_DIR = "share"

    fun createShareIntent(context: Context, uuid: String, zipBaseName: String, onEntry: (String) -> Unit = {}): Intent {
        val safeName = zipBaseName
            .trim()
            .ifBlank { uuid }
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val zipFileName = if (safeName.endsWith(".zip", ignoreCase = true)) safeName else "$safeName.zip"

        val shareDir = File(context.cacheDir, SHARE_CACHE_DIR).apply { mkdirs() }
        val zipFile = File(shareDir, zipFileName)
        ZipExport.exportToFile(context, uuid, zipFile, onEntry)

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
