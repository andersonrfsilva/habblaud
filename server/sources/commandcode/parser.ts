import { describeTool, maskSecrets, SPECIAL, type ActivityDescription } from '../../../shared/activity';
import type { Activity, AgentStats, TaskItem, TaskStatus } from '../../../shared/types';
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

export function commandCodeResultError(block: RecordValue, text: string, tool = ''): boolean {
  if (block.is_error === true || text.trim() === DENIED || text.startsWith('Blocked: ')) return true;
  if (tool === 'web_fetch') return text.startsWith('Error fetching ');
  // Saída 1 de busca sem resultado não é falha.
  return commandCodeTool(tool) === 'Bash' && /^Exit code: [1-9]\d*/.test(text) && !text.startsWith('Exit code: 1 (No matches found)');
}

/** Erros do CLI são gravados como mensagem de `user` sem `meta.source`. */
export function commandCodeCliError(msg: CommandCodeMessage): string | undefined {
  const [block, ...rest] = msg.blocks;
  if (msg.role !== 'user' || msg.source || rest.length || block?.type !== 'text') return undefined;
  const text = stringOf(block.text);
  return text?.startsWith('Error: ') ? text.replace(/\s*(?:Type "continue" to try again|Trace ID)[\s\S]*$/, '') : undefined;
}

const TOOL_NAMES = new Map(Object.entries({
  read_file: 'Read', write_file: 'Write', edit_file: 'Edit', read_directory: 'LS', grep: 'Grep', glob: 'Glob',
  shell_command: 'Bash', run_command: 'Bash', shell_output: 'BashOutput', bash_output: 'BashOutput', task_output: 'BashOutput',
  kill_shell: 'KillShell', web_search: 'WebSearch', web_fetch: 'WebFetch', agent: 'Agent', activate_skill: 'Skill',
  ask_user_question: 'AskUserQuestion', todo_write: 'TodoWrite',
  enter_plan_mode: 'EnterPlanMode', exit_plan_mode: 'ExitPlanMode', plan_review: 'ExitPlanMode',
  task_create: 'TaskCreate', task_update: 'TaskUpdate', task_list: 'TaskList', task_get: 'TaskGet',
}));

export function commandCodeTool(name: string): string {
  return TOOL_NAMES.get(name) ?? name;
}

/** Entrada da ferramenta com os campos que `describeTool` e `toolView` esperam. */
export function commandCodeInput(name: string, raw: unknown): RecordValue {
  const input = recordOf(raw) ?? {};
  if (name === 'read_file' && Array.isArray(input.paths)) return { ...input, file_path: input.file_path ?? input.paths[0] };
  if (name === 'activate_skill') return { ...input, skill: input.name };
  return input;
}

const TASK_STATUS: readonly unknown[] = ['pending', 'in_progress', 'completed'] satisfies TaskStatus[];

/** Aplica `task_create`/`task_update`; até chegar o resultado, a tarefa nova usa o id da chamada. */
function taskUse(tasks: TaskItem[], name: string, useId: string, input: RecordValue): TaskItem[] {
  const title = stringOf(input.subject);
  const activeForm = stringOf(input.activeForm);
  const patch = {
    ...(title ? { title: maskSecrets(title) } : {}),
    ...(activeForm ? { activeForm: maskSecrets(activeForm) } : {}),
  };
  if (name === 'task_create') return title ? [...tasks, { id: useId, title, status: 'pending', ...patch }] : tasks;
  if (name !== 'task_update') return tasks;
  const id = String(input.taskId);
  if (input.status === 'deleted') return tasks.filter((t) => t.id !== id);
  const status = TASK_STATUS.includes(input.status) ? { status: input.status as TaskStatus } : {};
  return tasks.map((t) => (t.id === id ? { ...t, ...patch, ...status } : t));
}

function taskResult(tasks: TaskItem[], useId: string, text: string, error: boolean): TaskItem[] {
  if (error) return tasks.filter((t) => t.id !== useId);
  return tasks.map((t, i) => (t.id === useId ? { ...t, id: /#(\d+)/.exec(text)?.[1] ?? String(i + 1) } : t));
}

interface Branch {
  title?: string;
  model?: string;
  effort?: string;
  lastAt?: number;
  turnAt?: number;
  stats: AgentStats;
  contextTokens?: number;
  tasks?: TaskItem[];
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
    const effort = model || row.type === 'effort_change' ? stringOf(row.effort) : undefined;
    if (!linkedId && !model && !effort) return result;
    // O tamanho medido antes da compactação deixa de valer até a próxima resposta.
    const next = row.type === 'compaction' ? { ...branch, contextTokens: undefined }
      : model || effort ? { ...branch, model: model ?? branch.model, effort: effort ?? branch.effort } : branch;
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
  const cliError = commandCodeCliError(msg);
  if (cliError) {
    const ms = next.turnAt === undefined ? undefined : Math.max(0, at - next.turnAt);
    if (ctx.activities !== false) push('end', SPECIAL.turnFailed(ms, cliError), undefined, true);
    next.turnAt = undefined;
  } else for (const [i, block] of msg.blocks.entries()) {
    const suffix = String(i);
    if (msg.role === 'assistant') {
      if (block.type === 'tool_use') {
        const name = stringOf(block.name);
        if (!name) continue;
        calls++;
        const id = stringOf(block.id);
        if (id) {
          state.tools.set(id, name);
          next.tasks = taskUse(next.tasks ?? [], name, id, recordOf(block.input) ?? {});
        }
        if (ctx.activities !== false) push(suffix, describeTool(commandCodeTool(name), commandCodeInput(name, block.input)), name);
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
      const useId = stringOf(block.tool_use_id) ?? '';
      const name = state.tools.get(useId);
      const failed = commandCodeResultError(block, text, name);
      if (name === 'task_create') next.tasks = taskResult(next.tasks ?? [], useId, text, failed);
      if (ctx.activities !== false && failed) {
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
