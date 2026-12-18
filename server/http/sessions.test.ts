// Histórico do terminal (rotas /api/sessions/*): a trava (recurso desligado ou Host que não é local = 403),
// a validação de conta/id/caminho contra path traversal (400/404), métodos (405) e o SSE de uma sessão
// encerrada (init com a conversa do transcript, append do que for acrescentado), com o parser real. Como no
// servidor, as rotas passam pelo HistorySet (o do Claude Code e, num teste, o de outra ferramenta).
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import { copyFileSync, mkdirSync, statSync, utimesSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it, vi } from 'vitest';
import type { RecentSessionsResponse, TerminalEntry, TerminalInit } from '../../shared/types';
import { AccountsService } from '../accounts/service';
import { setQuiet } from '../log';
import { NameStore } from '../model/names';
import { Office } from '../model/office';
import { CodexHistory } from '../sources/codex/history';
import { openMainAgent, SessionHistory } from '../sources/history';
import { OmpHistory } from '../sources/omp/history';
import { HistorySet, type HistoryProvider } from '../sources/source';
import { encodeCwd } from '../sources/watcher';
import { R } from '../test/codex-fixtures';
import { appendLines, L, symlinkOrSkip, tempDir, writeLines } from '../test/fixtures';
import { createApiHandler } from './app';
import { isTestSession } from './sessions';
import { createRequestGuard } from './guard';
import { Hub } from './sse';
import { TerminalStreams } from './terminal';

setQuiet(true);

const SID = '00000000-0000-4000-8000-0000000000a1';
const OPEN_SID = '00000000-0000-4000-8000-0000000000b2';
const CWD = '/projetos/loja';

interface Served {
  base: string;
  port: string;
  root: string;
  dir: string;
  transcript: string;
  terminals: TerminalStreams;
  close: () => Promise<void>;
}

async function serve(opts: { terminal?: boolean; extra?: (root: string) => HistoryProvider } = {}): Promise<Served> {
  const tmp = tempDir();
  const terminal = opts.terminal ?? true;
  const dir = join(tmp.dir, '.claude');
  const now = Date.now();
  const transcript = join(dir, 'projects', encodeCwd(CWD), `${SID}.jsonl`);
  writeLines(transcript, [
    L.prompt('Arruma o carrinho', { at: now - 60_000 }),
    L.assistant([L.text('Pronto: o carrinho soma o frete.')], { at: now - 50_000, stop: 'end_turn' }),
    L.raw('ai-title', { aiTitle: 'Carrinho de compras' }),
  ]);
  writeLines(join(dir, 'projects', encodeCwd(CWD), `${OPEN_SID}.jsonl`), [L.prompt('Ainda aberta', { at: now - 10_000 })]);
  const accounts = new AccountsService({ dirs: [dir], home: tmp.dir, env: {}, onChange: () => {} });
  const office = new Office({
    names: new NameStore(null),
    version: 't',
    startedAt: now,
    accounts: (s) => accounts.list(s),
    sources: () => [],
    accountName: () => undefined,
    terminal,
  });
  office.addMain({ id: '.claude:7', account: '.claude', sessionId: OPEN_SID, cwd: CWD, role: 'Agente principal', startedAt: now, status: 'working' });
  const hub = new Hub(office, { throttleMs: 10 });
  const terminals = new TerminalStreams({ office, transcriptPathOf: () => undefined, sessionPollMs: 20 });
  const history = new HistorySet([new SessionHistory({ accounts: () => accounts.entries(), openAgentOf: (acc, sid) => openMainAgent(office.list(), acc, sid) })]);
  if (opts.extra) history.add(opts.extra(tmp.dir));
  const api = createApiHandler({ office, hub, accounts, sources: () => [], version: 't', inDocker: false, terminal, terminals, sessions: history });
  const guard = createRequestGuard({ allowedHosts: new Set(['habblaud.lan']) });
  const server = http.createServer((req, res) => {
    if (guard(req, res)) return;
    if (!api(req, res, new URL(req.url ?? '/', 'http://x'))) res.writeHead(404).end();
  });
  await new Promise<void>((ok) => server.listen(0, '127.0.0.1', ok));
  const port = String((server.address() as AddressInfo).port);
  return {
    base: `http://127.0.0.1:${port}`,
    port,
    root: tmp.dir,
    dir,
    transcript,
    terminals,
    close: () =>
      new Promise((ok) => {
        terminals.stop();
        hub.stop();
        server.closeAllConnections();
        server.close(() => {
          tmp.cleanup();
          ok();
        });
      }),
  };
}

