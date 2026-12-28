package org.fluxgate.studio.mcp.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.support.Golden;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ProbeToolConfiguration;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubAdminApi.Fault;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.TestToolsConfiguration;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.tools.ToolNames;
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
 * The tools as a client of an older protocol revision sees them. The list is the list of the
 * current revision, a call runs through the same runner with the same checks, and its result is the
 * result of the current revision, down to the bytes of the text block.
 */
@StudioMcpHttpTest
@ExtendWith(OutputCaptureExtension.class)
class LegacyToolsHttpTest {

  private static final String ARGUMENTS = TestToolsConfiguration.ARGUMENTS_TOOL;
  private static final String PROBE = ProbeToolConfiguration.PROBE_TOOL;
  private static final String ANNOTATIONS = "{\"readOnlyHint\":true,\"openWorldHint\":false}";
  private static final String UNEXPECTED = "The server could not complete the request.";
  private static final String ACCEPTED =
      "Unknown argument. This tool accepts: needed, text, code, count, big, flag, window, from.";
  private static final String COUNT_RULE = "count must be an integer between 1 and 100.";
  private static final String BIG_RULE = "big must be an integer between 0 and 2147483647.";
  private static final String TIME_RULE =
      "from must be an ISO 8601 time in UTC that ends with Z or +00:00, such as"
          + " 2026-12-25T01:00:00Z.";
  private static final String FETCHED_AT = "\"fetchedAt\":\"[0-9T:.-]{23}Z\"";
  private static final String NUMBERS = " durationMs=\\d+ resultBytes=\\d+ ";
  private static final String RAW_PLACEHOLDER = "raw-number-goes-here";

  private record Violation(String arguments, String argument, String message) {}

  @LocalServerPort private int port;

  @Autowired private StudioMcpProperties properties;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private LegacyTestClient client;

  @BeforeEach
  void setUp() {
    client = new LegacyTestClient(port);
  }

  // The same call on the path of the current revision, with the arguments spelled the same way.
  private Reply modernRaw(String token, String tool, String argumentsJson) {
    ObjectNode params = McpTestClient.JSON.createObjectNode();
    params.put("name", tool);
    params.set("arguments", McpTestClient.JSON.readTree(argumentsJson));
    return client.modern().modern(token, "tools/call", params, Map.of());
  }

  private static String withoutFetchTime(String text) {
    return text.replaceAll(FETCHED_AT, "\"fetchedAt\":\"" + Golden.FETCHED_AT_PLACEHOLDER + "\"");
  }

  // Both text blocks must be the same bytes once the time of the fetch is taken out.
  private static void assertSameText(Reply legacy, Reply modern, String name) {
    assertThat(legacy.status()).as(name).isEqualTo(200);
    assertThat(modern.status()).as(name).isEqualTo(200);
    assertThat(legacy.text()).as(name).isNotEmpty();
    assertThat(legacy.toolError()).as(name).isEqualTo(modern.toolError());
    assertThat(withoutFetchTime(legacy.text()).getBytes(StandardCharsets.UTF_8))
        .as("text block of %s", name)
        .isEqualTo(withoutFetchTime(modern.text()).getBytes(StandardCharsets.UTF_8));
    assertThat(legacy.text().getBytes(StandardCharsets.UTF_8))
        .as("length of the text block of %s", name)
        .hasSameSizeAs(modern.text().getBytes(StandardCharsets.UTF_8));
    assertThat(legacy.result().has("structuredContent"))
        .as("structured content of %s", name)
        .isEqualTo(modern.result().has("structuredContent"));
    if (legacy.result().has("structuredContent")) {
      assertThat(Golden.normalize(legacy.structured()))
          .as("structured content of %s", name)
          .isEqualTo(Golden.normalize(modern.structured()));
    }
  }

  private static List<String> callLines(CapturedOutput output, String subject) {
    List<String> lines = new ArrayList<>();
    output
        .getAll()
        .lines()
        .filter(line -> line.contains(" subject=\"" + subject + "\" "))
        .forEach(
            line -> {
              assertThat(line).contains(" INFO ", "ToolCallLog");
              lines.add(line.substring(line.indexOf("tool=")));
            });
    return lines;
  }

