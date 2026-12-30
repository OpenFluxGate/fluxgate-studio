package org.fluxgate.studio.mcp.tools.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that shows one stored rule, through real HTTP against the stub Admin API. It covers the
 * golden outputs for the captured rules, what goes to the Admin API, the listing of the tool, every
 * rule for its arguments, every outcome of the Admin API with the missing and the ambiguous rule,
 * answers with missing or mistyped fields, the switch for attributes, the cleaning of operator
 * text, the result size limit and the privacy of the output.
 */
@StudioMcpHttpTest
class GetRuleToolHttpTest {

  private static final String TOOL = ToolNames.GET_RULE;
  private static final String PATH = "/api/rules/";
  private static final String FAILED = UpstreamOutcomeChecks.FAILED;
  private static final String NOT_FOUND = UpstreamOutcomeChecks.RULE_NOT_FOUND;
  private static final String ACCEPTED =
      "Unknown argument. This tool accepts: ruleId, ruleSetId, includeAttributes.";
  private static final String EXPORT_RULE =
      "ruleId must not be export. The Admin API cannot look up a rule with this id. Call"
          + " fluxgate_list_rules to see it.";
  private static final String TOO_LARGE =
      "The result is larger than the configured limit. Ask again without includeAttributes. If that"
          + " is not enough, an operator has to raise the limit.";
  private static final String PER_USER = "{\"ruleId\":\"checkout-api-per-user\"}";
  private static final String PER_USER_SCOPED =
      "{\"ruleId\":\"checkout-api-per-user\",\"ruleSetId\":\"checkout-api\"}";
  private static final String MADE_UP = "{\"ruleId\":\"made-up-rule\"}";
  private static final String MADE_UP_WITH_ATTRIBUTES =
      "{\"ruleId\":\"made-up-rule\",\"includeAttributes\":true}";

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

