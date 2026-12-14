package cc.iccmc.epassnext.manager.ui.screens

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.widget.ImageView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cc.iccmc.epassnext.manager.model.MaterialResolution
import cc.iccmc.epassnext.manager.ui.components.DispImgCard
import cc.iccmc.epassnext.manager.ui.components.ImageCropDialog
import cc.iccmc.epassnext.manager.ui.components.TransferProgressIndicator
import cc.iccmc.epassnext.manager.viewmodel.DispImgViewModel
import cc.iccmc.epassnext.wireless.BlePicker
import cc.iccmc.epassnext.wireless.NextWireless
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DispImgScreen(viewModel: DispImgViewModel) {
    val uriContext = LocalContext.current
    val images by viewModel.images.collectAsState()
    val cardMeta by viewModel.cardMeta.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val isRemoteAvailable by viewModel.isRemoteAvailable.collectAsState()
    val error by viewModel.error.collectAsState()
    val activeTransfer by viewModel.activeTransfer.collectAsState()
    val previewFile by viewModel.previewFile.collectAsState()

    var showBlePicker by rememberSaveable { mutableStateOf(false) }
    var cropUri by remember { mutableStateOf<Uri?>(null) }
    var pendingDelete by remember { mutableStateOf<String?>(null) }

    val busy = isLoading || activeTransfer != null || NextWireless.busy

    if (showBlePicker) {
        BlePicker { showBlePicker = false }
    }

    val pickLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        cropUri = uri
    }

    fun pickImage() {
        pickLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("扩列图") },
                windowInsets = WindowInsets(0, 0, 0, 0),
                actions = {
                    IconButton(
                        enabled = isRemoteAvailable && !busy,
                        onClick = ::pickImage,
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "上传扩列图")
                    }
                    IconButton(
                        enabled = isRemoteAvailable && !busy,
                        onClick = { viewModel.refresh() },
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            activeTransfer?.let { transfer ->
                TransferProgressIndicator(progress = transfer)
            }

            if (isLoading && activeTransfer == null) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            error?.let { msg ->
                Snackbar(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    action = {
                        TextButton(onClick = { viewModel.clearError() }) {
                            Text("关闭")
                        }
                    }
                ) {
                    Text(msg)
                }
            }

            if (!isRemoteAvailable) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("设备连接", style = MaterialTheme.typography.titleMedium)
                            Text("请通过蓝牙连接通行证。")
                            Button(onClick = { showBlePicker = true }) { Text("选择蓝牙设备") }
                        }
                    }
                }
            } else if (images.isEmpty() && !isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "设备上暂无扩列图",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Button(onClick = ::pickImage, enabled = !busy) {
                            Text("选择图片裁剪并上传")
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(images, key = { it.name }) { info ->
                        DispImgCard(
                            info = info,
                            meta = cardMeta[info.name],
                            onLoadMeta = { viewModel.loadCardMeta(info.name) },
                            onPreview = { viewModel.openPreview(info.name) },
                            onDelete = { pendingDelete = info.name },
                            enabled = !busy,
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { name ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除扩列图？") },
            text = { Text("将从通行证删除 $name。") },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    viewModel.delete(name)
                }) { Text("删除") }
            },
        )
    }

    previewFile?.let { file ->
        DispImgPreviewDialog(
            file = file,
            onDismiss = { viewModel.closePreview() },
        )
    }

    cropUri?.let { uri ->
        ImageCropDialog(
            sourceUri = uri,
            initialResolution = MaterialResolution.R720,
            allowResolutionChange = false,
            allowFitAndRotate = true,
            confirmLabel = "上传",
            title = "裁剪扩列图",
            onDismiss = { cropUri = null },
            onConfirmTransform = { resolution, scale, x, y, rotationDegrees, fitFullImage ->
                cropUri = null
                viewModel.addCropped(
                    uriContext = uriContext,
                    uri = uri,
                    resolution = resolution,
                    scale = scale,
                    xFraction = x,
                    yFraction = y,
                    rotationDegrees = rotationDegrees,
                    fitFullImage = fitFullImage,
                )
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DispImgPreviewDialog(
    file: File,
    onDismiss: () -> Unit,
) {
    val drawable by produceState<Drawable?>(null, file.path) {
        value = withContext(Dispatchers.IO) {
            runCatching { ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) }.getOrNull()
        }
    }
    DisposableEffect(drawable) {
        val anim = drawable as? AnimatedImageDrawable
        anim?.start()
        onDispose { anim?.stop() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                TopAppBar(
                    title = { Text("扩列图预览") },
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    navigationIcon = {
                        TextButton(onClick = onDismiss) {
                            Text("关闭")
                        }
                    }
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val d = drawable
                    if (d != null) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                ImageView(ctx).apply {
                                    scaleType = ImageView.ScaleType.FIT_CENTER
                                }
                            },
                            update = { view ->
                                view.setImageDrawable(d)
                            },
                        )
                    } else {
                        Text("无法加载预览")
                    }
                }
            }
        }
    }
}
