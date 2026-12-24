// Auxiliar do Habblaud para as mensagens ao Codex quando o Habblaud roda no Docker. Roda no HOST (Mac), com tsx:
//
//   npm run codex:bridge     (opções: --port <n>, --once)
//
// As mensagens ao Codex entram na sessão por `codex queue --thread <threadId> --message <texto>`, que precisa rodar no
// Mac (é aqui que estão o Codex e as pastas das contas); no Docker o servidor não alcança o binário. Este processo, a
// cada 2 s, pergunta ao Habblaud se há mensagens para as sessões do Codex (POST /api/codex/bridge/poll), roda o
// comando para cada uma, na ordem, com o CODEX_HOME da conta, e confirma o resultado (POST /api/codex/bridge/ack).
// Enquanto ele roda, o escritório deixa mandar mensagens aos agentes do Codex (o Habblaud o considera presente por até
// 10 s depois da última rodada). Fora do Docker não precisa dele: o próprio servidor roda o comando.
//
// Binário: HABBLAUD_CODEX_BIN ou `codex` do PATH. Nunca roda o Codex com -c, --enable, --disable nem --no-daemon, e
// confere cada mensagem antes (id de thread, pasta do Codex que existe). O texto das mensagens nunca vai para a tela.
// Também começa os agentes novos pedidos no escritório (com HABBLAUD_PTY=1 no Habblaud; anexos gravados em
// ~/.habblaud/attachments/), lê os arquivos das entregas (só de pastas de projeto conhecidas, da pasta temporária e dos
// anexos) e transcreve o ditado com o Whisper local (whisper-cli + ffmpeg + modelo; ver server/dictation/whisper.ts).
// Também chama e dispensa personagens do elenco pelo omp em sessões tmux no host.
// Arquivos e ditado usam rodadas com espera: o Habblaud só responde quando chega trabalho (ou a cada 20 s).
// Ctrl+C para parar.
import { execFile } from 'node:child_process';
import { homedir } from 'node:os';
import { promisify } from 'node:util';
import { createWriteStream, realpathSync, statSync } from 'node:fs';
import { lstat, mkdir, mkdtemp, readdir, rename, rm } from 'node:fs/promises';
import { Readable, Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import type { ReadableStream as NodeReadableStream } from 'node:stream/web';
import { randomUUID } from 'node:crypto';
import { isAbsolute, join, relative, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { isClaudeDir } from '../server/accounts/detect';
import { createCodexQueueRunner, findCodexBin, THREAD_ID, type CodexQueueResult, type CodexQueueRunner } from '../server/messages/codex';
import { tr } from '../shared/i18n';
import { createCliRunner, createOpener, folderProblem, launch, parseSpawn, type CliRunner, type Opener, type SpawnHow } from '../server/spawn/spawn';
import { runnableClaudeBin } from '../server/claude-bin';
import { ATTACHMENT_MAX_BYTES, ATTACHMENTS_PER_SPAWN, attachmentsRoot, promptWithAttachments, safeFileName } from '../server/spawn/attachments';
import { COMMANDCODE_MODEL, OMP_EDITABLE_ROLES, OMP_PRESET_NAME, type AttachmentDescriptor, type OmpPreset } from '../shared/types';
import { createWhisperTranscriber, findWhisper, type Transcriber } from '../server/dictation/whisper';
import { checkFile, insideKnownFolder, tempRoots } from '../server/deliveries/files';
import { discoverClaudeDirs } from '../server/accounts/detect';
import { HOST_WAIT_MS } from '../server/host-wait';
import { readFileSync } from 'node:fs';
import { ompBinFrom } from '../server/sources/omp/bin';
import { findExecutable, isExecutableFile } from '../server/claude-bin';
import { COMMANDCODE_SESSION_ID } from '../server/sources/commandcode/parser';

export const DEFAULT_PORT = 4747;
/** Intervalo entre as rodadas. */
export const POLL_MS = 2_000;
/** Pausa mínima entre rodadas com espera (Habblaud antigo, que responde na hora) e depois de uma recusa. */
export const WAIT_ROUND_MIN_MS = 500;
export const REFUSED_RETRY_MS = 60_000;
const REQUEST_TIMEOUT_MS = 5_000;

const USAGE = tr('Uso: npm run codex:bridge [-- opções]\n\nEntrega as mensagens do escritório às sessões do Codex quando o Habblaud roda no Docker (deixe rodando no computador).\n\nOpções:\n  --port <n>   porta do Habblaud (padrão: HABBLAUD_PORT ou {0})\n  --once       faz uma rodada só e sai\n  -h, --help   mostra esta ajuda\n\nBinário do Codex: HABBLAUD_CODEX_BIN ou `codex` do PATH.', [DEFAULT_PORT]) + '\n\n' + tr('Também chama e dispensa personagens do omp via tmux no host.');
const CAST_USAGE = tr('  --only-cast  atende somente os pedidos do elenco');

export interface BridgeMessage {
  id: string;
  account: string;
  codexHome: string;
  thread: string;
  text: string;
}

export interface BridgeResult {
  id: string;
  ok: boolean;
  error?: string;
  /** Agentes novos: rodando em segundo plano (`cli`) ou na tela do app esperando o Enter (`app`). */
  how?: SpawnHow;
  note?: string;
}

type Rec = Record<string, unknown>;

function rec(v: unknown): Rec | undefined {
  return v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : undefined;
}

class FatalError extends Error {}

export function parseArgs(argv: string[], env: NodeJS.ProcessEnv = process.env): { port: number; once: boolean; onlyCast: boolean } | 'help' {
  const envPort = Number.parseInt(env.HABBLAUD_PORT ?? '', 10);
  let port = Number.isInteger(envPort) && envPort > 0 && envPort < 65_536 ? envPort : DEFAULT_PORT;
  let once = false;
  let onlyCast = false;
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '-h' || a === '--help') return 'help';
    if (a === '--once') once = true;
    else if (a === '--only-cast') onlyCast = true;
    else if (a === '--port') {
      port = Number(argv[++i]);
      if (!Number.isInteger(port) || port <= 0 || port >= 65_536) throw new FatalError(tr('--port precisa de um número entre 1 e 65535.'));
    } else throw new FatalError(tr('opção desconhecida: {0}\n\n{1}', [a, USAGE]));
  }
  return { port, once, onlyCast };
}

