package cc.iccmc.epassnext.manager.repository

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ManagerUpdatesTest {
    private var clock = 100_000_000L
    private var saved = UpdateHistory()
    private var online = ManagerRelease(6, "0.1.5", "", 10, "", "", "更新日志")
    private var calls = 0
    private fun CoroutineScope.updates(installed: Long = 5, load: suspend () -> ManagerRelease = { online }) =
        ManagerUpdates(this, installed, saved, { saved = it }, { calls++; load() }, { clock })

    @Test fun laterKeepsBadgeAcrossRestartsAndWaitsOneDay() = runBlocking {
        val first = updates()
        first.check()
        yield()
        assertTrue(first.visible)
        first.dismiss()
        assertFalse(first.visible)
        clock += 86_399_999
        val second = updates()
        second.check()
        yield()
        assertTrue(second.badge)
        assertFalse(second.visible)
        assertEquals(1, calls)
        clock++
        second.check()
        yield()
        assertTrue(second.visible)
        assertEquals(2, calls)
        assertFalse(updates(installed = 6).badge)
    }

    @Test fun skippedVersionStillAvailableManuallyAndNextVersionPrompts() = runBlocking {
        val first = updates()
        first.check()
        yield()
        first.dismiss(skip = true)
        val second = updates()
        clock += 86_400_000
        second.check()
        yield()
        assertFalse(second.visible)
        assertFalse(second.badge)
        second.check(manual = true)
        yield()
        assertTrue(second.visible)
        assertEquals(online, second.release)
        assertEquals(3, calls)
        second.dismiss()
        online = online.copy(code = 7)
        clock += 86_400_000
        second.check()
        yield()
        assertTrue(second.visible && second.badge)
    }

    @Test fun failuresAreSilentUnlessManual() = runBlocking {
        val state = updates { error("offline") }
        state.check()
        yield()
        state.check()
        yield()
        assertEquals(1, calls)
        assertFalse(state.visible)
        assertNull(state.problem)
        state.check(manual = true)
        yield()
        assertEquals("offline", state.problem)
    }

    @Test fun manualCheckJoinsStartupWithoutReopeningDismissedDialog() = runBlocking {
        val pending = CompletableDeferred<ManagerRelease>()
        val state = updates { pending.await() }
        state.check()
        state.check(manual = true)
        state.dismiss()
        pending.complete(online)
        yield()
        assertEquals(1, calls)
        assertFalse(state.visible)
        assertTrue(state.badge)
    }

    @Test fun installedOrOlderDoesNotPromptEvenAfterClockRollback() = runBlocking {
        saved = UpdateHistory(clock + 1000, 9)
        val state = updates(installed = 6)
        state.check()
        yield()
        assertEquals(1, calls)
        assertFalse(state.visible || state.badge)
    }
}
