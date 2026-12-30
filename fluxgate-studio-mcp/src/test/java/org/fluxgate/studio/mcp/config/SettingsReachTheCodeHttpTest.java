package org.fluxgate.studio.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.exchange.AuthorizationServerHttp;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StubIssuer.ExchangeRecord;
import org.fluxgate.studio.mcp.support.StubIssuer.Script;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.upstream.AdminApiHttp;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.node.ObjectNode;

/**
 * An application whose settings differ from the defaults, to show that the code reads the settings
 * and not a value that happens to be the default. Every setting that no other test application
 * changes is changed here and has one assertion on its effect.
 */
@StudioMcpHttpTest
@TestPropertySource(
    properties = {
      "fluxgate.studio.mcp.resource-metadata-url=https://meta.fluxgate.test/document",
      "fluxgate.studio.mcp.jwk-set-uri="
          + "${fluxgate.studio.mcp.issuer-uri}/protocol/openid-connect/certs/settings",
      "fluxgate.studio.mcp.required-scope=studio.other",
      "fluxgate.studio.mcp.clock-skew=40s",
      "fluxgate.studio.mcp.exchange.token-endpoint="
          + "${fluxgate.studio.mcp.issuer-uri}/protocol/openid-connect/token/settings",
      "fluxgate.studio.mcp.exchange.audience=another-admin-api",
      "fluxgate.studio.mcp.exchange.allowed-roles=user,viewer",
      "fluxgate.studio.mcp.exchange.cache-max=0s",
      "fluxgate.studio.mcp.exchange.connect-timeout=1700ms",
      "fluxgate.studio.mcp.exchange.read-timeout=2900ms",
      "fluxgate.studio.mcp.admin-api.connect-timeout=1300ms",
      "fluxgate.studio.mcp.limits.max-request-bytes=4096",
      "fluxgate.studio.mcp.changes.check-redis-limits=false"
    })
class SettingsReachTheCodeHttpTest {

  private static final String CHALLENGE_END =
      "scope=\"studio.other\", resource_metadata=\"https://meta.fluxgate.test/document\"";

  @LocalServerPort private int port;

  @Autowired private AuthorizationServerHttp authorizationServer;
  @Autowired private AdminApiHttp adminApi;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  private StubIssuer.TokenSpec token(String subject) {
    return issuer.token(subject).scope("studio.other");
  }

  private Reply probe(String token) {
    return client.callTool(token, ProbeToolConfiguration.PROBE_TOOL, Map.of("marker", "settings"));
  }

  private static void assertGranted(Reply reply, String name) {
    assertThat(reply.status()).as(name).isEqualTo(200);
    assertThat(reply.structured().path("upstream").asString()).as(name).isEqualTo("GRANTED");
  }

  @Test
  void theConfiguredScopeAndMetadataAddressAreTheOnesThatCount() {
    issuer.script("settings-scope", Script.user().withAudience("another-admin-api"));
    assertGranted(probe(issuer.mint(token("settings-scope"))), "the configured scope");

    Reply defaultScope = probe(issuer.mint(issuer.token("settings-scope").scope("studio.read")));
    assertThat(defaultScope.status()).isEqualTo(403);
    assertThat(defaultScope.header("WWW-Authenticate")).endsWith(CHALLENGE_END);

    assertThat(probe(null).header("WWW-Authenticate"))
        .isEqualTo(
            "Bearer resource_metadata=\"https://meta.fluxgate.test/document\","
                + " scope=\"studio.other\"");
  }

  @Test
  void theConfiguredSkewCountsForBothKindsOfToken() {
    String judgedByTheIssuer = "no longer accepted by the authorization server";
    Reply inside = probe(issuer.mint(token("settings-skew-in").expiresIn(-25)));
    assertThat(inside.header("WWW-Authenticate")).contains(judgedByTheIssuer);
    Reply outside = probe(issuer.mint(token("settings-skew-out").expiresIn(-45)));
    assertThat(outside.status()).isEqualTo(401);
    assertThat(outside.header("WWW-Authenticate")).doesNotContain(judgedByTheIssuer);

    Script exchanged = Script.user().withAudience("another-admin-api");
    issuer.script("settings-skew-exchanged", exchanged.withLifetime(-25));
    assertGranted(probe(issuer.mint(token("settings-skew-exchanged"))), "inside the skew");
    issuer.script("settings-skew-exchanged", exchanged.withLifetime(-45));
    ToolAssertions.assertToolError(
        probe(issuer.mint(token("settings-skew-exchanged"))), "backend_error");
  }

