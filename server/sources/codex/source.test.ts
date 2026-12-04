// Integração da fonte do Codex: um CODEX_HOME temporário (rollouts e locks sintéticos), o AccountsService e o Office.
import { mkdirSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AgentInfo, Notice } from '../../../shared/types';
import { AccountsService } from '../../accounts/service';
import { log, setQuiet } from '../../log';
import { NameStore } from '../../model/names';
import { Office } from '../../model/office';
import { codexHome, R, SOURCES, threadId } from '../../test/codex-fixtures';
import { appendRaw, bigTurn, fakeLockProber } from '../../test/codex-fixtures-source';
import { grandchildSource, Q } from '../../test/codex-fixtures-source-ii';
import { writeLines } from '../../test/fixtures';
import { MAX_LINE_BYTES } from '../tail';
import { readLocks, RolloutIndex } from './files';
import { CodexSource, LOCK_SETTLE_MS, scanPrefix, SUB_FOLLOWUP_GRACE_MS } from './source';

setQuiet(true);

const T = threadId(1);
const C = threadId(2);
const KEY = `.codex:${T}`;

it('reclassifica a atividade no escritório sem duplicá-la nem mostrar o início do token', () => {
  const ctx = setup();
  const at = ctx.now();
  const path = ctx.home.rollout(T, [R.meta(T, { at: at - 5_000 }), R.taskStarted('turn', at - 4_000)]);
  ctx.home.lock(T, at - 5_000);
  ctx.source.boot();
  ctx.home.append(path, [R.functionCall('call_9', 'exec_command', { cmd: 'Select-String x' }, at)]);
  ctx.poll();
  expect(ctx.agent()?.activity).toMatchObject({ id: `${KEY}#call_9`, kind: 'run' });

  ctx.advance(1_000);
  const line = JSON.parse(R.command(T, 'turn', 'call_9', 'Select-String x', { at: ctx.now(), output: 'ok' }));
  line.payload.item.parsed_cmd = [{ type: 'search', query: `checking npm_${'a'.repeat(36)}` }];
  ctx.home.append(path, [JSON.stringify(line)]);
  ctx.poll();
  expect(ctx.agent()?.activity).toMatchObject({ id: `${KEY}#call_9`, kind: 'search', at });
  const history = ctx.office.detail(KEY)!.history.filter((a) => a.id === `${KEY}#call_9`);
  expect(history).toHaveLength(1);
  expect(history[0].text).toContain('npm_***');
  expect(history[0].detail).not.toContain('npm_a');
});

let cleanups: Array<() => void> = [];
afterEach(() => {
  for (const c of cleanups) c();
  cleanups = [];
});

/**
 * `locks`: como a sondagem vê os locks do fixture (arquivos vazios que ninguém trava). 'held' (padrão) = Windows/Linux
 * com a trava segura; 'exists' = macOS/Docker (só a existência, estado 'unknown'). `ctx.locks.set` muda uma thread.
 */
function setup(opts: { names?: string[]; noLocks?: boolean; locks?: 'held' | 'exists'; env?: (dirs: string[]) => NodeJS.ProcessEnv } = {}) {
  const locks = fakeLockProber(opts.locks === 'exists' ? 'exists' : 'win32');
  const homes = (opts.names ?? ['.codex']).map((n) => codexHome(n));
  const home = homes[0];
  cleanups.push(...homes.map((h) => h.cleanup));
  if (opts.noLocks) rmSync(join(home.dir, 'thread-writer-locks'), { recursive: true });
  let clock = Date.now();
  const now = () => clock;
  const late: { office?: Office } = {};
  const accounts = new AccountsService({ dirs: [], home: home.home, env: {}, now, onChange: () => late.office?.markDirty() });
  const office = new Office({
    names: new NameStore(null),
    version: 'teste',
    startedAt: clock,
    accounts: (s) => accounts.list(s),
    sources: () => [],
    accountName: (id) => accounts.find(id)?.detected.name,
    now,
  });
  late.office = office;
  const dirs = homes.map((h) => h.dir);
  const source = new CodexSource({ accounts, office, dirs, env: opts.env?.(dirs) ?? {}, home: home.home, now, watch: false, lockProber: locks.prober });
  // Para antes de apagar as pastas (nenhum ciclo agendado roda depois).
  cleanups.unshift(() => source.stop());
  const notices: Notice[] = [];
  return {
    home,
    homes,
    accounts,
    office,
    source,
    notices,
    locks,
    advance(ms: number) {
      clock += ms;
    },
    now,
    poll() {
      source.poll();
      office.tick();
      notices.push(...office.commit().notices);
    },
    agents(): AgentInfo[] {
      return office.commit().snapshot.agents;
    },
    agent(id = KEY): AgentInfo | undefined {
      return office.commit().snapshot.agents.find((a) => a.id === id);
    },
    hook(input: Record<string, unknown>, account?: string): boolean {
      return source.applyHookEvent(account, input);
    },
  };
}
it('scanPrefix uses the source clock and keeps one replacement per call', async () => {
  const ctx = setup();
  const at = ctx.now() - 60_000;
  const call = JSON.parse(R.functionCall('call_1', 'exec_command', { cmd: 'npm test' }, at));
  delete call.timestamp;
  const path = ctx.home.rollout(T, [R.meta(T, { at }), JSON.stringify(call), JSON.stringify(call)]);
  const { activities } = await scanPrefix(path, Buffer.byteLength([R.meta(T, { at }), JSON.stringify(call), JSON.stringify(call)].join('\n')) + 1, KEY, 2, ctx.now());
  expect(activities.filter((a) => a.id === `${KEY}#call_1`)).toHaveLength(1);
  expect(activities.find((a) => a.id === `${KEY}#call_1`)?.at).toBe(ctx.now());
});

it('scanPrefix retains distinct calls and applies a classification replacement', async () => {
  const ctx = setup();
  const at = ctx.now() - 60_000;
  const parsed = JSON.parse(R.command(T, 'turn', 'call_2', 'cat src/a.ts', { at: at + 3, output: 'ok' }));
  parsed.payload.item.parsed_cmd = [{ type: 'read', cmd: 'cat src/a.ts', name: 'a.ts', path: 'src/a.ts' }];
  const lines = [
    R.meta(T, { at }),
    R.functionCall('call_1', 'exec_command', { cmd: 'npm test' }, at + 1),
    R.functionCall('call_2', 'exec_command', { cmd: 'cat src/a.ts' }, at + 2),
    JSON.stringify(parsed),
  ];
  const path = ctx.home.rollout(T, lines);
  const { activities } = await scanPrefix(path, Buffer.byteLength(lines.join('\n')) + 1, KEY, 2, ctx.now());
  expect(activities.map((a) => a.id)).toEqual([`${KEY}#call_1`, `${KEY}#call_2`]);
  expect(activities[1]).toMatchObject({ kind: 'read', at: at + 2 });
});
it('reads the final completion when a subagent lock disappears', () => {
  for (const unlock of [false, true]) {
    const ctx = setup();
    const at = ctx.now() - 10_000;
    const subId = `.codex:${C}`;
    ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('p1', at)]);
    const sub = ctx.home.rollout(C, [R.meta(C, { at, sessionId: T, source: SOURCES.sub(T, 'worker') }), R.taskStarted('s1', at)]);
    ctx.home.lock(T, at);
    ctx.home.lock(C, at);
    ctx.source.boot();
    ctx.home.append(sub, [R.agent(C, 's1', 'sa', 'Revisado.', ctx.now()), R.taskComplete('s1', ctx.now() + 1, 61_000)]);
    if (unlock) ctx.home.unlock(C);
    ctx.poll();
    expect(ctx.agent(subId)?.status).toBe('done');
    expect(ctx.agent(subId)?.recent.filter((a) => a.kind === 'done')).toHaveLength(1);
    expect(ctx.agent(subId)?.recent.some((a) => a.detail?.includes('Revisado.'))).toBe(true);
  }
});

it('does not revive a stopped subagent when its completion arrives in the same batch', () => {
  const ctx = setup();
  const at = ctx.now() - 10_000;
  const subId = `.codex:${C}`;
  ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('p1', at)]);
  const sub = ctx.home.rollout(C, [R.meta(C, { at, sessionId: T, source: SOURCES.sub(T, 'worker') }), R.taskStarted('s1', at)]);
  ctx.home.lock(T, at);
  ctx.home.lock(C, at);
  ctx.source.boot();
  ctx.hook({ hook_event_name: 'SubagentStop', session_id: T, agent_id: C, agent_type: 'worker', cwd: '/projetos/loja', turn_id: 's1' });
  ctx.poll();
  ctx.advance(10);
  ctx.home.append(sub, [R.agent(C, 's1', 'sa', 'Revisado.', ctx.now()), R.taskComplete('s1', ctx.now() + 1)]);
  ctx.poll();
  expect(ctx.agent(subId)?.status).toBe('done');
  expect(ctx.notices.filter((n) => n.text.includes('entregou'))).toHaveLength(1);
  expect(ctx.agent(subId)?.recent.filter((a) => a.kind === 'done')).toHaveLength(1);
});

