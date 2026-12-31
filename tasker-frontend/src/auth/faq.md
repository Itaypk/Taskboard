## What is {{APP_NAME}}?

A weekly planner. You keep a backlog of everything you've committed to or want to get to, and once
a week an AI assistant helps you turn part of it into an actual plan for the week ahead.

## How is that different from a to-do list?

A to-do list grows forever and never tells you what fits. {{APP_NAME}} separates the two halves:
capture whenever, without deciding anything, and decide once a week with something that can see the
whole list and push back on an over-full week.

## Who is it for?

People running their own life. {{APP_NAME}} isn't trying to replace Trello, Jira or Monday — there 
are no sprints, no workflows, no story points. It's built for personal things, and for the small
work items that fall through the cracks of a real project tracker: return a call, review a document,
renew the thing before it expires.

## What's the fastest way to add something?

Send it from wherever you already are. Anything you forward or type — a message from someone else,
a photo of a school notice, a PDF, a voice note recorded on the way to the car — comes back as a
draft you confirm with one tap:

* **Telegram or WhatsApp:** message the bot. Connect either one under Settings → Connections.
* **Email:** forward or send it to your personal address (Settings → Connections → Email to tasks).
  Attachments such as photos, PDFs and calendar invitations are read too.

No command to remember, no app to open. If what you sent is a fixed appointment rather than a task,
it becomes a calendar event instead.

## Do I have to use Telegram?

No. You can sign in with Google or an email link and use the web app on its own, weekly planning
included. Telegram and WhatsApp are optional, and mostly useful for capturing tasks on the go.

## Can I turn off the AI features?

The AI assistant functionality can be entirely disabled through the settings menu (Settings → AI assistant).
You can still use the application as your todo list, without the weekly planning and quick-add features.

Assistants you connect yourself, such as Claude or ChatGPT, have their own switch in the same place, so you can
use one without the other.

These switches cover your own use. On each board, its owners also choose whether AI can read it at all, for
everyone on it (Board settings → AI access). A shared board shows whether AI is on, and you see it before you join.

## Does it connect to my calendar?

Yes, both ways (Settings → Calendar).

**Planning reads your calendar.** Add the secret iCal address of up to five calendars (Google,
Apple, Outlook and most others have one), and the planner works around the meetings you already
have. For each calendar you choose whether it sees event titles or only busy times. You can also
pick up to three countries, and the planner takes their public holidays into account.

**Your plan lands in your calendar.** The tasks you commit to in planning become real time blocks,
in one of two ways:

* **Subscribed calendar:** subscribe once to a private link, and your planned blocks show up as a
  calendar of their own in any app that takes an iCal link. No emails. Changes appear the next time
  your calendar app checks for updates: about hourly in Apple Calendar, every few hours in Google
  Calendar.
* **Email invitations:** each block arrives as an invitation to your verified email address, right
  away, and every change sends another one.

## Can I share tasks with my family?

Yes. Tasks belong to a board, and a board can have more than one member — invite someone by email
and you both see that board's tasks. You can keep several boards, so the shared shopping and school
runs live on one while your own list stays private on another. A board with a single member is
private; that's the whole difference.

## Can I bring my tasks from another app?

Yes. Under Settings → Your data, you can import a Todoist CSV export, or a CSV file from any other
app that exports in the same format. Each file becomes a board, sections become categories, and you
see a summary of what will be imported before anything is saved. If your app exports something
else, write to [{{SUPPORT_EMAIL}}](mailto:{{SUPPORT_EMAIL}}) — we're happy to add formats people
actually need.

## Can I connect it to my own automations?

Yes. There's a token-authenticated HTTP API for reading and editing tasks and, if you allow it,
setting your weekly plan. Create a token under Settings → Connections and choose what it may do;
the [OpenAPI description]({{APP_URL}}/external-api/openapi.yaml) has the details.

## Can my AI assistant use it?

Yes. Assistants that support MCP, such as Claude, ChatGPT, Claude Code or Cursor, can connect to
`{{APP_URL}}/mcp`. They can then look up your tasks, add new ones, mark them done, and even plan
your week with you.

{{#MCP_OAUTH}}
Most connect by signing in to {{APP_NAME}}: you choose what the assistant may do, and can
disconnect it at any time under Settings → Connections → Connected apps.

{{/MCP_OAUTH}}
You can also connect with a token from Settings → Connections, which you choose the permissions
for. For assistants that can run commands but don't use MCP, there's a ready-made
[skill]({{APP_URL}}/external-api/SKILL.md) that works with the same token.

The [assistant guide](/assistants) has the steps, and what to ask once it's connected.

An assistant only reaches your own boards, and one connected over MCP sees nothing at all while
connected assistants are turned off in your settings, or on boards whose owner turned them off.

## Can I run it myself?

Yes. The [source code](https://github.com/Itaypk/Taskboard) is public under the AGPL-3.0 license.
The quickest way is a single file: download the latest release and run it with Java, no setup
needed. For an instance others reach over the network, there's a Docker Compose setup with
PostgreSQL and automatic HTTPS. AI features are optional and work with OpenRouter or any
OpenAI-compatible server, including one running on your own machine. The
[self-hosting guide](https://github.com/Itaypk/Taskboard/blob/main/docs/SELF-HOSTING.md) has the
details.

## What does it cost?

Nothing. It's a solo, non-commercial side project in open beta — no ads, and your data is never sold
or used to train models. The AI features do cost real money to run, so they come with usage limits;
if that bill ever outgrows a hobby budget, the plan is to ask heavy users to chip in rather than
change that.

## Is my data private?

Your email address, task titles, descriptions, notes and assistant messages are encrypted at rest,
and every request is scoped to the account that made it. AI features send the text you'd expect —
the task in question — to a third-party model provider so it can answer, and those providers have
their own policies. The [Privacy Policy](/privacy) is the full version.

## How do I delete my account?

From Settings → Your data, at any time. It removes your tasks and account data, and the same screen
can export everything first if you want a copy. If anything is unclear, write to
[{{SUPPORT_EMAIL}}](mailto:{{SUPPORT_EMAIL}}).

## How do I report abuse?

Write to [{{ABUSE_EMAIL}}](mailto:{{ABUSE_EMAIL}}).
