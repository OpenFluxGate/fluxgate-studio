package org.fluxgate.studio.mcp.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The answers of the filters in front of the security filters. The rules for browsers stand further
 * inside, and a browser hides every answer without them from the page, so these answers bring their
 * own. An origin that is not listed never gets this far.
 */
final class EarlyRefusal {

  private EarlyRefusal() {}

  /** The body is larger than the limit, or the request must not have one. */
  static void tooLarge(HttpServletRequest request, HttpServletResponse response) {
    refuse(request, response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
  }

  /**
   * There is no room at the moment. Nothing was done for the request, and the client may send it
   * again after a second.
   */
  static void busy(HttpServletRequest request, HttpServletResponse response) {
    response.setHeader("Retry-After", "1");
    refuse(request, response, HttpServletResponse.SC_SERVICE_UNAVAILABLE);
  }

  private static void refuse(HttpServletRequest request, HttpServletResponse response, int status) {
    response.setStatus(status);
    response.setHeader("Vary", "Origin");
    String origin = request.getHeader("Origin");
    if (origin != null) {
      response.setHeader("Access-Control-Allow-Origin", origin);
      response.setHeader("Access-Control-Expose-Headers", "Retry-After");
    }
  }
}
