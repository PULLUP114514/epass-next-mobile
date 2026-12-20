package cc.iccmc.epassnext.wireless

import cc.iccmc.epassnext.manager.shouldDispatchLaunch
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SessionLifecycleTest {
    @Test fun restoredLaunchIsNotANewImport() {
        assertTrue(shouldDispatchLaunch(false, false))
        assertFalse(shouldDispatchLaunch(true, false))
        assertFalse(shouldDispatchLaunch(false, true))
    }

    @Test fun failedCommitRestoresThePreviousMemoryEntry() {
        var memory = "old"
        for (throws in listOf(false, true)) {
            val result = runCatching { commitBond({ memory = "new"; if (throws) error("disk") else false },
                { memory = "old" }) }
            assertTrue(result.exceptionOrNull()!!.message!!.contains("重新配对"))
            assertEquals("old", memory)
        }
        commitBond({ memory = "new"; true }, { fail() })
        assertEquals("new", memory)
    }

    @Test fun staleOrClosingActivityCannotLaunchApproval() {
        requireHotspotOwner(true, false)
        for ((current, closing) in listOf(false to false, true to true, false to true)) {
            assertTrue(runCatching { requireHotspotOwner(current, closing) }.exceptionOrNull() is CancellationException)
        }
    }

    @Test fun countDroppedNotificationsIndependentlyOfUiTruncation() {
        val queue = DiagnosticInbox()
        repeat(256) { queue.packets.trySend(false to ByteArray(40)).getOrThrow() }
        assertEquals(0L, queue.lost)
        repeat(64) { queue.packets.trySend(true to byteArrayOf(1)).getOrThrow() }
        assertEquals(64L, queue.lost)
        repeat(256) { queue.packets.tryReceive().getOrThrow() }
        assertEquals(64L, queue.lost)
    }

    @Test fun cancellationDuringCreateStillHandsOffToFinally() = runBlocking {
        var closed = false
        val job = launch {
            var owner: AutoCloseable? = null
            try {
                createCaptureOutput({ cancel(); AutoCloseable { closed = true } }) { owner = it }
                fail("continued after stop")
            } finally { owner?.close() }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(closed)
    }
}
