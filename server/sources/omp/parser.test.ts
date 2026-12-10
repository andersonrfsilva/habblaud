// Parser do transcript do omp com linhas REAIS do omp 18.12.2 (fixtures/, texto de conversa trocado por `…`).
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { createOmpState, describeOmpTool, parseOmpHead, parseOmpLine, projectDir, toolPaths, type OmpHead, type OmpLineResult, type OmpSignal, type OmpState } from './parser';

const FIX = join(import.meta.dirname, 'fixtures');
const text = (name: string) => readFileSync(join(FIX, name), 'utf8');

interface Run {
  state: OmpState;
  results: OmpLineResult[];
  signals: OmpSignal[];
  head: OmpHead;
}

/** Lê o arquivo como a fonte: começo (linhas 1-2) e depois o resto, linha a linha. */
function run(name: string): Run {
  const raw = text(name);
  const head = parseOmpHead(raw);
  const state = createOmpState(head);
  const rest = raw.slice(head.bytes).split('\n').filter(Boolean);
  const results = rest.map((l) => parseOmpLine(state, l, { idPrefix: 'omp:t', now: 1 }));
  return { state, results, signals: results.flatMap((r) => r.signals), head };
}

describe('cabeçalho', () => {
  it('slot de título (linha 1) + session (linha 2): id, cwd, sem parentSession no principal', () => {
    const { head } = run('main-clean-exit.jsonl');
    expect(head.header).toMatchObject({ id: '01a12d9e-b033-7000-a6b5-5c32fc303cf1', cwd: 'D:\\proj' });
    expect(head.header?.parentSession).toBeUndefined();
    expect(head.header?.startedAt).toBe(Date.parse('2026-10-12T00:58:56.948Z'));
    const firstTwo = text('main-clean-exit.jsonl').split('\n').slice(0, 2).join('\n') + '\n';
    expect(head.bytes).toBe(Buffer.byteLength(firstTwo));
  });

  it('subagente: parentSession aponta o arquivo do pai', () => {
    const { head } = run('sub-ArchScout.jsonl');
    expect(head.header?.parentSession).toMatch(/01a13a52-fa11-7000-b7af-bfa3171c863d\.jsonl$/);
    expect(head.header?.cwd).toBe('C:\\Users\\dev\\proj');
  });

  it('título do slot vale (e o slot vazio não vale); sem duas linhas completas = sem cabeçalho', () => {
    expect(run('main-task.jsonl').head.title).toBe('Título');
    expect(run('main-clean-exit.jsonl').head.title).toBeUndefined();
    expect(parseOmpHead('{"type":"title"')).toEqual({ bytes: 0 });
    expect(parseOmpHead('{"type":"title","title":""}\n{"type":"session"')).toEqual({ bytes: 0 });
    expect(parseOmpHead('{"type":"title","title":""}\n{"type":"session","id":"x"}\n').header).toBeUndefined();
  });

  it('slot vazio: primeira instrução sua (não a injetada pelo agente, nem linha cortada) vira prompt', () => {
    const base = '{"type":"title","title":""}\n{"type":"session","id":"x","cwd":"/p"}\n';
    const msg = (text: string, attribution = 'user') => JSON.stringify({ type: 'message', message: { role: 'user', content: [{ type: 'text', text }], attribution } }) + '\n';
    expect(parseOmpHead(base + msg('lembrete', 'agent') + msg('faça X')).prompt).toBe('faça X');
    expect(parseOmpHead(base + msg('faça X').slice(0, -1)).prompt).toBeUndefined();
    expect(parseOmpHead('{"type":"title","title":"T"}\n{"type":"session","id":"x","cwd":"/p"}\n' + msg('faça X')).prompt).toBeUndefined();
  });
});