it('rescans inactive accounts and chooses usage by line time rather than file mtime', () => {
  const ctx = setup();
  const old = ctx.now() - 7_200_000;
  ctx.home.rollout(T, [R.meta(T, { at: old }), R.tokens({ input: 1, output: 1, at: old, rateLimits: { primary: { used: 10 }, plan: 'plus' } })], { mtime: old });
  ctx.source.boot();
  const recent = ctx.now() - 60_000;
  const t3 = threadId(3);
  const t4 = threadId(4);
  ctx.home.rollout(t3, [R.meta(t3, { at: recent }), R.tokens({ input: 1, output: 1, at: recent, rateLimits: { primary: { used: 55 }, plan: 'plus' } })], { archived: true, mtime: recent });
  ctx.home.rollout(t4, [R.meta(t4, { at: old }), R.tokens({ input: 1, output: 1, at: old, rateLimits: { primary: { used: 99 }, plan: 'plus' } })], { mtime: ctx.now() + 60_000 });
  ctx.advance(59_000);
  ctx.poll();
  expect(ctx.accounts.list(new Map())[0].usage?.fetchedAt).toBe(old);
  ctx.advance(1_000);
  ctx.poll();
  expect(ctx.accounts.list(new Map())[0].usage).toMatchObject({ fetchedAt: recent, fiveHour: { utilization: 55 } });
});



describe('fonte do Codex: presença pelos locks', () => {
  it('lock + rollout: agente principal na sala do projeto, com título, modelo, branch, tokens e status', () => {
    const ctx = setup();
    const t0 = ctx.now();
    const path = ctx.home.rollout(T, [
      R.meta(T, { at: t0 - 50_000, cwd: '/projetos/loja', branch: 'feat/x' }),
      R.turnContext({ at: t0 - 49_000, model: 'gpt-teste-codex' }),
      R.taskStarted('turn1', t0 - 48_000),
      R.user(T, 'turn1', 'u1', 'Rode os testes da loja', t0 - 47_000),
      R.command(T, 'turn1', 'call_1', 'npm test', { at: t0 - 46_000, output: 'ok' }),
      R.tokens({ input: 2_000, cached: 1_500, output: 300, at: t0 - 45_000 }),
    ]);
    ctx.home.lock(T, t0 - 60_000);
    ctx.source.boot();
    const a = ctx.agent()!;
    expect(a).toMatchObject({
      kind: 'main',
      provider: 'codex',
      account: '.codex',
      sessionId: T,
      roomId: '/projetos/loja',
      role: 'Agente principal (Codex)',
      status: 'working',
      title: 'Rode os testes da loja',
      model: 'gpt-teste-codex',
      gitBranch: 'feat/x',
    });
    expect(a.stats).toMatchObject({ tokensIn: 2_000, tokensOut: 300, toolCalls: 1 });
    expect(a.activity?.text).toBe('Rodando testes');
    expect(ctx.source.sources()).toEqual([{ label: '.codex', provider: 'codex', path: ctx.home.dir, sessions: 1, ok: true }]);
    expect(ctx.source.transcriptPathOf(KEY)).toBe(path);
    expect(ctx.source.terminalParser(KEY)).toBeDefined();
    expect(ctx.accounts.list(new Map())[0]).toMatchObject({ id: '.codex', provider: 'codex', name: 'Codex', short: 'X' });

    // Turno concluído: ociosa.
    ctx.advance(1_000);
    ctx.home.append(path, [R.agent(T, 'turn1', 'a1', 'Todos passaram.', ctx.now()), R.taskComplete('turn1', ctx.now() + 1)]);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('idle');
    expect(ctx.agent()?.activity?.kind).toBe('done');

    // Sem lock: fecha (depois da graça de 5 s do principal).
    ctx.home.unlock(T);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('idle');
    ctx.advance(4_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('idle');
    ctx.advance(1_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('offline');
    expect(ctx.notices.some((n) => n.text.includes('encerrou'))).toBe(true);
  });

  it('hook de thread revertido troca o rollout aberto e o caminho do terminal na hora', () => {
    const ctx = setup();
    const at = ctx.now() - 10_000;
    const old = ctx.home.rollout(T, [
      R.meta(T, { at }),
      R.taskStarted('t1', at),
      R.user(T, 't1', 'u1', 'Turno antigo', at + 1),
      R.command(T, 't1', 'c1', 'npm test', { at: at + 2 }),
      R.taskComplete('t1', at + 3),
    ], { mtime: at + 3 });
    ctx.home.lock(T, at);
    ctx.source.boot();
    expect(ctx.agent()).toMatchObject({ status: 'idle', title: 'Turno antigo', stats: { toolCalls: 1 } });
    const path = old.replace('.jsonl', `_${C}.jsonl`);
    writeFileSync(path, [
      R.meta(T, { at }),
      R.taskStarted('t2', ctx.now()),
      R.user(T, 't2', 'u2', 'Turno revertido', ctx.now() + 1),
    ].join('\n') + '\n');
    ctx.home.touch(path, ctx.now());
    expect(ctx.hook({ hook_event_name: 'SessionStart', session_id: T, transcript_path: path })).toBe(true);
    expect(ctx.source.transcriptPathOf(KEY)).toBe(realpathSync(path));
    expect(ctx.agent()).toMatchObject({ status: 'working', title: 'Turno revertido', stats: { toolCalls: 0 } });
    // Continua lendo só o novo: a escrita no antigo não encerra o turno revertido.
    ctx.home.append(old, [R.taskComplete('t1', ctx.now() + 2)]);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('working');
    ctx.home.append(path, [R.taskComplete('t2', ctx.now() + 3)]);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('idle');
  });

  it('rollout aberto pelo hook não é recarregado à toa (caminho com symlink, varredura e hook repetido)', () => {
    const ctx = setup();
    const at = ctx.now() - 10_000;
    const path = ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('t1', at), R.user(T, 't1', 'u1', 'Turno', at + 1)], { mtime: at + 1 });
    ctx.home.lock(T, at);
    ctx.source.boot();
    // O tmpdir do macOS passa por symlink (/var -> /private/var): o índice guarda um caminho e o hook manda o outro.
    const load = vi.spyOn(ctx.source as unknown as { load: (...a: unknown[]) => void }, 'load');
    ctx.hook({ hook_event_name: 'UserPromptSubmit', session_id: T, transcript_path: path });
    ctx.advance(3_000);
    ctx.poll();
    ctx.hook({ hook_event_name: 'UserPromptSubmit', session_id: T, transcript_path: path });
    ctx.advance(30_000);
    ctx.poll();
    expect(load.mock.calls.length <= 1).toBe(true);
    load.mockRestore();
  });

  it.each([
    { date: '2026/10/09', wait: 3_000 },
    { date: '2026/01/02', wait: 30_000 },
  ])('sem hook, revalida o rollout de thread revertido em $date sem perder as leituras entre varreduras', ({ date, wait }) => {
    const ctx = setup();
    const at = ctx.now() - 10_000;
    const old = ctx.home.rollout(T, [R.meta(T, { at }), R.user(T, 't1', 'u1', 'Turno antigo', at + 1), R.taskComplete('t1', at + 2)], { date, mtime: at + 2 });
    // A pasta antiga fica fora da varredura dos dois dias mais recentes.
    ctx.home.rollout(threadId(3), [], { date: '2026/10/10' });
    ctx.home.rollout(threadId(4), [], { date: '2026/10/09' });
    ctx.home.lock(T, at);
    ctx.source.boot();
    expect(ctx.source.transcriptPathOf(KEY)).toBe(old);
    expect(ctx.agent()).toMatchObject({ status: 'idle', title: 'Turno antigo' });
    const path = old.replace('.jsonl', `_${C}.jsonl`);
    writeFileSync(path, [R.meta(T, { at }), R.taskStarted('t2', ctx.now()), R.user(T, 't2', 'u2', 'Turno revertido', ctx.now() + 1)].join('\n') + '\n');
    ctx.home.touch(path, ctx.now());
    // Antes da próxima varredura, o tail atual ainda recebe linhas normalmente.
    ctx.home.append(old, [R.command(T, 't1', 'c1', 'npm test', { at: at + 3 })]);
    ctx.home.touch(old, at + 3);
    ctx.poll();
    expect(ctx.agent()?.stats.toolCalls).toBe(1);
    expect(ctx.source.transcriptPathOf(KEY)).toBe(old);
    ctx.advance(wait);
    ctx.poll();
    expect(ctx.source.transcriptPathOf(KEY)).toBe(path);
    expect(ctx.agent()).toMatchObject({ status: 'working', title: 'Turno revertido', stats: { toolCalls: 0 } });
  });

  it('mantém o rollout em leitura quando seu mtime atual é mais novo que o de outro arquivo do thread', () => {
    const ctx = setup();
    const at = ctx.now() - 10_000;
    const path = ctx.home.rollout(T, [R.meta(T, { at }), R.user(T, 't1', 'u1', 'Turno atual', at + 1), R.taskComplete('t1', at + 2)], { mtime: at + 2 });
    ctx.home.lock(T, at);
    ctx.source.boot();
    const other = path.replace('.jsonl', `_${C}.jsonl`);
    writeFileSync(other, [R.meta(T, { at }), R.user(T, 't2', 'u2', 'Outro rollout', at + 3), R.taskComplete('t2', at + 4)].join('\n') + '\n');
    ctx.home.touch(other, at + 4);
    ctx.home.append(path, [R.taskStarted('t3', ctx.now())]);
    ctx.home.touch(path, ctx.now());
    ctx.advance(3_000);
    ctx.poll();
    expect(ctx.source.transcriptPathOf(KEY)).toBe(path);
    expect(ctx.agent()).toMatchObject({ status: 'working', title: 'Turno atual' });
  });

  it('lock rápido (manutenção) não vira sessão; o que persiste uns segundos, vira', () => {
    const ctx = setup();
    ctx.home.rollout(T, [R.meta(T, { at: ctx.now() - 3_600_000 }), R.user(T, 't', 'u', 'antiga', ctx.now() - 3_600_000)], { mtime: ctx.now() - 3_600_000 });
    ctx.source.boot();
    ctx.home.lock(T, ctx.now());
    ctx.poll();
    ctx.advance(1_000);
    ctx.poll();
    expect(ctx.agent()).toBeUndefined();
    ctx.home.unlock(T);
    ctx.advance(1_000);
    ctx.poll();
    expect(ctx.agent()).toBeUndefined();
    // Retomada de verdade: o lock fica.
    ctx.home.lock(T, ctx.now());
    ctx.poll();
    expect(ctx.agent()).toBeUndefined();
    ctx.advance(3_500);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('idle');
  });

  it('só existência (macOS/Docker): lock velho de crash (última linha há mais de 12 h, sem hook) fica fora; escrita nova reabre', () => {
    const ctx = setup({ locks: 'exists' });
    const old = ctx.now() - 13 * 3600_000;
    const path = ctx.home.rollout(T, [R.meta(T, { at: old }), R.taskStarted('t', old), R.user(T, 't', 'u', 'oi', old)], { mtime: old });
    ctx.home.lock(T, old);
    ctx.source.boot();
    expect(ctx.agent()).toBeUndefined();
    ctx.advance(1_000);
    ctx.home.append(path, [R.taskStarted('t2', ctx.now()), R.user(T, 't2', 'u2', 'voltei', ctx.now())]);
    ctx.poll();
    expect(ctx.agent()).toMatchObject({ status: 'working' });
  });

  it('só existência (macOS/Docker): thread antigo retomado agora (lock novo, rollout parado há dias) aparece', () => {
    const ctx = setup({ locks: 'exists' });
    const old = ctx.now() - 3 * 86_400_000;
    ctx.home.rollout(T, [R.meta(T, { at: old, cwd: '/projetos/velho' }), R.user(T, 't', 'u', 'antigo', old), R.taskComplete('t', old + 10)], { mtime: old });
    ctx.home.lock(T, ctx.now() - 30_000);
    ctx.source.boot();
    expect(ctx.agent()).toMatchObject({ roomId: '/projetos/velho', status: 'idle', title: 'antigo' });
    // Lock sem rollout esquecido há mais de 12 h (crash antes do primeiro prompt): fora.
    ctx.home.lock(C, ctx.now() - 13 * 3600_000);
    ctx.poll();
    expect(ctx.agent(`.codex:${C}`)).toBeUndefined();
  });

  it('lock sem rollout (CLI aberta, ainda sem mensagem): fica fora até o projeto aparecer e entra direto na sala dele', () => {
    const ctx = setup();
    ctx.home.lock(T, ctx.now() - 20_000);
    ctx.source.boot();
    // O lock não diz a pasta: sem projeto, sem sala (nada de sala provisória).
    expect(ctx.agent()).toBeUndefined();
    expect(ctx.office.commit().snapshot.rooms).toEqual([]);
    ctx.home.rollout(T, [R.meta(T, { at: ctx.now(), cwd: '/projetos/api' }), R.taskStarted('t1', ctx.now()), R.user(T, 't1', 'u1', 'Comece', ctx.now())]);
    ctx.advance(3_100);
    ctx.poll();
    expect(ctx.agent()).toMatchObject({ roomId: '/projetos/api', status: 'working', title: 'Comece' });
    const rooms = ctx.office.commit().snapshot.rooms.map((r) => r.id);
    expect(rooms).toEqual(['/projetos/api']);
  });

  it('lock sem rollout: um hook que diz o projeto faz o agente entrar na hora, já na sala certa', () => {
    const ctx = setup();
    ctx.source.boot();
    ctx.home.lock(T, ctx.now() - 60_000);
    ctx.poll();
    expect(ctx.agent()).toBeUndefined();
    expect(ctx.hook({ hook_event_name: 'SessionStart', session_id: T, cwd: '/projetos/api', transcript_path: null, model: 'gpt-teste-codex', source: 'startup' })).toBe(true);
    expect(ctx.agent()).toMatchObject({ roomId: '/projetos/api', status: 'idle', provider: 'codex' });
  });

  it('threads internos (guardian, revisão) ficam fora', () => {
    const ctx = setup();
    const at = ctx.now() - 5_000;
    ctx.home.rollout(T, [R.meta(T, { at, source: SOURCES.guardian() }), R.taskStarted('t', at)]);
    ctx.home.rollout(C, [R.meta(C, { at, source: SOURCES.review() }), R.taskStarted('t', at)]);
    ctx.home.lock(T, at);
    ctx.home.lock(C, at);
    ctx.source.boot();
    expect(ctx.agents()).toEqual([]);
  });

  it('sem thread-writer-locks/: presença pelo rollout modificado nos últimos 30 min', () => {
    const ctx = setup({ noLocks: true });
    const old = ctx.now() - 2 * 3600_000;
    ctx.home.rollout(T, [R.meta(T, { at: ctx.now() - 60_000 }), R.user(T, 't', 'u', 'recente', ctx.now() - 60_000)]);
    ctx.home.rollout(C, [R.meta(C, { at: old }), R.user(C, 't', 'u', 'velha', old)], { mtime: old });
    ctx.source.boot();
    expect(ctx.agents().map((a) => a.id)).toEqual([KEY]);
  });
});

