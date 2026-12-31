package org.fluxgate.studio.mcp.tools;

import java.util.List;

/**
 * The names of the tools of this server, in the order in which they are documented. The last two
 * prepare a change and exist only when the settings name the address of the console.
 */
public final class ToolNames {

  public static final String GET_ACCESS = "fluxgate_get_access";
  public static final String LIST_RULE_SETS = "fluxgate_list_rule_sets";
  public static final String LIST_RULES = "fluxgate_list_rules";
  public static final String GET_RULE = "fluxgate_get_rule";
  public static final String SIMULATE_RULE = "fluxgate_simulate_rule";
  public static final String GET_TRAFFIC = "fluxgate_get_traffic";
  public static final String LIST_TOP_REJECTED = "fluxgate_list_top_rejected";
  public static final String GET_PUBLISHED_POLICY = "fluxgate_get_published_policy";
  public static final String LIST_POLICY_HISTORY = "fluxgate_list_policy_history";
  public static final String PREPARE_RULE_CHANGE = "fluxgate_prepare_rule_change";
  public static final String PREPARE_NEW_RULE = "fluxgate_prepare_new_rule";

  public static final List<String> ALL =
      List.of(
          GET_ACCESS,
          LIST_RULE_SETS,
          LIST_RULES,
          GET_RULE,
          SIMULATE_RULE,
          GET_TRAFFIC,
          LIST_TOP_REJECTED,
          GET_PUBLISHED_POLICY,
          LIST_POLICY_HISTORY,
          PREPARE_RULE_CHANGE,
          PREPARE_NEW_RULE);

  private ToolNames() {}
}
