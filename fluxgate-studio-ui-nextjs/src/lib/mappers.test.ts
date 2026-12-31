import { describe, expect, it } from 'vitest';

import { type ApiRule } from './api';
import { mapApiRuleToRule, mapRuleToCreateRequest, mapRuleToUpdateRequest } from './mappers';

const apiRule: ApiRule = {
  id: 'r1',
  name: 'Rule',
  enabled: true,
  scope: 'PER_IP',
  keyStrategyId: 'ip',
  onLimitExceedPolicy: 'REJECT_REQUEST',
  bands: [
    { windowSeconds: 60, capacity: 30, label: null },
    {
      windowSeconds: 86400,
      capacity: 1000,
      label: 'daily',
      algorithm: 'FIXED_WINDOW',
      quotaPeriod: 'DAILY',
    },
  ],
  ruleSetId: 'set',
  tags: [],
  attributes: {},
  version: 2,
};

describe('band algorithm mapping', () => {
  it('reads a missing algorithm as the token bucket and keeps the calendar period', () => {
    const rule = mapApiRuleToRule(apiRule);
    expect(rule.bands[0]).toEqual({
      windowSeconds: 60,
      capacity: 30,
      label: '',
      algorithm: 'TOKEN_BUCKET',
      quotaPeriod: null,
    });
    expect(rule.bands[1].algorithm).toBe('FIXED_WINDOW');
    expect(rule.bands[1].quotaPeriod).toBe('DAILY');
  });

  it('keeps why services refuse a rule, and expects nothing from an older Admin API', () => {
    expect(mapApiRuleToRule({ ...apiRule, problems: ['UNNAMED_LIMITS'] }).problems).toEqual([
      'UNNAMED_LIMITS',
    ]);
    expect(mapApiRuleToRule(apiRule).problems).toEqual([]);
  });

  it('sends the algorithm but never the read only calendar period', () => {
    const rule = mapApiRuleToRule(apiRule);
    const expected = [
      { windowSeconds: 60, capacity: 30, label: '', algorithm: 'TOKEN_BUCKET' },
      { windowSeconds: 86400, capacity: 1000, label: 'daily', algorithm: 'FIXED_WINDOW' },
    ];
    expect(mapRuleToUpdateRequest(rule).bands).toEqual(expected);
    expect(mapRuleToCreateRequest(rule).bands).toEqual(expected);
  });
});
