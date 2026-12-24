// Mensagens pelo escritório: a fila do que a página manda aos agentes.
//
// A página manda em POST /api/messages; o plugin habblaud-mensagens (mod/habblaud-mensagens, uma rodada a cada 2 s
// em cada sessão aberta) busca as da própria sessão em POST /api/mod/inbox, entrega cada uma como se o usuário a
// tivesse digitado e confirma em POST /api/mod/inbox/ack. O registro:
// - marca a PRESENÇA de cada sessão que pergunta pela caixa de entrada (AgentInfo.canMessage, via Office);
// - guarda as mensagens de cada agente na ordem e acompanha a situação delas (queued → sent → delivered/failed);
// - falha as que ninguém buscou, as que a sessão não confirmou, as do agente que saiu e as de uma conversa que já
//   trocou (/clear, /resume): cada mensagem vale só para a sessão em que foi mandada;
// - põe a atividade "Mensagem pelo Habblaud" no agente quando a sessão confirma a entrega;
// - simula a entrega para os agentes do demo (nada vai a uma sessão de verdade).
// O texto vai à sessão exatamente como foi digitado (é do próprio usuário) e nunca sai nas respostas da página nem
// no log; só a atividade do feed leva o começo dele, mascarado e cortado.
//
// Agentes do Codex não têm plugin: as mensagens deles vão pelo entregador do Codex (`codex queue`, messages/codex.ts),
// nunca pela caixa de entrada. No modo Node o próprio servidor roda o comando (opção `codex.run`); no Docker, o
// auxiliar do host (npm run codex:bridge) busca em POST /api/codex/bridge/poll e confirma em
// POST /api/codex/bridge/ack. Mesmos estados, prazos e limites; canMessage = há entregador (o binário no modo Node ou
// o auxiliar visto há até PRESENCE_MS). `delivered` = entrou na fila da sessão (entra quando ela ficar ociosa).
import { randomBytes } from 'node:crypto';
import { truncate } from '../../shared/activity';
import { describeMessage, MESSAGE_MAX, MESSAGE_ATTACHMENTS_MAX, OMP_DELIVERY_MODES, OMP_THINKING_LEVELS, type OmpDeliverAs } from '../../shared/messages';
import { OMP_COMMANDS, OMP_SESSION_ID, ompSlashName } from '../../shared/omp-events';
import { COMMANDCODE_COMMANDS, COMMANDCODE_EFFORT_LEVELS } from '../../shared/commandcode-events';
import type { AsideRequest } from '../../shared/asides';
import type { Activity, AgentInfo, InboxMessage, OmpControl, OutboxMessage } from '../../shared/types';
import { errMsg, log } from '../log';
import type { CodexQueueResult, CodexQueueRunner } from './codex';
import { tr } from '../../shared/i18n';
import type { IncomingMessage } from 'node:http';
import { AttachmentStore, promptWithAttachments, type Attachment } from '../spawn/attachments';
import { ZeroClawDelivery, ERR_ZEROCLAW_UNAVAILABLE, ERR_ZEROCLAW_CONTINUITY, ERR_ZEROCLAW_CONTROL, ERR_ZEROCLAW_ASIDE, ERR_ZEROCLAW_DELIVERY, ERR_ZEROCLAW_QUEUED } from './zeroclaw';

/** Sessão que perguntou pela caixa de entrada há até este tempo: recebe mensagens (canMessage). */
export const PRESENCE_MS = 30_000;
/** Mensagem na fila que a sessão não buscou neste tempo: falha. */
export const QUEUED_TIMEOUT_MS = 60_000;
/** Mensagem buscada que a sessão não confirmou neste tempo: falha. */
export const SENT_TIMEOUT_MS = 30_000;
/** Mensagem resolvida (entregue ou não) fica este tempo para GET /api/messages/:id e depois some. */
export const KEEP_MS = 10 * 60_000;
/** Entrega fictícia de uma mensagem a um agente do demo. */
export const DEMO_DELIVERY_MS = 1_000;
export const MAX_TEXT = MESSAGE_MAX;
/** Mensagens ainda não resolvidas por agente (a próxima recebe 429). */
export const MAX_OPEN = 5;
/** Mensagens entregues ao plugin por rodada. */
export const INBOX_BATCH = 5;
/** Validação e limites do cache de idempotência (`clientRequestId`). */
export const CLIENT_REQUEST_ID_RE = /^[A-Za-z0-9_-]{1,64}$/;
export const IDEMPOTENCY_TTL_MS = 10 * 60_000;
export const IDEMPOTENCY_MAX_ENTRIES = 500;

export const ERR_NOT_FETCHED = tr('a sessão não buscou a mensagem: o plugin habblaud-mensagens está instalado e a sessão aberta?');
export const ERR_NOT_CONFIRMED = tr('a sessão não confirmou a entrega');
export const ERR_GONE = tr('o agente saiu do escritório');
export const ERR_REFUSED = tr('a sessão não aceitou a mensagem');
export const ERR_SESSION_CHANGED = tr('a conversa do agente mudou (/clear ou /resume) antes da entrega');
export const ERR_CODEX_UNAVAILABLE =
  tr('não há como entregar ao Codex agora: rode o Habblaud fora do Docker com o `codex` no PATH (ou HABBLAUD_CODEX_BIN) ou, no Docker, deixe o npm run codex:bridge rodando no Mac');
export const ERR_CODEX_NOT_FETCHED = tr('o auxiliar do Codex não buscou a mensagem: o npm run codex:bridge está rodando no Mac?');
export const ERR_CODEX_SLOW = tr('o Codex demorou demais com as mensagens anteriores a este agente');
export const ERR_CODEX_NOT_CONFIRMED = tr('o auxiliar do Codex não confirmou a entrega');
export const ERR_CODEX_HOME = tr('a pasta da conta do Codex deste agente é desconhecida');
export const ERR_CODEX_REFUSED = tr('o codex queue não aceitou a mensagem');
export const ERR_OMP_UNAVAILABLE = tr('a sessão não está com a extensão do Habblaud no omp (npm run omp:install)');
export const ERR_COMMANDCODE_UNAVAILABLE = tr('a sessão do Command Code não está com o mod do Habblaud conectado (npm run commandcode:install)');
export const ERR_COMMANDCODE_CONTROL = tr('o Command Code não retoma outra conversa nem abre uma nova pela gaveta: use o terminal');
export const ERR_COMMANDCODE_MODEL = tr('modelo fora da lista do Command Code desta sessão');

const ERROR_MAX = 300;
const ID_MAX = 300;
const ACK_MAX = 50;

