'use client';

import React, { useEffect, useId, useMemo, useRef, useState } from 'react';
import { useRouter, useSearchParams } from 'next/navigation';

import { ArrowDown, Link2 } from 'lucide-react';
import useSWR from 'swr';

import { type ApiOverview, fetchRuleSetStatus } from '@/lib/api';
import {
  changedRuleSet,
  type Review,
  reviewChange,
  type RuleChange,
  trafficFact,
} from '@/lib/changeReview';
import {
  type OpenedChange,
  openPreparedChange,
  type PreparedChange,
  type PreparedChanges,
  type PreparedKind,
  readPreparedChange,
} from '@/lib/preparedChange';
import { saveError } from '@/lib/saveError';
import { type Rule } from '@/modules/admin/types';

import { ChangeTable, ChangeWarnings } from './ConfirmChangeDialog';
import { BUTTON, BUTTON_DANGER, WAITING } from './controls';
import { CopyAddress } from './CopyAddress';
import { useI18n } from './I18nProvider';
import { usePreparedChanges } from './mcpSettings';
import { useMe } from './MeProvider';
import { Modal } from './overlay';
import { Notice } from './ui';

const SETTLE_MILLIS = 1000;

/**
 * The status is undefined before the first answer and null when nobody could tell. While the
 * question is on its way again, the status is the one of the last answer.
 */
export function useRuleSetStatus(change: RuleChange | null) {
  const ruleSetId = change && changedRuleSet(change);
  const { data, isValidating, mutate } = useSWR(
    ruleSetId ? ['rule-set-status', ruleSetId] : null,
    ([, id]: [string, string]) => fetchRuleSetStatus(id).catch(() => null)
  );
  return { status: ruleSetId ? data : null, asking: isValidating, readAgain: mutate };
}

/**
 * Tells when somebody can have read a text. Its end was on the screen, and after that this window
 * was in front for a second. A click that was meant for another window is not a yes, and neither
 * is one on a page whose warnings are still out of sight. Another text starts anew.
 */
function useRead(text: string | null) {
  const end = useRef<HTMLDivElement>(null);
  const [below, setBelow] = useState<string | null>(null);
  const [seen, setSeen] = useState<string | null>(null);
  const [read, setRead] = useState<string | null>(null);

  useEffect(() => {
    if (text === null || !end.current) return;
    const observer = new IntersectionObserver((entries) =>
      (entries.some((entry) => entry.isIntersecting) ? setSeen : setBelow)(text)
    );
    observer.observe(end.current);
    return () => observer.disconnect();
  }, [text]);

  useEffect(() => {
    if (text === null || seen !== text) return;
    let timer: number | undefined;
    const stop = () => {
      window.clearTimeout(timer);
      setRead(null);
    };
    const start = () => {
      window.clearTimeout(timer);
      timer = window.setTimeout(() => setRead(text), SETTLE_MILLIS);
    };
    if (document.hasFocus()) start();
    window.addEventListener('focus', start);
    window.addEventListener('blur', stop);
    return () => {
      window.clearTimeout(timer);
      window.removeEventListener('focus', start);
      window.removeEventListener('blur', stop);
    };
  }, [text, seen]);

  return {
    end,
    hasMore: text !== null && below === text && seen !== text,
    isRead: text !== null && read === text,
  };
}

