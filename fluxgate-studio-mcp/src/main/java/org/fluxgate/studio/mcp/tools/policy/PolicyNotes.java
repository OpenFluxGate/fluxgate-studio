package org.fluxgate.studio.mcp.tools.policy;

/** Sentences that the descriptions of the two policy tools share. */
final class PolicyNotes {

  static final String ROLLBACK =
      "A rollback is a new revision that copies the older one named in rollbackTarget.";

  static final String NOT_PUBLISHED =
      "The error not_published means that the rule set was never published or does not exist.";

  private PolicyNotes() {}
}
