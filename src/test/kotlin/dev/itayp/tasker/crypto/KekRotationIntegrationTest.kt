package dev.itayp.tasker.crypto

import dev.itayp.tasker.AbstractIntegrationTest
import dev.itayp.tasker.channel.ChannelType
import dev.itayp.tasker.channel.messaging.ChannelLinkService
import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.UserAuthService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.ContextConfiguration
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * Rotates to a new KEK against real Postgres. Each test runs in a transaction that is rolled back,
 * because the other integration tests share the database and expect the original KEK.
 *
 * The annotations match `PostgresIntegrationTest`'s so the two share one cached Spring context.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("prod")
@ContextConfiguration(initializers = [AbstractIntegrationTest.Initializer::class])
@Transactional
class KekRotationIntegrationTest(
    @Autowired val originalProperties: DataEncryptionProperties,
    @Autowired val userAuthService: UserAuthService,
    @Autowired val boardMembershipService: BoardMembershipService,
    @Autowired val channelLinkService: ChannelLinkService,
    @Autowired val userCrypto: UserCryptoService,
    @Autowired val boardCrypto: BoardCryptoService,
    @Autowired val inboundMailTokenHasher: InboundMailTokenHasher,
    @Autowired val userDataKeyRepository: UserDataKeyRepository,
    @Autowired val boardDataKeyRepository: BoardDataKeyRepository,
    @Autowired val entityManager: EntityManager,
    @Autowired val jdbc: JdbcTemplate,
    @Autowired val transactionManager: PlatformTransactionManager,
) {
    private val original = originalProperties.kek
    private val replacement = key(0x77)

    @Test
    fun `content, lookups and pending logins work under the new KEK alone`() {
        val userId = newUser()
        val boardId = boardMembershipService.resolveDefaultBoard(userId)
        val userSecret = userCrypto.encrypt(userId, "user secret")
        val boardSecret = boardCrypto.encrypt(boardId, "board secret")
        val sender = "IL.$userId"
        val code = channelLinkService.startLink(userId, ChannelType.WHATSAPP).code
        channelLinkService.consume(ChannelType.WHATSAPP, sender, null, ChannelLinkService.extractCode(code)!!)
        channelLinkService.startLink(userId, ChannelType.WHATSAPP)
        val now = Timestamp.from(Instant.now())
        jdbc.update(
            "INSERT INTO inbound_mail_address (user_id, token_hmac, token, created_at) VALUES (?, ?, ?, ?)",
            userId, inboundMailTokenHasher.hash("abcdefghij"), userCrypto.encrypt(userId, "abcdefghij"), now,
        )
        jdbc.update(
            "INSERT INTO email_login_token (token, email_hash, email_enc, created_at, expires_at) VALUES (?, ?, ?, ?, ?)",
            "login-$userId", "hash", userCrypto.encryptSystem("someone@example.com"), now, now,
        )
        entityManager.flush()

        start(kek = replacement, previous = original)
        // Starting again before the previous key is removed must change nothing.
        start(kek = replacement, previous = original)
        start(kek = replacement)
        entityManager.clear()

        val rotated = DataEncryptionProperties(replacement)
        val rotatedUserCrypto = UserCryptoService(userDataKeyRepository, rotated, Clock.systemUTC())
        val rotatedBoardCrypto = BoardCryptoService(boardDataKeyRepository, rotated, Clock.systemUTC())
        assertThat(rotatedUserCrypto.decrypt(userId, userSecret)).isEqualTo("user secret")
        assertThat(rotatedBoardCrypto.decrypt(boardId, boardSecret)).isEqualTo("board secret")
        assertThat(single<String>("SELECT token_hmac FROM inbound_mail_address WHERE user_id = ?", userId))
            .isEqualTo(InboundMailTokenHasher(rotated).hash("abcdefghij"))
        assertThat(single<String>("SELECT external_id_hmac FROM channel_link WHERE user_id = ?", userId))
            .isEqualTo(ChannelLinkHasher(rotated).hash(sender))
        assertThat(rotatedUserCrypto.decryptSystem(single<ByteArray>("SELECT email_enc FROM email_login_token WHERE token = ?", "login-$userId")))
            .isEqualTo("someone@example.com")
        assertThat(single<Long>("SELECT COUNT(*) FROM channel_link_token WHERE user_id = ?", userId)).isZero()

        assertThatThrownBy { start(kek = original) }.hasMessageContaining("isn't the key this database was encrypted with")
    }

    @Test
    fun `a KEK that doesn't open the stored keys fails startup`() {
        newUser()
        entityManager.flush()

        assertThatThrownBy { start(kek = replacement) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("TASKER_DATA_KEK can't open the data keys in user_data_key")
    }

    @Test
    fun `a wrong previous KEK fails startup`() {
        newUser()
        entityManager.flush()

        assertThatThrownBy { start(kek = replacement, previous = key(0x55)) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("nothing was changed")
    }

    private fun newUser(): UUID =
        UUID.randomUUID().also { userAuthService.ensureDevUser(it, telegramId = System.nanoTime()) }

    /** What the app does with these settings on startup. */
    private fun start(kek: String, previous: String = "") {
        val properties = DataEncryptionProperties(kek, previous)
        KekRotator(properties, InboundMailTokenHasher(properties), ChannelLinkHasher(properties), jdbc, transactionManager)
            .afterPropertiesSet()
    }

    private inline fun <reified T : Any> single(sql: String, arg: Any): T =
        jdbc.queryForObject(sql, T::class.java, arg)!!

    private fun key(byte: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { byte.toByte() })
}