describe('saída limpa (session_exit)', () => {
  const r = run('main-clean-exit.jsonl');

  it('turno: user abre, stop fecha; session_exit fica sinalizado', () => {
    const types = r.signals.map((s) => s.type);
    expect(types).toContain('turnStart');
    expect(types).toContain('turnEnd');
    expect(types.at(-1)).toBe('exit');
    expect(r.state.exited).toBe(true);
    expect(r.state.turnOpen).toBe(false);
  });

  it('atividade de bash com o comando, "Concluiu"; título pela primeira instrução', () => {
    const acts = r.results.flatMap((x) => x.activities.map((a) => a.activity));
    const bash = acts.find((a) => a.tool === 'Bash');
    expect(bash?.kind).toBe('git');
    expect(bash?.detail).toContain('git status');
    expect(acts.some((a) => a.kind === 'done')).toBe(true);
    expect(acts.every((a) => a.id.startsWith('omp:t#'))).toBe(true);
    expect(r.state.title).toBe('…');
  });

  it('soma os tokens das respostas (entrada = input + cacheRead + cacheWrite) e conta ferramentas', () => {
    const usages = r.signals.filter((s): s is Extract<OmpSignal, { type: 'usage' }> => s.type === 'usage');
    expect(usages.length).toBeGreaterThanOrEqual(3);
    expect(r.state.stats.tokensIn).toBe(usages.reduce((n, u) => n + u.tokensIn, 0));
    expect(r.state.stats.tokensOut).toBe(usages.reduce((n, u) => n + u.tokensOut, 0));
    expect(usages[0]).toMatchObject({ tokensIn: 4 + 15419, tokensOut: 95 });
    expect(r.state.stats.toolCalls).toBe(2);
    expect(r.state.stats.costUSD).toBe(0.102804); // soma de usage.cost.total: 0.062634 + 0.0078639 + 0.0323056
  });

  it('modelo da última resposta (vale mais que o model_change), com o provedor como no model_change', () => {
    expect(r.state.model).toBe('anthropic/claude-sonnet-5-5');
  });

  it('thinking_level_change (linha real do omp 18.12.6) vira thinking', () => {
    const state = createOmpState();
    const line = '{"type":"thinking_level_change","id":"6fcd91f3","parentId":null,"timestamp":"2026-10-24T14:14:42.698Z","configured":"low","thinkingLevel":"low"}';
    const res = parseOmpLine(state, line, { idPrefix: 'omp:t', now: 1 });
    expect(state.thinking).toBe('low');
    expect(res.changed).toBe(true);
  });

  it('o mesmo arquivo lido de novo gera os mesmos ids (o Office não duplica)', () => {
    const again = run('main-clean-exit.jsonl');
    const ids = (x: Run) => x.results.flatMap((y) => y.activities.map((a) => a.activity.id));
    expect(ids(again)).toEqual(ids(r));
    expect(new Set(ids(r)).size).toBe(ids(r).length);
  });
});

