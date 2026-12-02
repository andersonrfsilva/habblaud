import { cpSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { expect, it } from 'vitest';
import { createCommandCodeTerminalParser } from './commandcode/terminal';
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
