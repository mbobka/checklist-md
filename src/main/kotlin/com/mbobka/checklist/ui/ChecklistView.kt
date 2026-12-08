package com.mbobka.checklist.ui

import com.intellij.ide.BrowserUtil
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.intellij.util.ui.StatusText
import com.intellij.util.ui.UIUtil
import com.mbobka.checklist.ChecklistBundle.message
import com.mbobka.checklist.model.InlineMarkdown
import com.mbobka.checklist.model.Item
import com.mbobka.checklist.model.Section
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.font.FontRenderContext
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.AbstractAction
import javax.swing.JComponent
import javax.swing.JViewport
import javax.swing.KeyStroke
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import kotlin.math.max

/**
 * The checklist itself: cards of rows, painted by hand so that every size matches the design. Long text wraps to
 * the width; items show a Done / Undo button on hover; double click renames an item or a heading in place.
 * The view only reports what the user did through the `on…` callbacks; the panel changes the file and hands
 * back new rows with [setRows].
 */
internal class ChecklistView : JComponent(), Scrollable {
    var rows: List<Row> = emptyList()
        private set
    private var boxes: List<Rectangle> = emptyList()
    private var blocks: List<TextBlock?> = emptyList()
    private var cardRects: List<Rectangle> = emptyList()
    private var totalHeight = 0
    private var layoutWidth = -1
    private var layoutContext: FontRenderContext? = null
    private var paintContext: FontRenderContext? = null

    var selectedIndex = -1
        private set
    var hoveredIndex = -1
        private set

    var onToggle: (Row) -> Unit = {}
    var onToggleFold: (Row.Fold) -> Unit = {}
    var onToggleCard: (Row.CardHeader) -> Unit = {}
    var onRename: (Item, String) -> Unit = { _, _ -> }
    var onRenameSection: (Section, String) -> Unit = { _, _ -> }
    var onInsert: (Item, Boolean, String) -> Unit = { _, _, _ -> }
    var onInsertIntoSection: (Section, String) -> Unit = { _, _ -> }
    var onInsertSection: (Section?, String) -> Unit = { _, _ -> }
    var onSelectionChanged: () -> Unit = {}

    val emptyText: StatusText = object : StatusText(this) {
        override fun isStatusVisible(): Boolean = rows.isEmpty()
    }

    /** The text area of an in-place rename or insertion, shown over the row being edited. */
    internal val editorArea = JBTextArea()
    private var editing: Editing? = null
    private var editingIndex = -1

    private sealed interface Editing
    private class RenamingItem(val item: Item) : Editing
    private class RenamingSection(val section: Section) : Editing
    private class InsertingItem(val anchor: Item, val nested: Boolean) : Editing
    private class InsertingIntoSection(val section: Section) : Editing
    private class InsertingSection(val after: Section?) : Editing

