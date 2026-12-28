package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.RawReply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Origin rule and the deny by default rule on every spelling of a path. Requests are written on
 * a socket, so that the request target reaches the server exactly as spelled here. This application
 * allows no origin at all, which is the default.
 */
@StudioMcpHttpTest
class OriginAndPathHttpTest {

  private static final String PLAIN_CHALLENGE =
      "Bearer resource_metadata=\""
          + TestEnvironment.RESOURCE_METADATA_URL
          + "\", scope=\"studio.read\"";

  /** Spellings that the firewall of the security chain refuses as a whole. */
  private static final List<String> MALFORMED = List.of("/mcp;x=1", "//mcp", "/mcp/../mcp");

  /** Places that exist for nobody. */
  private static final List<String> DENIED =
      List.of(
          "/mcp/",
          "/MCP",
          "/error",
          "/actuator",
          "/actuator/env",
          "/",
          "/mcp/extra",
          "/login",
          "/logout");

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  private RawReply post(String target, String token, String origin) {
    ObjectNode params = McpTestClient.JSON.createObjectNode();
    params.put("name", ProbeToolConfiguration.PROBE_TOOL);
    params.set("arguments", McpTestClient.JSON.createObjectNode().put("marker", "path"));
    ObjectNode request = McpTestClient.request("tools/call", params);
    Map<String, String> headers = new LinkedHashMap<>(McpTestClient.headers(request, token));
    if (origin != null) {
      headers.put("Origin", origin);
    }
    return client.raw("POST", target, headers, request.toString());
  }

  private static void assertBareErrorBody(RawReply reply, int status, String name) {
    JsonNode body = reply.json();
    assertThat(body.propertyNames())
        .as(name)
        .containsExactlyInAnyOrder("timestamp", "status", "error", "path");
    assertThat(body.path("status").asInt()).as(name).isEqualTo(status);
    assertThat(reply.body()).as(name).doesNotContain("Exception", "org.spring", "java.", "\tat ");
  }

  @Test
  void aRequestWithAnOriginThatIsNotListedIsRefusedOnEverySpellingWithAndWithoutAToken() {
    String token = issuer.mint("origin-refused");
    int callsBefore = ProbeToolConfiguration.calls();
    int exchangesBefore = issuer.exchanges().size();
    List<String> targets =
        List.of(
            "/mcp",
            "/%6dcp",
            "/%6Dcp",
            "/mcp;x=1",
            "//mcp",
            "/mcp/",
            "/MCP",
            "/mcp/../mcp",
            "/error",
            "/actuator",
            "/actuator/env",
            "/actuator/health",
            "/.well-known/oauth-protected-resource",
            "/.well-known/oauth-protected-resource/mcp");
    for (String target : targets) {
      for (String bearer : new String[] {null, token}) {
        for (String origin : List.of("https://evil.example", "http://localhost:3000", "null")) {
          String name = target + (bearer == null ? " without" : " with") + " token, " + origin;
          RawReply reply = post(target, bearer, origin);
          assertThat(reply.status()).as(name).isEqualTo(403);
          assertThat(reply.header("WWW-Authenticate")).as(name).isNull();
          assertThat(reply.header("Set-Cookie")).as(name).isNull();
          assertThat(reply.header("Access-Control-Allow-Origin")).as(name).isNull();
        }
      }
    }
    for (String target : List.of("/actuator/health", "/.well-known/oauth-protected-resource")) {
      RawReply reply = client.raw("GET", target, Map.of("Origin", "https://evil.example"), null);
      assertThat(reply.status()).as("GET " + target).isEqualTo(403);
    }
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
    assertThat(issuer.exchanges()).hasSize(exchangesBefore);
  }

