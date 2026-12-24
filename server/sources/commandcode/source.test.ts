import { appendFileSync, copyFileSync, existsSync, mkdirSync, readFileSync, rmSync, symlinkSync, utimesSync } from 'node:fs';
import { join } from 'node:path';
import { expect, it } from 'vitest';
import { AccountsService } from '../../accounts/service';
import { NameStore } from '../../model/names';
import { Office } from '../../model/office';
import { normalizeCwd } from '../../model/rooms';
import { tempDir } from '../../test/fixtures';
import { PRESENT_MS } from './files';
import { CommandCodeSettings } from './settings';
import { CommandCodeSource } from './source';
import type { CommandCodeEvent } from '../../../shared/commandcode-events';

const SID = '7e254e8f-d04e-2405-4252-ec5722147de3';
const OTHER = '246c50f0-243f-7f9c-bf63-435f12a9f063';

it('reconstrói a sessão no cwd, lê acréscimos, encontra outra sessão e expira a antiga', async () => {
  const tmp = tempDir();
  const dir = join(tmp.dir, '.commandcode');
  const project = join(dir, 'projects', 'tmp-cc-spike');
  mkdirSync(project, { recursive: true });
  const path = join(project, `${SID}.jsonl`);
  copyFileSync(new URL('./fixtures/main-tools.jsonl', import.meta.url), path);
  copyFileSync(new URL('./fixtures/main-tools.meta.json', import.meta.url), join(project, `${SID}.meta.json`));
  const clock = Date.now();
  const now = () => clock;
  const accounts = new AccountsService({ dirs: [], home: tmp.dir, env: {}, now, onChange: () => {} });
  const office = new Office({ names: new NameStore(null), version: 'teste', startedAt: clock, now,
    accounts: (s) => accounts.list(s), sources: () => [], accountName: (id) => accounts.find(id)?.detected.name });
  const source = new CommandCodeSource({ accounts, office, dirs: [dir], now });
  const id = `commandcode:${SID}`;
  try {
    await source.start();
    expect(office.list()).toMatchObject([{ id, account: '.commandcode', provider: 'commandcode',
      roomId: normalizeCwd('/tmp/cc-spike'), title: 'Create And Read File', stats: { tokensOut: 971 } }]);
    expect(source.sources()).toMatchObject([{ provider: 'commandcode', sessions: 1 }]);
    expect(source.transcriptPathOf(id)).toBe(path);

    const last = JSON.parse(readFileSync(path, 'utf8').trimEnd().split('\n').at(-1)!);
    appendFileSync(path, `${JSON.stringify({ type: 'message', id: '1234abcd', parentId: last.id, timestamp: new Date(clock).toISOString(),
      message: { role: 'assistant', content: [{ type: 'text', text: 'Resposta nova' }] }, usage: { outputTokens: 10 } })}\n`);
    copyFileSync(new URL('./fixtures/main-after-clear.jsonl', import.meta.url), join(project, `${OTHER}.jsonl`));
    await source.poll();
    expect(office.list().find((a) => a.id === id)).toMatchObject({ status: 'idle', stats: { tokensOut: 981 } });
    expect(office.list().map((a) => a.id)).toContain(`commandcode:${OTHER}`);

    const old = new Date(clock - PRESENT_MS - 1_000);
    utimesSync(path, old, old);
    await source.poll();
    expect(office.list().find((a) => a.id === id)?.status).toBe('offline');
    expect(source.transcriptPathOf(id)).toBeUndefined();
    expect(source.sources()[0].sessions).toBe(1);
  } finally {
    source.stop();
    tmp.cleanup();
  }
});

it('descobre a retomada de um transcript antigo em um projeto sem arquivos novos', async () => {
  const { tmp, project, path, clock, office, source } = setup();
  try {
    mkdirSync(project, { recursive: true });
    copyFileSync(new URL('./fixtures/main-tools.jsonl', import.meta.url), path);
    const old = new Date(clock.now - PRESENT_MS - 1_000);
    utimesSync(path, old, old);
    utimesSync(project, old, old);
    await source.poll();
    expect(office.list()).toEqual([]);

    appendFileSync(path, '\n');
    utimesSync(path, new Date(clock.now), new Date(clock.now));
    await source.poll();
    expect(source.transcriptPathOf(`commandcode:${SID}`)).toBe(path);
  } finally {
    tmp.cleanup();
  }
});

