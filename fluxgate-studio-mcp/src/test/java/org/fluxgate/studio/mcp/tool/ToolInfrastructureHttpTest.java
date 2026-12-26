package org.fluxgate.studio.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.support.Golden;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubAdminApi.Fault;
import org.fluxgate.studio.mcp.support.StubAdminApi.Recorded;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.TestToolsConfiguration;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.support.UpstreamOutcomeChecks;
import org.fluxgate.studio.mcp.upstream.UpstreamTestTools;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool infrastructure through real HTTP, with tools that exist only in tests. It covers the
 * check of every kind of argument, the strict schema in the list of tools, the size limit, the
 * treatment of operator text, every way a body can fail, and the mapping of upstream outcomes for
 * every kind of endpoint.
 */
@StudioMcpHttpTest
@ExtendWith(OutputCaptureExtension.class)
class ToolInfrastructureHttpTest {

  private static final String ARGUMENTS = TestToolsConfiguration.ARGUMENTS_TOOL;
  private static final String UNEXPECTED = "The server could not complete the request.";
  private static final String FAILED = "The Studio Admin API failed to answer the request.";
  private static final String ACCEPTED =
      "Unknown argument. This tool accepts: needed, text, code, count, big, flag, window, from.";
  private static final String COUNT_RULE = "count must be an integer between 1 and 100.";
  private static final String BIG_RULE = "big must be an integer between 0 and 2147483647.";
  private static final String TIME_RULE =
      "from must be an ISO 8601 time in UTC that ends with Z or +00:00, such as"
          + " 2026-12-25T01:00:00Z.";

  private record Violation(String arguments, String argument, String message) {}

  @LocalServerPort private int port;

  @Autowired private StudioMcpProperties properties;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  // Sends the arguments as the JSON text spells them, so that a number keeps its form.
  private Reply raw(String token, String tool, String argumentsJson) {
    ObjectNode params = McpTestClient.JSON.createObjectNode();
    params.put("name", tool);
    params.set("arguments", McpTestClient.JSON.readTree(argumentsJson));
    return client.modern(token, "tools/call", params, Map.of());
  }

  private Reply upstream(String token, String endpoint, String id, String filter) {
    Map<String, Object> arguments = new HashMap<>();
    arguments.put("endpoint", endpoint);
    if (id != null) {
      arguments.put("id", id);
    }
    if (filter != null) {
      arguments.put("filter", filter);
    }
    return client.callTool(token, UpstreamTestTools.UPSTREAM_TOOL, arguments);
  }

  private static JsonNode assertError(Reply reply, String code, String message) {
    JsonNode error = ToolAssertions.assertToolError(reply, code);
    assertThat(error.path("message").asString()).isEqualTo(message);
    ToolAssertions.assertNoLeak(reply);
    return error;
  }

  private static List<String> texts(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(element -> values.add(element.asString()));
    return values;
  }

