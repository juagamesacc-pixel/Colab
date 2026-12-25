package com.jua.colab.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jua.colab.ui.theme.InterFontFamily

// ─────────────────────────────────────────────────────────────────────────────
// Self-contained LaTeX math renderer (no external dependency).
//
// Block math ($$…$$ / \[…\]) is laid out with real typography: stacked
// fractions, overlined roots, superscript/subscript scripts, ∑/∏/∫ limits and
// pmatrix/bmatrix/cases matrices. Inline math ($…$ / \(…\)) renders into an
// AnnotatedString with serif italic styling and baseline-shifted scripts so
// it flows naturally inside paragraphs.
// ─────────────────────────────────────────────────────────────────────────────

private sealed interface LatexNode {
    data class Run(val text: String, val italic: Boolean = true) : LatexNode
    data class Styled(
        val nodes: List<LatexNode>,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val inter: Boolean = false
    ) : LatexNode
    data class Group(val nodes: List<LatexNode>) : LatexNode
    data class Fraction(val numerator: List<LatexNode>, val denominator: List<LatexNode>) : LatexNode
    data class Root(val content: List<LatexNode>, val index: List<LatexNode>? = null) : LatexNode
    data class BigOp(val symbol: String, val limitsSup: List<LatexNode>? = null, val limitsSub: List<LatexNode>? = null) : LatexNode
    data class Scripted(val base: LatexNode, val sup: List<LatexNode>?, val sub: List<LatexNode>?) : LatexNode
    data class Matrix(val rows: List<List<List<LatexNode>>>, val env: String) : LatexNode
}

private sealed interface LatexToken {
    data class Ch(val c: Char) : LatexToken
    data class Cmd(val name: String) : LatexToken
    data object Sup : LatexToken
    data object Sub : LatexToken
    data object Open : LatexToken
    data object Close : LatexToken
}

private val latexSymbols: Map<String, String> = mapOf(
    // Greek
    "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε",
    "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η", "theta" to "θ", "vartheta" to "θ",
    "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
    "pi" to "π", "varpi" to "π", "rho" to "ρ", "sigma" to "σ", "varsigma" to "ς",
    "tau" to "τ", "upsilon" to "υ", "phi" to "φ", "varphi" to "φ", "chi" to "χ",
    "psi" to "ψ", "omega" to "ω",
    "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ",
    "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
    // Operators & relations
    "times" to "×", "div" to "÷", "cdot" to "·", "pm" to "±", "mp" to "∓",
    "leq" to "≤", "le" to "≤", "geq" to "≥", "ge" to "≥", "neq" to "≠", "ne" to "≠",
    "approx" to "≈", "equiv" to "≡", "propto" to "∝", "sim" to "~", "simeq" to "≃",
    "cong" to "≅", "ll" to "≪", "gg" to "≫", "in" to "∈", "notin" to "∉",
    "subset" to "⊂", "supset" to "⊃", "subseteq" to "⊆", "supseteq" to "⊇",
    "cup" to "∪", "cap" to "∩", "emptyset" to "∅", "varnothing" to "∅",
    "forall" to "∀", "exists" to "∃", "neg" to "¬", "land" to "∧", "lor" to "∨",
    "angle" to "∠", "perp" to "⊥", "parallel" to "∥", "mid" to "∣", "nmid" to "∤",
    "infty" to "∞", "partial" to "∂", "nabla" to "∇", "ell" to "ℓ",
    "hbar" to "ℏ", "Re" to "ℜ", "Im" to "ℑ", "aleph" to "ℵ", "wp" to "℘",
    "prime" to "′", "degree" to "°", "circ" to "∘", "bullet" to "•",
    "ldots" to "…", "dots" to "…", "cdots" to "⋯", "vdots" to "⋮", "ddots" to "⋱",
    "rightarrow" to "→", "leftarrow" to "←", "Rightarrow" to "⇒", "Leftarrow" to "⇐",
    "leftrightarrow" to "↔", "Leftrightarrow" to "⇔", "mapsto" to "↦",
    "uparrow" to "↑", "downarrow" to "↓", "nearrow" to "↗",
    "sum" to "∑", "prod" to "∏", "int" to "∫", "oint" to "∮", "iint" to "∬",
    "bigcup" to "⋃", "bigcap" to "⋂",
    // Single-character commands
    "%" to "%", "{" to "{", "}" to "}", "$" to "$", "&" to "&", "#" to "#",
    "_" to "_", "," to " ", ";" to " ", ":" to " ", "!" to "", "/" to " ",
    " " to " ", "quad" to "  ", "qquad" to "    ", "displaystyle" to "",
    "textstyle" to "", "limits" to "", "nolimits" to "", "left" to "", "right" to "",
    "bigl" to "", "bigr" to "", "Bigl" to "", "Bigr" to "", "biggl" to "", "biggr" to "",
    "middle" to ""
)

