// Modelo do escritório: agentes (reais e de demonstração), salas, feed e avisos.
// Os observadores de fontes (sources/watcher.ts) chamam os métodos de mutação; o hub SSE
// chama commit() (com throttle) para obter o snapshot novo, o feed e os avisos pendentes.
import type {
  AccountInfo,
  Activity,
  AgentDetail,
  AgentInfo,
  AgentStats,
  AgentStatus,
  FeedItem,
  Notice,
  NoticeLevel,
  OfficeSnapshot,
  PermissionDecision,
  PermissionRequestInfo,
  Provider,
  PtyInfo,
  PtyStatus,
  RoomInfo,
  ShellJob,
  SourceInfo,
  TaskItem,
  UpdateStatus,
  NoticeKind,
} from '../../shared/types';
import { NEW_CAST_PREFIX } from '../../shared/types';
import { excerptOf } from '../deliveries/deliveries';
import { SHELL_WAIT_TOOL, SPECIAL, type ShellOutcome } from '../../shared/activity';
import { nameKey } from '../../shared/appearance';
import { DemoSimulator } from '../../shared/demo/simulator';
import { describeGitHubEvent, githubEventKey, RoomEffects, type GitHubEvent } from '../../shared/github';
import { hash32 } from '../../shared/hash';
import { nameFromType, uniqueName } from '../../shared/names';
import { applyPermission } from '../permissions/registry';
import type { NameStore } from './names';
import { CastStore, type CastMember } from './cast';
import { ROOM_NAME_MAX } from './room-aliases';
import { normalizeCwd, roomDisplayNames, SlotAllocator } from './rooms';
import { tr } from '../../shared/i18n';
import type { WorldMeta } from '../../shared/world/api';

export const OFFLINE_GRACE_MS = 20_000;
export const DONE_GRACE_MS = 25_000;
/** Quanto o aviso de fim do Command Code espera a resposta aparecer no arquivo. */
const DONE_REPLY_WAIT_MS = 5_000;
export const SLOT_COOLDOWN_MS = 30_000;
export const NOTICE_DEDUPE_MS = 10_000;
/** Aviso "está esperando o shell": no máximo um a cada 10 min por agente. */
export const SHELL_NOTICE_DEDUPE_MS = 600_000;
/** Evento do GitHub mais velho que isto (linha antiga relida) não anima a sala nem gera aviso. */
export const GITHUB_LIVE_MS = 120_000;
const RECENT_LIMIT = 30;
/** Respostas guardadas por agente em `replies` (o balão de não lidas do app mostra até isso). */
export const REPLIES_LIMIT = 99;
/**
 * Atividades de cada agente que vão no snapshot (SSE). O snapshot inteiro sai a cada mudança, e o
 * `recent` completo era ~87% dele; a linha do tempo longa vem de GET /api/agents/:id e o feed já
 * transmite cada atividade à parte.
 */
export const SNAPSHOT_RECENT = 8;
const HISTORY_LIMIT = 200;
const FEED_LIMIT = 200;

export interface OfficeDeps {
  names: NameStore;
  cast?: CastStore;
  castLauncher?: () => { state(id: string): 'calling' | 'dismissing' | undefined; isOpened(id: string): boolean; available(): boolean } | undefined;
  /** Nome escolhido pelo usuário para a sala da pasta (model/room-aliases.ts), se houver. */
  roomAlias?: (path: string) => string | undefined;
  /** Usa o título da sessão quando a sala não tem apelido. */
  roomTitles?: boolean;
  version: string;
  /** Build do cliente servido (ver OfficeSnapshot.meta.build); ausente no modo dev e nos testes. */
  build?: () => string | undefined;
  startedAt: number;
  /** Contas reais, com o nº de sessões abertas de cada uma. */
  accounts: (sessions: ReadonlyMap<string, number>) => AccountInfo[];
  sources: () => SourceInfo[];
  /** Nome amigável da conta (ex.: "Conta D") para os avisos. */
  accountName: (id: string) => string | undefined;
  /** Terminal ligado (ver OfficeSnapshot.meta.terminal e ServerConfig.terminal). */
  terminal?: boolean;
  /** Pedidos de permissão pendentes por agente (PermissionRegistry.snapshot), postos no snapshot. */
  permissions?: () => ReadonlyMap<string, PermissionRequestInfo>;
  /**
   * Agentes cuja sessão o registro de mensagens vê conectada (MessageRegistry.reachable): viram AgentInfo.canMessage.
   * Ausente = mensagens pelo escritório desligadas (OfficeSnapshot.meta.messages).
   */
  messages?: () => ReadonlySet<string>;
  /** Verificação de versão nova no GitHub (ver OfficeSnapshot.meta.updates). */
  updates?: () => UpdateStatus;
  /** Terminais interativos (PtyManager): estado do recurso e os abertos. */
  ptys?: () => { status: PtyStatus; list: PtyInfo[] };
  /** Habblaud World (WorldService.meta; ver OfficeSnapshot.meta.world). */
  world?: () => WorldMeta;
  /** Opção "sala do omp segue o projeto" (OfficeSnapshot.meta.ompRoomByProject); ausente = sem omp. */
  ompRoomByProject?: () => boolean;
  now?: () => number;
}

/** O que o transcript sabe sobre o agente (aplicado de uma vez). */
export interface TranscriptSummary {
  title?: string;
  cwd?: string;
  projectBinding?: AgentInfo['projectBinding'];
  tasks: TaskItem[];
  stats: AgentStats;
  model?: string;
  thinking?: string;
  models?: string[];
  skillsAvailable?: true;
  /** Command Code: fila de mensagens informada pelo mod. */
  queuedMessages?: AgentInfo['queuedMessages'];
  modelPrices?: AgentInfo['modelPrices'];
  nonZdrModels?: string[];
  stopNow?: true;
  /** omp: contexto em uso e janela do modelo (extensão). */
  context?: AgentInfo['context'];
  /** omp: sugestões da próxima mensagem (extensão); só no principal. */
  prediction?: string[];
  gitBranch?: string;
  permissionMode?: string;
  /** Primeiro evento conhecido (subagentes: o início real, depois de ler o começo do arquivo). */
  firstAt?: number;
  lastAt?: number;
}

export interface MainInput {
  id: string;
  /** Ferramenta do agente (AgentInfo.provider); ausente = 'claude'. Os subagentes herdam a do principal. */
  provider?: Provider;
  account: string;
  sessionId: string;
  cwd: string;
  role: string;
  cast?: string;
  startedAt: number;
  status: AgentStatus;
  waitingFor?: string;
}

export interface SubInput {
  id: string;
  parentId: string;
  sessionId: string;
  role: string;
  agentType?: string;
  title?: string;
  background: boolean;
  startedAt: number;
  /** Entra ocioso (membro de equipe esperando a próxima tarefa). */
  idle?: boolean;
}

interface AgentRecord {
  info: AgentInfo;
  history: Activity[];
  removeAt?: number;
  /** Início do turno atual (para "Concluiu em X"). */
  turnStart?: number;
  /** O runtime pode anunciar idle antes de o transcript entregar a resposta final. */
  pendingDoneAt?: number;
  /** Atividade "Concluiu" sintetizada pela mudança de status (substituída pela do transcript, se vier). */
  synthDone?: { id: string; at: number };
  /** Atividade "Precisa de você" sintetizada; ao sair da espera, a atividade anterior volta a ser a atual. */
  synthWait?: { id: string; prev?: Activity };
  /** Balão "Esperando o shell" sintetizado neste episódio do status 'shell' (e a atividade que ele cobriu). */
  shellWait?: { id: string; prev?: Activity };
}

/** O que terminou (para a atividade 'ShellDone' e o aviso). */
export interface ShellDoneInput {
  /** Id do job (tarefa em segundo plano ou tool_use): torna a atividade idempotente numa releitura. */
  id: string;
  label: string;
  startedAt: number;
  command?: string;
}


export interface CommitResult {
  snapshot: OfficeSnapshot;
  changed: boolean;
  feed: FeedItem[];
  notices: Notice[];
}

/**
 * Chamado como "Novo" (fora do elenco): sem membro, o visual e o nome são sorteados, mas o id `novo-…` fica no agente
 * para o lançador acompanhar a chamada, dispensar e encerrar por ociosidade.
 */
