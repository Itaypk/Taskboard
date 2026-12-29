# Configuration reference

Environment variables read by the backend and baked into the frontend bundle. The rationale that
matters while writing code (the KEK warning, the multimodal gate, the tier-cap fallback, the
two-sender email split, the blocklist's loud rejection) stays in `CLAUDE.md` — this file is the
name/default/provenance reference.

## Instance (`AppProperties`)

- `TASKER_APP_BASE_URL` — the public URL users reach the instance at, e.g. `https://tasks.example.com`
  (a trailing slash is ignored). Magic links, invitations, the Telegram redirect URI, the API catalog and CORS
  are all built from it. Defaults to `https://backlog.fyi` outside `prod`; **required under `prod`**,
  where `ProductionConfigValidator` refuses to start without a valid value.

## Branding (`AppProperties`)

- `TASKER_APP_NAME` — the product name users see (default `Backlog.fyi`): emails, Telegram messages,
  the web UI and the planning assistant's introduction. 1–64 characters, none of `<>&"'{}` (it's
  inserted into HTML emails and `MessageFormat` patterns). Also the default sender name of both email
  senders.
- `TASKER_SUPPORT_EMAIL` — public contact address shown in the web UI and listed as a security
  contact in `/.well-known/security.txt` (default `hello@backlog.fyi`).
- `TASKER_ABUSE_EMAIL` — abuse-report address referenced from the policy pages (default
  `abuse@backlog.fyi`).
- `TASKER_HIDDEN_PAGES` — comma-separated content pages this instance doesn't serve: any of `terms`,
  `privacy`, `about`, `faq`, `assistants`, `whats-new` (default none; an unknown name stops startup). A hidden page answers 404,
  drops out of the footer, and links to it from the other pages render as plain text.
  Hiding `whats-new` also removes its menu item and its link in the "new version" message. Without both
  `terms` and `privacy`, the sign-in dialog shows no "you agree to our Terms" line. The bundled text
  describes the hosted instance, so a public instance should hide or replace what doesn't apply to it.

No rebuild is needed for any of them. The server renders the built `index.html` (a Handlebars
template) and `manifest.json` with the name and base URL — title, description, canonical/OG/Twitter
tags, JSON-LD, the no-JS fallback and the installed-app name — and inlines the SPA's config (these
values plus the login methods) as a JSON block, so nothing is fetched at boot (`IndexHtmlController`).
The message bundles and prompt templates say `@APP_NAME@` / `@APP_URL@` instead of the name and URL;
`BrandedMessageSource` and `PromptTemplateLoader` substitute the configured values.

**Icons and logos.** A public self-hosted instance needs its own icons (see `TRADEMARKS.md`). Put
replacement files — `favicon.ico`, `favicon-*.png`, `apple-touch-icon.png`, `og-image.png`, … under
the same names — in a directory and list it ahead of the bundled files:
`SPRING_WEB_RESOURCES_STATIC_LOCATIONS=file:/branding/,classpath:/static/` (note the trailing `/`).
Files not in the directory keep coming from the bundle. `index.html` and `manifest.json` are the
exception: they're rendered from the bundled copies, so an override directory can't replace them.

Not yet covered: the static discovery files (`llms.txt`, `robots.txt`, `sitemap.xml`, the external
API's `SKILL.md`/`openapi.yaml`) and the static 5xx page (`error.html`), which still name the hosted
instance.

## Sign-in and registration (`AuthProperties`)

- `TASKER_REGISTRATION` — `open` (default) or `closed`. Closed means no new accounts: existing ones
  keep signing in and linking methods, local users (below) are still provisioned on first login, and
  an unknown Telegram or email login is refused (a magic link is only mailed to an address that
  already has an account; the endpoint still answers the same either way).
- `TASKER_DEMO_ENABLED` — the zero-registration sandbox (default `true`). Only offered while
  registration is open, since every visit creates an account.
- `TASKER_LOCAL_USERS` — operator-managed username/password logins, comma-separated
  `username:bcrypt-hash` entries (the format `htpasswd -nbBC 12 alice 'password'` prints). Usernames are
  case-insensitive (`a-z`, `0-9`, `.`, `_`, `@`, `-`). There is no sign-up, password change or reset:
  edit the list and restart. A changed password doesn't end sessions already signed in — use
  Settings → "Sign out other sessions". Invalid entries fail startup.
- `TASKER_LOCAL_USERS_FILE` — the same entries, one per line (`#` comments allowed), read from a file.
  Easier than the variable in Docker Compose, which would otherwise need every `$` in a hash
  doubled. Both sources may be combined; a username may appear only once.
- `TASKER_LOCAL_USERS_LISTED` — whether the sign-in dialog shows the username/password form (default
  `true`). With `false` the logins above still work, but the form appears only at `/?login=password`.
  For an instance that is open to the public through other methods and needs a password account for
  one outsider, such as an app directory's reviewer. It hides the form; it isn't access control.

The login page reads which methods are on from the config inlined into `index.html` (also served
as JSON at `GET /api/public/config`), so none of this needs a frontend rebuild. The startup log prints a one-line summary of the enabled sign-in methods
and integrations, and warns when no sign-in method is available at all.

## Telegram (`TelegramAuthProperties`)

Both halves are optional; an instance without Telegram runs web-only.

- `TASKER_TELEGRAM_ENABLED` — whether to run the bot (default `false`, but `true` under `prod`). The
  bot only starts when `TASKER_TELEGRAM_BOT_TOKEN` is also set (`@ConditionalOnTelegramBot`), so
  leaving the token unset is enough to run without it.
- `TASKER_TELEGRAM_CLIENT_ID` — OIDC client id (bot id) for login; also the expected `aud` of the
  id_token. From BotFather → Bot Settings → Web Login.
- `TASKER_TELEGRAM_CLIENT_SECRET` — OIDC client secret (HTTP Basic credential for the token
  exchange). From the same BotFather screen.
- `TASKER_TELEGRAM_BOT_TOKEN` — bot messaging token (planning conversation); not used by login.
- `TASKER_TELEGRAM_BOT_USERNAME` — cosmetic / future use.

Telegram *login* is offered only when both the client id and secret are set.

## Google sign-in (`GoogleAuthProperties`)

Optional; offered only when both are set.

- `TASKER_GOOGLE_CLIENT_ID` — OAuth client id; also the expected `aud` of the id_token.
- `TASKER_GOOGLE_CLIENT_SECRET` — OAuth client secret (sent in the token-exchange form).

Both come from a Google Cloud project: Google Auth Platform → Clients → Create client, type
"Web application", with `<TASKER_APP_BASE_URL>/api/auth/google/callback` as an authorized redirect
URI (no JavaScript origins needed). The app requests only the non-sensitive `openid email` scopes,
so the consent screen needs no Google review, but it has to be **published** (Audience → Publish):
in "Testing" only the listed test users can sign in.

A new Google account whose email already belongs to an account is signed into that account only
when Google vouches for the address (a Gmail address or a Workspace account) and the account has
verified it; otherwise the user is told to sign in their usual way and connect Google in Settings.

## AI

- `TASKER_AI_PROVIDER` — `openrouter` (default) or `openai-compatible`: any server that speaks the
  OpenAI chat-completions API, such as OpenAI, a provider's own OpenAI-compatible endpoint, or
  self-hosted inference (vLLM, Ollama, llama.cpp). See [OpenAI-compatible servers](#openai-compatible-servers).
- `TASKER_AI_API_KEY` — the API key. Required for OpenRouter: without it the app runs, but the weekly
  planning assistant and AI capture are unavailable (a warning is logged at startup). Optional for an
  OpenAI-compatible server that needs none.
- `TASKER_AI_BASE_URL` — the API's base URL. Blank means OpenRouter's; required for
  `openai-compatible` (e.g. `http://ollama:11434/v1`), which stays off without it.
- `TASKER_AI_PLANNING_MODEL` — model for the weekly planning conversation; default
  `google/gemini-3.5-flash-lite` (an OpenRouter slug, rationale in `application.yaml`). With
  `openai-compatible`, set it to a model your server serves (a startup warning says so otherwise).
- `TASKER_AI_TASK_ASSISTANT_MODEL` — model for the planner's task search/suggestion sub-agents and
  reminders; defaults to the planning model.
- `TASKER_AI_VISION_MODEL` — model slug for captures that carry images or PDFs (Telegram, inbound
  email); defaults to the task-assistant model. Images are declined unless the model takes `image`
  input, and PDFs unless it takes `file` input natively (OpenRouter's PDF parsers run outside zero
  data retention, so they are never used).
  `TASKER_AI_MULTIMODAL_MODEL` is its deprecated old name (still read, with a startup warning).
- `TASKER_AI_TRANSCRIPTION_MODEL` — Speech-to-text model for voice notes and audio files, e.g.
  `openai/whisper-large-v3` (on an OpenAI-compatible server, its own name, e.g. `whisper-1`); the transcript is then captured like typed text by the task-assistant
  model. No default: unset, voice capture is declined. Transcription is billed by audio duration
  and doesn't count against the AI tier's token budget. See `docs/MULTIMODAL-CAPTURE.md`.
- `TASKER_AI_OPENROUTER_ZERO_DATA_RETENTION` — OpenRouter only. `true` (default) sends every LLM call with OpenRouter's
  `provider.zdr`, so it is only routed to endpoints that retain no prompt data (set on every request
  by `ReasoningAwareAiClient`; `false` explicitly lifts it, since the client library defaults to on). Every configured model needs a ZDR endpoint — check
  `https://openrouter.ai/api/v1/endpoints/zdr`; `:free` variants generally have none — or its calls
  fail. The client library's `ModelCapabilityService` looks the configured models up there at startup and **fails
  startup** naming any that have none (a failed lookup is only logged, so an OpenRouter outage doesn't block a deploy). The login page, the landing fallback and the privacy policy only promise zero data retention
  while it is on (and AI is configured on OpenRouter), via `aiZeroDataRetention` in the inline public config.
  It was `TASKER_AI_ZERO_DATA_RETENTION` before #331; the old name is no longer read (a startup warning
  says so if it is still set).
- `TASKER_AI_TIER_CAP_MAX_GRANTED_USERS` — hard cap (default `50`) on claimed accounts holding the
  full `standard`/`unlimited` grant at once; a budget safety valve while the app runs on a prepaid,
  budget-limited OpenRouter key. Enforced in `UserSettingsService.initializeForNewUser` and
  `upgradeToStandardOnClaim`. Read via `AiProperties.tierCap` / `AiTierCapProperties`.

In local development (`dev` profile), the dev consoles (`/dev-planning.html`, `/dev-quickadd.html`)
have an "AI" bar that overrides the planning and task-assistant models and the per-functionality
reasoning levels without a restart (`DevAiSelectionController` → `AiModelSelection`). The overrides
are in memory and instance-wide (every user and channel, until reset or restart). An overridden
level is sent as is, without checking the model's capabilities, and a model with no
zero-data-retention endpoint fails while that setting is on; the model field suggests the ones that
have one. Vision and transcription models stay configuration-only.

### OpenAI-compatible servers

With `TASKER_AI_PROVIDER=openai-compatible`, requests go to `TASKER_AI_BASE_URL` without OpenRouter's
extensions (provider routing, zero data retention, PDF-parser plugins), and reasoning goes out as
`reasoning_effort`. Such a server doesn't describe its models the way OpenRouter does, so the app
assumes nothing it isn't told:

- `TASKER_AI_OPENAI_COMPATIBLE_REASONING` — `true` if the configured models accept `reasoning_effort`;
  only then are the `TASKER_AI_REASONING_*` levels sent. Default `false`.
- `TASKER_AI_REASONING_DEFAULT` — the level for every AI call without one of its own: quick-add, the
  task assistant, and any `TASKER_AI_REASONING_*` level set to blank. Blank (default) sends none.
  Applies on OpenRouter too, but is mainly for OpenAI's newer reasoning models (e.g. `gpt-6-luna`):
  on `/chat/completions` they refuse function tools unless the effort is `none`. For those, set
  `TASKER_AI_OPENAI_COMPATIBLE_REASONING=true`, `TASKER_AI_REASONING_DEFAULT=none`, and
  `TASKER_AI_REASONING_WEEKLY_PLANNING` / `_TASK_SEARCH` / `_TASK_SUGGESTION` / `_SLOT_REMINDER`
  to `none` as well, since those have non-blank defaults. Reasoning is then off everywhere;
  combining it with tools on those models would need OpenAI's Responses API, which isn't supported.
- `TASKER_AI_OPENAI_COMPATIBLE_VISION_INPUTS` — what the vision model (`TASKER_AI_VISION_MODEL`, or the
  task-assistant model) reads besides text: `image` and/or `pdf`, comma-separated. Empty (default)
  declines image and PDF captures with a "describe it in text" reply.
- `TASKER_AI_TRANSCRIPTION_MODEL` works there too: setting it turns voice capture on, with the clip
  sent to the same server's `/audio/transcriptions` as a multipart upload (what OpenAI and
  self-hosted Whisper servers such as speaches take). A server without speech-to-text answers with
  an error, so leave it unset there.

What doesn't apply there:

- **Zero data retention can't be requested or checked.** Whether prompts are kept is the arrangement
  between the operator and that server, so the login page and privacy policy never promise it.
- **No key-usage metrics**: the `tasker_openrouter_key_*` gauges stay NaN.

## Database (required under the `prod` profile)

- `TASKER_DB_URL` — JDBC URL, e.g. `jdbc:postgresql://host:5432/taskboard`.
- `TASKER_DB_USERNAME` / `TASKER_DB_PASSWORD` — Postgres credentials.

Under the `standalone` profile (single jar, see `SELF-HOSTING.md`) none of these are read: the
database is an H2 file in `TASKER_DATA_DIR` (default `./backlog-data`, relative to the working
directory), which also holds the generated `kek` and `users` files described below.

## At-rest encryption (required in prod)

- `TASKER_DATA_KEK` — base64-encoded 32-byte key wrapping the per-user DEKs that encrypt task
  titles, descriptions, LLM messages, user settings, etc. Generate with `openssl rand -base64 32`;
  store the prod value offline (e.g. a password manager). Dev/test fall back to a checked-in
  placeholder key — never reuse that for prod. **Losing this key permanently loses all encrypted
  data** (see `CLAUDE.md`). Under `standalone`, a blank value means `<TASKER_DATA_DIR>/kek`,
  generated on first start (`StandaloneEnvironmentPostProcessor`); with no `TASKER_LOCAL_USERS` /
  `TASKER_LOCAL_USERS_FILE` it likewise creates `<TASKER_DATA_DIR>/users` with an `admin` user and
  logs its password once.
- `TASKER_DATA_KEK_PREVIOUS` — the key being replaced; set it only while rotating (below).

On startup the app checks that the key opens the stored data and refuses to start if it doesn't.

### Rotating the key

1. Back up the database, and keep the old key for as long as you keep any backup made under it.
2. Generate a new key (`openssl rand -base64 32`), set `TASKER_DATA_KEK` to it and
   `TASKER_DATA_KEK_PREVIOUS` to the old one, and restart. Run only one instance of the app.
   Under `standalone` without `TASKER_DATA_KEK`, replace the contents of the `kek` file instead.
3. When the log says `KEK rotation: re-wrapped … data keys`, remove `TASKER_DATA_KEK_PREVIOUS` and
   restart.

It happens in one transaction (`KekRotator`): if it fails, nothing has changed, and the old key still
works on its own. Users notice nothing, except that a messaging-app link code issued in the last 15
minutes has to be requested again. To restore a backup made before the rotation, set
`TASKER_DATA_KEK_PREVIOUS` to the old key again for the first start.

This replaces the key that wraps the per-user and per-board data keys, not the data keys themselves.
It is enough when only `TASKER_DATA_KEK` leaked. Someone who also has a copy of the database from
before the rotation can still read that copy, and could read later copies too.

## Metrics (`PrometheusAuthProperties`)

- `TASKER_PROMETHEUS_USERNAME` — Basic Auth username for `/actuator/prometheus` (default outside
  `prod`: `prometheus`).
- `TASKER_PROMETHEUS_PASSWORD` — Basic Auth password (default outside `prod`: `prometheus-dev`).

`prod` has no defaults: leaving either blank closes the endpoint (every request is refused) instead
of failing startup.

## Logging

Under `prod` the full log is JSON in a rolling `taskboard.log` in the working directory, with only
warnings on the console. Add the `container` profile (`SPRING_PROFILES_ACTIVE=prod,container`) to send
the full log to stdout instead and write no file — what `docker logs` and log shippers expect.

## Email

- `TASKER_EMAIL_ENABLED` — toggle the email integration (default: `false`). When false, both senders
  drop messages and log only that they did (no addresses, subjects or bodies — so no magic link
  either), and the login page hides email sign-in.
- `TASKER_EMAIL_BLOCKED_DOMAINS` — comma-separated **additions** to the application-wide blocklist
  (`EmailDomainBlocklistService`). The bulk of the list is a vendored ~75k-domain snapshot of
  [disposable/disposable-email-domains](https://github.com/disposable/disposable-email-domains)
  (MIT), shipped gzipped at `src/main/resources/email/disposable-domains.txt.gz` and refreshed by
  `tools/refresh-disposable-domains.sh` — vendored rather than fetched at runtime so boot needs no
  network and tests run offline. Bundled entries match exactly; a config entry matches its domain
  exactly, or prefix it with `*.` to match subdomains only, not the domain itself — list both forms
  to block a domain and all its subdomains.
- Auth sender (login / register / verification magic links): `TASKER_EMAIL_AUTH_FROM`,
  `TASKER_EMAIL_AUTH_FROM_NAME` (default: Backlog.fyi), `TASKER_EMAIL_AUTH_SMTP_HOST` (default:
  `smtp.protonmail.ch`), `TASKER_EMAIL_AUTH_SMTP_PORT` (default: 587),
  `TASKER_EMAIL_AUTH_SMTP_USERNAME`, `TASKER_EMAIL_AUTH_SMTP_PASSWORD`.
- Scheduling sender (calendar invites): `TASKER_EMAIL_SCHEDULING_FROM`,
  `TASKER_EMAIL_SCHEDULING_FROM_NAME`, `TASKER_EMAIL_SCHEDULING_SMTP_HOST`,
  `TASKER_EMAIL_SCHEDULING_SMTP_PORT`, `TASKER_EMAIL_SCHEDULING_SMTP_USERNAME`,
  `TASKER_EMAIL_SCHEDULING_SMTP_PASSWORD`.
- Both senders speak STARTTLS on any port except 465, which is treated as implicit TLS (SMTPS).
- **Deliverability:** send the auth mail through a transactional provider (Resend, Postmark, SES, …)
  rather than a personal mailbox's SMTP. Corporate filters (Proofpoint, Mimecast) silently drop
  sign-in links sent from consumer/privacy mailbox IP pools even with SPF, DKIM and DMARC passing.
  The hosted instance moved its auth sender from Proton to Resend for this reason; the
  `smtp.protonmail.ch` default is historical, not a recommendation. Such a provider's DNS records
  coexist with a mailbox provider's: its DKIM uses its own selector, and its SPF/MX go on a
  return-path subdomain, never on the apex.

## WhatsApp (`WhatsAppProperties`)

WhatsApp quick-add over the Cloud API (`docs/MESSAGING-CHANNELS.md`): users link their WhatsApp in
Settings → Connections, then messages to the business number become tasks. Two levels: with the
two secrets the webhook (`GET|POST /webhooks/whatsapp`) is on but only logs deliveries; with the
access token and phone number id as well, capture is on and WhatsApp is offered in Settings. The
startup line shows `whatsApp=on|log-only|off`. In the Meta app's
WhatsApp webhook settings, set the callback URL to `<TASKER_APP_BASE_URL>/webhooks/whatsapp` and
the verify token to `TASKER_WHATSAPP_VERIFY_TOKEN`, then subscribe to the `messages` field.

- `TASKER_WHATSAPP_ENABLED` — toggle the webhook (default: `false`). Off, or missing either secret
  below, it answers 404 (and the startup log warns).
- `TASKER_WHATSAPP_VERIFY_TOKEN` — any string, typed into the Meta app too; Meta sends it back in
  the subscription handshake. It travels in a query string, so treat it as low-value.
- `TASKER_WHATSAPP_APP_SECRET` — the Meta app secret (App settings → Basic). Every delivery's
  `X-Hub-Signature-256` is checked against it; unsigned or wrongly signed ones get 401.
- `TASKER_WHATSAPP_PHONE_NUMBER_ID` — our business number's id (WhatsApp → API Setup). Replies go
  out from it; deliveries for any other number are ignored. The number shown in the Settings link is
  looked up from it.
- `TASKER_WHATSAPP_ACCESS_TOKEN` — a Graph API token with `whatsapp_business_messaging`, for sending
  replies. Use a system user's permanent token (Business settings → System users); the dashboard's
  temporary token expires within a day. Not the app secret.
- `TASKER_WHATSAPP_LOG_PAYLOADS` — log each delivery's full body (default: `false`). A testing aid:
  bodies carry phone numbers, names and message text, so the startup log warns while it's on.
  Otherwise only ids, types and statuses are logged.

Deliveries are capped at 3 MB (Meta's maximum). A reverse proxy with a lower body limit (Nginx's
default is 1 MB) is fine for text messages, since media arrives as ids, not bytes.

## Usage limits (`UsageLimitProperties`, GitHub issue #431)

Count caps that stop runaway growth (a script looping on the external API, repeated imports or
board copies). The defaults sit far above anything a person builds by hand; they aren't quotas.

- `TASKER_LIMIT_OPEN_TASKS_PER_BOARD` — open (to-do) tasks on one board (default `5000`).
- `TASKER_LIMIT_OPEN_TASKS_PER_ACCOUNT` — open tasks across every board the user is a member of,
  shared boards included (default `20000`).
- `TASKER_LIMIT_TOTAL_TASKS_PER_BOARD` — all tasks on one board, done and archived included
  (default `50000`): the ceiling on history, checked only when a task is created.
- `TASKER_LIMIT_BOARDS_PER_ACCOUNT` — board memberships, owned and joined alike (default `50`), so an
  invitation can be refused too.
- `TASKER_LIMIT_CATEGORIES_PER_BOARD` — default `200`.
- `TASKER_LIMIT_TAGS_PER_BOARD` — default `500`.

Over a limit, the request answers 409 with `code` `TASK_LIMIT_REACHED`, `BOARD_LIMIT_REACHED`,
`CATEGORY_LIMIT_REACHED` or `TAG_LIMIT_REACHED` and the maximum as `limit`; quick-add replies in the
chat instead. Reopening or unarchiving a task and completing a recurring one are never refused.

## Feedback form (`FeedbackController` → `FeedbackService`, `POST /api/v1/feedback`)

- `TASKER_FEEDBACK_RECIPIENT` — mailbox that feedback submissions are forwarded to, over the **auth**
  sender (same SMTP credentials as login mail). When blank, falls back to the auth sender's own
  `from` address. Per-user rate-limited (`tasker.rate-limit.feedback`); the admin-facing email is
  English-only (not user-localized).

## Inbound email (`InboundMailProperties`)

Personal inbound addresses, `tasks.<token>@<domain>`: mail sent there becomes a task. Users create,
change and turn off their address in Settings → Connections. Design: `docs/INBOUND-EMAIL.md`.

- `TASKER_INBOUND_MAIL_ENABLED` — toggle the feature (default: `false`).
- `TASKER_INBOUND_MAIL_DOMAIN` — the domain the addresses live on, e.g. `m.example.com`. Needs an
  MX record and an MTA that accepts mail for it and hands it to the app
  (`POST /internal/inbound-mail`, see `docs/INBOUND-EMAIL.md`); the app does not listen for SMTP
  itself.
- `TASKER_INBOUND_MAIL_DELIVERY_TOKEN` — shared secret the MTA sends with each delivery, at least
  32 characters (`openssl rand -hex 32`). The feature stays off (and the startup log warns) until
  both this and the domain are set.
- `TASKER_INBOUND_MAIL_AUTHSERV_ID` — the authserv-id of the `Authentication-Results` header the
  MTA's verifier adds (default: the domain). Only that header counts when deciding whether a
  message really came from the user's own address.

Keep `/internal/` unreachable through the reverse proxy. Per-user volume is capped by
`tasker.rate-limit.inbound-mail` (30 emails an hour).

The token in each address is hashed with a key derived from `TASKER_DATA_KEK` (it is too short for
a plain hash), so `KekRotator` recomputes `inbound_mail_address.token_hmac` from the
encrypted tokens when the KEK is rotated; the addresses stay the same.

## Calendar subscription feed (`CalendarFeedController`, `GET /calendar/<token>.ics`)

Needs no configuration beyond `TASKER_APP_BASE_URL`, which the feed links are built from. Fetches
are capped per link by `tasker.rate-limit.calendar-feed` (120 an hour) and requests for unknown
links per client IP by `tasker.rate-limit.calendar-feed-miss` (30 an hour). The token is the path,
so keep it out of shipped access logs (the hosted Nginx redacts `/calendar/<token>`).

## Reading users' calendars (`CalendarSourceProperties`, GitHub issue #347)

Users can give the planner up to five secret iCal addresses (Settings › Calendar). The server fetches
them itself when a planning conversation starts (cached for 15 minutes), so it needs outbound HTTPS
to wherever those calendars live.

- `TASKER_CALENDAR_SOURCES_ENABLED` — toggle the feature (default: `true`). It only shows when AI is
  configured too, since the planner is its only reader.
- `TASKER_CALENDAR_SOURCES_ALLOW_PRIVATE_ADDRESSES` — allow addresses that resolve to private,
  loopback or link-local networks (default: `false`). Leave it off unless every user is trusted and
  you want a calendar server on your own network: with it on, any user can make the server request
  internal addresses.

Adding a calendar is rate-limited per user by `tasker.rate-limit.calendar-source` (20 an hour).

Users can also pick up to three countries whose official public holidays the planner sees (GitHub
issue #413). The server fetches those calendars from Google (`calendar.google.com`, one public
calendar per country and language, shared by all users, refreshed daily with stale copies kept for
up to a week if Google can't be reached). No user data goes with the request.

- `TASKER_HOLIDAY_CALENDARS_ENABLED` — toggle holidays (default: `true`). Like calendars, it only
  shows when AI is configured. Turn it off on an instance that mustn't call out to Google.

## OAuth for MCP clients (`McpOAuthProperties`, GitHub issue #379)

- `TASKER_MCP_OAUTH_ENABLED` — turns on Backlog as an OAuth authorization server for MCP clients
  (default `false`; plan and status in `docs/MCP-OAUTH.md`). Off, none of its endpoints or metadata
  exist. Leave it off in production until the hosted Nginx passes its paths and it has been tried
  with real clients (phases 6–7). The lifetimes
  (`tasker.mcp.oauth.access-token-lifetime` 1 h, `idle-lifetime` 30 d, `max-lifetime` 365 d,
  `refresh-reuse-grace` 10 s) have no environment variable of their own, nor do the limits on client
  registration (`registrations-per-ip-per-hour` 10, `registrations-per-day` 500,
  `document-fetches-per-host` 20 per 10 minutes, `new-document-clients-per-ip-per-hour` 10,
  `new-document-clients-per-day` 500).
- `TASKER_MCP_CLAUDE_DIRECTORY_URL` — this instance's page in Claude's connector directory (default:
  empty). When set, with OAuth on, `/assistants` and "What's new" link to it. Leave it empty unless
  your own server is listed: the hosted instance's listing connects to the hosted instance.

## Frontend

The SPA reads no `VITE_*` variables: everything instance-specific (login methods, name, contact
addresses) is inlined into `index.html` by the server at runtime, so one build — or one container
image — serves every instance. `VITE_SUPPORT_EMAIL` / `VITE_ABUSE_EMAIL` were replaced by
`TASKER_SUPPORT_EMAIL` / `TASKER_ABUSE_EMAIL` above.
