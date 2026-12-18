package com.jua.colab.domain.model

private val ANSI_OSC_REGEX = Regex("""\u001B\][^\u0007\u001B]*(?:\u0007|\u001B\\)""")
private val ANSI_CSI_STRIP_REGEX = Regex("""\u001B\[[0-9;?]*[A-Za-z]""")
private val MULTI_LINE_CURSOR_REGEX = Regex("""\u001B\[[0-9;]*[ABHJf]""")
private val SIMPLE_ESCAPE_REGEX = Regex("""\u001B\[([0-9;]*)([A-Za-z])""")

/**
 * Coalesces a Jupyter `stream` IOPub chunk into [existing] using a cursor-aware virtual line buffer:
 * - Preserves token-by-token streaming on the same line.
 * - Normalizes `\r\n` -> `\n`.
 * - Handles carriage returns (`\r`) so progress bars overwrite the current line cleanly.
 * - Handles multi-bar ANSI cursor movement (`\x1b[A`, `\x1b[B`, `\x1b[C/D/G`) and line erasures (`\x1b[K`, `\x1b[2K`).
 * - Handles backspace (`\b`) within the current line.
 */
fun mergeJupyterStreamText(existing: String, chunk: String): String {
    if (chunk.isEmpty()) return existing
    val cleanedChunk = chunk
        .replace(ANSI_OSC_REGEX, "")
        .replace("\u0000", "")
        .replace("\r\n", "\n")

    // Fast path for plain text chunks with no control characters
    if (!cleanedChunk.contains('\r') &&
        !cleanedChunk.contains('\b') &&
        !cleanedChunk.contains('\u001B')
    ) {
        if (existing.endsWith('\r')) {
            return if (cleanedChunk.startsWith('\n')) {
                existing.dropLast(1) + cleanedChunk
            } else {
                val base = existing.dropLast(1)
                val lastNl = base.lastIndexOf('\n')
                val prefix = if (lastNl >= 0) base.substring(0, lastNl + 1) else ""
                prefix + cleanedChunk
            }
        }
        return existing + cleanedChunk
    }

    // If chunk moves cursor vertically (e.g., stacked tqdm / huggingface_hub multi-bars),
    // operate on a tail window of recent lines so we remain fast even on 10,000-line logs.
    val hasVerticalCursor = MULTI_LINE_CURSOR_REGEX.containsMatchIn(cleanedChunk)
    val maxTailLines = if (hasVerticalCursor) 48 else 2
    val splitIndex = findTailWindowStart(existing, maxTailLines)
    val prefix = if (splitIndex > 0) existing.substring(0, splitIndex) else ""
    val tail = if (splitIndex > 0) existing.substring(splitIndex) else existing

    val buffer = VirtualLineBuffer.fromExistingTail(tail)
    buffer.applyChunk(cleanedChunk)
    return prefix + buffer.render()
}

private fun findTailWindowStart(text: String, maxLinesFromEnd: Int): Int {
    if (text.isEmpty()) return 0
    var newlinesRemaining = maxLinesFromEnd
    for (i in text.length - 1 downTo 0) {
        if (text[i] == '\n') {
            newlinesRemaining--
            if (newlinesRemaining <= 0) {
                return i + 1
            }
        }
    }
    return 0
}

