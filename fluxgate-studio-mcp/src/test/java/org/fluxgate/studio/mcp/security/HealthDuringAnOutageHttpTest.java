package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * An application that reaches neither the authorization server nor the Admin API is still up, and
 * so is one whose disk is full. No disk of a test machine has the free space that this one asks
 * for.
 */
@StudioMcpHttpTest
@TestPropertySource(properties = "management.health.diskspace.threshold=8000000TB")
class HealthDuringAnOutageHttpTest {

  @LocalServerPort private int port;

  @DynamicPropertySource
  static void nobodyListens(DynamicPropertyRegistry registry) throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      String closed = "http://127.0.0.1:" + socket.getLocalPort();
      registry.add("fluxgate.studio.mcp.admin-api.base-url", () -> closed);
      registry.add("fluxgate.studio.mcp.jwk-set-uri", () -> closed + "/certs");
      registry.add("fluxgate.studio.mcp.exchange.token-endpoint", () -> closed + "/token");
    }
  }

  @Test
  void healthDependsOnNoOtherServerAndOnNoDisk() {
    Reply reply = new McpTestClient(port).get("/actuator/health", Map.of());
    assertThat(reply.status()).isEqualTo(200);
    assertThat(reply.body()).isEqualTo("{\"status\":\"UP\"}");
  }
}
