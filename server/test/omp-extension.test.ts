// Extensão do Habblaud no omp (mod/habblaud-omp/habblaud.ts) com um `pi` e um Habblaud FALSOS: os nomes de evento
// registrados, o corpo enviado, as mensagens (livre/ocupado), o modo de decisão (recusa, corrida terminal×escritório,
// prazo, Habblaud fora do ar). A prova contra um omp de verdade (os nomes de evento errados não dão erro lá) foi feita
// à parte, rodando `omp --mode rpc`/`rpc-ui` com a extensão (tarefas 5.1 a 5.4).
import { getEventListeners } from 'node:events';
import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  ASK_TOOL,
  answersToFormResult,
  ASK_WAIT_MS,
  askResult,
  askToHabblaud,
  create,
  DECISION_UI_MS,
  decisionTimeoutMs,
  dialogDetail,
  needsDecision,
  parseInbox,
  formToQuestions,
  portOf,
  reasonText,
  sideQuestion,
  type Deps,
  type OmpApi,
  type OmpContext,
  type ToolContext,
  type ToolDefinition,
} from '../../mod/habblaud-omp/habblaud';
import { OMP_NOTICE_ENTRY, parseOmpEvent } from '../../shared/omp-events';
import { checkAnswers } from '../../shared/answers';
import { ANSWER_OTHER_MAX, ASK_QUESTION_MAX } from '../../shared/ask-limits';
import { describeTool } from '../../shared/activity';
import { tempDir } from './fixtures';

type Handler = (event: Record<string, unknown>, ctx: OmpContext) => unknown;

interface Call {
  method: string;
  path: string;
  body?: Record<string, unknown>;
}

/** Habblaud falso: guarda as chamadas e permite adiar uma resposta para testar corridas. */
function fakeHabblaud(answer: (c: Call) => { status: number; json: unknown } | Promise<Response> | 'down' | 'hang' | undefined) {
  const calls: Call[] = [];
  const fetchImpl = ((url: string, init?: RequestInit) => {
    const u = new URL(url);
    const call: Call = { method: init?.method ?? 'GET', path: u.pathname, body: init?.body ? (JSON.parse(String(init.body)) as Record<string, unknown>) : undefined };
    calls.push(call);
    const r = answer(call) ?? { status: 200, json: { ok: true } };
    if (r === 'down') return Promise.reject(new Error('ECONNREFUSED'));
    if (r === 'hang') {
      const { promise, reject } = Promise.withResolvers<Response>();
      init?.signal?.addEventListener('abort', () => reject(new Error('abortado')), { once: true });
      return promise;
    }
    return r instanceof Promise ? r : Promise.resolve(new Response(JSON.stringify(r.json), { status: r.status }));
  }) as unknown as typeof fetch;
  return { calls, fetchImpl, of: (path: string) => calls.filter((c) => c.path === path) };
}

function setup(opts: { pi?: Partial<OmpApi>; env?: NodeJS.ProcessEnv; answer?: Parameters<typeof fakeHabblaud>[0]; home: string; onEnter?: () => void; shared?: Deps['shared'] }) {
  const handlers = new Map<string, Handler>();
  const sent: Array<{ text: string; options?: unknown }> = [];
  const pi: OmpApi = {
    on: (event, h) => void handlers.set(event, h),
    sendUserMessage: (text, options) => void sent.push({ text, options }),
    ...opts.pi,
  };
  const habblaud = fakeHabblaud(opts.answer ?? (() => undefined));
  let enters = 0;
  const pressEnter = () => {
    enters++;
    opts.onEnter?.();
  };
  const deps: Deps = { env: opts.env ?? {}, home: opts.home, fetch: habblaud.fetchImpl, now: () => 1_000, shared: opts.shared ?? {}, pressEnter };
  create(pi, deps);
  return { handlers, sent, habblaud, enters: () => enters, fire: (name: string, ctx: OmpContext, event: Record<string, unknown> = {}) => handlers.get(name)?.(event, ctx) };
}

interface CtxOpts {
  models?: { provider: string; id: string; cost?: { input: number; output: number; cacheRead?: number } }[];
  id?: string;
  hasUI?: boolean;
  kind?: 'main' | 'sub';
  idle?: boolean;
  confirm?: (signal?: AbortSignal) => Promise<boolean>;
  /** Tela do omp no terminal ("tui"): com ela, o editor guarda o texto em `editor`. */
  tui?: boolean;
  editor?: string;
  context?: { tokens: number; contextWindow: number };
}

function makeCtx(o: CtxOpts = {}): OmpContext & { confirms: number; aborted: boolean; notices: string[]; editor: string } {
  const ctx = {
    hasUI: o.hasUI ?? false,
    cwd: '/projetos/demo',
    agent: { kind: o.kind ?? 'main' },
    isIdle: () => o.idle ?? true,
    ...(o.tui ? { mode: 'tui' } : {}),
    ...(o.context ? { getContextUsage: () => o.context } : {}),
    editor: o.editor ?? '',
    ...(o.models ? { models: { list: () => o.models!, resolve: (s: string) => o.models!.find((m) => `${m.provider}/${m.id}` === s || m.id === s) } } : {}),
    confirms: 0,
    aborted: false,
    notices: [] as string[],
    ui: {
      confirm: (_t: string, _m: string, opt?: { signal?: AbortSignal }) => {
        ctx.confirms++;
        opt?.signal?.addEventListener('abort', () => (ctx.aborted = true));
        return o.confirm ? o.confirm(opt?.signal) : Promise.withResolvers<boolean>().promise;
      },
      notify: (m: string) => void ctx.notices.push(m),
      ...(o.tui ? { setEditorText: (t: string) => void (ctx.editor = t), getEditorText: () => ctx.editor } : {}),
    },
    sessionManager: {
      getSessionId: () => o.id ?? 'sess-1',
      getSessionFile: () => '/home/u/.omp/agent/sessions/x/2026_sess-1.jsonl',
      getCwd: () => '/projetos/demo',
    },
  };
  return ctx;
}

describe('omp extension: funções puras', () => {
  let tmp: ReturnType<typeof tempDir>;
  beforeEach(() => (tmp = tempDir('habblaud-omp-ext-')));
  afterEach(() => tmp.cleanup());

  it('porta: HABBLAUD_PORT › omp-extension.json › 4747 (arquivo ruim = padrão)', () => {
    expect(portOf({}, tmp.dir)).toBe(4747);
    mkdirSync(join(tmp.dir, '.habblaud'));
    const cfg = join(tmp.dir, '.habblaud', 'omp-extension.json');
    writeFileSync(cfg, '{"port": 4900}');
    expect(portOf({}, tmp.dir)).toBe(4900);
    expect(portOf({ HABBLAUD_PORT: '4800' }, tmp.dir)).toBe(4800);
    expect(portOf({ HABBLAUD_PORT: 'x' }, tmp.dir)).toBe(4900);
    writeFileSync(cfg, '{"port": "4900"}');
    expect(portOf({}, tmp.dir)).toBe(4747);
    writeFileSync(cfg, 'não é json');
    expect(portOf({}, tmp.dir)).toBe(4747);
  });

  it('prazo da decisão: com UI a espera do Habblaud; sem UI, o prazo do omp menos 3 s', () => {
    expect(decisionTimeoutMs(true, {})).toBe(DECISION_UI_MS);
    expect(decisionTimeoutMs(true, { HABBLAUD_OMP_TIMEOUT_MS: '8000' })).toBe(DECISION_UI_MS);
    expect(decisionTimeoutMs(false, {})).toBe(27_000);
    expect(decisionTimeoutMs(false, { HABBLAUD_OMP_TIMEOUT_MS: '60000' })).toBe(57_000);
    expect(decisionTimeoutMs(false, { HABBLAUD_OMP_TIMEOUT_MS: 'x' })).toBe(27_000);
    expect(decisionTimeoutMs(false, { HABBLAUD_OMP_TIMEOUT_MS: '1000' })).toBe(1_000);
  });

  it('só leitura não passa pelo modo de decisão; o resto (inclusive ferramenta desconhecida) passa', () => {
    for (const t of ['read', 'grep', 'glob', 'find', 'web_search', 'fetch', 'ls', 'lsp', 'todo', 'ask']) expect(needsDecision(t)).toBe(false);
    for (const t of ['bash', 'edit', 'write', 'ast_edit', 'eval', 'task', 'mcp_qualquer', 'ferramenta_nova']) expect(needsDecision(t)).toBe(true);
  });

  it('inbox: tolera item ruim, item sem id sai, sem texto vira texto vazio, fora do formato = undefined', () => {
    expect(parseInbox('{"messages":[{"id":"a","text":"oi"},{"text":"sem id"},null,{"id":"b"}]}')).toEqual([
      { id: 'a', text: 'oi' },
      { id: 'b', text: '' },
    ]);
    expect(parseInbox('{"messages":[]}')).toEqual([]);
    expect(parseInbox('{}')).toBeUndefined();
    expect(parseInbox('[]')).toBeUndefined();
    expect(parseInbox('lixo')).toBeUndefined();
  });

  it('reasonText: uma linha, até 500 caracteres; vazio = o padrão', () => {
    expect(reasonText(new Error('a\nb\t c'), 'x')).toBe('a b c');
    expect(reasonText('', 'padrão')).toBe('padrão');
    expect(reasonText(42, 'padrão')).toBe('padrão');
    expect(reasonText('y'.repeat(900), 'x')).toHaveLength(500);
  });

  it('texto do diálogo: comando, caminho ou JSON, cortado', () => {
    expect(dialogDetail('bash', { command: 'ls -la' })).toBe('ls -la');
    expect(dialogDetail('edit', { path: 'a/b.ts', edits: [] })).toBe('a/b.ts');
    expect(dialogDetail('mcp_x', { q: 1 })).toBe('{"q":1}');
    expect(dialogDetail('bash', { command: 'z'.repeat(2000) })).toHaveLength(800);
  });
});

