package org.fluxgate.studio.admin.dto.response;

/** Why services refuse every request of the rule set as long as the rule is stored as it is. */
public enum RuleProblem {
  /** Several limits share the placeholder name. Saving the rule again corrects it. */
  UNNAMED_LIMITS,
  /** The rule is on and has a token bucket that services with Redis cannot count. */
  TOKEN_BUCKET_TOO_LARGE
}
