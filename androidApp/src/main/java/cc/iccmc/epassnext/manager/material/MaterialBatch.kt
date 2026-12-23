package cc.iccmc.epassnext.manager.material

import android.app.Application
import androidx.compose.runtime.*
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.model.MaterialStorage
import cc.iccmc.epassnext.manager.model.RemoteMaterialInfo
import cc.iccmc.epassnext.manager.repository.DeviceNameIndex
import cc.iccmc.epassnext.manager.repository.WirelessLibraryDevice
import cc.iccmc.epassnext.manager.ui.FileFailure
import cc.iccmc.epassnext.wireless.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal enum class BatchPhase { Select, Checking, Connecting, Sending, Finished }
internal data class BatchItem(val uuid: String, val name: String, val uploaded: Boolean = false, val error: FileFailure? = null)
internal data class FileProgress(val name: String, val bytes: Long, val total: Long)
internal data class SpaceEstimate(val source: String, val available: Long, val needed: Long)

internal fun matchesBatchTarget(expectedId: String?, currentId: String?) =
    expectedId != null && expectedId == currentId

internal class BatchResults {
    var items by mutableStateOf<List<BatchItem>>(emptyList())
    var refreshPending by mutableStateOf(false)
        private set
    val pending get() = items.filterNot { it.uploaded }

    fun reset() { items = emptyList(); refreshPending = false }
    fun toggle(info: MaterialInfo) {
        items = if (items.any { it.uuid == info.uuid }) items.filterNot { it.uuid == info.uuid }
                else items + BatchItem(info.uuid, info.name)
    }
    fun toggleAll(materials: List<MaterialInfo>) {
        val selected = items.map { it.uuid }.toSet()
        items = if (materials.all { it.uuid in selected }) emptyList()
                else materials.map { BatchItem(it.uuid, it.name) }
    }
    fun published(uuid: String) {
        items = items.map { if (it.uuid == uuid) it.copy(uploaded = true, error = null) else it }
        refreshPending = true
    }
    fun failed(uuid: String, message: String, operation: String = "发送素材", entry: String = "") {
        val path = if (entry.isEmpty()) uuid else "$uuid/$entry"
        items = items.map {
            if (it.uuid == uuid && !it.uploaded) it.copy(error = FileFailure(operation, "${it.name}\n$path", message))
            else it
        }
    }

    suspend fun preflight(batch: String, load: (String) -> MaterialPayload): List<MaterialPayload> {
        val ids = DeviceNameIndex()
        items.filter { it.uploaded }.forEach { ids.add(it.uuid) }
        items = items.map { it.copy(error = null) }
        return pending.mapNotNull { row ->
            var entry = ""
            try {
                val payload = withContext(Dispatchers.IO) {
                    load(row.uuid).also { it.requireUploadable(batch) { path -> entry = path } }
                }
                entry = ""
                ids.add(payload.uuid)?.let { throw IllegalArgumentException("素材标识「${payload.uuid}」与「$it」冲突") }
                payload
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                failed(row.uuid, e.localizedMessage ?: e.javaClass.simpleName, "预检素材", entry)
                null
            }
        }
    }

    fun checkTargets(payloads: List<MaterialPayload>, catalog: List<RemoteMaterialInfo>): List<MaterialPayload> {
        val existing = catalog.groupBy { it.uuid }
        check(items.filter { it.uploaded }.all { existing[it.uuid]?.size == 1 }) {
            "当前目标盘缺少本批已写入的素材，请恢复原存储，或新建批次重新选择"
        }
        val names = DeviceNameIndex()
        catalog.forEach { names.add(it.dirName) }
        return payloads.filter { payload ->
            // 替换已有 UUID 时板端沿用原目录名，只有新素材才会创建 UUID 目录。
            val conflict = if (payload.uuid in existing) null else names.conflict(payload.uuid)
            if (conflict != null) failed(payload.uuid, "素材目录「${payload.uuid}」与设备目录「$conflict」冲突", "检查设备目录")
            conflict == null
        }
    }

    suspend fun refreshIfNeeded(refresh: suspend () -> Unit) {
        if (!refreshPending) return
        refresh()
        refreshPending = false
    }
}

