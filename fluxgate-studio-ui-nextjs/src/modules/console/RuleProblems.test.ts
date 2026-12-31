import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

import { expect, it, vi } from 'vitest';

import { type Rule } from '@/modules/admin/types';

vi.mock('./I18nProvider', () => ({ useI18n: () => ({ t: (key: string) => key, locale: 'en' }) }));

import { RuleProblems } from './RuleProblems';

const rule: Rule = {
  id: 'two-limits',
  name: 'Two limits',
  enabled: true,
  scope: 'PER_IP',
  keyStrategyId: 'ip',
  onLimitExceedPolicy: 'REJECT_REQUEST',
  bands: [],
  ruleSetId: 'login-api',
  tags: [],
  attributes: {},
  version: 1,
  problems: ['UNNAMED_LIMITS'],
};
const actions = { saveAgain: () => {}, edit: () => {} };
const show = (rules: Rule[], allowed?: typeof actions) =>
  renderToStaticMarkup(React.createElement(RuleProblems, { rules, actions: allowed }));

it('names the rule and offers to save it again only to people who may', () => {
  const admin = show([rule], actions);
  expect(admin).toContain('login-api / two-limits');
  expect(admin).toContain('they refuse every request of its rule set');
  expect(admin).toContain('rules.saveAgain');
  expect(show([rule])).not.toContain('rules.saveAgain');
});

it('says how large the limit may be and leads to the form', () => {
  const bands = [
    { windowSeconds: 60, capacity: 10, label: '', algorithm: 'TOKEN_BUCKET' as const },
    { windowSeconds: 86400, capacity: 200000, label: '', algorithm: 'TOKEN_BUCKET' as const },
  ];
  const shown = show([{ ...rule, bands, problems: ['TOKEN_BUCKET_TOO_LARGE'] }], actions);
  expect(shown).toContain('Services that use Redis cannot count this rule');
  expect(shown).toContain('at most 104,249 requests per 24 h');
  expect(shown).toContain('rules.edit');
  expect(shown).not.toContain('rules.saveAgain');
});

it('leads to the form only, when saving again would be refused', () => {
  const bands = [
    { windowSeconds: 60, capacity: 10, label: '', algorithm: 'TOKEN_BUCKET' as const },
    { windowSeconds: 86400, capacity: 200000, label: '', algorithm: 'TOKEN_BUCKET' as const },
  ];
  const both = ['UNNAMED_LIMITS', 'TOKEN_BUCKET_TOO_LARGE'];
  const shown = show([{ ...rule, bands, problems: both }], actions);
  expect(shown.match(/rules\.edit/g)).toHaveLength(2);
  expect(shown).not.toContain('rules.saveAgain');
});

it('stays silent without a problem and for one that it does not know', () => {
  expect(
    show([
      { ...rule, problems: [] },
      { ...rule, problems: undefined },
    ])
  ).toBe('');
  expect(show([{ ...rule, problems: ['SOMETHING_NEW'] }])).toBe('');
});
