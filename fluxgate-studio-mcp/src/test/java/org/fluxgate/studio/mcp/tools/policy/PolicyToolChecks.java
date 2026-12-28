package org.fluxgate.studio.mcp.tools.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fluxgate.studio.mcp.support.Fixtures;
import org.fluxgate.studio.mcp.support.McpTestClient;
import org.fluxgate.studio.mcp.support.McpTestClient.Reply;
import org.fluxgate.studio.mcp.support.ToolAssertions;
import org.springframework.boot.test.system.CapturedOutput;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the tests of the two policy tools share. The values that must never leave the server are
 * read from the captured answers themselves, so that no test can forget one of them. The rules for
 * the rule set id are the same for both tools and are listed here once.
 */
final class PolicyToolChecks {

  static final String EMOJI = "\ud83d\ude00";

  static final String REQUIRED = "ruleSetId is required.";
  static final String NOT_A_STRING = "ruleSetId must be a string.";
  static final String EMPTY = "ruleSetId must not be empty.";
  static final String TOO_LONG = "ruleSetId must be at most 128 characters long.";
  static final String BLANK = "ruleSetId must not be blank.";
  static final String EDGES = "ruleSetId must not start or end with white space.";
  static final String CONTROL = "ruleSetId must not contain control or invisible characters.";

  /** Names of members of a stored snapshot that no result may carry at any depth. */
  static final List<String> FORBIDDEN_MEMBERS =
      List.of(
          "_id",
          "snapshotId",
          "schemaVersion",
          "accessControl",
          "allowedIps",
          "deniedIps",
          "allowedKeys",
          "deniedKeys",
          "actor",
          "operationId",
          "digest",
          "previousSnapshotId",
          "ancestorSnapshotIds",
          "resetReason",
          "checksum",
          "attributes",
          "tags",
          "priority",
          "headerEquals",
          "headerPresent",
          "slidingWindowBuckets",
          "zoneId");

  /**
   * Texts that are valid as an argument but can never name a published policy. Publishing accepts
   * only letters, digits, dots, underscores and hyphens, and the two dot names cannot be addressed.
   */
  static final List<String> UNPUBLISHABLE_IDS =
      List.of(
          ".",
          "..",
          "checkout api",
          "checkout-api/active",
          "checkout-api/../login-api",
          "../me",
          "..%2Fme",
          "a%2Fb",
          "%2e%2e",
          "a;b",
          "checkout-api;x=1",
          "a\\b",
          "checkout-api?limit=100",
          "checkout-api#top",
          "a&b=c",
          "a+b",
          "a~b",
          "a:b",
          "a,b",
          "a@b",
          "a*b",
          "a'b",
          "a\"b",
          "<b>checkout-api</b>",
          "team a/b;c%d <x>&?#",
          "\ud55c\uae00",
          "checkout-\u00e9",
          "a\u00a0b",
          "\uff43heckout-api",
          EMOJI.repeat(128));

  /** One violation of an argument rule, with the arguments as the JSON text that is sent. */
  record Violation(String arguments, String argument, String message) {}

  private PolicyToolChecks() {}

  /** Every way the rule set id can break the argument rules. Both tools answer them the same. */
  static List<Violation> ruleSetIdViolations() {
    List<Violation> violations = new ArrayList<>();
    violations.add(new Violation("{}", "ruleSetId", REQUIRED));
    violations.add(new Violation("{\"ruleSetId\":null}", "ruleSetId", REQUIRED));
    violations.add(new Violation("{\"ruleSetId\":5}", "ruleSetId", NOT_A_STRING));
    violations.add(new Violation("{\"ruleSetId\":true}", "ruleSetId", NOT_A_STRING));
    violations.add(new Violation("{\"ruleSetId\":[\"checkout-api\"]}", "ruleSetId", NOT_A_STRING));
    violations.add(
        new Violation("{\"ruleSetId\":{\"id\":\"checkout-api\"}}", "ruleSetId", NOT_A_STRING));
    violations.add(new Violation("{\"ruleSetId\":\"\"}", "ruleSetId", EMPTY));
    violations.add(
        new Violation("{\"ruleSetId\":\"" + "a".repeat(129) + "\"}", "ruleSetId", TOO_LONG));
    violations.add(
        new Violation("{\"ruleSetId\":\"" + EMOJI.repeat(129) + "\"}", "ruleSetId", TOO_LONG));
    violations.add(new Violation("{\"ruleSetId\":\"  \"}", "ruleSetId", BLANK));
    for (String text :
        List.of(" checkout-api", "checkout-api ", "checkout-api\\r\\n", "\\tcheckout-api")) {
      violations.add(new Violation("{\"ruleSetId\":\"" + text + "\"}", "ruleSetId", EDGES));
    }
    for (String text :
        List.of(
            "checkout\\napi",
            "a\\u200bb",
            "a\\u0000b",
            "a\\u001bb",
            "a\\u007fb",
            "a\\u0085b",
            "a\\u2028b",
            "a\\u2029b")) {
      violations.add(new Violation("{\"ruleSetId\":\"" + text + "\"}", "ruleSetId", CONTROL));
    }
    return violations;
  }

