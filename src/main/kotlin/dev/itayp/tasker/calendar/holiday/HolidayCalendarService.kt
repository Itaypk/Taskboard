package dev.itayp.tasker.calendar.holiday

import dev.itayp.tasker.calendar.source.CalendarOccurrence
import dev.itayp.tasker.calendar.source.CalendarSourceProperties
import dev.itayp.tasker.calendar.source.IcsFetchError
import dev.itayp.tasker.calendar.source.IcsFetchException
import dev.itayp.tasker.calendar.source.IcsFetcher
import dev.itayp.tasker.calendar.source.IcsParser
import dev.itayp.tasker.calendar.source.ParsedCalendar
import dev.itayp.tasker.service.UserSettingsService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.ResponseStatus
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** What Settings shows: the user's regions, the ones they can pick, and a suggestion from their time zone. */
data class HolidayRegionsView(
    val regions: List<String>,
    val available: List<String>,
    val suggested: String?,
)

/** One region's holidays over a window, or why they couldn't be read. */
data class HolidayReading(
    val region: String,
    val holidays: List<CalendarOccurrence>,
    /** The description most of this calendar's holidays share ("Public holiday"), so only the unusual ones get theirs shown. */
    val commonDescription: String?,
    val error: IcsFetchError?,
)

@ResponseStatus(HttpStatus.BAD_REQUEST)
class InvalidHolidayRegionsException(message: String) : RuntimeException(message)

@ResponseStatus(HttpStatus.NOT_FOUND)
class HolidayCalendarsDisabledException : RuntimeException("Holiday calendars are off on this instance")

/**
 * Public holiday calendars for the planner (GitHub issue #413).
 *
 * A user picks up to [MAX_REGIONS] regions; the codes are stored on their settings. The calendars
 * are the same for everyone, so they're cached per region and language and shared across users:
 * fresh for [FRESH_FOR], then revalidated with the ETag the provider sent. If a refresh fails, the
 * last good copy keeps serving for up to [STALE_FOR], so one bad fetch doesn't make holidays vanish
 * from a plan. Calendars are only read when a planning conversation is assembled.
 *
 * The URLs come from [HolidayCatalog], never from a user, so they're fetched as trusted.
 */
