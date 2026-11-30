# Feature-Usage Logging

Structured, privacy-preserving logging of which member-portal features people
use, where they get stuck, and where errors cluster — so product decisions can
be grounded in real usage instead of anecdotes.

## Pipeline

```
browser action-tracker.js --POST /api/track--> ActionTrackingHandler
    --> Elasticsearch index `member-portal-logs`
```

No new endpoint, index, vendor, or service-side emitter for UI flows (D1).
The service already logs every API request (method, uri, status) to the same
index from `service/src/main/kotlin/org/dallasmakerspace/plugins/Elasticsearch.kt`;
error hotspots are answered from those logs, not new instrumentation (D5).

## Event schema

`POST /api/track` with `actionType: "feature_usage"`. The server validates
the payload against an allow-list
(`ActionTrackingHandler.validateFeatureUsage`) and rejects anything outside
it with 400.

| Field | Type | Notes |
| --- | --- | --- |
| `actionType` | string | Always `"feature_usage"` for this event type. |
| `feature` | string | v1 feature name (see below). |
| `action` | string | What happened in the flow (see below). |
| `outcome` | string | `started` \| `completed` \| `failed` \| `abandoned`. |
| `duration_ms` | int, optional | Milliseconds, when measurable; must be >= 0. |
| `entry_point` | string, optional | URI path only (`/search`); query and fragment are stripped server-side; absolute URLs are rejected. |
| `@timestamp` | string | Server time, UTC (ISO-8601). Display in America/Chicago. |
| `app` | string | Always `"member-profile-ui"`. |
| `host` | string | Request host. |
| `sessionid` | string | Opaque session id from the server session (`NO_SESSION` when absent). |
| `member_id_hash` | string | SHA-256 of the session userId, computed server-side. The raw username is never logged. |

### v1 features (D2/D7)

`profile`, `groups`, `committees`, `search`, `interlock_tools`,
`interlock_cabinets`, `bambu_printers`, `short_links`, `suggested_events`,
`suggested_courses`, `notifications`, `settings`.

### Actions (D2)

`view`, `edit_start`, `edit_submit`, `search`, `follow`, `unfollow`,
`message`, `print_watch`, `copy`, `create`, `join`, `leave`.

## What is logged — and what is never logged (D3)

Logged: the allow-listed fields above, plus the server-added `@timestamp`,
`app`, `host`, `sessionid`, `member_id_hash`.

Never logged in `feature_usage` events: raw userId/username, IP address,
userAgent, link text, URLs containing identifiers, message content, or any
other client-supplied field. The server copies only allow-listed keys, so a
client that sends `userid`, `ip`, `userAgent`, or `sessionid` has those keys
dropped. Identity comes only from the server session, hashed.

`feature_usage` events are ES-only: they are NOT bridged to PostHog
(`action-tracker.js` skips the `window.posthog.capture` bridge for this event
type, D4). Existing button/external-link bridging is unchanged.

## Drop-off / abandon (D6)

Flows emit `started` on entry and `completed`/`failed` on the terminal step.
`abandoned` is not a separate emitted event: a flow counts as abandoned when
a `started` event has no terminal event for the same `sessionid` + `feature`
within the query window. See `queries.md` — no sessionization infrastructure
is built for this.

## Out of scope (D7)

Admin/report/webhook/scanner/cameras/displays/ask-ai routes;
Discourse/Discord link flows (existing generic button tracking only);
short-link `/go/*` clicks (already tracked server-side in the
`short_link_clicks` table).

## Verifying (no PII)

Sample indexed events and confirm no raw username, IP, or userAgent appears;
see the "sample events" query in `queries.md`. Test data uses fake usernames
only, per the repo test-data rule.
