package dev.itayp.tasker.notification.digest

/**
 * Where the daily digest goes (#426). Strictly this channel, no fallback: when it can't be
 * reached at send time, that day's digest is skipped.
 */
enum class DailyDigestChannel {
    /** The Telegram bot, with the digest's buttons. Needs a reachable chat. */
    TELEGRAM,

    /** The account's verified email address, through the scheduling sender. */
    EMAIL;

    companion object {
        /** Lenient parse for stored and imported values: anything unknown is [TELEGRAM]. */
        fun fromName(name: String?): DailyDigestChannel =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: TELEGRAM
    }
}
