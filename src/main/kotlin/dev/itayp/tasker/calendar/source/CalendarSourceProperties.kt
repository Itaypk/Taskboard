package dev.itayp.tasker.calendar.source

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Reading other calendars over ICS (`tasker.calendar-sources`): the user's own private addresses
 * (GitHub issue #347) and public holiday calendars (#413).
 */
@ConfigurationProperties("tasker.calendar-sources")
data class CalendarSourceProperties(
    /** Lets users add their private calendar addresses for the planner. Only offered where AI is on. */
    val enabled: Boolean = true,
    /**
     * Lets user-supplied addresses resolve to private, loopback or link-local hosts. Off by
     * default: with it on, anyone who can sign up can make the server fetch from its own network.
     * Only for a self-hosted instance whose users read e.g. a Nextcloud on the same LAN.
     */
    val allowPrivateAddresses: Boolean = false,
    /**
     * Lets users add public holiday calendars for the planner (#413). These are fetched from Google
     * by the server (no user data is sent), so an instance that mustn't call out can turn them off.
     * Only offered where AI is on.
     */
    val holidaysEnabled: Boolean = true,
)