/** O que o registro usa do Office (interface mínima: facilita os testes). */
export interface OfficeLike {
  get(id: string): AgentInfo | undefined;
  list(): AgentInfo[];
  markDirty(): void;
  addActivity(id: string, activity: Activity, current: boolean): void;
}

/** Entregador do Codex (`codex queue`). */
export interface CodexDeliveryOptions {
  /** Modo Node: roda `codex queue` daqui (ausente no Docker ou sem o binário: só o auxiliar do host entrega). */
  run?: CodexQueueRunner;
  /** Pasta CODEX_HOME (caminho do host: AccountInfo.configDir) de uma conta do Codex. */
  homeOf: (account: string) => string | undefined;
}

export interface MessageRegistryOptions {
  office: OfficeLike;
  /** Agente do demo (Office.demoAgent): esses só existem no snapshot. */
  demoAgent?: (id: string) => AgentInfo | undefined;
  /** Entrega fictícia a um agente do demo (Office.deliverDemoMessage); false = ele já saiu. */
  demoDeliver?: (agentId: string, text: string) => boolean;
  /** Mensagens aos agentes do Codex; ausente = eles não recebem. */
  codex?: CodexDeliveryOptions;
  zeroclaw?: ZeroClawDelivery;
  attachments?: AttachmentStore;
  writeAttachments?: (files: readonly Attachment[]) => Promise<{ paths: string[] } | { error: string; status: number }>;
  now?: () => number;
  /** Intervalo do relógio interno (start). */
  tickMs?: number;
  presenceMs?: number;
  queuedTimeoutMs?: number;
  sentTimeoutMs?: number;
  keepMs?: number;
  demoDeliveryMs?: number;
  /** Toda mensagem resolvida (entregue ou falha), inclusive a confirmação atrasada que corrige uma falha. */
  onSettled?: (id: string, status: 'delivered' | 'failed', error?: string) => void;
}

export type SendResult = { message: OutboxMessage } | { error: 'not-found' | 'too-many' } | { error: 'unavailable'; reason: string; code?: 'session_changed' };

/** Mensagem entregue ao auxiliar do Codex no host (POST /api/codex/bridge/poll): ele roda `codex queue` com ela. */
export interface CodexBridgeMessage {
  id: string;
  account: string;
  /** CODEX_HOME da conta, no host. */
  codexHome: string;
  thread: string;
  /** O texto como foi digitado. */
  text: string;
}

/** Erro de validação do corpo (vira 400). */
export class InvalidRequest extends Error {
  constructor(message: string, readonly attachmentsExpired = false) {
    super(message);
  }
}

interface Entry {
  msg: OutboxMessage;
  /** O texto como foi digitado; esvazia quando a mensagem se resolve. */
  text: string;
  /** Atividade do feed quando a entrega se confirma (o começo do texto, mascarado e cortado). */
  activity?: ReturnType<typeof describeMessage>;
  /** Controle da sessão omp (modelo/raciocínio, /new, /shake, STOP, /resume): sem texto e sem atividade no feed. */
  control?: OmpControl;
  /** Pergunta do bate-papo paralelo (só para a extensão do omp): sem texto e sem atividade no feed. */
  aside?: AsideRequest;
  /** Sessão do agente quando a mensagem foi mandada: só ela recebe (troca de conversa = falha). */
  target: string;
  /** Sessão que buscou a mensagem (sent): só ela confirma a entrega. */
  session?: string;
  sentAt?: number;
  /** Texto na fila que a sessão não pode receber agora (compactando): o prazo de busca conta daqui. */
  heldAt?: number;
  /** Mensagem a um agente do demo: nunca sai pela caixa de entrada. */
  demo?: boolean;
  /** Mensagem a um agente do Codex: sai pelo entregador do Codex ('node' = o servidor rodou; 'bridge' = o auxiliar). */
  codex?: true;
  zeroclaw?: true;
  via?: 'node' | 'bridge';
  /** Falhou por falta de confirmação: uma confirmação atrasada ainda corrige a situação. */
  late?: boolean;
  /** Nunca entregar enquanto a gravação está em andamento. */
  preparing?: boolean;
  releaseAttachments?: () => void;
}

type Rec = Record<string, unknown>;

function rec(v: unknown): Rec | undefined {
  return v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : undefined;
}

function shortStr(v: unknown, max: number): string | undefined {
  return typeof v === 'string' && v.trim() && v.length <= max ? v.trim() : undefined;
}

function expectedSessionId(r: Rec): string | undefined {
  if (r.expectedSessionId === undefined) return undefined;
  if (typeof r.expectedSessionId !== 'string' || !r.expectedSessionId.trim() || r.expectedSessionId.length > ID_MAX) {
    throw new InvalidRequest('expectedSessionId inválido');
  }
  return r.expectedSessionId;
}

function parseClientRequestId(v: unknown): string | undefined {
  if (v === undefined) return undefined;
  if (typeof v !== 'string' || !CLIENT_REQUEST_ID_RE.test(v)) {
    throw new InvalidRequest('clientRequestId inválido');
  }
  return v;
}

/** Agente que ainda está no escritório (não saiu nem concluiu). */
function present(a: AgentInfo | undefined): a is AgentInfo {
  return !!a && a.status !== 'offline' && a.status !== 'done';
}

const isFinal = (e: Entry) => e.msg.status === 'delivered' || e.msg.status === 'failed';

/**
 * Por que o agente não recebe mensagens agora (undefined = recebe). `reachable`: a sessão tem o plugin conectado (ou,
 * no Codex, há entregador).
 */
function unavailableReason(a: AgentInfo, reachable: boolean): string | undefined {
  if (a.kind !== 'main') return tr('subagentes não recebem mensagens: mande para o agente principal');
  if (!present(a)) return tr('o agente já saiu do escritório');
  if (!reachable) {
    if (a.provider === 'codex') return ERR_CODEX_UNAVAILABLE;
    if (a.provider === 'zeroclaw') return ERR_ZEROCLAW_UNAVAILABLE;
    if (a.provider === 'omp') return ERR_OMP_UNAVAILABLE;
    if (a.provider === 'commandcode') return ERR_COMMANDCODE_UNAVAILABLE;
    return tr('a sessão não está com o plugin habblaud-mensagens conectado (npm run mod:install)');
  }
  return undefined;
}

