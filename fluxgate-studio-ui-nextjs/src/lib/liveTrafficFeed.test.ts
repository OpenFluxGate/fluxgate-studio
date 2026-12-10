import { describe, expect, it } from 'vitest';

import { type ApiLiveTraffic } from './api';
import { OTHERS, rateOf } from './liveFeed';
import { liveTrafficFeed } from './liveTrafficFeed';

const key = (k: string, allowed: number, rejected = 0) => ({
  k,
  kind: 'user',
  label: 'user:pr****er',
  allowed,
  rejected,
  minRemaining: 0,
  capacity: 50,
});
const window = (start: number, instance = 'studio-events'): ApiLiveTraffic['windows'][number] => ({
  source: 'events',
  instance,
  ruleSetId: 'api',
  windowStart: start,
  windowMillis: 5000,
  allowed: 15,
  rejected: 5,
  keys: [key('user#a', 10, 5), key('user#b', 3)],
  others: { allowed: 2, rejected: 0 },
  endpoints: [],
  samples: [
    {
      timestamp: start + 10,
      k: 'user#a',
      kind: 'user',
      allowed: true,
      remainingTokens: 10,
      capacity: 50,
    },
  ],
});
describe('private live traffic feed', () => {
  it.each([false, true])(
    'keeps same id and scope buckets in different sets separate in either order, reversed %s',
    (reverse) => {
      const keys = ['ip#0826721bb4451b6d1beab24f', 'ip#013b5a61e65041c1d24b7982'];
      const inputs = ['a', 'b'].map((ruleSetId, index) => {
        const item = window(55000, 'first');
        item.ruleSetId = ruleSetId;
        item.source = 'starter';
        item.allowed = 1;
        item.rejected = 0;
        item.others = { allowed: 0, rejected: 0 };
        item.keys = [{ ...key(keys[index], 1), kind: 'ip', label: '203.0.113.x' }];
        item.samples[0].k = keys[index];
        return item;
      });
      inputs.push({ ...inputs[0], instance: 'second' });
      if (reverse) inputs.reverse();
      const data = { serverTime: 60000, windowMillis: 5000, windows: inputs };
      const client = liveTrafficFeed(data, 'client');
      const set = liveTrafficFeed(data, 'set');
      expect(client?.ruleSets).toEqual(keys);
      expect(client?.windows.at(-1)?.sets).toEqual({
        [keys[0]]: { allowed: 2, rejected: 0 },
        [keys[1]]: { allowed: 1, rejected: 0 },
      });
      expect(set?.windows.at(-1)?.sets).toEqual({
        a: { allowed: 2, rejected: 0 },
        b: { allowed: 1, rejected: 0 },
      });
      expect(rateOf(client?.windows.at(-1))).toEqual(rateOf(set?.windows.at(-1)));
      expect(client?.samples?.map((s) => s.ruleSetId).sort()).toEqual(
        [keys[0], keys[0], keys[1]].sort()
      );
      expect(new Set(client?.samples?.map((s) => s.id)).size).toBe(3);
      expect(client?.labels?.[keys[0]]).not.toBe(client?.labels?.[keys[1]]);
    }
  );

  it('preserves per client counts across instances and places truncated keys in others', () => {
    const data = {
      serverTime: 60000,
      windowMillis: 5000,
      windows: [window(55000), window(55000, 'second')],
    };
    const feed = liveTrafficFeed(data, 'client');
    expect(feed?.windows).toHaveLength(12);
    expect(feed?.windows.at(-1)?.sets).toEqual({
      'user#a': { allowed: 20, rejected: 10 },
      'user#b': { allowed: 6, rejected: 0 },
      [OTHERS]: { allowed: 4, rejected: 0 },
    });
    expect(rateOf(feed?.windows.at(-1))).toEqual({ allowed: 6, rejected: 2 });
    expect(feed?.labels?.['user#a']).toContain('user:pr****er');
    expect(feed?.samples?.map((s) => s.ratio)).toEqual([0.2, 0.2]);
    expect(new Set(feed?.samples?.map((s) => s.id)).size).toBe(2);
    expect(feed?.hottest?.used).toBe(100);
  });
  it('uses one rule set group and the same totals when grouping changes', () => {
    const data = { serverTime: 60000, windowMillis: 5000, windows: [window(55000)] };
    const client = liveTrafficFeed(data, 'client');
    const set = liveTrafficFeed(data, 'set');
    expect(set?.ruleSets).toEqual(['api']);
    expect(rateOf(set?.windows.at(-1))).toEqual(rateOf(client?.windows.at(-1)));
    expect(set?.samples?.[0].ruleSetId).toBe('api');
  });
  it('ranks the recent thirty seconds and accounts for keys beyond the top six', () => {
    const recent = window(55000);
    recent.keys = Array.from({ length: 8 }, (_, i) => key('user#' + i, i + 1));
    recent.allowed = 36;
    recent.rejected = 0;
    recent.others.allowed = 0;
    const feed = liveTrafficFeed(
      { serverTime: 60000, windowMillis: 5000, windows: [recent] },
      'client'
    );
    expect(feed?.ruleSets).toHaveLength(6);
    expect(feed?.windows.at(-1)?.sets[OTHERS].allowed).toBe(3);
    expect(rateOf(feed?.windows.at(-1)).allowed).toBe(36 / 5);
  });
  it('uses the latest published window while the next closed window is still being aggregated', () => {
    const feed = liveTrafficFeed(
      { serverTime: 65001, windowMillis: 5000, windows: [window(55000)] },
      'client'
    );
    expect(feed?.windows.at(-1)?.start).toBe(55000);
    expect(rateOf(feed?.windows.at(-1))).toEqual({ allowed: 3, rejected: 1 });
  });
  it('keeps unavailable capacity unknown and ignores samples outside the horizon', () => {
    const recent = window(55000);
    recent.keys.forEach((k) => {
      k.capacity = 0;
    });
    recent.samples[0].capacity = null;
    expect(
      liveTrafficFeed({ serverTime: 60000, windowMillis: 5000, windows: [recent] }, 'client')
        ?.samples?.[0].ratio
    ).toBeNull();
    expect(
      liveTrafficFeed(
        {
          serverTime: 60000,
          windowMillis: 5000,
          windows: [window(-10000), { ...window(55000), samples: [] }],
        },
        'client'
      )?.samples
    ).toEqual([]);
    expect(liveTrafficFeed(undefined, 'client')).toBeNull();
  });
});