  @Test
  void validArgumentsReachTheBodyWithDefaultsApplied() {
    String token = issuer.mint("infra-arguments-valid");

    JsonNode full =
        ToolAssertions.assertSuccess(
            client,
            token,
            ARGUMENTS,
            raw(
                token,
                ARGUMENTS,
                "{\"needed\":\"abc\",\"text\":\"12345678\",\"code\":\"A-b_9\",\"count\":100,"
                    + "\"big\":2147483647,\"flag\":true,\"window\":\"5m\","
                    + "\"from\":\"2026-12-25T01:00:00.123456789Z\"}"));
    assertThat(full.path("needed").asString()).isEqualTo("abc");
    assertThat(full.path("text").asString()).isEqualTo("12345678");
    assertThat(full.path("code").asString()).isEqualTo("A-b_9");
    assertThat(full.path("count").asInt()).isEqualTo(100);
    assertThat(full.path("big").asInt()).isEqualTo(Integer.MAX_VALUE);
    assertThat(full.path("flag").asBoolean()).isTrue();
    assertThat(full.path("window").asString()).isEqualTo("5m");
    assertThat(full.path("from").asString()).isEqualTo("2026-12-25T01:00:00.123Z");
    assertThat(texts(full.path("provided")))
        .containsExactly("needed", "text", "code", "count", "big", "flag", "window", "from");

    String expectedDefaults =
        "{\"needed\":\"abc\",\"text\":null,\"code\":null,\"count\":20,\"big\":0,\"flag\":false,"
            + "\"window\":\"1h\",\"from\":null,\"provided\":[\"needed\"]}";
    for (String arguments :
        List.of(
            "{\"needed\":\"abc\"}",
            "{\"needed\":\"abc\",\"text\":null,\"code\":null,\"count\":null,\"big\":null,"
                + "\"flag\":null,\"window\":null,\"from\":null}")) {
      ObjectNode defaults =
          (ObjectNode)
              ToolAssertions.assertSuccess(
                      client, token, ARGUMENTS, raw(token, ARGUMENTS, arguments))
                  .deepCopy();
      defaults.remove("meta");
      assertThat(defaults).isEqualTo(McpTestClient.JSON.readTree(expectedDefaults));
    }

    JsonNode integral =
        ToolAssertions.assertSuccess(
            client, token, ARGUMENTS, raw(token, ARGUMENTS, "{\"needed\":\"abc\",\"count\":2.0}"));
    assertThat(integral.path("count").asInt()).isEqualTo(2);

    JsonNode withOffset =
        ToolAssertions.assertSuccess(
            client,
            token,
            ARGUMENTS,
            raw(token, ARGUMENTS, "{\"needed\":\"abc\",\"from\":\"2026-12-25T01:00:00+00:00\"}"));
    assertThat(withOffset.path("from").asString()).isEqualTo("2026-12-25T01:00:00.000Z");

    String sixteenSigns = "\ud83d\ude00".repeat(16);
    JsonNode signs =
        ToolAssertions.assertSuccess(
            client,
            token,
            ARGUMENTS,
            client.callTool(token, ARGUMENTS, Map.of("needed", sixteenSigns, "text", "한글 이름")));
    assertThat(signs.path("needed").asString()).isEqualTo(sixteenSigns);
    assertThat(signs.path("text").asString()).isEqualTo("한글 이름");
  }

