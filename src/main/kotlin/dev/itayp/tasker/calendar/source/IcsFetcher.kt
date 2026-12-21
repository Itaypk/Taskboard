package dev.itayp.tasker.calendar.source

import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.net.FetchFailure
import dev.itayp.tasker.net.GuardedFetchException
import dev.itayp.tasker.net.GuardedHttpClient
import dev.itayp.tasker.net.PublicAddresses
import okhttp3.HttpUrl
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import java.net.InetAddress
import java.net.URI
import java.time.Duration

/**
 * Downloads iCalendar files over HTTPS: users' private calendar addresses (GitHub issue #347) and,
 * with [AddressPolicy.TRUSTED], URLs the app builds itself (#413).
 *
 * Every hop goes through [GuardedHttpClient], which holds the SSRF guard (for
 * [AddressPolicy.USER_SUPPLIED]), the timeouts and the size cap. Redirects are followed here, by
 * hand, so each hop is checked again and must stay on `https`. Nothing here logs the URL or the body.
 */
@Component
class IcsFetcher(
    appProperties: AppProperties,
    private val limits: Limits,
    /** Decides whether a resolved address may be connected to for [AddressPolicy.USER_SUPPLIED]. */
    addressAllowed: (InetAddress) -> Boolean,
    /** Tests serve plain HTTP from a local server; production always requires HTTPS. */
    requireHttps: Boolean,
) {

    @Autowired
    constructor(properties: CalendarSourceProperties, appProperties: AppProperties) : this(
        appProperties, Limits(),
        addressAllowed = { properties.allowPrivateAddresses || PublicAddresses.isPublic(it) },
        requireHttps = true,
    )

    enum class AddressPolicy {
        /** A URL a user typed in: only public addresses. */
        USER_SUPPLIED,

        /** A URL the app built from its own configuration. */
        TRUSTED,
    }

    data class Limits(
        val maxBytes: Int = 10 * 1024 * 1024,
        val connectTimeout: Duration = Duration.ofSeconds(5),
        val readTimeout: Duration = Duration.ofSeconds(10),
        /** One request, from resolving the name to the last byte of the body. */
        val callTimeout: Duration = Duration.ofSeconds(15),
        val maxRedirects: Int = 3,
    )

    /** Validators from an earlier response, for a conditional request. */
    data class Validators(val etag: String?, val lastModified: String?)

    sealed interface Result {
        class Fetched(val body: ByteArray, val validators: Validators) : Result

        data object NotModified : Result
    }

    private val http = GuardedHttpClient(
        userAgent = "${appProperties.name} calendar reader (+${appProperties.baseUrl})",
        limits = GuardedHttpClient.Limits(limits.maxBytes, limits.connectTimeout, limits.readTimeout, limits.callTimeout),
        addressAllowed = addressAllowed,
        requireHttps = requireHttps,
    )

    /**
     * Fetches [uri], following up to [Limits.maxRedirects] redirects.
     *
     * @throws IcsFetchException for every failure, with a code that's safe to log and show.
     */
    fun fetch(uri: URI, policy: AddressPolicy, validators: Validators? = null): Result = try {
        fetchFollowingRedirects(uri, policy == AddressPolicy.USER_SUPPLIED, validators)
    } catch (e: GuardedFetchException) {
        throw IcsFetchException(e.failure.toIcsFetchError())
    }

    private fun fetchFollowingRedirects(uri: URI, guarded: Boolean, validators: Validators?): Result {
        val first = http.url(uri.toString())
        var current = first
        repeat(limits.maxRedirects + 1) {
            val headers = buildMap {
                put("Accept", "text/calendar, */*;q=0.5")
                // Conditional headers belong to the URL the caller asked for, not to a redirect target.
                if (current == first) {
                    validators?.etag?.let { put("If-None-Match", it) }
                    validators?.lastModified?.let { put("If-Modified-Since", it) }
                }
            }
            when (val step = handle(http.get(current, guarded, headers), current)) {
                is Step.Done -> return step.result
                is Step.Redirect -> current = step.location
            }
        }
        throw IcsFetchException(IcsFetchError.UNREACHABLE)
    }

    private sealed interface Step {
        class Done(val result: Result) : Step
        class Redirect(val location: HttpUrl) : Step
    }

    private fun handle(reply: GuardedHttpClient.Reply, current: HttpUrl): Step {
        val status = reply.status
        return when {
            status == 304 -> Step.Done(Result.NotModified)
            status in REDIRECTS -> {
                val location = reply.headers["Location"] ?: throw IcsFetchException(IcsFetchError.UNREACHABLE)
                Step.Redirect(http.url(location, base = current))
            }
            status == 404 || status == 410 -> throw IcsFetchException(IcsFetchError.NOT_FOUND)
            status == 401 || status == 403 -> throw IcsFetchException(IcsFetchError.UNAUTHORIZED)
            status !in 200..299 -> throw IcsFetchException(IcsFetchError.UNREACHABLE)
            else -> {
                val bytes = reply.body ?: throw IcsFetchException(IcsFetchError.NOT_A_CALENDAR)
                if (!looksLikeICalendar(bytes)) throw IcsFetchException(IcsFetchError.NOT_A_CALENDAR)
                Step.Done(
                    Result.Fetched(
                        bytes,
                        Validators(etag = reply.headers["ETag"], lastModified = reply.headers["Last-Modified"]),
                    ),
                )
            }
        }
    }

    private fun FetchFailure.toIcsFetchError() = when (this) {
        FetchFailure.NOT_HTTPS -> IcsFetchError.NOT_HTTPS
        FetchFailure.BLOCKED_ADDRESS -> IcsFetchError.BLOCKED_ADDRESS
        FetchFailure.TOO_LARGE -> IcsFetchError.TOO_LARGE
        FetchFailure.TIMEOUT -> IcsFetchError.TIMEOUT
        FetchFailure.UNREACHABLE -> IcsFetchError.UNREACHABLE
    }

    companion object {
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        /** True when [body] starts (after a BOM and blank lines) with `BEGIN:VCALENDAR`. */
        fun looksLikeICalendar(body: ByteArray): Boolean {
            var i = 0
            if (body.size >= 3 && body[0] == 0xEF.toByte() && body[1] == 0xBB.toByte() && body[2] == 0xBF.toByte()) i = 3
            while (i < body.size && body[i].toInt().toChar() in " \t\r\n") i++
            val marker = "BEGIN:VCALENDAR"
            if (body.size - i < marker.length) return false
            return marker.indices.all { k -> body[i + k].toInt().toChar().uppercaseChar() == marker[k] }
        }
    }
}
