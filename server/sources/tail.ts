// Leitura incremental de arquivos append-only (JSONL): devolve só as linhas completas novas,
// guarda a linha parcial para o próximo ciclo (até MAX_LINE_BYTES) e detecta truncamento/rotação.
import { closeSync, fstatSync, openSync, readSync, statSync } from 'node:fs';
import { open, type FileHandle } from 'node:fs/promises';
import { log } from '../log';
import { tr } from '../../shared/i18n';

export interface TailRead {
  lines: string[];
  /** O arquivo foi truncado ou substituído: a leitura recomeçou do início. */
  reset: boolean;
  /** O arquivo não existe (ainda ou mais). */
  missing: boolean;
  /** Ainda há bytes não lidos (o limite por leitura foi atingido). */
  more: boolean;
  /** Reescrita in-place apenas do slot de título na linha 1 do OMP (sem truncar nem resetar). */
  headChanged?: boolean;
}

const NL = 0x0a;
/** Quanto do começo do arquivo guardar para confirmar uma troca que só o birthtime aponta (ver `replaced`). */
const HEAD_BYTES = 256;
/** Amostra logo após o primeiro `\n`, para validar reescrita in-place só do slot de título do OMP (linha 1 de 256 B). */
const AFTER_NL_BYTES = 64;
const OMP_TITLE_PREFIX = Buffer.from('{"type":"title"');
/**
 * Teto de uma linha JSONL. Em conversas reais do Claude Code e do Codex a maior linha ficou
 * em 5,8 MiB (tool_result grande, que precisa ser lido inteiro para virar atividade). 8 MiB
 * cobre isso com folga; acima, a linha é descartada até o `\n`.
 */
export const MAX_LINE_BYTES = 8 * 1024 * 1024;

/** Avisa uma vez por arquivo que uma linha passou do teto e foi ignorada. Sem o conteúdo da linha. */
export function warnOversizedLine(path: string): void {
  const mb = MAX_LINE_BYTES / (1024 * 1024);
  log.warnOnce(`oversize-line:${path}`, tr('Linha com mais de {0} MiB em {1} foi ignorada até a próxima quebra.', [mb, path]));
}

/**
 * Linha incompleta em pedaços: só junta quando acha `\n`. Cada leitura copia só o pedaço novo;
 * acima de `max`, solta o acumulado e descarta até a próxima quebra.
 */
export class LineBuffer {
  private pieces: Buffer[] = [];
  private bytes = 0;
  private skipping = false;

  constructor(private readonly max = MAX_LINE_BYTES) {}

  reset(): void {
    this.pieces = [];
    this.bytes = 0;
    this.skipping = false;
  }

  /** Consome `chunk` e devolve as linhas fechadas, sem o `\n`. */
  push(chunk: Buffer): { lines: Buffer[]; discarded: number } {
    const lines: Buffer[] = [];
    let discarded = 0;
    let i = 0;
    while (i < chunk.length) {
      if (this.skipping) {
        const nl = chunk.indexOf(NL, i);
        if (nl === -1) return { lines, discarded };
        this.skipping = false;
        i = nl + 1;
        continue;
      }
      const nl = chunk.indexOf(NL, i);
      if (nl === -1) {
        const rest = chunk.length - i;
        if (rest > 0 && this.bytes + rest > this.max) {
          this.pieces = [];
          this.bytes = 0;
          this.skipping = true;
          discarded++;
        } else if (rest > 0) {
          this.pieces.push(Buffer.from(chunk.subarray(i)));
          this.bytes += rest;
        }
        return { lines, discarded };
      }
      const total = this.bytes + (nl - i);
      if (total > this.max) discarded++;
      else if (total > 0) lines.push(this.take(chunk.subarray(i, nl)));
      this.pieces = [];
      this.bytes = 0;
      i = nl + 1;
    }
    return { lines, discarded };
  }

  /** Resto sem `\n` no fim do arquivo; null se estiver vazio ou se a linha estourou o teto. */
  flush(): Buffer | null {
    if (this.skipping || this.bytes === 0) return null;
    const out = this.pieces.length === 1 ? this.pieces[0] : Buffer.concat(this.pieces);
    this.pieces = [];
    this.bytes = 0;
    return out;
  }

  private take(tail: Buffer): Buffer {
    if (this.pieces.length === 0) return tail;
    if (tail.length === 0) return this.pieces.length === 1 ? this.pieces[0] : Buffer.concat(this.pieces);
    return Buffer.concat([...this.pieces, tail]);
  }
}

/** Leitura posicional sem alterar o offset da leitura incremental. */
function readAt(fd: number, pos: number, max: number): Buffer {
  if (max <= 0) return Buffer.alloc(0);
  const buf = Buffer.alloc(max);
  return buf.subarray(0, readSync(fd, buf, 0, max, pos));
}

