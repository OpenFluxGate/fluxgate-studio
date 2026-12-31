import { type RateBand, type Rule } from '@/modules/admin/types';

import { type ApiOverview, type ApiRuleSetStatus } from './api';
import { formatCount } from './format';
import { type Locale, type MessageKey, translate } from './i18n';
import { scopeLabel, valueLabel } from './labels';
import { diffRules, type FieldChange, pairLimits } from './ruleDiff';
import { formatLimit, formatPeriod } from './ruleMeaning';
import { FORGOTTEN_AFTER_SECONDS } from './tokenBucket';

/** What the form knows of a rule before it is saved. */
type Values = Pick<Rule, 'id' | 'enabled' | 'scope' | 'keyStrategyId' | 'bands' | 'ruleSetId'>;

export interface RuleChange {
  /** The stored rule, or null for a new one. */
  before: Rule | null;
  after: Values;
}

const LARGE_FACTOR = 5;
const LISTED_RULES = 5;

/** The rule set that a change belongs to. A new rule without one gets the default one. */
export function changedRuleSet({ before, after }: RuleChange): string | null {
  return before ? before.ruleSetId : after.ruleSetId || 'default';
}

function otherRules(change: RuleChange, rules: Rule[]): Rule[] {
  const ruleSetId = changedRuleSet(change);
  return rules.filter((rule) => rule.ruleSetId === ruleSetId && rule.id !== change.before?.id);
}

/** About how many requests of one caller the limits together let pass within a time. */
const passing = (limits: RateBand[], seconds: number) =>
  Math.min(...limits.map((limit) => limit.capacity * Math.max(1, seconds / limit.windowSeconds)));

/** By how much each limit changes. One that moves to another window is measured in both of them. */
function limitSteps(before: RateBand[], after: RateBand[]): number[] {
  const moves = pairLimits(before, after);
  const removed = moves.some(([, next]) => !next);
  return moves.map(([stored, next]) => {
    if (stored && next) return next.capacity / stored.capacity;
    if (!removed || after.length === 0) return 1;
    const seconds = (stored ?? next)!.windowSeconds;
    return passing(after, seconds) / passing(before, seconds);
  });
}

/** Redis keeps the count of a fixed window until its end, and any other for a week at most. */
const isForgotten = ([stored, next]: [RateBand?, RateBand?]) =>
  next !== undefined &&
  next.windowSeconds > FORGOTTEN_AFTER_SECONDS &&
  next.algorithm !== 'FIXED_WINDOW' &&
  (stored?.capacity !== next.capacity || stored.algorithm !== next.algorithm);

/** Services look up a caller on the deny list by what the enabled rules count, else by its IP. */
const deniedBy = (enabled: Values[]) =>
  new Set(
    enabled.length > 0
      ? enabled.map((rule) =>
          rule.scope === 'CUSTOM' ? `${rule.scope} ${rule.keyStrategyId}` : rule.scope
        )
      : ['PER_IP']
  );

/**
 * What saving does beyond the values that change, the most serious first. All of it comes from the
 * stored rules, because an address can claim anything.
 */
