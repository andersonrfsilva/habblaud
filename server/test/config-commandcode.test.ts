import { mkdtempSync, mkdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { expect, it } from 'vitest';
import { loadConfig } from '../config';

it('liga a fonte por padrão, sem contas até aparecer projects, e aceita desligar', () => {
  const HOME = mkdtempSync(join(tmpdir(), 'commandcode-config-'));
  const env = { HOME, HABBLAUD_IN_DOCKER: '0' };
  try {
    expect(loadConfig(env, [])).toMatchObject({ commandcode: true, commandcodeDirs: [] });
    const dir = join(HOME, '.commandcode');
    mkdirSync(join(dir, 'projects'), { recursive: true });
    expect(loadConfig(env, []).commandcodeDirs).toEqual([dir]);
    expect(loadConfig({ ...env, HABBLAUD_COMMANDCODE: '0' }, [])).toMatchObject({ commandcode: false, commandcodeDirs: [] });
  } finally {
    rmSync(HOME, { recursive: true, force: true });
  }
});
