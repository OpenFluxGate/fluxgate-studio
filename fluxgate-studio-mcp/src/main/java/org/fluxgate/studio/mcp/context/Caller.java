package org.fluxgate.studio.mcp.context;

import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * The authenticated caller of one request. It holds what tools, limits and the call log need and
 * never a token. The client id is null when the token names no authorized party.
 */
public record Caller(String subject, String clientId, Set<String> scopes, Instant expiresAt) {

  private static final String SCOPE_PREFIX = "SCOPE_";

  public Caller {
    if (subject == null || subject.isBlank()) {
      throw new IllegalArgumentException("A caller needs a subject");
    }
    scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
  }

  /** Reads the caller from a validated token. The token itself is not kept. */
  public static Caller from(JwtAuthenticationToken authentication) {
    Jwt jwt = authentication.getToken();
    Set<String> scopes = new TreeSet<>();
    for (GrantedAuthority authority : authentication.getAuthorities()) {
      String name = authority.getAuthority();
      if (name != null && name.startsWith(SCOPE_PREFIX)) {
        scopes.add(name.substring(SCOPE_PREFIX.length()));
      }
    }
    return new Caller(jwt.getSubject(), jwt.getClaimAsString("azp"), scopes, jwt.getExpiresAt());
  }
}
