package org.ward.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// --------------------------------------------------------------------------------------------------------- AST
sealed class MathNode {
    data class Seq(val items: List<MathNode>) : MathNode()
    data class Text(
        val text: String,
        val italic: Boolean = false,
        val bold: Boolean = false,
        val mono: Boolean = false,
    ) : MathNode()
    data class SubSup(val base: MathNode, val sub: MathNode? = null, val sup: MathNode? = null) : MathNode()
    data class Frac(val num: MathNode, val den: MathNode) : MathNode()
    data class Sqrt(val radicand: MathNode, val index: MathNode? = null) : MathNode()
    data class BigOp(
        val symbol: String,
        val sub: MathNode? = null,
        val sup: MathNode? = null,
        val isText: Boolean = false,
    ) : MathNode()
    data class Accent(val kind: String, val body: MathNode) : MathNode()
    data class Matrix(val rows: List<List<MathNode>>, val left: String = "", val right: String = "") : MathNode()
}

// ----------------------------------------------------------------------------------------------------- Symbols
private val MATH_SYMBOLS = mapOf(
    // Greek lowercase
    "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ϵ",
    "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η", "theta" to "θ", "vartheta" to "ϑ",
    "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
    "omicron" to "ο", "pi" to "π", "varpi" to "ϖ", "rho" to "ρ", "varrho" to "ϱ",
    "sigma" to "σ", "varsigma" to "ς", "tau" to "τ", "upsilon" to "υ", "phi" to "ϕ",
    "varphi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
    // Greek uppercase
    "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ",
    "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
    // Binary operators & punctuation
    "pm" to "±", "mp" to "∓", "times" to "×", "div" to "÷", "cdot" to "·", "cdots" to "⋯",
    "ldots" to "…", "dots" to "…", "vdots" to "⋮", "ddots" to "⋱", "ast" to "∗", "star" to "⋆",
    "circ" to "∘", "bullet" to "•", "oplus" to "⊕", "ominus" to "⊖", "otimes" to "⊗",
    "oslash" to "⊘", "odot" to "⊙", "dagger" to "†", "ddagger" to "‡", "setminus" to "∖",
    "wr" to "≀", "amalg" to "⨿", "diamond" to "⋄", "triangle" to "△",
    // Relations
    "le" to "≤", "leq" to "≤", "leqslant" to "≤", "ge" to "≥", "geq" to "≥", "geqslant" to "≥",
    "ne" to "≠", "neq" to "≠", "approx" to "≈", "equiv" to "≡", "sim" to "∼", "simeq" to "≃",
    "cong" to "≅", "propto" to "∝", "ll" to "≪", "gg" to "≫", "prec" to "≺", "succ" to "≻",
    "preceq" to "⪯", "succeq" to "⪰", "subset" to "⊂", "supset" to "⊃", "subseteq" to "⊆",
    "supseteq" to "⊇", "nsubseteq" to "⊈", "nsupseteq" to "⊉", "in" to "∈", "notin" to "∉",
    "ni" to "∋", "owns" to "∋", "mid" to "∣", "nmid" to "∤", "parallel" to "∥", "perp" to "⊥",
    "models" to "⊨", "vdash" to "⊢", "dashv" to "⊣", "asymp" to "≍", "doteq" to "≐",
    "triangleq" to "≜", "colon" to ":",
    // Set & logic
    "cup" to "∪", "cap" to "∩", "uplus" to "⊎", "sqcap" to "⊓", "sqcup" to "⊔",
    "emptyset" to "∅", "varnothing" to "∅", "forall" to "∀", "exists" to "∃", "nexists" to "∄",
    "neg" to "¬", "lnot" to "¬", "land" to "∧", "wedge" to "∧", "lor" to "∨", "vee" to "∨",
    "top" to "⊤", "bot" to "⊥", "therefore" to "∴", "because" to "∵", "qed" to "∎",
    // Arrows
    "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "gets" to "←",
    "leftrightarrow" to "↔", "Rightarrow" to "⇒", "Leftarrow" to "⇐",
    "Leftrightarrow" to "⇔", "implies" to "⟹", "impliedby" to "⟸", "iff" to "⟺",
    "longrightarrow" to "⟶", "longleftarrow" to "⟵", "longleftrightarrow" to "⟷",
    "mapsto" to "↦", "longmapsto" to "⟼", "uparrow" to "↑", "downarrow" to "↓",
    "updownarrow" to "↕", "Uparrow" to "⇑", "Downarrow" to "⇓", "nearrow" to "↗",
    "searrow" to "↘", "swarrow" to "↙", "nwarrow" to "↖", "hookrightarrow" to "↪",
    "hookleftarrow" to "↩", "rightharpoonup" to "⇀", "rightharpoondown" to "⇁",
    // Calculus & misc
    "infty" to "∞", "partial" to "∂", "nabla" to "∇", "prime" to "′", "degree" to "°",
    "angle" to "∠", "measuredangle" to "∡", "hbar" to "ℏ", "ell" to "ℓ", "wp" to "℘",
    "Re" to "ℜ", "Im" to "ℑ", "aleph" to "ℵ", "beth" to "ℶ", "gimel" to "ℷ",
    "imath" to "ı", "jmath" to "ȷ", "flat" to "♭", "natural" to "♮", "sharp" to "♯",
    "clubsuit" to "♣", "diamondsuit" to "♢", "heartsuit" to "♡", "spadesuit" to "♠",
    "checkmark" to "✓",
    // Delimiters & spaces
    "langle" to "⟨", "rangle" to "⟩", "lceil" to "⌈", "rceil" to "⌉",
    "lfloor" to "⌊", "rfloor" to "⌋", "lbrace" to "{", "rbrace" to "}",
    "vert" to "|", "Vert" to "‖", "backslash" to "\\",
    "quad" to "  ", "qquad" to "    ", "," to " ", ";" to " ", ":" to " ", "!" to "", " " to " ",
    "{" to "{", "}" to "}", "%" to "%", "$" to "$", "&" to "&", "#" to "#", "_" to "_",
)

