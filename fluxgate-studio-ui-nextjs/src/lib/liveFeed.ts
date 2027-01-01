/**
 * Live traffic feed shared by every panel of the Overview live row.
 *
 * Counts in a feed are real. Motion between two updates is a replay of the last known rates, and the
 * panels say so. Identifiers are never raw here. Rule set ids are configuration, and client keys
 * arrive masked or fingerprinted from the Admin API.
 */
import { type ApiDecisionEvent, type ApiOverview, type ApiRule, type ApiTimeseries } from './api';
import { BAD_RATE } from './stats';

/** Group key used for everything outside the top rule sets. */
export const OTHERS = '__others__';
/** Rule sets drawn as their own node, bar and legend entry. */
export const MAX_SETS = 6;

export interface LiveCount {
  allowed: number;
  rejected: number;
}

export interface LiveWindow {
  start: number;
  millis: number;
  /** Counts per rule set id, plus the others group when traffic falls outside the top sets. */
  sets: Record<string, LiveCount>;
}

export interface LiveSample {
  id: string;
  t: number;
  ruleSetId: string;
  allowed: boolean;
  /** Remaining tokens as a share of the smallest band capacity, or null when the rule is unknown. */
  ratio: number | null;
}

export interface LiveFeed {
  grouping?: 'set' | 'client';
  labels?: Record<string, string>;
  hottest?: { used: number; ruleSetId: string } | null;
  /** Where the counts come from, so panels can label their resolution. */
  source: 'aggregate' | 'live';
  updatedAt: number;
  windowMillis: number;
  /** Settled windows, oldest first. */
  windows: LiveWindow[];
  /** Rule sets drawn individually, busiest first. */
  ruleSets: string[];
  /** Sampled decisions for the X View, or null when this viewer cannot read samples. */
  samples: LiveSample[] | null;
}

export interface Breach {
  ruleSetId: string;
  allowed: number;
  rejected: number;
  rate: number;
}

const total = (count: LiveCount | undefined) => (count ? count.allowed + count.rejected : 0);

/** The same masking the Admin API applies for readers, two characters on each side. */
export function maskKey(key: string): string {
  if (key.length <= 4) return '****';
  return `${key.slice(0, 2)}****${key.slice(-2)}`;
}

/** Smallest band capacity per rule, keyed by rule set and rule id. */
export function ruleCapacities(rules: ApiRule[]): Record<string, number> {
  const out: Record<string, number> = {};
  for (const rule of rules) {
    const capacities = rule.bands.map((band) => band.capacity).filter((value) => value > 0);
    if (capacities.length) out[capacityKey(rule.ruleSetId, rule.id)] = Math.min(...capacities);
  }
  return out;
}

function capacityKey(ruleSetId: string | null, ruleId: string | null): string {
  return `${ruleSetId ?? ''}\u0000${ruleId ?? ''}`;
}

/** Busiest rule sets of the overview, at most six. */
export function topRuleSets(overview: ApiOverview | undefined): string[] {
  if (!overview) return [];
  return [...overview.ruleSets]
    .sort((a, b) => b.total - a.total || a.ruleSetId.localeCompare(b.ruleSetId))
    .slice(0, MAX_SETS)
    .map((set) => set.ruleSetId);
}

function settledBuckets(series: ApiTimeseries) {
  return series.buckets.filter(
    (bucket) => bucket.start >= series.from && bucket.start + series.bucketMillis <= series.to
  );
}

/**
 * Builds a feed from the endpoints that exist before the live rollup. They are the overall time
 * series, one time series per top rule set, and the decision event sample for viewers who may read
 * it.
 */
