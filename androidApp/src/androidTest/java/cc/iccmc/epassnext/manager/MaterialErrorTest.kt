package cc.iccmc.epassnext.manager

import android.app.Application
import android.net.Uri
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import cc.iccmc.epassnext.manager.ui.screens.MaterialsScreen
import cc.iccmc.epassnext.manager.viewmodel.MaterialsViewModel
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MaterialErrorTest {
    @get:Rule val ui = createComposeRule()

    @Test fun errorFloatsAtBottomWithoutMovingContent() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = ui.runOnIdle { MaterialsViewModel(app) }
        ui.setContent { MaterialsScreen(model) {} }
        val tab = ui.onNodeWithText("本机")
        val before = tab.fetchSemanticsNode().boundsInRoot
        ui.runOnIdle { model.importZip(Uri.parse("android.resource://${app.packageName}/0")) }
        ui.waitUntil(5000) { model.error.value != null }
        val popup = ui.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        val bounds = popup.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val page = ui.onRoot().fetchSemanticsNode().boundsInRoot
        assertEquals(page.center.x, bounds.center.x, 1f)
        assertTrue(bounds.bottom < page.bottom && bounds.bottom > page.top + page.height * 0.85f)
        assertEquals(before, tab.fetchSemanticsNode().boundsInRoot)
        ui.onNodeWithContentDescription("查看文件错误详情").performClick()
        ui.onNodeWithText("文件操作失败").assertIsDisplayed()
        ui.onNodeWithText("导入素材 ZIP").assertExists()
        ui.onNodeWithText("文件规范").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("知道了").performClick()
        popup.assertIsDisplayed()
        ui.onNodeWithText("关闭").performClick()
        popup.assertDoesNotExist()
        assertNull(model.error.value)
    }

    @Test fun zipEntryIsOnlyShownInDetailsTogetherWithItsArchive() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = ui.runOnIdle { MaterialsViewModel(app) }
        ui.setContent { MaterialsScreen(model) {} }
        val archive = File.createTempFile("invalid-material", ".zip", app.cacheDir)
        val entry = "icons/bad?.png"
        try {
            ZipOutputStream(archive.outputStream()).use { it.putNextEntry(ZipEntry(entry)) }
            ui.runOnIdle { model.importZip(Uri.fromFile(archive)) }
            ui.waitUntil(5000) { model.error.value != null }
            ui.onNodeWithText(entry, substring = true).assertDoesNotExist()
            ui.onNodeWithContentDescription("查看文件错误详情").performClick()
            val path = requireNotNull(model.error.value).path
            assertTrue(path.contains(archive.name))
            assertTrue(path.contains(entry))
            ui.onNodeWithText(path).assertExists()
        } finally { archive.delete() }
    }
}
