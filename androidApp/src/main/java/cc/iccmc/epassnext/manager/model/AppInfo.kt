package cc.iccmc.epassnext.manager.model

enum class AppType(val protocolName: String, val displayLabel: String) {
    FG("fg", "前台"),
    BG("bg", "后台"),
    FG_EXT("fg_ext", "扩展启动");

    companion object {
        fun fromProtocolName(name: String): AppType? =
            entries.firstOrNull { it.protocolName == name }
    }
}

data class AppInfo(
    val uuid: String,
    val name: String,
    val description: String,
    val type: AppType,
    val executable: String,
    val extensions: List<String>,
    val iconRelativePath: String?,
    // appconfig.json 可选 app_ver（单调递增整数）；缺失视为 0（版本未知）
    val appVer: Int = 0,
    val fileCount: Int = 0,
    val totalBytes: Long = 0L,
    val displayVersion: String = if (appVer > 0) appVer.toString() else "未知"
)
