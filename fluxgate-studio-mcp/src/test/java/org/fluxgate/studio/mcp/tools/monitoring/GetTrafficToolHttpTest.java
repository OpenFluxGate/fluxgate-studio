package org.fluxgate.studio.mcp.tools.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fluxgate.studio.mcp.support.Fixtures;
import org.fluxgate.studio.mcp.support.Golden;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubAdminApi.Fault;
import org.fluxgate.studio.mcp.support.StubAdminApi.Recorded;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.support.UpstreamOutcomeChecks;
import org.fluxgate.studio.mcp.tool.Times;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.tools.monitoring.MonitoringChecks.Violation;
import org.fluxgate.studio.mcp.upstream.AdminEndpoint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that shows the traffic over time, through real HTTP against the stub Admin API. The
 * expected outputs were written from the captured time series. The tests also hold what goes to the
 * Admin API, the listing, every argument rule, every outcome of the Admin API, answers that lack a
 * field, and that the sums cover every bucket of an answer.
 */
@StudioMcpHttpTest
class GetTrafficToolHttpTest {

  private static final String TOOL = ToolNames.GET_TRAFFIC;
  private static final String PATH = "/api/monitoring/timeseries";
  private static final String SOURCE = "GET /api/monitoring/timeseries";
  private static final String ODD_ID = "team a/b;c%d <x>&?#";
  private static final String ODD_ID_ENCODED = "team%20a%2Fb%3Bc%25d%20%3Cx%3E%26%3F%23";
  private static final String ACCEPTED =
      "Unknown argument. This tool accepts: window, from, to, ruleSetId.";

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  private static Map<String, Object> arguments(Object... namesAndValues) {
    Map<String, Object> arguments = new LinkedHashMap<>();
    for (int i = 0; i < namesAndValues.length; i += 2) {
      arguments.put((String) namesAndValues[i], namesAndValues[i + 1]);
    }
    return arguments;
  }

  // Replays the fixture for the request it was captured for and compares with the golden file.
  private JsonNode golden(
      String subject, String fixture, Map<String, Object> arguments, String goldenName) {
    adminApi.subject(subject).serve(fixture);
    String token = issuer.mint(subject);
    Reply reply = client.callTool(token, TOOL, arguments);
    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    Golden.assertMatches(goldenName, payload);
    assertOnlyTheNamedFields(reply);
    assertTheBucketsCoverTheRangeAndAddUp(payload);
    assertThat(payload.path("meta").path("truncated").asBoolean()).isFalse();
    List<Recorded> requests = MonitoringChecks.assertPlainReads(subject, token, PATH);
    assertThat(requests).hasSize(1);
    assertThat(requests.get(0).rawQuery())
        .as("the request is the one that the answer was captured for")
        .isEqualTo(Fixtures.load(fixture).query());
    return payload;
  }

  // Nothing of the answer travels on but the fields that the spec names for the output.
  private static void assertOnlyTheNamedFields(Reply reply) {
    JsonNode payload = reply.structured();
    assertThat(payload.propertyNames())
        .containsExactly("bucketSeconds", "buckets", "totals", "meta");
    assertThat(payload.path("totals").propertyNames()).containsExactly("allowed", "rejected");
    for (JsonNode bucket : payload.path("buckets")) {
      assertThat(bucket.propertyNames()).containsExactly("start", "allowed", "rejected");
    }
    assertThat(payload.path("meta").propertyNames())
        .containsExactly("source", "fetchedAt", "truncated", "range");
    assertThat(payload.path("meta").path("source").asString()).isEqualTo(SOURCE);
    assertThat(reply.text()).doesNotContain("custom", "bucketMillis", "ruleSetId");
  }

