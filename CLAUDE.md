# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this project is

**Backlog.fyi** is an AI-powered weekly planner: a task backlog plus a Telegram-driven weekly planning conversation that turns the tasks you agree to into calendar time blocks (by emailing calendar invitations or through a subscribed calendar feed; it reads the user's own calendars through secret iCal addresses, see `docs/internals/calendar.md`). The internal codebase package is `dev.itayp.tasker` (historical name); the public-facing product name is **Backlog.fyi**, but it's configurable per instance (`TASKER_APP_NAME`), so user-visible copy never hard-codes it: message bundles and prompt templates say `@APP_NAME@` / `@APP_URL@` (substituted by `BrandedMessageSource` / `PromptTemplateLoader`; `BrandedMessageSourceTest` fails on a literal `backlog.fyi` in a bundle), SPA strings interpolate `{{appName}}` from `useBranding()` (`src/publicConfig.ts`), and the HTML document itself (title, meta/OG tags, JSON-LD, no-JS fallback) is rendered server-side from the built `index.html` as a Handlebars template by `IndexHtmlController`. The product vision (core loop, task fields, integrations, non-goals) lives in `docs/SPEC.md` — read it before making design decisions. 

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

- `tasker-frontend/` — React + TypeScript + Vite app. **Bundled into the backend** at build time: the Gradle `buildFrontend` task runs `npm run build`, and `processResources` copies `tasker-frontend/dist/` into `src/main/resources/static/`. At runtime everything is served same-origin.
- `Dockerfile` + `deploy/` — the self-hosting setup: a runtime image that wraps the CI-built JAR (no build steps inside), and a Compose file (app + Postgres + optional Caddy), `Caddyfile`, `.env.example`. Guide: `docs/SELF-HOSTING.md`. The `deploy/Caddyfile` is a reference for self-hosters, **not** a mirror of the hosted instance's Nginx config.
- `tools/` — ad-hoc asset-prep scripts (background removal, bottom-gap leveling, WebP conversion). See `tools/README.md` for the "add a new board mascot" workflow.
- `.github/workflows/gradle.yml` — PR verification (on PRs to `main`) and release (on push to `main`, via the `release` job): a `frontend` job (`npm ci` + `lint` + `test` + `build` in `tasker-frontend/`), the backend `build` job (`./gradlew build` — compiles, runs backend tests, bundles the frontend), and a `dependency-submission` job for Dependabot. Keep both the frontend job and the backend job green — neither subsumes the other (Gradle's `buildFrontend` task runs `npm run build` as a side effect, but never `lint` or `test`).
- `.github/workflows/publish-mcp.yml` — publishes `server.json` to the MCP Registry when a push to `main` changes it (`docs/EXTERNAL-API.md`, "Registry").

## Internals reference: read before touching the area

These files describe how each area works today; none of them loads automatically. If one disagrees with the code, trust the code and update the file.

| Before touching | Read |
|---|---|
| Login, sessions, filter chains, account linking, OAuth | `docs/internals/auth.md` |
| `/api/external/v1`, `/mcp`, API tokens, discovery documents | `docs/internals/external-api.md` |
| Calendar invitations, the feed, iCal sources, holidays, `GuardedHttpClient` | `docs/internals/calendar.md` |
| WhatsApp, Telegram, chat capture | `docs/internals/messaging.md` |
| Mail-to-task | `docs/internals/inbound-email.md` |
| Import or export of other apps' files | `docs/internals/task-import.md` |
| CSP, security headers, `Cache-Control` | `docs/internals/http-headers.md` |
| Environment variables, AI models and tiers, usage limits, email senders | `docs/internals/configuration.md` |

## Web environment note

When running via **claude.ai/code** (the web environment), the sandbox does not have the project's JVM 25 toolchain installed, so `./gradlew` fails out of the box; CI results are the fallback for confirming correctness. A full local build does work with some setup, and is worth it for larger changes: download a JDK 25 tarball (`https://api.adoptium.net/v3/binary/latest/25/ga/linux/x64/jdk/hotspot/normal/eclipse`) into the scratchpad and point `JAVA_HOME` at it; retry Gradle if Maven Central answers 429 (resolved artifacts are cached between attempts). For the Testcontainers-based tests and for trying the Docker image, start `dockerd` in the background and set `TESTCONTAINERS_HUB_IMAGE_NAME_PREFIX=mirror.gcr.io/` (Docker Hub rate-limits the sandbox; pull other images as `mirror.gcr.io/library/<image>`).

## Common commands

Backend (run from repo root):
- `./gradlew bootRun` — run the Spring Boot app with `--spring.profiles.active=dev` (set in the Gradle task); uses in-memory H2, so no database setup is needed, and bundles the frontend as a side effect of `processResources`.

Frontend (run from `tasker-frontend/`, only needed for fast iteration with HMR):
- `npm run dev` — Vite dev server on `:5173`. You'll need a reverse proxy or CORS for it to talk to the backend on `:8080`; in most workflows it's simpler to just `./gradlew bootRun` and edit through the bundled build.
- `npm run lint` — ESLint. Zero warnings/errors is the baseline CI gate — fix lint issues rather than disabling rules wholesale (an `eslint-disable` for a specific, justified line is fine; see `WeeklyPlanDrawer.tsx`'s `set-state-in-effect` disable for the convention).

## Auth and endpoints (essentials)

Full model (filter chains, login paths, linking, sessions): `docs/internals/auth.md`.

- Controllers inject `@AuthenticationPrincipal principal: TaskerPrincipal` and use `principal.userId: UUID`. Never hardcode user ids, and never assume `user.telegramId` is non-null or reachable.
- Board content (tasks, categories, tags) lives under `/api/v1/boards/{boardId}/…`, and every board-scoped service method opens with `BoardMembershipService.requireMember(userId, boardId)`. New board-content endpoints must follow this shape.
- Session-chain mutations need CSRF (`XSRF-TOKEN` cookie echoed as `X-XSRF-TOKEN`; the frontend's `api.ts` does it). Unauthenticated `/api/**` is 401, bad CSRF is 403.
- Create sessions only through `SessionAuthenticator.authenticate(…)`; it saves the context, without which no cookie is issued.
- Generate and hash every capability secret with `CapabilityTokens`; never store the plaintext.
- Clear new user-owned tables in `AccountService.deleteUserData`.
- Any new path that creates tasks, boards, categories or tags calls the matching `UsageLimitService.requireRoomFor…` before it writes.
- Google login scopes stay `openid email`; Calendar access must never be added there.

## Constraints

- **External API / MCP**: never add token auth to `/api/v1`, and never point an agent at it (its `PUT` is a full replace). New external endpoints are thin adapters over `External*Operations`; never reimplement access checks there. Plans are written only through `DirectPlanService`.
- **Prompts**: text written by others goes in through `ExternalContent.wrap`, with `ExternalContent.RULE` in the system prompt.
- **Outbound requests**: fetch a user-supplied URL only through `GuardedHttpClient` (calendars: `IcsFetcher`), never `RestClient` or another client. Don't add Apache HttpClient 5 to the classpath: Spring would pick it for every `RestClient`.
- **Calendars**: change `calendar_delivery` only through `CalendarDeliveryService`. Calendar addresses and feed tokens are credentials: never log them, the feed's request URI, or event text.
- **Messaging**: a `channel_link` is not a login method and never goes in `auth_identities`. Never log chat ids, phone numbers, link codes, message text or raw provider message ids (use `MessageLogId.of(id)` / `InboundEvent.logId`). No markup in message bundles; `MessageFormatter` renders it.
- **Inbound email**: `From:` is never identity, never reply to the sender, and a captured email can only create tasks and events. "Can't take it now" must never be a 4xx.
- **Task import**: the uploaded file is never stored or logged.
- **Response headers**: Nginx (separate ops repo) owns CSP, the other security headers and `Cache-Control`. Never add them in Spring, even though local dev has none, and don't copy the Nginx config into this repo.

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

## Data model

- **UUIDs everywhere**: user ids, task ids, category/tag ids. Stored as `UUID` columns with foreign keys to `users(id)`. We are using UUIDv7 whenever possible, for better DB index performance.
- Liquibase runs on startup against H2 (dev/test) and Postgres (prod). `spring.jpa.hibernate.ddl-auto: validate` — Hibernate does **not** manage schema. The master changelog is `src/main/resources/db/changelog/db.changelog-master.xml`; additional changesets live under `src/main/resources/db/changelog/changesets/` and are wired in via `<include>`.
- **The app is deployed against a real Postgres database, so migrations are additive only.** Never edit a previously-applied changeset (including `id="1"`) — add a new changeset with the next integer id instead. Renames, column-type changes, and drops must be done through new changesets that preserve existing data.
- **Large text columns**: use `type="LONGVARCHAR"` in Liquibase and `@Column(columnDefinition = "TEXT")` in the JPA entity. Liquibase maps `LONGVARCHAR` → `TEXT` in Postgres and `VARCHAR` in H2; both satisfy Hibernate's schema validation for a `String` field. Do **not** use `type="TEXT"` in Liquibase — H2 maps that to CLOB, which fails validation. `context_block` (changeset 1) is a legacy exception: it's `VARCHAR(4096)` and has no `columnDefinition`.

## Stack notes that affect how you write code

- **JVM 25** via Gradle toolchain (`build.gradle.kts`). Never change Java version without explicit approval.
- **Kotlin Spring plugins**: `kotlin-spring` (auto-opens Spring-managed classes) and `kotlin-jpa` with `allOpen` for `@Entity`, `@MappedSuperclass`, `@Embeddable`. Don't mark JPA entities `open` manually.
- **Jackson**: uses `tools.jackson.module:jackson-module-kotlin` (Jackson 3.x, `tools.jackson` package), not `com.fasterxml.jackson.*`. Import accordingly.
- **Handlebars**: uses Handlebars.java for AI prompts and email templates. Prompt templates live in `src/main/resources/prompts/`, emails under `src/main/resources/emails`. 
- **LLM**: We use a thin, hand-rolled abstraction over the OpenRouter API (Nescioquid's `openrouter-client`). We are not using frameworks such as Spring AI. `TASKER_AI_PROVIDER=openai-compatible` points it at any OpenAI-compatible server instead (GitHub issue #331): the library drops OpenRouter's request extensions there, and capabilities come from the operator (`TASKER_AI_OPENAI_COMPATIBLE_*`, turned into the library's `declaredCapabilities` in `AiClientConfiguration`) rather than OpenRouter's model metadata. OpenRouter-only settings carry `OPENROUTER` in their name (`TASKER_AI_OPENROUTER_ZERO_DATA_RETENTION`); never promise zero data retention for the compatible provider (`AiProperties.zeroDataRetentionInEffect`).
- **Prompt content written by others**: task titles/descriptions (a shared board's co-members, or a forwarded email that became a task), emails, files, and calendar events go into a prompt through `ExternalContent.wrap` (a block with a random guard per block), and that call's system prompt carries `ExternalContent.RULE`. Do the same for any new prompt input. It's defense in depth, not a boundary (GitHub issue #300).
- **Databases**: H2 in-memory for dev (`application-dev.yaml`) and unit/slice tests. Postgres for prod (`application-prod.yaml`). Integration tests under `@ActiveProfiles("prod")` spin up a real Postgres instance via TestContainers (`AbstractIntegrationTest.Initializer`). Config is split across `application.yaml` (base), `application-dev.yaml`, and `application-prod.yaml`.
- **Compiler flags**: `-Xjsr305=strict` (JSR-305 nullability → errors). Keep nullability annotations honest.

## Frontend specifics

- Routing via `react-router-dom` v7 (`BrowserRouter` in `main.tsx`); the SPA fallback for non-root client routes (e.g. `/terms`, `/privacy`) lives in `controller/SpaForwardController.kt` — add new top-level routes there too.
- SPA conventions (anonymous first-paint budget, self-hosted web fonts, co-located CSS Modules, static content pages, the auth-aware shell, `api.ts`) live in `tasker-frontend/CLAUDE.md`, which loads automatically when working under that directory.

## Configuration (essentials)

Variable reference: `docs/CONFIGURATION.md`. Details that bite: `docs/internals/configuration.md`.

- **`TASKER_DATA_KEK` is required in prod, and losing it permanently loses all encrypted data.**
- Under `prod` only the base URL, DB and KEK are required; every integration is optional and must degrade instead of failing startup. An unresolved `${VAR}` binds as a literal string, so a required variable needs an explicit check.
- The `standalone` profile must keep working with no variables set.
- The SPA has no `VITE_*` configuration and must not gain any: instance values are inlined into `index.html` by `IndexHtmlController`.
- Attachment bytes are never persisted or logged.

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
