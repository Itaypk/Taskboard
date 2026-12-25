---
paths:
  - "src/main/kotlin/dev/itayp/tasker/**/*Inbound*"
  - "src/test/kotlin/dev/itayp/tasker/**/*Inbound*"
  - "docs/INBOUND-EMAIL.md"
---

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
