package cc.iccmc.epassnext.manager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cc.iccmc.epassnext.manager.ui.FileOperationError

@Composable
internal fun FloatingError(message: String?, onClose: () -> Unit) {
    if (message == null) return
    FloatingErrorBar(onClose) { Text(message) }
}

@Composable
internal fun FloatingFileError(operation: String, path: String, reason: String, onClose: () -> Unit) {
    FloatingErrorBar(onClose) { FileOperationError(operation, path, reason) }
}

@Composable
private fun FloatingErrorBar(onClose: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().imePadding().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
        Snackbar(
            modifier = Modifier.widthIn(max = 560.dp).semantics { liveRegion = LiveRegionMode.Polite },
            action = {
                TextButton(
                    onClick = onClose,
                    shape = MaterialTheme.shapes.small,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.inverseOnSurface)
                ) { Text("关闭") }
            }
        ) { content() }
    }
}
