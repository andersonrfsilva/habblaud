import { tr } from '../../../shared/i18n';
import type { RecentSession } from '../../../shared/types';
import { HISTORY_LIMIT, HISTORY_MAX_AGE_MS } from '../history';
import { readSessionSummary } from '../session-summary';
import type { HistoryProvider, HistoryResolveResult, HistoryWindow } from '../source';
import { encodeCwd } from '../watcher';
import { isCommandCodeFile, readCommandCodeHead, readCommandCodeTitle, scanCommandCodeFiles, type CommandCodeFile } from './files';
import { COMMANDCODE_SESSION_ID } from './parser';
import { createCommandCodeTerminalParser } from './terminal';

interface Account {
  id: string;
  dir: string;
}

interface Options {
  accounts: () => readonly Account[];
  openAgentOf: (account: string, sessionId: string) => string | undefined;
  now?: () => number;
}

export class CommandCodeHistory implements HistoryProvider {
  readonly provider = 'commandcode' as const;

  constructor(private readonly opts: Options) {}

  hasAccount(account: string): boolean {
    return this.opts.accounts().some((a) => a.id === account);
  }

  async list(window: HistoryWindow = { limit: HISTORY_LIMIT, maxAgeMs: HISTORY_MAX_AGE_MS }): Promise<RecentSession[]> {
    const now = (this.opts.now ?? Date.now)();
    const all: { account: Account; file: CommandCodeFile }[] = [];
    for (const account of this.opts.accounts()) {
      try {
        for (const file of scanCommandCodeFiles(account.dir)) {
          if (now - file.mtimeMs <= window.maxAgeMs) all.push({ account, file });
        }
      } catch { /* Conta removida ou sem leitura. */ }
    }
    all.sort((a, b) => b.file.mtimeMs - a.file.mtimeMs);
    const out: RecentSession[] = [];
    const seen = new Map<string, Set<string>>();
    for (const { account, file } of all) {
      if (out.length >= window.limit) break;
      if (seen.get(account.id)?.has(file.id) || !isCommandCodeFile(account.dir, file.path)) continue;
      const head = readCommandCodeHead(file);
      if (!head) continue;
      let ids = seen.get(account.id);
      if (!ids) seen.set(account.id, (ids = new Set()));
      ids.add(file.id);
      const agentId = this.opts.openAgentOf(account.id, file.id);
      let title = readCommandCodeTitle(file.path);
      if (!title) {
        try { title = (await readSessionSummary({ path: file.path, provider: this.provider, createParser: createCommandCodeTerminalParser })).title; }
        catch { /* A lista ainda pode exibir o cabeçalho se a conversa sumir. */ }
      }
      out.push({ account: account.id, provider: this.provider, sessionId: file.id, project: head.cwd,
        projectDir: encodeCwd(head.cwd), firstAt: head.startedAt, lastAt: file.mtimeMs, size: file.size,
        open: !!agentId, agentId, title });
    }
    return out;
  }

  resolve(account: string, sessionId: string): HistoryResolveResult {
    if (!COMMANDCODE_SESSION_ID.test(sessionId)) return { status: 400, error: tr('id de sessão inválido') };
    const entry = this.opts.accounts().find((a) => a.id === account);
    if (!entry) return { status: 404, error: tr('conta desconhecida') };
    try {
      for (const file of scanCommandCodeFiles(entry.dir, sessionId)) {
        if (isCommandCodeFile(entry.dir, file.path) && readCommandCodeHead(file)) {
          return { path: file.path, provider: this.provider, createParser: createCommandCodeTerminalParser };
        }
      }
    } catch { /* Conta removida ou sem leitura. */ }
    return { status: 404, error: tr('sessão não encontrada') };
  }
}
