package com.mbobka.checklist.ui

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.runBlocking
import com.mbobka.checklist.ChecklistService
import com.mbobka.checklist.ChecklistSettings
import com.mbobka.checklist.model.InlineMarkdown
import java.awt.Container
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.nio.file.Path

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
        assertEquals("- [x] a\n  - [ ] child\n- [ ] b\n", Files.readString(file))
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
        assertEquals("- [ ] a\n- [x] b\n", Files.readString(file))
    }

    fun testRemoveSelected() {
        load("- [ ] a\n- [ ] b\n")
        val panel = createPanel()
        select(panel, "a")
        runInEdtAndWait { panel.removeSelected() }
        assertEquals("- [ ] b\n", Files.readString(file))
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
        assertEquals("- [ ] $long\n- [ ] b\n", Files.readString(file))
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
        assertEquals("- [ ] a\n", Files.readString(file))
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
        assertEquals("- [ ] a\n  - [ ] a1\n- [ ] after a\n- [ ] b\n", Files.readString(file))

        runInEdtAndWait { panel.view.startInsert(indexOf(panel, "b"), nested = true) }
        runInEdtAndWait {
            panel.view.editorArea.text = "inside b"
            panel.view.commitEdit()
        }
        flush()
        assertEquals("- [ ] a\n  - [ ] a1\n- [ ] after a\n- [ ] b\n  - [ ] inside b\n", Files.readString(file))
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
        assertEquals("# A\n- [ ] a\n  - [ ] a1\n- [ ] first\n- [ ] second\n\n# B\n- [ ] b\n", Files.readString(file))
        assertEquals("", runInEdtAndGet { input.text })

        // A nested item gets a nested neighbour.
        select(panel, "a1")
        submit(input, "deep")
        assertEquals("# A\n- [ ] a\n  - [ ] a1\n  - [ ] deep\n- [ ] first\n- [ ] second\n\n# B\n- [ ] b\n", Files.readString(file))
    }

    fun testInputGoesToTheHiddenHeadingRatherThanItsLastSubsection() {
        load("# Root\n- [ ] a\n## Sub\n- [ ] s\n")
        val panel = createPanel()
        select(panel, "a")
        assertTrue(hint(panel), hint(panel).startsWith("Add to “Root”…"))
        submit(panel.input, "new")
        assertEquals("# Root\n- [ ] a\n- [ ] new\n## Sub\n- [ ] s\n", Files.readString(file))
    }

    fun testWithNothingSelectedTheInputAddsASection() {
        load("Intro\n")
        val panel = createPanel()
        assertTrue(hint(panel), hint(panel).startsWith("Enter a section title"))
        submit(panel.input, "  ")
        submit(panel.input, "First")
        assertEquals("Intro\n\n# First\n", Files.readString(file))
        // The new section is selected: the next entry is an item in it.
        assertTrue(hint(panel), hint(panel).startsWith("Add to “First”…"))
        submit(panel.input, "item")
        assertEquals("Intro\n\n# First\n\n- [ ] item\n", Files.readString(file))
    }

    fun testEmptySectionCanBeCompletedAndReopened() {
        load("# Root\n## Work\n### Review ###\n## Other\n")
        val panel = createPanel()
        val index = indexOf(panel, "Review")
        val pill = runInEdtAndGet { panel.view.pillBounds(index)!! }
        mouse(panel, MouseEvent.MOUSE_PRESSED, pill.centerX.toInt(), pill.centerY.toInt())
        mouse(panel, MouseEvent.MOUSE_CLICKED, pill.centerX.toInt(), pill.centerY.toInt())
        assertEquals("# Root\n## Work\n### [x] Review ###\n## Other\n", Files.readString(file))
        assertEquals("1 / 2", runInEdtAndGet { panel.countText })
        runInEdtAndWait { panel.toggleSelected() }
        assertEquals("# Root\n## Work\n### Review ###\n## Other\n", Files.readString(file))

        select(panel, "Other")
        runInEdtAndWait { panel.toggleSelected() }
        submit(panel.input, "task")
        assertEquals("# Root\n## Work\n### Review ###\n## Other\n\n- [ ] task\n", Files.readString(file))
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
        assertEquals("# Checklist\n- [ ] a\n\n## Later\n", Files.readString(file))
        assertEquals("[ ] a\n--\n[Later 0/1]", dump(panel))
    }

    fun testSelectedSectionGetsItems() {
        load("# A\n- [ ] a\n\n# B\n- [ ] b\n")
        val panel = createPanel()
        select(panel, "A")
        assertTrue(hint(panel), hint(panel).startsWith("Add to “A”…"))
        submit(panel.input, "x")
        assertEquals("# A\n- [ ] a\n- [ ] x\n\n# B\n- [ ] b\n", Files.readString(file))
    }

    fun testRemoveSection() {
        load("# A\n- [ ] a\n\n# Empty\n# B\n- [ ] b\n")
        val panel = createPanel()
        select(panel, "A")
        var asked = 0
        runInEdtAndWait { panel.removeSelected { _, items -> asked = items; false } }
        assertEquals(1, asked)
        assertEquals("# A\n- [ ] a\n\n# Empty\n# B\n- [ ] b\n", Files.readString(file))

        runInEdtAndWait { panel.removeSelected { _, _ -> true } }
        assertEquals("# Empty\n# B\n- [ ] b\n", Files.readString(file))

        // A section without items goes without asking.
        select(panel, "Empty")
        runInEdtAndWait { panel.removeSelected { _, _ -> fail("asked about an empty section"); false } }
        assertEquals("# B\n- [ ] b\n", Files.readString(file))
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
        assertEquals("# A\n- [ ] a\n- [ ] x\n## Sub\n- [ ] s\n# B\n", Files.readString(file))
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
        assertEquals("# New name\n- [ ] a\n# B\n- [ ] b\n", Files.readString(file))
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
        assertEquals("# A\n- [ ] a\n\n# Between\n\n# B\n- [ ] b\n", Files.readString(file))
    }

    fun testInputIsSeveralLinesTall() {
        load("- [ ] a\n")
        val panel = createPanel()
        val height = runInEdtAndGet { panel.input.preferredSize.height }
        val line = runInEdtAndGet { panel.input.area.getFontMetrics(panel.input.area.font).height }
        assertTrue("input should show at least three lines: $height px for $line px lines", height >= 3 * line)
        assertTrue("input should not exceed four lines plus padding: $height px", height < 6 * line)
    }

    fun testLineBreaksInTheInputBecomeSpaces() {
        load("- [ ] a\n")
        val panel = createPanel()
        select(panel, "a")
        submit(panel.input, "first line\nsecond line")
        assertEquals("- [ ] a\n- [ ] first line second line\n", Files.readString(file))
    }

    fun testInputCreatesTheMissingFile() {
        runBlocking { service.reload(refresh = true) }
        // Nothing to select in a new file: the first entry is a section under the file's title.
        submit(createPanel().input, "first")
        assertEquals("# Checklist\n\n## first\n", Files.readString(file))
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
        assertEquals("# Checklist\n", Files.readString(file))
    }
}
