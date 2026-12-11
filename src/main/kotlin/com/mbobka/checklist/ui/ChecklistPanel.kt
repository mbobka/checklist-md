package com.mbobka.checklist.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.ui.JBColor
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.ActionLink
import com.intellij.util.ui.JBUI
import org.jetbrains.annotations.PropertyKey
import com.mbobka.checklist.ChecklistBundle.message
import com.mbobka.checklist.ChecklistConfigurable
import com.mbobka.checklist.ChecklistIcons
import com.mbobka.checklist.ChecklistService
import com.mbobka.checklist.ChecklistSettings
import com.mbobka.checklist.model.Checklist
import com.mbobka.checklist.model.ChecklistEdits
import com.mbobka.checklist.model.InlineMarkdown
import com.mbobka.checklist.model.Item
import com.mbobka.checklist.model.Section
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants

/**
 * Tool window content: a thin progress line, the checklist as cards (one per heading) and an input for new items
 * at the bottom. The view is rebuilt from the service's snapshot on every change; the panel itself only remembers
 * which cards are collapsed and where completed items are shown. Actions for the tool window header are exposed
 * through [titleActions] and [gearActions].
 */
class ChecklistPanel(private val project: Project, parent: Disposable) : SimpleToolWindowPanel(true, true) {
    private val service = ChecklistService.getInstance(project)
    private val properties = PropertiesComponent.getInstance(project)

    private var hideCompleted = properties.getBoolean(HIDE_COMPLETED_KEY, false)
    private val collapsedCards = HashSet<String>()
    private val expandedFolds = HashSet<String>()

    /** The file's title (its only top-level heading, on the first line): its contents are shown without a card for it. */
    private var hiddenRoot: Section? = null

    internal val view = ChecklistView()

    /**
     * Field at the bottom of the checklist. Enter adds an item after the selected item, an item into the selected
     * section, or a new section at the end when nothing is selected (and nothing stays selected, so that sections
     * can be added one after another).
     */
    internal val input = ItemInput { addFromInput() }

    private val progress = ProgressLine()
    private val scrollPane = ScrollPaneFactory.createScrollPane(view, true)
    private val centerLayout = CardLayout()
    private val center = JPanel(centerLayout)
    private val missingFileTitle = JLabel().apply { font = font.deriveFont(Font.BOLD) }
    internal val createFileButton = object : JButton() {
        override fun isDefaultButton() = true
    }.apply { addActionListener { createFile() } }

    /** "3 / 7", or empty when there is nothing to count; shown in the tool window header. */
    internal var countText: String = ""
        private set

    /** Receives [countText] whenever it changes, and right away when set. */
    var onCountChanged: (String) -> Unit = {}
        set(value) {
            field = value
            value(countText)
        }

    val titleActions: List<AnAction>
    val gearActions: ActionGroup

    init {
        view.onToggle = ::toggle
        view.onToggleFold = { fold -> flip(expandedFolds, fold.key.removeSuffix("/done")) }
        view.onToggleCard = { header -> flip(collapsedCards, header.key) }
        // Editor callbacks come from focus and key handling, which is not a write-safe context.
        view.onRename = { item, text -> later { afterEdit(service.rename(item, text)) } }
        view.onInsert = { anchor, nested, text ->
            later { afterEdit(if (nested) service.addChild(anchor, text) else service.addAfter(anchor, text)) }
        }
        view.onInsertIntoSection = { section, text -> later { afterEdit(service.addToSection(section, text)) } }
        view.onRenameSection = { section, text -> later { afterEdit(service.renameSection(section, text)) } }
        view.onInsertSection = { after, text -> later { afterEdit(addSection(after, text)) } }
        view.onDropItem = { item, place -> afterEdit(service.moveItem(item, place)) }
        view.onDropSection = { section, place -> afterEdit(service.moveSection(section, place)) }
        view.onMergeSection = { section, target -> afterEdit(service.mergeInto(section, target)) }
        view.onSplitItem = { item, place -> afterEdit(service.itemToSection(item, place)) }
        // A click on the empty space below the cards clears the selection, and the field then adds a section.
        view.onSelectionChanged = ::updateInputHint

        scrollPane.horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER

        val actions = createActions()
        titleActions = actions.title
        gearActions = actions.gear
        PopupHandler.installPopupMenu(view, actions.popup, "ChecklistPopup")

        val footer = JPanel(BorderLayout())
        footer.border = JBUI.Borders.compound(JBUI.Borders.customLineTop(JBColor.border()), JBUI.Borders.empty(10, 10, 12, 10))
        footer.add(input, BorderLayout.CENTER)

        val content = JPanel(BorderLayout())
        val missingFile = JPanel(GridBagLayout()).apply {
            background = JBUI.CurrentTheme.ToolWindow.background()
            val constraints = GridBagConstraints().apply { gridx = 0 }
            add(JLabel(ChecklistIcons.MissingFile), constraints)
            constraints.insets = JBUI.insetsTop(10)
            add(missingFileTitle, constraints)
            constraints.insets = JBUI.insetsTop(8)
            add(JLabel(message("empty.no.file.hint")).apply {
                foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            }, constraints)
            constraints.insets = JBUI.insetsTop(16)
            add(createFileButton, constraints)
            constraints.insets = JBUI.insetsTop(8)
            add(ActionLink(message("empty.use.another.file")) { chooseFile() }, constraints)
        }
        content.add(progress, BorderLayout.NORTH)
        content.add(scrollPane, BorderLayout.CENTER)
        content.add(footer, BorderLayout.SOUTH)
        center.add(content, "checklist")
        center.add(missingFile, "missing")
        setContent(center)

        service.addListener(parent) { rebuild() }
        rebuild()
    }

