package cc.iccmc.epassnext.manager.app

import cc.iccmc.epassnext.manager.model.AppInfo
import cc.iccmc.epassnext.manager.model.AppType
import org.json.JSONArray
import org.json.JSONObject
import cc.iccmc.epassnext.manager.repository.safeName
import cc.iccmc.epassnext.manager.repository.safeRelativePath

object AppConfig {
    fun parse(json: String, folderName: String? = null): AppInfo {
        val obj = JSONObject(json)
        // v2（固件 APPS_CONFIG_VERSION=2）字段与 v1 相同，只是版本号提升
        val version = obj.optInt("version", 0)
        if (version !in 1..2) throw IllegalArgumentException("不支持的 appconfig 版本: $version")

        val uuid = obj.optString("uuid", "").trim()
        require(safeName(uuid)) { "appconfig.json 应用标识无效" }

        val name = obj.optString("name", "").trim().ifBlank { folderName ?: uuid }
        val description = obj.optString("description", "").trim().ifBlank { "(无描述)" }

        // executable 支持对象 {file:"..."} 或直接字符串（对应设备端两种写法）
        val executable = parseExecutable(obj.opt("executable"))
        require(safeRelativePath(executable)) { "appconfig.json 可执行文件路径无效" }

        val typeRaw = obj.optString("type", "").trim()
        val type = AppType.fromProtocolName(typeRaw)
            ?: throw IllegalArgumentException("appconfig.json type 不合法: ${typeRaw.ifBlank { "(空)" }}")

        val extensions = obj.optJSONArray("extensions").toStringList()

        val icon = obj.optString("icon", "").trim().ifBlank { null }
        require(icon == null || safeRelativePath(icon)) { "appconfig.json 图标路径无效" }

        val appVer = obj.optInt("app_ver", 0).coerceAtLeast(0)

        return AppInfo(
            uuid = uuid,
            name = name,
            description = description,
            type = type,
            executable = executable,
            extensions = extensions,
            iconRelativePath = icon,
            appVer = appVer,
            displayVersion = obj.optString("app_ver").trim().ifBlank { "未知" }
        )
    }

    private fun parseExecutable(value: Any?): String = when (value) {
        is JSONObject -> value.optString("file", "").trim()
        is String -> value.trim()
        else -> ""
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val out = ArrayList<String>(length())
        for (i in 0 until length()) {
            val s = optString(i, "").trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }
}
