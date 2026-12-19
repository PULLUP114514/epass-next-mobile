package cc.iccmc.epassnext.manager

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import cc.iccmc.epassnext.manager.ui.screens.ForgetBondButton
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ForgetBondTest {
    @get:Rule val ui = createComposeRule()
    private val id = mutableStateOf("test-1")
    private val enabled = mutableStateOf(true)
    private val forgotten = mutableListOf<String>()

    @Before fun ShowButton() {
        ui.setContent {
            MaterialTheme {
                val selected = id.value
                ForgetBondButton(selected, enabled.value) { forgotten.add(selected) }
            }
        }
    }

    @Test fun OnlyExplicitConfirmationForgetsTheDevice() {
        ui.onNodeWithText("忘记绑定").performClick()
        ui.onNodeWithText("test-1", substring = true).assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("确认忘记").assertDoesNotExist()
        ui.runOnIdle { assertEquals(0, forgotten.size) }
        ui.onNodeWithText("忘记绑定").performClick()
        ui.onNodeWithText("确认忘记").performClick()
        ui.onNodeWithText("确认忘记").assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf("test-1"), forgotten) }
    }

    @Test fun ChangingDeviceClosesPendingConfirmation() {
        ui.onNodeWithText("忘记绑定").performClick()
        ui.runOnIdle { id.value = "test-2" }
        ui.onNodeWithText("确认忘记").assertDoesNotExist()
        ui.onNodeWithText("忘记绑定").performClick()
        ui.onNodeWithText("test-2", substring = true).assertIsDisplayed()
        ui.runOnIdle { assertEquals(0, forgotten.size) }
    }

    @Test fun BusyOrUnidentifiedDeviceCannotBeForgotten() {
        ui.onNodeWithText("忘记绑定").performClick()
        ui.runOnIdle { enabled.value = false }
        ui.onNodeWithText("确认忘记").assertIsNotEnabled()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("忘记绑定").assertIsNotEnabled()
        ui.runOnIdle { id.value = ""; enabled.value = true }
        ui.onNodeWithText("忘记绑定").assertIsNotEnabled()
    }
}
