package org.fluxgate.studio.mcp.tools.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.Golden;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubAdminApi.Fault;
import org.fluxgate.studio.mcp.support.StubAdminApi.Recorded;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StubIssuer.Mode;
import org.fluxgate.studio.mcp.support.StubIssuer.Script;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.support.UpstreamOutcomeChecks;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.upstream.AdminEndpoint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The access tool through real HTTP against the stub Admin API. This class is the pattern for the
 * tests of every tool. It holds the golden outputs against the captured answers, the check against
 * the declared output schema, the privacy of the output, what goes to the Admin API, the arguments,
 * and every outcome of the Admin API with the tool error it becomes.
 */
@StudioMcpHttpTest
class GetAccessToolHttpTest {

  private static final String TOOL = ToolNames.GET_ACCESS;
  private static final String FAILED = "The Studio Admin API failed to answer the request.";
  private static final String NO_ANSWER = "The Studio Admin API did not answer in time.";
  private static final String MISCONFIGURED =
      "The server is not set up correctly. An operator has to check its log.";

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  private Reply call(String token) {
    return client.callTool(token, TOOL, Map.of());
  }

  private JsonNode golden(String subject, String fixture, String goldenName) {
    adminApi.subject(subject).serve(fixture);
    String token = issuer.mint(subject);
    Reply reply = call(token);
    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    Golden.assertMatches(goldenName, payload);
    assertPrivate(reply);
    return payload;
  }

  // The answer of the Admin API names the account and the person. Neither may travel on.
  private static void assertPrivate(Reply reply) {
    assertThat(reply.structured().propertyNames())
        .containsExactly("roles", "menus", "availableTools", "readOnly", "meta");
    assertThat(reply.text())
        .doesNotContain(
            "username",
            "\"name\"",
            "Normal User",
            "Admin User",
            "canWrite",
            "menuPolicyUnavailable",
            "\"user\"",
            "\"admin\"");
    assertThat(reply.body())
        .doesNotContain(
            "username", "Normal User", "Admin User", "canWrite", "menuPolicyUnavailable");
  }

  private static JsonNode assertError(Reply reply, String code, String message) {
    return UpstreamOutcomeChecks.assertError(reply, code, message);
  }

  private static List<String> texts(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(element -> values.add(element.asString()));
    return values;
  }

  @Test
  void aUserWithBothMenusGetsAllTools() {
    JsonNode payload = golden("access-user", "me.user", "fluxgate_get_access.user");
    assertThat(texts(payload.path("availableTools"))).containsExactlyElementsOf(ToolNames.ALL);
    assertThat(payload.path("readOnly").asBoolean()).isTrue();
    assertThat(payload.path("meta").path("source").asString()).isEqualTo("GET /api/me");
    assertThat(payload.path("meta").path("truncated").asBoolean()).isFalse();
  }

  @Test
  void theRolesAreReportedAsTheAdminApiReportsThem() {
    JsonNode payload = golden("access-admin", "me.admin", "fluxgate_get_access.admin");
    assertThat(texts(payload.path("roles"))).containsExactly("ADMIN", "USER");
    assertThat(texts(payload.path("menus")))
        .containsExactly("overview", "rules", "keys", "events", "audit", "settings");
  }

  @Test
  void withoutTheOverviewMenuTrafficAndTheRankingAreNotAvailable() {
    JsonNode payload =
        golden(
            "access-overview-off",
            "menu-gate.1-overview-off.me.user",
            "fluxgate_get_access.overview-off");
    assertThat(texts(payload.path("availableTools")))
        .contains(ToolNames.LIST_RULE_SETS)
        .doesNotContain(ToolNames.GET_TRAFFIC, ToolNames.LIST_TOP_REJECTED);
  }

  @Test
  void withoutTheRulesMenuTheRuleAndPolicyToolsAreNotAvailable() {
    JsonNode payload =
        golden(
            "access-rules-off", "menu-gate.2-rules-off.me.user", "fluxgate_get_access.rules-off");
    assertThat(texts(payload.path("availableTools")))
        .containsExactly(
            ToolNames.GET_ACCESS,
            ToolNames.LIST_RULE_SETS,
            ToolNames.GET_TRAFFIC,
            ToolNames.LIST_TOP_REJECTED);
  }

  @Test
  void withoutBothMenusOnlyTheAccessToolIsAvailable() {
    JsonNode payload =
        golden("access-both-off", "menu-gate.3-both-off.me.user", "fluxgate_get_access.both-off");
    assertThat(texts(payload.path("availableTools"))).containsExactly(ToolNames.GET_ACCESS);
  }

