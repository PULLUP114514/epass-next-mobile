package cc.iccmc.epassnext.manager.material

import cc.iccmc.epassnext.manager.model.MaterialStorage
import cc.iccmc.epassnext.manager.model.RemoteMaterialInfo
import cc.iccmc.epassnext.manager.repository.LibraryDevice
import cc.iccmc.epassnext.manager.repository.safeRelativePath
import cc.iccmc.epassnext.wireless.WirelessFiles
import cc.iccmc.epassnext.wireless.interruptedResponse
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

internal fun operatorRequestId() = UUID.randomUUID().toString().replace("-", "")
internal class UnconfirmedOperatorJob(cause: Exception) : IOException("板端素材任务结果待确认，请重新核对目录", cause)

internal class OperatorPackages(private val device: LibraryDevice) {
    private fun request(action: String, vararg fields: Pair<String, String>) =
        JSONObject().put("action", action).apply { fields.forEach { (name, value) -> put(name, value) } }

    private suspend fun command(value: JSONObject) = JSONObject(device.operatorCommand(value.toString()))
    suspend fun end(batch: String) { command(request("end", "batch" to batch)) }
    suspend fun rescan() {
        val req = request("rescan", "storage" to "all")
        try {
            command(req)
        } catch (e: IOException) {
            // 重扫按当前目录重建索引，回执中断时可在原会话重试一次。
            if (!interruptedResponse(e)) throw e
            currentCoroutineContext().ensureActive()
            command(req)
        }
    }

    suspend fun delete(item: RemoteMaterialInfo) {
        command(request("delete", "storage" to item.storage.protocolName, "dirName" to item.dirName))
    }

    suspend fun <T> inBatch(batch: String, block: suspend () -> T): T {
        var failure: Throwable? = null
        try {
            command(request("begin", "batch" to batch))
            return coroutineScope {
                val heartbeat = launch(Dispatchers.IO) {
                    while (isActive) {
                        delay(4_000)
                        command(request("keep", "batch" to batch))
                    }
                }
                try { block() } finally { heartbeat.cancel() }
            }
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            try { withContext(NonCancellable + Dispatchers.IO) { end(batch) } }
            catch (endError: Exception) {
                if (failure == null) throw endError else failure.addSuppressed(endError)
            }
        }
    }

    private suspend fun job(req: JSONObject, pause: () -> Boolean = { false }): JSONObject {
        val id = operatorRequestId()
        req.put("job", id)
        try {
            val ack = try { command(req) } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                command(req)
            }
            check(ack.getString("job") == id) { "设备返回了其他素材任务" }
        } catch (e: CancellationException) { throw e }
          catch (e: Exception) { throw UnconfirmedOperatorJob(e) }
        val poll = request("poll", "job" to id)
        while (true) {
            val result = try { command(poll) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { throw UnconfirmedOperatorJob(e) }
            if (!result.getBoolean("pending")) {
                val error = result.getInt("error")
                check(error == 0) { "板端素材任务失败 errno=$error" }
                return result.getJSONObject("result")
            }
            if (pause()) throw UnconfirmedOperatorJob(IOException("已暂停等待设备结果"))
            delay(180)
        }
    }

    private inline fun <T> creating(path: String, create: () -> T): T = try {
        create()
    } catch (e: WirelessFiles.FileError) {
        if (e.errno != 17L) throw e // EEXIST，实际分配的 VFAT 短名由板端决定。
        throw IllegalStateException("素材路径「$path」已存在，请检查同名文件、目录或 8.3 短名冲突", e)
    }

