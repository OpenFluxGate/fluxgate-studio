'use client';

import React from 'react';

import { AlertTriangle, ArrowRight } from 'lucide-react';

import { type FieldChange } from '@/lib/ruleDiff';

import { BUTTON, BUTTON_DANGER, WAITING } from './controls';
import { useI18n } from './I18nProvider';
import { Modal } from './overlay';
import { TD, TH } from './ui';

/** What changes, one row for each value. */
export function ChangeTable({ changes }: { changes: FieldChange[] }) {
  const { t } = useI18n();
  if (changes.length === 0) return null;
  return (
    <table className="mb-3 w-full text-[13px]">
      <thead>
        <tr>
          <th scope="col" className={TH}>
            {t('confirm.field')}
          </th>
          <th scope="col" className={TH}>
            {t('confirm.before')}
          </th>
          <th scope="col" className={`${TH} w-6`}>
            <span className="sr-only">→</span>
          </th>
          <th scope="col" className={TH}>
            {t('confirm.after')}
          </th>
        </tr>
      </thead>
      <tbody>
        {changes.map((change, index) => (
          <tr key={index}>
            <td className={`${TD} text-fg2`}>{change.label}</td>
            <td
              className={`${TD} text-muted wrap-anywhere ${change.before ? 'decoration-bad/60 line-through' : ''}`}
            >
              {change.before || t('value.empty')}
            </td>
            <td className={TD}>
              <ArrowRight size={14} aria-hidden className="text-muted" />
            </td>
            <td className={`${TD} text-fg font-medium wrap-anywhere`}>
              {change.after || t('value.empty')}
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/** What the change does beyond the values in the table. */
export function ChangeWarnings({
  lines,
  ref,
}: {
  lines: string[];
  ref?: React.Ref<HTMLDivElement>;
}) {
  return (
    <div
      ref={ref}
      role="note"
      tabIndex={-1}
      className="border-warn-line bg-warn-soft text-warn flex items-start gap-2 rounded-md border px-3 py-2 text-[13px]"
    >
      <AlertTriangle size={15} aria-hidden className="mt-0.5 shrink-0" />
      <div className="min-w-0 space-y-1.5 wrap-anywhere">
        {lines.map((line) => (
          <p key={line}>{line}</p>
        ))}
      </div>
    </div>
  );
}

export function ConfirmChangeDialog({
  title,
  changes,
  busy,
  confirmLabel,
  note,
  warnings,
  loading = false,
  onCancel,
  onConfirm,
}: {
  title: string;
  changes: FieldChange[];
  busy: boolean;
  confirmLabel?: string;
  note?: string;
  warnings: string[];
  /** More warnings can still come, so nobody can confirm yet. */
  loading?: boolean;
  onCancel: () => void;
  onConfirm: () => void;
}) {
  const { t } = useI18n();
  return (
    <Modal
      title={t('rules.confirmTitle')}
      description={title}
      // A request on its way cannot be taken back, so the dialog stays until its answer.
      onClose={busy ? () => {} : onCancel}
      size="md"
      footer={
        <>
          <button
            type="button"
            className={BUTTON}
            onClick={onCancel}
            disabled={busy}
            data-autofocus
          >
            {t('common.cancel')}
          </button>
          <button
            type="button"
            className={`${BUTTON_DANGER} ${WAITING}`}
            onClick={() => !loading && onConfirm()}
            disabled={busy}
            aria-disabled={loading}
          >
            {confirmLabel ?? t('rules.confirmSave')}
          </button>
        </>
      }
    >
      <ChangeTable changes={changes} />
      {note && <p className="text-fg2 mb-3 text-[13px]">{note}</p>}
      <ChangeWarnings lines={warnings} />
    </Modal>
  );
}