describe('fonte do Codex: sondagem da trava, leitura até a fronteira e mtime fora das decisões', () => {
  it('readLocks devolve o estado da sondagem de cada lock (o .coordination.lock fica de fora); sem a pasta, null', () => {
    const ctx = setup();
    ctx.home.lock(T, ctx.now() - 60_000);
    ctx.home.lock(C, ctx.now() - 30_000);
    writeFileSync(join(ctx.home.dir, 'thread-writer-locks', '.coordination.lock'), '');
    ctx.locks.set(C, 'free');
    const locks = readLocks(ctx.home.dir, ctx.locks.prober);
    expect(Object.fromEntries([...locks!].map(([id, l]) => [id, l.state]))).toEqual({ [T]: 'held', [C]: 'free' });
    rmSync(join(ctx.home.dir, 'thread-writer-locks'), { recursive: true });
    expect(readLocks(ctx.home.dir, ctx.locks.prober)).toBeNull();
  });

  it('trava segura (held): sessão aberta há mais de 12 h, com o rollout e o mtime parados há 13 h, continua presente', () => {
    const ctx = setup();
    const old = ctx.now() - 13 * 3600_000;
    ctx.home.rollout(T, [R.meta(T, { at: old, cwd: '/projetos/desktop' }), R.taskStarted('t', old), R.user(T, 't', 'u', 'oi', old), R.taskComplete('t', old + 1_000)], { mtime: old + 1_000 });
    ctx.home.lock(T, old);
    ctx.source.boot();
    expect(ctx.agent()).toMatchObject({ roomId: '/projetos/desktop', status: 'idle' });
    ctx.advance(60_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('idle');
  });

  it('trava órfã (free: o arquivo existe e ninguém segura) sai como lock sumido, depois da graça de 5 s do principal', () => {
    const ctx = setup();
    const at = ctx.now() - 60_000;
    ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('t', at), R.user(T, 't', 'u', 'oi', at)]);
    ctx.home.rollout(C, [R.meta(C, { at }), R.user(C, 't', 'u', 'órfã desde o boot', at)]);
    ctx.home.lock(T, at);
    ctx.home.lock(C, at);
    ctx.locks.set(C, 'free');
    ctx.source.boot();
    // Órfã no boot: nem entra.
    expect(ctx.agent(`.codex:${C}`)).toBeUndefined();
    expect(ctx.agent()?.status).toBe('working');
    ctx.locks.set(T, 'free');
    ctx.poll();
    ctx.advance(4_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('working');
    ctx.advance(1_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('offline');
    expect(ctx.notices.some((n) => n.text.includes('encerrou'))).toBe(true);
  });

  it('trava "livre" com o rollout crescendo há pouco não vale como órfã (outra máquina ou outro kernel); 60 s sem sinal de vida, sai', () => {
    // Arrange: sessão no escritório com a trava segura.
    const ctx = setup();
    const at = ctx.now() - 10_000;
    const path = ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('t', at), R.user(T, 't', 'u', 'rode os testes', at)]);
    ctx.home.lock(T, at);
    ctx.source.boot();
    expect(ctx.agent()?.status).toBe('working');

    // Act: a sondagem passa a dizer "livre", mas o rollout continua crescendo.
    ctx.locks.set(T, 'free');
    ctx.advance(1_000);
    ctx.home.append(path, [R.command(T, 't', 'c1', 'npm test', { at: ctx.now() })]);
    ctx.poll();
    ctx.advance(59_000);
    ctx.poll();

    // Assert
    expect(ctx.agent()?.status).toBe('working');
    ctx.advance(1_000);
    ctx.poll();
    ctx.advance(5_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('offline');
  });

  it('trava "livre" com um hook recente também não vale como órfã', () => {
    // Arrange
    const ctx = setup();
    const at = ctx.now() - 120_000;
    const path = ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('t', at), R.user(T, 't', 'u', 'rode os testes', at)]);
    ctx.home.lock(T, at);
    ctx.source.boot();
    ctx.locks.set(T, 'free');

    // Act
    ctx.hook({ hook_event_name: 'PreToolUse', session_id: T, transcript_path: path, tool_name: 'Bash', tool_use_id: 'call_1', tool_input: { command: 'npm test' } });
    ctx.advance(30_000);
    ctx.poll();

    // Assert
    expect(ctx.agent()?.status).toBe('working');
  });

  it('trava segura e turno aberto: 31 min sem escrever continua trabalhando (sem o "concluiu" falso)', () => {
    const ctx = setup();
    const at = ctx.now() - 60_000;
    ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('t', at), R.user(T, 't', 'u', 'rode a migração longa', at)]);
    ctx.home.lock(T, at);
    ctx.source.boot();
    expect(ctx.agent()?.status).toBe('working');
    ctx.advance(31 * 60_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('working');
    expect(ctx.notices.some((n) => n.text.includes('concluiu'))).toBe(false);
  });

  it('trava segura: boot com o turno aberto e a última linha de 40 min atrás sai trabalhando', () => {
    const ctx = setup();
    const at = ctx.now() - 40 * 60_000;
    ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('t', at), R.user(T, 't', 'u', 'compile tudo', at)], { mtime: at });
    ctx.home.lock(T, at);
    ctx.source.boot();
    expect(ctx.agent()?.status).toBe('working');
  });

  it('só existência (macOS/Docker): sem como saber se o processo vive, o corte de 30 min sem escrita continua (no boot e ao vivo)', () => {
    const ctx = setup({ locks: 'exists' });
    const old = ctx.now() - 40 * 60_000;
    const at = ctx.now() - 60_000;
    ctx.home.rollout(T, [R.meta(T, { at: old }), R.taskStarted('t', old), R.user(T, 't', 'u', 'compile tudo', old)], { mtime: old });
    ctx.home.rollout(C, [R.meta(C, { at }), R.taskStarted('t', at), R.user(C, 't', 'u', 'rode a migração', at)]);
    ctx.home.lock(T, old);
    ctx.home.lock(C, at);
    ctx.source.boot();
    expect(ctx.agent()?.status).toBe('idle');
    expect(ctx.agent(`.codex:${C}`)?.status).toBe('working');
    ctx.advance(31 * 60_000);
    ctx.poll();
    expect(ctx.agent(`.codex:${C}`)?.status).toBe('idle');
  });

  it('só existência: lock de 13 h com o turno aberto e a última linha de 13 h fica fora, mesmo com o mtime de agora', () => {
    const ctx = setup({ locks: 'exists' });
    const old = ctx.now() - 13 * 3600_000;
    // O mtime é o de agora (o arquivo acabou de ser gravado): não pode segurar o órfão.
    ctx.home.rollout(T, [R.meta(T, { at: old }), R.taskStarted('t', old), R.user(T, 't', 'u', 'oi', old + 1_000)]);
    ctx.home.lock(T, old);
    ctx.source.boot();
    expect(ctx.agent()).toBeUndefined();
    ctx.advance(1_000);
    ctx.poll();
    expect(ctx.agent()).toBeUndefined();
  });

  it('só existência: lock de 13 h com o mtime parado há 13 h e a última linha de 20 min continua presente', () => {
    const ctx = setup({ locks: 'exists' });
    const old = ctx.now() - 13 * 3600_000;
    const recent = ctx.now() - 20 * 60_000;
    ctx.home.rollout(
      T,
      [
        R.meta(T, { at: old, cwd: '/projetos/desktop' }),
        R.taskStarted('t1', old),
        R.taskComplete('t1', old + 1_000),
        R.taskStarted('t2', recent - 1_000),
        R.user(T, 't2', 'u2', 'e agora?', recent - 1_000),
        R.taskComplete('t2', recent),
      ],
      { mtime: old },
    );
    ctx.home.lock(T, old);
    ctx.source.boot();
    expect(ctx.agent()).toMatchObject({ roomId: '/projetos/desktop', status: 'idle' });
  });

  it('boot no meio de um turno de mais de 1 MB: principal e subagente trabalhando (a leitura vai até o task_started)', async () => {
    const ctx = setup();
    const start = ctx.now() - 20 * 60_000;
    // Última linha uns 17 min atrás: a regra do legacy (escreveu há menos de 90 s) não salvaria.
    const parent = bigTurn(T, 'p1', 1_200_000, start + 2_000);
    ctx.home.rollout(T, [R.meta(T, { at: start, cwd: '/projetos/loja' }), R.taskStarted('p1', start), R.user(T, 'p1', 'u', 'Refatore o módulo de pedidos', start + 1_000), ...parent]);
    const sub = bigTurn(C, 's1', 1_100_000, start + 5_000);
    ctx.home.rollout(C, [
      R.meta(C, { at: start + 3_000, sessionId: T, source: SOURCES.sub(T, 'worker') }),
      R.taskStarted('s1', start + 3_000),
      R.user(C, 's1', 'su', 'Ajuste os testes de pedidos', start + 4_000),
      ...sub,
    ]);
    ctx.home.lock(T, start);
    ctx.home.lock(C, start + 3_000);
    ctx.source.boot();
    expect(ctx.agent()).toMatchObject({ status: 'working', title: 'Refatore o módulo de pedidos', roomId: '/projetos/loja' });
    expect(ctx.agent(`.codex:${C}`)).toMatchObject({ kind: 'sub', parentId: KEY, status: 'working' });
    // O começo (antes da varredura) chega em segundo plano sem contar nada duas vezes.
    await ctx.source.idle();
    expect(ctx.agent()?.stats.toolCalls).toBe(parent.length);
  });

  it('attach com a última linha pela metade: sem exceção, e a atividade sai uma vez só quando a linha completa chega', () => {
    const ctx = setup();
    const at = ctx.now() - 10_000;
    const path = ctx.home.rollout(T, [
      R.meta(T, { at }),
      R.taskStarted('t1', at),
      R.user(T, 't1', 'u1', 'Gere o build', at + 1_000),
      R.command(T, 't1', 'call_1', 'npm test', { at: at + 2_000, output: 'ok' }),
    ]);
    const last = R.command(T, 't1', 'call_2', 'npm run build', { at: ctx.now() - 1_000, output: 'pronto' });
    const cut = Math.floor(last.length / 2);
    appendRaw(path, last.slice(0, cut));
    ctx.home.lock(T, at);
    expect(() => ctx.source.boot()).not.toThrow();
    const build = () => ctx.office.detail(KEY)!.history.filter((a) => a.id === `${KEY}#call_2`);
    expect(ctx.agent()?.status).toBe('working');
    expect(ctx.office.detail(KEY)!.history.some((a) => a.id === `${KEY}#call_1`)).toBe(true);
    expect(build()).toHaveLength(0);
    ctx.advance(500);
    ctx.poll();
    expect(build()).toHaveLength(0);
    appendRaw(path, `${last.slice(cut)}\n`);
    ctx.advance(500);
    ctx.poll();
    expect(build()).toHaveLength(1);
    ctx.advance(500);
    ctx.poll();
    expect(build()).toHaveLength(1);
  });

  it('sem thread-writer-locks/: o mtime só escolhe o que abrir; rollout com a última linha de 2 h fica fora até crescer', () => {
    const ctx = setup({ noLocks: true });
    const old = ctx.now() - 2 * 3600_000;
    // mtime de agora, conteúdo de 2 h atrás.
    const path = ctx.home.rollout(T, [R.meta(T, { at: old }), R.user(T, 't', 'u', 'velha', old)]);
    ctx.source.boot();
    expect(ctx.agent()).toBeUndefined();
    ctx.advance(1_000);
    ctx.home.append(path, [R.taskStarted('t2', ctx.now()), R.user(T, 't2', 'u2', 'voltei', ctx.now())]);
    ctx.poll();
    expect(ctx.agent()).toMatchObject({ status: 'working' });
  });
});