function setup(options: { dirs?: string[]; suggestions?: CommandCodeSettings; onCatalog?: (c: unknown) => void } = {}) {
  const tmp = tempDir();
  const dir = join(tmp.dir, '.commandcode');
  const projects = join(dir, 'projects');
  const project = join(projects, 'tmp-cc-spike');
  const path = join(project, `${SID}.jsonl`);
  mkdirSync(dir);
  const clock = { now: Date.now() };
  const now = () => clock.now;
  const accounts = new AccountsService({ dirs: [], home: tmp.dir, env: {}, now, onChange: () => {} });
  const office = new Office({ names: new NameStore(null), version: 'teste', startedAt: clock.now, now,
    accounts: (s) => accounts.list(s), sources: () => [], accountName: (id) => accounts.find(id)?.detected.name });
  const source = new CommandCodeSource({ accounts, office, dirs: [dir, ...(options.dirs ?? []).map((d) => join(tmp.dir, d))], now, onCatalog: options.onCatalog, suggestions: options.suggestions });
  for (const d of options.dirs ?? []) mkdirSync(join(tmp.dir, d), { recursive: true });
  const ev = (event: CommandCodeEvent['event'], extra: Partial<CommandCodeEvent> = {}): CommandCodeEvent => ({ event, sessionId: SID, at: clock.now, ...extra });
  return { tmp, projects, project, path, clock, office, source, ev };
}

it('sugestões: pede só em end_turn com fila vazia e opção ligada; guarda, limpa no turno e ao desligar', () => {
  const suggestions = new CommandCodeSettings(null);
  const { tmp, office, source, ev } = setup({ suggestions });
  try {
    source.applyModEvent(ev('session_start', { cwd: '/tmp/cc-spike', models: ['a/b'] }));
    const end = (stopReason: string) => {
      source.applyModEvent(ev('run_start'));
      return source.applyModEvent(ev('run_end', { stopReason }));
    };
    for (const reason of ['interrupted', 'run_error', 'max_turns']) expect(end(reason)).toEqual({ ok: true });
    source.applyModEvent(ev('queue', { queue: [{ id: 'm', text: 'x' }] }));
    expect(end('end_turn')).toEqual({ ok: true });
    source.applyModEvent(ev('queue', { queue: [] }));
    expect(end('end_turn')).toEqual({ ok: true, suggest: true });
    source.applyModEvent(ev('suggest_models', { suggestModels: [{ id: 'a/b', input: 1, output: 2 }] }));
    expect(suggestions.chooseSuggestModel({ id: 'a/b', input: 1, output: 2 })).toBe('ok');
    // Resposta ao pedido do modelo anterior: fora.
    source.applyModEvent(ev('prediction', { blocked: 'zdr' }));
    expect(suggestions.suggestionsBlocked).toBeUndefined();
    expect(end('end_turn')).toEqual({ ok: true, suggest: { model: 'a/b', maxInput: 1, maxOutput: 2 } });
    const agent = () => office.list()[0]!;
    source.applyModEvent(ev('prediction', { predictions: ['Roda os testes'] }));
    expect(agent().prediction).toEqual(['Roda os testes']);
    source.applyModEvent(ev('run_start'));
    expect(agent().prediction).toBeUndefined();
    // Atrasada, com o turno novo em andamento: fica de fora.
    source.applyModEvent(ev('prediction', { predictions: ['velha'] }));
    expect(agent().prediction).toBeUndefined();
    source.applyModEvent(ev('run_end', { stopReason: 'end_turn' }));
    source.applyModEvent(ev('prediction', { blocked: 'price' }));
    expect(suggestions.suggestionsBlocked).toBe('price');
    source.applyModEvent(ev('prediction', { predictions: ['b'] }));
    expect(suggestions.suggestionsBlocked).toBeUndefined();
    suggestions.setSuggestions(false);
    source.clearPredictions();
    expect(agent().prediction).toBeUndefined();
    source.applyModEvent(ev('prediction', { predictions: ['c'] }));
    expect(agent().prediction).toBeUndefined();
    expect(end('end_turn')).toEqual({ ok: true });
  } finally {
    source.stop();
    tmp.cleanup();
  }
});

