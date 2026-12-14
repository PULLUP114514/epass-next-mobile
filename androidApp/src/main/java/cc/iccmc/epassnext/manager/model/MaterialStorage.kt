package cc.iccmc.epassnext.manager.model

import java.io.File

enum class MaterialStorage(
    val protocolName: String,
    val assetsBasePath: String,
    val displayLabel: String
) {
    NAND("nand", "assets", "系统盘"),
    SD("sd", "sd/assets", "数据盘");

    fun materialDirPath(dirName: String): String = "$assetsBasePath/$dirName"

    companion object {
        fun fromProtocolName(name: String): MaterialStorage? =
            entries.firstOrNull { it.protocolName == name }
    }
}

data class RemoteMaterialInfo(
    val info: MaterialInfo,
    val storage: MaterialStorage,
    /** 设备上实际目录名。目录名任意（≠uuid），删除/下载/读图标都用它拼路径 */
    val dirName: String,
    /** 图标在元数据之后单独后台拉取，拉到之前为 null（卡片先显示占位） */
    val iconFile: File? = null,
    val iconVersion: String? = null,
) {
    val uuid: String get() = info.uuid
    val listKey: String get() = "${storage.name}:$dirName"
}
