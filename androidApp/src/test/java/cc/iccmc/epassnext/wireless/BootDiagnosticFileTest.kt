package cc.iccmc.epassnext.wireless

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

class BootDiagnosticFileTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun interleavedSplitUnicodeCrLfAndFinalFragments() {
        val root = temp.newFolder()
        val capture = BootDiagnosticFile.createIn(root, "board\nunit")
        val first = "启动".toByteArray()
        capture.append(true, first.copyOf(4))
        capture.append(false, "U".toByteArray())
        capture.append(true, first.copyOfRange(4, first.size) + byteArrayOf(13))
        capture.append(false, "ART\r\n\r\n尾".toByteArray())
        capture.append(true, "\n下一行\n片段".toByteArray())
        capture.finish("连接断开")
        capture.finish("重复结束")
        val lines = capture.file.readLines()
        assertEquals(listOf("[BMC] 启动", "[BMC] 下一行", "[BMC] 片段"), lines.filter { it.startsWith("[BMC]") })
        assertEquals(listOf("[UART] UART", "[UART] ", "[UART] 尾"), lines.filter { it.startsWith("[UART]") })
        assertTrue(lines.contains("设备 board unit"))
        assertEquals("[会话结束] 连接断开", lines.last())
        assertThrows(IllegalStateException::class.java) { capture.append(true, "late".toByteArray()) }
    }

    @Test fun preservesLongLineAndIndependentSessionFiles() {
        val root = temp.newFolder()
        val first = BootDiagnosticFile.createIn(root, "工程板")
        val second = BootDiagnosticFile.createIn(root, "工程板")
        val line = "启动🌙abcdef".repeat(20000)
        val all = line.toByteArray()
        for (i in all.indices step 463) first.append(false, all.copyOfRange(i, minOf(i + 463, all.size)))
        second.append(true, "其它会话".toByteArray())
        first.finish("完成")
        second.finish("完成")
        assertNotEquals(first.file, second.file)
        assertEquals("[UART] $line", first.file.readLines().single { it.startsWith("[UART]") })
        assertTrue(second.file.readText().contains("[BMC] 其它会话"))
        assertTrue(File(root, "boot-diagnostic-state").listFiles().orEmpty().isEmpty())
        assertEquals(first.file, checkedDiagnosticFile(root, first.file))
        val foreign = File(root, "epass-boot-private.txt").apply { writeText("private") }
        assertThrows(IllegalArgumentException::class.java) { checkedDiagnosticFile(root, foreign) }
    }

    @Test fun interruptedSessionReplaysPendingAndTornLastPacketOnce() {
        val root = temp.newFolder()
        val capture = BootDiagnosticFile.createIn(root, "board")
        val restoreRoot = temp.newFolder()
        try {
            capture.append(true, "完成\r".toByteArray())
            capture.append(false, "未换行".toByteArray())
            capture.append(true, "\n".toByteArray())
            root.copyRecursively(restoreRoot)
        } finally { capture.finish("测试结束") }
        val frames = File(restoreRoot, "boot-diagnostic-state").listFiles()!!.single { it.extension == "frames" }
        DataOutputStream(FileOutputStream(frames, true)).use {
            it.writeByte(0); it.writeInt(6); it.write("末".toByteArray()); it.writeByte(0xe4)
        }
        val recovered = BootDiagnosticFile.latestIn(restoreRoot)!!
        val text = recovered.readText()
        assertEquals(listOf("[BMC] 完成", "[UART] 未换行末�"),
            text.lineSequence().filter { it.startsWith("[BMC]") || it.startsWith("[UART]") }.toList())
        assertTrue(text.contains("[会话结束] 上次采集中断"))
        assertEquals(text, BootDiagnosticFile.latestIn(restoreRoot)!!.readText())
        assertFalse(frames.exists())
    }

    @Test fun damagedJournalDoesNotHideTextAlreadySaved() {
        val root = temp.newFolder()
        val capture = BootDiagnosticFile.createIn(root, "board")
        capture.append(false, "saved\n".toByteArray())
        capture.finish("结束")
        val prior = capture.file.readBytes()
        val frames = File(root, "boot-diagnostic-state/${capture.file.nameWithoutExtension}.frames")
        frames.writeBytes(byteArrayOf(0, 1))
        assertArrayEquals(prior, BootDiagnosticFile.latestIn(root)!!.readBytes())
        assertTrue(frames.exists())
    }

    @Test fun resetMarkSeparatesBufferedBootAndSurvivesRecoveryWithOriginalTimestamp() {
        val root = temp.newFolder()
        val restoreRoot = temp.newFolder()
        val capture = BootDiagnosticFile.createIn(root, "board")
        val interleaved = Executors.newFixedThreadPool(2)
        val split = "月".toByteArray()
        val prefix = "旧串口".repeat(4000)
        try {
            interleaved.submit { capture.append(true, "上次 login".toByteArray()) }.get()
            interleaved.submit { capture.append(false, prefix.toByteArray() + split.copyOf(1)) }.get()
            interleaved.submit { capture.markResetRequested() }.get()
            interleaved.submit { capture.markResetRequested() }.get()
            interleaved.submit { capture.append(true, "\r\nFALCON\n".toByteArray()) }.get()
            interleaved.submit { capture.append(false, split.copyOfRange(1, 3) + "启动\n".toByteArray()) }.get()
            root.copyRecursively(restoreRoot)
        } finally {
            interleaved.shutdown()
            capture.finish("完成")
        }
        val lines = capture.file.readLines()
        val boundary = lines.single { it.startsWith("[复位请求]") }
        val expected = listOf("[BMC] 上次 login", "[UART] $prefix", boundary, "[BMC] FALCON", "[UART] 月启动")
        assertTrue(lines.any { it.contains("上次启动日志") })
        assertEquals(expected, lines.dropWhile { !it.startsWith("[BMC]") }.dropLast(1))
        val recovered = BootDiagnosticFile.latestIn(restoreRoot)!!.readLines()
        assertEquals(lines.dropLast(1), recovered.dropLast(1))
    }
}
