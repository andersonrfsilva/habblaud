import http from 'node:http';
import type { AddressInfo } from 'node:net';
import { mkdirSync, realpathSync, symlinkSync, truncateSync, writeFileSync, readFileSync, statSync, readdirSync, existsSync } from 'node:fs';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AgentInfo, ModSummary, OfficeSnapshot, PermissionRequestInfo, UpdateStatus } from '../../shared/types';
import { CastLauncher } from '../cast/launcher';
import { NamedAgentSettings, PERSONA_MAX_CHARS } from '../cast/named';
import { CastStore } from '../model/cast';
import { ZeroClawConnector } from '../sources/zeroclaw/connector';
import { AccountsService } from '../accounts/service';
import { setQuiet } from '../log';
import { NameStore } from '../model/names';
import { Office, type OfficeDeps } from '../model/office';
import type { DeliveryIndex } from '../deliveries/deliveries';
import { DELIVERY_FILE_MAX_BYTES } from '../deliveries/files';
import { tempDir } from '../test/fixtures';
import { createApiHandler, type ApiDeps } from './app';
import { createRequestGuard, hostAllowed, hostnameOf, isLoopbackHost, originAllowed, parseAllowedHosts } from './guard';
import { Hub } from './sse';
import { createStaticHandler, IMMUTABLE, PAGE_CSP, REVALIDATE } from './static';
import { SUMMARY_INPUT_MAX, Summarizer } from '../summaries/summarizer';
import { MARKS_MAX, SessionMarksStore } from '../marks/store';
import { accessRooms } from '../spawn/folders';

setQuiet(true);

interface Env {
  base: string;
  office: Office;
  close: () => Promise<void>;
}

async function start(extra: Partial<ApiDeps> = {}, officeExtra: Partial<OfficeDeps> = {}, seedAgent = true): Promise<Env & { cleanup: () => void }> {
  const tmp = tempDir();
  const dir = join(tmp.dir, '.claude');
  mkdirSync(join(dir, 'sessions'), { recursive: true });
  const dist = join(tmp.dir, 'dist');
  mkdirSync(join(dist, 'assets', 'brand'), { recursive: true });
  mkdirSync(join(dist, 'bundle'), { recursive: true });
  writeFileSync(join(dist, 'index.html'), '<!doctype html><title>Habblaud</title>');
  writeFileSync(join(dist, 'bundle', 'main-abc12345.js'), 'console.log(1)');
  writeFileSync(join(dist, 'assets', 'brand', 'logo-mark.png'), 'png');
  writeFileSync(join(dist, 'assets', 'manifest.json'), '{}');
  const late: { office?: Office } = {};
  const accounts = new AccountsService({ dirs: [dir], home: tmp.dir, env: {}, onChange: () => late.office?.markDirty() });
  const office = new Office({
    names: new NameStore(null),
    version: '9.9.9',
    startedAt: Date.now(),
    accounts: (s) => accounts.list(s),
    sources: () => [],
    accountName: () => undefined,
    ...officeExtra,
  });
  late.office = office;
  const marks = new SessionMarksStore(null);
  const hub = new Hub(office, { throttleMs: 10, marks: () => marks.list() });
  hub.start();
  const api = createApiHandler({ office, hub, accounts, sources: () => [], version: '9.9.9', inDocker: false, marks, ...extra });
  const serveStatic = createStaticHandler(dist);
  const guard = createRequestGuard({ allowedHosts: new Set(['habblaud.lan']) });
  const server = http.createServer((req, res) => {
    if (guard(req, res)) return;
    const url = new URL(req.url ?? '/', 'http://x');
    if (!api(req, res, url)) serveStatic(req, res, url.pathname);
  });
  await new Promise<void>((ok) => server.listen(0, '127.0.0.1', ok));
  const port = (server.address() as AddressInfo).port;
  if (seedAgent) office.addMain({ id: '.claude:1', account: '.claude', sessionId: 's1', cwd: '/p/loja', role: 'Agente principal', startedAt: Date.now(), status: 'working' });
  return {
    base: `http://127.0.0.1:${port}`,
    office,
    close: () =>
      new Promise((ok) => {
        hub.stop();
        server.closeAllConnections();
        server.close(() => ok());
      }),
    cleanup: tmp.cleanup,
  };
}

async function snapshotOf(base: string): Promise<OfficeSnapshot> {
  return (await (await fetch(`${base}/api/snapshot`)).json()) as OfficeSnapshot;
}

const JSON_HEADERS = { 'Content-Type': 'application/json' };

/** Requisição crua (o fetch não deixa trocar o cabeçalho Host). */
function raw(base: string, path: string, opts: { method?: string; headers?: Record<string, string>; body?: string } = {}): Promise<{ status: number; body: string }> {
  const u = new URL(base);
  return new Promise((ok, fail) => {
    const req = http.request({ host: u.hostname, port: u.port, path, method: opts.method ?? 'GET', headers: opts.headers }, (res) => {
      let body = '';
      res.setEncoding('utf8');
      res.on('data', (c: string) => (body += c));
      res.on('end', () => ok({ status: res.statusCode ?? 0, body }));
    });
    req.on('error', fail);
    req.end(opts.body);
  });
}

