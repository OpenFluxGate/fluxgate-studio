package org.fluxgate.studio.mcp.tools.monitoring;

import java.time.Clock;
import java.util.Map;
import org.fluxgate.studio.mcp.text.TextSanitizer;
import org.fluxgate.studio.mcp.tool.ArgumentSpec;
import org.fluxgate.studio.mcp.tool.ResultMeta;
import org.fluxgate.studio.mcp.tool.Schemas;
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
 * The tool that shows allowed and rejected decisions over time, built from the time series of the
 * Admin API. It reports every bucket of the range and the sums over all of them. The sums are taken
 * before the size limit can cut buckets, so they always cover the whole range.
 */
@Configuration(proxyBeanMethods = false)
public class GetTrafficTool {

  static final String RULE_SET_ID = "ruleSetId";
  static final String MAIN_LIST = "buckets";

  static final String TITLE = "Show traffic over time";

  static final String DESCRIPTION =
      "Shows how many rate limit decisions were allowed and rejected over time, for all rule sets"
          + " together or for one of them, as time buckets with the oldest first. Empty buckets are"
          + " included. totals cover the whole range, also when meta.truncated is true because"
          + " buckets were cut from the end of the list. The Admin API chooses the bucket length,"
          + " between 10 seconds and 15 minutes. Buckets start at multiples of that length, so the"
          + " first and the last one usually cover only part of it, and a low number there is no"
          + " drop in traffic. An unknown ruleSetId gives zeros, not an error. "
          + MonitoringNotes.RECORDED
          + " "
          + MonitoringNotes.AGE
          + " "
          + MonitoringNotes.RETENTION_ZEROS;

  @Bean
  ToolSpec getTrafficToolSpec(MonitoringClient monitoring, Clock clock) {
    ToolSpec.Builder builder =
        ToolSpec.builder(ToolNames.GET_TRAFFIC).title(TITLE).description(DESCRIPTION);
    MonitoringRange.arguments().forEach(builder::argument);
    return builder
        .argument(
            ArgumentSpec.string(RULE_SET_ID, TextSanitizer.ID_LIMIT)
                .description(
                    "Limits the numbers to the rule set with exactly this id, 1 to 128 characters."
                        + " Without it the numbers cover all rule sets. An id that no rule set has"
                        + " gives zeros."))
        .outputSchema(outputSchema())
        .mainList(MAIN_LIST)
        .body(call -> run(monitoring, clock, call))
        .build();
  }

  static Map<String, Object> outputSchema() {
    Map<String, Object> bucket =
        Schemas.object(
            Schemas.properties(
                "start",
                Schemas.timestamp(
                    "Start of the bucket, a multiple of the bucket length. The first one can lie"
                        + " before the range."),
                "allowed",
                Schemas.integer("Allowed decisions in the bucket."),
                "rejected",
                Schemas.integer("Rejected decisions in the bucket.")),
            "start",
            "allowed",
            "rejected");
    Map<String, Object> totals =
        Schemas.object(
            Schemas.properties(
                "allowed",
                Schemas.integer("Allowed decisions in the whole range."),
                "rejected",
                Schemas.integer("Rejected decisions in the whole range.")),
            "allowed",
            "rejected");
    return Schemas.object(
        Schemas.properties(
            "bucketSeconds",
            Schemas.integer("Length of one bucket in seconds."),
            MAIN_LIST,
            Schemas.array(
                "Every bucket of the range, oldest first. The first and the last one usually"
                    + " cover only part of their length.",
                bucket),
            "totals",
            totals,
            "meta",
            ResultMeta.schemaWithRange(MonitoringRange.REPORTED_TEXT)),
        "bucketSeconds",
        MAIN_LIST,
        "totals",
        "meta");
  }

  static ToolResult run(MonitoringClient monitoring, Clock clock, ToolCall call) {
    MonitoringRange range = MonitoringRange.resolve(call.arguments(), clock);
    Fetched<MonitoringClient.Traffic> fetched =
        monitoring.timeseries(
            call.upstreamToken(), range.query(), call.arguments().text(RULE_SET_ID));
    MonitoringClient.Traffic traffic = fetched.value();
    ObjectNode payload = call.newPayload();
    payload.put("bucketSeconds", traffic.bucketSeconds());
    ArrayNode buckets = payload.putArray(MAIN_LIST);
    for (MonitoringClient.Bucket bucket : traffic.buckets()) {
      ObjectNode element = buckets.addObject();
      element.put("start", bucket.start());
      element.put("allowed", bucket.allowed());
      element.put("rejected", bucket.rejected());
    }
    ObjectNode totals = payload.putObject("totals");
    totals.put("allowed", traffic.allowed());
    totals.put("rejected", traffic.rejected());
    return fetched
        .result(payload)
        .withMeta(meta -> range.reported(meta, traffic.from(), traffic.to()));
  }
}
