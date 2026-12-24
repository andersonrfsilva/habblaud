import { lstatSync, realpathSync } from 'node:fs';
import { basename, dirname, isAbsolute, join, resolve } from 'node:path';
import { describeTool, maskSecrets, SPECIAL, type ActivityDescription } from '../../../shared/activity';
import { tr } from '../../../shared/i18n';
import type { AgentInfo, AgentStats, ContextUsage, SourceInfo } from '../../../shared/types';
import type { OmpSkill } from '../../../shared/omp-events';
import { COMMANDCODE_HEARTBEAT_LOST_MS, type CommandCodeEvent, type CommandCodeQueued } from '../../../shared/commandcode-events';
import type { AccountEntry, AccountsService } from '../../accounts/service';
import { errMsg, log } from '../../log';
import type { Office } from '../../model/office';
import type { AgentSource } from '../source';
import { FileTail } from '../tail';
import { COMMANDCODE_PROJECTS, detectCommandCodeAccounts } from './accounts';
import { discoverCommandCodeFiles, isCommandCodeFile, PRESENT_MS, readCommandCodeHead, readCommandCodeModel, readCommandCodeTitle, scanCommandCodeFiles, type CommandCodeFile } from './files';
import type { CommandCodeLive } from './live';
import { commandCodeMessage, commandCodeTool, createCommandCodeState, decode, stringOf, parseCommandCodeLine, type CommandCodeState } from './parser';
import { createCommandCodeTerminalParser } from './terminal';

export const SCAN_MS = 3_000;
const READ_ROUNDS = 8;
import type { CommandCodeSuggestRequest } from '../../../shared/commandcode-events';
import type { CommandCodeSettings } from './settings';
/** Pasta que nunca existe: caminho do transcript de uma sessão do mod antes do primeiro .jsonl. */
const PENDING_DIR = '.habblaud-sem-arquivo';

interface Options {
  accounts: AccountsService;
  office: Office;
  dirs: string[];
  now?: () => number;
  /** Chamada quando o mod manda a lista de modelos. */
  onCatalog?: (catalog: { models: string[]; nonZdrModels: string[] }) => void;
  /** Opção, limite do dia e bloqueio das sugestões; ausente = nunca pede sugestão. */
  suggestions?: Pick<CommandCodeSettings, 'suggestions' | 'takeSuggestion' | 'suggestionResult' | 'suggestionRequest' | 'setSuggestModels'>;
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
  pid?: number;
  pane?: string;
  stopNow?: true;
  skills?: OmpSkill[];
  commands?: OmpSkill[];
  /** Sugestões da próxima mensagem; somem quando um turno começa. */
  prediction?: string[];
  /** O pedido do último `suggest`: resposta de um modelo já trocado não vale. */
  asked?: string;
  /** Ausente = mod antigo, que não informa a fila. */
  queue?: CommandCodeQueued[];
  /** Conta escolhida sem arquivo da sessão: cede para a pasta em que ele aparecer. */
  provisional?: boolean;
  /** Subagentes abertos (id da chamada → id no escritório) e quantos começaram. */
  subs: Map<string, string>;
  started: number;
  /** Turno em andamento: é a chave da única atividade de falha dele. */
  turn: number;
  turnAt?: number;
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

const failureId = (id: string, mod: { turn: number }) => `${id}:failed:${mod.turn}`;

/** O arquivo não registra os subagentes: a contagem vem dos inícios que o mod viu. */
const withSubagents = (stats: AgentStats, started: number): AgentStats => (started > stats.subagents ? { ...stats, subagents: started } : stats);

/** Id da atividade de cada `tool_use` da linha → id pela chamada, o mesmo que o mod usa: ela não repete. */
function toolCallIds(id: string, line: string): Map<string, string> {
  const out = new Map<string, string>();
  const msg = commandCodeMessage(decode(line));
  for (const [i, block] of msg?.blocks.entries() ?? []) {
    const callId = block.type === 'tool_use' ? stringOf(block.id) : undefined;
    if (callId) out.set(`${id}:${msg!.id}:${i}`, `${id}:call:${callId}`);
  }
  return out;
}

/** Lê projetos do Command Code, sem executar o CLI, observar processos ou gravar nos projetos. */
export class CommandCodeSource implements AgentSource, CommandCodeLive {
  readonly provider = 'commandcode' as const;
  private readonly entries: readonly AccountEntry[];
  private readonly trackers = new Map<string, Tracker>();
  private readonly mods = new Map<string, ModSession>();
  /**
   * Sessões que saíram: o arquivo só as reabre com escrita nova. Do mod, `ended` (session_end) só volta com
   * session_start; `lost` (batimento perdido) volta com qualquer evento.
   */
  private readonly ended = new Map<string, { at: number; reason: 'ended' | 'lost' }>();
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

