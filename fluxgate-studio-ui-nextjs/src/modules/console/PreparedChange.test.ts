import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

import { beforeEach, describe, expect, it, vi } from 'vitest';

import { type ApiRuleSetStatus } from '@/lib/api';
import { type MessageKey, translate } from '@/lib/i18n';
import { checkValue, type PreparedChanges, type PreparedKind } from '@/lib/preparedChange';
import { type Rule } from '@/modules/admin/types';

const state = vi.hoisted(() => ({
  isAdmin: true,
  address: new URLSearchParams(),
  status: undefined as object | undefined,
}));

vi.mock('next/navigation', () => ({
  useRouter: () => ({ replace: vi.fn() }),
  useSearchParams: () => state.address,
}));
vi.mock('swr', () => ({ default: (key: unknown) => (key ? { data: state.status } : {}) }));
vi.mock('./MeProvider', () => ({ useMe: () => ({ isAdmin: state.isAdmin }) }));
vi.mock('./I18nProvider', () => ({
  useI18n: () => ({
    locale: 'en',
    t: (key: MessageKey, vars?: Record<string, string | number>) => translate('en', key, vars),
  }),
}));
vi.mock('./overlay', () => ({
  Modal: ({ title, description, children, footer }: Record<string, React.ReactNode>) =>
    React.createElement('dialog', null, title, ' | ', description, children, footer),
}));

import { McpSettingsProvider } from './mcpSettings';
import { PreparedChangeReview } from './PreparedChange';

const rule: Rule = {
  id: 'login-per-ip',
  name: 'Login per IP',
  enabled: true,
  scope: 'PER_IP',
  keyStrategyId: 'ip',
  onLimitExceedPolicy: 'REJECT_REQUEST',
  bands: [{ windowSeconds: 60, capacity: 10, label: '', algorithm: 'TOKEN_BUCKET' }],
  ruleSetId: 'login-api',
  tags: [],
  attributes: {},
  version: 3,
};

const change: [string, string][] = [
  ['rule', 'login-per-ip'],
  ['set', 'login-api'],
  ['version', '3'],
  ['limit.60', '20.TOKEN_BUCKET'],
  ['was.limit.60', '10.TOKEN_BUCKET'],
];
const added: [string, string][] = [
  ['rule', 'per-ip'],
  ['set', 'search-api'],
  ['name', 'Search per IP'],
  ['scope', 'PER_IP'],
  ['state', 'on'],
  ['limit.60', '30.TOKEN_BUCKET'],
];

const open = (kind: PreparedKind, parts: [string, string][]) => {
  state.address = new URLSearchParams([...parts, ['check', checkValue(kind, parts)]]);
  return kind;
};

const text = (key: MessageKey, vars?: Record<string, string | number>) =>
  translate('en', key, vars);

/** No rules stand for a list that is still on its way. */
const show = (kind: PreparedKind, rules: Rule[] | null = [rule], changes: PreparedChanges = 'on') =>
  renderToStaticMarkup(
    React.createElement(
      McpSettingsProvider,
      { address: { state: 'unset' }, changes },
      React.createElement(PreparedChangeReview, {
        kind,
        rules: rules ?? undefined,
        hidden: false,
        traffic: { window: 'Last 24 hours' },
        readRules: async () => rules ?? [],
        showRules: () => {},
        save: async () => null,
        onEdit: () => {},
      })
    )
  );

const buttons = (html: string) =>
  [...html.matchAll(/<button([^>]*)>(.*?)<\/button>/g)].map(([, attributes, content]) => [
    [...content.matchAll(/(?:^|>)([^<]+)/g)].map(([, words]) => words).join(''),
    attributes.includes('aria-disabled="true"') ? 'waits' : 'ready',
  ]);

beforeEach(() => {
  state.isAdmin = true;
  state.status = { published: false, deniedKeys: 0 } satisfies ApiRuleSetStatus;
});

describe('a change that came with the address', () => {
  it('stands beside the stored values, and saving has to wait', () => {
    const html = show(open('change', change));
    expect(html).toContain('login-api / login-per-ip');
    expect(html).toContain(text('prepared.origin'));
    expect(html).toContain(text('prepared.anyone'));
    expect(html).toMatch(/Limit per 1 min<.*>10<.*>20 \(×2\)</);
    expect(html).toContain('Unchanged: Per IP · on');
    expect(html).toContain('Last 24 hours, login-api: counting the requests…');
    expect(buttons(html)).toEqual([
      ['Cancel', 'ready'],
      ['Change the values', 'ready'],
      ['Reset counts and save', 'waits'],
    ]);
  });

  it('shows a new rule with everything that it will have', () => {
    const html = show(open('new', added));
    expect(html).toContain('per-ip');
    expect(html).toMatch(/Rule set<.*>search-api</);
    expect(html).toContain('30 (Token bucket)');
    expect(html).toContain(text('confirm.newRuleSet', { set: 'search-api' }));
    expect(html).toContain(text('confirm.everyRequest'));
  });

  it('lets a viewer read it and copy the address, but not save it', () => {
    state.isAdmin = false;
    const html = show(open('change', change));
    expect(html).toContain(text('prepared.viewer'));
    expect(html).toMatch(/Limit per 1 min<.*>10<.*>20 \(×2\)</);
    expect(buttons(html)).toEqual([
      ['Close', 'ready'],
      ['Copy the address', 'ready'],
    ]);
  });

  it('tells what the rule set holds besides its rules, as the Admin API knows it', () => {
    const kind = open('change', change);
    expect(show(kind)).not.toContain(text('confirm.published'));
    state.status = { published: true, deniedKeys: 0 };
    expect(show(kind)).toContain(text('confirm.published'));
  });

  it('shows nothing before the rules are loaded', () => {
    expect(show(open('change', change), null)).toBe('');
  });
});

describe('an address that cannot be saved', () => {
  const cut = () => {
    state.address = new URLSearchParams(change);
    return 'change' as const;
  };
  const stored = { ...rule, bands: [{ ...rule.bands[0], capacity: 20 }], version: 4 };

  it.each<[string, () => PreparedKind, Rule[], MessageKey]>([
    ['is not complete', cut, [rule], 'prepared.invalid'],
    ['names no stored rule', () => open('change', change), [], 'prepared.missing'],
    [
      'is older than the rule',
      () => open('change', change),
      [{ ...rule, version: 4 }],
      'prepared.outdated',
    ],
    ['was saved', () => open('change', change), [stored], 'prepared.saved'],
    [
      'uses an ID that is taken',
      () => open('new', added),
      [{ ...rule, id: 'per-ip', ruleSetId: 'search-api' }],
      'prepared.exists',
    ],
  ])('says so when it %s', (_, prepare, rules, reason) => {
    const html = show(prepare(), rules);
    expect(html).toContain(text(reason));
    expect(html).not.toContain('<dialog>');
  });

  it('opens nothing while the setting is missing or wrong', () => {
    open('change', change);
    for (const setting of ['off', 'wrong'] as const) {
      const html = show('change', [rule], setting);
      expect(html).toContain('STUDIO_CONSOLE_URL');
      expect(html).not.toContain('login-per-ip');
      expect(html).not.toContain('<dialog>');
    }
  });
});
