import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

import { expect, it, vi } from 'vitest';

const modal = vi.hoisted(() => ({ close: () => {} }));
vi.mock('./I18nProvider', () => ({ useI18n: () => ({ t: (key: string) => key, locale: 'en' }) }));
vi.mock('./overlay', () => ({
  Modal: ({ onClose, children }: { onClose: () => void; children: React.ReactNode }) => {
    modal.close = onClose;
    return children;
  },
}));

import { ConfirmChangeDialog } from './ConfirmChangeDialog';

it.each([
  [false, 1],
  [true, 0],
])('closes while the request runs %s: %i times', (busy, times) => {
  const onCancel = vi.fn();
  renderToStaticMarkup(
    React.createElement(ConfirmChangeDialog, {
      title: 'login / r1',
      changes: [],
      busy,
      warnings: [],
      onCancel,
      onConfirm: () => {},
    })
  );
  modal.close();
  expect(onCancel).toHaveBeenCalledTimes(times);
});
