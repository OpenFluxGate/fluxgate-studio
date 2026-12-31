package org.fluxgate.studio.mcp.tools.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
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
import org.fluxgate.studio.mcp.upstream.AdminEndpoint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that prepares a change of a stored rule, through real HTTP against the stub Admin API.
 * The golden files hold whole results. The tests of the console read the addresses in them, so both
 * sides agree on the form of an address.
 */
@StudioMcpHttpTest
class PrepareRuleChangeToolHttpTest {

  private static final String TOOL = ToolNames.PREPARE_RULE_CHANGE;
  private static final String CHECKOUT =
      "\"ruleId\":\"checkout-api-per-user\",\"ruleSetId\":\"checkout-api\"";
  private static final String MADE_UP = "\"ruleId\":\"made-up\",\"ruleSetId\":\"made-up-set\"";
  private static final String MADE_UP_RULE = "/api/rules/made-up?ruleSetId=made-up-set";
  private static final String MADE_UP_SET = "/api/rules?ruleSetId=made-up-set&size=200&page=";

  @LocalServerPort private int port;

  private final StubIssuer issuer = TestEnvironment.issuer();
  private final StubAdminApi adminApi = TestEnvironment.adminApi();
  private final Map<String, String> tokens = new HashMap<>();
  private McpTestClient client;

  @BeforeEach
  void setUp() {
    client = new McpTestClient(port);
  }

  private String token(String subject) {
    return tokens.computeIfAbsent(subject, issuer::mint);
  }

  private JsonNode success(String subject, String arguments) {
    String token = token(subject);
    Reply reply = RuleToolTesting.call(client, token, TOOL, arguments);
    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    assertThat(payload.path("applied").asBoolean(true)).isFalse();
    assertThat(adminApi.requestsOf(subject))
        .as("nothing but questions reaches the Admin API")
        .isNotEmpty()
        .extracting(Recorded::method)
        .containsOnly("GET");
    RuleToolTesting.assertBearerIsTheExchangedToken(subject, token);
    RuleToolTesting.assertClean(payload);
    return payload;
  }

  /** A rule of a set that has no other rule and no published policy. */
  private Script madeUp(String subject, Consumer<ObjectNode> change) {
    ObjectNode rule = RuleToolTesting.rule("made-up", "made-up-set");
    change.accept(rule);
    return adminApi
        .subject(subject)
        .answer("GET", MADE_UP_RULE, 200, rule.toString())
        .answer(
            "GET", MADE_UP_SET + 0, 200, RuleToolTesting.page(List.of(rule), 0, 200, 1).toString())
        .answer(
            "GET",
            "/api/rule-sets/made-up-set/active",
            404,
            "{\"status\":404,\"message\":\"Published policy not found\"}");
  }

  private static List<String> effects(JsonNode payload) {
    return RuleToolTesting.texts(payload.path("effects"));
  }

  @Test
  void whatTheCallerDoesNotNameStaysAsItIs() {
    adminApi.subject("change-limits").serve("rule.found-scoped.user", "active.published.user");

    JsonNode payload =
        success(
            "change-limits",
            "{"
                + CHECKOUT
                + ",\"limits\":[{\"windowSeconds\":86400,\"capacity\":9000},"
                + "{\"windowSeconds\":60,\"capacity\":20}]}");

    Golden.assertMatches("fluxgate_prepare_rule_change.limits", payload);
    assertThat(payload.path("reviewUrl").asString())
        .startsWith(
            TestEnvironment.CONSOLE_URL
                + "/rules/change?rule=checkout-api-per-user&set=checkout-api&version=1"
                + "&limit.60=20.TOKEN_BUCKET&was.limit.60=100.TOKEN_BUCKET"
                + "&limit.86400=9000.TOKEN_BUCKET&was.limit.86400=none&check=");
    assertThat(effects(payload))
        .containsExactly(PreparedRule.PUBLISHED, PreparedRule.RESETS_COUNTS);
  }

