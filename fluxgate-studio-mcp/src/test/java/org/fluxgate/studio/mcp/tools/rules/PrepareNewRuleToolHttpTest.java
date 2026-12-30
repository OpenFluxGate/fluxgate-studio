package org.fluxgate.studio.mcp.tools.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fluxgate.studio.mcp.support.Golden;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubAdminApi.Recorded;
import org.fluxgate.studio.mcp.support.StubAdminApi.Script;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.StudioMcpHttpTest;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.fluxgate.studio.mcp.support.UpstreamOutcomeChecks;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.tools.rules.RuleToolTesting.Violation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/**
 * The tool that prepares a new rule, through real HTTP against the stub Admin API. The tests of the
 * console read the addresses in the golden files as well.
 */
@StudioMcpHttpTest
class PrepareNewRuleToolHttpTest {

  private static final String TOOL = ToolNames.PREPARE_NEW_RULE;
  private static final String NOT_FOUND = "{\"status\":404,\"message\":\"Rule not found\"}";
  private static final String NOT_PUBLISHED =
      "{\"status\":404,\"message\":\"Published policy not found\"}";
  private static final String LIMIT = "\"limits\":[{\"windowSeconds\":60,\"capacity\":10}]";

  /** Everything that a new rule needs except its id and its limits. */
  private static final String CHECKOUT =
      "\"ruleSetId\":\"checkout-api\",\"name\":\"Pay per IP\",\"scope\":\"PER_IP\"";

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  /** A rule set with the given number of rules, none of which is the new one. */
  private Script ruleSet(String subject, String encodedId, String ruleId, int rules) {
    return adminApi
        .subject(subject)
        .answer("GET", "/api/rules/" + ruleId + "?ruleSetId=" + encodedId, 404, NOT_FOUND)
        .answer(
            "GET",
            "/api/rules?page=0&size=1&ruleSetId=" + encodedId,
            200,
            "{\"content\":[],\"page\":0,\"size\":1,\"totalElements\":" + rules + "}")
        .answer("GET", "/api/rule-sets/" + encodedId + "/active", 404, NOT_PUBLISHED);
  }

  private JsonNode success(String subject, String arguments) {
    String token = issuer.mint(subject);
    Reply reply = RuleToolTesting.call(client, token, TOOL, arguments);
    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    assertThat(payload.path("applied").asBoolean(true)).isFalse();
    assertThat(adminApi.requestsOf(subject))
        .as("nothing but questions reaches the Admin API")
        .isNotEmpty()
        .extracting(Recorded::method)
        .containsOnly("GET");
    RuleToolTesting.assertBearerIsTheExchangedToken(subject, token);
    return payload;
  }

  private static List<String> effects(JsonNode payload) {
    return RuleToolTesting.texts(payload.path("effects"));
  }

  @Test
  void aNewRuleIsOnUnlessTheCallerSaysOtherwise() {
    ruleSet("new-plain", "checkout-api", "pay-per-ip", 3).serve("active.published.user");

    JsonNode payload =
        success(
            "new-plain",
            "{\"ruleId\":\"pay-per-ip\","
                + CHECKOUT
                + ",\"limits\":[{\"windowSeconds\":3600,\"capacity\":100},"
                + "{\"windowSeconds\":60,\"capacity\":10}]}");

    Golden.assertMatches("fluxgate_prepare_new_rule.plain", payload);
    assertThat(payload.path("reviewUrl").asString())
        .startsWith(
            TestEnvironment.CONSOLE_URL
                + "/rules/new?rule=pay-per-ip&set=checkout-api&name=Pay%20per%20IP&scope=PER_IP"
                + "&state=on&limit.60=10.TOKEN_BUCKET&limit.3600=100.TOKEN_BUCKET&check=");
    assertThat(effects(payload))
        .containsExactly(
            PreparedRule.PUBLISHED, PrepareNewRuleTool.EVERY_REQUEST, PreparedRule.RESETS_COUNTS);
  }

  @Test
  void theFirstRuleOfARuleSetIsNamedAsSuch() {
    ruleSet("new-odd", RuleToolTesting.ODD_SET_ENCODED, "Rule_1", 0);

    JsonNode payload =
        success(
            "new-odd",
            "{\"ruleId\":\"Rule_1\",\"ruleSetId\":\""
                + RuleToolTesting.ODD_SET
                + "\",\"name\":\"\\uB85C\\uADF8\\uC778 *all* + 100% \\uD83D\\uDE80\",\"scope\":\"GLOBAL\","
                + "\"state\":\"off\",\"limits\":[{\"windowSeconds\":2592000,"
                + "\"capacity\":9007199254740991,\"algorithm\":\"FIXED_WINDOW\"}]}");

    Golden.assertMatches("fluxgate_prepare_new_rule.odd", payload);
    assertThat(effects(payload))
        .containsExactly(
            PrepareNewRuleTool.EVERY_REQUEST,
            PrepareNewRuleTool.NEW_RULE_SET,
            PreparedRule.STAYS_OFF);
  }

