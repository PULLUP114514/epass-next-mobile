package cc.iccmc.epassnext.manager.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn as AndroidOptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import cc.iccmc.epassnext.manager.image.StudioArtwork
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.ui.FileOperationError
import cc.iccmc.epassnext.manager.ui.components.formatFileSize
import cc.iccmc.epassnext.manager.viewmodel.MaterialsViewModel
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class LocalPreview(val video: File?, val still: File?, val icon: File?)

private fun Context.previewImage(file: File): Bitmap? = try {
    StudioArtwork.load(this, Uri.fromFile(file), 1280)
} catch (_: IOException) { null }
catch (_: RuntimeException) { null }

private fun firstFrame(file: File): Bitmap? = try {
    MediaMetadataRetriever().use { retriever ->
        retriever.setDataSource(file.absolutePath)
        retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 1280)
    }
} catch (_: IOException) { null }
catch (_: RuntimeException) { null }

@Composable
private fun LocalCover(source: LocalPreview) {
    val context = LocalContext.current
    var loading by remember(source) { mutableStateOf(true) }
    val bitmap by produceState<Bitmap?>(null, source) {
        // Decode only on the cover screen so opening a video never waits for frame extraction.
        value = withContext(Dispatchers.IO) {
            source.video?.let(::firstFrame) ?: source.still?.let(context::previewImage)
                ?: source.icon?.let(context::previewImage)
        }
        loading = false
    }
    val image = bitmap
    when {
        loading -> CircularProgressIndicator()
        image != null -> Image(image.asImageBitmap(), "素材封面", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else -> Text(if (source.video != null) "暂无封面" else "暂无可用预览", color = Color.White)
    }
}

@Composable
internal fun LocalMaterialPreviewDialog(info: MaterialInfo, viewModel: MaterialsViewModel, onDismiss: () -> Unit) {
    val preview by produceState<LocalPreview?>(null, info) {
        value = null
        value = withContext(Dispatchers.IO) {
            val loop = viewModel.localLoopFile(info)
            val still = loop?.takeIf { it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif") }
            LocalPreview(loop?.takeIf { still == null }, still, viewModel.localIconFile(info))
        }
    }
    MaterialPreviewDialog(
        name = info.name,
        subtitle = listOfNotNull(info.screen.ifBlank { null }, info.bytes?.let(::formatFileSize)).joinToString(" · "),
        description = info.description,
        video = preview?.video?.let(Uri::fromFile),
        autoPlay = true,
        cover = {
            val source = preview
            if (source == null) CircularProgressIndicator() else LocalCover(source)
        },
        onDismiss = onDismiss,
    )
}

@Composable
internal fun MaterialPreviewDialog(
    name: String,
    subtitle: String,
    description: String,
    video: Uri?,
    cover: @Composable () -> Unit,
    onDismiss: () -> Unit,
    autoPlay: Boolean = false,
    action: @Composable () -> Unit = {},
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(16.dp).widthIn(max = 760.dp), shape = MaterialTheme.shapes.large) {
            BoxWithConstraints {
                val wide = maxWidth > maxHeight && maxWidth >= 480.dp
                val preview: @Composable () -> Unit = { key(video) { Preview(video, autoPlay, cover) } }
                Row {
                    if (wide) Box(Modifier.fillMaxWidth(0.41f)) { preview() }
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp)) {
                            Text(name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleLarge)
                            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "关闭预览") }
                        }
                        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                            if (!wide) preview()
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary)
                                if (description.isNotBlank()) Text(description, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        action()
                    }
                }
            }
        }
    }
}

@AndroidOptIn(UnstableApi::class)
@Composable
private fun Preview(video: Uri?, autoPlay: Boolean, cover: @Composable () -> Unit) {
    var playing by remember { mutableStateOf(autoPlay && video != null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    Box(Modifier.fillMaxWidth().height(400.dp).background(Color.Black),
        contentAlignment = Alignment.Center) {
        if (!playing || video == null) {
            cover()
            if (video != null) {
                failure?.let { reason ->
                    Surface(Modifier.align(Alignment.TopStart)) {
                        FileOperationError("播放素材预览", if (video.scheme == "file") video.path.orEmpty() else video.toString(), reason)
                    }
                }
                FilledTonalButton(shape = MaterialTheme.shapes.small, onClick = { playing = true; failure = null },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) {
                    Icon(Icons.Default.PlayArrow, null)
                    Text(if (failure != null) "重试播放" else "播放循环预览")
                }
            }
        } else {
            val player = remember(video) {
                ExoPlayer.Builder(context).build().apply {
                    volume = 0f
                    repeatMode = Player.REPEAT_MODE_ONE
                    addListener(object : Player.Listener {
                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            failure = error.localizedMessage ?: error.errorCodeName
                            playing = false
                        }
                    })
                    setMediaItem(MediaItem.fromUri(video))
                    prepare()
                    play()
                }
            }
            DisposableEffect(player, lifecycle) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_PAUSE) player.pause()
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer); player.release() }
            }
            AndroidView(factory = { ctx -> PlayerView(ctx).apply { this.player = player } },
                modifier = Modifier.fillMaxSize())
            FilledIconButton(onClick = { playing = false }, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                Icon(Icons.Default.Image, "返回封面")
            }
        }
    }
}
