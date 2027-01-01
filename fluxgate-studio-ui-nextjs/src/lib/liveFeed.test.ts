import { describe, expect, it } from 'vitest';

import { type ApiDecisionEvent, type ApiRule, type ApiTimeseries } from './api';
import {
  aggregateFeed,
  arrowScale,
  breaches,
  maskKey,
  niceMax,
  OTHERS,
  rateOf,
  ruleCapacities,
  topRuleSets,
} from './liveFeed';

const series = (buckets: [number, number, number][], to = 40_000): ApiTimeseries => ({
  window: '5m',
  from: 0,
  to,
  bucketMillis: 10_000,
  buckets: buckets.map(([start, allowed, rejected]) => ({ start, allowed, rejected })),
});

const rule = (id: string, ruleSetId: string, capacities: number[]): ApiRule => ({
  id,
  name: id,
  enabled: true,
  scope: 'PER_IP',
  keyStrategyId: 'ip',
  onLimitExceedPolicy: 'REJECT_REQUEST',
  bands: capacities.map((capacity) => ({ windowSeconds: 1, capacity, label: null })),
  ruleSetId,
  tags: [],
  attributes: {},
  version: 1,
});

const event = (id: string, allowed: boolean, remainingTokens: number | null): ApiDecisionEvent => ({
  id,
  occurredAt: 1_000,
  ruleSetId: 'api',
  ruleId: 'per-ip',
  allowed,
  remainingTokens,
  retryAfterMillis: null,
});

describe('live feed', () => {
  it('masks keys the way the Admin API masks them for readers', () => {
    expect(maskKey('203.0.113.24')).toBe('20****24');
    expect(maskKey('abcd')).toBe('****');
  });

  it('splits settled buckets by rule set and keeps the rest in others', () => {
    const feed = aggregateFeed({
      total: series(
        [
          [0, 10, 0],
          [10_000, 20, 4],
          [30_000, 9, 9],
        ],
        35_000
      ),
      bySet: [{ ruleSetId: 'api', series: series([[10_000, 15, 4]]) }],
      ruleSets: ['api'],
      events: null,
      capacities: {},
      updatedAt: 5,
    });
    // The bucket starting at 30 s ends after the series end, so it is still being counted.
    expect(feed?.windows.map((window) => window.start)).toEqual([0, 10_000]);
    expect(feed?.windows[1].sets).toEqual({
      api: { allowed: 15, rejected: 4 },
      [OTHERS]: { allowed: 5, rejected: 0 },
    });
    expect(feed?.samples).toBeNull();
    expect(rateOf(feed?.windows[1], 'api')).toEqual({ allowed: 1.5, rejected: 0.4 });
    expect(rateOf(feed?.windows[1])).toEqual({ allowed: 2, rejected: 0.4 });
  });

  it('gives samples a height from the smallest band of their rule', () => {
    const capacities = ruleCapacities([rule('per-ip', 'api', [20, 600])]);
    const feed = aggregateFeed({
      total: series([]),
      bySet: [],
      ruleSets: [],
      events: [event('a', true, 5), event('b', false, 0), event('c', true, null)],
      capacities,
      updatedAt: 0,
    });
    expect(feed?.samples?.map((sample) => sample.ratio)).toEqual([0.25, 0, null]);
  });

  it('orders rule sets by volume and flags critical reject rates', () => {
    expect(
      topRuleSets({
        window: '5m',
        from: 0,
        to: 1,
        total: 0,
        rejected: 0,
        rejectRate: 0,
        ruleSets: [
          { ruleSetId: 'b', total: 5, rejected: 0, rejectRate: 0, lastDecisionAt: null, trend: [] },
          { ruleSetId: 'a', total: 9, rejected: 0, rejectRate: 0, lastDecisionAt: null, trend: [] },
        ],
      })
    ).toEqual(['a', 'b']);
    const feed = aggregateFeed({
      total: series([[0, 100, 12]]),
      bySet: [
        { ruleSetId: 'api', series: series([[0, 40, 10]]) },
        { ruleSetId: 'web', series: series([[0, 60, 2]]) },
      ],
      ruleSets: ['api', 'web'],
      events: null,
      capacities: {},
      updatedAt: 0,
    });
    expect(breaches(feed).map((entry) => entry.ruleSetId)).toEqual(['api']);
  });

  it('picks round scales', () => {
    expect(arrowScale(0, 36)).toBe(1);
    expect(arrowScale(30, 36)).toBe(1);
    expect(arrowScale(100, 36)).toBe(5);
    expect(arrowScale(4000, 36)).toBe(200);
    expect(niceMax(3)).toBe(4);
    expect(niceMax(130)).toBe(200);
    // A dial names every quarter of its scale.
    for (const value of [0, 4, 4.1, 8, 8.1, 10, 20, 21, 41, 81, 100, 450, 1100, 7300]) {
      const max = niceMax(value);
      expect(max).toBeGreaterThanOrEqual(value);
      expect(Number.isInteger(max / 4)).toBe(true);
    }
  });
});
