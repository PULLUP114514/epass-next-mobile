package cc.iccmc.epassnext.manager.material

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

internal data class CatalogIcon(val category: String, val name: String, val file: String, val keywords: List<String>) {
    private val search = (listOf(category, name, file) + keywords).joinToString(" ").lowercase()

    fun matches(type: String, terms: List<String>) =
        (type.isEmpty() || type == category) && terms.all(search::contains)
}

internal object IconCatalog {
    private const val BASE = "https://epmanifest.iccmc.cc/eprv/opinfo-icons/"
    private val filename = Regex("""[a-zA-Z0-9_-]+\.png""")
    private val downloads = Dispatchers.IO.limitedParallelism(4)

    fun parse(json: String): List<CatalogIcon> {
        val entries = JSONArray(json)
        val files = mutableSetOf<String>()
        return (0 until entries.length()).map { i ->
            val item = entries.getJSONObject(i)
            val name = item.get("name") as String
            val type = item.get("category") as String
            val file = item.get("file") as String
            require(name.isNotBlank() && type.isNotBlank() && filename.matches(file) && files.add(file))
            val keywords = if (item.has("keywords")) item.getJSONArray("keywords") else JSONArray()
            CatalogIcon(type, name, file, List(keywords.length()) { keywords.get(it) as String })
        }
    }

    private fun read(file: String) = OnlineCatalog.read(BASE + file) { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer)
            if (size < 0) break
            check(output.size() + size <= 1024 * 1024)
            output.write(buffer, 0, size)
        }
        output.toByteArray()
    }

    suspend fun load() = withContext(downloads) { parse(read("manifest.json").decodeToString()) }

    suspend fun image(icon: CatalogIcon): Bitmap = withContext(downloads) {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(read(icon.file)))
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            check(info.mimeType == "image/png" && maxOf(info.size.width, info.size.height) <= 1024)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }
}
