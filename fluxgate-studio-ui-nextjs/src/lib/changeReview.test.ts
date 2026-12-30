import { describe, expect, it } from 'vitest';

import { type RateBand, type Rule } from '@/modules/admin/types';

import { type ApiOverview } from './api';
import {
  changedRuleSet,
  changeFacts,
  changeWarnings,
  reviewChange,
  trafficFact,
} from './changeReview';

const limit = (
  windowSeconds: number,
  capacity: number,
  algorithm: RateBand['algorithm'] = 'TOKEN_BUCKET'
): RateBand => ({ windowSeconds, capacity, label: '', algorithm });
const rule: Rule = {
  id: 'login-per-ip',
  name: 'Login',
  enabled: true,
  scope: 'PER_IP',
  keyStrategyId: 'ip',
  onLimitExceedPolicy: 'REJECT_REQUEST',
  bands: [limit(60, 10), limit(3600, 200)],
  ruleSetId: 'login-api',
  tags: [],
  attributes: {},
  version: 1,
};
const perUser: Rule = {
  ...rule,
  id: 'login-per-user',
  scope: 'PER_USER',
  keyStrategyId: 'userId',
  bands: [limit(60, 5)],
};
const quiet = { published: false, deniedKeys: 0 };
const off = { ...rule, enabled: false };

const NO_RULE_LEFT = 'No enabled rule is left';
const DENIED = 'The deny list of this rule set holds 1,200 keys';
const DENIED_FEW = 'The deny list of this rule set holds 3 keys';
const NEW_SET = 'The rule set login-api has no rule yet';
const EVERY_REQUEST = 'The new rule applies to every request';
const PUBLISHED = 'This rule set has a published policy';
const UNKNOWN = 'Studio could not find out';
const LOADING = 'Checking whether';
const LARGE = 'by a factor of 5 or more';
const STAYS_OFF = 'This rule is off after saving';
const FORGOTTEN = 'forget the count';

