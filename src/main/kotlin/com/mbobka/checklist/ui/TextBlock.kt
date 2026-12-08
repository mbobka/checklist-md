package com.mbobka.checklist.ui

import java.awt.Color
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics2D
import java.awt.font.FontRenderContext
import java.awt.font.LineBreakMeasurer
import java.awt.font.TextAttribute
import java.awt.font.TextLayout
import java.awt.geom.Point2D
import java.text.AttributedString
import kotlin.math.max

/** A piece of a row's text with its look. A run without [color] is drawn in the row's current text color. */
internal data class Run(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val strike: Boolean = false,
    val color: Color? = null,
    val link: String? = null,
)

/**
 * Styled text wrapped to a width, drawn line by line with the font's own line height and baseline, exactly as a
 * text area of the same font draws it: switching a row to an editor must not move the text.
 */
internal class TextBlock(private val runs: List<Run>, val font: Font) {
    private var layouts: List<TextLayout> = emptyList()
    private var ascent = 0

    var lineHeight = 0
        private set

    val plainText: String = runs.joinToString("") { it.text }

    val lineCount: Int get() = max(1, layouts.size)

    val height: Int get() = lineCount * lineHeight

    /** Breaks the text into lines no wider than [width], measured as it will be rendered in [context]. */
    fun layout(width: Int, context: FontRenderContext, metrics: FontMetrics) {
        lineHeight = metrics.height
        ascent = metrics.ascent
        if (plainText.isEmpty()) {
            layouts = emptyList()
            return
        }
        val attributed = AttributedString(plainText)
        var start = 0
        for (run in runs) {
            val end = start + run.text.length
            if (end > start) {
                var runFont = if (run.code) Font(Font.MONOSPACED, Font.PLAIN, font.size) else font
                val style = (if (run.bold) Font.BOLD else 0) or (if (run.italic) Font.ITALIC else 0)
                if (style != 0) runFont = runFont.deriveFont(runFont.style or style)
                attributed.addAttribute(TextAttribute.FONT, runFont, start, end)
                run.color?.let { attributed.addAttribute(TextAttribute.FOREGROUND, it, start, end) }
                if (run.link != null) attributed.addAttribute(TextAttribute.UNDERLINE, TextAttribute.UNDERLINE_ON, start, end)
                if (run.strike) attributed.addAttribute(TextAttribute.STRIKETHROUGH, TextAttribute.STRIKETHROUGH_ON, start, end)
            }
            start = end
        }
        val measurer = LineBreakMeasurer(attributed.iterator, context)
        val result = ArrayList<TextLayout>()
        while (measurer.position < plainText.length) result += measurer.nextLayout(max(1, width).toFloat())
        layouts = result
    }

    fun linkAt(x: Int, y: Int): String? {
        if (x < 0 || y < 0 || lineHeight == 0) return null
        val line = y / lineHeight
        val layout = layouts.getOrNull(line) ?: return null
        if (x >= layout.advance) return null
        var offset = layout.hitTestChar(x.toFloat(), (y % lineHeight - ascent).toFloat()).charIndex
        for (i in 0 until line) offset += layouts[i].characterCount
        for (run in runs) {
            if (offset < run.text.length) return run.link
            offset -= run.text.length
        }
        return null
    }

    /** Draws the lines from ([x], [y]) down; runs without their own colour use [color]. */
    fun paint(g: Graphics2D, x: Int, y: Int, color: Color) {
        g.color = color
        var baseline = y + ascent
        for (layout in layouts) {
            val origin = snapToDevicePixels(g, x.toFloat(), baseline.toFloat())
            layout.draw(g, origin.x, origin.y)
            baseline += lineHeight
        }
    }
}

/**
 * Moves a text origin onto a whole device pixel. With a fractional screen scale (150 %) a repaint of one row is
 * offset by half a device pixel from a repaint of the whole view; every glyph then rounds to the pixel grid
 * differently, and the same text shows different letter spacing on hover. Snapped, it is drawn identically.
 */
internal fun snapToDevicePixels(g: Graphics2D, x: Float, y: Float): Point2D.Float {
    val t = g.transform
    if (t.shearX != 0.0 || t.shearY != 0.0 || t.scaleX == 0.0 || t.scaleY == 0.0) return Point2D.Float(x, y)
    val deviceX = Math.round(t.scaleX * x + t.translateX)
    val deviceY = Math.round(t.scaleY * y + t.translateY)
    return Point2D.Float(((deviceX - t.translateX) / t.scaleX).toFloat(), ((deviceY - t.translateY) / t.scaleY).toFloat())
}

/** [Graphics2D.drawString] with the origin snapped to a whole device pixel, see [snapToDevicePixels]. */
internal fun Graphics2D.drawSnapped(text: String, x: Int, y: Int) {
    val origin = snapToDevicePixels(this, x.toFloat(), y.toFloat())
    drawString(text, origin.x, origin.y)
}
