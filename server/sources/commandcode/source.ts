import { lstatSync, realpathSync } from 'node:fs';
import { basename, dirname, isAbsolute, join, resolve } from 'node:path';
import { describeTool, SPECIAL, type ActivityDescription } from '../../../shared/activity';
import { tr } from '../../../shared/i18n';
import type { SourceInfo } from '../../../shared/types';
import type { AccountEntry, AccountsService } from '../../accounts/service';
import { errMsg, log } from '../../log';
import type { Office } from '../../model/office';
import type { AgentSource } from '../source';
import { FileTail } from '../tail';
import { COMMANDCODE_PROJECTS, detectCommandCodeAccounts } from './accounts';
import { isCommandCodeFile, PRESENT_MS, readCommandCodeHead, readCommandCodeTitle, scanCommandCodeFiles, type CommandCodeFile } from './files';
import type { CommandCodeLive } from './live';
import { COMMANDCODE_SESSION_ID, commandCodeTool, createCommandCodeState, parseCommandCodeLine, stringOf, type CommandCodeState } from './parser';
import { createCommandCodeTerminalParser } from './terminal';

export const SCAN_MS = 3_000;
const READ_ROUNDS = 8;
const HOOK_PRESENT_MS = 30 * 60_000;
const HOOK_WORKING_MS = 2 * 60_000;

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

interface HookSession {
  account: AccountEntry;
  path: string;
  at: number;
  working: boolean;
  tools: Map<string, ActivityDescription & { tool: string }>;
}

function hookTranscript(account: AccountEntry, path: string, sid: string): { path: string; file?: CommandCodeFile } | undefined {
  if (!isAbsolute(path) || basename(path) !== `${sid}.jsonl` || resolve(path) !== path) return;
  try {
    const root = realpathSync(account.dir);
    const projects = join(root, COMMANDCODE_PROJECTS);
    const project = dirname(path);
    const parent = dirname(project);
    if (parent !== projects && parent !== join(resolve(account.dir), COMMANDCODE_PROJECTS)) return;
    const canonical = join(projects, basename(project), basename(path));
    for (const dir of [projects, dirname(canonical)]) {
      const stat = lstatSync(dir, { throwIfNoEntry: false });
      if (stat && !stat.isDirectory()) return;
    }
    const stat = lstatSync(canonical, { throwIfNoEntry: false });
    if (!stat) return { path: canonical };
    if (stat.isFile()) return { path: canonical, file: { id: sid, path: canonical, mtimeMs: stat.mtimeMs, size: stat.size, ino: stat.ino } };
  } catch { /* Conta inacessível ou caminho inválido. */ }
}

/** Lê projetos do Command Code, sem executar o CLI, observar processos ou gravar nos projetos. */
export class CommandCodeSource implements AgentSource, CommandCodeLive {
  readonly provider = 'commandcode' as const;
  private readonly entries: readonly AccountEntry[];
  private readonly trackers = new Map<string, Tracker>();
  private readonly hooks = new Map<string, HookSession>();
  private readonly errors = new Map<string, string>();
  private readonly now: () => number;
  private timer?: NodeJS.Timeout;
  private hookActivity = 0;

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
    for (const [id, { account }] of this.hooks) {
      if (!this.trackers.has(id)) counts.set(account.id, (counts.get(account.id) ?? 0) + 1);
    }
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