function keepNewCast(info: AgentInfo, cast: string | undefined): void {
  // Conversa retomada em outro terminal: vale o id da chamada nova, senão o lançador a dá por perdida e a encerra.
  if (cast?.startsWith(NEW_CAST_PREFIX) && (!info.cast || info.cast.startsWith(NEW_CAST_PREFIX))) info.cast = cast;
}

/** Pergunta ainda sem resposta (o balão dela já diz que o agente espera você). */
function isOpenQuestion(a: Activity | undefined): boolean {
  return a?.kind === 'ask' && a.text !== SPECIAL.answered().text;
}

function zeroStats(): AgentStats {
  return { toolCalls: 0, tokensIn: 0, tokensOut: 0, subagents: 0 };
}

function cloneAgent(a: AgentInfo): AgentInfo {
  const c: AgentInfo = { ...a, recent: a.recent.slice(), tasks: a.tasks.map((t) => ({ ...t })), stats: { ...a.stats } };
  if (a.shells) c.shells = a.shells.map((j) => ({ ...j }));
  if (a.parts) c.parts = { ...a.parts };
  return c;
}

/**
 * Nomes em uso, comparados sem diferenciar caixa nem forma Unicode: pickName e NameStore.assign só chamam `has`, então
 * "Ana" (guardado ou do pool) conta como ocupado quando "ana" foi escolhido para uma sala.
 */
class NameSet extends Set<string> {
  private folded = new Set<string>();
  override add(name: string): this {
    // O construtor de Set chama add antes dos campos existirem: só use `new NameSet()` sem argumentos.
    this.folded?.add(nameKey(name));
    return super.add(name);
  }
  override has(name: string): boolean {
    return this.folded.has(nameKey(name));
  }
}

const byStart = (a: ShellJob, b: ShellJob) => a.startedAt - b.startedAt || a.id.localeCompare(b.id);

/** Resposta final deste turno no histórico. */
function finalReplyOf(rec: AgentRecord, now: number): Activity | undefined {
  return rec.history.findLast((a) => a.finalReply && a.at >= (rec.turnStart ?? now));
}

export class Office {
  private agents = new Map<string, AgentRecord>();
  private rooms = new Map<string, { path: string; createdAt: number }>();
  private slots = new SlotAllocator(SLOT_COOLDOWN_MS);
  private roomNames = new Map<string, string>();
  private feed: FeedItem[] = [];
  private pendingFeed: FeedItem[] = [];
  private pendingNotices: Notice[] = [];
  private noticeAt = new Map<string, number>();
  private listeners = new Set<() => void>();
  private rev = 0;
  private dirty = true;
  private last: OfficeSnapshot | null = null;
  private demo: DemoSimulator | null = null;
  private demoSnap: OfficeSnapshot | null = null;
  private booting = false;
  /** Fontes bootando agora (beginBoot/endBoot contados): o boot só termina quando todas terminaram. */
  private bootDepth = 0;
  private bootFeed: FeedItem[] = [];
  /** Festa/alarme das salas (eventos do GitHub). */
  private effects = new RoomEffects();
  private seq = 0;
  private readonly now: () => number;
  readonly cast: CastStore;
  /** Índice de inteligência por modelo (server/intelligence); ausente = desligado. */
  private intelligence: ((models: readonly string[] | undefined) => Record<string, number> | undefined) | undefined;

  constructor(private readonly deps: OfficeDeps) {
    this.now = deps.now ?? Date.now;
    this.cast = deps.cast ?? new CastStore(null);
  }

  /** Avisado (síncrono) sempre que algo muda; o hub decide quando fazer commit(). */
  onChange(cb: () => void): () => void {
    this.listeners.add(cb);
    return () => void this.listeners.delete(cb);
  }

  markDirty(): void {
    this.dirty = true;
    this.listeners.forEach((cb) => cb());
  }

  /** Passa a anotar o índice de inteligência nos agentes principais (e recalcula os abertos). */
  setModelIntelligence(lookup: (models: readonly string[] | undefined) => Record<string, number> | undefined): void {
    this.intelligence = lookup;
    let changed = false;
    for (const { info } of this.agents.values()) {
      if (info.kind !== 'main') continue;
      const v = lookup(info.models);
      if (JSON.stringify(info.modelIntelligence) === JSON.stringify(v)) continue;
      if (v) info.modelIntelligence = v;
      else delete info.modelIntelligence;
      changed = true;
    }
    if (changed) this.markDirty();
  }

  // ---------------------------------------------------------------- boot

  /**
   * Durante o boot: sem avisos; o feed é montado em ordem cronológica no final. Contado: cada fonte de agentes
   * (sources/source.ts) chama beginBoot ao começar a reconstruir as sessões abertas e endBoot ao terminar (num
   * `finally`, inclusive se o boot for assíncrono); o escritório só fica "pronto" (feed ordenado, balões de
   * espera, sem avisos atrasados) quando a última termina.
   */
  beginBoot(): void {
    if (this.bootDepth++ > 0) return;
    this.booting = true;
    this.bootFeed = [];
  }

  endBoot(): void {
    if (this.bootDepth === 0) return; // endBoot sem beginBoot: ignorado
    if (--this.bootDepth > 0) return;
    this.booting = false;
    const sorted = this.bootFeed.sort((a, b) => a.activity.at - b.activity.at).slice(-FEED_LIMIT);
    this.bootFeed = [];
    this.feed = [...this.feed, ...sorted].slice(-FEED_LIMIT);
    // Quem já estava esperando por você quando o servidor subiu ganha o balão "Precisa de você"
    // (durante o boot nada é sintetizado; sem aviso, porque não é novidade).
    for (const rec of this.agents.values()) {
      const info = rec.info;
      if (info.status !== 'waiting' || rec.synthWait || isOpenQuestion(info.activity)) continue;
      const prev = info.activity;
      const act: Activity = { id: `${info.id}#wait:${++this.seq}`, at: info.statusSince, ...SPECIAL.waiting(info.waitingFor) };
      this.addActivity(info.id, act, true, { feed: false });
      rec.synthWait = prev ? { id: act.id, prev } : { id: act.id };
    }
    this.markDirty();
  }

  /** Alguma fonte ainda está bootando. */
  isBooting(): boolean {
    return this.booting;
  }

  // ---------------------------------------------------------------- consultas

  has(id: string): boolean {
    return this.agents.has(id);
  }

  get(id: string): AgentInfo | undefined {
    return this.agents.get(id)?.info;
  }

  /** Agentes reais presentes (inclusive em período de graça). */
  list(): AgentInfo[] {
    return [...this.agents.values()].map((r) => r.info);
  }

  /** Pasta do projeto da sala (cwd original, sem normalizar). */
  roomPath(roomId: string): string | undefined {
    return this.rooms.get(roomId)?.path;
  }

  roomName(roomId: string): string {
    return this.roomNames.get(roomId) ?? roomId.split('/').filter(Boolean).pop() ?? roomId;
  }

  castIdle(agent: AgentInfo): void {
    this.notice('character', agent.id, 'info', tr('💤 {0} foi dispensado por ociosidade em {1}', [agent.name, this.roomName(agent.roomId)]), agent.roomId);
    this.markDirty();
  }

  detail(id: string): AgentDetail | undefined {
    const rec = this.agents.get(id);
    if (rec) return { agent: cloneAgent(rec.info), history: rec.history.slice() };
    const demo = this.demoSnap?.agents.find((a) => a.id === id);
    return demo ? { agent: cloneAgent(demo), history: demo.recent.slice() } : undefined;
  }

  recentFeed(n: number): FeedItem[] {
    return this.feed.slice(-n);
  }

  isDemo(): boolean {
    return this.demo !== null;
  }

  // ---------------------------------------------------------------- agentes principais

