import { readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import type { AgentInfo, CastMember } from '../../shared/types';
import { HAS_POSIX_MODES, tempDir } from '../test/fixtures';
import { CastLauncher } from './launcher';

const member: CastMember = { id: 'ana', name: 'Ana', kind: 'main', look: 'f', seed: 1, idleMinutes: 5 };
const agent = { id: 'agent', cast: 'ana', kind: 'main', status: 'idle', statusSince: 0 } as AgentInfo;

function setup(commandcode = false, zdr = false, dataDir = '/tmp') {
  let now = 0;
  let current = { ...member };
  const agents: AgentInfo[] = [];
  const launcher = new CastLauncher({ dataDir, member: () => current, agents: () => agents, account: () => '/tmp', changed: () => {}, now: () => now, commandcode, commandcodeZdr: () => zdr });
  return { launcher, agents, time: (value: number) => { now = value; }, member: (value: CastMember) => { current = value; } };
}

describe('CastLauncher', () => {
  it('rejects option-like prompts, models and invalid resume identifiers', () => {
    const { launcher, member: setMember } = setup();
    launcher.poll();
    for (const prompt of ['-e x', ' --x']) expect(launcher.start('ana', { mode: 'new', prompt })).toMatchObject({ status: 422 });
    setMember({ ...member, model: '--no-session' });
    expect(launcher.start('ana', { mode: 'new' })).toMatchObject({ status: 422 });
    setMember({ ...member, last: { '/a': '../../bad' } });
    expect(launcher.start('ana', { mode: 'resume' })).toMatchObject({ status: 422 });
  });
  it('rejects named bindings outside ZeroClaw and keeps the old catalog response', () => {
    const { launcher, member: setMember } = setup();
    launcher.poll();
    expect(launcher.models()).toEqual({ provider: 'omp', models: [] });
    expect(launcher.namedAliases()).toEqual([]);
    setMember({ ...member, agent: 'financeiro' });
    expect(launcher.start('ana', { mode: 'new' })).toMatchObject({ status: 422 });
    expect(launcher.poll()).toEqual([]);
  });
  it('requires host, previous session and a free member', () => {
    const { launcher, agents } = setup();
    expect(launcher.start('ana', { mode: 'new' })).toMatchObject({ status: 503 });
    launcher.poll();
    expect(launcher.start('ana', { mode: 'resume' })).toMatchObject({ status: 422 });
    agents.push(agent);
    expect(launcher.start('ana', { mode: 'new' })).toMatchObject({ status: 409 });
    agents.pop();
    expect(launcher.start('ana', { mode: 'new' })).toHaveProperty('job');
    expect(launcher.start('ana', { mode: 'new' })).toMatchObject({ status: 409 });
  });
  it('nova sessão vai sem pasta (o auxiliar abre na pasta pessoal), mesmo se um cliente antigo mandar room', () => {
    const { launcher } = setup();
    launcher.poll();
    expect(launcher.start('ana', { room: '/qualquer', mode: 'new' })).toHaveProperty('job');
    const [job] = launcher.poll();
    expect(job).toMatchObject({ op: 'start', cast: 'ana' });
    expect(job).not.toHaveProperty('folder');
  });
  it('com pasta padrão configurada, personagem e "Novo" do omp abrem nela (o room do cliente continua ignorado)', () => {
    const launcher = new CastLauncher({ dataDir: '/tmp', member: () => ({ ...member, last: { '/velha': 'aaaaaaaa-1' } }), agents: () => [], account: () => '/tmp', changed: () => {}, now: () => 0, folder: '/dev' });
    launcher.poll();
    expect(launcher.start('ana', { mode: 'new', room: '/qualquer' })).toHaveProperty('job');
    expect(launcher.poll()).toContainEqual(expect.objectContaining({ op: 'start', cast: 'ana', folder: '/dev' }));
    expect(launcher.startNew({})).toHaveProperty('job');
    expect(launcher.poll().filter((job) => job.cast !== 'ana')).toContainEqual(expect.objectContaining({ op: 'start', folder: '/dev' }));
  });
  it.each(['latest', 'history', 'novo'])('retomar %s mantém a pasta da conversa com pasta padrão configurada', (mode) => {
    const launcher = new CastLauncher({ dataDir: '/tmp', member: () => ({ ...member, last: { '/conversa': 'aaaaaaaa-1' } }),
      agents: () => [], account: () => '/tmp', changed: () => {}, folder: '/padrao' });
    launcher.poll();
    const input = { room: '/conversa', session: 'aaaaaaaa-1' };
    const result = mode === 'novo' ? launcher.startNew(input)
      : launcher.start('ana', { mode: 'resume', ...(mode === 'history' ? input : {}) });
    expect(result).toHaveProperty('job');
    expect(launcher.poll()).toContainEqual(expect.objectContaining({ op: 'start', folder: '/conversa', resume: 'aaaaaaaa-1' }));
  });
  it('Continuar sem session retoma a conversa mais recente do personagem, na pasta dela', () => {
    const { launcher, member: setMember } = setup();
    launcher.poll();
    setMember({ ...member, last: { '/velha': 'aaaaaaaa-1', '/nova': 'bbbbbbbb-2' } });
    expect(launcher.start('ana', { mode: 'resume' })).toHaveProperty('job');
    expect(launcher.poll()).toContainEqual(expect.objectContaining({ op: 'start', folder: '/nova', resume: 'bbbbbbbb-2' }));
  });
  it('"Novo": abre fora do elenco com id novo-…, conclui quando o agente aparece e pode ser dispensado', () => {
    const { launcher, agents } = setup();
    expect(launcher.startNew({})).toMatchObject({ status: 503 });
    launcher.poll();
    expect(launcher.startNew({ prompt: '--x' })).toMatchObject({ status: 422 });
    // omp: o modelo vem do personagem ou do padrão; o pedido não escolhe.
    expect(launcher.startNew({ model: 'anthropic/opus' })).toMatchObject({ status: 422 });
    expect(launcher.start('ana', { mode: 'new', model: 'anthropic/opus' })).toMatchObject({ status: 422 });
    const submitted = launcher.startNew({ room: '/ignorada' });
    if (!('job' in submitted)) throw new Error('start failed');
    const [job] = launcher.poll();
    expect(job).toMatchObject({ op: 'start', agentDir: '/tmp' });
    expect(job).not.toHaveProperty('folder');
    expect(job.cast).toMatch(/^novo-[0-9a-f]{8}$/);
    expect(job).not.toHaveProperty('instructionsFile');
    launcher.ack({ results: [{ id: job.id, ok: true }] });
    agents.push({ ...agent, cast: job.cast, status: 'working' });
    launcher.tick();
    expect(launcher.jobs().find((j) => j.id === job.id)?.status).toBe('done');
    expect(launcher.dismiss(agents[0])).toHaveProperty('job');
  });
  it('abre Command Code sem conta e dispensa pelo ack do tmux', () => {
    const runtime = 'commandcode';
    expect(setup().launcher.startNew({ runtime })).toMatchObject({ status: 422 });
    const { launcher, agents } = setup(true);
    expect(launcher.startNew({ runtime })).toMatchObject({ status: 503 });
    launcher.poll();
    for (const fields of [{ model: '-x' }, { account: '.commandcode' }, { prompt: ' --trust' }, { session: 'bad-id' }]) {
      expect(launcher.startNew({ runtime, ...fields })).toMatchObject({ status: 422 });
    }
    const session = '7e254e8f-d04e-2405-4252-ec5722147de3';
    const submitted = launcher.startNew({ runtime, session, room: '/projeto', prompt: 'Olá' });
    if (!('job' in submitted)) throw new Error('start failed');
    const { id, cast } = submitted.job;
    expect(launcher.poll()).toEqual([{ id, op: 'start', cast, runtime, zdr: false, trust: false, folder: '/projeto', resume: session, prompt: 'Olá' }]);
    launcher.ack({ results: [{ id, ok: true }] });
    agents.push({ ...agent, provider: runtime, cast });
    launcher.tick();
    expect(launcher.jobs().find((job) => job.id === id)).toMatchObject({ runtime, status: 'done' });
    const stop = launcher.dismiss(agents[0]);
    if (!('job' in stop)) throw new Error('dismiss failed');
    expect(launcher.poll()).toEqual([{ id: stop.job.id, op: 'stop', cast, runtime }]);
    launcher.ack({ results: [{ id: stop.job.id, ok: true }] });
    expect(launcher.jobs().find((job) => job.id === stop.job.id)?.status).toBe('done');
    expect(launcher.isOpened(cast)).toBe(false);
  });
  it('abre Command Code com o personagem escolhido sem reutilizar as opções do omp', () => {
    const runtime = 'commandcode';
    const tmp = tempDir();
    const { launcher, member: setMember } = setup(true, false, tmp.dir);
    launcher.poll();
    expect(launcher.startNew({ cast: 'ana' })).toMatchObject({ status: 422 });
    expect(launcher.startNew({ runtime, cast: '../ana' })).toMatchObject({ status: 422 });
    expect(launcher.startNew({ runtime, cast: 'ana', session: '7e254e8f-d04e-2405-4252-ec5722147de3' })).toMatchObject({ status: 422 });
    setMember({ ...member, model: 'omp/model', instructions: 'Instruções do omp' });
    expect(launcher.startNew({ runtime, cast: 'ana' })).toMatchObject({ job: { cast: 'ana', runtime } });
    expect(launcher.startNew({ runtime, cast: 'ana' })).toMatchObject({ status: 409 });
    expect(launcher.poll()).toEqual([{ id: expect.any(String), op: 'start', cast: 'ana', runtime, zdr: false, trust: false, instructionsFile: join(tmp.dir, 'cast', 'ana.md') }]);
    expect(launcher.startNew({ runtime })).toMatchObject({ job: { cast: expect.stringMatching(/^novo-/), runtime } });
  });
  it.each(['Seja breve.', undefined])('Command Code leva as instruções do personagem ao retomar, escolher e substituir (%s)', (instructions) => {
    const tmp = tempDir();
    const session = '7e254e8f-d04e-2405-4252-ec5722147de3';
    const who = { ...member, instructions };
    const live = { ...agent, provider: 'commandcode', cwd: '/projeto' } as AgentInfo;
    const agents: AgentInfo[] = [];
    const launcher = new CastLauncher({ dataDir: tmp.dir, member: (id) => (id === 'ana' ? who : undefined), agents: () => agents, account: () => '/tmp', changed: () => {}, commandcode: true, terminalOf: () => ({ pid: 4321, pane: '%7' }) });
    launcher.poll();
    const file = join(tmp.dir, 'cast', 'ana.md');
    const sent = (result: ReturnType<CastLauncher['startNew']>) => {
      expect(result).toHaveProperty('job');
      const [job] = launcher.poll();
      if (instructions) {
        expect(job).toMatchObject({ runtime: 'commandcode', instructionsFile: file });
        expect(readFileSync(file, 'utf8')).toBe(instructions);
        if (HAS_POSIX_MODES) expect(statSync(file).mode & 0o777).toBe(0o600);
      } else expect(job).not.toHaveProperty('instructionsFile');
      launcher.ack({ results: [{ id: job.id, ok: false }] });
    };
    sent(launcher.start('ana', { mode: 'resume', runtime: 'commandcode', session, room: '/projeto' }));
    sent(launcher.startNew({ runtime: 'commandcode', cast: 'ana' }));
    launcher.poll({ open: ['ana'] });
    agents.push(live);
    sent(launcher.startNew({ runtime: 'commandcode', replace: live.id }));
    agents.length = 0;
    launcher.startNew({ runtime: 'commandcode' });
    expect(launcher.poll()[0]).not.toHaveProperty('instructionsFile');
  });
  it('Command Code leva a retenção zero de Configurações no pedido', () => {
    const { launcher } = setup(true, true);
    launcher.poll();
    const submitted = launcher.startNew({ runtime: 'commandcode' });
    if (!('job' in submitted)) throw new Error('start failed');
    expect(launcher.poll()).toEqual([expect.objectContaining({ id: submitted.job.id, runtime: 'commandcode', zdr: true })]);
  });
  it('Command Code só confia na pasta dentro da pasta do elenco', () => {
    const launcher = new CastLauncher({ dataDir: '/tmp', member: () => undefined, agents: () => [], account: () => '/tmp', changed: () => {}, commandcode: true, folder: '/home/u/Dev' });
    launcher.poll();
    const session = '7e254e8f-d04e-2405-4252-ec5722147de3';
    for (const [room, trust] of [[undefined, true], ['/home/u/Dev/proj', true], ['/home/u/Dev/../etc', false], ['/home/u/Devil', false], ['/srv/x', false]] as const) {
      const submitted = launcher.startNew({ runtime: 'commandcode', ...(room ? { room, session } : {}) });
      if (!('job' in submitted)) throw new Error('start failed');
      expect(launcher.poll()).toEqual([expect.objectContaining({ id: submitted.job.id, trust })]);
    }
  });
  it('papéis: valida no servidor, vai para a conta padrão, termina no ack; o que o auxiliar lê aparece em roles()', () => {
    const { launcher } = setup();
    expect(launcher.setRoles({ roles: { task: 'a/b' } })).toMatchObject({ status: 503 });
    launcher.poll({ roles: { task: 'openai/gpt:high', default: 'x/y', inexistente: 'a/b', plan: 'sem-barra' } });
    expect(launcher.roles()).toEqual({ roles: { default: 'x/y', task: 'openai/gpt:high' }, pending: false });
    for (const bad of [{}, { roles: {} }, { roles: { inexistente: 'a/b' } }, { roles: { task: 'gpt' } }, { roles: { task: '-x/y' } }, { roles: { task: 'a/b c' } }, { roles: { task: 3 } }])
      expect(launcher.setRoles(bad)).toMatchObject({ status: 422 });
    const submitted = launcher.setRoles({ roles: { default: 'anthropic/opus:high', task: 'openai/gpt-6:low', advisor: null } });
    if (!('job' in submitted)) throw new Error('roles failed');
    expect(launcher.roles().pending).toBe(true);
    const [job] = launcher.poll();
    expect(job).toEqual({ id: submitted.job.id, op: 'roles', cast: '', agentDir: '/tmp', roles: { default: 'anthropic/opus:high', task: 'openai/gpt-6:low', advisor: null } });
    launcher.ack({ results: [{ id: job.id, ok: true }] });
    expect(launcher.jobs().find((j) => j.id === job.id)?.status).toBe('done');
    // Logo após o ack (antes de o auxiliar reler), roles() já mostra o que foi gravado.
    expect(launcher.roles()).toEqual({ roles: { default: 'anthropic/opus:high', task: 'openai/gpt-6:low' }, pending: false });
  });
  it('presets: o auxiliar informa, o servidor filtra; aplicar, salvar e apagar viram tarefa e refletem no ack', () => {
    const { launcher } = setup();
    expect(launcher.setRoles({ preset: { action: 'apply', name: 'rapido' } })).toMatchObject({ status: 503 });
    launcher.poll({ roles: { default: 'x/y' }, presets: { rapido: { modelRoles: { default: 'a/b:low', inexistente: 'c/d', task: 'sem-barra' }, defaultThinkingLevel: 'low' }, '9ruim': { modelRoles: {} }, semPapeis: {} } });
    expect(launcher.roles()).toEqual({ roles: { default: 'x/y' }, presets: { rapido: { modelRoles: { default: 'a/b:low' }, defaultThinkingLevel: 'low' } }, pending: false });
    for (const bad of [{ preset: {} }, { preset: { action: 'rename', name: 'a' } }, { preset: { action: 'save', name: '1a' } }, { preset: { action: 'save', name: 'a b' } }, { preset: { action: 'apply', name: 'x'.repeat(41) } }])
      expect(launcher.setRoles(bad)).toMatchObject({ status: 422 });
    const apply = launcher.setRoles({ preset: { action: 'apply', name: 'rapido' } });
    if (!('job' in apply)) throw new Error('preset failed');
    expect(launcher.roles().pending).toBe(true);
    const [job] = launcher.poll();
    expect(job).toEqual({ id: apply.job.id, op: 'preset', cast: '', agentDir: '/tmp', action: 'apply', name: 'rapido' });
    launcher.ack({ results: [{ id: job.id, ok: true }] });
    expect(launcher.roles()).toMatchObject({ roles: { default: 'a/b:low' }, pending: false });
    const save = launcher.setRoles({ preset: { action: 'save', name: 'copia' } });
    const del = launcher.setRoles({ preset: { action: 'delete', name: 'rapido' } });
    if (!('job' in save) || !('job' in del)) throw new Error('preset failed');
    launcher.poll();
    launcher.ack({ results: [{ id: save.job.id, ok: true }, { id: del.job.id, ok: true }] });
    expect(launcher.roles().presets).toEqual({ copia: { modelRoles: { default: 'a/b:low' } } });
  });
  it('fails a start without a session and queues a stop', () => {
    const { launcher, time } = setup();
    launcher.poll();
    const submitted = launcher.start('ana', { room: '/a', mode: 'new' });
    if (!('job' in submitted)) throw new Error('start failed');
    launcher.poll(); launcher.ack({ results: [{ id: submitted.job.id, ok: true }] });
    time(60_000); launcher.tick();
    expect(launcher.jobs().find((j) => j.id === submitted.job.id)?.status).toBe('failed');
    expect(launcher.poll()).toContainEqual(expect.objectContaining({ op: 'stop', cast: 'ana' }));
  });
  it('dismisses only opened idle sessions at the limit', () => {
    const { launcher, agents, time, member: setMember } = setup();
    expect(launcher.dismiss(agent)).toMatchObject({ status: 404 });
    launcher.poll();
    const submitted = launcher.start('ana', { room: '/a', mode: 'new' });
    if (!('job' in submitted)) throw new Error('start failed');
    launcher.poll(); launcher.ack({ results: [{ id: submitted.job.id, ok: true }] });
    agents.push({ ...agent, status: 'waiting' });
    time(300_000); launcher.tick();
    expect(launcher.poll()).toEqual([]);
    agents[0].status = 'shell'; launcher.tick();
    expect(launcher.poll()).toEqual([]);
    agents[0].status = 'working'; launcher.tick();
    expect(launcher.poll()).toEqual([]);
    agents[0].status = 'idle';
    setMember({ ...member, idleMinutes: 0 }); launcher.tick();
    expect(launcher.poll()).toEqual([]);
    setMember(member); time(299_999); launcher.tick();
    expect(launcher.poll()).toEqual([]);
    time(300_000); launcher.tick();
    expect(launcher.poll()).toContainEqual(expect.objectContaining({ op: 'stop', cast: 'ana' }));
  });
  it('depois de reiniciar, a lista de sessões abertas do auxiliar volta a permitir Dispensar; sessão fechada por fora some', () => {
    const { launcher, agents } = setup();
    agents.push({ ...agent, status: 'working' });
    // Servidor recém-reiniciado: não lembra quem abriu.
    expect(launcher.isOpened('ana')).toBe(false);
    launcher.poll({ open: ['ana', '../x', 42] });
    expect(launcher.isOpened('ana')).toBe(true);
    expect(launcher.isOpened('../x')).toBe(false);
    expect(launcher.dismiss(agent)).toHaveProperty('job');
    // Rodada sem `open` (auxiliar antigo) não mexe; lista sem ela (tmux fechado por fora) esquece.
    const fresh = setup();
    fresh.launcher.poll({ open: ['ana'] });
    fresh.launcher.poll({});
    expect(fresh.launcher.isOpened('ana')).toBe(true);
    fresh.launcher.poll({ open: [] });
    expect(fresh.launcher.isOpened('ana')).toBe(false);
  });
  it('mantém ocupado o personagem cujo tmux está aberto, mesmo sem agente no escritório', () => {
    const { launcher } = setup();
    const request = { mode: 'resume', room: '/a', session: '01a17ce2-c30b-7021-a3bf-8d10a45dc21b' };
    launcher.poll({ open: ['ana'] });
    launcher.tick();
    expect(launcher.start('ana', request)).toEqual({ status: 409, error: 'personagem ocupado' });
    expect(launcher.poll({ open: [] })).toEqual([]);
    expect(launcher.start('ana', request)).toHaveProperty('job');
  });
  it('retoma uma conversa escolhida no histórico (session), mesmo sem last do personagem; só no modo resume', () => {
    const { launcher } = setup();
    launcher.poll();
    const sid = '01a17ce2-c30b-7021-a3bf-8d10a45dc21b';
    expect(launcher.start('ana', { room: '/a', mode: 'new', session: sid })).toMatchObject({ status: 422 });
    expect(launcher.start('ana', { room: '/a', mode: 'resume', session: '../x' })).toMatchObject({ status: 422 });
    expect(launcher.start('ana', { room: 'relativa', mode: 'resume', session: sid })).toMatchObject({ status: 422 });
    expect(launcher.start('ana', { room: '/a/', mode: 'resume', session: sid, account: '.omp' })).toHaveProperty('job');
    expect(launcher.poll()).toContainEqual(expect.objectContaining({ op: 'start', cast: 'ana', folder: '/a', resume: sid }));
  });
  it('"Novo" retoma uma conversa do histórico (session) sem depender de personagem livre na pasta', () => {
    const { launcher } = setup();
    launcher.poll();
    const sid = '01a17ce2-c30b-7021-a3bf-8d10a45dc21b';
    expect(launcher.startNew({ room: '/b', session: '../x' })).toMatchObject({ status: 422 });
    expect(launcher.startNew({ room: '/b', session: 7 })).toMatchObject({ status: 422 });
    expect(launcher.startNew({ session: sid, account: '.omp' })).toMatchObject({ status: 422 });
    expect(launcher.startNew({ room: '/b', session: sid, account: '.omp' })).toHaveProperty('job');
    const [job] = launcher.poll();
    expect(job).toMatchObject({ op: 'start', folder: '/b', resume: sid });
    expect(job.cast).toMatch(/^novo-[0-9a-f]{8}$/);
  });
  it('limite de abertos (salas do tenant): chamada em andamento e sessão aberta contam; quem está sendo dispensado não', () => {
    const agents: AgentInfo[] = [];
    const launcher = new CastLauncher({ dataDir: '/tmp', member: () => member, agents: () => agents, account: () => '/tmp', changed: () => {}, now: () => 0, max: 1 });
    launcher.poll();
    const first = launcher.start('ana', { room: '/a', mode: 'new' });
    expect(first).toHaveProperty('job');
    expect(launcher.start('bia', { room: '/a', mode: 'new' })).toMatchObject({ status: 409, error: expect.stringContaining('só 1 personagem') });
    launcher.poll();
    launcher.ack({ results: [{ id: (first as { job: { id: string } }).job.id, ok: true }] });
    agents.push({ ...agent, status: 'working' });
    launcher.tick();
    expect(launcher.start('bia', { room: '/a', mode: 'new' })).toMatchObject({ status: 409 });
    expect(launcher.dismiss(agents[0])).toHaveProperty('job');
    expect(launcher.start('bia', { room: '/a', mode: 'new' })).toHaveProperty('job');
    // Depois de reiniciar, as sessões hb-* que o auxiliar informa contam.
    const fresh = new CastLauncher({ dataDir: '/tmp', member: () => member, agents: () => [], account: () => '/tmp', changed: () => {}, now: () => 0, max: 2 });
    fresh.poll({ open: ['ana', 'bia'] });
    expect(fresh.start('caio', { room: '/a', mode: 'new' })).toMatchObject({ status: 409 });
  });
  it('Command Code: Continuar volta no CLI da última conversa', () => {
    const sid = '7e254e8f-d04e-2405-4252-ec5722147de3';
    const { launcher, member: setMember } = setup(true);
    launcher.poll();
    setMember({ ...member, model: 'omp/model', last: { '/a': sid }, lastRuntime: { '/a': 'commandcode' } });
    expect(launcher.start('ana', { mode: 'resume' })).toHaveProperty('job');
    expect(launcher.poll()).toEqual([{ id: expect.any(String), op: 'start', runtime: 'commandcode', cast: 'ana', folder: '/a', resume: sid, zdr: false, trust: false }]);
    const other = setup(true);
    other.launcher.poll();
    expect(other.launcher.start('ana', { mode: 'new', runtime: 'commandcode' })).toMatchObject({ status: 422 });
    expect(other.launcher.start('ana', { mode: 'resume', runtime: 'commandcode', room: '/b', session: sid })).toHaveProperty('job');
    expect(other.launcher.poll()).toEqual([expect.objectContaining({ runtime: 'commandcode', folder: '/b', resume: sid })]);
  });

  it('Command Code: modelo na abertura, ZDR x modelo e cast com session', () => {
    let zdr = false;
    const launcher = new CastLauncher({ dataDir: '/tmp', member: () => member, agents: () => [], account: () => '/tmp', changed: () => {}, commandcode: true, commandcodeZdr: () => zdr, commandcodeNonZdr: () => ['x/free'] });
    launcher.poll();
    const runtime = 'commandcode';
    const session = '7e254e8f-d04e-2405-4252-ec5722147de3';
    for (const fields of [{ model: '-x' }, { model: 'a b' }, { model: 7 }, { model: 'a/b', session, room: '/a' }]) {
      expect(launcher.startNew({ runtime, ...fields })).toMatchObject({ status: 422 });
    }
    zdr = true;
    expect(launcher.startNew({ runtime, model: 'x/free' })).toMatchObject({ status: 422, error: expect.stringContaining('ZDR') });
    expect(launcher.startNew({ runtime, model: 'a/b', cast: 'ana' })).toHaveProperty('job');
    expect(launcher.poll()).toEqual([expect.objectContaining({ cast: 'ana', model: 'a/b', zdr: true })]);
    expect(launcher.startNew({ runtime, cast: 'bia', session, room: '/a' })).toHaveProperty('job');
  });

  it('Command Code: retoma no último modelo da conversa, menos o que a ZDR recusa', () => {
    let zdr = false;
    const launcher = new CastLauncher({ dataDir: '/tmp', member: () => member, agents: () => [], account: () => '/tmp', changed: () => {}, commandcode: true, commandcodeZdr: () => zdr, commandcodeNonZdr: () => ['x/free'], commandcodeModelOf: () => 'x/free' });
    const resume = { runtime: 'commandcode', session: '7e254e8f-d04e-2405-4252-ec5722147de3', room: '/a' };
    launcher.poll();
    launcher.startNew(resume);
    expect(launcher.poll()).toEqual([expect.objectContaining({ resume: resume.session, model: 'x/free' })]);
    zdr = true;
    launcher.startNew(resume);
    expect(launcher.poll()[0]).not.toHaveProperty('model');
  });

  it('Command Code: conversa nova no mesmo contato só com terminal conhecido e agente ocioso', () => {
    const agents: AgentInfo[] = [];
    const replaced: string[] = [];
    let terminal: { pid: number; pane: string } | undefined;
    const launcher = new CastLauncher({ dataDir: '/tmp', member: () => ({ ...member, idleMinutes: 0 }), agents: () => agents, account: () => '/tmp', changed: () => {}, commandcode: true, terminalOf: () => terminal, replaced: (id) => replaced.push(id) });
    const old = { ...agent, id: 'commandcode:a', provider: 'commandcode', cwd: undefined, roomId: '/a' } as AgentInfo;
    const request = { runtime: 'commandcode', replace: old.id };
    agents.push(old);
    launcher.poll({ open: [] });
    terminal = { pid: 10, pane: '%1' };
    expect(launcher.startNew(request)).toMatchObject({ status: 409 });
    launcher.poll({ open: ['ana'] });
    terminal = undefined;
    expect(launcher.startNew(request)).toMatchObject({ status: 409 });
    terminal = { pid: 10, pane: '%1' };
    for (const change of [{ status: 'working' as const }, { provider: undefined }, { kind: 'sub' as const }]) {
      agents[0] = { ...old, ...change };
      expect(launcher.startNew(request)).toMatchObject({ status: 409 });
    }
    agents[0] = old;
    const result = launcher.startNew(request);
    if (!('job' in result)) throw new Error('replace failed');
    expect(launcher.poll()).toEqual([expect.objectContaining({ op: 'start', cast: 'ana', folder: '/a', replace: terminal })]);
    launcher.ack({ results: [{ id: result.job.id, ok: true }] });
    expect(replaced).toEqual([old.id]);
    launcher.tick();
    expect(launcher.jobs()[0].status).toBe('waiting');
    agents[0] = { ...old, id: 'commandcode:b' };
    launcher.tick();
    expect(launcher.jobs()[0].status).toBe('done');
    expect(launcher.dismiss(agents[0])).toHaveProperty('job');
    expect(launcher.poll()).toEqual([expect.objectContaining({ op: 'stop', pid: 10, pane: '%1' })]);
  });

  it('Command Code: prazo sem confirmação fala da confiança só sem --trust', () => {
    for (const [folder, warns] of [[undefined, true], ['/dev', false]] as const) {
      let now = 0;
      const launcher = new CastLauncher({ dataDir: '/tmp', member: () => member, agents: () => [], account: () => '/tmp', changed: () => {}, commandcode: true, now: () => now, ...(folder ? { folder } : {}) });
      launcher.poll();
      launcher.startNew({ runtime: 'commandcode' });
      launcher.ack({ results: launcher.poll().map(({ id }) => ({ id, ok: true })) });
      now = 60_000;
      launcher.tick();
      expect(launcher.jobs()[0].error?.includes('confiança')).toBe(warns);
    }
  });
});
