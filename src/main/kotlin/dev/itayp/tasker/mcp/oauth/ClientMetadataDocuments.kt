package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.net.FetchFailure
import dev.itayp.tasker.net.GuardedFetchException
import dev.itayp.tasker.net.GuardedHttpClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.time.Duration

/**
 * Fetches and checks Client ID Metadata Documents (draft-ietf-oauth-client-id-metadata-document-03,
 * the MCP 2026-07-28 default): a client whose `client_id` is an `https` URL publishes its metadata
 * there, so it needs no registration.
 *
 * The URL is chosen by whoever starts an authorization, so the request goes through
 * [GuardedHttpClient] with the SSRF guard on, redirects are not followed (the draft forbids it),
 * and the body is capped at the draft's recommended 5 KB.
 */
class ClientMetadataDocuments(
    private val http: GuardedHttpClient,
    private val jsonMapper: JsonMapper,
    /** Tests serve plain HTTP from a local server; production always requires HTTPS. */
    private val requireHttps: Boolean = true,
) {

    /** What we keep from a document; everything else in it is ignored. */
    data class Document(
        val clientId: String,
        val clientName: String?,
        val redirectUris: List<String>,
        /** From the response's `Cache-Control`, when it gave one; the caller clamps it. */
        val maxAge: Duration?,
    )

    /**
     * Why a document can't be used. [transient] failures (timeouts, 5xx) leave an earlier copy usable;
     * the others mean the document is gone or wrong. [reason] is safe to log: never the URL.
     */
    class Failure(val reason: String, val transient: Boolean) : RuntimeException(reason) {
        override fun fillInStackTrace(): Throwable = this
    }

    fun fetch(clientId: String): Document {
        identifierProblem(clientId, requireHttps)?.let { throw Failure("invalid client_id URL: $it", transient = false) }
        val reply = try {
            http.get(http.url(clientId), guarded = true, headers = mapOf("Accept" to "application/json"))
        } catch (e: GuardedFetchException) {
            val transient = e.failure == FetchFailure.TIMEOUT || e.failure == FetchFailure.UNREACHABLE
            throw Failure("fetch failed: ${e.failure}", transient)
        }
        when {
            reply.status >= 500 || reply.status == 429 -> throw Failure("status ${reply.status}", transient = true)
            // Only 200 counts, and a redirect isn't followed (section 6).
            reply.status != 200 -> throw Failure("status ${reply.status}", transient = false)
        }
        val json = runCatching { jsonMapper.readTree(reply.body ?: ByteArray(0)) }.getOrNull()
        if (json == null || !json.isObject) throw Failure("not a JSON object", transient = false)
        return parse(clientId, json, maxAge(reply.headers.values("Cache-Control")))
    }

    private fun parse(clientId: String, json: JsonNode, maxAge: Duration?): Document {
        fun invalid(why: String): Nothing = throw Failure("invalid document: $why", transient = false)

        // Simple string comparison, no normalization (section 3).
        if (json.text("client_id") != clientId) invalid("client_id doesn't match the URL")
        if (json.has("client_secret") || json.has("client_secret_expires_at")) invalid("it has a client secret")
        // We only serve public clients. With neither field present, the draft says to assume `none`.
        // A client that lists the methods it can use is fine whenever `none` is one of them, whatever
        // it prefers: ChatGPT's document prefers `private_key_jwt` but supports `none`, and our metadata
        // offers only `none`, so that's what it uses here. It is then a public client like any other.
        val supportedMethods = json.strings("token_endpoint_auth_methods_supported")
        val declaredMethod = json.text("token_endpoint_auth_method")
        when {
            supportedMethods != null -> if (NONE !in supportedMethods) invalid("none isn't among its auth methods")
            declaredMethod != null && declaredMethod != NONE -> invalid("token_endpoint_auth_method must be none")
        }
        json.strings("grant_types")?.let { if (AUTHORIZATION_CODE !in it) invalid("grant_types lacks authorization_code") }
        json.strings("response_types")?.let { if (CODE !in it) invalid("response_types lacks code") }
        val redirectUris = json.strings("redirect_uris") ?: invalid("redirect_uris is required")
        RedirectUriRules.problem(redirectUris)?.let { invalid(it) }
        return Document(
            clientId = clientId,
            clientName = json.text("client_name")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_NAME_LENGTH),
            redirectUris = redirectUris,
            maxAge = maxAge,
        )
    }

    private fun JsonNode.text(field: String): String? = get(field)?.takeIf { it.isString }?.asString()

    /** A string array, or null when absent; anything else in the field is invalid. */
    private fun JsonNode.strings(field: String): List<String>? {
        val node = get(field) ?: return null
        if (!node.isArray || !node.all { it.isString }) throw Failure("invalid document: $field isn't a list of strings", transient = false)
        return (0 until node.size()).map { node.get(it).asString() }
    }

    companion object {
        const val MAX_BYTES = 5 * 1024
        const val MAX_CLIENT_ID_LENGTH = 512
        private const val MAX_NAME_LENGTH = 200
        private const val NONE = "none"
        private const val AUTHORIZATION_CODE = "authorization_code"
        private const val CODE = "code"

        /** A `client_id` is a metadata document URL when it's `https`; generated ids never are. */
        fun isDocumentUrl(clientId: String) = clientId.startsWith("https://")

        val LIMITS = GuardedHttpClient.Limits(
            maxBytes = MAX_BYTES,
            connectTimeout = Duration.ofSeconds(3),
            readTimeout = Duration.ofSeconds(3),
            // Fetched while a browser waits on the authorization endpoint, or a client on a refresh.
            callTimeout = Duration.ofSeconds(5),
        )

        /** Section 3: https, a path other than `/`, no dot segments, no fragment or user info. */
        fun identifierProblem(clientId: String, requireHttps: Boolean = true): String? {
            if (clientId.length > MAX_CLIENT_ID_LENGTH) return "longer than $MAX_CLIENT_ID_LENGTH characters"
            val uri = runCatching { URI(clientId) }.getOrNull() ?: return "not a URI"
            return when {
                uri.scheme != "https" && (requireHttps || uri.scheme != "http") -> "not https"
                uri.host.isNullOrEmpty() -> "no host"
                uri.rawUserInfo != null -> "has user info"
                uri.rawFragment != null -> "has a fragment"
                uri.rawPath.isNullOrEmpty() || uri.rawPath == "/" -> "no path"
                uri.rawPath.split('/').any { it == "." || it == ".." } -> "has a dot segment"
                else -> null
            }
        }

        /** `max-age` from `Cache-Control`, or zero for `no-store`/`no-cache`; null when it says neither. */
        fun maxAge(cacheControl: List<String>): Duration? {
            val directives = cacheControl.flatMap { it.split(',') }.map { it.trim().lowercase() }
            if (directives.any { it == "no-store" || it == "no-cache" }) return Duration.ZERO
            return directives.firstNotNullOfOrNull { directive ->
                directive.removePrefix("max-age=").takeIf { it != directive }?.trim('"')?.toLongOrNull()
            }?.let { Duration.ofSeconds(it.coerceAtLeast(0)) }
        }
    }
}
