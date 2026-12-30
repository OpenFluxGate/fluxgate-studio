/**
 * Invented traffic for looking at the Overview before the first real decision is recorded.
 *
 * It is worked out in the browser. Nothing is sent to the Admin API and nothing is stored. The same
 * moment always gives the same numbers, so the cards, charts and tables agree after every refresh.
 */
import {
  type ApiBucket,
  type ApiLiveTraffic,
  type ApiOverview,
  type ApiPrivateRejectedKey,
  type ApiTimeseries,
  type RangeParams,
} from './api';

const STEP = 5_000;
const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const STEPS_A_MINUTE = MINUTE / STEP;
const TREND_POINTS = 12;
const LENGTHS: Record<string, number> = {
  '5m': 5 * MINUTE,
  '15m': 15 * MINUTE,
  '1h': HOUR,
  '6h': 6 * HOUR,
  '24h': 24 * HOUR,
};
/** The Admin API picks the same bucket for a range of the same length. */
const BUCKETS = [10_000, 30_000, MINUTE, 5 * MINUTE, 15 * MINUTE];
const MAX_BUCKETS = 120;

interface Caller {
  set: number;
  kind: 'ip' | 'user';
  k: string;
  perMinute: number;
  /** Requests that the invented rule allows in a minute. */
  capacity: number;
  /** A caller that breaks the limit is active for some minutes and then stays away. */
  burst?: { every: number; length: number; offset: number };
}

interface Count {
  allowed: number;
  rejected: number;
}

interface CallerStep extends Count {
  /** Tokens left before the first and after the last request of the step. */
  before: number;
  remaining: number;
}

const SETS = ['checkout-api', 'login-api', 'search-api'];

/** An even spread between zero and one that depends on the two numbers only. */
function noise(a: number, b: number): number {
  let hash = Math.imul(a + 0x9e3779b9, 0x85ebca6b) ^ Math.imul(b ^ (b >>> 15), 0xc2b2ae35);
  hash = Math.imul(hash ^ (hash >>> 13), 0x27d4eb2f);
  hash = Math.imul(hash ^ (hash >>> 16), 0x165667b1);
  return ((hash ^ (hash >>> 15)) >>> 0) / 4294967296;
}

function fingerprint(kind: string, seed: number): string {
  let digits = '';
  for (let i = 0; i < 24; i++) digits += Math.floor(noise(seed, i) * 16).toString(16);
  return `${kind}#${digits}`;
}

function steady(set: number, kind: Caller['kind'], count: number, from: number, capacity: number) {
  return Array.from({ length: count }, (_, i): Omit<Caller, 'k'> => {
    return { set, kind, perMinute: from * (1 + (i % 5) * 0.2), capacity };
  });
}

const CALLERS: Caller[] = [
  ...steady(0, 'user', 10, 5, 100),
  ...steady(1, 'ip', 10, 0.7, 10),
  ...steady(2, 'user', 12, 4.5, 60),
  { set: 0, kind: 'user' as const, perMinute: 150, capacity: 100, burst: burst(67, 4, 9) },
  { set: 0, kind: 'user' as const, perMinute: 145, capacity: 100, burst: burst(41, 3, 20) },
  { set: 1, kind: 'ip' as const, perMinute: 34, capacity: 10, burst: burst(31, 5, 0) },
  { set: 1, kind: 'ip' as const, perMinute: 16, capacity: 10, burst: burst(11, 3, 4) },
  { set: 2, kind: 'user' as const, perMinute: 78, capacity: 60, burst: burst(23, 7, 2) },
  { set: 2, kind: 'user' as const, perMinute: 92, capacity: 60, burst: burst(17, 3, 6) },
  { set: 2, kind: 'user' as const, perMinute: 105, capacity: 60, burst: burst(47, 2, 13) },
].map((caller, index) => ({ ...caller, k: fingerprint(caller.kind, index + 1) }));

function burst(every: number, length: number, offset: number) {
  return { every, length, offset };
}

/** Turns an even number into a number of requests around the mean, most often close to it. */
function requests(mean: number, even: number): number {
  let chance = Math.exp(-mean);
  let sum = chance;
  let count = 0;
  while (even > sum && count < 100) {
    count += 1;
    chance *= mean / count;
    sum += chance;
  }
  return count;
}