describe('fonte do Codex: subagentes', () => {
  it('subagente entra como sub do pai enquanto trabalha e entrega ao concluir o turno', () => {
    const ctx = setup();
    const at = ctx.now() - 10_000;
    ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('p1', at), R.user(T, 'p1', 'u', 'Investigue com ajuda', at)]);
    const sub = ctx.home.rollout(C, [
      R.meta(C, { at: at + 1_000, sessionId: T, source: SOURCES.sub(T, 'explorer') }),
      R.taskStarted('s1', at + 1_000),
      R.user(C, 's1', 'su', 'Procure onde o login é validado', at + 1_100),
    ]);
    ctx.home.lock(T, at);
    ctx.home.lock(C, at + 1_000);
    ctx.source.boot();
    expect(ctx.agent(`.codex:${C}`)).toMatchObject({
      kind: 'sub',
      provider: 'codex',
      parentId: KEY,
      sessionId: C,
      role: 'Explorer',
      title: 'Procure onde o login é validado',
      status: 'working',
      roomId: '/projetos/loja',
    });
    ctx.advance(1_000);
    ctx.home.append(sub, [R.agent(C, 's1', 'sa', 'Está em auth.ts', ctx.now()), R.taskComplete('s1', ctx.now() + 1)]);
    ctx.poll();
    expect(ctx.agent(`.codex:${C}`)?.status).toBe('done');
    expect(ctx.notices.some((n) => n.text.includes('entregou'))).toBe(true);
    // Volta a trabalhar (o pai mandou outra tarefa).
    ctx.advance(1_000);
    ctx.home.append(sub, [R.taskStarted('s2', ctx.now())]);
    ctx.poll();
    expect(ctx.agent(`.codex:${C}`)?.status).toBe('working');
    // Lock sumiu com o turno aberto: ele pode voltar com o mesmo id (followup_task); entrega e sai depois da graça.
    ctx.home.unlock(C);
    ctx.poll();
    expect(ctx.agent(`.codex:${C}`)?.status).toBe('working');
    ctx.advance(2_000);
    ctx.poll();
    expect(ctx.agent(`.codex:${C}`)?.status).toBe('working');
    ctx.advance(SUB_FOLLOWUP_GRACE_MS);
    ctx.poll();
    expect(ctx.agent(`.codex:${C}`)?.status).toBe('done');
    expect(ctx.agent()?.status).toBe('working');
  });

  it('subagente já ocioso ao subir não aparece', () => {
    const ctx = setup();
    const at = ctx.now() - 10_000;
    ctx.home.rollout(T, [R.meta(T, { at })]);
    ctx.home.rollout(C, [R.meta(C, { at, sessionId: T, source: SOURCES.sub(T) }), R.taskStarted('s', at), R.taskComplete('s', at + 10)]);
    ctx.home.lock(T, at);
    ctx.home.lock(C, at);
    ctx.source.boot();
    expect(ctx.agents().map((a) => a.id)).toEqual([KEY]);
  });
});

