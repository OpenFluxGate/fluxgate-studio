# Overview minute rollup

`studio_minute_rollup` supplies Overview totals, last activity, per rule set trends and the previous period time series. The public Overview and time series JSON shapes and exact millisecond query boundaries are unchanged. Existing raw key lookup, top rejected keys and audit paths keep their current data sources.

## Stored shape

Each closed minute has one metrics document per rule set with `_id: {ruleSetId, windowStart}`, `schemaVersion: 1`, `ruleSetId`, `windowStart`, `cells` and BSON Date `createdAt`. Each cell contains `at`, `total`, `allowed`, `rejected` and `lastAt` for one second. A separate coverage document has `_id: {kind: "coverage", windowStart}`, `schemaVersion: 1`, `windowStart`, `coverage: true` and `createdAt`. Coverage distinguishes an empty minute from a minute not yet processed.

No client identifiers, fingerprints, request paths or event samples enter this collection. `total` counts all recorded events, including old records without a boolean allowed flag, matching the existing activity API. Allowed and rejected counts retain the existing boolean semantics.

The worker uses replacement `$merge` writes every five seconds for the last three closed minutes. It marks coverage only after the metrics write succeeds. Late arrivals within those three minutes are incorporated on a later run. Older event history is assumed immutable. After corrections or deletion of old events, rebuild the affected minute documents and their coverage markers during maintenance before reading the revised history. Do not retain a stale coverage marker after deleting metrics.

## Queries and warmup

Startup queues the previous 48 hours so a 24 hour view and its previous period can both be served. Each run backfills at most 120 minutes and stops starting more work after two seconds. Each minute query still has the configured MongoDB query timeout. Missing requested historical minutes also enter the bounded queue. Startup backfill duration depends on event volume and MongoDB latency.

If a requested closed minute has no coverage marker, the API returns the existing storage unavailable error and queues work. Retry after warmup. It never substitutes zero counts or falls back to a broad raw event scan. Closed minute reads share a ten second cache keyed by aligned minute bounds, capped by the existing 256 entry cache limit. Absolute queries bypass the response cache keyed by moving `from:to` values, while retaining the shared aligned minute cache.

Exact first and last fractional seconds, bucket boundaries inside a second and the open current minute use bounded raw queries. Normal UI buckets are multiples of whole seconds, so the raw tail is under a minute plus the first fractional second. A future query end allowed by the existing one minute clock slack can extend that tail by one more minute. Arbitrary internal bucket sizes that split seconds read only those boundary seconds. The 24 hour closed range uses the minute collection rather than scanning 24 hours of raw events.

## Operations

The collection has an ascending `windowStart` index and a 31 day TTL on `createdAt`. TTL deletion is asynchronous. The database user needs aggregate, merge, read, write and index creation permissions, and MongoDB 6.0 or later. Index creation failure stops startup. Retention of source events must cover history to be backfilled. Backfilling after raw event expiry cannot reconstruct expired decisions.

The scheduler pool has two threads so minute backfill does not block the five second private live rollup job. This is a local aggregation improvement, not proof of production throughput or exact counts for events dropped before persistence. The future starter producer and source selection rules remain defined in [the live window contract](live-rollup-window.md).
