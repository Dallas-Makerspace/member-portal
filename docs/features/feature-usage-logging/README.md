# Feature-Usage Logging

Structured logging of which member-portal features people use, where they
drop off, and where errors cluster, so product decisions can rest on real
usage.

## Pipeline

```
browser (action-tracker.js, search, page scripts) --POST /api/track--> ActionTrackingHandler
UI handlers (settings, social links, group settings saves) ------------> FeatureUsageLogger
    --> Elasticsearch index `member-portal-logs`
```

`FeatureUsageLogger` (UI module) validates, shapes and indexes every event,
whether it comes from the browser or from a server-side save.

## Event schema

`POST /api/track` with `actionType: "feature_usage"`. The member must be
signed in (401 otherwise). Payloads outside the allow-list get 400, and a
session sending more than 60 events a minute gets 429.

| Field | Type | Notes |
| --- | --- | --- |
| `actionType` | string | Always `"feature_usage"`. |
| `feature` | string | Feature name (see below). |
| `action` | string | What happened (see below). |
| `outcome` | string | `started` \| `completed` \| `failed` \| `abandoned`. |
| `duration_ms` | long, optional | Time from `started` to the terminal event, for flows. 0 to 24h. |
| `reason` | string, optional | Why a `failed` event failed: `http_<status>` (the server's answer) or `network` (no answer). Only sent by the printer reminder buttons so far. |
| `entry_point` | string, optional | Route template of the page, e.g. `/profile/@{preferred_username}`; `other` for unknown paths. Never the raw path. |
| `@timestamp` | string | Server time, UTC. Display in America/Chicago. |
| `app` | string | Always `"member-profile-ui"`. |
| `host` | string | Request host. Local dev runs write to the same index with `localhost`; filter them out. |
| `session_hash` | string | Keyed hash of the session id. |
| `member_id_hash` | string | Keyed hash of the member's username. |

### Features

`profile`, `groups`, `committees`, `search`, `interlock_tools`,
`interlock_cabinets`, `bambu_printers`, `short_links`, `suggested_events`,
`suggested_courses`, `notifications`, `settings`, `remote_access_tip`.

### Actions

`view`, `edit_start`, `edit_submit`, `search`, `follow`, `unfollow`,
`message`, `print_watch`, `print_unwatch`, `copy`, `create`, `join`, `leave`,
`cta_click`, `dismiss`.

## What emits what

One-shot events carry only a final outcome (`completed` or `failed`):

| Event | Source |
| --- | --- |
| `<feature>` / `view` / `completed` | Page load of a member-facing feature page (`action-tracker.js`, `PAGE_FEATURES`). |
| `short_links` / `copy` | Copy buttons (`data-track-feature`). |
| `profile` or `committees` / `follow`, `unfollow` | Subscribe button, after the server answers. |
| `groups` / `join`, `leave` | Group page, after the server answers (a cancelled confirm sends nothing). |
| `bambu_printers` / `print_watch`, `print_unwatch` | Printer reminders, after the server answers. |
| `remote_access_tip` / `view`, `cta_click`, `dismiss` | The "you don't need the jump server to add members to groups" tip on the Remote Access page (`remote-access-tip.js`): shown on page load, the Find a group button, the close button. Dismissal is remembered in the browser. Count distinct `member_id_hash` per action for who saw it and who acted. |
| `settings` / `edit_submit` | Server side, on every settings save (autosave and no-JS forms). |
| `profile` / `edit_submit` | Server side, on a social links save. |
| `groups` / `edit_submit` | Server side, on a group settings save. |

Flows send `started`, then exactly one terminal outcome with `duration_ms`:

| Flow | started | completed | failed | abandoned |
| --- | --- | --- | --- | --- |
| `search` / `search` | First typed query after the dialog opens (showing the last query again doesn't count) | A result is opened | Dialog closed while the latest search errored (local or class search) | Dialog closed without opening a result, or handed off to Ask AI |
| `committees` / `message` | Message dialog opened | Message sent | Dialog closed after a failed send | Dialog closed without sending |

A `started` with no terminal event means the tab was closed mid-flow.

## Privacy

The event body holds no raw username, session id, IP, userAgent, path
identifiers, query text or message content. The server copies only
allow-listed keys and replaces `entry_point` with its route template.
Generic (non-`feature_usage`) events can't set the `feature_usage` field names.

The hashes are HMAC-SHA256 keyed from the session signing key
(`SESSION_SIGN_KEY`), so they can't be reversed by hashing a list of
usernames. Rotating that key changes every hash from then on.

This is pseudonymous, not anonymous. The UI's request lines in the `logs`
index include the raw username and IP, so someone with index access can match
events to people by timing. The request-log documents in `member-portal-logs`
carry only placeholder `userid` and `sessionid` values (`NO_USER`,
`NO_SESSION`), so they can't give per-member counts. `/api/track` itself is no
longer request-logged. Treat both indexes as personal data.

`feature_usage` events are never sent to PostHog.

## Out of scope

Admin, report, debug, webhook, scanner, camera, display and Ask AI pages;
Discourse/Discord link flows; short-link `/go/*` clicks (tracked server side
in the `short_link_clicks` table).

## Verifying

See the "sample events" query in `queries.md`.
