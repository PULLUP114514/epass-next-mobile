package cc.iccmc.epassnext.manager.material

import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.model.MaterialFile
import org.json.JSONObject
import cc.iccmc.epassnext.manager.repository.safeName
import cc.iccmc.epassnext.manager.repository.safeRelativePath
import java.io.File

object EpConfig {
    const val MAX_VERSION = 3

    fun parse(json: String, folderName: String? = null): MaterialInfo {
        val obj = JSONObject(json)
        val version = (obj.opt("version") as? Number)?.toDouble()
            ?: throw IllegalArgumentException("Missing epconfig version")
        if (version !in 0.0..MAX_VERSION.toDouble() || version % 1.0 != 0.0) throw IllegalArgumentException("Unsupported epconfig version: $version")

        val uuid = obj.optString("uuid", "")
        require(safeName(uuid)) { "素材标识无效" }

        val name = obj.optString("name", folderName ?: uuid)
        val description = obj.optString("description", "(无描述)")
        // v2 起 screen 可选，只声明素材原生分辨率，固件不再据此拒绝
        val screen = obj.optString("screen", "")
        val icon = obj.optString("icon", "").ifBlank { null }
        require(icon == null || safeRelativePath(icon)) { "素材图标路径无效" }

        return MaterialInfo(
            uuid = uuid,
            name = name,
            description = description,
            screen = screen,
            iconRelativePath = icon,
            loopRelativePath = obj.optJSONObject("loop")?.optString("file")?.ifBlank { null },
        )
    }

    fun parseWithFiles(dir: File): MaterialInfo {
        val configFile = File(dir, "epconfig.json")
        val info = parse(configFile.readText(), dir.name)
        val files = dir.walkTopDown()
            .filter { it.isFile }
            .map { MaterialFile(it.relativeTo(dir).invariantSeparatorsPath, it.length()) }
            .toList()
        return info.copy(files = files)
    }
}
