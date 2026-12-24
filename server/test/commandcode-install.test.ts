import { execFile } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { promisify } from 'node:util';
import { expect, it, vi } from 'vitest';
import { tempDir } from './fixtures';

const SCRIPT = fileURLToPath(new URL('../../scripts/commandcode-install.ts', import.meta.url));
const MOD = fileURLToPath(new URL('../../mod/habblaud-commandcode/habblaud.ts', import.meta.url));
const exec = promisify(execFile);
// Cada caso abre vários processos do Node: com a máquina carregada, passam dos 5 s padrão.
vi.setConfig({ testTimeout: 30_000 });

async function run(home: string, ...args: string[]) {
  const { stdout } = await exec(process.execPath, ['--import', 'tsx', SCRIPT, ...args], {
    env: { ...process.env, HOME: home, HABBLAUD_LANG: 'pt-BR', HABBLAUD_PORT: '' },
  });
  return stdout;
}

it('instala o loader do mod sem duplicar, grava a porta e tira só os hooks de shell antigos do Habblaud', async () => {
  const tmp = tempDir();
  const modFile = join(tmp.dir, '.commandcode', 'mods', 'habblaud.ts');
  const settings = join(tmp.dir, '.commandcode', 'settings.json');
  const config = join(tmp.dir, '.habblaud', 'commandcode-mod.json');
  const read = (file: string) => JSON.parse(readFileSync(file, 'utf8'));
  try {
    expect(await run(tmp.dir, 'install', '--port', '13747', '--dry-run')).toContain('mod instalado');
    expect(readdirSync(tmp.dir)).toEqual([]);

    const thirdParty = { matcher: 'SHELL', hooks: [{ type: 'command', command: 'other-hook' }] };
    const old = { type: 'command', command: `node "/x/mod/habblaud-commandcode/hook.mjs"`, timeout: 5 };
    mkdirSync(dirname(settings), { recursive: true });
    const raw = JSON.stringify({ theme: 'dark', hooks: { SessionStart: [{ hooks: [old] }], PreToolUse: [thirdParty, { hooks: [old, { type: 'command', command: 'mine' }] }] } });
    writeFileSync(settings, raw);

    expect(await run(tmp.dir, 'install', '--port', '13747')).toContain('hooks de shell antigos do Habblaud removidos');
    const content = readFileSync(modFile, 'utf8');
    expect(content.split('\n')[0]).toBe('// @habblaud-managed-commandcode-mod');
    expect(content).toContain(`export { default } from ${JSON.stringify(pathToFileURL(MOD).href)};`);
    expect(read(config)).toEqual({ port: 13747 });
    expect(read(settings)).toEqual({ theme: 'dark', hooks: { PreToolUse: [thirdParty, { hooks: [{ type: 'command', command: 'mine' }] }] } });
    const backup = readdirSync(dirname(settings)).find((name) => /^settings\.json\.habblaud-backup-/.test(name));
    expect(readFileSync(join(dirname(settings), backup!), 'utf8')).toBe(raw);

    const again = await run(tmp.dir, 'install', '--port', '13747');
    expect(again).toContain('o mod já está instalado e atualizado');
    expect(readdirSync(join(tmp.dir, '.commandcode', 'mods'))).toEqual(['habblaud.ts']);
    expect(readdirSync(dirname(settings)).filter((n) => n.includes('backup'))).toHaveLength(1);
    expect(await run(tmp.dir, 'status', '--port', '1')).toMatch(/instalado \(aponta para este repositório\)/);

    // Mod de terceiros e outros arquivos na pasta ficam; uninstall só tira o do Habblaud.
    writeFileSync(join(dirname(modFile), 'outro.ts'), 'export default () => {};\n');
    await run(tmp.dir, 'uninstall');
    expect(existsSync(modFile)).toBe(false);
    expect(readdirSync(dirname(modFile))).toEqual(['outro.ts']);
    expect(existsSync(settings)).toBe(true);

    writeFileSync(modFile, 'export default () => {};\n');
    await run(tmp.dir, 'uninstall');
    expect(readFileSync(modFile, 'utf8')).toBe('export default () => {};\n');
    await expect(run(tmp.dir, 'install')).rejects.toThrow(/não é do Habblaud/);
  } finally {
    tmp.cleanup();
  }
});

it('preserva loader e porta quando as configurações do Command Code são inválidas', async () => {
  const tmp = tempDir();
  try {
    await run(tmp.dir, 'install', '--port', '13747');
    const modFile = join(tmp.dir, '.commandcode', 'mods', 'habblaud.ts');
    const oldLoader = `${readFileSync(modFile, 'utf8')}// versão anterior\n`;
    writeFileSync(modFile, oldLoader);
    writeFileSync(join(tmp.dir, '.commandcode', 'settings.json'), '{"hooks":[]}');
    await expect(run(tmp.dir, 'install', '--port', '13748')).rejects.toThrow(/hooks fora do formato/);
    expect(readFileSync(modFile, 'utf8')).toBe(oldLoader);
    expect(JSON.parse(readFileSync(join(tmp.dir, '.habblaud', 'commandcode-mod.json'), 'utf8'))).toEqual({ port: 13747 });
  } finally {
    tmp.cleanup();
  }
});

it('status consulta a saúde do servidor sem gravar nada', async () => {
  const tmp = tempDir();
  const server = createServer((req, res) => {
    if (req.url !== '/api/health') return void res.writeHead(404).end();
    res.end('{"commandcodeEvents":true}');
  });
  try {
    mkdirSync(join(tmp.dir, '.commandcode'));
    await new Promise<void>((ok) => server.listen(0, '127.0.0.1', ok));
    const status = await run(tmp.dir, 'status', '--port', String((server.address() as AddressInfo).port));
    expect(status).toMatch(/habblaud\.ts: não instalado/);
    expect(status).toMatch(/recebendo os eventos do Command Code/);
    expect(readdirSync(join(tmp.dir, '.commandcode'))).toEqual([]);
  } finally {
    server.closeAllConnections();
    await new Promise<void>((ok) => server.close(() => ok()));
    tmp.cleanup();
  }
});
