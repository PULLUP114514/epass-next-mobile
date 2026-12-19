package cc.iccmc.epassnext.manager.model

data class MaterialInfo(
    val uuid: String,
    val name: String,
    val description: String,
    val screen: String,
    val iconRelativePath: String?,
    val files: List<MaterialFile> = emptyList(),
    val installedBytes: Long? = null,
    val loopRelativePath: String? = null,
) {
    val bytes: Long? get() = installedBytes ?: files.takeIf { it.isNotEmpty() }?.sumOf { it.size }
}

data class MaterialFile(val name: String, val size: Long)
