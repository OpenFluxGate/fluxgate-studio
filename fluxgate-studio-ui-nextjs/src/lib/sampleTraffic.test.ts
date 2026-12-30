import { describe, expect, it } from 'vitest';

import {
  sampleLiveTraffic,
  sampleOverview,
  sampleTimeseries,
  sampleTopRejected,
} from './sampleTraffic';

const NOW = Date.UTC(2026, 11, 30, 12, 34, 56, 789);
const HOUR = 3_600_000;
const sum = (buckets: { allowed: number; rejected: number }[]) =>
  buckets.reduce(
    (all, bucket) => ({
      allowed: all.allowed + bucket.allowed,
      rejected: all.rejected + bucket.rejected,
    }),
    { allowed: 0, rejected: 0 }
  );

describe('sample traffic', () => {
  it('gives the same numbers for the same moment', () => {
    for (const window of ['5m', '1h', '24h']) {
      expect(sampleTimeseries({ window }, undefined, NOW)).toEqual(
        sampleTimeseries({ window }, undefined, NOW)
      );
    }
    expect(sampleLiveTraffic(NOW)).toEqual(sampleLiveTraffic(NOW));
  });

  it('agrees between the cards, the chart, the table and the list of keys', () => {
    for (const window of ['5m', '15m', '1h', '6h', '24h']) {
      const range = { window };
      const overview = sampleOverview(range, NOW);
      const all = sum(sampleTimeseries(range, undefined, NOW).buckets);
      expect(all.allowed + all.rejected).toBe(overview.total);
      expect(all.rejected).toBe(overview.rejected);
      for (const set of overview.ruleSets) {
        const one = sum(sampleTimeseries(range, set.ruleSetId, NOW).buckets);
        expect(one.allowed + one.rejected).toBe(set.total);
        expect(one.rejected).toBe(set.rejected);
        expect(set.trend).toHaveLength(12);
        expect(set.trend.reduce((a, b) => a + b, 0)).toBe(set.rejected);
        const keys = sampleTopRejected(range, 100, set.ruleSetId, NOW);
        const byKey = keys.reduce((a, key) => a + key.rejected, 0);
        // Only callers with a user id are on the list, and the sign in rule set knows addresses.
        expect(byKey).toBe(set.ruleSetId === 'login-api' ? 0 : set.rejected);
      }
    }
  });

  it('cuts a range into the buckets that the Admin API uses', () => {
    const lengths = { '5m': 10_000, '15m': 10_000, '1h': 30_000, '6h': 300_000, '24h': 900_000 };
    for (const [window, bucketMillis] of Object.entries(lengths)) {
      const series = sampleTimeseries({ window }, undefined, NOW);
      expect(series.bucketMillis).toBe(bucketMillis);
      expect(series.buckets[0].start).toBe(series.from - (series.from % bucketMillis));
      expect(series.buckets.length).toBeLessThanOrEqual(121);
      const last = series.buckets[series.buckets.length - 1].start;
      expect(last).toBeLessThan(series.to);
      expect(last + bucketMillis).toBeGreaterThanOrEqual(series.to);
    }
  });

  it('counts nothing outside the range or after the present moment', () => {
    const from = NOW - 2 * HOUR;
    const range = { from: String(from), to: String(from + HOUR) };
    const past = sampleOverview(range, NOW);
    expect(past.total).toBeGreaterThan(0);
    for (const set of past.ruleSets) expect(set.lastDecisionAt!).toBeLessThan(from + HOUR);
    const ahead = { from: String(NOW), to: String(NOW + HOUR) };
    expect(sampleOverview(ahead, NOW).total).toBe(0);
    expect(sampleTopRejected(ahead, 10, undefined, NOW)).toEqual([]);
  });

  it('shows rejected requests in every hour of a day, but not too many', () => {
    for (let hour = 0; hour < 24; hour++) {
      const { rejectRate, total } = sampleOverview({ window: '1h' }, NOW - hour * HOUR);
      expect(total).toBeGreaterThan(5_000);
      expect(rejectRate).toBeGreaterThan(0.01);
      expect(rejectRate).toBeLessThan(0.12);
    }
  });

  it('fills the live panels with the same requests as the chart', () => {
    const live = sampleLiveTraffic(NOW);
    const starts = live.windows.map((window) => window.windowStart);
    const from = Math.min(...starts);
    const to = Math.max(...starts) + live.windowMillis;
    expect(to).toBeLessThanOrEqual(NOW);
    expect(to - from).toBe(60_000);
    const series = sampleTimeseries({ from: String(from), to: String(to) }, undefined, NOW);
    expect(sum(live.windows)).toEqual(sum(series.buckets));
    for (const window of live.windows) {
      expect(window.samples).toHaveLength(window.allowed + window.rejected);
      for (const key of window.keys) expect(key.k).toMatch(/^(ip|user)#[a-f0-9]{24}$/);
      for (const sample of window.samples) {
        expect(sample.timestamp).toBeGreaterThanOrEqual(window.windowStart);
        expect(sample.timestamp).toBeLessThan(window.windowStart + window.windowMillis);
        expect(sample.remainingTokens!).toBeGreaterThanOrEqual(0);
        expect(sample.remainingTokens!).toBeLessThanOrEqual(sample.capacity!);
        if (!sample.allowed) expect(sample.remainingTokens).toBe(0);
      }
    }
  });

  it('names keys the way the private list of the Admin API does', () => {
    const rows = sampleTopRejected({ window: '24h' }, 3, undefined, NOW);
    expect(rows).toHaveLength(3);
    for (const row of rows) {
      expect(row).toMatchObject({ masked: true, key: '****' });
      expect(row.k).toMatch(/^user#[a-f0-9]{24}$/);
    }
  });
});
