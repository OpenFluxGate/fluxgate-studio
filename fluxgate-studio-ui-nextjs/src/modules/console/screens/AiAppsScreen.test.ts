import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

import { beforeEach, describe, expect, it, vi } from 'vitest';

import { type Locale, type MessageKey, translate } from '@/lib/i18n';
import { appCommands, type McpAddress } from '@/lib/mcpGuide';
import { type PreparedChanges } from '@/lib/preparedChange';

const state = vi.hoisted(() => ({ roles: ['USER'], isAdmin: false, locale: 'en' as Locale }));
vi.mock('../MeProvider', () => ({
  useMe: () => ({ me: { roles: state.roles }, isAdmin: state.isAdmin }),
}));
vi.mock('../I18nProvider', () => ({
  useI18n: () => ({
    locale: state.locale,
    t: (key: MessageKey) => translate(state.locale, key),
  }),
}));
vi.mock('../ui', () => {
  const box = ({ title, children }: { title?: string; children?: React.ReactNode }) =>
    React.createElement('section', null, title, children);
  return { Notice: box, PageHeader: () => null, PageIntro: box, Panel: box };
});

import { McpSettingsProvider } from '../mcpSettings';

import { AiAppsScreen } from './AiAppsScreen';

const url = 'https://mcp.example.com/mcp';
const render = (address: McpAddress, changes: PreparedChanges = 'off') =>
  renderToStaticMarkup(
    React.createElement(
      McpSettingsProvider,
      { address, changes },
      React.createElement(AiAppsScreen)
    )
  );

beforeEach(() => {
  state.roles = ['USER'];
  state.isAdmin = false;
  state.locale = 'en';
});

describe('guide for AI apps', () => {
  it('shows every command in order with the address of the installation', () => {
    const html = render({ state: 'ready', url });
    const shown = [...html.matchAll(/<code id="[^"]*"[^>]*>(.*?)<\/code>/g)].map(([, code]) =>
      [...code.matchAll(/(?:^|>)([^<]+)/g)].map(([, words]) => words).join('')
    );
    const { add, signIn, list, signOut, remove } = appCommands('claude', url);
    expect(add).toContain(url);
    expect(shown).toEqual([add, signIn, list, signOut, remove]);
    expect(html).toContain('<span class="whitespace-nowrap">--client-id</span>');
    expect(html).not.toContain('`');
    expect(html).toContain('/docs/operations/studio-mcp.md"');
    expect(html).not.toContain('STUDIO_MCP_PUBLIC_URL');
  });

  it('tells administrators how to add the server while there is no address', () => {
    state.isAdmin = true;
    const html = render({ state: 'unset' });
    expect(html).toContain('>STUDIO_MCP_PUBLIC_URL=https://mcp.example.com/mcp</code>');
    expect(html).toContain('/docker/keycloak-mcp-setup/README.md"');
    expect(html).not.toContain('claude mcp add');
    expect(html).not.toContain('The console cannot use the value');
  });

  it('says that the address cannot be used and never shows it', () => {
    state.isAdmin = true;
    expect(render({ state: 'invalid' })).toContain('The console cannot use the value');
  });

  it('asks viewers to wait for an administrator', () => {
    for (const address of [{ state: 'unset' }, { state: 'invalid' }] as const) {
      const html = render(address);
      expect(html).toContain('This is not available yet.');
      expect(html).not.toContain('STUDIO_MCP_PUBLIC_URL');
      expect(html).not.toContain('claude mcp');
    }
  });

  it('warns an administrator whose account an app cannot use', () => {
    const warning = 'so an app cannot read anything with it';
    state.isAdmin = true;
    state.roles = ['ADMIN'];
    expect(render({ state: 'ready', url })).toContain(warning);
    state.roles = ['ADMIN', 'USER'];
    expect(render({ state: 'ready', url })).not.toContain(warning);
  });

  it('explains changes to everybody once they are possible', () => {
    for (const locale of ['en', 'ko'] as const) {
      state.locale = locale;
      const text = (key: MessageKey) => translate(locale, key);
      const html = render({ state: 'ready', url }, 'on');
      expect(html).toContain(text('aiApps.introChanges'));
      expect(html).not.toContain(text('aiApps.intro'));
      expect(html).toContain(text('aiApps.changes.limit'));
      expect(html).toContain(text('aiApps.readOnly'));
      expect(html).not.toContain('STUDIO_CONSOLE_URL=');
      expect(text('aiApps.changes.saveHelp')).toContain('`' + text('rules.confirmSave') + '`');
    }
  });

  it('tells only administrators how to allow changes', () => {
    const variable = '>STUDIO_CONSOLE_URL=https://studio.example.com</code>';
    const changes = translate('en', 'aiApps.changes');
    expect(render({ state: 'ready', url })).not.toContain(changes);
    expect(render({ state: 'ready', url }, 'wrong')).not.toContain(changes);
    state.isAdmin = true;
    expect(render({ state: 'ready', url })).toContain(variable);
    expect(render({ state: 'ready', url })).not.toContain('The console cannot use the value');
    const wrong = render({ state: 'ready', url }, 'wrong');
    expect(wrong).toContain(variable);
    expect(wrong).toContain('The console cannot use the value');
    // Without a server the other steps come first.
    expect(render({ state: 'unset' }, 'on')).not.toContain(changes);
    expect(render({ state: 'unset' }, 'on')).toContain(translate('en', 'aiApps.intro'));
  });

  it('links to the Korean documents in Korean', () => {
    state.locale = 'ko';
    expect(render({ state: 'ready', url })).toContain('/docs/operations/studio-mcp.ko.md"');
  });
});