private val SPACED_SYMBOLS = setOf(
    "pm", "mp", "times", "div", "cdot", "ast", "star", "circ",
    "oplus", "ominus", "otimes", "oslash", "odot", "setminus",
    "cup", "cap", "uplus", "sqcap", "sqcup", "land", "wedge", "lor", "vee",
    "le", "leq", "leqslant", "ge", "geq", "geqslant", "ne", "neq",
    "approx", "equiv", "sim", "simeq", "cong", "propto", "ll", "gg",
    "prec", "succ", "preceq", "succeq", "subset", "supset", "subseteq", "supseteq",
    "nsubseteq", "nsupseteq", "in", "notin", "ni", "owns", "mid", "nmid",
    "parallel", "perp", "models", "vdash", "dashv", "asymp", "doteq", "triangleq",
    "to", "rightarrow", "leftarrow", "gets", "leftrightarrow",
    "Rightarrow", "Leftarrow", "Leftrightarrow", "implies", "impliedby", "iff",
    "longrightarrow", "longleftarrow", "longleftrightarrow", "mapsto", "longmapsto",
)

private val BIG_OPS = mapOf(
    "sum" to ("∑" to false),
    "prod" to ("∏" to false),
    "coprod" to ("∐" to false),
    "int" to ("∫" to false),
    "iint" to ("∬" to false),
    "iiint" to ("∭" to false),
    "oint" to ("∮" to false),
    "bigcup" to ("⋃" to false),
    "bigcap" to ("⋂" to false),
    "bigvee" to ("⋁" to false),
    "bigwedge" to ("⋀" to false),
    "bigoplus" to ("⨁" to false),
    "bigotimes" to ("⨂" to false),
    "lim" to ("lim" to true),
    "limsup" to ("lim sup" to true),
    "liminf" to ("lim inf" to true),
    "sup" to ("sup" to true),
    "inf" to ("inf" to true),
    "max" to ("max" to true),
    "min" to ("min" to true),
    "argmax" to ("arg max" to true),
    "argmin" to ("arg min" to true),
)

private val MATH_FUNCTIONS = setOf(
    "sin", "cos", "tan", "cot", "sec", "csc",
    "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh", "coth",
    "log", "ln", "lg", "exp", "det", "dim", "gcd", "hom", "ker",
    "deg", "arg", "Pr", "mod", "bmod", "pmod", "tr", "rank", "span",
)

