# One shot setup of the Keycloak objects that the read only Studio MCP server needs.
# It runs inside the Keycloak image after Keycloak is healthy and talks to the admin interface with kcadm.sh.
# The stock realm file stays as it is. This script adds the MCP objects to the realm and brings them back
# to the wanted settings when they exist already, so it can run at every start of the stack.
# A second run changes nothing. Any failed step ends the script with an exit code other than zero.
#
# What a failed run leaves behind. A run that fails before the first object is written has changed
# nothing. That covers wrong inputs, a refused sign in, a Keycloak that is too old for the token
# exchange, a missing realm, a realm that lacks what the setup builds on, and a client of somebody
# else that has one of the names of the setup and a service account. A run that fails later, also at
# the role check at the end, has already created or changed objects. The next run that succeeds
# brings every object to the wanted settings.
#
# Roles, client scopes and mappers are told apart by their internal id, and a name is only compared
# in the JSON form that Keycloak prints. A role whose name holds a line break, a carriage return or
# a tab is taken off the scope of the objects of the setup like any other role.
#
# The role check at the end is an early warning and not the enforcement. It reads settings, mappers
# and example tokens and cannot see everything. The MCP server looks at the roles of every exchanged
# token by itself before it uses the token.
# Secrets come from the environment and are never printed.
set -u
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
. "$HERE/lib.sh"

JSON_DIR="${SETUP_JSON_DIR:-$HERE/json}"
MCP_PUBLIC_URL="${STUDIO_MCP_PUBLIC_URL:-http://localhost:8091/mcp}"
CONSOLE_URL="${STUDIO_CONSOLE_URL:-}"
HIDE_OFFLINE_ACCESS="${STUDIO_MCP_HIDE_OFFLINE_ACCESS:-true}"
# Keycloak answers a longer secret with an unknown error, and at that point most objects are written.
MAX_SECRET_LENGTH=255
CHANGES=0
UI_CLIENT_UUID=""
SCOPE_IDS=()
SCOPE_TEXTS=()
KEPT_ROLE_MAPPED="no"

# Checks the inputs before anything is sent to Keycloak.
check_inputs() {
  local pattern='^https?://[^[:space:]"\\?#]+$'
  [ -n "${STUDIO_MCP_CLIENT_SECRET:-}" ] || fail "the variable STUDIO_MCP_CLIENT_SECRET is not set. It is the secret of the client $MCP_SERVER_CLIENT_ID." 2
  json_escape "$STUDIO_MCP_CLIENT_SECRET" || fail "the value of STUDIO_MCP_CLIENT_SECRET contains a control character" 2
  SECRET_JSON="$RESULT"
  [ "${#STUDIO_MCP_CLIENT_SECRET}" -le "$MAX_SECRET_LENGTH" ] || fail "the value of STUDIO_MCP_CLIENT_SECRET is longer than $MAX_SECRET_LENGTH characters, and Keycloak stores no longer secret" 2
  [[ "$MCP_PUBLIC_URL" =~ $pattern ]] || fail "STUDIO_MCP_PUBLIC_URL must be an absolute http or https address without query and fragment" 2
  json_escape "$MCP_PUBLIC_URL" || fail "the value of STUDIO_MCP_PUBLIC_URL contains a control character" 2
  MCP_PUBLIC_URL_JSON="$RESULT"
  pattern='^https?://[A-Za-z0-9._-]+(:[0-9]+)?$'
  [ -z "$CONSOLE_URL" ] || [[ "$CONSOLE_URL" =~ $pattern ]] || fail "STUDIO_CONSOLE_URL must be an http or https address with a host name and perhaps a port, without anything behind them" 2
  local name
  for name in admin-api-client ui-client-audience-mapper studio-read-scope studio-read-resource-audience-mapper \
    studio-read-client-audience-mapper mcp-client studio-mcp-client; do
    [ -r "$JSON_DIR/$name.json" ] || fail "the file $JSON_DIR/$name.json is missing" 2
  done
  case "$STUDIO_MCP_CLIENT_SECRET" in
    *change-me*) log "WARNING the secret of $MCP_SERVER_CLIENT_ID is the development placeholder. Never use it outside a laptop." ;;
  esac
}

