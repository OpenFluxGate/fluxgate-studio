import React from 'react';

import { readBranding } from '@/lib/adminApi';
import { MCP_ADDRESS_VARIABLE, readMcpAddress } from '@/lib/mcpGuide';
import { requestLocale } from '@/lib/serverLocale';
import { BrandingFallback } from '@/modules/console/branding';
import { ConsoleProviders } from '@/modules/console/ConsoleProviders';

export default async function ConsoleLayout({ children }: { children: React.ReactNode }) {
  const [locale, branding] = await Promise.all([requestLocale(), readBranding()]);
  // Read after the cookies of the request, so a built console takes the value of its own environment.
  const mcpAddress = readMcpAddress(process.env[MCP_ADDRESS_VARIABLE]);
  return (
    <BrandingFallback branding={branding}>
      <ConsoleProviders initialLocale={locale} mcpAddress={mcpAddress}>
        {children}
      </ConsoleProviders>
    </BrandingFallback>
  );
}