  @Test
  void everythingOfARuleCanChangeAtOnce() {
    adminApi
        .subject("change-everything")
        .serve("rule.found-scoped.user", "active.published.user")
        .answer(
            "GET",
            "/api/rules?ruleSetId=checkout-api&page=0&size=200",
            200,
            RuleToolTesting.page(
                    List.of(RuleToolTesting.rule("checkout-api-per-user", "checkout-api")),
                    0,
                    200,
                    1)
                .toString());

    JsonNode payload =
        success(
            "change-everything",
            "{"
                + CHECKOUT
                + ",\"name\":\"\\uACB0\\uC81C 50% + *bold* a/b?c=d&e#f \\uD83D\\uDE80\",\"state\":\"off\","
                + "\"removeWindows\":[3600],\"limits\":[{\"windowSeconds\":60,\"capacity\":100,"
                + "\"algorithm\":\"FIXED_WINDOW\"},{\"windowSeconds\":1,\"capacity\":5}]}");

    Golden.assertMatches("fluxgate_prepare_rule_change.everything", payload);
    assertThat(effects(payload))
        .containsExactly(
            PreparedRule.PUBLISHED, PreparedRule.RESETS_COUNTS, PreparedRule.NO_ENABLED_RULE);
  }

  // The address carries the stored name as it is, because the console compares it.
  @Test
  void aStoredNameWithOddCharactersIsComparedAsItIsAndShownClean() {
    adminApi
        .subject("change-odd-text")
        .serveFor(
            "GET", "/api/rules/search-api-odd-text?ruleSetId=search-api", "rule.odd-text.user")
        .serve("active.never-published.user");

    JsonNode payload =
        success(
            "change-odd-text",
            "{\"ruleId\":\"search-api-odd-text\",\"ruleSetId\":\"search-api\",\"name\":\"Search\"}");

    Golden.assertMatches("fluxgate_prepare_rule_change.odd-text", payload);
    assertThat(payload.path("reviewUrl").asString()).contains("&name=Search&was.name=", "%0A");
    assertThat(effects(payload)).containsExactly(PreparedRule.RESETS_COUNTS);
  }

  @Test
  void aRuleThatAlreadyIsAsWantedGivesNoAddress() {
    adminApi.subject("change-nothing").serve("rule.found-scoped.user");

    JsonNode payload =
        success(
            "change-nothing",
            "{"
                + CHECKOUT
                + ",\"state\":\"on\",\"name\":\"Checkout per user\","
                + "\"limits\":[{\"windowSeconds\":3600,\"capacity\":2000}]}");

    Golden.assertMatches("fluxgate_prepare_rule_change.nothing", payload);
    assertThat(payload.has("reviewUrl")).isFalse();
    assertThat(effects(payload)).containsExactly(PrepareRuleChangeTool.ALREADY_AS_WANTED);
    assertThat(adminApi.requestsOf("change-nothing")).hasSize(1);
  }

  @Test
  void switchingOffNamesTheMissingLimitOnlyWhenNoOtherRuleIsOn() {
    String switchOff = "{" + MADE_UP + ",\"state\":\"off\"}";
    madeUp("change-last", rule -> {});
    assertThat(effects(success("change-last", switchOff)))
        .containsExactly(PreparedRule.RESETS_COUNTS, PreparedRule.NO_ENABLED_RULE);

    // The other rule that is on stands on the second page.
    ObjectNode off = RuleToolTesting.rule("off", "made-up-set").put("enabled", false);
    ObjectNode on = RuleToolTesting.rule("on", "made-up-set");
    madeUp("change-one-of-many", rule -> {})
        .answer(
            "GET", MADE_UP_SET + 0, 200, RuleToolTesting.page(List.of(off), 0, 200, 201).toString())
        .answer(
            "GET", MADE_UP_SET + 1, 200, RuleToolTesting.page(List.of(on), 1, 200, 201).toString());
    assertThat(effects(success("change-one-of-many", switchOff)))
        .containsExactly(PreparedRule.RESETS_COUNTS);

    // A rule that is off already takes no limit away from anyone.
    madeUp("change-stays-off", rule -> rule.put("enabled", false));
    assertThat(
            effects(
                success(
                    "change-stays-off",
                    "{" + MADE_UP + ",\"limits\":[{\"windowSeconds\":60,\"capacity\":7}]}")))
        .containsExactly(PreparedRule.RESETS_COUNTS, PreparedRule.STAYS_OFF);
  }

