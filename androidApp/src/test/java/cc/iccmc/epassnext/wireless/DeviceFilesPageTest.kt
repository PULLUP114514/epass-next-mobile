package cc.iccmc.epassnext.wireless

import org.junit.Assert.*
import org.junit.Test

class DeviceFilesPageTest {
    @Test fun defaultDirectoryDoesNotRestrictNavigation() {
        for (path in listOf("/", "/root", "/sd/音乐", "/lib/libatomic.so")) assertTrue(validDevicePath(path))
        for (path in listOf("", "root", "/root/..", "/sd//a", "/./a")) assertFalse(validDevicePath(path))
    }

    @Test fun onlyPrefetchNearTheEndOfAnIdleList() {
        assertFalse(shouldLoadDirectory(40, 34, 40L, false))
        assertTrue(shouldLoadDirectory(40, 35, 40L, false))
        assertTrue(shouldLoadDirectory(3, 2, 3L, false))
        assertFalse(shouldLoadDirectory(3, -1, 3L, false))
        assertFalse(shouldLoadDirectory(40, 39, 40L, true))
        assertFalse(shouldLoadDirectory(40, 39, null, false))
    }

    @Test fun offsetsAreBytePositions() {
        assertEquals(16L, parseFileOffset(" 0X10 ", 17))
        assertEquals(16L, parseFileOffset("16", 17))
        for (value in listOf("-1", "17", "0x11", "0x", "0xFFFFFFFFFFFFFFFF"))
            assertNull(parseFileOffset(value, 17))
    }

    @Test fun hexRowsAlignPrintableAndPartialBytes() {
        val data = byteArrayOf(0, 32, 65, -1, 126, 127)
        assertEquals("00000600  00 20 41 ff  . A.", hexRow(data, 0, 4, 1536, 8))
        assertEquals("00000604  7e 7f        ~.", hexRow(data, 4, 4, 1536, 8))
        assertEquals("100000000  7e 7f  ~.", hexRow(data, 4, 2, 0xfffffffcL, 9))
    }
}
