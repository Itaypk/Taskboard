package dev.itayp.tasker.notification.digest

import org.springframework.context.MessageSource
import java.util.Locale

/** One shared-board line as plain text, for both the Telegram and the email digest (#427). */
internal fun BoardChange.text(messageSource: MessageSource, locale: Locale): String {
    val actor = actorName ?: messageSource.getMessage("digest.boards.former_member", null, locale)
    val key = when (kind) {
        BoardChange.Kind.REMOVED -> "digest.boards.removed"
        BoardChange.Kind.COMPLETED -> "digest.boards.completed"
        BoardChange.Kind.ASSIGNED_YOU -> "digest.boards.assigned_you"
        BoardChange.Kind.UNASSIGNED_YOU -> "digest.boards.unassigned_you"
        BoardChange.Kind.REASSIGNED -> "digest.boards.reassigned"
        BoardChange.Kind.ADDED -> "digest.boards.added"
        BoardChange.Kind.REOPENED -> "digest.boards.reopened"
        BoardChange.Kind.EDITED -> "digest.boards.edited"
    }
    return messageSource.getMessage(key, arrayOf(actor, title, assigneeName.orEmpty()), locale)
}
