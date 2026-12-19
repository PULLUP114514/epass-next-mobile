package cc.iccmc.epassnext.manager.ui.components

import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.doOnLayout
import cc.iccmc.epassnext.manager.image.StudioArtwork
import com.canhub.cropper.CropImageOptions
import com.canhub.cropper.CropImageView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

// CanHub 的双指手势按两个方向的指距分别设置宽高。固定比例时只取一个缩放系数。
private fun Modifier.squarePinch(view: CropImageView?, image: Bitmap) = pointerInput(view) {
    if (view == null) return@pointerInput
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var initial: Rect? = null
        var scale = 1f
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                val start = initial ?: view.cropRect?.also { initial = it } ?: break
                scale *= event.calculateZoom()
                val w = image.width
                val h = image.height
                val side = (start.width() * scale).roundToInt().coerceIn(1, minOf(w, h))
                val x = (start.centerX() - side / 2).coerceIn(0, w - side)
                val y = (start.centerY() - side / 2).coerceIn(0, h - side)
                // getter 使用原图坐标，setter 使用旋转后的显示坐标。
                view.cropRect = when (view.rotatedDegrees) {
                    90 -> Rect(h - y - side, x, h - y, x + side)
                    180 -> Rect(w - x - side, h - y - side, w - x, h - y)
                    270 -> Rect(y, w - x - side, y + side, w - x)
                    else -> Rect(x, y, x + side, y + side)
                }
            }
            if (initial != null) event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

@Composable
internal fun LogoCropDialog(
    uri: Uri,
    initialRect: Rect?,
    initialRotation: Int,
    onCancel: () -> Unit,
    badge: Boolean = false,
    onApply: (Rect?, Int) -> Unit,
) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var error by remember(uri) { mutableStateOf<String?>(null) }
    var cropper by remember(uri) { mutableStateOf<CropImageView?>(null) }
    var rect by rememberSaveable(uri) { mutableStateOf(initialRect) }
    var rotation by rememberSaveable(uri) { mutableIntStateOf(initialRotation) }
    var reset by remember(uri) { mutableIntStateOf(0) }
    LaunchedEffect(uri) {
        try {
            bitmap = withContext(Dispatchers.IO) {
                StudioArtwork.load(context, uri, StudioArtwork.LOGO_PREVIEW_SIDE)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "无法读取图片，请返回后重新选择。"
        }
    }

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onCancel) { Text("取消") }
                    Text(if (badge) "裁剪擦身徽章" else "裁剪开机 Logo", style = MaterialTheme.typography.titleMedium)
                    Button(shape = MaterialTheme.shapes.small, enabled = cropper != null, onClick = {
                        val view = cropper ?: return@Button
                        val selection = view.cropRect ?: return@Button
                        if (!selection.isEmpty) onApply(selection, view.rotatedDegrees)
                    }) { Text("完成") }
                }
                Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center) {
                    val image = bitmap
                    when {
                        error != null -> Text(error.orEmpty(), color = Color.White)
                        image == null -> CircularProgressIndicator()
                        else -> key(reset) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize().squarePinch(cropper, image)
                                    .semantics { contentDescription = "正方形裁剪框" },
                                factory = { ctx ->
                                    CropImageView(ctx).apply {
                                        setImageCropOptions(CropImageOptions(
                                            fixAspectRatio = true, aspectRatioX = 1, aspectRatioY = 1,
                                            autoZoomEnabled = false, minCropResultWidth = 1, minCropResultHeight = 1,
                                            guidelines = CropImageView.Guidelines.ON_TOUCH,
                                        ))
                                        setImageBitmap(image)
                                        cropRect = rect
                                        doOnLayout {
                                            if (rotation != 0) rotateImage(rotation)
                                            cropper = this
                                        }
                                        setOnSetCropOverlayReleasedListener { rect = it }
                                    }
                                },
                            )
                        }
                    }
                }
                if (error == null) {
                    val size = if (badge) "32 × 32 · 四色" else "480 × 480"
                    Text("拖动选框或边角，双指缩放 · $size", Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(enabled = cropper != null, onClick = {
                            cropper?.let {
                                it.rotateImage(90)
                                rotation = it.rotatedDegrees
                                rect = it.cropRect
                            }
                        }) { Text("旋转 90°") }
                        TextButton(enabled = cropper != null, onClick = {
                            rect = null
                            rotation = 0
                            // 新建视图以终止组件仍在运行的自动缩放动画。
                            cropper = null
                            reset++
                        }) { Text("重置") }
                        TextButton(enabled = cropper != null, onClick = { onApply(null, rotation) }) { Text("使用全图") }
                    }
                }
            }
        }
    }
}