  /** The stored expectation of a case, as a tree that a test may change. */
  static ObjectNode golden(String name) {
    try (InputStream in = PolicyToolChecks.class.getResourceAsStream("/golden/" + name + ".json")) {
      assertThat(in).as("golden file %s", name).isNotNull();
      return (ObjectNode) McpTestClient.JSON.readTree(in.readAllBytes());
    } catch (IOException e) {
      throw new IllegalStateException("The golden file " + name + " cannot be read", e);
    }
  }

  /** The body of a captured answer as text, to embed it into a scripted answer. */
  static String bodyOf(String fixtureName) {
    return new String(Fixtures.load(fixtureName).body(), StandardCharsets.UTF_8);
  }

  /**
   * Every value of the named captures that must stay inside the server. These are the publisher,
   * every entry of the allow and deny lists, the reason of a counter reset, the two check values,
   * every storage id, the operation id and every text value of a rule attribute.
   */
  static List<String> sensitiveValues(String... fixtureNames) {
    Set<String> values = new LinkedHashSet<>();
    for (String name : fixtureNames) {
      JsonNode root = Fixtures.load(name).json();
      if (root.isArray()) {
        root.forEach(snapshot -> collectSensitive(snapshot, values));
      } else {
        collectSensitive(root, values);
      }
    }
    assertThat(values).as("sensitive values of %s", List.of(fixtureNames)).isNotEmpty();
    return List.copyOf(values);
  }

  private static void collectSensitive(JsonNode snapshot, Set<String> values) {
    for (String field :
        List.of(
            "_id",
            "snapshotId",
            "previousSnapshotId",
            "actor",
            "operationId",
            "digest",
            "checksum",
            "resetReason")) {
      if (snapshot.path(field).isString()) {
        values.add(snapshot.path(field).asString());
      }
    }
    snapshot.path("ancestorSnapshotIds").forEach(id -> values.add(id.asString()));
    for (JsonNode list : snapshot.path("accessControl")) {
      list.forEach(entry -> values.add(entry.asString()));
    }
    for (JsonNode rule : snapshot.path("rules")) {
      for (Map.Entry<String, JsonNode> attribute : rule.path("attributes").properties()) {
        if (attribute.getValue().isString()) {
          values.add(attribute.getValue().asString());
        }
      }
    }
  }

  /** The tags of the rules in the named captures, each one as a quoted JSON text. */
  static List<String> quotedTags(String... fixtureNames) {
    Set<String> tags = new LinkedHashSet<>();
    for (String name : fixtureNames) {
      JsonNode root = Fixtures.load(name).json();
      Iterable<JsonNode> snapshots = root.isArray() ? root : List.of(root);
      for (JsonNode snapshot : snapshots) {
        for (JsonNode rule : snapshot.path("rules")) {
          rule.path("attributes")
              .path("tags")
              .forEach(tag -> tags.add("\"" + tag.asString() + "\""));
        }
      }
    }
    return List.copyOf(tags);
  }

  /**
   * Every text of the rules in the named captures and the rule set id. The list of revisions shows
   * no rule at all, so none of these texts may be in one of its answers.
   */
  static List<String> ruleTexts(String... fixtureNames) {
    Set<String> texts = new LinkedHashSet<>();
    for (String name : fixtureNames) {
      JsonNode root = Fixtures.load(name).json();
      Iterable<JsonNode> snapshots = root.isArray() ? root : List.of(root);
      for (JsonNode snapshot : snapshots) {
        addText(texts, snapshot.path("ruleSetId"));
        for (JsonNode rule : snapshot.path("rules")) {
          for (String field :
              List.of("id", "name", "scope", "keyStrategyId", "onLimitExceedPolicy")) {
            addText(texts, rule.path(field));
          }
          for (JsonNode band : rule.path("bands")) {
            addText(texts, band.path("label"));
            addText(texts, band.path("algorithm"));
          }
        }
      }
    }
    assertThat(texts).as("texts of the rules of %s", List.of(fixtureNames)).isNotEmpty();
    return List.copyOf(texts);
  }