/** Traffic is highest in the evening of the person who looks at it. */
function curve(step: number): number {
  const at = step * STEP;
  const hour = ((at - new Date(at).getTimezoneOffset() * MINUTE) % (24 * HOUR)) / HOUR;
  return 0.6 + 0.4 * (0.5 - 0.5 * Math.cos((2 * Math.PI * (hour - 9)) / 24));
}

function steadyRequests(caller: Caller, index: number, step: number, level: number): number {
  return requests((caller.perMinute / STEPS_A_MINUTE) * level, noise(index + 1, step));
}

const bursts = new Map<string, CallerStep[]>();

/** Walks through a burst from its start, because every request uses up what the next one may have. */
function burstStep(caller: Caller, index: number, step: number): CallerStep | null {
  const { every, length, offset } = caller.burst!;
  const cycle = every * STEPS_A_MINUTE;
  const place = (step + offset * STEPS_A_MINUTE) % cycle;
  if (place >= length * STEPS_A_MINUTE) return null;
  const start = step - place;
  const key = `${index}:${start}`;
  let steps = bursts.get(key);
  if (!steps) {
    steps = [];
    let tokens = caller.capacity;
    for (let i = 0; i < length * STEPS_A_MINUTE; i++) {
      const before = Math.floor(tokens);
      tokens = Math.min(caller.capacity, tokens + caller.capacity / STEPS_A_MINUTE);
      const asked = requests(caller.perMinute / STEPS_A_MINUTE, noise(index + 1, start + i));
      const allowed = Math.min(asked, Math.floor(tokens));
      tokens -= allowed;
      steps.push({ allowed, rejected: asked - allowed, before, remaining: Math.floor(tokens) });
    }
    if (bursts.size > 2_000) bursts.clear();
    bursts.set(key, steps);
  }
  return steps[place];
}

function callerStep(caller: Caller, index: number, step: number): CallerStep | null {
  if (caller.burst) return burstStep(caller, index, step);
  const level = curve(step);
  const allowed = steadyRequests(caller, index, step, level);
  if (allowed === 0) return null;
  let used = 0;
  for (let back = 0; back < STEPS_A_MINUTE; back++) {
    used += steadyRequests(caller, index, step - back, level) * (1 - back / STEPS_A_MINUTE);
  }
  const remaining = Math.max(0, Math.floor(caller.capacity - used));
  return { allowed, rejected: 0, before: remaining + allowed, remaining };
}

const counted = new Map<number, Count[]>();

/** Requests of every rule set in one step. Kept, because a day holds many steps. */
function countStep(step: number): Count[] {
  const known = counted.get(step);
  if (known) return known;
  const counts = SETS.map(() => ({ allowed: 0, rejected: 0 }));
  const level = curve(step);
  CALLERS.forEach((caller, index) => {
    if (caller.burst) {
      const found = burstStep(caller, index, step);
      if (found) {
        counts[caller.set].allowed += found.allowed;
        counts[caller.set].rejected += found.rejected;
      }
    } else counts[caller.set].allowed += steadyRequests(caller, index, step, level);
  });
  if (counted.size > 60_000) counted.clear();
  counted.set(step, counts);
  return counts;
}

function readRange(range: RangeParams, now: number) {
  const to = range.to ? Number(range.to) : now;
  const from = range.from ? Number(range.from) : to - (LENGTHS[range.window] ?? HOUR);
  const bucketMillis =
    BUCKETS.find((bucket) => to - from <= bucket * MAX_BUCKETS) ?? BUCKETS[BUCKETS.length - 1];
  // Only steps that are over count, like the closed windows of real traffic.
  return {
    window: range.window ?? 'custom',
    from,
    to,
    bucketMillis,
    first: Math.ceil(from / STEP),
    end: Math.floor(Math.min(to, now) / STEP),
  };
}

export function sampleTimeseries(
  range: RangeParams,
  ruleSetId: string | undefined,
  now: number
): ApiTimeseries {
  const { window, from, to, bucketMillis, first, end } = readRange(range, now);
  const buckets: ApiBucket[] = [];
  for (let start = from - (from % bucketMillis); start < to; start += bucketMillis) {
    buckets.push({ start, allowed: 0, rejected: 0 });
  }
  for (let step = first; step < end; step++) {
    const bucket = buckets[Math.floor((step * STEP - buckets[0].start) / bucketMillis)];
    countStep(step).forEach((count, set) => {
      if (ruleSetId && SETS[set] !== ruleSetId) return;
      bucket.allowed += count.allowed;
      bucket.rejected += count.rejected;
    });
  }
  return { window, from, to, bucketMillis, buckets };
}