private class VirtualLineBuffer private constructor(
    private val lines: MutableList<StringBuilder>,
    private var row: Int,
    private var col: Int,
    private var trailingCr: Boolean,
    private var pendingOverwriteAfterCr: Boolean
) {
    companion object {
        fun fromExistingTail(tail: String): VirtualLineBuffer {
            val endsWithCr = tail.endsWith('\r')
            val effective = if (endsWithCr) tail.dropLast(1) else tail
            val rawParts = if (effective.isEmpty()) listOf("") else effective.split('\n')
            val list = rawParts.mapTo(ArrayList(rawParts.size + 4)) { StringBuilder(it) }
            val lastRow = list.lastIndex
            val startCol = if (endsWithCr) 0 else list[lastRow].length
            return VirtualLineBuffer(
                lines = list,
                row = lastRow,
                col = startCol,
                trailingCr = endsWithCr,
                pendingOverwriteAfterCr = endsWithCr
            )
        }
    }

    fun applyChunk(chunk: String) {
        var i = 0
        while (i < chunk.length) {
            val ch = chunk[i]
            when (ch) {
                '\n' -> {
                    trailingCr = false
                    pendingOverwriteAfterCr = false
                    row++
                    while (row >= lines.size) {
                        lines += StringBuilder()
                    }
                    col = 0
                    i++
                }
                '\r' -> {
                    col = 0
                    pendingOverwriteAfterCr = true
                    trailingCr = (i == chunk.lastIndex)
                    i++
                }
                '\b' -> {
                    trailingCr = false
                    pendingOverwriteAfterCr = false
                    if (col > 0) col--
                    i++
                }
                '\u001B' -> {
                    val match = SIMPLE_ESCAPE_REGEX.matchAt(chunk, i)
                    if (match != null) {
                        handleCsi(match.groupValues[1], match.groupValues[2].first())
                        i = match.range.last + 1
                    } else {
                        // Skip single stray ESC sequence char
                        i++
                    }
                }
                else -> {
                    trailingCr = false
                    val line = ensureRow(row)
                    if (pendingOverwriteAfterCr) {
                        // Carriage return followed by fresh bar content overwrites cleanly without trailing remnants
                        if (col < line.length) {
                            line.setLength(col)
                        }
                        pendingOverwriteAfterCr = false
                    }
                    if (col < line.length) {
                        line.setCharAt(col, ch)
                    } else {
                        while (line.length < col) {
                            line.append(' ')
                        }
                        line.append(ch)
                    }
                    col++
                    i++
                }
            }
        }
    }

    private fun handleCsi(params: String, command: Char) {
        val count = params.split(';').firstOrNull()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        trailingCr = false
        when (command) {
            'A' -> { // Cursor Up
                row = (row - count).coerceAtLeast(0)
                col = col.coerceAtMost(ensureRow(row).length)
                pendingOverwriteAfterCr = (col == 0)
            }
            'B' -> { // Cursor Down
                row += count
                while (row >= lines.size) {
                    lines += StringBuilder()
                }
                col = col.coerceAtMost(lines[row].length)
                pendingOverwriteAfterCr = false
            }
            'C' -> { // Cursor Forward
                col += count
                pendingOverwriteAfterCr = false
            }
            'D' -> { // Cursor Back
                col = (col - count).coerceAtLeast(0)
                pendingOverwriteAfterCr = false
            }
            'G' -> { // Cursor Horizontal Absolute (1-based)
                col = (count - 1).coerceAtLeast(0)
                pendingOverwriteAfterCr = false
            }
            'K' -> { // Erase in Line
                val mode = params.toIntOrNull() ?: 0
                val line = ensureRow(row)
                pendingOverwriteAfterCr = false
                when (mode) {
                    0 -> if (col < line.length) line.setLength(col)
                    1 -> {
                        val end = col.coerceAtMost(line.length)
                        for (idx in 0 until end) line.setCharAt(idx, ' ')
                    }
                    2 -> {
                        line.setLength(0)
                        col = 0
                    }
                }
            }
            'J' -> { // Erase in Display (clear from cursor down)
                val mode = params.toIntOrNull() ?: 0
                pendingOverwriteAfterCr = false
                if (mode == 2) {
                    lines.clear()
                    lines += StringBuilder()
                    row = 0
                    col = 0
                } else if (mode == 0) {
                    val line = ensureRow(row)
                    if (col < line.length) line.setLength(col)
                    while (lines.lastIndex > row) {
                        lines.removeAt(lines.lastIndex)
                    }
                }
            }
            else -> {
                // Ignore SGR color / style sequences (\x1b[...m) and other non-cursor controls
            }
        }
    }

    private fun ensureRow(r: Int): StringBuilder {
        while (r >= lines.size) {
            lines += StringBuilder()
        }
        return lines[r]
    }

    fun render(): String {
        val joined = lines.joinToString("\n") { it.toString() }
        return if (trailingCr && !joined.endsWith('\r')) "$joined\r" else joined
    }
}

/**
 * Normalizes a buffered stream string for display or clipboard copy by removing any
 * trailing carriage return marker kept for incremental progress overwrites.
 */
fun formatStreamTextForDisplay(raw: String): String {
    val clean = if (raw.contains('\r') || raw.contains('\u001B')) {
        mergeJupyterStreamText("", raw)
    } else {
        raw
    }
    return clean
        .replace(ANSI_CSI_STRIP_REGEX, "")
        .removeSuffix("\r")
        .replace("\r", "")
        .trimEnd('\n')
}

/**
 * Defensively merges consecutive [CellOutput.Stream] entries sharing the same stream name
 * (handles both live streaming and any legacy cached notebook outputs).
 */
fun coalesceStreamOutputs(outputs: List<CellOutput>): List<CellOutput> {
    if (outputs.size <= 1 && outputs.none { it is CellOutput.Stream }) return outputs
    val result = ArrayList<CellOutput>(outputs.size)
    for (item in outputs) {
        if (item is CellOutput.Stream) {
            val prev = result.lastOrNull()
            if (prev is CellOutput.Stream && prev.name == item.name) {
                result[result.lastIndex] = prev.copy(
                    text = mergeJupyterStreamText(prev.text, item.text)
                )
            } else {
                result += item.copy(text = mergeJupyterStreamText("", item.text))
            }
        } else {
            result += item
        }
    }
    return result
}