  @Test
  void theExchangeRunsAsConfigured() {
    String subject = "settings-exchange";
    issuer.script(subject, Script.user().withAudience("another-admin-api").withRoles("viewer"));
    String token = issuer.mint(token(subject));
    assertGranted(probe(token), "another role and another audience");
    assertGranted(probe(token), "the same token again");

    List<ExchangeRecord> records = issuer.exchangesOf(subject);
    assertThat(records).as("a bound of zero keeps nothing").hasSize(2);
    assertThat(records.get(0).parameters()).containsEntry("audience", "another-admin-api");
    assertThat(issuer.requestedPaths())
        .contains(
            "/realms/fluxgate/protocol/openid-connect/certs/settings",
            "/realms/fluxgate/protocol/openid-connect/token/settings");

    issuer.script("settings-default-audience", Script.user());
    ToolAssertions.assertToolError(
        probe(issuer.mint(token("settings-default-audience"))), "backend_error");
  }

  /** The test of the check brings the class along by itself, so it cannot tell. */
  @Test
  void theCheckOfTheListenAddressIsPartOfTheServer(@Autowired ApplicationContext application) {
    assertThat(application.getBeansOfType(ListenAddressCheck.class)).hasSize(1);
  }

  @Test
  void theConfiguredTimeoutsAreTheOnesOfTheClients() {
    HttpClient exchange = (HttpClient) ReflectionTestUtils.getField(authorizationServer, "client");
    assertThat(exchange.connectTimeout()).contains(Duration.ofMillis(1_700));
    assertThat(ReflectionTestUtils.getField(authorizationServer, "readTimeout"))
        .isEqualTo(Duration.ofMillis(2_900));
    HttpClient upstream = (HttpClient) ReflectionTestUtils.getField(adminApi, "httpClient");
    assertThat(upstream.connectTimeout()).contains(Duration.ofMillis(1_300));
  }

  @Test
  void theConfiguredRequestLimitHoldsForClientsOfBothKinds() {
    issuer.script("settings-size", Script.user().withAudience("another-admin-api"));
    String token = issuer.mint(token("settings-size"));
    for (boolean older : new boolean[] {false, true}) {
      for (int bytes : new int[] {4_096, 4_097}) {
        ObjectNode params = McpTestClient.JSON.createObjectNode();
        params.put("name", ProbeToolConfiguration.PROBE_TOOL);
        params.putObject("arguments").put("marker", "");
        ObjectNode request = McpTestClient.request("tools/call", params);
        Map<String, String> headers = new LinkedHashMap<>(McpTestClient.headers(request, token));
        if (older) {
          ((ObjectNode) request.path("params")).remove("_meta");
          headers.keySet().removeIf(name -> name.toLowerCase().startsWith("mcp-"));
        }
        int missing = bytes - request.toString().getBytes(StandardCharsets.UTF_8).length;
        ((ObjectNode) request.path("params").path("arguments")).put("marker", "a".repeat(missing));
        Reply reply = client.send("POST", "/mcp", headers, request.toString());
        assertThat(reply.status())
            .as("%s bytes, older client %s", bytes, older)
            .isEqualTo(bytes == 4_096 ? 200 : 413);
      }
    }
  }

  /** Both tools that prepare a change read this setting, each one by itself. */
  @Test
  void limitsThatRedisCannotCountArePreparedOnceTheCheckIsOff() {
    String subject = "settings-large-limit";
    issuer.script(subject, Script.user().withAudience("another-admin-api"));
    TestEnvironment.adminApi()
        .subject(subject)
        .serve("rule.found-scoped.user", "active.published.user")
        .answer(
            "GET",
            "/api/rules/large?ruleSetId=checkout-api",
            404,
            "{\"status\":404,\"message\":\"Rule not found\"}")
        .answer(
            "GET",
            "/api/rules?page=0&size=1&ruleSetId=checkout-api",
            200,
            "{\"content\":[],\"page\":0,\"size\":1,\"totalElements\":1}");
    String token = issuer.mint(token(subject));
    Map<String, Object> arguments =
        new LinkedHashMap<>(
            Map.of(
                "ruleId",
                "checkout-api-per-user",
                "ruleSetId",
                "checkout-api",
                "limits",
                List.of(Map.of("windowSeconds", 86_400, "capacity", 1_000_000))));
    Reply change = client.callTool(token, ToolNames.PREPARE_RULE_CHANGE, arguments);
    arguments.putAll(Map.of("ruleId", "large", "name", "Large", "scope", "PER_IP"));
    Reply rule = client.callTool(token, ToolNames.PREPARE_NEW_RULE, arguments);

    assertThat(List.of(change, rule))
        .allSatisfy(
            reply ->
                assertThat(reply.structured().path("reviewUrl").asString())
                    .contains("limit.86400=1000000.TOKEN_BUCKET"));
  }
}
