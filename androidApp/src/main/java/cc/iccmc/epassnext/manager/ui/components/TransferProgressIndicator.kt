package cc.iccmc.epassnext.manager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cc.iccmc.epassnext.manager.model.TransferProgress

@Composable
fun TransferProgressIndicator(
    progress: TransferProgress,
    modifier: Modifier = Modifier
) {
    val fraction = if (progress.totalBytes > 0) {
        progress.bytesTransferred.toFloat() / progress.totalBytes.toFloat()
    } else null

    Column(modifier = modifier.padding(16.dp)) {
        Text(
            text = if (progress.isUpload) "上传中: ${progress.fileName}"
            else "下载中: ${progress.fileName}",
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(modifier = Modifier.height(8.dp))
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = if (progress.totalBytes > 0) {
                "${formatBytes(progress.bytesTransferred)} / ${formatBytes(progress.totalBytes)}"
            } else {
                formatBytes(progress.bytesTransferred)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB"
    }
}
