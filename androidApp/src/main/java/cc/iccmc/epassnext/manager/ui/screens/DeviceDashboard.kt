package cc.iccmc.epassnext.manager.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cc.iccmc.epassnext.design.DeviceIdentity
import cc.iccmc.epassnext.manager.MainActivity
import cc.iccmc.epassnext.manager.ui.theme.LocalNextPalette
import cc.iccmc.epassnext.wireless.NextWireless
import cc.iccmc.epassnext.wireless.BlePicker
import cc.iccmc.epassnext.wireless.DiagnosticsDialog
import androidx.compose.runtime.saveable.rememberSaveable

@Composable
internal fun ForgetBondButton(deviceId: String, enabled: Boolean, onConfirm: () -> Unit) {
    var confirming by remember(deviceId) { mutableStateOf(false) }
    TextButton(enabled = enabled && deviceId.isNotBlank(), onClick = { confirming = true }) {
        Text("忘记绑定")
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("忘记此设备的绑定？") },
        text = { Text("将断开与 $deviceId 的连接，并清除本机保存的绑定。下次连接时需要重新配对。") },
        confirmButton = {
            TextButton(enabled = enabled, onClick = {
                confirming = false
                onConfirm()
            }) { Text("确认忘记") }
        },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } },
    )
}

@Composable
fun HomeScreen(
    onTools: () -> Unit, onSettings: () -> Unit, onFiles: () -> Unit,
    onLogo: () -> Unit, onOta: () -> Unit, onWirelessTerminal: () -> Unit,
) {
    val activity = LocalContext.current as MainActivity
    val palette = LocalNextPalette.current
    val colors = MaterialTheme.colorScheme
    val device = NextWireless.identity
    var picker by rememberSaveable { mutableStateOf(false) }
    var renameDialog by rememberSaveable { mutableStateOf(false) }
    var renameInput by rememberSaveable { mutableStateOf("") }
    if (renameDialog) {
        AlertDialog(
            onDismissRequest = { renameDialog = false },
            title = { Text("修改蓝牙别名") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("自定义名称（最多 32 字节 UTF-8，留空恢复默认）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    renameDialog = false
                    NextWireless.renameDevice(activity, renameInput)
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renameDialog = false }) { Text("取消") } }
        )
    }
    var castDialog by rememberSaveable { mutableStateOf(false) }
    var pickForCast by rememberSaveable { mutableStateOf(false) }
    var castInput by rememberSaveable { mutableStateOf(false) }
    if (castDialog) AlertDialog(
        onDismissRequest = { castDialog = false },
        title = { Text("手机投屏") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("投屏会使用通行证的 Wi-Fi 热点。请先回到通行证主界面。")
                Row(Modifier.fillMaxWidth().clickable { castInput = !castInput }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = castInput, onCheckedChange = null)
                    Spacer(Modifier.width(10.dp))
                    Text("投屏时使用蓝牙键鼠")
                }
                if (castInput) Text("开始共享后才连接键鼠，首次使用需确认系统配对。停止投屏时自动断开键鼠。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = !NextWireless.busy, onClick = {
            castDialog = false
            if (device != null) NextWireless.launchManagedCast(activity, castInput)
            else { pickForCast = true; picker = true }
        }) { Text(if (device == null) "选择设备" else "开始投屏") } },
        dismissButton = { TextButton(onClick = { castDialog = false }) { Text("取消") } },
    )
    if (picker) BlePicker {
        picker = false
        if (pickForCast && NextWireless.connected) NextWireless.launchManagedCast(activity, castInput)
        pickForCast = false
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 540.dp && maxWidth > maxHeight
        val panelWidth = (maxWidth * 0.36f).coerceIn(280.dp, 380.dp)
        val columns = if (maxWidth - panelWidth >= 460.dp) 2 else 1
        val tileHeight = ((maxHeight - 48.dp) / 4).coerceIn(68.dp, 100.dp)
        val heading: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(width = 4.dp, height = 18.dp).background(Color(palette.action)))
                Spacer(Modifier.width(8.dp))
                Text("设备管理", style = MaterialTheme.typography.titleMedium)
            }
        }
        val panel: @Composable (Modifier) -> Unit = { modifier ->
            Surface(modifier, shape = MaterialTheme.shapes.medium, color = colors.surface,
                border = BorderStroke(1.dp, colors.outlineVariant)) {
                Column(Modifier.fillMaxWidth().padding(if (wide) 12.dp else 16.dp)) {
                    if (wide) heading()
                    val details = if (wide) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier
                    Column(details.fillMaxWidth(), verticalArrangement = Arrangement.Center) {
                        val connections = buildList {
                            if (NextWireless.connected) add("蓝牙")
                            if (NextWireless.current != null) add("Wi-Fi")
                        }
                        val status = if (connections.isNotEmpty()) connections.joinToString(" · ") + " 已连接"
                            else "尚未连接设备"
                        if (wide && device != null) {
                            Text(status, style = MaterialTheme.typography.labelLarge, color = colors.primary)
                        } else {
                            DeviceIdentity(palette, status)
                        }
                        val deviceMessage = NextWireless.deviceStatus.message
                        if (deviceMessage.isNotBlank()) Text(deviceMessage, style = MaterialTheme.typography.bodySmall)
                        device?.let {
                            if (NextWireless.deviceAlias.isNotBlank()) {
                                Text(NextWireless.deviceAlias, style = MaterialTheme.typography.titleMedium)
                            }
                            Text(listOf(it.optString("model"), it.optString("platform")).filter { v -> v.isNotBlank() && v != "unknown" }
                                .joinToString(" · "), style = MaterialTheme.typography.titleSmall)
                            Text(NextWireless.battery, style = MaterialTheme.typography.bodyMedium)
                            Text("${it.optString("device_id")} · BMC ${it.optString("bmc_version")}", style = MaterialTheme.typography.bodySmall)
                            if (NextWireless.automaticClock.isNotBlank()) Text(NextWireless.automaticClock, style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(enabled = !NextWireless.busy, onClick = {
                                    renameInput = NextWireless.deviceAlias
                                    renameDialog = true
                                }) { Text("改名") }
                                val deviceId = it.optString("device_id")
                                ForgetBondButton(deviceId, enabled = !NextWireless.busy) {
                                    if (!NextWireless.busy && NextWireless.identity?.optString("device_id") == deviceId) {
                                        NextWireless.forgetLocalBond(activity)
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(if (wide) 8.dp else 12.dp))
                    HorizontalDivider(color = colors.outlineVariant)
                    Spacer(Modifier.height(if (wide) 8.dp else 12.dp))
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { picker = true }, enabled = !NextWireless.busy,
                            contentPadding = if (wide) PaddingValues(8.dp) else ButtonDefaults.ContentPadding,
                            modifier = if (wide && device != null) Modifier.weight(1.25f).heightIn(min = 48.dp)
                                else Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.medium,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(palette.action), contentColor = Color(palette.actionText))) {
                            Icon(Icons.Outlined.Bluetooth, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (device == null) "无线连接" else "选择蓝牙设备")
                        }
                        if (device != null) {
                            OutlinedButton(
                                onClick = NextWireless::disconnect,
                                enabled = !NextWireless.busy,
                                contentPadding = if (wide) PaddingValues(8.dp) else ButtonDefaults.ContentPadding,
                                modifier = if (wide) Modifier.weight(1f).heightIn(min = 48.dp)
                                    else Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                shape = MaterialTheme.shapes.medium
                            ) {
                                Icon(Icons.Outlined.LinkOff, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("断开连接")
                            }
                        }
                    }
                }
            }
        }
        val tools: @Composable () -> Unit = {
            FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = if (wide) columns else 1,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(if (wide) 8.dp else 0.dp)) {
                val tile = if (wide) Modifier.weight(1f).heightIn(min = tileHeight) else null
                ToolRow(Icons.Outlined.Settings, "ePass 设置", "显示、播放、时间和网络", tile = tile, action = onSettings)
                val castDetail = NextWireless.castMessage.takeIf { device != null && it.isNotBlank() }
                ToolRow(Icons.Outlined.Cast, "手机投屏", castDetail ?: "将手机画面传到 Next", tile = tile) { castDialog = true }
                ToolRow(Icons.Outlined.FolderOpen, "文件管理", "蓝牙浏览，大文件自动使用 Wi-Fi", tile = tile, action = onFiles)
                ToolRow(Icons.Outlined.Wallpaper, "开机 Logo", "预览、设置或恢复启动图", tile = tile, action = onLogo)
                ToolRow(Icons.Outlined.SystemUpdateAlt, "系统更新", "查看固件版本，升级系统和预装组件", tile = tile, action = onOta)
                ToolRow(Icons.Outlined.Terminal, "无线终端", "通过蓝牙收发 APP 串口", tile = tile, action = onWirelessTerminal)
                ToolRow(Icons.Outlined.Build, "调试工具", "设备控制、实时日志和诊断采集", tile = tile, action = onTools)
                ManagerUpdateRow(activity.managerUpdates.updates, tile = tile,
                    allowReminder = !picker && !renameDialog && !castDialog && !NextWireless.busy)
            }
        }
        if (wide) {
            Row(Modifier.fillMaxSize().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                panel(Modifier.width(panelWidth).fillMaxHeight())
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { tools() }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                heading()
                panel(Modifier.fillMaxWidth())
                tools()
            }
        }
    }
}

