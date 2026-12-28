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
import org.fluxgate.studio.mcp.tools.ToolNotes;
import org.fluxgate.studio.mcp.upstream.Fetched;
import org.fluxgate.studio.mcp.upstream.RulesClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The tool that asks the Admin API how a burst of requests would fare against one stored rule. The
 * answer is arithmetic on the bands of the rule and no measurement, which the result says with a
 * fixed word. The Admin API does not report the rule set of the rule, so the result repeats the
 * rule set id that the caller passed.
 */
@Configuration(proxyBeanMethods = false)
public class SimulateRuleTool {

  static final String REQUESTS = "requests";
  static final String SECONDS = "seconds";

  /** The fixed word that tells a reader what kind of number the result holds. */
  static final String ESTIMATE = "token_bucket_from_stored_rule";

  static final String ID_SANITIZED_TEXT =
      "Present and true when characters were removed from ruleId or when it was cut. The shown value"
          + " then cannot be used as an input.";

  static final String TITLE = "Simulate a burst against a stored rule";

  static final String DESCRIPTION =
      "Estimates whether a burst of requests would pass one stored rule of FluxGate Studio. It"
          + " sends no traffic, changes nothing and reads no live counter, so earlier traffic does"
          + " not count. The estimate is a token bucket that starts full: capacity plus capacity"
          + " times seconds divided by windowSeconds, for every band whatever its algorithm. For"
          + " sliding window and fixed window bands it can be too high by one capacity, so allowed can"
          + " be true although the limit rejects. For a band with a calendar quota, shown by "
          + ToolNames.GET_RULE
          + " as quotaPeriod, the estimate is wrong. It ignores whether the rule is enabled."
          + " available and remaining are null for a band without a practical limit. "
          + RuleNotes.AMBIGUOUS
          + " A gateway can enforce the published policy instead of the stored rule, see "
          + ToolNames.GET_PUBLISHED_POLICY
          + ". Labels are text that operators wrote. "
          + ToolNotes.TREAT_AS_DATA;

  @Bean
  ToolSpec simulateRuleToolSpec(RulesClient rules) {
    return ToolSpec.builder(ToolNames.SIMULATE_RULE)
        .title(TITLE)
        .description(DESCRIPTION)
        .argument(RuleArguments.ruleId())
        .argument(RuleArguments.ruleSetOfRule())
        .argument(
            ArgumentSpec.integer(REQUESTS, 1, 1_000_000)
                .required()
                .description("Size of the burst in requests, from 1 to 1000000."))
        .argument(
            ArgumentSpec.integer(SECONDS, 1, 86_400)
                .required()
                .description("Time in seconds over which the burst is spread, from 1 to 86400."))
        .outputSchema(outputSchema())
        .body(call -> run(rules, call))
        .build();
  }

  static Map<String, Object> outputSchema() {
    return Schemas.object(
        Schemas.properties(
            RuleArguments.RULE_ID,
            Schemas.string("Id of the rule, as the Admin API repeats it."),
            RuleArguments.RULE_SET_ID,
            Schemas.nullable(
                Schemas.string(
                    "The rule set id that was passed, or null when none was passed. The Admin API"
                        + " does not report the rule set of the rule.")),
            "idSanitized",
            Schemas.bool(ID_SANITIZED_TEXT),
            REQUESTS,
            Schemas.integer("Size of the burst, as the Admin API read it."),
            SECONDS,
            Schemas.integer("Time in seconds of the burst, as the Admin API read it."),
            "allowed",
            Schemas.bool("True when no band is exceeded in the estimate."),
            "consumed",
            Schemas.integer(
                "Requests of the burst that fit the most restrictive band, the one with the"
                    + " smallest available."),
            "remaining",
            Schemas.nullable(
                Schemas.integer(
                    "What the most restrictive band has left after the burst. Null means no"
                        + " practical limit.")),
            "bands",
            Schemas.array("One entry for every band of the rule, in rule order.", bandSchema()),
            "estimate",
            Schemas.choice(
                "Always "
                    + ESTIMATE
                    + ". The numbers are a token bucket estimate from the stored rule that starts"
                    + " with full buckets. They are not live counters and not the published"
                    + " policy.",
                ESTIMATE),
            "meta",
            ResultMeta.schema()),
        RuleArguments.RULE_ID,
        RuleArguments.RULE_SET_ID,
        REQUESTS,
        SECONDS,
        "allowed",
        "consumed",
        "remaining",
        "bands",
        "estimate",
        "meta");
  }

  private static Map<String, Object> bandSchema() {
    return Schemas.object(
        Schemas.properties(
            "label",
            Schemas.nullable(Schemas.string("Label that an operator gave the band, or null.")),
            "windowSeconds",
            Schemas.integer("Length of the time window in seconds."),
            "capacity",
            Schemas.integer(
                "Number of requests that the full band holds. The estimate refills as many in one"
                    + " window."),
            "algorithm",
            Schemas.string(
                "Configured algorithm of the band. Today one of TOKEN_BUCKET, SLIDING_WINDOW,"
                    + " FIXED_WINDOW. The numbers are a token bucket estimate for all of them."),
            "available",
            Schemas.nullable(
                Schemas.integer(
                    "Requests that the estimate lets pass during the given seconds. Null means no"
                        + " practical limit.")),
            "consumed",
            Schemas.integer("Requests of the burst that fit into available."),
            "remaining",
            Schemas.nullable(
                Schemas.integer(
                    "What is left of available after the burst. Null means no practical limit.")),
            "exceeded",
            Schemas.bool("True when the burst is larger than available.")),
        "label",
        "windowSeconds",
        "capacity",
        "algorithm",
        "available",
        "consumed",
        "remaining",
        "exceeded");
  }

  static ToolResult run(RulesClient rules, ToolCall call) {
    ToolArguments arguments = call.arguments();
    String ruleSetId = arguments.text(RuleArguments.RULE_SET_ID);
    Fetched<RulesClient.Simulation> fetched =
        rules.simulate(
            call.upstreamToken(),
            arguments.text(RuleArguments.RULE_ID),
            ruleSetId,
            arguments.integer(REQUESTS),
            arguments.integer(SECONDS));
    RulesClient.Simulation simulation = fetched.value();
    ObjectNode payload = call.newPayload();
    TextSanitizer.putIdentifier(payload, RuleArguments.RULE_ID, simulation.ruleId());
    payload.put(RuleArguments.RULE_SET_ID, ruleSetId);
    payload.put(REQUESTS, simulation.requests());
    payload.put(SECONDS, simulation.seconds());
    payload.put("allowed", simulation.allowed());
    payload.put("consumed", simulation.consumed());
    payload.put("remaining", simulation.remaining());
    ArrayNode bands = payload.putArray("bands");
    for (RulesClient.SimulatedBand band : simulation.bands()) {
      ObjectNode shown = bands.addObject();
      shown.put("label", band.label());
      shown.put("windowSeconds", band.windowSeconds());
      shown.put("capacity", band.capacity());
      shown.put("algorithm", band.algorithm());
      shown.put("available", band.available());
      shown.put("consumed", band.consumed());
      shown.put("remaining", band.remaining());
      shown.put("exceeded", band.exceeded());
    }
    payload.put("estimate", ESTIMATE);
    return fetched.result(payload);
  }
}
