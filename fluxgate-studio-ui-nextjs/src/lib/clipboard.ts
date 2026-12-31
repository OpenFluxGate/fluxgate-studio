/**
 * Copies the text of an element. Browsers offer the clipboard only over https and on localhost, so
 * the text is selected and copied the old way everywhere else. When that fails too, it stays
 * selected and the person can copy it with the keyboard.
 */
export async function copyTextOf(element: HTMLElement): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(element.textContent ?? '');
    return true;
  } catch {
    const selection = window.getSelection();
    selection?.selectAllChildren(element);
    const copied = document.execCommand('copy');
    if (copied) selection?.removeAllRanges();
    return copied;
  }
}

/** Copies a text that stands nowhere on the page. */
export async function copyText(text: string): Promise<boolean> {
  const element = document.createElement('span');
  element.textContent = text;
  document.body.append(element);
  try {
    return await copyTextOf(element);
  } finally {
    element.remove();
  }
}
