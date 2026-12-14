package cc.iccmc.epassnext.wireless

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

internal data class SavedBadge(val name: String, val image: ByteArray)

internal fun blankBadge() = presetBadge(0).apply { fill(0, 8) }

internal class BadgeLibrary(encoded: String?, sketch: String?, private val write: (String) -> Unit) {
    var badges by mutableStateOf(emptyList<SavedBadge>())
        private set
    var readable = true
        private set

    init {
        fun decode(name: String, data: String): SavedBadge {
            val image = Base64.getDecoder().decode(data)
            require(name.isNotBlank() && image.size == 264)
            return SavedBadge(name, image)
        }
        try {
            badges = when {
                encoded != null -> {
                    val list = JSONArray(encoded)
                    List(list.length()) { i ->
                        val item = list.getJSONObject(i)
                        decode(item.getString("name"), item.getString("image"))
                    }
                }
                sketch != null -> listOf(decode("画稿 01", sketch))
                else -> emptyList()
            }
        } catch (_: Exception) {
            // 读取失败时保留原始数据，不能用空列表覆盖它。
            readable = false
        }
    }

    fun find(icon: ByteArray): SavedBadge? {
        val image = expandBadge(icon)
        return badges.firstOrNull { it.image.contentEquals(image) }
    }

    fun nextName(prefix: String): String {
        var n = 1
        while (true) {
            val name = "$prefix ${n++.toString().padStart(2, '0')}"
            if (badges.none { it.name == name }) return name
        }
    }

    private fun save(next: List<SavedBadge>) {
        check(readable)
        val data = JSONArray()
        next.forEach { badge ->
            data.put(JSONObject().put("name", badge.name)
                .put("image", Base64.getEncoder().encodeToString(badge.image)))
        }
        write(data.toString())
        badges = next
    }

    fun add(name: String, icon: ByteArray) {
        val label = name.trim()
        require(label.isNotEmpty() && badges.none { it.name == label } && find(icon) == null)
        save(badges + SavedBadge(label, expandBadge(icon).copyOf()))
    }

    fun rename(index: Int, name: String) {
        val label = name.trim()
        require(label.isNotEmpty() && badges.indices.none { it != index && badges[it].name == label })
        save(badges.toMutableList().apply { this[index] = get(index).copy(name = label) })
    }

    fun move(from: Int, to: Int) {
        require(to in badges.indices)
        save(badges.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun delete(index: Int) = save(badges.toMutableList().apply { removeAt(index) })
}

@Composable
internal fun rememberBadgeLibrary(): BadgeLibrary {
    val context = LocalContext.current
    return remember(context) {
        val prefs = context.getSharedPreferences("streetpass", 0)
        BadgeLibrary(prefs.getString("library", null), prefs.getString("badge", null)) {
            prefs.edit().putString("library", it).remove("badge").apply()
        }
    }
}
