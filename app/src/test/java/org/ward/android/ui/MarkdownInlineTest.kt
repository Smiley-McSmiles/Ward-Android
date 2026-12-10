package org.ward.android.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownInlineTest {

    @Test
    fun disallowedLinkSchemeDoesNotRecurseInfinitely() {
        val result = inline("See [notes](file:///tmp/a) and [foo](bar) and [x](javascript:alert(1))", Color.Black, Color.Blue)
        assertEquals("See [notes](file:///tmp/a) and [foo](bar) and [x](javascript:alert(1))", result.text)
        assertTrue(result.getStringAnnotations("URL", 0, result.length).isEmpty())
    }

    @Test
    fun allowedLinkSchemeStillAnnotated() {
        val result = inline("Visit [Ward](https://example.org/ward) now", Color.Black, Color.Blue)
        assertEquals("Visit Ward now", result.text)
        val urls = result.getStringAnnotations("URL", 0, result.length)
        assertEquals(1, urls.size)
        assertEquals("https://example.org/ward", urls[0].item)
    }

    @Test
    fun formattingInsideDisallowedBracketsStillRendersSafely() {
        val result = inline("[**bold**](not-a-url)", Color.Black, Color.Blue)
        assertEquals("[bold](not-a-url)", result.text)
    }
}
