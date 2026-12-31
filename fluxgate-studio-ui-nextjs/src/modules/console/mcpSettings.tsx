'use client';

import React, { createContext, useContext } from 'react';

import { type McpAddress } from '@/lib/mcpGuide';
import { type PreparedChanges } from '@/lib/preparedChange';

import { useMe } from './MeProvider';

interface McpSettings {
  address: McpAddress;
  changes: PreparedChanges;
}

const McpSettingsContext = createContext<McpSettings>({
  address: { state: 'unset' },
  changes: 'off',
});

export function McpSettingsProvider({
  children,
  ...settings
}: McpSettings & { children?: React.ReactNode }) {
  return <McpSettingsContext.Provider value={settings}>{children}</McpSettingsContext.Provider>;
}

export function useMcpAddress(): McpAddress {
  return useContext(McpSettingsContext).address;
}

/** Whether AI apps can prepare a change that somebody opens in this console. */
export function usePreparedChanges(): PreparedChanges {
  return useContext(McpSettingsContext).changes;
}

/** Viewers find the guide in the menus once the server is there. Administrators find out how to add it. */
export function useAiAppsLink(): boolean {
  const { me, isAdmin } = useMe();
  const { state } = useMcpAddress();
  return Boolean(me) && (state === 'ready' || isAdmin);
}
