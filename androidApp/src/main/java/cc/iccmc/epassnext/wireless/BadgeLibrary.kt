package cc.iccmc.epassnext.wireless

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.util.Base64
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class SavedBadge(val name: String, val image: ByteArray, val id: String = UUID.randomUUID().toString())

internal fun blankBadge() = presetBadge(0).apply { fill(0, 8) }

// All manager windows share one process and one SharedPreferences key.
private val badgeLock = Any()

internal class BadgeLibrary(
    private val read: () -> String?,
    private val sketch: () -> String? = { null },
    private val write: (String) -> Unit,
) {
    var badges by mutableStateOf(emptyList<SavedBadge>())
        private set
    var readable by mutableStateOf(true)
        private set
    private var loaded: String? = null

    init { refresh() }

    private fun decode(name: String, data: String, id: String? = null): SavedBadge {
        val image = Base64.getDecoder().decode(data)
        require(name.isNotBlank() && image.size == 264)
        // Legacy libraries already require unique images. Both windows must derive the same ID.
        return SavedBadge(name, image, id ?: UUID.nameUUIDFromBytes(image).toString())
    }

    fun refresh() = synchronized(badgeLock) {
        try {
            val encoded = read()
            if (readable && encoded != null && encoded == loaded) return@synchronized
            val next = if (encoded == null) {
                listOfNotNull(sketch()?.let { decode("画稿 01", it) })
            } else {
                val list = JSONArray(encoded)
                List(list.length()) { i ->
                    val item = list.getJSONObject(i)
                    val id = if (item.has("id")) item.getString("id").also { require(it.isNotBlank()) } else null
                    decode(item.getString("name"), item.getString("image"), id)
                }
            }
            require(next.distinctBy { it.id }.size == next.size)
            badges = next
            loaded = encoded
            readable = true
        } catch (_: Exception) {
            // 读取失败时保留原始数据，不能用空列表覆盖它。
            badges = emptyList()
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

    private fun edit(change: (MutableList<SavedBadge>) -> Boolean): Boolean = synchronized(badgeLock) {
        refresh()
        if (!readable) return false
        val next = badges.toMutableList()
        if (!change(next)) return false
        val data = JSONArray()
        next.forEach { badge ->
            data.put(JSONObject().put("id", badge.id).put("name", badge.name)
                .put("image", Base64.getEncoder().encodeToString(badge.image)))
        }
        val encoded = data.toString()
        write(encoded)
        loaded = encoded
        badges = next
        true
    }

    fun add(name: String, icon: ByteArray) = edit { next ->
        val label = name.trim()
        if (label.isEmpty() || next.any { it.name == label } || find(icon) != null) return@edit false
        next.add(SavedBadge(label, expandBadge(icon).copyOf()))
    }

    // A rename changes the expected version of the item. New or reordered siblings can be merged.
    private fun List<SavedBadge>.indexOfUnchanged(target: SavedBadge) =
        indexOfFirst { it.id == target.id && it.name == target.name }

    fun rename(target: SavedBadge, name: String) = edit { next ->
        val label = name.trim()
        val index = next.indexOfUnchanged(target)
        if (index < 0 || label.isEmpty() || next.any { it.id != target.id && it.name == label }) return@edit false
        next[index] = next[index].copy(name = label)
        true
    }

    fun move(target: SavedBadge, step: Int): Boolean {
        require(step == -1 || step == 1)
        val from = badges.indexOfUnchanged(target)
        if (from < 0) return false
        val neighbor = badges.getOrNull(from + step) ?: return false
        return edit { next ->
            val index = next.indexOfUnchanged(target)
            if (index < 0 || next.getOrNull(index + step)?.id != neighbor.id) return@edit false
            next.add(index + step, next.removeAt(index))
            true
        }
    }

    fun delete(target: SavedBadge) = edit { next ->
        val index = next.indexOfUnchanged(target)
        if (index < 0) return@edit false
        next.removeAt(index)
        true
    }
}

@Composable
internal fun rememberBadgeLibrary(): BadgeLibrary {
    val context = LocalContext.current
    val library = remember(context) {
        val prefs = context.getSharedPreferences("streetpass", 0)
        BadgeLibrary({ prefs.getString("library", null) }, { prefs.getString("badge", null) }) {
            prefs.edit().putString("library", it).remove("badge").apply()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { library.refresh() }
    return library
}