function isDir(p: string): boolean {
  try {
    return statSync(p).isDirectory();
  } catch {
    return false;
  }
}

/**
 * Confere uma mensagem vinda do Habblaud antes de rodar o comando: id, texto, id de thread (UUID) e uma pasta do
 * Codex que existe neste computador (nunca uma do Claude Code). Devolve a mensagem ou o motivo da recusa.
 */
export function checkMessage(raw: unknown): BridgeMessage | { id?: string; error: string } {
  const r = rec(raw);
  const id = typeof r?.id === 'string' && r.id.trim() ? r.id : undefined;
  if (!r || !id) return { error: tr('mensagem sem id') };
  if (typeof r.text !== 'string' || !r.text.trim()) return { id, error: tr('mensagem vazia') };
  if (typeof r.thread !== 'string' || !THREAD_ID.test(r.thread)) return { id, error: tr('id de thread do Codex inválido') };
  const home = typeof r.codexHome === 'string' ? r.codexHome : '';
  if (!home || !isAbsolute(home) || !isDir(home) || isClaudeDir(home)) return { id, error: tr('a pasta do Codex {0} não existe neste computador', [home || tr('(vazia)')]) };
  return { id, account: typeof r.account === 'string' ? r.account : '', codexHome: resolve(home), thread: r.thread, text: r.text };
}

/** POST JSON ao Habblaud local; null = fora do ar, tempo esgotado ou resposta ilegível. */
export type Post = (path: string, body: unknown) => Promise<{ status: number; json: unknown } | null>;

export function httpPost(port: number, timeoutMs = REQUEST_TIMEOUT_MS): Post {
  return async (path, body) => {
    try {
      const res = await fetch(`http://127.0.0.1:${port}${path}`, {
        method: 'POST',
        // O guard do Habblaud exige JSON em todo POST da API (mesmo o corpo vazio da rodada).
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
        signal: AbortSignal.timeout(timeoutMs),
      });
      const text = await res.text();
      let json: unknown;
      try {
        json = text ? JSON.parse(text) : undefined;
      } catch {
        json = undefined;
      }
      return { status: res.status, json };
    } catch {
      return null;
    }
  };
}

export type RoundResult =
  | { state: 'down' }
  | { state: 'refused'; status: number; error?: string }
  | { state: 'ok'; results: BridgeResult[] };

/** Uma rodada: busca as mensagens, roda `codex queue` para cada uma (na ordem) e confirma cada resultado. Nunca lança. */
export async function round(post: Post, run: CodexQueueRunner, log: (line: string) => void = () => {}): Promise<RoundResult> {
  const polled = await post('/api/codex/bridge/poll', {});
  if (!polled) return { state: 'down' };
  const list = rec(polled.json)?.messages;
  if (polled.status !== 200 || !Array.isArray(list)) {
    const error = rec(polled.json)?.error;
    return { state: 'refused', status: polled.status, ...(typeof error === 'string' ? { error } : {}) };
  }
  const results: BridgeResult[] = [];
  for (const raw of list) {
    const m = checkMessage(raw);
    if ('error' in m) {
      if (m.id) {
        const result = { id: m.id, ok: false, error: m.error };
        results.push(result);
        await post('/api/codex/bridge/ack', { results: [result] });
      }
      log(tr('✗ mensagem recusada: {0}', [m.error]));
      continue;
    }
    let r: CodexQueueResult;
    try {
      r = await run({ codexHome: m.codexHome, thread: m.thread, text: m.text });
    } catch (err) {
      r = { ok: false, error: String(err) };
    }
    const result = r.ok ? { id: m.id, ok: true } : { id: m.id, ok: false, error: r.error };
    results.push(result);
    await post('/api/codex/bridge/ack', { results: [result] });
    log(r.ok ? tr('✓ mensagem na fila do thread {0}… ({1})', [m.thread.slice(0, 8), m.account || 'Codex']) : `✗ thread ${m.thread.slice(0, 8)}…: ${r.error}`);
  }
  return { state: 'ok', results };
}

/** Validate the whole descriptor batch before opening any host file or HTTP stream. */
export function checkFiles(raw: unknown, limit = ATTACHMENTS_PER_SPAWN): AttachmentDescriptor[] | { error: string } {
  if (raw === undefined) return [];
  if (!Array.isArray(raw) || raw.length > limit) return { error: tr('anexos inválidos') };
  const out: AttachmentDescriptor[] = [];
  const ids = new Set<string>();
  for (const f of raw) {
    const r = rec(f);
    if (!r || typeof r.id !== 'string' || !r.id || r.id.length > 256 || ids.has(r.id) ||
        typeof r.name !== 'string' || !r.name.trim() || typeof r.type !== 'string' ||
        !/^[\w.+-]+\/[\w.+-]+$/.test(r.type) || !Number.isSafeInteger(r.size) ||
        (r.size as number) < 1 || (r.size as number) > ATTACHMENT_MAX_BYTES) return { error: tr('anexos inválidos') };
    ids.add(r.id);
    out.push({ id: r.id, name: safeFileName(r.name), type: r.type, size: r.size as number });
  }
  return out;
}

export type AttachmentDownload = (path: string, signal: AbortSignal) => Promise<Response>;