describe('omp extension: eventos', () => {
  let tmp: ReturnType<typeof tempDir>;
  beforeEach(() => (tmp = tempDir('habblaud-omp-ext-')));
  afterEach(() => tmp.cleanup());

  it('registra exatamente os nomes de evento do omp (sem tool_call fora do modo de decisão)', () => {
    const { handlers } = setup({ home: tmp.dir });
    expect([...handlers.keys()].sort()).toEqual(
      ['agent_end', 'agent_start', 'before_agent_start', 'composer_prediction', 'input', 'message_start', 'message_update', 'session_notice', 'session_shutdown', 'session_start', 'session_switch', 'tool_approval_requested', 'tool_approval_resolved', 'tool_execution_end', 'tool_execution_start', 'turn_end', 'turn_start'].sort(),
    );
    expect([...setup({ home: tmp.dir, env: { HABBLAUD_OMP_PERMISSOES: '1' } }).handlers.keys()]).toContain('tool_call');
  });

  it('orienta entregas no projeto ou em _geral sem repetir a instrução ao retomar', () => {
    const general = join(tmp.dir, 'Desenvolvimento', '_geral', 'dados');
    mkdirSync(general, { recursive: true });
    const { fire } = setup({ home: tmp.dir });
    const ctx = makeCtx();
    const result = fire('before_agent_start', ctx, { systemPrompt: ['base'] }) as { systemPrompt: string[] };
    expect(result.systemPrompt).toEqual(['base', expect.stringContaining(join(general, 'entregas'))]);
    expect(result.systemPrompt[1]).toContain('dados/entregas/ do projeto');
    expect(fire('before_agent_start', ctx, result)).toBeUndefined();
    expect(fire('before_agent_start', makeCtx({ kind: 'sub' }), { systemPrompt: [] })).toEqual({ systemPrompt: [result.systemPrompt[1]] });
  });

  it('skills: publica só metadados do principal, atualiza mudanças e repõe catálogo perdido', async () => {
    vi.useFakeTimers();
    const id = '01a20000-0000-7000-8000-000000000001';
    const next = '01a20000-0000-7000-8000-000000000002';
    const ctx = makeCtx({ id });
    let commands = [
      { source: 'skill', name: 'skill:equipe/revisão~2', description: 'Revisar\nem dupla', path: '/privado/SKILL.md' },
      { source: 'skill', name: 'skill:equipe/revisão~2' },
      { source: 'skill', name: 'skill:skill:dupla' },
      { source: 'skill', name: 'skill:../segredo' },
      { source: 'prompt', name: 'skill:segredo', description: 'não publicar' },
    ];
    let missing = false;
    const t = setup({
      home: tmp.dir,
      pi: { getCommands: () => commands },
      answer: (c) => c.body?.event === 'heartbeat' && missing ? { status: 200, json: { ok: true, skillsMissing: true } } : undefined,
    });
    const events = () => t.habblaud.of('/api/omp/events').map((call) => call.body);
    const catalogs = () => events().filter((body) => body?.event === 'skills_catalog');
    t.fire('session_start', makeCtx({ id: next, kind: 'sub' }));
    t.fire('session_start', ctx);
    await vi.advanceTimersByTimeAsync(20_000);
    expect(catalogs().map((e) => [e?.sessionId, e?.skills])).toEqual([[id, [
      { name: 'equipe/revisão~2', description: 'Revisar em dupla' }, { name: 'skill:dupla' },
    ]]]);
    expect(events().filter((e) => e?.event === 'heartbeat').every((e) => !Object.hasOwn(e!, 'skills'))).toBe(true);
    missing = true;
    await vi.advanceTimersByTimeAsync(10_000);
    expect(catalogs()).toHaveLength(2);
    missing = false;
    commands = [];
    await vi.advanceTimersByTimeAsync(10_000);
    expect(catalogs().at(-1)?.skills).toEqual([]);
    const nextCtx = makeCtx({ id: next });
    t.fire('session_switch', nextCtx);
    await t.fire('session_shutdown', nextCtx);
    expect(catalogs().map((e) => e?.sessionId)).toEqual([id, id, id, next]);
    expect(t.sent).toEqual([]);
  });

  it('skills: extensão antiga ou getCommands com falha não anuncia catálogo vazio', async () => {
    for (const pi of [{}, { getCommands: () => { throw new Error('indisponível'); } }]) {
      const t = setup({ home: tmp.dir, pi });
      const ctx = makeCtx({ id: '01a20000-0000-7000-8000-000000000001' });
      t.fire('session_start', ctx);
      await t.fire('session_shutdown', ctx);
      expect(t.habblaud.of('/api/omp/events').map((c) => c.body?.event)).toEqual(['session_start', 'session_shutdown']);
    }
  });

  it('cada evento chega com o id da sessão, na ordem; subagente e erro de rede não chegam ao omp', async () => {
    const t = setup({ home: tmp.dir, env: { HABBLAUD_PORT: '4999' }, answer: (c) => (c.path === '/api/omp/events' && c.body?.event === 'tool_end' ? 'down' : undefined) });
    const ctx = makeCtx();
    t.fire('session_start', ctx, {});
    t.fire('agent_start', ctx);
    t.fire('tool_execution_start', ctx, { toolName: 'bash', toolCallId: 'c1' });
    t.fire('tool_execution_end', ctx, { toolName: 'bash', toolCallId: 'c1' });
    t.fire('tool_approval_requested', ctx, { toolName: 'bash', toolCallId: 'c1', approvalMode: 'yolo' });
    t.fire('tool_approval_resolved', ctx, { toolName: 'bash', toolCallId: 'c1', approved: false });
    t.fire('agent_end', ctx);
    t.fire('agent_start', makeCtx({ kind: 'sub', id: 'sub-1' }));
    await t.fire('session_shutdown', ctx);
    const events = t.habblaud.of('/api/omp/events').map((c) => c.body);
    expect(events.map((e) => e?.event)).toEqual(['session_start', 'agent_start', 'tool_start', 'tool_end', 'approval_requested', 'approval_resolved', 'agent_end', 'session_shutdown']);
    expect(events.every((e) => e?.sessionId === 'sess-1' && typeof e.at === 'number')).toBe(true);
    expect(events[0]).toMatchObject({ cwd: '/projetos/demo', sessionFile: expect.stringContaining('sess-1.jsonl') });
    expect(events[2]).toMatchObject({ toolName: 'bash', toolCallId: 'c1' });
    expect(events[5]).toMatchObject({ approved: false });
  });

  function liveDelta(text: string, delta = text, type = 'text_delta', firstBlock?: string) {
    const message = {
      role: 'assistant', timestamp: 1_767_123_456_789,
      content: [
        { type: 'thinking', thinking: 'privado' },
        ...(firstBlock ? [{ type: 'text', text: firstBlock }] : []),
        { type: 'text', text },
      ],
    };
    return { message, assistantMessageEvent: { type, contentIndex: message.content.length - 1, delta, partial: message } };
  }

  it('coalesce snapshots por bloco, inclusive antes do opt-in, sem ler thinking, ferramentas ou subagente', async () => {
    vi.useFakeTimers();
    const start = Promise.withResolvers<Response>();
    const t = setup({ home: tmp.dir, answer: (c) => c.body?.event === 'agent_start' ? start.promise : undefined });
    const ctx = makeCtx();
    const snapshots = () => t.habblaud.of('/api/omp/events').map((c) => c.body).filter((b) => b?.event === 'live_text');
    try {
      t.fire('agent_start', ctx);
      t.fire('message_update', ctx, liveDelta('Bom'));
      t.fire('message_update', ctx, liveDelta('Bom dia', ' dia'));
      t.fire('message_update', ctx, liveDelta('Outro bloco', 'Outro bloco', 'text_delta', 'Bom dia'));
      t.fire('message_update', ctx, liveDelta('thinking', 'thinking', 'thinking_delta'));
      t.fire('message_update', ctx, liveDelta('tool', 'tool', 'toolcall_delta'));
      t.fire('message_update', makeCtx({ kind: 'sub' }), liveDelta('subagente'));
      await vi.advanceTimersByTimeAsync(200);
      expect(snapshots()).toEqual([]);
      start.resolve(Response.json({ ok: true, live: true }));
      await vi.advanceTimersByTimeAsync(150);
      expect(snapshots()).toEqual([
        expect.objectContaining({ sessionId: 'sess-1', streamId: '1767123456789:1', text: 'Bom dia' }),
        expect.objectContaining({ sessionId: 'sess-1', streamId: '1767123456789:2', text: 'Outro bloco' }),
      ]);
      t.fire('message_update', ctx, liveDelta('Outro bloco, tudo', ', tudo', 'text_delta', 'Bom dia'));
      t.fire('message_update', ctx, liveDelta('Outro bloco, tudo bem?', ' bem?', 'text_delta', 'Bom dia'));
      await vi.advanceTimersByTimeAsync(150);
      expect(snapshots().map((b) => b?.text)).toEqual(['Bom dia', 'Outro bloco', 'Outro bloco, tudo bem?']);
      t.fire('message_update', ctx, liveDelta('Outro bloco, tudo bem? Espero que sim.', ' Espero que sim.', 'text_delta', 'Bom dia'));
      t.fire('agent_end', ctx);
      await vi.advanceTimersByTimeAsync(150);
      expect(snapshots().map((b) => b?.text)).toEqual(['Bom dia', 'Outro bloco', 'Outro bloco, tudo bem?']);
    } finally {
      start.resolve(Response.json({ ok: true }));
      await t.fire('session_shutdown', ctx);
      vi.useRealTimers();
    }
  });

  it('sonda sem transmitir texto e envia o snapshot atual quando um leitor entra no meio do turno', async () => {
    vi.useFakeTimers();
    let live = false;
    const t = setup({ home: tmp.dir, answer: ({ body }) =>
      body?.event === 'agent_start' || body?.event === 'live_probe' || body?.event === 'live_text'
        ? { status: 200, json: { ok: true, live } } : undefined });
    const ctx = makeCtx();
    const events = () => t.habblaud.of('/api/omp/events').flatMap(({ body }) => body?.event === 'live_probe' || body?.event === 'live_text' ? [body] : []);
    try {
      t.fire('agent_start', ctx);
      t.fire('message_update', ctx, liveDelta('Bom'));
      await vi.advanceTimersByTimeAsync(1_999);
      expect(events()).toEqual([]);
      await vi.advanceTimersByTimeAsync(1);
      expect(events()).toEqual([{ event: 'live_probe', sessionId: 'sess-1', at: 1000 }]);
      t.fire('message_update', ctx, liveDelta('Bom dia ', ' dia '));
      live = true;
      await vi.advanceTimersByTimeAsync(2_150);
      expect(events().map(({ event, text }) => [event, text])).toEqual([
        ['live_probe', undefined], ['live_probe', undefined], ['live_text', 'Bom dia '],
      ]);

      live = false;
      t.fire('message_update', ctx, liveDelta('Bom dia para todos ', 'para todos '));
      await vi.advanceTimersByTimeAsync(150);
      t.fire('message_update', ctx, liveDelta('Bom dia para todos vocês ', 'vocês '));
      await vi.advanceTimersByTimeAsync(1_999);
      expect(events().at(-1)?.text).toBe('Bom dia para todos ');
      live = true;
      await vi.advanceTimersByTimeAsync(151);
      expect(events().slice(-2).map(({ event, text }) => [event, text])).toEqual([
        ['live_probe', undefined], ['live_text', 'Bom dia para todos vocês '],
      ]);
    } finally {
      await t.fire('session_shutdown', ctx);
      vi.useRealTimers();
    }
  });

  it.each(['no-reader', 'agent_end', 'session_switch'])('não transmite snapshots pendentes após %s', async (mode) => {
    vi.useFakeTimers();
    const start = Promise.withResolvers<Response>();
    const t = setup({ home: tmp.dir, answer: (c) => c.body?.event === 'agent_start' ? start.promise : undefined });
    const ctx = makeCtx();
    try {
      t.fire('agent_start', ctx);
      t.fire('message_update', ctx, liveDelta('pendente'));
      await vi.advanceTimersByTimeAsync(0);
      if (mode === 'agent_end') t.fire('agent_end', ctx);
      if (mode === 'session_switch') t.fire('session_switch', makeCtx({ id: 'sess-2' }));
      start.resolve(Response.json({ ok: true, live: mode !== 'no-reader' }));
      await vi.advanceTimersByTimeAsync(200);
      expect(t.habblaud.of('/api/omp/events').some((c) => c.body?.event === 'live_text')).toBe(false);
    } finally {
      start.resolve(Response.json({ ok: true }));
      await t.fire('session_shutdown', ctx);
      vi.useRealTimers();
    }
  });

  it('repassa as sugestões da próxima mensagem do omp; vazio limpa e subagente não manda', async () => {
    const t = setup({ home: tmp.dir });
    const ctx = makeCtx();
    t.fire('session_start', ctx, {});
    t.fire('composer_prediction', ctx, { choices: ['roda os testes', 42, 'faz o commit'] });
    t.fire('composer_prediction', makeCtx({ kind: 'sub', id: 'sub-1' }), { choices: ['não'] });
    t.fire('composer_prediction', ctx, { choices: [] });
    await t.fire('session_shutdown', ctx);
    const sent = t.habblaud.of('/api/omp/events').map((c) => c.body).filter((b) => b?.event === 'prediction');
    expect(sent.map((b) => b?.predictions)).toEqual([['roda os testes', 'faz o commit'], []]);
  });

  it('grava a sugestão do auto-prewalk depois do pedido do usuário; outros avisos e subagente ficam de fora', () => {
    const entries: Array<[string, unknown]> = [];
    const t = setup({ home: tmp.dir, pi: { appendEntry: (type, data) => void entries.push([type, data]) } });
    const ctx = makeCtx();
    t.fire('session_start', ctx, {});
    t.fire('session_notice', ctx, { level: 'info', message: 'Compactado', source: 'compaction' });
    t.fire('session_notice', makeCtx({ kind: 'sub', id: 'sub-1' }), { level: 'info', message: 'Auto-prewalk: prewalk 0.10', source: 'prewalk' });
    t.fire('message_start', ctx, { message: { role: 'assistant' } });
    t.fire('session_notice', ctx, { level: 'info', message: 'Auto-prewalk: primary (prewalk 0.17)', source: 'prewalk' });
    t.fire('message_start', ctx, { message: { role: 'user' } });
    expect(entries).toEqual([]);
    t.fire('message_start', ctx, { message: { role: 'assistant' } });
    t.fire('message_start', ctx, { message: { role: 'assistant' } });
    expect(entries).toEqual([[OMP_NOTICE_ENTRY, { text: 'Auto-prewalk: primary (prewalk 0.17)', level: 'info' }]]);
  });

  it('aviso de turno interrompido, sessão trocada ou pedido que não começou não vai para o pedido seguinte', () => {
    const entries: Array<[string, unknown]> = [];
    const t = setup({ home: tmp.dir, pi: { appendEntry: (type, data) => void entries.push([type, data]) } });
    const notice = { level: 'info', message: 'Auto-prewalk: prewalk 0.90', source: 'prewalk' };
    const assistant = { message: { role: 'assistant' } };
    const ctx = makeCtx();
    t.fire('session_start', ctx, {});
    t.fire('session_notice', ctx, notice);
    t.fire('agent_end', ctx);
    t.fire('message_start', ctx, assistant);
    t.fire('session_notice', ctx, notice);
    t.fire('input', ctx, { source: 'interactive', text: 'ok' });
    t.fire('message_start', ctx, assistant);
    t.fire('session_notice', ctx, notice);
    t.fire('session_switch', makeCtx({ id: 'b' }), { reason: 'new' });
    t.fire('message_start', makeCtx({ id: 'b' }), assistant);
    t.fire('session_notice', makeCtx({ id: 'b' }), notice);
    t.fire('message_start', ctx, assistant);
    expect(entries).toEqual([]);
  });

  it('subagente manda o próprio contexto nas bordas do turno, com o id do principal', async () => {
    const shared: Deps['shared'] = {};
    const main = setup({ home: tmp.dir, shared });
    const sub = setup({ home: tmp.dir, shared });
    const mainCtx = makeCtx({ context: { tokens: 120_000, contextWindow: 200_000 } });
    const context = { tokens: 50.5, contextWindow: 100_000 };
    const subCtx = makeCtx({ kind: 'sub', id: 'sub-1', context });
    const sessionFile = '/home/u/.omp/agent/sessions/x/2026_sess-1/Worker.jsonl';
    subCtx.sessionManager.getSessionFile = () => sessionFile;
    main.fire('session_start', mainCtx);
    main.fire('turn_end', mainCtx);
    sub.fire('turn_start', subCtx);
    context.tokens = 80;
    sub.fire('turn_end', subCtx);
    const unreadable = { ...subCtx, sessionManager: { ...subCtx.sessionManager, getSessionFile: () => { throw new Error('descartado'); } } };
    expect(() => sub.fire('turn_end', unreadable)).not.toThrow();
    await main.fire('session_shutdown', mainCtx);
    expect(main.habblaud.of('/api/omp/events').map((c) => c.body?.event)).toEqual(['session_start', 'session_shutdown']);
    await vi.waitFor(() => expect(sub.habblaud.calls.map((c) => c.body)).toEqual(
      [51, 80].map((tokens) => ({ event: 'sub_context', sessionId: 'sess-1', at: 1_000, sessionFile, context: { tokens, window: 100_000 } })),
    ));
  });

  it('sessão trocada dentro do processo: fecha a anterior e abre a nova', async () => {
    const t = setup({ home: tmp.dir });
    t.fire('session_start', makeCtx({ id: 'a' }));
    t.fire('agent_start', makeCtx({ id: 'b' }));
    await t.fire('session_shutdown', makeCtx({ id: 'b' }));
    expect(t.habblaud.of('/api/omp/events').map((c) => `${c.body?.event}:${c.body?.sessionId}`)).toEqual(['session_start:a', 'session_shutdown:a', 'session_start:b', 'agent_start:b', 'session_shutdown:b']);
  });

  it('/new (session_switch): anuncia a sessão nova na hora e a caixa de entrada passa a ser a dela', async () => {
    const t = setup({ home: tmp.dir });
    t.fire('session_start', makeCtx({ id: 'a' }));
    t.fire('session_switch', makeCtx({ id: 'b' }), { reason: 'new' });
    await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox').some((c) => c.body?.session === 'b')).toBe(true));
    await t.fire('session_shutdown', makeCtx({ id: 'b' }));
    expect(t.habblaud.of('/api/omp/events').map((c) => `${c.body?.event}:${c.body?.sessionId}`)).toEqual(['session_start:a', 'session_shutdown:a', 'session_start:b', 'session_shutdown:b']);
  });

  it('session_switch envia o vínculo da nova sessão sem reaproveitar o anterior', async () => {
    const t = setup({ home: tmp.dir });
    const a = makeCtx({ id: 'a' });
    const b = makeCtx({ id: 'b' });
    a.sessionManager.getProjectBinding = () => ({ state: 'bound', root: '/project-a' });
    b.sessionManager.getProjectBinding = () => ({ state: 'pending' });
    t.fire('session_start', a);
    t.fire('session_switch', b);
    await t.fire('session_shutdown', b);
    const starts = t.habblaud.of('/api/omp/events').filter((c) => c.body?.event === 'session_start');
    expect(starts.map((c) => c.body?.projectBinding)).toEqual([{ state: 'bound', root: '/project-a' }, { state: 'pending' }]);
    expect(a.confirms + b.confirms).toBe(0);
  });
});