it('aplica a aparência do personagem pedido à sessão do Command Code', () => {
  const { tmp, office, source, ev } = setup();
  try {
    office.cast.put({ id: 'ana', name: 'Ana', kind: 'main', look: 'f', seed: 314 });
    expect(source.applyModEvent(ev('session_start', { cwd: '/tmp/cc-spike', cast: 'ana' }))).toMatchObject({ ok: true });
    expect(office.list()).toMatchObject([{ provider: 'commandcode', cast: 'ana', name: 'Ana', look: 'f', seed: 314 }]);
  } finally {
    source.stop();
    tmp.cleanup();
  }
});

it('session_start faz entrar; run_start/run_end, ferramentas e o que o mod sabe chegam ao agente', async () => {
  const { tmp, projects, project, path, clock, office, source, ev } = setup();
  try {
    expect(source.applyModEvent(ev('heartbeat'))).toMatchObject({ ok: false });
    expect(source.applyModEvent(ev('session_start', { sessionFile: join(tmp.dir, `${SID}.jsonl`), cwd: '/tmp/cc-spike' }))).toMatchObject({ ok: false });
    mkdirSync(projects);
    symlinkSync(tmp.dir, join(projects, 'outside'), 'dir');
    expect(source.applyModEvent(ev('session_start', { sessionFile: join(projects, 'outside', `${SID}.jsonl`) }))).toMatchObject({ ok: false });

    expect(source.applyModEvent(ev('session_start', { cwd: '/tmp/cc-spike', cast: 'novo-1a2b3c4d', models: ['a/b', 'stealth/glyph-cluster:free'],
      nonZdrModels: ['stealth/glyph-cluster:free'],
      prices: { 'a/b': { input: 0.15, output: 0.6 } }, model: 'stealth/glyph-cluster:free', effort: 'low' }))).toEqual({ ok: true });
    expect(office.list()).toMatchObject([{ status: 'idle', roomId: normalizeCwd('/tmp/cc-spike'), cast: 'novo-1a2b3c4d',
      model: 'stealth/glyph-cluster:free', thinking: 'low', models: ['a/b', 'stealth/glyph-cluster:free'] }]);
    // Sem .jsonl ainda: a conversa abre num caminho que não existe, com o parser do Command Code.
    const pending = source.transcriptPathOf(`commandcode:${SID}`);
    expect(pending).toBe(join(projects, '.habblaud-sem-arquivo', `${SID}.jsonl`));
    expect(existsSync(pending!)).toBe(false);
    expect(source.terminalParser(`commandcode:${SID}`)).toBeDefined();
    // Algo no lugar do caminho de espera (pasta ou link): sem conversa, nunca lê o que estiver lá.
    mkdirSync(join(projects, '.habblaud-sem-arquivo'));
    expect(source.transcriptPathOf(`commandcode:${SID}`)).toBeUndefined();
    rmSync(join(projects, '.habblaud-sem-arquivo'), { recursive: true });
    symlinkSync(join(tmp.dir, 'nao-existe'), join(projects, '.habblaud-sem-arquivo'));
    expect(source.transcriptPathOf(`commandcode:${SID}`)).toBeUndefined();
    rmSync(join(projects, '.habblaud-sem-arquivo'));
    expect(source.applyModEvent(ev('run_start'))).toMatchObject({ ok: true });
    expect(office.list()[0].status).toBe('working');
    source.applyModEvent(ev('tool_running', { tool: { id: 'c1', name: 'write_file', input: { file_path: 'a.txt' } } }));
    expect(office.list()[0]).toMatchObject({ status: 'working', activity: { kind: 'write', tool: 'write_file' } });
    source.applyModEvent(ev('tool_done', { tool: { id: 'c1', name: 'write_file', input: {} } }));
    expect(office.list()[0].activity).toMatchObject({ kind: 'think' });
    source.applyModEvent(ev('permission_requested', { tool: { id: 'c2', name: 'shell_command', input: { command: 'ls' } } }));
    expect(office.list()[0]).toMatchObject({ status: 'waiting' });
    source.applyModEvent(ev('permission_resolved', { tool: { id: 'c2', name: 'shell_command', input: {} } }));
    expect(office.list()[0].status).toBe('working');
    source.applyModEvent(ev('heartbeat', { context: { tokens: 1_000, window: 256_000 }, effort: 'high' }));
    expect(office.list()[0]).toMatchObject({ context: { tokens: 1_000, window: 256_000 }, thinking: 'high', models: ['a/b', 'stealth/glyph-cluster:free'],
      modelPrices: { 'a/b': { input: 0.15, output: 0.6 } }, nonZdrModels: ['stealth/glyph-cluster:free'] });
    source.applyModEvent(ev('session_start', { models: ['stealth/glyph-cluster:free'] }));
    expect(office.list()[0]).not.toHaveProperty('nonZdrModels');
    expect(source.applyModEvent(ev('run_end'))).toMatchObject({ ok: true });
    expect(office.list()[0].status).toBe('idle');
    // Batimento corrige um run_start/run_end perdido.
    source.applyModEvent(ev('heartbeat', { idle: false }));
    expect(office.list()[0].status).toBe('working');
    source.applyModEvent(ev('heartbeat', { idle: true }));
    expect(office.list()[0].status).toBe('idle');

    // O arquivo aparece: o tracker junta título e estatísticas, mas o estado segue o mod (sem volta a ocioso por tempo).
    source.applyModEvent(ev('run_start'));
    mkdirSync(project);
    copyFileSync(new URL('./fixtures/main-tools.jsonl', import.meta.url), path);
    utimesSync(path, new Date(clock.now), new Date(clock.now));
    clock.now += 20_000;
    source.applyModEvent(ev('heartbeat'));
    clock.now += 20_000;
    await source.poll();
    expect(office.list()[0]).toMatchObject({ status: 'working', stats: { tokensOut: 971 }, model: 'stealth/glyph-cluster:free' });
    expect(source.transcriptPathOf(`commandcode:${SID}`)).toBe(path);
  } finally {
    tmp.cleanup();
  }
});

