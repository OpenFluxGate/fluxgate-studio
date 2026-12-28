package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.RawReply;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/** The protected resource metadata document and the health answer, both open without a token. */
@StudioMcpHttpTest
class MetadataHttpTest {

  private static final String ROOT = "/.well-known/oauth-protected-resource";

  @LocalServerPort private int port;

  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  private static List<String> texts(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(value -> values.add(value.asString()));
    return values;
  }

  private static void assertFixedDocument(JsonNode document) {
    assertThat(document.propertyNames())
        .containsExactlyInAnyOrder(
            "resource",
            "authorization_servers",
            "scopes_supported",
            "bearer_methods_supported",
            "resource_name");
    assertThat(document.path("resource").asString()).isEqualTo(TestEnvironment.PUBLIC_URL);
    assertThat(texts(document.path("authorization_servers")))
        .containsExactly(TestEnvironment.issuer().issuer());
    assertThat(texts(document.path("scopes_supported"))).containsExactly("studio.read");
    assertThat(texts(document.path("bearer_methods_supported"))).containsExactly("header");
    assertThat(document.path("resource_name").asString()).isEqualTo("FluxGate Studio MCP");
  }

  @Test
  void theDocumentIsTheSameAtTheRootAndAtEverySubPath() {
    for (String path : List.of(ROOT, ROOT + "/mcp", ROOT + "/any/other/path")) {
      Reply reply = client.get(path, Map.of());
      assertThat(reply.status()).as(path).isEqualTo(200);
      assertThat(reply.header("Content-Type")).as(path).startsWith("application/json");
      assertFixedDocument(reply.json());
      assertThat(reply.headerValues("Set-Cookie")).as(path).isEmpty();
    }
  }

  @Test
  void noFieldFollowsTheHostHeaderOrAForwardedHeader() {
    Map<String, String> spoofed = new LinkedHashMap<>();
    spoofed.put("Host", "evil.example");
    spoofed.put("X-Forwarded-Host", "evil.example");
    spoofed.put("X-Forwarded-Proto", "https");
    spoofed.put("X-Forwarded-Port", "8443");
    spoofed.put("X-Forwarded-Prefix", "/evil");
    spoofed.put("Forwarded", "host=evil.example;proto=https");
    for (String path : List.of(ROOT, ROOT + "/mcp")) {
      RawReply reply = client.raw("GET", path, spoofed, null);
      assertThat(reply.status()).as(path).isEqualTo(200);
      assertFixedDocument(reply.json());
      assertThat(reply.body()).as(path).doesNotContain("evil");
    }
  }

  @Test
  void theChallengeDoesNotFollowTheHostHeaderOrAForwardedHeader() {
    Map<String, String> spoofed = new LinkedHashMap<>();
    spoofed.put("Host", "evil.example");
    spoofed.put("X-Forwarded-Host", "evil.example");
    spoofed.put("X-Forwarded-Proto", "https");
    spoofed.put("Content-Type", "application/json");
    RawReply reply = client.raw("POST", "/mcp", spoofed, McpTestClient.listToolsBody());
    assertThat(reply.status()).isEqualTo(401);
    assertThat(reply.header("WWW-Authenticate"))
        .isEqualTo(
            "Bearer resource_metadata=\""
                + TestEnvironment.RESOURCE_METADATA_URL
                + "\", scope=\"studio.read\"");
  }

  @Test
  void onlyGetReadsTheDocument() {
    Reply post = client.send("POST", ROOT, Map.of("Content-Type", "application/json"), "{}");
    assertThat(post.status()).isEqualTo(401);
    assertThat(post.body()).isEmpty();
  }

  @Test
  void healthAnswersTheStatusAloneWithoutAToken() {
    Reply reply = client.get("/actuator/health", Map.of());
    assertThat(reply.status()).isEqualTo(200);
    assertThat(reply.json().propertyNames()).containsExactly("status");
    assertThat(reply.json().path("status").asString()).isEqualTo("UP");
    assertThat(reply.headerValues("Set-Cookie")).isEmpty();
  }

  @Test
  void healthIsOpenForGetOnlyAndItsSubPathsAreNot() {
    Reply post =
        client.send("POST", "/actuator/health", Map.of("Content-Type", "application/json"), "{}");
    assertThat(post.status()).isEqualTo(401);
    for (String path : List.of("/actuator/health/liveness", "/actuator/health/readiness")) {
      assertThat(client.get(path, Map.of()).status()).as(path).isEqualTo(401);
    }
  }
}
