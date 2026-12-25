package com.jua.colab.ui.terminal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

/**
 * Stateful VT100/xterm stream processor for Colab PTY output.
 * Handles DEC private sequences (?2004h/l), OSC window titles, carriage returns (\r),
 * backspaces (\b), clear-screen (\e[2J), and ANSI SGR colors for Termux-style rendering.
 */
class PtyTerminalBuffer(private val maxLines: Int = 600) {

    private val lines = ArrayList<StringBuilder>().apply { add(StringBuilder()) }
    private var cursorCol = 0

    // Partial escape sequence carried across WebSocket chunk boundaries
    private val pendingEsc = StringBuilder()

    @Synchronized
    fun clear() {
        lines.clear()
        lines.add(StringBuilder())
        cursorCol = 0
        pendingEsc.clear()
    }

    @Synchronized
    fun appendChunk(chunk: String) {
        if (chunk.isEmpty()) return
        val input = if (pendingEsc.isNotEmpty()) {
            val combined = pendingEsc.toString() + chunk
            pendingEsc.clear()
            combined
        } else {
            chunk
        }

        var i = 0
        val n = input.length
        while (i < n) {
            val ch = input[i]
            when (ch) {
                '\u001B' -> {
                    if (i + 1 >= n) {
                        pendingEsc.append(input, i, n)
                        break
                    }
                    val next = input[i + 1]
                    when (next) {
                        '[' -> {
                            // CSI: \e[ ... final byte in 0x40..0x7E
                            var j = i + 2
                            while (j < n && input[j].code !in 0x40..0x7E) {
                                j++
                            }
                            if (j >= n) {
                                pendingEsc.append(input, i, n)
                                i = n
                                break
                            }
                            val params = input.substring(i + 2, j)
                            val finalChar = input[j]
                            handleCsi(params, finalChar)
                            i = j + 1
                        }
                        ']' -> {
                            // OSC: \e] ... (\a or \e\\)
                            var j = i + 2
                            var foundEnd = false
                            var endAdvance = 0
                            while (j < n) {
                                if (input[j] == '\u0007') {
                                    foundEnd = true
                                    endAdvance = j + 1
                                    break
                                }
                                if (input[j] == '\u001B' && j + 1 < n && input[j + 1] == '\\') {
                                    foundEnd = true
                                    endAdvance = j + 2
                                    break
                                }
                                j++
                            }
                            if (!foundEnd) {
                                pendingEsc.append(input, i, n)
                                i = n
                                break
                            }
                            i = endAdvance
                        }
                        '(', ')' -> {
                            // Charset designation \e(B etc.
                            if (i + 2 >= n) {
                                pendingEsc.append(input, i, n)
                                i = n
                                break
                            }
                            i += 3
                        }
                        else -> {
                            i += 2
                        }
                    }
                }
                '\r' -> {
                    cursorCol = 0
                    i++
                }
                '\n' -> {
                    lines.add(StringBuilder())
                    cursorCol = 0
                    if (lines.size > maxLines) {
                        lines.removeAt(0)
                    }
                    i++
                }
                '\u0008' -> { // Backspace
                    if (cursorCol > 0) {
                        cursorCol--
                    }
                    i++
                }
                '\u0007' -> { // Bell
                    i++
                }
                '\t' -> {
                    val spaces = 4 - (cursorCol % 4)
                    repeat(spaces) { writeVisibleChar(' ') }
                    i++
                }
                else -> {
                    if (ch.code >= 32) {
                        writeVisibleChar(ch)
                    }
                    i++
                }
            }
        }
    }

    private fun writeVisibleChar(ch: Char) {
        val current = lines.last()
        // If current line has trailing invisible SGR codes or normal chars, append/overwrite cleanly
        if (cursorCol >= current.length) {
            current.append(ch)
            cursorCol = current.length
        } else {
            current.setCharAt(cursorCol, ch)
            cursorCol++
        }
    }

    private fun handleCsi(params: String, finalChar: Char) {
        when (finalChar) {
            'm' -> {
                // Keep SGR color codes inline for rendering
                lines.last().append('\u001B').append('[').append(params).append('m')
                cursorCol = lines.last().length
            }
            'J' -> {
                if (params == "2" || params == "3") {
                    lines.clear()
                    lines.add(StringBuilder())
                    cursorCol = 0
                }
            }
            'K' -> {
                val current = lines.last()
                if (cursorCol < current.length) {
                    current.delete(cursorCol, current.length)
                }
            }
            'H' -> {
                if (params.isEmpty() || params == "1;1" || params == ";") {
                    // Cursor home without erase; keep scrollback safe
                    cursorCol = 0
                }
            }
            else -> {
                // Ignore DEC private modes (?2004h, ?2004l, ?1h, etc.) and cursor noise
            }
        }
    }

    @Synchronized
    fun snapshotLines(): List<String> = lines.map { it.toString() }
}

