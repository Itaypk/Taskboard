package dev.itayp.tasker.taskimport

import dev.itayp.tasker.limits.UsageLimit
import dev.itayp.tasker.limits.UsageLimitException
import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.EmailLoginOutcome
import dev.itayp.tasker.service.UserAuthService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import java.util.UUID

/** The usage limits (#431) refuse an import at the summary step, before anything is written. */
@SpringBootTest(properties = ["tasker.limits.tags-per-board=2"])
@ActiveProfiles("dev")
class TaskImportLimitsIntegrationTest(
    @Autowired val importService: TaskImportService,
    @Autowired val userAuthService: UserAuthService,
    @Autowired val membershipService: BoardMembershipService,
) {
    private val fixture = javaClass.getResourceAsStream("/taskimport/todoist-project.csv")!!.readAllBytes()

    private fun register(): UUID =
        (userAuthService.loginByEmail("limits-${UUID.randomUUID()}@example.com") as EmailLoginOutcome.Success).user.id!!

    private fun request(confirm: Boolean) =
        TaskImportRequest(fixture, "Household.csv", "todoist-csv", null, null, includeDuplicates = false, confirm = confirm)

    @Test
    fun `refuses an import whose new tags pass the per-board limit, before writing`() {
        val userId = register()
        val boardsBefore = membershipService.listBoardIds(userId)

        // The fixture's tasks carry three distinct labels; the limit here is two.
        assertThatThrownBy { importService.import(userId, request(confirm = false)) }
            .isInstanceOfSatisfying(UsageLimitException::class.java) { assertThat(it.limit).isEqualTo(UsageLimit.TAGS_PER_BOARD) }
        assertThatThrownBy { importService.import(userId, request(confirm = true)) }
            .isInstanceOf(UsageLimitException::class.java)
        assertThat(membershipService.listBoardIds(userId)).isEqualTo(boardsBefore)
    }
}
