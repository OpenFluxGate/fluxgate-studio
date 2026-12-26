# Shared functions of the setup script and of the role check. Source this file, do not run it.
# Everything goes through kcadm.sh of the Keycloak distribution. Besides bash only core utilities are used,
# because the Keycloak image has no curl and no jq.
# Secrets are read from the environment and are never printed.
#
# Roles, clients, client scopes and mappers are told apart by their internal id. Lists are read in
# the JSON form that kcadm.sh prints, with one field on each line. Keycloak writes a control
# character in a name as an escape there, so a name with a line break, a carriage return or a tab
# never spans two lines and is never read as another name. A name is compared as that JSON text.

KCADM="${KCADM:-/opt/keycloak/bin/kcadm.sh}"
KEYCLOAK_URL="${KEYCLOAK_URL:-http://keycloak:8080}"
KEYCLOAK_REALM="${KEYCLOAK_REALM:-fluxgate}"
KEYCLOAK_ADMIN_REALM="${KEYCLOAK_ADMIN_REALM:-master}"
KEYCLOAK_WAIT_SECONDS="${KEYCLOAK_WAIT_SECONDS:-120}"

UI_CLIENT_ID="${STUDIO_UI_CLIENT_ID:-fluxgate-studio}"
ADMIN_API_CLIENT_ID="fluxgate-studio-admin-api"
AI_APP_CLIENT_ID="fluxgate-mcp-client"
MCP_SERVER_CLIENT_ID="fluxgate-studio-mcp"
READ_SCOPE="studio.read"
ALLOWED_ROLE="user"
ALLOWED_ROLE_ID=""

# The oldest Keycloak with the token exchange that the MCP server uses.
MIN_SERVER_MAJOR=26
MIN_SERVER_MINOR=2

# How many users the role check asks an example token for. The first number is per realm role,
# the second one is for the whole run.
ROLE_CHECK_USERS_PER_ROLE="${ROLE_CHECK_USERS_PER_ROLE:-20}"
ROLE_CHECK_MAX_USERS="${ROLE_CHECK_MAX_USERS:-100}"

# How many composite roles the role check opens at most in one run when it looks for the object
# that brings a role into the scope.
ROLE_CHECK_MAX_COMPOSITES=40

# Settings of a mapper that only say which kind of token gets the claim. They never decide where roles go.
# The short list of expected mappers asks for a value of one of them where the token needs the claim.
MAPPER_TOGGLES="access.token.claim id.token.claim userinfo.token.claim introspection.token.claim lightweight.claim"

# Newer bash versions would treat an ampersand in a replacement text as a back reference.
shopt -u patsub_replacement 2>/dev/null || true

WORK="$(mktemp -d)"
chmod 700 "$WORK"
trap 'rm -rf "$WORK"' EXIT
# Bash runs a trap only between two calls. So every call runs in the background and bash waits for it,
# and an interrupt ends the script at once, also when the server does not answer.
trap 'exit 130' INT
KC_CONFIG="$WORK/kcadm.config"
RESULT=""

log() {
  printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*"
}

# Prints an error and ends the script. The second argument is the exit code.
# Without it the code comes from a variable that a script may set, and is 1 otherwise.
fail() {
  log "ERROR $1" >&2
  exit "${2:-${FAIL_CODE:-1}}"
}

# Removes secret values from a text before it is printed. Very short values cannot be told apart from normal words.
hide_secrets() {
  local text="$1" value
  for value in "${KC_BOOTSTRAP_ADMIN_PASSWORD:-}" "${STUDIO_MCP_CLIENT_SECRET:-}"; do
    if [ "${#value}" -ge 8 ]; then
      text="${text//"$value"/hidden}"
    fi
  done
  printf '%s\n' "$text"
}

# Runs kcadm.sh once. Output and errors go to files in the private work directory. Returns the exit code.
# With a limit the call ends after that many seconds, also when the server takes the connection and never answers.
kc_try() {
  local limit=()
  if [ -n "${call_limit:-}" ] && timeout --foreground 1 true 2> /dev/null; then
    limit=(timeout --foreground "$call_limit")
  fi
  ${limit[@]+"${limit[@]}"} "$KCADM" "$@" --config "$KC_CONFIG" > "$WORK/out" 2> "$WORK/err" < /dev/null &
  wait "$!"
}

# Prints why the last kcadm.sh call failed and ends the script.
kc_failed() {
  log "ERROR step failed, $1" >&2
  hide_secrets "$(head -n 12 "$WORK/err")" >&2
  exit "${FAIL_CODE:-1}"
}

# Runs kcadm.sh and ends the script when it fails. The first argument names the step for the error message.
kc() {
  local what="$1"
  shift
  kc_try "$@" || kc_failed "$what"
}

# Same as the function before, but the second argument is sent to kcadm.sh on standard input.
# This keeps secret content away from the command line.
kc_stdin() {
  local what="$1" content="$2"
  shift 2
  printf '%s' "$content" | "$KCADM" "$@" --config "$KC_CONFIG" > "$WORK/out" 2> "$WORK/err" &
  wait "$!" || kc_failed "$what"
}

# Escapes a text for use inside a JSON string. Sets RESULT. Fails for control characters.
json_escape() {
  local text="$1"
  case "$text" in
    *[[:cntrl:]]*) return 1 ;;
  esac
  text="${text//\\/\\\\}"
  text="${text//\"/\\\"}"
  RESULT="$text"
}

# Turns a JSON text as Keycloak prints it back into the real text. Sets RESULT. A second variable
# says whether the real text holds a control character. Returns 1 when the text holds an escape
# that cannot be put into a shell text, and then nothing is known about the real text.
json_decode() {
  local text="$1" out="" part hex code
  JSON_CONTROL="no"
  while [ -n "$text" ]; do
    case "$text" in
      '\"'*) out="$out\""; text="${text:2}" ;;
      '\\'*) out="$out\\"; text="${text:2}" ;;
      '\/'*) out="$out/"; text="${text:2}" ;;
      '\n'*) out="$out"$'\n'; text="${text:2}" ;;
      '\r'*) out="$out"$'\r'; text="${text:2}" ;;
      '\t'*) out="$out"$'\t'; text="${text:2}" ;;
      '\b'*) out="$out"$'\b'; text="${text:2}" ;;
      '\f'*) out="$out"$'\f'; text="${text:2}" ;;
      '\u0000'*) return 1 ;;
      '\u00'[01][0-9A-Fa-f]*)
        hex="${text:4:2}"
        printf -v part "\\x$hex"
        out="$out$part"
        text="${text:6}"
        ;;
      '\u'[dD][89abAB][0-9A-Fa-f][0-9A-Fa-f]'\u'[dD][c-fC-F][0-9A-Fa-f][0-9A-Fa-f]*)
        # Keycloak writes a character outside the basic plane as two escapes. Both together give four bytes.
        code=$(( 0x10000 + ((0x${text:2:4} - 0xD800) << 10) + (0x${text:8:4} - 0xDC00) ))
        printf -v part '\\x%x\\x%x\\x%x\\x%x' "$(( 0xF0 | code >> 18 ))" "$(( 0x80 | (code >> 12 & 0x3F) ))" \
          "$(( 0x80 | (code >> 6 & 0x3F) ))" "$(( 0x80 | (code & 0x3F) ))"
        printf -v part "$part"
        out="$out$part"
        text="${text:12}"
        ;;
      '\'*) return 1 ;;
      *)
        part="${text%%\\*}"
        out="$out$part"
        text="${text:${#part}}"
        ;;
    esac
  done
  case "$out" in
    *[[:cntrl:]]*) JSON_CONTROL="yes" ;;
  esac
  RESULT="$out"
  return 0
}

