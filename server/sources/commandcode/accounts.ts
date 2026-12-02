import { lstatSync } from 'node:fs';
import { homedir } from 'node:os';
import { basename, join, resolve } from 'node:path';
import { unbrand } from '../../../shared/i18n';
import { ACCOUNT_COLORS, expandHome, type DetectedAccount } from '../../accounts/detect';

export const COMMANDCODE_PROJECTS = 'projects';

/** Só consulta projects/ na pasta padrão ou nas pastas configuradas. */
export function discoverCommandCodeDirs(env: NodeJS.ProcessEnv = process.env, home = env.HOME || homedir()): string[] {
  const override = env.HABBLAUD_COMMANDCODE_DIRS?.split(',').map((p) => p.trim()).filter(Boolean);
  const dirs = override?.length ? override.map((p) => expandHome(p, home)) : [join(home, '.commandcode')];
  return [...new Set(dirs.map((dir) => resolve(dir)))].filter((dir) => {
    try { return lstatSync(join(dir, COMMANDCODE_PROJECTS)).isDirectory(); }
    catch { return false; }
  });
}

export function detectCommandCodeAccounts(dirs: readonly string[], taken: readonly DetectedAccount[] = []): DetectedAccount[] {
  const ids = new Set(taken.map((a) => a.id));
  const shorts = new Set(taken.map((a) => a.short.toUpperCase()));
  const colors = new Set(taken.map((a) => a.color));
  return dirs.map((dir, i) => {
    const base = basename(dir);
    let id = base;
    for (let n = 2; ids.has(id); n++) id = `${base}~${n}`;
    ids.add(id);
    const short = [...'QABCDEFGHIJKLMNOPQRSTUVWXYZ'].find((s) => !shorts.has(s)) ?? '?';
    shorts.add(short);
    const color = ACCOUNT_COLORS.find((c) => !colors.has(c)) ?? ACCOUNT_COLORS[i % ACCOUNT_COLORS.length];
    colors.add(color);
    return { id, provider: 'commandcode', configDir: dir, short, name: unbrand('Command Code'), color };
  });
}