function PreparedChangeDialog({
  change,
  review,
  loaded,
  traffic,
  busy,
  sent,
  error,
  onEdit,
  onSave,
  onClose,
}: {
  change: { before: Rule | null; after: Rule };
  review: Review;
  loaded: boolean;
  traffic: string;
  busy: boolean;
  /** The change is on its way, which nobody can take back. */
  sent: boolean;
  error: string | null;
  onEdit: () => void;
  onSave: () => void;
  onClose: () => void;
}) {
  const { t } = useI18n();
  const { isAdmin } = useMe();
  const { before, after } = change;
  const name = `${after.ruleSetId} / ${after.id}`;
  // Here an app chose the rule, so an ID alone may not tell which one it is.
  const title = before && before.name !== before.id ? `${name} · ${before.name}` : name;
  const text = JSON.stringify([review, error]);
  const { end, hasMore, isRead } = useRead(loaded ? text : null);
  const warnings = useRef<HTMLDivElement>(null);
  const hint = useId();
  // The button that scrolls goes away at the end, and the focus has to stay in the dialog.
  useEffect(() => {
    if (!hasMore && document.activeElement === document.body) {
      warnings.current?.focus({ preventScroll: true });
    }
  }, [hasMore]);
  // The buttons keep the focus while they wait, so that it does not leave the dialog.
  const when = (allowed: boolean, action: () => void) => ({
    'aria-disabled': !allowed,
    onClick: () => allowed && action(),
  });
  return (
    <Modal
      title={t('rules.confirmTitle')}
      description={before ? title : t('rules.confirmNew', { id: name })}
      onClose={() => !sent && onClose()}
      footer={
        <>
          {isAdmin && hasMore && (
            <button
              type="button"
              className="text-warn flex basis-full items-center gap-1.5 text-left text-[13px] font-medium hover:underline"
              onClick={() => {
                // Less than a full screen, so that no line is skipped or cut in two.
                const body = end.current?.parentElement;
                body?.scrollBy({ top: body.clientHeight * 0.8 });
              }}
            >
              <ArrowDown size={14} aria-hidden className="shrink-0" />
              {t('prepared.more')}
            </button>
          )}
          <button
            type="button"
            className={`${BUTTON} ${WAITING}`}
            data-autofocus
            {...when(!sent, onClose)}
          >
            {t(isAdmin ? 'common.cancel' : 'common.close')}
          </button>
          {isAdmin ? (
            <>
              <button type="button" className={`${BUTTON} ${WAITING}`} {...when(!busy, onEdit)}>
                {t('prepared.edit')}
              </button>
              <button
                type="button"
                className={`${BUTTON_DANGER} ${WAITING}`}
                aria-describedby={isRead ? undefined : hint}
                {...when(isRead && !busy, onSave)}
              >
                {t('rules.confirmSave')}
              </button>
              <span id={hint} hidden>
                {t('prepared.wait')}
              </span>
            </>
          ) : (
            <CopyAddress />
          )}
        </>
      }
    >
      <div className="border-s1/40 bg-select/40 mb-3 flex items-start gap-2 rounded-md border px-3 py-2 text-[13px]">
        <Link2 size={15} aria-hidden className="text-s1-text mt-0.5 shrink-0" />
        <div>
          <p className="text-fg font-medium">{t('prepared.origin')}</p>
          <p className="text-fg2 mt-0.5">{t(isAdmin ? 'prepared.anyone' : 'prepared.viewer')}</p>
        </div>
      </div>
      {error && (
        <Notice key={text} tone="bad" reveal>
          {error}
        </Notice>
      )}
      <ChangeTable changes={review.rows} />
      <ul className="text-fg2 mb-3 space-y-1.5 px-3 text-[13px]">
        {[...review.facts, traffic].map((fact) => (
          <li key={fact} className="wrap-anywhere">
            {fact}
          </li>
        ))}
      </ul>
      <ChangeWarnings ref={warnings} lines={[...review.warnings, t('rules.confirmWarning')]} />
      <div ref={end} className="h-px" />
    </Modal>
  );
}

/** Names the rule of an address, which nobody can read from the address itself. */
function ruleName(change: PreparedChange): string {
  const [ruleSetId, id] =
    change.kind === 'new'
      ? [change.rule.ruleSetId, change.rule.id]
      : [change.ruleSetId, change.ruleId];
  return `${ruleSetId} / ${id}`;
}

/**
 * Shows the change in the address of the page beside the stored rules. An address changes nothing
 * by itself. An administrator saves it here, or somebody hears why it cannot be saved.
 */
