import { lstatSync, realpathSync } from 'node:fs';
import { basename, dirname, isAbsolute, join, resolve } from 'node:path';
import { describeTool, SPECIAL, type ActivityDescription } from '../../../shared/activity';
import { tr } from '../../../shared/i18n';
import type { AgentInfo, ContextUsage, SourceInfo } from '../../../shared/types';
import { COMMANDCODE_HEARTBEAT_LOST_MS, type CommandCodeEvent } from '../../../shared/commandcode-events';
import type { AccountEntry, AccountsService } from '../../accounts/service';
import { errMsg, log } from '../../log';
import type { Office } from '../../model/office';
import type { AgentSource } from '../source';
import { FileTail } from '../tail';
import { COMMANDCODE_PROJECTS, detectCommandCodeAccounts } from './accounts';
import { discoverCommandCodeFiles, isCommandCodeFile, PRESENT_MS, readCommandCodeHead, readCommandCodeTitle, type CommandCodeFile } from './files';
import type { CommandCodeLive } from './live';
import { commandCodeTool, createCommandCodeState, parseCommandCodeLine, type CommandCodeState } from './parser';
import { createCommandCodeTerminalParser } from './terminal';

export const SCAN_MS = 3_000;
const READ_ROUNDS = 8;
/** Pasta que nunca existe: caminho do transcript de uma sessão do mod antes do primeiro .jsonl. */
const PENDING_DIR = '.habblaud-sem-arquivo';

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

/** Sessão com o mod do Habblaud conectado: presença, estado e atividade vêm dos eventos dele, não do arquivo. */
interface ModSession {
  account: AccountEntry;
  at: number;
  working: boolean;
  waiting?: string;
  tools: Map<string, ActivityDescription & { tool: string }>;
  model?: string;
  effort?: string;
  context?: ContextUsage;
  models?: string[];
  modelPrices?: AgentInfo['modelPrices'];
  nonZdrModels?: string[];
}

