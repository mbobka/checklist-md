package com.mbobka.checklist.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.TextComponentEmptyText
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.mbobka.checklist.ChecklistBundle.message
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.FocusEvent
import java.awt.event.FocusListener
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.util.function.Predicate
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.text.JTextComponent
import kotlin.math.ceil

/**
 * The field for new entries at the bottom of the panel, framed like a chat input: the text on top, a few lines tall
 * so that a long item can be read while it is typed, and the submit arrow in the bottom right corner, lit up once
 * there is something to add. Enter (or the arrow) submits; an entry is one line of Markdown, so there is no line
 * break to insert. Esc clears the text, and on an empty field falls through to the tool window.
 */
internal class ItemInput(private val onSubmit: () -> Unit) : JPanel(BorderLayout()) {
    val area = JBTextArea()
    private val scroll = JBScrollPane(area)
    internal val submitButton = SubmitButton()

    var text: String
        get() = area.text
        set(value) {
            area.text = value
        }

    /** There is something to add: the arrow is lit and clickable. */
    val canSubmit: Boolean get() = area.text.isNotBlank()

    init {
        isOpaque = false
        // Room for the focus ring, which is drawn inside the component's bounds.
        border = JBUI.Borders.empty(FOCUS_WIDTH)

        area.font = JBFont.label()
        area.lineWrap = true
        area.wrapStyleWord = true
        area.isOpaque = false
        area.border = JBUI.Borders.empty(TEXT_PADDING, TEXT_LEFT, 0, TEXT_LEFT)
        // The prompt stays while the field has the caret, until something is typed.
        area.putClientProperty(TextComponentEmptyText.STATUS_VISIBLE_FUNCTION, Predicate<JTextComponent> { it.text.isEmpty() })

        scroll.border = JBUI.Borders.empty()
        scroll.viewportBorder = null
        scroll.isOpaque = false
        scroll.viewport.isOpaque = false
        scroll.horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER

        val buttonRow = JPanel(BorderLayout())
        buttonRow.isOpaque = false
        buttonRow.border = JBUI.Borders.empty(BUTTON_GAP, 0, BUTTON_MARGIN, BUTTON_MARGIN)
        buttonRow.add(submitButton, BorderLayout.EAST)

        add(scroll, BorderLayout.CENTER)
        add(buttonRow, BorderLayout.SOUTH)

        // A click anywhere in the frame puts the caret into the text, as in a single text field.
        val focusText = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                area.requestFocusInWindow()
            }
        }
        addMouseListener(focusText)
        buttonRow.addMouseListener(focusText)

        object : DumbAwareAction() {
            override fun actionPerformed(e: AnActionEvent) = submit()
        }.registerCustomShortcutSet(CustomShortcutSet.fromString("ENTER"), area)
        object : DumbAwareAction() {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT

            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = area.text.isNotEmpty()
            }

            override fun actionPerformed(e: AnActionEvent) {
                area.text = ""
            }
        }.registerCustomShortcutSet(CommonShortcuts.ESCAPE, area)

        area.addFocusListener(object : FocusListener {
            override fun focusGained(e: FocusEvent) = repaint()

            override fun focusLost(e: FocusEvent) = repaint()
        })
        area.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                submitButton.update()
                SwingUtilities.invokeLater { updateHeight() }
            }
        })
        submitButton.update()
        updateHeight()
    }

    fun submit() {
        if (canSubmit) onSubmit()
    }

    override fun doLayout() {
        super.doLayout()
        // The number of wrapped lines depends on the width, which is only known after layout.
        SwingUtilities.invokeLater { updateHeight() }
    }

    /** Shows [MIN_LINES] lines of text, growing to [MAX_LINES] as the text wraps; beyond that the text scrolls. */
    private fun updateHeight() {
        val lineHeight = area.getFontMetrics(area.font).height
        val insets = area.insets
        val content = area.preferredSize.height - insets.top - insets.bottom
        val lines = ceil(content.toDouble() / lineHeight).toInt().coerceIn(MIN_LINES, MAX_LINES)
        val height = lines * lineHeight + insets.top + insets.bottom
        if (scroll.preferredSize.height != height) {
            scroll.preferredSize = Dimension(0, height)
            revalidate()
        }
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            val focused = area.hasFocus()
            // The focus ring is twice as thick as the resting border, as around the IDE's own text fields.
            val stroke = JBUIScale.scale(if (focused) FOCUS_WIDTH.toFloat() else 1f)
            val arc = JBUIScale.scale(ARC.toFloat())
            val outer = RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), arc, arc)
            g2.color = UIUtil.getTextFieldBackground()
            g2.fill(outer)
            val inset = stroke / 2
            g2.color = if (focused) FOCUSED_BORDER else BORDER
            g2.stroke = BasicStroke(stroke)
            g2.draw(RoundRectangle2D.Float(inset, inset, width - stroke, height - stroke, arc - inset, arc - inset))
        } finally {
            g2.dispose()
        }
    }

    /** The submit arrow: a rounded square, filled with the accent colour once there is something to add. */
    internal inner class SubmitButton : JComponent() {
        init {
            toolTipText = message("input.add.tooltip")
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (SwingUtilities.isLeftMouseButton(e)) submit()
                }
            })
        }

        /** Follows the text: lit and with a hand cursor only when [canSubmit]. */
        fun update() {
            cursor = if (canSubmit) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else Cursor.getDefaultCursor()
            repaint()
        }

        override fun getPreferredSize(): Dimension = Dimension(JBUI.scale(BUTTON_SIZE), JBUI.scale(BUTTON_SIZE))

        override fun getMinimumSize(): Dimension = preferredSize

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
                val lit = canSubmit
                val arc = JBUIScale.scale(BUTTON_ARC.toFloat())
                g2.color = if (lit) PRIMARY_BACKGROUND else IDLE_BACKGROUND
                g2.fill(RoundRectangle2D.Float(0f, 0f, width.toFloat(), height.toFloat(), arc, arc))

                // An arrow pointing up: a shaft with a chevron on top.
                val centerX = width / 2f
                val top = height * 0.28f
                val bottom = height * 0.72f
                val wing = width * 0.2f
                val arrow = Path2D.Float()
                arrow.moveTo(centerX, bottom)
                arrow.lineTo(centerX, top)
                arrow.moveTo(centerX - wing, top + wing)
                arrow.lineTo(centerX, top)
                arrow.lineTo(centerX + wing, top + wing)
                g2.color = if (lit) PRIMARY_FOREGROUND else IDLE_FOREGROUND
                g2.stroke = BasicStroke(JBUIScale.scale(1.6f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.draw(arrow)
            } finally {
                g2.dispose()
            }
        }
    }

    companion object {
        private const val MIN_LINES = 2
        private const val MAX_LINES = 4
        private const val TEXT_PADDING = 8
        private const val TEXT_LEFT = 10
        private const val ARC = 12
        private const val FOCUS_WIDTH = 2
        private const val BUTTON_SIZE = 26
        private const val BUTTON_ARC = 8
        private const val BUTTON_GAP = 2
        private const val BUTTON_MARGIN = 6

        private val BORDER = JBColor.namedColor("Component.borderColor", JBColor(0xC9CCD6, 0x43454A))
        // The IDE's focus ring: "Component.focusedBorderColor" blends into the background in some themes.
        private val FOCUSED_BORDER: Color get() = JBUI.CurrentTheme.Focus.focusColor()
        private val PRIMARY_BACKGROUND = JBColor.namedColor("Button.default.startBackground", JBColor(0x3574F0, 0x3574F0))
        private val PRIMARY_FOREGROUND = JBColor.namedColor("Button.default.foreground", JBColor(0xFFFFFF, 0xFFFFFF))
        private val IDLE_BACKGROUND = JBColor(0xEBECF0, 0x2B2D30)
        private val IDLE_FOREGROUND = JBColor(0xA8ADBD, 0x6F737A)
    }
}