# Reads the client scopes of the realm into two lists that belong together, the ids and the names.
load_scopes() {
  kc "list the client scopes" get client-scopes -r "$KEYCLOAK_REALM" --fields id,name
  cp "$WORK/out" "$WORK/client-scopes"
  read_list "$WORK/client-scopes" name || fail "the list of client scopes of the realm $KEYCLOAK_REALM could not be read"
  SCOPE_IDS=(${LIST_IDS[@]+"${LIST_IDS[@]}"})
  SCOPE_TEXTS=(${LIST_TEXTS[@]+"${LIST_TEXTS[@]}"})
}

# Sets RESULT to the id of the client scope of the realm with the given name, or to nothing.
scope_id() {
  local wanted="$1" i
  RESULT=""
  for (( i = 0; i < ${#SCOPE_IDS[@]}; i++ )); do
    if [ "${SCOPE_TEXTS[i]}" = "$wanted" ]; then
      RESULT="${SCOPE_IDS[i]}"
      return 0
    fi
  done
  return 0
}

# Looks at what the setup builds on, before anything is written. A realm that lacks one of these
# things makes the run fail here, and then nothing has changed.
check_realm() {
  local name
  client_uuid "$UI_CLIENT_ID"
  UI_CLIENT_UUID="$RESULT"
  [ -n "$UI_CLIENT_UUID" ] || fail "the UI client $UI_CLIENT_ID does not exist in the realm $KEYCLOAK_REALM. Set STUDIO_UI_CLIENT_ID when it has another name."
  if ! load_allowed_role; then
    hide_secrets "$(head -n 5 "$WORK/err")" >&2
    fail "the realm role $ALLOWED_ROLE could not be read. The realm $KEYCLOAK_REALM must contain it."
  fi
  [ "$ALLOWED_ROLE_COMPOSITE" = "false" ] || fail "the realm role $ALLOWED_ROLE is a composite role. The exchanged token would carry more than the role $ALLOWED_ROLE. Make it a plain role again."
  for name in basic roles; do
    scope_id "$name"
    [ -n "$RESULT" ] || fail "the client scope $name does not exist in the realm $KEYCLOAK_REALM. The MCP clients build on the client scopes that Keycloak brings along."
  done
}

# A client with one of the names of the setup can be there before the first run, and the setup takes
# it over. When it has a service account, a program may sign in with it, and Keycloak deletes that
# account when the client is taken over. So the run stops before anything is written. A client that
# this setup made has the description of its file, and changes made to it by hand are taken back.
check_foreign_clients() {
  local file client_id description line
  for file in admin-api-client mcp-client studio-mcp-client; do
    client_id="$(sed -n 's/^  "clientId": "\(.*\)",$/\1/p' "$JSON_DIR/$file.json")"
    description="$(sed -n 's/^  "description": "\(.*\)",$/\1/p' "$JSON_DIR/$file.json")"
    [ -n "$client_id" ] && [ -n "$description" ] || fail "the file $JSON_DIR/$file.json has no client id or no description, or another form than the file that came with the setup. Keep one setting on each line and two blanks in front of it" 2
    client_uuid "$client_id"
    [ -n "$RESULT" ] || continue
    kc "read the client $client_id" get "clients/$RESULT" -r "$KEYCLOAK_REALM" --fields serviceAccountsEnabled --format csv --noquotes
    line="$(head -n 1 "$WORK/out")"
    case "${line%$'\r'}" in
      true) ;;
      false) continue ;;
      *) fail "Keycloak did not say whether the client $client_id has a service account. Nothing was changed." ;;
    esac
    kc "read the client $client_id" get "clients/$RESULT" -r "$KEYCLOAK_REALM" --fields description
    if ! grep -q -F "\"$description\"" "$WORK/out"; then
      fail "the client $client_id exists already. Going by its description, this setup did not make it, and it has a service account. A program may sign in with it, and this setup would delete that account. Give the program a client of its own, switch off Service account roles at the client $client_id and run the setup again. Nothing was changed."
    fi
  done
}

# Writes the current state of something to a file, one JSON line per row and sorted, so two states can be compared.
# Arguments are the target file and one or more addresses of the admin interface.
save_state() {
  local file="$1" path
  shift
  : > "$file.raw"
  for path in "$@"; do
    kc "read $path" get "$path" -r "$KEYCLOAK_REALM"
    cat "$WORK/out" >> "$file.raw"
  done
  sed 's/,$//' "$file.raw" | sort > "$file"
}