describe('fonte do Codex: uso do plano', () => {
  it('o rate_limits mais recente entre as sessões vai para a conta, com o plano; sem cota', () => {
    const ctx = setup();
    const at = ctx.now() - 60_000;
    ctx.home.rollout(T, [R.meta(T, { at }), R.tokens({ input: 1, output: 1, at, rateLimits: { primary: { used: 30 }, plan: 'pro' } })]);
    ctx.home.rollout(C, [R.meta(C, { at: at - 1_000 }), R.tokens({ input: 1, output: 1, at: at - 1_000, rateLimits: { primary: { used: 99 } } })]);
    ctx.home.lock(T, at);
    ctx.home.lock(C, at);
    ctx.source.boot();
    const acc = ctx.accounts.list(new Map())[0];
    expect(acc).toMatchObject({ id: '.codex', plan: 'Pro', usageStatus: 'ok', usage: { source: 'codex', fetchedAt: at, fiveHour: { utilization: 30 } } });
    const path = ctx.home.rollout(T, []);
    ctx.home.append(path, [R.tokens({ input: 1, output: 1, at: ctx.now(), rateLimits: { primary: null, secondary: null, reached: 'workspace_owner_credits_depleted' } })]);
    ctx.poll();
    expect(ctx.accounts.list(new Map())[0].usage).toEqual({ source: 'codex', fetchedAt: ctx.now(), noQuota: true });
  });

  it('conta sem sessão aberta: o uso do último rollout (com a idade dele)', () => {
    const ctx = setup();
    const at = ctx.now() - 2 * 3600_000;
    ctx.home.rollout(T, [R.meta(T, { at }), R.tokens({ input: 1, output: 1, at, rateLimits: { plan: 'plus' } })], { mtime: at });
    ctx.source.boot();
    expect(ctx.agents()).toEqual([]);
    expect(ctx.accounts.list(new Map())[0]).toMatchObject({ plan: 'Plus', usageStatus: 'stale', usage: { fetchedAt: at } });
  });

  it('conta sem sessão aberta: pula o rollout mais recente sem números e acha o uso numa pasta de data antiga', () => {
    const ctx = setup();
    const at = ctx.now() - 5 * 3600_000;
    // Sessão retomada: o arquivo fica na pasta da criação (antiga), mas foi mexido há pouco.
    ctx.home.rollout(T, [R.meta(T, { at }), R.tokens({ input: 1, output: 1, at, rateLimits: { plan: 'team' } })], { date: '2026/01/02', mtime: at });
    // Arquivada depois, sem nenhum token_count: é a mais recente, mas não diz nada do uso.
    const T3 = threadId(3);
    ctx.home.rollout(T3, [R.meta(T3, { at: at + 60_000 })], { archived: true, mtime: at + 60_000 });
    ctx.source.boot();
    expect(ctx.accounts.list(new Map())[0]).toMatchObject({ plan: 'Team', usageStatus: 'stale', usage: { source: 'codex', fetchedAt: at } });
  });
});