  addMain(p: MainInput): void {
    const now = this.now();
    const existing = this.agents.get(p.id);
    if (existing) {
      // Sessão que voltou durante o período de graça.
      delete existing.removeAt;
      if (p.cast && p.cast !== this.cast.binding(p.sessionId)) {
        this.applyCast(existing.info, this.castFor({ id: p.id, session: p.sessionId, explicit: p.cast }));
        keepNewCast(existing.info, p.cast);
        this.castFallbackNotice(existing.info, p.cast);
        this.markDirty();
      }
      this.setStatus(p.id, p.status, p.waitingFor);
      return;
    }
    const roomId = normalizeCwd(p.cwd);
    this.ensureRoom(roomId, now);
    const chosen = this.castFor({ id: p.id, session: p.sessionId, explicit: p.cast });
    const person = chosen ?? this.deps.names.assign(p.sessionId, this.takenNames(undefined, p.sessionId));
    const saved = chosen ? undefined : this.deps.names.appearance(p.sessionId);
    const info: AgentInfo = {
      id: p.id,
      kind: 'main',
      roomId,
      name: person.name,
      look: person.look,
      role: p.role,
      sessionId: p.sessionId,
      account: p.account,
      status: p.status,
      recent: [],
      tasks: [],
      startedAt: p.startedAt,
      lastEventAt: p.startedAt,
      statusSince: now,
      stats: zeroStats(),
      seed: chosen?.seed ?? saved?.seed ?? hash32(p.id),
    };
    if (p.provider && p.provider !== 'claude') info.provider = p.provider;
    if (p.provider === 'commandcode') info.asideDelivery = true;
    if (chosen) {
      info.cast = chosen.id;
      if (chosen.parts) info.parts = { ...chosen.parts };
    } else {
      if (saved?.parts) info.parts = { ...saved.parts };
      if (!saved) this.deps.names.setAppearance(p.sessionId, { seed: info.seed });
      keepNewCast(info, p.cast);
    }
    if (chosen) this.rememberCast(info);
    if (p.status === 'waiting') info.waitingFor = p.waitingFor ?? tr('responder no terminal');
    const rec: AgentRecord = { info, history: [] };
    if (p.status === 'working') rec.turnStart = now;
    this.agents.set(p.id, rec);
    this.castFallbackNotice(info, p.cast);
    const acc = this.deps.accountName(p.account);
    this.notice('arrive', p.id, 'info', tr('👋 {0} chegou em {1}{2}', [info.name, this.roomName(roomId), acc ? ` (${acc})` : '']), roomId);
    this.markDirty();
  }

  /** Mesmo processo, sessão nova (/clear, /resume): o personagem continua, tarefas e números zeram. */
  switchSession(id: string, sessionId: string): void {
    const rec = this.agents.get(id);
    if (!rec || rec.info.sessionId === sessionId) return;
    const info = rec.info;
    const bound = this.cast.binding(info.sessionId);
    if (bound) this.cast.bind(sessionId, bound);
    if (!info.cast) this.deps.names.remember(sessionId, { name: info.name, look: info.look }, { seed: info.seed, parts: info.parts });
    info.sessionId = sessionId;
    this.applyCast(info, this.castFor({ id, session: sessionId }));
    this.castFallbackNotice(info);
    info.tasks = [];
    info.stats = zeroStats();
    delete info.title;
    if (this.deps.roomTitles) this.recomputeRoomNames();
    this.addActivity(id, { id: `${id}#clear:${++this.seq}`, at: this.now(), ...SPECIAL.cleared() }, true);
    this.markDirty();
  }

  setStatus(id: string, status: AgentStatus, waitingFor?: string, eventAt?: number): void {
    const rec = this.agents.get(id);
    if (!rec) return;
    const info = rec.info;
    const prev = info.status;
    const reason = status === 'waiting' ? (waitingFor ?? tr('responder no terminal')) : undefined;
    if (prev === status && info.waitingFor === reason) return;
    const now = this.now();
    if (prev !== status) {
      info.status = status;
      info.statusSince = now;
    }
    if (reason) info.waitingFor = reason;
    else delete info.waitingFor;
    const room = this.roomName(info.roomId);

    if (status === 'working' && (prev === 'idle' || prev === 'shell' || rec.turnStart === undefined)) rec.turnStart = eventAt ?? now;
    if (status !== 'idle') delete rec.pendingDoneAt;
    if (status === 'shell' && prev !== 'shell') {
      // Terminou o turno com shell(s) rodando: o balão (fillShellActivity) e o aviso falam da espera, não de "concluiu".
      const { label } = this.shellSummary(rec);
      this.notice('shell', id, 'info', tr('⏳ {0} está esperando o shell em {1}{2}', [info.name, room, label ? `: ${label}` : '']), info.roomId, {
        dedupeMs: SHELL_NOTICE_DEDUPE_MS,
      });
    }
    if (prev === 'shell' && status !== 'shell' && rec.shellWait) {
      // Saiu da espera sem nada novo no transcript: volta a mostrar o que estava antes do balão sintetizado.
      if (info.activity?.id === rec.shellWait.id && rec.shellWait.prev) info.activity = rec.shellWait.prev;
      delete rec.shellWait;
    }
    if (status === 'waiting' && prev !== 'waiting') {
      if (!this.booting && !isOpenQuestion(info.activity)) {
        const prevActivity = info.activity;
        const act: Activity = { id: `${id}#wait:${++this.seq}`, at: now, ...SPECIAL.waiting(reason) };
        this.addActivity(id, act, true);
        rec.synthWait = prevActivity ? { id: act.id, prev: prevActivity } : { id: act.id };
      }
      // Um pedido de permissão ou pergunta recente do mesmo agente já avisou com mais detalhe.
      const typed = this.noticeAt.get(`${id}|typedWait`);
      if (typed === undefined || now - typed >= NOTICE_DEDUPE_MS) {
        this.notice('wait', id, 'alert', tr('✋ {0} precisa de você em {1}: {2}', [info.name, room, reason]), info.roomId, {
          repeatable: true,
          extra: { wait: 'terminal', reason },
        });
      }
    }
    if (prev === 'waiting' && status !== 'waiting' && rec.synthWait) {
      // Saiu da espera sem nada novo no transcript: volta a mostrar o que estava fazendo.
      if (info.activity?.id === rec.synthWait.id && rec.synthWait.prev) info.activity = rec.synthWait.prev;
      delete rec.synthWait;
    }
    if (prev === 'working' && status === 'idle') {
      const cur = info.activity;
      // Command Code: um turno só de texto não troca a atividade; a falha do turno anterior não vale para este.
      const stale = info.provider === 'commandcode' && !!cur && cur.at < (rec.turnStart ?? 0);
      const interrupted = !stale && ((cur?.kind === 'wait' && cur.text === SPECIAL.interrupted().text) ||
        (info.provider === 'commandcode' && cur?.kind === 'error' && cur.text === SPECIAL.error().text));
      if (!this.booting && cur?.kind !== 'done' && !interrupted) {
        const act: Activity = { id: `${id}#done:${++this.seq}`, at: now, ...SPECIAL.turnDone(rec.turnStart ? now - rec.turnStart : undefined) };
        if (rec.turnStart) act.durationMs = now - rec.turnStart;
        this.addActivity(id, act, true);
        rec.synthDone = { id: act.id, at: now };
      }
      if (info.provider === 'commandcode') {
        // A resposta vem do arquivo, que pode chegar depois do evento do mod: sem ela, o aviso espera (ver tick).
        const reply = finalReplyOf(rec, now);
        if (!interrupted && !this.booting) {
          if (reply) this.doneNotice(rec, eventAt ?? now, reply.detail);
          else rec.pendingDoneAt = now;
        }
      } else if (info.provider === 'omp' || info.provider === 'codex') {
        if (cur?.kind === 'done' && cur.at >= (rec.turnStart ?? now)) {
          if (cur.detail) this.doneNotice(rec, eventAt ?? now, cur.detail);
        } else if (!interrupted && !this.booting) rec.pendingDoneAt = eventAt ?? now;
      } else {
        // Não buscar uma resposta mais antiga por trás de ferramentas ou de uma falha.
        const last = rec.history.findLast(a => a.kind !== 'done');
        this.doneNotice(rec, now, last?.finalReply && last.at >= (rec.turnStart ?? now) ? last.detail : undefined, interrupted);
      }
    }
    this.markDirty();
  }

