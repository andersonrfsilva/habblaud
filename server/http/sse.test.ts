import { afterEach, describe, expect, it, vi } from 'vitest';
import { EventEmitter } from 'node:events';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { PassThrough } from 'node:stream';
import { createGunzip } from 'node:zlib';
import type { OfficeSnapshot } from '../../shared/types';
import { setQuiet } from '../log';
import { NameStore } from '../model/names';
import { Office, type CommitResult } from '../model/office';
import { frame, Hub, openSse } from './sse';

setQuiet(true);

let hub: Hub | null = null;
afterEach(() => {
  hub?.stop();
  hub = null;
});

function setup() {
  const flag = { broken: true };
  const now = Date.now();
  const office = new Office({
    names: new NameStore(null),
    version: 't',
    startedAt: now,
    accounts: (s) => [{ id: 'acc', short: 'C', name: 'Conta C', color: '#f08a3c', configDir: '/x', sessions: s.get('acc') ?? 0, usageStatus: 'disabled' }],
    sources: () => [],
    accountName: () => 'Conta C',
    permissions: () => {
      if (flag.broken) throw new Error('falhou');
      return new Map();
    },
  });
  hub = new Hub(office, { throttleMs: 5, retryMs: 20, marks: () => [{ sessionId: 'marked' }] });
  return { office, hub, flag, now };
}

describe('Hub com snapshot que falha', () => {
  it('erro no snapshot não escapa do timer e a próxima tentativa transmite sozinha', async () => {
    const { office, hub, flag } = setup();
    const snapshots: OfficeSnapshot[] = [];
    hub.onSnapshot((s) => snapshots.push(s));
    hub.start();
    office.markDirty();
    await new Promise((r) => setTimeout(r, 60));
    expect(snapshots).toHaveLength(0);
    flag.broken = false;
    await vi.waitFor(() => expect(snapshots).toHaveLength(1));
  });

  it('falha não descarta feed nem avisos pendentes', async () => {
    const { office, hub, flag, now } = setup();
    const chunks: string[] = [];
    const fake = {
      destroyed: false,
      writableEnded: false,
      writableLength: 0,
      write: (c: string) => {
        chunks.push(c);
        return true;
      },
      on: () => {},
      end: () => {},
    };
    (hub as unknown as { clients: Set<unknown> }).clients.add(fake);
    hub.start();
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/loja/', role: 'Agente principal', startedAt: now, status: 'working' });
    office.addActivity('acc:1', { id: 'a1', at: now, kind: 'read', icon: '📖', text: 'Lendo x' }, true);
    await new Promise((r) => setTimeout(r, 60));
    expect(chunks.join('')).not.toContain('event: feed');
    flag.broken = false;
    await vi.waitFor(() => expect(chunks.some((c) => c.includes('event: feed') && c.includes('"a1"'))).toBe(true));
  });

  it('current() continua propagando o erro', () => {
    const { office, hub, flag } = setup();
    office.markDirty();
    expect(() => hub.current()).toThrow('falhou');
    flag.broken = false;
    expect(typeof hub.current().rev).toBe('number');
    expect(() => hub.current()).not.toThrow();
  });
});

