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
const show = (rules: Rule[], onSaveAgain?: (rule: Rule) => void) =>
  renderToStaticMarkup(React.createElement(RuleProblems, { rules, onSaveAgain }));

it('names the rule and offers to save it again only to people who may', () => {
  const admin = show([rule], () => {});
  expect(admin).toContain('login-api / two-limits');
  expect(admin).toContain('they refuse every request of its rule set');
  expect(admin).toContain('rules.saveAgain');
  expect(show([rule])).not.toContain('rules.saveAgain');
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
