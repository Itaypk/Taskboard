# Account merging and multiple logins

Status: **proposed, not built** (GitHub issue #252). Only the measurement below exists.
Linking a login method that belongs to another account is still refused
(`AccountLinkService`, `EmailVerificationService`).

## Measuring first

`tasker.auth.account.conflict{provider, account}` (`AccountConflictMetrics`) counts every time a
signed-in user tries to attach a Telegram account, a Google account or an email address that
already belongs to a *different* account, which is the moment they find out they have two.
`account` is `claimed` (Settings → Connected accounts) or `unclaimed` (a sandbox trying to save
itself into a login its owner already uses). Each refusal also logs both account ids at INFO.
Decide on the work below from this metric, not from guesses.

## Where duplicate accounts come from

- **Same Gmail address, magic link and then "Sign in with Google".** Already handled: Google
  login attaches to the account holding the same verified, trusted email (`UserAuthService.loginByGoogle`).
- **A sandbox ("Start now") opened by someone who already has an account.** The save dialog uses
  the link flow, so every method answers "already linked to a different account", and the
  sandbox's work is eventually reclaimed by `UnclaimedAccountCleanupService`. Probably the most
  common case, and it comes from the funnel.
- **Telegram first, then Google or email on another device.** Telegram carries no email, so
  nothing can match the two.
- **Google with an untrusted email vs. a magic-link account.** Refused at login (`emailConflict`),
  so no duplicate is created.

## Multiple emails per account (preferred next step)

Letting an account hold several addresses, any of which signs in, prevents the main source of
duplicates, where a merge would only clean them up. `auth_identities` already allows many `email`
rows per user. What stands in the way is that `users.email` / `users.email_hash` are
single-valued and read as "the account's email":

- A `user_email` table (address encrypted under the user DEK, unique hash, `verified_at`,
  `is_primary`), backfilled from `users`. `users.email` stays as a mirror of the **primary**
  address: the one that receives invitations, the digest and confirmations.
- Verification writes the pending address to `user_email` instead of overwriting `users.email`
  as unverified.
- Lookups that use `users.email_hash` as identity move to "any verified address": email login,
  Google's match by email, the board-invitation membership check, the account-import conflict
  check, the closed-registration check, and the uniqueness check on verification.
- `DELETE /api/auth/identities/{provider}` assumes one identity per provider; it becomes keyed by
  identity, and removing the primary address promotes another. With that, more than one Google
  account per user costs little too.
- Settings → Connected accounts lists the addresses, with add (verify), remove and make primary.
  Account deletion, export and the identity tests follow.

## Merge (only if the metric asks for it)

Linking an identity whose account *has content* is still a merge, however it's started. If it's
built:

- **One direction.** An unclaimed account is always absorbed into the claimed one. Between two
  claimed accounts, the one the user is signed in to survives.
- **Proof** is completing a login method of the other account (the OAuth round-trip or a magic
  link that produced the conflict). The callback only stashes a short-lived pending merge in
  the session. The merge itself runs after a summary screen and an explicit confirmation,
  like the import's dry run.
- **Boards move whole** by re-pointing `board_membership`. Board content is under the board's
  DEK, so nothing is re-encrypted. A shared board both accounts belong to keeps one membership
  with the stronger role. Assignee, change-event actor, board-activity and invitation columns are
  re-pointed.
- **The surviving account's settings win.** Duplicate providers on the absorbed side are dropped
  and named in the summary (`users.telegram_id` and `users.email_hash` are single-valued). Data
  under the absorbed account's DEK (calendar sources, messaging link, inbound address) is
  re-encrypted and moved where the survivor has room, or dropped. Plans and conversations are
  dropped after cancelling future invitations. API tokens and sessions are revoked. The better
  AI tier is kept and usage events move with it. Usage limits (#431) are checked on the combined
  result before anything is written.
- **A sandbox** moves only the tasks its user made into the survivor's default board. Seeded demo
  tasks would need a flag first, since `tutorial` covers only the tutorial set.
- **Implementation:** re-point what moves, then reuse `AccountService.deleteAccount` for the rest
  of the absorbed account. A test that checks every foreign key to `users(id)` against an explicit
  list would keep the delete and merge inventories from drifting.
