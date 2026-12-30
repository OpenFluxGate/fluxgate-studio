package org.fluxgate.studio.admin.dto.response;

/**
 * What the stored rules of a rule set do not show themselves.
 *
 * @param published whether the rule set has a published policy. A service that enforces published
 *     policies does not see a changed rule before the policy is published again
 * @param deniedKeys number of keys on the deny list of the rule set. A service looks up a caller on
 *     it by the keys that the enabled rules count, and by the IP when no rule is on
 */
public record RuleSetStatusResponse(boolean published, int deniedKeys) {}
