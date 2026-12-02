// Mod do Habblaud para o Command Code (`cmd`, API de mods 1.93): carregado de ~/.commandcode/mods/habblaud.ts (o
// instalador, scripts/commandcode-install.ts, grava lá uma linha que reexporta este arquivo) ou por
// `command-code --mod <este arquivo>`. Roda no Node do `cmd` (TypeScript sem build), fora do projeto: usa node:*,
// fetch e módulos compartilhados do Habblaud, sem dependências externas. Faz pelo Command Code o que
// mod/habblaud-omp/habblaud.ts faz pelo omp, sem tocar no terminal:
//
// 1. Eventos: início e fim da sessão, turnos (run_start/run_end), ferramentas e pedidos de permissão viram
//    POST http://127.0.0.1:<porta>/api/commandcode/events (um CommandCodeEvent, ver shared/commandcode-events.ts),
//    mais um batimento a cada 10 s com o estado (parado/ocupado), o modelo, o raciocínio e o uso de contexto. Sem
//    evento por 30 s o servidor dá a sessão como encerrada. A lista de modelos (`command-code --list-models`) vai só
//    no início, guardada. Porta: HABBLAUD_PORT › ~/.habblaud/commandcode-mod.json {"port"} › 4747, só 127.0.0.1.
//    Prazo de 2 s por pedido; eventos em fila, um de cada vez, sem acumular com o Habblaud fora do ar.
// 2. Mensagens: laço POST /api/mod/inbox → entrega → POST /api/mod/inbox/ack, a cada 2 s parado, 5 s ocupado e 30 s
//    com o Habblaud fora do ar ou sem as mensagens ligadas (403). Com o agente parado a mensagem inicia um turno
//    (cmd.sendUserMessage); ocupado, entra como 'follow-up' (padrão) ou 'steer'. Um pedido de aprovação aberto no
//    terminal não é tocado: a mensagem espera na fila do `cmd`.
// 3. Controles: `stop` para DEPOIS da etapa atual (a API não tem abort): shouldStopAfterTurn devolve true e
//    beforeToolCall bloqueia as ferramentas que faltam, até o run_end. `model` (cmd.setModel), `thinking`
//    (cmd.setEffort) e o comando `compact` (cmd.sessions.compact). Nova conversa e retomar não existem pela API.
// 4. Permissões, só com HABBLAUD_COMMANDCODE_PERMISSOES=1 no ambiente do `cmd`: onPermissionRequest registra o pedido
//    no Habblaud (POST /api/permissions, provider "commandcode") e espera a decisão até
//    HABBLAUD_COMMANDCODE_PERMISSAO_MS (120 000 por padrão); enquanto espera, o terminal não mostra o diálogo. Sem
//    resposta, Habblaud fora do ar ou "responder no terminal": retira o pedido e devolve a decisão ao terminal. Pedido
//    de segurança (isSafetyPrompt): o `cmd` ignora 'allow', então decide só o terminal.
// 5. Elenco: HABBLAUD_CAST escolhe o membro pedido pela sessão, informado no início e no batimento.
//
// Regras: o `cmd` recarrega o mod a cada arquivo gravado na pasta dele, então este mod NUNCA grava em disco; nenhum
// erro chega ao `cmd` (com HABBLAUD_HOOK_DEBUG=1, vai ao stderr). Textos que vão ao modelo ou ao terminal são em
// português fixo: o mod roda fora do Habblaud, sem o tr().
import { existsSync, readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import {
  COMMANDCODE_CATALOG_URL,
  COMMANDCODE_HEARTBEAT_MS,
  COMMANDCODE_TOOL_TEXT_MAX,
  matchCommandCodePrices,
  parseCommandCodeModels,
  type CommandCodeEvent,
  type CommandCodeEventKind,
  type CommandCodeTool,
} from '../../shared/commandcode-events';
import type { ModelPrices } from '../../shared/model-prices';

export const DEFAULT_PORT = 4747;
export const FETCH_TIMEOUT_MS = 2_000;
const CATALOG_TIMEOUT_MS = 5_000;
export const INBOX_IDLE_MS = 2_000;
export const INBOX_BUSY_MS = 5_000;
export const INBOX_OFFLINE_MS = 30_000;
export const ACK_RETRY_MS: readonly number[] = [300, 1_000, 3_000];
export const DEFAULT_PERMISSION_MS = 120_000;
/** Duração de cada long-poll de GET /api/permissions/:id/wait (s): o servidor corta em 25 s. */
const POLL_SECONDS = 25;
const MAX_QUEUE = 32;
const MAX_REASON = 500;
const TOOL_FIELDS_MAX = 20;
export const STOP_CONTEXT = 'Interrompido pelo usuário no Habblaud.';
export const SESSION_CHANGED = 'a conversa mudou antes da entrega';

type Rec = Record<string, unknown>;

interface Disposable {
  dispose(): void;
}

/** O pedaço da API de mods do Command Code que este mod usa (ModApi, `export default function (cmd)`). */
export interface CmdApi {
  readonly cwd: string;
  hooks(hooks: Rec): Disposable;
  on(event: string, handler: (payload: Rec) => void): Disposable;
  sendUserMessage(content: string, opts?: { deliverAs?: 'steer' | 'follow-up' }): void;
  isIdle(): boolean;
  setModel(model: string): void;
  setEffort(effort: string): void;
  getModel(): string | undefined;
  getEffort(): string | undefined;
  getContextUsage(): { tokens: number | null; contextWindow: number; percent: number | null } | undefined;
  exec(opts: { command: string; args?: string[] }): Promise<{ stdout: string; stderr: string; code: number }>;
  sessions: { compact(): Promise<unknown> };
  clock: { every(ms: number, fn: () => void): Disposable; after(ms: number, fn: () => void): Disposable };
}

export interface Deps {
  env: NodeJS.ProcessEnv;
  home: string;
  fetch: typeof fetch;
  now: () => number;
}

export interface InboxItem {
  id: string;
  text: string;
  deliverAs?: unknown;
  control?: { model?: string; thinking?: string; command?: string; stop?: boolean; resume?: string };
}

export interface AckResult {
  id: string;
  ok: boolean;
  error?: string;
}

interface Reply {
  status: number;
  text: string;
}

const rec = (v: unknown): Rec | undefined => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : undefined);

