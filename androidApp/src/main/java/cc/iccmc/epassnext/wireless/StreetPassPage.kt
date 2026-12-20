package cc.iccmc.epassnext.wireless

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import cc.iccmc.epassnext.image.BootLogo
import cc.iccmc.epassnext.manager.image.StudioArtwork
import cc.iccmc.epassnext.manager.ui.components.LogoCropDialog
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*

private val passCardSaver = listSaver<PassCard, Any>(
    save = { listOf(it.id, it.name, it.bio, it.icon) },
    restore = { PassCard(it[0] as String, it[1] as String, it[2] as String, it[3] as ByteArray) },
)

internal fun imageBadge(image: Bitmap, fill: Boolean): ByteArray {
    val bitmap = StudioArtwork(image, fill).render(32)
    val pixels = IntArray(1024)
    bitmap.getPixels(pixels, 0, 32, 0, 0, 32, 32)
    val block = BootLogo.WIDTH / 32
    val indexed = BootLogo.index(pixels, 4, block)
    val palette = indexed.palette.map(::rgb565).toIntArray()
    return packBadge(palette) { x, y -> indexed.indices[(y * BootLogo.WIDTH + x) * block].toInt() }
}

internal fun badgeBitmap(icon: ByteArray): Bitmap {
    val badge = expandBadge(icon)
    val colors = IntArray(4) { badge.badgeColor(it) }
    val pixels = IntArray(1024) { colors[badge.badgeIndex(it)] }
    return Bitmap.createBitmap(pixels, 32, 32, Bitmap.Config.ARGB_8888)
}

@Composable
internal fun BadgeImage(icon: ByteArray, modifier: Modifier = Modifier.size(64.dp)) {
    val image = remember(icon) { badgeBitmap(icon).asImageBitmap() }
    Image(image, "擦身徽章", modifier, filterQuality = FilterQuality.None)
}

@Composable
private fun CardPreview(card: PassCard) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        BadgeImage(card.icon)
        Column(Modifier.weight(1f)) {
            Text(card.name.ifBlank { "未填写昵称" }, style = MaterialTheme.typography.titleMedium)
            if (card.bio.isNotEmpty()) Text(card.bio, style = MaterialTheme.typography.bodyMedium)
            Text(card.id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CardEditor(original: PassCard, library: BadgeLibrary, onDismiss: () -> Unit, save: suspend (PassCard) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var draft by rememberSaveable(stateSaver = passCardSaver) { mutableStateOf(original) }
    var painting by rememberSaveable { mutableStateOf(false) }
    var collect by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var candidate by rememberSaveable { mutableStateOf<Uri?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { candidate = it }
    fun run(action: suspend () -> Unit) {
        busy = true
        error = ""
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "操作失败，请重试" }
            finally { busy = false }
        }
    }
    candidate?.let { uri ->
        LogoCropDialog(uri, null, 0, onCancel = { candidate = null }, badge = true) { crop, rotation ->
            candidate = null
            run {
                val icon = withContext(Dispatchers.IO) {
                    imageBadge(StudioArtwork.loadLogo(context, uri, crop, rotation), crop != null)
                }
                draft = draft.copy(icon = icon)
            }
        }
    }
    val nameSize = draft.name.encodeToByteArray().size
    val bioSize = draft.bio.encodeToByteArray().size
    if (painting) {
        BadgeEditor(draft.icon, onCancel = { painting = false }, library = library) {
            draft = draft.copy(icon = it)
            painting = false
        }
        return
    }
    if (choosing) {
        BadgePicker(library, onDismiss = { choosing = false }, selected = draft.icon) {
            draft = draft.copy(icon = it)
            choosing = false
        }
        return
    }
    if (collect) SaveBadgeDialog(library, draft.icon, onDismiss = { collect = false })
    val saved = library.find(draft.icon)
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text("编辑擦身名片") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BadgeImage(draft.icon)
                Column {
                    TextButton(enabled = !busy, onClick = { choosing = true }) {
                        Text(saved?.name ?: if (draft.icon.size == 2) badgePresets[presetIndex(draft.icon)] else "选择徽章")
                    }
                    TextButton(enabled = !busy, onClick = { painting = true }) { Text("像素画编辑器") }
                }
            }
            FlowRow {
                TextButton(enabled = !busy, onClick = { pick.launch(arrayOf("image/*")) }) { Text("从图片制作徽章") }
                TextButton(enabled = !busy && saved == null && library.readable, onClick = { collect = true }) {
                    Text(if (saved != null) "已在徽章库" else "保存到徽章库")
                }
            }
            OutlinedTextField(draft.name, { draft = draft.copy(name = it) }, enabled = !busy, singleLine = true,
                label = { Text("昵称 · $nameSize / 48 B") }, isError = nameSize > 48)
            OutlinedTextField(draft.bio, { draft = draft.copy(bio = it.replace('\n', ' ')) }, enabled = !busy,
                label = { Text("签名 · $bioSize / ${draft.maxBio} B") }, isError = bioSize > draft.maxBio)
            if (bioSize > draft.maxBio) Text("自定义徽章的签名最多 153 字节，请缩短签名或改用预设徽章。",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Text("匿名 ID  ${draft.id}", style = MaterialTheme.typography.bodySmall)
            TextButton(enabled = !busy, onClick = { draft = draft.copy(id = newPassId()) }) { Text("换一个匿名 ID") }
            Text("开启广播后，附近的通行证可以收到昵称、签名、徽章和匿名 ID。", style = MaterialTheme.typography.bodySmall)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        }
    }, dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") } },
        confirmButton = {
            TextButton(enabled = !busy && !NextWireless.busy && draft.name.isNotBlank() && nameSize <= 48 &&
                bioSize <= draft.maxBio, onClick = { run { save(draft.copy(name = draft.name.trim())) } }) {
                Text("写入名片")
            }
        })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StreetPassScaffold(
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("擦身通信") },
                windowInsets = WindowInsets(0, 0, 0, 0),
                actions = actions
            )
        },
        content = content
    )
}

