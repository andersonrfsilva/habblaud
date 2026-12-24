// Terminal (Server-Sent Events) em GET /api/agents/:id/terminal: a conversa da sessão
// (prompts, respostas, ferramentas e resultados) reconstruída do transcript JSONL por sources/terminal.ts.
// Eventos nomeados: init | append, mais live_text efêmero para agentes OMP com ?live=1. A rota
// (http/app.ts) já conferiu que o recurso está ligado e que o acesso é local.
//
// Cada conexão tem o próprio FileTail e o próprio parser (o da ferramenta do agente: SourceSet.parserFor; o do
// Claude Code por padrão): ao conectar, lê o fim do transcript (≈4 MB, últimas 500 entradas) e manda `init`;
// depois, polling de ~400 ms manda `append` com o que for novo.
// Transcript truncado/substituído (ou trocado por /clear no mesmo processo) = parser novo e `init` de
// novo. Agentes do demo não têm transcript: a conversa fictícia sai de demoTerminalEntries a cada ~500 ms.
// Sessões do histórico (GET /api/sessions/:conta/:sessionId/terminal, http/sessions.ts) usam o mesmo
// leitor sobre o transcript já validado pela rota, com polling mais espaçado (~2 s).
import { lstatSync } from 'node:fs';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { setImmediate as yieldImmediate } from 'node:timers/promises';
import { demoTerminalEntries } from '../../shared/demo/terminal';
import type { Activity, AgentInfo, TerminalEntry, TerminalInit, TerminalLiveText } from '../../shared/types';
import { errMsg, log } from '../log';
import type { Office } from '../model/office';
import { FileTail } from '../sources/tail';
import { createTerminalParser, marked, prepare, TEXT_MAX, type TerminalParser } from '../sources/terminal';
import { sendJson } from './app';
import { frame, openSse } from './sse';
import { tr } from '../../shared/i18n';

/** Terminais abertos ao mesmo tempo (cada um lê o transcript por conta própria). */
export const MAX_STREAMS = 8;
/** Quanto do fim do transcript é lido para o `init`. */
export const INIT_TAIL_BYTES = 4 * 1024 * 1024;
/** Entradas mandadas no `init` (as mais recentes). */
export const INIT_ENTRIES = 500;
export const POLL_MS = 400;
export const DEMO_POLL_MS = 500;
/** Sessão do histórico: quase sempre encerrada (o polling só pega uma retomada com /resume). */
export const SESSION_POLL_MS = 2_000;
const PING_MS = 15_000;
/** Cliente lento demais (buffer acumulado acima disto) é desconectado; o EventSource reconecta. */
const MAX_BUFFERED = 8 * 1024 * 1024;
/** Stream sem drenagem por este tempo é encerrado para não segurar vaga de MAX_STREAMS. */
const DRAIN_STALL_MS = 45_000;
/** Leituras (de até 8 MB cada) por ciclo de polling: o resto fica para o próximo. */
const READS_PER_POLL = 4;
const MAX_INIT_READS = 64;
/** Prefixo dos ids dos agentes de demonstração (ver Office.setDemo). */
const DEMO_PREFIX = 'demo:';

export interface TerminalOptions {
  office: Office;
  /** Caminho do transcript de um agente real (SourceSet.transcriptPathOf). */
  transcriptPathOf: (agentId: string) => string | undefined;
  /**
   * Parser da conversa de um agente real (SourceSet.parserFor): um NOVO a cada chamada. Ausente, ou undefined,
   * = createParser.
   */
  parserFor?: (agentId: string) => TerminalParser | undefined;
  /** Fábrica do parser padrão (testes); padrão: createTerminalParser (o do Claude Code). */
  createParser?: () => TerminalParser;
  /** Conversa fictícia dos agentes do demo (testes); padrão: demoTerminalEntries. */
  demoEntries?: (agent: AgentInfo, history: Activity[]) => TerminalEntry[];
  maxStreams?: number;
  initTailBytes?: number;
  initEntries?: number;
  pollMs?: number;
  demoPollMs?: number;
  sessionPollMs?: number;
  pingMs?: number;
}

