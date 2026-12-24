import { closeSync, constants, fstatSync, lstatSync, openSync, readSync, readdirSync, realpathSync } from 'node:fs';
import { lstat, readdir, realpath } from 'node:fs/promises';
import { dirname, join } from 'node:path';
import { COMMANDCODE_PROJECTS } from './accounts';
import { COMMANDCODE_SESSION_ID, commandCodeTitle, decode, parseCommandCodeHead, stringOf, type CommandCodeHead } from './parser';

const READ_FLAGS = constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0) | (constants.O_NONBLOCK ?? 0);

const MODEL_TAIL = 256 * 1024;

/** Último modelo gravado na conversa: retomada sem `-m`, o `cmd` volta ao modelo padrão dele. */
export function readCommandCodeModel(path: string): string | undefined {
  try {
    const fd = openSync(path, READ_FLAGS);
    try {
      const st = fstatSync(fd);
      if (!st.isFile()) return;
      const buf = Buffer.allocUnsafe(Math.min(st.size, MODEL_TAIL));
      const bytes = readSync(fd, buf, 0, buf.length, st.size - buf.length);
      for (const line of buf.toString('utf8', 0, bytes).split('\n').reverse()) {
        const model = stringOf(decode(line)?.model);
        if (model) return model;
      }
    } finally {
      closeSync(fd);
    }
  } catch { /* Conversa removida ou sem leitura. */ }
}

/** Lê só arquivos regulares, sem seguir links nem bloquear numa FIFO. */
function readPrefix(path: string, max: number, firstLine = false): string | undefined {
  try {
    const fd = openSync(path, READ_FLAGS);
    try {
      const st = fstatSync(fd);
      if (!st.isFile() || (!firstLine && st.size > max)) return;
      const buf = Buffer.allocUnsafe(Math.min(st.size, max));
      const bytes = readSync(fd, buf, 0, buf.length, 0);
      const end = firstLine ? buf.subarray(0, bytes).indexOf(10) : -1;
      if (firstLine && end < 0 && st.size > bytes) return;
      return buf.toString('utf8', 0, end >= 0 ? end : bytes);
    } finally {
      closeSync(fd);
    }
  } catch { return undefined; }
}

export function readCommandCodeTitle(path: string): string | undefined {
  const raw = readPrefix(path.replace(/\.jsonl$/, '.meta.json'), 64 * 1024);
  return raw ? commandCodeTitle(decode(raw)?.title) : undefined;
}

export const PRESENT_MS = 10 * 60_000;

export interface CommandCodeFile {
  id: string;
  path: string;
  mtimeMs: number;
  size: number;
  ino: number;
}

function projectsDir(dir: string): string {
  const projects = join(realpathSync(dir), COMMANDCODE_PROJECTS);
  if (!lstatSync(projects).isDirectory()) throw new Error('projects is not a regular directory');
  return projects;
}

/** A raiz configurada pode ser um link; projects/, cada slug e o transcript não podem. */
export function isCommandCodeFile(dir: string, path: string): boolean {
  try {
    const project = dirname(path);
    return projectsDir(dir) === dirname(project) && lstatSync(project).isDirectory() &&
      lstatSync(path).isFile() && realpathSync(path) === path;
  } catch { return false; }
}

/** Índice de uma conta. O UUID seguido de .jsonl já exclui os arquivos auxiliares. */
export function* scanCommandCodeFiles(dir: string, onlyId?: string): Generator<CommandCodeFile> {
  const projects = projectsDir(dir);
  for (const entry of readdirSync(projects, { withFileTypes: true })) {
    if (!entry.isDirectory()) continue;
    const project = join(projects, entry.name);
    try {
      if (!lstatSync(project).isDirectory()) continue;
      const names = onlyId ? [`${onlyId}.jsonl`] : readdirSync(project);
      for (const name of names) {
        if (!name.endsWith('.jsonl')) continue;
        const id = name.slice(0, -6);
        if (!COMMANDCODE_SESSION_ID.test(id)) continue;
        const path = join(project, name);
        try {
          const st = lstatSync(path);
          if (st.isFile()) yield { id, path, mtimeMs: st.mtimeMs, size: st.size, ino: st.ino };
        } catch { /* Sumiu durante a varredura. */ }
      }
    } catch { /* Projeto removido ou sem leitura. */ }
  }
}

/** Descoberta ao vivo: escrever num transcript antigo não muda o mtime da pasta do projeto. */
export async function* discoverCommandCodeFiles(dir: string, signal: AbortSignal): AsyncGenerator<CommandCodeFile> {
  const projects = join(await realpath(dir), COMMANDCODE_PROJECTS);
  if (!(await lstat(projects)).isDirectory()) throw new Error('projects is not a regular directory');
  for (const entry of await readdir(projects, { withFileTypes: true })) {
    if (signal.aborted) return;
    if (!entry.isDirectory()) continue;
    const project = join(projects, entry.name);
    try {
      if (!(await lstat(project)).isDirectory()) continue;
      for (const name of await readdir(project)) {
        if (signal.aborted) return;
        if (!name.endsWith('.jsonl')) continue;
        const id = name.slice(0, -6);
        if (!COMMANDCODE_SESSION_ID.test(id)) continue;
        const path = join(project, name);
        try {
          const st = await lstat(path);
          if (st.isFile()) yield { id, path, mtimeMs: st.mtimeMs, size: st.size, ino: st.ino };
        } catch { /* Sumiu durante a varredura. */ }
      }
    } catch { /* Projeto removido ou sem leitura. */ }
  }
}

export function readCommandCodeHead(file: CommandCodeFile): CommandCodeHead | undefined {
  const raw = readPrefix(file.path, 64 * 1024, true);
  const head = raw && parseCommandCodeHead(raw);
  return head && head.id === file.id ? head : undefined;
}
