// Eventos da extensão do Habblaud no omp (mod/habblaud-omp/habblaud.ts) para POST /api/omp/events. Módulo
// compartilhado: a extensão monta o corpo com estes tipos e o servidor (server/omp/http.ts) o valida com
// parseOmpEvent. JavaScript puro de dependências: a extensão roda no Bun do omp, fora do projeto.
import type { ContextUsage, ProjectBinding } from './types';
import { parseModelPrices, type ModelPrices } from './model-prices';

export const OMP_EVENT_KINDS = [
  'session_start',
  'agent_start',
  'agent_end',
  'live_probe',
  'live_text',
  'tool_start',
  'tool_end',
  'approval_requested',
  'approval_resolved',
  'heartbeat',
  'session_shutdown',
  'sub_context',
  'prediction',
  'skills_catalog',
] as const;

export type OmpEventKind = (typeof OMP_EVENT_KINDS)[number];

/** Intervalo do batimento da extensão. */
export const OMP_HEARTBEAT_MS = 10_000;
/** Sem batimento por este tempo, a sessão que tinha extensão é dada como encerrada (crash, kill). */
export const OMP_HEARTBEAT_LOST_MS = 30_000;

/** Tamanho máximo de um snapshot parcial (unidades UTF-16). */
export const OMP_LIVE_TEXT_MAX = 32_000;

/**
 * Comandos do omp que o terminal do Habblaud dispara (POST /api/messages/control {command}): id -> o que é digitado
 * no omp, em ordem. O botão mostra `/${id}`. O /shake do omp aceita um modo por vez, então o `shake` roda os dois.
 */
export const OMP_COMMANDS = { new: ['/new'], shake: ['/shake elide', '/shake thinking'], advisorOn: ['/advisor on'], advisorOff: ['/advisor off'] } as const;
export type OmpCommand = keyof typeof OMP_COMMANDS;
/** Id de sessão do omp (uuid do cabeçalho e do nome do arquivo); vale para o `/resume <id>`. */
export const OMP_SESSION_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
/** `customType` das entradas `custom` ({text, level}) em que a extensão grava avisos do omp para o chat. */
export const OMP_NOTICE_ENTRY = 'habblaud-notice';

export interface OmpEvent {
  event: OmpEventKind;
  /** Id da sessão do omp (uuidv7 do cabeçalho do arquivo); em sub_context, id do principal. */
  sessionId: string;
  /** Caminho do arquivo .jsonl da sessão (ausente com --no-session); em sub_context, arquivo do subagente. */
  sessionFile?: string;
  cwd?: string;
  projectBinding?: ProjectBinding;
  /** Projeto em que a sessão trabalha, só para exibir (omp `workProject`); nunca autoriza memória. */
  workProject?: string;
  /** Membro do elenco pedido pela sessão omp. */
  cast?: string;
  /** Quando aconteceu, em ms desde 1970, no relógio de quem mandou. */
  at: number;
  /** live_text: timestamp da mensagem seguido pelo índice do bloco de texto. */
  streamId?: string;
  /** live_text: snapshot acumulado do bloco, não um delta. */
  text?: string;
  toolName?: string;
  toolCallId?: string;
  /** approval_resolved: aprovado ou não. */
  approved?: boolean;
  /** session_start e heartbeat: modelos autenticados do omp (`provedor/id`), para o seletor da gaveta. */
  models?: string[];
  /** Com `models`: preço (US$ por 1M tokens, o `cost` do catálogo do omp) dos ids que o têm. */
  prices?: ModelPrices;
  /** heartbeat, agent_end e sub_context: contexto em uso (tokens) e janela do modelo, de getContextUsage(). */
  context?: ContextUsage;
  /** prediction: sugestões do omp para a próxima mensagem, a mais provável primeiro; vazio = a sugestão saiu. */
  predictions?: string[];
  /** skills_catalog: null revoga a capacidade; [] é um catálogo disponível e vazio. */
  skills?: OmpSkill[] | null;
  /** Ausente em extensões antigas; nomes sem a barra inicial. */
  commands?: OmpSkill[];
  /** heartbeat: pede nova sincronização se o servidor perdeu o catálogo. */
  skillsExpected?: true;
}

