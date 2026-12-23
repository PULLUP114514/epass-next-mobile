package cc.iccmc.epassnext.wireless

import org.junit.Assert.*
import org.junit.Test

class DiagnosticInboxTest {
    @Test fun countsOnlyOverwrittenNotificationsAcrossBothSources() {
        val queue = DiagnosticInbox()
        fun send(i: Int) {
            queue.packets.trySend((i % 2 == 0) to i.toString().padStart(4, '0').encodeToByteArray()).getOrThrow()
        }
        repeat(256, ::send)
        assertEquals(0L, queue.lost)
        for (i in 256 until 320) send(i)
        assertEquals(64L, queue.lost)
        for (i in 64 until 320) {
            val (isBmc, data) = queue.packets.tryReceive().getOrThrow()
            assertEquals(i % 2 == 0, isBmc)
            assertEquals(i, data.decodeToString().toInt())
        }
        assertTrue(queue.packets.tryReceive().isFailure)
        send(320)
        assertEquals(64L, queue.lost)
        assertEquals(0L, DiagnosticInbox().lost)
    }

    @Test fun displayTailIsIndependentOfQueueLoss() {
        val queue = DiagnosticInbox()
        val bytes = ByteArray(10240) { it.toByte() }
        repeat(128) { i -> queue.packets.trySend(true to bytes.copyOfRange(i * 80, (i + 1) * 80)).getOrThrow() }
        var tail = DiagnosticTail()
        repeat(128) { tail = tail.append(queue.packets.tryReceive().getOrThrow().second) }
        assertEquals(0L, queue.lost)
        assertTrue(tail.trimmed)
        assertArrayEquals(bytes.copyOfRange(2048, bytes.size), tail.bytes)
        assertFalse(DiagnosticTail().append(ByteArray(8192)).trimmed)
        assertTrue(tail.append(byteArrayOf(1)).trimmed)
    }
}
