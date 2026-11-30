# Feature-Usage Queries

Copy-paste Elasticsearch queries against the `member-portal-logs` index.
All timestamps are UTC; display results in America/Chicago. String fields use
their `.keyword` subfield for aggregations.

## 1. Features used most

Top features by `feature_usage` event count in the last 30 days:

```json
GET member-portal-logs/_search
{
  "size": 0,
  "query": {
    "bool": {
      "filter": [
        { "term": { "actionType.keyword": "feature_usage" } },
        { "range": { "@timestamp": { "gte": "now-30d/d", "lte": "now/d" } } }
      ]
    }
  },
  "aggs": {
    "by_feature": {
      "terms": { "field": "feature.keyword", "size": 20 },
      "aggs": {
        "by_action": { "terms": { "field": "action.keyword", "size": 20 } }
      }
    }
  }
}
```

## 2. Drop-off / stuck points

Per feature, how many flows started vs reached a terminal outcome. A large
`started`-only share means people enter the flow and never finish it. The
`abandoned` count is computed, not stored: `started - completed - failed`
for the same `sessionid` + `feature` within the window (D6).

```json
GET member-portal-logs/_search
{
  "size": 0,
  "query": {
    "bool": {
      "filter": [
        { "term": { "actionType.keyword": "feature_usage" } },
        { "range": { "@timestamp": { "gte": "now-30d/d", "lte": "now/d" } } }
      ]
    }
  },
  "aggs": {
    "by_feature": {
      "terms": { "field": "feature.keyword", "size": 20 },
      "aggs": {
        "by_outcome": { "terms": { "field": "outcome.keyword", "size": 10 } },
        "avg_duration_ms": { "avg": { "field": "duration_ms" } }
      }
    }
  }
}
```

To list started-without-terminal sessions for one feature (e.g. `profile`
edit), compare the `sessionid` sets of `started` vs terminal events in the
window — e.g. with two filtered queries, or a `terms` agg on `sessionid`
filtered to `outcome: started` minus the same agg filtered to a terminal
outcome.

## 3. Error hotspots by feature

Answered from the existing service request logs (`app:
member-profile-service`), which already record `uri` + `status` per request
(D5) — not from new instrumentation. Count 4xx/5xx responses per URI, then
map URIs to features with the table below.

```json
GET member-portal-logs/_search
{
  "size": 0,
  "query": {
    "bool": {
      "filter": [
        { "term": { "app.keyword": "member-profile-service" } },
        { "range": { "status": { "gte": 400 } } },
        { "range": { "@timestamp": { "gte": "now-30d/d", "lte": "now/d" } } }
      ]
    }
  },
  "aggs": {
    "by_uri": {
      "terms": { "field": "uri.keyword", "size": 50 },
      "aggs": {
        "by_status": { "terms": { "field": "status", "size": 10 } }
      }
    }
  }
}
```

### URI → feature mapping

| URI prefix | Feature |
| --- | --- |
| `/profile/*`, `/profile-me` | `profile` |
| `/profile/*/settings` | `settings` |
| `/groups/*` | `groups` |
| `/committees/*` (except 3d-fab printers) | `committees` |
| `/committees/3d-fab/printers`, `/bambu-api/*` | `bambu_printers` |
| `/search`, `/search-preload` | `search` |
| `/interlock-tools`, `/interlock-cabinets` | `interlock_tools` / `interlock_cabinets` |
| `/short-links/*`, `/go/*` | `short_links` |
| `/api/suggested-events`, `/api/suggested-courses` | `suggested_events` / `suggested_courses` |
| `/api/attention`, notification pages | `notifications` |

## Sample events (PII check)

Newest `feature_usage` events, to verify by inspection that no raw username,
IP, or userAgent is present (D3):

```json
GET member-portal-logs/_search
{
  "size": 10,
  "sort": [{ "@timestamp": { "order": "desc" } }],
  "query": { "term": { "actionType.keyword": "feature_usage" } },
  "_source": ["@timestamp", "actionType", "feature", "action", "outcome", "duration_ms", "entry_point", "sessionid", "member_id_hash", "app", "host"]
}
```

Expected: `member_id_hash` is a 64-char lowercase hex string, `sessionid` is
opaque, and the fields `userid`, `ip`, and `userAgent` are absent.