  /** Último modelo de uma conversa gravada, para retomá-la nele. */
  lastModelOf(sessionId: string): string | undefined {
    for (const { dir } of this.entries) {
      try {
        for (const file of scanCommandCodeFiles(dir, sessionId)) return readCommandCodeModel(file.path);
      } catch { /* Conta removida ou sem leitura. */ }
    }
  }
  /** Terminal de uma sessão com o mod, para agir nela pelo tmux. */
  terminalOf(agentId: string): { sessionId: string; pid: number; pane: string } | undefined {
    const mod = this.mods.get(agentId);
    if (!mod?.pid || !mod.pane) return undefined;
    return { sessionId: agentId.slice('commandcode:'.length), pid: mod.pid, pane: mod.pane };
  }

  /** Catálogo informado pelo mod da sessão viva; undefined = sem mod ou mod antigo. */
  skillsOf(agentId: string): readonly OmpSkill[] | undefined {
    if ((this.opts.office.get(agentId)?.status ?? 'offline') === 'offline') return undefined;
    return this.mods.get(agentId)?.skills;
  }

  /** A opção foi desligada. */
  clearPredictions(): void {
    for (const [id, mod] of this.mods) {
      if (!mod.prediction) continue;
      delete mod.prediction;
      this.applySummary(id);
    }
  }

  commandsOf(agentId: string): readonly OmpSkill[] | undefined {
    if ((this.opts.office.get(agentId)?.status ?? 'offline') === 'offline') return undefined;
    return this.mods.get(agentId)?.commands;
  }

