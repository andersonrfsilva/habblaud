import { constants } from 'node:fs';
import { lstat, open, readdir, type FileHandle } from 'node:fs/promises';
import { join } from 'node:path';
import type { SessionSummary, SubagentSummary } from '../../shared/types';
import { createCodexState, parseRolloutLine } from './codex/rollout';
import { readCommandCodeTitle } from './commandcode/files';
import { createCommandCodeState, parseCommandCodeHead, parseCommandCodeLine } from './commandcode/parser';
import { createOmpState, parseOmpHead, parseOmpLine, shortModel, type OmpHead } from './omp/parser';
import type { HistorySession } from './source';
import { LineBuffer, warnOversizedLine } from './tail';
import { createTranscriptState, parseLine, titleOf } from './transcript';

// Cabe a sessão aberta e os subagentes dela, que entram no cache um a um.
const CACHE_SIZE = 128;
/** Teto de subagentes lidos por sessão do omp (os mais recentes). */
const MAX_SUBAGENTS = 64;
/** omp guarda no cache o `parentSession` do cabeçalho, que confere o vínculo do subagente e não sai na API. */
type CachedSummary = SessionSummary & { parentSession?: string };
const cache = new Map<string, { size: number; mtimeMs: number; provider: HistorySession['provider']; result: Promise<CachedSummary> }>();
const ctx = { idPrefix: '', now: 0, activities: false };

/** Recebe apenas um caminho já validado pelo HistoryProvider. */
export async function readSessionSummary(session: HistorySession): Promise<SessionSummary> {
  const { parentSession: _, ...summary } = await cachedSummary(session.path, session.provider);
  if (session.provider !== 'omp') return summary;
  const subagents = await ompSubagents(session.path);
  return subagents ? { ...summary, subagents } : summary;
}

/**
 * Subagentes do omp, inclusive os que já terminaram: cada um grava `<arquivo sem .jsonl>/<Nome>.jsonl` (ver
 * omp/parser.ts). A pasta sai do caminho já validado e não pode ser link (o O_NOFOLLOW do open só vale para o
 * último componente); cada transcript precisa apontar esta sessão em `parentSession`, senão é de outra sessão.
 */
async function ompSubagents(path: string): Promise<SubagentSummary[] | undefined> {
  if (!path.endsWith('.jsonl')) return undefined;
  const dir = path.slice(0, -'.jsonl'.length);
  // `parentSession` vem no formato de caminho do sistema do omp (POSIX ou Windows): compara só o nome do arquivo.
  const own = path.split(/[\\/]/).pop();
  let names: string[];
  try {
    if (!(await lstat(dir)).isDirectory()) return undefined; // lstat: link para pasta não é pasta
    const files = (await readdir(dir, { withFileTypes: true })).filter((e) => e.isFile() && e.name.endsWith('.jsonl'));
    const dated = await Promise.all(files.map(async (e) => ({ name: e.name, mtimeMs: (await lstat(join(dir, e.name)).catch(() => undefined))?.mtimeMs ?? 0 })));
    names = dated.sort((a, b) => b.mtimeMs - a.mtimeMs).slice(0, MAX_SUBAGENTS).map((e) => e.name);
  } catch {
    return undefined; // sem pasta: a sessão não chamou subagentes
  }
  const read = await Promise.all(names.map(async (name): Promise<SubagentSummary | undefined> => {
    try {
      const s = await cachedSummary(join(dir, name), 'omp');
      if (!s.parentSession || s.parentSession.split(/[\\/]/).pop() !== own) return undefined;
      return { name: name.slice(0, -'.jsonl'.length), sessionId: s.sessionId, model: s.model, lastAt: s.lastAt, context: s.context };
    } catch {
      return undefined;
    }
  }));
  return read.filter((s): s is SubagentSummary => s !== undefined);
}

