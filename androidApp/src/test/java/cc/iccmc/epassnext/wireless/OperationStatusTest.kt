package cc.iccmc.epassnext.wireless

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OperationStatusTest {
    @Test fun debugReplyAndPairingFailureStayInTheirOwnFeatures() = runBlocking {
        val session = NextWireless
        val statuses = listOf(session.pairing, session.deviceStatus, session.debugStatus, session.firmware)
        val saved = statuses.map { it.message }
        try {
            session.firmware.message = "update"
            session.deviceStatus.message = "device"
            session.debugStatus.run("boot") { "boot: ESP_OK" }
            session.pairing.run("scan") { error("scan failed") }
            assertEquals("boot: ESP_OK", session.debugStatus.message)
            assertEquals("scan failed", session.pairing.message)
            assertEquals("update", session.firmware.message)
            assertEquals("device", session.deviceStatus.message)
            assertTrue(statuses.none { it.running })
        } finally {
            statuses.zip(saved).forEach { (status, value) -> status.message = value }
        }
    }

    @Test fun backgroundCompletionAndCancellationAreIndependent() = runBlocking {
        val first = OperationStatus()
        val second = OperationStatus()
        val result = CompletableDeferred<String>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            first.run("pending") { result.await() }
        }
        assertTrue(first.running)
        assertFalse(second.running)
        second.run("other") { "done" }
        assertEquals("pending", first.message)
        job.cancelAndJoin()
        assertFalse(first.running)
        assertEquals("", first.message)
        assertEquals("done", second.message)
    }
}
