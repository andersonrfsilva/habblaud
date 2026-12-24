// Eventos do mod do Habblaud no Command Code (mod/habblaud-commandcode/habblaud.ts) para POST /api/commandcode/events.
// Módulo compartilhado: o mod monta o corpo com estes tipos e o servidor (server/commandcode/http.ts) o valida com
// parseCommandCodeEvent. Sem dependências: o mod roda no Node do `cmd`, fora do projeto.
import { COMMANDCODE_MODEL, type ContextUsage } from './types';
import { OMP_COMMANDS_MAX, OMP_SKILL_DESCRIPTION_MAX, OMP_SKILLS_MAX, parseOmpCommandName, parseOmpSkillName, PREDICTION_MAX, PREDICTIONS_MAX, type OmpSkill } from './omp-events';
import { modelPrice, parseModelPrices, type ModelPrices } from './model-prices';

export const COMMANDCODE_EVENT_KINDS = [
  'session_start',
  'session_end',
  'run_start',
  'run_end',
  'tool_running',
  'tool_done',
  'permission_requested',
  'permission_resolved',
  'heartbeat',
  'compaction',
  'subagent',
  'live_probe',
  'live_text',
  'skills_catalog',
  'queue',
  'prediction',
  'suggest_models',
] as const;

export type CommandCodeEventKind = (typeof COMMANDCODE_EVENT_KINDS)[number];

/** Intervalo do batimento do mod. */
export const COMMANDCODE_HEARTBEAT_MS = 10_000;
/** Sem evento do mod por este tempo, a sessão que tinha mod é dada como encerrada (o mesmo prazo do omp). */
export const COMMANDCODE_HEARTBEAT_LOST_MS = 30_000;
/** Id de sessão do Command Code (uuid do nome do arquivo .jsonl). */
export const COMMANDCODE_SESSION_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
/** Níveis que `cmd.setEffort` aceita (a união dos `reasoningEfforts` do catálogo do Command Code 1.93). */
export const COMMANDCODE_EFFORT_LEVELS = ['off', 'low', 'medium', 'high', 'xhigh', 'max'] as const;
/** Comandos que o mod roda pela API (POST /api/messages/control {command}); `/clear` não roda por cmd.prompt.submit. */
export const COMMANDCODE_COMMANDS = ['compact'] as const;
export type CommandCodeCommand = (typeof COMMANDCODE_COMMANDS)[number];

/** Teto do texto ao vivo de uma mensagem. */
export const COMMANDCODE_LIVE_TEXT_MAX = 32_000;

/** Fila de mensagens que o evento leva. */
export const COMMANDCODE_QUEUE_MAX = 20;
export const COMMANDCODE_QUEUE_TEXT_MAX = 300;

/** Mensagem do app à espera do agente; `id` é o devolvido por POST /api/messages. */
export interface CommandCodeQueued {
  id: string;
  text: string;
}

/** Teto do plano gravado na conversa (linha `habblaud-notice`, kind `plan`). */
export const COMMANDCODE_PLAN_MAX = 40_000;

/** Id de pane do tmux (`$TMUX_PANE`). */
export const COMMANDCODE_PANE = /^%\d{1,9}$/;

/** Ferramenta em execução ou concluída; os valores de texto da entrada já vêm cortados. */
export interface CommandCodeTool {
  id: string;
  name: string;
  input: Record<string, string | number | boolean>;
}

/** Sugestões da próxima mensagem: teto de chamadas por dia, somando todas as sessões. */
export const COMMANDCODE_SUGGEST_DAILY_MAX = 500;
/** Por que o mod não pôde sugerir: preço acima do teto, sem retenção zero, modelo não conferido no catálogo ou sem resposta. */
export const COMMANDCODE_SUGGEST_BLOCKS = ['price', 'zdr', 'catalog', 'failed'] as const;
export type CommandCodeSuggestBlock = (typeof COMMANDCODE_SUGGEST_BLOCKS)[number];
/** O mesmo, mais o limite do dia (decidido pelo servidor). */
export type CommandCodeSuggestionsBlocked = CommandCodeSuggestBlock | 'limit';

