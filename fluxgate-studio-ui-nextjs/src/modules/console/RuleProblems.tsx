'use client';

import React from 'react';

import { type MessageKey, translate } from '@/lib/i18n';
import { type Rule, ruleIdentity } from '@/modules/admin/types';

import { BUTTON } from './controls';
import { useI18n } from './I18nProvider';
import { Notice } from './ui';

/**
 * Names every rule that services refuse as it is stored. It stands above the list, because such a
 * rule stops all requests of its rule set.
 */
export function RuleProblems({
  rules,
  onSaveAgain,
}: {
  rules: Rule[];
  /** Missing for people who may not change rules. */
  onSaveAgain?: (rule: Rule) => void;
}) {
  const { t, locale } = useI18n();
  return rules.flatMap((rule) =>
    (rule.problems ?? []).map((problem) => {
      const key = `rules.problem.${problem}` as MessageKey;
      const text = translate(locale, key);
      // A newer Admin API can name a problem that this console does not know.
      if (text === key) return null;
      return (
        <Notice key={ruleIdentity(rule) + problem} tone="bad">
          <strong className="mono" translate="no">
            {rule.ruleSetId ?? t('rules.unassigned')} / {rule.id}
          </strong>
          <p className="mt-0.5">{text}</p>
          {onSaveAgain && (
            <button type="button" className={`${BUTTON} mt-2`} onClick={() => onSaveAgain(rule)}>
              {t('rules.saveAgain')}
            </button>
          )}
        </Notice>
      );
    })
  );
}
