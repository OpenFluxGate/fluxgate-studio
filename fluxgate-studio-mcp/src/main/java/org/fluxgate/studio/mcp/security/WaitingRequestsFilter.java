package org.fluxgate.studio.mcp.security;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.Semaphore;

/**
 * Keeps workers of the web server free for requests that wait for nobody, such as the health
 * question. Only a request that carries a token can wait for the authorization server or for the
 * Admin API, so only such a request needs a place. When every place is taken it is answered 503 at
 * once.
 */
final class WaitingRequestsFilter implements Filter {

  private final Semaphore places;

  WaitingRequestsFilter(int places) {
    this.places = new Semaphore(places);
  }

  @Override
  public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    HttpServletRequest httpRequest = (HttpServletRequest) request;
    if (httpRequest.getHeader("Authorization") == null) {
      chain.doFilter(request, response);
      return;
    }
    if (!places.tryAcquire()) {
      EarlyRefusal.busy(httpRequest, (HttpServletResponse) response);
      return;
    }
    try {
      chain.doFilter(request, response);
    } finally {
      places.release();
    }
  }
}