  private static void addText(Set<String> texts, JsonNode value) {
    if (value.isString() && !value.asString().isBlank()) {
      texts.add(value.asString());
    }
  }

  /**
   * Asserts that an answer carries none of the given values anywhere, neither in its body nor in a
   * header, and that no member of a stored snapshot beyond the allowed ones shows up by name.
   */
  static void assertPrivate(Reply reply, List<String> forbiddenValues) {
    ToolAssertions.assertNoLeak(reply, forbiddenValues.toArray(String[]::new));
    assertThat(reply.text()).as("the text block").doesNotContain(forbiddenValues);
    assertThat(reply.structured().toString())
        .as("the structured content")
        .doesNotContain(forbiddenValues);
    for (String member : FORBIDDEN_MEMBERS) {
      String quoted = "\"" + member + "\"";
      assertThat(reply.text()).as("member %s in the text block", member).doesNotContain(quoted);
      assertThat(reply.body()).as("member %s in the answer", member).doesNotContain(quoted);
    }
    assertNoMember(reply.structured());
  }

  private static void assertNoMember(JsonNode node) {
    if (node.isObject()) {
      assertThat(node.propertyNames()).doesNotContainAnyElementsOf(FORBIDDEN_MEMBERS);
      node.forEach(PolicyToolChecks::assertNoMember);
    } else if (node.isArray()) {
      node.forEach(PolicyToolChecks::assertNoMember);
    }
  }

  /** Asserts that no text of a result holds a control or format character. */
  static void assertNoControlOrFormatCharacter(JsonNode node) {
    if (node.isString()) {
      assertClean(node.asString());
    } else if (node.isObject()) {
      for (Map.Entry<String, JsonNode> member : node.properties()) {
        assertClean(member.getKey());
        assertNoControlOrFormatCharacter(member.getValue());
      }
    } else if (node.isArray()) {
      node.forEach(PolicyToolChecks::assertNoControlOrFormatCharacter);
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

  /** The texts of an array of strings. */
  static List<String> texts(JsonNode array) {
    List<String> values = new ArrayList<>();
    array.forEach(element -> values.add(element.asString()));
    return values;
  }

  /** The lines of the call log for one subject, each one cut down to its pairs. */
  static List<String> callLines(CapturedOutput output, String subject) {
    List<String> lines = new ArrayList<>();
    output
        .getAll()
        .lines()
        .filter(line -> line.contains(" subject=\"" + subject + "\" "))
        .forEach(line -> lines.add(line.substring(line.indexOf("tool="))));
    return lines;
  }

  /**
   * The result that the size limit must leave of a payload that is too large. The elements of the
   * list are dropped from its end one by one until the JSON text fits, which is the slow but
   * obvious way to find what the server finds by halving. A result that is marked as cut has lost
   * at least one element. The given payload is the whole result with the time of the fetch of the
   * answer under test.
   */
  static ObjectNode cutToFit(ObjectNode whole, String list, int limit) {
    assertThat(bytes(whole)).as("the whole result is above the limit").isGreaterThan(limit);
    ObjectNode cut = whole.deepCopy();
    ((ObjectNode) cut.get("meta")).put("truncated", true);
    ArrayNode elements = (ArrayNode) cut.get(list);
    do {
      assertThat(elements.isEmpty()).as("the payload fits without any element").isFalse();
      elements.remove(elements.size() - 1);
    } while (bytes(cut) > limit);
    return cut;
  }

  /** The stored expectation of a case with the time of the fetch of an answer under test. */
  static ObjectNode goldenAt(String name, JsonNode payload) {
    ObjectNode expected = golden(name);
    ((ObjectNode) expected.get("meta"))
        .put("fetchedAt", payload.path("meta").path("fetchedAt").asString());
    return expected;
  }

  static int bytes(JsonNode payload) {
    return payload.toString().getBytes(StandardCharsets.UTF_8).length;
  }
}