export function httpAttachmentDownload(port: number): AttachmentDownload {
  return (path, signal) => fetch(`http://127.0.0.1:${port}${path}`, { signal, redirect: 'error' });
}

/** Run once before polling starts; one helper writes this root, so only its abandoned staging is removed. */
export async function cleanupAttachmentStaging(root = attachmentsRoot()): Promise<void> {
  const pending = join(resolve(root), '.pending');
  try {
    if (!(await lstat(pending)).isDirectory()) throw new Error(tr('não foi possível gravar os anexos'));
  } catch (error) {
    if (error && typeof error === 'object' && 'code' in error && error.code === 'ENOENT') return;
    throw error;
  }
  for (const entry of await readdir(pending, { withFileTypes: true })) {
    if (entry.isDirectory() && /^bridge-[A-Za-z0-9]{6}$/.test(entry.name)) {
      await rm(join(pending, entry.name), { recursive: true, force: true });
    }
  }
}

/** Download sequentially, close every stream, then publish the complete batch with one same-filesystem rename. */
export async function downloadAttachments(
  jobId: string,
  files: readonly AttachmentDescriptor[],
  download: AttachmentDownload,
  root = attachmentsRoot(),
  timeoutMs = 30_000,
): Promise<string[]> {
  if (!files.length) return [];
  const checked = checkFiles(files);
  if ('error' in checked) throw new Error(checked.error);
  root = resolve(root);
  await mkdir(root, { recursive: true, mode: 0o700 });
  const pending = join(root, '.pending');
  await mkdir(pending, { recursive: true, mode: 0o700 });
  if (!(await lstat(pending)).isDirectory()) throw new Error(tr('não foi possível gravar os anexos'));
  const stage = await mkdtemp(join(pending, 'bridge-'));
  const final = join(root, randomUUID());
  const signal = AbortSignal.timeout(timeoutMs);
  const names: string[] = [];
  const used = new Set<string>();
  try {
    for (const file of checked) {
      signal.throwIfAborted();
      let name = safeFileName(file.name);
      if (used.has(name.toLowerCase())) {
        const dot = name.lastIndexOf('.');
        const [stem, ext] = dot > 0 ? [name.slice(0, dot), name.slice(dot)] : [name, ''];
        let n = 2;
        while (used.has(`${stem}-${n}${ext}`.toLowerCase())) n++;
        name = `${stem}-${n}${ext}`;
      }
      used.add(name.toLowerCase());
      names.push(name);
      const response = await download(`/api/codex/bridge/files/${encodeURIComponent(jobId)}/attachments/${encodeURIComponent(file.id)}`, signal);
      if (!response.ok || !response.body) {
        await response.body?.cancel();
        throw new Error(tr('não foi possível gravar os anexos'));
      }
      const length = response.headers.get('content-length');
      if (length === null || !/^\d+$/.test(length) || Number(length) !== file.size) {
        await response.body.cancel();
        throw new Error(tr('anexos inválidos'));
      }
      let size = 0;
      const verify = new Transform({
        transform(chunk: Buffer, _encoding, done) {
          size += chunk.length;
          done(size > file.size || size > ATTACHMENT_MAX_BYTES ? new Error(tr('anexos inválidos')) : null, chunk);
        },
      });
      await pipeline(Readable.fromWeb(response.body as NodeReadableStream), verify,
        createWriteStream(join(stage, name), { flags: 'wx', mode: 0o600 }), { signal });
      if (size !== file.size) throw new Error(tr('anexos inválidos'));
    }
    signal.throwIfAborted();
    await rename(stage, final);
    return names.map((name) => join(final, name));
  } catch (error) {
    await rm(stage, { recursive: true, force: true });
    throw error;
  }
}

/** Linha do log de um agente novo que abriu: uma frase inteira por caso (anexos e nota), para traduzir. */
function spawnedLine(folder: string, how: SpawnHow, files: number, note?: string): string {
  if (how === 'cli') {
    if (!files) return tr('✓ agente novo rodando em segundo plano em {0}', [folder]);
    return files > 1
      ? tr('✓ agente novo rodando em segundo plano em {0} com {1} anexos', [folder, files])
      : tr('✓ agente novo rodando em segundo plano em {0} com 1 anexo', [folder]);
  }
  if (note) {
    if (!files) return tr('✓ agente novo aberto no app do Claude em {0} (não rodou sozinho: {1})', [folder, note]);
    return files > 1
      ? tr('✓ agente novo aberto no app do Claude em {0} com {1} anexos (não rodou sozinho: {2})', [folder, files, note])
      : tr('✓ agente novo aberto no app do Claude em {0} com 1 anexo (não rodou sozinho: {1})', [folder, note]);
  }
  if (!files) return tr('✓ agente novo aberto no app do Claude em {0}', [folder]);
  return files > 1
    ? tr('✓ agente novo aberto no app do Claude em {0} com {1} anexos', [folder, files])
    : tr('✓ agente novo aberto no app do Claude em {0} com 1 anexo', [folder]);
}

/**
 * Agentes novos pelo escritório: busca os pedidos (POST /api/host/spawn/poll), confere cada um (pasta que existe
 * aqui), roda em segundo plano com o `claude --bg` (com `cli`) ou, se não der, monta o link claude://code/new ele
 * mesmo e abre o app do Claude; confirma em /api/host/spawn/ack. Nunca lança.
 */
