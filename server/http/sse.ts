// Transmissão em tempo real (Server-Sent Events) em GET /api/stream.
// Eventos nomeados: snapshot | feed | notice (o `data` é o JSON do protocolo em shared/types.ts).
// Snapshots saem com throttle (~200 ms); feed e avisos vão em lote logo depois do snapshot.
import type { IncomingMessage, ServerResponse } from 'node:http';
import { createHash } from 'node:crypto';
import { constants, createGzip } from 'node:zlib';
import type { OfficeSnapshot } from '../../shared/types';
import type { CommitResult, Office } from '../model/office';
import { isLoopbackHost } from './guard';
import { errMsg, log } from '../log';
import { tr } from '../../shared/i18n';

/** Cliente lento demais (buffer acumulado acima disto) é desconectado; o EventSource reconecta. */
const MAX_BUFFERED = 8 * 1024 * 1024;

type Catalog = { version: string; models: string[] } &
  Pick<OfficeSnapshot['agents'][number], 'modelPrices' | 'nonZdrModels' | 'modelIntelligence'>;

const catalogs = new WeakMap<string[], Catalog>();
const versionOf = (value: unknown): string => createHash('sha256').update(JSON.stringify(value)).digest('hex');

export function agentCatalog(agent: OfficeSnapshot['agents'][number]): Catalog {
  const models = agent.models ?? [];
  const cached = catalogs.get(models);
  const { modelPrices, nonZdrModels, modelIntelligence } = agent;
  if (cached && cached.modelPrices === modelPrices && cached.nonZdrModels === nonZdrModels &&
    cached.modelIntelligence === modelIntelligence) return cached;
  const data = {
    models,
    ...(modelPrices ? { modelPrices } : {}),
    ...(nonZdrModels ? { nonZdrModels } : {}),
    ...(modelIntelligence ? { modelIntelligence } : {}),
  };
  const catalog = { version: versionOf(data), ...data };
  catalogs.set(models, catalog);
  return catalog;
}

let unionCache: { refs: (string[] | undefined)[]; catalog: { version: string; models: string[] } } | undefined;
export function unionCatalog(snapshot: OfficeSnapshot): { version: string; models: string[] } {
  const refs = snapshot.agents.map((agent) => agent.models);
  if (unionCache && refs.length === unionCache.refs.length && refs.every((ref, i) => ref === unionCache!.refs[i])) return unionCache.catalog;
  const models = [...new Set(refs.flatMap((ref) => ref ?? []))].sort();
  const catalog = { version: versionOf({ models }), models };
  unionCache = { refs, catalog };
  return catalog;
}

function projectReader(snapshot: OfficeSnapshot) {
  return {
    ...snapshot,
    agents: snapshot.agents.map((agent) => {
      const { models, modelPrices, nonZdrModels, modelIntelligence, ...rest } = agent;
      return models?.length ? { ...rest, modelCatalog: agentCatalog(agent).version } : rest;
    }),
  };
}

function readerSnapshot(snapshot: OfficeSnapshot): { chunk: string; key: string } {
  const projected = projectReader(snapshot);
  const { rev: _rev, serverTime: _serverTime, ...stable } = projected;
  return { chunk: frame('snapshot', projected), key: JSON.stringify(stable) };
}

function alertSnapshot(snapshot: OfficeSnapshot): string {
  const rooms = new Map(snapshot.rooms.map((room) => [room.id, room.path ?? room.name]));
  return frame('snapshot', {
    agents: snapshot.agents.filter((agent) => agent.kind === 'main' && agent.parentId == null).map((agent) => ({
      kind: agent.kind,
      provider: agent.provider,
      account: agent.account,
      sessionId: agent.sessionId,
      id: agent.id,
      title: agent.title,
      name: agent.name,
      status: agent.status,
      project: rooms.get(agent.roomId),
      permission: agent.permission && {
        id: agent.permission.id,
        ...(agent.permission.questions?.length ? { questions: [{}] } : {}),
      },
    })),
  });
}

