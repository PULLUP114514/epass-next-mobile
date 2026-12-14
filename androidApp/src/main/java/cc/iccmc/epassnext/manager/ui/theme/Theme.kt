package cc.iccmc.epassnext.manager.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cc.iccmc.epassnext.design.NextDesign
import cc.iccmc.epassnext.manager.R

val LocalNextPalette = staticCompositionLocalOf { NextDesign.loneTrail }
val LocalDataFont = staticCompositionLocalOf<FontFamily> { FontFamily.Monospace }

@Composable
fun EPass管理器Theme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val palette = if (darkTheme) NextDesign.sableOps else NextDesign.loneTrail
    val base = if (darkTheme) darkColorScheme() else lightColorScheme()
    val page = Color(palette.page)
    val panel = Color(palette.panel)
    val inset = Color(palette.inset)
    val ink = Color(palette.ink)
    val muted = Color(palette.muted)
    val accent = Color(palette.actionInk)
    val actionTint = Color(palette.actionTint)
    val data = Color(palette.data)
    val scheme = base.copy(
        primary = accent, onPrimary = if (darkTheme) Color(palette.actionText) else panel,
        primaryContainer = actionTint, onPrimaryContainer = ink, inversePrimary = Color(palette.action),
        secondary = data, onSecondary = if (darkTheme) page else panel, secondaryContainer = inset, onSecondaryContainer = ink,
        tertiary = muted, onTertiary = panel, tertiaryContainer = inset, onTertiaryContainer = ink,
        background = page, onBackground = ink, surface = panel, onSurface = ink, surfaceVariant = inset,
        onSurfaceVariant = muted, surfaceTint = Color.Transparent, inverseSurface = ink, inverseOnSurface = panel,
        surfaceDim = inset, surfaceBright = panel, surfaceContainerLowest = page, surfaceContainerLow = panel,
        surfaceContainer = panel, surfaceContainerHigh = inset, surfaceContainerHighest = inset,
        outline = muted, outlineVariant = Color(palette.rule), error = Color(palette.danger),
        onError = if (darkTheme) page else panel, errorContainer = Color(palette.dangerTint), onErrorContainer = ink,
    )
    val display = remember(darkTheme) {
        if (darkTheme) FontFamily(Font(R.font.chakra_petch_bold, FontWeight.Bold)) else FontFamily(Font(R.font.jost))
    }
    val body = remember(darkTheme) { if (darkTheme) FontFamily(Font(R.font.barlow)) else display }
    val mono = remember(darkTheme) { FontFamily(Font(if (darkTheme) R.font.ibm_plex_mono else R.font.space_mono)) }
    val typography = remember(display, body) {
        fun bodyStyle(size: Int, height: Int) = TextStyle(fontFamily = body, fontSize = size.sp, lineHeight = height.sp)
        fun heading(size: Int, height: Int) = TextStyle(fontFamily = display, fontWeight = FontWeight.Bold, fontSize = size.sp, lineHeight = height.sp)
        Typography(
            displaySmall = heading(38, 44), headlineLarge = heading(32, 38), headlineMedium = heading(26, 32),
            headlineSmall = heading(22, 28), titleLarge = heading(20, 26), titleMedium = heading(16, 22),
            titleSmall = heading(14, 20), bodyLarge = bodyStyle(16, 24), bodyMedium = bodyStyle(15, 22),
            bodySmall = bodyStyle(13, 19), labelLarge = bodyStyle(14, 20), labelMedium = bodyStyle(13, 18), labelSmall = bodyStyle(12, 16),
        )
    }
    val cut = CutCornerShape(bottomEnd = if (darkTheme) 10.dp else 6.dp)
    val shapes = Shapes(extraSmall = RoundedCornerShape(2.dp), small = RoundedCornerShape(2.dp),
        medium = cut, large = cut, extraLarge = cut)
    CompositionLocalProvider(LocalNextPalette provides palette, LocalDataFont provides mono) {
        MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes, content = content)
    }
}
