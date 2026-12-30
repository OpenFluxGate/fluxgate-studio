import { describe, expect, it } from 'vitest';

import { describeBand, formatLimit, formatPeriod } from './ruleMeaning';

describe('rule meaning', () => {
  it('describes a whole second refill period', () => {
    expect(describeBand({ windowSeconds: 60, capacity: 30 }, 'ko')).toBe(
      '처음 30회 연속, 이후 2초마다 1회'
    );
    expect(describeBand({ windowSeconds: 60, capacity: 30 }, 'en')).toBe(
      '30 at once, then 1 every 2s'
    );
  });

  it('switches to minutes and hours on exact multiples', () => {
    expect(formatPeriod(120, 'ko')).toBe('2분');
    expect(formatPeriod(3600, 'ko')).toBe('1시간');
    expect(describeBand({ windowSeconds: 600, capacity: 5 }, 'ko')).toBe(
      '처음 5회 연속, 이후 2분마다 1회'
    );
  });

  it('counts in days from two whole days on', () => {
    expect(formatPeriod(86400, 'en')).toBe('24 h');
    expect(formatPeriod(129600, 'ko')).toBe('36시간');
    expect(formatPeriod(172800, 'ko')).toBe('2일');
    expect(formatLimit({ windowSeconds: 2592000, capacity: 1000 }, 'en')).toBe('1,000 per 30 days');
  });

  it('rounds fractional periods and says so', () => {
    expect(describeBand({ windowSeconds: 60, capacity: 7 }, 'ko')).toBe(
      '처음 7회 연속, 이후 약 8.6초마다 1회'
    );
    expect(formatPeriod(8.57, 'en')).toBe('about 8.6s');
  });

  it('returns nothing for an incomplete band', () => {
    expect(describeBand({ windowSeconds: 0, capacity: 5 }, 'en')).toBe('');
    expect(describeBand({ windowSeconds: 60, capacity: 0 }, 'en')).toBe('');
  });

  it('describes sliding, fixed and calendar windows by their own meaning', () => {
    const band = { windowSeconds: 60, capacity: 30 };
    expect(describeBand({ ...band, algorithm: 'TOKEN_BUCKET' }, 'en')).toBe(
      '30 at once, then 1 every 2s'
    );
    expect(describeBand({ ...band, algorithm: 'SLIDING_WINDOW' }, 'en')).toBe(
      'At most 30 in any 1 min'
    );
    expect(describeBand({ ...band, algorithm: 'SLIDING_WINDOW' }, 'ko')).toBe(
      '최근 1분 동안 최대 30회'
    );
    expect(describeBand({ ...band, algorithm: 'FIXED_WINDOW' }, 'ko')).toBe(
      '1분 단위로 30회, 구간이 바뀌면 처음부터 셈'
    );
    expect(
      describeBand(
        { windowSeconds: 86400, capacity: 1000, algorithm: 'FIXED_WINDOW', quotaPeriod: 'DAILY' },
        'en'
      )
    ).toBe('1,000 per calendar day, counted from zero when it starts');
    expect(
      describeBand(
        { windowSeconds: 86400, capacity: 1000, algorithm: 'FIXED_WINDOW', quotaPeriod: 'YEARLY' },
        'ko'
      )
    ).toBe('YEARLY 1,000회, 기간이 바뀌면 처음부터 셈');
  });

  it('formats the compact limit', () => {
    expect(formatLimit({ windowSeconds: 600, capacity: 5 }, 'ko')).toBe('10분 5회');
    expect(formatLimit({ windowSeconds: 60, capacity: 30 })).toBe('30 per 1 min');
  });
});
