// Mensagens pelo escritório pelas rotas de verdade (guard, app e server/messages/http.ts): a trava da config
// (terminal + HABBLAUD_MENSAGENS), a trava das rotas (recurso desligado / Host que não é local), os status (400, 404,
// 405, 409, 429), o fluxo completo página → caixa de entrada do plugin → confirmação → consulta, e o demo.
import http from 'node:http';
import { readFileSync } from 'node:fs';
import { join, sep } from 'node:path';
import type { AddressInfo } from 'node:net';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { InboxMessage, OfficeSnapshot, OutboxMessage } from '../../shared/types';
import { AccountsService } from '../accounts/service';
import { loadConfig, messagesOffReason } from '../config';
import { createApiHandler } from '../http/app';
import { createRequestGuard } from '../http/guard';
import { Hub } from '../http/sse';
import { setQuiet } from '../log';
import { NameStore } from '../model/names';
import { Office } from '../model/office';
import { request } from '../test/permission-server';
import { tempDir } from '../test/fixtures';
import { createMessageRoutes } from './http';
import { MessageRegistry, type MessageRegistryOptions } from './registry';
import { AttachmentStore, ATTACHMENT_MAX_BYTES, writeAttachments } from '../spawn/attachments';
import { attachmentStore } from '../test/attachment-fixture';
import { ZeroClawConnector } from '../sources/zeroclaw/connector';
import { ZeroClawMirror } from '../sources/zeroclaw/mirror';
import { ZeroClawSource } from '../sources/zeroclaw/source';
import { startTestGateway, type TestGateway } from '../sources/zeroclaw/test-gateway';
import { ZeroClawDelivery } from './zeroclaw';

setQuiet(true);

const MAIN = 'acc:1';
const SESSION = 'sess-1';
const ZC_SESSION = '7f2c9ee1-2bdd-49ea-b431-3d56fc046370';

interface MessageServer {
  base: string;
  office: Office;
  registry?: MessageRegistry;
  zeroclaw?: { gateway: TestGateway; connector: ZeroClawConnector; source: ZeroClawSource; agentId: string };
  close(): Promise<void>;
}

/** Office + Hub + rotas de verdade numa porta livre do 127.0.0.1, com um agente principal na sessão "sess-1". */
async function serveMessages(opts: { enabled?: boolean; demo?: boolean; zeroclaw?: boolean; registry?: Partial<MessageRegistryOptions> } = {}): Promise<MessageServer> {
  const tmp = tempDir();
  const enabled = opts.enabled ?? true;
  const late: { registry?: MessageRegistry } = {};
  const office = new Office({
    names: new NameStore(null),
    version: 't',
    startedAt: Date.now(),
    accounts: () => [],
    sources: () => [],
    accountName: () => undefined,
    terminal: true,
    messages: enabled ? () => late.registry?.reachable() ?? new Set() : undefined,
  });
  const hub = new Hub(office, { throttleMs: 10 });
  const accounts = new AccountsService({ dirs: [], home: tmp.dir, env: {}, onChange: () => {} });
  let zeroclaw: MessageServer['zeroclaw'];
  let delivery: ZeroClawDelivery | undefined;
  if (opts.zeroclaw) {
    const gateway = await startTestGateway();
    const mirror = new ZeroClawMirror({ dataDir: tmp.dir });
    let source: ZeroClawSource;
    const connector = new ZeroClawConnector({
      url: gateway.url,
      dataDir: tmp.dir,
      metadataOf: (id) => mirror.metadataOf(id),
      beforeOpen: (input) => source.prepare(input),
      timeoutMs: 300,
    });
    source = new ZeroClawSource({ accounts, office, connector, mirror });
    delivery = new ZeroClawDelivery({
      connector,
      onCancelSession: (id, reason) => late.registry?.cancelZeroClawSession(id, reason),
      onReplacementFailed: (id) => office.closeMain(id),
    });
    zeroclaw = { gateway, connector, source, agentId: `zeroclaw:${source.accountId}:${ZC_SESSION}` };
    await source.start();
  }
  const registry = enabled
    ? new MessageRegistry({
        office,
        demoAgent: (id) => office.demoAgent(id),
        demoDeliver: (id, text) => office.deliverDemoMessage(id, text),
        tickMs: 20,
        zeroclaw: delivery,
        ...opts.registry,
      })
    : undefined;
  late.registry = registry;
  registry?.start();
  const api = createApiHandler({
    office,
    hub,
    accounts,
    sources: () => [],
    version: 't',
    inDocker: false,
    terminal: true,
    ompLive: {
      applyEvent: () => false,
      skillsOf: () => [],
      commandsOf: id => office.get(id)?.provider === 'omp' ? [{ name: 'compact' }] : undefined,
    },
    commandcodeLive: {
      applyModEvent: () => ({ ok: true }),
      skillsOf: () => undefined,
      commandsOf: id => office.get(id)?.provider === 'commandcode' ? [{ name: 'effort' }] : undefined,
    },
    messages: registry ? createMessageRoutes(registry) : undefined,
  });
  const guard = createRequestGuard({ allowedHosts: new Set(['habblaud.lan']) });
  const server = http.createServer((req, res) => {
    if (guard(req, res)) return;
    if (!api(req, res, new URL(req.url ?? '/', 'http://x'))) res.writeHead(404).end();
  });
  await new Promise<void>((ok) => server.listen(0, '127.0.0.1', ok));
  const port = (server.address() as AddressInfo).port;
  office.addMain({ id: MAIN, account: 'acc', sessionId: SESSION, cwd: '/p/loja', role: 'Agente principal', startedAt: Date.now(), status: 'idle' });
  if (opts.demo) office.setDemo(true);
  if (zeroclaw) {
    await zeroclaw.connector.openSession({ sessionId: ZC_SESSION, agent: 'assistant', name: 'HTTP ZeroClaw', cwd: '/p/loja' });
    await zeroclaw.source.flush();
  }
  return {
    base: `http://127.0.0.1:${port}`,
    office,
    registry,
    zeroclaw,
    close: async () => {
      registry?.stop();
      delivery?.stop();
      zeroclaw?.source.stop();
      hub.stop();
      server.closeAllConnections();
      const closed = Promise.withResolvers<void>();
      server.close(() => closed.resolve());
      await closed.promise;
      await zeroclaw?.gateway.close();
      tmp.cleanup();
    },
  };
}

