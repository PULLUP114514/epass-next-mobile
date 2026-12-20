package cc.iccmc.epassnext.wireless

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.FileTime
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test

/** EPNFILES_HOST points to epnfiles compiled with EPASS_TEST_VOLUME=".". */
class DeviceUploadHostTest {
    @Test fun realServiceChecksTheTargetAfterTheLastMobileRead() {
        val executable = System.getenv("EPNFILES_HOST")
        assumeNotNull(executable)
        for (mode in listOf("normal", "new", "lateReplace", "inPlace", "lateCreate", "lateDelete", "lostAck")) {
            val root = Files.createTempDirectory("epnfiles").toFile()
            val target = File(root, "file.bin")
            val time = FileTime.fromMillis(1_600_000_000_000L)
            fun replace(file: File, text: String) {
                file.writeText(text)
                Files.setLastModifiedTime(file.toPath(), time)
            }
            if (mode != "new" && mode != "lateCreate") replace(target, "OLD")
            val server = ProcessBuilder(executable, "--stdio").directory(root)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
            try {
                var seq = 0L
                var commits = 0
                var cancels = 0
                val files = WirelessFiles { frame ->
                    val op = ByteBuffer.wrap(frame).order(LITTLE_ENDIAN).getShort(6).toInt()
                    check(op != 7 && op != 6)
                    if (op == 21) {
                        when (mode) {
                            "lateReplace", "lateCreate" -> {
                                val other = File(root, "competitor")
                                replace(other, "NEW")
                                Files.move(other.toPath(), target.toPath(), ATOMIC_MOVE)
                            }
                            "inPlace" -> replace(target, "NEW")
                            "lateDelete" -> check(target.delete())
                        }
                    }
                    val prefix = ByteBuffer.allocate(12).order(LITTLE_ENDIAN)
                        .putInt(8 + frame.size).putLong(++seq).array()
                    server.outputStream.apply { write(prefix); write(frame); flush() }
                    val n = ByteBuffer.wrap(server.inputStream.readNBytes(4)).order(LITTLE_ENDIAN).int
                    check(n in 40..12300)
                    val body = server.inputStream.readNBytes(n)
                    val header = ByteBuffer.wrap(body).order(LITTLE_ENDIAN)
                    check(body.size == n && header.long == seq)
                    if (op == 21 && header.getInt(20) == 0) {
                        commits++
                        if (mode == "lostAck") throw IOException("lost reply")
                    }
                    if (op == 22 && header.getInt(20) == 0) cancels++
                    body.copyOfRange(8, n)
                }
                val checked = files.confirmDeviceUpload(files.beginDeviceUpload(target.path))
                val failure = runCatching {
                    files.uploadDeviceFile(checked, 3, source = { _, _ -> "PUT".encodeToByteArray() }) { _, _ -> }
                }.exceptionOrNull()
                val ok = mode in listOf("normal", "new", "lostAck")
                if (ok) assertNull(mode, failure)
                else assertTrue("$mode $failure", failure?.message?.contains("目标已变化") == true)
                assertEquals(mode, if (ok) 1 else 0, commits)
                assertEquals(mode, if (ok) 0 else 1, cancels)
                val final = if (target.exists()) target.readText() else null
                assertEquals(mode, if (ok) "PUT" else if (mode == "lateDelete") null else "NEW", final)
                assertTrue(File(root, ".epass-upload").list()!!.isEmpty())
                println("APP-11 $mode commits=$commits cancels=$cancels target=$final")
            } finally {
                server.outputStream.close()
                server.waitFor()
                root.deleteRecursively()
            }
        }
    }
}