describe('stream de alertas', () => {
  it('mantém leitor e legado em 15 s sem atrasar avisos entre os pings de 30 s', () => {
    vi.useFakeTimers();
    try {
      const { office, hub, flag } = setup();
      flag.broken = false;
      const channels = (['full', 'reader', 'alerts'] as const).map((view) => {
        const chunks: string[] = [];
        const req = Object.assign(new EventEmitter(), { headers: {}, socket: { setTimeout() {}, setNoDelay() {} } });
        const res = Object.assign(new EventEmitter(), {
          setHeader() {}, writeHead() {}, write(c: string) { chunks.push(c); return true; }, end() {},
        });
        hub.attach(req as unknown as IncomingMessage, res as unknown as ServerResponse, view);
        return chunks;
      });
      const counts = () => channels.map((chunks) => chunks.filter((c) => c === ': ping\n\n').length);
      hub.start();
      vi.advanceTimersByTime(15_000);
      expect(counts()).toEqual([1, 1, 0]);
      vi.spyOn(office, 'commit').mockReturnValueOnce({
        snapshot: hub.current(), changed: false, feed: [], notices: [{ kind: 'done', agentId: 'a' }],
      } as unknown as CommitResult);
      hub.flush();
      expect(channels[2].at(-1)).toContain('event: notice');
      vi.advanceTimersByTime(45_000);
      expect(counts()).toEqual([4, 4, 2]);
    } finally {
      vi.restoreAllMocks();
      vi.useRealTimers();
    }
  });

  it('mantém as duas visões, filtra mudanças e ordena snapshot antes dos avisos', () => {
    const { office, hub, flag, now } = setup();
    flag.broken = false;
    const full: string[] = [];
    const alerts: string[] = [];
    function attach(chunks: string[], view: 'full' | 'alerts') {
      const req = Object.assign(new EventEmitter(), {
        headers: {}, socket: { setTimeout() {}, setNoDelay() {} },
      }) as unknown as IncomingMessage;
      const res = Object.assign(new EventEmitter(), {
        destroyed: false, writableEnded: false, writableLength: 0,
        setHeader() {}, writeHead() {}, write(chunk: string) { chunks.push(chunk); return true; }, end() {},
      }) as unknown as ServerResponse;
      hub.attach(req, res, view);
      return { req, res };
    }
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p/loja/', role: 'Agente principal', startedAt: now, status: 'working' });
    const legacy = attach(full, 'full');
    const light = attach(alerts, 'alerts');
    const initial = JSON.parse(alerts.find((s) => s.startsWith('event: snapshot'))!.split('data: ')[1]);
    expect(initial.agents).toHaveLength(1);
    expect(initial.agents[0]).toMatchObject({ id: 'acc:1', project: '/p/loja', status: 'working' });
    expect(initial).not.toHaveProperty('rev');
    expect(full.join('')).toContain('event: feed');
    expect(alerts.join('')).not.toContain('event: feed');
    full.length = 0;
    alerts.length = 0;
    office.addActivity('acc:1', { id: 'a1', at: now, kind: 'read', icon: 'x', text: 'irrelevante' }, true);
    hub.flush();
    expect(full.join('')).toContain('event: snapshot');
    expect(alerts.join('')).not.toContain('event: snapshot');

    const base = hub.current();
    const agent = base.agents[0];
    const commit = (permission: unknown, notices: unknown[] = [], extra: object = {}) => {
      vi.spyOn(office, 'commit').mockReturnValueOnce({
        changed: true,
        snapshot: { ...base, agents: [{ ...agent, ...extra, permission }] },
        feed: [{ id: 'private' }],
        notices,
      } as unknown as CommitResult);
      hub.flush();
    };
    alerts.length = 0;
    commit({ id: 'one', questions: [{ question: 'segredo' }] }, [
      { kind: 'wait', agentId: agent.id }, { kind: 'arrive' },
    ]);
    expect(alerts[0]).toContain('event: snapshot');
    expect(alerts[0]).toContain('"questions":[{}]');
    expect(alerts[0]).not.toContain('segredo');
    expect(alerts[1]).toContain('event: notice');
    expect(alerts.join('')).not.toContain('arrive');
    alerts.length = 0;
    commit({ id: 'one' }, [{ kind: 'done', agentId: agent.id }]);
    expect(alerts[0]).toContain('event: snapshot');
    expect(alerts[0]).not.toContain('"questions"');
    expect(alerts[1]).toContain('"kind":"done"');
    alerts.length = 0;
    commit({ id: 'one' }, [{ kind: 'done', agentId: agent.id }]);
    expect(alerts).toHaveLength(1);
    expect(alerts[0]).toContain('event: notice');
    alerts.length = 0;
    commit({ id: 'two' });
    expect(alerts.join('')).toContain('"id":"two"');
    alerts.length = 0;
    commit(undefined);
    expect(alerts.join('')).not.toContain('"permission"');
    alerts.length = 0;
    commit(undefined, [], { parentId: 'parent' });
    expect(alerts.join('')).toContain('"agents":[]');
    vi.restoreAllMocks();
    light.req.emit('close');
    legacy.req.emit('close');
    expect(hub.size).toBe(0);
  });
});

