import { randomUUID } from 'node:crypto';
import { mkdirSync, writeFileSync } from 'node:fs';
import { isAbsolute, join, resolve, sep } from 'node:path';
import { CAST_IDLE_MINUTES, COMMANDCODE_MODEL, NEW_CAST_PREFIX, OMP_EDITABLE_ROLES, OMP_PRESET_NAME, type AgentInfo, type CastJob, type CastJobInfo, type CastMember, type CommandCodeTerminal, type OmpPreset, type OmpRoles } from '../../shared/types';
import { tr } from '../../shared/i18n';
import { HOST_PRESENCE_MS, KEEP_MS, PROMPT_MAX, QUEUED_TIMEOUT_MS, SENT_TIMEOUT_MS } from '../spawn/spawn';
import { normalizeCwd } from '../model/rooms';
import { ZeroClawCast, type ZeroClawCatalog, type ZeroClawCastJob } from './zeroclaw';
import type { ConnectorEvent } from '../sources/zeroclaw/connector';
import { COMMANDCODE_SESSION_ID } from '../sources/commandcode/parser';

type Entry = ({ runtime: 'host'; job: CastJob } | { runtime: 'zeroclaw'; job: ZeroClawCastJob }) & {
  info: CastJobInfo; at: number; started: number; delivering?: boolean; opening?: boolean;
  /** Agente cujo terminal esta abertura substitui. */
  replaced?: string;
};
interface Options {
  dataDir: string;
  member(id: string): CastMember | undefined;
  agents(): AgentInfo[];
  account(id?: string): string | undefined;
  changed(): void;
  idle?(agent: AgentInfo): void;
  now?: () => number;
  /** Máximo de personagens abertos ao mesmo tempo (as "salas" de um tenant); ausente = sem limite. */
  max?: number;
  /** Pasta das conversas novas no host (HABBLAUD_CAST_FOLDER); ausente = a pasta pessoal do host. */
  folder?: string;
  zeroclaw?: ZeroClawCast;
  commandcode?: boolean;
  /** Retenção zero do Command Code (CommandCodeSettings), lida ao enfileirar cada sessão nova ou retomada. */
  commandcodeZdr?: () => boolean;
  /** Modelos do Command Code que não aceitam retenção zero (último catálogo). */
  commandcodeNonZdr?: () => readonly string[];
  /** Terminal tmux de um agente do Command Code, informado pelo mod. */
  terminalOf?(agentId: string): CommandCodeTerminal | undefined;
  /** Último modelo de uma conversa do Command Code, para retomá-la nele. */
  commandcodeModelOf?(session: string): string | undefined;
  /** O terminal do agente foi encerrado numa substituição: libera o personagem. */
  replaced?(agentId: string): void;
}

