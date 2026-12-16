// Busca nos prompts e respostas das sessões (GET /api/sessions/search). O índice guarda só o texto dos prompts do
// usuário e das respostas do agente, sem ferramentas nem pensamentos, e relê de cada transcript só o que foi
// acrescentado desde a última busca (FileTail). Fica em memória: some ao reiniciar o servidor e se reconstrói na
// primeira busca. Sessões que saem da janela pedida saem do índice.
import { setImmediate as nextTick } from 'node:timers/promises';
import type { RecentSession, SessionSearchHit } from '../../shared/types';
import type { HistoryResolveResult, HistoryWindow, SessionLookup } from './source';
import { FileTail } from './tail';
import type { TerminalParser } from './terminal';

/** Caracteres do trecho antes e depois da ocorrência. */
const SNIPPET_BEFORE = 50;
const SNIPPET_AFTER = 110;
export const SEARCH_QUERY_MIN = 2;
export const SEARCH_QUERY_MAX = 200;
const MAX_QUEUED_SEARCHES = 4;

export class SearchQueueFullError extends Error {}

interface Entry {
  role: 'user' | 'assistant';
  at: number;
  text: string;
  /** `text` sem acentos e em minúsculas, para comparar. */
  norm: string;
}

interface Doc {
  tail: FileTail;
  parser: TerminalParser;
  /** Por id: o parser reemite a mesma resposta com o texto mais completo. */
  entries: Map<string, Entry>;
}

/** Sem acentos, em minúsculas e com cada quebra ou tabulação virando espaço (o comprimento das letras comuns fica). */
export function normalizeSearchText(text: string): string {
  return text.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/\s/g, ' ');
}

function oneLine(text: string): string {
  return text.replace(/\s+/g, ' ');
}

/** Trecho de uma linha em volta da ocorrência `at` (índice em `norm`). */
export function snippetOf(entry: { text: string; norm: string }, at: number, length: number): string {
  // NFD seguido da remoção das marcas devolve o mesmo comprimento para letras acentuadas comuns: o índice vale
  // no texto original. Se o comprimento mudou (caracteres raros), o trecho sai do texto normalizado.
  const source = entry.norm.length === entry.text.length ? entry.text : entry.norm;
  const start = Math.max(0, at - SNIPPET_BEFORE);
  const end = Math.min(source.length, at + length + SNIPPET_AFTER);
  return `${start > 0 ? '…' : ''}${oneLine(source.slice(start, end)).trim()}${end < source.length ? '…' : ''}`;
}

export class SessionSearch {
  private readonly docs = new Map<string, Doc>();
  /** Uma atualização do índice por vez: duas buscas seguidas não leem o mesmo arquivo juntas. */
  private running = false;
  private readonly queue = new Set<() => void>();

  constructor(
    private readonly history: SessionLookup,
    private readonly include: (s: RecentSession) => boolean = () => true,
  ) {}

  async search(query: string, window: HistoryWindow, signal?: AbortSignal): Promise<SessionSearchHit[]> {
    signal?.throwIfAborted();
    if (this.running && this.queue.size >= MAX_QUEUED_SEARCHES) throw new SearchQueueFullError();
    return new Promise((resolve, reject) => {
      const cancel = () => {
        this.queue.delete(start);
        reject(signal?.reason);
      };
      const start = () => {
        signal?.removeEventListener('abort', cancel);
        this.queue.delete(start);
        this.running = true;
        void this.run(query, window, signal).then(resolve, reject).finally(() => {
          this.running = false;
          this.queue.values().next().value?.();
        });
      };
      if (this.running) {
        this.queue.add(start);
        signal?.addEventListener('abort', cancel, { once: true });
      } else start();
    });
  }

  private async run(query: string, window: HistoryWindow, signal?: AbortSignal): Promise<SessionSearchHit[]> {
    signal?.throwIfAborted();
    const needle = normalizeSearchText(query).replace(/ +/g, ' ').trim();
    const sessions = (await this.history.list(window)).filter(this.include);
    signal?.throwIfAborted();
    const idsByAccount = new Map<string, string[]>();
    for (const { account, sessionId } of sessions) {
      const ids = idsByAccount.get(account);
      if (ids) ids.push(sessionId);
      else idsByAccount.set(account, [sessionId]);
    }
    const resolvers = new Map<string, ((sessionId: string) => HistoryResolveResult) | undefined>();
    const seen = new Set<string>();
    const hits: SessionSearchHit[] = [];
    for (const s of sessions) {
      // Cede entre sessões, inclusive quando todos os transcripts já estão no índice.
      await nextTick();
      signal?.throwIfAborted();
      if (!resolvers.has(s.account)) {
        resolvers.set(s.account, this.history.prepareResolve?.(s.account, idsByAccount.get(s.account)!));
      }
      const found = resolvers.get(s.account)?.(s.sessionId) ?? this.history.resolve(s.account, s.sessionId);
      if ('error' in found) continue;
      seen.add(found.path);
      let doc: Doc;
      try {
        doc = await this.update(found.path, found.createParser, signal);
      } catch {
        signal?.throwIfAborted();
        this.docs.delete(found.path); // transcript ilegível agora: fica de fora desta busca e recomeça na próxima
        continue;
      }
      const hit = matchDoc(doc, needle);
      if (hit) hits.push({ account: s.account, sessionId: s.sessionId, ...(s.provider ? { provider: s.provider } : {}), ...hit });
    }
    signal?.throwIfAborted();
    for (const path of this.docs.keys()) if (!seen.has(path)) this.docs.delete(path);
    return hits;
  }

  /** Lê o que o transcript ganhou desde a última vez; arquivo trocado ou truncado recomeça do zero. */
  private async update(path: string, createParser: () => TerminalParser, signal?: AbortSignal): Promise<Doc> {
    let doc = this.docs.get(path);
    if (!doc) {
      doc = { tail: new FileTail(path), parser: createParser(), entries: new Map() };
      this.docs.set(path, doc);
    }
    for (;;) {
      const r = doc.tail.read();
      if (r.reset) {
        doc.parser = createParser();
        doc.entries.clear();
      }
      for (const line of r.lines) {
        for (const e of doc.parser.push(line)) {
          if ((e.kind === 'user' || e.kind === 'assistant') && e.text) {
            doc.entries.set(e.id, { role: e.kind, at: e.at, text: e.text, norm: normalizeSearchText(e.text) });
          }
        }
      }
      if (!r.more) break;
      // Arquivos grandes chegam em blocos: devolve a vez ao laço de eventos entre um bloco e outro.
      await nextTick();
      signal?.throwIfAborted();
    }
    return doc;
  }
}

/** Ocorrências da frase na sessão; o trecho vem da mais recente. */
function matchDoc(doc: Doc, needle: string): Omit<SessionSearchHit, 'account' | 'sessionId' | 'provider'> | undefined {
  let count = 0;
  let best: { entry: Entry; index: number } | undefined;
  for (const entry of doc.entries.values()) {
    const index = entry.norm.indexOf(needle);
    if (index === -1) continue;
    count++;
    if (!best || entry.at >= best.entry.at) best = { entry, index };
  }
  if (!best) return undefined;
  return { role: best.entry.role, at: best.entry.at, snippet: snippetOf(best.entry, best.index, needle.length), count };
}
