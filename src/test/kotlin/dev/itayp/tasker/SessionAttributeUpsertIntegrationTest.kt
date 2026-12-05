package dev.itayp.tasker

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.session.Session
import org.springframework.session.SessionRepository
import org.springframework.session.jdbc.JdbcIndexedSessionRepository
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.ContextConfiguration

/**
 * Two requests on one session that each add the same attribute: both loaded the session without
 * it, so both save it as new. Without the upsert the second save failed on the attributes table's
 * primary key, which is how the SPA's burst of requests after sign-in turned into 500s.
 */
abstract class SessionAttributeUpsertContract(repository: JdbcIndexedSessionRepository) {

    // Its own session type is package-private, so go through the interface.
    @Suppress("UNCHECKED_CAST")
    private val sessions = repository as SessionRepository<Session>

    @Test
    fun `concurrent requests adding the same attribute both save, and the last write wins`() {
        val created = sessions.createSession()
        sessions.save(created)

        val first = sessions.findById(created.id)!!
        val second = sessions.findById(created.id)!!
        first.setAttribute(ATTRIBUTE, 1L)
        second.setAttribute(ATTRIBUTE, 2L)
        sessions.save(first)
        sessions.save(second)

        assertThat(sessions.findById(created.id)!!.getAttribute<Long>(ATTRIBUTE)).isEqualTo(2L)
        sessions.deleteById(created.id)
    }

    companion object {
        private const val ATTRIBUTE = "test.concurrentlyAdded"
    }
}

// Annotations match SecurityIntegrationTest / PostgresIntegrationTest so the cached contexts are shared.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("dev")
class SessionAttributeUpsertH2Test(@Autowired sessions: JdbcIndexedSessionRepository) :
    SessionAttributeUpsertContract(sessions)

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("prod")
@ContextConfiguration(initializers = [AbstractIntegrationTest.Initializer::class])
class SessionAttributeUpsertPostgresTest(@Autowired sessions: JdbcIndexedSessionRepository) :
    SessionAttributeUpsertContract(sessions)
