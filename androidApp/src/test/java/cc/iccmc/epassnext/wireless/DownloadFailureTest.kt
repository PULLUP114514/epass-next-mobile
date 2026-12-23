package cc.iccmc.epassnext.wireless

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadFailureTest {
    @Test fun renamedDocumentAndSourceAreIncludedWithoutRelyingOnTheException() {
        val failure = downloadFailure("/sd/from.bin", "content://phone/renamed.bin", IOException("write failed"))
        assertEquals("保存下载文件", failure.operation)
        assertEquals("手机目标：content://phone/renamed.bin\n通行证来源：/sd/from.bin", failure.path)
        assertTrue(failure.reason.contains("目标文件可能不完整"))
        assertTrue(failure.reason.contains("write failed"))
    }
}
