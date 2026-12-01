package dev.itayp.tasker.channel.messaging

import java.security.MessageDigest
import java.util.HexFormat

/**
 * What a log line shows in place of a provider's message id. A WhatsApp id (`wamid.…`) is base64
 * with the chat partner's phone number inside, so it must never be logged as it is (GitHub issue
 * #434). A short SHA-256 prefix still ties a delivery's lines together, and it can't be reversed:
 * the id carries a random part besides the number. Every channel uses it, so no call site has to
 * know which provider's ids are sensitive.
 */
object MessageLogId {
    private const val HEX_CHARS = 10

    fun of(providerMessageId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(providerMessageId.toByteArray(Charsets.UTF_8))
        return "m:" + HexFormat.of().formatHex(digest).take(HEX_CHARS)
    }
}
