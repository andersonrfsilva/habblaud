// Mod do Habblaud no Command Code (mod/habblaud-commandcode/habblaud.ts) com um `cmd` falso e um servidor HTTP de
// teste: eventos, entrega parado/ocupado, conversa trocada, Habblaud fora do ar, STOP depois da etapa atual e o modo de
// decisão das permissões.
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ASK_SKIPPED, create, SESSION_CHANGED, STOP_CONTEXT, toolInput, parseInbox, type CmdApi } from '../../mod/habblaud-commandcode/habblaud';
import { COMMANDCODE_CATALOG_URL } from '../../shared/commandcode-events';

const SID = '7e254e8f-d04e-2405-4252-ec5722147de3';
const OTHER = '246c50f0-243f-7f9c-bf63-435f12a9f063';

type Rec = Record<string, unknown>;
type Route = (path: string, body: Rec | undefined) => [number, unknown] | undefined;

let server: http.Server;
let port = 0;
let route: Route = () => undefined;
const calls: Array<[string, Rec | undefined]> = [];

/** Resposta do catálogo de preços do Command Code (nunca a rede de verdade); undefined = falha. */
let catalog: unknown;
const realFetch = globalThis.fetch.bind(globalThis);
const fakeFetch: typeof fetch = async (url, init) => {
  if (String(url) !== COMMANDCODE_CATALOG_URL) return realFetch(url, init);
  if (catalog === undefined) throw new Error('offline');
  return new Response(JSON.stringify(catalog));
};

beforeEach(async () => {
  calls.length = 0;
  catalog = { data: [{ id: 'Recursive/Flint-v1.0:free', zdr: false, pricing: { inputCost: 0, outputCost: 0 } }, { id: 'claude-sonnet-5-5', zdr: true, pricing: { inputCost: 3, outputCost: 15 } }] };
  route = () => undefined;
  server = http.createServer((req, res) => {
    let raw = '';
    req.on('data', (c) => (raw += c));
    req.on('end', () => {
      const body = raw ? (JSON.parse(raw) as Rec) : undefined;
      calls.push([`${req.method} ${req.url}`, body]);
      const [status, json] = route(`${req.method} ${req.url}`, body) ?? [200, { ok: true, messages: [] }];
      res.writeHead(status, { 'content-type': 'application/json' }).end(JSON.stringify(json));
    });
  });
  await new Promise<void>((ok) => server.listen(0, '127.0.0.1', ok));
  port = (server.address() as AddressInfo).port;
});

afterEach(async () => {
  server.closeAllConnections();
  await new Promise<void>((ok) => server.close(() => ok()));
});

function fake(env: Rec = {}, execFile: (file: string, args: string[]) => Promise<{ stdout: string }> = async () => ({ stdout: '' })) {
  const hooks: Rec = {};
  const handlers = new Map<string, Array<(p: Rec) => void>>();
  const later: Array<() => void> = [];
  const delays: number[] = [];
  const ticks: Array<() => void> = [];
  const clock = { now: 1 };
  const state = { idle: true, model: 'stealth/glyph-cluster:free', effort: 'low' };
  const sent: Array<[string, unknown]> = [];
  const compact = vi.fn(async () => {});
  const disposable = { dispose() {} };
  const cmd: CmdApi = {
    cwd: '/tmp/cc-teste',
    hooks: (h) => (Object.assign(hooks, h), disposable),
    on: (event, fn) => (handlers.set(event, [...(handlers.get(event) ?? []), fn]), disposable),
    sendUserMessage: (text, opts) => void sent.push([text, opts]),
    isIdle: () => state.idle,
    setModel: (m) => void (state.model = m),
    setEffort: (e) => void (state.effort = e),
    getModel: () => state.model,
    getEffort: () => state.effort,
    getContextUsage: () => ({ tokens: 1_000, contextWindow: 256_000, percent: 0 }),
    exec: vi.fn(async (_opts: { command: string; args?: string[] }) => ({ stdout: 'Available models  ·  3 models\n\nOpen Source\n\nrecursive/flint-v1.0:free    FREE\nstealth/glyph-cluster:free   free\n\nAnthropic\n\nclaude-sonnet-5-5                       best combo\n\nDocs:  https://commandcode.ai/docs\n\nDecision models (headless only)\ntypesafe/jev  typed questions in\n', stderr: '', code: 0 })),
    sessions: { compact },
    clock: { every: (_ms, fn) => (ticks.push(fn), disposable), after: (ms, fn) => (later.push(fn), delays.push(ms), disposable) },
  };
  create(cmd, { env: { HABBLAUD_PORT: String(port), ...env } as NodeJS.ProcessEnv, home: '/nao-existe', fetch: fakeFetch, now: () => clock.now, execFile });
  const fire = (event: string, p: Rec = {}) => handlers.get(event)?.forEach((fn) => fn(p));
  const hook = <T,>(name: string, ...args: unknown[]) => (hooks[name] as (...a: unknown[]) => T)(...args);
  /** Roda a próxima rodada agendada da caixa de entrada. */
  const round = async () => {
    const fn = later.shift();
    fn?.();
    await vi.waitFor(() => expect(later.length).toBeGreaterThan(0));
  };
  return { cmd, state, sent, compact, fire, hook, round, later, ticks, delays, clock };
}

