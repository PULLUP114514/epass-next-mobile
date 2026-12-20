package cc.iccmc.epassnext.wireless

import androidx.compose.ui.text.input.*
import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalInputTest {
    private val input = TerminalInput()
    private var displayed = input.value
    private val editor = EditProcessor().apply { reset(displayed, null) }
    private val sent = mutableListOf<String>()

    private fun edit(vararg commands: EditCommand) {
        val changed = editor.apply(commands.toList())
        if (changed == displayed) return // BasicTextField filters against the last frame.
        val text = input.onChange(changed)
        if (text.isNotEmpty()) sent.add(text)
    }

    private fun applyFrame() {
        displayed = input.value
        editor.reset(displayed, null)
        input.onApplied()
    }

    @Test fun twoDeletesInOneImeBatch() {
        edit(DeleteSurroundingTextCommand(1, 0), DeleteSurroundingTextCommand(1, 0))
        assertEquals(listOf("\u007f\u007f"), sent)
    }

    @Test fun replaceCommittedCharacterBeforeNextFrame() {
        edit(CommitTextCommand("a", 1))
        edit(DeleteSurroundingTextCommand(1, 0), CommitTextCommand("b", 1))
        assertEquals(listOf("a", "\u007fb"), sent)
    }

    @Test fun replacingSupplementaryCharacterOnlyBackspacesOnce() {
        edit(CommitTextCommand("😀", 1))
        edit(DeleteSurroundingTextCommand(2, 0), CommitTextCommand("😄", 1))
        assertEquals(listOf("😀", "\u007f😄"), sent)
    }

    @Test fun commitAndStartNextCompositionInOneBatch() {
        edit(SetComposingTextCommand("ni", 1))
        applyFrame()
        edit(CommitTextCommand("你", 1), SetComposingTextCommand("h", 1))
        assertEquals(listOf("你"), sent)
        applyFrame()
        edit(SetComposingTextCommand("hao", 1))
        edit(CommitTextCommand("好", 1))
        assertEquals(listOf("你", "好"), sent)
    }

    @Test fun selectionAndFinishAfterCommitDoNotResendText() {
        val start = displayed.selection.end
        edit(CommitTextCommand("a", 1))
        edit(SetSelectionCommand(start + 1, start + 1))
        edit(FinishComposingTextCommand())
        edit(SetSelectionCommand(start, start))
        assertEquals(listOf("a"), sent)
    }

    @Test fun intentionalRepeatsWorkBeforeAndAfterTheFieldClears() {
        edit(CommitTextCommand("a", 1))
        edit(CommitTextCommand("a", 1))
        applyFrame()
        edit(CommitTextCommand("a", 1))
        applyFrame()
        input.clearIfIdle(displayed)
        applyFrame()
        edit(CommitTextCommand("b", 1))
        assertEquals(listOf("a", "a", "a", "b"), sent)
    }

    @Test fun typingAcrossFramesKeepsTheImeBufferUntilIdle() {
        val placeholder = displayed
        val burst = "echo 9273x"
        burst.forEachIndexed { index, c ->
            val previous = displayed
            edit(CommitTextCommand(c.toString(), 1))
            input.clearIfIdle(previous)
            applyFrame()
            assertEquals(placeholder.text + burst.take(index + 1), displayed.text)
            assertEquals(burst.take(index + 1), sent.joinToString(""))
        }
        input.clearIfIdle(displayed)
        applyFrame()
        assertEquals(placeholder, displayed)
        edit(CommitTextCommand(burst, 1))
        assertEquals(burst.repeat(2), sent.joinToString(""))
    }

    @Test fun composingSurvivesAnIdlePeriodAfterTyping() {
        edit(CommitTextCommand("a", 1))
        applyFrame()
        edit(SetComposingTextCommand("ni", 1))
        applyFrame()
        input.clearIfIdle(displayed)
        applyFrame()
        assertEquals("ni", displayed.text.takeLast(2))
        edit(CommitTextCommand("你", 1))
        assertEquals(listOf("a", "你"), sent)
    }

    @Test fun deletingAndRetypingInOneFrameStillSendsBothEdits() {
        edit(CommitTextCommand("a", 1))
        applyFrame()
        edit(DeleteSurroundingTextCommand(1, 0))
        edit(CommitTextCommand("a", 1))
        assertEquals(listOf("a", "\u007f", "a"), sent)
    }

    @Test fun composingTextIsSentOnlyWhenCommitted() {
        edit(CommitTextCommand("a", 1))
        edit(SetComposingTextCommand("n", 1))
        applyFrame()
        edit(SetComposingTextCommand("ni", 1))
        assertEquals(listOf("a"), sent)
        edit(CommitTextCommand("你", 1))
        edit(FinishComposingTextCommand())
        assertEquals(listOf("a", "你"), sent)
    }

    @Test fun finishingAnUnchangedCandidateCommitsItOnce() {
        edit(SetComposingTextCommand("字", 1))
        applyFrame()
        edit(FinishComposingTextCommand())
        edit(FinishComposingTextCommand())
        assertEquals(listOf("字"), sent)
    }

    @Test fun cancellingCompositionBeforeRedrawDoesNotLeaveAStaleCandidate() {
        edit(SetComposingTextCommand("ni", 1))
        edit(CommitTextCommand("", 1))
        applyFrame()
        edit(FinishComposingTextCommand())
        edit(CommitTextCommand("x", 1))
        assertEquals(listOf("x"), sent)
    }

    @Test fun pasteAndInsertionOnlySendTheInsertedCharacters() {
        val pos = displayed.selection.end + 1
        edit(CommitTextCommand("a😀b", 1))
        edit(SetSelectionCommand(pos, pos))
        edit(CommitTextCommand("你好", 1))
        edit(FinishComposingTextCommand())
        assertEquals(listOf("a😀b", "你好"), sent)
    }

    @Test fun deletingThePlaceholderSendsOneBackspacePerEdit() {
        repeat(2) {
            edit(DeleteSurroundingTextCommand(1, 0))
            edit(FinishComposingTextCommand())
            applyFrame()
        }
        assertEquals(listOf("\u007f", "\u007f"), sent)
    }

    @Test fun backspaceAfterTypingAndRapidBackspacesSurviveOneFrame() {
        edit(CommitTextCommand("a", 1))
        repeat(3) {
            edit(DeleteSurroundingTextCommand(1, 0))
            edit(FinishComposingTextCommand())
        }
        assertEquals(listOf("a", "\u007f", "\u007f", "\u007f"), sent)
    }
}

