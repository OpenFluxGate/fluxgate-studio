'use client';

import React, { createContext, useContext } from 'react';

import { type McpAddress } from '@/lib/mcpGuide';

import { useMe } from './MeProvider';

const McpAddressContext = createContext<McpAddress>({ state: 'unset' });

export function McpAddressProvider({
  address,
  children,
}: {
  address: McpAddress;
  children?: React.ReactNode;
}) {
  return <McpAddressContext.Provider value={address}>{children}</McpAddressContext.Provider>;
}

export function useMcpAddress(): McpAddress {
  return useContext(McpAddressContext);
}

/** Viewers find the guide in the menus once the server is there. Administrators find out how to add it. */
export function useAiAppsLink(): boolean {
  const { me, isAdmin } = useMe();
  const { state } = useMcpAddress();
  return Boolean(me) && (state === 'ready' || isAdmin);
}
