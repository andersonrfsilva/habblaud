import { copyFileSync, mkdirSync, realpathSync, symlinkSync } from 'node:fs';
import { join } from 'node:path';
import { expect, it } from 'vitest';
import { tempDir } from '../../test/fixtures';
import { CommandCodeHistory } from './history';

const SID = '7e254e8f-d04e-2405-4252-ec5722147de3';
const OUTSIDE = '246c50f0-243f-7f9c-bf63-435f12a9f063';

it('lista conversas reais e resolve apenas arquivos válidos da conta pedida', async () => {
  const tmp = tempDir();
  try {
    const dir = join(tmp.dir, '.commandcode');
    const project = join(dir, 'projects', 'tmp-cc-spike');
    const other = join(tmp.dir, 'other');
    mkdirSync(project, { recursive: true });
    mkdirSync(join(other, 'projects'), { recursive: true });
    const outside = join(tmp.dir, 'outside');
    mkdirSync(outside);
    const external = join(outside, `${OUTSIDE}.jsonl`);
    const path = join(project, `${SID}.jsonl`);
    copyFileSync(new URL('./fixtures/main-after-clear.jsonl', import.meta.url), external);
    copyFileSync(new URL('./fixtures/main-tools.jsonl', import.meta.url), path);
    copyFileSync(new URL('./fixtures/main-tools.meta.json', import.meta.url), join(project, `${SID}.meta.json`));
    for (const suffix of ['.checkpoints.jsonl', '.prompts.jsonl', '.jsonl.v2.bak']) copyFileSync(path, join(project, `${SID}${suffix}`));
    symlinkSync(external, join(project, `${OUTSIDE}.jsonl`), 'file');
    symlinkSync(outside, join(dir, 'projects', 'vazamento'), 'junction');
    const history = new CommandCodeHistory({ accounts: () => [{ id: 'one', dir }, { id: 'two', dir: other }],
      openAgentOf: (account, sid) => account === 'one' ? `commandcode:${sid}` : undefined });
    expect(await history.list()).toMatchObject([{ account: 'one', sessionId: SID, project: '/tmp/cc-spike',
      provider: 'commandcode', title: 'Create And Read File', open: true, agentId: `commandcode:${SID}` }]);
    expect(history.resolve('one', SID)).toMatchObject({ path: realpathSync(path), provider: 'commandcode', createParser: expect.any(Function) });
    expect(history.resolve('one', '../secret')).toMatchObject({ status: 400 });
    expect(history.resolve('two', SID)).toMatchObject({ status: 404 });
    expect(history.resolve('one', OUTSIDE)).toMatchObject({ status: 404 });
  } finally {
    tmp.cleanup();
  }
});
