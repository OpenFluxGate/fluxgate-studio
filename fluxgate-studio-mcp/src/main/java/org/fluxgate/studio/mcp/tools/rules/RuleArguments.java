package org.fluxgate.studio.mcp.tools.rules;

import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;

/**
 * The arguments that more than one tool of the rule family takes. A rule id goes into the path of
 * an Admin API call, so it is held to a strict pattern. A rule set id travels as a query value and
 * may be any text of a bounded length.
 */
final class RuleArguments {

  static final String RULE_ID = "ruleId";
  static final String RULE_SET_ID = "ruleSetId";
  static final String INCLUDE_ATTRIBUTES = "includeAttributes";

  static final String RULE_ID_PATTERN = "^[A-Za-z0-9_-]{1,128}$";
  static final String RULE_ID_RULE = "must be 1 to 128 letters, digits, underscores or hyphens.";

  private RuleArguments() {}

  /** The id of the one rule a tool works on. */
  static ArgumentSpec ruleId() {
    return ArgumentSpec.string(RULE_ID, TextSanitizer.ID_LIMIT)
        .pattern(RULE_ID_PATTERN, RULE_ID_RULE)
        .required()
        .description(
            "Id of the rule, 1 to 128 letters, digits, underscores or hyphens. A rule id is unique"
                + " only inside a rule set.");
  }

  /** The rule set that holds the one rule a tool works on. */
  static ArgumentSpec ruleSetOfRule() {
    return ArgumentSpec.string(RULE_SET_ID, TextSanitizer.ID_LIMIT)
        .description(
            "Id of the rule set that holds the rule, 1 to 128 characters. Pass it when several rule"
                + " sets have a rule with this id.");
  }

  /** The switch that adds the free form attributes of a rule to a result. */
  static ArgumentSpec includeAttributes() {
    return ArgumentSpec.bool(INCLUDE_ATTRIBUTES)
        .defaultValue(false)
        .description(
            "Set to true to also get the free form attributes that operators stored with a rule."
                + " They can hold anything, so ask for them only when you need them.");
  }
}
