package org.fluxgate.studio.mcp.tools.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubAdminApi.Recorded;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.tool.Times;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Checks that the tests of the three monitoring tools share. The time range rule is the same for
 * every one of them, so its violations are listed here once and run against each tool. The other
 * helpers read what the stub Admin API recorded and what a result holds.
 */
final class MonitoringChecks {

  static final String WINDOW_RULE = "window must be one of: 5m, 15m, 1h, 6h, 24h.";
  static final String COMBINED =
      "window cannot be combined with from and to. Send either window or both from and to.";
  static final String TO_MISSING = "to is required when from is given.";
  static final String FROM_MISSING = "from is required when to is given.";
  static final String ORDER = "from must be before to.";
  static final String SPAN = "from must be at most 24 hours before to.";
  static final String FUTURE = "to must not be more than 60 seconds ahead of the current time.";
  static final String TIME_FORM =
      " must be an ISO 8601 time in UTC that ends with Z or +00:00, such as 2026-12-25T01:00:00Z.";
  static final String FROM_FORM = "from" + TIME_FORM;
  static final String TO_FORM = "to" + TIME_FORM;

  /** The published schema of the three range arguments, without the texts for the model. */
  static final String RANGE_PROPERTIES =
      "\"window\":{\"type\":\"string\",\"enum\":[\"5m\",\"15m\",\"1h\",\"6h\",\"24h\"]},"
          + "\"from\":{\"type\":\"string\",\"format\":\"date-time\",\"maxLength\":40},"
          + "\"to\":{\"type\":\"string\",\"format\":\"date-time\",\"maxLength\":40}";

  /** What the numbers are made of. Zeros can also mean that a service records nothing. */
  static final String RECORDED =
      "Only recorded decisions count. Not every service records them, and what allow or deny lists"
          + " decide is never recorded.";

  private MonitoringChecks() {}

  /** One call that must be refused, with the argument and the sentence of the refusal. */
  record Violation(String arguments, String argument, String message) {}

  /** A time of a captured answer in the form in which a caller writes it. */
  static String iso(long epochMillis) {
    return Times.iso(Instant.ofEpochMilli(epochMillis));
  }

  static List<String> texts(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(element -> values.add(element.asString()));
    return values;
  }

  /** Sends the arguments as the JSON text spells them, so that every value keeps its form. */
  static Reply raw(McpTestClient client, String token, String tool, String argumentsJson) {
    ObjectNode params = McpTestClient.JSON.createObjectNode();
    params.put("name", tool);
    params.set("arguments", McpTestClient.JSON.readTree(argumentsJson));
    return client.modern(token, "tools/call", params, Map.of());
  }

  /**
   * Every way to break the time range rule and the form of its three arguments. The fixed times lie
   * in the past of any run, and the rules that they break are checked before the clock is asked.
   */
  static List<Violation> rangeViolations() {
    Instant now = Instant.now();
    String hourAgo = Times.iso(now.minus(Duration.ofHours(1)));
    String tenMinutesAhead = Times.iso(now.plus(Duration.ofMinutes(10)));
    String early = "\"2026-12-25T01:00:00Z\"";
    String late = "\"2026-12-25T02:00:00Z\"";
    return List.of(
        new Violation(
            "{\"window\":\"1h\",\"from\":" + early + ",\"to\":" + late + "}", "window", COMBINED),
        new Violation(
            "{\"window\":\"24h\",\"from\":" + early + ",\"to\":" + late + "}", "window", COMBINED),
        new Violation("{\"window\":\"5m\",\"from\":" + early + "}", "window", COMBINED),
        new Violation("{\"window\":\"6h\",\"to\":" + late + "}", "window", COMBINED),
        new Violation("{\"from\":" + early + "}", "to", TO_MISSING),
        new Violation("{\"from\":" + early + ",\"to\":null}", "to", TO_MISSING),
        new Violation("{\"to\":" + late + "}", "from", FROM_MISSING),
        new Violation("{\"window\":null,\"to\":" + late + "}", "from", FROM_MISSING),
        new Violation("{\"from\":" + early + ",\"to\":" + early + "}", "from", ORDER),
        new Violation("{\"from\":" + late + ",\"to\":" + early + "}", "from", ORDER),
        new Violation(
            "{\"from\":\"2026-12-25T01:00:00.0001Z\",\"to\":\"2026-12-25T01:00:00.0009Z\"}",
            "from",
            ORDER),
        new Violation("{\"from\":\"2026-12-24T00:59:59.999Z\",\"to\":" + early + "}", "from", SPAN),
        new Violation(
            "{\"from\":\"2026-12-01T00:00:00Z\",\"to\":\"2026-12-25T00:00:00Z\"}", "from", SPAN),
        new Violation(
            "{\"from\":\"" + hourAgo + "\",\"to\":\"" + tenMinutesAhead + "\"}", "to", FUTURE),
        new Violation(
            "{\"from\":\"9999-12-31T00:00:00Z\",\"to\":\"9999-12-31T23:59:59Z\"}", "to", FUTURE),
        new Violation("{\"window\":\"2h\"}", "window", WINDOW_RULE),
        new Violation("{\"window\":\"7d\"}", "window", WINDOW_RULE),
        new Violation("{\"window\":\"1H\"}", "window", WINDOW_RULE),
        new Violation("{\"window\":\"\"}", "window", WINDOW_RULE),
        new Violation("{\"window\":60}", "window", WINDOW_RULE),
        new Violation("{\"window\":\"custom\"}", "window", WINDOW_RULE),
        new Violation("{\"from\":\"yesterday\",\"to\":" + late + "}", "from", FROM_FORM),
        new Violation("{\"from\":\"abc\",\"to\":\"def\"}", "from", FROM_FORM),
        new Violation("{\"from\":1798181375725,\"to\":1798183175725}", "from", FROM_FORM),
        new Violation("{\"from\":\"2026-12-25\",\"to\":" + late + "}", "from", FROM_FORM),
        new Violation(
            "{\"from\":\"2026-12-25T10:00:00+09:00\",\"to\":" + late + "}", "from", FROM_FORM),
        new Violation(
            "{\"from\":\"2026-12-25T01:00:00." + "0".repeat(30) + "Z\",\"to\":" + late + "}",
            "from",
            FROM_FORM),
        new Violation(
            "{\"from\":\"2026-12-25T01:00:00-00:00\",\"to\":" + late + "}", "from", FROM_FORM),
        new Violation("{\"from\":" + early + ",\"to\":\"\"}", "to", TO_FORM),
        new Violation("{\"from\":" + early + ",\"to\":\"now\"}", "to", TO_FORM),
        new Violation("{\"from\":" + early + ",\"to\":1798183175725}", "to", TO_FORM),
        new Violation("{\"from\":" + early + ",\"to\":true}", "to", TO_FORM),
        new Violation(
            "{\"from\":\"1969-12-31T23:59:59Z\",\"to\":" + late + "}",
            "from",
            "from must lie between the years 1970 and 9999."));
  }

