package cc.iccmc.epassnext.manager

import android.app.Application
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import cc.iccmc.epassnext.manager.model.MaterialInfo
import cc.iccmc.epassnext.manager.model.MaterialStorage
import cc.iccmc.epassnext.manager.ui.screens.LocalMaterialList
import cc.iccmc.epassnext.manager.viewmodel.MaterialsViewModel
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class MaterialSendTest {
    @get:Rule val ui = createComposeRule()
    private val materials = listOf("素材甲", "素材乙").map { MaterialInfo(it, it, "", "", null) }
    private lateinit var model: MaterialsViewModel
    private val sends = mutableListOf<Pair<String, MaterialStorage>>()

    @Before fun ShowList() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        model = ui.runOnIdle { MaterialsViewModel(app) }
        ui.setContent {
            LocalMaterialList(
                materials, model,
                sendSelection = { sends.add(model.batch.items.single().uuid to model.batch.storage) },
                exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {},
                onPreview = {}
            )
        }
    }

    private fun OpenSend(index: Int) {
        ui.onAllNodesWithContentDescription("更多")[index].performClick()
        ui.onNodeWithText("发送到设备").performClick()
        ui.onNodeWithText("选择上传位置").assertIsDisplayed()
        ui.onNodeWithText("系统盘").assertIsSelected()
    }

    @Test fun CancelDoesNotStartSelectionOrCarryOverTheDisk() {
        OpenSend(0)
        ui.onNodeWithText("数据盘").performClick()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("选择上传位置").assertDoesNotExist()
        ui.runOnIdle {
            assertFalse(model.batch.selecting)
            assertTrue(sends.isEmpty())
        }
        OpenSend(1)
        ui.onNodeWithText("发送").performClick()
        ui.runOnIdle { assertEquals(listOf(materials[1].uuid to MaterialStorage.NAND), sends) }
    }

    @Test fun ConfirmSendsOnlyTheChosenMaterialToTheDataDisk() {
        OpenSend(1)
        ui.onNodeWithText("数据盘").performClick().assertIsSelected()
        ui.runOnIdle {
            assertFalse(model.batch.selecting)
            assertTrue(sends.isEmpty())
        }
        ui.onNodeWithText("发送").performClick()
        ui.onNodeWithText("选择上传位置").assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf(materials[1].uuid to MaterialStorage.SD), sends) }
    }

    @Test fun LongPressStillEntersMultiSelectDirectly() {
        ui.onNodeWithText("素材甲").performTouchInput { longClick() }
        ui.onNodeWithText("选择上传位置").assertDoesNotExist()
        ui.onNodeWithText("素材乙").performClick()
        ui.runOnIdle {
            assertTrue(model.batch.selecting)
            assertEquals(materials.map { it.uuid }, model.batch.items.map { it.uuid })
            assertTrue(sends.isEmpty())
        }
    }
}
