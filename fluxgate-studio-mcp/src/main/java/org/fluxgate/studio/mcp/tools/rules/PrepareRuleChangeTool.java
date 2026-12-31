package org.fluxgate.studio.mcp.tools.rules;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.fluxgate.studio.mcp.config.ChangesArePrepared;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ToolArguments;
import org.fluxgate.studio.mcp.tool.ToolCall;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.fluxgate.studio.mcp.tool.ToolResult;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.tools.ToolNotes;
import org.fluxgate.studio.mcp.upstream.AdminEndpoint;
import org.fluxgate.studio.mcp.upstream.Fetched;
import org.fluxgate.studio.mcp.upstream.PolicyClient;
import org.fluxgate.studio.mcp.upstream.RulesClient;
import org.fluxgate.studio.mcp.upstream.RulesClient.Band;
import org.fluxgate.studio.mcp.upstream.RulesClient.Rule;
import org.fluxgate.studio.mcp.upstream.RulesClient.RulePage;
import org.fluxgate.studio.mcp.upstream.RulesClient.VersionedRule;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that prepares a change of one stored rule. The caller names only what changes. A limit
 * that nobody names stays as it is, so a limit that the caller forgot is never lost.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(ChangesArePrepared.class)
public class PrepareRuleChangeTool {

  static final String REMOVE_WINDOWS = "removeWindows";

  private static final int RULES_PER_PAGE = 200;

  static final String TITLE = "Prepare a change of a rule";

  static final String DESCRIPTION =
      "Prepares a change of one stored rate limit rule."
          + PreparedRule.SAVES_NOTHING
          + "Name only what changes and put all changes of one rule into one call: limits sets the"
          + " number of requests for a window or adds a limit for a new window, removeWindows takes"
          + " limits away, state switches the rule on or off, name renames it. Everything else"
          + " stays as it is. Every call starts from the stored rule, so name again what an address"
          + " that nobody saved yet changes. "
          + ToolNotes.ALL_RULES_APPLY
          + " A stored rule can have conditions that are not shown here. Deleting a rule,"
          + " publishing a policy and conditions on paths, methods or headers are not possible"
          + " here. Names are text that others wrote. "
          + ToolNotes.TREAT_AS_DATA;

  static final String ALREADY_AS_WANTED =
      "The stored rule already is as wanted. There is nothing to save, so there is no address.";

  @Bean
  ToolSpec prepareRuleChangeToolSpec(
      RulesClient rules, PolicyClient policies, StudioMcpProperties properties) {
    return ToolSpec.builder(ToolNames.PREPARE_RULE_CHANGE)
        .title(TITLE)
        .description(DESCRIPTION)
        .argument(RuleArguments.ruleId())
        .argument(
            RuleArguments.ruleSetOfRule()
                .required()
                .description("Id of the rule set that holds the rule, 1 to 128 characters."))
        .argument(
            PreparedRule.limits()
                .description(
                    "The limits to set, each for its own window. 3 requests per minute are"
                        + " windowSeconds 60 and capacity 3. The capacity of a stored calendar"
                        + " quota can change too. Name its windowSeconds."))
        .argument(
            ArgumentSpec.integers(
                    REMOVE_WINDOWS, PreparedRule.MAX_LIMITS, 1, PreparedRule.MAX_WINDOW_SECONDS)
                .description("The window lengths in seconds of the limits to take away."))
        .argument(PreparedRule.state().description("Switches the rule on or off."))
        .argument(PreparedRule.name().description("The new display name of the rule."))
        .outputSchema(PreparedRule.outputSchema(true))
        .body(call -> run(rules, policies, properties.changes(), call))
        .build();
  }

  static ToolResult run(
      RulesClient rules,
      PolicyClient policies,
      StudioMcpProperties.Changes settings,
      ToolCall call) {
    ToolArguments arguments = call.arguments();
    String ruleId = arguments.text(RuleArguments.RULE_ID);
    String ruleSetId = arguments.text(RuleArguments.RULE_SET_ID);
    if (AdminEndpoint.EXPORT_PATH.equals(ruleId)) {
      throw ToolFailure.invalidArgument(RuleArguments.RULE_ID, GetRuleTool.EXPORT_RULE);
    }
    PreparedRule.requireTrimmed(RuleArguments.RULE_SET_ID, ruleSetId);
    String name = arguments.text(PreparedRule.NAME);
    if (name != null) {
      PreparedRule.requireTrimmed(PreparedRule.NAME, name);
    }
    Fetched<VersionedRule> fetched = rules.versionedRule(call.upstreamToken(), ruleId, ruleSetId);
    VersionedRule stored = fetched.value();
    Rule rule = stored.rule();
    PreparedRule.requireSavable(rule.bands());
    Map<Long, ToolArguments> named = PreparedRule.limitsByWindow(arguments);
    List<Band> limits = changed(rule.bands(), named, arguments.integers(REMOVE_WINDOWS));
    String state = arguments.text(PreparedRule.STATE);
    boolean enabled = state == null ? rule.enabled() : PreparedRule.ON.equals(state);
    if (enabled && settings.checkRedisLimits()) {
      PreparedRule.requireCountable(limits, named.keySet());
    }

    ReviewAddress address =
        ReviewAddress.ofChange(settings.consoleUrl())
            .with("rule", ruleId)
            .with("set", ruleSetId)
            .with("version", String.valueOf(stored.version()));
    address.change(
        PreparedRule.STATE, PreparedRule.onOrOff(enabled), PreparedRule.onOrOff(rule.enabled()));
    if (name != null) {
      address.change(PreparedRule.NAME, name, stored.storedName());
    }
    changeLimits(address, rule.bands(), limits);

    ObjectNode payload = call.newPayload().put("applied", false);
    PreparedRule.write(
        payload.putObject("before"), rule.name(), rule.enabled(), rule.scope(), rule.bands());
    PreparedRule.write(
        payload.putObject("after"),
        name == null ? rule.name() : name,
        enabled,
        rule.scope(),
        limits);
    ArrayNode effects = payload.putArray("effects");
    if (!address.changesSomething()) {
      effects.add(ALREADY_AS_WANTED);
      return fetched.result(payload);
    }
    if (policies.published(call.upstreamToken(), ruleSetId)) {
      effects.add(PreparedRule.PUBLISHED);
    }
    effects.add(PreparedRule.RESETS_COUNTS);
    if (limits.stream()
        .anyMatch(it -> PreparedRule.isForgotten(it) && !rule.bands().contains(it))) {
      effects.add(PreparedRule.FORGOTTEN);
    }
    if (!enabled) {
      if (!rule.enabled()) {
        effects.add(PreparedRule.STAYS_OFF);
      } else if (!anotherIsEnabled(rules, call.upstreamToken(), ruleSetId, ruleId)) {
        effects.add(PreparedRule.NO_ENABLED_RULE);
      }
    }
    payload.put(PreparedRule.REVIEW_URL, address.toString());
    return fetched.result(payload);
  }