async function readAtAsync(fh: FileHandle, pos: number, max: number): Promise<Buffer> {
  if (max <= 0) return Buffer.alloc(0);
  const buf = Buffer.alloc(max);
  const { bytesRead } = await fh.read(buf, 0, max, pos);
  return buf.subarray(0, bytesRead);
}

/**
 * Evita reenvio de 500 entradas `init` quando o OMP reescreve apenas o título da sessão na linha 1:
 * exige mesmo inode (verificado antes), sem truncamento, prefixo do slot `title`, mesma posição do `\n`
 * e amostra idêntica byte-a-byte logo após a linha 1.
 */
function isTitleOnlyRewriteMatch(
  oldHead: Buffer,
  oldNl: number,
  oldAfterNl: Buffer | null,
  curHead: Buffer,
  curAfterNl: Buffer | null,
  size: number,
  offset: number,
): boolean {
  if (size < offset || oldNl < 0 || !oldAfterNl || oldAfterNl.length === 0) return false;
  const p = OMP_TITLE_PREFIX;
  if (oldHead.length < p.length || curHead.length < p.length) return false;
  if (!oldHead.subarray(0, p.length).equals(p) || !curHead.subarray(0, p.length).equals(p)) return false;
  if (curHead.indexOf(NL) !== oldNl) return false;
  return curAfterNl !== null && curAfterNl.equals(oldAfterNl);
}

export class FileTail {
  /** Próximo byte a ler. */
  offset = 0;
  size = 0;
  mtimeMs = 0;
  /** Linha ainda sem `\n`. Acima de MAX_LINE_BYTES, o resto é descartado até a quebra. */
  private pending = new LineBuffer();
  private ino: number | undefined;
  /** Momento de criação do arquivo (0 quando o sistema de arquivos não informa). */
  private birthtimeMs = 0;
  /** Começo do arquivo (até HEAD_BYTES); null = ainda não lido. */
  private head: Buffer | null = null;
  /** Índice do primeiro `\n` em `head` (-1 se não há quebra em `head`). */
  private headNl = -1;
  /** Primeiros bytes logo após o primeiro `\n` (até AFTER_NL_BYTES). */
  private afterNl: Buffer | null = null;
  private readonly maxChunk: number;

  constructor(
    private _path: string,
    opts: { maxChunk?: number } = {},
  ) {
    this.maxChunk = opts.maxChunk ?? 8 * 1024 * 1024;
  }

  get path(): string {
    return this._path;
  }

  /**
   * O arquivo mudou de pasta (o Claude Code move o transcript quando a sessão entra numa worktree): continua do mesmo
   * ponto no caminho novo. Se lá estiver outro arquivo (inode diferente), a próxima leitura avisa com `reset`.
   */
  relocate(path: string): void {
    this._path = path;
  }

  /**
   * Posiciona a leitura nos últimos `maxBytes` do arquivo, alinhada no início da linha seguinte
   * (a linha cortada é descartada). Devolve o offset escolhido (0 = arquivo inteiro).
   */
  seekTail(maxBytes: number): number {
    this.pending.reset();
    let fd: number;
    try {
      fd = openSync(this.path, 'r');
    } catch {
      this.offset = 0;
      return 0;
    }
    try {
      const st = fstatSync(fd);
      this.ino = st.ino;
      this.birthtimeMs = st.birthtimeMs;
      this.size = st.size;
      this.mtimeMs = st.mtimeMs;
      this.captureHead(fd, st.size);
      if (st.size <= maxBytes) {
        this.offset = 0;
        return 0;
      }
      // Procura a primeira quebra de linha a partir de (início da janela - 1).
      let pos = st.size - maxBytes - 1;
      const buf = Buffer.allocUnsafe(64 * 1024);
      while (pos < st.size) {
        const n = readSync(fd, buf, 0, buf.length, pos);
        if (n <= 0) break;
        const i = buf.subarray(0, n).indexOf(NL);
        if (i !== -1) {
          this.offset = pos + i + 1;
          return this.offset;
        }
        pos += n;
      }
      this.offset = st.size;
      return this.offset;
    } finally {
      closeSync(fd);
    }
  }

