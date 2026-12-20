package cc.iccmc.epassnext.manager.ui.components

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cc.iccmc.epassnext.manager.image.ImageCropper
import cc.iccmc.epassnext.manager.model.MaterialCropCalculator
import cc.iccmc.epassnext.manager.model.MaterialResolution
import cc.iccmc.epassnext.manager.ui.FileOperationError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class FitRect(val left: Float, val top: Float, val width: Float, val height: Float)

internal suspend fun selectedImageName(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.toString()
}

private fun fitRect(cw: Float, ch: Float, iw: Int, ih: Int): FitRect {
    if (iw <= 0 || ih <= 0 || cw <= 0f || ch <= 0f) return FitRect(0f, 0f, cw, ch)
    val scale = minOf(cw / iw, ch / ih)
    val w = iw * scale
    val h = ih * scale
    return FitRect((cw - w) / 2f, (ch - h) / 2f, w, h)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageCropDialog(
    sourceUri: Uri,
    initialResolution: MaterialResolution,
    allowResolutionChange: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (resolution: MaterialResolution, scale: Float, xFraction: Float, yFraction: Float) -> Unit,
) {
    ImageCropDialog(
        sourceUri = sourceUri,
        initialResolution = initialResolution,
        allowResolutionChange = allowResolutionChange,
        allowFitAndRotate = false,
        confirmLabel = "完成",
        onDismiss = onDismiss,
        onConfirmTransform = { res, scale, x, y, _, _ -> onConfirm(res, scale, x, y) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageCropDialog(
    sourceUri: Uri,
    initialResolution: MaterialResolution,
    allowResolutionChange: Boolean,
    allowFitAndRotate: Boolean,
    confirmLabel: String = "完成",
    title: String = "裁剪图片",
    onDismiss: () -> Unit,
    onConfirmTransform: (
        resolution: MaterialResolution,
        scale: Float,
        xFraction: Float,
        yFraction: Float,
        rotationDegrees: Int,
        fitFullImage: Boolean,
    ) -> Unit,
) {
    val context = LocalContext.current
    var rotationDegrees by remember(sourceUri) { mutableIntStateOf(0) }
    val loadedResult by produceState<Result<ImageCropper.Loaded>?>(null, sourceUri, rotationDegrees) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching {
                val base = ImageCropper.load(context, sourceUri)
                if (rotationDegrees == 0) base else {
                    try {
                        ImageCropper.rotate(base, rotationDegrees)
                    } finally {
                        base.bitmap.recycle()
                    }
                }
            }
        }
    }

    var scale by remember(sourceUri) { mutableFloatStateOf(1f) }
    var xFraction by remember(sourceUri) { mutableFloatStateOf(0.5f) }
    var yFraction by remember(sourceUri) { mutableFloatStateOf(0.5f) }
    var fitFullImage by remember(sourceUri) { mutableStateOf(false) }
    var resolution by remember(sourceUri) { mutableStateOf(initialResolution) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                TopAppBar(
                    title = { Text(title) },
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    navigationIcon = {
                        TextButton(onClick = onDismiss) { Text("取消") }
                    },
                    actions = {
                        val loaded = loadedResult?.getOrNull()
                        TextButton(
                            enabled = loaded != null,
                            onClick = {
                                onConfirmTransform(resolution, scale, xFraction, yFraction, rotationDegrees, fitFullImage)
                            },
                        ) { Text(confirmLabel) }
                    },
                )

                val result = loadedResult
                when {
                    result == null -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) { CircularProgressIndicator() }

                    result.isFailure -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val name by produceState(sourceUri.toString(), sourceUri) {
                            value = selectedImageName(context, sourceUri)
                        }
                        FileOperationError(
                            operation = "加载裁剪图片",
                            path = name,
                            reason = result.exceptionOrNull()?.message ?: "无法加载图片",
                        )
                    }

                    else -> {
                        val loaded = result.getOrThrow()
                        DisposableEffect(loaded) {
                            onDispose { if (!loaded.bitmap.isRecycled) loaded.bitmap.recycle() }
                        }

                        if (fitFullImage) {
                            FitFullPreviewCanvas(
                                loaded = loaded,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                            )
                        } else {
                            CropCanvas(
                                loaded = loaded,
                                scale = scale,
                                xFraction = xFraction,
                                yFraction = yFraction,
                                onChange = { s, x, y ->
                                    scale = s
                                    xFraction = x
                                    yFraction = y
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                            )
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (allowFitAndRotate) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FilterChip(
                                        selected = !fitFullImage,
                                        onClick = { fitFullImage = false },
                                        label = { Text("裁切填满") },
                                    )
                                    FilterChip(
                                        selected = fitFullImage,
                                        onClick = { fitFullImage = true },
                                        label = { Text("完整显示") },
                                    )
                                    Spacer(Modifier.weight(1f))
                                    TextButton(onClick = {
                                        rotationDegrees = (rotationDegrees + 90) % 360
                                        scale = 1f
                                        xFraction = 0.5f
                                        yFraction = 0.5f
                                    }) { Text("旋转 90°") }
                                    TextButton(onClick = {
                                        rotationDegrees = 0
                                        fitFullImage = false
                                        scale = 1f
                                        xFraction = 0.5f
                                        yFraction = 0.5f
                                    }) { Text("重置") }
                                }
                            }
                            if (allowResolutionChange) {
                                Text("输出分辨率", style = MaterialTheme.typography.labelLarge)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    MaterialResolution.entries.forEach { res ->
                                        FilterChip(
                                            selected = resolution == res,
                                            onClick = { resolution = res },
                                            label = { Text("${res.label}（${res.width}×${res.height}）") },
                                        )
                                    }
                                }
                            }
                            Text(
                                text = if (fitFullImage) {
                                    "保留完整画面并以黑边居中补齐，输出 ${resolution.width}×${resolution.height}。"
                                } else {
                                    "双指缩放、拖动调整裁剪范围，输出 ${resolution.width}×${resolution.height}。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FitFullPreviewCanvas(
    loaded: ImageCropper.Loaded,
    modifier: Modifier = Modifier,
) {
    val imageBitmap = remember(loaded) { loaded.bitmap.asImageBitmap() }
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val cw = with(density) { maxWidth.toPx() }
        val ch = with(density) { maxHeight.toPx() }
        val frame = remember(cw, ch) { fitRect(cw, ch, 9, 16) }
        val inner = remember(frame, loaded.width, loaded.height) {
            val r = fitRect(frame.width, frame.height, loaded.width, loaded.height)
            FitRect(frame.left + r.left, frame.top + r.top, r.width, r.height)
        }
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(Color.Black, Offset(frame.left, frame.top), Size(frame.width, frame.height))
            drawImage(
                image = imageBitmap,
                dstOffset = IntOffset(inner.left.toInt(), inner.top.toInt()),
                dstSize = IntSize(inner.width.toInt(), inner.height.toInt()),
            )
            drawRect(
                color = Color.White,
                topLeft = Offset(frame.left, frame.top),
                size = Size(frame.width, frame.height),
                style = Stroke(width = 2f),
            )
        }
    }
}

@Composable
private fun CropCanvas(
    loaded: ImageCropper.Loaded,
    scale: Float,
    xFraction: Float,
    yFraction: Float,
    onChange: (scale: Float, xFraction: Float, yFraction: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val imageBitmap = remember(loaded) { loaded.bitmap.asImageBitmap() }
    val scaleState = rememberUpdatedState(scale)
    val xState = rememberUpdatedState(xFraction)
    val yState = rememberUpdatedState(yFraction)

    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val cw = with(density) { maxWidth.toPx() }
        val ch = with(density) { maxHeight.toPx() }
        val rect = remember(cw, ch, loaded.width, loaded.height) {
            fitRect(cw, ch, loaded.width, loaded.height)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(loaded, rect) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val currentScale = scaleState.value
                        val newScale = (currentScale * zoom).coerceIn(0.25f, 1f)

                        val maxCrop = MaterialCropCalculator.calculate(
                            sourceWidth = loaded.width,
                            sourceHeight = loaded.height,
                            scale = newScale,
                            xFraction = xState.value,
                            yFraction = yState.value,
                        )
                        val maxLeft = (loaded.width - maxCrop.width).coerceAtLeast(1f)
                        val maxTop = (loaded.height - maxCrop.height).coerceAtLeast(1f)

                        val sourceDx = pan.x * loaded.width / rect.width.coerceAtLeast(1f)
                        val sourceDy = pan.y * loaded.height / rect.height.coerceAtLeast(1f)

                        val nextLeft = (maxCrop.left + sourceDx).coerceIn(0f, maxLeft)
                        val nextTop = (maxCrop.top + sourceDy).coerceIn(0f, maxTop)

                        onChange(newScale, nextLeft / maxLeft, nextTop / maxTop)
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawImage(
                    image = imageBitmap,
                    dstOffset = IntOffset(rect.left.toInt(), rect.top.toInt()),
                    dstSize = IntSize(rect.width.toInt(), rect.height.toInt()),
                )

                val crop = MaterialCropCalculator.calculate(
                    sourceWidth = loaded.width,
                    sourceHeight = loaded.height,
                    scale = scaleState.value,
                    xFraction = xState.value,
                    yFraction = yState.value,
                )
                val sx = rect.width / loaded.width
                val sy = rect.height / loaded.height
                val cl = rect.left + crop.left * sx
                val ct = rect.top + crop.top * sy
                val cwd = crop.width * sx
                val chd = crop.height * sy

                val dim = Color(0x99000000)
                drawRect(dim, Offset(0f, 0f), Size(size.width, ct))
                drawRect(dim, Offset(0f, ct + chd), Size(size.width, size.height - ct - chd))
                drawRect(dim, Offset(0f, ct), Size(cl, chd))
                drawRect(dim, Offset(cl + cwd, ct), Size(size.width - cl - cwd, chd))

                drawRect(
                    color = Color.White,
                    topLeft = Offset(cl, ct),
                    size = Size(cwd, chd),
                    style = Stroke(width = 2f),
                )
            }
        }
    }
}