  applyHookEvent(input: Record<string, unknown>): boolean {
    const event = input.hook_event_name;
    if (event !== 'SessionStart' && event !== 'PreToolUse' && event !== 'PostToolUse' && event !== 'Stop') return false;
    const sid = stringOf(input.session_id);
    const transcript = stringOf(input.transcript_path);
    if (!sid || !COMMANDCODE_SESSION_ID.test(sid) || !transcript) return false;
    const id = `commandcode:${sid}`;
    const tracked = this.trackers.get(id);
    let hook = this.hooks.get(id);
    const candidates = hook ? [hook.account] : tracked ? [tracked.account] : this.entries;
    for (const account of candidates) {
      const match = hookTranscript(account, transcript, sid);
      if (!match || (hook && hook.path !== match.path) || (tracked && tracked.file.path !== match.path)) continue;
      const { path, file } = match;
      const now = this.now();
      const rawCast = stringOf(input.cast);
      const cast = rawCast && /^[a-z0-9-]{1,40}$/.test(rawCast) ? rawCast : undefined;
      if (!hook) {
        if (!tracked && file) {
          if (!this.update(id, account, file, now)) return false;
        } else if (!tracked) {
          const cwd = stringOf(input.cwd);
          if (event !== 'SessionStart' || !cwd || !isAbsolute(cwd)) return false;
          this.opts.office.addMain({ id, provider: this.provider, account: account.id, sessionId: sid, cwd,
            role: tr('Agente principal (Command Code)'), startedAt: now, status: 'idle', cast });
        }
        hook = { account, path, at: now, working: false, tools: new Map() };
        this.hooks.set(id, hook);
      }
      const office = this.opts.office;
      hook.at = now;
      const agent = cast ? office.get(id) : undefined;
      if (agent && agent.cast !== cast) {
        office.addMain({ ...agent, cwd: office.roomPath(agent.roomId) ?? agent.roomId, cast });
      }
      const call = stringOf(input.tool_use_id);
      if (event === 'PreToolUse') {
        hook.working = true;
        const tool = stringOf(input.tool_name);
        if (call && tool) {
          const activity = { ...describeTool(commandCodeTool(tool), input.tool_input), tool };
          hook.tools.set(call, activity);
          office.addActivity(id, { ...activity, id: `${id}:hook:${++this.hookActivity}`, at: now }, true, { filler: true });
        }
      } else if (event === 'PostToolUse') {
        hook.working = true;
        if (call && hook.tools.delete(call)) {
          let next: ActivityDescription = SPECIAL.think();
          for (const remaining of hook.tools.values()) next = remaining;
          office.addActivity(id, { ...next, id: `${id}:hook:${++this.hookActivity}`, at: now }, true, { filler: true });
        }
      } else {
        hook.working = false;
        hook.tools.clear();
      }
      office.setStatus(id, hook.working ? 'working' : 'idle');
      return true;
    }
    return false;
  }

  poll(): void {
    const now = this.now();
    const seen = new Set<string>();
    for (const account of this.entries) {
      this.errors.delete(account.id);
      try {
        for (const file of scanCommandCodeFiles(account.dir)) {
          const id = `commandcode:${file.id}`;
          const hook = this.hooks.get(id);
          if (hook && hook.path !== file.path) continue;
          const last = Math.max(file.mtimeMs, hook?.at ?? 0);
          if (now - last > (hook ? HOOK_PRESENT_MS : PRESENT_MS) || seen.has(id)) continue;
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
      if (!this.hooks.has(id)) this.opts.office.closeMain(id);
    }
    for (const [id, hook] of this.hooks) {
      if (!seen.has(id) && now - hook.at > HOOK_PRESENT_MS) {
        this.hooks.delete(id);
        this.opts.office.closeMain(id);
      } else this.refreshHookStatus(id, hook, now);
    }
  }

  private refreshHookStatus(id: string, hook: HookSession, now: number): void {
    const mtime = this.trackers.get(id)?.file.mtimeMs ?? 0;
    if (hook.working && now - Math.max(hook.at, mtime) >= HOOK_WORKING_MS) {
      hook.working = false;
      hook.tools.clear();
    }
    this.opts.office.setStatus(id, hook.working ? 'working' : 'idle');
  }

  private update(id: string, account: AccountEntry, file: CommandCodeFile, now: number): boolean {
    const office = this.opts.office;
    let t = this.trackers.get(id);
    const hook = this.hooks.get(id);
    const existing = t && t.file.path === file.path && t.file.ino === file.ino;
    if (!existing || !t) {
      const head = readCommandCodeHead(file);
      if (!head) return false;
      if (t || hook) office.moveMain(id, head.cwd);
      t = { account, file, tail: new FileTail(file.path), state: createCommandCodeState(head), more: true };
      this.trackers.set(id, t);
      if (!hook) office.addMain({ id, provider: this.provider, account: account.id, sessionId: file.id, cwd: head.cwd,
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
          if (feed && !hook && result.status) office.setStatus(id, result.status, undefined, t.state.current.lastAt);
          for (const activity of result.activities) {
            office.addActivity(id, activity, !hook || (feed && !hook.working && activity.finalReply === true), { feed });
          }
        }
        t.more = read.more;
        if (!read.more) break;
      }
      t.file = file;
    }
    const { title, effort, model, stats, lastAt, turnAt } = t.state.current;
    if (!hook) office.setStatus(id, turnAt === undefined ? 'idle' : 'working', undefined, lastAt);
    office.applyTranscript(id, { title: readCommandCodeTitle(file.path) ?? title, model, thinking: effort, stats, tasks: [], lastAt });
    return true;
  }
}