  @Test
  void theListIsTheListOfTheCurrentRevisionFieldByField() {
    String token = issuer.mint("legacy-tools-listing");

    Reply listed = client.listTools(token);
    JsonNode legacy = listed.result().path("tools");
    JsonNode modern = client.modern().listTools(token).result().path("tools");

    LegacyTestClient.assertJsonAnswer(listed, 200);
    assertThat(listed.result().propertyNames()).containsExactly("tools");
    assertThat(legacy.size()).isEqualTo(modern.size()).isGreaterThan(7);
    List<String> names = new ArrayList<>();
    for (int i = 0; i < modern.size(); i++) {
      JsonNode mine = legacy.path(i);
      JsonNode theirs = modern.path(i);
      String name = theirs.path("name").asString();
      names.add(mine.path("name").asString());
      assertThat(mine.propertyNames())
          .as("members of %s", name)
          .containsExactlyInAnyOrder(
              "name", "title", "description", "inputSchema", "outputSchema", "annotations");
      assertThat(theirs.propertyNames())
          .as("members of %s for the current revision", name)
          .containsExactlyInAnyOrderElementsOf(mine.propertyNames());
      for (String member : mine.propertyNames()) {
        assertThat(mine.path(member)).as("%s of %s", member, name).isEqualTo(theirs.path(member));
      }
      assertThat(mine.path("title").asString()).as("title of %s", name).isNotBlank();
      assertThat(mine.path("description").asString()).as("description of %s", name).isNotBlank();
      assertThat(mine.path("annotations"))
          .as("annotations of %s", name)
          .isEqualTo(McpTestClient.JSON.readTree(ANNOTATIONS));
      JsonNode input = mine.path("inputSchema");
      assertThat(input.path("type").asString()).as("input of %s", name).isEqualTo("object");
      assertThat(input.path("additionalProperties").isBoolean()).as("input of %s", name).isTrue();
      assertThat(input.path("additionalProperties").asBoolean())
          .as("%s takes nothing but its declared arguments", name)
          .isFalse();
      assertThat(mine.path("outputSchema").path("properties").has("meta"))
          .as("output of %s", name)
          .isTrue();
    }
    assertThat(names).isSorted().doesNotHaveDuplicates();
    assertThat(names)
        .contains(
            ToolNames.GET_ACCESS,
            PROBE,
            ARGUMENTS,
            TestToolsConfiguration.LARGE_TOOL,
            TestToolsConfiguration.LARGE_PLAIN_TOOL,
            TestToolsConfiguration.FAIL_TOOL,
            UpstreamTestTools.UPSTREAM_TOOL,
            UpstreamTestTools.RULE_TEXT_TOOL);
  }

