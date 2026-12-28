# Early warning for the token that the MCP server gets from the token exchange.
# It asks the admin interface of Keycloak whether the realm makes sure that this token carries the
# realm role user and no other role, and fails when it finds a way around that. It changes nothing
# in Keycloak.
#
# What the check looks at.
# One. The settings of the MCP server client. Full scope must be off, the realm roles in its scope
# must be exactly the role user, and no client role may be in its scope. Keycloak counts the scope
# of the default client scopes of the client into this answer. Roles are told apart by their
# internal id, so a role whose name only looks like the name user is another role. A finding about
# a role names every object that brings the role into the scope.
# Two. Every protocol mapper of the client and of its default and optional client scopes. Each one
# must be on a short list of expected mappers, with its name, its type and the settings that decide
# where roles go. The list holds the mappers that Keycloak puts on the client scopes basic and roles
# and the audience mapper that the setup puts on the MCP server client itself. Any other mapper is
# a finding, whatever it does. The mappers realm roles and sub must be there and write into access
# tokens, because the MCP server needs the role and refuses a token that names no person. The mapper
# sub may have another name, because its type writes only the id of the person. An optional client
# scope on the client is a finding by itself, because the setup gives the client none.
# Three. The example access token that Keycloak builds for real users. The check picks the first
# members of every realm role other than the role user and one user who holds only the role user,
# up to a limit per role and a limit per run. Each argument of this script is one more user name,
# and a named user is always looked at, whatever the limits say. A realm role other than the role
# user in such a token is a finding, and so is any client role. A token without the role user is a
# finding when the user holds that role, because this user would be locked out of the MCP tools.
#
# What the check cannot see.
# It reads settings and example tokens and never performs a token exchange. An example token is
# built without the parameters of an exchange and can differ from the exchanged token. A member is
# a user who holds the role directly. Users who get a role through a group or through a composite
# role are not picked, and users beyond the limits are not looked at. Without any user in the realm
# only parts one and two decide, and the output says so. A change to the server itself, for example
# an extension that changes tokens without a protocol mapper, stays invisible. Nothing that happens
# after the check ran is seen before it runs again.
#
# So this check enforces nothing. The MCP server looks at the roles of every exchanged token by
# itself before it uses the token. The check is stricter than that guard in one point. The check
# tells roles apart by their id, the guard compares role names without looking at upper and lower
# case.
#
# Every line of the output starts with a time stamp. The words FINDING, NOTE and RESULT follow it.
# Exit code 0 means no finding. Exit code 1 means at least one finding.
# Exit code 2 means the check itself could not run, also when the server is too old for the
# token exchange.
set -u
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
FAIL_CODE=2
. "$HERE/lib.sh"

log "role check for tokens exchanged by $MCP_SERVER_CLIENT_ID in the realm $KEYCLOAK_REALM at $KEYCLOAK_URL starts"
kc_login
check_server_version
kc_wait_realm
client_uuid "$MCP_SERVER_CLIENT_ID"
CID="$RESULT"
[ -n "$CID" ] || fail "the client $MCP_SERVER_CLIENT_ID does not exist in the realm $KEYCLOAK_REALM. Run the setup first."

check_role_paths "$CID" "$@"

if [ "$ROLE_PROBLEMS" != "0" ]; then
  log "RESULT drift, $ROLE_PROBLEMS findings. The tokens that $MCP_SERVER_CLIENT_ID works with must name a person, and an exchanged token must carry the role $ALLOWED_ROLE and no other role. The realm does not make sure of that."
  exit 1
fi
log "RESULT ok, no way found for a role other than $ALLOWED_ROLE into a token exchanged by $MCP_SERVER_CLIENT_ID, and no looked at user loses the role $ALLOWED_ROLE. This check is an early warning and enforces nothing."
exit 0
