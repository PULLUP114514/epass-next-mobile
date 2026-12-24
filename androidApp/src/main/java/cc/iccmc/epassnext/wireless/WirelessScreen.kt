package cc.iccmc.epassnext.wireless

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

@Composable
internal fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Action(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(shape = MaterialTheme.shapes.small, onClick = onClick, enabled = enabled && !NextWireless.busy) { Text(label) }
}

private enum class PickerAction { Scan, Camera, Pair }

@SuppressLint("MissingPermission")
@Composable
internal fun BlePicker(initialLink: String? = null, close: () -> Unit) {
    val context = LocalContext.current
    val previousDevice = remember { NextWireless.identity }
    var picked by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var action by rememberSaveable {
        mutableStateOf<PickerAction?>(if (initialLink == null) PickerAction.Scan else PickerAction.Pair)
    }
    var awaitingGrant by rememberSaveable { mutableStateOf(false) }
    // 配对票据只在内存中使用，不写入 Activity 的保存状态。
    var link by remember { mutableStateOf(initialLink) }
    val permissions = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        awaitingGrant = false
        if (result.isEmpty() || !result.values.all { it }) {
            action = null
            error = "扫描通行证需要附近设备权限"
        }
    }
    val scanQr = rememberLauncherForActivityResult(ScanContract()) { result ->
        link = result.contents ?: return@rememberLauncherForActivityResult
        action = PickerAction.Pair
    }
    LaunchedEffect(action, awaitingGrant, NextWireless.busy) {
        val next = action ?: return@LaunchedEffect
        if (awaitingGrant || NextWireless.busy) return@LaunchedEffect
        error = ""
        val missing = permissions.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            awaitingGrant = true
            grant.launch(missing.toTypedArray())
            return@LaunchedEffect
        }
        action = null
        when (next) {
            PickerAction.Scan -> NextWireless.scan(context)
            PickerAction.Camera -> scanQr.launch(
                ScanOptions()
                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt("扫描 ePass 屏幕上的蓝牙配对二维码")
                    .setBeepEnabled(false)
                    .setBarcodeImageEnabled(false)
            )
            PickerAction.Pair -> {
                val raw = link
                if (raw == null) {
                    error = "请重新扫描蓝牙配对二维码"
                } else {
                    picked = true
                    link = null
                    NextWireless.pairFromLink(context, raw)
                }
            }
        }
    }
    LaunchedEffect(picked, NextWireless.busy) {
        if (picked && NextWireless.connected && NextWireless.identity !== previousDevice && !NextWireless.busy) close()
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = close,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(12.dp).widthIn(max = 560.dp).fillMaxWidth(), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("选择蓝牙设备", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(enabled = !NextWireless.busy, onClick = { action = PickerAction.Scan }) { Text("重新扫描") }
                    TextButton(onClick = close) { Text("关闭") }
                }
                val listScroll = rememberScrollState()
                LaunchedEffect(NextWireless.pairingPrompt, NextWireless.pairing.running) {
                    if (NextWireless.pairing.running) listScroll.scrollTo(0)
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(listScroll),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (NextWireless.pairing.running) LinearProgressIndicator(Modifier.fillMaxWidth())
                    NextWireless.pairingPrompt?.let { prompt ->
                        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                            Text(prompt, Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Button(shape = MaterialTheme.shapes.small, enabled = !NextWireless.busy, onClick = { action = PickerAction.Camera }, modifier = Modifier.fillMaxWidth()) {
                        Text("扫码配对新设备")
                    }
                    NextWireless.nearby.forEach { target ->
                        val tags = buildList {
                            if (target.rescue) add("[救援]")
                            if (target.connectable && target.pairable) add("[可配对]")
                        }.joinToString(" ")
                        val title = if (tags.isNotEmpty()) "${target.label} $tags" else target.label
                        OutlinedButton(shape = MaterialTheme.shapes.small, enabled = target.selectable && !NextWireless.busy, onClick = {
                            picked = true
                            NextWireless.connect(context, target)
                        }, modifier = Modifier.fillMaxWidth()) {
                            val signal = target.rssi?.let { " · $it dBm" }.orEmpty()
                            Text("$title · ${target.device.address}$signal")
                        }
                    }
                    val feedback = error.ifEmpty { NextWireless.pairing.message }
                    if (feedback.isNotEmpty()) Text(feedback)
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("配对新设备时，请在通行证上选择「设置 → 连接与设备 → 蓝牙与设备 → 配对新设备」，再用手机扫码或重新扫描。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun WirelessToolPage(tool: String, back: () -> Unit) {
    var picker by rememberSaveable { mutableStateOf(false) }
    if (picker) BlePicker { picker = false }
    var showedTerminal by remember { mutableStateOf(false) }
    if (tool == "uart-terminal" && (NextWireless.connected || showedTerminal)) {
        SideEffect { showedTerminal = true }
        WirelessTerminalPage(back)
        return
    }
    val session = NextWireless
    if (tool == "files") { DeviceFilesPage(); return }
    val pageScroll = rememberScrollState()
    val pageScope = rememberCoroutineScope()
    val source = rememberRepositorySource()
    Column(Modifier.fillMaxSize().verticalScroll(pageScroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (tool == "ota") {
            PackageControls(system = true, source = source,
                showProgress = { pageScope.launch { pageScroll.animateScrollTo(0) } })
            return@Column
        }
        Text(when (tool) {
            "files" -> "文件管理"
            "uart-terminal" -> "无线终端"
            else -> "启动诊断"
        }, style = MaterialTheme.typography.headlineSmall)
        if (!session.connected) Button(shape = MaterialTheme.shapes.small, onClick = { picker = true }) { Text("选择蓝牙设备") }
        if (tool == "boot-diagnostics") BootCaptureControls()
    }
}
internal class DiagnosticTail(val bytes: ByteArray = byteArrayOf(), val trimmed: Boolean = false) {
    fun append(packet: ByteArray): DiagnosticTail {
        val joined = bytes + packet
        return if (joined.size <= 8192) DiagnosticTail(joined, trimmed)
        else DiagnosticTail(joined.copyOfRange(joined.size - 8192, joined.size), true)
    }
}

@Composable
internal fun DiagnosticsDialog(close: () -> Unit) {
    var lost by remember { mutableLongStateOf(0L) }
    var showBmc by remember { mutableStateOf(true) }
    var bmc by remember { mutableStateOf(DiagnosticTail()) }
    var uart by remember { mutableStateOf(DiagnosticTail()) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try {
            NextWireless.monitorDiagnostics({ lost = it }) { isBmc, packet ->
                if (isBmc) bmc = bmc.append(packet) else uart = uart.append(packet)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "蓝牙订阅失败" }
    }
    val tail = if (showBmc) bmc else uart
    val data = tail.bytes
    val scroll = rememberScrollState()
    LaunchedEffect(data, showBmc) { scroll.scrollTo(scroll.maxValue) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("蓝牙实时诊断") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(showBmc, { showBmc = true }, { Text("BMC 日志") })
                    FilterChip(!showBmc, { showBmc = false }, { Text("APP 串口") })
                }
                if (lost > 0) Text("蓝牙诊断队列已溢出，丢失 $lost 个通知，日志不完整",
                    color = MaterialTheme.colorScheme.error)
                if (tail.trimmed) Text("当前页面仅显示最近 8192 字节", style = MaterialTheme.typography.bodySmall)
                if (error.isNotEmpty()) Text(error)
                SelectionContainer {
                    Text(if (data.isEmpty()) "等待设备输出…" else data.decodeToString(),
                        Modifier.fillMaxWidth().height(260.dp).verticalScroll(scroll), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("结束订阅") } }
    )
}

@Composable
internal fun OtaControls() {
    val session = NextWireless
    val context = LocalContext.current.applicationContext
    var target by rememberSaveable { mutableStateOf(OtaTarget.BMC) }
    var file by rememberSaveable { mutableStateOf<String?>(null) }
    var fileName by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var wifi by rememberSaveable { mutableStateOf(true) }
    val useWifi = wifi
    fun name(uri: Uri) = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment.orEmpty()
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { file = uri.toString(); fileName = name(uri) }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("写入${target.title}？") },
        text = { Text("${session.identity?.optString("device_id") ?: session.linkName}\n$fileName\n通过 ${if (useWifi) "Wi-Fi" else "蓝牙"} 写入，请保持设备供电。上次未提交的 BMC 暂存将被清除。") },
        confirmButton = { TextButton(enabled = !session.firmwarePending && !session.busy, onClick = {
            confirm = false
            session.ota(context, target, Uri.parse(requireNotNull(file)), useWifi)
        }) { Text("开始升级") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
    Section("单镜像救援") {
        Box {
            Action("升级目标 · ${target.title}") { menu = true }
            DropdownMenu(menu, { menu = false }) {
                OtaTarget.entries.forEach { item ->
                    DropdownMenuItem(text = { Text(item.title) }, onClick = { target = item; menu = false; file = null; fileName = "" })
                }
            }
        }
        Action(fileName.ifBlank { "选择单个固件镜像" }) { imagePicker.launch(arrayOf("*/*")) }
        if (session.connected) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(wifi, { wifi = true }, { Text("Wi-Fi") }, enabled = !session.busy)
                FilterChip(!wifi, { wifi = false }, { Text("蓝牙") }, enabled = !session.busy)
            }
        }
        Action("通过 ${if (useWifi) "Wi-Fi" else "蓝牙"} 升级", file != null && !session.firmwarePending) { confirm = true }
        if (session.reboot != null) Action("启动新固件") { session.bootUpdated() }
    }
}
