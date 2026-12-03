import { describeTool, SPECIAL, type ActivityDescription } from '../../../shared/activity';
import type { Activity, AgentStats } from '../../../shared/types';
import { oneLine } from '../terminal';
import { COMMANDCODE_SESSION_ID } from '../../../shared/commandcode-events';

export { COMMANDCODE_SESSION_ID };

type RecordValue = Record<string, unknown>;
const ENTRY_ID = /^[0-9a-f]{8}$/i;
const TITLE_MAX = 90;
const DENIED = 'Permission denied by the user.';

export function recordOf(value: unknown): RecordValue | undefined {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as RecordValue : undefined;
}

export function stringOf(value: unknown): string | undefined {
  return typeof value === 'string' && value.trim() ? value : undefined;
}

export function decode(raw: string): RecordValue | undefined {
  try { return recordOf(JSON.parse(raw)); } catch { return undefined; }
}

export function timeOf(value: unknown): number | undefined {
  const at = typeof value === 'string' ? Date.parse(value) : value;
  return typeof at === 'number' && Number.isFinite(at) && at >= 0 ? at : undefined;
}

function numberOf(value: unknown): number | undefined {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0 ? value : undefined;
}

export interface CommandCodeHead {
  id: string;
  cwd: string;
  startedAt?: number;
}

export function parseCommandCodeHead(raw: string): CommandCodeHead | undefined {
  const row = decode(raw);
  const id = stringOf(row?.id);
  const cwd = stringOf(row?.cwd);
  return row?.type === 'session' && id && COMMANDCODE_SESSION_ID.test(id) && cwd
    ? { id, cwd, startedAt: timeOf(row.timestamp) }
    : undefined;
}

export function commandCodeTitle(value: unknown): string | undefined {
  const text = stringOf(value);
  return text ? oneLine(text, TITLE_MAX) || undefined : undefined;
}

export interface CommandCodeMessage {
  id: string;
  parentId: string | null;
  role: 'user' | 'assistant';
  source?: string;
  at?: number;
  blocks: RecordValue[];
  model?: string;
  effort?: string;
  usage?: RecordValue;
}

export function commandCodeMessage(row: RecordValue | undefined): CommandCodeMessage | undefined {
  if (row?.type !== 'message') return;
  const id = stringOf(row.id);
  const parentId = row.parentId;
  const message = recordOf(row.message);
  if (!id || !ENTRY_ID.test(id) || (parentId !== null && (typeof parentId !== 'string' || !ENTRY_ID.test(parentId))) ||
      (message?.role !== 'user' && message?.role !== 'assistant') || !Array.isArray(message.content)) return;
  const meta = recordOf(message.meta);
  return {
    id, parentId, role: message.role, source: stringOf(meta?.source), at: timeOf(meta?.createdAt) ?? timeOf(row.timestamp),
    blocks: message.content.filter((b): b is RecordValue => !!recordOf(b)),
    model: stringOf(row.model), effort: stringOf(row.effort), usage: recordOf(row.usage),
  };
}

export function commandCodeResultText(content: unknown): string {
  if (!Array.isArray(content)) return '';
  return content.flatMap((block) => block?.type === 'text' && typeof block.text === 'string' ? [block.text] : []).join('\n');
}

export function commandCodeResultError(block: RecordValue, text: string): boolean {
  return block.is_error === true || text.trim() === DENIED;
}

export function commandCodeTool(name: string): string {
  switch (name) {
    case 'read_file': return 'Read';
    case 'write_file': return 'Write';
    case 'shell_command': return 'Bash';
    default: return name;
  }
}

interface Branch {
  title?: string;
  model?: string;
  effort?: string;
  lastAt?: number;
  turnAt?: number;
  stats: AgentStats;
  contextTokens?: number;
}

export interface CommandCodeState {
  head?: CommandCodeHead;
  current: Branch;
  latestId?: string;
  branches: Map<string, Branch>;
  tools: Map<string, string>;
}

const EMPTY: Branch = { stats: { toolCalls: 0, tokensIn: 0, tokensOut: 0, subagents: 0 } };

export function createCommandCodeState(head?: CommandCodeHead): CommandCodeState {
  return { head, current: EMPTY, branches: new Map(), tools: new Map() };
}

interface ParseContext {
  idPrefix: string;
  now: number;
  activities?: boolean;
}

interface LineResult {
  activities: Activity[];
  status?: 'working' | 'idle';
  changed: boolean;
}

