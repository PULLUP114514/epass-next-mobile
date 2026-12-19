package cc.iccmc.epassnext.wireless

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

internal data class TerminalSnapshot(
    val text: String,
    val cursorOffset: Int,
    val extraColumns: Int = 0,
    val cursorVisible: Boolean = true,
)

internal class TerminalBuffer(private val rows: Int = 240, private val columns: Int = 320) {
    private val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private var remainder = byteArrayOf()
    private val lines = ArrayDeque<MutableList<Int>>().apply { add(mutableListOf()) }
    private var row = 0
    private var column = 0
    private var cursorVisible = true
    private var savedRow = 0
    private var savedColumn = 0
    private enum class Escape { Plain, Esc, Csi, Osc, OscEsc, Charset }
    private var escape = Escape.Plain
    private val parameters = StringBuilder()

    init { require(rows > 0 && columns > 0) }

    @Synchronized fun append(data: ByteArray) {
        val input = ByteBuffer.wrap(remainder + data)
        val decoded = CharBuffer.allocate(input.remaining())
        decoder.decode(input, decoded, false)
        remainder = ByteArray(input.remaining()).also(input::get)
        decoded.flip()
        while (decoded.hasRemaining()) {
            val code = Character.codePointAt(decoded, 0)
            decoded.position(decoded.position() + Character.charCount(code))
            accept(code)
        }
    }

    @Synchronized fun finish() {
        if (remainder.isNotEmpty()) accept(0xfffd)
        remainder = byteArrayOf()
        decoder.reset()
    }

    @Synchronized fun snapshot(): TerminalSnapshot {
        // A full line wraps only on the next printable character.
        val cursorColumn = column.coerceAtMost(columns - 1)
        var offset = 0
        val text = buildString {
            lines.forEachIndexed { index, line ->
                if (index > 0) append('\n')
                val start = length
                line.forEach(::appendCodePoint)
                // Terminal columns index code points, Compose indexes UTF-16 units.
                if (index == row) offset = offsetByCodePoints(start, minOf(cursorColumn, line.size))
            }
        }
        return TerminalSnapshot(text, offset, (cursorColumn - lines[row].size).coerceAtLeast(0), cursorVisible)
    }

    private fun nextLine() {
        if (row + 1 == lines.size) lines.add(mutableListOf())
        if (lines.size > rows) {
            lines.removeFirst()
            savedRow = (savedRow - 1).coerceAtLeast(0)
        } else row++
        column = 0
    }

    private fun put(code: Int) {
        if (column == columns) nextLine()
        val line = lines[row]
        while (line.size <= column) line.add(32)
        line[column++] = code
    }

    private fun clearScreen() {
        lines.clear()
        lines.add(mutableListOf())
        row = 0
        column = 0
    }

    private fun csi(final: Char) {
        if (parameters.startsWith('?')) {
            if ((final == 'h' || final == 'l') && "25" in parameters.substring(1).split(';')) {
                cursorVisible = final == 'h'
            }
            return
        }
        val values = parameters.split(';').map { it.take(6).toIntOrNull() ?: 0 }
        val value = values.first()
        val distance = value.coerceAtLeast(1)
        val line = lines[row]
        when (final) {
            'A' -> row = (row - distance).coerceAtLeast(0)
            'B' -> row = (row + distance).coerceAtMost(lines.lastIndex)
            'C' -> column = (column + distance).coerceAtMost(columns - 1)
            'D' -> column = (column - distance).coerceAtLeast(0)
            'G', '`' -> column = (distance - 1).coerceAtMost(columns - 1)
            'H', 'f' -> {
                row = (distance - 1).coerceAtMost(rows - 1)
                while (lines.size <= row) lines.add(mutableListOf())
                column = ((values.getOrNull(1) ?: 1) - 1).coerceIn(0, columns - 1)
            }
            'J' -> when (value) {
                0 -> {
                    if (column < line.size) line.subList(column, line.size).clear()
                    while (lines.lastIndex > row) lines.removeLast()
                }
                1 -> {
                    for (i in 0 until row) lines[i].clear()
                    for (i in 0 until minOf(column + 1, line.size)) line[i] = 32
                }
                2, 3 -> clearScreen()
            }
            'K' -> when (value) {
                0 -> if (column < line.size) line.subList(column, line.size).clear()
                1 -> for (i in 0 until minOf(column + 1, line.size)) line[i] = 32
                2 -> line.clear()
            }
            'P' -> if (column < line.size) line.subList(column, minOf(column + distance, line.size)).clear()
            'X' -> for (i in column until minOf(column + distance, line.size)) line[i] = 32
            's' -> saveCursor()
            'u' -> restoreCursor()
        }
    }