export function changeWarnings(
  change: RuleChange,
  /** Undefined while they are not loaded. */
  rules: Rule[] | undefined,
  /** Null when it could not be read. Undefined while it is on its way. */
  status: ApiRuleSetStatus | null | undefined,
  locale: Locale
): string[] {
  const { before, after } = change;
  const ruleSetId = changedRuleSet(change);
  // No service finds a rule without a rule set.
  if (ruleSetId === null) return [];

  const warnings: string[] = [];
  const warn = (key: MessageKey, vars?: Record<string, string | number>) =>
    warnings.push(translate(locale, key, vars));
  const others = otherRules(change, rules ?? []);
  const enabled = others.filter((rule) => rule.enabled);

  if (before?.enabled && !after.enabled && enabled.length === 0) warn('confirm.noRuleLeft');
  const deniedLater = deniedBy([...enabled, ...(after.enabled ? [after] : [])]);
  const deniedNow = deniedBy([...enabled, ...(before?.enabled ? [before] : [])]);
  if (rules && status?.deniedKeys && [...deniedNow].some((key) => !deniedLater.has(key))) {
    warn('confirm.deniedKeys', { count: formatCount(status.deniedKeys) });
  }
  const stored = before?.bands ?? [];
  const moves = pairLimits(stored, after.bands);
  for (const [gone, next] of after.enabled && after.bands.length > 0 ? moves : []) {
    const requests = gone && !next ? Math.floor(passing(after.bands, gone.windowSeconds)) : 0;
    if (gone && requests > gone.capacity) {
      warn('confirm.removedLimit', {
        limit: formatLimit(gone, locale),
        window: formatPeriod(gone.windowSeconds, locale),
        count: formatCount(requests),
      });
    }
  }
  if (limitSteps(stored, after.bands).some((by) => by >= LARGE_FACTOR || by <= 1 / LARGE_FACTOR)) {
    warn('confirm.largeStep', { times: LARGE_FACTOR });
  }
  if (moves.some(isForgotten)) warn('confirm.forgotten');
  // A published policy proves that somebody uses the ID.
  if (rules && !before && others.length === 0 && !status?.published) {
    warn('confirm.newRuleSet', { set: ruleSetId });
  }
  if (!before && after.enabled) warn('confirm.everyRequest');
  if (!before?.enabled && !after.enabled) warn('confirm.staysOff');
  if (status?.published) warn('confirm.published');
  if (status === null) warn('confirm.statusUnknown');
  if (status === undefined) warn('confirm.statusLoading');
  return warnings;
}

/** What stays as it is, and which other limits a request of the rule set still has to pass. */
export function changeFacts(change: RuleChange, rules: Rule[], locale: Locale): string[] {
  const { before, after } = change;
  const facts: string[] = [];
  if (before) {
    const kept = pairLimits(before.bands, after.bands).flatMap(([stored, next]) =>
      stored?.capacity === next?.capacity && stored?.algorithm === next?.algorithm ? stored! : []
    );
    const same = [
      ...(before.scope === after.scope ? [scopeLabel(before.scope, locale)] : []),
      ...kept.map((band) => formatLimit(band, locale)),
      ...(before.enabled === after.enabled ? [valueLabel('enabled', before.enabled, locale)] : []),
    ];
    if (same.length > 0) {
      facts.push(translate(locale, 'confirm.same', { list: same.join(' · ') }));
    }
  }
  const enabled = otherRules(change, rules).filter((rule) => rule.enabled);
  if (enabled.length > 0) {
    const listed = enabled
      .slice(0, LISTED_RULES)
      .map((rule) => {
        const limits = rule.bands.map((band) => formatLimit(band, locale)).join(' · ');
        return `${rule.id} (${scopeLabel(rule.scope, locale)}) ${limits}`;
      })
      .join(', ');
    const more = enabled.length - LISTED_RULES;
    const list =
      more > 0 ? translate(locale, 'confirm.andMore', { list: listed, count: more }) : listed;
    facts.push(translate(locale, 'confirm.others', { list }));
  }
  return facts;
}

export interface Review {
  rows: FieldChange[];
  facts: string[];
  warnings: string[];
}

/** All that somebody reads before saving. The traffic goes on counting, so it stands apart. */
export function reviewChange(
  change: { before: Rule | null; after: Rule },
  rules: Rule[],
  status: ApiRuleSetStatus | null | undefined,
  locale: Locale
): Review {
  return {
    rows: diffRules(change.before, change.after, locale),
    facts: changeFacts(change, rules, locale),
    warnings: changeWarnings(change, rules, status, locale),
  };
}

/** What the rule set did lately. No recorded request is something else than a failed query. */
export function trafficFact(
  ruleSetId: string,
  window: string,
  { data, error }: { data?: ApiOverview; error?: unknown },
  locale: Locale
): string {
  const vars = { window, set: ruleSetId };
  if (!data)
    return translate(locale, error ? 'confirm.trafficFailed' : 'confirm.trafficLoading', vars);
  const traffic = data.ruleSets.find((set) => set.ruleSetId === ruleSetId);
  return traffic?.lastDecisionAt
    ? translate(locale, 'confirm.traffic', {
        ...vars,
        total: formatCount(traffic.total),
        rejected: formatCount(traffic.rejected),
      })
    : translate(locale, 'confirm.trafficNone', vars);
}
