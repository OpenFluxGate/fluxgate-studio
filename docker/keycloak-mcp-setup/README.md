# Keycloak setup for the Studio MCP server

[한국어](README.ko.md)

Adds what the [Studio MCP server](../../fluxgate-studio-mcp/README.md) needs to the realm of Studio, so that people can
sign in from AI apps. `docker-compose.mcp.yml` runs this setup at every start. For a Keycloak of your own you run it
once by hand.

Keycloak 26.2 or newer is required. The setup was tested with 26.4.7 and 26.8.4.

## What it adds

| Object | Purpose |
|--------|---------|
| Client `fluxgate-mcp-client` | AI apps sign people in with it. It has no secret, asks each person for consent once and returns only to `localhost` or `127.0.0.1` |
| Client `fluxgate-studio-mcp` | The MCP server exchanges tokens with it. It has a secret and passes on the role `user` only |
| Client `fluxgate-studio-admin-api` | Names the Admin API as the audience of a token. Nobody can sign in with it |
| Client scope `studio.read` | What a person allows an AI app to do |

It changes up to three things that exist already:

- The client `fluxgate-studio` of the Studio UI gets the mapper `studio-admin-api-audience`. With it the Admin API can
  check the audience of a token.
- The client scope `offline_access` no longer appears in the public metadata of the realm. An AI app that sees it there
  may ask for it, but the client `fluxgate-mcp-client` does not have it, so Keycloak would refuse the sign in with
  `invalid_scope`. `STUDIO_MCP_HIDE_OFFLINE_ACCESS=false` leaves the scope visible. Such apps then cannot sign in.
- With `STUDIO_CONSOLE_URL` the client `fluxgate-studio` also accepts sign ins that come back to this address. The
  addresses that it accepts already stay. The Compose stack needs this, because Studio has another address there than
  in the stock stack. Without the variable the setup leaves the addresses alone.

The tokens for the MCP server are always signed with RS256, because it accepts no other algorithm. When the realm has no
active RSA key for RS256, Keycloak itself adds one named `fallback-RS256` at the first sign in from an AI app. All other
clients keep their algorithm.

When the realm already has a client with one of the names above, or a client scope `studio.read`, the setup takes it
over, and the settings in `json/` replace its own. The client `fluxgate-studio-admin-api` can be there already when
somebody made it as the audience of the Admin API. When one of these clients has a service account, a program may sign in
with it, so the setup stops before it changes anything. Give that program a client of its own, switch off
`Service account roles` on the old one and run the setup again.

People, roles and all other clients stay untouched.

## Run it on your own Keycloak

Create a secret for the MCP server and store it in a safe place. The MCP server needs the same value later.

```bash
export STUDIO_MCP_CLIENT_SECRET="$(openssl rand -hex 32)"
```

Enter the password of a Keycloak administrator without showing it:

```bash
read -rs KC_BOOTSTRAP_ADMIN_PASSWORD && export KC_BOOTSTRAP_ADMIN_PASSWORD
```

An account that is not an administrator of the whole server needs the roles `manage-realm`, `manage-clients` and
`view-users` for this realm. When the account belongs to the realm itself, add `-e KEYCLOAK_ADMIN_REALM=fluxgate` to the
command below.

Then run the setup from the root of this repository. Replace the two addresses, the realm and the account:

```bash
docker run --rm \
  -v "$PWD/docker/keycloak-mcp-setup:/opt/fluxgate/keycloak-mcp-setup:ro" \
  -e KEYCLOAK_URL=https://keycloak.example.com \
  -e KEYCLOAK_REALM=fluxgate \
  -e STUDIO_MCP_PUBLIC_URL=https://mcp.example.com/mcp \
  -e STUDIO_MCP_CLIENT_SECRET \
  -e KC_BOOTSTRAP_ADMIN_USERNAME=admin \
  -e KC_BOOTSTRAP_ADMIN_PASSWORD \
  --entrypoint /bin/bash \
  quay.io/keycloak/keycloak:26.8.4 \
  /opt/fluxgate/keycloak-mcp-setup/setup.sh
```