const ID_MAX = 200;
const PATH_MAX = 4_096;
const MODELS_MAX = 1_000;
/** Limites da lista de modelos aceita pelo servidor: a extensão corta antes para os preços baterem com ela. */
export const OMP_MODEL_ID_MAX = ID_MAX;
export const OMP_MODELS_MAX = MODELS_MAX;
/** O omp oferece até 4 sugestões, de uma linha e no máximo 500 caracteres cada. */
const PREDICTIONS_MAX = 4;
const PREDICTION_MAX = 500;

export interface OmpSkill {
  name: string;
  description?: string;
}

export const OMP_SKILLS_MAX = 256;
export const OMP_COMMANDS_MAX = 512;
export const OMP_SKILL_DESCRIPTION_MAX = 256;

export function parseOmpSkillName(name: unknown): string | undefined {
  if (typeof name !== 'string' || name.length > 160 ||
      !/^[\p{L}\p{M}\p{N}_.:~-]+(?:\/[\p{L}\p{M}\p{N}_.:~-]+)?$/u.test(name) ||
      name.split('/').some((part) => part === '.' || part === '..')) return undefined;
  return name;
}

export function parseOmpCommandName(name: unknown): string | undefined {
  if (typeof name !== 'string' || name.length > 160 || /[\\\s\p{Cc}\p{Cf}\p{Cs}]/u.test(name) ||
      name.split('/').some(part => !part || part === '.' || part === '..')) return undefined;
  return name;
}

export function ompSlashName(line: unknown): string | undefined {
  if (typeof line !== 'string' || line.length > 20_000 || !line.startsWith('/') ||
      /[\p{Cc}\p{Cs}\p{Zl}\p{Zp}]/u.test(line)) return undefined;
  const space = line.indexOf(' ');
  return parseOmpCommandName(line.slice(1, space === -1 ? undefined : space));
}

function parseCatalog(items: unknown, max: number, parseName: typeof parseOmpSkillName): OmpSkill[] | undefined {
  if (!Array.isArray(items) || items.length > max) return undefined;
  const seen = new Set<string>();
  const result: OmpSkill[] = [];
  for (const item of items) {
    const name = parseName(item?.name);
    if (!name || seen.has(name)) return undefined;
    seen.add(name);
    const description = item.description;
    if (description === undefined) result.push({ name });
    else {
      if (typeof description !== 'string' || description.length > OMP_SKILL_DESCRIPTION_MAX ||
          /[\p{Cc}\p{Zl}\p{Zp}]/u.test(description) || !description.trim()) return undefined;
      result.push({ name, description });
    }
  }
  return result;
}

type Rec = Record<string, unknown>;

function str(v: unknown, max: number): string | undefined {
  return typeof v === 'string' && v.trim() && v.length <= max ? v.trim() : undefined;
}

function isKind(v: unknown): v is OmpEventKind {
  return typeof v === 'string' && (OMP_EVENT_KINDS as readonly string[]).includes(v);
}

function isTokenCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

