// Gerencia apenas os hooks do Habblaud no settings.json do usuário do Command Code.
import { mkdirSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';
import { tr } from '../shared/i18n';
import { recordOf } from '../server/sources/commandcode/parser';
import { quotePath, readSettings, writeSettings } from './statusline-install';

const EVENTS = ['SessionStart', 'PreToolUse', 'PostToolUse', 'Stop'];
const HOOK_MARK = /[\\/]habblaud-commandcode[\\/]+hook\.mjs["']?\s*$/;
const HOOK = fileURLToPath(new URL('../mod/habblaud-commandcode/hook.mjs', import.meta.url));
const HANDLER = { type: 'command', command: `node ${quotePath(HOOK)}`, timeout: 5 };

function ours(value: unknown): boolean {
  const command = recordOf(value)?.command;
  return typeof command === 'string' && HOOK_MARK.test(command);
}

function validPort(port: unknown): port is number {
  return typeof port === 'number' && Number.isInteger(port) && port > 0 && port < 65_536;
}

async function main() {
  const { values, positionals } = parseArgs({ allowPositionals: true, options: {
    'dry-run': { type: 'boolean' }, port: { type: 'string' }, help: { type: 'boolean', short: 'h' },
  } });
  if (values.help) {
    console.log(tr('Uso: npm run commandcode:<install|uninstall|status> [-- --dry-run --port <n>]'));
    return;
  }
  const [action] = positionals;
  if (positionals.length !== 1 || (action !== 'install' && action !== 'uninstall' && action !== 'status')) {
    throw new Error(tr('diga o que fazer: install, uninstall ou status.'));
  }
  const explicitPort = values.port === undefined ? undefined : Number(values.port);
  if (explicitPort !== undefined && !validPort(explicitPort)) {
    throw new Error(tr('--port precisa de um número entre 1 e 65535.'));
  }

  const home = process.env.HOME || homedir();
  const path = join(home, '.commandcode', 'settings.json');
  const config = join(home, '.habblaud', 'commandcode-hook.json');
  const current = readSettings(path);
  if ('error' in current) throw new Error(`${path}: ${current.error}`);
  const hooks = recordOf(current.settings.hooks);
  if (!hooks && current.settings.hooks !== undefined) throw new Error(tr('hooks fora do formato esperado; nada foi alterado'));
  const next = { ...hooks };
  const changed: string[] = [];
  for (const event of EVENTS) {
    const groups = hooks?.[event];
    if (groups !== undefined && !Array.isArray(groups)) throw new Error(tr('hooks fora do formato esperado; nada foi alterado'));
    const updated: unknown[] = [];
    let installed = false;
    for (const group of groups ?? []) {
      const item = recordOf(group);
      const handlers = item?.hooks;
      if (!Array.isArray(handlers) || !handlers.some(ours)) {
        updated.push(group);
        continue;
      }
      if (action === 'status') {
        installed = true;
        break;
      }
      const remaining = handlers.filter((handler) => !ours(handler));
      if (remaining.length) updated.push({ ...item, hooks: remaining });
      else if (action === 'install' && !installed && item?.matcher === undefined) {
        updated.push({ hooks: [HANDLER] });
        installed = true;
      }
    }
    if (action === 'status') {
      console.log(`${event}: ${installed ? tr('instalado') : tr('não instalado')}`);
      continue;
    }
    if (action === 'install' && !installed) updated.push({ hooks: [HANDLER] });
    if (JSON.stringify(updated) === JSON.stringify(groups ?? [])) continue;
    changed.push(event);
    if (updated.length) next[event] = updated;
    else delete next[event];
  }

  const saved = readSettings(config);
  if (action === 'install' && 'error' in saved) throw new Error(`${config}: ${saved.error}`);
  const savedPort = 'settings' in saved ? saved.settings.port : undefined;
  const envPort = Number(process.env.HABBLAUD_PORT);
  const port = explicitPort ?? (validPort(savedPort) ? savedPort : validPort(envPort) ? envPort : 4747);
  if (action === 'status') {
    let state = tr('fora do ar');
    try {
      const res = await fetch(`http://127.0.0.1:${port}/api/health`, { signal: AbortSignal.timeout(1_500), redirect: 'error' });
      if (res.ok) state = (await res.json())?.commandcodeEvents
        ? tr('recebendo os eventos do Command Code')
        : tr('no ar, mas sem a fonte do Command Code (os eventos são ignorados)');
      else await res.body?.cancel();
    } catch { /* Sem servidor de saúde acessível. */ }
    console.log(`http://127.0.0.1:${port}: ${state}`);
    return;
  }

  if (changed.length) {
    const settings = { ...current.settings };
    if (Object.keys(next).length) settings.hooks = next;
    else delete settings.hooks;
    for (const event of changed) console.log(`${path}: ${action === 'install' ? '+ ' : '- '}${event}`);
    if (action === 'install' && values['dry-run']) console.log(`  ${JSON.stringify(HANDLER)}`);
    if (!values['dry-run']) {
      mkdirSync(dirname(path), { recursive: true });
      const backup = writeSettings(path, settings, current.raw, new Date());
      if (backup) console.log(tr('Backup: {0}', [backup]));
    }
  }
  if (action === 'install' && 'settings' in saved && savedPort !== port) {
    console.log(`${config}: ${JSON.stringify({ port })}`);
    if (!values['dry-run']) {
      mkdirSync(dirname(config), { recursive: true });
      writeSettings(config, { port }, saved.raw, new Date());
    }
  }
  if (values['dry-run']) console.log(tr('Simulação: nenhum arquivo foi gravado.'));
  else if (action === 'install') {
    console.log(tr('O Command Code confia automaticamente nos hooks do usuário; não é preciso aprová-los.'));
  }
}

main().catch((err: Error) => {
  console.error(err.message);
  process.exitCode = 1;
});