    suspend fun stage(batch: String, storage: MaterialStorage, payload: MaterialPayload,
                      checkTarget: suspend () -> Unit, pause: () -> Boolean = { false }, onEntry: (String) -> Unit = {},
                      progress: (String, Long, Long, Boolean) -> Unit) {
        payload.requireCurrent()
        payload.requireUploadable(batch, onEntry)
        onEntry("")
        checkTarget()
        val prepared = creating(payload.uuid) {
            command(request("prepare", "batch" to batch, "storage" to storage.protocolName, "uuid" to payload.uuid))
        }
        val base = operatorStageBase(storage, batch)
        val data = prepared.getString("stage")
        val manifest = prepared.getString("manifest")
        check(data == "$base/data" && manifest == "$base/manifest.json") { "板端暂存路径不匹配" }
        payload.directories.forEach { dir ->
            onEntry(dir)
            creating(dir) { device.mkdir("$data/$dir", false, storage.protocolName) }
        }
        var sent = 0L
        val entries = JSONArray()
        for (item in payload.files) {
            onEntry(item.path)
            payload.requireCurrent(item)
            val hash = MessageDigest.getInstance("SHA-256")
            item.file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    hash.update(buf, 0, n)
                }
            }
            entries.put(JSONObject().put("path", item.path).put("size", item.bytes).put("sha256", hex(hash.digest())))
            creating(item.path) {
                device.uploadStagedFile(item.file, "$data/${item.path}", storage.protocolName) { n, _ ->
                    progress(item.path, sent + n, payload.bytes, true)
                }
            }
            sent += item.bytes
        }
        onEntry("manifest.json")
        val encoded = JSONObject().put("files", entries).toString().encodeToByteArray()
        check(encoded.size <= MAX_MANIFEST) { "素材文件清单超过设备上限" }
        device.uploadBytes(encoded, manifest, desireStorage = storage.protocolName)
        onEntry("")
        payload.requireCurrent()
        checkTarget()
        job(request("commit", "batch" to batch), pause)
    }

    suspend fun download(item: RemoteMaterialInfo, directory: File, onPath: (String) -> Unit = {},
                         progress: (String, Long, Long, Boolean) -> Unit) {
        requireMaterialId(item.uuid)
        val result = job(request("export", "storage" to item.storage.protocolName, "dirName" to item.dirName))
        val path = result.getString("manifest")
        val digest = EXPORT.matchEntire(path)?.groupValues?.get(1) ?: error("板端整包清单路径无效")
        onPath(path)
        val size = device.stat(path).size
        require(size in 1..MAX_MANIFEST.toLong()) { "板端整包清单大小无效" }
        val bytes = device.downloadFileBytes(path)
        check(bytes.size.toLong() == size && hex(MessageDigest.getInstance("SHA-256").digest(bytes)) == digest) {
            "整包清单校验失败"
        }
        val entries = parseManifest(bytes)
        val total = entries.fold(0L) { n, entry -> Math.addExact(n, entry.size) }
        val base = "/" + item.storage.materialDirPath(item.dirName)
        val paths = MaterialPathIndex()
        val limit = materialPathLimit(operatorRequestId())
        for (entry in entries) {
            onPath("$base/${entry.path}")
            paths.addFile(entry.path, entry.size, limit)
        }
        var received = 0L
        suspend fun downloadEntry(entry: Entry) {
            val remote = "$base/${entry.path}"
            onPath(remote)
            val target = File(directory, entry.path)
            val parent = requireNotNull(target.parentFile)
            check(parent.isDirectory || parent.mkdirs()) { "创建本地素材目录失败" }
            val hash = MessageDigest.getInstance("SHA-256")
            var count = 0L
            check(device.stat(remote).size == entry.size) { "设备素材已变更，请重新下载" }
            target.outputStream().buffered().use { out ->
                device.readPackageFile(remote, entry.size) { chunk ->
                    count = Math.addExact(count, chunk.size.toLong())
                    check(count <= entry.size)
                    out.write(chunk)
                    hash.update(chunk)
                    progress(entry.path, received + count, total, false)
                }
            }
            check(count == entry.size && hex(hash.digest()) == entry.sha256) { "素材内容校验失败：${entry.path}" }
            received += count
        }
        // 先核对配置与清单，避免下载不可用的媒体，也不让错误配置替换本机旧副本。
        val config = entries.single { it.path == "epconfig.json" }
        downloadEntry(config)
        val text = File(directory, config.path).readText()
        paths.checkReferences(JSONObject(text), limit) { path -> entries.find { it.path == path }?.size }
        require(EpConfig.parse(text).uuid == item.uuid) { "下载的素材标识不匹配" }
        for (entry in entries) if (entry !== config) downloadEntry(entry)
        onPath(base)
    }

    internal data class Entry(val path: String, val size: Long, val sha256: String)
    companion object {
        private const val MAX_MANIFEST = 2 * 1024 * 1024
        private val HASH = Regex("[0-9a-f]{64}")
        private val EXPORT = Regex("/run/epass-operators/pack-([0-9a-f]{64})\\.json")
        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
        internal fun parseManifest(bytes: ByteArray): List<Entry> {
            val rows = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true)).getJSONArray("files")
            val paths = mutableSetOf<String>()
            val entries = List(rows.length()) { i ->
                val row = rows.getJSONObject(i)
                val path = row.getString("path")
                val size = when (val n = row.get("size")) {
                    is Int -> n.toLong()
                    is Long -> n
                    else -> error("整包清单文件大小无效")
                }
                val hash = row.getString("sha256")
                require(safeRelativePath(path) && paths.add(path) && size >= 0 && HASH.matches(hash)) { "整包清单项目无效：$path" }
                Entry(path, size, hash)
            }
            require("epconfig.json" in paths) { "整包缺少 epconfig.json" }
            return entries
        }
    }
}