interface Res {
  status: number;
  headers: http.IncomingHttpHeaders;
  body: string;
  events: Array<{ event: string; data: unknown }>;
  close: () => void;
}

/** Requisição crua (caminho sem normalização, Host trocável); interpreta o SSE, se for um. */
function request(base: string, path: string, opts: { method?: string; headers?: Record<string, string> } = {}): Promise<Res> {
  const u = new URL(base);
  return new Promise((ok, fail) => {
    const req = http.request({ host: u.hostname, port: u.port, path, method: opts.method ?? 'GET', headers: opts.headers }, (res) => {
      const out: Res = { status: res.statusCode ?? 0, headers: res.headers, body: '', events: [], close: () => req.destroy() };
      res.setEncoding('utf8');
      res.on('error', () => {});
      if (!String(res.headers['content-type']).startsWith('text/event-stream')) {
        res.on('data', (c: string) => (out.body += c));
        res.on('end', () => ok(out));
        return;
      }
      let buf = '';
      res.on('data', (c: string) => {
        buf += c;
        for (let i = buf.indexOf('\n\n'); i !== -1; i = buf.indexOf('\n\n')) {
          const block = buf.slice(0, i);
          buf = buf.slice(i + 2);
          const event = /^event: (.*)$/m.exec(block)?.[1];
          const data = /^data: (.*)$/m.exec(block)?.[1];
          if (event && data !== undefined) out.events.push({ event, data: JSON.parse(data) });
        }
      });
      ok(out);
    });
    req.on('error', fail);
    req.end();
  });
}

const terminalRoute = (account: string, sid: string) => `/api/sessions/${encodeURIComponent(account)}/${encodeURIComponent(sid)}/terminal`;
const summaryRoute = (account: string, sid: string) => `/api/sessions/${encodeURIComponent(account)}/${encodeURIComponent(sid)}/summary`;
const waitFor = (fn: () => void) => vi.waitFor(fn, { timeout: 3_000, interval: 10 });

describe('histórico de sessões: trava', () => {
  it('recurso desligado: 403 em todas as rotas', async () => {
    const env = await serve({ terminal: false });
    try {
      for (const path of ['/api/sessions/recent', terminalRoute('.claude', SID), summaryRoute('.claude', SID)]) {
        const r = await request(env.base, path);
        expect(r.status).toBe(403);
        expect(JSON.parse(r.body).error).toMatch(/desligado/);
      }
      expect(env.terminals.size).toBe(0);
    } finally {
      await env.close();
    }
  });

  it('Host que não é local (IP da rede ou nome de HABBLAUD_ALLOWED_HOSTS): 403; localhost abre', async () => {
    const env = await serve();
    try {
      for (const host of [`192.168.0.10:${env.port}`, `habblaud.lan:${env.port}`]) {
        for (const path of ['/api/sessions/recent', terminalRoute('.claude', SID), summaryRoute('.claude', SID)]) {
          const r = await request(env.base, path, { headers: { Host: host } });
          expect(r.status).toBe(403);
          expect(JSON.parse(r.body).error).toMatch(/próprio computador/);
        }
      }
      expect(env.terminals.size).toBe(0);
      const ok = await request(env.base, '/api/sessions/recent', { headers: { Host: `localhost:${env.port}` } });
      expect(ok.status).toBe(200);
    } finally {
      await env.close();
    }
  });
});