  @Test
  void theListStillShowsTheStrictSchemaWhileTheLibraryLeavesTheCheckToTheRunner() {
    String token = issuer.mint("legacy-tools-strict-schema");

    JsonNode schema = client.definition(token, ARGUMENTS).path("inputSchema");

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
  void everyViolationIsAnsweredByTheRunnerWithTheArgumentNameAsOnTheOtherPath() {
    String token = issuer.mint("legacy-tools-violations");
    int bodyCallsBefore = TestToolsConfiguration.argumentCalls();
    List<Violation> violations =
        List.of(
            new Violation("{\"needed\":\"x\",\"extra\":1}", "extra", ACCEPTED),
            new Violation("{\"zzz\":1,\"count\":0}", "zzz", ACCEPTED),
            new Violation("{\"needed\":\"x\",\"bad\\u202ename\":1}", "bad name", ACCEPTED),
            new Violation("{}", "needed", "needed is required."),
            new Violation("{\"needed\":null}", "needed", "needed is required."),
            new Violation("{\"needed\":5}", "needed", "needed must be a string."),
            new Violation("{\"needed\":true}", "needed", "needed must be a string."),
            new Violation("{\"needed\":\"\"}", "needed", "needed must not be empty."),
            new Violation(
                "{\"needed\":\"12345678901234567\"}",
                "needed",
                "needed must be at most 16 characters long."),
            new Violation(
                "{\"needed\":\"a\\nb\"}",
                "needed",
                "needed must not contain control or invisible characters."),
            new Violation("{\"needed\":\"x\",\"text\":[\"a\"]}", "text", "text must be a string."),
            new Violation(
                "{\"needed\":\"x\",\"text\":{\"a\":1}}", "text", "text must be a string."),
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
                "{\"needed\":\"x\",\"window\":5}", "window", "window must be one of: 5m, 15m, 1h."),
            new Violation("{\"needed\":\"x\",\"from\":\"yesterday\"}", "from", TIME_RULE),
            new Violation(
                "{\"needed\":\"x\",\"from\":\"2026-12-25T01:00:00+09:00\"}", "from", TIME_RULE),
            new Violation("{\"needed\":\"x\",\"from\":1798183077848}", "from", TIME_RULE));

    for (Violation violation : violations) {
      Reply reply = client.callToolRaw(token, ARGUMENTS, violation.arguments());
      LegacyTestClient.assertJsonAnswer(reply, 200);
      JsonNode error = ToolAssertions.assertToolError(reply, "invalid_argument");
      assertThat(reply.result().propertyNames())
          .as("an error has text and no structured content, %s", violation.arguments())
          .containsExactly("content", "isError");
      assertThat(error.path("argument").asString())
          .as("argument for %s", violation.arguments())
          .isEqualTo(violation.argument());
      assertThat(error.path("message").asString())
          .as("message for %s", violation.arguments())
          .isEqualTo(violation.message());
      ToolAssertions.assertNoLeak(reply);
      assertThat(reply.text())
          .as("the same error text as on the path of the current revision")
          .isEqualTo(modernRaw(token, ARGUMENTS, violation.arguments()).text());
    }
    assertThat(TestToolsConfiguration.argumentCalls())
        .as("no violation reaches the body of the tool")
        .isEqualTo(bodyCallsBefore);
  }

  @Test
  void validArgumentsReachTheBodyWithDefaultsApplied() {
    String token = issuer.mint("legacy-tools-arguments");
    String full =
        "{\"needed\":\"abc\",\"text\":\"12345678\",\"code\":\"A-b_9\",\"count\":100,"
            + "\"big\":2147483647,\"flag\":true,\"window\":\"5m\","
            + "\"from\":\"2026-12-25T01:00:00.123456789Z\"}";

    Reply reply = client.callToolRaw(token, ARGUMENTS, full);
    JsonNode payload = client.assertSuccess(token, ARGUMENTS, reply);
    assertThat(payload.path("needed").asString()).isEqualTo("abc");
    assertThat(payload.path("count").asInt()).isEqualTo(100);
    assertThat(payload.path("big").asInt()).isEqualTo(Integer.MAX_VALUE);
    assertThat(payload.path("flag").asBoolean()).isTrue();
    assertThat(payload.path("window").asString()).isEqualTo("5m");
    assertThat(payload.path("from").asString()).isEqualTo("2026-12-25T01:00:00.123Z");
    assertThat(payload.path("provided").size()).isEqualTo(8);
    assertSameText(reply, modernRaw(token, ARGUMENTS, full), "all arguments");

    String expectedDefaults =
        "{\"needed\":\"abc\",\"text\":null,\"code\":null,\"count\":20,\"big\":0,\"flag\":false,"
            + "\"window\":\"1h\",\"from\":null,\"provided\":[\"needed\"]}";
    for (String arguments :
        List.of(
            "{\"needed\":\"abc\"}",
            "{\"needed\":\"abc\",\"text\":null,\"code\":null,\"count\":null,\"big\":null,"
                + "\"flag\":null,\"window\":null,\"from\":null}")) {
      Reply defaulted = client.callToolRaw(token, ARGUMENTS, arguments);
      ObjectNode defaults =
          (ObjectNode) client.assertSuccess(token, ARGUMENTS, defaulted).deepCopy();
      defaults.remove("meta");
      assertThat(defaults).isEqualTo(McpTestClient.JSON.readTree(expectedDefaults));
      assertSameText(defaulted, modernRaw(token, ARGUMENTS, arguments), arguments);
    }

    Reply integral = client.callToolRaw(token, ARGUMENTS, "{\"needed\":\"abc\",\"count\":2.0}");
    assertThat(client.assertSuccess(token, ARGUMENTS, integral).path("count").asInt()).isEqualTo(2);

    String sixteenSigns = "\ud83d\ude00".repeat(16);
    Reply signs =
        client.callTool(
            token, ARGUMENTS, Map.of("needed", sixteenSigns, "text", "\ud55c\uae00 \uc774\ub984"));
    JsonNode seen = client.assertSuccess(token, ARGUMENTS, signs);
    assertThat(seen.path("needed").asString()).isEqualTo(sixteenSigns);
    assertThat(seen.path("text").asString()).isEqualTo("\ud55c\uae00 \uc774\ub984");
    assertThat(signs.header("Content-Type")).isEqualTo("application/json");
  }