it('sem evento do mod por 30 s a sessão sai, e session_end a tira na hora', async () => {
  const { tmp, project, path, clock, office, source, ev } = setup();
  try {
    mkdirSync(project, { recursive: true });
    copyFileSync(new URL('./fixtures/main-tools.jsonl', import.meta.url), path);
    utimesSync(path, new Date(clock.now), new Date(clock.now));
    source.applyModEvent(ev('session_start', { sessionFile: path, idle: true }));
    expect(office.list()[0].status).toBe('idle');
    clock.now += 30_000;
    await source.poll();
    expect(office.list()[0].status).toBe('idle');
    clock.now += 1;
    await source.poll();
    expect(office.list()[0].status).toBe('offline');
    // Batimento perdido volta com qualquer evento, sem esperar escrita no arquivo.
    expect(source.applyModEvent(ev('heartbeat', { idle: true, cwd: CWD }))).toMatchObject({ ok: true, needsStart: true });
    expect(office.list()[0].status).toBe('idle');
    expect(source.applyModEvent(ev('session_end'))).toEqual({ ok: true });
    expect(source.applyModEvent(ev('heartbeat'))).toEqual({ ok: true });
    await source.poll();
    expect(office.list()[0].status).toBe('offline');

    clock.now += 1_000;
    source.applyModEvent(ev('session_start', { sessionFile: path, idle: true }));
    expect(office.list()[0].status).toBe('idle');
    expect(source.applyModEvent(ev('session_end'))).toMatchObject({ ok: true });
    expect(office.list()[0].status).toBe('offline');
    await source.poll();
    expect(office.list()[0].status).toBe('offline');
  } finally {
    tmp.cleanup();
  }
});

