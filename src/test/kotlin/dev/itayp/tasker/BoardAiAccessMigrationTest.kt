package dev.itayp.tasker

import liquibase.Contexts
import liquibase.LabelExpression
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.junit.jupiter.api.Test
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals

/**
 * Changeset 036 moves the say over AI from every member of a shared board to its owners. A board
 * that a member's setting kept closed to AI must come out switched off, per kind.
 */
class BoardAiAccessMigrationTest {

    @Test
    fun `a shared board starts switched off where a member had AI off, and a private one doesn't`() {
        DriverManager.getConnection("jdbc:h2:mem:board-ai-access-migration").use { conn ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(conn))
            Liquibase("db/changelog/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).use { liquibase ->
                val before = liquibase.listUnrunChangeSets(Contexts(), LabelExpression())
                    .indexOfFirst { it.id == "036-1-board-ai-access" }
                liquibase.update(before, Contexts(), LabelExpression())

                val allows = user(conn, ai = true, external = true)
                val allowsToo = user(conn, ai = true, external = true)
                val noBuiltIn = user(conn, ai = false, external = true)
                val noAssistants = user(conn, ai = true, external = false)
                val open = board(conn, allows, allowsToo)
                val withoutBuiltIn = board(conn, allows, noBuiltIn)
                val withoutAssistants = board(conn, noAssistants, allows)
                val private = board(conn, noBuiltIn)

                liquibase.update(Contexts(), LabelExpression())

                assertEquals(true to true, access(conn, open))
                assertEquals(false to true, access(conn, withoutBuiltIn))
                assertEquals(true to false, access(conn, withoutAssistants))
                assertEquals(true to true, access(conn, private))
            }
        }
    }

    private fun user(conn: Connection, ai: Boolean, external: Boolean): UUID {
        val id = UUID.randomUUID()
        insert(conn, "users", "id" to id, "created_at" to now)
        insert(conn, "user_settings", "user_id" to id, "ai_enabled" to ai, "external_ai_enabled" to external)
        return id
    }

    private fun board(conn: Connection, vararg members: UUID): UUID {
        val id = UUID.randomUUID()
        insert(conn, "board", "id" to id, "created_at" to now)
        members.forEach {
            insert(
                conn, "board_membership",
                "id" to UUID.randomUUID(), "board_id" to id, "user_id" to it, "role" to "OWNER", "joined_at" to now,
            )
        }
        return id
    }

    private fun insert(conn: Connection, table: String, vararg values: Pair<String, Any>) {
        val columns = values.joinToString { it.first }
        conn.prepareStatement("INSERT INTO $table ($columns) VALUES (${values.joinToString { "?" }})").use { statement ->
            values.forEachIndexed { i, (_, value) -> statement.setObject(i + 1, value) }
            statement.executeUpdate()
        }
    }

    private fun access(conn: Connection, boardId: UUID): Pair<Boolean, Boolean> =
        conn.prepareStatement("SELECT ai_enabled, external_ai_enabled FROM board WHERE id = ?").use { statement ->
            statement.setObject(1, boardId)
            statement.executeQuery().use { it.next(); it.getBoolean(1) to it.getBoolean(2) }
        }

    private companion object {
        val now: Timestamp = Timestamp.from(Instant.parse("2026-12-01T00:00:00Z"))
    }
}
