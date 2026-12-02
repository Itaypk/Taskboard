package dev.itayp.tasker.notification.digest

import dev.itayp.tasker.channel.OutboundChannel
import dev.itayp.tasker.channel.email.EmailProperties
import dev.itayp.tasker.channel.email.EmailTemplateEngine
import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.config.BrandedMessageSource
import dev.itayp.tasker.crypto.UserCryptoService
import dev.itayp.tasker.jpa.UserEntity
import dev.itayp.tasker.repository.UserRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.web.util.HtmlUtils
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import java.util.Optional
import java.util.UUID

/** Renders the real template and bundles, so a missing key or a broken placeholder shows up here. */
class DailyDigestEmailTest {

    private val appProperties = AppProperties(baseUrl = "https://tasks.acme.test", name = "Acme Tasks")
    private val messages = BrandedMessageSource(appProperties)
    private val userRepository: UserRepository = mock()
    private val userCryptoService: UserCryptoService = mock()
    private val email = DailyDigestEmail(
        mock<OutboundChannel>(), EmailTemplateEngine(messages), EmailProperties(enabled = true),
        userRepository, userCryptoService, messages, appProperties,
    )

    private val today = LocalDate.parse("2026-10-05")
    private val boardA = UUID.randomUUID()
    private val boardB = UUID.randomUUID()
    private val content = DailyDigestContent(
        today = listOf(DailyDigestContent.PlannedBlock("Write <report>", LocalTime.of(9, 30), boardA)),
        due = listOf(
            DailyDigestContent.DueTask(UUID.randomUUID(), "Pay bills", today, boardB),
            DailyDigestContent.DueTask(UUID.randomUUID(), "Renew passport", LocalDate.parse("2026-09-28"), boardA),
        ),
        dueOverflow = 2,
    )

    @Test
    fun `renders both sections with board links, escaped titles and a one-click unsubscribe`() {
        val message = email.compose("user@example.com", content, today, Locale.ENGLISH, "tok-en_1")

        assertThat(message.to).containsExactly("user@example.com")
        assertThat(message.subject).isEqualTo("☀️ Your day: Mon, Oct 5")
        assertThat(message.headers).containsEntry("List-Unsubscribe", "<https://tasks.acme.test/api/digest/unsubscribe?token=tok-en_1>")
        assertThat(message.headers).containsEntry("List-Unsubscribe-Post", "List-Unsubscribe=One-Click")

        assertThat(message.htmlBody).contains("Write &lt;report&gt;").doesNotContain("Write <report>")
        // Handlebars escapes `=` in URLs as `&#x3D;`, which browsers decode in attributes; compare decoded.
        val html = HtmlUtils.htmlUnescape(message.htmlBody)
        assertThat(html).contains("""href="https://tasks.acme.test/?board=$boardA"""")
        assertThat(html).contains("""href="https://tasks.acme.test/?board=$boardB"""")
        assertThat(html).contains("Pay bills (due today)", "Renew passport (was due Sep 28)", "…and 2 more")
        assertThat(html).contains("""href="https://tasks.acme.test/digest/unsubscribe?token=tok-en_1"""")
        assertThat(html).contains("""href="https://tasks.acme.test/settings/reminders"""")
        assertThat(html).contains("Open Acme Tasks").doesNotContain("@APP_NAME@")
        assertThat(html).contains("""dir="ltr"""")

        assertThat(message.textBody).contains("Write <report>", "- Pay bills (due today)", "https://tasks.acme.test/digest/unsubscribe?token=tok-en_1")
    }

    @Test
    fun `renders shared-board changes under a link to each board`() {
        val boards = listOf(BoardChanges(boardB, "Home <3", listOf(BoardChange(BoardChange.Kind.ASSIGNED_YOU, "Call plumber", "Dana"))))
        val message = email.compose("user@example.com", content.copy(boards = boards, boardOverflow = 2), today, Locale.ENGLISH, "t")

        val html = HtmlUtils.htmlUnescape(message.htmlBody)
        assertThat(html).contains("On your shared boards", ">Home <3</a>", "Dana assigned “Call plumber” to you", "…and 2 more")
        assertThat(message.htmlBody).contains("Home &lt;3")
        assertThat(message.textBody).contains("Home <3 (https://tasks.acme.test/?board=$boardB)", "- Dana assigned “Call plumber” to you")
    }

    @Test
    fun `renders right to left in Hebrew`() {
        val message = email.compose("user@example.com", content.copy(today = emptyList()), today, Locale.forLanguageTag("he"), "t")

        assertThat(message.htmlBody).contains("""dir="rtl"""").contains("ביטול ההרשמה")
        assertThat(message.htmlBody).doesNotContain("Planned for today")
    }

    @Test
    fun `only a verified address is used`() {
        val userId = UUID.randomUUID()
        val user = UserEntity().apply { id = userId; email = byteArrayOf(1) }
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
        whenever(userCryptoService.decrypt(any(), anyOrNull<ByteArray>())).thenReturn("user@example.com")

        assertThat(email.verifiedAddress(userId)).isNull()

        user.emailVerifiedAt = Instant.parse("2026-10-01T00:00:00Z")
        assertThat(email.verifiedAddress(userId)).isEqualTo("user@example.com")
    }
}
