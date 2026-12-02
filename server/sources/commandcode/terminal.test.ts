import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import { createCommandCodeTerminalParser } from './terminal';

function entriesOf(name: string) {
  const parser = createCommandCodeTerminalParser();
  return readFileSync(new URL(`./fixtures/${name}.jsonl`, import.meta.url), 'utf8').split('\n').flatMap((line) => parser.push(line));
}

it('relaciona resultados aos tool_use do assistant, sem tratar resultados como prompts', () => {
  const entries = entriesOf('main-tools');
  const tools = entries.filter((e) => e.kind === 'tool');
  const results = entries.filter((e) => e.kind === 'result');
  expect(tools.map((e) => e.tool)).toEqual(expect.arrayContaining(['read_file', 'write_file', 'shell_command']));
  expect(results.every((r) => tools.some((t) => t.id === r.toolUseId))).toBe(true);
  expect(results.find((e) => e.error)?.text).toBe('Permission denied by the user.');
  expect(entries.filter((e) => e.kind === 'user')).toHaveLength(4);
});

it('exibe os dois ramos na ordem em que foram gravados no stream somente de acréscimo', () => {
  expect(entriesOf('main-headless-fork').filter((e) => e.kind === 'assistant').slice(-3).map((e) => e.text))
    .toEqual(['ok', 'dois', 'tres']);
});

it('mascara segredos e corta resultados longos antes de enviar ao terminal', () => {
  const parser = createCommandCodeTerminalParser();
  const secret = 'sk-ant-api03-' + 'x'.repeat(48);
  const [entry] = parser.push(JSON.stringify({
    type: 'message', id: 'abc01234', parentId: null, timestamp: '2026-01-01T00:00:00Z',
    message: { role: 'user', meta: { source: 'tool' }, content: [{
      type: 'tool_result', tool_use_id: 'call_1', content: [{ type: 'text', text: `key: ${secret}\n${'output\n'.repeat(200)}` }],
    }] },
  }));
  expect(entry).toMatchObject({ kind: 'result', truncated: true });
  expect(JSON.stringify(entry)).not.toContain(secret);
});