describe('warnings before a rule is saved', () => {
  const warn = (
    before: Rule | null,
    after: Rule,
    others: Rule[] = [],
    status: Parameters<typeof changeWarnings>[2] = quiet
  ) => changeWarnings({ before, after }, [...(before ? [before] : []), ...others], status, 'en');
  const expectOnly = (warnings: string[], ...starts: string[]) => {
    expect(warnings).toHaveLength(starts.length);
    starts.forEach((start, index) => expect(warnings[index]).toContain(start));
  };

  it('stays silent about an ordinary change', () => {
    const bands = [limit(60, 20), rule.bands[1], limit(86_400, 1000)];
    expect(warn(rule, { ...rule, name: 'New', bands })).toEqual([]);
  });

  it('tells when nothing limits the rule set any more', () => {
    expectOnly(warn(rule, off), NO_RULE_LEFT);
    expectOnly(warn(rule, off, [{ ...perUser, enabled: false }]), NO_RULE_LEFT);
    expectOnly(warn(rule, off, [{ ...perUser, ruleSetId: 'other' }]), NO_RULE_LEFT);
    expect(warn(rule, off, [perUser])).toEqual([]);
    expect(warn(off, rule)).toEqual([]);
  });

  it('tells that a rule which is off afterwards limits nothing', () => {
    expectOnly(warn(off, { ...off, bands: [limit(60, 5), rule.bands[1]] }), STAYS_OFF);
    expectOnly(warn(null, off), NEW_SET, STAYS_OFF);
    // What it lets pass does not matter then.
    expectOnly(warn(off, { ...off, bands: [rule.bands[0]] }), STAYS_OFF);
  });

  it('tells when no enabled rule compares the denied keys any more', () => {
    const denied = { published: false, deniedKeys: 1200 };
    const userOff = { ...perUser, enabled: false };
    expectOnly(warn(rule, off, [perUser], denied), DENIED);
    expectOnly(warn(perUser, userOff, [], denied), NO_RULE_LEFT, DENIED);
    expectOnly(warn(rule, { ...rule, scope: 'PER_USER' }, [perUser], denied), DENIED);
    expect(warn(rule, off, [{ ...rule, id: 'second' }], denied)).toEqual([]);
    expect(warn(rule, { ...rule, name: 'New' }, [perUser], denied)).toEqual([]);
    const tenant = { ...rule, scope: 'CUSTOM' as const, keyStrategyId: 'tenant' };
    const region = { ...tenant, id: 'region', keyStrategyId: 'region' };
    expectOnly(warn(tenant, { ...tenant, enabled: false }, [region], denied), DENIED);
    // Without an enabled rule services compare the IP, until a rule that counts something else is on.
    expectOnly(warn(rule, off, [], denied), NO_RULE_LEFT);
    expectOnly(warn(userOff, perUser, [off], denied), DENIED);
    expectOnly(warn(null, perUser, [off], denied), DENIED, EVERY_REQUEST);
    expect(warn(off, rule, [], denied)).toEqual([]);
  });

  it('tells what a new rule reaches', () => {
    expectOnly(warn(null, rule), NEW_SET, EVERY_REQUEST);
    expectOnly(warn(null, rule, [perUser]), EVERY_REQUEST);
    // The ID is taken, so the rule set is not a new one.
    expectOnly(warn(null, rule, [rule]), EVERY_REQUEST);
    // A published policy proves that somebody uses the ID.
    const published = { published: true, deniedKeys: 0 };
    expectOnly(warn(null, rule, [], published), EVERY_REQUEST, PUBLISHED);
    expect(changedRuleSet({ before: null, after: { ...rule, ruleSetId: '' } })).toBe('default');
  });

  it('claims nothing about a rule set whose rules are not loaded', () => {
    const denied = { published: false, deniedKeys: 3 };
    const change = { before: null, after: perUser };
    expectOnly(changeWarnings(change, undefined, denied, 'en'), EVERY_REQUEST);
    expectOnly(changeWarnings(change, [], denied, 'en'), DENIED_FEW, NEW_SET, EVERY_REQUEST);
  });

  it('tells about a published policy and when it could not find out', () => {
    expectOnly(warn(rule, rule, [], { published: true, deniedKeys: 0 }), PUBLISHED);
    expectOnly(warn(rule, rule, [], null), UNKNOWN);
    expectOnly(changeWarnings({ before: rule, after: rule }, [rule], undefined, 'en'), LOADING);
  });

  it('asks for a second look at a limit that changes a lot', () => {
    const to = (capacity: number) => ({ ...rule, bands: [limit(60, capacity), rule.bands[1]] });
    expectOnly(warn(rule, to(50)), LARGE);
    expectOnly(warn(rule, to(2)), LARGE);
    expect(warn(rule, to(49))).toEqual([]);
    expect(warn(rule, to(3))).toEqual([]);
  });

  it('measures a limit that goes away by what the others let pass', () => {
    const with_ = (...bands: RateBand[]) => ({ ...rule, bands });
    // Ten in a minute are six hundred in an hour, three times the limit that goes.
    expectOnly(
      warn(rule, with_(rule.bands[0])),
      'Without its limit of 200 per 1 h, this rule lets about 600 requests pass in 1 h.'
    );
    // Without the ten in a minute all two hundred of the hour can come at once.
    expectOnly(warn(rule, with_(rule.bands[1])), 'about 200 requests pass in 1 min', LARGE);
    // The other limit is stricter anyway.
    expect(warn(with_(limit(60, 10), limit(120, 10)), with_(limit(120, 10)))).toEqual([]);
  });

  it('notices a limit that moves to a window of another length', () => {
    const with_ = (...bands: RateBand[]) => ({ ...rule, bands });
    const minute = with_(limit(60, 100));
    expectOnly(warn(minute, with_(limit(1, 100))), 'about 6,000 requests pass in 1 min', LARGE);
    expectOnly(warn(minute, with_(limit(86_400, 100))), LARGE);
    expect(warn(minute, with_(limit(120, 100)))).toEqual([]);
    // A second limit beside the first one is no larger step.
    expect(warn(minute, with_(limit(60, 100), limit(86_400, 100)))).toEqual([]);
  });

  it('tells which counts services with Redis forget', () => {
    const month = (algorithm: RateBand['algorithm']) => limit(30 * 86_400, 3000, algorithm);
    const with_ = (band: RateBand) => ({ ...rule, bands: [...rule.bands, band] });
    expectOnly(warn(rule, with_(month('TOKEN_BUCKET'))), FORGOTTEN);
    expectOnly(warn(rule, with_(month('SLIDING_WINDOW'))), FORGOTTEN);
    expect(warn(rule, with_(month('FIXED_WINDOW')))).toEqual([]);
    expect(warn(rule, with_(limit(7 * 86_400, 3000)))).toEqual([]);
    const stored = with_(month('TOKEN_BUCKET'));
    expect(warn(stored, { ...stored, name: 'New' })).toEqual([]);
    expectOnly(warn(with_(month('FIXED_WINDOW')), stored), FORGOTTEN);
  });

  it('knows nothing about the neighbours of a rule without a rule set', () => {
    const alone = { ...rule, ruleSetId: null };
    expect(changedRuleSet({ before: alone, after: { ...alone, ruleSetId: '' } })).toBeNull();
    expect(warn(alone, { ...alone, enabled: false }, [], null)).toEqual([]);
  });
});

