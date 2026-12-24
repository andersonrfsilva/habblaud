// Mod do Habblaud no Command Code (mod/habblaud-commandcode/habblaud.ts) com um `cmd` falso e um servidor HTTP de
// teste: eventos, entrega parado/ocupado, conversa trocada, Habblaud fora do ar, STOP depois da etapa atual e o modo de
// decisão das permissões.
import { mkdirSync, symlinkSync, writeFileSync } from 'node:fs';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { suggestBlock, suggestModels, suggestRequest, parseSuggestions, SUGGEST_CATALOG_MS, ASK_SKIPPED, create, PLAN_APPROVED, PLAN_DECLINED, PLAN_ENTERED, PLAN_REFUSED, SESSION_CHANGED, SKILL_HINT, STOP_CONTEXT, toolInput, parseInbox, type CmdApi } from '../../mod/habblaud-commandcode/habblaud';
import { COMMANDCODE_CATALOG_URL, parseCommandCodeEvent } from '../../shared/commandcode-events';
import { tempDir } from './fixtures';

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

const envOf = new WeakMap<CmdApi, Rec>();

function fake(env: Rec = {}, execFile: (file: string, args: string[]) => Promise<{ stdout: string }> = async () => ({ stdout: '' }), home = '/nao-existe') {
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
    session: { appendCustomEntry: vi.fn() },
    clock: { every: (_ms, fn) => (ticks.push(fn), disposable), after: (ms, fn) => (later.push(fn), delays.push(ms), disposable) },
  };
  const live = { HABBLAUD_PORT: String(port), ...env } as NodeJS.ProcessEnv;
  envOf.set(cmd, live as Rec);
  create(cmd, { env: live, home, fetch: fakeFetch, now: () => clock.now, execFile });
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
    expect(kinds.slice(2).filter((k) => k !== 'skills_catalog' && k !== 'suggest_models')).toEqual(['tool_running', 'tool_done', 'heartbeat', 'session_end']);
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
    expect(events().filter((e) => e.event === 'session_start').at(-1)).toMatchObject({ event: 'session_start', nonZdrModels: ['claude-sonnet-5-5'], prices: { 'claude-sonnet-5-5': { input: 3, output: 15 } } });
  });

  it('entrega com o agente parado (inicia o turno) e ocupado (follow-up ou steer), e confirma', async () => {
    const f = fake();
    let inbox: unknown[] = [{ id: 'm1', text: 'oi', deliverAs: 'followUp' }, { id: 'm2', text: 'dois', deliverAs: 'steer' }];
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : undefined);
    f.hook('onSessionStart', { source: 'startup', sessionId: SID });
    await vi.waitFor(() => expect(paths()).toContain('POST /api/mod/inbox/ack'));
    expect(f.sent).toMatchObject([['oi', undefined], ['dois', { deliverAs: 'steer' }]]);
    expect(calls.find(([p]) => p === 'POST /api/mod/inbox/ack')?.[1]).toEqual({ session: SID, results: [{ id: 'm1', ok: true }, { id: 'm2', ok: true }] });
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    f.state.idle = false;
    inbox = [{ id: 'm3', text: 'tres', deliverAs: 'followUp' }];
    await f.round();
    expect(f.sent.at(-1)).toMatchObject(['tres', { deliverAs: 'follow-up' }]);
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

    it('alerta de segurança: pergunta mesmo com o modo desligado; recusa, comenta ou devolve ao terminal, nunca aprova', async () => {
      const f = fake();
      f.hook('onSessionStart', { source: 'startup', sessionId: SID });
      const answer = (a: Rec) => decided({ status: 'decided', behavior: 'answer', answers: [{ question: 0, ...a }] });

      answer({ options: [0] });
      expect(await ask(f, true)).toBe('deny');
      expect(calls.find(([p]) => p === 'POST /api/permissions')?.[1]).toMatchObject({
        tool_name: 'AskUserQuestion',
        tool_input: { questions: [{ options: [{ label: 'Recusar' }, { label: 'Decidir no terminal' }] }] },
      });
      expect(f.sent).toEqual([]);

      answer({ other: 'use --dry-run' });
      expect(await ask(f, true)).toBe('deny');
      expect(f.sent).toEqual([['use --dry-run', { deliverAs: 'steer' }]]);

      answer({ options: [1] });
      expect(await ask(f, true)).toBeUndefined();
      decided({ status: 'decided', behavior: 'allow' });
      expect(await ask(f, true)).toBeUndefined();
      decided({ status: 'released', reason: 'terminal' });
      expect(await ask(f, true)).toBeUndefined();
      await vi.waitFor(() => expect(events().filter((e) => e.event === 'permission_requested').at(-1)).toMatchObject({ tool: { name: 'shell_command' } }));

      route = (p) => (p === 'POST /api/permissions' ? [200, { skip: 'no-viewers' }] : undefined);
      expect(await ask(f, true)).toBeUndefined();
    });

    it('alerta de segurança: Esc no terminal retira a pergunta sem deixar o agente esperando', async () => {
      const f = fake();
      f.hook('onSessionStart', { source: 'startup', sessionId: SID });
      decided({ status: 'pending' });
      const pending = ask(f, true);
      await vi.waitFor(() => expect(paths().some((p) => p.includes('/wait'))).toBe(true));
      f.fire('interrupted');
      f.fire('run_end', { result: { stopReason: 'interrupted' } });
      expect(await pending).toBeUndefined();
      expect(calls.find(([p]) => p === 'POST /api/permissions/p-1/decision')?.[1]).toEqual({ behavior: 'terminal' });
      await vi.waitFor(() => expect(events().some((e) => e.event === 'run_end')).toBe(true));
      expect(events().filter((e) => e.event === 'permission_requested')).toHaveLength(1);
    });

    it.each(['mesma sessão', 'outra sessão'])('alerta de segurança: Esc enquanto o comando é gravado na conversa não abre pergunta depois (%s)', async (next) => {
      const f = fake();
      f.hook('onSessionStart', { source: 'startup', sessionId: SID });
      f.fire('run_start', { sessionId: SID });
      const written = Promise.withResolvers<void>();
      const append = vi.mocked(f.cmd.session!.appendCustomEntry);
      append.mockReturnValueOnce(written.promise);
      decided({ status: 'decided', behavior: 'answer', answers: [{ question: 0, other: 'atrasada' }] });
      const old = ask(f, true);
      await vi.waitFor(() => expect(append).toHaveBeenCalledTimes(1));
      f.fire('interrupted');
      f.fire('run_end', { result: { stopReason: 'interrupted' } });
      f.fire('run_start', { sessionId: next === 'mesma sessão' ? SID : '11111111-2222-4333-8444-555555555555' });
      // O turno novo tem o próprio pedido aberto: `asking` sozinho não distingue os dois.
      void f.hook('onPermissionRequest', { toolName: 'write_file', input: {}, isSafetyPrompt: false });
      written.resolve();
      expect(await old).toBeUndefined();
      await vi.waitFor(() => expect(events().filter((e) => e.event === 'permission_requested').map((e) => (e.tool as Rec).name)).toEqual(['ask_user_question', 'write_file']));
      expect(paths()).not.toContain('POST /api/permissions');
      expect(f.sent).toEqual([]);
    });

    describe('aprovar o alerta pelo Habblaud', () => {
      const MENU = '⚠ Destructive command\n\n❯ 1. Yes\n  2. No, or tell Command Code what to do instead…\n\n↑/↓ navigate · enter select\n\n';
      const approving = (screen: () => string) => {
        const keys: string[] = [];
        const tmux: string[] = [];
        const f = fake({ TMUX: '/tmp/tmux,1,0', TMUX_PANE: '%7' }, async (_file, args) => {
          tmux.push(args[0]!);
          if (args[0] === 'send-keys') keys.push(args.at(-1)!);
          return { stdout: args[0] === 'capture-pane' ? screen() : `${process.pid} 0 0\n` };
        });
        f.hook('onSessionStart', { source: 'startup', sessionId: SID });
        decided({ status: 'decided', behavior: 'answer', answers: [{ question: 0, options: [0] }] });
        /** Espera o mod olhar a tela mais `n` vezes. */
        const looks = async (n: number) => {
          const seen = tmux.filter((t) => t === 'capture-pane').length;
          await vi.waitFor(() => expect(tmux.filter((t) => t === 'capture-pane').length).toBeGreaterThanOrEqual(seen + n), { timeout: 3_000 });
        };
        return { f, keys, tmux, looks };
      };
      const requestedTools = () => events().filter((e) => e.event === 'permission_requested').map((e) => (e.tool as Rec).name);

      it('aperta 1 uma vez, só com o diálogo aberto e desenhado', async () => {
        let screen = 'desenhando';
        const { f, keys, tmux, looks } = approving(() => screen);
        const before = tmux.length;
        expect(await ask(f, true)).toBeUndefined();
        expect(calls.find(([p]) => p === 'POST /api/permissions')?.[1]).toMatchObject({ tool_input: { questions: [{ options: [{ label: 'Aprovar' }, { label: 'Recusar' }, { label: 'Decidir no terminal' }] }] } });
        expect(tmux.slice(before)).not.toContain('capture-pane');
        f.fire('interaction_requested', { kind: 'permission', toolName: 'shell_command', risk: { kind: 'destructive-command' } });
        await looks(2);
        expect(keys).toEqual([]);
        screen = MENU;
        await vi.waitFor(() => expect(keys).toEqual(['1']));
        f.fire('interaction_resolved', { kind: 'permission' });
        f.fire('tool_running', { toolCallId: 'c1', toolName: 'shell_command' });
        await vi.waitFor(() => expect(events().some((e) => e.event === 'permission_resolved')).toBe(true));
        expect(requestedTools()).toEqual(['ask_user_question']);
      });

      it('cursor fora do sim: nenhuma tecla', async () => {
        const { f, keys, looks } = approving(() => MENU.replace('❯ 1.', '  1.').replace('  2.', '❯ 2.'));
        await ask(f, true);
        f.fire('interaction_requested', { kind: 'permission', toolName: 'shell_command', risk: { kind: 'destructive-command' } });
        await looks(3);
        expect(keys).toEqual([]);
        f.fire('run_end', {});
      });

      it('com a tecla a caminho, nenhum outro diálogo abre: permissão e ferramenta seguintes esperam', async () => {
        const { f, keys } = approving(() => MENU);
        await ask(f, true);
        f.fire('interaction_requested', { kind: 'permission', toolName: 'shell_command', risk: { kind: 'destructive-command' } });
        await vi.waitFor(() => expect(keys).toEqual(['1']));
        // Respondido no terminal no mesmo instante: o `cmd` já quer abrir o próximo.
        f.fire('interaction_resolved', { kind: 'permission' });
        const released: string[] = [];
        const next = f.hook<Promise<unknown>>('onPermissionRequest', { toolName: 'write_file', input: {}, isSafetyPrompt: false }).then(() => released.push('permissão'));
        const tool = Promise.resolve(f.hook('beforeToolCall', { toolCallId: 'c2', toolName: 'read_file', input: {} }, {})).then(() => released.push('ferramenta'));
        // Várias idas à rede depois, os dois seguem presos.
        for (let i = 0; i < 5; i++) await fetch(`http://127.0.0.1:${port}/ping`, { method: 'POST' });
        expect(released).toEqual([]);
        await Promise.all([next, tool]);
        expect(keys).toEqual(['1']);
      });

      it('a aprovação de um pedido não vale para o seguinte', async () => {
        const { f, keys } = approving(() => MENU);
        await ask(f, true);
        await ask(f, true);
        f.fire('interaction_requested', { kind: 'permission', toolName: 'shell_command', risk: { kind: 'destructive-command' } });
        // O diálogo não fecha: o aviso só sai 1 s depois da tecla, tempo de sobra para a aprovação velha agir.
        await vi.waitFor(() => expect(requestedTools()).toEqual(['ask_user_question', 'ask_user_question', 'shell_command']), { timeout: 3_000 });
        expect(keys).toEqual(['1']);
      });

      it('a tecla não fechou o diálogo: o app volta a dizer que espera no terminal', async () => {
        const { f, keys } = approving(() => MENU);
        await ask(f, true);
        f.fire('interaction_requested', { kind: 'permission', toolName: 'shell_command', risk: { kind: 'destructive-command' } });
        await vi.waitFor(() => expect(requestedTools()).toEqual(['ask_user_question', 'shell_command']), { timeout: 3_000 });
        expect(keys).toEqual(['1']);
      });

      it('comando que não coube na conversa não se aprova daqui', async () => {
        const { f } = approving(() => MENU);
        await f.hook('onPermissionRequest', { toolName: 'shell_command', input: { command: 'x'.repeat(50_000) }, isSafetyPrompt: true });
        expect(calls.find(([p]) => p === 'POST /api/permissions')?.[1]).toMatchObject({ tool_input: { questions: [{ options: [{ label: 'Recusar' }, { label: 'Decidir no terminal' }] }] } });
      });
    });

    it('modo desligado: o terminal decide, sem registrar', async () => {
      decided({ status: 'decided', behavior: 'allow' });
      const off = fake();
      off.hook('onSessionStart', { source: 'startup', sessionId: SID });
      expect(await ask(off)).toBeUndefined();
      expect(paths()).not.toContain('POST /api/permissions');
      await vi.waitFor(() => expect(events().filter((e) => e.event === 'permission_requested')).toHaveLength(1));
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

  /** Uma rodada com `steer` + `interrupt` e o agente ocupado. `onEsc` faz o papel do `cmd` depois do Esc. */
  async function redirect(opts: { env?: Rec; onEsc?: (f: ReturnType<typeof fake>) => void; before?: (f: ReturnType<typeof fake>) => void; texts?: string[] } = {}) {
    calls.length = 0;
    const keys: string[][] = [];
    const f: ReturnType<typeof fake> = fake(opts.env ?? TMUX, async (_file, args) => {
      if (args[0] === 'display-message') return { stdout: mine };
      keys.push(args);
      setTimeout(() => opts.onEsc?.(f), 5);
      return { stdout: '' };
    });
    let inbox: unknown[] = [];
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : undefined);
    f.hook('onSessionStart', { source: 'startup', sessionId: SID });
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    f.state.idle = false;
    f.fire('run_start', { sessionId: SID });
    opts.before?.(f);
    inbox = (opts.texts ?? ['muda']).map((text, i) => ({ id: `r${i}`, text, deliverAs: 'steer', interrupt: true }));
    f.later.shift()!();
    await vi.waitFor(() => expect(calls.some(([p]) => p === 'POST /api/mod/inbox/ack')).toBe(true), { timeout: 4_500 });
    const results = calls.find(([p]) => p === 'POST /api/mod/inbox/ack')![1]!.results;
    return { f, keys, results };
  }
  const ended = (f: ReturnType<typeof fake>) => {
    f.state.idle = true;
    f.fire('run_end', { result: { stopReason: 'interrupted' } });
  };

  it('`interrupt`: um `Escape`, espera o run_end e começa turno novo; o segundo do lote entra nele por `steer`', async () => {
    const { f, keys, results } = await redirect({ onEsc: ended, texts: ['um', 'dois'] });
    expect(keys).toHaveLength(1);
    expect(f.sent).toEqual([['um', undefined], ['dois', expect.objectContaining({ deliverAs: 'steer' })]]);
    expect(results).toEqual([{ id: 'r0', ok: true }, { id: 'r1', ok: true }]);
    expect(f.hook('shouldStopAfterTurn')).toBe(false);
  });

  it('`interrupt` sem parada segura (fora do tmux ou com pergunta aberta): `steer` nativo, sem tecla', async () => {
    for (const opts of [{ env: {} }, { before: (f: ReturnType<typeof fake>) => void f.hook('beforeToolCall', { toolCallId: 'q', toolName: 'ask_user_question', input: {} }) }]) {
      const { f, keys } = await redirect(opts);
      expect(keys).toEqual([]);
      expect(f.sent).toEqual([['muda', expect.objectContaining({ deliverAs: 'steer' })]]);
    }
  });

  it('`interrupt` com o prazo vencido: `steer` nativo, uma vez só', async () => {
    const { f, keys } = await redirect();
    expect(keys).toHaveLength(1);
    expect(f.sent).toEqual([['muda', expect.objectContaining({ deliverAs: 'steer' })]]);
  });

  it('`interrupt` com a conversa trocada no meio: falha sem entregar', async () => {
    const { f, results } = await redirect({ onEsc: (g) => g.hook('onSessionStart', { source: 'startup', sessionId: OTHER }) });
    expect(f.sent).toEqual([]);
    expect(results).toEqual([{ id: 'r0', ok: false, error: SESSION_CHANGED }]);
  });

  it('`slash` vai como mensagem com o agente parado e é recusado ocupado', async () => {
    const f = fake();
    let inbox: unknown[] = [{ id: 's', text: '', control: { slash: '/init' } }];
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : undefined);
    calls.length = 0;
    f.hook('onSessionStart', { source: 'startup', sessionId: SID });
    await vi.waitFor(() => expect(paths()).toContain('POST /api/mod/inbox/ack'));
    expect(f.sent).toEqual([['/init', undefined]]);
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    f.state.idle = false;
    inbox = [{ id: 't', text: '', control: { slash: '/init' } }];
    await f.round();
    expect(f.sent).toHaveLength(1);
  });

  it('catálogo leva os comandos curados e os do usuário; servidor antigo (400) recebe só as skills', async () => {
    const tmp = tempDir();
    try {
      const dir = join(tmp.dir, '.commandcode', 'commands');
      mkdirSync(dir, { recursive: true });
      writeFileSync(join(dir, 'deploy.md'), '# Publicar o projeto\n');
      writeFileSync(join(dir, 'share.md'), 'x');
      calls.length = 0;
      route = (p, b) => (p === 'POST /api/commandcode/events' && b?.commands ? [400, {}] : undefined);
      fake({}, undefined, tmp.dir).hook('onSessionStart', { source: 'startup', sessionId: SID });
      const catalogs = () => events().filter((e) => e.event === 'skills_catalog');
      await vi.waitFor(() => expect(catalogs().some((e) => !e.commands)).toBe(true));
      const names = (catalogs()[0]!.commands as Array<{ name: string; description?: string }>);
      expect(names).toContainEqual({ name: 'deploy', description: 'Publicar o projeto' });
      expect(names.map((c) => c.name)).toContain('compact');
      expect(names.map((c) => c.name)).not.toContain('share');
    } finally {
      tmp.cleanup();
    }
  });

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

describe('mod do Command Code: prompt, contexto, plano, skills, fila e interrupção', () => {
  const start = (f: ReturnType<typeof fake>, sessionId = SID) => f.hook('onSessionStart', { source: 'startup', sessionId });
  const of = (event: string) => events().filter((e) => e.event === event);
  const asked = () => calls.filter(([p]) => p === 'POST /api/permissions').map(([, b]) => (b!.tool_input as { questions: { question: string; options: { label: string }[] }[] }).questions[0]!);
  const tool = (f: ReturnType<typeof fake>, toolName: string, input: Rec = {}) => f.hook<Promise<Rec | undefined> | Rec | undefined>('beforeToolCall', { toolCallId: `c-${toolName}`, toolName, input }, {});
  const result = (text: string) => ({ result: [{ type: 'text', text }] });
  const decide = (decision: () => Rec) => (p: string): [number, unknown] | undefined =>
    p === 'POST /api/permissions' ? [201, { id: 'p-1' }] : p.startsWith('GET /api/permissions/p-1/wait') ? [200, decision()] : undefined;
  const pick = (option: number) => ({ status: 'decided', behavior: 'answer', answers: [{ question: 0, options: [option] }] });

  it('prompt do sistema: entrega e skills sempre; instruções só de arquivo absoluto, regular e pequeno', () => {
    const tmp = tempDir();
    try {
      const file = join(tmp.dir, 'personagem.md');
      writeFileSync(file, 'Você é a Bia.\n');
      const f = fake({ HABBLAUD_INSTRUCTIONS_FILE: file });
      const prompt = f.hook<string>('appendSystemPrompt');
      expect(prompt).toContain('Zaplaud: entregue arquivos com [Abrir arquivo]');
      expect(prompt).toContain(SKILL_HINT);
      expect(prompt.endsWith('\n\nVocê é a Bia.')).toBe(true);
      writeFileSync(file, 'mudou');
      expect(f.hook('appendSystemPrompt')).toBe(prompt);
      writeFileSync(file, 'x'.repeat(33 * 1024));
      for (const bad of [file, tmp.dir, 'personagem.md', join(tmp.dir, 'nada'), '']) {
        expect(fake({ HABBLAUD_INSTRUCTIONS_FILE: bad }).hook<string>('appendSystemPrompt').endsWith(SKILL_HINT)).toBe(true);
      }
    } finally {
      tmp.cleanup();
    }
  });

  it('contexto com `tokens` nulo usa o último pedido ao modelo e zera ao compactar', async () => {
    const f = fake();
    f.cmd.getContextUsage = () => ({ tokens: null, contextWindow: 200_000, percent: null });
    start(f);
    f.fire('run_start', { sessionId: SID });
    f.fire('model_request_end', { usage: { inputTokens: 1_234 } });
    f.fire('model_request_end', { usage: { inputTokens: 2_000 } });
    await vi.waitFor(() => expect(of('heartbeat')).toHaveLength(1));
    expect(of('heartbeat')[0]!.context).toEqual({ tokens: 1_234, window: 200_000 });
    expect(of('run_start')[0]).not.toHaveProperty('context');
    f.ticks.at(-1)!();
    await vi.waitFor(() => expect(of('heartbeat').at(-1)!.context).toEqual({ tokens: 2_000, window: 200_000 }));
    f.fire('compaction_done');
    f.fire('run_end', {});
    await vi.waitFor(() => expect(of('run_end')).toHaveLength(1));
    expect(of('run_end')[0]).not.toHaveProperty('context');
  });

  it('entrar no modo plano: sim, não e o plano aprovado ou devolvido com comentário', async () => {
    const f = fake();
    let decision: Rec = pick(1);
    route = decide(() => decision);
    // Sem a gravação na conversa, o plano vai cortado na própria pergunta.
    vi.mocked(f.cmd.session!.appendCustomEntry).mockImplementation(() => { throw new Error('sem sessão'); });
    start(f);
    expect(await tool(f, 'enter_plan_mode')).toEqual(result(PLAN_DECLINED));
    expect(asked()[0]).toMatchObject({ question: 'Entrar no modo plano?', options: [{ label: 'Sim' }, { label: 'Não' }] });
    decision = pick(0);
    expect(await tool(f, 'enter_plan_mode')).toEqual(result(PLAN_ENTERED));
    decision = { status: 'decided', behavior: 'answer', answers: [{ question: 0, other: 'falta teste' }] };
    expect(await tool(f, 'exit_plan_mode', { plan: 'x'.repeat(1_000) })).toEqual(result(`${PLAN_REFUSED}\nComentário do usuário: falta teste`));
    expect(asked().at(-1)!.question).toContain('cortado');
    expect(asked().at(-1)!.question).toHaveLength(300);
    decision = pick(0);
    expect(await tool(f, 'exit_plan_mode', { plan: 'curto' })).toEqual(result(PLAN_APPROVED));
    expect(asked().at(-1)!.question).toBe('Aprovar o plano?\n\ncurto');
    // Aprovado: fora do modo plano do Habblaud, o diálogo volta a ser do terminal.
    const before = asked().length;
    expect(await tool(f, 'exit_plan_mode', { plan: 'outro' })).toBeUndefined();
    expect(asked()).toHaveLength(before);
    await vi.waitFor(() => expect(of('permission_requested').at(-1)!.tool).toMatchObject({ name: 'exit_plan_mode' }));
  });

  it('o plano inteiro vai para a conversa antes da pergunta, mascarado, sem repetir no turno', async () => {
    const f = fake();
    route = decide(() => pick(1));
    start(f);
    f.fire('run_start', { sessionId: SID });
    const append = vi.mocked(f.cmd.session!.appendCustomEntry);
    const written = () => append.mock.calls.map(([e]) => (e.data as { kind: string; text: string }).text);
    // Modo plano do terminal: grava o que está pendente, sem perguntar.
    expect(await tool(f, 'exit_plan_mode', { plan: 'do terminal' })).toBeUndefined();
    expect(written()).toEqual(['do terminal']);
    expect(asked()).toHaveLength(0);
    route = decide(() => pick(0));
    await tool(f, 'enter_plan_mode');
    route = decide(() => pick(1));
    const plan = `chave sk-ant-api03-${'a'.repeat(40)}\n${'passo\n'.repeat(100)}`;
    await tool(f, 'exit_plan_mode', { plan });
    await tool(f, 'exit_plan_mode', { plan });
    expect(written()).toHaveLength(2);
    expect(written()[1]).not.toContain('a'.repeat(40));
    expect(written()[1]!.length).toBeGreaterThan(500);
    expect(asked().slice(-2).map((q) => q.question)).toEqual(Array(2).fill('Aprovar o plano? O texto está na conversa.'));
    f.fire('run_start', { sessionId: SID });
    await tool(f, 'exit_plan_mode', { plan });
    expect(written()).toHaveLength(3);
    await tool(f, 'exit_plan_mode', { plan: 'x '.repeat(30_000) });
    expect(written()[3]!.length).toBe(40_000);
    expect(written()[3]).toContain('plano cortado');
  });

  it('plan_review lê o último plano escrito; sem plano, deixa o `cmd` responder', async () => {
    const tmp = tempDir();
    try {
      const plans = join(tmp.dir, '.commandcode', 'plans');
      mkdirSync(plans, { recursive: true });
      writeFileSync(join(plans, 'a.md'), 'passo 1');
      const f = fake({}, undefined, tmp.dir);
      route = decide(() => pick(0));
      start(f);
      expect(await tool(f, 'plan_review')).toBeUndefined();
      f.fire('tool_queued', { toolCallId: 'w', toolName: 'write_file', input: { file_path: join(plans, 'a.md') } });
      f.fire('tool_completed', { toolCallId: 'w', toolName: 'write_file' });
      expect(await tool(f, 'plan_review')).toEqual(result(PLAN_APPROVED));
      expect(asked()[0]!.question).toBe('Aprovar o plano? O texto está na conversa.');
      expect(f.cmd.session!.appendCustomEntry).toHaveBeenCalledExactlyOnceWith({ customType: 'habblaud-notice', data: { kind: 'plan', text: 'passo 1' } });
    } finally {
      tmp.cleanup();
    }
  });

  it('modo plano sem resposta, sem Habblaud ou com STOP', async () => {
    const f = fake();
    let inbox: unknown[] = [];
    let decision: Rec = { status: 'released', reason: 'terminal' };
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : decide(() => decision)(p));
    start(f);
    expect(await tool(f, 'enter_plan_mode')).toBeUndefined();
    route = (p) => (p === 'POST /api/permissions' ? [200, { skip: 'no-viewers' }] : p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : undefined);
    expect(await tool(f, 'enter_plan_mode')).toBeUndefined();
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : decide(() => ({ status: 'pending' }))(p));
    f.state.idle = false;
    const pending = tool(f, 'enter_plan_mode');
    await vi.waitFor(() => expect(paths().some((p) => p.includes('/wait'))).toBe(true));
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    inbox = [{ id: 's', text: '', control: { stop: true } }];
    await f.round();
    expect(await pending).toMatchObject({ block: true, additionalContext: STOP_CONTEXT });
    f.fire('run_end', {});
    await new Promise<void>((ok) => server.close(() => ok()));
    server.closeAllConnections();
    expect(await tool(f, 'enter_plan_mode')).toBeUndefined();
  });

  it('skills: projeto vence usuário, link quebrado fica de fora e a mudança sai no run_end', async () => {
    const tmp = tempDir();
    try {
      const home = join(tmp.dir, 'home');
      const cwd = join(tmp.dir, 'repo', 'sub');
      const skill = (base: string, root: string, dir: string, head: string) => {
        mkdirSync(join(base, root, 'skills', dir), { recursive: true });
        writeFileSync(join(base, root, 'skills', dir, 'SKILL.md'), `---\n${head}\n---\ncorpo`);
      };
      skill(home, '.commandcode', 'a', 'name: a\ndescription: do usuário');
      skill(home, '.agents', 'b', 'name: "b"\ndescription: >\n  duas\n  linhas');
      skill(join(tmp.dir, 'repo'), '.agents', 'a', 'name: a\ndescription: do projeto');
      skill(home, '.agents', 'ruim', 'description: sem nome');
      symlinkSync(join(tmp.dir, 'nada'), join(home, '.agents', 'skills', 'quebrado'));
      mkdirSync(join(tmp.dir, 'repo', '.git'), { recursive: true });
      mkdirSync(cwd, { recursive: true });
      const f = fake({}, undefined, home);
      Object.assign(f.cmd, { cwd });
      start(f);
      await vi.waitFor(() => expect(of('skills_catalog').length).toBeGreaterThan(0));
      expect(of('skills_catalog')[0]!.skills).toEqual([{ name: 'a', description: 'do projeto' }, { name: 'b', description: 'duas linhas' }]);
      expect(parseCommandCodeEvent(of('skills_catalog')[0])).toBeDefined();
      await vi.waitFor(() => expect(of('session_start')).toHaveLength(2));
      f.fire('run_end', {});
      await vi.waitFor(() => expect(of('run_end')).toHaveLength(1));
      const count = of('skills_catalog').length;
      skill(cwd, '.commandcode', 'c', 'name: c');
      f.fire('run_end', {});
      await vi.waitFor(() => expect(of('skills_catalog')).toHaveLength(count + 1));
    } finally {
      tmp.cleanup();
    }
  });

  it('fila: entra ocupado, sobrevive ao fim do turno, sai no onDrained e esvazia na troca de sessão', async () => {
    const f = fake();
    let inbox: unknown[] = [];
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: inbox.splice(0) }] : undefined);
    start(f);
    await vi.waitFor(() => expect(f.later.length).toBe(1));
    f.state.idle = false;
    const send = async (...ids: string[]) => {
      inbox = ids.map((id) => ({ id, text: `${id} ${'x'.repeat(400)}` }));
      await f.round();
    };
    const lists = () => of('queue').map((e) => (e.queue as { id: string }[]).map((m) => m.id));
    await send('m1', 'm2');
    (f.sent[0]![1] as { onDrained: () => void }).onDrained();
    await vi.waitFor(() => expect(lists()).toEqual([['m1'], ['m1', 'm2'], ['m2']]));
    expect((of('queue')[0]!.queue as { text: string }[])[0]!.text).toHaveLength(300);
    f.ticks.at(-1)!();
    await vi.waitFor(() => expect(of('heartbeat').at(-1)!.queue).toMatchObject([{ id: 'm2' }]));
    f.fire('run_end', { result: { stopReason: 'interrupted' } });
    f.ticks.at(-1)!();
    await vi.waitFor(() => expect(of('run_end')).toHaveLength(1));
    expect(lists().at(-1)).toEqual(['m2']);
    (f.sent[1]![1] as { onDrained: () => void }).onDrained();
    await vi.waitFor(() => expect(lists().at(-1)).toEqual([]));
    await send('m3');
    f.hook('onSessionEnd', { reason: 'clear' });
    await vi.waitFor(() => expect(of('session_end')).toHaveLength(1));
    expect(lists().slice(-2)).toEqual([['m3'], []]);
  });

  it('interrupção grava uma linha por turno', () => {
    const f = fake();
    start(f);
    f.fire('run_start', { sessionId: SID });
    f.fire('run_end', { result: { stopReason: 'interrupted' } });
    f.fire('run_end', { result: { stopReason: 'interrupted' } });
    f.fire('run_start', { sessionId: SID });
    f.fire('run_end', { result: { stopReason: 'end_turn' } });
    expect(f.cmd.session!.appendCustomEntry).toHaveBeenCalledExactlyOnceWith({ customType: 'habblaud-notice', data: { kind: 'interrupted' } });
  });
});