    init {
        isFocusable = true
        isOpaque = true
        layout = null
        background = BACKGROUND

        editorArea.lineWrap = true
        editorArea.wrapStyleWord = true
        editorArea.isOpaque = false
        editorArea.border = JBUI.Borders.empty()
        editorArea.margin = JBUI.emptyInsets()
        object : DumbAwareAction() {
            override fun actionPerformed(e: AnActionEvent) = commitEdit()
        }.registerCustomShortcutSet(CustomShortcutSet.fromString("ENTER"), editorArea)
        object : DumbAwareAction() {
            override fun actionPerformed(e: AnActionEvent) = cancelEdit()
        }.registerCustomShortcutSet(CommonShortcuts.ESCAPE, editorArea)
        // Leaving the field confirms, as clicking elsewhere does in most editors.
        editorArea.addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent) {
                if (!e.isTemporary) commitEdit()
            }
        })
        // The row grows as the text wraps onto more lines.
        editorArea.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                SwingUtilities.invokeLater {
                    if (editing != null) relayout()
                }
            }
        })

        val mouse = Mouse()
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
        addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) = repaint()

            override fun focusLost(e: FocusEvent) = repaint()
        })
        installKeys()
    }

    override fun updateUI() {
        super.updateUI()
        background = BACKGROUND
        layoutContext = null
        paintContext = null
    }

    // ---- content ----

    /** Replaces the rows; keeps the selection on the row with the same key. */
    fun setRows(newRows: List<Row>) {
        if (editing != null) stopEditing()
        val key = rows.getOrNull(selectedIndex)?.key
        rows = newRows
        selectedIndex = if (key == null) -1 else newRows.indexOfFirst { it.key == key }
        hoveredIndex = -1
        relayout()
    }

    /** Selects the row of [line] of the file, or the first item after it. */
    fun selectLine(line: Int) {
        val exact = rows.indexOfFirst { it.line == line }
        if (exact >= 0) return select(exact)
        val items = rows.withIndex().filter { it.value is Row.ItemRow }
        val target = items.firstOrNull { it.value.line >= line } ?: items.lastOrNull() ?: return
        select(target.index)
    }

    fun select(index: Int) {
        if (index !in rows.indices) return
        selectedIndex = index
        boxes.getOrNull(index)?.let { scrollRectToVisible(Rectangle(it)) }
        repaint()
        onSelectionChanged()
    }

    fun clearSelection() {
        if (selectedIndex < 0) return
        selectedIndex = -1
        repaint()
        onSelectionChanged()
    }

    val selectedRow: Row? get() = rows.getOrNull(selectedIndex)

    internal fun rowBounds(index: Int): Rectangle = Rectangle(boxes[index])

    /** The Done / Undo button of the item on row [index], in view coordinates; null if the row has none. */
    internal fun pillBounds(index: Int): Rectangle? {
        val checked = rows.getOrNull(index)?.checked ?: return null
        if (index == editingIndex) return null
        val box = boxes.getOrNull(index) ?: return null
        val metrics = metrics()
        val size = pillSize(checked)
        return Rectangle(
            box.x + box.width - JBUI.scale(RIGHT_PADDING) - size.width,
            box.y + metrics.padY + (metrics.line - size.height) / 2,
            size.width,
            size.height,
        )
    }

    /** What the button on row [index] says while it is shown (under the mouse), or null. */
    internal fun pillText(index: Int): String? {
        val checked = rows.getOrNull(index)?.checked ?: return null
        return if (index == hoveredIndex && index != editingIndex) pillLabel(checked) else null
    }

    // ---- editing ----

    val isEditing: Boolean get() = editing != null

    /** Renames the item or heading on row [index] in place. */
    fun startRename(index: Int) {
        val row = rows.getOrNull(index) ?: return
        val edit = when (row) {
            is Row.ItemRow -> RenamingItem(row.item)
            is Row.CardHeader -> RenamingSection(row.section)
            is Row.SubHeader -> RenamingSection(row.section)
            else -> return
        }
        if (editing != null) commitEdit()
        val target = rows.indexOf(row).takeIf { it >= 0 } ?: return
        selectedIndex = target
        val text = when (edit) {
            is RenamingItem -> edit.item.text
            is RenamingSection -> edit.section.title
            else -> ""
        }
        beginEdit(edit, target, text)
    }

    /** Opens an empty row for a new item after the item on row [index] (and its nested items), or nested in it. */
    fun startInsert(index: Int, nested: Boolean) {
        val anchor = rows.getOrNull(index) as? Row.ItemRow ?: return
        if (editing != null) commitEdit()
        val start = rows.indexOf(anchor).takeIf { it >= 0 } ?: return
        var at = start + 1
        while (at < rows.size && (rows[at] as? Row.ItemRow)?.let { it.card == anchor.card && it.depth > anchor.depth } == true) at++
        val row = Row.NewItem("${anchor.key}/new", anchor.card, anchor.section, anchor.depth + if (nested) 1 else 0)
        rows = rows.toMutableList().apply { add(at, row) }
        selectedIndex = at
        beginEdit(InsertingItem(anchor.item, nested), at, "")
    }

    /** Opens an empty row for a new item in the section of the heading on row [index], after the section's own items. */
    fun startInsertIntoSection(index: Int) {
        val header = rows.getOrNull(index) ?: return
        val section = when (header) {
            is Row.CardHeader -> header.section
            is Row.SubHeader -> header.section
            else -> return
        }
        if (editing != null) commitEdit()
        val start = rows.indexOf(header).takeIf { it >= 0 } ?: return
        var at = start + 1
        while (at < rows.size && (rows[at] as? Row.ItemRow)?.let { it.card == header.card && it.section == section } == true) at++
        val row = Row.NewItem("${header.key}/new", header.card, section, depth = 0)
        rows = rows.toMutableList().apply { add(at, row) }
        selectedIndex = at
        beginEdit(InsertingIntoSection(section), at, "")
    }

    /** Opens a new card for a section after the card of the selected row, or at the end when nothing is selected. */
    fun startInsertSection() {
        if (editing != null) commitEdit()
        val current = selectedRow
        val at: Int
        val card: Int
        if (current == null) {
            at = rows.size
            card = (rows.lastOrNull()?.card ?: -1) + 1
        } else {
            at = rows.indexOfLast { it.card == current.card } + 1
            card = current.card + 1
        }
        val row = Row.NewSection("new-section", card, current?.section)
        rows = rows.take(at) + row + rows.drop(at).map { it.withCard(it.card + 1) }
        selectedIndex = at
        beginEdit(InsertingSection(current?.section), at, "")
    }

    private fun beginEdit(edit: Editing, index: Int, text: String) {
        editing = edit
        editingIndex = index
        editorArea.font = fontFor(rows[index])
        editorArea.foreground = UIUtil.getLabelForeground()
        editorArea.text = text
        add(editorArea)
        relayout()
        boxes.getOrNull(index)?.let { scrollRectToVisible(Rectangle(it)) }
        editorArea.requestFocusInWindow()
        editorArea.caretPosition = editorArea.text.length
    }

    /** Applies the text being edited, as Enter does. */
    fun commitEdit() {
        val current = editing ?: return
        val text = editorArea.text
        stopEditing()
        when (current) {
            is RenamingItem -> onRename(current.item, text)
            is RenamingSection -> onRenameSection(current.section, text)
            is InsertingItem -> if (text.isNotBlank()) onInsert(current.anchor, current.nested, text)
            is InsertingIntoSection -> if (text.isNotBlank()) onInsertIntoSection(current.section, text)
            is InsertingSection -> if (text.isNotBlank()) onInsertSection(current.after, text)
        }
    }

    fun cancelEdit() {
        if (editing != null) stopEditing()
    }

    private fun stopEditing() {
        val hadFocus = editorArea.hasFocus()
        editing = null
        editingIndex = -1
        remove(editorArea)
        val placeholder = rows.indexOfFirst { it is Row.NewItem || it is Row.NewSection }
        if (placeholder >= 0) {
            rows = rows.filterIndexed { i, _ -> i != placeholder }
            if (selectedIndex >= placeholder) selectedIndex = (placeholder - 1).coerceAtLeast(if (rows.isEmpty()) -1 else 0)
        }
        relayout()
        if (hadFocus) requestFocusInWindow()
    }

    // ---- layout ----

    private class Metrics(val line: Int, val padY: Int)

    /** Line height of item text, and the padding that makes a one-line row as tall as the design's 32 px. */
    private fun metrics(): Metrics {
        val line = getFontMetrics(itemFont()).height
        return Metrics(line, JBUI.scale(ITEM_PADDING) + max(0, JBUI.scale(DESIGN_LINE_HEIGHT) - line) / 2)
    }

    private fun relayout() {
        computeLayout(currentWidth())
        revalidate()
        repaint()
    }

    private fun currentWidth(): Int =
        width.takeIf { it > 0 } ?: (parent as? JViewport)?.width?.takeIf { it > 0 } ?: JBUI.scale(DEFAULT_WIDTH)

    private fun computeLayout(width: Int) {
        val context = paintContext ?: renderContext()
        val metrics = metrics()
        val cardX = JBUI.scale(SIDE_PADDING)
        val cardWidth = max(JBUI.scale(MIN_WIDTH), width - 2 * cardX)
        val inset = JBUI.scale(CARD_INSET)
        val innerX = cardX + inset
        val innerWidth = cardWidth - 2 * inset

        val boxes = ArrayList<Rectangle>(rows.size)
        val blocks = ArrayList<TextBlock?>(rows.size)
        val cards = ArrayList<Rectangle>()
        var y = JBUI.scale(TOP_PADDING)
        var card = Int.MIN_VALUE
        var cardTop = 0
        for ((index, row) in rows.withIndex()) {
            if (row.card != card) {
                if (card != Int.MIN_VALUE) {
                    y += JBUI.scale(CARD_PADDING_BOTTOM)
                    cards += Rectangle(cardX, cardTop, cardWidth, y - cardTop)
                    y += JBUI.scale(CARD_GAP)
                }
                card = row.card
                cardTop = y
                y += JBUI.scale(CARD_PADDING_TOP)
            }
            val textWidth = textWidth(row, innerWidth)
            val block = blockFor(row)
            block?.layout(textWidth, context, getFontMetrics(block.font))
            val content = if (index == editingIndex) editorContentHeight(row, textWidth) else block?.height ?: 0
            val height = when (row) {
                is Row.CardHeader, is Row.NewSection -> max(JBUI.scale(HEADER_HEIGHT), content + 2 * JBUI.scale(HEADER_PADDING))
                is Row.SubHeader -> content + JBUI.scale(SUB_PADDING_TOP + SUB_PADDING_BOTTOM)
                is Row.ItemRow, is Row.NewItem -> content + 2 * metrics.padY
                is Row.Fold -> JBUI.scale(FOLD_HEIGHT)
            }
            boxes += Rectangle(innerX, y, innerWidth, height)
            blocks += block
            y += height
        }
        if (card != Int.MIN_VALUE) {
            y += JBUI.scale(CARD_PADDING_BOTTOM)
            cards += Rectangle(cardX, cardTop, cardWidth, y - cardTop)
        }
        this.boxes = boxes
        this.blocks = blocks
        this.cardRects = cards
        totalHeight = y + JBUI.scale(BOTTOM_PADDING)
        layoutWidth = width
        layoutContext = context
        placeEditor()
    }

    /** Height of the text in the editor, wrapped to [textWidth]: lines of the same height as the row's text. */
    private fun editorContentHeight(row: Row, textWidth: Int): Int {
        val font = fontFor(row)
        editorArea.font = font
        editorArea.setSize(textWidth, Short.MAX_VALUE.toInt())
        return max(editorArea.preferredSize.height, getFontMetrics(font).height)
    }

    /** Where the text of [row] starts vertically within its box of [boxHeight], for text [contentHeight] tall. */
    private fun textTop(row: Row, boxHeight: Int, contentHeight: Int): Int = when (row) {
        is Row.CardHeader, is Row.NewSection -> (boxHeight - contentHeight) / 2
        is Row.SubHeader -> JBUI.scale(SUB_PADDING_TOP)
        else -> metrics().padY
    }

    private fun placeEditor() {
        val index = editingIndex
        if (index < 0 || index >= boxes.size) return
        val box = boxes[index]
        val row = rows[index]
        val width = textWidth(row, box.width)
        val content = editorContentHeight(row, width)
        editorArea.setBounds(box.x + textLeft(row), box.y + textTop(row, box.height, content), width, content)
    }

    override fun doLayout() = placeEditor()

    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        super.setBounds(x, y, width, height)
        if (width != layoutWidth) {
            computeLayout(width)
            revalidate()
        }
    }

    override fun getPreferredSize(): Dimension {
        val width = currentWidth()
        if (width != layoutWidth) computeLayout(width)
        return Dimension(width, totalHeight)
    }

    private fun textLeft(row: Row): Int = when (row) {
        is Row.CardHeader, is Row.NewSection -> JBUI.scale(HEADER_TEXT_LEFT)
        is Row.SubHeader -> JBUI.scale(TEXT_LEFT + INDENT * row.depth)
        is Row.ItemRow -> JBUI.scale(TEXT_LEFT + INDENT * row.depth)
        is Row.NewItem -> JBUI.scale(TEXT_LEFT + INDENT * row.depth)
        is Row.Fold -> JBUI.scale(FOLD_TEXT_LEFT)
    }

    private fun textWidth(row: Row, innerWidth: Int): Int {
        val right = JBUI.scale(RIGHT_PADDING)
        val width = when (row) {
            is Row.CardHeader -> innerWidth - textLeft(row) - right - headerTailWidth(row)
            is Row.SubHeader -> innerWidth - textLeft(row) - right - (if (row.checked != null) pillReserve() else 0)
            is Row.NewSection -> innerWidth - textLeft(row) - right
            is Row.ItemRow, is Row.NewItem -> innerWidth - textLeft(row) - right - pillReserve()
            is Row.Fold -> innerWidth - textLeft(row) - right
        }
        return width.coerceAtLeast(JBUI.scale(MIN_TEXT_WIDTH))
    }

    /** Room on the right of a card header: the progress bar and the count, when there is something to count. */
    private fun headerTailWidth(row: Row.CardHeader): Int =
        if (row.checked != null) pillReserve() else JBUI.scale(BAR_GAP + BAR_WIDTH + BAR_GAP) + getFontMetrics(itemFont()).stringWidth(countText(row))

    private fun countText(row: Row.CardHeader) = "${row.done}/${row.total}"

    private fun fontFor(row: Row): Font = when (row) {
        is Row.CardHeader, is Row.SubHeader, is Row.NewSection -> boldFont()
        else -> itemFont()
    }

    private fun blockFor(row: Row): TextBlock? = when (row) {
        is Row.CardHeader -> TextBlock(markdownRuns(row.section.title, row.checked == true), boldFont())
        is Row.SubHeader -> TextBlock(
            buildList {
                addAll(markdownRuns(row.section.title, row.checked == true))
                if (row.checked == null && row.total > 0) add(Run("   ${row.done}/${row.total}", color = SECONDARY))
            },
            boldFont(),
        )
        is Row.ItemRow -> TextBlock(markdownRuns(row.item.text, row.item.checked), itemFont())
        else -> null
    }

    private fun markdownRuns(text: String, checked: Boolean): List<Run> = InlineMarkdown.parse(text).map { span ->
        Run(
            span.text,
            bold = span.bold,
            italic = span.italic,
            code = span.code,
            strike = span.strike || checked,
            link = span.link,
            color = when {
                checked -> SECONDARY
                span.link != null -> JBUI.CurrentTheme.Link.Foreground.ENABLED
                span.code -> CODE_COLOR
                else -> null
            },
        )
    }

    /** How text will be rendered on screen: the screen's scale and the IDE's antialiasing. */
    private fun renderContext(): FontRenderContext {
        val g = graphics as? Graphics2D ?: return getFontMetrics(itemFont()).fontRenderContext
        return try {
            UISettings.setupAntialiasing(g)
            g.fontRenderContext
        } finally {
            g.dispose()
        }
    }

    // ---- painting ----

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            UISettings.setupAntialiasing(g2)
            // Text must be laid out for the context it is drawn in, or glyphs land in the wrong places. Only a paint
            // of the whole visible area counts: repainting one row (hover) can come with a slightly different
            // context, and following it would make the text of every row shift back and forth.
            val clip = g2.clipBounds
            val wholeView = clip == null || clip.contains(visibleRect)
            if (wholeView && g2.fontRenderContext != layoutContext) {
                paintContext = g2.fontRenderContext
                val before = totalHeight
                computeLayout(width)
                if (totalHeight != before) revalidate()
            }
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            g2.color = background
            g2.fillRect(0, 0, width, height)
            val arc = JBUI.scale(CARD_ARC)
            g2.color = CARD_BACKGROUND
            for (card in cardRects) g2.fillRoundRect(card.x, card.y, card.width, card.height, arc, arc)
            for (index in rows.indices) paintRow(g2, index)
        } finally {
            g2.dispose()
        }
        emptyText.paint(this, g)
    }

    private fun paintRow(g: Graphics2D, index: Int) {
        val row = rows[index]
        val box = boxes.getOrNull(index) ?: return
        if (index == editingIndex) {
            paintEditorBox(g, box)
            return
        }
        val focused = hasFocus() || editorArea.hasFocus()
        val fill = when (index) {
            selectedIndex -> JBUI.CurrentTheme.List.Selection.background(focused)
            hoveredIndex -> JBUI.CurrentTheme.List.Hover.background(focused)
            else -> null
        }
        if (fill != null) {
            val arc = JBUI.scale(ROW_ARC)
            g.color = fill
            g.fillRoundRect(box.x, box.y, box.width, box.height, arc, arc)
        }
        val foreground = if (index == selectedIndex) JBUI.CurrentTheme.List.Selection.foreground(focused) else UIUtil.getLabelForeground()
        val block = blocks.getOrNull(index)
        when (row) {
            is Row.CardHeader -> {
                val centerY = box.y + box.height / 2
                if (hasChevron(row)) paintChevron(g, box.x + JBUI.scale(13), centerY, expanded = !row.collapsed)
                block!!.paint(g, box.x + textLeft(row), box.y + textTop(row, box.height, block.height), foreground)
                if (row.checked == null && row.total > 0) paintProgress(g, box, row, centerY)
            }

            is Row.SubHeader, is Row.ItemRow ->
                block!!.paint(g, box.x + textLeft(row), box.y + textTop(row, box.height, block.height), foreground)

            is Row.Fold -> {
                val centerY = box.y + box.height / 2
                paintCheck(g, box.x + JBUI.scale(TEXT_LEFT + 6), centerY)
                val font = itemFont()
                val fm = g.getFontMetrics(font)
                g.font = font
                g.color = SECONDARY
                g.drawSnapped(message("fold.completed", row.count), box.x + textLeft(row), centerY - fm.height / 2 + fm.ascent)
                paintChevron(g, box.x + box.width - JBUI.scale(RIGHT_PADDING + 6), centerY, expanded = row.expanded)
            }

            is Row.NewItem, is Row.NewSection -> paintEditorBox(g, box)
        }
        if (index == hoveredIndex) row.checked?.let { paintPill(g, index, it) }
    }

    private fun paintProgress(g: Graphics2D, box: Rectangle, row: Row.CardHeader, centerY: Int) {
        val count = countText(row)
        val font = itemFont()
        val fm = g.getFontMetrics(font)
        val right = box.x + box.width - JBUI.scale(RIGHT_PADDING)
        g.font = font
        g.color = SECONDARY
        g.drawSnapped(count, right - fm.stringWidth(count), centerY - fm.height / 2 + fm.ascent)
        val barWidth = JBUI.scale(BAR_WIDTH)
        val barHeight = JBUI.scale(BAR_HEIGHT)
        val barX = right - fm.stringWidth(count) - JBUI.scale(BAR_GAP) - barWidth
        val barY = centerY - barHeight / 2
        g.color = TRACK_COLOR
        g.fillRoundRect(barX, barY, barWidth, barHeight, barHeight, barHeight)
        if (row.done > 0) {
            g.color = if (row.done == row.total) DONE_COLOR else PROGRESS_COLOR
            g.fillRoundRect(barX, barY, max(barHeight, barWidth * row.done / row.total), barHeight, barHeight, barHeight)
        }
    }

    private fun paintEditorBox(g: Graphics2D, box: Rectangle) {
        val inset = JBUIScale.scale(1f)
        val arc = JBUIScale.scale(ROW_ARC.toFloat())
        val shape = RoundRectangle2D.Float(box.x + inset, box.y + inset, box.width - 2 * inset, box.height - 2 * inset, arc, arc)
        g.color = EDITOR_BACKGROUND
        g.fill(shape)
        g.color = FOCUS_COLOR
        g.stroke = BasicStroke(JBUIScale.scale(1f))
        g.draw(shape)
    }

    private fun paintPill(g: Graphics2D, index: Int, done: Boolean) {
        val bounds = pillBounds(index) ?: return
        val arc = JBUI.scale(PILL_ARC)
        if (!done) {
            g.color = PRIMARY_BACKGROUND
            g.fillRoundRect(bounds.x, bounds.y, bounds.width, bounds.height, arc, arc)
            g.color = PRIMARY_FOREGROUND
        } else {
            g.color = OUTLINE_COLOR
            g.stroke = BasicStroke(JBUIScale.scale(1f))
            g.drawRoundRect(bounds.x, bounds.y, bounds.width - 1, bounds.height - 1, arc, arc)
            g.color = UIUtil.getLabelForeground()
        }
        val text = pillLabel(done)
        val font = pillFont()
        val fm = g.getFontMetrics(font)
        g.font = font
        g.drawSnapped(text, bounds.x + (bounds.width - fm.stringWidth(text)) / 2, bounds.y + (bounds.height - fm.height) / 2 + fm.ascent)
    }

    private fun paintChevron(g: Graphics2D, centerX: Int, centerY: Int, expanded: Boolean) {
        val s = JBUIScale.scale(3.5f)
        val path = Path2D.Float()
        if (expanded) {
            path.moveTo(centerX - s, centerY - s / 2)
            path.lineTo(centerX.toFloat(), centerY + s / 2)
            path.lineTo(centerX + s, centerY - s / 2)
        } else {
            path.moveTo(centerX - s / 2, centerY - s)
            path.lineTo(centerX + s / 2, centerY.toFloat())
            path.lineTo(centerX - s / 2, centerY + s)
        }
        g.color = ICON_COLOR
        g.stroke = BasicStroke(JBUIScale.scale(1.4f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(path)
    }

    private fun paintCheck(g: Graphics2D, centerX: Int, centerY: Int) {
        val r = JBUIScale.scale(6.2f)
        g.color = DONE_COLOR
        g.stroke = BasicStroke(JBUIScale.scale(1.4f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(Ellipse2D.Float(centerX - r, centerY - r, 2 * r, 2 * r))
        val s = JBUIScale.scale(1f)
        val path = Path2D.Float()
        path.moveTo(centerX - 2.6f * s, centerY + 0.2f * s)
        path.lineTo(centerX - 0.8f * s, centerY + 2f * s)
        path.lineTo(centerX + 2.7f * s, centerY - 1.7f * s)
        g.draw(path)
    }

    // ---- input ----

    private fun rowAt(y: Int): Int = boxes.indexOfFirst { y >= it.y && y < it.y + it.height }

    private fun setHovered(index: Int) {
        if (index == hoveredIndex) return
        val previous = hoveredIndex
        hoveredIndex = index
        for (i in intArrayOf(previous, index)) boxes.getOrNull(i)?.let { repaint(it) }
    }

    /** Only a card with something in it can be collapsed; an empty one shows no chevron. */
    private fun hasChevron(row: Row?): Boolean = row is Row.CardHeader && row.section.children.isNotEmpty()

    private fun onChevron(index: Int, x: Int): Boolean =
        hasChevron(rows.getOrNull(index)) && x < boxes[index].x + textLeft(rows[index])

    private fun webLinkAt(index: Int, point: Point): String? {
        val block = blocks.getOrNull(index) ?: return null
        val row = rows[index]
        val box = boxes[index]
        return block.linkAt(point.x - box.x - textLeft(row), point.y - box.y - textTop(row, box.height, block.height))
            ?.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
    }

    private fun isClickable(point: Point): Boolean {
        val index = rowAt(point.y)
        if (index < 0) return false
        if (pillBounds(index)?.contains(point) == true || webLinkAt(index, point) != null) return true
        return when (rows[index]) {
            is Row.Fold -> true
            is Row.CardHeader -> onChevron(index, point.x)
            else -> false
        }
    }

    private inner class Mouse : MouseAdapter() {
        override fun mouseMoved(e: MouseEvent) {
            setHovered(rowAt(e.y))
            cursor = if (isClickable(e.point)) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else Cursor.getDefaultCursor()
        }

        override fun mouseExited(e: MouseEvent) {
            setHovered(-1)
            cursor = Cursor.getDefaultCursor()
        }

        override fun mousePressed(e: MouseEvent) {
            val index = rowAt(e.y)
            if (index == editingIndex && index >= 0) return
            // Taking the focus also confirms an edit in progress (the field loses focus).
            requestFocusInWindow()
            if (index >= 0) select(index) else if (!e.isPopupTrigger) clearSelection()
        }

        override fun mouseClicked(e: MouseEvent) {
            if (!SwingUtilities.isLeftMouseButton(e)) return
            val index = rowAt(e.y)
            if (index < 0 || index == editingIndex) return
            val row = rows[index]
            if (pillBounds(index)?.contains(e.point) == true) {
                if (e.clickCount == 1) onToggle(row)
                return
            }
            webLinkAt(index, e.point)?.let { url ->
                if (e.clickCount == 1) BrowserUtil.browse(url)
                return
            }
            when (row) {
                is Row.Fold -> if (e.clickCount == 1) onToggleFold(row)
                is Row.CardHeader ->
                    if (onChevron(index, e.x)) {
                        if (e.clickCount == 1) onToggleCard(row)
                    } else if (e.clickCount == 2) {
                        startRename(index)
                    }
                is Row.SubHeader, is Row.ItemRow -> if (e.clickCount == 2) startRename(index)
                else -> Unit
            }
        }
    }

    private fun installKeys() {
        fun bind(key: String, action: () -> Unit) {
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(key), key)
            actionMap.put(key, object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent) = action()
            })
        }
        bind("SPACE") { selectedRow?.takeIf { it.checked != null }?.let(onToggle) }
        bind("UP") { moveSelection(-1) }
        bind("DOWN") { moveSelection(1) }
        bind("HOME") { select(0) }
        bind("END") { select(rows.lastIndex) }
        bind("ENTER") { activateSelected() }
        bind("LEFT") { (selectedRow as? Row.CardHeader)?.takeIf { hasChevron(it) && !it.collapsed }?.let(onToggleCard) }
        bind("RIGHT") { (selectedRow as? Row.CardHeader)?.takeIf { hasChevron(it) && it.collapsed }?.let(onToggleCard) }
    }

    private fun moveSelection(delta: Int) {
        if (rows.isEmpty()) return
        select(if (selectedIndex < 0) 0 else (selectedIndex + delta).coerceIn(0, rows.lastIndex))
    }

    private fun activateSelected() {
        when (val row = selectedRow) {
            is Row.Fold -> onToggleFold(row)
            is Row.CardHeader -> if (hasChevron(row)) onToggleCard(row) else startRename(selectedIndex)
            is Row.ItemRow, is Row.SubHeader -> startRename(selectedIndex)
            else -> Unit
        }
    }

    // ---- Scrollable ----

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

    override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = JBUI.scale(16)

    override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int =
        if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width

    override fun getScrollableTracksViewportWidth(): Boolean = true

    // Fill the viewport when the list is short, so the background, the empty text and empty clicks cover it.
    override fun getScrollableTracksViewportHeight(): Boolean =
        (parent as? JViewport)?.let { it.height > totalHeight } ?: false

    // ---- look ----

    private fun itemFont(): Font = JBFont.label()

    private fun boldFont(): Font = JBFont.label().asBold()

    private fun pillFont(): Font = itemFont().deriveFont(Font.BOLD, itemFont().size2D - JBUIScale.scale(1f))

    private fun pillLabel(done: Boolean) = if (done) message("pill.undo") else message("pill.done")

    private fun pillSize(done: Boolean): Dimension {
        val fm = getFontMetrics(pillFont())
        return Dimension(fm.stringWidth(pillLabel(done)) + 2 * JBUI.scale(PILL_PADDING), JBUI.scale(PILL_HEIGHT))
    }

    private fun pillReserve(): Int = max(pillSize(false).width, pillSize(true).width) + JBUI.scale(PILL_GAP)

    companion object {
        private const val DEFAULT_WIDTH = 360
        private const val MIN_WIDTH = 120
        private const val MIN_TEXT_WIDTH = 40

        private const val TOP_PADDING = 6
        private const val BOTTOM_PADDING = 8
        private const val SIDE_PADDING = 8
        private const val CARD_GAP = 8
        private const val CARD_INSET = 4
        private const val CARD_PADDING_TOP = 4
        private const val CARD_PADDING_BOTTOM = 6
        private const val CARD_ARC = 20
        private const val ROW_ARC = 12

        private const val HEADER_HEIGHT = 34
        private const val HEADER_PADDING = 7
        private const val HEADER_TEXT_LEFT = 26
        private const val SUB_PADDING_TOP = 8
        private const val SUB_PADDING_BOTTOM = 4
        private const val FOLD_HEIGHT = 30
        private const val FOLD_TEXT_LEFT = 34
        private const val TEXT_LEFT = 10
        private const val INDENT = 18
        private const val RIGHT_PADDING = 8
        private const val ITEM_PADDING = 6
        private const val DESIGN_LINE_HEIGHT = 20

        private const val BAR_WIDTH = 64
        private const val BAR_HEIGHT = 4
        private const val BAR_GAP = 8

        private const val PILL_HEIGHT = 24
        private const val PILL_PADDING = 10
        private const val PILL_GAP = 10
        private const val PILL_ARC = 10

        private val BACKGROUND: Color get() = JBUI.CurrentTheme.ToolWindow.background()
        private val CARD_BACKGROUND = JBColor.namedColor("Checklist.cardBackground", JBColor(0xF2F3F5, 0x2B2D30))
        private val EDITOR_BACKGROUND = JBColor.namedColor("TextField.background", JBColor(0xFFFFFF, 0x1E1F22))
        private val SECONDARY: Color get() = NamedColorUtil.getInactiveTextColor()
        private val ICON_COLOR = JBColor.namedColor("Checklist.iconColor", JBColor(0x6C707E, 0xA8ADB5))
        private val CODE_COLOR = JBColor(0x067D17, 0x6AAB73)
        private val TRACK_COLOR = JBColor.namedColor("ProgressBar.trackColor", JBColor(0xDFE1E5, 0x43454A))
        private val PROGRESS_COLOR = JBColor.namedColor("ProgressBar.progressColor", JBColor(0x3574F0, 0x3574F0))
        private val DONE_COLOR = JBColor.namedColor("ProgressBar.passedColor", JBColor(0x5FB865, 0x5FB865))
        // The IDE's focus ring: "Component.focusedBorderColor" blends into the background in some themes.
        private val FOCUS_COLOR: Color get() = JBUI.CurrentTheme.Focus.focusColor()
        private val PRIMARY_BACKGROUND = JBColor.namedColor("Button.default.startBackground", JBColor(0x3574F0, 0x3574F0))
        private val PRIMARY_FOREGROUND = JBColor.namedColor("Button.default.foreground", JBColor(0xFFFFFF, 0xFFFFFF))
        private val OUTLINE_COLOR = JBColor.namedColor("Button.startBorderColor", JBColor(0xC9CCD6, 0x4E5157))
    }
}