# Compares the state before and after a step and reports it.
report() {
  local what="$1" created="$2"
  if [ "$created" = "yes" ]; then
    CHANGES=$((CHANGES + 1))
    log "created   $what"
  elif [ "$(cat "$WORK/before")" = "$(cat "$WORK/after")" ]; then
    log "unchanged $what"
  else
    CHANGES=$((CHANGES + 1))
    log "updated   $what"
  fi
}

# Creates a client from a file or brings an existing client to the content of the file.
# Arguments are the client id and the file. Two variables then hold the internal id and whether the client is new.
apply_client() {
  local client_id="$1" file="$2"
  client_uuid "$client_id"
  CLIENT_UUID="$RESULT"
  if [ -z "$CLIENT_UUID" ]; then
    kc "create the client $client_id" create clients -r "$KEYCLOAK_REALM" -f "$file" -i
    CLIENT_UUID="$(head -n 1 "$WORK/out")"
    CLIENT_UUID="${CLIENT_UUID%$'\r'}"
    [ -n "$CLIENT_UUID" ] || fail "Keycloak returned no id for the new client $client_id"
    CLIENT_CREATED="yes"
  else
    CLIENT_CREATED="no"
  fi
  # Keycloak fills in values at a create call that an update call with the same file takes away again.
  # An empty root address, for example, gives a new client a redirect address. So a new client gets
  # the update call as well, and the first run already ends in the state that every later run keeps.
  kc "update the client $client_id" update "clients/$CLIENT_UUID" -r "$KEYCLOAK_REALM" -f "$file"
  check_client_settings "$client_id" "$file"
}

# Compares the settings that a client file names with what the server holds after the update. A client
# policy of the realm can change a client while it is written, and nobody would notice that otherwise.
# The server leaves out a setting that the file sets to an empty text. A text with other signs than
# the ones in the pattern is not compared, because the server may write it in another form.
check_client_settings() {
  local client_id="$1" file="$2" line start name value
  local pattern='^(  |    )"([A-Za-z0-9._]+)": (true|false|"[A-Za-z0-9 ,._:/*-]*"),?$'
  kc "read the client $client_id back" get "clients/$CLIENT_UUID" -r "$KEYCLOAK_REALM"
  while IFS= read -r line; do
    [[ "$line" =~ $pattern ]] || continue
    name="${BASH_REMATCH[2]}"
    value="${BASH_REMATCH[3]}"
    start="${BASH_REMATCH[1]}\"$name\" : "
    if grep -q -x -F -e "$start$value" -e "$start$value," "$WORK/out"; then continue; fi
    # The server leaves out some switches that are off, for example authorizationServicesEnabled.
    if [ "$value" = "false" ] && ! grep -q -F -e "$start" "$WORK/out"; then continue; fi
    if [ "$value" = '""' ]; then
      grep -q -F -e "$start" "$WORK/out" || continue
      fail "the client $client_id has a value for the setting $name, and this setup leaves that setting empty. A client policy of the realm $KEYCLOAK_REALM may set it."
    fi
    fail "the client $client_id does not keep the setting $name with the value $value. A client policy of the realm $KEYCLOAK_REALM may change it."
  done < "$file"
}

# Tells whether a word is one of the following arguments.
contains() {
  local needle="$1" item
  shift
  for item in "$@"; do
    [ "$item" = "$needle" ] && return 0
  done
  return 1
}

