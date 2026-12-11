package com.mbobka.checklist.model

/** Replace `[start, end)` of the text with [replacement]. */
data class TextEdit(val start: Int, val end: Int, val replacement: String) {
    fun applyTo(text: String): String = text.substring(0, start) + replacement + text.substring(end)
}

/** An edit plus the line (in the edited text) of the item that should be selected afterwards. */
data class EditResult(val edit: TextEdit, val focusLine: Int)

/** Where [ChecklistEdits.moveItem] puts an item. */
sealed interface ItemPlace {
    /** Right before [item], as its sibling. */
    data class Before(val item: Item) : ItemPlace

    /** Right after the block of [item], as its sibling. */
    data class After(val item: Item) : ItemPlace

    /** After everything in the block of [item], as its last nested item. */
    data class LastChildOf(val item: Item) : ItemPlace

    /** First among the items directly under [section]. */
    data class SectionStart(val section: Section) : ItemPlace
}

/** Where [ChecklistEdits.moveSection] puts a heading with its block: next to [section], at its level. */
sealed interface SectionPlace {
    val section: Section

    data class Before(override val section: Section) : SectionPlace

    data class After(override val section: Section) : SectionPlace
}

/**
 * Pure text edits for a parsed checklist. Items and sections passed in must come from the same [Checklist].
 * Functions return null when there is nothing to do.
 */
object ChecklistEdits {
    private const val DEFAULT_MARKER = "-"

    fun toggleSection(checklist: Checklist, section: Section): EditResult? {
        if (section.children.isNotEmpty()) return null
        val lines = checklist.lines
        val match = ChecklistParser.HEADING.matchEntire(lines.content(section.line)) ?: return null
        val start = lines.start(section.line) + match.groupValues[1].length
        val marker = match.groupValues[3]
        return EditResult(TextEdit(start, start + marker.length, if (section.checked) "" else "[x] "), section.line)
    }

    fun toggle(item: Item): EditResult =
        EditResult(TextEdit(item.checkOffset, item.checkOffset + 1, if (item.checked) " " else "x"), item.line)

    fun rename(item: Item, newText: String): EditResult? {
        val text = sanitize(newText)
        if (text.isEmpty() || text == item.text) return null
        return EditResult(TextEdit(item.textStart, item.textEnd, text), item.line)
    }

    /** Removes the item together with its continuation lines and nested items. */
    fun delete(checklist: Checklist, item: Item): EditResult {
        val lines = checklist.lines
        val edit = if (item.blockEnd < lines.count) {
            TextEdit(lines.start(item.line), lines.start(item.blockEnd), "")
        } else {
            // The block runs to the end of the text: drop the terminator of the preceding line instead.
            TextEdit(if (item.line > 0) lines.end(item.line - 1) else 0, lines.text.length, "")
        }
        return EditResult(edit, item.line)
    }

    /** Adds a sibling right after [item]'s block. */
    fun addAfter(checklist: Checklist, item: Item, text: String): EditResult? {
        val clean = sanitize(text).ifEmpty { return null }
        return insert(checklist.lines, item.blockEnd, listOf(itemLine(item.indentText, nextMarker(item.marker), clean)), 0)
    }

    /** Adds a nested item as the last child of [item]. */
    fun addChild(checklist: Checklist, item: Item, text: String): EditResult? {
        val clean = sanitize(text).ifEmpty { return null }
        val last = item.children.lastOrNull() ?: return insert(
            checklist.lines,
            item.blockEnd,
            listOf(
                itemLine(
                    item.indentText + " ".repeat(item.marker.length + 1),
                    if (item.marker.length == 1) item.marker else DEFAULT_MARKER,
                    clean,
                ),
            ),
            0,
        )
        return addAfter(checklist, last, clean)
    }