function validPort(n: unknown): number | undefined {
  return typeof n === 'number' && Number.isInteger(n) && n > 0 && n < 65_536 ? n : undefined;
}

/** Arquivo da porta (o instalador grava): fora da pasta do mod, para não disparar a recarga automática do `cmd`. */
export function configPath(home: string): string {
  return join(home, '.habblaud', 'commandcode-mod.json');
}

/** Porta do Habblaud: HABBLAUD_PORT › commandcode-mod.json › padrão. Lida a cada pedido. */
export function portOf(env: NodeJS.ProcessEnv, home: string): number {
  const fromEnv = validPort(Number.parseInt(env.HABBLAUD_PORT ?? '', 10));
  if (fromEnv) return fromEnv;
  try {
    const p = configPath(home);
    if (existsSync(p)) {
      const port = validPort(rec(JSON.parse(readFileSync(p, 'utf8')))?.port);
      if (port) return port;
    }
  } catch {
    // arquivo ilegível: porta padrão
  }
  return DEFAULT_PORT;
}

/** Prazo da espera por uma decisão do Habblaud (HABBLAUD_COMMANDCODE_PERMISSAO_MS, 5 s a 24 h). */
export function permissionMs(env: NodeJS.ProcessEnv): number {
  const n = Number.parseInt(env.HABBLAUD_COMMANDCODE_PERMISSAO_MS ?? '', 10);
  return Number.isFinite(n) && n >= 5_000 && n <= 86_400_000 ? n : DEFAULT_PERMISSION_MS;
}

/** Entrada de uma ferramenta no formato do evento: só os campos de cima, textos cortados. */
export function toolInput(input: unknown): CommandCodeTool['input'] {
  const out: CommandCodeTool['input'] = {};
  for (const [k, v] of Object.entries(rec(input) ?? {}).slice(0, TOOL_FIELDS_MAX)) {
    if (typeof v === 'number' || typeof v === 'boolean') out[k] = v;
    else {
      const text = typeof v === 'string' ? v : JSON.stringify(v) ?? '';
      out[k] = text.length > COMMANDCODE_TOOL_TEXT_MAX ? `${text.slice(0, COMMANDCODE_TOOL_TEXT_MAX - 1)}…` : text;
    }
  }
  return out;
}

