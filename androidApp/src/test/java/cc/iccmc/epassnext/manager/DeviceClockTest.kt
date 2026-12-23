package cc.iccmc.epassnext.manager

import cc.iccmc.epassnext.clock.syncDeviceClock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DeviceClockTest {
    @Test fun automaticConnectHonorsDisabledWithoutForcing() = runBlocking {
        val seen = mutableListOf<String>()
        val state = syncDeviceClock(false, 1796658000, 480) { seen += it; "disabled" }
        assertNull(state)
        assertEquals(listOf("time 1796658000 480"), seen)
    }

    @Test fun manualAndAutomaticRequireAppliedAndReadBackThePolicy() = runBlocking {
        for (forced in listOf(false, true)) {
            val seen = mutableListOf<String>()
            val state = syncDeviceClock(forced, 1796658000, -300) {
                seen += it
                if (it == "time-status") "1 ${if (forced) 0 else 1} -300 4200000000 1796658001" else "applied"
            }
            assertEquals(listOf("${if (forced) "date" else "time"} 1796658000 -300", "time-status"), seen)
            assertEquals(!forced, state!!.automatic)
            assertEquals(4200000000L, state.revision)
        }
    }

    @Test fun validButWrongTimeZoneOrHourCannotConfirmSync() {
        for (force in listOf(false, true)) {
            for (status in listOf("1 1 -240 1 1796658000", "1 1 -300 1 1796661600", "1 1 -300 1 1796654400")) {
                assertThrows(IllegalStateException::class.java) {
                    runBlocking { syncDeviceClock(force, 1796658000, -300) {
                        if (it == "time-status") status else "applied"
                    } }
                }
            }
        }
    }

    @Test fun manualDoesNotReportSuccessForDisabledOrInvalidClock() {
        assertThrows(IllegalStateException::class.java) { runBlocking { syncDeviceClock(true, 1796658000, 0) { "disabled" } } }
        assertThrows(IllegalStateException::class.java) { runBlocking {
            syncDeviceClock(true, 1796658000, 0) { if (it == "time-status") "0 0 480 0 0" else "applied" }
        } }
    }
}
