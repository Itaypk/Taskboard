Last updated: December 31, 2026

## TL;DR

* Your data is used only to run the service
* Your private data is encrypted at rest
* Your data is not sold
* You can export or delete your data anytime
* Third-party services are involved (Telegram, WhatsApp, AI providers, etc.)
* If you connect your own AI assistant (such as Claude or ChatGPT), it gets the data it asks for, under its provider's terms
* Some logs/backups may be kept for up to 30 days

---

## 1. Overview

This Privacy Policy explains how {{APP_NAME}} collects, uses, and handles your data.

This is a small, non-commercial project. The goal is to collect as little data as possible and use it only to provide the service.

## 2. Data Collected

The service may collect and store:

* Account information (e.g., email, identifiers)
* Tasks, notes, and preferences
* Calendar data (if you connect a calendar). If you let the planner see your calendar, its secret address is stored encrypted; its events are read when a planning conversation starts and are not stored. The countries you pick for public holidays are stored as plain country codes
* Messages sent via Telegram, WhatsApp or email integrations
* For a connected WhatsApp account: its phone number (encrypted) and WhatsApp's account identifier (encrypted)
* For an app or assistant you connect: its name, the access level you chose, and when it was connected and last used
* Basic technical data (e.g., logs, usage, error reports)

## 3. How Data Is Used

Your data is used only to:

* Provide and operate the service
* Enable AI features
* Sync with connected services (Telegram, WhatsApp, email, calendar)
* Monitor and maintain system health
* Prevent abuse

## 4. Data Ownership and Control

You retain full ownership of your data.

You can:

* Request a full export of your data
* Delete your account and associated data at any time

### How to delete your data

1. Sign in at [{{APP_URL}}]({{APP_URL}}).
2. Open **Settings → Your data**.
3. Under **Danger zone**, choose **Delete account** and confirm. You can choose **Export…** first if you want a copy.

This permanently deletes your account right away, along with your tasks, categories, tags, plans, assistant conversations, connected login methods, and anything received through connected channels. Boards you share with other people stay for the remaining members; only your membership is removed.

If you can't sign in, email [{{SUPPORT_EMAIL}}](mailto:{{SUPPORT_EMAIL}}) from the address on your account (or include your Telegram username), and we'll delete the account and confirm once it's done.

After deletion, some data (such as logs and backups) may remain for up to 30 days before being permanently removed.

## 5. Data Sharing

Your data is not sold.

Your data is not shared with third parties except:

* When required by law
* When necessary to operate the service (see section 6)
* When you connect an app or assistant yourself (see section 7)

## 6. Third-Party Services

The service relies on third-party providers that may process or have access to your data. These include (but are not limited to):

* Telegram (messaging)
* Meta (WhatsApp messaging, only if you connect a WhatsApp account)
* AI providers via OpenRouter (AI processing)
* Email providers (sending emails)
* Grafana Cloud (logs and metrics)
* CDNs (static assets like libraries and fonts)
* Google Calendar (public holiday calendars, only if you pick countries for the planner; they are fetched by the server and shared by everyone, so nothing about you is sent)

These providers have their own privacy policies and practices.

While reasonable effort is made to choose privacy-respecting providers and configurations, there is no guarantee that they will not store or use data outside of this service’s control.

## 7. AI Processing

When you use AI features:

* Your input may be sent to third-party AI providers
* Responses are generated based on that input
* If you let the planner see your calendar, event times (and titles, unless you choose busy times only) are part of that input
* Providers that may use your input to train models are excluded. This covers the AI features built into {{APP_NAME}}, not an assistant you connect yourself

{{AI_RETENTION_NOTE}}

AI systems may produce incorrect or unexpected outputs.

### Assistants you connect yourself

You can connect an outside assistant, such as Claude or ChatGPT, to your account. It then acts for you, within the access level you choose:

* It can read your tasks (titles, notes, dates, tags), boards, weekly plans and one-off events, and your display name, language and time zone. On shared boards, this includes tasks other members wrote
* If you allow it, it can also add and change tasks, or set your weekly plan
* It can't read events from the calendars you connected, your email address, or your conversations with the built-in assistant

What it reads is sent to the company that runs it, and is handled under that company's terms and privacy policy, not this one. That includes how long it is kept and whether it is used to train models, so check its settings.

Nothing is sent unless you connect an assistant. You can disconnect it at any time under **Settings → Connections**, which stops its access right away but doesn't delete what it already received. Records of a disconnected app are deleted after about a week. Turning off connected assistants in your settings (Settings → AI assistant) blocks every assistant connected to your account this way.

### AI on shared boards

On a shared board, its owners decide whether the built-in AI and connected assistants can read it. While either is on, it can read every task on the board, including the ones you wrote, when another member uses it. Turning AI off in your own settings stops your own use, not theirs.

You can see whether AI is on in the board menu and under **Board settings → AI access**, and before you accept an invitation. If an owner turns it on later, the board shows you a notice. These switches don't cover API tokens that members use in their own scripts.

## 8. Logs and Monitoring

Basic logs and metrics are collected to operate and improve the service.

This may include:

* Error logs
* Usage patterns
* Performance data

Logs are retained for up to 30 days.

## 9. Security

Reasonable effort is made to protect your data.

Sensitive user content — such as task titles, descriptions, notes, and integration messages — is encrypted at rest.

However, no system is completely secure, and no guarantees are made regarding absolute security.

## 10. Data Retention

* Active account data is stored as long as your account exists
* Logs and backups may be retained for up to 30 days
* A connected app's access is kept until you disconnect it or it expires, and its record is deleted about a week later

## 11. Children’s Privacy

The service is not intended for users under the age of 16 (or the minimum age required in your country).

## 12. Changes to This Policy

This policy may change at any time.

Continued use of the service means you accept the updated policy.

## 13. Contact

For any questions, data requests, or deletion requests, contact the project owner, Itay Polack-Gadassi, at [{{SUPPORT_EMAIL}}](mailto:{{SUPPORT_EMAIL}}). To report abuse, contact [{{ABUSE_EMAIL}}](mailto:{{ABUSE_EMAIL}}).
