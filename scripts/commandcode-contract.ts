// Confere se o `command-code` instalado ainda oferece o que o mod do Habblaud usa. Roda no HOST, com tsx:
//   npm run commandcode:contract        # sai 0 (tudo presente), 1 (lista o que falta) ou 2 (não deu para conferir)
// O CLI só roda dentro do bwrap, com a raiz só de leitura, casa vazia e sem rede: sem conta e sem inferência.
import { spawnSync } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import { dirname, isAbsolute, join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { findExecutable, isExecutableFile } from '../server/claude-bin';
import { parseCommandCodeModels } from '../shared/commandcode-events';
import { tr } from '../shared/i18n';

/** O que o mod (mod/habblaud-commandcode/habblaud.ts) usa do CLI: atualizar aqui quando o mod mudar. */
export const METHODS = [
  'cwd', 'hooks', 'on', 'sendUserMessage', 'isIdle', 'setModel', 'setEffort', 'getModel', 'getEffort', 'getContextUsage', 'exec',
  'sessions.compact', 'clock.every', 'clock.after', 'model.complete',
];
export const HOOKS = ['onSessionStart', 'onSessionEnd', 'shouldStopAfterTurn', 'beforeToolCall', 'onTurnEnd', 'onPermissionRequest', 'appendSystemPrompt', 'beforeModelRequest', 'transformInput'];
export const EVENTS = [
  'run_start', 'run_end', 'run_error', 'interrupted', 'tool_queued', 'tool_running', 'tool_completed', 'tool_errored', 'tool_denied', 'interaction_requested', 'interaction_resolved',
  'tool_hook_blocked', 'text_delta', 'subagent_start', 'subagent_progress', 'subagent_stop', 'compaction_start', 'compaction_done',
  'message_end', 'stream_restart',
  'model_request_end', 'model_request_start',
];

/** Ferramentas que o mod responde pelo app (modo plano). */
export const TOOLS = ['enter_plan_mode', 'exit_plan_mode', 'plan_review'];
/** Conferidos só no texto do bundle: `session` nasce sem valor na carga do mod e `onDrained` é uma opção. */
export const FEATURES: Record<string, RegExp> = {
  'session.appendCustomEntry': /appendCustomEntry:__name\(\(\{customType:/,
  'sendUserMessage.onDrained': /onDrained:[\w$]+\.onDrained/,
};
// Os nomes entre aspas são os que sobrevivem à minificação do bundle.
const NESTED: Record<string, RegExp> = {
  'sessions.compact': /"requireService"\),[\w$]+=__name\(\(\)=>\(\{compact:/,
  'clock.every': /clock:\{every:/,
  'clock.after': /"every"\),after:/,
  'model.complete': /model:\{complete:/,
};
const API_ANCHOR = '"hooks"),addTool:';

export interface Contract {
  methods: readonly string[];
  hooks: readonly string[];
  events: readonly string[];
  models: readonly string[];
  /** Membros vistos pela sonda num mod carregado de verdade; sem isso, os métodos são lidos no bundle. */
  loaded?: readonly string[];
  tools?: readonly string[];
  features?: Record<string, RegExp>;
}

const escape = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** O que o texto do bundle (e a lista de modelos) não oferece mais. Vazio = contrato de pé. */
export function missingContract(bundle: string, { methods, hooks, events, models, loaded, tools = [], features = {} }: Contract): string[] {
  // Só o trecho que monta o objeto `cmd`: nomes como `on` e `exec` aparecem no bundle inteiro.
  const at = bundle.indexOf(API_ANCHOR);
  const api = at < 0 ? '' : bundle.slice(Math.max(0, at - 1_500), at + 8_000);
  const hasMethod = (name: string): boolean => {
    if (loaded) return loaded.includes(name);
    const nested = NESTED[name];
    return nested ? nested.test(bundle) : new RegExp(`[{,](?:get )?${escape(name)}[:(,}]`).test(api);
  };
  const hasName = (name: string) => new RegExp(`(["'\`])${escape(name)}\\1|[{,.]${escape(name)}(?![\\w$])`).test(bundle);
  const missing = [
    ...methods.filter((m) => !hasMethod(m)).map((m) => tr('método {0}', [m])),
    ...hooks.filter((h) => !hasName(h)).map((h) => tr('hook {0}', [h])),
    ...events.filter((e) => !hasName(e)).map((e) => tr('evento {0}', [e])),
    ...tools.filter((t) => !hasName(t)).map((t) => tr('ferramenta {0}', [t])),
    ...Object.entries(features).filter(([, re]) => !re.test(bundle)).map(([name]) => tr('método {0}', [name])),
  ];
  if (hooks.includes('beforeToolCall') && !/\.beforeToolCall\(\{[\s\S]{0,400}?\.result(?![\w$])/.test(bundle)) missing.push(tr('beforeToolCall não aceita mais `result`'));
  if (!models.length) missing.push(tr('nenhum modelo em `--list-models`'));
  return missing;
}

const PROBE_MARK = 'HABBLAUD_PROBE ';
const PROBE = `export default function (cmd) {
  const found = ${JSON.stringify(METHODS)}.filter((path) => {
    let at = cmd;
    return path.split('.').every((key) => at && key in at && ((at = at[key]), true));
  });
  process.stderr.write(${JSON.stringify(PROBE_MARK)} + JSON.stringify(found) + '\\n');
}
`;

/** Argumentos do bwrap: nada do ambiente, da conta ou da rede chega ao CLI, e nada do que ele grava sobra. */
function sandbox(bin: string, probe: string): string[] {
  const account = join(homedir(), '.commandcode');
  return [
    '--ro-bind', '/', '/', '--dev', '/dev', '--proc', '/proc', '--tmpfs', '/tmp',
    ...(existsSync(account) ? ['--tmpfs', account] : []),
    '--ro-bind', probe, '/tmp/probe.ts',
    '--clearenv', '--setenv', 'PATH', process.env.PATH ?? '', '--setenv', 'HOME', '/tmp',
    '--unshare-pid', '--unshare-net', '--die-with-parent', '--chdir', '/tmp', bin,
  ];
}

function main(): number {
  const cannot = (reason: string) => (console.error(tr('Não deu para conferir: {0}', [reason])), 2);
  const override = process.env.HABBLAUD_COMMANDCODE_BIN?.trim();
  const bin = override ? (isAbsolute(override) && isExecutableFile(override) ? override : undefined) : findExecutable('command-code');
  if (!bin) return cannot(tr('CLI não encontrado (HABBLAUD_COMMANDCODE_BIN ou `command-code` no PATH)'));
  const bwrap = findExecutable('bwrap');
  if (!bwrap) return cannot(tr('`bwrap` não encontrado no PATH'));
  const bundlePath = join(dirname(realpathSync(bin)), 'cli.mjs');
  if (!existsSync(bundlePath)) return cannot(tr('bundle não encontrado: {0}', [bundlePath]));

  const dir = mkdtempSync(join(tmpdir(), 'habblaud-cc-contract-'));
  try {
    const probe = join(dir, 'probe.ts');
    writeFileSync(probe, PROBE);
    const run = (...args: string[]) => spawnSync(bwrap, [...sandbox(bin, probe), ...args], { encoding: 'utf8', timeout: 60_000 });

    const version = run('--version');
    if (version.status !== 0) return cannot(version.stderr?.trim() || version.error?.message || tr('o CLI não respondeu no isolamento'));
    console.log(`command-code ${version.stdout.trim()} (${bin})`);

    const list = run('--list-models');
    const models = list.status === 0 ? parseCommandCodeModels(list.stdout) : [];
    console.log(tr('Executado: `--list-models` no isolamento, {0} modelos.', [models.length]));

    // Sem conta o CLI para antes de carregar mods; se um dia carregar, a resposta vale mais que o texto do bundle.
    const out = run('--mod', '/tmp/probe.ts', '-p', 'sonda').stderr ?? '';
    const line = out.split('\n').find((l) => l.startsWith(PROBE_MARK));
    const loaded = line ? (JSON.parse(line.slice(PROBE_MARK.length)) as string[]) : undefined;
    console.log(loaded
      ? tr('Executado: mod de sonda carregado; métodos conferidos no objeto `cmd`.')
      : tr('Só lido: o CLI não carregou o mod de sonda sem conta; métodos conferidos no texto do bundle.'));
    console.log(tr('Só lido: hooks, eventos e o `result` de beforeToolCall, no texto do bundle.'));

    const missing = missingContract(readFileSync(bundlePath, 'utf8'), { methods: METHODS, hooks: HOOKS, events: EVENTS, models, loaded, tools: TOOLS, features: FEATURES });
    if (!missing.length) {
      console.log(tr('Contrato do mod presente neste CLI.'));
      return 0;
    }
    console.log(tr('Falta neste CLI:'));
    for (const item of missing) console.log(`- ${item}`);
    return 1;
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) process.exitCode = main();
