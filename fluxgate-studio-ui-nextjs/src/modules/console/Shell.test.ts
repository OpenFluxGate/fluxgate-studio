import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

import { beforeEach, describe, expect, it, vi } from 'vitest';

import { ApiError } from '@/lib/api';
import { type McpAddress } from '@/lib/mcpGuide';
import { type MenuId } from '@/lib/menuPolicy';

const state = vi.hoisted(() => ({
  pathname: '/rules',
  loading: false,
  me: undefined as object | undefined,
  isAdmin: false,
  menus: [] as MenuId[],
  error: undefined as Error | undefined,
}));

vi.mock('next/navigation', () => ({
  usePathname: () => state.pathname,
  useSearchParams: () => new URLSearchParams(),
  useRouter: () => ({ replace: vi.fn() }),
}));
vi.mock('./MeProvider', () => ({ useMe: () => ({ ...state, retry: vi.fn() }) }));
vi.mock('./I18nProvider', () => ({ useI18n: () => ({ t: (key: string) => key }) }));
vi.mock('./branding', () => ({ BrandMark: () => null }));
vi.mock('./controls', () => ({ BUTTON: '', BUTTON_PRIMARY: '', Tooltip: () => null }));
vi.mock('./ui', () => ({
  errorText: (error: Error) => error.message,
  Notice: ({ children, action }: Record<string, React.ReactNode>) =>
    React.createElement('div', null, children, action),
  Forbidden: () => React.createElement('p', null, 'common.forbidden'),
  PageHeader: () => null,
}));

import { McpSettingsProvider } from './mcpSettings';
import { Shell } from './Shell';

const protectedScreen = vi.fn(() => React.createElement('p', null, 'authorized screen'));
const render = () =>
  renderToStaticMarkup(React.createElement(Shell, null, React.createElement(protectedScreen)));

beforeEach(() => {
  state.pathname = '/rules';
  state.loading = false;
  state.error = undefined;
  state.menus = [];
  state.me = undefined;
  state.isAdmin = false;
  protectedScreen.mockClear();
});

describe('console route permissions', () => {
  it('keeps protected screens unmounted until the permissions load', () => {
    state.loading = true;
    expect(render()).toContain('common.loading');
    expect(protectedScreen).not.toHaveBeenCalled();
  });

  it('lists the effective menus and never mounts a denied direct route', () => {
    state.menus = ['overview', 'settings'];
    const html = render();
    expect(html).toContain('href="/overview"');
    expect(html).toContain('href="/settings"');
    expect(html).not.toContain('href="/rules"');
    expect(html).toContain('common.forbidden');
    expect(protectedScreen).not.toHaveBeenCalled();
  });

  it('mounts the screen when the direct route is permitted', () => {
    state.menus = ['rules'];
    expect(render()).toContain('authorized screen');
    expect(protectedScreen).toHaveBeenCalledOnce();
  });

  it('helps somebody without the menu to pass on the address of a change', () => {
    state.pathname = '/rules/change';
    state.menus = ['overview'];
    expect(render()).toContain('common.forbidden');
    state.me = {};
    const html = render();
    expect(html).toContain('prepared.noMenu');
    expect(html).toContain('prepared.copy');
    expect(html).not.toContain('common.forbidden');
    expect(protectedScreen).not.toHaveBeenCalled();
    state.menus = ['rules'];
    expect(render()).toContain('authorized screen');
  });

  it('keeps protected screens unmounted during a menu policy outage', () => {
    state.error = new ApiError(503, 'Menu policy unavailable');
    expect(render()).toContain('menus.unavailable');
    expect(protectedScreen).not.toHaveBeenCalled();
  });
});

describe('guide for AI apps', () => {
  const renderWith = (address: McpAddress) =>
    renderToStaticMarkup(
      React.createElement(
        McpSettingsProvider,
        { address, changes: 'off' },
        React.createElement(Shell, null, React.createElement(protectedScreen))
      )
    );
  const ready = { state: 'ready', url: 'https://mcp.example.com/mcp' } as const;

  it('opens for everybody with a Studio role, whatever menus the role has', () => {
    state.pathname = '/ai-apps';
    state.me = {};
    const html = renderWith(ready);
    expect(html).toContain('authorized screen');
    expect(html).toMatch(/<a[^>]*aria-current="page"[^>]*href="\/ai-apps"/);
  });

  it('stays closed to an account without a Studio role', () => {
    state.pathname = '/ai-apps';
    state.error = new ApiError(403, 'Forbidden');
    expect(renderWith(ready)).toContain('common.forbidden');
    expect(protectedScreen).not.toHaveBeenCalled();
  });

  const link = 'href="/ai-apps"';

  it('is not linked before the console knows who is there', () => {
    expect(renderWith(ready)).not.toContain(link);
  });

  it('is linked for viewers only when the address of the server is known', () => {
    state.me = {};
    state.menus = ['rules'];
    expect(renderWith(ready)).toContain(link);
    expect(renderWith({ state: 'unset' })).not.toContain(link);
    expect(renderWith({ state: 'invalid' })).not.toContain(link);
    state.isAdmin = true;
    expect(renderWith({ state: 'unset' })).toContain(link);
    expect(renderWith({ state: 'invalid' })).toContain(link);
  });
});