export class CastLauncher {
  private readonly entries = new Map<string, Entry>();
  private readonly opened = new Map<string, number | string>();
  private observingZeroClaw = false;
  private readonly cleaningZeroClaw = new Set<string>();
  private hostSeen = -Infinity;
  private readonly now: () => number;
  constructor(private readonly opts: Options) { this.now = opts.now ?? Date.now; }
  available(): boolean { return this.opts.zeroclaw ? this.opts.zeroclaw.available() : this.hostAvailable(); }
  private hostAvailable(): boolean { return this.now() - this.hostSeen <= HOST_PRESENCE_MS; }
  models(): (ZeroClawCatalog & { provider: 'zeroclaw' }) | { provider: 'omp'; models: []; named?: never } {
    return this.opts.zeroclaw?.models() ?? { provider: 'omp', models: [] };
  }
  namedAliases(): string[] { return this.opts.zeroclaw?.models().named?.map((entry) => entry.alias) ?? []; }
  isOpened(cast: string): boolean { this.syncZeroClaw(); return this.opened.has(cast); }
  isClosing(sessionId: string): boolean {
    return this.cleaningZeroClaw.has(sessionId) || [...this.entries.values()].some((e) =>
      e.runtime === 'zeroclaw' && e.job.session.sessionId === sessionId && e.job.op === 'stop'
      && ['queued', 'sent', 'waiting'].includes(e.info.status));
  }
  state(cast: string): 'calling' | 'dismissing' | undefined {
    const active = [...this.entries.values()].find((e) => e.job.cast === cast && (e.info.status === 'queued' || e.info.status === 'sent' || e.info.status === 'waiting'));
    return active ? active.job.op === 'start' ? 'calling' : 'dismissing' : undefined;
  }
  jobs(): CastJobInfo[] { return [...this.entries.values()].map((e) => ({ ...e.info })); }
  start(id: string, raw: unknown): { job: CastJobInfo } | { status: number; error: string } {
    const member = this.opts.member(id);
    const body = raw && typeof raw === 'object' ? raw as Record<string, unknown> : {};
    if (!member || member.kind !== 'main' || (member.agent !== undefined && (!this.opts.zeroclaw || !this.namedAliases().includes(member.agent))) || (body.mode !== 'new' && body.mode !== 'resume') || (body.mode === 'new' && body.session !== undefined) || (member.agent === undefined && !validModel(body, this.opts.zeroclaw)) || (body.prompt !== undefined && (typeof body.prompt !== 'string' || body.prompt.length > PROMPT_MAX || /^\s*-/.test(body.prompt))) || (member.agent === undefined && member.model !== undefined && member.model.startsWith('-'))) return { status: 422, error: tr('pedido inválido') };
    if (this.state(id) || this.opts.agents().some((a) => a.cast === id && a.status !== 'offline' && a.status !== 'done')) return { status: 409, error: tr('personagem ocupado') };
    const limit = this.limitError();
    if (limit) return limit;
    if (this.isOpened(id)) return { status: 409, error: tr('personagem ocupado') };
    // Nova sessão: sempre na pasta padrão (HABBLAUD_CAST_FOLDER, ou a pessoal; o `room` de clientes antigos é ignorado).
    // Retomar: `session` escolhida no histórico (pode ser de outro agente) vem com a pasta dela; sem ela, a conversa
    // mais recente do personagem (a última chave de `last`).
    let room: string | undefined;
    let resume: string | undefined;
    if (body.mode === 'resume') {
      if (body.session !== undefined) {
        if (typeof body.session !== 'string') return { status: 422, error: tr('pedido inválido') };
        room = resumeRoom(body.room);
        if (!room) return { status: 422, error: tr('informe a pasta do projeto (caminho absoluto)') };
        resume = body.session;
      } else {
        [room, resume] = Object.entries(member.last ?? {}).at(-1) ?? [];
        if (!room) return { status: 422, error: tr('personagem sem conversa anterior') };
      }
    }
    // A conversa volta no CLI em que aconteceu: a escolhida diz qual; a última lembra em `lastRuntime`.
    const commandcode = body.runtime === 'commandcode'
      || (body.mode === 'resume' && body.session === undefined && member.lastRuntime?.[room!] === 'commandcode');
    if (body.runtime !== undefined && (body.runtime !== 'commandcode' || body.session === undefined || body.account !== undefined)) return { status: 422, error: tr('pedido inválido') };
    if (commandcode) {
      if (!this.opts.commandcode || this.opts.zeroclaw || member.agent !== undefined || !COMMANDCODE_SESSION_ID.test(resume!)) return { status: 422, error: tr('pedido inválido') };
      if (!this.hostAvailable()) return { status: 503, error: tr('auxiliar do host desligado (npm run codex:bridge)') };
      const saved = this.writeInstructions(id, member.instructions);
      if ('error' in saved) return saved;
      return { job: this.enqueue({ id: randomUUID(), op: 'start', cast: id, folder: room!, resume, ...saved, ...(body.prompt ? { prompt: body.prompt as string } : {}), ...this.commandcodeOpening(room!, resume) }) };
    }
    if (body.mode === 'resume' && !/^[0-9a-f][0-9a-f-]{7,199}$/i.test(resume!)) return { status: 422, error: tr('pedido inválido') };
    // ZeroClaw: `model` do pedido vale só nesta conversa nova; retomar segue o modelo em que a conversa começou.
    if (this.opts.zeroclaw) return this.startZeroClaw({ cast: id, name: member.name, room, agent: member.agent,
      model: member.agent || resume ? undefined : (body.model as string | undefined) ?? member.model,
      resume, instructions: member.agent === undefined && body.mode === 'new' ? member.instructions : undefined, prompt: body.prompt as string | undefined, account: body.account });
    if (!this.available()) return { status: 503, error: tr('auxiliar do host desligado (npm run codex:bridge)') };
    // A conversa mora na conta em que foi gravada: `account` do histórico vence a do personagem.
    if (body.account !== undefined && typeof body.account !== 'string') return { status: 422, error: tr('pedido inválido') };
    const agentDir = this.opts.account((body.account as string | undefined) ?? member.account);
    if (!agentDir) return { status: 422, error: tr('conta não encontrada') };
    const saved = this.writeInstructions(id, member.instructions);
    if ('error' in saved) return saved;
    const folder = room ?? this.opts.folder;
    const job: CastJob = { id: randomUUID(), op: 'start', cast: id, ...(folder ? { folder } : {}), agentDir, ...(member.model ? { model: member.model } : {}), ...saved, ...(resume ? { resume } : {}), ...(body.prompt ? { prompt: body.prompt as string } : {}) };
    return { job: this.enqueue(job) };
  }
  /**
   * "Novo": agente fora do elenco, na pasta padrão configurada ou pessoal. O escritório sorteia nome e visual (como numa sessão aberta à mão);
   * o id `novo-…` só serve para acompanhar a chamada, dispensar e encerrar por ociosidade como um personagem.
   * Com `session`, retoma essa conversa do histórico na pasta dela (`room`).
   */
  startNew(raw: unknown): { job: CastJobInfo } | { status: number; error: string } {
    const body = raw && typeof raw === 'object' ? raw as Record<string, unknown> : {};
    const commandcode = body.runtime === 'commandcode';
    if ((body.runtime !== undefined && !commandcode)
      || (commandcode && (!this.opts.commandcode || body.account !== undefined))
      || (!commandcode && ((body.account !== undefined && typeof body.account !== 'string') || !validModel(body, this.opts.zeroclaw)))
      || (commandcode && body.model !== undefined && (typeof body.model !== 'string' || !COMMANDCODE_MODEL.test(body.model) || body.session !== undefined))
      || (body.replace !== undefined && (!commandcode || typeof body.replace !== 'string' || body.session !== undefined || body.cast !== undefined))
      || (body.prompt !== undefined && (typeof body.prompt !== 'string' || body.prompt.length > PROMPT_MAX || /^\s*-/.test(body.prompt)))) return { status: 422, error: tr('pedido inválido') };
    if (body.session !== undefined && (typeof body.session !== 'string' || !(commandcode ? COMMANDCODE_SESSION_ID : /^[0-9a-f][0-9a-f-]{7,199}$/i).test(body.session))) return { status: 422, error: tr('pedido inválido') };
    if (commandcode && typeof body.model === 'string' && this.opts.commandcodeZdr?.() && this.opts.commandcodeNonZdr?.().includes(body.model)) {
      return { status: 422, error: tr('este modelo não aceita retenção zero: escolha outro ou desligue a ZDR') };
    }
    if (typeof body.replace === 'string') return this.replaceCommandCode(body.replace, body.model as string | undefined, body.prompt as string | undefined);
    const chosen = body.cast;
    if (chosen !== undefined) {
      if (!commandcode || typeof chosen !== 'string' || !/^[a-z0-9-]{1,40}$/.test(chosen) || this.opts.member(chosen)?.kind !== 'main') return { status: 422, error: tr('pedido inválido') };
      if (this.state(chosen) || this.opts.agents().some((a) => a.cast === chosen && a.status !== 'offline' && a.status !== 'done') || this.isOpened(chosen)) return { status: 409, error: tr('personagem ocupado') };
    }
    const limit = this.limitError();
    if (limit) return limit;
    const room = body.session === undefined ? undefined : resumeRoom(body.room);
    if (body.session !== undefined && !room) return { status: 422, error: tr('informe a pasta do projeto (caminho absoluto)') };
    if (!commandcode && this.opts.zeroclaw) return this.startZeroClaw({ cast: `${NEW_CAST_PREFIX}${randomUUID().slice(0, 8)}`,
      name: 'Novo', room, model: body.model as string | undefined, resume: body.session as string | undefined, prompt: body.prompt as string | undefined, account: body.account });
    if (!this.hostAvailable()) return { status: 503, error: tr('auxiliar do host desligado (npm run codex:bridge)') };
    const cast = chosen ?? `${NEW_CAST_PREFIX}${randomUUID().slice(0, 8)}`;
    const folder = room ?? this.opts.folder;
    const job = { id: randomUUID(), op: 'start' as const, cast, ...(folder ? { folder } : {}), ...(body.session ? { resume: body.session as string } : {}), ...(body.prompt ? { prompt: body.prompt as string } : {}) };
    if (commandcode) {
      // "Novo" não é personagem: sem instruções.
      const saved = this.writeInstructions(cast, chosen === undefined ? undefined : this.opts.member(cast)?.instructions);
      if ('error' in saved) return saved;
      return { job: this.enqueue({ ...job, ...saved, ...this.commandcodeOpening(folder, body.session as string | undefined), ...(body.model ? { model: body.model as string } : {}) }) };
    }
    const agentDir = this.opts.account(body.account as string | undefined);
    if (!agentDir) return { status: 422, error: tr('conta não encontrada') };
    return { job: this.enqueue({ ...job, agentDir }) };
  }
  /** Parte do pedido de abertura que é só do Command Code. `trust`: o cmd só pula a pergunta de confiança dentro da
   * pasta do elenco (HABBLAUD_CAST_FOLDER, escolhida por quem administra o host); fora dela, a pasta precisa ter sido
   * confiada antes, no terminal. */
  private commandcodeOpening(folder: string | undefined, resume?: string): { runtime: 'commandcode'; zdr: boolean; trust: boolean; model?: string } {
    const zdr = this.opts.commandcodeZdr?.() ?? false;
    const last = resume && this.opts.commandcodeModelOf?.(resume);
    const model = last && COMMANDCODE_MODEL.test(last) && !(zdr && this.opts.commandcodeNonZdr?.().includes(last)) ? last : undefined;
    return { runtime: 'commandcode', zdr, trust: insideFolder(folder, this.opts.folder), ...(model ? { model } : {}) };
  }

