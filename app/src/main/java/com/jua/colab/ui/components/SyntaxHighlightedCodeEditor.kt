package com.jua.colab.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jua.colab.ui.theme.CodeComment
import com.jua.colab.ui.theme.CodeDecorator
import com.jua.colab.ui.theme.CodeFunction
import com.jua.colab.ui.theme.CodeKeyword
import com.jua.colab.ui.theme.CodeNumber
import com.jua.colab.ui.theme.CodeProperty
import com.jua.colab.ui.theme.CodePunctuation
import com.jua.colab.ui.theme.CodeString
import com.jua.colab.ui.theme.CodeTextStyle
import com.jua.colab.ui.theme.UbuntuMonoFontFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val PYTHON_KEYWORDS = setOf(
    "False", "None", "True", "and", "as", "assert", "async", "await",
    "break", "class", "continue", "def", "del", "elif", "else", "except",
    "finally", "for", "from", "global", "if", "import", "in", "is",
    "lambda", "nonlocal", "not", "or", "pass", "raise", "return", "try",
    "while", "with", "yield", "print", "len", "range", "self"
)

private val GENERIC_KEYWORDS = setOf(
    "fun", "val", "var", "object", "class", "interface", "package", "import",
    "return", "if", "else", "when", "for", "while", "do", "try", "catch",
    "throw", "throws", "new", "public", "private", "protected", "static",
    "void", "int", "long", "double", "float", "boolean", "char", "byte",
    "const", "let", "function", "async", "await", "export", "default",
    "extends", "implements", "this", "super", "null", "true", "false",
    "in", "is", "as", "break", "continue", "switch", "case", "yield",
    "type", "struct", "enum", "impl", "mut", "pub", "fn", "sizeof"
)

private val JSON_LITERALS = setOf("true", "false", "null")

private val SHELL_KEYWORDS = setOf(
    "if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done",
    "case", "esac", "function", "in", "export", "local", "readonly", "declare",
    "echo", "cd", "return", "exit", "set", "unset", "shift", "source", "test"
)

private val SQL_KEYWORDS = setOf(
    "select", "from", "where", "insert", "into", "values", "update", "delete",
    "create", "table", "drop", "alter", "join", "left", "right", "inner", "outer",
    "on", "group", "by", "order", "having", "limit", "offset", "as", "and", "or",
    "not", "null", "primary", "key", "foreign", "references", "union", "all",
    "distinct", "case", "when", "then", "else", "end", "between", "like", "is",
    "in", "exists", "view", "index", "database", "schema", "use", "set", "true", "false"
)

private val CONSTANT_WORDS = setOf(
    "true", "false", "null", "True", "False", "None", "undefined", "NaN", "Infinity", "nil"
)