let srv: MessageServer | undefined;
afterEach(async () => {
  await srv?.close();
  srv = undefined;
});

const post = (s: MessageServer, path: string, body: unknown, headers?: Record<string, string>) => request(s.base, path, { method: 'POST', body, headers });
const snapshot = async (s: MessageServer) => (await request(s.base, '/api/snapshot')).json as OfficeSnapshot;
const sleep = (ms: number) => new Promise((ok) => setTimeout(ok, ms));

it('skills são indisponíveis com mensagens desligadas mesmo em loopback', async () => {
  srv = await serveMessages({ enabled: false });
  expect((await request(srv.base, '/api/skills')).status).toBe(403);
});
async function binary(s: MessageServer, data: Buffer, headers: Record<string, string> = {}, chunked = false) {
  const { promise, resolve, reject } = Promise.withResolvers<{ status: number; json: unknown }>();
  const req = http.request(`${s.base}/api/messages/attachments`, { method: 'POST', headers: {
    'content-type': 'application/octet-stream', 'x-habblaud-file-name': encodeURIComponent('../ação.txt'),
    'x-habblaud-file-type': 'text/plain', ...(chunked ? {} : { 'content-length': String(data.length) }), ...headers,
  } }, res => {
    let text = '';
    res.setEncoding('utf8');
    res.on('data', chunk => { text += chunk; });
    res.on('end', () => {
      let json: unknown;
      try { json = JSON.parse(text); } catch { json = text; }
      resolve({ status: res.statusCode!, json });
    });
  });
  req.on('error', reject);
  if (chunked) req.write(data);
  req.end(chunked ? undefined : data);
  return promise;
}

describe('proteção da sessão esperada', () => {
  it('responde código distinto para troca de sessão e preserva outros conflitos', async () => {
    srv = await serveMessages();
    const changed = await post(srv, '/api/messages', { agentId: MAIN, text: 'oi', expectedSessionId: 'outra' });
    expect(changed.status).toBe(409);
    expect(changed.json).toMatchObject({ code: 'session_changed' });
    const control = await post(srv, '/api/messages/control', { agentId: MAIN, stop: true, expectedSessionId: 'outra' });
    expect(control.status).toBe(409);
    expect(control.json).toMatchObject({ code: 'session_changed' });
    const unavailable = await post(srv, '/api/messages', { agentId: MAIN, text: 'oi' });
    expect(unavailable.status).toBe(409);
    expect(unavailable.json).not.toHaveProperty('code');
  });
});

describe('trava das mensagens (config)', () => {
  it('messagesOffReason: a trava do terminal e HABBLAUD_MENSAGENS (0/false/off/no desligam)', () => {
    expect(messagesOffReason({}, '127.0.0.1', false)).toBeUndefined();
    for (const v of ['1', 'true', 'sim', '']) expect(messagesOffReason({ HABBLAUD_MENSAGENS: v }, '127.0.0.1', false), v).toBeUndefined();
    for (const v of ['0', 'false', 'off', 'no']) expect(messagesOffReason({ HABBLAUD_MENSAGENS: v }, '127.0.0.1', false)).toBe(`HABBLAUD_MENSAGENS=${v}`);
    expect(messagesOffReason({}, '0.0.0.0', false)).toMatch(/^mesma trava do terminal: a porta está exposta/);
    expect(messagesOffReason({ HABBLAUD_TERMINAL: '0' }, '127.0.0.1', false)).toMatch(/HABBLAUD_TERMINAL=0/);
    // Ligar as mensagens não liga o que a trava do terminal desliga.
    expect(messagesOffReason({ HABBLAUD_MENSAGENS: '1' }, '0.0.0.0', false)).toBeDefined();
    expect(messagesOffReason({ HABBLAUD_MENSAGENS: '1', HABBLAUD_BIND: '127.0.0.1' }, '0.0.0.0', true)).toBeUndefined();
    expect(messagesOffReason({ HABBLAUD_MENSAGENS: '1' }, '0.0.0.0', true)).toMatch(/HABBLAUD_BIND/);
  });

  it('loadConfig preenche ServerConfig.messages', () => {
    const tmp = tempDir();
    try {
      const cfg = (env: NodeJS.ProcessEnv) => loadConfig({ HOME: tmp.dir, HABBLAUD_IN_DOCKER: '0', ...env }, []);
      expect(cfg({})).toMatchObject({ terminal: true, messages: true });
      expect(cfg({ HABBLAUD_MENSAGENS: '0' })).toMatchObject({ terminal: true, messages: false });
      expect(cfg({ HABBLAUD_TERMINAL: '0' })).toMatchObject({ terminal: false, messages: false });
      expect(cfg({ HABBLAUD_HOST: '0.0.0.0', HABBLAUD_MENSAGENS: '1' })).toMatchObject({ terminal: false, messages: false });
      expect(cfg({ HABBLAUD_IN_DOCKER: '1', HABBLAUD_HOST: '0.0.0.0', HABBLAUD_BIND: '127.0.0.1' })).toMatchObject({ terminal: true, messages: true });
    } finally {
      tmp.cleanup();
    }
  });
});