private val BLACKBOARD = mapOf(
    'A' to "𝔸", 'B' to "𝔹", 'C' to "ℂ", 'D' to "𝔻", 'E' to "𝔼", 'F' to "𝔽", 'G' to "𝔾",
    'H' to "ℍ", 'I' to "𝕀", 'J' to "𝕁", 'K' to "𝕂", 'L' to "𝕃", 'M' to "𝕄", 'N' to "ℕ",
    'O' to "𝕆", 'P' to "ℙ", 'Q' to "ℚ", 'R' to "ℝ", 'S' to "𝕊", 'T' to "𝕋", 'U' to "𝕌",
    'V' to "𝕍", 'W' to "𝕎", 'X' to "𝕏", 'Y' to "𝕐", 'Z' to "ℤ",
)

private val CALLIGRAPHIC = mapOf(
    'A' to "𝒜", 'B' to "ℬ", 'C' to "𝒞", 'D' to "𝒟", 'E' to "ℰ", 'F' to "ℱ", 'G' to "𝒢",
    'H' to "ℋ", 'I' to "ℐ", 'J' to "𝒥", 'K' to "𝒦", 'L' to "ℒ", 'M' to "ℳ", 'N' to "𝒩",
    'O' to "𝒪", 'P' to "𝒫", 'Q' to "𝒬", 'R' to "ℛ", 'S' to "𝒮", 'T' to "𝒯", 'U' to "𝒰",
    'V' to "𝒱", 'W' to "𝒲", 'X' to "𝒳", 'Y' to "𝒴", 'Z' to "𝒵",
)

private val COMBINING_ACCENTS = mapOf(
    "hat" to "\u0302", "widehat" to "\u0302",
    "bar" to "\u0304", "overline" to "\u0304",
    "vec" to "\u20d7",
    "tilde" to "\u0303", "widetilde" to "\u0303",
    "dot" to "\u0307", "ddot" to "\u0308",
    "acute" to "\u0301", "grave" to "\u0300",
    "check" to "\u030c", "breve" to "\u0306",
    "underline" to "\u0332",
)

private val MATRIX_DELIMS = mapOf(
    "pmatrix" to ("(" to ")"),
    "bmatrix" to ("[" to "]"),
    "Bmatrix" to ("{" to "}"),
    "vmatrix" to ("|" to "|"),
    "Vmatrix" to ("‖" to "‖"),
    "matrix" to ("" to ""),
    "smallmatrix" to ("(" to ")"),
    "cases" to ("{" to ""),
    "dcases" to ("{" to ""),
    "aligned" to ("" to ""),
    "align" to ("" to ""),
    "align*" to ("" to ""),
    "gather" to ("" to ""),
    "gather*" to ("" to ""),
    "array" to ("" to ""),
)

// ------------------------------------------------------------------------------------------------------ Parser
private class LatexParser(private val s: String) {
    private val n = s.length
    private var i = 0

    private fun skipWs() {
        while (i < n && s[i].isWhitespace()) i++
    }

    private fun readCmd(): String {
        i++ // skip '\\'
        if (i >= n) return ""
        val ch = s[i]
        if (ch.isLetter()) {
            val start = i
            while (i < n && (s[i].isLetter() || s[i] == '*')) i++
            return s.substring(start, i)
        }
        i++
        return ch.toString()
    }

    private fun readGroupRaw(): String {
        skipWs()
        if (i >= n) return ""
        if (s[i] != '{') {
            return if (s[i] == '\\') "\\" + readCmd() else s[i++].toString()
        }
        i++
        var depth = 1
        val start = i
        while (i < n && depth > 0) {
            val c = s[i]
            if (c == '\\' && i + 1 < n) {
                i += 2
                continue
            }
            if (c == '{') depth++
            else if (c == '}') {
                depth--
                if (depth == 0) {
                    val out = s.substring(start, i)
                    i++
                    return out
                }
            }
            i++
        }
        return s.substring(start, i)
    }

    private fun readBracketRaw(): String? {
        skipWs()
        if (i >= n || s[i] != '[') return null
        i++
        var depth = 1
        val start = i
        while (i < n && depth > 0) {
            val c = s[i]
            if (c == '\\' && i + 1 < n) {
                i += 2
                continue
            }
            if (c == '[') depth++
            else if (c == ']') {
                depth--
                if (depth == 0) {
                    val out = s.substring(start, i)
                    i++
                    return out
                }
            }
            i++
        }
        return s.substring(start, i)
    }