  // Buckets follow each other without a gap, reach over both ends of the range, and add up.
  private static void assertTheBucketsCoverTheRangeAndAddUp(JsonNode payload) {
    long seconds = payload.path("bucketSeconds").asLong();
    assertThat(seconds).isPositive();
    JsonNode buckets = payload.path("buckets");
    assertThat(buckets).isNotEmpty();
    Instant from = Instant.parse(payload.path("meta").path("range").path("from").asString());
    Instant to = Instant.parse(payload.path("meta").path("range").path("to").asString());
    long allowed = 0;
    long rejected = 0;
    Instant previous = null;
    for (JsonNode bucket : buckets) {
      Instant start = Instant.parse(bucket.path("start").asString());
      assertThat(start.toEpochMilli() % (seconds * 1000))
          .as("a bucket starts at a multiple of the bucket length")
          .isZero();
      if (previous != null) {
        assertThat(Duration.between(previous, start)).isEqualTo(Duration.ofSeconds(seconds));
      }
      previous = start;
      allowed += bucket.path("allowed").asLong();
      rejected += bucket.path("rejected").asLong();
    }
    Instant first = Instant.parse(buckets.get(0).path("start").asString());
    assertThat(first).as("the first bucket holds the start").isBeforeOrEqualTo(from);
    assertThat(first.plusSeconds(seconds)).isAfter(from);
    assertThat(previous).as("the last bucket holds the end").isBefore(to);
    assertThat(previous.plusSeconds(seconds)).isAfterOrEqualTo(to);
    assertThat(payload.path("totals").path("allowed").asLong()).isEqualTo(allowed);
    assertThat(payload.path("totals").path("rejected").asLong()).isEqualTo(rejected);
  }

  private static JsonNode assertError(Reply reply, String code, String message) {
    return UpstreamOutcomeChecks.assertError(reply, code, message);
  }

  // The captured time series of the last five minutes with one change, as a scripted answer.
  private static String trafficWith(Consumer<ObjectNode> change) {
    ObjectNode body = (ObjectNode) Fixtures.load("timeseries.window-5m.user").json();
    change.accept(body);
    return body.toString();
  }

  private static ObjectNode bucket(ObjectNode body, int index) {
    return (ObjectNode) body.get("buckets").get(index);
  }

  private static ArrayNode buckets(ObjectNode body) {
    return (ArrayNode) body.get("buckets");
  }

  private void answer(String subject, String body) {
    adminApi.subject(subject).fault(Fault.status(200, "application/json", body));
  }

  @Test
  void theDefaultCallShowsTheTrafficOfTheLastHour() {
    JsonNode payload =
        golden(
            "traffic-default",
            "timeseries.window-1h.user",
            Map.of(),
            "fluxgate_get_traffic.default");

    assertThat(payload.path("bucketSeconds").asLong()).isEqualTo(30);
    assertThat(payload.path("buckets")).hasSize(121);
    assertThat(payload.path("totals").path("allowed").asLong()).isEqualTo(4293);
    assertThat(payload.path("totals").path("rejected").asLong()).isEqualTo(215);
    JsonNode range = payload.path("meta").path("range");
    assertThat(range.propertyNames()).containsExactly("from", "to", "window");
    assertThat(range.path("window").asString()).isEqualTo("1h");
    assertThat(range.path("from").asString())
        .as("the range is the one that the Admin API reports")
        .isEqualTo(MonitoringChecks.iso(1798179668104L));
    assertThat(range.path("to").asString()).isEqualTo(MonitoringChecks.iso(1798183268104L));
    assertThat(payload.path("buckets").get(0).path("start").asString())
        .as("the first bucket starts before the range and so covers only part of its length")
        .isEqualTo(MonitoringChecks.iso(1798179660000L));
    assertThat(adminApi.requestsOf("traffic-default").get(0).rawQuery()).isEqualTo("window=1h");
  }

  @Test
  void everyWindowComesWithTheBucketLengthThatTheAdminApiChose() {
    JsonNode fiveMinutes =
        golden(
            "traffic-5m",
            "timeseries.window-5m.user",
            arguments("window", "5m"),
            "fluxgate_get_traffic.window-5m");
    assertThat(fiveMinutes.path("bucketSeconds").asLong()).isEqualTo(10);
    assertThat(fiveMinutes.path("buckets")).hasSize(31);

    JsonNode quarter =
        golden(
            "traffic-15m",
            "timeseries.window-15m.user",
            arguments("window", "15m"),
            "fluxgate_get_traffic.window-15m");
    assertThat(quarter.path("bucketSeconds").asLong()).isEqualTo(10);
    assertThat(quarter.path("buckets")).hasSize(91);

    JsonNode sixHours =
        golden(
            "traffic-6h",
            "timeseries.window-6h.user",
            arguments("window", "6h"),
            "fluxgate_get_traffic.window-6h");
    assertThat(sixHours.path("bucketSeconds").asLong()).isEqualTo(300);
    assertThat(sixHours.path("buckets")).hasSize(73);

    JsonNode day =
        golden(
            "traffic-24h",
            "timeseries.window-24h.user",
            arguments("window", "24h"),
            "fluxgate_get_traffic.window-24h");
    assertThat(day.path("bucketSeconds").asLong()).isEqualTo(900);
    assertThat(day.path("buckets")).hasSize(97);
    assertThat(day.path("meta").path("range").path("window").asString()).isEqualTo("24h");
    assertThat(day.path("totals").path("allowed").asLong()).isEqualTo(8898);
    assertThat(day.path("totals").path("rejected").asLong()).isEqualTo(428);
  }

