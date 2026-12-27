// Entregas: o fim de cada pedido em que um agente trabalhou, do jeito que um BA receberia. Lidas dos transcripts das
// sessões recentes (o histórico do terminal): um pedido começa num prompt seu e termina no prompt seguinte (ou no fim
// do arquivo, se o agente não está mais trabalhando). Vira entrega quando o agente usou ferramentas e respondeu.
// - manchete: a primeira frase da resposta; resumo: o último parágrafo em texto corrido (o "em linguagem simples");
// - anexos: os arquivos do SendUserFile (com a legenda) e os links para imagem/PDF/vídeo/página na resposta, mais as
//   duas últimas telas capturadas no pedido (as imagens que já vêm dentro do transcript).
// Cada transcript é relido só quando muda (mtime/tamanho). Os anexos ganham ids opacos: o navegador nunca vê caminhos.
import { createHash } from 'node:crypto';
import { statSync } from 'node:fs';
import { homedir } from 'node:os';
import { isAbsolute, join, normalize } from 'node:path';
import { stripDirectives } from '../../shared/directives';
import { tr } from '../../shared/i18n';
import { historyWindow } from '../sources/history';
import type { DeliveryAttachment, DeliveryInfo, Provider, RecentSession, TerminalEntry } from '../../shared/types';
import type { TerminalParser } from '../sources/terminal';
import { FileTail } from '../sources/tail';
import { checkFile, DELIVERY_EXTENSIONS, fileType, pathProblem } from './files';

/** Quanto do fim de cada transcript entra (os pedidos mais antigos de uma sessão longa ficam de fora). */
export const TAIL_BYTES = 6 * 1024 * 1024;
export const MAX_SESSIONS = 30;
export const MAX_DELIVERIES = 60;
/** Teto de anexos guardados (ids opacos que continuam valendo entre listagens) e de bytes das capturas entre eles. */
export const MAX_ATTACHMENTS = 3000;
export const MAX_CAPTURE_BYTES = 96 * 1024 * 1024;
/** Janela larga para achar uma sessão que ficou fora da listagem padrão (as 30 mais recentes não a incluem). */
const WIDE_WINDOW = historyWindow(Number.MAX_SAFE_INTEGER);
const CAPTURES_PER_DELIVERY = 2;
/** Só os últimos pedidos de cada conversa guardam as telas capturadas (base64): o resto da memória fica de fora. */
const TURNS_WITH_CAPTURES = 4;
const HEADLINE_MAX = 180;
const SUMMARY_MAX = 600;
const REQUEST_MAX = 240;
const MIN_TEXT = 30;
const EDIT_TOOLS = new Set(['Edit', 'Write', 'MultiEdit', 'NotebookEdit', 'apply_patch']);
/** Caminhos de arquivo citados na resposta, em links markdown ou soltos: as mesmas extensões que `fileType` aceita. */
const EXT = `(?:${DELIVERY_EXTENSIONS.join('|')})`;
const LINK_RE = new RegExp(`\\]\\(\\s*(?:<([^>\\n]+?\\.${EXT})>|([^)\\s>]+?\\.${EXT}))(?::\\d+)?\\s*\\)`, 'gi');
const BARE_RE = new RegExp(`(?:^|[\\s(\`"'])((?:~?/|[A-Za-z]:[\\\\/])[^\\s\`"'()<>]+?\\.${EXT})(?=$|[\\s\`"'),.;:!?])`, 'gim');

export interface SessionSource {
  path: string;
  createParser: () => TerminalParser;
}

export interface DeliveryIndexOptions {
  sessions: (window?: { limit: number; maxAgeMs: number }) => Promise<RecentSession[]>;
  resolve: (account: string, sessionId: string) => SessionSource | undefined;
  /** O agente está no meio de um pedido (o último pedido ainda não é entrega). */
  isBusy: (agentId: string) => boolean;
  agentName?: (agentId: string) => string | undefined;
  /** O arquivo (caminho do projeto, no host) existe? Padrão: o disco do servidor; no Docker, mapear ou aceitar. */
  exists?: (path: string) => boolean;
  /** Teto de bytes de capturas guardadas (padrão MAX_CAPTURE_BYTES; os testes baixam). */
  maxCaptureBytes?: number;
  /** Nome e aparência do agente da sessão, mesmo depois que ele saiu do escritório. */
  lastSeen?: (account: string, sessionId: string) => { name: string; appearance: NonNullable<DeliveryInfo['appearance']> } | undefined;
}

