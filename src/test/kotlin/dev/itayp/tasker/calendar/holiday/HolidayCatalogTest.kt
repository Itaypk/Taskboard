package dev.itayp.tasker.calendar.holiday

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HolidayCatalogTest {

    private val catalog = HolidayCatalog()

    @Test
    fun `builds Google's official-only calendar address, encoded`() {
        assertEquals(
            "https://calendar.google.com/calendar/ical/he.jewish.official%23holiday%40group.v.calendar.google.com/public/basic.ics",
            catalog.calendarUri("IL", "he").toString(),
        )
        assertEquals(
            "https://calendar.google.com/calendar/ical/en.saudiarabian.official%23holiday%40group.v.calendar.google.com/public/basic.ics",
            catalog.calendarUri("SA", "en").toString(),
        )
    }

    @Test
    fun `knows the regions our users are in, by ISO code only`() {
        listOf("IL", "US", "GB", "DE", "RU", "UA", "AE", "ZA").forEach { assertTrue(catalog.isKnown(it), it) }
        assertFalse(catalog.isKnown("il"))
        assertFalse(catalog.isKnown("XX"))
        assertTrue(catalog.regions.size > 200)
        assertEquals(catalog.regions.sorted(), catalog.regions)
    }

    @Test
    fun `suggests a region from the time zone, including old zone names`() {
        assertEquals("IL", catalog.suggestFor("Asia/Jerusalem"))
        assertEquals("IL", catalog.suggestFor("Asia/Tel_Aviv"))
        assertEquals("UA", catalog.suggestFor("Europe/Kiev"))
        assertEquals("US", catalog.suggestFor("America/New_York"))
        assertNull(catalog.suggestFor("UTC"))
        // Antarctica has a zone but no holiday calendar.
        assertNull(catalog.suggestFor("Antarctica/Casey"))
    }

    @Test
    fun `reads the app's languages, and English for anything else`() {
        assertEquals("he", HolidayCatalog.languageFor("he-IL"))
        assertEquals("ru", HolidayCatalog.languageFor("ru"))
        assertEquals("en", HolidayCatalog.languageFor("en-GB"))
        assertEquals("en", HolidayCatalog.languageFor("fr"))
        assertEquals("en", HolidayCatalog.languageFor(null))
    }
}
