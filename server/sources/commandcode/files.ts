import { closeSync, constants, fstatSync, openSync, readSync } from 'node:fs';
import { commandCodeTitle, decode } from './parser';

const READ_FLAGS = constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0) | (constants.O_NONBLOCK ?? 0);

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