private val NUMBER_TOKEN = Regex(
    """0[xX][0-9a-fA-F_]+|0[bB][01_]+|0[oO][0-7_]+|\d[\d_]*(\.\d[\d_]*)?([eE][+-]?\d+)?"""
)

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun SyntaxHighlightedCodeEditor(
    code: String,
    onCodeChange: (String) -> Unit,
    isMarkdown: Boolean,
    cellTestTag: String,
    modifier: Modifier = Modifier,
    language: String = "python",
    readOnly: Boolean = false,
    placeholder: String? = null,
    fontSizeSp: Int = 13
) {
    val colorScheme = MaterialTheme.colorScheme
    val lineCount = remember(code) { (code.count { it == '\n' } + 1).coerceAtLeast(1) }
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val horizontalScrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val imeVisible = WindowInsets.isImeVisible

    var textFieldValue by remember { mutableStateOf(TextFieldValue(code, TextRange(code.length))) }
    if (textFieldValue.text != code) {
        val clampedEnd = textFieldValue.selection.end.coerceIn(0, code.length)
        textFieldValue = textFieldValue.copy(text = code, selection = TextRange(clampedEnd))
    }

    var isFocused by remember { mutableStateOf(false) }
    var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }

    suspend fun scrollCursorIntoView() {
        val layout = textLayoutResult
        if (layout != null) {
            val safeOffset = textFieldValue.selection.end.coerceIn(0, layout.layoutInput.text.length)
            val cursorRect = layout.getCursorRect(safeOffset)
            val extraBottomPx = with(density) { 64.dp.toPx() }
            val extraTopPx = with(density) { 12.dp.toPx() }
            val extraHorizPx = with(density) { 24.dp.toPx() }
            val paddedRect = Rect(
                left = (cursorRect.left - extraHorizPx).coerceAtLeast(0f),
                top = (cursorRect.top - extraTopPx).coerceAtLeast(0f),
                right = cursorRect.right + extraHorizPx,
                bottom = cursorRect.bottom + extraBottomPx
            )
            bringIntoViewRequester.bringIntoView(paddedRect)
        } else {
            bringIntoViewRequester.bringIntoView()
        }
    }

    LaunchedEffect(isFocused, imeVisible, textFieldValue.selection, textFieldValue.text.length) {
        if (isFocused) {
            if (imeVisible) {
                delay(140L)
                scrollCursorIntoView()
                delay(200L)
                scrollCursorIntoView()
            } else {
                scrollCursorIntoView()
            }
        }
    }

    val lineHeightSp = (fontSizeSp * 20f / 13f).sp
    val visualTransformation = remember(isMarkdown, language) {
        if (isMarkdown) {
            VisualTransformation.None
        } else {
            SyntaxHighlightTransformation(language)
        }
    }

    // Height wraps the tallest child (the code text / gutter text). Do NOT
    // reintroduce IntrinsicSize.Min + fillMaxHeight on the gutter: inside a
    // LazyColumn item that pairing capped the gutter at a stale measured
    // height (numbers stopped at 749 while code lines continued below).
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colorScheme.surfaceContainerLowest)
            .padding(vertical = 10.dp, horizontal = 8.dp)
    ) {
        // Pinned line numbers gutter — one Text node instead of one per line,
        // so tall cells stay cheap to compose/recompose while typing. Its
        // height is purely content-driven (lineCount × lineHeightSp, the
        // same line height as the code), so it always spans every line.
        Text(
            text = remember(lineCount) { (1..lineCount).joinToString("\n") },
            style = CodeTextStyle.copy(
                fontFamily = UbuntuMonoFontFamily,
                fontSize = (fontSizeSp - 2).coerceAtLeast(9).sp,
                lineHeight = lineHeightSp,
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
            ),
            textAlign = TextAlign.End,
            modifier = Modifier
                .width(30.dp)
                .padding(end = 6.dp)
        )

        Box(
            modifier = Modifier
                .width(1.dp)
                .height(with(density) { (lineCount * lineHeightSp).toDp() })
                .background(colorScheme.outlineVariant)
        )

        Spacer(Modifier.width(10.dp))

        // Horizontally scrollable code pane so long lines overflow cleanly without breaking line-number alignment.
        // BoxWithConstraints (not an onSizeChanged state) avoids a recomposition
        // every time the pane is measured during list recycling.
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(horizontalScrollState)
        ) {
            val minPaneWidthDp = maxWidth
            if (code.isEmpty()) {
                Text(
                    text = placeholder ?: if (isMarkdown) "Write Markdown notes..." else "# Enter Python code...",
                    softWrap = false,
                    style = CodeTextStyle.copy(
                        fontFamily = UbuntuMonoFontFamily,
                        fontSize = fontSizeSp.sp,
                        lineHeight = lineHeightSp,
                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    )
                )
            }
            BasicTextField(
                value = textFieldValue,
                readOnly = readOnly,
                onValueChange = { updated ->
                    val adjusted = applyAutoPairAndIndent(
                        oldValue = textFieldValue,
                        updated = updated,
                        autoIndent = !isMarkdown
                    )
                    textFieldValue = adjusted
                    if (adjusted.text != code) {
                        onCodeChange(adjusted.text)
                    }
                },
                onTextLayout = { textLayoutResult = it },
                textStyle = CodeTextStyle.copy(
                    color = colorScheme.onSurface,
                    fontFamily = UbuntuMonoFontFamily,
                    fontSize = fontSizeSp.sp,
                    lineHeight = lineHeightSp
                ),
                cursorBrush = SolidColor(colorScheme.primary),
                visualTransformation = visualTransformation,
                modifier = Modifier
                    .widthIn(min = minPaneWidthDp)
                    .padding(end = 16.dp)
                    .bringIntoViewRequester(bringIntoViewRequester)
                    .onFocusChanged { focusState ->
                        isFocused = focusState.isFocused
                        if (focusState.isFocused) {
                            scope.launch {
                                delay(220L)
                                scrollCursorIntoView()
                            }
                        }
                    }
                    .testTag(cellTestTag)
            )
        }
    }
}

