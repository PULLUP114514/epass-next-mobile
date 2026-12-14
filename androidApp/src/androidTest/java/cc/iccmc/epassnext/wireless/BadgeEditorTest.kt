package cc.iccmc.epassnext.wireless

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BadgeEditorTest {
    @get:Rule val ui = createComposeRule()
    private val canvas get() = ui.onNodeWithContentDescription("32 × 32 像素画布")
    private val blank = packBadge(intArrayOf(0, 0xf800, 0x7e0, 31)) { _, _ -> 0 }
    private var saved: ByteArray? = null
    private var cancelled = false

    private fun start(icon: ByteArray = blank) {
        ui.setContent {
            MaterialTheme { BadgeEditor(icon, onCancel = { cancelled = true }) { saved = it } }
        }
    }

    private fun finish(): ByteArray {
        ui.onNodeWithText("完成").performClick()
        return ui.runOnIdle { requireNotNull(saved) }
    }

    @Test fun strokesUndoAsAUnitAndRedoAfterRotation() {
        val restore = StateRestorationTester(ui)
        restore.setContent {
            MaterialTheme { BadgeEditor(blank, onCancel = { fail() }) { saved = it } }
        }
        ui.onNodeWithContentDescription("颜色 2").performClick()
        canvas.performTouchInput {
            swipe(Offset(width / 64f, height / 64f), Offset(width * 63 / 64f, height / 64f), durationMillis = 80)
        }
        ui.onNodeWithContentDescription("撤销").performClick()
        ui.onNodeWithContentDescription("撤销").assertIsNotEnabled()
        restore.emulateSavedInstanceStateRestore()
        ui.onNodeWithContentDescription("重做").performClick()
        assertArrayEquals(blank.badgeLine(0, 31, 1), finish())
    }

    @Test fun pinchMovesOnlyViewportAndRetainsPresetEncoding() {
        val preset = byteArrayOf(3, 0)
        start(preset)
        canvas.performTouchInput {
            val delta = Offset(width * .1f, 0f)
            pinch(start0 = center - delta, start1 = center + delta, end0 = center - delta * 3f, end1 = center + delta * 3f)
        }
        ui.onNodeWithText("100%").assertDoesNotExist()
        ui.onNodeWithContentDescription("撤销").assertIsNotEnabled()
        assertArrayEquals(preset, finish())
    }

    @Test fun fillPickerAndEraserShareIndexedPalette() {
        start()
        ui.onNodeWithText("填充").performClick()
        canvas.performTouchInput { click(center) }
        ui.onNodeWithContentDescription("颜色 4").performClick()
        ui.onNodeWithText("取色").performClick()
        canvas.performTouchInput { click(center) }
        ui.onNodeWithContentDescription("颜色 3").assertIsSelected()
        ui.onNodeWithText("画笔").assertIsSelected()
        ui.onNodeWithText("橡皮").performClick()
        canvas.performTouchInput { click(Offset(width / 64f, height / 64f)) }
        val edited = finish()
        assertEquals(0, edited.badgeIndex(0))
        assertEquals(1023, (0..1023).count { edited.badgeIndex(it) == 2 })
    }

    @Test fun mirroredLineIsOneHistoryEntry() {
        start()
        ui.onNodeWithText("左右对称").performClick()
        ui.onNodeWithText("上下对称").performClick()
        ui.onNodeWithText("直线").performClick()
        canvas.performTouchInput { swipe(center / 32f, Offset(width * 7 / 64f, height / 64f)) }
        ui.onNodeWithContentDescription("撤销").performClick()
        ui.onNodeWithContentDescription("撤销").assertIsNotEnabled()
        ui.onNodeWithContentDescription("重做").performClick()
        val pixels = finish()
        assertEquals(16, (0..1023).count { pixels.badgeIndex(it) == 2 })
        assertEquals(2, pixels.badgeIndex(1023))
    }

    @Test fun cancellingEditsDoesNotReplaceInput() {
        val input = presetBadge(1)
        val original = input.copyOf()
        start(input)
        ui.onNodeWithContentDescription("画布操作").performClick()
        ui.onNodeWithText("清空画布").performClick()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("继续编辑").performClick()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("放弃修改").performClick()
        assertTrue(cancelled)
        assertNull(saved)
        assertArrayEquals(original, input)
    }
}
