package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;

/** Failures inside the security layer give away nothing about the inside of the server. */
@StudioMcpHttpTest
class SecurityFailureHttpTest {

  private static final List<String> INTERNALS =
      List.of(
          "Exception",
          "org.spring",
          "org.fluxgate",
          "com.nimbusds",
          "java.",
          "\tat ",
          "JWK",
          "jwk",
          "127.0.0.1",
          "realms");

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  @Test
  void aRequestThatTheTransportRefusesCarriesNoInternals() {
    String token = issuer.mint("failure-transport");
    Reply notJson =
        client.send(
            "POST",
            "/mcp",
            Map.of(
                "Authorization",
                "Bearer " + token,
                "Content-Type",
                "application/json",
                "Accept",
                "application/json, text/event-stream",
                "MCP-Protocol-Version",
                McpTestClient.MODERN,
                "Mcp-Method",
                "tools/list"),
            "{this is not json");
    assertThat(notJson.status()).isBetween(400, 499);
    assertThat(notJson.body()).doesNotContain(INTERNALS.toArray(String[]::new));
    assertThat(notJson.body().contains(token)).isFalse();

    Reply unknownTool = client.callTool(token, "no_such_tool", Map.of());
    assertThat(unknownTool.body()).doesNotContain(INTERNALS.toArray(String[]::new));
    assertThat(unknownTool.body().contains(token)).isFalse();
  }

  @Test
  void aDirectRequestToTheErrorPageStaysDenied() {
    assertThat(client.get("/error", Map.of()).status()).isEqualTo(401);
    String token = issuer.mint("failure-error-page");
    Reply reply = client.get("/error", Map.of("Authorization", "Bearer " + token));
    assertThat(reply.status()).isEqualTo(404);
    assertThat(reply.body()).isEmpty();
  }
}
