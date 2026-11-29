package dev.itayp.tasker.calendar.holiday

import dev.itayp.tasker.calendar.CalendarDelivery
import dev.itayp.tasker.calendar.source.CalendarSourceProperties
import dev.itayp.tasker.calendar.source.IcsFetchError
import dev.itayp.tasker.calendar.source.IcsFetchException
import dev.itayp.tasker.calendar.source.IcsFetcher
import dev.itayp.tasker.calendar.source.IcsParser
import dev.itayp.tasker.model.UserSettings
import dev.itayp.tasker.service.UserSettingsService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class HolidayCalendarServiceTest {

    @Mock private lateinit var userSettingsService: UserSettingsService
    @Mock private lateinit var fetcher: IcsFetcher

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private var now = Instant.parse("2026-12-01T10:00:00Z")
    private val clock = object : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = now
    }
    private val zone = ZoneId.of("Asia/Jerusalem")
    private val from = Instant.parse("2026-12-06T22:00:00Z")
    private val to = Instant.parse("2026-12-13T22:00:00Z")
    private var stored = listOf("IL")

    private val ics = """
        BEGIN:VCALENDAR
        VERSION:2.0
        PRODID:test
        BEGIN:VEVENT
        UID:20261208_a@google.com
        DTSTART;VALUE=DATE:20261208
        DTEND;VALUE=DATE:20261209
        SUMMARY:Holiday A
        DESCRIPTION:Public holiday
        TRANSP:TRANSPARENT
        END:VEVENT
        BEGIN:VEVENT
        UID:20261210_b@google.com
        DTSTART;VALUE=DATE:20261210
        DTEND;VALUE=DATE:20261211
        SUMMARY:Holiday B
        DESCRIPTION:Public holiday in the north\nTo hide observances, go to Settings
        TRANSP:TRANSPARENT
        END:VEVENT
        BEGIN:VEVENT
        UID:20270101_c@google.com
        DTSTART;VALUE=DATE:20270101
        DTEND;VALUE=DATE:20270102
        SUMMARY:New Year
        DESCRIPTION:Public holiday
        TRANSP:TRANSPARENT
        END:VEVENT
        END:VCALENDAR
    """.trimIndent().replace("\n", "\r\n").toByteArray()

    private val validators = IcsFetcher.Validators("\"v1\"", null)
    private lateinit var service: HolidayCalendarService

    @BeforeEach
    fun setUp() {
        service = HolidayCalendarService(
            HolidayCatalog(), userSettingsService, fetcher, IcsParser(), CalendarSourceProperties(), SimpleMeterRegistry(), clock,
        )
        whenever(userSettingsService.holidayRegions(userId)).thenAnswer { stored }
        whenever(userSettingsService.saveHolidayRegions(eq(userId), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            stored = it.arguments[1] as List<String>
            Unit
        }
        whenever(userSettingsService.getOrCreate(userId)).thenReturn(settings("Asia/Jerusalem"))
    }

    @AfterEach
    fun tearDown() = service.destroy()

    @Test
    fun `stores regions normalized and refuses unknown ones or too many`() {
        val view = service.update(userId, listOf(" il", "US", "IL"))

        assertEquals(listOf("IL", "US"), view.regions)
        assertEquals("IL", view.suggested)
        assertFailsWith<InvalidHolidayRegionsException> { service.update(userId, listOf("XX")) }
        assertFailsWith<InvalidHolidayRegionsException> { service.update(userId, listOf("IL", "US", "GB", "DE")) }
        assertEquals(listOf("IL", "US"), stored)
    }

    @Test
    fun `reads the window in the user's language and notes the calendar's usual description`() {
        fetches(IcsFetcher.Result.Fetched(ics, validators))

        val reading = service.readWindow(userId, from, to, zone, "he-IL").single()

        assertEquals("IL", reading.region)
        assertEquals(listOf("Holiday A", "Holiday B"), reading.holidays.map { it.summary })
        assertEquals("Public holiday in the north", reading.holidays[1].description)
        assertEquals("Public holiday", reading.commonDescription)
        assertNull(reading.error)
        verify(fetcher).fetch(eq(HolidayCatalog().calendarUri("IL", "he")), eq(IcsFetcher.AddressPolicy.TRUSTED), anyOrNull())
    }

    @Test
    fun `shares one fetch for a day, then revalidates with the ETag`() {
        fetches(IcsFetcher.Result.Fetched(ics, validators))
        service.readWindow(userId, from, to, zone, "en")
        service.readWindow(userId, from, to, zone, "en")
        verify(fetcher, times(1)).fetch(any(), any(), anyOrNull())

        now = now.plus(Duration.ofHours(25))
        whenever(fetcher.fetch(any(), any(), eq(validators))).thenReturn(IcsFetcher.Result.NotModified)
        val reading = service.readWindow(userId, from, to, zone, "en").single()

        assertEquals(2, reading.holidays.size)
        verify(fetcher).fetch(any(), any(), eq(validators))
    }

    @Test
    fun `keeps serving the last good copy for a week when a refresh fails`() {
        fetches(IcsFetcher.Result.Fetched(ics, validators))
        service.readWindow(userId, from, to, zone, "en")

        whenever(fetcher.fetch(any(), any(), anyOrNull())).thenThrow(IcsFetchException(IcsFetchError.UNREACHABLE))
        now = now.plus(Duration.ofDays(3))
        assertEquals(2, service.readWindow(userId, from, to, zone, "en").single().holidays.size)

        now = now.plus(Duration.ofDays(5))
        val reading = service.readWindow(userId, from, to, zone, "en").single()
        assertEquals(IcsFetchError.UNREACHABLE, reading.error)
        assertEquals(emptyList(), reading.holidays)
    }

    @Test
    fun `reads nothing when the user has no region or the feature is off`() {
        stored = emptyList()
        assertEquals(emptyList(), service.readWindow(userId, from, to, zone, "en"))

        stored = listOf("IL")
        val off = HolidayCalendarService(
            HolidayCatalog(), userSettingsService, fetcher, IcsParser(),
            CalendarSourceProperties(holidaysEnabled = false), SimpleMeterRegistry(), clock,
        )
        assertEquals(emptyList(), off.readWindow(userId, from, to, zone, "en"))
        assertFailsWith<HolidayCalendarsDisabledException> { off.view(userId) }
        verify(fetcher, never()).fetch(any(), any(), anyOrNull())
        off.destroy()
    }

    private fun fetches(result: IcsFetcher.Result) {
        whenever(fetcher.fetch(any(), any(), anyOrNull())).thenReturn(result)
    }

    private fun settings(timeZone: String) = UserSettings(
        userId = userId,
        displayName = null,
        contextBlock = null,
        timeZone = timeZone,
        preferredLanguage = "en",
        calendarDelivery = CalendarDelivery.NONE,
        gender = null,
        agentDescription = null,
        planningCron = null,
        weekStartDay = null,
        autoArchiveDays = null,
    )
}