  @Test
  void aLimitThatServicesCannotCountIsRefusedOnlyForARuleThatIsOn() {
    String subject = "change-too-large";
    madeUp(
        subject,
        rule -> {
          RuleToolTesting.firstBand(rule).put("windowSeconds", 86_400).put("capacity", 1_000_000);
          rule.withArray("bands").add(RuleToolTesting.band("per-minute", 60, 100));
        });
    String bound =
        " a limit that services with Redis cannot count. With TOKEN_BUCKET a window of 86400"
            + " seconds takes at most 104249 requests. SLIDING_WINDOW or FIXED_WINDOW can count"
            + " more. Ask the user before you pass another algorithm.";
    RuleToolTesting.assertViolations(
        client,
        token(subject),
        TOOL,
        List.of(
            new Violation(
                "{" + MADE_UP + ",\"limits\":[{\"windowSeconds\":86400,\"capacity\":104250}]}",
                "limits",
                "limits must not hold" + bound),
            new Violation(
                "{" + MADE_UP + ",\"limits\":[{\"windowSeconds\":60,\"capacity\":50}]}",
                "ruleId",
                "ruleId names a rule with"
                    + bound
                    + " Change this limit in the same call, or switch the rule off."),
            new Violation(
                "{" + MADE_UP + ",\"limits\":[{\"windowSeconds\":2592000,\"capacity\":3475}]}",
                "ruleId",
                "ruleId names a rule with"
                    + bound
                    + " Change this limit in the same call, or switch the rule off.")));
    assertThat(success(subject, "{" + MADE_UP + ",\"state\":\"off\"}").has("reviewUrl")).isTrue();
  }

  // The arguments of the tool end at 366 days, so nobody could follow the usual advice.
  @Test
  void aStoredLimitBeyondTheWindowsOfTheToolIsLeftToStudio() {
    madeUp(
        "change-over-a-year",
        rule ->
            RuleToolTesting.firstBand(rule).put("windowSeconds", 34_560_000).put("capacity", 1000));
    RuleToolTesting.assertViolations(
        client,
        token("change-over-a-year"),
        TOOL,
        List.of(
            new Violation(
                "{" + MADE_UP + ",\"name\":\"Other\"}",
                "ruleId",
                "ruleId names a rule with a limit that services with Redis cannot count. With"
                    + " TOKEN_BUCKET a window of 34560000 seconds takes at most 260 requests."
                    + " FIXED_WINDOW can count more. Ask the user before you pass another"
                    + " algorithm. Switch the rule off, or change this limit in Studio itself.")));
  }

  @Test
  void aNumberThatABrowserWouldRoundIsLeftToTheAdminApi() {
    madeUp(
        "change-unlimited",
        rule ->
            RuleToolTesting.firstBand(rule)
                .put("algorithm", "FIXED_WINDOW")
                .put("capacity", Long.MAX_VALUE));
    RuleToolTesting.assertViolations(
        client,
        token("change-unlimited"),
        TOOL,
        List.of(
            new Violation(
                "{" + MADE_UP + ",\"state\":\"off\"}",
                "ruleId",
                "ruleId names a rule with a limit of more than 9007199254740991 requests. The"
                    + " console cannot save such a rule. Only a program that calls the Admin API"
                    + " can change it. The rule list of the console can still switch it on or"
                    + " off.")));
  }

