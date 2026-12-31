import { afterEach, describe, expect, it, vi } from 'vitest';

import { copyText, copyTextOf } from './clipboard';

const element = { textContent: 'claude mcp list' } as HTMLElement;

function browser({ clipboard, command }: { clipboard?: () => Promise<void>; command: boolean }) {
  const selection = { selectAllChildren: vi.fn(), removeAllRanges: vi.fn() };
  const execCommand = vi.fn(() => command);
  vi.stubGlobal('navigator', clipboard ? { clipboard: { writeText: vi.fn(clipboard) } } : {});
  vi.stubGlobal('window', { getSelection: () => selection });
  const added = { textContent: '', remove: vi.fn() };
  const body = { append: vi.fn() };
  vi.stubGlobal('document', { execCommand, body, createElement: () => added });
  return { selection, execCommand, added, body };
}

afterEach(() => vi.unstubAllGlobals());

describe('copying a command', () => {
  it('uses the clipboard where the browser offers it', async () => {
    const { execCommand } = browser({ clipboard: async () => {}, command: true });
    expect(await copyTextOf(element)).toBe(true);
    expect(navigator.clipboard.writeText).toHaveBeenCalledWith('claude mcp list');
    expect(execCommand).not.toHaveBeenCalled();
  });

  it('copies the selected text on a plain http address', async () => {
    const { selection } = browser({ command: true });
    expect(await copyTextOf(element)).toBe(true);
    expect(selection.selectAllChildren).toHaveBeenCalledWith(element);
    expect(selection.removeAllRanges).toHaveBeenCalledOnce();
  });

  it('copies a text that is not on the page and leaves nothing behind', async () => {
    const { selection, added, body } = browser({ command: true });
    expect(await copyText('https://studio.example.com/rules')).toBe(true);
    expect(added.textContent).toBe('https://studio.example.com/rules');
    expect(body.append).toHaveBeenCalledWith(added);
    expect(selection.selectAllChildren).toHaveBeenCalledWith(added);
    expect(added.remove).toHaveBeenCalledOnce();
  });

  it('leaves the text selected when nothing else works', async () => {
    const { selection } = browser({
      clipboard: () => Promise.reject(new Error('refused')),
      command: false,
    });
    expect(await copyTextOf(element)).toBe(false);
    expect(selection.selectAllChildren).toHaveBeenCalledWith(element);
    expect(selection.removeAllRanges).not.toHaveBeenCalled();
  });
});
