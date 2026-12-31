import { type Locale } from './i18n';

export const AI_APPS_PATH = '/ai-apps';

/** The same variable and the same value as in the MCP server and in the Keycloak setup. */
export const MCP_ADDRESS_VARIABLE = 'STUDIO_MCP_PUBLIC_URL';
export const MCP_ADDRESS_EXAMPLE = 'https://mcp.example.com/mcp';

/** What the Keycloak setup creates for AI apps. */
export const MCP_CLIENT_ID = 'fluxgate-mcp-client';
export const MCP_SCOPE = 'studio.read';

export type McpAddress =
  | { state: 'ready'; url: string }
  | { state: 'unset' }
  | { state: 'invalid' };

const HOST = String.raw`(?:[a-z0-9.-]+|\[[0-9a-f:.]+\])`;
const ADDRESS = new RegExp(`^https?://${HOST}(?::[0-9]{1,5})?(?:/|(?:/[a-z0-9._~%-]+)*)$`, 'i');

/**
 * Reads the address that an administrator gave to the console. It stays as it was written, because
 * the app, the MCP server and Keycloak compare it letter by letter. The guide puts it into commands,
 * so an address with characters that mean something to a shell is refused. One with a slash
 * behind its path is refused too, because an app signs in with it and then finds no server there.
 */
export function readMcpAddress(value: string | undefined): McpAddress {
  const url = value?.trim();
  if (!url) return { state: 'unset' };
  return ADDRESS.test(url) && URL.canParse(url) ? { state: 'ready', url } : { state: 'invalid' };
}

export const AI_APPS = ['claude', 'codex', 'other'] as const;
export type AiApp = (typeof AI_APPS)[number];

export interface AppCommands {
  add: string;
  signIn: string;
  list: string;
  signOut: string;
  remove: string;
}

/** The commands of the README of the MCP server with the address of this installation. */
export function appCommands(app: Exclude<AiApp, 'other'>, url: string): AppCommands {
  // Some shells read the brackets of an IPv6 address as a file pattern.
  const address = url.includes('[') ? `"${url}"` : url;
  return {
    add:
      app === 'claude'
        ? `claude mcp add --transport http --scope user --client-id ${MCP_CLIENT_ID} fluxgate ${address}`
        : `codex mcp add fluxgate --url ${address} --oauth-client-id ${MCP_CLIENT_ID}`,
    signIn: `${app} mcp login fluxgate`,
    list: `${app} mcp list`,
    signOut: `${app} mcp logout fluxgate`,
    remove: `${app} mcp remove fluxgate`,
  };
}

export type McpDocument =
  | 'keycloak'
  | 'install'
  | 'tryLocally'
  | 'access'
  | 'changes'
  | 'operations';

const REPOSITORY = 'https://github.com/OpenFluxGate/fluxgate-studio/blob/main/';
export const MCP_DOCUMENTS: Record<Locale, Record<McpDocument, string>> = {
  en: {
    keycloak: 'docker/keycloak-mcp-setup/README.md',
    install: 'fluxgate-studio-mcp/README.md#add-it-to-an-existing-installation',
    tryLocally: 'fluxgate-studio-mcp/README.md#try-it-on-your-computer',
    access: 'fluxgate-studio-mcp/README.md#what-it-never-returns',
    changes: 'fluxgate-studio-mcp/README.md#change-a-rule',
    operations: 'docs/operations/studio-mcp.md',
  },
  ko: {
    keycloak: 'docker/keycloak-mcp-setup/README.ko.md',
    install: 'fluxgate-studio-mcp/README.ko.md#운영-중인-환경에-추가',
    tryLocally: 'fluxgate-studio-mcp/README.ko.md#내-컴퓨터에서-실행',
    access: 'fluxgate-studio-mcp/README.ko.md#돌려주지-않는-것',
    changes: 'fluxgate-studio-mcp/README.ko.md#규칙-바꾸기',
    operations: 'docs/operations/studio-mcp.ko.md',
  },
};

export function documentUrl(locale: Locale, document: McpDocument): string {
  return encodeURI(REPOSITORY + MCP_DOCUMENTS[locale][document]);
}
