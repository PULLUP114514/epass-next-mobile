package cc.iccmc.epassnext.manager.material

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

internal data class CatalogItem(
    val uuid: String, val name: String, val description: String, val badges: List<String>,
    val version: Int, val fields: List<String>, val search: String,
    val poster: String, val preview: String, val download: String, val bytes: Long, val sha256: String
)

internal object OnlineCatalog {
    private const val BASE = "https://epmanifest.iccmc.cc/operators/next/"
    const val MANIFEST = BASE + "manifest.json"
    private const val FILES = "https://epassfile.slstudio.top/assets_next/"
    private val hashPattern = Regex("[0-9a-f]{64}")
    private val profile = listOf("operator_name", "operator_code", "staff_text", "aux_text", "english_name",
        "school", "club", "birthday", "cv", "name", "alias", "group", "role", "code", "tag", "detail", "quote")

    fun parse(json: String): List<CatalogItem> {
        val rows = JSONArray(json)
        val seen = mutableSetOf<String>()
        return List(rows.length()) { i ->
            val row = rows.getJSONObject(i)
            val uuid = row.getString("uuid")
            require(UUID.fromString(uuid).toString() == uuid && seen.add(uuid)) { "素材标识无效或重复" }
            val name = row.getString("name")
            val description = row.optString("desc")
            val badges = row.getJSONArray("badges").let { tags -> List(tags.length()) { tags.getString(it) } }
            val overlay = row.optJSONObject("overlay")
            val options = overlay?.optJSONObject("options") ?: JSONObject()
            val fields = profile.map { options.optString(it).trim() }.filter { it.isNotEmpty() }.distinct()
            val search = (listOf(name, description, overlay?.optString("type").orEmpty()) + badges +
                options.keys().asSequence().map { options.optString(it) }).joinToString(" ").lowercase()
            val size = row.getLong("bytes")
            val hash = row.getString("sha256")
            val version = row.getInt("version")
            require(badges.size >= 2 && size in 1..(200L shl 20) && hashPattern.matches(hash) &&
                version in 0..EpConfig.MAX_VERSION) { "素材清单格式错误，请更新管理器或刷新重试" }
            fun media(key: String, ext: String): String {
                val path = row.getString(key)
                require(path == "previews/$uuid.$ext") { "素材预览路径无效" }
                return BASE + path
            }
            val url = row.getString("download_url")
            require(url == "$FILES$uuid.zip") { "素材下载地址无效" }
            CatalogItem(uuid, name, description, badges, version, fields, search,
                media("poster", "jpg"), media("preview", "mp4"), url, size, hash)
        }
    }

    internal inline fun <T> read(url: String, block: (InputStream) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 12_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = false
            check(connection.responseCode == 200) { "下载失败 HTTP ${connection.responseCode}" }
            return connection.inputStream.buffered().use(block)
        } finally {
            connection.disconnect()
        }
    }

    suspend fun load() = withContext(Dispatchers.IO) {
        read(MANIFEST) { parse(it.reader().readText()) }
    }

    fun <T> poster(item: CatalogItem, decode: (InputStream) -> T) = read(item.poster, decode)

    internal fun downloadProgress(count: Long, total: Long): Float =
        (count.toDouble() / total * 0.9).coerceIn(0.0, 0.9).toFloat()

    suspend fun download(item: CatalogItem, target: File, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        read(item.download) { input ->
            target.outputStream().buffered().use { output ->
                val buffer = ByteArray(65536)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    count += n
                    check(count <= item.bytes) { "素材包超出清单大小" }
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                    progress(downloadProgress(count, item.bytes))
                }
            }
        }
        check(count == item.bytes && digest.digest().joinToString("") { "%02x".format(it) } == item.sha256) {
            "素材包校验失败，请刷新后重试"
        }
    }
}