  @Test
  void aRangeOfTwoTimesIsSentAsEpochMillisecondsAndReportedWithoutAWindow() {
    JsonNode second =
        golden(
            "traffic-1s",
            "timeseries.from-to-1s.user",
            arguments(
                "from",
                MonitoringChecks.iso(1798183174725L),
                "to",
                MonitoringChecks.iso(1798183175725L)),
            "fluxgate_get_traffic.from-to-1s");
    assertThat(second.path("meta").path("range").propertyNames()).containsExactly("from", "to");
    assertThat(second.path("buckets"))
        .as("a range of one second lies inside one bucket of ten seconds")
        .hasSize(1);
    assertThat(second.path("bucketSeconds").asLong()).isEqualTo(10);
    Recorded request = adminApi.requestsOf("traffic-1s").get(0);
    assertThat(request.rawQuery()).isEqualTo("from=1798183174725&to=1798183175725");
    assertThat(request.parameters())
        .containsOnlyKeys("from", "to")
        .containsEntry("from", "1798183174725")
        .containsEntry("to", "1798183175725");

    JsonNode unaligned =
        golden(
            "traffic-2h",
            "timeseries.from-to-2h-unaligned.user",
            arguments("from", "2026-12-25T05:19:35.722Z", "to", "2026-12-25T07:19:35.722999999Z"),
            "fluxgate_get_traffic.from-to-2h-unaligned");
    assertThat(unaligned.path("bucketSeconds").asLong()).isEqualTo(60);
    assertThat(unaligned.path("meta").path("range").path("from").asString())
        .isEqualTo("2026-12-25T05:19:35.722Z");
    assertThat(unaligned.path("buckets").get(0).path("start").asString())
        .isEqualTo("2026-12-25T05:19:00.000Z");

    JsonNode day =
        golden(
            "traffic-24h-exact",
            "timeseries.from-to-24h-exact.user",
            arguments(
                "from",
                MonitoringChecks.iso(1798096868852L),
                "to",
                MonitoringChecks.iso(1798183268852L)),
            "fluxgate_get_traffic.from-to-24h-exact");
    assertThat(day.path("bucketSeconds").asLong()).isEqualTo(900);
    assertThat(day.path("meta").path("range").has("window")).isFalse();
  }

  @Test
  void oneRuleSetCanBeAskedForAndAnUnknownOneGivesZeros() {
    JsonNode checkout =
        golden(
            "traffic-ruleset",
            "timeseries.ruleset.user",
            arguments("ruleSetId", "checkout-api"),
            "fluxgate_get_traffic.ruleset");
    assertThat(checkout.path("totals").path("allowed").asLong()).isEqualTo(2207);
    assertThat(checkout.path("totals").path("rejected").asLong()).isEqualTo(135);
    Recorded request = adminApi.requestsOf("traffic-ruleset").get(0);
    assertThat(request.rawQuery()).isEqualTo("window=1h&ruleSetId=checkout-api");
    assertThat(request.parameters())
        .containsOnlyKeys("window", "ruleSetId")
        .containsEntry("ruleSetId", "checkout-api");

    JsonNode login =
        golden(
            "traffic-30m-ruleset",
            "timeseries.from-to-30m-ruleset.user",
            arguments(
                "from",
                MonitoringChecks.iso(1798181375725L),
                "to",
                MonitoringChecks.iso(1798183175725L),
                "ruleSetId",
                "login-api"),
            "fluxgate_get_traffic.from-to-30m-ruleset");
    assertThat(login.path("totals").path("allowed").asLong()).isEqualTo(317);
    assertThat(adminApi.requestsOf("traffic-30m-ruleset").get(0).rawQuery())
        .isEqualTo("from=1798181375725&to=1798183175725&ruleSetId=login-api");

    JsonNode unknown =
        golden(
            "traffic-ruleset-unknown",
            "timeseries.ruleset-unknown.user",
            arguments("ruleSetId", "no-such-set"),
            "fluxgate_get_traffic.ruleset-unknown");
    assertThat(unknown.path("buckets")).as("empty buckets are listed too").hasSize(121);
    assertThat(unknown.path("totals").path("allowed").asLong()).isZero();
    assertThat(unknown.path("totals").path("rejected").asLong()).isZero();
    for (JsonNode bucket : unknown.path("buckets")) {
      assertThat(bucket.path("allowed").asLong() + bucket.path("rejected").asLong()).isZero();
    }
  }