const paths = () => calls.map(([p]) => p);
const events = () => calls.filter(([p]) => p === 'POST /api/commandcode/events').map(([, b]) => b!);

describe('mod do Command Code: funções puras', () => {
  it('corta a entrada das ferramentas e lê a caixa de entrada', () => {
    expect(toolInput({ command: 'x'.repeat(3_000), n: 2, deep: { a: 1 } })).toEqual({ command: `${'x'.repeat(1_999)}…`, n: 2, deep: '{"a":1}' });
    expect(parseInbox('{"messages":[{"id":"a","text":"oi","deliverAs":"steer"},{"text":"sem id"},{"id":"b","control":{"stop":true}}]}'))
      .toEqual([{ id: 'a', text: 'oi', deliverAs: 'steer' }, { id: 'b', text: '', control: { stop: true } }]);
    expect(parseInbox('lixo')).toBeUndefined();
  });
});

describe('mod do Command Code', () => {
  it('início manda session_start (depois com a lista de modelos), batimento com o estado e fim', async () => {
    const f = fake({ HABBLAUD_CAST: 'novo-1a2b3c4d' });
    f.hook('onSessionStart', { source: 'startup', sessionId: SID });
    await vi.waitFor(() => expect(events().filter((e) => e.models)).toHaveLength(1));
    expect(events()[0]).toMatchObject({ event: 'session_start', sessionId: SID, cwd: '/tmp/cc-teste', cast: 'novo-1a2b3c4d', model: 'stealth/glyph-cluster:free', effort: 'low', context: { tokens: 1_000, window: 256_000 } });
    expect(events().find((e) => e.models)?.models).toEqual(['recursive/flint-v1.0:free', 'stealth/glyph-cluster:free', 'claude-sonnet-5-5']);
    expect(events().find((e) => e.models)?.prices).toEqual({ 'recursive/flint-v1.0:free': { input: 0, output: 0 }, 'claude-sonnet-5-5': { input: 3, output: 15 } });
    expect(events().find((e) => e.models)?.nonZdrModels).toEqual(['recursive/flint-v1.0:free']);
    // Sem depender do PATH: o mesmo Node e o mesmo script do processo.
    expect(f.cmd.exec).toHaveBeenCalledWith({ command: process.execPath, args: [process.argv[1], '--list-models'] });
    f.fire('tool_queued', { toolCallId: 'c1', toolName: 'shell_command', input: { command: 'ls' } });
    f.fire('tool_running', { toolCallId: 'c1', toolName: 'shell_command' });
    f.fire('tool_completed', { toolCallId: 'c1', toolName: 'shell_command' });
    f.hook('onSessionStart', { source: 'reload', sessionId: SID });
    f.hook('onSessionEnd', { reason: 'reload' });
    f.hook('onSessionEnd', { reason: 'shutdown' });
    await vi.waitFor(() => expect(events().at(-1)?.event).toBe('session_end'));
    const kinds = events().map((e) => e.event);
    expect(kinds.filter((k) => k === 'session_start')).toHaveLength(2);
    expect(kinds.slice(2)).toEqual(['tool_running', 'tool_done', 'heartbeat', 'session_end']);
    expect(events().find((e) => e.event === 'tool_running')?.tool).toEqual({ id: 'c1', name: 'shell_command', input: { command: 'ls' } });
    expect(events().find((e) => e.event === 'heartbeat')).toMatchObject({ idle: true });
  });

  it('sem catálogo de preços manda só os modelos; evento perdido = o batimento reenvia o session_start com os preços', async () => {
    catalog = undefined;
    const f = fake();
    f.hook('onSessionStart', { source: 'startup', sessionId: SID });
    await vi.waitFor(() => expect(events().filter((e) => e.models)).toHaveLength(1));
    expect(events().find((e) => e.models)?.prices).toBeUndefined();
    expect(events().find((e) => e.models)?.nonZdrModels).toBeUndefined();

    calls.length = 0;
    catalog = { data: [{ id: 'claude-sonnet-5-5', zdr: false, pricing: { inputCost: 3, outputCost: 15 } }] };
    const g = fake();
    let down = true;
    route = (p) => (p === 'POST /api/commandcode/events' && down ? [503, {}] : undefined);
    g.hook('onSessionStart', { source: 'startup', sessionId: SID });
    await vi.waitFor(() => expect(events().filter((e) => e.models)).toHaveLength(1));
    down = false;
    g.ticks.at(-1)!();
    await vi.waitFor(() => expect(events().filter((e) => e.models)).toHaveLength(2));
    expect(events().at(-1)).toMatchObject({ event: 'session_start', nonZdrModels: ['claude-sonnet-5-5'], prices: { 'claude-sonnet-5-5': { input: 3, output: 15 } } });
  });

  it('entrega com o agente parado (inicia o turno) e ocupado (follow-up ou steer), e confirma', async () => {
    const f = fake();
    let inbox: unknown[] = [{ id: 'm1', text: 'oi', deliverAs: 'followUp' }, { id: 'm2', text: 'dois', deliverAs: 'steer' }];
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : undefined);
    f.hook('onSessionStart', { source: 'startup', sessionId: SID });
    await vi.waitFor(() => expect(paths()).toContain('POST /api/mod/inbox/ack'));
    expect(f.sent).toEqual([['oi', undefined], ['dois', { deliverAs: 'steer' }]]);
    expect(calls.find(([p]) => p === 'POST /api/mod/inbox/ack')?.[1]).toEqual({ session: SID, results: [{ id: 'm1', ok: true }, { id: 'm2', ok: true }] });
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    f.state.idle = false;
    inbox = [{ id: 'm3', text: 'tres', deliverAs: 'followUp' }];
    await f.round();
    expect(f.sent.at(-1)).toEqual(['tres', { deliverAs: 'follow-up' }]);
  });

  it('item de uma conversa que já trocou: falha sem entregar', async () => {
    const f = fake();
    route = (p) => {
      if (p !== 'POST /api/mod/inbox') return undefined;
      f.hook('onSessionStart', { source: 'startup', sessionId: OTHER });
      return [200, { messages: [{ id: 'm1', text: 'oi' }] }];
    };
    f.hook('onSessionStart', { source: 'startup', sessionId: SID });
    await vi.waitFor(() => expect(paths()).toContain('POST /api/mod/inbox/ack'));
    expect(f.sent).toEqual([]);
    expect(calls.find(([p]) => p === 'POST /api/mod/inbox/ack')?.[1]).toEqual({ session: SID, results: [{ id: 'm1', ok: false, error: SESSION_CHANGED }] });
  });

  it('Habblaud fora do ar: nada lança e a caixa espera 30 s', async () => {
    const f = fake();
    await new Promise<void>((ok) => server.close(() => ok()));
    f.hook('onSessionStart', { source: 'startup', sessionId: SID });
    f.fire('run_start', { sessionId: SID });
    f.fire('tool_running', { toolCallId: 'c1', toolName: 'read_file' });
    f.fire('run_end', {});
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    expect(await f.hook<Promise<unknown>>('onPermissionRequest', { toolName: 'shell_command', input: {}, isSafetyPrompt: false })).toBeUndefined();
    f.hook('onSessionEnd', { reason: 'shutdown' });
  });

  it('STOP: para depois da etapa atual e bloqueia as ferramentas seguintes até o run_end; parado, recusa', async () => {
    const f = fake();
    let inbox: unknown[] = [{ id: 's1', text: '', control: { stop: true } }];
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : undefined);
    f.hook('onSessionStart', { source: 'startup', sessionId: SID });
    await vi.waitFor(() => expect(paths()).toContain('POST /api/mod/inbox/ack'));
    expect(calls.find(([p]) => p === 'POST /api/mod/inbox/ack')?.[1]).toMatchObject({ results: [{ id: 's1', ok: false, error: 'o agente já está parado' }] });
    expect(f.hook('shouldStopAfterTurn')).toBe(false);

    f.state.idle = false;
    inbox = [{ id: 's2', text: '', control: { stop: true } }, { id: 'x', text: '', control: { command: 'new' } }];
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    await f.round();
    expect(calls.filter(([p]) => p === 'POST /api/mod/inbox/ack').at(-1)?.[1]).toMatchObject({ results: [{ id: 's2', ok: true }, { id: 'x', ok: false }] });
    expect(f.hook('shouldStopAfterTurn')).toBe(true);
    expect(f.hook('beforeToolCall', { toolName: 'shell_command' })).toEqual({ block: true, terminate: true, additionalContext: STOP_CONTEXT });
    f.fire('run_end', { result: { stopReason: 'stop_hook' } });
    await vi.waitFor(() => expect(calls.find(([, b]) => b?.event === 'run_end')?.[1]).toMatchObject({ stopReason: 'interrupted' }));
    expect(f.hook('shouldStopAfterTurn')).toBe(false);
    expect(f.hook('beforeToolCall', { toolName: 'shell_command' })).toBeUndefined();
  });

  it('modelo, raciocínio e compact pela caixa de entrada', async () => {
    const f = fake();
    let inbox: unknown[] = [{ id: 'a', text: '', control: { model: 'recursive/flint-v1.0:free', thinking: 'high' } }, { id: 'b', text: '', control: { command: 'compact' } }];
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : undefined);
    f.hook('onSessionStart', { source: 'startup', sessionId: SID });
    await vi.waitFor(() => expect(paths()).toContain('POST /api/mod/inbox/ack'));
    expect(f.state).toMatchObject({ model: 'recursive/flint-v1.0:free', effort: 'high' });
    expect(f.compact).toHaveBeenCalledOnce();
    expect(calls.find(([p]) => p === 'POST /api/mod/inbox/ack')?.[1]).toMatchObject({ results: [{ id: 'a', ok: true }, { id: 'b', ok: true }] });
  });

  describe('permissões (HABBLAUD_COMMANDCODE_PERMISSOES=1)', () => {
    const ask = (f: ReturnType<typeof fake>, isSafetyPrompt = false) => f.hook<Promise<unknown>>('onPermissionRequest', { toolName: 'shell_command', input: { command: 'rm -rf x' }, isSafetyPrompt });

    function decided(result: unknown) {
      route = (p) => {
        if (p === 'POST /api/permissions') return [201, { id: 'p-1', expiresAt: 0 }];
        if (p.startsWith('GET /api/permissions/p-1/wait')) return [200, result];
        return undefined;
      };
    }

    it('aprovada e recusada no Habblaud', async () => {
      const f = fake({ HABBLAUD_COMMANDCODE_PERMISSOES: '1' });
      f.hook('onSessionStart', { source: 'startup', sessionId: SID });
      decided({ status: 'decided', behavior: 'allow' });
      expect(await ask(f)).toBe('allow');
      expect(calls.find(([p]) => p === 'POST /api/permissions')?.[1]).toMatchObject({ provider: 'commandcode', session_id: SID, tool_name: 'shell_command', tool_input: { command: 'rm -rf x' }, timeout_ms: 120_000 });
      decided({ status: 'decided', behavior: 'deny', message: 'não' });
      expect(await ask(f)).toBe('deny');
      expect(paths()).not.toContain('POST /api/permissions/p-1/decision');
    });

    it('sem resposta: retira o pedido e devolve a decisão ao terminal', async () => {
      const f = fake({ HABBLAUD_COMMANDCODE_PERMISSOES: '1' });
      f.hook('onSessionStart', { source: 'startup', sessionId: SID });
      decided({ status: 'released', reason: 'expired' });
      expect(await ask(f)).toBeUndefined();
      expect(calls.find(([p]) => p === 'POST /api/permissions/p-1/decision')?.[1]).toEqual({ behavior: 'terminal' });
    });

    it('pedido de segurança e modo desligado: o terminal decide, sem registrar', async () => {
      const on = fake({ HABBLAUD_COMMANDCODE_PERMISSOES: '1' });
      on.hook('onSessionStart', { source: 'startup', sessionId: SID });
      decided({ status: 'decided', behavior: 'allow' });
      expect(await ask(on, true)).toBeUndefined();
      const off = fake();
      off.hook('onSessionStart', { source: 'startup', sessionId: SID });
      expect(await ask(off)).toBeUndefined();
      expect(paths()).not.toContain('POST /api/permissions');
      await vi.waitFor(() => expect(events().filter((e) => e.event === 'permission_requested')).toHaveLength(2));
    });
  });
});