export function sampleOverview(range: RangeParams, now: number): ApiOverview {
  const { window, from, to, first, end } = readRange(range, now);
  const ruleSets = SETS.map((ruleSetId) => ({
    ruleSetId,
    total: 0,
    rejected: 0,
    rejectRate: 0,
    lastDecisionAt: null as number | null,
    trend: Array.from({ length: TREND_POINTS }, () => 0),
  }));
  for (let step = first; step < end; step++) {
    const point = Math.floor(((step * STEP - from) / (to - from)) * TREND_POINTS);
    countStep(step).forEach((count, set) => {
      if (count.allowed + count.rejected === 0) return;
      const entry = ruleSets[set];
      entry.total += count.allowed + count.rejected;
      entry.rejected += count.rejected;
      entry.lastDecisionAt = step * STEP + STEP / 2;
      entry.trend[point] += count.rejected;
    });
  }
  for (const entry of ruleSets) entry.rejectRate = entry.total ? entry.rejected / entry.total : 0;
  ruleSets.sort((a, b) => b.rejected - a.rejected || b.total - a.total);
  const total = ruleSets.reduce((sum, entry) => sum + entry.total, 0);
  const rejected = ruleSets.reduce((sum, entry) => sum + entry.rejected, 0);
  return { window, from, to, total, rejected, rejectRate: total ? rejected / total : 0, ruleSets };
}

export function sampleTopRejected(
  range: RangeParams,
  limit: number,
  ruleSetId: string | undefined,
  now: number
): ApiPrivateRejectedKey[] {
  const { first, end } = readRange(range, now);
  const rows: ApiPrivateRejectedKey[] = [];
  CALLERS.forEach((caller, index) => {
    // The real list knows callers by their user id only.
    if (!caller.burst || caller.kind !== 'user') return;
    if (ruleSetId && SETS[caller.set] !== ruleSetId) return;
    let rejected = 0;
    let lastRejectedAt = 0;
    for (let step = first; step < end; step++) {
      const found = burstStep(caller, index, step);
      if (!found?.rejected) continue;
      rejected += found.rejected;
      lastRejectedAt = step * STEP + STEP / 2;
    }
    if (rejected > 0) {
      rows.push({
        ruleSetId: SETS[caller.set],
        key: '****',
        k: caller.k,
        masked: true,
        rejected,
        lastRejectedAt,
      });
    }
  });
  return rows.sort((a, b) => b.rejected - a.rejected).slice(0, limit);
}

export function sampleLiveTraffic(now: number): ApiLiveTraffic {
  // The newest window closes a moment after its end, like the windows that the Admin API counts.
  const end = Math.floor((now - 1_000) / STEP);
  const windows: ApiLiveTraffic['windows'] = [];
  for (let step = end - STEPS_A_MINUTE; step < end; step++) {
    SETS.forEach((ruleSetId, set) => {
      const keys: ApiLiveTraffic['windows'][number]['keys'] = [];
      const samples: ApiLiveTraffic['windows'][number]['samples'] = [];
      CALLERS.forEach((caller, index) => {
        if (caller.set !== set) return;
        const found = callerStep(caller, index, step);
        if (!found || found.allowed + found.rejected === 0) return;
        const { k, kind, capacity } = caller;
        const { allowed, rejected, before, remaining } = found;
        const label = `${kind}:masked`;
        keys.push({ k, kind, label, allowed, rejected, minRemaining: remaining, capacity });
        const asked = allowed + rejected;
        for (let i = 0; i < asked; i++) {
          const passed = i < allowed;
          samples.push({
            timestamp: step * STEP + Math.floor(((i + noise(index + 100, step)) / asked) * STEP),
            k,
            kind,
            allowed: passed,
            remainingTokens: passed
              ? Math.round(before + ((remaining - before) * (i + 1)) / allowed)
              : 0,
            capacity,
          });
        }
      });
      if (keys.length === 0) return;
      windows.push({
        source: 'events',
        instance: 'sample',
        ruleSetId,
        windowStart: step * STEP,
        windowMillis: STEP,
        allowed: keys.reduce((sum, key) => sum + key.allowed, 0),
        rejected: keys.reduce((sum, key) => sum + key.rejected, 0),
        keys,
        others: { allowed: 0, rejected: 0 },
        endpoints: [],
        samples,
      });
    });
  }
  return { serverTime: now, windowMillis: STEP, windows };
}