describe('lista de tarefas do omp', () => {
  const phase = (name: string, ...items: [string, string][]) => ({
    name, tasks: items.map(([content, status]) => ({ content, status })),
  });
  const result = (details?: unknown, isError = false) => ({
    type: 'message', message: { role: 'toolResult', toolCallId: 'sem-chamada', toolName: 'todo', details, isError },
  });
  function setupTodo() {
    const state = createOmpState();
    const feed = (entry: object) => parseOmpLine(state, JSON.stringify(entry), { idPrefix: 'omp:t', now: 1 });
    return { state, feed };
  }

  it('reproduz init sem chamada e substitui a lista em start, done, drop e rm', () => {
    const { state, feed } = setupTodo();
    const update = (op: string, phases: unknown) => feed(result({ op, phases }));
    expect(update('init', [phase('Triagem', ['Mapear caixas', 'pending']), phase('Envio', ['Entregar caixas', 'pending'])]).changed).toBe(true);
    expect(state.tasks).toMatchObject([
      { phase: 'Triagem', title: 'Mapear caixas', status: 'pending' },
      { phase: 'Envio', title: 'Entregar caixas', status: 'pending' },
    ]);
    const [mapId, sendId] = state.tasks.map((t) => t.id);
    update('start', [phase('Triagem', ['Mapear caixas', 'in_progress']), phase('Envio', ['Entregar caixas', 'pending'])]);
    expect(state.tasks[0]).toMatchObject({ id: mapId, status: 'in_progress' });
    update('done', [phase('Triagem', ['Mapear caixas', 'completed']), phase('Envio', ['Entregar caixas', 'in_progress'])]);
    expect(state.tasks[0]).toMatchObject({ id: mapId, status: 'completed' });
    update('drop', [phase('Triagem', ['Mapear caixas', 'completed']), phase('Envio', ['Entregar caixas', 'abandoned'])]);
    expect(state.tasks[1]).toMatchObject({ id: sendId, status: 'abandoned' });
    update('rm', [phase('Envio', ['Entregar caixas', 'abandoned'])]);
    expect(state.tasks).toMatchObject([{ id: sendId, status: 'abandoned' }]);
    update('rm', []);
    expect(state.tasks).toEqual([]);
  });

  it('mantém a lista se o resultado falhar, omitir fases ou tiver uma fase inválida', () => {
    const { state, feed } = setupTodo();
    feed(result({ phases: [phase('Tasks', ['Contar caixas', 'pending'])] }));
    const previous = state.tasks;
    expect(previous).toHaveLength(1);
    for (const line of [
      result({ phases: [] }, true),
      result(),
      result({ phases: {} }),
      result({ phases: [phase('Envio'), { name: 'Inválida' }] }),
      result({ phases: [{ tasks: [] }] }),
      { ...result({ phases: [] }), message: { ...result({ phases: [] }).message, toolName: 'read' } },
    ]) {
      expect(feed(line).changed).toBe(false);
      expect(state.tasks).toBe(previous);
    }
  });

  it('preserva ids de textos repetidos, corta títulos e omite a fase padrão única', () => {
    const { state, feed } = setupTodo();
    const long = 'x'.repeat(180);
    feed(result({ phases: [phase('Tasks', ['Remover', 'pending'], [long, 'pending'], [long, 'completed'])] }));
    expect(state.tasks).toHaveLength(3);
    const [, ...ids] = state.tasks.map((t) => t.id);
    expect(new Set(ids).size).toBe(2);
    expect(state.tasks[1].title).toHaveLength(120);
    expect(state.tasks.every((t) => !Object.hasOwn(t, 'phase'))).toBe(true);
    feed(result({ phases: [phase('Tasks', [long, 'in_progress'], [long, 'completed']), phase('Envio', [long, 'pending'])] }));
    expect(state.tasks.slice(0, 2).map((t) => t.id)).toEqual(ids);
    expect(new Set(state.tasks.map((t) => t.id)).size).toBe(3);
  });

  it('aplica edição manual, ignora metadados do HUD e limita a 200 tarefas válidas', () => {
    const { state, feed } = setupTodo();
    feed({ type: 'custom', customType: 'user_todo_edit', data: { phases: [
      phase('Tasks', [' ', 'pending'], ['Estado antigo', 'blocked'], ...Array.from({ length: 205 }, (_, i): [string, string] => [`Caixa ${i}`, 'pending'])),
    ] } });
    expect(state.tasks).toHaveLength(200);
    expect(state.tasks[0].title).toBe('Caixa 0');
    expect(state.tasks[199].title).toBe('Caixa 199');
    feed({ type: 'custom', customType: 'todo_hud_state', data: { phases: [], visibility: 'dismissed' } });
    expect(state.tasks).toHaveLength(200);
    feed({ type: 'custom', customType: 'user_todo_edit', data: { phases: [] } });
    expect(state.tasks).toEqual([]);
  });
});

