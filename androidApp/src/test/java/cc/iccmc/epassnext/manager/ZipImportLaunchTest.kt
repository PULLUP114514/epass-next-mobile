package cc.iccmc.epassnext.manager

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZipImportLaunchTest {
    @Test fun restoredLaunchIsNotANewImport() {
        assertTrue(shouldDispatchLaunch(restored = false, fromHistory = false))
        assertFalse(shouldDispatchLaunch(restored = true, fromHistory = false))
        assertFalse(shouldDispatchLaunch(restored = false, fromHistory = true))
        assertFalse(shouldDispatchLaunch(restored = true, fromHistory = true))
    }
}
