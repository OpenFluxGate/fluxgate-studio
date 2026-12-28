package org.fluxgate.studio.mcp.tools.policy;

import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.upstream.PolicyClient;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The rules of a published policy as a result shows them, as a schema fragment and as the writer
 * that puts them into a payload. A published rule is the rule as it was handed in for publication.
 * It is shown without its attributes, without tags and without its own rule set id. The words that
 * FluxGate takes from a fixed set today are declared as plain strings, so that a new word of a
 * later version does not break the tool.
 */
final class PublishedPolicyRules {

  private PublishedPolicyRules() {}

  /** The schema of the list of published rules. */
  static Map<String, Object> schema() {
    return Schemas.array(
        "The rules of the published policy with their limits. Only present when includeRules is"
            + " true.",
        rule());
  }

  private static Map<String, Object> rule() {
    return Schemas.object(
        Schemas.properties(
            "id",
            Schemas.string(
                "Id of the rule. It can hold a dot, and such an id is no valid ruleId of the other"
                    + " tools."),
            "idSanitized",
            Schemas.bool(
                "Only present, and then true, when the shown id was changed by cleaning. Such an"
                    + " id cannot be used as an input."),
            "name",
            Schemas.nullable(
                Schemas.string(
                    "Display name of the rule. Null when the publication carried none.")),
            "enabled",
            Schemas.nullable(
                Schemas.bool(
                    "Whether the rule is switched on in the published policy. Null when the"
                        + " publication did not say, and FluxGate then treats the rule as switched"
                        + " on.")),
            "scope",
            Schemas.string(
                "What the limit is counted for, for example GLOBAL, PER_API_KEY, PER_USER, PER_IP"
                    + " or CUSTOM."),
            "keyStrategyId",
            Schemas.string(
                "Name of the key strategy of the rule. The scope decides what the limit is counted"
                    + " for, and this name only matters for the scope CUSTOM."),
            "onLimitExceedPolicy",
            Schemas.string(
                "What happens to a request above the limit, for example REJECT_REQUEST."),
            "conditions",
            conditions(),
            "bands",
            Schemas.array("The limits of the rule.", band())),
        "id",
        "name",
        "enabled",
        "scope",
        "keyStrategyId",
        "onLimitExceedPolicy",
        "bands");
  }

  private static Map<String, Object> conditions() {
    return Schemas.object(
        "Only present when the rule does not count every request. It then counts only requests that"
            + " meet all of these conditions.",
        Schemas.properties(
            "methods",
            Schemas.array("HTTP methods, one of them has to match.", Schemas.string(null)),
            "pathPatterns",
            Schemas.array("Path patterns, one of them has to match.", Schemas.string(null)),
            "excludePathPatterns",
            Schemas.array("Path patterns, none of them may match.", Schemas.string(null)),
            "headers",
            Schemas.array(
                "Names of request headers the rule looks at. The values it asks for are not shown.",
                Schemas.string(null)),
            "conditionsTruncated",
            Schemas.bool(
                "Present and true when one of the lists has more than "
                    + PolicyClient.MAX_CONDITIONS
                    + " entries and lost the rest.")));
  }

  private static Map<String, Object> band() {
    return Schemas.object(
        Schemas.properties(
            "label",
            Schemas.nullable(Schemas.string("Label of the limit. Null when it has none.")),
            "windowSeconds",
            Schemas.integer(
                "Length of the window in seconds. It has no effect when quotaPeriod is present."),
            "capacity",
            Schemas.integer(
                "Number of requests allowed per window, or per calendar period when quotaPeriod is"
                    + " present. A TOKEN_BUCKET starts full and refills evenly, so up to twice as"
                    + " many can pass within the length of one window."),
            "algorithm",
            Schemas.nullable(
                Schemas.string(
                    "How requests are counted, for example TOKEN_BUCKET, SLIDING_WINDOW or"
                        + " FIXED_WINDOW. Null when the publication did not say, and FluxGate then"
                        + " uses TOKEN_BUCKET.")),
            "quotaPeriod",
            Schemas.string(
                "Only present for a calendar quota, for example DAILY, WEEKLY or MONTHLY. The"
                    + " counter starts again at the start of the next period in the zone"
                    + " quotaZone."),
            "quotaZone",
            Schemas.string("Time zone of the calendar quota. Only present with quotaPeriod.")),
        "label",
        "windowSeconds",
        "capacity",
        "algorithm");
  }

  /** Writes the rules into the list of a result, in the order of the published policy. */
  static void write(ArrayNode target, List<PolicyClient.Rule> rules) {
    for (PolicyClient.Rule rule : rules) {
      ObjectNode element = target.addObject();
      TextSanitizer.putIdentifier(element, "id", rule.id());
      element.put("name", rule.name());
      element.put("enabled", rule.enabled());
      element.put("scope", rule.scope());
      element.put("keyStrategyId", rule.keyStrategyId());
      element.put("onLimitExceedPolicy", rule.onLimitExceedPolicy());
      if (rule.conditions() != null) {
        writeConditions(element.putObject("conditions"), rule.conditions());
      }
      ArrayNode bands = element.putArray("bands");
      for (PolicyClient.Band band : rule.bands()) {
        ObjectNode limit = bands.addObject();
        limit.put("label", band.label());
        limit.put("windowSeconds", band.windowSeconds());
        limit.put("capacity", band.capacity());
        limit.put("algorithm", band.algorithm());
        if (band.quotaPeriod() != null) {
          limit.put("quotaPeriod", band.quotaPeriod());
          limit.put("quotaZone", band.quotaZone());
        }
      }
    }
  }

  private static void writeConditions(ObjectNode target, PolicyClient.Conditions conditions) {
    writeTexts(target, "methods", conditions.methods());
    writeTexts(target, "pathPatterns", conditions.pathPatterns());
    writeTexts(target, "excludePathPatterns", conditions.excludePathPatterns());
    writeTexts(target, "headers", conditions.headers());
    if (conditions.truncated()) {
      target.put("conditionsTruncated", true);
    }
  }

  private static void writeTexts(ObjectNode target, String member, List<String> texts) {
    if (!texts.isEmpty()) {
      texts.forEach(target.putArray(member)::add);
    }
  }
}
