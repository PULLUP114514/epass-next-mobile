package cc.iccmc.epassnext.manager.model

data class DispImgInfo(
    val name: String,
    val sizeBytes: Long? = null,
) {
    val extension: String
        get() = name.substringAfterLast('.', "").uppercase()
}
