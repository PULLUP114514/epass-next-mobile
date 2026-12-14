package cc.iccmc.epassnext.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun DeviceIdentity(palette: NextPalette, status: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            SilkWordmark(Modifier.widthIn(max = 176.dp).fillMaxWidth().aspectRatio(2f))
            BasicText(status, style = TextStyle(color = Color(palette.muted), fontSize = 15.sp, lineHeight = 22.sp))
        }
        DeviceMark(palette, Modifier.size(width = 69.dp, height = 82.dp))
    }
}

@Composable
internal expect fun SilkWordmark(modifier: Modifier)

@Composable
private fun DeviceMark(p: NextPalette, modifier: Modifier) {
    Canvas(modifier) {
        val unit = minOf(size.width / 68f, size.height / 84f)
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun rect(x: Float, y: Float, w: Float, h: Float, color: Long, stroke: Float = 0f) {
            val bounds = Size(w * unit, h * unit)
            if (stroke > 0) drawRect(Color(color), point(x, y), bounds, style = Stroke(stroke * unit))
            else drawRect(Color(color), point(x, y), bounds)
        }
        val guide = Color(p.rule).copy(alpha = .65f)
        for (i in 0..6) drawLine(guide, point(3f + i * 10f, 7f), point(3f + i * 10f, 78f), unit * .5f)
        for (i in 0..7) drawLine(guide, point(3f, 7f + i * 10f), point(64f, 7f + i * 10f), unit * .5f)
        rect(17f, 5f, 38f, 74f, p.panel)
        rect(17f, 5f, 38f, 74f, p.ink, 1.5f)
        rect(29f, 9f, 14f, 2f, p.muted)
        rect(20f, 15f, 32f, 57f, p.inset)
        rect(20f, 15f, 32f, 57f, p.rule, 1f)
        drawCircle(Color(p.action), 10f * unit, point(36f, 41f), style = Stroke(1.5f * unit))
        drawLine(Color(p.ink), point(24f, 50f), point(48f, 32f), unit)
        rect(31f, 75f, 10f, 1.5f, p.ink)
    }
}
