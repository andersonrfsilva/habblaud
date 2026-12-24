// Catálogo de skills do Command Code: o `cmd` não o expõe aos mods, então é lido das pastas que ele lê.
import { closeSync, openSync, readdirSync, readSync, existsSync, statSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { OMP_SKILL_DESCRIPTION_MAX, OMP_SKILLS_MAX, parseOmpCommandName, parseOmpSkillName, OMP_COMMANDS_MAX, type OmpSkill } from '../../shared/omp-events';

/** O frontmatter vem no começo: não lê o resto de um SKILL.md grande. */
const HEAD_BYTES = 16 * 1024;

/** `chave: valor` do frontmatter, com aspas, bloco (`>`, `|`) ou continuação indentada, em uma linha. */
function field(lines: readonly string[], key: string): string {
  const at = lines.findIndex((l) => l.startsWith(`${key}:`));
  if (at < 0) return '';
  let value = lines[at]!.slice(key.length + 1).trim();
  if (/^[>|][+-]?$/.test(value)) value = '';
  for (let i = at + 1; i < lines.length && /^(\s|$)/.test(lines[i]!); i++) value += ` ${lines[i]!.trim()}`;
  value = value.trim();
  const quoted = /^(["'])([\s\S]*)\1$/.exec(value);
  if (quoted) value = quoted[1] === '"' ? quoted[2]!.replace(/\\(["\\])/g, '$1') : quoted[2]!.replace(/''/g, "'");
  return value.replace(/[\p{Cc}\p{Zl}\p{Zp}\s]+/gu, ' ').trim();
}

function readSkill(dir: string): OmpSkill | undefined {
  // statSync segue o link: só vale quando ele leva a uma pasta que existe.
  if (!statSync(dir).isDirectory()) return;
  const file = join(dir, 'SKILL.md');
  if (!statSync(file).isFile()) return;
  const buffer = Buffer.alloc(HEAD_BYTES);
  const fd = openSync(file, 'r');
  let length: number;
  try {
    length = readSync(fd, buffer, 0, HEAD_BYTES, 0);
  } finally {
    closeSync(fd);
  }
  const front = /^\uFEFF?---\r?\n([\s\S]*?)\r?\n---/.exec(buffer.toString('utf8', 0, length))?.[1]?.split(/\r?\n/);
  if (!front) return;
  const name = parseOmpSkillName(field(front, 'name'));
  if (!name) return;
  const description = field(front, 'description').slice(0, OMP_SKILL_DESCRIPTION_MAX).trim();
  return description ? { name, description } : { name };
}

function gitRoot(cwd: string): string | undefined {
  for (let dir = cwd; ; dir = dirname(dir)) {
    if (existsSync(join(dir, '.git'))) return dir;
    if (dirname(dir) === dir) return;
  }
}

/** Skills do usuário, da raiz do Git e do `cwd`, nesta ordem: a de depois vence a de mesmo nome. */
export function readSkills(home: string, cwd: string): OmpSkill[] {
  const bases = [home, gitRoot(cwd), cwd].filter((b): b is string => !!b);
  const found = new Map<string, OmpSkill>();
  for (const base of new Set(bases)) {
    for (const root of ['.agents', '.commandcode']) {
      let entries: string[];
      try {
        entries = readdirSync(join(base, root, 'skills')).sort();
      } catch {
        continue;
      }
      for (const entry of entries) {
        try {
          const skill = readSkill(join(base, root, 'skills', entry));
          if (skill) found.set(skill.name, skill);
        } catch {
          // skill ilegível ou link quebrado: fica de fora
        }
      }
    }
  }
  return [...found.values()].sort((a, b) => a.name.localeCompare(b.name)).slice(0, OMP_SKILLS_MAX);
}

/** Comandos do CLI com forma de uma linha, úteis à distância (os que só abrem tela ou seletor ficam de fora). */
const CLI_COMMANDS: readonly OmpSkill[] = [
  { name: 'compact', description: 'Compactar o histórico da conversa' },
  { name: 'model', description: 'Trocar o modelo: /model <id>' },
  { name: 'effort', description: 'Definir o nível de raciocínio: /effort <nível>' },
  { name: 'context', description: 'Mostrar o uso da janela de contexto' },
  { name: 'init', description: 'Criar o AGENTS.md do projeto' },
  { name: 'review', description: 'Revisar um pull request: /review [número]' },
  { name: 'pr-comments', description: 'Buscar os comentários do PR da branch atual' },
  { name: 'rename', description: 'Renomear a sessão: /rename <nome>' },
  { name: 'goal', description: 'Definir um objetivo: /goal <objetivo|clear|status>' },
];
/** Nomes do próprio CLI: vencem um arquivo do usuário de mesmo nome (um `share.md` publicaria a conversa). */
const CLI_NAMES = new Set(
  ('init import exit quit reload help clear new share taste learn-taste skills resume sessions rename name fork clone memory unshare connect provider model ' +
    'mods config effort agents design mcp plugins compact compact-mode autocompact rewind tree login logout feedback issue terminal-setup ide add-dir worktree ' +
    'review plan plans plan-review mode context status usage theme language upgrade extra learn courses update trace session-file copy hotkeys changelog ' +
    'todos rc statusline pr-comments goal btw').split(' '),
);

/** A primeira linha com texto, sem o frontmatter nem a marcação de título, lista ou citação. */
function commandDescription(file: string): string {
  const buffer = Buffer.alloc(HEAD_BYTES);
  const fd = openSync(file, 'r');
  let length: number;
  try {
    length = readSync(fd, buffer, 0, HEAD_BYTES, 0);
  } finally {
    closeSync(fd);
  }
  const text = buffer.toString('utf8', 0, length);
  const front = /^\uFEFF?---\r?\n([\s\S]*?)\r?\n---/.exec(text);
  const described = front ? field(front[1]!.split(/\r?\n/), 'description') : '';
  const line = described || (text.slice(front?.[0].length ?? 0).split('\n').map((l) => l.replace(/^\s*(#{1,6}|>|[-*+])\s*/, '').trim()).find(Boolean) ?? '');
  return line.replace(/[\p{Cc}\p{Zl}\p{Zp}\s]+/gu, ' ').trim().slice(0, OMP_SKILL_DESCRIPTION_MAX).trim();
}

function walkCommands(dir: string, found: Map<string, OmpSkill>, depth = 0): void {
  let entries: string[];
  try {
    entries = readdirSync(dir).sort();
  } catch {
    return;
  }
  for (const entry of entries) {
    try {
      const path = join(dir, entry);
      const stat = statSync(path);
      // O teto de profundidade corta link que volta para a própria pasta.
      if (stat.isDirectory()) {
        if (depth < 4) walkCommands(path, found, depth + 1);
      } else if (stat.isFile() && entry.endsWith('.md')) {
        const name = parseOmpCommandName(entry.slice(0, -3));
        if (!name || CLI_NAMES.has(name.toLowerCase())) continue;
        const description = commandDescription(path);
        found.set(name, description ? { name, description } : { name });
      }
    } catch {
      // comando ilegível ou link quebrado: fica de fora
    }
  }
}

/** Os comandos curados do CLI e os do usuário e do projeto (`.commandcode/commands`, como o `cmd` os lê). */
export function readCommands(home: string, cwd: string): OmpSkill[] {
  const found = new Map<string, OmpSkill>();
  for (const base of new Set([home, cwd])) walkCommands(join(base, '.commandcode', 'commands'), found);
  return [...CLI_COMMANDS, ...[...found.values()].sort((a, b) => a.name.localeCompare(b.name))].slice(0, OMP_COMMANDS_MAX);
}
