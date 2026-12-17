import { afterEach, describe, expect, it, vi } from 'vitest';
import { EventEmitter } from 'node:events';
import type { IncomingMessage, ServerResponse } from 'node:http';
import type { OfficeSnapshot } from '../../shared/types';
import { setQuiet } from '../log';
import { NameStore } from '../model/names';
import { Office, type CommitResult } from '../model/office';
import { Hub } from './sse';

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