describe('ferramentas do omp', () => {
  const r = run('main-tools.jsonl');
  const acts = r.results.flatMap((x) => x.activities.map((a) => a.activity));
  const byTool = (tool: string) => acts.find((a) => a.tool === tool);

  it('cada ferramenta vira o vocabulário do escritório', () => {
    expect(byTool('Bash')).toMatchObject({ kind: 'git' });
    expect(byTool('Read')).toMatchObject({ kind: 'read', detail: 'src/app.ts' });
    expect(byTool('Grep')).toMatchObject({ kind: 'search', detail: 'TODO' });
    expect(byTool('Glob')).toMatchObject({ kind: 'search' });
    expect(byTool('Edit')).toMatchObject({ kind: 'edit', detail: 'src/app.ts' });
    expect(byTool('Write')).toMatchObject({ kind: 'write', detail: 'src/novo.ts' });
    expect(byTool('WebSearch')).toMatchObject({ kind: 'web' });
    expect(byTool('Agent')).toMatchObject({ kind: 'delegate' });
    expect(byTool('eval')).toMatchObject({ kind: 'run' });
    expect(byTool('ask')).toMatchObject({ kind: 'ask' });
    expect(byTool('wait')).toMatchObject({ kind: 'wait', text: 'Aguardando atividade em segundo plano' });
  });

  it('ask não leva perguntas respondíveis (o omp pergunta no terminal)', () => {
    expect(byTool('ask')).not.toHaveProperty('questions');
  });

  it('task conta os subagentes', () => {
    expect(r.state.stats.subagents).toBeGreaterThan(0);
  });

  it('guarda tipos por nome e usa task como padrão', () => {
    const state = createOmpState();
    const line = JSON.stringify({ type: 'message', message: { role: 'assistant', content: [{ type: 'toolCall', id: 't', name: 'task', arguments: { tasks: [{ name: 'Review', agent: 'reviewer' }, { name: 'Default' }] } }], stopReason: 'toolUse' } });
    parseOmpLine(state, line, { idPrefix: 'omp:t', now: 1 });
    expect([...state.subTypes]).toEqual([['Review', 'reviewer'], ['Default', 'task']]);
  });

  it('wait diz se espera comando, subagente ou os dois (jobs abertos e fechados pelo omp)', () => {
    const state = createOmpState();
    const feed = (j: unknown) => parseOmpLine(state, JSON.stringify(j), { idPrefix: 'omp:t', now: 1 }).activities.map((a) => a.activity.text);
    const call = (id: string, name: string, args: unknown = {}) => feed({ type: 'message', message: { role: 'assistant', content: [{ type: 'toolCall', id, name, arguments: args }], stopReason: 'toolUse' } });
    const result = (id: string, toolName: string, details: unknown) => feed({ type: 'message', message: { role: 'toolResult', toolCallId: id, toolName, content: [], details } });
    call('b', 'bash', { command: 'npm test', i: 'Rodando a suíte' });
    result('b', 'bash', { async: { state: 'running', jobId: 'bg_1', type: 'bash' } });
    expect(call('w1', 'wait')).toEqual(['Esperando o comando: Rodando a suíte']);
    call('t', 'task', { tasks: [{ name: 'A' }, { name: 'B' }] });
    result('t', 'task', { async: { state: 'running', jobId: 'A', type: 'task' }, progress: [{ id: 'A', status: 'pending' }, { id: 'B', status: 'running' }, { id: 'C', status: 'completed' }] });
    result('s', 'task', { progress: [{ id: 'Sync', status: 'completed' }] });
    expect(call('w2', 'wait')).toEqual(['Esperando 2 subagente(s) e 1 comando(s)']);
    result('w2', 'wait', { jobs: [{ id: 'bg_1', type: 'bash', status: 'completed' }, { id: 'B', type: 'task', status: 'running' }] });
    expect(call('w3', 'wait')).toEqual(['Esperando 2 subagentes']);
    feed({ type: 'custom_message', customType: 'async-result', details: { jobs: [{ jobId: 'A', type: 'task', status: 'completed' }] } });
    expect(call('w4', 'wait')).toEqual(['Esperando o subagente B']);
  });

  it('title_change atualiza o título e sinaliza', () => {
    expect(r.state.title).toBe('Título da sessão');
    expect(r.signals.find((s) => s.type === 'title')).toEqual({ type: 'title', title: 'Título da sessão' });
  });

  it('descrições de ferramentas direto da tabela', () => {
    expect(describeOmpTool('read', { path: 'src/a.ts:10-20' }).desc.detail).toBe('src/a.ts');
    expect(describeOmpTool('edit', { input: '[a.ts#AB12]\nPUT 1.=1:\n+x\n[b.ts#CD34]\nPUT 2.=2:\n+y' }).desc.detail).toBe('a.ts, b.ts');
    expect(describeOmpTool('ast_edit', { path: 'src/x.ts' })).toMatchObject({ tool: 'Edit' });
    expect(describeOmpTool('fetch', { url: 'https://exemplo.com/x' }).desc.text).toContain('exemplo.com');
    expect(describeOmpTool('ferramenta_nova', {})).toMatchObject({ tool: 'ferramenta_nova', desc: { kind: 'other' } });
  });
});