    /** Adds an item after the last item that sits directly under [section], or right below the heading. */
    fun addToSection(checklist: Checklist, section: Section, text: String): EditResult? {
        val clean = sanitize(text).ifEmpty { return null }
        section.children.filterIsInstance<Item>().lastOrNull()?.let { return addAfter(checklist, it, clean) }

        val lines = checklist.lines
        var at = section.line + 1
        val newLines = ArrayList<String>()
        if (at < lines.count && lines.isBlank(at)) at++ else newLines.add("")
        val focus = newLines.size
        newLines.add(itemLine("", DEFAULT_MARKER, clean))
        if (at < lines.count && !lines.isBlank(at)) newLines.add("")
        val insertion = insert(lines, at, newLines, focus)
        if (!section.checked || section.children.isNotEmpty()) return insertion
        // Adding the first task reopens a completed section in the same undoable edit.
        val uncheck = toggleSection(checklist, section)!!.edit
        val between = checklist.text.substring(uncheck.end, insertion.edit.start)
        return insertion.copy(edit = TextEdit(uncheck.start, insertion.edit.end, between + insertion.edit.replacement))
    }

    /** Adds a top-level item after the last non-blank line of the text. */
    fun addAtEnd(checklist: Checklist, text: String): EditResult? {
        val clean = sanitize(text).ifEmpty { return null }
        val lines = checklist.lines
        val last = (lines.count - 1 downTo 0).firstOrNull { !lines.isBlank(it) }
        val newLines = ArrayList<String>()
        if (last != null && !ChecklistParser.LIST_ITEM.containsMatchIn(lines.content(last))) newLines.add("")
        val focus = newLines.size
        newLines.add(itemLine("", DEFAULT_MARKER, clean))
        return insert(lines, (last ?: -1) + 1, newLines, focus)
    }

    /** Changes the text of a heading, keeping its level and any closing hashes. */
    fun renameSection(checklist: Checklist, section: Section, newTitle: String): EditResult? {
        val title = sanitize(newTitle)
        if (title.isEmpty() || title == section.title) return null
        val lines = checklist.lines
        val match = ChecklistParser.HEADING.matchEntire(lines.content(section.line)) ?: return null
        val group = match.groups[4]!!
        val start = lines.start(section.line) + group.range.first
        return EditResult(TextEdit(start, start + group.value.length, title), section.line)
    }

    /**
     * Adds a heading of [level] right after the block of [after] (its items and deeper headings), or at the end
     * of the text when [after] is null. Blank lines keep it apart from what surrounds it.
     */
    fun addSection(checklist: Checklist, after: Section?, level: Int, title: String): EditResult? {
        val clean = sanitize(title).ifEmpty { return null }
        val heading = "#".repeat(level.coerceIn(1, 6)) + " " + clean
        val lines = checklist.lines
        val next = after?.let(checklist::sectionEnd)
        if (next == null) {
            val last = (lines.count - 1 downTo 0).firstOrNull { !lines.isBlank(it) }
            val newLines = if (last == null) listOf(heading) else listOf("", heading)
            return insert(lines, (last ?: -1) + 1, newLines, newLines.lastIndex)
        }
        val newLines = ArrayList<String>()
        if (next > 0 && !lines.isBlank(next - 1)) newLines.add("")
        val focus = newLines.size
        newLines.add(heading)
        newLines.add("")
        return insert(lines, next, newLines, focus)
    }

    /** Removes a heading with everything under it: its items and deeper headings, up to the next heading of its level. */
    fun deleteSection(checklist: Checklist, section: Section): EditResult {
        val lines = checklist.lines
        val next = checklist.sectionEnd(section)
        val edit = if (next != null) {
            TextEdit(lines.start(section.line), lines.start(next), "")
        } else {
            // The block runs to the end: cut from the end of the last line before it, keeping the final line break.
            val previous = (section.line - 1 downTo 0).firstOrNull { !lines.isBlank(it) }
            if (previous == null) {
                TextEdit(0, lines.text.length, "")
            } else {
                TextEdit(lines.end(previous), lines.text.length, if (lines.text.endsWith("\n")) lines.eol else "")
            }
        }
        return EditResult(edit, section.line)
    }

