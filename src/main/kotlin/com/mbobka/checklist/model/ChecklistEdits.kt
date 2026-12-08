package com.mbobka.checklist.model

/** Replace `[start, end)` of the text with [replacement]. */
data class TextEdit(val start: Int, val end: Int, val replacement: String) {
    fun applyTo(text: String): String = text.substring(0, start) + replacement + text.substring(end)
}

/** An edit plus the line (in the edited text) of the item that should be selected afterwards. */
data class EditResult(val edit: TextEdit, val focusLine: Int)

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
        val next = after?.let { anchor ->
            checklist.sections.dropWhile { it !== anchor }.drop(1).firstOrNull { it.level <= anchor.level }?.line
        }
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
        val next = checklist.sections.dropWhile { it !== section }.drop(1).firstOrNull { it.level <= section.level }?.line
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

    private fun itemLine(indent: String, marker: String, text: String) = "$indent$marker [ ] $text"

    private fun nextMarker(marker: String): String {
        val number = marker.dropLast(1).toIntOrNull() ?: return marker
        return "${number + 1}${marker.last()}"
    }

    private fun sanitize(text: String): String = text.replace(Regex("""\s*[\r\n]+\s*"""), " ").trim()
}
