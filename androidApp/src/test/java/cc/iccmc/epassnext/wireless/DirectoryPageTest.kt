package cc.iccmc.epassnext.wireless

import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.junit.Assert.*
import org.junit.Test

class DirectoryPageTest {
    private fun pages(vararg replies: Pair<Long, List<String>>): WirelessFiles {
        val pending = replies.iterator()
        return WirelessFiles { request ->
            val (cursor, names) = pending.next()
            val frame = ByteBuffer.wrap(request.copyOf(1948)).order(LITTLE_ENDIAN)
            assertEquals(4, frame.getShort(6).toInt())
            assertEquals(cursor, frame.getLong(16))
            frame.putLong(16, cursor + names.size)
            frame.putInt(28, 0)
            frame.position(32)
            for (name in names) {
                val bytes = name.encodeToByteArray()
                frame.putShort(bytes.size.toShort()).put(bytes)
            }
            frame.putInt(24, frame.position() - 32)
            frame.array().copyOf(frame.position())
        }
    }

    @Test fun ordinalPageChecksLastNameAndConfirmsEndWithEmptyRead() {
        val files = pages(0L to listOf("a", "b"), 1L to listOf("b", "c"),
            2L to listOf("c"), 3L to emptyList())
        assertEquals(listOf("a", "b", "c"), files.list("/"))
    }

    @Test fun deletionBeforeCursorAndRepeatedEntriesRequireRefresh() {
        for (next in listOf(listOf("c"), emptyList(), listOf("b", "a"), listOf("b", "c", "c"))) {
            val files = pages(0L to listOf("a", "b"), 1L to next)
            assertThrows(WirelessFiles.DirectoryChanged::class.java) { files.list("/") }
        }
    }

    @Test fun rejectedPageDoesNotPartiallyAppendNewNames() {
        val seen = linkedSetOf("a", "b")
        val page = WirelessFiles.DirectoryPage(listOf("c", "a"), 4)
        assertThrows(WirelessFiles.DirectoryChanged::class.java) { page.accept(seen) }
        assertEquals(listOf("a", "b"), seen.toList())
    }

    @Test fun changedTargetsStopBeforeFolderCreationOrUploadChecks() {
        for (next in listOf(listOf("c"), listOf("b", "a"), listOf("b", "c", "c"))) {
            val files = pages(0L to listOf("a", "b"), 1L to next)
            assertThrows(WirelessFiles.DirectoryChanged::class.java) { files.checkDeviceTarget("/c") }
        }
    }

    @Test fun versionedCursorsAreOpaqueAndStaleRepliesRequireRefresh() {
        val revision = 1L shl 62
        val cursor = revision + 1
        var next = cursor + 1
        var errno = 0
        val files = WirelessFiles { request ->
            val frame = ByteBuffer.wrap(request.copyOf(32)).order(LITTLE_ENDIAN)
            assertEquals(cursor, frame.getLong(16))
            frame.putLong(16, next).putInt(12, errno).putInt(24, 3).putInt(28, 0).array() + byteArrayOf(1, 0, 65)
        }
        assertEquals(next, files.listPageAfter("/", cursor, "old").next)
        for (invalid in listOf(cursor, cursor + (1L shl 32), 2L)) {
            next = invalid
            assertThrows(WirelessFiles.DirectoryChanged::class.java) { files.listPage("/", cursor) }
        }
        errno = 116
        assertThrows(WirelessFiles.DirectoryChanged::class.java) { files.listPage("/", cursor) }
        errno = 5
        assertEquals(5L, assertThrows(WirelessFiles.FileError::class.java) { files.listPage("/", cursor) }.errno)
    }
}
