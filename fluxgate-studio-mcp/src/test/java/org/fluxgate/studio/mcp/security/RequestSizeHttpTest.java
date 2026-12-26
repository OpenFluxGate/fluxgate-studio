package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.Socket;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.node.ObjectNode;

/** The limit for request bodies, which is 262144 bytes unless configured otherwise. */
@StudioMcpHttpTest
class RequestSizeHttpTest {

  private static final int LIMIT = 262_144;

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  /** A well formed probe call whose JSON text has exactly the given number of bytes. */
  private static ObjectNode probeCallOfSize(int bytes) {
    ObjectNode params = McpTestClient.JSON.createObjectNode();
    params.put("name", ProbeToolConfiguration.PROBE_TOOL);
    ObjectNode arguments = McpTestClient.JSON.createObjectNode().put("marker", "");
    params.set("arguments", arguments);
    ObjectNode request = McpTestClient.request("tools/call", params);
    int padding = bytes - request.toString().getBytes(StandardCharsets.UTF_8).length;
    ((ObjectNode) request.path("params").path("arguments")).put("marker", "a".repeat(padding));
    assertThat(request.toString().getBytes(StandardCharsets.UTF_8)).hasSize(bytes);
    return request;
  }

  @Test
  void anAnnouncedLengthOverTheLimitIsRefusedOnEveryPathWithAndWithoutAToken() {
    String token = issuer.mint("size-announced");
    int callsBefore = ProbeToolConfiguration.calls();
    ObjectNode request = probeCallOfSize(LIMIT + 1);
    for (String path : List.of("/mcp", "/%6dcp", "/other", "/actuator/health")) {
      for (String bearer : new String[] {null, token}) {
        String name = path + (bearer == null ? " without token" : " with token");
        Reply reply =
            client.send("POST", path, McpTestClient.headers(request, bearer), request.toString());
        assertThat(reply.status()).as(name).isEqualTo(413);
        assertThat(reply.body()).as(name).isEmpty();
        assertThat(reply.headerValues("WWW-Authenticate")).as(name).isEmpty();
      }
    }
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
  }

  @Test
  void aBodyOfExactlyTheLimitIsServed() {
    String token = issuer.mint("size-exact");
    ObjectNode request = probeCallOfSize(LIMIT);
    Reply reply =
        client.send("POST", "/mcp", McpTestClient.headers(request, token), request.toString());
    assertThat(reply.status()).isEqualTo(200);
    assertThat(reply.structured().path("subject").asString()).isEqualTo("size-exact");
    assertThat(reply.structured().path("markerLength").asInt())
        .isEqualTo(request.path("params").path("arguments").path("marker").asString().length());
  }

  @Test
  void aBodyWithoutAnAnnouncedLengthIsCountedWhileItIsRead() {
    String token = issuer.mint("size-chunked");
    int callsBefore = ProbeToolConfiguration.calls();
    ObjectNode request = probeCallOfSize(LIMIT + 40_000);
    byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
    HttpRequest.BodyPublisher chunked =
        HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes));
    Reply reply = client.send("POST", "/mcp", McpTestClient.headers(request, token), chunked);
    assertThat(reply.status()).isEqualTo(413);
    assertThat(reply.body()).isEmpty();
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
  }

  @Test
  void aBodyWithoutAnAnnouncedLengthInsideTheLimitIsServed() {
    String token = issuer.mint("size-chunked-small");
    ObjectNode request = probeCallOfSize(4_000);
    byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
    HttpRequest.BodyPublisher chunked =
        HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes));
    Reply reply = client.send("POST", "/mcp", McpTestClient.headers(request, token), chunked);
    assertThat(reply.status()).isEqualTo(200);
    assertThat(reply.structured().path("subject").asString()).isEqualTo("size-chunked-small");
  }

  @Test
  void aLargeBodyWithoutATokenIsNeverRead() {
    ObjectNode request = probeCallOfSize(LIMIT + 40_000);
    byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
    HttpRequest.BodyPublisher chunked =
        HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes));
    Reply reply = client.send("POST", "/mcp", McpTestClient.headers(request, null), chunked);
    assertThat(reply.status()).isEqualTo(401);
    assertThat(reply.body()).isEmpty();
  }

  /** Only a POST may carry a body, so every other method is refused for its body. */
  @Test
  void aFormThatIsAnnouncedAndNeverSentIsRefusedWithoutWaitingForIt() throws Exception {
    for (String method : List.of("PUT", "PATCH", "DELETE", "POST")) {
      String refusal = "POST".equals(method) ? "HTTP/1.1 401" : "HTTP/1.1 413";
      try (Socket socket = new Socket("127.0.0.1", port)) {
        socket.setSoTimeout(5_000);
        String head =
            method
                + " /mcp HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type:"
                + " application/x-www-form-urlencoded\r\nContent-Length: 100\r\n\r\n";
        socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
        byte[] start = socket.getInputStream().readNBytes(refusal.length());
        assertThat(new String(start, StandardCharsets.US_ASCII)).as(method).isEqualTo(refusal);
      }
    }
  }

  @Test
  void aFormBodyIsNotReadForAToken() {
    String token = issuer.mint("size-form");
    String form = "access_token=" + token + "&padding=" + "a".repeat(1000);
    Reply reply =
        client.send(
            "POST", "/mcp", Map.of("Content-Type", "application/x-www-form-urlencoded"), form);
    assertThat(reply.status()).isEqualTo(401);
  }
}