  @Test
  void aNumberIsReadAlikeOnBothPathsHoweverItIsSpelled() {
    String token = issuer.mint("legacy-tools-number-spellings");
    String template = "{\"needed\":\"x\",\"big\":\"" + RAW_PLACEHOLDER + "\"}";
    String raw = "\"" + RAW_PLACEHOLDER + "\"";
    Map<String, Integer> accepted = new LinkedHashMap<>();
    accepted.put("0", 0);
    accepted.put("-0", 0);
    accepted.put("7", 7);
    accepted.put("7.0", 7);
    accepted.put("7.00", 7);
    accepted.put("7e0", 7);
    // A double cannot tell these four from the whole number next to them, so they count as it.
    accepted.put("7.000000000000000000001", 7);
    accepted.put("7." + "0".repeat(900) + "1", 7);
    accepted.put("0." + "0".repeat(900) + "1", 0);
    accepted.put("1e-400", 0);
    accepted.put("70e-1", 7);
    accepted.put("0.7E1", 7);
    accepted.put("2147483647", Integer.MAX_VALUE);
    accepted.put("2147483647.0", Integer.MAX_VALUE);
    accepted.put("2.147483647e9", Integer.MAX_VALUE);
    List<String> refused =
        List.of(
            "-1",
            "7.5",
            "2147483648",
            "2147483648.0",
            "4294967296",
            "4294967303",
            "18446744073709551621",
            "18446744073709551621.0",
            "1.8446744073709551621e19",
            "1e400",
            "-1e400",
            "9".repeat(900),
            "-" + "9".repeat(900));
    List<String> spellings = new ArrayList<>(accepted.keySet());
    spellings.addAll(refused);

    for (String spelling : spellings) {
      ObjectNode legacyRequest =
          LegacyTestClient.callRequest(ARGUMENTS, McpTestClient.JSON.readTree(template));
      Reply legacy = client.post(token, legacyRequest.toString().replace(raw, spelling));
      ObjectNode params = McpTestClient.JSON.createObjectNode();
      params.put("name", ARGUMENTS);
      params.set("arguments", McpTestClient.JSON.readTree(template));
      ObjectNode modernRequest = McpTestClient.request("tools/call", params);
      Reply modern =
          client
              .modern()
              .send(
                  "POST",
                  "/mcp",
                  McpTestClient.headers(modernRequest, token),
                  modernRequest.toString().replace(raw, spelling));
      String name = spelling.length() > 40 ? spelling.substring(0, 40) + " and more" : spelling;

      LegacyTestClient.assertJsonAnswer(legacy, 200);
      assertSameText(legacy, modern, name);
      if (accepted.containsKey(spelling)) {
        assertThat(legacy.toolError()).as(name).isFalse();
        JsonNode big = legacy.structured().path("big");
        assertThat(big.isIntegralNumber()).as(name).isTrue();
        assertThat(big.asInt()).as(name).isEqualTo(accepted.get(spelling));
      } else {
        assertThat(legacy.toolError()).as("%s is refused", name).isTrue();
        JsonNode error = ToolAssertions.assertToolError(legacy, "invalid_argument");
        assertThat(error.path("argument").asString()).as(name).isEqualTo("big");
        assertThat(error.path("message").asString()).as(name).isEqualTo(BIG_RULE);
      }
    }
  }

