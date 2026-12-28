# Live traffic window contract

Schema version 1 is shared by the Studio event aggregator and a possible producer in a later FluxGate starter. This is a storage contract. `GET /api/monitoring/live` returns its bounded, masked view. FluxGate 0.7.0 does not contain such a producer.

## Identity and time

Each document describes one rule set in one closed, epoch aligned 5,000 ms window. `windowStart` is an epoch millisecond integer and the interval is half open. The logical event key is `(ruleSetId, windowStart)`. The physical `_id` also includes `source` and `instance` so that future starter documents do not overwrite event documents. Event producers use the constant instance `studio-events`, because the input events have no instance field. Concurrent Studio servers replace the same event document with `$merge`; their counts are never added.

```json
{
  "_id": {"source": "events", "instance": "studio-events", "ruleSetId": "checkout", "windowStart": 1796932800000},
  "schemaVersion": 1,
  "source": "events",
  "instance": "studio-events",
  "ruleSetId": "checkout",
  "windowStart": 1796932800000,
  "windowMillis": 5000,
  "allowed": 112,
  "rejected": 8,
  "keys": [{"k": "user#5ba3d2d21af046bec9301fe9", "kind": "user", "label": "user:masked", "allowed": 23, "rejected": 8, "minRemaining": 0, "capacity": 50}],
  "others": {"allowed": 89, "rejected": 0},
  "endpoints": [{"path": "/api/{segment}/{segment}", "method": "GET", "allowed": 112, "rejected": 8}],
  "samples": [{"timestamp": 1796932800140, "k": "user#5ba3d2d21af046bec9301fe9", "kind": "user", "allowed": false, "remainingTokens": 0, "capacity": 50}],
  "createdAt": "2026-12-10T20:00:05Z"
}
```

`createdAt` is a BSON date in MongoDB. The collection has a 24 hour TTL on that field. TTL removal is asynchronous. Recomputing the latest three closed windows replaces documents and resets their creation time, absorbing event writes up to roughly 15 seconds late. Older late writes require an explicit backfill. Empty windows have zero totals and empty arrays. Producers must replace, rather than increment, recomputed windows.

## Bounded data

`allowed` and `rejected` count recorded decisions. Event queue loss is not recoverable here and these are not offered load or production capacity measurements. A rule set has up to 20 keys ranked by total decisions, with fingerprint as the tie breaker. `others` holds the exact remainder, so the sum of keys and others equals the document totals. `minRemaining` is the lowest observed remaining token count. Capacity is the smallest configured band capacity observed for that key, or null when it cannot be resolved; it is not inferred from remaining tokens.

`endpoints` holds at most 20 normalized method and path combinations. Only the static path segments `api` and a version such as `v1` are retained; all other nonempty segments become `{segment}`. Query strings and fragments are discarded. Invalid methods become `OTHER`. This deliberately favors low cardinality and privacy over route identification. Counts outside the endpoint limit remain in the document totals.

`samples` holds at most 100 recorded decisions per rule set and window, sorted by timestamp, with ties unspecified. It is an observation sample, not a census. Sample keys outside the top 20 are omitted. No headers, query, raw route, raw identity, request body or response time is included. X View plots remaining tokens only.

## Private keys and configuration

`k` is a stable pseudonym, never a raw IP, raw user id or raw API key. Studio uses HMAC SHA256 with a server secret, retaining the first 24 hexadecimal characters and a kind prefix. The canonical UTF-8 input is `live + NUL + normalizedRuleSetId + NUL + ruleId + NUL + kind + NUL + rawScopeKey`, with no trailing delimiter. A null configured rule set is normalized to `default`, matching rule lookup; events with no set remain explicitly `unassigned` and unresolved. The composite set and rule identity keeps separate limiter buckets separate even when rule ids and scopes match across sets. Instance is deliberately absent, so the UI can group counts and samples by `k` across instances of the same bucket. Kind is `ip`, `user`, `key`, `global` or `unknown`. API key event fingerprints are treated as input keys and are HMAC hashed again. Global scope uses one constant input. Custom scopes and absent scope keys cannot be reconstructed reliably from events and use an explicitly unknown bucket; Studio does not guess that they are IP buckets. User scope IP fallback in old events is not distinguishable from a missing user and is also unknown.

