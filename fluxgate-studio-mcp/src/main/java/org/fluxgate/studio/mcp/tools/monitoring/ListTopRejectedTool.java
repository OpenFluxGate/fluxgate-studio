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
 * The tool that ranks the members whose requests were rejected most often, built from the ranking
 * of the Admin API. A member is shown by a fingerprint, which is a pseudonym, and never by a key.
 * The answer of the Admin API reports no range, so the range of a result comes from this server.
 */
@Configuration(proxyBeanMethods = false)
public class ListTopRejectedTool {

  static final String RULE_SET_ID = "ruleSetId";
  static final String LIMIT = "limit";
  static final int DEFAULT_LIMIT = 10;
  static final int MAX_LIMIT = 50;
  static final String MAIN_LIST = "entries";

  static final String TITLE = "List most rejected members";

  static final String DESCRIPTION =
      "Ranks the members whose requests were rejected most often in a time range, per rule set. A"
          + " member is the user id that a request carried. Decisions without one, such as those of"
          + " a customer known only by an API key or an address, are left out. A fingerprint is a"
          + " stable pseudonym of one member inside one rule set. It is no name, account or key, and"
          + " the same member has another one in every rule set. Use it to recognise a member in a"
          + " later call. Never present it as the identity of a person and never guess who is behind"
          + " it. When meta.truncated is true, more members exist than are shown. "
          + MonitoringNotes.RECORDED
          + " "
          + MonitoringNotes.AGE
          + " "
          + MonitoringNotes.RETENTION
          + "an empty list for an older range does not mean that nothing was rejected. "
          + MonitoringNotes.RULE_SET_ID_TEXT;

  @Bean
  ToolSpec listTopRejectedToolSpec(MonitoringClient monitoring, Clock clock) {
    ToolSpec.Builder builder =
        ToolSpec.builder(ToolNames.LIST_TOP_REJECTED).title(TITLE).description(DESCRIPTION);
    MonitoringRange.arguments().forEach(builder::argument);
    return builder
        .argument(
            ArgumentSpec.string(RULE_SET_ID, TextSanitizer.ID_LIMIT)
                .description(
                    "Limits the ranking to the rule set with exactly this id, 1 to 128 characters."
                        + " Without it the ranking covers all rule sets. An id that no rule set"
                        + " has gives an empty list."))
        .argument(
            ArgumentSpec.integer(LIMIT, 1, MAX_LIMIT)
                .defaultValue(DEFAULT_LIMIT)
                .description(
                    "Number of entries to return, 1 to 50, most rejected first. When there are"
                        + " more, meta.truncated is true."))
        .outputSchema(outputSchema())
        .mainList(MAIN_LIST)
        .body(call -> run(monitoring, clock, call))
        .build();
  }

  static Map<String, Object> outputSchema() {
    Map<String, Object> entry =
        Schemas.object(
            Schemas.properties(
                "ruleSetId",
                Schemas.nullable(
                    Schemas.string(
                        "Id of the rule set of the entry, text that an operator or a service"
                            + " wrote. Null for decisions that name no rule set.")),
                "idSanitized",
                Schemas.bool(
                    "Present and true when the id was cleaned and cannot be used as an input."),
                "fingerprint",
                Schemas.nullable(
                    Schemas.string(
                        "Stable pseudonym of one member inside one rule set. It is not a name or"
                            + " a key and must not be presented as an identity. Null when the"
                            + " Admin API provides none. Entries without a rule set share their"
                            + " fingerprints with the rule set named default.")),
                "rejected",
                Schemas.integer("Rejected decisions of the member in the rule set in the range."),
                "lastRejectedAt",
                Schemas.timestamp("Time of the newest of these rejected decisions.")),
            "ruleSetId",
            "fingerprint",
            "rejected",
            "lastRejectedAt");
    return Schemas.object(
        Schemas.properties(
            MAIN_LIST,
            Schemas.array(
                "The most rejected members, most rejected first. Customers without a user id are"
                    + " not among them.",
                entry),
            "meta",
            ResultMeta.schemaWithRange(MonitoringRange.COMPUTED_TEXT)),
        MAIN_LIST,
        "meta");
  }

  static ToolResult run(MonitoringClient monitoring, Clock clock, ToolCall call) {
    MonitoringRange range = MonitoringRange.resolve(call.arguments(), clock);
    Fetched<MonitoringClient.Ranking> fetched =
        monitoring.topRejected(
            call.upstreamToken(),
            range.query(),
            call.arguments().integer(LIMIT),
            call.arguments().text(RULE_SET_ID));
    MonitoringClient.Ranking ranking = fetched.value();
    ObjectNode payload = call.newPayload();
    ArrayNode entries = payload.putArray(MAIN_LIST);
    for (MonitoringClient.RejectedMember member : ranking.entries()) {
      ObjectNode element = entries.addObject();
      TextSanitizer.putIdentifier(element, "ruleSetId", member.ruleSetId());
      element.put("fingerprint", member.fingerprint());
      element.put("rejected", member.rejected());
      element.put("lastRejectedAt", member.lastRejectedAt());
    }
    boolean rowsLeftOut = ranking.rowCount() > ranking.entries().size();
    return fetched
        .result(payload)
        .withMeta(meta -> range.computed(meta).withTruncated(rowsLeftOut));
  }
}
