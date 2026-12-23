package cc.iccmc.epassnext.manager.ui.screens

import cc.iccmc.epassnext.manager.ui.components.formatFileSize
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cc.iccmc.epassnext.manager.material.BatchPhase
import cc.iccmc.epassnext.manager.material.MaterialBatch
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.model.MaterialStorage
import cc.iccmc.epassnext.manager.ui.FileOperationError

@Composable
internal fun MaterialSelection(batch: MaterialBatch, materials: List<MaterialInfo>, send: () -> Unit) {
    val progress by batch.progress.collectAsState()
    fun size(n: Long) = formatFileSize(n)
    val selected = batch.items.map { it.uuid }.toSet()
    val total = materials.filter { it.uuid in selected }.sumOf { it.bytes ?: 0L }
    val completed = batch.items.count { it.uploaded }
    val all = materials.isNotEmpty() && materials.all { info -> batch.items.any { it.uuid == info.uuid } }
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (batch.canEditSelection) "已选 ${batch.items.size} 项 · ${size(total)}" else "已发送 $completed / ${batch.items.size}",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (batch.canEditSelection) TextButton(onClick = { batch.selectAll(materials) }) {
                    Text(if (all) "取消全选" else "全选")
                }
                TextButton(onClick = batch::leaveSelection, enabled = !batch.running) {
                    Text(if (completed == batch.items.size && completed > 0) "完成" else "退出多选")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (batch.canEditSelection) MaterialStorage.entries.forEach { target ->
                    FilterChip(selected = target == batch.storage, onClick = { batch.chooseStorage(target) },
                        label = { Text(target.displayLabel) })
                } else Text(batch.storage.displayLabel, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.weight(1f))
                if (batch.phase == BatchPhase.Sending) {
                    OutlinedButton(shape = MaterialTheme.shapes.small, onClick = batch::pauseAfterItem, enabled = !batch.pauseRequested) {
                        Text(if (batch.pauseRequested) "正在暂停" else "暂停后续发送和等待")
                    }
                } else if (!batch.running && batch.needsRefresh) {
                    Button(shape = MaterialTheme.shapes.small, onClick = batch::retryRefresh) { Text("重试提交索引") }
                } else if (!batch.running && (batch.remaining > 0 || batch.canEditSelection)) {
                    Button(shape = MaterialTheme.shapes.small, onClick = send, enabled = batch.remaining > 0) {
                        Text(if (batch.phase == BatchPhase.Finished && batch.remaining > 0) "重试剩余项" else "发送")
                    }
                }
            }
            when (batch.phase) {
                BatchPhase.Checking -> Text("正在通过蓝牙检查容量…")
                BatchPhase.Connecting -> Text("正在连接设备热点…")
                BatchPhase.Sending -> {
                    val p = progress
                    Text(listOfNotNull(batch.currentItem?.name, p?.let { "${it.name} · ${size(it.bytes)} / ${size(it.total)}" }).joinToString("  "))
                    if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { if (p.total > 0) (p.bytes.toFloat() / p.total).coerceIn(0f, 1f) else 0f },
                        modifier = Modifier.fillMaxWidth())
                }
                else -> {}
            }
            if (batch.message.isNotBlank()) Text(batch.message, style = MaterialTheme.typography.bodySmall)
            batch.failure?.let { FileOperationError(it.operation, it.path, it.reason) }
        }
    }
    batch.shortage?.let {
        val detail = "${batch.storage.displayLabel}可用 ${size(it.available)}，所选素材预计需要 ${size(it.needed)}。请减少选择或更换目标盘。"
        AlertDialog(onDismissRequest = batch::dismissShortage,
            title = { FileOperationError("检查素材存储容量", batch.targetPath, "设备存储空间不足。$detail") },
            text = { Text(detail) },
            confirmButton = { TextButton(onClick = batch::dismissShortage) { Text("返回选择") } })
    }
}