# Encodes a text so that it can be one part of an address of the admin interface. Sets RESULT.
# Works on single bytes, so names in any language come out right.
url_encode() {
  local LC_ALL=C
  local text="$1" out="" ch code i
  for (( i = 0; i < ${#text}; i++ )); do
    ch="${text:i:1}"
    case "$ch" in
      [A-Za-z0-9._~-]) out="$out$ch" ;;
      *)
        printf -v code '%d' "'$ch"
        printf -v ch '%%%02X' "$(( code & 255 ))"
        out="$out$ch"
        ;;
    esac
  done
  RESULT="$out"
}

# Tells whether a text looks like an internal id of Keycloak. Such an id goes into an address as it is.
plain_id() {
  local pattern='^[A-Za-z0-9_-]{1,64}$'
  [[ "$1" =~ $pattern ]]
}

# Checks the settings that must be whole numbers. Both scripts do this before anything is sent to Keycloak.
# Only the plain digits count, whatever the language settings are. Zeros in front are taken away, so
# a limit of 00 is the same as a limit of 0.
check_numbers() {
  local LC_ALL=C
  local name number='^[0-9]{1,6}$'
  for name in KEYCLOAK_WAIT_SECONDS ROLE_CHECK_USERS_PER_ROLE ROLE_CHECK_MAX_USERS; do
    [[ "${!name}" =~ $number ]] || fail "$name must be a whole number of at most six digits" 2
    printf -v "$name" '%d' "$(( 10#${!name} ))"
  done
  case "${CHECK_CLIENT_ROLES:-true}" in
    true|false) ;;
    *) fail "CHECK_CLIENT_ROLES must be true or false" 2 ;;
  esac
}