/** Entrega pronta e os anexos que ela deixa guardados (só entram no mapa se a entrega sobreviver ao corte). */
interface Built {
  info: DeliveryInfo;
  stored: Array<[string, StoredAttachment]>;
}

export type StoredAttachment =
  | { kind: 'capture'; type: string; data: Buffer; name: string }
  | { kind: 'file'; path: string; name: string; type: string };

interface Turn {
  start: TerminalEntry & { kind: 'user' };
  tools: number;
  edited: Set<string>;
  /** Resposta final: os blocos de texto depois da última ferramenta (OMP manda vários), unidos por linha em branco. */
  text: string;
  textAt: number;
  parts: Map<string, string>;
  afterTool: boolean;
  /** Erro ou interrupção (omp) sem texto depois: o pedido não foi concluído. */
  failed: boolean;
  files: Array<{ path: string; caption?: string }>;
  captures: Array<{ type: string; data: string }>;
  /** O transcript marca o motivo de parada (Claude Code): só vale entrega o texto que encerrou a vez (end_turn). */
  marksStop: boolean;
  ended: boolean;
}

interface Parsed {
  mtimeMs: number;
  size: number;
  /** Pedidos terminados (o último também, se o arquivo acabou depois dele). */
  turns: Turn[];
  /** O último pedido do arquivo (pode estar em andamento). */
  last?: Turn;
}

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec | undefined => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : undefined);

function stripMarkdown(s: string): string {
  return s
    .replace(/`{3}[\s\S]*?`{3}/g, ' ')
    .replace(/!\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
    .replace(/`([^`]+)`/g, '$1')
    .replace(/(\*\*|__)(.+?)\1/g, '$2')
    .replace(/(^|\s)[*_](\S[^*_]*?)[*_](?=\s|$|[.,;:!?])/g, '$1$2')
    .replace(/^\s{0,3}(#{1,6}|>|[-*+]|\d+[.)])\s+/gm, '')
    .replace(/\s+/g, ' ')
    .trim();
}

function cut(s: string, max: number): string {
  if (s.length <= max) return s;
  const head = s.slice(0, max - 1);
  const sp = head.lastIndexOf(' ');
  return `${(sp > max * 0.6 ? head.slice(0, sp) : head).replace(/[\s,;:.-]+$/, '')}…`;
}

function paragraphs(text: string): string[] {
  return stripDirectives(text.replace(/`{3}[\s\S]*?`{3}/g, '\n\n'))
    .split(/\n\s*\n/)
    .map((p) => p.trim())
    .filter(Boolean);
}

const isProse = (p: string) => !/^(\||#|>|[-*+]\s|\d+[.)]\s|`{3})/.test(p) && !/^[A-Z_ ]+:\s/.test(p);

/** Primeira frase da resposta (a manchete), sem markdown. */
export function headlineOf(text: string): string {
  const first = paragraphs(text).find(isProse) ?? paragraphs(text)[0] ?? '';
  const plain = stripMarkdown(first);
  const m = /^(.+?[.!?])(\s|$)/.exec(plain);
  return cut(m ? m[1] : plain, HEADLINE_MAX);
}

/** Começo da resposta em texto corrido (primeiro parágrafo de prosa, sem markdown), para caber num aviso. */
export function excerptOf(text: string, max = 160): string {
  const first = paragraphs(text).find(isProse) ?? paragraphs(text)[0] ?? '';
  return cut(stripMarkdown(first), max);
}

/** Último parágrafo em texto corrido (o resumo em linguagem simples), se for diferente da manchete. */
export function summaryOf(text: string, headline: string): string | undefined {
  const paras = paragraphs(text).filter(isProse);
  const last = paras[paras.length - 1];
  if (!last || paras.length < 2) return undefined;
  const plain = stripMarkdown(last);
  if (plain.length < 60 || plain.startsWith(headline.replace(/…$/, ''))) return undefined;
  return cut(plain, SUMMARY_MAX);
}