it('/clear (fim + início com id novo) troca a sessão do agente sem duplicar', async () => {
  const { tmp, office, source, ev } = setup();
  try {
    source.applyModEvent(ev('session_start', { cwd: '/tmp/cc-spike', cast: 'novo-1a2b3c4d' }));
    source.applyModEvent(ev('session_end'));
    source.applyModEvent(ev('session_start', { sessionId: OTHER, cwd: '/tmp/cc-spike', cast: 'novo-1a2b3c4d' }));
    await source.poll();
    const present = office.list().filter((a) => a.status !== 'offline');
    expect(present).toMatchObject([{ id: `commandcode:${OTHER}`, sessionId: OTHER, status: 'idle', cast: 'novo-1a2b3c4d' }]);
  } finally {
    tmp.cleanup();
  }
});

it('acha o último modelo da conversa, inclusive o trocado sem resposta', () => {
  const { tmp, project, path, clock, source } = setup();
  try {
    mkdirSync(project, { recursive: true });
    const line = (type: string, model: string) => `${JSON.stringify({ type, id: '00000001', parentId: null, model })}\n`;
    appendFileSync(path, head(clock.now) + line('message', 'a/velho') + line('model_change', 'b/novo') + row('00000002', null, 'user', [{ type: 'text', text: 'oi' }], clock.now));
    const sid = path.split('/').at(-1)!.replace('.jsonl', '');
    expect(source.lastModelOf(sid)).toBe('b/novo');
    expect(source.lastModelOf('00000000-0000-4000-8000-000000000000')).toBeUndefined();
  } finally {
    tmp.cleanup();
  }
});

it('leva as tarefas do transcript ao agente', async () => {
  const { tmp, project, path, office, source } = setup();
  try {
    mkdirSync(project, { recursive: true });
    copyFileSync(new URL('./fixtures/main-1.96.jsonl', import.meta.url), path);
    await source.poll();
    expect(office.list()[0].tasks.map((t) => [t.id, t.status])).toEqual([['7', 'in_progress'], ['8', 'completed']]);
  } finally {
    source.stop();
    tmp.cleanup();
  }
});

const CWD = '/tmp/cc-spike';
const ID = `commandcode:${SID}`;
const row = (id: string, parentId: string | null, role: string, content: unknown[], at: number) =>
  `${JSON.stringify({ type: 'message', id, parentId, timestamp: new Date(at).toISOString(), message: { role, content } })}\n`;
const head = (at: number) => `${JSON.stringify({ type: 'session', id: SID, cwd: CWD, timestamp: new Date(at).toISOString() })}\n`;

it('agente fechado pelo escritório (dispensa/troca) entra de novo quando a conversa é retomada', () => {
  const { tmp, office, source, ev } = setup();
  try {
    source.applyModEvent(ev('session_start', { cwd: CWD }));
    office.closeMain(ID);
    expect(source.applyModEvent(ev('session_start', { cwd: CWD })).ok).toBe(true);
    expect(office.list()).toMatchObject([{ id: ID, status: 'idle' }]);
  } finally {
    tmp.cleanup();
  }
});

it('pede os modelos, avisa o catálogo, guarda o terminal e herda o estado sem `idle`', () => {
  const catalog: unknown[] = [];
  const { tmp, office, source, ev } = setup({ onCatalog: (c) => catalog.push(c) });
  try {
    expect(source.applyModEvent(ev('session_start', { cwd: CWD }))).toEqual({ ok: true });
    expect(source.applyModEvent(ev('run_start'))).toEqual({ ok: true, needsStart: true });
    expect(source.terminalOf(ID)).toBeUndefined();
    expect(source.applyModEvent(ev('session_start', { models: ['a/b'], pid: 42, pane: '%3' }))).toEqual({ ok: true });
    expect(office.list()[0].status).toBe('working');
    expect(catalog).toEqual([{ models: ['a/b'], nonZdrModels: [] }]);
    expect(source.terminalOf(ID)).toEqual({ sessionId: SID, pid: 42, pane: '%3' });
    expect(source.applyModEvent(ev('heartbeat', { idle: false }))).toEqual({ ok: true });
  } finally {
    tmp.cleanup();
  }
});

