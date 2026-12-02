import { appendFileSync, copyFileSync, mkdirSync, readFileSync, symlinkSync, utimesSync } from 'node:fs';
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

it('acompanha hooks antes de existir o transcript e volta a ocioso sem Stop', () => {
  const tmp = tempDir();
  const dir = join(tmp.dir, '.commandcode');
  const projects = join(dir, 'projects');
  const project = join(projects, 'tmp-cc-spike');
  const path = join(project, `${SID}.jsonl`);
  mkdirSync(dir);
  let clock = Date.now();
  const now = () => clock;
  const accounts = new AccountsService({ dirs: [], home: tmp.dir, env: {}, now, onChange: () => {} });
  const office = new Office({ names: new NameStore(null), version: 'teste', startedAt: clock, now,
    accounts: (s) => accounts.list(s), sources: () => [], accountName: (id) => accounts.find(id)?.detected.name });
  const source = new CommandCodeSource({ accounts, office, dirs: [dir], now });
  const fixture = (name: string) => ({
    ...JSON.parse(readFileSync(new URL(`./fixtures/hooks/${name}.json`, import.meta.url), 'utf8')),
    transcript_path: path,
  });
  const start = fixture('SessionStart-startup');
  const pre = fixture('PreToolUse');
  const post = fixture('PostToolUse');
  try {
    expect(source.applyHookEvent(pre)).toBe(false);
    expect(source.applyHookEvent({ ...start, transcript_path: join(tmp.dir, `${SID}.jsonl`) })).toBe(false);
    expect(source.applyHookEvent({ ...start, hook_event_name: 'Unknown' })).toBe(false);
    mkdirSync(projects);
    symlinkSync(tmp.dir, join(projects, 'outside'), 'dir');
    expect(source.applyHookEvent({ ...start, transcript_path: join(projects, 'outside', `${SID}.jsonl`) })).toBe(false);

    expect(source.applyHookEvent({ ...start, cast: 'bad/id' })).toBe(true);
    source.poll();
    expect(office.list()).toMatchObject([{ status: 'idle', roomId: normalizeCwd(start.cwd) }]);
    expect(office.list()[0].cast).toBeUndefined();
    expect(source.transcriptPathOf(`commandcode:${SID}`)).toBeUndefined();
    expect(source.applyHookEvent({ ...pre, cast: 'novo-1a2b3c4d' })).toBe(true);
    source.poll();
    expect(office.list()[0]).toMatchObject({ cast: 'novo-1a2b3c4d', status: 'working', activity: { kind: 'write', tool: 'write_file' } });
    expect(source.applyHookEvent(post)).toBe(true);
    expect(office.list()[0]).toMatchObject({ status: 'working', activity: { kind: 'think' } });
    expect(source.applyHookEvent(fixture('Stop'))).toBe(true);
    expect(office.list()[0].status).toBe('idle');

    source.applyHookEvent(pre);
    clock += 60_000;
    mkdirSync(project);
    copyFileSync(new URL('./fixtures/main-tools.jsonl', import.meta.url), path);
    utimesSync(path, new Date(clock), new Date(clock));
    clock += 60_000;
    source.poll();
    expect(office.list()[0]).toMatchObject({ cast: 'novo-1a2b3c4d', status: 'working', stats: { tokensOut: 971 } });
    expect(source.transcriptPathOf(`commandcode:${SID}`)).toBe(path);

    clock += 60_000;
    source.poll();
    expect(office.list()[0].status).toBe('idle');
    clock += 28 * 60_000;
    source.poll();
    expect(office.list()[0].status).toBe('idle');
    clock++;
    source.poll();
    expect(office.list()[0].status).toBe('offline');
  } finally {
    tmp.cleanup();
  }
});