/** O que mudou desde o último ciclo: `init` substitui tudo; `stop` = não há mais o que acompanhar. */
interface PollResult {
  init?: TerminalInit;
  append?: TerminalEntry[];
  stop?: boolean;
}

/** De onde vem a conversa de uma conexão. */
interface ConversationSource {
  readonly intervalMs: number;
  /** Conversa recente, para o `init`. */
  load(): TerminalInit;
  /** Versão assíncrona de `load()` para não bloquear o event loop ao abrir transcripts grandes. */
  loadAsync?(): Promise<TerminalInit>;
  poll(): PollResult;
}

/** Passa as linhas pelo parser; uma linha que o faça falhar é pulada sem perder o resto do lote. */
function parseInto(parser: TerminalParser, lines: readonly string[], out: TerminalEntry[]): void {
  for (const line of lines) {
    let entries: TerminalEntry[];
    try {
      entries = parser.push(line);
    } catch (err) {
      log.warnOnce(`terminal-parse:${errMsg(err)}`, tr('Terminal: linha do transcript ignorada ({0}).', [errMsg(err)]));
      continue;
    }
    for (const e of entries) out.push(e);
  }
}

/**
 * Agente real (ou sessão do histórico): lê o transcript JSONL com um FileTail próprio. `transcriptPathOf`
 * informa a troca de transcript do principal (/clear); numa sessão do histórico ele nunca muda.
 */
class TranscriptSource implements ConversationSource {
  private tail: FileTail;
  /** Criado em load(), que sempre roda antes do primeiro poll(). */
  private parser!: TerminalParser;
  /** Arquivo companheiro do parser (TerminalParser.companion), lido do início a cada load(). */
  private side?: FileTail;
  private session?: TerminalInit['session'];


  constructor(
    private readonly agentId: string,
    path: string,
    private readonly o: Required<Pick<TerminalOptions, 'transcriptPathOf' | 'createParser' | 'initTailBytes' | 'initEntries'>>,
    readonly intervalMs: number,
    private readonly sessionOf?: () => TerminalInit['session'],
  ) {
    this.tail = new FileTail(path);
    this.session = this.sessionOf?.();
  }

  load(): TerminalInit {
    this.parser = this.o.createParser();
    const offset = this.tail.seekTail(this.o.initTailBytes);
    const keep = this.o.initEntries;
    let entries: TerminalEntry[] = [];
    let dropped = false;
    for (let i = 0; i < MAX_INIT_READS; i++) {
      const r = this.tail.read();
      parseInto(this.parser, r.lines, entries);
      // Descarta o excesso pelo caminho (transcript com muitas entradas pequenas).
      if (entries.length > keep * 2) {
        entries = entries.slice(-keep);
        dropped = true;
      }
      if (!r.more) break;
    }
    this.side = this.parser.companion && new FileTail(this.parser.companion.path(this.tail.path));
    this.readSide(entries);
    if (entries.length > keep) {
      entries = entries.slice(-keep);
      dropped = true;
    }
    return { agentId: this.agentId, entries, truncated: offset > 0 || dropped, ...(this.session && { session: this.session }) };
  }

  async loadAsync(): Promise<TerminalInit> {
    this.parser = this.o.createParser();
    const offset = await this.tail.seekTailAsync(this.o.initTailBytes);
    const keep = this.o.initEntries;
    let entries: TerminalEntry[] = [];
    let dropped = false;
    for (let i = 0; i < MAX_INIT_READS; i++) {
      const r = await this.tail.readAsync();
      parseInto(this.parser, r.lines, entries);
      if (entries.length > keep * 2) {
        entries = entries.slice(-keep);
        dropped = true;
      }
      if (!r.more) break;
      await yieldImmediate();
    }
    this.side = this.parser.companion && new FileTail(this.parser.companion.path(this.tail.path));
    this.readSide(entries);
    if (entries.length > keep) {
      entries = entries.slice(-keep);
      dropped = true;
    }
    return { agentId: this.agentId, entries, truncated: offset > 0 || dropped, ...(this.session && { session: this.session }) };
  }

