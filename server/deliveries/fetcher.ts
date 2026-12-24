// Lê os arquivos das entregas para o escritório. No modo Node o próprio servidor lê; no Docker, o que está numa pasta
// montada (as pastas das contas, ex.: capturas em projects/) é lido aqui, e o resto o auxiliar do host busca:
// POST /api/host/files/poll entrega os caminhos pedidos e /api/host/files/ack devolve o conteúdo (base64). Toda leitura
// passa por checkFile (deliveries/files.ts), aqui e no auxiliar. Os arquivos lidos ficam num cache pequeno em memória.
import { randomUUID } from 'node:crypto';
import { readFileSync, statSync } from 'node:fs';
import { isAbsolute } from 'node:path';
import type { ServerResponse } from 'node:http';
import type { AttachmentDescriptor } from '../../shared/types';
import { tr } from '../../shared/i18n';
import { HostWait, pollWithWait } from '../host-wait';
import { checkFile, DELIVERY_FILE_MAX_BYTES } from './files';
import { ATTACHMENT_MAX_BYTES, AttachmentTransfers, attachmentsRoot, writeAttachments, type Attachment } from '../spawn/attachments';

export const HOST_PRESENCE_MS = 10_000;
export const WAIT_MS = 20_000;
const CACHE_MAX_BYTES = 80 * 1024 * 1024;
const MAX_PENDING = 16;
/** Arquivo buscado pelo auxiliar do host não tem como conferir a versão aqui: o cache dele vale pouco. */
export const HOST_CACHE_TTL_MS = 30_000;

/** Versão do arquivo quando entrou no cache (leitura local) ou até quando vale (leitura pelo auxiliar). */
type Version = { mtimeMs: number; size: number } | { until: number };
type Cached = { data: Buffer; version: Version };

export type FetchResult = { data: Buffer } | { error: string; status: number };

export type AttachmentWriteResult = { paths: string[] } | { error: string; status: number };
export type FileOperation =
  | { id: string; path: string; op?: 'read' }
  | { id: string; op: 'writeAttachments'; path?: never; files: AttachmentDescriptor[] };

type Pending = {
  id: string;
  sent: boolean;
  timer: NodeJS.Timeout;
} & (
  | { op: 'read'; path: string; done: (r: FetchResult) => void }
  | { op: 'writeAttachments'; files: readonly Attachment[]; transfers: AttachmentTransfers; done: (r: AttachmentWriteResult) => void }
);

export interface FileFetcherOptions {
  /** Modo Node: lê direto do disco. */
  direct?: boolean;
  /** Docker: o caminho do host dentro do container, quando a pasta está montada (undefined = não está). */
  mapHostPath?: (path: string) => string | undefined;
  read?: (path: string) => Buffer;
  stat?: (path: string) => { mtimeMs: number; size: number };
  check?: typeof checkFile;
  now?: () => number;
}

export class FileFetcher {
  private readonly cache = new Map<string, Cached>();
  private cacheBytes = 0;
  private readonly pending = new Map<string, Pending>();
  private readonly host: HostWait;
  private readonly now: () => number;

  constructor(private readonly opts: FileFetcherOptions = {}) {
    this.now = opts.now ?? Date.now;
    this.host = new HostWait(HOST_PRESENCE_MS, this.now);
  }

  hostAvailable(): boolean {
    return this.host.present();
  }