  @Test
  void aNewLimitOverMoreThanAWeekGetsTheFixedWindow() {
    madeUp("change-month", rule -> {});
    JsonNode payload =
        success(
            "change-month",
            "{"
                + MADE_UP
                + ",\"limits\":[{\"windowSeconds\":604800,\"capacity\":700},"
                + "{\"windowSeconds\":604801,\"capacity\":3000}]}");
    assertThat(payload.path("reviewUrl").asString())
        .contains("limit.604800=700.TOKEN_BUCKET", "limit.604801=3000.FIXED_WINDOW");
    assertThat(effects(payload)).containsExactly(PreparedRule.RESETS_COUNTS);
  }

  @Test
  void whatRedisForgetsAfterAnIdleWeekIsNamedOnlyWhenThatLimitChanges() {
    Consumer<ObjectNode> monthly =
        rule -> rule.withArray("bands").add(RuleToolTesting.band("monthly", 2_592_000, 3000));
    madeUp("change-forgotten", monthly);
    for (String limit :
        List.of(
            "\"windowSeconds\":2592000,\"capacity\":2000",
            "\"windowSeconds\":1209600,\"capacity\":50,\"algorithm\":\"SLIDING_WINDOW\"")) {
      assertThat(
              effects(
                  success("change-forgotten", "{" + MADE_UP + ",\"limits\":[{" + limit + "}]}")))
          .as(limit)
          .containsExactly(PreparedRule.RESETS_COUNTS, PreparedRule.FORGOTTEN);
    }
    assertThat(effects(success("change-forgotten", "{" + MADE_UP + ",\"name\":\"Other\"}")))
        .containsExactly(PreparedRule.RESETS_COUNTS);
  }

  // The console trims these characters away and then does not find the value of the address again.
  @Test
  void aSpaceThatNobodySeesAtAnEndIsRefused() {
    String subject = "change-space";
    madeUp(subject, rule -> {});
    String rule = " must not start or end with white space.";
    RuleToolTesting.assertViolations(
        client,
        token(subject),
        TOOL,
        List.of(
            new Violation("{" + MADE_UP + ",\"name\":\"Other\\u00a0\"}", "name", "name" + rule),
            new Violation("{" + MADE_UP + ",\"name\":\"\\u202fOther\"}", "name", "name" + rule),
            new Violation(
                "{\"ruleId\":\"made-up\",\"ruleSetId\":\"made-up-set\\u2007\",\"state\":\"off\"}",
                "ruleSetId",
                "ruleSetId" + rule)));
  }

  @Test
  void theWayOutForALongWindowIsTheFixedWindow() {
    madeUp("change-long-window", rule -> {});
    RuleToolTesting.assertViolations(
        client,
        token("change-long-window"),
        TOOL,
        List.of(
            new Violation(
                "{"
                    + MADE_UP
                    + ",\"limits\":[{\"windowSeconds\":2592000,\"capacity\":3475,"
                    + "\"algorithm\":\"TOKEN_BUCKET\"}]}",
                "limits",
                "limits must not hold a limit that services with Redis cannot count. With"
                    + " TOKEN_BUCKET a window of 2592000 seconds takes at most 3474 requests."
                    + " FIXED_WINDOW can count more. Ask the user before you pass another"
                    + " algorithm.")));
    assertThat(
            success(
                    "change-long-window",
                    "{"
                        + MADE_UP
                        + ",\"limits\":[{\"windowSeconds\":2592000,\"capacity\":1000000,"
                        + "\"algorithm\":\"FIXED_WINDOW\"},{\"windowSeconds\":86400,"
                        + "\"capacity\":104249}]}")
                .path("reviewUrl")
                .asString())
        .contains("limit.2592000=1000000.FIXED_WINDOW", "limit.86400=104249.TOKEN_BUCKET");
  }

