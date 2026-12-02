package dev.itayp.tasker.boardactivity

import dev.itayp.tasker.util.MarkdownChecklist

/**
 * What one save did to a task's checklist (#427), as net counts: [done] is items ticked minus
 * items unticked, [added] is new items minus removed ones. Either may be negative.
 *
 * Items are matched by their text, so a renamed item reads as one removed and one added.
 */
data class SubtaskChanges(val done: Int, val added: Int) {

    companion object {
        fun between(before: String?, after: String?): SubtaskChanges {
            // Text → the ticked states of the old items with that text, still unmatched.
            val unmatched = MarkdownChecklist.items(before)
                .groupByTo(mutableMapOf(), { it.text }, { it.checked })
            var done = 0
            var added = 0
            for (item in MarkdownChecklist.items(after)) {
                val states = unmatched[item.text]
                if (states.isNullOrEmpty()) {
                    added++
                    continue
                }
                // Prefer an old item in the same state, so reordering duplicates isn't a tick.
                val index = states.indexOf(item.checked).takeIf { it >= 0 } ?: 0
                val wasChecked = states.removeAt(index)
                if (item.checked && !wasChecked) done++
                if (!item.checked && wasChecked) done--
            }
            added -= unmatched.values.sumOf { it.size }
            return SubtaskChanges(done, added)
        }
    }
}