With the test-only secret `test-only-fingerprint-secret-32-characters`, rule `shared`, kind `ip` and raw test address `203.0.113.42`, set `a` yields `ip#0826721bb4451b6d1beab24f` and set `b` yields `ip#013b5a61e65041c1d24b7982`. API and UI feed regression tests share these canonical vectors. These values are fixtures, not production configuration.

The private rejected ranking aggregates by set and user across rules, so it uses the distinct context `rejected-ranking + NUL + normalizedRuleSetId + NUL + emptyRuleId + NUL + user + NUL + rawUserId`. It already separated sets before this correction and now shares the explicit default normalization and domain separation. It must not be correlated with a live limiter bucket by fingerprint. This correction changes existing fingerprints; clear old live windows or wait out their 24 hour retention before mixing producer versions or correlating old and new keys. No raw values enter either response or the rollup collection.

`label` depends only on kind: `ip:masked`, `user:masked`, `key:masked`, `global` or `unknown`. No IP octet or user or API key character is retained. Readers derive the label from the validated kind and ignore stored labels, including windows written by older producers. Labels never affect identity. Every role receives the same masked values. The private rejected ranking returns `key` as `****` and retains its existing fingerprint `k`. The raw key is used transiently while aggregating existing events and is discarded before writing any new live document or private response. Fingerprints are pseudonymous data and must still be access controlled.

The production configuration setting is `fluxgate.studio.live.fingerprint-secret`, supplied with `STUDIO_LIVE_FINGERPRINT_SECRET`. Live aggregation is enabled by default and requires a secret with at least 32 characters; startup fails when it is absent. The `dev` profile may use the explicitly labeled local development secret `local-development-only-live-fingerprint-secret`. Startup rejects any configuration equal to that known value unless `dev` is an active profile. Never activate that profile in production. All Studio instances and future starter producers sharing a collection must use the same secret and canonical input format. Rotation changes fingerprints and requires clearing or waiting out retained windows before correlating keys. The starter implementation must publish a cross language test vector before it is enabled; this document does not authorize that future change.

## Source selection

For each rule set in a response horizon, if version 1 `starter` windows are present, select only those windows and combine their distinct instance totals. Otherwise select only `events` windows. Never add event and starter totals. Use the same selection for counts, keys and samples. Unknown schema versions are ignored. Starter instance identifiers must be stable, unique within the fleet and contain no personal identifiers.

Event records do not identify their instance. Enable starter rollups for all instances serving a rule set together. During partial migration, keep using event windows by leaving starter production disabled for that rule set, or accept that the older instances are absent. The UI cannot reconcile a partial fleet. A later FluxGate starter that produces windows must write this same schema, masking and fingerprint convention and must not write raw keys. Exact overload counts and response time collection remain separate future work.

## API view

The live endpoint requires the existing Overview menu permission and READER role or above. It has one fixed cache name with a 2 second TTL, shared by viewers in a Studio process. The server returns the latest 60 seconds of closed windows, their source per rule set, masked keys and bounded samples, server time, and the window duration. Empty or warming storage returns an empty view. The browser polls every 5 seconds, shares that result across the live panels, and never reconstructs raw values.

## Minute range reads

Overview totals, rejection rates, trends and activity require coverage only for the requested range. The remaining part of the 24 hour lookback is grouped in MongoDB to last decision time per rule set, capped at 256 rule sets. Missing coverage, a failed lookup or an exceeded list limit omits only that optional older list. Registered rule sets and exact requested range values remain available; a state change writes a fixed log line without identifiers. The response fields and the meaning of last decision time are unchanged.

For the first 15 seconds of a minute, missing coverage for the minute that just closed is read from raw events, together with the existing open minute and partial second reads. Any cells for that incomplete minute are discarded before merging, preventing double counting. Earlier required minutes must be covered, and the preceding minute must have a coverage marker. Cold starts, older gaps and a still missing minute at or after 15 seconds retain the existing HTTP 503 storage warming response. Grace reads bypass the minute cache, so fallback cannot survive the deadline or hide newly published coverage. This official API retains its existing error response shape; it does not add the demo API ROLLUP_WARMING error code.

These changes do not alter the legacy top rejected, key lookup or audit endpoints. Their identifier policy is a separate follow up.