  @Test
  void aRuleSetIdWithMarkupAndPunctuationIsSentEncodedAndNeverComesBack() {
    String subject = "traffic-odd-id";
    JsonNode payload =
        golden(
            subject,
            "oddset.timeseries.user",
            arguments(
                "from",
                MonitoringChecks.iso(1798183077848L),
                "to",
                MonitoringChecks.iso(1798183377848L),
                "ruleSetId",
                ODD_ID),
            "fluxgate_get_traffic.odd-id");

    Recorded request = adminApi.requestsOf(subject).get(0);
    assertThat(request.rawQuery())
        .isEqualTo("from=1798183077848&to=1798183377848&ruleSetId=" + ODD_ID_ENCODED);
    assertThat(request.parameters())
        .containsOnlyKeys("from", "to", "ruleSetId")
        .containsEntry("ruleSetId", ODD_ID);
    assertThat(payload.toString()).doesNotContain("team a", "<x>");
    MonitoringChecks.assertNoControlOrFormatCharacter(payload);
  }

  @Test
  void theTimeSeriesOfTheLegacyStateIsReadLikeAnyOther() {
    JsonNode payload =
        golden(
            "traffic-legacy",
            "legacy-unassigned.timeseries.user",
            arguments("window", "15m"),
            "fluxgate_get_traffic.legacy-unassigned");

    assertThat(payload.path("totals").path("allowed").asLong()).isEqualTo(957);
    assertThat(payload.path("totals").path("rejected").asLong()).isEqualTo(49);
  }

  @Test
  void theAdminApiGetsTheRangeInOneFormAndTheRuleSetIdAsAQueryValue() {
    String subject = "traffic-wire";
    adminApi.subject(subject).serveAnyQuery("GET", PATH, "timeseries.window-1h.user");
    String token = issuer.mint(subject);
    Instant from = Instant.parse("2026-12-25T06:00:00.123456789Z");
    Instant to = Instant.parse("2026-12-25T07:00:00.999999999Z");
    String punctuation = "a+b=c&d e\u00e9\ud55c#?/%";

    List<Map<String, Object>> calls =
        List.of(
            Map.of(),
            arguments("window", "1h"),
            arguments("window", "5m", "ruleSetId", "checkout-api"),
            arguments("from", from.toString(), "to", to.toString()),
            arguments("from", from.toString(), "to", to.toString(), "ruleSetId", ODD_ID),
            arguments("window", "24h", "ruleSetId", punctuation));
    for (Map<String, Object> call : calls) {
      ToolAssertions.assertSuccess(client, token, TOOL, client.callTool(token, TOOL, call));
    }

    List<Recorded> requests = MonitoringChecks.assertPlainReads(subject, token, PATH);
    List<String> queries = requests.stream().map(Recorded::rawQuery).toList();
    assertThat(queries)
        .as("a window goes out as its code, two times as epoch milliseconds, never both")
        .containsExactly(
            "window=1h",
            "window=1h",
            "window=5m&ruleSetId=checkout-api",
            "from=1798178400123&to=1798182000999",
            "from=1798178400123&to=1798182000999&ruleSetId=" + ODD_ID_ENCODED,
            "window=24h&ruleSetId=a%2Bb%3Dc%26d%20e%C3%A9%ED%95%9C%23%3F%2F%25");
    assertThat(requests.get(0).parameters()).containsOnlyKeys("window");
    assertThat(requests.get(3).parameters())
        .containsOnlyKeys("from", "to")
        .containsEntry("from", Long.toString(from.toEpochMilli()))
        .containsEntry("to", Long.toString(to.toEpochMilli()));
    assertThat(requests.get(5).parameters())
        .as("the id arrives as the caller wrote it")
        .containsOnlyKeys("window", "ruleSetId")
        .containsEntry("ruleSetId", punctuation);
  }