  @Test
  void everyViolationIsAnsweredByThisServerWithTheArgumentName() {
    String token = issuer.mint("infra-arguments-invalid");
    int bodyCallsBefore = TestToolsConfiguration.argumentCalls();
    List<Violation> violations =
        List.of(
            new Violation("{\"needed\":\"x\",\"extra\":1}", "extra", ACCEPTED),
            new Violation("{\"zzz\":1,\"count\":0}", "zzz", ACCEPTED),
            new Violation("{\"needed\":\"x\",\"bad\\u202ename\":1}", "bad name", ACCEPTED),
            new Violation(
                "{\"needed\":\"x\",\"" + "n".repeat(100) + "\":1}",
                "n".repeat(64) + "\u2026",
                ACCEPTED),
            new Violation("{}", "needed", "needed is required."),
            new Violation("{\"needed\":null}", "needed", "needed is required."),
            new Violation("{\"needed\":5}", "needed", "needed must be a string."),
            new Violation("{\"needed\":true}", "needed", "needed must be a string."),
            new Violation("{\"needed\":\"\"}", "needed", "needed must not be empty."),
            new Violation(
                "{\"needed\":\"12345678901234567\"}",
                "needed",
                "needed must be at most 16 characters long."),
            new Violation("{\"needed\":\"  \"}", "needed", "needed must not be blank."),
            new Violation(
                "{\"needed\":\" ab\"}", "needed", "needed must not start or end with white space."),
            new Violation(
                "{\"needed\":\"a\\nb\"}",
                "needed",
                "needed must not contain control or invisible characters."),
            new Violation(
                "{\"needed\":\"a\\u200bb\"}",
                "needed",
                "needed must not contain control or invisible characters."),
            new Violation("{\"needed\":\"x\",\"text\":[\"a\"]}", "text", "text must be a string."),
            new Violation(
                "{\"needed\":\"x\",\"text\":{\"a\":1}}", "text", "text must be a string."),
            new Violation(
                "{\"needed\":\"x\",\"text\":\"123456789\"}",
                "text",
                "text must be at most 8 characters long."),
            new Violation(
                "{\"needed\":\"x\",\"code\":\"a b\"}",
                "code",
                "code must be 1 to 12 letters, digits or hyphens."),
            new Violation("{\"needed\":\"x\",\"count\":\"5\"}", "count", COUNT_RULE),
            new Violation("{\"needed\":\"x\",\"count\":true}", "count", COUNT_RULE),
            new Violation("{\"needed\":\"x\",\"count\":0}", "count", COUNT_RULE),
            new Violation("{\"needed\":\"x\",\"count\":101}", "count", COUNT_RULE),
            new Violation("{\"needed\":\"x\",\"count\":-5}", "count", COUNT_RULE),
            new Violation("{\"needed\":\"x\",\"count\":2.5}", "count", COUNT_RULE),
            new Violation("{\"needed\":\"x\",\"count\":[5]}", "count", COUNT_RULE),
            new Violation("{\"needed\":\"x\",\"count\":18446744073709551621}", "count", COUNT_RULE),
            new Violation("{\"needed\":\"x\",\"count\":4294967301}", "count", COUNT_RULE),
            new Violation("{\"needed\":\"x\",\"big\":-1}", "big", BIG_RULE),
            new Violation("{\"needed\":\"x\",\"big\":2147483648}", "big", BIG_RULE),
            new Violation("{\"needed\":\"x\",\"big\":4294967301}", "big", BIG_RULE),
            new Violation("{\"needed\":\"x\",\"big\":18446744073709551621}", "big", BIG_RULE),
            new Violation(
                "{\"needed\":\"x\",\"flag\":\"true\"}", "flag", "flag must be true or false."),
            new Violation("{\"needed\":\"x\",\"flag\":1}", "flag", "flag must be true or false."),
            new Violation(
                "{\"needed\":\"x\",\"window\":\"2h\"}",
                "window",
                "window must be one of: 5m, 15m, 1h."),
            new Violation(
                "{\"needed\":\"x\",\"window\":\"1H\"}",
                "window",
                "window must be one of: 5m, 15m, 1h."),
            new Violation(
                "{\"needed\":\"x\",\"window\":5}", "window", "window must be one of: 5m, 15m, 1h."),
            new Violation("{\"needed\":\"x\",\"from\":\"yesterday\"}", "from", TIME_RULE),
            new Violation("{\"needed\":\"x\",\"from\":\"2026-12-25\"}", "from", TIME_RULE),
            new Violation(
                "{\"needed\":\"x\",\"from\":\"2026-12-25T01:00:00+09:00\"}", "from", TIME_RULE),
            new Violation(
                "{\"needed\":\"x\",\"from\":\"2026-12-25T01:00:00-00:00\"}", "from", TIME_RULE),
            new Violation(
                "{\"needed\":\"x\",\"from\":\"2026-13-45T01:00:00Z\"}", "from", TIME_RULE),
            new Violation("{\"needed\":\"x\",\"from\":1798183077848}", "from", TIME_RULE),
            new Violation(
                "{\"needed\":\"x\",\"from\":\"1969-12-31T23:59:59Z\"}",
                "from",
                "from must lie between the years 1970 and 9999."));

    for (Violation violation : violations) {
      Reply reply = raw(token, ARGUMENTS, violation.arguments());
      JsonNode error = ToolAssertions.assertToolError(reply, "invalid_argument");
      assertThat(error.path("argument").asString())
          .as("argument for %s", violation.arguments())
          .isEqualTo(violation.argument());
      assertThat(error.path("message").asString())
          .as("message for %s", violation.arguments())
          .isEqualTo(violation.message());
      ToolAssertions.assertNoLeak(reply);
    }
    assertThat(TestToolsConfiguration.argumentCalls())
        .as("no violation reaches the body of the tool")
        .isEqualTo(bodyCallsBefore);
  }