  poll(): PollResult {
    // /clear ou /resume no mesmo processo: o principal continua o mesmo, o transcript é outro.
    const path = this.o.transcriptPathOf(this.agentId);
    if (path && path !== this.tail.path) {
      this.tail = new FileTail(path);
      this.session = this.sessionOf?.();
      return { init: this.load() };
    }
    const fresh: TerminalEntry[] = [];
    this.readSide(fresh);
    for (let i = 0; i < READS_PER_POLL; i++) {
      // Arquivo sumido: `missing`, sem linhas; continua tentando nos próximos ciclos.
      const r = this.tail.read();
      if (r.reset) return { init: this.load() };
      parseInto(this.parser, r.lines, fresh);
      if (!r.more) break;
    }
    return { append: fresh };
  }

  private readSide(out: TerminalEntry[]): void {
    const companion = this.parser.companion;
    if (!companion || !this.side) return;
    // O caminho é derivado do transcript, não validado como ele: só arquivo regular, sem seguir link.
    if (!lstatSync(this.side.path, { throwIfNoEntry: false })?.isFile()) return;
    for (let i = 0; i < READS_PER_POLL; i++) {
      const r = this.side.read();
      parseInto(companion, r.lines, out);
      if (!r.more) break;
    }
  }
}

/** Agente do demo: conversa fictícia montada do título e das atividades simuladas. */
class DemoSource implements ConversationSource {
  /** Ids da última lista gerada (o que o cliente já tem). */
  private sent = new Set<string>();

  constructor(
    private readonly agentId: string,
    private readonly o: { office: Office; demoEntries: NonNullable<TerminalOptions['demoEntries']>; initEntries: number },
    readonly intervalMs: number,
  ) {}

  private list(): TerminalEntry[] | undefined {
    const d = this.o.office.detail(this.agentId);
    return d ? this.o.demoEntries(d.agent, d.history) : undefined;
  }

  load(): TerminalInit {
    const all = this.list() ?? [];
    this.sent = new Set(all.map((e) => e.id));
    const entries = all.slice(-this.o.initEntries);
    return { agentId: this.agentId, entries, truncated: entries.length < all.length };
  }

  poll(): PollResult {
    const all = this.list();
    if (!all) return { stop: true };
    const fresh = all.filter((e) => !this.sent.has(e.id));
    this.sent = new Set(all.map((e) => e.id));
    return { append: fresh };
  }
}

interface Stream {
  res: ServerResponse;
  write: (chunk: string) => boolean;
  timer: ReturnType<typeof setInterval> | null;
  drainingSince?: number;
  pendingLive?: Map<string, string>;
  live?: NonNullable<TerminalInit['session']> & { agentId: string; sent: Map<string, string> };
}

/** Ferramentas cujo texto ao vivo chega à página. */
type LiveProvider = 'omp' | 'commandcode';

export class TerminalStreams {
  private streams = new Set<Stream>();
  /** Leituras `loadAsync()` em andamento, contabilizadas no limite `maxStreams`. */
  private loading = 0;
  private pinger: ReturnType<typeof setInterval> | null = null;
  private readonly createParser: () => TerminalParser;
  private readonly demoEntries: NonNullable<TerminalOptions['demoEntries']>;
  private readonly maxStreams: number;
  private readonly initTailBytes: number;
  private readonly initEntries: number;
  private readonly pollMs: number;
  private readonly demoPollMs: number;
  private readonly sessionPollMs: number;
  private readonly pingMs: number;