private val latexFunctionNames = setOf(
    "sin", "cos", "tan", "sec", "csc", "cot", "sinh", "cosh", "tanh",
    "arcsin", "arccos", "arctan", "log", "ln", "exp", "lim", "min", "max",
    "sup", "inf", "det", "tr", "gcd", "deg", "arg", "dim", "ker", "hom"
)

private class LatexParser(private val tokens: List<LatexToken>) {
    private var pos = 0

    private fun peek(): LatexToken? = tokens.getOrNull(pos)
    private fun next(): LatexToken? = tokens.getOrNull(pos++)

    fun parse(): List<LatexNode> = mergeRuns(parseExpression(stopBrace = false))

    private fun mergeRuns(nodes: List<LatexNode>): List<LatexNode> {
        val out = mutableListOf<LatexNode>()
        for (node in nodes) {
            val last = out.lastOrNull()
            if (node is LatexNode.Run && last is LatexNode.Run && node.italic == last.italic) {
                out[out.lastIndex] = last.copy(text = last.text + node.text)
            } else {
                out.add(node)
            }
        }
        return out
    }

    private fun parseExpression(
        stopBrace: Boolean,
        stopAtAmp: Boolean = false,
        stopAtRowSep: Boolean = false,
        stopAtEnd: Boolean = false
    ): List<LatexNode> {
        val nodes = mutableListOf<LatexNode>()
        while (pos < tokens.size) {
            val tok = peek() ?: break
            when {
                tok is LatexToken.Close -> {
                    if (stopBrace) break else pos++
                    continue
                }
                stopAtAmp && tok is LatexToken.Ch && tok.c == '&' -> break
                stopAtRowSep && tok is LatexToken.Cmd && tok.name == "\\" -> break
                stopAtEnd && tok is LatexToken.Cmd && tok.name == "end" -> break
            }
            val atom = parseAtom() ?: continue
            var sup: List<LatexNode>? = null
            var sub: List<LatexNode>? = null
            while (true) {
                when (peek()) {
                    is LatexToken.Sup -> {
                        next()
                        sup = parseArg()
                    }
                    is LatexToken.Sub -> {
                        next()
                        sub = parseArg()
                    }
                    else -> break
                }
            }
            nodes.add(
                if (sup != null || sub != null) {
                    if (atom is LatexNode.BigOp) {
                        atom.copy(limitsSup = sup, limitsSub = sub)
                    } else {
                        LatexNode.Scripted(atom, sup, sub)
                    }
                } else {
                    atom
                }
            )
        }
        return mergeRuns(nodes)
    }

    private fun parseArg(): List<LatexNode> {
        return if (peek() is LatexToken.Open) {
            next()
            val inner = parseExpression(stopBrace = true)
            if (peek() is LatexToken.Close) next()
            inner
        } else {
            listOfNotNull(parseAtom())
        }
    }

    private fun parseRawArgString(): String {
        if (peek() is LatexToken.Open) {
            next()
            val sb = StringBuilder()
            while (pos < tokens.size && peek() !is LatexToken.Close) {
                when (val tok = next()) {
                    is LatexToken.Ch -> sb.append(tok.c)
                    is LatexToken.Cmd -> sb.append(tok.name)
                    else -> Unit
                }
            }
            if (peek() is LatexToken.Close) next()
            return sb.toString().trim()
        }
        return when (val tok = next()) {
            is LatexToken.Ch -> tok.c.toString()
            is LatexToken.Cmd -> tok.name
            else -> ""
        }
    }

