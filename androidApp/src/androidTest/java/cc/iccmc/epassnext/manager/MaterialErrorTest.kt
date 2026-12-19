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
        ui.onNodeWithText("关闭").performClick()
        popup.assertDoesNotExist()
        assertNull(model.error.value)
    }
}