private val AUTO_CLOSE_PAIRS = mapOf('(' to ')', '[' to ']', '{' to '}')
private val AUTO_CLOSE_QUOTES = setOf('"', '\'')

private fun leadingWhitespaceOf(line: String): String = line.takeWhile { it == ' ' || it == '\t' }

private fun indentUnitOf(indent: String): String = if (indent.contains('\t')) "\t" else "    "

/**
 * Typing conveniences applied to every editor change:
 *  - typing an opener `(`, `[`, `{` (or a quote before a non-word char)
 *    inserts the matching closer with the cursor left inside;
 *  - typing a closer/quote that is already next just steps over it;
 *  - backspace deleting an opener also drops its auto closer;
 *  - pressing Enter copies the previous line's indent, adds one level after
 *    a trailing `:` or opener (Python block/continuation style), and expands
 *    `(|)` onto three lines.
 * Pastes and multi-char edits are left untouched.
 */
private fun applyAutoPairAndIndent(
    oldValue: TextFieldValue,
    updated: TextFieldValue,
    autoIndent: Boolean
): TextFieldValue {
    val oldText = oldValue.text
    val newText = updated.text
    if (updated.selection.start != updated.selection.end) return updated
    val cursor = updated.selection.end.coerceIn(0, newText.length)

    var prefix = 0
    val minLen = minOf(oldText.length, newText.length)
    while (prefix < minLen && oldText[prefix] == newText[prefix]) prefix++
    var suffix = 0
    while (suffix < minLen - prefix &&
        oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]
    ) suffix++
    val inserted = newText.substring(prefix, newText.length - suffix)
    val deleted = oldText.substring(prefix, oldText.length - suffix)

    if (inserted.isEmpty() && deleted.length == 1) {
        val deletedChar = deleted.singleOrNull()
        val matchingCloser = when {
            deletedChar == null -> null
            deletedChar in AUTO_CLOSE_PAIRS -> AUTO_CLOSE_PAIRS[deletedChar]
            deletedChar in AUTO_CLOSE_QUOTES -> deletedChar
            else -> null
        }
        if (matchingCloser != null && prefix < newText.length && newText[prefix] == matchingCloser) {
            val cleaned = newText.removeRange(prefix, prefix + 1)
            return TextFieldValue(cleaned, TextRange(prefix))
        }
        return updated
    }
    if (deleted.isNotEmpty()) return updated

    // Type-over an existing closer/quote instead of doubling it.
    val insertedChar = inserted.singleOrNull()
    if (insertedChar != null && (insertedChar in AUTO_CLOSE_PAIRS.values || insertedChar in AUTO_CLOSE_QUOTES)) {
        if (cursor < newText.length && newText[cursor] == insertedChar) {
            val cleaned = newText.removeRange(cursor, cursor + 1)
            return TextFieldValue(cleaned, TextRange(cursor))
        }
        return updated
    }

    // Opener -> insert matching closer, cursor stays inside.
    val closingFor = when {
        insertedChar == null -> null
        insertedChar in AUTO_CLOSE_PAIRS -> AUTO_CLOSE_PAIRS[insertedChar]
        insertedChar in AUTO_CLOSE_QUOTES -> insertedChar
        else -> null
    }
    if (closingFor != null) {
        val nextChar = newText.getOrNull(cursor)
        val nextIsWord = nextChar != null && (nextChar.isLetterOrDigit() || nextChar == '_')
        if (closingFor in AUTO_CLOSE_QUOTES && nextIsWord) return updated
        val paired = newText.substring(0, cursor) + closingFor + newText.substring(cursor)
        return TextFieldValue(paired, TextRange(cursor))
    }

    if (!autoIndent || inserted != "\n") return updated

    // Enter between a bracket pair: expand onto three lines.
    val opener = newText.getOrNull(cursor - 2)
    if (opener != null && opener in AUTO_CLOSE_PAIRS &&
        newText.getOrNull(cursor) == AUTO_CLOSE_PAIRS[opener]
    ) {
        val lineStart = newText.lastIndexOf('\n', cursor - 2) + 1
        val lineIndent = leadingWhitespaceOf(newText.substring(lineStart, cursor - 1))
        val unit = indentUnitOf(lineIndent)
        val insertion = lineIndent + unit + "\n" + lineIndent
        val expanded = newText.substring(0, cursor) + insertion + newText.substring(cursor)
        val newCursor = cursor + lineIndent.length + unit.length
        return TextFieldValue(expanded, TextRange(newCursor))
    }

    // Regular newline: previous line's indent (+1 level after ':' / opener).
    val prevLineStart = newText.lastIndexOf('\n', cursor - 2) + 1
    val prevLine = newText.substring(prevLineStart, cursor - 1)
    val baseIndent = leadingWhitespaceOf(prevLine)
    val unit = indentUnitOf(baseIndent)
    val trimmedEnd = prevLine.trimEnd()
    val extra = when {
        trimmedEnd.endsWith(":") -> unit
        trimmedEnd.isNotEmpty() && trimmedEnd.last() in "([{" -> unit
        else -> ""
    }
    val insertion = baseIndent + extra
    if (insertion.isEmpty()) return updated
    val indented = newText.substring(0, cursor) + insertion + newText.substring(cursor)
    return TextFieldValue(indented, TextRange(cursor + insertion.length))
}

