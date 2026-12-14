package cc.iccmc.epassnext.manager.material

import cc.iccmc.epassnext.wireless.WirelessFiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MaterialBatchTest {
    @Test fun budgetIncludesEachFilesAllocationDirectoriesAndStagingMetadata() {
        fun entry(path: String, size: Long) = MaterialPayloadFile(File("/test", path), path, size, FileTime.fromMillis(0), null)
        val a = MaterialPayload("a", listOf(entry("epconfig.json", 1), entry("icons/hero.png", 4097)))
        val b = MaterialPayload("b", listOf(entry("epconfig.json", 150)))
        assertEquals(11L * 4096, estimatedSpace(listOf(a, b), 4096))
    }

    @Test fun lostRefreshAcknowledgementLeavesWrittenItemsOutOfRetryQueue() = runBlocking {
        val batch = BatchResults()
        batch.items = listOf(BatchItem("a", "A"), BatchItem("b", "B"))
        batch.published("a")
        batch.failed("b", "设备断开")
        var calls = 0
        assertTrue(runCatching { batch.refreshIfNeeded { calls++; error("刷新未确认") } }.isFailure)
        assertTrue(batch.refreshPending)
        assertEquals(listOf("b"), batch.pending.map { it.uuid })
        batch.refreshIfNeeded { calls++ }
        batch.refreshIfNeeded { fail("已确认的刷新不能重复发送") }
        assertEquals(2, calls)
        assertFalse(batch.refreshPending)
        assertEquals(listOf("b"), batch.pending.map { it.uuid })
    }

    @Test fun reconnectRequiresSameBoardOrOriginalSessionWhenNoBleIdentityIsAvailable() {
        assertTrue(matchesBatchTarget("board-a", "board-a"))
        assertFalse(matchesBatchTarget("board-a", "board-b"))
        assertFalse(matchesBatchTarget("board-a", null))
        assertFalse(matchesBatchTarget(null, "board-b"))
    }

    @Test fun longPressSelectionCanToggleOneOrAllLocalItems() {
        val items = listOf("a", "b").map { cc.iccmc.epassnext.manager.model.MaterialInfo(it, it, "", "", null) }
        val selected = BatchResults()
        selected.toggle(items[1])
        assertEquals(listOf("b"), selected.items.map { it.uuid })
        selected.toggle(items[0])
        selected.toggle(items[1])
        assertEquals(listOf("a"), selected.items.map { it.uuid })
        selected.toggleAll(items)
        assertEquals(listOf("a", "b"), selected.items.map { it.uuid })
        selected.toggleAll(items)
        assertTrue(selected.items.isEmpty())
    }

    @Test fun sourceChangesBetweenPreflightAndPublicationAreRejected() {
        val root = Files.createTempDirectory("next-material-source").toFile()
        try {
            val config = File(root, "epconfig.json").also { it.writeText("{}") }
            val loop = File(root, "loop.mp4").also { it.writeText("first") }
            val plan = MaterialPayload("a", snapshotEntries(root))
            plan.requireCurrent()
            val added = File(root, "extra.png").also { it.writeText("extra") }
            assertThrows(IllegalStateException::class.java) { plan.requireCurrent() }
            assertTrue(added.delete())
            val modified = Files.getLastModifiedTime(loop.toPath())
            val replacement = File(root, "tmp").also { it.writeText("other") }
            Files.setLastModifiedTime(replacement.toPath(), modified)
            Files.move(replacement.toPath(), loop.toPath(), StandardCopyOption.REPLACE_EXISTING)
            assertThrows(IllegalStateException::class.java) { plan.requireCurrent() }
            assertTrue(loop.delete())
            Files.createSymbolicLink(loop.toPath(), config.toPath())
            assertThrows(IllegalArgumentException::class.java) { plan.requireCurrent() }
        } finally { root.deleteRecursively() }
    }

    @Test fun largeFileUsesOneSessionWithBoundedBatchesAndVerifiesEachByte() {
        transfer(false)
    }

    @Test fun invalidReadbackPreventsStagingDirectoryFromBeingPublished() {
        assertThrows(IllegalStateException::class.java) { transfer(true) }
    }

    private fun transfer(corrupt: Boolean) {
        val input = ByteArray(170_000) { (it * 17 + it / 67).toByte() }
        val stored = ByteArray(input.size)
        val counts = mutableListOf<Int>()
        fun words(data: ByteArray) = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        fun reply(frame: ByteArray): ByteArray {
            val h = words(frame)
            val op = h.getShort(6).toInt()
            val pos = h.getLong(16).toInt()
            val count = h.getInt(24)
            val nameSize = h.getInt(28)
            val data = when (op) {
                11 -> byteArrayOf()
                3 -> {
                    frame.copyInto(stored, pos, 32 + nameSize, frame.size)
                    byteArrayOf()
                }
                2 -> stored.copyOfRange(pos, pos + count).also { if (corrupt) it[0] = it[0].inc() }
                else -> error("unexpected EFS op $op")
            }
            val response = frame.copyOf(32 + data.size)
            words(response).putInt(28, 0).putLong(16, (pos + count).toLong())
            data.copyInto(response, 32)
            return response
        }
        val progress = mutableListOf<Long>()
        WirelessFiles(::reply).writeStagedFile("/.epass-import-test/loop.mp4", input.size.toLong(), 7168, 16,
            { body, limit ->
                val hdr = words(body)
                val n = hdr.getShort(0).toInt()
                assertTrue(n in 1..16)
                counts += n
                var cursor = 2 + n * 2
                val stream = ByteArrayOutputStream()
                repeat(n) {
                    val frameSize = hdr.getShort(2 + it * 2).toInt()
                    val res = reply(body.copyOfRange(cursor, cursor + frameSize))
                    stream.write(res.size and 255); stream.write(res.size ushr 8); stream.write(res)
                    cursor += frameSize
                }
                assertEquals(body.size, cursor)
                stream.toByteArray().also { assertTrue(it.size <= limit) }
            }, { offset, n -> input.copyOfRange(offset.toInt(), offset.toInt() + n) },
            { sent, total -> assertEquals(input.size.toLong(), total); progress += sent })
        assertEquals(listOf(16, 8, 16, 8), counts)
        assertEquals(input.size.toLong(), progress.last())
        assertArrayEquals(input, stored)
    }
}
