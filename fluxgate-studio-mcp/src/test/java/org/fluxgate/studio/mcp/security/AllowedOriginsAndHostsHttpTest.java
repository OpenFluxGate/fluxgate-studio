package org.fluxgate.studio.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.server.McpTransportContextExtractor;
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import io.modelcontextprotocol.server.transport.HeaderAccessor;
import io.modelcontextprotocol.server.transport.ServerHttpHeaderValidator;
import io.modelcontextprotocol.server.transport.ServerTransportSecurityException;
import io.modelcontextprotocol.server.transport.ServerTransportSecurityValidator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.fluxgate.studio.mcp.context.CallContextExtractor;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.RawReply;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.node.ObjectNode;

/** An application that lists two origins and one host. */
@StudioMcpHttpTest
@TestPropertySource(
    properties = {
      "fluxgate.studio.mcp.allowed-origins=https://studio.fluxgate.test,http://localhost:3000",
      "fluxgate.studio.mcp.allowed-hosts=mcp.fluxgate.test"
    })
class AllowedOriginsAndHostsHttpTest {

  private static final String LISTED_ORIGIN = "https://studio.fluxgate.test";
  private static final String LISTED_HOST = "mcp.fluxgate.test";

  @LocalServerPort private int port;

  @Autowired private ApplicationContext context;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  private RawReply post(String target, String token, String origin, String host) {
    ObjectNode params = McpTestClient.JSON.createObjectNode();
    params.put("name", ProbeToolConfiguration.PROBE_TOOL);
    params.set("arguments", McpTestClient.JSON.createObjectNode().put("marker", "origin"));
    ObjectNode request = McpTestClient.request("tools/call", params);
    Map<String, String> headers = new LinkedHashMap<>(McpTestClient.headers(request, token));
    if (origin != null) {
      headers.put("Origin", origin);
    }
    if (host != null) {
      headers.put("Host", host);
    }
    return client.raw("POST", target, headers, request.toString());
  }

  @Test
  void aListedOriginAndAListedHostReachTheEndpoint() {
    String token = issuer.mint("origin-listed");
    for (String origin : List.of(LISTED_ORIGIN, "http://localhost:3000")) {
      RawReply reply = post("/mcp", token, origin, LISTED_HOST);
      assertThat(reply.status()).as(origin).isEqualTo(200);
      assertThat(reply.json().path("result").path("structuredContent").path("subject").asString())
          .isEqualTo("origin-listed");
      assertThat(reply.header("Access-Control-Allow-Origin")).as(origin).isEqualTo(origin);
      assertThat(reply.header("Access-Control-Allow-Credentials")).as(origin).isNull();
    }
    assertThat(post("/mcp", token, null, LISTED_HOST).status()).isEqualTo(200);
  }

  @Test
  void aBrowserCanReadTheChallengeOfARefusedRequest() {
    RawReply reply = post("/mcp", null, LISTED_ORIGIN, LISTED_HOST);
    assertThat(reply.status()).isEqualTo(401);
    assertThat(reply.header("WWW-Authenticate")).startsWith("Bearer resource_metadata=");
    assertThat(reply.header("Access-Control-Allow-Origin")).isEqualTo(LISTED_ORIGIN);
    assertThat(reply.header("Access-Control-Expose-Headers"))
        .isEqualTo("WWW-Authenticate, Retry-After");
  }