    // ---- content ----

    private fun rebuild() {
        val snapshot = service.snapshot
        val checklist = snapshot.checklist
        // The file's title: its only top-level heading, written as its very first line.
        hiddenRoot = checklist.documentTitle
        val shown = hiddenRoot?.children ?: checklist.roots
        view.setRows(RowModel.build(shown, RowState(hideCompleted, collapsedCards, expandedFolds)))
        progress.update(checklist.done, checklist.total)
        val count = if (snapshot.file == null || checklist.total == 0) "" else "${checklist.done} / ${checklist.total}"
        if (count != countText) {
            countText = count
            onCountChanged(count)
        }
        updateEmptyText()
        updateInputHint()
    }

    private fun flip(set: MutableSet<String>, key: String) {
        if (!set.add(key)) set.remove(key)
        rebuild()
    }

    private fun selectedItem(): Item? = (view.selectedRow as? Row.ItemRow)?.item

    private fun updateEmptyText() {
        val snapshot = service.snapshot
        val text = view.emptyText
        text.clear()
        centerLayout.show(center, if (snapshot.file == null) "missing" else "checklist")
        when {
            snapshot.file == null -> {
                val fileName = ChecklistSettings.getInstance(project).filePath
                missingFileTitle.text = message("empty.no.file", fileName)
                createFileButton.text = message("empty.create.file", fileName)
            }

            snapshot.checklist.total == 0 -> {
                text.appendText(message("empty.no.items"), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                text.appendLine(message("empty.no.items.hint"), SimpleTextAttributes.GRAYED_ATTRIBUTES, null)
            }

            else -> {
                text.appendText(message("empty.all.done", snapshot.checklist.total), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                text.appendLine(message("empty.show.completed"), SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { setHideCompleted(false) }
            }
        }
    }

    private fun setHideCompleted(value: Boolean) {
        hideCompleted = value
        properties.setValue(HIDE_COMPLETED_KEY, value)
        rebuild()
    }

    // ---- bottom input ----

    private fun updateInputHint() {
        fun title(section: Section?) = section?.title?.let(InlineMarkdown::plain)
        input.area.emptyText.text = when (val row = view.selectedRow) {
            null -> message("input.placeholder.new.section")
            else -> title(row.section ?: hiddenRoot)?.let { message("input.placeholder.item", it) } ?: message("input.placeholder.loose")
        }
        input.area.repaint()
    }

    /** Adds the input's text next to the selection: see [input]. */
    private fun addFromInput() {
        val text = input.text
        if (text.isBlank()) return
        if (service.snapshot.file == null) {
            createFile()
            if (service.snapshot.file == null) return
        }
        val row = view.selectedRow
        if (row == null) {
            // The new section is shown but not selected: the next entry is another section, not an item in this one.
            val line = addSection(null, text)
            if (line == null) {
                rebuild()
            } else {
                input.text = ""
                view.scrollToLine(line)
            }
            return
        }
        val line = when (row) {
            is Row.ItemRow -> service.addAfter(row.item, text)
            // A section (or the completed items of a card): a new item at the end of its own items.
            else -> (row.section ?: hiddenRoot)?.let { service.addToSection(it, text) } ?: service.addAtEnd(text)
        }
        // On a failed edit keep the text, so that it can be sent again against the refreshed list.
        if (line != null) input.text = ""
        afterEdit(line)
    }

    /**
     * Adds a heading after the block of [after], at its level; with no [after], at the end of the file, one level
     * below the hidden top heading (so that it shows up as a card) or at the level of the other top headings.
     */
    private fun addSection(after: Section?, title: String): Int? {
        val roots = service.snapshot.checklist.roots
        val level = after?.level
            ?: hiddenRoot?.let { it.level + 1 }
            ?: roots.filterIsInstance<Section>().minOfOrNull { it.level }
            ?: 1
        return service.addSection(after, level, title)
    }

    // ---- edits ----

    /** [focusLine] is what the service returned: the line to select, or null if the edit did not happen. */
    private fun afterEdit(focusLine: Int?) {
        // A successful edit has already rebuilt the view through the service listener.
        if (focusLine != null) view.selectLine(focusLine) else rebuild()
    }

    private fun later(action: () -> Unit) {
        ApplicationManager.getApplication().invokeLater(action, ModalityState.stateForComponent(view), project.disposed)
    }

    private fun toggle(row: Row) {
        if (view.isEditing || row.checked == null) return
        when (row) {
            is Row.ItemRow -> afterEdit(service.toggle(row.item))
            is Row.CardHeader -> afterEdit(service.toggle(row.section))
            is Row.SubHeader -> afterEdit(service.toggle(row.section))
            else -> Unit
        }
    }

    internal fun toggleSelected() {
        view.selectedRow?.let(::toggle)
    }

    /**
     * Removes the selected item, or the selected section with everything under it. A section that still has items
     * is only removed once [confirm] agrees (asks the user by default).
     */
    internal fun removeSelected(confirm: (Section, Int) -> Boolean = ::confirmSectionRemoval) {
        when (val row = view.selectedRow) {
            is Row.ItemRow -> afterEdit(service.delete(row.item))
            is Row.CardHeader -> removeSection(row.section, row.total, confirm)
            is Row.SubHeader -> removeSection(row.section, row.total, confirm)
            else -> Unit
        }
    }

    private fun removeSection(section: Section, items: Int, confirm: (Section, Int) -> Boolean) {
        if (section.children.isNotEmpty() && items > 0 && !confirm(section, items)) return
        afterEdit(service.deleteSection(section))
    }

    private fun confirmSectionRemoval(section: Section, items: Int): Boolean = Messages.showYesNoDialog(
        project,
        message("confirm.remove.section.message", InlineMarkdown.plain(section.title), items),
        message("confirm.remove.section.title"),
        Messages.getQuestionIcon(),
    ) == Messages.YES

    private fun isSection(row: Row?) = row is Row.CardHeader || row is Row.SubHeader

    /** Nests the selected item in the item above it. */
    internal fun indentSelected() {
        selectedItem()?.let { afterEdit(service.indent(it)) }
    }

    /** Takes the selected item out of the item it is nested in. */
    internal fun outdentSelected() {
        selectedItem()?.let { afterEdit(service.outdent(it)) }
    }

    /** The section whose completed items the context menu removes: the selected heading, or the card of the selected fold. */
    internal fun completedScope(): Section? = when (val row = view.selectedRow) {
        is Row.CardHeader, is Row.SubHeader, is Row.Fold -> row.section
        else -> null
    }

    /**
     * Removes the completed items and completed empty sections under [scope], or in the whole checklist when it is
     * null, once [confirm] agrees (asks the user by default) to remove that many.
     */
    internal fun removeCompleted(scope: Section?, confirm: (Section?, Int) -> Boolean = ::confirmCompletedRemoval) {
        val count = ChecklistEdits.completed(service.snapshot.checklist, scope).sumOf { Checklist.progress(it).second }
        if (count == 0 || !confirm(scope, count)) return
        // The view keeps its selection where it can; nothing in particular should be selected afterwards.
        if (service.removeCompleted(scope) == null) rebuild()
    }

    private fun hasCompleted(scope: Section?): Boolean = ChecklistEdits.completed(service.snapshot.checklist, scope).isNotEmpty()

    private fun confirmCompletedRemoval(scope: Section?, count: Int): Boolean = Messages.showYesNoDialog(
        project,
        if (scope == null) {
            message("confirm.remove.completed.message", count)
        } else {
            message("confirm.remove.completed.section.message", count, InlineMarkdown.plain(scope.title))
        },
        message("confirm.remove.completed.title"),
        Messages.getQuestionIcon(),
    ) == Messages.YES

    internal fun renameSelected() = view.startRename(view.selectedIndex)

    private fun canRename(): Boolean = view.selectedRow.let { it is Row.ItemRow || it is Row.CardHeader || it is Row.SubHeader }

    private fun createFile() {
        val error = service.createFile() ?: return
        Messages.showErrorDialog(
            project,
            message("error.create.message", ChecklistSettings.getInstance(project).filePath, error),
            message("error.create.title"),
        )
    }

    private fun chooseFile() {
        val directory = project.guessProjectDir()
        val descriptor = FileChooserDescriptorFactory.singleFile()
        FileChooser.chooseFile(descriptor, project, directory) { file ->
            ChecklistSettings.getInstance(project).filePath =
                directory?.let { VfsUtilCore.getRelativePath(file, it) } ?: file.path
            service.settingsChanged()
        }
    }

    private fun canMove(delta: Int): Boolean {
        val item = selectedItem() ?: return false
        return ChecklistEdits.move(service.snapshot.checklist, item, delta) != null
    }

    /** True when [edit] would change something for the selected item. */
    private fun canEditItem(edit: (Checklist, Item) -> Any?): Boolean {
        val item = selectedItem() ?: return false
        return edit(service.snapshot.checklist, item) != null
    }

    private fun setAllCardsCollapsed(collapsed: Boolean) {
        collapsedCards.clear()
        if (collapsed) view.rows.filterIsInstance<Row.CardHeader>().mapTo(collapsedCards) { it.key }
        rebuild()
    }

    // ---- actions ----

    private class Actions(val title: List<AnAction>, val gear: ActionGroup, val popup: ActionGroup)

    private fun createActions(): Actions {
        val hasFile = { service.snapshot.file != null }
        val hasItem = { selectedItem() != null }

        val toggleDone = object : DumbAwareAction() {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT

            override fun update(e: AnActionEvent) {
                val checked = view.selectedRow?.checked
                e.presentation.isEnabled = checked != null && !view.isEditing
                e.presentation.text = message(if (checked == true) "action.mark.not.done" else "action.mark.done")
            }

            override fun actionPerformed(e: AnActionEvent) = toggleSelected()
        }

        val rename = action("action.rename", AllIcons.Actions.Edit, "F2", ::canRename) { renameSelected() }
        val addSectionAction = action("action.add.section", null, null, hasFile) { view.startInsertSection() }
        // On an item: a new item after it. On a section: a new item in it, after its own items.
        val addAfter = object : DumbAwareAction(message("action.add.after"), null, AllIcons.General.Add) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT

            override fun update(e: AnActionEvent) {
                val row = view.selectedRow
                e.presentation.isEnabled = (row is Row.ItemRow || isSection(row)) && !view.isEditing
                e.presentation.text = message(if (isSection(row)) "action.add.into.section" else "action.add.after")
            }

            override fun actionPerformed(e: AnActionEvent) {
                if (isSection(view.selectedRow)) view.startInsertIntoSection(view.selectedIndex) else view.startInsert(view.selectedIndex, nested = false)
            }
        }.also { it.registerCustomShortcutSet(CustomShortcutSet.fromString("INSERT"), view) }
        val addNested = action("action.add.nested", null, "alt INSERT", hasItem) {
            view.startInsert(view.selectedIndex, nested = true)
        }
        val remove = object : DumbAwareAction(message("action.remove"), null, AllIcons.General.Delete) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT

            override fun update(e: AnActionEvent) {
                val row = view.selectedRow
                // Delete while renaming in place deletes text, not the row.
                e.presentation.isEnabled = (row is Row.ItemRow || isSection(row)) && !view.isEditing
                e.presentation.text = message(if (isSection(row)) "action.remove.section" else "action.remove.item")
            }

            override fun actionPerformed(e: AnActionEvent) = removeSelected()
        }.also { it.registerCustomShortcutSet(CustomShortcutSet.fromString("DELETE"), view) }
        val up = action("action.move.up", AllIcons.Actions.MoveUp, "alt UP", { canMove(-1) }) {
            selectedItem()?.let { afterEdit(service.move(it, -1)) }
        }
        val down = action("action.move.down", AllIcons.Actions.MoveDown, "alt DOWN", { canMove(1) }) {
            selectedItem()?.let { afterEdit(service.move(it, 1)) }
        }
        val isItem = { view.selectedRow is Row.ItemRow }
        val indent = action("action.indent", null, "TAB", { canEditItem(ChecklistEdits::indent) }, isItem) { indentSelected() }
        val outdent = action("action.outdent", null, "shift TAB", { canEditItem(ChecklistEdits::outdent) }, isItem) {
            outdentSelected()
        }
        val removeCompletedHere = action(
            "action.remove.completed", null, null,
            { completedScope()?.let(::hasCompleted) == true },
            { completedScope() != null },
        ) { removeCompleted(completedScope() ?: return@action) }
        val removeAllCompleted = action("action.remove.all.completed", null, null, { hasFile() && hasCompleted(null) }) {
            removeCompleted(null)
        }
        val editSource = action("action.edit.source", AllIcons.Actions.EditSource, "F4", hasFile) {
            val row = view.selectedRow
            service.navigate((row as? Row.ItemRow)?.item?.line ?: row?.section?.line ?: 0)
        }
        val expandAll = action("action.expand.all", AllIcons.Actions.Expandall, null) { setAllCardsCollapsed(false) }
        val collapseAll = action("action.collapse.all", AllIcons.Actions.Collapseall, null) { setAllCardsCollapsed(true) }
        val refresh = action("action.refresh", AllIcons.Actions.Refresh, null) { service.refresh() }
        val settings = action("action.settings", AllIcons.General.Settings, null) {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, ChecklistConfigurable::class.java)
        }

        val hide = object : DumbAwareToggleAction(message("action.hide.completed"), null, AllIcons.Actions.ToggleVisibility) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT

            override fun isSelected(e: AnActionEvent) = hideCompleted

            override fun setSelected(e: AnActionEvent, state: Boolean) = setHideCompleted(state)
        }