/** Caminhos de arquivos citados na resposta (absolutos, `~/...` ou relativos à pasta do projeto). */
export function linkedFiles(text: string, project?: string, exists: (p: string) => boolean = p => 'path' in checkFile(p)): string[] {
  const out = new Set<string>();
  const add = (raw: string) => {
    let p = raw.trim();
    try {
      p = decodeURIComponent(p);
    } catch {
      // fica como veio
    }
    if (p.startsWith('file://')) p = p.slice(7).replace(/^\/([A-Za-z]:)/, '$1');
    // Esquema de URL (http:, mailto:...); uma letra só é unidade do Windows (C:\...), não esquema.
    if (/^[a-z][a-z0-9+.-]+:/i.test(p)) return;
    if (p.startsWith('~/')) p = join(homedir(), p.slice(2));
    // Caminho do Windows (C:\...) citado num servidor Linux ou macOS: não é arquivo daqui.
    if (/^[A-Za-z]:[\\/]/.test(p) && !isAbsolute(p)) return;
    if (!isAbsolute(p)) {
      if (!project) return;
      p = join(project, p);
    }
    p = normalize(p);
    if (!out.has(p) && !pathProblem(p) && exists(p)) out.add(p);
  };
  for (const m of text.matchAll(LINK_RE)) add(m[1] ?? m[2]);
  for (const m of text.matchAll(BARE_RE)) add(m[1]);
  return [...out];
}

function newTurn(start: TerminalEntry & { kind: 'user' }): Turn {
  return { start, tools: 0, edited: new Set(), text: '', textAt: start.at, parts: new Map(), afterTool: false, failed: false, files: [], captures: [], marksStop: false, ended: false };
}

/** Imagens dentro de resultados de ferramenta (capturas de tela), em ordem. */
function capturesIn(line: string): Array<{ type: string; data: string }> {
  if (!line.includes('"image"')) return [];
  let d: Rec | undefined;
  try {
    d = rec(JSON.parse(line));
  } catch {
    return [];
  }
  const content = rec(d?.message)?.content;
  if (d?.type !== 'user' || !Array.isArray(content)) return [];
  const out: Array<{ type: string; data: string }> = [];
  const take = (b: unknown) => {
    const src = rec(rec(b)?.source);
    if (rec(b)?.type === 'image' && src?.type === 'base64' && typeof src.data === 'string' && typeof src.media_type === 'string' && /^image\/(png|jpeg|webp|gif)$/.test(src.media_type)) {
      out.push({ type: src.media_type, data: src.data });
    }
  };
  for (const b of content) {
    if (rec(b)?.type === 'tool_result' && Array.isArray(rec(b)?.content)) (rec(b)!.content as unknown[]).forEach(take);
  }
  return out;
}

/** Arquivos mandados com SendUserFile (caminho e legenda). */
function sentFilesIn(line: string): Array<{ path: string; caption?: string }> {
  if (!line.includes('"SendUserFile"')) return [];
  let d: Rec | undefined;
  try {
    d = rec(JSON.parse(line));
  } catch {
    return [];
  }
  const content = rec(d?.message)?.content;
  if (d?.type !== 'assistant' || !Array.isArray(content)) return [];
  const out: Array<{ path: string; caption?: string }> = [];
  for (const b of content) {
    const r = rec(b);
    if (r?.type !== 'tool_use' || r.name !== 'SendUserFile') continue;
    const input = rec(r.input);
    const caption = typeof input?.caption === 'string' && input.caption.trim() ? input.caption.trim() : undefined;
    for (const f of Array.isArray(input?.files) ? input.files : []) if (typeof f === 'string') out.push({ path: f, caption });
  }
  return out;
}

/** Motivo de parada de uma linha de resposta do Claude Code ('end_turn', 'tool_use'...), se houver. */
function stopReasonOf(line: string): string | null | undefined {
  if (!line.includes('"stop_reason"')) return undefined;
  const m = /"stop_reason"\s*:\s*(null|"([a-z_]+)")/.exec(line);
  return m ? (m[2] ?? null) : undefined;
}

/** Lê o fim de um transcript e separa os pedidos. */
export function parseTurns(lines: Iterable<string>, parser: TerminalParser): { turns: Turn[]; last?: Turn } {
  const turns: Turn[] = [];
  let cur: Turn | undefined;
  for (const line of lines) {
    for (const e of parser.push(line)) {
      if (e.kind === 'user') {
        if (cur) turns.push(cur);
        cur = newTurn(e);
      } else if (!cur) continue;
      // `:plan` é o plano à espera de aprovação (Command Code): aparece na conversa, mas não é resposta.
      else if (e.kind === 'assistant' && !e.id.endsWith(':plan')) {
        // Blocos seguidos de texto (sem ferramenta no meio) formam a resposta; o id repetido troca o bloco, não soma.
        if (cur.afterTool) cur.parts.clear();
        cur.afterTool = false;
        cur.failed = false;
        cur.parts.set(e.id, e.text);
        cur.text = [...cur.parts.values()].join('\n\n');
        cur.textAt = e.at;
        const stop = stopReasonOf(line);
        if (stop !== undefined && stop !== null) {
          cur.marksStop = true;
          cur.ended = stop === 'end_turn';
        }
      } else if (e.kind === 'system') {
        // omp: `<msg>:err` (erro do modelo) e `<msg>:int` (interrompido pelo usuário).
        if (/:(err|int)$/.test(e.id)) {
          cur.failed = true;
          // O texto parcial da mensagem que falhou não se junta ao de uma nova tentativa.
          cur.parts.clear();
          cur.text = '';
        }
      } else if (e.kind === 'tool') {
        cur.afterTool = true;
        cur.tools++;
        if (EDIT_TOOLS.has(e.tool)) cur.edited.add(e.title);
      }
    }
    if (!cur) continue;
    cur.files.push(...sentFilesIn(line));
    const caps = capturesIn(line);
    if (caps.length) cur.captures = [...cur.captures, ...caps].slice(-CAPTURES_PER_DELIVERY);
  }
  return { turns, last: cur };
}