/**
 * Language-aware syntax highlighting transformation.
 *
 * Single-pass scanner producing coloured spans for comments, strings,
 * numbers, keywords, function calls, decorators/annotations, types and
 * (for JSON/YAML/CSS) property keys — all in the existing Dracula-style
 * Code* palette. Length-preserving (identity offset mapping), so cursor
 * behaviour in the editor is untouched. Very large inputs fall back to
 * plain text to keep typing responsive.
 */
private class SyntaxHighlightTransformation(language: String) : VisualTransformation {

    private val lang = when (language.lowercase()) {
        "python", "py" -> "python"
        "json" -> "json"
        "jsonc", "json5" -> "jsonc"
        "js", "jsx", "ts", "tsx", "mjs", "cjs", "javascript", "typescript" -> "js"
        "kt", "kts", "java", "c", "h", "cpp", "cxx", "cc", "hpp", "cs", "go", "rs", "swift", "scala", "php" -> "clike"
        "sh", "bash", "zsh" -> "shell"
        "html", "htm", "xml", "svg" -> "markup"
        "css", "scss", "less" -> "css"
        "sql" -> "sql"
        "yaml", "yml" -> "yaml"
        "toml" -> "toml"
        "rb", "ruby" -> "ruby"
        else -> "generic"
    }

    private val keywords: Set<String> = when (lang) {
        "python" -> PYTHON_KEYWORDS
        "shell" -> SHELL_KEYWORDS
        "sql" -> SQL_KEYWORDS
        "json", "jsonc" -> JSON_LITERALS
        else -> GENERIC_KEYWORDS
    }

    private val lineComment: String? = when (lang) {
        "python", "shell", "yaml", "toml", "ruby" -> "#"
        "sql" -> "--"
        "markup", "css", "json" -> null
        else -> "//"
    }

