package dev.itayp.tasker.controller

import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Heading
import org.springframework.stereotype.Component

/**
 * How many entries the "What's new" page ([ContentPage.WHATS_NEW]) shows on this instance. An entry
 * is a third-level heading; the second-level ones are dates.
 *
 * The count is all that "is there something new?" needs: an open tab compares it with the count it
 * started on, and an account with the count it last saw. Unlike the newest entry's date or title, it
 * also moves when an older entry behind a configuration flag appears, and not when a typo is fixed.
 * So entries are only ever added: deleting one would hide the next new one.
 */
@Component
class WhatsNew(private val contentPages: ContentPages, private val renderer: ContentPageRenderer) {

    /** Null when the instance hides the page. */
    val entryCount: Int? by lazy {
        if (contentPages.isShown(ContentPage.WHATS_NEW)) countEntries() else null
    }

    /** Whether the page has entries beyond the [seenCount] an account last saw (null: never opened it). */
    fun hasUnseen(seenCount: Int?): Boolean = (entryCount ?: 0) > (seenCount ?: 0)

    private fun countEntries(): Int {
        var entries = 0
        renderer.document(ContentPage.WHATS_NEW)?.accept(object : AbstractVisitor() {
            override fun visit(heading: Heading) {
                if (heading.level == ENTRY_HEADING_LEVEL) entries++
            }
        })
        return entries
    }

    private companion object {
        const val ENTRY_HEADING_LEVEL = 3
    }
}
