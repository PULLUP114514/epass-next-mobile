package cc.iccmc.epassnext.wireless

import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class DeviceUploadTest {
    /** EFS with one visible target and one exclusive, unlisted upload. */
    private class Device {
        val path = "/file.bin"
        var target: ByteArray? = "OLD".encodeToByteArray()
        var modified = 100L
        var staged: ByteArray? = null
        var original: ByteArray? = null
        var unsupported = false
        var online = true
        var afterReadback: () -> Unit = {}
        var beforeRename: () -> Unit = {}
        var afterRename: () -> Unit = {}
        var renameCalls = 0
        var commits = 0
        var discards = 0
        var temporary = ""
        var visibleTemporary = false
        val files = WirelessFiles { frame ->
            if (!online) throw IOException("offline")
            val request = ByteBuffer.wrap(frame).order(LITTLE_ENDIAN)
            val end = 32 + request.getInt(28)
            val name = frame.decodeToString(32, end)
            val offset = request.getLong(16).toInt()
            val count = request.getInt(24)
            val reply = ByteBuffer.wrap(frame.copyOf(32)).order(LITTLE_ENDIAN)
            reply.putInt(28, 0).putInt(24, 0).putLong(16, 0)
            var body = byteArrayOf()
            when (val op = request.getShort(6).toInt()) {
                1 -> {
                    val bytes = if (name == path) target else staged
                    if (bytes == null) reply.putInt(12, 2)
                    else body = ByteBuffer.allocate(20).order(LITTLE_ENDIAN).putLong(bytes.size.toLong())
                        .putLong(if (name == path) modified else 0L).putInt(0x8000).array()
                }
                4 -> if (offset == 0 && target != null) {
                    body = byteArrayOf(8, 0) + "file.bin".encodeToByteArray()
                    if (visibleTemporary) {
                        val visible = temporary.drop(1).encodeToByteArray()
                        body += byteArrayOf(visible.size.toByte(), 0) + visible
                    }
                    reply.putLong(16, 1)
                }
                20 -> {
                    check(staged == null && name.startsWith("/.epass-upload-"))
                    check(frame.decodeToString(end) == path)
                    if (unsupported) reply.putInt(12, 38) else {
                        temporary = name
                        original = target?.copyOf()
                        staged = byteArrayOf()
                        original?.let {
                            body = ByteBuffer.allocate(20).order(LITTLE_ENDIAN).putLong(it.size.toLong())
                                .putLong(modified).putInt(0x8000).array()
                        }
                    }
                }
                3 -> {
                    check(name == temporary && offset == staged!!.size)
                    staged = staged!! + frame.copyOfRange(end, end + count)
                    reply.putLong(16, (offset + count).toLong()).putInt(24, count)
                }
                2 -> {
                    val bytes = if (name == path) target!! else staged!!
                    body = bytes.copyOfRange(offset, offset + count)
                    reply.putLong(16, (offset + count).toLong())
                    if (name == temporary && offset + count == bytes.size) afterReadback()
                }
                22 -> {
                    check(name == temporary)
                    discards++
                    if (staged == null) reply.putInt(12, 2) else staged = null
                }
                21 -> {
                    check(name == temporary && frame.size == end)
                    renameCalls++
                    beforeRename()
                    if (!original.contentEquals(target)) reply.putInt(12, 116) else {
                        target = checkNotNull(staged)
                        staged = null
                        commits++
                        afterRename()
                    }
                }
                else -> error("unexpected op $op")
            }
            if (body.isNotEmpty()) reply.putInt(24, body.size)
            reply.array() + body
        }

        fun upload(bytes: ByteArray = "PUT".encodeToByteArray()) {
            val checked = files.confirmDeviceUpload(files.beginDeviceUpload(path))
            files.uploadDeviceFile(checked, bytes.size.toLong(), source = { offset, count ->
                bytes.copyOfRange(offset.toInt(), offset.toInt() + count)
            }) { _, _ -> }
        }
    }

    @Test fun refusesSameSecondSameSizeReplacementAndMetadataChanges() {
        for (change in listOf("replace", "touch", "remove")) {
            val device = Device()
            device.afterReadback = {
                when (change) {
                    "replace" -> device.target = "NEW".encodeToByteArray()
                    "touch" -> device.modified++
                    "remove" -> device.target = null
                }
            }
            assertThrows(IllegalStateException::class.java) { device.upload() }
            assertEquals(0, device.renameCalls)
            assertEquals(1, device.discards)
            assertNull(device.staged)
            assertEquals(when (change) { "replace" -> "NEW"; "touch" -> "OLD"; else -> null },
                device.target?.decodeToString())
        }
    }

    @Test fun rejectsLateChangesWithoutFallingBackToRename() {
        for (change in listOf("replace", "create", "remove", "rewrite")) {
            val device = Device()
            if (change == "create") device.target = null
            device.beforeRename = {
                when (change) {
                    "remove" -> device.target = null
                    "rewrite" -> "NEW".encodeToByteArray().copyInto(device.target!!)
                    else -> device.target = "NEW".encodeToByteArray()
                }
            }
            val failure = assertThrows(IllegalStateException::class.java) { device.upload() }
            assertTrue(failure.message!!.contains("目标已变化"))
            assertEquals(0, device.commits)
            assertEquals(1, device.discards)
            assertNull(device.staged)
            assertEquals(if (change == "remove") null else "NEW", device.target?.decodeToString())
        }
    }

    @Test fun unsupportedPeerCannotTriggerLegacyRenameOrDiscard() {
        val device = Device().also { it.unsupported = true }
        val failure = assertThrows(IllegalStateException::class.java) { device.upload() }
        assertTrue(failure.message!!.contains("更新 BMC 和文件服务"))
        assertEquals(0, device.renameCalls)
        assertEquals(0, device.discards)
        assertEquals("OLD", device.target!!.decodeToString())
    }

    @Test fun requestDidNotArriveReleasesOnlyTheStagedFile() {
        val device = Device()
        val failure = SocketTimeoutException()
        device.beforeRename = { throw failure }
        assertSame(failure, assertThrows(SocketTimeoutException::class.java) { device.upload() })
        assertEquals("OLD", device.target!!.decodeToString())
        assertEquals(1, device.renameCalls)
        assertEquals(0, device.commits)
        assertEquals(1, device.discards)
        assertNull(device.staged)
    }

    @Test fun lostAckChecksAllBytesAndRetryDoesNotOverwriteAgain() {
        for (size in listOf(0, 3, 65536, 65537)) {
            val device = Device()
            val bytes = ByteArray(size) { (it % 251).toByte() }
            device.afterRename = { throw IOException("lost reply") }
            device.upload(bytes)
            assertArrayEquals(bytes, device.target)
            assertEquals(0, device.discards)
            device.upload(bytes)
            assertEquals(1, device.renameCalls)
            assertEquals(1, device.commits)
            assertEquals(1, device.discards)
        }
    }

    @Test fun lostAckWithUnverifiableResultDoesNotDeleteOrReplay() {
        for (change in listOf("offline", "different", "foreign temporary", "visible copy")) {
            val device = Device()
            device.afterRename = {
                when (change) {
                    "offline" -> device.online = false
                    "different" -> device.target!!.fill(1, 4095)
                    "foreign temporary" -> device.staged = ByteArray(4096) { 2 }
                    "visible copy" -> {
                        device.visibleTemporary = true
                        device.staged = device.target!!.copyOf()
                    }
                }
                throw IOException("lost reply")
            }
            assertThrows(WirelessFiles.UploadUnconfirmed::class.java) { device.upload(ByteArray(4096)) }
            assertEquals(1, device.renameCalls)
            assertEquals(0, device.discards)
        }
    }

    @Test fun cancellationDuringCommitCannotDiscardAnUnownedPath() {
        val device = Device()
        device.afterRename = { throw CancellationException() }
        assertThrows(CancellationException::class.java) { device.upload() }
        assertEquals(1, device.commits)
        assertEquals(0, device.discards)
    }
}