export function aggregateFeed(input: {
  total: ApiTimeseries | undefined;
  bySet: { ruleSetId: string; series: ApiTimeseries }[] | undefined;
  ruleSets: string[];
  events: ApiDecisionEvent[] | null;
  capacities: Record<string, number>;
  updatedAt: number;
}): LiveFeed | null {
  const { total: all, bySet } = input;
  if (!all) return null;
  const perSet = new Map<string, Map<number, LiveCount>>();
  for (const entry of bySet ?? []) {
    const byStart = new Map<number, LiveCount>();
    for (const bucket of entry.series.buckets) {
      byStart.set(bucket.start, { allowed: bucket.allowed, rejected: bucket.rejected });
    }
    perSet.set(entry.ruleSetId, byStart);
  }
  const windows = settledBuckets(all).map((bucket) => {
    const sets: Record<string, LiveCount> = {};
    let allowed = bucket.allowed;
    let rejected = bucket.rejected;
    for (const id of input.ruleSets) {
      const count = perSet.get(id)?.get(bucket.start) ?? { allowed: 0, rejected: 0 };
      sets[id] = count;
      allowed -= count.allowed;
      rejected -= count.rejected;
    }
    // Sets outside the top list, and sets polled a moment apart, fall into one group.
    if (allowed > 0 || rejected > 0) {
      sets[OTHERS] = { allowed: Math.max(0, allowed), rejected: Math.max(0, rejected) };
    }
    return { start: bucket.start, millis: all.bucketMillis, sets };
  });
  const samples =
    input.events === null
      ? null
      : input.events.map((event) => {
          const capacity = input.capacities[capacityKey(event.ruleSetId, event.ruleId)];
          const ratio = !event.allowed
            ? 0
            : capacity && event.remainingTokens !== null
              ? Math.max(0, Math.min(1, event.remainingTokens / capacity))
              : null;
          return {
            id: event.id,
            t: event.occurredAt,
            ruleSetId: event.ruleSetId ?? '',
            allowed: event.allowed,
            ratio,
          };
        });
  return {
    source: 'aggregate',
    updatedAt: input.updatedAt,
    windowMillis: all.bucketMillis,
    windows,
    ruleSets: input.ruleSets,
    samples,
  };
}

/** Requests per second of one group in a window. */
export function rateOf(window: LiveWindow | undefined, key?: string): LiveCount {
  if (!window) return { allowed: 0, rejected: 0 };
  const seconds = window.millis / 1000;
  if (key !== undefined) {
    const count = window.sets[key];
    return count
      ? { allowed: count.allowed / seconds, rejected: count.rejected / seconds }
      : { allowed: 0, rejected: 0 };
  }
  let allowed = 0;
  let rejected = 0;
  for (const count of Object.values(window.sets)) {
    allowed += count.allowed;
    rejected += count.rejected;
  }
  return { allowed: allowed / seconds, rejected: rejected / seconds };
}

const NICE = [1, 2, 5];

/** Smallest round number of requests per arrow that keeps arrows under the budget per second. */
export function arrowScale(perSecond: number, budget: number): number {
  if (!(perSecond > 0) || budget <= 0) return 1;
  const need = perSecond / budget;
  for (let power = 1; power < 1e9; power *= 10) {
    for (const step of NICE) if (step * power >= need) return step * power;
  }
  return 1e9;
}

/** Rule sets rejecting at or above the critical rate in the latest settled window. */
export function breaches(feed: LiveFeed | null): Breach[] {
  const window = feed?.windows[feed.windows.length - 1];
  if (!window) return [];
  return Object.entries(window.sets)
    .filter(([id, count]) => id !== OTHERS && count.rejected > 0)
    .map(([ruleSetId, count]) => ({
      ruleSetId,
      allowed: count.allowed,
      rejected: count.rejected,
      rate: count.rejected / Math.max(1, total(count)),
    }))
    .filter((entry) => entry.rate >= BAD_RATE)
    .sort((a, b) => b.rejected - a.rejected || a.ruleSetId.localeCompare(b.ruleSetId));
}

/** Highest request rate any group reached over the feed, used to scale dials and bars. */
export function peakRate(feed: LiveFeed | null): number {
  let peak = 0;
  for (const window of feed?.windows ?? []) {
    const rate = rateOf(window);
    peak = Math.max(peak, rate.allowed + rate.rejected);
  }
  return peak;
}

/** Round dial maximum above a value. The dial names every quarter of it, so each is a whole number. */
export function niceMax(value: number): number {
  if (value <= 4) return 4;
  const power = Math.pow(10, Math.floor(Math.log10(value)));
  const mantissa = value / power;
  return (mantissa <= 2 ? 2 : mantissa <= 4 ? 4 : mantissa <= 8 ? 8 : 20) * power;
}
