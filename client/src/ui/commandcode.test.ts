import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AgentInfo, CastJobInfo, CastMember, Provider, RecentSession, ReserveInfo } from '../../../shared/types';
import { asideHint } from './aside';
import { dismissConfirmText, openingText, resumeRuntime } from './cast-screen';
import { commandCodeModelLabel, freeMainCast, loadCommandCodeSettings, openCommandCode, saveCommandCodeZdr } from './commandcode';
import { sendStatusText, timeoutError } from './composer-model';
import { canResumeViaCast, castResumeTargets, resumeHistoryCast } from './history';
import { permissionOptions } from './permission';
import { emptyOfficeHint, runtimeAllowsAsides } from './provider';
import { terminalFooter } from './terminal';
import { commandCodeUsageNote, usageMessage } from './usage';

const PROVIDERS: Provider[] = ['claude', 'codex', 'omp', 'zeroclaw', 'commandcode'];
const session: RecentSession = { account: '.commandcode', provider: 'commandcode', sessionId: '0190a000-0000-7000-8000-000000000001', project: '/p', projectDir: '-p', size: 1, lastAt: 1, open: false };

function server(status: number, body: unknown) {
  const fetch = vi.fn().mockResolvedValue({ ok: status < 300, status, json: async () => body });
  vi.stubGlobal('fetch', fetch);
  return () => fetch.mock.calls.map(([url, init]) => [url, init?.body ? JSON.parse(init.body as string) : undefined]);
}

afterEach(() => vi.unstubAllGlobals());

describe('textos por ferramenta', () => {
  const rows: Record<Provider, { footer: RegExp; timeout: RegExp; dismiss: RegExp }> = {
    claude: { footer: /responda no Claude Code/, timeout: /Claude Code/, dismiss: /sessão do Claude Code fecha/ },
    codex: { footer: /responda no Codex/, timeout: /Codex/, dismiss: /sessão do Codex fecha/ },
    omp: { footer: /responda no omp/, timeout: /no omp/, dismiss: /sessão do omp fecha/ },
    zeroclaw: { footer: /^Esperando você/, timeout: /ZeroClaw/, dismiss: /^Dispensar Ana\?$/ },
    commandcode: { footer: /responda no Command Code/, timeout: /Command Code/, dismiss: /sessão do Command Code fecha/ },
  };

  it.each(PROVIDERS)('%s: rodapé, prazo e dispensa citam a própria ferramenta', (provider) => {
    const agent = { id: 'a', provider, status: 'waiting', statusSince: 0 } as AgentInfo;
    expect(terminalFooter(agent, [agent], 0).text).toMatch(rows[provider].footer);
    expect(timeoutError(provider)).toMatch(rows[provider].timeout);
    expect(dismissConfirmText(provider, 'Ana')).toMatch(rows[provider].dismiss);
    expect(commandCodeUsageNote({ provider }) !== '').toBe(provider === 'commandcode');
  });

  it('Command Code: entrega conforme o modo, uso sem passos do Claude Code e escritório vazio', () => {
    const delivered = (deliverAs: 'steer' | 'followUp') => sendStatusText({ phase: 'delivered', at: 0, deliverAs }, 1, 'commandcode');
    expect(delivered('steer')).toContain('muda direção');
    expect(delivered('followUp')).toContain('após o turno atual');
    expect(usageMessage({ provider: 'commandcode', usageStatus: 'disabled' })[0]).toBe('uso do plano não informado');
    expect(commandCodeUsageNote({ provider: 'commandcode', usage: { source: 'commandcode', fetchedAt: 0, sevenDay: { utilization: 5 } } })).toContain('a cada 5 min');
    expect(emptyOfficeHint([{ short: 'Q', provider: 'commandcode' }])).toContain('Command Code');
    expect(emptyOfficeHint([{ short: 'C', provider: 'claude' }])).not.toContain('Command Code');
  });
});