  @Test
  void theListOfToolsStillShowsTheStrictSchema() {
    String token = issuer.mint("infra-listing");
    JsonNode schema = ToolAssertions.definition(client, token, ARGUMENTS).path("inputSchema");

    String expected =
        "{\"type\":\"object\",\"properties\":{"
            + "\"needed\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":16,"
            + "\"description\":\"A required short text.\"},"
            + "\"text\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":8,"
            + "\"description\":\"An optional short text.\"},"
            + "\"code\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":12,"
            + "\"pattern\":\"^[A-Za-z0-9_-]{1,12}$\","
            + "\"description\":\"An optional text with a pattern.\"},"
            + "\"count\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":100,\"default\":20,"
            + "\"description\":\"A number.\"},"
            + "\"big\":{\"type\":\"integer\",\"minimum\":0,\"maximum\":2147483647,\"default\":0,"
            + "\"description\":\"A number with the widest range.\"},"
            + "\"flag\":{\"type\":\"boolean\",\"default\":false,\"description\":\"A switch.\"},"
            + "\"window\":{\"type\":\"string\",\"enum\":[\"5m\",\"15m\",\"1h\"],\"default\":\"1h\","
            + "\"description\":\"One of a few values.\"},"
            + "\"from\":{\"type\":\"string\",\"format\":\"date-time\",\"maxLength\":40,"
            + "\"description\":\"A point in time.\"}},"
            + "\"required\":[\"needed\"],\"additionalProperties\":false}";
    assertThat(schema).isEqualTo(McpTestClient.JSON.readTree(expected));
    assertThat(schema.path("properties").propertyNames())
        .containsExactly("needed", "text", "code", "count", "big", "flag", "window", "from");
  }

  @Test
  void aResultAboveTheLimitLosesElementsFromTheEndOfItsMainList() {
    String token = issuer.mint("infra-size-list");
    int limit = properties.limits().maxResultBytes();
    int elementBytes = 100;
    int asked = limit / elementBytes + 400;
    String tool = TestToolsConfiguration.LARGE_TOOL;

    Reply reply =
        client.callTool(token, tool, Map.of("elements", asked, "elementBytes", elementBytes));

    JsonNode payload = ToolAssertions.assertSuccess(client, token, tool, reply);
    int textBytes = reply.text().getBytes(StandardCharsets.UTF_8).length;
    JsonNode elements = payload.path("elements");
    assertThat(payload.path("meta").path("truncated").asBoolean()).isTrue();
    assertThat(payload.path("count").asInt()).isEqualTo(asked);
    assertThat(elements.size()).isPositive().isLessThan(asked);
    assertThat(textBytes).isLessThanOrEqualTo(limit);
    assertThat(limit - textBytes)
        .as("one more element of %s bytes with its quotes and comma would not fit", elementBytes)
        .isLessThan(elementBytes + 3);
    for (int i = 0; i < elements.size(); i++) {
      assertThat(elements.path(i).asString().startsWith(String.format("%05d", i)))
          .as("element %s is the one the body put at this place", i)
          .isTrue();
    }

    Reply small =
        client.callTool(token, tool, Map.of("elements", 10, "elementBytes", elementBytes));
    JsonNode whole = ToolAssertions.assertSuccess(client, token, tool, small);
    assertThat(whole.path("meta").path("truncated").asBoolean()).isFalse();
    assertThat(whole.path("elements").size()).isEqualTo(10);
  }

  @Test
  void aResultAboveTheLimitWithoutAListIsAnError() {
    String token = issuer.mint("infra-size-plain");
    int limit = properties.limits().maxResultBytes();
    String tool = TestToolsConfiguration.LARGE_PLAIN_TOOL;

    Reply large = client.callTool(token, tool, Map.of("bytes", limit + 1));
    assertError(large, "backend_error", "The result is larger than the configured limit.");
    assertThat(large.body().length()).isLessThan(2_000);

    Reply small = client.callTool(token, tool, Map.of("bytes", 1000));
    JsonNode payload = ToolAssertions.assertSuccess(client, token, tool, small);
    assertThat(payload.path("blob").asString()).hasSize(1000);
  }