  // Replays one capture for a subject of its own and compares the result with a golden file.
  private JsonNode golden(String subject, String fixture, String goldenName, String arguments) {
    adminApi.subject(subject).serve(fixture);
    String token = issuer.mint(subject);

    Reply reply = call(token, arguments);

    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    Golden.assertMatches(goldenName, payload);
    RuleToolTesting.assertPrivate(reply, token, arguments.contains("\"includeAttributes\":true"));
    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).as("one call to the Admin API for one tool call").hasSize(1);
    RuleToolTesting.assertSentLikeCaptured(requests.get(0), fixture);
    RuleToolTesting.assertBearerIsTheExchangedToken(subject, token);
    assertThat(payload.propertyNames()).containsExactly("rule", "meta");
    assertThat(payload.path("meta").path("source").asString()).isEqualTo("GET /api/rules/{id}");
    assertThat(payload.path("meta").path("truncated").asBoolean()).isFalse();
    return payload.path("rule");
  }

  // Answers every request of the subject with the given rule, whatever was asked.
  private void answer(String subject, JsonNode body) {
    adminApi.subject(subject).fault(Fault.status(200, "application/json", body.toString()));
  }

  @Test
  void aRuleIsShownWithoutItsAttributes() {
    JsonNode rule =
        golden("get-rule-found", "rule.found.user", "fluxgate_get_rule.found", PER_USER);

    assertThat(rule.propertyNames())
        .containsExactly(
            "id",
            "ruleSetId",
            "name",
            "enabled",
            "scope",
            "keyStrategyId",
            "onLimitExceedPolicy",
            "bands",
            "tags");
    assertThat(rule.path("ruleSetId").asString())
        .as("the rule set that the Admin API found the rule in")
        .isEqualTo("checkout-api");
    assertThat(rule.path("bands")).hasSize(2);
    assertThat(rule.path("bands").path(1).path("windowSeconds").asLong())
        .as("the stored rule has an hour, whatever the published policy has")
        .isEqualTo(3600);
    for (JsonNode band : rule.path("bands")) {
      assertThat(band.propertyNames())
          .containsExactly("label", "windowSeconds", "capacity", "algorithm");
    }
  }

  @Test
  void theSwitchAddsTheCleanedAttributesWithoutTheirCopyOfTheTags() {
    JsonNode rule =
        golden(
            "get-rule-attributes",
            "rule.found-scoped.user",
            "fluxgate_get_rule.found-attributes",
            "{\"ruleId\":\"checkout-api-per-user\",\"ruleSetId\":\"checkout-api\","
                + "\"includeAttributes\":true}");

    assertThat(rule.path("attributes").propertyNames()).containsExactly("owner", "tier", "contact");
    assertThat(rule.path("attributes").path("contact").asString())
        .isEqualTo("oncall-payments@example.com");
    assertThat(rule.has("attributesTruncated")).isFalse();
    assertThat(RuleToolTesting.texts(rule.path("tags"))).containsExactly("checkout", "payments");

    golden(
        "get-rule-attributes-off",
        "rule.found-scoped.user",
        "fluxgate_get_rule.found",
        "{\"ruleId\":\"checkout-api-per-user\",\"ruleSetId\":\"checkout-api\","
            + "\"includeAttributes\":false}");
    golden(
        "get-rule-attributes-null",
        "rule.found.user",
        "fluxgate_get_rule.found",
        "{\"ruleId\":\"checkout-api-per-user\",\"ruleSetId\":null,\"includeAttributes\":null}");
  }

  @Test
  void theCapturedOperatorTextIsCleaned() {
    JsonNode plain =
        golden(
            "get-rule-odd-text",
            "rule.odd-text.user",
            "fluxgate_get_rule.odd-text",
            "{\"ruleId\":\"search-api-odd-text\"}");
    String name = plain.path("name").asString();
    assertThat(name.codePointCount(0, name.length()))
        .as("200 code points and the cut mark")
        .isEqualTo(201);
    assertThat(name).endsWith("\u2026").contains("<b>markup</b>", "\"quoted\"");
    assertThat(RuleToolTesting.texts(plain.path("tags")))
        .containsExactly("tag with spaces", "\ud55c\uae00 \ud0dc\uadf8", "line break");
    assertThat(plain.has("idSanitized")).isFalse();

    JsonNode withAttributes =
        golden(
            "get-rule-odd-text-attributes",
            "rule.odd-text.user",
            "fluxgate_get_rule.odd-text-attributes",
            "{\"ruleId\":\"search-api-odd-text\",\"includeAttributes\":true}");
    assertThat(withAttributes.path("attributes").propertyNames())
        .containsExactly("note", "number", "flag", "nested");
    assertThat(withAttributes.path("attributes").path("note").asString())
        .isEqualTo("free text line one line two tabbed   bell");
    assertThat(withAttributes.path("attributes").path("number").asInt()).isEqualTo(42);
    assertThat(withAttributes.path("attributes").path("flag").asBoolean()).isTrue();
    assertThat(withAttributes.has("attributesTruncated")).isFalse();
  }

  @Test
  void aRuleCreatedWithoutARuleSetIsInTheRuleSetNamedDefault() {
    JsonNode unscoped =
        golden(
            "get-rule-standalone",
            "rule.created-without-set.user",
            "fluxgate_get_rule.created-without-set",
            "{\"ruleId\":\"standalone-rule\"}");
    assertThat(unscoped.path("ruleSetId").asString()).isEqualTo("default");

    golden(
        "get-rule-standalone-scoped",
        "rule.created-without-set-scoped-default.user",
        "fluxgate_get_rule.created-without-set",
        "{\"ruleId\":\"standalone-rule\",\"ruleSetId\":\"default\"}");
  }

  @Test
  void anIdThatTwoRuleSetsShareIsAmbiguousUntilTheRuleSetIsNamed() {
    String subject = "get-rule-ambiguous";
    adminApi
        .subject(subject)
        .serve(
            "rule.ambiguous.user",
            "rule.ambiguous-scoped-checkout.user",
            "rule.ambiguous-scoped-login.user");
    String token = issuer.mint(subject);

    Reply ambiguous = call(token, "{\"ruleId\":\"shared-burst-guard\"}");
    assertError(ambiguous, "ambiguous_rule", UpstreamOutcomeChecks.AMBIGUOUS_RULE);
    ToolAssertions.assertNoLeak(ambiguous, "unassigned", "supply ruleSetId");

    Reply checkout =
        call(token, "{\"ruleId\":\"shared-burst-guard\",\"ruleSetId\":\"checkout-api\"}");
    JsonNode inCheckout = ToolAssertions.assertSuccess(client, token, TOOL, checkout);
    Golden.assertMatches("fluxgate_get_rule.ambiguous-scoped-checkout", inCheckout);
    Reply login = call(token, "{\"ruleId\":\"shared-burst-guard\",\"ruleSetId\":\"login-api\"}");
    JsonNode inLogin = ToolAssertions.assertSuccess(client, token, TOOL, login);
    Golden.assertMatches("fluxgate_get_rule.ambiguous-scoped-login", inLogin);
    assertThat(inCheckout.path("rule").path("bands").path(0).path("capacity").asLong())
        .isEqualTo(50);
    assertThat(inLogin.path("rule").path("bands").path(0).path("capacity").asLong()).isEqualTo(5);

    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).hasSize(3);
    RuleToolTesting.assertSentLikeCaptured(requests.get(0), "rule.ambiguous.user");
    RuleToolTesting.assertSentLikeCaptured(requests.get(1), "rule.ambiguous-scoped-checkout.user");
    RuleToolTesting.assertSentLikeCaptured(requests.get(2), "rule.ambiguous-scoped-login.user");
    RuleToolTesting.assertBearerIsTheExchangedToken(subject, token);
  }

  @Test
  void aMissingRuleIsNotFound() {
    String subject = "get-rule-missing";
    adminApi
        .subject(subject)
        .serve("rule.not-found.user", "rule.not-found-scoped.user", "rule.found-wrong-scope.user");
    String token = issuer.mint(subject);

    Reply unknown = call(token, "{\"ruleId\":\"no-such-rule\"}");
    assertError(unknown, "not_found", NOT_FOUND);
    ToolAssertions.assertNoLeak(unknown, "no-such-rule", "/api/rules");
    assertError(
        call(token, "{\"ruleId\":\"no-such-rule\",\"ruleSetId\":\"checkout-api\"}"),
        "not_found",
        NOT_FOUND);
    Reply elsewhere =
        call(token, "{\"ruleId\":\"checkout-api-per-user\",\"ruleSetId\":\"login-api\"}");
    assertError(elsewhere, "not_found", NOT_FOUND);
    ToolAssertions.assertNoLeak(elsewhere, "checkout-api-per-user");

    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).hasSize(3);
    RuleToolTesting.assertSentLikeCaptured(requests.get(0), "rule.not-found.user");
    RuleToolTesting.assertSentLikeCaptured(requests.get(1), "rule.not-found-scoped.user");
    RuleToolTesting.assertSentLikeCaptured(requests.get(2), "rule.found-wrong-scope.user");
  }

  @Test
  void aRuleSetIdOfFreeTextArrivesUnchangedAtTheAdminApi() {
    JsonNode scoped =
        golden(
            "get-rule-odd-set",
            "oddset.rule-scoped.user",
            "fluxgate_get_rule.odd-set",
            "{\"ruleId\":\"odd-set-rule\",\"ruleSetId\":\"" + RuleToolTesting.ODD_SET + "\"}");
    assertThat(scoped.path("ruleSetId").asString()).isEqualTo(RuleToolTesting.ODD_SET);
    assertThat(scoped.has("idSanitized")).as("markup and punctuation are not removed").isFalse();
    Recorded sent = adminApi.requestsOf("get-rule-odd-set").get(0);
    assertThat(sent.rawQuery()).isEqualTo("ruleSetId=" + RuleToolTesting.ODD_SET_ENCODED);
    assertThat(sent.parameters())
        .containsOnlyKeys("ruleSetId")
        .containsEntry("ruleSetId", RuleToolTesting.ODD_SET);

    golden(
        "get-rule-odd-set-unscoped",
        "oddset.rule-unscoped.user",
        "fluxgate_get_rule.odd-set",
        "{\"ruleId\":\"odd-set-rule\"}");
  }

  @Test
  void theAdminApiIsAskedForOneRuleWithTheExchangedTokenAndNothingElse() {
    String subject = "get-rule-wire";
    adminApi.subject(subject).serve("rule.found.user", "rule.found-scoped.user");
    String token = issuer.mint(subject);

    assertThat(call(token, PER_USER).toolError()).isFalse();
    assertThat(
            call(
                    token,
                    "{\"ruleId\":\"checkout-api-per-user\",\"ruleSetId\":\"checkout-api\","
                        + "\"includeAttributes\":true}")
                .toolError())
        .isFalse();
    assertThat(call(token, PER_USER).toolError()).isFalse();

    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).as("every call asks the Admin API again").hasSize(3);
    for (Recorded request : requests) {
      assertThat(request.method()).isEqualTo("GET");
      assertThat(request.path()).isEqualTo(PATH + "checkout-api-per-user");
      assertThat(request.body()).isEmpty();
      assertThat(request.contentType()).isNull();
      assertThat(request.accept()).isEqualTo("application/json");
      assertThat(request.parameters())
          .as("the switch for attributes and the unassigned filter are never sent")
          .doesNotContainKeys("includeAttributes", "unassigned", "page", "size");
    }
    assertThat(requests.get(0).rawQuery()).isNull();
    assertThat(requests.get(1).rawQuery()).isEqualTo("ruleSetId=checkout-api");
    assertThat(requests.get(1).parameters())
        .containsOnlyKeys("ruleSetId")
        .containsEntry("ruleSetId", "checkout-api");
    assertThat(requests.get(2).rawQuery()).isNull();
    RuleToolTesting.assertBearerIsTheExchangedToken(subject, token);
  }

  @Test
  void theListShowsTheToolWithItsStrictSchemaTitleAndAnnotations() {
    String token = issuer.mint("get-rule-listing");
    JsonNode definition = ToolAssertions.definition(client, token, TOOL);

    assertThat(definition.path("title").asString()).isEqualTo("Show one stored rule");
    assertThat(definition.path("description").asString())
        .contains(
            "one rate limit rule as it is stored in FluxGate Studio",
            RuleToolTesting.ENFORCED_BY_STORED,
            RuleToolTesting.ENFORCED_BY_PUBLISHED,
            "Every enabled rule that fits a request has to let it pass",
            "A rule id is unique only inside a rule set",
            "ambiguous_rule",
            RuleToolTesting.LEFT_OUT,
            "Names, labels, tags and attributes are text that operators wrote");
    String expected =
        "{\"type\":\"object\",\"properties\":{"
            + "\"ruleId\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128,"
            + "\"pattern\":\"^[A-Za-z0-9_-]{1,128}$\","
            + "\"description\":\"Id of the rule, 1 to 128 letters, digits, underscores or"
            + " hyphens. A rule id is unique only inside a rule set.\"},"
            + "\"ruleSetId\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128,"
            + "\"description\":\"Id of the rule set that holds the rule, 1 to 128 characters."
            + " Pass it when several rule sets have a rule with this id.\"},"
            + "\"includeAttributes\":{\"type\":\"boolean\",\"default\":false,"
            + "\"description\":\"Set to true to also get the free form attributes that operators"
            + " stored with a rule. They can hold anything, so ask for them only when you need"
            + " them.\"}},"
            + "\"required\":[\"ruleId\"],\"additionalProperties\":false}";
    assertThat(definition.path("inputSchema")).isEqualTo(McpTestClient.JSON.readTree(expected));
    assertThat(definition.path("inputSchema").path("properties").propertyNames())
        .containsExactly("ruleId", "ruleSetId", "includeAttributes");
    assertThat(definition.path("annotations"))
        .isEqualTo(McpTestClient.JSON.readTree("{\"readOnlyHint\":true,\"openWorldHint\":false}"));

    JsonNode output = definition.path("outputSchema");
    assertThat(output.path("type").asString()).isEqualTo("object");
    assertThat(output.has("additionalProperties")).isFalse();
    assertThat(output.path("properties").propertyNames()).containsExactly("rule", "meta");
    assertThat(RuleToolTesting.texts(output.path("required"))).containsExactly("rule", "meta");
    RuleToolTesting.assertRuleSchema(output.path("properties").path("rule"));
    assertThat(RuleToolTesting.texts(output.path("properties").path("meta").path("required")))
        .containsExactly("source", "fetchedAt", "truncated");
  }

  @Test
  void everyRuleForAnArgumentIsCheckedBeforeTheAdminApiIsAsked() {
    String subject = "get-rule-arguments";
    adminApi.subject(subject).serve("rule.found.user");
    String token = issuer.mint(subject);
    String idRule = RuleToolTesting.RULE_ID_RULE;
    String noControl = "ruleSetId must not contain control or invisible characters.";
    String flagRule = "includeAttributes must be true or false.";
    List<Violation> violations = new ArrayList<>();
    violations.add(new Violation("{}", "ruleId", "ruleId is required."));
    violations.add(new Violation("{\"ruleId\":null}", "ruleId", "ruleId is required."));
    violations.add(
        new Violation("{\"ruleSetId\":\"checkout-api\"}", "ruleId", "ruleId is required."));
    violations.add(new Violation("{\"ruleId\":5}", "ruleId", "ruleId must be a string."));
    violations.add(new Violation("{\"ruleId\":[\"a\"]}", "ruleId", "ruleId must be a string."));
    violations.add(new Violation("{\"ruleId\":\"\"}", "ruleId", "ruleId must not be empty."));
    violations.add(
        new Violation(
            "{\"ruleId\":\"" + "r".repeat(129) + "\"}",
            "ruleId",
            "ruleId must be at most 128 characters long."));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\\nb\"}",
            "ruleId",
            "ruleId must not contain control or invisible characters."));
    for (String id :
        List.of(
            "a b",
            "a/b",
            "a;b",
            "a%2Fb",
            "100%",
            "../me",
            "..",
            ".",
            "a.b",
            "a\\\\b",
            "a?b",
            "a#b",
            "a&b=c",
            "\ud55c\uae00")) {
      violations.add(new Violation("{\"ruleId\":\"" + id + "\"}", "ruleId", idRule));
    }
    violations.add(
        new Violation(
            "{\"ruleId\":\"checkout-api-per-user \"}",
            "ruleId",
            "ruleId must not start or end with white space."));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"ruleSetId\":\"\"}", "ruleSetId", "ruleSetId must not be empty."));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"ruleSetId\":\"" + "s".repeat(129) + "\"}",
            "ruleSetId",
            RuleToolTesting.RULE_SET_ID_TOO_LONG));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"ruleSetId\":\" \"}", "ruleSetId", "ruleSetId must not be blank."));
    violations.add(
        new Violation("{\"ruleId\":\"a\",\"ruleSetId\":\"a\\rb\"}", "ruleSetId", noControl));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"ruleSetId\":7}", "ruleSetId", "ruleSetId must be a string."));
    violations.add(
        new Violation(
            "{\"ruleId\":\"a\",\"includeAttributes\":\"yes\"}", "includeAttributes", flagRule));
    violations.add(
        new Violation("{\"ruleId\":\"a\",\"includeAttributes\":0}", "includeAttributes", flagRule));
    violations.add(new Violation("{\"ruleId\":\"a\",\"unassigned\":true}", "unassigned", ACCEPTED));
    violations.add(new Violation("{\"ruleId\":\"a\",\"page\":0}", "page", ACCEPTED));
    violations.add(new Violation("{\"id\":\"a\"}", "id", ACCEPTED));

    RuleToolTesting.assertViolations(client, token, TOOL, violations);
    assertThat(adminApi.requestsOf(subject)).as("no violation reaches the Admin API").isEmpty();

    String longest = "A-z_0-9".repeat(18) + "ab";
    assertThat(longest).hasSize(128);
    adminApi
        .subject(subject)
        .serveFor("GET", PATH + longest, "rule.found.user")
        .serveFor("GET", PATH + "a?ruleSetId=" + "s".repeat(128), "rule.found.user");
    assertThat(call(token, "{\"ruleId\":\"" + longest + "\"}").toolError()).isFalse();
    assertThat(
            call(token, "{\"ruleId\":\"a\",\"ruleSetId\":\"" + "s".repeat(128) + "\"}").toolError())
        .isFalse();
    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).hasSize(2);
    assertThat(requests.get(0).path()).isEqualTo(PATH + longest);
    assertThat(requests.get(1).rawQuery()).isEqualTo("ruleSetId=" + "s".repeat(128));
  }

  @Test
  void theRuleIdExportIsRefusedBecauseTheAdminApiAnswersItWithEveryRule() {
    String subject = "get-rule-export";
    adminApi
        .subject(subject)
        .serveFor("GET", PATH + "Export", "rule.found.user")
        .serveFor("GET", PATH + "exports", "rule.found.user");
    String token = issuer.mint(subject);

    RuleToolTesting.assertViolations(
        client,
        token,
        TOOL,
        List.of(
            new Violation("{\"ruleId\":\"export\"}", "ruleId", EXPORT_RULE),
            new Violation(
                "{\"ruleId\":\"export\",\"ruleSetId\":\"files\"}", "ruleId", EXPORT_RULE)));
    assertThat(adminApi.requestsOf(subject)).isEmpty();

    assertThat(call(token, "{\"ruleId\":\"Export\"}").toolError()).isFalse();
    assertThat(call(token, "{\"ruleId\":\"exports\"}").toolError()).isFalse();
  }

  @Test
  void idsThatTheAdminApiAnswersBadlyAreRefusedByThisServer() {
    String subject = "get-rule-captured-input";
    String token = issuer.mint(subject);
    Map<String, String> captures = new LinkedHashMap<>();
    captures.put("rule.id-semicolon.user", "a;b");
    captures.put("rule.id-encoded-semicolon.user", "a;b");
    captures.put("rule.id-percent.user", "100%");
    captures.put("rule.id-dotdot-raw.user", "../me");
    captures.put("rule.id-encoded-dotdot.user", "../me");
    captures.put("rule.id-encoded-slash.user", "a/b");
    captures.put("rule.id-unicode.user", "\ud55c\uae00");
    captures.put("rule.id-with-space.user", "no such rule");
    List<Integer> answersOfTheAdminApi = new ArrayList<>();

    captures.forEach(
        (fixture, id) -> {
          adminApi.subject(subject).serve(fixture);
          answersOfTheAdminApi.add(Fixtures.load(fixture).status());
          assertThat(RuleToolTesting.lastPathSegmentOf(fixture, PATH))
              .as("the id that the capture %s was taken for", fixture)
              .isEqualTo(id);
          ObjectNode arguments = McpTestClient.JSON.createObjectNode().put("ruleId", id);

          Reply reply = call(token, arguments.toString());

          JsonNode error = ToolAssertions.assertToolError(reply, "invalid_argument");
          assertThat(error.path("argument").asString()).as(fixture).isEqualTo("ruleId");
          assertThat(error.path("message").asString())
              .as(fixture)
              .isEqualTo(RuleToolTesting.RULE_ID_RULE);
          ToolAssertions.assertNoLeak(reply);
        });

    Fixtures.Fixture blank = Fixtures.load("rule.ruleset-blank.user");
    assertThat(blank.query()).isEqualTo("ruleSetId=");
    adminApi.subject(subject).serve("rule.ruleset-blank.user");
    Reply reply = call(token, "{\"ruleId\":\"checkout-api-per-user\",\"ruleSetId\":\"\"}");
    JsonNode error = ToolAssertions.assertToolError(reply, "invalid_argument");
    assertThat(error.path("argument").asString()).isEqualTo("ruleSetId");
    assertThat(error.path("message").asString()).isEqualTo("ruleSetId must not be empty.");

    assertThat(answersOfTheAdminApi)
        .as("the Admin API itself answers these paths with 401, with a page of markup or 404")
        .containsExactly(401, 401, 401, 401, 400, 400, 404, 404);
    assertThat(blank.status()).isEqualTo(400);
    assertThat(adminApi.requestsOf(subject)).isEmpty();
  }

  @Test
  void everyOutcomeOfTheAdminApiBecomesTheToolErrorOfTheMapping() {
    UpstreamOutcomeChecks.assertEveryOutcome(
        "get-rule-outcomes", token -> call(token, PER_USER), AdminEndpoint.RULE);
  }

  @Test
  void theCapturedRefusalsAndOutagesOfThisEndpointBecomeTheirToolErrors() {
    String subject = "get-rule-captured-errors";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);

    script.serve("menu-gate.2-rules-off.rule.user");
    assertError(call(token, PER_USER_SCOPED), "access_denied", UpstreamOutcomeChecks.MENU_OFF);
    script.serve("menu-gate.3-both-off.rule.user");
    assertError(call(token, PER_USER_SCOPED), "access_denied", UpstreamOutcomeChecks.MENU_OFF);
    script.serve("outage.mongo-stopped.rule.user");
    assertError(
        call(token, PER_USER_SCOPED),
        "backend_unavailable",
        UpstreamOutcomeChecks.STORAGE_UNAVAILABLE);
    script.serve("outage.keycloak-stopped.rule.user");
    Reply refused = call(token, PER_USER_SCOPED);
    assertError(refused, "backend_error", UpstreamOutcomeChecks.MISCONFIGURED);
    assertThat(refused.status()).as("never a 401 of this endpoint").isEqualTo(200);
    script.serve("legacy-unassigned.rule-by-id.user");
    Reply broken = call(token, "{\"ruleId\":\"legacy-unassigned-rule\"}");
    assertError(broken, "backend_error", FAILED);
    ToolAssertions.assertNoLeak(broken, "Storage operation failed", "legacy-unassigned-rule");

    script.serve("menu-gate.1-overview-off.rule.user");
    Reply open = call(token, PER_USER_SCOPED);
    Golden.assertMatches(
        "fluxgate_get_rule.found", ToolAssertions.assertSuccess(client, token, TOOL, open));

    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).hasSize(6);
    RuleToolTesting.assertSentLikeCaptured(requests.get(0), "menu-gate.2-rules-off.rule.user");
    RuleToolTesting.assertSentLikeCaptured(requests.get(4), "legacy-unassigned.rule-by-id.user");
    RuleToolTesting.assertSentLikeCaptured(requests.get(5), "menu-gate.1-overview-off.rule.user");
    RuleToolTesting.assertBearerIsTheExchangedToken(subject, token);
  }

  @Test
  void aRejectionOfTheAdminApiIsPassedOnWithItsCleanedMessageOnly() {
    String subject = "get-rule-rejected";
    String token = issuer.mint(subject);
    adminApi
        .subject(subject)
        .serveFor("GET", PATH + "checkout-api-per-user?ruleSetId=x", "rule.ruleset-blank.user");

    Reply reply = call(token, "{\"ruleId\":\"checkout-api-per-user\",\"ruleSetId\":\"x\"}");

    JsonNode error =
        assertError(
            reply,
            "invalid_argument",
            UpstreamOutcomeChecks.REJECTED_PREFIX + "Invalid field 'ruleSetId': must not be empty");
    assertThat(error.has("argument")).as("the Admin API names no argument of this tool").isFalse();
    ToolAssertions.assertNoLeak(reply, "details", "/api/rules", "ruleSetId: Invalid");
    assertThat(adminApi.requestsOf(subject).get(0).rawQuery()).isEqualTo("ruleSetId=x");
  }

  @Test
  void anAnswerWithMissingOrMistypedFieldsIsAFailureOfTheAdminApi() {
    String subject = "get-rule-unusable";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);

    answer(subject, RuleToolTesting.rule("made-up-rule", "made-up-set"));
    JsonNode usable = ToolAssertions.assertSuccess(client, token, TOOL, call(token, MADE_UP));
    assertThat(usable.path("rule").path("id").asString()).isEqualTo("made-up-rule");

    for (String body :
        List.of(
            "null",
            "5",
            "\"made-up-rule\"",
            "[]",
            "{}",
            "[" + RuleToolTesting.rule("made-up-rule", "made-up-set") + "]",
            RuleToolTesting.page(
                    List.of(RuleToolTesting.rule("made-up-rule", "made-up-set")), 0, 25, 1)
                .toString())) {
      script.fault(Fault.status(200, "application/json", body));
      Reply reply = call(token, MADE_UP);
      assertThat(reply.toolErrorCode()).as("answer %s", body).isEqualTo("backend_error");
      assertError(reply, "backend_error", FAILED);
      ToolAssertions.assertNoLeak(reply, "made-up-set", "made-up-owner");
    }

    RuleToolTesting.ruleBreaks()
        .forEach(
            (name, change) -> {
              ObjectNode broken = RuleToolTesting.rule("made-up-rule", "made-up-set");
              change.accept(broken);
              answer(subject, broken);
              Reply reply = call(token, MADE_UP);
              assertThat(reply.toolErrorCode()).as(name).isEqualTo("backend_error");
              assertError(reply, "backend_error", FAILED);
              ToolAssertions.assertNoLeak(reply, "made-up-set", "made-up-owner");
            });
  }

  @Test
  void theAttributesAreReadOnlyWhenTheyAreAskedFor() {
    String subject = "get-rule-attributes-unusable";
    String token = issuer.mint(subject);

    RuleToolTesting.attributeBreaks()
        .forEach(
            (name, change) -> {
              ObjectNode rule = RuleToolTesting.rule("made-up-rule", "made-up-set");
              change.accept(rule);
              answer(subject, rule);

              Reply asked = call(token, MADE_UP_WITH_ATTRIBUTES);
              assertThat(asked.toolErrorCode()).as(name).isEqualTo("backend_error");
              assertError(asked, "backend_error", FAILED);

              Reply notAsked = call(token, MADE_UP);
              JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, notAsked);
              assertThat(payload.path("rule").has("attributes")).as(name).isFalse();
            });
  }

  @Test
  void whatTheAdminApiMayLeaveOutIsShownAsNullOrLeftOut() {
    String subject = "get-rule-optional";
    String token = issuer.mint(subject);
    List<JsonNode> shown = new ArrayList<>();

    for (ObjectNode rule : RuleToolTesting.optionalRules()) {
      answer(subject, rule);
      Reply reply = call(token, MADE_UP);
      shown.add(ToolAssertions.assertSuccess(client, token, TOOL, reply).path("rule"));
      assertThat(reply.body()).doesNotContain("made-up-person", "made-up-key", "made-up-owner");
    }

    RuleToolTesting.assertOptionalRulesShown(shown);
  }

  @Test
  void aRuleThatServicesRefuseSaysWhyAndWhatCorrectsIt() {
    String subject = "get-rule-problems";
    String token = issuer.mint(subject);
    ObjectNode rule = RuleToolTesting.rule("made-up-rule", "made-up-set");
    rule.putArray("problems")
        .add("UNNAMED_LIMITS")
        .add("TOKEN_BUCKET_TOO_LARGE")
        .add("SOMETHING\u0007_NEW");
    answer(subject, rule);

    JsonNode shown =
        ToolAssertions.assertSuccess(client, token, TOOL, call(token, MADE_UP)).path("rule");

    List<String> problems = RuleToolTesting.texts(shown.path("problems"));
    assertThat(problems).hasSize(3);
    assertThat(problems.get(0)).contains("cannot load this rule", "saving the rule again");
    assertThat(problems.get(1)).contains("cannot count this rule", "above 9007199254");
    assertThat(problems.get(2)).isEqualTo("SOMETHING _NEW");
  }

  @Test
  void operatorTextIsCleanedAndAChangedIdentifierIsMarked() {
    String subject = "get-rule-odd-text-made-up";
    String token = issuer.mint(subject);
    answer(subject, RuleToolTesting.oddRule());

    Reply reply = call(token, MADE_UP_WITH_ATTRIBUTES);

    JsonNode rule = ToolAssertions.assertSuccess(client, token, TOOL, reply).path("rule");
    RuleToolTesting.assertClean(reply.structured());
    RuleToolTesting.assertOddRuleShown(rule);
    assertThat(reply.body()).doesNotContain("made-up-deep");

    JsonNode plain =
        ToolAssertions.assertSuccess(client, token, TOOL, call(token, MADE_UP)).path("rule");
    assertThat(plain.has("attributes")).isFalse();
    assertThat(plain.has("attributesTruncated"))
        .as("nothing is said about attributes that were not asked for")
        .isFalse();
    assertThat(plain.path("idSanitized").asBoolean()).isTrue();
  }

  @Test
  void moreThanThirtyTwoTagsAreMarked() {
    String subject = "get-rule-tags";
    String token = issuer.mint(subject);
    for (int count : List.of(32, 33)) {
      ObjectNode rule = RuleToolTesting.rule("made-up-rule", "made-up-set");
      ArrayNode tags = rule.putArray("tags");
      for (int i = 0; i < count; i++) {
        tags.add("tag" + i);
      }
      answer(subject, rule);
      JsonNode shown =
          ToolAssertions.assertSuccess(client, token, TOOL, call(token, MADE_UP)).path("rule");
      assertThat(shown.path("tags")).hasSize(32);
      assertThat(shown.has("tagsTruncated")).as("%s tags", count).isEqualTo(count == 33);
    }
  }

  @Test
  void aRuleAboveTheResultLimitIsAnErrorThatNamesTheWayOut() {
    String subject = "get-rule-too-large";
    String token = issuer.mint(subject);
    ObjectNode large = RuleToolTesting.rule("made-up-rule", "made-up-set");
    ObjectNode attributes = large.putObject("attributes");
    for (int i = 0; i < 60; i++) {
      attributes.put("note-" + i, "\uac00".repeat(200));
    }
    String body = large.toString();
    assertThat(body.getBytes(StandardCharsets.UTF_8).length)
        .as("the answer itself is below the limit for answers of the Admin API")
        .isLessThan(TestEnvironment.UPSTREAM_MAX_RESPONSE_BYTES);
    adminApi.subject(subject).fault(Fault.status(200, "application/json", body));

    Reply reply = call(token, MADE_UP_WITH_ATTRIBUTES);

    assertError(reply, "backend_error", TOO_LARGE);
    assertThat(reply.body().length()).as("nothing of the large rule is sent").isLessThan(2_000);

    ToolAssertions.assertSuccess(client, token, TOOL, call(token, MADE_UP));
  }

  @Test
  void noAnswerInTimeAndABrokenConnectionCountAsUnavailable() {
    String subject = "get-rule-no-answer";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject).serve("rule.found.user");

    script.fault(Fault.reset());
    assertError(call(token, PER_USER), "backend_unavailable", UpstreamOutcomeChecks.NO_ANSWER);
    script.fault(Fault.delay(Duration.ofMillis(TestEnvironment.UPSTREAM_TIMEOUT_MILLIS + 1_500L)));
    assertError(call(token, PER_USER), "backend_unavailable", UpstreamOutcomeChecks.NO_ANSWER);

    script.fault(null);
    ToolAssertions.assertSuccess(client, token, TOOL, call(token, PER_USER));
  }

  @Test
  void aFailedExchangeIsAnsweredWithoutAnyCallToTheAdminApi() {
    String down = "get-rule-exchange-down";
    issuer.script(down, Script.of(Mode.CONNECTION_RESET));
    assertError(
        call(issuer.mint(down), PER_USER), "backend_unavailable", RuleToolTesting.SIGN_IN_DOWN);

    String admin = "get-rule-exchange-admin";
    issuer.script(admin, Script.user().withRoles("user", "admin"));
    assertError(
        call(issuer.mint(admin), PER_USER), "backend_error", UpstreamOutcomeChecks.MISCONFIGURED);

    assertThat(adminApi.requestsOf(down)).isEmpty();
    assertThat(adminApi.requestsOf(admin)).isEmpty();
  }
}