describe('trava das rotas', () => {
  const ROUTES: Array<[string, string]> = [
    ['POST', '/api/messages'],
    ['POST', '/api/messages/control'],
    ['POST', '/api/messages/completions'],
    ['POST', '/api/messages/attachments'],
    ['GET', '/api/messages/x'],
    ['POST', '/api/mod/inbox'],
    ['POST', '/api/mod/inbox/ack'],
  ];

  it('desligado: 403 em todas as rotas; health e snapshot dizem messages: false; /api/mod/summary continua no ar', async () => {
    srv = await serveMessages({ enabled: false });
    for (const [method, path] of ROUTES) {
      const r = await request(srv.base, path, { method, body: method === 'POST' ? {} : undefined, headers: path.endsWith('/attachments') ? { 'Content-Type': 'application/octet-stream' } : undefined });
      expect(r.status, `${method} ${path}`).toBe(403);
      expect(r.json).toMatchObject({ error: expect.stringMatching(/desligad/) });
    }
    expect((await request(srv.base, '/api/health')).json).toMatchObject({ messages: false });
    expect((await snapshot(srv)).meta.messages).toBe(false);
    const summary = await request(srv.base, '/api/mod/summary');
    expect(summary.status).toBe(200);
    expect(summary.json).toMatchObject({ version: 't', agents: 1 });
  });

  it('Host que não é local (proxy/túnel de HABBLAUD_ALLOWED_HOSTS ou IP da rede): 403', async () => {
    srv = await serveMessages();
    expect((await request(srv.base, '/api/health')).json).toMatchObject({ messages: true });
    expect((await snapshot(srv)).meta.messages).toBe(true);
    for (const host of ['habblaud.lan', '192.168.0.10:4747']) {
      for (const [method, path] of ROUTES) {
        const r = await request(srv.base, path, { method, body: method === 'POST' ? { session: SESSION } : undefined, headers: { Host: host, ...(path.endsWith('/attachments') ? { 'Content-Type': 'application/octet-stream' } : {}) } });
        expect(r.status, `${host} ${path}`).toBe(403);
        expect(r.json).toMatchObject({ error: expect.stringMatching(/próprio computador/) });
      }
    }
    expect((await post(srv, '/api/mod/inbox', { session: SESSION }, { Host: 'localhost:4747' })).status).toBe(200);
  });

  it('guard: POST sem JSON (415) ou de outra origem (403) é barrado antes da rota', async () => {
    srv = await serveMessages();
    expect((await post(srv, '/api/messages', 'agentId=x&text=oi', { 'Content-Type': 'application/x-www-form-urlencoded' })).status).toBe(415);
    expect((await post(srv, '/api/mod/inbox', { session: SESSION }, { Origin: 'https://evil.example' })).status).toBe(403);
    expect((await post(srv, '/api/messages', { agentId: MAIN, text: 'oi' }, { Origin: 'https://evil.example' })).status).toBe(403);
    expect((await post(srv, '/api/messages/attachments', {}, { Origin: 'https://evil.example' })).status).toBe(403);
  });
});

