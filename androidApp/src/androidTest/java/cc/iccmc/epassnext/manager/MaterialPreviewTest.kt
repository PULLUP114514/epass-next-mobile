package cc.iccmc.epassnext.manager

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import cc.iccmc.epassnext.manager.material.EpConfig
import cc.iccmc.epassnext.manager.material.LocalMaterialStore
import cc.iccmc.epassnext.manager.ui.screens.LocalMaterialList
import cc.iccmc.epassnext.manager.ui.screens.MaterialPreviewDialog
import cc.iccmc.epassnext.manager.viewmodel.MaterialsViewModel
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class MaterialPreviewTest {
    @get:Rule val ui = createComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val store = LocalMaterialStore(app)
    private val id = UUID.randomUUID().toString()
    private val dir = store.materialDir(id)

    @After fun cleanUp() { dir.deleteRecursively() }

    private fun showMaterial(loop: String) {
        dir.mkdirs()
        dir.resolve("epconfig.json").writeText(
            """{"version":3,"uuid":"$id","name":"本机测试","loop":{"file":"$loop"}}"""
        )
        val info = EpConfig.parseWithFiles(dir)
        val model = ui.runOnIdle { MaterialsViewModel(app) }
        ui.setContent {
            LocalMaterialList(listOf(info), model, sendSelection = {},
                exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {})
        }
    }

    @Test fun cardAndMenuPreviewTheConfiguredLoopAndFileInfoIsSeparate() {
        val video = dir.resolve("media/local clip.mp4")
        video.parentFile!!.mkdirs()
        // A broken video should reach retry without tapping Play.
        video.writeBytes(byteArrayOf(1, 2, 3))
        dir.resolve("intro.mp4").writeBytes(byteArrayOf(4))
        showMaterial("media/local clip.mp4")
        val info = EpConfig.parseWithFiles(dir)
        assertEquals(video, store.getLoopFile(info))
        assertNull(store.getLoopFile(info.copy(loopRelativePath = "../intro.mp4")))
        assertNull(store.getLoopFile(info.copy(loopRelativePath = "missing.mp4")))

        fun checkPreview() {
            ui.waitUntil(8_000) { ui.onAllNodesWithText("重试播放").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("播放循环预览").assertDoesNotExist()
            ui.onNodeWithText("文件列表").assertDoesNotExist()
            ui.onNodeWithText("导入本机", substring = true).assertDoesNotExist()
            ui.onNodeWithContentDescription("关闭预览").performClick()
        }
        ui.onNodeWithText("本机测试").performClick()
        checkPreview()
        ui.onNodeWithContentDescription("更多").performClick()
        ui.onNodeWithText("预览").performClick()
        checkPreview()
        ui.onNodeWithContentDescription("更多").performClick()
        ui.onNodeWithText("文件信息").performClick()
        ui.onNodeWithText(id).assertExists()
        ui.onNodeWithText("文件列表").assertExists()
        ui.onNodeWithText("media/local clip.mp4", substring = true).assertExists()
        ui.onNodeWithContentDescription("关闭预览").assertDoesNotExist()
    }

    private fun checkStillImage(file: String, loop: String) {
        dir.mkdirs()
        dir.resolve(file).outputStream().use {
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        showMaterial(loop)
        ui.onNodeWithText("本机测试").performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithContentDescription("素材封面").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("播放循环预览").assertDoesNotExist()
        ui.onNodeWithText("重试播放").assertDoesNotExist()
        ui.onNodeWithContentDescription("返回封面").assertDoesNotExist()
    }

    @Test fun missingLoopShowsLocalIconWithoutPlayButton() = checkStillImage("icon.png", "missing.mp4")

    @Test fun imageLoopIsShownDirectly() = checkStillImage("still.png", "still.png")

    @Test fun onlinePreviewKeepsTheCoverAndWaitsForPlay() {
        ui.setContent {
            MaterialPreviewDialog(
                name = "在线测试", subtitle = "", description = "",
                video = Uri.parse("https://example.invalid/preview.mp4"),
                cover = { Text("在线封面") }, onDismiss = {},
            ) { Text("导入本机") }
        }
        ui.onNodeWithText("在线封面").assertExists()
        ui.onNodeWithText("导入本机").assertExists()
        ui.onNodeWithText("播放循环预览").assertExists()
        ui.onNodeWithContentDescription("返回封面").assertDoesNotExist()
    }
}
