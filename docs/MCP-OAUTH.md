# OAuth for MCP clients

Implementation plan for issue #379: Backlog as an OAuth **authorization server**, so that MCP
clients that can't take a pasted token (claude.ai and ChatGPT connectors, and the directories in
#378) can connect on the user's behalf. Bearer API tokens stay as they are; this adds a second
way to obtain a credential for `/mcp`, nothing else.

Status: **phases 1–6 built**, behind `tasker.mcp.oauth.enabled` (off). Phase 0's integration test
found what the library covers; its findings are below, and the test is on the
`claude/mcp-oauth-spike` branch (throwaway, not for merging). Taking MCP Inspector through
the flow moved to phase 7, since it needs phases 1–2. Requirements change quickly
(the research in #378 is from November 2026), so re-check the MCP authorization spec and the
directories' docs before each phase.

## Why now

Bearer tokens cover developer clients (Claude Code, Cursor, MCP Inspector with a pasted token),
and since late 2026 claude.ai too: its custom connectors take a static `Authorization` header on
every plan, Free included ([Claude's connector auth docs](https://claude.com/docs/connectors/building/authentication)).
What a pasted token can't reach:

- **ChatGPT**, which takes OAuth or nothing: no API keys, no custom headers.
- **The directories** (#378), which need OAuth from both vendors.
- **People who won't copy a token around.** OAuth is a sign-in and a consent screen.

So OAuth is mostly a ChatGPT and directory play now, plus a friendlier way in on claude.ai.

The counter-argument stands too: `tasker.mcp.calls` was meant to measure demand first, and it has
no data yet because the MCP server isn't deployed. Deploying #257 with bearer tokens while this
is built keeps that signal coming.

## Decisions

1. **OAuth tokens work on `/mcp` only**, not on `/api/external`. Tokens are bound to the `/mcp`
   resource (RFC 8707) and the bearer filter refuses them elsewhere. Opening the REST API later is
   a small change if a use appears.
2. **Both client-registration methods.** Client ID Metadata Documents (CIMD) are the 2026-07-28
   standard and come first in the metadata, but dynamic registration (RFC 7591, `/register`) ships
   too: the library provides it, MCP Inspector uses it, and CIMD support in clients is still
   patchy. Open registration is rate-limited, and clients left without a grant are deleted.
   (This revises #379's "CIMD first, DCR only if needed".)
3. **Token lifetimes**, following the OAuth security BCP (RFC 9700) and OAuth 2.1 for public clients:
   - Access tokens: **1 hour**, opaque. They are looked up in the database on every request, as API
     tokens are, so revoking a connection takes effect at once; the lifetime only bounds a leaked
     token's use.
   - Refresh tokens: **rotated on every use**. A rotated-out refresh token that comes back revokes
     the whole grant (replay detection; public clients can't keep a secret, so this is the
     safeguard the BCP asks for). A grant expires after **30 days unused**, and in any case
     **365 days** after consent, matching the session's absolute lifetime
     (`tasker.session.max-lifetime`); the user then consents again.
   - Replay detection has a **grace window of 10 seconds**: the token just rotated out is
     accepted again inside it, so a client that refreshes twice in a row isn't disconnected. It
     gets a fresh pair, and the pair the first refresh handed out keeps working, since the client
     may have kept either. (Returning the same pair, as first planned, would need the plaintext,
     and only hashes are stored.) Outside the window, a replay revokes the grant.
   - Two refreshes with the same token that **overlap** (the second arrives while the first is
     still running) both fail, and the grant is revoked. That's the library's single-use registry
     (RFC 6749 says a refresh token is processed once at any time), not something we added. If a
     client turns out to do this, phase 7 will show it.
   - Authorization codes: single use, **5 minutes** (the library default).
4. **Only claimed accounts can connect.** A demo account is reclaimed after inactivity, and its
   connected app would stop working without explanation. The consent page asks the user to claim the
   account first.
5. **The user can narrow the scope on the consent page** (grant `write` when `plan` was asked for).
   The trial run confirmed the library issues the narrower scope.
6. **No contract version bump.** Nothing here changes a tool, so OAuth alone leaves `McpVersion.CONTRACT`.
   Scope step-up (asking for `plan` only when a plan tool is called) is deferred: scope refusals
   are tool results today, so step-up needs an HTTP-level check in `McpEndpointServlet` before the
   SDK runs. The consent-time scope choice covers the need for now.

Scopes map 1:1 onto the API token scopes (`read` ⊂ `write` ⊂ `plan`), and an OAuth token resolves
to the same `TaskerPrincipal` and `EXTERNAL_*` authorities as an API token, so board membership
checks, the per-user rate limit and the per-tool scope checks in `McpToolExecutor` apply unchanged.

## Library or hand-rolled

**Spring's authorization server**, which is now part of Spring Security
(`org.springframework.security:spring-security-oauth2-authorization-server`, 7.2.1 with Boot 4.2.1;
the plain module, not a Boot starter, so nothing is auto-configured). It owns the parts that are
easy to get subtly wrong: the authorization code state machine, PKCE, redirect URI matching,
code replay, and RFC 6749 error responses. What we add is listed under the trial run's findings;
none of it fights the library, and all of it plugs into documented extension points.

Hand-rolling would mean writing that state machine ourselves for roughly 2–3 more days, and the
extra code would be the security-sensitive part.

## Trial run findings (phase 0)

An integration test (`OAuthSpikeTest` on the spike branch) ran the library's server next to the app's filter
chains under the `dev` profile, with an in-memory client and authorization store, and walked
registration, sign-in, consent, code exchange, refresh and refresh replay.

Works as needed out of the box:

- **Our session sign-in carries over.** A browser with a `SESSION` cookie reaches the consent step
  as the signed-in user; the authorization endpoints just need their own filter chain, ordered ahead
  of the session chain.
- **PKCE S256 is enforced** for public clients (no `code_challenge` → `invalid_request`).
- **Loopback redirects on any port** (RFC 8252): a client registered with `http://127.0.0.1/callback`
  was redirected to `http://127.0.0.1:53682/callback`. That is what Claude Code needs.
- **Open dynamic registration** of a public client (`token_endpoint_auth_method: none`) answers
  `201` once the endpoint is permitted anonymously.
- **Narrowed consent**: requesting `read write` and consenting to `read` issues `read`.
- **Refresh rotation**: with `reuseRefreshTokens(false)` each refresh returns a new refresh token,
  and the previous one is refused with `invalid_grant`.
- Authorization server metadata (RFC 8414) at `/.well-known/oauth-authorization-server`.

Needs our code (all included in the estimates below):

| Gap | What we do |
|---|---|
| **No refresh tokens for public clients.** `OAuth2RefreshTokenGenerator` returns none for a public client on the code grant, and the token endpoint rejects a public client's refresh grant (`401 invalid_client`), because public-client authentication only covers a code exchange with `code_verifier`. | Our own token generator (needed anyway, below), plus a client-authentication converter and provider that accept a registered public client on `grant_type=refresh_token`. The trial run's ~40 lines made the full refresh flow work. |
| **Refresh replay isn't detected.** After a rotated-out refresh token is refused, the newer one keeps working. | Our authorization store keeps the hashes of rotated-out refresh tokens per grant, and a hit revokes the grant. |
| **Tokens are stored in plaintext** by `JdbcOAuth2AuthorizationService`. | Our own `OAuth2AuthorizationService` over Liquibase-owned tables, storing `CapabilityTokens` hashes only. Our token generator issues prefixed opaque tokens (like `blf_` for API tokens), so the bearer filter can tell the kinds apart without a second lookup. |
| **No CIMD.** Nothing in the jar resolves a URL `client_id`. | A `RegisteredClientRepository` that resolves URL client ids by fetching the metadata document (see "Client registration"). |
| **Registration refuses `scope`** ("Invalid Client Registration: scope") under open registration, and a registered client gets no scopes, so its authorization fails with `invalid_scope` (and an empty consent counts as a denial). | A registration validator that accepts our scopes, and a converter that grants every registered client `read`/`write`/`plan` as *allowed*; the user's consent decides what's granted. |
| **Enabling registration requires a `JwtDecoder` bean** (it sets up a resource server for initial access tokens), and the app already has two (`telegramJwtDecoder`, `googleJwtDecoder`), so startup fails. | Give that chain its own decoder that rejects everything; open registration needs no initial access token. |
| **Signed-out browsers get `401 Bearer`** on `/oauth2/authorize` (the resource server's entry point), not a sign-in page. | An entry point that sends HTML requests to the SPA's sign-in with the authorization URL as `next`. |
| **No `iss` on the authorization response** (RFC 9207), which 2026-07-28 clients validate. | A custom authorization response handler that adds it, and `authorization_response_iss_parameter_supported: true` in the metadata. |
| **Metadata advertises things we don't do**: `client_credentials` and token exchange, `jwks_uri`, mTLS and DPoP, and not `none` among the token endpoint's auth methods. | A metadata customizer that states only what we support, plus `client_id_metadata_document_supported`. |
| **The consent page is the library's own** (Bootstrap from a CDN, client ids and user UUIDs). | Our SPA consent page via `consentPage(...)` (phase 4, `/connect`). |
| **The `WWW-Authenticate` header points at protected resource metadata that isn't served.** | We serve RFC 9728 metadata for `/mcp` ourselves (phase 2). |
| **`localhost` redirects must match exactly**, port included: the library allows any port only for loopback IP literals (`127.0.0.1`, `[::1]`). Claude Code's metadata document declares `http://localhost/callback` and redirects to an ephemeral port. (The trial run only tried `127.0.0.1`; found reviewing Claude's docs afterwards.) | A request validator that also matches `localhost` on any port (`McpAuthorizationRequestValidator`). |

Not checked in the trial run: Jackson 3 serialization of the authorization state (we store it
ourselves, so the library's JSON mixins don't come into it), and the `resource` parameter beyond
being accepted (we record and enforce it ourselves).

## Design

### Endpoints and filter chains

| Path | Chain | Notes |
|---|---|---|
| `/.well-known/oauth-protected-resource/mcp` | public | RFC 9728, the path form for a resource at `/mcp`; also at the bare `/.well-known/oauth-protected-resource` for older clients. `authorization_servers` has exactly one entry (Claude uses only the first). |
| `/.well-known/oauth-authorization-server` | public | RFC 8414. |
| `/oauth2/authorize` | authorization server, session | Reads the `SESSION` cookie. Signed out → SPA sign-in → back here. Consent → SPA page. |
| `/oauth2/token` | authorization server, stateless | Form-encoded, no CSRF, no session. Claude allows 10 s here and 30 s on refresh. |
| `/oauth2/register` | authorization server, stateless | Open, rate-limited per IP and overall. |
| `/oauth2/revoke` | authorization server, stateless | RFC 7009, so a client can disconnect itself. |
| `/mcp` | external API chain | Unchanged except: `401` carries `WWW-Authenticate: Bearer resource_metadata="…/.well-known/oauth-protected-resource/mcp"`, and the bearer filter also resolves OAuth tokens. |

The authorization server chain goes ahead of the session chain, matching only its own endpoints.
`/register` and friends then stop falling through to the session chain's CSRF 403.

The issuer is `TASKER_APP_BASE_URL`. Self-hosted instances get all of this with no extra
configuration; the `standalone` profile must keep working with none.

### Storage (Liquibase changeset 031)

- `oauth_client`: registered clients, both kinds (`kind` = `DYNAMIC` or `CIMD`), with
  `created_at` and `last_used_at` for cleanup; CIMD ones are a cache of the fetched document with
  `metadata_fetched_at`. Only identity and redirect URIs are stored; the policy (public, code and
  refresh grants, all three scopes allowed, consent every time) is applied in code.
- `oauth_grant`: one row per authorization flow, which becomes a connection once tokens are issued:
  granted scope, resource, the pending authorization request (redirect URI, PKCE challenge) as
  JSON, `created_at`, `last_used_at`, `expires_at` (the newest refresh token's), `revoked_at`.
  Connecting the same client twice makes two rows; Settings can group them by client.
- `oauth_token`: SHA-256 hash, kind (consent state / code / access / refresh), grant id, scope,
  expiry, `invalidated_at`, and for refresh tokens `rotated_at`. Rotated-out refresh tokens stay
  until their grant goes, since they're what detects a replay.

A daily job deletes states, codes and access tokens a day past expiry, and grants (with their
tokens) a week after they were revoked or lapsed, or a day after a flow was started and never
finished.

`AccountService.deleteUserData` clears grants and tokens. The data export leaves them out, as
it does API tokens. Text columns follow the `LONGVARCHAR` rule; the library's own DDL isn't used.

### Client registration

- **CIMD** (`McpRegisteredClientRepository`, `ClientMetadataDocuments`; draft -03): a `client_id`
  that is an `https` URL is fetched, and its document must name the same `client_id` (compared as
  strings, no normalization). The URL must have a path other than `/` and no user info, fragment or
  dot segments. The document must not carry a secret, and must allow `none` at the token endpoint:
  in `token_endpoint_auth_methods_supported` when it lists them (ChatGPT's prefers
  `private_key_jwt` but lists `none`, and is accepted as a public client), otherwise as its
  `token_endpoint_auth_method`, if it names one. It must
  allow the code grant if it lists grants, and its `redirect_uris` follow the same rules as a
  dynamic registration's; they are then matched exactly, as for any client.
  - The fetch is a request to an address whoever starts an authorization picked, so it goes through
    `GuardedHttpClient` (`dev.itayp.tasker.net`), shared with `IcsFetcher`: resolved addresses checked
    in OkHttp's `Dns` hook, public addresses only, no proxy, never `RestClient`, and no Apache
    HttpClient 5 on the classpath. Unlike a calendar, redirects are **not** followed (the draft
    forbids it), only `200` counts, the body is capped at the draft's recommended 5 KB, and the whole
    request at 5 seconds.
  - The `oauth_client` row is a cache, fetched again when it expires: after the response's
    `Cache-Control` `max-age`, clamped between 5 minutes and a day (a day when it says nothing;
    `metadata_expires_at`, changeset 032). A transient failure (timeout, unreachable, `5xx`, `429`)
    keeps an expired copy in use; anything else makes the client unknown, so the authorization
    endpoint doesn't redirect to the client (a browser gets `/connect?error=unknown_client`, see
    below; anything else a `400`), and refreshes get `invalid_client`.
  - **A document not seen before is fetched only for a signed-in user** (`DocumentClientFilter`).
    The library looks a client up before it knows who is asking, so an authorization request that
    names a new document sends a signed-out browser to sign in first, and the token and revocation
    endpoints never fetch a new one (a client with no row has no grant to use there). New documents
    are limited to 10 per client IP per hour and 500 a day overall; over that, the client is unknown.
  - One host is fetched at most 20 times in 10 minutes, so authorization requests can't make the
    server hammer a site. Over that, a client whose copy has run out is unknown until it may be
    fetched again (a stale copy may be stale because its document went away).
- **Dynamic registration** (`McpClientRegistration.kt`): open, public clients only. A request for a
  secret-based auth method gets `none` back rather than an error (RFC 7591 lets the server replace
  values), and a requested `scope` is ignored: every client may ask for all three, and the user
  decides at consent. Redirect URIs: 1 to 10, `https`, `http` on `localhost` or a loopback IP, or a
  private-use scheme (`cursor://…`), never a fragment or a scheme like `javascript:` or `file:`.
  Rate-limited to 10 registrations per client IP per hour and 500 a day overall (`429`), matched on
  the decoded path, as the library's own filter does.
- **Cleanup**: a client with no grant left is deleted a day after it was registered or first
  cached, by the daily job. That covers registrations that never connected and clients whose
  connections all ended; a metadata-document client is fetched again on next use, and a dynamic
  one registers again (clients do that on `invalid_client`).
- The metadata, token, revocation and registration endpoints answer CORS from any origin, without
  credentials, for browser-based clients such as MCP Inspector's web UI. The authorization endpoint
  is navigated to, so it needs none.
- Client names are self-asserted either way, so the consent page shows where the access goes, which
  is the redirect URI's host (`ClientDisplay`). A metadata document on another host is named as
  well, never instead: anyone can put a document on a shared host. A loopback address or an app's
  own scheme (`cursor://…`) shows as "an app on this device", without a host, since nothing vouches
  for which app answers there.

### Consent page (SPA)

`/connect` (`auth/ConnectPage.tsx`, also in `SpaForwardController`) serves both browser steps,
and the errors that can't go back to the app:

- **Sign-in.** A signed-out browser at the authorization endpoint is redirected to
  `/connect?next=<the authorization URL>` (`McpSignInEntryPoint`). The route renders `LoginPage`
  with that `next`, in its `connecting` form: the hero says an app is waiting to be connected
  instead of pitching the product ("No account yet? Signing in creates one." when a sign-in can
  register), and neither the sandbox (an unclaimed account can't connect) nor the "session ended"
  note is shown. It doesn't name the app: the name is self-asserted, and only the consent page shows it
  next to the host it can be judged by. Google and Telegram follow `next` with a server redirect and the email magic
  link with `window.location.replace`, both full page loads that keep the query string. After a
  password or demo sign-in the page re-renders signed in and sends the browser there itself. `next`
  must start with `/oauth2/authorize?`.
- **Consent.** The library redirects to `/connect?client_id&state&scope` (`consentPage`). The page
  asks `GET /api/oauth/consent?state=…` (`McpConsentController`, session chain) for:
  - the client's name;
  - the host the access goes to, plus the metadata document's if it's a different one, or "an app on
    this device" (see "Client registration");
  - the widest requested scope;
  - whether the account is claimed, and whether connected assistants are on.

  The `state` finds an authorization only for the user who started it; anything else is a 404.
- **Errors with no one to tell.** An error the library won't send to the redirect URI (an unknown
  client, a redirect URI the client didn't register, a malformed request) is a bare `400`, which a
  browser would see as the SPA's "page not found" (`SpaErrorController` forwards 4xx pages to it).
  So a browser's `GET` (`Accept: text/html`) is redirected to `/connect?error=unknown_client` or
  `?error=invalid_request` instead (`IssuerAuthorizationResponseHandlers`), never with anything from
  the request. An unknown client is the common case: a client still holding a registration that
  cleanup deleted, which it has to drop and register again (MCP Inspector keeps it in browser storage).
- **What the page offers.** It shows a scope picker up to the requested level, Allow and Don't
  allow. An unclaimed account is asked to save itself first and offered only Don't allow (decision
  4). So is an account with connected assistants turned off, with a link to that setting: no tool would run for
  it (`docs/EXTERNAL-API.md`, "AI access"). `ConnectableAccountsOnly` is the server's backstop for
  both: it turns such a consent into `access_denied`.
- **The answer is a `fetch`, not a form post.** The hosted CSP has `form-action 'self'`, which
  browsers also apply to the redirects after a form submission, so a native post would be stopped
  on its way to the app's redirect URI. With `Accept: application/json` the authorization endpoint
  answers `{"redirect": "…"}` instead of a `302` (`IssuerAuthorizationResponseHandlers`), and the
  page navigates there. Denying posts no scope, which the library turns into `access_denied`.
- **Scopes nest at the request.** `NestedScopeRequestConverter` widens an authorization request to
  every scope up to the widest it named, and to all three when it named none. That is how a client
  asking for `plan` alone can be narrowed to `write`: the library only lets consent grant requested
  scopes.
- **Strings** are in all four launched languages (no en-GB spelling differences), and the CSS uses
  logical properties.

### Settings

"Connected apps" sits above API tokens under Connections, shown only while the flag is on
(`connectedApps` in the public config). `ConnectedApps.kt` serves it on the session chain
(`GET /api/v1/connected-apps`, `DELETE /api/v1/connected-apps/{id}` with CSRF), so no token, OAuth
or API, can list or end connections.

- **One row per connection**: a grant that got as far as its first token. A flow left at consent
  isn't one. The same client connected twice shows twice; that's rare enough not to group.
- **What a row says**: the client's name, the host from the consent page (`ClientDisplay`, shared
  with it) or "app on your device", the widest scope granted, when it connected, and when it was
  last used. "Last used" is the grant's `last_used_at`, written when an access token is issued, so
  it's accurate to the access token's hour; writing it on every MCP call would cost a write per
  request for no real gain.
- **Ended connections** (revoked after a refresh replay, revoked by the client, or lapsed) stay
  listed as "stopped working" until the cleanup job deletes them a week on, so a client that
  stopped working explains itself. They're removed without a confirmation.
- **Disconnect deletes** the grant with every token under it rather than marking it revoked: a
  missing token fails exactly as a revoked one does, and there's nothing left to explain to the
  user who did it. It locks the grant's row, as saving tokens does, and a save for a grant that is
  gone is refused (`invalid_grant`), so a refresh or code exchange under way at that moment can't
  bring the connection back.
- Turning connected assistants off doesn't end connections; they stop working until it's on again.
- Account deletion already clears grants and tokens (phase 1).

## Phases and estimate

Working days of focused work; the total excludes phase 0.

| # | Phase | Days |
|---|---|---|
| 0 | Trial run (done) | — |
| 1 | Storage, token generator, our `OAuth2AuthorizationService`, refresh for public clients, replay detection, `iss`, metadata customizer, the authorization server chain, `localhost` redirects (done) | 2.5–3.5 |
| 2 | Resource side: bearer filter for both token kinds, resource binding, protected resource metadata, `WWW-Authenticate`; tests that an OAuth token is refused on `/api/v1` and `/api/external` (in `McpOAuthIntegrationTest`, which has the flag on) (done) | 1–1.5 |
| 3 | Client registration: CIMD with the shared guarded fetcher, dynamic registration validator, rate limit, cleanup job (done) | 2–2.5 |
| 4 | Consent page, sign-in hand-off, translations (done) | 2–3 |
| 5 | Settings → Connected apps; account deletion (done) | 1–1.5 |
| 6 | Docs (`EXTERNAL-API.md`, `llms.txt`, server card), `DiscoveryIntegrationTest`, an end-to-end flow test; the ops repo's Nginx passes the new paths (done; Nginx needed no change) | 1.5–2 |
| 7 | Interop on a public host: MCP Inspector, Claude Code, a claude.ai custom connector, ChatGPT | 1–2 |
| | **Total** | **11–16** |

Phase 6 notes:

- **The card follows the switch.** With it on, the Server Card's `Authorization` header is optional
  and says clients that sign in don't need it (the card has no field for OAuth; the protected
  resource metadata is where clients look). `server.json` and `/llms.txt` are static and describe
  the hosted instance, so they stay token-only until it turns the switch on (below).
- **End-to-end test.** `McpOAuthIntegrationTest` starts from a bare `401` on `/mcp` and follows only
  the metadata: protected resource metadata, authorization server metadata, registration, a
  signed-out authorization that returns after sign-in, consent narrowed to `write`, the code
  exchange, tools within scope, a refresh, and the connection in Settings.
- **Nginx needs nothing.** `/oauth2/*` and `/connect` fall to the vhost's catch-all proxy, the
  scanner block exempts `/.well-known`, and the CSP's `connect-src 'self'` covers the consent
  page's fetch (checked against itayp-dev on 2026-12-21).

Turning it on for the hosted instance (phase 7, after interop; done on 2026-12-23):

1. `TASKER_MCP_OAUTH_ENABLED=true` in the service's credentials, then deploy.
2. `server.json`: the header's `isRequired` to `false` and its description to the card's
   (`McpServerCardController.TOKEN_OR_SIGN_IN`), with a minor `McpVersion.CONTRACT` bump (a new
   way to connect); `DiscoveryIntegrationTest` then needs the switch on to compare them.
3. `/llms.txt`: say that MCP clients can sign in instead of using a token.
4. `mcp-publisher publish` (`docs/EXTERNAL-API.md`).
5. "What's new": the `{{#MCP_OAUTH}}` entry in `whats-new.md` appears by itself once the switch is on.
   Move it under the date of that release, and drop the token-only wording above it if it reads oddly.

Deferred, tracked in #497: scope step-up (about a day; see decision 6),
confidential clients, token introspection.

Decided in phase 2: `offline_access` is not listed in `scopes_supported`. Claude appends it to the
requested scope only when it's listed, and we issue refresh tokens without it, so listing it would
only add a scope the consent page has to explain. Revisit if a client turns out to need it.

How phase 2 resolves an access token: `OAuthAccessTokenResolver` reads the token and grant rows
directly (not the whole authorization), on `/mcp` only; elsewhere on the external chain a `blo_`
token is refused like an unknown one. The `401` on `/mcp` carries
`WWW-Authenticate: Bearer resource_metadata="…"`, plus `error="invalid_token"` when a token was
sent, so a client refreshes rather than starting over; other paths keep a bare `401`. The challenge
names no `scope`, so clients ask for all three and the user picks at consent. A refresh doesn't cut
off the previous access token: it runs out within the hour.

**Everything sits behind a switch, `tasker.mcp.oauth.enabled`, off by default**, until phases 4
and 5 land. Serving any of it early isn't dark: a client that gets a `401` and finds no protected
resource metadata falls back to the origin's `/.well-known/oauth-authorization-server` (that's why
MCP Inspector tries `/register` today), so phase 1's metadata alone would start flows that have no
consent page yet. With the switch off, the authorization server chain, both metadata endpoints and
the `resource_metadata` header don't exist, and phases 1–3 can merge as they're ready.