    private fun parseAtom(): LatexNode? {
        val tok = next() ?: return null
        return when (tok) {
            is LatexToken.Ch -> LatexNode.Run(tok.c.toString())
            is LatexToken.Open -> {
                val inner = parseExpression(stopBrace = true)
                if (peek() is LatexToken.Close) next()
                LatexNode.Group(inner)
            }
            is LatexToken.Close -> LatexNode.Run("")
            is LatexToken.Sup, is LatexToken.Sub -> LatexNode.Run("")
            is LatexToken.Cmd -> when (tok.name) {
                "frac", "dfrac", "tfrac", "cfrac" -> LatexNode.Fraction(parseArg(), parseArg())
                "sqrt" -> {
                    var index: List<LatexNode>? = null
                    if (peek() is LatexToken.Ch && (peek() as LatexToken.Ch).c == '[') {
                        next() // '['
                        val idxTokens = mutableListOf<LatexToken>()
                        while (pos < tokens.size) {
                            val t = next() ?: break
                            if (t is LatexToken.Ch && t.c == ']') break
                            idxTokens.add(t)
                        }
                        index = LatexParser(idxTokens).parse()
                    }
                    LatexNode.Root(parseArg(), index)
                }
                "sum" -> LatexNode.BigOp("∑")
                "prod" -> LatexNode.BigOp("∏")
                "int" -> LatexNode.BigOp("∫")
                "oint" -> LatexNode.BigOp("∮")
                "iint" -> LatexNode.BigOp("∬")
                "bigcup" -> LatexNode.BigOp("⋃")
                "bigcap" -> LatexNode.BigOp("⋂")
                "text", "textbf", "textit", "mathrm", "mathbf", "mathit",
                "mathbb", "mathcal", "operatorname", "boldsymbol", "bm" -> {
                    LatexNode.Styled(
                        nodes = parseArg(),
                        bold = tok.name == "textbf" || tok.name == "mathbf" || tok.name == "boldsymbol" || tok.name == "bm",
                        italic = tok.name == "textit" || tok.name == "mathit",
                        inter = tok.name == "text" || tok.name == "textbf" || tok.name == "textit"
                    )
                }
                "begin" -> parseMatrix()
                "end" -> LatexNode.Run("")
                else -> {
                    val symbol = latexSymbols[tok.name]
                    when {
                        symbol != null -> LatexNode.Run(symbol, italic = false)
                        tok.name in latexFunctionNames -> LatexNode.Run(tok.name, italic = false)
                        tok.name.length == 1 -> LatexNode.Run(tok.name, italic = false)
                        else -> LatexNode.Run(tok.name)
                    }
                }
            }
        }
    }

    private fun parseMatrix(): LatexNode {
        val env = parseRawArgString()
        if (env == "array" || env == "tabular") {
            parseArg() // alignment spec — discarded
        }
        val matRows = mutableListOf<List<List<LatexNode>>>()
        var cells = mutableListOf<List<LatexNode>>()
        while (pos < tokens.size) {
            val tok = peek() ?: break
            if (tok is LatexToken.Cmd && tok.name == "end") {
                next()
                parseRawArgString()
                break
            }
            val cell = parseExpression(
                stopBrace = false,
                stopAtAmp = true,
                stopAtRowSep = true,
                stopAtEnd = true
            )
            cells.add(cell)
            when (val sep = peek()) {
                is LatexToken.Ch if sep.c == '&' -> next()
                is LatexToken.Cmd if sep.name == "\\" -> {
                    next()
                    matRows.add(cells)
                    cells = mutableListOf()
                }
                else -> {
                    // Either \end (handled at loop top) or an unexpected token;
                    // consume one token to guarantee progress.
                    if (peek() is LatexToken.Cmd && (peek() as LatexToken.Cmd).name == "end") {
                        continue
                    }
                    if (pos < tokens.size && cell.isEmpty()) next()
                }
            }
        }
        if (cells.isNotEmpty() || matRows.isEmpty()) matRows.add(cells)
        return LatexNode.Matrix(matRows, env)
    }
}

private fun tokenizeLatex(latex: String): List<LatexToken> {
    val tokens = mutableListOf<LatexToken>()
    var i = 0
    while (i < latex.length) {
        val c = latex[i]
        when {
            c == '\\' -> {
                if (i + 1 < latex.length && latex[i + 1].isLetter()) {
                    var j = i + 1
                    while (j < latex.length && latex[j].isLetter()) j++
                    tokens.add(LatexToken.Cmd(latex.substring(i + 1, j)))
                    i = j
                } else if (i + 1 < latex.length) {
                    tokens.add(LatexToken.Cmd(latex[i + 1].toString()))
                    i += 2
                } else {
                    i++
                }
            }
            c == '^' -> {
                tokens.add(LatexToken.Sup); i++
            }
            c == '_' -> {
                tokens.add(LatexToken.Sub); i++
            }
            c == '{' -> {
                tokens.add(LatexToken.Open); i++
            }
            c == '}' -> {
                tokens.add(LatexToken.Close); i++
            }
            else -> {
                tokens.add(LatexToken.Ch(c)); i++
            }
        }
    }
    return tokens
}

private fun parseLatex(latex: String): List<LatexNode> =
    runCatching { LatexParser(tokenizeLatex(latex.trim())).parse() }.getOrDefault(emptyList())

// ── Block rendering ─────────────────────────────────────────────────────────