  private doneNotice(rec: AgentRecord, at: number, reply?: string, interrupted = false): void {
    const { info } = rec;
    const excerpt = reply ? excerptOf(reply) : '';
    this.notice('done', info.id, 'success', tr('✅ {0} concluiu em {1}', [info.name, this.roomName(info.roomId)]), info.roomId, {
      repeatable: true,
      extra: {
        ...(rec.turnStart ? { durationMs: at - rec.turnStart } : {}),
        ...(interrupted ? { interrupted: true } : {}),
        ...(excerpt ? { excerpt } : {}),
      },
    });
  }

  /**
   * Ocupado, mas o transcript não diz nada novo há um tempo (a última atividade é o fim do turno
   * anterior — ex.: esperando subagentes em segundo plano): mostra algo coerente com "trabalhando".
   */
  fillWorkingActivity(id: string): void {
    const rec = this.agents.get(id);
    if (!rec || rec.info.status !== 'working') return;
    const cur = rec.info.activity;
    const now = this.now();
    if (cur && (cur.kind !== 'done' || now - cur.at < 15_000)) return;
    // Parado num comando em primeiro plano (sem resultado ainda): não está "pensando", está esperando o comando.
    if (rec.info.shells?.some((j) => !j.background)) return;
    const busySubs = [...this.agents.values()].some((r) => r.info.parentId === id && r.info.status === 'working');
    const desc = busySubs ? SPECIAL.supervising() : SPECIAL.think();
    this.addActivity(id, { id: `${id}#busy:${++this.seq}`, at: now, ...desc }, true, { filler: true });
  }

  // ---------------------------------------------------------------- shells

  /** Shells que o agente está esperando (lista vazia = nenhum; o campo some do snapshot). */
  setShells(id: string, jobs: readonly ShellJob[]): void {
    const rec = this.agents.get(id);
    if (!rec) return;
    const info = rec.info;
    if (info.status === 'offline' || (info.kind === 'sub' && info.status === 'done')) jobs = [];
    const next = jobs.length ? jobs.map((j) => ({ ...j })).sort(byStart) : undefined;
    if (JSON.stringify(info.shells) === JSON.stringify(next)) return;
    if (next) info.shells = next;
    else delete info.shells;
    this.markDirty();
  }

  /**
   * Status 'shell': o balão mostra "Esperando o shell: <rótulo>" — nunca o "Concluiu em …" do fim do turno.
   * Só cobre o que ficou para trás (fim de turno, atividades anteriores à espera, o próprio balão com outro
   * rótulo); o que acontece durante a espera (ex.: o fim de um dos shells) continua aparecendo.
   * O primeiro balão de cada espera vai para o feed; as atualizações, não.
   */
  fillShellActivity(id: string): void {
    const rec = this.agents.get(id);
    if (!rec || rec.info.status !== 'shell') return;
    const info = rec.info;
    const { label, count, detail } = this.shellSummary(rec);
    const desc = SPECIAL.waitingShell(label, count, detail);
    const cur = info.activity;
    const mine = cur?.tool === SHELL_WAIT_TOOL;
    if (mine && cur.text === desc.text) return;
    if (cur && !mine && cur.kind !== 'done' && cur.at > info.statusSince) return;
    const now = this.now();
    const act: Activity = { id: `${id}#shell-wait:${++this.seq}`, at: Math.max(now, info.statusSince), ...desc };
    const first = !rec.shellWait;
    const prev = mine ? rec.shellWait?.prev : cur;
    this.addActivity(id, act, true, { filler: !first || this.booting });
    rec.shellWait = prev ? { id: act.id, prev } : { id: act.id };
  }

  /**
   * Um shell em segundo plano terminou: atividade 'ShellDone' (o mundo comemora; `error` = falhou/morto)
   * e aviso de sucesso/falha. `live: false` = releitura do passado (só histórico, sem aviso).
   */
  shellDone(id: string, job: ShellDoneInput, outcome: ShellOutcome, at: number, opts: { live?: boolean; summary?: string } = {}): void {
    const rec = this.agents.get(id);
    if (!rec) return;
    const info = rec.info;
    const live = opts.live !== false;
    const ms = Math.max(0, at - job.startedAt);
    const act: Activity = { id: `${id}#shell-done:${job.id}`, at, ...SPECIAL.shellDone(job.label, outcome, ms, opts.summary ?? job.command) };
    if (outcome === 'ok') act.durationMs = ms;
    this.addActivity(id, act, true, { feed: live });
    if (!live || outcome === 'killed') return;
    const room = this.roomName(info.roomId);
    const text =
      outcome === 'ok' ? tr('✅ {0}: shell terminou em {1} — {2}', [info.name, room, job.label]) : tr('❌ {0}: shell falhou em {1} — {2}', [info.name, room, job.label]);
    this.notice('shellDone', id, outcome === 'ok' ? 'success' : 'warn', text, info.roomId, { dedupeKey: `${id}|shellDone|${job.id}` });
  }

  /**
   * Evento do GitHub visto no transcript (PR aberto/mergeado, push, CI, release; ver shared/github.ts):
   * atividade no histórico e, ao vivo, aviso e efeito na sala (festa ou alarme). `key` (o tool_use)
   * torna a atividade idempotente numa releitura; `live: false` ou linha antiga = só histórico.
   */
  githubEvent(id: string, ev: GitHubEvent, opts: { key: string; at: number; live?: boolean }): void {
    const rec = this.agents.get(id);
    if (!rec) return;
    const info = rec.info;
    const now = this.now();
    const live = opts.live !== false && !this.booting && now - opts.at < GITHUB_LIVE_MS;
    const d = describeGitHubEvent(ev, info.name, this.roomName(info.roomId));
    this.addActivity(id, { id: `${id}#gh:${opts.key}:${ev.kind}`, at: opts.at, ...d.activity }, true, { feed: live });
    if (!live) return;
    // o mesmo CI visto de novo (gh run view depois do watch) não repete o aviso por 2 min
    const ci = ev.kind === 'ci_failed' || ev.kind === 'ci_passed';
    this.notice('github', id, d.level, d.notice, info.roomId, { dedupeKey: `${info.roomId}|gh|${githubEventKey(ev)}`, dedupeMs: ci ? 120_000 : NOTICE_DEDUPE_MS });
    if (this.effects.apply(info.roomId, ev, now, id)) this.markDirty();
  }

  /** Rótulo do shell mais antigo (Bash antes de Monitor), quantos são e o detalhe (comando). */
  private shellSummary(rec: AgentRecord): { label?: string; count: number; detail?: string } {
    let jobs = rec.info.shells ?? [];
    if (!jobs.length) {
      // Sem shells próprios conhecidos: algum subagente pode ter disparado o comando.
      jobs = this.descendants(rec.info.id)
        .flatMap((r) => r.info.shells ?? [])
        .filter((j) => j.background)
        .sort(byStart);
    }
    const shells = jobs.filter((j) => j.kind === 'shell' && j.background);
    const main = shells[0] ?? jobs.find((j) => j.kind === 'shell') ?? jobs[0];
    if (!main) return { count: 0 };
    // "Esperando 2 shells": conta os Bash em segundo plano (monitores só se não houver nenhum).
    const out: { label?: string; count: number; detail?: string } = { label: main.label, count: shells.length || jobs.length };
    if (main.command) out.detail = main.command;
    return out;
  }

  closeMain(id: string): void {
    const rec = this.agents.get(id);
    if (!rec || rec.info.status === 'offline') return;
    const now = this.now();
    const info = rec.info;
    info.status = 'offline';
    info.statusSince = now;
    delete info.waitingFor;
    delete info.skillsAvailable;
    delete info.queuedMessages;
    delete info.prediction;
    // Os shells morrem com a sessão.
    delete info.shells;
    delete rec.shellWait;
    rec.removeAt = now + OFFLINE_GRACE_MS;
    // Subagentes ainda presentes saem junto.
    for (const sub of this.descendants(id)) {
      delete sub.info.shells;
      if (sub.info.status !== 'done') {
        sub.info.status = 'done';
        sub.info.statusSince = now;
      }
      sub.removeAt = Math.min(sub.removeAt ?? Infinity, rec.removeAt);
    }
    this.notice('leave', id, 'info', tr('🚪 {0} encerrou a sessão', [info.name]), info.roomId);
    this.markDirty();
  }

