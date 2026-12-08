package com.mbobka.checklist.model

import org.junit.Assert.assertEquals
import org.junit.Test

class InlineMarkdownTest {
    @Test
    fun plainTextIsOneSpan() {
        assertEquals(listOf(Span("just text")), InlineMarkdown.parse("just text"))
    }

    @Test
    fun stylesAreRecognised() {
        assertEquals(
            listOf(
                Span("run "),
                Span("npm test", code = true),
                Span(" and "),
                Span("check", bold = true),
                Span(" the "),
                Span("log", italic = true),
                Span(" "),
                Span("old", strike = true),
            ),
            InlineMarkdown.parse("run `npm test` and **check** the *log* ~~old~~"),
        )
    }

    @Test
    fun stylesNest() {
        assertEquals(
            listOf(Span("a ", bold = true), Span("b", bold = true, italic = true), Span(" c", bold = true)),
            InlineMarkdown.parse("**a *b* c**"),
        )
        assertEquals(
            listOf(Span("a ", italic = true), Span("b", bold = true, italic = true), Span(" c", italic = true)),
            InlineMarkdown.parse("*a **b** c*"),
        )
    }

    @Test
    fun linksAndImagesKeepTheLabel() {
        assertEquals("see docs and logo", InlineMarkdown.plain("see [docs](https://example.com/a_b) and ![logo](x.png)"))
        assertEquals(listOf(Span("the ", link = "url"), Span("guide", bold = true, link = "url")), InlineMarkdown.parse("[the **guide**](url)"))
    }

    @Test
    fun linksPreserveTheirTargets() {
        val url = "https://example.com/a_(b)"
        assertEquals(listOf(Span("details", link = url)), InlineMarkdown.parse("[details]($url)"))
        assertEquals(listOf(Span(url, link = url)), InlineMarkdown.parse("<$url>"))
        assertEquals(listOf(Span(url, link = url), Span(".")), InlineMarkdown.parse("$url."))
        assertEquals(listOf(Span(url, code = true)), InlineMarkdown.parse("`$url`"))
    }

    @Test
    fun unmatchedDelimitersStayLiteral() {
        assertEquals("2 * 3 = 6", InlineMarkdown.plain("2 * 3 = 6"))
        assertEquals("snake_case_name", InlineMarkdown.plain("snake_case_name"))
        assertEquals("a ` b", InlineMarkdown.plain("a ` b"))
        assertEquals("[x] and [y]", InlineMarkdown.plain("[x] and [y]"))
        assertEquals("**open", InlineMarkdown.plain("**open"))
        assertEquals("~single~", InlineMarkdown.plain("~single~"))
    }

    @Test
    fun underscoresAndEscapes() {
        assertEquals(listOf(Span("bold", bold = true), Span(" "), Span("it", italic = true)), InlineMarkdown.parse("__bold__ _it_"))
        assertEquals("*not italic*", InlineMarkdown.plain("""\*not italic\*"""))
    }

    @Test
    fun codeSpanContentIsVerbatim() {
        assertEquals(listOf(Span("a*b*c", code = true)), InlineMarkdown.parse("`a*b*c`"))
        assertEquals(listOf(Span("a`b", code = true)), InlineMarkdown.parse("`` a`b ``"))
    }
}