export async function spawnRound(
  post: Post,
  open: Opener,
  log: (line: string) => void = () => {},
  problem: (folder: string) => string | undefined = folderProblem,
  download: AttachmentDownload = httpAttachmentDownload(DEFAULT_PORT),
  cli?: CliRunner,
): Promise<RoundResult> {
  const polled = await post('/api/host/spawn/poll', {});
  if (!polled) return { state: 'down' };
  const list = rec(polled.json)?.spawns;
  if (polled.status !== 200 || !Array.isArray(list)) return { state: 'refused', status: polled.status };
  const results: BridgeResult[] = [];
  for (const raw of list) {
    const id = typeof rec(raw)?.id === 'string' ? (rec(raw)!.id as string) : '';
    if (!id) continue;
    const req = parseSpawn(raw);
    const files = checkFiles(rec(raw)?.files);
    const bad = 'error' in req ? req.error : 'error' in files ? files.error : problem(req.folder);
    if (bad || 'error' in req || 'error' in files) {
      results.push({ id, ok: false, error: bad ?? tr('pedido inválido') });
      log(tr('✗ agente novo recusado: {0}', [bad]));
      continue;
    }
    let r: { ok: true; how: SpawnHow; note?: string } | { ok: false; error: string };
    try {
      const paths = await downloadAttachments(id, files, download);
      r = await launch({ folder: req.folder, prompt: promptWithAttachments(req.prompt, paths) }, open, cli);
    } catch (err) {
      r = { ok: false, error: String((err as Error)?.message ?? err) };
    }
    results.push(r.ok ? { id, ok: true, how: r.how, ...(r.note ? { note: r.note } : {}) } : { id, ok: false, error: r.error });
    log(!r.ok ? tr('✗ agente novo em {0}: {1}', [req.folder, r.error]) : spawnedLine(req.folder, r.how, files.length, r.note));
  }
  if (results.length) await post('/api/host/spawn/ack', { results });
  return { state: 'ok', results };
}

export type CastRun = (file: string, args: string[]) => Promise<string | void>;
const exec = promisify(execFile);
const runCast: CastRun = async (file, args) => (await exec(file, args, { timeout: 10_000, windowsHide: true })).stdout;

/** Personagens com sessão tmux `hb-<id>` aberta agora (sem servidor tmux: nenhum). */
export async function openCasts(tmux: string | undefined): Promise<string[]> {
  if (!tmux) return [];
  try {
    const { stdout } = await exec(tmux, ['list-sessions', '-F', '#{session_name}'], { timeout: 10_000, windowsHide: true });
    return stdout.split('\n').map((s) => /^hb-([a-z0-9-]{1,40})$/.exec(s.trim())?.[1]).filter((s): s is string => !!s);
  } catch {
    return [];
  }
}

/** Papéis do omp (modelRoles global de uma conta), lidos e gravados pelo `omp config` com PI_CODING_AGENT_DIR da conta. */
export interface OmpRolesIO {
  /** Último lido (vai no próximo poll); relê a pasta `dir` se passou de 30 s ou se mudou. */
  report(): Record<string, string> | undefined;
  /** Presets (`modelPresets`) lidos junto com os papéis. */
  presets?(): Record<string, OmpPreset> | undefined;
  refresh(dir: string): Promise<void>;
  /** Junta `roles` ao modelRoles atual (null apaga) e grava o mapa inteiro; a próxima rodada relê. */
  write(dir: string, roles: Record<string, string | null>): Promise<void>;
  /** Aplica, salva (papéis e raciocínio atuais) ou apaga o preset `name`, como o `/preset` do omp no config global. */
  preset?(dir: string, action: 'apply' | 'save' | 'delete', name: string): Promise<void>;
}

/** `modelPresets` como o omp aceita: papéis com seletor não vazio e raciocínio opcional em texto. */
function parsePresets(raw: unknown): Record<string, OmpPreset> {
  const out: Record<string, OmpPreset> = {};
  for (const [name, value] of Object.entries(rec(raw) ?? {})) {
    const roles = rec(rec(value)?.modelRoles);
    if (!OMP_PRESET_NAME.test(name) || !roles) continue;
    const modelRoles = Object.fromEntries(Object.entries(roles).filter((e): e is [string, string] => typeof e[1] === 'string' && e[1].trim() !== ''));
    const level = rec(value)?.defaultThinkingLevel;
    out[name] = typeof level === 'string' ? { modelRoles, defaultThinkingLevel: level } : { modelRoles };
  }
  return out;
}

export function ompRoles(omp: string, now: () => number = Date.now): OmpRolesIO {
  let cache: { dir: string; at: number; roles: Record<string, string>; presets: Record<string, OmpPreset> } | undefined;
  const env = (dir: string) => ({ ...process.env, PI_CODING_AGENT_DIR: dir });
  const get = async (dir: string, key: string): Promise<unknown> => {
    const { stdout } = await exec(omp, ['config', 'get', key, '--json'], { timeout: 10_000, windowsHide: true, env: env(dir) });
    return rec(JSON.parse(stdout))?.value;
  };
  const set = (dir: string, key: string, value: string) => exec(omp, ['config', 'set', key, value], { timeout: 10_000, windowsHide: true, env: env(dir) });
  const read = async (dir: string): Promise<Record<string, string>> =>
    Object.fromEntries(Object.entries(rec(await get(dir, 'modelRoles')) ?? {}).filter((e): e is [string, string] => typeof e[1] === 'string'));
  return {
    report: () => cache?.roles,
    presets: () => cache?.presets,
    async refresh(dir) {
      if (cache && cache.dir === dir && now() - cache.at < 30_000) return;
      try { cache = { dir, at: now(), roles: await read(dir), presets: parsePresets(await get(dir, 'modelPresets')) }; } catch { cache = undefined; }
    },
    async preset(dir, action, name) {
      // Grava sobre o mapa bruto: presets que o app não mostra (nome longo, formato que o omp aceita e o app não) ficam.
      const raw = { ...(rec(await get(dir, 'modelPresets')) ?? {}) };
      if (action === 'apply') {
        const preset = parsePresets(raw)[name];
        if (!preset) throw new Error(tr('preset não encontrado'));
        await set(dir, 'modelRoles', JSON.stringify(preset.modelRoles));
        if (preset.defaultThinkingLevel) await set(dir, 'defaultThinkingLevel', preset.defaultThinkingLevel);
      } else {
        if (action === 'save') {
          const level = await get(dir, 'defaultThinkingLevel');
          const modelRoles = Object.fromEntries(Object.entries(await read(dir)).filter(([, v]) => v.trim() !== ''));
          raw[name] = typeof level === 'string' ? { modelRoles, defaultThinkingLevel: level } : { modelRoles };
        } else if (!Object.hasOwn(raw, name)) throw new Error(tr('preset não encontrado'));
        else delete raw[name];
        await set(dir, 'modelPresets', JSON.stringify(raw));
      }
      cache = undefined;
    },
    async write(dir, roles) {
      const merged: Record<string, string> = await read(dir);
      for (const [role, value] of Object.entries(roles)) {
        if (value === null) delete merged[role];
        else merged[role] = value;
      }
      await set(dir, 'modelRoles', JSON.stringify(merged));
      cache = undefined;
    },
  };
}

