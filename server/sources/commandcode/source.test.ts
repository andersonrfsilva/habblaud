import { appendFileSync, copyFileSync, mkdirSync, readFileSync, utimesSync } from 'node:fs';
import { join } from 'node:path';
import { expect, it } from 'vitest';
import { AccountsService } from '../../accounts/service';
import { NameStore } from '../../model/names';
import { Office } from '../../model/office';
import { normalizeCwd } from '../../model/rooms';
import { tempDir } from '../../test/fixtures';
import { PRESENT_MS } from './files';
import { CommandCodeSource } from './source';

const SID = '7e254e8f-d04e-2405-4252-ec5722147de3';
const OTHER = '246c50f0-243f-7f9c-bf63-435f12a9f063';

it('reconstrói a sessão no cwd, lê acréscimos, encontra outra sessão e expira a antiga', () => {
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
    source.start();
    expect(office.list()).toMatchObject([{ id, account: '.commandcode', provider: 'commandcode',
      roomId: normalizeCwd('/tmp/cc-spike'), title: 'Create And Read File', stats: { tokensOut: 971 } }]);
    expect(source.sources()).toMatchObject([{ provider: 'commandcode', sessions: 1 }]);
    expect(source.transcriptPathOf(id)).toBe(path);

    const last = JSON.parse(readFileSync(path, 'utf8').trimEnd().split('\n').at(-1)!);
    appendFileSync(path, `${JSON.stringify({ type: 'message', id: '1234abcd', parentId: last.id, timestamp: new Date(clock).toISOString(),
      message: { role: 'assistant', content: [{ type: 'text', text: 'Resposta nova' }] }, usage: { outputTokens: 10 } })}\n`);
    copyFileSync(new URL('./fixtures/main-after-clear.jsonl', import.meta.url), join(project, `${OTHER}.jsonl`));
    source.poll();
    expect(office.list().find((a) => a.id === id)).toMatchObject({ status: 'idle', stats: { tokensOut: 981 } });
    expect(office.list().map((a) => a.id)).toContain(`commandcode:${OTHER}`);

    const old = new Date(clock - PRESENT_MS - 1_000);
    utimesSync(path, old, old);
    source.poll();
    expect(office.list().find((a) => a.id === id)?.status).toBe('offline');
    expect(source.transcriptPathOf(id)).toBeUndefined();
    expect(source.sources()[0].sessions).toBe(1);
  } finally {
    source.stop();
    tmp.cleanup();
  }
});
