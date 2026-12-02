import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import { createCommandCodeState, parseCommandCodeHead, parseCommandCodeLine } from './parser';

const fixture = (name: string) => readFileSync(new URL(`./fixtures/${name}.jsonl`, import.meta.url), 'utf8').trimEnd().split('\n');
const ctx = { idPrefix: 'commandcode:test', now: 0 };

it('lê modelo, tokens, atividades e recusa da conversa gravada', () => {
  const [rawHead, ...lines] = fixture('main-tools');
  const head = parseCommandCodeHead(rawHead);
  expect(head).toMatchObject({ id: '7e254e8f-d04e-2405-4252-ec5722147de3', cwd: '/tmp/cc-spike' });
  const state = createCommandCodeState(head);
  const results = lines.map((line) => parseCommandCodeLine(state, line, ctx));
  const activities = results.flatMap((r) => r.activities);
  expect(state.current.title).toMatch(/crie/i);
  expect(state.current.model).toBe('stealth/glyph-cluster:free');
  expect(state.current.stats).toMatchObject({ tokensIn: 515518, tokensOut: 971 });
  expect(activities).toEqual(expect.arrayContaining([
    expect.objectContaining({ tool: 'write_file', kind: 'write' }),
    expect.objectContaining({ tool: 'read_file', kind: 'read' }),
    expect.objectContaining({ tool: 'shell_command', kind: 'run' }),
    expect.objectContaining({ tool: 'search_tools' }),
    expect.objectContaining({ tool: 'write_file', kind: 'wait', error: true, text: expect.stringMatching(/recusou/i) }),
  ]));
  expect(results[0].status).toBe('working');
  expect(results[5].status).toBe('idle');
  expect(results[8].status).toBe('idle');
  expect(activities[0].at).toBe(1796221092560);
});

it('ignora linhas quebradas, desconhecidas e incompletas sem perder o ramo', () => {
  const [head, prompt] = fixture('main-after-clear');
  const state = createCommandCodeState(parseCommandCodeHead(head));
  parseCommandCodeLine(state, prompt, ctx);
  const before = state.current;
  for (const raw of ['{!', 'null', '{"type":"custom"}', '{"type":"message","id":"abcd1234"}']) {
    expect(parseCommandCodeLine(state, raw, ctx).changed).toBe(false);
  }
  expect(state.current).toBe(before);
});

it('preserva a conversa quando um registro de metadados é pai da próxima mensagem', () => {
  const [head, prompt, reply] = fixture('main-after-clear');
  const state = createCommandCodeState(parseCommandCodeHead(head));
  parseCommandCodeLine(state, prompt, ctx);
  const parentId = JSON.parse(prompt).id;
  parseCommandCodeLine(state, JSON.stringify({ type: 'model_change', id: 'abc00001', parentId, model: 'test/model' }), ctx);
  parseCommandCodeLine(state, JSON.stringify({ type: 'compaction', id: 'abc00002', parentId: 'abc00001' }), ctx);
  const response = { ...JSON.parse(reply), parentId: 'abc00002', model: undefined };
  parseCommandCodeLine(state, JSON.stringify(response), ctx);
  expect(state.current).toMatchObject({ title: JSON.parse(prompt).message.content[0].text, model: 'test/model' });
  expect(state.current.turnAt).toBeUndefined();
});

it('volta ao pai do último registro em vez de somar o ramo abandonado', () => {
  const [head, ...lines] = fixture('main-headless-fork');
  const state = createCommandCodeState(parseCommandCodeHead(head));
  for (const line of lines) parseCommandCodeLine(state, line, ctx);
  const abandoned = state.branches.get('077ff3d0')!;
  const common = state.branches.get('57fb7895')!;
  expect(state.current.title).toBe('liste os arquivos desta pasta');
  expect(state.current.stats.tokensIn).toBe(common.stats.tokensIn + 22486);
  expect(state.current.stats.tokensIn).not.toBe(abandoned.stats.tokensIn + 22486);
  expect(state.current.turnAt).toBeUndefined();
});
