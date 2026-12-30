'use client';

import React from 'react';

import { type MessageKey, translate } from '@/lib/i18n';
import { exceedsTokenBucket, TOKEN_BUCKET_TOO_LARGE, tokenBucketAdvice } from '@/lib/tokenBucket';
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
  actions,
}: {
  rules: Rule[];
  /** Missing for people who may not change rules. */
  actions?: { saveAgain: (rule: Rule) => void; edit: (rule: Rule) => void };
}) {
  const { t, locale } = useI18n();
  return rules.flatMap((rule) => {
    const problems = rule.problems ?? [];
    // The Admin API refuses to store such a limit again, whatever else is wrong with the rule.
    const hasToBeEdited = problems.includes(TOKEN_BUCKET_TOO_LARGE);
    return problems.map((problem) => {
      const key = `rules.problem.${problem}` as MessageKey;
      const text = translate(locale, key);
      // A newer Admin API can name a problem that this console does not know.
      if (text === key) return null;
      const tooLarge =
        problem === TOKEN_BUCKET_TOO_LARGE ? rule.bands.find(exceedsTokenBucket) : undefined;
      return (
        <Notice key={ruleIdentity(rule) + problem} tone="bad">
          <strong className="mono" translate="no">
            {rule.ruleSetId ?? t('rules.unassigned')} / {rule.id}
          </strong>
          <p className="mt-0.5">{text}</p>
          {tooLarge && <p className="mt-0.5">{tokenBucketAdvice(tooLarge, locale)}</p>}
          {actions && (
            <button
              type="button"
              className={`${BUTTON} mt-2`}
              onClick={() => (hasToBeEdited ? actions.edit : actions.saveAgain)(rule)}
            >
              {t(hasToBeEdited ? 'rules.edit' : 'rules.saveAgain')}
            </button>
          )}
        </Notice>
      );
    });
  });
}
