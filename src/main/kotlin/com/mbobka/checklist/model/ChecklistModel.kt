package com.mbobka.checklist.model

/** A heading or a task item, in document order. Line numbers are 0-based. */
sealed interface Node {
    val line: Int
    val children: List<Node>
}

data class Section(
    val level: Int,
    val title: String,
    override val line: Int,
    override val children: List<Node>,
    val checked: Boolean = false,
) : Node

data class Item(
    val checked: Boolean,
    val text: String,
    override val line: Int,
    /** Leading whitespace exactly as written, and its width in columns (a tab advances to the next multiple of 4). */
    val indentText: String,
    val indent: Int,
    /** List marker as written: `-`, `*`, `+`, `1.` or `1)`. */
    val marker: String,
    /** Offset of the character between the square brackets. */
    val checkOffset: Int,
    val textStart: Int,
    val textEnd: Int,
    /** First line after the item's block (continuation lines and nested content), trailing blank lines excluded. */
    val blockEnd: Int,
    /** The whole first line, used to detect that the document changed under a stale item. */
    val raw: String,
    override val children: List<Item>,
) : Node

/** Text split into lines; understands both `\n` and `\r\n`. A trailing terminator yields a final empty line. */
class Lines(val text: String) {
    private val starts: IntArray
    private val ends: IntArray

    init {
        val s = ArrayList<Int>()
        val e = ArrayList<Int>()
        var start = 0
        var i = 0
        while (i < text.length) {
            if (text[i] == '\n') {
                s.add(start)
                e.add(if (i > start && text[i - 1] == '\r') i - 1 else i)
                start = i + 1
            }
            i++
        }
        s.add(start)
        e.add(text.length)
        starts = s.toIntArray()
        ends = e.toIntArray()
    }

    val count: Int get() = starts.size

    /** Line terminator used for inserted lines. */
    val eol: String = if (text.contains("\r\n")) "\r\n" else "\n"

    fun start(line: Int): Int = starts[line]

    /** End of the line's content, terminator excluded. */
    fun end(line: Int): Int = ends[line]

    fun content(line: Int): String = text.substring(starts[line], ends[line])

    fun isBlank(line: Int): Boolean = (starts[line] until ends[line]).all { text[it] == ' ' || text[it] == '\t' }
}

class Checklist(val lines: Lines, val roots: List<Node>) {
    val text: String get() = lines.text

    /** All items, depth-first, in document order. */
    val items: List<Item> = buildList { roots.forEach { collect(it, this) } }

    /** The single leading heading names the document and is omitted from the tool window. */
    val documentTitle = (roots.singleOrNull() as? Section)?.takeIf { heading ->
        (0 until heading.line).all(lines::isBlank)
    }

    private val emptySections by lazy { sections.filter { it.children.isEmpty() && it !== documentTitle } }
    val total: Int get() = items.size + emptySections.size
    val done: Int get() = items.count { it.checked } + emptySections.count { it.checked }

    fun itemAt(line: Int): Item? = items.firstOrNull { it.line == line }

    /** The item parsed from the same line with the same content, or null if the document has changed there. */
    fun resolve(stale: Item): Item? = itemAt(stale.line)?.takeIf { it.raw == stale.raw }

    fun resolve(stale: Section): Section? =
        sections.firstOrNull { it.line == stale.line && it.title == stale.title && it.level == stale.level && it.checked == stale.checked }

    /** All headings, in document order. */
    val sections: List<Section> by lazy { sections() }

    /** Items sharing the parent of [item], including [item] itself. */
    fun siblingsOf(item: Item): List<Item> {
        fun search(nodes: List<Node>): List<Item>? {
            if (nodes.any { it === item }) return nodes.filterIsInstance<Item>()
            for (node in nodes) search(node.children)?.let { return it }
            return null
        }
        return search(roots) ?: emptyList()
    }

    /** The nodes [node] is nested in, outermost first: empty for a top-level node, null if it is not in this checklist. */
    fun ancestorsOf(node: Node): List<Node>? {
        fun search(nodes: List<Node>, path: List<Node>): List<Node>? {
            for (candidate in nodes) {
                if (candidate === node) return path
                search(candidate.children, path + candidate)?.let { return it }
            }
            return null
        }
        return search(roots, emptyList())
    }

    /** The item [item] is nested in, or null for an item directly under a heading or at the top. */
    fun parentOf(item: Item): Item? = ancestorsOf(item)?.lastOrNull() as? Item

    /** Line of the first heading after [section] at its level or above, where its block ends; null if it runs to the end. */
    fun sectionEnd(section: Section): Int? =
        sections.dropWhile { it !== section }.drop(1).firstOrNull { it.level <= section.level }?.line

    private fun sections(): List<Section> = buildList {
        fun walk(nodes: List<Node>) {
            for (node in nodes) if (node is Section) {
                add(node)
                walk(node.children)
            }
        }
        walk(roots)
    }

    private fun collect(node: Node, out: MutableList<Item>) {
        if (node is Item) out.add(node)
        node.children.forEach { collect(it, out) }
    }

    companion object {
        /** Number of items under [node] (the node itself included if it is an item) and how many are checked. */
        fun progress(node: Node): Pair<Int, Int> {
            var total = 0
            var done = 0
            fun walk(n: Node) {
                if (n is Item) {
                    total++
                    if (n.checked) done++
                } else if (n is Section && n.children.isEmpty()) {
                    total++
                    if (n.checked) done++
                }
                n.children.forEach(::walk)
            }
            walk(node)
            return done to total
        }
    }
}
