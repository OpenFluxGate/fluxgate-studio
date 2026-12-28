package org.fluxgate.studio.mcp.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.security.Principal;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.AccessDeniedHandler;

/**
 * Answers a caller whose token is valid and who is denied all the same, always with an empty body.
 * Without the required scope that is 403 with the challenge that names the scope and the metadata
 * document. A caller who holds the scope asked for an address that is not served and gets 404.
 */
public final class InsufficientScopeAccessDeniedHandler implements AccessDeniedHandler {

  private final String requiredAuthority;
  private final String challenge;

  public InsufficientScopeAccessDeniedHandler(String resourceMetadataUrl, String requiredScope) {
    this.requiredAuthority = "SCOPE_" + requiredScope;
    this.challenge =
        "Bearer error=\"insufficient_scope\", "
            + "error_description=\"The request requires higher privileges than provided by the"
            + " access token.\", "
            + "error_uri=\"https://tools.ietf.org/html/rfc6750#section-3.1\", "
            + "scope=\""
            + requiredScope
            + "\", resource_metadata=\""
            + resourceMetadataUrl
            + "\"";
  }

  @Override
  public void handle(
      HttpServletRequest request,
      HttpServletResponse response,
      AccessDeniedException accessDeniedException) {
    if (holdsScope(request.getUserPrincipal())) {
      response.setStatus(HttpServletResponse.SC_NOT_FOUND);
      return;
    }
    response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge);
    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
  }

  private boolean holdsScope(Principal principal) {
    return principal instanceof Authentication authentication
        && authentication.getAuthorities().stream()
            .anyMatch(authority -> requiredAuthority.equals(authority.getAuthority()));
  }
}