  /** A sessão é de outra conta que não a suposta ao entrar. */
  setAccount(id: string, account: string): void {
    const rec = this.agents.get(id);
    if (!rec || rec.info.account === account) return;
    rec.info.account = account;
    this.markDirty();
  }

  /** Move a sessão e seus subagentes; remove a sala anterior se ficou vazia. */
  moveMain(id: string, cwd: string): void {
    const rec = this.agents.get(id);
    const roomId = normalizeCwd(cwd);
    if (!rec || rec.info.kind !== 'main' || rec.info.roomId === roomId) return;
    this.ensureRoom(roomId, this.now());
    rec.info.roomId = roomId;
    this.applyCast(rec.info, this.castFor({ id, session: rec.info.sessionId }));
    this.castFallbackNotice(rec.info);
    for (const sub of this.descendants(id)) {
      sub.info.roomId = roomId;
      this.applyCast(sub.info, this.castFor({ id: sub.info.id, session: sub.info.sessionId, sub: true, role: sub.info.role, agentType: sub.info.agentType }));
    }
    this.dropEmptyRooms();
    this.notice('arrive', id, 'info', tr('🚚 {0} foi para {1}', [rec.info.name, this.roomName(roomId)]), roomId);
    this.markDirty();
  }

  // ---------------------------------------------------------------- subagentes

  addSub(p: SubInput): boolean {
    const parent = this.agents.get(p.parentId);
    if (!parent) return false;
    const now = this.now();
    const existing = this.agents.get(p.id);
    if (existing) {
      this.reactivateSub(p.id);
      return true;
    }
    const chosen = this.castFor({ id: p.id, session: p.sessionId, role: p.role, agentType: p.agentType, sub: true });
    const taken = this.takenNames();
    const typed = parent.info.provider !== 'omp' && p.agentType && p.agentType !== 'workflow-subagent' ? nameFromType(p.agentType) : null;
    const person = chosen ?? (typed ? { name: uniqueName(typed.name, taken), look: typed.look } : this.deps.names.assign(p.id, taken));
    const info: AgentInfo = {
      id: p.id,
      kind: 'sub',
      parentId: p.parentId,
      roomId: parent.info.roomId,
      name: person.name,
      look: person.look,
      role: p.role,
      sessionId: p.sessionId,
      account: parent.info.account,
      status: p.idle ? 'idle' : 'working',
      recent: [],
      tasks: [],
      startedAt: p.startedAt,
      lastEventAt: p.startedAt,
      statusSince: now,
      stats: zeroStats(),
      seed: chosen?.seed ?? hash32(p.id),
    };
    if (chosen) { info.cast = chosen.id; if (chosen.parts) info.parts = { ...chosen.parts }; }
    if (parent.info.provider) info.provider = parent.info.provider;
    if (p.agentType) info.agentType = p.agentType;
    if (p.title) info.title = p.title;
    if (p.background) info.background = true;
    this.agents.set(p.id, { info, history: [], turnStart: now });
    this.markDirty();
    return true;
  }

  /** Atualiza o pai visível sem entregar nem recriar o subagente. */
  moveSub(id: string, parentId: string): void {
    const sub = this.agents.get(id);
    if (sub?.info.kind !== 'sub' || sub.info.parentId === parentId) return;
    for (let ancestor: string | undefined = parentId; ancestor; ancestor = this.agents.get(ancestor)?.info.parentId) {
      if (ancestor === id) return;
    }
    sub.info.parentId = parentId;
    this.markDirty();
  }

  completeSub(id: string, opts: { notify?: boolean } = {}): void {
    const rec = this.agents.get(id);
    if (!rec || rec.info.kind !== 'sub' || rec.info.status === 'done' || rec.info.status === 'offline') return;
    const now = this.now();
    const info = rec.info;
    info.status = 'done';
    info.statusSince = now;
    delete info.shells;
    rec.removeAt = now + DONE_GRACE_MS;
    if (!this.booting && info.activity?.kind !== 'done') {
      const act: Activity = { id: `${id}#done:${++this.seq}`, at: now, ...SPECIAL.turnDone(now - info.startedAt), durationMs: now - info.startedAt };
      this.addActivity(id, act, true);
      rec.synthDone = { id: act.id, at: now };
    }
    if (opts.notify !== false) {
      const parent = info.parentId ? this.agents.get(info.parentId)?.info : undefined;
      const what = info.title ? `“${info.title}”` : tr('o trabalho');
      this.notice('deliver', id, 'success', tr('📦 {0} entregou {1} para {2}', [info.name, what, parent?.name ?? tr('o agente principal')]), info.roomId);
    }
    this.markDirty();
  }

  /** Subagente concluído voltou a escrever (ex.: recebeu nova mensagem): volta ao trabalho. */
  reactivateSub(id: string): void {
    const rec = this.agents.get(id);
    if (!rec || rec.info.kind !== 'sub' || rec.info.status !== 'done') return;
    const parent = rec.info.parentId ? this.agents.get(rec.info.parentId) : undefined;
    if (!parent || parent.info.status === 'offline') return;
    rec.info.status = 'working';
    rec.info.statusSince = this.now();
    delete rec.removeAt;
    delete rec.synthDone;
    this.markDirty();
  }

  isSubDone(id: string): boolean {
    const s = this.agents.get(id)?.info.status;
    return s === 'done' || s === 'offline';
  }

  // ---------------------------------------------------------------- dados do transcript

  applyTranscript(id: string, t: TranscriptSummary): void {
    const rec = this.agents.get(id);
    if (!rec) return;
    const info = rec.info;
    let changed = false;
    const set = <K extends keyof AgentInfo>(k: K, v: AgentInfo[K] | undefined) => {
      if (info[k] === v || JSON.stringify(info[k]) === JSON.stringify(v)) return;
      if (v === undefined) delete info[k];
      else info[k] = v;
      changed = true;
    };
    const setStats = (next: AgentStats) => {
      const cur = info.stats;
      if (
        cur.toolCalls === next.toolCalls &&
        cur.tokensIn === next.tokensIn &&
        cur.tokensOut === next.tokensOut &&
        cur.subagents === next.subagents &&
        cur.costUSD === next.costUSD &&
        cur.linesAdded === next.linesAdded &&
        cur.linesRemoved === next.linesRemoved &&
        cur.compactions === next.compactions
      ) return;
      info.stats = { ...next };
      changed = true;
    };
    if (info.kind === 'main') {
      if (info.provider === 'omp') {
        set('cwd', t.cwd);
        set('projectBinding', t.projectBinding);
        set('skillsAvailable', t.skillsAvailable);
      }
      set('title', t.title);
      if (changed && this.deps.roomTitles) this.recomputeRoomNames();
    }
    if ((info.tasks.length > 0 || t.tasks.length > 0) && JSON.stringify(info.tasks) !== JSON.stringify(t.tasks)) {
      info.tasks = t.tasks.map((x) => ({ ...x }));
      changed = true;
    }
    setStats(t.stats);
    set('model', t.model);
    set('thinking', t.thinking);
    if (info.kind === 'main') {
      set('models', t.models);
      set('modelPrices', t.modelPrices);
      if (info.provider === 'commandcode') {
        set('nonZdrModels', t.nonZdrModels);
        set('stopNow', t.stopNow);
        set('skillsAvailable', t.skillsAvailable);
        set('queuedMessages', t.queuedMessages);
      }
      set('modelIntelligence', this.intelligence?.(t.models));
    }
    set('context', t.context);
    if (info.kind === 'main') set('prediction', t.prediction);
    set('gitBranch', t.gitBranch);
    set('permissionMode', t.permissionMode);
    if (info.kind === 'sub' && t.firstAt !== undefined && t.firstAt < info.startedAt) {
      info.startedAt = t.firstAt;
      changed = true;
    }
    if (t.lastAt !== undefined && t.lastAt > info.lastEventAt) {
      info.lastEventAt = t.lastAt;
      changed = true;
    }
    if (changed) this.markDirty();
  }

