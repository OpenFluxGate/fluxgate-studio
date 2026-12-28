package org.fluxgate.studio.mcp.tools.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that lists stored rules, through real HTTP against the stub Admin API. It covers the
 * golden outputs for the captured pages, what goes to the Admin API, the listing of the tool, every
 * rule for its arguments, every outcome of the Admin API, answers with missing or mistyped fields,
 * the switch for attributes, the cleaning of operator text, the result size limit and the privacy
 * of the output.
 */
@StudioMcpHttpTest
class ListRulesToolHttpTest {

  private static final String TOOL = ToolNames.LIST_RULES;
  private static final String PATH = "/api/rules";
  private static final String FAILED = UpstreamOutcomeChecks.FAILED;
  private static final String ACCEPTED =
      "Unknown argument. This tool accepts: ruleSetId, page, size, includeAttributes.";
  private static final String PAGE_RULE = "page must be an integer between 0 and 10000.";
  private static final String SIZE_RULE = "size must be an integer between 1 and 100.";
  private static final String WITH_ATTRIBUTES = "{\"includeAttributes\":true}";

  @LocalServerPort private int port;

  @Autowired private StudioMcpProperties properties;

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
    assertThat(payload.path("meta").path("source").asString()).isEqualTo("GET /api/rules");
    assertThat(payload.path("meta").path("truncated").asBoolean()).isFalse();
    return payload;
  }

  // Answers every request of the subject with the given page, whatever was asked.
  private void answer(String subject, ObjectNode body) {
    adminApi.subject(subject).fault(Fault.status(200, "application/json", body.toString()));
  }

  private static ObjectNode pageOf(ObjectNode... rules) {
    return RuleToolTesting.page(List.of(rules), 0, 25, rules.length);
  }

  private static List<String> ids(JsonNode rules) {
    List<String> ids = new ArrayList<>();
    rules.forEach(rule -> ids.add(rule.path("id").asString()));
    return ids;
  }

  @Test
  void theDefaultPageHoldsTheStoredRulesWithoutTheirAttributes() {
    JsonNode payload =
        golden(
            "list-rules-default", "rules.page0-size25.user", "fluxgate_list_rules.default", "{}");

    assertThat(payload.propertyNames())
        .containsExactly("rules", "page", "size", "totalRules", "meta");
    assertThat(payload.path("rules")).hasSize(9);
    assertThat(payload.path("page").asLong()).isZero();
    assertThat(payload.path("size").asLong()).isEqualTo(25);
    assertThat(payload.path("totalRules").asLong()).isEqualTo(9);
    assertThat(ids(payload.path("rules")))
        .as("a rule id is unique only inside a rule set")
        .containsSubsequence("shared-burst-guard", "shared-burst-guard");
    for (JsonNode rule : payload.path("rules")) {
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
      for (JsonNode band : rule.path("bands")) {
        assertThat(band.propertyNames())
            .containsExactly("label", "windowSeconds", "capacity", "algorithm");
      }
    }
  }

  @Test
  void anArgumentOfJsonNullCountsAsNotGiven() {
    golden(
        "list-rules-nulls",
        "rules.page0-size25.user",
        "fluxgate_list_rules.default",
        "{\"ruleSetId\":null,\"page\":null,\"size\":null,\"includeAttributes\":null}");
    golden(
        "list-rules-explicit-defaults",
        "rules.page0-size25.user",
        "fluxgate_list_rules.default",
        "{\"page\":0,\"size\":25,\"includeAttributes\":false}");
  }

  @Test
  void theSwitchAddsTheCleanedAttributesWithoutTheirCopyOfTheTags() {
    JsonNode payload =
        golden(
            "list-rules-attributes",
            "rules.page0-size25.user",
            "fluxgate_list_rules.attributes",
            WITH_ATTRIBUTES);

    for (JsonNode rule : payload.path("rules")) {
      assertThat(rule.path("attributes").isObject())
          .as("attributes of %s", rule.path("id"))
          .isTrue();
      assertThat(rule.path("attributes").has("tags")).isFalse();
      assertThat(rule.has("attributesTruncated")).isFalse();
    }
    JsonNode perUser = payload.path("rules").path(2);
    assertThat(perUser.path("id").asString()).isEqualTo("checkout-api-per-user");
    assertThat(perUser.path("attributes").propertyNames())
        .containsExactly("owner", "tier", "contact");
    assertThat(perUser.path("attributes").path("contact").asString())
        .isEqualTo("oncall-payments@example.com");
  }

  @Test
  void pageAndSizeAreSentAsGivenAndTheBoundsOfTheSizeWork() {
    JsonNode one =
        golden(
            "list-rules-size-1", "rules.size-1.user", "fluxgate_list_rules.size-1", "{\"size\":1}");
    assertThat(one.path("rules")).hasSize(1);
    assertThat(one.path("totalRules").asLong()).isEqualTo(9);

    JsonNode hundred =
        golden(
            "list-rules-size-100",
            "rules.size-100.user",
            "fluxgate_list_rules.size-100",
            "{\"size\":100}");
    assertThat(hundred.path("rules")).hasSize(9);
    assertThat(hundred.path("size").asLong()).isEqualTo(100);

    JsonNode second =
        golden(
            "list-rules-page-1",
            "rules.page1-size2.user",
            "fluxgate_list_rules.page1-size2",
            "{\"page\":1,\"size\":2}");
    assertThat(ids(second.path("rules")))
        .containsExactly("checkout-api-per-user", "login-api-per-ip");
    assertThat(second.path("page").asLong()).isEqualTo(1);

    String subject = "list-rules-page-0";
    adminApi.subject(subject).serve("rules.page0-size2.user");
    String token = issuer.mint(subject);
    Reply reply = call(token, "{\"page\":0,\"size\":2}");
    JsonNode first = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    RuleToolTesting.assertPrivate(reply, token, false);
    RuleToolTesting.assertSentLikeCaptured(
        adminApi.requestsOf(subject).get(0), "rules.page0-size2.user");
    assertThat(first.path("page").asLong()).isZero();
    assertThat(first.path("size").asLong()).isEqualTo(2);
    assertThat(first.path("totalRules").asLong()).isEqualTo(9);
    assertThat(first.path("rules")).hasSize(2);
    for (int i = 0; i < 2; i++) {
      assertThat(first.path("rules").path(i))
          .as("rule %s of the first page is rule %s of the whole list", i, i)
          .isEqualTo(hundred.path("rules").path(i));
      assertThat(second.path("rules").path(i))
          .as("rule %s of the second page is rule %s of the whole list", i, i + 2)
          .isEqualTo(hundred.path("rules").path(i + 2));
    }
  }

  @Test
  void aPageBehindTheLastOneIsAnEmptyListWithTheTotal() {
    JsonNode payload =
        golden(
            "list-rules-beyond",
            "rules.page-beyond.user",
            "fluxgate_list_rules.page-beyond",
            "{\"page\":99,\"size\":2}");

    assertThat(payload.path("rules").isArray()).isTrue();
    assertThat(payload.path("rules")).isEmpty();
    assertThat(payload.path("page").asLong()).isEqualTo(99);
    assertThat(payload.path("totalRules").asLong()).isEqualTo(9);
  }

  @Test
  void pageAndSizeOfTheResultAreTheOnesTheAdminApiReports() {
    String subject = "list-rules-echo";
    adminApi
        .subject(subject)
        .serveFor("GET", PATH + "?page=10000&size=1", "rules.page-max-int.user");
    String token = issuer.mint(subject);

    Reply reply = call(token, "{\"page\":10000,\"size\":1}");

    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    assertThat(payload.path("page").asLong())
        .as("the page of the answer, not the page that was asked for")
        .isEqualTo(2147483647L);
    assertThat(payload.path("size").asLong()).isEqualTo(1);
    assertThat(payload.path("totalRules").asLong()).isEqualTo(9);
    assertThat(payload.path("rules")).isEmpty();
    assertThat(adminApi.requestsOf(subject).get(0).rawQuery()).isEqualTo("page=10000&size=1");
  }

  @Test
  void theFilterKeepsTheRulesOfOneRuleSet() {
    JsonNode paged =
        golden(
            "list-rules-set-paged",
            "rules.ruleset-paged.user",
            "fluxgate_list_rules.ruleset-paged",
            "{\"ruleSetId\":\"checkout-api\",\"page\":0,\"size\":2}");
    assertThat(paged.path("totalRules").asLong()).isEqualTo(4);
    for (JsonNode rule : paged.path("rules")) {
      assertThat(rule.path("ruleSetId").asString()).isEqualTo("checkout-api");
    }

    JsonNode standalone =
        golden(
            "list-rules-set-default",
            "rules.ruleset-default.user",
            "fluxgate_list_rules.ruleset-default",
            "{\"ruleSetId\":\"default\"}");
    assertThat(ids(standalone.path("rules")))
        .as("a rule that was created without a rule set is in the rule set named default")
        .containsExactly("standalone-rule");

    JsonNode unknown =
        golden(
            "list-rules-set-unknown",
            "rules.ruleset-unknown-paged.user",
            "fluxgate_list_rules.ruleset-unknown",
            "{\"ruleSetId\":\"no-such-set\"}");
    assertThat(unknown.path("rules")).isEmpty();
    assertThat(unknown.path("totalRules").asLong()).isZero();
  }

  @Test
  void aRuleSetIdOfFreeTextArrivesUnchangedAtTheAdminApi() {
    JsonNode payload =
        golden(
            "list-rules-odd-set",
            "oddset.rules-by-set.user",
            "fluxgate_list_rules.odd-set",
            "{\"ruleSetId\":\"" + RuleToolTesting.ODD_SET + "\"}");
    JsonNode rule = payload.path("rules").path(0);
    assertThat(rule.path("ruleSetId").asString()).isEqualTo(RuleToolTesting.ODD_SET);
    assertThat(rule.has("idSanitized")).as("markup and punctuation are not removed").isFalse();
    Recorded sent = adminApi.requestsOf("list-rules-odd-set").get(0);
    assertThat(sent.rawQuery())
        .isEqualTo("ruleSetId=" + RuleToolTesting.ODD_SET_ENCODED + "&page=0&size=25");
    assertThat(sent.parameters())
        .containsOnlyKeys("ruleSetId", "page", "size")
        .containsEntry("ruleSetId", RuleToolTesting.ODD_SET);

    String subject = "list-rules-space-and-plus";
    adminApi.subject(subject).serve("oddset.rules-by-set-unencoded-space.user");
    String token = issuer.mint(subject);
    JsonNode spaced =
        ToolAssertions.assertSuccess(
            client, token, TOOL, call(token, "{\"ruleSetId\":\"team a\"}"));
    assertThat(spaced.path("rules")).isEmpty();
    assertError(call(token, "{\"ruleSetId\":\"team+a\"}"), "backend_error", FAILED);
    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).hasSize(2);
    assertThat(requests.get(0).rawQuery())
        .as("a space never travels as a plus sign")
        .isEqualTo("ruleSetId=team%20a&page=0&size=25");
    assertThat(requests.get(1).rawQuery())
        .as("a plus sign stays a plus sign, so the capture for the space does not answer")
        .isEqualTo("ruleSetId=team%2Ba&page=0&size=25");
    assertThat(requests.get(1).parameters()).containsEntry("ruleSetId", "team+a");
  }

  @Test
  void theAdminApiIsAskedForAPageWithTheExchangedTokenAndNothingElse() {
    String subject = "list-rules-wire";
    adminApi
        .subject(subject)
        .serve("rules.page0-size25.user", "rules.ruleset-paged.user", "rules.page1-size2.user");
    String token = issuer.mint(subject);

    assertThat(call(token, "{}").toolError()).isFalse();
    assertThat(
            call(
                    token,
                    "{\"ruleSetId\":\"checkout-api\",\"page\":0,\"size\":2,"
                        + "\"includeAttributes\":true}")
                .toolError())
        .isFalse();
    assertThat(call(token, "{\"page\":1,\"size\":2}").toolError()).isFalse();
    assertThat(call(token, "{}").toolError()).isFalse();

    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).as("every call asks the Admin API again").hasSize(4);
    for (Recorded request : requests) {
      assertThat(request.method()).isEqualTo("GET");
      assertThat(request.path()).isEqualTo(PATH);
      assertThat(request.body()).isEmpty();
      assertThat(request.contentType()).isNull();
      assertThat(request.accept()).isEqualTo("application/json");
      assertThat(request.parameters())
          .as("page and size are always sent, the switch for attributes never")
          .containsKeys("page", "size")
          .doesNotContainKeys("includeAttributes", "unassigned");
    }
    assertThat(requests.get(0).rawQuery()).isEqualTo("page=0&size=25");
    assertThat(requests.get(0).parameters()).containsOnlyKeys("page", "size");
    assertThat(requests.get(1).rawQuery()).isEqualTo("ruleSetId=checkout-api&page=0&size=2");
    assertThat(requests.get(1).parameters())
        .containsOnlyKeys("ruleSetId", "page", "size")
        .containsEntry("ruleSetId", "checkout-api")
        .containsEntry("page", "0")
        .containsEntry("size", "2");
    assertThat(requests.get(2).rawQuery()).isEqualTo("page=1&size=2");
    assertThat(requests.get(3).rawQuery()).isEqualTo("page=0&size=25");
    RuleToolTesting.assertBearerIsTheExchangedToken(subject, token);
  }

  @Test
  void theListShowsTheToolWithItsStrictSchemaTitleAndAnnotations() {
    String token = issuer.mint("list-rules-listing");
    JsonNode definition = ToolAssertions.definition(client, token, TOOL);

    assertThat(definition.path("title").asString()).isEqualTo("List stored rules");
    assertThat(definition.path("description").asString())
        .contains(
            "rate limit rules stored in FluxGate Studio, one page at a time",
            "sorted by rule id and then by rule set id",
            RuleToolTesting.ENFORCED_BY_STORED,
            RuleToolTesting.ENFORCED_BY_PUBLISHED,
            "Every enabled rule that fits a request has to let it pass",
            "A rule id is unique only inside a rule set",
            RuleToolTesting.LEFT_OUT,
            "When meta.truncated is true, ask again with a smaller size or without"
                + " includeAttributes",
            "Names, labels, tags and attributes are text that operators wrote");
    String expected =
        "{\"type\":\"object\",\"properties\":{"
            + "\"ruleSetId\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128,"
            + "\"description\":\"Id of a rule set, 1 to 128 characters. Only the rules of this"
            + " rule set are listed. Leave it out to list the rules of every rule set.\"},"
            + "\"page\":{\"type\":\"integer\",\"minimum\":0,\"maximum\":10000,\"default\":0,"
            + "\"description\":\"Zero based index of the page, from 0 to 10000. A page behind the"
            + " last one is empty.\"},"
            + "\"size\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":100,\"default\":25,"
            + "\"description\":\"Number of rules on a page, from 1 to 100.\"},"
            + "\"includeAttributes\":{\"type\":\"boolean\",\"default\":false,"
            + "\"description\":\"Set to true to also get the free form attributes that operators"
            + " stored with a rule. They can hold anything, so ask for them only when you need"
            + " them.\"}},"
            + "\"additionalProperties\":false}";
    assertThat(definition.path("inputSchema")).isEqualTo(McpTestClient.JSON.readTree(expected));
    assertThat(definition.path("inputSchema").path("properties").propertyNames())
        .containsExactly("ruleSetId", "page", "size", "includeAttributes");
    assertThat(definition.path("inputSchema").has("required")).isFalse();
    assertThat(definition.path("annotations"))
        .isEqualTo(McpTestClient.JSON.readTree("{\"readOnlyHint\":true,\"openWorldHint\":false}"));

    JsonNode output = definition.path("outputSchema");
    assertThat(output.path("type").asString()).isEqualTo("object");
    assertThat(output.has("additionalProperties")).isFalse();
    assertThat(output.path("properties").propertyNames())
        .containsExactly("rules", "page", "size", "totalRules", "meta");
    assertThat(RuleToolTesting.texts(output.path("required")))
        .containsExactly("rules", "page", "size", "totalRules", "meta");
    for (String number : List.of("page", "size", "totalRules")) {
      assertThat(output.path("properties").path(number).path("type").asString())
          .as(number)
          .isEqualTo("integer");
    }
    assertThat(output.path("properties").path("rules").path("type").asString()).isEqualTo("array");
    RuleToolTesting.assertRuleSchema(output.path("properties").path("rules").path("items"));
    assertThat(RuleToolTesting.texts(output.path("properties").path("meta").path("required")))
        .containsExactly("source", "fetchedAt", "truncated");
    assertThat(output.path("properties").path("meta").path("properties").has("range"))
        .as("a list of rules has no time range")
        .isFalse();
  }

  @Test
  void everyRuleForAnArgumentIsCheckedBeforeTheAdminApiIsAsked() {
    String subject = "list-rules-arguments";
    adminApi.subject(subject).serveAnyQuery("GET", PATH, "rules.page0-size25.user");
    String token = issuer.mint(subject);
    String noControl = "ruleSetId must not contain control or invisible characters.";
    String flagRule = "includeAttributes must be true or false.";

    RuleToolTesting.assertViolations(
        client,
        token,
        TOOL,
        List.of(
            new Violation("{\"unassigned\":true}", "unassigned", ACCEPTED),
            new Violation("{\"limit\":5}", "limit", ACCEPTED),
            new Violation("{\"ruleId\":\"checkout-api-per-user\"}", "ruleId", ACCEPTED),
            new Violation("{\"ruleSetId\":\"\"}", "ruleSetId", "ruleSetId must not be empty."),
            new Violation(
                "{\"ruleSetId\":\"" + "s".repeat(129) + "\"}",
                "ruleSetId",
                RuleToolTesting.RULE_SET_ID_TOO_LONG),
            new Violation("{\"ruleSetId\":\" \"}", "ruleSetId", "ruleSetId must not be blank."),
            new Violation("{\"ruleSetId\":\"a\\nb\"}", "ruleSetId", noControl),
            new Violation("{\"ruleSetId\":\"a\\u0000b\"}", "ruleSetId", noControl),
            new Violation("{\"ruleSetId\":\"a\\u2028b\"}", "ruleSetId", noControl),
            new Violation("{\"ruleSetId\":5}", "ruleSetId", "ruleSetId must be a string."),
            new Violation(
                "{\"ruleSetId\":[\"checkout-api\"]}", "ruleSetId", "ruleSetId must be a string."),
            new Violation("{\"page\":-1}", "page", PAGE_RULE),
            new Violation("{\"page\":10001}", "page", PAGE_RULE),
            new Violation("{\"page\":2147483647}", "page", PAGE_RULE),
            new Violation("{\"page\":4294967296}", "page", PAGE_RULE),
            new Violation("{\"page\":18446744073709551621}", "page", PAGE_RULE),
            new Violation("{\"page\":1.5}", "page", PAGE_RULE),
            new Violation("{\"page\":\"0\"}", "page", PAGE_RULE),
            new Violation("{\"page\":true}", "page", PAGE_RULE),
            new Violation("{\"page\":[0]}", "page", PAGE_RULE),
            new Violation("{\"size\":0}", "size", SIZE_RULE),
            new Violation("{\"size\":101}", "size", SIZE_RULE),
            new Violation("{\"size\":200}", "size", SIZE_RULE),
            new Violation("{\"size\":-1}", "size", SIZE_RULE),
            new Violation("{\"size\":2.5}", "size", SIZE_RULE),
            new Violation("{\"size\":\"25\"}", "size", SIZE_RULE),
            new Violation("{\"size\":4294967321}", "size", SIZE_RULE),
            new Violation("{\"size\":18446744073709551641}", "size", SIZE_RULE),
            new Violation("{\"includeAttributes\":\"true\"}", "includeAttributes", flagRule),
            new Violation("{\"includeAttributes\":1}", "includeAttributes", flagRule),
            new Violation("{\"page\":-1,\"size\":0}", "page", PAGE_RULE),
            new Violation(
                "{\"size\":0,\"ruleSetId\":\"\"}", "ruleSetId", "ruleSetId must not be empty.")));
    assertThat(adminApi.requestsOf(subject)).as("no violation reaches the Admin API").isEmpty();

    for (String valid :
        List.of(
            "{\"page\":10000,\"size\":100}",
            "{\"page\":0,\"size\":1}",
            "{\"page\":3.0,\"size\":2.0}",
            "{\"ruleSetId\":\"" + "s".repeat(128) + "\"}")) {
      assertThat(call(token, valid).toolError()).as("valid arguments %s", valid).isFalse();
    }
    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).hasSize(4);
    assertThat(requests.get(0).rawQuery()).isEqualTo("page=10000&size=100");
    assertThat(requests.get(1).rawQuery()).isEqualTo("page=0&size=1");
    assertThat(requests.get(2).rawQuery()).isEqualTo("page=3&size=2");
    assertThat(requests.get(3).rawQuery())
        .isEqualTo("ruleSetId=" + "s".repeat(128) + "&page=0&size=25");
  }

  // The arguments that a captured request stands for, with numbers as numbers.
  private static String argumentsOf(String capturedQuery) {
    ObjectNode arguments = McpTestClient.JSON.createObjectNode();
    for (String pair : capturedQuery.split("&")) {
      String name = pair.substring(0, pair.indexOf('='));
      String value = pair.substring(pair.indexOf('=') + 1);
      if (value.matches("-?\\d+")) {
        arguments.put(name, new BigInteger(value));
      } else {
        arguments.put(name, value);
      }
    }
    return arguments.toString();
  }

  @Test
  void pagingValuesThatTheAdminApiAnswersBadlyAreRefusedByThisServer() {
    String subject = "list-rules-captured-input";
    String token = issuer.mint(subject);
    Map<String, String> captures = new LinkedHashMap<>();
    captures.put("rules.page-negative.user", "page");
    captures.put("rules.page-not-a-number.user", "page");
    captures.put("rules.page-max-int.user", "page");
    captures.put("rules.page-times-size-overflow.user", "page");
    captures.put("rules.size-0.user", "size");
    captures.put("rules.size-negative.user", "size");
    captures.put("rules.size-200.user", "size");
    captures.put("rules.size-201.user", "size");
    captures.put("rules.size-not-a-number.user", "size");
    List<Integer> answersOfTheAdminApi = new ArrayList<>();

    captures.forEach(
        (fixture, argument) -> {
          Fixtures.Fixture captured = Fixtures.load(fixture);
          adminApi.subject(subject).serve(fixture);
          answersOfTheAdminApi.add(captured.status());
          String arguments = argumentsOf(captured.query());

          Reply reply = call(token, arguments);

          JsonNode error = ToolAssertions.assertToolError(reply, "invalid_argument");
          assertThat(error.path("argument").asString()).as(arguments).isEqualTo(argument);
          assertThat(error.path("message").asString())
              .as(arguments)
              .isEqualTo(argument.equals("page") ? PAGE_RULE : SIZE_RULE);
          ToolAssertions.assertNoLeak(reply);
        });

    assertThat(answersOfTheAdminApi)
        .as("the Admin API itself answers these requests with a mix of 200, 400 and 500")
        .containsExactly(400, 500, 200, 200, 400, 400, 200, 400, 500);
    assertThat(adminApi.requestsOf(subject)).isEmpty();
  }

  @Test
  void everyOutcomeOfTheAdminApiBecomesTheToolErrorOfTheMapping() {
    UpstreamOutcomeChecks.assertEveryOutcome(
        "list-rules-outcomes", token -> call(token, "{}"), AdminEndpoint.RULES);
  }

  @Test
  void theCapturedRefusalsAndOutagesOfThisEndpointBecomeTheirToolErrors() {
    String subject = "list-rules-captured-errors";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);

    script.serve("menu-gate.2-rules-off.rules.user");
    assertError(call(token, "{}"), "access_denied", UpstreamOutcomeChecks.MENU_OFF);
    script.serve("menu-gate.3-both-off.rules.user");
    assertError(call(token, "{}"), "access_denied", UpstreamOutcomeChecks.MENU_OFF);
    script.serve("outage.mongo-stopped.rules.user");
    assertError(
        call(token, "{}"), "backend_unavailable", UpstreamOutcomeChecks.STORAGE_UNAVAILABLE);
    script.serve("outage.keycloak-stopped.rules.user");
    Reply refused = call(token, "{}");
    assertError(refused, "backend_error", UpstreamOutcomeChecks.MISCONFIGURED);
    assertThat(refused.status()).as("never a 401 of this endpoint").isEqualTo(200);
    script.serve("legacy-unassigned.rules-paged.user");
    Reply broken = call(token, "{}");
    assertError(broken, "backend_error", FAILED);
    ToolAssertions.assertNoLeak(broken, "Storage operation failed");

    script.serve("menu-gate.1-overview-off.rules.user");
    Reply open = call(token, "{}");
    Golden.assertMatches(
        "fluxgate_list_rules.default", ToolAssertions.assertSuccess(client, token, TOOL, open));

    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).hasSize(6);
    for (Recorded request : requests) {
      assertThat(request.rawQuery()).isEqualTo("page=0&size=25");
    }
    RuleToolTesting.assertBearerIsTheExchangedToken(subject, token);
  }

  @Test
  void aRejectionOfTheAdminApiIsPassedOnWithItsCleanedMessageOnly() {
    String subject = "list-rules-rejected";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);

    script.serveFor("GET", PATH + "?page=0&size=25", "rules.size-201.user");
    JsonNode size =
        assertError(
            call(token, "{}"),
            "invalid_argument",
            UpstreamOutcomeChecks.REJECTED_PREFIX
                + "Invalid field 'size': must be between 1 and 200");
    assertThat(size.has("argument")).as("the Admin API names no argument of this tool").isFalse();

    script.serveFor("GET", PATH + "?page=0&size=25", "rules.page-negative.user");
    Reply page = call(token, "{}");
    assertError(
        page,
        "invalid_argument",
        UpstreamOutcomeChecks.REJECTED_PREFIX + "Invalid field 'page': must not be negative");
    ToolAssertions.assertNoLeak(page, "details", "/api/rules", "page: Invalid");
  }

  @Test
  void theAnswerWithoutPagingIsNotTheShapeThisToolExpects() {
    String subject = "list-rules-plain-array";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);

    script.serveFor("GET", PATH + "?page=0&size=25", "rules.default.user");
    Reply everything = call(token, "{}");
    assertError(everything, "backend_error", FAILED);
    ToolAssertions.assertNoLeak(
        everything, "checkout-api-per-user", "oncall-payments@example.com", "Checkout per user");

    script.serveFor(
        "GET", PATH + "?ruleSetId=no-such-set&page=0&size=25", "rules.ruleset-unknown.user");
    assertError(call(token, "{\"ruleSetId\":\"no-such-set\"}"), "backend_error", FAILED);
    assertThat(adminApi.requestsOf(subject)).hasSize(2);
  }

  @Test
  void anAnswerWithMissingOrMistypedFieldsIsAFailureOfTheAdminApi() {
    String subject = "list-rules-unusable";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject);
    ObjectNode good = RuleToolTesting.rule("made-up-rule", "made-up-set");

    answer(subject, pageOf(good));
    JsonNode usable = ToolAssertions.assertSuccess(client, token, TOOL, call(token, "{}"));
    assertThat(ids(usable.path("rules"))).containsExactly("made-up-rule");

    for (String body :
        List.of(
            "null",
            "5",
            "\"rules\"",
            "{}",
            "[" + good + "]",
            "{\"content\":[],\"page\":0,\"size\":25}",
            "{\"content\":[],\"page\":0,\"totalElements\":0}",
            "{\"content\":[],\"size\":25,\"totalElements\":0}",
            "{\"page\":0,\"size\":25,\"totalElements\":0}",
            "{\"content\":null,\"page\":0,\"size\":25,\"totalElements\":0}",
            "{\"content\":{},\"page\":0,\"size\":25,\"totalElements\":0}",
            "{\"content\":\"none\",\"page\":0,\"size\":25,\"totalElements\":0}",
            "{\"content\":[\"made-up-rule\"],\"page\":0,\"size\":25,\"totalElements\":1}",
            "{\"content\":[null],\"page\":0,\"size\":25,\"totalElements\":1}",
            "{\"content\":[[]],\"page\":0,\"size\":25,\"totalElements\":1}",
            "{\"content\":[],\"page\":\"0\",\"size\":25,\"totalElements\":0}",
            "{\"content\":[],\"page\":0.5,\"size\":25,\"totalElements\":0}",
            "{\"content\":[],\"page\":0,\"size\":null,\"totalElements\":0}",
            "{\"content\":[],\"page\":0,\"size\":true,\"totalElements\":0}",
            "{\"content\":[],\"page\":0,\"size\":25,\"totalElements\":\"9\"}",
            "{\"content\":[],\"page\":0,\"size\":25,\"totalElements\":18446744073709551621}")) {
      script.fault(Fault.status(200, "application/json", body));
      Reply reply = call(token, "{}");
      assertThat(reply.toolErrorCode()).as("answer %s", body).isEqualTo("backend_error");
      assertError(reply, "backend_error", FAILED);
      ToolAssertions.assertNoLeak(reply, "made-up");
    }

    RuleToolTesting.ruleBreaks()
        .forEach(
            (name, change) -> {
              ObjectNode broken = RuleToolTesting.rule("made-up-broken", "made-up-set");
              change.accept(broken);
              answer(subject, pageOf(good, broken));
              Reply reply = call(token, "{}");
              assertThat(reply.toolErrorCode()).as(name).isEqualTo("backend_error");
              assertError(reply, "backend_error", FAILED);
              ToolAssertions.assertNoLeak(reply, "made-up");
            });
  }

  @Test
  void theAttributesAreReadOnlyWhenTheyAreAskedFor() {
    String subject = "list-rules-attributes-unusable";
    String token = issuer.mint(subject);
    RuleToolTesting.attributeBreaks()
        .forEach(
            (name, change) -> {
              ObjectNode rule = RuleToolTesting.rule("made-up-rule", "made-up-set");
              change.accept(rule);
              answer(subject, pageOf(rule));

              Reply asked = call(token, WITH_ATTRIBUTES);
              assertThat(asked.toolErrorCode()).as(name).isEqualTo("backend_error");
              assertError(asked, "backend_error", FAILED);

              Reply notAsked = call(token, "{}");
              JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, notAsked);
              assertThat(payload.path("rules").path(0).has("attributes")).as(name).isFalse();
            });
  }

  @Test
  void whatTheAdminApiMayLeaveOutIsShownAsNullOrLeftOut() {
    String subject = "list-rules-optional";
    String token = issuer.mint(subject);
    answer(subject, pageOf(RuleToolTesting.optionalRules().toArray(ObjectNode[]::new)));

    Reply reply = call(token, "{}");

    List<JsonNode> rules = new ArrayList<>();
    ToolAssertions.assertSuccess(client, token, TOOL, reply).path("rules").forEach(rules::add);
    RuleToolTesting.assertOptionalRulesShown(rules);
    assertThat(reply.body()).doesNotContain("made-up-person", "made-up-key", "made-up-owner");
  }

  @Test
  void operatorTextIsCleanedAndAChangedIdentifierIsMarked() {
    String subject = "list-rules-odd-text";
    String token = issuer.mint(subject);
    ObjectNode onlyTheRuleSet = RuleToolTesting.rule("plain-id", "set\u200bid");
    ObjectNode clean = RuleToolTesting.rule("plain-id", "plain-set");
    answer(subject, pageOf(RuleToolTesting.oddRule(), onlyTheRuleSet, clean));

    Reply reply = call(token, WITH_ATTRIBUTES);

    JsonNode rules = ToolAssertions.assertSuccess(client, token, TOOL, reply).path("rules");
    RuleToolTesting.assertClean(reply.structured());
    RuleToolTesting.assertOddRuleShown(rules.path(0));
    assertThat(reply.body()).doesNotContain("made-up-deep");
    assertThat(rules.path(1).path("id").asString()).isEqualTo("plain-id");
    assertThat(rules.path(1).path("ruleSetId").asString()).isEqualTo("set id");
    assertThat(rules.path(1).path("idSanitized").asBoolean()).isTrue();
    assertThat(rules.path(2).has("idSanitized")).isFalse();
    assertThat(rules.path(2).has("attributesTruncated")).isFalse();

    JsonNode plain =
        ToolAssertions.assertSuccess(client, token, TOOL, call(token, "{}")).path("rules").path(0);
    assertThat(plain.has("attributes")).isFalse();
    assertThat(plain.has("attributesTruncated"))
        .as("nothing is said about attributes that were not asked for")
        .isFalse();
    assertThat(plain.path("idSanitized").asBoolean()).isTrue();
  }

  @Test
  void aPageAboveTheResultLimitLosesRulesFromItsEnd() {
    String subject = "list-rules-too-large";
    String token = issuer.mint(subject);
    int limit = properties.limits().maxResultBytes();
    List<ObjectNode> many = new ArrayList<>();
    for (int i = 0; i < 100; i++) {
      ObjectNode rule = RuleToolTesting.rule(String.format("made-up-%03d", i), "made-up-set");
      rule.put("name", "n".repeat(190));
      many.add(rule);
    }
    String body = RuleToolTesting.page(many, 0, 100, 250).toString();
    assertThat(body.getBytes(StandardCharsets.UTF_8).length)
        .as("the answer itself is below the limit for answers of the Admin API")
        .isLessThan(TestEnvironment.UPSTREAM_MAX_RESPONSE_BYTES);
    adminApi.subject(subject).fault(Fault.status(200, "application/json", body));

    Reply reply = call(token, "{\"size\":100}");

    JsonNode payload = ToolAssertions.assertSuccess(client, token, TOOL, reply);
    JsonNode rules = payload.path("rules");
    int textBytes = reply.text().getBytes(StandardCharsets.UTF_8).length;
    assertThat(payload.path("meta").path("truncated").asBoolean()).isTrue();
    assertThat(rules.size()).isPositive().isLessThan(100);
    assertThat(textBytes).isLessThanOrEqualTo(limit);
    int ruleBytes = rules.path(0).toString().getBytes(StandardCharsets.UTF_8).length;
    assertThat(limit - textBytes)
        .as("one more rule of %s bytes and its comma would not fit", ruleBytes)
        .isLessThan(ruleBytes + 1);
    for (int i = 0; i < rules.size(); i++) {
      assertThat(rules.path(i).path("id").asString()).isEqualTo(String.format("made-up-%03d", i));
    }
    assertThat(payload.path("size").asLong()).as("the size of a full page").isEqualTo(100);
    assertThat(payload.path("totalRules").asLong()).isEqualTo(250);

    adminApi
        .subject(subject)
        .fault(
            Fault.status(
                200,
                "application/json",
                RuleToolTesting.page(many.subList(0, 10), 0, 10, 250).toString()));
    JsonNode whole =
        ToolAssertions.assertSuccess(client, token, TOOL, call(token, "{\"size\":10}"));
    assertThat(whole.path("meta").path("truncated").asBoolean())
        .as("more rules on later pages are no truncation")
        .isFalse();
    assertThat(whole.path("rules")).hasSize(10);
  }

  @Test
  void noAnswerInTimeAndABrokenConnectionCountAsUnavailable() {
    String subject = "list-rules-no-answer";
    String token = issuer.mint(subject);
    StubAdminApi.Script script = adminApi.subject(subject).serve("rules.page0-size25.user");

    script.fault(Fault.reset());
    assertError(call(token, "{}"), "backend_unavailable", UpstreamOutcomeChecks.NO_ANSWER);
    script.fault(Fault.delay(Duration.ofMillis(TestEnvironment.UPSTREAM_TIMEOUT_MILLIS + 1_500L)));
    assertError(call(token, "{}"), "backend_unavailable", UpstreamOutcomeChecks.NO_ANSWER);

    script.fault(null);
    ToolAssertions.assertSuccess(client, token, TOOL, call(token, "{}"));
  }

  @Test
  void aFailedExchangeIsAnsweredWithoutAnyCallToTheAdminApi() {
    String down = "list-rules-exchange-down";
    issuer.script(down, Script.of(Mode.CONNECTION_RESET));
    assertError(call(issuer.mint(down), "{}"), "backend_unavailable", RuleToolTesting.SIGN_IN_DOWN);

    String admin = "list-rules-exchange-admin";
    issuer.script(admin, Script.user().withRoles("user", "admin"));
    assertError(
        call(issuer.mint(admin), "{}"), "backend_error", UpstreamOutcomeChecks.MISCONFIGURED);

    assertThat(adminApi.requestsOf(down)).isEmpty();
    assertThat(adminApi.requestsOf(admin)).isEmpty();
  }
}
