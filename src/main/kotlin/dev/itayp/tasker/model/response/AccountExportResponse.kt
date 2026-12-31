package dev.itayp.tasker.model.response

import dev.itayp.tasker.model.UserSettings
import dev.itayp.tasker.model.request.RecurrenceInput
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.PositiveOrZero
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size

/**
 * Round-trippable account snapshot used by both `GET /account/export` and
 * `POST /account/import`. Spec lives in `docs/export-format-v3.md`; bump
 * [formatVersion] when the schema changes.
 *
 * v3 drops internal database ids from the wire format: the user id and the
 * per-row category/tag/task ids were exported but are pure internal detail.
 * Tasks now reference their category/tags by **position** in the board's
 * `categories`/`tags` arrays instead of by id.
 */
data class AccountExportResponse(
    @field:Positive
    val formatVersion: Int = 3,
    val exportedAt: String,
    @field:Valid
    val user: UserExport,
    @field:Valid
    val settings: SettingsExport?,
    val boards: List<@Valid BoardExport>,
)

data class BoardExport(
    @field:NotBlank @field:Size(max = 255)
    val name: String,
    @field:NotBlank @field:Size(max = 50)
    val role: String,
    val categories: List<@Valid CategoryExport>,
    val tags: List<@Valid TagExport>,
    val tasks: List<@Valid TaskExport>,
    /** The board's own AI switches. Null in files from before they existed, which import as on. */
    val aiEnabled: Boolean? = null,
    val externalAiEnabled: Boolean? = null,
)

data class UserExport(
    @field:Size(max = 255)
    val telegramUsername: String?,
    @field:Size(max = 255)
    val telegramFirstName: String?,
    val email: String?,
    @field:Size(max = 320)
    val createdAt: String?,
    /**
     * Chat accounts linked on messaging channels: which channel and since when, never the
     * account's identifier. Export-only; import ignores it (a link has to be re-made from the
     * chat account itself). Defaulted so earlier files still import.
     */
    val messagingLinks: List<@Valid MessagingLinkExport> = emptyList(),
)

data class MessagingLinkExport(
    @field:NotBlank @field:Size(max = 16)
    val channel: String,
    @field:NotBlank @field:Size(max = 64)
    val linkedAt: String,
)

data class SettingsExport(
    @field:Size(max = 255)
    val displayName: String?,
    @field:Size(max = 4096)
    val contextBlock: String?,
    @field:NotBlank @field:Size(max = 100)
    val timeZone: String,
    @field:NotBlank @field:Size(max = 10)
    val preferredLanguage: String,
    /** Kept for older readers and older export files; [calendarDelivery] wins when present. */
    val calendarInviteEmail: Boolean = false,
    @field:Size(max = 16)
    val calendarDelivery: String? = null,
    val appReminders: Boolean = true,
    @field:Size(max = 20)
    val gender: String?,
    @field:Size(max = 10_000)
    val agentDescription: String?,
    @field:Size(max = 64)
    val planningCron: String?,
    @field:Size(max = 10)
    val weekStartDay: String?,
    val autoArchiveDays: Int?,
    val aiEnabled: Boolean = true,
    /** Null in exports from before the split, when [aiEnabled] covered connected assistants too. */
    val externalAiEnabled: Boolean? = null,
    val aiEnhancedReminders: Boolean = true,
    /** Defaulted so exports from before the stuck-task helper (#232) still import. */
    val taskHelperEnabled: Boolean = true,
    @field:Size(max = 32)
    val aiTier: String? = null,
    // Defaulted so exports from before the daily digest still import.
    val dailyDigestEnabled: Boolean = true,
    val dailyDigestDueTasks: Boolean = true,
    @field:Size(max = 64)
    val dailyDigestCron: String = UserSettings.DEFAULT_DAILY_DIGEST_CRON,
    /** TELEGRAM or EMAIL (#426); defaulted so older exports still import. */
    @field:Size(max = 16)
    val dailyDigestChannel: String = "TELEGRAM",
    /** Shared-board changes in the digest (#427); defaulted so older exports still import. */
    val dailyDigestBoardChanges: Boolean = true,
    val dailyDigestBoardEdits: Boolean = true,
    /** Public holiday countries (ISO codes, #413); defaulted so older exports still import. */
    @field:Size(max = 10)
    val holidayRegions: List<String> = emptyList(),
)

data class CategoryExport(
    @field:NotBlank @field:Size(max = 255)
    val label: String,
    @field:NotBlank @field:Size(max = 50)
    val swatchId: String,
)

data class TagExport(
    @field:NotBlank @field:Size(max = 255)
    val label: String,
    @field:NotBlank @field:Size(max = 50)
    val colorId: String,
    @field:Size(max = 1000)
    val description: String?,
)

data class TaskExport(
    @field:NotBlank @field:Size(max = 500)
    val title: String,
    @field:Size(max = 10_000)
    val description: String?,
    @field:Size(max = 2000) @field:Pattern(regexp = "^$|^https?://.*")
    val url: String?,
    @field:Size(max = 32)
    val priority: String?,
    @field:Pattern(regexp = "^$|^\\d{4}-\\d{2}-\\d{2}$")
    val deadline: String?,
    val estimatedMinutes: Int?,
    @field:NotBlank @field:Size(max = 32)
    val status: String,
    /** Position of this task's category in the board's `categories` array. */
    @field:PositiveOrZero
    val categoryIndex: Int,
    /** Positions of this task's tags in the board's `tags` array. */
    val tagIndexes: List<Int>,
    @field:NotBlank @field:Size(max = 255)
    val sortKey: String,
    @field:NotBlank
    val createdAt: String,
    val updatedAt: String?,
    @field:Pattern(regexp = "^$|^\\d{4}-\\d{2}-\\d{2}$")
    val relevantFrom: String?,
    /** Whether the task is excluded from the AI assistant's context. Defaults to false for older exports. */
    val hiddenFromAssistant: Boolean = false,
    /**
     * The recurrence rule, null for a one-off task (#460). Defaulted so earlier v3 files still import;
     * those lost their rules on export, so their recurring tasks come back as one-off ones.
     */
    @field:Valid
    val recurrence: RecurrenceInput? = null,
    /** Local date of the latest completion, on a recurring task and on each completed occurrence. */
    @field:Pattern(regexp = "^$|^\\d{4}-\\d{2}-\\d{2}$")
    val lastCompletedOn: String? = null,
)