export function PreparedChangeReview({
  kind,
  rules,
  hidden,
  traffic,
  readRules,
  showRules,
  save,
  onEdit,
}: {
  kind: PreparedKind;
  /** Undefined until they are loaded. */
  rules: Rule[] | undefined;
  /** Another form is open. What became of the address stays known here. */
  hidden: boolean;
  traffic: { window: string; data?: ApiOverview; error?: unknown };
  /** Asks for the rules anew. The list does not change by that. */
  readRules: () => Promise<Rule[]>;
  showRules: (rules: Rule[]) => void;
  /** Saves the rule and loads the list again. Returns why it was refused. */
  save: (stored: Rule | null, wanted: Rule) => Promise<string | null>;
  onEdit: (stored: Rule | null, wanted: Rule) => void;
}) {
  const { t, locale } = useI18n();
  const router = useRouter();
  const params = useSearchParams();
  const setting = usePreparedChanges();
  const [saving, setSaving] = useState<'reads' | 'sent' | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [handled, setHandled] = useState<{ address: string; as: 'done' | 'closed' }>();
  const [shown, setShown] = useState<{ address: string; text: string; again: boolean }>();
  const change = useMemo(() => readPreparedChange(kind, params), [kind, params]);
  const opened = useMemo(() => rules && openPreparedChange(change, rules), [change, rules]);
  const wish =
    opened?.state === 'ready' && setting === 'on'
      ? { before: opened.rule, after: opened.data }
      : null;
  const { status, readAgain } = useRuleSetStatus(wish);
  // An attempt to save that sent nothing yet ends when somebody closes the dialog or leaves the
  // page, and also when something else stands there than at the click, such as a notice.
  const attempt = useRef<{ sent: boolean } | null>(null);
  const isReady = wish !== null;
  useEffect(
    () => () => {
      if (!attempt.current?.sent) attempt.current = null;
    },
    [isReady, shown?.text]
  );

  const address = params.toString();
  const outcome = handled?.address === address ? handled.as : undefined;
  // The page goes on to the list only after a moment, and until then nothing may be saved here.
  const close = () => {
    attempt.current = null;
    setHandled({ address, as: 'closed' });
    router.replace('/rules');
  };
  if (hidden || outcome === 'closed') return null;

  let hint: Exclude<OpenedChange['state'], 'ready'> | Exclude<PreparedChanges, 'on'> | undefined;
  if (setting !== 'on') hint = setting;
  else if (!outcome && opened && opened.state !== 'ready') hint = opened.state;
  if (hint || outcome) {
    return (
      <Notice tone={outcome || hint === 'saved' ? 'ok' : 'warn'} onClose={close}>
        {setting === 'on' && change && (
          <strong className="mono mb-0.5 block wrap-anywhere" translate="no">
            {ruleName(change)}
          </strong>
        )}
        {t(`prepared.${outcome ?? hint!}`)}
      </Notice>
    );
  }
  if (!rules || !wish) return null;

  const review = reviewChange(wish, rules, status, locale);
  const text = JSON.stringify([wish.before, review]);
  // The list is also loaded anew when somebody comes back to this window.
  if (status !== undefined && (shown?.address !== address || shown.text !== text)) {
    setShown({ address, text, again: shown?.address === address });
  }
  const onSave = async () => {
    if (attempt.current) return;
    const mine = { sent: false };
    attempt.current = mine;
    setSaving('reads');
    // The click answers what the notice said.
    setError(null);
    setShown({ address, text, again: false });
    try {
      // Somebody else can have changed the rule set after these lines were read.
      const [rulesNow, statusNow = null] = await Promise.all([readRules(), readAgain()]);
      if (attempt.current !== mine) return;
      showRules(rulesNow);
      const now = openPreparedChange(change, rulesNow);
      if (now.state !== 'ready') return;
      const { rule: before, data: after } = now;
      const reviewNow = reviewChange({ before, after }, rulesNow, statusNow, locale);
      if (JSON.stringify([before, reviewNow]) !== text) return;
      mine.sent = true;
      setSaving('sent');
      const refusal = await save(before, after);
      if (refusal === null) setHandled({ address, as: 'done' });
      setError(refusal);
    } catch (err) {
      setError(saveError(err, [wish.after], locale));
    } finally {
      if (attempt.current === mine) attempt.current = null;
      setSaving(null);
    }
  };
  return (
    <PreparedChangeDialog
      change={wish}
      review={review}
      loaded={status !== undefined}
      traffic={trafficFact(wish.after.ruleSetId!, traffic.window, traffic, locale)}
      busy={saving !== null}
      sent={saving === 'sent'}
      error={[error, shown?.again && t('prepared.reread')].filter(Boolean).join(' ') || null}
      onEdit={() => onEdit(wish.before, wish.after)}
      onSave={() => void onSave()}
      onClose={() => {
        // The buttons are drawn anew only a moment after the change was sent.
        if (!attempt.current?.sent) close();
      }}
    />
  );
}