/** Valida o vínculo vindo do OMP, sem interpretar caminhos como autorização. */
export function parseProjectBinding(raw: unknown): ProjectBinding | undefined {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return undefined;
  const r = raw as Rec;
  if (r.state === 'pending' || r.state === 'ambiguous') return { state: r.state };
  const root = str(r.root, PATH_MAX);
  if (r.state === 'bound' && root && (/^\//.test(root) || /^[a-zA-Z]:[\\/]/.test(root) || /^\\\\[^\\]/.test(root))) return { state: 'bound', root };
  return undefined;
}

/** Valida o corpo de POST /api/omp/events; fora do formato = undefined. */
export function parseOmpEvent(raw: unknown): OmpEvent | undefined {
  const r = raw && typeof raw === 'object' && !Array.isArray(raw) ? (raw as Rec) : undefined;
  const sessionId = str(r?.sessionId, ID_MAX);
  if (!r || !sessionId || !isKind(r.event) || typeof r.at !== 'number' || !Number.isFinite(r.at)) return undefined;
  const out: OmpEvent = { event: r.event, sessionId, at: r.at };
  if (r.event === 'live_probe' || r.event === 'live_text') {
    if (!OMP_SESSION_ID.test(sessionId) || !Number.isSafeInteger(r.at) || r.at < 0) return undefined;
    if (r.event === 'live_probe') return r.streamId === undefined && r.text === undefined ? out : undefined;
    if (typeof r.streamId !== 'string' || !/^\d{1,16}:\d{1,10}$/.test(r.streamId)
      || typeof r.text !== 'string' || !r.text.length || r.text.length > OMP_LIVE_TEXT_MAX) return undefined;
    return { ...out, streamId: r.streamId, text: r.text };
  }
  const sessionFile = str(r.sessionFile, PATH_MAX);
  const cwd = str(r.cwd, PATH_MAX);
  const toolName = str(r.toolName, ID_MAX);
  const toolCallId = str(r.toolCallId, ID_MAX);
  if (sessionFile) out.sessionFile = sessionFile;
  if (cwd) out.cwd = cwd;
  const workProject = str(r.workProject, PATH_MAX);
  if (workProject?.startsWith('/')) out.workProject = workProject;
  if (r.projectBinding !== undefined) {
    const binding = parseProjectBinding(r.projectBinding);
    if (!binding) return undefined;
    out.projectBinding = binding;
  }
  if (toolName) out.toolName = toolName;
  if (toolCallId) out.toolCallId = toolCallId;
  if (typeof r.approved === 'boolean') out.approved = r.approved;
  if ((r.event === 'session_start' || r.event === 'heartbeat') && typeof r.cast === 'string' && /^[a-z0-9-]{1,40}$/.test(r.cast)) out.cast = r.cast;
  if ((r.event === 'session_start' || r.event === 'heartbeat') && Array.isArray(r.models)) {
    const models = r.models.slice(0, MODELS_MAX).flatMap((m) => str(m, ID_MAX) ?? []);
    if (models.length) out.models = models;
  }
  if (r.prices !== undefined) {
    const prices = out.models && parseModelPrices(r.prices, out.models);
    if (!prices) return undefined;
    out.prices = prices;
  }
  const c = r.context && typeof r.context === 'object' ? (r.context as Rec) : undefined;
  if (c && isTokenCount(c.tokens) && isTokenCount(c.window) && c.window > 0) {
    out.context = { tokens: c.tokens, window: c.window };
    if (c.parts && typeof c.parts === 'object' && !Array.isArray(c.parts)) {
      const p = c.parts as Rec;
      const counts = [p.system, p.user, p.assistant, p.thinking, p.tools];
      if (counts.every(isTokenCount)) {
        const [system, user, assistant, thinking, tools] = counts;
        if (system + user + assistant + thinking + tools === c.tokens) {
          out.context.parts = { system, user, assistant, thinking, tools };
        }
      }
    }
  }
  if (r.event === 'sub_context' && (!sessionFile || !out.context)) return undefined;
  if (r.event === 'prediction') {
    if (!Array.isArray(r.predictions) || r.predictions.length > PREDICTIONS_MAX) return undefined;
    const predictions = r.predictions.map((p) => str(p, PREDICTION_MAX));
    if (predictions.some((p) => p === undefined || /[\r\n]/.test(p))) return undefined;
    out.predictions = predictions as string[];
  }
  if (r.event === 'heartbeat' && r.skillsExpected === true) out.skillsExpected = true;
  if (r.event === 'skills_catalog') {
    if (!OMP_SESSION_ID.test(sessionId) || (r.sessionFile !== undefined && !sessionFile)) return undefined;
    if (r.skills === null && r.commands === undefined) out.skills = null;
    else {
      out.skills = parseCatalog(r.skills, OMP_SKILLS_MAX, parseOmpSkillName);
      if (!out.skills) return undefined;
      if (r.commands !== undefined) {
        out.commands = parseCatalog(r.commands, OMP_COMMANDS_MAX, parseOmpCommandName);
        if (!out.commands) return undefined;
      }
    }
  }
  return out;
}