When the certificate of Keycloak comes from an authority of your own company, the command needs
[two more lines for a trust store](../../docs/operations/studio-mcp.md#certificates-of-your-own-authority).

The output says for every object whether it was created, updated or left unchanged. Exit code 0 means that everything
is in place. With exit code 1 or 2 the last lines say what is wrong.

The setup can run again at any time, for example after a new secret or a new public address. It then brings the settings
that `json/` names back to the values in these files, so changes made by hand to them are lost. It also removes mappers
and role mappings that somebody added to its clients or to `studio.read`, takes `studio.read` off the client of the
Studio UI, and hides `offline_access` again. Other settings that `json/` does not name, such as a logo, stay as they are.

The setup checks its inputs, the sign in, the version of Keycloak and the realm before it changes anything. When it stops
there, nothing was changed. When it stops later, some objects are there already. In both cases fix the cause and run it
again.

A client policy of the realm can still keep people out after the setup has finished. The setup notices a policy that
changes its clients, but not one that acts only when somebody signs in or a token is exchanged. Examples are policies
for lightweight access tokens or for confidential clients only. Such a policy must not apply to `fluxgate-mcp-client`
and `fluxgate-studio-mcp`.

## The role check

The MCP server must never get more rights than a viewer. The setup therefore ends with a check that a token for the
Admin API can carry the role `user` and no other role. When the check finds a way around that, the setup fails and
names the cause. The usual causes are:

- The realm role `user` contains other roles.
- Someone added a mapper to the client scopes `basic` or `roles`, for example one that puts the groups of a person into
  every token. Put such a mapper on the clients that need it instead. It also makes tokens long, and the Admin API
  refuses request headers above 8 KB.

To run only the check in the Compose stack:

```bash
docker compose -f docker-compose.yml -f docker-compose.mcp.yml run --rm --no-deps \
  --entrypoint /bin/bash keycloak-mcp-setup /opt/fluxgate/keycloak-mcp-setup/check-token-b-roles.sh
```

On a Keycloak of your own, run the `docker run` command above with `check-token-b-roles.sh` in place of `setup.sh`.

The check reads settings and example tokens, so it cannot see every case. The MCP server looks at every token by itself
and refuses one that carries another role.

## Settings

| Variable | Default | Meaning |
|----------|---------|---------|
| `STUDIO_MCP_CLIENT_SECRET` | none, required | Secret of the client `fluxgate-studio-mcp`, at most 255 characters |
| `KC_BOOTSTRAP_ADMIN_USERNAME`, `KC_BOOTSTRAP_ADMIN_PASSWORD` | none, required | Administrator that makes the changes |
| `STUDIO_MCP_PUBLIC_URL` | `http://localhost:8091/mcp` | Address that AI apps use. The MCP server needs exactly the same text |
| `KEYCLOAK_URL` | `http://keycloak:8080` | Address of Keycloak |
| `KEYCLOAK_REALM` | `fluxgate` | Realm of Studio |
| `KEYCLOAK_ADMIN_REALM` | `master` | Realm of the administrator |
| `STUDIO_UI_CLIENT_ID` | `fluxgate-studio` | Client of the Studio UI |
| `STUDIO_CONSOLE_URL` | none | Address of the Studio UI that its client should accept as well, for example `https://studio.example.com`, without a slash at the end |
| `STUDIO_MCP_HIDE_OFFLINE_ACCESS` | `true` | `false` leaves the client scope `offline_access` untouched |
| `KEYCLOAK_WAIT_SECONDS` | `120` | How long to wait for Keycloak |
| `CHECK_CLIENT_ROLES` | `true` | `false` skips the search for client roles in the settings of `fluxgate-studio-mcp`, which takes long in a realm with many clients. The example tokens are still looked at |
| `ROLE_CHECK_USERS_PER_ROLE`, `ROLE_CHECK_MAX_USERS` | `20`, `100` | How many users the role check looks at, per role and in all |

In the Compose stack only `STUDIO_MCP_CLIENT_SECRET` and `STUDIO_MCP_PUBLIC_URL` are taken from your shell. Add any other
variable under `environment` of the service `keycloak-mcp-setup` in `docker-compose.mcp.yml`.

## Take it out again

Stop the MCP server, then delete the clients `fluxgate-mcp-client` and `fluxgate-studio-mcp` and the client scope
`studio.read` in the Keycloak console. Keep the client `fluxgate-studio-admin-api` and the mapper on the Studio UI client.
The Admin API needs them to check its tokens.

The client scope `offline_access` stays hidden. Switch on `Include in OpenID Provider Metadata` in its settings when it
should be visible again.