@Composable
fun DebugToolsScreen(onBack: () -> Unit, onNetwork: () -> Unit, onBootCapture: () -> Unit) {
    var logs by rememberSaveable { mutableStateOf(false) }
    if (logs) DiagnosticsDialog { logs = false }
    val device = NextWireless.identity
    var picker by rememberSaveable { mutableStateOf(false) }
    if (picker) BlePicker { picker = false }
    var power by remember(device) { mutableStateOf<Pair<String, String>?>(null) }
    power?.let { (name, cmd) ->
        val effect = when (cmd) {
            "app-poweroff" -> "关机后蓝牙会断开，需按设备电源键再开机。"
            else -> "设备会重新启动。"
        }
        AlertDialog(onDismissRequest = { power = null }, title = { Text(name) },
            text = { Text("对 ${device?.optString("device_id")} 执行「$name」？\n$effect") },
            confirmButton = { TextButton(onClick = {
                power = null
                NextWireless.powerAction(cmd)
            }) { Text("确认") } },
            dismissButton = { TextButton(onClick = { power = null }) { Text("取消") } })
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("调试工具", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onBack) { Text("返回") }
        }
        if (device == null) OutlinedButton(shape = MaterialTheme.shapes.small, onClick = { picker = true }) {
            Text("选择蓝牙设备")
        }
        Text("设备控制", style = MaterialTheme.typography.titleMedium)
        val canControl = device != null && !NextWireless.busy
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("关机" to "app-poweroff", "重启" to "reset", "正常启动" to "boot").forEach { pair ->
                OutlinedButton(shape = MaterialTheme.shapes.small, onClick = { power = pair }, enabled = canControl) {
                    Text(pair.first)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(enabled = canControl, onClick = {
                NextWireless.performDebug("正在读取状态…") { NextWireless.command("power-status"); "设备状态已更新" }
            }) { Text("更新状态") }
            TextButton(enabled = canControl, onClick = { NextWireless.syncClock() }) { Text("强制校时") }
            if (device != null) TextButton(enabled = canControl, onClick = {
                NextWireless.disconnect()
                NextWireless.debugStatus.message = "蓝牙已断开"
            }) { Text("断开连接") }
        }
        if (NextWireless.debugStatus.message.isNotBlank()) Text(NextWireless.debugStatus.message, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
        ToolRow(Icons.Outlined.ReceiptLong, "实时日志", "查看 BMC 日志和 APP 串口") {
            if (device == null) picker = true else if (!NextWireless.busy) logs = true
        }
        ToolRow(Icons.Outlined.Assignment, "诊断采集", "复位 APP 并记录双路启动日志", action = onBootCapture)
        ToolRow(Icons.Outlined.Wifi, "网络配置", "配置局域网或验证管理连接", action = onNetwork)
        var details by remember(device) { mutableStateOf("") }
        ToolRow(Icons.Outlined.Info, "设备信息", "读取 Linux 设备信息") {
            if (device == null) picker = true else NextWireless.performDebug("正在读取设备信息…") {
                details = cc.iccmc.epassnext.wireless.withBleFiles(device) { org.json.JSONObject(it.deviceInfo()).toString(2) }
                "已读取设备信息"
            }
        }
        if (details.isNotBlank()) androidx.compose.foundation.text.selection.SelectionContainer { Text(details) }
    }
}

@Composable
internal fun ToolRow(icon: ImageVector, title: String, detail: String, badge: Boolean = false,
    tile: Modifier? = null, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    if (tile != null) {
        Column(tile.background(colors.surface).clickable(onClick = action)
            .padding(horizontal = 9.dp, vertical = 8.dp), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(20.dp), tint = colors.primary)
                Spacer(Modifier.width(8.dp))
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (badge) Badge(containerColor = colors.error)
                Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
            }
            Spacer(Modifier.height(4.dp))
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        return
    }
    HorizontalDivider(color = colors.outlineVariant)
    Row(Modifier.fillMaxWidth().clickable(onClick = action).heightIn(min = 58.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = colors.onSurface)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (badge) Badge(containerColor = colors.error)
        Icon(Icons.Outlined.ChevronRight, null, tint = colors.onSurfaceVariant)
    }
}