  /**
   * Registra uma atividade. `feed: false` = só histórico (ex.: releitura do fim de um transcript
   * antigo ao abrir uma sessão retomada — não é novidade para o feed ao vivo).
   */
  addActivity(id: string, activity: Activity, current: boolean, opts: { feed?: boolean; filler?: boolean; replace?: boolean } = {}): void {
    const rec = this.agents.get(id);
    if (!rec) return;
    const info = rec.info;
    // O "Concluiu" do Command Code não traz texto: quem encerra a espera dele é a resposta final.
    if ((info.provider === 'commandcode' ? activity.finalReply : activity.kind === 'done') && rec.pendingDoneAt !== undefined && opts.feed !== false &&
        activity.at >= (rec.turnStart ?? rec.pendingDoneAt) && !rec.history.some(a => a.id === activity.id)) {
      if (activity.detail) this.doneNotice(rec, rec.pendingDoneAt, activity.detail);
      delete rec.pendingDoneAt;
    }
    // "Concluiu" vindo do transcript substitui o que sintetizamos pela mudança de status.
    if (activity.kind === 'done' && rec.synthDone && activity.at - rec.synthDone.at < 60_000) {
      const synthId = rec.synthDone.id;
      const replaced: Activity = { ...activity, id: synthId };
      const swap = (list: Activity[]) => list.map((a) => (a.id === synthId ? replaced : a));
      info.recent = swap(info.recent);
      rec.history = swap(rec.history);
      if (info.activity?.id === synthId || (current && info.status === 'done')) info.activity = replaced;
      if (info.provider === 'codex') this.updateFeed(synthId, replaced);
      delete rec.synthDone;
      this.markDirty();
      return;
    }
    // Releitura de um transcript regravado (ex.: o omp reescreveu o slot do título): `recent` guarda só 30, então
    // sozinho ele deixa passar as mais antigas e o histórico (200) recebia cópias de tudo.
    const historyIndex = rec.history.findIndex((a) => a.id === activity.id);
    const recentIndex = info.recent.findIndex((a) => a.id === activity.id);
    const old = rec.history[historyIndex] ?? info.recent[recentIndex];
    if (old) {
      if (!opts.replace) return;
      // Command Code: a chamada que o arquivo trouxe antes passa a ser a atual quando o mod a vê rodar.
      if (current && info.provider === 'commandcode') info.activity = old;
      const replacement = { ...activity, at: old.at };
      if (historyIndex >= 0) rec.history[historyIndex] = replacement;
      if (recentIndex >= 0) info.recent = info.recent.with(recentIndex, replacement);
      if (info.activity?.id === activity.id) info.activity = replacement;
      this.markDirty();
      return;
    }
    if (activity.kind !== 'done' && info.status !== 'done') delete rec.synthDone;
    info.recent = [...info.recent, activity].slice(-RECENT_LIMIT);
    rec.history.push(activity);
    if (rec.history.length > HISTORY_LIMIT) rec.history.splice(0, rec.history.length - HISTORY_LIMIT);
    if (current || !info.activity) info.activity = activity;
    if (activity.at > info.lastEventAt) info.lastEventAt = activity.at;
    // Uma instrução nova começa um turno (base do "Concluiu em X").
    if (activity.kind === 'prompt') rec.turnStart = activity.at;
    if (activity.kind === 'respond' && info.kind === 'main') info.replies = [...(info.replies ?? []), activity.at].sort((a, b) => a - b).slice(-REPLIES_LIMIT);
    // `filler` (só preenche o balão do personagem) nunca vai para o feed.
    if (!opts.filler) {
      const item: FeedItem = {
        id: activity.id,
        agentId: id,
        roomId: info.roomId,
        agentName: info.name,
        roomName: this.roomName(info.roomId),
        account: info.account,
        activity,
      };
      if (this.booting) this.bootFeed.push(item);
      else if (opts.feed !== false) this.pushFeed([item]);
    }
    this.markDirty();
  }

  /**
   * Atividades anteriores à janela lida no boot (do começo do transcript, lido em segundo plano):
   * entram só no histórico longo (GET /api/agents/:id), sem feed, sem mudar a atividade atual.
   */
  mergeHistory(id: string, older: readonly Activity[]): void {
    const rec = this.agents.get(id);
    if (!rec || !older.length) return;
    const seen = new Set(rec.history.map((a) => a.id));
    const add = older.filter((a) => !seen.has(a.id));
    if (!add.length) return;
    rec.history = [...add, ...rec.history].sort((a, b) => a.at - b.at).slice(-HISTORY_LIMIT);
  }

  // ---------------------------------------------------------------- pedidos de permissão (server/permissions)

  /**
   * Aviso de pedido de permissão (ou de pergunta do AskUserQuestion) vindo do hook. O dedupe é por pedido
   * (`requestId`): dois pedidos seguidos avisam os dois, e um "precisa de você" genérico logo antes não engole este.
   * Depois dele, o "precisa de você" genérico do status fica calado por 10 s (é o mesmo pedido, outro caminho).
   */
  noticePermission(id: string, what: string, kind: 'permission' | 'question' = 'permission', requestId?: string): void {
    const info = this.agents.get(id)?.info;
    if (!info) return;
    const room = this.roomName(info.roomId);
    const text = kind === 'question' ? tr('❓ {0} tem uma pergunta em {1}: {2}', [info.name, room, what]) : tr('🔐 {0} pede permissão em {1}: {2}', [info.name, room, what]);
    this.notice('wait', id, 'alert', text, info.roomId, {
      dedupeKey: `${id}|${kind}|${requestId ?? what}`,
      extra: { wait: kind, reason: what, ...(requestId ? { requestId } : {}) },
    });
    if (!this.booting) this.noticeAt.set(`${id}|typedWait`, this.now());
    this.markDirty();
  }

  /** Decisão para um pedido fictício do demo. true = o pedido era do demo (e foi respondido). */
  decideDemoPermission(requestId: string, d: PermissionDecision): boolean {
    if (!this.demo) return false;
    const now = this.now();
    if (!this.demo.decidePermission(requestId, d, now)) return false;
    this.demoSnap = this.demo.snapshot(now);
    this.markDirty();
    return true;
  }

  /** Pedido fictício do demo (já vem completo no snapshot). */
  demoPermission(requestId: string): PermissionRequestInfo | undefined {
    return this.demoSnap?.agents.find((a) => a.permission?.id === requestId)?.permission;
  }

  // ---------------------------------------------------------------- mensagens pelo escritório (server/messages)

  /** Agente fictício do demo (só existe no snapshot), para o registro de mensagens. */
  demoAgent(id: string): AgentInfo | undefined {
    return this.demoSnap?.agents.find((a) => a.id === id);
  }

  /** Entrega fictícia de uma mensagem a um agente do demo. false = ele já saiu (ou o demo foi desligado). */
  deliverDemoMessage(agentId: string, text: string): boolean {
    if (!this.demo) return false;
    const now = this.now();
    if (!this.demo.receiveMessage(agentId, text, now)) return false;
    this.demoSnap = this.demo.snapshot(now);
    this.markDirty();
    return true;
  }

  // ---------------------------------------------------------------- demonstração

  setDemo(enabled: boolean): void {
    if (enabled === this.isDemo()) return;
    const now = this.now();
    if (enabled) {
      this.demo = new DemoSimulator({ idPrefix: 'demo:' }, now);
      this.demoSnap = this.demo.snapshot(now);
    } else {
      this.demo = null;
      this.demoSnap = null;
    }
    this.recomputeRoomNames();
    this.markDirty();
  }

  // ---------------------------------------------------------------- elenco

  private castFor(p: { id: string; session: string; explicit?: string; sub?: boolean; role?: string; agentType?: string }): CastMember | undefined {
    const free = (m: CastMember) => !(this.deps.castLauncher?.()?.state(m.id) && !(p.explicit === m.id && this.deps.castLauncher?.()?.state(m.id) === 'calling')) && ![...this.agents.values()].some((r) => r.info.id !== p.id && r.removeAt === undefined && r.info.cast === m.id);
    if (p.sub) {
      const usable = this.cast.list().filter(free);
      if (p.role === '__advisor') return usable.find((m) => m.kind === 'advisor');
      const type = p.agentType?.toLowerCase();
      // Tipo listado vence; sem tipos, o personagem serve a qualquer subagente.
      return usable.find((m) => m.kind === 'sub' && !!type && !!m.match?.some((t) => t.toLowerCase() === type))
        ?? usable.find((m) => m.kind === 'sub' && !m.match?.length);
    }
    const wanted = p.explicit ?? this.cast.binding(p.session);
    if (!wanted) return undefined;
    const member = this.cast.get(wanted);
    if (member && p.explicit) this.cast.bind(p.session, member.id);
    return member && member.kind === 'main' && free(member) ? member : undefined;
  }