  /** Versão assíncrona de `seekTail` (evita bloquear o event loop ao abrir transcripts grandes). */
  async seekTailAsync(maxBytes: number): Promise<number> {
    this.pending.reset();
    let fh: FileHandle;
    try {
      fh = await open(this.path, 'r');
    } catch {
      this.offset = 0;
      return 0;
    }
    try {
      const st = await fh.stat();
      this.ino = st.ino;
      this.birthtimeMs = st.birthtimeMs;
      this.size = st.size;
      this.mtimeMs = st.mtimeMs;
      await this.captureHeadAsync(fh, st.size);
      if (st.size <= maxBytes) {
        this.offset = 0;
        return 0;
      }
      let pos = st.size - maxBytes - 1;
      const buf = Buffer.allocUnsafe(64 * 1024);
      while (pos < st.size) {
        const { bytesRead: n } = await fh.read(buf, 0, buf.length, pos);
        if (n <= 0) break;
        const i = buf.subarray(0, n).indexOf(NL);
        if (i !== -1) {
          this.offset = pos + i + 1;
          return this.offset;
        }
        pos += n;
      }
      this.offset = st.size;
      return this.offset;
    } finally {
      await fh.close();
    }
  }

  /** Posiciona no fim do arquivo (só o que for escrito daqui em diante será lido). */
  seekEnd(): void {
    this.pending.reset();
    this.resetHead();
    try {
      const st = statSync(this.path);
      this.ino = st.ino;
      this.birthtimeMs = st.birthtimeMs;
      this.size = st.size;
      this.mtimeMs = st.mtimeMs;
      this.offset = st.size;
    } catch {
      this.offset = 0;
    }
  }

  private resetHead(): void {
    this.head = null;
    this.headNl = -1;
    this.afterNl = null;
  }

  private needAfterNl(size: number): boolean {
    if (this.headNl < 0) return false;
    return Math.min(size - (this.headNl + 1), AFTER_NL_BYTES) > (this.afterNl?.length ?? 0);
  }

  private captureHead(fd: number, size: number): void {
    const head = readAt(fd, 0, Math.min(size, HEAD_BYTES));
    const nl = head.indexOf(NL);
    this.head = head;
    this.headNl = nl;
    this.afterNl = nl >= 0 ? this.readAfterNl(fd, size, head, nl, AFTER_NL_BYTES) : null;
  }

  private async captureHeadAsync(fh: FileHandle, size: number): Promise<void> {
    const head = await readAtAsync(fh, 0, Math.min(size, HEAD_BYTES));
    const nl = head.indexOf(NL);
    this.head = head;
    this.headNl = nl;
    this.afterNl = nl >= 0 ? await this.readAfterNlAsync(fh, size, head, nl, AFTER_NL_BYTES) : null;
  }

  private readAfterNl(fd: number, size: number, head: Buffer, nl: number, max: number): Buffer | null {
    const start = nl + 1;
    const len = Math.min(size - start, max);
    if (len <= 0) return null;
    if (head.length >= start + len) return head.subarray(start, start + len);
    return readAt(fd, start, len);
  }

  private async readAfterNlAsync(fh: FileHandle, size: number, head: Buffer, nl: number, max: number): Promise<Buffer | null> {
    const start = nl + 1;
    const len = Math.min(size - start, max);
    if (len <= 0) return null;
    if (head.length >= start + len) return head.subarray(start, start + len);
    return readAtAsync(fh, start, len);
  }

  private consumeChunk(chunk: Buffer): string[] {
    const fed = this.pending.push(chunk);
    if (fed.discarded) warnOversizedLine(this.path);
    const lines: string[] = [];
    for (const buf of fed.lines) {
      const line = buf.toString('utf8').replace(/\r$/, '');
      if (line.trim()) lines.push(line);
    }
    return lines;
  }

  /**
   * O arquivo foi trocado por outro? O inode diferente basta, mas o sistema de arquivos pode reaproveitar o
   * número de um arquivo apagado (ext4): por isso, quando os dois lados informam o momento de criação, ele também
   * conta. Só que no Linux sem statx (WSL1, seccomp antigo) o Node devolve o ctime no lugar dele, e o ctime muda a
   * cada escrita: a mudança do birthtime só vale se o começo do arquivo também mudou. Um arquivo novo que comece com
   * os mesmos bytes passa como o mesmo, como antes de o birthtime contar.
   * O mesmo vale para o mtime: reescrever o arquivo no mesmo inode (`writeFileSync` sobre ele) não muda o inode nem o
   * birthtime, e com o mesmo tamanho (ou maior) o `size < offset` também não pega. Acrescentar linhas muda o mtime
   * sem mexer no começo, então só uma mudança no começo conta como troca — exceto reescrita in-place apenas do slot
   * de título na linha 1 do OMP (ver `isTitleOnlyRewriteMatch`).
   */
  private replaced(fd: number, st: { ino: number; birthtimeMs: number; mtimeMs: number; size: number }): 'none' | 'reset' | 'head' {
    if (this.ino === undefined) return 'none';
    if (st.ino !== this.ino) return 'reset';
    const born = this.birthtimeMs > 0 && st.birthtimeMs > 0 && st.birthtimeMs !== this.birthtimeMs;
    const written = st.mtimeMs !== this.mtimeMs;
    if (!born && !written) return 'none';
    if (!this.head) return 'none';
    const curHead = readAt(fd, 0, this.head.length);
    if (curHead.equals(this.head)) return 'none';
    const curAfter = this.afterNl ? this.readAfterNl(fd, st.size, curHead, this.headNl, this.afterNl.length) : null;
    if (isTitleOnlyRewriteMatch(this.head, this.headNl, this.afterNl, curHead, curAfter, st.size, this.offset)) {
      this.head = curHead;
      return 'head';
    }
    return 'reset';
  }