/** Corpo de POST /api/messages: `{agentId, text, deliverAs?, clientRequestId?}`. O texto não é alterado (nem aparado). */
export function parseSend(raw: unknown): { agentId: string; text: string; attachments?: string[]; deliverAs?: OmpDeliverAs; expectedSessionId?: string; clientRequestId?: string } {
  const r = rec(raw);
  const agentId = shortStr(r?.agentId, ID_MAX);
  if (!r || !agentId || typeof r.text !== 'string') throw new InvalidRequest('esperado {agentId, text}');
  if (r.deliverAs !== undefined && (typeof r.deliverAs !== 'string' || !(OMP_DELIVERY_MODES as readonly string[]).includes(r.deliverAs))) throw new InvalidRequest('deliverAs inválido');
  if (r.attachments !== undefined && (!Array.isArray(r.attachments) || r.attachments.some((id) => typeof id !== 'string') || new Set(r.attachments).size !== r.attachments.length)) throw new InvalidRequest(tr('anexos inválidos'));
  const attachments = r.attachments as string[] | undefined;
  if (attachments && attachments.length > MESSAGE_ATTACHMENTS_MAX) throw new InvalidRequest(tr('no máximo {0} anexos por pedido', [MESSAGE_ATTACHMENTS_MAX]));
  if (!r.text.trim() && !attachments?.length) throw new InvalidRequest(tr('a mensagem está vazia'));
  if (r.text.length > MAX_TEXT) throw new InvalidRequest(tr('a mensagem passa de 20.000 caracteres'));
  return { agentId, text: r.text, attachments, deliverAs: r.deliverAs as OmpDeliverAs | undefined, expectedSessionId: expectedSessionId(r), clientRequestId: parseClientRequestId(r.clientRequestId) };
}

/**
 * Corpo de POST /api/messages/control: `{agentId, model?, thinking?, command?}`, com ao menos um deles, ou sozinhos
 * `{agentId, stop: true}` (interrompe o turno em andamento) e `{agentId, resume: <id da sessão do omp>}`. No Command
 * Code (`commandcode`), o raciocínio e os comandos são os dele (COMMANDCODE_EFFORT_LEVELS, COMMANDCODE_COMMANDS).
 */
export function parseControl(raw: unknown, commandcode = false): { agentId: string; expectedSessionId?: string } & OmpControl {
  const r = rec(raw);
  const agentId = shortStr(r?.agentId, ID_MAX);
  if (!r || !agentId) throw new InvalidRequest('esperado {agentId, model?, thinking?, command?}, {agentId, stop: true} ou {agentId, resume}');
  const expected = expectedSessionId(r);
  if (r.slash !== undefined) {
    if (!expected || typeof r.slash !== 'string' || !ompSlashName(r.slash) ||
        Object.keys(r).some(key => !['agentId', 'expectedSessionId', 'slash'].includes(key))) {
      throw new InvalidRequest(tr('comando inválido'));
    }
    return { agentId, expectedSessionId: expected, slash: r.slash };
  }
  const others = (key: 'stop' | 'resume') => ['model', 'thinking', 'command', 'stop', 'resume'].some((k) => k !== key && r[k] !== undefined);
  if (r.stop !== undefined) {
    if (r.stop !== true || others('stop')) throw new InvalidRequest('esperado {agentId, stop: true}, sem outras trocas');
    return { agentId, stop: true, ...(expected !== undefined && { expectedSessionId: expected }) };
  }
  if (r.resume !== undefined) {
    if (typeof r.resume !== 'string' || !OMP_SESSION_ID.test(r.resume) || others('resume')) throw new InvalidRequest('esperado {agentId, resume: <id da sessão do omp>}, sem outras trocas');
    return { agentId, resume: r.resume.toLowerCase(), ...(expected !== undefined && { expectedSessionId: expected }) };
  }
  const out: { agentId: string; expectedSessionId?: string } & OmpControl = { agentId, ...(expected !== undefined && { expectedSessionId: expected }) };
  if (r.model !== undefined) {
    const model = shortStr(r.model, 200);
    if (!model) throw new InvalidRequest(tr('modelo inválido'));
    out.model = model;
  }
  if (r.thinking !== undefined) {
    const levels: readonly string[] = commandcode ? COMMANDCODE_EFFORT_LEVELS : OMP_THINKING_LEVELS;
    if (typeof r.thinking !== 'string' || !levels.includes(r.thinking)) throw new InvalidRequest(tr('raciocínio inválido'));
    out.thinking = r.thinking;
  }
  if (r.command !== undefined) {
    const command = r.command;
    if (typeof command !== 'string' || !(commandcode ? (COMMANDCODE_COMMANDS as readonly string[]).includes(command) : Object.hasOwn(OMP_COMMANDS, command))) {
      throw new InvalidRequest(tr('comando inválido'));
    }
    out.command = command;
  }
  if (!out.model && !out.thinking && !out.command) throw new InvalidRequest(tr('informe o modelo, o raciocínio ou o comando'));
  return out;
}

/** Resultados de uma confirmação ({results: [{id, ok, error?}]}): os válidos, até ACK_MAX. */
function ackResults(raw: unknown): Array<{ id: string; ok: boolean; error?: string }> {
  const r = rec(raw);
  if (!r || !Array.isArray(r.results)) return [];
  const out: Array<{ id: string; ok: boolean; error?: string }> = [];
  for (const item of r.results.slice(0, ACK_MAX)) {
    const x = rec(item);
    const id = shortStr(x?.id, ID_MAX);
    if (!x || !id || typeof x.ok !== 'boolean') continue;
    out.push({ id, ok: x.ok, ...(typeof x.error === 'string' && x.error.trim() ? { error: truncate(x.error, ERROR_MAX) } : {}) });
  }
  return out;
}

export class MessageRegistry {
  private messages = new Map<string, Entry>();
  /** Cache limitado de idempotência para POST /api/messages (chave: agentId + sessionId + clientRequestId). */
  private readonly byRequestId = new Map<string, { message: OutboxMessage; agentId: string; sessionId: string; at: number }>();
  /** Última vez que a sessão de cada agente principal perguntou pela caixa de entrada. */
  private seen = new Map<string, number>();
  /** Última vez que o auxiliar do Codex no host buscou mensagens. */
  private bridgeAt?: number;
  private timer: ReturnType<typeof setInterval> | null = null;
  private seq = 0;
  private readonly now: () => number;
  private readonly presenceMs: number;
  private readonly queuedTimeoutMs: number;
  private readonly sentTimeoutMs: number;
  private readonly keepMs: number;
  private readonly demoDeliveryMs: number;
  private unsubscribeZeroClaw?: () => void;
  private zeroClawPresence = new Set<string>();

