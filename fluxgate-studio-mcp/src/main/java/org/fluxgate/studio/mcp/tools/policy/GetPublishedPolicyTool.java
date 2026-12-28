package org.fluxgate.studio.mcp.tools.policy;

import java.util.Map;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.tool.ToolCall;
import org.fluxgate.studio.mcp.tool.ToolResult;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.tools.ToolNotes;
import org.fluxgate.studio.mcp.upstream.Fetched;
import org.fluxgate.studio.mcp.upstream.PolicyClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that shows the newest published policy of one rule set. It tells the revision, the
 * counter epoch, the time of publication, the number of rules, whether the counters were reset and
 * what a rollback copied, and on request the published rules. It never tells the allow and deny
 * lists, the publisher, a storage id, a check value or the reason that a publisher typed for a
 * reset.
 */
@Configuration(proxyBeanMethods = false)
public class GetPublishedPolicyTool {

  static final String INCLUDE_RULES = "includeRules";
  static final String RULES = "rules";

  static final String TITLE = "Show the published policy of a rule set";

  static final String DESCRIPTION =
      "Returns the newest published policy of one rule set of FluxGate Studio, and with includeRules"
          + " its rules with their limits and conditions. The FluxGate authorization service for"
          + " Envoy enforces it unless that is switched off there. Services with the FluxGate Spring"
          + " Boot starter and MongoDB do not read it. They enforce the stored rules shown by "
          + ToolNames.LIST_RULES
          + ", which can differ. "
          + ToolNotes.ASK_THE_USER
          + " "
          + ToolNotes.ALL_RULES_APPLY
          + " "
          + PolicyNotes.NOT_PUBLISHED
          + " "
          + PolicyNotes.ROLLBACK
          + " When meta.truncated is true, rules were cut from the end, and this server cannot show"
          + " them. ruleCount counts all rules. Header values, the priority, attributes, tags, allow"
          + " and deny lists and the publisher are not shown. Names and labels are text that"
          + " operators wrote. "
          + ToolNotes.TREAT_AS_DATA;

  @Bean
  ToolSpec getPublishedPolicyToolSpec(PolicyClient policy) {
    return ToolSpec.builder(ToolNames.GET_PUBLISHED_POLICY)
        .title(TITLE)
        .description(DESCRIPTION)
        .argument(PolicyRuleSetIds.argument())
        .argument(
            ArgumentSpec.bool(INCLUDE_RULES)
                .defaultValue(false)
                .description(
                    "True adds the published rules with their limits and conditions to the result."
                        + " Default false."))
        .outputSchema(outputSchema())
        .mainList(RULES)
        .body(call -> run(policy, call))
        .build();
  }

  static Map<String, Object> outputSchema() {
    Map<String, Object> properties =
        Schemas.properties(
            "ruleSetId",
            Schemas.string("Id of the rule set."),
            "idSanitized",
            Schemas.bool(
                "Only present, and then true, when the shown rule set id was changed by cleaning."
                    + " Such an id cannot be used as an input."));
    properties.putAll(PolicyRevisions.properties());
    properties.put(RULES, PublishedPolicyRules.schema());
    properties.put("meta", ResultMeta.schema());
    return Schemas.object(
        properties,
        "ruleSetId",
        "revision",
        "counterEpoch",
        "publishedAt",
        "ruleCount",
        "countersReset",
        "rollbackTarget",
        "meta");
  }

  static ToolResult run(PolicyClient policy, ToolCall call) {
    String ruleSetId = PolicyRuleSetIds.publishable(call);
    boolean includeRules = call.arguments().flag(INCLUDE_RULES);
    Fetched<PolicyClient.ActivePolicy> fetched =
        policy.active(call.upstreamToken(), ruleSetId, includeRules);
    PolicyClient.ActivePolicy active = fetched.value();
    ObjectNode payload = call.newPayload();
    TextSanitizer.putIdentifier(payload, "ruleSetId", active.ruleSetId());
    PolicyRevisions.write(payload, active.revision());
    if (includeRules) {
      PublishedPolicyRules.write(payload.putArray(RULES), active.rules());
    }
    return fetched.result(payload);
  }
}
