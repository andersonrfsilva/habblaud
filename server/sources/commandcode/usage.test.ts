import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterEach, expect, it, vi } from 'vitest';
import { QuotaCollector } from '../../accounts/quota';
import { loadConfig } from '../../config';
import { log } from '../../log';
import { tempDir } from '../../test/fixtures';
import { COMMANDCODE_SUBSCRIPTION_URL, COMMANDCODE_USAGE_URL, commandCodeKey, parseCommandCodeUsage } from './usage';

const NOW = 1_800_000_000_000;
const body = {
  credits: { monthlyCredits: 8.2, purchasedCredits: 0, freeCredits: 0 },
  windowLimits: {
    limited: true,
    fiveHour: { used: 0.6043, cap: 3, exceeded: false, resetAt: NOW + 1000 },
    weekly: { used: 9, cap: 6, exceeded: true, resetAt: NOW + 2000 },
  },
};

afterEach(() => vi.restoreAllMocks());

it('converte as janelas em percentual, com teto de 100, e mostra o saldo do mês', () => {
  expect(parseCommandCodeUsage(JSON.stringify(body), NOW)).toEqual({
    source: 'commandcode', fetchedAt: NOW, note: 'Créditos do mês: US$ 8,20 restantes',
    fiveHour: { utilization: 20.1, resetsAt: NOW + 1000 },
    sevenDay: { utilization: 100, resetsAt: NOW + 2000 },
  });
});

it('janela ausente ou sem teto fica de fora; janela não aberta não tem renovação', () => {
  const windowLimits = { fiveHour: null, weekly: { used: 0, cap: 6, resetAt: null } };
  expect(parseCommandCodeUsage(JSON.stringify({ windowLimits }), NOW)).toEqual({ source: 'commandcode', fetchedAt: NOW, sevenDay: { utilization: 0 } });
  expect(parseCommandCodeUsage(JSON.stringify({ windowLimits: { weekly: { used: 1, cap: 0 } } }), NOW)).toEqual({ source: 'commandcode', fetchedAt: NOW });
});

it.each([[0, '0,00'], [-0.5, '0,00'], [1234.567, '1.234,57']])('saldo do mês %d vira US$ %s', (monthlyCredits, text) => {
  expect(parseCommandCodeUsage(JSON.stringify({ credits: { monthlyCredits }, windowLimits: {} }), NOW)?.note).toBe(`Créditos do mês: US$ ${text} restantes`);
});

const END = new Date(NOW + 10 * 86_400_000);
const DAY = END.toLocaleDateString('pt-BR', { day: '2-digit', month: '2-digit' });
const subscription = (data: unknown) => JSON.stringify({ data });

it.each([END.toISOString(), END.getTime()])('mostra a renovação dos créditos: %s', (currentPeriodEnd) => {
  expect(parseCommandCodeUsage(JSON.stringify(body), NOW, subscription({ status: 'active', currentPeriodEnd }))?.note)
    .toBe(`Créditos do mês: US$ 8,20 restantes, renovam em ${DAY}`);
});

it.each([
  '{', 'null', subscription(null), subscription({ status: 'active' }), subscription({ status: 'active', currentPeriodEnd: 'x' }),
  subscription({ status: 'canceled', currentPeriodEnd: END }), subscription({ status: 'active', currentPeriodEnd: new Date(NOW) }),
])('sem renovação válida, só o saldo: %s', (raw) => {
  expect(parseCommandCodeUsage(JSON.stringify(body), NOW, raw)?.note).toBe('Créditos do mês: US$ 8,20 restantes');
});

it.each(['ok', 'HTTP 500', 'rede'])('assinatura %s: a cota sai do mesmo jeito', async (kind) => {
  const tmp = tempDir();
  const tokenFile = join(tmp.dir, 'auth.json');
  writeFileSync(tokenFile, JSON.stringify({ apiKey: 'chave-sintetica' }));
  const fetcher = vi.fn<typeof fetch>(async (url) => {
    if (url === COMMANDCODE_USAGE_URL) return new Response(JSON.stringify(body));
    if (kind === 'rede') throw new Error('rede');
    return new Response(subscription({ status: 'active', currentPeriodEnd: END }), { status: kind === 'ok' ? 200 : 500 });
  });
  const onResult = vi.fn();
  const collector = new QuotaCollector({ url: COMMANDCODE_USAGE_URL, detailUrl: COMMANDCODE_SUBSCRIPTION_URL, tokenFile, readToken: commandCodeKey, parse: parseCommandCodeUsage, now: () => NOW, fetch: fetcher, onResult });
  try {
    collector.start();
    await vi.waitFor(() => expect(onResult).toHaveBeenCalledTimes(1));
    expect(onResult.mock.calls[0]![0]).toMatchObject({
      fiveHour: { utilization: 20.1 },
      note: `Créditos do mês: US$ 8,20 restantes${kind === 'ok' ? `, renovam em ${DAY}` : ''}`,
    });
    expect(fetcher).toHaveBeenCalledTimes(2);
  } finally {
    collector.stop();
    tmp.cleanup();
  }
});

