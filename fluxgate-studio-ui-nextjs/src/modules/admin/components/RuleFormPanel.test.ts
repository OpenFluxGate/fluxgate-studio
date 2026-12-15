import { describe, expect, it } from 'vitest';

import { initialData, NEW_BAND, validateRule } from './RuleFormPanel';

const form: Parameters<typeof validateRule>[0] = {
  id: 'numeric-rule',
  name: 'Numeric rule',
  enabled: true,
  scope: 'GLOBAL',
  keyStrategyId: 'global',
  onLimitExceedPolicy: 'REJECT_REQUEST',
  bands: [{ windowSeconds: 60, capacity: 100, label: 'minute', algorithm: 'TOKEN_BUCKET' }],
  ruleSetId: 'set',
  tags: [],
  version: 0,
};

describe('integer form fields', () => {
  it.each(['capacity', 'windowSeconds'] as const)('rejects unsafe and fractional %s', (field) => {
    for (const value of [9007199254740992, 1.5, NaN, Infinity]) {
      expect(
        validateRule({ ...form, bands: [{ ...form.bands[0], [field]: value }] })
      ).toHaveProperty(`bands[0].${field}`, 'form.error.positiveInteger');
    }
  });
  it('rejects an unsafe optimistic revision', () => {
    expect(validateRule({ ...form, version: 9007199254740992 })).toHaveProperty('version');
  });
  it('accepts the largest exactly representable integer at the form boundary', () => {
    expect(
      validateRule({
        ...form,
        version: Number.MAX_SAFE_INTEGER,
        bands: [
          {
            windowSeconds: Number.MAX_SAFE_INTEGER,
            capacity: Number.MAX_SAFE_INTEGER,
            label: 'max',
            algorithm: 'FIXED_WINDOW',
          },
        ],
      })
    ).toEqual({});
  });
});

describe('band algorithm', () => {
  it('starts new rules and added bands on the token bucket', () => {
    expect(initialData(null).bands[0].algorithm).toBe('TOKEN_BUCKET');
    expect(NEW_BAND.algorithm).toBe('TOKEN_BUCKET');
  });
  it('keeps the algorithm and calendar period of a stored band when editing', () => {
    const band = {
      windowSeconds: 86400,
      capacity: 1000,
      label: 'daily',
      algorithm: 'FIXED_WINDOW' as const,
      quotaPeriod: 'DAILY',
    };
    const edited = initialData({
      ...form,
      bands: [band],
      ruleSetId: 'set',
      attributes: {},
    });
    expect(edited.bands[0]).toEqual(band);
  });
});