export function parseCommandCodeLine(state: CommandCodeState, raw: string, ctx: ParseContext): LineResult {
  const row = decode(raw);
  const result: LineResult = { activities: [], changed: false };
  const msg = commandCodeMessage(row);
  if (!msg) {
    if (!row || typeof row.type !== 'string' || row.type === 'message' || row.type === 'session') return result;
    const id = stringOf(row.id);
    const parentId = stringOf(row.parentId);
    const linkedId = id && ENTRY_ID.test(id) && (row.parentId === null || (parentId && ENTRY_ID.test(parentId))) ? id : undefined;
    if (linkedId && state.branches.has(linkedId)) return result;
    const branch = linkedId ? (parentId ? state.branches.get(parentId) ?? EMPTY : EMPTY) : state.current;
    const model = row.type === 'model_change' ? stringOf(row.model) : undefined;
    if (!linkedId && !model) return result;
    const next = model ? { ...branch, model, effort: stringOf(row.effort) ?? branch.effort } : branch;
    const key = linkedId ?? state.latestId;
    // Metadados sem efeitos ainda podem ser o pai da próxima mensagem.
    if (key) state.branches.set(key, next);
    state.latestId = key;
    result.changed = state.current !== next;
    state.current = next;
    return result;
  }
  if (state.branches.has(msg.id)) return result;
  const branch = msg.parentId ? state.branches.get(msg.parentId) ?? EMPTY : state.latestId ? EMPTY : state.current;
  const at = msg.at ?? branch.lastAt ?? state.head?.startedAt ?? ctx.now;
  const next = { ...branch, lastAt: Math.max(branch.lastAt ?? at, at) };
  const push = (suffix: string, desc: ActivityDescription, tool?: string, error?: boolean) => {
    result.activities.push({ ...desc, id: `${ctx.idPrefix}:${msg.id}:${suffix}`, at, tool, error });
  };

  let calls = 0;
  let reply: string | undefined;
  let denied = false;
  for (const [i, block] of msg.blocks.entries()) {
    const suffix = String(i);
    if (msg.role === 'assistant') {
      if (block.type === 'tool_use') {
        const name = stringOf(block.name);
        if (!name) continue;
        calls++;
        if (ctx.activities !== false) {
          const id = stringOf(block.id);
          if (id) state.tools.set(id, name);
          push(suffix, describeTool(commandCodeTool(name), block.input), name);
        }
      } else if (block.type === 'thinking' && ctx.activities !== false) {
        push(suffix, SPECIAL.think());
      } else if (block.type === 'text') {
        const text = stringOf(block.text);
        if (!text) continue;
        reply = text;
        if (ctx.activities !== false) push(suffix, SPECIAL.respond(text));
      }
    } else if (block.type === 'tool_result') {
      const text = commandCodeResultText(block.content);
      denied ||= text.trim() === DENIED;
      if (ctx.activities !== false && commandCodeResultError(block, text)) {
        const name = state.tools.get(stringOf(block.tool_use_id) ?? '');
        const desc = text.trim() === DENIED ? SPECIAL.rejected(name) : SPECIAL.error(name, text);
        push(suffix, desc, name, true);
      }
    } else if (block.type === 'text' && msg.source !== 'tool' && stringOf(block.text)) {
      if (msg.source !== 'steering') next.title ??= commandCodeTitle(block.text);
      next.turnAt ??= at;
    }
  }

  if (msg.role === 'assistant') {
    const input = numberOf(msg.usage?.inputTokens);
    const output = numberOf(msg.usage?.outputTokens);
    const cost = numberOf(msg.usage?.costUsd);
    if (calls || input !== undefined || output !== undefined || cost !== undefined) {
      next.stats = {
        ...branch.stats, toolCalls: branch.stats.toolCalls + calls,
        // Command Code informa a entrada total; cacheReadTokens é parte dela.
        tokensIn: branch.stats.tokensIn + (input ?? 0), tokensOut: branch.stats.tokensOut + (output ?? 0),
        ...(cost !== undefined ? { costUSD: Math.round(((branch.stats.costUSD ?? 0) + cost) * 1e6) / 1e6 } : {}),
      };
    }
    next.contextTokens = input ?? branch.contextTokens;
    next.model = msg.model ?? branch.model;
    next.effort = msg.effort ?? branch.effort;
    if (calls) next.turnAt ??= at;
    else if (reply) {
      if (ctx.activities !== false) {
        const last = result.activities.at(-1);
        if (last?.kind === 'respond') last.finalReply = true;
        if (next.turnAt !== undefined) push('end', SPECIAL.turnDone(Math.max(0, at - next.turnAt)));
      }
      next.turnAt = undefined;
    }
  } else if (denied) {
    // A recusa encerra este turno sem mensagem final no transcript observado.
    next.turnAt = undefined;
  }
  state.branches.set(msg.id, next);
  state.latestId = msg.id;
  state.current = next;
  result.changed = true;
  result.status = next.turnAt === undefined ? 'idle' : 'working';
  return result;
}
