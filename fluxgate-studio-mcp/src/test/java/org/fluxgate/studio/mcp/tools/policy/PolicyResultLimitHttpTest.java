package org.fluxgate.studio.mcp.tools.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.support.Fixtures;
import org.fluxgate.studio.mcp.support.Golden;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubAdminApi.Fault;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.support.UpstreamOutcomeChecks;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The two policy tools in an application whose results may hold 600 bytes at most. With such a
 * small limit the captured answers themselves are too large, so the cut is shown on real data. The
 * rules of a published policy and the revisions of a history are dropped from the end, the numbers
 * that describe the whole answer stay as they were, and a result that fits is left alone.
 */
@StudioMcpHttpTest
@TestPropertySource(properties = "fluxgate.studio.mcp.limits.max-result-bytes=600")
@ExtendWith(OutputCaptureExtension.class)
class PolicyResultLimitHttpTest {

  private static final int LIMIT = 600;
  private static final String POLICY = "fluxgate_get_published_policy.";
  private static final String HISTORY = "fluxgate_list_policy_history.";
  private static final String CHECKOUT = "checkout-api";
  private static final String TOO_LARGE = "The result is larger than the configured limit.";

  private static final List<String> SENSITIVE =
      PolicyToolChecks.sensitiveValues(
          "active.published.user",
          "active.published-once.user",
          "history.limit-5.user",
          "history.limit-1.user",
          "history.limit-2.user",
          "history.published-once.user");

  @LocalServerPort private int port;

