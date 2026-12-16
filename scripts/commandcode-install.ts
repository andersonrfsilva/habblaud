// Instala (ou remove) o mod do Habblaud no Command Code. Roda no HOST, com tsx:
//
//   npm run commandcode:install     # grava ~/.commandcode/mods/habblaud.ts (um loader de uma linha) e a porta
//   npm run commandcode:uninstall   # apaga só esse arquivo
//   npm run commandcode:status      # diz se o arquivo existe, se aponta para este repositório e se o Habblaud responde
//   (opções: --dry-run, --port <n>)
//
// O arquivo gravado carrega o mod DESTE repositório (`export { default } from "file:///.../habblaud.ts"`): um
// `git pull` atualiza o mod sem reinstalar. Ele é reconhecido pela marca na primeira linha; um habblaud.ts sem a marca
// é de outra pessoa e nunca é sobrescrito nem apagado. A porta fica em ~/.habblaud/commandcode-mod.json, fora da pasta
// de mods (o Command Code recarrega o mod a cada arquivo gravado nela). O install também tira de
// ~/.commandcode/settings.json os hooks de shell que versões antigas do Habblaud gravavam (com backup), preservando
// os de terceiros.
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { parseArgs } from 'node:util';
import { tr } from '../shared/i18n';
import { recordOf } from '../server/sources/commandcode/parser';
import { readSettings, writeSettings } from './statusline-install';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
export const MOD_SOURCE = join(ROOT, 'mod', 'habblaud-commandcode', 'habblaud.ts');
/** Primeira linha do arquivo do Habblaud: é por ela que ele é reconhecido (instalar, atualizar, remover). */
export const MARK = '// @habblaud-managed-commandcode-mod';
/** Hooks de shell que versões antigas do Habblaud gravavam no settings.json; removidos no install. */
const OLD_HOOK = /[\\/]habblaud-commandcode[\\/]+hook\.mjs["']?\s*$/;

/** O conteúdo do loader: a marca e uma linha que reexporta o mod do repositório. */
export function loaderContent(sourcePath: string): string {
  return `${MARK}\n// Gerenciado pelo Habblaud (npm run commandcode:install / commandcode:uninstall): carrega o mod do repositório.\nexport { default } from ${JSON.stringify(pathToFileURL(sourcePath).href)};\n`;
}

const isOurs = (content: string) => content.split(/\r?\n/, 1)[0]?.trim() === MARK;

function oldHook(value: unknown): boolean {
  const command = recordOf(value)?.command;
  return typeof command === 'string' && OLD_HOOK.test(command);
}

function validPort(port: unknown): port is number {
  return typeof port === 'number' && Number.isInteger(port) && port > 0 && port < 65_536;
}

function readFile(path: string): string | undefined {
  try {
    return readFileSync(path, 'utf8');
  } catch {
    return undefined;
  }
}

/** settings.json sem os grupos de hooks de shell do Habblaud; undefined = nada a tirar. */
function withoutOldHooks(settings: Record<string, unknown>): Record<string, unknown> | undefined {
  const hooks = recordOf(settings.hooks);
  if (!hooks) {
    if (settings.hooks !== undefined) throw new Error(tr('hooks fora do formato esperado; nada foi alterado'));
    return undefined;
  }
  const next: Record<string, unknown> = {};
  let changed = false;
  for (const [event, groups] of Object.entries(hooks)) {
    if (!Array.isArray(groups)) {
      next[event] = groups;
      continue;
    }
    const kept: unknown[] = [];
    for (const group of groups) {
      const item = recordOf(group);
      const handlers = item?.hooks;
      if (!Array.isArray(handlers) || !handlers.some(oldHook)) {
        kept.push(group);
        continue;
      }
      changed = true;
      const remaining = handlers.filter((h) => !oldHook(h));
      if (remaining.length) kept.push({ ...item, hooks: remaining });
    }
    if (kept.length) next[event] = kept;
  }
  if (!changed) return undefined;
  const out = { ...settings };
  if (Object.keys(next).length) out.hooks = next;
  else delete out.hooks;
  return out;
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
  const dryRun = values['dry-run'] === true;
  const home = process.env.HOME || homedir();
  const modFile = join(home, '.commandcode', 'mods', 'habblaud.ts');
  const config = join(home, '.habblaud', 'commandcode-mod.json');
  const saved = readSettings(config);
  if (action === 'install' && 'error' in saved) throw new Error(`${config}: ${saved.error}`);
  const savedPort = 'settings' in saved ? saved.settings.port : undefined;
  const envPort = Number(process.env.HABBLAUD_PORT);
  const port = explicitPort ?? (validPort(savedPort) ? savedPort : validPort(envPort) ? envPort : 4747);
  const current = readFile(modFile);
  const content = loaderContent(MOD_SOURCE);

  if (action === 'status') {
    const state = current === undefined ? tr('não instalado')
      : !isOurs(current) ? tr('existe um habblaud.ts que não é do Habblaud')
        : current === content ? tr('instalado (aponta para este repositório)')
          : tr('instalado, mas aponta para outro repositório (rode o install de novo)');
    console.log(`${modFile}: ${state}`);
    let health = tr('fora do ar');
    try {
      const res = await fetch(`http://127.0.0.1:${port}/api/health`, { signal: AbortSignal.timeout(1_500), redirect: 'error' });
      if (res.ok) health = (await res.json())?.commandcodeEvents
        ? tr('recebendo os eventos do Command Code')
        : tr('no ar, mas sem a fonte do Command Code (os eventos são ignorados)');
      else await res.body?.cancel();
    } catch { /* Sem servidor de saúde acessível. */ }
    console.log(`http://127.0.0.1:${port}: ${health}`);
    return;
  }

  if (action === 'uninstall') {
    if (current === undefined) console.log(`${modFile}: ${tr('não havia nada a remover')}`);
    else if (!isOurs(current)) console.log(`${modFile}: ${tr('o arquivo que existe não é do Habblaud; deixei como está')}`);
    else {
      console.log(`${modFile}: ${tr('mod removido')}`);
      if (!dryRun) rmSync(modFile);
    }
    if (dryRun) console.log(tr('Simulação: nenhum arquivo foi gravado.'));
    return;
  }

  if (current !== undefined && !isOurs(current)) throw new Error(`${modFile}: ${tr('já existe um habblaud.ts que não é do Habblaud; não vou sobrescrevê-lo')}`);
  const settingsPath = join(home, '.commandcode', 'settings.json');
  const settings = readSettings(settingsPath);
  if ('error' in settings) throw new Error(`${settingsPath}: ${settings.error}`);
  const cleaned = withoutOldHooks(settings.settings);
  const nextConfig = savedPort !== port || !existsSync(config)
    ? { ...('settings' in saved ? saved.settings : {}), port }
    : undefined;

  if (current === content) console.log(`${modFile}: ${tr('o mod já está instalado e atualizado')}`);
  else {
    console.log(`${modFile}: ${current === undefined ? tr('mod instalado') : tr('mod atualizado (aponta para este repositório)')}`);
    if (!dryRun) {
      mkdirSync(dirname(modFile), { recursive: true });
      writeFileSync(modFile, content, { mode: 0o644 });
    }
  }
  if (nextConfig) {
    console.log(`${config}: ${JSON.stringify({ port })}`);
    if (!dryRun) {
      mkdirSync(dirname(config), { recursive: true });
      writeSettings(config, nextConfig, 'settings' in saved ? saved.raw : undefined, new Date());
    }
  }
  if (cleaned) {
    console.log(`${settingsPath}: ${tr('hooks de shell antigos do Habblaud removidos')}`);
    if (!dryRun) {
      const backup = writeSettings(settingsPath, cleaned, settings.raw, new Date());
      if (backup) console.log(tr('Backup: {0}', [backup]));
    }
  }
  if (dryRun) console.log(tr('Simulação: nenhum arquivo foi gravado.'));
  else console.log(tr('Abra uma sessão nova do Command Code para carregar o mod. Permissões pelo escritório (opcional): HABBLAUD_COMMANDCODE_PERMISSOES=1 no ambiente do `command-code`.'));
}

main().catch((err: Error) => {
  console.error(err.message);
  process.exitCode = 1;
});
