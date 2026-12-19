package cc.iccmc.epassnext.wireless

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cc.iccmc.epassnext.manager.image.StudioArtwork
import cc.iccmc.epassnext.manager.ui.components.ColorPickerDialog
import cc.iccmc.epassnext.manager.ui.components.LogoCropDialog
import cc.iccmc.epassnext.manager.ui.theme.LocalDataFont
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val historySaver = listSaver<BadgeHistory, Any>(
    save = { listOf(it.position) + it.frames },
    restore = { state -> BadgeHistory(state.drop(1).map { it as ByteArray }, state[0] as Int) }
)

@Composable
internal fun BadgeEditor(
    initial: ByteArray, onCancel: () -> Unit, saveLabel: String = "完成",
    library: BadgeLibrary = rememberBadgeLibrary(), onDone: (ByteArray) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val original = remember(initial) { expandBadge(initial) }
    var history by rememberSaveable(stateSaver = historySaver) { mutableStateOf(BadgeHistory(original)) }
    var preview by remember { mutableStateOf<ByteArray?>(null) }
    val image = preview ?: history.image
    var tool by rememberSaveable { mutableStateOf(BadgeTool.Pen) }
    var selected by rememberSaveable { mutableIntStateOf(2) }
    var grid by rememberSaveable { mutableStateOf(true) }
    var mirrorX by rememberSaveable { mutableStateOf(false) }
    var mirrorY by rememberSaveable { mutableStateOf(false) }
    var viewport by remember { mutableStateOf(BadgeViewport()) }
    var menu by remember { mutableStateOf(false) }
    var paletteOpen by rememberSaveable { mutableStateOf(false) }
    var presetsOpen by rememberSaveable { mutableStateOf(false) }
    var discard by rememberSaveable { mutableStateOf(false) }
    var candidate by rememberSaveable { mutableStateOf<Uri?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { candidate = it }

    fun commit(bytes: ByteArray) { history = history.commit(bytes) }
    fun replace(bytes: ByteArray) {
        commit(bytes)
        viewport = BadgeViewport()
        tool = BadgeTool.Pen
    }
    fun close() {
        if (original.contentEquals(history.image)) onCancel() else discard = true
    }

    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = ::close) { Text("取消") }
                    Text("像素画编辑器", style = MaterialTheme.typography.titleMedium)
                    Button(shape = MaterialTheme.shapes.small, enabled = !loading && preview == null, onClick = {
                        // 未改动的预设继续用两字节，避免改变签名容量。
                        onDone(if (original.contentEquals(history.image)) initial else history.image)
                    }) { Text(saveLabel) }
                }
                HorizontalDivider()
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val canvas: @Composable () -> Unit = {
                        BadgeCanvas(
                            Modifier.aspectRatio(1f).border(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            image, tool, selected, grid, mirrorX, mirrorY, viewport, { viewport = it },
                            { preview = it }, ::commit, { selected = it; tool = BadgeTool.Pen },
                        )
                    }
                    val actions: @Composable () -> Unit = {
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            BadgeImage(image, Modifier.size(48.dp))
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text("32 × 32", fontFamily = LocalDataFont.current, style = MaterialTheme.typography.labelLarge)
                                Text("四色徽章", style = MaterialTheme.typography.bodySmall)
                            }
                            IconButton(onClick = { history = history.undo() }, enabled = history.canUndo && preview == null) {
                                Icon(Icons.AutoMirrored.Outlined.Undo, "撤销")
                            }
                            IconButton(onClick = { history = history.redo() }, enabled = history.canRedo && preview == null) {
                                Icon(Icons.AutoMirrored.Outlined.Redo, "重做")
                            }
                            IconToggleButton(grid, { grid = it }) {
                                Icon(if (grid) Icons.Outlined.GridOn else Icons.Outlined.GridOff, "显示网格")
                            }
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "画布操作") }
                                DropdownMenu(menu, { menu = false }) {
                                    DropdownMenuItem(text = { Text("从徽章库选择") }, onClick = { menu = false; presetsOpen = true })
                                    HorizontalDivider()
                                    DropdownMenuItem(text = { Text("顺时针旋转 90°") }, onClick = {
                                        menu = false
                                        replace(image.remapBadge { x, y -> (31 - x) * 32 + y })
                                    })
                                    DropdownMenuItem(text = { Text("水平翻转") }, onClick = {
                                        menu = false
                                        replace(image.remapBadge { x, y -> y * 32 + 31 - x })
                                    })
                                    DropdownMenuItem(text = { Text("垂直翻转") }, onClick = {
                                        menu = false
                                        replace(image.remapBadge { x, y -> (31 - y) * 32 + x })
                                    })
                                    HorizontalDivider()
                                    DropdownMenuItem(text = { Text("清空画布", color = MaterialTheme.colorScheme.error) },
                                        onClick = { menu = false; replace(image.copyOf().apply { fill(0, 8) }) })
                                }
                            }
                        }
                    }
                    val controls: @Composable () -> Unit = {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(mirrorX, { mirrorX = !mirrorX }, label = { Text("左右对称") })
                            FilterChip(mirrorY, { mirrorY = !mirrorY }, label = { Text("上下对称") })
                            Spacer(Modifier.weight(1f))
                            TextButton(enabled = !loading, onClick = { pick.launch(arrayOf("image/*")) }) {
                                Icon(Icons.Outlined.AddPhotoAlternate, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("导入")
                            }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (tool == BadgeTool.Eraser) "橡皮使用第一种颜色" else "双指缩放和移动画布",
                                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { viewport = BadgeViewport() }) {
                                Icon(Icons.Outlined.CenterFocusStrong, "复位视图", Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("${(viewport.zoom * 100).roundToInt()}%", fontFamily = LocalDataFont.current)
                            }
                        }
                        BadgePalette(image, selected, onSelect = {
                            selected = it
                            if (tool == BadgeTool.Eraser || tool == BadgeTool.Picker) tool = BadgeTool.Pen
                        }, onEdit = { paletteOpen = true })
                        Spacer(Modifier.height(12.dp))
                        DrawingTools(tool) { tool = it }
                        Spacer(Modifier.height(16.dp))
                    }
                    if (maxWidth > maxHeight) {
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { canvas() }
                            Column(Modifier.fillMaxWidth(.5f).verticalScroll(rememberScrollState())) {
                                actions()
                                controls()
                            }
                        }
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            actions()
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { canvas() }
                            controls()
                        }
                    }
                }
            }
        }
    }
    if (paletteOpen) ColorPickerDialog(
        initial = image.badgeColor(selected).toLong() and 0xffffffffL,
        title = "修改颜色 ${selected + 1}",
        onDismiss = { paletteOpen = false },
        onConfirm = { commit(image.withBadgeColor(selected, it.toInt())); paletteOpen = false },
    )
    if (presetsOpen) BadgePicker(library, onDismiss = { presetsOpen = false }, selected = image, inCanvas = true) {
        replace(expandBadge(it))
        presetsOpen = false
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text("放弃这次修改？") },
        dismissButton = { TextButton(onClick = { discard = false }) { Text("继续编辑") } },
        confirmButton = { TextButton(onClick = onCancel) { Text("放弃修改", color = MaterialTheme.colorScheme.error) } })
    candidate?.let { uri ->
        LogoCropDialog(uri, null, 0, onCancel = { candidate = null }, badge = true) { crop, angle ->
            candidate = null
            loading = true
            scope.launch {
                try {
                    replace(withContext(Dispatchers.IO) {
                        imageBadge(StudioArtwork.loadLogo(context, uri, crop, angle), crop != null)
                    })
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = "无法导入图片，原画布已保留。" }
                finally { loading = false }
            }
        }
    }
    if (error.isNotEmpty()) AlertDialog(onDismissRequest = { error = "" }, text = { Text(error) },
        confirmButton = { TextButton(onClick = { error = "" }) { Text("确定") } })
}

