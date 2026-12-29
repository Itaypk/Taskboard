package dev.itayp.tasker.crypto

import dev.itayp.nescioquid.crypto.AesGcmCipher
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.InitializingBean
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.util.UUID

/**
 * Checks at startup that the KEK opens the stored data keys, and moves everything that depends on
 * the KEK to a new one when `TASKER_DATA_KEK_PREVIOUS` is set (docs/CONFIGURATION.md, "Rotating
 * the key").
 *
 * User content is encrypted under per-user and per-board data keys, which a rotation keeps: only
 * their wrapping changes, so no content is re-encrypted. What does change is:
 *
 * - the wrapped keys in `user_data_key` and `board_data_key`;
 * - the lookup HMACs made by the [KekDerivedHasher]s, recomputed from the encrypted originals;
 * - emails in pending login links, encrypted directly under the KEK.
 *
 * It is one transaction, so a failure leaves the database on the previous KEK, and rows already on
 * the current KEK are left alone, so starting again with the previous KEK still set is harmless.
 *
 * Runs while the context starts, after Liquibase (Spring Boot orders [JdbcTemplate] behind it) and
 * before the crypto services exist (`@DependsOn`), so nothing can use, or cache, a key too early.
 */
@Component(KekRotator.BEAN_NAME)
class KekRotator(
    private val properties: DataEncryptionProperties,
    private val inboundMailTokenHasher: InboundMailTokenHasher,
    private val channelLinkHasher: ChannelLinkHasher,
    private val jdbc: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
) : InitializingBean {

    private val log = LoggerFactory.getLogger(KekRotator::class.java)
    private val transaction = TransactionTemplate(transactionManager)

    override fun afterPropertiesSet() {
        val current = properties.kekBytes
        val previous = properties.previousKekBytes
        if (previous == null) {
            DATA_KEY_TABLES.forEach { verifyOldestKey(it, current) }
        } else {
            transaction.executeWithoutResult { rotate(current, previous) }
        }
    }

    /**
     * Without this, a wrong KEK would go unnoticed until someone opens their board, while new
     * accounts pile up under it. One key per table is enough to tell.
     */
    private fun verifyOldestKey(table: DataKeyTable, current: ByteArray) {
        val oldest = jdbc.query("${table.selectSql} ORDER BY created_at LIMIT 1", ENCRYPTED_ROW_MAPPER).firstOrNull()
            ?: return
        checkNotNull(openOrNull(current, oldest.ciphertext, idAad(oldest.id))) {
            "TASKER_DATA_KEK can't open the data keys in ${table.name}, so it isn't the key this database was " +
                "encrypted with. Restore the original key; to change keys, also set TASKER_DATA_KEK_PREVIOUS to " +
                "the original."
        }
    }

    private fun rotate(current: ByteArray, previous: ByteArray) {
        val rewrapped = DATA_KEY_TABLES.sumOf { rewrapDataKeys(it, current, previous) }
        val hashes = HMAC_TABLES.sumOf { rehash(it, current) }
        rewrapPendingLogins(current, previous)
        if (rewrapped > 0) {
            // Link codes are stored only as an HMAC, so they can't be carried over. They live 15 minutes.
            jdbc.update("DELETE FROM channel_link_token")
        }
        log.warn(
            "KEK rotation: re-wrapped {} data keys and recomputed {} lookup hashes. " +
                "Everything is on the current TASKER_DATA_KEK; remove TASKER_DATA_KEK_PREVIOUS.",
            rewrapped,
            hashes,
        )
    }

    private fun rewrapDataKeys(table: DataKeyTable, current: ByteArray, previous: ByteArray): Int =
        jdbc.query(table.selectSql, ENCRYPTED_ROW_MAPPER).count { row ->
            val aad = idAad(row.id)
            if (openOrNull(current, row.ciphertext, aad) != null) return@count false
            val dek = checkNotNull(openOrNull(previous, row.ciphertext, aad)) {
                "KEK rotation stopped, nothing was changed: the data key of ${table.idColumn} ${row.id} opens with " +
                    "neither TASKER_DATA_KEK nor TASKER_DATA_KEK_PREVIOUS"
            }
            jdbc.update(
                "UPDATE ${table.name} SET wrapped_dek = ? WHERE ${table.idColumn} = ?",
                AesGcmCipher.seal(current, dek, aad),
                row.id,
            )
            true
        }

    /** Recomputes a table's lookup HMACs; the user data keys must already be on the [current] KEK. */
    private fun rehash(table: HmacTable, current: ByteArray): Int {
        val rows = jdbc.query(
            """
            SELECT t.${table.idColumn}, t.user_id, t.${table.originalColumn}, k.wrapped_dek
            FROM ${table.name} t JOIN user_data_key k ON k.user_id = t.user_id
            """,
        ) { rs, _ ->
            HmacRow(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getBytes(3), rs.getBytes(4))
        }
        val hasher = table.hasher(this)
        rows.forEach { row ->
            val aad = idAad(row.userId)
            val dek = AesGcmCipher.open(current, row.wrappedDek, aad)
            val original = String(AesGcmCipher.open(dek, row.original, aad), Charsets.UTF_8)
            jdbc.update(
                "UPDATE ${table.name} SET ${table.hmacColumn} = ? WHERE ${table.idColumn} = ?",
                hasher.hash(original),
                row.id,
            )
        }
        return rows.size
    }

    /** A login link that opens with neither key is no use to anyone, so it doesn't stop the rotation. */
    private fun rewrapPendingLogins(current: ByteArray, previous: ByteArray) {
        val aad = UserCryptoService.SYSTEM_AAD
        val rows = jdbc.query("SELECT token, email_enc FROM email_login_token") { rs, _ ->
            rs.getString(1) to rs.getBytes(2)
        }
        rows.forEach { (token, emailEnc) ->
            val email = openOrNull(previous, emailEnc, aad) ?: return@forEach
            jdbc.update(
                "UPDATE email_login_token SET email_enc = ? WHERE token = ?",
                AesGcmCipher.seal(current, email, aad),
                token,
            )
        }
    }

    private fun openOrNull(key: ByteArray, envelope: ByteArray, aad: ByteArray): ByteArray? =
        try {
            AesGcmCipher.open(key, envelope, aad)
        } catch (_: GeneralSecurityException) {
            null
        }

    /** The AAD `EnvelopeCipher` binds to an entity's data key and content: its UUID as 16 bytes. */
    private fun idAad(id: UUID): ByteArray =
        ByteBuffer.allocate(16).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits).array()

    private class EncryptedRow(val id: UUID, val ciphertext: ByteArray)

    private class HmacRow(val id: UUID, val userId: UUID, val original: ByteArray, val wrappedDek: ByteArray)

    private class DataKeyTable(val name: String, val idColumn: String) {
        val selectSql = "SELECT $idColumn, wrapped_dek FROM $name"
    }

    /** A table looked up by an HMAC of [originalColumn], which is encrypted under the user's data key. */
    private class HmacTable(
        val name: String,
        val idColumn: String,
        val hmacColumn: String,
        val originalColumn: String,
        val hasher: (KekRotator) -> KekDerivedHasher,
    )

    companion object {
        const val BEAN_NAME = "kekRotator"

        private val DATA_KEY_TABLES = listOf(
            DataKeyTable("user_data_key", "user_id"),
            DataKeyTable("board_data_key", "board_id"),
        )

        private val HMAC_TABLES = listOf(
            HmacTable("inbound_mail_address", "user_id", "token_hmac", "token") { it.inboundMailTokenHasher },
            HmacTable("channel_link", "id", "external_id_hmac", "external_id") { it.channelLinkHasher },
        )

        private val ENCRYPTED_ROW_MAPPER = RowMapper { rs, _ ->
            EncryptedRow(rs.getObject(1, UUID::class.java), rs.getBytes(2))
        }
    }
}