@Service
class HolidayCalendarService(
    private val catalog: HolidayCatalog,
    private val userSettingsService: UserSettingsService,
    private val fetcher: IcsFetcher,
    private val parser: IcsParser,
    private val properties: CalendarSourceProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) : DisposableBean {
    private val log = LoggerFactory.getLogger(HolidayCalendarService::class.java)

    private data class Key(val region: String, val language: String)

    private class Snapshot(
        val calendar: ParsedCalendar,
        val validators: IcsFetcher.Validators,
        val commonDescription: String?,
        val fetchedAt: Instant,
        val checkedAt: Instant,
    )

    private val snapshots = ConcurrentHashMap<Key, Snapshot>()
    private val executor = Executors.newVirtualThreadPerTaskExecutor()

    val enabled: Boolean get() = properties.holidaysEnabled

    fun view(userId: UUID): HolidayRegionsView {
        requireEnabled()
        val settings = userSettingsService.getOrCreate(userId)
        return HolidayRegionsView(
            regions = regionsOf(userId),
            available = catalog.regions,
            suggested = catalog.suggestFor(settings.timeZone),
        )
    }

    /** Replaces the user's regions. Codes are matched case-insensitively and must be in the catalog. */
    fun update(userId: UUID, requested: List<String>): HolidayRegionsView {
        requireEnabled()
        val regions = requested.map { it.trim().uppercase() }.distinct()
        if (regions.size > MAX_REGIONS) throw InvalidHolidayRegionsException("At most $MAX_REGIONS regions")
        regions.firstOrNull { !catalog.isKnown(it) }?.let { throw InvalidHolidayRegionsException("Unknown region: $it") }
        userSettingsService.saveHolidayRegions(userId, regions)
        log.info("Holiday regions set for user {}: {}", userId, regions.size)
        return view(userId)
    }

    /**
     * The user's holidays between [from] and [to], one reading per region, in their language where
     * the provider has it. A region that can't be read (and has no usable stale copy) comes back with
     * its error. Empty when the feature is off or the user picked no region.
     */
    fun readWindow(userId: UUID, from: Instant, to: Instant, zone: ZoneId, preferredLanguage: String?): List<HolidayReading> {
        if (!enabled) return emptyList()
        val regions = regionsOf(userId)
        if (regions.isEmpty()) return emptyList()
        val language = HolidayCatalog.languageFor(preferredLanguage)

        val pending = regions.map { region -> region to executor.submit<Snapshot> { snapshotFor(Key(region, language)) } }
        val deadline = clock.instant().plus(READ_DEADLINE)
        return pending.map { (region, future) ->
            val remaining = Duration.between(clock.instant(), deadline).toMillis().coerceAtLeast(0)
            try {
                val snapshot = future.get(remaining, TimeUnit.MILLISECONDS)
                HolidayReading(region, snapshot.calendar.occurrences(from, to, zone), snapshot.commonDescription, null)
            } catch (_: TimeoutException) {
                future.cancel(true)
                HolidayReading(region, emptyList(), null, IcsFetchError.TIMEOUT)
            } catch (e: ExecutionException) {
                HolidayReading(region, emptyList(), null, (e.cause as? IcsFetchException)?.error ?: IcsFetchError.UNREACHABLE)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                HolidayReading(region, emptyList(), null, IcsFetchError.TIMEOUT)
            }
        }
    }

    /** Stored regions the catalog still knows (an entry could be dropped if the provider loses it). */
    private fun regionsOf(userId: UUID): List<String> = userSettingsService.holidayRegions(userId).filter(catalog::isKnown)

    private fun snapshotFor(key: Key): Snapshot {
        val now = clock.instant()
        val cached = snapshots[key]
        if (cached != null && now.isBefore(cached.checkedAt.plus(FRESH_FOR))) return cached
        return try {
            when (val result = fetcher.fetch(catalog.calendarUri(key.region, key.language), IcsFetcher.AddressPolicy.TRUSTED, cached?.validators)) {
                is IcsFetcher.Result.NotModified -> {
                    count("not_modified")
                    // Only sent when we had validators, i.e. a cached copy.
                    val unchanged = checkNotNull(cached)
                    Snapshot(unchanged.calendar, unchanged.validators, unchanged.commonDescription, unchanged.fetchedAt, now)
                }
                is IcsFetcher.Result.Fetched -> {
                    val calendar = parser.parse(result.body)
                    count("ok")
                    Snapshot(calendar, result.validators, commonDescription(calendar, now), now, now)
                }
            }.also { snapshots[key] = it }
        } catch (e: IcsFetchException) {
            count(e.error.name.lowercase())
            log.warn("Couldn't refresh the {} holiday calendar ({}): {}", key.region, key.language, e.error)
            if (cached != null && now.isBefore(cached.fetchedAt.plus(STALE_FOR))) cached else throw e
        }
    }

    /** The description most holidays in the coming year share, e.g. "Public holiday"; regional ones differ. */
    private fun commonDescription(calendar: ParsedCalendar, now: Instant): String? =
        calendar.occurrences(now.minus(Duration.ofDays(183)), now.plus(Duration.ofDays(183)), ZoneId.of("UTC"))
            .mapNotNull { it.description }
            .groupingBy { it }.eachCount()
            .maxByOrNull { it.value }?.key

    private fun count(outcome: String) =
        meterRegistry.counter("tasker.holiday_calendar.fetches", "outcome", outcome).increment()

    private fun requireEnabled() {
        if (!enabled) throw HolidayCalendarsDisabledException()
    }

    override fun destroy() {
        executor.shutdownNow()
    }

    companion object {
        const val MAX_REGIONS = 3
        val FRESH_FOR: Duration = Duration.ofHours(24)
        val STALE_FOR: Duration = Duration.ofDays(7)
        private val READ_DEADLINE: Duration = Duration.ofSeconds(15)
    }
}
