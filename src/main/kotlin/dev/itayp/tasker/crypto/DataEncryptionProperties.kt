package dev.itayp.tasker.crypto

import org.springframework.boot.context.properties.ConfigurationProperties
import java.util.Base64

/**
 * KEK material loaded from `tasker.encryption.kek` (base64-encoded 32 bytes), plus the KEK it
 * replaces while one is being rotated (`tasker.encryption.previous-kek`, normally blank).
 *
 * The raw bytes are derived lazily and cached. [KekRotator] reads them during startup, so a
 * malformed key fails the boot rather than only the first encrypt call.
 */
@ConfigurationProperties("tasker.encryption")
data class DataEncryptionProperties(
    val kek: String,
    val previousKek: String = "",
) {
    val kekBytes: ByteArray by lazy { decode("tasker.encryption.kek", kek) }

    /** Null when no rotation is asked for. */
    val previousKekBytes: ByteArray? by lazy {
        previousKek.takeIf { it.isNotBlank() }?.let { decode("tasker.encryption.previous-kek", it) }
    }

    private fun decode(property: String, value: String): ByteArray {
        val decoded = try {
            Base64.getDecoder().decode(value)
        } catch (e: IllegalArgumentException) {
            throw IllegalStateException("$property is not valid base64", e)
        }
        require(decoded.size == 32) { "$property must decode to exactly 32 bytes (got ${decoded.size})" }
        return decoded
    }
}