const ROLE_VALUE = /^[A-Za-z0-9][\w.-]*\/[^\s\x00-\x1f\x7f]{1,200}$/;

/** A marca do loader que `npm run commandcode:install` grava (a mesma de commandcode-install.ts, que roda ao importar). */
function hasCommandCodeMod(home: string): boolean {
  try { return readFileSync(join(home, '.commandcode', 'mods', 'habblaud.ts'), 'utf8').split(/\r?\n/, 1)[0]?.trim() === '// @habblaud-managed-commandcode-mod'; }
  catch { return false; }
}

/** O auxiliar valida cada pedido antes de usar o servidor tmux do usuário. */
export async function castRound(post: Post, run: CastRun, log: (line: string) => void = () => {}, opts: { port: number; dataDir: string; omp?: string; commandcode?: string; tmux?: string; list?: () => Promise<string[]>; roles?: OmpRolesIO; home?: string }): Promise<RoundResult> {
  // As sessões abertas vão junto: o servidor reconstrói quem pode ser dispensado depois de reiniciar. Os papéis também.
  const reported = opts.roles?.report();
  const presets = opts.roles?.presets?.();
  const polled = await post('/api/host/cast/poll', { ...(opts.list ? { open: await opts.list() } : {}), ...(reported ? { roles: reported } : {}), ...(presets ? { presets } : {}) });
  if (!polled) return { state: 'down' };
  const jobs = rec(polled.json)?.jobs;
  if (polled.status !== 200 || !Array.isArray(jobs)) return { state: 'refused', status: polled.status };
  const rolesDir = rec(polled.json)?.rolesDir;
  const results: BridgeResult[] = [];
  for (const raw of jobs) {
    const job = rec(raw);
    const id = typeof job?.id === 'string' ? job.id : '';
    if (!id) continue;
    try {
      if (job?.op === 'roles') {
        const roles = rec(job.roles);
        if (!opts.roles || typeof job.agentDir !== 'string' || !isAbsolute(job.agentDir) || !isDir(join(job.agentDir, 'sessions')) || !roles || !Object.keys(roles).length
          || Object.entries(roles).some(([role, value]) => !(OMP_EDITABLE_ROLES as readonly string[]).includes(role) || (value !== null && (typeof value !== 'string' || !ROLE_VALUE.test(value))))) throw new Error(tr('pedido inválido'));
        await opts.roles.write(job.agentDir, roles as Record<string, string | null>);
        results.push({ id, ok: true });
        continue;
      }
      if (job?.op === 'preset') {
        if (!opts.roles?.preset || typeof job.agentDir !== 'string' || !isAbsolute(job.agentDir) || !isDir(join(job.agentDir, 'sessions'))
          || (job.action !== 'apply' && job.action !== 'save' && job.action !== 'delete') || typeof job.name !== 'string' || !OMP_PRESET_NAME.test(job.name)) throw new Error(tr('pedido inválido'));
        await opts.roles.preset(job.agentDir, job.action, job.name);
        results.push({ id, ok: true });
        continue;
      }
      if (!job || typeof job.cast !== 'string' || !/^[a-z0-9-]{1,40}$/.test(job.cast) || (job.op !== 'start' && job.op !== 'stop') || !opts.tmux) throw new Error(tr('pedido inválido'));
      const commandcode = job.runtime === 'commandcode';
      if (job.runtime !== undefined && !commandcode) throw new Error(tr('pedido inválido'));
      // Identidade do terminal: no `stop` (pid/pane) ou na abertura que substitui outra (`replace`).
      const identity = job.op === 'stop' ? (job.pid !== undefined || job.pane !== undefined ? job : undefined) : job.replace !== undefined ? rec(job.replace) ?? {} : undefined;
      if (identity && (!commandcode || !Number.isSafeInteger(identity.pid) || (identity.pid as number) <= 1 || typeof identity.pane !== 'string' || !/^%\d{1,9}$/.test(identity.pane))) throw new Error(tr('pedido inválido'));
      if (job.op === 'start') {
        if (commandcode && (job.agentDir !== undefined || typeof job.zdr !== 'boolean' || typeof job.trust !== 'boolean')) throw new Error(tr('pedido inválido'));
        if (commandcode && (!opts.commandcode || !isAbsolute(opts.commandcode))) throw new Error(tr('Command Code não encontrado no host'));
        if (job.model !== undefined && (typeof job.model !== 'string' || job.model.startsWith('-') || !(commandcode ? COMMANDCODE_MODEL : /^[^\s\x00-\x1f\x7f]{1,200}$/).test(job.model))) throw new Error(tr('pedido inválido'));
        if (job.resume !== undefined && (typeof job.resume !== 'string' || !(commandcode ? COMMANDCODE_SESSION_ID : /^[0-9a-f][0-9a-f-]{7,199}$/i).test(job.resume))) throw new Error(tr('pedido inválido'));
        if (job.prompt !== undefined && (typeof job.prompt !== 'string' || job.prompt.length > 8000 || /^\s*-/.test(job.prompt))) throw new Error(tr('pedido inválido'));
        // Antes de qualquer comando: um arquivo recusado não pode encerrar a sessão a substituir.
        if (job.instructionsFile !== undefined) {
          if (typeof job.instructionsFile !== 'string' || !isAbsolute(job.instructionsFile)) throw new Error(tr('pedido inválido'));
          const rel = relative(realpathSync(join(opts.dataDir, 'cast')), realpathSync(job.instructionsFile));
          if (!rel || rel.startsWith('..') || isAbsolute(rel)) throw new Error(tr('pedido inválido'));
        }
      }
      const name = `hb-${job.cast}`;
      let exists = false;
      try { await run(opts.tmux, ['has-session', '-t', `=${name}`]); exists = true; }
      catch (err) { if (!err || typeof err !== 'object' || !('code' in err) || err.code !== 1) throw err; }
      // Só encerra se o pane ainda for o mesmo processo, na sessão deste personagem: o nome `hb-<cast>` é reutilizado.
      const killSame = async (tmux: string, { pid, pane }: Record<string, unknown>) => {
        const found = await run(tmux, ['display-message', '-p', '-t', pane as string, '#{session_name} #{pane_id} #{pane_pid}']).catch(() => '');
        if (String(found ?? '').trim() !== `${name} ${pane} ${pid}`) throw new Error(tr('a sessão mudou'));
        await run(tmux, ['kill-session', '-t', pane as string]);
      };
      if (job.op === 'stop') {
        if (exists && identity) await killSame(opts.tmux, identity);
        else if (exists) await run(opts.tmux, ['kill-session', '-t', `=${name}`]);
      } else {
        if (exists && !identity) throw new Error(tr('personagem ocupado'));
        if (!exists && identity) throw new Error(tr('a sessão mudou'));
        // Sem `folder` (sessão nova), abre na pasta pessoal do host.
        const folder = job.folder ?? homedir();
        if (typeof folder !== 'string' || !isAbsolute(folder) || !isDir(folder)) throw new Error(tr('pedido inválido'));
        const args = ['new-session', '-d', '-s', name, '-c', folder, '-e', `HABBLAUD_CAST=${job.cast}`];
        // Um servidor tmux antigo cuja pasta de trabalho sumiu ignora o -c e abre a sala numa pasta apagada; o sh entra na
        // pasta pelo caminho absoluto. Pasta e comando vão como argumentos, nunca no texto do script.
        const enter = ['/bin/sh', '-c', 'cd "$0" && exec "$@"', folder];
        if (commandcode) {
          // --trust só com `trust` do servidor (pasta dentro de HABBLAUD_CAST_FOLDER): no tmux ninguém responde "Do you
          // trust the files in this folder?" e, sem resposta, o cmd não abre a sessão.
          // --yolo: no tmux ninguém responde os pedidos de permissão de cada ferramenta.
          args.push('-e', `HABBLAUD_PORT=${opts.port}`, '-e', job.zdr === true ? 'CMD_ZDR=1' : 'CMD_ZDR=0',
          // Sempre presente, mesmo vazia: o servidor tmux pode ter herdado a de outro personagem.
          '-e', `HABBLAUD_INSTRUCTIONS_FILE=${job.instructionsFile ?? ''}`, '--', ...enter, opts.commandcode!, '--yolo');
          // O servidor só confere o caminho escrito; aqui no host, um link simbólico no caminho tira o --trust.
          if (job.trust === true && realpathSync(folder) === resolve(folder)) args.push('--trust');
          if (typeof job.model === 'string') args.push('-m', job.model);
          if (typeof job.resume === 'string') args.push('--session', job.resume);
          if (typeof job.prompt === 'string' && job.prompt) args.push(job.prompt);
          // Sem o mod a sessão abre e nunca aparece no escritório.
          if (!hasCommandCodeMod(opts.home ?? (process.env.HOME || homedir()))) throw new Error(tr('mod do Habblaud não instalado (npm run commandcode:install)'));
          if (identity) await killSame(opts.tmux, identity);
          try { await run(opts.tmux, args); }
          catch { throw new Error(tr('o auxiliar não abriu a sessão')); }
        } else {
          if (!opts.omp || typeof job.agentDir !== 'string' || !isAbsolute(job.agentDir) || !isDir(join(job.agentDir, 'sessions'))) throw new Error(tr('pedido inválido'));
          args.push('-e', `PI_CODING_AGENT_DIR=${job.agentDir}`, '-e', `HABBLAUD_PORT=${opts.port}`);
          // O servidor tmux pode manter um ambiente anterior ao reinício do auxiliar.
          for (const key of ['PUPPETEER_EXECUTABLE_PATH', 'MOLI_BIN', 'MOLI_CHROME_HEADED']) {
            const value = process.env[key];
            if (value && isAbsolute(value)) args.push('-e', `${key}=${value}`);
          }
          args.push('--', ...enter, opts.omp);
          if (typeof job.model === 'string') args.push('--model', job.model);
          if (typeof job.instructionsFile === 'string') args.push('--append-system-prompt', job.instructionsFile);
          if (typeof job.resume === 'string') args.push('--resume', job.resume);
          if (typeof job.prompt === 'string' && job.prompt) args.push(job.prompt);
          await run(opts.tmux, args);
        }
      }
      results.push({ id, ok: true });
    } catch (err) {
      const error = err instanceof Error ? err.message.slice(0, 300) : tr('pedido inválido');
      results.push({ id, ok: false, error });
      log(error);
    }
  }
  if (results.length) await post('/api/host/cast/ack', { results });
  if (opts.roles && typeof rolesDir === 'string' && isAbsolute(rolesDir) && isDir(join(rolesDir, 'sessions'))) await opts.roles.refresh(rolesDir);
  return { state: 'ok', results };
}

