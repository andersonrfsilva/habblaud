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
  expect(tools.map((e) => e.tool)).toEqual(expect.arrayContaining(['Read', 'Write', 'Bash']));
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

it('mostra o prompt do .checkpoints.jsonl antes de o .jsonl gravá-lo, sem repetir quando ele chega', () => {
  const parser = createCommandCodeTerminalParser();
  const checkpoint = (id: string, createdAt: string, prompt: string) => JSON.stringify({ id, createdAt, prompt, files: [] });
  const message = (id: string, role: string, createdAt: number, text: string) => JSON.stringify({
    type: 'message', id, parentId: null, timestamp: '2026-12-03T15:52:37.827Z',
    message: { role, meta: { source: role === 'user' ? 'user' : 'model', createdAt }, content: [{ type: 'text', text }] },
  });
  const side = parser.companion!;
  expect(side.path('/p/s.jsonl')).toBe('/p/s.checkpoints.jsonl');
  // Init: o .jsonl já tem o 1º turno; o checkpoint dele não volta, o do turno ainda não gravado sai.
  expect(parser.push(message('aaaa0001', 'user', Date.parse('2026-12-03T15:46:07.838Z'), 'primeiro'))).toHaveLength(1);
  expect(side.push(checkpoint('c1', '2026-12-03T15:46:07.838Z', 'primeiro'))).toEqual([]);
  expect(side.push(checkpoint('c2', '2026-12-03T15:51:16.176Z', 'segundo'))).toEqual([
    expect.objectContaining({ kind: 'user', id: 'checkpoint:c2', at: Date.parse('2026-12-03T15:51:16.176Z'), text: 'segundo' }),
  ]);
  expect(side.push(checkpoint('c2', '2026-12-03T15:51:16.176Z', 'segundo'))).toEqual([]);
  // O .jsonl grava prompt e resposta juntos: só a resposta sai.
  const later = [message('aaaa0002', 'user', Date.parse('2026-12-03T15:51:16.176Z'), 'segundo'),
    message('aaaa0003', 'assistant', Date.parse('2026-12-03T15:52:37.827Z'), 'resposta')].flatMap((l) => parser.push(l));
  expect(later).toEqual([expect.objectContaining({ kind: 'assistant', text: 'resposta' })]);
});

it('mostra interrupção e compactação como entradas de sistema e o plano nas ferramentas de planejamento', () => {
  const parser = createCommandCodeTerminalParser();
  const row = (fields: object) => parser.push(JSON.stringify({ parentId: null, timestamp: '2026-01-01T00:00:00Z', ...fields }));
  const at = Date.parse('2026-01-01T00:00:00Z');
  expect(row({ type: 'compaction', id: 'abc00001' }))
    .toEqual([{ kind: 'system', id: 'abc00001:c', at, text: 'Conversa compactada', level: 'info' }]);
  expect(row({ type: 'custom', id: 'abc00002', customType: 'habblaud-notice', data: { kind: 'interrupted' } }))
    .toEqual([{ kind: 'system', id: 'abc00002:int', at, text: 'Interrompido pelo usuário', level: 'warn' }]);
  const plan = `# Plano\n${'passo\n'.repeat(5_000)}fim`;
  expect(row({ type: 'custom', id: 'abc00005', customType: 'habblaud-notice', data: { kind: 'plan', text: plan } }))
    .toEqual([{ kind: 'assistant', id: 'abc00005:plan', at, text: plan }]);
  expect(row({ type: 'custom', id: 'abc00006', customType: 'habblaud-notice', data: { kind: 'plan' } })).toEqual([]);
  expect(row({ type: 'custom', id: 'abc00003', customType: 'outro', data: { kind: 'interrupted' } })).toEqual([]);
  const tools = row({ type: 'message', id: 'abc00004', message: { role: 'assistant', content: [
    { type: 'tool_use', id: 'p1', name: 'enter_plan_mode', input: {} },
    { type: 'tool_use', id: 'p2', name: 'exit_plan_mode', input: { plan: '# Plano' } },
    { type: 'tool_use', id: 'p3', name: 'plan_review', input: {} },
  ] } });
  expect(tools).toMatchObject([{ tool: 'EnterPlanMode' }, { tool: 'ExitPlanMode', input: '# Plano' }, { tool: 'ExitPlanMode' }]);
});

it('1.96: nomes mapeados, falhas e erro do CLI fora da fala do usuário', () => {
  const entries = entriesOf('main-1.96');
  expect(entries.filter((e) => e.kind === 'result' && e.error).map((e) => e.kind === 'result' && e.toolUseId)).toEqual(['s1', 's4', 's5']);
  expect(entries.find((e) => e.kind === 'tool' && e.id === 's5')).toMatchObject({ tool: 'Edit', inputKind: 'diff' });
  expect(entries.filter((e) => e.kind === 'user')).toHaveLength(1);
  expect(entries.at(-1)).toMatchObject({ kind: 'system', level: 'error', text: 'Erro: Error: 400 modelo de exemplo indisponível' });
  expect(entries.at(-1)!.id).toMatch(/:err$/);
});
