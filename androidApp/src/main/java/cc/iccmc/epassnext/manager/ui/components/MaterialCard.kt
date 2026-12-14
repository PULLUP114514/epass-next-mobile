package cc.iccmc.epassnext.manager.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cc.iccmc.epassnext.manager.model.MaterialInfo
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun formatFileSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val unit = when {
        bytes >= (1L shl 30) -> 30 to "GiB"
        bytes >= (1L shl 20) -> 20 to "MiB"
        else -> 10 to "KiB"
    }
    val count = bytes.toDouble() / (1L shl unit.first)
    return (if (count < 10) "%.1f" else "%.0f").format(count) + " " + unit.second
}

@Composable
fun MaterialCard(
    info: MaterialInfo,
    iconFile: File?,
    menuItems: List<MaterialMenuItem>,
    modifier: Modifier = Modifier,
    badges: List<String> = emptyList(),
    checked: Boolean? = null,
    interactionEnabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    val touch = if (onClick == null) modifier else modifier.combinedClickable(
        enabled = interactionEnabled,
        role = if (checked == null) null else Role.Checkbox,
        onLongClickLabel = if (onLongClick != null) "选择素材" else null,
        onClick = onClick,
        onLongClick = onLongClick,
    )
    Card(
        modifier = (if (checked == null) touch else touch.semantics { toggleableState = ToggleableState(checked) }).fillMaxWidth(),
        border = if (checked == true) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(containerColor = if (checked == true) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier
                .padding(12.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (iconFile != null && iconFile.exists()) {
                val bitmap by produceState<ImageBitmap?>(null, iconFile, iconFile.lastModified()) {
                    value = null
                    value = withContext(Dispatchers.IO) {
                        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(iconFile.path, options)
                        val side = maxOf(options.outWidth, options.outHeight)
                        options.inJustDecodeBounds = false
                        var sample = 1
                        while (side / sample > 320) sample *= 2
                        options.inSampleSize = sample
                        BitmapFactory.decodeFile(iconFile.path, options)?.asImageBitmap()
                    }
                }
                val image = bitmap
                if (image != null) {
                    Image(
                        bitmap = image,
                        contentDescription = info.name,
                        modifier = Modifier.size(56.dp),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    PlaceholderIcon()
                }
            } else {
                PlaceholderIcon()
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Text content
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = info.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = info.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val chips = buildList {
                    info.bytes?.let { add(formatFileSize(it)) }
                    if (info.screen.isNotBlank()) add(info.screen)
                    addAll(badges)
                }
                if (chips.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        chips.forEach { label ->
                            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            // Menu
            if (checked != null) Checkbox(checked = checked, onCheckedChange = null)
            else Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "更多")
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    menuItems.forEach { item ->
                        DropdownMenuItem(
                            text = { Text(item.label) },
                            onClick = {
                                menuExpanded = false
                                item.onClick()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaceholderIcon() {
    Icon(
        imageVector = Icons.Default.Image,
        contentDescription = null,
        modifier = Modifier
            .size(56.dp)
            .padding(8.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

data class MaterialMenuItem(
    val label: String,
    val onClick: () -> Unit
)