    /** Swaps [item] with its previous ([delta] = -1) or next ([delta] = 1) sibling. */
    fun move(checklist: Checklist, item: Item, delta: Int): EditResult? {
        val siblings = checklist.siblingsOf(item)
        val index = siblings.indexOfFirst { it === item }
        val other = siblings.getOrNull(index + delta) ?: return null
        if (index < 0 || other.indent != item.indent) return null
        val (first, second) = if (delta < 0) other to item else item to other

        val lines = checklist.lines
        // Anything but blank lines between the two blocks belongs to neither; do not shuffle it around.
        if ((first.blockEnd until second.line).any { !lines.isBlank(it) }) return null

        fun slice(from: Int, to: Int) = (from until to).map(lines::content)
        val firstBlock = slice(first.line, first.blockEnd)
        val gap = slice(first.blockEnd, second.line)
        val secondBlock = slice(second.line, second.blockEnd)

        val edit = TextEdit(
            lines.start(first.line),
            lines.end(second.blockEnd - 1),
            (secondBlock + gap + firstBlock).joinToString(lines.eol),
        )
        val focus = if (delta < 0) first.line else first.line + secondBlock.size + gap.size
        return EditResult(edit, focus)
    }

    /**
     * Moves [item] with its nested items and continuation lines to [place], re-indented to its new depth; the item
     * takes the list marker of its new neighbour. Null when the place is inside the item or nothing would change.
     */
    fun moveItem(checklist: Checklist, item: Item, place: ItemPlace): EditResult? {
        val lines = checklist.lines
        fun inside(other: Item) = other.line in item.line until item.blockEnd
        val at: Int
        val indent: String
        val marker: String
        var separate = false
        var reopen: Section? = null
        when (place) {
            is ItemPlace.Before -> {
                if (inside(place.item)) return null
                at = place.item.line
                indent = place.item.indentText
                marker = place.item.marker
            }

            is ItemPlace.After -> {
                if (inside(place.item)) return null
                at = place.item.blockEnd
                indent = place.item.indentText
                marker = nextMarker(place.item.marker)
            }

            is ItemPlace.LastChildOf -> {
                val parent = place.item
                if (inside(parent)) return null
                val last = parent.children.lastOrNull { it !== item }
                at = parent.blockEnd
                indent = last?.indentText ?: (parent.indentText + " ".repeat(parent.marker.length + 1))
                marker = last?.let { nextMarker(it.marker) } ?: item.marker
            }

            is ItemPlace.SectionStart -> {
                // Items come before the subsections, so the first child is an item if the section has any.
                (place.section.children.firstOrNull() as? Item)?.let { return moveItem(checklist, item, ItemPlace.Before(it)) }
                at = place.section.line + 1
                indent = ""
                marker = item.marker
                separate = true
                if (place.section.checked && place.section.children.isEmpty()) reopen = place.section
            }
        }
        // Put back where it is (only blank lines in between) at the same depth: nothing to do, not even renumbering.
        val between = if (at <= item.line) at until item.line else item.blockEnd until at
        if (!separate && indent == item.indentText && between.all(lines::isBlank)) return null
        val list = LineList(lines)
        list.cut(item.line, item.blockEnd)
        val focus = list.insert(at, reindent(lines, item, indent, marker), separate)
        // The first task in a completed section reopens it, in the same undoable edit.
        reopen?.let { list.replace(it.line, uncheckedHeading(lines.content(it.line))) }
        return list.result(focus)
    }

    /** Nests [item] in the item above it, as its last nested item. */
    fun indent(checklist: Checklist, item: Item): EditResult? {
        val siblings = checklist.siblingsOf(item)
        val index = siblings.indexOfFirst { it === item }
        if (index <= 0) return null
        val previous = siblings[index - 1]
        // Anything but blank lines between the two belongs to neither; nesting would move the item past it.
        if ((previous.blockEnd until item.line).any { !checklist.lines.isBlank(it) }) return null
        return moveItem(checklist, item, ItemPlace.LastChildOf(previous))
    }

    /** Takes [item] out of the item it is nested in, right after that item's block; the rest stays where it is. */
    fun outdent(checklist: Checklist, item: Item): EditResult? {
        val parent = checklist.parentOf(item) ?: return null
        return moveItem(checklist, item, ItemPlace.After(parent))
    }

