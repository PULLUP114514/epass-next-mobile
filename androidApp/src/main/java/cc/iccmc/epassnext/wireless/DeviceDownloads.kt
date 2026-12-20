package cc.iccmc.epassnext.wireless

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cc.iccmc.epassnext.manager.ui.FileFailure
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// CreateDocument may create or replace a visible document as soon as the user
// confirms. Finish the cancellable device read before opening the picker.
internal suspend fun stageDownload(
    directory: File,
    size: Long,
    receive: suspend (OutputStream) -> Unit,
    ready: (File) -> Unit,
) {
    require(size >= 0)
    val file = File.createTempFile("download-", ".tmp", directory)
    var handedOff = false
    try {
        withContext(Dispatchers.IO) { file.outputStream().use { receive(it) } }
        currentCoroutineContext().ensureActive()
        check(file.isFile && file.length() == size) { "下载长度与设备文件不一致" }
        ready(file)
        handedOff = true
    } finally {
        if (!handedOff) file.delete()
    }
}

internal suspend fun saveDownload(file: File, size: Long, open: () -> OutputStream) {
    try {
        // Once the user has chosen a destination, leaving the screen must not
        // interrupt this local copy. No radio operations run in this section.
        withContext(NonCancellable + Dispatchers.IO) {
            check(file.isFile && file.length() == size) { "下载缓存已失效，请重新下载" }
            file.inputStream().use { source ->
                open().use { check(source.copyTo(it) == size) { "保存文件长度不一致" } }
            }
        }
    } finally {
        file.delete()
    }
}

// SavedStateHandle is snapshotted when an activity stops. A process killed
// mid-copy may have no snapshot after the document picker returned.
internal class DownloadJournal(private val root: File) {
    companion object {
        private val active = mutableSetOf<File>()
    }

    fun start(source: String, destination: String): File = synchronized(active) {
        val marker = File.createTempFile("save-", ".pending", root)
        try {
            marker.outputStream().use {
                it.write(downloadDetails(source, destination).encodeToByteArray())
                it.fd.sync()
            }
            active.add(marker)
            marker
        } catch (e: Exception) {
            marker.delete()
            throw e
        }
    }

    fun finish(marker: File) = synchronized(active) {
        marker.delete()
        active.remove(marker)
    }

    fun interrupted(): Map<File, String> = synchronized(active) {
        root.listFiles { f -> f.name.startsWith("save-") && f.extension == "pending" && f !in active }
            .orEmpty().associateWith { it.readText() }
    }
}

internal fun downloadDetails(source: String, destination: String) = "手机目标：$destination\n通行证来源：$source"

internal class DeviceDownloads(private val state: SavedStateHandle) : ViewModel() {
    var saving by mutableStateOf(false)
        private set
    val status = mutableStateOf("")
    var failure by mutableStateOf<FileFailure?>(null)

    fun choose(file: File, size: Long, source: String = "", launch: () -> Unit) {
        check(!saving && !state.contains("file"))
        failure = null
        state["file"] = file
        state["size"] = size
        state["source"] = source
        try {
            launch()
        } catch (failure: Exception) {
            discard()
            throw failure
        }
    }

    suspend fun recover(journal: DownloadJournal) {
        val interrupted = withContext(Dispatchers.IO) { journal.interrupted() }
        if (interrupted.isEmpty()) return
        failure = FileFailure("保存下载文件", interrupted.values.joinToString("\n"),
            "上次保存中断，请核实手机目标或重新下载")
        if (state.get<String>("source")?.let { src ->
                interrupted.values.any { it.endsWith("通行证来源：$src") }
            } == true) discard()
        withContext(Dispatchers.IO) { interrupted.keys.forEach(journal::finish) }
    }

    fun finish(open: (() -> OutputStream)?) = finish(null, "", open)

    fun finish(journal: DownloadJournal?, destination: String, open: (() -> OutputStream)?) {
        val file = state.remove<File>("file") ?: return
        val size = state.remove<Long>("size") ?: -1L
        val source = state.remove<String>("source").orEmpty()
        if (open == null) {
            file.delete()
            status.value = "已取消保存"
            return
        }
        saving = true
        status.value = "正在保存…"
        viewModelScope.launch {
            try {
                withContext(NonCancellable + Dispatchers.IO) {
                    val marker = journal?.start(source, destination)
                    try {
                        saveDownload(file, size, open)
                    } finally {
                        if (marker != null) journal.finish(marker)
                    }
                }
                status.value = "已下载 $size B"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                status.value = ""
                file.delete()
                this@DeviceDownloads.failure = FileFailure("保存下载文件", downloadDetails(source, destination),
                    "保存失败，目标文件可能不完整：${failure.message.orEmpty()}")
            } finally {
                saving = false
            }
        }
    }

    private fun discard() {
        state.remove<File>("file")?.delete()
        state.remove<Long>("size")
        state.remove<String>("source")
    }

    override fun onCleared() = discard()
}