/** Arquivo da sessão `sid` na conta, se o caminho informado pelo mod é dela; `{path}` sem arquivo ainda. */
function modTranscript(account: AccountEntry, path: string, sid: string): { path: string; file?: CommandCodeFile } | undefined {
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
  private readonly mods = new Map<string, ModSession>();
  /** Sessões que o mod encerrou (session_end ou batimento perdido): o arquivo só as reabre com escrita nova. */
  private readonly ended = new Map<string, number>();
  private readonly errors = new Map<string, string>();
  private readonly now: () => number;
  private timer?: NodeJS.Timeout;
  private scan?: { abort: AbortController; done: Promise<void> };
  private modActivity = 0;

  constructor(private readonly opts: Options) {
    this.now = opts.now ?? Date.now;
    const detected = detectCommandCodeAccounts(opts.dirs, opts.accounts.entries().map((e) => e.detected));
    this.entries = opts.accounts.setProviderAccounts(this.provider, opts.dirs.map((dir, i) => ({ dir, detected: detected[i] })));
  }

  async start(): Promise<void> {
    if (this.timer) return;
    this.opts.office.beginBoot();
    this.timer = setInterval(() => {
      if (this.scan) return;
      void this.poll().catch((err) => log.warn(tr('Command Code: não foi possível atualizar as sessões ({0}).', [errMsg(err)])));
    }, SCAN_MS);
    this.timer.unref();
    try { await this.poll(); }
    finally { this.opts.office.endBoot(); }
  }

  stop(): void {
    clearInterval(this.timer);
    this.timer = undefined;
    this.scan?.abort.abort();
  }

  sources(): SourceInfo[] {
    const counts = new Map<string, number>();
    for (const { account } of this.trackers.values()) counts.set(account.id, (counts.get(account.id) ?? 0) + 1);
    for (const [id, { account }] of this.mods) {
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
    // O cmd só grava o .jsonl no primeiro passo do primeiro turno. Até lá, um caminho que não existe deixa a conversa
    // aberta e vazia (o terminal tolera arquivo ausente); quando o arquivo aparece, o tracker assume. Se algo existir
    // nesse lugar (pasta, link), não há conversa: o caminho de espera nunca aponta para conteúdo.
    const mod = this.mods.get(id);
    if (!mod || t || this.ended.has(id)) return undefined;
    const pending = join(mod.account.dir, COMMANDCODE_PROJECTS, PENDING_DIR);
    try { lstatSync(pending); return undefined; } catch { /* não existe: é o esperado */ }
    return join(pending, `${id.slice('commandcode:'.length)}.jsonl`);
  }

  terminalParser(id: string) {
    return this.trackers.has(id) || this.mods.has(id) ? createCommandCodeTerminalParser() : undefined;
  }

  applyModEvent(ev: CommandCodeEvent): boolean {
    const sid = ev.sessionId;
    const id = `commandcode:${sid}`;
    const office = this.opts.office;
    const now = this.now();
    let mod = this.mods.get(id);
    const tracked = this.trackers.get(id);
    if (ev.event === 'session_end') {
      if (!mod && !tracked) return false;
      this.end(id, now);
      return true;
    }
    if (this.ended.has(id) && ev.event !== 'session_start') return true; // evento atrasado de quem já saiu
    if (!mod) {
      let account = tracked?.account;
      let file: CommandCodeFile | undefined;
      if (ev.sessionFile) {
        let found: AccountEntry | undefined;
        for (const candidate of account ? [account] : this.entries) {
          const match = modTranscript(candidate, ev.sessionFile, sid);
          if (!match || (tracked && tracked.file.path !== match.path)) continue;
          found = candidate;
          file = match.file;
          break;
        }
        if (!found) return false;
        account = found;
      }
      account ??= this.entries[0];
      if (!account) return false;
      if (!tracked && file) {
        if (!this.update(id, account, file, now)) return false;
      } else if (!tracked) {
        if (!ev.cwd || !isAbsolute(ev.cwd)) return false;
        office.addMain({ id, provider: this.provider, account: account.id, sessionId: sid, cwd: ev.cwd,
          role: tr('Agente principal (Command Code)'), startedAt: now, status: 'idle', cast: ev.cast });
      }
      mod = { account, at: now, working: false, tools: new Map() };
      this.mods.set(id, mod);
    }
    this.ended.delete(id);
    mod.at = now;
    const agent = ev.cast ? office.get(id) : undefined;
    if (agent && ev.cast && agent.cast !== ev.cast) office.requestCast(id, ev.cast);
    if (ev.model) mod.model = ev.model;
    if (ev.effort) mod.effort = ev.effort;
    if (ev.context) mod.context = ev.context;
    if (ev.models) {
      mod.models = ev.models;
      mod.modelPrices = ev.prices;
      mod.nonZdrModels = ev.nonZdrModels;
    }
    const tool = ev.tool;
    switch (ev.event) {
      case 'heartbeat':
        if (ev.idle === true && mod.working) {
          mod.working = false;
          delete mod.waiting;
          mod.tools.clear();
        } else if (ev.idle === false) mod.working = true;
        break;
      case 'run_start':
        mod.working = true;
        break;
      case 'run_end':
        mod.working = false;
        delete mod.waiting;
        mod.tools.clear();
        break;
      case 'tool_running':
        if (tool) {
          mod.working = true;
          const activity = { ...describeTool(commandCodeTool(tool.name), tool.input), tool: tool.name };
          mod.tools.set(tool.id, activity);
          office.addActivity(id, { ...activity, id: `${id}:mod:${++this.modActivity}`, at: now }, true, { filler: true });
        }
        break;
      case 'tool_done':
        if (tool && mod.tools.delete(tool.id)) {
          let next: ActivityDescription = SPECIAL.think();
          for (const remaining of mod.tools.values()) next = remaining;
          office.addActivity(id, { ...next, id: `${id}:mod:${++this.modActivity}`, at: now }, true, { filler: true });
        }
        break;
      case 'permission_requested':
        mod.working = true;
        mod.waiting = tr('aprovar no terminal: {0}', [tool?.name ?? 'Command Code']);
        break;
      case 'permission_resolved':
        delete mod.waiting;
        break;
    }
    office.setStatus(id, mod.waiting ? 'waiting' : mod.working ? 'working' : 'idle', mod.waiting);
    this.applySummary(id);
    return true;
  }

  /** O mod disse que a sessão acabou (ou sumiu): o agente sai na hora e o arquivo só o traz de volta com escrita nova. */
  private end(id: string, now: number): void {
    this.mods.delete(id);
    this.trackers.delete(id);
    this.ended.set(id, now);
    this.opts.office.closeMain(id);
  }

  poll(): Promise<void> {
    if (this.scan && !this.scan.abort.signal.aborted) return this.scan.done;
    const abort = new AbortController();
    const done = this.pollFiles(abort.signal).finally(() => {
      if (this.scan?.abort === abort) this.scan = undefined;
    });
    this.scan = { abort, done };
    return done;
  }

  private async pollFiles(signal: AbortSignal): Promise<void> {
    const now = this.now();
    const seen = new Set<string>();
    const previous = new Map(this.trackers);
    for (const [id, at] of this.ended) if (now - at > PRESENT_MS) this.ended.delete(id);
    for (const account of this.entries) {
      this.errors.delete(account.id);
      try {
        for await (const file of discoverCommandCodeFiles(account.dir, signal)) {
          if (signal.aborted) return;
          const id = `commandcode:${file.id}`;
          const mod = this.mods.get(id);
          if (mod && mod.account !== account) continue;
          const endedAt = this.ended.get(id);
          if (endedAt !== undefined && file.mtimeMs <= endedAt) continue;
          if ((!mod && now - file.mtimeMs > PRESENT_MS) || seen.has(id)) continue;
          if (!isCommandCodeFile(account.dir, file.path)) continue;
          try {
            if (this.update(id, account, file, now)) {
              seen.add(id);
              this.ended.delete(id);
            }
          } catch (err) {
            log.warnOnce(`commandcode:${id}:${errMsg(err)}`, tr('Command Code: não foi possível ler a sessão {0} ({1}).', [file.id, errMsg(err)]));
          }
        }
      } catch (err) {
        if (!signal.aborted) this.errors.set(account.id, errMsg(err));
      }
      if (signal.aborted) return;
    }
    for (const [id, tracker] of previous) {
      if (seen.has(id) || this.trackers.get(id) !== tracker) continue;
      this.trackers.delete(id);
      if (!this.mods.has(id)) this.opts.office.closeMain(id);
    }
    const finishedAt = this.now();
    for (const [id, mod] of this.mods) {
      if (finishedAt - mod.at > COMMANDCODE_HEARTBEAT_LOST_MS) this.end(id, finishedAt);
    }
  }

  /** Título, estatísticas e tempos vêm do arquivo; modelo, raciocínio, contexto e lista de modelos, do mod (se houver). */
  private applySummary(id: string): void {
    const t = this.trackers.get(id);
    const mod = this.mods.get(id);
    const current = t?.state.current;
    this.opts.office.applyTranscript(id, {
      title: (t && readCommandCodeTitle(t.file.path)) ?? current?.title,
      model: mod?.model ?? current?.model,
      thinking: mod?.effort ?? current?.effort,
      models: mod?.models,
      modelPrices: mod?.modelPrices,
      nonZdrModels: mod?.nonZdrModels,
      context: mod?.context,
      stats: current?.stats ?? this.opts.office.get(id)?.stats ?? { toolCalls: 0, tokensIn: 0, tokensOut: 0, subagents: 0 },
      tasks: current?.tasks ?? [],
      lastAt: current?.lastAt,
    });
  }

  private update(id: string, account: AccountEntry, file: CommandCodeFile, now: number): boolean {
    const office = this.opts.office;
    let t = this.trackers.get(id);
    const mod = this.mods.get(id);
    const existing = t && t.file.path === file.path && t.file.ino === file.ino;
    if (!existing || !t) {
      const head = readCommandCodeHead(file);
      if (!head) return false;
      if (t || mod) office.moveMain(id, head.cwd);
      t = { account, file, tail: new FileTail(file.path), state: createCommandCodeState(head), more: true };
      this.trackers.set(id, t);
      if (!mod) office.addMain({ id, provider: this.provider, account: account.id, sessionId: file.id, cwd: head.cwd,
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
          if (feed && !mod && result.status) office.setStatus(id, result.status, undefined, t.state.current.lastAt);
          for (const activity of result.activities) {
            office.addActivity(id, activity, !mod || (feed && !mod.working && activity.finalReply === true), { feed });
          }
        }
        t.more = read.more;
        if (!read.more) break;
      }
      t.file = file;
    }
    const { lastAt, turnAt } = t.state.current;
    if (!mod) office.setStatus(id, turnAt === undefined ? 'idle' : 'working', undefined, lastAt);
    this.applySummary(id);
    return true;
  }
}
