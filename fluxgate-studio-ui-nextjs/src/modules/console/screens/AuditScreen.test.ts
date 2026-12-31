import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

import { beforeEach, expect, it, vi } from 'vitest';

import { type ApiAuditEntry } from '@/lib/api';
import { type MessageKey, translate } from '@/lib/i18n';

import type * as Ui from '../ui';

const state = vi.hoisted(() => ({ entries: [] as object[] }));
vi.mock('../MeProvider', () => ({
  useMe: () => ({ isAdmin: true, loading: false, menus: ['audit'] }),
}));
vi.mock('../I18nProvider', () => ({
  useI18n: () => ({ t: (key: MessageKey) => translate('en', key), locale: 'en' }),
}));
vi.mock('swr', () => ({
  default: () => ({ data: { content: state.entries, totalElements: state.entries.length } }),
}));
vi.mock('../TimeRangePicker', () => ({ RangeMenu: () => null }));
vi.mock('../ui', async () => {
  const { Badge, TD, TH } = await vi.importActual<typeof Ui>('../ui');
  const box = ({ children }: { children?: React.ReactNode }) => children;
  return { Badge, TD, TH, Forbidden: () => null, PageHeader: box, PageIntro: box, Panel: box };
});

import { AuditScreen } from './AuditScreen';

const entry: ApiAuditEntry = {
  id: 'entry',
  at: '2026-12-30T00:00:00Z',
  action: 'RULE_UPDATE',
  actor: { subject: null, username: 'kim', name: 'Kim' },
  target: { ruleSetId: 'login-api', ruleId: 'login-per-ip' },
  before: { enabled: true },
  after: { enabled: false },
  detail: null,
};
const show = (...entries: ApiAuditEntry[]) => {
  state.entries = entries;
  return renderToStaticMarkup(React.createElement(AuditScreen));
};

beforeEach(() => {
  state.entries = [];
});

it('tells which changes came with an address, beside what they changed', () => {
  expect(show(entry)).toContain('title="Status on → off"');
  expect(show({ ...entry, detail: { prepared: true } })).toContain(
    'title="From a prepared address · Status on → off"'
  );
});
