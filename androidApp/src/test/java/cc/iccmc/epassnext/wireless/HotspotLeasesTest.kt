package cc.iccmc.epassnext.wireless

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class HotspotLeasesTest {
    @Test fun concurrentOperationsShareRadioUntilBothFinish() = runBlocking {
        val peer = Any()
        var opens = 0
        var stops = 0
        val pool = HotspotLeases<Any, Any>({ true }) { p, _ -> assertSame(peer, p); stops++ }
        val inside = CompletableDeferred<Any>()
        val release = CompletableDeferred<Unit>()
        val first = launch { pool.use(peer, { opens++; Any() }) { inside.complete(it); release.await() } }
        val active = inside.await()
        pool.use(peer, { error("重复启动热点") }) { assertSame(active, it) }
        assertEquals(0, stops)
        release.complete(Unit)
        first.join()
        assertEquals(1, opens)
        assertEquals(1, stops)
    }

    @Test fun exceptionAndCancellationCloseExactlyOnceAndWaitForShutdown() = runBlocking {
        var stops = 0
        val pool = HotspotLeases<String, Any>({ true }) { _, _ -> delay(10); stops++ }
        val entered = CompletableDeferred<Unit>()
        val job = launch { pool.use("A", { Any() }) { entered.complete(Unit); awaitCancellation() } }
        entered.await()
        job.cancelAndJoin()
        assertEquals(1, stops)
        val error = IOException("写入失败")
        val failure = runCatching { pool.use("A", { Any() }) { throw error } }.exceptionOrNull()
        assertSame(error, failure)
        assertEquals(2, stops)
    }

    @Test fun staleDisconnectAndLateReleaseCannotStopNewLeaseOnSameOrDifferentPeer() = runBlocking {
        val a = Any()
        val b = Any()
        val stops = mutableListOf<Any>()
        val pool = HotspotLeases<Any, Any>({ true }) { _, resource -> stops += resource }
        val old = CompletableDeferred<Any>()
        val unblock = CompletableDeferred<Unit>()
        val first = launch { pool.use(a, { Any() }) { old.complete(it); unblock.await() } }
        val stale = old.await()
        pool.revoke(a, stale)
        assertEquals(listOf(stale), stops)
        pool.use(a, { Any() }) { replacement ->
            pool.revoke(a, stale)
            unblock.complete(Unit); first.join()
            assertEquals(listOf(stale), stops)
            pool.use(b, { Any() }) { current ->
                pool.revoke(a, replacement)
                assertEquals(listOf(stale, replacement), stops)
                assertNotSame(replacement, current)
            }
        }
        assertEquals(3, stops.size)
        assertEquals(3, stops.distinct().size)
    }

    @Test fun newOperationWaitsForLastOwnersPendingStop() = runBlocking {
        val peer = Any()
        val stopping = CompletableDeferred<Unit>()
        val ack = CompletableDeferred<Unit>()
        val firstResource = Any()
        val secondOpened = CompletableDeferred<Unit>()
        val pool = HotspotLeases<Any, Any>({ true }) { _, s ->
            if (s === firstResource) { stopping.complete(Unit); ack.await() }
        }
        val first = launch { pool.use(peer, { firstResource }) {} }
        stopping.await()
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            pool.use(peer, { secondOpened.complete(Unit); Any() }) {}
        }
        assertFalse(secondOpened.isCompleted)
        ack.complete(Unit)
        joinAll(first, second)
        assertTrue(secondOpened.isCompleted)
    }

    @Test fun manualConfigurationCannotInterruptAnotherOperation() = runBlocking {
        val pool = HotspotLeases<Any, Any>({ true }) { _, _ -> }
        pool.use(Any(), { Any() }) {
            assertTrue(runCatching { pool.whileUnused { fail("已占用的 WLAN 不能重配") } }.isFailure)
        }
        assertEquals("idle", pool.whileUnused { "idle" })
    }

    @Test fun queuedRequestForStaleBlePeerCannotReleaseNewDevicesHotspot() = runBlocking {
        val original = Any()
        val newPeer = Any()
        var chosen = original
        val begin = CompletableDeferred<Unit>()
        val unblock = CompletableDeferred<Unit>()
        val openOk = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val stopped = mutableListOf<Any>()
        val pool = HotspotLeases<Any, Any>({ true }, { it === chosen }) { p, _ -> stopped += p }
        val configuring = launch { pool.whileUnused { begin.complete(Unit); unblock.await() } }
        begin.await()
        chosen = newPeer
        val valid = launch(start = CoroutineStart.UNDISPATCHED) {
            pool.use(newPeer, { Any() }) { openOk.complete(Unit); release.await() }
        }
        val stale = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { pool.use(original, { error("不应连接旧设备") }) {} }.isFailure
        }
        unblock.complete(Unit); configuring.join(); openOk.await()
        assertTrue(stale.await())
        assertTrue(stopped.isEmpty())
        release.complete(Unit); valid.join()
        assertEquals(listOf(newPeer), stopped)
    }
}
