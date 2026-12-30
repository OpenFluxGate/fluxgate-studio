import React from 'react';

import { readBranding } from '@/lib/adminApi';
import { MCP_ADDRESS_VARIABLE, readMcpAddress } from '@/lib/mcpGuide';
import { CONSOLE_ADDRESS_VARIABLE, readPreparedChanges } from '@/lib/preparedChange';
import { requestLocale } from '@/lib/serverLocale';
import { BrandingFallback } from '@/modules/console/branding';
import { ConsoleProviders } from '@/modules/console/ConsoleProviders';

export default async function ConsoleLayout({ children }: { children: React.ReactNode }) {
  const [locale, branding] = await Promise.all([requestLocale(), readBranding()]);
  // Read after the cookies of the request, so a built console takes the value of its own environment.
  const mcpAddress = readMcpAddress(process.env[MCP_ADDRESS_VARIABLE]);
  const preparedChanges = readPreparedChanges(
    process.env[CONSOLE_ADDRESS_VARIABLE],
    process.env.NEXTAUTH_URL
  );
  return (
    <BrandingFallback branding={branding}>
      <ConsoleProviders
        initialLocale={locale}
        mcpAddress={mcpAddress}
        preparedChanges={preparedChanges}
      >
        {children}
      </ConsoleProviders>
    </BrandingFallback>
  );
}
