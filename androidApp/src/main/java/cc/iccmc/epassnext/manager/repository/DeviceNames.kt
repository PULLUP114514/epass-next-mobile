package cc.iccmc.epassnext.manager.repository

/** A name must survive both UBIFS and the ePass VFAT mount unchanged. */
internal fun deviceNameError(name: String): String? = when {
    name.isBlank() -> "名称不能为空或全为空白"
    name == "." || name == ".." -> "名称不能是「.」或「..」"
    name.any { it.isISOControl() } -> "名称不能包含控制字符"
    name.any { it in FORBIDDEN } -> "名称不能包含以下字符 $FORBIDDEN"
    name.endsWith('.') || name.endsWith(' ') -> "名称不能以句点或空格结尾"
    name.encodeToByteArray().size > 255 -> "名称过长，每一级最多 255 个 UTF-8 字节"
    else -> null
}

private const val FORBIDDEN = "/\\:*?\"<>|"

/**
 * One index per directory. Keep long names in the same short-name family distinct.
 * Only an explicit 8.3 spelling conflicts with a potential generated alias.
 */
internal class DeviceNameIndex {
    private val names = mutableMapOf<String, String>()
    private val longNames = mutableMapOf<String, String>()
    private val shortNames = mutableMapOf<String, String>()

    fun add(name: String): String? = checkName(name, insert = true)
    fun conflict(name: String): String? = checkName(name, insert = false)

    private fun checkName(name: String, insert: Boolean): String? {
        val key = name.uppercase()
        names[key]?.let { return it }
        val dot = key.lastIndexOf('.').takeIf { it > 0 && key.take(it).any { c -> c != '.' && c != ' ' } }
        val base = if (dot == null) key else key.take(dot)
        val ext = if (dot == null) "" else key.substring(dot + 1)
        val stem = aliasPart(base)
        val suffix = aliasPart(ext)
        val long = base.length > 8 || ext.length > 3 || base != stem || ext != suffix
        val family = when {
            long -> stem.take(6) + "." + suffix.take(3)
            base.length in 3..8 && base[base.length - 2] == '~' && base.last() in '1'..'9' ->
                base.dropLast(2) + "." + ext
            else -> null
        }
        if (family != null) {
            val other = if (long) shortNames else longNames
            other[family]?.let { return it }
            if (insert) (if (long) longNames else shortNames)[family] = name
        }
        if (insert) names[key] = name
        return null
    }

    // VFAT drops spaces and periods and substitutes characters outside the DOS alphabet.
    private fun aliasPart(text: String) = buildString {
        for (c in text) when {
            c == ' ' || c == '.' -> continue
            c in "[];,+=" || c.code >= 127 -> append('_')
            else -> append(c)
        }
    }
}
