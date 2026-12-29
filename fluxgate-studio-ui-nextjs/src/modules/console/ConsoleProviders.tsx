'use client';

import React, { Suspense } from 'react';

import { type Locale } from '@/lib/i18n';
import { type McpAddress } from '@/lib/mcpGuide';
import { ThemeProvider } from '@/modules/admin';

import { I18nProvider } from './I18nProvider';
import { McpAddressProvider } from './mcpAddress';
import { MeProvider } from './MeProvider';
import { Shell } from './Shell';

export function ConsoleProviders({
  initialLocale,
  mcpAddress,
  children,
}: {
  initialLocale: Locale;
  mcpAddress: McpAddress;
  children: React.ReactNode;
}) {
  return (
    <ThemeProvider>
      <I18nProvider initialLocale={initialLocale}>
        <MeProvider>
          <McpAddressProvider address={mcpAddress}>
            <Suspense>
              <Shell>{children}</Shell>
            </Suspense>
          </McpAddressProvider>
        </MeProvider>
      </I18nProvider>
    </ThemeProvider>
  );
}