# Makes the default and optional client scopes of a client equal to two lists of names.
# Arguments are the internal id of the client, the wanted default scopes as one word list and the wanted optional scopes.
reconcile_client_scopes() {
  local cid="$1" kind i name
  local wanted_default=($2) wanted_optional=($3)
  for kind in default optional; do
    kc "read the $kind scopes of a client" get "clients/$cid/$kind-client-scopes" -r "$KEYCLOAK_REALM" --fields id,name
    cp "$WORK/out" "$WORK/current-$kind"
  done
  for kind in default optional; do
    read_list "$WORK/current-$kind" name || fail "the list of $kind client scopes of a client could not be read"
    for (( i = 0; i < ${#LIST_IDS[@]}; i++ )); do
      name="${LIST_TEXTS[i]}"
      if [ "$kind" = "default" ] && contains "$name" ${wanted_default[@]+"${wanted_default[@]}"}; then continue; fi
      if [ "$kind" = "optional" ] && contains "$name" ${wanted_optional[@]+"${wanted_optional[@]}"}; then continue; fi
      kc "remove the $kind scope $name from a client" delete "clients/$cid/$kind-client-scopes/${LIST_IDS[i]}" -r "$KEYCLOAK_REALM"
    done
  done
  for kind in default optional; do
    local wanted=()
    [ "$kind" = "default" ] && wanted=(${wanted_default[@]+"${wanted_default[@]}"})
    [ "$kind" = "optional" ] && wanted=(${wanted_optional[@]+"${wanted_optional[@]}"})
    read_list "$WORK/current-$kind" name || fail "the list of $kind client scopes of a client could not be read"
    for name in ${wanted[@]+"${wanted[@]}"}; do
      list_find "$name"
      [ -n "$RESULT" ] && continue
      scope_id "$name"
      [ -n "$RESULT" ] || fail "the client scope $name does not exist in the realm $KEYCLOAK_REALM"
      kc "add the $kind scope $name to a client" update "clients/$cid/$kind-client-scopes/$RESULT" \
        -r "$KEYCLOAK_REALM" -n -b '{}'
    done
  done
}

# Takes role mappings out of the scope of a client or of a client scope.
# Arguments are the address of the owner, a text that names the owner and the id of the one realm
# role that may stay, or nothing. Realm roles are told apart by their id and are removed in one
# call that names only ids, so the name of a role plays no part. Client roles are removed with the
# list that the server itself printed, because the server looks a client role up by its name.
# Afterwards a variable says whether the role that may stay was mapped before the call.
remove_scope_roles() {
  local owner="$1" owner_text="$2" keep="$3" i other body="" client_ids=()
  KEPT_ROLE_MAPPED="no"
  kc "read the realm roles mapped to the scope of $owner_text" get "$owner/scope-mappings/realm" -r "$KEYCLOAK_REALM" \
    --fields id --format csv --noquotes
  cp "$WORK/out" "$WORK/realm-mapping-ids"
  read_ids "$WORK/realm-mapping-ids" || fail "the realm roles mapped to the scope of $owner_text could not be read, one of them has an internal id that cannot be used"
  for (( i = 0; i < ${#LIST_IDS[@]}; i++ )); do
    if [ -n "$keep" ] && [ "${LIST_IDS[i]}" = "$keep" ]; then
      KEPT_ROLE_MAPPED="yes"
      continue
    fi
    body="$body${body:+,}{\"id\":\"${LIST_IDS[i]}\"}"
  done
  if [ -n "$body" ]; then
    kc "remove realm roles from the scope of $owner_text" delete "$owner/scope-mappings/realm" -r "$KEYCLOAK_REALM" -b "[$body]"
  fi

  kc "read all role mappings of the scope of $owner_text" get "$owner/scope-mappings" -r "$KEYCLOAK_REALM"
  if grep -q '"clientMappings"' "$WORK/out"; then
    kc "list the clients" get clients -r "$KEYCLOAK_REALM" --fields id --format csv --noquotes
    cp "$WORK/out" "$WORK/all-client-ids"
    read_ids "$WORK/all-client-ids" || fail "the list of clients could not be read, one of them has an internal id that cannot be used"
    client_ids=(${LIST_IDS[@]+"${LIST_IDS[@]}"})
    for other in ${client_ids[@]+"${client_ids[@]}"}; do
      kc "read the client roles mapped to the scope of $owner_text" get "$owner/scope-mappings/clients/$other" -r "$KEYCLOAK_REALM" \
        --fields id,name
      cp "$WORK/out" "$WORK/client-role-list"
      read_list "$WORK/client-role-list" name || fail "the client roles mapped to the scope of $owner_text could not be read"
      [ "${#LIST_IDS[@]}" = "0" ] && continue
      kc "remove client roles from the scope of $owner_text" delete "$owner/scope-mappings/clients/$other" -r "$KEYCLOAK_REALM" \
        -f "$WORK/client-role-list"
    done
  fi
}

# Reads the mappers below an address into the lists of ids and names. The arguments are the address
# of the owner and a text that names the owner.
load_mappers() {
  kc "list the mappers of $2" get "$1/protocol-mappers/models" -r "$KEYCLOAK_REALM" --fields id,name
  cp "$WORK/out" "$WORK/mapper-names"
  read_list "$WORK/mapper-names" name || fail "the list of mappers of $2 could not be read"
}

# Creates a protocol mapper below an address or brings the existing mapper of that name to the content of a file.
# Arguments are the address of the owner, the mapper name and the JSON content.
apply_mapper() {
  local owner="$1" name="$2" content="$3"
  load_mappers "$owner" "$owner"
  list_find "$name"
  if [ -z "$RESULT" ]; then
    kc_stdin "create the mapper $name" "$content" create "$owner/protocol-mappers/models" -r "$KEYCLOAK_REALM" -f -
  else
    kc_stdin "update the mapper $name" "$content" update "$owner/protocol-mappers/models/$RESULT" \
      -r "$KEYCLOAK_REALM" -f - -s "id=$RESULT"
  fi
}

# Step 1. The client that only names the audience of the Admin API.
step_admin_api_client() {
  client_uuid "$ADMIN_API_CLIENT_ID"
  if [ -n "$RESULT" ]; then save_state "$WORK/before" "clients/$RESULT" "clients/$RESULT/scope-mappings"; fi
  apply_client "$ADMIN_API_CLIENT_ID" "$JSON_DIR/admin-api-client.json"
  reconcile_client_scopes "$CLIENT_UUID" "" ""
  remove_scope_roles "clients/$CLIENT_UUID" "the client $ADMIN_API_CLIENT_ID" ""
  save_state "$WORK/after" "clients/$CLIENT_UUID" "clients/$CLIENT_UUID/scope-mappings"
  report "client $ADMIN_API_CLIENT_ID, bearer only audience of the Admin API" "$CLIENT_CREATED"
}

# Step 2. Tokens of the Studio UI name the Admin API as audience. The client scope of the MCP flow
# does not belong on the UI client, so it is taken off that client when someone put it there.
# This step touches nothing else of the UI client.
step_ui_client() {
  local name="studio-admin-api-audience" ui="$UI_CLIENT_UUID" mid content kind created="no"
  content="$(cat "$JSON_DIR/ui-client-audience-mapper.json")"
  load_mappers "clients/$ui" "the UI client"
  list_find "$name"
  mid="$RESULT"
  if [ -z "$mid" ]; then
    created="yes"
    kc_stdin "create the audience mapper on the UI client" "$content" create "clients/$ui/protocol-mappers/models" -r "$KEYCLOAK_REALM" -f -
  else
    save_state "$WORK/before" "clients/$ui/protocol-mappers/models/$mid" "clients/$ui/default-client-scopes" "clients/$ui/optional-client-scopes"
    kc_stdin "update the audience mapper on the UI client" "$content" update "clients/$ui/protocol-mappers/models/$mid" \
      -r "$KEYCLOAK_REALM" -f - -s "id=$mid"
  fi
  for kind in default optional; do
    kc "read the $kind scopes of the UI client" get "clients/$ui/$kind-client-scopes" -r "$KEYCLOAK_REALM" --fields id,name
    cp "$WORK/out" "$WORK/ui-scopes"
    read_list "$WORK/ui-scopes" name || fail "the list of $kind client scopes of the UI client could not be read"
    list_find "$READ_SCOPE"
    if [ -n "$RESULT" ]; then
      kc "take the client scope $READ_SCOPE off the UI client" delete "clients/$ui/$kind-client-scopes/$RESULT" -r "$KEYCLOAK_REALM"
    fi
  done
  if [ "$created" = "no" ]; then
    save_state "$WORK/after" "clients/$ui/protocol-mappers/models/$mid" "clients/$ui/default-client-scopes" "clients/$ui/optional-client-scopes"
  fi
  report "audience mapper on the UI client $UI_CLIENT_ID, and the client scope $READ_SCOPE is not on that client" "$created"
}

# Step 3. The Studio UI may bring people back to its address after the sign in. A realm that exists
# already does not read its file again, so a new address has to be added here. Every address that
# the client has stays.
step_ui_address() {
  local ui="$UI_CLIENT_UUID" back="\"$CONSOLE_URL/*\"" origin="\"$CONSOLE_URL\"" added=() value
  if [ -z "$CONSOLE_URL" ]; then
    log "skipped   address of the Studio UI, STUDIO_CONSOLE_URL is not set"
    return 0
  fi
  kc "read the addresses of the UI client" get "clients/$ui" -r "$KEYCLOAK_REALM" --fields redirectUris,webOrigins
  grep -q -F -e "$back" "$WORK/out" || added+=(-s "redirectUris+=$back")
  grep -q -F -e "$origin" "$WORK/out" || added+=(-s "webOrigins+=$origin")
  if [ "${#added[@]}" = "0" ]; then
    log "unchanged address $CONSOLE_URL on the UI client $UI_CLIENT_ID"
    return 0
  fi
  kc "add the address of the Studio UI to its client" update "clients/$ui" -r "$KEYCLOAK_REALM" "${added[@]}"
  kc "read the addresses of the UI client back" get "clients/$ui" -r "$KEYCLOAK_REALM" --fields redirectUris,webOrigins
  for value in "$back" "$origin"; do
    grep -q -F -e "$value" "$WORK/out" || fail "the UI client $UI_CLIENT_ID does not keep the address $CONSOLE_URL. A client policy of the realm $KEYCLOAK_REALM may change it."
  done
  CHANGES=$((CHANGES + 1))
  log "updated   address $CONSOLE_URL on the UI client $UI_CLIENT_ID"
}

# Step 4. The client scope that AI apps ask for. It carries the two audiences of the token for the MCP server.
# No role may be mapped to its scope, because Keycloak then gives the scope only to people who hold such a role.
step_read_scope() {
  local created="no" sid i template
  local wanted=(mcp-server-resource-audience mcp-server-client-audience)
  scope_id "$READ_SCOPE"
  sid="$RESULT"
  if [ -z "$sid" ]; then
    kc "create the client scope $READ_SCOPE" create client-scopes -r "$KEYCLOAK_REALM" -f "$JSON_DIR/studio-read-scope.json" -i
    sid="$(head -n 1 "$WORK/out")"
    sid="${sid%$'\r'}"
    [ -n "$sid" ] || fail "Keycloak returned no id for the new client scope $READ_SCOPE"
    created="yes"
    load_scopes
  else
    save_state "$WORK/before" "client-scopes/$sid" "client-scopes/$sid/scope-mappings"
  fi
  kc "update the client scope $READ_SCOPE" update "client-scopes/$sid" -r "$KEYCLOAK_REALM" -f "$JSON_DIR/studio-read-scope.json"
  template="$(cat "$JSON_DIR/studio-read-resource-audience-mapper.json")"
  apply_mapper "client-scopes/$sid" "mcp-server-resource-audience" "${template//@STUDIO_MCP_PUBLIC_URL@/$MCP_PUBLIC_URL_JSON}"
  apply_mapper "client-scopes/$sid" "mcp-server-client-audience" "$(cat "$JSON_DIR/studio-read-client-audience-mapper.json")"
  load_mappers "client-scopes/$sid" "the client scope $READ_SCOPE"
  for (( i = 0; i < ${#LIST_IDS[@]}; i++ )); do
    contains "${LIST_TEXTS[i]}" "${wanted[@]}" && continue
    kc "remove a mapper that does not belong to the client scope $READ_SCOPE" delete \
      "client-scopes/$sid/protocol-mappers/models/${LIST_IDS[i]}" -r "$KEYCLOAK_REALM"
  done
  remove_scope_roles "client-scopes/$sid" "the client scope $READ_SCOPE" ""
  save_state "$WORK/after" "client-scopes/$sid" "client-scopes/$sid/scope-mappings"
  report "client scope $READ_SCOPE with the audiences $MCP_PUBLIC_URL and $MCP_SERVER_CLIENT_ID" "$created"
}

# Step 5. The public client that AI apps use to sign a person in.
step_ai_app_client() {
  client_uuid "$AI_APP_CLIENT_ID"
  if [ -n "$RESULT" ]; then save_state "$WORK/before" "clients/$RESULT" "clients/$RESULT/scope-mappings"; fi
  apply_client "$AI_APP_CLIENT_ID" "$JSON_DIR/mcp-client.json"
  reconcile_client_scopes "$CLIENT_UUID" "basic" "$READ_SCOPE"
  remove_scope_roles "clients/$CLIENT_UUID" "the client $AI_APP_CLIENT_ID" ""
  save_state "$WORK/after" "clients/$CLIENT_UUID" "clients/$CLIENT_UUID/scope-mappings"
  report "client $AI_APP_CLIENT_ID, public client for AI apps" "$CLIENT_CREATED"
}

# Step 6. The confidential client of the MCP server. It may only exchange tokens and only pass on the role user.
step_mcp_server_client() {
  local line cid
  client_uuid "$MCP_SERVER_CLIENT_ID"
  if [ -n "$RESULT" ]; then save_state "$WORK/before" "clients/$RESULT" "clients/$RESULT/scope-mappings"; fi
  apply_client "$MCP_SERVER_CLIENT_ID" "$JSON_DIR/studio-mcp-client.json"
  cid="$CLIENT_UUID"
  reconcile_client_scopes "$cid" "basic roles" ""

  remove_scope_roles "clients/$cid" "the client $MCP_SERVER_CLIENT_ID" "$ALLOWED_ROLE_ID"
  if [ "$KEPT_ROLE_MAPPED" != "yes" ]; then
    kc "map the realm role $ALLOWED_ROLE to the scope of the client" create "clients/$cid/scope-mappings/realm" -r "$KEYCLOAK_REALM" \
      -b "[{\"id\":\"$ALLOWED_ROLE_ID\",\"name\":\"$ALLOWED_ROLE\"}]"
  fi

  kc "read the secret of the client" get "clients/$cid/client-secret" -r "$KEYCLOAK_REALM" --fields value --format csv --noquotes
  line="$(head -n 1 "$WORK/out")"
  : > "$WORK/out"
  if [ "${line%$'\r'}" != "$STUDIO_MCP_CLIENT_SECRET" ]; then
    kc_stdin "set the secret of the client" "{\"secret\":\"$SECRET_JSON\"}" update "clients/$cid" -r "$KEYCLOAK_REALM" -m -f -
  fi
  line=""

  save_state "$WORK/after" "clients/$cid" "clients/$cid/scope-mappings"
  report "client $MCP_SERVER_CLIENT_ID, token exchange only, role $ALLOWED_ROLE only, secret from the environment" "$CLIENT_CREATED"
}

# Step 7. AI apps add every scope that the metadata lists. They must not see the offline scope there.
step_hide_offline_access() {
  local sid
  if [ "$HIDE_OFFLINE_ACCESS" != "true" ]; then
    log "skipped   client scope offline_access, STUDIO_MCP_HIDE_OFFLINE_ACCESS is not true"
    return 0
  fi
  scope_id "offline_access"
  sid="$RESULT"
  if [ -z "$sid" ]; then
    log "skipped   client scope offline_access, the realm has no such scope"
    return 0
  fi
  save_state "$WORK/before" "client-scopes/$sid"
  kc "hide the client scope offline_access from the metadata" update "client-scopes/$sid" -r "$KEYCLOAK_REALM" \
    -s 'attributes."include.in.openid.provider.metadata"=false'
  save_state "$WORK/after" "client-scopes/$sid"
  report "client scope offline_access, hidden from the provider metadata" "no"
}

# Step 8. The role check. The setup only counts as done when the check finds no way for a role other
# than the role user into the exchanged token. The objects above are written before this check runs.
step_role_check() {
  client_uuid "$MCP_SERVER_CLIENT_ID"
  check_role_paths "$RESULT"
  if [ "$ROLE_PROBLEMS" != "0" ]; then
    fail "role check failed with $ROLE_PROBLEMS findings. The MCP server must not start with this realm. Correct what the findings above name and run the setup again."
  fi
  log "checked   no way found for a role other than $ALLOWED_ROLE into a token exchanged by $MCP_SERVER_CLIENT_ID. Looked at the settings, $MAPPERS_SEEN mappers and example tokens of $TOKENS_BUILT users."
}

log "setup of the MCP objects in the realm $KEYCLOAK_REALM at $KEYCLOAK_URL starts"
check_inputs
kc_login
check_server_version
kc_wait_realm
load_scopes
check_realm
check_foreign_clients
step_admin_api_client
step_ui_client
step_ui_address
step_read_scope
step_ai_app_client
step_mcp_server_client
step_hide_offline_access
step_role_check
log "setup finished, objects created or changed in this run, $CHANGES"
exit 0