    private fun accept(code: Int) {
        when (escape) {
            Escape.Plain -> when (code) {
                8 -> column = (column - 1).coerceAtLeast(0)
                9 -> repeat(8 - column % 8) { put(32) }
                10 -> nextLine()
                13 -> column = 0
                27 -> escape = Escape.Esc
                else -> if (code >= 32 && code != 127) put(code)
            }
            Escape.Esc -> {
                escape = when (code.toChar()) {
                    '[' -> { parameters.clear(); Escape.Csi }
                    ']' -> Escape.Osc
                    '(', ')' -> Escape.Charset
                    '7' -> { saveCursor(); Escape.Plain }
                    '8' -> { restoreCursor(); Escape.Plain }
                    'c' -> { clearScreen(); cursorVisible = true; Escape.Plain }
                    else -> Escape.Plain
                }
            }
            Escape.Csi -> when {
                code in 0x40..0x7e -> { csi(code.toChar()); escape = Escape.Plain }
                code == 27 -> escape = Escape.Esc
                code in 0x20..0x3f -> if (parameters.length < 64) parameters.append(code.toChar())
                else -> escape = Escape.Plain
            }
            Escape.Charset -> escape = Escape.Plain
            Escape.Osc -> if (code == 7) escape = Escape.Plain else if (code == 27) escape = Escape.OscEsc
            Escape.OscEsc -> escape = if (code == '\\'.code || code == 7) Escape.Plain else Escape.Osc
        }
    }

    private fun saveCursor() {
        savedRow = row
        savedColumn = column
    }
    private fun restoreCursor() {
        row = savedRow.coerceAtMost(lines.lastIndex)
        column = savedColumn
    }
}

internal class TerminalInput {
    // BasicTextField filters edits equal to its last frame. Mark the displayed
    // text so deleting and retyping a character before redraw still sends both.
    private fun TextFieldValue.marked() = copy(annotatedString = buildAnnotatedString {
        append(this@marked.text)
        addStringAnnotation("terminal", "displayed", 0, length)
    })

    // Two invisible characters allow two soft backspaces in one frame.
    private val empty = TextFieldValue("\u200b\u200b", TextRange(2)).marked()
    private var committed = empty.text

    // Even empty -> empty must schedule a frame to acknowledge the editor reset.
    var value by mutableStateOf(empty, neverEqualPolicy())
        private set

    fun onChange(changed: TextFieldValue): String {
        // A single IME batch can commit one candidate and start composing the next.
        val composing = changed.composition
        val before = committed
        val after = if (composing == null) changed.text
            else changed.text.removeRange(composing.min, composing.max)
        if (composing == null && value.composition == null && after == before) return ""
        // Resetting the editor for every commit restarts the IME and can drop
        // the next key. Echo its edit until typing pauses, replenishing the
        // backspace placeholders when consumed and bounding large pastes.
        value = when {
            composing != null -> changed
            after.length <= empty.text.length || after.length > 4096 -> empty
            else -> changed.marked()
        }
        committed = after
        if (after.startsWith(before)) return after.drop(before.length)
        val start = before.commonPrefixWith(after).length
        val suffix = before.drop(start).commonSuffixWith(after.drop(start))
        val removed = before.codePointCount(start, before.length - suffix.length)
        return "\u007f".repeat(removed) + after.substring(start, after.length - suffix.length)
    }

    fun onApplied() {
        if (value === empty) committed = empty.text
    }

    fun clearIfIdle(displayed: TextFieldValue) {
        if (value == displayed && value !== empty && value.composition == null) value = empty
    }
}