describe('omp extension: mensagens', () => {
  let tmp: ReturnType<typeof tempDir>;
  beforeEach(() => (tmp = tempDir('habblaud-omp-ext-')));
  afterEach(() => {
    vi.useRealTimers();
    tmp.cleanup();
  });

  const inbox = (messages: unknown[]) => (c: Call) => (c.path === '/api/mod/inbox' ? { status: 200, json: { messages } } : undefined);

  it('documenta sem encerrar, inclusive para o pedido exato de clientes antigos em steer e followUp', async () => {
    const legacy = 'Documente o que fizemos nesta sessão e encerre a sessão quando terminar. Encerre somente pela ferramenta habblaud_encerrar; se ela não estiver disponível, mantenha a sessão aberta.';
    const prompt = 'Documente o que fizemos nesta sessão seguindo skill://documentar-para-encerrar. Mantenha a sessão aberta para eu encerrar manualmente.';
    const registerTool = vi.fn();
    const t = setup({
      home: tmp.dir,
      pi: { registerTool },
      answer: inbox([
        { id: 'a', text: legacy },
        { id: 'b', text: legacy, deliverAs: 'steer' },
        { id: 'c', text: prompt },
        { id: 'd', text: `${legacy} ` },
      ]),
    });
    const ctx = { ...makeCtx({ idle: false }), shutdown: vi.fn() };
    t.fire('session_start', ctx);
    await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
    expect(t.sent).toEqual([
      { text: prompt, options: { deliverAs: 'followUp' } },
      { text: prompt, options: { deliverAs: 'steer' } },
      { text: prompt, options: { deliverAs: 'followUp' } },
      { text: `${legacy} `, options: { deliverAs: 'followUp' } },
    ]);
    await t.fire('agent_end', ctx, { messages: [{ role: 'assistant', stopReason: 'stop' }] });
    expect(registerTool).not.toHaveBeenCalledWith(expect.objectContaining({ name: 'habblaud_encerrar' }));
    expect(ctx.shutdown).not.toHaveBeenCalled();
    await t.fire('session_shutdown', ctx);
  });

  it('agente livre: a primeira inicia o turno (sem deliverAs), as outras entram como continuação; um único ack', async () => {
    const t = setup({ home: tmp.dir, answer: inbox([{ id: 'm1', text: 'rode os testes' }, { id: 'm2', text: 'depois commite' }]) });
    const ctx = makeCtx({ idle: true });
    t.fire('session_start', ctx);
    await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
    await t.fire('session_shutdown', ctx);
    expect(t.sent).toEqual([{ text: 'rode os testes', options: undefined }, { text: 'depois commite', options: { deliverAs: 'followUp' } }]);
    expect(t.habblaud.of('/api/mod/inbox')[0].body).toEqual({ session: 'sess-1' });
    const acks = t.habblaud.of('/api/mod/inbox/ack');
    expect(acks).toHaveLength(1);
    expect(acks[0].body).toEqual({ session: 'sess-1', results: [{ id: 'm1', ok: true }, { id: 'm2', ok: true }] });
  });

  it('sessão trocada durante a busca: nada é entregue à nova e o ack da anterior diz que a conversa mudou', async () => {
    const SESSION_CHANGED = 'a conversa mudou (/new ou /resume) antes da entrega';
    let t: ReturnType<typeof setup> | undefined;
    const t0 = setup({
      home: tmp.dir,
      answer: (c) => {
        if (c.path !== '/api/mod/inbox' || c.body?.session !== 'a') return undefined;
        // /new chega enquanto a resposta da busca da sessão "a" está a caminho.
        t?.fire('session_switch', makeCtx({ id: 'b' }), { reason: 'new' });
        return { status: 200, json: { messages: [{ id: 'm1', text: 'oi' }, { id: 'k1', text: '', control: { model: 'x/y' } }] } };
      },
    });
    t = t0;
    t0.fire('session_start', makeCtx({ id: 'a' }));
    await vi.waitFor(() => expect(t0.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
    expect(t0.sent).toEqual([]);
    const ack = t0.habblaud.of('/api/mod/inbox/ack')[0].body;
    expect(ack?.session).toBe('a');
    expect(ack?.results).toEqual([
      { id: 'm1', ok: false, error: SESSION_CHANGED },
      { id: 'k1', ok: false, error: SESSION_CHANGED },
    ]);
    await t0.fire('session_shutdown', makeCtx({ id: 'b' }));
  });

  it('session_start leva a lista de modelos do omp (provedor/id), sem :batch, :free, :extended nem ~alias do OpenRouter', async () => {
    const t = setup({ home: tmp.dir });
    const ctx = makeCtx({ models: [{ provider: 'anthropic', id: 'a', cost: { input: 3, output: 15, cacheRead: 0.3 } }, { provider: 'openai', id: 'b', cost: { input: -1, output: 1 } }, { provider: 'openrouter', id: '~anthropic/claude-opus-latest' }, { provider: 'openrouter', id: 'anthropic/claude-opus-5.5:batch', cost: { input: 1, output: 1 } }, { provider: 'openrouter', id: 'deepseek/deepseek-v4:free' }, { provider: 'openrouter', id: 'anthropic/claude-opus-5.5' }] });
    t.fire('session_start', ctx);
    await vi.waitFor(() => expect(t.habblaud.of('/api/omp/events')).toHaveLength(1));
    await t.fire('session_shutdown', ctx);
    expect(t.habblaud.of('/api/omp/events')[0].body?.models).toEqual(['anthropic/a', 'openai/b', 'openrouter/anthropic/claude-opus-5.5']);
    // Só o `cost` válido dos ids da lista.
    expect(t.habblaud.of('/api/omp/events')[0].body?.prices).toEqual({ 'anthropic/a': { input: 3, output: 15 } });
  });

  it('corta a lista de modelos como o servidor, para os preços não recusarem o evento', async () => {
    const t = setup({ home: tmp.dir });
    const many = Array.from({ length: 1_005 }, (_, i) => ({ provider: 'p', id: `m${i}`, cost: { input: 1, output: 2 } }));
    const ctx = makeCtx({ models: [{ provider: 'p', id: 'x'.repeat(300), cost: { input: 1, output: 2 } }, ...many] });
    t.fire('session_start', ctx);
    await vi.waitFor(() => expect(t.habblaud.of('/api/omp/events')).toHaveLength(1));
    await t.fire('session_shutdown', ctx);
    const body = t.habblaud.of('/api/omp/events')[0].body!;
    expect(body.models).toHaveLength(1_000);
    expect(Object.keys(body.prices as object)).toHaveLength(1_000);
    expect(parseOmpEvent(body)).toBeDefined();
  });

  it('control: troca o modelo (resolve → setModel) e o raciocínio; desconhecido ou recusado vira falha com motivo', async () => {
    const setModel = vi.fn(async (m: unknown) => (m as { id: string }).id !== 'recusado');
    const setThinkingLevel = vi.fn();
    const t = setup({
      home: tmp.dir,
      pi: { setModel, setThinkingLevel },
      answer: inbox([
        { id: 'c1', text: '', control: { model: 'openai/b', thinking: 'high' } },
        { id: 'c2', text: '', control: { model: 'openai/nao-existe' } },
        { id: 'c3', text: '', control: { model: 'recusado', thinking: 'low' } },
        { id: 'c4', text: '', control: { thinking: 'off' } },
      ]),
    });
    const ctx = makeCtx({ models: [{ provider: 'anthropic', id: 'a' }, { provider: 'openai', id: 'b' }, { provider: 'openai', id: 'recusado' }] });
    t.fire('session_start', ctx);
    await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
    await t.fire('session_shutdown', ctx);
    expect(setModel.mock.calls.map((c) => (c[0] as { id: string }).id)).toEqual(['b', 'recusado']);
    expect(setThinkingLevel.mock.calls).toEqual([['high'], ['off']]);
    expect(t.sent).toEqual([]);
    expect(t.habblaud.of('/api/mod/inbox/ack')[0].body?.results).toEqual([
      { id: 'c1', ok: true },
      { id: 'c2', ok: false, error: 'modelo desconhecido' },
      { id: 'c3', ok: false, error: 'o omp recusou o modelo' },
      { id: 'c4', ok: true },
    ]);
  });

  it('HABBLAUD_OMP_MODELS: a gaveta só lista e só troca para os modelos liberados (provedor/id ou provedor/*)', async () => {
    const setModel = vi.fn(async (_m: unknown) => true);
    const t = setup({
      home: tmp.dir,
      env: { HABBLAUD_OMP_MODELS: 'anthropic/a, openai/*' },
      pi: { setModel },
      answer: inbox([
        { id: 'c1', text: '', control: { model: 'google/g' } },
        { id: 'c2', text: '', control: { model: 'openai/b' } },
      ]),
    });
    const ctx = makeCtx({ models: [{ provider: 'anthropic', id: 'a' }, { provider: 'anthropic', id: 'a2' }, { provider: 'openai', id: 'b' }, { provider: 'google', id: 'g' }] });
    t.fire('session_start', ctx);
    await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
    await t.fire('session_shutdown', ctx);
    expect(t.habblaud.of('/api/omp/events').find((c) => c.body?.event === 'session_start')?.body?.models).toEqual(['anthropic/a', 'openai/b']);
    expect(setModel.mock.calls.map((c) => (c[0] as { id: string }).id)).toEqual(['b']);
    expect(t.habblaud.of('/api/mod/inbox/ack')[0].body?.results).toEqual([
      { id: 'c1', ok: false, error: 'modelo não liberado' },
      { id: 'c2', ok: true },
    ]);
  });

  it('o batimento atualiza modelos e preços descobertos após o início da sessão', async () => {
    vi.useFakeTimers();
    const t = setup({ home: tmp.dir });
    const models = [{ provider: 'anthropic', id: 'a', cost: { input: 3, output: 15 } }];
    const ctx = makeCtx({ models });
    t.fire('session_start', ctx);
    models[0] = { provider: 'openai-codex', id: 'gpt-6.3-astra', cost: { input: 2, output: 10 } };
    await vi.advanceTimersByTimeAsync(10_500);
    const beat = t.habblaud.of('/api/omp/events').find((c) => c.body?.event === 'heartbeat')?.body;
    expect(beat?.models).toEqual(['openai-codex/gpt-6.3-astra']);
    expect(beat?.prices).toEqual({ 'openai-codex/gpt-6.3-astra': { input: 2, output: 10 } });
    await t.fire('session_shutdown', ctx);
  });

  it('o heartbeat lê o vínculo atual sem guardar o vínculo anterior', async () => {
    vi.useFakeTimers();
    const t = setup({ home: tmp.dir });
    const ctx = makeCtx();
    let binding: OmpContext['sessionManager']['getProjectBinding'] = () => ({ state: 'pending' });
    ctx.sessionManager.getProjectBinding = () => binding?.();
    t.fire('session_start', ctx);
    binding = () => ({ state: 'bound', root: '/project' });
    await vi.advanceTimersByTimeAsync(10_500);
    expect(t.habblaud.of('/api/omp/events').find((c) => c.body?.event === 'heartbeat')?.body?.projectBinding).toEqual({ state: 'bound', root: '/project' });
    await t.fire('session_shutdown', ctx);
  });

  it.each([['ana', 'ana'], ['Ana!', undefined]])('HABBLAUD_CAST %s acompanha início e batimento', async (cast, expected) => {
    vi.useFakeTimers();
    const t = setup({ home: tmp.dir, env: { HABBLAUD_CAST: cast } });
    const ctx = makeCtx();
    t.fire('session_start', ctx);
    await vi.advanceTimersByTimeAsync(10_500);
    const events = t.habblaud.of('/api/omp/events').map((c) => c.body);
    expect(events.find((e) => e?.event === 'session_start')?.cast).toBe(expected);
    expect(events.find((e) => e?.event === 'heartbeat')?.cast).toBe(expected);
    await t.fire('session_shutdown', ctx);
  });

  it('o batimento leva projeto e arquivo: um Habblaud reiniciado acha a sessão ainda sem mensagens', async () => {
    vi.useFakeTimers();
    const t = setup({ home: tmp.dir });
    const ctx = makeCtx();
    t.fire('session_start', ctx);
    await vi.advanceTimersByTimeAsync(10_500);
    const beat = t.habblaud.of('/api/omp/events').find((c) => c.body?.event === 'heartbeat')?.body;
    expect(beat?.cwd).toBe('/projetos/demo');
    expect(beat?.sessionFile).toBe('/home/u/.omp/agent/sessions/x/2026_sess-1.jsonl');
    await t.fire('session_shutdown', ctx);
  });

  it('o batimento e o agent_end levam o contexto (tokens e janela) de getContextUsage', async () => {
    vi.useFakeTimers();
    const t = setup({ home: tmp.dir });
    const ctx = makeCtx({ context: { tokens: 16_881.4, contextWindow: 1_000_000 } });
    t.fire('session_start', ctx);
    t.fire('agent_end', ctx);
    await vi.advanceTimersByTimeAsync(10_500);
    const events = t.habblaud.of('/api/omp/events').map((c) => c.body);
    expect(events.find((b) => b?.event === 'agent_end')?.context).toEqual({ tokens: 16_881, window: 1_000_000 });
    expect(events.find((b) => b?.event === 'heartbeat')?.context).toEqual({ tokens: 16_881, window: 1_000_000 });
    await t.fire('session_shutdown', ctx);
  });

  it('estima as partes do contexto ativo e só relê o ramo quando o leaf muda', async () => {
    vi.useFakeTimers();
    const t = setup({ home: tmp.dir });
    const usage = { tokens: 40, contextWindow: 200_000 };
    const ctx = makeCtx({ context: usage });
    let leaf = 'output';
    ctx.sessionManager.getLeafId = () => leaf;
    const branch = [
      { id: 'old', type: 'message', message: { role: 'user', content: 'z'.repeat(400) } },
      { id: 'kept', type: 'message', message: { role: 'developer', content: 'x'.repeat(16) } },
      { id: 'compact', type: 'compaction', firstKeptEntryId: 'kept', summary: 'y'.repeat(40) },
      { type: 'custom_message', content: [{ type: 'text', text: 'z'.repeat(8) }] },
      { type: 'message', message: { role: 'assistant', content: [
        { type: 'text', text: 'a'.repeat(8) },
        { type: 'thinking', thinking: 'b'.repeat(4) },
        { type: 'toolCall', name: 'read', arguments: {} },
      ] } },
      { type: 'message', message: { role: 'bashExecution', command: 'skip', output: 'z'.repeat(400), excludeFromContext: true } },
      { type: 'message', message: { role: 'toolResult', content: [{ type: 'text', text: 'c'.repeat(6) }] } },
    ];
    const getBranch = vi.fn(() => branch);
    ctx.sessionManager.getBranch = getBranch;
    t.fire('session_start', ctx);
    t.fire('agent_end', ctx);
    await vi.advanceTimersByTimeAsync(10_500);
    expect(getBranch).toHaveBeenCalledExactlyOnceWith('output');
    expect(t.habblaud.of('/api/omp/events').find((c) => c.body?.event === 'heartbeat')?.body?.context).toEqual({
      tokens: 40, window: 200_000, parts: { system: 28, user: 6, assistant: 2, thinking: 1, tools: 3 },
    });

    usage.tokens = 5;
    await vi.advanceTimersByTimeAsync(10_000);
    expect(getBranch).toHaveBeenCalledTimes(1);
    expect(t.habblaud.of('/api/omp/events').filter((c) => c.body?.event === 'heartbeat').at(-1)?.body?.context).toEqual({
      tokens: 5, window: 200_000, parts: { system: 2, user: 3, assistant: 0, thinking: 0, tools: 0 },
    });

    leaf = 'broken';
    getBranch.mockImplementationOnce(() => { throw new Error('descartado'); });
    t.fire('agent_end', ctx);
    await t.fire('session_shutdown', ctx);
    expect(getBranch).toHaveBeenLastCalledWith('broken');
    expect(t.habblaud.of('/api/omp/events').filter((c) => c.body?.event === 'agent_end').at(-1)?.body?.context).toEqual({
      tokens: 5, window: 200_000,
    });
  });

  it('com o /context do omp, o sistema fica com o que ele mede e as mensagens dividem o resto do total real', async () => {
    vi.useFakeTimers();
    const t = setup({ home: tmp.dir });
    // Total real bem acima de caracteres/4: antes, a diferença toda ia para o sistema.
    const ctx = makeCtx({ context: { tokens: 1_000, contextWindow: 200_000 } });
    ctx.sessionManager.getLeafId = () => 'leaf';
    ctx.sessionManager.getBranch = () => [
      { type: 'message', message: { role: 'user', content: 'u'.repeat(100) } },
      { type: 'message', message: { role: 'toolResult', content: 'c'.repeat(300) } },
    ];
    const getContextBreakdown = vi.fn(async () => ({ categories: [
      { id: 'systemPrompt', tokens: 150 }, { id: 'systemTools', tokens: 50 }, { id: 'messages', tokens: 999 },
    ] }));
    ctx.getContextBreakdown = getContextBreakdown;
    ctx.getSystemPrompt = () => ['prompt'];
    t.fire('session_start', ctx);
    await vi.advanceTimersByTimeAsync(10_500);
    await vi.advanceTimersByTimeAsync(10_000);
    const last = () => t.habblaud.of('/api/omp/events').filter((c) => c.body?.event === 'heartbeat').at(-1)?.body?.context as { parts?: Record<string, number> } | undefined;
    expect(last()?.parts).toEqual({ system: 200, user: 200, assistant: 0, thinking: 0, tools: 600 });
    expect(getContextBreakdown).toHaveBeenCalledTimes(1);
    await t.fire('session_shutdown', ctx);
  });

  it('os quadros do snapcompact contam como sistema, não como as mensagens que vieram depois', async () => {
    vi.useFakeTimers();
    const t = setup({ home: tmp.dir });
    const ctx = makeCtx({ context: { tokens: 1_000, contextWindow: 200_000 } });
    ctx.sessionManager.getLeafId = () => 'leaf';
    ctx.sessionManager.getBranch = () => [
      { id: 'old', type: 'message', message: { role: 'toolResult', content: 'o'.repeat(5_000) } },
      { id: 'kept', type: 'message', message: { role: 'user', content: 'u'.repeat(100) } },
      { id: 'c', type: 'compaction', firstKeptEntryId: 'kept', summary: 's'.repeat(100), preserveData: { snapcompact: { totalChars: 500 } } },
      { type: 'message', message: { role: 'toolResult', content: 'c'.repeat(300) } },
    ];
    ctx.getContextBreakdown = async () => ({ categories: [{ id: 'systemPrompt', tokens: 200 }, { id: 'messages', tokens: 800 }] });
    t.fire('session_start', ctx);
    await vi.advanceTimersByTimeAsync(10_500);
    await vi.advanceTimersByTimeAsync(10_000);
    const last = () => t.habblaud.of('/api/omp/events').filter((c) => c.body?.event === 'heartbeat').at(-1)?.body?.context as { parts?: Record<string, number> } | undefined;
    expect(last()?.parts).toEqual({ system: 680, user: 80, assistant: 0, thinking: 0, tools: 240 });
    await t.fire('session_shutdown', ctx);
  });

  it('as partes do contexto seguem o ramo do modelo, que o /shake reescreve sem mudar o leaf', async () => {
    vi.useFakeTimers();
    const t = setup({ home: tmp.dir });
    const ctx = makeCtx({ context: { tokens: 10, contextWindow: 200_000 } });
    ctx.sessionManager.getLeafId = () => 'leaf';
    const getBranch = vi.fn(() => [{ type: 'message', message: { role: 'toolResult', content: 'c'.repeat(400) } }]);
    ctx.sessionManager.getBranch = getBranch;
    let view = [{ type: 'message', message: { role: 'toolResult', content: 'c'.repeat(400) } }];
    const manager = ctx.sessionManager as typeof ctx.sessionManager & { bodyRevision: number; getModelBranchView: () => typeof view };
    manager.bodyRevision = 1;
    manager.getModelBranchView = () => view;
    t.fire('session_start', ctx);
    await vi.advanceTimersByTimeAsync(10_500);
    const last = () => t.habblaud.of('/api/omp/events').filter((c) => c.body?.event === 'heartbeat').at(-1)?.body?.context as { parts?: Record<string, number> } | undefined;
    expect(last()?.parts?.tools).toBe(10);

    // /shake: o resultado vira uma referência curta e o texto do usuário passa a pesar mais.
    view = [{ type: 'message', message: { role: 'user', content: 'u'.repeat(400) } }, { type: 'message', message: { role: 'toolResult', content: '[shaken]' } }];
    manager.bodyRevision = 2;
    await vi.advanceTimersByTimeAsync(10_000);
    expect(last()?.parts).toEqual({ system: 0, user: 10, assistant: 0, thinking: 0, tools: 0 });
    expect(getBranch).not.toHaveBeenCalled();
    await t.fire('session_shutdown', ctx);
  });

  it('sugere argumentos sem executar, preserva espaços e descarta linhas que trocam o comando', async () => {
    const ctx = makeCtx({ tui: true });
    ctx.ui.getBuiltinSlashCommands = () => [{ name: 'mcp' }];
    ctx.ui.submitSlashCommand = vi.fn(() => true);
    const item = { label: 'docs', description: 'Documentação', text: '/mcp test docs ' };
    ctx.ui.completeSlashArguments = vi.fn(async () => ({
      hint: '<servidor>', items: [item, { ...item, text: '/exit ' }, { ...item, text: '/mcp test\n/exit' }],
    }));
    const t = setup({
      home: tmp.dir,
      answer: c => c.path === '/api/mod/inbox' && c.body?.completions === true ?
        { status: 200, json: { messages: [], completion: { id: 'q1', slash: '/mcp test ' } } } : undefined,
    });
    t.fire('session_start', ctx);
    await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack').length).toBeGreaterThan(0));
    await t.fire('session_shutdown', ctx);
    expect(ctx.ui.completeSlashArguments).toHaveBeenCalledWith('/mcp test ');
    expect(t.habblaud.of('/api/mod/inbox/ack')[0].body).toEqual({
      session: 'sess-1', results: [], completion: { id: 'q1', items: [item], hint: '<servidor>' },
    });
    expect(ctx.ui.submitSlashCommand).not.toHaveBeenCalled();
    expect(t.sent).toEqual([]);
  });

  it('publica comandos da TUI e extensões e entrega a linha sem enviar ao modelo ou simular Enter', async () => {
    const ctx = makeCtx({ tui: true, id: '01a20000-0000-7000-8000-000000000002' });
    ctx.ui.getBuiltinSlashCommands = () => [{ name: 'compact', description: 'Reduzir\ncontexto' }];
    const submit = vi.fn(() => true);
    ctx.ui.submitSlashCommand = submit;
    const lines = ['/compact manter  datas', '/equipe arg', '/meu-prompt', '/removido', '/equipe\n/new', '/skill:beta'];
    const t = setup({
      home: tmp.dir,
      pi: { getCommands: () => [
        { source: 'extension', name: 'equipe' }, { source: 'prompt', name: 'meu-prompt' },
        { source: 'extension', name: 'compact' }, { source: 'skill', name: 'skill:beta' },
      ] },
      answer: inbox(lines.map((slash, i) => ({ id: String(i), text: '', control: { slash } }))),
    });
    t.fire('session_start', ctx);
    await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
    await t.fire('session_shutdown', ctx);
    const catalog = t.habblaud.of('/api/omp/events').find(c => c.body?.event === 'skills_catalog')?.body;
    expect(catalog?.commands).toEqual([{ name: 'compact', description: 'Reduzir contexto' }, { name: 'equipe' }, { name: 'meu-prompt' }]);
    expect(catalog?.skills).toEqual([{ name: 'beta' }]);
    expect(submit.mock.calls).toEqual(lines.slice(0, 3).map(line => [line]));
    expect(t.enters()).toBe(0);
    expect(t.sent).toEqual([]);
    expect(t.habblaud.of('/api/mod/inbox/ack')[0].body?.results).toMatchObject(lines.map((_, i) => ({ ok: i < 3 })));
  });

  it('comando: digita no editor e aperta Enter só com a tela do omp, o agente livre e o editor vazio', async () => {
    const cases: Array<[CtxOpts, { ok: boolean; error?: string }, number]> = [
      [{ tui: true }, { ok: true }, 1],
      [{ tui: true, idle: false }, { ok: false, error: 'o agente está trabalhando: espere o turno acabar' }, 0],
      [{ tui: true, editor: 'rascunho' }, { ok: false, error: 'há texto no editor do omp: envie ou apague antes' }, 0],
      [{}, { ok: false, error: 'só funciona com a tela do omp aberta no terminal' }, 0],
    ];
    for (const [opts, result, enters] of cases) {
      const t = setup({ home: tmp.dir, answer: inbox([{ id: 'k1', text: '', control: { command: 'new' } }]) });
      const ctx = makeCtx(opts);
      t.fire('session_start', ctx);
      await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
      await t.fire('session_shutdown', ctx);
      expect(t.habblaud.of('/api/mod/inbox/ack')[0].body?.results, JSON.stringify(opts)).toEqual([{ id: 'k1', ...result }]);
      expect(t.enters()).toBe(enters);
      expect(ctx.editor).toBe(result.ok ? '/new' : (opts.editor ?? ''));
      expect(t.sent).toEqual([]);
    }
  });

  it('/shake: digita /shake elide e, depois que o omp o aceita, /shake thinking', async () => {
    for (const accepts of [true, false]) {
      const typed: string[] = [];
      const ctx = makeCtx({ tui: true });
      // Enter registra o que estava no editor; o omp aceita o comando = tira o texto do editor.
      const onEnter = () => {
        typed.push(ctx.editor);
        if (accepts) ctx.editor = '';
      };
      const t = setup({ home: tmp.dir, answer: inbox([{ id: 'k1', text: '', control: { command: 'shake' } }]), onEnter });
      t.fire('session_start', ctx);
      await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1), { timeout: 6_000 });
      await t.fire('session_shutdown', ctx);
      const result = accepts ? { ok: true } : { ok: false, error: 'o omp não aceitou /shake elide' };
      expect(t.habblaud.of('/api/mod/inbox/ack')[0].body?.results).toEqual([{ id: 'k1', ...result }]);
      expect(typed).toEqual(accepts ? ['/shake elide', '/shake thinking'] : ['/shake elide']);
    }
  }, 12_000);

  it('/advisor: digita /advisor on', async () => {
    const typed: string[] = [];
    const ctx = makeCtx({ tui: true });
    const onEnter = () => {
      typed.push(ctx.editor);
      ctx.editor = '';
    };
    const t = setup({ home: tmp.dir, answer: inbox([{ id: 'k1', text: '', control: { command: 'advisorOn' } }]), onEnter });
    t.fire('session_start', ctx);
    await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1), { timeout: 6_000 });
    await t.fire('session_shutdown', ctx);
    expect(t.habblaud.of('/api/mod/inbox/ack')[0].body?.results).toEqual([{ id: 'k1', ok: true }]);
    expect(typed).toEqual(['/advisor on']);
  }, 12_000);

  it('comando desconhecido (fora de OMP_COMMANDS) não toca no editor', async () => {
    const t = setup({ home: tmp.dir, answer: inbox([{ id: 'k1', text: '', control: { command: 'toString' } }]) });
    const ctx = makeCtx({ tui: true });
    t.fire('session_start', ctx);
    await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
    await t.fire('session_shutdown', ctx);
    expect(t.habblaud.of('/api/mod/inbox/ack')[0].body?.results).toEqual([{ id: 'k1', ok: false, error: 'comando desconhecido' }]);
    expect(t.enters()).toBe(0);
  });

  it('/resume: digita /resume <id> como os comandos; id fora do formato não toca no editor', async () => {
    const sid = '01a16fee-0081-72fb-92bb-4f93eb8f50da';
    for (const [resume, result] of [
      [sid, { ok: true }],
      ['../x; rm', { ok: false, error: 'id de sessão inválido' }],
    ] as const) {
      const t = setup({ home: tmp.dir, answer: inbox([{ id: 'k1', text: '', control: { resume } }]) });
      const ctx = makeCtx({ tui: true });
      t.fire('session_start', ctx);
      await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
      await t.fire('session_shutdown', ctx);
      expect(t.habblaud.of('/api/mod/inbox/ack')[0].body?.results).toEqual([{ id: 'k1', ...result }]);
      expect(ctx.editor).toBe(result.ok ? `/resume ${sid}` : '');
      expect(t.enters()).toBe(result.ok ? 1 : 0);
    }
  });

  it('STOP: interrompe o turno com ctx.abort só com o agente trabalhando', async () => {
    const cases: Array<[{ idle: boolean; abort: boolean }, { ok: boolean; error?: string }, number]> = [
      [{ idle: false, abort: true }, { ok: true }, 1],
      [{ idle: true, abort: true }, { ok: false, error: 'o agente já está parado' }, 0],
      [{ idle: false, abort: false }, { ok: false, error: 'este omp não interrompe o turno pela extensão' }, 0],
    ];
    for (const [opts, result, aborts] of cases) {
      let calls = 0;
      const t = setup({ home: tmp.dir, answer: inbox([{ id: 'k1', text: '', control: { stop: true } }]) });
      const ctx: OmpContext = { ...makeCtx({ idle: opts.idle }), ...(opts.abort ? { abort: () => void calls++ } : {}) };
      t.fire('session_start', ctx);
      await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
      await t.fire('session_shutdown', ctx);
      expect(t.habblaud.of('/api/mod/inbox/ack')[0].body?.results, JSON.stringify(opts)).toEqual([{ id: 'k1', ...result }]);
      expect(calls).toBe(aborts);
      expect(t.sent).toEqual([]);
    }
  });

  it('agente ocupado: tudo como continuação, sem interromper', async () => {
    const t = setup({ home: tmp.dir, answer: inbox([{ id: 'm1', text: 'oi' }]) });
    const ctx = makeCtx({ idle: false });
    t.fire('session_start', ctx);
    await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
    await t.fire('session_shutdown', ctx);
    expect(t.sent).toEqual([{ text: 'oi', options: { deliverAs: 'followUp' } }]);
  });

  it.each(['aside', 'followUp', 'steer'] as const)('modo %s inicia turno livre sem opções e é aplicado quando ocupado', async (mode) => {
    for (const idle of [true, false]) {
      const abort = vi.fn();
      const t = setup({ home: tmp.dir, answer: inbox([{ id: 'm1', text: 'oi', deliverAs: mode }]) });
      const ctx = { ...makeCtx({ idle }), abort };
      t.fire('session_start', ctx);
      await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
      await t.fire('session_shutdown', ctx);
      expect(t.sent).toEqual([{ text: 'oi', options: idle ? undefined : { deliverAs: mode } }]);
      expect(t.habblaud.of('/api/mod/inbox/ack')[0].body?.results).toEqual([{ id: 'm1', ok: true }]);
      expect(abort).not.toHaveBeenCalled();
    }
  });

  it('lote misto rejeita modos inválidos e entrega os seguintes com seus modos', async () => {
    const t = setup({ home: tmp.dir, answer: inbox([
      { id: 'bad1', text: 'inválido', deliverAs: null },
      { id: 'm1', text: 'primeira', deliverAs: 'steer' },
      { id: 'bad2', text: 'inválido', deliverAs: 'outro' },
      { id: 'm2', text: 'segunda', deliverAs: 'aside' },
      { id: 'm3', text: 'terceira' },
      { id: 'm4', text: 'quarta', deliverAs: 'steer' },
    ]) });
    const ctx = makeCtx();
    t.fire('session_start', ctx);
    await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
    await t.fire('session_shutdown', ctx);
    expect(t.sent).toEqual([
      { text: 'primeira', options: undefined },
      { text: 'segunda', options: { deliverAs: 'aside' } },
      { text: 'terceira', options: { deliverAs: 'followUp' } },
      { text: 'quarta', options: { deliverAs: 'steer' } },
    ]);
    expect(t.habblaud.of('/api/mod/inbox/ack')[0].body?.results).toEqual([
      { id: 'bad1', ok: false, error: 'modo de entrega inválido' },
      { id: 'm1', ok: true },
      { id: 'bad2', ok: false, error: 'modo de entrega inválido' },
      { id: 'm2', ok: true },
      { id: 'm3', ok: true },
      { id: 'm4', ok: true },
    ]);
  });

  it('texto vazio e erro na entrega viram falha com motivo; as outras seguem', async () => {
    const handlers = new Map<string, Handler>();
    const pi: OmpApi = {
      on: (e, h) => void handlers.set(e, h),
      sendUserMessage: (text) => {
        if (text === 'boom') throw new Error('sessão\nfechada');
      },
    };
    const habblaud = fakeHabblaud(inbox([{ id: 'm1', text: '  ' }, { id: 'm2', text: 'boom' }, { id: 'm3', text: 'ok' }]));
    create(pi, { env: {}, home: tmp.dir, fetch: habblaud.fetchImpl, now: () => 1, shared: {} });
    const ctx = makeCtx();
    await handlers.get('session_start')?.({}, ctx);
    await vi.waitFor(() => expect(habblaud.of('/api/mod/inbox/ack')).toHaveLength(1));
    await handlers.get('session_shutdown')?.({}, ctx);
    expect(habblaud.of('/api/mod/inbox/ack')[0].body?.results).toEqual([
      { id: 'm1', ok: false, error: 'mensagem vazia' },
      { id: 'm2', ok: false, error: 'sessão fechada' },
      { id: 'm3', ok: true },
    ]);
  });

  it('403 (mensagens desligadas) ou fora do ar: nada é entregue e a próxima pergunta só vem depois de 30 s', async () => {
    vi.useFakeTimers();
    for (const answer of [() => ({ status: 403, json: { error: 'x' } }), () => 'down' as const]) {
      const t = setup({ home: tmp.dir, answer: (c) => (c.path === '/api/mod/inbox' ? answer() : undefined) });
      const ctx = makeCtx();
      t.fire('session_start', ctx);
      await vi.advanceTimersByTimeAsync(29_000);
      expect(t.habblaud.of('/api/mod/inbox')).toHaveLength(1);
      await vi.advanceTimersByTimeAsync(1_000);
      expect(t.habblaud.of('/api/mod/inbox')).toHaveLength(2);
      expect(t.sent).toEqual([]);
      await t.fire('session_shutdown', ctx);
    }
  });

  describe('ack da caixa de entrada', () => {
    /** Caixa que entrega o lote uma vez só; `ack` responde pelo que o teste pedir (undefined = 200). */
    function once(ack: () => { status: number; json: unknown } | 'down' | undefined) {
      let delivered = false;
      return (c: Call) => {
        if (c.path === '/api/mod/inbox') {
          const messages = delivered ? [] : [{ id: 'm1', text: 'oi' }];
          delivered = true;
          return { status: 200, json: { messages } };
        }
        return c.path === '/api/mod/inbox/ack' ? ack() : undefined;
      };
    }

    it('ack perdido é repetido com o mesmo corpo até chegar', async () => {
      vi.useFakeTimers();
      let n = 0;
      const t = setup({ home: tmp.dir, answer: once(() => (++n <= 2 ? 'down' : undefined)) });
      const ctx = makeCtx();
      t.fire('session_start', ctx);
      await vi.advanceTimersByTimeAsync(2_000);
      const acks = t.habblaud.of('/api/mod/inbox/ack');
      expect(acks).toHaveLength(3);
      for (const a of acks) expect(a.body).toEqual({ session: 'sess-1', results: [{ id: 'm1', ok: true }] });
      expect(t.sent).toHaveLength(1);
      await vi.advanceTimersByTimeAsync(20_000);
      expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(3);
      await t.fire('session_shutdown', ctx);
    });

    it('ack que o servidor recusou com 4xx não é repetido', async () => {
      vi.useFakeTimers();
      const t = setup({ home: tmp.dir, answer: once(() => ({ status: 400, json: {} })) });
      const ctx = makeCtx();
      t.fire('session_start', ctx);
      await vi.advanceTimersByTimeAsync(10_000);
      expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1);
      await t.fire('session_shutdown', ctx);
    });

    it('ack que nunca chega para depois de 4 tentativas (1 + ACK_RETRY_MS) e a caixa de entrada segue funcionando', async () => {
      vi.useFakeTimers();
      const t = setup({ home: tmp.dir, answer: once(() => ({ status: 503, json: {} })) });
      const ctx = makeCtx();
      t.fire('session_start', ctx);
      await vi.advanceTimersByTimeAsync(10_000);
      expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(4);
      expect(t.habblaud.of('/api/mod/inbox').length).toBeGreaterThanOrEqual(2);
      await t.fire('session_shutdown', ctx);
    });

    it('encerrar a sessão no meio das repetições para de repetir', async () => {
      vi.useFakeTimers();
      const t = setup({ home: tmp.dir, answer: once(() => 'down') });
      const ctx = makeCtx();
      t.fire('session_start', ctx);
      await vi.advanceTimersByTimeAsync(10);
      expect(t.habblaud.of('/api/mod/inbox/ack')).toHaveLength(1);
      await t.fire('session_shutdown', ctx);
      await vi.advanceTimersByTimeAsync(10_000);
      expect(t.habblaud.of('/api/mod/inbox/ack').length).toBeLessThanOrEqual(2);
    });
  });
});

