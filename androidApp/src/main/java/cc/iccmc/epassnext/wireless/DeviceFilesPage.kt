package cc.iccmc.epassnext.wireless

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import cc.iccmc.epassnext.manager.repository.safeName
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import cc.iccmc.epassnext.manager.ui.theme.LocalDataFont
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal fun needsFileWifi(size: Long): Boolean {
    require(size >= 0)
    return size > 64 * 1024
}

private suspend fun <T> transferFile(context: Context, peer: JSONObject, size: Long, action: (WirelessFiles) -> T): T {
    if (!needsFileWifi(size)) return withBleFiles(peer, action)
    check(NextWireless.identity === peer) { "设备已切换" }
    return NextWireless.withManagementWifi(context) { http ->
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            action(http.fileService {
                job.ensureActive()
                check(NextWireless.identity === peer && http.available) { "设备连接已改变" }
            })
        }
    }
}

@Composable
fun DeviceFilesPage(startPath: String = "/") {
    val peer = NextWireless.identity
    if (peer == null) {
        Text("请先在设备首页连接 BLE，再浏览板上文件。", Modifier.padding(20.dp))
        return
    }
    key(peer, startPath) { FilesBrowser(peer, startPath) }
}

@Composable
private fun FilesBrowser(peer: JSONObject, startPath: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var path by rememberSaveable { mutableStateOf(startPath) }
    var retry by remember { mutableIntStateOf(0) }
    var cursor by remember(path, retry) { mutableLongStateOf(0) }
    var next by remember(path, retry) { mutableStateOf<Long?>(null) }
    var stat by remember(path, retry) { mutableStateOf<WirelessFiles.Stat?>(null) }
    var names by remember(path, retry) { mutableStateOf(emptyList<String>()) }
    var bytes by remember(path, retry, cursor) { mutableStateOf(byteArrayOf()) }
    var previewText by remember(path, retry, cursor) { mutableStateOf("") }
    var hex by remember(path) { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var transferring by remember { mutableStateOf(false) }
    val busy = loading || transferring || NextWireless.busy
    var error by remember(path, retry, cursor) { mutableStateOf("") }
    var status by remember(path) { mutableStateOf("") }
    var upload by rememberSaveable { mutableStateOf<Uri?>(null) }
    var destination by rememberSaveable { mutableStateOf("") }
    var jump by rememberSaveable { mutableStateOf<String?>(null) }
    fun validPath(value: String) = value == startPath || (value.startsWith("/") &&
        value.drop(1).split('/').all(::safeName) && (startPath == "/" || value.startsWith("$startPath/")))
    jump?.let { input ->
        val target = input.trimEnd('/').ifEmpty { "/" }
        AlertDialog(onDismissRequest = { jump = null }, title = { Text("打开设备路径") },
            text = {
                OutlinedTextField(input, { jump = it }, label = { Text("文件或目录的绝对路径") },
                    singleLine = true, isError = !validPath(target))
            },
            dismissButton = { TextButton(onClick = { jump = null }) { Text("取消") } },
            confirmButton = { TextButton(enabled = input.isNotEmpty() && validPath(target), onClick = {
                path = target
                jump = null
            }) { Text("打开") } })
    }
    fun transfer(action: suspend () -> String) {
        if (transferring) return
        transferring = true
        status = ""
        error = ""
        scope.launch {
            try { status = action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "文件传输失败"; status = "" }
            finally { transferring = false }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) transfer {
            val name = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull()?.takeIf(::safeName)
            }
            destination = if (stat?.regular == true) path else path.trimEnd('/') + "/" + name.orEmpty()
            upload = uri
            ""
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) transfer {
            val source = path
            val size = withBleFiles(peer) { it.stat(source) }.also { require(it.regular) }.size
            val link = if (needsFileWifi(size)) "Wi-Fi" else "蓝牙"
            status = "正在通过 $link 下载…"
            transferFile(context, peer, size) { files ->
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { stream ->
                    var done = 0L
                    files.readTo(source, size) {
                        stream.write(it)
                        done += it.size
                        status = "$link · 已下载 $done / $size B"
                    }
                }
            }
            "已导出 $size B"
        }
    }
    upload?.let { uri ->
        val target = destination
        val valid = target != startPath && validPath(target)
        AlertDialog(onDismissRequest = { upload = null }, title = { Text("上传文件") },
            text = {
                Column {
                    OutlinedTextField(destination, { destination = it }, label = { Text("设备目标路径") },
                        singleLine = true, isError = !valid)
                    Text("同名文件将在回读校验通过后被替换。")
                }
            },
            dismissButton = { TextButton(onClick = { upload = null }) { Text("取消") } },
            confirmButton = { TextButton(enabled = valid && !busy, onClick = {
                upload = null
                transfer {
                    status = "正在准备文件…"
                    val temp = File.createTempFile("upload-", ".tmp", context.cacheDir)
                    try {
                        val size = withContext(Dispatchers.IO) {
                            requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                                temp.outputStream().use { input.copyTo(it) }
                            }
                        }
                        val link = if (needsFileWifi(size)) "Wi-Fi" else "蓝牙"
                        status = "正在通过 $link 上传…"
                        transferFile(context, peer, size) { files ->
                            RandomAccessFile(temp, "r").use { source ->
                                files.writeAtomicFrom(target, size, { offset, count ->
                                    source.seek(offset)
                                    ByteArray(count).also { source.readFully(it) }
                                }) { done, total ->
                                    status = if (done == total) "正在回读校验…" else "$link · 已上传 $done / $total B"
                                }
                            }
                        }
                        retry++
                        "已上传并校验 $target"
                    } finally { temp.delete() }
                }
            }) { Text("确认上传") } })
    }
    fun up() { path = path.substringBeforeLast('/').ifEmpty { "/" } }
    BackHandler(enabled = path != startPath && !transferring) { up() }
    LaunchedEffect(path, cursor, retry) {
        loading = true
        try {
            val meta = stat ?: withBleFiles(peer) { it.stat(path) }.also { stat = it }
            when {
                meta.directory -> {
                    val page = withBleFiles(peer) { it.listPage(path, cursor) }
                    names = (names + page.names).distinct()
                    next = page.next
                }
                meta.regular -> {
                    val window = withBleFiles(peer) { it.readRange(path, cursor, 1539) }
                    bytes = window.copyOf(minOf(window.size, 1536))
                    previewText = blePreviewText(window, bytes.size, cursor > 0)
                    next = (cursor + bytes.size).takeIf { bytes.size == 1536 && (meta.size == 0L || it < meta.size) }
                }
                else -> error = "此条目是符号链接或特殊文件。"
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.localizedMessage ?: "读取失败" }
        finally { loading = false }
    }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("文件管理",
                Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            TextButton(enabled = !busy, onClick = { jump = path }) { Text("打开路径") }
        }
        Text("蓝牙浏览及传输，超过 64 KiB 自动使用 Wi-Fi", style = MaterialTheme.typography.bodySmall)
        SelectionContainer { Text(path, fontFamily = LocalDataFont.current) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = ::up, enabled = path != startPath && !transferring) { Text("上一级") }
            TextButton(onClick = { retry++ }, enabled = !busy) { Text("刷新") }
            TextButton(onClick = { importer.launch(arrayOf("*/*")) },
                enabled = !busy && (stat?.regular == true || stat?.directory == true)) { Text("上传") }
            if (stat?.regular == true) TextButton(enabled = !busy, onClick = {
                exporter.launch(path.substringAfterLast('/'))
            }) { Text("下载") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        if (stat?.directory == true) {
            LazyColumn(Modifier.fillMaxSize()) {
                items(names, key = { it }) { name ->
                    TextButton(enabled = !busy, onClick = { path = path.trimEnd('/') + "/" + name }, modifier = Modifier.fillMaxWidth()) {
                        Text(name, modifier = Modifier.fillMaxWidth())
                    }
                }
                if (next != null) item {
                    OutlinedButton(onClick = { cursor = next ?: cursor }, enabled = !busy) { Text("继续读取目录") }
                }
                if (!busy && names.isEmpty() && error.isEmpty()) item { Text("目录为空") }
            }
        } else if (stat?.regular == true) {
            if (stat!!.size in 1..8388608L && path.substringAfterLast('.').lowercase() in listOf("png", "jpg", "jpeg", "webp", "gif")) {
                var preview by remember(path, retry) { mutableStateOf(false) }
                var image by remember(path, retry) { mutableStateOf<android.graphics.Bitmap?>(null) }
                if (preview) LaunchedEffect(path, retry) {
                    try {
                        image = transferFile(context, peer, requireNotNull(stat).size) { fs ->
                            val data = fs.readFile(path, 8 shl 20)
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                            val side = maxOf(bounds.outWidth, bounds.outHeight)
                            require(side > 0) { "无法识别图片" }
                            var step = 1
                            while (side / step > 768) step *= 2
                            bounds.inJustDecodeBounds = false
                            bounds.inSampleSize = step
                            requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size, bounds))
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.localizedMessage ?: "读取图片失败"; preview = false }
                }
                if (!preview) OutlinedButton(enabled = !busy, onClick = { preview = true }) { Text("预览图片") }
                else image?.let { Image(it.asImageBitmap(), "文件图片预览", Modifier.fillMaxWidth().heightIn(max = 200.dp)) }
                    ?: LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Text("${stat!!.size} B · 偏移 $cursor B · 已读 ${bytes.size} B")
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { cursor = (cursor - 1536).coerceAtLeast(0) }, enabled = !busy && cursor > 0) { Text("上一段") }
                TextButton(onClick = { cursor = next ?: cursor }, enabled = !busy && next != null) { Text("下一段") }
                TextButton(onClick = { hex = !hex }) { Text(if (hex) "显示文本" else "十六进制") }
            }
            val lines = remember(bytes, previewText, hex) {
                if (hex) bytes.asList().chunked(16).map { row -> row.joinToString(" ") { "%02x".format(it.toInt() and 255) } }
                else previewText.lines()
            }
            SelectionContainer {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(lines) { Text(it, fontFamily = LocalDataFont.current,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.horizontalScroll(rememberScrollState())) }
                }
            }
        }
    }
}

internal fun blePreviewText(window: ByteArray, count: Int, skipCarried: Boolean): String {
    var first = 0
    var last = count
    fun continuation(i: Int) = window[i].toInt() and 0xc0 == 0x80
    if (skipCarried) while (first < count && continuation(first)) first++
    while (last < window.size && continuation(last)) last++
    return window.decodeToString(first, last)
}
