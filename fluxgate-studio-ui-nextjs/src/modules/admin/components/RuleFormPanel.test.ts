import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

import { describe, expect, it, vi } from 'vitest';

vi.mock('@/modules/console/I18nProvider', () => ({
  useI18n: () => ({ t: (key: string) => key, locale: 'en' }),
}));
vi.mock('@/modules/console/overlay', () => ({
  Drawer: ({ children }: { children: React.ReactNode }) => children,
}));

import { type Rule } from '../types';

import { initialData, keyStrategies, NEW_BAND, RuleFormPanel, validateRule } from './RuleFormPanel';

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

it('offers the key strategy of the stored rule, also one that it does not know', () => {
  expect(keyStrategies('global')).toEqual(['userId', 'ip', 'apiKey', 'global', 'custom']);
  expect(keyStrategies('tenant')).toEqual([...keyStrategies('ip'), 'tenant']);
});

describe('form of a rule', () => {
  const show = (rule: Rule | null, draft?: Rule) =>
    renderToStaticMarkup(
      React.createElement(RuleFormPanel, { rule, draft, onClose: () => {}, onSave: () => {} })
    );
  const stored: Rule = {
    ...form,
    keyStrategyId: 'tenant',
    ruleSetId: 'login-api',
    tags: ['old'],
    attributes: {},
  };

  it('shows a stored key that is not in the list', () => {
    const field = show(stored).split('id="rule-key-strategy"')[1].split('</button>')[0];
    expect(field).toContain('tenant');
  });

  it('asks for the rule set of a new rule only, because a rule cannot move', () => {
    expect(show(null)).toContain('name="ruleSetId"');
    const edited = show(stored);
    expect(edited).not.toContain('name="ruleSetId"');
    expect(edited).toContain('login-api</span>');
    expect(edited).toContain('form.ruleSetReadOnly');
    expect(show({ ...stored, ruleSetId: null })).toContain('rules.unassigned</span>');
  });

  it('starts with prepared values instead of the stored ones', () => {
    expect(show(stored)).toContain('value="Numeric rule"');
    expect(show(stored)).toContain('value="100"');
    const prepared = show(stored, {
      ...stored,
      name: 'Prepared name',
      bands: [{ ...form.bands[0], capacity: 250 }],
    });
    expect(prepared).toContain('value="Prepared name"');
    expect(prepared).toContain('value="250"');
    expect(prepared).not.toContain('value="Numeric rule"');
    expect(prepared).toContain('value="old"');
  });
});
