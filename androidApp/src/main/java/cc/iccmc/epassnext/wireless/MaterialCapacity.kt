package cc.iccmc.epassnext.wireless

import org.json.JSONObject

internal data class StorageSpace(val availableBytes: Long, val blockBytes: Long)

internal data class MaterialCapacity(
    val deviceId: String?,
    val nand: StorageSpace,
    val sd: StorageSpace?,
) {
    companion object {
        fun parse(deviceId: String?, response: String): MaterialCapacity {
            fun bytes(json: JSONObject, key: String): Long = when (val value = json.get(key)) {
                is Long -> value
                is Int -> value.toLong()
                else -> error("设备未返回有效的存储字节数")
            }
            fun space(json: JSONObject): StorageSpace {
                val available = bytes(json, "availableBytes")
                val unit = bytes(json, "blockBytes")
                check(available >= 0 && unit > 0 && available % unit == 0L) { "设备存储读数无效" }
                return StorageSpace(available, unit)
            }
            val json = JSONObject(response)
            check(json.has("sd")) { "设备未返回 SD 挂载状态" }
            val sd = if (json.isNull("sd")) null else space(json.getJSONObject("sd"))
            return MaterialCapacity(deviceId, space(json.getJSONObject("nand")), sd)
        }
    }
}

internal fun ManagementHttp.materialCapacity(): MaterialCapacity = MaterialCapacity.parse(null, files.materialCapacity())
