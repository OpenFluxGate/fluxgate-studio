package org.fluxgate.studio.mcp.security;

import io.modelcontextprotocol.server.transport.HeaderAccessor;
import io.modelcontextprotocol.server.transport.ServerHttpHeaderValidator;
import io.modelcontextprotocol.server.transport.ServerTransportSecurityException;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

/**
 * Checks the Origin and the Host header of every request with the validator of the MCP transport,
 * in front of the security filters. A request from an origin that is not listed is answered 403
 * whether it carries a token or not, and a host that is not listed is answered 421. The filter
 * looks at headers only and never at the path, so no spelling of a path can get around it.
 */
public final class OriginHostFilter implements Filter {

  private final ServerHttpHeaderValidator validator;

  public OriginHostFilter(ServerHttpHeaderValidator validator) {
    this.validator = validator;
  }

  @Override
  public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    HttpServletRequest httpRequest = (HttpServletRequest) request;
    try {
      validator.validate(new ServletHeaders(httpRequest));
    } catch (ServerTransportSecurityException refused) {
      HttpServletResponse httpResponse = (HttpServletResponse) response;
      byte[] body = String.valueOf(refused.getMessage()).getBytes(StandardCharsets.UTF_8);
      httpResponse.setStatus(refused.getStatusCode());
      httpResponse.setContentType("text/plain;charset=UTF-8");
      httpResponse.setContentLength(body.length);
      httpResponse.getOutputStream().write(body);
      return;
    }
    chain.doFilter(request, response);
  }

  private record ServletHeaders(HttpServletRequest request) implements HeaderAccessor {

    @Override
    public List<String> getHeader(String name) {
      return Collections.list(request.getHeaders(name));
    }

    @Override
    public List<String> getHeaderNames() {
      return Collections.list(request.getHeaderNames());
    }
  }
}