export class Hub {
  private clients = new Set<ServerResponse>();
  /** Escrita de cada cliente (direta ou pelo gzip, ver openSse). */
  private writers = new WeakMap<ServerResponse, (chunk: string) => void>();
  /** Clientes que abriram a página por um Host local (os únicos que podem responder pedidos de permissão). */
  private local = new WeakSet<ServerResponse>();
  private alerts = new Set<ServerResponse>();
  private readers = new Set<ServerResponse>();
  private desktops = new Set<ServerResponse>();
  private lastAlertSnapshot: string | null = null;
  private lastReaderSnapshot = '';
  private lastSnapshot: OfficeSnapshot | null = null;
  private pendingChanged = false;
  private pendingFeed: CommitResult['feed'] = [];
  private pendingNotices: CommitResult['notices'] = [];
  private timer: ReturnType<typeof setTimeout> | null = null;
  private pinger: ReturnType<typeof setInterval> | null = null;
  private lastFlush = 0;
  private unsubscribe: (() => void) | null = null;
  private snapshotCbs = new Set<(snap: OfficeSnapshot) => void>();
  private readonly throttleMs: number;
  private readonly pingMs: number;
  private readonly retryMs: number;
  /** Quem pode responder pelo escritório; padrão: Host local. A porta remota (http/remote.ts) troca a regra. */
  private readonly canAnswer: (req: IncomingMessage) => boolean;
  /** Sessões fixadas e favoritas do Zaplaud (marks/store.ts): evento `marks`, ao conectar e a cada mudança. */
  private readonly marks: (() => unknown) | undefined;
  /** Revisão das anotações (evento `notes`, só o número: o texto sai por GET /api/notes, que exige login). Começa no
   *  relógio para que um reinício do servidor não repita a revisão que o cliente já viu. */
  private notesRevision = Date.now();

  constructor(
    private readonly office: Office,
    opts: { throttleMs?: number; pingMs?: number; retryMs?: number; canAnswer?: (req: IncomingMessage) => boolean; marks?: () => unknown } = {},
  ) {
    this.throttleMs = opts.throttleMs ?? 200;
    this.pingMs = opts.pingMs ?? 15_000;
    this.retryMs = opts.retryMs ?? 2_000;
    this.canAnswer = opts.canAnswer ?? ((req) => isLoopbackHost(req.headers.host));
    this.marks = opts.marks;
  }

  start(): void {
    this.unsubscribe = this.office.onChange(() => this.schedule());
    let pingAlerts = false;
    this.pinger = setInterval(() => {
      try {
        if (pingAlerts) this.writeAll(': ping\n\n');
        else if (this.clients.size > this.alerts.size) this.writeAll(': ping\n\n', 'non-alerts');
        pingAlerts = !pingAlerts;
      } catch (err) {
        log.warnOnce('sse-ping', tr('Falha ao enviar o ping do stream: {0}', [errMsg(err)]));
      }
    }, this.pingMs);
    this.pinger.unref?.();
  }

  stop(): void {
    this.unsubscribe?.();
    this.unsubscribe = null;
    if (this.timer) clearTimeout(this.timer);
    if (this.pinger) clearInterval(this.pinger);
    this.timer = null;
    this.pinger = null;
    for (const c of this.clients) c.end();
    this.clients.clear();
    this.alerts.clear();
    this.readers.clear();
    this.desktops.clear();
  }

  get size(): number {
    return this.clients.size;
  }

  /** Avisado a cada snapshot novo transmitido (ex.: o gravador da linha do tempo). */
  onSnapshot(cb: (snap: OfficeSnapshot) => void): () => void {
    this.snapshotCbs.add(cb);
    return () => void this.snapshotCbs.delete(cb);
  }

  /** Páginas conectadas por um Host local (localhost/127.x): quem pode responder pelo escritório. */
  get localSize(): number {
    let n = 0;
    for (const c of this.clients) if (this.local.has(c) && !c.destroyed && !c.writableEnded) n++;
    return n;
  }

  /** Conecta um cliente, com estado inicial e eventos compatíveis com a visão pedida. */
  attach(req: IncomingMessage, res: ServerResponse, view: 'alerts' | 'reader' | 'desktop' | 'full' = 'full'): void {
    req.socket?.setTimeout?.(0);
    req.socket?.setNoDelay?.(true);
    req.socket?.setKeepAlive?.(true, 15_000);
    const write = openSse(req, res);
    const snapshot = this.current();
    write('retry: 2000\n\n');
    if (view === 'alerts') {
      this.alerts.add(res);
      this.lastAlertSnapshot = alertSnapshot(snapshot);
      write(this.lastAlertSnapshot);
    } else {
      if (view === 'reader' || view === 'desktop') this.readers.add(res);
      if (view === 'desktop') this.desktops.add(res);
      if (view === 'reader' || view === 'desktop') {
        const reader = readerSnapshot(snapshot);
        this.lastReaderSnapshot = reader.key;
        write(reader.chunk);
      } else {
        write(frame('snapshot', snapshot));
      }
      if (view === 'full') write(frame('feed', this.office.recentFeed(50)));
      if (this.marks) write(frame('marks', this.marks()));
      if (view !== 'full') write(frame('notes', this.notesRevision));
    }
    this.writers.set(res, write);
    this.clients.add(res);
    if (this.canAnswer(req)) this.local.add(res);
    const drop = () => this.drop(res);
    req.on('close', drop);
    res.on('close', drop);
    res.on('error', drop);
  }