describe('sugestões efêmeras do omp', () => {
  const path = '/api/messages/completions';
  const session = '0199b0c0-1234-7abc-8def-0123456789ab';
  const agentId = `.omp:${session}`;
  const input = { agentId, expectedSessionId: session, slash: '/compact  ' };
  const item = { label: 'resumo', description: 'Manter resumo', text: '/compact  resumo ' };

  async function start() {
    srv = await serveMessages();
    srv.office.addMain({ id: agentId, provider: 'omp', account: '.omp', sessionId: session, cwd: '/p/loja', role: 'Agente principal', startedAt: 0, status: 'idle' });
    return srv;
  }

  async function take(s: MessageServer, slash: string) {
    return vi.waitFor(async () => {
      const { json } = await post(s, '/api/mod/inbox', { session, completions: true });
      expect(json).toEqual({ messages: [], completion: { id: expect.any(String), slash } });
      // Forma e tipo conferidos pelo toEqual acima.
      const poll = json as { completion: { id: string } };
      return poll.completion.id;
    });
  }

  it('exige sessão presente, catálogo, linha de argumentos e nenhuma ação adicional', async () => {
    const s = await start();
    expect((await request(s.base, path)).status).toBe(405);
    expect((await post(s, path, input)).status).toBe(409);
    await post(s, '/api/mod/inbox', { session });
    for (const slash of ['/compact', ' /compact ', '/compact \n', '/compact \u2028', '/compact ' + 'x'.repeat(20_000)]) {
      expect((await post(s, path, { ...input, slash })).status).toBe(400);
    }
    expect((await post(s, path, { ...input, stop: true })).status).toBe(400);
    expect((await post(s, path, { ...input, expectedSessionId: undefined })).status).toBe(400);
    expect((await post(s, path, { ...input, expectedSessionId: ZC_SESSION })).status).toBe(409);
    expect((await post(s, path, { ...input, slash: '/new ' })).status).toBe(409);
    expect(s.registry!.size).toBe(0);
  });

  it('entrega uma vez, só com opt-in na sessão certa; filtra o retorno sem entrar na fila', async () => {
    const s = await start();
    await post(s, '/api/mod/inbox', { session });
    const response = post(s, path, input);
    for (const poll of [{ session }, { session, completions: 1 }, { session: SESSION, completions: true }, { session, account: 'acc', completions: true }]) {
      expect((await post(s, '/api/mod/inbox', poll)).json).toEqual({ messages: [] });
    }
    const id = await take(s, input.slash);
    expect((await post(s, '/api/mod/inbox', { session, completions: true })).json).toEqual({ messages: [] });
    const ack = '/api/mod/inbox/ack';
    await post(s, ack, { session: SESSION, results: [], completion: { id, items: [] } });
    const items = [null, { ...item, label: 'x'.repeat(513) }, { ...item, description: '\n' },
      { ...item, text: '/compact x\u0000' }, { ...item, text: '/new ' }, { ...item, text: '/compact ' + 'x'.repeat(20_000) },
      { ...item, secret: true }];
    const hint = '<instruções>';
    expect((await post(s, ack, { session, results: [], completion: { id, items, hint } })).json).toEqual({ ok: true });
    expect(await response).toMatchObject({ status: 200, json: { sessionId: session, items: [item], hint } });
    expect((await response).json).toEqual({ sessionId: session, items: [item], hint });
    expect(s.registry!.size).toBe(0);
  });

  it('limita itens e bytes UTF-8 sem interferir na confirmação de mensagens', async () => {
    const s = await start();
    await post(s, '/api/mod/inbox', { session });
    const sent = await post(s, '/api/messages', { agentId, text: 'teste' });
    const message = sent.json as OutboxMessage;
    await post(s, '/api/mod/inbox', { session });
    const response = post(s, path, input);
    const id = await take(s, input.slash);
    const results = [{ id: message.id, ok: true }];
    const completion = { id, items: Array(101).fill(item), hint: 'x'.repeat(513) };
    await post(s, '/api/mod/inbox/ack', { session, results, completion });
    expect((await response).json).toEqual({ sessionId: session, items: Array(100).fill(item) });
    expect(s.registry!.get(message.id)?.status).toBe('delivered');
    const large = { ...item, text: input.slash + 'á'.repeat(10_000) };
    const next = post(s, path, input);
    const nextId = await take(s, input.slash);
    await post(s, '/api/mod/inbox/ack', { session, results: [], completion: { id: nextId, items: Array(10).fill(large) } });
    expect((await next).json).toEqual({ sessionId: session, items: Array(9).fill(large) });
  });

  it('descarta retorno antigo, aceita dica sem itens e invalida a sessão encerrada', async () => {
    const s = await start();
    await post(s, '/api/mod/inbox', { session });
    const old = post(s, path, input);
    const oldId = await take(s, input.slash);
    const current = post(s, path, { ...input, slash: item.text });
    expect((await old).json).toEqual({ sessionId: session, items: [] });
    const id = await take(s, item.text);
    const ack = '/api/mod/inbox/ack';
    await post(s, ack, { session, results: [], completion: { id: oldId, items: [item] } });
    await post(s, ack, { session, results: [], completion: { id, items: [], hint: '<tema>' } });
    expect((await current).json).toEqual({ sessionId: session, items: [], hint: '<tema>' });
    const closing = post(s, path, input);
    const lastId = await take(s, input.slash);
    s.office.closeMain(agentId);
    await post(s, ack, { session, results: [], completion: { id: lastId, items: [item] } });
    expect((await closing).status).toBe(409);
  });
});

