package org.fluxgate.studio.mcp.tools.rules;

import java.util.Map;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.tool.ToolArguments;
import org.fluxgate.studio.mcp.tool.ToolCall;
import org.fluxgate.studio.mcp.tool.ToolResult;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.upstream.Fetched;
import org.fluxgate.studio.mcp.upstream.RulesClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that lists the stored rules of Studio one page at a time. It always asks the Admin API
 * for a page, never for the whole list. The list of rules is the part of the result that loses
 * elements from its end when a page is larger than the result size limit.
 */
@Configuration(proxyBeanMethods = false)
public class ListRulesTool {

  static final String PAGE = "page";
  static final String SIZE = "size";
  static final String RULES = "rules";

  static final String TITLE = "List stored rules";

  static final String DESCRIPTION =
      "Lists the rate limit rules stored in FluxGate Studio, one page at a time, sorted by rule id"
          + " and then by rule set id. "
          + RuleNotes.ENFORCED_BY
          + " "
          + RuleNotes.PROBLEMS
          + " A rule id is unique only inside a rule set, so name a rule by its ruleSetId and its"
          + " id. "
          + RuleNotes.LEFT_OUT
          + " When meta.truncated is true, ask again with a smaller size or without"
          + " includeAttributes. "
          + RuleNotes.OPERATOR_TEXT;

  @Bean
  ToolSpec listRulesToolSpec(RulesClient rules) {
    return ToolSpec.builder(ToolNames.LIST_RULES)
        .title(TITLE)
        .description(DESCRIPTION)
        .argument(
            ArgumentSpec.string(RuleArguments.RULE_SET_ID, TextSanitizer.ID_LIMIT)
                .description(
                    "Id of a rule set, 1 to 128 characters. Only the rules of this rule set are"
                        + " listed. Leave it out to list the rules of every rule set."))
        .argument(
            ArgumentSpec.integer(PAGE, 0, 10000)
                .defaultValue(0)
                .description(
                    "Zero based index of the page, from 0 to 10000. A page behind the last one is"
                        + " empty."))
        .argument(
            ArgumentSpec.integer(SIZE, 1, 100)
                .defaultValue(25)
                .description("Number of rules on a page, from 1 to 100."))
        .argument(RuleArguments.includeAttributes())
        .outputSchema(outputSchema())
        .mainList(RULES)
        .body(call -> run(rules, call))
        .build();
  }

  static Map<String, Object> outputSchema() {
    return Schemas.object(
        Schemas.properties(
            RULES,
            Schemas.array(
                "The stored rules of this page, sorted by id and then by ruleSetId.",
                StoredRuleShape.schema()),
            PAGE,
            Schemas.integer("Zero based index of the page, as the Admin API reports it."),
            SIZE,
            Schemas.integer("Number of rules on a full page, as the Admin API reports it."),
            "totalRules",
            Schemas.integer("Number of rules on all pages that match the filter."),
            "meta",
            ResultMeta.schema()),
        RULES,
        PAGE,
        SIZE,
        "totalRules",
        "meta");
  }

  static ToolResult run(RulesClient rules, ToolCall call) {
    ToolArguments arguments = call.arguments();
    Fetched<RulesClient.RulePage> fetched =
        rules.rules(
            call.upstreamToken(),
            arguments.text(RuleArguments.RULE_SET_ID),
            arguments.integer(PAGE),
            arguments.integer(SIZE),
            arguments.flag(RuleArguments.INCLUDE_ATTRIBUTES));
    RulesClient.RulePage page = fetched.value();
    ObjectNode payload = call.newPayload();
    ArrayNode shown = payload.putArray(RULES);
    for (RulesClient.Rule rule : page.rules()) {
      StoredRuleShape.write(shown.addObject(), rule);
    }
    payload.put(PAGE, page.page());
    payload.put(SIZE, page.size());
    payload.put("totalRules", page.totalRules());
    return fetched.result(payload);
  }
}
