// Catálogo de skills do Command Code: o `cmd` não o expõe aos mods, então é lido das pastas que ele lê.
import { closeSync, openSync, readdirSync, readSync, existsSync, statSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { OMP_SKILL_DESCRIPTION_MAX, OMP_SKILLS_MAX, parseOmpSkillName, type OmpSkill } from '../../shared/omp-events';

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