it('reader recebe marcas e versões de catálogo sem alterar full nem alertas', () => {
  const { office, hub, flag, now } = setup();
  flag.broken = false;
  office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p', role: 'principal', startedAt: now, status: 'working' });
  const base = hub.current();
  const agent = { ...base.agents[0], models: ['a'], nonZdrModels: ['a'], modelPrices: { a: { input: 1, output: 2 } } };
  let snapshot = { ...base, agents: [agent] };
  vi.spyOn(office, 'commit').mockImplementation(() => ({ changed: true, snapshot, feed: [], notices: [] }));
  hub.flush();
  const chunks: Record<string, string[]> = { full: [], reader: [], desktop: [], alerts: [] };
  const connections: EventEmitter[] = [];
  for (const view of ['full', 'reader', 'desktop', 'alerts'] as const) {
    const req = Object.assign(new EventEmitter(), { headers: {}, socket: { setTimeout() {}, setNoDelay() {} } }) as unknown as IncomingMessage;
    const res = Object.assign(new EventEmitter(), {
      destroyed: false, writableEnded: false, writableLength: 0,
      setHeader() {}, writeHead() {}, write(chunk: string) { chunks[view].push(chunk); return true; }, end() {},
    }) as unknown as ServerResponse;
    hub.attach(req, res, view);
    connections.push(req);
  }
  const data = (view: string) => JSON.parse(chunks[view].filter((s) => s.startsWith('event: snapshot')).at(-1)!.split('data: ')[1]);
  const reader = data('reader').agents[0];
  expect(reader).not.toHaveProperty('models');
  expect(reader).not.toHaveProperty('modelPrices');
  expect(reader).not.toHaveProperty('nonZdrModels');
  expect(reader).not.toHaveProperty('modelIntelligence');
  expect(typeof reader.modelCatalog).toBe('string');
  expect(data('desktop').agents[0]).toEqual(reader);
  expect(data('full').agents[0].models).toEqual(['a']);
  expect(data('full').agents[0].nonZdrModels).toEqual(['a']);
  expect(data('alerts').agents[0]).not.toHaveProperty('modelCatalog');
  expect(chunks.reader.join('')).toContain('event: marks');
  expect(chunks.alerts.join('')).not.toContain('event: marks');
  const revision = (view: string) => Number(chunks[view].filter((s) => s.startsWith('event: notes')).at(-1)?.split('data: ')[1]);
  const notesAtConnect = revision('reader');
  expect(notesAtConnect).toBeGreaterThan(0);
  expect(revision('desktop')).toBe(notesAtConnect);
  expect(chunks.full.join('')).not.toContain('event: notes');
  expect(chunks.alerts.join('')).not.toContain('event: notes');
  chunks.reader.length = 0;
  hub.sendMarks();
  expect(chunks.reader.join('')).toContain('event: marks');
  hub.sendNotes();
  expect(revision('reader')).toBe(notesAtConnect + 1);
  expect(revision('desktop')).toBe(notesAtConnect + 1);
  expect(chunks.full.join('')).not.toContain('event: notes');
  snapshot = { ...snapshot, agents: [{ ...agent, modelPrices: { a: { input: 3, output: 2 } } }] };
  hub.flush();
  expect(data('reader').agents[0].modelCatalog).not.toBe(reader.modelCatalog);
  const priced = data('reader').agents[0].modelCatalog;
  snapshot = { ...snapshot, agents: [{ ...snapshot.agents[0], nonZdrModels: [] }] };
  hub.flush();
  expect(data('reader').agents[0].modelCatalog).not.toBe(priced);
  vi.spyOn(office, 'commit').mockReturnValueOnce({
    changed: false, snapshot, feed: [], notices: [{ kind: 'wait', agentId: agent.id }, { kind: 'arrive', agentId: agent.id }],
  } as unknown as CommitResult);
  for (const view of Object.keys(chunks)) chunks[view].length = 0;
  hub.flush();
  expect(chunks.desktop.join('')).toContain('"kind":"wait"');
  expect(chunks.desktop.join('')).toContain('"kind":"arrive"');
  expect(chunks.reader.join('')).not.toContain('event: notice');
  expect(chunks.alerts.join('')).toContain('"kind":"wait"');
  expect(chunks.alerts.join('')).not.toContain('"kind":"arrive"');
  for (const req of connections) req.emit('close');
  vi.restoreAllMocks();
});

