package org.fluxgate.studio.mcp.tools.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fluxgate.studio.mcp.support.Fixtures;
import org.fluxgate.studio.mcp.support.Fixtures.Fixture;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.StubAdminApi;
import org.fluxgate.studio.mcp.support.StubAdminApi.Recorded;
import org.fluxgate.studio.mcp.support.StubIssuer;
import org.fluxgate.studio.mcp.support.TestEnvironment;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the tests of the three rule tools share. It sends arguments exactly as a test spells them,
 * checks a list of argument violations, compares a recorded request with the captured one, builds
 * answers of the Admin API that no capture holds, and holds the privacy checks of the family.
 */
final class RuleToolTesting {

  /** The rule set id of the captures whose id is free text with markup and punctuation. */
  static final String ODD_SET = "team a/b;c%d <x>&?#";

  /** The query text that carries the odd rule set id in the captured requests. */
  static final String ODD_SET_ENCODED = "team%20a%2Fb%3Bc%25d%20%3Cx%3E%26%3F%23";

  static final String TOO_LARGE = "The result is larger than the configured limit.";
  static final String SIGN_IN_DOWN =
      "The sign in service is not available right now. Try again in a little while.";

  static final String RULE_ID_RULE =
      "ruleId must be 1 to 128 letters, digits, underscores or hyphens.";
  static final String RULE_SET_ID_TOO_LONG = "ruleSetId must be at most 128 characters long.";

  /** What the two tools for stored rules say about who enforces which rules. */
  static final String ENFORCED_BY_STORED =
      "Services with the FluxGate Spring Boot starter and MongoDB enforce the enabled stored rules.";

  static final String ENFORCED_BY_PUBLISHED =
      "The FluxGate authorization service for Envoy enforces the published policy instead, unless"
          + " that is switched off there, see fluxgate_get_published_policy.";
  static final String LEFT_OUT =
      "The Admin API leaves out conditions on methods, paths and headers";

  /** Values of the captured attributes. They may leave the server only on request. */
  private static final String[] ATTRIBUTE_VALUES = {
    "oncall-payments@example.com", "payments-platform", "gold", "identity", "free text line one"
  };

  /** One call that breaks a rule for an argument, with the answer that is expected. */
  record Violation(String arguments, String argument, String message) {}

  private RuleToolTesting() {}

  /** Calls a tool with the arguments as the JSON text spells them, so a number keeps its form. */
  static Reply call(McpTestClient client, String token, String tool, String argumentsJson) {
    ObjectNode params = McpTestClient.JSON.createObjectNode();
    params.put("name", tool);
    params.set("arguments", McpTestClient.JSON.readTree(argumentsJson));
    return client.modern(token, "tools/call", params, Map.of());
  }

