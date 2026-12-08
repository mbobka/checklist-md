package com.mbobka.checklist.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.mbobka.checklist.ChecklistBundle.message
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.FocusEvent
import java.awt.event.FocusListener
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import kotlin.math.ceil

/**
 * The field for new entries at the bottom of the panel: a few lines tall, so that a long item can be read while it
 * is typed. Enter (or the arrow) submits; an entry is one line of Markdown, so there is no line break to insert.
 * Esc clears the text, and on an empty field falls through to the tool window.
 */
internal class ItemInput(private val onSubmit: () -> Unit) : JPanel(BorderLayout()) {
    val area = JBTextArea()
    private val scroll = JBScrollPane(area)

    var text: String
        get() = area.text
        set(value) {
            area.text = value
        }

    init {
        isOpaque = false
        border = JBUI.Borders.empty(1)

        area.font = JBFont.label()
        area.lineWrap = true
        area.wrapStyleWord = true
        area.isOpaque = false
        area.border = JBUI.Borders.empty(TEXT_PADDING, 10, TEXT_PADDING, 0)

        scroll.border = JBUI.Borders.empty()
        scroll.viewportBorder = null
        scroll.isOpaque = false
        scroll.viewport.isOpaque = false
        scroll.horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER

        val submitButton = JBLabel(AllIcons.Actions.MoveUp)
        submitButton.toolTipText = message("input.add.tooltip")
        submitButton.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        submitButton.border = JBUI.Borders.empty(TEXT_PADDING, 10, 0, 8)
        submitButton.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) = submit()
        })
        val buttonColumn = JPanel(BorderLayout())
        buttonColumn.isOpaque = false
        buttonColumn.add(submitButton, BorderLayout.NORTH)

        add(buttonColumn, BorderLayout.EAST)
        add(scroll, BorderLayout.CENTER)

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
                SwingUtilities.invokeLater { updateHeight() }
            }
        })
        updateHeight()
    }

    fun submit() {
        if (area.text.isNotBlank()) onSubmit()
    }

    override fun doLayout() {
        super.doLayout()
        // The number of wrapped lines depends on the width, which is only known after layout.
        SwingUtilities.invokeLater { updateHeight() }
    }

    /** Shows [MIN_LINES] lines, growing to [MAX_LINES] as the text wraps; beyond that the text scrolls. */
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
            val arc = JBUI.scale(ARC).toFloat()
            val shape = java.awt.geom.RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, arc, arc)
            g2.color = UIUtil.getTextFieldBackground()
            g2.fill(shape)
            g2.color = if (area.hasFocus()) FOCUSED_BORDER else BORDER
            g2.stroke = java.awt.BasicStroke(JBUIScale.scale(1f))
            g2.draw(shape)
        } finally {
            g2.dispose()
        }
    }

    companion object {
        private const val MIN_LINES = 3
        private const val MAX_LINES = 4
        private const val TEXT_PADDING = 6
        private const val ARC = 8

        private val BORDER = JBColor.namedColor("Component.borderColor", JBColor(0xC9CCD6, 0x43454A))
        // The IDE's focus ring: "Component.focusedBorderColor" blends into the background in some themes.
        private val FOCUSED_BORDER: java.awt.Color get() = JBUI.CurrentTheme.Focus.focusColor()
    }
}
