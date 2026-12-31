# External API

`/api/external/v1` is a token-authenticated task and weekly-plan API for anything outside the web app —
scripts, automations, and AI assistants. It sits alongside the SPA's session-authenticated
`/api/v1` rather than replacing it.

Public entry points:

- `/external-api/openapi.yaml` — the contract (OpenAPI 3.1, hand-authored).
- `/external-api/SKILL.md` — a Claude skill teaching an agent to use it.

Both are static resources, deliberately served from `/external-api/` and not `/api/...`:
`authorize("/api/**", authenticated)` would otherwise put the docs behind auth.

## Why a separate surface

Two reasons, in order of importance.

**1. The SPA's task API is unsafe for an unattended caller.** `CreateBacklogTaskRequest` and
`UpdateBacklogTaskRequest` are field-identical, and `PUT /api/v1/boards/{b}/tasks/{id}` is a
full replace whose omitted fields fall back to defaults. An agent that PUTs
`{"title": "...", "status": "done"}` to mark a task done silently destroys its description,
tags, deadline and priority. That is fine for a form that always submits every field, and a
trap for anything else. The external API offers a genuine `PATCH`, plus the endpoints the SPA
never needed: get-by-id, complete, archive, and free-text search.

**2. Blast radius.** A token scoped to `/api/external/**` cannot reach account deletion,
settings, the in-app planning conversation, board administration, or token minting. Adding bearer auth to
`/api/v1` would have handed every token the full account.

## Token model

`api_token` (changeset 012). Only the SHA-256 hex digest of the secret is stored; the plaintext
is shown once at creation and is unrecoverable. Secrets are 32 bytes from `SecureRandom`,
base64url-encoded, prefixed `blf_`.

Unsalted SHA-256 is the right choice here, unlike for a password: the input is 256 bits of
uniform entropy, so there is no dictionary to run, and a fast digest is what makes an indexed
single-row lookup viable on the authentication hot path.

Scope is `read`, `write` or `plan`, each including the one before, enforced as Spring authorities
(`EXTERNAL_READ` / `EXTERNAL_WRITE` / `EXTERNAL_PLAN`) on the filter chain rather than in controller
code. `plan` is separate from `write` because a plan change reaches outside the app: it sends or
cancels calendar invitations. A token whose scope falls short gets a 403 whose `detail` names the
scope it needs (`ExternalScopeDeniedHandler`). The scope column is a plain string, so the third
scope needed no migration. `last_used_at` is written at most once a
minute per token, guarded by an in-process map, so reads don't become writes.

Tokens can expire. Settings offers 30 days, 90 days (the default), a year, or no expiration;
the API takes `expiresInDays` (1–365, omitted means never). "No expiration" stays available on
purpose: an unattended automation that silently dies after 90 days is its own failure mode, and
the user is the one who knows which they are building. An expired token answers the same
uniform 401 as a revoked or unknown one — the skill tells an agent that a 401 means "ask the user
for a new token" — and stays listed in Settings, marked expired, so the user can see why an
automation stopped.

Tokens are capped at 5 live per user; expired tokens don't count. Minting lives at `POST /api/v1/api-tokens` — on the
**session** chain — so a leaked token can never mint a successor or widen its own scope.

## Auth wiring

`SecurityConfiguration.externalApiFilterChain` (`@Order(2)`) matches `/api/external/**`. It is
modelled on `prometheusFilterChain`, the other stateless chain: `SessionCreationPolicy.STATELESS`,
CSRF disabled, `HttpStatusEntryPoint(401)`.

Two isolation properties, both pinned by `ExternalApiSecurityIntegrationTest`:

- **A session cookie cannot authenticate here.** `STATELESS` makes the chain's context repository
  a `RequestAttributeSecurityContextRepository`, which never consults the HTTP session.
- **A token cannot authenticate `/api/v1/**`.** `ApiTokenAuthenticationFilter` is registered on
  this chain only.

`ApiTokenAuthenticationFilter` installs the **same `TaskerPrincipal`** the session flows use.
That is the load-bearing design decision: below the security layer a token request is
indistinguishable from a session one, so every `BoardMembershipService.requireMember` check and
the per-user rate limiter keep working with no change. Only the granted authorities differ.

## Adding an endpoint

Each endpoint is two layers in `dev.itayp.tasker.external`:

- **Operations** (`ExternalTaskOperations`, `ExternalBoardOperations`, `ExternalPlanOperations`):
  argument validation and DTO shaping, refusing with `ExternalApiProblem` (a status plus a `detail`).
  They are shared by every external surface, so a rule or a message lives in one place. All
  authorization and business rules stay in the existing services, each of which opens with
  `requireMember`. Do not reimplement access checks here.
