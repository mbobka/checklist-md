package com.mbobka.checklist.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChecklistEditsTest {
    private fun parse(text: String) = ChecklistParser.parse(text)

    private fun Checklist.item(text: String): Item = items.single { it.text == text }

    private fun Checklist.section(title: String): Section {
        fun find(nodes: List<Node>): Section? {
            for (node in nodes) {
                if (node is Section && node.title == title) return node
                find(node.children)?.let { return it }
            }
            return null
        }
        return find(roots)!!
    }

    /** Applies the edit and checks that the focus line holds the expected item. */
    private fun apply(checklist: Checklist, result: EditResult?, focusText: String? = null): String {
        val text = result!!.edit.applyTo(checklist.text)
        if (focusText != null) assertEquals(focusText, parse(text).itemAt(result.focusLine)?.text)
        return text
    }

    @Test
    fun toggleFlipsOnlyTheCheckbox() {
        val c = parse("- [ ] a\n- [X] b\n")
        assertEquals("- [x] a\n- [X] b\n", apply(c, ChecklistEdits.toggle(c.item("a")), "a"))
        assertEquals("- [ ] a\n- [ ] b\n", apply(c, ChecklistEdits.toggle(c.item("b")), "b"))
    }

    @Test
    fun renameReplacesTextAndKeepsTheRest() {
        val c = parse("  * [x] old text   \n")
        assertEquals("  * [x] new   \n", apply(c, ChecklistEdits.rename(c.item("old text"), " new\n"), "new"))
        assertNull(ChecklistEdits.rename(c.item("old text"), "  "))
        assertNull(ChecklistEdits.rename(c.item("old text"), "old text"))
    }

    @Test
    fun deleteRemovesTheWholeBlock() {
        val c = parse("- [ ] a\n  note\n  - [ ] a1\n\n- [ ] b\n")
        assertEquals("\n- [ ] b\n", apply(c, ChecklistEdits.delete(c, c.item("a"))))
        assertEquals("- [ ] a\n  note\n\n- [ ] b\n", apply(c, ChecklistEdits.delete(c, c.item("a1"))))
    }

    @Test
    fun deleteLastLineWithoutTrailingNewline() {
        val c = parse("- [ ] a\n- [ ] b")
        assertEquals("- [ ] a", apply(c, ChecklistEdits.delete(c, c.item("b"))))
        val single = parse("- [ ] only")
        assertEquals("", apply(single, ChecklistEdits.delete(single, single.item("only"))))
    }

    @Test
    fun addAfterKeepsIndentAndMarkerAndSkipsChildren() {
        val c = parse("# T\n  * [ ] a\n    * [ ] a1\n  * [ ] b\n")
        assertEquals(
            "# T\n  * [ ] a\n    * [ ] a1\n  * [ ] new\n  * [ ] b\n",
            apply(c, ChecklistEdits.addAfter(c, c.item("a"), "new"), "new"),
        )
    }

    @Test
    fun addAfterNumbersTheNextOrderedItem() {
        val c = parse("1. [ ] one\n")
        assertEquals("1. [ ] one\n2. [ ] two\n", apply(c, ChecklistEdits.addAfter(c, c.item("one"), "two"), "two"))
    }

    @Test
    fun addAfterLastLineWithoutTrailingNewline() {
        val c = parse("- [ ] a")
        assertEquals("- [ ] a\n- [ ] b\n", apply(c, ChecklistEdits.addAfter(c, c.item("a"), "b"), "b"))
    }

    @Test
    fun addChildToLeafAlignsWithParentText() {
        val c = parse("- [ ] a\n- [ ] b\n")
        assertEquals("- [ ] a\n  - [ ] kid\n- [ ] b\n", apply(c, ChecklistEdits.addChild(c, c.item("a"), "kid"), "kid"))
        val ordered = parse("1. [ ] a\n")
        assertEquals("1. [ ] a\n   - [ ] kid\n", apply(ordered, ChecklistEdits.addChild(ordered, ordered.item("a"), "kid"), "kid"))
    }

    @Test
    fun addChildGoesAfterExistingChildren() {
        val c = parse("- [ ] a\n    + [ ] a1\n- [ ] b\n")
        assertEquals(
            "- [ ] a\n    + [ ] a1\n    + [ ] a2\n- [ ] b\n",
            apply(c, ChecklistEdits.addChild(c, c.item("a"), "a2"), "a2"),
        )
    }

    @Test
    fun addToSectionAppendsAfterItsOwnItems() {
        val c = parse("# A\n- [ ] a\n\n## Sub\n- [ ] s\n# B\n")
        assertEquals(
            "# A\n- [ ] a\n- [ ] new\n\n## Sub\n- [ ] s\n# B\n",
            apply(c, ChecklistEdits.addToSection(c, c.section("A"), "new"), "new"),
        )
    }

    @Test
    fun addToEmptySectionSeparatesWithBlankLines() {
        val c = parse("# A\n# B\n")
        assertEquals("# A\n\n- [ ] new\n\n# B\n", apply(c, ChecklistEdits.addToSection(c, c.section("A"), "new"), "new"))

        val spaced = parse("# A\n\ntext\n")
        assertEquals("# A\n\n- [ ] new\n\ntext\n", apply(spaced, ChecklistEdits.addToSection(spaced, spaced.section("A"), "new"), "new"))

        val last = parse("# A\n")
        assertEquals("# A\n\n- [ ] new\n", apply(last, ChecklistEdits.addToSection(last, last.section("A"), "new"), "new"))

        val bare = parse("# A")
        assertEquals("# A\n\n- [ ] new\n", apply(bare, ChecklistEdits.addToSection(bare, bare.section("A"), "new"), "new"))
    }

    @Test
    fun addAtEnd() {
        val empty = parse("")
        assertEquals("- [ ] new\n", apply(empty, ChecklistEdits.addAtEnd(empty, "new"), "new"))

        val afterText = parse("Intro\n")
        assertEquals("Intro\n\n- [ ] new\n", apply(afterText, ChecklistEdits.addAtEnd(afterText, "new"), "new"))

        val afterItem = parse("- [ ] a\n\n\n")
        assertEquals("- [ ] a\n- [ ] new\n\n\n", apply(afterItem, ChecklistEdits.addAtEnd(afterItem, "new"), "new"))

        val noNewline = parse("- [ ] a")
        assertEquals("- [ ] a\n- [ ] new\n", apply(noNewline, ChecklistEdits.addAtEnd(noNewline, "new"), "new"))
    }

    @Test
    fun moveSwapsBlocksAndKeepsTheGap() {
        val c = parse("- [ ] a\n  - [ ] a1\n\n- [ ] b\n- [ ] c\n")
        assertEquals(
            "- [ ] b\n\n- [ ] a\n  - [ ] a1\n- [ ] c\n",
            apply(c, ChecklistEdits.move(c, c.item("a"), 1), "a"),
        )
        assertEquals(
            "- [ ] b\n\n- [ ] a\n  - [ ] a1\n- [ ] c\n",
            apply(c, ChecklistEdits.move(c, c.item("b"), -1), "b"),
        )
        assertEquals(
            "- [ ] a\n  - [ ] a1\n\n- [ ] c\n- [ ] b\n",
            apply(c, ChecklistEdits.move(c, c.item("c"), -1), "c"),
        )
    }

    @Test
    fun moveStopsAtTheEdgesAndAtForeignContent() {
        val c = parse("# A\n- [ ] a\ntext\n- [ ] b\n# B\n- [ ] c\n")
        assertNull(ChecklistEdits.move(c, c.item("a"), -1))
        assertNull(ChecklistEdits.move(c, c.item("a"), 1))
        assertNull(ChecklistEdits.move(c, c.item("b"), 1))
        assertNull(ChecklistEdits.move(c, c.item("c"), -1))
    }

    @Test
    fun moveWithoutTrailingNewline() {
        val c = parse("- [ ] a\n- [ ] b")
        assertEquals("- [ ] b\n- [ ] a", apply(c, ChecklistEdits.move(c, c.item("a"), 1), "a"))
    }

    @Test
    fun renameSectionKeepsLevelAndClosingHashes() {
        val c = parse("# Old\n- [ ] a\n## Sub ##\n")
        assertEquals("# New title\n- [ ] a\n## Sub ##\n", apply(c, ChecklistEdits.renameSection(c, c.section("Old"), " New\ntitle ")))
        assertEquals("# Old\n- [ ] a\n## Renamed ##\n", apply(c, ChecklistEdits.renameSection(c, c.section("Sub"), "Renamed")))
        assertNull(ChecklistEdits.renameSection(c, c.section("Old"), "Old"))
        assertNull(ChecklistEdits.renameSection(c, c.section("Old"), " "))
    }

    @Test
    fun addSectionAfterABlock() {
        val c = parse("# A\n- [ ] a\n## A1\n- [ ] x\n\n# B\n- [ ] b\n")
        // After A means after everything under it, A1 included.
        assertEquals(
            "# A\n- [ ] a\n## A1\n- [ ] x\n\n# New\n\n# B\n- [ ] b\n",
            apply(c, ChecklistEdits.addSection(c, c.section("A"), 1, "New")),
        )
        assertEquals(
            "# A\n- [ ] a\n## A1\n- [ ] x\n\n## New\n\n# B\n- [ ] b\n",
            apply(c, ChecklistEdits.addSection(c, c.section("A1"), 2, "New")),
        )
        val tight = parse("# A\n- [ ] a\n# B\n")
        assertEquals("# A\n- [ ] a\n\n# New\n\n# B\n", apply(tight, ChecklistEdits.addSection(tight, tight.section("A"), 1, "New")))
    }

    @Test
    fun addSectionAtTheEnd() {
        val c = parse("# A\n- [ ] a\n# B\n- [ ] b\n")
        val result = ChecklistEdits.addSection(c, c.section("B"), 1, "New")!!
        val text = result.edit.applyTo(c.text)
        assertEquals("# A\n- [ ] a\n# B\n- [ ] b\n\n# New\n", text)
        assertEquals("New", parse(text).sections.single { it.line == result.focusLine }.title)

        val empty = parse("")
        assertEquals("## First\n", apply(empty, ChecklistEdits.addSection(empty, null, 2, "First")))

        val noNewline = parse("- [ ] a")
        assertEquals("- [ ] a\n\n# New\n", apply(noNewline, ChecklistEdits.addSection(noNewline, null, 1, "New")))
        assertNull(ChecklistEdits.addSection(c, null, 1, "  "))
    }

    @Test
    fun deleteSectionTakesEverythingUnderIt() {
        val c = parse("# A\n- [ ] a\n\n# B\n- [ ] b\n## B1\n- [ ] x\n\n# C\n- [ ] c\n")
        assertEquals("# A\n- [ ] a\n\n# C\n- [ ] c\n", apply(c, ChecklistEdits.deleteSection(c, c.section("B"))))
        assertEquals("# A\n- [ ] a\n\n# B\n- [ ] b\n# C\n- [ ] c\n", apply(c, ChecklistEdits.deleteSection(c, c.section("B1"))))
        assertEquals("# A\n- [ ] a\n\n# B\n- [ ] b\n## B1\n- [ ] x\n", apply(c, ChecklistEdits.deleteSection(c, c.section("C"))))

        val only = parse("# Only\n- [ ] a\n")
        assertEquals("", apply(only, ChecklistEdits.deleteSection(only, only.section("Only"))))
    }

    @Test
    fun crlfIsPreserved() {
        val c = parse("- [ ] a\r\n- [ ] b\r\n")
        assertEquals("- [ ] a\r\n- [ ] new\r\n- [ ] b\r\n", apply(c, ChecklistEdits.addAfter(c, c.item("a"), "new"), "new"))
        assertEquals("- [ ] b\r\n- [ ] a\r\n", apply(c, ChecklistEdits.move(c, c.item("a"), 1), "a"))
        assertEquals("- [ ] b\r\n", apply(c, ChecklistEdits.delete(c, c.item("a")), "b"))
    }
}
