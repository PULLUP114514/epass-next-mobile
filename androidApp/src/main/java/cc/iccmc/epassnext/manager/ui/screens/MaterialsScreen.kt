package cc.iccmc.epassnext.manager.ui.screens

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import cc.iccmc.epassnext.wireless.BlePicker
import cc.iccmc.epassnext.wireless.NextWireless
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.model.MaterialStorage
import cc.iccmc.epassnext.manager.model.RemoteLoadProgress
import cc.iccmc.epassnext.manager.model.RemoteMaterialInfo
import cc.iccmc.epassnext.manager.ui.FileOperationError
import cc.iccmc.epassnext.manager.ui.components.*
import cc.iccmc.epassnext.manager.viewmodel.MaterialsViewModel

private enum class MaterialTab(val label: String) {
    Local("本机"),
    Remote("通行证"),
    Online("在线")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MaterialsScreen(
    viewModel: MaterialsViewModel,
    onCreateMaterial: () -> Unit
) {
    val localMaterials by viewModel.localMaterials.collectAsState()
    val remoteMaterials by viewModel.remoteMaterials.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val remoteLoadProgress by viewModel.remoteLoadProgress.collectAsState()
    val isRemoteAvailable by viewModel.isRemoteAvailable.collectAsState()
    val error by viewModel.error.collectAsState()
    val activeTransfer by viewModel.activeTransfer.collectAsState()
    val batch = viewModel.batch
    var pickForSend by remember { mutableStateOf(false) }
    fun sendSelection() {
        if (NextWireless.connected) batch.send() else pickForSend = true
    }
    if (pickForSend) BlePicker {
        pickForSend = false
        if (NextWireless.connected) batch.send()
    }

    var selectedTab by rememberSaveable { mutableStateOf(MaterialTab.Local) }
    BackHandler(enabled = selectedTab == MaterialTab.Local && batch.selecting && !batch.running && !pickForSend) {
        batch.leaveSelection()
    }

    val tabs = remember(isRemoteAvailable) {
        buildList {
            add(MaterialTab.Local)
            if (isRemoteAvailable) add(MaterialTab.Remote)
            add(MaterialTab.Online)
        }
    }

    LaunchedEffect(isRemoteAvailable) {
        if (!isRemoteAvailable && selectedTab == MaterialTab.Remote) {
            selectedTab = MaterialTab.Local
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.importZip(it) }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        uri?.let { targetUri ->
            // Will be set by the menu action
            pendingExportUuid?.let { uuid ->
                viewModel.exportZip(uuid, targetUri)
                pendingExportUuid = null
            }
        }
    }

    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.shareIntent.collect { sendIntent ->
            context.startActivity(
                Intent.createChooser(sendIntent, "分享素材")
            )
        }
    }

    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val wide = config.screenWidthDp >= 640 && config.screenWidthDp > config.screenHeightDp
    val tabBar: @Composable () -> Unit = {
        PrimaryTabRow(selectedTabIndex = tabs.indexOf(selectedTab).coerceAtLeast(0)) {
            tabs.forEach { tab ->
                Tab(
                    selected = selectedTab == tab,
                    onClick = { selectedTab = tab },
                    text = { Text(tab.label) }
                )
            }
        }
    }
    Scaffold(
        snackbarHost = {
            error?.let { FloatingFileError(it.operation, it.path, it.reason, viewModel::clearError) }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            val actions: @Composable RowScope.() -> Unit = {
                if (selectedTab == MaterialTab.Remote) TextButton(onClick = viewModel::rescanDevice,
                    enabled = !isLoading && !batch.running) { Text("重扫") }
                TextButton(onClick = onCreateMaterial) {
                    Text("新建")
                }
                TextButton(onClick = {
                    importLauncher.launch(
                        arrayOf(
                            "application/zip",
                            "application/x-zip-compressed",
                            "application/x-zip",
                            "application/octet-stream",
                            "*/*"
                        )
                    )
                }) {
                    Text("导入")
                }
                IconButton(onClick = {
                    if (selectedTab == MaterialTab.Online) viewModel.refreshCatalog()
                    else viewModel.refreshLocal()
                    if (selectedTab != MaterialTab.Online && isRemoteAvailable) {
                        viewModel.refreshRemote()
                    }
                }) {
                    Icon(Icons.Default.Refresh, contentDescription = "刷新")
                }
            }
            if (wide) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { tabBar() }
                    actions()
                }
            } else {
                TopAppBar(
                    title = { Text("素材管理") },
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    actions = actions
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            // Transfer progress
            activeTransfer?.let { transfer ->
                TransferProgressIndicator(progress = transfer)
            }

            // Loading indicator：设备素材是边读边上屏的，这里给出读到第几条
            val loadProgress = remoteLoadProgress
            if (loadProgress != null) {
                val fraction = loadProgress.fraction
                if (fraction == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Text(
                    text = describeRemoteLoad(loadProgress),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            } else if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (!wide) tabBar()

            if (selectedTab == MaterialTab.Local && batch.selecting)
                MaterialSelection(batch, localMaterials, ::sendSelection)
            when (selectedTab) {
                MaterialTab.Local -> LocalMaterialList(
                    materials = localMaterials,
                    viewModel = viewModel,
                    sendSelection = ::sendSelection,
                    exportLauncher = exportLauncher
                )
                MaterialTab.Remote -> RemoteMaterialList(
                    materials = remoteMaterials,
                    viewModel = viewModel,
                    loading = isLoading || remoteLoadProgress != null
                )
                MaterialTab.Online -> OnlineMaterialsTab(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f),
                    viewModel = viewModel
                )
            }
        }
    }
}

@Composable
internal fun LocalMaterialList(
    materials: List<MaterialInfo>,
    viewModel: MaterialsViewModel,
    sendSelection: () -> Unit,
    exportLauncher: androidx.activity.result.ActivityResultLauncher<String>,
) {
    val batch = viewModel.batch
    var previewUuid by rememberSaveable { mutableStateOf<String?>(null) }
    var fileInfoUuid by rememberSaveable { mutableStateOf<String?>(null) }
    previewUuid?.let { uuid ->
        materials.firstOrNull { it.uuid == uuid }?.let { info ->
            LocalMaterialPreviewDialog(info, viewModel) { previewUuid = null }
        }
    }
    fileInfoUuid?.let { uuid ->
        materials.firstOrNull { it.uuid == uuid }?.let { info ->
            MaterialFileInfoDialog(info) { fileInfoUuid = null }
        }
    }
    var pendingSendUuid by rememberSaveable { mutableStateOf<String?>(null) }
    pendingSendUuid?.let { uuid ->
        materials.firstOrNull { it.uuid == uuid }?.let { info ->
            MaterialSendDialog(
                info = info,
                onDismiss = { pendingSendUuid = null },
                onSend = { target ->
                    pendingSendUuid = null
                    batch.startSelection(info, target)
                    sendSelection()
                }
            )
        }
    }

    if (materials.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "暂无本机素材\n点右上角「导入」选择素材 ZIP",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(288.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!batch.selecting) item(span = { GridItemSpan(maxLineSpan) }) {
            Text("长按素材可多选发送", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(materials, key = { it.uuid }) { info ->
            val item = batch.items.firstOrNull { it.uuid == info.uuid }
            val menuItems = buildList {
                add(MaterialMenuItem("发送到设备") { pendingSendUuid = info.uuid })
                add(MaterialMenuItem("预览") { previewUuid = info.uuid })
                add(MaterialMenuItem("文件信息") { fileInfoUuid = info.uuid })
                add(
                    MaterialMenuItem("导出 zip") {
                        pendingExportUuid = info.uuid
                        exportLauncher.launch("${info.name}.zip")
                    }
                )
                add(
                    MaterialMenuItem("分享") {
                        viewModel.shareZip(info.uuid, info.name)
                    }
                )
                add(MaterialMenuItem("删除") { viewModel.deleteLocal(info.uuid) })
            }

            Column {
                MaterialCard(
                    info = info,
                    iconFile = viewModel.localIconFile(info),
                    menuItems = menuItems,
                    checked = if (batch.selecting) item != null else null,
                    interactionEnabled = !batch.selecting || batch.canEditSelection,
                    onClick = { if (batch.selecting) batch.select(info) else previewUuid = info.uuid },
                    onLongClick = { if (batch.selecting) batch.select(info) else batch.startSelection(info) },
                    badges = listOfNotNull(when {
                        !batch.selecting || item == null -> null
                        item.uploaded -> "已发送"
                        batch.currentItem?.uuid == info.uuid -> "传输中"
                        else -> null
                    }),
                )
                if (batch.selecting) item?.error?.let { FileOperationError(it.operation, it.path, it.reason) }
            }
        }
    }
}

@Composable
private fun MaterialSendDialog(
    info: MaterialInfo,
    onDismiss: () -> Unit,
    onSend: (MaterialStorage) -> Unit
) {
    var target by rememberSaveable(info.uuid) { mutableStateOf(MaterialStorage.NAND) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择上传位置") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(info.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                Column(Modifier.selectableGroup()) {
                    MaterialStorage.entries.forEach { storage ->
                        val selected = target == storage
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(selected, role = Role.RadioButton, onClick = { target = storage }),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(storage.displayLabel)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSend(target) }) { Text("发送") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun RemoteMaterialList(
    materials: List<RemoteMaterialInfo>,
    viewModel: MaterialsViewModel,
    loading: Boolean
) {
    if (materials.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                // 列表是逐条长出来的，读第一条之前别急着说“暂无素材”
                text = if (loading) "正在读取设备素材…" else "设备上暂无素材",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(288.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(materials, key = { it.listKey }) { remote ->
            LaunchedEffect(remote.listKey, remote.iconVersion, remote.iconFile) { viewModel.loadVisibleThumbnail(remote) }
            MaterialCard(
                info = remote.info,
                iconFile = remote.iconFile,
                badges = listOf(remote.storage.displayLabel),
                menuItems = listOf(
                    MaterialMenuItem("下载到本机") {
                        viewModel.downloadFromDevice(remote)
                    },
                    MaterialMenuItem("删除") {
                        viewModel.deleteRemote(remote)
                    }
                )
            )
        }
    }
}

@Composable
private fun MaterialFileInfoDialog(
    info: MaterialInfo,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                Text(
                    text = info.name,
                    style = MaterialTheme.typography.headlineSmall
                )
                Spacer(modifier = Modifier.height(8.dp))

                FileInfoRow("UUID", info.uuid)
                FileInfoRow("描述", info.description)
                FileInfoRow("屏幕", info.screen)
                if (info.iconRelativePath != null) {
                    FileInfoRow("图标", info.iconRelativePath)
                }

                if (info.files.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "文件列表",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    info.files.forEach { file ->
                        Text(
                            text = "${file.name} (${formatFileSize(file.size)})",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("关闭")
                }
            }
        }
    }
}

@Composable
private fun FileInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
    ) {
        Text(
            text = "$label: ",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun describeRemoteLoad(progress: RemoteLoadProgress): String = when (progress.phase) {
    RemoteLoadProgress.Phase.LIST -> progress.label
    RemoteLoadProgress.Phase.META ->
        "读取素材 ${progress.done}/${progress.total} ${progress.label}"
    RemoteLoadProgress.Phase.ICON ->
        "加载图标 ${progress.done}/${progress.total} ${progress.label}"
}

// Module-level variable for export launcher callback
private var pendingExportUuid: String? = null