  @Test
  void theListShowsTheToolWithItsStrictSchemaTitleAndAnnotations() {
    String token = issuer.mint("traffic-listing");
    JsonNode definition = ToolAssertions.definition(client, token, TOOL);

    assertThat(definition.path("title").asString()).isEqualTo("Show traffic over time");
    assertThat(definition.path("description").asString())
        .contains(
            "Empty buckets are included",
            "totals cover the whole range, also when meta.truncated is true",
            "between 10 seconds and 15 minutes",
            "the first and the last one usually cover only part of it",
            "a low number there is no drop in traffic",
            "An unknown ruleSetId gives zeros, not an error",
            MonitoringChecks.RECORDED,
            "up to 10 seconds old",
            "FluxGate deletes old decisions, after 30 days unless the operator chose another time",
            "zeros for an older range do not mean that there was no traffic");
    MonitoringChecks.assertJoinedCleanly(definition.path("description").asString());
    String expected =
        "{\"type\":\"object\",\"properties\":{"
            + MonitoringChecks.RANGE_PROPERTIES
            + ",\"ruleSetId\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128}},"
            + "\"additionalProperties\":false}";
    JsonNode input = definition.path("inputSchema");
    assertThat(MonitoringChecks.withoutDescriptions(input))
        .isEqualTo(McpTestClient.JSON.readTree(expected));
    assertThat(input.path("properties").propertyNames())
        .containsExactly("window", "from", "to", "ruleSetId");
    assertThat(input.has("required")).as("no argument is required").isFalse();
    assertThat(definition.path("annotations"))
        .isEqualTo(McpTestClient.JSON.readTree("{\"readOnlyHint\":true,\"openWorldHint\":false}"));

    JsonNode output = definition.path("outputSchema");
    assertThat(output.has("additionalProperties")).isFalse();
    assertThat(output.path("properties").propertyNames())
        .containsExactly("bucketSeconds", "buckets", "totals", "meta");
    assertThat(MonitoringChecks.texts(output.path("required")))
        .containsExactly("bucketSeconds", "buckets", "totals", "meta");
    JsonNode bucket = output.path("properties").path("buckets").path("items");
    assertThat(bucket.has("additionalProperties")).isFalse();
    assertThat(bucket.path("properties").propertyNames())
        .containsExactly("start", "allowed", "rejected");
    assertThat(MonitoringChecks.texts(bucket.path("required")))
        .containsExactly("start", "allowed", "rejected");
    assertThat(bucket.path("properties").path("start").path("format").asString())
        .isEqualTo("date-time");
    assertThat(bucket.at("/properties/start/description").asString())
        .contains("The first one can lie before the range.");
    JsonNode totals = output.path("properties").path("totals");
    assertThat(totals.has("additionalProperties")).isFalse();
    assertThat(MonitoringChecks.texts(totals.path("required")))
        .containsExactly("allowed", "rejected");
    JsonNode meta = output.path("properties").path("meta");
    assertThat(MonitoringChecks.texts(meta.path("required")))
        .containsExactly("source", "fetchedAt", "truncated", "range");
  }

