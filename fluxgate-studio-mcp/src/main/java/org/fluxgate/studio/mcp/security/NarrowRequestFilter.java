package org.fluxgate.studio.mcp.security;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.Part;
import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;

/**
 * Shows the rest of the server only what it uses of a request. Nothing here takes parameters or
 * parts, and reading them would parse the text of a sender without a token, wait for it and repeat
 * it in the log. A header that mirrors a part of the body is one line, also when it was sent on
 * several. They are joined with a comma and a blank, which is the rule of HTTP, so the result never
 * equals the value in the body, and both transports refuse the request by their own check. The
 * filter looks at no path.
 */
final class NarrowRequestFilter implements Filter {

  private static final List<String> MIRRORED =
      List.of("MCP-Protocol-Version", "Mcp-Method", "Mcp-Name");

  @Override
  public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    chain.doFilter(new NarrowRequest((HttpServletRequest) request), response);
  }

  private static final class NarrowRequest extends HttpServletRequestWrapper {

    NarrowRequest(HttpServletRequest request) {
      super(request);
    }

    @Override
    public String getHeader(String name) {
      Enumeration<String> lines = getHeaders(name);
      return lines.hasMoreElements() ? lines.nextElement() : null;
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
      List<String> lines = Collections.list(super.getHeaders(name));
      if (lines.size() > 1 && MIRRORED.stream().anyMatch(name::equalsIgnoreCase)) {
        lines = List.of(String.join(", ", lines));
      }
      return Collections.enumeration(lines);
    }

    @Override
    public String getParameter(String name) {
      return null;
    }

    @Override
    public String[] getParameterValues(String name) {
      return null;
    }

    @Override
    public Enumeration<String> getParameterNames() {
      return Collections.emptyEnumeration();
    }

    @Override
    public Map<String, String[]> getParameterMap() {
      return Map.of();
    }

    @Override
    public Part getPart(String name) {
      return null;
    }

    @Override
    public Collection<Part> getParts() {
      return List.of();
    }
  }
}
