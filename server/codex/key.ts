import { createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import { chmodSync, lstatSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { dirname } from 'node:path';

export const HOOK_KEY_FILE = 'codex-hook.key';
export const NONCE_HEADER = 'x-habblaud-nonce';
export const PROOF_HEADER = 'x-habblaud-proof';
const KEY_BYTES = 32;
const NONCE_MAX_AGE_MS = 60_000;

export function loadHookKey(file: string, mode?: number): Buffer | undefined {
  try {
    if (mode !== undefined) {
      mkdirSync(dirname(file), { mode: 0o700, recursive: true });
      try {
        writeFileSync(file, randomBytes(KEY_BYTES), { flag: 'wx', mode });
      } catch (err) {
        if ((err as NodeJS.ErrnoException).code !== 'EEXIST') return undefined;
      }
      const stat = lstatSync(file);
      if (!stat.isFile() || (process.getuid && stat.uid !== process.getuid())) return undefined;
      if (process.platform !== 'win32' && (stat.mode & 0o777) !== mode) chmodSync(file, mode);
    }
    let key = readFileSync(file);
    if (key.length !== KEY_BYTES && mode !== undefined) {
      // Arquivo truncado (queda entre a criação e a escrita): o dono gera outra chave.
      const tmp = `${file}.${process.pid}.tmp`;
      writeFileSync(tmp, randomBytes(KEY_BYTES), { mode });
      renameSync(tmp, file);
      key = readFileSync(file);
    }
    return key.length === KEY_BYTES ? key : undefined;
  } catch {
    return undefined;
  }
}

function proof(key: Buffer, role: 'hook' | 'server', nonce: string): Buffer {
  return createHmac('sha256', key).update(`${role}:${nonce}`).digest();
}

/** Confere a prova do hook uma vez por nonce e assina a resposta. */
export function createHookAuthenticator(key: Buffer | undefined): (req: IncomingMessage, res: ServerResponse) => boolean {
  const seen = new Map<string, number>();
  return (req, res) => {
    const nonce = req.headers[NONCE_HEADER];
    const signature = req.headers[PROOF_HEADER];
    if (!key || typeof nonce !== 'string' || typeof signature !== 'string' || !/^[0-9a-f]{64}$/.test(signature)) return false;
    const match = /^(\d{1,16})\.[0-9a-f]{32}$/.exec(nonce);
    if (!match) return false;
    const now = Date.now();
    const at = Number(match[1]);
    if (Math.abs(now - at) > NONCE_MAX_AGE_MS || !timingSafeEqual(proof(key, 'hook', nonce), Buffer.from(signature, 'hex'))) return false;
    for (const [old, ts] of seen) if (now - ts > NONCE_MAX_AGE_MS) seen.delete(old);
    if (seen.has(nonce)) return false;
    seen.set(nonce, at);
    res.setHeader(PROOF_HEADER, proof(key, 'server', nonce).toString('hex'));
    return true;
  };
}
