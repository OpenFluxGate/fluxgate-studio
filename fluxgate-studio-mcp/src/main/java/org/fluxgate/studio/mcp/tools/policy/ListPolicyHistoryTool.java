package org.fluxgate.studio.mcp.tools.policy;

import java.util.List;
import java.util.Map;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.tool.ToolCall;
import org.fluxgate.studio.mcp.tool.ToolFailure;
import org.fluxgate.studio.mcp.tool.ToolResult;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.upstream.Fetched;
import org.fluxgate.studio.mcp.upstream.PolicyClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that lists the newest published revisions of the policy of one rule set, newest first.
 * For every revision it tells the same six facts as the tool for the published policy, and it tells
 * whether the list reaches back to the first publication. It never tells the rules of a revision,
 * the allow and deny lists, the publisher, a storage id, a check value or the reason that a
 * publisher typed for a reset.
 */
@Configuration(proxyBeanMethods = false)
public class ListPolicyHistoryTool {

  static final String LIMIT = "limit";
  static final int DEFAULT_LIMIT = 5;
  static final int MAX_LIMIT = 20;
  static final String REVISIONS = "revisions";

  /** The number of the first publication of a rule set. No revision is older. */
  static final long FIRST_REVISION = 1;

  static final String TITLE = "List the published revisions of a rule set";

  static final String DESCRIPTION =
      "Lists the published revisions of the policy of one rule set of FluxGate Studio, newest first,"
          + " with the time of publication, the number of rules and whether the counters were reset. "
          + PolicyNotes.ROLLBACK
          + " complete is true when the list reaches back to revision 1. It describes the list"
          + " before a cut by the size limit, which meta.truncated reports. The rules of a revision"
          + " are not part of the list. "
          + ToolNames.GET_PUBLISHED_POLICY
          + " shows those of the newest one. Two revisions can also differ in what no tool shows,"
          + " such as the allow and deny lists. The FluxGate authorization service for Envoy"
          + " enforces the newest revision unless that is switched off there. Services with the"
          + " FluxGate Spring Boot starter and MongoDB enforce the stored rules instead, see "
          + ToolNames.LIST_RULES
          + ". "
          + PolicyNotes.NOT_PUBLISHED
          + " The publisher is not shown.";

  @Bean
  ToolSpec listPolicyHistoryToolSpec(PolicyClient policy) {
    return ToolSpec.builder(ToolNames.LIST_POLICY_HISTORY)
        .title(TITLE)
        .description(DESCRIPTION)
        .argument(PolicyRuleSetIds.argument())
        .argument(
            ArgumentSpec.integer(LIMIT, 1, MAX_LIMIT)
                .defaultValue(DEFAULT_LIMIT)
                .description(
                    "The largest number of revisions to return, newest first. From 1 to "
                        + MAX_LIMIT
                        + ", default "
                        + DEFAULT_LIMIT
                        + "."))
        .outputSchema(outputSchema())
        .mainList(REVISIONS)
        .body(call -> run(policy, call))
        .build();
  }

  static Map<String, Object> outputSchema() {
    return Schemas.object(
        Schemas.properties(
            REVISIONS,
            Schemas.array(
                "The published revisions, newest first.",
                Schemas.object(
                    PolicyRevisions.properties(),
                    "revision",
                    "counterEpoch",
                    "publishedAt",
                    "ruleCount",
                    "countersReset",
                    "rollbackTarget")),
            "complete",
            Schemas.bool(
                "True when the oldest revision that the Admin API returned is revision 1, the"
                    + " first publication. It describes the list before any cut by the size"
                    + " limit."),
            "meta",
            ResultMeta.schema()),
        REVISIONS,
        "complete",
        "meta");
  }

  static ToolResult run(PolicyClient policy, ToolCall call) {
    String ruleSetId = PolicyRuleSetIds.publishable(call);
    Fetched<List<PolicyClient.Revision>> fetched =
        policy.history(call.upstreamToken(), ruleSetId, call.arguments().integer(LIMIT));
    List<PolicyClient.Revision> history = fetched.value();
    if (history.isEmpty()) {
      throw ToolFailure.notPublished().withUpstreamStatus(fetched.status());
    }
    ObjectNode payload = call.newPayload();
    ArrayNode revisions = payload.putArray(REVISIONS);
    for (PolicyClient.Revision revision : history) {
      PolicyRevisions.write(revisions.addObject(), revision);
    }
    payload.put("complete", history.get(history.size() - 1).revision() == FIRST_REVISION);
    return fetched.result(payload);
  }
}