describe('resiliência SSE', () => {
  it('openSse com gzip entrega frames descompactados e ativa keepalive no socket do Hub', async () => {
    const req = Object.assign(new EventEmitter(), {
      headers: { 'accept-encoding': 'gzip' },
      socket: { setTimeout: vi.fn(), setNoDelay: vi.fn(), setKeepAlive: vi.fn() },
    }) as unknown as IncomingMessage;
    const res = Object.assign(new PassThrough(), {
      setHeader() {},
      writeHead: vi.fn(),
    }) as unknown as ServerResponse;
    const gunzip = createGunzip();
    const out: string[] = [];
    gunzip.on('data', (chunk: Buffer) => out.push(chunk.toString('utf8')));
    (res as unknown as PassThrough).pipe(gunzip);

    const write = openSse(req, res);
    expect(write('retry: 2000\n\n')).toBe(true);
    expect(write(frame('snapshot', { rev: 1 }))).toBe(true);
    expect((res.writeHead as ReturnType<typeof vi.fn>).mock.calls[0][1]).toMatchObject({ 'Content-Encoding': 'gzip' });

    await vi.waitFor(() => expect(out.join('')).toContain('event: snapshot\ndata: {"rev":1}\n\n'));
    res.emit('close');
    gunzip.destroy();

    const { hub, flag } = setup();
    flag.broken = false;
    const plainReq = Object.assign(new EventEmitter(), {
      headers: {},
      socket: { setTimeout: vi.fn(), setNoDelay: vi.fn(), setKeepAlive: vi.fn() },
    }) as unknown as IncomingMessage;
    const plainRes = Object.assign(new EventEmitter(), {
      destroyed: false, writableEnded: false, writableLength: 0,
      setHeader() {}, writeHead() {}, write() { return true; }, end() {},
    }) as unknown as ServerResponse;
    hub.attach(plainReq, plainRes, 'reader');
    expect(plainReq.socket.setKeepAlive).toHaveBeenCalledWith(true, 15_000);
    plainReq.emit('close');
  });

  it('evicta cliente simples e gzip acima de MAX_BUFFERED', async () => {
    const { office, hub, flag } = setup();
    flag.broken = false;
    const destroy = vi.fn();
    const req = Object.assign(new EventEmitter(), {
      headers: {},
      socket: { setTimeout() {}, setNoDelay() {}, setKeepAlive() {} },
    }) as unknown as IncomingMessage;
    const res = Object.assign(new EventEmitter(), {
      destroyed: false, writableEnded: false, writableLength: 0,
      setHeader() {}, writeHead() {}, write() { return true; }, end() {}, destroy,
    }) as unknown as ServerResponse;
    hub.attach(req, res, 'reader');
    expect(hub.size).toBe(1);
    (res as unknown as { writableLength: number }).writableLength = 8 * 1024 * 1024 + 1;
    office.addMain({ id: 'acc:slow', account: 'acc', sessionId: 's-slow', cwd: '/p', role: 'principal', startedAt: Date.now(), status: 'working' });
    hub.flush();
    expect(destroy).toHaveBeenCalledTimes(1);
    expect(hub.size).toBe(0);

    const gReq = Object.assign(new EventEmitter(), {
      headers: { 'accept-encoding': 'gzip' },
      socket: { setTimeout() {}, setNoDelay() {}, setKeepAlive() {} },
    }) as unknown as IncomingMessage;
    const gDestroy = vi.fn(function (this: { destroyed: boolean }) {
      this.destroyed = true;
      (this as unknown as EventEmitter).emit('close');
    });
    const gRes = Object.assign(new EventEmitter(), {
      destroyed: false,
      writableEnded: false,
      writableLength: 0,
      writable: true,
      setHeader() {},
      writeHead() {},
      write() { return false; },
      end() {},
      destroy: gDestroy,
    }) as unknown as ServerResponse;
    const write = openSse(gReq, gRes);
    const big = 'x'.repeat(1024 * 1024);
    for (let i = 0; i < 12 && !gDestroy.mock.calls.length; i++) write(big);
    await vi.waitFor(() => expect(gDestroy).toHaveBeenCalledTimes(1));
  });

  it('coalesce snapshots reader sob backpressure e não empilha atrás do ping', () => {
    vi.useFakeTimers();
    try {
      const { office, hub, flag, now } = setup();
      flag.broken = false;
      office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p', role: 'principal', startedAt: now, status: 'working' });
      const base = hub.current();
      const written: string[] = [];
      let backpressure = false;
      const req = Object.assign(new EventEmitter(), {
        headers: {},
        socket: { setTimeout() {}, setNoDelay() {}, setKeepAlive() {} },
      }) as unknown as IncomingMessage;
      const res = Object.assign(new EventEmitter(), {
        destroyed: false,
        writableEnded: false,
        writableLength: 0,
        setHeader() {},
        writeHead() {},
        write(chunk: string) {
          written.push(chunk);
          return !backpressure;
        },
        end() {},
      }) as unknown as ServerResponse;
      hub.attach(req, res, 'reader');
      written.length = 0;

      const sendRev = (rev: number, status: 'working' | 'idle') => {
        vi.spyOn(office, 'commit').mockReturnValueOnce({
          changed: true,
          snapshot: { ...base, rev, agents: [{ ...base.agents[0], status }] },
          feed: [],
          notices: [],
        } as unknown as CommitResult);
        hub.flush();
      };

      hub.start();
      backpressure = true;
      sendRev(10, 'idle');
      sendRev(11, 'working');
      vi.advanceTimersByTime(15_000);
      sendRev(12, 'idle');

      // Apenas o primeiro snapshot foi ao socket; ping e intermediário ficaram coalescidos.
      expect(written).toHaveLength(1);
      expect(written[0]).toContain('"rev":10');
      expect(written.join('')).not.toContain(': ping');

      backpressure = false;
      res.emit('drain');
      expect(written).toHaveLength(2);
      expect(written[1]).toContain('"rev":12');
      expect(written.join('')).not.toContain('"rev":11');
      req.emit('close');
    } finally {
      vi.restoreAllMocks();
      vi.useRealTimers();
    }
  });

  it('deduplica readerSnapshot quando só campos descartados pela visão reader ou voláteis mudam', () => {
    const { office, hub, flag, now } = setup();
    flag.broken = false;
    office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p', role: 'principal', startedAt: now, status: 'working' });
    const base = hub.current();
    const agent = base.agents[0];
    let snapshot: OfficeSnapshot = { ...base, agents: [{ ...agent, models: undefined, modelPrices: { a: { input: 1, output: 1 } } }] };
    vi.spyOn(office, 'commit').mockImplementation(() => ({ changed: true, snapshot, feed: [], notices: [] }));
    const chunks: string[] = [];
    const req = Object.assign(new EventEmitter(), {
      headers: {},
      socket: { setTimeout() {}, setNoDelay() {}, setKeepAlive() {} },
    }) as unknown as IncomingMessage;
    const res = Object.assign(new EventEmitter(), {
      destroyed: false, writableEnded: false, writableLength: 0,
      setHeader() {}, writeHead() {}, write(chunk: string) { chunks.push(chunk); return true; }, end() {},
    }) as unknown as ServerResponse;
    hub.attach(req, res, 'reader');
    chunks.length = 0;

    // Só rev/serverTime mudaram.
    snapshot = { ...snapshot, rev: base.rev + 1, serverTime: base.serverTime + 500 };
    hub.flush();
    expect(chunks).toHaveLength(0);

    // Só campos removidos da visão reader mudaram (sem `models`, não há `modelCatalog`).
    snapshot = {
      ...snapshot,
      rev: base.rev + 2,
      agents: [{ ...agent, models: undefined, modelPrices: { a: { input: 9, output: 9 } }, nonZdrModels: ['a'] }],
    };
    hub.flush();
    expect(chunks).toHaveLength(0);

    // Mudança real chega normalmente.
    snapshot = { ...snapshot, rev: base.rev + 3, agents: [{ ...agent, models: undefined, status: 'idle' }] };
    hub.flush();
    expect(chunks).toHaveLength(1);
    expect(chunks[0]).toContain('"status":"idle"');
    req.emit('close');
    vi.restoreAllMocks();
  });

  it('current() respeita throttleMs sem cancelar o timer pendente nem disparar transmissões extras', () => {
    vi.useFakeTimers();
    try {
      const { office, flag, now } = setup();
      flag.broken = false;
      const throttled = new Hub(office, { throttleMs: 200, retryMs: 20 });
      hub = throttled;
      const chunks: string[] = [];
      const req = Object.assign(new EventEmitter(), {
        headers: {},
        socket: { setTimeout() {}, setNoDelay() {}, setKeepAlive() {} },
      }) as unknown as IncomingMessage;
      const res = Object.assign(new EventEmitter(), {
        destroyed: false, writableEnded: false, writableLength: 0,
        setHeader() {}, writeHead() {}, write(chunk: string) { chunks.push(chunk); return true; }, end() {},
      }) as unknown as ServerResponse;
      throttled.start();
      throttled.attach(req, res, 'full');
      chunks.length = 0;

      const rev0 = throttled.current().rev;
      office.addMain({ id: 'acc:1', account: 'acc', sessionId: 's1', cwd: '/p', role: 'principal', startedAt: now, status: 'working' });
      vi.advanceTimersByTime(50);
      expect(throttled.current().rev).toBe(rev0 + 1);
      vi.advanceTimersByTime(50);
      expect(throttled.current().rev).toBe(rev0 + 1);
      vi.advanceTimersByTime(50);
      expect(throttled.current().rev).toBe(rev0 + 1);
      expect(chunks).toHaveLength(0);

      // Faltam só 50 ms para fechar os 200 ms originais: o timer não foi cancelado nem adiado.
      vi.advanceTimersByTime(50);
      const sent = chunks.filter((c) => c.startsWith('event: snapshot'));
      expect(sent).toHaveLength(1);
      expect(sent[0]).toContain('"acc:1"');

      // Chamadas repetidas depois do flush dentro da nova janela não disparam novas transmissões.
      office.addActivity('acc:1', { id: 'a1', at: now, kind: 'read', icon: '📖', text: 'Lendo' }, true);
      vi.advanceTimersByTime(50);
      throttled.current();
      throttled.current();
      expect(chunks.filter((c) => c.startsWith('event: snapshot'))).toHaveLength(1);
      vi.advanceTimersByTime(150);
      expect(chunks.filter((c) => c.startsWith('event: snapshot'))).toHaveLength(2);
      req.emit('close');
    } finally {
      vi.restoreAllMocks();
      vi.useRealTimers();
    }
  });
});