private val SGR_REGEX = Regex("""\u001B\[([0-9;]*)m""")
private val ALL_ANSI_REGEX = Regex("""\u001B(?:\[[0-9;?]*[ -/]*[@-~]|\][^\u0007\u001B]*(?:\u0007|\u001B\\)|[()][AB012])""")

fun stripAnsiEscapes(raw: String): String =
    raw.replace(ALL_ANSI_REGEX, "").replace("\u0007", "")

fun parseAnsiLineToAnnotatedString(
    line: String,
    defaultColor: Color = Color(0xFFE6EDF3)
): AnnotatedString {
    if (!line.contains('\u001B')) {
        return AnnotatedString(line)
    }
    return buildAnnotatedString {
        var currentColor = defaultColor
        var isBold = false
        var lastIndex = 0

        for (match in SGR_REGEX.findAll(line)) {
            if (match.range.first > lastIndex) {
                val segment = line.substring(lastIndex, match.range.first)
                pushStyle(
                    SpanStyle(
                        color = currentColor,
                        fontWeight = if (isBold) FontWeight.Bold else FontWeight.Normal
                    )
                )
                append(segment)
                pop()
            }
            val codes = match.groupValues[1]
                .split(';')
                .mapNotNull { it.toIntOrNull() }
                .ifEmpty { listOf(0) }

            var idx = 0
            while (idx < codes.size) {
                when (val code = codes[idx]) {
                    0 -> {
                        currentColor = defaultColor
                        isBold = false
                    }
                    1 -> isBold = true
                    22 -> isBold = false
                    30 -> currentColor = Color(0xFF484F58)
                    31 -> currentColor = Color(0xFFFF6E6E)
                    32 -> currentColor = Color(0xFF56D364)
                    33 -> currentColor = Color(0xFFE3B341)
                    34 -> currentColor = Color(0xFF58A6FF)
                    35 -> currentColor = Color(0xFFBC8CFF)
                    36 -> currentColor = Color(0xFF39C5CF)
                    37 -> currentColor = Color(0xFFE6EDF3)
                    39 -> currentColor = defaultColor
                    90 -> currentColor = Color(0xFF8B949E)
                    91 -> currentColor = Color(0xFFFF7B72)
                    92 -> currentColor = Color(0xFF7EE787)
                    93 -> currentColor = Color(0xFFF2CC60)
                    94 -> currentColor = Color(0xFF79C0FF)
                    95 -> currentColor = Color(0xFFD2A8FF)
                    96 -> currentColor = Color(0xFF56D4DD)
                    97 -> currentColor = Color(0xFFFFFFFF)
                    38 -> {
                        // 256-color or RGB foreground: 38;5;N or 38;2;R;G;B
                        if (idx + 2 < codes.size && codes[idx + 1] == 5) {
                            currentColor = xterm256Color(codes[idx + 2])
                            idx += 2
                        } else if (idx + 4 < codes.size && codes[idx + 1] == 2) {
                            currentColor = Color(
                                red = codes[idx + 2].coerceIn(0, 255),
                                green = codes[idx + 3].coerceIn(0, 255),
                                blue = codes[idx + 4].coerceIn(0, 255)
                            )
                            idx += 4
                        }
                    }
                }
                idx++
            }
            lastIndex = match.range.last + 1
        }

        if (lastIndex < line.length) {
            pushStyle(
                SpanStyle(
                    color = currentColor,
                    fontWeight = if (isBold) FontWeight.Bold else FontWeight.Normal
                )
            )
            append(line.substring(lastIndex))
            pop()
        }
    }
}

private fun xterm256Color(n: Int): Color = when {
    n < 16 -> when (n) {
        0 -> Color(0xFF484F58)
        1 -> Color(0xFFFF6E6E)
        2 -> Color(0xFF56D364)
        3 -> Color(0xFFE3B341)
        4 -> Color(0xFF58A6FF)
        5 -> Color(0xFFBC8CFF)
        6 -> Color(0xFF39C5CF)
        7 -> Color(0xFFD0D7DE)
        8 -> Color(0xFF8B949E)
        9 -> Color(0xFFFF7B72)
        10 -> Color(0xFF7EE787)
        11 -> Color(0xFFF2CC60)
        12 -> Color(0xFF79C0FF)
        13 -> Color(0xFFD2A8FF)
        14 -> Color(0xFF56D4DD)
        else -> Color(0xFFFFFFFF)
    }
    n in 16..231 -> {
        val v = n - 16
        val r = (v / 36) * 51
        val g = ((v % 36) / 6) * 51
        val b = (v % 6) * 51
        Color(r, g, b)
    }
    n in 232..255 -> {
        val gray = (8 + (n - 232) * 10).coerceIn(0, 255)
        Color(gray, gray, gray)
    }
    else -> Color(0xFFE6EDF3)
}
