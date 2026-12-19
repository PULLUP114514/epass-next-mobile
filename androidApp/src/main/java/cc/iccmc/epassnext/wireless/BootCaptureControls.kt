package cc.iccmc.epassnext.wireless

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun BootCaptureControls() {
    val context = LocalContext.current
    var previous by remember { mutableStateOf<File?>(null) }
    val phase = BootCapture.phase
    LaunchedEffect(phase) {
        if (phase == null && BootCapture.file == null) {
            try {
                previous = withContext(Dispatchers.IO) { BootDiagnosticFile.latest(context) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                BootCapture.shareError = "读取上次采集失败：${e.localizedMessage ?: "文件不可读"}"
            }
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("启动诊断", style = MaterialTheme.typography.titleMedium)
            if (phase == null) {
                Text(if (NextWireless.connected) "开始后，BMC 会复位 APP，同时记录 BMC 日志和 APP 串口。"
                     else "先通过蓝牙连接设备，再采集 BMC 和 APP 的启动日志。")
                Button(shape = MaterialTheme.shapes.small, onClick = { NextWireless.startBootCapture(context) },
                    enabled = NextWireless.connected && !NextWireless.busy) { Text("诊断采集") }
                if (BootCapture.result.isNotEmpty()) Text(BootCapture.result)
                (BootCapture.file ?: previous)?.let { log ->
                    TextButton(onClick = {
                        try { shareBootDiagnostic(context, log); BootCapture.shareError = "" }
                        catch (e: Exception) { BootCapture.shareError = e.localizedMessage ?: "无法打开分享窗格" }
                    }) { Text("分享上次采集的 TXT") }
                }
                if (BootCapture.shareError.isNotEmpty()) Text(BootCapture.shareError, color = MaterialTheme.colorScheme.error)
            } else {
                Text(when (phase) {
                    CapturePhase.Preparing -> "正在订阅两路日志…"
                    CapturePhase.Recording -> "正在记录启动过程，可在启动完成后结束采集。"
                    CapturePhase.Finishing -> "正在接收剩余日志并保存 TXT…"
                })
                Text("BMC  ${BootCapture.bmcBytes} B     APP  ${BootCapture.uartBytes} B",
                    style = MaterialTheme.typography.bodyMedium)
                Button(shape = MaterialTheme.shapes.small, onClick = BootCapture::finish, enabled = phase == CapturePhase.Recording) {
                    Text("完成采集")
                }
            }
        }
    }
}