  /** The filter for the size stands in front of the rules for browsers. */
  @Test
  void aBrowserCanReadThatABodyIsTooLarge() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Host", LISTED_HOST);
    headers.put("Origin", LISTED_ORIGIN);
    headers.put("Content-Type", "application/json");
    RawReply reply = client.raw("POST", "/mcp", headers, "x".repeat(300_000));
    assertThat(reply.status()).isEqualTo(413);
    assertThat(reply.header("Access-Control-Allow-Origin")).isEqualTo(LISTED_ORIGIN);
    assertThat(reply.header("Vary")).isEqualTo("Origin");
  }

  @Test
  void aPreflightRequestOfAListedOriginIsAnsweredWithoutAToken() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Host", LISTED_HOST);
    headers.put("Origin", LISTED_ORIGIN);
    headers.put("Access-Control-Request-Method", "POST");
    headers.put(
        "Access-Control-Request-Headers",
        "accept, authorization, content-type, last-event-id, mcp-method, mcp-name,"
            + " mcp-protocol-version, mcp-session-id");
    RawReply reply = client.raw("OPTIONS", "/mcp", headers, null);
    assertThat(reply.status()).isEqualTo(200);
    assertThat(reply.header("Access-Control-Allow-Origin")).isEqualTo(LISTED_ORIGIN);
    assertThat(reply.header("Access-Control-Allow-Methods")).contains("POST");
    assertThat(reply.header("Access-Control-Allow-Headers").toLowerCase(Locale.ROOT))
        .contains(
            "accept",
            "authorization",
            "content-type",
            "last-event-id",
            "mcp-method",
            "mcp-name",
            "mcp-protocol-version",
            "mcp-session-id");
    assertThat(reply.header("Access-Control-Allow-Credentials")).isNull();
    assertThat(reply.header("Set-Cookie")).isNull();
  }

  @Test
  void aPreflightRequestForAMethodOrHeaderThatIsNotAllowedIsRefused() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Host", LISTED_HOST);
    headers.put("Origin", LISTED_ORIGIN);
    headers.put("Access-Control-Request-Method", "DELETE");
    assertThat(client.raw("OPTIONS", "/mcp", headers, null).status()).isEqualTo(403);

    headers.put("Access-Control-Request-Method", "POST");
    headers.put("Access-Control-Request-Headers", "x-not-a-header-of-the-protocol");
    assertThat(client.raw("OPTIONS", "/mcp", headers, null).status()).isEqualTo(403);
  }

  @Test
  void anOriginThatIsNotListedIsRefusedWithAndWithoutAToken() {
    String token = issuer.mint("origin-unlisted");
    int callsBefore = ProbeToolConfiguration.calls();
    for (String origin :
        List.of(
            "https://evil.example",
            "https://studio.fluxgate.test.evil.example",
            "http://studio.fluxgate.test",
            "https://studio.fluxgate.test:8443",
            "http://localhost:3001",
            "null")) {
      for (String target : List.of("/mcp", "/%6dcp", "/actuator/health", "/other")) {
        for (String bearer : new String[] {null, token}) {
          String name = origin + " " + target + (bearer == null ? " without" : " with") + " token";
          RawReply reply = post(target, bearer, origin, LISTED_HOST);
          assertThat(reply.status()).as(name).isEqualTo(403);
          assertThat(reply.header("Access-Control-Allow-Origin")).as(name).isNull();
          assertThat(reply.header("WWW-Authenticate")).as(name).isNull();
        }
      }
    }
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
  }

  @Test
  void aHostThatIsNotListedIsAnswered421WithAndWithoutAToken() {
    String token = issuer.mint("host-unlisted");
    int callsBefore = ProbeToolConfiguration.calls();
    for (String host :
        List.of("evil.example", "mcp.fluxgate.test.evil.example", "127.0.0.1:" + port)) {
      for (String target : List.of("/mcp", "/%6dcp", "/mcp;x=1", "/actuator/health", "/other")) {
        for (String bearer : new String[] {null, token}) {
          String name = host + " " + target + (bearer == null ? " without" : " with") + " token";
          RawReply reply = post(target, bearer, null, host);
          assertThat(reply.status()).as(name).isEqualTo(421);
          assertThat(reply.header("WWW-Authenticate")).as(name).isNull();
        }
      }
    }
    assertThat(ProbeToolConfiguration.calls()).isEqualTo(callsBefore);
  }

  @Test
  void theUsualClientIsRefusedBecauseItsHostIsTheListenAddress() {
    Reply health = client.get("/actuator/health", Map.of());
    assertThat(health.status()).isEqualTo(421);
    Reply metadata = client.get("/.well-known/oauth-protected-resource", Map.of());
    assertThat(metadata.status()).isEqualTo(421);
  }

  @Test
  void aListedHostReadsHealthAndMetadata() {
    Map<String, String> headers = Map.of("Host", LISTED_HOST);
    assertThat(client.raw("GET", "/actuator/health", headers, null).status()).isEqualTo(200);
    RawReply metadata = client.raw("GET", "/.well-known/oauth-protected-resource", headers, null);
    assertThat(metadata.status()).isEqualTo(200);
    assertThat(metadata.json().path("resource").asString()).isEqualTo(TestEnvironment.PUBLIC_URL);
  }

  /** The status of the refusal, or zero when the headers pass. */
  private static int refusal(ServerHttpHeaderValidator validator, String origin, String host) {
    Map<String, List<String>> headers = Map.of("origin", List.of(origin), "host", List.of(host));
    HeaderAccessor accessor =
        new HeaderAccessor() {
          @Override
          public List<String> getHeader(String name) {
            return headers.getOrDefault(name.toLowerCase(Locale.ROOT), List.of());
          }

          @Override
          public List<String> getHeaderNames() {
            return List.copyOf(headers.keySet());
          }
        };
    try {
      validator.validate(accessor);
      return 0;
    } catch (ServerTransportSecurityException refused) {
      return refused.getStatusCode();
    }
  }

  @Test
  void bothTransportsGetTheSameListsThroughTheOneValidatorBean() {
    ServerHttpHeaderValidator validator =
        context.getBeanProvider(ServerHttpHeaderValidator.class).getIfUnique();
    assertThat(validator).isInstanceOf(DefaultServerTransportSecurityValidator.class);
    assertThat(context.getBeanProvider(ServerTransportSecurityValidator.class).getIfUnique())
        .isSameAs(validator);
    assertThat(context.getBeanProvider(McpTransportContextExtractor.class).getIfUnique())
        .isInstanceOf(CallContextExtractor.class);

    assertThat(refusal(validator, LISTED_ORIGIN, LISTED_HOST)).isZero();
    assertThat(refusal(validator, "http://localhost:3000", LISTED_HOST)).isZero();
    assertThat(refusal(validator, "https://evil.example", LISTED_HOST)).isEqualTo(403);
    assertThat(refusal(validator, LISTED_ORIGIN, "evil.example")).isEqualTo(421);
  }
}