/**
 * Ditado: busca os áudios (POST /api/host/dictation/poll), transcreve cada um com o Whisper local e devolve o texto e
 * o idioma em /api/host/dictation/ack. O texto nunca vai para a tela. Nunca lança.
 */
export async function dictationRound(post: Post, transcribe: Transcriber, log: (line: string) => void = () => {}, opts: { wait?: boolean } = {}): Promise<RoundResult> {
  const polled = await post(`/api/host/dictation/poll${opts.wait ? '?wait=1' : ''}`, {});
  if (!polled) return { state: 'down' };
  const list = rec(polled.json)?.dictations;
  if (polled.status !== 200 || !Array.isArray(list)) return { state: 'refused', status: polled.status };
  const results: Array<BridgeResult & { text?: string; lang?: string }> = [];
  for (const raw of list) {
    const r = rec(raw);
    const id = typeof r?.id === 'string' ? r.id : '';
    if (!id) continue;
    if (typeof r?.data !== 'string' || !/^[A-Za-z0-9+/]*={0,2}$/.test(r.data)) {
      results.push({ id, ok: false, error: tr('áudio ilegível') });
      continue;
    }
    const started = Date.now();
    try {
      const t = await transcribe(Buffer.from(r.data, 'base64'), typeof r.type === 'string' ? r.type : '');
      results.push({ id, ok: true, text: t.text, lang: t.lang });
      log(tr('✓ ditado transcrito ({0}, {1} s)', [t.lang || '?', ((Date.now() - started) / 1000).toFixed(1)]));
    } catch (err) {
      const error = (err as Error)?.message || tr('o Whisper falhou');
      results.push({ id, ok: false, error });
      log(tr('✗ ditado: {0}', [error]));
    }
  }
  if (results.length) await post('/api/host/dictation/ack', { results });
  return { state: 'ok', results };
}

