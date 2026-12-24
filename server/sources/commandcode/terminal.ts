import type { TerminalEntry } from '../../../shared/types';
import { maskSecrets } from '../../../shared/activity';
import { COMMANDCODE_PLAN_MAX } from '../../../shared/commandcode-events';
import { tr } from '../../../shared/i18n';
import { marked, oneLine, prepare, RESULT_MAX, RESULT_MAX_LINES, TEXT_MAX, THINKING_MAX, toolView, type TerminalParser } from '../terminal';
import { commandCodeCliError, commandCodeInput, commandCodeMessage, commandCodeResultError, commandCodeResultText, commandCodeTool, decode, recordOf, stringOf, timeOf } from './parser';

export function createCommandCodeTerminalParser(): TerminalParser {
  let cwd: string | undefined;
  // O cmd só grava o prompt no .jsonl junto com o primeiro passo do turno (às vezes com a resposta inteira); o
  // .checkpoints.jsonl recebe o mesmo prompt, com o mesmo createdAt, quando o turno começa. O prompt sai dali na hora
  // e a cópia do .jsonl é pulada. `lastAt`: um checkpoint que o .jsonl já cobre (init, janela cortada) não volta.
  const echoed = new Set<number>();
  let lastAt = 0;
  const tools = new Map<string, string>();
  return {
    push(raw) {
      const row = decode(raw);
      if (row?.type === 'session') cwd = stringOf(row.cwd);
      const msg = commandCodeMessage(row);
      if (!msg) {
        const id = stringOf(row?.id);
        const at = timeOf(row?.timestamp) ?? 0;
        if (!id) return [];
        if (row?.type === 'compaction') return [{ kind: 'system', id: `${id}:c`, at, text: tr('Conversa compactada'), level: 'info' }];
        const notice = row?.type === 'custom' && row.customType === 'habblaud-notice' ? recordOf(row.data) : undefined;
        if (notice?.kind === 'plan' && typeof notice.text === 'string') {
          const text = marked(prepare(notice.text, COMMANDCODE_PLAN_MAX));
          return text ? [{ kind: 'assistant', id: `${id}:plan`, at, text }] : [];
        }
        if (notice?.kind === 'interrupted') {
          return [{ kind: 'system', id: `${id}:int`, at, text: tr('Interrompido pelo usuário'), level: 'warn' }];
        }
        return [];
      }
      const out: TerminalEntry[] = [];
      const at = msg.at ?? 0;
      if (at > lastAt) lastAt = at;
      const shown = msg.role === 'user' && echoed.has(at);
      const cliError = commandCodeCliError(msg);
      if (cliError) {
        const text = tr('Erro: {0}', [oneLine(maskSecrets(cliError), 160)]);
        return [{ kind: 'system', id: `${msg.id}:err`, at, text, level: 'error' }];
      }
      for (const [i, block] of msg.blocks.entries()) {
        const id = `${msg.id}:${i}`;
        if (block.type === 'text' && msg.source !== 'tool') {
          const text = shown ? undefined : marked(prepare(stringOf(block.text) ?? '', TEXT_MAX));
          if (text) out.push({ kind: msg.role, id, at, text });
        } else if (msg.role === 'assistant' && block.type === 'thinking') {
          const text = marked(prepare(stringOf(block.thinking) ?? '', THINKING_MAX));
          out.push({ kind: 'thinking', id, at, text: text || undefined });
        } else if (msg.role === 'assistant' && block.type === 'tool_use') {
          const name = stringOf(block.name);
          const toolId = stringOf(block.id);
          if (!name || !toolId) continue;
          tools.set(toolId, name);
          const tool = oneLine(commandCodeTool(name), 100);
          const view = toolView(tool, commandCodeInput(name, block.input), cwd);
          out.push({ kind: 'tool', id: toolId, at, tool, ...view });
        } else if (msg.role === 'user' && block.type === 'tool_result') {
          const toolUseId = stringOf(block.tool_use_id);
          if (!toolUseId) continue;
          const rawText = commandCodeResultText(block.content);
          const { text, truncated } = prepare(rawText, RESULT_MAX, RESULT_MAX_LINES);
          out.push({ kind: 'result', id, at, toolUseId, text, error: commandCodeResultError(block, rawText, tools.get(toolUseId)), truncated });
        }
      }
      // O stream atual só acrescenta entradas; um fork aparece na ordem de gravação.
      return out;
    },
    companion: {
      path: (transcript) => transcript.replace(/\.jsonl$/, '.checkpoints.jsonl'),
      push(raw) {
        const row = decode(raw);
        const id = stringOf(row?.id);
        const at = timeOf(row?.createdAt);
        if (!id || at === undefined || at <= lastAt || echoed.has(at)) return [];
        const text = marked(prepare(stringOf(row?.prompt) ?? '', TEXT_MAX));
        if (!text) return [];
        echoed.add(at);
        return [{ kind: 'user', id: `checkpoint:${id}`, at, text }];
      },
    },
  };
}