  /** Transmite a lista atual de marcas a todos os clientes (depois de uma mudança). */
  sendMarks(): void {
    if (this.marks) {
      const marks = frame('marks', this.marks());
      this.writeAll(marks, 'full');
      this.writeAll(marks, 'reader');
    }
  }

  /** Anotações mudaram: transmite a nova revisão aos clientes Zaplaud (visões reader e desktop). */
  sendNotes(): void {
    this.writeAll(frame('notes', ++this.notesRevision), 'reader');
  }

  /** Fecha a revisão agora e transmite o que houver (respeitando o throttle quando `broadcast = false`). Devolve o snapshot atual. */
  flush(broadcast = true): OfficeSnapshot {
    if (broadcast && this.timer) {
      clearTimeout(this.timer);
      this.timer = null;
    }
    let r: CommitResult;
    try {
      r = this.office.commit();
    } catch (err) {
      // O escritório não consumiu nada (ver Office.commit): tenta de novo logo, mesmo sem outra mudança.
      this.schedule(this.retryMs);
      throw err;
    }
    this.lastSnapshot = r.snapshot;
    const due = broadcast || !this.lastFlush || Date.now() - this.lastFlush >= this.throttleMs;
    if (due) {
      if (this.timer) {
        clearTimeout(this.timer);
        this.timer = null;
      }
      this.lastFlush = Date.now();
      const changed = r.changed || this.pendingChanged;
      const feed = this.pendingFeed.length ? [...this.pendingFeed, ...r.feed] : r.feed;
      const notices = this.pendingNotices.length ? [...this.pendingNotices, ...r.notices] : r.notices;
      this.pendingChanged = false;
      this.pendingFeed = [];
      this.pendingNotices = [];
      if (changed) {
        if (this.clients.size > this.alerts.size + this.readers.size) this.writeAll(frame('snapshot', r.snapshot), 'full');
        if (this.readers.size) {
          const reader = readerSnapshot(r.snapshot);
          if (reader.key !== this.lastReaderSnapshot) {
            this.lastReaderSnapshot = reader.key;
            this.writeAll(reader.chunk, 'reader');
          }
        }
        if (this.alerts.size) {
          const alerts = alertSnapshot(r.snapshot);
          if (alerts !== this.lastAlertSnapshot) {
            this.lastAlertSnapshot = alerts;
            this.writeAll(alerts, 'alerts');
          }
        }
        for (const cb of this.snapshotCbs) {
          try {
            cb(r.snapshot);
          } catch {
            // quem escuta não atrapalha a transmissão
          }
        }
      }
      if (feed.length) this.writeAll(frame('feed', feed), 'full');
      for (const n of notices) {
        const notice = frame('notice', n);
        this.writeAll(notice, 'full');
        this.writeAll(notice, 'desktop');
        if (n.kind === 'wait' || n.kind === 'done') this.writeAll(notice, 'alerts');
      }
    } else {
      if (r.changed) this.pendingChanged = true;
      if (r.feed.length) this.pendingFeed.push(...r.feed);
      if (r.notices.length) this.pendingNotices.push(...r.notices);
      if (this.pendingChanged || this.pendingFeed.length || this.pendingNotices.length) this.schedule();
    }
    return r.snapshot;
  }

  /** Snapshot atual atualizado do escritório, respeitando o throttle antes de transmitir aos streams SSE. */
  current(): OfficeSnapshot {
    return { ...this.flush(false), serverTime: Date.now() };
  }

  private schedule(wait?: number): void {
    if (this.timer) return;
    wait ??= Math.max(0, this.lastFlush + this.throttleMs - Date.now());
    this.timer = setTimeout(() => {
      this.timer = null;
      try {
        this.flush();
        log.clearOnce('sse-flush');
      } catch (err) {
        // Um erro ao montar o snapshot não pode derrubar o processo: segue com o último snapshot e flush() já reagendou.
        log.warnOnce('sse-flush', tr('Falha ao montar o snapshot do escritório: {0}. Sigo com o anterior e tento de novo.', [errMsg(err)]));
      }
    }, wait);
    this.timer.unref?.();
  }

