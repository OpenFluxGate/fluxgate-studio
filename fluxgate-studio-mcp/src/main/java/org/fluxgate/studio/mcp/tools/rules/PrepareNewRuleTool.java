package org.fluxgate.studio.mcp.tools.rules;

import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.config.ChangesArePrepared;
import org.fluxgate.studio.mcp.config.StudioMcpProperties;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ToolArguments;
import org.fluxgate.studio.mcp.tool.ToolCall;
import org.fluxgate.studio.mcp.tool.ToolErrorCode;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.fluxgate.studio.mcp.tool.ToolResult;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.upstream.AdminEndpoint;
import org.fluxgate.studio.mcp.upstream.Fetched;
import org.fluxgate.studio.mcp.upstream.PolicyClient;
import org.fluxgate.studio.mcp.upstream.RulesClient;
import org.fluxgate.studio.mcp.upstream.RulesClient.Band;
import org.fluxgate.studio.mcp.upstream.RulesClient.RulePage;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The tool that prepares a new rule. It tells when the rule set would be new as well. */
@Configuration(proxyBeanMethods = false)
@Conditional(ChangesArePrepared.class)
public class PrepareNewRuleTool {

  static final String TITLE = "Prepare a new rule";

  static final String DESCRIPTION =
      "Prepares a new rate limit rule."
          + PreparedRule.SAVES_NOTHING
          + "When the user wants other values, call this tool again."
          + " The rule applies to every request that uses the rule set. Studio cannot limit a rule"
          + " to paths, methods or headers. When the user asks for that, say so and prepare"
          + " nothing unless the user agrees to a rule for all requests. A service uses a rule set"
          + " only when its configuration names it, and every enabled rule of the set has to let a"
          + " request pass.";

  static final String EVERY_REQUEST =
      "The rule applies to every request that uses the rule set, whatever its path, method or"
          + " headers.";

  static final String NEW_RULE_SET =
      "The rule set has no rule yet, so it is new or its id is misspelled. A service uses it only"
          + " when the configuration of the service names it.";

  static final String FIRST_STORED_RULE = "The rule set has no stored rule yet.";

  @Bean
  ToolSpec prepareNewRuleToolSpec(
      RulesClient rules, PolicyClient policies, StudioMcpProperties properties) {
    return ToolSpec.builder(ToolNames.PREPARE_NEW_RULE)
        .title(TITLE)
        .description(DESCRIPTION)
        .argument(
            RuleArguments.ruleId()
                .description(
                    "Id of the new rule, 1 to 128 letters, digits, underscores or hyphens. It"
                        + " cannot be changed later."))
        .argument(
            RuleArguments.ruleSetOfRule()
                .required()
                .description("Id of the rule set that gets the rule, 1 to 128 characters."))
        .argument(PreparedRule.name().required().description("The display name of the rule."))
        .argument(
            ArgumentSpec.choice(PreparedRule.SCOPE, "PER_IP", "PER_USER", "PER_API_KEY", "GLOBAL")
                .required()
                .description(
                    "What the limits are counted for. GLOBAL is one count for all callers"
                        + " together."))
        .argument(
            PreparedRule.limits()
                .required()
                .description(
                    "The limits of the rule, each for its own window. 3 requests per minute are"
                        + " windowSeconds 60 and capacity 3."))
        .argument(
            PreparedRule.state()
                .defaultValue(PreparedRule.ON)
                .description("Whether the rule is switched on."))
        .outputSchema(PreparedRule.outputSchema(false))
        .body(call -> run(rules, policies, properties.changes(), call))
        .build();
  }

  static ToolResult run(
      RulesClient rules,
      PolicyClient policies,
      StudioMcpProperties.Changes settings,
      ToolCall call) {
    ToolArguments arguments = call.arguments();
    String token = call.upstreamToken();
    String ruleId = arguments.text(RuleArguments.RULE_ID);
    String ruleSetId = arguments.text(RuleArguments.RULE_SET_ID);
    String name = arguments.text(PreparedRule.NAME);
    PreparedRule.requireTrimmed(RuleArguments.RULE_SET_ID, ruleSetId);
    PreparedRule.requireTrimmed(PreparedRule.NAME, name);
    requireFreeId(rules, token, ruleId, ruleSetId);
    Map<Long, ToolArguments> named = PreparedRule.limitsByWindow(arguments);
    List<Band> limits = named.values().stream().map(PreparedRule::newLimit).toList();
    boolean enabled = PreparedRule.ON.equals(arguments.text(PreparedRule.STATE));
    if (enabled && settings.checkRedisLimits()) {
      PreparedRule.requireCountable(limits, named.keySet());
    }
    String scope = arguments.text(PreparedRule.SCOPE);
    ReviewAddress address =
        ReviewAddress.ofNewRule(settings.consoleUrl())
            .with("rule", ruleId)
            .with("set", ruleSetId)
            .with(PreparedRule.NAME, name)
            .with(PreparedRule.SCOPE, scope)
            .with(PreparedRule.STATE, PreparedRule.onOrOff(enabled));
    limits.forEach(
        limit -> address.with("limit." + limit.windowSeconds(), PreparedRule.spelled(limit)));

    Fetched<RulePage> others = rules.rules(token, ruleSetId, 0, 1, false);
    ObjectNode payload = call.newPayload().put("applied", false);
    PreparedRule.write(payload.putObject("after"), name, enabled, scope, limits);
    ArrayNode effects = payload.putArray("effects");
    boolean published = policies.published(token, ruleSetId);
    if (published) {
      effects.add(PreparedRule.PUBLISHED);
    }
    effects.add(EVERY_REQUEST);
    if (others.value().totalRules() > 0) {
      effects.add(PreparedRule.RESETS_COUNTS);
    } else {
      // A published policy proves that the id is right.
      effects.add(published ? FIRST_STORED_RULE : NEW_RULE_SET);
    }
    if (limits.stream().anyMatch(PreparedRule::isForgotten)) {
      effects.add(PreparedRule.FORGOTTEN);
    }
    if (!enabled) {
      effects.add(PreparedRule.STAYS_OFF);
    }
    payload.put(PreparedRule.REVIEW_URL, address.toString());
    return others.result(payload);
  }

  private static void requireFreeId(
      RulesClient rules, String token, String ruleId, String ruleSetId) {
    if (AdminEndpoint.EXPORT_PATH.equals(ruleId)) {
      throw ToolFailure.invalidArgument(
          RuleArguments.RULE_ID, "must not be export, because no tool could look it up.");
    }
    try {
      rules.rule(token, ruleId, ruleSetId, false);
    } catch (ToolFailure failure) {
      if (failure.code() == ToolErrorCode.NOT_FOUND) {
        return;
      }
      throw failure;
    }
    throw ToolFailure.invalidArgument(
        RuleArguments.RULE_ID,
        "names a rule that this rule set already has. Use "
            + ToolNames.PREPARE_RULE_CHANGE
            + " to change it, or another id for a new rule.");
  }
}
