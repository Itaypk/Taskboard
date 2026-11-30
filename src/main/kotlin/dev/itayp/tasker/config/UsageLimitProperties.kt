package dev.itayp.tasker.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Count caps on what an account and a board can hold (GitHub issue #431). They exist to stop runaway
 * growth (a script looping on the external API, repeated imports or board copies), not to ration real
 * use, so the defaults sit far above anything a person builds by hand. Enforced by
 * [dev.itayp.tasker.limits.UsageLimitService]; see `docs/CONFIGURATION.md`.
 */
@ConfigurationProperties("tasker.limits")
data class UsageLimitProperties(
    /** Open (to-do) tasks on one board. Done and archived tasks don't count. */
    val openTasksPerBoard: Int = 5_000,
    /** Open tasks across every board the user is a member of, shared boards included. */
    val openTasksPerAccount: Int = 20_000,
    /** All tasks on one board, done and archived included: the ceiling on history. */
    val totalTasksPerBoard: Int = 50_000,
    /** Board memberships per account: owned and joined boards alike. */
    val boardsPerAccount: Int = 50,
    val categoriesPerBoard: Int = 200,
    val tagsPerBoard: Int = 500,
)