  private drop(res: ServerResponse): void {
    this.clients.delete(res);
    this.alerts.delete(res);
    this.readers.delete(res);
    this.desktops.delete(res);
  }

  private writeAll(chunk: string, view?: 'alerts' | 'reader' | 'desktop' | 'full' | 'non-alerts'): void {
    for (const c of this.clients) {
      if (c.destroyed || c.writableEnded) {
        this.drop(c);
        continue;
      }
      if (c.writableLength > MAX_BUFFERED) {
        log.warnOnce('sse-max-buffered', tr('SSE: cliente lento desconectado por excesso de buffer.'));
        this.drop(c);
        c.destroy();
        continue;
      }
      const clientView = this.alerts.has(c) ? 'alerts' : this.readers.has(c) ? 'reader' : 'full';
      if (view === 'desktop' ? !this.desktops.has(c) : view === 'non-alerts' ? clientView === 'alerts' : view && clientView !== view) continue;
      (this.writers.get(c) ?? ((x: string) => c.write(x)))(chunk);
    }
  }
}

export function frame(event: string, data: unknown): string {
  return `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
}

function coalescingWriter(
  sink: {
    write(chunk: string): boolean;
    once(event: 'drain', listener: () => void): unknown;
  },
  opts: {
    alive: () => boolean;
    overflow?: () => boolean;
    onDrain?: () => void;
  },
): (chunk: string) => boolean {
  let draining = false;
  let pendingSnapshot: string | null = null;
  const onDrain = () => {
    draining = false;
    if (!opts.alive() || opts.overflow?.()) {
      pendingSnapshot = null;
      return;
    }
    if (pendingSnapshot !== null) {
      const chunk = pendingSnapshot;
      pendingSnapshot = null;
      if (!sink.write(chunk)) {
        draining = true;
        sink.once('drain', onDrain);
        return;
      }
    }
    opts.onDrain?.();
  };
  return (chunk) => {
    if (!opts.alive() || opts.overflow?.()) return false;
    if (draining) {
      if (chunk.startsWith('event: snapshot\n')) {
        pendingSnapshot = chunk;
        return false;
      }
      if (chunk === ': ping\n\n') return false;
    }
    const ok = sink.write(chunk);
    if (!ok && !draining) {
      draining = true;
      sink.once('drain', onDrain);
    }
    return ok;
  };
}

/**
 * Cabeçalhos do stream SSE e a função que escreve nele. Com `Accept-Encoding: gzip` (navegador e OkHttp mandam), o
 * corpo vai comprimido com flush a cada frame: o JSON dos snapshots e da conversa encolhe ~6x, sem atrasar a entrega.
 */
export function openSse(req: IncomingMessage, res: ServerResponse, onDrain?: () => void): (chunk: string) => boolean {
  const gzip = /\bgzip\b/i.test(String(req.headers['accept-encoding'] ?? ''));
  res.setHeader('Content-Type', 'text/event-stream; charset=utf-8');
  res.writeHead(200, {
    'Cache-Control': 'no-cache, no-transform',
    Connection: 'keep-alive',
    'X-Accel-Buffering': 'no',
    ...(gzip ? { 'Content-Encoding': 'gzip', Vary: 'Accept-Encoding' } : {}),
  });
  if (!gzip) {
    return coalescingWriter(res, {
      alive: () => !res.destroyed && !res.writableEnded,
      onDrain,
    });
  }
  const z = createGzip({ flush: constants.Z_SYNC_FLUSH });
  z.pipe(res);
  z.on('error', (err) => {
    log.warnOnce('sse-gzip-err', tr('SSE gzip: erro ao comprimir stream ({0}).', [errMsg(err)]));
    res.destroy();
  });
  res.on('close', () => z.destroy());
  return coalescingWriter(z, {
    alive: () => !z.destroyed && !res.destroyed && !res.writableEnded,
    // Cliente lento com gzip: os bytes se acumulam no compressor, não em `res`; mesmo limite do stream sem gzip.
    overflow: () => {
      if (z.writableLength <= MAX_BUFFERED) return false;
      log.warnOnce('sse-gzip-drop', tr('SSE gzip: cliente lento desconectado por excesso de buffer.'));
      res.destroy();
      return true;
    },
    onDrain,
  });
}