describe('rotas', () => {
  it('valida deliverAs e transporta o modo OMP no status e na sessão correta', async () => {
    srv = await serveMessages();
    const omp = 'omp:1';
    const session = 'omp-session';
    srv.office.addMain({ id: omp, provider: 'omp', account: '.omp', sessionId: session, cwd: '/p', role: 'main', startedAt: 0, status: 'idle' });
    await post(srv, '/api/mod/inbox', { session });
    for (const deliverAs of [null, [], {}, '', 'invalid', 1, false]) {
      expect((await post(srv, '/api/messages', { agentId: omp, text: 'oi', deliverAs })).status).toBe(400);
    }
    expect((await post(srv, '/api/messages', { agentId: MAIN, text: 'oi', deliverAs: 'aside' })).status).toBe(400);
    const ids: string[] = [];
    for (const deliverAs of ['aside', 'followUp', 'steer', undefined]) {
      const response = await post(srv, '/api/messages', { agentId: omp, text: 'oi', ...(deliverAs ? { deliverAs } : {}) });
      expect(response.status).toBe(201);
      expect(response.json).toMatchObject({ deliverAs: deliverAs ?? 'followUp' });
      const id = (response.json as OutboxMessage).id;
      ids.push(id);
      expect((await request(srv.base, `/api/messages/${id}`)).json).toMatchObject({ deliverAs: deliverAs ?? 'followUp' });
    }
    expect((await post(srv, '/api/mod/inbox', { session: SESSION })).json).toEqual({ messages: [] });
    expect((await post(srv, '/api/mod/inbox', { session })).json).toEqual({
      messages: ids.map((id, i) => ({ id, text: 'oi', deliverAs: ['aside', 'followUp', 'steer', 'followUp'][i] })),
    });
  });

  it('400 (corpo inválido, vazio, longo demais), 404 (agente ou mensagem desconhecidos), 405, 409 e 429', async () => {
    srv = await serveMessages();
    for (const body of [{}, '{quebrado', { agentId: MAIN }, { agentId: MAIN, text: '   ' }, { agentId: MAIN, text: 'x'.repeat(20_001) }]) {
      const r = await post(srv, '/api/messages', body);
      expect(r.status, JSON.stringify(body).slice(0, 40)).toBe(400);
      expect(r.json).toMatchObject({ error: expect.any(String) });
    }
    expect((await post(srv, '/api/messages', { agentId: 'nao-existe', text: 'oi' })).status).toBe(404);
    expect((await request(srv.base, '/api/messages/nao-existe')).status).toBe(404);
    // Sessão sem o plugin conectado.
    const noPlugin = await post(srv, '/api/messages', { agentId: MAIN, text: 'oi' });
    expect(noPlugin.status).toBe(409);
    expect(noPlugin.json).toMatchObject({ error: expect.stringMatching(/habblaud-mensagens/) });
    expect((await request(srv.base, '/api/messages')).status).toBe(405);
    expect((await request(srv.base, '/api/mod/inbox')).status).toBe(405);
    expect((await request(srv.base, '/api/messages/x', { method: 'POST', body: {} })).status).toBe(405);
    expect((await request(srv.base, '/api/messages/x/y')).status).toBe(404);
    expect((await post(srv, '/api/mod/inbox', {})).status).toBe(400);
    expect((await post(srv, '/api/mod/inbox/ack', { session: SESSION })).status).toBe(400);

    // Com o plugin: 5 na fila, a 6ª recebe 429.
    expect((await post(srv, '/api/mod/inbox', { session: SESSION, account: 'acc' })).json).toEqual({ messages: [] });
    for (let i = 0; i < 5; i++) expect((await post(srv, '/api/messages', { agentId: MAIN, text: `m${i}` })).status).toBe(201);
    const full = await post(srv, '/api/messages', { agentId: MAIN, text: 'demais' });
    expect(full.status).toBe(429);
    expect(full.json).toMatchObject({ error: expect.stringMatching(/5 mensagens/) });
  });

  it('o comando anunciado em /api/skills chega ao OMP como controle e não como prompt', async () => {
    srv = await serveMessages();
    const session = '0199b0c0-1234-7abc-8def-0123456789ab';
    const agentId = `.omp:${session}`;
    srv.office.addMain({ id: agentId, provider: 'omp', account: '.omp', sessionId: session, cwd: '/p/loja', role: 'Agente principal', startedAt: 0, status: 'idle' });
    await post(srv, '/api/mod/inbox', { session });
    const catalog = await request(srv.base, `/api/skills?agent=${agentId}&expectedSessionId=${session}`);
    expect(catalog.json).toEqual({ sessionId: session, skills: [], commands: [{ name: 'compact' }] });
    const slash = '/compact manter prazos';
    const ok = await post(srv, '/api/messages/control', { agentId, expectedSessionId: session, slash });
    expect(ok.status).toBe(201);
    expect((await post(srv, '/api/mod/inbox', { session })).json).toEqual({
      messages: [{ id: (ok.json as OutboxMessage).id, text: '', control: { slash } }],
    });
  });

  it('Command Code: completar responde na hora e o slash sem valor é recusado', async () => {
    srv = await serveMessages();
    const session = '7e254e8f-d04e-2405-4252-ec5722147de3';
    const agentId = `commandcode:${session}`;
    srv.office.addMain({ id: agentId, provider: 'commandcode', account: '.commandcode', sessionId: session, cwd: '/p/loja', role: 'Agente principal', startedAt: 0, status: 'idle' });
    await post(srv, '/api/mod/inbox', { session });
    const body = { agentId, expectedSessionId: session };
    const completed = await post(srv, '/api/messages/completions', { ...body, slash: '/effort hi' });
    expect(completed).toMatchObject({ status: 200, json: { sessionId: session, items: [{ label: 'high', text: '/effort high' }, { label: 'xhigh', text: '/effort xhigh' }] } });
    expect((await post(srv, '/api/messages/control', { ...body, slash: '/effort' })).status).toBe(409);
  });

  it('control: 400 (thinking inválido), 404, 409 (Claude) e 201 (omp) com control na caixa de entrada', async () => {
    srv = await serveMessages();
    srv.office.addMain({ id: '.omp:o1', provider: 'omp', account: '.omp', sessionId: 'o1', cwd: '/p/loja', role: 'Agente principal', startedAt: 0, status: 'idle' });
    expect((await post(srv, '/api/messages/control', { agentId: '.omp:o1', thinking: 'altíssimo' })).status).toBe(400);
    expect((await post(srv, '/api/messages/control', { agentId: '.omp:o1' })).status).toBe(400);
    expect((await post(srv, '/api/messages/control', { agentId: 'nao-existe', thinking: 'low' })).status).toBe(404);
    expect((await post(srv, '/api/messages/control', { agentId: MAIN, thinking: 'low' })).status).toBe(409);
    expect((await request(srv.base, '/api/messages/control')).status).toBe(405);
    await post(srv, '/api/mod/inbox', { session: 'o1' });
    const ok = await post(srv, '/api/messages/control', { agentId: '.omp:o1', thinking: 'high' });
    expect(ok.status).toBe(201);
    const inbox = await post(srv, '/api/mod/inbox', { session: 'o1' });
    expect(inbox.json).toEqual({ messages: [{ id: (ok.json as OutboxMessage).id, text: '', control: { thinking: 'high' } }] });
  });

  it('caixa de entrada de sessão desconhecida: 200 com nenhuma mensagem (nunca 404)', async () => {
    srv = await serveMessages();
    const r = await post(srv, '/api/mod/inbox', { session: 'nao-existe', account: 'acc' });
    expect(r).toMatchObject({ status: 200, json: { messages: [] } });
    expect((await post(srv, '/api/mod/inbox/ack', { session: 'nao-existe', results: [{ id: 'x', ok: true }] })).json).toEqual({ ok: true });
  });

  it('fluxo: plugin conecta (canMessage) → página manda (201) → plugin busca → confirma → página consulta (delivered) e o feed mostra', async () => {
    srv = await serveMessages();
    expect((await snapshot(srv)).agents.find((a) => a.id === MAIN)?.canMessage).toBeUndefined();
    expect((await post(srv, '/api/mod/inbox', { session: SESSION, account: 'acc' })).json).toEqual({ messages: [] });
    await sleep(30);
    expect((await snapshot(srv)).agents.find((a) => a.id === MAIN)?.canMessage).toBe(true);

    const text = 'Agora roda os testes de novo\ne me diga o que falhou ';
    const created = await post(srv, '/api/messages', { agentId: MAIN, text });
    expect(created.status).toBe(201);
    const msg = created.json as OutboxMessage;
    expect(msg).toMatchObject({ agentId: MAIN, status: 'queued' });
    expect(created.text).not.toContain('testes');
    expect(((await request(srv.base, `/api/messages/${encodeURIComponent(msg.id)}`)).json as OutboxMessage).status).toBe('queued');

    const inbox = (await post(srv, '/api/mod/inbox', { session: SESSION, account: 'acc' })).json as { messages: InboxMessage[] };
    expect(inbox.messages).toEqual([{ id: msg.id, text }]);
    expect(((await request(srv.base, `/api/messages/${encodeURIComponent(msg.id)}`)).json as OutboxMessage).status).toBe('sent');

    expect((await post(srv, '/api/mod/inbox/ack', { session: SESSION, results: [{ id: msg.id, ok: true }] })).json).toEqual({ ok: true });
    const done = (await request(srv.base, `/api/messages/${encodeURIComponent(msg.id)}`)).json as OutboxMessage;
    expect(done).toMatchObject({ id: msg.id, status: 'delivered' });
    expect(done.updatedAt).toBeGreaterThanOrEqual(done.createdAt);
    const agent = (await snapshot(srv)).agents.find((a) => a.id === MAIN)!;
    expect(agent.recent.at(-1)).toMatchObject({ icon: '✉️', text: 'Mensagem pelo Habblaud', detail: 'Agora roda os testes de novo e me diga o que falhou' });
  });

  it('a sessão some (sem rodadas): canMessage volta a falso e a mensagem na fila falha no prazo', async () => {
    let now = 1_000_000;
    srv = await serveMessages({ registry: { now: () => now, presenceMs: 100, queuedTimeoutMs: 150 } });
    await post(srv, '/api/mod/inbox', { session: SESSION });
    const created = await post(srv, '/api/messages', { agentId: MAIN, text: 'oi' });
    expect(created.status).toBe(201);
    const msg = created.json as OutboxMessage;
    now += 250;
    srv.registry!.tick();
    expect((await snapshot(srv)).agents.find((a) => a.id === MAIN)?.canMessage).toBeUndefined();
    expect((await request(srv.base, `/api/messages/${encodeURIComponent(msg.id)}`)).json).toMatchObject({ status: 'failed', error: expect.stringMatching(/não buscou/) });
    expect((await post(srv, '/api/messages', { agentId: MAIN, text: 'oi' })).status).toBe(409);
  });

  it('demo: a mensagem a um agente fictício é entregue sem passar por sessão nenhuma', async () => {
    srv = await serveMessages({ demo: true, registry: { demoDeliveryMs: 50 } });
    const demo = (await snapshot(srv)).agents.find((a) => a.id.startsWith('demo:') && a.kind === 'main' && a.status !== 'offline')!;
    expect(demo.canMessage).toBe(true);
    const created = await post(srv, '/api/messages', { agentId: demo.id, text: 'oi, demo' });
    expect(created.status).toBe(201);
    const msg = created.json as OutboxMessage;
    expect((await post(srv, '/api/mod/inbox', { session: demo.sessionId })).json).toEqual({ messages: [] });
    await sleep(150);
    expect((await request(srv.base, `/api/messages/${encodeURIComponent(msg.id)}`)).json).toMatchObject({ status: 'delivered' });
    srv.office.tick();
    const after = (await snapshot(srv)).agents.find((a) => a.id === demo.id)!;
    expect(after.recent.some((a) => a.text === 'Mensagem pelo Habblaud' && a.detail === 'oi, demo')).toBe(true);
  });

  it('demo com o recurso desligado: os agentes fictícios também não recebem', async () => {
    srv = await serveMessages({ enabled: false, demo: true });
    expect((await snapshot(srv)).agents.filter((a) => a.canMessage)).toEqual([]);
  });
});
describe('mensagens ZeroClaw pelo HTTP', () => {
  it('201 queued e GET delivered sem texto, anexos ou segredos; buffer aceito não exige done nem ack', async () => {
    const secret = 'token-secreto-http-070';
    const path = `/p/loja/anexo-${secret}.txt`;
    srv = await serveMessages({ zeroclaw: true, registry: {
      attachments: attachmentStore(),
      writeAttachments: async () => ({ paths: [path] }),
    } });
    const { agentId, connector, gateway } = srv.zeroclaw!;
    const upload = await binary(srv, Buffer.from(`conteúdo-${secret}`));
    expect(upload.status).toBe(201);
    const uploaded = upload.json;
    if (!uploaded || typeof uploaded !== 'object' || !('id' in uploaded) || typeof uploaded.id !== 'string') {
      throw new Error('upload não retornou ID de anexo');
    }
    const attachment = uploaded.id;
    const text = `  pedido privado ${secret}\n`;
    const accepted = await post(srv, '/api/messages', {
      agentId, text, attachments: [attachment], expectedSessionId: ZC_SESSION,
    });
    expect(accepted.status).toBe(201);
    expect(accepted.json).toMatchObject({ agentId, status: 'queued' });
    const id = (accepted.json as OutboxMessage).id;
    await vi.waitFor(async () => {
      const status = await request(srv!.base, `/api/messages/${encodeURIComponent(id)}`);
      expect(status.status).toBe(200);
      expect(status.json).toMatchObject({ id, status: 'delivered' });
      expect(status.json).not.toHaveProperty('text');
      expect(status.json).not.toHaveProperty('attachments');
      for (const privateValue of [secret, path, attachment, gateway.url]) {
        expect(status.text).not.toContain(privateValue);
        expect(accepted.text).not.toContain(privateValue);
      }
      expect(gateway.connections[0].messages).toHaveLength(1);
    });
    expect(gateway.connections[0].messages[0]).toEqual({
      type: 'message',
      content: expect.stringContaining(path),
    });
    expect(gateway.connections[0].messages[0].content).toContain(text.trimEnd());
    expect(connector.session(ZC_SESSION)?.busy).toBe(true);
    expect(gateway.connections).toHaveLength(1);
    expect((await post(srv, '/api/mod/inbox', { session: ZC_SESSION })).json).toEqual({ messages: [] });
    expect((await snapshot(srv)).agents.find((agent) => agent.id === agentId)?.canMessage).toBe(true);
  });

  it('400 aside/corpo inválido e 404 agente/mensagem ausentes, sem enviar ao gateway', async () => {
    srv = await serveMessages({ zeroclaw: true });
    const { agentId, gateway } = srv.zeroclaw!;
    for (const body of [
      {}, '{quebrado', { agentId }, { agentId, text: ' ' },
      { agentId, text: 'x'.repeat(20_001) },
      { agentId, text: 'oi', deliverAs: 'aside' },
      { agentId, text: 'oi', deliverAs: 'inválido' },
    ]) expect((await post(srv, '/api/messages', body)).status).toBe(400);
    expect((await post(srv, '/api/messages/control', { agentId, thinking: 'inválido' })).status).toBe(400);
    expect((await post(srv, '/api/messages', { agentId: 'ausente', text: 'oi' })).status).toBe(404);
    expect((await post(srv, '/api/messages/control', { agentId: 'ausente', stop: true })).status).toBe(404);
    expect((await request(srv.base, '/api/messages/ausente')).status).toBe(404);
    expect(gateway.connections[0].messages).toEqual([]);
    expect(gateway.requests.some((r) => r.path.endsWith('/abort'))).toBe(false);
    expect(gateway.connections).toHaveLength(1);
  });

  it('409 para controles incompatíveis, sessão alterada e socket desconectado, sem plugin alternativo', async () => {
    srv = await serveMessages({ zeroclaw: true });
    const { agentId, gateway, connector } = srv.zeroclaw!;
    for (const control of [
      { model: 'outro' }, { thinking: 'low' }, { resume: ZC_SESSION },
      { command: 'shake' }, { command: 'advisorOn' }, { command: 'advisorOff' },
      { stop: true, command: 'new' }, { stop: true, thinking: 'low' },
    ]) {
      const response = await post(srv, '/api/messages/control', { agentId, ...control });
      expect(response.status, JSON.stringify(control)).toBe(409);
      expect(response.json).toMatchObject({ error: expect.any(String) });
    }
    for (const [route, body] of [
      ['/api/messages', { text: 'não enviar' }],
      ['/api/messages/control', { stop: true }],
      ['/api/messages/control', { command: 'new' }],
    ] as const) {
      const response = await post(srv, route, { agentId, ...body, expectedSessionId: 'sessão-antiga' });
      expect(response).toMatchObject({ status: 409, json: { code: 'session_changed' } });
    }
    expect(gateway.connections[0].messages).toEqual([]);
    expect(gateway.requests.some((r) => r.path.endsWith('/abort'))).toBe(false);
    expect(gateway.connections).toHaveLength(1);
    gateway.options.autoStart = false;
    gateway.connections[0].drop();
    await vi.waitFor(() => expect(connector.session(ZC_SESSION)?.connected).toBe(false));
    await post(srv, '/api/mod/inbox', { session: ZC_SESSION });
    for (const [route, body] of [
      ['/api/messages', { text: 'não enviar' }],
      ['/api/messages/control', { stop: true }],
      ['/api/messages/control', { command: 'new' }],
    ] as const) {
      const response = await post(srv, route, { agentId, ...body });
      expect(response.status).toBe(409);
      expect(response.json).toMatchObject({ error: expect.any(String) });
      expect(response.text).not.toContain('habblaud-mensagens');
    }
    expect(gateway.connections.every((socket) => socket.messages.length === 0)).toBe(true);
  });

  it('429 depois de cinco followUps queued enquanto o turno está busy', async () => {
    srv = await serveMessages({ zeroclaw: true });
    const { agentId, gateway } = srv.zeroclaw!;
    const initial = await post(srv, '/api/messages', { agentId, text: 'turno inicial' });
    expect(initial.status).toBe(201);
    await vi.waitFor(async () => {
      expect((await request(srv!.base, `/api/messages/${(initial.json as OutboxMessage).id}`)).json).toMatchObject({ status: 'delivered' });
      expect(gateway.connections[0].messages).toHaveLength(1);
    });
    for (let i = 0; i < 5; i++) {
      const queued = await post(srv, '/api/messages', { agentId, text: `followUp ${i}`, deliverAs: 'followUp' });
      expect(queued).toMatchObject({ status: 201, json: { status: 'queued' } });
      expect((await request(srv.base, `/api/messages/${(queued.json as OutboxMessage).id}`)).json).toMatchObject({ status: 'queued' });
    }
    expect((await post(srv, '/api/messages', { agentId, text: 'sexto followUp' })).status).toBe(429);
    expect(gateway.connections[0].messages).toEqual([{ type: 'message', content: 'turno inicial' }]);
  });

  it('mensagens desligadas mantêm 403 em texto, controles e consulta mesmo com socket disponível', async () => {
    srv = await serveMessages({ zeroclaw: true, enabled: false });
    const { agentId, connector, gateway } = srv.zeroclaw!;
    expect(connector.session(ZC_SESSION)?.connected).toBe(true);
    expect((await post(srv, '/api/messages', { agentId, text: 'não enviar' })).status).toBe(403);
    expect((await post(srv, '/api/messages/control', { agentId, stop: true })).status).toBe(403);
    expect((await post(srv, '/api/messages/control', { agentId, command: 'new' })).status).toBe(403);
    expect((await request(srv.base, '/api/messages/qualquer')).status).toBe(403);
    expect((await snapshot(srv)).meta.messages).toBe(false);
    expect((await snapshot(srv)).agents.find((agent) => agent.id === agentId)?.canMessage).toBeUndefined();
    expect(gateway.connections[0].messages).toEqual([]);
    expect(gateway.requests.some((r) => r.path.endsWith('/abort'))).toBe(false);
  });
});


