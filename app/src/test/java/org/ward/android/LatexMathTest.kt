package org.ward.android

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.BaselineShift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ward.android.ui.Block
import org.ward.android.ui.MathNode
import org.ward.android.ui.appendLatexInline
import org.ward.android.ui.findInlineDollarMathEnd
import org.ward.android.ui.inline
import org.ward.android.ui.latexToPlain
import org.ward.android.ui.parseBlocks
import org.ward.android.ui.parseLatex

class LatexMathTest {
    private val fg = Color(0xFF111111)
    private val link = Color(0xFF0055CC)

    private fun renderInline(src: String): AnnotatedString = inline(src, fg, link)

    private fun AnnotatedString.hasSerifSpan(): Boolean =
        spanStyles.any { it.item.fontFamily == FontFamily.Serif && it.start < it.end }

    @Test
    fun currencyAmountsDoNotTriggerInlineMath() {
        val cases = listOf(
            "It costs \$5.",
            "Budget is \$100 total.",
            "Costs \$5 or \$10 and \$20 total.",
            "Range is \$5-\$10 per item.",
            "Split \$100/\$200 evenly.",
            "Prices (\$5) and (\$10) apply.",
            "Paid 100\$ and 200\$ in cash.",
            "Escaped \\\$x\\\$ stays literal.",
        )
        for (text in cases) {
            val rendered = renderInline(text)
            assertFalse("Unexpected math span in: $text", rendered.hasSerifSpan())
        }
        assertEquals("Costs \$5 or \$10 and \$20 total.", renderInline("Costs \$5 or \$10 and \$20 total.").text)
        assertEquals("Range is \$5-\$10 per item.", renderInline("Range is \$5-\$10 per item.").text)
    }

    @Test
    fun shellVariablesDoNotTriggerInlineMath() {
        val cases = listOf(
            "Check \$HOME first.",
            "Use \$HOME and \$USER here.",
            "Path is \$HOME/\$USER/bin.",
            "export PATH=\$HOME/bin:\$PATH",
            "Compare (\$HOME) and (\$USER).",
        )
        for (text in cases) {
            val rendered = renderInline(text)
            assertFalse("Unexpected math span in shell text: $text", rendered.hasSerifSpan())
            assertEquals(text, rendered.text)
        }
    }

    @Test
    fun inlineDollarAndParenMathRenderProperly() {
        val out = renderInline("Energy \$E = mc^2\$ and \\(\\alpha_1 + \\beta_2 \\leq \\gamma\\).")
        assertTrue("Expected serif math spans", out.hasSerifSpan())
        assertTrue(out.text.contains("E = mc2"))
        assertTrue(out.text.contains("α1 + β2 ≤ γ"))
        assertTrue(
            "Expected superscript span for exponent",
            out.spanStyles.any { it.item.baselineShift == BaselineShift.Superscript }
        )
        assertTrue(
            "Expected subscript span for indices",
            out.spanStyles.any { it.item.baselineShift == BaselineShift.Subscript }
        )

        // Adjacent punctuation and parentheses around inline math
        val paren = renderInline("Note (\$x + 1\$), \$y\$.")
        assertTrue(paren.hasSerifSpan())
        assertEquals("Note (x + 1), y.", paren.text)

        // Inline $$...$$ renders cleanly without leaking stray '$'
        val inlineDouble = renderInline("Formula \$\$E = mc^2\$\$ works.")
        assertTrue(inlineDouble.hasSerifSpan())
        assertFalse(inlineDouble.text.contains("$"))
        assertTrue(inlineDouble.text.contains("E = mc2"))

        // Unmatched $$ stays literal and does not swallow following text
        val unmatchedDouble = renderInline("Literal \$\$ here and \$5")
        assertFalse(unmatchedDouble.hasSerifSpan())
        assertEquals("Literal \$\$ here and \$5", unmatchedDouble.text)
    }

    @Test
    fun inlineCodeTakesPrecedenceOverInlineMath() {
        val out = renderInline("Run `\$x + y\$` literally, then \$x + y\$.")
        assertTrue(out.text.contains("\$x + y\$"))
        assertTrue(out.getStringAnnotations("CODE", 0, out.length).any { it.item == "\$x + y\$" })
        assertTrue(out.hasSerifSpan())
    }

