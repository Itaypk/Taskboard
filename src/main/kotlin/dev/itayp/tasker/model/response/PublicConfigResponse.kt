package dev.itayp.tasker.model.response

/** Anonymous-safe instance settings for the SPA; see `PublicConfigController`. */
data class PublicConfigResponse(
    val login: LoginMethodsResponse,
    /** False when only existing accounts and operator-listed local users can sign in. */
    val registrationOpen: Boolean,
    val branding: BrandingResponse,
    /** True when the instance has an AI provider configured (`TASKER_AI_API_KEY`). */
    val ai: Boolean,
    /**
     * True when AI features are on and every AI call is restricted to zero-data-retention endpoints,
     * so the landing copy only makes that promise when it holds.
     */
    val aiZeroDataRetention: Boolean,
    /** True when users can get a personal inbound email address (`tasker.inbound-mail`). */
    val inboundMail: Boolean,
    /** True when users can connect their own calendars for the planner (`tasker.calendar-sources`, needs AI). */
    val calendarSources: Boolean,
    /** True when users can pick public holiday calendars for the planner (`tasker.calendar-sources.holidays-enabled`, needs AI). */
    val holidayCalendars: Boolean,
    /** The content pages this instance serves, by name (`terms`, `privacy`, `about`, `faq`); see `ContentPages`. */
    val contentPages: List<String>,
    /** What the instance can send users, so Settings doesn't offer a channel that can't work; see `InstanceCapabilities`. */
    val delivery: DeliveryResponse,
    /** True when MCP clients can connect by signing in (`tasker.mcp.oauth.enabled`), so Settings lists them. */
    val connectedApps: Boolean,
)

data class DeliveryResponse(
    /** A Telegram bot runs: reminders and digests can go out on Telegram. */
    val telegramBot: Boolean,
    /** Email is configured: verification links, calendar invitations and email digests. */
    val email: Boolean,
    /** The base URL isn't loopback, so calendar services can poll a subscription feed. */
    val calendarFeed: Boolean,
)

/** What the instance calls itself, and where users can reach whoever runs it. */
data class BrandingResponse(
    val name: String,
    val supportEmail: String,
    val abuseEmail: String,
)

data class LoginMethodsResponse(
    val telegram: Boolean,
    val google: Boolean,
    val email: Boolean,
    val password: Boolean,
    val demo: Boolean,
)
