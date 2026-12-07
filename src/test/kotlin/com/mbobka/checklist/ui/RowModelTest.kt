package com.mbobka.checklist.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import com.mbobka.checklist.model.ChecklistParser
import com.mbobka.checklist.model.InlineMarkdown

class RowModelTest {
    private fun rows(text: String, state: RowState = RowState()): List<Row> =
        RowModel.build(ChecklistParser.parse(text).roots, state)

    private fun dump(rows: List<Row>): String {
        val out = StringBuilder()
        var card = -1
        for (row in rows) {
            if (row.card != card) {
                if (card >= 0) out.append("--\n")
                card = row.card
            }
            out.append(
                when (row) {
                    is Row.CardHeader -> "[${row.section.title} ${row.done}/${row.total}]" + if (row.collapsed) " +" else ""
                    is Row.SubHeader -> "  ".repeat(row.depth) + "## ${row.section.title} ${row.done}/${row.total}"
                    is Row.ItemRow -> "  ".repeat(row.depth) + (if (row.item.checked) "[x] " else "[ ] ") + InlineMarkdown.plain(row.item.text)
                    is Row.Fold -> "✓ ${row.count}" + if (row.expanded) " shown" else ""
                    is Row.NewItem -> "(new)"
                    is Row.NewSection -> "(new section)"
                },
            ).append('\n')
        }
        return out.toString().trimEnd()
    }

    private val sample = """
        # Release
        - [x] build
        - [ ] test
          - [x] unit
          - [ ] ui
        - [x] tag
          - [x] push

        # Docs
        - [ ] readme
    """.trimIndent()

    @Test
    fun headingsBecomeCardsAndCompletedItemsFold() {
        assertEquals(
            """
            [Release 4/6]
            [ ] test
              [ ] ui
            ✓ 4
            --
            [Docs 0/1]
            [ ] readme
            """.trimIndent(),
            dump(rows(sample)),
        )
    }

    @Test
    fun expandedFoldShowsCompletedItemsInPlace() {
        assertEquals(
            """
            [Release 4/6]
            [x] build
            [ ] test
              [x] unit
              [ ] ui
            [x] tag
              [x] push
            ✓ 4 shown
            --
            [Docs 0/1]
            [ ] readme
            """.trimIndent(),
            dump(rows(sample, RowState(expandedFolds = setOf("card:Release")))),
        )
    }

    @Test
    fun hideCompletedDropsThemAndTheFold() {
        assertEquals(
            """
            [Release 4/6]
            [ ] test
              [ ] ui
            --
            [Docs 0/1]
            [ ] readme
            """.trimIndent(),
            dump(rows(sample, RowState(hideCompleted = true, expandedFolds = setOf("card:Release")))),
        )
    }

    @Test
    fun collapsedCardShowsOnlyItsHeader() {
        assertEquals(
            "[Release 4/6] +\n--\n[Docs 0/1]\n[ ] readme",
            dump(rows(sample, RowState(collapsedCards = setOf("card:Release")))),
        )
    }

    @Test
    fun subheadingsStayInsideTheirCard() {
        val text = "# A\n- [ ] a\n## A1\n- [ ] x\n### A2\n- [ ] y\n# B\n- [ ] b\n"
        assertEquals(
            "[A 0/3]\n[ ] a\n## A1 0/2\n[ ] x\n  ## A2 0/1\n[ ] y\n--\n[B 0/1]\n[ ] b",
            dump(rows(text)),
        )
        val a1 = rows(text).filterIsInstance<Row.ItemRow>().single { it.item.text == "x" }
        assertEquals("A1", a1.section?.title)
    }

    @Test
    fun itemsOutsideHeadingsFormCardsWithoutHeader() {
        val text = "- [ ] a\n- [x] b\n# H\n- [ ] c\n"
        assertEquals("[ ] a\n✓ 1\n--\n[H 0/1]\n[ ] c", dump(rows(text)))
        assertEquals(null, rows(text).first().section)
    }

    @Test
    fun keysAreStableAndUnique() {
        val text = "# A\n- [ ] same\n- [ ] same\n# A\n- [ ] x\n"
        val keys = rows(text).map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(keys, rows(text).map { it.key })
    }
}
