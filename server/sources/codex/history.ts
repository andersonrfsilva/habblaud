// Histórico do terminal do Codex (o HistoryProvider 'codex', ver sources/source.ts): as conversas recentes de cada
// conta do Codex (abertas ou já encerradas), listadas a partir dos rollouts em sessions/AAAA/MM/DD/ e
// archived_sessions/ modificados nos últimos 7 dias. De cada arquivo lê só o começo (session_meta: projeto; e a
// primeira instrução: o título) e o fim (última atividade), com cache enquanto o mtime e o tamanho não mudam.
// Subagentes e threads internos (guardian, revisão...) ficam de fora, como os subagentes do Claude Code.
import { closeSync, openSync, readdirSync, readSync, realpathSync, statSync } from 'node:fs';
import { open, readdir, stat } from 'node:fs/promises';
import { join, relative, sep } from 'node:path';
import { maskedCut } from '../../../shared/activity';
import type { RecentSession } from '../../../shared/types';
import { errMsg, log } from '../../log';
import { HISTORY_CACHE_MAX_AGE_MS, HISTORY_LIMIT, HISTORY_MAX_AGE_MS } from '../history';
import type { HistoryProvider, HistoryResolveResult, HistoryWindow } from '../source';
import { encodeCwd } from '../watcher';
import { compareRollouts, parseRolloutName, readRolloutHead, rolloutDirs } from './files';
import { createCodexState, isThreadId, metaFromLine, parseRolloutLine, type RolloutMeta } from './rollout';
import { createCodexTerminalParser } from './terminal';
import { tr } from '../../../shared/i18n';

/** Começo lido de cada rollout (o session_meta costuma caber; senão lê mais, até META_MAX). */
const HEAD_BYTES = 64 * 1024;
const META_MAX = 1024 * 1024;
/** Trecho depois do session_meta onde a primeira instrução é procurada. */
const PROMPT_BYTES = 128 * 1024;
const TAIL_BYTES = 64 * 1024;
const READ_CONCURRENCY = 8;

export interface CodexHistoryAccount {
  id: string;
  /** Pasta do Codex lida por este processo (no Docker, a montada). */
  dir: string;
}

export interface CodexHistoryOptions {
  accounts: () => readonly CodexHistoryAccount[];
  /** Agente principal da sessão, se ela ainda estiver aberta no escritório. */
  openAgentOf: (account: string, sessionId: string) => string | undefined;
  now?: () => number;
  maxAgeMs?: number;
  limit?: number;
}

/** O que o começo e o fim do rollout dizem sobre a conversa. */
export interface RolloutSummary {
  meta?: RolloutMeta;
  title?: string;
  firstAt?: number;
  lastAt?: number;
}

interface Candidate {
  account: string;
  threadId: string;
  path: string;
  dir: string;
  mtimeMs: number;
  size: number;
}

export class CodexHistory implements HistoryProvider {
  readonly provider = 'codex' as const;
  private cache = new Map<string, { mtimeMs: number; size: number; summary: RolloutSummary }>();
  private readonly now: () => number;
  private readonly maxAgeMs: number;
  private readonly limit: number;

  constructor(private readonly opts: CodexHistoryOptions) {
    this.now = opts.now ?? Date.now;
    this.maxAgeMs = opts.maxAgeMs ?? HISTORY_MAX_AGE_MS;
    this.limit = opts.limit ?? HISTORY_LIMIT;
  }

  hasAccount(account: string): boolean {
    return this.opts.accounts().some((a) => a.id === account);
  }