describe('omp extension: modo de decisão', () => {
  let tmp: ReturnType<typeof tempDir>;
  beforeEach(() => (tmp = tempDir('habblaud-omp-ext-')));
  afterEach(() => {
    vi.useRealTimers();
    tmp.cleanup();
  });

  const ENV = { HABBLAUD_OMP_PERMISSOES: '1' };
  const call = (t: ReturnType<typeof setup>, ctx: OmpContext, toolName = 'bash') => t.fire('tool_call', ctx, { toolName, toolCallId: 'c1', input: { command: 'rm -rf x' } }) as Promise<unknown>;
  it('leitura nunca registra pedido; sem o modo ligado nem existe handler de tool_call', async () => {
    const t = setup({ home: tmp.dir, env: ENV });
    expect(await call(t, makeCtx(), 'read')).toBeUndefined();
    expect(t.habblaud.of('/api/permissions')).toHaveLength(0);
  });

  it.each(['allow', 'deny'] as const)('encaminha aprovação de cfg:// e devolve %s sem o modo de decisão', async (behavior) => {
    const listeners = new Map<string, (data: unknown) => void>();
    const t = setup({
      home: tmp.dir,
      shared: { mainSessionId: 'sess-1' },
      pi: { events: { on: (channel, handler) => listeners.set(channel, handler) } },
      answer: (c) => c.path === '/api/permissions' ? { status: 201, json: { id: 'p1' } }
        : c.path.endsWith('/wait') ? { status: 200, json: { status: 'decided', behavior } } : undefined,
    });
    const decisions: boolean[] = [];
    await listeners.get('cfg:approval')?.({
      sessionId: 'sess-1', cwd: '/projetos/demo', signal: new AbortController().signal,
      request: { path: 'prewalk.auto', previous: '"off"', value: '"suggest"', save: true },
      respond: (allowed: boolean) => decisions.push(allowed),
    });
    expect(t.habblaud.of('/api/permissions')[0].body).toMatchObject({
      session_id: 'sess-1', tool_name: 'Configuração OMP',
      tool_input: { title: 'Salvar prewalk.auto', anterior: '"off"', novo: '"suggest"' },
    });
    expect(decisions).toEqual([behavior === 'allow']);
  });

  it.each([
    ['expirado', { status: 200, json: { status: 'released', reason: 'expired' } }],
    ['solto', { status: 200, json: { status: 'released', reason: 'gone' } }],
    ['desconhecido (404)', { status: 404, json: {} }],
  ] as const)('cartão de cfg:// %s recusa a mudança em vez de deixar o diálogo do terminal esperando', async (_caso, wait) => {
    const listeners = new Map<string, (data: unknown) => void>();
    setup({
      home: tmp.dir,
      shared: { mainSessionId: 'sess-1' },
      pi: { events: { on: (channel, handler) => listeners.set(channel, handler) } },
      answer: (c) => c.path === '/api/permissions' ? { status: 201, json: { id: 'p1' } } : c.path.endsWith('/wait') ? wait : undefined,
    });
    const decisions: boolean[] = [];
    await listeners.get('cfg:approval')?.({
      sessionId: 'sess-1', cwd: '/projetos/demo', signal: new AbortController().signal,
      request: { path: 'prewalk.auto', previous: '"off"', value: '"suggest"', save: true },
      respond: (allowed: boolean) => decisions.push(allowed),
    });
    expect(decisions).toEqual([false]);
  });

  it('cfg:// decidido no terminal (sinal abortado) não responde de novo', async () => {
    const listeners = new Map<string, (data: unknown) => void>();
    const t = setup({
      home: tmp.dir,
      shared: { mainSessionId: 'sess-1' },
      pi: { events: { on: (channel, handler) => listeners.set(channel, handler) } },
      answer: (c) => c.path === '/api/permissions' ? { status: 201, json: { id: 'p1' } } : c.path.endsWith('/wait') ? 'hang' : undefined,
    });
    const ac = new AbortController();
    const decisions: boolean[] = [];
    const done = listeners.get('cfg:approval')?.({
      sessionId: 'sess-1', cwd: '/projetos/demo', signal: ac.signal,
      request: { path: 'prewalk.auto', previous: '"off"', value: '"suggest"', save: true },
      respond: (allowed: boolean) => decisions.push(allowed),
    });
    await vi.waitFor(() => expect(t.habblaud.calls.some((c) => c.path.endsWith('/wait'))).toBe(true));
    ac.abort();
    await done;
    expect(decisions).toEqual([]);
  });

  it('recusa no Habblaud: bloqueia com o motivo escrito (ou "recusado no Habblaud"), o diálogo é cancelado', async () => {
    for (const [message, reason] of [['não apague essa pasta', 'não apague essa pasta'], [undefined, 'recusado no Habblaud']] as const) {
      const t = setup({
        home: tmp.dir,
        env: ENV,
        answer: (c) => (c.path === '/api/permissions' ? { status: 201, json: { id: 'p1', expiresAt: 1 } } : c.path.endsWith('/wait') ? { status: 200, json: { status: 'decided', behavior: 'deny', ...(message ? { message } : {}) } } : undefined),
      });
      const ctx = makeCtx({ hasUI: true });
      expect(await call(t, ctx)).toEqual({ block: true, reason });
      expect(ctx.aborted).toBe(true);
      expect(t.habblaud.of('/api/permissions')[0].body).toMatchObject({ provider: 'omp', session_id: 'sess-1', tool_name: 'bash', tool_input: { command: 'rm -rf x' }, cwd: '/projetos/demo', timeout_ms: DECISION_UI_MS });
      expect(t.habblaud.of('/api/permissions/p1/decision')).toHaveLength(0);
    }
  });

  it('permitido no Habblaud: a ferramenta segue e o diálogo fecha', async () => {
    const t = setup({ home: tmp.dir, env: ENV, answer: (c) => (c.path === '/api/permissions' ? { status: 201, json: { id: 'p1' } } : c.path.endsWith('/wait') ? { status: 200, json: { status: 'decided', behavior: 'allow' } } : undefined) });
    const ctx = makeCtx({ hasUI: true });
    expect(await call(t, ctx)).toBeUndefined();
    expect(ctx.aborted).toBe(true);
  });

  it('respondido no terminal primeiro: retira o pedido ({behavior: terminal}); recusa = "recusado no terminal"', async () => {
    for (const allow of [false, true]) {
      const t = setup({ home: tmp.dir, env: ENV, answer: (c) => (c.path === '/api/permissions' ? { status: 201, json: { id: 'p1' } } : c.path.endsWith('/wait') ? 'hang' : undefined) });
      const ctx = makeCtx({ hasUI: true, confirm: async () => allow });
      expect(await call(t, ctx)).toEqual(allow ? undefined : { block: true, reason: 'recusado no terminal' });
      expect(t.habblaud.of('/api/permissions/p1/decision')).toHaveLength(1);
      expect(t.habblaud.of('/api/permissions/p1/decision')[0].body).toEqual({ behavior: 'terminal' });
    }
  });

  it('sem UI e sem resposta: recusa "sem resposta a tempo" antes do prazo do omp, com timeout_ms = prazo − 3 s', async () => {
    const t = setup({ home: tmp.dir, env: { ...ENV, HABBLAUD_OMP_TIMEOUT_MS: '4000' }, answer: (c) => (c.path === '/api/permissions' ? { status: 201, json: { id: 'p1' } } : c.path.endsWith('/wait') ? 'hang' : undefined) });
    vi.useFakeTimers();
    const result = call(t, makeCtx({ hasUI: false }));
    await vi.advanceTimersByTimeAsync(999);
    let settled = false;
    void result.then(() => (settled = true));
    await vi.advanceTimersByTimeAsync(0);
    expect(settled).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    expect(await result).toEqual({ block: true, reason: 'sem resposta a tempo' });
    expect(t.habblaud.of('/api/permissions')[0].body?.timeout_ms).toBe(1_000);
  });

  it('Habblaud fora do ar (ou sem aceitar em 2 s): sem UI recusa "Habblaud fora do ar"; com UI só o diálogo decide', async () => {
    const down = setup({ home: tmp.dir, env: ENV, answer: (c) => (c.path === '/api/permissions' ? 'down' : undefined) });
    expect(await call(down, makeCtx({ hasUI: false }))).toEqual({ block: true, reason: 'Habblaud fora do ar' });
    const withUI = setup({ home: tmp.dir, env: ENV, answer: (c) => (c.path === '/api/permissions' ? 'down' : undefined) });
    expect(await call(withUI, makeCtx({ hasUI: true, confirm: async () => true }))).toBeUndefined();
    expect(withUI.habblaud.of('/api/permissions/p1/decision')).toHaveLength(0);
  });

  it('{skip} (ninguém olhando): sem UI recusa com o motivo; com UI só o diálogo', async () => {
    const answer = (c: Call) => (c.path === '/api/permissions' ? { status: 200, json: { skip: 'no-viewers' } } : undefined);
    const noUI = setup({ home: tmp.dir, env: ENV, answer });
    expect(await call(noUI, makeCtx({ hasUI: false }))).toEqual({ block: true, reason: expect.stringContaining('no-viewers') });
    const ui = setup({ home: tmp.dir, env: ENV, answer });
    expect(await call(ui, makeCtx({ hasUI: true, confirm: async () => false }))).toEqual({ block: true, reason: 'recusado no terminal' });
  });

  it('subagente: passa pelo modo no nome da sessão principal', async () => {
    const t = setup({ home: tmp.dir, env: ENV, answer: (c) => (c.path === '/api/permissions' ? { status: 201, json: { id: 'p1' } } : c.path.endsWith('/wait') ? { status: 200, json: { status: 'decided', behavior: 'allow' } } : undefined) });
    t.fire('session_start', makeCtx({ id: 'principal' }));
    expect(await call(t, makeCtx({ kind: 'sub', id: 'sub-9' }))).toBeUndefined();
    expect(t.habblaud.of('/api/permissions')[0].body?.session_id).toBe('principal');
  });

  it('aviso único quando o omp também pergunta (modo diferente de yolo)', () => {
    const t = setup({ home: tmp.dir, env: ENV });
    const ctx = makeCtx({ hasUI: true });
    t.fire('tool_approval_requested', ctx, { toolName: 'bash', approvalMode: 'always-ask' });
    t.fire('tool_approval_requested', ctx, { toolName: 'edit', approvalMode: 'write' });
    expect(ctx.notices).toHaveLength(1);
    expect(ctx.notices[0]).toMatch(/yolo/);
    const yolo = makeCtx({ hasUI: true, id: 'outra' });
    t.fire('tool_approval_requested', yolo, { toolName: 'bash', approvalMode: 'yolo' });
    expect(yolo.notices).toHaveLength(0);
    // sem o modo ligado, nenhum aviso
    const off = setup({ home: tmp.dir });
    const c2 = makeCtx({ hasUI: true });
    off.fire('tool_approval_requested', c2, { toolName: 'bash', approvalMode: 'always-ask' });
    expect(c2.notices).toHaveLength(0);
  });
});

