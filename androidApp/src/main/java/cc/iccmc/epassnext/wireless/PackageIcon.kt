package cc.iccmc.epassnext.wireless

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cc.iccmc.epassnext.manager.repository.safeName
import cc.iccmc.epassnext.manager.repository.safeRelativePath
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private val iconReads = Semaphore(2)
private const val LIMIT = 65536

internal fun deviceIconPath(hash: String): String {
    require(hash.matches(Regex("[0-9a-f]{64}")))
    return "/run/epass-packages/icons/$hash"
}

private fun decodeIcon(bytes: ByteArray, fromPackage: Boolean = false): Bitmap? {
    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,info)
    val limit = if (fromPackage) 4096 else 128
    require(info.outMimeType in setOf("image/jpeg","image/png") && info.outWidth in 1..limit && info.outHeight in 1..limit)
    info.inJustDecodeBounds = false
    info.inSampleSize = 1
    while (maxOf(info.outWidth,info.outHeight) / info.inSampleSize > 192) info.inSampleSize *= 2
    return BitmapFactory.decodeByteArray(bytes,0,bytes.size,info)
}

internal fun appIconPath(row: JSONObject): String? {
    val base = when (row.optString("source")) {
        "nand" -> "/overlay/packages/app"
        "sd" -> "/sd/.epass/packages/app"
        "rom" -> "/rom/usr/lib/epass/apps"
        "manual-nand" -> "/app"
        "manual-sd" -> "/sd/app"
        "debug" -> "/usr/local/epass-debug/app"
        else -> return null
    }
    val id = row.optString("id")
    val icon = row.optString("icon")
    if (!safeName(id) || !safeRelativePath(icon) || row.optString("path") != "$base/$id") return null
    return "$base/$id/$icon"
}

private suspend fun loadIcon(dir: File, hash: String, connection: PackageConnection?,
                             online: RepoArtifact?): Bitmap? = iconReads.withPermit {
    val path = deviceIconPath(hash)
    dir.mkdirs()
    val file = File(dir,hash)
    if (file.isFile && file.length() in 1L..LIMIT.toLong()) {
        val bytes = file.readBytes()
        if (bytes.sha256() == hash) {
            file.setLastModified(System.currentTimeMillis())
            return@withPermit decodeIcon(bytes)
        }
    }
    val bytes = when {
        online != null -> {
            val png = online.download(dir)
            try { png.readBytes() } finally { png.delete() }
        }
        else -> requireNotNull(connection).readIcon(path, LIMIT)
    }
    require(bytes.size in 1..LIMIT && bytes.sha256() == hash)
    val bitmap = decodeIcon(bytes) ?: return@withPermit null
    val tmp = File.createTempFile("icon-", ".part", dir)
    try {
        tmp.writeBytes(bytes)
        Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
    } finally { tmp.delete() }
    val cached = dir.listFiles { f -> f.name.length == 64 }.orEmpty().sortedBy { it.lastModified() }
    var total = cached.sumOf { it.length() }
    for (old in cached) {
        if (total <= 8L * 1024 * 1024) break
        val length = old.length()
        if (old != file && old.delete()) total -= length
    }
    bitmap
}

@Composable
internal fun PackageIcon(title: String, row: JSONObject? = null, connection: PackageConnection? = null,
                         remote: RepoArtifact? = null, embedded: ByteArray? = null) {
    val dir = File(LocalContext.current.cacheDir,"epass-icons-v1")
    val hash = remote?.hash ?: row?.optString("iconVersion").orEmpty()
    val original = if (hash.isEmpty() && row != null) appIconPath(row) else null
    val bitmap by produceState<Bitmap?>(null, hash, connection, row, remote, embedded) {
        value = null
        if (embedded != null || hash.isNotEmpty() || original != null) {
            value = try { withContext(Dispatchers.IO) {
                if (embedded != null) decodeIcon(embedded, fromPackage = true)
                else if (original != null) iconReads.withPermit { decodeIcon(requireNotNull(connection).readIcon(original, LIMIT)) }
                else loadIcon(dir, hash, connection, remote)
            } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
    }
    Box(Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center) {
        val icon = bitmap
        if (icon == null) Icon(Icons.Outlined.Apps, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        else Image(icon.asImageBitmap(), "$title 图标", Modifier.fillMaxSize())
    }
}