  @Test
  void aResultIsTheResultOfTheCurrentRevisionDownToTheBytesOfTheTextBlock() {
    String subject = "legacy-tools-parity";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);
    script.serve("me.user", "rule.odd-text.user", "rule.not-found.user");
    int limit = properties.limits().maxResultBytes();

    Map<String, String> access = Map.of(ToolNames.GET_ACCESS, "{}");
    Map<String, String> ruleText =
        Map.of(UpstreamTestTools.RULE_TEXT_TOOL, "{\"ruleId\":\"search-api-odd-text\"}");
    Map<String, String> cutList =
        Map.of(
            TestToolsConfiguration.LARGE_TOOL,
            "{\"elements\":" + (limit / 100 + 400) + ",\"elementBytes\":100}");
    Map<String, String> wholeList =
        Map.of(TestToolsConfiguration.LARGE_TOOL, "{\"elements\":10,\"elementBytes\":100}");
    Map<String, String> tooLarge =
        Map.of(TestToolsConfiguration.LARGE_PLAIN_TOOL, "{\"bytes\":" + (limit + 1) + "}");
    Map<String, String> notFound =
        Map.of(UpstreamTestTools.UPSTREAM_TOOL, "{\"endpoint\":\"RULE\",\"id\":\"no-such-rule\"}");
    Map<String, String> knownFailure =
        Map.of(TestToolsConfiguration.FAIL_TOOL, "{\"kind\":\"tool_failure\"}");
    Map<String, String> unknownFailure =
        Map.of(TestToolsConfiguration.FAIL_TOOL, "{\"kind\":\"runtime\"}");
    Map<String, String> fine = Map.of(TestToolsConfiguration.FAIL_TOOL, "{\"kind\":\"none\"}");
    Map<String, String> probe = Map.of(PROBE, "{\"marker\":\"same\"}");

    for (Map<String, String> call :
        List.of(
            access,
            ruleText,
            cutList,
            wholeList,
            tooLarge,
            notFound,
            knownFailure,
            unknownFailure,
            fine)) {
      String tool = call.keySet().iterator().next();
      String arguments = call.get(tool);
      Reply legacy = client.callToolRaw(token, tool, arguments);
      Reply modern = modernRaw(token, tool, arguments);
      assertSameText(legacy, modern, tool + " " + arguments);
      ToolAssertions.assertNoLeak(legacy);
    }

    Reply legacyProbe = client.callToolRaw(token, PROBE, probe.get(PROBE));
    Reply modernProbe = modernRaw(token, PROBE, probe.get(PROBE));
    ObjectNode mine = (ObjectNode) legacyProbe.structured().deepCopy();
    ObjectNode theirs = (ObjectNode) modernProbe.structured().deepCopy();
    for (ObjectNode seen : List.of(mine, theirs)) {
      assertThat(seen.remove("thread").asString())
          .as("a tool runs on the thread of its request, not on the few of a library")
          .contains("-exec-");
      seen.remove("meta");
    }
    assertThat(mine).as("what the body of a tool gets on both paths").isEqualTo(theirs);

    Reply cut =
        client.callToolRaw(
            token,
            TestToolsConfiguration.LARGE_TOOL,
            cutList.get(TestToolsConfiguration.LARGE_TOOL));
    JsonNode payload = client.assertSuccess(token, TestToolsConfiguration.LARGE_TOOL, cut);
    assertThat(payload.path("meta").path("truncated").asBoolean()).isTrue();
    assertThat(cut.text().getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(limit);
  }

  @Test
  void anUpstreamFaultBecomesTheSameToolErrorAsOnTheOtherPath() {
    String subject = "legacy-tools-upstream-fault";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);
    Map<String, Fault> faults = new LinkedHashMap<>();
    faults.put("backend_error", Fault.garbage());
    faults.put("backend_unavailable", Fault.reset());
    faults.put("", Fault.status(403, "application/json", "{\"message\":\"no\"}"));