/** Resposta de POST /api/mod/inbox; fora do formato = undefined (vale "fora do ar"). Item sem id fica de fora. */
export function parseInbox(text: string): InboxItem[] | undefined {
  let list: unknown;
  try {
    list = rec(JSON.parse(text))?.messages;
  } catch {
    return undefined;
  }
  if (!Array.isArray(list)) return undefined;
  const out: InboxItem[] = [];
  for (const item of list) {
    const m = rec(item);
    if (!m || typeof m.id !== 'string' || !m.id) continue;
    const msg: InboxItem = { id: m.id, text: typeof m.text === 'string' ? m.text : '' };
    if ('deliverAs' in m) msg.deliverAs = m.deliverAs;
    const c = rec(m.control);
    if (c) {
      msg.control = {};
      if (typeof c.model === 'string' && c.model) msg.control.model = c.model;
      if (typeof c.thinking === 'string' && c.thinking) msg.control.thinking = c.thinking;
      if (typeof c.command === 'string' && c.command) msg.control.command = c.command;
      if (c.stop === true) msg.control.stop = true;
      if (typeof c.resume === 'string' && c.resume) msg.control.resume = c.resume;
    }
    out.push(msg);
  }
  return out;
}

function reasonText(raw: unknown, fallback: string): string {
  const msg = raw instanceof Error ? raw.message : typeof raw === 'string' ? raw : '';
  const line = msg.replace(/[\u0000-\u001f\u007f]+/g, ' ').replace(/\s+/g, ' ').trim();
  if (!line) return fallback;
  return line.length > MAX_REASON ? `${line.slice(0, MAX_REASON - 1)}…` : line;
}

function sleep(ms: number, signal?: AbortSignal): Promise<void> {
  const { promise, resolve } = Promise.withResolvers<void>();
  if (signal?.aborted) {
    resolve();
    return promise;
  }
  const done = () => {
    clearTimeout(timer);
    signal?.removeEventListener('abort', done);
    resolve();
  };
  const timer = setTimeout(done, ms);
  signal?.addEventListener('abort', done, { once: true });
  return promise;
}

/** Corpo JSON de uma resposta 2xx como objeto; fora do formato = undefined. */
function jsonOf(r: Reply | undefined): Rec | undefined {
  if (!r || r.status < 200 || r.status >= 300) return undefined;
  try {
    return rec(JSON.parse(r.text));
  } catch {
    return undefined;
  }
}

function defaultDeps(): Deps {
  return { env: process.env, home: homedir(), fetch: globalThis.fetch.bind(globalThis), now: Date.now };
}

