import { describe, expect, it } from 'vitest';

import { exceedsTokenBucket, largestTokenBucket, tokenBucketAdvice } from './tokenBucket';

const DAY = 86400;

describe('the largest token bucket', () => {
  it.each([
    [1, 9007199254],
    [60, 150119987],
    [3600, 2501999],
    [DAY, 104249],
    [7 * DAY, 14892],
    [30 * DAY, 3474],
  ])('in %i seconds is what the Admin API and the services accept', (windowSeconds, largest) => {
    expect(largestTokenBucket(windowSeconds)).toBe(largest);
    expect(exceedsTokenBucket({ windowSeconds, capacity: largest })).toBe(false);
    expect(exceedsTokenBucket({ windowSeconds, capacity: largest + 1 })).toBe(true);
  });

  it('does not bind the other algorithms or a limit that is not filled in yet', () => {
    const limit = { windowSeconds: DAY, capacity: 1_000_000 };
    expect(exceedsTokenBucket({ ...limit, algorithm: 'TOKEN_BUCKET' })).toBe(true);
    expect(exceedsTokenBucket({ ...limit, algorithm: 'SLIDING_WINDOW' })).toBe(false);
    expect(exceedsTokenBucket({ ...limit, algorithm: 'FIXED_WINDOW' })).toBe(false);
    expect(exceedsTokenBucket({ windowSeconds: 0, capacity: 5 })).toBe(false);
    expect(exceedsTokenBucket({ windowSeconds: DAY, capacity: NaN })).toBe(false);
  });
});

it('advises the sliding window only as long as Redis remembers it', () => {
  const advice = (days: number) =>
    tokenBucketAdvice({ windowSeconds: days * DAY, capacity: 1_000_000 }, 'ko');
  expect(advice(1)).toBe(
    'Redis를 쓰는 서비스에서 토큰 버킷은 24시간에 최대 104,249회까지 됩니다. 더 큰 한도에는 슬라이딩 윈도우나 고정 윈도우를 고르세요.'
  );
  expect(advice(7)).toContain('슬라이딩 윈도우');
  expect(advice(8)).not.toContain('슬라이딩 윈도우');
});