  constructor(private readonly opts: TerminalOptions) {
    this.createParser = opts.createParser ?? createTerminalParser;
    this.demoEntries = opts.demoEntries ?? demoTerminalEntries;
    this.maxStreams = opts.maxStreams ?? MAX_STREAMS;
    this.initTailBytes = opts.initTailBytes ?? INIT_TAIL_BYTES;
    this.initEntries = opts.initEntries ?? INIT_ENTRIES;
    this.pollMs = opts.pollMs ?? POLL_MS;
    this.demoPollMs = opts.demoPollMs ?? DEMO_POLL_MS;
    this.sessionPollMs = opts.sessionPollMs ?? SESSION_POLL_MS;
    this.pingMs = opts.pingMs ?? PING_MS;
  }

  get size(): number {
    return this.streams.size;
  }

  stop(): void {
    for (const s of [...this.streams]) {
      this.drop(s);
      s.res.end();
    }
  }

  /**
   * Abre o terminal de um agente: `init` com a conversa recente, depois `append` com as novidades.
   * Antes do stream, erros respondem JSON `{error}`: 404 (agente ou transcript desconhecido),
   * 429 (terminais abertos demais) ou 500 (transcript ilegível).
   */
  attach(req: IncomingMessage, res: ServerResponse, agentId: string): void {
    const source = this.sourceFor(agentId);
    if (typeof source === 'string') return sendJson(res, 404, { error: source });
    this.serve(req, res, agentId, source, new URL(req.url ?? '/', 'http://x').searchParams.get('live') === '1');
  }

  private *liveReaders(sessionId: string, provider: LiveProvider) {
    const agentId = `${provider}:${sessionId}`;
    const agent = this.opts.office.get(agentId);
    if (agent?.kind !== 'main' || agent.provider !== provider || agent.sessionId !== sessionId) return;
    for (const stream of this.streams) {
      const live = stream.live;
      if (live?.agentId === agentId && live.sessionId === sessionId && live.account === agent.account
        && !stream.res.destroyed && !stream.res.writableEnded) yield { stream, sent: live.sent };
    }
  }

  hasLiveReader(sessionId: string, provider: LiveProvider = 'omp'): boolean {
    return this.liveReaders(sessionId.toLowerCase(), provider).next().done === false;
  }

  clearLiveText(sessionId: string, provider: LiveProvider = 'omp'): void {
    for (const { stream, sent } of this.liveReaders(sessionId.toLowerCase(), provider)) {
      sent.clear();
      stream.pendingLive?.clear();
    }
  }

  publishLiveText(event: TerminalLiveText, provider: LiveProvider = 'omp'): boolean {
    const sessionId = event.sessionId.toLowerCase();
    let text: string | undefined;
    let chunk: string | undefined;
    for (const { stream, sent } of this.liveReaders(sessionId, provider)) {
      text ??= marked(prepare(event.text, TEXT_MAX, Infinity, true, true));
      if (!text.trim()) return false;
      if (text === sent.get(event.streamId)) continue;
      sent.set(event.streamId, text);
      chunk ??= frame('live_text', { sessionId, streamId: event.streamId, text });
      this.write(stream, chunk, event.streamId);
    }
    return chunk !== undefined;
  }

  /**
   * Abre a conversa de uma sessão do histórico pelo transcript `path` (a rota já validou conta, id e caminho).
   * `streamId` vai no `init` (ex.: "session:<conta>:<sessionId>"); `createParser` é o da ferramenta da sessão
   * (HistorySession.createParser; padrão: o do Claude Code). Mesmos erros de attach (429/500).
   */
  attachSession(req: IncomingMessage, res: ServerResponse, streamId: string, path: string, createParser?: () => TerminalParser): void {
    const o = { transcriptPathOf: () => undefined, createParser: createParser ?? this.createParser, initTailBytes: this.initTailBytes, initEntries: this.initEntries };
    this.serve(req, res, streamId, new TranscriptSource(streamId, path, o, this.sessionPollMs));
  }