describe('upload de anexos por HTTP real', () => {
  it('upload grande, somente anexo, polling/inbox e bytes gravados; destino não vem do cliente', async () => {
    const root = tempDir().dir;
    srv = await serveMessages({ registry: {
      attachments: new AttachmentStore({ dir: join(root, '.pending') }),
      writeAttachments: async (files) => ({ paths: await writeAttachments(root, 'http', files) }),
    } });
    const bytes = Buffer.alloc(300_000, 65);
    const upload = await binary(srv, bytes);
    expect(upload.status).toBe(201);
    expect((await request(srv.base, '/api/messages/attachments')).status).toBe(405);
    await post(srv, '/api/mod/inbox', { session: SESSION });
    const accepted = await post(srv, '/api/messages', { agentId: MAIN, text: '', attachments: [(upload.json as { id: string }).id] });
    expect(accepted.status).toBe(201);
    const id = (accepted.json as OutboxMessage).id;
    expect((await request(srv.base, `/api/messages/${id}`)).json).toMatchObject({ status: 'queued' });
    let inbox = (await post(srv, '/api/mod/inbox', { session: SESSION })).json as { messages: InboxMessage[] };
    for (let attempt = 0; !inbox.messages.length && attempt < 100; attempt++) {
      await sleep(10);
      inbox = (await post(srv, '/api/mod/inbox', { session: SESSION })).json as { messages: InboxMessage[] };
    }
    const path = inbox.messages[0].text.split('\n- ')[1];
    expect(path.startsWith(root + sep)).toBe(true);
    expect(path).toBe(join(root, path.slice(root.length + 1)));
    expect(readFileSync(path)).toEqual(bytes);
    await post(srv, '/api/mod/inbox/ack', { session: SESSION, results: [{ id, ok: true }] });
    expect((await request(srv.base, `/api/messages/${id}`)).json).toMatchObject({ status: 'delivered' });
    const retry = await post(srv, '/api/messages', { agentId: MAIN, text: '', attachments: [(upload.json as { id: string }).id] });
    expect(retry).toMatchObject({ status: 400, json: { attachmentsExpired: true } });
  });

  it('limite individual e corpo HTTP são conferidos no servidor', async () => {
    const store = attachmentStore();
    srv = await serveMessages({ registry: { attachments: store } });
    expect((await binary(srv, Buffer.alloc(ATTACHMENT_MAX_BYTES + 1))).status).toBe(413);
    expect((await binary(srv, Buffer.alloc(ATTACHMENT_MAX_BYTES + 1), {}, true)).status).toBe(413);
    expect((await binary(srv, Buffer.alloc(0))).status).toBe(400);
    expect((await post(srv, '/api/messages/attachments', { name: 'x', data: 'eA==' })).status).toBe(415);
    const invalidHeaders: Record<string, string>[] = [
      { 'content-type': 'text/plain' }, { 'content-type': 'application/x-www-form-urlencoded' },
      { Origin: 'http://evil.test' }, { Host: 'evil.test' }, { 'x-habblaud-file-name': '%zz' },
    ];
    for (const headers of invalidHeaders) expect((await binary(srv, Buffer.from('x'), headers)).status).toBe(headers.Origin || headers.Host ? 403 : headers['content-type'] ? 415 : 400);
    expect(store.usedBytes).toBe(0);
  });

  it('auxiliar indisponível falha sem entregar prompt parcial', async () => {
    srv = await serveMessages({ registry: {
      attachments: attachmentStore(),
      writeAttachments: async () => ({ error: 'auxiliar indisponível', status: 503 }),
    } });
    await post(srv, '/api/mod/inbox', { session: SESSION });
    const uploaded = await binary(srv, Buffer.from('ok'));
    const accepted = await post(srv, '/api/messages', { agentId: MAIN, text: 'não entregar', attachments: [(uploaded.json as { id: string }).id] });
    const id = (accepted.json as OutboxMessage).id;
    expect((await request(srv.base, `/api/messages/${id}`)).json).toMatchObject({ status: 'failed', error: 'auxiliar indisponível' });
    expect((await post(srv, '/api/mod/inbox', { session: SESSION })).json).toEqual({ messages: [] });
  });
});

describe('idempotência em /api/access e POST /api/messages', () => {
  it('anuncia idempotency: true, deduplica clientRequestId e rejeita valor inválido com 400', async () => {
    srv = await serveMessages();
    expect((await request(srv.base, '/api/access')).json).toMatchObject({ idempotency: true });
    await post(srv, '/api/mod/inbox', { session: SESSION });
    const bad = await post(srv, '/api/messages', { agentId: MAIN, text: 'oi', clientRequestId: 'invalido!' });
    expect(bad.status).toBe(400);
    const first = await post(srv, '/api/messages', { agentId: MAIN, text: 'oi', clientRequestId: 'http-req-1' });
    expect(first.status).toBe(201);
    const retry = await post(srv, '/api/messages', { agentId: MAIN, text: 'oi', clientRequestId: 'http-req-1' });
    expect(retry.status).toBe(201);
    expect(retry.json).toEqual(first.json);
    const inbox = (await post(srv, '/api/mod/inbox', { session: SESSION })).json as { messages: InboxMessage[] };
    expect(inbox.messages).toHaveLength(1);
    expect(inbox.messages[0]!.id).toBe((first.json as OutboxMessage).id);
  });
});
