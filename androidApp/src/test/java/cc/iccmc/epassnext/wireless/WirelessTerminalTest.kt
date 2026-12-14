package cc.iccmc.epassnext.wireless

import org.junit.Assert.assertEquals
import org.junit.Test

class WirelessTerminalTest {
    @Test fun utf8AndEscapeSequencesSplitAcrossNotifications() {
        val terminal = TerminalBuffer()
        "下发😀\r\n\u001b[32m完成\u001b[0m\u001b]0;设备\u0007".encodeToByteArray()
            .forEach { terminal.append(byteArrayOf(it)) }
        assertEquals("下发😀\n完成", terminal.snapshot())
    }

    @Test fun carriageReturnBackspaceAndEraseLineFollowReceivedBytes() {
        val terminal = TerminalBuffer()
        terminal.append("10%\r100%\rOK\u001b[K\nfoo\bX".encodeToByteArray())
        assertEquals("OK\nfoX", terminal.snapshot())
        terminal.append("\u001b[1A\u001b[1G!".encodeToByteArray())
        assertEquals("!K\nfoX", terminal.snapshot())
    }

    @Test fun retainedRowsAndLongLinesAreBounded() {
        val terminal = TerminalBuffer(rows = 2, columns = 3)
        terminal.append("abcdefg".encodeToByteArray())
        assertEquals("def\ng", terminal.snapshot())
        terminal.append("\nXYZ".encodeToByteArray())
        assertEquals("g\nXYZ", terminal.snapshot())
    }

    @Test fun incompleteUtf8AndOscAreContained() {
        val terminal = TerminalBuffer()
        terminal.append("先\u001b]title\u001b\\后".encodeToByteArray())
        terminal.append(byteArrayOf(0xe4.toByte(), 0xb8.toByte()))
        terminal.finish()
        assertEquals("先后\ufffd", terminal.snapshot())
    }
}
