package cc.iccmc.epassnext.manager.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

@Composable
internal fun ColorPickerDialog(
    initial: Long,
    onConfirm: (Long) -> Unit,
    onDismiss: () -> Unit,
    title: String = "选择颜色",
) {
    val initialHsv = remember(initial) {
        val argb = (initial or 0xFF000000L).toInt()
        val arr = FloatArray(3)
        android.graphics.Color.colorToHSV(argb, arr)
        arr
    }
    var hue by rememberSaveable { mutableStateOf(initialHsv[0]) }
    var sat by rememberSaveable { mutableStateOf(initialHsv[1]) }
    var value by rememberSaveable { mutableStateOf(initialHsv[2]) }

    val currentArgb = remember(hue, sat, value) {
        android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value))
    }
    val currentColorLong = (currentArgb.toLong() and 0xFFFFFFFFL) or 0xFF000000L

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        confirmButton = {
            TextButton(onClick = { onConfirm(currentColorLong) }) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(currentArgb)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        colorToHex(currentColorLong),
                        color = if (Color(currentArgb).luminance() > 0.18f) Color.Black else Color.White,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                ColorSliderRow(
                    label = "色相",
                    value = hue,
                    valueRange = 0f..360f,
                    trackBrush = Brush.horizontalGradient(
                        (0..360 step 30).map { Color.hsv(it.toFloat(), 1f, 1f) }
                    ),
                    onChange = { hue = it },
                )
                ColorSliderRow(
                    label = "饱和度",
                    value = sat,
                    valueRange = 0f..1f,
                    trackBrush = Brush.horizontalGradient(
                        listOf(Color.White, Color.hsv(hue, 1f, value.coerceAtLeast(0.05f)))
                    ),
                    onChange = { sat = it },
                )
                ColorSliderRow(
                    label = "明度",
                    value = value,
                    valueRange = 0f..1f,
                    trackBrush = Brush.horizontalGradient(
                        listOf(Color.Black, Color.hsv(hue, sat, 1f))
                    ),
                    onChange = { value = it },
                )
            }
        },
    )
}

@Composable
private fun ColorSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    trackBrush: Brush,
    onChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .padding(horizontal = 10.dp)
                    .fillMaxWidth()
                    .height(14.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(trackBrush)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(7.dp))
            )
            Slider(
                value = value,
                onValueChange = onChange,
                valueRange = valueRange,
                modifier = Modifier.fillMaxWidth(),
                colors = SliderDefaults.colors(
                    activeTrackColor = Color.Transparent,
                    inactiveTrackColor = Color.Transparent,
                    activeTickColor = Color.Transparent,
                    inactiveTickColor = Color.Transparent,
                    disabledActiveTrackColor = Color.Transparent,
                    disabledInactiveTrackColor = Color.Transparent,
                ),
            )
        }
    }
}

internal fun colorToHex(argb: Long): String {
    val r = ((argb shr 16) and 0xFFL).toInt()
    val g = ((argb shr 8) and 0xFFL).toInt()
    val b = (argb and 0xFFL).toInt()
    return String.format("#%02X%02X%02X", r, g, b)
}