  @Test
  void everyArgumentRuleIsAnsweredWithTheArgumentNameBeforeTheAdminApiIsAsked() {
    String subject = "traffic-arguments";
    adminApi.subject(subject).serveAnyQuery("GET", PATH, "timeseries.window-1h.user");
    String token = issuer.mint(subject);
    List<Violation> violations = new ArrayList<>(MonitoringChecks.rangeViolations());
    violations.addAll(
        List.of(
            new Violation("{\"ruleSetId\":\"\"}", "ruleSetId", "ruleSetId must not be empty."),
            new Violation("{\"ruleSetId\":\"   \"}", "ruleSetId", "ruleSetId must not be blank."),
            new Violation(
                "{\"ruleSetId\":\"" + "r".repeat(129) + "\"}",
                "ruleSetId",
                "ruleSetId must be at most 128 characters long."),
            new Violation(
                "{\"ruleSetId\":\"" + "\ud801\udc00".repeat(129) + "\"}",
                "ruleSetId",
                "ruleSetId must be at most 128 characters long."),
            new Violation(
                "{\"ruleSetId\":\"checkout\\napi\"}",
                "ruleSetId",
                "ruleSetId must not contain control or invisible characters."),
            new Violation(
                "{\"ruleSetId\":\"checkout\\u0000\"}",
                "ruleSetId",
                "ruleSetId must not contain control or invisible characters."),
            new Violation("{\"ruleSetId\":7}", "ruleSetId", "ruleSetId must be a string."),
            new Violation("{\"ruleSetId\":true}", "ruleSetId", "ruleSetId must be a string."),
            new Violation(
                "{\"ruleSetId\":[\"checkout-api\"]}", "ruleSetId", "ruleSetId must be a string."),
            new Violation(
                "{\"ruleSetId\":{\"id\":\"checkout-api\"}}",
                "ruleSetId",
                "ruleSetId must be a string."),
            new Violation(
                "{\"window\":\"1h\",\"from\":\"2026-12-25T01:00:00Z\",\"ruleSetId\":\"a\"}",
                "window",
                MonitoringChecks.COMBINED),
            new Violation("{\"limit\":10}", "limit", ACCEPTED),
            new Violation("{\"includeTrend\":true}", "includeTrend", ACCEPTED),
            new Violation("{\"ruleSetID\":\"checkout-api\"}", "ruleSetID", ACCEPTED),
            new Violation("{\"window\":\"1h\",\"bucketSeconds\":60}", "bucketSeconds", ACCEPTED)));

    MonitoringChecks.assertRefused(client, token, TOOL, violations);

    assertThat(adminApi.requestsOf(subject)).as("no refused call reaches the Admin API").isEmpty();
  }