describe('mod do Command Code: sugestões da próxima mensagem', () => {
  const SUGGEST_MODEL = 'Qwen/Qwen3.7-Flash';
  const entry = (over: Rec = {}) => ({ id: SUGGEST_MODEL, zdr: true, pricing: { inputCost: 0.03, outputCost: 0.13 }, ...over });

  it('trava de preço e ZDR: só o id exato, visível, com retenção zero e até o teto', () => {
    expect(suggestBlock({ data: [entry()] })).toBeUndefined();
    expect(suggestBlock([entry({ pricing: { inputCost: 0, outputCost: 0 } })])).toBeUndefined();
    for (const [inputCost, outputCost] of [[0.0301, 0.13], [0.03, 0.1301], [undefined, 0.13], ['0.01', 0.13], [Number.NaN, 0.13], [-1, 0.13]]) {
      expect(suggestBlock({ data: [entry({ pricing: { inputCost, outputCost } })] })).toBe('price');
    }
    expect(suggestBlock({ data: [entry({ pricing: undefined })] })).toBe('price');
    for (const zdr of [false, undefined, 'true']) expect(suggestBlock({ data: [entry({ zdr })] })).toBe('zdr');
    for (const bad of [undefined, {}, { data: 'x' }, { data: [] }, { data: [entry({ hidden: true })] }, { data: [entry({ id: 'qwen/qwen3.7-flash' })] }, { data: [entry({ id: 'x/Qwen3.7-Flash' })] }]) {
      expect(suggestBlock(bad)).toBe('catalog');
    }
    expect(suggestBlock({ data: [entry(), entry({ pricing: { inputCost: 9, outputCost: 9 } })] })).toBe('price');
  });

  it('texto: sem marcadores, aspas, repetidas nem linhas grandes; no máximo três', () => {
    expect(parseSuggestions(`1. "Roda os testes"\n\n- Roda os testes\n* ${'x'.repeat(201)}\n2) Faz o commit\nAbre o PR\nQuarta`)).toEqual(['Roda os testes', 'Faz o commit', 'Abre o PR']);
  });

  type Result = { isAnswered: boolean; text?: string; model?: string; reason?: string; error?: string };
  /** Turno encerrado com `suggest: true`; `clock.after` das sugestões fica em `timers`. */
  async function turn(opts: { env?: Rec; complete?: (o: { signal?: AbortSignal }) => Promise<Result>; price?: Rec; suggest?: unknown; refuse?: boolean } = {}) {
    calls.length = 0;
    catalog = { data: [entry(opts.price)] };
    route = (p, b) => (p !== 'POST /api/commandcode/events' ? undefined
      : opts.refuse && b?.event === 'suggest_models' ? [400, {}] : [200, { ok: true, ...(b?.event === 'run_end' ? { suggest: 'suggest' in opts ? opts.suggest : true } : {}) }]);
    const env: Rec = { ...opts.env };
    const f = fake(env);
      const complete = vi.fn(async (o: { signal?: AbortSignal }) => (opts.complete ?? (async () => ({ isAnswered: true, model: SUGGEST_MODEL, text: 'Roda os testes' })))(o));
    f.cmd.model = { complete };
    const timers: Array<{ ms: number; fn: () => void; off: boolean }> = [];
    f.cmd.clock.after = (ms, fn) => {
      const t = { ms, fn, off: false };
      timers.push(t);
      return { dispose: () => void (t.off = true) };
    };
    const run = async () => {
      const before = timers.filter((t) => t.ms === 1_000).length;
      f.fire('run_start', { sessionId: SID });
      f.hook('onTurnEnd', { state: { messages: [{ role: 'user', content: `${'a'.repeat(9_000)} oi` }] } });
      f.fire('run_end', { result: { stopReason: 'end_turn' } });
      await vi.waitFor(() => expect(timers.filter((t) => t.ms === 1_000).length).toBe(before + 1));
      return timers.filter((t) => t.ms === 1_000).at(-1)!;
    };
    f.hook('onSessionStart', { source: 'startup', sessionId: SID });
    const predictions = () => events().filter((e) => e.event === 'prediction');
    return { f, complete, timers, run, predictions };
  }

  it('uma chamada travada em ZDR, curta e no modelo fixo; a variável volta ao original em sucesso e erro', async () => {
    for (const original of [undefined, '0', '1']) {
      let env!: Rec;
      let during: unknown;
      const t = await turn({ env: original === undefined ? {} : { CMD_ZDR: original }, complete: async () => ((during = env.CMD_ZDR), { isAnswered: true, model: SUGGEST_MODEL, text: 'Roda os testes' }) });
      env = envOf.get(t.f.cmd)!;
      (await t.run()).fn();
      await vi.waitFor(() => expect(t.predictions()).toHaveLength(1));
      expect(during).toBe('1');
      expect(env.CMD_ZDR).toBe(original);
      expect('CMD_ZDR' in env).toBe(original !== undefined);
      expect(t.predictions()[0]!.predictions).toEqual(['Roda os testes']);
      const [opts] = t.complete.mock.calls[0] as unknown as [{ model: string; maxOutputTokens: number; prompt: string }];
      expect(opts).toMatchObject({ model: SUGGEST_MODEL, maxOutputTokens: 1_500 });
      expect(opts.prompt.length).toBeLessThan(6_100);
    }
    const t = await turn({ complete: async () => Promise.reject(new Error('rede')) });
    (await t.run()).fn();
    await vi.waitFor(() => expect(t.complete).toHaveBeenCalled());
    await vi.waitFor(() => expect('CMD_ZDR' in envOf.get(t.f.cmd)!).toBe(false));
    expect(t.predictions()).toEqual([]);
  });

  it('cada gatilho, e o prazo, aborta e devolve a variável na mesma hora', async () => {
    const triggers: Array<(t: Awaited<ReturnType<typeof turn>>) => void> = [
      (t) => t.f.fire('run_start', { sessionId: SID }),
      (t) => void t.f.hook('beforeModelRequest', {}),
      (t) => void t.f.hook('transformInput', { text: 'x' }),
      (t) => t.f.fire('compaction_start'),
      (t) => t.f.fire('model_request_start'),
      (t) => t.f.fire('subagent_start', { toolCallId: 's' }),
      (t) => void t.f.hook('onSessionEnd', { reason: 'exit' }),
      (t) => void t.f.hook('onSessionStart', { source: 'startup', sessionId: OTHER }),
      (t) => t.timers.find((x) => x.ms === 20_000)!.fn(),
    ];
    for (const trigger of triggers) {
      let signal: AbortSignal | undefined;
      const t = await turn({ env: { CMD_ZDR: '0' }, complete: (o) => ((signal = o.signal), new Promise<Result>(() => {})) });
      (await t.run()).fn();
      await vi.waitFor(() => expect(t.complete).toHaveBeenCalled());
      const env = envOf.get(t.f.cmd)!;
      expect(env.CMD_ZDR).toBe('1');
      trigger(t);
      expect([signal!.aborted, env.CMD_ZDR]).toEqual([true, '0']);
      expect(t.predictions()).toEqual([]);
    }
  });

  it('mensagem do app cancela antes de ir ao modelo', async () => {
    let env!: Rec;
    const t = await turn({ complete: () => new Promise<Result>(() => {}) });
    env = envOf.get(t.f.cmd)!;
    (await t.run()).fn();
    await vi.waitFor(() => expect(env.CMD_ZDR).toBe('1'));
    let atSend: unknown = 'não enviou';
    t.f.cmd.sendUserMessage = () => void (atSend = env.CMD_ZDR);
    route = (p) => (p === 'POST /api/mod/inbox' ? [200, { messages: [{ id: 'm', text: 'oi' }] }] : undefined);
    t.timers.filter((x) => x.ms < 1_000 || x.ms === 2_000 || x.ms === 5_000).at(-1)!.fn();
    await vi.waitFor(() => expect(atSend).toBeUndefined());
  });

  it('bloqueio: não chama, manda o motivo; catálogo vencido é relido; outro modelo descarta o texto', async () => {
    const t = await turn({ price: { pricing: { inputCost: 0.04, outputCost: 0.13 } } });
    (await t.run()).fn();
    await vi.waitFor(() => expect(t.predictions()).toMatchObject([{ blocked: 'price' }]));
    catalog = { data: [entry()] };
    (await t.run()).fn();
    await vi.waitFor(() => expect(t.predictions()).toHaveLength(2));
    expect(t.complete).not.toHaveBeenCalled();
    t.f.clock.now += SUGGEST_CATALOG_MS;
    catalog = undefined;
    (await t.run()).fn();
    await vi.waitFor(() => expect(t.predictions().at(-1)).toMatchObject({ blocked: 'catalog' }));
    catalog = { data: [entry()] };
    t.complete.mockResolvedValue({ isAnswered: true, model: 'outro/caro', text: 'x' });
    (await t.run()).fn();
    await vi.waitFor(() => expect(t.predictions()).toHaveLength(4));
    (await t.run()).fn();
    await vi.waitFor(() => expect(t.predictions()).toHaveLength(5));
    expect(t.complete).toHaveBeenCalledTimes(1);
    expect(t.predictions().slice(3)).toMatchObject([{ blocked: 'price' }, { blocked: 'price' }]);
  });

  it('cancelada na espera de 1 s ou ocupado: nenhuma chamada', async () => {
    const t = await turn();
    const timer = await t.run();
    t.f.fire('run_start', { sessionId: SID });
    expect(timer.off).toBe(true);
    timer.fn();
    const next = await t.run();
    t.f.state.idle = false;
    next.fn();
    await new Promise((ok) => setTimeout(ok, 20));
    expect(t.complete).not.toHaveBeenCalled();
  });

  it('lista para escolher: só id exato da sessão, com ZDR, visível e com os dois preços', () => {
    const data = [entry({ id: 'a/ok', pricing: { inputCost: 0, outputCost: 0 } }), entry({ id: 'a/sem-zdr', zdr: false }), entry({ id: 'a/oculto', hidden: true }),
      entry({ id: 'a/sem-preco', pricing: { inputCost: 1 } }), entry({ id: 'b/ok' }), entry({ id: 'fora/da-sessao' }), entry({ id: 'Qwen/Maiusculo' }), entry({ id: 'd/dois' }), entry({ id: 'D/dois' }),
      entry({ id: 'e/faixa', pricing: { inputCost: 1, outputCost: 2, contextTiers: [{ rates: { inputCost: 1.5, outputCost: 1 } }, { rates: { inputCost: 9, outputCost: 9 } }] } })];
    expect(suggestModels(['a/ok', 'qwen/maiusculo', 'd/dois', 'e/faixa', 'a/sem-zdr', 'a/oculto', 'a/sem-preco', 'ok', 'c/nao-ha'], { data })).toEqual([{ id: 'a/ok', input: 0, output: 0 }, { id: 'Qwen/Maiusculo', input: 0.03, output: 0.13 }, { id: 'e/faixa', input: 1.5, output: 2 }]);
  });

  it('pedido: `true` é o padrão; fora do formato não vale', () => {
    expect(suggestRequest(true)).toEqual({ model: SUGGEST_MODEL, maxInput: 0.03, maxOutput: 0.13 });
    for (const bad of [undefined, 'true', {}, { model: 'a b', maxInput: 1, maxOutput: 1 }, { model: 'a/b', maxInput: -1, maxOutput: 1 }, { model: 'a/b', maxInput: 1 }, { model: 'a/b', maxInput: Infinity, maxOutput: 1 }]) {
      expect(suggestRequest(bad)).toBeUndefined();
    }
  });

  it('modelo pedido pelo servidor: chama esse, até o teto dele; 0,0001 acima não; inválido não', async () => {
    const chosen = { model: 'a/outro', maxInput: 1, maxOutput: 2 };
    for (const [inputCost, calls_] of [[1, 1], [1.0001, 0]] as const) {
      const t = await turn({ suggest: chosen, price: { id: 'a/outro', pricing: { inputCost, outputCost: 2 } } });
      t.complete.mockResolvedValue({ isAnswered: true, model: 'a/outro', text: 'ok' });
      (await t.run()).fn();
      await vi.waitFor(() => expect(t.predictions()).toHaveLength(1));
      expect(t.complete).toHaveBeenCalledTimes(calls_);
      if (calls_) expect(t.complete.mock.calls[0]![0]).toMatchObject({ model: 'a/outro' });
      else expect(t.predictions()[0]).toMatchObject({ blocked: 'price' });
    }
    const t = await turn({ suggest: { model: 'a/outro' } });
    t.f.fire('run_start', { sessionId: SID });
    t.f.fire('run_end', { result: { stopReason: 'end_turn' } });
    await new Promise((ok) => setTimeout(ok, 30));
    expect(t.timers.filter((x) => x.ms === 1_000)).toEqual([]);
  });

  it('resposta vazia ou erro do modelo vira aviso, sem outra chamada', async () => {
    for (const answer of [{ isAnswered: true, model: SUGGEST_MODEL, text: ' \n' }, { isAnswered: false, reason: 'error', error: 'no provider serves this model anymore' }]) {
      const t = await turn({ complete: async () => answer });
      (await t.run()).fn();
      await vi.waitFor(() => expect(t.predictions()).toMatchObject([{ blocked: 'failed' }]));
      expect(t.complete).toHaveBeenCalledOnce();
    }
  });

  it('manda a lista depois do session_start; servidor antigo que a recusa não vira sessão perdida nem repetição', async () => {
    for (const refuse of [false, true]) {
      const t = await turn({ refuse });
      const sent = () => events().filter((e) => e.event === 'suggest_models');
      await vi.waitFor(() => expect(sent()).toHaveLength(1));
      await new Promise((ok) => setTimeout(ok, 20));
      t.f.clock.now += SUGGEST_CATALOG_MS;
      (await t.run()).fn();
      await vi.waitFor(() => expect(t.predictions()).toHaveLength(1));
      expect(sent()).toHaveLength(refuse ? 1 : 2);
      const starts = events().filter((e) => e.event === 'session_start').length;
      t.f.ticks.at(-1)!();
      await vi.waitFor(() => expect(events().at(-1)!.event).toBe('heartbeat'));
      expect(events().filter((e) => e.event === 'session_start')).toHaveLength(starts);
    }
  });
});