class WirelessTerminalTest {
    @Test fun cursorMovesWithoutChangingTheSelectableText() {
        val terminal = TerminalBuffer()
        assertEquals(TerminalSnapshot("", 0), terminal.snapshot())
        terminal.append("😀\n你😀A".encodeToByteArray())
        val text = "😀\n你😀A"
        assertEquals(TerminalSnapshot(text, text.length), terminal.snapshot())
        terminal.append("\u001b[2D".encodeToByteArray())
        assertEquals(TerminalSnapshot(text, "😀\n你".length), terminal.snapshot())
        terminal.append("\u001b[s\r\u001b[A".encodeToByteArray())
        assertEquals(TerminalSnapshot(text, 0), terminal.snapshot())
        terminal.append("\u001b[u\u001b[C".encodeToByteArray())
        assertEquals(TerminalSnapshot(text, "😀\n你😀".length), terminal.snapshot())
    }

    @Test fun virtualColumnsAndEmptyLinesDoNotAddSpacesToCopiedText() {
        val terminal = TerminalBuffer()
        terminal.append("one\ntwo\u001b[1;7H".encodeToByteArray())
        assertEquals(TerminalSnapshot("one\ntwo", 3, extraColumns = 3), terminal.snapshot())
        terminal.append("\u001b[2K".encodeToByteArray())
        assertEquals(TerminalSnapshot("\ntwo", 0, extraColumns = 6), terminal.snapshot())
        terminal.append("\u001b[3;1H".encodeToByteArray())
        assertEquals(TerminalSnapshot("\ntwo\n", 5), terminal.snapshot())
    }

    @Test fun privateCursorModeSurvivesFragmentationAndEraseUntilShownOrReset() {
        val terminal = TerminalBuffer()
        "\u001b[?25lxyz\u001b[2J\u001b[?2004h".encodeToByteArray()
            .forEach { terminal.append(byteArrayOf(it)) }
        assertEquals(TerminalSnapshot("", 0, cursorVisible = false), terminal.snapshot())
        terminal.append("a\u001b[?1;25h".encodeToByteArray())
        assertEquals(TerminalSnapshot("a", 1), terminal.snapshot())
        terminal.append("\u001b[?25l\u001bc".encodeToByteArray())
        assertEquals(TerminalSnapshot("", 0), terminal.snapshot())
    }

    @Test fun fullLineWaitsToWrapAndScrollbackKeepsACorrectCursorOffset() {
        val terminal = TerminalBuffer(rows = 2, columns = 3)
        terminal.append("abc".encodeToByteArray())
        assertEquals(TerminalSnapshot("abc", 2), terminal.snapshot())
        terminal.append("defg".encodeToByteArray())
        assertEquals(TerminalSnapshot("def\ng", 5), terminal.snapshot())
    }

    @Test fun utf8AndEscapeSequencesSplitAcrossNotifications() {
        val terminal = TerminalBuffer()
        "下发😀\r\n\u001b[32m完成\u001b[0m\u001b]0;设备\u0007".encodeToByteArray()
            .forEach { terminal.append(byteArrayOf(it)) }
        assertEquals("下发😀\n完成", terminal.snapshot().text)
    }

    @Test fun carriageReturnBackspaceAndEraseLineFollowReceivedBytes() {
        val terminal = TerminalBuffer()
        terminal.append("10%\r100%\rOK\u001b[K\nfoo\bX".encodeToByteArray())
        assertEquals("OK\nfoX", terminal.snapshot().text)
        terminal.append("\u001b[1A\u001b[1G!".encodeToByteArray())
        assertEquals("!K\nfoX", terminal.snapshot().text)
    }

    @Test fun retainedRowsAndLongLinesAreBounded() {
        val terminal = TerminalBuffer(rows = 2, columns = 3)
        terminal.append("abcdefg".encodeToByteArray())
        assertEquals("def\ng", terminal.snapshot().text)
        terminal.append("\nXYZ".encodeToByteArray())
        assertEquals("g\nXYZ", terminal.snapshot().text)
    }

    @Test fun incompleteUtf8AndOscAreContained() {
        val terminal = TerminalBuffer()
        terminal.append("先\u001b]title\u001b\\后".encodeToByteArray())
        terminal.append(byteArrayOf(0xe4.toByte(), 0xb8.toByte()))
        terminal.finish()
        assertEquals("先后\ufffd", terminal.snapshot().text)
    }
}
