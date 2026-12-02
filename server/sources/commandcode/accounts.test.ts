import { mkdtempSync, mkdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, expect, it } from 'vitest';
import { detectCommandCodeAccounts, discoverCommandCodeDirs } from './accounts';

let home: string;
beforeEach(() => { home = mkdtempSync(join(tmpdir(), 'commandcode-accounts-')); });
afterEach(() => rmSync(home, { recursive: true, force: true }));

it('encontra apenas raízes configuradas com projects e elimina duplicadas', () => {
  const standard = join(home, '.commandcode');
  const a = join(home, 'a', '.commandcode');
  const b = join(home, 'b', '.commandcode');
  for (const dir of [standard, a, b]) mkdirSync(join(dir, 'projects'), { recursive: true });
  mkdirSync(join(home, 'other'));
  expect(discoverCommandCodeDirs({}, home)).toEqual([standard]);
  expect(discoverCommandCodeDirs({ HABBLAUD_COMMANDCODE_DIRS: `~/a/.commandcode, ~/other, ${b}, ${a}` }, home)).toEqual([a, b]);
  expect(detectCommandCodeAccounts([a, b]).map(({ id, short, provider }) => ({ id, short, provider }))).toEqual([
    { id: '.commandcode', short: 'Q', provider: 'commandcode' },
    { id: '.commandcode~2', short: 'A', provider: 'commandcode' },
  ]);
});
