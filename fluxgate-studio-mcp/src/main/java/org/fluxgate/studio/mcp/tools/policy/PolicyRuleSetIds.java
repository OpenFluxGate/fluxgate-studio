package org.fluxgate.studio.mcp.tools.policy;

import java.util.regex.Pattern;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ToolCall;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.fluxgate.studio.mcp.tools.ToolNames;

/**
 * The rule set id of the two policy tools. It becomes part of a path of the Admin API, so it is
 * checked in two steps. The argument check refuses what is no usable text at all. After that an id
 * with any character outside the ones a published policy can have is answered as not published
 * without a call, because no policy can exist under such an id and such an id must never reach a
 * path.
 */
final class PolicyRuleSetIds {

  static final String ARGUMENT = "ruleSetId";

  private static final Pattern PUBLISHABLE = Pattern.compile("[A-Za-z0-9_.-]+");

  private PolicyRuleSetIds() {}

  /** The declaration of the argument, the same for both tools. */
  static ArgumentSpec argument() {
    return ArgumentSpec.string(ARGUMENT, TextSanitizer.ID_LIMIT)
        .required()
        .description(
            "Id of the rule set, 1 to 128 characters. The rule sets with their ids are listed by "
                + ToolNames.LIST_RULE_SETS
                + ". One that only has a published policy can be missing there, so ask the user for"
                + " its id then.");
  }

  /**
   * The rule set id of the call when a policy can exist under it. Publishing accepts only letters,
   * digits, dots, underscores and hyphens, and the two dot names cannot be addressed in a path. For
   * every other id the answer is known without asking the Admin API.
   */
  static String publishable(ToolCall call) {
    String ruleSetId = call.arguments().text(ARGUMENT);
    if (!PUBLISHABLE.matcher(ruleSetId).matches()
        || ruleSetId.equals(".")
        || ruleSetId.equals("..")) {
      throw ToolFailure.notPublished();
    }
    return ruleSetId;
  }
}