@Composable
fun LatexBlockView(
    latex: String,
    modifier: Modifier = Modifier,
    fontSizeSp: Float = 19f,
    plain: Boolean = false
) {
    val nodes = remember(latex) { parseLatex(latex) }
    val color = MaterialTheme.colorScheme.onSurface
    if (plain) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            contentAlignment = Alignment.Center
        ) {
            LatexRow(nodes = nodes, fontSizeSp = fontSizeSp, color = color)
        }
        return
    }
    GlassCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("latex_block"),
        shape = RoundedCornerShape(18.dp),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            contentAlignment = Alignment.Center
        ) {
            LatexRow(nodes = nodes, fontSizeSp = fontSizeSp, color = color)
        }
    }
}

@Composable
private fun LatexRow(nodes: List<LatexNode>, fontSizeSp: Float, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        nodes.forEach { node -> LatexNodeView(node, fontSizeSp, color) }
    }
}

@Composable
private fun LatexNodeView(node: LatexNode, fontSizeSp: Float, color: Color) {
    when (node) {
        is LatexNode.Run -> {
            if (node.text.isNotEmpty()) {
                Text(
                    text = node.text,
                    style = androidx.compose.ui.text.TextStyle(
                        fontFamily = FontFamily.Serif,
                        fontStyle = if (node.italic) FontStyle.Italic else FontStyle.Normal,
                        fontSize = fontSizeSp.sp,
                        color = color
                    )
                )
            }
        }
        is LatexNode.Group -> LatexRow(node.nodes, fontSizeSp, color)
        is LatexNode.Styled -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                // Render children with Inter (text mode) or Serif (math mode)
                node.nodes.forEach { child ->
                    if (node.inter) {
                        when (child) {
                            is LatexNode.Run -> Text(
                                text = child.text,
                                style = androidx.compose.ui.text.TextStyle(
                                    fontFamily = InterFontFamily,
                                    fontStyle = if (node.italic) FontStyle.Italic else FontStyle.Normal,
                                    fontWeight = if (node.bold) FontWeight.Bold else FontWeight.Normal,
                                    fontSize = fontSizeSp.sp,
                                    color = color
                                )
                            )
                            else -> LatexNodeView(child, fontSizeSp, color)
                        }
                    } else {
                        LatexNodeView(child, fontSizeSp, color)
                    }
                }
            }
        }
        is LatexNode.Fraction -> {
            Column(
                modifier = Modifier
                    .padding(horizontal = 3.dp)
                    .width(IntrinsicSize.Max),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(contentAlignment = Alignment.Center) {
                    LatexRow(node.numerator, fontSizeSp * 0.88f, color)
                }
                Spacer(Modifier.size(2.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.6.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(color.copy(alpha = 0.85f))
                )
                Spacer(Modifier.size(2.dp))
                Box(contentAlignment = Alignment.Center) {
                    LatexRow(node.denominator, fontSizeSp * 0.88f, color)
                }
            }
        }
        is LatexNode.Root -> {
            Row(verticalAlignment = Alignment.Bottom) {
                Box {
                    Text(
                        text = "√",
                        style = androidx.compose.ui.text.TextStyle(
                            fontFamily = FontFamily.Serif,
                            fontSize = (fontSizeSp * 1.35f).sp,
                            color = color
                        )
                    )
                    node.index?.let { idx ->
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 4.dp, y = (-2).dp)
                        ) {
                            LatexRow(idx, fontSizeSp * 0.62f, color)
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .padding(top = 3.dp, start = 2.dp, end = 2.dp)
                        .drawBehind {
                            drawLine(
                                color = color.copy(alpha = 0.85f),
                                start = Offset(0f, 1.5f),
                                end = Offset(size.width, 1.5f),
                                strokeWidth = 1.6.dp.toPx()
                            )
                        }
                        .padding(top = 1.dp)
                ) {
                    LatexRow(node.content, fontSizeSp * 0.92f, color)
                }
            }
        }
        is LatexNode.BigOp -> {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                node.limitsSup?.let { sup ->
                    LatexRow(sup, fontSizeSp * 0.62f, color)
                }
                Text(
                    text = node.symbol,
                    style = androidx.compose.ui.text.TextStyle(
                        fontFamily = FontFamily.Serif,
                        fontSize = (fontSizeSp * 1.5f).sp,
                        color = color
                    )
                )
                node.limitsSub?.let { sub ->
                    LatexRow(sub, fontSizeSp * 0.62f, color)
                }
            }
        }
        is LatexNode.Scripted -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LatexNodeView(node.base, fontSizeSp, color)
                Column {
                    node.sup?.let { sup ->
                        Box(modifier = Modifier.offset(y = (-fontSizeSp * 0.22f).dp)) {
                            LatexRow(sup, fontSizeSp * 0.62f, color)
                        }
                    }
                    node.sub?.let { sub ->
                        Box(modifier = Modifier.offset(y = (fontSizeSp * 0.10f).dp)) {
                            LatexRow(sub, fontSizeSp * 0.62f, color)
                        }
                    }
                }
            }
        }
        is LatexNode.Matrix -> {
            val (openDelim, closeDelim) = when (node.env) {
                "pmatrix" -> "(" to ")"
                "bmatrix" -> "[" to "]"
                "Bmatrix" -> "{" to "}"
                "vmatrix" -> "|" to "|"
                "Vmatrix" -> "‖" to "‖"
                "cases" -> "{" to ""
                else -> "" to ""
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (openDelim.isNotEmpty()) {
                    Text(
                        text = openDelim,
                        style = androidx.compose.ui.text.TextStyle(
                            fontFamily = FontFamily.Serif,
                            fontSize = (fontSizeSp * 1.7f).sp,
                            color = color
                        )
                    )
                }
                Column(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    node.rows.forEach { row ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            row.forEach { cell ->
                                Box(contentAlignment = Alignment.Center) {
                                    LatexRow(cell, fontSizeSp * 0.9f, color)
                                }
                            }
                        }
                    }
                }
                if (closeDelim.isNotEmpty()) {
                    Text(
                        text = closeDelim,
                        style = androidx.compose.ui.text.TextStyle(
                            fontFamily = FontFamily.Serif,
                            fontSize = (fontSizeSp * 1.7f).sp,
                            color = color
                        )
                    )
                }
            }
        }
    }
}