  @Test
  void operatorTextIsCleanedBeforeItLeavesTheServer() {
    String subject = "infra-odd-text";
    adminApi.subject(subject).serve("rule.odd-text.user");
    String token = issuer.mint(subject);
    String tool = UpstreamTestTools.RULE_TEXT_TOOL;

    Reply reply = client.callTool(token, tool, Map.of("ruleId", "search-api-odd-text"));

    JsonNode payload = ToolAssertions.assertSuccess(client, token, tool, reply);
    Golden.assertMatches("test_rule_text.odd-text", payload);
    assertThat(payload.has("idSanitized")).isFalse();
    assertThat(payload.has("attributesTruncated")).isFalse();
    assertThat(payload.path("attributes").has("tags")).isFalse();
    assertThat(
            payload
                .path("name")
                .asString()
                .codePointCount(0, payload.path("name").asString().length()))
        .isEqualTo(201);
    assertNoControlOrFormatCharacter(payload);
  }

  @Test
  void aChangedIdentifierAndCutAttributesAreMarked() {
    String subject = "infra-odd-id";
    StringBuilder attributes = new StringBuilder("\"tags\":[\"a\"]");
    for (int i = 0; i < 70; i++) {
      attributes.append(",\"key").append(i).append("\":").append(i);
    }
    String body =
        "{\"id\":\"bad\\u202eid\",\"name\":\"n\",\"keyStrategyId\":\"k\",\"ruleSetId\":\""
            + "s".repeat(130)
            + "\",\"bands\":[{\"label\":\"plain\"},{\"label\":\"per\\u0000minute\"}],"
            + "\"tags\":[],\"attributes\":{"
            + attributes
            + "}}";
    adminApi.subject(subject).fault(Fault.status(200, "application/json", body));
    String token = issuer.mint(subject);
    String tool = UpstreamTestTools.RULE_TEXT_TOOL;

    Reply reply = client.callTool(token, tool, Map.of("ruleId", "any-rule"));

    JsonNode payload = ToolAssertions.assertSuccess(client, token, tool, reply);
    assertThat(payload.path("id").asString()).isEqualTo("bad id");
    assertThat(payload.path("ruleSetId").asString()).isEqualTo("s".repeat(128) + "\u2026");
    assertThat(payload.path("idSanitized").asBoolean()).isTrue();
    assertThat(texts(payload.path("labels"))).containsExactly("plain", "per minute");
    assertThat(payload.path("attributesTruncated").asBoolean()).isTrue();
    assertThat(payload.path("attributes").size()).isEqualTo(64);
    assertThat(payload.path("attributes").has("tags")).isFalse();
    assertNoControlOrFormatCharacter(payload);
  }

  private static void assertNoControlOrFormatCharacter(JsonNode node) {
    if (node.isString()) {
      assertClean(node.asString());
    } else if (node.isObject()) {
      for (Map.Entry<String, JsonNode> member : node.properties()) {
        assertClean(member.getKey());
        assertNoControlOrFormatCharacter(member.getValue());
      }
    } else if (node.isArray()) {
      node.forEach(ToolInfrastructureHttpTest::assertNoControlOrFormatCharacter);
    }
  }

  private static void assertClean(String text) {
    boolean clean =
        text.codePoints()
            .noneMatch(
                codePoint ->
                    Character.getType(codePoint) == Character.CONTROL
                        || Character.getType(codePoint) == Character.FORMAT
                        || Character.getType(codePoint) == Character.LINE_SEPARATOR
                        || Character.getType(codePoint) == Character.PARAGRAPH_SEPARATOR
                        || Character.getType(codePoint) == Character.SURROGATE);
    assertThat(clean).as("no control or format character in a text of the result").isTrue();
  }