@Composable
internal fun TerminalDirectInput(ready: Boolean, onComposing: () -> Unit, send: (String) -> Boolean) {
    val input = remember { TerminalInput() }
    val displayed = input.value
    OutlinedTextField(displayed, onValueChange = { changed ->
        val text = input.onChange(changed)
        if (changed.composition != null) onComposing()
        if (text.isNotEmpty()) send(text)
    }, enabled = ready, modifier = Modifier.fillMaxWidth().onPreviewKeyEvent {
        rawKey(it)?.let(send) ?: false
    }, singleLine = true, label = { Text("逐字发送至设备") },
        // Show only the pending candidate. The remote terminal owns echo,
        // including whether a password is visible.
        visualTransformation = remember { PasswordVisualTransformation('\u200b') },
        prefix = displayed.composition?.let { range ->
            { Text(displayed.text.substring(range.min, range.max)) }
        },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Text, imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { send("\r") }))
    SideEffect { input.onApplied() }
    LaunchedEffect(displayed) {
        if (displayed.composition == null) {
            delay(450)
            input.clearIfIdle(displayed)
        }
    }
}

private val terminalKeys = listOf(
    "Ctrl-C" to "\u0003", "回车" to "\r", "退格" to "\u007f", "Tab" to "\t", "Esc" to "\u001b",
    "↑" to "\u001b[A", "↓" to "\u001b[B", "←" to "\u001b[D", "→" to "\u001b[C",
    "Ctrl-D" to "\u0004", "Ctrl-L" to "\u000c",
)

private fun rawKey(event: KeyEvent): String? {
    if (event.type != KeyEventType.KeyDown) return null
    return when (event.key) {
        Key.Enter, Key.NumPadEnter -> "\r"
        Key.Backspace -> "\u007f"
        Key.Tab -> "\t"
        Key.Escape -> "\u001b"
        Key.DirectionUp -> "\u001b[A"
        Key.DirectionDown -> "\u001b[B"
        Key.DirectionLeft -> "\u001b[D"
        Key.DirectionRight -> "\u001b[C"
        Key.C -> if (event.isCtrlPressed) "\u0003" else null
        Key.D -> if (event.isCtrlPressed) "\u0004" else null
        Key.L -> if (event.isCtrlPressed) "\u000c" else null
        else -> null
    }
}

private fun TerminalSnapshot.cursorRect(layout: TextLayoutResult, cellWidth: Float): Rect {
    if (cursorOffset < text.length && text[cursorOffset] != '\n') {
        val glyph = layout.getBoundingBox(cursorOffset)
        if (glyph.width > 0f) return glyph
    }
    val caret = layout.getCursorRect(cursorOffset)
    val left = caret.left + extraColumns * cellWidth
    return Rect(left, caret.top, left + cellWidth, caret.bottom)
}

@Composable
internal fun TerminalOutput(output: TerminalSnapshot, connected: Boolean, inputCount: Int, follow: Boolean) {
    val enabled = connected && output.cursorVisible
    var lit by remember(enabled, inputCount) { mutableStateOf(enabled) }
    LaunchedEffect(enabled, inputCount) {
        while (enabled) {
            delay(500)
            lit = !lit
        }
    }

    val scroll = rememberScrollState()
    val reveal = remember { BringIntoViewRequester() }
    val style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    val cellWidth = rememberTextMeasurer().measure("0", style).getBoundingBox(0).width
    val endSpace = with(LocalDensity.current) { (cellWidth * (output.extraColumns + 1)).toDp() }
    val color = LocalContentColor.current.copy(alpha = 0.48f)
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val cursor by remember(output, cellWidth) {
        derivedStateOf {
            layout?.takeIf { it.layoutInput.text.text == output.text }?.let { output.cursorRect(it, cellWidth) }
        }
    }
    LaunchedEffect(follow, scroll.maxValue, enabled, cursor) {
        if (follow) {
            if (enabled && cursor != null) reveal.bringIntoView(cursor)
            else scroll.scrollTo(scroll.maxValue)
        }
    }

    SelectionContainer {
        Text(output.text, Modifier.fillMaxSize().verticalScroll(scroll).horizontalScroll(rememberScrollState())
            .padding(8.dp).bringIntoViewRequester(reveal).drawWithContent {
                drawContent()
                // Read the blink state only during drawing, leaving text and selection intact.
                if (lit) cursor?.let { drawRect(color, it.topLeft, it.size) }
            }.padding(end = endSpace),
            style = style, softWrap = false, onTextLayout = { layout = it })
    }
}

