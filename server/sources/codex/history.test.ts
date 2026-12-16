// Histórico do terminal do Codex: listagem dos rollouts recentes e a sessão resolvida com segurança.
import { appendFileSync, mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import { setQuiet } from '../../log';
import { codexHome, R, SOURCES, threadId } from '../../test/codex-fixtures';
import { symlinkOrSkip, tempDir, writeLines } from '../../test/fixtures';
import { CodexHistory, ThreadNameIndex } from './history';

setQuiet(true);

let cleanups: Array<() => void> = [];
afterEach(() => {
  for (const c of cleanups) c();
  cleanups = [];
});

const [A, B, SUB, OLD, ARCH] = [1, 2, 3, 4, 5].map(threadId);

function setup() {
  const home = codexHome();
  cleanups.push(home.cleanup);
  const now = Date.now();
  const open = new Set<string>();
  const history = new CodexHistory({
    accounts: () => [{ id: '.codex', dir: home.dir }],
    openAgentOf: (acc, sid) => (open.has(sid) ? `${acc}:${sid}` : undefined),
    now: () => now,
  });
  return { home, history, now, open };
}

describe('histórico do Codex', () => {
  it('lista os rollouts dos últimos 7 dias (sessions/ e archived_sessions/), sem subagentes e internos', async () => {
    const { home, history, now, open } = setup();
    home.rollout(A, [R.meta(A, { at: now - 3_600_000, cwd: '/projetos/loja' }), R.user(A, 't', 'u', 'Arrume o checkout', now - 3_590_000), R.agent(A, 't', 'a', 'ok', now - 3_000_000)]);
    home.rollout(B, [R.meta(B, { at: now - 7_200_000, cwd: '/projetos/api', history: null }), R.legacyUser('pergunta antiga', now - 7_100_000)], { date: '2026/10/08' });
    home.rollout(SUB, [R.meta(SUB, { at: now - 1_000, sessionId: A, source: SOURCES.sub(A) }), R.user(SUB, 't', 'u', 'sub', now - 900)]);
    home.rollout(OLD, [R.meta(OLD, { at: now - 10 * 86_400_000 })], { mtime: now - 10 * 86_400_000 });
    home.rollout(ARCH, [R.meta(ARCH, { at: now - 60_000, cwd: '/projetos/loja', source: 'vscode' }), R.user(ARCH, 't', 'u', 'arquivada', now - 50_000)], { archived: true });
    open.add(A);
    const list = await history.list();
    expect(list.map((s) => s.sessionId)).toEqual([ARCH, A, B]);
    expect(list[1]).toMatchObject({
      account: '.codex',
      provider: 'codex',
      sessionId: A,
      project: '/projetos/loja',
      projectDir: '-projetos-loja',
      title: 'Arrume o checkout',
      open: true,
      agentId: `.codex:${A}`,
      firstAt: now - 3_600_000,
      lastAt: now - 3_000_000,
    });
    expect(list[2]).toMatchObject({ title: 'pergunta antiga', open: false });
    expect(list[2].agentId).toBeUndefined();
  });

  it('resolve: só dentro da pasta da conta, com o parser do Codex; id inválido 400; .zst e desconhecida 404', ({ skip }) => {
    const { home, history } = setup();
    const path = home.rollout(A, [R.meta(A), R.user(A, 't', 'u', 'oi')]);
    const r = history.resolve('.codex', A);
    expect('path' in r && r.path).toContain(`rollout-2026-10-09T09-00-00-${A}.jsonl`);
    if ('path' in r) expect(r.createParser().push(R.user(A, 't', 'u2', 'olá'))[0]).toMatchObject({ kind: 'user', text: 'olá' });
    expect(path).toBeTruthy();
    expect(history.resolve('.codex', '../../etc/passwd')).toEqual({ status: 400, error: 'id de sessão inválido' });
    expect(history.resolve('.outra', A)).toEqual({ status: 404, error: 'conta desconhecida' });
    expect(history.resolve('.codex', B)).toMatchObject({ status: 404 });
    const dir = join(home.dir, 'sessions', '2026', '10', '01');
    mkdirSync(dir, { recursive: true });
    writeFileSync(join(dir, `rollout-2026-10-01T09-00-00-${B}.jsonl.zst`), 'zst');
    expect(history.resolve('.codex', B)).toMatchObject({ status: 404, error: expect.stringContaining('.zst') });
    // Link para fora da pasta da conta: não serve.
    const outside = tempDir();
    cleanups.push(outside.cleanup);
    writeFileSync(join(outside.dir, 'x.jsonl'), R.meta(SUB));
    symlinkOrSkip(skip, join(outside.dir, 'x.jsonl'), join(dir, `rollout-2026-10-01T09-00-00-${SUB}.jsonl`));
    expect(history.resolve('.codex', SUB)).toMatchObject({ status: 404 });
  });

  it.each([false, true])('resolve rollouts duplicados pela última linha, com mtime no empate=%s', (tie) => {
    const { home, history, now } = setup();
    const at = now - 60_000;
    const original = home.rollout(A, [R.meta(A, { at }), R.user(A, 't', 'u', 'original', at)], { mtime: now - 10_000 });
    const reverted = join(dirname(original), `rollout-2026-10-09T10-00-00-${A}_${B}.jsonl`);
    writeLines(reverted, [R.meta(A, { at }), R.user(A, 't', 'u', 'revertido', tie ? at : at - 1_000)]);
    home.touch(reverted, now);
    expect(history.resolve('.codex', A)).toMatchObject({ path: tie ? reverted : original });
    const archived = home.rollout(ARCH, [R.meta(ARCH, { at }), R.user(ARCH, 't', 'u', 'arquivado', at)], { archived: true });
    const resolve = history.prepareResolve('.codex', [A, ARCH]);
    expect(resolve(A)).toMatchObject({ path: tie ? reverted : original });
    expect(resolve(ARCH)).toMatchObject({ path: archived });
  });

  it('cache: o rollout só é relido quando muda', async () => {
    const { home, history, now } = setup();
    const path = home.rollout(A, [R.meta(A, { at: now - 1_000 }), R.user(A, 't', 'u', 'primeiro', now - 900)]);
    expect((await history.list())[0].title).toBe('primeiro');
    home.append(path, [R.agent(A, 't', 'a', 'resposta', now - 100)]);
    expect((await history.list())[0].lastAt).toBe(now - 100);
  });

  it('filtra subagentes antes do limite e usa o último nome do índice', async () => {
    const { home, history, now } = setup();
    home.rollout(A, [R.meta(A, { at: now - 5_000 }), R.user(A, 't', 'u', 'primeiro', now - 4_000)]);
    home.rollout(SUB, [R.meta(SUB, { at: now - 1_000, source: SOURCES.sub(A) })]);
    writeFileSync(join(home.dir, 'session_index.jsonl'), [JSON.stringify({ id: A, thread_name: 'anterior' }), JSON.stringify({ id: A, thread_name: 'novo' })].join('\n'));
    expect(await history.list({ limit: 1, maxAgeMs: 86_400_000 })).toMatchObject([{ sessionId: A, title: 'novo' }]);
  });
});

it('título ao vivo pelo índice: relido quando muda, no máximo a cada 2 s', () => {
  const tmp = tempDir();
  cleanups.push(tmp.cleanup);
  let now = 0;
  const names = new ThreadNameIndex(() => now);
  const file = join(tmp.dir, 'session_index.jsonl');
  writeFileSync(file, `${JSON.stringify({ id: A, thread_name: 'Primeiro' })}\n`);
  expect(names.nameOf(tmp.dir, A)).toBe('Primeiro');
  appendFileSync(file, `${JSON.stringify({ id: A, thread_name: 'Renomeado' })}\n`);
  expect(names.nameOf(tmp.dir, A)).toBe('Primeiro');
  now = 2_000;
  expect(names.nameOf(tmp.dir, A)).toBe('Renomeado');
});