describe('histórico de sessões: listagem', () => {
  it('GET /api/sessions/recent: aberta (com o agente) e encerrada, da mais recente para a mais antiga', async () => {
    const env = await serve();
    try {
      const r = await request(env.base, '/api/sessions/recent');
      expect(r.status).toBe(200);
      expect(r.headers['cache-control']).toBe('no-store');
      const body = JSON.parse(r.body) as RecentSessionsResponse;
      expect(body).toMatchObject({ days: 7, limit: 150 });
      expect(body.sessions.map((s) => [s.sessionId, s.open, s.agentId])).toEqual([
        [OPEN_SID, true, '.claude:7'],
        [SID, false, undefined],
      ]);
      expect(body.sessions[1]).toMatchObject({ account: '.claude', title: 'Carrinho de compras', projectDir: encodeCwd(CWD) });
    } finally {
      await env.close();
    }
  });

  it('métodos: POST/PUT -> 405; HEAD vale só na listagem; subrota desconhecida -> 404', async () => {
    const env = await serve();
    try {
      const json = { 'Content-Type': 'application/json' };
      const post = await request(env.base, '/api/sessions/recent', { method: 'POST', headers: json });
      expect(post.status).toBe(405);
      expect(post.headers.allow).toBe('GET, HEAD');
      expect((await request(env.base, '/api/sessions/recent', { method: 'HEAD' })).status).toBe(200);
      const head = await request(env.base, terminalRoute('.claude', SID), { method: 'HEAD' });
      expect(head.status).toBe(405);
      expect(head.headers.allow).toBe('GET');
      expect((await request(env.base, terminalRoute('.claude', SID), { method: 'PUT', headers: json })).status).toBe(405);
      const summaryHead = await request(env.base, summaryRoute('.claude', SID), { method: 'HEAD' });
      expect(summaryHead.status).toBe(405);
      expect(summaryHead.headers.allow).toBe('GET');
      for (const path of ['/api/sessions/', '/api/sessions/x', `/api/sessions/.claude/${SID}`, `/api/sessions/.claude/${SID}/terminal/x`]) {
        expect((await request(env.base, path)).status).toBe(404);
      }
    } finally {
      await env.close();
    }
  });
});

describe('histórico de sessões: validação (path traversal)', () => {
  it('id que não é UUID: 400; conta desconhecida ou fora de projects/: 404; nunca abre o arquivo de fora', async ({ skip }) => {
    const env = await serve();
    try {
      writeFileSync(join(env.root, 'segredo.jsonl'), `${L.prompt('não pode sair')}\n`);
      const bad400 = [
        `/api/sessions/.claude/..%2F..%2Fsegredo/terminal`,
        `/api/sessions/.claude/${SID}%2F..%2F${SID}/terminal`,
        `/api/sessions/.claude/${SID}.jsonl/terminal`,
        `/api/sessions/.claude/%E0%A4%A/terminal`,
        `/api/sessions/%E0%A4%A/${SID}/terminal`,
      ];
      for (const path of bad400) {
        for (const route of [path, path.replace(/\/terminal$/, '/summary')]) {
          const r = await request(env.base, route);
          expect(r.status, route).toBe(400);
          expect(r.events).toEqual([]);
        }
      }
      const bad404 = [
        `/api/sessions/..%2F..%2F/${SID}/terminal`,
        `/api/sessions/.claude%2F..%2F.claude/${SID}/terminal`,
        `/api/sessions/${encodeURIComponent(env.dir)}/${SID}/terminal`,
        `/api/sessions/.claude-outra/${SID}/terminal`,
        terminalRoute('.claude', '00000000-0000-4000-8000-000000000999'),
        // Segmentos ".." (crus ou %2e%2e): a URL normalizada sai de /api/sessions/ (rota desconhecida).
        `/api/sessions/.claude/../../segredo/terminal`,
        `/api/sessions/.claude/%2e%2e/terminal`,
      ];
      for (const path of bad404) {
        for (const route of [path, path.replace(/\/terminal$/, '/summary')]) {
          const r = await request(env.base, route);
          expect(r.status, route).toBe(404);
          expect(r.events).toEqual([]);
        }
      }
      // Link dentro de projects/ apontando para fora: 404.
      const linked = '00000000-0000-4000-8000-0000000000c3';
      symlinkOrSkip(skip, join(env.root, 'segredo.jsonl'), join(env.dir, 'projects', encodeCwd(CWD), `${linked}.jsonl`));
      mkdirSync(join(env.dir, 'projects', 'vazio'), { recursive: true });
      for (const route of [terminalRoute, summaryRoute]) {
        const r = await request(env.base, route('.claude', linked));
        expect(r.status).toBe(404);
        expect(JSON.parse(r.body)).toEqual({ error: 'sessão não encontrada' });
      }
      expect(env.terminals.size).toBe(0);
    } finally {
      await env.close();
    }
  });
});