  constructor(private readonly opts: MessageRegistryOptions) {
    this.now = opts.now ?? Date.now;
    this.presenceMs = opts.presenceMs ?? PRESENCE_MS;
    this.queuedTimeoutMs = opts.queuedTimeoutMs ?? QUEUED_TIMEOUT_MS;
    this.sentTimeoutMs = opts.sentTimeoutMs ?? SENT_TIMEOUT_MS;
    this.keepMs = opts.keepMs ?? KEEP_MS;
    this.demoDeliveryMs = opts.demoDeliveryMs ?? DEMO_DELIVERY_MS;
    this.unsubscribeZeroClaw = opts.zeroclaw?.onEvent((event) => {
      if (event.type === 'session-open' && event.continuityLost) {
        for (const e of this.messages.values()) {
          if (e.zeroclaw && !e.control && e.target === event.sessionId && e.msg.status === 'queued') this.fail(e, this.now(), ERR_ZEROCLAW_CONTINUITY);
        }
      }
      this.updateZeroClawPresence();
      this.pumpZeroClaw();
    });
  }

  start(): void {
    if (this.timer) return;
    this.timer = setInterval(() => {
      try {
        this.tick();
      } catch (err) {
        log.warnOnce(`messages-tick:${errMsg(err)}`, tr('Mensagens: falha no relógio ({0}).', [errMsg(err)]));
      }
    }, this.opts.tickMs ?? 500);
    this.timer.unref?.();
  }

  stop(): void {
    if (this.timer) clearInterval(this.timer);
    this.timer = null;
    this.unsubscribeZeroClaw?.();
    this.unsubscribeZeroClaw = undefined;
  }

  /** Mensagens guardadas (inclusive as já resolvidas, até sumirem). */
  get size(): number {
    return this.messages.size;
  }

  /**
   * Agentes principais presentes que recebem mensagens agora: os do Claude Code cuja sessão perguntou pela caixa de
   * entrada há pouco e os do Codex, se há entregador. É o que o Office põe no snapshot.
   */
  reachable(): Set<string> {
    const out = new Set<string>();
    for (const id of this.seen.keys()) if (this.canMessage(id)) out.add(id);
    if (this.codexAvailable()) for (const a of this.opts.office.list()) if (a.provider === 'codex' && a.kind === 'main' && present(a)) out.add(a.id);
    for (const a of this.opts.office.list()) if (a.provider === 'zeroclaw' && this.canMessage(a.id)) out.add(a.id);
    return out;
  }

  canMessage(agentId: string): boolean {
    const a = this.opts.office.get(agentId);
    if (a?.provider === 'codex') return this.codexAvailable() && present(a) && a.kind === 'main';
    if (a?.provider === 'zeroclaw') return present(a) && a.kind === 'main' && !!this.opts.zeroclaw?.available(a.sessionId);
    const at = this.seen.get(agentId);
    if (at === undefined || this.now() - at >= this.presenceMs) return false;
    return present(a) && a.kind === 'main';
  }

  canComplete(agentId: string, session: string): boolean {
    const agent = this.opts.office.get(agentId);
    return (agent?.provider === 'omp' || agent?.provider === 'commandcode') && agent.sessionId === session && this.canMessage(agentId);
  }

  /** Command Code: sugestões do argumento de `/model ` e `/effort `; os outros comandos não têm. */
  commandCodeCompletions(agentId: string, slash: string): { label: string; description?: string; text: string }[] {
    const agent = this.opts.office.get(agentId);
    const name = ompSlashName(slash);
    const typed = slash.slice(slash.indexOf(' ') + 1).trim().toLowerCase();
    const values: readonly string[] = name === 'model' ? (agent?.models ?? []) : name === 'effort' ? COMMANDCODE_EFFORT_LEVELS : [];
    return values.filter((v) => v.toLowerCase().includes(typed)).map((v) => {
      const price = name === 'model' ? agent?.modelPrices?.[v] : undefined;
      return { label: v, text: `/${name} ${v}`, ...(price ? { description: tr('US$ {0} / {1} por 1M tokens (entrada / saída)', [price.input, price.output]) } : {}) };
    });
  }

  /** Há como entregar ao Codex: o binário no modo Node ou o auxiliar do host visto há pouco. */
  codexAvailable(): boolean {
    const c = this.opts.codex;
    return !!c && (!!c.run || this.bridgeRecent());
  }

  /**
   * Mensagem vinda da página. `{error}`: agente desconhecido (not-found), que não recebe mensagens (unavailable, com
   * o motivo: subagente, saiu/concluiu, sessão sem o plugin ou Codex sem entregador) ou com mensagens demais esperando
   * (too-many). Corpo inválido: lança InvalidRequest.
   */
  send(raw: unknown): SendResult {
    const { agentId, text, attachments, deliverAs, expectedSessionId, clientRequestId } = parseSend(raw);
    const real = this.opts.office.get(agentId);
    const demo = real ? undefined : this.opts.demoAgent?.(agentId);
    const agent = real ?? demo;
    if (!agent) return { error: 'not-found' };
    if (expectedSessionId !== undefined && expectedSessionId !== agent.sessionId) return { error: 'unavailable', reason: ERR_SESSION_CHANGED, code: 'session_changed' };
    if (deliverAs !== undefined && agent.provider !== 'omp' && agent.provider !== 'zeroclaw' && agent.provider !== 'commandcode') throw new InvalidRequest('deliverAs só é aceito para OMP');
    if (agent.provider === 'zeroclaw' && deliverAs === 'aside') throw new InvalidRequest(ERR_ZEROCLAW_ASIDE);
    const cacheKey = clientRequestId !== undefined ? `${agentId}\0${agent.sessionId}\0${clientRequestId}` : undefined;
    if (cacheKey !== undefined) {
      const cached = this.byRequestId.get(cacheKey);
      if (cached) {
        if (this.now() - cached.at >= IDEMPOTENCY_TTL_MS) this.byRequestId.delete(cacheKey);
        else if (cached.agentId === agentId && cached.sessionId === agent.sessionId) return { message: { ...cached.message } };
      }
    }
    const reason = agent.provider === 'zeroclaw' ? this.zeroClawReason(agent) : unavailableReason(agent, real ? this.canMessage(agentId) : demo!.canMessage === true);
    if (reason) return { error: 'unavailable', reason };
    if (this.openCount(agentId) >= MAX_OPEN) return { error: 'too-many' };
    const store = this.opts.attachments;
    if (attachments?.length && (!store || !this.opts.writeAttachments)) throw new InvalidRequest(tr('um anexo expirou: anexe de novo'), true);
    const files = store?.take(attachments, MESSAGE_ATTACHMENTS_MAX, 'messages') ?? [];
    if ('error' in files) throw new InvalidRequest(files.error, files.attachmentsExpired);

    const entry = this.entry(agentId, agent.sessionId, { text, activity: describeMessage(text) });
    if (agent.provider === 'omp' || agent.provider === 'zeroclaw' || agent.provider === 'commandcode') entry.msg.deliverAs = deliverAs ?? 'followUp';
    if (demo) entry.demo = true;
    else if (real?.provider === 'codex') entry.codex = true;
    else if (real?.provider === 'zeroclaw') entry.zeroclaw = true;
    this.messages.set(entry.msg.id, entry);
    if (cacheKey !== undefined) this.recordRequestId(cacheKey, agentId, agent.sessionId, entry.msg, entry.msg.createdAt);
    if (files.length) {
      entry.preparing = true;
      entry.releaseAttachments = () => {
        store!.release(files);
        delete entry.releaseAttachments;
      };
      void this.prepareAttachments(entry, files);
    }
    const out = { ...entry.msg };
    if (entry.codex) this.pumpCodex();
    if (entry.zeroclaw) this.pumpZeroClaw();
    return { message: out };
  }