  @Test
  void whateverABodyThrowsBecomesAFixedSentence(CapturedOutput output) {
    String token = issuer.mint("infra-failures");
    String tool = TestToolsConfiguration.FAIL_TOOL;

    for (String kind :
        List.of(
            "runtime",
            "checked",
            "stack_overflow",
            "linkage",
            "assertion",
            "no_result",
            "extra_member",
            "wrong_type")) {
      Reply reply = client.callTool(token, tool, Map.of("kind", kind));
      JsonNode error = ToolAssertions.assertToolError(reply, "backend_error");
      assertThat(error.path("message").asString()).as(kind).isEqualTo(UNEXPECTED);
      ToolAssertions.assertNoLeak(reply);
    }

    Reply known = client.callTool(token, tool, Map.of("kind", "tool_failure"));
    assertError(known, "not_found", "No rule with this id. Check ruleId and ruleSetId.");
    Reply fine = client.callTool(token, tool, Map.of("kind", "none"));
    assertThat(ToolAssertions.assertSuccess(client, token, tool, fine).path("fine").asBoolean())
        .as("the server still works after a stack overflow inside a body")
        .isTrue();

    String written = output.getAll();
    assertThat(written)
        .as("the cause is in the log of the server with its stack trace")
        .contains(
            "Tool test_fail failed in a way this server did not expect",
            "java.lang.IllegalStateException: " + TestToolsConfiguration.FAILURE_MARKER,
            "java.io.IOException",
            "java.lang.StackOverflowError",
            "java.lang.NoClassDefFoundError",
            "java.lang.AssertionError",
            "The payload does not follow the output schema");
  }

  @Test
  void anUpstreamOutcomeIsMappedByTheKindOfEndpointAndTheStatus() {
    String subject = "infra-upstream-errors";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);
    script.serve("rule.not-found.user", "rule.ambiguous.user", "active.never-published.user");

    assertError(
        upstream(token, "RULE", "no-such-rule", null),
        "not_found",
        "No rule with this id. Check ruleId and ruleSetId.");
    assertError(
        upstream(token, "RULE", "shared-burst-guard", null),
        "ambiguous_rule",
        "Several rule sets contain a rule with this id. Pass ruleSetId.");
    assertError(
        upstream(token, "ACTIVE_POLICY", "search-api", null),
        "not_published",
        UpstreamOutcomeChecks.NOT_PUBLISHED);

    script.serveFor("POST", "/api/rules/no-such-rule/simulate", "rule.not-found.user");
    assertError(
        upstream(token, "SIMULATE", "no-such-rule", null),
        "not_found",
        "No rule with this id. Check ruleId and ruleSetId.");
    script.serveFor("POST", "/api/rules/shared-burst-guard/simulate", "rule.ambiguous.user");
    assertError(
        upstream(token, "SIMULATE", "shared-burst-guard", null),
        "ambiguous_rule",
        "Several rule sets contain a rule with this id. Pass ruleSetId.");

    script.serveFor("GET", "/api/rule-sets/search-api/history", "active.never-published.user");
    assertError(upstream(token, "POLICY_HISTORY", "search-api", null), "backend_error", FAILED);
    script.serveFor("GET", "/api/rule-sets/twice/active", "rule.ambiguous.user");
    assertError(upstream(token, "ACTIVE_POLICY", "twice", null), "backend_error", FAILED);
    script.serveFor("GET", "/api/rule-sets/twice/history", "rule.ambiguous.user");
    assertError(upstream(token, "POLICY_HISTORY", "twice", null), "backend_error", FAILED);

    script.serveFor("GET", "/api/monitoring/overview", "overview.rollups-warming.user");
    assertError(
        upstream(token, "OVERVIEW", null, null),
        "backend_unavailable",
        UpstreamOutcomeChecks.MONITORING_UNAVAILABLE);
    script.serveFor("GET", "/api/rules", "menu-gate.2-rules-off.rules.user");
    assertError(
        upstream(token, "RULES", null, null), "access_denied", UpstreamOutcomeChecks.MENU_OFF);
    script.serveFor("GET", "/api/monitoring/timeseries", "denied.audit-list.user");
    assertError(
        upstream(token, "TIMESERIES", null, null),
        "access_denied",
        UpstreamOutcomeChecks.ROLE_NOT_ALLOWED);
    script.serveFor("GET", "/api/monitoring/top-rejected", "overview.window-invalid.user");
    assertError(
        upstream(token, "TOP_REJECTED", null, null),
        "invalid_argument",
        "The Studio Admin API rejected the request: Invalid field 'window': must be one of: 5m,"
            + " 15m, 1h, 6h, 24h");
    assertError(upstream(token, "ME", null, null), "backend_error", FAILED);

