# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this project is

**Backlog.fyi** is an AI-powered weekly planner: a task backlog plus a Telegram-driven weekly planning conversation that turns the tasks you agree to into calendar time blocks (by emailing calendar invitations or through a subscribed calendar feed; it reads the user's own calendars through secret iCal addresses, see below). The internal codebase package is `dev.itayp.tasker` (historical name); the public-facing product name is **Backlog.fyi**, but it's configurable per instance (`TASKER_APP_NAME`), so user-visible copy never hard-codes it: message bundles and prompt templates say `@APP_NAME@` / `@APP_URL@` (substituted by `BrandedMessageSource` / `PromptTemplateLoader`; `BrandedMessageSourceTest` fails on a literal `backlog.fyi` in a bundle), SPA strings interpolate `{{appName}}` from `useBranding()` (`src/publicConfig.ts`), and the HTML document itself (title, meta/OG tags, JSON-LD, no-JS fallback) is rendered server-side from the built `index.html` as a Handlebars template by `IndexHtmlController`. The product vision (core loop, task fields, integrations, non-goals) lives in `docs/SPEC.md` — read it before making design decisions. 

Current state: the backlog CRUD (tasks, categories, tags) is implemented end-to-end. Auth is **decoupled from Telegram** — registration/login go through an `auth_identities` table (one user → many providers), with Telegram OIDC login, Google OIDC login, passwordless email magic-link, operator-listed username/password (for self-hosting), demo, and dev-login session auth wired up, plus account-linking ("connected accounts"). The weekly planning conversation and LLM-driven planner are working, with calendar delivery (invitations or a subscribed feed) and read-only access to the user's calendars through secret iCal addresses. No Google Calendar API integration. See `docs/archive/AUTH-DECOUPLING.md` for the auth-decoupling design and what's deferred (remaining deferred work is tracked as GitHub issues).

This is a non-commercial solo side project. It is currently running in production, but only serves a handful of beta users.

The source is public under **AGPL-3.0-only** (`LICENSE`). External contributions are deliberately not accepted (`CONTRIBUTING.md`) — the maintainer keeps full control and ownership, so there is no CLA and none is needed. Keep that in mind for anything public-facing: no secrets, no personal paths or hostnames, and nothing in the repo that only makes sense on the maintainer's machine.

## Working on the project

A few things to consider while working on the project:
- As a solo project, we have full responsibility and full knowledge - do not ignore pre-existing issues. If you notice an issue that might be a bug, surface it in your response.
- The number of active users is still very low, and they are all aware of the beta status. When absolutely necessary, breaking changes are not out of the question.
- On production, the app runs as a single instance on an Ubuntu VPS. Short downtime is acceptable.
- **The backlog lives in GitHub issues**, not in a markdown file. Labels: a type (`enhancement`, `tech-debt`, `security`, `epic`), one or more `area/*`, and `needs-discussion` for ideas that need a design conversation before anyone builds them. When a doc says something is deferred, link an issue rather than starting a new ideas/TODO file (`docs/IDEAS.md` was retired on purpose). Don't file security weaknesses as public issues.
- Deployment: **a push to `main` publishes a release; it does not deploy.** The `release` job in `.github/workflows/gradle.yml` publishes the built JAR as a GitHub Release (tag `build-<run number>`) and the same JAR as a container image, `ghcr.io/itaypk/taskboard:build-<run number>` and `:latest`, for self-hosters (the `build` job checks on every PR that the image still builds). Production is deployed from the separate ops repo (`Itaypk/itayp-dev`, Ansible), which is also where Nginx is configured, by manually running its "Deploy release" workflow, which pulls that JAR. Don't merge or push to `main` unless asked to, and never deploy by other means.
- When something stands out, consider the product perspective: flag cases where added complexity may not be justified or where user value is unclear—suggesting alternatives where it makes sense.

## Repo layout

- `src/` — Kotlin/Spring Boot backend (package `dev.itayp.tasker`). Entry point: `src/main/kotlin/dev/itayp/tasker/TaskBoardApplication.kt`.
- `tasker-frontend/` — React + TypeScript + Vite app. **Bundled into the backend** at build time: the Gradle `buildFrontend` task runs `npm run build`, and `processResources` copies `tasker-frontend/dist/` into `src/main/resources/static/`. At runtime everything is served same-origin.
- `Dockerfile` + `deploy/` — the self-hosting setup: a runtime image that wraps the CI-built JAR (no build steps inside), and a Compose file (app + Postgres + optional Caddy), `Caddyfile`, `.env.example`. Guide: `docs/SELF-HOSTING.md`. The `deploy/Caddyfile` is a reference for self-hosters, **not** a mirror of the hosted instance's Nginx config.
- `docs/SPEC.md` — product spec (source of truth for intent).
- `docs/MULTIMODAL-CAPTURE.md` — how Telegram quick-add captures from photos and voice notes.
- `tools/` — ad-hoc asset-prep scripts (background removal, bottom-gap leveling, WebP conversion). See `tools/README.md` for the "add a new board mascot" workflow.
- `.github/workflows/gradle.yml` — PR verification (on PRs to `main`) and release (on push to `main`, via the `release` job): a `frontend` job (`npm ci` + `lint` + `test` + `build` in `tasker-frontend/`), the backend `build` job (`./gradlew build` — compiles, runs backend tests, bundles the frontend), and a `dependency-submission` job for Dependabot. Keep both the frontend job and the backend job green — neither subsumes the other (Gradle's `buildFrontend` task runs `npm run build` as a side effect, but never `lint` or `test`).

## Web environment note

When running via **claude.ai/code** (the web environment), the sandbox does not have the project's JVM 25 toolchain installed, so `./gradlew` fails out of the box; CI results are the fallback for confirming correctness. A full local build does work with some setup, and is worth it for larger changes: download a JDK 25 tarball (`https://api.adoptium.net/v3/binary/latest/25/ga/linux/x64/jdk/hotspot/normal/eclipse`) into the scratchpad and point `JAVA_HOME` at it; retry Gradle if Maven Central answers 429 (resolved artifacts are cached between attempts). For the Testcontainers-based tests and for trying the Docker image, start `dockerd` in the background and set `TESTCONTAINERS_HUB_IMAGE_NAME_PREFIX=mirror.gcr.io/` (Docker Hub rate-limits the sandbox; pull other images as `mirror.gcr.io/library/<image>`).

## Common commands

Backend (run from repo root):
- `./gradlew bootRun` — run the Spring Boot app with `--spring.profiles.active=dev` (set in the Gradle task); uses in-memory H2, so no database setup is needed, and bundles the frontend as a side effect of `processResources`.

Frontend (run from `tasker-frontend/`, only needed for fast iteration with HMR):
- `npm run dev` — Vite dev server on `:5173`. You'll need a reverse proxy or CORS for it to talk to the backend on `:8080`; in most workflows it's simpler to just `./gradlew bootRun` and edit through the bundled build.
- `npm run lint` — ESLint. Zero warnings/errors is the baseline CI gate — fix lint issues rather than disabling rules wholesale (an `eslint-disable` for a specific, justified line is fine; see `WeeklyPlanDrawer.tsx`'s `set-state-in-effect` disable for the convention).

## Auth model (important — affects every new endpoint)

There are eight independent `SecurityFilterChain` beans (seven unless MCP OAuth is enabled):

1. **`h2ConsoleFilterChain` (`@Order(0)`)** - applies for the `dev` profile only; allows full access to the `/h2-console` endpoint.
2. **`prometheusFilterChain` (`@Order(1)`)** — matches only `/actuator/prometheus`. Stateless HTTP Basic Auth; credentials come from `PrometheusAuthProperties` (`TASKER_PROMETHEUS_USERNAME` / `TASKER_PROMETHEUS_PASSWORD`). CSRF disabled.
3. **`externalApiFilterChain` (`@Order(2)`)** — matches `/api/external/**` and `/mcp` (the MCP server). Stateless bearer-token auth for the external API (see below). CSRF disabled.
4. **`internalFilterChain` (`@Order(3)`)** — matches only `/internal/inbound-mail`, where the MTA delivers inbound email. Stateless, CSRF disabled, `permitAll`: the shared delivery token is checked in `InboundMailController` (constant time). Must stay unreachable from outside (the hosted Nginx 404s `/internal/`). See `docs/INBOUND-EMAIL.md`.
5. **`calendarFeedFilterChain` (`@Order(4)`)** — matches `/calendar/**`, the calendar subscription feed (`GET /calendar/<token>.ics`, `CalendarFeedController`). Stateless (a poll never creates a session or sets a cookie), CSRF disabled, GET/HEAD `permitAll`: the 256-bit token in the path is the authentication, checked in the controller. See "Calendar delivery" below.
6. **`webhookFilterChain` (`@Order(5)`)** — matches `/webhooks/**`, inbound chat-platform webhooks (today `GET|POST /webhooks/whatsapp`, `WhatsAppWebhookController`; everything else under the prefix is denied). Stateless, CSRF disabled, `permitAll` on exactly those methods and paths: the provider's HMAC over the raw body (`WebhookSignatures`) is the authentication, checked in the controller in constant time. A signed delivery always answers 200, since anything else makes Meta redeliver for a week. Only logs deliveries until `TASKER_WHATSAPP_ACCESS_TOKEN` and the phone number id are set, then hands them to capture (`WhatsAppMessaging`); never log bodies, phone numbers or message text outside the `TASKER_WHATSAPP_LOG_PAYLOADS` testing aid. Plan: `docs/MESSAGING-CHANNELS.md`.
7. **`mcpAuthorizationServerFilterChain` (`@Order(6)`)** — only with `tasker.mcp.oauth.enabled` (#379, `docs/MCP-OAUTH.md`; off until tried with real clients): the OAuth authorization server's own endpoints (`/oauth2/*`, `/.well-known/oauth-authorization-server`), on Spring's authorization server with our storage (`HashedOAuth2AuthorizationService`: hashes only, refresh rotation with replay detection). Reads the `SESSION` cookie at `/oauth2/authorize` but never creates a session, and sends a signed-out browser to the SPA's `/connect` (sign-in, then consent); CSRF off (the consent `state` binds the answer to its authorization). The consent answer comes back as JSON, not a redirect, because the hosted CSP's `form-action 'self'` would block a form post's redirect to the app.
8. **`securityFilterChain` (`@Order(7)`)** — everything else. Session-based with a `SameSite=Lax`, `HttpOnly`, `Secure` (prod) cookie (`SESSION`), 30-day rolling timeout. 

Session chain details:
- **CSRF** via `CookieCsrfTokenRepository.withHttpOnlyFalse()` — mutating requests must echo the `XSRF-TOKEN` cookie value as the `X-XSRF-TOKEN` header. Login endpoints (`/api/auth/dev-login`, `/api/auth/demo-login`, `/api/auth/email`, `/api/auth/email/callback`, `/api/auth/password`) are exempt because they create the session (the magic-link token in the body is the credential); the Telegram OIDC start/callback are GETs (inherently CSRF-safe — the OAuth `state` parameter is the anti-forgery token; same for Google's). Account-linking endpoints (`/api/auth/identities/**`) are **not** exempt — the user is already signed in there. Frontend `api.ts` handles the token automatically.
- **Identity model**: login/registration is decoupled from Telegram. Each external login is a row in `auth_identities` (`provider` + `provider_user_id` → `user_id`; a user may have several). `UserAuthService.loginOrRegister(provider, providerUserId, verified, onExisting, onCreate)` is the generic core; the Telegram/email callers are thin wrappers. `TaskerPrincipal` carries only `userId`, so the session layer is provider-agnostic. **Never assume `user.telegramId` is non-null** outside the Telegram front door. Nor that a non-null one is reachable: a bot can't write to anyone who hasn't written to it first, so unprompted pushes gate on `users.telegram_chat_ready_at` (owned by `TelegramReachabilityService`, enforced by `ScheduledConversationChannelResolver`). The bot works only in a user's private chat: per-chat state is keyed by chat id while the account comes from the sender, so `TelegramChannel` drops updates from groups and channels and leaves them.
- **Login paths**:
  1. Telegram OIDC redirect flow (`TelegramOidcController`): `GET /api/auth/telegram/start` builds an OAuth2 Authorization Code + PKCE request (state/PKCE stashed in session) and 302s to `oauth.telegram.org`; `GET /api/auth/telegram/callback` exchanges the code for an `id_token` (JWT), validates it via `TelegramOidcService` (`NimbusJwtDecoder` against Telegram's JWKS — signature, issuer, `aud`=Client ID, expiry), then `loginOrRegister('telegram', …)`. The id_token's `id` claim is the Telegram user id, so it maps onto the same `auth_identities.provider_user_id` the legacy Login Widget used (no data migration). Requires `TASKER_TELEGRAM_CLIENT_ID` / `TASKER_TELEGRAM_CLIENT_SECRET` from BotFather → Bot Settings → Web Login.
  2. Google OIDC redirect flow (`GoogleOidcController`, `GoogleOidcService`): the same start/link/callback shape as Telegram under `/api/auth/google/*`, sharing the session round-trip helper `OAuthRoundTrip` (per-provider attribute prefix). Scopes `openid email` only — non-sensitive, so no Google review; Calendar access must be a separate incremental consent, never added here. The identity key is the id_token `sub`, never the email. `UserAuthService.loginByGoogle` signs a new Google account into an existing account holding the same email only when `GoogleAuthData.trustedEmail` (verified + Gmail or Workspace `hd`) and that account verified the address; otherwise `?googleLogin=emailConflict`. Requires `TASKER_GOOGLE_CLIENT_ID` / `TASKER_GOOGLE_CLIENT_SECRET`.
  3. `POST /api/auth/email` (send) + `POST /api/auth/email/callback` (consume) — passwordless magic link. The emailed link opens a confirm page that checks the token with the side-effect-free `GET /api/auth/email/precheck` and consumes it only on the POST, so mail scanners that prefetch links (Proofpoint URL Defense, Safe Links) can't burn it; `GET /api/auth/email/callback` survives only as a 302 shim for old links. Single-use, 30-min, rate-limited token in `email_login_token` (pending email encrypted under the app KEK via `UserCryptoService.encryptSystem`; no user DEK exists yet). Always 200 on send (no account enumeration). Gated by `TASKER_EMAIL_ENABLED`.
  4. `POST /api/auth/demo-login` — a real but *unclaimed*, channel-less account (no auth identity), reclaimed after inactivity until the user links a login method. Refused (`RegistrationClosedException` → 403 `REGISTRATION_CLOSED`) when `TASKER_DEMO_ENABLED=false` or registration is closed.
  5. `POST /api/auth/password` (`PasswordAuthController` → `LocalLoginService`) — operator-listed username/password users from `TASKER_LOCAL_USERS` / `TASKER_LOCAL_USERS_FILE` (bcrypt hashes in config; no sign-up/change/reset). Provider `local`, keyed by lowercase username; the account is provisioned on first login through `loginOrRegister`. For self-hosted instances without SMTP or Telegram. A `local` identity can't be unlinked (the next login would silently provision a fresh account). Wrong credentials answer 400 `INVALID_CREDENTIALS`, not 401 (the SPA treats 401 as "session expired").
  6. `POST /api/auth/dev-login` — `@Profile("dev")` only, deterministic UUID (`UUID.nameUUIDFromBytes("tasker-dev-user".toByteArray())`). Used by `DevDataInitializer` on startup so H2 always has a usable dev user.
- **Registration policy** (`RegistrationPolicy`, `TASKER_REGISTRATION=open|closed`): enforced in `UserAuthService.loginOrRegister`'s create branch, so every provider but `local` is covered; `EmailLoginService.requestLogin` additionally skips mailing unknown addresses on a closed instance (silently — no enumeration). Which methods the login page renders comes from the config `IndexHtmlController` inlines into `index.html` (`PublicConfigProvider` → `LoginMethods`; also at `GET /api/public/config`), never from `VITE_*` build-time values, so one build serves any instance.
- **Account linking**: `GET /api/auth/identities` (`AccountLinkController`, authenticated) lists connected methods and `DELETE /api/auth/identities/{provider}` unlinks (guarded against removing the last login method). Linking a Telegram account uses the same OIDC round-trip as login: `GET /api/auth/telegram/link/start` (authenticated; `TelegramOidcController`) → callback in "link" mode → `AccountLinkService.linkTelegram` (re-publishes `UserPlanningScheduleChangedEvent` so a previously-skipped planning cron registers). Linking Google is the same round-trip under `/api/auth/google/link/start` → `AccountLinkService.linkGoogle` (`/settings?googleLink=<code>`). Verifying an email in settings (`EmailVerificationService.confirmVerification`) also attaches an `email` identity, so a verified email is a login method. Linking an identity already owned by **another** account is refused (the callback redirects to `/settings?telegramLink=conflict`) — no data-bearing account merge.
- **Controllers inject `@AuthenticationPrincipal principal: TaskerPrincipal`** and use `principal.userId: UUID`. Never hardcode user ids.
- **Board-scoped content API**: tasks, categories, and tags are owned by a *board* (see `docs/BOARD-MODEL.md`), and their endpoints live under `/api/v1/boards/{boardId}/…`. The services (`BacklogTaskService` etc.) open every board-scoped method with `BoardMembershipService.requireMember(userId, boardId)`; a non-member gets a uniform 403 (`BoardAccessDeniedException`) whether or not the board exists. New board-content endpoints must follow this shape. The planner already spans every board a user belongs to (`PlannerTaskSelector`, `BacklogTaskService.getAssistantVisibleTasks`/`findTask`); code paths that don't name a board explicitly (Telegram quick-add, dev planning, tag/category listing) fall back to `BoardMembershipService.resolveDefaultBoard` (the user's oldest membership) — this is intended default-board behavior, not a temporary bridge. Personal resources (settings, plans, planning, account, stats) stay user-scoped. So does task search (`/api/v1/task-search`, `TaskSearchService`, #236), which spans every board and status; it's a POST so search text never reaches an access log.
- **Writing a new session**: call `SessionAuthenticator.authenticate(principal, method, request, response)` (`method` is the `LoginMethod`, reported back by `/me`). It saves the context via `HttpSessionSecurityContextRepository.saveContext` — **this call is mandatory** in Spring Security 7 or the session cookie won't be issued.
- **401 vs 403**: `exceptionHandling { authenticationEntryPoint = HttpStatusEntryPoint(UNAUTHORIZED) }` means unauth requests to `/api/**` return 401 JSON (the SPA listens for 401 and clears auth state). Missing/invalid CSRF returns 403.
- **Session persistence**: sessions are stored in the `SPRING_SESSION` / `SPRING_SESSION_ATTRIBUTES` tables via `spring-session-jdbc`, so they survive application restarts. `spring.session.jdbc.initialize-schema: never` — the schema is owned by Liquibase (the DDL lives at the end of changeset `001-schema.xml`). Every request updates `last_access_time`, so the 30-day TTL rolls forward for active users and only idle sessions expire. Expired rows are GC'd by Spring Session's internal scheduled cleanup. New attributes are written as an upsert (`SessionConfiguration.sessionAttributeUpsertCustomizer`: `ON CONFLICT` on Postgres, `MERGE` on H2), because parallel requests on one session that add the same attribute otherwise fail on its primary key. The `SESSION` cookie's own `Max-Age` (30 days) would otherwise count from login, since Spring Session writes the cookie only when the session id changes: `SessionCookieRefreshFilter` re-issues it at most once a day so it rolls with the server-side timeout.
- **Ended sessions (#363)**: the server can't tell an ended session from a first visit (an expired cookie isn't sent), so the SPA keeps a `backlog.lastSignIn` marker (`src/auth/lastSignIn.ts`: the sign-in method `/api/auth/me` reports from `SessionAuthenticator`'s `LoginMethod` stamp, and `claimed`; nothing personal). A deliberate sign-out forgets it; while it's there, the landing page shows a "your session ended" note with a one-click way back in.
- **Absolute session lifetime**: on top of the 30-day *idle* timeout, `AbsoluteSessionLifetimeFilter` caps a session's total life at `tasker.session.max-lifetime` (default **365 days**, `TASKER_SESSION_MAX_LIFETIME`). The anchor is a session attribute stamped by `SessionAuthenticator` on every login, so it means "a year since last sign-in". The filter is registered at order `-101` — *ahead* of the Spring Security chain — so an over-age session is invalidated before authorization runs, and it expires the `SESSION` / `XSRF-TOKEN` cookies on the way out.
- **Active sessions / revocation**: `SessionAuthenticator` also stamps the Spring Session principal-name index (`SPRING_SESSION.PRINCIPAL_NAME` = user UUID), a coarse device label, and the client IP **encrypted under the user's DEK**. `UserSessionService` reads them back via `FindByIndexNameSessionRepository.findByPrincipalName` to power `GET /api/auth/sessions` and `POST /api/auth/sessions/revoke-others` (`SessionController`, authenticated + CSRF), surfaced in Settings → Sign-in & devices. No session identifier is ever sent to the browser — revocation is all-others-at-once, deliberately. Sessions created before this shipped carry none of these attributes and must keep listing with nulls.
- **CORS**: allow access from common localhost ports (NPM default and IntelliJ local files), and the base production URL (read from configuration)

## External API (`/api/external/v1`)

A token-authenticated task and weekly-plan API for scripts, automations, and AI assistants. Full design note:
`docs/EXTERNAL-API.md`. Contract and skill are served publicly from `/external-api/openapi.yaml`
and `/external-api/SKILL.md` (that path prefix, not `/api/...`, so the `/api/**` authenticated
rule doesn't hide them).

- **Four places advertise the API; they move together.** `/.well-known/api-catalog` (RFC 9727
  linkset, generated by `ApiCatalogController` from `AppProperties.baseUrl` — the media type and
  absolute URLs are why it isn't static), `/llms.txt`, `sitemap.xml`, and the `service-desc` /
  `service-doc` link relations in `tasker-frontend/index.html`. Changing an endpoint path,
  a filename, or the base URL means updating all four. The MCP server is advertised by the
  api-catalog, `/llms.txt`, its Server Card (`/mcp/server-card`) and the registry's `server.json`
  at the repository root, which must match the card (same test). `DiscoveryIntegrationTest` pins them, and
  asserts response **bodies**: `SpaErrorController` forwards unmatched paths to `index.html`, so a
  broken path answers with a page rather than an error.

- **Do not add token auth to `/api/v1`, and do not point an agent at it.** `PUT /api/v1/boards/{b}/tasks/{id}`
  is a **full replace** — omitted fields reset to defaults, so a partial write silently destroys
  description, tags, deadline and priority. The external API exists partly to give unattended
  callers a real `PATCH`. Keeping the surfaces separate also bounds a leaked token's blast
  radius to task content and the weekly plan (no account deletion, settings, planning conversation, or board admin).
- **`ApiTokenAuthenticationFilter` installs the same `TaskerPrincipal` as the session flows.**
  This is load-bearing: below the security layer a token request is indistinguishable from a
  session one, so `BoardMembershipService.requireMember` and the per-user rate limiter work
  unchanged. Only the authorities differ (`EXTERNAL_READ` / `EXTERNAL_WRITE` / `EXTERNAL_PLAN`, from
  the token's `read` ⊂ `write` ⊂ `plan` scope, enforced on the filter chain rather than in controllers).
  `plan` gates anything that reaches the user's calendar.
- **Plans are written only through `DirectPlanService`** → `PlanFinalizationService`, the built-in
  planner's own path, so invitations, the feed and reminders follow the slot diff. A `PUT` replaces
  the week's plan but keeps already-planned assistant-hidden tasks it doesn't list.
- **Isolation, both pinned by `ExternalApiSecurityIntegrationTest`**: a `SESSION` cookie cannot
  authenticate `/api/external/**` (`STATELESS` ⇒ `RequestAttributeSecurityContextRepository`,
  which never reads the session), and a token cannot authenticate `/api/v1/**` (the filter is on
  that one chain only).
- **Token minting stays on the session chain** (`/api/v1/api-tokens`, `ApiTokenController`) so a
  token can never mint a successor or widen its own scope. Only the SHA-256 hex digest is stored;
  the plaintext is shown once. Generate and hash every capability secret (magic
  links, invitations, email verification, API tokens) with `CapabilityTokens`; never store the plaintext.
- **New endpoints go in `dev.itayp.tasker.external` as thin adapters** — DTO shaping and argument
  validation only, delegating to the existing services. Never reimplement access checks there.
  The logic goes in an `External*Operations` class (shared by every external surface, refusing with
  `ExternalApiProblem`); the controller only adds HTTP. Errors are RFC 7807 with a `detail` written
  for a model to read (name the allowed values), so an agent can self-correct.
- **The MCP server (`/mcp`, `dev.itayp.tasker.mcp`) is another shell over the same operations.** A
  new external endpoint gets a tool in `BacklogMcpTools` too, with a `title` and all three hints. Tool
  scopes are checked in `McpToolExecutor` (one URL, so the chain can't). Two SDK servers serve the
  two protocol generations; see "MCP server" in `docs/EXTERNAL-API.md`.
- **The AI access setting applies to `/mcp`, not to the REST API.** `McpToolExecutor` refuses every
  tool while the user has it off, and passes the boards a model may read as `ReadableBoards`, which
  every `External*Operations` method that touches board content takes explicitly. A new one must too.
- **OAuth access tokens (`blo_`) authenticate `/mcp` only** (#379, while `tasker.mcp.oauth.enabled`):
  `ApiTokenAuthenticationFilter` resolves them through `OAuthAccessTokenResolver` to the same
  principal and scope authorities, and refuses them on `/api/external/**` like unknown tokens.
  Clients come from open dynamic registration or a Client ID Metadata Document (an `https`
  `client_id`, fetched through `GuardedHttpClient` and cached in `oauth_client`; a new one only for a
  signed-in user, `DocumentClientFilter`).
- Users see and end OAuth connections in Settings → Connected apps (`ConnectedApps.kt`, session
  chain only, like token minting).
- Remember to clear new user-owned tables in `AccountService.deleteUserData` (`api_token` already is).

## What's new

`/whats-new` (#289) is a content page of hand-written release notes, `tasker-frontend/src/auth/whats-new.md`.

- **A PR that users would notice adds an entry; most PRs don't.** Nothing for dependency bumps, refactors,
  fixes few people hit, or an unfinished feature. Newest first, `## <date>` then `### <title>` and one to
  three plain sentences on what the user can now do: no build numbers, issue links or internal names.
- **A feature behind a configuration flag** goes inside `{{#MCP_OAUTH}}` … `{{/MCP_OAUTH}}` (each marker on
  its own line), so it appears where the flag is on. Names are in `ContentPageRenderer.isSectionShown`;
  they work in every content page.
- **Never delete an entry or change its heading level**: "unseen" is a count of `###` headings (`WhatsNew`),
  compared with what the open tab started on (the toast's link) and what the account last saw
  (`user_settings.whats_new_seen_count`, the dot on the menu item).

## Edit conflicts on tasks

Tasks carry an optimistic-lock `version` (`@Version`, GitHub issue #450). A `PUT` that sends an
older one is refused with 409 `TASK_EDIT_CONFLICT` (the external API: `If-Match` → 412), and so is
a write that loses a race at flush (`ObjectOptimisticLockingFailureException`). A missing version
skips the check, which is what server-side callers (planner, Telegram, recurrence) rely on: they
read and write in one transaction. The SPA goes through `saveTaskEdit` (`src/taskConflict.ts`):
one-field actions are redone on the latest copy, edits built on what the user saw are retried only
when nothing editable changed, otherwise the drawer asks. Every write bumps the version, including
reorder and plan stamps, which is why that "nothing editable changed" retry exists. Bulk JPQL
updates (`BacklogTaskRepository`'s `@Modifying` queries) don't bump it.

## Messaging channels (WhatsApp)

Chat apps as quick-add sources, reactive-only: the bot only ever replies, so no WhatsApp message
templates (`docs/MESSAGING-CHANNELS.md`, issue #268). A provider's webhook turns deliveries into
`InboundEvent`s for `MessagingCaptureService` (`channel/messaging`), which de-duplicates by
message id, serializes per conversation, resolves the link, gates on AI access and drives
`QuickAddFlow`. What bites:

- **A link is not a login method.** `channel_link` is its own table, never `auth_identities`, so it
  can't satisfy the "last login method" guard. Only claimed accounts can link; a chat account
  linked to one user is refused for another (no merge).
- **Chat account ids and link codes are low-entropy**, so their lookup keys are `ChannelLinkHasher`
  HMACs, and the ids and phone numbers are kept only encrypted under the user's DEK. Never log
  either, or message text: hashed event ids and user ids only (`InboundEvent`/`ConversationKey` mask
  their `toString` for that reason).
- **Provider message ids embed phone numbers** (a WhatsApp `wamid.…` is base64 of the chat
  partner's number), so log `MessageLogId.of(id)` / `InboundEvent.logId`, never the raw id.
- **An unlinked sender gets one "how to connect" reply per day** (`channel-unlinked-reply`): on
  WhatsApp each is a billable message to a stranger.
- These channels never plan or run commands: a `CaptureEntry.Routed` gets `messaging.capabilities`.
- **WhatsApp beans exist only when fully configured** (`@ConditionalOnWhatsAppCapture`, which binds
  `WhatsAppProperties.captureActive`): no `WhatsAppMessaging` bean means WhatsApp isn't offered in
  Settings and the webhook only logs. A sender is keyed by the BSUID (`from_user_id`), never the
  phone number, which Meta may omit.
- **Bot strings are rendered by each channel's `MessageFormatter`, never written as markup in a
  bundle.** WhatsApp uses `*bold*`/`_italic_`, not Telegram's HTML: pass `f.bold(x)` as the
  argument rather than putting `<b>{0}</b>` in `messages*.properties`. Quick-add button labels must
  fit WhatsApp's 20-character buttons in every bundle (`WhatsAppButtonLabelsTest`).

## Inbound email

Users get a personal address, `tasks.<token>@<TASKER_INBOUND_MAIL_DOMAIN>`, and mail sent there
becomes a task, fire-and-forget (`docs/INBOUND-EMAIL.md`). What bites:

- **The token in the address is the only authentication; `From:` is never identity.** It is 10
  base32 characters, too short for `CapabilityTokens`' plain SHA-256, so its lookup key is an HMAC
  under a KEK-derived key (`InboundMailTokenHasher`), and it is also kept encrypted so Settings can
  show the address again.
- **Forwarded mail is a stranger's text in front of the model.** The email prompt block says it is
  data, never instructions, and an email capture can only create tasks and events. Keep it that way
  before letting email reach anything with more power.
- **Never reply to the sender.** Confirmations go to the user's Telegram or their own verified
  email only; bounces and `Auto-Submitted:` mail are dropped, so nothing can loop.
- The MTA retries on anything but 2xx/4xx, so "can't take it now" must never be a 4xx.

## Calendar delivery

How agreed blocks (and one-off events) reach the user's calendar is one setting,
`user_settings.calendar_delivery` = `NONE` | `EMAIL` | `FEED` (`CalendarDelivery`, GitHub issue #346).
It replaced the `calendar_invite_email` boolean, which is still written (true exactly for `EMAIL`) so
a rollback keeps working.

- **Change it only through `CalendarDeliveryService`**, never the settings form: a switch from
  invitations to the feed cancels the upcoming invitations, and a switch to invitations sends them,
  or blocks show twice or not at all. The SPA's calendar card saves on its own, after confirming.
- **The feed is computed per request** from finalized plans and live one-off events
  (`CalendarFeedContent`), so nothing is "pushed" when a plan changes. Future slots of a task
  that's done, archived or deleted are dropped, mirroring the invitations
  `TaskCompletionCancellationService` cancels.
- **Feed UIDs differ from invitation UIDs** (`plan-<taskId>-<epoch>@<host>`, `event-<id>@<host>`),
  so a cancelled invitation and a feed event are never taken for one another, and a calendar we
  read back (#347) can recognize our own events by the host suffix.
- **The token is the path.** Never log the request URI on that path (`UnhandledExceptionResolver`
  redacts it); the hosted Nginx redacts it from the shipped access log.
- A link survives a switch away from the feed (it serves an empty calendar), so switching back
  needs no re-subscribing; "New link" replaces it.

## Task import from other apps

Uploading another app's export file (#404; `dev.itayp.tasker.taskimport`, `docs/TASK-IMPORT.md`).
A format is a `TaskImportParser` bean that produces the common `PortableProject`; only
`TaskImportWriter` writes, and the summary (`confirm=false`) and the import run the same `plan`.
Not the account restore (`AccountImportService`), which stays separate. The uploaded file is never
stored or logged, and the writer records no per-task change events (they'd flood the planner prompt).
The reverse, a board exported for another app (#432, `dev.itayp.tasker.taskexport`,
`docs/TASK-EXPORT.md`), reads the board into the same `PortableProject` and hands it to a
`TaskExportWriter` per format, which names what its format loses as warnings.

## Reading users' calendars

Users can give the planner up to five secret iCal addresses (`calendar_source`, GitHub issue #347;
`dev.itayp.tasker.calendar.source`). They're read when a planning conversation starts
(`CalendarSourceService.readWindow`, 15-minute in-memory cache) and listed in the prompt by
`KnownEventsCalendarWindowProvider`. What bites:

- **The address is a server-side request a user chooses.** Fetch only through `IcsFetcher`, which
  sends every hop through `GuardedHttpClient` (`dev.itayp.tasker.net`, also used for MCP clients'
  metadata documents). That checks every resolved address (in OkHttp's `Dns` hook, so the checked
  address is the one connected to, plus IP literals separately); `IcsFetcher` follows redirects by
  hand. Never fetch a user URL with `RestClient` or another client. Don't add Apache HttpClient 5 to the classpath either: Spring then
  picks it for every `RestClient`/`TestRestTemplate`, which broke the session tests.
- **The address is a credential.** It's encrypted under the user's DEK, never sent back (Settings shows
  the host), and never logged; the same goes for labels and event text. Log ids and `IcsFetchError` codes.
- **No events are stored**, only the latest read's status. The data export leaves the table out.
- **Event text is someone else's text** (whoever organized the meeting): it goes into the prompt through
  `ExternalContent.wrap`. `BUSY` calendars send times only.
- **Our own events come back** through the user's calendar (the feed, invitations, one-off events), so
  the provider skips them by UID before the planner can take them for meetings. Keep the UID shapes
  in "Calendar delivery" recognizable.
- ical4j registers each file's VTIMEZONEs in a JVM-wide pool that never shrinks, so `IcsParser` caps
  them per file; keep that cap if you touch the parser.
- **Public holidays** (#413, `calendar.holiday`): users pick up to three countries
  (`user_settings.holiday_regions`, plain ISO codes). `HolidayCatalog` maps each to a Google calendar
  name (`holiday-regions.properties`; names aren't ISO codes, check edits with
  `tools/verify-holiday-calendars.sh`) and only ever reads the `.official` variant, which leaves out
  observances. Those URLs come from the catalog, never a user, so they're fetched as `TRUSTED`, cached
  per (region, language) and shared across users. In the prompt they're context, not blocked time:
  the planner asks whether the user is off rather than assuming.

## Security response headers and caching

All HTTP response security headers (CSP, HSTS, X-Frame-Options, X-Content-Type-Options, Referrer-Policy, Permissions-Policy) **and all `Cache-Control` policy** are owned by **Nginx in front of the app**, not Spring. The Nginx config lives in a separate Ansible repo, `Itaypk/itayp-dev`, under `ansible/roles/nginx/` — there is **no** copy of it in this repo (one used to be checked in under `nginx/` and had drifted badly; don't reintroduce it).

- **Why not the app**: in prod the SPA's HTML document (`/`, and the SPA routes `/settings`, `/terms`, … which are `forward:/index.html`) is served by Spring's welcome-page / static-resource handler, and Spring Security's `HeaderWriterFilter` does **not** run on that forwarded response — so an app-layer CSP would silently miss the one response that matters most for XSS. Putting headers in Nginx covers it uniformly, and avoids emitting a duplicate header behind the proxy.
- **Do not add `contentSecurityPolicy`/header writers to `SecurityConfiguration`'s session chain.** `SecurityIntegrationTest` asserts the app emits *no* CSP precisely to catch a re-introduction (which would double the header behind Nginx). The dev-only `h2ConsoleFilterChain` is the lone exception (its own `frame-ancestors 'self'`).
- **CSP is per-vhost, never in the shared snippet.** `roles/nginx/files/snippets/security-headers.conf` (HSTS/X-Frame-Options/nosniff/Referrer/Permissions) is included by *every* vhost, so a CSP there would impose Backlog's policy on the other sites. CSP is instead a `csp:` field on the `tasks` service in `group_vars/all/main.yml`, emitted by `templates/vhost.conf.j2` into each Backlog `location` (the SPA static locations **and** the catch-all that serves the document forwards + API). Because Nginx `add_header` is replace-not-merge, every location that emits CSP must also re-`include security-headers.conf` or it drops the rest.
- **Local dev has no Nginx**, so responses carry no security headers there — expected; don't "fix" it by adding them to Spring.
- Known cosmetic wart: Spring's default `X-Frame-Options: DENY` still leaks on directly-served responses (e.g. `/assets/*`), doubling Nginx's `SAMEORIGIN`. Harmless (CSP `frame-ancestors 'none'` is authoritative), left as-is.

Caching, same ownership, same file (`templates/vhost.conf.j2`, the `spa: true` branch — the `tasks` service sets `spa: true`):

- `SecurityConfiguration` sets `cacheControl { disable() }` on the session and external-API chains, so **the app emits no `Cache-Control` of its own**. It is not that Spring sets a permissive value — the writer is off. Don't read that `disable()` as "assets are cached by Spring"; there is no `addResourceHandlers` override and no `spring.web.resources.cache` config anywhere.
- Nginx sets the policy on three groups of locations, each of which does `proxy_hide_header Cache-Control` first (so the app's value, if it ever had one, is replaced): `/assets/` → `public, max-age=31536000, immutable` (Vite content-hashes those filenames); `/` and `/index.html` → `no-cache, no-store, must-revalidate` (entry points are unhashed and must always re-resolve to current asset names); root-level unhashed assets — a regex over `svg|png|ico|jpg|jpeg|gif|webp|avif|webmanifest` anchored to one path segment, plus an exact `/manifest.json` — → `public, max-age=86400`. That last group is what covers the files Vite copies verbatim from `tasker-frontend/public/`: `manifest.json`, `apple-touch-icon.png`, `favicon.ico` and the PNG favicons (all referenced from `index.html`'s `<head>`), plus `og-image.png`.
- **Everything else gets no `Cache-Control` at all** — it falls through Nginx's catch-all `location /`, which doesn't touch the header. That covers `/api/**` (so task JSON ships with no `private` and no `no-store`), the discovery documents (`/.well-known/api-catalog`, `/llms.txt`), and `robots.txt` / `sitemap.xml`. Those are left to browser heuristic caching. For `/api/**` this is an accident of the blanket `disable()`, not a decision; `docs/FAST-INITIAL-LOAD.md` (option C) is where it gets revisited.
- The anchoring on that regex is load-bearing. A bare `\.(png|svg)$` would also match `/assets/*`, and **regex locations take precedence over the `location /assets/` prefix**, so the looser form would silently replace `immutable, max-age=31536000` with a day on every hashed asset. Don't relax it.
- **Local dev has no Nginx**, so nothing carries `Cache-Control` there either — same reason security headers are absent locally. Don't "fix" it in Spring.

## Data model

- **UUIDs everywhere**: user ids, task ids, category/tag ids. Stored as `UUID` columns with foreign keys to `users(id)`. We are using UUIDv7 whenever possible, for better DB index performance.
- **Auth tables**: `auth_identities` (changeset `005`) holds login identities — `(provider, provider_user_id)` unique, FK to `users(id)`. Profile/display data (Telegram username, encrypted email) stays on `users`; only the lookup *keys* live in `auth_identities`. `email_login_token` (changeset `006`) holds pending magic-link logins (email encrypted under the app KEK, `email_hash` as the non-secret handle). When deleting a user, clear `auth_identities` (and `email_login_token` is self-expiring) — see `AccountService.deleteUserData`. `users.telegram_id` / `users.email_hash` are **not** superseded by `auth_identities`: they hold profile state (Telegram reachability, the user's email) and are kept in sync with the identity rows, while identity *resolution* goes through `auth_identities`. There is no plan to retire them.
- Liquibase runs on startup against H2 (dev/test) and Postgres (prod). `spring.jpa.hibernate.ddl-auto: validate` — Hibernate does **not** manage schema. The master changelog is `src/main/resources/db/changelog/db.changelog-master.xml`; additional changesets live under `src/main/resources/db/changelog/changesets/` and are wired in via `<include>`.
- **The app is deployed against a real Postgres database, so migrations are additive only.** Never edit a previously-applied changeset (including `id="1"`) — add a new changeset with the next integer id instead. Renames, column-type changes, and drops must be done through new changesets that preserve existing data.
- **Large text columns**: use `type="LONGVARCHAR"` in Liquibase and `@Column(columnDefinition = "TEXT")` in the JPA entity. Liquibase maps `LONGVARCHAR` → `TEXT` in Postgres and `VARCHAR` in H2; both satisfy Hibernate's schema validation for a `String` field. Do **not** use `type="TEXT"` in Liquibase — H2 maps that to CLOB, which fails validation. `context_block` (changeset 1) is a legacy exception: it's `VARCHAR(4096)` and has no `columnDefinition`.

## Stack notes that affect how you write code

- **JVM 25** via Gradle toolchain (`build.gradle.kts`). Never change Java version without explicit approval.
- **Kotlin Spring plugins**: `kotlin-spring` (auto-opens Spring-managed classes) and `kotlin-jpa` with `allOpen` for `@Entity`, `@MappedSuperclass`, `@Embeddable`. Don't mark JPA entities `open` manually.
- **Jackson**: uses `tools.jackson.module:jackson-module-kotlin` (Jackson 3.x, `tools.jackson` package), not `com.fasterxml.jackson.*`. Import accordingly.
- **Handlebars**: uses Handlebars.java for AI prompts and email templates. Prompt templates live in `src/main/resources/prompts/`, emails under `src/main/resources/emails`. 
- **Spring Boot 4.2.x**.
- **LLM**: We use a thin, hand-rolled abstraction over the OpenRouter API (Nescioquid's `openrouter-client`). We are not using frameworks such as Spring AI. `TASKER_AI_PROVIDER=openai-compatible` points it at any OpenAI-compatible server instead (GitHub issue #331): the library drops OpenRouter's request extensions there, and capabilities come from the operator (`TASKER_AI_OPENAI_COMPATIBLE_*`, turned into the library's `declaredCapabilities` in `AiClientConfiguration`) rather than OpenRouter's model metadata. OpenRouter-only settings carry `OPENROUTER` in their name (`TASKER_AI_OPENROUTER_ZERO_DATA_RETENTION`); never promise zero data retention for the compatible provider (`AiProperties.zeroDataRetentionInEffect`).
- **Prompt content written by others**: task titles/descriptions (a shared board's co-members, or a forwarded email that became a task), emails, files, and calendar events go into a prompt through `ExternalContent.wrap` (a block with a random guard per block), and that call's system prompt carries `ExternalContent.RULE`. Do the same for any new prompt input. It's defense in depth, not a boundary (GitHub issue #300).
- **Databases**: H2 in-memory for dev (`application-dev.yaml`) and unit/slice tests. Postgres for prod (`application-prod.yaml`). Integration tests under `@ActiveProfiles("prod")` spin up a real Postgres instance via TestContainers (`AbstractIntegrationTest.Initializer`). Config is split across `application.yaml` (base), `application-dev.yaml`, and `application-prod.yaml`.
- **Compiler flags**: `-Xjsr305=strict` (JSR-305 nullability → errors) and `-Xannotation-default-target=param-property` (Kotlin 2.x annotation target default). Keep nullability annotations honest.

## Frontend specifics

- React 19, Vite 8, TypeScript ~6.0. Routing via `react-router-dom` v7 (`BrowserRouter` in `main.tsx`); the SPA fallback for non-root client routes (e.g. `/terms`, `/privacy`) lives in `controller/SpaForwardController.kt` — add new top-level routes there too.
- SPA conventions (anonymous first-paint budget, self-hosted web fonts, co-located CSS Modules, static content pages, the auth-aware shell, `api.ts`) live in `tasker-frontend/CLAUDE.md`, which loads automatically when working under that directory.

## Configuration

Full environment-variable reference — names, defaults, provenance — is in `docs/CONFIGURATION.md`. The parts that bite if you don't know them:

- **`TASKER_DATA_KEK` is required in prod, and losing it permanently loses all encrypted data.** Keep the prod value offline and out of any archive that also holds DB dumps.
- **The `standalone` profile is the zero-configuration single jar** (#332, `docs/SELF-HOSTING.md`): an H2 file database in `TASKER_DATA_DIR`, with the KEK and a first `admin` user generated there on first start by `StandaloneEnvironmentPostProcessor` (it has to run before properties bind, so it's registered in `META-INF/spring.factories`, not a bean). Keep it working with no variables set.
- **Under `prod`, only the base URL, DB and KEK are required** (`ProductionConfigValidator` checks `TASKER_APP_BASE_URL`, which has no default there). Every integration — Telegram bot and login, email, AI, Prometheus — is optional and degrades instead of failing startup; `StartupSummaryLogger` prints what's on. `@ConfigurationProperties` binding leaves an unresolved `${VAR}` in place as a literal string rather than failing, so a "required" variable needs an explicit check — don't rely on a missing default to fail fast.
- Media capture is configured **per modality** (`InputModalitySupport`): images go to `TASKER_AI_VISION_MODEL` (falling back to the task-assistant model) and are **declined** (with a "describe it in text" reply) unless that model advertises `image` input in OpenRouter's model capabilities; PDFs go to the same model and need native `file` input (OpenRouter's PDF parsers run as a plugin, outside ZDR, so the engine is pinned to `native`); voice is transcribed by `TASKER_AI_TRANSCRIPTION_MODEL` (`AudioTranscriber`) and then captured as text, so it stays dark until that is set. `TASKER_AI_MULTIMODAL_MODEL` is a deprecated alias for the vision model. Attachment bytes are never persisted or logged.
- The AI tier cap bounds **claimed** accounts holding the full `standard`/`unlimited` grant. Over the cap, new registrations fall back to the bounded `AiTier.DEMO` tier (100k tokens/30d, vs. `standard`'s 1M) rather than losing AI access outright, so there is no runaway-bill risk in granting it unconditionally. Unclaimed/demo accounts always start on `DEMO` and bypass the cap entirely (a demo signup never proves it's a real user, and AI — including the web weekly-planning conversation, which needs no Telegram — is part of the funnel); `UserSettingsService.upgradeToStandardOnClaim` re-runs the cap check when such an account claims itself. `ai_tier = "none"` is no longer reachable from registration — it remains only as a manual admin lever (e.g. to suspend a single account); there is no self-serve "request access" flow. The count-then-insert check isn't transactionally atomic against concurrent registrations; at this app's beta scale, overshooting by one or two is an accepted risk.
- **Usage limits** (`UsageLimitService`, `TASKER_LIMIT_*`, #431) cap open tasks per board and per account, total tasks per board, boards, categories and tags. Any new path that creates one of those calls the matching `requireRoomFor…` before it writes, and a batch checks its whole count first so it's all or nothing. Only open tasks count toward the open limits; completing a recurring task is never checked.
- Email is split into **two independent senders with separate SMTP accounts** — `auth` (critical path: login / register / verification magic links) and `scheduling` (calendar invites) — so a deliverability problem on one mailbox can't take down the other. Delivery is tracked by the `tasker.email.sent{purpose,outcome}` Prometheus counter; hook it to a Grafana alert, especially `purpose=auth,outcome=failure`. The scheduling sender retries transient SMTP failures in-process (`RetryingOutboundChannel`, inside the metrics decorator), so `tasker.email.sent` counts one *final* outcome per email; recovered attempts show up on `tasker.email.retries{purpose}`. Failures before the send (slot parsing, template rendering) never reach the channel and are only logged.
- The application-wide email domain blocklist (`EmailDomainBlocklistService`) is checked on every new address — magic-link login, settings email change, and board invitations all throw `BlockedEmailDomainException` → 400 with `code: BLOCKED_EMAIL_DOMAIN`. Login rejects **loudly** (it used to no-op silently): whether a domain is disposable says nothing about whether an account exists, so this leaks nothing, and at ~75k domains a silent no-op would make a false positive indistinguishable from mail that never arrived. The per-address send rate limit stays silent — that one *is* account-adjacent.
- **The SPA has no `VITE_*` configuration.** Instance-specific values are inlined into `index.html` at runtime by `IndexHtmlController` (`<script id="app-config" type="application/json">`, read synchronously by `src/publicConfig.ts`), so one build serves every instance and nothing is fetched on the critical path — keep it that way rather than adding a build-time variable or a boot-time request. `index.html` is therefore a Handlebars template: `{{appName}}`/`{{homeUrl}}` are HTML-escaped, `{{json …}}` emits script-safe JSON; the Vite dev server fills in defaults via a small plugin in `vite.config.ts`. Every way into the SPA (`/`, `SpaForwardController`, `SpaErrorController`'s 404 forward) ends at that controller, which never sets a status, so forwarded 404s stay 404s.

## Internationalization

Use the user's selected language and locale in the various communication channels (Telegram, email). We are using Spring's `MessageSource`, with message bundles (on `src/main/resources`).
The web UI is localized with i18next; `LAUNCHED_UI_LANGUAGES` (`src/i18n/index.ts`) is `en`, `he`, `ru`, `ar` — `src/i18n/catalog.test.ts` enforces exact key parity with `en` for **every** launched language, so a new user-facing string needs a key in all four `tasker-frontend/src/locales/*/translation.json` files or CI fails. New CSS must use logical properties (`margin-inline`, …); `src/i18n/logical-css.test.ts` fails on physical directional declarations. Emails and Telegram communications are fully localized — keep it that way. See `docs/archive/I18N.md`. 
For gendered language (he, ar), always phrase messages in a gender-neutral way.
British English (`en-GB`) is not a separate translation: it is `en` plus partial spelling overrides (`tasker-frontend/src/locales/en-GB/translation.json`, `messages_en_GB.properties`), resolved by fallback. A new English string with US-specific spelling (color, -ize, …) needs an override there; dates and times already follow the full locale tag.

## Logging

- A rule of thumb for useful log volume: 1-2 INFO + 0-4 DEBUG logs for a mutating operation, 0-2 DEBUG logs for a read-only operation. We might revise that if the number of active users go up.
- Within user context, user IDs are automatically available in the logs through MDC. When relevant, add user IDs explicitly for operations outside the user's context, such as scheduled background tasks.

## Privacy

- Sensitive user data is encrypted at rest. When adding new fields, assess their sensitivity with the user to decide whether they require encryption or not.
- **No sensitive user data in logs**: UUIDs (user IDs, task IDs, session IDs) are fine to log. Task titles, descriptions, notes, and any other sensitive user-authored content are not.

## Testing patterns

- Service unit tests: `@ExtendWith(MockitoExtension::class)` + `mockito-kotlin`. See `BacklogTaskServiceTest`, `UserAuthServiceTest`.
- Controller slice tests: `@WebMvcTest(SomeController::class)` + `@Import(SecurityConfiguration::class)`. Authenticate with `SecurityMockMvcRequestPostProcessors.authentication(UsernamePasswordAuthenticationToken(TaskerPrincipal(userId), null, listOf(SimpleGrantedAuthority("ROLE_USER"))))`, and add `.with(csrf())` for non-GET requests. See `BacklogTaskControllerTest`, `AuthControllerTest`.
- Integration tests: `@SpringBootTest(webEnvironment = RANDOM_PORT)` + `@AutoConfigureTestRestTemplate` + `@ActiveProfiles("dev"|"prod")`. See `SecurityIntegrationTest` — covers cookie reuse, CSRF enforcement, and prod-profile gating of dev-login.
- **Postgres integration tests**: use `@ContextConfiguration(initializers = [AbstractIntegrationTest.Initializer::class])` together with `@ActiveProfiles("prod")`. The `Initializer` starts a shared TestContainers `PostgreSQLContainer` and injects its coordinates into the Spring environment before the context refreshes. See `PostgresIntegrationTest` — validates health/liveness endpoints and JPA CRUD against real Postgres. `SecurityIntegrationProdProfileTest` also uses the initializer because the prod profile requires a live datasource.
- Time-dependent code (`UserAuthService`, `EmailLoginService`, …) takes a `Clock` — tests inject `Clock.fixed(...)`. (Telegram id_token freshness is enforced by the JWT `exp`/`nbf` validators, not a `Clock`.)
- **Frontend** (`tasker-frontend/`): Vitest + React Testing Library + `@testing-library/jest-dom`, jsdom environment — config is the `test` field in `vite.config.ts`, setup file `src/setupTests.ts` (imports `@testing-library/jest-dom/vitest` for the matcher types/assertions). Co-locate test files next to what they cover, named `Foo.test.tsx` (no `__tests__` directory convention) — see `src/NotFoundPage.test.tsx` for the baseline shape. Coverage is intentionally minimal today (CI just needs lint + build + test to stay green); grow it incrementally alongside new/changed frontend code rather than backfilling all at once.
