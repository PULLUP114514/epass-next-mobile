package cc.iccmc.epassnext.manager.material.pass

import android.content.res.AssetManager
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

internal class C8Asset(
    val width: Int,
    val height: Int,
    val pixels: ByteArray,
)

internal class C8AssetSet(
    val akBar: C8Asset,
    val btmLeftBar: C8Asset,
    val topLeftRect: C8Asset,
    val topLeftRhodes: C8Asset,
    val topRightBar: C8Asset,
    val topRightArrow: C8Asset,
)

internal object C8Assets {
    private const val ASSET_DIR = "material_editor/c8"

    @Volatile
    private var cached: C8AssetSet? = null

    fun fromAssetManager(assets: AssetManager): C8AssetSet {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            fun load(name: String): C8Asset =
                assets.open("$ASSET_DIR/$name").use { raw ->
                    GZIPInputStream(raw).use { gz -> parseC8(gz.readBytes()) }
                }
            return C8AssetSet(
                akBar = load("ak_bar_2x.c8.gz"),
                btmLeftBar = load("btm_left_bar_2x.c8.gz"),
                topLeftRect = load("top_left_rect_2x.c8.gz"),
                topLeftRhodes = load("top_left_rhodes_2x.c8.gz"),
                topRightBar = load("top_right_bar_2x.c8.gz"),
                topRightArrow = load("top_right_arrow_2x.c8.gz"),
            ).also { cached = it }
        }
    }

    fun fromDirectory(dir: File): C8AssetSet {
        fun load(name: String): C8Asset {
            val file = File(dir, name)
            val stream: InputStream = file.inputStream()
            return stream.use { raw ->
                GZIPInputStream(raw).use { gz -> parseC8(gz.readBytes()) }
            }
        }
        return C8AssetSet(
            akBar = load("ak_bar_2x.c8.gz"),
            btmLeftBar = load("btm_left_bar_2x.c8.gz"),
            topLeftRect = load("top_left_rect_2x.c8.gz"),
            topLeftRhodes = load("top_left_rhodes_2x.c8.gz"),
            topRightBar = load("top_right_bar_2x.c8.gz"),
            topRightArrow = load("top_right_arrow_2x.c8.gz"),
        )
    }

    private fun parseC8(bytes: ByteArray): C8Asset {
        require(
            bytes.size >= 8 &&
                (bytes[0].toInt() and 0xFF) == 0x43 &&
                (bytes[1].toInt() and 0xFF) == 0x38 &&
                (bytes[2].toInt() and 0xFF) == 0x41 &&
                (bytes[3].toInt() and 0xFF) == 0x00,
        ) { "无效的 .c8 资源头" }
        val width = (bytes[4].toInt() and 0xFF) or ((bytes[5].toInt() and 0xFF) shl 8)
        val height = (bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8)
        val expected = width * height
        require(bytes.size >= 8 + expected) { "截断的 .c8 资源" }
        return C8Asset(
            width = width,
            height = height,
            pixels = bytes.copyOfRange(8, 8 + expected),
        )
    }
}