const shortId = (s: string) => createHash('sha256').update(s).digest('hex').slice(0, 20);
const baseName = (p: string) => p.split(/[\\/]/).pop() || p;

export class DeliveryIndex {
  private readonly cache = new Map<string, Parsed>();
  /** Ids opacos de anexo, do menos ao mais recentemente usado: listagens novas somam, não substituem (limite em remember). */
  private readonly files = new Map<string, StoredAttachment>();
  private captureBytes = 0;

  constructor(private readonly opts: DeliveryIndexOptions) {}

  /** Anexo pelo id opaco (de qualquer listagem recente, global ou de uma sessão). */
  attachment(id: string): StoredAttachment | undefined {
    const a = this.files.get(id);
    if (a) {
      this.files.delete(id);
      this.files.set(id, a);
    }
    return a;
  }

  private remember(id: string, a: StoredAttachment): void {
    const old = this.files.get(id);
    if (old?.kind === 'capture') this.captureBytes -= old.data.length;
    this.files.delete(id);
    this.files.set(id, a);
    if (a.kind === 'capture') this.captureBytes += a.data.length;
    for (const [k, v] of this.files) {
      if (this.files.size <= MAX_ATTACHMENTS && this.captureBytes <= (this.opts.maxCaptureBytes ?? MAX_CAPTURE_BYTES)) break;
      if (k === id) continue;
      this.files.delete(k);
      if (v.kind === 'capture') this.captureBytes -= v.data.length;
    }
  }

  /**
   * Sem `scope`: o feed global (as 30 sessões mais recentes, as 60 entregas mais novas). Com `scope`: só as entregas
   * dessa sessão (as 60 mais novas dela), calculadas antes e fora desses cortes; sessão desconhecida = lista vazia.
   */
  async list(scope?: { account: string; sessionId: string }): Promise<DeliveryInfo[]> {
    if (scope) return this.ofSession(scope.account, scope.sessionId);
    const sessions = (await this.opts.sessions()).slice(0, MAX_SESSIONS);
    const out: Built[] = [];
    const seen = new Set<string>();
    for (const s of sessions) {
      const src = this.opts.resolve(s.account, s.sessionId);
      if (!src) continue;
      seen.add(src.path);
      out.push(...this.deliveriesOf(s, src));
    }
    for (const path of this.cache.keys()) if (!seen.has(path)) this.cache.delete(path);
    return this.publish(out);
  }

  /** Corta nas mais novas e só então guarda os anexos, das mais antigas às mais novas (as novas ficam por último no LRU). */
  private publish(all: Built[]): DeliveryInfo[] {
    const kept = all.sort((a, b) => b.info.finishedAt - a.info.finishedAt).slice(0, MAX_DELIVERIES);
    for (let i = kept.length - 1; i >= 0; i--) for (const [aid, a] of kept[i].stored) this.remember(aid, a);
    return kept.map((b) => b.info);
  }

  private async ofSession(account: string, sessionId: string): Promise<DeliveryInfo[]> {
    const src = this.opts.resolve(account, sessionId);
    if (!src) return [];
    const match = (x: RecentSession) => x.account === account && x.sessionId === sessionId;
    let meta = (await this.opts.sessions()).find(match);
    // Fora das mais recentes: procura a sessão na lista inteira; sem metadados, o mínimo que o transcript permite.
    meta ??= (await this.opts.sessions(WIDE_WINDOW)).find(match);
    meta ??= { account, sessionId, projectDir: '', lastAt: 0, size: 0, open: false };
    return this.publish(this.deliveriesOf(meta, src));
  }