it.each(['{', 'null', '{}', '{"windowLimits":null}'])('recusa resposta fora do contrato: %s', (raw) => {
  expect(parseCommandCodeUsage(raw, NOW)).toBeUndefined();
});

it('manda só a chave do login e não a expõe no log quando a API recusa', async () => {
  const tmp = tempDir();
  const tokenFile = join(tmp.dir, 'auth.json');
  writeFileSync(tokenFile, JSON.stringify({ apiKey: 'chave-sintetica', userName: 'ana' }));
  const warn = vi.spyOn(log, 'warnOnce').mockImplementation(() => {});
  const fetcher = vi.fn<typeof fetch>().mockResolvedValueOnce(new Response(JSON.stringify(body))).mockResolvedValue(new Response('', { status: 401 }));
  const onResult = vi.fn();
  const make = () => new QuotaCollector({ url: COMMANDCODE_USAGE_URL, tokenFile, name: 'Command Code', readToken: commandCodeKey, parse: parseCommandCodeUsage, fetch: fetcher, onResult });
  const first = make();
  const second = make();
  try {
    first.start();
    await vi.waitFor(() => expect(onResult).toHaveBeenCalledTimes(1));
    expect(fetcher.mock.calls[0]).toMatchObject([COMMANDCODE_USAGE_URL, { redirect: 'error', headers: { Authorization: 'Bearer chave-sintetica' } }]);
    second.start();
    await vi.waitFor(() => expect(warn).toHaveBeenCalledTimes(1));
    expect(warn.mock.calls[0]!.join(' ')).toContain('Command Code: HTTP 401');
    expect(warn.mock.calls[0]!.join(' ')).not.toContain('chave-sintetica');
    expect(onResult).toHaveBeenCalledTimes(1);
  } finally {
    first.stop();
    second.stop();
    tmp.cleanup();
  }
});

it('sem login não consulta a rede', async () => {
  const tmp = tempDir();
  const tokenFile = join(tmp.dir, 'auth.json');
  writeFileSync(tokenFile, '{}');
  const warn = vi.spyOn(log, 'warnOnce').mockImplementation(() => {});
  const fetcher = vi.fn<typeof fetch>();
  const collector = new QuotaCollector({ url: COMMANDCODE_USAGE_URL, tokenFile, readToken: commandCodeKey, parse: parseCommandCodeUsage, fetch: fetcher, onResult: vi.fn() });
  try {
    collector.start();
    await vi.waitFor(() => expect(warn).toHaveBeenCalled());
    expect(fetcher).not.toHaveBeenCalled();
  } finally {
    collector.stop();
    tmp.cleanup();
  }
});

it('ligado por padrão; variável, fonte desligada, Docker e cota do tenant desligam', () => {
  const tmp = tempDir();
  try {
    mkdirSync(join(tmp.dir, '.commandcode', 'projects'), { recursive: true });
    const usage = (env: NodeJS.ProcessEnv) => loadConfig({ HOME: tmp.dir, HABBLAUD_IN_DOCKER: '0', ...env }, []).commandcodeUsage;
    expect(usage({})).toBe(true);
    expect(usage({ HABBLAUD_COMMANDCODE_USAGE: '0' })).toBe(false);
    expect(usage({ HABBLAUD_COMMANDCODE: '0' })).toBe(false);
    expect(usage({ HABBLAUD_IN_DOCKER: '1' })).toBe(false);
    expect(usage({ HABBLAUD_QUOTA_URL: 'http://127.0.0.1:4000/v1/cota', HABBLAUD_QUOTA_TOKEN_FILE: '/tmp/token' })).toBe(false);
  } finally { tmp.cleanup(); }
});
