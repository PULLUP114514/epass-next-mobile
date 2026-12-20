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

    /** 只检查配置中的文件引用，显示名称、文案等不受文件名规则限制。 */
    fun checkReferences(config: JSONObject, limit: Int, prefix: String = "") {
        fun check(field: String) {
            var value: Any? = config
            for (key in field.split('.')) value = (value as? JSONObject)?.opt(key)
            val path = (value as? String)?.takeIf { it.isNotEmpty() } ?: return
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
        }
        check("icon")
        check("loop.file")
        check("intro.file")
        check("transition_in.options.image")
        check("transition_loop.options.image")
        for (key in listOf("image", "icon", "logo", "school_logo", "club_logo", "operator_class_icon"))
            check("overlay.options.$key")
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
        paths.add(file.path)
        require(file.path.encodeToByteArray().size <= limit) {
            "素材「$uuid」暂存路径过长，相对路径最多 $limit 个 UTF-8 字节：${file.path}"
        }
        require(file.bytes in 0..MAX_DEVICE_FILE_BYTES) { "素材文件「${file.path}」不能超过 4 GiB 减 1 字节" }
    }
    onEntry("epconfig.json")
    paths.checkReferences(JSONObject(files.single { it.path == "epconfig.json" }.file.readText()), limit)
}
