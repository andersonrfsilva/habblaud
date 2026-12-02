import { execFile } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { expect, it } from 'vitest';
import { tempDir } from './fixtures';

const SCRIPT = fileURLToPath(new URL('../../scripts/commandcode-install.ts', import.meta.url));
const exec = promisify(execFile);

async function install(home: string, ...args: string[]) {
  const { stdout } = await exec(process.execPath, ['--import', 'tsx', SCRIPT, ...args], {
    env: { ...process.env, HOME: home, HABBLAUD_LANG: 'pt-BR' },
  });
  return stdout;
}

it('instala, atualiza só a porta, preserva outros hooks e remove só os do Habblaud', async () => {
  const tmp = tempDir();
  const path = join(tmp.dir, '.commandcode', 'settings.json');
  const config = join(tmp.dir, '.habblaud', 'commandcode-hook.json');
  const read = (file: string) => JSON.parse(readFileSync(file, 'utf8'));
  try {
    expect(await install(tmp.dir, 'install', '--port', '13747', '--dry-run')).toContain('+ SessionStart');
    expect(readdirSync(tmp.dir)).toEqual([]);
    expect(await install(tmp.dir, 'install', '--port', '13747')).toMatch(/confia automaticamente|automatically trusts/);
    const installed = read(path);
    expect(Object.keys(installed.hooks)).toEqual(['SessionStart', 'PreToolUse', 'PostToolUse', 'Stop']);
    for (const [group] of Object.values(installed.hooks) as Array<Array<{ hooks: unknown[] }>>) {
      expect(group).toEqual({ hooks: [{ type: 'command', command: expect.stringMatching(/^node ".*habblaud-commandcode[\\/]hook\.mjs"$/), timeout: 5 }] });
    }
    expect(read(config)).toEqual({ port: 13747 });
    const beforePortChange = statSync(path).mtimeMs;
    await install(tmp.dir, 'install', '--port', '13748');
    expect(statSync(path).mtimeMs).toBe(beforePortChange);
    expect(read(config)).toEqual({ port: 13748 });

    const thirdParty = { matcher: 'SHELL', hooks: [{ type: 'command', command: 'other-hook' }] };
    const original = { theme: 'dark', hooks: { PreToolUse: [thirdParty], Custom: [thirdParty] } };
    const raw = JSON.stringify(original);
    writeFileSync(path, raw);
    const mtime = statSync(path).mtimeMs;
    await install(tmp.dir, 'install', '--dry-run');
    expect(statSync(path).mtimeMs).toBe(mtime);
    expect(readFileSync(path, 'utf8')).toBe(raw);
    expect(readdirSync(dirname(path))).toEqual(['settings.json']);

    await install(tmp.dir, 'install');
    const combined = read(path);
    expect(combined.hooks.PreToolUse).toEqual([thirdParty, installed.hooks.PreToolUse[0]]);
    expect(combined).toMatchObject({ theme: original.theme, hooks: { Custom: [thirdParty] } });
    const backup = readdirSync(dirname(path)).find((name) => /^settings\.json\.habblaud-backup-/.test(name));
    expect(readFileSync(join(dirname(path), backup!), 'utf8')).toBe(raw);
    await install(tmp.dir, 'install');
    expect(read(path)).toEqual(combined);
    expect(readdirSync(dirname(path))).toHaveLength(2);

    combined.hooks.PreToolUse[0].hooks.push(installed.hooks.PreToolUse[0].hooks[0]);
    writeFileSync(path, JSON.stringify(combined));
    await install(tmp.dir, 'uninstall');
    expect(read(path)).toEqual(original);
    expect(existsSync(join(dirname(path), 'trusted-hooks.json'))).toBe(false);
  } finally {
    tmp.cleanup();
  }
});

it('status consulta a saúde do servidor sem instalar hooks', async () => {
  const tmp = tempDir();
  const server = createServer((req, res) => {
    if (req.url !== '/api/health') return void res.writeHead(404).end();
    res.end('{"commandcodeEvents":true}');
  });
  try {
    mkdirSync(join(tmp.dir, '.commandcode'));
    await new Promise<void>((ok) => server.listen(0, '127.0.0.1', ok));
    const status = await install(tmp.dir, 'status', '--port', String((server.address() as AddressInfo).port));
    expect(status).toMatch(/SessionStart: (não instalado|not installed)/);
    expect(status).toMatch(/recebendo os eventos do Command Code|receiving Command Code events/);
    expect(readdirSync(join(tmp.dir, '.commandcode'))).toEqual([]);
  } finally {
    server.closeAllConnections();
    await new Promise<void>((ok) => server.close(() => ok()));
    tmp.cleanup();
  }
});
