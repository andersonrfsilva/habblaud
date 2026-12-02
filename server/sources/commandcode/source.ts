import { tr } from '../../../shared/i18n';
import type { SourceInfo } from '../../../shared/types';
import type { AccountEntry, AccountsService } from '../../accounts/service';
import { errMsg, log } from '../../log';
import type { Office } from '../../model/office';
import type { AgentSource } from '../source';
import { FileTail } from '../tail';
import { detectCommandCodeAccounts } from './accounts';
import { isCommandCodeFile, PRESENT_MS, readCommandCodeHead, readCommandCodeTitle, scanCommandCodeFiles, type CommandCodeFile } from './files';
import { createCommandCodeState, parseCommandCodeLine, type CommandCodeState } from './parser';
import { createCommandCodeTerminalParser } from './terminal';

export const SCAN_MS = 3_000;
const READ_ROUNDS = 8;

interface Options {
  accounts: AccountsService;
  office: Office;
  dirs: string[];
  now?: () => number;
}

interface Tracker {
  account: AccountEntry;
  file: CommandCodeFile;
  tail: FileTail;
  state: CommandCodeState;
  more: boolean;
}

/** Lê projetos do Command Code, sem executar o CLI, observar processos ou gravar nos projetos. */
export class CommandCodeSource implements AgentSource {
  readonly provider = 'commandcode' as const;
  private readonly entries: readonly AccountEntry[];
  private readonly trackers = new Map<string, Tracker>();
  private readonly errors = new Map<string, string>();
  private readonly now: () => number;
  private timer?: NodeJS.Timeout;

  constructor(private readonly opts: Options) {
    this.now = opts.now ?? Date.now;
    const detected = detectCommandCodeAccounts(opts.dirs, opts.accounts.entries().map((e) => e.detected));
    this.entries = opts.accounts.setProviderAccounts(this.provider, opts.dirs.map((dir, i) => ({ dir, detected: detected[i] })));
  }

  start(): void {
    if (this.timer) return;
    this.opts.office.beginBoot();
    try { this.poll(); }
    finally { this.opts.office.endBoot(); }
    this.timer = setInterval(() => this.poll(), SCAN_MS);
    this.timer.unref();
  }

  stop(): void {
    clearInterval(this.timer);
    this.timer = undefined;
  }

  sources(): SourceInfo[] {
    const counts = new Map<string, number>();
    for (const { account } of this.trackers.values()) counts.set(account.id, (counts.get(account.id) ?? 0) + 1);
    return this.entries.map((account) => {
      const error = this.errors.get(account.id);
      return { label: account.id, provider: this.provider, path: account.dir, sessions: counts.get(account.id) ?? 0, ok: !error, error };
    });
  }

  transcriptPathOf(id: string): string | undefined {
    const t = this.trackers.get(id);
    if (t && isCommandCodeFile(t.account.dir, t.file.path)) return t.file.path;
  }

  terminalParser(id: string) {
    return this.trackers.has(id) ? createCommandCodeTerminalParser() : undefined;
  }

  poll(): void {
    const now = this.now();
    const seen = new Set<string>();
    for (const account of this.entries) {
      this.errors.delete(account.id);
      try {
        for (const file of scanCommandCodeFiles(account.dir)) {
          if (now - file.mtimeMs > PRESENT_MS) continue;
          const id = `commandcode:${file.id}`;
          if (seen.has(id)) continue;
          try {
            if (this.update(id, account, file, now)) seen.add(id);
          } catch (err) {
            log.warnOnce(`commandcode:${id}:${errMsg(err)}`, tr('Command Code: não foi possível ler a sessão {0} ({1}).', [file.id, errMsg(err)]));
          }
        }
      } catch (err) {
        this.errors.set(account.id, errMsg(err));
      }
    }
    for (const id of this.trackers.keys()) {
      if (seen.has(id)) continue;
      this.trackers.delete(id);
      this.opts.office.closeMain(id);
    }
  }

  private update(id: string, account: AccountEntry, file: CommandCodeFile, now: number): boolean {
    const office = this.opts.office;
    let t = this.trackers.get(id);
    const existing = t && t.file.path === file.path && t.file.ino === file.ino;
    if (!existing || !t) {
      const head = readCommandCodeHead(file);
      if (!head) return false;
      if (t) office.moveMain(id, head.cwd);
      t = { account, file, tail: new FileTail(file.path), state: createCommandCodeState(head), more: true };
      this.trackers.set(id, t);
      office.addMain({ id, provider: this.provider, account: account.id, sessionId: file.id, cwd: head.cwd,
        role: tr('Agente principal (Command Code)'), startedAt: head.startedAt ?? file.mtimeMs, status: 'idle' });
    }
    if (t.more || t.file.size !== file.size || t.file.mtimeMs !== file.mtimeMs) {
      let feed = !!existing && !t.more;
      for (let i = 0; i < READ_ROUNDS; i++) {
        const read = t.tail.read();
        if (read.missing) return false;
        if (read.reset) {
          const head = readCommandCodeHead(file);
          if (!head) return false;
          t.state = createCommandCodeState(head);
          office.moveMain(id, head.cwd);
          feed = false;
        }
        for (const line of read.lines) {
          const result = parseCommandCodeLine(t.state, line, { idPrefix: id, now });
          if (feed && result.status) office.setStatus(id, result.status, undefined, t.state.current.lastAt);
          for (const activity of result.activities) office.addActivity(id, activity, true, { feed });
        }
        t.more = read.more;
        if (!read.more) break;
      }
      t.file = file;
    }
    const { title, effort, model, stats, lastAt, turnAt } = t.state.current;
    office.setStatus(id, turnAt === undefined ? 'idle' : 'working', undefined, lastAt);
    office.applyTranscript(id, { title: readCommandCodeTitle(file.path) ?? title, model, thinking: effort, stats, tasks: [], lastAt });
    return true;
  }
}
