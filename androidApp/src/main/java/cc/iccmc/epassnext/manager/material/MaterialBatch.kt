package cc.iccmc.epassnext.manager.material

import android.app.Application
import androidx.compose.runtime.*
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.model.MaterialStorage
import cc.iccmc.epassnext.manager.repository.WirelessLibraryDevice
import cc.iccmc.epassnext.wireless.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal enum class BatchPhase { Select, Checking, Connecting, Sending, Finished }
internal data class BatchItem(val uuid: String, val name: String, val uploaded: Boolean = false, val error: String? = null)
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
    fun failed(uuid: String, message: String) {
        items = items.map { if (it.uuid == uuid && !it.uploaded) it.copy(error = message) else it }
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
    var currentItem by mutableStateOf<BatchItem?>(null)
        private set
    var pauseRequested by mutableStateOf(false)
        private set
    val progress = MutableStateFlow<FileProgress?>(null)
    val running get() = phase in setOf(BatchPhase.Checking, BatchPhase.Connecting, BatchPhase.Sending)
    private var payloads = emptyList<MaterialPayload>()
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
        payloads = emptyList()
        expectedId = null
        lastBatch = null
        shortage = null
        estimate = null
        message = ""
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
        results.toggleAll(infos)
    }

    fun chooseStorage(storage: MaterialStorage) {
        if (running || items.any { it.uploaded }) return
        this.storage = storage
        estimate = null
        message = ""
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
        pauseRequested = false
        scope.launch {
            try {
                val id = requireNotNull(activeId()) { "请先选择蓝牙设备" }
                check(expectedId == null || matchesBatchTarget(expectedId, id)) { "目标已改变，请连接原设备或重新选择素材" }
                val capacity = NextWireless.materialCapacity()
                check(capacity.deviceId == id) { "预检结果不属于当前设备" }
                val disk = space(capacity)
                val files = withContext(Dispatchers.IO) { results.pending.map { local.payload(it.uuid) } }
                check(activeId() == id) { "蓝牙设备已改变" }
                val measured = SpaceEstimate("BLE", disk.availableBytes, estimatedSpace(files, disk.blockBytes))
                estimate = measured
                if (measured.needed > measured.available) {
                    shortage = measured
                    return@launch
                }
                expectedId = id
                payloads = files
                phase = BatchPhase.Connecting
                NextWireless.withManagementWifi(app) { http ->
                    check(activeId() == id) { "蓝牙设备已改变，批量传输已停止" }
                    phase = BatchPhase.Sending
                    NextWireless.withMaterialTransfer(http) { upload(http) }
                }
                onPublished()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.localizedMessage ?: "发送失败" }
            finally {
                progress.value = null
                currentItem = null
                phase = if (shortage != null && items.none { it.uploaded }) BatchPhase.Select else BatchPhase.Finished
            }
        }
    }

    private suspend fun upload(http: ManagementHttp) {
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
        }.groupBy { it.uuid }
        check(items.filter { it.uploaded }.all { existing[it.uuid]?.size == 1 }) {
            "当前目标盘缺少本批已写入的素材，请恢复原存储，或新建批次重新选择"
        }
        val id = operatorRequestId()
        lastBatch = id
        store.packages.inBatch(id) {
            for (payload in payloads) {
                if (pauseRequested) { message = "已暂停，剩余素材可重新预检后继续"; break }
                if (NextWireless.current !== http) { message = "Wi-Fi 会话中断，剩余素材未传输"; break }
                val row = items.first { it.uuid == payload.uuid }
                currentItem = row
                progress.value = null
                try {
                    withContext(Dispatchers.IO) {
                        store.packages.stage(id, storage, payload,
                            checkTarget = { if (storage == MaterialStorage.SD) space(http.materialCapacity()) }) { file, bytes, total, _ ->
                            progress.value = FileProgress(file, bytes, total)
                        }
                    }
                    results.published(row.uuid)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    results.failed(row.uuid, e.localizedMessage ?: "传输失败")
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
            message = "请重新连接本次传输的蓝牙设备"
            return
        }
        phase = BatchPhase.Sending
        scope.launch {
            try {
                message = ""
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
            catch (e: Exception) { message = e.localizedMessage ?: "刷新失败" }
            finally { phase = BatchPhase.Finished }
        }
    }
}
