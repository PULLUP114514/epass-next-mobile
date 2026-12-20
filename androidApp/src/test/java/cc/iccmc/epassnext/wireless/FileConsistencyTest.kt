package cc.iccmc.epassnext.wireless

import androidx.lifecycle.SavedStateHandle
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileConsistencyTest {
    @get:Rule val cache = TemporaryFolder()

    @Test fun repeatedNamesAndRevisionsStopBeforePublishingRows() {
        val seen = mutableSetOf<String>()
        WirelessFiles.DirectoryPage(listOf("a"), 1).accept(seen)
        for (names in listOf(listOf("a"), listOf("b", "a"), listOf("b", "b"))) {
            assertThrows(WirelessFiles.DirectoryChanged::class.java) {
                WirelessFiles.DirectoryPage(names, 2).accept(seen)
            }
            assertEquals(setOf("a"), seen)
        }
        val revision = 1L shl 62
        var next = revision + 1
        var errno = 0
        val files = WirelessFiles {
            ByteBuffer.wrap(it.copyOf(32)).order(LITTLE_ENDIAN)
                .putLong(16, next).putInt(12, errno).putInt(24, 3).putInt(28, 0).array() + byteArrayOf(1, 0, 65)
        }
        assertEquals(next, files.listPage("/", 0).next)
        next++
        assertEquals(next, files.listPage("/", revision + 1).next)
        next += 1L shl 32
        assertThrows(WirelessFiles.DirectoryChanged::class.java) { files.listPage("/", revision + 1) }
        errno = 116
        assertThrows(WirelessFiles.DirectoryChanged::class.java) { files.listPage("/", revision + 1) }
    }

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

    @Test fun interruptedDocumentIsReportedWithoutOpeningItAgain() = runBlocking {
        val journal = DownloadJournal(cache.root)
        val active = journal.start("/device", "content://phone/active")
        assertTrue(journal.interrupted().isEmpty())
        val orphan = cache.newFile("save-42.pending")
        orphan.writeText(downloadDetails("/device", "content://phone/new-name"))
        val vm = DeviceDownloads(SavedStateHandle())
        vm.recover(journal)
        assertTrue(vm.failure!!.path.contains("content://phone/new-name"))
        assertTrue(vm.failure!!.path.contains("/device"))
        assertTrue(active.exists())
        assertFalse(orphan.exists())
        journal.finish(active)
        assertTrue(cache.root.listFiles()!!.isEmpty())
    }
}
