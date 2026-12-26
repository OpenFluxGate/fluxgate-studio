package org.fluxgate.studio.mcp.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.AuthenticationEntryPoint;

/**
 * Answers 401 with an empty body and a challenge that names the metadata document and the scope a
 * client has to ask for. Spring Security writes the standard part, with the error and its
 * description when a token was presented. The address of the metadata document comes from
 * configuration, never from the request.
 */
public final class BearerChallengeEntryPoint implements AuthenticationEntryPoint {

  private final BearerTokenAuthenticationEntryPoint standard;
  private final String scopeHint;

  public BearerChallengeEntryPoint(String resourceMetadataUrl, String requiredScope) {
    this.standard = new BearerTokenAuthenticationEntryPoint();
    this.standard.setResourceMetadataParameterResolver(request -> resourceMetadataUrl);
    this.scopeHint = ", scope=\"" + requiredScope + "\"";
  }

  @Override
  public void commence(
      HttpServletRequest request,
      HttpServletResponse response,
      AuthenticationException authException) {
    standard.commence(request, response, authException);
    String challenge = response.getHeader(HttpHeaders.WWW_AUTHENTICATE);
    if (challenge != null && !challenge.contains("scope=\"")) {
      response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge + scopeHint);
    }
  }
}
