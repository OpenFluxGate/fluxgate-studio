import { describe, expect, it } from 'vitest';

import {
  formatAgo,
  formatBucket,
  formatCount,
  formatHourMinute,
  formatMonthDay,
  formatPercent,
  formatTimestamp,
} from './format';

describe('format', () => {
  const now = 1_794_600_000_000;

  it('formats elapsed time in the largest whole unit', () => {
    expect(formatAgo(now - 3_000, now, 'en')).toBe('3s ago');
    expect(formatAgo(now - 120_000, now, 'ko')).toBe('2분 전');
    expect(formatAgo(now - 7_200_000, now, 'en')).toBe('2h ago');
    expect(formatAgo(now - 172_800_000, now, 'en')).toBe('2d ago');
    expect(formatAgo(now + 5_000, now, 'en')).toBe('0s ago');
  });

  it('formats rates and counts', () => {
    expect(formatPercent(0.029)).toBe('2.9%');
    expect(formatPercent(0)).toBe('0.0%');
    expect(formatCount(61634)).toBe('61,634');
  });

  it('rounds half of the last digit up for every share of two counts', () => {
    expect(formatPercent(3 / 16)).toBe('18.8%');
    expect(formatPercent(23 / 80)).toBe('28.8%');
    expect(formatPercent(0.6 / 3.2)).toBe('18.8%');
    for (let total = 1; total <= 400; total++)
      for (let rejected = 0; rejected <= total; rejected++) {
        const tenths = Math.floor((2000 * rejected + total) / (2 * total));
        expect(formatPercent(rejected / total)).toBe(`${Math.floor(tenths / 10)}.${tenths % 10}%`);
      }
  });
});

describe('time formatting for panels', () => {
  it('names bucket sizes', () => {
    expect(formatBucket(10_000)).toBe('10s');
    expect(formatBucket(300_000)).toBe('5m');
    expect(formatBucket(3_600_000)).toBe('1h');
    expect(formatBucket(30_000, 'ko')).toBe('30초');
    expect(formatBucket(900_000, 'ko')).toBe('15분');
    expect(formatBucket(7_200_000, 'ko')).toBe('2시간');
  });

  it('formats a full local timestamp', () => {
    const ts = new Date(2026, 10, 14, 5, 3, 9).getTime();
    expect(formatTimestamp(ts)).toBe('2026-11-14 05:03:09');
    expect(formatHourMinute(ts)).toBe('05:03');
    expect(formatMonthDay(ts)).toBe('11-14');
  });
});