  async get(path: string): Promise<FetchResult> {
    const local = this.opts.direct ? path : this.opts.mapHostPath?.(path);
    // O cache usa o caminho que de fato foi lido (o montado, no Docker) ou, se veio do auxiliar, o do host.
    for (const key of new Set([local ?? path, path])) {
      const hit = this.cache.get(key);
      if (!hit) continue;
      if (this.fresh(hit, local)) {
        this.cache.delete(key);
        this.cache.set(key, hit);
        return { data: hit.data };
      }
      this.forget(key);
    }
    if (local) {
      const r = this.readLocal(local);
      if ('data' in r || this.opts.direct) return r;
    }
    if (this.opts.direct) return { error: tr('arquivo não encontrado'), status: 404 };
    if (!this.hostAvailable()) return { error: tr('o auxiliar do computador (npm run codex:bridge) não está rodando'), status: 503 };
    if (this.pending.size >= MAX_PENDING) return { error: tr('arquivos demais sendo buscados: tente de novo'), status: 429 };
    const { promise, resolve: done } = Promise.withResolvers<FetchResult>();
    const id = randomUUID();
    this.pending.set(id, { id, op: 'read', path, sent: false, timer: this.timeout(id), done });
    this.host.wake();
    const r = await promise;
    if ('data' in r) this.remember(path, r.data, { until: this.now() + HOST_CACHE_TTL_MS });
    return r;
  }

  async writeAttachments(files: readonly Attachment[]): Promise<AttachmentWriteResult> {
    if (files.length > 5 || files.some((f) => !f.size || f.size > ATTACHMENT_MAX_BYTES)) {
      return { error: tr('anexos inválidos'), status: 400 };
    }
    if (!files.length) return { paths: [] };
    if (this.opts.direct) {
      try {
        return { paths: await writeAttachments(attachmentsRoot(), randomUUID(), files) };
      } catch {
        return { error: tr('não foi possível gravar os anexos'), status: 500 };
      }
    }
    if (!this.hostAvailable()) return { error: tr('o auxiliar do computador (npm run codex:bridge) não está rodando'), status: 503 };
    if (this.pending.size >= MAX_PENDING) {
      return { error: tr('anexos demais esperando: envie o pedido ou tente de novo daqui a pouco'), status: 429 };
    }
    const { promise, resolve: done } = Promise.withResolvers<AttachmentWriteResult>();
    const id = randomUUID();
    this.pending.set(id, { id, op: 'writeAttachments', files, transfers: new AttachmentTransfers(), sent: false, timer: this.timeout(id), done });
    this.host.wake();
    return promise;
  }

  private timeout(id: string): NodeJS.Timeout {
    const timer = setTimeout(() => {
      const p = this.pending.get(id);
      if (!p) return;
      this.pending.delete(id);
      if (p.op === 'writeAttachments') void p.transfers.close().then(() => p.done({ error: tr('o computador não respondeu a tempo'), status: 504 }));
      else p.done({ error: tr('o computador não respondeu a tempo'), status: 504 });
    }, WAIT_MS);
    timer.unref?.();
    return timer;
  }

  /** Rodada do auxiliar: marca presença e entrega os caminhos pedidos. */
  poll(): FileOperation[] {
    this.host.seen();
    const out: FileOperation[] = [];
    for (const p of this.pending.values()) {
      if (p.sent) continue;
      p.sent = true;
      out.push(p.op === 'read' ? { id: p.id, path: p.path } : {
        id: p.id,
        op: 'writeAttachments',
        files: p.files.map(({ id, name, type, size }) => ({ id, name, type, size })),
      });
    }
    return out;
  }

  attachment(jobId: string, fileId: string, res: ServerResponse): Promise<void> | undefined {
    const job = this.pending.get(jobId);
    if (!job || job.op !== 'writeAttachments' || !job.sent) return undefined;
    const file = job.files.find(file => file.id === fileId);
    return file ? job.transfers.serve(file, res) : undefined;
  }

  /** Rodada com espera (?wait=1): sem nada pedido, fica parada até chegar um pedido ou passar `ms`. */
  pollWait(ms: number, signal?: AbortSignal): Promise<FileOperation[]> {
    return pollWithWait(this.host, () => this.poll(), ms, signal);
  }