  /** Limite de terminais, `init` e o stream SSE de uma fonte já escolhida. */
  private serve(req: IncomingMessage, res: ServerResponse, id: string, source: ConversationSource, live = false): void {
    if (this.streams.size + this.loading >= this.maxStreams) {
      log.warnOnce('terminal-max-streams', tr('Terminal SSE: limite de {0} streams atingido (429).', [this.maxStreams]));
      return sendJson(res, 429, { error: tr('terminais abertos demais (máximo de {0}); feche algum e tente de novo', [this.maxStreams]) });
    }
    if (source.loadAsync) {
      this.loading++;
      let closed = false;
      const onClose = () => {
        closed = true;
      };
      // Só `res` 'close': em HTTP/1.1 no Node, `req` emite 'close' ao fim do corpo do GET.
      res.once('close', onClose);
      void source.loadAsync().then(
        (init) => {
          this.loading--;
          res.off('close', onClose);
          if (closed || res.destroyed || res.writableEnded) return;
          this.openStream(req, res, id, source, init, live);
        },
        (err) => {
          this.loading--;
          res.off('close', onClose);
          if (closed || res.destroyed || res.writableEnded) return;
          log.warnOnce(`terminal-load:${id}:${errMsg(err)}`, tr('Terminal de {0}: não foi possível ler o transcript ({1}).', [id, errMsg(err)]));
          sendJson(res, 500, { error: tr('não foi possível ler o transcript') });
        },
      );
      return;
    }
    let init: TerminalInit;
    try {
      init = source.load();
    } catch (err) {
      log.warnOnce(`terminal-load:${id}:${errMsg(err)}`, tr('Terminal de {0}: não foi possível ler o transcript ({1}).', [id, errMsg(err)]));
      return sendJson(res, 500, { error: tr('não foi possível ler o transcript') });
    }
    this.openStream(req, res, id, source, init, live);
  }

  private openStream(req: IncomingMessage, res: ServerResponse, id: string, source: ConversationSource, init: TerminalInit, live: boolean): void {
    req.socket?.setTimeout?.(0);
    req.socket?.setNoDelay?.(true);
    req.socket?.setKeepAlive?.(true, 15_000);
    const s: Stream = { res, write: () => false, timer: null };
    s.write = openSse(req, res, () => this.onDrain(s));
    if (live && (init.session?.provider === 'omp' || init.session?.provider === 'commandcode')) s.live = { ...init.session, agentId: id, sent: new Map() };
    if (!s.write('retry: 2000\n\n')) s.drainingSince = Date.now();
    this.streams.add(s);
    this.write(s, frame('init', sinceCached(init, req)));
    s.timer = setInterval(() => this.pump(s, source, id), source.intervalMs);
    s.timer.unref?.();
    const drop = () => this.drop(s);
    req.on('close', drop);
    res.on('close', drop);
    res.on('error', drop);
    if (!this.pinger) {
      this.pinger = setInterval(() => {
        const now = Date.now();
        for (const c of [...this.streams]) {
          if (c.drainingSince !== undefined && now - c.drainingSince >= DRAIN_STALL_MS) {
            log.warnOnce('terminal-drain-stall', tr('Terminal SSE: cliente sem drenagem há mais de {0} s desconectado.', [DRAIN_STALL_MS / 1000]));
            this.drop(c);
            c.res.destroy();
            continue;
          }
          this.write(c, ': ping\n\n');
        }
      }, this.pingMs);
      this.pinger.unref?.();
    }
  }