describe('histórico de sessões: outra ferramenta', () => {
  const XID = '019a0000-0000-7000-8000-0000000000d4';
  /** Provedor fictício da conta ".codex": uma sessão, lida com um parser próprio (cada linha vira "cx-<n>"). */
  const codexHistory = (root: string): HistoryProvider => {
    const path = join(root, 'rollout.jsonl');
    writeFileSync(path, 'a\nb\n');
    let n = 0;
    return {
      provider: 'codex',
      hasAccount: (a) => a === '.codex',
      list: async () => [{ account: '.codex', provider: 'codex', sessionId: XID, projectDir: '2026/10/09', lastAt: Date.now() + 60_000, size: 4, open: false, title: 'Relatório' }],
      resolve: (_account, sessionId) =>
        sessionId === XID
          ? { path, createParser: () => ({ push: (): TerminalEntry[] => [{ kind: 'user', id: `cx-${++n}`, at: 0, text: 'cx' }] }) }
          : { status: 404, error: 'sessão não encontrada' },
    };
  };

  it('listagem junta as ferramentas; o terminal da sessão usa o parser da ferramenta dela', async () => {
    const env = await serve({ extra: codexHistory });
    try {
      const body = JSON.parse((await request(env.base, '/api/sessions/recent')).body) as RecentSessionsResponse;
      expect(body.sessions.map((s) => [s.account, s.sessionId, s.provider])).toEqual([
        ['.codex', XID, 'codex'],
        ['.claude', OPEN_SID, undefined],
        ['.claude', SID, undefined],
      ]);
      const s = await request(env.base, terminalRoute('.codex', XID));
      expect(s.status).toBe(200);
      await waitFor(() => expect(s.events.filter((e) => e.event === 'init')).toHaveLength(1));
      const init = s.events[0].data as TerminalInit;
      expect(init.agentId).toBe(`session:.codex:${XID}`);
      expect(init.entries.map((e) => e.id)).toEqual(['cx-1', 'cx-2']);
      s.close();
      // A conta do Claude Code continua com o parser dele; a desconhecida, com os erros de sempre.
      const c = await request(env.base, terminalRoute('.claude', SID));
      await waitFor(() => expect(c.events.filter((e) => e.event === 'init')).toHaveLength(1));
      expect((c.events[0].data as TerminalInit).entries.map((e) => e.kind)).toEqual(['user', 'assistant']);
      c.close();
      expect((await request(env.base, terminalRoute('.codex', '00000000-0000-4000-8000-000000000999'))).status).toBe(404);
      expect(JSON.parse((await request(env.base, terminalRoute('.outra', SID))).body)).toEqual({ error: 'conta desconhecida' });
      expect((await request(env.base, terminalRoute('.outra', 'x'))).status).toBe(400);
    } finally {
      await env.close();
    }
  });
});

describe('histórico de sessões: sessões de teste', () => {
  const base = { account: '.claude', sessionId: SID, projectDir: '-p', lastAt: 0, size: 1 };
  it('fora: fechada sem instrução; com título aparece mesmo em pasta temporária; aberta fica sempre', () => {
    expect(isTestSession({ ...base, open: false, title: 'Arruma o carrinho', project: CWD })).toBe(false);
    expect(isTestSession({ ...base, open: false, project: CWD })).toBe(true);
    expect(isTestSession({ ...base, open: false, title: 'Filtrar vendas fiscais no fluxo', project: '/tmp' })).toBe(false);
    expect(isTestSession({ ...base, open: false, project: '/tmp' })).toBe(true);
    expect(isTestSession({ ...base, open: true, project: '/tmp/probe1' })).toBe(false);
  });
});