/**
 * Arquivos das entregas: busca os caminhos pedidos (POST /api/host/files/poll), confere cada um com checkFile (tipo de
 * ver, nada com cara de segredo, até 25 MB, links resolvidos) e com `inside` (pastas que pode ler) e devolve o conteúdo
 * em /api/host/files/ack. Nunca lança.
 */
export async function filesRound(
  post: Post,
  log: (line: string) => void = () => {},
  read: (p: string) => Buffer = readFileSync,
  check: typeof checkFile = checkFile,
  opts: { inside?: (realPath: string) => boolean; wait?: boolean; download?: AttachmentDownload } = {},
): Promise<RoundResult> {
  const polled = await post(`/api/host/files/poll${opts.wait ? '?wait=1' : ''}`, {});
  if (!polled) return { state: 'down' };
  const list = rec(polled.json)?.files;
  if (polled.status !== 200 || !Array.isArray(list)) return { state: 'refused', status: polled.status };
  const results: Array<BridgeResult & { data?: string; paths?: string[] }> = [];
  for (const raw of list) {
    const r = rec(raw);
    const id = typeof r?.id === 'string' ? r.id : '';
    if (!id) continue;
    if (r?.op === 'writeAttachments') {
      const files = checkFiles(r.files, 5);
      if ('error' in files || !files.length) results.push({ id, ok: false, error: tr('anexos inválidos') });
      else {
        try {
          // Only the host selects the root and batch directory; ignore paths from the container.
          const paths = await downloadAttachments(id, files, opts.download ?? httpAttachmentDownload(DEFAULT_PORT));
          results.push({ id, ok: true, paths });
        } catch {
          results.push({ id, ok: false, error: tr('não foi possível gravar os anexos') });
        }
      }
      continue;
    }
    if (r?.op !== undefined && r.op !== 'read') {
      results.push({ id, ok: false, error: tr('anexos inválidos') });
      continue;
    }
    const checked = check(typeof r?.path === 'string' ? r.path : '');
    const c = 'error' in checked || !opts.inside || opts.inside(checked.path) ? checked : { error: tr('fora das pastas de projeto conhecidas') };
    if ('error' in c) {
      results.push({ id, ok: false, error: c.error });
      log(tr('✗ arquivo de entrega recusado: {0}', [c.error]));
      continue;
    }
    try {
      results.push({ id, ok: true, data: read(c.path).toString('base64') });
    } catch {
      results.push({ id, ok: false, error: tr('arquivo ilegível') });
    }
  }
  if (results.length) await post('/api/host/files/ack', { results });
  return { state: 'ok', results: results.map(({ id, ok, error }) => ({ id, ok, ...(error ? { error } : {}) })) };
}

/** Repete uma rodada com espera: fora do ar, de 2 em 2 s; recusada (recurso desligado), a cada minuto. */
async function waitLoop(roundFn: () => Promise<RoundResult>): Promise<never> {
  for (;;) {
    const started = Date.now();
    const r = await roundFn();
    const pause = r.state === 'down' ? POLL_MS : r.state === 'refused' ? REFUSED_RETRY_MS : Math.max(0, WAIT_ROUND_MIN_MS - (Date.now() - started));
    if (pause) await new Promise((ok) => setTimeout(ok, pause));
  }
}

