package cc.iccmc.epassnext.manager.material

import android.graphics.BitmapFactory
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.model.MaterialStorage
import cc.iccmc.epassnext.manager.model.RemoteMaterialInfo
import cc.iccmc.epassnext.manager.repository.LibraryDevice
import cc.iccmc.epassnext.manager.repository.safeName
import cc.iccmc.epassnext.manager.repository.safeRelativePath
import cc.iccmc.epassnext.operators.OperatorQuery
import org.json.JSONObject
import cc.iccmc.epassnext.wireless.withBleFiles
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal class OperatorLibrary private constructor(
    cacheDir: File,
    private val artifact: suspend (OperatorQuery, String) -> String,
    private val readArtifact: suspend (String, Int) -> ByteArray,
) {
    constructor(device: LibraryDevice, cacheDir: File) : this(cacheDir, device::operatorArtifact, { path, limit ->
        val size = device.stat(path).size
        require(size in 1..limit.toLong()) { "干员服务返回的文件大小无效" }
        device.downloadFileBytes(path).also { check(it.size.toLong() == size) { "干员文件未完整接收" } }
    })
    constructor(peer: JSONObject, cacheDir: File) : this(cacheDir,
        { query, path -> withBleFiles(peer) { it.operatorArtifact(query, path) } },
        { path, limit -> withBleFiles(peer) { it.readFile(path, limit) } })
    private val cache = File(cacheDir, "operator-thumbnails-v1")

    suspend fun catalog(): List<RemoteMaterialInfo> {
        val path = artifact(OperatorQuery.Catalog, "/")
        val digest = CATALOG.matchEntire(path)?.groupValues?.get(1) ?: error("干员服务返回了无效的目录路径")
        val bytes = readArtifact(path, 4 * 1024 * 1024)
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(actual == digest) { "干员目录内容校验失败" }
        val json = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
        val items = json.getJSONArray("items")
        val seen = mutableSetOf<String>()
        return List(items.length()) { i ->
            val item = items.getJSONObject(i)
            val storage = requireNotNull(MaterialStorage.fromProtocolName(item.getString("storage"))) { "未知素材盘" }
            val dir = item.getString("dirName")
            val uuid = item.getString("uuid")
            require(safeName(dir) && safeName(uuid) && seen.add("${storage.protocolName}/$dir")) { "干员目录项无效" }
            val icon = if (item.isNull("icon")) null else item.getString("icon")
            val version = if (item.isNull("iconVersion")) null else item.getString("iconVersion")
            require((icon == null || safeRelativePath(icon)) && (version == null || HASH.matches(version)))
            val info = MaterialInfo(uuid, item.optString("name", dir), item.optString("description"),
                item.optString("screen"), icon, installedBytes = item.optLong("bytes", -1L).takeIf { it >= 0 })
            RemoteMaterialInfo(info, storage, dir, iconVersion = version)
        }
    }

    suspend fun thumbnail(item: RemoteMaterialInfo): File? {
        val version = item.iconVersion ?: return null
        cached(version)?.let { return it }
        val path = artifact(OperatorQuery.Thumbnail, "/" + item.storage.materialDirPath(item.dirName))
        check(path == "/run/epass-operators/thumb-v1-$version.jpg") { "设备图标已更新，请刷新素材列表" }
        val bytes = readArtifact(path, 64 * 1024)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        check(bounds.outMimeType == "image/jpeg" && bounds.outWidth in 1..96 && bounds.outHeight in 1..96) { "设备缩略图无效" }
        check(cache.isDirectory || cache.mkdirs() || cache.isDirectory) { "无法创建缩略图缓存" }
        val dest = File(cache, "$version.jpg")
        val temp = File.createTempFile("thumb-", ".part", cache)
        try {
            temp.writeBytes(bytes)
            Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
        val files = cache.listFiles { f -> f.extension == "jpg" }.orEmpty().sortedBy { it.lastModified() }
        var size = files.sumOf { it.length() }
        for (old in files) {
            if (size <= CACHE_LIMIT) break
            val length = old.length()
            if (old != dest && old.delete()) size -= length
        }
        return dest
    }

    private fun cached(version: String): File? = File(cache, "$version.jpg").takeIf { it.isFile && it.length() > 0 }
        ?.also { it.setLastModified(System.currentTimeMillis()) }

    private companion object {
        const val CACHE_LIMIT = 8L * 1024 * 1024
        val HASH = Regex("[0-9a-f]{64}")
        val CATALOG = Regex("/run/epass-operators/catalog-([0-9a-f]{64})\\.json")
    }
}
