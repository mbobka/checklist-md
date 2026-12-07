package com.mbobka.checklist.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChecklistParserTest {
    /** Renders the tree as indented lines: `# title`, `[x] text`. */
    private fun dump(text: String): String {
        val out = StringBuilder()
        fun walk(node: Node, depth: Int) {
            out.append("  ".repeat(depth))
            when (node) {
                is Section -> out.append("#".repeat(node.level)).append(' ').append(node.title)
                is Item -> out.append(if (node.checked) "[x] " else "[ ] ").append(node.text)
            }
            out.append('\n')
            node.children.forEach { walk(it, depth + 1) }
        }
        ChecklistParser.parse(text).roots.forEach { walk(it, 0) }
        return out.toString()
    }

    @Test
    fun headingsGroupItems() {
        val text = """
            # Release
            - [x] build
            - [ ] test

            ## Docs
            * [X] readme
            # Later
            + [ ] cleanup
        """.trimIndent()
        assertEquals(
            """
            # Release
              [x] build
              [ ] test
              ## Docs
                [x] readme
            # Later
              [ ] cleanup

            """.trimIndent(),
            dump(text),
        )
    }

    @Test
    fun itemsNestByIndent() {
        val text = """
            - [ ] a
              - [ ] a1
                - [x] a1x
              - [ ] a2
            - [ ] b
        """.trimIndent()
        assertEquals(
            """
            [ ] a
              [ ] a1
                [x] a1x
              [ ] a2
            [ ] b

            """.trimIndent(),
            dump(text),
        )
    }

    @Test
    fun orderedMarkersAndTabs() {
        val checklist = ChecklistParser.parse("1. [ ] one\n\t2) [x] two\n")
        val one = checklist.items[0]
        val two = checklist.items[1]
        assertEquals("1.", one.marker)
        assertEquals("2)", two.marker)
        assertEquals(4, two.indent)
        assertEquals(listOf(two), one.children)
    }

    @Test
    fun plainTextAndPlainBulletsAreSkipped() {
        val text = """
            Intro paragraph.

            - plain bullet
              - [ ] nested task
            - [] not a task
            - [ ]
            -[ ] not a task either
        """.trimIndent()
        assertEquals("[ ] nested task\n", dump(text))
    }

    @Test
    fun fencedCodeIsIgnored() {
        val text = """
            - [ ] real
            ```
            - [ ] in code
            # not a heading
            ```
            ~~~~
            - [ ] also code
            ```
            ~~~~
            - [x] after
        """.trimIndent()
        assertEquals("[ ] real\n[x] after\n", dump(text))
    }

    @Test
    fun closingHashesAreStripped() {
        assertEquals("## Title\n", dump("## Title ##\n"))
    }

    @Test
    fun offsetsPointIntoTheText() {
        val text = "# T\r\n  - [x] hello world  \r\n"
        val item = ChecklistParser.parse(text).items.single()
        assertEquals('x', text[item.checkOffset])
        assertEquals("hello world", text.substring(item.textStart, item.textEnd))
        assertEquals("hello world", item.text)
        assertEquals("  ", item.indentText)
        assertEquals(1, item.line)
    }

    @Test
    fun blockCoversContinuationAndChildrenButNotTrailingBlanks() {
        val text = """
            - [ ] a
              more about a

              - [ ] child

            - [ ] b
            text
        """.trimIndent()
        val checklist = ChecklistParser.parse(text)
        val a = checklist.items[0]
        val child = checklist.items[1]
        val b = checklist.items[2]
        assertEquals(0, a.line)
        assertEquals(4, a.blockEnd)
        assertEquals(4, child.blockEnd)
        assertEquals(5, b.line)
        assertEquals(6, b.blockEnd)
    }

    @Test
    fun paragraphEndsTheListSoDeeperItemStartsOver() {
        val text = """
            - [ ] a
            text
              - [ ] c
        """.trimIndent()
        val checklist = ChecklistParser.parse(text)
        assertEquals(2, checklist.roots.size)
        assertTrue(checklist.items[0].children.isEmpty())
    }

    @Test
    fun progressCountsNestedItems() {
        val checklist = ChecklistParser.parse("# A\n- [x] a\n  - [ ] b\n## B\n- [x] c\n")
        assertEquals(3, checklist.total)
        assertEquals(2, checklist.done)
        assertEquals(2 to 3, Checklist.progress(checklist.roots.single()))
    }

    @Test
    fun resolveDetectsChangedLines() {
        val old = ChecklistParser.parse("- [ ] a\n- [ ] b\n")
        val same = ChecklistParser.parse("- [ ] a\n- [x] b\n")
        assertEquals(same.items[0], same.resolve(old.items[0]))
        assertFalse(same.resolve(old.items[1]) != null)
    }

    @Test
    fun emptyText() {
        val checklist = ChecklistParser.parse("")
        assertTrue(checklist.roots.isEmpty())
        assertEquals(0, checklist.total)
    }
}