    private fun readArg(): MathNode {
        skipWs()
        if (i >= n) return MathNode.Text("")
        if (s[i] == '{') {
            i++
            val node = parseUntil('}')
            if (i < n && s[i] == '}') i++
            return node
        }
        return parseAtom(true).first ?: MathNode.Text("")
    }

    private fun readScripts(): Pair<MathNode?, MathNode?> {
        var sub: MathNode? = null
        var sup: MathNode? = null
        while (true) {
            val save = i
            skipWs()
            if (i < n && s[i] == '\\') {
                val cmdStart = i
                val cmd = readCmd()
                if (cmd == "limits" || cmd == "nolimits") {
                    continue
                }
                i = cmdStart
            }
            if (i < n && s[i] == '_' && sub == null) {
                i++
                sub = readArg()
            } else if (i < n && s[i] == '^' && sup == null) {
                i++
                sup = readArg()
            } else if (i < n && s[i] == '\'') {
                val sb = StringBuilder()
                while (i < n && s[i] == '\'') {
                    sb.append('′')
                    i++
                }
                val pnode = MathNode.Text(sb.toString())
                sup = if (sup == null) pnode else MathNode.Seq(listOf(sup, pnode))
            } else {
                i = save
                break
            }
        }
        return sub to sup
    }

    fun parseUntil(stopChar: Char? = null): MathNode {
        val items = mutableListOf<MathNode>()
        var expectOperand = true
        while (i < n) {
            val c = s[i]
            if (stopChar != null && c == stopChar) break
            if (c.isWhitespace()) {
                i++
                continue
            }
            var (atom, nextExpect) = parseAtom(expectOperand)
            if (atom == null) break
            val (sub, sup) = readScripts()
            if (sub != null || sup != null) {
                atom = if (atom is MathNode.BigOp && atom.sub == null && atom.sup == null) {
                    atom.copy(sub = sub, sup = sup)
                } else {
                    nextExpect = false
                    MathNode.SubSup(atom, sub, sup)
                }
            }
            items.add(atom)
            expectOperand = nextExpect
        }
        return when (items.size) {
            0 -> MathNode.Text("")
            1 -> items[0]
            else -> MathNode.Seq(items)
        }
    }

    private fun parseEnvironment(env: String): MathNode {
        if (env == "array") readGroupRaw()
        val endTag = "\\end{$env}"
        val endPos = s.indexOf(endTag, i)
        val body = if (endPos < 0) {
            val rest = s.substring(i)
            i = n
            rest
        } else {
            val part = s.substring(i, endPos)
            i = endPos + endTag.length
            part
        }
        val rows = splitTopLevel(body, "\\\\")
            .filter { it.isNotBlank() }
            .map { rawRow ->
                splitTopLevel(rawRow, "&").map { cell -> LatexParser(cell).parseUntil() }
            }
        val (left, right) = MATRIX_DELIMS[env] ?: ("" to "")
        return MathNode.Matrix(rows, left, right)
    }