@Composable
private fun DrawingTools(tool: BadgeTool, onSelect: (BadgeTool) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        BadgeTool.entries.forEach { item ->
            val icon = when (item) {
                BadgeTool.Pen -> Icons.Outlined.Edit
                BadgeTool.Line -> null
                BadgeTool.Fill -> Icons.Outlined.FormatColorFill
                BadgeTool.Picker -> Icons.Outlined.Colorize
                BadgeTool.Eraser -> null
            }
            val active = item == tool
            Column(Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                .background(if (active) colors.primary else colors.surface)
                .selectable(active, role = Role.RadioButton) { onSelect(item) }.padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val tint = if (active) colors.onPrimary else colors.onSurface
                if (icon != null) Icon(icon, null, tint = tint) else Canvas(Modifier.size(24.dp)) {
                    val unit = size.width / 24f
                    if (item == BadgeTool.Line) {
                        val a = Offset(4f, 19f) * unit
                        val b = Offset(20f, 5f) * unit
                        drawLine(tint, a, b, 2f * unit)
                        drawCircle(tint, 2.5f * unit, a)
                        drawCircle(tint, 2.5f * unit, b)
                    } else {
                        val path = Path().apply {
                            moveTo(3 * unit, 14 * unit)
                            lineTo(14 * unit, 3 * unit)
                            lineTo(21 * unit, 10 * unit)
                            lineTo(11 * unit, 20 * unit)
                            lineTo(9 * unit, 20 * unit)
                            close()
                        }
                        drawPath(path, tint, style = Stroke(2 * unit, join = StrokeJoin.Round))
                        drawLine(tint, Offset(8f, 9f) * unit, Offset(15f, 16f) * unit, 2 * unit)
                        drawLine(tint, Offset(11f, 20f) * unit, Offset(21f, 20f) * unit, 2 * unit, StrokeCap.Round)
                    }
                }
                Text(item.title, color = tint, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun BadgePalette(image: ByteArray, selected: Int, onSelect: (Int) -> Unit, onEdit: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        repeat(4) { index ->
            val active = selected == index
            val color = Color(image.badgeColor(index))
            Box(Modifier.weight(1f).height(54.dp).semantics { contentDescription = "颜色 ${index + 1}" }
                .selectable(active, role = Role.RadioButton) { onSelect(index) }
                .then(if (active) Modifier.border(2.dp, colors.primary, MaterialTheme.shapes.medium) else Modifier)
                .padding(4.dp).clip(MaterialTheme.shapes.small).background(color)
                .border(1.dp, colors.outlineVariant, MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
                if (active) Icon(Icons.Outlined.Check, null, tint = if (color.luminance() > .18f) Color.Black else Color.White)
            }
        }
        TextButton(onClick = onEdit) {
            Icon(Icons.Outlined.Palette, null, Modifier.size(20.dp))
            Spacer(Modifier.width(4.dp))
            Text("调色")
        }
    }
}
