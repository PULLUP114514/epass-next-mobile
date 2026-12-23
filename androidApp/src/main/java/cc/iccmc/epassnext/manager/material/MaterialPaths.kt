package cc.iccmc.epassnext.manager.material

import cc.iccmc.epassnext.manager.model.MaterialStorage
import cc.iccmc.epassnext.manager.repository.DeviceNameIndex
import cc.iccmc.epassnext.manager.repository.deviceNameError
import cc.iccmc.epassnext.manager.repository.safeName
import cc.iccmc.epassnext.manager.repository.safeRelativePath
import cc.iccmc.epassnext.wireless.MAX_DEVICE_FILE_BYTES
import cc.iccmc.epassnext.wireless.WirelessFiles
import org.json.JSONObject

internal fun requireMaterialId(uuid: String) {
    require(safeName(uuid)) { "素材标识无效：$uuid" }
    deviceNameError(uuid)?.let { throw IllegalArgumentException("素材标识「$uuid」无效：$it") }
}

/** ZIP 可先写文件再列出父目录，也可省略目录项。相同目录只登记一次，文件与目录共享命名空间。 */
internal class MaterialPathIndex {
    private val names = DeviceNameIndex()
    private val directories = mutableMapOf<String, MaterialPathIndex>()

    fun add(path: String, directory: Boolean = false) {
        require(safeRelativePath(path)) { "无效的素材包路径：$path" }
        val parts = path.split('/')
        var parent = this
        for ((i, name) in parts.withIndex()) {
            val folder = directory || i < parts.lastIndex
            val existing = parent.directories[name]
            if (folder && existing != null) {
                parent = existing
                continue
            }
            deviceNameError(name)?.let { throw IllegalArgumentException("素材路径「$path」中的「$name」无效：$it") }
            parent.names.add(name)?.let { conflict ->
                val other = (parts.take(i) + conflict).joinToString("/") +
                    if (conflict in parent.directories) "/" else ""
                throw IllegalArgumentException("素材包路径冲突：「$path」与「$other」")
            }
            if (folder) parent = MaterialPathIndex().also { parent.directories[name] = it }
        }
    }

    fun addFile(path: String, bytes: Long, limit: Int) {
        add(path)
        require(path.encodeToByteArray().size <= limit) {
            "素材暂存路径过长，相对路径最多 $limit 个 UTF-8 字节：$path"
        }
        require(bytes in 0..MAX_DEVICE_FILE_BYTES) { "素材文件「$path」不能超过 4 GiB 减 1 字节" }
    }

    /** 只检查配置中的文件引用。ZIP 的外层目录只参与名称匹配，不计入设备路径。 */
    fun checkReferences(config: JSONObject, limit: Int, prefix: String = "", sizeOf: (String) -> Long?) {
        fun check(field: String, value: Any?, required: Boolean = false) {
            if (!required && (value == null || value === JSONObject.NULL || value == "")) return
            require(value is String && value.isNotBlank()) { "epconfig.json 中的 $field 必须是非空文件路径" }
            val path = value
            val label = "epconfig.json 中的 $field「$path」"
            require(safeRelativePath(path)) { "$label 不是安全的相对路径" }
            require(path.encodeToByteArray().size <= limit) { "$label 路径过长，最多 $limit 个 UTF-8 字节" }
            var parent: MaterialPathIndex? = this
            val parts = (prefix + path).split('/')
            for ((i, name) in parts.withIndex()) {
                deviceNameError(name)?.let { throw IllegalArgumentException("$label 无效：$it") }
                val actual = parent?.names?.conflict(name)
                require(actual == null || actual == name) { "$label 与实际名称「$actual」大小写或短名冲突" }
                parent = parent?.directories?.get(name)
                require(actual == null || (parent != null) == (i < parts.lastIndex)) { "$label 的文件与目录类型不符" }
            }
            if (required) {
                val bytes = requireNotNull(sizeOf(path)) { "$label 引用的文件不存在" }
                require(bytes > 0) { "$label 引用的文件为空" }
            }
        }
        check("icon", config.opt("icon"))
        check("loop.file", config.optJSONObject("loop")?.opt("file"), required = true)
        val intro = config.optJSONObject("intro")
        check("intro.file", intro?.opt("file"), required = intro?.opt("enabled") == true)
        for (key in listOf("transition_in", "transition_loop")) {
            check("$key.options.image", config.optJSONObject(key)?.optJSONObject("options")?.opt("image"))
        }
        val overlay = config.optJSONObject("overlay")
        val options = overlay?.optJSONObject("options")
        for (key in listOf("image", "icon", "logo", "school_logo", "club_logo", "operator_class_icon")) {
            check("overlay.options.$key", options?.opt(key))
        }
        check("overlay.options.asset", options?.opt("asset"), required = overlay?.opt("type") == "spine")
        val elements = options?.optJSONArray("elements") ?: return
        for (i in 0 until elements.length()) {
            check("overlay.options.elements[$i].image", elements.optJSONObject(i)?.opt("image"))
        }
    }
}

internal fun operatorStageBase(storage: MaterialStorage, batch: String) =
    "/${storage.assetsBasePath}/.epass-operators-$batch"

// 用较长的 SD 暂存前缀，并在 EFS1 普通写帧中留出至少一个数据字节。
internal fun materialPathLimit(batch: String) = WirelessFiles.MAX_PATH_BYTES - 1 -
    "${operatorStageBase(MaterialStorage.SD, batch)}/data/".encodeToByteArray().size

internal fun MaterialPayload.requireUploadable(batch: String, onEntry: (String) -> Unit = {}) {
    requireMaterialId(uuid)
    val paths = MaterialPathIndex()
    val limit = materialPathLimit(batch)
    for (file in files) {
        onEntry(file.path)
        require(file.path.count { it == '/' } <= 32) { "素材目录不能超过 32 层：${file.path}" }
        paths.addFile(file.path, file.bytes, limit)
    }
    onEntry("epconfig.json")
    val entry = files.single { it.path == "epconfig.json" }
    require(entry.bytes <= 128 * 1024) { "epconfig.json 不能超过 128 KiB" }
    val config = entry.file.readText()
    paths.checkReferences(JSONObject(config), limit) { path -> files.find { it.path == path }?.bytes }
    onEntry("")
    require(Regex("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}").matches(uuid)) {
        "通行证需要带连字符的 36 位素材 UUID，请检查 epconfig.json 的 uuid"
    }
}