  private recordRequestId(key: string, agentId: string, sessionId: string, message: OutboxMessage, at: number): void {
    this.byRequestId.delete(key);
    this.byRequestId.set(key, { message: { ...message }, agentId, sessionId, at });
    while (this.byRequestId.size > IDEMPOTENCY_MAX_ENTRIES) {
      const oldest = this.byRequestId.keys().next().value;
      if (oldest === undefined) break;
      this.byRequestId.delete(oldest);
    }
  }

  uploadAttachment(req: IncomingMessage): Promise<{ id: string; name: string; size: number }> {
    if (!this.opts.attachments) throw new InvalidRequest(tr('um anexo expirou: anexe de novo'), true);
    return this.opts.attachments.receive(req, 'messages');
  }

  private async prepareAttachments(e: Entry, files: readonly Attachment[]): Promise<void> {
    try {
      const result = await this.opts.writeAttachments!(files);
      if (isFinal(e)) return;
      const agent = e.demo ? this.opts.demoAgent?.(e.msg.agentId) : this.opts.office.get(e.msg.agentId);
      if (!present(agent)) return this.fail(e, this.now(), ERR_GONE);
      if (agent.sessionId !== e.target) return this.fail(e, this.now(), ERR_SESSION_CHANGED);
      if ('error' in result) return this.fail(e, this.now(), result.error);
      e.text = promptWithAttachments(e.text, result.paths);
      delete e.preparing;
      this.pumpCodex();
      this.pumpZeroClaw();
    } catch (error) {
      if (!isFinal(e)) this.fail(e, this.now(), errMsg(error));
    } finally {
      e.releaseAttachments?.();
    }
  }

  /**
   * Troca de modelo e/ou raciocínio, um comando (/new, /shake) ou STOP (interrompe o turno) da sessão omp pela gaveta
   * ou pelo terminal: entra na mesma fila das mensagens (a extensão aplica e confirma), só para agentes do omp. Mesmos
   * resultados de `send`.
   */
  control(raw: unknown, commandsOf?: (id: string) => readonly { name: string }[] | undefined): SendResult {
    const input = rec(raw);
    const target = typeof input?.agentId === 'string' ? this.opts.office.get(input.agentId.trim()) : undefined;
    if (target?.provider === 'zeroclaw') {
      const expected = expectedSessionId(input!);
      if (expected !== undefined && expected !== target.sessionId) return { error: 'unavailable', reason: ERR_SESSION_CHANGED, code: 'session_changed' };
      const fields = ['stop', 'command', 'model', 'thinking', 'resume'].filter(key => input![key] !== undefined);
      for (const key of fields) parseControl({ agentId: input!.agentId, [key]: input![key] });
      if (fields.length > 0 && (fields.length !== 1 || !(input!.stop === true || input!.command === 'new'))) return { error: 'unavailable', reason: ERR_ZEROCLAW_CONTROL };
    }
    if (target?.provider === 'commandcode' && (input!.resume !== undefined || input!.command === 'new')) return { error: 'unavailable', reason: ERR_COMMANDCODE_CONTROL };
    const { agentId, expectedSessionId: expectedTarget, ...parsed } = parseControl(raw, target?.provider === 'commandcode');
    const real = this.opts.office.get(agentId);
    const demo = real ? undefined : this.opts.demoAgent?.(agentId);
    const agent = real ?? demo;
    if (!agent) return { error: 'not-found' };
    if (expectedTarget !== undefined && expectedTarget !== agent.sessionId) return { error: 'unavailable', reason: ERR_SESSION_CHANGED, code: 'session_changed' };
    let change: OmpControl = parsed;
    if (change.slash) {
      const name = ompSlashName(change.slash);
      if ((agent.provider !== 'omp' && agent.provider !== 'commandcode') || agent.kind !== 'main' || !commandsOf?.(agentId)?.some(cmd => cmd.name === name)) {
        return { error: 'unavailable', reason: tr('comando inválido') };
      }
    }
    if (agent.provider === 'commandcode' && change.slash) {
      if (agent.status === 'working' || agent.status === 'waiting') return { error: 'unavailable', reason: tr('o agente está trabalhando: espere o turno acabar') };
      // Com controle próprio, o comando não gasta um turno; o resto vai como mensagem.
      const space = change.slash.indexOf(' ');
      const name = ompSlashName(change.slash);
      const value = space === -1 ? '' : change.slash.slice(space + 1).trim();
      if (name === 'compact' && !value) change = { command: 'compact' };
      else if (name === 'model' || name === 'effort') {
        if (!value) return { error: 'unavailable', reason: tr('/{0} sem valor abre um seletor no terminal: escreva o valor depois do comando', [name]) };
        if (name === 'model') change = { model: value };
        else if ((COMMANDCODE_EFFORT_LEVELS as readonly string[]).includes(value)) change = { thinking: value };
        else return { error: 'unavailable', reason: tr('raciocínio inválido') };
      }
    }
    if (agent.provider === 'zeroclaw') {
      if (Object.keys(change).length !== 1 || !(change.stop === true || change.command === 'new')) return { error: 'unavailable', reason: ERR_ZEROCLAW_CONTROL };
      const reason = this.zeroClawReason(agent, true);
      if (reason) return { error: 'unavailable', reason };
      if (this.openCount(agentId) >= MAX_OPEN) return { error: 'too-many' };
      const entry = this.entry(agentId, agent.sessionId, { text: '', control: change });
      entry.zeroclaw = true;
      this.messages.set(entry.msg.id, entry);
      const out = { ...entry.msg };
      this.pumpZeroClaw();
      return { message: out };
    }
    if (agent.provider === 'commandcode') {
      if (change.model && !agent.models?.includes(change.model)) return { error: 'unavailable', reason: ERR_COMMANDCODE_MODEL };
    } else if (agent.provider !== 'omp') return { error: 'unavailable', reason: tr('só agentes do omp trocam de modelo e raciocínio pela gaveta') };
    const reason = unavailableReason(agent, real ? this.canMessage(agentId) : false);
    if (reason) return { error: 'unavailable', reason };
    if (this.openCount(agentId) >= MAX_OPEN) return { error: 'too-many' };
    const entry = this.entry(agentId, agent.sessionId, { text: '', control: change });
    this.messages.set(entry.msg.id, entry);
    return { message: { ...entry.msg } };
  }

