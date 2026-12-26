package org.fluxgate.studio.mcp.tools.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
import org.fluxgate.studio.mcp.support.StubIssuer.Mode;
import org.fluxgate.studio.mcp.support.StubIssuer.Script;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.support.UpstreamOutcomeChecks;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.tools.rules.RuleToolTesting.Violation;
import org.fluxgate.studio.mcp.upstream.AdminEndpoint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that estimates a burst against one stored rule, through real HTTP against the stub Admin
 * API. It covers the golden outputs for the captured estimates, what goes to the Admin API, the
 * listing of the tool, every rule for its arguments, every outcome of the Admin API with the
 * missing and the ambiguous rule, answers with missing or mistyped fields, the cleaning of text,
 * the result size limit and the privacy of the output.
 */
@StudioMcpHttpTest
class SimulateRuleToolHttpTest {

  private static final String TOOL = ToolNames.SIMULATE_RULE;
  private static final String PATH = "/api/rules/checkout-api-per-user/simulate";
  private static final String FAILED = UpstreamOutcomeChecks.FAILED;
  private static final String ESTIMATE = "token_bucket_from_stored_rule";
  private static final String ACCEPTED =
      "Unknown argument. This tool accepts: ruleId, ruleSetId, requests, seconds.";
  private static final String REQUESTS_RULE = "requests must be an integer between 1 and 1000000.";
  private static final String SECONDS_RULE = "seconds must be an integer between 1 and 86400.";
  private static final String BURST_BODY = "{\"requests\":150,\"seconds\":60}";
  private static final String BURST =
      "{\"ruleId\":\"checkout-api-per-user\",\"requests\":150,\"seconds\":60}";
  private static final String BURST_SCOPED =
      "{\"ruleId\":\"checkout-api-per-user\",\"ruleSetId\":\"checkout-api\",\"requests\":150,"
          + "\"seconds\":60}";
  private static final String MADE_UP =
      "{\"ruleId\":\"made-up-rule\",\"requests\":150,\"seconds\":60}";

  /**
   * An answer that no capture holds. The first band is so large that the arithmetic of the Admin
   * API overflows and stops at the largest whole number of 64 bits. The second band is the most
   * restrictive one, so the numbers of the whole answer are the ones of that band.
   */
  private static final String OVERFLOW_ANSWER =
      "{\"ruleId\":\"huge-rule\",\"requests\":1000000,\"seconds\":86400,\"allowed\":true,"
          + "\"consumed\":1000000,\"remaining\":3000000,\"bands\":[{\"label\":\"huge\","
          + "\"windowSeconds\":1,\"capacity\":4611686018427387904,\"algorithm\":\"TOKEN_BUCKET\","
          + "\"available\":9223372036854775807,\"consumed\":1000000,"
          + "\"remaining\":9223372036853775807,\"exceeded\":false},{\"label\":\"per-day\","
          + "\"windowSeconds\":86400,\"capacity\":2000000,\"algorithm\":\"FIXED_WINDOW\","
          + "\"available\":4000000,\"consumed\":1000000,\"remaining\":3000000,"
          + "\"exceeded\":false}]}";

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  private Reply call(String token, String argumentsJson) {
    return RuleToolTesting.call(client, token, TOOL, argumentsJson);
  }

  private static JsonNode assertError(Reply reply, String code, String message) {
    return UpstreamOutcomeChecks.assertError(reply, code, message);
  }

  private static String arguments(String ruleId, String ruleSetId, long requests, long seconds) {
    ObjectNode arguments = McpTestClient.JSON.createObjectNode();
    arguments.put("ruleId", ruleId);
    if (ruleSetId != null) {
      arguments.put("ruleSetId", ruleSetId);
    }
    arguments.put("requests", requests);
    arguments.put("seconds", seconds);
    return arguments.toString();
  }