it('conta suposta cede para a pasta em que o arquivo aparece', async () => {
  const { tmp, clock, office, source, ev } = setup({ dirs: ['.commandcode-b'] });
  try {
    source.applyModEvent(ev('session_start', { cwd: CWD }));
    expect(office.list()[0].account).toBe('.commandcode');
    const other = join(tmp.dir, '.commandcode-b', 'projects', 'p');
    mkdirSync(other, { recursive: true });
    appendFileSync(join(other, `${SID}.jsonl`), head(clock.now));
    await source.poll();
    expect(office.list()[0].account).toBe('.commandcode-b');
  } finally {
    tmp.cleanup();
  }
});

it('chamada vista pelo arquivo e pelo mod aparece uma vez e vira a atual', async () => {
  const { tmp, project, path, clock, office, source, ev } = setup();
  try {
    mkdirSync(project, { recursive: true });
    appendFileSync(path, head(clock.now));
    source.applyModEvent(ev('session_start', { sessionFile: path, cwd: CWD }));
    source.applyModEvent(ev('run_start'));
    appendFileSync(path, row('00000001', null, 'assistant', [{ type: 'tool_use', id: 'c1', name: 'write_file', input: { file_path: 'a.txt' } }], clock.now));
    await source.poll();
    source.applyModEvent(ev('tool_running', { tool: { id: 'c1', name: 'write_file', input: { file_path: 'a.txt' } } }));
    expect(office.detail(ID)!.history.filter((a) => a.tool === 'write_file')).toHaveLength(1);
    expect(office.list()[0].activity?.tool).toBe('write_file');
  } finally {
    tmp.cleanup();
  }
});

it('fim de turno: resume a resposta, não diz "concluiu" em erro/interrupção e não pendura sem texto', () => {
  const { tmp, project, path, clock, office, source, ev } = setup();
  const done = () => office.commit().notices.filter((n) => n.kind === 'done');
  try {
    mkdirSync(project, { recursive: true });
    appendFileSync(path, head(clock.now));
    source.applyModEvent(ev('session_start', { sessionFile: path, cwd: CWD }));
    for (const extra of [{ stopReason: 'run_error', error: 'sem crédito' }, { stopReason: 'interrupted' }]) {
      source.applyModEvent(ev('run_start'));
      source.applyModEvent(ev('run_end', extra));
      clock.now += 6_000;
      office.tick();
      expect(done()).toEqual([]);
    }
    source.applyModEvent(ev('run_start'));
    appendFileSync(path, row('00000001', null, 'user', [{ type: 'text', text: 'Faça.' }], clock.now)
      + row('00000002', '00000001', 'assistant', [{ type: 'text', text: 'Pronto, feito.' }], clock.now));
    source.applyModEvent(ev('run_end', { stopReason: 'end_turn' }));
    expect(done()).toMatchObject([{ excerpt: 'Pronto, feito.' }]);
    expect(office.list()[0]!.recent.filter((a) => a.kind === 'done')).toHaveLength(1);

    clock.now += 1_000;
    source.applyModEvent(ev('run_start'));
    source.applyModEvent(ev('run_end', { stopReason: 'end_turn' }));
    expect(done()).toEqual([]);
    clock.now += 5_000;
    office.tick();
    expect(done()).toHaveLength(1);
  } finally {
    tmp.cleanup();
  }
});

it('erro do modelo sai uma vez só, chegue antes o arquivo ou o mod', async () => {
  for (const fileFirst of [true, false]) {
    const { tmp, project, path, clock, office, source, ev } = setup();
    try {
      mkdirSync(project, { recursive: true });
      appendFileSync(path, head(clock.now));
      source.applyModEvent(ev('session_start', { sessionFile: path, cwd: CWD }));
      source.applyModEvent(ev('run_start'));
      const write = () => appendFileSync(path, row('00000001', null, 'user', [{ type: 'text', text: 'Error: sem crédito' }], clock.now));
      if (fileFirst) {
        write();
        await source.poll();
      }
      source.applyModEvent(ev('run_end', { stopReason: 'run_error', error: 'sem crédito' }));
      if (!fileFirst) {
        write();
        await source.poll();
      }
      expect(office.detail(ID)!.history.filter((a) => a.id.includes(':failed:'))).toHaveLength(1);
      expect(office.detail(ID)!.history.filter((a) => a.kind === 'error' || a.error)).toHaveLength(1);
      expect(office.commit().notices.filter((n) => n.kind === 'done')).toEqual([]);
    } finally {
      tmp.cleanup();
    }
  }
});