// ── Inline rendering (into AnnotatedString) ─────────────────────────────────

private fun AnnotatedString.Builder.appendLatexNode(node: LatexNode, color: Color) {
    when (node) {
        is LatexNode.Run -> {
            if (node.text.isNotEmpty()) {
                pushStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Serif,
                        fontStyle = if (node.italic) FontStyle.Italic else FontStyle.Normal,
                        color = color
                    )
                )
                append(node.text)
                pop()
            }
        }
        is LatexNode.Group -> node.nodes.forEach { appendLatexNode(it, color) }
        is LatexNode.Styled -> {
            pushStyle(
                SpanStyle(
                    fontFamily = if (node.inter) InterFontFamily else FontFamily.Serif,
                    fontStyle = if (node.italic) FontStyle.Italic else FontStyle.Normal,
                    fontWeight = if (node.bold) FontWeight.Bold else FontWeight.Normal,
                    color = color
                )
            )
            node.nodes.forEach { appendLatexNode(it, color) }
            pop()
        }
        is LatexNode.Fraction -> {
            append("(")
            node.numerator.forEach { appendLatexNode(it, color) }
            append(")⁄(")
            node.denominator.forEach { appendLatexNode(it, color) }
            append(")")
        }
        is LatexNode.Root -> {
            append("√(")
            node.content.forEach { appendLatexNode(it, color) }
            append(")")
        }
        is LatexNode.BigOp -> {
            node.limitsSub?.let { sub ->
                sub.forEach { appendLatexNode(it, color) }
            }
            append(node.symbol)
            node.limitsSup?.let { sup ->
                sup.forEach { appendLatexNode(it, color) }
            }
        }
        is LatexNode.Scripted -> {
            appendLatexNode(node.base, color)
            node.sup?.let { sup ->
                pushStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 10.5.sp))
                sup.forEach { appendLatexNode(it, color) }
                pop()
            }
            node.sub?.let { sub ->
                pushStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 10.5.sp))
                sub.forEach { appendLatexNode(it, color) }
                pop()
            }
        }
        is LatexNode.Matrix -> {
            node.rows.forEachIndexed { rowIdx, row ->
                if (rowIdx > 0) append("; ")
                row.forEachIndexed { cellIdx, cell ->
                    if (cellIdx > 0) append(", ")
                    cell.forEach { appendLatexNode(it, color) }
                }
            }
        }
    }
}

/** Converts a LaTeX fragment into styled inline text (for $…$ inside paragraphs). */
fun latexToAnnotated(latex: String, color: Color): AnnotatedString {
    val nodes = parseLatex(latex)
    return buildAnnotatedString {
        withStyle(SpanStyle(background = color.copy(alpha = 0.08f))) {
            nodes.forEach { appendLatexNode(it, color) }
        }
    }
}
