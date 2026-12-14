package cc.iccmc.epassnext.wireless

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class CastReceiverTest {
    @Test fun reuseReadyReceiver() = runBlocking {
        val requests = mutableListOf<String>()
        ensureCastReceiver { requests.add(it); "ready" }
        assertEquals(listOf("display-start"), requests)
    }

    @Test fun waitWithoutLaunchingTwice() = runBlocking {
        val requests = mutableListOf<String>()
        val replies = listOf("display-start: ESP_OK", "idle", "ready").iterator()
        ensureCastReceiver { requests.add(it); replies.next() }
        assertEquals(listOf("display-start", "display-status", "display-status"), requests)
    }

    @Test(expected = IllegalStateException::class)
    fun propagateStartFailure() = runBlocking {
        ensureCastReceiver { error("设备正在运行其他应用") }
    }
}
