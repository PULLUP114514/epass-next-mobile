package cc.iccmc.epassnext.manager.material

import cc.iccmc.epassnext.manager.model.OverlayConfig
import cc.iccmc.epassnext.manager.model.OverlayType
import org.json.JSONObject

internal fun OverlayConfig.Profile.toOverlayJson(files: Map<String, String>): JSONObject {
    require(appearTimeMs in 1..Int.MAX_VALUE / 1000L) { "通行证出现时间超出范围" }
    val options = JSONObject().put("appear_time", appearTimeMs * 1000L)
    if (!fullImage) {
        type.fields.keys.forEach { key ->
            text[key]?.trim()?.takeIf { it.isNotEmpty() }?.let { options.put(key, it) }
        }
        options.put("color", "#%06X".format(color and 0xFFFFFFL))
        if (type == OverlayType.Endfield) options.put("opaque_panel", opaquePanel)
        if (type.labels.isNotEmpty()) {
            require(rating in 0..5) { "星级应为 0 到 5" }
            options.put("rating", rating)
        }
    }
    imageKeys.forEach { key -> options.put(key, files.getValue(key)) }
    return JSONObject().put("type", type.token).put("options", options)
}
