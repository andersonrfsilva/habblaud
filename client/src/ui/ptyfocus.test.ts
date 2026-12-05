import { afterEach, expect, it, vi } from 'vitest';

class ElementStub {
  hidden = false;
  isConnected = true;
  classList = { toggle() {} };
  children: ElementStub[] = [];
  listeners = new Map<string, (event: KeyboardEvent) => void>();
  focus = vi.fn();
  append(...children: ElementStub[]) { this.children.push(...children); }
  contains(node: unknown): boolean { return node === this || this.children.some((child) => child?.contains?.(node)); }
  addEventListener(type: string, listener: (event: KeyboardEvent) => void) { this.listeners.set(type, listener); }
}
vi.mock('./dom', () => ({
  h: (_tag: string, props: { hidden?: boolean }, ...children: ElementStub[]) => {
    const el = new ElementStub(); el.hidden = !!props.hidden; el.append(...children); return el;
  },
  iconButton: () => new ElementStub(),
  setText: () => {}, setHidden: (el: ElementStub, hidden: boolean) => { el.hidden = hidden; },
}));
vi.mock('./widgets', () => ({ createAccountChip: () => new ElementStub(), updateAccountChip: () => {} }));
vi.mock('./termactions', () => ({ TermActions: class { el = new ElementStub(); render() {} } }));
vi.mock('./termtabs', () => ({ TermTabs: class { el = new ElementStub(); render() {} } }));
vi.mock('./movable', () => ({ Movable: class { restore() {} }, maximizeButton: () => new ElementStub() }));
import { PtyPanel } from './pty';

afterEach(() => vi.unstubAllGlobals());
it('F6 volta ao terminal e Esc fora fecha e devolve foco', () => {
  const opener = new ElementStub();
  const body = new ElementStub();
  const doc = { activeElement: opener, body };
  vi.stubGlobal('document', doc);
  vi.stubGlobal('HTMLElement', ElementStub);
  const ctx = { store: { snapshot: { ptys: [] } }, agent: () => undefined, invalidate() {}, isNarrow: () => false };
  const panel = new PtyPanel(ctx as unknown as ConstructorParameters<typeof PtyPanel>[0]);
  panel.openAgent('a');
  const el = panel.el as unknown as ElementStub;
  const focus = vi.fn();
  Object.assign(panel, { info: { id: 'p' }, external: null, pane: { el: new ElementStub(), focus, detach() {} }, screen: { hidden: false } });
  const preventDefault = vi.fn();
  const event = { key: 'F6', target: el, preventDefault, stopPropagation() {} } as unknown as KeyboardEvent;
  el.listeners.get('keydown')!(event);
  expect(focus).toHaveBeenCalledOnce();
  doc.activeElement = el;
  el.listeners.get('keydown')!({ ...event, key: 'Escape' } as KeyboardEvent);
  expect(panel.isOpen).toBe(false);
  expect(opener.focus).toHaveBeenCalledOnce();
});
