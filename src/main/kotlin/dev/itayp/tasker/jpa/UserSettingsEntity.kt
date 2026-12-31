package dev.itayp.tasker.jpa

import dev.itayp.tasker.calendar.CalendarDelivery
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import dev.itayp.tasker.model.UserSettings
import dev.itayp.tasker.notification.digest.DailyDigestChannel
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "user_settings")
class UserSettingsEntity {
    @Id
    @Column(name = "user_id")
    var userId: UUID? = null

    @Column(name = "display_name")
    var displayName: ByteArray? = null

    @Column(name = "context_block")
    var contextBlock: ByteArray? = null

    @Column(name = "time_zone", nullable = false)
    var timeZone: String = "UTC"

    @Column(name = "preferred_language", nullable = false)
    var preferredLanguage: String = "en-US"

    /** A [dev.itayp.tasker.calendar.CalendarDelivery] name. Change it through [calendarDeliveryMode], which keeps the legacy column in sync. */
    @Column(name = "calendar_delivery", nullable = false)
    var calendarDelivery: String = "NONE"

    /** Public holiday regions the planner reads (#413): comma-separated ISO codes, or null. Change through `HolidayCalendarService`. */
    @Column(name = "holiday_regions")
    var holidayRegions: String? = null

    /**
     * Legacy: true exactly when [calendarDelivery] is EMAIL. Superseded by it (changeset 020) but
     * still written, so rolling back to an earlier release keeps each user's invite setting.
     */
    @Column(name = "calendar_invite_email", nullable = false)
    var calendarInviteEmail: Boolean = false

    var calendarDeliveryMode: CalendarDelivery
        get() = CalendarDelivery.fromName(calendarDelivery)
        set(value) {
            calendarDelivery = value.name
            calendarInviteEmail = value == CalendarDelivery.EMAIL
        }

    @Column(name = "app_reminders", nullable = false)
    var appReminders: Boolean = true

    @Column(name = "gender")
    var gender: String? = null

    @Column(name = "agent_description")
    var agentDescription: ByteArray? = null

    @Column(name = "planning_cron")
    var planningCron: String? = null

    @Column(name = "week_start_day")
    var weekStartDay: String? = null

    @Column(name = "auto_archive_days")
    var autoArchiveDays: Int? = null

    // Both default off: a fresh row is ungranted (ai_tier = "none") until
    // UserSettingsService.initializeForNewUser decides otherwise, and ai_enabled has nothing to
    // gate yet. See dev.itayp.tasker.ai.access.AiTier.
    @Column(name = "ai_enabled", nullable = false)
    var aiEnabled: Boolean = false

    /** Assistants the user connects over MCP. Not tied to the tier: they bring their own model. */
    @Column(name = "external_ai_enabled", nullable = false)
    var externalAiEnabled: Boolean = true

    @Column(name = "ai_enhanced_reminders", nullable = false)
    var aiEnhancedReminders: Boolean = true

    /** The stuck-task helper at the start of planning (#232, docs/PROACTIVE-TASK-HELPER.md). */
    @Column(name = "task_helper_enabled", nullable = false)
    var taskHelperEnabled: Boolean = true

    /** When the helper last asked about a task, for its once-a-month cap. */
    @Column(name = "task_helper_last_offered_at")
    var taskHelperLastOfferedAt: Instant? = null

    @Column(name = "ai_tier", nullable = false)
    var aiTier: String = "none"

    @Column(name = "daily_digest_enabled", nullable = false)
    var dailyDigestEnabled: Boolean = true

    @Column(name = "daily_digest_due_tasks", nullable = false)
    var dailyDigestDueTasks: Boolean = true

    /** The digest's "On your shared boards" section (#427). */
    @Column(name = "daily_digest_board_changes", nullable = false)
    var dailyDigestBoardChanges: Boolean = true

    /** Whether that section lists plain edits too. */
    @Column(name = "daily_digest_board_edits", nullable = false)
    var dailyDigestBoardEdits: Boolean = true

    /** Spring 6-field cron in the user's zone, restricted to at most once a day (see docs/DAILY-DIGEST.md). */
    @Column(name = "daily_digest_cron", nullable = false)
    var dailyDigestCron: String = UserSettings.DEFAULT_DAILY_DIGEST_CRON

    /** A [dev.itayp.tasker.notification.digest.DailyDigestChannel] name; read through [dailyDigestChannelMode]. */
    @Column(name = "daily_digest_channel", nullable = false)
    var dailyDigestChannel: String = DailyDigestChannel.TELEGRAM.name

    var dailyDigestChannelMode: DailyDigestChannel
        get() = DailyDigestChannel.fromName(dailyDigestChannel)
        set(value) {
            dailyDigestChannel = value.name
        }

    /** The digest scheduler's watermark: when the digest was last evaluated (sent, empty or skipped). */
    @Column(name = "daily_digest_last_run_at")
    var dailyDigestLastRunAt: Instant? = null

    /** How many "What's new" entries the page had when the user last opened it (see `WhatsNew`); null: never. */
    @Column(name = "whats_new_seen_count")
    var whatsNewSeenCount: Int? = null
}