async function cachedSummary(path: string, provider: HistorySession['provider']): Promise<CachedSummary> {
  const flags = constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0) | (constants.O_NONBLOCK ?? 0);
  const file = await open(path, flags);
  try {
    const st = await file.stat();
    if (!st.isFile()) throw new Error('Not a transcript file');
    const { size, mtimeMs } = st;
    const hit = cache.get(path);
    cache.delete(path);
    if (hit && hit.size === size && hit.mtimeMs === mtimeMs && hit.provider === provider) {
      cache.set(path, hit);
      const summary = await hit.result;
      return provider === 'commandcode' ? { ...summary, title: readCommandCodeTitle(path) ?? summary.title } : summary;
    }

    const entry = { size, mtimeMs, provider, result: summarize(file, path, size, provider) };
    cache.set(path, entry);
    if (cache.size > CACHE_SIZE) cache.delete(cache.keys().next().value!);
    try {
      const summary = await entry.result;
      return provider === 'commandcode' ? { ...summary, title: readCommandCodeTitle(path) ?? summary.title } : summary;
    } catch (err) {
      if (cache.get(path) === entry) cache.delete(path);
      throw err;
    }
  } finally {
    await file.close();
  }
}

async function summarize(file: FileHandle, path: string, size: number, provider: HistorySession['provider']): Promise<CachedSummary> {
  if (provider === 'codex') {
    const s = createCodexState();
    await scan(file, path, size, (line) => parseRolloutLine(s, line, ctx));
    return {
      size, title: s.title, project: s.meta?.cwd, firstAt: s.meta?.startedAt ?? s.firstAt, lastAt: s.lastAt,
      model: s.model, thinking: s.thinking, gitBranch: s.gitBranch, stats: s.stats, tasks: s.tasks,
      context: s.contextTokens === undefined ? undefined : { tokens: s.contextTokens, window: s.contextWindow },
    };
  }
  if (provider === 'omp') {
    let slot: string | undefined;
    let head: OmpHead | undefined;
    let s = createOmpState();
    await scan(file, path, size, (line) => {
      if (head) parseOmpLine(s, line, ctx);
      else if (slot === undefined) slot = line;
      else {
        head = parseOmpHead(`${slot}\n${line}\n`);
        slot = undefined;
        s = createOmpState(head);
      }
    });
    const started = head?.header?.startedAt;
    return {
      size, sessionId: head?.header?.id, parentSession: head?.header?.parentSession, title: s.title, project: head?.header?.cwd, firstAt: started ?? s.firstAt, lastAt: s.lastAt ?? started,
      model: shortModel(s.model), thinking: s.thinking, stats: s.stats, tasks: s.tasks,
      context: s.contextTokens === undefined ? undefined : { tokens: s.contextTokens },
    };
  }
  if (provider === 'commandcode') {
    const state = createCommandCodeState();
    let isHead = true;
    await scan(file, path, size, (line) => {
      if (isHead) {
        state.head = parseCommandCodeHead(line);
        isHead = false;
      } else if (state.head) parseCommandCodeLine(state, line, ctx);
    });
    const { title, model, effort, lastAt, stats, contextTokens, tasks } = state.current;
    return {
      size, title, project: state.head?.cwd, firstAt: state.head?.startedAt, lastAt: lastAt ?? state.head?.startedAt,
      model, thinking: effort, stats, tasks: tasks ?? [], context: contextTokens === undefined ? undefined : { tokens: contextTokens },
    };
  }
  // O espelho do ZeroClaw também grava no formato do Claude Code.
  const s = createTranscriptState();
  await scan(file, path, size, (line) => parseLine(s, line, ctx));
  return {
    size, title: titleOf(s), project: s.project, firstAt: s.firstAt, lastAt: s.lastAt,
    model: s.model, gitBranch: s.gitBranch, stats: s.stats, tasks: s.tasks,
    context: s.contextTokens === undefined ? undefined : { tokens: s.contextTokens },
  };
}

async function scan(file: FileHandle, path: string, size: number, take: (line: string) => void): Promise<void> {
  if (size === 0) return;
  const pending = new LineBuffer();
  const stream = file.createReadStream({ end: size - 1 });
  for await (const chunk of stream as AsyncIterable<Buffer>) {
    const { lines, discarded } = pending.push(chunk);
    for (const line of lines) take(line.toString('utf8'));
    if (discarded) warnOversizedLine(path);
  }
  const rest = pending.flush();
  if (rest) take(rest.toString('utf8'));
}