@Composable
internal fun StreetPassPage() {
    val peer = NextWireless.identity
    val library = rememberBadgeLibrary()
    if (peer == null) {
        var open by rememberSaveable { mutableStateOf(false) }
        if (open) BadgePicker(library, onDismiss = { open = false })
        StreetPassScaffold { padding ->
            Column(
                Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Section("徽章库") {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val preview = library.badges.take(4).map { it.image }
                            .ifEmpty { listOf(0, 3, 12, 14).map(::presetBadge) }
                        preview.forEach { BadgeImage(it, Modifier.size(48.dp)) }
                    }
                    Text("本机 ${library.badges.size} 枚 · 预设 ${badgePresets.size} 枚", style = MaterialTheme.typography.bodyMedium)
                    Button(shape = MaterialTheme.shapes.small, onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text("打开徽章库") }
                }
                ConnectDevice("连接通行证后可从徽章库选图、编辑名片、设置广播方式和查看擦身名册。")
                Text("名片由附近的通行证离线交换，无需手机保持连接。", style = MaterialTheme.typography.bodySmall)
            }
        }
    } else key(peer) {
        val pass = remember(peer) { StreetPass { deviceCommand(peer, it) } }
        ConnectedStreetPass(pass, library) {
            withBleFiles(peer) {
                parseEncounters(it.readFile("/root/.epass/streetpass/inbox.jsonl", 128 * 1024))
            }
        }
    }
}

@Composable
private fun StreetPassNotice(onResult: (Boolean) -> Unit) {
    val cancel = remember { FocusRequester() }
    val red = SpanStyle(color = MaterialTheme.colorScheme.error)
    fun paragraph(before: String, warning: String, after: String = "") = buildAnnotatedString {
        append(before)
        withStyle(red) { append(warning) }
        append(after)
    }
    AlertDialog(
        onDismissRequest = { onResult(false) },
        title = { Text("开启擦身通信？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(paragraph("擦身通信采用去中心化设计，名片由设备间直接交换，", "内容未经审核。",
                    "请文明用语，让每一次擦身而过，都能传递一份善意。"))
                Text(paragraph("", "匿名不代表无法被追踪。",
                    "包括本产品在内的同类设备，均可能成为随身的定位信标。若有人建立蓝牙接收网络，就有可能追踪你的行程。"))
                Text(paragraph("名片通过蓝牙公开广播，任何人都可能接收并保存，", "且无法撤回。", "请勿填写个人敏感信息。"))
                Text(paragraph("默认模式下，关机后仍可能持续收发名片，", "最长 24 小时。"))
            }
        },
        dismissButton = {
            TextButton(onClick = { onResult(false) }, modifier = Modifier.focusRequester(cancel)) { Text("暂不开启") }
            LaunchedEffect(Unit) { cancel.requestFocus() }
        },
        confirmButton = { TextButton(onClick = { onResult(true) }) { Text("我已知晓，开启") } }
    )
}

