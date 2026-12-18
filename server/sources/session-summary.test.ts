import { cpSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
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

it('lista os subagentes do omp pela pasta da sessão, inclusive os que já terminaram', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'omp-summary-'));
  const path = join(dir, 'main-task.jsonl');
  const session = { path, provider: 'omp' as const, createParser: createOmpTerminalParser };
  try {
    cpSync(new URL('./omp/fixtures/main-task.jsonl', import.meta.url), path);
    expect((await readSessionSummary(session)).subagents).toBeUndefined();
    mkdirSync(join(dir, 'main-task'));
    cpSync(new URL('./omp/fixtures/sub-ArchScout.jsonl', import.meta.url), join(dir, 'main-task', 'ArchScout.jsonl'));
    writeFileSync(join(dir, 'main-task', 'ArchScout.md'), 'não é transcript');
    const summary = await readSessionSummary(session);
    expect(summary.sessionId).toBe('01a13a52-fa11-7000-b7af-bfa3171c863d');
    expect(summary.subagents).toEqual([
      expect.objectContaining({ name: 'ArchScout', sessionId: '01a13a68-0e44-7000-9a97-c72b41e19712', context: { tokens: expect.any(Number) } }),
    ]);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
