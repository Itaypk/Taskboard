package dev.itayp.tasker.channel.email

import dev.itayp.tasker.channel.email.SmtpEmailChannel.Companion.mask
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.mail.javamail.JavaMailSender
import jakarta.mail.Session
import java.util.Properties

@ExtendWith(org.mockito.junit.jupiter.MockitoExtension::class)
class SmtpEmailChannelTest {

    private val mailSender: JavaMailSender = mock()
    private val channel = SmtpEmailChannel(mailSender, "sender@example.com", "Tasker")

    private fun newMimeMessage(): MimeMessage {
        val session = Session.getInstance(Properties())
        return MimeMessage(session)
    }

    @Test
    fun `sends simple HTML email when no iCal attachment`() {
        val mimeMessage = newMimeMessage()
        whenever(mailSender.createMimeMessage()).thenReturn(mimeMessage)

        channel.send(
            EmailMessage(
                to = listOf("user@example.com"),
                subject = "Hello",
                htmlBody = "<p>Hi</p>",
            ),
        )

        verify(mailSender).send(any<MimeMessage>())
        assertEquals("Hello", mimeMessage.subject)
    }

    @Test
    fun `sets Reply-To header when replyTo is provided`() {
        val mimeMessage = newMimeMessage()
        whenever(mailSender.createMimeMessage()).thenReturn(mimeMessage)

        channel.send(
            EmailMessage(
                to = listOf("owner@example.com"),
                subject = "New feedback",
                htmlBody = "<p>Hi</p>",
                replyTo = "submitter@example.com",
            ),
        )

        verify(mailSender).send(any<MimeMessage>())
        assertEquals("submitter@example.com", mimeMessage.getHeader("Reply-To")?.single())
    }

    @Test
    fun `sets In-Reply-To and References when replying to a message`() {
        val mimeMessage = newMimeMessage()
        whenever(mailSender.createMimeMessage()).thenReturn(mimeMessage)

        channel.send(EmailMessage(to = listOf("user@example.com"), subject = "Re: Bill", htmlBody = "<p>Hi</p>", inReplyTo = "<abc@mail.example>"))

        assertEquals("<abc@mail.example>", mimeMessage.getHeader("In-Reply-To")?.single())
        assertEquals("<abc@mail.example>", mimeMessage.getHeader("References")?.single())
    }

    @Test
    fun `sets extra headers such as List-Unsubscribe`() {
        val mimeMessage = newMimeMessage()
        whenever(mailSender.createMimeMessage()).thenReturn(mimeMessage)

        channel.send(EmailMessage(
            to = listOf("user@example.com"), subject = "Digest", htmlBody = "<p>Hi</p>",
            headers = mapOf("List-Unsubscribe" to "<https://app.example/u?token=abc>", "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click"),
        ))

        assertEquals("<https://app.example/u?token=abc>", mimeMessage.getHeader("List-Unsubscribe")?.single())
        assertEquals("List-Unsubscribe=One-Click", mimeMessage.getHeader("List-Unsubscribe-Post")?.single())
    }

    @Test
    fun `refuses a header value with a line break`() {
        whenever(mailSender.createMimeMessage()).thenReturn(newMimeMessage())

        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            channel.send(EmailMessage(
                to = listOf("user@example.com"), subject = "Digest", htmlBody = "<p>Hi</p>",
                headers = mapOf("List-Unsubscribe" to "<https://a>\r\nBcc: x@example.com"),
            ))
        }
        verify(mailSender, org.mockito.kotlin.never()).send(any<MimeMessage>())
    }

    @Test
    fun `drops a Message-ID that could smuggle in headers`() {
        val mimeMessage = newMimeMessage()
        whenever(mailSender.createMimeMessage()).thenReturn(mimeMessage)

        channel.send(EmailMessage(to = listOf("user@example.com"), subject = "Re: Bill", htmlBody = "<p>Hi</p>", inReplyTo = "<a@b>\r\nBcc: x@evil.example"))

        verify(mailSender).send(any<MimeMessage>())
        assertEquals(null, mimeMessage.getHeader("In-Reply-To"))
        assertEquals(null, mimeMessage.getHeader("Bcc"))
    }

    @Test
    fun `sets Reply-To header on multipart iCal message`() {
        val mimeMessage = newMimeMessage()
        whenever(mailSender.createMimeMessage()).thenReturn(mimeMessage)

        channel.send(
            EmailMessage(
                to = listOf("user@example.com"),
                subject = "Invite",
                htmlBody = "<p>Event</p>",
                iCalAttachment = ICalAttachment(content = "BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n"),
                replyTo = "organizer@example.com",
            ),
        )

        assertEquals("organizer@example.com", mimeMessage.getHeader("Reply-To")?.single())
    }

    @Test
    fun `leaves Reply-To header unset when replyTo is null`() {
        val mimeMessage = newMimeMessage()
        whenever(mailSender.createMimeMessage()).thenReturn(mimeMessage)

        channel.send(
            EmailMessage(
                to = listOf("user@example.com"),
                subject = "Hello",
                htmlBody = "<p>Hi</p>",
            ),
        )

        // No explicit Reply-To header is written; JavaMail only falls back to From at read time.
        assertEquals(null, mimeMessage.getHeader("Reply-To"))
    }

    @Test
    fun `sends multipart message when iCal attachment is present`() {
        val mimeMessage = newMimeMessage()
        whenever(mailSender.createMimeMessage()).thenReturn(mimeMessage)

        channel.send(
            EmailMessage(
                to = listOf("user@example.com"),
                subject = "Invite",
                htmlBody = "<p>Event</p>",
                iCalAttachment = ICalAttachment(
                    method = "REQUEST",
                    content = "BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n",
                ),
            ),
        )

        verify(mailSender).send(any<MimeMessage>())
        val content = mimeMessage.content
        assertTrue(content is MimeMultipart, "Expected multipart content, got ${content?.javaClass}")
        val multipart = content as MimeMultipart
        assertEquals(2, multipart.count, "Expected 2 parts (HTML + iCal)")
        val icalPart = multipart.getBodyPart(1)
        assertTrue(
            icalPart.contentType.contains("text/calendar", ignoreCase = true),
            "Second part should be text/calendar but was ${icalPart.contentType}",
        )
    }

    @Test
    fun `mask returns placeholder for blank strings`() {
        assertEquals("<empty>", "".mask())
        assertEquals("<empty>", "   ".mask())
    }

    @Test
    fun `mask does not crash for single-character strings`() {
        // first() and last() both resolve to the same character, so nothing is starred out.
        assertEquals("AA", "A".mask())
    }

    @Test
    fun `mask keeps both ends unstarred for two-character strings`() {
        assertEquals("Ab", "Ab".mask())
    }

    @Test
    fun `mask stars out the middle of a short string`() {
        assertEquals("H***o", "Hello".mask())
    }

    @Test
    fun `mask caps stars at six for long strings`() {
        assertEquals("W" + "*".repeat(6) + "r", "Weekly planning reminder".mask())
    }
}