    /**
     * Splits [item] off into a section of its own, before or after the section of [place] and at its level: the
     * item's text becomes the heading, what was nested in the item becomes the new section's content.
     */
    fun itemToSection(checklist: Checklist, item: Item, place: SectionPlace): EditResult? {
        val anchor = place.section
        if (anchor === checklist.documentTitle || item.text.isBlank()) return null
        val lines = checklist.lines
        val at = when (place) {
            is SectionPlace.Before -> anchor.line
            is SectionPlace.After -> checklist.sectionEnd(anchor) ?: textEnd(lines)
        }
        val done = if (item.checked && item.children.isEmpty()) "[x] " else ""
        val heading = "#".repeat(anchor.level) + " " + done + item.text
        val body = dedent((item.line + 1 until item.blockEnd).map(lines::content))
        val list = LineList(lines)
        list.cut(item.line, item.blockEnd)
        val focus = list.insert(at, if (body.isEmpty()) listOf(heading) else listOf(heading, "") + body, separate = true)
        return list.result(focus)
    }

    /**
     * Merges [section] into [target]: the heading becomes the last of [target]'s own items, with the section's own
     * items and text nested under it; its subsections go to the end of [target], keeping their depth below the
     * heading. Null when [target] is the section itself, inside it, or the file's title.
     */
    fun mergeInto(checklist: Checklist, section: Section, target: Section): EditResult? {
        if (target === section || contains(section, target) || target === checklist.documentTitle) return null
        if (section.title.isBlank()) return null
        val lines = checklist.lines
        val end = checklist.sectionEnd(section) ?: lines.count
        val firstSubsection = section.children.firstOrNull { it is Section }?.line
        val contentLast = lastNonBlank(lines, section.line, firstSubsection ?: end)
        val subsectionsLast = firstSubsection?.let { lastNonBlank(lines, it, end) }
        val subsections = firstSubsection?.let { shifted(checklist, it, subsectionsLast!!, target.level - section.level) ?: return null }

        val anchor = target.children.filterIsInstance<Item>().lastOrNull()
        val indent = anchor?.indentText ?: ""
        val marker = anchor?.let { nextMarker(it.marker) } ?: DEFAULT_MARKER
        val check = if (section.checked && section.children.isEmpty()) "x" else " "
        val nested = indent + " ".repeat(marker.length + 1)
        val body = dedent((section.line + 1..contentLast).map(lines::content)).map { if (it.isEmpty()) "" else nested + it }

        val list = LineList(lines)
        list.cut(section.line, (subsectionsLast ?: contentLast) + 1)
        val focus = list.insert(anchor?.blockEnd ?: (target.line + 1), listOf("$indent$marker [$check] ${section.title}") + body, separate = anchor == null)
        // After the item, at the end of the target's block: the focus index above stays where it is.
        subsections?.let { list.insert(checklist.sectionEnd(target) ?: textEnd(lines), it, separate = true) }
        if (target.checked && target.children.isEmpty()) list.replace(target.line, uncheckedHeading(lines.content(target.line)))
        return list.result(focus)
    }

    /**
     * Moves [section] with everything under it before or after the section of [place], taking that section's
     * level; its subsections shift by as many levels. Null for a place inside the section itself.
     */
    fun moveSection(checklist: Checklist, section: Section, place: SectionPlace): EditResult? {
        val anchor = place.section
        if (anchor === section || anchor === checklist.documentTitle || contains(section, anchor)) return null
        val lines = checklist.lines
        val last = lastNonBlank(lines, section.line, checklist.sectionEnd(section) ?: lines.count)
        val block = shifted(checklist, section.line, last, anchor.level - section.level) ?: return null
        val at = when (place) {
            is SectionPlace.Before -> anchor.line
            is SectionPlace.After -> checklist.sectionEnd(anchor) ?: textEnd(lines)
        }
        val list = LineList(lines)
        list.cut(section.line, last + 1)
        val focus = list.insert(at, block, separate = true)
        return list.result(focus)
    }

