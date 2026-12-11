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

    /** Applies the edit and checks that the focus line holds the heading [title]. */
    private fun applyFocusingSection(checklist: Checklist, result: EditResult?, title: String): String {
        val text = result!!.edit.applyTo(checklist.text)
        assertEquals(title, parse(text).sections.singleOrNull { it.line == result.focusLine }?.title)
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
    fun moveItemTakesItsBlockToTheDepthAndMarkerOfTheNewPlace() {
        val c = parse("# A\n- [ ] a\n  - [ ] a1\n- [ ] b\n# B\n* [ ] c\n  * [ ] c1\n")
        assertEquals(
            "# A\n- [ ] b\n# B\n* [ ] c\n  * [ ] c1\n  * [ ] a\n    - [ ] a1\n",
            apply(c, ChecklistEdits.moveItem(c, c.item("a"), ItemPlace.After(c.item("c1"))), "a"),
        )
        assertEquals(
            "# A\n- [ ] a\n  - [ ] b\n  - [ ] a1\n# B\n* [ ] c\n  * [ ] c1\n",
            apply(c, ChecklistEdits.moveItem(c, c.item("b"), ItemPlace.Before(c.item("a1"))), "b"),
        )
    }

    @Test
    fun moveItemToASectionGoesFirstInIt() {
        val c = parse("# A\n- [ ] a\n# B\n- [ ] b\n")
        assertEquals("# A\n# B\n- [ ] a\n- [ ] b\n", apply(c, ChecklistEdits.moveItem(c, c.item("a"), ItemPlace.SectionStart(c.section("B"))), "a"))
    }

    @Test
    fun moveItemIntoACompletedEmptySectionReopensIt() {
        val c = parse("# A\n- [ ] a\n- [ ] b\n\n# [x] Done\n\n# C\n")
        assertEquals(
            "# A\n- [ ] a\n\n# Done\n\n- [ ] b\n\n# C\n",
            apply(c, ChecklistEdits.moveItem(c, c.item("b"), ItemPlace.SectionStart(c.section("Done"))), "b"),
        )
    }

    @Test
    fun moveItemRefusesItsOwnBlockAndItsOwnPlace() {
        val c = parse("1. [ ] a\n   - [ ] a1\n2. [ ] b\n")
        assertNull(ChecklistEdits.moveItem(c, c.item("a"), ItemPlace.Before(c.item("a1"))))
        assertNull(ChecklistEdits.moveItem(c, c.item("a"), ItemPlace.After(c.item("a1"))))
        // Where it already is: not even renumbered.
        assertNull(ChecklistEdits.moveItem(c, c.item("a"), ItemPlace.Before(c.item("b"))))
        assertNull(ChecklistEdits.moveItem(c, c.item("b"), ItemPlace.After(c.item("a"))))
    }

    @Test
    fun moveItemLeavesNoDoubleBlankLine() {
        val c = parse("# A\n\n- [ ] x\n\n# B\n- [ ] b\n")
        assertEquals("# A\n\n# B\n- [ ] b\n- [ ] x\n", apply(c, ChecklistEdits.moveItem(c, c.item("x"), ItemPlace.After(c.item("b"))), "x"))
    }

    @Test
    fun moveItemKeepsLineEndings() {
        val bare = parse("- [ ] a\n- [ ] b")
        assertEquals("- [ ] b\n- [ ] a", apply(bare, ChecklistEdits.moveItem(bare, bare.item("a"), ItemPlace.After(bare.item("b"))), "a"))
        val crlf = parse("# A\r\n- [ ] a\r\n- [ ] b\r\n")
        assertEquals(
            "# A\r\n- [ ] b\r\n- [ ] a\r\n",
            apply(crlf, ChecklistEdits.moveItem(crlf, crlf.item("b"), ItemPlace.Before(crlf.item("a"))), "b"),
        )
    }

    @Test
    fun indentNestsInThePreviousItem() {
        val c = parse("- [ ] a\n  - [ ] a1\n- [ ] b\n  - [ ] b1\n- [ ] c\n")
        assertEquals("- [ ] a\n  - [ ] a1\n  - [ ] b\n    - [ ] b1\n- [ ] c\n", apply(c, ChecklistEdits.indent(c, c.item("b")), "b"))
        assertNull(ChecklistEdits.indent(c, c.item("a")))
        assertNull(ChecklistEdits.indent(c, c.item("a1")))

        val leaf = parse("1. [ ] a\n2. [ ] b\n")
        assertEquals("1. [ ] a\n   2. [ ] b\n", apply(leaf, ChecklistEdits.indent(leaf, leaf.item("b")), "b"))

        val apart = parse("- [ ] a\ntext\n- [ ] b\n")
        assertNull(ChecklistEdits.indent(apart, apart.item("b")))
    }

    @Test
    fun outdentPutsTheItemAfterItsParent() {
        val c = parse("- [ ] a\n  - [ ] a1\n    - [ ] deep\n  - [ ] a2\n- [ ] b\n")
        // The other nested items stay where they are.
        assertEquals("- [ ] a\n  - [ ] a2\n- [ ] a1\n  - [ ] deep\n- [ ] b\n", apply(c, ChecklistEdits.outdent(c, c.item("a1")), "a1"))
        assertEquals("- [ ] a\n  - [ ] a1\n    - [ ] deep\n- [ ] a2\n- [ ] b\n", apply(c, ChecklistEdits.outdent(c, c.item("a2")), "a2"))
        assertNull(ChecklistEdits.outdent(c, c.item("a")))
    }

    @Test
    fun itemSplitOffAfterASectionTakesItsNestedItems() {
        val c = parse("# A\n- [ ] a\n- [ ] big\n  - [ ] part 1\n    - [ ] detail\n  - [x] part 2\n- [ ] c\n\n# B\n- [ ] b\n")
        assertEquals(
            "# A\n- [ ] a\n- [ ] c\n\n# big\n\n- [ ] part 1\n  - [ ] detail\n- [x] part 2\n\n# B\n- [ ] b\n",
            applyFocusingSection(c, ChecklistEdits.itemToSection(c, c.item("big"), SectionPlace.After(c.section("A"))), "big"),
        )

        val last = parse("# A\n- [ ] a\n# B\n- [ ] x\n")
        assertEquals(
            "# A\n- [ ] a\n# B\n\n# x\n",
            applyFocusingSection(last, ChecklistEdits.itemToSection(last, last.item("x"), SectionPlace.After(last.section("B"))), "x"),
        )
    }

    @Test
    fun itemSplitOffBeforeASectionTakesItsLevel() {
        val c = parse("# A\n- [ ] a\n# B\n- [ ] x\n  - [ ] x1\n")
        assertEquals(
            "# x\n\n- [ ] x1\n\n# A\n- [ ] a\n# B\n",
            applyFocusingSection(c, ChecklistEdits.itemToSection(c, c.item("x"), SectionPlace.Before(c.section("A"))), "x"),
        )
        val above = parse("- [ ] a\n- [ ] b\n# X\n")
        assertEquals(
            "- [ ] b\n\n# a\n\n# X\n",
            applyFocusingSection(above, ChecklistEdits.itemToSection(above, above.item("a"), SectionPlace.Before(above.section("X"))), "a"),
        )
    }

    @Test
    fun itemSplitOffUnderTheTitleBecomesACardAndADoneLeafStaysDone() {
        val c = parse("# Checklist\n- [ ] a\n- [x] done\n\n## Later\n- [ ] l\n")
        assertEquals(
            "# Checklist\n- [ ] a\n\n## [x] done\n\n## Later\n- [ ] l\n",
            applyFocusingSection(c, ChecklistEdits.itemToSection(c, c.item("done"), SectionPlace.Before(c.section("Later"))), "done"),
        )
        // Next to the title it would be a second title.
        assertNull(ChecklistEdits.itemToSection(c, c.item("a"), SectionPlace.Before(c.section("Checklist"))))
    }

    @Test
    fun mergeIntoTurnsTheSectionIntoAnItemOfTheTarget() {
        val c = parse("# A\n- [ ] a\n\n# B\n- [ ] b1\n- [x] b2\n\n# C\n")
        assertEquals(
            "# A\n- [ ] a\n- [ ] B\n  - [ ] b1\n  - [x] b2\n\n# C\n",
            apply(c, ChecklistEdits.mergeInto(c, c.section("B"), c.section("A")), "B"),
        )
        // Into a section further down, which has no items of its own yet.
        assertEquals(
            "# B\n- [ ] b1\n- [x] b2\n\n# C\n\n- [ ] A\n  - [ ] a\n",
            apply(c, ChecklistEdits.mergeInto(c, c.section("A"), c.section("C")), "A"),
        )
        assertNull(ChecklistEdits.mergeInto(c, c.section("B"), c.section("B")))
    }

    @Test
    fun mergeIntoTakesSubsectionsToTheEndOfTheTarget() {
        val c = parse("# S\n- [ ] s\n## S1\n- [ ] x\n# T\n- [ ] t\n## T1\n")
        assertEquals(
            "# T\n- [ ] t\n- [ ] S\n  - [ ] s\n## T1\n\n## S1\n- [ ] x\n",
            apply(c, ChecklistEdits.mergeInto(c, c.section("S"), c.section("T")), "S"),
        )
        // Into its parent: the subsections keep their depth below it.
        val nested = parse("# A\n## A1\n- [ ] x\n### Deep\n- [ ] d\n## A2\n# Z\n")
        assertEquals(
            "# A\n\n- [ ] A1\n  - [ ] x\n\n## A2\n\n## Deep\n- [ ] d\n\n# Z\n",
            apply(nested, ChecklistEdits.mergeInto(nested, nested.section("A1"), nested.section("A")), "A1"),
        )
    }

    @Test
    fun mergeIntoReopensACompletedEmptySectionButNeverTargetsTheTitleOrItsOwnPart() {
        val c = parse("# Root\n## [x] Done\n## Next\n- [ ] n\n")
        assertEquals(
            "# Root\n## Done\n\n- [ ] Next\n  - [ ] n\n",
            apply(c, ChecklistEdits.mergeInto(c, c.section("Next"), c.section("Done")), "Next"),
        )
        assertNull(ChecklistEdits.mergeInto(c, c.section("Next"), c.section("Root")))
        val nested = parse("# A\n## A1\n# B\n")
        assertNull(ChecklistEdits.mergeInto(nested, nested.section("A"), nested.section("A1")))
    }

    @Test
    fun moveSectionBeforeAndAfterOthers() {
        val c = parse("# A\n- [ ] a\n\n# B\n- [ ] b\n## B1\n- [ ] x\n\n# C\n- [ ] c\n")
        assertEquals(
            "# B\n- [ ] b\n## B1\n- [ ] x\n\n# A\n- [ ] a\n\n# C\n- [ ] c\n",
            applyFocusingSection(c, ChecklistEdits.moveSection(c, c.section("B"), SectionPlace.Before(c.section("A"))), "B"),
        )
        assertEquals(
            "# B\n- [ ] b\n## B1\n- [ ] x\n\n# C\n- [ ] c\n\n# A\n- [ ] a\n",
            applyFocusingSection(c, ChecklistEdits.moveSection(c, c.section("A"), SectionPlace.After(c.section("C"))), "A"),
        )
        // Next to a subsection it becomes one.
        assertEquals(
            "# A\n- [ ] a\n\n# B\n- [ ] b\n\n## C\n- [ ] c\n\n## B1\n- [ ] x\n",
            applyFocusingSection(c, ChecklistEdits.moveSection(c, c.section("C"), SectionPlace.Before(c.section("B1"))), "C"),
        )
        assertNull(ChecklistEdits.moveSection(c, c.section("B"), SectionPlace.Before(c.section("B1"))))
        assertNull(ChecklistEdits.moveSection(c, c.section("B"), SectionPlace.After(c.section("A"))))
    }

    @Test
    fun moveSectionShiftsItsSubsections() {
        val c = parse("# A\n## A1\n- [ ] a\n# B\n## B1\n### B2\n")
        assertEquals(
            "# A\n## A1\n- [ ] a\n\n## B\n### B1\n#### B2\n",
            applyFocusingSection(c, ChecklistEdits.moveSection(c, c.section("B"), SectionPlace.After(c.section("A1"))), "B"),
        )
    }

    @Test
    fun removeCompletedTakesFinishedBlocksAndSections() {
        val c = parse(
            "# A\n- [x] done\n  - [x] sub\n- [ ] open\n  - [x] half\n- [x] parent\n  - [ ] child\n\n" +
                "## [x] Empty\nnotes\n\n## Other\n- [x] o\n",
        )
        assertEquals(5, ChecklistEdits.completed(c).sumOf { Checklist.progress(it).second })
        assertEquals(
            "# A\n- [ ] open\n- [x] parent\n  - [ ] child\n\n## Other\n",
            apply(c, ChecklistEdits.removeCompleted(c)),
        )
        assertEquals(
            "# A\n- [x] done\n  - [x] sub\n- [ ] open\n  - [x] half\n- [x] parent\n  - [ ] child\n\n## [x] Empty\nnotes\n\n## Other\n",
            apply(c, ChecklistEdits.removeCompleted(c, c.section("Other"))),
        )
        assertNull(ChecklistEdits.removeCompleted(parse("- [ ] a\n")))
        // A completed title of the file is not a task, and stays.
        assertNull(ChecklistEdits.removeCompleted(parse("# [x] Title\n")))
    }

    @Test
    fun crlfIsPreserved() {
        val c = parse("- [ ] a\r\n- [ ] b\r\n")
        assertEquals("- [ ] a\r\n- [ ] new\r\n- [ ] b\r\n", apply(c, ChecklistEdits.addAfter(c, c.item("a"), "new"), "new"))
        assertEquals("- [ ] b\r\n- [ ] a\r\n", apply(c, ChecklistEdits.move(c, c.item("a"), 1), "a"))
        assertEquals("- [ ] b\r\n", apply(c, ChecklistEdits.delete(c, c.item("a")), "b"))
    }
}