  @Test
  void theAdminApiIsAskedWithTheExchangedTokenAndNothingElse() {
    String subject = "access-wire";
    adminApi.subject(subject).serve("me.user");
    String token = issuer.mint(subject);

    assertThat(call(token).toolError()).isFalse();
    assertThat(call(token).toolError()).isFalse();

    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).as("every call asks the Admin API again").hasSize(2);
    assertThat(issuer.exchangesOf(subject)).hasSize(1);
    String exchanged = issuer.exchangesOf(subject).get(0).issuedTokenSha256();
    for (Recorded request : requests) {
      assertThat(request.method()).isEqualTo("GET");
      assertThat(request.path()).isEqualTo("/api/me");
      assertThat(request.rawQuery()).isNull();
      assertThat(request.body()).isEmpty();
      assertThat(request.accept()).isEqualTo("application/json");
      assertThat(request.bearerSha256().equals(exchanged))
          .as("the bearer is the exchanged token")
          .isTrue();
      assertThat(request.bearerSha256().equals(StubIssuer.sha256(token)))
          .as("the bearer is the token of the caller")
          .isFalse();
      assertThat(request.headerNames()).doesNotContain("cookie", "mcp-method", "mcp-name");
    }
  }

  @Test
  void theListShowsTheToolWithItsStrictSchemaTitleAndAnnotations() {
    String token = issuer.mint("access-listing");
    JsonNode definition = ToolAssertions.definition(client, token, TOOL);

    assertThat(definition.path("title").asString()).isEqualTo("Show Studio access");
    assertThat(definition.path("description").asString())
        .contains("Takes no arguments", "read only", "no account name");
    assertThat(definition.path("inputSchema"))
        .isEqualTo(
            McpTestClient.JSON.readTree(
                "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}"));
    assertThat(definition.path("annotations"))
        .isEqualTo(McpTestClient.JSON.readTree("{\"readOnlyHint\":true,\"openWorldHint\":false}"));
    JsonNode output = definition.path("outputSchema");
    assertThat(output.path("type").asString()).isEqualTo("object");
    assertThat(output.has("additionalProperties")).isFalse();
    assertThat(output.path("properties").propertyNames())
        .containsExactly("roles", "menus", "availableTools", "readOnly", "meta");
    assertThat(texts(output.path("required")))
        .containsExactly("roles", "menus", "availableTools", "readOnly", "meta");
    assertThat(texts(output.path("properties").path("meta").path("required")))
        .containsExactly("source", "fetchedAt", "truncated");
  }

  @Test
  void anyArgumentIsRefusedBeforeTheAdminApiIsAsked() {
    String subject = "access-arguments";
    adminApi.subject(subject).serve("me.user");
    String token = issuer.mint(subject);

    Reply reply = client.callTool(token, TOOL, Map.of("verbose", true));

    JsonNode error = ToolAssertions.assertToolError(reply, "invalid_argument");
    assertThat(error.path("argument").asString()).isEqualTo("verbose");
    assertThat(error.path("message").asString()).isEqualTo("This tool takes no arguments.");
    assertThat(adminApi.requestsOf(subject)).isEmpty();

    ObjectNode withoutArguments = McpTestClient.JSON.createObjectNode().put("name", TOOL);
    ToolAssertions.assertSuccess(
        client, token, TOOL, client.modern(token, "tools/call", withoutArguments, Map.of()));
    ObjectNode nullArguments = McpTestClient.JSON.createObjectNode().put("name", TOOL);
    nullArguments.putNull("arguments");
    ToolAssertions.assertSuccess(
        client, token, TOOL, client.modern(token, "tools/call", nullArguments, Map.of()));
    assertThat(adminApi.requestsOf(subject)).hasSize(2);
  }

  @Test
  void rolesAndMenusAreCleanedAndBounded() {
    String subject = "access-odd-text";
    StringBuilder menus = new StringBuilder("\"over\\u200bview\",\"rules\"");
    for (int i = 0; i < 40; i++) {
      menus.append(",\"menu").append(i).append('"');
    }
    String body =
        "{\"username\":\"user\",\"name\":\"Normal User\",\"roles\":[\"US\\u200bER\\nADMIN\",\""
            + "R".repeat(100)
            + "\"],\"menus\":["
            + menus
            + "]}";
    adminApi.subject(subject).fault(Fault.status(200, "application/json", body));
    String token = issuer.mint(subject);

    Reply reply = call(token);

    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    assertPrivate(reply);
    assertThat(texts(payload.path("roles")))
        .containsExactly("US ER ADMIN", "R".repeat(64) + "\u2026");
    List<String> shown = texts(payload.path("menus"));
    assertThat(shown).hasSize(32).startsWith("over view", "rules", "menu0").endsWith("menu29");
    assertThat(texts(payload.path("availableTools")))
        .as("a menu name that only looks like overview after cleaning opens nothing")
        .containsExactly(
            ToolNames.GET_ACCESS,
            ToolNames.LIST_RULE_SETS,
            ToolNames.LIST_RULES,
            ToolNames.GET_RULE,
            ToolNames.SIMULATE_RULE,
            ToolNames.GET_PUBLISHED_POLICY,
            ToolNames.LIST_POLICY_HISTORY,
            ToolNames.PREPARE_RULE_CHANGE,
            ToolNames.PREPARE_NEW_RULE);
  }

  @Test
  void everyOutcomeOfTheAdminApiBecomesTheToolErrorOfTheMapping() {
    UpstreamOutcomeChecks.assertEveryOutcome("access-outcomes", this::call, AdminEndpoint.ME);
  }

  @Test
  void theMessageOfARejectedRequestIsCleanedBeforeItIsPassedOn() {
    String subject = "access-rejected";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);

    script.fault(
        Fault.status(
            400,
            "application/json",
            "{\"status\":400,\"message\":\"line one\\nline two\\u200b\\u202eend "
                + "x".repeat(300)
                + "\"}"));
    assertError(
        call(token),
        "invalid_argument",
        "The Studio Admin API rejected the request: line one line two end "
            + "x".repeat(178)
            + "\u2026");
  }

  /** The Admin API gives a reason with every refusal of its own, so this is no wrong argument. */
  @Test
  void aRejectionWithoutAReasonIsAFailureAndNotAWrongArgument() {
    String subject = "access-rejected-without-reason";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);

    script.fault(Fault.status(400, "application/json", "{\"message\":{\"text\":\"nested\"}}"));
    assertError(call(token), "backend_error", FAILED);
    script.fault(Fault.status(400, "text/html", "<html>" + StubAdminApi.BODY_MARKER + "</html>"));
    Reply page = call(token);
    assertError(page, "backend_error", FAILED);
    assertThat(page.body()).doesNotContain(StubAdminApi.BODY_MARKER, "html");
  }

  @Test
  void anAnswerWithoutTheExpectedFieldsIsAFailureOfTheAdminApi() {
    String subject = "access-unusable";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);

    for (String body :
        List.of(
            "[]",
            "null",
            "{}",
            "{\"roles\":[\"USER\"]}",
            "{\"menus\":[\"overview\"]}",
            "{\"roles\":\"USER\",\"menus\":[]}",
            "{\"roles\":[1],\"menus\":[]}",
            "{\"roles\":[\"USER\"],\"menus\":[null]}",
            "{\"roles\":[\"USER\"],\"menus\":{}}",
            "{\"roles\":null,\"menus\":[]}")) {
      script.fault(Fault.status(200, "application/json", body));
      assertError(call(token), "backend_error", FAILED);
    }
  }

  @Test
  void noAnswerInTimeAndABrokenConnectionCountAsUnavailable() {
    String subject = "access-no-answer";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject).serve("me.user");

    script.fault(Fault.reset());
    assertError(call(token), "backend_unavailable", NO_ANSWER);

    script.fault(Fault.delay(Duration.ofMillis(TestEnvironment.UPSTREAM_TIMEOUT_MILLIS + 1_500L)));
    long started = System.nanoTime();
    assertError(call(token), "backend_unavailable", NO_ANSWER);
    long millis = (System.nanoTime() - started) / 1_000_000;
    assertThat(millis)
        .as("the time limit of this server decides, not the Admin API")
        .isBetween(
            TestEnvironment.UPSTREAM_TIMEOUT_MILLIS - 200L,
            TestEnvironment.UPSTREAM_TIMEOUT_MILLIS + 1_200L);

    script.fault(null);
    ToolAssertions.assertSuccess(client, token, TOOL, call(token));
  }

  @Test
  void aFailedExchangeIsAnsweredWithoutAnyCallToTheAdminApi() {
    String down = "access-exchange-down";
    issuer.script(down, Script.of(Mode.CONNECTION_RESET));
    assertError(
        call(issuer.mint(down)),
        "backend_unavailable",
        "The sign in service is not available right now. Try again in a little while.");

    String admin = "access-exchange-admin";
    issuer.script(admin, Script.user().withRoles("user", "admin"));
    assertError(call(issuer.mint(admin)), "backend_error", MISCONFIGURED);

    assertThat(adminApi.requestsOf(down)).isEmpty();
    assertThat(adminApi.requestsOf(admin)).isEmpty();
  }
}
