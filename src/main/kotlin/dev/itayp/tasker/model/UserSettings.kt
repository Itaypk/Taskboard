package dev.itayp.tasker.model

import dev.itayp.tasker.calendar.CalendarDelivery
import dev.itayp.tasker.notification.digest.DailyDigestChannel
import java.util.UUID

/**
 * Plaintext, decrypted view of a user's settings. Services produce this from
 * UserSettingsEntity via UserCryptoService so callers never see ciphertext.
 */
data class UserSettings(
    val userId: UUID,
    val displayName: String?,
    val contextBlock: String?,
    val timeZone: String,
    val preferredLanguage: String,
    val calendarDelivery: CalendarDelivery = CalendarDelivery.NONE,
    val appReminders: Boolean = true,
    val gender: String?,
    val agentDescription: String?,
    val planningCron: String?,
    val weekStartDay: String?,
    val autoArchiveDays: Int?,
    /** The app's own AI. */
    val aiEnabled: Boolean = false,
    /** Assistants the user connects over MCP. */
    val externalAiEnabled: Boolean = true,
    val aiEnhancedReminders: Boolean = true,
    /** The stuck-task helper at the start of planning (#232). */
    val taskHelperEnabled: Boolean = true,
    val aiTier: String = "none",
    val dailyDigestEnabled: Boolean = true,
    val dailyDigestDueTasks: Boolean = true,
    val dailyDigestCron: String = DEFAULT_DAILY_DIGEST_CRON,
    val dailyDigestChannel: DailyDigestChannel = DailyDigestChannel.TELEGRAM,
    val dailyDigestBoardChanges: Boolean = true,
    val dailyDigestBoardEdits: Boolean = true,
    /** The "What's new" page has entries this user hasn't seen. */
    val whatsNewUnseen: Boolean = false,
) {
    companion object {
        /** 08:00 every day, in the user's time zone. */
        const val DEFAULT_DAILY_DIGEST_CRON = "0 0 8 * * *"
    }
}
