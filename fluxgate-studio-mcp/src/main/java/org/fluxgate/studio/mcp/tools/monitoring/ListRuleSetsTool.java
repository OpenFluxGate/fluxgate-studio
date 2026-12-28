package org.fluxgate.studio.mcp.tools.monitoring;

import java.time.Clock;
import java.util.Map;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.tool.Times;
import org.fluxgate.studio.mcp.tool.ToolCall;
import org.fluxgate.studio.mcp.tool.ToolResult;
import org.fluxgate.studio.mcp.tool.ToolSpec;
import org.fluxgate.studio.mcp.tools.ToolNames;
import org.fluxgate.studio.mcp.upstream.Fetched;
import org.fluxgate.studio.mcp.upstream.MonitoringClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that lists the rule sets with their decisions in a time range, built from the overview
 * of the Admin API. It reports the totals of the range, how many rule sets the Admin API listed,
 * and the first of them in the order of the Admin API.
 */
@Configuration(proxyBeanMethods = false)
public class ListRuleSetsTool {

  static final String LIMIT = "limit";
  static final String INCLUDE_TREND = "includeTrend";
  static final int DEFAULT_LIMIT = 20;
  static final int MAX_LIMIT = 100;
  static final String MAIN_LIST = "ruleSets";

  static final String TITLE = "List rule sets";

  static final String DESCRIPTION =
      "Lists the rule sets that FluxGate Studio knows with their rate limit decisions in a time"
          + " range, most rejected first, and the totals of that range. Use it to find rule set"
          + " ids. rejectRate is a fraction between 0 and 1. The totals include decisions that name"
          + " no rule set, so they can exceed the sum of the rows. lastDecisionAt is the newest known"
          + " decision before the end of the range. It can be older than the range, and is null when"
          + " none is known. Missing are rule sets that only have a published policy and no decision"
          + " in the range or the 24 hours before its end, and sometimes others, mostly for older"
          + " ranges. "
          + MonitoringNotes.RECORDED
          + " "
          + MonitoringNotes.AGE
          + " "
          + MonitoringNotes.RETENTION_ZEROS
          + " "
          + MonitoringNotes.RULE_SET_ID_TEXT;

  @Bean
  ToolSpec listRuleSetsToolSpec(MonitoringClient monitoring, Clock clock) {
    ToolSpec.Builder builder =
        ToolSpec.builder(ToolNames.LIST_RULE_SETS).title(TITLE).description(DESCRIPTION);
    MonitoringRange.arguments().forEach(builder::argument);
    return builder
        .argument(
            ArgumentSpec.integer(LIMIT, 1, MAX_LIMIT)
                .defaultValue(DEFAULT_LIMIT)
                .description(
                    "Number of rule sets to return, 1 to 100, most rejected first. When there are"
                        + " more, meta.truncated is true."))
        .argument(
            ArgumentSpec.bool(INCLUDE_TREND)
                .defaultValue(false)
                .description(
                    "True adds trend to every rule set, the rejected decisions in up to 12 slices"
                        + " of the range, oldest first."))
        .outputSchema(outputSchema())
        .mainList(MAIN_LIST)
        .body(call -> run(monitoring, clock, call))
        .build();
  }

  static Map<String, Object> outputSchema() {
    Map<String, Object> totals =
        Schemas.object(
            Schemas.properties(
                "total",
                Schemas.integer(
                    "Decisions in the range, including decisions that name no rule set."),
                "rejected",
                Schemas.integer("Rejected decisions in the range, counted the same way."),
                "rejectRate",
                Schemas.number("Rejected divided by total, a fraction between 0 and 1.")),
            "total",
            "rejected",
            "rejectRate");
    Map<String, Object> ruleSet =
        Schemas.object(
            Schemas.properties(
                "ruleSetId",
                Schemas.string("Id of the rule set, text that an operator or a service wrote."),
                "idSanitized",
                Schemas.bool(
                    "Present and true when the id was cleaned and cannot be used as an input."),
                "total",
                Schemas.integer("Decisions of the rule set in the range."),
                "rejected",
                Schemas.integer("Rejected decisions of the rule set in the range."),
                "rejectRate",
                Schemas.number("Rejected divided by total, a fraction between 0 and 1."),
                "lastDecisionAt",
                Schemas.nullable(
                    Schemas.timestamp(
                        "Time of the newest known decision of the rule set before the end of the"
                            + " range. It can be older than the range, and is null when none is"
                            + " known.")),
                "trend",
                Schemas.array(
                    "Rejected decisions in up to 12 slices of equal length, oldest first. The"
                        + " first slice starts at trendStart. The last one covers only the part"
                        + " before the end of the range, so a low number there is no drop. Present"
                        + " only when includeTrend is true.",
                    Schemas.integer(null))),
            "ruleSetId",
            "total",
            "rejected",
            "rejectRate",
            "lastDecisionAt");
    return Schemas.object(
        Schemas.properties(
            "totals",
            totals,
            "ruleSetCount",
            Schemas.integer(
                "Number of rule sets in the answer of the Admin API, also when the list shows fewer"
                    + " of them."),
            "trendStart",
            Schemas.timestamp(
                "Start of the first slice of every trend. Decisions of the range before it are in"
                    + " no slice, so a trend can add up to less than rejected. Present only when"
                    + " includeTrend is true."),
            "trendSliceMillis",
            Schemas.integer(
                "Length of a slice of every trend in milliseconds. Present only when includeTrend is"
                    + " true."),
            MAIN_LIST,
            Schemas.array(
                "The first rule sets in the order of the Admin API, most rejected first.", ruleSet),
            "meta",
            ResultMeta.schemaWithRange(MonitoringRange.REPORTED_TEXT)),
        "totals",
        "ruleSetCount",
        MAIN_LIST,
        "meta");
  }

  static ToolResult run(MonitoringClient monitoring, Clock clock, ToolCall call) {
    MonitoringRange range = MonitoringRange.resolve(call.arguments(), clock);
    boolean includeTrend = call.arguments().flag(INCLUDE_TREND);
    Fetched<MonitoringClient.Overview> fetched =
        monitoring.overview(
            call.upstreamToken(), range.query(), call.arguments().integer(LIMIT), includeTrend);
    MonitoringClient.Overview overview = fetched.value();
    ObjectNode payload = call.newPayload();
    ObjectNode totals = payload.putObject("totals");
    totals.put("total", overview.total());
    totals.put("rejected", overview.rejected());
    totals.put("rejectRate", overview.rejectRate());
    payload.put("ruleSetCount", overview.ruleSetCount());
    if (includeTrend) {
      payload.put("trendStart", Times.iso(overview.trendSlices().start()));
      payload.put("trendSliceMillis", overview.trendSlices().millis());
    }
    ArrayNode ruleSets = payload.putArray(MAIN_LIST);
    for (MonitoringClient.RuleSet row : overview.ruleSets()) {
      ObjectNode element = ruleSets.addObject();
      TextSanitizer.putIdentifier(element, "ruleSetId", row.ruleSetId());
      element.put("total", row.total());
      element.put("rejected", row.rejected());
      element.put("rejectRate", row.rejectRate());
      element.put("lastDecisionAt", row.lastDecisionAt());
      if (row.trend() != null) {
        ArrayNode trend = element.putArray("trend");
        for (long slice : row.trend()) {
          trend.add(slice);
        }
      }
    }
    boolean rowsLeftOut = overview.ruleSetCount() > overview.ruleSets().size();
    return fetched
        .result(payload)
        .withMeta(
            meta ->
                range.reported(meta, overview.from(), overview.to()).withTruncated(rowsLeftOut));
  }
}