  applyModEvent(ev: CommandCodeEvent): { ok: boolean; needsStart?: true; suggest?: true | CommandCodeSuggestRequest } {
    const sid = ev.sessionId;
    const id = `commandcode:${sid}`;
    const office = this.opts.office;
    const now = this.now();
    // O escritório fechou o agente (dispensa/troca) sem a fonte saber: a mesma conversa retomada entra de novo.
    if (ev.event === 'session_start' && (office.get(id)?.status ?? 'offline') === 'offline') {
      this.mods.delete(id);
      this.trackers.delete(id);
    }
    let mod = this.mods.get(id);
    const tracked = this.trackers.get(id);
    if (ev.event === 'session_end') {
      const gone = this.ended.get(id);
      if (mod || tracked) this.end(id, now, 'ended');
      else if (gone) gone.reason = 'ended';
      else return { ok: false };
      return { ok: true };
    }
    if (this.ended.get(id)?.reason === 'ended' && ev.event !== 'session_start') return { ok: true }; // evento atrasado de quem já saiu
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
        if (!found) return { ok: false };
        account = found;
      }
      const provisional = !account;
      account ??= this.entries[0];
      if (!account) return { ok: false };
      if (!tracked && file) {
        if (!this.update(id, account, file, now)) return { ok: false };
      } else if (!tracked) {
        if (!ev.cwd || !isAbsolute(ev.cwd)) return { ok: false };
        office.addMain({ id, provider: this.provider, account: account.id, sessionId: sid, cwd: ev.cwd,
          role: tr('Agente principal (Command Code)'), startedAt: now, status: 'idle', cast: ev.cast });
      }
      const status = office.get(id)?.status;
      mod = { account, at: now, working: status === 'working' || status === 'waiting', tools: new Map(), provisional, subs: new Map(), started: 0, turn: 0 };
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
      this.opts.onCatalog?.({ models: ev.models, nonZdrModels: ev.nonZdrModels ?? [] });
    }
    if (ev.skills) mod.skills = ev.skills;
    // Catálogo sem `commands` = mod antigo (recarregado por cima de um novo, inclusive).
    if (ev.skills) mod.commands = ev.commands;
    if (ev.queue) mod.queue = ev.queue.map((m) => ({ id: m.id, text: maskSecrets(m.text) }));
    if (ev.pid) mod.pid = ev.pid;
    if (ev.pane) mod.pane = ev.pane;
    if (ev.event === 'session_start' || ev.event === 'heartbeat') mod.stopNow = ev.stopNow;
    const tool = ev.tool;
    let readNow = false;
    let suggest: true | CommandCodeSuggestRequest | undefined;
    switch (ev.event) {
      case 'session_start':
      case 'heartbeat':
        if (ev.idle === true && (mod.working || ev.event === 'session_start')) {
          mod.working = false;
          delete mod.waiting;
          mod.tools.clear();
        } else if (ev.idle === false) mod.working = true;
        break;
      case 'run_start':
        mod.working = true;
        mod.turn++;
        mod.turnAt = now;
        break;
      case 'run_end': {
        mod.working = false;
        delete mod.waiting;
        // Antes do setStatus: é a atividade atual que diz ao escritório para não avisar "concluiu".
        const failure = ev.stopReason === 'interrupted' ? SPECIAL.interrupted()
          : ev.stopReason === 'run_error' ? SPECIAL.error(undefined, ev.error) : undefined;
        // Erro do modelo também vira linha no arquivo: os dois usam o mesmo id e sai uma entrada só.
        if (failure) office.addActivity(id, { ...failure, id: ev.stopReason === 'run_error' ? failureId(id, mod) : `${id}:mod:${++this.modActivity}`, at: now }, true, { replace: true });
        else readNow = true;
        for (const sub of mod.subs.values()) office.completeSub(sub, { notify: false });
        mod.subs.clear();
        const settings = this.opts.suggestions;
        if (ev.stopReason === 'end_turn' && !mod.queue?.length && settings?.takeSuggestion()) {
          suggest = settings.suggestionRequest();
          mod.asked = JSON.stringify(suggest);
        }
        break;
      }
      case 'prediction': {
        const settings = this.opts.suggestions;
        if (!settings?.suggestions || (mod.asked !== undefined && mod.asked !== JSON.stringify(settings.suggestionRequest()))) break;
        settings.suggestionResult(ev.blocked);
        mod.prediction = ev.predictions?.length ? ev.predictions.map((p) => maskSecrets(p)) : undefined;
        break;
      }
      case 'suggest_models':
        if (ev.suggestModels) this.opts.suggestions?.setSuggestModels(ev.suggestModels);
        break;
      case 'compaction': {
        const desc = ev.phase === 'start' ? SPECIAL.compact()
          : ev.phase === 'done' ? { ...SPECIAL.compact(), text: tr('Conversa compactada') }
          : SPECIAL.error('compact', ev.error);
        office.addActivity(id, { ...desc, id: `${id}:mod:${++this.modActivity}`, at: now }, true);
        break;
      }
      case 'subagent': {
        if (!ev.id) break;
        const known = mod.subs.get(ev.id);
        if (ev.phase === 'start' && !known) {
          const subId = `${id}:sub:${ev.id}`;
          if (!office.addSub({ id: subId, parentId: id, sessionId: sid, role: tr('Subagente (Command Code)'), agentType: ev.type, background: false, startedAt: now })) break;
          mod.subs.set(ev.id, subId);
          mod.started++;
        } else if (ev.phase === 'tool' && known && tool) {
          office.addActivity(known, { ...describeTool(commandCodeTool(tool.name), tool.input), tool: tool.name, id: `${known}:${tool.id}`, at: now }, true);
        } else if (ev.phase === 'stop' && known) {
          office.completeSub(known);
          mod.subs.delete(ev.id);
        }
        break;
      }
      case 'tool_running':
        if (tool) {
          mod.working = true;
          const activity = { ...describeTool(commandCodeTool(tool.name), tool.input), tool: tool.name };
          mod.tools.set(tool.id, activity);
          // `replace`: o arquivo pode ter trazido a chamada antes; ela volta a ser a atual sem repetir.
          office.addActivity(id, { ...activity, id: `${id}:call:${tool.id}`, at: now }, true, { filler: true, replace: true });
        }
        break;
      case 'tool_done':
        if (tool && mod.tools.delete(tool.id)) {
          const remaining = [...mod.tools].at(-1);
          const next: ActivityDescription = remaining?.[1] ?? SPECIAL.think();
          const activityId = remaining ? `${id}:call:${remaining[0]}` : `${id}:mod:${++this.modActivity}`;
          office.addActivity(id, { ...next, id: activityId, at: now }, true, { filler: true, replace: true });
        }
        break;
      case 'permission_requested':
        mod.working = true;
        mod.waiting = tool?.name === 'ask_user_question' ? tr('responder uma pergunta') : tr('aprovar no terminal: {0}', [tool?.name ?? 'Command Code']);
        break;
      case 'permission_resolved':
        delete mod.waiting;
        break;
    }
    if (mod.working) delete mod.prediction;
    office.setStatus(id, mod.waiting ? 'waiting' : mod.working ? 'working' : 'idle', mod.waiting);
    this.applySummary(id);
    if (readNow) this.readTail(id, sid, now);
    const result = suggest ? { ok: true, suggest } : { ok: true };
    return mod.models || ev.event === 'session_start' ? result : { ...result, needsStart: true };
  }

  /** Lê já o fim do turno, sem esperar a próxima varredura: é dele que sai o resumo do "concluiu". */
  private readTail(id: string, sid: string, now: number): void {
    const t = this.trackers.get(id);
    if (!t) return;
    const file = modTranscript(t.account, t.file.path, sid)?.file;
    try {
      if (file) this.update(id, t.account, file, now);
    } catch (err) {
      log.warnOnce(`${id}:${errMsg(err)}`, tr('Command Code: não foi possível ler a sessão {0} ({1}).', [sid, errMsg(err)]));
    }
  }

  /** O mod disse que a sessão acabou (ou sumiu): o agente sai na hora e o arquivo só o traz de volta com escrita nova. */
  private end(id: string, now: number, reason: 'ended' | 'lost'): void {
    this.mods.delete(id);
    this.trackers.delete(id);
    this.ended.set(id, { at: now, reason });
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
    for (const [id, { at }] of this.ended) if (now - at > PRESENT_MS) this.ended.delete(id);
    for (const account of this.entries) {
      this.errors.delete(account.id);
      try {
        for await (const file of discoverCommandCodeFiles(account.dir, signal)) {
          if (signal.aborted) return;
          const id = `commandcode:${file.id}`;
          const mod = this.mods.get(id);
          if (mod && mod.account !== account && !mod.provisional) continue;
          const endedAt = this.ended.get(id)?.at;
          if (endedAt !== undefined && file.mtimeMs <= endedAt) continue;
          if ((!mod && now - file.mtimeMs > PRESENT_MS) || seen.has(id)) continue;
          if (!isCommandCodeFile(account.dir, file.path)) continue;
          if (mod) {
            if (mod.account !== account) this.opts.office.setAccount(id, account.id);
            mod.account = account;
            mod.provisional = false;
          }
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
      if (finishedAt - mod.at > COMMANDCODE_HEARTBEAT_LOST_MS) this.end(id, finishedAt, 'lost');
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
      stopNow: mod?.stopNow,
      skillsAvailable: mod?.skills ? true : undefined,
      queuedMessages: mod?.queue,
      prediction: mod?.prediction,
      context: mod?.context,
      stats: withSubagents(current?.stats ?? this.opts.office.get(id)?.stats ?? { toolCalls: 0, tokensIn: 0, tokensOut: 0, subagents: 0 }, mod?.started ?? 0),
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
          const calls = toolCallIds(id, line);
          for (const found of result.activities) {
            // Com o mod, o fim do turno já saiu pelo evento.
            if (feed && mod?.turnAt !== undefined && found.kind === 'done' && !found.error && found.at >= mod.turnAt) continue;
            const callId = calls.get(found.id);
            let activity = callId ? { ...found, id: callId } : found;
            if (mod?.turnAt !== undefined && found.kind === 'done' && found.error && found.at >= mod.turnAt) activity = { ...found, id: failureId(id, mod) };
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