@Composable
fun WirelessTerminalPage(onDismiss: () -> Unit) {
    val initialDevice = remember { NextWireless.identity }
    val activeDevice = NextWireless.identity
    val buffer = remember { TerminalBuffer() }
    val redraw = remember { Channel<Unit>(Channel.CONFLATED) }
    val outgoing = remember { Channel<ByteArray>(64) }
    var ready by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf(buffer.snapshot()) }
    var inputCount by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("正在订阅 APP 串口…") }
    var lostBytes by remember { mutableLongStateOf(0L) }
    var direct by remember { mutableStateOf(false) }
    var follow by remember { mutableStateOf(true) }
    var command by remember { mutableStateOf("") }

    LaunchedEffect(activeDevice) {
        if (initialDevice == null || activeDevice !== initialDevice) {
            ready = false
            message = "蓝牙设备已断开，请重新连接并打开终端"
            return@LaunchedEffect
        }
        try {
            coroutineScope {
                val writer = launch {
                    for (bytes in outgoing) {
                        check(NextWireless.identity === initialDevice) { "设备连接已改变" }
                        NextWireless.writeTerminal(bytes)
                    }
                }
                try {
                    NextWireless.monitorTerminal(
                        ready = { ready = true; message = "" },
                        onOverrun = { lostBytes = it },
                    ) { bytes ->
                        buffer.append(bytes)
                        redraw.trySend(Unit)
                    }
                    message = "串口会话已结束"
                } finally {
                    writer.cancel()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            message = failure.message ?: "终端连接失败"
        } finally {
            ready = false
            buffer.finish()
            redraw.trySend(Unit)
        }
    }
    LaunchedEffect(Unit) {
        for (ignored in redraw) {
            delay(50)
            output = buffer.snapshot()
        }
    }
    DisposableEffect(Unit) { onDispose { outgoing.close(); redraw.close() } }

    fun send(value: String): Boolean {
        if (!ready || initialDevice == null || NextWireless.identity !== initialDevice) return false
        val bytes = value.encodeToByteArray()
        if (bytes.size > 16 * 1024 || outgoing.trySend(bytes).isFailure) {
            message = "发送队列已满或文本过长，请稍后分段发送"
            return false
        }
        inputCount++
        return true
    }

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("APP 串口终端", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
                else if (ready && output.text.isEmpty()) Text("按回车向设备请求提示符。", style = MaterialTheme.typography.bodySmall)
                if (lostBytes > 0) Text(
                    "BMC 串口缓冲区已覆盖 ${lostBytes} 字节，输出可能不完整。请分段或限速重试。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
                Surface(Modifier.weight(1f).fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
                    TerminalOutput(output, ready && activeDevice === initialDevice, inputCount, follow)
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    terminalKeys.forEach { (label, value) ->
                        OutlinedButton(shape = MaterialTheme.shapes.small, onClick = { send(value) }, enabled = ready,
                            contentPadding = PaddingValues(horizontal = 10.dp)) { Text(label) }
                    }
                }
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !direct, onClick = { direct = false }, label = { Text("命令行") })
                    FilterChip(selected = direct, onClick = { direct = true }, label = { Text("逐字输入") })
                    FilterChip(selected = follow, onClick = { follow = !follow }, label = { Text("跟随输出") })
                }
                if (direct) {
                    TerminalDirectInput(ready, onComposing = { inputCount++ }, send = ::send)
                } else {
                    fun submit() { if (send(command + "\r")) command = "" }
                    OutlinedTextField(command, { command = it; inputCount++ }, modifier = Modifier.fillMaxWidth()
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key in listOf(Key.Enter, Key.NumPadEnter)) {
                                submit(); true
                            } else false
                        }, enabled = ready, singleLine = true, label = { Text("输入命令") },
                        trailingIcon = { TextButton(onClick = ::submit, enabled = ready) { Text("发送") } },
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submit() }))
                }
                Spacer(Modifier.height(6.dp))
            }
        }
}
