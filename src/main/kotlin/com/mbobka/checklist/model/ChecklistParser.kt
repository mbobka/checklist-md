package com.mbobka.checklist.model

/**
 * Extracts headings and GFM task items from Markdown text. Everything else (paragraphs, plain list items,
 * fenced code) is skipped but still counts when working out where an item's block ends.
 */
object ChecklistParser {
    internal val HEADING = Regex("""^( {0,3}(#{1,6})[ \t]+)(\[[xX]][ \t]+)?(.*?)((?:[ \t]+#+)?[ \t]*)$""")
    private val ITEM = Regex("""^([ \t]*)([-*+]|\d{1,9}[.)])[ \t]+\[([ xX])][ \t]+(.*)$""")
    private val FENCE = Regex("""^[ \t]*(`{3,}|~{3,})""")
    internal val LIST_ITEM = Regex("""^[ \t]*([-*+]|\d{1,9}[.)])[ \t]""")

    fun parse(text: String): Checklist {
        val lines = Lines(text)
        val root = SectionBuilder(0, "", -1)
        val sections = ArrayDeque(listOf(root))
        val open = ArrayDeque<ItemBuilder>()
        var lastNonBlank = -1
        var fence: String? = null

        // A non-blank line indented no deeper than an open item ends that item's block.
        fun closeItems(indent: Int) {
            while (open.isNotEmpty() && open.last().indent >= indent) open.removeLast().blockEnd = lastNonBlank + 1
        }

        for (i in 0 until lines.count) {
            if (lines.isBlank(i)) continue
            val line = lines.content(i)

            val fenceMatch = FENCE.find(line)
            if (fence != null) {
                val marker = fenceMatch?.groupValues?.get(1)
                if (marker != null && marker[0] == fence[0] && marker.length >= fence.length) fence = null
                lastNonBlank = i
                continue
            }

            val heading = HEADING.matchEntire(line)
            val item = if (heading == null) ITEM.matchEntire(line) else null
            when {
                heading != null -> {
                    closeItems(0)
                    val level = heading.groupValues[2].length
                    while (sections.last().level >= level) sections.removeLast()
                    val section = SectionBuilder(level, heading.groupValues[4].trim(), i, heading.groups[3] != null)
                    sections.last().children.add(section)
                    sections.addLast(section)
                }

                item != null -> {
                    val indentText = item.groupValues[1]
                    val indent = width(indentText)
                    closeItems(indent)
                    val textGroup = item.groups[4]!!
                    val itemText = textGroup.value.trimEnd()
                    val textStart = lines.start(i) + textGroup.range.first
                    val builder = ItemBuilder(
                        checked = item.groupValues[3] != " ",
                        text = itemText,
                        line = i,
                        indentText = indentText,
                        indent = indent,
                        marker = item.groupValues[2],
                        checkOffset = lines.start(i) + item.groups[3]!!.range.first,
                        textStart = textStart,
                        textEnd = textStart + itemText.length,
                        raw = line,
                    )
                    val parent = open.lastOrNull()
                    if (parent != null) parent.children.add(builder) else sections.last().children.add(builder)
                    open.addLast(builder)
                }

                else -> {
                    closeItems(width(line.takeWhile { it == ' ' || it == '\t' }))
                    if (fenceMatch != null) fence = fenceMatch.groupValues[1]
                }
            }
            lastNonBlank = i
        }
        closeItems(0)

        return Checklist(lines, root.children.map { it.build() })
    }

    /** Width of leading whitespace in columns: a tab advances to the next multiple of 4. */
    internal fun width(indent: String): Int {
        var column = 0
        for (c in indent) column = if (c == '\t') (column / 4 + 1) * 4 else column + 1
        return column
    }

    private sealed interface Builder {
        fun build(): Node
    }

    private class SectionBuilder(val level: Int, val title: String, val line: Int, val checked: Boolean = false) : Builder {
        val children = ArrayList<Builder>()
        override fun build(): Section = Section(level, title, line, children.map { it.build() }, checked)
    }

    private class ItemBuilder(
        val checked: Boolean,
        val text: String,
        val line: Int,
        val indentText: String,
        val indent: Int,
        val marker: String,
        val checkOffset: Int,
        val textStart: Int,
        val textEnd: Int,
        val raw: String,
    ) : Builder {
        val children = ArrayList<ItemBuilder>()
        var blockEnd = line + 1

        override fun build(): Item = Item(
            checked, text, line, indentText, indent, marker, checkOffset, textStart, textEnd, blockEnd, raw,
            children.map { it.build() },
        )
    }
}