it('subagentes: criam, mostram a ferramenta, contam e os que sobram saem no fim do turno', () => {
  const { tmp, office, source, ev } = setup();
  try {
    source.applyModEvent(ev('session_start', { cwd: CWD }));
    source.applyModEvent(ev('run_start'));
    source.applyModEvent(ev('subagent', { phase: 'start', id: 'a1', type: 'explore' }));
    source.applyModEvent(ev('subagent', { phase: 'start', id: 'a2' }));
    source.applyModEvent(ev('subagent', { phase: 'tool', id: 'a1', tool: { id: 'a1:1', name: 'shell_command', input: { command: 'ls' } } }));
    const subs = () => office.list().filter((a) => a.kind === 'sub');
    expect(subs().map((a) => [a.status, a.activity?.tool])).toEqual([['working', 'shell_command'], ['working', undefined]]);
    expect(office.get(ID)!.stats.subagents).toBe(2);
    source.applyModEvent(ev('subagent', { phase: 'stop', id: 'a1' }));
    expect(subs().map((a) => a.status)).toEqual(['done', 'working']);
    source.applyModEvent(ev('run_end', { stopReason: 'end_turn' }));
    expect(subs().map((a) => a.status)).toEqual(['done', 'done']);
    source.applyModEvent(ev('permission_requested', { tool: { id: 'q', name: 'ask_user_question', input: {} } }));
    expect(office.get(ID)).toMatchObject({ status: 'waiting', waitingFor: 'responder uma pergunta' });
  } finally {
    tmp.cleanup();
  }
});

it('publica `stopNow` só quando o mod conferiu o terminal', () => {
  const { tmp, office, source, ev } = setup();
  try {
    source.applyModEvent(ev('session_start', { cwd: CWD }));
    expect(office.get(ID)).not.toHaveProperty('stopNow');
    source.applyModEvent(ev('heartbeat', { stopNow: true }));
    expect(office.get(ID)!.stopNow).toBe(true);
    source.applyModEvent(ev('heartbeat'));
    expect(office.get(ID)).not.toHaveProperty('stopNow');
  } finally {
    tmp.cleanup();
  }
});

it('skills e fila do mod: catálogo por sessão; fila ausente, mascarada e vazia', () => {
  const { tmp, office, source, ev } = setup();
  try {
    const id = `commandcode:${SID}`;
    source.applyModEvent(ev('session_start', { cwd: '/tmp/cc-spike' }));
    const agent = () => office.list().find((a) => a.id === id)!;
    expect(source.skillsOf(id)).toBeUndefined();
    expect(agent()).not.toHaveProperty('skillsAvailable');
    expect(agent()).not.toHaveProperty('queuedMessages');
    source.applyModEvent(ev('skills_catalog', { cwd: '/tmp/cc-spike', skills: [] }));
    expect(source.skillsOf(id)).toEqual([]);
    expect(agent().skillsAvailable).toBe(true);
    source.applyModEvent(ev('queue', { queue: [{ id: 'm1', text: 'token sk-ant-api03-abcdefghijklmnopqrstuvwxyz0123456789' }] }));
    expect(agent().queuedMessages).toMatchObject([{ id: 'm1' }]);
    expect(agent().queuedMessages![0]!.text).not.toContain('abcdefghijklmnopqrstuvwxyz');
    source.applyModEvent(ev('queue', { queue: [] }));
    expect(agent().queuedMessages).toEqual([]);
    source.applyModEvent(ev('session_end'));
    expect(source.skillsOf(id)).toBeUndefined();
    expect(agent()).not.toHaveProperty('queuedMessages');
  } finally {
    source.stop();
    tmp.cleanup();
  }
});
