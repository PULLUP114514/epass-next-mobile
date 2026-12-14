package cc.iccmc.epassnext.wireless

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BleReadFrameTest {
    private fun buffer(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    @Test fun fragmentedRequestAndReplyAtMinimumMtu() = runBlocking {
        val path = ("/assets/" + "a".repeat(70)).encodeToByteArray()
        val req = buffer(ByteArray(32 + path.size)).apply {
            putInt(0x31534645).putShort(1).putShort(2).putInt(17)
            putInt(28, path.size)
            position(32); put(path)
        }.array()
        val reply = req.copyOf(200).also { for (i in 32 until it.size) it[i] = i.toByte() }
        val received = mutableListOf<Byte>()
        var offset = 0
        var repliedBusy = false
        val result = exchangeBleFile(req, 23, { packet ->
            val header = buffer(packet)
            assertTrue(packet.size <= 20)
            assertEquals(17, header.int)
            assertEquals(req.size, header.short.toInt())
            assertEquals(received.size, header.short.toInt())
            received.addAll(packet.drop(8))
        }, { packet -> offset = buffer(packet).getShort(4).toInt() }, {
            if (!repliedBusy) {
                repliedBusy = true
                buffer(ByteArray(9)).putInt(17).array()
            } else {
                val n = minOf(13, reply.size - offset)
                buffer(ByteArray(9 + n)).putInt(17).putShort(reply.size.toShort()).putShort(offset.toShort())
                    .put(1).put(reply, offset, n).array()
            }
        })
        assertArrayEquals(req, received.toByteArray())
        assertArrayEquals(reply, result)
    }

    @Test fun rejectsMalformedWritesBeforeGatt() {
        val req = buffer(ByteArray(34)).apply { putInt(0x31534645).putShort(1).putShort(3).putInt(5) }.array()
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { exchangeBleFile(req, 247, { fail() }, { fail() }, { error("unexpected read") }) }
        }
    }

    @Test fun textPageKeepsSplitMultibyteCharacters() {
        val data = "A绿🌙Z".encodeToByteArray()
        for (i in 1 until data.size)
            assertEquals("A绿🌙Z", blePreviewText(data.copyOfRange(0, minOf(i + 3, data.size)), i, false) +
                blePreviewText(data.copyOfRange(i, data.size), data.size - i, true))
    }

    @Test fun allowsReloadAssetsAndDispImgDeleteOverBle() = runBlocking {
        for ((op, rawPath) in listOf(10 to "/", 6 to "/dispimg/card.jpg")) {
            val path = rawPath.encodeToByteArray()
            val req = buffer(ByteArray(32 + path.size)).apply {
                putInt(0x31534645).putShort(1).putShort(op.toShort()).putInt(23)
                putInt(28, path.size)
                position(32); put(path)
            }.array()
            val reply = req.copyOf(32).also { buffer(it).putInt(28, 0) }
            val result = exchangeBleFile(req, 247, {}, {}, {
                buffer(ByteArray(9 + reply.size)).putInt(23).putShort(reply.size.toShort()).putShort(0)
                    .put(1).put(reply).array()
            })
            assertArrayEquals(reply, result)
        }
    }
}
