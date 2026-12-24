import { cpSync, mkdirSync, mkdtempSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { expect, it } from 'vitest';
import { createCommandCodeTerminalParser } from './commandcode/terminal';
import { createOmpTerminalParser } from './omp/terminal';
import { readSessionSummary } from './session-summary';

it('resume o JSONL do Command Code e acompanha um título novo sem reescrita do transcript', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'commandcode-summary-'));
  const path = join(dir, 'main-tools.jsonl');
  const meta = join(dir, 'main-tools.meta.json');
  const session = { path, provider: 'commandcode' as const, createParser: createCommandCodeTerminalParser };
  try {
    cpSync(new URL('./commandcode/fixtures/main-tools.jsonl', import.meta.url), path);
    cpSync(new URL('./commandcode/fixtures/main-tools.meta.json', import.meta.url), meta);
    expect(await readSessionSummary(session)).toMatchObject({
      title: 'Create And Read File', project: '/tmp/cc-spike', model: 'stealth/glyph-cluster:free', lastAt: expect.any(Number),
    });
    writeFileSync(meta, JSON.stringify({ title: 'Novo título' }));
    expect((await readSessionSummary(session)).title).toBe('Novo título');
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

// O cabeçalho de sub-ArchScout aponta `parentSession` para este nome de arquivo (caminho do Windows).
const PARENT = '2026-10-14T12-11-18-930Z_01a13a52-fa11-7000-b7af-bfa3171c863d';

it('lista os subagentes do omp pela pasta da sessão, inclusive os que já terminaram', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'omp-summary-'));
  const path = join(dir, `${PARENT}.jsonl`);
  const session = { path, provider: 'omp' as const, createParser: createOmpTerminalParser };
  try {
    cpSync(new URL('./omp/fixtures/main-task.jsonl', import.meta.url), path);
    expect((await readSessionSummary(session)).subagents).toBeUndefined();
    mkdirSync(join(dir, PARENT));
    cpSync(new URL('./omp/fixtures/sub-ArchScout.jsonl', import.meta.url), join(dir, PARENT, 'ArchScout.jsonl'));
    writeFileSync(join(dir, PARENT, 'ArchScout.md'), 'não é transcript');
    const summary = await readSessionSummary(session);
    expect(summary.sessionId).toBe('01a13a52-fa11-7000-b7af-bfa3171c863d');
    expect(summary).not.toHaveProperty('parentSession');
    expect(summary.subagents).toEqual([
      expect.objectContaining({ name: 'ArchScout', sessionId: '01a13a68-0e44-7000-9a97-c72b41e19712', context: { tokens: expect.any(Number) } }),
    ]);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

it('ignora subagente de outra sessão e pasta de subagentes que é link', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'omp-summary-'));
  const other = mkdtempSync(join(tmpdir(), 'omp-summary-other-'));
  const session = (name: string) => ({ path: join(dir, `${name}.jsonl`), provider: 'omp' as const, createParser: createOmpTerminalParser });
  try {
    // Pai incorreto: o transcript está na pasta desta sessão, mas o cabeçalho aponta outra.
    cpSync(new URL('./omp/fixtures/main-task.jsonl', import.meta.url), join(dir, 'outra.jsonl'));
    mkdirSync(join(dir, 'outra'));
    cpSync(new URL('./omp/fixtures/sub-ArchScout.jsonl', import.meta.url), join(dir, 'outra', 'ArchScout.jsonl'));
    expect((await readSessionSummary(session('outra'))).subagents).toEqual([]);
    // Pasta link: aponta para transcripts de fora, mesmo com o pai certo.
    cpSync(new URL('./omp/fixtures/main-task.jsonl', import.meta.url), join(dir, `${PARENT}.jsonl`));
    cpSync(new URL('./omp/fixtures/sub-ArchScout.jsonl', import.meta.url), join(other, 'ArchScout.jsonl'));
    symlinkSync(other, join(dir, PARENT));
    expect((await readSessionSummary(session(PARENT))).subagents).toBeUndefined();
  } finally {
    rmSync(dir, { recursive: true, force: true });
    rmSync(other, { recursive: true, force: true });
  }
});

it('leva as tarefas do Command Code para o resumo', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'commandcode-summary-tasks-'));
  const path = join(dir, 'main-1.96.jsonl');
  try {
    cpSync(new URL('./commandcode/fixtures/main-1.96.jsonl', import.meta.url), path);
    const summary = await readSessionSummary({ path, provider: 'commandcode', createParser: createCommandCodeTerminalParser });
    expect(summary.tasks?.map((t) => [t.id, t.status])).toEqual([['7', 'in_progress'], ['8', 'completed']]);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
