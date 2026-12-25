---
paths:
  - "src/main/kotlin/dev/itayp/tasker/calendar/**"
  - "src/main/kotlin/dev/itayp/tasker/net/**"
  - "src/test/kotlin/dev/itayp/tasker/calendar/**"
  - "src/test/kotlin/dev/itayp/tasker/net/**"
  - "src/main/resources/**/holiday-regions.properties"
---

## Calendar delivery

How agreed blocks (and one-off events) reach the user's calendar is one setting,
`user_settings.calendar_delivery` = `NONE` | `EMAIL` | `FEED` (`CalendarDelivery`, GitHub issue #346).
It replaced the `calendar_invite_email` boolean, which is still written (true exactly for `EMAIL`) so
a rollback keeps working.

- **Change it only through `CalendarDeliveryService`**, never the settings form: a switch from
  invitations to the feed cancels the upcoming invitations, and a switch to invitations sends them,
  or blocks show twice or not at all. The SPA's calendar card saves on its own, after confirming.
- **The feed is computed per request** from finalized plans and live one-off events
  (`CalendarFeedContent`), so nothing is "pushed" when a plan changes. Future slots of a task
  that's done, archived or deleted are dropped, mirroring the invitations
  `TaskCompletionCancellationService` cancels.
- **Feed UIDs differ from invitation UIDs** (`plan-<taskId>-<epoch>@<host>`, `event-<id>@<host>`),
  so a cancelled invitation and a feed event are never taken for one another, and a calendar we
  read back (#347) can recognize our own events by the host suffix.
- **The token is the path.** Never log the request URI on that path (`UnhandledExceptionResolver`
  redacts it); the hosted Nginx redacts it from the shipped access log.
- A link survives a switch away from the feed (it serves an empty calendar), so switching back
  needs no re-subscribing; "New link" replaces it.

## Reading users' calendars

Users can give the planner up to five secret iCal addresses (`calendar_source`, GitHub issue #347;
`dev.itayp.tasker.calendar.source`). They're read when a planning conversation starts
(`CalendarSourceService.readWindow`, 15-minute in-memory cache) and listed in the prompt by
`KnownEventsCalendarWindowProvider`. What bites:

- **The address is a server-side request a user chooses.** Fetch only through `IcsFetcher`, which
  sends every hop through `GuardedHttpClient` (`dev.itayp.tasker.net`, also used for MCP clients'
  metadata documents). That checks every resolved address (in OkHttp's `Dns` hook, so the checked
  address is the one connected to, plus IP literals separately); `IcsFetcher` follows redirects by
  hand. Never fetch a user URL with `RestClient` or another client. Don't add Apache HttpClient 5 to the classpath either: Spring then
  picks it for every `RestClient`/`TestRestTemplate`, which broke the session tests.
- **The address is a credential.** It's encrypted under the user's DEK, never sent back (Settings shows
  the host), and never logged; the same goes for labels and event text. Log ids and `IcsFetchError` codes.
- **No events are stored**, only the latest read's status. The data export leaves the table out.
- **Event text is someone else's text** (whoever organized the meeting): it goes into the prompt through
  `ExternalContent.wrap`. `BUSY` calendars send times only.
- **Our own events come back** through the user's calendar (the feed, invitations, one-off events), so
  the provider skips them by UID before the planner can take them for meetings. Keep the UID shapes
  in "Calendar delivery" recognizable.
- ical4j registers each file's VTIMEZONEs in a JVM-wide pool that never shrinks, so `IcsParser` caps
  them per file; keep that cap if you touch the parser.
- **Public holidays** (#413, `calendar.holiday`): users pick up to three countries
  (`user_settings.holiday_regions`, plain ISO codes). `HolidayCatalog` maps each to a Google calendar
  name (`holiday-regions.properties`; names aren't ISO codes, check edits with
  `tools/verify-holiday-calendars.sh`) and only ever reads the `.official` variant, which leaves out
  observances. Those URLs come from the catalog, never a user, so they're fetched as `TRUSTED`, cached
  per (region, language) and shared across users. In the prompt they're context, not blocked time:
  the planner asks whether the user is off rather than assuming.
