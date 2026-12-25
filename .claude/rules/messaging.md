---
paths:
  - "src/main/kotlin/dev/itayp/tasker/channel/**"
  - "src/test/kotlin/dev/itayp/tasker/channel/**"
  - "src/main/resources/messages*.properties"
  - "docs/MESSAGING-CHANNELS.md"
---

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
