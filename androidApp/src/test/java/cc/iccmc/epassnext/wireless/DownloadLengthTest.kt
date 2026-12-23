package cc.iccmc.epassnext.wireless

import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadLengthTest {
    @Test fun changesToSourceLengthFailBeforeSavingEvenForEmptyFiles() {
        for (size in listOf(0L, 3L, 2000L)) {
            var endSize = size
            val files = WirelessFiles {
                val frame = ByteBuffer.wrap(it.copyOf(32)).order(LITTLE_ENDIAN)
                val stat = frame.getShort(6).toInt() == 1
                val body = if (stat) ByteBuffer.allocate(20).order(LITTLE_ENDIAN)
                    .putLong(endSize).putInt(16, 0x8000).array() else ByteArray(frame.getInt(24))
                frame.putInt(28, 0).putInt(24, body.size).putLong(16, frame.getLong(16) + body.size).array() + body
            }
            files.readTo("/file", size) {}
            endSize += 3
            assertThrows(IllegalStateException::class.java) { files.readTo("/file", size) {} }
        }
    }
}