  @Test
  void aPreflightRequestIsRefusedWhenNoOriginIsAllowed() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Origin", "https://studio.fluxgate.test");
    headers.put("Access-Control-Request-Method", "POST");
    headers.put("Access-Control-Request-Headers", "authorization, content-type");
    RawReply reply = client.raw("OPTIONS", "/mcp", headers, null);
    assertThat(reply.status()).isEqualTo(403);
    assertThat(reply.header("Access-Control-Allow-Origin")).isNull();
  }

  @Test
  void theEncodedSpellingOfTheEndpointIsTreatedExactlyLikeTheEndpoint() {
    String token = issuer.mint("path-encoded");
    for (String target : List.of("/mcp", "/%6dcp", "/%6Dcp", "/m%63p")) {
      RawReply without = post(target, null, null);
      assertThat(without.status()).as(target).isEqualTo(401);
      assertThat(without.header("WWW-Authenticate")).as(target).isEqualTo(PLAIN_CHALLENGE);
      assertThat(without.body()).as(target).isEmpty();

      RawReply invalid = post(target, "this-is-not-a-token", null);
      assertThat(invalid.status()).as(target).isEqualTo(401);

      RawReply noScope = post(target, issuer.mint(issuer.token("path-noscope").scope("x")), null);
      assertThat(noScope.status()).as(target).isEqualTo(403);
      assertThat(noScope.header("WWW-Authenticate")).as(target).contains("insufficient_scope");

      RawReply with = post(target, token, null);
      assertThat(with.status()).as(target).isEqualTo(200);
      JsonNode seen = with.json().path("result").path("structuredContent");
      assertThat(seen.path("subject").asString()).as(target).isEqualTo("path-encoded");
      assertThat(seen.path("upstream").asString()).as(target).isEqualTo("GRANTED");
    }
  }

  @Test
  void aSpellingThatTheFirewallRefusesIsAnswered400WithTheBareErrorBody() {
    String token = issuer.mint("path-malformed");
    int callsBefore = ProbeToolConfiguration.calls();
    for (String target : MALFORMED) {
      for (String bearer : new String[] {null, token, "this-is-not-a-token"}) {
        String name = target + (bearer == null ? " without token" : " with a token");
        RawReply reply = post(target, bearer, null);
        assertThat(reply.status()).as(name).isEqualTo(400);
        assertThat(reply.header("WWW-Authenticate")).as(name).isNull();
        assertThat(reply.header("Set-Cookie")).as(name).isNull();
        assertBareErrorBody(reply, 400, name);
      }
    }
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
  }

  @Test
  void everyOtherPlaceIsDeniedWithAndWithoutAToken() {
    String token = issuer.mint("path-denied");
    String withoutScope = issuer.mint(issuer.token("path-denied").scope("x"));
    int callsBefore = ProbeToolConfiguration.calls();
    for (String target : DENIED) {
      RawReply without = post(target, null, null);
      assertThat(without.status()).as(target).isEqualTo(401);
      assertThat(without.header("WWW-Authenticate")).as(target).isEqualTo(PLAIN_CHALLENGE);
      assertThat(without.body()).as(target).isEmpty();

      RawReply noScope = post(target, withoutScope, null);
      assertThat(noScope.status()).as(target).isEqualTo(403);
      assertThat(noScope.header("WWW-Authenticate")).as(target).contains("insufficient_scope");
      assertThat(noScope.body()).as(target).isEmpty();

      RawReply with = post(target, token, null);
      assertThat(with.status()).as(target).isEqualTo(404);
      assertThat(with.header("WWW-Authenticate")).as(target).isNull();
      assertThat(with.body()).as(target).isEmpty();

      RawReply get = client.raw("GET", target, Map.of("Authorization", "Bearer " + token), null);
      assertThat(get.status()).as("GET " + target).isEqualTo(404);
      assertThat(get.body()).as("GET " + target).isEmpty();
    }
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
  }

  @Test
  void anEmptyOriginHeaderCountsAsNoOrigin() {
    String token = issuer.mint("origin-empty");
    assertThat(post("/mcp", token, "").status()).isEqualTo(200);
    assertThat(post("/mcp", null, "").status()).isEqualTo(401);
  }
}
