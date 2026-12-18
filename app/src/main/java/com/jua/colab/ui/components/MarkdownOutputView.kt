package com.jua.colab.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jua.colab.ui.theme.CodeTextStyle
import com.jua.colab.ui.theme.MontserratFontFamily
import com.jua.colab.ui.theme.UbuntuFontFamily
import com.jua.colab.ui.theme.UbuntuMonoFontFamily

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class CodeFence(val lang: String, val code: String) : MdBlock
    data class BlockQuote(val text: String) : MdBlock
    data class ListItem(val bullet: String, val indentLevel: Int, val text: String, val checked: Boolean? = null) : MdBlock
    data object HorizontalRule : MdBlock
    data class Table(
        val headers: List<String>,
        val alignments: List<TextAlign>,
        val rows: List<List<String>>
    ) : MdBlock
    data class ThinkBlock(val text: String) : MdBlock
}

private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.*)$""")
private val HR_REGEX = Regex("""^\s*(?:[-*_]\s*){3,}$""")
private val UL_REGEX = Regex("""^(\s*)[-*+]\s+(.*)$""")
private val OL_REGEX = Regex("""^(\s*)(\d+[.)])\s+(.*)$""")
private val TASK_REGEX = Regex("""^\[( |x|X)\]\s+(.*)$""")
private val TABLE_SEP_REGEX = Regex("""^\s*\|?(?:\s*:?-{1,}:?\s*\|)+\s*(?::?-{1,}:?\s*\|?)?\s*$""")

@Composable
fun MarkdownOutputView(
    markdown: String,
    baseColor: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val linkColor = MaterialTheme.colorScheme.primary
    val inlineCodeBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val inlineCodeFg = MaterialTheme.colorScheme.secondary

    SelectionContainer(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            blocks.forEach { block ->
                when (block) {
                    is MdBlock.Heading -> {
                        val fontSize = when (block.level) {
                            1 -> 20.sp
                            2 -> 18.sp
                            3 -> 16.sp
                            4 -> 15.sp
                            else -> 14.sp
                        }
                        val annotated = remember(block.text, baseColor) {
                            parseInlineMarkdown(block.text, baseColor, linkColor, inlineCodeBg, inlineCodeFg)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            MdClickableText(
                                text = annotated,
                                style = TextStyle(
                                    fontFamily = MontserratFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = fontSize,
                                    lineHeight = (fontSize.value + 6).sp,
                                    color = baseColor
                                ),
                                onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } }
                            )
                            if (block.level <= 2) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                            }
                        }
                    }

                    is MdBlock.Paragraph -> {
                        val annotated = remember(block.text, baseColor) {
                            parseInlineMarkdown(block.text, baseColor, linkColor, inlineCodeBg, inlineCodeFg)
                        }
                        MdClickableText(
                            text = annotated,
                            style = TextStyle(
                                fontFamily = UbuntuFontFamily,
                                fontSize = 14.sp,
                                lineHeight = 21.sp,
                                color = baseColor
                            ),
                            onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } }
                        )
                    }

                    is MdBlock.BlockQuote -> {
                        val quoteColor = MaterialTheme.colorScheme.onSurfaceVariant
                        val annotated = remember(block.text, quoteColor) {
                            parseInlineMarkdown(block.text, quoteColor, linkColor, inlineCodeBg, inlineCodeFg)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .clip(RoundedCornerShape(6.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.7f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                            Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                MdClickableText(
                                    text = annotated,
                                    style = TextStyle(
                                        fontFamily = UbuntuFontFamily,
                                        fontStyle = FontStyle.Italic,
                                        fontSize = 13.5.sp,
                                        lineHeight = 20.sp,
                                        color = quoteColor
                                    ),
                                    onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } }
                                )
                            }
                        }
                    }

                    is MdBlock.ThinkBlock -> {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Psychology,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = "Thinking",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (block.text.isNotBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = block.text.trim(),
                                        style = TextStyle(
                                            fontFamily = UbuntuFontFamily,
                                            fontStyle = FontStyle.Italic,
                                            fontSize = 12.5.sp,
                                            lineHeight = 18.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    )
                                }
                            }
                        }
                    }

                    is MdBlock.ListItem -> {
                        val annotated = remember(block.text, baseColor) {
                            parseInlineMarkdown(block.text, baseColor, linkColor, inlineCodeBg, inlineCodeFg)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = (block.indentLevel * 14).dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            if (block.checked != null) {
                                Icon(
                                    imageVector = if (block.checked) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                                    contentDescription = if (block.checked) "Checked" else "Unchecked",
                                    tint = if (block.checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .padding(top = 2.dp, end = 6.dp)
                                        .size(16.dp)
                                )
                            } else {
                                Text(
                                    text = block.bullet,
                                    style = TextStyle(
                                        fontFamily = UbuntuFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        lineHeight = 21.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    ),
                                    modifier = Modifier.widthIn(min = 18.dp).padding(end = 6.dp)
                                )
                            }
                            MdClickableText(
                                text = annotated,
                                style = TextStyle(
                                    fontFamily = UbuntuFontFamily,
                                    fontSize = 14.sp,
                                    lineHeight = 21.sp,
                                    color = baseColor
                                ),
                                onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    is MdBlock.CodeFence -> {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF0A0D12),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color(0xFF121822))
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = block.lang.ifBlank { "code" },
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = UbuntuMonoFontFamily,
                                        color = Color(0xFF8B949E)
                                    )
                                    IconButton(
                                        onClick = {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("Code Block", block.code))
                                        },
                                        modifier = Modifier.size(26.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ContentCopy,
                                            contentDescription = "Copy code block",
                                            tint = Color(0xFF8B949E),
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(10.dp)
                                ) {
                                    Text(
                                        text = block.code,
                                        softWrap = false,
                                        style = CodeTextStyle.copy(
                                            fontFamily = UbuntuMonoFontFamily,
                                            fontSize = 12.5.sp,
                                            lineHeight = 18.sp,
                                            color = Color(0xFFE6EDF3)
                                        )
                                    )
                                }
                            }
                        }
                    }

                    is MdBlock.HorizontalRule -> {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                            thickness = 1.dp,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }

                    is MdBlock.Table -> {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                            ) {
                                // Header row
                                Row(
                                    modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                ) {
                                    block.headers.forEachIndexed { colIdx, header ->
                                        val align = block.alignments.getOrElse(colIdx) { TextAlign.Start }
                                        val annotated = remember(header, baseColor) {
                                            parseInlineMarkdown(header, baseColor, linkColor, inlineCodeBg, inlineCodeFg)
                                        }
                                        Text(
                                            text = annotated,
                                            style = TextStyle(
                                                fontFamily = MontserratFontFamily,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.5.sp,
                                                color = baseColor,
                                                textAlign = align
                                            ),
                                            modifier = Modifier
                                                .widthIn(min = 96.dp, max = 240.dp)
                                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                        )
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                // Body rows
                                block.rows.forEachIndexed { rowIdx, row ->
                                    val rowBg = if (rowIdx % 2 == 1) {
                                        MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.45f)
                                    } else {
                                        Color.Transparent
                                    }
                                    Row(modifier = Modifier.background(rowBg)) {
                                        for (colIdx in block.headers.indices) {
                                            val cellText = row.getOrElse(colIdx) { "" }
                                            val align = block.alignments.getOrElse(colIdx) { TextAlign.Start }
                                            val annotated = remember(cellText, baseColor) {
                                                parseInlineMarkdown(cellText, baseColor, linkColor, inlineCodeBg, inlineCodeFg)
                                            }
                                            Text(
                                                text = annotated,
                                                style = TextStyle(
                                                    fontFamily = UbuntuFontFamily,
                                                    fontSize = 12.5.sp,
                                                    lineHeight = 18.sp,
                                                    color = baseColor,
                                                    textAlign = align
                                                ),
                                                modifier = Modifier
                                                    .widthIn(min = 96.dp, max = 240.dp)
                                                    .padding(horizontal = 10.dp, vertical = 7.dp)
                                            )
                                        }
                                    }
                                    if (rowIdx < block.rows.lastIndex) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun MdClickableText(
    text: AnnotatedString,
    style: TextStyle,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    ClickableText(
        text = text,
        style = style,
        modifier = modifier,
        onClick = { offset ->
            text.getStringAnnotations(tag = "URL", start = offset, end = offset)
                .firstOrNull()?.let { onOpenUrl(it.item) }
        }
    )
}

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val normalized = raw.replace("\r\n", "\n").replace("\r", "")
    val lines = normalized.split("\n")
    val blocks = mutableListOf<MdBlock>()
    var i = 0

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (trimmed.isEmpty()) {
            i++
            continue
        }

        // <think> ... </think> blocks common in reasoning LLM outputs
        if (trimmed.startsWith("<think>")) {
            val sb = StringBuilder()
            val firstRest = line.substringAfter("<think>")
            if (firstRest.contains("</think>")) {
                blocks += MdBlock.ThinkBlock(firstRest.substringBefore("</think>"))
                val after = firstRest.substringAfter("</think>").trim()
                if (after.isNotEmpty()) blocks += MdBlock.Paragraph(after)
                i++
                continue
            }
            if (firstRest.isNotBlank()) sb.appendLine(firstRest)
            i++
            var trailingAfterThink: String? = null
            while (i < lines.size) {
                val cur = lines[i]
                if (cur.contains("</think>")) {
                    val before = cur.substringBefore("</think>")
                    if (before.isNotBlank()) sb.appendLine(before)
                    trailingAfterThink = cur.substringAfter("</think>").trim().takeIf { it.isNotEmpty() }
                    i++
                    break
                }
                sb.appendLine(cur)
                i++
            }
            blocks += MdBlock.ThinkBlock(sb.toString())
            if (trailingAfterThink != null) {
                blocks += MdBlock.Paragraph(trailingAfterThink)
            }
            continue
        }

        // Fenced code block ``` or ~~~
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            val fence = if (trimmed.startsWith("```")) "```" else "~~~"
            val lang = trimmed.removePrefix(fence).trim()
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith(fence)) {
                codeLines += lines[i]
                i++
            }
            if (i < lines.size) i++
            blocks += MdBlock.CodeFence(lang = lang, code = codeLines.joinToString("\n"))
            continue
        }

        // Horizontal rule (***, ---, ___)
        if (HR_REGEX.matches(line)) {
            blocks += MdBlock.HorizontalRule
            i++
            continue
        }

        // ATX Heading (# .. ######)
        HEADING_REGEX.matchEntire(trimmed)?.let { m ->
            blocks += MdBlock.Heading(level = m.groupValues[1].length, text = m.groupValues[2].trim())
            i++
            continue
        }

        // GFM Table (header row with '|' followed by separator row |---|---|)
        if (line.contains("|") && i + 1 < lines.size && TABLE_SEP_REGEX.matches(lines[i + 1])) {
            val headers = splitTableRow(line)
            val sepCells = splitTableRow(lines[i + 1])
            val alignments = sepCells.map { cell ->
                val c = cell.trim()
                when {
                    c.startsWith(":") && c.endsWith(":") -> TextAlign.Center
                    c.endsWith(":") -> TextAlign.End
                    else -> TextAlign.Start
                }
            }
            val rows = mutableListOf<List<String>>()
            i += 2
            while (i < lines.size && lines[i].contains("|") && lines[i].isNotBlank()) {
                rows += splitTableRow(lines[i])
                i++
            }
            blocks += MdBlock.Table(headers = headers, alignments = alignments, rows = rows)
            continue
        }

        // Blockquote (> ...)
        if (trimmed.startsWith(">")) {
            val quoteLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                quoteLines += lines[i].trim().removePrefix(">").trimStart()
                i++
            }
            blocks += MdBlock.BlockQuote(quoteLines.joinToString("\n"))
            continue
        }

        // Unordered / Task List
        UL_REGEX.matchEntire(line)?.let { m ->
            val indent = (m.groupValues[1].length / 2).coerceAtMost(4)
            val rawItem = m.groupValues[2]
            val taskMatch = TASK_REGEX.matchEntire(rawItem)
            if (taskMatch != null) {
                blocks += MdBlock.ListItem(
                    bullet = "•",
                    indentLevel = indent,
                    text = taskMatch.groupValues[2],
                    checked = taskMatch.groupValues[1].equals("x", ignoreCase = true)
                )
            } else {
                blocks += MdBlock.ListItem(
                    bullet = "•",
                    indentLevel = indent,
                    text = rawItem
                )
            }
            i++
            continue
        }

        // Ordered List
        OL_REGEX.matchEntire(line)?.let { m ->
            val indent = (m.groupValues[1].length / 2).coerceAtMost(4)
            blocks += MdBlock.ListItem(
                bullet = m.groupValues[2],
                indentLevel = indent,
                text = m.groupValues[3]
            )
            i++
            continue
        }

        // Paragraph: coalesce consecutive plain lines until blank line or block starter
        val paraLines = mutableListOf<String>()
        while (i < lines.size) {
            val cur = lines[i]
            val curTrim = cur.trim()
            if (curTrim.isEmpty() ||
                curTrim.startsWith("```") ||
                curTrim.startsWith("~~~") ||
                curTrim.startsWith("<think>") ||
                curTrim.startsWith(">") ||
                HR_REGEX.matches(cur) ||
                HEADING_REGEX.matches(curTrim) ||
                UL_REGEX.matches(cur) ||
                OL_REGEX.matches(cur) ||
                (cur.contains("|") && i + 1 < lines.size && TABLE_SEP_REGEX.matches(lines[i + 1]))
            ) {
                break
            }
            paraLines += curTrim
            i++
        }
        if (paraLines.isNotEmpty()) {
            blocks += MdBlock.Paragraph(paraLines.joinToString("\n"))
        } else {
            i++
        }
    }

    return blocks
}

private fun splitTableRow(line: String): List<String> {
    var trimmed = line.trim()
    if (trimmed.startsWith("|")) trimmed = trimmed.substring(1)
    if (trimmed.endsWith("|")) trimmed = trimmed.substring(0, trimmed.length - 1)
    return trimmed.split("|").map { it.trim() }
}

private fun parseInlineMarkdown(
    text: String,
    baseColor: Color,
    linkColor: Color,
    inlineCodeBg: Color,
    inlineCodeFg: Color
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val n = text.length

    fun appendStyled(str: String, style: SpanStyle) {
        pushStyle(style)
        append(str)
        pop()
    }

    while (i < n) {
        // Escaped character \* \_ \`
        if (text[i] == '\\' && i + 1 < n) {
            append(text[i + 1])
            i += 2
            continue
        }

        // Inline code `...`
        if (text[i] == '`') {
            val close = text.indexOf('`', i + 1)
            if (close > i) {
                appendStyled(
                    text.substring(i + 1, close),
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = inlineCodeBg,
                        color = inlineCodeFg
                    )
                )
                i = close + 1
                continue
            }
        }

        // Link [label](url)
        if (text[i] == '[') {
            val closeBracket = text.indexOf(']', i + 1)
            if (closeBracket > i && closeBracket + 1 < n && text[closeBracket + 1] == '(') {
                val closeParen = text.indexOf(')', closeBracket + 2)
                if (closeParen > closeBracket + 1) {
                    val label = text.substring(i + 1, closeBracket)
                    val url = text.substring(closeBracket + 2, closeParen).trim()
                    pushStringAnnotation(tag = "URL", annotation = url)
                    appendStyled(
                        label,
                        SpanStyle(
                            color = linkColor,
                            textDecoration = TextDecoration.Underline,
                            fontWeight = FontWeight.Medium
                        )
                    )
                    pop()
                    i = closeParen + 1
                    continue
                }
            }
        }

        // Bold + Italic ***...*** or ___...___
        if (text.startsWith("***", i) || text.startsWith("___", i)) {
            val delim = text.substring(i, i + 3)
            val close = text.indexOf(delim, i + 3)
            if (close > i + 3) {
                val inner = parseInlineMarkdown(
                    text.substring(i + 3, close),
                    baseColor, linkColor, inlineCodeBg, inlineCodeFg
                )
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic))
                append(inner)
                pop()
                i = close + 3
                continue
            }
        }

        // Bold **...** or __...__
        if (text.startsWith("**", i) || text.startsWith("__", i)) {
            val delim = text.substring(i, i + 2)
            val close = text.indexOf(delim, i + 2)
            if (close > i + 2) {
                val inner = parseInlineMarkdown(
                    text.substring(i + 2, close),
                    baseColor, linkColor, inlineCodeBg, inlineCodeFg
                )
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                append(inner)
                pop()
                i = close + 2
                continue
            }
        }

        // Strikethrough ~~...~~
        if (text.startsWith("~~", i)) {
            val close = text.indexOf("~~", i + 2)
            if (close > i + 2) {
                val inner = parseInlineMarkdown(
                    text.substring(i + 2, close),
                    baseColor, linkColor, inlineCodeBg, inlineCodeFg
                )
                pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = baseColor.copy(alpha = 0.7f)))
                append(inner)
                pop()
                i = close + 2
                continue
            }
        }

        // Italic *...* or _..._
        if ((text[i] == '*' || text[i] == '_') && !text.startsWith("${text[i]}${text[i]}", i)) {
            val delim = text[i]
            val close = text.indexOf(delim, i + 1)
            if (close > i + 1 && !text.substring(i + 1, close).contains('\n')) {
                val inner = parseInlineMarkdown(
                    text.substring(i + 1, close),
                    baseColor, linkColor, inlineCodeBg, inlineCodeFg
                )
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(inner)
                pop()
                i = close + 1
                continue
            }
        }

        append(text[i])
        i++
    }
}
