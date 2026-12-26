package org.fluxgate.studio.mcp.tools.policy;

import java.util.Map;
import org.fluxgate.studio.mcp.tool.Schemas;
import org.fluxgate.studio.mcp.upstream.PolicyClient;
import tools.jackson.databind.node.ObjectNode;

/**
 * The six facts about one published revision that both policy tools show, as a schema fragment and
 * as the writer that puts them into a payload. Keeping both in one place keeps the two tools in
 * step with each other.
 */
final class PolicyRevisions {

  private PolicyRevisions() {}

  /** The schemas of the six members by name, in the order in which they are written. */
  static Map<String, Object> properties() {
    return Schemas.properties(
        "revision",
        Schemas.integer(
            "Number of the revision. The first publication is revision 1, and every publication"
                + " and every rollback adds 1."),
        "counterEpoch",
        Schemas.string(
            "Names the generation of the counters. It is the word legacy until a publication"
                + " resets the counters, and from then on an identifier that changes with every"
                + " reset."),
        "publishedAt",
        Schemas.timestamp("When the revision was published."),
        "ruleCount",
        Schemas.integer("Number of rules in the revision."),
        "countersReset",
        Schemas.bool("True when this publication reset the counters of the rule set."),
        "rollbackTarget",
        Schemas.nullable(
            Schemas.integer(
                "For a rollback the number of the older revision that it copied. Null for every"
                    + " other publication.")));
  }

  /** Writes the six members into an element of a result. */
  static void write(ObjectNode target, PolicyClient.Revision revision) {
    target.put("revision", revision.revision());
    target.put("counterEpoch", revision.counterEpoch());
    target.put("publishedAt", revision.publishedAt());
    target.put("ruleCount", revision.ruleCount());
    target.put("countersReset", revision.countersReset());
    target.put("rollbackTarget", revision.rollbackTarget());
  }
}