  /** The limits after the change, the stored ones first and in their order. */
  private static List<Band> changed(
      List<Band> stored, Map<Long, ToolArguments> named, List<Long> removed) {
    List<Long> windows = stored.stream().map(Band::windowSeconds).toList();
    if (windows.stream().distinct().count() < windows.size()) {
      throw ToolFailure.invalidArgument(
          RuleArguments.RULE_ID,
          "names a rule with two limits for the same window. Only Studio itself can change or"
              + " switch off such a rule.");
    }
    if (!windows.containsAll(removed) || removed.stream().anyMatch(named::containsKey)) {
      throw ToolFailure.invalidArgument(
          REMOVE_WINDOWS,
          "must name windows of stored limits that limits does not name. The rule has limits for: "
              + windows.stream().map(String::valueOf).collect(Collectors.joining(", "))
              + ".");
    }
    List<Band> limits = new ArrayList<>();
    for (Band limit : stored) {
      if (removed.contains(limit.windowSeconds())) {
        requireNoCalendar(limit, REMOVE_WINDOWS);
      } else {
        limits.add(changed(limit, named.get(limit.windowSeconds())));
      }
    }
    named.forEach(
        (window, limit) -> {
          if (!windows.contains(window)) {
            limits.add(PreparedRule.newLimit(limit));
          }
        });
    if (limits.isEmpty()) {
      throw ToolFailure.invalidArgument(
          REMOVE_WINDOWS, "must leave the rule at least one limit. Use state to switch it off.");
    }
    return limits;
  }

  private static Band changed(Band stored, ToolArguments wanted) {
    if (wanted == null) {
      return stored;
    }
    String algorithm = wanted.text(PreparedRule.ALGORITHM);
    if (algorithm == null || algorithm.equals(stored.algorithm())) {
      algorithm = stored.algorithm();
    } else {
      requireNoCalendar(stored, PreparedRule.LIMITS);
    }
    return new Band(
        stored.label(),
        stored.windowSeconds(),
        wanted.number(PreparedRule.CAPACITY),
        algorithm,
        stored.quotaPeriod());
  }

  // The Admin API keeps the window and the algorithm of a calendar quota.
  private static void requireNoCalendar(Band stored, String argument) {
    if (stored.quotaPeriod() != null) {
      throw ToolFailure.invalidArgument(
          argument,
          "must not remove the calendar quota of "
              + stored.windowSeconds()
              + " seconds or give it another algorithm. Only its capacity can change.");
    }
  }

  private static void changeLimits(ReviewAddress address, List<Band> before, List<Band> after) {
    Map<Long, String> stored = spelled(before);
    Map<Long, String> wanted = spelled(after);
    Map<Long, String> windows = new TreeMap<>(stored);
    windows.putAll(wanted);
    for (Long window : windows.keySet()) {
      address.change(
          "limit." + window,
          wanted.getOrDefault(window, ReviewAddress.NONE),
          stored.getOrDefault(window, ReviewAddress.NONE));
    }
  }

  private static Map<Long, String> spelled(List<Band> limits) {
    return limits.stream().collect(Collectors.toMap(Band::windowSeconds, PreparedRule::spelled));
  }

  private static boolean anotherIsEnabled(
      RulesClient rules, String token, String ruleSetId, String ruleId) {
    for (int page = 0; ; page++) {
      RulePage found = rules.rules(token, ruleSetId, page, RULES_PER_PAGE, false).value();
      if (found.rules().stream().anyMatch(rule -> rule.enabled() && !rule.id().equals(ruleId))) {
        return true;
      }
      if ((page + 1L) * RULES_PER_PAGE >= found.totalRules()) {
        return false;
      }
    }
  }
}