    /**
     * Completed items (checked, with everything nested in them checked) and completed empty sections under [scope],
     * or in the whole checklist; outermost only, in document order. The file's title never counts.
     */
    fun completed(checklist: Checklist, scope: Section? = null): List<Node> = buildList {
        fun walk(nodes: List<Node>) {
            for (node in nodes) {
                when (node) {
                    is Item -> {
                        val (done, total) = Checklist.progress(node)
                        if (done == total) add(node) else walk(node.children)
                    }

                    is Section -> when {
                        node.children.isNotEmpty() -> walk(node.children)
                        node.checked && node !== checklist.documentTitle -> add(node)
                    }
                }
            }
        }
        walk(scope?.children ?: checklist.roots)
    }

    /** Removes everything [completed] finds, with the lines that belong to it: nested items, notes under a heading. */
    fun removeCompleted(checklist: Checklist, scope: Section? = null): EditResult? {
        val nodes = completed(checklist, scope).ifEmpty { return null }
        val lines = checklist.lines
        val list = LineList(lines)
        for (node in nodes) {
            when (node) {
                is Item -> list.cut(node.line, node.blockEnd)
                is Section -> list.cut(node.line, lastNonBlank(lines, node.line, checklist.sectionEnd(node) ?: lines.count) + 1)
            }
        }
        return list.result(list.position(nodes.first().line))
    }

    private fun insert(lines: Lines, at: Int, newLines: List<String>, focusIndex: Int): EditResult {
        val eol = lines.eol
        val edit = if (at < lines.count) {
            TextEdit(lines.start(at), lines.start(at), newLines.joinToString("") { it + eol })
        } else {
            // Past the last line: terminate it first, and leave the text ending with a line break.
            val end = lines.text.length
            TextEdit(end, end, eol + newLines.joinToString(eol) + eol)
        }
        return EditResult(edit, at + focusIndex)
    }

    /** The lines of [item]'s block with its own indent replaced by [indent] and its marker by [marker]. */
    private fun reindent(lines: Lines, item: Item, indent: String, marker: String): List<String> =
        (item.line until item.blockEnd).map { line ->
            val content = lines.content(line)
            when {
                line == item.line -> indent + marker + content.substring(item.indentText.length + item.marker.length)
                lines.isBlank(line) -> ""
                content.startsWith(item.indentText) -> indent + content.substring(item.indentText.length)
                else -> {
                    // Indented with other whitespace than the item itself: keep the depth in columns.
                    val whitespace = content.takeWhile { it == ' ' || it == '\t' }
                    val extra = (ChecklistParser.width(whitespace) - item.indent).coerceAtLeast(0)
                    indent + " ".repeat(extra) + content.substring(whitespace.length)
                }
            }
        }

    /** [body] without blank lines at either end and without the leading whitespace all its lines share. */
    private fun dedent(body: List<String>): List<String> {
        val text = body.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
        val prefix = text.filter { it.isNotBlank() }
            .map { line -> line.takeWhile { it == ' ' || it == '\t' } }
            .reduceOrNull { a, b -> a.commonPrefixWith(b) } ?: ""
        return text.map { if (it.isBlank()) "" else it.removePrefix(prefix) }
    }

    /** The heading line without its `[x]`. */
    private fun uncheckedHeading(line: String): String {
        val marker = ChecklistParser.HEADING.matchEntire(line)?.groups?.get(3) ?: return line
        return line.removeRange(marker.range)
    }

    /** Lines `[from, last]` with every heading among them [shift] levels deeper; null if one would leave levels 1–6. */
    private fun shifted(checklist: Checklist, from: Int, last: Int, shift: Int): List<String>? {
        val lines = checklist.lines
        val headings = checklist.sections.filter { it.line in from..last }.associateBy { it.line }
        if (headings.values.any { it.level + shift !in 1..6 }) return null
        return (from..last).map { line ->
            val heading = headings[line]
            if (heading == null || shift == 0) lines.content(line) else relevel(lines.content(line), heading.level + shift)
        }
    }

    /** The heading line at another level; closing hashes are left as they are. */
    private fun relevel(line: String, level: Int): String {
        val hashes = ChecklistParser.HEADING.matchEntire(line)?.groups?.get(2) ?: return line
        return line.replaceRange(hashes.range, "#".repeat(level))
    }

