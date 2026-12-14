package cc.iccmc.epassnext.manager.ui.screens

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cc.iccmc.epassnext.manager.repository.ManagerRelease
import cc.iccmc.epassnext.manager.ui.components.formatFileSize
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest

@Composable
internal fun ManagerUpdateRow() {
    val context = LocalContext.current
    val installed = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    }
    var show by remember { mutableStateOf(false) }
    ToolRow(Icons.Outlined.SystemUpdate, "管理器更新", "Android · ${installed.versionName}  检查新版本") { show = true }
    if (!show) return

    var attempt by remember { mutableIntStateOf(0) }
    var release by remember { mutableStateOf<ManagerRelease?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(attempt) {
        problem = null
        try {
            release = ManagerRelease.fetch(context.packageName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = e.message ?: "无法检查更新，请稍后重试"
        }
    }
    val latest = release
    val newer = latest?.newerThan(installed.longVersionCode) == true
    val signed = remember(latest) {
        latest != null && installed.signingInfo?.apkContentsSigners?.any {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray())
                .joinToString("") { b -> "%02x".format(b) } == latest.certificate
        } == true
    }
    AlertDialog(
        onDismissRequest = { show = false },
        title = { Text("管理器更新") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("当前版本  ${installed.versionName}")
                if (latest != null) {
                    Text(when {
                        newer -> "发现新版本  ${latest.version} · ${formatFileSize(latest.bytes)}"
                        installed.longVersionCode == latest.code -> "已是最新版本"
                        else -> "当前版本高于线上版本 ${latest.version}"
                    }, style = MaterialTheme.typography.titleMedium)
                    Text(latest.changelog)
                    if (!signed) Text("当前安装包与发布版签名不同，无法覆盖安装。请先导出本机素材。",
                        color = MaterialTheme.colorScheme.error)
                } else if (problem == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (problem != null && latest == null) TextButton(onClick = { attempt++ }) { Text("重新检查") }
            if (latest != null && newer && signed) TextButton(onClick = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(latest.apkUrl)))
                    show = false
                } catch (_: android.content.ActivityNotFoundException) {
                    problem = "无法打开浏览器，请访问 epnext.iccmc.cc/app 下载"
                }
            }) { Text("下载更新") }
        },
        dismissButton = { TextButton(onClick = { show = false }) { Text("关闭") } }
    )
}