describe('mod do Command Code: recuperação e controles', () => {
  const start = (f: ReturnType<typeof fake>) => f.hook('onSessionStart', { source: 'startup', sessionId: SID });
  const acks = () => calls.filter(([p]) => p === 'POST /api/mod/inbox/ack').flatMap(([, b]) => (b as { results: Rec[] }).results);

  it('`needsStart` manda o session_start completo de novo, com o estado e o processo', async () => {
    const f = fake({ TMUX_PANE: '%7' });
    let needs = false;
    route = (p, b) => (p === 'POST /api/commandcode/events' ? [200, { ok: true, ...(needs && b?.event === 'heartbeat' ? { needsStart: true } : {}) }] : undefined);
    start(f);
    await vi.waitFor(() => expect(events().filter((e) => e.models)).toHaveLength(1));
    expect(events()[0]).toMatchObject({ idle: true, pid: process.pid, pane: '%7' });
    needs = true;
    f.ticks.at(-1)!();
    await vi.waitFor(() => expect(events().filter((e) => e.models)).toHaveLength(2));
  });

  it('compactação não segura a caixa: confirma já, pede `hold`, adia o texto e recusa outra', async () => {
    const f = fake();
    const done = Promise.withResolvers<void>();
    f.compact.mockImplementation(() => done.promise);
    let inbox: unknown[] = [{ id: 'c', text: '', control: { command: 'compact' } }, { id: 't', text: 'depois' }];
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : undefined);
    start(f);
    await vi.waitFor(() => expect(acks()).toEqual([{ id: 'c', ok: true }]));
    inbox = [{ id: 'c2', text: '', control: { command: 'compact' } }];
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    f.clock.now += 60_000;
    await f.round();
    expect(calls.filter(([p]) => p === 'POST /api/mod/inbox').at(-1)?.[1]).toEqual({ session: SID, hold: true });
    expect(acks().at(-1)).toMatchObject({ id: 'c2', ok: false });
    expect(f.sent).toEqual([]);
    done.resolve();
    await vi.waitFor(() => expect(acks().at(-1)).toEqual({ id: 't', ok: true }));
    expect(f.sent).toEqual([['depois', undefined]]);
    await vi.waitFor(() => expect(events().filter((e) => e.event === 'compaction').map((e) => e.phase)).toEqual(['start', 'done']));
  });

  it('compact que rejeita vira `failed`; troca ignorada pelo CLI falha', async () => {
    const f = fake();
    f.compact.mockRejectedValue(new Error('sem\nespaço'));
    f.cmd.setModel = () => {};
    const inbox: unknown[] = [{ id: 'm', text: '', control: { model: 'outro', thinking: 'high' } }, { id: 'c', text: '', control: { command: 'compact' } }];
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : undefined);
    start(f);
    await vi.waitFor(() => expect(events().find((e) => e.phase === 'failed')).toMatchObject({ error: 'sem espaço' }));
    expect(acks()[0]).toMatchObject({ id: 'm', ok: false, error: 'o modelo continua stealth/glyph-cluster:free' });
    expect(f.state.effort).toBe('low');
  });

  it('run_end leva o motivo e o erro do run_error', async () => {
    const f = fake();
    start(f);
    f.fire('run_start', { sessionId: SID });
    f.fire('run_error', { error: new Error('estourou') });
    f.fire('run_end', { result: { stopReason: 'run_error' } });
    f.fire('run_end', { result: { stopReason: 'interrupted' } });
    await vi.waitFor(() => expect(events().filter((e) => e.event === 'run_end')).toHaveLength(2));
    const [failed, stopped] = events().filter((e) => e.event === 'run_end');
    expect(failed).toMatchObject({ stopReason: 'run_error', error: 'estourou' });
    expect(stopped).toMatchObject({ stopReason: 'interrupted' });
    expect(stopped).not.toHaveProperty('error');
  });

  it('falhas seguidas da caixa: 2, 5, 10, 30 s; 403 direto em 30; sucesso zera', async () => {
    const f = fake();
    let status = 500;
    route = (p) => (p === 'POST /api/mod/inbox' ? [status, { messages: [] }] : undefined);
    start(f);
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    for (let i = 0; i < 4; i++) await f.round();
    status = 200;
    await f.round();
    status = 403;
    await f.round();
    expect(f.delays).toEqual([2_000, 5_000, 10_000, 30_000, 30_000, 2_000, 30_000]);
  });
});