    @Test
    fun findInlineDollarMathEndBoundaries() {
        assertEquals(-1, findInlineDollarMathEnd("\$5", 0))
        assertEquals(-1, findInlineDollarMathEnd("\$HOME/\$USER", 0))
        assertEquals(-1, findInlineDollarMathEnd("a\$x\$b", 1))
        assertEquals(-1, findInlineDollarMathEnd("\$ x \$", 0))
        assertEquals(2, findInlineDollarMathEnd("\$x\$", 0))
        assertEquals(7, findInlineDollarMathEnd("(\$a + b\$)", 1))
    }

    @Test
    fun displayMathBlocksSingleAndMultiline() {
        val md = """
            Quadratic:

            $$
            x = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}
            $$

            \[\sum_{i=1}^{n} i^2 = \frac{n(n+1)(2n+1)}{6}\]

            $$\int_0^\infty e^{-x^2}\,dx = \frac{\sqrt{\pi}}{2}$$

            ```tex
            ${'$'}${'$'}not a math block$$
            ```
        """.trimIndent()

        val blocks = parseBlocks(md)
        val mathBlocks = blocks.filterIsInstance<Block.Math>()
        assertEquals(3, mathBlocks.size)
        assertEquals("x = \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}", mathBlocks[0].tex)
        assertEquals("\\sum_{i=1}^{n} i^2 = \\frac{n(n+1)(2n+1)}{6}", mathBlocks[1].tex)
        assertEquals("\\int_0^\\infty e^{-x^2}\\,dx = \\frac{\\sqrt{\\pi}}{2}", mathBlocks[2].tex)

        val codeBlocks = blocks.filterIsInstance<Block.Code>()
        assertEquals(1, codeBlocks.size)
        assertTrue(codeBlocks[0].text.contains("\$\$not a math block\$\$"))
    }

    @Test
    fun unclosedDisplayMathFallsBackToParagraph() {
        val blocks = parseBlocks("\$\$unclosed formula\nstill text")
        assertTrue(blocks.filterIsInstance<Block.Math>().isEmpty())
        assertTrue(blocks.filterIsInstance<Block.Paragraph>().isNotEmpty())
    }

    @Test
    fun parsesFractionsAndNestedFractions() {
        val simple = parseLatex("\\frac{a + b}{c - d}")
        assertTrue(simple is MathNode.Frac)
        val frac = simple as MathNode.Frac
        assertEquals("a + b/c − d", latexToPlain("\\frac{a + b}{c - d}"))
        assertTrue(frac.num is MathNode.Seq)
        assertTrue(frac.den is MathNode.Seq)

        val nested = parseLatex("\\dfrac{1}{1 + \\frac{1}{x}}")
        assertTrue(nested is MathNode.Frac)
        val outerDen = (nested as MathNode.Frac).den as MathNode.Seq
        assertTrue(outerDen.items.any { it is MathNode.Frac })
    }

    @Test
    fun parsesRootsWithAndWithoutIndex() {
        val sqrtNode = parseLatex("\\sqrt{b^2 - 4ac}")
        assertTrue(sqrtNode is MathNode.Sqrt)
        val sq = sqrtNode as MathNode.Sqrt
        assertNull(sq.index)
        assertTrue(latexToPlain("-b \\pm \\sqrt{b^2 - 4ac}").contains("−b ± √(b^2 − 4ac)"))

        val nthRoot = parseLatex("\\sqrt[3]{x + 1}")
        assertTrue(nthRoot is MathNode.Sqrt)
        val nth = nthRoot as MathNode.Sqrt
        assertNotNull(nth.index)
        assertEquals("3", (nth.index as MathNode.Text).text)
    }

