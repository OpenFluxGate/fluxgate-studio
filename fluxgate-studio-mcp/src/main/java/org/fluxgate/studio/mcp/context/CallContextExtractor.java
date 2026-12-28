package org.fluxgate.studio.mcp.context;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpTransportContextExtractor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.servlet.function.ServerRequest;

/**
 * Fills the transport context of a request. It runs once per request on the request thread, after
 * the security filters, and copies the caller from the authenticated principal and the upstream
 * access that the token exchange filter left on the request. Both MCP transports use it.
 */
public final class CallContextExtractor implements McpTransportContextExtractor<ServerRequest> {

  private static final String UPSTREAM_ACCESS_ATTRIBUTE =
      CallContextExtractor.class.getName() + ".upstreamAccess";

  /** Called by the token exchange filter to hand its outcome to the transport. */
  public static void bind(HttpServletRequest request, UpstreamAccess upstreamAccess) {
    request.setAttribute(UPSTREAM_ACCESS_ATTRIBUTE, upstreamAccess);
  }

  @Override
  public McpTransportContext extract(ServerRequest request) {
    Caller caller =
        request
            .principal()
            .filter(JwtAuthenticationToken.class::isInstance)
            .map(JwtAuthenticationToken.class::cast)
            .filter(JwtAuthenticationToken::isAuthenticated)
            .map(Caller::from)
            .orElse(null);
    if (caller == null) {
      return McpTransportContext.EMPTY;
    }
    Object bound = request.servletRequest().getAttribute(UPSTREAM_ACCESS_ATTRIBUTE);
    return CallContext.of(caller, bound instanceof UpstreamAccess access ? access : null);
  }
}
