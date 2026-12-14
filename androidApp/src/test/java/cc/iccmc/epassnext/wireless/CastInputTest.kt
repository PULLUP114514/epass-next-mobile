package cc.iccmc.epassnext.wireless

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CastInputTest {
    @Test fun usesTheDeviceIdForThePublicHidAddress() {
        assertEquals("00:11:22:33:AA:BB", castAddress("00112233aabb"))
        assertThrows(IllegalArgumentException::class.java) { castAddress("00112233aabz") }
    }

    @Test fun noKeyboardBeforeFirstFrameOrWithoutOptIn() = runBlocking {
        for (useInput in listOf(false, true)) {
            val session = CastSession()
            var opened = false
            val job = launch { session.awaitEnd(useInput) { opened = true } }
            if (!useInput) session.onFirstFrame()
            yield()
            yield()
            session.onEnd()
            session.onFirstFrame()
            job.join()
            assertFalse(opened)
        }
    }

    @Test fun endingWhilePairingWaitsForCleanup() = runBlocking {
        val session = CastSession()
        val pairing = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val job = launch {
            session.awaitEnd(true) {
                try {
                    runCastInput({ events.add(it); "pair" }, {
                        pairing.complete(Unit)
                        awaitCancellation()
                    }, CompletableDeferred()) {}
                } finally {
                    withContext(NonCancellable) { yield(); events.add("restore") }
                }
            }
        }
        session.onFirstFrame()
        session.onFirstFrame()
        withTimeout(2000) { pairing.await() }
        session.onEnd()
        withTimeout(2000) { job.join() }
        assertEquals(listOf("display-hid on", "restore"), events)
    }

    @Test fun authenticatesBeforeSystemPairingAndStopsOnLostLink() = runBlocking {
        val lost = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        withTimeout(2000) {
            runCastInput({
                events.add(it)
                if (it == "display-hid on") "pair"
                else {
                    lost.complete(Unit)
                    "secure=1 mouse=1 keyboard=1 enabled=1"
                }
            }, { events.add("system") }, lost) {}
        }
        assertEquals(listOf("display-hid on", "system", "display-hid status"), events)
    }

    @Test fun doesNotPairIfOwnershipTransferFails() = runBlocking {
        var paired = false
        val failed = runCatching {
            runCastInput({ "idle" }, { paired = true }, CompletableDeferred()) {}
        }
        assertTrue(failed.isFailure)
        assertFalse(paired)
    }
}
