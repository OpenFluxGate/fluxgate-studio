import { type ApiLiveTraffic } from './api';
import { type LiveCount, type LiveFeed, type LiveSample, MAX_SETS, OTHERS } from './liveFeed';

export function liveTrafficFeed(
  data: ApiLiveTraffic | undefined,
  grouping: 'set' | 'client'
): LiveFeed | null {
  if (!data) return null;
  const totals = new Map<string, number>();
  const labels: Record<string, string> = {};
  const end = data.windows.length
    ? Math.max(...data.windows.map((window) => window.windowStart + window.windowMillis))
    : Math.floor(data.serverTime / data.windowMillis) * data.windowMillis;
  for (const window of data.windows) {
    if (window.windowStart < end - 30000) continue;
    if (grouping === 'set')
      totals.set(
        window.ruleSetId,
        (totals.get(window.ruleSetId) ?? 0) + window.allowed + window.rejected
      );
    else
      for (const key of window.keys) {
        // The API fingerprint includes the normalized rule set and rule id and excludes the instance.
        totals.set(key.k, (totals.get(key.k) ?? 0) + key.allowed + key.rejected);
        labels[key.k] = `${key.label} · ${key.k.split('#')[1]?.slice(0, 6) ?? ''}`;
      }
  }
  const ruleSets = [...totals.entries()]
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
    .slice(0, MAX_SETS)
    .map(([id]) => id);
  const top = new Set(ruleSets);
  const byTime = new Map<number, Record<string, LiveCount>>();
  for (let at = end - 60000; at < end; at += data.windowMillis) byTime.set(at, {});
  const samples: LiveSample[] = [];
  let hottest: LiveFeed['hottest'] = null;
  for (const window of data.windows) {
    const sets = byTime.get(window.windowStart);
    if (!sets) continue;
    const add = (id: string, count: LiveCount) => {
      const group = top.has(id) ? id : OTHERS;
      const previous = sets[group] ?? { allowed: 0, rejected: 0 };
      sets[group] = {
        allowed: previous.allowed + count.allowed,
        rejected: previous.rejected + count.rejected,
      };
    };
    if (grouping === 'set') add(window.ruleSetId, window);
    else {
      for (const key of window.keys) add(key.k, key);
      if (window.others.allowed + window.others.rejected > 0) add(OTHERS, window.others);
    }
    for (const key of window.keys) {
      if (key.capacity && key.minRemaining !== null && window.windowStart >= end - 10000) {
        const used = Math.max(0, Math.min(100, (1 - key.minRemaining / key.capacity) * 100));
        if (!hottest || used > hottest.used)
          hottest = { used, ruleSetId: `${key.label} · ${key.k.split('#')[1]?.slice(0, 6) ?? ''}` };
      }
    }
    window.samples.forEach((sample, index) => {
      const id = grouping === 'set' ? window.ruleSetId : sample.k;
      samples.push({
        id: `${window.source}:${window.instance}:${window.ruleSetId}:${window.windowStart}:${index}`,
        t: sample.timestamp,
        ruleSetId: top.has(id) ? id : OTHERS,
        allowed: sample.allowed,
        ratio: !sample.allowed
          ? 0
          : sample.capacity && sample.remainingTokens !== null
            ? Math.max(0, Math.min(1, sample.remainingTokens / sample.capacity))
            : null,
      });
    });
  }
  return {
    source: 'live',
    grouping,
    labels,
    hottest,
    updatedAt: data.serverTime,
    windowMillis: data.windowMillis,
    windows: [...byTime].map(([start, sets]) => ({ start, millis: data.windowMillis, sets })),
    ruleSets,
    samples: samples.sort((a, b) => a.t - b.t),
  };
}