  private castFallbackNotice(info: AgentInfo, explicit?: string): void {
    if (info.cast) return;
    const id = explicit ?? this.cast.binding(info.sessionId);
    const member = id ? this.cast.get(id) : undefined;
    if (!member) return;
    const room = this.roomName(info.roomId);
    const occupied = [...this.agents.values()].find((r) => r.info.id !== info.id && r.removeAt === undefined && r.info.cast === member.id);
    const text = tr('{0} está ocupado em {1}; {2} assumiu a sessão', [member.name, occupied ? this.roomName(occupied.info.roomId) : room, info.name]);
    this.notice('character', info.id, 'info', text, info.roomId);
  }

  private applyCast(info: AgentInfo, member?: CastMember): void {
    const key = info.kind === 'main' ? info.sessionId : info.id;
    const person = member ?? this.deps.names.assign(key, this.takenNames(info.id));
    const saved = !member && info.kind === 'main' ? this.deps.names.appearance(key) : undefined;
    info.name = person.name;
    info.look = person.look;
    info.seed = member?.seed ?? saved?.seed ?? hash32(info.id);
    if (!member && info.kind === 'main' && !saved) this.deps.names.setAppearance(key, { seed: info.seed });
    if (member) info.cast = member.id;
    // "Novo" segue com o id `novo-…` ao trocar de pasta ou sessão: é ele que o lançador usa para dispensar.
    else if (!info.cast?.startsWith(NEW_CAST_PREFIX)) delete info.cast;
    if (member?.parts ?? saved?.parts) info.parts = { ...(member?.parts ?? saved?.parts) };
    else delete info.parts;
    if (member && info.kind === 'main') this.rememberCast(info);
  }

  private rememberCast(info: AgentInfo): void {
    const member = info.cast && this.cast.get(info.cast);
    if (!member || member.kind !== 'main') return;
    const { [info.roomId]: previous, ...rest } = member.last ?? {};
    const { [info.roomId]: cli, ...others } = member.lastRuntime ?? {};
    const commandcode = info.provider === 'commandcode';
    // Reinsere a sala no fim: a última chave é a sessão mais recente (o "Continuar" do Chamar usa ela).
    if (previous === info.sessionId && !!cli === commandcode && Object.keys(member.last!).at(-1) === info.roomId) return;
    const lastRuntime = commandcode ? { ...others, [info.roomId]: 'commandcode' as const } : others;
    this.cast.put({ ...member, last: { ...rest, [info.roomId]: info.sessionId }, lastRuntime });
  }

  requestCast(id: string, castId: string): void {
    const rec = this.agents.get(id);
    if (!rec || rec.info.kind !== 'main') return;
    this.applyCast(rec.info, this.castFor({ id, session: rec.info.sessionId, explicit: castId }));
    keepNewCast(rec.info, castId);
    this.castFallbackNotice(rec.info, castId);
    this.markDirty();
  }

  /** Grava o membro; `from` (criar a partir de um agente principal): o nome dele não conflita e ele passa a vestir o membro. */
  putCast(member: CastMember, from?: string): 'ok' | 'conflict' {
    if ([...this.agents.values()].some((r) => r.info.id !== from && r.info.cast !== member.id && nameKey(r.info.name) === nameKey(member.name))) return 'conflict';
    if ((this.demoSnap?.agents ?? []).some((a) => nameKey(a.name) === nameKey(member.name))) return 'conflict';
    if (!this.cast.put(member)) return 'conflict';
    for (const r of this.agents.values()) {
      if (r.info.cast !== member.id) continue;
      const info = r.info;
      const chosen = this.castFor({ id: info.id, session: info.sessionId, sub: info.kind === 'sub', role: info.role, agentType: info.agentType });
      this.applyCast(info, chosen);
      if (info.kind === 'main' && !chosen) this.castFallbackNotice(info);
    }
    if (from) this.dress(from, member.id);
    this.markDirty();
    return 'ok';
  }

  deleteCast(id: string): boolean {
    if (!this.cast.delete(id)) return false;
    for (const r of this.agents.values()) if (r.info.cast === id) this.applyCast(r.info);
    this.markDirty();
    return true;
  }

  dress(id: string, castId: string): 'ok' | 'not-found' | 'conflict' {
    const rec = this.agents.get(id);
    const member = this.cast.get(castId);
    if (!rec || rec.removeAt !== undefined || rec.info.kind !== 'main' || !member || member.kind !== 'main') return 'not-found';
    if ([...this.agents.values()].some((r) => r.info.id !== id && r.removeAt === undefined && r.info.cast === castId)) return 'conflict';
    this.cast.bind(rec.info.sessionId, castId);
    this.applyCast(rec.info, member);
    this.markDirty();
    return 'ok';
  }

  undress(id: string): 'ok' | 'not-found' {
    const rec = this.agents.get(id);
    if (!rec || rec.removeAt !== undefined || rec.info.kind !== 'main') return 'not-found';
    this.cast.unbind(rec.info.sessionId);
    this.applyCast(rec.info);
    this.markDirty();
    return 'ok';
  }

  private updateFeed(id: string, activity: Activity): void {
    const i = this.feed.findIndex((f) => f.id === id);
    if (i < 0) return;
    const item: FeedItem = { ...this.feed[i], activity };
    this.feed[i] = item;
    const p = this.pendingFeed.findIndex((f) => f.id === id);
    if (p >= 0) this.pendingFeed[p] = item;
    else this.pendingFeed.push(item);
  }

  // ---------------------------------------------------------------- relógio

  /** Avança o demo e remove quem já cumpriu o período de graça. Chamar a cada ~250 ms. */
  tick(): void {
    const now = this.now();
    if (this.demo) {
      const r = this.demo.tick(now);
      if (r.changed) {
        this.demoSnap = this.demo.snapshot(now);
        this.recomputeRoomNames();
        this.dirty = true;
      }
      if (r.feed.length) this.pushFeed(r.feed);
      this.pendingNotices.push(...r.notices);
      if (r.changed || r.feed.length || r.notices.length) this.markDirty();
    }
    let removed = false;
    for (const [id, rec] of this.agents) {
      // Turno do Command Code sem texto final: o aviso sai sem resumo, em vez de ficar pendurado.
      if (rec.info.provider === 'commandcode' && rec.pendingDoneAt !== undefined && now - rec.pendingDoneAt >= DONE_REPLY_WAIT_MS) {
        if (rec.info.status === 'idle') this.doneNotice(rec, rec.pendingDoneAt, finalReplyOf(rec, rec.pendingDoneAt)?.detail);
        delete rec.pendingDoneAt;
        this.markDirty();
      }
      if (rec.removeAt !== undefined && now >= rec.removeAt) {
        this.agents.delete(id);
        removed = true;
      }
    }
    // festa acabou / alarme expirou: o snapshot sai sem o efeito
    if (this.effects.prune(now)) this.markDirty();
    if (removed) {
      this.dropEmptyRooms();
      this.markDirty();
    }
  }

  /** Fecha uma revisão: devolve o snapshot (novo, se algo mudou), o feed e os avisos pendentes. */
  commit(): CommitResult {
    let changed = false;
    if (this.dirty || !this.last) {
      // Se build() lançar, nada é consumido: rev, dirty, last, feed e avisos ficam como estavam
      // e o próximo commit() refaz o snapshot.
      const rev = this.rev;
      this.rev++;
      try {
        this.last = this.build();
      } catch (err) {
        this.rev = rev;
        throw err;
      }
      this.dirty = false;
      changed = true;
    }
    const feed = this.pendingFeed;
    const notices = this.pendingNotices;
    this.pendingFeed = [];
    this.pendingNotices = [];
    return { snapshot: this.last!, changed, feed, notices };
  }

  // ---------------------------------------------------------------- internos