const radio = (name = 'store') => `<fieldset><legend>Storage?</legend>
  <label><input type="radio" name="${name}" value="disk&amp;&quot;"> Disk &#x1F4BE;</label><br>
  <label><input type=radio name=${name} value=ram checked> Memory</label>
</fieldset>`;
const boxes = `<p>Checks?</p>
  <label><input type="checkbox" name="checks" value="fmt"> Format</label>
  <label><input type="checkbox" name="checks" value="lint"> Lint</label>`;
const form = (body: string) => `<form>${body}</form>`;
// Texto fictício de exatamente n caracteres (os agentes põem a explicação dentro do rótulo da opção).
const longText = (n: number, seed: string) => `${seed} ${'lorem ipsum dolor sit amet '.repeat(20)}`.slice(0, n - 1) + '.';
const group = (name: string, legend: string, type: 'radio' | 'checkbox', labels: string[], checked = 0, extra = '') =>
  `<fieldset><legend>${legend}</legend>${labels.map((l, i) => `<label><input type=${type} name=${name} value=${name}${i}${i === checked ? ' checked' : ''}> ${l}</label>`).join('')}${extra}</fieldset>`;
const notes = '<label>Anything else?<textarea name=notes placeholder="Optional notes"></textarea></label>';
// Forma do caso real com textos fictícios: dois parágrafos de contexto, quatro grupos de escolha única e um de
// várias com legenda curta e rótulos de 150, 83 e 68 caracteres, e uma caixa de texto com placeholder.
const REAL_LABELS = [longText(150, 'Alpha'), longText(83, 'Beta'), longText(68, 'Gamma')];
const realShape = (textareaInside = true) =>
  form(`<p>Context one.</p><p>Context two.</p>
    ${['a', 'b', 'c', 'd'].map((name) => group(name, `Pick ${name}?`, 'radio', REAL_LABELS)).join('\n')}
    ${group('e', 'Pick e?', 'checkbox', REAL_LABELS, 1, textareaInside ? notes : '')}${textareaInside ? '' : notes}`);