  // Where only the Envoy service is used, a rule set has a policy and no stored rule.
  @Test
  void aPublishedPolicyProvesThatTheIdOfTheRuleSetIsRight() {
    ruleSet("new-only-published", "checkout-api", "pay-per-ip", 0).serve("active.published.user");

    JsonNode payload =
        success("new-only-published", "{\"ruleId\":\"pay-per-ip\"," + CHECKOUT + "," + LIMIT + "}");

    assertThat(effects(payload))
        .containsExactly(
            PreparedRule.PUBLISHED,
            PrepareNewRuleTool.EVERY_REQUEST,
            PrepareNewRuleTool.FIRST_STORED_RULE);
  }

  // The Admin API refuses such a limit only once the rule is on.
  @Test
  void aRuleThatIsOffCanHoldALimitThatServicesCannotCount() {
    ruleSet("new-off", "checkout-api", "pay-per-ip", 3);
    JsonNode payload =
        success(
            "new-off",
            "{\"ruleId\":\"pay-per-ip\","
                + CHECKOUT
                + ",\"state\":\"off\",\"limits\":[{\"windowSeconds\":2592000,"
                + "\"capacity\":3475,\"algorithm\":\"TOKEN_BUCKET\"}]}");

    assertThat(payload.path("reviewUrl").asString()).contains("&limit.2592000=3475.TOKEN_BUCKET&");
    assertThat(effects(payload))
        .containsExactly(
            PrepareNewRuleTool.EVERY_REQUEST,
            PreparedRule.RESETS_COUNTS,
            PreparedRule.FORGOTTEN,
            PreparedRule.STAYS_OFF);
  }

  @Test
  void whatCannotWorkIsRefusedWithAReason() {
    String subject = "new-refused";
    ruleSet(subject, "checkout-api", "pay-per-ip", 3).serve("rule.found-scoped.user");
    String rule = "{\"ruleId\":\"pay-per-ip\",";
    RuleToolTesting.assertViolations(
        client,
        issuer.mint(subject),
        TOOL,
        List.of(
            new Violation("{" + CHECKOUT + "," + LIMIT + "}", "ruleId", "ruleId is required."),
            new Violation(
                rule + "\"name\":\"n\",\"scope\":\"PER_IP\"," + LIMIT + "}",
                "ruleSetId",
                "ruleSetId is required."),
            new Violation(
                rule + "\"ruleSetId\":\"s\",\"scope\":\"PER_IP\"," + LIMIT + "}",
                "name",
                "name is required."),
            new Violation(
                rule + "\"ruleSetId\":\"s\",\"name\":\"n\"," + LIMIT + "}",
                "scope",
                "scope is required."),
            new Violation(rule + CHECKOUT + "}", "limits", "limits is required."),
            new Violation(
                rule + "\"ruleSetId\":\"s\",\"name\":\"n\",\"scope\":\"CUSTOM\"," + LIMIT + "}",
                "scope",
                "scope must be one of: PER_IP, PER_USER, PER_API_KEY, GLOBAL."),
            new Violation(
                rule
                    + "\"ruleSetId\":\"s\",\"name\":\"n\\u00a0\",\"scope\":\"GLOBAL\","
                    + LIMIT
                    + "}",
                "name",
                "name must not start or end with white space."),
            new Violation(
                rule
                    + "\"ruleSetId\":\"\\u2007s\",\"name\":\"n\",\"scope\":\"GLOBAL\","
                    + LIMIT
                    + "}",
                "ruleSetId",
                "ruleSetId must not start or end with white space."),
            new Violation(
                "{\"ruleId\":\"export\"," + CHECKOUT + "," + LIMIT + "}",
                "ruleId",
                "ruleId must not be export, because no tool could look it up."),
            new Violation(
                "{\"ruleId\":\"checkout-api-per-user\"," + CHECKOUT + "," + LIMIT + "}",
                "ruleId",
                "ruleId names a rule that this rule set already has. Use"
                    + " fluxgate_prepare_rule_change to change it, or another id for a new rule."),
            new Violation(
                rule + CHECKOUT + ",\"limits\":[{\"windowSeconds\":86400,\"capacity\":1000000}]}",
                "limits",
                "limits must not hold a limit that services with Redis cannot count. With"
                    + " TOKEN_BUCKET a window of 86400 seconds takes at most 104249 requests."
                    + " SLIDING_WINDOW or FIXED_WINDOW can count more. Ask the user before you"
                    + " pass another algorithm.")));
  }

  @Test
  void aFailureOfTheAdminApiIsNoProofThatTheIdIsFree() {
    String subject = "new-outage";
    String arguments = "{\"ruleId\":\"pay-per-ip\"," + CHECKOUT + "," + LIMIT + "}";
    String token = issuer.mint(subject);
    Script script = ruleSet(subject, "checkout-api", "pay-per-ip", 3);

    script.answer(
        "GET",
        "/api/rules/pay-per-ip?ruleSetId=checkout-api",
        503,
        "{\"status\":503,\"message\":\"Storage connection failed\"}");
    UpstreamOutcomeChecks.assertError(
        RuleToolTesting.call(client, token, TOOL, arguments),
        "backend_unavailable",
        UpstreamOutcomeChecks.STORAGE_UNAVAILABLE);

    script.serveFor(
        "GET", "/api/rules/pay-per-ip?ruleSetId=checkout-api", "menu-gate.2-rules-off.rules.user");
    UpstreamOutcomeChecks.assertError(
        RuleToolTesting.call(client, token, TOOL, arguments),
        "access_denied",
        UpstreamOutcomeChecks.MENU_OFF);
  }
}