  /** Fonte da conversa do agente, ou a mensagem do 404. */
  private sourceFor(agentId: string): ConversationSource | string {
    const office = this.opts.office;
    if (office.get(agentId)) {
      const path = this.opts.transcriptPathOf(agentId);
      if (!path) return tr('transcript do agente não encontrado');
      const parserFor = this.opts.parserFor;
      const createParser = parserFor ? () => parserFor(agentId) ?? this.createParser() : this.createParser;
      const o = { transcriptPathOf: this.opts.transcriptPathOf, createParser, initTailBytes: this.initTailBytes, initEntries: this.initEntries };
      const sessionOf = (): TerminalInit['session'] => {
        const agent = office.get(agentId);
        return agent?.kind === 'main' && agent.account && agent.sessionId
          ? { account: agent.account, provider: agent.provider ?? 'claude', sessionId: agent.sessionId }
          : undefined;
      };
      return new TranscriptSource(agentId, path, o, this.pollMs, sessionOf);
    }
    // Os agentes do demo não estão entre os reais do Office, mas office.detail os encontra.
    if (agentId.startsWith(DEMO_PREFIX) && office.detail(agentId)) {
      return new DemoSource(agentId, { office, demoEntries: this.demoEntries, initEntries: this.initEntries }, this.demoPollMs);
    }
    return tr('agente não encontrado');
  }

  private pump(s: Stream, source: ConversationSource, agentId: string): void {
    let r: PollResult;
    try {
      r = source.poll();
    } catch (err) {
      // Ex.: transcript sem permissão de leitura. Tenta de novo no próximo ciclo.
      log.warnOnce(`terminal:${agentId}:${errMsg(err)}`, tr('Terminal de {0}: {1}', [agentId, errMsg(err)]));
      return;
    }
    if (r.init) this.write(s, frame('init', r.init));
    if (r.append?.length) this.write(s, frame('append', r.append));
    // O agente sumiu (demo desligado ou sessão simulada encerrada): o stream fica aberto só com pings.
    if (r.stop && s.timer) {
      clearInterval(s.timer);
      s.timer = null;
    }
  }

  private onDrain(s: Stream): void {
    s.drainingSince = undefined;
    if (!s.pendingLive?.size || s.res.destroyed || s.res.writableEnded) {
      s.pendingLive?.clear();
      return;
    }
    for (const [streamId, chunk] of [...s.pendingLive]) {
      s.pendingLive.delete(streamId);
      if (!this.write(s, chunk, streamId)) break;
    }
  }

  private write(s: Stream, chunk: string, liveStreamId?: string): boolean {
    const res = s.res;
    if (res.destroyed || res.writableEnded) {
      this.drop(s);
      return false;
    }
    if (res.writableLength > MAX_BUFFERED) {
      log.warnOnce('terminal-max-buffered', tr('Terminal SSE: cliente lento desconectado por excesso de buffer.'));
      this.drop(s);
      res.destroy();
      return false;
    }
    if (s.drainingSince !== undefined && liveStreamId !== undefined) {
      s.pendingLive ??= new Map();
      s.pendingLive.set(liveStreamId, chunk);
      return false;
    }
    if (!s.write(chunk)) {
      s.drainingSince ??= Date.now();
      return false;
    }
    return true;
  }

  private drop(s: Stream): void {
    if (!this.streams.delete(s)) return;
    s.drainingSince = undefined;
    s.pendingLive?.clear();
    if (s.timer) clearInterval(s.timer);
    s.timer = null;
    if (!this.streams.size && this.pinger) {
      clearInterval(this.pinger);
      this.pinger = null;
    }
  }
}

/**
 * Init incremental: o cliente que guardou a conversa manda a última entrada (`after` + `at`); achada na janela lida,
 * só o que veio depois dela vai. O `at` confere que é a mesma entrada (ids sem uuid no transcript são sequenciais).
 */
export function sinceCached(init: TerminalInit, req: IncomingMessage): TerminalInit {
  const query = new URL(req.url ?? '/', 'http://x').searchParams;
  const after = query.get('after');
  const at = Number(query.get('at'));
  if (!after || !Number.isFinite(at)) return init;
  const i = init.entries.findIndex((e) => e.id === after && e.at === at);
  // Âncora repetida na janela (ids sequenciais relidos de outro ponto) não é confiável: manda tudo.
  if (i >= 0 && init.entries.findIndex((e, j) => j > i && e.id === after && e.at === at) >= 0) return init;
  return i < 0 ? init : { ...init, entries: init.entries.slice(i + 1), after };
}