describe('facts beside a prepared change', () => {
  it('lists what stays and what else applies', () => {
    const after = { ...rule, bands: [limit(60, 20), rule.bands[1]] };
    const disabled = { ...perUser, id: 'disabled', enabled: false };
    expect(changeFacts({ before: rule, after }, [rule, perUser, disabled], 'ko')).toEqual([
      '그대로인 것: IP별 · 1시간 200회 · 켜짐',
      '이 묶음에 켜져 있는 다른 규칙: login-per-user (사용자별) 1분 5회',
    ]);
    const all = { ...rule, enabled: false, scope: 'GLOBAL' as const, bands: [limit(5, 1)] };
    expect(changeFacts({ before: rule, after: all }, [rule], 'en')).toEqual([]);
    expect(changeFacts({ before: null, after: rule }, [], 'en')).toEqual([]);
  });

  it('does not count a limit as unchanged when only its algorithm changes', () => {
    const fixed = { ...rule.bands[1], algorithm: 'FIXED_WINDOW' as const };
    const after = { ...rule, bands: [rule.bands[0], fixed] };
    expect(changeFacts({ before: rule, after }, [rule], 'en')).toEqual([
      'Unchanged: Per IP · 10 per 1 min · on',
    ]);
  });

  it('shortens a long list of other rules', () => {
    const others = Array.from({ length: 7 }, (_, index) => ({ ...perUser, id: `rule-${index}` }));
    const [, shown] = changeFacts({ before: rule, after: rule }, [rule, ...others], 'ko');
    expect(shown).toContain('rule-4 (사용자별) 1분 5회 외 2개');
    expect(shown).not.toContain('rule-5');
  });
});

it('holds everything that somebody reads before saving', () => {
  const review = reviewChange({ before: rule, after: off }, [rule, perUser], undefined, 'en');
  expect(review.rows.map((row) => [row.before, row.after])).toEqual([['on', 'off']]);
  expect(review.facts).toEqual([
    'Unchanged: Per IP · 10 per 1 min · 200 per 1 h',
    'Other enabled rules in this rule set: login-per-user (Per user) 5 per 1 min',
  ]);
  expect(review.warnings).toHaveLength(1);
});

describe('traffic of the rule set', () => {
  const overview = (total: number, lastDecisionAt: number | null) =>
    ({
      ruleSets: [
        { ruleSetId: 'login-api', total, rejected: 3, rejectRate: 0, lastDecisionAt, trend: [] },
      ],
    }) as unknown as ApiOverview;
  const show = (answer: { data?: ApiOverview; error?: unknown }, set = 'login-api') =>
    trafficFact(set, '최근 24시간', answer, 'ko');

  it('tells no requests, none recorded, not loaded and failed apart', () => {
    expect(show({ data: overview(12345, 7) })).toBe(
      '최근 24시간 login-api: 요청 12,345건, 차단 3건'
    );
    expect(show({ data: overview(0, 7) })).toContain('요청 0건');
    expect(show({ data: overview(0, null) })).toContain('기록된 요청이 없습니다');
    expect(show({ data: overview(1, 7) }, 'other')).toContain('other: 기록된 요청이 없습니다');
    expect(show({})).toContain('불러오는 중');
    expect(show({ error: new Error('down') })).toContain('불러오지 못했습니다');
    expect(show({ data: overview(1, 7), error: new Error('down') })).toContain('요청 1건');
  });
});