describe('fonte do Codex: eventos de hook', () => {
  const ev = (name: string, extra: Record<string, unknown> = {}) => ({
    hook_event_name: name,
    session_id: T,
    cwd: '/projetos/api',
    transcript_path: null,
    model: 'gpt-teste-codex',
    permission_mode: 'default',
    turn_id: 'turn1',
    ...extra,
  });

  it('SessionStart: o agente aparece já, na sala do cwd do evento, antes do lock e do rollout', () => {
    const ctx = setup();
    ctx.source.boot();
    expect(ctx.hook(ev('SessionStart', { source: 'startup' }))).toBe(true);
    expect(ctx.agent()).toMatchObject({ roomId: '/projetos/api', provider: 'codex', status: 'idle' });
  });

  it('prompt, ferramenta (sem duplicar com o item concluído), aprovação e fim do turno', () => {
    const ctx = setup();
    ctx.source.boot();
    expect(ctx.hook(ev('UserPromptSubmit', { prompt: 'rode os testes' }))).toBe(true);
    expect(ctx.agent()?.status).toBe('working');
    expect(ctx.hook(ev('PreToolUse', { tool_name: 'Bash', tool_use_id: 'call_7', tool_input: { command: 'npm test' } }))).toBe(true);
    expect(ctx.agent()?.activity).toMatchObject({ id: `${KEY}#call_7`, text: 'Rodando testes', tool: 'Bash' });
    expect(ctx.hook(ev('PermissionRequest', { tool_name: 'Bash', tool_input: { command: 'npm test', description: 'x' } }))).toBe(true);
    expect(ctx.agent()).toMatchObject({ status: 'waiting', waitingFor: 'aprovar um comando' });
    // O rollout aparece com a linha antiga do turno: não desfaz a espera.
    ctx.advance(10);
    const path = ctx.home.rollout(T, [R.meta(T, { at: ctx.now() - 5_000, cwd: '/projetos/api' }), R.taskStarted('turn1', ctx.now() - 4_000)]);
    ctx.home.lock(T, ctx.now() - 5_000);
    ctx.advance(3_100);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('waiting');
    // Aprovou no terminal: o comando concluiu (mesmo call_id: não duplica a atividade).
    ctx.home.append(path, [R.command(T, 'turn1', 'call_7', 'npm test', { at: ctx.now(), output: 'ok' })]);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('working');
    const recent = ctx.office.detail(KEY)!.history.filter((a) => a.id === `${KEY}#call_7`);
    expect(recent).toHaveLength(1);
    expect(ctx.hook(ev('PostToolUse', { tool_name: 'Bash', tool_use_id: 'call_7', tool_input: {}, tool_response: {} }))).toBe(true);
    expect(ctx.hook(ev('Stop', { stop_hook_active: false, last_assistant_message: 'ok' }))).toBe(true);
    expect(ctx.agent()?.status).toBe('idle');
  });

  it('apply_patch e MCP: as mesmas atividades do Claude Code', () => {
    const ctx = setup();
    ctx.source.boot();
    ctx.hook(ev('PreToolUse', { tool_name: 'apply_patch', tool_use_id: 'c1', tool_input: { command: '*** Begin Patch\n*** Update File: src/app.ts\n@@\n-a\n+b\n*** End Patch' } }));
    expect(ctx.agent()?.activity).toMatchObject({ text: 'Editando app.ts', tool: 'Edit' });
    ctx.hook(ev('PreToolUse', { tool_name: 'mcp__github__merge_pull_request', tool_use_id: 'c2', tool_input: { pullNumber: 3 } }));
    expect(ctx.agent()?.activity).toMatchObject({ text: 'GitHub: merge pull request', tool: 'mcp__github__merge_pull_request' });
  });

  it('agent_id vs session_id: o evento de subagente vai para o filho, que entra como sub do pai', () => {
    const ctx = setup();
    ctx.source.boot();
    ctx.hook(ev('SessionStart'));
    expect(ctx.hook(ev('SubagentStart', { agent_id: C, agent_type: 'worker' }))).toBe(true);
    expect(ctx.agent(`.codex:${C}`)).toMatchObject({ kind: 'sub', parentId: KEY, role: 'Worker', status: 'working' });
    expect(ctx.hook(ev('PreToolUse', { agent_id: C, agent_type: 'worker', tool_name: 'Bash', tool_use_id: 'c9', tool_input: { command: 'ls' } }))).toBe(true);
    expect(ctx.agent(`.codex:${C}`)?.activity?.id).toBe(`.codex:${C}#c9`);
    expect(ctx.agent()?.activity?.id).not.toBe(`${KEY}#c9`);
    expect(ctx.hook(ev('PermissionRequest', { agent_id: C, tool_name: 'Bash', tool_input: { command: 'rm x' } }))).toBe(true);
    expect(ctx.agent(`.codex:${C}`)?.status).toBe('waiting');
    expect(ctx.agent()?.status).not.toBe('waiting');
    expect(ctx.hook(ev('SubagentStop', { agent_id: C, agent_type: 'worker', stop_hook_active: false, agent_transcript_path: null }))).toBe(true);
    expect(ctx.agent(`.codex:${C}`)?.status).toBe('done');
  });

  it('evento desconhecido, sessão inválida ou sem conta que case: false', () => {
    const ctx = setup({ names: ['.codex', '.codex-trabalho'] });
    ctx.source.boot();
    expect(ctx.hook(ev('Desconhecido'))).toBe(false);
    expect(ctx.hook(ev('SessionStart', { session_id: 'nao-e-uuid' }))).toBe(false);
    // Duas contas e nada que diga qual: não casa.
    expect(ctx.hook(ev('SessionStart'))).toBe(false);
    // Pelo id da conta, pela pasta ou pelo transcript_path.
    expect(ctx.hook(ev('SessionStart'), '.codex-trabalho')).toBe(true);
    expect(ctx.agent(`.codex-trabalho:${T}`)?.account).toBe('.codex-trabalho');
    expect(ctx.hook(ev('SessionStart', { session_id: C }), ctx.homes[0].dir)).toBe(true);
    expect(ctx.agent(`.codex:${C}`)).toBeDefined();
    const T3 = threadId(3);
    const tp = join(ctx.homes[1].dir, 'sessions', '2026', '10', '09', `rollout-2026-10-09T09-00-00-${T3}.jsonl`);
    expect(ctx.hook(ev('SessionStart', { session_id: T3, transcript_path: tp }))).toBe(true);
    expect(ctx.agent(`.codex-trabalho:${T3}`)).toBeDefined();
    // SessionEnd de sessão que ninguém conhece: false.
    expect(ctx.hook(ev('SessionEnd', { session_id: threadId(4), reason: 'other' }), '.codex')).toBe(false);
  });

  it('subagente cujo primeiro evento é um pedido de aprovação entra já esperando', () => {
    const ctx = setup();
    ctx.source.boot();
    ctx.hook(ev('SessionStart'));
    expect(ctx.hook(ev('PermissionRequest', { agent_id: C, agent_type: 'worker', tool_name: 'Bash', tool_input: { command: 'rm -rf build' } }))).toBe(true);
    expect(ctx.agent(`.codex:${C}`)).toMatchObject({ kind: 'sub', parentId: KEY, status: 'waiting', waitingFor: 'aprovar um comando' });
  });

  it('Docker: o hook roda no host e casa a conta pela pasta do HOST (configDir) ou pelo transcript_path de lá', () => {
    const ctx = setup({
      names: ['.codex', '.codex-b'],
      env: (dirs) => ({
        HABBLAUD_ACCOUNTS: JSON.stringify([
          { id: '.codex', provider: 'codex', configDir: '/Users/host/.codex', mountDir: dirs[0], short: 'CX', name: 'Codex CX', color: '#111111' },
          { id: '.codex-b', provider: 'codex', configDir: '/Users/host/.codex-b', mountDir: dirs[1], short: 'CB', name: 'Codex CB', color: '#222222' },
        ]),
      }),
    });
    ctx.source.boot();
    expect(ctx.accounts.list(new Map()).map((a) => [a.id, a.configDir, a.short])).toEqual([
      ['.codex', '/Users/host/.codex', 'CX'],
      ['.codex-b', '/Users/host/.codex-b', 'CB'],
    ]);
    expect(ctx.source.sources().map((s) => s.path)).toEqual(['/Users/host/.codex', '/Users/host/.codex-b']);
    expect(ctx.hook(ev('SessionStart'), '/Users/host/.codex-b')).toBe(true);
    expect(ctx.agent(`.codex-b:${T}`)).toBeDefined();
    const tp = `/Users/host/.codex/sessions/2026/10/09/rollout-2026-10-09T09-00-00-${C}.jsonl`;
    expect(ctx.hook(ev('SessionStart', { session_id: C, transcript_path: tp }))).toBe(true);
    expect(ctx.agent(`.codex:${C}`)).toBeDefined();
  });

  it('a presença do hook dura 60 s sem lock; SessionEnd fecha', () => {
    const ctx = setup();
    ctx.source.boot();
    ctx.hook(ev('SessionStart'));
    ctx.advance(30_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('idle');
    ctx.advance(31_000);
    ctx.poll();
    ctx.advance(5_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('offline');
    // De novo, agora com lock: SessionEnd fecha quando o lock some (ou depois de 5 s).
    ctx.advance(30_000);
    ctx.poll();
    ctx.hook(ev('SessionStart'));
    ctx.home.lock(T, ctx.now() - 10_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('idle');
    expect(ctx.hook(ev('SessionEnd', { reason: 'other' }))).toBe(true);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('idle');
    ctx.advance(6_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('offline');
  });

  it('Docker sem a pasta de locks montada: o hook dá presença; sem eventos por 60 s, sai', () => {
    const ctx = setup({ noLocks: true });
    ctx.source.boot();
    ctx.hook(ev('UserPromptSubmit', { prompt: 'x' }));
    expect(ctx.agent()?.status).toBe('working');
    ctx.advance(61_000);
    ctx.poll();
    ctx.advance(5_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('offline');
  });
});

describe('fonte do Codex: contas', () => {
  it('duas contas: nomes "Codex X", letras e cores sem colidir; ids devolvidos pelo AccountsService', () => {
    const ctx = setup({ names: ['.codex', '.codex-trabalho'] });
    const list = ctx.accounts.list(new Map());
    expect(list.map((a) => [a.id, a.provider, a.short, a.name])).toEqual([
      ['.codex', 'codex', 'X', 'Codex X'],
      ['.codex-trabalho', 'codex', 'T', 'Codex T'],
    ]);
    expect(new Set(list.map((a) => a.color)).size).toBe(2);
    expect(ctx.source.accountEntries().map((e) => e.id)).toEqual(['.codex', '.codex-trabalho']);
  });

  it('rollout compactado (.zst) sozinho: ignorado (com aviso no log), a sessão fica fora por falta de projeto', () => {
    const ctx = setup();
    const dir = join(ctx.home.dir, 'sessions', '2026', '10', '01');
    mkdirSync(dir, { recursive: true });
    writeFileSync(join(dir, `rollout-2026-10-01T09-00-00-${T}.jsonl.zst`), Buffer.from([0x28, 0xb5, 0x2f, 0xfd, 0, 1, 2]));
    ctx.home.lock(T, ctx.now() - 60_000);
    ctx.source.boot();
    // Sem o rollout legível não há projeto: fica fora (um hook com o cwd o traria).
    expect(ctx.agent()).toBeUndefined();
    expect(ctx.source.transcriptPathOf(KEY)).toBeUndefined();
  });
});

describe('scanPrefix do Codex', () => {
  it('ignora linha acima do teto e lê as vizinhas', async () => {
    const dir = join(tmpdir(), `habblaud-codex-prefix-${process.pid}`);
    mkdirSync(dir, { recursive: true });
    const warn = vi.spyOn(log, 'warnOnce').mockImplementation(() => {});
    try {
      const file = join(dir, 'rollout.jsonl');
      const body = Buffer.concat([
        Buffer.from(`${R.turnContext({ model: 'antes' })}\n`),
        Buffer.from('{"timestamp":"2026-10-10T00:00:00.000Z","type":"turn_context","payload":{"model":"'),
        Buffer.alloc(MAX_LINE_BYTES, 0x6e),
        Buffer.from('"}}\n'),
        Buffer.from(`${R.taskStarted('t1')}\n`),
      ]);
      writeFileSync(file, body);
      const { state } = await scanPrefix(file, body.length, 'codex:teste', 0);
      // Booleano de propósito: o valor errado seria a linha gigante, e o diff não pode imprimi-la.
      expect(state.model === 'antes').toBe(true);
      expect(state.turnOpen).toBe(true);
      expect(warn).toHaveBeenCalledWith(`oversize-line:${file}`, expect.stringContaining('8 MiB'));
    } finally {
      warn.mockRestore();
      rmSync(dir, { recursive: true, force: true });
    }
  });
});

describe('fonte do Codex: thread revertido com dois rollouts (G7)', () => {
  /**
   * Dois rollouts de T: o original, com a última linha há 10 min e o mtime de ontem (no Windows o mtime fica parado), e
   * o revertido, com a última linha há 2 h e o mtime de agora. `lastAt` dá o horário da última linha do revertido.
   */
  function twoRollouts(ctx: ReturnType<typeof setup>, o: { revertedLastAt?: number } = {}) {
    const now = ctx.now();
    const born = now - 5 * 3600_000;
    const original = ctx.home.rollout(T, [R.meta(T, { at: born }), R.taskStarted('t1', now - 11 * 60_000), R.user(T, 't1', 'u1', 'Versão original', now - 10 * 60_000)], { mtime: now - 86_400_000 });
    const last = o.revertedLastAt ?? now - 2 * 3600_000;
    const reverted = join(ctx.home.dir, 'sessions', '2026', '10', '09', `rollout-2026-10-09T10-00-00-${T}_${threadId(99)}.jsonl`);
    writeLines(reverted, [R.meta(T, { at: born }), R.taskStarted('t1', last - 2_000), R.user(T, 't1', 'u1', 'Versão revertida', last - 1_000), R.taskComplete('t1', last)]);
    ctx.home.touch(reverted, now);
    return { original, reverted };
  }

  it('RolloutIndex: vale o de última linha mais nova, não o de mtime mais novo (na busca e na lista dos recentes)', () => {
    const ctx = setup();
    const { original } = twoRollouts(ctx);
    expect(new RolloutIndex(ctx.home.dir, ctx.now).find(T)).toBe(original);
    // Sem pasta de locks: a lista dos recentes (pelo mtime, só o revertido) também guarda o caminho do thread.
    const index = new RolloutIndex(ctx.home.dir, ctx.now);
    expect(index.recentlyModified(30 * 60_000).map((r) => r.threadId)).toEqual([T]);
    expect(index.find(T)).toBe(original);
  });

  it('última linha com o mesmo horário: o mtime desempata', () => {
    const ctx = setup();
    const { reverted } = twoRollouts(ctx, { revertedLastAt: ctx.now() - 10 * 60_000 });
    expect(new RolloutIndex(ctx.home.dir, ctx.now).find(T)).toBe(reverted);
  });

  it('a fonte abre o rollout de última linha mais nova: título e turno aberto dele', () => {
    const ctx = setup();
    const { original } = twoRollouts(ctx);
    ctx.home.lock(T, ctx.now() - 60_000);
    ctx.source.boot();
    expect(ctx.source.transcriptPathOf(KEY)).toBe(original);
    expect(ctx.agent()).toMatchObject({ title: 'Versão original', status: 'working' });
  });
});

it('o filho entra com a tarefa do spawn_agent do pai e conta uma vez só', () => {
  const ctx = setup();
  const at = ctx.now() - 10_000;
  const ev = (payload: Record<string, unknown>, type = 'event_msg') => JSON.stringify({ timestamp: new Date(at + 1).toISOString(), type, payload });
  const started = ev({ type: 'item_completed', thread_id: T, turn_id: 'root', item: { type: 'SubAgentActivity', id: 'c1', kind: 'started', agent_thread_id: C, agent_path: '/root/revisar' } });
  ctx.home.rollout(T, [
    R.meta(T, { at }),
    R.taskStarted('root', at),
    ev({ type: 'function_call', name: 'spawn_agent', call_id: 'c1', arguments: JSON.stringify({ message: 'Revisar os testes da loja' }) }, 'response_item'),
    started,
    started,
  ]);
  ctx.home.lock(T, at);
  ctx.home.rollout(C, [R.meta(C, { at, sessionId: T, source: SOURCES.sub(T) }), R.taskStarted('child', at), R.user(C, 'child', 'u1', 'texto do próprio filho', at + 2)]);
  ctx.home.lock(C, ctx.now());
  ctx.source.boot();
  ctx.advance(LOCK_SETTLE_MS);
  ctx.poll();
  expect(ctx.agent(`.codex:${C}`)).toMatchObject({ title: 'Revisar os testes da loja' });
  expect(ctx.agent()?.stats.subagents).toBe(1);
});

it.each([false, true])('liga o neto depois de ler o pai, independentemente da ordem (pai concluiu=%s)', (done) => {
  const ctx = setup();
  const G = threadId(0);
  const at = ctx.now() - 10_000;
  ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('root', at)]);
  ctx.home.lock(T, at);
  ctx.source.boot();
  const parent = [R.meta(C, { at, sessionId: T, source: SOURCES.sub(T) }), R.taskStarted('child', at)];
  if (done) parent.push(R.taskComplete('child', at + 1));
  ctx.home.rollout(C, parent);
  ctx.home.rollout(G, [R.meta(G, { at, sessionId: T, source: grandchildSource(C) }), R.taskStarted('grandchild', at)]);
  ctx.home.lock(G, ctx.now());
  ctx.home.lock(C, ctx.now());
  ctx.advance(LOCK_SETTLE_MS);
  ctx.poll();
  expect(ctx.agent(`.codex:${G}`)).toMatchObject({ status: 'working', parentId: `.codex:${done ? T : C}` });
});

it('attaches a grandchild to the root when its tracked parent never entered the office', () => {
  const ctx = setup();
  const G = threadId(5);
  const at = ctx.now() - 10_000;
  ctx.home.rollout(C, [R.meta(C, { at, sessionId: T, source: SOURCES.sub(T) }), R.taskStarted('child', at)]);
  ctx.home.rollout(G, [R.meta(G, { at, sessionId: T, source: grandchildSource(C) }), R.taskStarted('grandchild', at)]);
  ctx.home.lock(C, at);
  ctx.home.lock(G, at);
  ctx.source.boot();
  ctx.home.unlock(C);
  ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('root', at)]);
  ctx.home.lock(T, at);
  ctx.advance(LOCK_SETTLE_MS + 3_000);
  ctx.poll();
  expect(ctx.agent(`.codex:${G}`)).toMatchObject({ parentId: KEY, status: 'working' });
});

describe('fonte do Codex: subagente que volta em followup_task (G1)', () => {
  const SUB = `.codex:${C}`;

  /** Principal e subagente trabalhando (travas seguras); devolve o rollout do subagente. */
  function bootWithSub(ctx: ReturnType<typeof setup>): string {
    const at = ctx.now() - 10_000;
    ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('p1', at), R.user(T, 'p1', 'u', 'Delegue a revisão', at)]);
    const sub = ctx.home.rollout(C, [R.meta(C, { at, sessionId: T, source: SOURCES.sub(T, 'worker') }), R.taskStarted('s1', at), R.user(C, 's1', 'su', 'Revise o módulo', at)]);
    ctx.home.lock(T, at);
    ctx.home.lock(C, at);
    ctx.source.boot();
    expect(ctx.agent(SUB)?.status).toBe('working');
    return sub;
  }

  it('trava some com o turno aberto: segue presente aos 60 s (e volta sem entregar), sai SUB_FOLLOWUP_GRACE_MS depois de sumir de novo', () => {
    const ctx = setup();
    bootWithSub(ctx);
    ctx.home.unlock(C);
    ctx.poll();
    ctx.advance(60_000);
    ctx.poll();
    expect(ctx.agent(SUB)?.status).toBe('working');
    // Voltou com o mesmo id dentro da graça: o mesmo subagente, sem "entregou".
    ctx.home.lock(C, ctx.now() - 10_000);
    ctx.poll();
    expect(ctx.agent(SUB)?.status).toBe('working');
    expect(ctx.notices.some((n) => n.text.includes('entregou'))).toBe(false);
    ctx.home.unlock(C);
    ctx.poll();
    ctx.advance(SUB_FOLLOWUP_GRACE_MS - 1);
    ctx.poll();
    expect(ctx.agent(SUB)?.status).toBe('working');
    expect(ctx.source.terminalParser(SUB)).toBeDefined();
    ctx.advance(1);
    ctx.poll();
    expect(ctx.agent(SUB)?.status).toBe('done');
    expect(ctx.source.terminalParser(SUB)).toBeUndefined();
    expect(SUB_FOLLOWUP_GRACE_MS).toBe(120_000);
  });

  it('concluído: sai como antes, 1,5 s depois de a trava sumir', () => {
    const ctx = setup();
    const sub = bootWithSub(ctx);
    ctx.advance(1_000);
    ctx.home.append(sub, [R.agent(C, 's1', 'sa', 'Revisado.', ctx.now()), R.taskComplete('s1', ctx.now() + 1)]);
    ctx.poll();
    expect(ctx.agent(SUB)?.status).toBe('done');
    ctx.home.unlock(C);
    ctx.poll();
    ctx.advance(1_500);
    ctx.poll();
    expect(ctx.source.terminalParser(SUB)).toBeUndefined();
  });
});

