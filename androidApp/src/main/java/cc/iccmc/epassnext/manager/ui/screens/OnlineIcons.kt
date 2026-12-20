package cc.iccmc.epassnext.manager.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import cc.iccmc.epassnext.manager.material.CatalogIcon
import cc.iccmc.epassnext.manager.material.IconCatalog
import cc.iccmc.epassnext.manager.ui.FileFailure
import cc.iccmc.epassnext.manager.ui.FileOperationError
import cc.iccmc.epassnext.manager.viewmodel.materialFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun OnlineIconButton(enabled: Boolean, onPick: (Uri) -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(enabled = enabled, onClick = { open = true }) { Text("在线图标") }
    if (!open || !enabled) return

    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    var icons by remember { mutableStateOf<List<CatalogIcon>?>(null) }
    var error by remember { mutableStateOf<FileFailure?>(null) }
    var saving by remember { mutableStateOf(false) }
    var imageError by remember { mutableStateOf<FileFailure?>(null) }
    LaunchedEffect(attempt) {
        error = null
        try {
            icons = IconCatalog.load()
        } catch (e: Exception) {
            ensureActive()
            error = materialFailure("加载在线图标", "opinfo-icons/manifest.json", e)
        }
    }
    Dialog(onDismissRequest = { open = false }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("在线图标", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { open = false }) { Text("关闭") }
                }
                val entries = icons
                val failure = error
                when {
                    failure != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        FileOperationError(failure.operation, failure.path, failure.reason, Modifier.weight(1f))
                        TextButton(onClick = { attempt++ }) { Text("重试") }
                    }
                    entries == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> {
                        OutlinedTextField(
                            query, { query = it }, Modifier.fillMaxWidth(),
                            label = { Text("搜索名称、分类或关键词") }, singleLine = true,
                        )
                        val categories = remember(entries) { listOf("") + entries.map { it.category }.distinct() }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(categories) { type ->
                                FilterChip(category == type, { category = type }, { Text(type.ifEmpty { "全部" }) })
                            }
                        }
                        val results = remember(entries, category, query) {
                            val terms = query.trim().lowercase().split(Regex("\\s+"))
                            entries.filter { it.matches(category, terms) }
                        }
                        if (results.isEmpty()) Text("没有匹配的图标")
                        imageError?.let { FileOperationError(it.operation, it.path, it.reason) }
                        if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                        LazyVerticalGrid(
                            GridCells.Adaptive(84.dp), Modifier.heightIn(max = 360.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(results, key = { it.file }) { icon ->
                                IconTile(icon, onRetry = { imageError = it }) { bitmap ->
                                    if (saving) return@IconTile
                                    saving = true
                                    imageError = null
                                    scope.launch {
                                        val uri = try {
                                            withContext(Dispatchers.IO) {
                                                val dir = File(context.cacheDir, "material_crop").apply { mkdirs() }
                                                val file = File.createTempFile("icon_", ".png", dir)
                                                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                                                Uri.fromFile(file)
                                            }
                                        } catch (e: Exception) {
                                            ensureActive()
                                            saving = false
                                            imageError = materialFailure("保存在线图标", icon.file, e)
                                            return@launch
                                        }
                                        open = false
                                        onPick(uri)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IconTile(icon: CatalogIcon, onRetry: (FileFailure?) -> Unit, onPick: (Bitmap) -> Unit) {
    var bitmap by remember(icon) { mutableStateOf<Bitmap?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(icon, attempt) {
        error = false
        if (attempt > 0) onRetry(null)
        try {
            bitmap = IconCatalog.image(icon)
        } catch (e: Exception) {
            ensureActive()
            error = true
            if (attempt > 0) onRetry(materialFailure("加载在线图标", icon.file, e))
        }
    }
    val loaded = bitmap
    Column(
        Modifier.clickable(enabled = loaded != null || error) {
            if (loaded != null) onPick(loaded) else attempt++
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.fillMaxWidth().height(72.dp).background(Color(0xFF45505E), MaterialTheme.shapes.small).padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            when {
                loaded != null -> Image(loaded.asImageBitmap(), null, Modifier.fillMaxSize())
                error -> Text("重试", color = Color.White)
                else -> CircularProgressIndicator(Modifier.size(20.dp), color = Color.White)
            }
        }
        Text(icon.name, style = MaterialTheme.typography.labelMedium)
    }
}
