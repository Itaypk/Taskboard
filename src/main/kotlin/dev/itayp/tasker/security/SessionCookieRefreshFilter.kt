package dev.itayp.tasker.security

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.web.util.OnCommittedResponseWrapper
import org.springframework.session.web.http.CookieSerializer
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Clock
import java.time.Duration

/**
 * Keeps the `SESSION` cookie's expiry rolling along with the session it points to.
 *
 * Spring Session writes the cookie only when a session is created or its id changes
 * (`SessionRepositoryFilter.commitSession`), so the cookie's `Max-Age` (30 days) counts from the
 * login, while the server-side idle timeout (also 30 days) counts from the last request. Without
 * this, the browser dropped the cookie 30 days after sign-in however active the user was, and an
 * unclaimed (sandbox) account, which has no other way back in, was lost with it.
 *
 * Re-issuing on every request would add a `Set-Cookie` to every response, so the cookie is
 * re-written at most once per [interval], tracked by a session attribute. Only a session the
 * request arrived with, and still has when it's done, is touched: a new or rotated one gets its
 * cookie from Spring Session anyway. Like Spring Session's own cookie, it is written just before
 * the response commits, so the controller has had its say about the session by then.
 */
class SessionCookieRefreshFilter(
    private val clock: Clock,
    private val cookieSerializer: CookieSerializer,
    private val interval: Duration = Duration.ofDays(1),
) : OncePerRequestFilter() {

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val arrivedWith = if (request.isRequestedSessionIdValid) request.getSession(false)?.id else null
        if (arrivedWith == null) {
            chain.doFilter(request, response)
            return
        }
        // Decided at the last moment the cookie can still be added: when the response commits, or
        // after the chain if nothing committed it. By then a login may have rotated the id or a
        // sign-out ended the session, and Spring Session writes that cookie itself.
        var done = false
        val refreshOnce = {
            if (!done) {
                done = true
                refresh(request, response, arrivedWith)
            }
        }
        val wrapped = object : OnCommittedResponseWrapper(response) {
            override fun onResponseCommitted() = refreshOnce()
        }
        chain.doFilter(request, wrapped)
        refreshOnce()
    }

    private fun refresh(request: HttpServletRequest, response: HttpServletResponse, arrivedWith: String) {
        if (response.isCommitted) return
        val session = request.getSession(false)?.takeIf { it.id == arrivedWith } ?: return
        val now = clock.instant().epochSecond
        val refreshedAt = session.getAttribute(REFRESHED_AT_ATTRIBUTE) as? Long
        if (refreshedAt == null || now - refreshedAt >= interval.seconds) {
            session.setAttribute(REFRESHED_AT_ATTRIBUTE, now)
            cookieSerializer.writeCookieValue(CookieSerializer.CookieValue(request, response, session.id))
        }
    }

    companion object {
        const val REFRESHED_AT_ATTRIBUTE = "tasker.session.cookieRefreshedAtEpochSeconds"
    }
}
