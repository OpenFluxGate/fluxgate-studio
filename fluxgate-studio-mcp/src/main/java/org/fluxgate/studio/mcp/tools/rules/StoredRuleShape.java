package org.fluxgate.studio.mcp.tools.rules;

import java.util.Map;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.upstream.RulesClient;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The shape in which the tools of the rule family show a stored rule, as a schema and as the writer
 * of one element. Both live here so that the list of rules and the single rule cannot drift apart.
 * The short words that the Admin API takes from a fixed set today, such as the scope or the
 * algorithm, are plain strings in the schema, so that a new value of the Admin API does not break a
 * tool.
 */
final class StoredRuleShape {

  static final String ID_SANITIZED_TEXT =
      "Present and true when characters were removed from id or ruleSetId, or when one of them was"
          + " cut. The shown value then cannot be used as an input.";

  /** What the short words of the Admin API mean. A word that is not listed is shown as it is. */
  private static final Map<String, String> PROBLEMS =
      Map.of(
          "UNNAMED_LIMITS",
          "Services cannot load this rule, so they refuse every request of its rule set. Several of"
              + " its limits are stored under the same placeholder name. An administrator corrects it"
              + " by saving the rule again on the rules page of Studio.",
          "TOKEN_BUCKET_TOO_LARGE",
          "Services with Redis cannot count this rule, so they refuse every request of its rule set."
              + " The capacity of a TOKEN_BUCKET times its window in seconds is above 9007199254. An"
              + " administrator corrects it on the rules page of Studio with a smaller capacity,"
              + " another algorithm or by switching the rule off.");

  private StoredRuleShape() {}

  /** The schema of one stored rule. */
  static Map<String, Object> schema() {
    return Schemas.object(
        Schemas.properties(
            "id",
            Schemas.string("Id of the rule. It is unique only inside its rule set."),
            "ruleSetId",
            Schemas.nullable(
                Schemas.string(
                    "Id of the rule set that holds the rule. Null when the rule has no rule set.")),
            "idSanitized",
            Schemas.bool(ID_SANITIZED_TEXT),
            "name",
            Schemas.string("Display name that an operator wrote."),
            "enabled",
            Schemas.bool("Whether the stored rule is switched on."),
            "problems",
            Schemas.array(
                "Only present when services refuse every request of the rule set because of the way"
                    + " this rule is stored. Each entry says why and what corrects it.",
                Schemas.string(null)),
            "scope",
            Schemas.string(
                "What the limit is counted for. Today one of GLOBAL, PER_API_KEY, PER_USER, PER_IP,"
                    + " CUSTOM."),
            "keyStrategyId",
            Schemas.string("Name of the key strategy of the rule."),
            "onLimitExceedPolicy",
            Schemas.string(
                "What happens to a request above the limit. Today REJECT_REQUEST or"
                    + " WAIT_FOR_REFILL."),
            "bands",
            Schemas.array("The limits of the rule, one for each time window.", bandSchema()),
            "tags",
            Schemas.array("Tags that operators gave the rule, at most 32.", Schemas.string(null)),
            "tagsTruncated",
            Schemas.bool("Present and true when the rule has more than 32 tags."),
            "attributes",
            Schemas.freeObject(
                "Free form attributes that operators stored with the rule, after cleaning. Only"
                    + " present when includeAttributes is true."),
            "attributesTruncated",
            Schemas.bool(
                "Present and true when attributes were left out because there were too many of them,"
                    + " they were nested too deep, or a name was empty or the same as another one"
                    + " after cleaning.")),
        "id",
        "ruleSetId",
        "name",
        "enabled",
        "scope",
        "keyStrategyId",
        "onLimitExceedPolicy",
        "bands",
        "tags");
  }

  private static Map<String, Object> bandSchema() {
    return Schemas.object(
        Schemas.properties(
            "label",
            Schemas.nullable(Schemas.string("Label that an operator gave the band, or null.")),
            "windowSeconds",
            Schemas.integer(
                "Length of the time window in seconds. It has no effect when quotaPeriod is"
                    + " present."),
            "capacity",
            Schemas.integer(
                "Number of requests that are allowed in one window, or in one calendar period when"
                    + " quotaPeriod is present. A TOKEN_BUCKET starts full and refills evenly, so up"
                    + " to twice as many can pass within the length of one window."),
            "algorithm",
            Schemas.string(
                "Algorithm of the band. Today one of TOKEN_BUCKET, SLIDING_WINDOW, FIXED_WINDOW."),
            "quotaPeriod",
            Schemas.string(
                "Calendar period of a quota band. Today one of DAILY, WEEKLY, MONTHLY. Left out for"
                    + " every other band.")),
        "label",
        "windowSeconds",
        "capacity",
        "algorithm");
  }

  /**
   * Writes one stored rule into an element of a result. The attributes are written when the client
   * read them, which it does only on request. The quota period of a band is written only when the
   * Admin API sent one.
   */
  static void write(ObjectNode element, RulesClient.Rule rule) {
    TextSanitizer.putIdentifier(element, "id", rule.id());
    TextSanitizer.putIdentifier(element, "ruleSetId", rule.ruleSetId());
    element.put("name", rule.name());
    element.put("enabled", rule.enabled());
    if (!rule.problems().isEmpty()) {
      ArrayNode problems = element.putArray("problems");
      rule.problems().forEach(problem -> problems.add(PROBLEMS.getOrDefault(problem, problem)));
    }
    element.put("scope", rule.scope());
    element.put("keyStrategyId", rule.keyStrategyId());
    element.put("onLimitExceedPolicy", rule.onLimitExceedPolicy());
    ArrayNode bands = element.putArray("bands");
    for (RulesClient.Band band : rule.bands()) {
      ObjectNode shown = bands.addObject();
      shown.put("label", band.label());
      shown.put("windowSeconds", band.windowSeconds());
      shown.put("capacity", band.capacity());
      shown.put("algorithm", band.algorithm());
      if (band.quotaPeriod() != null) {
        shown.put("quotaPeriod", band.quotaPeriod());
      }
    }
    ArrayNode tags = element.putArray("tags");
    rule.tags().forEach(tags::add);
    if (rule.tagsTruncated()) {
      element.put("tagsTruncated", true);
    }
    if (rule.attributes() != null) {
      TextSanitizer.putAttributes(element, rule.attributes());
    }
  }
}