  /** Conversa nova no mesmo contato: o auxiliar confere o terminal, encerra e abre outro com o mesmo cast e pasta. */
  private replaceCommandCode(agentId: string, model: string | undefined, prompt: string | undefined): { job: CastJobInfo } | { status: number; error: string } {
    const agent = this.opts.agents().find((a) => a.id === agentId);
    if (agent?.provider !== 'commandcode' || agent.kind !== 'main') return { status: 409, error: tr('só dá para substituir a conversa principal de um agente do Command Code') };
    const cast = agent.cast;
    if (!cast || typeof this.opened.get(cast) !== 'number') return { status: 409, error: tr('o Habblaud não abriu o terminal deste agente') };
    if (agent.status !== 'idle' || this.state(cast)) return { status: 409, error: tr('personagem ocupado') };
    const terminal = this.opts.terminalOf?.(agentId);
    if (!terminal) return { status: 409, error: tr('terminal do agente desconhecido (rode npm run commandcode:install e abra a conversa de novo)') };
    // A fonte do Command Code não preenche `cwd`: a sala é a pasta da sessão.
    const folder = resumeRoom(agent.cwd ?? agent.roomId);
    if (!folder) return { status: 409, error: tr('pasta do projeto desconhecida') };
    if (!this.hostAvailable()) return { status: 503, error: tr('auxiliar do host desligado (npm run codex:bridge)') };
    const saved = this.writeInstructions(cast, this.opts.member(cast)?.instructions);
    if ('error' in saved) return saved;
    return { job: this.enqueue({
      id: randomUUID(), op: 'start', cast, folder, ...saved, ...(model ? { model } : {}), ...(prompt ? { prompt } : {}),
      ...this.commandcodeOpening(folder), replace: { pid: terminal.pid, pane: terminal.pane },
    }, agentId) };
  }

