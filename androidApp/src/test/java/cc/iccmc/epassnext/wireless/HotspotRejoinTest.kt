package cc.iccmc.epassnext.wireless

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HotspotRejoinTest {
    @Test fun waitOnlyForRecentReleaseAndNeverForFirstUse() = runBlocking {
        val waits = mutableListOf<Long>()
        for (age in listOf(null, -1L, 0L, 100L, 2500L, 10000L, 10001L)) {
            assertEquals(age != null && age in 0L..10000L, settlePreviousHotspot(age) { waits.add(it) })
        }
        assertEquals(listOf(2500L, 2400L), waits)
    }

    @Test fun initialConnectRefusalAllowsAnExtraCapabilityGetOnTheSameBoundRoute() = runBlocking {
        var calls = 0
        val caps = probeCapabilities(false, {}) {
            if (++calls == 1) throw ConnectException()
            JSONObject().put("protocol", 1)
        }
        assertEquals(1, caps.getInt("protocol"))
        assertEquals(2, calls)
    }

    @Test fun recentRouteFailureCanReacquireOnceWithoutReplayingTheWrite() = runBlocking {
        for (trigger in listOf(HotspotUnavailable("lost"), ConnectException())) {
            val events = mutableListOf<String>()
            val pool = HotspotLeases<Any, Any>({ true }) { _, _ -> events.add("close") }
            val failure = runCatching {
                pool.use(Any(), {
                    joinBoundHotspot(true, {}, { events.add("wait") }) {
                        events.add("open")
                        if (events.size == 1) throw trigger
                        Any()
                    }
                }) { events.add("write"); throw trigger }
            }
            assertSame(trigger, failure.exceptionOrNull())
            assertEquals(listOf("open", "wait", "open", "write", "close"), events)
        }
    }

    @Test fun denyMalformedTimeoutOrNoRecentStopNeverResubmitsTheRequest() = runBlocking {
        for (err in listOf(IOException("401"), IOException("403"), IOException("invalid response"),
            ConnectException("EPERM"), SocketTimeoutException(), HotspotUnavailable("refused"), ConnectException())) {
            var attempts = 0
            val failure = runCatching {
                joinBoundHotspot(err !is HotspotUnavailable && err.message != null, {}, { fail() }) {
                    attempts++; throw err
                }
            }
            assertSame(err, failure.exceptionOrNull())
            assertEquals(1, attempts)
        }
    }

    @Test fun permanentFailureIsBoundedAndCancellationOrChangedPeerStopsReentry() = runBlocking {
        for (case in 0..2) {
            var attempts = 0
            var same = true
            val job = launch {
                val result = runCatching {
                    joinBoundHotspot(true, { check(same) }, {
                        if (case == 1) cancel()
                        if (case == 2) same = false
                    }) { attempts++; throw HotspotUnavailable("lost") }
                }
                assertTrue(result.isFailure)
            }
            job.join()
            assertEquals(if (case == 0) 2 else 1, attempts)
        }
    }
}
