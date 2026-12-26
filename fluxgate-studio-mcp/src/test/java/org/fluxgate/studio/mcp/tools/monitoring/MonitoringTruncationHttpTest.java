package org.fluxgate.studio.mcp.tools.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The size limit for a result, applied to the three monitoring tools. No captured answer is large
 * enough for the usual limit, so this class runs an application of its own with a small one. Every
 * tool names its main list, and a result that is too large loses elements from the end of that list
 * until it fits. Everything else of the result stays as it is, and the result says that it was cut.
 */
@StudioMcpHttpTest
@TestPropertySource(
    properties =
        "fluxgate.studio.mcp.limits.max-result-bytes=" + MonitoringTruncationHttpTest.LIMIT)
class MonitoringTruncationHttpTest {

  static final int LIMIT = 700;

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

  private static int bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8).length;
  }

  // The list of the result is the longest start of the full list that fits into the limit.
  private static int assertCutToFit(Reply reply, String list, JsonNode full) {
    JsonNode payload = reply.structured();
    assertThat(bytes(reply.text())).as("the result fits").isLessThanOrEqualTo(LIMIT);
    assertThat(payload.path("meta").path("truncated").asBoolean())
        .as("the result says that it was cut")
        .isTrue();
    JsonNode shown = payload.path(list);
    JsonNode all = full.path(list);
    assertThat(shown.size()).isPositive().isLessThan(all.size());
    for (int i = 0; i < shown.size(); i++) {
      assertThat(shown.get(i)).as("element %s of %s", i, list).isEqualTo(all.get(i));
    }
    ObjectNode longer = (ObjectNode) payload.deepCopy();
    ((ArrayNode) longer.get(list)).add(all.get(shown.size()));
    assertThat(bytes(longer.toString())).as("one more element would not fit").isGreaterThan(LIMIT);
    return shown.size();
  }

  @Test
  void aLongListOfRuleSetsLosesItsLastRowsAndKeepsItsCountAndTotals() {
    String subject = "rulesets-truncation";
    adminApi.subject(subject).serve("overview.window-24h.user", "overview.window-6h.user");
    String token = issuer.mint(subject);
    String tool = ToolNames.LIST_RULE_SETS;
    JsonNode full = MonitoringChecks.goldenFile("fluxgate_list_rule_sets.window-24h-trend");

    Reply reply =
        client.callTool(
            token, tool, arguments("window", "24h", "limit", 100, "includeTrend", true));

    JsonNode payload = ToolAssertions.assertSuccess(client, token, tool, reply);
    int shown = assertCutToFit(reply, "ruleSets", full);
    assertThat(shown).isLessThan(5);
    assertThat(payload.path("ruleSetCount").asInt())
        .as("the count still tells how many rule sets the Admin API listed")
        .isEqualTo(5);
    assertThat(payload.path("totals")).isEqualTo(full.path("totals"));
    assertThat(payload.path("meta").path("range")).isEqualTo(full.path("meta").path("range"));
    assertThat(payload.path("ruleSets").get(0).path("trend")).hasSize(12);

    Reply limited =
        client.callTool(token, tool, arguments("window", "24h", "limit", 4, "includeTrend", true));
    JsonNode cutTwice = ToolAssertions.assertSuccess(client, token, tool, limited);
    assertThat(assertCutToFit(limited, "ruleSets", full))
        .as("the size limit cuts further than the limit of the caller")
        .isEqualTo(shown);
    assertThat(cutTwice.path("ruleSetCount").asInt()).isEqualTo(5);

    Reply small = client.callTool(token, tool, arguments("window", "6h", "limit", 2));
    JsonNode fitting = ToolAssertions.assertSuccess(client, token, tool, small);
    assertThat(bytes(small.text())).isLessThanOrEqualTo(LIMIT);
    assertThat(fitting.path("ruleSets"))
        .as("a result that fits keeps every row that the caller asked for")
        .isEqualTo(
            MonitoringChecks.goldenFile("fluxgate_list_rule_sets.window-6h-limit-2")
                .path("ruleSets"));
  }

  @Test
  void aLongTimeSeriesLosesItsLastBucketsButItsTotalsCoverTheWholeRange() {
    String subject = "traffic-truncation";
    adminApi.subject(subject).serve("timeseries.window-1h.user", "timeseries.from-to-1s.user");
    String token = issuer.mint(subject);
    String tool = ToolNames.GET_TRAFFIC;
    JsonNode full = MonitoringChecks.goldenFile("fluxgate_get_traffic.default");

    Reply reply = client.callTool(token, tool, Map.of());

    JsonNode payload = ToolAssertions.assertSuccess(client, token, tool, reply);
    int shown = assertCutToFit(reply, "buckets", full);
    assertThat(full.path("buckets")).hasSize(121);
    long allowed = 0;
    long rejected = 0;
    for (JsonNode bucket : payload.path("buckets")) {
      allowed += bucket.path("allowed").asLong();
      rejected += bucket.path("rejected").asLong();
    }
    assertThat(payload.path("totals").path("allowed").asLong())
        .as("the sum covers all 121 buckets, not only the %s that are shown", shown)
        .isEqualTo(4293)
        .isGreaterThan(allowed);
    assertThat(payload.path("totals").path("rejected").asLong())
        .isEqualTo(215)
        .isGreaterThan(rejected);
    assertThat(payload.path("bucketSeconds").asLong()).isEqualTo(30);
    assertThat(payload.path("meta").path("range")).isEqualTo(full.path("meta").path("range"));

    Reply small =
        client.callTool(
            token,
            tool,
            arguments(
                "from",
                MonitoringChecks.iso(1798183174725L),
                "to",
                MonitoringChecks.iso(1798183175725L)));
    JsonNode fitting = ToolAssertions.assertSuccess(client, token, tool, small);
    assertThat(fitting.path("buckets")).hasSize(1);
    assertThat(fitting.path("meta").path("truncated").asBoolean())
        .as("a result that fits is not marked")
        .isFalse();
  }

  @Test
  void aLongRankingLosesItsLastEntries() {
    String subject = "ranking-truncation";
    adminApi
        .subject(subject)
        .serveFor(
            "GET", "/api/monitoring/top-rejected?window=1h&limit=51", "top-rejected.limit-50.user")
        .serveFor(
            "GET", "/api/monitoring/top-rejected?window=1h&limit=2", "top-rejected.limit-1.user");
    String token = issuer.mint(subject);
    String tool = ToolNames.LIST_TOP_REJECTED;
    JsonNode full = MonitoringChecks.goldenFile("fluxgate_list_top_rejected.limit-50");

    Reply reply = client.callTool(token, tool, arguments("limit", 50));

    JsonNode payload = ToolAssertions.assertSuccess(client, token, tool, reply);
    int shown = assertCutToFit(reply, "entries", full);
    assertThat(shown).isLessThan(11);
    assertThat(payload.path("meta").path("range").path("window").asString()).isEqualTo("1h");
    assertThat(reply.text()).doesNotContain("user:masked", "\"key\"", "\"k\"");

    Reply small = client.callTool(token, tool, arguments("limit", 1));
    JsonNode fitting = ToolAssertions.assertSuccess(client, token, tool, small);
    assertThat(fitting.path("entries")).hasSize(1);
    assertThat(fitting.path("meta").path("truncated").asBoolean())
        .as("a result that fits is not marked")
        .isFalse();
  }
}
