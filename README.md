# FluxGate Studio

**FluxGate Studio** is a web-based administration platform for managing rate limit rules in [FluxGate](https://github.com/OpenFluxGate/openfluxgate-core) distributed rate limiting system.

[한국어](README.ko.md)

Studio **0.7.1** is built on **FluxGate core 0.7.0**. From 0.7.0 on, both projects share the first two numbers: use Studio 0.7.x with core 0.7.x. Install a matching API and UI pair; see the [changelog](CHANGELOG.md) and [Korean release notes](docs/releases/0.7.1.ko.md).

This repository owns `fluxgate-studio-admin-api`, `fluxgate-studio-ui-nextjs` and the optional `fluxgate-studio-mcp`. It uses the engine and MongoDB repository supplied by the separate FluxGate core repository. The Envoy authorization service belongs to the core repository. Draft rule editing and immutable-policy publication are separate operations; see [deploy/README.md](deploy/README.md) for the paired LTS / Envoy build contract and publication API. Local Git worktree names are development checkout names, not product components.

> **🚀 Live Demo** - Try FluxGate without installation:
>
> | Demo | Description | Link |
> |------|-------------|------|
> | **FluxGate Studio** | Admin UI for rate limit rule management | [Open Demo](https://studio.openfluxgate.org/) |
> | **FluxGate API** | Rate limiting API with Swagger UI | [Open Swagger](https://demo.openfluxgate.org/swagger-ui/index.html) |


## Architecture

```
┌─────────────────┐     ┌──────────────────┐     ┌─────────────┐
│  FluxGate       │     │  FluxGate Studio │     │  Keycloak   │
│  Studio UI      │────▶│  Admin API       │────▶│  (Auth)     │
│  (Next.js)      │     │  (Spring Boot)   │     │             │
└─────────────────┘     └──────────────────┘     └─────────────┘
                               │
                               ▼
                        ┌─────────────┐
                        │  MongoDB    │
                        │  (Rules)    │
                        └─────────────┘
```

## Features

- **Monitoring console**: allowed and rejected trends, most rejected keys and the last decision per rule set, read from the decisions your services record (`rate_limit_events`). Studio never reads Redis.
- **Rule management**: rules grouped by rule set, each limit explained in plain language (`60s·30` reads "30 at once, then 1 every 2s"), and a review step that lists the changed values before saving
- **Key lookup** (admin): whether one key is currently blocked, when it is expected to be released, and its recent decisions. Every lookup is written to the audit log first.
- **Audit log** (admin): who created, changed, toggled, deleted, imported or published what, and who looked up which key
- **Authentication**: OAuth2/OIDC with Keycloak. `ROLE_USER` reads (keys masked), `ROLE_ADMIN` writes.
- **Grafana style dashboard**: time range presets (5m to 24h), drag to zoom on the time series, zoom out, auto refresh (off, 10s, 30s, 1m), a rule set variable that filters every panel, collapsible rows, panel menus (view, inspect data, download CSV) and a TV mode (`?kiosk`, Esc to leave). The dashboard state lives in the address (`?from=now-1h&to=now&refresh=10s&ruleSet=...`), so a link reopens the same view.
- **Dark by default**, light and system themes, English and Korean
- **Settings**: every user picks the language (English or Korean) and the theme. Admins replace the top left icon and the favicon, which apply to every user and the sign in page as soon as they are saved, and are recorded in the audit log.
- **Rule simulation**: dry-run a burst against a rule's bands
- **AI apps** (optional): apps such as Claude Code and Codex read rules, published policies and traffic counts through a read-only [MCP server](fluxgate-studio-mcp/README.md). People sign in with their Studio account. The console page **AI apps (MCP)** shows how to connect. An app can also [prepare a change of a rule](fluxgate-studio-mcp/README.md#change-a-rule) when you allow it. Nothing is saved before an administrator has checked the change in the console.

## Tech Stack

### Frontend (fluxgate-studio-ui-nextjs)
- Next.js 16
- React 19
- TypeScript
- Tailwind CSS 4
- NextAuth.js (Keycloak OAuth2)

### Backend (fluxgate-studio-admin-api)
- Spring Boot 3.5.16
- Spring Security OAuth2 Resource Server
- FluxGate Core Library
- MongoDB

### MCP server (fluxgate-studio-mcp, optional)
- Java 21, Spring Boot 4.2.1
- Spring AI 2.1.1 (Model Context Protocol)

### Infrastructure
- Keycloak (Identity Provider)
- MongoDB (Rule Storage)
- Docker Compose

## Admin API view and streaming policy

Studio renders its interface in Next.js. The Admin API returns decision events as paginated JSON. Its Spring MVC dispatcher rejects application views before invoking a view resolver or a view's renderer. Controller and exception-handler responses that use Spring emitters, streaming bodies or reactive publishers return HTTP 406 before MVC starts an event stream. This also applies to bodies wrapped in `ResponseEntity`. Asking the events endpoint for `application/json` works normally. An SSE-only request receives HTTP 406. The framework's HTML error route returns a fixed page with the HTTP status.

Studio 0.7.1 retains Spring MVC 6.2.19, the last public release of that line. These controls disable the rendering features involved in the two Spring advisories for the shipped Admin API. Recheck deployments that add servlet code, rendering libraries or custom error resolvers. Upgrade to a patched Spring line when available for your deployment. [XSLT view advisory](https://spring.io/security/cve-2026-47884/) · [SSE view fragment advisory](https://spring.io/security/cve-2026-47890/)

## Quick Start

### Prerequisites

For the container stack, use Docker with BuildKit and Docker Compose 2.17 or newer
([named build contexts](https://docs.docker.com/reference/compose-file/build/#additional_contexts)).
For native development, also use Java 21 and Node.js 22 LTS. Maven is provided by `./mvnw`.
Run the following commands from the **Studio repository root** unless a different directory is stated.

### Option A — Docker Compose

The Admin API image builds the paired `0.7.0` core dependencies from a pinned Git revision;
a warm host Maven cache or separately installed core JARs are not required.
There is no long-term support commitment for the server; review the
[paired build and security scope](deploy/README.md#paired-core-artifacts) before deployment.

1. Add `127.0.0.1 keycloak` to your hosts file. The browser and containers must use the same
   Keycloak issuer URL, including port, for token validation to work.
2. Start the stack:

```bash
docker compose up --build
```

Open `http://localhost:3000` and sign in with `admin/admin` (full access) or `user/user` (read only).
Swagger is at `http://localhost:8090/swagger-ui.html`, and Keycloak administration is at
`http://keycloak:8080/admin`. Ports 3000, 8080, 8090, 18080, 27017 and 6379 must be available.

Only the computer that runs the stack can reach these ports, because everybody can look up its passwords. With a
Docker Engine older than 28 on Linux, other computers in the same local network can still get in. To use the console
from another computer, forward the ports 3000 and 8080 over SSH and add `127.0.0.1 keycloak` to the hosts file there
as well. A service in another container joins the network of the stack and uses `fluxgate-mongo:27017` and
`fluxgate-redis:6379`.

Docker can start the stack although another program already uses one of the ports. When `http://localhost:3000` shows
another program, stop that program.

To build against your own matching core checkout instead of the pinned Git source:

```bash
FLUXGATE_CORE_SOURCE=/absolute/path/to/core docker compose build admin-api
```

This stack uses the `dev` API profile, public fixture credentials and a development notification
signing key. Supply the same `FLUXGATE_CONTROL_SECRET` to any Java SDK readers using its reload
notifications. Published Envoy readers use the active Mongo policy independently of these hints.
Replace development values before deployment; see [Production checklist](#production-checklist).
Stop with `docker compose down`; stored data remains in the named volumes.

#### Connect AI apps (optional)

To add the MCP server to this stack, start it with the second compose file. Port 8091 must be available too, and the
line in your hosts file needs two more names, `127.0.0.1 keycloak keycloak.localhost studio.localhost`. Studio opens at
`http://studio.localhost:3000` then:

```bash
docker compose -f docker-compose.yml -f docker-compose.mcp.yml up --build
```

The console page **AI apps (MCP)** then shows the commands that connect Claude Code or Codex to this stack, and how to
let one of them prepare a change of a rule.

Stop it with both files as well. With the stock file alone the MCP server keeps running:

```bash
docker compose -f docker-compose.yml -f docker-compose.mcp.yml down
```

The [MCP server README](fluxgate-studio-mcp/README.md#connect-an-ai-app) shows how to connect Claude Code, Codex and other
apps, and how to add the server to an existing installation.

### Option B — native API and UI

First build the matching core dependencies into a private Maven repository, as described in
[Paired core artifacts](deploy/README.md#paired-core-artifacts). Keep `FLUXGATE_M2_DIR` available
in the API terminal. Core `0.7.0` from Maven Central fits as well; leave out
`-Dmaven.repo.local` then. Older versions do not fit.

From the Studio repository root, with the same hosts entry as Option A:

```bash
docker compose up -d keycloak mongo redis
cd fluxgate-studio-admin-api
export KEYCLOAK_ISSUER_URI=http://keycloak:8080/realms/fluxgate
export KEYCLOAK_JWK_SET_URI=http://keycloak:8080/realms/fluxgate/protocol/openid-connect/certs
export FLUXGATE_REDIS_URI=redis://localhost:6379
export FLUXGATE_CONTROL_SECRET=local-dev-notifier-secret-change-me
./mvnw -B -Dmaven.repo.local="$FLUXGATE_M2_DIR" clean verify spotless:check
./mvnw -Dmaven.repo.local="$FLUXGATE_M2_DIR" spring-boot:run -Dspring-boot.run.profiles=dev
```

In another terminal, from the Studio repository root, create `fluxgate-studio-ui-nextjs/.env.local`
using the [UI environment example](#ui-envlocal) below, then run:

```bash
cd fluxgate-studio-ui-nextjs
npm ci
npm run dev
```

API: `http://localhost:8090`; UI: `http://localhost:3000`. The dev realm lacks the API audience
mapper, so it needs the `dev` profile locally. The production profile retains audience validation.

## Configuration

### Environment Variables

#### UI (.env.local)

```env
# Admin API base URL. Server-side only: the browser talks to the Next.js route handler at
# /api/proxy/**, which attaches the Keycloak access token (BFF pattern), so the token never
# reaches client-side JavaScript.
ADMIN_API_URL=http://localhost:8090

# NextAuth
NEXTAUTH_URL=http://localhost:3000
NEXTAUTH_SECRET=your-secret-key

# Keycloak
KEYCLOAK_CLIENT_ID=fluxgate-studio
KEYCLOAK_CLIENT_SECRET=fluxgate-studio-secret
KEYCLOAK_ISSUER=http://keycloak:8080/realms/fluxgate

# Optional address of the MCP server, the same value as in the MCP server. The console page
# for AI apps puts it into the commands that connect an app.
STUDIO_MCP_PUBLIC_URL=
# Optional address at which people open this console, the same value as in the MCP server. With it
# AI apps can prepare changes of rules that an administrator checks and saves here.
STUDIO_CONSOLE_URL=

# Console language before the operator picks one (en or ko). Default en.
NEXT_PUBLIC_DEFAULT_LOCALE=en
# Optional link shown on the overview, for example your APM dashboard
NEXT_PUBLIC_EXTERNAL_DASHBOARD_URL=
```

#### Admin API (application.yml)

```yaml
spring:
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: http://keycloak:8080/realms/fluxgate

fluxgate:
  mongo:
    enabled: true
    uri: mongodb://fluxgate:fluxgate123@localhost:27017/fluxgate?authSource=admin
    database: fluxgate
    rule-collection: rate_limit_rules
```

Published policies stand in two more collections, `<rule-collection>_policies` and `<rule-collection>_revisions`. The
console asks whether a rule set has a published policy before it saves or switches a rule, and so do the tools of the MCP
server that prepare changes. If MongoDB access is granted per collection, allow the Studio account to find in both, even
when you publish no policy.

#### Monitoring and audit log

```yaml
fluxgate:
  studio:
    monitoring:
      event-database: ${FLUXGATE_EVENT_DB:}          # empty means the rule database
      event-collection: ${FLUXGATE_EVENT_COLLECTION:rate_limit_events}
      create-indexes: ${FLUXGATE_EVENT_CREATE_INDEXES:true}
      cache-ttl: 10s                                 # identical queries share one result
      query-timeout: 5s                              # maxTimeMS of every aggregation
      key-transforms: none,sha256                    # how a typed key can be matched
    audit:
      collection: ${STUDIO_AUDIT_COLLECTION:studio_audit_log}
      retention: ${STUDIO_AUDIT_RETENTION:730d}      # 0 keeps entries forever
    settings:
      collection: ${STUDIO_SETTINGS_COLLECTION:studio_settings}  # console logo and favicon
    rules:
      check-redis-limits: ${STUDIO_CHECK_REDIS_LIMITS:true}      # see "Limits that services refuse"
```

The console reads only these fields of each decision: `timestamp` (epoch ms), `allowed`, `ruleSetId`, `ruleId`,
`userId`, `remainingTokens`, `retryAfterMs`, `endpoint` and `method`. FluxGate's `MongoRateLimitMetricsRecorder`
writes all of them.

At startup the Admin API creates three indexes on the event collection: `{timestamp: 1}`,
`{ruleSetId: 1, timestamp: 1}` and `{userId: 1, timestamp: -1}`. On a shared database where the Studio account may
not create indexes, set `FLUXGATE_EVENT_CREATE_INDEXES=false` and ask your DBA to create them. A failed index
creation only logs a warning.

An overview without any decision offers sample data, made in the browser and never stored. To see every page of the
console with data on a laptop, load two hours of sample decisions into the Compose MongoDB:

```bash
docker cp docker/demo-events.js fluxgate-mongo:/tmp/demo-events.js
docker exec fluxgate-mongo mongosh --quiet -u fluxgate -p fluxgate123 --authenticationDatabase admin fluxgate --file /tmp/demo-events.js
```

### Keycloak Setup

The included `docker/fluxgate-realm.json` creates:

- **Realm**: `fluxgate`
- **Client**: `fluxgate-studio` (confidential)
- **Users**:

  | Username | Password | Roles |
  |----------|----------|-------|
  | admin | admin | admin, user |
  | user | user | user |

Access Keycloak Admin Console at `http://keycloak:8080/admin` (admin/admin)

### Role menus in Studio

In **Settings → Role menus**, an administrator selects a role, chooses its screens, previews the landing page, and saves the change. The default administrator sees all six screens. The default viewer sees Overview, Rules and Settings. To give viewers a monitoring-only console, select the viewer, keep Overview selected and save. The next request to a disabled feature is denied, including requests from tabs opened before the change.

Keycloak assigns the existing `admin` and `user` realm roles. Studio stores the menu policy in MongoDB and records changes in the activity log. An account with both roles uses the administrator policy. Key lookup, Decision events and Activity log require the administrator role. Settings always stays available to administrators so they can restore access.

When rolling out the editor, upgrade every Admin API replica before enabling it in the UI. Verify that each replica returns `menus` on an authenticated `GET /api/me`. Earlier builds enforce the original role defaults. Keep a menu-aware API in service while custom restrictions are in use, including during UI rollback.

Menu changes use a companion audit collection, `<STUDIO_AUDIT_COLLECTION>_menu_policy` (default `studio_audit_log_menu_policy`). Activity log includes records from both collections. Earlier API versions can still read their original audit history. If MongoDB access is granted per collection, allow the Studio account to find, insert and update companion records. Use the same retention as the original collection and grant index creation if Studio manages these indexes.

## API Endpoints

Reads require `ROLE_USER` or `ROLE_ADMIN`; every mutating endpoint requires `ROLE_ADMIN`.

| Verb | Path | Role | Purpose |
|------|------|------|---------|
| GET | `/api/dashboard/stats` | user, admin | Rule counters (computed with MongoDB `countDocuments`) |
| GET | `/api/rules` | user, admin | List rules; optional `ruleSetId` filter |
| GET | `/api/rules?page=&size=` | user, admin | Same, as a page envelope `{content, page, size, totalElements}` |
| GET | `/api/rules/{id}` | user, admin | Read a single rule |
| GET | `/api/rules/export` | user, admin | Download every rule as a JSON array |
| POST | `/api/rules/{id}/simulate` | user, admin | Read-only dry-run over the rule bands |
| POST | `/api/rules` | admin | Create a rule |
| POST | `/api/rules/import` | admin | Upsert a batch of rules (at most 500 per request) |
| PUT | `/api/rules/{id}` | admin | Replace a rule (requires `version` or `If-Match`) |
| PATCH | `/api/rules/{id}/toggle` | admin | Toggle enabled/disabled (compare-and-set, `409` on a concurrent edit) |
| DELETE | `/api/rules/{id}` | admin | Delete a rule |
| DELETE | `/api/rules?ruleSetId=` | admin | Delete every rule of a rule set |
| GET | `/api/rule-set-status?ruleSetId=` | user, admin | Whether the rule set has a published policy, and how many keys its deny list holds (`{published, deniedKeys}`) |
| GET | `/api/me` | user, admin | Caller, roles, write capability and effective menu IDs |
| GET | `/api/settings/menus` | admin | Current policy with its version and the two menu lists, `admin` and `user` |
| PUT | `/api/settings/menus` | admin | Save both lists using the version returned by GET. A stale version returns HTTP 409. |
| GET | `/api/monitoring/overview?window=5m\|15m\|1h\|6h\|24h` or `?from=&to=` | user, admin | Totals and per rule set activity. `from` and `to` are epoch ms, at most 24 hours apart |
| GET | `/api/monitoring/timeseries?window=&ruleSetId=` | user, admin | Allowed and rejected decisions per bucket |
| GET | `/api/monitoring/top-rejected?window=&ruleSetId=&limit=` | user, admin | Most rejected client labels, masked for all roles with the existing fingerprint |
| GET | `/api/keys/transforms` | admin | Enabled key transforms |
| POST | `/api/keys/decisions` | admin | Look up one key (`{value, transform, window}`), audited first; client identifiers in the response are masked |
| GET | `/api/audit?action=&actor=&q=&from=&to=&page=&size=` | admin | Search the audit log, client identifiers masked; operator attribution preserved |
| GET | `/api/audit/{id}` | admin | One audit entry, client identifiers masked; operator attribution preserved |
| GET | `/api/branding` | public | Console logo and favicon as data URLs, `null` for the defaults |
| PUT | `/api/branding` | admin | Replace both images (`{logo, favicon}`). PNG, SVG, ICO, JPEG, WebP or GIF, logo up to 128 KB, favicon up to 64 KB. SVG with scripts is refused |

Every rule and policy change is written to the audit log after it succeeds. If that write fails, the change stays and
the response carries `X-Studio-Audit: failed`, which the console shows as a warning. A key lookup that cannot be
recorded is refused with `503`.

`POST /api/rules` and `PUT /api/rules/{id}` accept `?prepared=true`. The console sends it when somebody saves a change
that came with an address, for example from an AI app, and the audit log then marks the entry. The caller sets the mark
itself, so it is a hint and no proof.

### Pagination

`GET /api/rules` returns a plain JSON array when neither `page` nor `size` is supplied, which keeps
existing clients working. As soon as one of them is present the response becomes the page envelope
`{content, page, size, totalElements}`. `size` defaults to 50 and is capped at 200.

### Optimistic locking

Every rule carries a `version`. `PUT /api/rules/{id}` requires the version that was read before
editing, either as the `version` body field or as an `If-Match` header (the bare number or the
quoted ETag that the API returns). A stale version is answered with `409 Conflict` and an error body
listing `expectedVersion` and `actualVersion`, so concurrent edits are rejected rather than silently
overwritten.

`PATCH /api/rules/{id}/toggle` turns the stored state around, so send the version that you saw as an
`If-Match` header, as the console does. When somebody else changed the rule meanwhile, the answer is
`409 Conflict` and nothing happens. Without the header a rule that somebody else just switched off would go
on again. A change at the very moment of the write is answered with `409` in both cases.

### Limits that services refuse

A service that cannot load or count one rule refuses every request of the rule set, by default with 503. Studio
keeps such rules out and shows the ones that are already stored:

- **Token buckets that are too large for Redis.** The token bucket is the default algorithm. In services that use
  Redis, its number of requests times its window in seconds may be at most 9,007,199,254. That is 104,249 requests a
  day or 3,474 in 30 days. The Admin API answers `400` with the code `TOKEN_BUCKET_TOO_LARGE` when a larger one is
  created, edited, imported or switched on. Use the sliding or fixed window for such a limit, and the fixed window
  for more than seven days, because Redis forgets a token bucket or a sliding window after seven days without a
  request. A rule that is off may keep such a limit, so switching a rule off always works. Services without Redis have
  no such bound: when none of your services uses Redis, set `STUDIO_CHECK_REDIS_LIMITS=false`.
- **Several limits stored under the name `default`.** Earlier releases stored that name for each limit that was sent
  to the API without a `label`. Every save corrects such a rule.

A stored rule that has one of these problems carries `problems` in the answers of the API, with `UNNAMED_LIMITS` or
`TOKEN_BUCKET_TOO_LARGE`. The console names it above the rule list and offers the way to correct it. The activity log
says when an edit or the switch corrected it. For an import it only counts the rules. The MCP server tells AI apps why
services refuse the rule.

### API Documentation
- Swagger UI: `http://localhost:8090/swagger-ui.html` (disabled in the `prod` profile)
- OpenAPI JSON: `http://localhost:8090/api-docs`

The OpenAPI document describes the whole admin surface, so `/api-docs/**` requires `ROLE_USER` or
`ROLE_ADMIN`. `fluxgate.studio.security.public-api-docs` opens it up for anonymous readers; it
defaults to `false` and is only set to `true` by the `dev` profile, so that Swagger UI works locally.

## Production checklist

Everything the shipped defaults cannot decide for you. Walk this list before exposing the Studio
outside a laptop.

| # | Check | Where |
|---|-------|-------|
| 1 | `SPRING_PROFILES_ACTIVE=prod` - or at the very least **not** `dev`. The `dev` profile disables audience validation and opens `/api-docs`, and says so with a `WARN` at startup. | Admin API environment |
| 2 | JWT audience validation on (`fluxgate.studio.security.validate-audience=true`, the default) **and** an `audience` protocol mapper on the Keycloak client that puts `fluxgate-studio-admin-api` into the token's `aud` claim. Without the mapper every request is a `401`; without validation a token minted for any other client of the same realm is accepted. | `application-prod.yml`, Keycloak client |
| 3 | Swagger UI off (`springdoc.swagger-ui.enabled=false`, set by the `prod` profile). | `application-prod.yml` |
| 4 | OpenAPI document behind authentication (`fluxgate.studio.security.public-api-docs=false`, the default): `/api-docs/**` then requires `ROLE_USER` or `ROLE_ADMIN`. | `application-prod.yml` |
| 5 | CORS: `CORS_ALLOWED_ORIGINS` lists the real UI origins, never `*`. The application fails to start on `*` together with `allow-credentials=true`. | Admin API environment |
| 6 | `fluxgate.mongo.ddl-auto=validate` so the application never creates collections or indexes implicitly. | `application-prod.yml` |
| 7 | Every secret injected from the environment: `FLUXGATE_MONGO_URI`, `FLUXGATE_REDIS_URI`, `FLUXGATE_CONTROL_SECRET`, `NEXTAUTH_SECRET`, `KEYCLOAK_CLIENT_SECRET`. No defaults from the dev realm survive into a deployment. | both services |
| 8 | `ADMIN_API_URL` set for the UI service. Without it the UI calls `http://localhost:8090`, and the prebuilt UI of 0.5.0 to 0.6.1 calls the address of the project's own Admin API instead. | UI environment |
| 9 | Actuator: only `health,info,metrics` exposed and `management.endpoint.health.show-details=when_authorized` (health details name the internal Redis/Mongo hosts). | `application-prod.yml` |
| 10 | UI security headers served on every response: `X-Frame-Options: DENY`, `Content-Security-Policy: frame-ancestors 'none'`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: strict-origin-when-cross-origin`, `Cross-Origin-Opener-Policy: same-origin`. Check them with `curl -I` against the deployed UI, because a reverse proxy can strip or override them. | `fluxgate-studio-ui-nextjs/next.config.ts` |
| 11 | BFF proxy allow-list unchanged, or extended by the rules below. | `fluxgate-studio-ui-nextjs/src/app/api/proxy/[...path]/route.ts` |
| 12 | Only with the MCP server: HTTPS in front of it, row 2 in force, and a secret of your own in `STUDIO_MCP_CLIENT_SECRET`. Give the UI the `STUDIO_MCP_PUBLIC_URL` of the MCP server too, so that the console can show how to connect. The steps are in [its README](fluxgate-studio-mcp/README.md#add-it-to-an-existing-installation). | MCP server environment, UI environment, Keycloak |

### Extending the BFF proxy allow-list

`ALLOWED_PREFIXES` in the proxy route is the only control that limits which part of the Admin API the
browser can reach, so it has to stay a prefix allow-list over validated segments:

- Add **prefixes**, never a catch-all. `api/rules` and `api/dashboard` match themselves and anything
  below them; an empty prefix would match everything.
- When the browser only has to read one path, add it to `READ_ONLY_PATHS`. It opens for `GET` and `HEAD` and nothing below
  it does. Never add `api/rule-sets`, because the calls that publish and roll back a policy are below it. The console
  asks `api/rule-set-status` instead.
- Keep the per segment validation. Next.js URL-decodes `[...path]` before the handler sees it, so
  `%2e%2e` arrives as `..` and `%2f` as `/`; a joined-string check alone is defeated by the `..`
  normalisation that `fetch` performs (`api/rules/%2e%2e/%2e%2e/actuator/metrics` would resolve to
  `/actuator/metrics`). Every segment that is empty, `.`, `..`, or contains `/` or `\` is rejected
  with a `404`.
- Keep the second check on the assembled URL: its `origin` must equal the Admin API origin and its
  path must still be inside the allow-list after normalisation.
- Never widen the forwarded request headers to include `authorization` or `cookie`. The only
  credential the Admin API may see is the access token the route handler reads server-side.
- The body cap (1 MB, `413` on both `content-length` and the measured payload) applies to every
  method with a body. Raise it deliberately, not by accident.
- `src/app/api/proxy/[...path]/route.test.ts` covers traversal, backslashes, the body cap and the
  happy path. Extend it together with the allow-list (`npm test`).

## Development

API commands below use the private repository prepared in the quick start: add
`-Dmaven.repo.local="$FLUXGATE_M2_DIR"` to each `./mvnw` command.


### UI Development

```bash
cd fluxgate-studio-ui-nextjs

# Type check
npm run typecheck

# Lint
npm run lint

# Format
npm run format

# Unit tests (BFF proxy route handler)
npm test
```

#### Multi-environment support

> **TODO:** there is no environment (dev/stage/prod) concept in FluxGate Studio. The unused
> `EnvSwitcher` component was removed rather than left as decorative UI; reintroducing it requires a
> backend concept first (an `environment` field on the rule DTOs plus per-environment MongoDB
> collections or namespaces).

### API Development

```bash
cd fluxgate-studio-admin-api

# Compile
./mvnw compile

# Test
./mvnw test

# Format code
./mvnw spotless:apply
```

## Project Structure

```
fluxgate-studio/
├── fluxgate-studio-ui-nextjs/     # Next.js Frontend
│   ├── src/
│   │   ├── app/                   # App Router pages
│   │   ├── components/            # Shared components
│   │   ├── lib/                   # API client, auth config
│   │   └── modules/admin/         # Admin dashboard module
│   └── package.json
│
├── fluxgate-studio-admin-api/     # Spring Boot Backend
│   ├── src/main/java/
│   │   └── org/fluxgate/studio/admin/
│   │       ├── config/            # Security, OpenAPI config
│   │       ├── controller/        # REST controllers
│   │       ├── service/           # Business logic
│   │       ├── dto/               # Request/Response DTOs
│   │       └── exception/         # Custom exceptions
│   └── pom.xml
│
├── fluxgate-studio-mcp/           # Read-only MCP server for AI apps (optional)
│   ├── src/main/java/
│   │   └── org/fluxgate/studio/mcp/
│   └── pom.xml
│
├── docker/
│   ├── key-cloak.yml              # Keycloak-only Docker Compose (development template)
│   ├── fluxgate-realm.json        # Keycloak realm config (development template)
│   └── keycloak-mcp-setup/        # Adds what the MCP server needs to a realm
│
├── docker-compose.yml             # Full stack: Keycloak + MongoDB + Redis + Admin API + UI
└── docker-compose.mcp.yml         # Adds the MCP server to that stack
```

## License

MIT License - see [LICENSE](LICENSE) for details.

## Related Projects

- [FluxGate](https://github.com/OpenFluxGate/openfluxgate-core) - Distributed Rate Limiting Engine