  async list(window?: HistoryWindow): Promise<RecentSession[]> {
    const now = this.now();
    const maxAgeMs = window?.maxAgeMs ?? this.maxAgeMs;
    const all: Candidate[] = [];
    const accounts = this.opts.accounts();
    for (const acc of accounts) all.push(...(await this.candidates(acc)));
    const summaries = await mapLimit(all, READ_CONCURRENCY, (c) => this.summaryOf(c));
    const names = new Map(await Promise.all(accounts.map(async (a) => [a.id, await readThreadNames(join(a.dir, 'session_index.jsonl'))] as const)));
    // Esquece só o que nenhum degrau lista mais, para os degraus de «Carregar mais» não se apagarem entre si.
    const keepAge = Math.max(this.maxAgeMs, HISTORY_CACHE_MAX_AGE_MS);
    for (const [path, hit] of this.cache) if (now - hit.mtimeMs > keepAge) this.cache.delete(path);

    const byThread = new Map<string, RecentSession>();
    all.forEach((c, i) => {
      const s = summaries[i];
      if (s.meta?.internal || s.meta?.parentThreadId) return;
      const agentId = this.opts.openAgentOf(c.account, c.threadId);
      const lastAt = s.lastAt ?? s.firstAt;
      if (lastAt === undefined || (!agentId && lastAt < now - maxAgeMs)) return;
      const cwd = s.meta?.cwd;
      const r: RecentSession = {
        account: c.account,
        provider: 'codex',
        sessionId: c.threadId,
        projectDir: cwd ? encodeCwd(cwd) : relative(c.dir, join(c.path, '..')) || 'sessions',
        lastAt,
        size: c.size,
        open: !!agentId,
      };
      if (cwd) r.project = cwd;
      const title = names.get(c.account)?.get(c.threadId) ?? s.title;
      if (title) r.title = title;
      if (s.firstAt !== undefined) r.firstAt = s.firstAt;
      if (agentId) r.agentId = agentId;
      const key = `${c.account}:${c.threadId}`;
      const previous = byThread.get(key);
      if (!previous || r.lastAt > previous.lastAt) byThread.set(key, r);
    });
    return [...byThread.values()].sort((a, b) => b.lastAt - a.lastAt).slice(0, window?.limit ?? this.limit);
  }

  /**
   * Rollout do thread `sessionId` da conta, validado: conta conhecida, id com formato de UUID e o arquivo (com links
   * resolvidos) dentro da pasta da conta. Um rollout só compactado (.jsonl.zst) ainda não dá para ler: 404.
   */
  resolve(account: string, sessionId: string): HistoryResolveResult {
    if (!isThreadId(sessionId)) return { status: 400, error: tr('id de sessão inválido') };
    return this.prepareResolve(account, [sessionId])(sessionId);
  }

  prepareResolve(account: string, sessionIds: readonly string[]): (sessionId: string) => HistoryResolveResult {
    const acc = this.opts.accounts().find((a) => a.id === account);
    if (!acc) return () => ({ status: 404, error: tr('conta desconhecida') });
    let root: string;
    try {
      root = realpathSync(acc.dir);
    } catch {
      return () => ({ status: 404, error: tr('sessão não encontrada') });
    }
    const ids = new Set(sessionIds.map((id) => id.toLowerCase()));
    const best = new Map<string, { path: string; mtimeMs: number }>();
    const compressed = new Set<string>();
    for (const dir of rolloutDirs(acc.dir)) {
      let names: string[];
      try {
        names = readdirSync(dir);
      } catch {
        continue;
      }
      for (const name of names) {
        const r = parseRolloutName(name);
        if (!r || !ids.has(r.threadId)) continue;
        if (r.compressed) {
          compressed.add(r.threadId);
          continue;
        }
        try {
          const real = realpathSync(join(dir, name));
          // Um link apontando para fora da pasta da conta não serve.
          if (!real.startsWith(root + sep)) continue;
          const st = statSync(real);
          if (!st.isFile()) continue;
          // Thread revertido (mais de um rollout): vale o de última linha mais recente; o mtime só desempata.
          const found = { path: real, mtimeMs: st.mtimeMs };
          const previous = best.get(r.threadId);
          if (!previous || compareRollouts(found, previous) > 0) best.set(r.threadId, found);
        } catch {
          // sumiu entre a listagem e a leitura
        }
      }
    }
    return (sessionId) => {
      if (!isThreadId(sessionId)) return { status: 400, error: tr('id de sessão inválido') };
      const id = sessionId.toLowerCase();
      const file = best.get(id);
      if (file) {
        // A busca pode ceder a vez antes de usar o índice; não siga um link trocado nesse intervalo.
        try {
          if (realpathSync(file.path) === file.path && statSync(file.path).isFile()) {
            const meta = readRolloutHead(file.path).meta;
            return { path: file.path, provider: this.provider, createParser: () => createCodexTerminalParser({ meta }) };
          }
        } catch { /* Rollout removido após a varredura. */ }
      }
      return { status: 404, error: compressed.has(id) ? tr('sessão compactada pelo Codex (.zst): ainda não dá para ler') : tr('sessão não encontrada') };
    };
  }

