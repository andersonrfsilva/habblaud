// Nomes dos personagens, persistidos por sessão/subagente em <dataDir>/names.json para manter o nome entre reinícios.
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';
import { parseAppearanceParts, parseSeed, type AppearanceParts } from '../../shared/appearance';
import { pickName, type PersonName } from '../../shared/names';
import { errMsg, log } from '../log';
import { tr } from '../../shared/i18n';

interface StoredName {
  name: string;
  look: 'f' | 'm';
  seed?: number;
  parts?: AppearanceParts;
  at: number;
}


interface NamesFile {
  version: 1;
  names: Record<string, StoredName>;
}


const MAX_ENTRIES = 4000;
const MAX_AGE_MS = 60 * 24 * 3_600_000;

export class NameStore {
  private names = new Map<string, StoredName>();
  private timer: ReturnType<typeof setTimeout> | null = null;
  private readonly now: () => number;

  /** `file` null = só em memória (testes ou diretório de dados indisponível). */
  constructor(
    private readonly file: string | null,
    opts: { now?: () => number } = {},
  ) {
    this.now = opts.now ?? Date.now;
  }

  load(): void {
    if (!this.file) return;
    try {
      const j = JSON.parse(readFileSync(this.file, 'utf8')) as Partial<NamesFile>;
      for (const [key, v] of Object.entries(j.names ?? {})) {
        if (v && typeof v.name === 'string' && (v.look === 'f' || v.look === 'm')) {
          const seed = parseSeed(v.seed);
          const parts = v.parts === undefined ? undefined : parseAppearanceParts(v.parts);
          this.names.set(key, { name: v.name, look: v.look, at: typeof v.at === 'number' ? v.at : 0,
            ...(seed !== null ? { seed, ...(parts && Object.keys(parts).length ? { parts } : {}) } : {}) });
        }
      }
    } catch (err) {
      if ((err as NodeJS.ErrnoException).code !== 'ENOENT') log.warn(tr('names.json ilegível ({0}); começando do zero.', [errMsg(err)]));
    }
  }

  /** Nome de `key`: o persistido, se não colidir com `used`; senão um novo do pool. */
  assign(key: string, used: ReadonlySet<string>): PersonName {
    const stored = this.names.get(key);
    if (stored && !used.has(stored.name)) {
      stored.at = this.now();
      this.scheduleFlush();
      return { name: stored.name, look: stored.look };
    }
    const person = pickName(key, used);
    this.remember(key, person);
    return person;
  }

  /** Associa `person` a mais uma chave (ex.: a sessão nova depois de um /clear). */
  remember(key: string, person: PersonName, appearance?: { seed: number; parts?: AppearanceParts }): void {
    this.names.set(key, { name: person.name, look: person.look, at: this.now(), ...(appearance ? { seed: appearance.seed, ...(appearance.parts ? { parts: { ...appearance.parts } } : {}) } : {}) });
    this.scheduleFlush();
  }

  get(key: string): PersonName | undefined {
    const s = this.names.get(key);
    return s ? { name: s.name, look: s.look } : undefined;
  }

  appearance(key: string): { seed: number; parts?: AppearanceParts } | undefined {
    const stored = this.names.get(key);
    return stored?.seed === undefined ? undefined : { seed: stored.seed, ...(stored.parts ? { parts: { ...stored.parts } } : {}) };
  }

  setAppearance(key: string, appearance: { seed: number; parts?: AppearanceParts }): void {
    const stored = this.names.get(key);
    if (stored) this.remember(key, stored, appearance);
  }


  private scheduleFlush(): void {
    if (!this.file || this.timer) return;
    this.timer = setTimeout(() => {
      this.timer = null;
      this.flush();
    }, 2_000);
    this.timer.unref?.();
  }

  flush(): void {
    if (this.timer) clearTimeout(this.timer);
    this.timer = null;
    if (!this.file) return;
    const now = this.now();
    const fresh = <T extends { at: number }>(m: Map<string, T>): [string, T][] =>
      [...m]
        .filter(([, v]) => now - v.at < MAX_AGE_MS)
        .sort((a, b) => b[1].at - a[1].at)
        .slice(0, MAX_ENTRIES);
    const kept = fresh(this.names);
    this.names = new Map(kept);
    const data: NamesFile = { version: 1, names: Object.fromEntries(kept) };
    try {
      mkdirSync(dirname(this.file), { recursive: true });
      const tmp = `${this.file}.${process.pid}.tmp`;
      writeFileSync(tmp, JSON.stringify(data));
      renameSync(tmp, this.file);
      log.clearOnce('names-write');
    } catch (err) {
      log.warnOnce('names-write', tr('Não foi possível gravar {0} ({1}); os nomes valem só nesta execução.', [this.file, errMsg(err)]));
    }
  }
}
