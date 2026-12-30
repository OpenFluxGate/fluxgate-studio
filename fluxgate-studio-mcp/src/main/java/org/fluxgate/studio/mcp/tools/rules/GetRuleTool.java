package org.fluxgate.studio.mcp.tools.rules;

import java.util.Map;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.tool.ToolArguments;
import org.fluxgate.studio.mcp.tool.ToolCall;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.fluxgate.studio.mcp.tool.ToolResult;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.upstream.AdminEndpoint;
import org.fluxgate.studio.mcp.upstream.Fetched;
import org.fluxgate.studio.mcp.upstream.RulesClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that shows one stored rule of Studio. A rule id is unique only inside a rule set. A
 * missing rule and an id that several rule sets share come back from the Admin API as their own
 * status, which the base client turns into the matching tool error. One id cannot be looked up,
 * because the Admin API answers it with every rule.
 */
@Configuration(proxyBeanMethods = false)
public class GetRuleTool {

  static final String RULE = "rule";

  static final String TITLE = "Show one stored rule";

  static final String DESCRIPTION =
      "Returns one rate limit rule as it is stored in FluxGate Studio. "
          + RuleNotes.ENFORCED_BY
          + " "
          + RuleNotes.PROBLEMS
          + " A rule id is unique only inside a rule set. "
          + RuleNotes.AMBIGUOUS
          + " "
          + RuleNotes.LEFT_OUT
          + " "
          + RuleNotes.OPERATOR_TEXT;

  static final String EXPORT_RULE =
      "must not be export. The Admin API cannot look up a rule with this id. Call "
          + ToolNames.LIST_RULES
          + " to see it.";

  static final String TOO_LARGE_HINT =
      "Ask again without includeAttributes. If that is not enough, an operator has to raise the"
          + " limit.";

  @Bean
  ToolSpec getRuleToolSpec(RulesClient rules) {
    return ToolSpec.builder(ToolNames.GET_RULE)
        .title(TITLE)
        .description(DESCRIPTION)
        .argument(RuleArguments.ruleId())
        .argument(RuleArguments.ruleSetOfRule())
        .argument(RuleArguments.includeAttributes())
        .outputSchema(outputSchema())
        .tooLargeHint(TOO_LARGE_HINT)
        .body(call -> run(rules, call))
        .build();
  }

  static Map<String, Object> outputSchema() {
    return Schemas.object(
        Schemas.properties(RULE, StoredRuleShape.schema(), "meta", ResultMeta.schema()),
        RULE,
        "meta");
  }

  static ToolResult run(RulesClient rules, ToolCall call) {
    ToolArguments arguments = call.arguments();
    String ruleId = arguments.text(RuleArguments.RULE_ID);
    if (AdminEndpoint.EXPORT_PATH.equals(ruleId)) {
      throw ToolFailure.invalidArgument(RuleArguments.RULE_ID, EXPORT_RULE);
    }
    Fetched<RulesClient.Rule> fetched =
        rules.rule(
            call.upstreamToken(),
            ruleId,
            arguments.text(RuleArguments.RULE_SET_ID),
            arguments.flag(RuleArguments.INCLUDE_ATTRIBUTES));
    ObjectNode payload = call.newPayload();
    StoredRuleShape.write(payload.putObject(RULE), fetched.value());
    return fetched.result(payload);
  }
}