  /** Rollouts (um por thread: o mais recente) modificados dentro da janela. */
  private async candidates(acc: CodexHistoryAccount): Promise<Candidate[]> {
    const candidates: Candidate[] = [];
    for (const dir of rolloutDirs(acc.dir)) {
      let names: string[];
      try {
        names = await readdir(dir);
      } catch {
        continue;
      }
      for (const name of names) {
        const r = parseRolloutName(name);
        if (!r || r.compressed) continue;
        const path = join(dir, name);
        try {
          const st = await stat(path);
          if (!st.isFile()) continue;
          candidates.push({ account: acc.id, threadId: r.threadId, path, dir: acc.dir, mtimeMs: st.mtimeMs, size: st.size });
        } catch {
          // apagado no meio da listagem
        }
      }
    }
    return candidates;
  }

  private async summaryOf(c: Candidate): Promise<RolloutSummary> {
    const hit = this.cache.get(c.path);
    if (hit && hit.mtimeMs === c.mtimeMs && hit.size === c.size) return hit.summary;
    let summary: RolloutSummary;
    try {
      summary = await readRolloutSummary(c.path, c.size);
    } catch (err) {
      log.warnOnce(`codex-history:${errMsg(err)}`, tr('Histórico do Codex: rollout ilegível ({0}).', [errMsg(err)]));
      return {};
    }
    this.cache.set(c.path, { mtimeMs: c.mtimeMs, size: c.size, summary });
    return summary;
  }
}

const INDEX_TAIL_BYTES = 8 * 1024 * 1024;
const INDEX_RECHECK_MS = 2_000;

/** Nomes do índice (última entrada vence, mascarada); `partial` = o texto começa no meio de uma linha. */
function parseThreadNames(text: string, partial: boolean): Map<string, string> {
  const names = new Map<string, string>();
  const lines = text.split('\n');
  if (partial) lines.shift();
  for (const line of lines) {
    try {
      const entry = JSON.parse(line);
      if (!isThreadId(entry?.id) || typeof entry.thread_name !== 'string') continue;
      const id = entry.id.toLowerCase();
      const name = maskedCut(entry.thread_name, 120);
      if (name) names.set(id, name);
      else names.delete(id);
    } catch { /* linha incompleta ou inválida */ }
  }
  return names;
}

/** Último título de cada thread no índice do Codex. */
export async function readThreadNames(path: string): Promise<ReadonlyMap<string, string>> {
  try {
    const fh = await open(path, 'r');
    try {
      const size = (await fh.stat()).size;
      const start = Math.max(0, size - INDEX_TAIL_BYTES);
      const buf = Buffer.alloc(size - start);
      const { bytesRead } = await fh.read(buf, 0, buf.length, start);
      return parseThreadNames(buf.subarray(0, bytesRead).toString('utf8'), start > 0);
    } finally {
      await fh.close();
    }
  } catch {
    return new Map(); // índice ausente ou ilegível
  }
}

/** Nomes das threads por pasta do Codex, para a fonte ao vivo: relidos quando o índice muda (conferido a cada 2 s). */
export class ThreadNameIndex {
  private cache = new Map<string, { checkedAt: number; mtimeMs: number; size: number; names: ReadonlyMap<string, string> }>();

  constructor(private readonly now: () => number = Date.now) {}

  nameOf(dir: string, threadId: string): string | undefined {
    const path = join(dir, 'session_index.jsonl');
    const now = this.now();
    let c = this.cache.get(path);
    if (!c || now - c.checkedAt >= INDEX_RECHECK_MS) {
      c = this.reload(path, now, c);
      this.cache.set(path, c);
    }
    return c.names.get(threadId.toLowerCase());
  }