describe('stopReason', () => {
  it('erro fecha o turno com atividade de erro (só no histórico) e sem "Concluiu"', () => {
    const r = run('main-error.jsonl');
    expect(r.signals.filter((s) => s.type === 'turnEnd').length).toBeGreaterThanOrEqual(1);
    expect(r.state.turnOpen).toBe(false);
    const last = r.results.at(-1)!;
    expect(last.activities.map((a) => a.activity.kind)).toEqual(['error']);
    expect(last.activities[0].current).toBe(false);
    expect(last.signals).toContainEqual({ type: 'turnEnd', aborted: false });
  });

  it('aborted fecha o turno como interrompido; length conta como fim', () => {
    const s = createOmpState();
    const line = (extra: object) => JSON.stringify({ type: 'message', id: 'aa11', timestamp: '2026-10-14T14:22:22.141Z', message: { role: 'assistant', content: [], ...extra } });
    const aborted = parseOmpLine(s, line({ stopReason: 'aborted' }), { idPrefix: 'p', now: 1 });
    expect(aborted.signals).toContainEqual({ type: 'turnEnd', aborted: true });
    expect(aborted.activities[0].activity.text).toMatch(/Interrompido/);
    const length = parseOmpLine(s, line({ stopReason: 'length' }), { idPrefix: 'p', now: 1 });
    expect(length.signals).toContainEqual({ type: 'turnEnd', aborted: false });
  });

  it('recusa do provedor fecha o turno aberto com atividade de erro', () => {
    const s = createOmpState();
    parseOmpLine(s, JSON.stringify({ type: 'message', id: 'u1', timestamp: '2026-10-14T14:22:20.000Z', message: { role: 'user', content: [{ type: 'text', text: 'acessa o roteador' }] } }), { idPrefix: 'p', now: 1 });
    expect(s.turnOpen).toBe(true);
    const r = parseOmpLine(s, JSON.stringify({ type: 'custom', id: 'rf', timestamp: '2026-10-14T14:22:21.000Z', customType: 'provider_refusal', data: { errorMessage: 'Refusal (cyber): Cyber safeguards flagged this message.' } }), { idPrefix: 'p', now: 1 });
    expect(s.turnOpen).toBe(false);
    expect(r.signals).toContainEqual({ type: 'turnEnd', aborted: false });
    expect(r.activities.map((a) => a.activity.kind)).toEqual(['error']);
  });
});

describe('subagente', () => {
  it('lê o transcript do subagente: turno, ferramentas e session_exit', () => {
    const r = run('sub-ArchScout.jsonl');
    expect(r.signals.map((s) => s.type)).toContain('turnStart');
    expect(r.signals.at(-1)?.type).toBe('exit');
    expect(r.state.exited).toBe(true);
    expect(r.state.stats.toolCalls).toBeGreaterThan(0);
  });
});