describe('omp extension: formulários HTML', () => {
  it('mantém contexto, entidades, valores e "Other" nos grupos de rádio e checkbox', () => {
    const parsed = formToQuestions(form(`<p>Use local storage.</p><ul><li>No service</li></ul>${radio()}${boxes}`))!;
    expect(parsed.input.questions).toEqual([
      { question: 'Use local storage. • No service — Storage?', options: [{ label: 'Disk 💾' }, { label: 'Memory' }], multiSelect: false },
      { question: 'Checks?', options: [{ label: 'Format' }, { label: 'Lint' }], multiSelect: true },
    ]);
    expect(answersToFormResult(parsed.map, [{ question: 0, options: [0] }, { question: 1, options: [1, 0], other: ' smoke ' }])).toEqual({
      content: [{ type: 'text', text: 'User answers:\n{\n  "store": "disk&\\"",\n  "checks": [\n    "fmt",\n    "lint",\n    "smoke"\n  ]\n}' }],
      details: { answers: [{ name: 'store', question: 'Storage?', answer: 'Disk 💾' }, { name: 'checks', question: 'Checks?', answer: 'Format, Lint, Other: smoke' }] },
    });
    expect(answersToFormResult(parsed.map, [{ question: 0, other: ' cloud ' }])?.details).toEqual({
      answers: [{ name: 'store', question: 'Storage?', answer: 'Other: cloud' }, { name: 'checks', question: 'Checks?', answer: '' }],
    });
    expect(answersToFormResult(parsed.map, [{ question: 1, options: [1] }])?.content[0].text)
      .toBe('User answers:\n{\n  "checks": [\n    "lint"\n  ]\n}');
  });

  it('mistura escolhas, texto obrigatório/opcional e textarea; "Outro" de texto é o valor, sem prefixo', () => {
    const parsed = formToQuestions(form(`${radio()}<label>Name <input type=text name=name required></label>
      <p>Reference?</p><input type=text name=reference><label>Notes <textarea name=notes></textarea></label>`))!;
    expect(parsed.input.questions.slice(1)).toEqual(['Name', 'Reference?', 'Notes'].map((question) => ({ question, options: [], multiSelect: false })));
    const answers = [{ question: 0, options: [1] }, { question: 1, other: 'Ada' }, { question: 2, other: '  ref  ' }, { question: 3, other: 'one\ntwo' }];
    expect(answersToFormResult(parsed.map, answers)).toEqual({
      content: [{ type: 'text', text: 'User answers:\n{\n  "store": "ram",\n  "name": "Ada",\n  "reference": "ref",\n  "notes": "one\\ntwo"\n}' }],
      details: { answers: [
        { name: 'store', question: 'Storage?', answer: 'Memory' }, { name: 'name', question: 'Name', answer: 'Ada' },
        { name: 'reference', question: 'reference', answer: 'ref' }, { name: 'notes', question: 'Notes', answer: 'one\ntwo' },
      ] },
    });
    const questions = describeTool(ASK_TOOL, parsed.input).questions!;
    expect(checkAnswers(questions, answers)).toBeDefined();
    for (const other of ['   ', 'x'.repeat(ANSWER_OTHER_MAX + 1)]) {
      const invalid = answers.map((a, i) => (i === 1 ? { question: i, other } : a));
      expect(checkAnswers(questions, invalid)).toBeUndefined();
      expect(answersToFormResult(parsed.map, invalid)).toBeUndefined();
    }
    expect(checkAnswers(questions, answers.map((a, i) => (i === 1 ? { question: i, other: 'x'.repeat(ANSWER_OTHER_MAX) } : a)))).toBeDefined();
  });

  it.each([true, false])('forma do caso real (caixa de texto dentro do último grupo: %s): 6 perguntas, rótulo inteiro no cartão e resultado nativo', (inside) => {
    const parsed = formToQuestions(realShape(inside))!;
    expect(parsed?.input.questions).toHaveLength(6);
    expect(parsed.input.questions[0]).toEqual({ question: 'Context one. Context two. — Pick a?', multiSelect: false, options: REAL_LABELS.map((label) => ({ label })) });
    expect(parsed.input.questions[4]).toMatchObject({ question: 'Pick e?', multiSelect: true });
    expect(parsed.input.questions[5]).toMatchObject({ question: expect.stringMatching(/Optional notes — Anything else\?$/), options: [] });
    const answers = [
      { question: 0, options: [1] }, { question: 1, options: [0] }, { question: 2, other: 'custom' },
      { question: 3, options: [2] }, { question: 4, options: [0, 2] }, { question: 5, other: 'some notes' },
    ];
    expect(answersToFormResult(parsed.map, answers)).toEqual({
      content: [{ type: 'text', text: `User answers:\n${JSON.stringify({ a: 'a1', b: 'b0', c: 'custom', d: 'd2', e: ['e0', 'e2'], notes: 'some notes' }, null, 2)}` }],
      details: { answers: [
        { name: 'a', question: 'Pick a?', answer: REAL_LABELS[1] },
        { name: 'b', question: 'Pick b?', answer: REAL_LABELS[0] },
        { name: 'c', question: 'Pick c?', answer: 'Other: custom' },
        { name: 'd', question: 'Pick d?', answer: REAL_LABELS[2] },
        { name: 'e', question: 'Pick e?', answer: `${REAL_LABELS[0]}, ${REAL_LABELS[2]}` },
        { name: 'notes', question: 'Anything else?', answer: 'some notes' },
      ] },
    });
    // O servidor mostra o rótulo inteiro e aceita a resposta por posição para as 6 perguntas.
    const questions = describeTool(ASK_TOOL, parsed.input).questions!;
    expect(questions.map((q) => q.options.map((o) => o.label))).toEqual([...Array(5).fill(REAL_LABELS), []]);
    expect(checkAnswers(questions, answers)).toEqual(answers);
  });

  it('aceita até 12 perguntas, 12 opções por pergunta e rótulo de opção com 300 caracteres', () => {
    const twelve = formToQuestions(form(Array.from({ length: 12 }, (_, i) => radio(`q${i}`)).join('')))!;
    expect(twelve?.map).toHaveLength(12);
    expect(answersToFormResult(twelve.map, [{ question: 11, options: [0] }])?.content[0].text).toBe('User answers:\n{\n  "q11": "disk&\\""\n}');
    const options = formToQuestions(form(`<p>Which?</p>${Array.from({ length: 12 }, (_, i) => `<label><input type=radio name=x value=${i}> ${i}</label>`).join('')}`))!;
    expect(options?.input.questions[0].options).toHaveLength(12);
    expect(answersToFormResult(options.map, [{ question: 0, options: [11] }])?.content[0].text).toBe('User answers:\n{\n  "x": "11"\n}');
    const label = longText(300, 'Memory');
    expect(formToQuestions(form(radio().replace('Memory', label)))?.input.questions[0].options[1]).toEqual({ label });
  });

  it('forma de cinco rádios e uma lista: seis perguntas e resultado nativo por valor', () => {
    const names = ['a', 'b', 'c', 'd', 'e'];
    const html = form(`<p>Contexto fictício.</p>${names.map((name) => group(name, `Escolher ${name}?`, 'radio', ['Primeira', 'Segunda'])).join('')}
      <label>Destino <select name="target"><option value="local">Local</option><option value="remote" selected>Remoto</option></select></label>`);
    const parsed = formToQuestions(html)!;
    expect(parsed.input.questions).toHaveLength(6);
    expect(parsed.input.questions[5]).toEqual({ question: 'Destino', options: [{ label: 'Local' }, { label: 'Remoto' }], multiSelect: false, noOther: true });
    const answers = [...names.map((_, question) => ({ question, options: [0] })), { question: 5, options: [1] }];
    expect(checkAnswers(describeTool(ASK_TOOL, parsed.input).questions!, answers)).toEqual(answers);
    expect(answersToFormResult(parsed.map, answers)).toEqual({
      content: [{ type: 'text', text: `User answers:\n${JSON.stringify({ a: 'a0', b: 'b0', c: 'c0', d: 'd0', e: 'e0', target: 'remote' }, null, 2)}` }],
      details: { answers: [
        ...names.map((name) => ({ name, question: `Escolher ${name}?`, answer: 'Primeira' })),
        { name: 'target', question: 'Destino', answer: 'Remoto' },
      ] },
    });
  });

  it('lista múltipla devolve o vetor em ordem HTML; uma única opção nativa devolve só o valor', () => {
    const parsed = formToQuestions(form(`<p>List?</p><select name="targets" multiple>
      <option value="b" selected>Beta</option><option>Alpha</option></select>
      <select name="single" multiple><option value="solo" selected>Only</option></select>`))!;
    expect(parsed.input.questions).toEqual([
      { question: 'List?', options: [{ label: 'Beta' }, { label: 'Alpha' }], multiSelect: true, noOther: true },
      { question: 'Only', options: [{ label: 'Only' }], multiSelect: true, noOther: true },
    ]);
    expect(answersToFormResult(parsed.map, [{ question: 0, options: [1, 0] }, { question: 1, options: [0] }])).toEqual({
      content: [{ type: 'text', text: 'User answers:\n{\n  "targets": [\n    "b",\n    "Alpha"\n  ],\n  "single": "solo"\n}' }],
      details: { answers: [{ name: 'targets', question: 'List?', answer: 'Beta, Alpha' }, { name: 'single', question: 'Only', answer: 'Only' }] },
    });
    expect(answersToFormResult(parsed.map, [{ question: 0, other: 'text' }, { question: 1, options: [0] }])).toBeUndefined();
  });

  it('opção única e opção escrita como Other não ganham o Outro livre', () => {
    const parsed = formToQuestions(form(`<p>Check?</p><label><input type=checkbox name=x> One</label>${radio().replace('Memory', 'Other choice')}`))!;
    expect(parsed.input.questions).toEqual([
      { question: 'Check?', options: [{ label: 'One' }], multiSelect: true, noOther: true },
      { question: 'Storage?', options: [{ label: 'Disk 💾' }, { label: 'Other choice' }], multiSelect: false, noOther: true },
    ]);
    expect(answersToFormResult(parsed.map, [{ question: 0, options: [0] }, { question: 1, options: [1] }])).toEqual({
      content: [{ type: 'text', text: 'User answers:\n{\n  "x": "on",\n  "store": "ram"\n}' }],
      details: { answers: [{ name: 'x', question: 'Check?', answer: 'One' }, { name: 'store', question: 'Storage?', answer: 'Other choice' }] },
    });
  });

  it.each([
    ['treze perguntas', Array.from({ length: 13 }, (_, i) => radio(`q${i}`)).join('')],
    ['treze opções', `<p>Which?</p>${Array.from({ length: 13 }, (_, i) => `<label><input type=radio name=x value=${i}> ${i}</label>`).join('')}`],
    ['rótulo com 301 caracteres', radio().replace('Memory', longText(301, 'Memory'))],
    ['nome repetido entre grupos', radio() + radio()],
    ['rótulo repetido', radio().replace('Memory', 'Disk 💾')],
    ['HTML malformado', radio().replace('</label>', '')],
    ['controle sem nome', '<label>Name <input type=text></label>'],
    ['imagem', '<img src="item.png">' + radio()],
    ['contexto longo', `<p>${'x'.repeat(301)}</p>` + radio()],
    ['script', '<script>noop</script>' + radio()],
    ['atributo desconhecido', radio().replace('<label>', '<label data-extra="x">')],
    ['grupo sem pergunta', boxes.replace('<p>Checks?</p>', '')],
    ...['number', 'date', 'email', 'url'].map((type) => [type, `${radio()}<label>Field <input type=${type} name=x></label>`]),
    ...['pattern=".*"', 'min="5"', 'max="5"', 'minlength="2"', 'maxlength="1999"'].map((attrs) => [attrs, `<label>Field <input name=x ${attrs}></label>`]),
  ])('recusa na projeção estrita: %s', (_name, body) => {
    expect(formToQuestions(form(body))).toBeUndefined();
  });
});