  private async replacedAsync(fh: FileHandle, st: { ino: number; birthtimeMs: number; mtimeMs: number; size: number }): Promise<'none' | 'reset' | 'head'> {
    if (this.ino === undefined) return 'none';
    if (st.ino !== this.ino) return 'reset';
    const born = this.birthtimeMs > 0 && st.birthtimeMs > 0 && st.birthtimeMs !== this.birthtimeMs;
    const written = st.mtimeMs !== this.mtimeMs;
    if (!born && !written) return 'none';
    if (!this.head) return 'none';
    const curHead = await readAtAsync(fh, 0, this.head.length);
    if (curHead.equals(this.head)) return 'none';
    const curAfter = this.afterNl ? await this.readAfterNlAsync(fh, st.size, curHead, this.headNl, this.afterNl.length) : null;
    if (isTitleOnlyRewriteMatch(this.head, this.headNl, this.afterNl, curHead, curAfter, st.size, this.offset)) {
      this.head = curHead;
      return 'head';
    }
    return 'reset';
  }

  read(): TailRead {
    let fd: number;
    try {
      fd = openSync(this.path, 'r');
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code === 'ENOENT') return { lines: [], reset: false, missing: true, more: false };
      throw err;
    }
    try {
      const st = fstatSync(fd);
      let reset = false;
      const status = this.replaced(fd, st);
      const headChanged = status === 'head';
      if (status === 'reset' || st.size < this.offset) {
        this.offset = 0;
        this.pending.reset();
        this.resetHead();
        reset = true;
      }
      this.ino = st.ino;
      this.birthtimeMs = st.birthtimeMs;
      this.size = st.size;
      this.mtimeMs = st.mtimeMs;
      // O começo só é relido enquanto o arquivo ainda não chegou a HEAD_BYTES (ou falta amostra pós-linha 1).
      const headLen = Math.min(st.size, HEAD_BYTES);
      if (!this.head || this.head.length < headLen || this.needAfterNl(st.size)) this.captureHead(fd, st.size);
      const avail = st.size - this.offset;
      if (avail <= 0) return { lines: [], reset, missing: false, more: false, ...(headChanged ? { headChanged: true } : {}) };
      const len = Math.min(avail, this.maxChunk);
      const chunk = Buffer.allocUnsafe(len);
      const n = readSync(fd, chunk, 0, len, this.offset);
      this.offset += n;
      const lines = this.consumeChunk(chunk.subarray(0, n));
      return { lines, reset, missing: false, more: avail > len, ...(headChanged ? { headChanged: true } : {}) };
    } finally {
      closeSync(fd);
    }
  }

  /** Versão assíncrona de `read()` (reutiliza o mesmo LineBuffer e detecção de troca). */
  async readAsync(): Promise<TailRead> {
    let fh: FileHandle;
    try {
      fh = await open(this.path, 'r');
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code === 'ENOENT') return { lines: [], reset: false, missing: true, more: false };
      throw err;
    }
    try {
      const st = await fh.stat();
      let reset = false;
      const status = await this.replacedAsync(fh, st);
      const headChanged = status === 'head';
      if (status === 'reset' || st.size < this.offset) {
        this.offset = 0;
        this.pending.reset();
        this.resetHead();
        reset = true;
      }
      this.ino = st.ino;
      this.birthtimeMs = st.birthtimeMs;
      this.size = st.size;
      this.mtimeMs = st.mtimeMs;
      const headLen = Math.min(st.size, HEAD_BYTES);
      if (!this.head || this.head.length < headLen || this.needAfterNl(st.size)) await this.captureHeadAsync(fh, st.size);
      const avail = st.size - this.offset;
      if (avail <= 0) return { lines: [], reset, missing: false, more: false, ...(headChanged ? { headChanged: true } : {}) };
      const len = Math.min(avail, this.maxChunk);
      const chunk = Buffer.allocUnsafe(len);
      const { bytesRead: n } = await fh.read(chunk, 0, len, this.offset);
      this.offset += n;
      const lines = this.consumeChunk(chunk.subarray(0, n));
      return { lines, reset, missing: false, more: avail > len, ...(headChanged ? { headChanged: true } : {}) };
    } finally {
      await fh.close();
    }
  }
}
