import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { describe, expect, it } from 'vitest';

import { messages } from './i18n';
import {
  appCommands,
  documentUrl,
  MCP_ADDRESS_EXAMPLE,
  MCP_CLIENT_ID,
  MCP_DOCUMENTS,
  MCP_SCOPE,
  readMcpAddress,
} from './mcpGuide';

const REPOSITORY = path.resolve(import.meta.dirname, '../../..');
const read = (file: string) => readFileSync(path.join(REPOSITORY, file), 'utf8');

/** The way GitHub turns a heading into the part of a link behind the number sign. */
const anchors = (markdown: string) =>
  [...markdown.matchAll(/^#+ (.+)$/gm)].map(([, heading]) =>
    heading
      .toLowerCase()
      .replace(/[^\p{L}\p{N}\s_-]/gu, '')
      .trim()
      .replace(/\s/g, '-')
  );

describe('address of the MCP server', () => {
  it.each([undefined, '', '  '])('counts %j as not set', (value) => {
    expect(readMcpAddress(value)).toEqual({ state: 'unset' });
  });

  it.each([
    MCP_ADDRESS_EXAMPLE,
    'http://localhost:8091/mcp',
    'https://example.com/studio/mcp',
    'https://example.com/a%20b/mcp',
    'http://[::1]:8091/mcp',
    'https://mcp.example.com',
    'https://mcp.example.com/',
    'HTTPS://MCP.example.com/mcp',
  ])('takes %s as it is written', (url) => {
    expect(readMcpAddress(`  ${url}\n`)).toEqual({ state: 'ready', url });
  });

  it.each([
    'mcp.example.com/mcp',
    'ftp://mcp.example.com/mcp',
    'https://',
    'https://user:pass@mcp.example.com/mcp',
    'https://mcp.example.com/mcp?a=1',
    'https://mcp.example.com/mcp#a',
    'https://mcp.example.com/mcp/',
    'https://mcp.example.com//mcp',
    '"https://mcp.example.com/mcp"',
    'https://mcp.example.com/mcp;reboot',
    'https://mcp.example.com/$(reboot)',
    'https://mcp.example.com/`reboot`',
    'https://mcp.example.com/mcp && reboot',
    'https://mcp.example.com/mcp\nreboot',
    'javascript:alert(1)',
    'https://mcp.example.com:80911/mcp',
    'http://999.1.1.1/mcp',
    'http://[:::1]:8091/mcp',
  ])('refuses %j', (value) => {
    expect(readMcpAddress(value)).toEqual({ state: 'invalid' });
  });

  it.each([...'$&|;<>()\'"\\`!*? ^{}'])('refuses a path with %s', (sign) => {
    expect(readMcpAddress(`https://mcp.example.com/a${sign}b`)).toEqual({ state: 'invalid' });
  });
});

describe('commands of the guide', () => {
  it.each([
    ['en', 'README.md'],
    ['ko', 'README.ko.md'],
  ] as const)('are the ones of the MCP server in %s', (locale, name) => {
    const readme = read(`fluxgate-studio-mcp/${name}`);
    for (const app of ['claude', 'codex'] as const) {
      const { add, signIn, signOut, remove } = appCommands(app, 'http://localhost:8091/mcp');
      expect(readme).toContain(`\`\`\`bash\n${add}\n\`\`\``);
      for (const command of [signIn, signOut, remove]) {
        expect(readme).toContain(command);
      }
    }
    expect(readme).toContain(appCommands('claude', '').list);
    for (const text of Object.values(messages[locale])) {
      for (const [, command] of text.matchAll(/`((?:claude|codex) [^`]+)`/g)) {
        expect(readme).toContain(command);
      }
    }
  });

  it('put quotes around an IPv6 address', () => {
    expect(appCommands('claude', 'http://[::1]:8091/mcp').add).toMatch(
      / "http:\/\/\[::1\]:8091\/mcp"$/
    );
    expect(appCommands('codex', 'http://[::1]:8091/mcp').add).toContain(
      ' "http://[::1]:8091/mcp" '
    );
  });

  it('name the client and the scope of the Keycloak setup', () => {
    const setup = 'docker/keycloak-mcp-setup/json';
    expect(JSON.parse(read(`${setup}/mcp-client.json`)).clientId).toBe(MCP_CLIENT_ID);
    expect(JSON.parse(read(`${setup}/studio-read-scope.json`)).name).toBe(MCP_SCOPE);
  });
});

describe('documents of the guide', () => {
  it.each(['en', 'ko'] as const)('exist with their sections in %s', (locale) => {
    for (const target of Object.values(MCP_DOCUMENTS[locale])) {
      const [file, section] = target.split('#');
      expect(existsSync(path.join(REPOSITORY, file)), file).toBe(true);
      if (section) expect(anchors(read(file)), target).toContain(section);
    }
  });

  it('link to the page in the language of the console', () => {
    expect(documentUrl('en', 'operations')).toBe(
      'https://github.com/OpenFluxGate/fluxgate-studio/blob/main/docs/operations/studio-mcp.md'
    );
    expect(decodeURI(documentUrl('ko', 'install'))).toMatch(
      /README\.ko\.md#운영-중인-환경에-추가$/
    );
  });
});
