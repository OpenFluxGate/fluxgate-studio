import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

import { beforeEach, describe, expect, it, vi } from 'vitest';

import { ThemeProvider } from '@/modules/admin';

const state = vi.hoisted(() => ({
  wanted: false,
  overview: {} as Record<string, unknown>,
  today: {} as Record<string, unknown>,
  keys: [] as string[],
}));

vi.mock('next/navigation', () => ({
  usePathname: () => '/overview',
  useSearchParams: () => new URLSearchParams(),
  useRouter: () => ({ replace: vi.fn() }),
}));
vi.mock('../I18nProvider', () => ({ useI18n: () => ({ t: (key: string) => key, locale: 'en' }) }));
vi.mock('../MeProvider', () => ({ useMe: () => ({ menus: ['overview', 'audit'] }) }));
vi.mock('../UserMenu', () => ({ UserMenu: () => null }));
vi.mock('../persistentFlag', () => ({
  usePersistentFlag: (key: string, fallback: boolean) => [
    key === 'studio-sample-traffic' ? state.wanted : fallback,
    vi.fn(),
  ],
}));
vi.mock('../useLive', () => ({
  REFRESH_MS: 10_000,
  useNow: () => 0,
  useLive: (key: string | null) => {
    if (key) state.keys.push(key);
    if (key === 'overview:24h') return state.today;
    return key?.startsWith('overview:') ? state.overview : {};
  },
}));

import { OverviewScreen } from './OverviewScreen';

const answer = (total: number, lastDecisionAt: number | null) => ({
  data: {
    total,
    rejected: 0,
    ruleSets: [{ ruleSetId: 'shop', total, rejected: 0, rejectRate: 0, lastDecisionAt, trend: [] }],
  },
});
const render = () =>
  renderToStaticMarkup(
    React.createElement(ThemeProvider, null, React.createElement(OverviewScreen))
  );

beforeEach(() => {
  state.wanted = false;
  state.overview = answer(0, null);
  state.today = answer(0, null);
  state.keys = [];
});

describe('Overview sample data', () => {
  it('offers the sample when no decision is recorded, and does not show it by itself', () => {
    const html = render();
    expect(html).toContain('overview.noEvents');
    expect(html).toContain('sample.show');
    expect(html).not.toContain('sample.on');
    expect(state.keys.some((key) => key.startsWith('sample:'))).toBe(false);
  });

  it('marks the sample, offers to turn it off and keeps asking for real decisions', () => {
    state.wanted = true;
    const html = render();
    expect(html).toContain('sample.on');
    expect(html).toContain('sample.hide');
    expect(html).toContain('sample.badge');
    expect(html).not.toContain('overview.noEvents');
    expect(html).not.toContain('live.badge');
    const real = state.keys.filter((key) => !key.startsWith('sample:'));
    // Nobody invents rules, because the stored ones exist without any traffic.
    expect(real).toEqual(['overview:1h', 'overview:24h', 'stats']);
  });

  it.each([
    ['a decision in the range', answer(1, 5)],
    ['a decision before the range', answer(0, 5)],
    ['no answer yet', {}],
    ['a failed request', { error: new Error('down') }],
    ['a failed refresh', { ...answer(0, null), error: new Error('down') }],
  ])('never shows the sample with %s', (_, overview) => {
    state.wanted = true;
    state.overview = overview;
    const html = render();
    expect(html).not.toContain('sample.on');
    expect(html).not.toContain('sample.badge');
    expect(state.keys.some((key) => key.startsWith('sample:'))).toBe(false);
  });

  // A range in the past can be empty although there is traffic today.
  it.each([
    ['a decision today', answer(1, 5)],
    ['no answer about today yet', {}],
    ['a failed question about today', { error: new Error('down') }],
  ])('neither shows nor offers the sample with %s', (_, today) => {
    for (const wanted of [true, false]) {
      state.wanted = wanted;
      state.today = today;
      const html = render();
      expect(html).not.toContain('sample.on');
      expect(html).not.toContain('sample.show');
    }
  });
});