describe('omp extension: ask pelo escritório', () => {
  let tmp: ReturnType<typeof tempDir>;
  beforeEach(() => (tmp = tempDir('habblaud-omp-ext-')));
  afterEach(() => tmp.cleanup());

  const PARAMS = {
    questions: [
      { id: 'banco', question: 'Qual banco?', header: 'Banco', options: [{ label: 'SQLite', description: 'arquivo' }, { label: 'Postgres' }], recommended: 0 },
      { id: 'testes', question: 'Quais testes?', options: [{ label: 'Unidade' }, { label: 'E2E' }], multi: true },
    ],
  };

  it('a chamada vira AskUserQuestion (header, descrição, multiSelect); fora do formato = undefined', () => {
    expect(askToHabblaud(PARAMS)).toEqual({
      questions: [
        { question: 'Qual banco?', header: 'Banco', options: [{ label: 'SQLite', description: 'arquivo' }, { label: 'Postgres' }], multiSelect: false },
        { question: 'Quais testes?', options: [{ label: 'Unidade' }, { label: 'E2E' }], multiSelect: true },
      ],
    });
    expect(askToHabblaud({ questions: [] })).toBeUndefined();
    expect(askToHabblaud({ questions: [{ id: 'x', question: 'Q', options: [{}] }] })).toBeUndefined();
  });

  it('resposta no mesmo texto do ask do omp: uma pergunta (opção, várias, texto livre de várias linhas) e várias perguntas', () => {
    const one = { questions: [PARAMS.questions[0]] };
    expect(askResult(one, [{ question: 0, options: [1] }])).toEqual({
      content: [{ type: 'text', text: 'User selected: Postgres' }],
      details: { question: 'Qual banco?', options: ['SQLite', 'Postgres'], multi: false, selectedOptions: ['Postgres'] },
    });
    expect(askResult(one, [{ question: 0, other: 'MySQL\nversão 8' }])!.content[0].text).toBe('User provided custom input:\n  MySQL\n  versão 8');
    expect(askResult({ questions: [PARAMS.questions[1]] }, [{ question: 0, options: [0, 1], other: 'carga' }])!.content[0].text).toBe('User selected: Unidade, E2E\nUser provided custom input: carga');
    const both = askResult(PARAMS, [
      { question: 0, other: 'MySQL' },
      { question: 1, options: [1] },
    ])!;
    expect(both.content[0].text).toBe('User answers:\nbanco: "MySQL"\ntestes: [E2E]');
    expect(both.details).toMatchObject({ results: [{ id: 'banco', customInput: 'MySQL', selectedOptions: [] }, { id: 'testes', selectedOptions: ['E2E'] }] });
  });

  /** omp falso com o `ask` nativo: o diálogo do terminal fica aberto até `answerLocal` ou o signal. */
  function askSetup(answer: Parameters<typeof fakeHabblaud>[0]) {
    const tools: ToolDefinition[] = [];
    const handlers = new Map<string, Handler>();
    const NATIVE_SCHEMA = { kind: 'schema-do-omp' };
    const send = vi.fn<OmpApi['sendUserMessage']>();
    const pi: OmpApi = {
      on: (event, h) => void handlers.set(event, h),
      sendUserMessage: send,
      getAllTools: () => [{ name: 'ask', description: 'descrição nativa', parameters: NATIVE_SCHEMA }, ...tools.map((t) => ({ name: t.name, description: t.description, parameters: t.parameters }))],
      registerTool: (t) => void tools.push(t),
    };
    const habblaud = fakeHabblaud(answer);
    create(pi, { env: {}, home: tmp.dir, fetch: habblaud.fetchImpl, now: () => 1_000, shared: {} });
    const local = Promise.withResolvers<unknown>();
    let nativeSignal: AbortSignal | undefined;
    const ctx: ToolContext = {
      ...makeCtx({ hasUI: true, idle: false }),
      invokeTool: (_params, options) => {
        nativeSignal = options?.signal;
        options?.signal?.addEventListener('abort', () => local.reject(new Error('Ask input was cancelled')), { once: true });
        return local.promise;
      },
    };
    handlers.get('session_start')?.({}, ctx);
    handlers.get('session_start')?.({}, ctx);
    const run = (params: unknown = PARAMS, signal?: AbortSignal) => tools[0].execute('call-1', params, signal, undefined, ctx);
    const input = (source: 'interactive' | 'rpc' | 'extension') => handlers.get('input')?.({ source, text: 'Mensagem fictícia' }, ctx);
    return { tools, habblaud, run, local, input, send, nativeAborted: () => nativeSignal?.aborted === true, schema: NATIVE_SCHEMA };
  }

  type Answer = ReturnType<Parameters<typeof fakeHabblaud>[0]>;
  const registerOk = (c: Call, wait: Answer): Answer => (c.path === '/api/permissions' ? { status: 201, json: { id: 'p1' } } : c.path.endsWith('/wait') ? wait : undefined);

  it('troca o ask uma vez só, com a descrição e o schema do nativo e aprovação de leitura', () => {
    const t = askSetup(() => undefined);
    expect(t.tools).toHaveLength(1);
    expect(t.tools[0]).toMatchObject({
      name: 'ask', description: 'descrição nativa', parameters: t.schema, approval: 'read',
      strict: true, lenientArgValidation: true, concurrency: 'exclusive',
    });
  });

  it('respondido no escritório: fecha o diálogo do terminal e devolve o texto do ask; o pedido vai como AskUserQuestion', async () => {
    const t = askSetup((c) => registerOk(c, { status: 200, json: { status: 'decided', behavior: 'answer', answers: [{ question: 0, options: [0] }, { question: 1, options: [0, 1] }] } }));
    const result = (await t.run()) as { content: Array<{ text: string }> };
    expect(result.content[0].text).toBe('User answers:\nbanco: SQLite\ntestes: [Unidade, E2E]');
    expect(t.nativeAborted()).toBe(true);
    expect(t.habblaud.of('/api/permissions')[0].body).toMatchObject({ provider: 'omp', tool_name: ASK_TOOL, timeout_ms: ASK_WAIT_MS, tool_input: askToHabblaud(PARAMS) });
    expect(t.habblaud.of('/api/permissions/p1/decision')).toHaveLength(0);
  });

  it('formulário HTML misto: publica o cartão, volta como JSON nativo e fecha o diálogo', async () => {
    const t = askSetup((c) => registerOk(c, { status: 200, json: { status: 'decided', behavior: 'answer', answers: [{ question: 0, options: [1] }, { question: 1, other: 'A label' }] } }));
    expect(await t.run({ html: form(`${radio()}<label>Label <input name=label required></label>`), i: 'Ask for choices' })).toEqual({
      content: [{ type: 'text', text: 'User answers:\n{\n  "store": "ram",\n  "label": "A label"\n}' }],
      details: { answers: [{ name: 'store', question: 'Storage?', answer: 'Memory' }, { name: 'label', question: 'Label', answer: 'A label' }] },
    });
    expect(t.nativeAborted()).toBe(true);
    expect(t.habblaud.of('/api/permissions')[0].body).toMatchObject({
      provider: 'omp', tool_name: ASK_TOOL, timeout_ms: ASK_WAIT_MS,
      tool_input: { questions: [
        { question: 'Storage?', options: [{ label: 'Disk 💾' }, { label: 'Memory' }], multiSelect: false },
        { question: 'Label', options: [], multiSelect: false },
      ] },
    });
  });

  it.each([
    '<input type=password name=x>',
    '<INPUT name=x TYPE="FiLe">',
    '<input name=x type="&#112;assword">',
    '<input name=x data-extra="a > b" type="f&#105;le">',
    '< input name=x type=password>',
    '<!ignored "><input type=password name=x>',
    '<input name="x"type="file">',
    `<script>const s = "<img '";</script><input type=password name=x>`,
  ])('nunca publica formulário com controle sensível: %s', async (control) => {
    const t = askSetup(() => undefined);
    const pending = t.run({ html: form(`<p>Pergunta fictícia</p><div>${control}</div>`) });
    t.local.resolve('nativo');
    expect(await pending).toBe('nativo');
    expect(t.habblaud.of('/api/permissions')).toHaveLength(0);
    expect(t.nativeAborted()).toBe(false);
  });

  it('campos com validação viram texto, conservam os nomes e não executam a validação', async () => {
    const answers = [
      { question: 0, other: '  fora do intervalo ' }, { question: 1, other: 'sem arroba' },
      { question: 2, other: 'amanhã' }, { question: 3, other: 'não condiz' }, { question: 4, options: [1] },
    ];
    const t = askSetup((c) => registerOk(c, { status: 200, json: { status: 'decided', behavior: 'answer', answers } }));
    const html = form(`<fieldset><legend>Idade?</legend><input name=age type=number min=1 max=120></fieldset>
      <input name=email id=email type=email><label for=email>Contato?</label>
      <label>Data? <input type=date name=date></label>
      <label>Código? <input pattern="[0-9]{2}" name=code></label>
      <label>Cor? <select name=color><option value=blue>Azul</option><option value=green>Verde</option></select></label>`);
    const values = { age: 'fora do intervalo', email: 'sem arroba', date: 'amanhã', code: 'não condiz', color: 'green' };
    expect(await t.run({ html })).toMatchObject({
      content: [{ type: 'text', text: `User answers:\n${JSON.stringify(values, null, 2)}\n(Respondido pelo Habblaud em texto livre; o formulário não validou os valores.)` }],
    });
    const card = t.habblaud.of('/api/permissions')[0].body?.tool_input;
    expect(describeTool(ASK_TOOL, card as Record<string, unknown>).questions?.map((q) => [q.question, q.options.map((o) => o.label)])).toEqual([
      ['Idade?', []], ['Contato?', []], ['Data?', []], ['Código?', []], ['Cor?', ['Azul', 'Verde']],
    ]);
    expect(t.nativeAborted()).toBe(true);
  });

  const NO_NAMED = {
    content: [{ type: 'text', text: 'Error: the form has no named controls. Put at least one <input>, <select> or <textarea> with a `name` attribute inside the <form>.' }],
    details: { answers: [] },
  };

  it('HTML sem nomes: publica texto visível, mascarado e cortado; resposta vence diagnóstico nativo imediato', async () => {
    const t = askSetup((c) => registerOk(c, { status: 200, json: { status: 'decided', behavior: 'answer', answers: [{ question: 0, other: 'Minha resposta.' }] } }));
    const html = form(`<p>Escolha &amp; explique ghp_abcdefghijklmnopqrstuvwxyz0123456789. ${'texto fictício '.repeat(28)}</p>
      <!-- <input type=password name=comment> --><script>texto invisível</script><label><input type=text></label>`);
    t.local.resolve(NO_NAMED);
    expect(await t.run({ html })).toMatchObject({ content: [{ type: 'text', text: 'User answered in free text (Habblaud): Minha resposta.' }] });
    const card = t.habblaud.of('/api/permissions')[0].body?.tool_input;
    const qs = describeTool(ASK_TOOL, card as Record<string, unknown>).questions!;
    expect(qs).toHaveLength(1);
    expect(qs[0].question).toMatch(/^Escolha & explique /);
    expect(qs[0].question).toMatch(/… veja o formulário completo no terminal$/);
    expect(qs[0].question.length).toBeLessThanOrEqual(ASK_QUESTION_MAX);
    expect(qs[0].question).not.toMatch(/abcdefghijklmnop|texto invisível|type=password/);
    expect(t.habblaud.of('/api/permissions/p1/decision')).toHaveLength(0);
  });

  it.each([
    { status: 'released', reason: 'expired' },
    { status: 'released', reason: 'terminal' },
    { status: 'decided', behavior: 'deny' },
  ])('HTML sem nomes: devolve o diagnóstico nativo intacto se o cartão fechar: %j', async (json) => {
    const t = askSetup((c) => registerOk(c, { status: 200, json }));
    t.local.resolve(NO_NAMED);
    expect(await t.run({ html: form('<p>Explique sua escolha.</p>') })).toBe(NO_NAMED);
    expect(t.habblaud.of('/api/permissions/p1/wait')).toHaveLength(1);
    expect(t.habblaud.of('/api/permissions/p1/decision')).toHaveLength(0);
  });

  it('HTML sem nomes: sem espectador devolve o diagnóstico nativo sem iniciar a corrida', async () => {
    const t = askSetup((c) => c.path === '/api/permissions' ? { status: 200, json: { skip: 'no-viewers' } } : undefined);
    t.local.resolve(NO_NAMED);
    expect(await t.run({ html: form('<p>Explique sua escolha.</p>') })).toBe(NO_NAMED);
    expect(t.habblaud.of('/api/permissions/p1/wait')).toHaveLength(0);
    expect(t.nativeAborted()).toBe(false);
  });

  it('HTML sem nomes: sinal de cancelamento retira o cartão e mantém a mensagem de cancelamento nativa', async () => {
    const t = askSetup((c) => registerOk(c, 'hang'));
    const abort = new AbortController();
    t.local.resolve(NO_NAMED);
    const pending = t.run({ html: form('<p>Explique sua escolha.</p>') }, abort.signal);
    const result = expect(pending).rejects.toThrow('Ask input was cancelled');
    await vi.waitFor(() => expect(t.habblaud.of('/api/permissions/p1/wait')).toHaveLength(1));
    abort.abort();
    await result;
    expect(t.habblaud.of('/api/permissions/p1/decision')[0].body).toEqual({ behavior: 'terminal' });
  });

  it.each(['interactive', 'rpc'] as const)('mensagem %s cancela só a espera ativa e remove a inscrição', async (source) => {
    const add = vi.spyOn(EventTarget.prototype, 'addEventListener');
    try {
      const t = askSetup((c) => registerOk(c, 'hang'));
      t.local.resolve(NO_NAMED);
      const result = expect(t.run({ html: form('<p>Explique sua escolha.</p>') })).rejects.toThrow('Ask interrupted by message');
      const subscription = () => add.mock.calls.findIndex(([event]) => event === 'input');
      await vi.waitFor(() => expect(subscription()).toBeGreaterThanOrEqual(0));
      const dispatcher = add.mock.contexts[subscription()];
      if (!(dispatcher instanceof EventTarget)) throw new Error('Inscrição do cartão não encontrada');
      expect(getEventListeners(dispatcher, 'input')).toHaveLength(1);
      expect(t.input('extension')).toBeUndefined();
      expect(getEventListeners(dispatcher, 'input')).toHaveLength(1);
      expect(t.input(source)).toBeUndefined();
      await result;
      expect(t.habblaud.of('/api/permissions/p1/decision')[0].body).toEqual({ behavior: 'terminal' });
      expect(getEventListeners(dispatcher, 'input')).toHaveLength(0);
      expect(t.input(source)).toBeUndefined();
      expect(t.habblaud.of('/api/permissions/p1/decision')).toHaveLength(1);
    } finally {
      add.mockRestore();
    }
  });

  it('HTML irreconhecível vira um cartão com texto visível, sem atributos ou conteúdo invisível', async () => {
    const t = askSetup((c) => registerOk(c, { status: 200, json: { status: 'decided', behavior: 'answer', answers: [{ question: 0, other: 'Sim.' }] } }));
    const html = '<form><p>Explique &amp; confirme.</p><template>Não exibir.</template><div data-extra="Não exibir.">';
    t.local.resolve(NO_NAMED);
    expect(await t.run({ html })).toMatchObject({ content: [{ type: 'text', text: 'User answered in free text (Habblaud): Sim.' }] });
    expect(t.habblaud.of('/api/permissions')[0].body).toMatchObject({
      tool_input: { questions: [{ question: 'Explique & confirme.', options: [] }] },
    });
  });

  it('encaminha a mensagem do Zaplaud sem alteração; só steer cancela a espera de texto', async () => {
    let inbox: Array<{ id: string; text: string; deliverAs: string }> = [];
    const t = askSetup((c) => {
      if (c.path === '/api/mod/inbox') {
        const messages = inbox;
        inbox = [];
        return { status: 200, json: { messages } };
      }
      return registerOk(c, 'hang');
    });
    t.local.resolve(NO_NAMED);
    const result = expect(t.run({ html: form('<p>Explique sua escolha.</p>') })).rejects.toThrow('Ask interrupted by message');
    await vi.waitFor(() => expect(t.habblaud.of('/api/permissions/p1/wait')).toHaveLength(1));
    inbox = [{ id: 'm1', text: '  Mensagem em fila.  ', deliverAs: 'followUp' }, { id: 'm2', text: 'Nota paralela.', deliverAs: 'aside' }];
    await vi.waitFor(() => expect(t.send).toHaveBeenCalledTimes(2), { timeout: 5_000 });
    expect(t.habblaud.of('/api/permissions/p1/decision')).toHaveLength(0);
    inbox = [{ id: 'm3', text: '  Seguir por mensagem.  ', deliverAs: 'steer' }];
    await result;
    expect(t.send.mock.calls).toEqual([
      ['  Mensagem em fila.  ', { deliverAs: 'followUp' }], ['Nota paralela.', { deliverAs: 'aside' }], ['  Seguir por mensagem.  ', { deliverAs: 'steer' }],
    ]);
    await vi.waitFor(() => expect(t.habblaud.of('/api/mod/inbox/ack').at(-1)?.body?.results).toEqual([{ id: 'm3', ok: true }]));
    expect(t.habblaud.of('/api/permissions/p1/decision')[0].body).toEqual({ behavior: 'terminal' });
  }, 12_000);

  it('omp 19: repassa a interrupção nativa com respostas parciais se chega antes do cartão', async () => {
    const t = askSetup((c) => registerOk(c, 'hang'));
    const pending = t.run({ html: form('<label>Quem? <input type=text name=who></label>') });
    const nativeError = new Error('Ask interrupted by message. Answers the user gave before it:\n{\n  "who": "Ada"\n}');
    const result = expect(pending).rejects.toBe(nativeError);
    await vi.waitFor(() => expect(t.habblaud.of('/api/permissions/p1/wait')).toHaveLength(1));
    t.local.reject(nativeError);
    await result;
    expect(t.habblaud.of('/api/permissions/p1/decision')[0].body).toEqual({ behavior: 'terminal' });
  });

  it('omp 19: expiração nativa sem resposta não é o diagnóstico de HTML sem campo', async () => {
    const t = askSetup((c) => registerOk(c, 'hang'));
    const html = '<form><p>Qual nome?<input name=name required>';
    const timedOut = {
      content: [{ type: 'text', text: 'The ask timed out before the user answered its required fields; no answer was given.' }],
      details: { answers: [], timedOut: true },
    };
    t.local.resolve(timedOut);
    expect(await t.run({ html })).toBe(timedOut);
    expect(t.habblaud.of('/api/permissions/p1/decision')[0].body).toEqual({ behavior: 'terminal' });
  });

  it('omp 19: aceita HTML como string recuperada, com resultado completo quando o cartão vence', async () => {
    const t = askSetup((c) => registerOk(c, { status: 200, json: { status: 'decided', behavior: 'answer', answers: [{ question: 0, options: [1] }] } }));
    const html = form('<label>Onde? <select name=target><option value=local>Local</option><option value=remote>Remoto</option></select></label>');
    expect(await t.run(html)).toEqual({
      content: [{ type: 'text', text: 'User answers:\n{\n  "target": "remote"\n}' }],
      details: { answers: [{ name: 'target', question: 'Onde?', answer: 'Remoto' }] },
    });
    expect(t.nativeAborted()).toBe(true);
  });

  it('texto com quebra de linha em campo de uma linha não troca o diálogo nativo por resultado inválido', async () => {
    const t = askSetup((c) => registerOk(c, { status: 200, json: { status: 'decided', behavior: 'answer', answers: [{ question: 0, other: 'a\nb' }] } }));
    const pending = t.run({ html: form('<label>Name <input name=name></label>') });
    await vi.waitFor(() => expect(t.habblaud.of('/api/permissions/p1/wait')).toHaveLength(1));
    expect(t.nativeAborted()).toBe(false);
    t.local.resolve('nativo');
    expect(await pending).toBe('nativo');
  });

  it('respondido no terminal primeiro: devolve o nativo e retira o cartão ({behavior: terminal})', async () => {
    const t = askSetup((c) => registerOk(c, 'hang'));
    const pending = t.run();
    t.local.resolve({ content: [{ type: 'text', text: 'User selected: Postgres' }] });
    expect(await pending).toEqual({ content: [{ type: 'text', text: 'User selected: Postgres' }] });
    expect(t.habblaud.of('/api/permissions/p1/decision')[0].body).toEqual({ behavior: 'terminal' });
  });

  it('"Não responder" no escritório: fecha o diálogo e vira erro da ferramenta com o motivo', async () => {
    const t = askSetup((c) => registerOk(c, { status: 200, json: { status: 'decided', behavior: 'deny', message: 'decida você' } }));
    await expect(t.run()).rejects.toThrow('User declined to answer: decida você');
    expect(t.nativeAborted()).toBe(true);
  });

  it('Habblaud fora do ar ou sem ninguém olhando: só o diálogo do terminal', async () => {
    for (const answer of [() => 'down' as const, (c: Call) => (c.path === '/api/permissions' ? { status: 200, json: { skip: 'no-viewers' } } : undefined)]) {
      const t = askSetup(answer);
      const pending = t.run();
      t.local.resolve('nativo');
      expect(await pending).toBe('nativo');
      expect(t.nativeAborted()).toBe(false);
    }
  });
});

