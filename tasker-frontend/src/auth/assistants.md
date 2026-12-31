Connect Claude, ChatGPT or another assistant to {{APP_NAME}}, your personal task manager and weekly
planner. You can then look up, add and update tasks, and plan your week, from the chat you're
already in.

## What you need

* A {{APP_NAME}} account. It's free, and you can create one while connecting. The no-sign-up sandbox
  can't connect assistants.
* Connected assistants turned on in {{APP_NAME}}, under Settings → AI assistant. They're on for new accounts.
* An assistant that supports remote MCP servers.

{{#MCP_OAUTH}}
## Connect Claude

{{#CLAUDE_DIRECTORY}}
Open [{{APP_NAME}} in Claude's directory]({{CLAUDE_DIRECTORY_URL}}) and connect it. Sign in to
{{APP_NAME}}, choose what Claude may do, and you're set.

If you'd rather add it by its address:

{{/CLAUDE_DIRECTORY}}
1. Open [Connectors](https://claude.ai/customize/connectors) in Claude, then choose
   **Add → Add custom connector**.
2. Enter `{{APP_URL}}/mcp` and continue. Keep the detected sign-in method, then choose **Add**.
3. Sign in to {{APP_NAME}} and choose what Claude may do.
4. In a chat, choose **+ → Connectors** and turn on {{APP_NAME}}.

On a Team or Enterprise plan, an owner adds the connector first.

## Connect Claude Code

Run `claude mcp add --transport http backlog {{APP_URL}}/mcp`, then `/mcp` inside Claude Code to
sign in.

## Connect ChatGPT and other assistants

Add `{{APP_URL}}/mcp` as a custom MCP server and sign in when asked. In ChatGPT this depends on your
plan: see [OpenAI's instructions](https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt).

{{/MCP_OAUTH}}
## Connect with a token

For an assistant that can't sign in to {{APP_NAME}}, create a token under Settings → Connections.
Add `{{APP_URL}}/mcp` as a remote MCP server, and send the token as a bearer token.

## What to ask

* "What's on my list with a deadline this week?"
* "Add a task to renew my passport, high priority, due March 1."
* "I called the plumber. Mark it done."
* "Look at my open tasks and suggest a plan for next week. I'm free most mornings."

## Access levels

You choose one when you connect:

* **Read only:** see your tasks, boards and weekly plan.
* **Read and write:** also add, change, complete and archive tasks.
* **Read, write and plan:** also set your weekly plan and cancel one-off events. This can send or
  cancel calendar invitations.

An assistant can't permanently delete tasks, change your settings, or delete your account.

## What it doesn't see

* Tasks you hid from assistants, unless you ask for them.
* Boards whose owner has turned connected assistants off, under "Board settings".
* Events from the calendars you connected to {{APP_NAME}}.

What an assistant reads goes to the company that runs it. The [Privacy Policy](/privacy) has the
details.

## Disconnect

Go to **Settings → Connections** and disconnect the assistant, or revoke its token. Its access stops
right away.

## If something doesn't work

* **"Connected assistants are turned off":** turn them on under Settings → AI assistant, then try again.
* **It can read but not change anything:** you chose a lower access level. Disconnect it, connect
  again and pick another.
* **It can't find a task:** the task may be hidden from assistants, archived, or on a board whose
  owner has connected assistants off.
* **It asks you to sign in again:** its access expired or was disconnected. Connect it again.

Still stuck, or found a security problem? Write to
[{{SUPPORT_EMAIL}}](mailto:{{SUPPORT_EMAIL}}).