  @Test
  void aCalendarQuotaKeepsItsWindowAndItsAlgorithm() {
    Consumer<ObjectNode> monthly =
        rule -> {
          RuleToolTesting.firstBand(rule)
              .put("windowSeconds", 2_592_000)
              .put("algorithm", "FIXED_WINDOW")
              .put("quotaPeriod", "MONTHLY");
          rule.withArray("bands").add(RuleToolTesting.band("per-minute", 60, 100));
        };
    madeUp("change-quota", monthly);
    String refused =
        " must not remove the calendar quota of 2592000 seconds or give it another algorithm. Only"
            + " its capacity can change.";
    RuleToolTesting.assertViolations(
        client,
        token("change-quota"),
        TOOL,
        List.of(
            new Violation(
                "{" + MADE_UP + ",\"removeWindows\":[2592000]}",
                "removeWindows",
                "removeWindows" + refused),
            new Violation(
                "{"
                    + MADE_UP
                    + ",\"limits\":[{\"windowSeconds\":2592000,\"capacity\":5,"
                    + "\"algorithm\":\"TOKEN_BUCKET\"}]}",
                "limits",
                "limits" + refused)));

    // Naming the algorithm that the quota has anyway changes nothing about it.
    for (String algorithm : List.of("", ",\"algorithm\":\"FIXED_WINDOW\"")) {
      JsonNode payload =
          success(
              "change-quota",
              "{"
                  + MADE_UP
                  + ",\"limits\":[{\"windowSeconds\":2592000,\"capacity\":5000"
                  + algorithm
                  + "}]}");
      assertThat(payload.path("after").path("limits").path(0).toString())
          .isEqualTo(
              "{\"windowSeconds\":2592000,\"capacity\":5000,\"algorithm\":\"FIXED_WINDOW\","
                  + "\"quotaPeriod\":\"MONTHLY\"}");
    }
  }

  @Test
  void whatCannotWorkIsRefusedWithAReason() {
    String subject = "change-refused";
    adminApi.subject(subject).serve("rule.found-scoped.user");
    String windows =
        "removeWindows must name windows of stored limits that limits does not name. The rule has"
            + " limits for: 60, 3600.";
    String entry = "limits[0]";
    RuleToolTesting.assertViolations(
        client,
        token(subject),
        TOOL,
        List.of(
            new Violation("{\"ruleId\":\"a\"}", "ruleSetId", "ruleSetId is required."),
            new Violation(
                "{\"ruleId\":\"a b\",\"ruleSetId\":\"s\"}", "ruleId", RuleToolTesting.RULE_ID_RULE),
            new Violation(
                "{\"ruleId\":\"export\",\"ruleSetId\":\"s\"}",
                "ruleId",
                "ruleId " + GetRuleTool.EXPORT_RULE),
            new Violation(
                "{" + CHECKOUT + ",\"limits\":[]}",
                "limits",
                "limits must be a list of 1 to 10 entries."),
            new Violation(
                "{" + CHECKOUT + ",\"limits\":[{\"windowSeconds\":60}]}",
                entry + ".capacity",
                entry + ".capacity is required."),
            new Violation(
                "{" + CHECKOUT + ",\"limits\":[{\"windowSeconds\":60,\"capacity\":0}]}",
                entry + ".capacity",
                entry + ".capacity must be an integer between 1 and 9007199254740991."),
            new Violation(
                "{"
                    + CHECKOUT
                    + ",\"limits\":[{\"windowSeconds\":60,\"capacity\":1,\"label\":\"x\"}]}",
                entry,
                entry
                    + " must be an object with no other members than windowSeconds, capacity,"
                    + " algorithm."),
            new Violation(
                "{"
                    + CHECKOUT
                    + ",\"limits\":[{\"windowSeconds\":60,\"capacity\":1},"
                    + "{\"windowSeconds\":60,\"capacity\":2}]}",
                "limits",
                "limits must not name the same windowSeconds twice."),
            new Violation("{" + CHECKOUT + ",\"removeWindows\":[5]}", "removeWindows", windows),
            new Violation(
                "{"
                    + CHECKOUT
                    + ",\"removeWindows\":[60],\"limits\":[{\"windowSeconds\":60,\"capacity\":1}]}",
                "removeWindows",
                windows),
            new Violation(
                "{" + CHECKOUT + ",\"removeWindows\":[60,3600]}",
                "removeWindows",
                "removeWindows must leave the rule at least one limit. Use state to switch it off."),
            new Violation(
                "{" + CHECKOUT + ",\"state\":\"ON\"}", "state", "state must be one of: on, off."),
            new Violation(
                "{" + CHECKOUT + ",\"scope\":\"GLOBAL\"}",
                "scope",
                "Unknown argument. This tool accepts: ruleId, ruleSetId, limits, removeWindows,"
                    + " state, name.")));
  }