  /**
   * Pergunta do bate-papo paralelo (AsideStore): entra na mesma fila das mensagens, só para agentes do omp. A extensão
   * só a inicia e confirma na hora; a resposta chega por outra rota. Mesmos resultados de `send`.
   */
  aside(agentId: string, request: AsideRequest): SendResult {
    const real = this.opts.office.get(agentId);
    const demo = real ? undefined : this.opts.demoAgent?.(agentId);
    const agent = real ?? demo;
    if (!agent) return { error: 'not-found' };
    if (agent.provider === 'zeroclaw') return { error: 'unavailable', reason: ERR_ZEROCLAW_ASIDE };
    if (agent.provider !== 'omp' && agent.provider !== 'commandcode') return { error: 'unavailable', reason: tr('só agentes do omp e do Command Code respondem perguntas paralelas') };
    const reason = unavailableReason(agent, real ? this.canMessage(agentId) : false);
    if (reason) return { error: 'unavailable', reason };
    if (this.openCount(agentId) >= MAX_OPEN) return { error: 'too-many' };
    const entry = this.entry(agentId, agent.sessionId, { text: '' });
    entry.aside = request;
    this.messages.set(entry.msg.id, entry);
    return { message: { ...entry.msg } };
  }

  /**
   * Retira da fila uma pergunta paralela que a extensão ainda não buscou (o usuário a cancelou): sem isto, a próxima
   * rodada a entregaria e o omp gastaria tokens com uma pergunta já desistida. Já buscada (`sent`), resolvida ou que
   * não é pergunta paralela: nada muda (a extensão é parada pelo `progress`, em AsideStore). Devolve true se retirou.
   */
  discard(id: string): boolean {
    const e = this.messages.get(id);
    if (!e?.aside || e.msg.status !== 'queued') return false;
    return this.messages.delete(id);
  }

  private openCount(agentId: string): number {
    let open = 0;
    for (const e of this.messages.values()) if (e.msg.agentId === agentId && !isFinal(e)) open++;
    return open;
  }

  private entry(agentId: string, target: string, body: Pick<Entry, 'text' | 'activity' | 'control'>): Entry {
    const now = this.now();
    const id = `m-${now.toString(36)}-${++this.seq}-${randomBytes(9).toString('base64url')}`;
    return { msg: { id, agentId, status: 'queued', createdAt: now, updatedAt: now }, target, ...body };
  }

  /** Situação de uma mensagem (sem o texto), ou undefined. */
  get(id: string): OutboxMessage | undefined {
    const e = this.messages.get(id);
    return e ? { ...e.msg } : undefined;
  }

  /**
   * Rodada do plugin: marca a presença da sessão e entrega as próximas mensagens do agente dela (marcando-as
   * `sent`). Sessão sem agente principal conhecido: nenhuma mensagem. Corpo inválido: lança InvalidRequest.
   */
  inbox(raw: unknown, onCompletions?: (agentId: string, session: string) => void): InboxMessage[] {
    const r = rec(raw);
    const session = shortStr(r?.session, ID_MAX);
    if (!r || !session) throw new InvalidRequest('esperado {session, account?}');
    const account = shortStr(r.account, ID_MAX);
    // O plugin do Claude Code, a extensão do omp e o mod do Command Code usam esta rota (cada sessão tem o próprio id); agentes do Codex nunca recebem por aqui.
    const agent = this.opts.office
      .list()
      .find((a) => a.kind === 'main' && (a.provider === undefined || a.provider === 'claude' || a.provider === 'omp' || a.provider === 'commandcode') &&
        a.sessionId === session && (!account || a.account === account) && present(a));
    if (!agent) return [];

    const now = this.now();
    const was = this.canMessage(agent.id);
    this.seen.set(agent.id, now);
    // Só a mudança de presença mexe no snapshot (a rodada se repete a cada 2 s).
    if (!was) this.opts.office.markDirty();
    if (r.completions === true && agent.provider === 'omp') onCompletions?.(agent.id, session);

    const out: InboxMessage[] = [];
    let blocked = false;
    for (const e of this.messages.values()) {
      if (out.length >= INBOX_BATCH) break;
      if (e.demo || e.codex || e.zeroclaw || e.msg.agentId !== agent.id || e.msg.status !== 'queued' || e.target !== session) continue;
      if (e.preparing) {
        blocked = true;
        continue;
      }
      if (blocked && !e.control && !e.aside) continue;
      // Command Code compactando: só controles saem; o texto não seria confirmado a tempo.
      if (r.hold === true && !e.control && !e.aside) {
        e.heldAt = now;
        continue;
      }
      if (agent.provider === 'commandcode' && e.control?.command === 'compact') blocked = true;
      this.setStatus(e, 'sent', now);
      e.session = session;
      e.sentAt = now;
      // Command Code: o mod antigo recusa `aside`, então os dois saem como `steer`, e `interrupt` diz qual para o turno.
      const mode = e.msg.deliverAs;
      const cc = agent.provider === 'commandcode';
      const deliverAs = cc && mode === 'aside' ? 'steer' : mode;
      out.push({ id: e.msg.id, text: e.text, ...(deliverAs ? { deliverAs } : {}), ...(cc && mode === 'steer' ? { interrupt: true as const } : {}), ...(e.control ? { control: e.control } : {}), ...(e.aside ? { aside: e.aside } : {}) });
    }
    return out;
  }

