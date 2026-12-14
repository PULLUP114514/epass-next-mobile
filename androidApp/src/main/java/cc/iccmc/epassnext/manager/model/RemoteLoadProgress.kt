package cc.iccmc.epassnext.manager.model

/**
 * 设备素材列表的加载进度。分两段：META 期间列表在逐条长出来，
 * ICON 期间列表已经能用了，只是图标还在后台补。
 */
data class RemoteLoadProgress(
    val phase: Phase,
    val done: Int,
    val total: Int,
    val label: String
) {
    enum class Phase { LIST, META, ICON }

    val fraction: Float?
        get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
}