  /** Grava as instruções do personagem no arquivo que o CLI lê na abertura; sem texto, não há arquivo. */
  private writeInstructions(id: string, instructions: string | undefined): { instructionsFile?: string } | { status: number; error: string } {
    if (!instructions) return {};
    try {
      const dir = join(this.opts.dataDir, 'cast');
      mkdirSync(dir, { recursive: true, mode: 0o700 });
      const instructionsFile = join(dir, `${id}.md`);
      writeFileSync(instructionsFile, instructions, { mode: 0o600 });
      return { instructionsFile };
    } catch { return { status: 500, error: tr('não foi possível gravar as instruções') }; }
  }

  private limitError(): { status: number; error: string } | undefined {
    if (this.opts.max === undefined || this.openCount() < this.opts.max) return undefined;
    return { status: 409, error: this.opts.max === 1 ? tr('só 1 personagem trabalha por vez: dispense o atual antes de chamar outro') : tr('limite de {0} personagens trabalhando ao mesmo tempo: dispense um antes de chamar outro', [this.opts.max]) };
  }
  dismiss(agent: AgentInfo | undefined): { job: CastJobInfo } | { status: number; error: string } {
    this.syncZeroClaw();
    if (!agent?.cast || !this.opened.has(agent.cast) || agent.kind !== 'main') return { status: 404, error: tr('agente não encontrado') };
    const active = this.state(agent.cast);
    if (active) return { status: 409, error: tr('personagem ocupado') };
    if (agent.provider === 'commandcode' && typeof this.opened.get(agent.cast) === 'number') {
      const terminal = this.opts.terminalOf?.(agent.id);
      return { job: this.enqueue({ id: randomUUID(), op: 'stop', cast: agent.cast, runtime: 'commandcode', ...(terminal ? { pid: terminal.pid, pane: terminal.pane } : {}) }) };
    }
    if (this.opts.zeroclaw) {
      const sessionId = this.opened.get(agent.cast);
      const session = typeof sessionId === 'string' ? this.opts.zeroclaw.session(sessionId) : undefined;
      if (!session || sessionId !== agent.sessionId || agent.provider !== 'zeroclaw') return { status: 404, error: tr('agente não encontrado') };
      if (this.isClosing(session.sessionId)) return { status: 409, error: tr('personagem ocupado') };
      return { job: this.enqueueZeroClaw({ id: randomUUID(), op: 'stop', cast: agent.cast, session }) };
    }
    return { job: this.enqueue({ id: randomUUID(), op: 'stop', cast: agent.cast }) };
  }
  /** Modelos dos papéis editáveis da conta padrão, como o auxiliar leu por último (`omp config get modelRoles`). */
  roles(): { roles?: Partial<Record<string, string>>; presets?: Record<string, OmpPreset>; pending: boolean } {
    const pending = [...this.entries.values()].some((e) => (e.job.op === 'roles' || e.job.op === 'preset') && (e.info.status === 'queued' || e.info.status === 'sent'));
    return { ...(this.lastRoles ? { roles: { ...this.lastRoles } } : {}), ...(this.lastPresets ? { presets: structuredClone(this.lastPresets) } : {}), pending };
  }
  /** Pasta da conta padrão: o auxiliar lê dela os papéis que manda a cada rodada. */
  rolesDir(): string | undefined { return this.opts.zeroclaw ? undefined : this.opts.account(undefined); }
  /** Troca papéis (`{roles: {task: "prov/modelo:nível", plan: null}}`): o auxiliar grava com `omp config set modelRoles`. */
  setRoles(raw: unknown): { job: CastJobInfo } | { status: number; error: string } {
    if (this.opts.zeroclaw) return { status: 422, error: 'ZeroClaw não oferece papéis OMP' };
    const body = raw && typeof raw === 'object' ? raw as Record<string, unknown> : {};
    // `{preset: {action, name}}`: aplica, salva os papéis atuais ou apaga um preset (modelPresets do omp).
    if ('preset' in body) {
      const p = body.preset && typeof body.preset === 'object' ? body.preset as Record<string, unknown> : {};
      if ((p.action !== 'apply' && p.action !== 'save' && p.action !== 'delete') || typeof p.name !== 'string' || !OMP_PRESET_NAME.test(p.name)) return { status: 422, error: tr('pedido inválido') };
      if (!this.available()) return { status: 503, error: tr('auxiliar do host desligado (npm run codex:bridge)') };
      const dir = this.rolesDir();
      if (!dir) return { status: 422, error: tr('conta não encontrada') };
      return { job: this.enqueue({ id: randomUUID(), op: 'preset', cast: '', agentDir: dir, action: p.action, name: p.name }) };
    }
    const input = body.roles && typeof body.roles === 'object' && !Array.isArray(body.roles) ? body.roles as Record<string, unknown> : undefined;
    const roles: OmpRoles = {};
    for (const [role, value] of Object.entries(input ?? {})) {
      if (!(OMP_EDITABLE_ROLES as readonly string[]).includes(role) || (value !== null && (typeof value !== 'string' || !ROLE_VALUE.test(value)))) return { status: 422, error: tr('pedido inválido') };
      roles[role as keyof OmpRoles] = value as string | null;
    }
    if (!Object.keys(roles).length) return { status: 422, error: tr('pedido inválido') };
    if (!this.available()) return { status: 503, error: tr('auxiliar do host desligado (npm run codex:bridge)') };
    const agentDir = this.rolesDir();
    if (!agentDir) return { status: 422, error: tr('conta não encontrada') };
    return { job: this.enqueue({ id: randomUUID(), op: 'roles', cast: '', agentDir, roles }) };
  }
  private lastRoles: Partial<Record<string, string>> | undefined;
  private lastPresets: Record<string, OmpPreset> | undefined;
  /** Abertos agora pelo Habblaud (sessão hb-* ou chamada em andamento); quem já está sendo dispensado não conta. */
  private openCount(): number {
    this.syncZeroClaw();
    const casts = new Set([...this.opened.keys()].filter((c) => this.opts.zeroclaw || this.state(c) !== 'dismissing'));
    for (const e of this.entries.values()) if (e.job.op === 'start' && (e.info.status === 'queued' || e.info.status === 'sent' || e.info.status === 'waiting')) casts.add(e.job.cast);
    return casts.size;
  }
  private enqueue(job: CastJob, replaced?: string): CastJobInfo {
    const now = this.now();
    const info: CastJobInfo = { id: job.id, cast: job.cast, op: job.op, status: 'queued', ...('runtime' in job && job.runtime ? { runtime: job.runtime } : {}) };
    this.entries.set(job.id, { runtime: 'host', job, info, at: now, started: now, ...(replaced ? { replaced } : {}) });
    this.opts.changed();
    return { ...info };
  }
  private startZeroClaw(input: Parameters<ZeroClawCast['prepare']>[0]): { job: CastJobInfo } | { status: number; error: string } {
    this.syncZeroClaw();
    if (!this.available()) return { status: 503, error: 'ZeroClaw está indisponível' };
    try {
      const request = this.opts.zeroclaw!.prepare(input);
      if (this.cleaningZeroClaw.has(request.session.sessionId) || [...this.entries.values()].some((entry) =>
        entry.runtime === 'zeroclaw' && entry.job.session.sessionId === request.session.sessionId
        && (entry.opening || ['queued', 'sent', 'waiting'].includes(entry.info.status)))) return { status: 409, error: tr('personagem ocupado') };
      return { job: this.enqueueZeroClaw({ ...request, id: randomUUID(), op: 'start', cast: input.cast }) };
    } catch (error) { return { status: 422, error: error instanceof Error ? error.message : 'Pedido ZeroClaw inválido' }; }
  }
  private enqueueZeroClaw(job: ZeroClawCastJob): CastJobInfo {
    const now = this.now();
    const info: CastJobInfo = { id: job.id, cast: job.cast, op: job.op, status: 'queued' };
    const entry: Entry = { runtime: 'zeroclaw', job, info, at: now, started: now };
    this.entries.set(job.id, entry);
    this.opts.changed();
    // Reservation and dismissal lock exist before any asynchronous operation.
    void Promise.resolve().then(async () => {
      if (entry.info.status === 'failed') return;
      entry.info.status = 'sent'; entry.at = this.now(); this.opts.changed();
      if (job.op === 'stop') {
        await this.opts.zeroclaw!.dismiss(job.session.sessionId);
        entry.info.status = 'done'; entry.at = this.now(); this.opts.changed();
        return;
      }
      entry.opening = true;
      try { await this.opts.zeroclaw!.open(job.session); }
      finally { entry.opening = false; }
      if (['failed'].includes(entry.info.status)) {
        await this.cleanupZeroClaw(entry);
        return;
      }
      entry.info.status = 'waiting'; entry.at = this.now(); this.opts.changed();
      this.finishZeroClawStart(entry);
    }).catch((error: unknown) => this.failZeroClaw(entry, error instanceof Error ? error.message : 'Falha ao operar a sessão ZeroClaw'));
    return { ...info };
  }
  private finishZeroClawStart(entry: Entry): void {
    if (entry.runtime !== 'zeroclaw' || entry.job.op !== 'start' || entry.info.status !== 'waiting' || entry.delivering) return;
    if (this.now() - entry.started >= 60_000) {
      this.failZeroClaw(entry, 'ZeroClaw não confirmou a sessão dentro do prazo');
      return;
    }
    const agent = this.opts.agents().find((a) => a.provider === 'zeroclaw' && a.kind === 'main'
      && a.sessionId === entry.job.session.sessionId && a.cast === entry.job.cast && a.status !== 'offline' && a.status !== 'done');
    if (!agent) return;
    entry.delivering = true;
    try {
      this.opts.zeroclaw!.deliver(entry.job, agent.id);
      entry.info.status = 'done'; entry.at = this.now(); this.opts.changed();
    } catch (error) { this.failZeroClaw(entry, error instanceof Error ? error.message : 'ZeroClaw não recebeu o pedido inicial'); }
  }
  private failZeroClaw(entry: Entry, error: string): void {
    if (entry.runtime !== 'zeroclaw') return;
    entry.info.status = 'failed'; entry.info.error = error.slice(0, 300); entry.at = this.now(); this.opts.changed();
    if (entry.job.op === 'start') void this.cleanupZeroClaw(entry);
  }
  private async cleanupZeroClaw(entry: Entry): Promise<void> {
    if (entry.runtime !== 'zeroclaw') return;
    const id = entry.job.session.sessionId;
    if (this.cleaningZeroClaw.has(id)) return;
    this.cleaningZeroClaw.add(id);
    try { await this.opts.zeroclaw!.dismiss(id); }
    catch (error) {
      entry.info.error = `${entry.info.error ?? 'Falha ZeroClaw'}; ${error instanceof Error ? error.message : 'falha ao fechar a sessão'}`.slice(0, 300);
      this.opts.changed();
    } finally { this.cleaningZeroClaw.delete(id); }
  }
  private syncZeroClaw(): void {
    const runtime = this.opts.zeroclaw;
    if (!runtime) return;
    if (!this.observingZeroClaw) this.observingZeroClaw = runtime.observe((event) => this.zeroClawEvent(event));
    for (const session of runtime.openSessions()) {
      if (!session.cast) continue;
      const failed = [...this.entries.values()].some((e) => e.runtime === 'zeroclaw'
        && e.job.op === 'start' && e.job.session.sessionId === session.sessionId && e.info.status === 'failed');
      // Keep failed attempts reserved until cleanup confirms close, but never replace a newer session.
      if ((!failed || !this.opened.has(session.cast)) && this.opened.get(session.cast) !== session.sessionId) {
        this.opened.set(session.cast, session.sessionId); this.opts.changed();
      }
    }
  }
  private zeroClawEvent(event: ConnectorEvent): void {
    if (event.type === 'session-open' && event.descriptor.cast) {
      const failed = [...this.entries.values()].find((e) => e.runtime === 'zeroclaw'
        && e.job.op === 'start' && e.job.session.sessionId === event.sessionId && e.info.status === 'failed');
      if (failed) { void this.cleanupZeroClaw(failed); return; }
      this.opened.set(event.descriptor.cast, event.sessionId); this.opts.changed();
    }
    if (event.type === 'session-close' && event.intentional && !event.replacement) {
      for (const [cast, id] of this.opened) if (id === event.sessionId) this.opened.delete(cast);
      this.opts.changed();
    }
  }
  /** `raw.open`: personagens com sessão `hb-<id>` aberta no host (o auxiliar manda a cada rodada). Reconstrói quem pode
   * ser dispensado depois de o servidor reiniciar, e esquece quem fechou a sessão por fora. */
  poll(raw?: unknown): CastJob[] {
    if (this.opts.zeroclaw && !this.opts.commandcode) return [];
    this.hostSeen = this.now();
    const reported = raw && typeof raw === 'object' && 'roles' in raw && raw.roles && typeof raw.roles === 'object' ? raw.roles as Record<string, unknown> : undefined;
    if (reported) {
      const roles = Object.fromEntries(OMP_EDITABLE_ROLES.flatMap((r) => typeof reported[r] === 'string' && ROLE_VALUE.test(reported[r]) ? [[r, reported[r]]] : []));
      if (JSON.stringify(roles) !== JSON.stringify(this.lastRoles)) { this.lastRoles = roles; this.opts.changed(); }
    }
    const reportedPresets = raw && typeof raw === 'object' && 'presets' in raw && raw.presets && typeof raw.presets === 'object' ? raw.presets as Record<string, unknown> : undefined;
    if (reportedPresets) {
      const presets: Record<string, OmpPreset> = {};
      for (const [name, value] of Object.entries(reportedPresets)) {
        const v = value && typeof value === 'object' ? value as Record<string, unknown> : undefined;
        const roles = v?.modelRoles && typeof v.modelRoles === 'object' ? v.modelRoles as Record<string, unknown> : undefined;
        if (!OMP_PRESET_NAME.test(name) || !roles) continue;
        const modelRoles = Object.fromEntries(OMP_EDITABLE_ROLES.flatMap((r) => typeof roles[r] === 'string' && ROLE_VALUE.test(roles[r]) ? [[r, roles[r]]] : []));
        presets[name] = typeof v?.defaultThinkingLevel === 'string' && /^[a-z]{1,20}$/.test(v.defaultThinkingLevel) ? { modelRoles, defaultThinkingLevel: v.defaultThinkingLevel } : { modelRoles };
      }
      if (JSON.stringify(presets) !== JSON.stringify(this.lastPresets)) { this.lastPresets = presets; this.opts.changed(); }
    }
    const open = raw && typeof raw === 'object' && 'open' in raw && Array.isArray(raw.open) ? raw.open.filter((c): c is string => typeof c === 'string' && /^[a-z0-9-]{1,40}$/.test(c)) : undefined;
    if (open) {
      let changed = false;
      for (const cast of open) if (!this.opened.has(cast) && (this.opts.member(cast) || cast.startsWith(NEW_CAST_PREFIX))) { this.opened.set(cast, this.now()); changed = true; }
      for (const [cast, session] of this.opened) if (typeof session === 'number' && !open.includes(cast) && !this.state(cast)) { this.opened.delete(cast); changed = true; }
      if (changed) this.opts.changed();
    }
    const jobs: CastJob[] = [];
    for (const e of this.entries.values()) if (e.runtime === 'host' && e.info.status === 'queued') { e.info.status = 'sent'; e.at = this.now(); jobs.push(e.job); }
    if (jobs.length) this.opts.changed();
    return jobs;
  }
  ack(raw: unknown): void {
    if (this.opts.zeroclaw && !this.opts.commandcode) return;
    this.hostSeen = this.now();
    const results = raw && typeof raw === 'object' && 'results' in raw && Array.isArray(raw.results) ? raw.results : [];
    for (const result of results) {
      const r = result && typeof result === 'object' ? result as Record<string, unknown> : {};
      const e = typeof r.id === 'string' ? this.entries.get(r.id) : undefined;
      if (!e || e.runtime !== 'host' || e.info.status !== 'sent') continue;
      // O Command Code não emite SessionEnd; para dispensá-lo, a confirmação do tmux basta.
      const commandcodeStopped = e.job.op === 'stop' && e.job.runtime === 'commandcode';
      e.info.status = r.ok === true ? (e.job.op === 'roles' || e.job.op === 'preset' || commandcodeStopped ? 'done' : 'waiting') : 'failed';
      if (r.ok !== true) e.info.error = typeof r.error === 'string' ? r.error.slice(0, 300) : tr('o auxiliar não abriu a sessão');
      e.at = this.now();
      if (r.ok === true && e.job.op === 'start') this.opened.set(e.job.cast, this.now());
      // Antes de a conversa nova aparecer: a antiga precisa soltar o personagem (o cmd não avisa ao ser morto).
      if (r.ok === true && e.replaced) this.opts.replaced?.(e.replaced);
      if (r.ok === true && commandcodeStopped) this.opened.delete(e.job.cast);
      // O auxiliar só relê os papéis na rodada seguinte: sem isto, quem consulta logo após o ack vê os antigos.
      if (r.ok === true && e.job.op === 'roles') {
        const roles = { ...this.lastRoles };
        for (const [role, value] of Object.entries(e.job.roles)) { if (value === null) delete roles[role]; else roles[role] = value; }
        this.lastRoles = roles;
      }
      // Mesma ideia para os presets: até a próxima leitura do auxiliar, mostra o efeito esperado.
      if (r.ok === true && e.job.op === 'preset') {
        const { action, name } = e.job;
        const presets = { ...this.lastPresets };
        if (action === 'apply' && presets[name]) this.lastRoles = { ...presets[name].modelRoles };
        else if (action === 'save') presets[name] = { modelRoles: Object.fromEntries(Object.entries(this.lastRoles ?? {}).filter((x): x is [string, string] => typeof x[1] === 'string')) };
        else if (action === 'delete') delete presets[name];
        this.lastPresets = presets;
      }
      this.opts.changed();
    }
  }
  tick(): void {
    this.syncZeroClaw();
    const now = this.now();
    const agents = this.opts.agents();
    for (const [id, e] of this.entries) {
      if (e.runtime === 'zeroclaw') {
        if (e.job.op === 'start' && ['queued', 'sent', 'waiting'].includes(e.info.status) && now - e.started >= 60_000) {
          this.failZeroClaw(e, 'ZeroClaw não confirmou a sessão dentro do prazo');
        }
        this.finishZeroClawStart(e);
        if (!e.opening && ['done', 'failed'].includes(e.info.status) && now - e.at > KEEP_MS) this.entries.delete(id);
        continue;
      }
      if (e.job.op === 'start' && e.info.status === 'waiting' && agents.some((a) => a.cast === e.job.cast && a.status !== 'offline' && a.id !== e.replaced && (e.info.runtime !== 'commandcode' || a.provider === 'commandcode'))) { e.info.status = 'done'; e.at = now; this.opts.changed(); }
      if (e.job.op === 'stop' && e.info.status === 'waiting' && !agents.some((a) => a.cast === e.job.cast && a.status !== 'offline')) { e.info.status = 'done'; e.at = now; this.opened.delete(e.job.cast); this.opts.changed(); }
      if ((e.info.status === 'queued' && now - e.at > QUEUED_TIMEOUT_MS) || (e.info.status === 'sent' && now - e.at > SENT_TIMEOUT_MS) || (e.job.op === 'start' && e.info.status === 'waiting' && now - e.started >= 60_000)) {
        const needsStop = e.job.op === 'start' && (e.info.status === 'waiting' || e.info.status === 'sent');
        e.info.status = 'failed'; e.info.error = e.job.op === 'start' && e.job.runtime === 'commandcode' && !e.job.trust
          ? tr('o auxiliar não confirmou a sessão; o cmd pode estar esperando a confiança na pasta (abra o cmd nela uma vez e confie)')
          : tr('o auxiliar não confirmou a sessão');
        e.at = now;
        if (needsStop) this.enqueue({ id: randomUUID(), op: 'stop', cast: e.job.cast, ...(e.info.runtime ? { runtime: e.info.runtime } : {}) });
        this.opts.changed();
      }
      if ((e.info.status === 'done' || e.info.status === 'failed') && now - e.at > KEEP_MS) this.entries.delete(id);
    }
    for (const cast of this.opened.keys()) {
      const agent = agents.find((a) => a.cast === cast && a.kind === 'main' && a.status !== 'offline');
      // A ausência no escritório não encerra o tmux; só o auxiliar confirma que o terminal fechou.
      if (!agent) continue;
      const idle = this.opts.member(cast)?.idleMinutes ?? CAST_IDLE_MINUTES;
      if (this.opts.zeroclaw && typeof this.opened.get(cast) === 'string') {
        const sessionId = this.opened.get(cast);
        const session = typeof sessionId === 'string' ? this.opts.zeroclaw.session(sessionId) : undefined;
        if (!session?.connected || session.busy || session.continuityLost) continue;
      }
      if (idle && agent.status === 'idle' && now - agent.statusSince >= idle * 60_000 && !this.state(cast)) {
        if ('job' in this.dismiss(agent)) this.opts.idle?.(agent);
      }
    }
  }
}