/** Modelo das sugestões e preço (US$ por 1M de tokens): na lista, o de agora; na escolha, o teto. */
export interface CommandCodeSuggestModel {
  id: string;
  input: number;
  output: number;
}
/** O pedido do servidor ao mod; `suggest: true` é o padrão. */
export interface CommandCodeSuggestRequest {
  model: string;
  maxInput: number;
  maxOutput: number;
}
/** Sem escolha do dono. */
export const COMMANDCODE_SUGGEST_DEFAULT: Readonly<CommandCodeSuggestModel> = { id: 'Qwen/Qwen3.7-Flash', input: 0.03, output: 0.13 };

export const isSuggestPrice = (v: unknown): v is number => typeof v === 'number' && Number.isFinite(v) && v >= 0;

export function parseSuggestModel(raw: unknown): CommandCodeSuggestModel | undefined {
  const r = raw && typeof raw === 'object' && !Array.isArray(raw) ? (raw as Record<string, unknown>) : undefined;
  if (!r || typeof r.id !== 'string' || !COMMANDCODE_MODEL.test(r.id) || !isSuggestPrice(r.input) || !isSuggestPrice(r.output)) return undefined;
  return { id: r.id, input: r.input, output: r.output };
}

export interface CommandCodeEvent {
  event: CommandCodeEventKind;
  sessionId: string;
  /** Caminho do .jsonl da sessão, quando o mod o conhece. */
  sessionFile?: string;
  cwd?: string;
  /** Membro do elenco pedido pela sessão (HABBLAUD_CAST). */
  cast?: string;
  model?: string;
  effort?: string;
  context?: ContextUsage;
  tool?: CommandCodeTool;
  /** session_start: ids de `command-code --list-models`. */
  models?: string[];
  /** session_start: preço (US$ por 1M tokens) dos ids de `models` que têm preço no catálogo do Command Code. */
  prices?: ModelPrices;
  /** session_start: só ids cujo catálogo informa zdr: false. Ausência não garante retenção zero. */
  nonZdrModels?: string[];
  /** session_start e heartbeat: o agente está parado (cmd.isIdle()); corrige o estado se um run_start/run_end se perdeu. */
  idle?: boolean;
  /** session_start e heartbeat: processo do `cmd` e pane do tmux onde ele roda. */
  pid?: number;
  pane?: string;
  /** session_start e heartbeat: o mod conferiu o terminal e pode parar o turno na hora (Esc pelo tmux). */
  stopNow?: true;
  /** compaction: andamento do /compact pedido pelo Habblaud. subagent: início, ferramenta e fim. */
  phase?: 'start' | 'done' | 'failed' | 'tool' | 'stop';
  /** subagent: id da chamada que o criou, o tipo e (fase `tool`, em `tool`) a ferramenta que ele pediu. */
  id?: string;
  type?: string;
  /** live_text: a mensagem em andamento e o texto acumulado dela. */
  streamId?: string;
  text?: string;
  /** run_end: `result.stopReason` do `cmd`. */
  stopReason?: string;
  /** run_end com erro e compaction que falhou: texto em uma linha, já mascarado. */
  error?: string;
  /** skills_catalog: as skills que a sessão enxerga (limites do omp). */
  skills?: OmpSkill[];
  /** skills_catalog: os comandos `/` que o app oferece, sem a barra. Ausente = mod antigo. */
  commands?: OmpSkill[];
  /** prediction: as sugestões da próxima mensagem (vazio = o modelo não sugeriu nada)... */
  predictions?: string[];
  /** ...ou o motivo de não ter chamado o modelo (um dos dois). */
  blocked?: CommandCodeSuggestBlock;
  /** suggest_models: os modelos da sessão que podem sugerir (retenção zero e preço no catálogo). */
  suggestModels?: CommandCodeSuggestModel[];
  /** queue, session_start e heartbeat: a fila inteira de mensagens. Ausente = mod antigo. */
  queue?: CommandCodeQueued[];
  /** Quando aconteceu, em ms desde 1970, no relógio de quem mandou. */
  at: number;
}

const ID_MAX = 200;
const PATH_MAX = 4_096;
const MODELS_MAX = 1_000;
const TOOL_FIELDS_MAX = 20;
/** Corte dos textos da entrada de uma ferramenta (o mod corta antes; o servidor confere). */
export const COMMANDCODE_TOOL_TEXT_MAX = 2_000;

