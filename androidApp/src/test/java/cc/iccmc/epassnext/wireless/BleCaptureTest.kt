package cc.iccmc.epassnext.wireless

import android.bluetooth.BluetoothGatt
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BleCaptureTest {
    @Test fun livePriorityIsBalancedAfterUnsubscribeEvenWhenCancelled() = runBlocking {
        val events = mutableListOf<String>()
        val result = runCatching {
            withBleNotifications(listOf(UUID.randomUUID()), { _, enable -> events += "notify $enable" },
                { fail("cleanup failed") }, { priority -> events += "priority $priority"; true }) {
                throw kotlinx.coroutines.CancellationException("closed")
            }
        }
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(listOf("priority ${BluetoothGatt.CONNECTION_PRIORITY_HIGH}", "notify true",
            "notify false", "priority ${BluetoothGatt.CONNECTION_PRIORITY_BALANCED}"), events)
    }

    @Test fun livePriorityIsOptionalAndOnlyRestoredIfAccepted() = runBlocking {
        for (unavailable in listOf(false, true)) {
            val requests = mutableListOf<Int>()
            val result = withBleNotifications(listOf(UUID.randomUUID()), { _, _ -> }, {}, { priority ->
                requests += priority
                if (unavailable) throw SecurityException("unavailable")
                false
            }) { "subscribed" }
            assertEquals("subscribed", result)
            assertEquals(listOf(BluetoothGatt.CONNECTION_PRIORITY_HIGH), requests)
        }
    }

    @Test fun secondSubscriptionFailureNeverArmsAndCleansInReverse() = runBlocking {
        val bmc = UUID.randomUUID()
        val uart = UUID.randomUUID()
        val sequence = mutableListOf<Pair<UUID, Boolean>>()
        var armed = false
        val result = runCatching {
            withBleNotifications(listOf(bmc, uart), { id, enable ->
                sequence += id to enable
                if (id == uart && enable) throw IOException("CCCD denied")
            }, { fail("cleanup succeeded") }) { armed = true }
        }
        assertTrue(result.isFailure)
        assertFalse(armed)
        assertEquals(listOf(bmc to true, uart to true, uart to false, bmc to false), sequence)
    }

    @Test fun lostResetAckIsNotRetriedAndBothSubscriptionsAreReleased() = runBlocking {
        val ids = listOf(UUID.randomUUID(), UUID.randomUUID())
        val active = mutableSetOf<UUID>()
        var writes = 0
        val result = runCatching {
            withBleNotifications(ids, { id, enable -> if (enable) active.add(id) else active.remove(id) }, {}) {
                assertEquals(ids.toSet(), active)
                writes++
                throw IOException("connection lost")
            }
        }
        assertTrue(result.isFailure)
        assertEquals(1, writes)
        assertTrue(active.isEmpty())
    }

    @Test fun callbackForwardsExactBytesBeforeEndReturns() {
        val insideWriter = CountDownLatch(1)
        val releaseWriter = CountDownLatch(1)
        val data = byteArrayOf(0, -1, 13, 10)
        val output = mutableListOf<Pair<Boolean, ByteArray>>()
        val stream = BleLiveStream { bmc, bytes ->
            insideWriter.countDown()
            check(releaseWriter.await(3, TimeUnit.SECONDS))
            output += bmc to bytes
        }
        val executor = Executors.newFixedThreadPool(2)
        try {
            val delivery = executor.submit { stream.deliver(false, data) }
            assertTrue(insideWriter.await(2, TimeUnit.SECONDS))
            val closing = executor.submit { stream.end(IOException("disconnected")) }
            releaseWriter.countDown()
            delivery.get(3, TimeUnit.SECONDS)
            closing.get(3, TimeUnit.SECONDS)
            data.fill(42)
            stream.deliver(true, byteArrayOf(7))
            assertEquals(1, output.size)
            assertFalse(output.single().first)
            assertArrayEquals(byteArrayOf(0, -1, 13, 10), output.single().second)
            assertEquals(4, stream.uartBytes)
            assertEquals(0, stream.logBytes)
            assertTrue(stream.failure.isCompleted)
        } finally { releaseWriter.countDown(); executor.shutdownNow() }
    }

    @Test fun uartChunksObeyBothLimitsAndKeepBinaryContent() = runBlocking {
        val payload = ByteArray(777) { it.toByte() }
        for ((mtu, length) in listOf(23 to 20, 247 to 244, 517 to 244)) {
            val packets = mutableListOf<ByteArray>()
            sendUartBytes(payload, mtu) { packets += it }
            assertEquals(length, packets.first().size)
            assertTrue(packets.all { it.size in 1..length })
            assertArrayEquals(payload, packets.fold(byteArrayOf()) { a, b -> a + b })
        }
        var writes = 0
        assertTrue(runCatching {
            sendUartBytes(payload, 23) { if (++writes == 2) throw IOException("GATT write failed") }
        }.isFailure)
        assertEquals(2, writes)
    }

    @Test fun terminalReportsOnlyNewOverrunsAfterTheBurst() = runBlocking {
        val monitor = UartLossMonitor(initialLost = 900, received = 4096)
        var queries = 0
        suspend fun lost() = 2256L.also { queries++ }
        repeat(5) { assertNull(monitor.poll(4096, ::lost)) }
        // Short command echoes and active bursts do not generate status traffic.
        repeat(3) { assertNull(monitor.poll(4200, ::lost)) }
        assertNull(monitor.poll(70000, ::lost))
        assertNull(monitor.poll(111171, ::lost))
        assertEquals(0, queries)
        assertEquals(1356L, monitor.poll(111171, ::lost))
        assertNull(monitor.poll(111171, ::lost))
        assertEquals(1, queries)
        assertNull(monitor.poll(120000, ::lost))
        assertNull(monitor.poll(120000, ::lost))
        assertEquals(2, queries)
    }

    @Test fun terminalChecksSustainedOutputAndRetriesUnavailableStatus() = runBlocking {
        val monitor = UartLossMonitor(initialLost = 0, received = 0)
        var polls = 0
        val warnings = mutableListOf<Long>()
        for (tick in 1L..12L) {
            monitor.poll(tick * 32768) {
                when (++polls) {
                    1 -> null
                    2 -> 120L
                    else -> 225L
                }
            }?.let { warnings += it }
        }
        assertEquals(3, polls)
        assertEquals(listOf(120L, 225L), warnings)
    }

    @Test fun saturatedTerminalChecksLossOnceTrafficQuietsDown() = runBlocking {
        val monitor = UartLossMonitor(initialLost = 100L, received = 0L)
        var queries = 0
        suspend fun lost() = 500L.also { queries++ }
        for (tick in 1L..24L) assertNull(monitor.poll(tick * 48000L, ::lost))
        assertEquals(0, queries)
        assertEquals(400L, monitor.poll(24L * 48000L, ::lost))
        assertNull(monitor.poll(24L * 48000L, ::lost))
        assertEquals(1, queries)
    }

    @Test fun firmwareLossAndInitialHistoryAreAccountedSeparately() {
        val before = BleBootCounters.parse("uart=200 lost=38 log=4 ble_drop=10")
        val after = BleBootCounters.parse("uart=240 lost=58 log=7 ble_drop=150")
        before.checkDelivery(after, uartReceived = 40, logReceived = 3, hadUartHistory = false)
        val error = assertThrows(IOException::class.java) {
            before.checkDelivery(after, uartReceived = 30, logReceived = 3, hadUartHistory = true)
        }
        assertTrue(error.message.orEmpty().contains("20 字节"))
        before.checkDelivery(after.copy(lost = 38), uartReceived = 40, logReceived = 3, hadUartHistory = true)
        assertThrows(IOException::class.java) {
            before.checkDelivery(after.copy(lost = 38), uartReceived = 40, logReceived = 2, hadUartHistory = true)
        }
    }
}
