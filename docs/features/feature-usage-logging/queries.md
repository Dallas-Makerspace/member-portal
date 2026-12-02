# Feature-Usage Queries

Elasticsearch queries against the `member-portal-logs` index. Timestamps are
UTC; display results in America/Chicago. String fields use their `.keyword`
subfield for aggregations.

Every `feature_usage` query filters on `host` = `members.dallasmakerspace.org`
so events from local dev runs (`host` = `localhost`) are left out. Keep that
filter when you adapt them.

## 1. Features used most

```json
GET member-portal-logs/_search
{
  "size": 0,
  "query": {
    "bool": {
      "filter": [
        { "term": { "actionType.keyword": "feature_usage" } },
        { "term": { "host.keyword": "members.dallasmakerspace.org" } },
        { "term": { "outcome.keyword": "completed" } },
        { "range": { "@timestamp": { "gte": "now-30d/d", "lte": "now/d" } } }
      ]
    }
  },
  "aggs": {
    "by_feature": {
      "terms": { "field": "feature.keyword", "size": 20 },
      "aggs": {
        "by_action": { "terms": { "field": "action.keyword", "size": 20 } },
        "members": { "cardinality": { "field": "member_id_hash.keyword" } }
      }
    }
  }
}
```

## 2. Drop-off in flows

Only flows send `started` (see the README), so group by feature and action.
Drop-off rate = `abandoned / started`; `started` minus all terminal outcomes
is flows cut short by closing the tab.

```json
GET member-portal-logs/_search
{
  "size": 0,
  "query": {
    "bool": {
      "filter": [
        { "term": { "actionType.keyword": "feature_usage" } },
        { "term": { "host.keyword": "members.dallasmakerspace.org" } },
        { "range": { "@timestamp": { "gte": "now-30d/d", "lte": "now/d" } } }
      ]
    }
  },
  "aggs": {
    "by_feature": {
      "terms": { "field": "feature.keyword", "size": 20 },
      "aggs": {
        "by_action": {
          "terms": { "field": "action.keyword", "size": 20 },
          "aggs": {
            "by_outcome": {
              "terms": { "field": "outcome.keyword", "size": 10 },
              "aggs": { "avg_duration_ms": { "avg": { "field": "duration_ms" } } }
            }
          }
        }
      }
    }
  }
}
```

## 3. Failure rate per action

```json
GET member-portal-logs/_search
{
  "size": 0,
  "query": {
    "bool": {
      "filter": [
        { "term": { "actionType.keyword": "feature_usage" } },
        { "term": { "host.keyword": "members.dallasmakerspace.org" } },
        { "terms": { "outcome.keyword": ["completed", "failed"] } },
        { "range": { "@timestamp": { "gte": "now-30d/d", "lte": "now/d" } } }
      ]
    }
  },
  "aggs": {
    "by_feature_action": {
      "multi_terms": { "terms": [{ "field": "feature.keyword" }, { "field": "action.keyword" }], "size": 50 },
      "aggs": { "by_outcome": { "terms": { "field": "outcome.keyword" } } }
    }
  }
}
```

## 4. Error hotspots by page

Status codes are not on the request-log documents in `member-portal-logs`. They
are in the UI's request lines in the separate `logs` index (app logs, `severity`
INFO), as text like `Status: 404 Not Found, HTTP: GET, URL: /go/x/`. That
message is longer than the `.keyword` limit, so match it as text, then group
the `URL` and `Status` in a script. These lines carry the raw username and
IP, so don't copy them out.

```json
GET logs/_search
{
  "size": 5000,
  "_source": ["message"],
  "query": {
    "bool": {
      "filter": [
        { "term": { "app.keyword": "member-profile-ui" } },
        { "match_phrase": { "message": "User agent" } },
        { "range": { "@timestamp": { "gte": "now-7d" } } }
      ],
      "should": [
        { "match_phrase": { "message": "Status: 404" } },
        { "match_phrase": { "message": "Status: 500" } },
        { "match_phrase": { "message": "Status: 502" } }
      ],
      "minimum_should_match": 1
    }
  }
}
```

Add a `match_phrase` per status code you want (400, 401, 403, 429, 503, 504).
Real errors with stack traces are the `ERROR` and `WARN` lines in the same
index: filter on `severity.keyword` and group by `logger.keyword`.

### URI → feature mapping (UI paths)

| URI | Feature |
| --- | --- |
| `/profile-me`, `/profile/@*` | `profile` |
| `/profile/@*/settings` | `settings` |
| `/profile/@*/notifications` | `notifications` |
| `/groups`, `/groups/*` | `groups` |
| `/committees`, `/committees/*` (except 3d-fab printers) | `committees` |
| `/committees/3d-fab/printers`, `/bambu-api/*` | `bambu_printers` |
| `/search-preload` | `search` |
| `/interlock-tools`, `/interlock-cabinets` | `interlock_tools` / `interlock_cabinets` |
| `/short-links`, `/short-links/*` | `short_links` |
| `/backend-api/subscriptions/*` | follows (`profile` / `committees`) |

## Sample events

Newest `feature_usage` events, to check by eye that no raw identity is
present:

```json
GET member-portal-logs/_search
{
  "size": 10,
  "sort": [{ "@timestamp": { "order": "desc" } }],
  "query": {
    "bool": {
      "filter": [
        { "term": { "actionType.keyword": "feature_usage" } },
        { "term": { "host.keyword": "members.dallasmakerspace.org" } }
      ]
    }
  },
  "_source": ["@timestamp", "feature", "action", "outcome", "duration_ms", "entry_point", "session_hash", "member_id_hash", "app", "host"]
}
```

Expected: both hashes are 64-char lowercase hex, `entry_point` is a route
template or `other`, and `userid`, `sessionid`, `ip` and `userAgent` are
absent.
