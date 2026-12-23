package cc.iccmc.epassnext.manager.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import cc.iccmc.epassnext.manager.ui.components.formatFileSize
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cc.iccmc.epassnext.manager.material.CatalogItem
import cc.iccmc.epassnext.manager.material.OnlineCatalog
import cc.iccmc.epassnext.manager.ui.FileOperationError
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
            failure?.let { error ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    FileOperationError(error.operation, error.path, error.reason, Modifier.weight(1f))
                    TextButton(onClick = viewModel::refreshCatalog) { Text("重试") }
                }
            }
            importing?.let {
                val stage = when {
                    progress >= 1f -> "导入完成"
                    progress >= 0.95f -> "正在解压并导入"
                    progress >= 0.9f -> "正在校验"
                    else -> "正在下载"
                }
                Text("$stage  ${it.name}   ${(progress * 100).toInt()}%", Modifier.padding(horizontal = 16.dp))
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
        MaterialPreviewDialog(
            name = item.name,
            subtitle = item.badges.joinToString(" · ") + " · v${item.version}",
            description = item.fields.joinToString(" · ").ifBlank { item.description },
            video = Uri.parse(item.preview),
            cover = { Cover(item, showError = true) },
            onDismiss = { detail = null }
        ) {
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

@Composable
private fun Cover(item: CatalogItem, showError: Boolean = false) {
    var retry by remember { mutableIntStateOf(0) }
    var failure by remember(item.sha256) { mutableStateOf<String?>(null) }
    val bitmap by produceState(covers.get(item.sha256), item.sha256, retry) {
        failure = null
        value = try {
            covers.get(item.sha256) ?: withContext(imageDispatcher) {
                checkNotNull(OnlineCatalog.poster(item) { BitmapFactory.decodeStream(it) }) { "无法解码素材封面" }
                    .also { covers.put(item.sha256, it) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            failure = e.localizedMessage ?: e.javaClass.simpleName
            null
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        failure?.let { reason ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (showError || retry > 0) FileOperationError("加载素材封面", item.poster, reason)
                IconButton(onClick = { retry++ }) { Icon(Icons.Default.Refresh, "重试封面") }
            }
        }
    }
}