type Rec = Record<string, unknown>;

const EVENT_FIELDS: Record<keyof CommandCodeEvent, true> = { event: true, sessionId: true, sessionFile: true, cwd: true, cast: true, model: true, effort: true, context: true, tool: true, models: true, prices: true, nonZdrModels: true, idle: true, pid: true, pane: true, phase: true, stopReason: true, error: true, id: true, type: true, streamId: true, text: true, stopNow: true, skills: true, commands: true, predictions: true, blocked: true, suggestModels: true, queue: true, at: true };

function rec(v: unknown): Rec | undefined {
  return v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : undefined;
}

function str(v: unknown, max: number): string | undefined {
  return typeof v === 'string' && v.trim() && v.length <= max ? v.trim() : undefined;
}

function isTokenCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

/**
 * Ids de modelo da saída de `command-code --list-models`: linhas `id   descrição` sob títulos de grupo. Os modelos
 * abertos vêm como `fornecedor/id` e os da Anthropic, OpenAI e Google sem barra (`claude-sonnet-5-5`); os títulos
 * ("Open Source") e a primeira linha ("Available models  ·  107 models") não têm dois espaços logo depois da 1ª palavra.
 */
export function parseCommandCodeModels(stdout: string): string[] {
  const out: string[] = [];
  for (const line of stdout.split('\n')) {
    // Depois deste título só vêm modelos que rodam sem tela (`-p`), fora do seletor.
    if (line.startsWith('Decision models')) break;
    // O id não termina em ":" ("Docs:  https://…" no rodapé).
    const m = /^([A-Za-z0-9][\w.:/-]*[\w.-])\s{2,}\S/.exec(line);
    if (m && m[1].length <= ID_MAX && !out.includes(m[1])) out.push(m[1]);
  }
  return out;
}

/** Catálogo público de modelos do Command Code (preços em US$ por 1M tokens); o mod o lê, nunca o servidor. */
export const COMMANDCODE_CATALOG_URL = 'https://api.commandcode.ai/provider/v1/models?view=client';

/**
 * Preços admitem correspondência pelo último segmento. Retenção exige o id inteiro: provedores
 * diferentes podem oferecer o mesmo modelo com políticas distintas.
 */
export function matchCommandCodeCatalog(models: string[], catalog: unknown): Pick<CommandCodeEvent, 'prices' | 'nonZdrModels'> {
  const list = Array.isArray(catalog) ? catalog : rec(catalog) && Array.isArray(rec(catalog)!.data) ? (rec(catalog)!.data as unknown[]) : [];
  const full = new Map<string, ModelPrices[string]>();
  const last = new Map<string, ModelPrices[string]>();
  const nonZdr = new Set<string>();
  for (const item of list) {
    const r = rec(item);
    if (typeof r?.id !== 'string') continue;
    const id = r.id.toLowerCase();
    if (r.zdr === false) nonZdr.add(id);
    const pr = rec(r?.pricing);
    const price = pr && modelPrice({ input: pr.inputCost, output: pr.outputCost });
    if (!price) continue;
    if (!full.has(id)) full.set(id, price);
    const seg = id.slice(id.lastIndexOf('/') + 1);
    if (!last.has(seg)) last.set(seg, price);
  }
  const prices: ModelPrices = {};
  const nonZdrModels: string[] = [];
  for (const m of models) {
    const id = m.toLowerCase();
    const price = full.get(id) ?? last.get(id.slice(id.lastIndexOf('/') + 1));
    if (price) prices[m] = price;
    if (nonZdr.has(id)) nonZdrModels.push(m);
  }
  return { ...(Object.keys(prices).length ? { prices } : {}), ...(nonZdrModels.length ? { nonZdrModels } : {}) };
}

function parseSkills(raw: unknown, max = OMP_SKILLS_MAX, parseName = parseOmpSkillName): OmpSkill[] | undefined {
  if (!Array.isArray(raw) || raw.length > max) return undefined;
  const seen = new Set<string>();
  const out: OmpSkill[] = [];
  for (const item of raw) {
    const r = rec(item);
    const name = parseName(r?.name);
    if (!r || !name || seen.has(name) || Object.keys(r).some((k) => k !== 'name' && k !== 'description')) return undefined;
    seen.add(name);
    if (r.description === undefined) out.push({ name });
    else {
      const d = r.description;
      if (typeof d !== 'string' || !d.trim() || d.length > OMP_SKILL_DESCRIPTION_MAX || /[\p{Cc}\p{Zl}\p{Zp}]/u.test(d)) return undefined;
      out.push({ name, description: d });
    }
  }
  return out;
}