@Composable
internal fun ConnectedStreetPass(pass: StreetPass, library: BadgeLibrary = rememberBadgeLibrary(),
                                 readInbox: suspend () -> EncounterInbox) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<PassStatus?>(null) }
    var card by remember { mutableStateOf<PassCard?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var openLibrary by rememberSaveable { mutableStateOf(false) }
    var collect by rememberSaveable { mutableStateOf<ByteArray?>(null) }
    var inbox by remember { mutableStateOf(EncounterInbox()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var inboxError by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf(false) }
    val enabled = !NextWireless.busy && !busy
    fun request(action: suspend () -> Unit) {
        if (!enabled) return
        busy = true
        error = ""
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "通信失败，请刷新重试" }
            finally { busy = false }
        }
    }
    fun refresh() = request {
        val current = pass.status()
        status = current
        card = null
        if (current.configured) card = PassCard.decode(pass.readCard()).also { check(it.id == current.id) }
        inboxError = ""
        try {
            inbox = readInbox()
        } catch (e: WirelessFiles.FileError) {
            if (e.errno == 2L) inbox = EncounterInbox() else inboxError = e.message.orEmpty()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { inboxError = e.message ?: "名册读取失败" }
    }
    LaunchedEffect(NextWireless.busy) { if (status == null) refresh() }
    if (openLibrary) BadgePicker(library, onDismiss = { openLibrary = false })
    collect?.let { SaveBadgeDialog(library, it, onDismiss = { collect = null }) }
    if (editing) {
        val original = remember { card ?: PassCard(newPassId(), "", "", byteArrayOf(0, 0)) }
        CardEditor(original, library, onDismiss = { editing = false }) { updated ->
            status = pass.writeCard(updated)
            card = updated
            editing = false
        }
    }
    if (notice) StreetPassNotice { accepted ->
        notice = false
        if (accepted) request { status = pass.setEnabled(true, confirm = true) }
    }
    StreetPassScaffold(actions = {
        TextButton(onClick = { openLibrary = true }) { Text("徽章库") }
        IconButton(enabled = enabled, onClick = ::refresh) {
            Icon(Icons.Default.Refresh, contentDescription = "刷新")
        }
    }) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (busy || error.isNotEmpty()) item {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
            status?.let { current ->
                item {
                    Row(Modifier.fillMaxWidth().toggleable(current.enabled, enabled = enabled, role = Role.Switch) { on ->
                        request {
                            if (on && !pass.status().confirmed) notice = true
                            else status = pass.setEnabled(on)
                        }
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Text("擦身总开关", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Switch(checked = current.enabled, onCheckedChange = null, enabled = enabled)
                    }
                }
                item {
                    Section("我的名片") {
                        card?.let { CardPreview(it) }
                        Button(shape = MaterialTheme.shapes.small, enabled = enabled && (!current.configured || card != null), onClick = { editing = true }) {
                            Text(if (current.configured) "编辑名片" else "制作名片")
                        }
                    }
                }
                item {
                    Section("广播策略") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("awake" to "仅开机", "auto" to "自动").forEach { (mode, title) ->
                                FilterChip(current.mode == mode, { request { status = pass.mode(mode) } },
                                    label = { Text(title) }, enabled = enabled)
                            }
                        }
                        Text(when {
                            !current.enabled -> "已关闭擦身广播与接收。修改策略或写入名片不会自动开启。"
                            !current.configured -> "已开启，写入名片后开始交换。"
                            current.mode == "auto" -> "关机后最多继续擦身 24 小时，电量过低时停止。"
                            else -> "仅在通行证开机时交换名片。"
                        }, style = MaterialTheme.typography.bodySmall)
                        if (current.configured && current.enabled) {
                            Text(if (current.radio in setOf("L1", "L2")) "正在广播 · ${current.radio}" else "当前暂停广播",
                                color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                item {
                    Text("擦身名册 · ${inbox.entries.size}", style = MaterialTheme.typography.titleLarge)
                    if (current.unread > 0) Text("还有 ${current.unread} 条记录待通行证同步，请稍后刷新。")
                    if (inboxError.isNotEmpty()) Text(inboxError, color = MaterialTheme.colorScheme.error)
                    else if (!busy) {
                        if (inbox.failedLines > 0) {
                            val prefix = if (inbox.entries.isEmpty()) "名册中全部" else "另有"
                            val tail = if (inbox.incompleteTail) "末行可能尚未写完，" else ""
                            Text("$prefix ${inbox.failedLines} 条记录无法解析。${tail}请稍后刷新。",
                                color = MaterialTheme.colorScheme.error)
                        } else if (inbox.entries.isEmpty()) {
                            Text("暂无名片，靠近其他开启擦身的通行证即可交换。")
                        }
                        if (inbox.limited) Text("仅显示最近 ${inbox.entries.size} 张名片。")
                    }
                }
                items(inbox.entries, key = { it.card.id }) { record ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            CardPreview(record.card)
                            val date = if (record.time in 1..0xffffffffL) Instant.ofEpochSecond(record.time)
                                .atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) else "时间未知"
                            Text("$date · ${record.count} 次 · ${record.signal} dBm", style = MaterialTheme.typography.bodySmall)
                            val saved = library.find(record.card.icon)
                            TextButton(enabled = saved == null && library.readable, onClick = { collect = record.card.icon }) {
                                Text(if (saved == null) "保存到徽章库" else "已收藏 · ${saved.name}")
                            }
                        }
                    }
                }
            }
        }
    }
}
