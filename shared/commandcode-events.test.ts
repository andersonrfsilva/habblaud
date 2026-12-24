import { describe, expect, it } from 'vitest';
import { matchCommandCodeCatalog, parseCommandCodeEvent } from './commandcode-events';

const SID = '0f8e4c2a-1b3d-4e5f-8a9b-0c1d2e3f4a5b';
const p = (inputCost: unknown, outputCost: unknown) => ({ inputCost, outputCost, cacheReadCost: 0 });

describe('matchCommandCodeCatalog', () => {
  const catalog = {
    data: [
      { id: 'claude-sonnet-5-5', pricing: p(3, 15) },
      { id: 'zai-org/GLM-5.3', pricing: p(0.6, 2.2) },
      { id: 'other/kimi-k3', pricing: p(1, 4) },
      { id: 'broken', pricing: p('1', 2) },
    ],
  };

  it('casa o id inteiro, sem diferença de caixa, ou o último segmento; sem preço fica de fora', () => {
    expect(matchCommandCodeCatalog(['claude-sonnet-5-5', 'ZAI-ORG/glm-5.3', 'moonshot/kimi-k3', 'claude-haiku-4-5', 'broken'], catalog).prices).toEqual({
      'claude-sonnet-5-5': { input: 3, output: 15 },
      'ZAI-ORG/glm-5.3': { input: 0.6, output: 2.2 },
      'moonshot/kimi-k3': { input: 1, output: 4 },
    });
  });

  it('aceita a lista pura e ignora catálogo fora do formato', () => {
    expect(matchCommandCodeCatalog(['a'], [{ id: 'a', pricing: p(0, 0) }]).prices).toEqual({ a: { input: 0, output: 0 } });
    for (const bad of [undefined, null, 'x', { data: 'x' }, [null, 5, { id: 'a' }]]) expect(matchCommandCodeCatalog(['a'], bad)).toEqual({});
  });

  it('só marca false explícito pelo id inteiro, mesmo sem preço', () => {
    expect(matchCommandCodeCatalog(['A/x', 'b/x', 'c/x', 'free', 'd', 'e'], [
      { id: 'a/X', zdr: false }, { id: 'b/x', zdr: true }, { id: 'free' }, { id: 'd', zdr: 'false' }, { id: 'e', zdr: null },
    ])).toEqual({ nonZdrModels: ['A/x'] });
  });
});

describe('parseCommandCodeEvent: prices', () => {
  const base = { event: 'session_start', sessionId: SID, at: 1, models: ['a/b', 'c'] };

  it('só aceita ids distintos da lista da sessão para não-ZDR', () => {
    expect(parseCommandCodeEvent({ ...base, nonZdrModels: ['a/b'] })?.nonZdrModels).toEqual(['a/b']);
    for (const nonZdrModels of ['c', ['x'], ['c', 'c'], [false]]) {
      expect(parseCommandCodeEvent({ ...base, nonZdrModels })).toBeUndefined();
    }
    expect(parseCommandCodeEvent({ ...base, models: undefined, nonZdrModels: ['c'] })).toBeUndefined();
  });

  it('aceita prices dos ids de models no session_start', () => {
    expect(parseCommandCodeEvent({ ...base, prices: { c: { input: 0, output: 1.5 } } })?.prices).toEqual({ c: { input: 0, output: 1.5 } });
  });

  it('recusa preço inválido, id fora de models, sem models ou fora do session_start', () => {
    expect(parseCommandCodeEvent({ ...base, prices: { c: { input: Infinity, output: 1 } } })).toBeUndefined();
    expect(parseCommandCodeEvent({ ...base, prices: { c: { input: 1 } } })).toBeUndefined();
    expect(parseCommandCodeEvent({ ...base, prices: { x: { input: 1, output: 1 } } })).toBeUndefined();
    expect(parseCommandCodeEvent({ ...base, prices: [] })).toBeUndefined();
    expect(parseCommandCodeEvent({ event: 'session_start', sessionId: SID, at: 1, prices: {} })).toBeUndefined();
    expect(parseCommandCodeEvent({ event: 'heartbeat', sessionId: SID, at: 1, prices: {} })).toBeUndefined();
  });
});

describe('parseCommandCodeEvent: estado, terminal e fim de turno', () => {
  const ev = (event: string, extra: object) => parseCommandCodeEvent({ event, sessionId: SID, at: 1, ...extra });
  it('aceita os campos novos só nos eventos deles e dentro do formato', () => {
    expect(ev('session_start', { idle: false, pid: 2, pane: '%12' })).toMatchObject({ idle: false, pid: 2, pane: '%12' });
    expect(ev('run_end', { stopReason: 'run_error', error: 'x' })).toMatchObject({ stopReason: 'run_error', error: 'x' });
    expect(ev('compaction', { phase: 'failed', error: 'x' })).toMatchObject({ phase: 'failed' });
    for (const bad of [ev('heartbeat', { pid: 1 }), ev('heartbeat', { pane: '12' }), ev('run_end', { pid: 5 }), ev('compaction', {}),
      ev('heartbeat', { phase: 'done' }), ev('heartbeat', { stopReason: 'x' }), ev('run_end', { error: 'x'.repeat(501) })]) expect(bad).toBeUndefined();
  });
});

describe('parseCommandCodeEvent: subagente e texto ao vivo', () => {
  const ev = (event: string, extra: object) => parseCommandCodeEvent({ event, sessionId: SID, at: 1, ...extra });
  it('limita cada campo novo', () => {
    expect(ev('subagent', { phase: 'start', id: 'a', type: 't' })).toMatchObject({ id: 'a', type: 't' });
    expect(ev('live_text', { streamId: '1:2', text: 'oi' })).toMatchObject({ text: 'oi' });
    for (const bad of [ev('subagent', { phase: 'done', id: 'a' }), ev('subagent', { phase: 'start' }), ev('subagent', { phase: 'start', id: 'x'.repeat(201) }),
      ev('subagent', { phase: 'start', id: 'a', type: 'x'.repeat(121) }), ev('subagent', { phase: 'tool', id: 'a' }), ev('heartbeat', { id: 'a' }),
      ev('live_text', { streamId: 'x', text: 'oi' }), ev('live_text', { streamId: '1:2', text: 'x'.repeat(32_001) }), ev('live_probe', { text: 'oi' })]) expect(bad).toBeUndefined();
  });
});

it('parseCommandCodeEvent: stopNow só verdadeiro e só no evento de sessão', () => {
  const ev = (event: string, stopNow: unknown) => parseCommandCodeEvent({ event, sessionId: SID, at: 1, stopNow });
  expect(ev('heartbeat', true)).toMatchObject({ stopNow: true });
  for (const bad of [ev('heartbeat', false), ev('run_end', true)]) expect(bad).toBeUndefined();
});