    private fun parseAtom(expectOperand: Boolean = true): Pair<MathNode?, Boolean> {
        if (i >= n) return null to expectOperand
        val c = s[i]
        if (c == '{') {
            i++
            val node = parseUntil('}')
            if (i < n && s[i] == '}') i++
            return node to false
        }
        if (c == '}') return null to expectOperand
        if (c == '~') {
            i++
            return MathNode.Text(" ") to expectOperand
        }
        if (c == '\\') {
            val cmd = readCmd()
            if (cmd.isEmpty()) return MathNode.Text("\\") to false
            if (cmd == "\\") return MathNode.Text("\n") to true
            if (cmd == "begin") return parseEnvironment(readGroupRaw().trim()) to false
            if (cmd in setOf("frac", "dfrac", "tfrac", "cfrac")) {
                val num = readArg()
                val den = readArg()
                return MathNode.Frac(num, den) to false
            }
            if (cmd in setOf("binom", "dbinom", "tbinom")) {
                val top = readArg()
                val bot = readArg()
                return MathNode.Matrix(listOf(listOf(top), listOf(bot)), "(", ")") to false
            }
            if (cmd == "sqrt") {
                val idxRaw = readBracketRaw()
                val rad = readArg()
                val idx = idxRaw?.let { LatexParser(it).parseUntil() }
                return MathNode.Sqrt(rad, idx) to false
            }
            if (cmd in setOf("left", "right", "big", "Big", "bigg", "Bigg", "bigl", "bigr", "Bigl", "Bigr")) {
                skipWs()
                if (i >= n) return MathNode.Text("") to expectOperand
                if (s[i] == '.') {
                    i++
                    return MathNode.Text("") to expectOperand
                }
                if (s[i] == '\\') {
                    val dcmd = readCmd()
                    return MathNode.Text(MATH_SYMBOLS[dcmd] ?: dcmd) to (cmd in setOf("left", "bigl", "Bigl"))
                }
                val dch = s[i++]
                return MathNode.Text(dch.toString()) to (dch in "([{")
            }
            if (cmd in setOf("text", "textrm", "mathrm", "operatorname", "mbox", "hbox")) {
                return MathNode.Text(readGroupRaw(), italic = false) to false
            }
            if (cmd in setOf("mathbf", "textbf", "boldsymbol", "bm")) {
                return MathNode.Text(latexToPlain(readGroupRaw()), italic = false, bold = true) to false
            }
            if (cmd in setOf("mathit", "textit")) {
                return MathNode.Text(latexToPlain(readGroupRaw()), italic = true) to false
            }
            if (cmd in setOf("texttt", "mathtt")) {
                return MathNode.Text(readGroupRaw(), italic = false, mono = true) to false
            }
            if (cmd == "mathbb") {
                return MathNode.Text(readGroupRaw().map { BLACKBOARD[it] ?: it.toString() }.joinToString("")) to false
            }
            if (cmd in setOf("mathcal", "mathscr")) {
                return MathNode.Text(readGroupRaw().map { CALLIGRAPHIC[it] ?: it.toString() }.joinToString("")) to false
            }
            if (cmd in COMBINING_ACCENTS) {
                return MathNode.Accent(cmd, readArg()) to false
            }
            if (cmd in setOf("limits", "nolimits", "displaystyle", "textstyle", "scriptstyle", "nonumber", "notag")) {
                return MathNode.Text("") to expectOperand
            }
            if (cmd in setOf("color", "textcolor")) {
                readGroupRaw()
                return if (cmd == "textcolor") (readArg() to false) else (MathNode.Text("") to expectOperand)
            }
            BIG_OPS[cmd]?.let { (sym, isText) ->
                return MathNode.BigOp(sym, null, null, isText) to true
            }
            if (cmd in MATH_FUNCTIONS) return MathNode.Text(cmd, italic = false) to true
            MATH_SYMBOLS[cmd]?.let { sym ->
                if (cmd in SPACED_SYMBOLS) {
                    if (expectOperand && cmd in setOf("pm", "mp")) {
                        return MathNode.Text(sym) to true
                    }
                    return MathNode.Text(" $sym ") to true
                }
                return MathNode.Text(sym) to false
            }
            return MathNode.Text(cmd) to false
        }
        if (c == '-') {
            i++
            return MathNode.Text(if (expectOperand) "−" else " − ") to true
        }
        if (c == '+') {
            i++
            return MathNode.Text(if (expectOperand) "+" else " + ") to true
        }
        if (c in "=<>") {
            i++
            return MathNode.Text(" $c ") to true
        }
        if (c == ',' || c == ';') {
            i++
            return MathNode.Text("$c ") to true
        }
        if (c in "([") {
            i++
            return MathNode.Text(c.toString()) to true
        }
        if (c.isLetter()) {
            i++
            return MathNode.Text(c.toString(), italic = true) to false
        }
        if (c.isDigit()) {
            val start = i
            while (i < n && (s[i].isDigit() || s[i] == '.')) i++
            return MathNode.Text(s.substring(start, i), italic = false) to false
        }
        i++
        return MathNode.Text(c.toString()) to false
    }
}

private fun splitTopLevel(text: String, sep: String): List<String> {
    val out = mutableListOf<String>()
    var depth = 0
    val buf = StringBuilder()
    var i = 0
    val n = text.length
    val sl = sep.length
    while (i < n) {
        if (depth == 0 && i + sl <= n && text.substring(i, i + sl) == sep) {
            out.add(buf.toString())
            buf.setLength(0)
            i += sl
            continue
        }
        val c = text[i]
        if (c == '{') depth++
        else if (c == '}' && depth > 0) depth--
        buf.append(c)
        i++
    }
    out.add(buf.toString())
    return out
}

fun parseLatex(src: String): MathNode = LatexParser(src.trim()).parseUntil()