describe('mod do Command Code: perguntas, parciais, subagentes e paralelo', () => {
  const start = (f: ReturnType<typeof fake>, sessionId = SID) => f.hook('onSessionStart', { source: 'startup', sessionId });
  const acks = (session = SID) => calls.filter(([p, b]) => p === 'POST /api/mod/inbox/ack' && (b as Rec).session === session).flatMap(([, b]) => (b as { results: Rec[] }).results);
  const input = { questions: [{ question: 'Qual banco?', header: 'Banco', options: [{ label: 'SQLite' }, { label: 'Postgres' }] }, { question: 'Extras?', header: 'Extras', multiSelect: true, options: [{ label: 'a' }, { label: 'b' }] }] };
  const askIt = (f: ReturnType<typeof fake>) => f.hook<Promise<unknown>>('beforeToolCall', { toolCallId: 'q1', toolName: 'ask_user_question', input }, {});
  const permissions = (decision: () => Rec) => (p: string): [number, unknown] | undefined =>
    p === 'POST /api/permissions' ? [201, { id: 'p-9' }] : p.startsWith('GET /api/permissions/p-9/wait') ? [200, decision()] : undefined;

  it('pergunta respondida (múltipla e texto livre), recusada e sem servidor', async () => {
    const f = fake();
    let decision: Rec = { status: 'decided', behavior: 'answer', answers: [{ question: 0, options: [1] }, { question: 1, options: [0, 1], other: 'c' }] };
    route = permissions(() => decision);
    start(f);
    expect(await askIt(f)).toEqual({ result: [{ type: 'text', text: 'Respostas do usuário pelo Habblaud:\nQual banco?: Postgres\nExtras?: a, b, c' }] });
    expect(calls.find(([p]) => p === 'POST /api/permissions')?.[1]).toMatchObject({ provider: 'commandcode', tool_name: 'AskUserQuestion', tool_input: input, timeout_ms: 86_400_000 });
    f.fire('tool_completed', { toolCallId: 'q1', toolName: 'ask_user_question' });
    await vi.waitFor(() => expect(events().map((e) => e.event)).toEqual(expect.arrayContaining(['permission_requested', 'permission_resolved'])));
    decision = { status: 'decided', behavior: 'deny' };
    expect(await askIt(f)).toEqual({ result: [{ type: 'text', text: ASK_SKIPPED }] });
    decision = { status: 'released', reason: 'terminal' };
    expect(await askIt(f)).toBeUndefined();
    route = (p) => (p === 'POST /api/permissions' ? [200, { skip: 'no-viewers' }] : undefined);
    expect(await askIt(f)).toBeUndefined();
    await new Promise<void>((ok) => server.close(() => ok()));
    server.closeAllConnections();
    expect(await askIt(f)).toBeUndefined();
  });

  it('STOP encerra a espera da pergunta, retira o cartão e bloqueia', async () => {
    const f = fake();
    let inbox: unknown[] = [];
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : permissions(() => ({ status: 'pending' }))(p));
    start(f);
    f.state.idle = false;
    const pending = askIt(f);
    await vi.waitFor(() => expect(paths().some((p) => p.includes('/wait'))).toBe(true));
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    inbox = [{ id: 's', text: '', control: { stop: true } }];
    await f.round();
    expect(await pending).toMatchObject({ block: true, additionalContext: STOP_CONTEXT });
    expect(calls.find(([p]) => p === 'POST /api/permissions/p-9/decision')?.[1]).toEqual({ behavior: 'terminal' });
  });

  it('texto ao vivo: sonda, manda o acumulado só com leitor e zera na mensagem nova', async () => {
    const f = fake();
    let reader = false;
    route = (p) => (p === 'POST /api/commandcode/events' ? [200, { ok: true, live: reader }] : undefined);
    start(f);
    f.fire('text_delta', { delta: 'Ol' });
    await vi.waitFor(() => expect(events().filter((e) => e.event === 'live_probe')).toHaveLength(1));
    expect(events().some((e) => e.event === 'live_text')).toBe(false);
    f.fire('message_end');
    reader = true;
    f.fire('text_delta', { delta: 'Oi' });
    f.fire('text_delta', { delta: ' você' });
    await vi.waitFor(() => expect(events().find((e) => e.event === 'live_text')).toMatchObject({ text: 'Oi você' }));
    f.fire('run_end', {});
  });

  it('subagentes viram eventos com a ferramenta', async () => {
    const f = fake();
    start(f);
    f.fire('subagent_start', { toolCallId: 'a1', subagentType: 'explore' });
    f.fire('subagent_progress', { toolCallId: 'a1', toolName: 'shell_command', toolInput: 'ls' });
    f.fire('subagent_stop', { toolCallId: 'a1', tokensUsed: 3 });
    await vi.waitFor(() => expect(events().filter((e) => e.event === 'subagent')).toHaveLength(3));
    expect(events().filter((e) => e.event === 'subagent')).toMatchObject([
      { phase: 'start', id: 'a1', type: 'explore' }, { phase: 'tool', tool: { name: 'shell_command', input: { command: 'ls' } } }, { phase: 'stop', id: 'a1' }]);
  });

  it('paralelo: responde com o recorte da conversa, um por vez, cancela e recusa sem `model.complete`', async () => {
    const f = fake();
    let inbox: unknown[] = [];
    let cancel = false;
    const progress = () => calls.filter(([p]) => p === 'POST /api/omp/aside').map(([, b]) => b!);
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : p === 'POST /api/omp/aside' ? [200, { cancel }] : undefined);
    const item = (id: string) => ({ id, text: '', aside: { turnId: `t-${id}`, question: 'e agora?', history: [] } });
    start(f);
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    inbox = [item('x')];
    await f.round();
    expect(acks().at(-1)).toMatchObject({ id: 'x', ok: false });

    const complete = vi.fn(async (_o: Rec) => ({ isAnswered: true, text: 'resposta' }));
    f.cmd.model = { complete };
    // O `cmd` usa o retorno como estado do agente: undefined derruba o turno.
    const state = { messages: [{ role: 'user', content: 'oi' }, { role: 'assistant', content: [{ type: 'text', text: 'olá' }, { type: 'tool_use' }] }, { role: 'tool', content: 'segredo' }] };
    expect(f.hook('onTurnEnd', { state })).toBe(state);
    inbox = [item('a')];
    await f.round();
    await vi.waitFor(() => expect(progress().at(-1)).toMatchObject({ turnId: 't-a', state: 'complete', text: 'resposta' }));
    expect(complete.mock.calls[0]![0].prompt).toBe('Conversa:\n\nUsuário: oi\n\nAgente: olá\n\nPergunta: e agora?');

    complete.mockImplementation((o: Rec) => new Promise((ok) => (o.signal as AbortSignal).addEventListener('abort', () => ok({ isAnswered: false, text: '' }))));
    inbox = [item('b'), item('c')];
    await f.round();
    expect(acks().slice(-2)).toMatchObject([{ id: 'b', ok: true }, { id: 'c', ok: false }]);
    await vi.waitFor(() => expect(complete).toHaveBeenCalledTimes(2));
    cancel = true;
    f.ticks.at(-1)!();
    await vi.waitFor(() => expect(progress().at(-1)).toMatchObject({ turnId: 't-b', state: 'cancelled' }));
  });

  it('trocar de conversa na compactação falha o texto da antiga e a nova não herda a espera', async () => {
    for (const change of ['end', 'run'] as const) {
      calls.length = 0;
      const f = fake();
      const done = Promise.withResolvers<void>();
      f.compact.mockImplementation(() => done.promise);
      let inbox: unknown[] = [{ id: 'c', text: '', control: { command: 'compact' } }, { id: 't', text: 'para a antiga' }];
      route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : undefined);
      start(f);
      await vi.waitFor(() => expect(f.later.length).toBe(1));
      if (change === 'end') {
        f.hook('onSessionEnd', { reason: 'clear' });
        start(f, OTHER);
      } else f.fire('run_start', { sessionId: OTHER });
      await vi.waitFor(() => expect(acks()).toContainEqual({ id: 't', ok: false, error: SESSION_CHANGED }));
      inbox = [{ id: 'n', text: 'nova' }];
      await f.round();
      expect(calls.filter(([p]) => p === 'POST /api/mod/inbox').at(-1)?.[1]).toEqual({ session: OTHER });
      expect(f.sent.map(([text]) => text)).toEqual(['nova']);
      done.resolve();
      await new Promise((ok) => setTimeout(ok, 20));
      expect(f.sent.map(([text]) => text)).toEqual(['nova']);
    }
  });
});