/** `provedor/modelo`, com `:nível` de raciocínio opcional (o omp separa o último `:off|…|max`); nada de espaço ou controle. */
const ROLE_VALUE = /^[A-Za-z0-9][\w.-]*\/[^\s\x00-\x1f\x7f]{1,200}$/;

/** Pasta da conversa retomada: absoluta e de tamanho sensato (o auxiliar confere se ela existe no host). */
function resumeRoom(raw: unknown): string | undefined {
  const room = typeof raw === 'string' ? normalizeCwd(raw) : '';
  return isAbsolute(room) && room.length <= 1024 ? room : undefined;
}

/** `model` só em conversa nova no ZeroClaw (o catálogo valida o valor); omp e retomadas não escolhem modelo no pedido. */
function validModel(body: Record<string, unknown>, zeroclaw: unknown): boolean {
  return body.model === undefined || (!!zeroclaw && typeof body.model === 'string' && body.session === undefined && body.mode !== 'resume');
}

/** `folder` é `root` ou fica dentro dele (caminhos normalizados; `..` não escapa). */
export function insideFolder(folder: string | undefined, root: string | undefined): boolean {
  if (!folder || !root || !isAbsolute(folder) || !isAbsolute(root)) return false;
  const f = resolve(folder);
  const r = resolve(root);
  return f === r || f.startsWith(r.endsWith(sep) ? r : r + sep);
}
