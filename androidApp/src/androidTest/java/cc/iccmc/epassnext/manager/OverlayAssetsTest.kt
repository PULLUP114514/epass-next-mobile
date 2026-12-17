package cc.iccmc.epassnext.manager

import androidx.test.platform.app.InstrumentationRegistry
import cc.iccmc.epassnext.manager.material.pass.C8Assets
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayAssetsTest {
    @Test fun loadsOverlayLayersFromInstalledApk() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val layers = C8Assets.fromAssetManager(assets)
        assertTrue(layers.akBar.pixels.isNotEmpty())
    }
}