describe('histórico de sessões: SSE da sessão encerrada', () => {
  it('init com a conversa do transcript (parser real); depois append do que for acrescentado', async () => {
    const env = await serve();
    try {
      const s = await request(env.base, terminalRoute('.claude', SID));
      expect(s.status).toBe(200);
      expect(s.headers['content-type']).toMatch(/^text\/event-stream/);
      await waitFor(() => expect(s.events.filter((e) => e.event === 'init')).toHaveLength(1));
      const init = s.events[0].data as TerminalInit;
      expect(init.agentId).toBe(`session:.claude:${SID}`);
      expect(init.truncated).toBe(false);
      expect(init.entries.map((e) => [e.kind, 'text' in e ? e.text : undefined])).toEqual([
        ['user', 'Arruma o carrinho'],
        ['assistant', 'Pronto: o carrinho soma o frete.'],
      ]);
      expect(env.terminals.size).toBe(1);
      // Retomada com /resume: o transcript cresce e o stream acompanha.
      appendLines(env.transcript, [L.prompt('Mais uma coisa')]);
      await waitFor(() => {
        const appended = s.events.filter((e) => e.event === 'append').flatMap((e) => e.data as TerminalEntry[]);
        expect(appended.map((e) => e.kind === 'user' && e.text)).toEqual(['Mais uma coisa']);
      });
      s.close();
      await waitFor(() => expect(env.terminals.size).toBe(0));
    } finally {
      await env.close();
    }
  });
});

