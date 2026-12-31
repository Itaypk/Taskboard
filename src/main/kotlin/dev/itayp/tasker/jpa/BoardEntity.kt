package dev.itayp.tasker.jpa

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.DynamicUpdate
import java.time.Instant
import java.util.UUID

/**
 * A board owns tasks, categories, and tags. A user belongs to one or more boards via
 * [BoardMembershipEntity]; a board with a single member is effectively private. The id is
 * assigned by the service layer (so the board's DEK and membership can be created in the same
 * unit of work). [name] is encrypted under the board's DEK — see `BoardCryptoService`.
 *
 * Updates write only the changed columns, so an owner renaming the board can't undo another owner
 * who is switching AI off at the same moment.
 */
@Entity
@DynamicUpdate
@Table(name = "board")
class BoardEntity {
    @Id
    var id: UUID? = null

    @Column
    var name: ByteArray? = null

    /** Cosmetic mascot id (plaintext, shared by all members). Null is read as the default mascot. */
    @Column
    var mascot: String? = null

    /** Whether the app's own AI may read this board. Set by its owners; see `AiAccessService`. */
    @Column(name = "ai_enabled", nullable = false)
    var aiEnabled: Boolean = true

    /** The same for assistants that members connect over MCP. */
    @Column(name = "external_ai_enabled", nullable = false)
    var externalAiEnabled: Boolean = true

    @Column(name = "created_at", nullable = false)
    var createdAt: Instant? = null
}
