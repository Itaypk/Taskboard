package dev.itayp.tasker.notification.digest

import dev.itayp.tasker.channel.OutboundChannel
import dev.itayp.tasker.channel.email.EmailMessage
import dev.itayp.tasker.channel.email.EmailProperties
import dev.itayp.tasker.channel.email.EmailTemplateEngine
import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.crypto.UserCryptoService
import dev.itayp.tasker.repository.UserRepository
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.MessageSource
import org.springframework.stereotype.Component
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

/**
 * The daily digest as an email (#426): same sections as the Telegram message, each task linking to
 * its board, and no buttons. Sent through the `scheduling` mailbox, so a deliverability problem here
 * can't touch login mail.
 *
 * Every email carries a one-click unsubscribe (RFC 8058 `List-Unsubscribe-Post`, which mail
 * providers POST without following a link) plus a footer link to a confirm page; both act through
 * the token whose hash is stored on that digest's row ([DailyDigestUnsubscribeService]).
 */
@Component
class DailyDigestEmail(
    @Qualifier("schedulingEmailChannel") private val emailChannel: OutboundChannel,
    private val emailTemplateEngine: EmailTemplateEngine,
    private val emailProperties: EmailProperties,
    private val userRepository: UserRepository,
    private val userCryptoService: UserCryptoService,
    private val messageSource: MessageSource,
    private val appProperties: AppProperties,
) {

    /** The account's verified address, or null when the digest can't go out by email. */
    fun verifiedAddress(userId: UUID): String? {
        if (!emailProperties.enabled) return null
        val user = userRepository.findById(userId).orElse(null) ?: return null
        if (user.emailVerifiedAt == null) return null
        return userCryptoService.decrypt(userId, user.email)?.takeIf { it.isNotBlank() }
    }

    fun send(to: String, content: DailyDigestContent, today: LocalDate, locale: Locale, unsubscribeToken: String) {
        emailChannel.send(compose(to, content, today, locale, unsubscribeToken))
    }

    internal fun compose(
        to: String,
        content: DailyDigestContent,
        today: LocalDate,
        locale: Locale,
        unsubscribeToken: String,
    ): EmailMessage {
        val header = msg("digest.header", locale, today.format(DAY_FORMAT.withLocale(locale)))
        val timeFormat = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
        val dateFormat = DateTimeFormatter.ofLocalizedPattern("MMMd").withLocale(locale)
        val todayItems = content.today.map {
            Item(msg("digest.today.item", locale, it.start.format(timeFormat), it.title), boardUrl(it.boardId))
        }
        val dueItems = content.due.map {
            val text = if (it.deadline == today) {
                msg("digest.due.today", locale, it.title)
            } else {
                msg("digest.due.overdue", locale, it.title, it.deadline.format(dateFormat))
            }
            Item(text, boardUrl(it.boardId))
        }
        val dueMore = if (content.dueOverflow > 0) msg("digest.due.more", locale, content.dueOverflow) else null
        val boards = content.boards.map { board ->
            BoardSection(board.boardName, boardUrl(board.boardId), board.changes.map { it.text(messageSource, locale) })
        }
        val boardsMore = if (content.boardOverflow > 0) msg("digest.boards.more", locale, content.boardOverflow) else null
        val token = URLEncoder.encode(unsubscribeToken, Charsets.UTF_8)
        val oneClickUrl = "${appProperties.baseUrl}/api/digest/unsubscribe?token=$token"
        val confirmUrl = "${appProperties.baseUrl}/digest/unsubscribe?token=$token"
        val settingsUrl = "${appProperties.baseUrl}/settings/reminders"

        val html = emailTemplateEngine.render(
            "emails/daily-digest.html",
            mapOf(
                "header" to header,
                "today_header" to msg("digest.today.header", locale),
                "today" to todayItems,
                "due_header" to msg("digest.due.header", locale),
                "due" to dueItems,
                "due_more" to dueMore,
                "boards_header" to msg("digest.boards.header", locale),
                "boards" to boards,
                "boards_more" to boardsMore,
                "app_url" to appProperties.baseUrl,
                "settings_url" to settingsUrl,
                "unsubscribe_url" to confirmUrl,
            ),
            locale,
        )
        val text = buildString {
            append(header)
            if (todayItems.isNotEmpty()) section(msg("digest.today.header", locale), todayItems, null)
            if (dueItems.isNotEmpty()) section(msg("digest.due.header", locale), dueItems, dueMore)
            if (boards.isNotEmpty()) {
                append("\n\n").append(msg("digest.boards.header", locale))
                boards.forEach { board ->
                    append("\n\n").append(board.name).append(" (").append(board.url).append(")")
                    board.lines.forEach { append("\n- ").append(it) }
                }
                boardsMore?.let { append("\n").append(it) }
            }
            append("\n\n").append(appProperties.baseUrl)
            append("\n\n").append(msg("email.digest.reason", locale))
            append("\n").append(msg("email.digest.settings", locale)).append(": ").append(settingsUrl)
            append("\n").append(msg("email.digest.unsubscribe", locale)).append(": ").append(confirmUrl)
        }
        return EmailMessage(
            to = listOf(to),
            subject = header,
            htmlBody = html,
            textBody = text,
            headers = mapOf(
                "List-Unsubscribe" to "<$oneClickUrl>",
                "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click",
            ),
        )
    }

    private fun StringBuilder.section(title: String, items: List<Item>, more: String?) {
        append("\n\n").append(title)
        items.forEach { append("\n- ").append(it.text) }
        more?.let { append("\n").append(it) }
    }

    /** Opens the app on that board (`Board.tsx` reads `?board=`). */
    private fun boardUrl(boardId: UUID) = "${appProperties.baseUrl}/?board=$boardId"

    private fun msg(key: String, locale: Locale, vararg args: Any): String =
        messageSource.getMessage(key, args.takeIf { it.isNotEmpty() }, locale)

    /** A digest line for the template: plain text (the template escapes it) and its board link. */
    data class Item(val text: String, val url: String)

    /** A shared board's lines (#427), under its name linking to the board. */
    data class BoardSection(val name: String, val url: String, val lines: List<String>)

    private companion object {
        /** e.g. "Sat, Oct 3", like the Telegram header. */
        val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofLocalizedPattern("MMMMEEEEd")
    }
}