function parseQueue(raw: unknown): CommandCodeQueued[] | undefined {
  if (!Array.isArray(raw) || raw.length > COMMANDCODE_QUEUE_MAX) return undefined;
  const out: CommandCodeQueued[] = [];
  for (const item of raw) {
    const r = rec(item);
    const id = str(r?.id, ID_MAX);
    if (!r || !id || typeof r.text !== 'string' || r.text.length > COMMANDCODE_QUEUE_TEXT_MAX) return undefined;
    out.push({ id, text: r.text });
  }
  return out;
}

/** Valida o corpo de POST /api/commandcode/events: qualquer campo fora do formato = undefined (400). */
export function parseCommandCodeEvent(raw: unknown): CommandCodeEvent | undefined {
  const r = rec(raw);
  if (!r || typeof r.event !== 'string' || !(COMMANDCODE_EVENT_KINDS as readonly string[]).includes(r.event)) return undefined;
  if (typeof r.sessionId !== 'string' || !COMMANDCODE_SESSION_ID.test(r.sessionId)) return undefined;
  if (typeof r.at !== 'number' || !Number.isFinite(r.at)) return undefined;
  if (Object.keys(r).some((k) => !Object.hasOwn(EVENT_FIELDS, k))) return undefined;
  const out: CommandCodeEvent = { event: r.event as CommandCodeEventKind, sessionId: r.sessionId.toLowerCase(), at: r.at };
  const opt = (key: 'sessionFile' | 'cwd' | 'model' | 'effort' | 'stopReason' | 'error', max: number): boolean => {
    if (r[key] === undefined) return true;
    const v = str(r[key], max);
    if (!v) return false;
    out[key] = v;
    return true;
  };
  if (!opt('sessionFile', PATH_MAX) || !opt('cwd', PATH_MAX) || !opt('model', ID_MAX) || !opt('effort', 40)) return undefined;
  const presence = r.event === 'session_start' || r.event === 'heartbeat';
  if (r.idle !== undefined) {
    if (!presence || typeof r.idle !== 'boolean') return undefined;
    out.idle = r.idle;
  }
  if (r.pid !== undefined) {
    if (!presence || !isTokenCount(r.pid) || r.pid <= 1) return undefined;
    out.pid = r.pid;
  }
  if (r.pane !== undefined) {
    if (!presence || typeof r.pane !== 'string' || !COMMANDCODE_PANE.test(r.pane)) return undefined;
    out.pane = r.pane;
  }
  if (r.stopNow !== undefined) {
    if (!presence || r.stopNow !== true) return undefined;
    out.stopNow = true;
  }
  if (r.event === 'compaction') {
    if (r.phase !== 'start' && r.phase !== 'done' && r.phase !== 'failed') return undefined;
    out.phase = r.phase;
  } else if (r.event === 'subagent') {
    if (r.phase !== 'start' && r.phase !== 'tool' && r.phase !== 'stop') return undefined;
    const id = str(r.id, ID_MAX);
    const type = r.type === undefined ? undefined : str(r.type, 120);
    if (!id || (r.type !== undefined && !type) || (r.phase === 'tool' && r.tool === undefined)) return undefined;
    out.phase = r.phase;
    out.id = id;
    if (type) out.type = type;
  } else if (r.phase !== undefined) return undefined;
  if (r.event !== 'subagent' && (r.id !== undefined || r.type !== undefined)) return undefined;
  if (r.event === 'live_text') {
    if (typeof r.streamId !== 'string' || !/^\d{1,16}:\d{1,10}$/.test(r.streamId)) return undefined;
    if (typeof r.text !== 'string' || !r.text || r.text.length > COMMANDCODE_LIVE_TEXT_MAX) return undefined;
    out.streamId = r.streamId;
    out.text = r.text;
  } else if (r.streamId !== undefined || r.text !== undefined) return undefined;
  if (r.stopReason !== undefined && (r.event !== 'run_end' || !opt('stopReason', 40))) return undefined;
  if (r.error !== undefined && ((r.event !== 'run_end' && r.event !== 'compaction') || !opt('error', 500))) return undefined;
  if (r.cast !== undefined) {
    if (typeof r.cast !== 'string' || !/^[a-z0-9-]{1,40}$/.test(r.cast)) return undefined;
    out.cast = r.cast;
  }
  if (r.context !== undefined) {
    const c = rec(r.context);
    if (!c || !isTokenCount(c.tokens) || !isTokenCount(c.window) || c.window <= 0) return undefined;
    out.context = { tokens: c.tokens, window: c.window };
  }
  if (r.tool !== undefined) {
    const t = rec(r.tool);
    const id = str(t?.id, ID_MAX);
    const name = str(t?.name, ID_MAX);
    const input = rec(t?.input);
    if (!t || !id || !name || !input || Object.keys(input).length > TOOL_FIELDS_MAX) return undefined;
    for (const v of Object.values(input)) {
      if (typeof v === 'string' ? v.length > COMMANDCODE_TOOL_TEXT_MAX : typeof v !== 'number' && typeof v !== 'boolean') return undefined;
    }
    out.tool = { id, name, input: input as CommandCodeTool['input'] };
  }
  if (r.models !== undefined) {
    if (r.event !== 'session_start' || !Array.isArray(r.models) || r.models.length > MODELS_MAX) return undefined;
    const models = r.models.map((m) => str(m, ID_MAX));
    if (models.some((m) => !m)) return undefined;
    out.models = models as string[];
  }
  if (r.prices !== undefined) {
    const prices = out.models && parseModelPrices(r.prices, out.models);
    if (!prices) return undefined;
    out.prices = prices;
  }
  if (r.nonZdrModels !== undefined) {
    if (!out.models || !Array.isArray(r.nonZdrModels) || r.nonZdrModels.length > out.models.length) return undefined;
    const allowed = new Set(out.models);
    if (!r.nonZdrModels.every((id) => allowed.delete(id))) return undefined;
    out.nonZdrModels = r.nonZdrModels;
  }
  if (r.skills !== undefined) {
    if (r.event !== 'skills_catalog') return undefined;
    const skills = parseSkills(r.skills);
    if (!skills) return undefined;
    out.skills = skills;
  }
  if (r.commands !== undefined) {
    if (r.event !== 'skills_catalog') return undefined;
    const commands = parseSkills(r.commands, OMP_COMMANDS_MAX, parseOmpCommandName);
    if (!commands) return undefined;
    out.commands = commands;
  }
  if (r.event === 'prediction') {
    const { predictions: list, blocked } = r;
    if ((list === undefined) === (blocked === undefined)) return undefined;
    if (blocked !== undefined) {
      if (!(COMMANDCODE_SUGGEST_BLOCKS as readonly unknown[]).includes(blocked)) return undefined;
      out.blocked = blocked as CommandCodeSuggestBlock;
    } else {
      if (!Array.isArray(list) || list.length > PREDICTIONS_MAX) return undefined;
      if (!list.every((p) => typeof p === 'string' && !!p.trim() && p.length <= PREDICTION_MAX && !/[\r\n]/.test(p))) return undefined;
      out.predictions = list as string[];
    }
  } else if (r.predictions !== undefined || r.blocked !== undefined) return undefined;
  if (r.event === 'suggest_models') {
    if (!Array.isArray(r.suggestModels) || r.suggestModels.length > MODELS_MAX) return undefined;
    const list = r.suggestModels.map(parseSuggestModel);
    if (list.some((m) => !m)) return undefined;
    out.suggestModels = list as CommandCodeSuggestModel[];
  } else if (r.suggestModels !== undefined) return undefined;
  if (r.queue !== undefined) {
    if (!presence && r.event !== 'queue') return undefined;
    const queue = parseQueue(r.queue);
    if (!queue) return undefined;
    out.queue = queue;
  }
  if ((out.event === 'tool_running' || out.event === 'tool_done') && !out.tool) return undefined;
  if ((out.event === 'skills_catalog' && !out.skills) || (out.event === 'queue' && !out.queue)) return undefined;
  return out;
}
