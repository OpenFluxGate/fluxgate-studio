package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** The places for requests with a token. The filter of these tests has a single place. */
class WaitingRequestsFilterTest {

  private static final FilterChain SERVED =
      (request, response) -> ((HttpServletResponse) response).setStatus(204);

  private final WaitingRequestsFilter filter = new WaitingRequestsFilter(1);

  private MockHttpServletResponse answerWithToken(FilterChain chain)
      throws IOException, ServletException {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
    request.addHeader("Authorization", "Bearer any");
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, chain);
    return response;
  }

  private MockHttpServletResponse answerWithoutToken() throws IOException, ServletException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(new MockHttpServletRequest("GET", "/actuator/health"), response, SERVED);
    return response;
  }

  @Test
  void onlyARequestWithATokenIsRefusedWhileThePlaceIsTaken() throws Exception {
    MockHttpServletResponse holder =
        answerWithToken(
            (request, response) -> {
              MockHttpServletResponse second = answerWithToken(SERVED);
              assertThat(second.getStatus()).isEqualTo(503);
              assertThat(second.getHeader("Retry-After")).isEqualTo("1");
              assertThat(answerWithoutToken().getStatus()).isEqualTo(204);
              SERVED.doFilter(request, response);
            });
    assertThat(holder.getStatus()).isEqualTo(204);
  }

  @Test
  void aPageOfAListedOriginCanReadThatItHasToWait() throws Exception {
    String origin = "https://studio.fluxgate.test";
    MockHttpServletRequest page = new MockHttpServletRequest("POST", "/mcp");
    page.addHeader("Authorization", "Bearer any");
    page.addHeader("Origin", origin);
    MockHttpServletResponse refused = new MockHttpServletResponse();
    answerWithToken((request, response) -> filter.doFilter(page, refused, SERVED));
    assertThat(refused.getStatus()).isEqualTo(503);
    assertThat(refused.getHeader("Access-Control-Allow-Origin")).isEqualTo(origin);
    assertThat(refused.getHeader("Access-Control-Expose-Headers")).isEqualTo("Retry-After");
  }

  @Test
  void thePlaceComesBackAfterEveryRequest() throws Exception {
    assertThat(answerWithToken(SERVED).getStatus()).isEqualTo(204);
    assertThat(answerWithToken(SERVED).getStatus()).isEqualTo(204);
    assertThatThrownBy(
            () ->
                answerWithToken(
                    (request, response) -> {
                      throw new IOException("the other side left");
                    }))
        .hasMessage("the other side left");
    assertThat(answerWithToken(SERVED).getStatus()).isEqualTo(204);
  }
}
