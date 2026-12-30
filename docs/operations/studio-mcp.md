# Operate the Studio MCP server

[한국어](studio-mcp.ko.md)

For people who run the server. The [README](../../fluxgate-studio-mcp/README.md) says how to install it and how to
connect an app. The page **AI apps (MCP)** of the console has a short guide for the people who use an app.

- [When an app cannot connect](#when-an-app-cannot-connect)
- [When a tool answers with an error](#when-a-tool-answers-with-an-error)
- [Changes that apps prepare](#changes-that-apps-prepare)
- [Log](#log)
- [When a change takes effect](#when-a-change-takes-effect)
- [Limits and memory](#limits-and-memory)
- [Proxies and gateways](#proxies-and-gateways)
- [Certificates of your own authority](#certificates-of-your-own-authority)
- [What the numbers mean](#what-the-numbers-mean)
- [More settings](#more-settings)

## When an app cannot connect

These answers come instead of a tool result. Only the last row of the table, and a 400 for a tool that does not
exist, also write a line into the log of this server. The access log of your proxy shows all of them.

| Status | What happened | What to do |
|--------|---------------|------------|
| 400 | The request breaks a rule of the protocol, and the body names it | When the sentence is about a header that does not match, look for a proxy that adds a second `MCP-Protocol-Version`, `Mcp-Method` or `Mcp-Name` header. When it is about batches, the app has to send its messages one by one |
| 400 with an HTML page | The request headers are larger than 16 KB, usually because the token lists many groups or roles. nginx already answers like this above 8 KB, unless its configuration allows more | Take them out of the tokens for `fluxgate-mcp-client`. Usually a mapper that somebody added to a client scope puts them there, see [the role check](../../docker/keycloak-mcp-setup/README.md#the-role-check). In nginx set `large_client_header_buffers 4 16k` |
| 401 | There is no token, it has expired, it was issued for another server, or the person has signed out | An app replaces an expired token by itself. After a sign out the person signs in again, in Claude Code with `claude mcp login fluxgate`, in Codex with `codex mcp login fluxgate`. When it keeps happening, see [the next section](#when-401-keeps-coming-back) |
| 403 | The token does not contain the scope `studio.read`, or the web page that called is not in `STUDIO_MCP_ALLOWED_ORIGINS` | Sign in again and allow the access, or add the page |
| 404 | The address is wrong, for example `/mcp/` instead of `/mcp`, or the proxy passes the request on with another path than `/mcp`. With `Method not found` in the body the app asked for something that this server does not have | Correct the address in the app or the rule in the proxy. After `Method not found` there is nothing to correct |
| 405 | The app asked for an event stream, and this server has none | Nothing, the app goes on without it |
| 408 | The app stopped for 10 seconds while it sent the body of a request. When it stops within the headers, the connection ends without an answer | Look at the connection between the app and the server |
| 413 | The request is larger than 256 KB | Raise `STUDIO_MCP_MAX_REQUEST_BYTES` when an app really needs more |
| 421 | The `Host` header is not in `STUDIO_MCP_ALLOWED_HOSTS` | Add it exactly as it was sent, with the port if there is one. Check too that the proxy [passes the header on](#proxies-and-gateways) |
| 503 with `Retry-After: 1` | Too many requests at once | It passes by itself. When it lasts, Keycloak or the Admin API is slow |
| 503 with `Retry-After: 5` | The signing keys of Keycloak cannot be fetched | Look for `The signing keys could not be fetched` in the log. Signing in again does not help |

### When 401 keeps coming back

When the app gets 401 after every sign in, the header `WWW-Authenticate` of the answer names the reason. nginx writes it
into its access log when the `log_format` holds `$sent_http_www_authenticate`.

- `The aud claim is not valid`: `STUDIO_MCP_PUBLIC_URL` is not the address that was given to the Keycloak setup, or the
  app did not ask for the scope `studio.read`. When neither is the case, a client policy of the realm gives out
  lightweight access tokens, which name no audience.
- `The iss claim is not valid`: `KEYCLOAK_ISSUER_URI` is not the address in the tokens.
- `The access token is no longer accepted by the authorization server`: the person has signed out. When it comes right
  after a sign in, `STUDIO_MCP_TOKEN_ENDPOINT` is set and Keycloak has no fixed address, so set `KC_HOSTNAME` there.

### When the app cannot sign in

The message of the app, or what the browser shows, tells you the cause.

| What you see | What happened | What to do |
|--------------|---------------|------------|
| `Refusing to send credentials to non-https token endpoint` in the app | The address of Keycloak begins with `http`. Claude Code accepts that only for `localhost`, for names that end in `.localhost`, and for `127.0.0.1` and `::1` | Give Keycloak an address with `https`. The steps are below the table |
| `Protected resource ... does not match expected ...` in Claude Code. Codex adds the server without a sign in, and `codex mcp list` says `Unsupported` | The app has another address than the one in `STUDIO_MCP_PUBLIC_URL`. `localhost` and `127.0.0.1` are different addresses here | Remove the server from the app and add it again with the address in `STUDIO_MCP_PUBLIC_URL`. When the command came from the console, first correct `STUDIO_MCP_PUBLIC_URL` of the Studio UI |
| `JSON Parse error: Unrecognized token '<'` in Claude Code, or `Unsupported` in `codex mcp list` | A web page answers where the app looks for the document that tells it where to sign in. This happens when this server and the Studio console share a host name and the proxy passes on `/mcp` only | Pass `/.well-known/oauth-protected-resource` on to this server as well |
| `Failed to connect` with `ECONNREFUSED` or `ENOTFOUND` in Claude Code, or `Unknown` in `codex mcp list` | The computer of the person cannot reach this server | Check the address, the VPN and the firewall |
| `access_denied` during the sign in | The person answered `No` when Keycloak asked for access | Sign in again and answer `Yes` |
| `Dynamic Client Registration rejected` or `Dynamic registration failed` in the app | The server was added without a client id | Remove the server from the app and add it again with the client id. The [README](../../fluxgate-studio-mcp/README.md#connect-an-ai-app) has the commands |
| `Client not found` on a page of Keycloak | The realm has no client `fluxgate-mcp-client` | Run the [Keycloak setup](../../docker/keycloak-mcp-setup/README.md). Start the local Compose stack again with both files |
| The browser opens `/authorize` on this server | The app could not read the document that tells it where to sign in, or it has another address than the one in `STUDIO_MCP_PUBLIC_URL` | Open the address that `resource_metadata` names in the 401 answer. When it does not open, correct the rule for it in the proxy. When it opens, correct the address in the app, and in the Studio UI when the command came from the console |
| The browser opens `/authorize` on Keycloak, or the app says `none published usable metadata` | The realm in `KEYCLOAK_ISSUER_URI` is wrong or missing | Correct the value |
| The browser opens an address that does not exist, or the app says that it cannot reach one | The computer of the person cannot reach the address of Keycloak. It comes from `KEYCLOAK_ISSUER_URI`, or from `KC_HOSTNAME` when that is set at Keycloak | Set an address that opens on that computer |

To give Keycloak an address with `https` that a proxy provides, set `KC_HOSTNAME` at Keycloak to this address. Put the new
address of the realm into `KEYCLOAK_ISSUER_URI` of this server and of the Admin API and into `KEYCLOAK_ISSUER` of the
Studio UI, because the tokens carry it from then on. Then run `claude mcp logout fluxgate` once, because the app remembers
the old address, and sign in again.

Claude Code refuses an `http` address only after the sign in in the browser. So the browser shows a success page all the
same.

## When a tool answers with an error

The app gets a code and a sentence, with the HTTP status 200.

| Code | What happened | What to do |
|------|---------------|------------|
| `invalid_argument` | The app sent a value that is not allowed. The sentence names the argument or the reason | Nothing, the app corrects it |
| `access_denied` | The menu is switched off for viewers, or the account has no role `user` | Check the role menus in Studio and the roles in Keycloak |
| `not_found`, `not_published`, `ambiguous_rule` | The rule or policy does not exist, or the rule id exists in several rule sets | Nothing, the app corrects it |
| `rate_limited` | More calls in a minute than allowed | Wait for the seconds in the answer, or raise `STUDIO_MCP_CALLS_PER_MINUTE` |
| `backend_unavailable` | Keycloak, the Admin API or its database did not answer in time, or a proxy in between refused | Look for `WARN` lines in the log. When there is none and the line of the call holds `upstreamStatus=503`, the Admin API refused by itself, see below the table |
| `backend_error` | The setup is wrong, this server could not use the answer of the Admin API, or a result is too large | The sentence says when a limit is too small. Otherwise look for `ERROR` and `WARN` lines in the log |

When the Admin API refused by itself, its own log usually says why. With `fluxgate_list_rule_sets` and
`fluxgate_get_traffic` it is mostly still preparing the traffic counts. It does that after its start, and when somebody
asks for an older range for the first time. A whole day takes about one to four minutes, so ask again a few minutes later.
The two tools that prepare changes ask for the published policy. When MongoDB access is granted per collection, the
account of the Admin API needs `find` on `<rule-collection>_policies` and `<rule-collection>_revisions` for that.

## Changes that apps prepare

With `STUDIO_CONSOLE_URL` the server has [two more tools](../../fluxgate-studio-mcp/README.md#change-a-rule). They read a
rule and write an address of the console that holds the change. The server saves nothing and keeps no copy. Step 8 of
[Add it to an existing installation](../../fluxgate-studio-mcp/README.md#add-it-to-an-existing-installation) says how to
switch it on and off.

The console checks an address before it shows the change. Sometimes it shows a notice instead:

| What the console says | What happened | What to do |
|-----------------------|---------------|------------|
| It does not open prepared changes | The Studio UI has no `STUDIO_CONSOLE_URL` | Give the UI the same value as this server and start it again |
| It cannot open them, because the value is not the address of this console | The value holds a path, is no address, names `http` instead of `https`, or names another host or port than `NEXTAUTH_URL` of the UI | Correct it for the UI and for this server |
| It cannot read the change in the address | The address lost a part when it was copied or sent, or somebody edited it | Copy the whole address once more, or ask the app for a new one |
| The rule changed after the address was made | Somebody saved the rule in between | Ask the app for a new address |
| Something below changed while the page was open | After the page was opened, somebody saved another rule or published a policy. It also comes when Studio could not find out this time whether there is a policy | Read the new lines, then save |
| The rule holds a number that is too large for the console | A limit of the rule allows more than 9007199254740991 requests, and a browser rounds such a number | Change the rule through the Admin API. The rule list can still switch it on or off |
| The page does not exist | The Studio UI is older than this server | Update the UI |

The Admin API can also refuse to save a change that the console shows. `cannot remove or rename an extended band` means
that the limit was written through the SDK with settings that Studio does not know. Its number can change and the rule
can be switched off, but the limit can only be removed where it was written.

The log of this server names the account that asked and the rule, and for the limits only `limits=array`. The activity log
of Studio names the administrator who saved the change and what changed.

Do not give an AI app the token of an administrator, or a tool that calls the Admin API with one. With it the app can save
rules and nobody is asked.

## Log

### Tool calls

Every tool call is one line. It is written when the call ends:

```
tool=fluxgate_get_rule subject="0c5e2a4e-6f0b-4c55-9d0e-3b1f7f0a9c21" client="fluxgate-mcp-client" generation=modern outcome=ok upstreamStatus=200 durationMs=14 resultBytes=597 arguments={ruleId="checkout-api-per-user", ruleSetId="checkout-api"}
```

| Field | Meaning |
|-------|---------|
| `tool` | Name of the tool, or `unknown` when this server has no such tool |
| `subject` | Id of the account in Keycloak |
| `client` | Client id of the app |
| `generation` | `modern` for revision 2026-07-28, `legacy` for the 2025 revisions |
| `outcome` | `ok`, a code of the table above, or `unknown_tool` |
| `upstreamStatus` | HTTP status of the Admin API. It is missing when the Admin API was not asked or did not answer |
| `arguments` | Arguments of the call. A text is cut at 64 characters. Arguments that the tool does not know are only counted, as `unknown=2`. For an unknown tool this is the name that the app asked for |

A text from a token or from an app is in quotes, and quotes inside it are written as `\u0022`. So one regular expression
finds all pairs, whatever an app sends: `(\w+)=("[^"]*"|[^\s",{}]+)`.

Listing the tools writes no line, and neither does a request that breaks the protocol. When an app of revision 2026-07-28
calls a tool that does not exist, it gets 400, and the call still writes its line. When an app of a 2025 revision connects,
the MCP library writes one line, `Client initialize request`. The quoted texts in this line come from the app and are not
checked.

For a log collector, set `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`. Every line is then one JSON document.

### Warnings and errors

| Level | Text | What to do |
|-------|------|------------|
| ERROR | `Token exchange is not set up correctly` | The rest of the line names the reason. Run the [Keycloak setup](../../docker/keycloak-mcp-setup/README.md) again with the secret and the public address of this server |
| ERROR | `The Admin API refused the exchanged token` | The Admin API and this server must name the same realm in `KEYCLOAK_ISSUER_URI`, and `STUDIO_JWT_AUDIENCE` of the Admin API must equal `STUDIO_MCP_UPSTREAM_AUDIENCE` of this server |
| ERROR | `The call ... to the Admin API failed` | The answer broke the rules of HTTP. Look at the Admin API and at a proxy in between |
| ERROR | `failed in a way this server did not expect` | Probably a bug. Please report it with the lines below it |
| WARN | `Token exchange is not available` | Keycloak is slow, down or behind a proxy that refuses. The line names a status or a cause, see the list below the table |
| WARN | `The signing keys could not be fetched` | Look at Keycloak and at `KEYCLOAK_JWK_SET_URI`. The line names a status or a cause, see the list below the table, and says whether the known keys are still in use |
| WARN | `is plain http and not on this machine` | Once at the start, for each address that it names. For `STUDIO_MCP_PUBLIC_URL` put a proxy with HTTPS in front of this server. For `KEYCLOAK_ISSUER_URI` give Keycloak an address with `https`, because the apps sign in there |
| WARN | `The Admin API gave no answer in time` | The end of the line names the cause, see the list below the table |
| WARN | `The Admin API answered ... with the status` | Look at the log of the Admin API. A status from 301 to 308 is a redirect, usually of a proxy. Check `STUDIO_ADMIN_API_URL` then |
| WARN | `A proxy in front of the Admin API answered` | Look at the proxy, and check `STUDIO_ADMIN_API_URL` |
| WARN | `The web server of the Admin API or a proxy in front of it refused` | The token for the Admin API is probably too long, because the Admin API takes request headers up to 8 KB. Look for a mapper that puts the groups of a person into every token, see [the role check](../../docker/keycloak-mcp-setup/README.md#the-role-check) |
| WARN | `with a body that is not JSON` | Something other than the Admin API answered at this address, such as a web page. Check `STUDIO_ADMIN_API_URL` and look for a proxy in between |
| WARN | `with a body above the size limit` | Raise `STUDIO_MCP_UPSTREAM_MAX_RESPONSE_BYTES` and the memory |
| WARN | `No place became free in time for the large answer` | Give the server more memory |
| WARN | `has no usable field`, `no usable fingerprint` | The versions of Studio and of this server do not fit together |
| WARN | `Client requested unsupported protocol version` | Nothing while the app works. It asked for a revision that this server does not know, and the server offered another one |

When this server cannot reach Keycloak or the Admin API, the line names the cause. These are the usual ones:

- `UnresolvedAddressException`: the name in the address is unknown. In Docker this happens when the container with this
  name does not run, or when this server is not in the same network.
- `HttpConnectTimeoutException`: nothing answers at this address. This also comes in the first 30 seconds after a
  container stopped.
- `ConnectException`: nothing listens at this address.
- `SunCertPathBuilderException`: Java does not know [the authority of the certificate](#certificates-of-your-own-authority).
- `CertificateException`: the certificate is for another host name than the one in the address.
- `CertificateExpiredException`: the certificate has expired.
- `SSLException`: the address begins with `https`, but plain `http` is spoken at this port.
- `HttpTimeoutException`: the other side or the network is too slow. The Admin API is this slow when its database is
  down.

None of the lines in the table holds a token, the secret or a result. Another line at `ERROR` while the server runs is
probably a bug. Please report it with the lines below it.

### Log levels that print tokens

- `TRACE` for `org.apache.coyote` or for the root logger prints the tokens of your users.
- `DEBUG` for `io.modelcontextprotocol` prints complete arguments.
- [application.yml](../../fluxgate-studio-mcp/src/main/resources/application.yml) keeps eight loggers at `WARN`, `ERROR`
  or `OFF`. With more detail half of them can write a token or a text from somebody who did not sign in. A level that you
  set for a whole package does not reach them. Leave them as they are.

## When a change takes effect

| Change | Takes effect |
|--------|--------------|
| A person signs out of Keycloak, or an administrator ends the session | After at most 30 seconds, the value of `STUDIO_MCP_TOKEN_CACHE_SECONDS` |
| A person takes the access back in the account pages of Keycloak (`Applications`, `Remove access`), or an administrator does it in the Keycloak console (`Users`, the person, `Consents`, `Revoke`) | After at most 30 seconds. The next sign in asks for the permission again |
| An account gets or loses the role `user` | After at most 30 seconds |
| A menu is switched on or off in Studio | With the next call |
| `STUDIO_CONSOLE_URL` is set or taken away | After a restart of this server. An app that is open notices it after its own restart |
| Keycloak signs with a new key | At once, or after 5 seconds at most |
| A key is taken out of Keycloak | Tokens signed with it are refused after at most 30 seconds, because Keycloak no longer exchanges them |

The accounts `user` and `admin` of the local Compose stack cannot open their account pages. For them only the way through
the Keycloak console works.

## Limits and memory

The server refuses what it has no room for, so that one busy app does not stop it for everybody.

| Limit | Value | Change it with |
|-------|-------|----------------|
| Requests with a token at the same time | 200, the next ones get 503 | fixed |
| Open connections | 2000, the next ones wait | `SERVER_TOMCAT_MAXCONNECTIONS` |
| Headers of a request | 16 KB | `SERVER_MAXHTTPREQUESTHEADERSIZE` |
| Body of a request | 256 KB | `STUDIO_MCP_MAX_REQUEST_BYTES` |
| Pause while a request arrives or an answer is read | 10 seconds | `SERVER_TOMCAT_CONNECTIONTIMEOUT` |
| Pause between two requests on a connection | 60 seconds | `SERVER_TOMCAT_KEEPALIVETIMEOUT` |
| Answer of the Admin API | 8 MB | `STUDIO_MCP_UPSTREAM_MAX_RESPONSE_BYTES` |

These limits count for all clients together. One client that opens 2000 connections keeps the others out, so let the
proxy limit the connections of each client.

**Memory.** The image uses half of the memory of its container as Java heap. Answers of the Admin API above 128 KB wait
for their turn: all that are read at the same time may fill an eighth of the heap, and all that are parsed a quarter.
With 768 MB that is room for reading about five and parsing one, with 2 GB for about 15 and five. More memory helps when
the log says `No place became free in time for the large answer`. When you raise the size limit of an answer, raise the
memory by the same factor.

When the heap runs out, the server ends with exit code 3, and the last line of its log is
`Terminating due to java.lang.OutOfMemoryError: Java heap space`. It needs more memory then.

## Proxies and gateways

- Forward `/mcp` and everything below `/.well-known/oauth-protected-resource`.
- When the public address has another path, such as `https://example.com/studio/mcp`, two rules are needed:
  - Pass `/studio/mcp` on as `/mcp`.
  - Pass `/.well-known/oauth-protected-resource/studio/mcp` on unchanged. The document that tells an app where to sign in
    stays at the root of the host.
- When you cannot add a rule at the root of the host, set `STUDIO_MCP_RESOURCE_METADATA_URL` to an address below your
  path, such as `https://example.com/studio/.well-known/oauth-protected-resource`. Pass its path on as
  `/.well-known/oauth-protected-resource`.
- A proxy that runs in a container cannot reach `127.0.0.1:8091`. Put it into the Docker network of this server and
  forward to `fluxgate-studio-mcp:8091`. The name works in a network of Compose or in one made with
  `docker network create`, but not in the default network of Docker. When you left out the line `--network`, make a
  network and start both containers in it.
- The server does not read `X-Forwarded-*` headers. Its public address comes from `STUDIO_MCP_PUBLIC_URL` alone.
- With `STUDIO_MCP_ALLOWED_HOSTS` the proxy has to pass on the `Host` header of the app. nginx sends the name behind
  `proxy_pass` instead, unless you add `proxy_set_header Host $http_host;`.
- An answer can take about 30 seconds when Keycloak and the Admin API are both slow. The usual time limit of 60 seconds
  in a proxy is enough.
- A gateway may decide by the headers `Mcp-Method` and `Mcp-Name`, because the server refuses a request whose headers
  differ from its body. Apps of the 2025 revisions do not send these headers, so a rule has to cover requests without them.
- Send health checks directly to the server, as `GET /actuator/health`. `HEAD` and `OPTIONS` get 401. Send no
  `Authorization` header, because a request with one takes one of the 200 places.

### An example for nginx

This is enough. The line `limit_conn_zone` belongs in the `http` block:

```nginx
limit_conn_zone $binary_remote_addr zone=mcp_clients:10m;

server {
    listen 443 ssl;
    server_name mcp.example.com;
    ssl_certificate     /etc/nginx/certs/server.crt;
    ssl_certificate_key /etc/nginx/certs/server.key;

    # Without this line nginx refuses a header line above 8 KB.
    large_client_header_buffers 4 16k;
    # More than 20 requests of one address at the same time get 429.
    limit_conn mcp_clients 20;
    limit_conn_status 429;

    location = /mcp {
        proxy_pass http://127.0.0.1:8091;
    }
    location /.well-known/oauth-protected-resource {
        proxy_pass http://127.0.0.1:8091;
    }
    location / {
        return 404;
    }
}
```

For `https://example.com/studio/mcp` add these lines to the `server` block of `example.com`, and keep `limit_conn_zone`:

```nginx
    large_client_header_buffers 4 16k;

    location = /studio/mcp {
        limit_conn mcp_clients 20;
        limit_conn_status 429;
        proxy_pass http://127.0.0.1:8091/mcp;
    }
    location = /.well-known/oauth-protected-resource/studio/mcp {
        proxy_pass http://127.0.0.1:8091;
    }
```

People behind one address share the limit of 20. Raise it when 429 appears in the access log.

## Certificates of your own authority

Java trusts only the public certificate authorities (CAs). When the certificate of Keycloak or of the Admin API comes from
a CA of your own company, the server refuses the connection. Put the certificate of that CA into a trust store. `keytool`
comes with Java:

```bash
keytool -importcert -noprompt -alias company -file company-ca.crt \
  -keystore truststore.p12 -storetype PKCS12 -storepass changeit
```

Then add two lines to the `docker run` command of this server. The [Keycloak setup](../../docker/keycloak-mcp-setup/README.md)
takes the same two lines:

```bash
  -v "$PWD/truststore.p12:/truststore.p12:ro" \
  -e JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=/truststore.p12 -Djavax.net.ssl.trustStorePassword=changeit" \
```

Every user must be able to read the file, because the containers do not run as root. Java does not say when it cannot
read the file. The log then looks as if there were no trust store. The trust store takes the place of the public
authorities, so it must hold every authority that is needed. Do not use `JAVA_OPTS` for these options. It holds the
memory settings of the image, and a value of your own replaces them.

## What the numbers mean

- Only decisions that a service recorded are counted. Services with the starter record them when
  `fluxgate.mongo.event-collection` is set, the Envoy authorization service does so by default. What an allow or deny
  list decides is never recorded.
- A request can lack the value that a rule counts by, such as a user id. It is counted as rejected when the service
  refuses such requests (`fluxgate.ratelimit.missing-key-behavior=REJECT`, the default of the Envoy authorization
  service). The ranking leaves requests without a user id out.
- A result shows at most 100 rule sets, 100 rules on a page, 50 entries of a ranking, 20 publications, and 32 tags and 32
  conditions of each kind for a rule. It says when something is left out.
- A published policy whose rules do not fit into one result shows the first ones only. There is no second page. Raise
  `STUDIO_MCP_MAX_RESULT_BYTES` when this happens.
- The tools describe a calendar quota the way the Redis limiter of FluxGate counts it, by the calendar and without
  `windowSeconds`. The in-memory limiter does the opposite: it uses `windowSeconds` and ignores the quota.
- A rule with the id `export` appears in the list and can be simulated, but it cannot be looked up by its id.
- The entries of a ranking have no fingerprint when the Admin API runs with `STUDIO_LIVE_ENABLED=false`. A new
  `STUDIO_LIVE_FINGERPRINT_SECRET` of the Admin API gives everybody a new fingerprint.

## More settings

The [README](../../fluxgate-studio-mcp/README.md#settings) lists the settings that most installations need. These are the
others. A time without a unit counts as seconds, and time limits go up to 60 seconds.

| Variable | Default | Meaning |
|----------|---------|---------|
| `STUDIO_MCP_UPSTREAM_CONNECT_TIMEOUT` | `2s` | Time limit for opening a connection to the Admin API |
| `STUDIO_MCP_UPSTREAM_TIMEOUT` | `8s` | Time limit for one call to the Admin API |
| `STUDIO_MCP_UPSTREAM_MAX_RESPONSE_BYTES` | `8388608` | Largest answer of the Admin API that is read |
| `STUDIO_MCP_EXCHANGE_CONNECT_TIMEOUT` | `2s` | Time limit for opening a connection to Keycloak |
| `STUDIO_MCP_EXCHANGE_READ_TIMEOUT` | `3s` | Time limit until Keycloak answers |
| `STUDIO_MCP_MAX_REQUEST_BYTES` | `262144` | Largest request that is read, 1024 or more. Above 2 MB the server needs more memory too |
| `STUDIO_MCP_CLOCK_SKEW` | `10s` | How much the clocks of Keycloak and of this server may differ, up to 5 minutes |
| `STUDIO_MCP_RESOURCE_METADATA_URL` | derived from the public address | Address of the document that tells an app where to sign in. The 401 answer names it |
| `STUDIO_MCP_CLIENT_ID` | `fluxgate-studio-mcp` | Client of this server in Keycloak |
| `STUDIO_MCP_REQUIRED_SCOPE` | `studio.read` | Scope that an app needs |
| `STUDIO_MCP_UPSTREAM_AUDIENCE` | `fluxgate-studio-admin-api` | Audience of the tokens for the Admin API |
| `STUDIO_MCP_UPSTREAM_ALLOWED_ROLES` | `user` | Realm roles that a token for the Admin API may carry. A token with any other role is not used. Do not add `admin` |
