package cc.iccmc.epassnext.wireless

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FileSessionTest {
    private class Peer {
        val owner = Job()
        var selected = true
        var rejectCreate = false
        var onFrame: (Int) -> Unit = {}
        val ops = mutableListOf<Int>()
        val paths = mutableListOf<String>()
        val content = byteArrayOf(3, 1, 4)

        fun files(batch: (() -> WirelessFiles.Batch)? = null) =
            sessionFiles(owner, { check(selected) }, batch) { context, request ->
                runBlocking(context) {
                    val header = ByteBuffer.wrap(request).order(LITTLE_ENDIAN)
                    val op = header.getShort(6).toInt()
                    ops += op
                    paths += request.decodeToString(32, 32 + header.getInt(28))
                    onFrame(op)
                    coroutineContext.ensureActive()
                    val bytes = if (op == 2) content else byteArrayOf()
                    ByteBuffer.wrap(request.copyOf(32) + bytes).order(LITTLE_ENDIAN).apply {
                        putInt(28, 0)
                        if (op == 11 && rejectCreate) putInt(12, 17)
                        if (op == 2 || op == 3) putLong(16, header.getInt(24).toLong())
                        else putInt(24, 0)
                    }.array()
                }
            }

        fun assertRollback() {
            assertEquals(6, ops.last())
            assertEquals(1, ops.count { it == 6 })
            assertFalse(7 in ops)
            assertTrue(paths.first().startsWith("/tmp/.epass-upload-"))
            assertEquals(1, paths.toSet().size)
        }
    }

    @Test fun cancellationDuringCreateWriteOrReadbackReleasesOnlyOurUpload() {
        for (stop in listOf(11, 3, 2)) {
            val peer = Peer()
            peer.onFrame = { if (it == stop) peer.owner.cancel() }
            assertThrows(CancellationException::class.java) { peer.files().writeAtomic("/tmp/data", peer.content) }
            peer.assertRollback()
            assertEquals(listOf(11, 3, 2).takeWhile { it != stop } + listOf(stop, 6), peer.ops)
        }
    }

    @Test fun cancelledBatchRollsBackBeforeTheNextRequest() {
        val peer = Peer()
        var batches = 0
        val service = peer.files {
            WirelessFiles.Batch(1948, 2) { _, _ ->
                batches++
                peer.owner.cancel()
                byteArrayOf()
            }
        }
        assertThrows(CancellationException::class.java) { service.writeAtomic("/tmp/data", ByteArray(8192)) }
        assertEquals(1, batches)
        assertEquals(listOf(11, 6), peer.ops)
        peer.assertRollback()
    }

    @Test fun cancellationDoesNotAllowAnotherCreateOrAnOrdinaryDelete() {
        val peer = Peer()
        val files = peer.files()
        peer.owner.cancel()
        assertThrows(CancellationException::class.java) { files.writeAtomic("/tmp/data", byteArrayOf()) }
        assertThrows(CancellationException::class.java) { files.remove("/tmp/.epass-upload-1122") }
        assertTrue(peer.ops.isEmpty())
    }

    @Test fun failedExclusiveCreateNeverDiscardsSomeoneElsesFile() {
        val peer = Peer().apply { rejectCreate = true }
        val failure = assertThrows(WirelessFiles.FileError::class.java) {
            peer.files().writeAtomic("/tmp/data", peer.content)
        }
        assertEquals(17L, failure.errno)
        assertEquals(listOf(11), peer.ops)
    }

    @Test fun noCleanupIsSentToAReplacementDevice() {
        val peer = Peer()
        assertThrows(CancellationException::class.java) {
            peer.files().writeAtomic("/tmp/data", peer.content) { _, _ ->
                peer.owner.cancel()
                peer.selected = false
            }
        }
        assertEquals(listOf(11, 3), peer.ops)
    }

    @Test fun cleanupFailurePreservesOriginalError() {
        val peer = Peer()
        val sourceFailure = IOException("source")
        peer.onFrame = { if (it == 6) throw IOException("gone") }
        val failure = assertThrows(IOException::class.java) {
            peer.files().writeAtomicFrom("/tmp/data", 10, { _, _ -> throw sourceFailure }, { _, _ -> })
        }
        assertSame(sourceFailure, failure)
        peer.assertRollback()
    }

    @Test fun successfulTransferCommitsOnceWithoutDiscard() {
        val peer = Peer()
        peer.files().writeAtomic("/tmp/data", peer.content)
        assertEquals(listOf(11, 3, 2, 7), peer.ops)
        assertEquals(1, peer.paths.toSet().size)
    }
}
