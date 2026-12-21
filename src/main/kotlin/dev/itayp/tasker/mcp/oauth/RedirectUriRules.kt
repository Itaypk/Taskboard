package dev.itayp.tasker.mcp.oauth

import java.net.URI

/**
 * Which redirect URIs a client may register, whether it registers dynamically or through a metadata
 * document. The authorization endpoint then matches them exactly (`localhost` and loopback IPs on
 * any port, see [McpAuthorizationRequestValidator]).
 *
 * Allowed: `https`; `http` on a loopback host only (RFC 8252 native apps, Claude Code); and a
 * private-use scheme for apps that register one (RFC 8252 section 7.1, `cursor://…`). Never a
 * fragment, and never a scheme a browser would run or read locally.
 */
object RedirectUriRules {

    const val MAX_URIS = 10
    const val MAX_LENGTH = 2000

    private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "[::1]")
    private val REFUSED_SCHEMES = setOf("javascript", "data", "vbscript", "file", "blob", "about", "ftp", "ws", "wss")

    /** Null when [uris] are acceptable, otherwise why not, for an error description a developer reads. */
    fun problem(uris: List<String>?): String? {
        if (uris.isNullOrEmpty()) return "redirect_uris is required"
        if (uris.size > MAX_URIS) return "at most $MAX_URIS redirect_uris"
        return uris.firstNotNullOfOrNull(::problem)
    }

    private fun problem(raw: String): String? {
        if (raw.length > MAX_LENGTH) return "a redirect URI is longer than $MAX_LENGTH characters"
        val uri = runCatching { URI(raw) }.getOrNull() ?: return "a redirect URI isn't a URI"
        val scheme = uri.scheme?.lowercase() ?: return "a redirect URI has no scheme"
        if (uri.rawFragment != null) return "a redirect URI has a fragment"
        return when {
            scheme == "https" -> if (uri.host.isNullOrEmpty()) "an https redirect URI has no host" else null
            scheme == "http" -> if (uri.host?.lowercase() in LOOPBACK_HOSTS) null else "http redirect URIs must be on localhost or a loopback IP"
            scheme in REFUSED_SCHEMES -> "the $scheme scheme isn't allowed in redirect URIs"
            else -> null
        }
    }
}
