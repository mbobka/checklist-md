package com.mbobka.checklist.ui

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.components.TextComponentEmptyText
import kotlinx.coroutines.runBlocking
import com.mbobka.checklist.ChecklistService
import com.mbobka.checklist.ChecklistSettings
import com.mbobka.checklist.model.InlineMarkdown
import com.mbobka.checklist.readFromDisk
import java.awt.Container
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Predicate
import javax.swing.text.JTextComponent

class ChecklistPanelTest : BasePlatformTestCase() {
    private lateinit var file: Path
    private lateinit var service: ChecklistService

    override fun runInDispatchThread(): Boolean = false

    override fun setUp() {
        super.setUp()
        file = FileUtil.createTempDirectory("checklist", null).toPath().resolve("CHECKLIST.md")
        ChecklistSettings.getInstance(project).filePath = file.toString()
        // Persisted per project, and the light test project is shared between tests.
        PropertiesComponent.getInstance(project).unsetValue("com.mbobka.checklist.hideCompleted")
        service = ChecklistService.getInstance(project)
    }

    override fun tearDown() {
        try {
            ChecklistSettings.getInstance(project).filePath = ChecklistSettings.DEFAULT_FILE
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun load(text: String) {
        Files.writeString(file, text)
        runBlocking { service.reload(refresh = true) }
    }

    private fun onDisk(): String = service.readFromDisk(file)

    private fun createPanel(width: Int = 400): ChecklistPanel = runInEdtAndGet {
        ChecklistPanel(project, testRootDisposable).also { resize(it, width) }
    }

    /** Lays the panel out at [width] as if it were shown, and lets it react to the new size. */
    private fun resize(panel: ChecklistPanel, width: Int) = runInEdtAndWait {
        panel.setSize(width, 700)
        fun layout(container: Container) {
            container.doLayout()
            container.components.filterIsInstance<Container>().forEach(::layout)
        }
        layout(panel)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }

    private fun flush() = runInEdtAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }

    /** One line per row, with "--" between cards. */
    private fun dump(panel: ChecklistPanel): String = runInEdtAndGet {
        val out = StringBuilder()
        var card = -1
        for (row in panel.view.rows) {
            if (row.card != card) {
                if (card >= 0) out.append("--\n")
                card = row.card
            }
            out.append(
                when (row) {
                    is Row.CardHeader -> "[${row.section.title} ${row.done}/${row.total}]" + if (row.collapsed) " +" else ""
                    is Row.SubHeader -> "## ${row.section.title} ${row.done}/${row.total}"
                    is Row.ItemRow -> "  ".repeat(row.depth) + (if (row.item.checked) "[x] " else "[ ] ") + InlineMarkdown.plain(row.item.text)
                    is Row.Fold -> "✓ ${row.count}" + if (row.expanded) " shown" else ""
                    is Row.NewItem -> "(new)"
                    is Row.NewSection -> "(new section)"
                },
            ).append('\n')
        }
        out.toString().trimEnd()
    }

    private fun hint(panel: ChecklistPanel): String = runInEdtAndGet { panel.input.area.emptyText.text }

    private fun indexOf(panel: ChecklistPanel, text: String): Int = runInEdtAndGet {
        panel.view.rows.indexOfFirst {
            when (it) {
                is Row.ItemRow -> it.item.text == text
                is Row.CardHeader -> it.section.title == text
                is Row.SubHeader -> it.section.title == text
                else -> false
            }
        }.also { check(it >= 0) { "no row $text" } }
    }

    private fun select(panel: ChecklistPanel, text: String) {
        val index = indexOf(panel, text)
        runInEdtAndWait { panel.view.select(index) }
    }

    private fun mouse(panel: ChecklistPanel, id: Int, x: Int, y: Int, clicks: Int = 1) = runInEdtAndWait {
        val view = panel.view
        val button = if (id == MouseEvent.MOUSE_MOVED) MouseEvent.NOBUTTON else MouseEvent.BUTTON1
        view.dispatchEvent(MouseEvent(view, id, 0, 0, x, y, clicks, false, button))
    }

    private fun click(panel: ChecklistPanel, index: Int, clicks: Int = 1, dx: Int = 40) {
        val box = runInEdtAndGet { panel.view.rowBounds(index) }
        for (n in 1..clicks) {
            mouse(panel, MouseEvent.MOUSE_PRESSED, box.x + dx, box.y + 5, n)
            mouse(panel, MouseEvent.MOUSE_RELEASED, box.x + dx, box.y + 5, n)
            mouse(panel, MouseEvent.MOUSE_CLICKED, box.x + dx, box.y + 5, n)
        }
    }

    private fun submit(input: ItemInput, text: String) = runInEdtAndWait {
        input.text = text
        input.submit()
    }

    /** Drags row [from] with the mouse onto the upper or the lower half of row [to] and lets go. */
    private fun drag(panel: ChecklistPanel, from: String, to: String, lower: Boolean) {
        val target = runInEdtAndGet { panel.view.rowBounds(indexOf(panel, to)) }
        drag(panel, from, target.y + if (lower) target.height * 3 / 4 else target.height / 4)
    }

    /** Drags row [from] with the mouse down or up to [y] and lets go. */
    private fun drag(panel: ChecklistPanel, from: String, y: Int) {
        val source = runInEdtAndGet { panel.view.rowBounds(indexOf(panel, from)) }
        val x = source.x + 40
        mouse(panel, MouseEvent.MOUSE_PRESSED, x, source.y + 5)
        runInEdtAndWait {
            val view = panel.view
            for (step in listOf(source.y + 25, y)) {
                view.dispatchEvent(MouseEvent(view, MouseEvent.MOUSE_DRAGGED, 0, MouseEvent.BUTTON1_DOWN_MASK, x, step, 0, false, MouseEvent.NOBUTTON))
            }
            assertTrue("the press should have turned into a drag", view.isDragging)
        }
        mouse(panel, MouseEvent.MOUSE_RELEASED, x, y)
        // A click after the release must not act on the row under the mouse.
        mouse(panel, MouseEvent.MOUSE_CLICKED, x, y)
        assertFalse(runInEdtAndGet { panel.view.isDragging })
    }

    private fun selectedText(panel: ChecklistPanel): String? = runInEdtAndGet {
        when (val row = panel.view.selectedRow) {
            is Row.ItemRow -> row.item.text
            is Row.CardHeader -> row.section.title
            is Row.SubHeader -> row.section.title
            else -> null
        }
    }

    fun testCardsMirrorTheFile() {
        load(
            """
            # Release
            - [x] build
            - [ ] run `npm test` and **check** [docs](http://x)
              - [ ] nested

            # Docs
            - [ ] readme
            """.trimIndent() + "\n",
        )
        assertEquals(
            """
            [Release 1/3]
            [ ] run npm test and check docs
              [ ] nested
            ✓ 1
            --
            [Docs 0/1]
            [ ] readme
            """.trimIndent(),
            dump(createPanel()),
        )
    }

    fun testSingleTopHeadingGetsNoCard() {
        load("# Release plan\n- [x] a\n- [ ] b\n## Docs\n- [ ] c\n")
        assertEquals("[ ] b\n✓ 1\n--\n[Docs 0/1]\n[ ] c", dump(createPanel()))
    }

    fun testClickingTheFoldShowsCompletedItems() {
        load("# A\n- [x] done\n- [ ] open\n# B\n- [ ] b\n")
        val panel = createPanel()
        click(panel, runInEdtAndGet { panel.view.rows.indexOfFirst { it is Row.Fold } })
        assertEquals("[A 1/2]\n[x] done\n[ ] open\n✓ 1 shown\n--\n[B 0/1]\n[ ] b", dump(panel))
    }

    fun testClickingTheChevronCollapsesTheCard() {
        load("# A\n- [ ] a\n# B\n- [ ] b\n")
        val panel = createPanel()
        click(panel, indexOf(panel, "A"), dx = 8)
        assertEquals("[A 0/1] +\n--\n[B 0/1]\n[ ] b", dump(panel))
        click(panel, indexOf(panel, "A"), dx = 8)
        assertEquals("[A 0/1]\n[ ] a\n--\n[B 0/1]\n[ ] b", dump(panel))
    }

    fun testCountForTheHeader() {
        load("- [x] a\n- [ ] b\n- [ ] c\n")
        val panel = createPanel()
        var count = ""
        runInEdtAndWait { panel.onCountChanged = { count = it } }
        assertEquals("1 / 3", count)

        select(panel, "b")
        runInEdtAndWait { panel.toggleSelected() }
        assertEquals("2 / 3", count)
    }

    fun testNoCountWithoutFile() {
        runBlocking { service.reload(refresh = true) }
        var count: String? = null
        val panel = createPanel()
        runInEdtAndWait { panel.onCountChanged = { count = it } }
        assertEquals("", count)
    }

    fun testSpaceTogglesTheSelectedItem() {
        load("- [ ] a\n  - [ ] child\n- [ ] b\n")
        val panel = createPanel()
        select(panel, "a")
        runInEdtAndWait { panel.toggleSelected() }
        // Only that line changes: nothing cascades to the child.
        assertEquals("- [x] a\n  - [ ] child\n- [ ] b\n", onDisk())
        assertEquals("[x] a\n  [ ] child\n[ ] b", dump(panel))
    }

    fun testDoneButtonShowsOnHoverAndToggles() {
        load("- [ ] a\n- [ ] b\n")
        val panel = createPanel()
        val index = indexOf(panel, "b")
        assertNull(runInEdtAndGet { panel.view.pillText(index) })

        val box = runInEdtAndGet { panel.view.rowBounds(index) }
        mouse(panel, MouseEvent.MOUSE_MOVED, box.x + 5, box.y + 5, clicks = 0)
        assertEquals("Done", runInEdtAndGet { panel.view.pillText(index) })
        assertNull(runInEdtAndGet { panel.view.pillText(indexOf(panel, "a")) })

        val pill = runInEdtAndGet { panel.view.pillBounds(index)!! }
        mouse(panel, MouseEvent.MOUSE_PRESSED, pill.centerX.toInt(), pill.centerY.toInt())
        mouse(panel, MouseEvent.MOUSE_CLICKED, pill.centerX.toInt(), pill.centerY.toInt())
        assertEquals("- [ ] a\n- [x] b\n", onDisk())
    }

    fun testRemoveSelected() {
        load("- [ ] a\n- [ ] b\n")
        val panel = createPanel()
        select(panel, "a")
        runInEdtAndWait { panel.removeSelected() }
        assertEquals("- [ ] b\n", onDisk())
    }

    fun testLongItemsWrapToTheWidth() {
        val long = "Использовать сильные криптографические хеши (bcrypt, например), если используются хеши"
        load("- [ ] short\n- [ ] $long\n")
        val panel = createPanel(width = 300)
        fun height(text: String) = runInEdtAndGet { panel.view.rowBounds(indexOf(panel, text)).height }
        assertTrue("long item should wrap at 300 px", height(long) > height("short"))

        resize(panel, 1600)
        assertEquals("wide panel fits the long item on one line", height("short"), height(long))

        resize(panel, 300)
        assertTrue("narrowing the panel again re-wraps the item", height(long) > height("short"))
    }

    fun testCompletedItemsCanBeHidden() {
        load("- [x] a\n- [ ] b\n")
        val panel = createPanel()
        runInEdtAndWait {
            val hide = panel.titleActions.first()
            hide.actionPerformed(TestActionEvent.createTestEvent(hide))
        }
        assertEquals("[ ] b", dump(panel))
    }

    fun testDoubleClickRenamesInPlace() {
        val long = "Использовать сильные криптографические хеши (bcrypt, например), если используются хеши"
        load("- [ ] short\n- [ ] b\n")
        val panel = createPanel()
        val index = indexOf(panel, "short")
        val before = runInEdtAndGet { panel.view.rowBounds(index).height }
        click(panel, index, clicks = 2)
        assertTrue(runInEdtAndGet { panel.view.isEditing })
        assertEquals("short", runInEdtAndGet { panel.view.editorArea.text })
        // The field sits where the text was and is as tall as the row.
        assertEquals(before, runInEdtAndGet { panel.view.rowBounds(index).height })

        // A long new text wraps, and the row grows with it while editing.
        runInEdtAndWait { panel.view.editorArea.text = long }
        flush()
        assertTrue(runInEdtAndGet { panel.view.rowBounds(index).height } > before)

        runInEdtAndWait { panel.view.commitEdit() }
        flush()
        assertFalse(runInEdtAndGet { panel.view.isEditing })
        assertEquals("- [ ] $long\n- [ ] b\n", onDisk())
    }

    fun testCancelledRenameKeepsTheFile() {
        load("- [ ] a\n")
        val panel = createPanel()
        runInEdtAndWait {
            panel.view.startRename(0)
            panel.view.editorArea.text = "changed"
            panel.view.cancelEdit()
        }
        flush()
        assertEquals("- [ ] a\n", onDisk())
        assertEquals("[ ] a", dump(panel))
    }

    fun testInsertAfterAndNested() {
        load("- [ ] a\n  - [ ] a1\n- [ ] b\n")
        val panel = createPanel()
        runInEdtAndWait { panel.view.startInsert(indexOf(panel, "a"), nested = false) }
        assertEquals("[ ] a\n  [ ] a1\n(new)\n[ ] b", dump(panel))
        runInEdtAndWait {
            panel.view.editorArea.text = "after a"
            panel.view.commitEdit()
        }
        flush()
        assertEquals("- [ ] a\n  - [ ] a1\n- [ ] after a\n- [ ] b\n", onDisk())

        runInEdtAndWait { panel.view.startInsert(indexOf(panel, "b"), nested = true) }
        runInEdtAndWait {
            panel.view.editorArea.text = "inside b"
            panel.view.commitEdit()
        }
        flush()
        assertEquals("- [ ] a\n  - [ ] a1\n- [ ] after a\n- [ ] b\n  - [ ] inside b\n", onDisk())
    }

    fun testInputAddsNextToTheSelectedItem() {
        load("# A\n- [ ] a\n  - [ ] a1\n\n# B\n- [ ] b\n")
        val panel = createPanel()
        val input = panel.input

        select(panel, "a")
        assertTrue(hint(panel), hint(panel).startsWith("Add to “A”…"))
        submit(input, "first")
        // The new item is selected, so the next one goes right after it.
        submit(input, "second")
        assertEquals("# A\n- [ ] a\n  - [ ] a1\n- [ ] first\n- [ ] second\n\n# B\n- [ ] b\n", onDisk())
        assertEquals("", runInEdtAndGet { input.text })

        // A nested item gets a nested neighbour.
        select(panel, "a1")
        submit(input, "deep")
        assertEquals("# A\n- [ ] a\n  - [ ] a1\n  - [ ] deep\n- [ ] first\n- [ ] second\n\n# B\n- [ ] b\n", onDisk())
    }

    fun testInputGoesToTheHiddenHeadingRatherThanItsLastSubsection() {
        load("# Root\n- [ ] a\n## Sub\n- [ ] s\n")
        val panel = createPanel()
        select(panel, "a")
        assertTrue(hint(panel), hint(panel).startsWith("Add to “Root”…"))
        submit(panel.input, "new")
        assertEquals("# Root\n- [ ] a\n- [ ] new\n## Sub\n- [ ] s\n", onDisk())
    }

    fun testWithNothingSelectedTheInputAddsSectionsOneAfterAnother() {
        load("Intro\n")
        val panel = createPanel()
        assertTrue(hint(panel), hint(panel).startsWith("Enter a section title"))
        submit(panel.input, "  ")
        submit(panel.input, "First")
        assertEquals("Intro\n\n# First\n", onDisk())
        // Nothing gets selected: the next entry is another section, not an item in this one.
        assertEquals(-1, runInEdtAndGet { panel.view.selectedIndex })
        assertTrue(hint(panel), hint(panel).startsWith("Enter a section title"))
        submit(panel.input, "Second")
        assertEquals("Intro\n\n# First\n\n# Second\n", onDisk())

        select(panel, "First")
        assertTrue(hint(panel), hint(panel).startsWith("Add to “First”…"))
        submit(panel.input, "item")
        assertEquals("Intro\n\n# First\n\n- [ ] item\n\n# Second\n", onDisk())
    }

    fun testEmptySectionCanBeCompletedAndReopened() {
        load("# Root\n## Work\n### Review ###\n## Other\n")
        val panel = createPanel()
        val index = indexOf(panel, "Review")
        val pill = runInEdtAndGet { panel.view.pillBounds(index)!! }
        mouse(panel, MouseEvent.MOUSE_PRESSED, pill.centerX.toInt(), pill.centerY.toInt())
        mouse(panel, MouseEvent.MOUSE_CLICKED, pill.centerX.toInt(), pill.centerY.toInt())
        assertEquals("# Root\n## Work\n### [x] Review ###\n## Other\n", onDisk())
        assertEquals("1 / 2", runInEdtAndGet { panel.countText })
        runInEdtAndWait { panel.toggleSelected() }
        assertEquals("# Root\n## Work\n### Review ###\n## Other\n", onDisk())

        select(panel, "Other")
        runInEdtAndWait { panel.toggleSelected() }
        submit(panel.input, "task")
        assertEquals("# Root\n## Work\n### Review ###\n## Other\n\n- [ ] task\n", onDisk())
        assertEquals("0 / 2", runInEdtAndGet { panel.countText })
    }

    fun testEmptySectionHasNoChevron() {
        load("# Empty\n\n# Full\n- [ ] a\n")
        val panel = createPanel()
        // A click where the chevron would be only selects the empty section.
        click(panel, indexOf(panel, "Empty"), dx = 8)
        assertEquals("[Empty 0/1]\n--\n[Full 0/1]\n[ ] a", dump(panel))
        assertEquals(indexOf(panel, "Empty"), runInEdtAndGet { panel.view.selectedIndex })
        click(panel, indexOf(panel, "Full"), dx = 8)
        assertEquals("[Empty 0/1]\n--\n[Full 0/1] +", dump(panel))
    }

    fun testNewSectionUnderAHiddenHeadingBecomesACard() {
        load("# Checklist\n- [ ] a\n")
        val panel = createPanel()
        submit(panel.input, "Later")
        assertEquals("# Checklist\n- [ ] a\n\n## Later\n", onDisk())
        assertEquals("[ ] a\n--\n[Later 0/1]", dump(panel))
    }

    fun testSelectedSectionGetsItems() {
        load("# A\n- [ ] a\n\n# B\n- [ ] b\n")
        val panel = createPanel()
        select(panel, "A")
        assertTrue(hint(panel), hint(panel).startsWith("Add to “A”…"))
        submit(panel.input, "x")
        assertEquals("# A\n- [ ] a\n- [ ] x\n\n# B\n- [ ] b\n", onDisk())
    }

    fun testRemoveSection() {
        load("# A\n- [ ] a\n\n# Empty\n# B\n- [ ] b\n")
        val panel = createPanel()
        select(panel, "A")
        var asked = 0
        runInEdtAndWait { panel.removeSelected { _, items -> asked = items; false } }
        assertEquals(1, asked)
        assertEquals("# A\n- [ ] a\n\n# Empty\n# B\n- [ ] b\n", onDisk())

        runInEdtAndWait { panel.removeSelected { _, _ -> true } }
        assertEquals("# Empty\n# B\n- [ ] b\n", onDisk())

        // A section without items goes without asking.
        select(panel, "Empty")
        runInEdtAndWait { panel.removeSelected { _, _ -> fail("asked about an empty section"); false } }
        assertEquals("# B\n- [ ] b\n", onDisk())
    }

    fun testAddItemIntoASectionFromTheContextMenu() {
        load("# A\n- [ ] a\n## Sub\n- [ ] s\n# B\n")
        val panel = createPanel()
        runInEdtAndWait { panel.view.startInsertIntoSection(indexOf(panel, "A")) }
        assertEquals("[A 0/2]\n[ ] a\n(new)\n## Sub 0/1\n[ ] s\n--\n[B 0/1]", dump(panel))
        runInEdtAndWait {
            panel.view.editorArea.text = "x"
            panel.view.commitEdit()
        }
        flush()
        assertEquals("# A\n- [ ] a\n- [ ] x\n## Sub\n- [ ] s\n# B\n", onDisk())
    }

    fun testClickOnEmptySpaceClearsTheSelection() {
        load("# A\n- [ ] a\n")
        val panel = createPanel()
        select(panel, "a")
        val last = runInEdtAndGet { panel.view.rowBounds(panel.view.rows.lastIndex) }
        mouse(panel, MouseEvent.MOUSE_PRESSED, last.x + 20, last.y + last.height + 60)
        mouse(panel, MouseEvent.MOUSE_CLICKED, last.x + 20, last.y + last.height + 60)
        assertEquals(-1, runInEdtAndGet { panel.view.selectedIndex })
        assertTrue(hint(panel), hint(panel).startsWith("Enter a section title"))
        // The click leaves the caret alone: it does not jump into the field.
        assertFalse(runInEdtAndGet { panel.input.area.hasFocus() })
    }

    fun testRenameSectionInPlace() {
        load("# Old name\n- [ ] a\n# B\n- [ ] b\n")
        val panel = createPanel()
        click(panel, indexOf(panel, "Old name"), clicks = 2)
        assertTrue(runInEdtAndGet { panel.view.isEditing })
        assertEquals("Old name", runInEdtAndGet { panel.view.editorArea.text })
        runInEdtAndWait {
            panel.view.editorArea.text = "New name"
            panel.view.commitEdit()
        }
        flush()
        assertEquals("# New name\n- [ ] a\n# B\n- [ ] b\n", onDisk())
    }

    fun testAddSectionFromTheContextMenu() {
        load("# A\n- [ ] a\n\n# B\n- [ ] b\n")
        val panel = createPanel()
        select(panel, "a")
        runInEdtAndWait { panel.view.startInsertSection() }
        assertEquals("[A 0/1]\n[ ] a\n--\n(new section)\n--\n[B 0/1]\n[ ] b", dump(panel))
        runInEdtAndWait {
            panel.view.editorArea.text = "Between"
            panel.view.commitEdit()
        }
        flush()
        assertEquals("# A\n- [ ] a\n\n# Between\n\n# B\n- [ ] b\n", onDisk())
    }

    fun testDragAnItemIntoAnotherCard() {
        load("# A\n- [ ] a\n- [ ] b\n\n# B\n- [ ] c\n")
        val panel = createPanel()
        drag(panel, "a", to = "c", lower = true)
        assertEquals("# A\n- [ ] b\n\n# B\n- [ ] c\n- [ ] a\n", onDisk())
        assertEquals("a", selectedText(panel))

        // Onto a heading: first in that section.
        drag(panel, "b", to = "B", lower = true)
        assertEquals("# A\n\n# B\n- [ ] b\n- [ ] c\n- [ ] a\n", onDisk())
    }

    fun testDragBelowAnItemWithNestedItemsNestsTheDroppedOne() {
        load("- [ ] a\n  - [ ] a1\n- [ ] b\n")
        val panel = createPanel()
        drag(panel, "b", to = "a", lower = true)
        assertEquals("- [ ] a\n  - [ ] b\n  - [ ] a1\n", onDisk())
    }

    fun testDragOntoItselfChangesNothing() {
        load("- [ ] a\n  - [ ] a1\n- [ ] b\n")
        val panel = createPanel()
        drag(panel, "a", to = "a1", lower = true)
        drag(panel, "a", to = "a", lower = false)
        assertEquals("- [ ] a\n  - [ ] a1\n- [ ] b\n", onDisk())
    }

    fun testDragASectionBeforeAnotherOrToTheEnd() {
        load("# A\n- [ ] a\n\n# B\n- [ ] b\n\n# C\n- [ ] c\n")
        val panel = createPanel()
        drag(panel, "C", to = "A", lower = false)
        assertEquals("# C\n- [ ] c\n\n# A\n- [ ] a\n\n# B\n- [ ] b\n", onDisk())
        // Below the last card: after it.
        val end = runInEdtAndGet { panel.view.rowBounds(panel.view.rows.lastIndex).let { it.y + it.height + 20 } }
        drag(panel, "C", end)
        assertEquals("# A\n- [ ] a\n\n# B\n- [ ] b\n\n# C\n- [ ] c\n", onDisk())
    }

    fun testDropASectionOntoAnotherToMergeThem() {
        load("# A\n- [ ] a\n\n# B\n- [ ] b\n\n# C\n- [ ] c\n")
        val panel = createPanel()
        // Over a section's items: the dragged heading becomes an item there, with its own items nested in it.
        drag(panel, "B", to = "a", lower = true)
        assertEquals("# A\n- [ ] a\n- [ ] B\n  - [ ] b\n\n# C\n- [ ] c\n", onDisk())
        assertEquals("B", selectedText(panel))
        // Over the lower half of a heading, too.
        drag(panel, "C", to = "A", lower = true)
        assertEquals("# A\n- [ ] a\n- [ ] B\n  - [ ] b\n- [ ] C\n  - [ ] c\n", onDisk())
    }

    fun testTabIndentsAndShiftTabOutdents() {
        load("- [ ] a\n- [ ] b\n")
        val panel = createPanel()
        select(panel, "b")
        runInEdtAndWait { panel.indentSelected() }
        assertEquals("- [ ] a\n  - [ ] b\n", onDisk())
        assertEquals("[ ] a\n  [ ] b", dump(panel))
        assertEquals("b", selectedText(panel))
        runInEdtAndWait { panel.outdentSelected() }
        assertEquals("- [ ] a\n- [ ] b\n", onDisk())
    }

    fun testShortcutsOfTheListAreOffWhileEditingInPlace() {
        load("- [ ] a\n- [ ] b\n")
        val panel = createPanel()
        val remove = panel.titleActions[1]
        fun enabled(): Boolean = runInEdtAndGet {
            val event = TestActionEvent.createTestEvent(remove)
            remove.update(event)
            event.presentation.isEnabled
        }
        select(panel, "b")
        assertTrue(enabled())
        // Delete in the text field deletes text, not the item.
        runInEdtAndWait { panel.view.startRename(indexOf(panel, "b")) }
        assertFalse(enabled())
        runInEdtAndWait { panel.view.cancelEdit() }
        assertTrue(enabled())
    }

    fun testSplitAnItemOffIntoASectionAndMergeItBack() {
        load("# Checklist\n\n## Work\n- [ ] a\n- [ ] big\n  - [ ] part\n- [ ] c\n")
        val panel = createPanel()
        // Below the last card: the item becomes a section of its own there, its nested items the section's items.
        val end = runInEdtAndGet { panel.view.rowBounds(panel.view.rows.lastIndex).let { it.y + it.height + 20 } }
        drag(panel, "big", end)
        assertEquals("# Checklist\n\n## Work\n- [ ] a\n- [ ] c\n\n## big\n\n- [ ] part\n", onDisk())
        assertEquals("[Work 0/2]\n[ ] a\n[ ] c\n--\n[big 0/1]\n[ ] part", dump(panel))
        assertEquals("big", selectedText(panel))

        // Dropped back onto its old section, it becomes an item there again.
        drag(panel, "big", to = "a", lower = true)
        assertEquals("# Checklist\n\n## Work\n- [ ] a\n- [ ] c\n- [ ] big\n  - [ ] part\n", onDisk())
        assertEquals("big", selectedText(panel))
    }

    fun testDropAnItemOnTheUpperHalfOfAHeadingToSplitItOffBeforeIt() {
        load("# A\n- [ ] a\n- [ ] x\n\n# B\n- [ ] b\n")
        val panel = createPanel()
        drag(panel, "x", to = "B", lower = false)
        assertEquals("# A\n- [ ] a\n\n# x\n\n# B\n- [ ] b\n", onDisk())
        assertEquals("x", selectedText(panel))
    }

    fun testRemoveCompletedInASectionAndEverywhere() {
        val text = "# A\n- [x] a\n- [ ] b\n\n# B\n- [x] c\n- [x] d\n"
        load(text)
        val panel = createPanel()
        var asked = -1
        runInEdtAndWait { panel.removeCompleted(null) { _, count -> asked = count; false } }
        assertEquals(3, asked)
        assertEquals(text, onDisk())

        select(panel, "A")
        runInEdtAndWait { panel.removeCompleted(panel.completedScope()) { scope, count -> asked = count; scope?.title == "A" } }
        assertEquals(1, asked)
        assertEquals("# A\n- [ ] b\n\n# B\n- [x] c\n- [x] d\n", onDisk())

        runInEdtAndWait { panel.removeCompleted(null) { _, _ -> true } }
        assertEquals("# A\n- [ ] b\n\n# B\n", onDisk())
        // Nothing left to remove: no question either.
        runInEdtAndWait { panel.removeCompleted(null) { _, _ -> fail("asked with nothing to remove"); false } }
    }

    fun testInputShowsTwoLinesWithTheArrowBelowThem() {
        load("- [ ] a\n")
        val panel = createPanel()
        val height = runInEdtAndGet { panel.input.preferredSize.height }
        val line = runInEdtAndGet { panel.input.area.getFontMetrics(panel.input.area.font).height }
        val button = runInEdtAndGet { panel.input.submitButton.preferredSize.height }
        assertTrue("input should hold two lines and the arrow: $height px for $line px lines", height >= 2 * line + button)
        assertTrue("input should not be taller than six lines: $height px", height < 6 * line)
    }

    fun testArrowLightsUpWithTextAndSubmitsIt() {
        load("- [ ] a\n")
        val panel = createPanel()
        val input = panel.input
        select(panel, "a")
        @Suppress("UNCHECKED_CAST")
        fun promptShown(): Boolean = runInEdtAndGet {
            (input.area.getClientProperty(TextComponentEmptyText.STATUS_VISIBLE_FUNCTION) as Predicate<JTextComponent>).test(input.area)
        }
        assertFalse(runInEdtAndGet { input.canSubmit })
        // The prompt does not depend on the focus: it stays until something is typed.
        assertTrue(promptShown())

        runInEdtAndWait { input.text = "b" }
        assertTrue(runInEdtAndGet { input.canSubmit })
        assertFalse(promptShown())
        runInEdtAndWait {
            val button = input.submitButton
            button.dispatchEvent(MouseEvent(button, MouseEvent.MOUSE_CLICKED, 0, 0, 5, 5, 1, false, MouseEvent.BUTTON1))
        }
        assertEquals("- [ ] a\n- [ ] b\n", onDisk())
        assertEquals("", runInEdtAndGet { input.text })
    }

    fun testLineBreaksInTheInputBecomeSpaces() {
        load("- [ ] a\n")
        val panel = createPanel()
        select(panel, "a")
        submit(panel.input, "first line\nsecond line")
        assertEquals("- [ ] a\n- [ ] first line second line\n", onDisk())
    }

    fun testInputCreatesTheMissingFile() {
        runBlocking { service.reload(refresh = true) }
        // Nothing to select in a new file: the first entry is a section under the file's title.
        submit(createPanel().input, "first")
        assertEquals("# Checklist\n\n## first\n", onDisk())
    }

    fun testCreateButtonInEmptyViewCreatesFile() {
        runBlocking { service.reload(refresh = true) }
        val panel = createPanel()
        assertEquals("", dump(panel))
        runInEdtAndWait {
            val button = panel.createFileButton
            assertTrue(button.parent.isVisible)
            assertEquals("Create $file", button.text)
            button.doClick(0)
            assertFalse(button.parent.isVisible)
        }
        assertEquals("# Checklist\n", onDisk())
    }
}
