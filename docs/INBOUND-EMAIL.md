# Inbound email

Users can send or forward an email to a personal address, and it becomes a task (GitHub issue
#288; the design exploration is "Channel 2" in `docs/QUICKADD-CHANNELS.md`). The flow is
**fire-and-forget**: the task is created right away and the user gets a confirmation; corrections
happen in the web UI. No clarifying questions, no thread correlation, no reply parsing.

## Addresses

`tasks.<token>@<TASKER_INBOUND_MAIL_DOMAIN>`, created, shown, changed and turned off in Settings →
Integrations (`InboundMailAddressService`, `/api/v1/inbound-mail-address`, session chain + CSRF).

- **The token is the authentication.** 10 base32 characters (~50 bits): short enough to type,
  far too many to guess at SMTP speed. `From:` is never trusted for identity: anyone can write any
  `From:`.
- The `tasks.` prefix is cosmetic (recognizable in a contact list). Lookup uses the token only and
  accepts any prefix the MTA lets through, so changing the prefix later breaks nothing.
- At most one address per user (`inbound_mail_address`, keyed by user id). Changing the address
  replaces the token; the old address stops working at once. Turning it off deletes the row.
- Stored twice: as an HMAC under a KEK-derived key (`InboundMailTokenHasher`, the lookup key;
  plain SHA-256 of 50 bits could be brute-forced from a dump) and encrypted under the user's DEK
  (so Settings can show the address again, and the HMACs can be recomputed if the KEK rotates).

## Receiving

The app does not speak SMTP. An MTA in front of it (on the hosted instance: Postfix + rspamd,
`roles/mail` in the ops repo, design in its `docs/EMAIL_PLAN.md`) accepts mail for the domain and
delivers each message, one envelope recipient at a time, to:

```
POST /internal/inbound-mail
Content-Type: message/rfc822
X-Inbound-Mail-Token: <TASKER_INBOUND_MAIL_DELIVERY_TOKEN>
X-Envelope-From: <sender>
X-Envelope-To: <recipient>

<the raw message>
```

The path has its own stateless security chain (no session, no CSRF); the token is compared in
constant time in `InboundMailController`. **It must not be reachable from outside**: the hosted
Nginx answers `/internal/` with 404, and a self-hosted reverse proxy should do the same.

The MTA reads the status code: **2xx and 4xx end the delivery, anything else makes it retry**
(Postfix keeps the message queued for days). So:

| Status | When | MTA |
|---|---|---|
| 202 | queued, or deliberately dropped (duplicate, postmaster, bounce, auto-reply, rate limit) | done |
| 404 | not a live address (never existed, changed, turned off) | done, dropped |
| 400 | unparseable message | done, dropped |
| 401 | wrong delivery token: a configuration error | retry (the delivery script treats 401/403 as temporary) |
| 503 | the feature is off on this instance | retry |

Nothing is ever bounced: the MTA doesn't send mail, and a bounce to a forged sender is
backscatter.

`InboundMailReceiver` then, cheaply and without any model call:

1. `postmaster@` (which RFC 5321 requires us to accept) is logged for the operator and dropped.
2. Resolves the recipient to a user, or drops it.
3. Drops bounces (empty envelope sender) and `Auto-Submitted:` mail (auto-replies, robots), so
   two auto-responders can never loop through us.
4. Parses the MIME (`InboundMailParser`, jakarta.mail + jsoup): subject, `From:`, plain-text body
   (an HTML-only body is converted; a message forwarded *as an attachment* is unwrapped into the
   body), and the attachments (see [Attachments](#attachments)).
5. Drops a duplicate: the dedup key is SHA-256 of user id + `Message-ID` (or of the raw message).
6. Applies the per-user rate limit (`tasker.rate-limit.inbound-mail`, 30/hour): a leaked address
   or a mail loop must not run up the AI bill.
7. Works out **verified**: our own MTA's `Authentication-Results` (authserv-id
   `TASKER_INBOUND_MAIL_AUTHSERV_ID`, default the domain; rspamd strips any other) says
   `dmarc=pass` for the `From:` domain, *and* `From:` is the account's own verified email. A manual
   forward is verified; an auto-forwarding rule (it keeps the original `From:`) and anyone else
   who has the address are not.
8. Stores the parsed message, encrypted under the user's DEK, in the `inbound_mail` queue and
   answers 202. The readable attachments go, encrypted the same way, in a column of their own
   (`attachments`, changeset 019), so the payload stays small.

## Capture

`InboundMailProcessor` polls the queue every 15 seconds:

- With AI available, `TaskSuggestionAgent.quickAddDraftFromEmail` drafts (always a draft, never a
  question). The prompt says the email may be a stranger's text: material to capture from, never
  instructions. `QuickAddFlow.saveWithoutConfirmation` validates and saves the draft to the
  default board, through the same path as a confirmed Telegram capture. Events send calendar
  invitations as usual.
- Without AI (off for the user, no tier, budget spent), or when the model keeps failing, the
  email is saved **verbatim**: subject as the title, sender and text as the description. Losing a
  forwarded email is worse than an unpolished task.
- A failed attempt is retried after 1 minute, 10 minutes and an hour; then the row is FAILED and
  the user is told nothing was created.
- The payload and the attachments are cleared as soon as the row is done (DONE or FAILED); the
  row itself stays a week as a dedup key.

## Attachments

Images and PDFs are read by the model together with the email's text (GitHub issue #310), on the
media path of `docs/MULTIMODAL-CAPTURE.md`: `TaskSuggestionAgent.quickAddDraftFromEmail`
attaches them, in one call to the vision model (`TASKER_AI_VISION_MODEL`, or the task-assistant
model). `InputModalitySupport` gates them on that model advertising `image` input, and `file` input
for a PDF, failing closed. A PDF is only ever read natively: OpenRouter's PDF parsers run outside
zero data retention (GitHub issue #362).

Text files and calendar invitations (GitHub issue #316) take another path: `TextAttachments`
decodes them at parse time into `AttachmentKind.TEXT`, and the prompt carries their text, like
the email itself, in a guarded `ExternalContent` block (GitHub issue #300). That needs no modality, so they are read by any model, whenever
the model drafts.

- **What counts** (`InboundMailParser`): JPEG, PNG, WebP and GIF images; PDFs (also when sent
  as `application/octet-stream` with a `.pdf` name); plain text (`text/plain`, or a generic binary
  named `.txt`); calendar invitations (`text/calendar`, `application/ics`, or anything named
  `.ics`, including the `text/calendar` alternative Outlook and Google put next to the body).
  Anywhere in the MIME tree, including inside a message forwarded as an attachment. Everything
  else (audio, office documents, HEIC) is noted by name as not read. Office documents are left out
  on purpose until someone asks: they would need text extraction of their own.
- **Invitations stay raw iCalendar**, unfolded, minus `ATTACH` and `X-ALT-DESC` (bulk without
  information); models read the format well enough that a parser isn't worth it. Google sends the
  same invitation inline and as `invite.ics`, so a text attachment repeating one already kept is
  dropped. The prompt says the invited event is most likely on the user's calendar already:
  capture what the user has to do about it, using its date for the deadline, and only draft an
  event when asked.
- **Text cap**: 10,000 characters per file, with a cut-off marker.
- **Caps**: 5 MB per file (as for Telegram media) and 4 files per email; the rest is noted as not
  read. No separate total: the MTA's 25 MB message limit, base64 included, bounds it.
- **Decoration** is dropped silently: an image under 15 KB is a signature logo or a tracking
  pixel far more often than a photo. The disposition can't tell them apart (Apple Mail sends a
  photo pasted into the body as an inline `cid:` image, the same way a signature carries its
  logo), so size is the heuristic. It isn't counted or mentioned anywhere.
- **Falling back**: when the model can't read an image or a PDF, when AI is unavailable, and on
  the last attempt (in case the attachments are what keeps failing), capture runs without it.
  Text attachments are only dropped with AI itself. A verbatim task reads none.
- **At rest**: the bytes are in the database only between receipt and capture, normally one poll
  (15 s), at most the retry window (about 71 minutes). A database dump taken in that window holds
  them, encrypted under the user's DEK. They are never logged; log lines carry counts only.
- Text in an attachment is as untrusted as the email's: the email prompt block covers both.

Verified and unverified mail are captured alike in v1: the token is the authentication, and a
quick-add capture can only create tasks and events. The verified flag only changes the
confirmation, which warns about unverified mail and suggests changing the address if it looks
unfamiliar.

## Confirmation

`InboundMailConfirmation`, localized: over Telegram when the bot can reach the user, otherwise by
email (the scheduling sender) to the account's own verified address, otherwise none. **Never to
the sender or `From:`.** It lists what was created, and says when the email wasn't verified, which
attachments were left out (by name, with the caps), and which readable ones the capture went
without (by name).

The email confirmation threads under the original: `In-Reply-To` / `References` carry its
`Message-ID` (only a plain `<…>` token is used: it is the sender's text). For verified mail the
subject is also `Re: <its subject>`, because Gmail only threads a reply whose subject matches;
unverified mail keeps the app's own subject, so a stranger's subject line never headlines our
mail. The forward itself sits in the user's Sent folder, so the confirmation lands next to it.

## Not yet

- A board per address, or naming a board: everything goes to the default board. Telegram and the
  other quick-add channels let the user name a board for an item, but a forwarded email is someone
  else's text, so a board name in it says nothing about where the user wants the task (#462).
- Validating tokens at SMTP time (an MTA lookup into this database) instead of by shape only.

## Metrics

- `tasker.inbound_mail.received{outcome}`: one per delivery (`queued`, `duplicate`,
  `unknown_recipient`, `postmaster`, `bounce`, `auto_submitted`, `rate_limited`, `malformed`).
- `tasker.inbound_mail.processed{result}`: `drafted`, `verbatim`, `failed`.
- `tasker.inbound_mail.attachments{kind,result}`: per attachment of a captured email. `read` and
  `not_read` (by `kind`: `image`, `document`, `text`) for the readable ones; `skipped` (`kind=other`) for
  the ones the parser left out. `not_read` climbing means the configured model can't do what users
  are sending.