private fun nodePlain(node: MathNode): String = when (node) {
    is MathNode.Text -> node.text
    is MathNode.Seq -> node.items.joinToString("") { nodePlain(it) }
    is MathNode.SubSup -> buildString {
        append(nodePlain(node.base))
        if (node.sub != null) append("_${nodePlain(node.sub)}")
        if (node.sup != null) append("^${nodePlain(node.sup)}")
    }
    is MathNode.Frac -> "${nodePlain(node.num)}/${nodePlain(node.den)}"
    is MathNode.Sqrt -> "√(${nodePlain(node.radicand)})"
    is MathNode.BigOp -> "${node.symbol} "
    is MathNode.Accent -> {
        val body = nodePlain(node.body).trim()
        val comb = COMBINING_ACCENTS[node.kind] ?: ""
        if (body.length == 1 && comb.isNotEmpty()) body + comb else body
    }
    is MathNode.Matrix -> node.rows.joinToString("; ") { r -> r.joinToString(", ") { nodePlain(it) } }
}

internal fun latexToPlain(src: String): String = nodePlain(parseLatex(src))

/**
 * Currency- and shell-variable-safe scanner for inline `$ ... $` math starting at [start].
 * Returns the index of the closing `$`, or `-1` if [start] does not open a valid inline math span.
 *
 * Rejects prices like `$5`, `$100`, `$5-$10`, `($5) and ($10)`, and shell variables like
 * `$HOME`, `$HOME/$USER`, and `PATH=$HOME/bin:$PATH`.
 */
internal fun findInlineDollarMathEnd(src: String, start: Int): Int {
    if (start < 0 || start >= src.length || src[start] != '$') return -1
    if (start + 1 >= src.length) return -1
    if (start > 0 && (src[start - 1] == '$' || src[start - 1].isLetterOrDigit())) return -1
    if (src[start + 1] == '$' || src[start + 1].isWhitespace()) return -1
    var j = start + 1
    while (j < src.length) {
        val ch = src[j]
        if (ch == '\\' && j + 1 < src.length) {
            j += 2
            continue
        }
        if (ch == '\n' && j + 1 < src.length && src[j + 1] == '\n') {
            return -1
        }
        if (ch == '$') {
            val validClose = j > start + 1 &&
                !src[j - 1].isWhitespace() &&
                (j + 1 >= src.length || (!src[j + 1].isLetterOrDigit() && src[j + 1] != '$'))
            if (validClose && src.substring(start + 1, j).isNotBlank()) {
                return j
            }
            return -1
        }
        j++
    }
    return -1
}

// -------------------------------------------------------------------------------------- Inline AnnotatedString
fun appendLatexInline(b: AnnotatedString.Builder, src: String, base: SpanStyle?) {
    val serifBase = (base ?: SpanStyle()).merge(SpanStyle(fontFamily = FontFamily.Serif))
    appendMathNode(b, parseLatex(src), serifBase, 1f)
}