describe('contrato HTTP do Command Code', () => {
  it('retoma pelo /api/cast/new, sem conta, com ou sem personagem', async () => {
    const calls = server(202, {});
    expect(canResumeViaCast(session, undefined, 'commandcode')).toBe(true);
    const startCast = vi.fn();
    for (const cast of [undefined, 'ana']) await resumeHistoryCast(session, cast, { startCast }, { openSession: vi.fn() });
    const body = { runtime: 'commandcode', session: session.sessionId, room: '/p' };
    expect(calls()).toEqual([['/api/cast/new', body], ['/api/cast/new', { ...body, cast: 'ana' }]]);
    expect(startCast).not.toHaveBeenCalled();
  });

  it('novo e replace mandam só os campos escolhidos', async () => {
    const calls = server(202, { job: { id: 'j' } });
    await openCommandCode({ prompt: '', model: '', cast: '' });
    await openCommandCode({ prompt: 'oi', model: 'm', cast: 'ana' });
    await openCommandCode({ replace: 'cc:1' });
    expect(calls().map(([, body]) => body)).toEqual([
      { runtime: 'commandcode' },
      { runtime: 'commandcode', prompt: 'oi', model: 'm', cast: 'ana' },
      { runtime: 'commandcode', replace: 'cc:1' },
    ]);
  });

  it('ZDR: 404 esconde; falha ao gravar devolve o erro do servidor', async () => {
    server(404, { error: 'desligado' });
    expect(await loadCommandCodeSettings()).toBeUndefined();
    const calls = server(403, { error: 'só neste computador' });
    expect(await saveCommandCodeZdr(true)).toEqual({ error: 'só neste computador' });
    expect(calls()).toEqual([['/api/cast/commandcode', { zdr: true }]]);
    server(200, { zdr: true, models: ['a', 'b'], nonZdrModels: ['b'] });
    expect(await loadCommandCodeSettings()).toEqual({ zdr: true, models: ['a', 'b'], nonZdrModels: ['b'] });
    expect(commandCodeModelLabel('b', ['b'])).toBe('b · sem ZDR');
  });

  it('só oferece personagens principais livres, sem olhar a conta do omp', () => {
    const member = (id: string, over: Partial<CastMember> = {}) => ({ id, name: id, kind: 'main', ...over }) as CastMember;
    const members = [member('livre', { account: '.omp' }), member('ocupado'), member('reserva'), member('chamando'), member('sub', { kind: 'sub' })];
    const agents = [{ cast: 'ocupado', status: 'idle' }] as AgentInfo[];
    expect(freeMainCast(members, agents, [{ cast: 'reserva', state: 'working' } as unknown as ReserveInfo], [{ cast: 'chamando', status: 'queued' } as CastJobInfo]).map((m) => m.id)).toEqual(['livre']);
    expect(castResumeTargets(session, [members[0]!], []).map((m) => m.id)).toEqual(['livre']);
  });
});

describe('paralelo, perguntas e abertura', () => {
  it.each(PROVIDERS)('%s: bate-papo paralelo só no omp e no Command Code', (provider) => {
    expect(runtimeAllowsAsides(provider)).toBe(provider === 'omp' || provider === 'commandcode');
    expect(asideHint(provider).includes('sem ferramentas')).toBe(provider === 'commandcode');
  });

  it('pergunta do Command Code não tem prazo de minutos, motivo nem aviso de recusa', () => {
    const questions = [{ question: 'q', options: [] }] as never;
    expect(permissionOptions({ provider: 'commandcode', tool: 'AskUserQuestion', questions }, { kind: 'main' })).toEqual({ always: false, interrupt: false, reasonRequired: false, noReason: true, seconds: false, note: '' });
  });

  it('abrindo: vale o CLI da última sala, mesmo com catálogo do omp', () => {
    expect(resumeRuntime({ last: { '/a': '1', '/b': '2' }, lastRuntime: { '/b': 'commandcode' } })).toBe('commandcode');
    expect(resumeRuntime({ last: { '/b': '2', '/a': '1' }, lastRuntime: { '/b': 'commandcode' } })).toBeUndefined();
    expect(openingText('omp', 'commandcode')).toContain('Command Code');
    expect(openingText('omp', undefined)).toContain('omp');
  });
});
