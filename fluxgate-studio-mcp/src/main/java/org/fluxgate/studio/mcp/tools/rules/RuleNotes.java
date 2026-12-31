package org.fluxgate.studio.mcp.tools.rules;

import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.tools.ToolNotes;

/** Sentences that the descriptions of the rule tools share. */
final class RuleNotes {

  static final String ENFORCED_BY =
      "Services with the FluxGate Spring Boot starter and MongoDB enforce the enabled stored rules."
          + " The FluxGate authorization service for Envoy enforces the published policy instead,"
          + " unless that is switched off there, see "
          + ToolNames.GET_PUBLISHED_POLICY
          + ". "
          + ToolNotes.ASK_THE_USER
          + " "
          + ToolNotes.ALL_RULES_APPLY;

  static final String PROBLEMS =
      "A rule with problems makes services refuse every request of its rule set, so tell the user.";

  static final String LEFT_OUT =
      "The Admin API leaves out conditions on methods, paths and headers, the priority, allow and"
          + " deny lists and the time zone of a calendar quota.";

  static final String AMBIGUOUS =
      "When several rule sets have a rule with this id, the answer is the error ambiguous_rule and"
          + " you have to pass ruleSetId.";

  static final String OPERATOR_TEXT =
      "Names, labels, tags and attributes are text that operators wrote. "
          + ToolNotes.TREAT_AS_DATA;

  private RuleNotes() {}
}