    faults.forEach(
        (code, fault) -> {
          script.fault(fault);
          Reply legacy = client.callTool(token, ToolNames.GET_ACCESS, Map.of());
          Reply modern = client.modern().callTool(token, ToolNames.GET_ACCESS, Map.of());
          assertThat(legacy.toolError()).as(fault.kind().name()).isTrue();
          ToolAssertions.assertToolError(legacy, code.isEmpty() ? modern.toolErrorCode() : code);
          ToolAssertions.assertNoLeak(legacy);
          assertThat(legacy.text()).as(fault.kind().name()).isEqualTo(modern.text());
        });
  }

  @Test
  void whateverABodyThrowsBecomesAFixedSentence(CapturedOutput output) {
    String token = issuer.mint("legacy-tools-failures");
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
      LegacyTestClient.assertJsonAnswer(reply, 200);
      JsonNode error = ToolAssertions.assertToolError(reply, "backend_error");
      assertThat(error.path("message").asString()).as(kind).isEqualTo(UNEXPECTED);
      assertThat(error.propertyNames()).as(kind).containsExactly("code", "message");
      assertThat(reply.result().propertyNames()).as(kind).containsExactly("content", "isError");
      ToolAssertions.assertNoLeak(reply);
      assertThat(reply.body().length()).as("nothing else in the answer, %s", kind).isLessThan(400);
    }

    Reply known = client.callTool(token, tool, Map.of("kind", "tool_failure"));
    JsonNode notFound = ToolAssertions.assertToolError(known, "not_found");
    assertThat(notFound.path("message").asString())
        .isEqualTo("No rule with this id. Check ruleId and ruleSetId.");
    Reply fine = client.callTool(token, tool, Map.of("kind", "none"));
    assertThat(client.assertSuccess(token, tool, fine).path("fine").asBoolean())
        .as("the server still works after a stack overflow inside a body")
        .isTrue();

    assertThat(output.getAll())
        .as("the cause is in the log of the server and nowhere else")
        .contains(
            "Tool test_fail failed in a way this server did not expect",
            "java.lang.IllegalStateException: " + TestToolsConfiguration.FAILURE_MARKER,
            "java.lang.StackOverflowError",
            "The payload does not follow the output schema");
  }

  @Test
  void aCallIsWrittenToTheCallLogWithTheLabelOfTheOlderRevisions(CapturedOutput output) {
    String subject = "legacy-tools-call-log";
    adminApi.subject(subject).serve("me.user");
    String token = issuer.mint(subject);

    Reply probe = client.callTool(token, PROBE, Map.of("marker", "short"));
    Reply access = client.callTool(token, ToolNames.GET_ACCESS, Map.of());
    client.callToolRaw(token, ARGUMENTS, "{\"needed\":\"x\",\"count\":500}");
    client.callTool(token, TestToolsConfiguration.FAIL_TOOL, Map.of("kind", "runtime"));
    client.modern().callTool(token, PROBE, Map.of("marker", "short"));
    assertThat(client.listTools(token).status()).isEqualTo(200);
    assertThat(client.initialize(token, LegacyTestClient.REVISION).status()).isEqualTo(200);
    assertThat(client.ping(token).status()).isEqualTo(200);
    assertThat(client.initialized(token).status()).isEqualTo(202);

    List<String> lines = callLines(output, subject);
    assertThat(lines).as("one line per call, none for anything else").hasSize(5);
    String head = " subject=\"" + subject + "\" client=\"test-client\" generation=";
    assertThat(lines.get(0))
        .matches(
            "tool=platform_probe"
                + head
                + "legacy outcome=ok"
                + NUMBERS
                + "arguments=\\{marker=\"short\"\\}");
    assertThat(lines.get(0))
        .contains(" resultBytes=" + probe.text().getBytes(StandardCharsets.UTF_8).length + " ");
    assertThat(lines.get(1))
        .matches(
            "tool=fluxgate_get_access"
                + head
                + "legacy outcome=ok upstreamStatus=200"
                + NUMBERS
                + "arguments=\\{\\}");
    assertThat(lines.get(1))
        .contains(" resultBytes=" + access.text().getBytes(StandardCharsets.UTF_8).length + " ");
    assertThat(lines.get(2))
        .matches(
            "tool=test_arguments"
                + head
                + "legacy outcome=invalid_argument"
                + NUMBERS
                + "arguments=\\{count=500, needed=\"x\"\\}");
    assertThat(lines.get(3))
        .matches(
            "tool=test_fail"
                + head
                + "legacy outcome=backend_error"
                + NUMBERS
                + "arguments=\\{kind=\"runtime\"\\}");
    assertThat(lines.get(4))
        .matches(
            "tool=platform_probe"
                + head
                + "modern outcome=ok"
                + NUMBERS
                + "arguments=\\{marker=\"short\"\\}");
  }

  @Test
  void aCallOfAToolThatDoesNotExistIsWrittenToTheCallLogOnBothPaths(CapturedOutput output) {
    String subject = "legacy-tools-call-log-unknown";
    String token = issuer.mint(subject);
    Map<String, String> shownNames = new LinkedHashMap<>();
    shownNames.put("fluxgate_no_such_tool", "fluxgate_no_such_tool");
    shownNames.put("x\" outcome=\"ok", "x\\u0022 outcome\\u003d\\u0022ok");
    shownNames.put("n".repeat(300), "n".repeat(64) + "\u2026");
    List<String> expected = new ArrayList<>();

    shownNames.forEach(
        (tool, shown) -> {
          Reply legacy = client.callToolRaw(token, tool, "{\"marker\":\"SECRET-4\"}");
          Reply modern = modernRaw(token, tool, "{\"marker\":\"SECRET-4\"}");
          assertProtocolError(legacy, 200, "Unknown tool");
          assertProtocolError(modern, 400, "Unknown tool: " + tool);
          for (String generation : List.of("legacy", "modern")) {
            expected.add(
                "tool=unknown subject=\"legacy-tools-call-log-unknown\" client=\"test-client\""
                    + " generation="
                    + generation
                    + " outcome=unknown_tool durationMs=0 resultBytes=0 arguments={name=\""
                    + shown
                    + "\"}");
          }
        });

    assertThat(callLines(output, subject)).containsExactlyElementsOf(expected);
    assertThat(output.getAll()).doesNotContain("SECRET-4");
  }

  private static void assertProtocolError(Reply reply, int status, String message) {
    assertThat(reply.status()).as(message).isEqualTo(status);
    assertThat(reply.json().has("result")).as(message).isFalse();
    assertThat(reply.error().path("code").asInt()).as(message).isEqualTo(-32602);
    assertThat(reply.error().path("message").asString()).isEqualTo(message);
  }

  @Test
  void theCallLogShowsTheArgumentsOfBothPathsAlike(CapturedOutput output) {
    String subject = "legacy-tools-call-log-arguments";
    String token = issuer.mint(subject);
    List<String> forms =
        List.of(
            "{\"marker\":\"plain\"}",
            "{\"marker\":null}",
            "{\"marker\":[\"in\",\"a\",\"list\"]}",
            "{\"marker\":{\"nested\":\"value\"}}",
            "{\"marker\":\"first\\nsecond outcome=ok\"}",
            "{\"maxDelayMs\":18446744073709551621}",
            "{\"maxDelayMs\":2.5,\"marker\":true}",
            "{\"maxDelayMs\":0,\"marker\":\"" + "A".repeat(80) + "\"}",
            "{\"bad\\u202ename=1 outcome=ok\":{\"a\":1},\"marker\":\"x\"}");

    for (String arguments : forms) {
      client.callToolRaw(token, PROBE, arguments);
      modernRaw(token, PROBE, arguments);
    }

    List<String> lines = callLines(output, subject);
    assertThat(lines).hasSize(2 * forms.size());
    for (int i = 0; i < forms.size(); i++) {
      String legacy = lines.get(2 * i);
      String modern = lines.get(2 * i + 1);
      assertThat(legacy).as(forms.get(i)).contains(" generation=legacy ");
      assertThat(modern).as(forms.get(i)).contains(" generation=modern ");
      assertThat(legacy.substring(legacy.indexOf(" arguments=")))
          .as("arguments in the call log for %s", forms.get(i))
          .isEqualTo(modern.substring(modern.indexOf(" arguments=")));
      assertThat(legacy.substring(legacy.indexOf(" outcome="), legacy.indexOf(" durationMs=")))
          .as("outcome in the call log for %s", forms.get(i))
          .isEqualTo(modern.substring(modern.indexOf(" outcome="), modern.indexOf(" durationMs=")));
    }
  }
}
