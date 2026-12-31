import { describe, expect, it } from 'vitest';

import { type RateBand, type Rule } from '@/modules/admin/types';

import { type Locale } from './i18n';
import { diffRules } from './ruleDiff';

const minute: RateBand = {
  windowSeconds: 60,
  capacity: 30,
  label: '',
  algorithm: 'TOKEN_BUCKET',
};
const hour: RateBand = {
  windowSeconds: 3600,
  capacity: 100000,
  label: 'hourly',
  algorithm: 'SLIDING_WINDOW',
};
const rule: Rule = {
  id: 'r1',
  name: 'Rule',
  enabled: true,
  scope: 'PER_USER',
  keyStrategyId: 'userId',
  onLimitExceedPolicy: 'REJECT_REQUEST',
  bands: [minute, hour],
  ruleSetId: 'set',
  tags: ['a'],
  attributes: {},
  version: 1,
};
const rows = (before: Rule | null, after: Partial<Rule>, locale?: Locale) =>
  diffRules(before, after, locale).map((change) => [change.label, change.before, change.after]);

describe('diffRules', () => {
  it('lists only what changes', () => {
    expect(rows(rule, { ...rule, bands: [{ ...minute, capacity: 20 }, hour] })).toEqual([
      ['Limit per 1 min', '30', '20 (×0.67)'],
    ]);
    expect(
      rows(rule, { ...rule, enabled: false, scope: 'PER_IP', bands: [hour, minute] }, 'ko')
    ).toEqual([
      ['상태', '켜짐', '꺼짐'],
      ['대상', '사용자별', 'IP별'],
    ]);
    expect(rows(rule, { ...rule })).toEqual([]);
  });

  it('gives every changed part of a limit its own row', () => {
    const changed: RateBand = {
      windowSeconds: 60,
      capacity: 2000,
      label: 'burst',
      algorithm: 'FIXED_WINDOW',
    };
    expect(rows(rule, { ...rule, bands: [changed, hour] }, 'ko')).toEqual([
      ['1분 한도', '30회', '2,000회 (66.7배)'],
      ['1분 한도 · 알고리즘', '토큰 버킷', '고정 윈도우'],
      ['1분 한도 · 이름', '', 'burst'],
    ]);
    expect(rows(rule, { ...rule, bands: [minute, { ...hour, label: '' }] })).toEqual([
      ['100,000 per 1 h · Name', 'hourly', ''],
    ]);
  });

  it.each([
    [100, 200, '200 (×2)'],
    [100, 105, '105 (×1.05)'],
    [100, 20, '20 (×0.2)'],
    [1000000, 1, '1 (×0.000001)'],
    [1, 1500, '1,500 (×1,500)'],
    [1000, 1001, '1,001'],
    [1000, 999, '999'],
  ])('tells how many times as large a limit gets from %d to %d', (from, to, shown) => {
    const limit = (capacity: number) => ({ ...rule, bands: [{ ...minute, capacity }] });
    expect(rows(limit(from), limit(to))).toEqual([
      ['Limit per 1 min', from.toLocaleString('en-US'), shown],
    ]);
  });

  it('shows a limit that comes or goes as a whole', () => {
    const daily: RateBand = {
      windowSeconds: 86400,
      capacity: 1000000,
      label: '',
      algorithm: 'FIXED_WINDOW',
      quotaPeriod: 'DAILY',
    };
    expect(rows(rule, { ...rule, bands: [daily, minute] })).toEqual([
      ['Limit per 1 h', '100,000 (hourly, Sliding window)', ''],
      ['Limit per 24 h', '', '1,000,000 (Fixed window, calendar day)'],
    ]);
    // Another window is another limit, also when the name stays.
    expect(
      rows(rule, { ...rule, bands: [minute, { ...hour, windowSeconds: 7200 }] }, 'ko')
    ).toEqual([
      ['1시간 한도', '100,000회 (hourly, 슬라이딩 윈도우)', ''],
      ['2시간 한도', '', '100,000회 (hourly, 슬라이딩 윈도우)'],
    ]);
  });

  it('keeps two limits with the same window apart by their names', () => {
    const twice = {
      ...rule,
      bands: [
        { ...minute, label: 'a' },
        { ...minute, label: 'b' },
      ],
    };
    expect(rows(twice, { ...twice, bands: [twice.bands[1]] })).toEqual([
      ['Limit per 1 min', '30 (a, Token bucket)', ''],
    ]);
    expect(rows(twice, { ...twice, bands: [{ ...minute, label: 'c' }, twice.bands[0]] })).toEqual([
      ['30 per 1 min · Name', 'b', 'c'],
    ]);
  });

  it('shows a new rule without the fields that stay empty', () => {
    expect(rows(null, { ...rule, bands: [minute], ruleSetId: '', tags: [] })).toEqual([
      ['Name', '', 'Rule'],
      ['Status', '', 'on'],
      ['Target', '', 'Per user'],
      ['Key', '', 'User ID'],
      ['When exceeded', '', 'Reject (429)'],
      ['Limit per 1 min', '', '30 (Token bucket)'],
    ]);
    expect(rows({ ...rule, ruleSetId: null }, { ...rule, ruleSetId: '' })).toEqual([]);
  });

  it('writes out lists that read the same', () => {
    expect(rows({ ...rule, tags: ['a, b'] }, { ...rule, tags: ['a', 'b'] })).toEqual([
      ['Tags', '["a, b"]', '["a","b"]'],
    ]);
  });

  it('writes out texts that differ only in spaces', () => {
    expect(rows(rule, { ...rule, name: 'Rule ' })).toEqual([['Name', '"Rule"', '"Rule "']]);
    expect(rows({ ...rule, name: 'a b' }, { ...rule, name: 'a  b' })).toEqual([
      ['Name', '"a b"', '"a  b"'],
    ]);
    expect(rows(rule, { ...rule, bands: [{ ...minute, label: ' ' }, hour] })).toEqual([
      ['30 per 1 min · Name', '""', '" "'],
    ]);
  });
});
