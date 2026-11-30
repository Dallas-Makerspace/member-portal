# Feature-Usage Queries

Elasticsearch queries against the `member-portal-logs` index. Timestamps are
UTC; display results in America/Chicago. String fields use their `.keyword`
subfield for aggregations.

## 1. Features used most

```json
GET member-portal-logs/_search
{
  "size": 0,
  "query": {
    "bool": {
      "filter": [
        { "term": { "actionType.keyword": "feature_usage" } },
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

From the UI request logs (`app: member-profile-ui`), which record `uri` and
`status` for every request. Map URIs to features with the table below.

```json
GET member-portal-logs/_search
{
  "size": 0,
  "query": {
    "bool": {
      "filter": [
        { "term": { "app.keyword": "member-profile-ui" } },
        { "exists": { "field": "status" } },
        { "range": { "status": { "gte": 400 } } },
        { "range": { "@timestamp": { "gte": "now-30d/d", "lte": "now/d" } } }
      ]
    }
  },
  "aggs": {
    "by_uri": {
      "terms": { "field": "uri.keyword", "size": 50 },
      "aggs": { "by_status": { "terms": { "field": "status", "size": 10 } } }
    }
  }
}
```

### URI → feature mapping (UI paths)

| URI | Feature |
| --- | --- |
| `/profile-me`, `/profile/@*` | `profile` |
| `/profile/@*/settings` | `settings` |
| `/profile/@*/notifications` | `notifications` |
| `/groups`, `/groups/*` | `groups` |
| `/committees`, `/committees/*` (except 3d-fab printers) | `committees` |
| `/committees/3d-fab/printers`, `/bambu-api/*` | `bambu_printers` |
| `/search`, `/search-preload` | `search` |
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
  "query": { "term": { "actionType.keyword": "feature_usage" } },
  "_source": ["@timestamp", "feature", "action", "outcome", "duration_ms", "entry_point", "session_hash", "member_id_hash", "app", "host"]
}
```

Expected: both hashes are 64-char lowercase hex, `entry_point` is a route
template or `other`, and `userid`, `sessionid`, `ip` and `userAgent` are
absent.
