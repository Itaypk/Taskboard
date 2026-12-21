package dev.itayp.tasker.net

import okhttp3.Dns
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.time.Duration

/**
 * One HTTP request to a URL that someone outside the server chose: a user's calendar address
 * (#347) or an MCP client's metadata document (#379). The callers decide what a response means;
 * this decides where a request may go and how much it may cost.
 *
 * With `guarded`, the SSRF check sits in OkHttp's [Dns] hook, which supplies the addresses the
 * connection is then opened to, so the address that was checked is the address connected to. That
 * covers DNS rebinding (a name resolving to a public address for a pre-check and to a private one
 * for the connection). OkHttp skips the hook for IP literals, so those are checked before sending.
 * Redirects are never followed here: a caller that follows them calls [send] again for each hop,
 * which checks the new address the same way.
 *
 * Bounded on every axis: connect and read timeouts, a call timeout that includes reading the body,
 * a size cap applied after decompression, no retries, no proxy (a proxy would resolve names on our
 * behalf and bypass the guard). Nothing here logs the URL or the body, which can be secrets.
 */
class GuardedHttpClient(
    private val userAgent: String,
    private val limits: Limits,
    /** Decides whether a resolved address may be connected to when `guarded`. */
    private val addressAllowed: (InetAddress) -> Boolean,
    /** Tests serve plain HTTP from a local server; production always requires HTTPS. */
    private val requireHttps: Boolean,
) {

    data class Limits(
        val maxBytes: Int,
        val connectTimeout: Duration,
        val readTimeout: Duration,
        /** One request, from resolving the name to the last byte of the body. */
        val callTimeout: Duration,
    )

    /** A response. [body] is read (and capped) only for a 2xx status. */
    class Reply(val status: Int, val headers: Headers, val body: ByteArray?)

    private val baseClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(limits.connectTimeout)
        .readTimeout(limits.readTimeout)
        .callTimeout(limits.callTimeout)
        .build()

    private val guardedClient = baseClient.newBuilder().dns(GuardedDns(addressAllowed)).build()

    /** Parses [raw] (or a redirect's `Location` against [base]) as a URL this client may request. */
    fun url(raw: String, base: HttpUrl? = null): HttpUrl {
        val url = if (base == null) raw.toHttpUrlOrNull() else base.resolve(raw.trim())
        if (url == null || (requireHttps && !url.isHttps)) throw GuardedFetchException(FetchFailure.NOT_HTTPS)
        return url
    }

    /**
     * Sends one GET to [url] with [headers].
     *
     * @throws GuardedFetchException for every failure to get a response, with a code that's safe to log.
     */
    fun get(url: HttpUrl, guarded: Boolean, headers: Map<String, String> = emptyMap()): Reply {
        if (guarded) checkLiteralAddress(url)
        val request = Request.Builder().url(url)
            .header("User-Agent", userAgent)
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()
        return try {
            (if (guarded) guardedClient else baseClient).newCall(request).execute().use { response ->
                val body = if (response.code in 200..299) {
                    val body = response.body
                    if (body.contentLength() > limits.maxBytes) throw GuardedFetchException(FetchFailure.TOO_LARGE)
                    body.byteStream().use(::readCapped)
                } else {
                    null
                }
                Reply(response.code, response.headers, body)
            }
        } catch (e: GuardedFetchException) {
            throw e
        } catch (e: IOException) {
            throw GuardedFetchException(classify(e))
        }
    }

    private fun readCapped(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > limits.maxBytes) throw GuardedFetchException(FetchFailure.TOO_LARGE)
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    /** OkHttp connects to IP-literal hosts without asking [Dns], so they're checked here. */
    private fun checkLiteralAddress(url: HttpUrl) {
        val host = url.host
        val literal = host.contains(':') || IPV4_LITERAL.matches(host)
        if (literal && !addressAllowed(InetAddress.getByName(host))) throw GuardedFetchException(FetchFailure.BLOCKED_ADDRESS)
    }

    private fun classify(e: IOException): FetchFailure {
        var cause: Throwable? = e
        while (cause != null) {
            when (cause) {
                is BlockedAddressException -> return FetchFailure.BLOCKED_ADDRESS
                // OkHttp's timeouts: SocketTimeoutException (connect/read) and a plain
                // InterruptedIOException("timeout") for the call timeout.
                is InterruptedIOException -> return FetchFailure.TIMEOUT
            }
            cause = cause.cause
        }
        return FetchFailure.UNREACHABLE
    }

    /** Refuses names that resolve to any address [allowed] rejects (all of them, not just the first). */
    private class GuardedDns(private val allowed: (InetAddress) -> Boolean) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addresses = Dns.SYSTEM.lookup(hostname)
            if (addresses.isEmpty() || !addresses.all(allowed)) throw BlockedAddressException()
            return addresses
        }
    }

    /** An [UnknownHostException], so OkHttp treats it as a resolution failure and gives up. */
    private class BlockedAddressException : UnknownHostException("blocked address")

    companion object {
        private val IPV4_LITERAL = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    }
}

/** Why [GuardedHttpClient] got no response. Safe to log: never carries the URL. */
enum class FetchFailure {
    /** Not an `https` URL (or not a URL at all). */
    NOT_HTTPS,

    /** The host resolves to an address the server mustn't reach (loopback, private, link-local, …). */
    BLOCKED_ADDRESS,

    /** The body is over the cap. */
    TOO_LARGE,

    TIMEOUT,

    /** DNS failure, refused connection, TLS failure. */
    UNREACHABLE,
}

class GuardedFetchException(val failure: FetchFailure) : RuntimeException(failure.name) {
    // A code is all callers need; no stack trace for an expected outcome.
    override fun fillInStackTrace(): Throwable = this
}