  @Test
  void aRuleWithTwoLimitsForTheSameWindowIsLeftToStudio() {
    madeUp(
        "change-twice", rule -> rule.withArray("bands").add(RuleToolTesting.band("burst", 60, 10)));
    RuleToolTesting.assertViolations(
        client,
        token("change-twice"),
        TOOL,
        List.of(
            new Violation(
                "{" + MADE_UP + ",\"state\":\"off\"}",
                "ruleId",
                "ruleId names a rule with two limits for the same window. Only Studio itself can"
                    + " change or switch off such a rule.")));
  }

  @Test
  void anAddressThatSomeProgramsWouldCutIsRefused() {
    madeUp("change-too-long", rule -> rule.put("name", "\uD55C".repeat(150)));
    Reply reply =
        RuleToolTesting.call(
            client,
            token("change-too-long"),
            TOOL,
            "{" + MADE_UP + ",\"name\":\"" + "\uAE00".repeat(100) + "\"}");
    JsonNode error = ToolAssertions.assertToolError(reply, "invalid_argument");
    assertThat(error.has("argument")).isFalse();
    assertThat(error.path("message").asString())
        .isEqualTo(
            "The address of this change would be longer than 2000 characters. Use a shorter name, or"
                + " prepare a part of the changes and the rest after that part was saved. An"
                + " administrator can also make the change in Studio itself.");
  }

  @Test
  void aRuleWithoutAVersionIsAFailureOfTheAdminApi() {
    for (Consumer<ObjectNode> broken :
        List.<Consumer<ObjectNode>>of(
            rule -> rule.remove("version"), rule -> rule.put("version", "7"))) {
      madeUp("change-no-version", broken);
      UpstreamOutcomeChecks.assertError(
          RuleToolTesting.call(
              client, token("change-no-version"), TOOL, "{" + MADE_UP + ",\"state\":\"off\"}"),
          "backend_error",
          UpstreamOutcomeChecks.FAILED);
    }
  }

  @Test
  void everyOutcomeOfTheAdminApiBecomesTheToolErrorOfTheMapping() {
    UpstreamOutcomeChecks.assertEveryOutcome(
        "change-outcomes",
        token -> RuleToolTesting.call(client, token, TOOL, "{" + CHECKOUT + ",\"state\":\"off\"}"),
        AdminEndpoint.RULE);
  }

  // Without the answer about the policy the effects would leave out what matters most.
  @Test
  void aPolicyThatCannotBeAskedForStopsTheToolToo() {
    madeUp("change-policy-down", rule -> {})
        .answer(
            "GET",
            "/api/rule-sets/made-up-set/active",
            503,
            "{\"status\":503,\"message\":\"Storage connection failed\"}");
    UpstreamOutcomeChecks.assertError(
        RuleToolTesting.call(
            client, token("change-policy-down"), TOOL, "{" + MADE_UP + ",\"state\":\"off\"}"),
        "backend_unavailable",
        UpstreamOutcomeChecks.STORAGE_UNAVAILABLE);
  }
}