  ack(raw: unknown): void {
    this.host.seen();
    const list = raw && typeof raw === 'object' && Array.isArray((raw as { results?: unknown }).results) ? (raw as { results: unknown[] }).results : [];
    for (const r of list) {
      const x = r && typeof r === 'object' ? (r as Record<string, unknown>) : {};
      const p = typeof x.id === 'string' ? this.pending.get(x.id) : undefined;
      if (!p || !p.sent) continue;
      if (p.op === 'writeAttachments') {
        if (x.ok === true) {
          if (!Array.isArray(x.paths) || x.paths.length !== p.files.length ||
            x.paths.some((path) => typeof path !== 'string' || !isAbsolute(path) || /[\r\n\0]/.test(path)) ||
            new Set(x.paths).size !== x.paths.length) continue;
          this.pending.delete(p.id);
          clearTimeout(p.timer);
          // O auxiliar já tem os arquivos: abortar o fim do envio derrubaria a conexão que ele reutiliza.
          p.done({ paths: x.paths as string[] });
        } else if (x.ok === false && typeof x.error === 'string' && x.error) {
          this.pending.delete(p.id);
          clearTimeout(p.timer);
          void p.transfers.close().then(() => p.done({ error: (x.error as string).slice(0, 200), status: 500 }));
        }
        continue;
      }
      this.pending.delete(p.id);
      clearTimeout(p.timer);
      if (x.ok === true && typeof x.data === 'string' && /^[A-Za-z0-9+/]*={0,2}$/.test(x.data)) {
        const data = Buffer.from(x.data, 'base64');
        if (data.length <= DELIVERY_FILE_MAX_BYTES) {
          p.done({ data });
          continue;
        }
      }
      p.done({ error: typeof x.error === 'string' && x.error ? x.error.slice(0, 200) : tr('o computador não leu o arquivo'), status: 404 });
    }
  }

  private readLocal(path: string): FetchResult {
    const c = (this.opts.check ?? checkFile)(path);
    if ('error' in c) return { error: c.error, status: c.error === tr('arquivo não encontrado') ? 404 : 403 };
    try {
      const st = this.statOrUndefined(c.path);
      const data = (this.opts.read ?? readFileSync)(c.path);
      // Sem a versão do arquivo não dá para reaproveitar a leitura depois: não entra no cache.
      if (st) this.remember(path, data, { mtimeMs: st.mtimeMs, size: st.size });
      return { data };
    } catch {
      return { error: tr('arquivo ilegível'), status: 404 };
    }
  }

  private statOrUndefined(path: string): { mtimeMs: number; size: number } | undefined {
    try {
      return (this.opts.stat ?? statSync)(path);
    } catch {
      return undefined;
    }
  }

  /** Local: o arquivo segue com o mesmo mtime e tamanho. Via auxiliar do host: dentro do prazo. */
  private fresh(hit: Cached, local: string | undefined): boolean {
    const v = hit.version;
    if ('until' in v) return this.now() < v.until;
    if (!local) return false;
    // Pela mesma checagem da leitura: link trocado para outro alvo ou arquivo que virou protegido também invalida.
    const c = (this.opts.check ?? checkFile)(local);
    if ('error' in c) return false;
    try {
      const st = (this.opts.stat ?? statSync)(c.path);
      return st.mtimeMs === v.mtimeMs && st.size === v.size;
    } catch {
      return false;
    }
  }

  private remember(path: string, data: Buffer, version: Version): void {
    if (data.length > CACHE_MAX_BYTES / 4) return;
    // Reinserir uma chave que já estava no cache primeiro remove a entrada antiga:
    // o `set` sozinho trocaria o valor e os bytes dela ficariam contados duas vezes.
    this.forget(path);
    this.cache.set(path, { data, version });
    this.cacheBytes += data.length;
    for (const [k, v] of this.cache) {
      if (this.cacheBytes <= CACHE_MAX_BYTES) break;
      this.cache.delete(k);
      // Cada entrada removida devolve os bytes dela ao total; sem isso o total só
      // cresce e o cache passa a expulsar tudo.
      this.cacheBytes -= v.data.length;
    }
  }

  /** Remove a entrada (se houver) e devolve os bytes dela ao total. */
  private forget(path: string): void {
    const old = this.cache.get(path);
    if (!old) return;
    this.cache.delete(path);
    this.cacheBytes -= old.data.length;
  }
}