  /** Every violation is answered by this server with the name of the argument. */
  static void assertViolations(
      McpTestClient client, String token, String tool, List<Violation> violations) {
    for (Violation violation : violations) {
      Reply reply = call(client, token, tool, violation.arguments());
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

  /** The body of the request that a capture was taken for, or null when it had none. */
  static String requestBodyOf(String fixtureName) {
    String file = Fixtures.FOLDER + "_meta/" + fixtureName + ".meta.json";
    try (InputStream in = RuleToolTesting.class.getResourceAsStream(file)) {
      assertThat(in).as("meta file of the fixture %s", fixtureName).isNotNull();
      JsonNode body = McpTestClient.JSON.readTree(in.readAllBytes()).path("request_body");
      return body.isString() ? body.asString() : null;
    } catch (IOException e) {
      throw new IllegalStateException("The meta file of " + fixtureName + " cannot be read", e);
    }
  }

  /** The last path segment of the request that a capture was taken for, decoded. */
  static String lastPathSegmentOf(String fixtureName, String prefix) {
    String path = Fixtures.load(fixtureName).path();
    assertThat(path).startsWith(prefix);
    return URLDecoder.decode(path.substring(prefix.length()), StandardCharsets.UTF_8);
  }

  /**
   * The request that reached the stub is spelled exactly like the request the capture was taken
   * for, with the same method, path, query text and body. So the replayed answer is the answer of
   * the real Admin API to what the tool sent.
   */
  static void assertSentLikeCaptured(Recorded request, String fixtureName) {
    Fixture captured = Fixtures.load(fixtureName);
    assertThat(request.method()).as("method for %s", fixtureName).isEqualTo(captured.method());
    assertThat(request.path()).as("path for %s", fixtureName).isEqualTo(captured.path());
    assertThat(request.rawQuery()).as("query for %s", fixtureName).isEqualTo(captured.query());
    String body = requestBodyOf(fixtureName);
    assertThat(request.body()).as("body for %s", fixtureName).isEqualTo(body == null ? "" : body);
    assertThat(request.contentType())
        .as("content type for %s", fixtureName)
        .isEqualTo(body == null ? null : "application/json");
    assertThat(request.accept()).isEqualTo("application/json");
  }

  /**
   * Every request of the subject carried the token that the exchange issued and never the token of
   * the caller. Tokens are compared through their fingerprints only.
   */
  static void assertBearerIsTheExchangedToken(String subject, String token) {
    StubIssuer issuer = TestEnvironment.issuer();
    StubAdminApi adminApi = TestEnvironment.adminApi();
    assertThat(issuer.exchangesOf(subject)).as("one exchange for one token").hasSize(1);
    String exchanged = issuer.exchangesOf(subject).get(0).issuedTokenSha256();
    List<Recorded> requests = adminApi.requestsOf(subject);
    assertThat(requests).isNotEmpty();
    for (Recorded request : requests) {
      assertThat(request.bearerSha256().equals(exchanged))
          .as("the bearer of %s %s is the exchanged token", request.method(), request.path())
          .isTrue();
      assertThat(request.bearerSha256().equals(StubIssuer.sha256(token)))
          .as("the bearer of %s %s is the token of the caller", request.method(), request.path())
          .isFalse();
      assertThat(request.headerNames()).doesNotContain("cookie", "mcp-method", "mcp-name");
    }
  }

  /**
   * What no result of a rule tool may hold. The locking token of a rule is never passed on, and
   * neither is anything of an error body. The attributes that operators stored, here a contact
   * address and an owner, appear only when the caller asked for them.
   */
  static void assertPrivate(Reply reply, String token, boolean attributesAsked) {
    assertThat(reply.text())
        .doesNotContain("\"version\"", "\"quotaPeriod\":null", "\"timestamp\"", "\"details\"");
    assertThat(reply.body().contains(token))
        .as("the answer holds the token of the caller")
        .isFalse();
    if (!attributesAsked) {
      assertThat(reply.text())
          .doesNotContain(
              "\"attributes\"",
              "\"attributesTruncated\"",
              "\"owner\"",
              "\"tier\"",
              "\"contact\"",
              "\"note\"",
              "\"nested\"");
      assertThat(reply.body()).doesNotContain(ATTRIBUTE_VALUES);
    }
    assertClean(reply.structured());
  }

  /** No text of a result holds a control character, a format character or a line separator. */
  static void assertClean(JsonNode node) {
    if (node.isString()) {
      assertCleanText(node.asString());
    } else if (node.isObject()) {
      for (Map.Entry<String, JsonNode> member : node.properties()) {
        assertCleanText(member.getKey());
        assertClean(member.getValue());
      }
    } else if (node.isArray()) {
      node.forEach(RuleToolTesting::assertClean);
    }
  }

  private static void assertCleanText(String text) {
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

  static List<String> texts(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(element -> values.add(element.asString()));
    return values;
  }

  /**
   * The schema of a stored rule as the list of tools shows it. It allows members of a later
   * version, the members that the Admin API may leave out are nullable or optional, and the short
   * words are plain strings without a closed set of values.
   */
  static void assertRuleSchema(JsonNode rule) {
    assertThat(rule.path("type").asString()).isEqualTo("object");
    assertThat(rule.has("additionalProperties")).isFalse();
    JsonNode properties = rule.path("properties");
    assertThat(properties.propertyNames())
        .containsExactly(
            "id",
            "ruleSetId",
            "idSanitized",
            "name",
            "enabled",
            "problems",
            "scope",
            "keyStrategyId",
            "onLimitExceedPolicy",
            "bands",
            "tags",
            "tagsTruncated",
            "attributes",
            "attributesTruncated");
    assertThat(texts(rule.path("required")))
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
    assertThat(texts(properties.path("ruleSetId").path("type"))).containsExactly("string", "null");
    for (String text : List.of("id", "name", "scope", "keyStrategyId", "onLimitExceedPolicy")) {
      assertThat(properties.path(text).path("type").asString()).as(text).isEqualTo("string");
      assertThat(properties.path(text).has("enum")).as("%s has a closed set", text).isFalse();
    }
    for (String flag : List.of("idSanitized", "enabled", "tagsTruncated", "attributesTruncated")) {
      assertThat(properties.path(flag).path("type").asString()).as(flag).isEqualTo("boolean");
    }
    assertThat(properties.path("idSanitized").path("description").asString())
        .as("the text names the two identifiers of a rule")
        .contains("removed from id or ruleSetId", "cannot be used as an input");
    assertThat(properties.path("tags").path("items").path("type").asString()).isEqualTo("string");
    assertThat(properties.path("attributes").path("type").asString()).isEqualTo("object");
    assertThat(properties.path("attributes").has("additionalProperties"))
        .as("attributes are free form")
        .isFalse();

    JsonNode band = properties.path("bands").path("items");
    assertThat(band.path("type").asString()).isEqualTo("object");
    assertThat(band.has("additionalProperties")).isFalse();
    assertThat(band.path("properties").propertyNames())
        .containsExactly("label", "windowSeconds", "capacity", "algorithm", "quotaPeriod");
    assertThat(texts(band.path("required")))
        .containsExactly("label", "windowSeconds", "capacity", "algorithm");
    assertThat(texts(band.path("properties").path("label").path("type")))
        .containsExactly("string", "null");
    for (String number : List.of("windowSeconds", "capacity")) {
      assertThat(band.path("properties").path(number).path("type").asString())
          .as(number)
          .isEqualTo("integer");
    }
    assertThat(band.path("properties").path("windowSeconds").path("description").asString())
        .contains("It has no effect when quotaPeriod is present.");
    for (String word : List.of("algorithm", "quotaPeriod")) {
      assertThat(band.path("properties").path(word).path("type").asString())
          .as(word)
          .isEqualTo("string");
      assertThat(band.path("properties").path(word).has("enum"))
          .as("%s has a closed set", word)
          .isFalse();
    }
  }

  /**
   * A rule as the Admin API sends it, for answers that no capture holds. It has every field of the
   * real answer, also the ones that this server must never read.
   */
  static ObjectNode rule(String id, String ruleSetId) {
    ObjectNode rule = McpTestClient.JSON.createObjectNode();
    rule.put("id", id);
    rule.put("name", "Made up rule " + id);
    rule.put("enabled", true);
    rule.put("scope", "PER_USER");
    rule.put("keyStrategyId", "userId");
    rule.put("onLimitExceedPolicy", "REJECT_REQUEST");
    rule.putArray("bands").add(band("per-minute", 60, 100));
    rule.put("ruleSetId", ruleSetId);
    rule.putArray("tags").add("made-up");
    ObjectNode attributes = rule.putObject("attributes");
    attributes.put("owner", "made-up-owner");
    attributes.putArray("tags").add("made-up");
    rule.put("version", 7);
    return rule;
  }

  /** One band of a rule as the Admin API sends it, with a quota period of JSON null. */
  static ObjectNode band(String label, long windowSeconds, long capacity) {
    ObjectNode band = McpTestClient.JSON.createObjectNode();
    band.put("windowSeconds", windowSeconds);
    band.put("capacity", capacity);
    band.put("label", label);
    band.put("algorithm", "TOKEN_BUCKET");
    band.putNull("quotaPeriod");
    return band;
  }

  static ObjectNode firstBand(ObjectNode rule) {
    return (ObjectNode) rule.path("bands").path(0);
  }

  /**
   * Ways in which a rule of an answer can miss a field or carry one of another type. Each entry
   * changes a rule that was fine before, and the tool must then report a failure of the Admin API.
   */
  static Map<String, Consumer<ObjectNode>> ruleBreaks() {
    Map<String, Consumer<ObjectNode>> breaks = new LinkedHashMap<>();
    breaks.put("no id", rule -> rule.remove("id"));
    breaks.put("id is a number", rule -> rule.put("id", 5));
    breaks.put("id is null", rule -> rule.putNull("id"));
    breaks.put("rule set id is a number", rule -> rule.put("ruleSetId", 5));
    breaks.put("rule set id is a list", rule -> rule.putArray("ruleSetId"));
    breaks.put("no name", rule -> rule.remove("name"));
    breaks.put("name is null", rule -> rule.putNull("name"));
    breaks.put("name is an object", rule -> rule.putObject("name"));
    breaks.put("no enabled", rule -> rule.remove("enabled"));
    breaks.put("enabled is a text", rule -> rule.put("enabled", "true"));
    breaks.put("enabled is null", rule -> rule.putNull("enabled"));
    breaks.put("no scope", rule -> rule.remove("scope"));
    breaks.put("scope is a number", rule -> rule.put("scope", 1));
    breaks.put("no key strategy", rule -> rule.remove("keyStrategyId"));
    breaks.put("key strategy is null", rule -> rule.putNull("keyStrategyId"));
    breaks.put("no policy", rule -> rule.remove("onLimitExceedPolicy"));
    breaks.put("policy is a flag", rule -> rule.put("onLimitExceedPolicy", true));
    breaks.put("no bands", rule -> rule.remove("bands"));
    breaks.put("bands is null", rule -> rule.putNull("bands"));
    breaks.put("bands is an object", rule -> rule.putObject("bands"));
    breaks.put("a band is a text", rule -> rule.putArray("bands").add("per-minute"));
    breaks.put("a band is null", rule -> rule.putArray("bands").addNull());
    breaks.put("no window", rule -> firstBand(rule).remove("windowSeconds"));
    breaks.put("window is a text", rule -> firstBand(rule).put("windowSeconds", "60"));
    breaks.put("window is null", rule -> firstBand(rule).putNull("windowSeconds"));
    breaks.put("no capacity", rule -> firstBand(rule).remove("capacity"));
    breaks.put("capacity has a fraction", rule -> firstBand(rule).put("capacity", 1.5));
    breaks.put(
        "capacity beyond 64 bits",
        rule -> firstBand(rule).put("capacity", new BigInteger("18446744073709551621")));
    breaks.put("label is a number", rule -> firstBand(rule).put("label", 5));
    breaks.put("no algorithm", rule -> firstBand(rule).remove("algorithm"));
    breaks.put("algorithm is null", rule -> firstBand(rule).putNull("algorithm"));
    breaks.put("algorithm is a number", rule -> firstBand(rule).put("algorithm", 3));
    breaks.put("quota period is a number", rule -> firstBand(rule).put("quotaPeriod", 7));
    breaks.put("no tags", rule -> rule.remove("tags"));
    breaks.put("tags is a text", rule -> rule.put("tags", "made-up"));
    breaks.put("a tag is a number", rule -> rule.putArray("tags").add(5));
    breaks.put("a tag is null", rule -> rule.putArray("tags").addNull());
    return breaks;
  }

  /** Ways in which the attributes of a rule can be missing or of another type. */
  static Map<String, Consumer<ObjectNode>> attributeBreaks() {
    Map<String, Consumer<ObjectNode>> breaks = new LinkedHashMap<>();
    breaks.put("no attributes", rule -> rule.remove("attributes"));
    breaks.put("attributes is null", rule -> rule.putNull("attributes"));
    breaks.put("attributes is a list", rule -> rule.putArray("attributes").add("owner"));
    breaks.put("attributes is a text", rule -> rule.put("attributes", "owner"));
    return breaks;
  }

  /**
   * Four rules that use what the Admin API may leave out or may add later. The first has a rule set
   * id and a label of JSON null, the second has neither member, the third is a calendar quota band,
   * and the fourth carries words and members that the Admin API 0.6.1 does not know.
   */
  static List<ObjectNode> optionalRules() {
    ObjectNode nulls = rule("made-up-a", "made-up-set");
    nulls.putNull("ruleSetId");
    firstBand(nulls).putNull("label");
    ObjectNode bare = rule("made-up-b", "made-up-set");
    bare.remove("ruleSetId");
    firstBand(bare).remove("label");
    firstBand(bare).remove("quotaPeriod");
    bare.putArray("tags");
    ObjectNode quota = rule("made-up-c", "made-up-set");
    firstBand(quota).put("quotaPeriod", "MONTHLY");
    firstBand(quota).put("algorithm", "FIXED_WINDOW");
    ObjectNode later = rule("made-up-d", "made-up-set");
    later.put("scope", "PER_TENANT");
    later.put("onLimitExceedPolicy", "QUEUE_REQUEST");
    firstBand(later).put("algorithm", "LEAKY_BUCKET");
    firstBand(later).put("quotaPeriod", "YEARLY");
    later.put("version", "not a number");
    later.put("createdBy", "made-up-person");
    later.putObject("accessControl").putArray("allowedKeys").add("made-up-key");
    return List.of(nulls, bare, quota, later);
  }

  /** What the four rules above look like in a result, given in the same order. */
  static void assertOptionalRulesShown(List<JsonNode> rules) {
    assertThat(rules).hasSize(4);
    for (JsonNode rule : rules.subList(0, 2)) {
      assertThat(rule.has("ruleSetId")).as("the member is there").isTrue();
      assertThat(rule.path("ruleSetId").isNull()).as("rule set id of %s", rule.path("id")).isTrue();
      assertThat(rule.has("idSanitized")).isFalse();
      assertThat(rule.path("bands").path(0).has("label")).as("the member is there").isTrue();
      assertThat(rule.path("bands").path(0).path("label").isNull()).isTrue();
      assertThat(rule.path("bands").path(0).has("quotaPeriod")).isFalse();
    }
    assertThat(rules.get(1).path("tags").isArray()).isTrue();
    assertThat(rules.get(1).path("tags")).isEmpty();
    assertThat(rules.get(2).path("bands").path(0).path("quotaPeriod").asString())
        .isEqualTo("MONTHLY");
    JsonNode later = rules.get(3);
    assertThat(later.path("scope").asString())
        .as("a word that the Admin API did not have when this tool was written is passed on")
        .isEqualTo("PER_TENANT");
    assertThat(later.path("onLimitExceedPolicy").asString()).isEqualTo("QUEUE_REQUEST");
    assertThat(later.path("bands").path(0).path("algorithm").asString()).isEqualTo("LEAKY_BUCKET");
    assertThat(later.path("bands").path(0).path("quotaPeriod").asString()).isEqualTo("YEARLY");
    for (JsonNode rule : rules) {
      assertThat(rule.toString())
          .as("members that the tools do not name are never passed on")
          .doesNotContain(
              "version",
              "createdBy",
              "made-up-person",
              "accessControl",
              "made-up-key",
              "attributes",
              "owner");
    }
  }

  /**
   * A rule whose every text holds something that must not leave the server as it is, such as
   * control characters, format characters, line separators and texts above their limits.
   */
  static ObjectNode oddRule() {
    ObjectNode odd = rule("bad\u202eid", "s".repeat(130));
    odd.put("name", "line one\nline two\u200b\u0007" + "n".repeat(300));
    odd.put("scope", "PER\u200bUSER");
    odd.put("keyStrategyId", "k".repeat(101));
    odd.put("onLimitExceedPolicy", "p".repeat(65));
    firstBand(odd).put("label", "per\u0000minute " + "l".repeat(100));
    firstBand(odd).put("algorithm", "TOKEN\tBUCKET");
    firstBand(odd).put("quotaPeriod", "DAILY\u2028");
    ArrayNode tags = odd.putArray("tags");
    tags.add("tab\there").add("t".repeat(65));
    for (int i = 0; i < 40; i++) {
      tags.add("tag" + i);
    }
    ObjectNode attributes = odd.putObject("attributes");
    attributes.putArray("tags").add("tab\there");
    attributes.put("no\u0007te", "free\ntext");
    attributes
        .putObject("level2")
        .putObject("level3")
        .putObject("level4")
        .putObject("level5")
        .put("deep", "made-up-deep");
    return odd;
  }

  /** What the odd rule looks like in a result when its attributes were asked for. */
  static void assertOddRuleShown(JsonNode shown) {
    assertClean(shown);
    assertThat(shown.path("id").asString()).isEqualTo("bad id");
    assertThat(shown.path("ruleSetId").asString()).isEqualTo("s".repeat(128) + "\u2026");
    assertThat(shown.path("idSanitized").asBoolean()).isTrue();
    assertThat(shown.path("name").asString())
        .isEqualTo("line one line two " + "n".repeat(182) + "\u2026");
    assertThat(shown.path("scope").asString()).isEqualTo("PER USER");
    assertThat(shown.path("keyStrategyId").asString()).isEqualTo("k".repeat(100) + "\u2026");
    assertThat(shown.path("onLimitExceedPolicy").asString()).isEqualTo("p".repeat(64) + "\u2026");
    JsonNode band = shown.path("bands").path(0);
    assertThat(band.path("label").asString()).isEqualTo("per minute " + "l".repeat(89) + "\u2026");
    assertThat(band.path("algorithm").asString()).isEqualTo("TOKEN BUCKET");
    assertThat(band.path("quotaPeriod").asString()).isEqualTo("DAILY");
    assertThat(texts(shown.path("tags")))
        .hasSize(32)
        .startsWith("tab here", "t".repeat(64) + "\u2026", "tag0")
        .endsWith("tag29");
    assertThat(shown.path("tagsTruncated").asBoolean()).isTrue();
    assertThat(shown.path("attributes").propertyNames()).containsExactly("no te", "level2");
    assertThat(shown.path("attributes").path("no te").asString()).isEqualTo("free text");
    JsonNode fourth = shown.path("attributes").path("level2").path("level3").path("level4");
    assertThat(fourth.isObject()).isTrue();
    assertThat(fourth.isEmpty()).as("nothing below the fourth level is kept").isTrue();
    assertThat(shown.path("attributesTruncated").asBoolean()).isTrue();
    assertThat(shown.toString()).doesNotContain("made-up-deep");
  }

  /** The page envelope of the Admin API around the given rules. */
  static ObjectNode page(List<ObjectNode> rules, long page, long size, long totalElements) {
    ObjectNode envelope = McpTestClient.JSON.createObjectNode();
    ArrayNode content = envelope.putArray("content");
    rules.forEach(content::add);
    envelope.put("page", page);
    envelope.put("size", size);
    envelope.put("totalElements", totalElements);
    return envelope;
  }

  /** An estimate as the Admin API sends it, with one band that the burst does not exceed. */
  static ObjectNode simulation(String ruleId, long requests, long seconds) {
    ObjectNode answer = McpTestClient.JSON.createObjectNode();
    answer.put("ruleId", ruleId);
    answer.put("requests", requests);
    answer.put("seconds", seconds);
    answer.put("allowed", true);
    answer.put("consumed", requests);
    answer.put("remaining", 1000 - requests);
    answer.putArray("bands").add(simulatedBand("per-minute", 1000, requests));
    return answer;
  }

  /** One band of an estimate as the Admin API sends it. */
  static ObjectNode simulatedBand(String label, long available, long requests) {
    ObjectNode band = McpTestClient.JSON.createObjectNode();
    band.put("label", label);
    band.put("windowSeconds", 60);
    band.put("capacity", 500);
    band.put("algorithm", "TOKEN_BUCKET");
    band.put("available", available);
    band.put("consumed", Math.min(requests, available));
    band.put("remaining", Math.max(0, available - requests));
    band.put("exceeded", requests > available);
    return band;
  }
}