private fun appendMathNode(b: AnnotatedString.Builder, node: MathNode, base: SpanStyle, scale: Float) {
    fun emit(text: String, extra: SpanStyle? = null) {
        if (text.isEmpty()) return
        val start = b.length
        b.append(text)
        val merged = if (extra != null) base.merge(extra) else base
        b.addStyle(merged, start, b.length)
    }
    when (node) {
        is MathNode.Text -> {
            val st = when {
                node.mono -> SpanStyle(fontFamily = FontFamily.Monospace, fontStyle = FontStyle.Normal)
                node.bold && node.italic -> SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)
                node.bold -> SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Normal)
                node.italic -> SpanStyle(fontStyle = FontStyle.Italic)
                else -> SpanStyle(fontStyle = FontStyle.Normal)
            }
            emit(node.text, st)
        }
        is MathNode.Seq -> node.items.forEach { appendMathNode(b, it, base, scale) }
        is MathNode.SubSup -> {
            appendMathNode(b, node.base, base, scale)
            val scriptSize = (13.5f * scale * 0.78f).sp
            if (node.sub != null) {
                val subStyle = base.merge(SpanStyle(fontSize = scriptSize, baselineShift = BaselineShift.Subscript))
                appendMathNode(b, node.sub, subStyle, scale * 0.85f)
            }
            if (node.sup != null) {
                val supStyle = base.merge(SpanStyle(fontSize = scriptSize, baselineShift = BaselineShift.Superscript))
                appendMathNode(b, node.sup, supStyle, scale * 0.85f)
            }
        }
        is MathNode.Frac -> {
            val numPlain = nodePlain(node.num).trim()
            val denPlain = nodePlain(node.den).trim()
            val wrapNum = numPlain.length > 2 && numPlain.any { it in " +-−" }
            val wrapDen = denPlain.length > 2 && denPlain.any { it in " +-−" }
            if (wrapNum) emit("(")
            appendMathNode(b, node.num, base, scale)
            if (wrapNum) emit(")")
            emit("/")
            if (wrapDen) emit("(")
            appendMathNode(b, node.den, base, scale)
            if (wrapDen) emit(")")
        }
        is MathNode.Sqrt -> {
            if (node.index != null) {
                val idxStyle = base.merge(SpanStyle(fontSize = (11f * scale).sp, baselineShift = BaselineShift.Superscript))
                appendMathNode(b, node.index, idxStyle, scale * 0.8f)
            }
            val radPlain = nodePlain(node.radicand).trim()
            emit("√")
            if (radPlain.length > 1) emit("(")
            appendMathNode(b, node.radicand, base, scale)
            if (radPlain.length > 1) emit(")")
        }
        is MathNode.BigOp -> {
            emit(node.symbol, SpanStyle(fontStyle = FontStyle.Normal))
            val scriptSize = (13.5f * scale * 0.78f).sp
            if (node.sub != null) {
                appendMathNode(b, node.sub, base.merge(SpanStyle(fontSize = scriptSize, baselineShift = BaselineShift.Subscript)), scale * 0.85f)
            }
            if (node.sup != null) {
                appendMathNode(b, node.sup, base.merge(SpanStyle(fontSize = scriptSize, baselineShift = BaselineShift.Superscript)), scale * 0.85f)
            }
            emit(" ")
        }
        is MathNode.Accent -> {
            if (node.kind == "underline") {
                appendMathNode(b, node.body, base.merge(SpanStyle(textDecoration = TextDecoration.Underline)), scale)
            } else {
                val body = nodePlain(node.body).trim()
                val comb = COMBINING_ACCENTS[node.kind] ?: ""
                val text = if (body.length == 1 && comb.isNotEmpty()) body + comb
                else if (comb.isNotEmpty()) body.map { if (it.isWhitespace()) it.toString() else "$it$comb" }.joinToString("")
                else body
                val italic = (node.body as? MathNode.Text)?.italic == true
                emit(text, SpanStyle(fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal))
            }
        }
        is MathNode.Matrix -> {
            emit(node.left)
            node.rows.forEachIndexed { rIdx, row ->
                if (rIdx > 0) emit("; ")
                row.forEachIndexed { cIdx, cell ->
                    if (cIdx > 0) emit(", ")
                    appendMathNode(b, cell, base, scale)
                }
            }
            emit(node.right)
        }
    }
}

// --------------------------------------------------------------------------------------- Display Math Widget
private fun hasLayoutNode(node: MathNode): Boolean = when (node) {
    is MathNode.Frac, is MathNode.BigOp, is MathNode.Sqrt, is MathNode.Matrix -> true
    is MathNode.Seq -> node.items.any { hasLayoutNode(it) }
    is MathNode.SubSup -> hasLayoutNode(node.base) ||
        (node.sub != null && hasLayoutNode(node.sub)) ||
        (node.sup != null && hasLayoutNode(node.sup))
    else -> false
}

@Composable
fun DisplayMathBlock(
    tex: String,
    color: Color,
    onLongPress: (() -> Unit)? = null,
    onSave: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val ast = remember(tex) { parseLatex(tex) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "MATH",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                if (onSave != null) {
                    IconButton(onClick = onSave) {
                        Icon(Icons.Filled.Download, "Save LaTeX")
                    }
                }
                IconButton(onClick = {
                    context.copyText(tex)
                    android.widget.Toast.makeText(context, "LaTeX copied", android.widget.Toast.LENGTH_SHORT).show()
                }) {
                    Icon(Icons.Filled.ContentCopy, "Copy LaTeX")
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (onLongPress != null) {
                            Modifier.pointerInput(onLongPress) {
                                detectTapGestures(onLongPress = { onLongPress() })
                            }
                        } else Modifier
                    )
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                MathNodeView(ast, color, fontSize = 17.sp)
            }
        }
    }
}