describe('POST /api/mermaid', () => {
  it('renderiza SVG portátil e recusa diagramas inválidos ou pedidos sem permissão', async () => {
    const env = await start();
    try {
      for (const source of ['flowchart TD\nA[Início] --> B[Fim]', 'sequenceDiagram\nAlice->>Bob: Olá', 'stateDiagram-v2\n[*] --> Ativo', 'classDiagram\nclass Pessoa', 'erDiagram\nPESSOA ||--o{ PEDIDO : faz', 'xychart-beta\nx-axis [a, b]\nbar [1, 2]']) {
        const response = await fetch(`${env.base}/api/mermaid`, { method: 'POST', headers: JSON_HEADERS, body: JSON.stringify({ source }) });
        expect(response.status).toBe(200);
        expect(response.headers.get('content-type')).toContain('image/svg+xml');
        const svg = await response.text();
        expect(svg).toContain('<svg');
        expect(svg).toContain('<text');
        // AndroidSVG descarta o desenho com SVG 2 (auto-start-reverse) e o CSS quebrado do @import cortado.
        expect(svg).not.toMatch(/var\(|color-mix\(|@import|auto-start-reverse|display=swap/);
      }
      for (const source of ['not a diagram', '', 'x'.repeat(20_001), null]) {
        const response = await fetch(`${env.base}/api/mermaid`, { method: 'POST', headers: JSON_HEADERS, body: JSON.stringify({ source }) });
        expect(response.status).toBe(422);
        expect(await response.json()).toHaveProperty('error');
      }
      expect((await fetch(`${env.base}/api/mermaid`)).status).toBe(405);
      expect((await raw(env.base, '/api/mermaid', { method: 'POST', headers: { ...JSON_HEADERS, Host: 'habblaud.lan' }, body: JSON.stringify({ source: 'graph TD\nA --> B' }) })).status).toBe(403);
    } finally {
      await env.close();
      env.cleanup();
    }
  });
});

describe('rotas do auxiliar do elenco', () => {
  it('publica o catálogo ZeroClaw antes de qualquer sessão e aceita somente GET', async () => {
    const launcher = new CastLauncher({ dataDir: '/tmp', member: () => undefined, agents: () => [], account: () => undefined, changed: () => {} });
    const catalog = {
      provider: 'zeroclaw' as const,
      models: [{ alias: 'm_0123456789ab', model: 'anthropic/claude-sonnet' }, { alias: 'm_abcdef012345', model: 'openai/gpt-6' }],
      defaultModel: 'm_abcdef012345',
    };
    const models = vi.spyOn(launcher, 'models').mockReturnValue(catalog);
    const env = await start({ terminal: true, castLauncher: launcher }, {}, false);
    try {
      expect((await snapshotOf(env.base)).agents).toEqual([]);
      const res = await fetch(`${env.base}/api/cast/models`);
      expect(res.status).toBe(200);
      expect(await res.json()).toEqual(catalog);
      expect(models).toHaveBeenCalledTimes(1);
      for (const method of ['HEAD', 'POST', 'PUT', 'PATCH', 'DELETE']) {
        const denied = await fetch(`${env.base}/api/cast/models`, { method, headers: JSON_HEADERS });
        expect(denied.status).toBe(405);
        expect(denied.headers.get('allow')).toBe('GET');
      }
      expect((await raw(env.base, '/api/cast/models', { headers: { Host: 'habblaud.lan' } })).status).toBe(403);
      expect(models).toHaveBeenCalledTimes(1);
    } finally {
      models.mockRestore();
      await env.close();
      env.cleanup();
    }
  });
  it('Configurações › Retenção zero do Command Code: GET/POST com a trava do elenco', async () => {
    let zdr = false;
    const catalog = { models: ['a/b'], nonZdrModels: [] };
    const commandcodeZdr = { get: () => zdr, set: (on: boolean) => { zdr = on; return zdr; }, catalog: () => catalog };
    const off = await start({ terminal: true }, {}, false);
    try {
      expect((await fetch(`${off.base}/api/cast/commandcode`)).status).toBe(404);
    } finally {
      await off.close();
      off.cleanup();
    }
    const remote = await start({ terminal: true, commandcodeZdr, remote: { is: () => true, allows: () => false } }, {}, false);
    try {
      expect((await fetch(`${remote.base}/api/cast/commandcode`)).status).toBe(403);
      expect((await fetch(`${remote.base}/api/cast/commandcode`, { method: 'POST', headers: JSON_HEADERS, body: JSON.stringify({ zdr: true }) })).status).toBe(403);
      expect(zdr).toBe(false);
    } finally {
      await remote.close();
      remote.cleanup();
    }
    const env = await start({ terminal: true, commandcodeZdr }, {}, false);
    try {
      const get = await fetch(`${env.base}/api/cast/commandcode`);
      expect(get.status).toBe(200);
      expect(await get.json()).toEqual({ zdr: false, ...catalog });
      for (const body of [{}, { zdr: 'true' }, { zdr: 1 }, null]) {
        expect((await fetch(`${env.base}/api/cast/commandcode`, { method: 'POST', headers: JSON_HEADERS, body: JSON.stringify(body) })).status).toBe(400);
      }
      const post = await fetch(`${env.base}/api/cast/commandcode`, { method: 'POST', headers: JSON_HEADERS, body: JSON.stringify({ zdr: true }) });
      expect(post.status).toBe(200);
      expect(await post.json()).toEqual({ zdr: true, ...catalog });
      expect(await (await fetch(`${env.base}/api/cast/commandcode`)).json()).toEqual({ zdr: true, ...catalog });
    } finally {
      await env.close();
      env.cleanup();
    }
    let suggestions = true;
    const both = await start({ terminal: true, commandcodeZdr: { ...commandcodeZdr, suggestions: { get: () => ({ suggestions }), set: (on) => void (suggestions = on) } } }, {}, false);
    try {
      const send = (body: unknown) => fetch(`${both.base}/api/cast/commandcode`, { method: 'POST', headers: JSON_HEADERS, body: JSON.stringify(body) });
      for (const body of [{}, { suggestions: 'false' }, { suggestions: false, zdr: 1 }, { outro: true }]) expect((await send(body)).status).toBe(400);
      expect(suggestions).toBe(true);
      expect(await (await send({ suggestions: false })).json()).toEqual({ zdr: true, ...catalog, suggestions: false });
      expect(await (await send({ zdr: false })).json()).toEqual({ zdr: false, ...catalog, suggestions: false });
      expect(await (await send({ zdr: true, suggestions: true })).json()).toEqual({ zdr: true, ...catalog, suggestions: true });
      expect((await send({ suggestionsModel: { id: 'a/b', input: 1, output: 2 } })).status).toBe(400);
    } finally {
      await both.close();
      both.cleanup();
    }
    const picks: string[] = [];
    const pick = await start({ terminal: true, commandcodeZdr: { ...commandcodeZdr, suggestions: {
      get: () => ({ suggestions }), set: (on) => void (suggestions = on),
      choose: (m) => (picks.push(m.id), m.id === 'x/y' ? 'unlisted' : m.input > 1 ? 'price' : 'ok'),
    } } }, {}, false);
    try {
      const send = (body: unknown) => fetch(`${pick.base}/api/cast/commandcode`, { method: 'POST', headers: JSON_HEADERS, body: JSON.stringify(body) });
      expect((await send({ suggestionsModel: { id: 'a/b', input: '1', output: 2 } })).status).toBe(400);
      expect((await send({ suggestions: false, suggestionsModel: { id: 'x/y', input: 1, output: 2 } })).status).toBe(422);
      expect((await send({ suggestionsModel: { id: 'a/b', input: 9, output: 2 } })).status).toBe(409);
      expect(suggestions).toBe(true);
      expect((await send({ suggestionsModel: { id: 'a/b', input: 1, output: 2 } })).status).toBe(200);
      expect(picks).toEqual(['x/y', 'a/b', 'a/b']);
    } finally {
      await pick.close();
      pick.cleanup();
    }
  });
  it('publica catálogo OMP vazio sem auxiliar nem sessões', async () => {
    const launcher = new CastLauncher({ dataDir: '/tmp', member: () => undefined, agents: () => [], account: () => undefined, changed: () => {} });
    const env = await start({ terminal: true, castLauncher: launcher }, {}, false);
    try {
      expect(launcher.available()).toBe(false);
      const res = await fetch(`${env.base}/api/cast/models`);
      expect(res.status).toBe(200);
      expect(await res.json()).toEqual({ provider: 'omp', models: [] });
    } finally {
      await env.close();
      env.cleanup();
    }
  });
  it('recusa catálogo sem terminal ou sem launcher', async () => {
    const launcher = new CastLauncher({ dataDir: '/tmp', member: () => undefined, agents: () => [], account: () => undefined, changed: () => {} });
    for (const deps of [{ terminal: false, castLauncher: launcher }, { terminal: true }]) {
      const env = await start(deps, {}, false);
      try {
        expect((await fetch(`${env.base}/api/cast/models`)).status).toBe(403);
      } finally {
        await env.close();
        env.cleanup();
      }
    }
  });
  it('exige acesso local e aceita uma chamada após o poll', async () => {
    const agents: AgentInfo[] = [];
    const launcher = new CastLauncher({
      dataDir: '/tmp', member: () => ({ id: 'ana', name: 'Ana', kind: 'main', look: 'f', seed: 1 }),
      agents: () => agents, account: () => '/tmp', changed: () => {},
    });
    const env = await start({ terminal: true, castLauncher: launcher });
    try {
      const body = JSON.stringify({ mode: 'new' });
      const post = (path: string, payload = '{}') => fetch(`${env.base}${path}`, { method: 'POST', headers: JSON_HEADERS, body: payload });
      expect((await post('/api/cast/ana/start', body)).status).toBe(503);
      expect((await raw(env.base, '/api/host/cast/poll', { method: 'POST', headers: { Host: 'habblaud.lan', ...JSON_HEADERS }, body: '{}' })).status).toBe(403);
      expect((await post('/api/host/cast/poll')).status).toBe(200);
      const started = await post('/api/cast/ana/start', body);
      expect(started.status).toBe(202);
      expect(await started.json()).toMatchObject({ job: { cast: 'ana', op: 'start', status: 'queued' } });
      expect((await post('/api/cast/ana/start', body)).status).toBe(409);
      expect((await post('/api/agents/unknown/dismiss')).status).toBe(404);
      env.office.cast.put({ id: 'ana', name: 'Ana', kind: 'main', look: 'f', seed: 1 });
      env.office.addMain({ id: 'cast-ana', account: '.claude', sessionId: 'ana-session', cast: 'ana', cwd: '/a', role: 'Agente principal', startedAt: Date.now(), status: 'idle' });
      agents.push(env.office.get('cast-ana')!);
      const [job] = launcher.poll();
      launcher.ack({ results: [{ id: job.id, ok: true }] });
      launcher.tick();
      const dismissed = await post('/api/agents/cast-ana/dismiss');
      expect(dismissed.status).toBe(202);
      expect(await dismissed.json()).toMatchObject({ job: { cast: 'ana', op: 'stop', status: 'queued' } });
    } finally {
      await env.close();
      env.cleanup();
    }
  });
});

describe('agentes fixos: persona e Telegram', () => {
  async function setup() {
    const tmp = tempDir();
    let content = '';
    let exists = false;
    let active = false;
    const gateway = http.createServer(async (req, res) => {
      res.setHeader('Content-Type', 'application/json');
      if (req.url === '/api/channels') return void res.end(JSON.stringify({ channels: active ? [{ name: 'telegram.tiopatinhas', enabled: true, status: 'ready' }] : [] }));
      if (req.url !== '/api/personality/SOUL.md?agent=tiopatinhas') { res.writeHead(404); res.end('{}'); return; }
      if (req.method === 'PUT') {
        const chunks: Buffer[] = [];
        for await (const chunk of req) chunks.push(Buffer.from(chunk));
        content = JSON.parse(Buffer.concat(chunks).toString()).content;
        exists = true;
        res.end(JSON.stringify({ bytes_written: Buffer.byteLength(content) }));
      } else res.end(JSON.stringify({ content, exists, truncated: false }));
    });
    const listening = Promise.withResolvers<void>();
    gateway.listen(0, '127.0.0.1', listening.resolve);
    await listening.promise;
    const connector = new ZeroClawConnector({ url: `http://127.0.0.1:${(gateway.address() as AddressInfo).port}`, dataDir: tmp.dir });
    const cast = new CastStore(null, { namedAliases: ['tiopatinhas'] });
    cast.put({ id: 'pato', name: 'Pato', seed: 1, look: 'm', kind: 'main', agent: 'tiopatinhas' });
    const launcher = new CastLauncher({ dataDir: tmp.dir, member: (id) => cast.get(id), agents: () => [], account: () => undefined, changed: () => {} });
    vi.spyOn(launcher, 'namedAliases').mockReturnValue(['tiopatinhas']);
    const env = await start({ terminal: true, castLauncher: launcher, castNamed: new NamedAgentSettings(tmp.dir, connector) }, { cast }, false);
    return { ...env, dir: tmp.dir, activate: () => { active = true; }, close: async () => {
      await env.close();
      gateway.closeAllConnections();
      const closing = Promise.withResolvers<void>();
      gateway.close(() => closing.resolve());
      await closing.promise;
      env.cleanup();
      tmp.cleanup();
    } };
  }
  const token = '123456789:' + 'a'.repeat(35);
  const put = (base: string, resource: string, body: unknown) => fetch(`${base}/api/cast/pato/${resource}`, { method: 'PUT', headers: JSON_HEADERS, body: JSON.stringify(body) });

  it('lê arquivo ausente, grava persona e recusa tamanho excessivo e acesso sem confiança', async () => {
    const env = await setup();
    try {
      expect(await (await fetch(`${env.base}/api/cast/pato/persona`)).json()).toEqual({ text: '' });
      expect((await put(env.base, 'persona', { text: 'Sou o Tio Patinhas 🦆' })).status).toBe(200);
      expect(await (await fetch(`${env.base}/api/cast/pato/persona`)).json()).toEqual({ text: 'Sou o Tio Patinhas 🦆' });
      expect((await put(env.base, 'persona', { text: 'a'.repeat(PERSONA_MAX_CHARS + 1) })).status).toBe(413);
      expect((await put(env.base, 'persona', { text: '🦆'.repeat(PERSONA_MAX_CHARS) })).status).toBe(200);
      expect((await put(env.base, 'persona', { text: 3 })).status).toBe(400);
      const deniedBody = '{}';
      // node:http requires explicit body framing for GET and DELETE.
      const deniedHeaders = { Host: 'habblaud.lan', ...JSON_HEADERS, 'Content-Length': String(Buffer.byteLength(deniedBody)) };
      for (const resource of ['persona', 'telegram']) {
        for (const method of ['GET', 'PUT', ...(resource === 'telegram' ? ['DELETE'] : [])]) {
          expect((await raw(env.base, `/api/cast/pato/${resource}`, { method, headers: deniedHeaders, body: deniedBody })).status).toBe(403);
        }
      }
    } finally { await env.close(); }
  });
  it('valida pedidos, grava atomicamente com modos privados e nunca devolve token', async () => {
    const env = await setup();
    try {
      for (const body of [
        { token: 'bad', peers: ['123'] }, { token, peers: [] }, { token, peers: ['abc'] },
        { token, peers: ['123', '123'] }, { token, peers: Array.from({ length: 9 }, (_, i) => String(i)) },
        { token, peers: [123] }, { token, peers: ['1'.repeat(21)] }, { token, peers: ['123'], extra: true },
      ]) expect((await put(env.base, 'telegram', body)).status).toBe(400);
      expect((await put(env.base, 'telegram', { token, peers: ['646407890'] })).status).toBe(200);
      const directory = join(env.dir, 'telegram');
      const file = join(directory, 'tiopatinhas.json');
      if (process.platform !== 'win32') {
        expect(statSync(directory).mode & 0o777).toBe(0o700);
        expect(statSync(file).mode & 0o777).toBe(0o600);
      }
      expect(readdirSync(directory)).toEqual(['tiopatinhas.json']);
      expect(JSON.parse(readFileSync(file, 'utf8'))).toEqual({ token, peers: ['646407890'] });
      const response = await (await fetch(`${env.base}/api/cast/pato/telegram`)).text();
      expect(response).not.toContain(token);
      expect(JSON.parse(response)).toEqual({ linked: true, peers: ['646407890'], active: false });
      env.activate();
      expect(await (await fetch(`${env.base}/api/cast/pato/telegram`)).json()).toEqual({ linked: true, peers: ['646407890'], active: true });
      expect((await put(env.base, 'telegram', { token, peers: ['123'] })).status).toBe(200);
      expect(readdirSync(directory)).toEqual(['tiopatinhas.json']);
      expect((await fetch(`${env.base}/api/cast/pato/telegram`, { method: 'DELETE', headers: JSON_HEADERS })).status).toBe(200);
      expect(existsSync(file)).toBe(false);
      expect((await fetch(`${env.base}/api/cast/pato/telegram`, { method: 'DELETE', headers: JSON_HEADERS })).status).toBe(200);
      expect(await (await fetch(`${env.base}/api/cast/pato/telegram`)).json()).toEqual({ linked: false, peers: [], active: true });
    } finally { await env.close(); }
  });
  it('ignora pedidos inválidos e recusa symlinks de arquivo e diretório', async () => {
    const env = await setup();
    try {
      const directory = join(env.dir, 'telegram');
      mkdirSync(directory);
      const target = join(env.dir, 'target');
      writeFileSync(target, 'preservado');
      symlinkSync(target, join(directory, 'tiopatinhas.json'));
      expect((await put(env.base, 'telegram', { token, peers: ['123'] })).status).toBe(500);
      expect(readFileSync(target, 'utf8')).toBe('preservado');
      expect(await (await fetch(`${env.base}/api/cast/pato/telegram`)).json()).toEqual({ linked: false, peers: [], active: false });
      expect((await fetch(`${env.base}/api/cast/pato/telegram`, { method: 'DELETE', headers: JSON_HEADERS })).status).toBe(500);
      const other = tempDir();
      try {
        symlinkSync(directory, join(other.dir, 'telegram'));
        const settings = new NamedAgentSettings(other.dir, { request: async () => ({ channels: [] }) });
        await expect(settings.link('tiopatinhas', { token, peers: ['123'] })).rejects.toThrow();
      } finally { other.cleanup(); }
    } finally { await env.close(); }
  });
  it('recusa segundo vínculo e agentes fora do catálogo', async () => {
    const env = await setup();
    try {
      const body = { name: 'Outra', seed: 2, look: 'f', kind: 'main', agent: 'tiopatinhas' };
      const create = (value: unknown) => fetch(`${env.base}/api/cast`, { method: 'POST', headers: JSON_HEADERS, body: JSON.stringify(value) });
      expect((await create(body)).status).toBe(409);
      expect((await create({ ...body, agent: 'inexistente' })).status).toBe(400);
      expect((await fetch(`${env.base}/api/cast/ausente/persona`)).status).toBe(404);
    } finally { await env.close(); }
  });
});

describe('API HTTP', () => {
  let env: Awaited<ReturnType<typeof start>>;
  beforeEach(async () => {
    env = await start();
  });
  afterEach(async () => {
    await env.close();
    env.cleanup();
  });

  it('GET /api/snapshot', async () => {
    const res = await fetch(`${env.base}/api/snapshot`);
    expect(res.status).toBe(200);
    expect(res.headers.get('cache-control')).toBe('no-store');
    const snap = (await res.json()) as OfficeSnapshot;
    expect(snap.rev).toBeGreaterThan(0);
    expect(snap.agents.map((a) => a.id)).toEqual(['.claude:1']);
    expect(snap.accounts[0]).toMatchObject({ id: '.claude', sessions: 1 });
    expect(snap.meta.version).toBe('9.9.9');
  });

  it('GET /api/stream envia retry, snapshot e feed; depois as mudanças', async () => {
    const ctrl = new AbortController();
    const res = await fetch(`${env.base}/api/stream`, { signal: ctrl.signal });
    expect(res.headers.get('content-type')).toMatch(/^text\/event-stream/);
    const reader = res.body!.getReader();
    const dec = new TextDecoder();
    let text = '';
    const readUntil = async (re: RegExp) => {
      while (!re.test(text)) text += dec.decode((await reader.read()).value, { stream: true });
    };
    await readUntil(/event: feed\n/);
    expect(text).toMatch(/^retry: 2000\n\nevent: snapshot\ndata: \{/);
    env.office.addActivity('.claude:1', { id: 'act-x', at: Date.now(), kind: 'read', icon: '📖', text: 'Lendo a.ts' }, true);
    // Com gzip, snapshot e feed chegam em pedaços separados: espera o frame do feed, não só o id no snapshot.
    await readUntil(/event: feed\ndata: \[\{"id":"act-x"/);
    ctrl.abort();
  });

  it('POST /api/marks grava a marca e o stream a entrega a quem já está conectado e a quem conecta depois', async () => {
    const post = (body: unknown) => fetch(`${env.base}/api/marks`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
    const read = async (re: RegExp) => {
      const ctrl = new AbortController();
      const reader = (await fetch(`${env.base}/api/stream`, { signal: ctrl.signal })).body!.getReader();
      const dec = new TextDecoder();
      let text = '';
      const until = async (next: RegExp) => {
        while (!next.test(text)) text += dec.decode((await reader.read()).value, { stream: true });
      };
      await until(re);
      return { until, close: () => ctrl.abort() };
    };
    const first = await read(/event: marks\ndata: \[\]\n/);
    const session = { provider: 'omp', account: '.omp', sessionId: 's1' };
    // Dois aparelhos, um campo cada, sem ler o stream entre as duas escritas: uma marca não apaga a outra.
    expect((await Promise.all([post({ ...session, pinned: true }), post({ ...session, favorite: true })])).map((r) => r.status)).toEqual([200, 200]);
    await first.until(/event: marks\ndata: \[\{"provider":"omp","account":"\.omp","sessionId":"s1","pinned":true,"favorite":true\}\]/);
    first.close();
    expect((await post({ ...session, pinned: 'sim' })).status).toBe(422);
    expect((await post(session)).status).toBe(422);
    expect((await post({ ...session, pinned: false })).status).toBe(200);
    const second = await read(/event: marks\ndata: \[\{"provider":"omp","account":"\.omp","sessionId":"s1","pinned":false,"favorite":true\}\]/);
    expect((await post({ ...session, favorite: false })).status).toBe(200);
    await second.until(/event: marks\ndata: \[\]\n/);
    second.close();
  });

  it('SessionMarksStore: passando do teto, sai a marca mais antiga', () => {
    const store = new SessionMarksStore(null);
    for (let i = 0; i <= MARKS_MAX; i++) store.set({ provider: 'omp', account: 'a', sessionId: `s${i}`, pinned: true });
    const ids = store.list().map((m) => m.sessionId);
    expect(ids.length).toBe(MARKS_MAX);
    expect(ids[0]).toBe('s1');
  });

  it('GET /api/agents/:id e /api/health', async () => {
    const ok = await fetch(`${env.base}/api/agents/${encodeURIComponent('.claude:1')}`);
    expect(ok.status).toBe(200);
    expect(await ok.json()).toMatchObject({ agent: { id: '.claude:1' }, history: [] });
    expect((await fetch(`${env.base}/api/agents/nao-existe`)).status).toBe(404);
    const health = await (await fetch(`${env.base}/api/health`)).json();
    expect(health).toMatchObject({ ok: true, version: '9.9.9', demo: false, docker: false, terminal: false, accounts: [{ id: '.claude', usageStatus: 'disabled' }] });
  });

  it('GET /api/updates e POST /api/updates/check sem verificador: desligado', async () => {
    expect(await (await fetch(`${env.base}/api/updates`)).json()).toEqual({ version: '9.9.9', state: 'off', available: false });
    const check = await fetch(`${env.base}/api/updates/check`, { method: 'POST', headers: JSON_HEADERS, body: '{}' });
    expect(await check.json()).toMatchObject({ state: 'off' });
    expect((await fetch(`${env.base}/api/updates/check`)).status).toBe(405);
    expect(((await (await fetch(`${env.base}/api/health`)).json()) as { updates: unknown }).updates).toEqual({ state: 'off', available: false });
  });

  it('com verificador: GET devolve o status e o POST pede uma verificação manual', async () => {
    const status: UpdateStatus = { state: 'ok', repo: 'dono/nome', checkedAt: 1, latest: '10.0.0', url: 'https://github.com/dono/nome/releases/tag/v10.0.0', available: true };
    const calls: { manual?: boolean }[] = [];
    const other = await start({ updates: { status: () => status, check: async (o) => (calls.push(o), status) } });
    try {
      expect(await (await fetch(`${other.base}/api/updates`)).json()).toEqual({ version: '9.9.9', ...status });
      const res = await fetch(`${other.base}/api/updates/check`, { method: 'POST', headers: JSON_HEADERS, body: '{}' });
      expect(await res.json()).toMatchObject({ latest: '10.0.0', available: true });
      expect(calls).toEqual([{ manual: true }]);
      expect(((await (await fetch(`${other.base}/api/health`)).json()) as { updates: unknown }).updates).toEqual({ state: 'ok', latest: '10.0.0', available: true });
    } finally {
      await other.close();
      other.cleanup();
    }
  });

  it('terminal desligado: 403 JSON e meta.terminal false', async () => {
    const res = await fetch(`${env.base}/api/agents/${encodeURIComponent('.claude:1')}/terminal`);
    expect(res.status).toBe(403);
    expect(((await res.json()) as { error: string }).error).toMatch(/desligado/);
    expect((await snapshotOf(env.base)).meta.terminal).toBe(false);
  });

  it('elenco: acesso desligado sem o terminal (403)', async () => {
    const res = await fetch(`${env.base}/api/agents/${encodeURIComponent('.claude:1')}/cast`, {
      method: 'PUT',
      headers: JSON_HEADERS,
      body: JSON.stringify({ cast: 'ana' }),
    });
    expect(res.status).toBe(403);
    expect((await fetch(`${env.base}/api/cast`)).status).toBe(403);
    expect((await fetch(`${env.base}/api/agents/${encodeURIComponent('.claude:1')}/cast`, { method: 'DELETE', headers: JSON_HEADERS })).status).toBe(403);
  });

  it('POST /api/demo liga e desliga', async () => {
    const on = await fetch(`${env.base}/api/demo`, { method: 'POST', headers: JSON_HEADERS, body: JSON.stringify({ enabled: true }) });
    expect(await on.json()).toEqual({ ok: true, demo: true });
    expect((await snapshotOf(env.base)).meta.demo).toBe(true);
    expect((await fetch(`${env.base}/api/demo`, { method: 'POST', headers: JSON_HEADERS, body: '{"enabled":1}' })).status).toBe(400);
    expect((await fetch(`${env.base}/api/demo`, { method: 'POST', headers: JSON_HEADERS, body: '{' })).status).toBe(400);
    expect((await fetch(`${env.base}/api/demo`)).status).toBe(405);
  });

  it('DNS rebinding: Host de outro domínio é recusado em qualquer rota', async () => {
    const port = new URL(env.base).port;
    for (const path of ['/api/snapshot', '/api/stream', '/', '/bundle/main-abc12345.js']) {
      const r = await raw(env.base, path, { headers: { Host: `attacker.example:${port}` } });
      expect(r.status).toBe(403);
      expect(r.body).not.toContain('"agents"');
    }
    expect((await raw(env.base, '/api/health', { headers: { Host: `localhost:${port}` } })).status).toBe(200);
    expect((await raw(env.base, '/api/health', { headers: { Host: `[::1]:${port}` } })).status).toBe(200);
    expect((await raw(env.base, '/api/health', { headers: { Host: `192.168.0.10:${port}` } })).status).toBe(200);
    expect((await raw(env.base, '/api/health', { headers: { Host: `habblaud.lan:${port}` } })).status).toBe(200);
  });

  it('CSRF: POST exige JSON e origem local', async () => {
    const demoOn = JSON.stringify({ enabled: true });
    // Formulário/fetch "simples" de outro site: text/plain, sem preflight.
    const plain = await fetch(`${env.base}/api/demo`, { method: 'POST', headers: { 'Content-Type': 'text/plain' }, body: demoOn });
    expect(plain.status).toBe(415);
    const form = await raw(env.base, '/api/demo', { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: 'enabled=true' });
    expect(form.status).toBe(415);
    const cross = await raw(env.base, '/api/demo', { method: 'POST', headers: { ...JSON_HEADERS, Origin: 'http://attacker.example' }, body: demoOn });
    expect(cross.status).toBe(403);
    expect((await snapshotOf(env.base)).meta.demo).toBe(false);
    const port = new URL(env.base).port;
    const otherPort = await raw(env.base, '/api/demo', { method: 'POST', headers: { ...JSON_HEADERS, Host: `localhost:${port}`, Origin: 'http://localhost:1' }, body: demoOn });
    expect(otherPort.status).toBe(403);
    expect((await snapshotOf(env.base)).meta.demo).toBe(false);
    const same = await raw(env.base, '/api/demo', { method: 'POST', headers: { ...JSON_HEADERS, Host: `localhost:${port}`, Origin: `http://localhost:${port}` }, body: demoOn });
    expect(same.status).toBe(200);
  });

  it('respostas JSON com nosniff e CORP same-origin; sem CORS', async () => {
    const res = await fetch(`${env.base}/api/snapshot`, { headers: { Origin: 'http://attacker.example' } });
    expect(res.headers.get('x-content-type-options')).toBe('nosniff');
    expect(res.headers.get('cross-origin-resource-policy')).toBe('same-origin');
    expect(res.headers.get('access-control-allow-origin')).toBeNull();
  });

  it('rotas desconhecidas: 404 JSON (inclusive o antigo POST /api/usage, que não existe mais)', async () => {
    const res = await fetch(`${env.base}/api/nada`);
    expect(res.status).toBe(404);
    expect(await res.json()).toEqual({ error: 'rota desconhecida' });
    const usage = await fetch(`${env.base}/api/usage`, { method: 'POST', headers: JSON_HEADERS, body: '{"accounts":[]}' });
    expect(usage.status).toBe(404);
  });

  it('estáticos: SPA fallback, immutable só no /bundle (hash) e revalidação no resto', async () => {
    const page = await fetch(`${env.base}/sala/qualquer`);
    expect(page.status).toBe(200);
    expect(await page.text()).toContain('<title>Habblaud</title>');
    expect(page.headers.get('cache-control')).toBe(REVALIDATE);
    expect(page.headers.get('x-frame-options')).toBe('DENY');
    // A página (inclusive a rota de SPA) leva a CSP; o script externo e as imagens não precisam dela.
    expect(page.headers.get('content-security-policy')).toBe(PAGE_CSP);
    const csp = page.headers.get('content-security-policy')!;
    expect(csp).toMatch(/(^|; )script-src 'self'(;|$)/);
    expect(csp).not.toMatch(/script-src[^;]*unsafe-/);
    expect(csp).toContain("frame-ancestors 'none'");
    const bundle = await fetch(`${env.base}/bundle/main-abc12345.js`);
    expect(bundle.headers.get('cache-control')).toBe(IMMUTABLE);
    expect(bundle.headers.get('content-type')).toMatch(/javascript/);
    expect(bundle.headers.get('content-security-policy')).toBeNull();
    const pageEtag = page.headers.get('etag')!;
    const page304 = await fetch(`${env.base}/`, { headers: { 'If-None-Match': pageEtag } });
    expect(page304.status).toBe(304);
    expect(page304.headers.get('content-security-policy')).toBe(PAGE_CSP);
    // client/public: nome fixo, pode mudar a cada build.
    for (const path of ['/assets/brand/logo-mark.png', '/assets/manifest.json']) {
      const res = await fetch(`${env.base}${path}`);
      expect(res.status).toBe(200);
      expect(res.headers.get('cache-control')).toBe(REVALIDATE);
      const etag = res.headers.get('etag')!;
      expect(etag).toMatch(/^W\/"/);
      expect(res.headers.get('last-modified')).toBeTruthy();
      const again = await fetch(`${env.base}${path}`, { headers: { 'If-None-Match': etag } });
      expect(again.status).toBe(304);
      const since = await fetch(`${env.base}${path}`, { headers: { 'If-Modified-Since': res.headers.get('last-modified')! } });
      expect(since.status).toBe(304);
      const stale = await fetch(`${env.base}${path}`, { headers: { 'If-None-Match': 'W/"outro"' } });
      expect(stale.status).toBe(200);
    }
    expect((await fetch(`${env.base}/assets/nao-existe.js`)).status).toBe(404);
    expect((await fetch(`${env.base}/bundle/nao-existe.js`)).status).toBe(404);
    // Tentativa de sair da pasta cai no index.html, nunca em arquivos de fora.
    const escape = await fetch(`${env.base}/..%2F..%2Fetc%2Fpasswd`);
    expect(await escape.text()).toContain('<title>Habblaud</title>');
  });
});

describe('elenco (API)', () => {
  let env: Awaited<ReturnType<typeof start>>;
  beforeEach(async () => { env = await start({ terminal: true }); });
  afterEach(async () => { await env.close(); env.cleanup(); });
  const request = (path: string, method: string, body?: unknown) => fetch(`${env.base}${path}`, { method, headers: JSON_HEADERS, ...(body === undefined ? {} : { body: JSON.stringify(body) }) });
  const agentPath = (id = '.claude:1') => `/api/agents/${encodeURIComponent(id)}/cast`;
  const member = { name: 'Ana Backend', look: 'f', seed: 7, kind: 'main', parts: { skin: '#5a3623' } };

  it('cria, lista, veste, edita e apaga', async () => {
    expect((await request('/api/cast', 'POST', member)).status).toBe(201);
    expect((await (await request('/api/cast', 'GET')).json()).members).toMatchObject([{ id: 'ana-backend', name: member.name }]);
    expect((await request(agentPath(), 'PUT', { cast: 'ana-backend' })).status).toBe(200);
    expect(env.office.get('.claude:1')).toMatchObject({ cast: 'ana-backend', name: member.name });
    expect((await request('/api/cast/ana-backend', 'PUT', { name: 'Ana Nova' })).status).toBe(200);
    expect(env.office.get('.claude:1')?.name).toBe('Ana Nova');
    // `rooms`/`home` de clientes antigos são ignorados: o personagem continua vestido.
    expect((await request('/api/cast/ana-backend', 'PUT', { home: null, rooms: ['/p/web'] })).status).toBe(200);
    expect(env.office.get('.claude:1')?.cast).toBe('ana-backend');
    expect(env.office.cast.get('ana-backend')).not.toHaveProperty('rooms');
    expect((await request('/api/cast/ana-backend', 'DELETE')).status).toBe(200);
    expect(env.office.get('.claude:1')?.cast).toBeUndefined();
  });

  it('recusa ocupado e nomes duplicados; veste em qualquer sala', async () => {
    expect((await request('/api/cast', 'POST', member)).status).toBe(201);
    expect((await request('/api/cast', 'POST', member)).status).toBe(409);
    expect((await request(agentPath(), 'PUT', { cast: 'ana-backend' })).status).toBe(200);
    env.office.addMain({ id: '.claude:2', account: '.claude', sessionId: 's2', cwd: '/p/loja', role: 'Agente principal', startedAt: Date.now(), status: 'working' });
    expect((await request(agentPath('.claude:2'), 'PUT', { cast: 'ana-backend' })).status).toBe(409);
    env.office.moveMain('.claude:2', '/p/web');
    expect((await request(agentPath('.claude:2'), 'PUT', { cast: 'ana-backend' })).status).toBe(409);
    env.office.closeMain('.claude:1');
    expect((await request(agentPath('.claude:2'), 'PUT', { cast: 'ana-backend' })).status).toBe(200);
  });

  it('DELETE de agente inexistente retorna erro 404', async () => {
    const response = await request(agentPath('inexistente'), 'DELETE');
    expect(response.status).toBe(404);
    expect(await response.json()).toEqual({ error: 'agente não encontrado: só o agente principal de uma sessão aberta tem personagem editável' });
  });

  it('recusa host não local e remove a rota antiga', async () => {
    const port = new URL(env.base).port;
    const r = await raw(env.base, '/api/cast', { method: 'GET', headers: { Host: `habblaud.lan:${port}` } });
    expect(r.status).toBe(403);
    expect((await request(`/api/agents/${encodeURIComponent('.claude:1')}/character`, 'PUT', {})).status).toBe(405);
  });
});

describe('GET /api/mod/summary (mod do Claude Code)', () => {
  let env: Awaited<ReturnType<typeof start>>;
  const perms = new Map<string, PermissionRequestInfo>();
  const summary = async (query = ''): Promise<ModSummary> => (await (await fetch(`${env.base}/api/mod/summary${query}`)).json()) as ModSummary;

  beforeEach(async () => {
    perms.clear();
    env = await start({}, { permissions: () => perms });
    const now = Date.now();
    // .claude:1 (sessão s1, /p/loja, trabalhando) vem do start(); um subagente dela espera em segundo plano.
    env.office.addSub({ id: 's1:a1', parentId: '.claude:1', sessionId: 's1', role: 'Explore', background: true, startedAt: now });
    env.office.setStatus('s1:a1', 'waiting', 'aprovar uma permissão');
    // Outra sessão da mesma conta, esperando há mais tempo, e uma da outra conta com o mesmo id de sessão.
    env.office.addMain({ id: '.claude:2', account: '.claude', sessionId: 's2', cwd: '/p/app', role: 'Agente principal', startedAt: now, status: 'waiting', waitingFor: 'responder no terminal' });
    env.office.addMain({ id: '.claude-conta2:3', account: '.claude-conta2', sessionId: 's1', cwd: '/p/site', role: 'Agente principal', startedAt: now, status: 'idle' });
  });
  afterEach(async () => {
    await env.close();
    env.cleanup();
  });

  it('sem parâmetros: o escritório inteiro (presentes, trabalhando, quem espera do mais antigo ao mais novo)', async () => {
    const s = await summary();
    expect(s).toMatchObject({ version: '9.9.9', agents: 4, working: 1 });
    expect(s.waiting.map((w) => w.id).sort()).toEqual(['.claude:2', 's1:a1']);
    const app = s.waiting.find((w) => w.id === '.claude:2')!;
    expect(app).toEqual({ id: '.claude:2', name: app.name, room: 'app', account: '.claude', waitingFor: 'responder no terminal', since: app.since, answerable: false });
    expect(typeof app.since).toBe('number');
    expect(s.waiting.map((w) => w.since)).toEqual([...s.waiting.map((w) => w.since!)].sort((a, b) => a - b));
  });

  it('?account&session: tira a própria sessão (principal e subagentes); a mesma sessão em outra conta fica', async () => {
    const s = await summary('?account=.claude&session=s1');
    expect(s).toMatchObject({ agents: 2, working: 0 });
    expect(s.waiting.map((w) => w.id)).toEqual(['.claude:2']);
    // Só a sessão (sem conta) também basta; só a conta não exclui nada.
    expect((await summary('?session=s1')).agents).toBe(1);
    expect((await summary('?account=.claude')).agents).toBe(4);
  });

  it('answerable = há pedido de permissão para responder pelo escritório', async () => {
    perms.set('.claude:2', { id: 'p1', tool: 'Bash', title: 'Bash(npm test)', text: 'Rodando os testes', icon: '🧪', createdAt: Date.now(), expiresAt: Date.now() + 300_000 });
    env.office.markDirty();
    const s = await summary('?account=.claude&session=s1');
    expect(s.waiting).toMatchObject([{ id: '.claude:2', answerable: true, waitingFor: 'responder no terminal' }]);
  });

  it('agentes do demo ficam de fora (mesmo esperando); quem encerrou também', async () => {
    await fetch(`${env.base}/api/demo`, { method: 'POST', headers: JSON_HEADERS, body: JSON.stringify({ enabled: true }) });
    const snap = await snapshotOf(env.base);
    expect(snap.agents.some((a) => a.id.startsWith('demo:'))).toBe(true);
    env.office.closeMain('.claude-conta2:3');
    const s = await summary();
    expect(s.agents).toBe(3);
    expect(s.waiting.every((w) => !w.id.startsWith('demo:'))).toBe(true);
  });

  it('só GET/HEAD (405 com Allow)', async () => {
    const res = await fetch(`${env.base}/api/mod/summary`, { method: 'POST', headers: JSON_HEADERS, body: '{}' });
    expect(res.status).toBe(405);
    expect(res.headers.get('allow')).toBe('GET');
    expect((await fetch(`${env.base}/api/mod/summary`, { method: 'HEAD' })).status).toBe(200);
  });
});

describe('guarda de Host/Origin', () => {
  const allowed = parseAllowedHosts(' Meu-Mac.local:4747 , habblaud.lan ');

  it('hostnameOf e HABBLAUD_ALLOWED_HOSTS', () => {
    expect([...allowed]).toEqual(['meu-mac.local', 'habblaud.lan']);
    expect(hostnameOf('LocalHost:4747')).toBe('localhost');
    expect(hostnameOf('[::1]:4747')).toBe('::1');
    for (const host of ['localhost:1', 'localhost:65535', '[::1]:1', '[::1]:65535']) {
      expect(hostAllowed(host, allowed)).toBe(true);
    }
    for (const host of ['localhost:0', 'localhost:65536', '[::1]:0', '[::1]:65536']) {
      expect(hostAllowed(host, allowed)).toBe(false);
    }
    expect(hostnameOf('a b')).toBeUndefined();
    expect(hostnameOf('[::1]lixo')).toBeUndefined();
  });

  it('Host: IPs, localhost e liberados sim; domínios de fora não', () => {
    expect(hostAllowed(undefined, allowed)).toBe(true);
    for (const h of ['localhost:4747', 'app.localhost', '127.0.0.1:4747', '[::1]:1', '10.0.0.5:4747', 'meu-mac.local:4747']) expect(hostAllowed(h, allowed)).toBe(true);
    for (const h of ['attacker.example:4747', 'localhost.attacker.example', '127.0.0.1.nip.io', '', 'x y']) expect(hostAllowed(h, allowed)).toBe(false);
  });

  it('isLoopbackHost: só localhost, *.localhost, 127.x e ::1 (terminal)', () => {
    for (const h of ['localhost:4747', 'LOCALHOST', 'app.localhost:1', '127.0.0.1:4747', '127.8.9.10', '[::1]:4747']) expect(isLoopbackHost(h)).toBe(true);
    for (const h of [undefined, '', '10.0.0.5:4747', '192.168.0.10', '0.0.0.0:4747', 'habblaud.lan', 'meu-mac.local:4747', '[::]:4747', 'localhost.attacker.example', '127.0.0.1.nip.io', 'x y']) {
      expect(isLoopbackHost(h)).toBe(false);
    }
  });

  it('Origin: ausente, mesma origem ou HABBLAUD_ALLOWED_HOSTS; outra porta do localhost só no dev', () => {
    expect(originAllowed(undefined, 'localhost:4747', allowed)).toBe(true);
    expect(originAllowed('http://localhost:4747', 'localhost:4747', allowed)).toBe(true);
    expect(originAllowed('http://localhost:5173', '127.0.0.1:4747', allowed)).toBe(false); // outra porta local
    expect(originAllowed('http://localhost:5173', '127.0.0.1:4747', allowed, true)).toBe(true); // modo dev (Vite)
    expect(originAllowed('http://127.0.0.1:8080', '127.0.0.1:4747', allowed)).toBe(false);
    expect(originAllowed('http://habblaud.lan:9999', 'localhost:4747', allowed)).toBe(true); // nome liberado: porta ignorada
    expect(originAllowed('http://192.168.0.10:4747', '192.168.0.10:4747', allowed)).toBe(true);
    expect(originAllowed('http://attacker.example', 'localhost:4747', allowed)).toBe(false);
    expect(originAllowed('http://1.2.3.4', 'localhost:4747', allowed)).toBe(false);
    expect(originAllowed('null', 'localhost:4747', allowed)).toBe(false);
    expect(originAllowed('file://', 'localhost:4747', allowed)).toBe(false);
  });
});

describe('arquivos (/api/files)', () => {
  let env: Env & { cleanup: () => void };
  let files: { dir: string; cleanup: () => void };
  let proj: string;

  beforeEach(async () => {
    files = tempDir();
    proj = join(realpathSync(files.dir), 'proj');
    mkdirSync(join(proj, 'sub'), { recursive: true });
    writeFileSync(join(proj, 'a.txt'), 'olá arquivo');
    writeFileSync(join(proj, 'b.bin'), Buffer.from([0, 1, 2, 3]));
    writeFileSync(join(proj, 'pagina.html'), '<h1>oi</h1>');
    writeFileSync(join(proj, '.env'), 'SEGREDO=1');
    writeFileSync(join(proj, 'sub', 'c.png'), 'png');
    env = await start({ browse: { roots: () => [{ path: proj, label: 'proj' }] } });
  });
  afterEach(async () => {
    await env.close();
    env.cleanup();
    files.cleanup();
  });

  const q = (route: string, path: string, extra = '') => `${env.base}/api/files/${route}?path=${encodeURIComponent(path)}${extra}`;

  it('GET /api/files lista as raízes', async () => {
    const r = await fetch(`${env.base}/api/files`);
    expect(r.status).toBe(200);
    expect(((await r.json()) as { roots: { label: string }[] }).roots).toMatchObject([{ label: 'proj', path: proj }]);
  });

  it('sala vinculada não concede leitura da pasta de exibição', async () => {
    const display = join(realpathSync(files.dir), 'display');
    mkdirSync(display);
    writeFileSync(join(display, 'secret.txt'), 'segredo');
    const rooms = [{ id: 'bound', path: display, name: 'bound' }] as OfficeSnapshot['rooms'];
    const agents = [{ kind: 'main', provider: 'omp', roomId: 'bound', cwd: proj, projectBinding: { state: 'bound', root: display } }] as AgentInfo[];
    const other = await start({ browse: { roots: () => accessRooms(rooms, agents) } });
    try {
      expect((await fetch(`${other.base}/api/files/raw?path=${encodeURIComponent(join(proj, 'a.txt'))}`)).status).toBe(200);
      expect((await fetch(`${other.base}/api/files/raw?path=${encodeURIComponent(join(display, 'secret.txt'))}`)).status).toBe(404);
    } finally {
      await other.close();
      other.cleanup();
    }
  });

  it('GET /api/files/list lista a pasta sem ocultos', async () => {
    const r = await fetch(q('list', proj));
    expect(r.status).toBe(200);
    const body = (await r.json()) as { entries: { name: string; kind?: string }[] };
    expect(body.entries.map((e) => e.name)).toEqual(['sub', 'a.txt', 'b.bin', 'pagina.html']);
    expect(body.entries.find((e) => e.name === 'a.txt')!.kind).toBe('text');
    expect(body.entries.find((e) => e.name === 'b.bin')!.kind).toBeUndefined();
  });

  it('GET /api/files/raw serve texto inline', async () => {
    const r = await fetch(q('raw', join(proj, 'a.txt')));
    expect(r.status).toBe(200);
    expect(r.headers.get('content-type')).toBe('text/plain; charset=utf-8');
    expect(r.headers.get('content-disposition')).toMatch(/^inline/);
    expect(await r.text()).toBe('olá arquivo');
  });

  it('GET /api/files/raw de página vem em sandbox', async () => {
    const r = await fetch(q('raw', join(proj, 'pagina.html')));
    expect(r.status).toBe(200);
    expect(r.headers.get('content-security-policy')).toContain('sandbox');
  });

  it('tipo que não abre: 415 para ver, 200 attachment para baixar', async () => {
    expect((await fetch(q('raw', join(proj, 'b.bin')))).status).toBe(415);
    const r = await fetch(q('raw', join(proj, 'b.bin'), '&download=1'));
    expect(r.status).toBe(200);
    expect(r.headers.get('content-type')).toBe('application/octet-stream');
    expect(r.headers.get('content-disposition')).toMatch(/^attachment/);
    expect([...new Uint8Array(await r.arrayBuffer())]).toEqual([0, 1, 2, 3]);
  });

  it('oculto e pasta fora da raiz: 404', async () => {
    expect((await fetch(q('raw', join(proj, '.env'), '&download=1'))).status).toBe(404);
    expect((await fetch(q('list', realpathSync(files.dir)))).status).toBe(404);
  });

  it('arquivo grande: ver dá 413, baixar dá 200 com o tamanho inteiro', async () => {
    const big = join(proj, 'grande.txt');
    writeFileSync(big, '');
    truncateSync(big, DELIVERY_FILE_MAX_BYTES + 1);
    expect((await fetch(q('raw', big))).status).toBe(413);
    const u = new URL(q('raw', big, '&download=1'));
    const head = await new Promise<{ status: number; length: string | undefined }>((ok, fail) => {
      const req = http.get(u, (res) => {
        ok({ status: res.statusCode ?? 0, length: res.headers['content-length'] });
        res.destroy();
      });
      req.on('error', fail);
    });
    expect(head).toEqual({ status: 200, length: String(DELIVERY_FILE_MAX_BYTES + 1) });
  });

  it('POST /api/files/list: 405', async () => {
    const r = await fetch(q('list', proj), { method: 'POST', headers: JSON_HEADERS, body: '{}' });
    expect(r.status).toBe(405);
    expect(r.headers.get('allow')).toBe('GET');
  });

  it('Host que não é local: 403', async () => {
    const port = new URL(env.base).port;
    expect((await raw(env.base, '/api/files', { headers: { Host: `habblaud.lan:${port}` } })).status).toBe(403);
  });

  it('sem browse: 403 e access.files false', async () => {
    const off = await start();
    try {
      expect((await fetch(`${off.base}/api/files`)).status).toBe(403);
      expect(((await (await fetch(`${off.base}/api/access`)).json()) as { files: boolean }).files).toBe(false);
    } finally {
      await off.close();
      off.cleanup();
    }
  });
});

describe('entregas (/api/deliveries)', () => {
  const NAME = 'Relatório "final" (v1) é*.png';
  let env: Env & { cleanup: () => void };
  const calls: unknown[] = [];
  beforeEach(async () => {
    calls.length = 0;
    const deliveries = {
      list: async (scope?: unknown) => (calls.push(scope), []),
      attachment: (id: string) => (id === 'cap' ? { kind: 'capture', type: 'image/png', data: Buffer.from('png'), name: NAME } : undefined),
    } as unknown as DeliveryIndex;
    env = await start({ deliveries });
  });
  afterEach(async () => {
    await env.close();
    env.cleanup();
  });

  it('?account=&session= repassa a sessão; só um dos dois é 400; sem nada, o feed global', async () => {
    expect((await fetch(`${env.base}/api/deliveries?account=.claude&session=s1`)).status).toBe(200);
    expect((await fetch(`${env.base}/api/deliveries`)).status).toBe(200);
    expect(calls).toEqual([{ account: '.claude', sessionId: 's1' }, undefined]);
    for (const q of ['account=.claude', 'session=s1', 'account=&session=s1']) {
      const r = await fetch(`${env.base}/api/deliveries?${q}`);
      expect(r.status).toBe(400);
      expect(await r.json()).toEqual({ error: expect.any(String) });
    }
    expect(calls).toHaveLength(2);
  });

  it('arquivo: nome com espaço, acento, aspas e parênteses no Content-Disposition; download=1 vira attachment', async () => {
    const view = await fetch(`${env.base}/api/deliveries/file/cap`);
    expect(view.headers.get('content-disposition')).toBe(
      `inline; filename="Relatorio _final_ (v1) e*.png"; filename*=UTF-8''Relat%C3%B3rio%20%22final%22%20%28v1%29%20%C3%A9%2A.png`,
    );
    const dl = await fetch(`${env.base}/api/deliveries/file/cap?download=1`);
    expect(dl.headers.get('content-disposition')).toMatch(/^attachment; filename=/);
    expect(dl.headers.get('content-type')).toBe('application/octet-stream');
    expect(await dl.text()).toBe('png');
  });

  it('id desconhecido: 404; % malformado: 400', async () => {
    expect((await fetch(`${env.base}/api/deliveries/file/nao-existe`)).status).toBe(404);
    expect((await fetch(`${env.base}/api/deliveries/file/%E0%A4%A`)).status).toBe(400);
  });
});

describe('HTTP summary capability and POST contract', () => {
  const environments: (Env & { cleanup(): void })[] = [];
  const cleanups: (() => void)[] = [];
  afterEach(async () => {
    vi.unstubAllGlobals();
    for (const env of environments.splice(0)) { await env.close(); env.cleanup(); }
    for (const cleanup of cleanups.splice(0)) cleanup();
  });
  function summaries(missingToken = false) {
    const tmp = tempDir();
    cleanups.push(tmp.cleanup);
    const tokenFile = join(tmp.dir, 'token');
    if (!missingToken) writeFileSync(tokenFile, 'test-token');
    const forbidden = (): never => { throw new Error('HTTP consulted OMP'); };
    return new Summarizer({
      http: { url: 'http://127.0.0.1:4000', model: 'test-model', tokenFile, auth: 'x-api-key' },
      bin: forbidden, agentDir: forbidden, tiny: forbidden,
    });
  }
  async function environment(extra: Partial<ApiDeps>) {
    const env = await start(extra);
    environments.push(env);
    return env;
  }
  const post = (base: string, text: string) => raw(base, '/api/summaries', {
    method: 'POST', headers: JSON_HEADERS, body: JSON.stringify({ text }),
  });
  it('advertises only configured HTTP on authorized connections, without exposing configuration', async () => {
    const httpSummaries = summaries();
    const cases: { extra: Partial<ApiDeps>; expected: boolean }[] = [
      { extra: {}, expected: false },
      { extra: { summaries: new Summarizer({ bin: () => undefined, agentDir: () => undefined }) }, expected: false },
      { extra: { summaries: httpSummaries }, expected: true },
      { extra: { summaries: httpSummaries, remote: { is: () => true, allows: () => false } }, expected: false },
      { extra: { summaries: httpSummaries, remote: { is: () => true, allows: (feature) => feature === 'messages' } }, expected: true },
    ];
    const fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
    for (const { extra, expected } of cases) {
      const env = await environment(extra);
      const health = JSON.parse((await raw(env.base, '/api/health')).body);
      expect(health.summaryHttp).toBe(expected);
      expect(JSON.stringify(health)).not.toMatch(/test-token|test-model|tokenFile|4000/);
    }
    expect(fetchMock).not.toHaveBeenCalled();
  });
  it('returns 200 without OMP and rejects invalid input before upstream calls', async () => {
    const env = await environment({ summaries: summaries() });
    const fetchMock = vi.fn().mockImplementation(async () => new Response(JSON.stringify({ content: [{ type: 'text', text: 'Resumo' }] })));
    vi.stubGlobal('fetch', fetchMock);
    for (const text of ['', '   ', 'x'.repeat(SUMMARY_INPUT_MAX + 1)]) expect((await post(env.base, text)).status).toBe(422);
    expect(fetchMock).not.toHaveBeenCalled();
    const result = await post(env.base, 'agent response');
    expect(result.status).toBe(200);
    expect(JSON.parse(result.body)).toEqual({ summary: 'Resumo' });
    expect(fetchMock).toHaveBeenCalledOnce();
  });
  it('rejects unauthorized POST without calling upstream', async () => {
    const env = await environment({ summaries: summaries(), remote: { is: () => true, allows: () => false } });
    const fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
    expect((await post(env.base, 'agent response')).status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });
  it('preserves 502 for upstream 429 and retries the next identical request', async () => {
    const env = await environment({ summaries: summaries() });
    const fetchMock = vi.fn().mockImplementation(async () => new Response('sensitive upstream body', { status: 429 }));
    vi.stubGlobal('fetch', fetchMock);
    const first = await post(env.base, 'agent response');
    expect(first.status).toBe(502);
    expect(first.body).toContain('HTTP 429');
    expect(first.body).not.toContain('sensitive upstream body');
    expect((await post(env.base, 'agent response')).status).toBe(502);
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });
  it('returns 503 for missing token without upstream calls', async () => {
    const env = await environment({ summaries: summaries(true) });
    const fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
    expect((await post(env.base, 'agent response')).status).toBe(503);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
