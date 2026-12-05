import { afterEach, expect, it, vi } from 'vitest';

type FakeTerm = { key: (e: Partial<KeyboardEvent>) => boolean; data: (text: string) => void; writes: string[] };
const mocks = vi.hoisted(() => ({ term: null as unknown as FakeTerm, post: vi.fn() }));
vi.mock('@xterm/xterm/css/xterm.css', () => ({}));
vi.mock('@xterm/addon-fit', () => ({ FitAddon: class { fit() {} } }));
vi.mock('@xterm/xterm', () => ({ Terminal: class {
  cols = 80; rows = 24;
  key: FakeTerm['key'] = () => true; data: FakeTerm['data'] = () => {}; writes: string[] = [];
  constructor() { mocks.term = this; }
  loadAddon() {} open() {} reset() {} focus() {}
  write(text: string) { this.writes.push(text); }
  attachCustomKeyEventHandler(fn: FakeTerm['key']) { this.key = fn; }
  onData(fn: FakeTerm['data']) { this.data = fn; } onResize() {}
} }));
vi.mock('./ptyapi', () => ({ postPty: mocks.post }));
import { PtyPane } from './ptypane';

class Stream {
  static CLOSED = 2;
  static last: Stream;
  readyState = 0;
  handlers = new Map<string, (e: { data: string }) => void>();
  constructor(_url: string) { Stream.last = this; }
  addEventListener(type: string, fn: (e: { data: string }) => void) { this.handlers.set(type, fn); }
  close() { this.readyState = 2; }
  emit(type: string, data = '') { this.handlers.get(type)?.({ data }); }
}
function setup() {
  vi.stubGlobal('document', { createElement: () => ({ isConnected: false }) });
  vi.stubGlobal('ResizeObserver', class { observe() {} });
  vi.stubGlobal('EventSource', Stream);
  mocks.post.mockReset();
}
afterEach(() => vi.unstubAllGlobals());

it('avisa queda, reconexão e perda e bloqueia entrada após perda', async () => {
  setup();
  const links: string[] = [];
  const pane = new PtyPane(() => {}, (state) => links.push(state));
  pane.attach('p');
  const stream = Stream.last;
  stream.emit('error');
  stream.emit('reset', '"ok"');
  stream.readyState = Stream.CLOSED;
  stream.emit('error');
  mocks.term.data('x');
  await Promise.resolve();
  expect(links).toEqual(['reconnecting', 'live', 'lost']);
  expect(mocks.post).not.toHaveBeenCalled();
});

it('mostra falha de envio e F6 sai sem capturar Esc', async () => {
  setup();
  mocks.post.mockRejectedValue(new Error('rede'));
  const leave = vi.fn();
  const pane = new PtyPane(() => {}, () => {}, leave);
  pane.attach('p');
  mocks.term.data('x');
  await vi.waitFor(() => expect(mocks.term.writes.join('')).toContain('não foi possível enviar: rede'));
  const preventDefault = vi.fn();
  expect(mocks.term.key({ key: 'F6', type: 'keydown', preventDefault })).toBe(false);
  expect(leave).toHaveBeenCalledOnce();
  expect(preventDefault).toHaveBeenCalledOnce();
  expect(mocks.term.key({ key: 'Escape', type: 'keydown' })).toBe(true);
});

it('mantém ordem ao voltar para um pty com envio pendente', async () => {
  setup();
  let release!: () => void;
  const gate = new Promise<void>((resolve) => { release = resolve; });
  mocks.post.mockImplementationOnce(() => gate).mockResolvedValue(undefined);
  const pane = new PtyPane(() => {});
  pane.attach('a');
  mocks.term.data('1');
  await Promise.resolve();
  pane.attach('b');
  mocks.term.data('x');
  pane.attach('a');
  mocks.term.data('2');
  await Promise.resolve();
  expect(mocks.post.mock.calls.filter(([url]) => url.includes('/a/input'))).toHaveLength(1);
  release();
  await vi.waitFor(() => expect(mocks.post.mock.calls.filter(([url]) => url.includes('/a/input'))).toHaveLength(2));
  expect(mocks.post.mock.calls.filter(([url]) => url.includes('/a/input')).map(([, body]) => body.data)).toEqual(['1', '2']);
});