    private val blockComments: List<Pair<String, String>> = when (lang) {
        "clike", "js", "css", "jsonc", "generic" -> listOf("/*" to "*/")
        "markup" -> listOf("<!--" to "-->")
        else -> emptyList()
    }

    private var cachedRaw: String? = null
    private var cachedHighlighted: AnnotatedString? = null

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.length > 250_000) return TransformedText(text, OffsetMapping.Identity)
        // Layout passes often re-run the transformation without the text
        // changing (e.g. output streaming recomposes the cell); serve the
        // last result instead of rescanning the whole source.
        cachedHighlighted?.let { cached ->
            if (cachedRaw == raw) return TransformedText(cached, OffsetMapping.Identity)
        }
        val highlighted = buildAnnotatedString {
            append(raw)
            var i = 0
            val n = raw.length
            while (i < n) {
                val c = raw[i]

                if (lang == "markup" && c == '<') {
                    i = scanMarkupTag(this, raw, i)
                    continue
                }

                val block = blockComments.firstOrNull { raw.startsWith(it.first, i) }
                if (block != null) {
                    val closeIdx = raw.indexOf(block.second, i + block.first.length)
                    val end = if (closeIdx < 0) n else closeIdx + block.second.length
                    addStyle(SpanStyle(color = CodeComment), i, end)
                    i = end
                    continue
                }

                if (lineComment != null && raw.startsWith(lineComment, i)) {
                    var end = raw.indexOf('\n', i)
                    if (end < 0) end = n
                    addStyle(SpanStyle(color = CodeComment), i, end)
                    i = end
                    continue
                }

                if (lang == "python" && (raw.startsWith("\"\"\"", i) || raw.startsWith("'''", i))) {
                    val quote = raw.substring(i, i + 3)
                    val closeIdx = raw.indexOf(quote, i + 3)
                    val end = if (closeIdx < 0) n else closeIdx + 3
                    addStyle(SpanStyle(color = CodeString), i, end)
                    i = end
                    continue
                }

                if (c == '"' || c == '\'' || c == '`') {
                    val end = consumeQuoted(raw, i)
                    val isKey = (lang == "json" || lang == "jsonc" || lang == "yaml") && followedByColon(raw, end)
                    addStyle(
                        SpanStyle(
                            color = if (isKey) CodeProperty else CodeString,
                            fontWeight = if (isKey) FontWeight.SemiBold else FontWeight.Normal
                        ),
                        i, end
                    )
                    i = end
                    continue
                }

                if (lang == "shell" && c == '$') {
                    var end = i + 1
                    if (end < n && raw[end] == '{') {
                        val close = raw.indexOf('}', end)
                        end = if (close < 0) n else close + 1
                    } else {
                        while (end < n && (raw[end].isLetterOrDigit() || raw[end] == '_')) end++
                    }
                    if (end > i + 1) addStyle(SpanStyle(color = CodeDecorator), i, end)
                    i = maxOf(end, i + 1)
                    continue
                }

                if (c.isDigit()) {
                    val match = NUMBER_TOKEN.find(raw, i)
                    if (match != null && match.range.first == i) {
                        addStyle(SpanStyle(color = CodeNumber), i, match.range.last + 1)
                        i = match.range.last + 1
                        continue
                    }
                }

                if (c == '@' && i + 1 < n && (raw[i + 1].isLetter() || raw[i + 1] == '_')) {
                    var end = i + 1
                    while (end < n && (raw[end].isLetterOrDigit() || raw[end] == '_' || raw[end] == '.')) end++
                    addStyle(SpanStyle(color = CodeDecorator), i, end)
                    i = end
                    continue
                }

                if (c.isLetter() || c == '_' || c == '$') {
                    var end = i + 1
                    while (end < n && (raw[end].isLetterOrDigit() || raw[end] == '_' || raw[end] == '$')) end++
                    val word = raw.substring(i, end)
                    val prevChar = if (i > 0) raw[i - 1] else null
                    classify(word, raw, end, prevChar)?.let { addStyle(it, i, end) }
                    i = end
                    continue
                }

                if (c in "(){}[],:;.") {
                    addStyle(SpanStyle(color = CodePunctuation), i, i + 1)
                }

                i++
            }
        }
        cachedRaw = raw
        cachedHighlighted = highlighted
        return TransformedText(highlighted, OffsetMapping.Identity)
    }

    private fun classify(word: String, raw: String, end: Int, prevChar: Char?): SpanStyle? {
        if (word in CONSTANT_WORDS) return SpanStyle(color = CodeDecorator)
        if (lang == "python" && (word == "self" || word == "cls")) {
            return SpanStyle(color = CodeDecorator, fontStyle = FontStyle.Italic)
        }
        if (word in keywords || (lang == "sql" && word.lowercase() in keywords)) {
            return SpanStyle(color = CodeKeyword, fontWeight = FontWeight.Medium)
        }
        val nextIdx = skipInlineSpaces(raw, end)
        val next = if (nextIdx < raw.length) raw[nextIdx] else '\u0000'
        if ((lang == "yaml" || lang == "css") && next == ':') return SpanStyle(color = CodeProperty)
        if (lang == "toml" && next == '=') return SpanStyle(color = CodeProperty)
        if (prevChar == '.') {
            return SpanStyle(color = if (next == '(') CodeFunction else CodeProperty)
        }
        if (next == '(') return SpanStyle(color = CodeFunction)
        if (word.firstOrNull()?.isUpperCase() == true &&
            (lang == "clike" || lang == "js" || lang == "python" || lang == "generic")
        ) {
            return SpanStyle(color = CodeProperty, fontWeight = FontWeight.SemiBold)
        }
        return null
    }

    private fun skipInlineSpaces(raw: String, from: Int): Int {
        var j = from
        while (j < raw.length && (raw[j] == ' ' || raw[j] == '\t')) j++
        return j
    }

    private fun followedByColon(raw: String, end: Int): Boolean {
        val j = skipInlineSpaces(raw, end)
        return j < raw.length && raw[j] == ':'
    }

    private fun consumeQuoted(raw: String, start: Int): Int {
        val quote = raw[start]
        var j = start + 1
        val n = raw.length
        while (j < n) {
            val ch = raw[j]
            if (ch == '\\') {
                j += 2
                continue
            }
            if (ch == quote) return j + 1
            if (ch == '\n' && quote != '`') return j
            j++
        }
        return n
    }

    private fun scanMarkupTag(builder: AnnotatedString.Builder, raw: String, start: Int): Int {
        val n = raw.length
        if (raw.startsWith("<!--", start)) {
            val close = raw.indexOf("-->", start + 4)
            val end = if (close < 0) n else close + 3
            builder.addStyle(SpanStyle(color = CodeComment), start, end)
            return end
        }
        var j = start + 1
        if (j < n && (raw[j] == '/' || raw[j] == '!' || raw[j] == '?')) j++
        val nameStart = j
        while (j < n && (raw[j].isLetterOrDigit() || raw[j] == '-' || raw[j] == '_' || raw[j] == ':')) j++
        if (j > nameStart) {
            builder.addStyle(SpanStyle(color = CodeKeyword, fontWeight = FontWeight.Medium), nameStart, j)
        }
        while (j < n && raw[j] != '>') {
            val ch = raw[j]
            if (ch == '"' || ch == '\'') {
                val end = consumeQuoted(raw, j)
                builder.addStyle(SpanStyle(color = CodeString), j, end)
                j = end
            } else if (ch.isLetter() || ch == '_') {
                val attrStart = j
                while (j < n && (raw[j].isLetterOrDigit() || raw[j] == '-' || raw[j] == '_' || raw[j] == ':')) j++
                builder.addStyle(SpanStyle(color = CodeProperty), attrStart, j)
            } else {
                j++
            }
        }
        return if (j < n) j + 1 else n
    }
}