describe('mod do Command Code: parada imediata', () => {
  const TMUX = { TMUX: '/tmp/tmux-1/default,1,0', TMUX_PANE: '%4' };
  const mine = `${process.pid} 0 0\n`;

  /** STOP(s) pela caixa de entrada com um `tmux` falso; devolve as teclas enviadas. */
  async function stop(opts: { env?: Rec; pane?: string; stops?: number; before?: (f: ReturnType<typeof fake>) => void; during?: (f: ReturnType<typeof fake>) => void } = {}) {
    calls.length = 0;
    const tmux: string[][] = [];
    let ready = false;
    const f: ReturnType<typeof fake> = fake(opts.env ?? TMUX, async (file, args) => {
      tmux.push([file, ...args]);
      if (args[0] !== 'display-message') return { stdout: '' };
      if (ready) opts.during?.(f);
      return { stdout: `${opts.pane ?? mine.trim()}\n` };
    });
    let inbox: unknown[] = [];
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : undefined);
    f.hook('onSessionStart', { source: 'startup', sessionId: SID });
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    f.state.idle = false;
    f.fire('run_start', { sessionId: SID });
    opts.before?.(f);
    ready = true;
    inbox = Array.from({ length: opts.stops ?? 1 }, (_, i) => ({ id: `s${i}`, text: '', control: { stop: true } }));
    await f.round();
    await new Promise((ok) => setTimeout(ok, 10));
    expect(f.hook('shouldStopAfterTurn')).toBe(true);
    return { f, keys: tmux.filter((a) => a[1] === 'send-keys') };
  }

  it('manda um só `Escape` ao próprio pane, e anuncia `stopNow`', async () => {
    const { keys } = await stop({ stops: 2 });
    expect(keys).toEqual([['tmux', 'send-keys', '-t', '%4', 'Escape']]);
    await vi.waitFor(() => expect(events().some((e) => e.stopNow === true)).toBe(true));
  });

  it('sem condição, nenhuma tecla: fica a parada depois da etapa', async () => {
    const cases: Parameters<typeof stop>[0][] = [
      { pane: '1 0 0' },
      { pane: `${process.pid} 1 0` },
      { pane: `${process.pid} 0 1` },
      { env: { TMUX_PANE: '%4' } },
      { env: { TMUX: 'x', TMUX_PANE: 'x' } },
      { before: (f) => void f.hook('onPermissionRequest', { toolName: 'shell_command', input: {} }) },
      { before: (f) => void f.hook('beforeToolCall', { toolCallId: 'q', toolName: 'ask_user_question', input: {} }) },
      { during: (f) => void (f.state.idle = true) },
      { during: (f) => f.fire('run_start', { sessionId: SID }) },
    ];
    for (const c of cases) expect((await stop(c)).keys).toEqual([]);
  });
});
