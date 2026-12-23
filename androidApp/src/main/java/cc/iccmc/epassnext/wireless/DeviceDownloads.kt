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
import java.nio.file.Files
import java.nio.file.LinkOption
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
internal class DownloadJournal(private val root: File, private val cacheDir: File? = null) {
    companion object {
        private val active = mutableSetOf<File>()
        private val cacheName = Regex("""download-[0-9]+\.tmp""")
        private val markerName = Regex("""save-(?:[0-9]+|download-[0-9]+\.tmp)\.pending""")
    }

    // Only the private, generated basename identifies the staged file. Never parse
    // paths from the document URI or a device filename when cleaning up.
    fun start(source: String, destination: String, file: File? = null): File = synchronized(active) {
        val marker = if (file != null && cacheDir != null) {
            require(file.parentFile == cacheDir && cacheName.matches(file.name))
            File(root, "save-${file.name}.pending").also { check(it.createNewFile()) }
        } else File.createTempFile("save-", ".pending", root)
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
        root.listFiles { f -> markerName.matches(f.name) && f !in active &&
            Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS) }
            .orEmpty().associateWith { marker ->
                try {
                    marker.readText().ifBlank { "保存记录不完整" }
                } catch (_: java.io.IOException) {
                    "无法读取上次保存记录"
                }
            }
    }

    fun stagedFile(marker: File): File? {
        val name = marker.name.removePrefix("save-").removeSuffix(".pending")
        return if (cacheDir != null && marker.parentFile == root && cacheName.matches(name))
            File(cacheDir, name) else null
    }

    fun clearInterrupted(marker: File) = synchronized(active) {
        if (marker in active || !marker.exists()) return@synchronized
        val file = stagedFile(marker)
        if (file != null && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            if (!file.delete() && file.exists()) return@synchronized
        }
        marker.delete()
        Unit
    }
}

internal fun downloadDetails(source: String, destination: String) = "手机目标：$destination\n通行证来源：$source"

internal fun downloadFailure(source: String, destination: String, cause: Exception) =
    FileFailure("保存下载文件", downloadDetails(source, destination),
        "保存失败，目标文件可能不完整：${cause.message.orEmpty()}")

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
        // Two pickers can download the same source. Only forget the exact stale cache.
        val pending = state.get<File>("file")
        if (pending != null && interrupted.keys.any { journal.stagedFile(it) == pending }) {
            state.remove<File>("file")
            state.remove<Long>("size")
            state.remove<String>("source")
        }
        withContext(Dispatchers.IO) { interrupted.keys.forEach(journal::clearInterrupted) }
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
                    val marker = journal?.start(source, destination, file)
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
                this@DeviceDownloads.failure = downloadFailure(source, destination, failure)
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