describe('omp extension: pergunta paralela', () => {
  type EphemeralOpts = Parameters<NonNullable<OmpContext['runEphemeralTurn']>>[0];
  type AsideItem = { topicId: string; turnId: string; index: number; question: string; history: Array<{ question: string; answer: string; createdAt: number; updatedAt: number }> };
  const REQ: AsideItem = { topicId: 't-1', turnId: 'q-1', index: 0, question: 'o que faz?', history: [] };
  const MODEL = { provider: 'anthropic', id: 'sonnet', api: 'anthropic-messages' };

  let tmp: ReturnType<typeof tempDir>;
  beforeEach(() => {
    tmp = tempDir('habblaud-omp-ext-');
    vi.useFakeTimers();
  });
  afterEach(() => {
    vi.useRealTimers();
    tmp.cleanup();
  });

  /** Um omp com o Habblaud falso: o inbox entrega os itens uma vez; `runEphemeralTurn` fica nas mãos do teste. */
  function rig(o: { items?: AsideItem[]; noEphemeral?: boolean; model?: { provider: string; id: string; api?: string }; asideAnswer?: (c: Call) => ReturnType<Parameters<typeof fakeHabblaud>[0]> } = {}) {
    const state = { cancel: false, delivered: false };
    const turn = Promise.withResolvers<{ replyText: string }>();
    const runs: EphemeralOpts[] = [];
    const t = setup({
      home: tmp.dir,
      answer: (c) => {
        if (c.path === '/api/mod/inbox') {
          const messages = state.delivered ? [] : (o.items ?? [REQ]).map((aside, i) => ({ id: `a${i + 1}`, text: '', aside }));
          state.delivered = true;
          return { status: 200, json: { messages } };
        }
        if (c.path === '/api/omp/aside') return o.asideAnswer?.(c) ?? { status: 200, json: { cancel: state.cancel } };
        return undefined;
      },
    });
    const ctx = Object.assign(makeCtx(), {
      models: { list: () => [], current: () => o.model },
      ...(o.noEphemeral
        ? {}
        : {
            runEphemeralTurn: (opts: EphemeralOpts) => {
              runs.push(opts);
              return turn.promise;
            },
          }),
    });
    return { t, ctx, state, turn, runs, posts: () => t.habblaud.of('/api/omp/aside').map((c) => c.body), acks: () => t.habblaud.of('/api/mod/inbox/ack').map((c) => c.body) };
  }

  it('confirma na hora, antes de a resposta acabar; os deltas viram POSTs com o texto acumulado e o fim manda complete', async () => {
    const r = rig();
    r.t.fire('session_start', r.ctx);
    await vi.advanceTimersByTimeAsync(50);
    expect(r.acks()).toEqual([{ session: 'sess-1', results: [{ id: 'a1', ok: true }] }]);
    expect(r.runs).toHaveLength(1);

    r.runs[0].onTextDelta?.('Olá');
    await vi.advanceTimersByTimeAsync(600);
    r.runs[0].onTextDelta?.(' mundo');
    await vi.advanceTimersByTimeAsync(600);
    const running = r.posts().filter((b) => b?.state === 'running');
    expect(running.map((b) => b?.text)).toEqual(expect.arrayContaining(['Olá', 'Olá mundo']));
    expect(running[0]).toMatchObject({ sessionId: 'sess-1', turnId: 'q-1' });

    r.turn.resolve({ replyText: 'Olá mundo!' });
    await vi.advanceTimersByTimeAsync(50);
    expect(r.posts().at(-1)).toEqual({ sessionId: 'sess-1', turnId: 'q-1', text: 'Olá mundo!', state: 'complete' });
    await r.t.fire('session_shutdown', r.ctx);
  });

  it('chama runEphemeralTurn com dedupeReply false, conversationKey hb:<tópico>:<índice>, sem maxTokens nem tools', async () => {
    const r = rig({ items: [{ ...REQ, index: 3 }] });
    r.t.fire('session_start', r.ctx);
    await vi.advanceTimersByTimeAsync(50);
    expect(r.runs[0]).toMatchObject({ promptText: sideQuestion('o que faz?'), conversationKey: 'hb:t-1:3', dedupeReply: false });
    expect(r.runs[0].promptText).toContain('NEVER use tools');
    expect(r.runs[0]).not.toHaveProperty('maxTokens');
    expect(r.runs[0]).not.toHaveProperty('tools');
    expect(r.runs[0].signal).toBeInstanceOf(AbortSignal);
    r.turn.resolve({ replyText: 'ok' });
    await vi.advanceTimersByTimeAsync(50);
    await r.t.fire('session_shutdown', r.ctx);
  });

  it('o history sai no formato do /btw do omp (user/assistant); sem o modelo ou sem api, vai como texto na pergunta', async () => {
    const history = [
      { question: 'um', answer: 'r1', createdAt: 1, updatedAt: 2 },
      { question: 'dois', answer: '', createdAt: 3, updatedAt: 3 },
    ];
    const withModel = rig({ items: [{ ...REQ, index: 2, history }], model: MODEL });
    withModel.t.fire('session_start', withModel.ctx);
    await vi.advanceTimersByTimeAsync(50);
    const h = withModel.runs[0].history as Array<Record<string, unknown>>;
    expect(h.map((m) => m.role)).toEqual(['user', 'assistant', 'user']);
    expect(h[0]).toEqual({ role: 'user', content: [{ type: 'text', text: 'um' }], attribution: 'agent', timestamp: 1 });
    expect(h[1]).toMatchObject({ role: 'assistant', content: [{ type: 'text', text: 'r1' }], api: 'anthropic-messages', provider: 'anthropic', model: 'sonnet', stopReason: 'stop', timestamp: 2 });
    expect(h[1].usage).toMatchObject({ totalTokens: 0, cost: { total: 0 } });
    expect(withModel.runs[0].promptText).toBe(sideQuestion('o que faz?'));
    withModel.turn.resolve({ replyText: '' });
    await vi.advanceTimersByTimeAsync(50);
    await withModel.t.fire('session_shutdown', withModel.ctx);

    const noApi = rig({ items: [{ ...REQ, index: 2, history }], model: { provider: 'anthropic', id: 'sonnet' } });
    noApi.t.fire('session_start', noApi.ctx);
    await vi.advanceTimersByTimeAsync(50);
    expect(noApi.runs[0].history).toBeUndefined();
    expect(noApi.runs[0].promptText).toContain('Pergunta anterior: um\nResposta: r1');
    expect(noApi.runs[0].promptText).toContain('Pergunta anterior: dois');
    expect(noApi.runs[0].promptText.endsWith('Pergunta: o que faz?\n</btw>')).toBe(true);
    noApi.turn.resolve({ replyText: '' });
    await vi.advanceTimersByTimeAsync(50);
    await noApi.t.fire('session_shutdown', noApi.ctx);
  });

  it('uma resposta {cancel: true} aborta o signal e o último POST é cancelled', async () => {
    const r = rig();
    r.ctx.runEphemeralTurn = (opts) => {
      r.runs.push(opts);
      return new Promise((_, reject) => opts.signal?.addEventListener('abort', () => reject(new Error('abortado')), { once: true }));
    };
    r.t.fire('session_start', r.ctx);
    await vi.advanceTimersByTimeAsync(50);
    r.runs[0].onTextDelta?.('par');
    r.state.cancel = true;
    await vi.advanceTimersByTimeAsync(600);
    expect(r.runs[0].signal?.aborted).toBe(true);
    await vi.advanceTimersByTimeAsync(50);
    expect(r.posts().at(-1)).toMatchObject({ turnId: 'q-1', state: 'cancelled', text: 'par' });
    await r.t.fire('session_shutdown', r.ctx);
  });

  it('runEphemeralTurn que rejeita dá failed com o texto do erro', async () => {
    const r = rig();
    r.t.fire('session_start', r.ctx);
    await vi.advanceTimersByTimeAsync(50);
    r.turn.reject(new Error('Active model changed during ephemeral turn; retry.'));
    await vi.advanceTimersByTimeAsync(50);
    expect(r.posts().at(-1)).toMatchObject({ state: 'failed', error: 'Active model changed during ephemeral turn; retry.' });
    await r.t.fire('session_shutdown', r.ctx);
  });

  it('resposta vazia (o modelo só chamou uma ferramenta) tenta de novo; vazia duas vezes vira failed, nunca complete em branco', async () => {
    const replies = ['', 'agora sim'];
    const r = rig();
    r.ctx.runEphemeralTurn = async (opts) => {
      r.runs.push(opts);
      return { replyText: replies.shift() ?? '' };
    };
    r.t.fire('session_start', r.ctx);
    await vi.advanceTimersByTimeAsync(50);
    expect(r.runs).toHaveLength(2);
    expect(r.posts().at(-1)).toMatchObject({ state: 'complete', text: 'agora sim' });
    await r.t.fire('session_shutdown', r.ctx);

    const empty = rig();
    empty.ctx.runEphemeralTurn = async (opts) => {
      empty.runs.push(opts);
      return { replyText: '  ' };
    };
    empty.t.fire('session_start', empty.ctx);
    await vi.advanceTimersByTimeAsync(50);
    expect(empty.runs).toHaveLength(2);
    expect(empty.posts().some((b) => b?.state === 'complete')).toBe(false);
    expect(empty.posts().at(-1)).toMatchObject({ state: 'failed', error: expect.stringContaining('sem texto') });
    await empty.t.fire('session_shutdown', empty.ctx);
  });

  it('sem runEphemeralTurn no contexto: ack ok: false com o motivo e nada vai a /api/omp/aside', async () => {
    const r = rig({ noEphemeral: true });
    r.t.fire('session_start', r.ctx);
    await vi.advanceTimersByTimeAsync(50);
    expect(r.acks()[0]?.results).toEqual([{ id: 'a1', ok: false, error: 'este omp não faz perguntas paralelas pela extensão (atualize o omp)' }]);
    await vi.advanceTimersByTimeAsync(2_000);
    expect(r.posts()).toEqual([]);
    await r.t.fire('session_shutdown', r.ctx);
  });

  it('uma segunda pergunta durante a primeira dá ack ok: false', async () => {
    const r = rig({ items: [REQ, { ...REQ, turnId: 'q-2', index: 1 }] });
    r.t.fire('session_start', r.ctx);
    await vi.advanceTimersByTimeAsync(50);
    expect(r.acks()[0]?.results).toEqual([
      { id: 'a1', ok: true },
      { id: 'a2', ok: false, error: 'já há uma pergunta paralela em andamento' },
    ]);
    expect(r.runs).toHaveLength(1);
    r.turn.resolve({ replyText: 'ok' });
    await vi.advanceTimersByTimeAsync(50);
    await r.t.fire('session_shutdown', r.ctx);
  });

  it('fechar a sessão ou trocar de conversa aborta a pergunta em andamento', async () => {
    const r = rig();
    r.t.fire('session_start', r.ctx);
    await vi.advanceTimersByTimeAsync(50);
    r.t.fire('session_switch', makeCtx({ id: 'sess-2' }), { reason: 'new' });
    expect(r.runs[0].signal?.aborted).toBe(true);
    r.turn.reject(new Error('abortado'));
    await vi.advanceTimersByTimeAsync(50);
    // o fim da pergunta vai com o id da sessão em que ela foi feita
    expect(r.posts().at(-1)).toMatchObject({ sessionId: 'sess-1', turnId: 'q-1', state: 'cancelled' });
    await r.t.fire('session_shutdown', makeCtx({ id: 'sess-2' }));

    const s = rig();
    s.t.fire('session_start', s.ctx);
    await vi.advanceTimersByTimeAsync(50);
    await s.t.fire('session_shutdown', s.ctx);
    expect(s.runs[0].signal?.aborted).toBe(true);
    s.turn.reject(new Error('abortado'));
    await vi.advanceTimersByTimeAsync(50);
  });

  it('Habblaud fora do ar durante a resposta: nenhuma rejeição escapa e a pergunta termina', async () => {
    const escaped: unknown[] = [];
    const onRejection = (e: unknown) => void escaped.push(e);
    process.on('unhandledRejection', onRejection);
    try {
      const r = rig({ asideAnswer: () => 'down' });
      r.t.fire('session_start', r.ctx);
      await vi.advanceTimersByTimeAsync(50);
      r.runs[0].onTextDelta?.('texto');
      await vi.advanceTimersByTimeAsync(1_500);
      r.turn.resolve({ replyText: 'texto' });
      await vi.advanceTimersByTimeAsync(50);
      expect(r.posts().length).toBeGreaterThan(1);
      await r.t.fire('session_shutdown', r.ctx);
      await vi.advanceTimersByTimeAsync(10);
    } finally {
      process.off('unhandledRejection', onRejection);
    }
    expect(escaped).toEqual([]);
  });

  it('parseInbox: aside válido entra com o texto vazio; aside fora do formato entra sem aside (vira "mensagem vazia")', () => {
    const body = JSON.stringify({
      messages: [
        { id: 'a', text: '', aside: { ...REQ, history: [{ question: 'x', answer: 'y', createdAt: 1, updatedAt: 2 }, { question: 5 }] } },
        { id: 'b', text: '', aside: { topicId: 't', turnId: 'q', index: 'zero', question: 'p', history: [] } },
        { id: 'c', text: '', aside: 'não' },
      ],
    });
    expect(parseInbox(body)).toEqual([
      { id: 'a', text: '', aside: { ...REQ, history: [{ question: 'x', answer: 'y', createdAt: 1, updatedAt: 2 }] } },
      { id: 'b', text: '' },
      { id: 'c', text: '' },
    ]);
  });
});
