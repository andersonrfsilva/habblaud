import { afterEach, describe, expect, it, vi } from 'vitest';
import type * as Dom from './dom';

const { copyText } = vi.hoisted(() => ({ copyText: vi.fn() }));
vi.mock('./dom', async (importOriginal) => ({ ...await importOriginal<typeof Dom>(), copyText }));

import { HistoryPopover } from './history';

describe('cópia do comando no histórico', () => {
  afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); vi.clearAllMocks(); });

  it('copia o comando e anuncia o resultado, depois restaura o rótulo', async () => {
    vi.useFakeTimers();
    vi.stubGlobal('window', globalThis);
    const attributes = new Map<string, string>();
    let click: () => Promise<void>;
    const button = {
      className: '', innerHTML: '', title: '',
      setAttribute: (name: string, value: string) => attributes.set(name, value),
      getAttribute: (name: string) => attributes.get(name),
      addEventListener: (_name: string, listener: () => Promise<void>) => { click = listener; },
      classList: { toggle: vi.fn(), remove: vi.fn() },
    };
    vi.stubGlobal('document', { createElement: () => button });
    const announce = vi.fn();
    const history = Object.create(HistoryPopover.prototype) as HistoryPopover;
    Object.assign(history, { ctx: { announce } });
    copyText.mockResolvedValue(true);
    const internals = history as unknown as { copyButton(row: object, command: string): HTMLButtonElement };
    const result = internals.copyButton({}, 'cd \'/project\' && claude --resume id');
    expect(result).toBe(button);
    await click!();
    expect(copyText).toHaveBeenCalledWith("cd '/project' && claude --resume id");
    expect(announce).toHaveBeenCalledWith('Copiado!');
    expect(attributes.get('aria-label')).toBe('Copiado!');
    vi.advanceTimersByTime(1400);
    expect(attributes.get('aria-label')).toBe('Copiar comando para retomar');
  });

  it('mostra e seleciona o comando quando a cópia falha', () => {
    const attributes = new Map<string, string>();
    const field = {
      className: '', value: '', readOnly: false,
      setAttribute: (name: string, value: string) => attributes.set(name, value),
      focus: vi.fn(), select: vi.fn(),
    };
    vi.stubGlobal('document', { createElement: () => field });
    const row = { querySelector: () => null, append: vi.fn() };
    const history = Object.create(HistoryPopover.prototype) as HistoryPopover;
    const internals = history as unknown as { showFallback(row: object, command: string): void };
    internals.showFallback(row, 'comando');
    expect(row.append).toHaveBeenCalledWith(field);
    expect(field.value).toBe('comando');
    expect(field.readOnly).toBe(true);
    expect(attributes.get('aria-label')).toBe('Comando para retomar a sessão');
    expect(field.focus).toHaveBeenCalled();
    expect(field.select).toHaveBeenCalled();
  });
});
