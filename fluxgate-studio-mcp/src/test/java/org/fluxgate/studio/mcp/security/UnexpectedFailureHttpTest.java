package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.convention.TestBean;
import tools.jackson.databind.JsonNode;

/**
 * An application whose token check fails in a way that nobody planned for. The exception leaves the
 * filter chain, and the answer shows the status and the path and nothing from inside the server.
 */
@StudioMcpHttpTest
class UnexpectedFailureHttpTest {

  @TestBean private JwtDecoder jwtDecoder;

  @LocalServerPort private int port;

  static JwtDecoder jwtDecoder() {
    return token -> {
      throw new IllegalStateException("something from inside");
    };
  }

  @Test
  void theAnswerIsTheBareErrorBodyWithoutAChallenge() {
    String token = TestEnvironment.issuer().mint("unexpected-failure");
    Reply reply = new McpTestClient(port).listTools(token);
    assertThat(reply.status()).isEqualTo(500);
    assertThat(reply.headerValues("WWW-Authenticate")).isEmpty();
    assertThat(reply.headerValues("Set-Cookie")).isEmpty();
    JsonNode body = reply.json();
    assertThat(body.propertyNames())
        .containsExactlyInAnyOrder("timestamp", "status", "error", "path");
    assertThat(body.path("status").asInt()).isEqualTo(500);
    assertThat(body.path("error").asString()).isEqualTo("Internal Server Error");
    assertThat(body.path("path").asString()).isEqualTo("/mcp");
  }
}
