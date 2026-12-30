# FluxGate Studio MCP server

[한국어](README.ko.md)

Lets AI apps such as Claude Code and Codex read FluxGate Studio: rate limit rules, published policies and
traffic counts. People sign in with their own Studio account. This server changes nothing. When you switch it on, an app
can also [prepare a change of a rule](#change-a-rule), which an administrator then checks and saves in Studio.

MCP, the Model Context Protocol, is the open standard by which AI apps use the tools of other systems. This server
speaks revision 2026-07-28 over HTTP. Apps that still use a 2025 revision work on the same address.

## What you can ask

The app picks the right tool by itself, so just ask your question:

- "Which rule sets rejected the most requests in the last hour?"
- "Does the published policy of `checkout-api` differ from its stored rules?"
- "Would 500 requests in 10 seconds pass the rule `login-per-ip`?"

The app gets the numbers of Studio, but it can add them up or explain them wrongly. It gets times in UTC, so a date in an
answer can be a day off. Check in Studio before you act on an answer.

| Tool | Answers |
|------|---------|
| `fluxgate_get_access` | Which Studio menus and which of these tools the person who signed in can use |
| `fluxgate_list_rule_sets` | Rule sets with their total and rejected decisions in a time range |
| `fluxgate_list_rules` | The rules stored in Studio, one page at a time |
| `fluxgate_get_rule` | One stored rule |
| `fluxgate_simulate_rule` | Whether a burst of requests would pass a stored rule |
| `fluxgate_get_traffic` | Allowed and rejected decisions over time |
| `fluxgate_list_top_rejected` | Who was rejected most, shown as fingerprints |
| `fluxgate_get_published_policy` | The newest published policy of a rule set |
| `fluxgate_list_policy_history` | The publications of a rule set, newest first |

A time range covers at most 24 hours. FluxGate deletes decisions after 30 days unless you changed that, so an older
range shows zeros.

As in Studio, the simulation treats every limit of the rule as a full token bucket and does not look at real counters.
So its result is only approximate for sliding and fixed windows, and it does not fit a calendar quota. Requests that
pass here can still be rejected.

### Which limits are in force

Stored rules and published policies can differ, and which of them counts depends on the service:

- Services with the FluxGate Spring Boot starter and MongoDB enforce the stored rules that are switched on. They do not
  read published policies.
- The Envoy authorization service of FluxGate enforces the newest published policy while
  `fluxgate.envoy.published-policies` is `true`, which is its default.

Policies are published through the [publication API](../deploy/README.md#publication-api) of the Admin API, not on the
pages of Studio.

The server cannot see which kind a service is. The app is told to ask you when it matters.

When services [refuse a stored rule](../README.md#limits-that-services-refuse), they refuse every request of its rule
set. The app gets such a rule together with the reason and with what an administrator can do about it.

### What it never returns

- Names, user ids, keys or IP addresses of the people who call your services. The ranking shows a fingerprint
  instead, a code that stays the same for one user within one rule set.
- Allow and deny lists, header values in the conditions of a rule, who published a policy, the activity log and key
  lookups.

What the server does return goes to the AI app, and most apps send it on to the company that runs their AI model. Make
sure that this is allowed for your rules and traffic counts.

The names of rules and limits and the tags come back as your operators wrote them, and so do the free form attributes
of a rule when the app asks for them. Everybody with the role `user` can read them this way, so do not store contact
data or secrets there. Control characters and invisible characters are removed.

## Change a rule

When an administrator of Studio has switched this on, you can also ask for a change:

- "Raise the limit of `login-per-ip` in `login-api` to 20 requests per minute."
- "Add a rule to `login-api` that allows each user 100 requests per hour."
- "Switch off the rule `login-per-ip` in `login-api`."

The app cannot save it. It answers with an address of the Studio console, and the whole change stands in this address. When
you open it, the console shows the stored values beside the new ones, the other enabled rules of the rule set, and what
else happens. An administrator checks this and saves it there. A viewer can read it and pass the address on to an
administrator. The activity log marks a change that was saved this way.

| Tool | Prepares |
|------|----------|
| `fluxgate_prepare_rule_change` | New, changed or removed limits of a stored rule, another name, and switching the rule on or off |
| `fluxgate_prepare_new_rule` | A new rule |

They cannot delete a rule, publish a policy, set a limit for a calendar day, week or month, or limit a rule to certain
paths or headers. The console cannot create a calendar limit either. Of one that the SDK stored, both can change the
number. In services with Redis a fixed window of a day starts at midnight UTC. Services that enforce published policies
do not read stored rules. They get a saved change only when somebody puts it into the policy and publishes that. For a
rule that is on, both tools refuse a limit that services with Redis cannot count and name an algorithm that can.

Every address starts from the stored rule. When you ask for one more change before the first one is saved, check that the
new address holds both.

The two tools exist only while `STUDIO_CONSOLE_URL` is set, see step 8 of
[Add it to an existing installation](#add-it-to-an-existing-installation). Everybody who uses them should know this:

- **Sign in to Studio first, then open the address.** A model can be tricked into giving you the address of another site
  that looks like Studio. The right address begins like the one of your console. When it begins differently, close the
  page and do not sign in there.
- **Anybody can write such an address.** Opening it changes nothing, but somebody who saves without reading can save wrong
  values. The save button waits until the whole change was on the screen and for one second more, so that a click meant for
  something else does not save.
- **An app that controls your browser can also click the save button**, as it can use every other page of the console.
- **Do not give an app the token of an administrator.** With it the app can save rules in the Admin API, and nobody is
  asked.

When somebody changed the rule after the address was made, the console says so and does not save. Ask the app for a new
address then. The console reads the rules once more right before it saves. When anything that you have just read is
different then, for example another limit of the rule set, it saves nothing, shows the new state and lets you decide again.

## Try it on your computer

You need the same things as for the [Compose stack of Studio](../README.md#option-a--docker-compose), and port 8091
must be free too. The line in your hosts file (`/etc/hosts`, on Windows `C:\Windows\System32\drivers\etc\hosts`) needs
two more names here: `127.0.0.1 keycloak keycloak.localhost studio.localhost`. From the repository root:

```bash
docker compose -f docker-compose.yml -f docker-compose.mcp.yml up --build
```

This starts Studio as usual and adds the MCP server at `http://localhost:8091/mcp`. Studio waits until Keycloak is set
up, so a start takes about a minute longer than with the stock file alone. This terminal keeps showing the logs. The
stack is ready when `http://studio.localhost:3000` opens. Run the next commands in a second terminal.

A new stack holds no rules and no traffic, so make something to ask about first. Sign in at
`http://studio.localhost:3000` with `admin/admin` and create a rule, for example `login-per-ip` in the rule set
`login-api`. Then load the [sample decisions](../README.md#monitoring-and-audit-log), which belong to `login-api` and two
other rule sets. There is no published policy, so a question about one gets the answer that none was published. After
that [connect an AI app](#connect-an-ai-app). In the browser that you just used for Studio, the app gets the account
`admin` as well. You can also ask it to [change your rule](#change-a-rule).

The second file changes the stock stack in six places:

- Keycloak runs in a newer version with a data volume of its own. So realm changes you made in the stock stack do not
  appear here and stay untouched.
- The address of Keycloak is `http://keycloak.localhost:8080`. Claude Code signs in over plain `http` only to
  `localhost`, to names that end in `.localhost`, and to `127.0.0.1` and `::1`.
- Studio opens at `http://studio.localhost:3000`. Browsers send the cookies of `localhost` to every program that waits
  there, whatever its port, and an AI app waits there for the end of the sign in. Under a name of its own the session of
  Studio does not reach the app. The old address `http://localhost:3000` leads to the new one. If you were signed in
  there before an update to this version, open it once in the same browser before you connect an app. Only that removes
  the old cookie.
- The Admin API checks the audience of a token and accepts only tokens that are meant for it.
- The console knows the address of this server, so its page **AI apps (MCP)** shows the commands that connect an app.
- The console and this server know the address of the console, so an app can prepare changes of rules.

Name both files as well when you stop the stack or start it again. With the stock file alone, `down` leaves the MCP server
running, and `up` replaces the running Keycloak with the one of the stock stack. The sign in from an app then ends at
`Client not found`. This stops the stack:

```bash
docker compose -f docker-compose.yml -f docker-compose.mcp.yml down
```

After that, `docker compose up` with the stock file alone brings the stock stack back.

## Connect an AI app

When the Studio UI has `STUDIO_MCP_PUBLIC_URL`, a console newer than 0.7.0 shows these steps too, on the page
**AI apps (MCP)**. The commands there already hold the address of your installation.

Run the commands for your app. It opens Keycloak in your browser. Sign in with your Studio account. If you are signed in
to Studio in that browser already, no form appears and the app gets that account. Answer `Yes` when Keycloak asks whether
the app may read rules, published policies and traffic statistics. Keycloak remembers the answer, so it does not ask
again for the next app.

The commands hold the address of the stack on your computer. For a server that you installed yourself, use the value
of its `STUDIO_MCP_PUBLIC_URL` instead.

Claude Code 2.1.186 or newer. In an older version open `/mcp` inside Claude Code instead of the second command:

```bash
claude mcp add --transport http --scope user --client-id fluxgate-mcp-client fluxgate http://localhost:8091/mcp
```

```bash
claude mcp login fluxgate
```

If Claude Code is open, restart it, so that it finds the new server.

Codex CLI signs you in while it adds the server:

```bash
codex mcp add fluxgate --url http://localhost:8091/mcp --oauth-client-id fluxgate-mcp-client
```

Other apps need the address, the client id `fluxgate-mcp-client` and the scope `studio.read`. Enter the address exactly
as it stands in `STUDIO_MCP_PUBLIC_URL`, without a slash at the end. The client has no secret.

Keycloak returns only to `localhost` and `127.0.0.1` after the sign in, so the app and the browser have to be on the same
computer. On a computer that you reach over SSH, add the server as above first. `codex mcp add` then prints an address
and waits for a browser on that computer. Stop it with Ctrl+C, the server stays added. Then run
`claude mcp login fluxgate --no-browser` or, with Codex 0.156 or newer, `codex mcp login fluxgate --no-browser`. Open the
printed address in your own browser and sign in. The browser then goes to an address that does not open. Copy it from the
address bar and paste it into the terminal.

You stay signed in while the Keycloak session lasts. With the defaults of Keycloak it ends after 30 minutes without
use and after 10 hours at the latest. An administrator changes this with `SSO Session Idle` and `SSO Session Max` of
the realm.

After the session has ended, the app may answer in a new conversation without the tools of this server and not tell you
that you have to sign in again. When an answer seems to have nothing to do with FluxGate, run `claude mcp list`. If it
shows `Needs authentication`, sign in again with `claude mcp login fluxgate`. In Codex, sign in again with
`codex mcp login fluxgate`.

Signing out of Studio does not end this session, and the app stays connected. To end the access of the app, open
`<address of the realm>/protocol/openid-connect/logout` in the browser you signed in with and choose `Logout`. For the
stack on your computer that is `http://keycloak.localhost:8080/realms/fluxgate/protocol/openid-connect/logout`. The app
loses its access within 30 seconds and has to sign in again.

To take the server out of an app, run `claude mcp logout fluxgate` and then `claude mcp remove fluxgate`. Codex has the
same two commands, `codex mcp logout fluxgate` and `codex mcp remove fluxgate`.

## How access is limited

- The token an app receives is valid for this server only. The Admin API refuses it.
- The server exchanges it at Keycloak for a second token, which the Admin API accepts. That token carries the role
  `user` and nothing else, so an administrator reads through this server with the rights of a viewer. An account that
  has only the role `admin` and not `user` sees nothing.
- The menus that Studio shows to viewers apply here too. When a menu is switched off, its tools answer
  `access_denied`.
- The tools that prepare a change only read the rule and write an address. The rights above would not be enough to save
  one. Saving needs the session of an administrator in the console.
- Each person can make 30 calls per minute.

## Add it to an existing installation

You need Keycloak 26.2 or newer, Studio 0.6.1 or newer and a reverse proxy that provides HTTPS.

1. **Prepare Keycloak.** Run the setup in [docker/keycloak-mcp-setup](../docker/keycloak-mcp-setup/README.md). It adds
   three clients and one client scope, and puts the Admin API into the audience of the tokens of the Studio UI. It can
   run again at any time.
2. **Check the Admin API.** `STUDIO_JWT_VALIDATE_AUDIENCE` must be `true`, which is the default outside the `dev`
   profile. Without it the Admin API accepts the token of an AI app at `/actuator/metrics`.
3. **Start this server.** Build the image from the root of this repository, then start it with at least these settings:

   ```bash
   docker build -t fluxgate-studio-mcp fluxgate-studio-mcp
   ```

   ```bash
   docker run -d --name fluxgate-studio-mcp --memory 768m --restart unless-stopped -p 127.0.0.1:8091:8091 \
     --network studio-network \
     -e STUDIO_MCP_PUBLIC_URL=https://mcp.example.com/mcp \
     -e KEYCLOAK_ISSUER_URI=https://keycloak.example.com/realms/fluxgate \
     -e STUDIO_ADMIN_API_URL=http://admin-api:8090 \
     -e STUDIO_MCP_CLIENT_SECRET \
     fluxgate-studio-mcp
   ```

   `-e STUDIO_MCP_CLIENT_SECRET` without a value hands over the variable of your shell, the secret from step 1.

   `--network` names the Docker network of the Admin API, because the name `admin-api` is known only there.
   `docker network ls` lists the networks. When the Admin API has an address that works from everywhere, leave out
   `--network` and put that address into `STUDIO_ADMIN_API_URL`.

   Give the container at least 768 MB. Half of it becomes the Java heap. The server exits when the heap runs out, so
   keep a restart policy.
4. **Put a reverse proxy in front.** It provides HTTPS and limits how many connections each client may open.
   Forward `/mcp` and everything below `/.well-known/oauth-protected-resource`, and nothing else. Allow request headers
   of 16 KB, because tokens can be long. The operations page has
   [an example for nginx](../docs/operations/studio-mcp.md#an-example-for-nginx).
5. **Check it from outside.** The first answer must be 401, and `WWW-Authenticate` must name your public address:

   ```bash
   curl -i -X POST https://mcp.example.com/mcp
   ```

   Then open the address that `resource_metadata` names in this header. Apps read there where to sign in. The answer must
   be a JSON document with your public address and the address of your realm. When it names `keycloak.localhost`,
   `KEYCLOAK_ISSUER_URI` was not set:

   ```bash
   curl https://mcp.example.com/.well-known/oauth-protected-resource/mcp
   ```

6. **Ask a question.** The answers so far come from this server alone. [Connect an app](#connect-an-ai-app) with your
   public address and ask "Which rule sets rejected the most requests in the last hour?". This needs Keycloak and the
   Admin API as well. When it fails, see [Operate the MCP server](../docs/operations/studio-mcp.md).
7. **Give the console the address.** This needs a Studio UI newer than 0.7.0. Set `STUDIO_MCP_PUBLIC_URL` to the same
   address for the Studio UI and start it again. A container has to be created anew for that, for example with
   `docker compose up -d`. The page **AI apps (MCP)** then shows everybody the commands that connect an app.
8. **Allow changes, if you want them.** This needs an Admin API, a Studio UI and an MCP server newer than 0.7.0. Update
   them in this order. Then set `STUDIO_CONSOLE_URL` to the address at which people open the console, for example
   `https://studio.example.com`, without a path. Start the Studio UI with it first and this server second. In the other
   order the app gives out addresses that the console does not open yet. An app that is open finds the
   [two new tools](#change-a-rule) after a restart. To switch it off, take the variable away in the reverse order.

The address in `KEYCLOAK_ISSUER_URI` has to begin with `https`, because AI apps sign in there and Claude Code refuses
plain `http`. The Admin API and the Studio UI need the same address, in `KEYCLOAK_ISSUER_URI` and in `KEYCLOAK_ISSUER`.

The server also sends tokens to the Admin API, and to `STUDIO_MCP_TOKEN_ENDPOINT` when you set it, so use `https` there
as well. Plain `http` is fine for these connections only when they stay on one machine or in a private container
network. When one of the certificates comes from an authority of your own company, the server needs
[a trust store](../docs/operations/studio-mcp.md#certificates-of-your-own-authority).

The container does not run as root, needs no writable disk besides `/tmp` and stores nothing.

## Settings

| Variable | Default | Meaning |
|----------|---------|---------|
| `STUDIO_MCP_CLIENT_SECRET` | none, required | Secret of the client `fluxgate-studio-mcp` in Keycloak. The server does not start when the secret contains a line break. A value read from a file often ends with one |
| `STUDIO_MCP_PUBLIC_URL` | `http://localhost:8091/mcp` | Address that AI apps use. It must be exactly the address that was given to the Keycloak setup, because Keycloak writes that one into the tokens |
| `KEYCLOAK_ISSUER_URI` | `http://keycloak.localhost:8080/realms/fluxgate` | Address of the realm as it appears in tokens. Keycloak shows it as `issuer` at `<address of the realm>/.well-known/openid-configuration` |
| `STUDIO_ADMIN_API_URL` | `http://localhost:8090` | Address of the Admin API |
| `STUDIO_CONSOLE_URL` | empty | Address at which people open the console, such as `https://studio.example.com`, without a path. With it, apps can [prepare changes of rules](#change-a-rule). Give the Studio UI the same value |
| `STUDIO_CHECK_REDIS_LIMITS` | `true` | Whether a prepared limit has to be one that services with Redis can count. Give it the same value as in the Admin API |
| `KEYCLOAK_JWK_SET_URI` | derived from the realm address | Where the signing keys are fetched. Set it when the server reaches Keycloak at another address than the browser |
| `STUDIO_MCP_TOKEN_ENDPOINT` | derived from the realm address | Where tokens are exchanged, for the same case. Keycloak needs a fixed public address then (`KC_HOSTNAME`). Without it Keycloak refuses every exchange, and the app gets 401 after each sign in |
| `STUDIO_MCP_CALLS_PER_MINUTE` | `30` | Tool calls per person and minute |
| `STUDIO_MCP_TOKEN_CACHE_SECONDS` | `30` | How long an exchanged token is reused, from 0 to 300. A sign out takes effect after at most this time |
| `STUDIO_MCP_ALLOWED_HOSTS` | empty | When set, requests with another `Host` header are refused. The whole header is compared, including the port and upper and lower case. Include what your health check sends, such as `127.0.0.1:8091` |
| `STUDIO_MCP_ALLOWED_ORIGINS` | empty | Web pages that may call the server from a browser, such as `https://studio.example.com`. Write them in lower case, without a path or a default port. Empty refuses all of them |
| `STUDIO_MCP_LEGACY_CLIENTS` | `true` | Serve apps that use a 2025 revision as well. Codex needs this |
| `STUDIO_MCP_MAX_RESULT_BYTES` | `32768` | Longer lists are cut and marked as cut. A result that cannot be cut, such as one rule, ends in `backend_error` |
| `SERVER_PORT` | `8091` | Port of the server |
| `SERVER_ADDRESS` | `127.0.0.1`, in the image `0.0.0.0` | Network address the server listens on. `0.0.0.0` stands for every address of the machine |

Separate the entries of a list with commas. With a wrong value the server does not start, and the message names the
variable. Time limits and sizes are on the [operations page](../docs/operations/studio-mcp.md#more-settings).

With `STUDIO_MCP_LEGACY_CLIENTS=false` an app of a 2025 revision gets a plain 400 that does not name the revision it
would need. An app that knows only the sign in rules of revision 2025-03-26 cannot sign in with either value. Several
messages in one request, which only that revision knows, are always refused.

## Operation

- `GET /actuator/health` answers `UP` while the server runs. It does not check Keycloak or the Admin API.
- Every tool call writes one line into the log, with the account id, the app, the outcome and the arguments. Tokens and
  results are never written, as long as you keep the log levels. Never set the root logger or `org.apache.coyote` to
  `TRACE`, because both print the tokens of your users.
- The server keeps no sessions, so you can run several instances. Each one counts the calls per minute for itself.

[Operate the MCP server](../docs/operations/studio-mcp.md) explains every error answer and log line, when a sign out or
a new key takes effect, and how much memory large answers need.

## Development

Java 21 is required, Maven comes with `./mvnw`. The tests need neither Docker nor Keycloak.

```bash
cd fluxgate-studio-mcp
./mvnw verify spotless:check
```

The build fails when less than 80 percent of the lines or 70 percent of the branches are covered.

The tests use answers that were recorded from the Admin API 0.6.1, in `src/test/resources/fixtures`. So they stay green
when an endpoint of the Admin API changes. `AdminEndpoint.java` lists the nine endpoints that this server calls. After a
change to one of them, start the Compose stack and try the tools that use it.