# Signs in with the bootstrap admin. Waits while Keycloak is not reachable, gives up at once on a refused account.
kc_login() {
  check_numbers
  [ -n "${KC_BOOTSTRAP_ADMIN_USERNAME:-}" ] || fail "the variable KC_BOOTSTRAP_ADMIN_USERNAME is not set" 2
  [ -n "${KC_BOOTSTRAP_ADMIN_PASSWORD:-}" ] || fail "the variable KC_BOOTSTRAP_ADMIN_PASSWORD is not set" 2
  [ -x "$KCADM" ] || fail "kcadm.sh was not found at $KCADM" 2
  local deadline=$(( $(date +%s) + 10#$KEYCLOAK_WAIT_SECONDS )) left
  while :; do
    left=$(( deadline - $(date +%s) ))
    [ "$left" -ge 10 ] || left=10
    if call_limit="$left" KC_CLI_PASSWORD="$KC_BOOTSTRAP_ADMIN_PASSWORD" kc_try config credentials \
      --server "$KEYCLOAK_URL" --realm "$KEYCLOAK_ADMIN_REALM" --user "$KC_BOOTSTRAP_ADMIN_USERNAME"; then
      break
    fi
    if grep -q -i -E 'invalid_grant|invalid user credentials|invalid_client|unauthorized_client' "$WORK/err"; then
      hide_secrets "$(head -n 5 "$WORK/err")" >&2
      fail "Keycloak refused the admin account. Check KC_BOOTSTRAP_ADMIN_USERNAME and KC_BOOTSTRAP_ADMIN_PASSWORD. An existing data volume keeps the account of its first start."
    fi
    if [ "$(date +%s)" -ge "$deadline" ]; then
      hide_secrets "$(head -n 5 "$WORK/err")" >&2
      fail "no sign in at $KEYCLOAK_URL within $KEYCLOAK_WAIT_SECONDS seconds"
    fi
    sleep 2
  done
  log "signed in at $KEYCLOAK_URL as an administrator of the realm $KEYCLOAK_ADMIN_REALM"
}

# Reads the version of the server and ends the script when the server is older than the first
# version with the token exchange that the MCP server uses. Nothing was written at that point.
# An older server would take every object of the setup and then refuse the exchange itself.
check_server_version() {
  local version shape='^([0-9]{1,4})\.([0-9]{1,4})([.-][0-9A-Za-z.-]{0,40})?$'
  if ! kc_try get serverinfo --fields 'systemInfo(version)' --format csv --noquotes; then
    hide_secrets "$(head -n 5 "$WORK/err")" >&2
    fail "the version of the Keycloak server at $KEYCLOAK_URL could not be read. Nothing was written."
  fi
  version="$(head -n 1 "$WORK/out")"
  if [ -z "$version" ]; then
    # A newer server shows its version to some administrators only. Its public metadata tells everybody
    # whether it offers the token exchange.
    kc "read the public metadata of the realm $KEYCLOAK_ADMIN_REALM" get "${KEYCLOAK_URL%/}/realms/$KEYCLOAK_ADMIN_REALM/.well-known/openid-configuration"
    grep -q '"urn:ietf:params:oauth:grant-type:token-exchange"' "$WORK/out" \
      || fail "the Keycloak server at $KEYCLOAK_URL does not show its version to this administrator, and its public metadata does not list the token exchange. The MCP server needs Keycloak $MIN_SERVER_MAJOR.$MIN_SERVER_MINOR or newer. Nothing was written."
    log "the Keycloak server does not show its version to this administrator, but its public metadata lists the token exchange"
    return 0
  fi
  if ! [[ "$version" =~ $shape ]]; then
    fail "the Keycloak server at $KEYCLOAK_URL did not name a version that can be read. Nothing was written."
  fi
  if [ "$(( 10#${BASH_REMATCH[1]} ))" -lt "$MIN_SERVER_MAJOR" ] || { [ "$(( 10#${BASH_REMATCH[1]} ))" -eq "$MIN_SERVER_MAJOR" ] && [ "$(( 10#${BASH_REMATCH[2]} ))" -lt "$MIN_SERVER_MINOR" ]; }; then
    fail "the Keycloak server at $KEYCLOAK_URL has the version $version. The token exchange that the MCP server uses needs Keycloak $MIN_SERVER_MAJOR.$MIN_SERVER_MINOR or newer. Nothing was written."
  fi
  log "the Keycloak server has the version $version"
}

# Waits until the realm exists.
kc_wait_realm() {
  local deadline=$(( $(date +%s) + 10#$KEYCLOAK_WAIT_SECONDS ))
  until kc_try get "realms/$KEYCLOAK_REALM" --fields realm --format csv --noquotes; do
    if [ "$(date +%s)" -ge "$deadline" ]; then
      hide_secrets "$(head -n 5 "$WORK/err")" >&2
      fail "the realm $KEYCLOAK_REALM did not appear within $KEYCLOAK_WAIT_SECONDS seconds. Keycloak imports the realm file only at its first start."
    fi
    sleep 2
  done
  log "the realm $KEYCLOAK_REALM is there"
}

# Reads a list that kcadm.sh printed as JSON, one object per entry and one field per line.
# The arguments are the file and the name of the field that names an entry. That is the word name
# for roles, client scopes and mappers and the word clientId for clients. The list must have been
# asked for with the fields id and that field, and may hold the field composite as well.
# Fills three lists that belong together. They hold the ids, the names as JSON text and the word
# true for a composite role. Returns 1 when the file does not look like such a list, also when an
# id is not a plain internal id. Then nothing is known and the caller has to say so.
read_list() {
  local file="$1" field="${2:-name}" line id="" text="" composite="" have_text="no" state="start"
  local id_line='^  "id" : "([A-Za-z0-9_-]{1,64})",?$'
  local name_line='^  "name" : "(([^"\\]|\\.)*)",?$'
  local client_line='^  "clientId" : "(([^"\\]|\\.)*)",?$'
  local composite_line='^  "composite" : (true|false),?$'
  LIST_IDS=()
  LIST_TEXTS=()
  LIST_COMPOSITE=()
  while IFS= read -r line || [ -n "$line" ]; do
    case "$state" in
      start)
        if [ "$line" = "[ ]" ]; then
          state="end"
        elif [ "$line" = "[ {" ]; then
          state="entry"
        else
          return 1
        fi
        ;;
      entry)
        if [[ "$line" =~ $id_line ]]; then
          [ -z "$id" ] || return 1
          id="${BASH_REMATCH[1]}"
        elif [ "$field" = "name" ] && [[ "$line" =~ $name_line ]]; then
          [ "$have_text" = "no" ] || return 1
          text="${BASH_REMATCH[1]}"
          have_text="yes"
        elif [ "$field" = "clientId" ] && [[ "$line" =~ $client_line ]]; then
          [ "$have_text" = "no" ] || return 1
          text="${BASH_REMATCH[1]}"
          have_text="yes"
        elif [[ "$line" =~ $composite_line ]]; then
          composite="${BASH_REMATCH[1]}"
        elif [ "$line" = "}, {" ] || [ "$line" = "} ]" ]; then
          if [ -z "$id" ] || [ "$have_text" = "no" ]; then
            return 1
          fi
          LIST_IDS+=("$id")
          LIST_TEXTS+=("$text")
          LIST_COMPOSITE+=("$composite")
          id=""
          text=""
          composite=""
          have_text="no"
          [ "$line" = "} ]" ] && state="end"
        else
          return 1
        fi
        ;;
      end)
        [ -n "$line" ] && return 1
        ;;
    esac
  done < "$file"
  [ "$state" = "end" ]
}

# Looks for a name in the lists that the function before filled. The name is compared as JSON
# text, so only a name without any escape can match a plain word. Sets RESULT to the id or to nothing.
list_find() {
  local wanted="$1" i
  RESULT=""
  for (( i = 0; i < ${#LIST_IDS[@]}; i++ )); do
    if [ "${LIST_TEXTS[i]}" = "$wanted" ]; then
      RESULT="${LIST_IDS[i]}"
      return 0
    fi
  done
  return 0
}

# Reads a list of ids that kcadm.sh printed with one id on each line. The argument is the file.
# Fills the list of ids. Returns 1 when a line is not a plain internal id.
read_ids() {
  local file="$1" line
  LIST_IDS=()
  while IFS= read -r line || [ -n "$line" ]; do
    plain_id "$line" || return 1
    LIST_IDS+=("$line")
  done < "$file"
  return 0
}

# Sets RESULT to the internal id of a client or to nothing.
client_uuid() {
  kc "look up the client $1" get clients -r "$KEYCLOAK_REALM" -q "clientId=$1" --fields id --format csv --noquotes
  RESULT="$(head -n 1 "$WORK/out")"
  RESULT="${RESULT%$'\r'}"
}

# Reads the internal id of the one realm role that an exchanged token may carry, and whether that
# role is a composite role. Returns 1 when the realm has no such role or its id cannot be used.
load_allowed_role() {
  local line
  ALLOWED_ROLE_ID=""
  ALLOWED_ROLE_COMPOSITE=""
  url_encode "$ALLOWED_ROLE"
  kc_try get "roles/$RESULT" -r "$KEYCLOAK_REALM" --fields id,composite --format csv --noquotes || return 1
  line="$(head -n 1 "$WORK/out")"
  plain_id "${line%%,*}" || return 1
  ALLOWED_ROLE_ID="${line%%,*}"
  ALLOWED_ROLE_COMPOSITE="${line#*,}"
  return 0
}

# Counts one finding of the role check and prints it.
finding() {
  ROLE_PROBLEMS=$((ROLE_PROBLEMS + 1))
  log "FINDING $1"
}

# Tells whether a name is made of plain letters, digits, single spaces and a few signs. It looks at
# single bytes, whatever the language settings are, so a letter that only looks like a plain one
# never passes.
plain_name() {
  local LC_ALL=C
  local pattern='^[A-Za-z0-9._:@/-]+( [A-Za-z0-9._:@/-]+)*$'
  [[ "$1" =~ $pattern ]]
}

# Tells whether a name needs more than itself to be recognised by a person. The argument is the name
# as JSON text. A plain name returns 1. Every other name returns 0 and sets RESULT to the words that
# say what is odd about it. That covers a name with a control character, a space at its end or a
# letter that only looks like another one. Such a name is never printed as it is, only as JSON text,
# and the caller adds the id.
odd_name() {
  local text="$1"
  plain_name "$text" && return 1
  if json_decode "$text" && [ "$JSON_CONTROL" = "no" ] && [ -n "$RESULT" ]; then
    RESULT="holds unusual characters and reads \"$text\" as JSON text"
  else
    RESULT="is empty or holds a control character and reads \"$text\" as JSON text"
  fi
  return 0
}

# Says how a role is named in a finding. The arguments are the words that say what kind of role it
# is, its id and its name as JSON text. Sets RESULT.
role_words() {
  local kind="$1" id="$2" text="$3"
  if odd_name "$text"; then
    RESULT="a $kind with the id $id, whose name $RESULT,"
  else
    RESULT="the $kind $text"
  fi
}

# Reads the role mappings of the scope of a client or of a client scope in the JSON form that holds
# realm roles and client roles together. The argument is the file. Every role in it is an id line
# that is followed by a name line. Fills three lists that belong together, the ids, the names as
# JSON text and the word true for a composite role.
read_mappings() {
  local file="$1" line pending="" last=-1
  local id_line='^ +"id" : "([A-Za-z0-9_-]{1,64})",?$'
  local name_line='^ +"name" : "(([^"\\]|\\.)*)",?$'
  local composite_line='^ +"composite" : true,?$'
  MAP_IDS=()
  MAP_TEXTS=()
  MAP_COMPOSITE=()
  while IFS= read -r line || [ -n "$line" ]; do
    if [[ "$line" =~ $id_line ]]; then
      pending="${BASH_REMATCH[1]}"
      continue
    fi
    if [ -n "$pending" ] && [[ "$line" =~ $name_line ]]; then
      MAP_IDS+=("$pending")
      MAP_TEXTS+=("${BASH_REMATCH[1]}")
      MAP_COMPOSITE+=("false")
      last=$(( ${#MAP_IDS[@]} - 1 ))
      pending=""
      continue
    fi
    pending=""
    if [ "$last" -ge 0 ] && [[ "$line" =~ $composite_line ]]; then
      MAP_COMPOSITE[last]="true"
    fi
  done < "$file"
}

# Adds the roles of the lists that the function before filled to the list of roles that are in the
# scope of the client for a known reason. The argument says where they are mapped.
add_sources() {
  local where="$1" i
  for (( i = 0; i < ${#MAP_IDS[@]}; i++ )); do
    SOURCE_IDS+=("${MAP_IDS[i]}")
    SOURCE_TEXTS+=("${MAP_TEXTS[i]}")
    SOURCE_COMPOSITE+=("${MAP_COMPOSITE[i]}")
    SOURCE_WHERE+=("$where")
    SOURCE_INSIDE+=("")
  done
}

# Collects every role that is in the scope of the MCP server client for a known reason. These are
# the roles mapped to the scope of the client itself, the roles mapped to the scope of each of its
# default client scopes and the roles of the client itself. The argument is the internal id of the
# client. It runs only when a finding needs it.
load_sources() {
  local cid="$1" i ids=() texts=()
  [ "$SOURCES_LOADED" = "yes" ] && return 0
  SOURCES_LOADED="yes"
  SOURCE_IDS=()
  SOURCE_TEXTS=()
  SOURCE_COMPOSITE=()
  SOURCE_WHERE=()
  SOURCE_INSIDE=()
  kc "read the roles mapped to the scope of the client $MCP_SERVER_CLIENT_ID" get "clients/$cid/scope-mappings" -r "$KEYCLOAK_REALM"
  cp "$WORK/out" "$WORK/source-mappings"
  read_mappings "$WORK/source-mappings"
  add_sources "mapped to the scope of the client $MCP_SERVER_CLIENT_ID itself"
  kc "list the default client scopes of the client $MCP_SERVER_CLIENT_ID" get "clients/$cid/default-client-scopes" \
    -r "$KEYCLOAK_REALM" --fields id,name
  cp "$WORK/out" "$WORK/source-scopes"
  if read_list "$WORK/source-scopes" name; then
    ids=(${LIST_IDS[@]+"${LIST_IDS[@]}"})
    texts=(${LIST_TEXTS[@]+"${LIST_TEXTS[@]}"})
    for (( i = 0; i < ${#ids[@]}; i++ )); do
      kc "read the roles mapped to the scope of a client scope" get "client-scopes/${ids[i]}/scope-mappings" -r "$KEYCLOAK_REALM"
      cp "$WORK/out" "$WORK/source-mappings"
      read_mappings "$WORK/source-mappings"
      add_sources "mapped to the scope of the client scope ${texts[i]}"
    done
  fi
  kc "list the roles of the client $MCP_SERVER_CLIENT_ID" get "clients/$cid/roles" -r "$KEYCLOAK_REALM" --fields id,name,composite
  cp "$WORK/out" "$WORK/source-own"
  if read_list "$WORK/source-own" name; then
    MAP_IDS=(${LIST_IDS[@]+"${LIST_IDS[@]}"})
    MAP_TEXTS=(${LIST_TEXTS[@]+"${LIST_TEXTS[@]}"})
    MAP_COMPOSITE=(${LIST_COMPOSITE[@]+"${LIST_COMPOSITE[@]}"})
    add_sources "a role of the client $MCP_SERVER_CLIENT_ID itself, and the roles of a client are always in its own scope"
  fi
}

# Lists every role inside a composite role, also the roles inside the composite roles in it.
# The argument is the id of the composite role. Sets RESULT to the ids, each with a space before
# and after it. The number of admin calls of this kind is limited for one run of the check.
roles_inside() {
  local queue=("$1") seen=" $1 " inside=" " current i
  while [ "${#queue[@]}" -gt 0 ]; do
    current="${queue[0]}"
    queue=(${queue[@]:1})
    if [ "$COMPOSITES_OPENED" -ge "$ROLE_CHECK_MAX_COMPOSITES" ]; then
      COMPOSITE_LIMIT_HIT="yes"
      break
    fi
    COMPOSITES_OPENED=$((COMPOSITES_OPENED + 1))
    kc "read the roles inside a composite role" get "roles-by-id/$current/composites" -r "$KEYCLOAK_REALM" --fields id,name,composite
    cp "$WORK/out" "$WORK/inside"
    read_list "$WORK/inside" name || break
    for (( i = 0; i < ${#LIST_IDS[@]}; i++ )); do
      case "$seen" in
        *" ${LIST_IDS[i]} "*) continue ;;
      esac
      seen="$seen${LIST_IDS[i]} "
      inside="$inside${LIST_IDS[i]} "
      if [ "${LIST_COMPOSITE[i]}" = "true" ]; then
        queue+=("${LIST_IDS[i]}")
      fi
    done
  done
  RESULT="$inside"
}

# Names every object that brings a role into the scope of the MCP server client. The arguments are
# the internal id of the client and the id of the role. Sets RESULT to one or more sentences.
# A role is there because full scope is allowed, because it is mapped to the scope of the client
# or of one of its default client scopes, because it is a role of the client itself, or because one
# of these roles is a composite role that holds it.
role_origin() {
  local cid="$1" id="$2" i origins=""
  if [ "$FULL_SCOPE" = "yes" ]; then
    RESULT="It is in the scope because full scope is allowed for the client."
    return 0
  fi
  load_sources "$cid"
  for (( i = 0; i < ${#SOURCE_IDS[@]}; i++ )); do
    [ "${SOURCE_IDS[i]}" = "$id" ] || continue
    origins="$origins${origins:+ }It is ${SOURCE_WHERE[i]}."
  done
  for (( i = 0; i < ${#SOURCE_IDS[@]}; i++ )); do
    [ "${SOURCE_COMPOSITE[i]}" = "true" ] || continue
    [ "${SOURCE_IDS[i]}" = "$id" ] && continue
    if [ -z "${SOURCE_INSIDE[i]}" ]; then
      roles_inside "${SOURCE_IDS[i]}"
      SOURCE_INSIDE[i]="$RESULT"
    fi
    case "${SOURCE_INSIDE[i]}" in
      *" $id "*)
        role_words "composite role" "${SOURCE_IDS[i]}" "${SOURCE_TEXTS[i]}"
        origins="$origins${origins:+ }It comes with $RESULT which holds it. That composite role is ${SOURCE_WHERE[i]}."
        ;;
    esac
  done
  if [ -n "$origins" ] && [ "$COMPOSITE_LIMIT_HIT" = "yes" ]; then
    RESULT="$origins There can be more, because the check opens at most $ROLE_CHECK_MAX_COMPOSITES composite roles in one run."
  elif [ -n "$origins" ]; then
    RESULT="$origins"
  elif [ "$COMPOSITE_LIMIT_HIT" = "yes" ]; then
    RESULT="The object that brings it into the scope was not found, because the check opens at most $ROLE_CHECK_MAX_COMPOSITES composite roles in one run."
  else
    RESULT="The object that brings it into the scope was not found. Look at the roles mapped to the scope of the client and of its client scopes and at composite roles."
  fi
  return 0
}

# Part one of the role check. Looks at the settings of the MCP server client.
# The argument is the internal id of the client.
# The realm roles in its scope must be exactly the role user, and no client role may be in its scope.
# Roles are told apart by their id. Every other role is a finding that names the role and every
# object that brings it into the scope.
check_scope_roles() {
  local cid="$1" i j origin owner found_user="no"
  local client_ids=() client_texts=() other_ids=() other_owners=() other_texts=()

  kc "read the full scope switch" get "clients/$cid" -r "$KEYCLOAK_REALM" --fields fullScopeAllowed --format csv --noquotes
  if [ "$(head -n 1 "$WORK/out")" != "false" ]; then
    FULL_SCOPE="yes"
    finding "full scope is allowed for $MCP_SERVER_CLIENT_ID, every role of a user would reach the exchanged token"
  fi

  kc "read the realm roles in the scope of the client" get \
    "clients/$cid/evaluate-scopes/scope-mappings/$KEYCLOAK_REALM/granted" -r "$KEYCLOAK_REALM" --fields id,name
  cp "$WORK/out" "$WORK/granted-realm"
  if read_list "$WORK/granted-realm" name; then
    for (( i = 0; i < ${#LIST_IDS[@]}; i++ )); do
      if [ -n "$ALLOWED_ROLE_ID" ] && [ "${LIST_IDS[i]}" = "$ALLOWED_ROLE_ID" ]; then
        found_user="yes"
      else
        other_ids+=("${LIST_IDS[i]}")
        other_owners+=("")
        other_texts+=("${LIST_TEXTS[i]}")
      fi
    done
  else
    found_user="unknown"
    finding "the list of realm roles in the scope of $MCP_SERVER_CLIENT_ID could not be read, so nothing is known about the realm roles that would reach the exchanged token"
  fi
  if [ "$found_user" = "no" ]; then
    finding "the realm role $ALLOWED_ROLE is not in the scope of $MCP_SERVER_CLIENT_ID, the exchanged token would carry no role"
  fi

  if [ "${CHECK_CLIENT_ROLES:-true}" = "true" ]; then
    kc "list the clients" get clients -r "$KEYCLOAK_REALM" --fields id,clientId
    cp "$WORK/out" "$WORK/all-clients"
    if read_list "$WORK/all-clients" clientId; then
      client_ids=(${LIST_IDS[@]+"${LIST_IDS[@]}"})
      client_texts=(${LIST_TEXTS[@]+"${LIST_TEXTS[@]}"})
      for (( j = 0; j < ${#client_ids[@]}; j++ )); do
        kc "read the client roles in the scope of the client" get \
          "clients/$cid/evaluate-scopes/scope-mappings/${client_ids[j]}/granted" -r "$KEYCLOAK_REALM" --fields id,name
        cp "$WORK/out" "$WORK/granted-client"
        if ! read_list "$WORK/granted-client" name; then
          finding "the list of roles of a client in the scope of $MCP_SERVER_CLIENT_ID could not be read, so nothing is known about the client roles that would reach the exchanged token"
          continue
        fi
        [ "${#LIST_IDS[@]}" = "0" ] && continue
        if odd_name "${client_texts[j]}"; then
          owner="the client with the id ${client_ids[j]}, whose client id $RESULT,"
        else
          owner="the client ${client_texts[j]}"
        fi
        for (( i = 0; i < ${#LIST_IDS[@]}; i++ )); do
          other_ids+=("${LIST_IDS[i]}")
          other_owners+=("$owner")
          other_texts+=("${LIST_TEXTS[i]}")
        done
      done
    else
      finding "the list of clients could not be read, so nothing is known about the client roles that would reach the exchanged token"
    fi
  fi

  for (( i = 0; i < ${#other_ids[@]}; i++ )); do
    role_origin "$cid" "${other_ids[i]}"
    origin="$RESULT"
    owner="${other_owners[i]}"
    if [ -z "$owner" ]; then
      role_words "realm role" "${other_ids[i]}" "${other_texts[i]}"
    elif odd_name "${other_texts[i]}"; then
      RESULT="a role of $owner that has the id ${other_ids[i]} and a name which $RESULT,"
    else
      RESULT="the role ${other_texts[i]} of $owner"
    fi
    finding "$RESULT is in the scope of $MCP_SERVER_CLIENT_ID and would reach the exchanged token. $origin"
  done
  return 0
}

# The short list of expected mappers. Arguments are the owner, the mapper name and the mapper type.
# Sets RESULT to the rules for the settings of that mapper. Returns 1 when the mapper is not on the list.
# Rules are separated by a bar. A rule is a setting name and one of three words. The word is needs the
# value that follows. The word empty needs a setting that is absent or has no value. The word any marks
# a setting that does not decide where roles go.
expected_mapper() {
  case "$1|$2|$3" in
    "client|studio-admin-api-audience|oidc-audience-mapper")
      RESULT="included.client.audience any|included.custom.audience any"
      ;;
    "scope basic|auth_time|oidc-usersessionmodel-note-mapper")
      RESULT="claim.name is auth_time|user.session.note is AUTH_TIME|jsonType.label any"
      ;;
    "scope basic|"*"|oidc-sub-mapper")
      # This type writes only the id of the person, whatever the mapper is called.
      RESULT="access.token.claim is true"
      ;;
    "scope roles|realm roles|oidc-usermodel-realm-role-mapper")
      RESULT="access.token.claim is true|claim.name is realm_access.roles|multivalued is true|jsonType.label is String|usermodel.realmRoleMapping.rolePrefix empty|user.attribute any"
      ;;
    "scope roles|client roles|oidc-usermodel-client-role-mapper")
      RESULT='claim.name is resource_access.${client_id}.roles|multivalued is true|jsonType.label is String|usermodel.clientRoleMapping.clientId empty|usermodel.clientRoleMapping.rolePrefix empty|user.attribute any'
      ;;
    "scope roles|audience resolve|oidc-audience-resolve-mapper")
      RESULT=""
      ;;
    *)
      return 1
      ;;
  esac
  return 0
}

# Judges one mapper against the short list. Arguments are the owner as the list names it, the owner as a
# person reads it, then name, type and protocol of the mapper. The settings of the mapper are in two lists
# that belong together. Texts are compared in the form in which Keycloak prints them.
judge_mapper() {
  local owner="$1" owner_text="$2" name="$3" type="$4" protocol="$5"
  local rules=() rule key value mode want i known present
  MAPPERS_SEEN=$((MAPPERS_SEEN + 1))
  if [ "$protocol" != "openid-connect" ] || ! expected_mapper "$owner" "$name" "$type"; then
    finding "the mapper $name of the type $type on $owner_text is not on the list of expected mappers and could add roles to the exchanged token"
    return 0
  fi
  if [ -n "$RESULT" ]; then
    IFS='|' read -r -a rules <<< "$RESULT"
  fi
  if [ "$owner|$name" = "scope roles|realm roles" ]; then
    REALM_ROLE_MAPPER_SEEN="yes"
  fi
  if [ "$owner|$type" = "scope basic|oidc-sub-mapper" ]; then
    SUBJECT_MAPPER_SEEN="yes"
  fi
  for (( i = 0; i < ${#MAPPER_KEYS[@]}; i++ )); do
    key="${MAPPER_KEYS[i]}"
    value="${MAPPER_VALUES[i]}"
    known="no"
    for rule in ${rules[@]+"${rules[@]}"}; do
      [ "${rule%% *}" = "$key" ] || continue
      known="yes"
      mode="${rule#* }"
      want=""
      case "$mode" in
        "is "*) want="${mode#is }"; mode="is" ;;
      esac
      if [ "$mode" = "is" ] && [ "$value" != "$want" ]; then
        finding "the mapper $name on $owner_text has the setting $key with the value $value, expected is $want"
      fi
      if [ "$mode" = "empty" ] && [ -n "$value" ]; then
        finding "the mapper $name on $owner_text has the setting $key with the value $value, expected is no value"
      fi
    done
    case " $MAPPER_TOGGLES " in
      *" $key "*) known="yes" ;;
    esac
    if [ "$known" = "no" ]; then
      finding "the mapper $name on $owner_text has the setting $key, which is not expected for this mapper"
    fi
  done
  for rule in ${rules[@]+"${rules[@]}"}; do
    case "${rule#* }" in
      "is "*) ;;
      *) continue ;;
    esac
    key="${rule%% *}"
    present="no"
    for (( i = 0; i < ${#MAPPER_KEYS[@]}; i++ )); do
      [ "${MAPPER_KEYS[i]}" = "$key" ] && present="yes"
    done
    if [ "$present" = "no" ]; then
      finding "the mapper $name on $owner_text lacks the setting $key"
    fi
  done
  return 0
}

# Reads one list of protocol mappers as Keycloak prints it and judges every mapper in it.
# Arguments are the file with the list, the owner as the short list names it and the owner as a person reads it.
# kcadm.sh prints one field per line, so the file is read line by line. Anything that does not look
# like such a list counts as a finding, because then nothing can be said about the mappers.
check_mapper_list() {
  local file="$1" owner="$2" owner_text="$3" line state="start" name="" type="" protocol=""
  local text='^  "([A-Za-z]+)" : "(([^"\\]|\\.)*)",?$'
  local plain='^  "([A-Za-z]+)" : (true|false|null|-?[0-9]+),?$'
  local setting='^    "(([^"\\]|\\.)*)" : "(([^"\\]|\\.)*)",?$'
  MAPPER_KEYS=()
  MAPPER_VALUES=()
  while IFS= read -r line || [ -n "$line" ]; do
    line="${line%$'\r'}"
    case "$state" in
      start)
        if [ "$line" = "[ ]" ]; then
          state="end"
        elif [ "$line" = "[ {" ]; then
          state="mapper"
        else
          state="broken"
        fi
        ;;
      mapper)
        if [[ "$line" =~ $text ]]; then
          case "${BASH_REMATCH[1]}" in
            name) name="${BASH_REMATCH[2]}" ;;
            protocolMapper) type="${BASH_REMATCH[2]}" ;;
            protocol) protocol="${BASH_REMATCH[2]}" ;;
          esac
        elif [[ "$line" =~ $plain ]]; then
          :
        elif [ "$line" = '  "config" : {' ]; then
          state="settings"
        elif [ "$line" = '  "config" : { }' ] || [ "$line" = '  "config" : { },' ]; then
          :
        elif [ "$line" = "}, {" ] || [ "$line" = "} ]" ]; then
          judge_mapper "$owner" "$owner_text" "$name" "$type" "$protocol"
          name=""
          type=""
          protocol=""
          MAPPER_KEYS=()
          MAPPER_VALUES=()
          [ "$line" = "} ]" ] && state="end"
        else
          state="broken"
        fi
        ;;
      settings)
        if [[ "$line" =~ $setting ]]; then
          MAPPER_KEYS+=("${BASH_REMATCH[1]}")
          MAPPER_VALUES+=("${BASH_REMATCH[3]}")
        elif [ "$line" = "  }" ] || [ "$line" = "  }," ]; then
          state="mapper"
        else
          state="broken"
        fi
        ;;
      end)
        [ -n "$line" ] && state="broken"
        ;;
    esac
    [ "$state" = "broken" ] && break
  done < "$file"
  if [ "$state" != "end" ]; then
    finding "the list of mappers of $owner_text could not be read, so nothing is known about its mappers"
  fi
  return 0
}

# Part two of the role check. Reads every protocol mapper that can write into a token of the MCP server
# client. These are the mappers of the client itself and of its default and optional client scopes.
# Every mapper that is not on the short list is a finding. An optional client scope is a finding by itself,
# because part one and part three do not look at what an exchange gets when it asks for such a scope.
# The argument is the internal id of the client.
check_mappers() {
  local cid="$1" kind i sid name ids=() texts=()
  MAPPERS_SEEN=0
  REALM_ROLE_MAPPER_SEEN="no"
  SUBJECT_MAPPER_SEEN="no"
  kc "list the mappers of the client $MCP_SERVER_CLIENT_ID" get "clients/$cid/protocol-mappers/models" -r "$KEYCLOAK_REALM"
  cp "$WORK/out" "$WORK/mapper-list"
  check_mapper_list "$WORK/mapper-list" "client" "the client $MCP_SERVER_CLIENT_ID"
  for kind in default optional; do
    kc "list the $kind client scopes of the client $MCP_SERVER_CLIENT_ID" get "clients/$cid/$kind-client-scopes" \
      -r "$KEYCLOAK_REALM" --fields id,name
    cp "$WORK/out" "$WORK/checked-scopes-$kind"
  done
  for kind in default optional; do
    if ! read_list "$WORK/checked-scopes-$kind" name; then
      finding "the list of $kind client scopes of $MCP_SERVER_CLIENT_ID could not be read, so nothing is known about their mappers"
      continue
    fi
    ids=(${LIST_IDS[@]+"${LIST_IDS[@]}"})
    texts=(${LIST_TEXTS[@]+"${LIST_TEXTS[@]}"})
    for (( i = 0; i < ${#ids[@]}; i++ )); do
      sid="${ids[i]}"
      name="${texts[i]}"
      if [ "$kind" = "optional" ]; then
        finding "the client $MCP_SERVER_CLIENT_ID has the optional client scope $name. The setup gives it none. An exchange that asks for this scope gets the mappers of the scope and the roles in the scope of it"
      fi
      kc "list the mappers of the client scope $name" get "client-scopes/$sid/protocol-mappers/models" -r "$KEYCLOAK_REALM"
      cp "$WORK/out" "$WORK/mapper-list"
      if [ "$kind" = "default" ]; then
        check_mapper_list "$WORK/mapper-list" "scope $name" "the client scope $name"
      else
        check_mapper_list "$WORK/mapper-list" "optional scope $name" "the optional client scope $name"
      fi
    done
  done
  if [ "$REALM_ROLE_MAPPER_SEEN" != "yes" ]; then
    finding "the mapper realm roles is missing on the client scope roles of $MCP_SERVER_CLIENT_ID, the exchanged token would carry no role"
  fi
  if [ "$SUBJECT_MAPPER_SEEN" != "yes" ]; then
    finding "the mapper sub is missing on the client scope basic of $MCP_SERVER_CLIENT_ID, tokens would not name a person and the MCP server refuses such a token"
  fi
  return 0
}

# Asks Keycloak for the example access token of the MCP server client for one user and looks at the
# roles in it. Arguments are the internal id of the client, the internal id of the user and a text
# that names the user. A user is looked at only once per run.
# A token with another realm role or with a client role is a finding. A token without the role
# user is a finding as well when the user holds that role, because this user would be locked out
# of the MCP tools.
check_example_token() {
  local cid="$1" uid="$2" label="$3" json rest roles seen=0 has_allowed="no"
  local shape='^:\{"roles":\[([^]]*)\]\}'
  case " $TOKEN_USERS " in
    *" $uid "*) return 0 ;;
  esac
  TOKEN_USERS="$TOKEN_USERS $uid"
  kc "build the example access token for the $label" get \
    "clients/$cid/evaluate-scopes/generate-example-access-token" -r "$KEYCLOAK_REALM" -q "userId=$uid" -c
  TOKENS_BUILT=$((TOKENS_BUILT + 1))
  json="$(cat "$WORK/out")"
  case "$json" in
    *'"resource_access"'*)
      finding "the token for the $label carries client roles in resource_access"
      ;;
  esac
  rest="$json"
  while :; do
    case "$rest" in
      *'"realm_access"'*) ;;
      *) break ;;
    esac
    rest="${rest#*\"realm_access\"}"
    seen=$((seen + 1))
    if [[ "$rest" =~ $shape ]]; then
      roles="${BASH_REMATCH[1]}"
      case ",$roles," in
        *",\"$ALLOWED_ROLE\","*) has_allowed="yes" ;;
      esac
      if [ "$roles" = "\"$ALLOWED_ROLE\"" ]; then
        log "$label, realm roles in the token, [$roles]"
      elif [ -z "$roles" ]; then
        log "$label, realm roles in the token, none"
      else
        finding "the token for the $label carries the realm roles [$roles]"
      fi
    else
      has_allowed="unknown"
      finding "the token for the $label has a realm_access claim of an unexpected form"
    fi
  done
  if [ "$seen" = "0" ]; then
    log "$label, realm roles in the token, none. This user cannot use the MCP tools."
  elif [ "$seen" != "1" ]; then
    finding "the token for the $label carries the realm_access claim $seen times"
  fi
  if [ "$has_allowed" = "no" ] && [ -n "$ALLOWED_ROLE_ID" ]; then
    kc "read the realm roles that the $label holds" get "users/$uid/role-mappings/realm/composite" -r "$KEYCLOAK_REALM" \
      --fields id --format csv --noquotes
    if grep -q -x -F -e "$ALLOWED_ROLE_ID" "$WORK/out"; then
      finding "the token for the $label does not carry the realm role $ALLOWED_ROLE although this user holds that role. The user would be locked out of the MCP tools"
    fi
  fi
  return 0
}

# Looks at the example token of one user that the check picked by itself. Returns 1 when the limit
# for the whole run is reached. Arguments are the internal id of the client and the one of the user.
sample_user() {
  local cid="$1" uid="$2"
  case " $TOKEN_USERS " in
    *" $uid "*) return 0 ;;
  esac
  if [ "$USERS_SAMPLED" -ge "$ROLE_CHECK_MAX_USERS" ]; then
    return 1
  fi
  if ! plain_id "$uid"; then
    finding "a user has an internal id that the check cannot use, so no example token was built for that user"
    return 0
  fi
  USERS_SAMPLED=$((USERS_SAMPLED + 1))
  check_example_token "$cid" "$uid" "user with the id $uid"
  return 0
}

# Part three of the role check. Example tokens for real users of the realm.
# The first argument is the internal id of the client, every further argument is a user name to look at.
# A named user is always looked at. The two limits only count the users that the check picks by itself.
# Besides the named users the check picks one user who holds only the role user and the first members
# of every realm role other than the role user. A member is a user who holds the role directly. The
# check never picks more users than the limit for one run. Without any user in the realm it says so,
# and the two parts before decide alone. Realm roles are told apart by their id.
check_example_tokens() {
  local cid="$1" user uid line count i full_roles=0 role_count=0 limit_hit="no" ordinary="no" any_user="no"
  local role_ids=() role_texts=()
  shift
  TOKENS_BUILT=0
  USERS_SAMPLED=0
  TOKEN_USERS=""

  for user in "$@"; do
    kc "look up the user $user" get users -r "$KEYCLOAK_REALM" -q "username=$user" -q "exact=true" --fields id --format csv --noquotes
    uid="$(head -n 1 "$WORK/out")"
    uid="${uid%$'\r'}"
    [ -n "$uid" ] || fail "the user $user does not exist in the realm $KEYCLOAK_REALM"
    check_example_token "$cid" "$uid" "user $user"
  done

  if [ "$ROLE_CHECK_USERS_PER_ROLE" != "0" ] && [ "$ROLE_CHECK_MAX_USERS" != "0" ]; then
    # The user who holds only the role user comes first, so the limit for one run cannot push this user out.
    if [ -n "$ALLOWED_ROLE_ID" ]; then
      url_encode "$ALLOWED_ROLE"
      kc "list the members of the realm role $ALLOWED_ROLE" get "roles/$RESULT/users" -r "$KEYCLOAK_REALM" \
        -q first=0 -q "max=$ROLE_CHECK_USERS_PER_ROLE" --fields id --format csv --noquotes
      cp "$WORK/out" "$WORK/members"
      while IFS= read -r line || [ -n "$line" ]; do
        uid="$line"
        [ -z "$uid" ] && continue
        plain_id "$uid" || continue
        kc "read the realm roles of a user" get "users/$uid/role-mappings/realm" -r "$KEYCLOAK_REALM" \
          --fields id --format csv --noquotes
        if [ "$(cat "$WORK/out")" = "$ALLOWED_ROLE_ID" ]; then
          ordinary="yes"
          sample_user "$cid" "$uid" || limit_hit="yes"
          break
        fi
      done < "$WORK/members"
    fi

    kc "list the realm roles" get roles -r "$KEYCLOAK_REALM" --fields id,name
    cp "$WORK/out" "$WORK/realm-roles"
    if read_list "$WORK/realm-roles" name; then
      role_ids=(${LIST_IDS[@]+"${LIST_IDS[@]}"})
      role_texts=(${LIST_TEXTS[@]+"${LIST_TEXTS[@]}"})
    else
      finding "the list of realm roles could not be read, so the members of the realm roles were not looked at"
    fi
    for (( i = 0; i < ${#role_ids[@]}; i++ )); do
      if [ -n "$ALLOWED_ROLE_ID" ] && [ "${role_ids[i]}" = "$ALLOWED_ROLE_ID" ]; then
        continue
      fi
      [ "$limit_hit" = "yes" ] && break
      role_count=$((role_count + 1))
      if ! json_decode "${role_texts[i]}" || [ -z "$RESULT" ]; then
        finding "the realm role with the id ${role_ids[i]} has a name that cannot be put into an address, so its members were not looked at"
        continue
      fi
      url_encode "$RESULT"
      kc "list the members of the realm role with the id ${role_ids[i]}" get "roles/$RESULT/users" -r "$KEYCLOAK_REALM" \
        -q first=0 -q "max=$ROLE_CHECK_USERS_PER_ROLE" --fields id --format csv --noquotes
      cp "$WORK/out" "$WORK/members"
      count=0
      while IFS= read -r line || [ -n "$line" ]; do
        uid="$line"
        [ -z "$uid" ] && continue
        count=$((count + 1))
        if ! sample_user "$cid" "$uid"; then
          limit_hit="yes"
          break
        fi
      done < "$WORK/members"
      if [ "$count" -ge "$ROLE_CHECK_USERS_PER_ROLE" ]; then
        full_roles=$((full_roles + 1))
      fi
    done

    if [ "$TOKENS_BUILT" = "0" ]; then
      kc "look for any user of the realm" get users -r "$KEYCLOAK_REALM" -q first=0 -q max=1 --fields id --format csv --noquotes
      uid="$(head -n 1 "$WORK/out")"
      uid="${uid%$'\r'}"
      if [ -n "$uid" ]; then
        any_user="yes"
        log "NOTE no realm role has a member. The first user of the realm is looked at instead."
        sample_user "$cid" "$uid"
      fi
    fi
    if [ "$ordinary" = "no" ] && [ "$TOKENS_BUILT" != "0" ]; then
      log "NOTE no user who holds only the realm role $ALLOWED_ROLE was found among the first $ROLE_CHECK_USERS_PER_ROLE members of that role"
    fi
    if [ "$full_roles" != "0" ]; then
      log "NOTE $full_roles realm roles have $ROLE_CHECK_USERS_PER_ROLE members or more. Only the first $ROLE_CHECK_USERS_PER_ROLE of each were looked at."
    fi
    if [ "$limit_hit" = "yes" ]; then
      log "NOTE the limit of $ROLE_CHECK_MAX_USERS users for one run was reached. Further members were not looked at."
    fi
  fi

  if [ "$TOKENS_BUILT" != "0" ]; then
    :
  elif [ "$ROLE_CHECK_USERS_PER_ROLE" = "0" ] || [ "$ROLE_CHECK_MAX_USERS" = "0" ]; then
    log "NOTE no example token was built, because a limit for users is zero. Only the settings and the list of mappers decided."
  elif [ "$any_user" = "no" ]; then
    log "NOTE no example token was built, because the realm $KEYCLOAK_REALM has no user. Only the settings and the list of mappers decided."
  else
    log "NOTE no example token was built. Only the settings and the list of mappers decided."
  fi
  if [ "$TOKENS_BUILT" != "0" ]; then
    log "example tokens, $TOKENS_BUILT users looked at, $USERS_SAMPLED of them picked by the check from the members of $role_count realm roles and of the role $ALLOWED_ROLE"
  fi
  return 0
}

# The whole role check. The first argument is the internal id of the MCP server client, every further
# argument is a user name. Counts the findings in a variable and prints each finding.
check_role_paths() {
  local cid="$1"
  shift
  ROLE_PROBLEMS=0
  FULL_SCOPE="no"
  SOURCES_LOADED="no"
  COMPOSITES_OPENED=0
  COMPOSITE_LIMIT_HIT="no"
  if ! load_allowed_role; then
    finding "the realm role $ALLOWED_ROLE could not be read in the realm $KEYCLOAK_REALM, so no role of an exchanged token is the allowed one"
  fi
  check_scope_roles "$cid"
  if [ "$ROLE_PROBLEMS" != "0" ]; then
    :
  elif [ "${CHECK_CLIENT_ROLES:-true}" = "true" ]; then
    log "scope of $MCP_SERVER_CLIENT_ID, realm roles [\"$ALLOWED_ROLE\"], client roles none"
  else
    log "scope of $MCP_SERVER_CLIENT_ID, realm roles [\"$ALLOWED_ROLE\"], client roles not looked at, because CHECK_CLIENT_ROLES is not true"
  fi
  check_mappers "$cid"
  log "mappers of $MCP_SERVER_CLIENT_ID and of its client scopes, $MAPPERS_SEEN looked at"
  check_example_tokens "$cid" "$@"
  return 0
}
