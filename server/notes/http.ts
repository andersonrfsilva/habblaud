import { randomUUID } from 'node:crypto';
import { mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { dirname } from 'node:path';
import { tr } from '../../shared/i18n';
import { HttpError, readJson, sendJson } from '../http/app';

interface Note {
  id: string;
  text: string;
  source: 'typed' | 'spoken';
  createdAt: number;
  updatedAt: number;
}

const MAX_NOTES = 500;
const MAX_TEXT = 20_000;
// Cada unidade UTF-16 pode ocupar até seis bytes quando escapada no JSON.
const MAX_BODY = MAX_TEXT * 6 + 1024;

function validText(value: unknown): value is string {
  return typeof value === 'string' && value.length <= MAX_TEXT && !!value.trim();
}

function validSource(value: unknown): value is Note['source'] {
  return value === 'typed' || value === 'spoken';
}

function isNote(value: unknown): value is Note {
  if (!value || typeof value !== 'object') return false;
  const n = value as Partial<Note>;
  return typeof n.id === 'string' && validText(n.text) && validSource(n.source) &&
    Number.isSafeInteger(n.createdAt) && Number.isSafeInteger(n.updatedAt);
}

/** `onChange` avisa a cada gravação (o stream manda a nova revisão e os clientes Zaplaud recarregam). */
export function createNotesRoute(file: string, onChange?: () => void) {
  let cached: Note[] | undefined;
  function load(): Note[] {
    if (cached) return cached;
    let raw: string;
    try { raw = readFileSync(file, 'utf8'); }
    catch (error) {
      if ((error as NodeJS.ErrnoException).code === 'ENOENT') return cached = [];
      throw error;
    }
    const value: unknown = JSON.parse(raw);
    if (!Array.isArray(value) || value.length > MAX_NOTES || !value.every(isNote) || new Set(value.map(n => n.id)).size !== value.length) {
      throw new Error('notes.json inválido');
    }
    return cached = value.sort((a, b) => b.createdAt - a.createdAt);
  }
  function save(notes: Note[]) {
    mkdirSync(dirname(file), { recursive: true, mode: 0o700 });
    const temp = `${file}.${randomUUID()}.tmp`;
    try {
      writeFileSync(temp, JSON.stringify(notes), { mode: 0o600, flag: 'wx' });
      renameSync(temp, file);
    } finally {
      rmSync(temp, { force: true });
    }
    cached = notes;
    onChange?.();
  }

  return async (req: IncomingMessage, res: ServerResponse, method: string, id?: string): Promise<void> => {
    if (method === 'GET') return sendJson(res, 200, { notes: load() });
    if (method === 'DELETE') {
      req.resume();
      const notes = load();
      const remaining = notes.filter(n => n.id !== id);
      if (remaining.length === notes.length) throw new HttpError(404, tr('anotação não encontrada'));
      save(remaining);
      return sendJson(res, 200, { ok: true });
    }
    const body = await readJson(req, MAX_BODY);
    const creating = method === 'POST';
    if (!body || typeof body !== 'object' || Array.isArray(body) ||
        Object.keys(body).some(key => key !== 'text' && !(creating && key === 'source'))) {
      throw new HttpError(400, tr('pedido inválido'));
    }
    const { text, source } = body as Record<string, unknown>;
    if (!validText(text) || (creating && !validSource(source))) throw new HttpError(400, tr('pedido inválido'));
    const notes = load();
    const now = Date.now();
    if (creating && validSource(source)) {
      if (notes.length >= MAX_NOTES) throw new HttpError(409, tr('limite de anotações atingido'));
      const note: Note = { id: randomUUID(), text, source, createdAt: now, updatedAt: now };
      save([note, ...notes]);
      return sendJson(res, 201, note);
    }
    const index = notes.findIndex(n => n.id === id);
    if (index < 0) throw new HttpError(404, tr('anotação não encontrada'));
    const previous = notes[index];
    const note = { ...previous, text, updatedAt: Math.max(previous.updatedAt + 1, now) };
    const updated = notes.slice();
    updated[index] = note;
    save(updated);
    sendJson(res, 200, note);
  };
}