  /**
   * Confirmação do plugin: `sent` → `delivered` (ok) ou `failed` (com o motivo). Só vale da sessão que buscou a
   * mensagem; ids desconhecidos ou em outra situação são ignorados. Uma confirmação atrasada (a mensagem já tinha
   * falhado por falta dela) ainda corrige a situação: o plugin é quem sabe se o texto entrou.
   */
  ack(raw: unknown): void {
    const r = rec(raw);
    const session = shortStr(r?.session, ID_MAX);
    if (!r || !session || !Array.isArray(r.results)) throw new InvalidRequest('esperado {session, results: [{id, ok, error?}]}');
    const now = this.now();
    for (const x of ackResults(r)) {
      const e = this.messages.get(x.id);
      if (!e || e.demo || e.codex || e.zeroclaw || e.session !== session) continue;
      const agent = this.opts.office.get(e.msg.agentId);
      if (present(agent) && agent.sessionId === session) {
        const was = this.canMessage(e.msg.agentId);
        this.seen.set(e.msg.agentId, now);
        if (!was) this.opts.office.markDirty();
      }
      if (e.msg.status !== 'sent' && !(e.msg.status === 'failed' && e.late)) continue;
      if (x.ok) this.finish(e, 'delivered', now);
      else this.fail(e, now, x.error ?? ERR_REFUSED);
    }
  }

  /**
   * Rodada do auxiliar do Codex no host: marca a presença dele e entrega as próximas mensagens aos agentes do Codex
   * (marcando-as `sent`), na ordem de cada agente (nenhuma de um agente que ainda tem outra em entrega). No modo Node
   * quem entrega é o servidor: nada sai por aqui (sem entrega dobrada).
   */
  codexPoll(raw: unknown): CodexBridgeMessage[] {
    if (!rec(raw)) throw new InvalidRequest(tr('esperado um objeto JSON ({})'));
    const c = this.opts.codex;
    if (!c) return [];
    const now = this.now();
    const was = this.codexAvailable();
    this.bridgeAt = now;
    if (!was) this.opts.office.markDirty();
    if (c.run) return [];

    const busy = new Set<string>();
    for (const e of this.messages.values()) if (e.codex && e.msg.status === 'sent') busy.add(e.msg.agentId);
    const out: CodexBridgeMessage[] = [];
    for (const e of this.messages.values()) {
      if (out.length >= INBOX_BATCH) break;
      if (!e.codex || e.msg.status !== 'queued' || busy.has(e.msg.agentId)) continue;
      if (e.preparing) { busy.add(e.msg.agentId); continue; }
      busy.add(e.msg.agentId);
      const target = this.codexTarget(e, now);
      if (!target) continue;
      this.setStatus(e, 'sent', now);
      e.sentAt = now;
      e.via = 'bridge';
      out.push({ id: e.msg.id, account: target.account, codexHome: target.codexHome, thread: target.thread, text: e.text });
    }
    return out;
  }

  /**
   * Confirmação do auxiliar do Codex: `sent` → `delivered` (o `codex queue` aceitou) ou `failed` (com o motivo). Só
   * vale para as mensagens que ele buscou; a atrasada ainda corrige a situação, como no plugin. Corpo inválido: lança.
   */
  codexAck(raw: unknown): void {
    const r = rec(raw);
    if (!r || !Array.isArray(r.results)) throw new InvalidRequest('esperado {results: [{id, ok, error?}]}');
    const now = this.now();
    this.bridgeAt = now;
    for (const x of ackResults(r)) {
      const e = this.messages.get(x.id);
      if (!e || !e.codex || e.via !== 'bridge') continue;
      if (e.msg.status !== 'sent' && !(e.msg.status === 'failed' && e.late)) continue;
      if (x.ok) this.finish(e, 'delivered', now);
      else this.fail(e, now, x.error ?? ERR_CODEX_REFUSED);
    }
  }

  /** Relógio: prazos, agente que saiu, entrega fictícia do demo, presença que venceu e limpeza das resolvidas. */
  tick(): void {
    const now = this.now();
    for (const [id, e] of this.messages) {
      if (isFinal(e)) {
        if (now - e.msg.updatedAt >= this.keepMs) this.messages.delete(id);
        continue;
      }
      if (e.demo) {
        if (!present(this.opts.demoAgent?.(e.msg.agentId))) this.fail(e, now, ERR_GONE);
        else if (e.preparing && now - e.msg.createdAt >= this.queuedTimeoutMs) this.fail(e, now, ERR_NOT_FETCHED);
        else if (!e.preparing && now - e.msg.createdAt >= this.demoDeliveryMs) {
          if (this.opts.demoDeliver?.(e.msg.agentId, e.text)) this.finish(e, 'delivered', now);
          else this.fail(e, now, ERR_GONE);
        }
        continue;
      }
      const a = this.opts.office.get(e.msg.agentId);
      if (!present(a) && !(a && e.zeroclaw && this.opts.zeroclaw?.continuityLost(e.target))) this.fail(e, now, ERR_GONE);
      else if (e.msg.status === 'queued' && a && a.sessionId !== e.target) this.fail(e, now, ERR_SESSION_CHANGED);
      else if (e.msg.status === 'queued' && now - (e.heldAt ?? e.msg.createdAt) >= this.queuedTimeoutMs) {
        this.fail(e, now, e.zeroclaw ? ERR_ZEROCLAW_QUEUED : !e.codex ? ERR_NOT_FETCHED : this.opts.codex?.run ? ERR_CODEX_SLOW : ERR_CODEX_NOT_FETCHED);
      } else if (e.msg.status === 'sent' && now - (e.sentAt ?? now) >= this.sentTimeoutMs) {
        this.fail(e, now, e.zeroclaw ? ERR_ZEROCLAW_DELIVERY : e.codex ? ERR_CODEX_NOT_CONFIRMED : ERR_NOT_CONFIRMED);
        if (!e.zeroclaw) e.late = true;
      }
    }
    // Presença que venceu (ou de quem saiu): o snapshot volta a dizer que não dá para mandar mensagem.
    for (const [agentId, at] of this.seen) {
      if (now - at < this.presenceMs && present(this.opts.office.get(agentId))) continue;
      this.seen.delete(agentId);
      this.opts.office.markDirty();
    }
    if (this.bridgeAt !== undefined && now - this.bridgeAt >= this.presenceMs) {
      this.bridgeAt = undefined;
      // Sem o binário no modo Node, os agentes do Codex deixam de receber.
      if (!this.opts.codex?.run) this.opts.office.markDirty();
    }
    for (const [key, entry] of this.byRequestId) {
      if (now - entry.at >= IDEMPOTENCY_TTL_MS) this.byRequestId.delete(key);
    }
    this.pumpCodex();
    this.updateZeroClawPresence();
    this.pumpZeroClaw();
  }

  // ---------------------------------------------------------------- internos
  /** Invalidates only unsent work captured for this UUID; an active /new remains resolvable. */
  cancelZeroClawSession(sessionId: string, reason: string): void {
    for (const e of this.messages.values()) {
      if (e.zeroclaw && e.target === sessionId && e.msg.status === 'queued') this.fail(e, this.now(), reason);
    }
  }

