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
    OutlinedButton(onClick = onClick, enabled = enabled && !NextWireless.busy) { Text(label) }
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
                    error = "请重新扫描配对二维码"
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
    AlertDialog(onDismissRequest = close, title = { Text("选择蓝牙设备") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (NextWireless.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            NextWireless.pairingPrompt?.let { prompt ->
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                    Text(prompt, Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Button(enabled = !NextWireless.busy, onClick = { action = PickerAction.Camera }, modifier = Modifier.fillMaxWidth()) {
                Text("扫码配对新设备")
            }
            NextWireless.nearby.forEach { target ->
                val tags = buildList {
                    if (target.rescue) add("[救援]")
                    if (target.pairable) add("[可配对]")
                }.joinToString(" ")
                val title = if (tags.isNotEmpty()) "${target.label} $tags" else target.label
                OutlinedButton(enabled = !NextWireless.busy, onClick = {
                    picked = true
                    NextWireless.connect(context, target)
                }, modifier = Modifier.fillMaxWidth()) {
                    val signal = target.rssi?.let { " · $it dBm" }.orEmpty()
                    Text("$title · ${target.device.address}$signal")
                }
            }
            if (error.isNotEmpty() || NextWireless.message.isNotEmpty()) Text(error.ifEmpty { NextWireless.message })
        }
    }, confirmButton = { TextButton(enabled = !NextWireless.busy, onClick = { action = PickerAction.Scan }) { Text("重新扫描") } },
    dismissButton = { TextButton(onClick = close) { Text("关闭") } })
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
    if (tool == "files" && session.connected) { DeviceFilesPage(); return }
    var releaseUri by remember { mutableStateOf<String?>(null) }
    var releaseName by remember { mutableStateOf("") }
    val pageScroll = rememberScrollState()
    val pageScope = rememberCoroutineScope()
    val source = rememberRepositorySource()
    Column(Modifier.fillMaxSize().verticalScroll(pageScroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (tool == "ota") Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("系统更新", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            RepositoryMenu(source, enabled = !session.busy)
        } else Text(when (tool) {
            "files" -> "文件管理"
            "uart-terminal" -> "无线终端"
            else -> "启动诊断"
        }, style = MaterialTheme.typography.headlineSmall)
        if (tool == "ota" && !session.connected) {
            Section("设备连接") {
                Text("请通过蓝牙连接通行证。")
                Button(onClick = { picker = true }) { Text("选择蓝牙设备") }
            }
        } else if (!session.connected) Button(onClick = { picker = true }) { Text("选择蓝牙设备") }
        if (tool == "boot-diagnostics") BootCaptureControls()
        if (tool == "ota") PackageControls(system = true, source = source,
            showProgress = { pageScope.launch { pageScroll.animateScrollTo(0) } }) { uri, name ->
            releaseUri = uri
            releaseName = name
        }
        if (tool == "ota" && session.connected) {
            OtaControls(releaseUri, releaseName)
            session.progress?.let { p -> Text("已接收 ${p.received} / ${p.total} B，已回读 ${p.durable} B") }
        }
        if (session.message.isNotBlank()) Text(session.message)
        if (session.busy && !BootCapture.active) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
@Composable
internal fun DiagnosticsDialog(close: () -> Unit) {
    var showBmc by remember { mutableStateOf(true) }
    var bmc by remember { mutableStateOf(byteArrayOf()) }
    var uart by remember { mutableStateOf(byteArrayOf()) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try {
            NextWireless.monitorDiagnostics { isBmc, packet ->
                val old = if (isBmc) bmc else uart
                val joined = old + packet
                val tail = if (joined.size <= 8192) joined else joined.copyOfRange(joined.size - 8192, joined.size)
                if (isBmc) bmc = tail else uart = tail
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "蓝牙订阅失败" }
    }
    val data = if (showBmc) bmc else uart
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
private fun OtaControls(releaseUri: String?, releaseName: String) {
    val session = NextWireless
    val context = LocalContext.current.applicationContext
    var target by rememberSaveable { mutableStateOf(OtaTarget.BMC) }
    var file by rememberSaveable { mutableStateOf<String?>(null) }
    var loader by rememberSaveable { mutableStateOf<String?>(null) }
    var fileName by rememberSaveable { mutableStateOf("") }
    var loaderName by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var wifi by rememberSaveable { mutableStateOf(true) }
    val useWifi = wifi
    val releaseZip = fileName.endsWith(".zip", ignoreCase = true)
    fun name(uri: Uri) = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment.orEmpty()
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { file = uri.toString(); fileName = name(uri) }
    }
    val loaderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { loader = uri.toString(); loaderName = name(uri) }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("写入${target.title}？") },
        text = { Text("${session.identity?.optString("device_id") ?: session.linkName}\n$fileName\n通过 ${if (useWifi) "Wi-Fi" else "BLE"} 写入，请保持设备供电。") },
        confirmButton = { TextButton(onClick = {
            confirm = false
            session.ota(context, target, Uri.parse(requireNotNull(file)), loader?.let(Uri::parse), useWifi, releaseZip)
        }) { Text("开始升级") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
    Section("固件升级") {
        Box {
            Action("升级目标 · ${target.title}") { menu = true }
            DropdownMenu(menu, { menu = false }) {
                OtaTarget.entries.filter { it != OtaTarget.LOADER }.forEach { item ->
                    DropdownMenuItem(text = { Text(item.title) }, onClick = { target = item; menu = false; file = null; fileName = "" })
                }
            }
        }
        if (releaseUri != null && file != releaseUri) {
            Action("使用上方发布包 · $releaseName") { file = releaseUri; fileName = releaseName }
        }
        Action(fileName.ifBlank { "选择固件镜像或系统 ZIP" }) { imagePicker.launch(arrayOf("*/*")) }
        if (releaseZip) Text("将核对平台、架构和镜像摘要。系统镜像自动配用包内的维护引导。")
        else if (target != OtaTarget.BMC) Action(loaderName.ifBlank { "选择维护用 u-boot.itb" }) { loaderPicker.launch(arrayOf("*/*")) }
        if (session.connected) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(wifi, { wifi = true }, { Text("Wi-Fi") }, enabled = !session.busy)
                FilterChip(!wifi, { wifi = false }, { Text("BLE") }, enabled = !session.busy)
            }
        }
        Action("通过 ${if (useWifi) "Wi-Fi" else "BLE"} 升级", file != null && (releaseZip || target == OtaTarget.BMC || loader != null)) { confirm = true }
        if (session.reboot != null) Action("启动新固件") { session.bootUpdated() }
    }
}
