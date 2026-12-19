package cc.iccmc.epassnext.manager.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import cc.iccmc.epassnext.manager.ui.components.formatFileSize
import android.util.LruCache
import androidx.annotation.OptIn as AndroidOptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import cc.iccmc.epassnext.manager.material.CatalogItem
import cc.iccmc.epassnext.manager.material.OnlineCatalog
import cc.iccmc.epassnext.manager.ui.theme.LocalDataFont
import cc.iccmc.epassnext.manager.ui.theme.LocalNextPalette
import cc.iccmc.epassnext.manager.viewmodel.MaterialsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val covers = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}
private val imageDispatcher = Dispatchers.IO.limitedParallelism(5)

@Composable
internal fun OnlineMaterialsTab(viewModel: MaterialsViewModel, modifier: Modifier = Modifier) {
    val catalog by viewModel.catalog.collectAsState()
    val loading by viewModel.fetchingCatalog.collectAsState()
    val failure by viewModel.catalogError.collectAsState()
    val local by viewModel.localMaterials.collectAsState()
    val saved = remember(local) { local.mapTo(mutableSetOf()) { it.uuid } }
    val importing by viewModel.importing.collectAsState()
    val progress by viewModel.importProgress.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var tag by rememberSaveable { mutableStateOf("") }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    val grid = rememberLazyGridState()
    LaunchedEffect(viewModel) {
        if (catalog == null) viewModel.refreshCatalog()
    }
    val tags = remember(catalog) {
        listOf("") + catalog.orEmpty().flatMap { it.badges }.distinct()
            .sortedBy { listOf("AI动态", "高清重制", "原版").indexOf(it).let { n -> if (n < 0) 3 else n } }
    }
    val visible = remember(catalog, query, tag) {
        val keywords = query.trim().lowercase().split(Regex("\\s+"))
        catalog.orEmpty().filter { item ->
            (tag.isEmpty() || tag in item.badges) && keywords.all { it in item.search }
        }
    }
    var previousQuery by rememberSaveable { mutableStateOf(query) }
    var previousTag by rememberSaveable { mutableStateOf(tag) }
    LaunchedEffect(query, tag) {
        if (previousQuery != query || previousTag != tag) grid.scrollToItem(0)
        previousQuery = query
        previousTag = tag
    }

    BoxWithConstraints(modifier.background(MaterialTheme.colorScheme.background)) {
        val wide = maxWidth >= 480.dp && maxWidth > maxHeight
        val search: @Composable () -> Unit = {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("搜索角色、社团或编号", style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = { Icon(Icons.Default.Search, "搜索素材") },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "清空搜索") }
                    else Text("${visible.size} 套", Modifier.padding(end = 12.dp), fontFamily = LocalDataFont.current,
                        style = MaterialTheme.typography.labelMedium)
                },
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = if (wide) 0.dp else 16.dp)
            )
        }
        val filters: @Composable () -> Unit = {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(tags, key = { it }) { label ->
                    FilterChip(selected = tag == label, onClick = { tag = if (tag == label) "" else label },
                        label = { Text(label.ifEmpty { "全部" }) })
                }
            }
        }
        Column(Modifier.fillMaxSize()) {
            if (wide) {
                Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { search() }
                    Box(Modifier.weight(1f)) { filters() }
                }
            } else {
                Spacer(Modifier.height(12.dp))
                search()
                filters()
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            failure?.let { message ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = viewModel::refreshCatalog) { Text("重试") }
                }
            }
            importing?.let {
                Text("正在导入  ${it.name}   ${(progress * 100).toInt()}%", Modifier.padding(horizontal = 16.dp))
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
            if (catalog != null && visible.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("没有匹配的素材")
                    TextButton(onClick = { query = ""; tag = "" }) { Text("清除筛选") }
                }
            }
            LazyVerticalGrid(GridCells.Adaptive(if (wide) 240.dp else 146.dp), state = grid, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(if (wide) 8.dp else 16.dp)) {
                items(visible, key = { it.uuid }) { item ->
                    Surface(shape = MaterialTheme.shapes.medium, onClick = { detail = item.uuid }) {
                        if (wide) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.width(60.dp).aspectRatio(9f / 16)) { Cover(item) }
                                Column(Modifier.weight(1f).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(item.name, style = MaterialTheme.typography.titleMedium,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(item.badges.take(2).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(if (item.uuid in saved) "已导入" else formatFileSize(item.bytes),
                                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        } else Column {
                            Box(Modifier.fillMaxWidth().aspectRatio(9f / 16)) {
                                Cover(item)
                                Surface(Modifier.padding(8.dp).align(Alignment.BottomStart),
                                    color = Color(0xD8101722), contentColor = Color.White) {
                                    Text(item.badges.first(), Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall)
                                }
                                if (item.uuid in saved) {
                                    Surface(Modifier.padding(8.dp).align(Alignment.TopEnd),
                                        color = Color(0xDD101722), contentColor = Color.White) {
                                        Text("已导入", Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                Text(item.name, style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(item.badges[1], Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(formatFileSize(item.bytes),
                                        fontFamily = LocalDataFont.current,
                                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    catalog?.find { it.uuid == detail }?.let { item ->
        Dialog(onDismissRequest = { detail = null },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.padding(16.dp).widthIn(max = 760.dp), shape = MaterialTheme.shapes.large) {
                BoxWithConstraints {
                    val wide = maxWidth > maxHeight && maxWidth >= 480.dp
                    Row {
                        if (wide) Box(Modifier.fillMaxWidth(0.41f)) { Preview(item) }
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp)) {
                                Text(item.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.titleLarge)
                                IconButton(onClick = { detail = null }) { Icon(Icons.Default.Close, "关闭预览") }
                            }
                            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                                if (!wide) Preview(item)
                                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                    Text(item.badges.joinToString(" · ") + " · v${item.version}", style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary)
                                    Text(item.fields.joinToString(" · ").ifBlank { item.description },
                                        style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            val installed = item.uuid in saved
                            val size = formatFileSize(item.bytes)
                            val palette = LocalNextPalette.current
                            Button(shape = MaterialTheme.shapes.small, onClick = { viewModel.importOnline(item); detail = null },
                                enabled = !installed && importing == null && !viewModel.batch.running,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(palette.action), contentColor = Color(palette.actionText)),
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().heightIn(min = 48.dp)) {
                                Icon(if (installed) Icons.Default.Check else Icons.Default.Download, null)
                                Spacer(Modifier.width(8.dp))
                                Text(if (installed) "已导入本机" else "导入本机  ·  $size")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Cover(item: CatalogItem) {
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember(item.sha256) { mutableStateOf(false) }
    val bitmap by produceState(covers.get(item.sha256), item.sha256, retry) {
        failed = false
        value = covers.get(item.sha256) ?: withContext(imageDispatcher) {
            try {
                OnlineCatalog.poster(item) { BitmapFactory.decodeStream(it) }?.also { covers.put(item.sha256, it) }
            } catch (_: java.io.IOException) { null }
            catch (_: IllegalStateException) { null }
        }
        failed = value == null
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        if (failed) IconButton(onClick = { retry++ }) { Icon(Icons.Default.Refresh, "重试封面") }
    }
}

@AndroidOptIn(UnstableApi::class)
@Composable
private fun Preview(item: CatalogItem) {
    var playing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    Box(Modifier.fillMaxWidth().height(400.dp).background(Color.Black),
        contentAlignment = Alignment.Center) {
        if (!playing) {
            Cover(item)
            FilledTonalButton(shape = MaterialTheme.shapes.small, onClick = { playing = true; failed = false },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) {
                Icon(Icons.Default.PlayArrow, null)
                Text(if (failed) "重试播放" else "播放循环预览")
            }
        } else {
            val player = remember(item.preview) {
                ExoPlayer.Builder(context).build().apply {
                    volume = 0f
                    repeatMode = Player.REPEAT_MODE_ONE
                    addListener(object : Player.Listener {
                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            failed = true
                            playing = false
                        }
                    })
                    setMediaItem(MediaItem.fromUri(item.preview))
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
