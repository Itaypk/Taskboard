package dev.itayp.tasker.calendar.holiday

import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Properties

/**
 * The public holiday calendars a user can pick (GitHub issue #413), by ISO 3166-1 region code.
 *
 * Users only ever choose a region; the code is what's stored, and this catalog turns it into a
 * provider URL. Today the provider is Google's public holiday calendars, an undocumented endpoint:
 * if it changes or goes away, only this class and its resource file change, never user data.
 * `tools/verify-holiday-calendars.sh` checks every entry against Google.
 */
@Component
class HolidayCatalog {

    /** Region code (upper case) → Google's calendar name, e.g. `IL` → `jewish`. */
    private val googleNames: Map<String, String> = load(CATALOG).mapKeys { it.key.uppercase() }

    /** Time zone id → region code, for the suggestion only. */
    private val zoneRegions: Map<String, String> = load(ZONES)

    /** Every region a user can pick, sorted by code. */
    val regions: List<String> = googleNames.keys.sorted()

    fun isKnown(region: String): Boolean = region in googleNames

    /**
     * The region to offer a user who has none yet, from their time zone, if we have a calendar for
     * it. Only a suggestion: nothing is on until the user confirms.
     */
    fun suggestFor(timeZone: String): String? = zoneRegions[timeZone]?.takeIf { it in googleNames }

    /**
     * The calendar's address, in [language] where Google has it (event names often stay in English
     * either way). Official holidays only: without `.official` Google adds observances, hundreds a
     * year in some regions.
     */
    fun calendarUri(region: String, language: String): URI {
        val name = requireNotNull(googleNames[region]) { "Unknown holiday region" }
        val id = "$language.$name.official#holiday@group.v.calendar.google.com"
        return URI("https://calendar.google.com/calendar/ical/${URLEncoder.encode(id, StandardCharsets.UTF_8)}/public/basic.ics")
    }

    companion object {
        private const val CATALOG = "calendar/holiday-regions.properties"
        private const val ZONES = "calendar/zone-regions.properties"

        /** Languages Google has holiday calendars in, of the ones the app speaks; others read English. */
        private val LANGUAGES = setOf("en", "he", "ru", "ar")

        /** `he-IL` → `he`; anything Google or the app doesn't cover → `en`. */
        fun languageFor(preferredLanguage: String?): String =
            preferredLanguage?.substringBefore('-')?.substringBefore('_')?.lowercase()?.takeIf { it in LANGUAGES } ?: "en"

        private fun load(path: String): Map<String, String> {
            val properties = Properties()
            ClassPathResource(path).inputStream.use { properties.load(it) }
            return properties.stringPropertyNames().associateWith { properties.getProperty(it).trim() }
        }
    }
}