  private reload(path: string, now: number, prev: { mtimeMs: number; size: number; names: ReadonlyMap<string, string> } | undefined) {
    try {
      const st = statSync(path);
      if (prev && prev.mtimeMs === st.mtimeMs && prev.size === st.size) return { ...prev, checkedAt: now };
      const start = Math.max(0, st.size - INDEX_TAIL_BYTES);
      const buf = Buffer.alloc(st.size - start);
      const fd = openSync(path, 'r');
      let read: number;
      try {
        read = readSync(fd, buf, 0, buf.length, start);
      } finally {
        closeSync(fd);
      }
      return { checkedAt: now, mtimeMs: st.mtimeMs, size: st.size, names: parseThreadNames(buf.subarray(0, read).toString('utf8'), start > 0) };
    } catch {
      return { checkedAt: now, mtimeMs: 0, size: 0, names: new Map<string, string>() };
    }
  }
}

/** Lê o começo e o fim do rollout (de tamanho `size`): session_meta, primeira instrução e horários. */
export async function readRolloutSummary(path: string, size: number): Promise<RolloutSummary> {
  const fh = await open(path, 'r');
  try {
    const read = async (start: number, length: number): Promise<Buffer> => {
      const buf = Buffer.alloc(Math.max(0, Math.min(length, size - start)));
      const { bytesRead } = await fh.read(buf, 0, buf.length, start);
      return buf.subarray(0, bytesRead);
    };
    let head = await read(0, HEAD_BYTES);
    let nl = head.indexOf(0x0a);
    // session_meta grande (instruções base, ferramentas): lê mais, até META_MAX.
    while (nl === -1 && head.length < Math.min(size, META_MAX)) {
      const more = await read(head.length, HEAD_BYTES * 4);
      if (!more.length) break;
      head = Buffer.concat([head, more]);
      nl = head.indexOf(0x0a);
    }
    const summary: RolloutSummary = {};
    const firstLine = head.toString('utf8', 0, nl === -1 ? head.length : nl);
    const meta = metaFromLine(firstLine);
    if (meta) summary.meta = meta;
    const state = createCodexState(meta);
    const ctx = { idPrefix: '', now: 0, activities: false };
    if (nl !== -1) {
      const after = await read(nl + 1, PROMPT_BYTES);
      const lines = after.toString('utf8').split('\n');
      if (nl + 1 + after.length < size) lines.pop(); // cortada
      for (const line of lines) {
        if (!line.trim()) continue;
        parseRolloutLine(state, line, ctx);
        if (state.title !== undefined) break;
      }
    }
    const tailStart = Math.max(0, size - TAIL_BYTES);
    const tail = (await read(tailStart, TAIL_BYTES)).toString('utf8').split('\n');
    if (tailStart > 0) tail.shift(); // cortada
    for (const line of tail) {
      const at = /"timestamp":"([^"]+)"/.exec(line.slice(0, 200))?.[1];
      const ms = at ? Date.parse(at) : NaN;
      if (!Number.isNaN(ms) && (summary.lastAt === undefined || ms > summary.lastAt)) summary.lastAt = ms;
    }
    const first = meta?.startedAt ?? state.firstAt;
    if (first !== undefined) summary.firstAt = first;
    if (summary.lastAt === undefined && state.lastAt !== undefined) summary.lastAt = state.lastAt;
    if (state.title) summary.title = state.title;
    return summary;
  } finally {
    await fh.close();
  }
}

/** map() assíncrono com no máximo `limit` tarefas ao mesmo tempo (mantém a ordem). */
async function mapLimit<T, R>(items: readonly T[], limit: number, fn: (item: T) => Promise<R>): Promise<R[]> {
  const out = new Array<R>(items.length);
  let next = 0;
  const worker = async () => {
    while (next < items.length) {
      const i = next++;
      out[i] = await fn(items[i]);
    }
  };
  await Promise.all(Array.from({ length: Math.min(limit, items.length) }, worker));
  return out;
}