        val gear = DefaultActionGroup(
            addSectionAction, Separator.getInstance(),
            expandAll, collapseAll, Separator.getInstance(),
            removeAllCompleted, Separator.getInstance(),
            editSource, refresh, settings,
        )
        val popup = DefaultActionGroup(
            toggleDone, rename, Separator.getInstance(),
            addAfter, addNested, addSectionAction, Separator.getInstance(),
            indent, outdent, up, down, Separator.getInstance(),
            removeCompletedHere, remove, Separator.getInstance(),
            editSource,
        )
        return Actions(listOf(hide, remove), gear, popup)
    }

    /**
     * An action of the view. One with a [shortcut] is off while a row is edited in place: the shortcut is registered
     * on the view, and would otherwise also fire in the text field (Delete, Tab, Alt+arrows). [visible] hides it
     * from menus where it does not apply to the selected row.
     */
    private fun action(
        @PropertyKey(resourceBundle = "messages.ChecklistBundle") key: String,
        icon: Icon?,
        shortcut: String?,
        enabled: () -> Boolean = { true },
        visible: () -> Boolean = { true },
        perform: () -> Unit,
    ): AnAction {
        val action = object : DumbAwareAction(message(key), null, icon) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT

            override fun update(e: AnActionEvent) {
                val shown = visible()
                e.presentation.isVisible = shown
                e.presentation.isEnabled = shown && (shortcut == null || !view.isEditing) && enabled()
            }

            override fun actionPerformed(e: AnActionEvent) = perform()
        }
        if (shortcut != null) action.registerCustomShortcutSet(CustomShortcutSet.fromString(shortcut), view)
        return action
    }

    /** A 2 px line across the top: the share of done items, green once everything is done. */
    private class ProgressLine : JComponent() {
        private var done = 0
        private var total = 0

        init {
            preferredSize = Dimension(0, JBUI.scale(2))
        }

        fun update(done: Int, total: Int) {
            this.done = done
            this.total = total
            isVisible = total > 0
            repaint()
        }

        override fun paintComponent(g: Graphics) {
            g.color = TRACK_COLOR
            g.fillRect(0, 0, width, height)
            if (total == 0) return
            g.color = if (done == total) DONE_COLOR else PROGRESS_COLOR
            g.fillRect(0, 0, width * done / total, height)
        }
    }

    companion object {
        private const val HIDE_COMPLETED_KEY = "com.mbobka.checklist.hideCompleted"

        private val TRACK_COLOR = JBColor.namedColor("ProgressBar.trackColor", JBColor(0xDFE1E5, 0x2B2D30))
        private val PROGRESS_COLOR = JBColor.namedColor("ProgressBar.progressColor", JBColor(0x3574F0, 0x3574F0))
        private val DONE_COLOR = JBColor.namedColor("ProgressBar.passedColor", JBColor(0x5FB865, 0x5FB865))
    }
}
