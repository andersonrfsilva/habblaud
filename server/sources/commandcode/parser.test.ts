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

it('mantém estatísticas e tarefas quando a próxima mensagem pende de interrupção ou compactação, e esquece o contexto anterior', () => {
  const state = createCommandCodeState();
  const row = (fields: object) => parseCommandCodeLine(state, JSON.stringify(fields), ctx);
  row({ type: 'message', id: 'abc00001', parentId: null, usage: { inputTokens: 900 }, message: { role: 'assistant',
    content: [{ type: 'tool_use', id: 't1', name: 'task_create', input: { subject: 'Testar' } }] } });
  const { stats, tasks } = state.current;
  row({ type: 'custom', id: 'abc00002', parentId: 'abc00001', customType: 'habblaud-notice', data: { kind: 'interrupted' } });
  expect(state.current.contextTokens).toBe(900);
  expect(row({ type: 'compaction', id: 'abc00003', parentId: 'abc00002' }).changed).toBe(true);
  expect(state.current.contextTokens).toBeUndefined();
  row({ type: 'message', id: 'abc00004', parentId: 'abc00003', message: { role: 'assistant', content: [{ type: 'text', text: 'ok' }] } });
  expect(state.current).toMatchObject({ stats, tasks });
  expect(state.current.contextTokens).toBeUndefined();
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

it('1.96: falhas, erro do CLI, ferramentas, esforço e tarefas', () => {
  const [head, ...lines] = fixture('main-1.96');
  const state = createCommandCodeState(parseCommandCodeHead(head));
  const results = lines.map((line) => parseCommandCodeLine(state, line, ctx));
  const activities = results.flatMap((r) => r.activities);
  expect(activities.filter((a) => a.kind === 'error').map((a) => a.tool)).toEqual(['shell_command', 'web_fetch', 'edit_file']);
  expect(activities.map((a) => a.text)).toEqual(expect.arrayContaining(['Editando a.txt', 'Lendo b.txt', 'Usando a skill horta']));
  expect(activities.at(-1)).toMatchObject({ kind: 'done', error: true, detail: 'Error: 400 modelo de exemplo indisponível' });
  expect(results.at(-1)!.status).toBe('idle');
  expect(state.current.turnAt).toBeUndefined();
  expect(state.current.title).toBe('Error: este texto foi digitado pela pessoa');
  expect(state.current.effort).toBe('high');
  expect(state.current.tasks).toEqual([
    { id: '7', title: 'Arrumar a horta', activeForm: 'Arrumando a horta', status: 'in_progress' },
    { id: '8', title: 'Regar os vasos', status: 'completed' },
  ]);
});

it('não mistura as tarefas de um ramo abandonado', () => {
  const [head, ...lines] = fixture('main-1.96');
  const state = createCommandCodeState(parseCommandCodeHead(head));
  for (const line of lines) parseCommandCodeLine(state, line, ctx);
  const fork = { type: 'message', id: 'b0000001', parentId: JSON.parse(lines[0]).id, message: { role: 'assistant', content: [{ type: 'tool_use', id: 'f1', name: 'task_create', input: { subject: 'Outro caminho' } }] } };
  parseCommandCodeLine(state, JSON.stringify(fork), ctx);
  expect(state.current.tasks).toEqual([{ id: 'f1', title: 'Outro caminho', status: 'pending' }]);
});