describe('fonte do Codex: corte de inatividade (C3)', () => {
  it('só existência: 31 min sem escrita → idle → linha nova do turno ainda aberto → working (com pergunta aberta, waiting)', () => {
    const ctx = setup({ locks: 'exists' });
    const at = ctx.now() - 60_000;
    const path = ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('t', at), R.user(T, 't', 'u', 'rode a migração longa', at)]);
    ctx.home.lock(T, at);
    ctx.source.boot();
    expect(ctx.agent()?.status).toBe('working');
    ctx.advance(31 * 60_000);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('idle');
    // O comando longo volta a escrever: o turno nunca fechou.
    ctx.advance(1_000);
    ctx.home.append(path, [R.command(T, 't', 'call_1', 'npm run migrate', { at: ctx.now(), output: 'ok' })]);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('working');
    // De novo calado, agora com uma pergunta aberta antes do corte: a linha nova volta a esperar a resposta.
    ctx.advance(1_000);
    ctx.home.append(path, [Q.ask('call_q', 'Posso seguir?', ctx.now())]);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('waiting');
    ctx.hook({ hook_event_name: 'Stop', session_id: T, cwd: '/projetos/loja', turn_id: 't' });
    expect(ctx.agent()?.status).toBe('idle');
    ctx.advance(1_000);
    ctx.home.append(path, [R.command(T, 't', 'call_2', 'npm run migrate -- --resume', { at: ctx.now(), output: 'ok' })]);
    ctx.poll();
    expect(ctx.agent()).toMatchObject({ status: 'waiting', waitingFor: 'responder uma pergunta' });
  });

  it('Stop do hook e depois a resposta final e o task_complete, lidos no mesmo ciclo: termina idle, com um "concluiu" só', () => {
    const ctx = setup();
    const at = ctx.now() - 10_000;
    const path = ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('t', at), R.user(T, 't', 'u', 'oi', at)]);
    ctx.home.lock(T, at);
    ctx.source.boot();
    expect(ctx.agent()?.status).toBe('working');
    ctx.advance(1_000);
    ctx.hook({ hook_event_name: 'Stop', session_id: T, cwd: '/projetos/loja', turn_id: 't' });
    ctx.advance(10);
    ctx.home.append(path, [R.agent(T, 't', 'a', 'Pronto.', ctx.now()), R.taskComplete('t', ctx.now() + 1)]);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('idle');
    expect(ctx.notices.filter((n) => n.text.includes('concluiu'))).toHaveLength(1);
  });

  it('só existência: subagente 31 min sem escrita → idle (entrega); voltou a escrever no mesmo turno → working', () => {
    const ctx = setup({ locks: 'exists' });
    const at = ctx.now() - 60_000;
    const SUB = `.codex:${C}`;
    const parent = ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('p1', at), R.user(T, 'p1', 'u', 'Delegue a suíte', at)]);
    const sub = ctx.home.rollout(C, [R.meta(C, { at, sessionId: T, source: SOURCES.sub(T, 'worker') }), R.taskStarted('s1', at), R.user(C, 's1', 'su', 'Rode a suíte longa', at)]);
    ctx.home.lock(T, at);
    ctx.home.lock(C, at);
    ctx.source.boot();
    expect(ctx.agent(SUB)?.status).toBe('working');
    // O principal segue escrevendo; o subagente fica calado.
    ctx.advance(31 * 60_000);
    ctx.home.append(parent, [R.command(T, 'p1', 'call_p', 'git status', { at: ctx.now(), output: 'ok' })]);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('working');
    expect(ctx.agent(SUB)?.status).toBe('done');
    ctx.advance(1_000);
    ctx.home.append(sub, [R.command(C, 's1', 'call_s', 'npm test', { at: ctx.now(), output: 'ok' })]);
    ctx.poll();
    expect(ctx.agent(SUB)?.status).toBe('working');
  });

  it('sem thread-writer-locks/: subagente presente pelo mtime e sem escrita há 31 min sai, como o principal (o reconcile final usa o motivo da presença)', () => {
    const ctx = setup({ noLocks: true });
    const at = ctx.now() - 60_000;
    const SUB = `.codex:${C}`;
    const parent = ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('p1', at), R.user(T, 'p1', 'u', 'Delegue a dúvida', at)]);
    const sub = ctx.home.rollout(C, [R.meta(C, { at, sessionId: T, source: SOURCES.sub(T, 'worker') }), R.taskStarted('s1', at), Q.ask('call_q', 'Qual banco?', at + 1_000)]);
    ctx.source.boot();
    expect(ctx.agent(SUB)).toMatchObject({ status: 'waiting', waitingFor: 'responder uma pergunta' });
    // Os dois arquivos tocados agora (mtime novo, sem conteúdo novo no subagente); o principal escreve.
    ctx.advance(31 * 60_000);
    ctx.home.append(parent, [R.command(T, 'p1', 'call_p', 'git status', { at: ctx.now(), output: 'ok' })]);
    ctx.home.touch(parent, ctx.now());
    ctx.home.touch(sub, ctx.now());
    ctx.poll();
    expect(ctx.agent()?.status).toBe('working');
    expect(ctx.agent(SUB)?.status).toBe('done');
  });

  it('só existência: subagente com lock de 13 h e sem escrita há 13 h sai, como o principal (o reconcile final usa o motivo da presença)', () => {
    const ctx = setup({ locks: 'exists' });
    const at = ctx.now() - 60_000;
    const SUB = `.codex:${C}`;
    const parent = ctx.home.rollout(T, [R.meta(T, { at }), R.taskStarted('p1', at), R.user(T, 'p1', 'u', 'Delegue a dúvida', at)]);
    ctx.home.rollout(C, [R.meta(C, { at, sessionId: T, source: SOURCES.sub(T, 'worker') }), R.taskStarted('s1', at), Q.ask('call_q', 'Qual banco?', at + 1_000)]);
    ctx.home.lock(T, at);
    ctx.home.lock(C, at);
    ctx.source.boot();
    expect(ctx.agent(SUB)?.status).toBe('waiting');
    ctx.advance(13 * 3600_000);
    ctx.home.append(parent, [R.command(T, 'p1', 'call_p', 'git status', { at: ctx.now(), output: 'ok' })]);
    ctx.poll();
    expect(ctx.agent()?.status).toBe('working');
    expect(ctx.agent(SUB)?.status).toBe('done');
  });
});