  private zeroClawReason(agent: AgentInfo, control = false): string | undefined {
    const reason = unavailableReason(agent, !!this.opts.zeroclaw?.available(agent.sessionId, control));
    if (reason && agent.kind === 'main' && present(agent) && !control && this.opts.zeroclaw?.continuityLost(agent.sessionId)) return ERR_ZEROCLAW_CONTINUITY;
    return reason;
  }

  private updateZeroClawPresence(): void {
    const next = new Set(this.opts.office.list().filter(a => a.provider === 'zeroclaw' && this.canMessage(a.id)).map(a => a.id));
    if (next.size !== this.zeroClawPresence.size || [...next].some(id => !this.zeroClawPresence.has(id))) this.opts.office.markDirty();
    this.zeroClawPresence = next;
  }

  private pumpZeroClaw(): void {
    const delivery = this.opts.zeroclaw;
    if (!delivery) return;
    const blockedFollowUps = new Set<string>();
    const blockedSteers = new Set<string>();
    for (const e of this.messages.values()) {
      if (!e.zeroclaw || e.msg.status !== 'queued') continue;
      const agent = this.opts.office.get(e.msg.agentId);
      if (!present(agent)) {
        if (!(agent && delivery.continuityLost(e.target))) this.fail(e, this.now(), ERR_GONE);
        continue;
      }
      if (agent.sessionId !== e.target) { this.fail(e, this.now(), ERR_SESSION_CHANGED); continue; }
      if (this.now() - e.msg.createdAt >= this.queuedTimeoutMs) { this.fail(e, this.now(), ERR_ZEROCLAW_QUEUED); continue; }
      const steer = e.msg.deliverAs === 'steer';
      const blocked = steer ? blockedSteers : blockedFollowUps;
      if (!e.control && (e.preparing || blocked.has(e.target))) { blocked.add(e.target); continue; }
      if (!delivery.available(e.target, !!e.control)) continue;
      if (!e.control && !steer && delivery.busy(e.target)) continue;
      this.setStatus(e, 'sent', this.now());
      e.sentAt = this.now();
      const work = e.control
        ? (e.control.stop ? delivery.stopSession(e.target) : delivery.newSession(e.target, agent.id)).then(() => ({ ok: true as const }))
        : delivery.sendMessage(e.target, e.text);
      void work.then(result => {
        if (e.msg.status !== 'sent') return;
        if (result.ok) this.finish(e, 'delivered', this.now());
        else this.fail(e, this.now(), result.error);
        this.updateZeroClawPresence();
        this.pumpZeroClaw();
      }, () => {
        if (e.msg.status === 'sent') this.fail(e, this.now(), ERR_ZEROCLAW_UNAVAILABLE);
        this.updateZeroClawPresence();
        this.pumpZeroClaw();
      });
    }
  }


  private bridgeRecent(): boolean {
    return this.bridgeAt !== undefined && this.now() - this.bridgeAt < this.presenceMs;
  }

  /** Thread e pasta da conta de uma mensagem ao Codex; sem elas, a mensagem falha (e devolve undefined). */
  private codexTarget(e: Entry, now: number): { account: string; codexHome: string; thread: string } | undefined {
    const a = this.opts.office.get(e.msg.agentId);
    if (!present(a)) return void this.fail(e, now, ERR_GONE);
    if (a.sessionId !== e.target) return void this.fail(e, now, ERR_SESSION_CHANGED);
    const codexHome = this.opts.codex?.homeOf(a.account);
    if (!codexHome) return void this.fail(e, now, ERR_CODEX_HOME);
    return { account: a.account, codexHome, thread: a.sessionId };
  }

  /**
   * Modo Node: roda `codex queue` para a próxima mensagem de cada agente do Codex (uma por vez por agente, na ordem;
   * a seguinte sai quando a anterior termina).
   */
  private pumpCodex(): void {
    const run = this.opts.codex?.run;
    if (!run) return;
    const busy = new Set<string>();
    for (const e of this.messages.values()) if (e.codex && e.msg.status === 'sent') busy.add(e.msg.agentId);
    const now = this.now();
    for (const e of this.messages.values()) {
      if (!e.codex || e.msg.status !== 'queued' || busy.has(e.msg.agentId)) continue;
      if (e.preparing) { busy.add(e.msg.agentId); continue; }
      busy.add(e.msg.agentId);
      const target = this.codexTarget(e, now);
      if (!target) continue;
      this.setStatus(e, 'sent', now);
      e.sentAt = now;
      e.via = 'node';
      run({ codexHome: target.codexHome, thread: target.thread, text: e.text }).then(
        (r) => this.codexDone(e, r),
        (err: unknown) => this.codexDone(e, { ok: false, error: errMsg(err) }),
      );
    }
  }

  /** Fim de um `codex queue` rodado daqui. */
  private codexDone(e: Entry, r: CodexQueueResult): void {
    if (this.messages.get(e.msg.id) !== e) return;
    if (e.msg.status !== 'sent' && !(e.msg.status === 'failed' && e.late)) return;
    const now = this.now();
    if (r.ok) this.finish(e, 'delivered', now);
    else this.fail(e, now, truncate(r.error, ERROR_MAX) || ERR_CODEX_REFUSED);
    this.pumpCodex();
  }

  private setStatus(e: Entry, status: OutboxMessage['status'], now: number): void {
    e.msg.status = status;
    e.msg.updatedAt = now;
  }

  /** Resolve a mensagem: o texto não é mais necessário. */
  private finish(e: Entry, status: 'delivered' | 'failed', now: number): void {
    this.setStatus(e, status, now);
    delete e.late;
    if (status === 'delivered') {
      delete e.msg.error;
      // A do demo vai para o agente fictício (Office.deliverDemoMessage).
      if (!e.demo && e.activity) this.opts.office.addActivity(e.msg.agentId, { id: `${e.msg.agentId}#msg:${e.msg.id}`, at: now, ...e.activity }, false);
    }
    e.text = '';
    delete e.aside;
    try {
      this.opts.onSettled?.(e.msg.id, status, e.msg.error);
    } catch (err) {
      log.warnOnce(`messages-settled:${errMsg(err)}`, tr('Mensagens: falha ao avisar a resolução de uma mensagem ({0}).', [errMsg(err)]));
    }
  }

  private fail(e: Entry, now: number, error: string): void {
    e.msg.error = error;
    this.finish(e, 'failed', now);
  }
}