  @Test
  void theBoundsOfTheArgumentsAreAccepted() {
    String subject = "traffic-bounds";
    adminApi.subject(subject).serveAnyQuery("GET", PATH, "timeseries.window-5m.user");
    String token = issuer.mint(subject);
    Instant now = Instant.now();
    String hourAgo = Times.iso(now.minus(Duration.ofHours(1)));
    String halfAMinuteAhead = Times.iso(now.plus(Duration.ofSeconds(30)));
    String dayAgo = Times.iso(now.minus(Duration.ofHours(24)));
    String nowText = Times.iso(now);
    String longest = "\ud801\udc00".repeat(128);

    for (String valid :
        List.of(
            "{\"from\":\"" + hourAgo + "\",\"to\":\"" + halfAMinuteAhead + "\"}",
            "{\"from\":\"" + dayAgo + "\",\"to\":\"" + nowText + "\"}",
            "{\"window\":null,\"from\":\"" + hourAgo + "\",\"to\":\"" + nowText + "\"}",
            "{\"window\":null,\"from\":null,\"to\":null,\"ruleSetId\":null}",
            "{\"ruleSetId\":\"x\"}",
            "{\"ruleSetId\":\"" + longest + "\"}",
            "{\"window\":\"24h\",\"ruleSetId\":\"" + "r".repeat(128) + "\"}")) {
      Reply reply = MonitoringChecks.raw(client, token, TOOL, valid);
      assertThat(reply.toolError()).as("accepted %s", valid).isFalse();
      ToolAssertions.assertSuccess(client, token, TOOL, reply);
    }

    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).hasSize(7);
    assertThat(requests.get(0).parameters())
        .as("an end thirty seconds ahead goes out as it was given")
        .containsOnlyKeys("from", "to")
        .containsEntry("to", Long.toString(Instant.parse(halfAMinuteAhead).toEpochMilli()));
    assertThat(requests.get(1).parameters())
        .as("a span of exactly 24 hours goes out as it was given")
        .containsEntry("from", Long.toString(Instant.parse(dayAgo).toEpochMilli()))
        .containsEntry("to", Long.toString(Instant.parse(nowText).toEpochMilli()));
    assertThat(requests.get(3).rawQuery()).as("null counts as not sent").isEqualTo("window=1h");
    assertThat(requests.get(5).parameters())
        .as("the length of an id is counted in characters, not in code units")
        .containsEntry("ruleSetId", longest);
  }

  @Test
  void everyOutcomeOfTheAdminApiBecomesTheToolErrorOfTheMapping() {
    UpstreamOutcomeChecks.assertEveryOutcome(
        "traffic-outcomes",
        token -> client.callTool(token, TOOL, arguments("ruleSetId", "checkout-api")),
        AdminEndpoint.TIMESERIES);
  }

  @Test
  void theMenuGateOfTheAdminApiDecidesWhoSeesTheTraffic() {
    String rulesMenuOff = "traffic-rules-menu-off";
    adminApi
        .subject(rulesMenuOff)
        .serveFor("GET", PATH + "?window=1h", "menu-gate.2-rules-off.timeseries.user");
    String token = issuer.mint(rulesMenuOff);
    JsonNode payload =
        ToolAssertions.assertSuccess(client, token, TOOL, client.callTool(token, TOOL, Map.of()));
    assertThat(payload.path("buckets")).as("the traffic needs the overview menu only").hasSize(121);
    assertThat(payload.path("totals").path("allowed").asLong()).isEqualTo(4284);
    assertThat(payload.path("totals").path("rejected").asLong()).isEqualTo(212);

    Map<String, String> refused =
        Map.of(
            "traffic-overview-menu-off", "menu-gate.1-overview-off.timeseries.user",
            "traffic-both-menus-off", "menu-gate.3-both-off.timeseries.user");
    for (Map.Entry<String, String> state : refused.entrySet()) {
      adminApi.subject(state.getKey()).serveFor("GET", PATH + "?window=1h", state.getValue());
      assertError(
          client.callTool(issuer.mint(state.getKey()), TOOL, Map.of()),
          "access_denied",
          UpstreamOutcomeChecks.MENU_OFF);
      assertThat(adminApi.requestsOf(state.getKey())).hasSize(1);
    }

    String roleMissing = "traffic-role-missing";
    adminApi.subject(roleMissing).serveFor("GET", PATH + "?window=1h", "denied.audit-list.user");
    assertError(
        client.callTool(issuer.mint(roleMissing), TOOL, Map.of()),
        "access_denied",
        UpstreamOutcomeChecks.ROLE_NOT_ALLOWED);
  }

  @Test
  void theCapturedFailuresOfTheTimeSeriesBecomeTheRightToolErrors() {
    String subject = "traffic-captured-failures";
    adminApi
        .subject(subject)
        .serve("timeseries.to-future-10m.user", "outage.mongo-stopped.timeseries.user")
        .serveFor("GET", PATH + "?window=24h", "timeseries.window-invalid.user");
    String token = issuer.mint(subject);

    JsonNode future =
        assertError(
            client.callTool(
                token,
                TOOL,
                arguments(
                    "from",
                    MonitoringChecks.iso(1798179668852L),
                    "to",
                    MonitoringChecks.iso(1798183868852L))),
            "invalid_argument",
            UpstreamOutcomeChecks.REJECTED_PREFIX
                + "Invalid field 'to': must not be in the future");
    assertThat(future.has("argument"))
        .as("a refusal of the Admin API names no argument of the tool")
        .isFalse();
    assertError(
        client.callTool(
            token,
            TOOL,
            arguments(
                "from",
                MonitoringChecks.iso(1798180441628L),
                "to",
                MonitoringChecks.iso(1798184056104L))),
        "backend_unavailable",
        UpstreamOutcomeChecks.MONITORING_UNAVAILABLE);
    JsonNode rejected =
        assertError(
            client.callTool(token, TOOL, arguments("window", "24h")),
            "invalid_argument",
            UpstreamOutcomeChecks.REJECTED_PREFIX
                + "Invalid field 'window': must be one of: 5m, 15m, 1h, 6h, 24h");
    assertThat(rejected.has("argument")).isFalse();

    List<Recorded> requests = MonitoringChecks.assertPlainReads(subject, token, PATH);
    assertThat(requests.stream().map(Recorded::rawQuery).toList())
        .containsExactly(
            "from=1798179668852&to=1798183868852",
            "from=1798180441628&to=1798184056104",
            "window=24h");
  }

  @Test
  void anAnswerWithoutAnExpectedFieldIsAFailureOfTheAdminApi() {
    String subject = "traffic-unusable";
    String token = issuer.mint(subject);
    BigInteger beyondLong = new BigInteger("36893488147419103232");
    List<Consumer<ObjectNode>> broken =
        List.of(
            body -> body.remove("from"),
            body -> body.put("from", "2026-12-25T07:16:08.205Z"),
            body -> body.put("from", 1798182968205.5),
            body -> body.putNull("to"),
            body -> body.put("to", 999999999999999999L),
            body -> body.remove("bucketMillis"),
            body -> body.putNull("bucketMillis"),
            body -> body.put("bucketMillis", "10000"),
            body -> body.put("bucketMillis", 10000.5),
            body -> body.put("bucketMillis", 0),
            body -> body.put("bucketMillis", -10000),
            body -> body.put("bucketMillis", 1500),
            body -> body.put("bucketMillis", 999),
            body -> body.put("bucketMillis", beyondLong),
            body -> body.remove("buckets"),
            body -> body.putNull("buckets"),
            body -> body.putObject("buckets"),
            body -> body.put("buckets", "none"),
            body -> buckets(body).set(0, JsonNodeFactory.instance.numberNode(1)),
            body -> buckets(body).set(30, JsonNodeFactory.instance.nullNode()),
            body -> buckets(body).set(15, JsonNodeFactory.instance.arrayNode()),
            body -> bucket(body, 0).remove("start"),
            body -> bucket(body, 0).putNull("start"),
            body -> bucket(body, 0).put("start", "2026-12-25T07:16:00.000Z"),
            body -> bucket(body, 0).put("start", 1798182960000.5),
            body -> bucket(body, 30).put("start", 999999999999999999L),
            body -> bucket(body, 1).remove("allowed"),
            body -> bucket(body, 1).put("allowed", "13"),
            body -> bucket(body, 1).put("allowed", 13.5),
            body -> bucket(body, 1).put("allowed", beyondLong),
            body -> bucket(body, 30).remove("rejected"),
            body -> bucket(body, 30).put("rejected", true),
            body -> bucket(body, 30).putNull("rejected"),
            body -> {
              bucket(body, 3).put("allowed", Long.MAX_VALUE);
              bucket(body, 4).put("allowed", 1);
            },
            body -> {
              bucket(body, 29).put("rejected", Long.MAX_VALUE);
              bucket(body, 30).put("rejected", Long.MAX_VALUE);
            });
    for (Consumer<ObjectNode> change : broken) {
      answer(subject, trafficWith(change));
      assertError(
          client.callTool(token, TOOL, Map.of()), "backend_error", UpstreamOutcomeChecks.FAILED);
    }
    for (String body : List.of("[]", "null", "{}", "7", "\"timeseries\"")) {
      answer(subject, body);
      assertError(
          client.callTool(token, TOOL, Map.of()), "backend_error", UpstreamOutcomeChecks.FAILED);
    }
    assertThat(adminApi.requestsOf(subject)).hasSize(broken.size() + 5);
  }

  @Test
  void theSumsCoverEveryBucketAndFieldsThatAreNotNamedStayBehind() {
    String subject = "traffic-lenient";
    String token = issuer.mint(subject);

    answer(
        subject,
        trafficWith(
            body -> {
              body.remove("window");
              body.put("actor", "somebody");
              bucket(body, 0).put("key", "user:masked");
              bucket(body, 1).put("ruleSetId", "checkout-api");
              bucket(body, 2).put("allowed", 3_000_000_000L);
              bucket(body, 3).put("rejected", 4_000_000_000L);
              body.put("bucketMillis", 86_400_000L);
            }));
    Reply reply = client.callTool(token, TOOL, arguments("window", "5m"));
    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    assertOnlyTheNamedFields(reply);
    assertThat(payload.toString()).doesNotContain("user:masked", "somebody", "checkout-api");
    assertThat(payload.path("bucketSeconds").asLong()).isEqualTo(86_400);
    assertThat(payload.path("buckets")).hasSize(31);
    assertThat(payload.path("totals").path("allowed").asLong())
        .as("a sum beyond 32 bits is kept")
        .isEqualTo(245 - 14 + 3_000_000_000L);
    assertThat(payload.path("totals").path("rejected").asLong()).isEqualTo(24 - 1 + 4_000_000_000L);
    assertThat(payload.path("meta").path("range").path("window").asString())
        .as("the window of a result is the one that was asked for")
        .isEqualTo("5m");

    answer(subject, trafficWith(body -> body.putArray("buckets")));
    JsonNode empty =
        ToolAssertions.assertSuccess(client, token, TOOL, client.callTool(token, TOOL, Map.of()));
    assertThat(empty.path("buckets").isArray()).isTrue();
    assertThat(empty.path("buckets")).isEmpty();
    assertThat(empty.path("totals").path("allowed").asLong()).isZero();
    assertThat(empty.path("totals").path("rejected").asLong()).isZero();
    assertThat(empty.path("meta").path("truncated").asBoolean()).isFalse();
    assertThat(empty.path("meta").path("range").path("from").asString())
        .isEqualTo(MonitoringChecks.iso(1798182968205L));
  }
}