- **Controllers**: HTTP only. They map parameters onto an operation and add what only HTTP has
  (status codes, `ETag` / `If-Match`). `ExternalApiExceptionHandler` turns `ExternalApiProblem`
  into RFC 7807.

A new endpoint adds its operation first, then the controller method.

Error responses are RFC 7807. Write `detail` for a model to read: name what was wrong and what
the allowed values are, so an agent can self-correct without a human.

## Weekly plans (issue #377)

`GET|PUT /plans/week/{week}` and `POST /events/{id}/cancel` (`ExternalPlanController`). The caller
does its own planning; there is no conversation and no draft. A `PUT` is the finished plan for the
week and replaces it.

- **One write path.** `DirectPlanService` validates and hands the plan to `PlanFinalizationService`:
  `complete` for a week's first plan (in a fresh session, `openSessionForDirectPlan`, never an
  ACTIVE one an in-app conversation owns), `revisePlan` after. So the slot diff, invitations or the
  feed, slot reminders and reschedule counts behave as they do for the built-in planner.
- **The caller's data is checked, not trusted.** Every task must resolve through the
  membership-scoped `findTasksAcrossBoards`. Titles come from the stored plan or the task, never
  from the request (the invitations print them). Slots must start inside the week in the user's
  zone. Done or archived tasks may stay as they were but not be added or moved. Past weeks are
  refused, so we never email invitations for them.
- **Stored slot strings are reused for the same instant**, because `PlanSlotDiffer` keys on the
  start string: an agent echoing `09:00+02:00` for a stored `07:00Z` must not cancel and re-invite.
- **Assistant-hidden tasks.** Reads hide them unless `includeHidden=true` (and say how many were
  left out). A submit keeps already-planned hidden tasks it doesn't list: the caller never saw
  them, and dropping them would cancel their invitations.
- **409 while an in-app conversation can still finalize the same week**
  (`WeeklyPlanningOrchestrator.hasLiveConversation`), or it would later overwrite the external plan.
- Not built: optimistic concurrency (`If-Match`) on a plan, and creating one-off events.

## Conditional task updates (issue #450)

Every task has a `version` (a Hibernate `@Version` column), which is in the task body and, on
single-task responses, the `ETag` (`"7"`). `PATCH` takes an optional `If-Match` with that value:
a mismatch is a **412** and saves nothing, so an agent that edits from what it read (a description,
a checklist) can't overwrite a change it never saw. It stays optional so existing scripts keep
working. Without it the merge is still pinned to the version the controller read, so a change that
lands between that read and the write is a retryable **409**, never a silent overwrite of the
merged-in fields. `If-Match: *` is accepted and means the same as no header.

The SPA uses the same `version`, sent in the `PUT` body rather than a header, and gets a 409
`TASK_EDIT_CONFLICT` on a mismatch (`tasker-frontend/src/taskConflict.ts`).

## Discoverability