  private deliveriesOf(s: RecentSession, src: SessionSource): Built[] {
    const parsed = this.read(src);
    if (!parsed) return [];
    const busy = !!s.agentId && this.opts.isBusy(s.agentId);
    const turns = parsed.last && !busy ? [...parsed.turns, parsed.last] : parsed.turns;
    const out: Built[] = [];
    for (const t of turns) {
      const d = this.toDelivery(s, t);
      if (d) out.push(d);
    }
    return out;
  }

  private read(src: SessionSource): Parsed | undefined {
    let st: { mtimeMs: number; size: number };
    try {
      st = statSync(src.path);
    } catch {
      return undefined;
    }
    const cached = this.cache.get(src.path);
    if (cached && cached.mtimeMs === st.mtimeMs && cached.size === st.size) return cached;
    const tail = new FileTail(src.path);
    try {
      tail.seekTail(TAIL_BYTES);
      const lines: string[] = [];
      for (let i = 0; i < 64; i++) {
        const r = tail.read();
        lines.push(...r.lines);
        if (!r.more) break;
      }
      const { turns, last } = parseTurns(lines, src.createParser());
      for (const t of turns.slice(0, Math.max(0, turns.length - (last ? TURNS_WITH_CAPTURES - 1 : TURNS_WITH_CAPTURES)))) t.captures = [];
      const parsed: Parsed = { mtimeMs: st.mtimeMs, size: st.size, turns, last };
      this.cache.set(src.path, parsed);
      return parsed;
    } catch {
      return undefined;
    }
  }

  private toDelivery(s: RecentSession, t: Turn): Built | undefined {
    const text = t.text.trim();
    if (!t.tools || !text || t.failed || (t.marksStop && !t.ended)) return undefined;
    const id = `${s.account}:${s.sessionId}:${t.start.id}`;
    const attachments: DeliveryAttachment[] = [];
    const stored: Array<[string, StoredAttachment]> = [];
    // A legenda mais recente (não vazia) de cada arquivo vence; um link na resposta não apaga a legenda de um envio.
    const paths = new Map<string, string | undefined>();
    for (const f of t.files) if (!pathProblem(f.path)) paths.set(f.path, f.caption ?? paths.get(f.path));
    for (const p of linkedFiles(text, s.project, this.opts.exists)) if (!paths.has(p)) paths.set(p, undefined);
    for (const [path, caption] of paths) {
      const ft = fileType(path);
      if (!ft) continue;
      const aid = shortId(`${id}|${path}`);
      stored.push([aid, { kind: 'file', path, name: baseName(path), type: ft.type }]);
      attachments.push({ id: aid, name: baseName(path), kind: ft.kind, ...(caption ? { caption } : {}) });
    }
    // Resposta curta só vale com arquivo anexo (capturas somem dos pedidos antigos: não podem decidir).
    if (text.length < MIN_TEXT && !attachments.length) return undefined;
    t.captures.forEach((c, i) => {
      const aid = shortId(`${id}|capture|${i}`);
      const ext = c.type.split('/')[1] === 'jpeg' ? 'jpg' : c.type.split('/')[1];
      const name = `tela-${i + 1}.${ext}`;
      stored.push([aid, { kind: 'capture', type: c.type, data: Buffer.from(c.data, 'base64'), name }]);
      attachments.push({ id: aid, name, kind: 'image', caption: tr('Tela capturada pelo agente'), capture: true });
    });
    const headline = headlineOf(text);
    const summary = summaryOf(text, headline);
    const seen = this.opts.lastSeen?.(s.account, s.sessionId);
    const agentName = (s.agentId ? this.opts.agentName?.(s.agentId) : undefined) ?? seen?.name;
    const appearance = seen?.appearance;
    const provider: Provider | undefined = s.provider;
    const info: DeliveryInfo = {
      id,
      account: s.account,
      ...(provider && provider !== 'claude' ? { provider } : {}),
      sessionId: s.sessionId,
      ...(s.agentId ? { agentId: s.agentId } : {}),
      ...(agentName || s.title ? { agentName: agentName ?? s.title } : {}),
      ...(appearance ? { appearance } : {}),
      ...(s.project ? { project: s.project } : {}),
      request: cut(stripMarkdown(t.start.text), REQUEST_MAX),
      headline,
      ...(summary ? { summary } : {}),
      text: text.slice(0, 40_000),
      startedAt: t.start.at,
      finishedAt: t.textAt,
      tools: t.tools,
      edited: t.edited.size,
      attachments,
    };
    return { info, stored };
  }
}