describe('robustez', () => {
  it('linhas inválidas e tipos desconhecidos não geram nada; conversa depois de session_exit reabre', () => {
    const s = createOmpState();
    const ctx = { idPrefix: 'p', now: 5 };
    expect(parseOmpLine(s, '{quebrado', ctx)).toMatchObject({ activities: [], signals: [], at: 5 });
    expect(parseOmpLine(s, '[1]', ctx).signals).toEqual([]);
    for (const type of ['thinking_level_change', 'credential_pin', 'mode_change', 'tipo_futuro']) {
      expect(parseOmpLine(s, JSON.stringify({ type, id: 'x' }), ctx).signals).toEqual([]);
    }
    parseOmpLine(s, JSON.stringify({ type: 'custom', customType: 'session_exit', timestamp: '2026-10-14T14:00:00Z' }), ctx);
    expect(s.exited).toBe(true);
    parseOmpLine(s, JSON.stringify({ type: 'message', message: { role: 'user', content: [{ type: 'text', text: 'volta' }] } }), ctx);
    expect(s.exited).toBe(false);
  });

  it('prompt injetado pelo omp (attribution agent) abre turno mas não vira título nem atividade', () => {
    const s = createOmpState();
    const r = parseOmpLine(s, JSON.stringify({ type: 'message', id: 'b1', message: { role: 'user', attribution: 'agent', content: [{ type: 'text', text: 'lembrete' }] } }), { idPrefix: 'p', now: 1 });
    expect(r.signals).toEqual([{ type: 'turnStart' }]);
    expect(r.activities).toEqual([]);
    expect(s.title).toBeUndefined();
  });
});

describe('projectDir (sala segue o projeto)', () => {
  const root = '/home/u/dev';
  const f = (path: string) => ({ path, dir: false });
  const d = (path: string) => ({ path, dir: true });

  it('sem caminhos, fora do cwd ou arquivo solto na raiz: fica no cwd', () => {
    expect(projectDir(root, [])).toBe(root);
    expect(projectDir(root, [f('/etc/hosts'), f('README.md'), f('../x/y.ts'), f('/home/u/devx/a/b')])).toBe(root);
    expect(projectDir(root, [f('https://github.com/a/b'), f('skill://x/SKILL.md'), d('local://plan.md')])).toBe(root);
  });

  it('subdiretório mais citado vence; empate vai para o mais recente', () => {
    expect(projectDir(root, [f('a/x.ts'), f('/home/u/dev/a/y.ts'), d('b')])).toBe(`${root}/a`);
    expect(projectDir(root, [f('a/x.ts'), d('/home/u/dev/b')])).toBe(`${root}/b`);
  });

  it('toolPaths: cwd do bash, path com seletor do read e [arquivo#TAG] do edit', () => {
    expect(toolPaths({ cwd: 'xbi2', command: 'ls' })).toEqual([d('xbi2')]);
    expect(toolPaths({ path: 'gowa/src/a.ts:50-80;outro' })).toEqual([f('gowa/src/a.ts')]);
    expect(toolPaths({ input: '[/home/u/dev/yt/main.py#A1B2]\nPUT 1.=1:\n+x' })).toEqual([f('/home/u/dev/yt/main.py')]);
  });

  it('o parser guarda só as últimas 5 citações', () => {
    const s = createOmpState();
    const call = (path: string) =>
      JSON.stringify({ type: 'message', timestamp: '2026-10-24T10:00:00.000Z', message: { role: 'assistant', content: [{ type: 'toolCall', id: path, name: 'read', arguments: { path } }], stopReason: 'toolUse' } });
    for (const p of ['a/1', 'a/2', 'a/3', 'b/1', 'b/2', 'b/3']) parseOmpLine(s, call(p), { idPrefix: 'k', now: 0 });
    expect(s.paths.map((p) => p.path)).toEqual(['a/2', 'a/3', 'b/1', 'b/2', 'b/3']);
    expect(projectDir(root, s.paths)).toBe(`${root}/b`);
  });
});