  @Autowired private StudioMcpProperties properties;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
    assertThat(properties.limits().maxResultBytes())
        .as("the application of these tests has the small limit")
        .isEqualTo(LIMIT);
  }

  private Reply policy(String token, String ruleSetId, boolean includeRules) {
    return client.callTool(
        token,
        ToolNames.GET_PUBLISHED_POLICY,
        Map.of("ruleSetId", ruleSetId, "includeRules", includeRules));
  }

  private Reply history(String token, String ruleSetId, int limit) {
    return client.callTool(
        token, ToolNames.LIST_POLICY_HISTORY, Map.of("ruleSetId", ruleSetId, "limit", limit));
  }

  private JsonNode success(String token, String tool, Reply reply) {
    JsonNode payload = ToolAssertions.assertSuccess(client, token, tool, reply);
    assertThat(reply.text().getBytes(StandardCharsets.UTF_8).length)
        .as("the JSON text of the result is inside the limit")
        .isLessThanOrEqualTo(LIMIT);
    PolicyToolChecks.assertPrivate(reply, SENSITIVE);
    return payload;
  }

  @Test
  void thePublishedRulesAreCutFromTheEndUntilTheResultFits() {
    String subject = "policy-size-rules";
    adminApi.subject(subject).serve("active.published.user");
    String token = issuer.mint(subject);

    Reply reply = policy(token, CHECKOUT, true);

    JsonNode payload = success(token, ToolNames.GET_PUBLISHED_POLICY, reply);
    ObjectNode whole = PolicyToolChecks.goldenAt(POLICY + "published-with-rules", payload);
    assertThat(payload).isEqualTo(PolicyToolChecks.cutToFit(whole, "rules", LIMIT));
    assertThat(payload.path("rules")).as("one of the four rules fits").hasSize(1);
    assertThat(payload.path("rules").path(0))
        .as("the rule that is left is the first one, whole")
        .isEqualTo(whole.path("rules").path(0));
    assertThat(payload.path("ruleCount").asInt())
        .as("the number of rules of the policy does not follow the cut")
        .isEqualTo(4);
    assertThat(payload.path("meta").path("truncated").asBoolean()).isTrue();
    assertThat(payload.path("revision")).isEqualTo(whole.path("revision"));
    assertThat(payload.path("countersReset").asBoolean()).isTrue();
  }

  @Test
  void aResultWithoutRoomForOneRuleKeepsAnEmptyListAndStillCountsTheRules() {
    String subject = "policy-size-no-rule";
    adminApi.subject(subject).serve("active.published-once.user");
    String token = issuer.mint(subject);

    Reply reply = policy(token, "login-api", true);

    JsonNode payload = success(token, ToolNames.GET_PUBLISHED_POLICY, reply);
    ObjectNode whole = PolicyToolChecks.goldenAt(POLICY + "published-once-with-rules", payload);
    assertThat(payload).isEqualTo(PolicyToolChecks.cutToFit(whole, "rules", LIMIT));
    assertThat(payload.path("rules").isArray()).isTrue();
    assertThat(payload.path("rules")).as("not even the first rule fits").isEmpty();
    assertThat(payload.path("ruleCount").asInt()).isEqualTo(2);
    assertThat(payload.path("meta").path("truncated").asBoolean()).isTrue();
  }

  @Test
  void theRevisionsAreCutFromTheEndAndCompleteStillDescribesTheWholeList() {
    String subject = "policy-size-revisions";
    adminApi.subject(subject).serve("history.limit-5.user");
    String token = issuer.mint(subject);

    Reply reply = history(token, CHECKOUT, 5);

    JsonNode payload = success(token, ToolNames.LIST_POLICY_HISTORY, reply);
    ObjectNode whole = PolicyToolChecks.goldenAt(HISTORY + "default", payload);
    assertThat(payload).isEqualTo(PolicyToolChecks.cutToFit(whole, "revisions", LIMIT));
    JsonNode kept = payload.path("revisions");
    assertThat(kept).as("three of the four revisions fit").hasSize(3);
    assertThat(kept.path(0).path("revision").asInt()).isEqualTo(4);
    assertThat(kept.path(2).path("revision").asInt())
        .as("the first publication was cut off")
        .isEqualTo(2);
    assertThat(payload.path("complete").asBoolean())
        .as("the Admin API returned the list down to revision 1, the cut came after that")
        .isTrue();
    assertThat(payload.path("meta").path("truncated").asBoolean()).isTrue();
  }

  @Test
  void aResultInsideTheLimitIsNotCut() {
    String subject = "policy-size-fits";
    adminApi
        .subject(subject)
        .serve(
            "active.published.user",
            "active.published-once.user",
            "history.limit-1.user",
            "history.limit-2.user")
        .serveFor("GET", "/api/rule-sets/login-api/history?limit=5", "history.published-once.user");
    String token = issuer.mint(subject);

    Golden.assertMatches(
        POLICY + "published",
        success(token, ToolNames.GET_PUBLISHED_POLICY, policy(token, CHECKOUT, false)));
    Golden.assertMatches(
        POLICY + "published-once",
        success(token, ToolNames.GET_PUBLISHED_POLICY, policy(token, "login-api", false)));
    Golden.assertMatches(
        HISTORY + "limit-1",
        success(token, ToolNames.LIST_POLICY_HISTORY, history(token, CHECKOUT, 1)));
    Golden.assertMatches(
        HISTORY + "limit-2",
        success(token, ToolNames.LIST_POLICY_HISTORY, history(token, CHECKOUT, 2)));
    Golden.assertMatches(
        HISTORY + "published-once",
        success(token, ToolNames.LIST_POLICY_HISTORY, history(token, "login-api", 5)));
  }

  @Test
  void aResultThatIsTooLargeWithoutAnyRuleIsAnErrorAndNotAnAnswerAboveTheLimit(
      CapturedOutput output) {
    String subject = "policy-size-no-room";
    String token = issuer.mint(subject);
    ObjectNode body = (ObjectNode) Fixtures.load("active.published.user").json();
    // An id of 128 letters that take three bytes each. Nothing can be dropped to make it fit.
    body.put("ruleSetId", "\uac00".repeat(128));
    adminApi.subject(subject).fault(Fault.status(200, "application/json", body.toString()));

    for (boolean includeRules : List.of(false, true)) {
      Reply reply = policy(token, CHECKOUT, includeRules);
      UpstreamOutcomeChecks.assertError(reply, "backend_error", TOO_LARGE);
      PolicyToolChecks.assertPrivate(reply, SENSITIVE);
      assertThat(reply.body()).doesNotContain("\uac00");
    }
    assertThat(output.getAll().lines().filter(line -> line.contains("\"" + subject + "\"")))
        .as("the call log names the status of the answer that was too large")
        .hasSize(2)
        .allMatch(line -> line.contains(" outcome=backend_error upstreamStatus=200 "));
  }
}