    private fun contains(node: Node, other: Node): Boolean = node.children.any { it === other || contains(it, other) }

    /** The last line in `[from, to)` that is not blank; [from] itself when all are. */
    private fun lastNonBlank(lines: Lines, from: Int, to: Int): Int = (to - 1 downTo from).firstOrNull { !lines.isBlank(it) } ?: from

    /** The line after the last non-blank line: where something added at the end goes, before trailing blank lines. */
    private fun textEnd(lines: Lines): Int = (lines.count - 1 downTo 0).firstOrNull { !lines.isBlank(it) }?.plus(1) ?: 0

    private fun itemLine(indent: String, marker: String, text: String) = "$indent$marker [ ] $text"

    private fun nextMarker(marker: String): String {
        val number = marker.dropLast(1).toIntOrNull() ?: return marker
        return "${number + 1}${marker.last()}"
    }

    private fun sanitize(text: String): String = text.replace(Regex("""\s*[\r\n]+\s*"""), " ").trim()
}

/**
 * The lines of a text that remember their numbers in the original, so that an edit can cut and insert lines by the
 * original numbers in any order. [result] turns the changes into one [TextEdit] over the lines that differ.
 */
private class LineList(private val lines: Lines) {
    private class Entry(val origin: Int, var text: String)

    private val entries = (0 until lines.count).mapTo(ArrayList()) { Entry(it, lines.content(it)) }

    /** Index of the first original line at or after [line]; the end when there is none. */
    fun position(line: Int): Int = entries.indexOfFirst { it.origin >= line }.let { if (it < 0) entries.size else it }

    /** Removes original lines `[from, to)`; a blank line left after another blank line, or at the very start, goes too. */
    fun cut(from: Int, to: Int) {
        val start = entries.indexOfFirst { it.origin in from until to }
        if (start < 0) return
        entries.removeAll { it.origin in from until to }
        val after = entries.getOrNull(start)?.takeIf { it.text.isBlank() } ?: return
        val before = entries.getOrNull(start - 1)
        // Of two blank lines the first goes, so that a blank last line (the final line break) stays last.
        if (before == null) entries.remove(after) else if (before.text.isBlank()) entries.remove(before)
    }

    /**
     * Inserts [block] before original line [at], or at the end. With [separate], a blank line goes on either side
     * where the neighbour is not blank. Returns the index of the block's first line.
     */
    fun insert(at: Int, block: List<String>, separate: Boolean): Int {
        var index = position(at)
        if (separate && index > 0 && entries[index - 1].text.isNotBlank()) entries.add(index++, Entry(-1, ""))
        entries.addAll(index, block.map { Entry(-1, it) })
        val end = index + block.size
        if (separate && end < entries.size && entries[end].text.isNotBlank()) entries.add(end, Entry(-1, ""))
        return index
    }

    fun replace(line: Int, text: String) {
        entries.firstOrNull { it.origin == line }?.text = text
    }

    /** The changes as one edit, with [focus] an index into the new lines (the new line number); null if nothing changed. */
    fun result(focus: Int): EditResult? {
        val new = entries.map { it.text }
        val count = lines.count
        var prefix = 0
        while (prefix < count && prefix < new.size && lines.content(prefix) == new[prefix]) prefix++
        if (prefix == count && prefix == new.size) return null
        var suffix = 0
        while (suffix < count - prefix && suffix < new.size - prefix && lines.content(count - 1 - suffix) == new[new.size - 1 - suffix]) suffix++
        // Whole lines are replaced: with only additions after the last line, that line is replaced to hold them.
        val from = if (prefix == count) prefix - 1 else prefix
        val to = count - suffix
        val middle = new.subList(from, new.size - suffix)
        val eol = lines.eol
        val edit = when {
            to < count -> TextEdit(lines.start(from), lines.start(to), middle.joinToString("") { it + eol })
            // The last lines go: cut from the end of the line before them, as the last line has no terminator.
            middle.isEmpty() && from > 0 -> TextEdit(lines.end(from - 1), lines.text.length, "")
            else -> TextEdit(lines.start(from), lines.text.length, middle.joinToString(eol))
        }
        return EditResult(edit, focus)
    }
}
