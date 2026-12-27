// Blocos ricos do omp nas respostas (`:::nome Título` … `:::`). A gramática segue
// packages/tui/src/text/markdown/directives.ts do omp; o Zaplaud tem a mesma em MarkdownDirectives.kt.

export type DirectiveKind = 'note' | 'tip' | 'important' | 'warning' | 'caution' | 'insight' | 'details' | 'group' | 'panel' | 'list';

const KINDS = new Map<string, DirectiveKind>([
  ['note', 'note'], ['info', 'note'], ['tip', 'tip'], ['hint', 'tip'], ['important', 'important'],
  ['warning', 'warning'], ['warn', 'warning'], ['caution', 'caution'], ['danger', 'caution'], ['error', 'caution'],
  ['insight', 'insight'], ['details', 'details'], ['fold', 'details'],
  ['tabs', 'group'], ['columns', 'group'], ['cards', 'group'], ['grid', 'group'],
  ['tab', 'panel'], ['column', 'panel'], ['card', 'panel'],
  ['steps', 'list'], ['timeline', 'list'], ['stats', 'list'], ['metrics', 'list'], ['tree', 'list'],
]);

const OPENER_RE = /^ {0,3}(:{3,})[ \t]*([A-Za-z][A-Za-z0-9-]*)(?=[ \t[]|$)(.*)$/;
const CLOSER_RE = /^ {0,3}(:{3,})[ \t]*$/;
const FENCE_RE = /^ {0,3}(?:(`{3,})[^`]*|(~{3,}).*)$/;
const FENCE_END_RE = /^ {0,3}(`{3,}|~{3,})[ \t]*$/;

/** Linha que abre um bloco do omp; nome desconhecido não abre nada. */
export function directiveAt(line: string): { colons: number; kind: DirectiveKind; title: string } | undefined {
  const m = OPENER_RE.exec(line);
  const kind = m && KINDS.get(m[2].toLowerCase());
  if (!m || !kind) return undefined;
  const title = m[3].trim();
  return { colons: m[1].length, kind, title: title.startsWith('[') && title.endsWith(']') ? title.slice(1, -1).trim() : title };
}

/**
 * Índice da linha que fecha o bloco aberto em `at` com `colons` dois-pontos; `lines.length` se ele não fechou
 * (resposta ainda sendo escrita). Um fechamento encerra o bloco mais interno com o mesmo número de `:`, senão o mais
 * interno com menos; dentro de cercas de código nada conta.
 */
export function directiveEnd(lines: readonly string[], at: number, colons: number): number {
  const open = [colons];
  let fence: string | undefined;
  for (let i = at + 1; i < lines.length; i++) {
    const line = lines[i];
    if (fence) {
      const end = FENCE_END_RE.exec(line)?.[1];
      if (end && end[0] === fence[0] && end.length >= fence.length) fence = undefined;
      continue;
    }
    const start = FENCE_RE.exec(line);
    if (start) {
      fence = start[1] ?? start[2];
      continue;
    }
    const n = CLOSER_RE.exec(line)?.[1].length;
    if (n) {
      let k = open.lastIndexOf(n);
      if (k < 0) k = open.findLastIndex((c) => c < n);
      if (k === 0) return i;
      if (k > 0) open.length = k;
    } else {
      const m = OPENER_RE.exec(line);
      if (m) open.push(m[1].length);
    }
  }
  return lines.length;
}

/** Texto sem as linhas `:::`, para prévias de uma frase: o título vira um parágrafo próprio. */
export function stripDirectives(text: string): string {
  if (!text.includes(':::')) return text;
  return text
    .split('\n')
    .map((line) => {
      if (CLOSER_RE.test(line)) return '';
      const d = directiveAt(line);
      return d ? `\n${d.title}\n` : line;
    })
    .join('\n');
}
