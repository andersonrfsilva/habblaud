import type { TerminalEntry } from '../../../shared/types';
import { marked, oneLine, prepare, RESULT_MAX, RESULT_MAX_LINES, TEXT_MAX, THINKING_MAX, toolView, type TerminalParser } from '../terminal';
import { commandCodeMessage, commandCodeResultError, commandCodeResultText, commandCodeTool, decode, recordOf, stringOf } from './parser';

export function createCommandCodeTerminalParser(): TerminalParser {
  let cwd: string | undefined;
  return {
    push(raw) {
      const row = decode(raw);
      if (row?.type === 'session') cwd = stringOf(row.cwd);
      const msg = commandCodeMessage(row);
      if (!msg) return [];
      const out: TerminalEntry[] = [];
      const at = msg.at ?? 0;
      for (const [i, block] of msg.blocks.entries()) {
        const id = `${msg.id}:${i}`;
        if (block.type === 'text' && msg.source !== 'tool') {
          const text = marked(prepare(stringOf(block.text) ?? '', TEXT_MAX));
          if (text) out.push({ kind: msg.role, id, at, text });
        } else if (msg.role === 'assistant' && block.type === 'thinking') {
          const text = marked(prepare(stringOf(block.thinking) ?? '', THINKING_MAX));
          out.push({ kind: 'thinking', id, at, text: text || undefined });
        } else if (msg.role === 'assistant' && block.type === 'tool_use') {
          const name = stringOf(block.name);
          const toolId = stringOf(block.id);
          if (!name || !toolId) continue;
          const tool = oneLine(name, 100);
          const view = toolView(commandCodeTool(tool), recordOf(block.input) ?? {}, cwd);
          out.push({ kind: 'tool', id: toolId, at, tool, ...view });
        } else if (msg.role === 'user' && block.type === 'tool_result') {
          const toolUseId = stringOf(block.tool_use_id);
          if (!toolUseId) continue;
          const rawText = commandCodeResultText(block.content);
          const { text, truncated } = prepare(rawText, RESULT_MAX, RESULT_MAX_LINES);
          out.push({ kind: 'result', id, at, toolUseId, text, error: commandCodeResultError(block, rawText), truncated });
        }
      }
      // O stream atual só acrescenta entradas; um fork aparece na ordem de gravação.
      return out;
    },
  };
}
