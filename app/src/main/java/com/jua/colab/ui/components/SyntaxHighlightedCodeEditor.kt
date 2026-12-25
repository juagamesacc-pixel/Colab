package com.jua.colab.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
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
import com.jua.colab.ui.theme.CodeKeyword
import com.jua.colab.ui.theme.CodeNumber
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

private val TOKEN_REGEX = Regex(
    """((?:#|//).*$)|('''[\s\S]*?'''|\"\"\"[\s\S]*?\"\"\"|'[^'\n]*'|\"[^\"\n]*\"|`[^`]*`)(\b\d+(?:\.\d+)?\b)|(\b[A-Za-z_][A-Za-z0-9_]*\b)|(@[A-Za-z_][A-Za-z0-9_]*)""",
    RegexOption.MULTILINE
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
    val visualTransformation = remember(isMarkdown, colorScheme, language) {
        if (isMarkdown) {
            VisualTransformation.None
        } else {
            PythonSyntaxVisualTransformation(
                keywordColor = CodeKeyword,
                stringColor = CodeString,
                commentColor = CodeComment,
                numberColor = CodeNumber,
                decoratorColor = CodeDecorator,
                keywords = if (language.lowercase() == "python" || language.lowercase() == "py") {
                    PYTHON_KEYWORDS
                } else {
                    GENERIC_KEYWORDS
                }
            )
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(10.dp))
            .background(colorScheme.surfaceContainerLowest)
            .padding(vertical = 10.dp, horizontal = 8.dp)
    ) {
        // Pinned line numbers gutter
        Column(
            modifier = Modifier
                .width(30.dp)
                .fillMaxHeight()
                .padding(end = 6.dp)
        ) {
            for (line in 1..lineCount) {
                Text(
                    text = line.toString(),
                    style = CodeTextStyle.copy(
                        fontSize = (fontSizeSp - 2).coerceAtLeast(9).sp,
                        lineHeight = lineHeightSp,
                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                    ),
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(colorScheme.outlineVariant)
        )

        Spacer(Modifier.width(10.dp))

        // Horizontally scrollable code pane so long lines overflow cleanly without breaking line-number alignment
        var paneWidthPx by remember { mutableIntStateOf(0) }
        val minPaneWidthDp = with(density) { paneWidthPx.toDp() }
        Box(
            modifier = Modifier
                .weight(1f)
                .onSizeChanged { paneWidthPx = it.width }
                .horizontalScroll(horizontalScrollState)
        ) {
            if (code.isEmpty()) {
                Text(
                    text = placeholder ?: if (isMarkdown) "Write Markdown notes..." else "# Enter Python code...",
                    softWrap = false,
                    style = CodeTextStyle.copy(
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
                    textFieldValue = updated
                    if (updated.text != code) {
                        onCodeChange(updated.text)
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

private class PythonSyntaxVisualTransformation(
    private val keywordColor: Color,
    private val stringColor: Color,
    private val commentColor: Color,
    private val numberColor: Color,
    private val decoratorColor: Color,
    private val keywords: Set<String> = PYTHON_KEYWORDS
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val highlighted = buildAnnotatedString {
            append(raw)
            TOKEN_REGEX.findAll(raw).forEach { match ->
                when {
                    match.groups[1] != null -> addStyle(
                        SpanStyle(color = commentColor),
                        match.range.first,
                        match.range.last + 1
                    )
                    match.groups[2] != null -> addStyle(
                        SpanStyle(color = stringColor),
                        match.range.first,
                        match.range.last + 1
                    )
                    match.groups[3] != null -> addStyle(
                        SpanStyle(color = numberColor),
                        match.range.first,
                        match.range.last + 1
                    )
                    match.groups[4] != null && match.value in keywords -> addStyle(
                        SpanStyle(color = keywordColor, fontWeight = FontWeight.Medium),
                        match.range.first,
                        match.range.last + 1
                    )
                    match.groups[5] != null -> addStyle(
                        SpanStyle(color = decoratorColor),
                        match.range.first,
                        match.range.last + 1
                    )
                }
            }
        }
        return TransformedText(highlighted, OffsetMapping.Identity)
    }
}
