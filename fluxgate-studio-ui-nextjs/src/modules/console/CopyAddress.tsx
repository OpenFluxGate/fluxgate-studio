'use client';

import React, { useState } from 'react';

import { Check, Copy } from 'lucide-react';

import { copyText } from '@/lib/clipboard';

import { BUTTON_PRIMARY } from './controls';
import { useI18n } from './I18nProvider';

/** Some messengers end an address at a plus and read an asterisk as a sign for bold text. */
const safeAddress = (address: string) => address.replaceAll('+', '%20').replaceAll('*', '%2A');

/** Copies the address of the page for somebody who can do more with it. */
export function CopyAddress() {
  const { t } = useI18n();
  const [copied, setCopied] = useState<boolean | null>(null);
  return (
    <>
      <span role="status" className={copied === false ? 'text-warn text-xs' : 'sr-only'}>
        {copied !== null && t(copied ? 'prepared.copied' : 'prepared.copyFailed')}
      </span>
      <button
        type="button"
        className={BUTTON_PRIMARY}
        onClick={async () => setCopied(await copyText(safeAddress(window.location.href)))}
      >
        {copied ? <Check size={14} aria-hidden /> : <Copy size={14} aria-hidden />}
        {t(copied ? 'common.copied' : 'prepared.copy')}
      </button>
    </>
  );
}