async function main(): Promise<void> {
  const parsed = parseArgs(process.argv.slice(2));
  if (parsed === 'help') {
    console.log(`${USAGE}\n\n${CAST_USAGE}`);
    return;
  }
  const tmuxBin = findExecutable('tmux', process.env, process.platform);
  const ompBin = ompBinFrom(process.env, homedir());
  const override = process.env.HABBLAUD_COMMANDCODE_BIN?.trim();
  const commandcode = override
    ? isAbsolute(override) && isExecutableFile(override) ? override : undefined
    : findExecutable('command-code');
  const castOpts = { port: parsed.port, dataDir: process.env.HABBLAUD_DATA_DIR || join(homedir(), '.habblaud'), omp: ompBin, commandcode,
    tmux: tmuxBin, list: () => openCasts(tmuxBin), roles: ompBin ? ompRoles(ompBin) : undefined };
  if (parsed.onlyCast) {
    // No pod o auxiliar roda pelo próprio omp como Bun (BUN_BE_BUN=1): sem apagar, o tmux e o omp dos personagens
    // herdariam a variável e o omp viraria o CLI do Bun, saindo na hora.
    delete process.env.BUN_BE_BUN;
    process.on('SIGTERM', () => process.exit(0));
    const post = httpPost(parsed.port);
    const log = (line: string) => console.log(`[codex-bridge] ${line}`);
    let last = '';
    for (;;) {
      const result = await castRound(post, runCast, log, castOpts);
      const state = result.state === 'down'
        ? tr('Habblaud fora do ar em http://127.0.0.1:{0}; tentando de novo a cada {1} s.', [parsed.port, POLL_MS / 1_000])
        : result.state === 'refused'
          ? tr('o Habblaud recusou ({0}{1}).', [result.status, result.error ? `: ${result.error}` : ''])
          : tr('conectado ao Habblaud.');
      if (state !== last) log(state);
      last = state;
      if (parsed.once) {
        process.exitCode = result.state === 'ok' && result.results.every((x) => x.ok) ? 0 : 1;
        return;
      }
      await new Promise((ok) => setTimeout(ok, POLL_MS));
    }
  }
  await cleanupAttachmentStaging();
  const bin = findCodexBin(process.env);
  const run = bin ? createCodexQueueRunner(bin) : undefined;
  const open = createOpener();
  const claudeBin = runnableClaudeBin(process.env);
  const cli = claudeBin ? createCliRunner(claudeBin) : undefined;
  const post = httpPost(parsed.port);
  const download = httpAttachmentDownload(parsed.port);
  const log = (line: string) => console.log(`[codex-bridge] ${line}`);
  log(
    bin
      ? tr('Entregando as mensagens do Habblaud (http://127.0.0.1:{0}) às sessões do Codex com {1}, e começando os agentes novos pedidos no escritório. Ctrl+C para parar.', [parsed.port, bin])
      : tr('Sem o Codex (codex no PATH ou HABBLAUD_CODEX_BIN): só começo os agentes novos pedidos no Habblaud (http://127.0.0.1:{0}). Ctrl+C para parar.', [parsed.port]),
  );
  log(cli ? tr('Agentes novos rodam em segundo plano com {0} --bg (pasta confiável; senão, no app do Claude).', [claudeBin]) : tr('Sem o claude no PATH (ou HABBLAUD_CLAUDE_BIN): agentes novos abrem no app do Claude e esperam o Enter.'));
  const whisper = findWhisper(process.env);
  let transcribe: Transcriber | undefined;
  if ('missing' in whisper) log(tr('Ditado desligado: falta {0}.', [whisper.missing]));
  else {
    log(tr('Ditado: Whisper local ({0}), idiomas {1} detectados sozinhos.', [whisper.model.split('/').pop(), whisper.langs.join('/')]));
    transcribe = createWhisperTranscriber(whisper);
  }
  // Arquivos das entregas e ditado (a pessoa está esperando): rodadas com espera, cada uma no seu laço.
  if (!parsed.once) {
    const waitPost = httpPost(parsed.port, HOST_WAIT_MS + 10_000);
    const accountDirs = discoverClaudeDirs(process.env);
    const roots = [...tempRoots(), attachmentsRoot()];
    const inside = (p: string) => insideKnownFolder(p, { accountDirs, roots });
    void waitLoop(() => filesRound(waitPost, log, undefined, undefined, { inside, wait: true, download }));
    if (transcribe) {
      const t = transcribe;
      void waitLoop(() => dictationRound(waitPost, t, log, { wait: true }));
    }
  }
  let last = '';
  // Agentes novos desligados no Habblaud (sem HABBLAUD_PTY=1): pergunta de novo só a cada minuto.
  let spawnRetryAt = 0;
  let spawned: RoundResult = { state: 'ok', results: [] };
  for (;;) {
    const castResult = await castRound(post, runCast, log, castOpts);
    if (Date.now() >= spawnRetryAt) {
      spawned = await spawnRound(post, open, log, undefined, download, cli);
      if (spawned.state === 'refused') spawnRetryAt = Date.now() + REFUSED_RETRY_MS;
    }
    const r = run
      ? await round(post, run, log)
      : spawned.state === 'refused' && spawned.status === 403 && castResult.state !== 'refused'
        ? castResult
        : spawned;
    const state =
      r.state === 'down'
        ? tr('Habblaud fora do ar em http://127.0.0.1:{0}; tentando de novo a cada {1} s.', [parsed.port, POLL_MS / 1_000])
        : r.state === 'refused'
          ? tr('o Habblaud recusou ({0}{1}).', [r.status, r.error ? `: ${r.error}` : ''])
          : run
            ? tr('conectado: os agentes do Codex já recebem mensagens pelo escritório.')
            : tr('conectado ao Habblaud.');
    if (state !== last) log(state);
    last = state;
    if (parsed.once) {
      process.exitCode = r.state === 'ok' && r.results.every((x) => x.ok) && castResult.state === 'ok' && castResult.results.every((x) => x.ok) ? 0 : 1;
      return;
    }
    await new Promise((ok) => setTimeout(ok, POLL_MS));
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  main().catch((err: unknown) => {
    console.error(err instanceof FatalError ? tr('[codex-bridge] Erro: {0}', [err.message]) : tr('[codex-bridge] Erro inesperado: {0}', [String(err)]));
    process.exitCode = 1;
  });
}
