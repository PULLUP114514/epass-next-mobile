package cc.iccmc.epassnext.wireless

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun SaveBadgeDialog(
    library: BadgeLibrary, icon: ByteArray, onDismiss: () -> Unit,
    rename: Int? = null, onSaved: () -> Unit = onDismiss,
) {
    val current = rename?.let { library.badges[it] }
    var name by rememberSaveable { mutableStateOf(current?.name ?: library.nextName("徽章")) }
    val duplicate = library.badges.any { it !== current && it.name == name.trim() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (current == null) "保存到徽章库" else "重命名徽章") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                BadgeImage(icon, Modifier.size(96.dp).align(Alignment.CenterHorizontally))
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("徽章名称") },
                    isError = duplicate, supportingText = { Text(if (duplicate) "名称已存在" else "名称仅保存在这台手机上") })
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && !duplicate, onClick = {
                if (rename == null) library.add(name, icon) else library.rename(rename, name)
                onSaved()
            }) { Text("保存") }
        },
    )
}

@Composable
private fun BadgeTile(
    label: String, icon: ByteArray?, selected: Boolean, onManage: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val shape = MaterialTheme.shapes.small
    Surface(
        modifier = Modifier.clip(shape).combinedClickable(role = Role.Button, onClick = onClick,
            onLongClick = onManage, onLongClickLabel = if (onManage == null) null else "管理徽章"),
        shape = shape,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(Modifier.padding(horizontal = 2.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon == null) Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Add, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
            } else BadgeImage(icon, Modifier.size(52.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun BadgePicker(
    library: BadgeLibrary, onDismiss: () -> Unit,
    selected: ByteArray? = null, inCanvas: Boolean = false, onPick: ((ByteArray) -> Unit)? = null,
) {
    var manage by rememberSaveable { mutableStateOf(false) }
    var index by rememberSaveable { mutableIntStateOf(-1) }
    var action by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf<ByteArray?>(null) }
    var pending by rememberSaveable { mutableStateOf<ByteArray?>(null) }
    var existing by rememberSaveable { mutableStateOf<String?>(null) }
    val badges = library.badges
    val selectedImage = remember(selected) { selected?.let(::expandBadge) }
    val selectedLocal = remember(badges, selectedImage) { selectedImage?.let(library::find) }
    fun select(icon: ByteArray) {
        if (onPick != null) onPick(icon) else if (library.readable) editing = icon
    }
    fun manageBadge(i: Int) {
        index = i
        action = "menu"
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 20.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("徽章库", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    if (badges.isNotEmpty()) TextButton(onClick = { manage = !manage }) {
                        Text(if (manage) "完成管理" else "管理")
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(82.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("我的徽章 · ${badges.size}", style = MaterialTheme.typography.titleMedium)
                            Text(when {
                                !library.readable -> "本机徽章库读取失败"
                                manage -> "点选徽章可移动、重命名或删除"
                                onPick == null -> "点选图案绘制副本，长按管理本机徽章"
                                else -> "点选使用，长按管理本机徽章"
                            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    itemsIndexed(badges) { i, badge ->
                        BadgeTile(badge.name, badge.image, selectedLocal === badge, { manageBadge(i) }) {
                            if (manage) manageBadge(i) else select(badge.image)
                        }
                    }
                    if (!manage && library.readable) item {
                        BadgeTile("新建", null, false) {
                            if (inCanvas) select(blankBadge()) else editing = blankBadge()
                        }
                    }
                    if (!manage) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                HorizontalDivider()
                                Text("预设徽章 · ${badgePresets.size}", style = MaterialTheme.typography.titleMedium)
                            }
                        }
                        itemsIndexed(badgePresets) { i, name ->
                            val icon = remember(i) { byteArrayOf(i.toByte(), (i ushr 8).toByte()) }
                            BadgeTile(name, icon, selectedLocal == null && selectedImage?.contentEquals(presetBadge(i)) == true) {
                                select(icon)
                            }
                        }
                    }
                }
            }
        }
    }
    badges.getOrNull(index)?.let { item ->
        val close = { action = ""; index = -1 }
        when (action) {
            "menu" -> AlertDialog(onDismissRequest = close, title = { Text(item.name) }, text = {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    BadgeImage(item.image, Modifier.size(96.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = index > 0, onClick = { library.move(index, index - 1); index-- }) { Text("前移") }
                        TextButton(enabled = index < badges.lastIndex, onClick = { library.move(index, index + 1); index++ }) { Text("后移") }
                    }
                    TextButton(onClick = { action = "rename" }) { Text("重命名") }
                    TextButton(onClick = { action = "delete" }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                }
            }, confirmButton = { TextButton(onClick = close) { Text("完成") } })
            "rename" -> SaveBadgeDialog(library, item.image, close, rename = index)
            "delete" -> AlertDialog(onDismissRequest = close, title = { Text("删除「${item.name}」？") },
                text = { Text("只从这台手机的徽章库移除，已使用的名片会保留图案。") },
                dismissButton = { TextButton(onClick = close) { Text("取消") } },
                confirmButton = {
                    TextButton(onClick = {
                        library.delete(index)
                        if (library.badges.isEmpty()) manage = false
                        close()
                    }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
                })
        }
    }
    editing?.let { original ->
        BadgeEditor(original, onCancel = { editing = null }, saveLabel = "下一步", library = library) { icon ->
            val match = library.find(icon)
            if (match == null) pending = icon
            else if (onPick == null) existing = match.name
            else onPick(icon)
        }
    }
    existing?.let { name ->
        AlertDialog(onDismissRequest = { existing = null }, title = { Text("徽章已在库中") },
            text = { Text("相同的图案已保存为「$name」。") },
            dismissButton = { TextButton(onClick = { existing = null }) { Text("继续绘制") } },
            confirmButton = { TextButton(onClick = { existing = null; editing = null }) { Text("返回徽章库") } })
    }
    pending?.let { icon ->
        SaveBadgeDialog(library, icon, onDismiss = { pending = null }, onSaved = {
            pending = null
            editing = null
            onPick?.invoke(icon)
        })
    }
}
