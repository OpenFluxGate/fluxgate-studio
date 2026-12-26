package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockPart;

/** What the rest of the server still sees of a request. */
class NarrowRequestFilterTest {

  private final MockHttpServletRequest sent = new MockHttpServletRequest("POST", "/mcp");

  private HttpServletRequest shown() throws Exception {
    HttpServletRequest[] shown = new HttpServletRequest[1];
    new NarrowRequestFilter()
        .doFilter(
            sent,
            new MockHttpServletResponse(),
            (request, response) -> shown[0] = (HttpServletRequest) request);
    return shown[0];
  }

  private static List<String> lines(HttpServletRequest request, String name) {
    return Collections.list(request.getHeaders(name));
  }

  @Test
  void parametersAndPartsAreNotThere() throws Exception {
    sent.addParameter("name", "value");
    sent.addPart(new MockPart("part", new byte[] {1}));
    HttpServletRequest shown = shown();
    assertThat(shown.getParameter("name")).isNull();
    assertThat(shown.getParameterValues("name")).isNull();
    assertThat(shown.getParameterNames().hasMoreElements()).isFalse();
    assertThat(shown.getParameterMap()).isEmpty();
    assertThat(shown.getPart("part")).isNull();
    assertThat(shown.getParts()).isEmpty();
  }

  @Test
  void repeatedLinesOfAHeaderThatMirrorsTheBodyAreOneLine() throws Exception {
    for (String name : List.of("MCP-Protocol-Version", "Mcp-Method", "Mcp-Name")) {
      sent.addHeader(name, "fits");
      sent.addHeader(name, "other");
      sent.addHeader(name, "fits");
    }
    HttpServletRequest shown = shown();
    for (String name : List.of("mcp-protocol-version", "Mcp-Method", "MCP-NAME")) {
      assertThat(shown.getHeader(name)).as(name).isEqualTo("fits, other, fits");
      assertThat(lines(shown, name)).as(name).containsExactly("fits, other, fits");
    }
  }

  @Test
  void everyOtherHeaderStaysAsItWasSent() throws Exception {
    sent.addHeader("Mcp-Name", "once");
    sent.addHeader("Accept", "application/json");
    sent.addHeader("Accept", "text/event-stream");
    HttpServletRequest shown = shown();
    assertThat(shown.getHeader("Mcp-Name")).isEqualTo("once");
    assertThat(lines(shown, "Mcp-Name")).containsExactly("once");
    assertThat(shown.getHeader("Mcp-Method")).isNull();
    assertThat(lines(shown, "Mcp-Method")).isEmpty();
    assertThat(shown.getHeader("Accept")).isEqualTo("application/json");
    assertThat(lines(shown, "Accept")).containsExactly("application/json", "text/event-stream");
  }
}
