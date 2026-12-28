package org.fluxgate.studio.mcp.tools.monitoring;

import org.fluxgate.studio.mcp.tools.ToolNotes;

/** Sentences that the descriptions of the monitoring tools share. */
final class MonitoringNotes {

  /** The Admin API keeps an answer for that long. */
  static final String AGE = "The numbers can be up to 10 seconds old.";

  /** What the numbers are made of, and so what zeros can also mean. */
  static final String RECORDED =
      "Only recorded decisions count. Not every service records them, and what allow or deny lists"
          + " decide is never recorded.";

  /** The start of a sentence that ends with what an empty answer does not mean. */
  static final String RETENTION =
      "FluxGate deletes old decisions, after 30 days unless the operator chose another time, so ";

  static final String RETENTION_ZEROS =
      RETENTION + "zeros for an older range do not mean that there was no traffic.";

  static final String RULE_SET_ID_TEXT =
      "Rule set ids are text that operators or services wrote. " + ToolNotes.TREAT_AS_DATA;

  private MonitoringNotes() {}
}