@Composable
private fun MathInlineLabel(node: MathNode, color: Color, fontSize: TextUnit) {
    val annotated = remember(node, color, fontSize) {
        val b = AnnotatedString.Builder()
        appendMathNode(b, node, SpanStyle(fontFamily = FontFamily.Serif, color = color, fontSize = fontSize), 1f)
        b.toAnnotatedString()
    }
    Text(annotated, color = color, fontSize = fontSize)
}

@Composable
private fun MathNodeView(node: MathNode, color: Color, fontSize: TextUnit) {
    if (!hasLayoutNode(node)) {
        MathInlineLabel(node, color, fontSize)
        return
    }
    val subSize = (fontSize.value * 0.78f).coerceAtLeast(11f).sp
    when (node) {
        is MathNode.Seq -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val run = mutableListOf<MathNode>()
                @Composable
                fun flush() {
                    if (run.isNotEmpty()) {
                        MathInlineLabel(MathNode.Seq(run.toList()), color, fontSize)
                        run.clear()
                    }
                }
                for (item in node.items) {
                    if (hasLayoutNode(item)) {
                        flush()
                        MathNodeView(item, color, fontSize)
                    } else {
                        run.add(item)
                    }
                }
                flush()
            }
        }
        is MathNode.Frac -> {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 3.dp).width(IntrinsicSize.Max)
            ) {
                MathNodeView(node.num, color, subSize)
                HorizontalDivider(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    thickness = 1.dp,
                    color = color.copy(alpha = 0.75f)
                )
                MathNodeView(node.den, color, subSize)
            }
        }
        is MathNode.BigOp -> {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 4.dp)
            ) {
                if (node.sup != null) MathNodeView(node.sup, color, (fontSize.value * 0.68f).coerceAtLeast(10f).sp)
                Text(
                    node.symbol,
                    fontFamily = FontFamily.Serif,
                    fontSize = if (node.isText) fontSize else (fontSize.value * 1.45f).sp,
                    color = color
                )
                if (node.sub != null) MathNodeView(node.sub, color, (fontSize.value * 0.68f).coerceAtLeast(10f).sp)
            }
        }
        is MathNode.Sqrt -> {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 2.dp)) {
                if (node.index != null) {
                    Box(Modifier.align(Alignment.Top).padding(end = 1.dp)) {
                        MathNodeView(node.index, color, (fontSize.value * 0.62f).coerceAtLeast(9f).sp)
                    }
                }
                Text("√", fontFamily = FontFamily.Serif, fontSize = (fontSize.value * 1.15f).sp, color = color)
                Box(
                    Modifier
                        .drawBehind {
                            drawLine(
                                color = color.copy(alpha = 0.75f),
                                start = Offset(0f, 1.dp.toPx()),
                                end = Offset(size.width, 1.dp.toPx()),
                                strokeWidth = 1.dp.toPx()
                            )
                        }
                        .padding(top = 2.dp, start = 2.dp, end = 3.dp)
                ) {
                    MathNodeView(node.radicand, color, fontSize)
                }
            }
        }
        is MathNode.Matrix -> {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 2.dp)) {
                if (node.left.isNotEmpty()) {
                    Text(
                        node.left,
                        fontFamily = FontFamily.Serif,
                        fontSize = (fontSize.value * 1.6f).sp,
                        color = color.copy(alpha = 0.85f),
                        modifier = Modifier.padding(end = 4.dp)
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    node.rows.forEach { row ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            row.forEach { cell -> MathNodeView(cell, color, fontSize) }
                        }
                    }
                }
                if (node.right.isNotEmpty()) {
                    Text(
                        node.right,
                        fontFamily = FontFamily.Serif,
                        fontSize = (fontSize.value * 1.6f).sp,
                        color = color.copy(alpha = 0.85f),
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            }
        }
        is MathNode.SubSup -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MathNodeView(node.base, color, fontSize)
                Column {
                    if (node.sup != null) MathNodeView(node.sup, color, (fontSize.value * 0.7f).coerceAtLeast(10f).sp)
                    if (node.sub != null) MathNodeView(node.sub, color, (fontSize.value * 0.7f).coerceAtLeast(10f).sp)
                }
            }
        }
        else -> MathInlineLabel(node, color, fontSize)
    }
}
