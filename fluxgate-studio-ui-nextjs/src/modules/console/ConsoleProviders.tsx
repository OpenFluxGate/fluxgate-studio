'use client';

import React, { Suspense } from 'react';

import { type Locale } from '@/lib/i18n';
import { type McpAddress } from '@/lib/mcpGuide';
import { type PreparedChanges } from '@/lib/preparedChange';
import { ThemeProvider } from '@/modules/admin';

import { I18nProvider } from './I18nProvider';
import { McpSettingsProvider } from './mcpSettings';
import { MeProvider } from './MeProvider';
import { Shell } from './Shell';

export function ConsoleProviders({
  initialLocale,
  mcpAddress,
  preparedChanges,
  children,
}: {
  initialLocale: Locale;
  mcpAddress: McpAddress;
  preparedChanges: PreparedChanges;
  children: React.ReactNode;
}) {
  return (
    <ThemeProvider>
      <I18nProvider initialLocale={initialLocale}>
        <MeProvider>
          <McpSettingsProvider address={mcpAddress} changes={preparedChanges}>
            <Suspense>
              <Shell>{children}</Shell>
            </Suspense>
          </McpSettingsProvider>
        </MeProvider>
      </I18nProvider>
    </ThemeProvider>
  );
}