internal class MaterialBatch(
    private val app: Application, private val local: LocalMaterialStore,
    private val scope: CoroutineScope, private val onPublished: () -> Unit,
) {
    var selecting by mutableStateOf(false)
        private set
    var phase by mutableStateOf(BatchPhase.Select)
        private set
    private val results = BatchResults()
    val items get() = results.items
    var storage by mutableStateOf(MaterialStorage.NAND)
        private set
    var estimate by mutableStateOf<SpaceEstimate?>(null)
        private set
    var message by mutableStateOf("")
        private set
    var failure by mutableStateOf<FileFailure?>(null)
        private set
    val targetPath get() = "/${storage.assetsBasePath}\n" + items.joinToString("\n") { "${it.name}（${it.uuid}）" }
    var currentItem by mutableStateOf<BatchItem?>(null)
        private set
    var pauseRequested by mutableStateOf(false)
        private set
    val progress = MutableStateFlow<FileProgress?>(null)
    val running get() = phase in setOf(BatchPhase.Checking, BatchPhase.Connecting, BatchPhase.Sending)
    private var expectedId: String? = null
    var shortage by mutableStateOf<SpaceEstimate?>(null)
        private set
    private var lastBatch: String? = null
    val canEditSelection get() = !running && items.none { it.uploaded }
    val needsRefresh get() = results.refreshPending
    val remaining get() = items.count { !it.uploaded }

    fun startSelection(first: MaterialInfo, target: MaterialStorage = MaterialStorage.NAND) {
        if (running) return
        results.reset()
        storage = target
        expectedId = null
        lastBatch = null
        shortage = null
        estimate = null
        message = ""
        failure = null
        phase = BatchPhase.Select
        selecting = true
        select(first)
    }

    fun leaveSelection() {
        if (running) return
        selecting = false
        shortage = null
    }

    fun dismissShortage() { shortage = null }

    fun select(info: MaterialInfo) {
        if (!canEditSelection) return
        phase = BatchPhase.Select
        expectedId = null
        estimate = null
        message = ""
        failure = null
        results.toggle(info)
    }

    fun pauseAfterItem() {
        if (phase == BatchPhase.Sending) pauseRequested = true
    }

    fun selectAll(infos: List<MaterialInfo>) {
        if (!canEditSelection) return
        phase = BatchPhase.Select
        expectedId = null
        estimate = null
        message = ""
        failure = null
        results.toggleAll(infos)
    }

    fun chooseStorage(storage: MaterialStorage) {
        if (running || items.any { it.uploaded }) return
        this.storage = storage
        estimate = null
        message = ""
        failure = null
        phase = BatchPhase.Select
    }

    private fun activeId() = NextWireless.identity?.optString("device_id")?.takeIf { it.isNotBlank() }

    private fun space(capacity: MaterialCapacity) = when (storage) {
        MaterialStorage.NAND -> capacity.nand
        MaterialStorage.SD -> requireNotNull(capacity.sd) { "设备 SD 卡未挂载，请插卡后重新预检" }
    }

    fun send() {
        if (!selecting || running || remaining == 0 || NextWireless.busy) return
        phase = BatchPhase.Checking
        estimate = null
        message = ""
        failure = null
        pauseRequested = false
        scope.launch {
            try {
                val id = requireNotNull(activeId()) { "请先选择蓝牙设备" }
                check(expectedId == null || matchesBatchTarget(expectedId, id)) { "目标已改变，请连接原设备或重新选择素材" }
                val capacity = NextWireless.materialCapacity()
                check(capacity.deviceId == id) { "预检结果不属于当前设备" }
                val disk = space(capacity)
                val batch = operatorRequestId()
                val files = results.preflight(batch, local::payload)
                if (files.isEmpty()) return@launch
                check(activeId() == id) { "蓝牙设备已改变" }
                val measured = SpaceEstimate("BLE", disk.availableBytes, estimatedSpace(files, disk.blockBytes))
                estimate = measured
                if (measured.needed > measured.available) {
                    shortage = measured
                    return@launch
                }
                expectedId = id
                phase = BatchPhase.Connecting
                NextWireless.withManagementWifi(app) { http ->
                    check(activeId() == id) { "蓝牙设备已改变，批量传输已停止" }
                    phase = BatchPhase.Sending
                    NextWireless.withMaterialTransfer(http) { upload(http, batch, files) }
                }
                onPublished()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val operation = when (phase) {
                    BatchPhase.Checking -> "预检素材"
                    BatchPhase.Connecting -> "连接设备热点"
                    else -> if (needsRefresh) "提交素材索引" else "发送素材"
                }
                failure = FileFailure(operation, targetPath, e.localizedMessage ?: e.javaClass.simpleName)
            }
            finally {
                progress.value = null
                currentItem = null
                phase = if (shortage != null && items.none { it.uploaded }) BatchPhase.Select else BatchPhase.Finished
            }
        }
    }

    private suspend fun upload(http: ManagementHttp, id: String, payloads: List<MaterialPayload>) {
        val disk = withContext(Dispatchers.IO) {
            try { space(http.materialCapacity()) }
            catch (e: java.io.IOException) { throw java.io.IOException("Wi-Fi 容量复查失败：${e.localizedMessage}", e) }
        }
        val required = estimatedSpace(payloads, disk.blockBytes)
        if (required > disk.availableBytes) {
            shortage = SpaceEstimate("Wi-Fi", disk.availableBytes, required)
            return
        }
        val store = RemoteMaterialStore(WirelessLibraryDevice(http) { NextWireless.current === http }, app.cacheDir)
        val existing = withContext(Dispatchers.IO) {
            try { store.catalog(storage) }
            catch (e: java.io.IOException) { throw java.io.IOException("读取设备干员目录失败：${e.localizedMessage}", e) }
        }
        val ready = results.checkTargets(payloads, existing)
        if (ready.isEmpty()) return
        lastBatch = id
        store.packages.inBatch(id) {
            for (payload in ready) {
                if (pauseRequested) { message = "已暂停，剩余素材可重新预检后继续"; break }
                if (NextWireless.current !== http) {
                    failure = FileFailure("发送素材", targetPath, "Wi-Fi 会话中断，剩余素材未传输")
                    break
                }
                val row = items.first { it.uuid == payload.uuid }
                currentItem = row
                progress.value = null
                var entry = ""
                try {
                    withContext(Dispatchers.IO) {
                        store.packages.stage(id, storage, payload, pause = { pauseRequested }, onEntry = { entry = it },
                            checkTarget = { if (storage == MaterialStorage.SD) space(http.materialCapacity()) }) { file, bytes, total, _ ->
                            progress.value = FileProgress(file, bytes, total)
                        }
                    }
                    results.published(row.uuid)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    results.failed(row.uuid, e.localizedMessage ?: e.javaClass.simpleName, "发送素材到${storage.displayLabel}", entry)
                    if (e is UnconfirmedOperatorJob) {
                        message = "板端发布结果待确认，已停止发送后续素材"
                        break
                    }
                }
            }
        }
        results.refreshIfNeeded { }
    }

    fun retryRefresh() {
        if (!needsRefresh || running || NextWireless.busy) return
        if (!matchesBatchTarget(expectedId, activeId())) {
            failure = FileFailure("提交素材索引", targetPath, "请重新连接本次传输的蓝牙设备")
            return
        }
        phase = BatchPhase.Sending
        scope.launch {
            try {
                message = ""
                failure = null
                NextWireless.withManagementWifi(app) { http ->
                    check(expectedId == activeId()) { "目标设备已改变" }
                    NextWireless.withMaterialTransfer(http) {
                        val store = RemoteMaterialStore(WirelessLibraryDevice(http) { NextWireless.current === http }, app.cacheDir)
                        val id = requireNotNull(lastBatch)
                        results.refreshIfNeeded { withContext(Dispatchers.IO) { store.packages.end(id) } }
                    }
                }
                onPublished()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure = FileFailure("提交素材索引", targetPath, e.localizedMessage ?: e.javaClass.simpleName) }
            finally { phase = BatchPhase.Finished }
        }
    }
}
