package cc.iccmc.epassnext.manager.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cc.iccmc.epassnext.wireless.PackageConnection
import cc.iccmc.epassnext.wireless.rememberPackageConnection
import cc.iccmc.epassnext.manager.MainActivity
import cc.iccmc.epassnext.wireless.BlePicker
import cc.iccmc.epassnext.wireless.NextWireless
import cc.iccmc.epassnext.wireless.PackageControls
import cc.iccmc.epassnext.wireless.RepositoryMenu
import cc.iccmc.epassnext.wireless.rememberRepositorySource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppsScreen(connection: PackageConnection? = rememberPackageConnection()) {
    val incoming by MainActivity.pendingEppk.collectAsState()
    val connected = connection != null
    var online by rememberSaveable { mutableStateOf(false) }
    val source = rememberRepositorySource()
    var picker by rememberSaveable { mutableStateOf(false) }
    var command by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    if (picker) BlePicker { picker = false }
    LaunchedEffect(online) { scroll.scrollTo(0) }
    Scaffold(
        contentWindowInsets = WindowInsets(0,0,0,0),
        topBar = {
            TopAppBar(title = { Text("应用管理") }, windowInsets = WindowInsets(0,0,0,0), actions = {
                RepositoryMenu(source, enabled = !busy && !NextWireless.busy) { close ->
                    DropdownMenuItem(text = { Text("读取已安装应用") },
                        leadingIcon = { Icon(Icons.Outlined.Refresh, null) }, enabled = connected,
                        onClick = { close(); online = false; command = "catalog" })
                    DropdownMenuItem(text = { Text("选择 .eppk 应用包") },
                        leadingIcon = { Icon(Icons.Outlined.FolderOpen, null) },
                        onClick = { close(); online = false; command = "pick" })
                }
            })
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            PrimaryTabRow(selectedTabIndex = if (online) 1 else 0) {
                Tab(selected = !online, onClick = { online = false }, text = { Text("应用包") })
                Tab(selected = online, onClick = { online = true }, text = { Text("在线") })
            }
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!connected && !online) Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("设备连接", style = MaterialTheme.typography.titleMedium)
                        Text("请通过蓝牙连接通行证。")
                        Button(shape = MaterialTheme.shapes.small, onClick = { picker = true }) { Text("选择蓝牙设备") }
                    }
                }
                PackageControls(connection, system = false, source = source, online = online, command = command,
                    incoming = incoming, onConsumed = { MainActivity.pendingEppk.value = null; online = false },
                    onCommandHandled = { command = null }, onBusy = { busy = it })
            }
        }
    }
}
