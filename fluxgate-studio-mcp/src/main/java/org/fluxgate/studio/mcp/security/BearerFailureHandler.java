package org.fluxgate.studio.mcp.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

/**
 * Answers a request whose token was not accepted. A wrong token gets the challenge. When the token
 * could not be checked, because the signing keys are not available, the answer is 503 with an empty
 * body and without a challenge, so that no client signs in again for nothing. The reason is in the
 * log already, written by the source of the keys.
 */
final class BearerFailureHandler implements AuthenticationFailureHandler {

  /** The keys are not fetched more often than this, so an earlier request would not help. */
  private static final String RETRY_AFTER_SECONDS = "5";

  private final BearerChallengeEntryPoint entryPoint;

  BearerFailureHandler(BearerChallengeEntryPoint entryPoint) {
    this.entryPoint = entryPoint;
  }

  @Override
  public void onAuthenticationFailure(
      HttpServletRequest request, HttpServletResponse response, AuthenticationException exception) {
    if (exception instanceof AuthenticationServiceException) {
      response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
      response.setHeader(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS);
      return;
    }
    entryPoint.commence(request, response, exception);
  }
}
