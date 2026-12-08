package com.mbobka.checklist.model

data class Span(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val strike: Boolean = false,
    val link: String? = null,
)

/**
 * Just enough inline Markdown to show an item on one line: code spans, bold, italic, strikethrough,
 * links and images reduced to their label, backslash escapes.
 */
object InlineMarkdown {
    private val webUrl = Regex("""https?://[^\s<>]+""", RegexOption.IGNORE_CASE)
    private val autolink = Regex("""<(https?://[^\s<>]+)>""", RegexOption.IGNORE_CASE)

    fun parse(source: String): List<Span> {
        val out = ArrayList<Span>()
        scan(source, Span(""), out)
        return out
    }

    fun plain(source: String): String = parse(source).joinToString("") { it.text }

    private fun scan(s: String, style: Span, out: MutableList<Span>) {
        val buffer = StringBuilder()
        fun flush() {
            if (buffer.isNotEmpty()) {
                emit(out, style.copy(text = buffer.toString()))
                buffer.clear()
            }
        }

        var i = 0
        while (i < s.length) {
            val c = s[i]
            val auto = if (c == '<') autolink.matchAt(s, i) else null
            val bare = if ((c == 'h' || c == 'H') && style.link == null) webUrl.matchAt(s, i) else null
            when {
                c == '\\' && i + 1 < s.length && !s[i + 1].isLetterOrDigit() && !s[i + 1].isWhitespace() -> {
                    buffer.append(s[i + 1])
                    i += 2
                }

                c == '`' -> {
                    val run = s.runLength(i, '`')
                    val close = findRun(s, i + run, '`', run)
                    if (close < 0) {
                        buffer.append(s, i, i + run)
                        i += run
                    } else {
                        flush()
                        var code = s.substring(i + run, close)
                        if (code.length > 2 && code.startsWith(' ') && code.endsWith(' ')) code = code.substring(1, code.length - 1)
                        emit(out, style.copy(text = code, code = true))
                        i = close + run
                    }
                }

                c == '[' || (c == '!' && s.startsWith("![", i)) -> {
                    val open = if (c == '!') i + 1 else i
                    val labelEnd = closingBracket(s, open, '[', ']')
                    val urlEnd = if (labelEnd >= 0 && s.startsWith("(", labelEnd + 1)) closingBracket(s, labelEnd + 1, '(', ')') else -1
                    if (urlEnd < 0) {
                        buffer.append(c)
                        i++
                    } else {
                        flush()
                        val destination = s.substring(labelEnd + 2, urlEnd).trim().substringBefore(' ').removeSurrounding("<", ">")
                        scan(s.substring(open + 1, labelEnd), if (c == '!') style else style.copy(link = destination), out)
                        i = urlEnd + 1
                    }
                }

                auto != null -> {
                    flush()
                    val url = auto.groupValues[1]
                    emit(out, style.copy(text = url, link = url))
                    i = auto.range.last + 1
                }

                bare != null -> {
                    flush()
                    var url = bare.value.trimEnd('.', ',', ';', ':', '!', '?')
                    while (url.endsWith(')') && url.count { it == ')' } > url.count { it == '(' }) url = url.dropLast(1)
                    emit(out, style.copy(text = url, link = url))
                    i += url.length
                }

                c == '*' || c == '_' || c == '~' -> {
                    val run = minOf(s.runLength(i, c), 2)
                    val close = if (c == '~' && run < 2) -1 else findClosing(s, i, c, run)
                    if (close < 0) {
                        buffer.append(s, i, i + run)
                        i += run
                    } else {
                        flush()
                        val inner = when {
                            c == '~' -> style.copy(strike = true)
                            run == 2 -> style.copy(bold = true)
                            else -> style.copy(italic = true)
                        }
                        scan(s.substring(i + run, close), inner, out)
                        i = close + run
                    }
                }

                else -> {
                    buffer.append(c)
                    i++
                }
            }
        }
        flush()
    }

    private fun closingBracket(s: String, start: Int, open: Char, close: Char): Int {
        var depth = 1
        var i = start + 1
        while (i < s.length) {
            when (s[i]) {
                '\\' -> i++
                open -> depth++
                close -> if (--depth == 0) return i
            }
            i++
        }
        return -1
    }

    /** Index of the closing delimiter run for the one opening at [open], or -1. */
    private fun findClosing(s: String, open: Int, c: Char, run: Int): Int {
        val contentStart = open + run
        if (contentStart >= s.length || s[contentStart].isWhitespace()) return -1
        // Underscores inside a word (snake_case) are not emphasis.
        if (c == '_' && open > 0 && s[open - 1].isLetterOrDigit()) return -1
        var i = contentStart + 1
        while (i < s.length) {
            if (s[i] == '\\') {
                i += 2
                continue
            }
            if (s[i] == c) {
                val length = s.runLength(i, c)
                val after = i + length
                // A single delimiter is not closed by a double one: "*a **b** c*".
                val closes = (if (run == 1) length == 1 else length >= run) && !s[i - 1].isWhitespace() &&
                    (c != '_' || after >= s.length || !s[after].isLetterOrDigit())
                if (closes) return after - run
                i = after
                continue
            }
            i++
        }
        return -1
    }

    private fun findRun(s: String, from: Int, c: Char, run: Int): Int {
        var i = from
        while (i < s.length) {
            if (s[i] == c) {
                val length = s.runLength(i, c)
                if (length == run) return i
                i += length
            } else {
                i++
            }
        }
        return -1
    }

    private fun String.runLength(from: Int, c: Char): Int {
        var i = from
        while (i < length && this[i] == c) i++
        return i - from
    }

    private fun emit(out: MutableList<Span>, span: Span) {
        val last = out.lastOrNull()
        if (last != null && last.copy(text = "") == span.copy(text = "")) {
            out[out.size - 1] = last.copy(text = last.text + span.text)
        } else {
            out.add(span)
        }
    }
}
