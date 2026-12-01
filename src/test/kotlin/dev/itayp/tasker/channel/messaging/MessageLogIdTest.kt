package dev.itayp.tasker.channel.messaging

import dev.itayp.tasker.channel.ChannelType
import dev.itayp.tasker.channel.ConversationChannel
import dev.itayp.tasker.channel.whatsapp.WhatsAppInbound
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class MessageLogIdTest {

    /** A WhatsApp-shaped id: base64 with the number 16503879439 inside. */
    private val wamid = "wamid.HBgLMTY1MDM4Nzk0MzkVAgASGBQzQTRBNjU5OUFFRTAzODEwMTQ0RgA="

    @Test
    fun `is short, stable and hides the id`() {
        val logId = MessageLogId.of(wamid)

        assertThat(logId).matches("m:[0-9a-f]{10}")
        assertThat(MessageLogId.of(wamid)).isEqualTo(logId)
        assertThat(MessageLogId.of(wamid + "x")).isNotEqualTo(logId)
    }

    @Test
    fun `an inbound event prints neither the raw id nor the sender`() {
        val event = InboundEvent(
            ChannelType.WHATSAPP, wamid, "US.1349", "+16503879439", InboundEvent.Content.Text("milk"), mock<ConversationChannel>(),
        )

        assertThat(event.toString()).contains(MessageLogId.of(wamid))
            .doesNotContain("wamid", "HBg", "16503879439", "US.1349", "milk")
    }

    @Test
    fun `a parsed WhatsApp message prints neither the raw id nor the sender`() {
        val inbound = WhatsAppInbound(wamid, "US.1349", "16503879439", InboundEvent.Content.Text("milk"))

        assertThat(inbound.toString()).contains(MessageLogId.of(wamid))
            .doesNotContain("wamid", "HBg", "16503879439", "US.1349", "milk")
    }
}
