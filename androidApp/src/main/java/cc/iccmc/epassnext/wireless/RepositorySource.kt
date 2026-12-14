package cc.iccmc.epassnext.wireless

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal const val DEFAULT_REPOSITORY = "https://epmanifest.iccmc.cc/eprv/manifest.json"

internal class RepositorySource(private val prefs: SharedPreferences) {
    var url by mutableStateOf(prefs.getString("manifest", null)?.trim().orEmpty().ifBlank { DEFAULT_REPOSITORY })
        private set
    var refreshAction by mutableStateOf<(() -> Unit)?>(null)
    private var checked: PackageRepository? = null

    suspend fun change(address: String) {
        val next = address.trim()
        if (next == url) return
        checked = if (next == DEFAULT_REPOSITORY) null else withContext(Dispatchers.IO) { fetchManifest(next) }
        val editor = prefs.edit()
        if (next == DEFAULT_REPOSITORY) editor.remove("manifest") else editor.putString("manifest", next)
        editor.apply()
        url = next
    }

    suspend fun load(): PackageRepository {
        checked?.let { checked = null; return it }
        val current = url
        return withContext(Dispatchers.IO) { fetchManifest(current) }
    }
}

@Composable
internal fun rememberRepositorySource(): RepositorySource {
    val context = LocalContext.current
    return remember(context) { RepositorySource(context.getSharedPreferences("eppk-repository", Context.MODE_PRIVATE)) }
}

@Composable
internal fun RepositoryMenu(source: RepositorySource, enabled: Boolean,
                            actions: @Composable ColumnScope.(close: () -> Unit) -> Unit = {}) {
    var expanded by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled) {
            Icon(Icons.Default.MoreVert, contentDescription = "更多操作")
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            actions { expanded = false }
            source.refreshAction?.let { refresh ->
                DropdownMenuItem(text = { Text("刷新软件源") }, leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                    onClick = { expanded = false; refresh() })
            }
            DropdownMenuItem(text = { Text("软件源") }, leadingIcon = { Icon(Icons.Outlined.Dns, null) },
                onClick = { expanded = false; editing = true })
        }
    }
    if (editing) RepositorySourceDialog(source) { editing = false }
}

@Composable
private fun RepositorySourceDialog(source: RepositorySource, close: () -> Unit) {
    var input by rememberSaveable { mutableStateOf(source.url) }
    var error by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun save() {
        if (checking) return
        if (runCatching { manifestUri(input) }.isFailure) {
            error = "请输入以 .json 结尾的 HTTPS 清单地址"
            return
        }
        checking = true
        error = ""
        scope.launch {
            try {
                source.change(input)
                close()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "无法读取软件源，请检查地址和网络。" }
            finally { checking = false }
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text("软件源") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = input, onValueChange = { input = it; error = "" },
                modifier = Modifier.fillMaxWidth(), enabled = !checking, maxLines = 4,
                label = { Text("清单地址") }, isError = error.isNotEmpty(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            TextButton(enabled = !checking && input != DEFAULT_REPOSITORY,
                onClick = { input = DEFAULT_REPOSITORY; error = "" }, contentPadding = PaddingValues(0.dp)) {
                Text("恢复默认")
            }
        }
    }, confirmButton = { TextButton(enabled = !checking && input.isNotBlank(), onClick = ::save) { Text("保存") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } })
}