The contract and the skill are served from `/external-api/` (that prefix, not `/api/...`, so the
`/api/**` authenticated rule doesn't hide them). Four places advertise them; if any endpoint,
filename or base URL changes, all four move together:

| Where | What it says | Source |
|---|---|---|
| `/.well-known/api-catalog` | RFC 9727 linkset: the API, plus RFC 8631 `service-desc` (openapi.yaml) and `service-doc` (SKILL.md) links | `controller/ApiCatalogController.kt` |
| `/llms.txt` | The llmstxt.org index — what this site is and where the API docs are | `static/llms.txt` |
| `/sitemap.xml` | Both files as crawlable URLs | `static/sitemap.xml` |
| `index.html` `<head>` | `service-desc` / `service-doc` link relations | `tasker-frontend/index.html` |

The catalogue is **generated**, unlike every other discovery file in the repo, because RFC 9727
requires `application/linkset+json` (an extensionless static file would be served as
`application/octet-stream`) and absolute URLs (a hardcoded `backlog.fyi` would be wrong in dev).
Both come out of `AppProperties.baseUrl`. A side benefit is that no dotted `.well-known/`
directory has to exist on disk.

`DiscoveryIntegrationTest` pins all of it, asserting response **bodies** rather than status codes:
`SpaErrorController` forwards unmatched paths to `index.html`, so a broken path would otherwise
answer with a page instead of an error.

Not added: `/.well-known/ai-plugin.json`. That was the ChatGPT plugin manifest, and plugins were
sunset in 2024.

## Deliberate omissions

- **No hard delete.** `POST /{id}/archive` is the reversible equivalent.
- **`hiddenFromAssistant` is respected by default** on every read (task list, task by id, plans).
  That flag is the user's explicit "not for the AI" marker; `?includeHidden=true` opts back in.
  Writes by id still reach a hidden task: the caller can only hold its id after opting in.
- **No OpenAPI generation.** springdoc pulls swagger-core (Jackson 2) into a Jackson 3
  application, and its Spring Boot 4 line is new. The spec is hand-authored instead. Revisit if
  the surface outgrows ~20 endpoints.

## MCP server (issue #257)

`POST /mcp` serves the same operations as Model Context Protocol tools, for assistants that can't
load the skill and for MCP registries. It is a third surface over the `External*Operations`
classes, so rules and error wording stay shared.

- **Same chain, same tokens.** `externalApiFilterChain` matches `/mcp` too, so the token filter,
  the `TaskerPrincipal`, statelessness and the session-cookie isolation all carry over
  (`McpEndpointIntegrationTest`). The chain only asks for a valid token there, because one URL
  serves every tool: each tool's scope is checked in `McpToolExecutor`, and `tools/list` shows a
  token only the tools its scope allows. `get_week_plan` needs only `read`, as the consent page says;
  the tools that reach the calendar need `plan`. (REST asks for `plan` on every plan endpoint.)
- **Two protocol generations.** The MCP Java SDK (plain `mcp-core`, not Spring AI) has a modern
  server for the stateless 2026-07-28 revision, which refuses `initialize`, and a classic stateless
  server for 2025-11-25 and earlier. Both are built from one tool list (`BacklogMcpTools`), and
  `McpEndpointServlet` routes on the `Mcp-Method` header, which only 2026-07-28 clients send.
- **Identity travels in the transport context.** `McpCallerExtractor` captures the caller on the
  request thread; handlers never read `SecurityContextHolder`.
- **AI access** has its own setting for assistants connected here
  (`user_settings.external_ai_enabled`, `AiAccessService`), separate from the built-in AI's. While the user has it off, every tool answers
  that it's off. A board whose owners turned connected assistants off (`board.external_ai_enabled`) is left out of every read
  (`ReadableBoards`, set per call by `McpToolExecutor`): it isn't listed, its tasks can't be read,
  changed or named in a plan, and its planned tasks are only counted (`plan.restrictedTasksOmitted`)
  and survive a submit. Adding a task to it still works, as with the built-in assistant, since that
  shows nothing; the answer leaves out the board's and category's names. The REST API is not
  covered: it serves the user's own scripts, and nothing there says a model is reading. The AI tier
  doesn't matter here, since the assistant brings its own model. Hidden tasks are a separate, softer
  signal: `includeHidden` stays available on both surfaces.
- **Errors are tool results** (`isError: true`) carrying the same `detail` as the REST API, so the
  model reads them. A stale `expectedVersion` (the MCP form of `If-Match`) says to retry with the
  current version.
- **One rate limit.** The servlet is outside the DispatcherServlet, so it charges the external API
  limiter itself; REST and MCP share the per-user budget.
- **Hints.** Every tool sets `title` and explicit `readOnlyHint` / `destructiveHint` /
  `openWorldHint`. Any write that modifies data is destructive (only `create_task` isn't), and the
  plan tools are open-world because they email calendar invitations. The directories check these (#378).
- `tasker.mcp.calls{tool, outcome, client}` counts calls; `client` is bucketed to a short list
  (`McpClients`). It is the traction signal for the OAuth server (#379).
- JSON responses only, no SSE streams, so the proxy needs nothing special. A request with a browser
  `Origin` is refused (the SDK's DNS-rebinding guard); there is no CORS here, as on the REST API.
- **Discovery.** `GET /mcp/server-card` is the MCP Server Card (SEP-2127, at the extension's
  recommended path; `McpServerCardController`): generated from the base URL, public, CORS-open as
  the extension asks, with an `ETag`. The api-catalog lists `/mcp` with the card as its
  `service-desc`, and `/llms.txt` names both. Settings shows copy-paste client configs (Claude Code,
  and the `mcpServers` JSON most other clients read) next to a freshly minted token. The extension
  also asks for `Cache-Control: public, max-age=3600` on the card; like all caching here that is
  Nginx's to set (itayp-dev). The card and `serverInfo` carry the web app's icons (`McpIcon`).
- **Registry.** `server.json` at the repository root is the official MCP Registry entry,
  `fyi.backlog/backlog`, proven by a DNS TXT record on `backlog.fyi` (the apex, not a selector).
  `DiscoveryIntegrationTest` keeps it equal to the hosted instance's card, so bump `version` in
  both (`McpVersion.CONTRACT`) per "Versioning" below. Merging a change to `server.json` into `main`
  publishes it (`.github/workflows/publish-mcp.yml`). That is before the change is deployed, so
  deploy soon after. The run fails if the version is already published. The workflow reads the key,
  as hex, from the `MCP_PRIVATE_KEY` repository secret, and can be run by hand to retry.

  Setting up the key, and publishing by hand if the workflow can't:

  ```bash
  # Once: make the key, and print the value of the TXT record to add on backlog.fyi.
  openssl genpkey -algorithm Ed25519 -out key.pem
  echo "v=MCPv1; k=ed25519; p=$(openssl pkey -in key.pem -pubout -outform DER | tail -c 32 | base64)"

  # Once: store the private key, as hex, for the workflow.
  <print key.pem> | openssl pkey -noout -text | grep -A3 'priv:' | tail -n +2 | tr -d ' :\n' \
    | gh secret set MCP_PRIVATE_KEY

  # By hand, from the repository root (where server.json is):
  mcp-publisher login dns --domain backlog.fyi \
    --private-key "$(<print key.pem> | openssl pkey -noout -text | grep -A3 'priv:' | tail -n +2 | tr -d ' :\n')"
  mcp-publisher publish
  ```

  Keep the key out of this repository, in a secret store, and replace `<print key.pem>` with the
  command that prints it from there, so it never has to sit on disk in plaintext.

  The registry only lists the server; it doesn't check the URL. Claude's
  connector directory is separate: the hosted instance is listed there as a Community connector since
  2026-12-28 (managed at claude.ai/directory/manage). ChatGPT's is on hold (#378).
- **Versioning.** Two versions, on purpose. Releases move fast and say what code runs; the MCP
  version is semver over the contract clients see and moves slowly, so the registry entry isn't
  republished on every deploy. `McpVersion.CONTRACT` is what the card, `server.json` and the
  registry carry; `serverInfo.version` is `<contract>+<commit>` (semver build metadata, ignored when
  versions are compared), so a client report names both. The protocol version (2025-11-25,
  2026-07-28) is a third, negotiated per request. Bump the contract with the change, judged by what
  an existing client, or a model that learned the tools earlier, would notice:
  - **major**: a tool or argument removed or renamed, an argument newly required, fewer accepted
    values, a result field removed, or a tool whose effect changes (e.g. starts sending
    invitations);
  - **minor**: a new tool, a new optional argument or accepted value, a new result field;
  - **patch**: descriptions, titles, icons, hints and error wording.

  Nothing enforces the bump: a PR that changes `BacklogMcpTools` says which of these it is. Merging
  a `server.json` change publishes that version, so the next contract change needs another bump even
  if nothing was deployed in between.
- **Signing in instead of a token** (#379, `docs/MCP-OAUTH.md`, behind `tasker.mcp.oauth.enabled`).
  Backlog is then also an OAuth authorization server for `/mcp`. A client that supports MCP
  authorization needs only the MCP URL: the `401` names the protected resource metadata
  (`/.well-known/oauth-protected-resource/mcp`), which names the authorization server, whose
  metadata names the rest. The client registers itself (open dynamic registration, or a Client ID
  Metadata Document as its `client_id`), the user signs in and picks a scope on `/connect`, and the
  client gets a `blo_` access token (an hour) and a rotating refresh token. Those work on `/mcp`
  only, never on `/api/external/**`, and map to the same scopes and principal as an API token, so
  nothing below the filter changes. Users see and disconnect them in Settings → Connected apps.
  `McpOAuthIntegrationTest` walks the whole flow from the `401`, following only the metadata.
  With the switch on, the Server Card marks the `Authorization` header optional; `server.json` and
  `/llms.txt` describe the hosted instance and change only when it turns the switch on.
- **Output schemas.** Every tool declares an `outputSchema`, taken from the OpenAPI contract's
  components (`McpOutputSchemas`), since the tools return the REST API's own DTOs. So a new result
  field goes into `openapi.yaml`, or `McpEndpointIntegrationTest` fails: it checks each tool's
  result against its schema with `additionalProperties: false` added everywhere. That matters
  beyond docs: the SDK validates results against the schema and turns a mismatch into a tool error.