  /** Calls the tool once per violation and asserts the refusal with its argument and sentence. */
  static void assertRefused(
      McpTestClient client, String token, String tool, List<Violation> violations) {
    for (Violation violation : violations) {
      Reply reply = raw(client, token, tool, violation.arguments());
      JsonNode error = ToolAssertions.assertToolError(reply, "invalid_argument");
      assertThat(error.path("argument").asString())
          .as("argument for %s", violation.arguments())
          .isEqualTo(violation.argument());
      assertThat(error.path("message").asString())
          .as("message for %s", violation.arguments())
          .isEqualTo(violation.message());
      ToolAssertions.assertNoLeak(reply);
    }
  }

  /**
   * Asserts that a description, which is joined from several sentences, has neither a double space
   * nor two sentences without a space between them, and that it ends with a full stop.
   */
  static void assertJoinedCleanly(String description) {
    assertThat(description)
        .as("the sentences of a description are joined by exactly one space")
        .doesNotContain("  ")
        .doesNotContainPattern("[a-z0-9)]\\.[A-Z]")
        .doesNotContainPattern("\\s[.,]")
        .endsWith(".");
    assertThat(description.strip()).isEqualTo(description);
  }

  /** The input schema of a listed tool without the texts for the model. */
  static JsonNode withoutDescriptions(JsonNode inputSchema) {
    ObjectNode copy = (ObjectNode) inputSchema.deepCopy();
    for (JsonNode property : copy.path("properties")) {
      assertThat(property.path("description").asString()).isNotBlank();
      ((ObjectNode) property).remove("description");
    }
    return copy;
  }

  /**
   * Asserts that every recorded request of the subject is a plain read with the exchanged token as
   * the bearer, and returns the requests. Tokens are compared through booleans only.
   */
  static List<Recorded> assertPlainReads(String subject, String token, String path) {
    StubIssuer issuer = TestEnvironment.issuer();
    StubAdminApi adminApi = TestEnvironment.adminApi();
    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(issuer.exchangesOf(subject)).hasSize(1);
    String exchanged = issuer.exchangesOf(subject).get(0).issuedTokenSha256();
    for (Recorded request : requests) {
      assertThat(request.method()).isEqualTo("GET");
      assertThat(request.path()).isEqualTo(path);
      assertThat(request.body()).isEmpty();
      assertThat(request.contentType()).isNull();
      assertThat(request.accept()).isEqualTo("application/json");
      assertThat(request.bearerSha256().equals(exchanged))
          .as("the bearer is the exchanged token")
          .isTrue();
      assertThat(request.bearerSha256().equals(StubIssuer.sha256(token)))
          .as("the bearer is the token of the caller")
          .isFalse();
      assertThat(request.headerNames()).doesNotContain("cookie", "mcp-method", "mcp-name");
    }
    return requests;
  }

  /** Asserts that no text of a result holds a control or a format character. */
  static void assertNoControlOrFormatCharacter(JsonNode node) {
    if (node.isString()) {
      assertClean(node.asString());
    } else if (node.isObject()) {
      for (Map.Entry<String, JsonNode> member : node.properties()) {
        assertClean(member.getKey());
        assertNoControlOrFormatCharacter(member.getValue());
      }
    } else if (node.isArray()) {
      node.forEach(MonitoringChecks::assertNoControlOrFormatCharacter);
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

  /** A stored golden file as a tree, for tests that compare a part of a result with it. */
  static JsonNode goldenFile(String name) {
    try (InputStream in = MonitoringChecks.class.getResourceAsStream("/golden/" + name + ".json")) {
      assertThat(in).as("golden file %s", name).isNotNull();
      return McpTestClient.JSON.readTree(in.readAllBytes());
    } catch (IOException e) {
      throw new IllegalStateException("The golden file " + name + " cannot be read", e);
    }
  }
}
