package com.mbobka.checklist.ui

import com.mbobka.checklist.model.Checklist
import com.mbobka.checklist.model.Item
import com.mbobka.checklist.model.Node
import com.mbobka.checklist.model.Section

/**
 * One visual row of the checklist view. Rows are grouped into cards: every top-level heading is a card, and items
 * that are not under any heading form cards of their own.
 */
internal sealed interface Row {
    /** Identifies the row across rebuilds (selection, collapsed cards, shown completed items). */
    val key: String

    /** Index of the card the row belongs to. */
    val card: Int

    /** The innermost heading the row is under: new items added "here" go to the end of it. */
    val section: Section?

    /** The title of a card, with the card's progress. */
    data class CardHeader(
        override val key: String,
        override val card: Int,
        override val section: Section,
        val done: Int,
        val total: Int,
        val collapsed: Boolean,
    ) : Row

    /** A deeper heading inside a card. */
    data class SubHeader(
        override val key: String,
        override val card: Int,
        override val section: Section,
        val depth: Int,
        val done: Int,
        val total: Int,
    ) : Row

    data class ItemRow(
        override val key: String,
        override val card: Int,
        override val section: Section?,
        val item: Item,
        val depth: Int,
    ) : Row

    /** "✓ 5 completed": completed items of a card, folded away unless [expanded]. */
    data class Fold(
        override val key: String,
        override val card: Int,
        override val section: Section?,
        val count: Int,
        val expanded: Boolean,
    ) : Row

    /** A row that only exists while a new item is being typed into it. */
    data class NewItem(
        override val key: String,
        override val card: Int,
        override val section: Section?,
        val depth: Int,
    ) : Row

    /** A card of its own that only exists while the title of a new section is being typed into it. */
    data class NewSection(
        override val key: String,
        override val card: Int,
        override val section: Section?,
    ) : Row
}

/** Completion can be changed directly on items and on headings without children. */
internal val Row.checked: Boolean?
    get() = when (this) {
        is Row.ItemRow -> item.checked
        is Row.CardHeader, is Row.SubHeader -> section?.takeIf { it.children.isEmpty() }?.checked
        else -> null
    }

/** The line of the file the row stands for, or -1. */
internal val Row.line: Int
    get() = when (this) {
        is Row.ItemRow -> item.line
        is Row.CardHeader -> section.line
        is Row.SubHeader -> section.line
        else -> -1
    }

internal fun Row.withCard(card: Int): Row = when (this) {
    is Row.CardHeader -> copy(card = card)
    is Row.SubHeader -> copy(card = card)
    is Row.ItemRow -> copy(card = card)
    is Row.Fold -> copy(card = card)
    is Row.NewItem -> copy(card = card)
    is Row.NewSection -> copy(card = card)
}

internal class RowState(
    val hideCompleted: Boolean = false,
    val collapsedCards: Set<String> = emptySet(),
    val expandedFolds: Set<String> = emptySet(),
)

internal object RowModel {
    /**
     * Turns the top-level nodes into rows. An item counts as completed when it and everything nested in it is
     * checked; completed items are folded into one row per card, or left out entirely when [RowState.hideCompleted].
     */
    fun build(nodes: List<Node>, state: RowState = RowState()): List<Row> {
        val rows = ArrayList<Row>()
        val seen = HashMap<String, Int>()
        fun unique(key: String): String {
            val n = seen.merge(key, 1, Int::plus)!!
            return if (n == 1) key else "$key#$n"
        }

        var card = 0
        var i = 0
        while (i < nodes.size) {
            val node = nodes[i]
            if (node is Section) {
                val key = unique("card:${node.title}")
                val (done, total) = Checklist.progress(node)
                if (state.hideCompleted && node.children.isEmpty() && node.checked) {
                    i++
                    continue
                }
                val collapsed = key in state.collapsedCards
                rows += Row.CardHeader(key, card, node, done, total, collapsed)
                if (!collapsed) CardBuilder(rows, card, key, state, ::unique).emit(node.children, node)
                i++
            } else {
                val loose = ArrayList<Node>()
                while (i < nodes.size && nodes[i] !is Section) loose += nodes[i++]
                CardBuilder(rows, card, unique("loose"), state, ::unique).emit(loose, null)
            }
            card++
        }
        return rows
    }

    private class CardBuilder(
        private val rows: MutableList<Row>,
        private val card: Int,
        private val cardKey: String,
        private val state: RowState,
        private val unique: (String) -> String,
    ) {
        private val expanded = cardKey in state.expandedFolds
        private var completed = 0

        fun emit(nodes: List<Node>, section: Section?) {
            items(nodes, section, depth = 0, subDepth = 0, path = cardKey, insideCompleted = false)
            if (completed > 0 && !state.hideCompleted) rows += Row.Fold("$cardKey/done", card, section, completed, expanded)
        }

        private fun items(nodes: List<Node>, section: Section?, depth: Int, subDepth: Int, path: String, insideCompleted: Boolean) {
            for (node in nodes) {
                when (node) {
                    is Section -> {
                        val key = unique("$path/#${node.title}")
                        val (done, total) = Checklist.progress(node)
                        if (state.hideCompleted && node.children.isEmpty() && node.checked) continue
                        rows += Row.SubHeader(key, card, node, subDepth, done, total)
                        items(node.children, node, depth = 0, subDepth = subDepth + 1, path = key, insideCompleted = false)
                    }

                    is Item -> {
                        var completedHere = insideCompleted
                        if (!insideCompleted) {
                            val (done, total) = Checklist.progress(node)
                            if (done == total) {
                                // Counted once for the whole nested block.
                                completed += total
                                completedHere = true
                                if (state.hideCompleted || !expanded) continue
                            }
                        }
                        val key = unique("$path/-${node.text}")
                        rows += Row.ItemRow(key, card, section, node, depth)
                        items(node.children, section, depth + 1, subDepth, key, completedHere)
                    }
                }
            }
        }
    }
}