/** Monta o mod sobre a API `cmd`. Exportada para os testes (o `cmd` usa o `export default`). */
export function create(cmd: CmdApi, deps: Deps): void {
  const { env, home } = deps;
  const decisionMode = env.HABBLAUD_COMMANDCODE_PERMISSOES === '1';
  const debug = env.HABBLAUD_HOOK_DEBUG === '1';
  const cast = env.HABBLAUD_CAST && /^[a-z0-9-]{1,40}$/.test(env.HABBLAUD_CAST) ? env.HABBLAUD_CAST : undefined;

  let sessionId: string | undefined;
  let models: string[] | undefined;
  let prices: ModelPrices = {};
  /** O último evento não chegou: o próximo batimento vai como session_start (o Habblaud pode ter reiniciado). */
  let lost = false;
  /** STOP pedido: para depois da etapa atual e bloqueia as ferramentas que faltam, até o run_end. */
  let stopping = false;
  /** Pedidos de permissão em aberto (o terminal pode estar mostrando o diálogo). */
  let asking = 0;
  let inboxStarted = false;
  const inputs = new Map<string, unknown>();

  function warn(err: unknown): void {
    if (debug) process.stderr.write(`[habblaud] ${reasonText(err, 'erro')}\n`);
  }

  /** Nunca deixa um erro chegar ao `cmd`. */
  function safe<A extends unknown[], R>(fn: (...args: A) => R, fallback?: R): (...args: A) => R {
    return (...args: A) => {
      try {
        const out = fn(...args);
        if (out instanceof Promise) return out.catch((err: unknown) => (warn(err), fallback)) as R;
        return out;
      } catch (err) {
        warn(err);
        return fallback as R;
      }
    };
  }

  // ---- rede ----------------------------------------------------------------------------------

  async function request(method: 'GET' | 'POST', path: string, body?: unknown, signal?: AbortSignal, timeoutMs = FETCH_TIMEOUT_MS): Promise<Reply | undefined> {
    try {
      const timeout = AbortSignal.timeout(timeoutMs);
      const res = await deps.fetch(`http://127.0.0.1:${portOf(env, home)}${path}`, {
        method,
        headers: { accept: 'application/json', ...(body === undefined ? {} : { 'content-type': 'application/json' }) },
        ...(body === undefined ? {} : { body: JSON.stringify(body) }),
        signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
      });
      return { status: res.status, text: await res.text() };
    } catch (err) {
      warn(err);
      return undefined;
    }
  }

  const ok = (r: Reply | undefined): r is Reply => !!r && r.status >= 200 && r.status < 300;

  // ---- eventos (em fila: um de cada vez, na ordem) --------------------------------------------

  let queue: Promise<unknown> = Promise.resolve();
  let queued = 0;

  function state(): Partial<CommandCodeEvent> {
    const out: Partial<CommandCodeEvent> = { cwd: cmd.cwd };
    if (cast) out.cast = cast;
    try {
      const model = cmd.getModel();
      const effort = cmd.getEffort();
      if (model) out.model = model;
      if (effort) out.effort = effort;
      const u = cmd.getContextUsage();
      if (u && typeof u.tokens === 'number' && u.contextWindow > 0) out.context = { tokens: Math.round(u.tokens), window: Math.round(u.contextWindow) };
    } catch (err) {
      warn(err);
    }
    return out;
  }

  function emit(event: CommandCodeEventKind, extra: Partial<CommandCodeEvent> = {}, critical = false, id = sessionId): Promise<unknown> {
    if (!id || (queued >= MAX_QUEUE && !critical)) return Promise.resolve();
    const body: CommandCodeEvent = { event, sessionId: id, at: deps.now(), ...extra };
    queued++;
    const sent = queue
      .then(() => request('POST', '/api/commandcode/events', body))
      .then((r) => {
        lost = !ok(r);
      })
      .finally(() => queued--);
    queue = sent;
    return sent;
  }

  function sessionStart(): Promise<unknown> {
    return emit('session_start', { ...state(), ...(models?.length ? { models, ...(Object.keys(prices).length ? { prices } : {}) } : {}) }, true);
  }

  /** Preços do catálogo público (o `cmd` já fala com commandcode.ai); falhou = sem preços, só os ids. */
  async function loadPrices(list: string[]): Promise<ModelPrices> {
    try {
      const res = await deps.fetch(COMMANDCODE_CATALOG_URL, { headers: { accept: 'application/json' }, signal: AbortSignal.timeout(CATALOG_TIMEOUT_MS) });
      return res.ok ? matchCommandCodePrices(list, await res.json()) : {};
    } catch (err) {
      warn(err);
      return {};
    }
  }

  async function loadModels(): Promise<void> {
    if (models) return;
    // O mesmo Node e o mesmo script deste cmd: aberto pelo Habblaud, o PATH do serviço não tem ~/.local/bin.
    const script = process.argv[1];
    const r = script
      ? await cmd.exec({ command: process.execPath, args: [script, '--list-models'] })
      : await cmd.exec({ command: 'command-code', args: ['--list-models'] });
    const list = r.code === 0 ? parseCommandCodeModels(r.stdout) : [];
    if (!list.length) return;
    models = list;
    prices = await loadPrices(list);
    await sessionStart();
  }

  const heartbeat = safe(() => {
    if (!sessionId) return;
    if (lost) void sessionStart();
    else void emit('heartbeat', { ...state(), idle: cmd.isIdle() });
  });

  // ---- caixa de entrada ------------------------------------------------------------------------

  async function deliver(session: string, items: readonly InboxItem[]): Promise<AckResult[]> {
    let idle = cmd.isIdle();
    const out: AckResult[] = [];
    for (const m of items) {
      if (sessionId !== session) {
        out.push({ id: m.id, ok: false, error: SESSION_CHANGED });
        continue;
      }
      if (m.control) {
        out.push(await applyControl(m.id, m.control));
        continue;
      }
      if (!m.text.trim()) {
        out.push({ id: m.id, ok: false, error: 'mensagem vazia' });
        continue;
      }
      if (m.deliverAs !== undefined && m.deliverAs !== 'followUp' && m.deliverAs !== 'steer') {
        out.push({ id: m.id, ok: false, error: 'modo de entrega inválido' });
        continue;
      }
      try {
        if (idle) {
          cmd.sendUserMessage(m.text);
          idle = false;
        } else cmd.sendUserMessage(m.text, { deliverAs: m.deliverAs === 'steer' ? 'steer' : 'follow-up' });
        out.push({ id: m.id, ok: true });
      } catch (err) {
        out.push({ id: m.id, ok: false, error: reasonText(err, 'falha ao entregar a mensagem') });
      }
    }
    return out;
  }

  async function applyControl(id: string, control: NonNullable<InboxItem['control']>): Promise<AckResult> {
    try {
      if (control.stop) {
        if (cmd.isIdle()) return { id, ok: false, error: 'o agente já está parado' };
        stopping = true;
        return { id, ok: true };
      }
      if (control.resume || control.command === 'new') return { id, ok: false, error: 'o Command Code não abre nem retoma conversas pelo mod' };
      if (control.command) {
        if (control.command !== 'compact') return { id, ok: false, error: 'comando desconhecido' };
        if (!cmd.isIdle()) return { id, ok: false, error: 'o agente está trabalhando: espere o turno acabar' };
        await cmd.sessions.compact();
        return { id, ok: true };
      }
      if (control.model) cmd.setModel(control.model);
      if (control.thinking) cmd.setEffort(control.thinking);
      if (control.model || control.thinking) void emit('heartbeat', { ...state(), idle: cmd.isIdle() });
      return { id, ok: true };
    } catch (err) {
      return { id, ok: false, error: reasonText(err, 'falha ao aplicar a troca') };
    }
  }

  /** Confirma o lote; repete só com falha de rede ou 5xx (o servidor ignora ack repetido). */
  async function sendAck(session: string, results: readonly AckResult[]): Promise<void> {
    for (let attempt = 0; ; attempt++) {
      const r = await request('POST', '/api/mod/inbox/ack', { session, results });
      if (r && r.status < 500) return;
      const wait = ACK_RETRY_MS[attempt];
      if (wait === undefined) return;
      await sleep(wait);
    }
  }

  async function inboxRound(): Promise<void> {
    let next = INBOX_IDLE_MS;
    try {
      const session = sessionId;
      if (session) {
        next = cmd.isIdle() ? INBOX_IDLE_MS : INBOX_BUSY_MS;
        const res = await request('POST', '/api/mod/inbox', { session });
        const items = ok(res) ? parseInbox(res.text) : undefined;
        if (!items) next = INBOX_OFFLINE_MS;
        else if (items.length) await sendAck(session, await deliver(session, items));
      }
    } catch (err) {
      warn(err);
      next = INBOX_OFFLINE_MS;
    }
    cmd.clock.after(next, () => void inboxRound());
  }

  function startInbox(): void {
    if (inboxStarted) return;
    inboxStarted = true;
    void inboxRound();
  }

  // ---- permissões ------------------------------------------------------------------------------

  type Outcome = 'allow' | 'deny' | undefined;

  /** Long-poll até o Habblaud decidir, largar o pedido ou o prazo acabar. */
  async function waitDecision(id: string, signal: AbortSignal): Promise<Outcome> {
    while (!signal.aborted) {
      const res = await request('GET', `/api/permissions/${encodeURIComponent(id)}/wait?timeout=${POLL_SECONDS}`, undefined, signal, (POLL_SECONDS + 5) * 1_000);
      if (signal.aborted) return undefined;
      if (res?.status === 404) return undefined;
      const j = jsonOf(res);
      if (!j) {
        await sleep(1_000, signal);
        continue;
      }
      if (j.status === 'decided') return j.behavior === 'allow' ? 'allow' : j.behavior === 'deny' ? 'deny' : undefined;
      if (j.status === 'released') return undefined;
    }
    return undefined;
  }

  async function decide(toolName: string, input: unknown): Promise<Outcome> {
    const session = sessionId;
    if (!session) return undefined;
    const timeoutMs = permissionMs(env);
    const res = await request('POST', '/api/permissions', { provider: 'commandcode', session_id: session, tool_name: toolName, tool_input: toolInput(input), cwd: cmd.cwd, timeout_ms: timeoutMs });
    // 201 = registrado; `{skip}` (ninguém olhando, sessão desconhecida...) ou fora do ar: o terminal decide.
    const id = res?.status === 201 ? jsonOf(res)?.id : undefined;
    if (typeof id !== 'string') return undefined;
    const outcome = await waitDecision(id, AbortSignal.timeout(timeoutMs));
    // Sem decisão (prazo, "responder no terminal", Habblaud fora do ar): retira o pedido e o terminal decide.
    if (!outcome) await request('POST', `/api/permissions/${encodeURIComponent(id)}/decision`, { behavior: 'terminal' });
    return outcome;
  }

  const onPermissionRequest = safe(async (p: Rec): Promise<Outcome> => {
    const toolName = typeof p.toolName === 'string' ? p.toolName : 'ferramenta';
    asking++;
    void emit('permission_requested', { tool: { id: `perm-${deps.now()}`, name: toolName, input: toolInput(p.input) } });
    if (!decisionMode || p.isSafetyPrompt === true) return undefined;
    const outcome = await decide(toolName, p.input);
    if (outcome) resolved(toolName);
    return outcome;
  }, undefined);

  function resolved(name: string): void {
    if (asking <= 0) return;
    asking = 0;
    void emit('permission_resolved', { tool: { id: `perm-${deps.now()}`, name, input: {} } });
  }

  // ---- ligações --------------------------------------------------------------------------------

  cmd.hooks({
    onSessionStart: safe((p: Rec) => {
      const id = typeof p.sessionId === 'string' ? p.sessionId : undefined;
      if (!id) return;
      sessionId = id;
      stopping = false;
      startInbox();
      // Recarga do próprio mod (mesma sessão): só um batimento, sem duplicar o início.
      if (p.source === 'reload') return heartbeat();
      void sessionStart();
      void loadModels().catch(warn);
    }),
    onSessionEnd: safe((p: Rec) => {
      if (p.reason === 'reload' || !sessionId) return;
      void emit('session_end', {}, true);
      sessionId = undefined;
      stopping = false;
      asking = 0;
    }),
    shouldStopAfterTurn: () => stopping,
    beforeToolCall: () => (stopping ? { block: true, terminate: true, additionalContext: STOP_CONTEXT } : undefined),
    onPermissionRequest,
  });

  cmd.on('run_start', safe((p: Rec) => {
    if (typeof p.sessionId === 'string' && p.sessionId !== sessionId) {
      sessionId = p.sessionId;
      startInbox();
    }
    void emit('run_start', state());
  }));
  cmd.on('run_end', safe(() => {
    stopping = false;
    asking = 0;
    inputs.clear();
    void emit('run_end', state());
  }));
  cmd.on('tool_queued', safe((p: Rec) => {
    if (typeof p.toolCallId === 'string') inputs.set(p.toolCallId, p.input);
  }));
  const tool = (p: Rec): CommandCodeTool | undefined =>
    typeof p.toolCallId === 'string' && typeof p.toolName === 'string' ? { id: p.toolCallId, name: p.toolName, input: toolInput(inputs.get(p.toolCallId)) } : undefined;
  cmd.on('tool_running', safe((p: Rec) => {
    const t = tool(p);
    if (t) resolved(t.name);
    if (t) void emit('tool_running', { tool: t });
  }));
  cmd.on('tool_denied', safe((p: Rec) => resolved(typeof p.toolName === 'string' ? p.toolName : 'ferramenta')));
  for (const ev of ['tool_completed', 'tool_errored', 'tool_hook_blocked']) {
    cmd.on(ev, safe((p: Rec) => {
      const t = tool(p);
      if (typeof p.toolCallId === 'string') inputs.delete(p.toolCallId);
      if (t) void emit('tool_done', { tool: { ...t, input: {} } });
    }));
  }
  cmd.clock.every(COMMANDCODE_HEARTBEAT_MS, heartbeat);
}

export default function habblaud(cmd: CmdApi): void {
  try {
    create(cmd, defaultDeps());
  } catch {
    // nunca derruba o `cmd`
  }
}