  private build(): OfficeSnapshot {
    const now = this.now();
    const entries = new Map(this.rooms);
    for (const r of this.demoSnap?.rooms ?? []) entries.set(r.id, { path: r.path, createdAt: r.createdAt });
    this.slots.sync(entries.keys(), now);
    const rooms: RoomInfo[] = [...entries]
      .map(([id, r]) => ({
        id,
        name: this.roomName(id),
        path: r.path,
        slot: this.slots.slotOf(id) ?? 0,
        seed: hash32(id),
        createdAt: r.createdAt,
      }))
      .sort((a, b) => a.slot - b.slot);
    // festa/alarme (eventos do GitHub): das salas reais ou do demo
    for (const room of rooms) {
      const effect = this.effects.get(room.id, now) ?? this.demoSnap?.rooms.find((r) => r.id === room.id)?.effect;
      if (effect) room.effect = { ...effect };
    }
    const perms = this.deps.permissions?.();
    const real = [...this.agents.values()].map((r) => applyPermission(cloneAgent(r.info), perms?.get(r.info.id)));
    const launcher = this.deps.castLauncher?.();
    for (const a of real) if (a.kind === 'main' && a.cast && launcher?.isOpened(a.cast)) a.castOpened = true;
    const occupied = new Set(real.filter((a) => a.status !== 'offline' && a.status !== 'done').map((a) => a.cast));
    const reserve = this.cast.list().filter((m) => m.kind === 'main' && !occupied.has(m.id)).map((m) => ({
      cast: m.id, name: m.name, look: m.look, seed: m.seed, ...(m.parts ? { parts: m.parts } : {}), state: launcher?.state(m.id) ?? 'idle' as const,
    }));
    const reach = this.deps.messages?.();
    // Mensagens pelo escritório: principais presentes cuja sessão está com o plugin conectado. No demo quem decide é
    // o simulador; com o recurso desligado, ninguém recebe.
    for (const a of real) if (reach?.has(a.id) && a.kind === 'main' && a.status !== 'offline' && a.status !== 'done') a.canMessage = true;
    const demoAgents = (this.demoSnap?.agents ?? []).map((a) => {
      if (reach || !a.canMessage) return a;
      const { canMessage: _off, ...rest } = a;
      return rest;
    });
    const trim = (a: AgentInfo): AgentInfo => (a.recent.length > SNAPSHOT_RECENT ? { ...a, recent: a.recent.slice(-SNAPSHOT_RECENT) } : a);
    const sessions = new Map<string, number>();
    for (const a of real) if (a.kind === 'main' && a.status !== 'offline') sessions.set(a.account, (sessions.get(a.account) ?? 0) + 1);
    const ptys = this.deps.ptys?.();
    return {
      rev: this.rev,
      serverTime: now,
      rooms,
      agents: [...real, ...demoAgents].map(trim),
      reserve,
      accounts: [...this.deps.accounts(sessions), ...(this.demoSnap?.accounts ?? [])],
      ...(ptys ? { ptys: ptys.list } : {}),
      meta: {
        demo: this.isDemo(),
        sources: this.deps.sources(),
        startedAt: this.deps.startedAt,
        version: this.deps.version,
        build: this.deps.build?.(),
        terminal: this.deps.terminal === true,
        messages: this.deps.messages !== undefined,
        ...(ptys ? { pty: ptys.status } : {}),
        updates: this.deps.updates?.(),
        ...(this.deps.world ? { world: this.deps.world() } : {}),
        ...(this.deps.ompRoomByProject ? { ompRoomByProject: this.deps.ompRoomByProject() } : {}),
      },
    };
  }

  /**
   * Nomes que o sorteio não pode dar: os de quem está no escritório (menos `exceptId` e os agentes principais da sessão
   * `exceptSession`) e os escolhidos para as salas.
   */
  private takenNames(exceptId?: string, exceptSession?: string): Set<string> {
    const used = new NameSet();
    for (const r of this.agents.values()) {
      if (r.info.id === exceptId || (exceptSession && r.info.kind === 'main' && r.info.sessionId === exceptSession)) continue;
      used.add(r.info.name);
    }
    for (const a of this.demoSnap?.agents ?? []) used.add(a.name);
    for (const member of this.cast.list()) used.add(member.name);
    return used;
  }

  private descendants(id: string): AgentRecord[] {
    const out: AgentRecord[] = [];
    const queue = [id];
    while (queue.length) {
      const cur = queue.shift()!;
      for (const rec of this.agents.values()) {
        if (rec.info.parentId === cur) {
          out.push(rec);
          queue.push(rec.info.id);
        }
      }
    }
    return out;
  }

  /** Tira as salas sem ninguém (nem em período de graça). */
  private dropEmptyRooms(): void {
    const occupied = new Set([...this.agents.values()].map((r) => r.info.roomId));
    for (const id of [...this.rooms.keys()]) if (!occupied.has(id)) this.rooms.delete(id);
    this.recomputeRoomNames();
  }

  private ensureRoom(roomId: string, now: number): void {
    if (this.rooms.has(roomId)) return;
    this.rooms.set(roomId, { path: roomId, createdAt: now });
    this.recomputeRoomNames();
    this.notice('room', roomId, 'info', tr('🏗️ Nova sala: {0}', [this.roomName(roomId)]), roomId);
  }

  private recomputeRoomNames(): void {
    const paths = new Map([...this.rooms].map(([id, r]) => [id, r.path]));
    for (const r of this.demoSnap?.rooms ?? []) paths.set(r.id, r.path);
    this.roomNames = roomDisplayNames(paths);
    for (const [id, path] of paths) {
      const alias = this.deps.roomAlias?.(path) ?? (this.deps.roomTitles ? this.sessionRoomTitle(id) : undefined);
      if (alias) this.roomNames.set(id, alias);
    }
  }

  private sessionRoomTitle(roomId: string): string | undefined {
    for (const { info } of this.agents.values()) {
      if (info.roomId !== roomId || info.kind !== 'main' || !info.title) continue;
      const title = info.title.replace(/\s+/g, ' ').trim();
      if (title) return title.length > ROOM_NAME_MAX ? `${title.slice(0, ROOM_NAME_MAX - 1)}…` : title;
    }
    return undefined;
  }

  /** Um nome de sala mudou (renomear): recalcula e transmite. */
  refreshRoomNames(): void {
    this.recomputeRoomNames();
    this.markDirty();
  }

  private pushFeed(items: FeedItem[]): void {
    this.pendingFeed.push(...items);
    this.feed.push(...items);
    if (this.feed.length > FEED_LIMIT) this.feed.splice(0, this.feed.length - FEED_LIMIT);
  }

  private notice(
    kind: NoticeKind,
    key: string,
    level: NoticeLevel,
    text: string,
    roomId?: string,
    opts: {
      dedupeKey?: string;
      dedupeMs?: number;
      /** Dentro da janela de dedupe sai mesmo assim, com `repeat` (o Zaplaud precisa de cada borda; a web ignora). */
      repeatable?: boolean;
      extra?: Pick<Notice, 'wait' | 'reason' | 'requestId' | 'durationMs' | 'interrupted' | 'excerpt'>;
    } = {},
  ): void {
    if (this.booting) return;
    const now = this.now();
    const k = opts.dedupeKey ?? `${key}|${kind}`;
    const window = opts.dedupeMs ?? NOTICE_DEDUPE_MS;
    const last = this.noticeAt.get(k);
    const repeat = last !== undefined && now - last < window;
    if (repeat && !opts.repeatable) return;
    if (!repeat) this.noticeAt.set(k, now);
    if (this.noticeAt.size > 2_000) {
      // Só esquece o que já passou da janela mais longa (a do aviso de shell).
      for (const [nk, t] of this.noticeAt) if (now - t > Math.max(NOTICE_DEDUPE_MS, SHELL_NOTICE_DEDUPE_MS)) this.noticeAt.delete(nk);
    }
    const n: Notice = { id: `n-${now.toString(36)}-${++this.seq}`, level, text, at: now, kind, ...opts.extra };
    if (repeat) n.repeat = true;
    if (kind !== 'room') n.agentId = key;
    if (roomId) n.roomId = roomId;
    this.pendingNotices.push(n);
  }
}
