package cc.iccmc.epassnext.wireless

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class TerminalDirectInputTest {
    @get:Rule val ui = createComposeRule()
    private val sent = mutableListOf<String>()
    private lateinit var view: View

    @Before fun focusTerminal() {
        ui.setContent {
            view = LocalView.current
            TerminalDirectInput(true, onComposing = {}, send = sent::add)
        }
        ui.onNode(hasSetTextAction()).performClick()
    }

    private fun edit(action: InputConnection.() -> Unit) {
        ui.runOnIdle {
            val connection = checkNotNull(view.onCreateInputConnection(EditorInfo()))
            try {
                connection.action()
            } finally {
                connection.closeConnection()
            }
        }
        ui.waitForIdle()
    }

    @Test fun twoBackspacesInOneBatch() {
        edit {
            beginBatchEdit()
            deleteSurroundingText(1, 0)
            deleteSurroundingText(1, 0)
            endBatchEdit()
        }
        assertEquals(listOf("\u007f\u007f"), sent)
    }

    @Test fun replaceBeforeRedraw() {
        edit {
            commitText("a", 1)
            beginBatchEdit()
            deleteSurroundingText(1, 0)
            commitText("b", 1)
            endBatchEdit()
        }
        assertEquals(listOf("a", "\u007fb"), sent)
    }

    @Test fun commitWhileStartingNextCandidate() {
        edit { setComposingText("ni", 1) }
        edit {
            beginBatchEdit()
            commitText("你", 1)
            setComposingText("h", 1)
            endBatchEdit()
        }
        assertEquals(listOf("你"), sent)
        edit { commitText("好", 1) }
        assertEquals(listOf("你", "好"), sent)
    }

    @Test fun finishingAndMovingSelectionDoNotRepeatCommittedText() {
        edit {
            commitText("a", 1)
            finishComposingText()
            setSelection(2, 2)
        }
        assertEquals(listOf("a"), sent)
    }

    @Test fun burstAcrossFramesDoesNotResetTheEditorUntilIdle() {
        val command = "echo 9273x"
        command.forEach { c -> edit { commitText(c.toString(), 1) } }
        assertEquals(command, sent.joinToString(""))
        edit { assertEquals(command, getTextBeforeCursor(command.length, 0).toString()) }
        ui.mainClock.advanceTimeBy(600)
        edit { assertEquals("\u200b\u200b", getTextBeforeCursor(command.length, 0).toString()) }
        edit { commitText(command, 1) }
        assertEquals(command.repeat(2), sent.joinToString(""))
    }

    @Test fun idleWhileComposingNeverSendsTheCandidate() {
        edit { commitText("a", 1) }
        edit { setComposingText("ni", 1) }
        ui.mainClock.advanceTimeBy(600)
        assertEquals(listOf("a"), sent)
        edit { commitText("你", 1) }
        assertEquals(listOf("a", "你"), sent)
    }

    @Test fun retypingInTheSameFrameIsNotFilteredOut() {
        edit { commitText("x", 1) }
        edit {
            deleteSurroundingText(1, 0)
            commitText("x", 1)
        }
        assertEquals(listOf("x", "\u007f", "x"), sent)
    }
}