    String exchanged = issuer.exchangesOf(subject).get(0).issuedTokenSha256();
    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).hasSize(13);
    for (Recorded request : requests) {
      assertThat(request.bearerSha256().equals(exchanged))
          .as("the bearer of %s %s is the exchanged token", request.method(), request.path())
          .isTrue();
      assertThat(request.accept()).isEqualTo("application/json");
    }
    Recorded simulate =
        requests.stream()
            .filter(request -> request.method().equals("POST"))
            .findFirst()
            .orElseThrow();
    assertThat(simulate.contentType()).isEqualTo("application/json");
    assertThat(simulate.body()).isEqualTo("{\"requests\":1,\"seconds\":1}");
  }

  @Test
  void aSuccessfulAnswerCarriesItsOriginAndAQueryValueArrivesUnchanged() {
    String subject = "infra-upstream-success";
    String token = issuer.mint(subject);
    String tool = UpstreamTestTools.UPSTREAM_TOOL;
    String value = "team a/b;c%d <x>&?#";
    adminApi
        .subject(subject)
        .serve("rule.found.user")
        .serveAnyQuery("GET", "/api/monitoring/overview", "oddset.overview.user")
        .serveAnyQuery("GET", "/api/rules", "rule.found.user");

    JsonNode rule =
        ToolAssertions.assertSuccess(
            client, token, tool, upstream(token, "RULE", "checkout-api-per-user", null));
    assertThat(rule.path("json").asString()).isEqualTo("object");
    assertThat(rule.path("meta").path("source").asString()).isEqualTo("GET /api/rules/{id}");
    JsonNode overview =
        ToolAssertions.assertSuccess(client, token, tool, upstream(token, "OVERVIEW", null, null));
    assertThat(overview.path("meta").path("source").asString())
        .isEqualTo("GET /api/monitoring/overview");
    Golden.normalize(overview);

    ToolAssertions.assertSuccess(client, token, tool, upstream(token, "RULES", null, value));
    Recorded request =
        adminApi.requestsOf(subject).stream()
            .filter(recorded -> recorded.path().equals("/api/rules"))
            .findFirst()
            .orElseThrow();
    assertThat(request.parameters()).containsOnlyKeys("q").containsEntry("q", value);
    assertThat(request.rawQuery()).isEqualTo("q=team%20a%2Fb%3Bc%25d%20%3Cx%3E%26%3F%23");

    adminApi.subject(subject).fault(Fault.status(200, "application/json", "[]"));
    JsonNode history =
        ToolAssertions.assertSuccess(
            client, token, tool, upstream(token, "POLICY_HISTORY", "search-api", null));
    assertThat(history.path("json").asString()).isEqualTo("array");
    assertThat(history.path("meta").path("source").asString())
        .isEqualTo("GET /api/rule-sets/{id}/history");
  }

  @Test
  void anIdentifierThatDoesNotFitAPathNeverReachesTheAdminApi() {
    String subject = "infra-upstream-path";
    String token = issuer.mint(subject);
    adminApi.subject(subject).serve("rule.found.user", "me.user");

    for (String id : List.of("a/b", "..", ".", "a b", "a%2Fb", "a;b", "a\\b", "../me", "한글")) {
      assertError(upstream(token, "RULE", id, null), "backend_error", UNEXPECTED);
    }
    assertError(upstream(token, "RULE", null, null), "backend_error", UNEXPECTED);
    assertError(upstream(token, "ME", "checkout-api-per-user", null), "backend_error", UNEXPECTED);
    assertThat(adminApi.requestsOf(subject))
        .as("a tool that forgot to check an identifier cannot reach another path")
        .isEmpty();
  }
}