  // Replays one capture for a subject of its own and compares the result with a golden file.
  private JsonNode golden(String subject, String fixture, String goldenName, String arguments) {
    adminApi.subject(subject).serve(fixture);
    String token = issuer.mint(subject);

    Reply reply = call(token, arguments);

    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    Golden.assertMatches(goldenName, payload);
    RuleToolTesting.assertPrivate(reply, token, false);
    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).as("one call to the Admin API for one tool call").hasSize(1);
    RuleToolTesting.assertSentLikeCaptured(requests.get(0), fixture);
    RuleToolTesting.assertBearerIsTheExchangedToken(subject, token);
    assertShape(payload);
    assertTokenBucketNumbers(payload);
    return payload;
  }

  private static void assertShape(JsonNode payload) {
    assertThat(payload.propertyNames())
        .containsExactly(
            "ruleId",
            "ruleSetId",
            "requests",
            "seconds",
            "allowed",
            "consumed",
            "remaining",
            "bands",
            "estimate",
            "meta");
    assertThat(payload.path("estimate").asString()).isEqualTo(ESTIMATE);
    assertThat(payload.path("meta").path("source").asString())
        .isEqualTo("POST /api/rules/{id}/simulate");
    assertThat(payload.path("meta").path("truncated").asBoolean()).isFalse();
    for (JsonNode band : payload.path("bands")) {
      assertThat(band.propertyNames())
          .containsExactly(
              "label",
              "windowSeconds",
              "capacity",
              "algorithm",
              "available",
              "consumed",
              "remaining",
              "exceeded");
    }
  }

  /**
   * The numbers of an answer are the ones that the description of the tool promises. Every band has
   * capacity plus capacity times seconds divided by its window as available, whatever its
   * algorithm. When that is more than a whole number of 64 bits can hold, the band has no practical
   * limit and shows null. The numbers of the whole answer are the ones of the band with the
   * smallest available.
   */
  private static void assertTokenBucketNumbers(JsonNode payload) {
    BigInteger requests = payload.path("requests").bigIntegerValue();
    BigInteger seconds = payload.path("seconds").bigIntegerValue();
    BigInteger largest = BigInteger.valueOf(Long.MAX_VALUE);
    JsonNode tightest = null;
    BigInteger smallest = null;
    boolean anyExceeded = false;
    for (JsonNode band : payload.path("bands")) {
      BigInteger capacity = band.path("capacity").bigIntegerValue();
      BigInteger window = band.path("windowSeconds").bigIntegerValue();
      BigInteger available = capacity.add(capacity.multiply(seconds).divide(window)).min(largest);
      String label = band.path("label").asString();
      if (available.equals(largest)) {
        assertThat(band.path("available").isNull()).as("available of the band %s", label).isTrue();
        assertThat(band.path("remaining").isNull()).as("remaining of the band %s", label).isTrue();
      } else {
        assertThat(band.path("available").bigIntegerValue())
            .as("available of the band %s", label)
            .isEqualTo(available);
        assertThat(band.path("remaining").bigIntegerValue())
            .as("remaining of the band %s", label)
            .isEqualTo(available.subtract(requests.min(available)));
      }
      assertThat(band.path("consumed").bigIntegerValue())
          .as("consumed of the band %s", label)
          .isEqualTo(requests.min(available));
      assertThat(band.path("exceeded").asBoolean())
          .as("exceeded of the band %s", label)
          .isEqualTo(requests.compareTo(available) > 0);
      anyExceeded |= band.path("exceeded").asBoolean();
      if (smallest == null || available.compareTo(smallest) < 0) {
        smallest = available;
        tightest = band;
      }
    }
    assertThat(tightest).as("a rule has a band").isNotNull();
    assertThat(payload.path("allowed").asBoolean()).isEqualTo(!anyExceeded);
    assertThat(payload.path("consumed")).isEqualTo(tightest.path("consumed"));
    assertThat(payload.path("remaining")).isEqualTo(tightest.path("remaining"));
  }

  // Answers every request of the subject with the given estimate, whatever was asked.
  private void answer(String subject, JsonNode body) {
    adminApi.subject(subject).fault(Fault.status(200, "application/json", body.toString()));
  }

  @Test
  void aBurstThatFitsEveryBandIsAllowed() {
    JsonNode payload =
        golden("simulate-valid", "simulate.valid.user", "fluxgate_simulate_rule.valid", BURST);

    assertThat(payload.has("ruleSetId")).as("the member is there").isTrue();
    assertThat(payload.path("ruleSetId").isNull())
        .as("no rule set was passed, and the Admin API does not report one")
        .isTrue();
    assertThat(payload.has("idSanitized")).isFalse();
    assertThat(payload.path("allowed").asBoolean()).isTrue();
    assertThat(payload.path("consumed").asLong()).isEqualTo(150);
    assertThat(payload.path("remaining").asLong()).isEqualTo(50);
    assertThat(payload.path("bands")).hasSize(2);
    assertThat(payload.path("bands").path(1).path("algorithm").asString())
        .isEqualTo("SLIDING_WINDOW");
  }

  @Test
  void aBurstAboveABandIsNotAllowed() {
    JsonNode payload =
        golden(
            "simulate-exceeded",
            "simulate.exceeded.user",
            "fluxgate_simulate_rule.exceeded",
            arguments("checkout-api-per-user", null, 5000, 10));

    assertThat(payload.path("allowed").asBoolean()).isFalse();
    assertThat(payload.path("consumed").asLong())
        .as("what the most restrictive band can take")
        .isEqualTo(116);
    assertThat(payload.path("remaining").asLong()).isZero();
    for (JsonNode band : payload.path("bands")) {
      assertThat(band.path("exceeded").asBoolean()).isTrue();
      assertThat(band.path("remaining").asLong()).isZero();
    }
  }

  @Test
  void theLargestAndTheSmallestBurstAreEstimated() {
    JsonNode largest =
        golden(
            "simulate-bounds-max",
            "simulate.bounds-max.user",
            "fluxgate_simulate_rule.bounds-max",
            arguments("checkout-api-per-user", null, 1_000_000, 86_400));
    assertThat(largest.path("requests").asLong()).isEqualTo(1_000_000);
    assertThat(largest.path("seconds").asLong()).isEqualTo(86_400);
    assertThat(largest.path("consumed").asLong())
        .as("the second band is the most restrictive one here")
        .isEqualTo(50_000);

    JsonNode smallest =
        golden(
            "simulate-bounds-min",
            "simulate.bounds-min.user",
            "fluxgate_simulate_rule.bounds-min",
            arguments("checkout-api-per-user", null, 1, 1));
    assertThat(smallest.path("requests").asLong()).isEqualTo(1);
    assertThat(smallest.path("seconds").asLong()).isEqualTo(1);
    assertThat(smallest.path("allowed").asBoolean()).isTrue();
  }

  @Test
  void theRuleSetThatWasPassedIsRepeatedInTheResult() {
    JsonNode login =
        golden(
            "simulate-scoped",
            "simulate.scoped.user",
            "fluxgate_simulate_rule.scoped",
            arguments("shared-burst-guard", "login-api", 150, 60));
    assertThat(login.path("ruleSetId").asString()).isEqualTo("login-api");
    assertThat(login.path("allowed").asBoolean()).isFalse();

    JsonNode standalone =
        golden(
            "simulate-standalone",
            "simulate.created-without-set.user",
            "fluxgate_simulate_rule.created-without-set",
            arguments("standalone-rule", "default", 150, 60));
    assertThat(standalone.path("ruleSetId").asString()).isEqualTo("default");

    JsonNode checkout =
        golden(
            "simulate-valid-scoped",
            "menu-gate.1-overview-off.simulate.user",
            "fluxgate_simulate_rule.valid-scoped",
            BURST_SCOPED);
    assertThat(checkout.path("ruleSetId").asString()).isEqualTo("checkout-api");
  }

  @Test
  void aRuleSetIdOfFreeTextArrivesUnchangedAtTheAdminApi() {
    JsonNode payload =
        golden(
            "simulate-odd-set",
            "oddset.simulate.user",
            "fluxgate_simulate_rule.odd-set",
            arguments("odd-set-rule", RuleToolTesting.ODD_SET, 5, 60));

    assertThat(payload.path("ruleSetId").asString()).isEqualTo(RuleToolTesting.ODD_SET);
    assertThat(payload.has("idSanitized")).as("markup and punctuation are not removed").isFalse();
    Recorded sent = adminApi.requestsOf("simulate-odd-set").get(0);
    assertThat(sent.rawQuery()).isEqualTo("ruleSetId=" + RuleToolTesting.ODD_SET_ENCODED);
    assertThat(sent.parameters())
        .containsOnlyKeys("ruleSetId")
        .containsEntry("ruleSetId", RuleToolTesting.ODD_SET);
    assertThat(sent.body()).isEqualTo("{\"requests\":5,\"seconds\":60}");
  }

  @Test
  void aDisabledRuleAndAFixedWindowBandGetTheTokenBucketNumbers() {
    JsonNode disabled =
        golden(
            "simulate-disabled",
            "simulate.disabled-rule.user",
            "fluxgate_simulate_rule.disabled-rule",
            arguments("checkout-api-global", null, 6000, 60));
    assertThat(disabled.path("allowed").asBoolean())
        .as("the estimate does not look at whether the rule is enabled")
        .isTrue();
    assertThat(disabled.toString()).doesNotContain("enabled");

    JsonNode fixed =
        golden(
            "simulate-fixed-window",
            "simulate.fixed-window.user",
            "fluxgate_simulate_rule.fixed-window",
            arguments("checkout-api-global", null, 100, 60));
    JsonNode band = fixed.path("bands").path(0);
    assertThat(band.path("algorithm").asString()).isEqualTo("FIXED_WINDOW");
    assertThat(band.path("capacity").asLong()).isEqualTo(5000);
    assertThat(band.path("available").asLong())
        .as("twice the capacity of the window, which a fixed window would never allow")
        .isEqualTo(10_000);
  }

  @Test
  void aBandWithoutAPracticalLimitShowsNullInPlaceOfItsNumbers() {
    String subject = "simulate-overflow";
    String token = issuer.mint(subject);
    adminApi.subject(subject).fault(Fault.status(200, "application/json", OVERFLOW_ANSWER));

    Reply reply = call(token, arguments("huge-rule", null, 1_000_000, 86_400));

    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    Golden.assertMatches("fluxgate_simulate_rule.overflow", payload);
    assertShape(payload);
    assertTokenBucketNumbers(payload);
    assertThat(reply.text())
        .as("the capacity is a real number of the rule and is neither rounded nor left out")
        .contains("\"capacity\":4611686018427387904");
    assertThat(payload.path("bands").path(0).path("available").isNull()).isTrue();
    assertThat(payload.path("bands").path(0).path("remaining").isNull()).isTrue();
    assertThat(payload.path("remaining").asLong())
        .as("the other band is the most restrictive one")
        .isEqualTo(3_000_000);

    ObjectNode onlyHuge = (ObjectNode) McpTestClient.JSON.readTree(OVERFLOW_ANSWER);
    onlyHuge.withArray("bands").remove(1);
    onlyHuge.put("remaining", 9223372036853775807L);
    answer(subject, onlyHuge);
    JsonNode unlimited =
        ToolAssertions.assertSuccess(
            client, token, TOOL, call(token, arguments("huge-rule", null, 1_000_000, 86_400)));
    assertShape(unlimited);
    assertTokenBucketNumbers(unlimited);
    assertThat(unlimited.path("remaining").isNull())
        .as("the most restrictive band has no practical limit either")
        .isTrue();
    assertThat(unlimited.path("consumed").asLong()).isEqualTo(1_000_000);
    assertThat(unlimited.path("allowed").asBoolean()).isTrue();
  }

  @Test
  void theRuleIdExportCanBeSimulated() {
    String subject = "simulate-export";
    String token = issuer.mint(subject);
    answer(subject, RuleToolTesting.simulation("export", 150, 60));

    JsonNode payload =
        ToolAssertions.assertSuccess(
            client, token, TOOL, call(token, arguments("export", null, 150, 60)));

    assertThat(payload.path("ruleId").asString()).isEqualTo("export");
    assertThat(adminApi.requestsOf(subject).get(0).path()).isEqualTo("/api/rules/export/simulate");
  }

  @Test
  void anIdThatTwoRuleSetsShareIsAmbiguousUntilTheRuleSetIsNamed() {
    String subject = "simulate-ambiguous";
    adminApi.subject(subject).serve("simulate.ambiguous.user", "simulate.scoped.user");
    String token = issuer.mint(subject);

    Reply ambiguous = call(token, arguments("shared-burst-guard", null, 150, 60));
    assertError(ambiguous, "ambiguous_rule", UpstreamOutcomeChecks.AMBIGUOUS_RULE);
    ToolAssertions.assertNoLeak(ambiguous, "unassigned", "supply ruleSetId");

    Reply scoped = call(token, arguments("shared-burst-guard", "login-api", 150, 60));
    Golden.assertMatches(
        "fluxgate_simulate_rule.scoped", ToolAssertions.assertSuccess(client, token, TOOL, scoped));

    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).hasSize(2);
    RuleToolTesting.assertSentLikeCaptured(requests.get(0), "simulate.ambiguous.user");
    RuleToolTesting.assertSentLikeCaptured(requests.get(1), "simulate.scoped.user");
    RuleToolTesting.assertBearerIsTheExchangedToken(subject, token);
  }

  @Test
  void aMissingRuleIsNotFound() {
    String subject = "simulate-missing";
    adminApi.subject(subject).serve("simulate.rule-not-found.user");
    String token = issuer.mint(subject);

    Reply reply = call(token, arguments("no-such-rule", null, 150, 60));

    assertError(reply, "not_found", UpstreamOutcomeChecks.RULE_NOT_FOUND);
    ToolAssertions.assertNoLeak(reply, "no-such-rule", "/api/rules");
    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).hasSize(1);
    RuleToolTesting.assertSentLikeCaptured(requests.get(0), "simulate.rule-not-found.user");
  }

  @Test
  void theAdminApiGetsTheTwoNumbersAsAJsonBodyWithTheExchangedToken() {
    String subject = "simulate-wire";
    adminApi
        .subject(subject)
        .serve("simulate.valid.user", "menu-gate.1-overview-off.simulate.user");
    String token = issuer.mint(subject);

    assertThat(call(token, BURST).toolError()).isFalse();
    assertThat(call(token, BURST_SCOPED).toolError()).isFalse();
    assertThat(
            call(
                    token,
                    "{\"ruleId\":\"checkout-api-per-user\",\"ruleSetId\":null,\"requests\":150,"
                        + "\"seconds\":60}")
                .toolError())
        .as("a rule set id of JSON null counts as not given")
        .isFalse();
    assertThat(
            call(
                    token,
                    "{\"seconds\":60.0,\"requests\":150.0,\"ruleId\":\"checkout-api-per-user\"}")
                .toolError())
        .as("a whole number may be spelled with a fraction of zero")
        .isFalse();

    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).as("every call asks the Admin API again").hasSize(4);
    for (Recorded request : requests) {
      assertThat(request.method()).isEqualTo("POST");
      assertThat(request.path()).isEqualTo(PATH);
      assertThat(request.body())
          .as("the body holds the two numbers as whole numbers and nothing else")
          .isEqualTo(BURST_BODY);
      assertThat(request.contentType()).isEqualTo("application/json");
      assertThat(request.accept()).isEqualTo("application/json");
      assertThat(request.parameters()).doesNotContainKeys("unassigned", "requests", "seconds");
    }
    assertThat(requests.get(0).rawQuery()).isNull();
    assertThat(requests.get(1).rawQuery()).isEqualTo("ruleSetId=checkout-api");
    assertThat(requests.get(1).parameters())
        .containsOnlyKeys("ruleSetId")
        .containsEntry("ruleSetId", "checkout-api");
    assertThat(requests.get(2).rawQuery()).isNull();
    assertThat(requests.get(3).rawQuery()).isNull();
    RuleToolTesting.assertBearerIsTheExchangedToken(subject, token);
  }

  @Test
  void theListShowsTheToolWithItsStrictSchemaTitleAndAnnotations() {
    String token = issuer.mint("simulate-listing");
    JsonNode definition = ToolAssertions.definition(client, token, TOOL);

    assertThat(definition.path("title").asString())
        .isEqualTo("Simulate a burst against a stored rule");
    assertThat(definition.path("description").asString())
        .contains(
            "would pass one stored rule of FluxGate Studio",
            "It sends no traffic, changes nothing and reads no live counter",
            "The estimate is a token bucket that starts full",
            "for every band whatever its algorithm",
            "For sliding window and fixed window bands it can be too high by one capacity, so"
                + " allowed can be true although the limit rejects",
            "For a band with a calendar quota, shown by fluxgate_get_rule as quotaPeriod, the"
                + " estimate is wrong",
            "It ignores whether the rule is enabled",
            "available and remaining are null for a band without a practical limit",
            "ambiguous_rule",
            "A gateway can enforce the published policy instead of the stored rule",
            "Labels are text that operators wrote");
    String expected =
        "{\"type\":\"object\",\"properties\":{"
            + "\"ruleId\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128,"
            + "\"pattern\":\"^[A-Za-z0-9_-]{1,128}$\","
            + "\"description\":\"Id of the rule, 1 to 128 letters, digits, underscores or"
            + " hyphens. A rule id is unique only inside a rule set.\"},"
            + "\"ruleSetId\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128,"
            + "\"description\":\"Id of the rule set that holds the rule, 1 to 128 characters."
            + " Pass it when several rule sets have a rule with this id.\"},"
            + "\"requests\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":1000000,"
            + "\"description\":\"Size of the burst in requests, from 1 to 1000000.\"},"
            + "\"seconds\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":86400,"
            + "\"description\":\"Time in seconds over which the burst is spread, from 1 to"
            + " 86400.\"}},"
            + "\"required\":[\"ruleId\",\"requests\",\"seconds\"],"
            + "\"additionalProperties\":false}";
    assertThat(definition.path("inputSchema")).isEqualTo(McpTestClient.JSON.readTree(expected));
    assertThat(definition.path("inputSchema").path("properties").propertyNames())
        .containsExactly("ruleId", "ruleSetId", "requests", "seconds");
    assertThat(definition.path("annotations"))
        .isEqualTo(McpTestClient.JSON.readTree("{\"readOnlyHint\":true,\"openWorldHint\":false}"));

    JsonNode output = definition.path("outputSchema");
    assertThat(output.path("type").asString()).isEqualTo("object");
    assertThat(output.has("additionalProperties")).isFalse();
    JsonNode properties = output.path("properties");
    assertThat(properties.propertyNames())
        .containsExactly(
            "ruleId",
            "ruleSetId",
            "idSanitized",
            "requests",
            "seconds",
            "allowed",
            "consumed",
            "remaining",
            "bands",
            "estimate",
            "meta");
    assertThat(RuleToolTesting.texts(output.path("required")))
        .containsExactly(
            "ruleId",
            "ruleSetId",
            "requests",
            "seconds",
            "allowed",
            "consumed",
            "remaining",
            "bands",
            "estimate",
            "meta");
    assertThat(properties.path("ruleId").path("type").asString()).isEqualTo("string");
    assertThat(RuleToolTesting.texts(properties.path("ruleSetId").path("type")))
        .containsExactly("string", "null");
    for (String number : List.of("requests", "seconds", "consumed")) {
      assertThat(properties.path(number).path("type").asString()).as(number).isEqualTo("integer");
    }
    assertMayHaveNoLimit(properties.path("remaining"));
    for (String flag : List.of("idSanitized", "allowed")) {
      assertThat(properties.path(flag).path("type").asString()).as(flag).isEqualTo("boolean");
    }
    assertThat(properties.path("idSanitized").path("description").asString())
        .as("the rule set id is the one that was passed, so only the rule id can change")
        .contains("removed from ruleId or when it was cut", "cannot be used as an input");
    assertThat(properties.path("estimate").path("type").asString()).isEqualTo("string");
    assertThat(RuleToolTesting.texts(properties.path("estimate").path("enum")))
        .as("the one fixed word")
        .containsExactly(ESTIMATE);
    assertThat(RuleToolTesting.texts(properties.path("meta").path("required")))
        .containsExactly("source", "fetchedAt", "truncated");

    JsonNode band = properties.path("bands").path("items");
    assertThat(band.path("type").asString()).isEqualTo("object");
    assertThat(band.has("additionalProperties")).isFalse();
    List<String> members =
        List.of(
            "label",
            "windowSeconds",
            "capacity",
            "algorithm",
            "available",
            "consumed",
            "remaining",
            "exceeded");
    assertThat(band.path("properties").propertyNames()).containsExactlyElementsOf(members);
    assertThat(RuleToolTesting.texts(band.path("required"))).containsExactlyElementsOf(members);
    assertThat(RuleToolTesting.texts(band.path("properties").path("label").path("type")))
        .containsExactly("string", "null");
    assertThat(band.path("properties").path("algorithm").path("type").asString())
        .isEqualTo("string");
    assertThat(band.path("properties").path("algorithm").has("enum"))
        .as("the algorithm has a closed set")
        .isFalse();
    for (String number : List.of("windowSeconds", "capacity", "consumed")) {
      assertThat(band.path("properties").path(number).path("type").asString())
          .as(number)
          .isEqualTo("integer");
    }
    assertMayHaveNoLimit(band.path("properties").path("available"));
    assertMayHaveNoLimit(band.path("properties").path("remaining"));
    assertThat(band.path("properties").path("exceeded").path("type").asString())
        .isEqualTo("boolean");
  }

  private static void assertMayHaveNoLimit(JsonNode member) {
    assertThat(RuleToolTesting.texts(member.path("type"))).containsExactly("integer", "null");
    assertThat(member.path("description").asString()).endsWith("Null means no practical limit.");
  }

  @Test
  void everyRuleForAnArgumentIsCheckedBeforeTheAdminApiIsAsked() {
    String subject = "simulate-arguments";
    adminApi.subject(subject).serve("simulate.valid.user");
    String token = issuer.mint(subject);
    String idRule = RuleToolTesting.RULE_ID_RULE;
    String rest = ",\"requests\":150,\"seconds\":60}";
    List<Violation> violations = new ArrayList<>();
    violations.add(new Violation("{}", "ruleId", "ruleId is required."));
    violations.add(
        new Violation("{\"requests\":150,\"seconds\":60}", "ruleId", "ruleId is required."));
    violations.add(new Violation("{\"ruleId\":null" + rest, "ruleId", "ruleId is required."));
    violations.add(new Violation("{\"ruleId\":5" + rest, "ruleId", "ruleId must be a string."));
    violations.add(new Violation("{\"ruleId\":\"\"" + rest, "ruleId", "ruleId must not be empty."));
    violations.add(
        new Violation(
            "{\"ruleId\":\"" + "r".repeat(129) + "\"" + rest,
            "ruleId",
            "ruleId must be at most 128 characters long."));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\\tb\"" + rest,
            "ruleId",
            "ruleId must not contain control or invisible characters."));
    for (String id : List.of("a b", "a/b", "a;b", "100%", "../me", "..", "a.b", "\ud55c\uae00")) {
      violations.add(new Violation("{\"ruleId\":\"" + id + "\"" + rest, "ruleId", idRule));
    }
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"ruleSetId\":\"\"" + rest,
            "ruleSetId",
            "ruleSetId must not be empty."));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"ruleSetId\":\"" + "s".repeat(129) + "\"" + rest,
            "ruleSetId",
            RuleToolTesting.RULE_SET_ID_TOO_LONG));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"ruleSetId\":\" team a\"" + rest,
            "ruleSetId",
            "ruleSetId must not start or end with white space."));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"ruleSetId\":\"team\\u200ba\"" + rest,
            "ruleSetId",
            "ruleSetId must not contain control or invisible characters."));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"ruleSetId\":true" + rest,
            "ruleSetId",
            "ruleSetId must be a string."));
    violations.add(
        new Violation("{\"ruleId\":\"a\",\"seconds\":60}", "requests", "requests is required."));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"requests\":null,\"seconds\":60}",
            "requests",
            "requests is required."));
    violations.add(new Violation("{\"ruleId\":\"a\"}", "requests", "requests is required."));
    for (String value :
        List.of(
            "0",
            "-1",
            "-5",
            "1000001",
            "2147483648",
            "99999999999999999999",
            "1.5",
            "0.999",
            "1e7",
            "\"150\"",
            "\"many\"",
            "true",
            "[150]",
            "{\"value\":150}")) {
      violations.add(
          new Violation(
              "{\"ruleId\":\"a\",\"requests\":" + value + ",\"seconds\":60}",
              "requests",
              REQUESTS_RULE));
    }
    violations.add(
        new Violation("{\"ruleId\":\"a\",\"requests\":150}", "seconds", "seconds is required."));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"requests\":150,\"seconds\":null}",
            "seconds",
            "seconds is required."));
    for (String value :
        List.of("0", "-1", "86401", "4294967296", "0.5", "60.5", "\"60\"", "false", "[60]")) {
      violations.add(
          new Violation(
              "{\"ruleId\":\"a\",\"requests\":150,\"seconds\":" + value + "}",
              "seconds",
              SECONDS_RULE));
    }
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"requests\":0,\"seconds\":0}", "requests", REQUESTS_RULE));
    violations.add(new Violation("{\"ruleId\":\"a\",\"note\":\"x\"" + rest, "note", ACCEPTED));
    violations.add(new Violation("{\"note\":\"x\"}", "note", ACCEPTED));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"includeAttributes\":true" + rest, "includeAttributes", ACCEPTED));
    violations.add(
        new Violation("{\"ruleId\":\"a\",\"unassigned\":true" + rest, "unassigned", ACCEPTED));
    violations.add(new Violation("{\"id\":\"a\"" + rest, "id", ACCEPTED));

    RuleToolTesting.assertViolations(client, token, TOOL, violations);

    assertThat(adminApi.requestsOf(subject)).as("no violation reaches the Admin API").isEmpty();
  }

  @Test
  void bodiesThatTheAdminApiAnswersBadlyAreRefusedByThisServer() {
    String subject = "simulate-captured-input";
    String token = issuer.mint(subject);
    Map<String, Violation> captures = new LinkedHashMap<>();
    captures.put("simulate.requests-0.user", new Violation(null, "requests", REQUESTS_RULE));
    captures.put("simulate.requests-over.user", new Violation(null, "requests", REQUESTS_RULE));
    captures.put("simulate.seconds-0.user", new Violation(null, "seconds", SECONDS_RULE));
    captures.put("simulate.seconds-over.user", new Violation(null, "seconds", SECONDS_RULE));
    captures.put("simulate.negative.user", new Violation(null, "requests", REQUESTS_RULE));
    captures.put("simulate.both-invalid.user", new Violation(null, "requests", REQUESTS_RULE));
    captures.put(
        "simulate.empty-object.user", new Violation(null, "requests", "requests is required."));
    captures.put(
        "simulate.null-fields.user", new Violation(null, "requests", "requests is required."));
    captures.put("simulate.wrong-type.user", new Violation(null, "requests", REQUESTS_RULE));
    captures.put("simulate.too-big-for-long.user", new Violation(null, "requests", REQUESTS_RULE));
    captures.put("simulate.fraction.user", new Violation(null, "requests", REQUESTS_RULE));
    captures.put("simulate.numeric-string.user", new Violation(null, "requests", REQUESTS_RULE));
    captures.put("simulate.extra-field.user", new Violation(null, "note", ACCEPTED));
    List<Integer> answersOfTheAdminApi = new ArrayList<>();

    captures.forEach(
        (fixture, expected) -> {
          Fixtures.Fixture captured = Fixtures.load(fixture);
          assertThat(captured.method()).isEqualTo("POST");
          assertThat(captured.path()).isEqualTo(PATH);
          assertThat(captured.query()).isNull();
          answersOfTheAdminApi.add(captured.status());
          adminApi.subject(subject).serve(fixture);
          String body = RuleToolTesting.requestBodyOf(fixture);
          assertThat(body)
              .as("the body that the capture %s was taken for", fixture)
              .startsWith("{");
          String members = body.substring(1, body.length() - 1);
          String sent =
              "{\"ruleId\":\"checkout-api-per-user\""
                  + (members.isEmpty() ? "" : "," + members)
                  + "}";

          Reply reply = call(token, sent);

          JsonNode error = ToolAssertions.assertToolError(reply, "invalid_argument");
          assertThat(error.path("argument").asString()).as(fixture).isEqualTo(expected.argument());
          assertThat(error.path("message").asString()).as(fixture).isEqualTo(expected.message());
          ToolAssertions.assertNoLeak(reply);
        });

    assertThat(answersOfTheAdminApi)
        .as(
            "the Admin API itself rejects eight of these bodies, fails on two and accepts three,"
                + " one of them after cutting the fraction off")
        .containsExactly(400, 400, 400, 400, 400, 400, 400, 400, 500, 500, 200, 200, 200);
    assertThat(Fixtures.load("simulate.fraction.user").json().path("requests").asLong())
        .as("what the Admin API made of one and a half requests")
        .isEqualTo(1);
    assertThat(adminApi.requestsOf(subject)).isEmpty();
  }

  @Test
  void everyOutcomeOfTheAdminApiBecomesTheToolErrorOfTheMapping() {
    UpstreamOutcomeChecks.assertEveryOutcome(
        "simulate-outcomes", token -> call(token, BURST), AdminEndpoint.SIMULATE);
  }

  @Test
  void theCapturedRefusalsAndOutagesOfThisEndpointBecomeTheirToolErrors() {
    String subject = "simulate-captured-errors";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);

    script.serve("menu-gate.2-rules-off.simulate.user");
    assertError(call(token, BURST_SCOPED), "access_denied", UpstreamOutcomeChecks.MENU_OFF);
    script.serve("menu-gate.3-both-off.simulate.user");
    assertError(call(token, BURST_SCOPED), "access_denied", UpstreamOutcomeChecks.MENU_OFF);
    script.serve("outage.mongo-stopped.simulate.user");
    assertError(
        call(token, BURST_SCOPED),
        "backend_unavailable",
        UpstreamOutcomeChecks.STORAGE_UNAVAILABLE);
    script.serve("outage.keycloak-stopped.simulate.user");
    Reply refused = call(token, BURST_SCOPED);
    assertError(refused, "backend_error", UpstreamOutcomeChecks.MISCONFIGURED);
    assertThat(refused.status()).as("never a 401 of this endpoint").isEqualTo(200);

    script.serve("menu-gate.1-overview-off.simulate.user");
    Reply open = call(token, BURST_SCOPED);
    Golden.assertMatches(
        "fluxgate_simulate_rule.valid-scoped",
        ToolAssertions.assertSuccess(client, token, TOOL, open));

    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).hasSize(5);
    RuleToolTesting.assertSentLikeCaptured(requests.get(0), "menu-gate.2-rules-off.simulate.user");
    RuleToolTesting.assertSentLikeCaptured(requests.get(1), "menu-gate.3-both-off.simulate.user");
    RuleToolTesting.assertSentLikeCaptured(
        requests.get(4), "menu-gate.1-overview-off.simulate.user");
    for (Recorded request : requests) {
      assertThat(request.method()).isEqualTo("POST");
      assertThat(request.path()).isEqualTo(PATH);
      assertThat(request.rawQuery()).isEqualTo("ruleSetId=checkout-api");
      assertThat(request.body()).isEqualTo(BURST_BODY);
    }
    RuleToolTesting.assertBearerIsTheExchangedToken(subject, token);
  }

  @Test
  void aRejectionOfTheAdminApiIsPassedOnWithItsCleanedMessageOnly() {
    String subject = "simulate-rejected";
    String token = issuer.mint(subject);
    adminApi.subject(subject).serve("simulate.both-invalid.user");

    Reply reply = call(token, BURST);

    JsonNode error =
        assertError(
            reply, "invalid_argument", UpstreamOutcomeChecks.REJECTED_PREFIX + "Validation failed");
    assertThat(error.has("argument")).as("the Admin API names no argument of this tool").isFalse();
    ToolAssertions.assertNoLeak(reply, "details", "must be at least 1", "/api/rules");
    assertThat(adminApi.requestsOf(subject)).hasSize(1);
  }

  @Test
  void anAnswerWithMissingOrMistypedFieldsIsAFailureOfTheAdminApi() {
    String subject = "simulate-unusable";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);

    answer(subject, RuleToolTesting.simulation("made-up-rule", 150, 60));
    JsonNode usable = ToolAssertions.assertSuccess(client, token, TOOL, call(token, MADE_UP));
    assertThat(usable.path("ruleId").asString()).isEqualTo("made-up-rule");
    assertThat(usable.path("remaining").asLong()).isEqualTo(850);

    for (String body :
        List.of(
            "null",
            "5",
            "true",
            "\"made-up-rule\"",
            "[]",
            "{}",
            "[" + RuleToolTesting.simulation("made-up-rule", 150, 60) + "]")) {
      script.fault(Fault.status(200, "application/json", body));
      Reply reply = call(token, MADE_UP);
      assertThat(reply.toolErrorCode()).as("answer %s", body).isEqualTo("backend_error");
      assertError(reply, "backend_error", FAILED);
      ToolAssertions.assertNoLeak(reply, "made-up-rule", "per-minute");
    }

    simulationBreaks()
        .forEach(
            (name, change) -> {
              ObjectNode broken = RuleToolTesting.simulation("made-up-rule", 150, 60);
              change.accept(broken);
              answer(subject, broken);
              Reply reply = call(token, MADE_UP);
              assertThat(reply.toolErrorCode()).as(name).isEqualTo("backend_error");
              assertError(reply, "backend_error", FAILED);
              ToolAssertions.assertNoLeak(reply, "made-up-rule", "per-minute");
            });
  }

  private static ObjectNode firstBand(ObjectNode simulation) {
    return (ObjectNode) simulation.path("bands").path(0);
  }

  /**
   * Ways in which an estimate can miss a field or carry one of another type. Each entry changes an
   * answer that was fine before, and the tool must then report a failure of the Admin API.
   */
  private static Map<String, Consumer<ObjectNode>> simulationBreaks() {
    BigInteger beyond = new BigInteger("9223372036854775808");
    Map<String, Consumer<ObjectNode>> breaks = new LinkedHashMap<>();
    breaks.put("no rule id", answer -> answer.remove("ruleId"));
    breaks.put("rule id is a number", answer -> answer.put("ruleId", 5));
    breaks.put("rule id is null", answer -> answer.putNull("ruleId"));
    breaks.put("no requests", answer -> answer.remove("requests"));
    breaks.put("requests is a text", answer -> answer.put("requests", "150"));
    breaks.put("requests has a fraction", answer -> answer.put("requests", 1.5));
    breaks.put("requests is null", answer -> answer.putNull("requests"));
    breaks.put("requests beyond 64 bits", answer -> answer.put("requests", beyond));
    breaks.put("no seconds", answer -> answer.remove("seconds"));
    breaks.put("seconds is a text", answer -> answer.put("seconds", "60"));
    breaks.put("no allowed", answer -> answer.remove("allowed"));
    breaks.put("allowed is a text", answer -> answer.put("allowed", "true"));
    breaks.put("allowed is a number", answer -> answer.put("allowed", 1));
    breaks.put("allowed is null", answer -> answer.putNull("allowed"));
    breaks.put("no consumed", answer -> answer.remove("consumed"));
    breaks.put("consumed is a text", answer -> answer.put("consumed", "150"));
    breaks.put("no remaining", answer -> answer.remove("remaining"));
    breaks.put("remaining is a flag", answer -> answer.put("remaining", true));
    breaks.put("remaining beyond 64 bits", answer -> answer.put("remaining", beyond));
    breaks.put("no bands", answer -> answer.remove("bands"));
    breaks.put("bands is null", answer -> answer.putNull("bands"));
    breaks.put("bands is an object", answer -> answer.putObject("bands"));
    breaks.put("a band is a text", answer -> answer.putArray("bands").add("per-minute"));
    breaks.put("a band is null", answer -> answer.putArray("bands").addNull());
    breaks.put("a band is a list", answer -> answer.putArray("bands").addArray());
    breaks.put("label is a number", answer -> firstBand(answer).put("label", 5));
    breaks.put("label is a list", answer -> firstBand(answer).putArray("label"));
    breaks.put("no window", answer -> firstBand(answer).remove("windowSeconds"));
    breaks.put("window is a text", answer -> firstBand(answer).put("windowSeconds", "60"));
    breaks.put("no capacity", answer -> firstBand(answer).remove("capacity"));
    breaks.put("capacity has a fraction", answer -> firstBand(answer).put("capacity", 500.5));
    breaks.put("no algorithm", answer -> firstBand(answer).remove("algorithm"));
    breaks.put("algorithm is null", answer -> firstBand(answer).putNull("algorithm"));
    breaks.put("algorithm is a number", answer -> firstBand(answer).put("algorithm", 3));
    breaks.put("no available", answer -> firstBand(answer).remove("available"));
    breaks.put("available is a text", answer -> firstBand(answer).put("available", "1000"));
    breaks.put("available is null", answer -> firstBand(answer).putNull("available"));
    breaks.put("available beyond 64 bits", answer -> firstBand(answer).put("available", beyond));
    breaks.put("no consumed of a band", answer -> firstBand(answer).remove("consumed"));
    breaks.put("consumed of a band is null", answer -> firstBand(answer).putNull("consumed"));
    breaks.put("no remaining of a band", answer -> firstBand(answer).remove("remaining"));
    breaks.put(
        "remaining of a band is a text", answer -> firstBand(answer).put("remaining", "850"));
    breaks.put("no exceeded", answer -> firstBand(answer).remove("exceeded"));
    breaks.put("exceeded is a text", answer -> firstBand(answer).put("exceeded", "false"));
    breaks.put("exceeded is null", answer -> firstBand(answer).putNull("exceeded"));
    return breaks;
  }

  @Test
  void whatTheAdminApiMayLeaveOutOrAddIsHandled() {
    String subject = "simulate-optional";
    String token = issuer.mint(subject);

    ObjectNode noLabels = RuleToolTesting.simulation("made-up-rule", 150, 60);
    firstBand(noLabels).putNull("label");
    ObjectNode second = RuleToolTesting.simulatedBand("per-hour", 2000, 150);
    second.remove("label");
    noLabels.withArray("bands").add(second);
    answer(subject, noLabels);
    JsonNode shown = ToolAssertions.assertSuccess(client, token, TOOL, call(token, MADE_UP));
    for (JsonNode band : shown.path("bands")) {
      assertThat(band.has("label")).as("the member is there").isTrue();
      assertThat(band.path("label").isNull()).isTrue();
    }

    ObjectNode later = RuleToolTesting.simulation("made-up-rule", 150, 60);
    firstBand(later).put("algorithm", "LEAKY_BUCKET");
    firstBand(later).put("quotaPeriod", "DAILY");
    firstBand(later).put("note", "made-up-band-note");
    later.put("ruleSetId", "made-up-other-set");
    later.put("enabled", false);
    later.put("version", 9);
    later.putObject("rule").put("name", "made-up-name");
    answer(subject, later);
    Reply reply = call(token, MADE_UP);
    JsonNode passed = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    assertShape(passed);
    assertThat(passed.path("bands").path(0).path("algorithm").asString())
        .as("a word that the Admin API did not have when this tool was written is passed on")
        .isEqualTo("LEAKY_BUCKET");
    assertThat(passed.path("ruleSetId").isNull())
        .as("the rule set id of a result is the one that was passed and nothing else")
        .isTrue();
    assertThat(reply.text())
        .as("members that the tool does not name are never passed on")
        .doesNotContain("quotaPeriod", "note", "enabled", "version", "\"rule\"", "name");
    assertThat(reply.body())
        .doesNotContain("made-up-band-note", "made-up-other-set", "made-up-name");

    ObjectNode noBands = RuleToolTesting.simulation("made-up-rule", 150, 60);
    noBands.putArray("bands");
    answer(subject, noBands);
    JsonNode empty = ToolAssertions.assertSuccess(client, token, TOOL, call(token, MADE_UP));
    assertThat(empty.path("bands").isArray()).isTrue();
    assertThat(empty.path("bands")).isEmpty();
    assertThat(empty.path("estimate").asString()).isEqualTo(ESTIMATE);
  }

  @Test
  void theTextOfAnAnswerIsCleanedAndAChangedIdentifierIsMarked() {
    String subject = "simulate-odd-text";
    String token = issuer.mint(subject);
    ObjectNode odd = RuleToolTesting.simulation("made\u202eup", 150, 60);
    firstBand(odd).put("label", "per\u0000minute\n" + "l".repeat(100));
    firstBand(odd).put("algorithm", "TOKEN\tBUCKET");
    ObjectNode second = RuleToolTesting.simulatedBand("  padded\u2028label  ", 2000, 150);
    second.put("algorithm", "a".repeat(65));
    odd.withArray("bands").add(second);
    answer(subject, odd);

    Reply reply = call(token, MADE_UP);

    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    RuleToolTesting.assertClean(reply.structured());
    assertThat(payload.propertyNames())
        .containsExactlyInAnyOrder(
            "ruleId",
            "ruleSetId",
            "idSanitized",
            "requests",
            "seconds",
            "allowed",
            "consumed",
            "remaining",
            "bands",
            "estimate",
            "meta");
    assertThat(payload.path("ruleId").asString()).isEqualTo("made up");
    assertThat(payload.path("idSanitized").asBoolean()).isTrue();
    assertThat(payload.path("ruleSetId").isNull()).isTrue();
    JsonNode first = payload.path("bands").path(0);
    assertThat(first.path("label").asString()).isEqualTo("per minute " + "l".repeat(89) + "\u2026");
    assertThat(first.path("algorithm").asString()).isEqualTo("TOKEN BUCKET");
    JsonNode other = payload.path("bands").path(1);
    assertThat(other.path("label").asString()).isEqualTo("padded label");
    assertThat(other.path("algorithm").asString()).isEqualTo("a".repeat(64) + "\u2026");
  }

  @Test
  void anEstimateAboveTheResultLimitIsAnErrorBecauseItHasNoListToCut() {
    String subject = "simulate-too-large";
    String token = issuer.mint(subject);
    ObjectNode large = RuleToolTesting.simulation("made-up-rule", 150, 60);
    for (int i = 0; i < 200; i++) {
      large.withArray("bands").add(RuleToolTesting.simulatedBand("l".repeat(100), 1000 + i, 150));
    }
    String body = large.toString();
    assertThat(body.getBytes(StandardCharsets.UTF_8).length)
        .as("the answer itself is below the limit for answers of the Admin API")
        .isLessThan(TestEnvironment.UPSTREAM_MAX_RESPONSE_BYTES);
    adminApi.subject(subject).fault(Fault.status(200, "application/json", body));

    Reply reply = call(token, MADE_UP);

    assertError(reply, "backend_error", RuleToolTesting.TOO_LARGE);
    assertThat(reply.body().length()).as("nothing of the large answer is sent").isLessThan(2_000);

    answer(subject, RuleToolTesting.simulation("made-up-rule", 150, 60));
    ToolAssertions.assertSuccess(client, token, TOOL, call(token, MADE_UP));
  }

  @Test
  void noAnswerInTimeAndABrokenConnectionCountAsUnavailable() {
    String subject = "simulate-no-answer";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject).serve("simulate.valid.user");

    script.fault(Fault.reset());
    assertError(call(token, BURST), "backend_unavailable", UpstreamOutcomeChecks.NO_ANSWER);
    script.fault(Fault.delay(Duration.ofMillis(TestEnvironment.UPSTREAM_TIMEOUT_MILLIS + 1_500L)));
    assertError(call(token, BURST), "backend_unavailable", UpstreamOutcomeChecks.NO_ANSWER);

    script.fault(null);
    Golden.assertMatches(
        "fluxgate_simulate_rule.valid",
        ToolAssertions.assertSuccess(client, token, TOOL, call(token, BURST)));
  }

  @Test
  void aFailedExchangeIsAnsweredWithoutAnyCallToTheAdminApi() {
    String down = "simulate-exchange-down";
    issuer.script(down, Script.of(Mode.CONNECTION_RESET));
    assertError(
        call(issuer.mint(down), BURST), "backend_unavailable", RuleToolTesting.SIGN_IN_DOWN);

    String admin = "simulate-exchange-admin";
    issuer.script(admin, Script.user().withRoles("user", "admin"));
    assertError(
        call(issuer.mint(admin), BURST), "backend_error", UpstreamOutcomeChecks.MISCONFIGURED);

    assertThat(adminApi.requestsOf(down)).isEmpty();
    assertThat(adminApi.requestsOf(admin)).isEmpty();
  }
}
