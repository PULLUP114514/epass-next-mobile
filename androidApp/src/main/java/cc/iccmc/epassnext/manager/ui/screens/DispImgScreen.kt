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
import cc.iccmc.epassnext.manager.ui.FileFailure
import cc.iccmc.epassnext.manager.ui.FileOperationError
import cc.iccmc.epassnext.manager.ui.components.DispImgCard
import cc.iccmc.epassnext.manager.ui.components.FloatingFileError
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
    val preview by viewModel.preview.collectAsState()

    var showBlePicker by rememberSaveable { mutableStateOf(false) }
    var cropUri by remember { mutableStateOf<Uri?>(null) }
    var pendingDelete by remember { mutableStateOf<String?>(null) }
    var thumbnailRetry by remember { mutableIntStateOf(0) }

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
        try {
            pickLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (e: Exception) {
            viewModel.onPickerError(e)
        }
    }

    Scaffold(
        snackbarHost = {
            error?.let { FloatingFileError(it.operation, it.path, it.reason, viewModel::clearError) }
        },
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
                        onClick = {
                            viewModel.refresh()
                            thumbnailRetry++
                        },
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

            if (!isRemoteAvailable) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("设备连接", style = MaterialTheme.typography.titleMedium)
                            Text("请通过蓝牙连接通行证。")
                            Button(shape = MaterialTheme.shapes.small, onClick = { showBlePicker = true }) { Text("选择蓝牙设备") }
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
                            text = if (error?.path == "/dispimg") "暂时无法显示扩列图，请刷新重试" else "设备上暂无扩列图",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Button(shape = MaterialTheme.shapes.small, onClick = ::pickImage, enabled = !busy) {
                            Text("选择图片裁剪并上传")
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(150.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(images, key = { it.name }) { info ->
                        val meta = cardMeta[info.name]
                        Column {
                            var failure by remember(thumbnailRetry) { mutableStateOf<FileFailure?>(null) }
                            key(if (meta == null) thumbnailRetry else null) {
                                DispImgCard(
                                    info = info,
                                    meta = meta,
                                    onLoadMeta = { failure = viewModel.loadCardMeta(info.name) },
                                    onPreview = { viewModel.openPreview(info.name) },
                                    onDelete = { pendingDelete = info.name },
                                    enabled = !busy,
                                )
                            }
                            if (meta == null) {
                                failure?.let { FileOperationError(it.operation, it.path, it.reason) }
                            }
                        }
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

    preview?.let {
        DispImgPreviewDialog(
            file = it.file,
            path = it.path,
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
    path: String,
    onDismiss: () -> Unit,
) {
    val decoded by produceState<Result<Drawable>?>(null, file.path) {
        value = withContext(Dispatchers.IO) {
            runCatching { ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) }
        }
    }
    val drawable = decoded?.getOrNull()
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
                    } else if (decoded == null) {
                        CircularProgressIndicator()
                    } else {
                        FileOperationError(
                            operation = "预览扩列图原图",
                            path = path,
                            reason = decoded?.exceptionOrNull()?.message ?: "无法解码原图",
                        )
                    }
                }
            }
        }
    }
}
