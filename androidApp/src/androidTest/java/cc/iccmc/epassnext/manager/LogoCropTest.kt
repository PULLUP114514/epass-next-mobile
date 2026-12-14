package cc.iccmc.epassnext.manager

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import com.canhub.cropper.CropImageView
import cc.iccmc.epassnext.manager.image.StudioArtwork
import cc.iccmc.epassnext.manager.ui.components.LogoCropDialog
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LogoCropTest {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun withImage(action: (Uri) -> Unit) {
        val file = File.createTempFile("logo-", ".png", context.cacheDir)
        try {
            val image = Bitmap.createBitmap(3600, 1200, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            val paint = Paint()
            listOf(Color.RED, Color.GREEN, Color.BLUE).forEachIndexed { index, color ->
                paint.color = color
                canvas.drawRect(index * 1200f, 0f, (index + 1) * 1200f, 1200f, paint)
            }
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            image.recycle()
            action(Uri.fromFile(file))
        } finally {
            file.delete()
        }
    }

    @Test fun cropUsesOriginalPixelsThenRotatesAndFullImageKeepsBlackBars() = withImage { uri ->
        val preview = StudioArtwork.load(context, uri, StudioArtwork.LOGO_PREVIEW_SIDE)
        val side = preview.height
        val crop = StudioArtwork.loadLogo(context, uri, Rect(side / 2, 0, side * 3 / 2, side), 90)
        assertEquals(480, crop.width)
        assertEquals(480, crop.height)
        assertEquals(Color.RED, crop.getPixel(240, 60))
        assertEquals(Color.GREEN, crop.getPixel(240, 420))
        val original = StudioArtwork.loadLogo(context, uri, null, 0)
        val full = StudioArtwork(original, false).render()
        assertEquals(Color.BLACK, full.getPixel(240, 60))
        assertEquals(Color.GREEN, full.getPixel(240, 240))
        assertEquals(Color.BLUE, full.getPixel(425, 240))
    }

    @Test fun cropWindowMovesAndRotatesWithFixedAspect() = withImage { uri ->
        var selected: Rect? = null
        var degrees = 0
        ui.setContent {
            MaterialTheme {
                LogoCropDialog(uri, null, 0, onCancel = { fail() }) { rect, rotation ->
                    selected = rect
                    degrees = rotation
                }
            }
        }
        ui.waitUntil(5000) { ui.onAllNodes(hasText("完成") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("正方形裁剪框").performTouchInput {
            val start = Offset(width * 0.09f, width * 0.06f)
            val end = Offset(width * 0.04f, width * 0.03f)
            pinch(start0 = center - start, end0 = center - end, start1 = center + start, end1 = center + end)
        }
        onView(isAssignableFrom(CropImageView::class.java)).check { view, error ->
            if (error != null) throw error
            val bounds = requireNotNull((view as CropImageView).cropWindowRect)
            assertEquals(bounds.toString(), bounds.width(), bounds.height(), 1f)
        }
        ui.onNodeWithText("完成").performClick()
        ui.runOnIdle {
            val rect = requireNotNull(selected)
            assertTrue(rect.toString(), rect.width() in 1..799)
            assertEquals(rect.width(), rect.height())
        }
        ui.onNodeWithText("重置").performClick()
        ui.onNodeWithText("完成").performClick()
        ui.runOnIdle {
            val reset = requireNotNull(selected)
            assertEquals(reset.toString(), 800, reset.width())
        }
        ui.onNodeWithContentDescription("正方形裁剪框").performTouchInput {
            swipe(center, center + Offset(width * 0.36f, 0f))
        }
        ui.onNodeWithText("旋转 90°").performClick()
        ui.onNodeWithText("完成").performClick()
        ui.runOnIdle {
            val rect = requireNotNull(selected)
            assertEquals(90, degrees)
            assertEquals(rect.width(), rect.height())
            assertTrue(rect.toString(), rect.centerX() > 1600)
        }
    }
}