describe('histórico de sessões: resumo', () => {
  it('Claude: lê o transcript inteiro, incluindo tarefas no meio de um arquivo de mais de 16 MiB', async () => {
    const env = await serve();
    try {
      const at = Date.parse('2026-10-12T00:00:00Z');
      const padding = JSON.stringify({ type: 'ignored', padding: 'x'.repeat(64 * 1024) });
      writeLines(env.transcript, [
        L.prompt('Arruma o carrinho', { at }),
        ...Array<string>(128).fill(padding),
        L.assistant([
          L.tool('todo', 'TodoWrite', { todos: [{ content: 'Somar frete', status: 'completed' }] }),
          L.tool('agent', 'Agent', { description: 'Verificar cálculo' }),
        ], { at: at + 1_000, usage: { input_tokens: 10, cache_creation_input_tokens: 20, output_tokens: 5 } }),
        ...Array<string>(128).fill(padding),
        L.assistant([L.text('Pronto')], { at: at + 2_000, msgId: 'final', gitBranch: 'checkout', stop: 'end_turn',
          usage: { input_tokens: 3, cache_read_input_tokens: 20, cache_creation_input_tokens: 4, output_tokens: 6 } }),
        L.assistant([], { at: at + 2_000, msgId: 'final', gitBranch: 'checkout', usage: { input_tokens: 3, output_tokens: 1 } }),
        L.raw('custom-title', { customTitle: 'Carrinho de compras' }),
        L.raw('cost-state', { totalCostUSD: 0.125, totalLinesAdded: 12, totalLinesRemoved: 3 }),
      ]);
      const r = await request(env.base, summaryRoute('.claude', SID));
      expect(r.status).toBe(200);
      expect(r.headers['cache-control']).toBe('no-store');
      expect(JSON.parse(r.body)).toEqual({
        title: 'Carrinho de compras', project: '/projetos/demo', firstAt: at, lastAt: at + 2_000,
        size: statSync(env.transcript).size, model: 'claude-teste-1', gitBranch: 'checkout',
        stats: { toolCalls: 2, tokensIn: 57, tokensOut: 11, costUSD: 0.125, linesAdded: 12, linesRemoved: 3, subagents: 1 },
        context: { tokens: 27 }, tasks: [{ id: '1', title: 'Somar frete', status: 'completed' }],
      });
      expect(env.terminals.size).toBe(0);
    } finally {
      await env.close();
    }
  });

  it('omp: usa o cabeçalho, nível de raciocínio, custo e contexto da última resposta', async () => {
    const sid = '01a12d9e-b033-7000-a6b5-5c32fc303cf1';
    const env = await serve({ extra: (root) => {
      const dir = join(root, '.omp', 'agent');
      const folder = join(dir, 'sessions', '-proj');
      mkdirSync(folder, { recursive: true });
      copyFileSync(join(import.meta.dirname, '../sources/omp/fixtures/main-clean-exit.jsonl'), join(folder, `2026-10-12T00-58-56-948Z_${sid}.jsonl`));
      return new OmpHistory({ accounts: () => [{ id: '.omp', dir }], openAgentOf: () => undefined });
    } });
    try {
      const r = await request(env.base, summaryRoute('.omp', sid));
      expect(r.status).toBe(200);
      expect(JSON.parse(r.body)).toEqual({
        sessionId: sid, title: '…', project: 'D:\\proj', firstAt: Date.parse('2026-10-12T00:58:56.948Z'),
        lastAt: Date.parse('2026-10-12T01:07:43.898Z'), size: expect.any(Number),
        model: 'claude-sonnet-5-5', thinking: 'medium', context: { tokens: 21_138 },
        stats: { toolCalls: 2, tokensIn: 53_079, tokensOut: 1505, costUSD: 0.102804, subagents: 0 },
        tasks: [],
      });
    } finally {
      await env.close();
    }
  });

  it('Codex: distingue uso cumulativo de contexto e inclui a janela informada no rollout', async () => {
    const at = Date.parse('2026-10-12T00:00:00Z');
    const env = await serve({ extra: (root) => {
      const dir = join(root, '.codex');
      const turn = 'turn-1';
      const tokens = JSON.parse(R.tokens({ input: 42, cached: 10, output: 3, at: at + 4_000 }));
      tokens.payload.info.total_token_usage = { input_tokens: 100, output_tokens: 11 };
      writeLines(join(dir, 'archived_sessions', `rollout-2026-10-12T00-00-00-${SID}.jsonl`), [
        R.meta(SID, { at, branch: 'codex-summary' }),
        R.turnContext({ at: at + 500, model: 'gpt-teste' }),
        R.user(SID, turn, 'prompt-1', 'Arrume o checkout', at + 1_000),
        R.command(SID, turn, 'command-1', 'npm test', { at: at + 2_000 }),
        R.functionCall('plan', 'update_plan', { plan: [{ step: 'Testar', status: 'completed' }] }, at + 3_000),
        JSON.stringify(tokens),
        R.taskComplete(turn, at + 5_000),
      ]);
      return new CodexHistory({ accounts: () => [{ id: '.codex', dir }], openAgentOf: () => undefined });
    } });
    try {
      const r = await request(env.base, summaryRoute('.codex', SID));
      expect(r.status).toBe(200);
      expect(JSON.parse(r.body)).toMatchObject({
        title: 'Arrume o checkout', project: '/projetos/loja', firstAt: at, lastAt: at + 5_000,
        size: expect.any(Number), model: 'gpt-teste', thinking: 'medium', gitBranch: 'codex-summary',
        stats: { toolCalls: 1, tokensIn: 100, tokensOut: 11, subagents: 0 },
        context: { tokens: 42, window: 200_000 }, tasks: [{ title: 'Testar', status: 'completed' }],
      });
    } finally {
      await env.close();
    }
  });

  it('cache: reutiliza mesmo caminho, tamanho e mtime e invalida por mtime ou tamanho', async () => {
    const env = await serve();
    const path = summaryRoute('.claude', SID);
    const title = async () => JSON.parse((await request(env.base, path)).body).title;
    const stamp = Date.parse('2026-10-12T00:00:00Z') / 1000;
    try {
      writeLines(env.transcript, [L.raw('custom-title', { customTitle: 'Título A' })]);
      utimesSync(env.transcript, stamp, stamp);
      expect(await title()).toBe('Título A');
      writeLines(env.transcript, [L.raw('custom-title', { customTitle: 'Título B' })]);
      utimesSync(env.transcript, stamp, stamp);
      expect(await title()).toBe('Título A');
      utimesSync(env.transcript, stamp + 1, stamp + 1);
      expect(await title()).toBe('Título B');
      appendLines(env.transcript, [L.raw('custom-title', { customTitle: 'Título C' })]);
      utimesSync(env.transcript, stamp + 1, stamp + 1);
      expect(await title()).toBe('Título C');
    } finally {
      await env.close();
    }
  });
});
