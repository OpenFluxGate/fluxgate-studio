package org.fluxgate.studio.mcp.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.fluxgate.studio.mcp.context.CallContextExtractor;
import org.fluxgate.studio.mcp.exchange.ExchangeOutcome;
import org.fluxgate.studio.mcp.exchange.UpstreamTokenService;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Runs after authorization and gets the upstream token for every call of the endpoint, before the
 * MCP transport handles the call. When the authorization server no longer accepts the token of the
 * caller, the request ends here with the same 401 challenge as an invalid token, which tells the
 * client to sign in again. Every other outcome is left on the request for the transport context,
 * and the request goes on. No other request needs an upstream token, so none is asked for.
 */
public final class TokenExchangeFilter extends OncePerRequestFilter {

  static final String REJECTED_DESCRIPTION =
      "The access token is no longer accepted by the authorization server";

  private final UpstreamTokenService tokens;
  private final AuthenticationEntryPoint entryPoint;
  private final RequestMatcher calls;

  public TokenExchangeFilter(
      UpstreamTokenService tokens, AuthenticationEntryPoint entryPoint, RequestMatcher calls) {
    this.tokens = tokens;
    this.entryPoint = entryPoint;
    this.calls = calls;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !calls.matches(request);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    // Nobody passes the authorization of the endpoint without a token.
    JwtAuthenticationToken caller =
        (JwtAuthenticationToken) SecurityContextHolder.getContext().getAuthentication();
    Jwt jwt = caller.getToken();
    ExchangeOutcome outcome =
        tokens.obtain(jwt.getTokenValue(), jwt.getSubject(), jwt.getExpiresAt());
    if (outcome.kind() == ExchangeOutcome.Kind.SUBJECT_REJECTED) {
      SecurityContextHolder.clearContext();
      entryPoint.commence(request, response, new InvalidBearerTokenException(REJECTED_DESCRIPTION));
      return;
    }
    CallContextExtractor.bind(request, outcome.access());
    chain.doFilter(request, response);
  }
}
