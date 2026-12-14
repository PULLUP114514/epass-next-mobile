package cc.iccmc.epassnext.wireless

import org.json.JSONArray
import org.json.JSONObject

private val platformName = Regex("[a-z][a-z0-9_-]{0,31}")
private val archName = Regex("[a-z0-9][a-z0-9_-]{0,31}")

internal data class PackageDevice(val platform: String, val arch: String, val abi: Int)

internal fun JSONObject.packageDevice(): PackageDevice {
    require(opt("schema") == 3) { "设备清单格式不支持" }
    val fw = getJSONObject("firmware")
    val platform = fw.opt("platform") as? String ?: ""
    val arch = fw.opt("arch") as? String ?: ""
    val abi = opt("abi")
    require(platformName.matches(platform) && archName.matches(arch) && abi is Int && abi in 1..65535) {
        "设备未提供有效的平台、架构或 ABI"
    }
    return PackageDevice(platform, arch, abi)
}

private inline fun <reified T> JSONArray.values(): Set<T> {
    val result = mutableSetOf<T>()
    for (i in 0 until length()) require(result.add(get(i) as T)) { "兼容条件重复" }
    return result
}

internal data class PackageCompatibility(
    val platforms: Set<String>, val arch: String, val abi: Set<Int>,
) {
    init {
        require(platforms.isNotEmpty() && platforms.all(platformName::matches) && archName.matches(arch)) {
            "平台或架构无效"
        }
        require(abi.isEmpty() || abi.min() >= 1 && abi.max() <= 65535 && abi.max() - abi.min() < 256) {
            "无效的 ABI 列表"
        }
    }

    fun mismatch(device: PackageDevice): String? = when {
        device.platform !in platforms -> "平台不匹配"
        device.arch != arch -> "处理器架构不匹配"
        abi.isNotEmpty() && device.abi !in abi -> "系统 ABI 不匹配"
        else -> null
    }

    fun overlaps(other: PackageCompatibility): Boolean =
        arch == other.arch && platforms.any { it in other.platforms } &&
            (abi.isEmpty() || other.abi.isEmpty() || abi.any { it in other.abi })

    fun checkConfig(config: JSONObject) {
        if (!config.has("compatibility")) return
        val support = config.getJSONObject("compatibility")
        for (key in support.keys()) {
            val values = support.getJSONArray(key)
            require(when (key) {
                "arch" -> values.values<String>() == setOf(arch)
                "platforms" -> values.values<String>() == platforms
                "abi" -> values.values<Int>() == abi
                else -> false
            }) { "应用配置与包头的兼容条件不一致" }
        }
    }

    companion object {
        fun parse(json: JSONObject, firmware: Boolean = false): PackageCompatibility {
            val keys = setOf("platforms", "arch")
            require(json.keys().asSequence().toSet() == if (firmware) keys else keys + "abi") { "兼容条件不完整" }
            val platforms = json.getJSONArray("platforms").values<String>()
            val abi = if (firmware) emptySet() else json.getJSONArray("abi").values<Int>()
            require(if (firmware) platforms.size == 1 else abi.isNotEmpty())
            return PackageCompatibility(platforms, json.getJSONArray("arch").values<String>().single(), abi)
        }

        fun firmware(index: JSONObject): PackageCompatibility {
            require(index.opt("schema") == 3 && index.optJSONObject("platform_package") != null) {
                "固件组件清单格式不支持"
            }
            return PackageCompatibility(setOf(index.get("platform") as String), index.get("arch") as String, emptySet())
        }
    }
}

internal fun apkAbis(dependencies: List<Pair<Int, Int>>): Set<Int> {
    require(dependencies.size in 1..256 && dependencies.all { it.second in 1..65535 })
    // APK_VERSION_EQUAL 为 1，LESS 和 GREATER 分别为 2 和 4，CONFLICT 为 16。
    if (dependencies.size == 1) {
        val (op, value) = dependencies.single()
        require(op == 0 || op == 1)
        return setOf(value)
    }
    val low = dependencies.single { it.first == 5 }.second
    val high = dependencies.single { it.first == 3 }.second
    val excluded = dependencies.filter { it.first == 17 }.map { it.second }.toSet()
    require(low < high && high - low < 256 && excluded.size + 2 == dependencies.size &&
        excluded.all { it > low && it < high })
    return (low..high).filterNotTo(mutableSetOf()) { it in excluded }
}