    @Test
    fun parsesBigOperatorsWithLimits() {
        val sum = parseLatex("\\sum_{i=1}^{n}")
        assertTrue(sum is MathNode.BigOp)
        val s = sum as MathNode.BigOp
        assertEquals("∑", s.symbol)
        assertFalse(s.isText)
        assertNotNull(s.sub)
        assertNotNull(s.sup)

        // \limits between operator and scripts must still attach to BigOp
        val sumLimits = parseLatex("\\sum\\limits_{i=1}^{n}")
        assertTrue(sumLimits is MathNode.BigOp)
        val sl = sumLimits as MathNode.BigOp
        assertEquals("∑", sl.symbol)
        assertNotNull(sl.sub)
        assertNotNull(sl.sup)

        val prod = parseLatex("\\prod_{k=1}^{m}")
        assertTrue(prod is MathNode.BigOp && prod.symbol == "∏" && prod.sub != null && prod.sup != null)

        val integral = parseLatex("\\int_0^\\infty")
        assertTrue(integral is MathNode.BigOp && integral.symbol == "∫" && integral.sub != null && integral.sup != null)

        val lim = parseLatex("\\lim_{x \\to 0}")
        assertTrue(lim is MathNode.BigOp && lim.symbol == "lim" && lim.isText && lim.sub != null)
    }

    @Test
    fun parsesSuperscriptsSubscriptsAndPrimes() {
        val node = parseLatex("x_i^2")
        assertTrue(node is MathNode.SubSup)
        val ss = node as MathNode.SubSup
        assertEquals("x", (ss.base as MathNode.Text).text)
        assertEquals("i", (ss.sub as MathNode.Text).text)
        assertEquals("2", (ss.sup as MathNode.Text).text)

        val prime = parseLatex("f''(x)")
        assertTrue(prime is MathNode.Seq)
        val first = (prime as MathNode.Seq).items.first()
        assertTrue(first is MathNode.SubSup)
        assertEquals("′′", ((first as MathNode.SubSup).sup as MathNode.Text).text)
    }

    @Test
    fun parsesMatricesCasesAndBinomials() {
        val pmat = parseLatex("\\begin{pmatrix} a & b \\\\ c & d \\end{pmatrix}")
        assertTrue(pmat is MathNode.Matrix)
        val m = pmat as MathNode.Matrix
        assertEquals("(", m.left)
        assertEquals(")", m.right)
        assertEquals(2, m.rows.size)
        assertEquals(2, m.rows[0].size)
        assertEquals(2, m.rows[1].size)

        val bmat = parseLatex("\\begin{bmatrix} 1 & 0 \\\\ 0 & 1 \\end{bmatrix}")
        assertTrue(bmat is MathNode.Matrix && bmat.left == "[" && bmat.right == "]")

        val cases = parseLatex("\\begin{cases} x & x \\geq 0 \\\\ -x & x < 0 \\end{cases}")
        assertTrue(cases is MathNode.Matrix)
        val c = cases as MathNode.Matrix
        assertEquals("{", c.left)
        assertEquals("", c.right)
        assertEquals(2, c.rows.size)

        val binom = parseLatex("\\binom{n}{k}")
        assertTrue(binom is MathNode.Matrix && binom.left == "(" && binom.right == ")" && binom.rows.size == 2)
    }

    @Test
    fun parsesGreekLettersSymbolsBlackboardAndAccents() {
        val plain = latexToPlain(
            "\\forall x \\in \\mathbb{R}, \\exists \\epsilon > 0 : " +
                "\\alpha \\times \\beta \\cdot \\gamma \\leq \\delta \\geq \\theta \\neq \\omega \\approx \\infty \\rightarrow \\Omega"
        )
        for (sym in listOf("∀", "∈", "ℝ", "∃", "ϵ", "α", "×", "β", "·", "γ", "≤", "δ", "≥", "θ", "≠", "ω", "≈", "∞", "→", "Ω")) {
            assertTrue("Expected symbol '$sym' in '$plain'", plain.contains(sym))
        }

        val cal = latexToPlain("\\mathcal{L}")
        assertEquals("ℒ", cal)

        val hat = parseLatex("\\hat{x}")
        assertTrue(hat is MathNode.Accent && hat.kind == "hat")

        val b = AnnotatedString.Builder()
        appendLatexInline(b, "x + 2", null)
        val styled = b.toAnnotatedString()
        assertEquals("x + 2", styled.text)
        assertTrue(styled.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
    }
}
